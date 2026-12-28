// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import studio.unl.vapor.MainActivity
import studio.unl.vapor.i18n.VaporI18n

/**
 * 通话模式的麦克风前台服务：只负责保活。
 * Android 11+ 应用退到后台后要访问麦克风必须有 microphone 类型的前台服务；
 * 通话页切到别的 App 后，语音胶囊悬浮窗 + 持续监听靠它顶着。挂断（CallMode.end）时立刻停掉。
 */
class CallForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!CallMode.active) {
            stopSelf()
            return START_NOT_STICKY
        }
        val started = runCatching { ensureForeground() }.isSuccess
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            CallMode.end()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // 服务被系统回收（而不是用户挂断）时，把通话也收干净，避免留下半截状态。
        if (CallMode.active && !stoppingForCall) runCatching { CallMode.end() }
        super.onDestroy()
    }

    private fun ensureForeground(): Boolean {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return true
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager?.getNotificationChannel(CHANNEL_ID) == null) {
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, VaporI18n.localize("语音通话"), NotificationManager.IMPORTANCE_LOW).apply {
                    description = VaporI18n.localize("通话模式开启时显示：切到其他 App 时底部语音胶囊继续工作")
                    setShowBadge(false)
                },
            )
        }
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(VaporI18n.localize("Vapor 语音通话中"))
            .setContentText(VaporI18n.localize("切到其他 App 时底部语音胶囊继续显示 · 点按回到通话"))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "vapor_call"
        const val NOTIFICATION_ID = 1003
        const val ACTION_STOP = "studio.unl.vapor.call.STOP"

        /** 用户主动挂断正在停服务：onDestroy 不再回调 CallMode.end()。 */
        @Volatile
        var stoppingForCall: Boolean = false
            internal set
    }
}