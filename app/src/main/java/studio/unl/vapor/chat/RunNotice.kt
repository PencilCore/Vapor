// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import studio.unl.vapor.MainActivity
import studio.unl.vapor.NotificationKind
import studio.unl.vapor.NotificationSettings
import studio.unl.vapor.PendingApproval
import studio.unl.vapor.PendingAskQuestion
import studio.unl.vapor.R
import studio.unl.vapor.assistant.EXTRA_OPEN_CHAT
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.work.specOf

/**
 * 当前等待用户动手处理的权限 / 提问请求摘要（ask_question 提问、敏感工具确认）。
 * 多类请求同时挂起时合并成一条通知，由 [RunNotice.notifyPermissionRequest] 发出。
 */
internal data class PermissionRequestNotice(
    /** 发起请求的会话 id（点击通知直接回到该会话）；取不到时为空串。 */
    val conversationId: String,
    /** 每一类待处理请求的一行说明（第一条作为通知正文摘要）。 */
    val lines: List<String>,
) {
    val count: Int get() = lines.size

    companion object {
        fun from(
            asks: List<PendingAskQuestion>,
            approvals: List<PendingApproval>,
        ): PermissionRequestNotice? {
            if (asks.isEmpty() && approvals.isEmpty()) return null
            val lines = ArrayList<String>()
            asks.firstOrNull()?.let { pending ->
                val question = pending.questions.firstOrNull()?.question.orEmpty().trim().replace(Regex("\\s+"), " ").take(60)
                lines += if (question.isNotEmpty()) {
                    VaporI18n.t("回答问题：$question", "Answer a question: $question")
                } else {
                    VaporI18n.t("模型在等你回答问题", "The model is waiting for your answer")
                }
            }
            approvals.firstOrNull()?.let { pending ->
                val title = runCatching { specOf(pending.request.toolName).title }.getOrDefault(pending.request.toolName)
                lines += VaporI18n.t("允许调用「$title」？", "Allow calling “$title”?")
            }
            val convId = asks.firstOrNull()?.convId
                ?: approvals.firstOrNull()?.convId
                ?: ""
            return PermissionRequestNotice(convId, lines)
        }
    }
}

/** 通知渠道与各类通知：前台运行服务的常驻通知、任务结束通知、权限 / 提问请求通知。 */
internal object RunNotice {
    const val NOTIFICATION_ID = 1001
    const val FINISHED_NOTIFICATION_ID = 1002
    const val PERMISSION_NOTIFICATION_ID = 1003
    private const val CHANNEL = "vapor_agent_run"
    private const val FINISHED_CHANNEL = "vapor_agent_done"
    private const val PERMISSION_CHANNEL = "vapor_permission_request"

    /** 前台服务的常驻通知：由系统要求，不受通知设置开关影响。 */
    fun create(context: Context): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager?.getNotificationChannel(CHANNEL) == null) {
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL, VaporI18n.localize("任务运行中"), NotificationManager.IMPORTANCE_LOW).apply {
                    description = VaporI18n.localize("在 Vapor 执行任务时显示，结束后自动消失")
                    setShowBadge(false)
                },
            )
        }
        val backToApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(VaporI18n.localize("Vapor 正在处理"))
            .setContentText(VaporI18n.localize("任务运行中，点击返回对话"))
            .setContentIntent(backToApp)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .build()
    }

    /** 系统通知总开关被关闭，或 Android 13+ 未授予通知权限时返回 false（此时静默跳过，不影响业务）。 */
    fun canPost(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return true
    }

    /** 打开指定会话的 PendingIntent（点击通知直接回到对应会话看结果 / 处理请求）。 */
    private fun openConversationIntent(context: Context, conversationId: String, requestCode: Int): PendingIntent {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_CHAT, true)
            if (conversationId.isNotBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, conversationId)
            }
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * 任务在后台结束时弹一条「任务完成」通知（失败时是「任务未完成」），点击直接打开对应会话看结果。
     * 通知设置里关掉「任务完成提醒」或总开关，或者系统通知被关闭时静默跳过，不影响收尾流程。
     */
    fun notifyFinished(
        context: Context,
        settings: NotificationSettings,
        conversationId: String,
        title: String,
        preview: String,
        failed: Boolean,
    ) {
        if (!settings.allows(NotificationKind.TASK_FINISHED)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!canPost(context)) return
        if (manager.getNotificationChannel(FINISHED_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(FINISHED_CHANNEL, VaporI18n.localize("任务完成"), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = VaporI18n.localize("后台任务结束时提醒，点击查看结果")
                    setShowBadge(true)
                },
            )
        }
        val cleanTitle = title.trim()
        val cleanPreview = preview.trim().replace(Regex("\\s+"), " ").take(80)
        val text = when {
            cleanPreview.isNotEmpty() && cleanTitle.isNotEmpty() -> "$cleanTitle · $cleanPreview"
            cleanPreview.isNotEmpty() -> cleanPreview
            failed -> VaporI18n.localize("任务没有正常完成，点击查看详情")
            else -> VaporI18n.localize("点击查看结果")
        }
        val contentIntent = openConversationIntent(context, conversationId, FINISHED_NOTIFICATION_ID)
        val notification = Notification.Builder(context, FINISHED_CHANNEL)
            .setSmallIcon(R.drawable.vapor_logo)
            .setContentTitle(VaporI18n.localize(if (failed) "任务未完成" else "任务完成"))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .build()
        runCatching { manager.notify(FINISHED_NOTIFICATION_ID, notification) }
    }

    /**
     * 需要用户处理的请求（ask_question 提问 / 敏感工具确认）：
     * 界面看不到委托界面（App 在后台、或其他页面）时发一条高优先级通知，点击直接打开对应会话处理。
     * 由通知设置的总开关 + 「权限请求提醒」分项控制。
     */
    fun notifyPermissionRequest(
        context: Context,
        settings: NotificationSettings,
        notice: PermissionRequestNotice,
        conversationTitle: String = "",
    ) {
        if (!settings.allows(NotificationKind.PERMISSION_REQUEST)) return
        if (notice.lines.isEmpty()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!canPost(context)) return
        if (manager.getNotificationChannel(PERMISSION_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    PERMISSION_CHANNEL,
                    VaporI18n.localize("需要你处理"),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = VaporI18n.localize("模型提问、工具确认等需要你处理的请求")
                    setShowBadge(true)
                },
            )
        }
        val cleanConversation = conversationTitle.trim().take(40)
        val body = buildString {
            if (cleanConversation.isNotEmpty()) {
                append(VaporI18n.t("来自「$cleanConversation」", "From “$cleanConversation”"))
                append('\n')
            }
            append(notice.lines.joinToString("\n"))
            if (notice.count > 1) {
                append('\n')
                append(VaporI18n.t("共 ${notice.count} 个待处理请求", "${notice.count} pending requests"))
            }
        }
        val contentIntent = openConversationIntent(context, notice.conversationId, PERMISSION_NOTIFICATION_ID)
        val notification = Notification.Builder(context, PERMISSION_CHANNEL)
            .setSmallIcon(R.drawable.vapor_logo)
            .setContentTitle(VaporI18n.localize("需要你处理"))
            .setContentText(notice.lines.first())
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        runCatching { manager.notify(PERMISSION_NOTIFICATION_ID, notification) }
    }

    /** 请求已处理 / 界面已能看到请求时，收掉权限请求通知。 */
    fun cancelPermissionRequest(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(PERMISSION_NOTIFICATION_ID) }
    }
}