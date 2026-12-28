// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import studio.unl.vapor.MainActivity
import studio.unl.vapor.i18n.VaporI18n

/** 外部 MCP 服务的前台保活服务：只在 MCP Server 运行时显示常驻通知（运行中 · 端口 · 停止按钮）。 */
class McpServerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            runCatching { McpServerRuntime.stopByUser() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val state = McpServerRuntime.state.value
        val notification = buildNotification(this, state.port, state.allowLan)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
            // 后台启动前台服务被系统限制时不要崩溃：服务进程内仍可响应，只是没有常驻通知。
        }
        return START_NOT_STICKY
    }

    companion object {
        const val ACTION_STOP = "studio.unl.vapor.mcp.action.STOP"
        private const val CHANNEL = "vapor_mcp_server"
        private const val NOTIFICATION_ID = 1102

        fun start(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, McpServerService::class.java))
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, McpServerService::class.java)) }
        }

        private fun buildNotification(context: Context, port: Int, allowLan: Boolean): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager?.getNotificationChannel(CHANNEL) == null) {
                manager?.createNotificationChannel(
                    NotificationChannel(CHANNEL, VaporI18n.localize("外部 MCP 服务"), NotificationManager.IMPORTANCE_LOW).apply {
                        description = VaporI18n.localize("外部 Agent 连接 Vapor 时显示，关闭外部 MCP 调用后自动消失")
                        setShowBadge(false)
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
            val stop = PendingIntent.getService(
                context,
                1,
                Intent(context, McpServerService::class.java).apply { action = ACTION_STOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val scope = VaporI18n.localize(if (allowLan) "局域网可访问" else "仅本机")
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(VaporI18n.localize("Vapor · 外部 MCP 服务运行中"))
                .setContentText(VaporI18n.localize("端口 $port · $scope"))
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, VaporI18n.localize("停止"), stop).build())
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build()
        }
    }
}