// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 通知栏里的一条通知摘要，供 list_notifications / dismiss_notifications / notify_reply 使用。
 * [key] 是系统给这条通知的稳定标识（StatusBarNotification.key），用于按条清除；[ongoing] 表示常驻/前台服务通知（不可清除）。
 */
data class VaporNotification(
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val time: Long,
    val key: String = "",
    val ongoing: Boolean = false,
)

/**
 * 通知监听：读取当前通知栏各条的标题和正文，并按 key 清除通知、通过 RemoteInput 直接回复。
 * 需要用户在系统设置里授予「通知使用权」后才会连接。只处理非本应用的通知。
 */
class VaporNotificationListenerService : NotificationListenerService() {
    override fun onListenerConnected() { super.onListenerConnected(); connectedInstance = this }

    override fun onListenerDisconnected() { clearIfSelf(); super.onListenerDisconnected() }

    override fun onDestroy() { clearIfSelf(); super.onDestroy() }

    private fun clearIfSelf() {
        if (connectedInstance === this) connectedInstance = null
    }

    private fun visibleNotifications(): List<StatusBarNotification> {
        val items = runCatching { activeNotifications }.getOrNull() ?: return emptyList()
        return items.filter { it.packageName != packageName }
    }

    private fun readCurrent(): List<VaporNotification> {
        val out = ArrayList<VaporNotification>()
        for (sbn in visibleNotifications()) {
            val entry = runCatching { parse(sbn) }.getOrNull()
            if (entry != null) out.add(entry)
        }
        out.sortByDescending { it.time }
        return if (out.size > 50) out.subList(0, 50) else out
    }

    private fun textOf(extras: Bundle, key: String): String =
        extras.getCharSequence(key)?.toString()?.trim().orEmpty()

    private fun parse(sbn: StatusBarNotification): VaporNotification? {
        val extras = sbn.notification?.extras ?: return null
        val title = textOf(extras, Notification.EXTRA_TITLE)
        val body = textOf(extras, Notification.EXTRA_BIG_TEXT).ifEmpty {
            textOf(extras, Notification.EXTRA_TEXT)
        }
        if (title.isEmpty() && body.isEmpty()) return null
        val pm = applicationContext.packageManager
        val label = runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        val flags = sbn.notification?.flags ?: 0
        val ongoing = (flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        return VaporNotification(sbn.packageName, label, title, body, sbn.postTime, sbn.key.orEmpty(), ongoing)
    }

    /** 按 key 逐条取消通知；返回成功取消的条数。 */
    private fun dismissKeys(keys: List<String>): Int {
        var done = 0
        for (key in keys) {
            if (key.isBlank()) continue
            val ok = runCatching { cancelNotification(key) }.isSuccess
            if (ok) done++
        }
        return done
    }

    /**
     * 在可见通知里找一条带「直接回复」动作的通知并发送回复。
     * 返回可读的结果说明（失败时也返回说明文本，由上层决定是否标红）。
     */
    private fun replyInService(appQuery: String, text: String): String {
        val query = appQuery.trim()
        val candidates = visibleNotifications()
        val matched = candidates.filter { sbn ->
            val label = runCatching {
                val pm = applicationContext.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
            }.getOrDefault(sbn.packageName)
            label.contains(query, ignoreCase = true) || sbn.packageName.contains(query, ignoreCase = true)
        }
        if (matched.isEmpty()) {
            return "没有找到来自「$query」的通知（当前共有 ${candidates.size} 条通知）"
        }
        for (sbn in matched) {
            val actions = sbn.notification?.actions.orEmpty()
            val action = actions.firstOrNull { act ->
                !act.remoteInputs.isNullOrEmpty() && act.actionIntent != null
            } ?: continue
            val inputs = action.remoteInputs!!.filter { it.resultKey != null }
            val input = inputs.firstOrNull { it.allowFreeFormInput } ?: inputs.firstOrNull() ?: continue
            val intent = Intent()
            val results = Bundle().apply { putCharSequence(input.resultKey, text) }
            RemoteInput.addResultsToIntent(arrayOf(input), intent, results)
            val sent = runCatching { action.actionIntent.send(applicationContext, 0, intent) }
            if (sent.isSuccess) {
                val parsed = runCatching { parse(sbn) }.getOrNull()
                val label = parsed?.appLabel ?: sbn.packageName
                val title = parsed?.title.orEmpty().ifBlank { "（无标题）" }
                return "已通过通知直接回复「$label · $title」：$text"
            }
        }
        return "「$query」的通知没有可用的直接回复入口（可能不支持快捷回复，或回复框需要先展开）。可以改用 display/foreground 打开应用后手动回复。"
    }

    companion object {
        @Volatile
        private var connectedInstance: VaporNotificationListenerService? = null

        fun isConnected(): Boolean = connectedInstance != null

        fun isEnabled(context: Context): Boolean {
            val target = ComponentName(context, VaporNotificationListenerService::class.java)
            val granted = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            return granted.split(':').any { raw ->
                val cn = runCatching { ComponentName.unflattenFromString(raw) }.getOrNull()
                cn != null && cn.packageName == target.packageName && cn.className == target.className
            }
        }

        /** 当前通知栏快照；未连接返回 null。 */
        suspend fun currentNotifications(): List<VaporNotification>? =
            connectedInstance?.readCurrent()

        /** 按 key 清除通知；未连接返回 null，否则返回实际清除的条数。 */
        suspend fun dismiss(keys: List<String>): Int? = withContext(Dispatchers.Main) {
            connectedInstance?.dismissKeys(keys)
        }

        /** 通过通知的 RemoteInput 直接回复；未连接返回 null。 */
        suspend fun reply(appQuery: String, text: String): String? = withContext(Dispatchers.Main) {
            connectedInstance?.replyInService(appQuery, text)
        }
    }
}