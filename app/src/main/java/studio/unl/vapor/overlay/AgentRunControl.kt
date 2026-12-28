// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.overlay

import com.pencilcore.vapor.android.ForegroundOverlayBus
import com.pencilcore.vapor.android.VirtualDisplayOverlayBus
import com.pencilcore.vapor.core.RunPauseGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class RunPhase { IDLE, RUNNING, PAUSED, FINISHED, FAILED }

/**
 * Agent 运行控制桥：把虚拟屏二级界面上的 接管/交还、暂停/继续/停止/补充 落到当前聊天 run。
 * ChatViewModel 是唯一写入运行态的一方；界面只读状态并调用控制方法。
 *
 * 接管规则：
 * - 进入虚拟屏二级界面只是预览，不暂停 Agent；
 * - 用户点「接管」（[beginTakeover]）后才暂停 Agent 并允许在画布上操作；
 * - 点「交还 Agent」或退出二级界面（[endTakeover]）后恢复运行；
 * - 手动暂停与接管暂停各有独立闸门 reason，互不覆盖。
 *
 * 作用域隔离：暂停闸门 [RunPauseGate] 与待注入说明都按会话（虚拟屏的 ownerConversationId）隔离。
 * 用户接管某块虚拟屏只暂停「这块虚拟屏所属会话」的运行，其它会话的后台任务照常跑，不受接管 / 交还 / 停止影响。
 *
 * 接管要让 Agent「知道」：接管开始与交还时会把说明记进 [consumeNotices]，
 * 由 ChatViewModel 在下一次模型请求前作为系统提示注入（用户接管过、画面可能已变、交还后先重新观察）。
 */
object AgentRunControl {
    private const val REASON_MANUAL = RunPauseGate.REASON_MANUAL
    private const val REASON_TAKEOVER = RunPauseGate.REASON_TAKEOVER

    data class State(
        val phase: RunPhase = RunPhase.IDLE,
        val thought: String = "",
        /** 当前阶段的一行提示（与聊天页工作过程顶部同源），供悬浮球在水平轴上展示。 */
        val stage: String = "",
        /** 本轮最近一段「阶段正文」（模型中途输出、随后发起工具调用的那段正文），供悬浮胶囊当阶段输出展示。 */
        val stageOutput: String = "",
        val detail: String = "",
        /** 最近几步已做过的动作（阶段提示 + 前台/虚拟屏动作短语），供悬浮面板的时间线展示。 */
        val steps: List<String> = emptyList(),
        /** 本轮开始时间戳（毫秒）：悬浮面板显示已运行时长。 */
        val startedAt: Long = 0L,
        /** 用户已接管虚拟屏：Agent 自动暂停，画布可操作。 */
        val takeover: Boolean = false,
        /** 当前被接管的虚拟屏 id。 */
        val takeoverId: String? = null,
        /** 用户手动点了暂停（不含接管暂停）：胶囊 / 虚拟屏操作栏据此显示「暂停」还是「继续」。 */
        val manualPaused: Boolean = false,
        /** 当前受监督运行所属会话 id（空串 = 未知 / 无会话归属）：悬浮胶囊「回到会话」按它定位要回到哪个对话。 */
        val conversationId: String = "",
    ) {
        val active: Boolean get() = phase == RunPhase.RUNNING || phase == RunPhase.PAUSED
    }

    private val lock = Any()

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** 当前受监督运行所属的会话作用域（默认 [RunPauseGate.DEFAULT_SCOPE]）。 */
    private var runScope: String = RunPauseGate.DEFAULT_SCOPE

    /** 当前接管目标（虚拟屏）所属的会话作用域：接管只暂停这一个会话的运行。 */
    private var takeoverScope: String = RunPauseGate.DEFAULT_SCOPE

    /** 等待注入模型的虚拟屏控制权变化说明（接管开始 / 交还），按会话分桶、按发生顺序排列。 */
    private val pendingNotices = HashMap<String, ArrayDeque<String>>()

    private fun scopeOf(conversationId: String?): String =
        conversationId?.takeIf { it.isNotBlank() } ?: RunPauseGate.DEFAULT_SCOPE

    /** 取走某个会话等待注入模型的控制权变化说明（线程安全；取完即清空，不影响其它会话）。 */
    fun consumeNotices(conversationId: String? = null): List<String> = synchronized(lock) {
        val scope = conversationId?.takeIf { it.isNotBlank() } ?: runScope
        val queue = pendingNotices.remove(scope) ?: return emptyList()
        queue.toList()
    }

    private fun enqueueNoticeLocked(scope: String, text: String) {
        val queue = pendingNotices.getOrPut(scope) { ArrayDeque() }
        queue.addLast(text)
        while (queue.size > 8) queue.removeFirst()
    }

    private fun takeoverStartedNotice(id: String?): String {
        val target = id?.takeIf { it.isNotBlank() }?.let { " (display_id=$it)" }.orEmpty()
        return "The user tapped Take over and now controls the virtual display${target} manually: they will operate this screen themselves (tap / swipe / type / back, etc.). " +
            "The agent pauses while this is active and does not operate the virtual display. Do not assume previous screenshots, UI trees, coordinates or input box state are still valid; " +
            "continue only after the user hands control back or sends a follow-up instruction."
    }

    private fun takeoverEndedNotice(id: String?): String {
        val target = id?.takeIf { it.isNotBlank() }?.let { " (display_id=$it)" }.orEmpty()
        return "The user handed control of the virtual display${target} back; the agent resumes. The user may have operated the virtual display manually during takeover, so the screen, UI structure and input box state may have changed: " +
            "earlier screenshots, UI trees and coordinates may be stale — re-check the current screen ONCE with display(action=\"ui\") (use display(action=\"screenshot\") only if the current model supports images), then continue the original goal from the current screen: do not reuse old coordinates, do not restart the app, and do not keep re-reading between actions."
    }

    @Volatile
    private var stopHandler: (() -> Unit)? = null

    @Volatile
    private var supplementHandler: ((String) -> Unit)? = null

    @Volatile
    private var manualPause: Boolean = false

    /** 返回绑定令牌，onCleared 时只移除自己绑定的处理器。 */
    fun bind(onStop: () -> Unit, onSupplement: (String) -> Unit): Any {
        val token = Any()
        stopHandler = onStop
        supplementHandler = onSupplement
        return token
    }

    fun unbind() {
        stopHandler = null
        supplementHandler = null
        synchronized(lock) {
            manualPause = false
            runScope = RunPauseGate.DEFAULT_SCOPE
            takeoverScope = RunPauseGate.DEFAULT_SCOPE
            RunPauseGate.resumeAll()
            pendingNotices.clear()
            _state.value = State()
        }
        ForegroundOverlayBus.dismiss()
        VirtualDisplayOverlayBus.dismiss()
    }

    fun onRunStarted(conversationId: String? = null) {
        synchronized(lock) {
            manualPause = false
            val scope = scopeOf(conversationId)
            runScope = scope
            RunPauseGate.resume(scope, REASON_MANUAL)
            val s = _state.value
            if (s.takeover && takeoverScope == scope) {
                // 用户仍处于接管中：本轮运行先暂停，等交还再执行。
                RunPauseGate.pause(scope, REASON_TAKEOVER)
                _state.value = s.copy(
                    phase = RunPhase.PAUSED,
                    manualPaused = false,
                    conversationId = scope,
                    thought = "",
                    stageOutput = "",
                    steps = emptyList(),
                    startedAt = System.currentTimeMillis(),
                )
            } else {
                // 接管的是别的会话的虚拟屏：这次运行照常开始，不被拖住。
                RunPauseGate.resume(scope, REASON_TAKEOVER)
                _state.value = s.copy(
                    phase = RunPhase.RUNNING,
                    manualPaused = false,
                    conversationId = scope,
                    thought = "",
                    stage = "正在思考…",
                    stageOutput = "",
                    steps = emptyList(),
                    startedAt = System.currentTimeMillis(),
                )
            }
        }
    }

    /** 思考流上次推送给悬浮胶囊的时间：流式 token 很快，限到约 8 次/秒，避免胶囊内容每帧刷新导致闪烁。 */
    @Volatile
    private var lastThoughtPushAt = 0L

    fun setThought(text: String) {
        val trimmed = text.trim().take(600)
        val current = _state.value.thought
        if (current == trimmed) return
        val now = System.currentTimeMillis()
        // 非空内容节流；清空（新一轮开始 / 收起）立即生效。
        if (trimmed.isNotEmpty() && current.isNotEmpty() && now - lastThoughtPushAt < 120L) return
        lastThoughtPushAt = now
        _state.update { it.copy(thought = trimmed) }
    }

    /** 更新悬浮球旁的阶段提示（最多 48 字，内容不变时跳过，避免流式输出高频刷新）。阶段变化不写入步骤时间线，步骤只记录真实动作。 */
    fun setStage(text: String) {
        val trimmed = text.trim().take(48)
        _state.update { current ->
            if (current.stage == trimmed) current else current.copy(stage = trimmed)
        }
    }

    /** 更新悬浮胶囊里的「阶段输出」（本轮最近一段阶段正文，最多 400 字，内容不变时跳过）。 */
    fun setStageOutput(text: String) {
        val trimmed = text.trim().take(400)
        _state.update { current ->
            if (current.stageOutput == trimmed) current else current.copy(stageOutput = trimmed)
        }
    }

    /** 记录一条前台/虚拟屏动作短语（如「点击 设置」），并入悬浮面板的步骤时间线。 */
    fun noteStep(text: String) {
        val trimmed = text.trim().take(32)
        if (trimmed.isEmpty()) return
        _state.update { current -> current.copy(steps = appendStep(current.steps, trimmed)) }
    }

    private fun appendStep(steps: List<String>, text: String): List<String> {
        if (text.isBlank()) return steps
        if (steps.lastOrNull() == text) return steps
        return (steps + text).takeLast(MAX_STEPS)
    }

    private const val MAX_STEPS = 5

    fun onRunFinished(failed: Boolean, conversationId: String? = null) {
        synchronized(lock) {
            manualPause = false
            // 只清理本次运行所属会话的暂停，不碰其它会话。
            val scope = conversationId?.takeIf { it.isNotBlank() } ?: runScope
            RunPauseGate.clearScope(scope)
            _state.update {
                it.copy(
                    phase = if (failed) RunPhase.FAILED else RunPhase.FINISHED,
                    manualPaused = false,
                    thought = "",
                    stage = "",
                    stageOutput = "",
                    steps = emptyList(),
                    startedAt = 0L,
                )
            }
        }
        ForegroundOverlayBus.dismiss()
        VirtualDisplayOverlayBus.dismiss()
    }

    val isPaused: Boolean get() = _state.value.phase == RunPhase.PAUSED

    /** 用户手动点暂停：只暂停正在运行的 Agent（当前会话）。 */
    fun pause() {
        synchronized(lock) {
            val s = _state.value
            if (s.phase != RunPhase.RUNNING) return
            manualPause = true
            RunPauseGate.pause(runScope, REASON_MANUAL)
            _state.value = s.copy(phase = RunPhase.PAUSED, manualPaused = true)
        }
    }

    /** 暂停 / 继续切换（悬浮胶囊、虚拟屏操作栏共用）：运行中 → 手动暂停；手动暂停中 → 继续运行。 */
    fun togglePause() {
        if (_state.value.manualPaused) resume() else pause()
    }

    /** 继续运行 / 交还 Agent：清掉当前会话的手动暂停与接管暂停，能恢复时立即恢复。 */
    fun resume() {
        synchronized(lock) {
            manualPause = false
            RunPauseGate.resume(runScope, REASON_MANUAL)
            RunPauseGate.resume(runScope, REASON_TAKEOVER)
            RunPauseGate.resume(takeoverScope, REASON_TAKEOVER)
            val s = _state.value
            // 从接管中恢复：告诉模型用户可能刚操作过虚拟屏，旧画面/坐标已过期。
            if (s.takeover) enqueueNoticeLocked(takeoverScope, takeoverEndedNotice(s.takeoverId))
            val shouldRun = s.phase == RunPhase.PAUSED && !RunPauseGate.isPausedFor(runScope)
            _state.value = s.copy(
                phase = if (shouldRun) RunPhase.RUNNING else s.phase,
                takeover = false,
                takeoverId = null,
                manualPaused = false,
            )
        }
    }

    /**
     * 点「接管」：暂停「这块虚拟屏所属会话」的 Agent 并允许用户在虚拟屏上操作。
     * [conversationId] 传虚拟屏的 ownerConversationId；缺省退回当前受监督运行所属会话。
     * 其它会话的后台任务不受影响。
     */
    fun beginTakeover(displayId: String? = null, conversationId: String? = null) {
        synchronized(lock) {
            val s = _state.value
            val nextId = displayId?.takeIf { it.isNotBlank() } ?: s.takeoverId
            val scope = conversationId?.takeIf { it.isNotBlank() } ?: runScope
            if (s.takeover && takeoverScope != scope) {
                // 换了一块属于别的会话的虚拟屏：只放行原来那块屏所属会话的接管暂停。
                RunPauseGate.resume(takeoverScope, REASON_TAKEOVER)
            }
            takeoverScope = scope
            RunPauseGate.pause(scope, REASON_TAKEOVER)
            // 新进入接管：通知模型用户已亲自接管虚拟屏、Agent 已暂停。
            if (!s.takeover) enqueueNoticeLocked(scope, takeoverStartedNotice(nextId))
            // 只有接管的是当前受监督运行所属会话时才把运行态切到暂停；接管别的会话不改当前会话运行态。
            val sameScope = scope == runScope
            val nextPhase = when (s.phase) {
                RunPhase.RUNNING, RunPhase.PAUSED -> if (sameScope) RunPhase.PAUSED else s.phase
                else -> s.phase
            }
            _state.value = s.copy(
                phase = nextPhase,
                takeover = true,
                takeoverId = nextId,
            )
        }
    }

    /** 交还 Agent / 退出二级界面：解除接管暂停；没有其他暂停来源时恢复运行。 */
    fun endTakeover() {
        synchronized(lock) {
            val s = _state.value
            if (!s.takeover) return
            RunPauseGate.resume(takeoverScope, REASON_TAKEOVER)
            enqueueNoticeLocked(takeoverScope, takeoverEndedNotice(s.takeoverId))
            val nextPhase = if (s.phase == RunPhase.PAUSED && !RunPauseGate.isPausedFor(runScope)) RunPhase.RUNNING else s.phase
            _state.value = s.copy(
                phase = nextPhase,
                takeover = false,
                takeoverId = null,
            )
        }
    }

    fun stop() {
        synchronized(lock) {
            manualPause = false
            // 只放行当前会话的运行；其它会话的暂停不受影响。
            RunPauseGate.clearScope(runScope)
            _state.update {
                it.copy(
                    phase = if (it.phase == RunPhase.RUNNING || it.phase == RunPhase.PAUSED) RunPhase.IDLE else it.phase,
                    manualPaused = false,
                    thought = "",
                    stage = "",
                    stageOutput = "",
                    steps = emptyList(),
                    startedAt = 0L,
                )
            }
        }
        ForegroundOverlayBus.dismiss()
        VirtualDisplayOverlayBus.dismiss()
        stopHandler?.invoke()
    }

    /** 补充指令表示把控制权交还 Agent：退出接管/暂停、恢复运行，再把补充发给当前 run。 */
    fun supplement(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        resume()
        supplementHandler?.invoke(trimmed)
    }
}