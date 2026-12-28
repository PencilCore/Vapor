// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 用 AlarmManager 调度 Vapor 自有提醒，不依赖系统时钟 App（ColorOS 等机型可能不响应
 * ACTION_SET_TIMER）。到点由 [ReminderReceiver] 发高优先级通知。
 */
internal object ReminderScheduler {
    const val ACTION_FIRE = "com.pencilcore.vapor.android.reminder.FIRE"
    const val EXTRA_ID = "reminder_id"
    const val EXTRA_LABEL = "reminder_label"

    fun fireIntent(context: Context, id: Int, label: String): Intent =
        Intent(context, ReminderReceiver::class.java)
            .setAction(ACTION_FIRE)
            .putExtra(EXTRA_ID, id)
            .putExtra(EXTRA_LABEL, label)

    fun pendingIntent(context: Context, id: Int, label: String): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            id,
            fireIntent(context, id, label),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** @return true 表示使用精确闹钟；false 表示退化为非精确闹钟（可能有分钟级漂移）。 */
    fun schedule(context: Context, reminder: Reminder): Boolean {
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        val pi = pendingIntent(context, reminder.id, reminder.label)
        val exact = canScheduleExact(context)
        if (exact) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.triggerAtMs, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.triggerAtMs, pi)
        }
        return exact
    }

    fun cancel(context: Context, id: Int, label: String = "") {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(pendingIntent(context, id, label))
    }

    /** 开机 / 应用更新后重新调度；重启时已过期的一次性提醒直接丢弃，避免开机后集中弹通知。 */
    fun rescheduleAll(context: Context) {
        val store = ReminderStore(context)
        val now = System.currentTimeMillis()
        store.all().forEach { reminder ->
            if (reminder.triggerAtMs > now) {
                schedule(context, reminder)
            } else {
                store.remove(reminder.id)
            }
        }
    }

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            runCatching {
                context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
            }.getOrDefault(false)
}