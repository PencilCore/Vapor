// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager

/**
 * 计划任务的闹钟调度：
 * - 每个启用中的任务用 [AlarmManager] 排下一次 [plannedNextRun] 时刻（RTC_WAKEUP，设备休眠也会唤醒）；
 * - 用 setExactAndAllowWhileIdle 准点触发（清单已声明 SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM）；
 *   没有精确闹钟权限时才退回 setAndAllowWhileIdle（系统可能提前合并唤醒或延迟几分钟到更久）；
 * - 每次排闹钟都把「这一场的计划触发时刻」写进 PendingIntent extras 和本地记录（[pendingDue]）：
 *   闹钟到点后据此判断这一场是否已经执行过（去重）、是否被系统提前送达（不提前跑）；
 *   计划时刻过去了却一直没收到闹钟的场次，由 [catchUpMissed] 在进程启动 / 回到前台时补跑；
 * - [sync] 以当前任务列表为准：先取消已删除 / 已暂停 / 已结束任务的旧闹钟，再重排全部启用任务；
 *   任务增删改 / 启停、进程启动、开机 / 应用更新 / 系统时间变化后都会调用它重建闹钟。
 */
internal object PlannedTaskScheduler {
    const val ACTION_FIRE = "studio.unl.vapor.action.PLANNED_TASK_FIRE"
    const val EXTRA_TASK_ID = "planned_task_id"
    const val EXTRA_DUE_AT = "planned_task_due_at"
    private const val PREFS_NAME = "vapor_planned_task_alarms"
    private const val KEY_SCHEDULED_IDS = "scheduled_ids"
    private const val KEY_DUE_PREFIX = "due_at_"
    private const val KEY_HANDLED_PREFIX = "handled_at_"

    /** 闹钟比计划时刻早到不超过这个值按准点处理直接执行；再早就是系统合并唤醒提前送达，重新排回原定时刻。 */
    const val EARLY_DELIVERY_TOLERANCE_MS = 60_000L

    /** 计划时刻过去不到这个值，还在正常送达窗口里，不算错过。 */
    private const val MISSED_GRACE_MS = 2L * 60L * 1000L

    /** 计划时刻过去超过这个值就不再补跑（比如关机好几天），只记成已处理并排下一场。 */
    private const val CATCH_UP_WINDOW_MS = 6L * 60L * 60L * 1000L

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            runCatching {
                context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
            }.getOrDefault(false)

    /** 是否已加入电池优化白名单：没有加入时，息屏进入 Doze 后系统会掐断后台网络，任务跑到一半会卡住。 */
    fun isBatteryUnrestricted(context: Context): Boolean =
        runCatching {
            context.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)

    /** 打开系统「忽略电池优化」确认弹窗（个别 ROM 没有该弹窗时退回电池优化列表页）。 */
    fun requestIgnoreBatteryOptimizations(context: Context) {
        val direct = Intent(
            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { context.startActivity(direct) }.isSuccess
        if (!ok) {
            runCatching {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun dueKey(taskId: String): String = KEY_DUE_PREFIX + taskId

    private fun handledKey(taskId: String): String = KEY_HANDLED_PREFIX + taskId

    /** 某个任务当前已排闹钟对应的计划触发时刻；没有排过返回 null。 */
    fun pendingDue(context: Context, taskId: String): Long? =
        runCatching { prefs(context).getLong(dueKey(taskId), 0L).takeIf { it > 0L } }.getOrNull()

    /** 当前所有已排闹钟对应的计划触发时刻（按任务 id）。 */
    fun readPendingDues(context: Context): Map<String, Long> = runCatching {
        val out = HashMap<String, Long>()
        prefs(context).all.forEach { (key, value) ->
            if (key.startsWith(KEY_DUE_PREFIX) && value is Long && value > 0L) {
                out[key.removePrefix(KEY_DUE_PREFIX)] = value
            }
        }
        out
    }.getOrDefault(emptyMap())

    /** 某个任务最近一次已经处理过的计划触发时刻（同一场只执行一次）。 */
    fun handledDue(context: Context, taskId: String): Long? =
        runCatching { prefs(context).getLong(handledKey(taskId), 0L).takeIf { it > 0L } }.getOrNull()

    fun markHandled(context: Context, taskId: String, dueAt: Long) {
        runCatching { prefs(context).edit().putLong(handledKey(taskId), dueAt).apply() }
    }

    private fun writePendingDue(context: Context, taskId: String, dueAt: Long) {
        runCatching { prefs(context).edit().putLong(dueKey(taskId), dueAt).apply() }
    }

    private fun clearPendingDue(context: Context, taskId: String) {
        runCatching { prefs(context).edit().remove(dueKey(taskId)).apply() }
    }

    private fun taskUri(taskId: String): Uri = Uri.parse("vapor://planned-task/${Uri.encode(taskId)}")

    private fun fireIntent(context: Context, taskId: String, dueAt: Long): Intent =
        Intent(context, PlannedTaskReceiver::class.java)
            .setAction(ACTION_FIRE)
            .setData(taskUri(taskId))
            .putExtra(EXTRA_TASK_ID, taskId)
            .putExtra(EXTRA_DUE_AT, dueAt)

    private fun pendingIntent(context: Context, taskId: String, flags: Int, dueAt: Long): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            taskId.hashCode(),
            fireIntent(context, taskId, dueAt),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )

    /** 给一个任务排下一次闹钟；返回排到的触发时刻，任务已停用 / 没有下一次时返回 null。 */
    fun schedule(context: Context, task: PlannedTask, now: Long = System.currentTimeMillis()): Long? {
        if (!task.enabled) return null
        val triggerAt = plannedNextRun(task, now) ?: return null
        val am = context.getSystemService(AlarmManager::class.java) ?: return null
        return runCatching {
            // FLAG_UPDATE_CURRENT：同一个 PendingIntent 重排闹钟时，把 extras 里的计划时刻同步更新为最新值。
            val pi = pendingIntent(context, task.id, PendingIntent.FLAG_UPDATE_CURRENT, triggerAt)
            if (canScheduleExact(context)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
            writePendingDue(context, task.id, triggerAt)
            triggerAt
        }.getOrNull()
    }

    /** 取消某个任务已排的闹钟（没有排过时是空操作）。 */
    fun cancel(context: Context, taskId: String) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = runCatching {
            PendingIntent.getBroadcast(
                context,
                taskId.hashCode(),
                fireIntent(context, taskId, 0L),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )
        }.getOrNull()
        if (am != null && pi != null) {
            runCatching { am.cancel(pi) }
            runCatching { pi.cancel() }
        }
        clearPendingDue(context, taskId)
    }

    /**
     * 以当前任务列表为准同步全部闹钟：先重排启用任务，再清掉不在启用列表里的旧闹钟。
     * [firedTaskId] / [firedDueAt] 是刚被闹钟触发的那一场：它的下一场从 [firedDueAt] 之后算起，
     * 这样闹钟比计划时刻早到一点时不会把同一场再排一遍。
     */
    fun sync(
        context: Context,
        tasks: List<PlannedTask>,
        now: Long = System.currentTimeMillis(),
        firedTaskId: String? = null,
        firedDueAt: Long = 0L,
    ) {
        val app = context.applicationContext
        val p = prefs(app)
        val previouslyScheduled = p.getStringSet(KEY_SCHEDULED_IDS, emptySet()).orEmpty().toSet()
        val activeIds = LinkedHashSet<String>()
        tasks.forEach { task ->
            val base = if (firedTaskId != null && task.id == firedTaskId) maxOf(now, firedDueAt) else now
            if (task.enabled && schedule(app, task, base) != null) activeIds += task.id
        }
        previouslyScheduled.filterNot { it in activeIds }.forEach { cancel(app, it) }
        if (previouslyScheduled != activeIds) {
            p.edit().putStringSet(KEY_SCHEDULED_IDS, activeIds).apply()
        }
    }

    /** 进程启动 / 开机 / 应用更新 / 系统时间变化后：读本地任务列表并重建全部闹钟，顺带补跑错过的场次。 */
    fun rescheduleAll(context: Context) {
        val app = context.applicationContext
        // 必须先读旧闹钟的到期时刻：下面的 sync 会用下一场的触发时刻覆盖它。
        val pendingBeforeSync = readPendingDues(app)
        PlannedTaskStore.ensure(app)
        sync(app, PlannedTaskStore.tasks)
        if (pendingBeforeSync.isNotEmpty()) {
            // 投递到主线程消息队列尾部：等 Application.onCreate 的其余初始化（悬浮球、生命周期回调等）跑完再补跑。
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching { catchUpMissed(app, pendingBeforeSync) }
            }
        }
    }

    /** 回到前台时调用：到点了却没送达（闹钟被系统压掉 / 进程被杀 / 上次启动失败）的场次在这里补跑。 */
    fun catchUpMissed(context: Context) {
        val app = context.applicationContext
        PlannedTaskStore.ensure(app)
        catchUpMissed(app, readPendingDues(app))
    }

    private fun catchUpMissed(context: Context, pending: Map<String, Long>) {
        if (pending.isEmpty()) return
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        PlannedTaskStore.tasks.forEach { task ->
            val due = pending[task.id] ?: return@forEach
            if (!task.enabled) return@forEach
            if (handledDue(app, task.id) == due) return@forEach
            val late = now - due
            if (late < MISSED_GRACE_MS) return@forEach
            if (late > CATCH_UP_WINDOW_MS) {
                // 太久远的场次不再补跑，记成已处理，避免每次回到前台都反复判定它错过。
                markHandled(app, task.id, due)
                return@forEach
            }
            PlannedTaskRunner.fire(app, task.id, due)
        }
    }
}