// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 计划任务广播入口：
 * - 闹钟到点（[PlannedTaskScheduler.ACTION_FIRE]）→ 交给 [PlannedTaskRunner] 真正执行任务
 *   （新建独立会话跑一轮 Vapor Agent，结果写入执行记录并发通知）；Intent 里带着这一场的计划触发时刻，
 *   由 Runner 判断是否重复 / 提前送达；
 * - 开机 / 应用更新 / 系统时间或时区变化 → 按当前任务列表重建全部计划任务的下一次闹钟（并补跑错过的场次）。
 */
class PlannedTaskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        when (intent?.action) {
            PlannedTaskScheduler.ACTION_FIRE -> {
                val taskId = intent.getStringExtra(PlannedTaskScheduler.EXTRA_TASK_ID)
                    ?.takeIf { it.isNotBlank() } ?: return
                val dueAt = intent.getLongExtra(PlannedTaskScheduler.EXTRA_DUE_AT, 0L).takeIf { it > 0L }
                val pending = goAsync()
                try {
                    PlannedTaskRunner.fire(app, taskId, dueAt)
                } catch (_: Throwable) {
                    // 单次触发失败不能拖垮广播接收器；下一次调度 / 回到前台时会重新同步并补跑。
                } finally {
                    runCatching { pending.finish() }
                }
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            -> runCatching { PlannedTaskScheduler.rescheduleAll(app) }
        }
    }
}