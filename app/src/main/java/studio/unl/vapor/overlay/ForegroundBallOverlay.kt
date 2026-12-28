// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.overlay

import studio.unl.vapor.i18n.VaporI18n
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pencilcore.vapor.android.ForegroundOverlayBus
import com.pencilcore.vapor.android.VaporAccessibilityService
import com.pencilcore.vapor.android.VirtualDisplayOverlayBus
import com.pencilcore.vapor.android.display.VirtualDisplayInfo
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import com.pencilcore.vapor.core.ConversationRunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import studio.unl.vapor.MainActivity
import studio.unl.vapor.home.VirtualTakeoverActivity
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 悬浮球窗口的像素几何：x/y 为窗口在屏幕上的位置，centerX/centerY 为球心在窗口内的坐标。 */
data class OverlayGeometry(
    val width: Int = 1,
    val height: Int = 1,
    val x: Int = 0,
    val y: Int = 0,
    val centerX: Float = 0f,
    val centerY: Float = 0f,
    val ballSizePx: Float = 1f,
    val sideIsLeft: Boolean = false,
    val expanded: Boolean = false,
)

/** 悬浮球当前服务的屏幕操作类型：真实主屏前台 / 后台虚拟屏。 */
enum class OverlayBallMode { FOREGROUND, VIRTUAL }

/** 悬浮球的环境条件快照：总开关、Vapor 界面是否在前台、当前打开的虚拟屏、正在运行的会话集合。 */
private data class BallEnvironment(
    val enabled: Boolean,
    val vaporUiForeground: Boolean,
    val sessions: List<VirtualDisplayInfo>,
    val runningConversations: Set<String>,
) {
    /**
     * 是否有任意会话当前正在使用虚拟屏：
     * - display 工具刚操作过虚拟屏（[VirtualDisplayOverlayState.active]）；或
     * - 任意一块打开的虚拟屏，其所属会话仍在运行（多会话并行时，后台会话用虚拟屏也算，不要求是当前正在查看的会话）。
     */
    fun anySessionUsingVirtualScreen(virt: com.pencilcore.vapor.android.VirtualDisplayOverlayState): Boolean {
        if (virt.active) return true
        return sessions.any { info ->
            val owner = info.ownerConversationId?.takeIf { it.isNotBlank() }
            if (owner != null) owner in runningConversations else runningConversations.isNotEmpty()
        }
    }
}

/**
 * Vapor Logo 悬浮球控制器（真实主屏前台 + 后台虚拟屏共用）：
 * - 只在 Agent 真正操作屏幕时出现：前台操作（foreground 工具）或虚拟屏操作（display 工具）；
 *   只要有任意会话正在调用虚拟屏（display 工具刚操作过，或某块虚拟屏所属会话仍在运行），就显示悬浮球；
 * - 在 Vapor 自己的界面里不显示悬浮球，离开 Vapor（回到主屏 / 别的应用）后再显示；
 * - 总开关在设置页「外观与交互 → 悬浮球」，关掉后任何情况下都不显示；
 * - 平时是一颗旋转的云朵球（跟随主题强调色）：按住可以自由拖到屏幕任意位置，松手就停在原地（不再强制吸回边缘），
 *   位置会被记住；进出场用逐帧动画平滑滑入/滑出；
 * - 点球打开统一的操作面板（OverlayTaskPanel）：状态、思考、步骤时间线、虚拟屏实时预览、补充输入、隐藏悬浮球、收起/停止，
 *   面板分区思路参考 dsh-Go（AGPL-3.0）的悬浮卡片，布局与视觉均为 Vapor 自研；
 * - 前台模式的胶囊多一枚「追加」按钮：点开先暂停 Agent，在胶囊下方展开补充指令输入栏（窗口临时可获焦并停在屏幕顶部让开软键盘），
 *   发送后由 [AgentRunControl.supplement] 恢复运行并注入指令；虚拟屏模式使用接管页自己的「追加」入口；
 * - 任务结束时球/面板滑出收起，由通知栏发一条「任务完成」通知。
 */
class ForegroundBallController(private val app: Application) {
    private companion object {
        const val PANEL_IN_MS = 210L
        const val PANEL_OUT_MS = 170L

        const val PREFS = "vapor_overlay_ball"
        const val PREF_LEFT = "left"
        /** 球心的横向位置比例（0..1），用于自由摆放的位置持久化；旧存档没有此项时按 PREF_LEFT 贴边。 */
        const val PREF_X = "x_frac"
        const val PREF_Y = "y_frac"
    }

    private enum class EdgeSide { LEFT, RIGHT }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _geometry = MutableStateFlow(OverlayGeometry())
    internal val geometry: StateFlow<OverlayGeometry> = _geometry.asStateFlow()
    private val _mode = MutableStateFlow<OverlayBallMode?>(null)
    internal val mode: StateFlow<OverlayBallMode?> = _mode.asStateFlow()
    private val _dragging = MutableStateFlow(false)
    internal val dragging: StateFlow<Boolean> = _dragging.asStateFlow()
    private val _panelClosing = MutableStateFlow(false)
    internal val panelClosing: StateFlow<Boolean> = _panelClosing.asStateFlow()
    /** 前台胶囊的「追加」补充指令输入栏是否展开（展开期间胶囊窗口临时可获焦并停在屏幕顶部让开软键盘）。 */
    private val _supplementOpen = MutableStateFlow(false)
    internal val supplementOpen: StateFlow<Boolean> = _supplementOpen.asStateFlow()
    /** Screen edge the capsule is currently attached to; drives the attached flat edge and logo orientation. */
    private val _dockedLeft = MutableStateFlow(false)
    internal val dockedLeftFlow: StateFlow<Boolean> = _dockedLeft.asStateFlow()
    /** 球当前在屏幕左半区（驱动眼睛朝向）：自由拖动跨过屏幕中线时只在跨越那一刻更新一次，避免拖动中逐帧重组。 */
    private val _sideLeft = MutableStateFlow(false)
    internal val sideLeftFlow: StateFlow<Boolean> = _sideLeft.asStateFlow()
    /** 球是否贴边停靠（球心越出屏幕边缘、只露小半颗云朵）：贴边时不显示眼睛，只露出旋转的云朵。 */
    private val _atScreenEdge = MutableStateFlow(false)
    internal val atScreenEdgeFlow: StateFlow<Boolean> = _atScreenEdge.asStateFlow()
    /** 球是否真正露在外面（未被胶囊盖住保活 / 未隐藏）：不可见时停掉 Logo 自转帧循环，避免看不见的重绘。 */
    private val _ballOnShow = MutableStateFlow(true)
    internal val ballOnShow: StateFlow<Boolean> = _ballOnShow.asStateFlow()
    private var currentMode: OverlayBallMode? = null

    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    /** 球窗口的 LayoutParams：复用同一份实例，拖动时只改 x / y，不再每帧 new 一份。 */
    private var ballParams: WindowManager.LayoutParams? = null
    /** 拖动中的窗口位置更新合并到每一帧 vsync 只提交一次，避免高频 MOVE 事件排队导致卡顿掉帧。 */
    private val choreographer = Choreographer.getInstance()
    private var framePending = false
    private val frameCallback = Choreographer.FrameCallback {
        framePending = false
        if (attached) updateWindow()
    }
    private var attached = false
    private var screenW = 1
    private var screenH = 1
    private var density = 3f
    private var positionInitialized = false
    private var centerX = 0f
    private var centerY = 0f
    private var side = EdgeSide.RIGHT
    private var isDragging = false
    private var hiding = false
    /**
     * 用户点了胶囊里的「隐藏」：这一轮屏幕操作期间不再显示悬浮球（任务照常运行）。
     * 回到 Vapor 界面、任务结束 / 新一轮开始、关掉总开关时解除，下次出现照常显示。
     */
    private var userHidden = false
    /** 胶囊打开期间：球窗口留在贴边原位保活（透明 + 不拦截触摸），收起胶囊时直接露出，不再重建窗口。 */
    private var ballRetired = false
    private var watchJob: Job? = null
    private var watcherMode: OverlayBallMode? = null
    private var motionAnimator: ValueAnimator? = null

    // 统一操作胶囊（前台操作 / 虚拟屏共用）：贴球同侧边缘、与球同高的小窗口，从边缘水平滑出，不覆盖全屏。
    private var panelView: View? = null
    private var panelComposeView: ComposeView? = null
    private var panelOwner: OverlayLifecycleOwner? = null
    private var panelOpen = false
    private var panelParams: WindowManager.LayoutParams? = null
    private var panelWidthPx = 0
    private var panelX = 0f
    private var panelMotion: ValueAnimator? = null
    private var panelDragging = false
    /** 当前打开的是主界面「胶囊预览」的真实悬浮演示，而不是 Agent 任务胶囊。 */
    private var panelPreview = false
    private var panelDragBaseX = 0f
    private var panelDragBaseY = 0f
    /** 本次拖拽过程中 X 方向移动过的最大距离：用来区分“只是上下挪位置”和“拖到屏幕边缘”。 */
    private var panelDragTravelX = 0f
    private var panelShownAt = 0L
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Agent 正在通过无障碍向主屏注入手势：悬浮球 / 胶囊临时整窗触摸穿透，注入结束后立刻恢复。 */
    private var injectionShieldActive = false
    private val injectionShieldListener: (Boolean) -> Unit = { active -> setInjectionShield(active) }

    /** 屏幕旋转 / 分辨率变化：等旋转稳定后重新量视口，把球重新贴到新屏幕的边缘，并同步面板窗口尺寸。 */
    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            if (composeView == null && panelView == null) return
            mainHandler.postDelayed({ applyViewportChange() }, 120L)
        }

        override fun onLowMemory() {}
    }

    val ballCenterX: Float get() = centerX
    val ballCenterY: Float get() = centerY
    /** 球 / 胶囊当前吸附在屏幕左侧（面板与球同侧滑出）。 */
    internal val dockedLeft: Boolean get() = _dockedLeft.value

    fun start() {
        // 模型注入主屏手势期间，悬浮球和胶囊必须整窗触摸穿透，不能截走 / 误触落在它们身上的点击和滑动。
        VaporAccessibilityService.addInjectionShieldListener(injectionShieldListener)
        runCatching { app.registerComponentCallbacks(configCallbacks) }
        val manager = VirtualDisplayManager.get(app)
        // 环境条件：总开关、Vapor 界面是否在前台、当前打开的虚拟屏列表、正在运行的会话集合。
        val environment = combine(
            ForegroundBallHost.enabledFlow,
            ForegroundBallHost.vaporUiForegroundFlow,
            manager.sessionsFlow,
            ConversationRunState.runningIds,
        ) { enabled, vaporUi, sessions, running -> BallEnvironment(enabled, vaporUi, sessions, running) }
        scope.launch {
            var lastFgNote = ""
            var lastVirtNote = ""
            var lastRunStartedAt = 0L
            combine(
                ForegroundOverlayBus.state,
                VirtualDisplayOverlayBus.state,
                AgentRunControl.state,
                environment,
            ) { fg, virt, run, env -> BallSignals(fg, virt, run, env) }
                .collect { signals ->
                    val fg = signals.fg
                    val virt = signals.virt
                    val run = signals.run
                    val env = signals.env
                    // 把前台 / 虚拟屏动作短语并入步骤时间线，面板打开时能看到最近几步做了什么。
                    if (fg.actionNote != lastFgNote) {
                        lastFgNote = fg.actionNote
                        if (run.active && fg.actionNote.isNotBlank()) AgentRunControl.noteStep(fg.actionNote)
                    }
                    if (virt.actionNote != lastVirtNote) {
                        lastVirtNote = virt.actionNote
                        if (run.active && virt.actionNote.isNotBlank()) AgentRunControl.noteStep(virt.actionNote)
                    }
                    // 新一轮运行开始（startedAt 变化）：解除上一轮用户手动点的「隐藏悬浮球」。
                    if (run.startedAt != lastRunStartedAt) {
                        lastRunStartedAt = run.startedAt
                        if (run.active) userHidden = false
                    }
                    val fgActive = fg.active && run.active
                    val virtActive = env.anySessionUsingVirtualScreen(virt)
                    // 总开关关闭，或 Vapor 自己的界面在前台：不显示悬浮球；离开 Vapor / 重新打开开关后按条件恢复。
                    val suppressed = !env.enabled || env.vaporUiForeground
                    val next = when {
                        suppressed -> null
                        // 两条总线同时有效时，以最近一次动作的类型为准（前台 ↔ 虚拟屏切换不闪断）。
                        fgActive && virtActive ->
                            if (virt.lastActionAt >= fg.lastActionAt) OverlayBallMode.VIRTUAL else OverlayBallMode.FOREGROUND
                        fgActive -> OverlayBallMode.FOREGROUND
                        virtActive -> OverlayBallMode.VIRTUAL
                        else -> null
                    }
                    if (next != currentMode) {
                        val previous = currentMode
                        currentMode = next
                        _mode.value = next
                        if (next == null) {
                            cancelMotion()
                            isDragging = false
                            _dragging.value = false
                            hiding = false
                            // 条件消失（任务结束 / 回到 Vapor / 关掉总开关）：解除用户手动「隐藏悬浮球」。
                            userHidden = false
                            if (panelOpen) closePanelForGood()
                            if (previous != null) hideOverlay(keepWatcher = false, animateOut = true)
                            else {
                                watchJob?.cancel()
                                watchJob = null
                            }
                        } else if (previous == null) {
                            cancelMotion()
                            isDragging = false
                            _dragging.value = false
                            hiding = false
                            if (panelOpen && panelPreview) closePanelForGood()
                            if (attached) {
                                // 包括「上一轮收起动画还在滑出（previous 已是 null）但视图尚未清理」的情况：
                                // cancelMotion 取消了动画（onEnd 不会执行），这里必须立刻清掉旧视图再重建，
                                // 否则 ensureShown 会被 attached 拦住，球会停在半透明 / 半截位置再也不出现。
                                hideOverlay(keepWatcher = false, animateOut = false)
                            }
                        } else {
                            // 前台 ↔ 虚拟屏直接切换：球 / 胶囊外观完全一样，保持原地不动，只切 watcher 关注的总线。
                            if (watchJob?.isActive != true || watcherMode != next) startWatcher(next)
                        }
                    }
                    when (next) {
                        OverlayBallMode.VIRTUAL -> ensureShown(OverlayBallMode.VIRTUAL, animateIn = true)
                        OverlayBallMode.FOREGROUND -> ensureShown(OverlayBallMode.FOREGROUND, animateIn = true)
                        null -> Unit
                    }
                }
        }
    }

    private data class BallSignals(
        val fg: com.pencilcore.vapor.android.ForegroundOverlayState,
        val virt: com.pencilcore.vapor.android.VirtualDisplayOverlayState,
        val run: AgentRunControl.State,
        val env: BallEnvironment,
    )

    private fun dp(value: Int): Int = (value * density).roundToInt()

    /** 球半径（直径 58dp 的一半）。 */
    private fun halfBallPx(): Float = dp(29).toFloat()

    private fun minCenterY(): Float = dp(36).toFloat()

    private fun maxCenterY(): Float = (screenH - dp(36)).toFloat().coerceAtLeast(minCenterY())

    /** 贴边停靠时球心越过屏幕边缘的距离（dp）：在「正好压线、只露一半」的基础上再往屏外多藏一点。 */
    private fun edgeSinkPx(): Float = dp(8).toFloat()

    /**
     * 自由摆放：球可以拖到屏幕任意位置，拖到中间就完整显示；
     * 拖到左右边缘（球心离屏幕边缘不到半个球宽）就吸到屏幕边上，球心再越过边缘 [edgeSinkPx]，
     * 只露靠里的小半颗云朵（比原来的半颗再少露一截）。
     */
    private fun clampCenterX(x: Float): Float {
        val half = halfBallPx()
        val sink = edgeSinkPx()
        return when {
            x <= half -> -sink
            x >= screenW - half -> screenW + sink
            else -> x
        }
    }

    private fun sideFor(cx: Float): EdgeSide = if (cx <= screenW / 2f) EdgeSide.LEFT else EdgeSide.RIGHT

    /** 球是否贴边（球心离屏幕边缘不到半个球宽，球体已半藏到屏外 / 正滑入滑出）：贴边时不显示眼睛。 */
    private fun isAtScreenEdge(cx: Float): Boolean {
        val half = halfBallPx()
        return cx < half || cx > screenW - half
    }

    private fun syncAtScreenEdge() {
        val atEdge = isAtScreenEdge(centerX)
        if (_atScreenEdge.value != atEdge) _atScreenEdge.value = atEdge
    }

    private fun applySide(next: EdgeSide) {
        side = next
        _dockedLeft.value = next == EdgeSide.LEFT
        _sideLeft.value = next == EdgeSide.LEFT
        syncAtScreenEdge()
    }

    private fun refreshViewport() {
        val wm = app.getSystemService(WindowManager::class.java)
        val bounds = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) wm?.maximumWindowMetrics?.bounds else null
        }.getOrNull()
        val dm = app.resources.displayMetrics
        val oldW = screenW
        val oldH = screenH
        screenW = (bounds?.width() ?: dm.widthPixels).coerceAtLeast(1)
        screenH = (bounds?.height() ?: dm.heightPixels).coerceAtLeast(1)
        density = dm.density.coerceAtLeast(0.5f)
        if (!positionInitialized) {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // 旧版只记了贴左 / 贴右：迁移成贴在那一侧的边缘位置；新版直接用记住的自由位置（比例），按当前视口换算。
            val xFraction = if (prefs.contains(PREF_X)) {
                prefs.getFloat(PREF_X, 1f)
            } else if (prefs.getBoolean(PREF_LEFT, false)) {
                0f
            } else {
                1f
            }
            val yFraction = prefs.getFloat(PREF_Y, 0.5f)
            centerX = clampCenterX(xFraction * screenW)
            centerY = (screenH * yFraction).coerceIn(minCenterY(), maxCenterY())
            applySide(sideFor(centerX))
            positionInitialized = true
        } else {
            // 旋转 / 分辨率变化：按比例换到新屏幕再夹回屏内，球不会跑到屏幕外。
            if (oldW > 1 && oldH > 1 && (oldW != screenW || oldH != screenH)) {
                centerX = centerX / oldW * screenW
                centerY = centerY / oldH * screenH
            }
            centerX = clampCenterX(centerX)
            centerY = centerY.coerceIn(minCenterY(), maxCenterY())
            applySide(sideFor(centerX))
        }
    }

    /** 从持久化的位置恢复球心：上一轮收起动画会把 centerX 移到屏幕外，重新出现时要回到用户摆放的位置。 */
    private fun restoreSavedPosition() {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(PREF_X) && !prefs.contains(PREF_Y) && !prefs.contains(PREF_LEFT)) return
        val xFraction = if (prefs.contains(PREF_X)) {
            prefs.getFloat(PREF_X, 1f)
        } else if (prefs.getBoolean(PREF_LEFT, false)) {
            0f
        } else {
            1f
        }
        val yFraction = prefs.getFloat(PREF_Y, 0.5f)
        centerX = clampCenterX(xFraction * screenW)
        centerY = (screenH * yFraction).coerceIn(minCenterY(), maxCenterY())
        applySide(sideFor(centerX))
    }

    /** 旋转 / 分辨率变化后把视口、球窗口位置和面板窗口尺寸都刷新到新屏幕。 */
    private fun applyViewportChange() {
        if (composeView == null && panelView == null) return
        refreshViewport()
        updateWindow()
        val pv = panelView
        val pp = panelParams
        if (pv != null && pp != null) {
            val w = panelWidth()
            panelWidthPx = w
            pp.width = w
            if (!_panelClosing.value) {
                if (panelMotion?.isRunning == true) {
                    animatePanelIn()
                } else {
                    val fx = panelFinalX(w)
                    panelX = fx.toFloat()
                    pp.x = fx
                    pp.y = computePanelY()
                    VaporAccessibilityServiceOverlayBridge.update(pv, pp)
                }
            }
        }
    }

    private fun saveDock() = saveDockAt(centerX)

    /** 记住球心位置（按屏幕比例存，换分辨率 / 旋转后仍能还原到相近位置）。 */
    private fun saveDockAt(cx: Float) {
        runCatching {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(PREF_LEFT, cx <= screenW / 2f)
                .putFloat(PREF_X, (cx / screenW).coerceIn(0f, 1f))
                .putFloat(PREF_Y, (centerY / screenH).coerceIn(0f, 1f))
                .apply()
        }
    }

    private fun computeGeometry(): OverlayGeometry {
        val ball = dp(58).toFloat()
        val hit = dp(64)
        val cx = centerX
        val cy = centerY
        return OverlayGeometry(
            width = hit,
            height = hit,
            x = (cx - hit / 2f).roundToInt(),
            y = (cy - hit / 2f).roundToInt(),
            centerX = hit / 2f,
            centerY = hit / 2f,
            ballSizePx = ball,
            sideIsLeft = cx <= screenW / 2f,
            expanded = false,
        )
    }

    private fun ballWindowFlags(): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        // 藏在胶囊底下保活 / Agent 正在注入主屏手势：整窗不可见也不接收触摸，点击和滑动直接穿透到底层主屏应用。
        if (ballRetired || injectionShieldActive) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return flags
    }

    /**
     * 胶囊窗口 flags：Agent 注入主屏手势期间同样整窗触摸穿透，避免吃掉落在胶囊区域里的主屏操作。
     * 只有前台「追加」输入栏展开时才去掉 FLAG_NOT_FOCUSABLE（接收软键盘输入），其余时间不可获焦、不抢返回键。
     */
    private fun panelWindowFlags(): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!_supplementOpen.value) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (injectionShieldActive) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return flags
    }

    /** 切换「Agent 注入手势 → 悬浮球 / 胶囊触摸穿透」：立刻把新 flags 写回两个窗口，结束时恢复可触摸。 */
    private fun setInjectionShield(active: Boolean) {
        if (injectionShieldActive == active) return
        injectionShieldActive = active
        if (active) {
            // 注入前系统会先等用户空闲；若恰好残留拖动状态，先清掉，避免窗口切成不可触摸后拖动停不下来。
            if (isDragging) {
                isDragging = false
                _dragging.value = false
            }
            if (panelDragging) panelDragging = false
        }
        updateWindow()
        val view = panelView
        val params = panelParams
        if (view != null && params != null) {
            val flags = panelWindowFlags()
            if (params.flags != flags) {
                params.flags = flags
                VaporAccessibilityServiceOverlayBridge.update(view, params)
            }
        }
    }

    private fun buildWindowParams(geom: OverlayGeometry): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            geom.width,
            geom.height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            ballWindowFlags(),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = geom.x
            y = geom.y
        }
    }

    private fun updateWindow() {
        val geom = computeGeometry()
        if (_geometry.value != geom) _geometry.value = geom
        if (_sideLeft.value != geom.sideIsLeft) _sideLeft.value = geom.sideIsLeft
        syncAtScreenEdge()
        val cv = composeView ?: return
        val p = ballParams ?: return
        if (attached) {
            // 复用同一份 LayoutParams：只改位置 / 尺寸 / flags，减少拖动时每帧的分配。
            p.width = geom.width
            p.height = geom.height
            p.x = geom.x
            p.y = geom.y
            p.flags = ballWindowFlags()
            VaporAccessibilityServiceOverlayBridge.update(cv, p)
        }
    }

    /** 拖动中的窗口位置提交合并到下一帧 vsync：一帧只 updateViewLayout 一次，手指再快也不会排队卡顿。 */
    private fun scheduleWindowUpdate() {
        if (framePending) return
        framePending = true
        choreographer.postFrameCallback(frameCallback)
    }

    /** 贴边停靠时球心的 X：球心压到屏幕边缘外侧 [edgeSinkPx]（比正好压线再往屏外一点），只露靠里的小半颗球。 */
    private fun edgeCenterX(): Float = if (side == EdgeSide.LEFT) -edgeSinkPx() else screenW + edgeSinkPx()

    /** 完全藏到屏幕外时球心的 X：在贴边停靠位置的基础上再往外藏半个球宽。 */
    private fun hiddenEdgeCenterX(): Float {
        val halfBall = halfBallPx()
        val sink = edgeSinkPx()
        return if (side == EdgeSide.LEFT) -sink - halfBall else screenW + sink + halfBall
    }

    /** 统一的挤动位移画刷（ValueAnimator 走系统 vsync）：x 位移 + 透明度 + 缓动都由这里完成。 */
    private fun animateBall(
        fromX: Float,
        toX: Float,
        durationMs: Long,
        fromAlpha: Float = 1f,
        toAlpha: Float = 1f,
        interpolator: TimeInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f),
        onEnd: (() -> Unit)? = null,
    ) {
        cancelMotion()
        val view = composeView
        centerX = fromX
        if (view != null) view.alpha = fromAlpha
        updateWindow()
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            this.interpolator = interpolator
        }
        var cancelled = false
        anim.addUpdateListener { va ->
            val t = va.animatedValue as Float
            centerX = fromX + (toX - fromX) * t
            if (view != null) view.alpha = fromAlpha + (toAlpha - fromAlpha) * t
            updateWindow()
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (motionAnimator === anim) motionAnimator = null
                if (!cancelled) onEnd?.invoke()
            }
        })
        motionAnimator = anim
        anim.start()
    }

    private fun cancelMotion() {
        val anim = motionAnimator
        motionAnimator = null
        anim?.cancel()
    }

    /**
     * 带初速度的阻尼弹簧滑行（解析解逐帧采样，走系统 vsync）：
     * x(t) = toX + e^{-ζωt}·(d0·cos(ωd·t) + c·sin(ωd·t))，ωd = ω·√(1-ζ²)。
     * 用于松手后「磁吸」回边缘和入场滑入：会保留甩动速度、在边缘有极轻的回弹（ζ≈0.7 只过冲几个 dp），
     * 比固定时长缓动更跟手。透明度按“先快后慢”在整段内淡入淡出。
     */
    private fun animateSpring(
        fromX: Float,
        toX: Float,
        initialVelocity: Float,
        omega: Float = 22f,
        dampingRatio: Float = 0.72f,
        fromAlpha: Float = 1f,
        toAlpha: Float = 1f,
        onEnd: (() -> Unit)? = null,
    ) {
        cancelMotion()
        val view = composeView
        centerX = fromX
        if (view != null) view.alpha = fromAlpha
        updateWindow()
        val zeta = dampingRatio.coerceIn(0.2f, 1f)
        val wd = omega * sqrt(1f - zeta * zeta)
        val decay = zeta * omega
        val d0 = fromX - toX
        val c = (initialVelocity + decay * d0) / wd
        val amp = hypot(d0.toDouble(), c.toDouble()).toFloat().coerceAtLeast(0.001f)
        // 包络衰减到 0.4px 以下即可认为停稳，限制在 300~620ms，避免长距离拖拽回弹拖沓。
        val settleSec = ln(amp / 0.4f) / decay
        val durationMs = (settleSec * 1000f).toLong().coerceIn(300L, 620L)
        val safeHalf = dp(29 + 6).toFloat()
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = null
        }
        var cancelled = false
        anim.addUpdateListener { va ->
            val frac = va.animatedValue as Float
            val t = frac * durationMs / 1000f
            val disp = exp(-decay * t) * (d0 * cos(wd * t) + c * sin(wd * t))
            centerX = (toX + disp).coerceIn(-safeHalf, screenW + safeHalf)
            if (view != null) {
                val at = frac.coerceIn(0f, 1f)
                view.alpha = fromAlpha + (toAlpha - fromAlpha) * (1f - (1f - at) * (1f - at))
            }
            updateWindow()
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (motionAnimator === anim) motionAnimator = null
                if (!cancelled) {
                    centerX = toX
                    if (view != null) view.alpha = toAlpha
                    updateWindow()
                    onEnd?.invoke()
                }
            }
        })
        motionAnimator = anim
        anim.start()
    }

    private fun hapticTick() {
        runCatching { composeView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }

    /** 点按反馈：比拖动起手的 CLOCK_TICK 更明确的轻点一下。 */
    private fun hapticTap() {
        runCatching { composeView?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK) }
    }

    /**
     * 悬浮球贴边半藏时正好落在系统的边缘返回手势区里：手势导航下从球上起手拖动会被系统拦成「返回」。
     * 把球窗口整块从系统手势识别中排除，拖动事件就能完整回到球自己手里。
     */
    private fun applyGestureExclusion(view: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return
        runCatching { view.systemGestureExclusionRects = listOf(Rect(0, 0, w, h)) }
    }

    private suspend fun ensureShown(mode: OverlayBallMode, animateIn: Boolean = false) {
        if (currentMode != mode || panelOpen) return
        // 用户点了「隐藏」：本轮不再把球挂回来（主循环仍会持续调用本函数，由这里挡住）。
        if (userHidden) return
        if (attached && composeView?.isAttachedToWindow == true) return
        if (hiding) return
        composeView?.let { cleanupView(it) }
        refreshViewport()
        // 球出现在上一次记住的自由位置（拖动松手 / 胶囊收纳都会写进去），而不是固定贴边。
        restoreSavedPosition()
        val targetX = clampCenterX(centerX)
        centerX = targetX
        applySide(sideFor(targetX))
        // 入场从最近的屏幕边缘滑入到目标位置。
        val fromX = if (animateIn) hiddenEdgeCenterX() else targetX
        if (animateIn) centerX = fromX
        ballRetired = false
        _ballOnShow.value = true
        val geom = computeGeometry()
        _geometry.value = geom
        _sideLeft.value = geom.sideIsLeft
        syncAtScreenEdge()

        val owner = OverlayLifecycleOwner()
        val view = ComposeView(app).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            // 悬浮球是云朵 Logo：永远不透明，进出场只做滑入 / 滑出（靠移到屏幕外隐藏，不做 alpha 渐隐）。
            alpha = 1f
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> applyGestureExclusion(v) }
            setContent { ForegroundBallOverlayContent(this@ForegroundBallController) }
        }
        owner.attach()
        val params = buildWindowParams(geom)
        val added = VaporAccessibilityServiceOverlayBridge.add(view, params)
        if (!added) {
            runCatching { view.disposeComposition() }
            runCatching { owner.dispose() }
            return
        }
        ballParams = params
        applyGestureExclusion(view)
        lifecycleOwner = owner
        composeView = view
        attached = true
        hiding = false
        if (watchJob?.isActive != true || watcherMode != mode) startWatcher(mode)
        // 悬浮球不再注册 OverlayOcclusion：读屏（applicationOnly 已排除无障碍悬浮窗）和截屏都不再把球临时隐藏，
        // 避免前台操作时每读一次界面 / 截一次图球就闪一下、消失一下；球始终常驻。
        // 给模型看的截屏由无障碍服务按底层窗口画面补齐浮层矩形（VaporAccessibilityService.captureOverlayFreeScreenBitmap），
        // 模型看到的是球 / 胶囊底下的真实界面，不需要把球真的藏起来。
        if (animateIn) {
            // 等首帧 layout 完成再滑入：新建 ComposeView 首帧合成要几帧，立刻起动画的话第一帧画出来时球已经滑到一半。
            view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, left: Int, top: Int, right: Int, bottom: Int, oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) {
                    if (v.width <= 0 || v.height <= 0) return
                    v.removeOnLayoutChangeListener(this)
                    // post 到下一轮消息再起动画：不在 layout 回调里直接 updateViewLayout，避免重入。
                    v.post {
                        if (composeView === v && attached && !hiding && !panelOpen && currentMode != null && motionAnimator == null) {
                            animateSpring(
                                fromX = fromX,
                                toX = targetX,
                                initialVelocity = 0f,
                                omega = 24f,
                                dampingRatio = 0.66f,
                            )
                        }
                    }
                }
            })
        }
    }

    private fun isBallOnWindow(): Boolean = attached && composeView?.isAttachedToWindow == true

    /** 悬浮窗显示期间监视：只在任务结束 / 对应屏幕会话被关掉 / 被 Vapor 界面或总开关隐藏时收起。 */
    private fun startWatcher(mode: OverlayBallMode) {
        watchJob?.cancel()
        watcherMode = mode
        watchJob = scope.launch {
            while (isActive && currentMode == mode) {
                delay(650L)
                // 面板打开期间由用户操作，跳过自动收起，避免接管中被误关。
                if (panelOpen) continue
                // 总开关被关掉，或用户回到了 Vapor 界面：不再自动补挂悬浮球（主循环会把 currentMode 切到 null）。
                if (!ForegroundBallHost.enabledFlow.value || ForegroundBallHost.vaporUiForegroundFlow.value) continue
                // 用户手动点了「隐藏」：不要自动补挂回来（本轮不再显示）。
                if (userHidden) continue
                if (mode == OverlayBallMode.FOREGROUND) {
                    val run = AgentRunControl.state.value
                    if (!run.active || !ForegroundOverlayBus.state.value.active) continue
                    // 无障碍服务重连 / 系统回收悬浮窗后 attached 可能残留 true：只要窗口已不在就重新挂上，保证球常驻显示。
                    if (!isBallOnWindow() && !hiding) ensureShown(OverlayBallMode.FOREGROUND, animateIn = true)
                } else {
                    val virt = VirtualDisplayOverlayBus.state.value
                    val manager = VirtualDisplayManager.get(app)
                    val env = BallEnvironment(
                        enabled = true,
                        vaporUiForeground = false,
                        sessions = manager.sessionsFlow.value,
                        runningConversations = ConversationRunState.runningIds.value,
                    )
                    if (virt.active) {
                        val id = virt.sessionId
                        // 虚拟屏会话已经彻底关闭：清掉这条总线记录；若还有别的会话在用虚拟屏，球继续保留。
                        if (id != null && manager.info(id) == null) {
                            VirtualDisplayOverlayBus.dismiss()
                            val stillInUse = env.copy(sessions = manager.sessionsFlow.value)
                                .anySessionUsingVirtualScreen(VirtualDisplayOverlayBus.state.value)
                            if (!stillInUse) continue
                        }
                    } else if (!env.anySessionUsingVirtualScreen(virt)) {
                        continue
                    }
                    if (!isBallOnWindow() && !hiding) ensureShown(OverlayBallMode.VIRTUAL, animateIn = true)
                }
            }
        }
    }

    private fun hideOverlay(keepWatcher: Boolean = false, animateOut: Boolean = false, onHidden: (() -> Unit)? = null) {
        isDragging = false
        _dragging.value = false
        cancelMotion()
        if (animateOut && attached && composeView != null && !hiding) {
            hiding = true
            val viewToRemove = composeView
            val fromX = centerX
            // 自由摆放的球收起时：朝离它最近的那一侧屏幕边缘滑出。
            applySide(sideFor(fromX))
            val targetX = hiddenEdgeCenterX()
            animateBall(
                fromX = fromX,
                toX = targetX,
                durationMs = 190L,
                interpolator = PathInterpolator(0.3f, 0f, 0.8f, 0.15f),
            ) {
                hiding = false
                if (!keepWatcher) {
                    watchJob?.cancel()
                    watchJob = null
                }
                if (viewToRemove != null && composeView === viewToRemove) cleanupView(viewToRemove)
                onHidden?.invoke()
            }
            return
        }
        hiding = false
        if (!keepWatcher) {
            watchJob?.cancel()
            watchJob = null
        }
        val view = composeView
        if (view != null) {
            hideIme(view)
            cleanupView(view)
        }
        onHidden?.invoke()
    }

    private fun cleanupView(view: ComposeView) {
        VaporAccessibilityServiceOverlayBridge.remove(view)
        runCatching { view.disposeComposition() }
        val owner = lifecycleOwner
        lifecycleOwner = null
        composeView = null
        ballParams = null
        attached = false
        ballRetired = false
        _ballOnShow.value = false
        runCatching { owner?.dispose() }
    }

    private fun hideIme(view: View?) {
        if (view == null) return
        runCatching {
            app.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
        }
        runCatching { view.clearFocus() }
    }

    internal fun onBallTap() {
        // Agent 注入手势的按点即便漏到球窗口，也绝不当作点球打开胶囊。
        if (hiding || panelOpen || currentMode == null || VaporAccessibilityService.isInjectingGesture()) return
        hapticTap()
        openPanel()
    }

    /**
     * 胶囊滑出并完全盖住贴边球之后：球窗口留在原地保活（不可见 + 不拦截触摸），
     * 收起胶囊时直接把它露出来，不再 removeView + 新建 ComposeView + 重新滑入——那中间有几帧是空的，看着就是闪。
     */
    private fun retireBallForPanel() {
        val v = composeView ?: return
        if (!attached || ballRetired) return
        ballRetired = true
        _ballOnShow.value = false
        v.alpha = 0f
        v.visibility = View.INVISIBLE
        updateWindow()
    }

    /** 收起胶囊时把保活的球露出来（球一直在贴边原位，胶囊滑走后自然显出）。 */
    private fun revealBallUnderPanel() {
        val v = composeView ?: return
        if (!attached) return
        val changed = ballRetired || v.visibility != View.VISIBLE || v.alpha != 1f
        ballRetired = false
        _ballOnShow.value = true
        v.alpha = 1f
        v.visibility = View.VISIBLE
        if (changed) updateWindow()
    }

    /** 点球：球先快速滑到最近一侧边缘，同时胶囊从同侧边缘水平滑出、滑入完成后把球遮在底下保活。 */
    private fun openPanel() {
        if (panelOpen || currentMode == null) return
        cancelMotion()
        val dockSide = sideFor(centerX)
        applySide(dockSide)
        val targetX = edgeCenterX()
        val startX = centerX
        if (kotlin.math.abs(startX - targetX) > 0.5f) {
            // 自由摆放的球被点开：球先快速滑到最近边缘，与从同侧滑出的胶囊会合（贴边时原地不动）。
            animateBall(
                fromX = startX,
                toX = targetX,
                durationMs = 160L,
                interpolator = PathInterpolator(0.2f, 0.7f, 0.25f, 1f),
            )
        } else {
            composeView?.alpha = 1f
            updateWindow()
        }
        saveDockAt(targetX)
        panelOpen = true
        if (!showPanel()) {
            // 胶囊没挂出来（无障碍服务正在重连等）：球保持可见，不播任何滑出动画。
            panelOpen = false
            return
        }
    }

    /** 胶囊宽度上限 336dp：多出「隐藏」按钮后仍给阶段文案留出约一行完整小字的空间（与 [CapsuleWidth] 一致）。 */
    private fun panelWidth(): Int = (screenW - dp(24)).coerceAtMost(dp(336)).coerceAtLeast(dp(200))

    /** 胶囊靠球那一侧的一端收进屏幕边缘：左停靠贴 x=0，右停靠贴屏幕右缘。 */
    private fun panelFinalX(width: Int): Int =
        if (side == EdgeSide.LEFT) 0 else (screenW - width).coerceAtLeast(0)

    private fun panelOffscreenX(width: Int): Int =
        if (side == EdgeSide.LEFT) -width else screenW

    private fun panelTopLimit(): Int {
        val res = app.resources
        val statusId = res.getIdentifier("status_bar_height", "dimen", "android")
        val statusH = if (statusId > 0) res.getDimensionPixelSize(statusId) else dp(32)
        return statusH + dp(8)
    }

    /**
     * 胶囊主行（56dp）与球同高：顶部 = 球心 - 28dp。
     * 展开步骤时只向下长高，顶部和 X 位置都不动（所以这里只看球心，不看胶囊当前高度）。
     */
    private fun computePanelY(): Int {
        val top = panelTopLimit()
        // 「追加」输入栏展开期间胶囊临时停在最上方，把下半屏让给软键盘，输入结束后再回到球旁边。
        if (_supplementOpen.value) return top
        // 虚拟屏模式的胶囊展开后是 3 倍胶囊主行高度（168dp）+ 1dp 分割线的步骤 / 画面区，
        // 计算顶部上限时把这部分算进去，保证整条胶囊展开后也落在屏内。
        val previewExtra = if (currentMode == OverlayBallMode.VIRTUAL) dp(169) else 0
        val bottom = (screenH - dp(56) - previewExtra - dp(10)).coerceAtLeast(top)
        val anchor = (centerY - dp(28)).roundToInt()
        return anchor.coerceIn(top, bottom)
    }

    private fun cancelPanelMotion() {
        val anim = panelMotion
        panelMotion = null
        anim?.cancel()
    }

    /** 胶囊从球所在的这一侧边缘水平滑出来（强调减速，一次到位、不回弹不拖尾）。 */
    private fun animatePanelIn() {
        val v = panelView ?: return
        val p = panelParams ?: return
        val w = panelWidthPx
        val from = panelOffscreenX(w).toFloat()
        val to = panelFinalX(w).toFloat()
        cancelPanelMotion()
        panelX = from
        p.x = from.roundToInt()
        VaporAccessibilityServiceOverlayBridge.update(v, p)
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PANEL_IN_MS
            interpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        }
        var cancelled = false
        anim.addUpdateListener { va ->
            val t = va.animatedValue as Float
            panelX = from + (to - from) * t
            val pv = panelView ?: return@addUpdateListener
            val pp = panelParams ?: return@addUpdateListener
            pp.x = panelX.roundToInt()
            VaporAccessibilityServiceOverlayBridge.update(pv, pp)
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (panelMotion === anim) panelMotion = null
                if (!cancelled) {
                    panelX = to
                    panelParams?.let { pp ->
                        pp.x = to.roundToInt()
                        panelView?.let { pv -> VaporAccessibilityServiceOverlayBridge.update(pv, pp) }
                    }
                    retireBallForPanel()
                }
            }
        })
        panelMotion = anim
        anim.start()
    }

    /** 胶囊水平弹簧滑到 [to]：入场滑出、拖拽松手吸附边缘共用；ζ≈0.93 基本不回弹。 */
    private fun springPanel(from: Float, to: Float, initialVelocity: Float) {
        val v = panelView ?: return
        val p = panelParams ?: return
        cancelPanelMotion()
        panelX = from
        p.x = from.roundToInt()
        VaporAccessibilityServiceOverlayBridge.update(v, p)
        val omega = 26f
        val zeta = 0.93f
        val wd = omega * sqrt(1f - zeta * zeta)
        val d0 = from - to
        val c = (initialVelocity + zeta * omega * d0) / wd
        val decay = zeta * omega
        val amp = hypot(d0.toDouble(), c.toDouble()).toFloat().coerceAtLeast(1f)
        val stable = (ln(amp / 0.5f) / decay * 1000f).coerceIn(260f, 520f)
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = stable.toLong()
            interpolator = null
        }
        var cancelled = false
        anim.addUpdateListener { va ->
            val frac = va.animatedValue as Float
            val t = frac * stable / 1000f
            val e = exp((-decay * t).toDouble()).toFloat()
            panelX = to + e * (d0 * cos(wd * t) + c * sin(wd * t))
            val pv = panelView ?: return@addUpdateListener
            val pp = panelParams ?: return@addUpdateListener
            pp.x = panelX.roundToInt()
            VaporAccessibilityServiceOverlayBridge.update(pv, pp)
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (panelMotion === anim) panelMotion = null
                if (!cancelled) {
                    panelX = to
                    val pv = panelView ?: return
                    val pp = panelParams ?: return
                    pp.x = to.roundToInt()
                    VaporAccessibilityServiceOverlayBridge.update(pv, pp)
                }
            }
        })
        panelMotion = anim
        anim.start()
    }

    /** 收起胶囊：沿 X 轴向来的那一侧边缘滑回去（只留这一条动画，不再叠一层 view alpha 淡出）。 */
    private fun animatePanelOut(onEnd: () -> Unit = {}) {
        val v = panelView
        val p = panelParams
        if (v == null || p == null) {
            onEnd()
            return
        }
        cancelPanelMotion()
        val from = panelX
        val to = panelOffscreenX(panelWidthPx).toFloat()
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PANEL_OUT_MS
            interpolator = PathInterpolator(0.4f, 0f, 1f, 1f)
        }
        var cancelled = false
        anim.addUpdateListener { va ->
            val t = va.animatedValue as Float
            panelX = from + (to - from) * t
            val pv = panelView ?: return@addUpdateListener
            val pp = panelParams ?: return@addUpdateListener
            pp.x = panelX.roundToInt()
            VaporAccessibilityServiceOverlayBridge.update(pv, pp)
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (panelMotion === anim) panelMotion = null
                if (!cancelled) {
                    panelX = to
                    val pv = panelView
                    val pp = panelParams
                    if (pv != null && pp != null) {
                        pp.x = to.roundToInt()
                        VaporAccessibilityServiceOverlayBridge.update(pv, pp)
                    }
                    onEnd()
                }
            }
        })
        panelMotion = anim
        anim.start()
    }

    private fun showPanel(preview: Boolean = false): Boolean {
        if (!panelOpen || panelView != null) return false
        refreshViewport()
        val owner = OverlayLifecycleOwner()
        val capsuleW = panelWidth()
        val compose = ComposeView(app).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            // 「追加」输入栏展开时窗口临时可获焦接收软键盘：返回键先收起输入栏，不把按键漏给底层应用。
            isFocusable = true
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                if (_supplementOpen.value && keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                    if (event.action == android.view.KeyEvent.ACTION_UP) closeSupplementInput()
                    true
                } else {
                    false
                }
            }
            // 点胶囊以外的任何地方：收起追加输入栏（若展开），否则胶囊沿原路滑回屏幕边缘，只保留贴边悬浮球。
            // 注意这里只收起「展开的胶囊面板」，不会把悬浮球本身收掉，所以主屏照常可用。
            var swallowTouch = false
            setOnTouchListener { _, event ->
                // Agent 通过无障碍 dispatchGesture 注入的按点一律不落到胶囊上：既不会误触暂停 / 停止按钮，
                // 也不会被当成“用户点了外面”。窗口本身在注入期间已切成触摸穿透，这里兜底拦住极短竞态漏进来的事件。
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    swallowTouch = VaporAccessibilityService.isInjectingGesture()
                }
                if (swallowTouch || VaporAccessibilityService.isInjectingGesture()) return@setOnTouchListener true
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    val now = android.os.SystemClock.uptimeMillis()
                    // 刚滑出的一瞬间忽略残留的 outside 事件，避免卡片刚出现就被自己关掉。
                    val settled = now - panelShownAt >= 200L
                    // Agent 注入的点击同样会作为「窗口外触摸」送到这里：
                    // 不滤掉的话，胶囊一打开就会在 Agent 下一次点击时被当成“点了外面”立刻收起，看起来就是闪掉。
                    val injecting = VaporAccessibilityService.isInjectingGesture()
                    val recentForegroundTap = now - ForegroundOverlayBus.state.value.lastActionAt < 360L
                    if (settled && !injecting && !recentForegroundTap) {
                        when {
                            preview -> closePreviewPanel()
                            // 追加输入栏展开时，点外面先收起输入栏（收回键盘），胶囊保持打开。
                            _supplementOpen.value -> closeSupplementInput()
                            else -> closePanel()
                        }
                    }
                    true
                } else {
                    false
                }
            }
            setContent {
                if (preview) {
                    CapsulePreviewOverlayContent(this@ForegroundBallController)
                } else {
                    OverlayTaskPanelContent(this@ForegroundBallController)
                }
            }
        }
        owner.attach()
        // 小胶囊窗口：只有胶囊这么大、不占全屏；FLAG_NOT_TOUCH_MODAL 让胶囊之外的触摸照常落到下面的应用上。
        // FLAG_WATCH_OUTSIDE_TOUCH：监听胶囊窗口之外的点击（ACTION_OUTSIDE），用来点外面即收回边缘；
        // FLAG_NOT_TOUCH_MODAL 保证胶囊之外的触摸仍照常落到下面的应用上，不挡主屏操作；
        // Agent 注入手势期间由 panelWindowFlags() 叠加 FLAG_NOT_TOUCHABLE，整窗触摸穿透，不挡主屏任何位置。
        val flags = panelWindowFlags()
        val params = WindowManager.LayoutParams(
            capsuleW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = panelOffscreenX(capsuleW)
            y = computePanelY()
        }
        val added = VaporAccessibilityServiceOverlayBridge.add(compose, params)
        if (!added) {
            runCatching { compose.disposeComposition() }
            runCatching { owner.dispose() }
            panelOpen = false
            panelPreview = false
            return false
        }
        panelPreview = preview
        panelShownAt = android.os.SystemClock.uptimeMillis()
        panelWidthPx = capsuleW
        panelX = params.x.toFloat()
        panelDragging = false
        panelOwner = owner
        panelView = compose
        panelComposeView = compose
        panelParams = params
        // 不再给胶囊注册 OverlayOcclusion：前台读屏 / 截屏几乎每步都会 withOverlayHidden，
        // 会把胶囊 alpha 打成 0 停 70ms 再恢复，跑任务时胶囊就会一直一明一灭（球那边之前已经为这个注掉了）。
        // dumpForegroundTree 只取 TYPE_APPLICATION 窗口，本来就滤掉了 TYPE_ACCESSIBILITY_OVERLAY 的胶囊。
        // 等首帧真正 layout 完成再起滑入动画：新建 ComposeView 的首帧合成要几帧，
        // 如果 add 完立刻起值动画，第一帧画出来时窗已经滑过小半程，看起来像“凭空冒出来”。
        var enterStarted = false
        compose.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (enterStarted) return@addOnLayoutChangeListener
            if (v.width <= 0 || v.height <= 0) return@addOnLayoutChangeListener
            enterStarted = true
            // post 到下一轮消息再起动画：不在 layout 回调里直接 updateViewLayout，避免重入。
            v.post {
                if (panelView === v && !panelDragging && !_panelClosing.value) animatePanelIn()
            }
        }
        return true
    }

    /** 点胶囊外面 / 收起胶囊：胶囊沿原路滑回边缘，球一直在贴边原位，胶囊滑走后直接露出。 */
    internal fun closePanel() {
        if (!panelOpen || panelView == null || _panelClosing.value) return
        // 追加输入栏展开时先把窗口恢复成不可获焦并收回软键盘，再滑出收起。
        if (_supplementOpen.value) closeSupplementInput()
        _panelClosing.value = true
        revealBallUnderPanel()
        animatePanelOut { finishClosePanel(reshowBall = true) }
    }

    /**
     * 胶囊里的「隐藏」：收起胶囊，并把贴边保活的悬浮球一起藏到屏幕外，这一轮屏幕操作期间不再出现。
     * 只隐藏悬浮球，不暂停 / 不停止 Agent；回到 Vapor 界面、任务结束或新一轮开始时解除，下次照常显示。
     */
    internal fun hideBall() {
        if (panelPreview) {
            closePreviewPanel()
            return
        }
        if (currentMode == null) return
        userHidden = true
        if (_supplementOpen.value) closeSupplementInput()
        // 球立刻隐去：胶囊滑出的这一小段时间里不会露出底下的球。
        retireBallForPanel()
        if (!panelOpen || panelView == null) {
            panelOpen = false
            hideOverlay(keepWatcher = false, animateOut = false)
            return
        }
        if (_panelClosing.value) return
        _panelClosing.value = true
        animatePanelOut { finishClosePanel(reshowBall = true) }
    }

    /**
     * 前台胶囊的「追加」：展开 / 收起补充指令输入栏。
     * 展开时先暂停 Agent（输入期间不自动操作主屏，提交后由 [AgentRunControl.supplement] 恢复运行），
     * 窗口临时可获焦以接收软键盘输入，并把胶囊挪到屏幕顶部让开键盘；收起后回到球旁边、恢复不可获焦。
     */
    internal fun toggleSupplementInput() {
        if (!panelOpen || panelView == null || _panelClosing.value) return
        if (_supplementOpen.value) {
            closeSupplementInput()
        } else {
            // 输入补充指令期间不自动操作主屏；提交后 supplement() 会恢复运行。
            AgentRunControl.pause()
            _supplementOpen.value = true
            applyPanelInputMode()
        }
    }

    internal fun closeSupplementInput() {
        if (!_supplementOpen.value) return
        _supplementOpen.value = false
        applyPanelInputMode()
    }

    /** 提交补充指令：先收起输入栏（恢复窗口状态 + 收键盘），再交给 Agent 恢复运行并注入指令。 */
    internal fun submitSupplement(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        closeSupplementInput()
        AgentRunControl.supplement(trimmed)
    }

    /** 按「追加」输入栏是否展开刷新胶囊窗口：可获焦 / 位置（屏幕顶部 ↔ 球旁边），关闭时收回软键盘。 */
    private fun applyPanelInputMode() {
        val v = panelView
        val p = panelParams
        val open = _supplementOpen.value
        if (v != null && p != null) {
            p.flags = panelWindowFlags()
            p.y = computePanelY()
            VaporAccessibilityServiceOverlayBridge.update(v, p)
        }
        if (open) {
            // 等窗口切成可获焦并完成布局后，让窗口拿到焦点、弹出软键盘（输入框自己也会稍后再请求一次焦点）。
            v?.postDelayed({
                if (_supplementOpen.value && panelView === v) {
                    runCatching { v.requestFocus() }
                    runCatching {
                        app.getSystemService(InputMethodManager::class.java)?.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            }, 220L)
        } else if (v != null) {
            hideIme(v)
            runCatching { v.clearFocus() }
        }
    }

    /** 任务在胶囊打开时结束：只把胶囊滑出收起，不再弹回悬浮球（结果由通知提醒）。 */
    private fun closePanelForGood() {
        if (!panelOpen) return
        if (panelView == null) {
            panelOpen = false
            panelPreview = false
            _panelClosing.value = false
            _supplementOpen.value = false
            if (!hiding) revealBallUnderPanel()
            return
        }
        if (_panelClosing.value) return
        _panelClosing.value = true
        revealBallUnderPanel()
        animatePanelOut {
            cleanupPanel()
            panelOpen = false
            _panelClosing.value = false
            // 若胶囊关闭期间刚好有真实任务开始（例如预览没关就发起了屏幕操作），补上悬浮球。
            val targetMode = currentMode
            if (targetMode != null && (!attached || composeView?.isAttachedToWindow != true) && !hiding) {
                scope.launch { ensureShown(targetMode, animateIn = true) }
            }
        }
    }

    /** 主界面「胶囊预览」：打开真正的系统悬浮胶囊（不在 Vapor 界面里）；任务运行中则直接打开真实胶囊。 */
    fun showCapsulePreview() {
        if (panelOpen || panelView != null) return
        if (currentMode != null) {
            openPanel()
            return
        }
        hideOverlay(keepWatcher = false, animateOut = false)
        panelPreview = true
        panelOpen = true
        if (!showPanel(preview = true)) {
            panelOpen = false
            panelPreview = false
        }
    }

    /** 关闭预览浮层（点胶囊外面 / 停止 / 接管）：沿边缘滑回去。 */
    internal fun closePreviewPanel() {
        if (!panelOpen || !panelPreview) return
        closePanelForGood()
    }

    private fun finishClosePanel(reshowBall: Boolean) {
        cleanupPanel()
        panelOpen = false
        _panelClosing.value = false
        // 用户点了「隐藏」（userHidden）：收起胶囊后不再把球露出来，直接把保活的球窗口收掉。
        if (userHidden) {
            if (currentMode != null && composeView != null) hideOverlay(keepWatcher = false, animateOut = false)
            return
        }
        if (!reshowBall) return
        val targetMode = currentMode ?: return
        cancelMotion()
        hiding = false
        if (attached && composeView?.isAttachedToWindow == true) {
            // 球窗口一直在胶囊底下保活：直接露出来，不再重建 ComposeView / 重新滑入（省掉中间断帧的闪）。
            revealBallUnderPanel()
            return
        }
        composeView?.let { cleanupView(it) }
        scope.launch { ensureShown(targetMode, animateIn = true) }
    }

    private fun dropPanelImmediately() {
        _panelClosing.value = false
        if (panelView != null) cleanupPanel()
        panelOpen = false
        if (!hiding) revealBallUnderPanel()
    }

    private fun cleanupPanel() {
        cancelPanelMotion()
        panelDragging = false
        panelPreview = false
        _supplementOpen.value = false
        val view = panelView
        val compose = panelComposeView
        val owner = panelOwner
        panelView = null
        panelComposeView = null
        panelOwner = null
        panelParams = null
        if (view != null) {
            if (compose != null) {
                runCatching { compose.clearFocus() }
                hideIme(compose)
            }
            VaporAccessibilityServiceOverlayBridge.remove(view)
            runCatching { compose?.disposeComposition() }
        }
        runCatching { owner?.dispose() }
    }

    internal fun beginDrag() {
        // 面板打开 / 球正在滑出收起（含任务刚结束，currentMode 已为 null）时不允许拖拽接管动画：
        // 否则 cancelMotion 会让滑出动画的 onEnd 不执行，球被拖住留在屏幕上变成一颗点不动的“死球”。
        // Agent 正在注入手势时也不接管：模型在主屏上的滑动不能把球拖走。
        if (panelOpen || hiding || currentMode == null || VaporAccessibilityService.isInjectingGesture()) return
        cancelMotion()
        isDragging = true
        _dragging.value = true
        composeView?.alpha = 1f
        hapticTick()
    }

    /**
     * 拖动跟手：按每一帧手指位移的**增量**累加球心，不读屏幕绝对坐标。
     * 窗口是跟着手指一起挪的，用 rawX 这类绝对坐标减按下点，基准会被窗口自身挪动带着走，
     * 球就会在原位来回抖、拖不动；只累计增量则和窗口位置无关。
     */
    internal fun dragBy(dx: Float, dy: Float) {
        if (!isDragging || panelOpen) return
        // 自由摆放：球心跟手但不允许拖出屏幕（完整球体始终留在屏内）。
        centerX = clampCenterX(centerX + dx)
        centerY = (centerY + dy).coerceIn(minCenterY(), maxCenterY())
        scheduleWindowUpdate()
    }

    /** 松手：球就停在手指放开的位置（不再强制吸回边缘），位置持久化；下次出现还在这个位置。 */
    internal fun endDrag() {
        if (!isDragging) return
        isDragging = false
        _dragging.value = false
        val landedSide = sideFor(centerX)
        applySide(landedSide)
        saveDock()
        updateWindow()
        hapticTick()
    }

    /** 按住胶囊（不落在按钮 / 阶段行上的起手也算）：接管位置，1:1 跟手拖动；入场动画途中也能直接抓住。 */
    internal fun beginPanelDrag() {
        // 追加输入栏展开期间胶囊固定在屏幕顶部让开键盘，不允许拖走（否则会被键盘盖住）。
        if (!panelOpen || panelView == null || _panelClosing.value || _supplementOpen.value || VaporAccessibilityService.isInjectingGesture()) return
        val pp = panelParams ?: return
        cancelPanelMotion()
        // 入场动画途中被抓住：立刻把球转入保活隐藏，避免拖走胶囊时旧位置还露出一颗球。
        retireBallForPanel()
        panelDragging = true
        panelDragBaseX = panelX
        panelDragBaseY = pp.y.toFloat()
        panelDragTravelX = 0f
        hapticTick()
    }

    /** 胶囊跟手移动：按起手位置 + 手指位移绝对定位，不累计误差；X 限制在屏内，Y 限制在状态栏下方到屏底。 */
    internal fun dragPanelBy(dx: Float, dy: Float) {
        if (!panelDragging) return
        val v = panelView ?: return
        val pp = panelParams ?: return
        val w = panelWidthPx
        val maxX = (screenW - w).coerceAtLeast(0).toFloat()
        val top = panelTopLimit()
        val h = v.height.takeIf { it > 0 } ?: dp(56)
        val maxY = (screenH - h - dp(8)).coerceAtLeast(top)
        panelX = (panelDragBaseX + dx).coerceIn(0f, maxX)
        panelDragTravelX = maxOf(panelDragTravelX, kotlin.math.abs(dx))
        pp.x = panelX.roundToInt()
        pp.y = (panelDragBaseY + dy).coerceIn(top.toFloat(), maxY.toFloat()).roundToInt()
        VaporAccessibilityServiceOverlayBridge.update(v, pp)
    }

    /**
     * 松手：按甩动速度 / 胶囊中心决定吸附到左缘还是右缘，带初速度弹簧滑回边缘；
     * 悬浮球随后在胶囊主行同高的位置回到同一侧边缘（球心 Y 同步到胶囊主行中心并持久化）。
     */
    internal fun endPanelDrag(velocityX: Float) {
        if (!panelDragging) return
        panelDragging = false
        val pp = panelParams ?: return
        if (panelView == null || _panelClosing.value) return
        val w = panelWidthPx
        val maxX = (screenW - w).coerceAtLeast(0).toFloat()
        val capsuleCenter = panelX + w / 2f
        val minY = dp(36).toFloat()
        val maxY = (screenH - dp(36)).toFloat().coerceAtLeast(minY)
        // 抓住胶囊甩向屏幕边缘，或把它拖到贴住某侧屏幕边缘后松手：直接收纳（滑回边缘，只留悬浮球）。
        val stowFling = dp(480).toFloat()
        val edgeSnap = dp(8).toFloat()
        val atLeft = panelX <= edgeSnap
        val atRight = panelX >= maxX - edgeSnap
        val flungToEdge = kotlin.math.abs(velocityX) > stowFling
        val placedOnEdge = panelDragTravelX > dp(28) && (atLeft || atRight)
        if (flungToEdge || placedOnEdge) {
            side = when {
                velocityX < -stowFling -> EdgeSide.LEFT
                velocityX > stowFling -> EdgeSide.RIGHT
                atLeft && !atRight -> EdgeSide.LEFT
                atRight && !atLeft -> EdgeSide.RIGHT
                capsuleCenter < screenW / 2f -> EdgeSide.LEFT
                else -> EdgeSide.RIGHT
            }
            _dockedLeft.value = side == EdgeSide.LEFT
            centerY = (pp.y + dp(28)).toFloat().coerceIn(minY, maxY)
            centerX = edgeCenterX()
            saveDock()
            // 保活的球窗口跟着挪到新边缘 / 新高度再露出来：胶囊滑回边缘时正好缩回这颗球。
            updateWindow()
            revealBallUnderPanel()
            closePanel()
            return
        }
        val fling = dp(300).toFloat()
        side = when {
            velocityX < -fling -> EdgeSide.LEFT
            velocityX > fling -> EdgeSide.RIGHT
            capsuleCenter < screenW / 2f -> EdgeSide.LEFT
            else -> EdgeSide.RIGHT
        }
        _dockedLeft.value = side == EdgeSide.LEFT
        centerY = (pp.y + dp(28)).toFloat().coerceIn(minY, maxY)
        centerX = edgeCenterX()
        saveDock()
        // 保活的球窗口跟着挪到胶囊吸附的那一侧（仍隐藏），之后收起胶囊时直接在正确的位置露出。
        updateWindow()
        val maxVelocity = dp(3600).toFloat()
        springPanel(
            from = panelX,
            to = panelFinalX(w).toFloat(),
            initialVelocity = velocityX.coerceIn(-maxVelocity, maxVelocity),
        )
    }

    internal fun togglePause() {
        if (AgentRunControl.state.value.phase == RunPhase.PAUSED) {
            // 暂停中直接点「继续」：先把追加输入栏收起（恢复窗口状态 + 收键盘），再恢复运行。
            if (_supplementOpen.value) closeSupplementInput()
            AgentRunControl.resume()
        } else {
            AgentRunControl.pause()
        }
    }

    internal fun stopTask() {
        if (_supplementOpen.value) closeSupplementInput()
        AgentRunControl.stop()
    }

    internal fun returnToVapor(autoTakeover: Boolean = true) {
        val targetMode = currentMode
        cancelMotion()
        hiding = false
        val virtualSessionId = VirtualDisplayOverlayBus.state.value.sessionId
        // 虚拟屏接管：胶囊沿边缘平滑滑出，接着只调出「虚拟屏接管」独立界面（VirtualTakeoverActivity），
        // 不打开 Vapor 主界面 / 翻页 / 其它界面；退出该页即回到调出前的应用。
        // autoTakeover=false（点虚拟屏画面）时只进入只读预览，底部再点「接管」才真正接管。
        if (targetMode == OverlayBallMode.VIRTUAL && !virtualSessionId.isNullOrBlank()) {
            val virt = VirtualDisplayOverlayBus.state.value
            val started = runCatching {
                if (panelOpen) closePanelForGood()
                ForegroundOverlayBus.dismiss()
                VirtualDisplayOverlayBus.dismiss()
                if (composeView != null) hideOverlay(keepWatcher = false, animateOut = false)
                app.startActivity(VirtualTakeoverActivity.intent(app, virtualSessionId, autoTakeover))
            }.isSuccess
            if (!started) {
                // 拉起接管页失败（极少见）：把虚拟屏总线恢复回来，任务还在跑时球不会因此消失。
                runCatching {
                    VirtualDisplayOverlayBus.activate(virtualSessionId, virt.packageName, virt.appLabel, virt.actionNote)
                }
            }
            return
        }
        dropPanelImmediately()
        // 回到 Vapor 后本轮屏幕操作交给用户接管：两条总线都收起，避免残留的另一种模式让球又冒出来。
        ForegroundOverlayBus.dismiss()
        VirtualDisplayOverlayBus.dismiss()
        hideOverlay(keepWatcher = false, animateOut = false)
        runCatching {
            val intent = Intent(app, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(studio.unl.vapor.assistant.EXTRA_OPEN_CHAT, true)
            }
            app.startActivity(intent)
        }
    }

    /**
     * 悬浮胶囊中间按钮「回到会话」：收起胶囊，把发起本任务的会话页带到前台（对话页直接停在这条会话上）。
     * 只做页面跳转，不暂停 / 不结束 Agent，也不收起悬浮球：任务照常跑，球继续常驻，回来还能再点开胶囊。
     * [ownerConversationId] 一般传虚拟屏会话的 ownerConversationId；为空时退回受监督运行所属会话。
     */
    internal fun returnToConversation(ownerConversationId: String? = null) {
        cancelMotion()
        hiding = false
        val conversationId = ownerConversationId?.takeIf { it.isNotBlank() }
            ?: AgentRunControl.state.value.conversationId.takeIf { it.isNotBlank() }
        // 胶囊沿原路滑回边缘（球一直在原位保活，滑走后直接露出）。
        if (panelOpen) closePanel()
        runCatching {
            val intent = Intent(app, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(studio.unl.vapor.assistant.EXTRA_OPEN_CHAT, true)
                if (!conversationId.isNullOrBlank()) putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, conversationId)
            }
            app.startActivity(intent)
        }
    }
}

/** 悬浮球窗口的无障碍服务桥（方法内部已做 runCatching，服务断开时安全降级）。 */
internal object VaporAccessibilityServiceOverlayBridge {
    fun add(view: android.view.View, params: WindowManager.LayoutParams): Boolean =
        com.pencilcore.vapor.android.VaporAccessibilityService.addOverlayView(view, params)

    fun update(view: android.view.View, params: WindowManager.LayoutParams) {
        com.pencilcore.vapor.android.VaporAccessibilityService.updateOverlayView(view, params)
    }

    fun remove(view: android.view.View) {
        com.pencilcore.vapor.android.VaporAccessibilityService.removeOverlayView(view)
    }

    fun removeImmediate(view: android.view.View) {
        com.pencilcore.vapor.android.VaporAccessibilityService.removeOverlayViewImmediate(view)
    }
}

/** ComposeView 挂进系统悬浮窗时使用的最小 Lifecycle + SavedStateRegistry 宿主。 */
internal class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner, OnBackPressedDispatcherOwner {
    private val registry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val backDispatcher = OnBackPressedDispatcher()
    private var attached = false

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val onBackPressedDispatcher: OnBackPressedDispatcher get() = backDispatcher

    fun attach() {
        if (attached) return
        attached = true
        runCatching { savedStateController.performRestore(null) }
        registry.currentState = Lifecycle.State.CREATED
        registry.currentState = Lifecycle.State.STARTED
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun dispose() {
        if (!attached) return
        attached = false
        runCatching {
            registry.currentState = Lifecycle.State.CREATED
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}

/** 应用进程入口调用：全局只安装一次。 */
object ForegroundBallHost {
    @Volatile
    private var controller: ForegroundBallController? = null

    /** 悬浮球总开关（设置页「外观与交互 → 悬浮球」）：关掉后任何情况下都不显示球 / 胶囊。 */
    internal val enabledFlow = MutableStateFlow(true)

    /** Vapor 自己的界面（任一 Activity）是否在前台：界面内不显示悬浮球，离开 Vapor 后再显示。 */
    internal val vaporUiForegroundFlow = MutableStateFlow(false)

    fun setEnabled(enabled: Boolean) {
        if (enabledFlow.value != enabled) enabledFlow.value = enabled
    }

    fun onVaporUiForegroundChanged(foreground: Boolean) {
        if (vaporUiForegroundFlow.value != foreground) vaporUiForegroundFlow.value = foreground
    }

    fun install(app: Application) {
        if (controller != null) return
        synchronized(this) {
            if (controller == null) {
                enabledFlow.value = runCatching { studio.unl.vapor.SettingsStore(app).load().floatingBallEnabled }
                    .getOrDefault(true)
                ForegroundBallController(app).also { controller = it }.start()
                ForegroundTouchFeedbackHost.install(app)
            }
        }
    }

    fun previewCapsule() {
        controller?.showCapsulePreview()
    }
}

@Composable
private fun ForegroundBallOverlayContent(controller: ForegroundBallController) {
    // 只订阅“眼睛朝向 / 模式 / 是否在拖”这几个低频状态：拖动中球心位置只走窗口坐标，
    // 不再每帧发 StateFlow 触发整棵悬浮球内容重组。
    val sideLeft by controller.sideLeftFlow.collectAsState(initial = controller.sideLeftFlow.value)
    // 贴边半藏时不显示眼睛（只在跨过贴边阈值那一刻变化，不随拖动逐帧重组）。
    val atScreenEdge by controller.atScreenEdgeFlow.collectAsState(initial = controller.atScreenEdgeFlow.value)
    val mode by controller.mode.collectAsState(initial = null)
    val grabbing by controller.dragging.collectAsState(initial = false)
    // 球被胶囊盖住保活 / 隐藏时停掉 Logo 自转帧循环：看不见的时候不再每帧重绘 Canvas。
    val ballOnShow by controller.ballOnShow.collectAsState(initial = controller.ballOnShow.value)
    val isVirtual = mode == OverlayBallMode.VIRTUAL
    val ballSizeDp = FloatingLogoSizeDp.dp
    var pressed by remember { mutableStateOf(false) }
    // 按压 / 抓起用高刚度阻尼弹簧：按下立即缩一下、抓起放大跟手，不来回弹（原来的低阻尼会晃）。
    val scale by animateFloatAsState(
        targetValue = when {
            grabbing -> 1.06f
            pressed -> 0.9f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 1500f),
        label = "ballPressScale",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            // 和胶囊同款手势：用 Compose 的拖动流（每帧增量）驱动球心，触摸阈值由 detectDragGestures 内置处理。
            // 旧实现直接用 MotionEvent.rawX 减按下点算绝对位置：窗口跟着手指挪动后 rawX 的基准被窗口自身带着走，
            // 球会在原位来回抖、拖不动；改成只累加每帧位移增量后与窗口位置无关。
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = {
                        pressed = false
                        controller.beginDrag()
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        controller.dragBy(dragAmount.x, dragAmount.y)
                    },
                    onDragEnd = { controller.endDrag() },
                    onDragCancel = { controller.endDrag() },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        // Agent 注入手势期间不播按压缩放：模型的点击不能扰动悬浮球的外观状态。
                        if (!VaporAccessibilityService.isInjectingGesture()) {
                            pressed = true
                            try {
                                tryAwaitRelease()
                            } finally {
                                pressed = false
                            }
                        }
                    },
                    onTap = { controller.onBallTap() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // 悬浮球本体：去掉背景圆盘，直接是旋转的 Vapor 云朵球（跟随主题强调色）；眼睛固定朝屏幕内侧上方看，拖拽时轻微放大。
        // 贴边停靠时球只露小半颗云朵，不画眼睛，避免屏幕边缘露出一只眼睛。
        FloatingVaporLogo(
            sideIsLeft = sideLeft,
            showEyes = !atScreenEdge,
            modifier = Modifier
                .size(ballSizeDp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
            contentDescription = VaporI18n.localize(if (isVirtual) "Vapor 虚拟屏悬浮球，点按打开操作面板" else "Vapor 前台操作悬浮球，点按打开操作面板"),
            spinning = ballOnShow,
        )
    }
}