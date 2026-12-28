// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import studio.unl.vapor.MainActivity
import studio.unl.vapor.i18n.VaporI18n

/**
 * 外部 MCP 敏感页（支付 / 转账 / 登录 / 验证码 / 风控）用户确认通道：
 * - standard 档命中敏感页时弹应用内确认框（MainActivity 观察 [pending]），App 不在前台时同时发高优先级通知，点开即弹；
 * - 固定 60 秒超时，超时或取消按拒绝处理；同请求去重（新的请求会顶掉旧的并按拒绝处理旧请求）。
 */
class McpApprovalBroker(private val context: Context) {
    data class Request(
        val id: Long,
        val title: String,
        val message: String,
        val tool: String,
    )

    private class Waiter(
        val request: Request,
        val continuation: CancellableContinuation<Boolean>,
        val decided: AtomicBoolean = AtomicBoolean(false),
    )

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var seq = 0L
    private var current: Waiter? = null
    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    suspend fun request(tool: String, reason: String, detail: String = ""): Boolean {
        val req = synchronized(lock) {
            current?.let { old ->
                if (old.decided.compareAndSet(false, true)) {
                    runCatching { old.continuation.resume(false) }
                }
            }
            val r = Request(
                id = ++seq,
                title = "允许外部 MCP 操作？",
                message = VaporI18n.localize(
                    buildString {
                        append("外部 MCP 客户端请求调用 ").append(tool).append("，当前页面命中敏感类别：").append(reason).append("。")
                        if (detail.isNotBlank()) append('\n').append(detail)
                        append("\n\n60 秒内未确认将按拒绝处理；敏感操作建议你直接在手机上接管完成，再让外部 Agent 重试。")
                    },
                ),
                tool = tool,
            )
            _pending.value = r
            r
        }
        val result = suspendCancellableCoroutine<Boolean> { cont ->
            synchronized(lock) {
                current = Waiter(req, cont)
            }
            notifyRequest(req)
            scope.launch {
                delay(TIMEOUT_MS)
                resolve(req.id, false)
            }
            cont.invokeOnCancellation { resolve(req.id, false) }
        }
        return result
    }

    /** MainActivity 确认框回调：允许 / 拒绝。 */
    fun resolve(id: Long, allow: Boolean) {
        val w = synchronized(lock) {
            val waiter = current ?: return
            if (waiter.request.id != id) return
            if (!waiter.decided.compareAndSet(false, true)) return
            current = null
            _pending.value = null
            waiter
        }
        cancelNotification()
        runCatching { w.continuation.resume(allow) }
    }

    private fun notifyRequest(req: Request) {
        // 通知设置：总开关关闭或关掉「权限请求提醒」时不再弹外部 MCP 确认通知（应用内确认框照常）。
        val notificationSettings = runCatching {
            studio.unl.vapor.SettingsStore(context.applicationContext).load().notification
        }.getOrNull()
        if (notificationSettings == null || !notificationSettings.allows(studio.unl.vapor.NotificationKind.PERMISSION_REQUEST)) {
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (!manager.areNotificationsEnabled()) return
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, VaporI18n.localize("外部 MCP 确认"), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = VaporI18n.localize("外部 Agent 命中敏感页面时请求确认")
                    setShowBadge(true)
                },
            )
        }
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(req.title)
            .setContentText(req.message.lineSequence().firstOrNull().orEmpty())
            .setStyle(Notification.BigTextStyle().bigText(req.message))
            .setContentIntent(open)
            .setAutoCancel(false)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_CALL)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    private fun cancelNotification() {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }

    companion object {
        const val TIMEOUT_MS = 60_000L
        private const val CHANNEL = "vapor_mcp_approval"
        private const val NOTIFICATION_ID = 1101
    }
}