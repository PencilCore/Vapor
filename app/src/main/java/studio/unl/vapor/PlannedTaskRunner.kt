// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import android.content.SharedPreferences
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import studio.unl.vapor.chat.RunNotice
import studio.unl.vapor.chat.startAgentRunService
import studio.unl.vapor.wake.WakeRuntime

/** 计划任务一轮执行期间持有的唤醒锁上限：到点自动释放，避免异常情况下一直亮着 CPU。 */
private const val PLANNED_TASK_WAKE_LOCK_TIMEOUT_MS = 30L * 60L * 1000L

/** 拿一把只让 CPU 不休眠的唤醒锁：屏幕熄灭 / 进入 Doze 时网络请求和模型流式输出不被挂起。 */
private fun acquireWakeLock(context: Context, taskId: String): PowerManager.WakeLock? = runCatching {
    val pm = context.getSystemService(PowerManager::class.java) ?: return null
    pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vapor:planned-task:$taskId").apply {
        setReferenceCounted(false)
        acquire(PLANNED_TASK_WAKE_LOCK_TIMEOUT_MS)
    }
}.getOrNull()

private fun releaseWakeLock(lock: PowerManager.WakeLock?) {
    runCatching { if (lock != null && lock.isHeld) lock.release() }
}

/** 一轮计划任务（到点触发后新建的独立会话）结束后的结果，由 [ChatViewModel] 在收尾时回调。 */
data class PlannedTaskTurnResult(
    val conversationId: String,
    val text: String,
    val failed: Boolean,
    val error: String? = null,
)

/** 计划任务最近一次执行的状态。 */
@Serializable
internal enum class PlannedTaskRunStatus { RUNNING, SUCCESS, FAILED }

/** 某个计划任务最近一次执行记录（本地持久化，计划任务页展示「上次执行」用）。 */
@Serializable
internal data class PlannedTaskRun(
    val taskId: String,
    val status: PlannedTaskRunStatus = PlannedTaskRunStatus.RUNNING,
    val startedAtMs: Long = 0L,
    val finishedAtMs: Long = 0L,
    val conversationId: String = "",
    val preview: String = "",
    val error: String = "",
)

/** 计划任务执行记录的本地存储：每个任务只保留最近一次执行。 */
internal object PlannedTaskRunStore {
    private const val PREFS_NAME = "vapor_planned_task_runs"
    private const val KEY_RUNS = "runs"
    private const val MAX_PREVIEW_CHARS = 160
    private const val MAX_ERROR_CHARS = 200
    private val WHITESPACE = Regex("\\s+")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var prefs: SharedPreferences? = null
    private var loaded = false

    var runs by mutableStateOf<Map<String, PlannedTaskRun>>(emptyMap())
        private set

    fun ensure(context: Context) {
        if (loaded) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        runs = decode(p.getString(KEY_RUNS, null))
        loaded = true
    }

    @Synchronized
    fun markRunning(context: Context, taskId: String, now: Long = System.currentTimeMillis()) {
        ensure(context)
        commit(runs + (taskId to PlannedTaskRun(taskId = taskId, status = PlannedTaskRunStatus.RUNNING, startedAtMs = now)))
    }

    @Synchronized
    fun finish(
        context: Context,
        taskId: String,
        result: PlannedTaskTurnResult,
        now: Long = System.currentTimeMillis(),
    ) {
        ensure(context)
        val prev = runs[taskId] ?: PlannedTaskRun(taskId = taskId)
        commit(
            runs + (taskId to prev.copy(
                status = if (result.failed) PlannedTaskRunStatus.FAILED else PlannedTaskRunStatus.SUCCESS,
                finishedAtMs = now,
                conversationId = result.conversationId.ifBlank { prev.conversationId },
                preview = result.text.trim().replace(WHITESPACE, " ").take(MAX_PREVIEW_CHARS),
                error = if (result.failed) result.error.orEmpty().trim().take(MAX_ERROR_CHARS) else "",
            )),
        )
    }

    /** 进程重启后，上一个进程里停在 RUNNING 的记录已经不可能收到回调了，统一按「执行中断」收尾。 */
    @Synchronized
    fun markStaleRunning(context: Context, now: Long = System.currentTimeMillis()) {
        ensure(context)
        val stale = runs.filterValues { it.status == PlannedTaskRunStatus.RUNNING }
        if (stale.isEmpty()) return
        commit(
            runs + stale.mapValues { (_, run) ->
                run.copy(
                    status = PlannedTaskRunStatus.FAILED,
                    finishedAtMs = now,
                    error = "执行中断（应用进程被结束）",
                )
            },
        )
    }

    /** 删除已不存在的任务的执行记录。 */
    @Synchronized
    fun prune(context: Context, activeTaskIds: Set<String>) {
        ensure(context)
        if (runs.keys.all { it in activeTaskIds }) return
        commit(runs.filterKeys { it in activeTaskIds })
    }

    private fun commit(next: Map<String, PlannedTaskRun>) {
        runs = next
        val p = prefs ?: return
        val encoded = runCatching { encode(next.values) }.getOrNull() ?: return
        p.edit().putString(KEY_RUNS, encoded).apply()
    }

    internal fun encode(values: Collection<PlannedTaskRun>): String = json.encodeToString(values.toList())

    internal fun decode(raw: String?): Map<String, PlannedTaskRun> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<List<PlannedTaskRun>>(raw).associateBy { it.taskId }
        }.getOrDefault(emptyMap())
    }
}

/**
 * 计划任务执行调度：把「闹钟到点」变成「在独立会话里真正跑一轮 Vapor Agent」。
 * 流程：确认任务仍启用 → 按计划触发时刻去重 / 拦截提前送达 → 先把下一次闹钟排好（执行途中进程被杀也不丢下一次）→
 * 记录「运行中」→ 启动前台服务保活并拿唤醒锁 → 交给 [ChatViewModel.startPlannedTaskTurn] 新建会话跑一轮 → 收尾写执行记录。
 * [dueAtFromAlarm] 是这一场的计划触发时刻：闹钟自带的 extra 优先，没有（补跑 / 旧格式广播）时读本地记录。
 */
internal object PlannedTaskRunner {
    /** 进程内正在执行的任务 id：同一任务上一轮还没结束时跳过重入。 */
    private val inFlight = mutableSetOf<String>()

    fun fire(context: Context, taskId: String, dueAtFromAlarm: Long? = null) {
        val app = context.applicationContext
        PlannedTaskStore.ensure(app)
        val task = PlannedTaskStore.tasks.firstOrNull { it.id == taskId }
        if (task == null || !task.enabled) {
            PlannedTaskScheduler.cancel(app, taskId)
            PlannedTaskScheduler.sync(app, PlannedTaskStore.tasks)
            return
        }
        val now = System.currentTimeMillis()
        val dueAt = dueAtFromAlarm?.takeIf { it > 0L } ?: PlannedTaskScheduler.pendingDue(app, taskId)
        if (dueAt != null) {
            if (PlannedTaskScheduler.handledDue(app, taskId) == dueAt) {
                // 这一场已经处理过（系统补发的重复广播 / 补跑之后迟到的原闹钟）：只把下一次排好，不重复执行。
                PlannedTaskScheduler.sync(app, PlannedTaskStore.tasks, now)
                return
            }
            if (dueAt - now > PlannedTaskScheduler.EARLY_DELIVERY_TOLERANCE_MS) {
                // 系统合并唤醒导致闹钟提前送达：不提前跑，按原定时刻重新排上。
                PlannedTaskScheduler.sync(app, PlannedTaskStore.tasks, now)
                return
            }
        }
        if (taskId in inFlight) {
            // 同一任务上一场还在跑（极少见的两场重叠）：这一场跳过，但下一场照常排好，不丢后续场次。
            if (dueAt != null) PlannedTaskScheduler.markHandled(app, taskId, dueAt)
            PlannedTaskScheduler.sync(app, PlannedTaskStore.tasks, now, firedTaskId = taskId, firedDueAt = dueAt ?: now)
            return
        }
        inFlight += taskId
        PlannedTaskScheduler.markHandled(app, taskId, dueAt ?: now)
        // 先按这一场的计划时刻把下一次闹钟排好：即使本轮执行途中进程被杀，下一次也不会丢；
        // 以计划时刻（而不是当前时刻）为基准，提前到达时也不会把同一场再排一遍。
        PlannedTaskScheduler.sync(app, PlannedTaskStore.tasks, now, firedTaskId = taskId, firedDueAt = dueAt ?: now)
        PlannedTaskRunStore.markRunning(app, taskId)
        // 由精确闹钟回调拉起进程时系统给了短暂的启动白名单：此时起前台服务保活，后台长时间跑 Agent 才不会被系统杀掉。
        runCatching { startAgentRunService(app) }
        // 后台执行期间（屏幕熄灭 / 省电）系统会让 CPU 和网络进入低功耗：拿一把超时唤醒锁，保证本轮能跑完。
        val wakeLock = acquireWakeLock(app, taskId)
        val vm = try {
            (app as VaporApplication).chatViewModel()
        } catch (t: Throwable) {
            inFlight -= taskId
            releaseWakeLock(wakeLock)
            PlannedTaskRunStore.finish(
                app,
                taskId,
                PlannedTaskTurnResult(
                    conversationId = "",
                    text = "",
                    failed = true,
                    error = t.message?.takeIf { it.isNotBlank() } ?: "任务无法启动",
                ),
            )
            return
        }
        vm.startPlannedTaskTurn(taskTitle = task.title, prompt = task.prompt) { result ->
            inFlight -= taskId
            releaseWakeLock(wakeLock)
            if (PlannedTaskStore.tasks.any { it.id == taskId }) {
                PlannedTaskRunStore.finish(app, taskId, result)
            }
            // 还没开跑就失败（例如没配置模型 / API Key）：界面不可见时补一条通知，避免静默失败。
            if (result.failed && result.conversationId.isBlank() && !WakeRuntime.appForeground) {
                runCatching {
                    RunNotice.notifyFinished(
                        context = app,
                        settings = runCatching { SettingsStore(app).load().notification }
                            .getOrDefault(NotificationSettings()),
                        conversationId = "",
                        title = "计划任务未执行：${task.title}",
                        preview = result.error.orEmpty(),
                        failed = true,
                    )
                }
            }
        }
    }
}