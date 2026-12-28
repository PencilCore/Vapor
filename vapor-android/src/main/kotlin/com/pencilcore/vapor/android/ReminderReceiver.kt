// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 提醒到点接收器：由 AlarmManager 的 [ReminderScheduler.pendingIntent] 触发。
 * 到点发一条高优先级通知并清掉该条提醒；开机 / 应用更新后调用 [ReminderScheduler.rescheduleAll] 重建闹钟。
 */
internal class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ReminderScheduler.ACTION_FIRE -> fire(context, intent)
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            -> runCatching { ReminderScheduler.rescheduleAll(context) }
        }
    }

    private fun fire(context: Context, intent: Intent) {
        val id = intent.getIntExtra(ReminderScheduler.EXTRA_ID, 0)
        val label = intent.getStringExtra(ReminderScheduler.EXTRA_LABEL).orEmpty()
        val stored = runCatching { ReminderStore(context).remove(id) }.getOrNull()
        val text = (stored?.label ?: label).ifBlank { VaporAndroidText.localize("时间到了") }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, VaporAndroidText.localize("定时提醒"), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = VaporAndroidText.localize("Vapor 定时提醒到点通知")
                },
            )
        }
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(
                context,
                id,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(VaporAndroidText.localize("Vapor 提醒"))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .apply { if (open != null) setContentIntent(open) }
            .build()
        runCatching { manager.notify(stored?.notificationId ?: (NOTIFICATION_ID_BASE + id), notification) }
    }

    companion object {
        const val CHANNEL_ID = "vapor_reminders"
        private const val NOTIFICATION_ID_BASE = 3000
    }
}