// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.overlay

import android.app.Application
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pencilcore.vapor.android.ForegroundOverlayBus
import com.pencilcore.vapor.android.ForegroundTouchEffectBus
import com.pencilcore.vapor.android.VirtualDisplayOverlayBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import studio.unl.vapor.PowerLevel
import studio.unl.vapor.ui.components.VaporEffects
import studio.unl.vapor.ui.theme.VaporColors
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val TOUCH_EFFECT_LIFETIME_MS = 1_300L
private const val TOUCH_EFFECT_CLEANUP_DELAY_MS = 1_450L
private const val TOUCH_EFFECT_MAX_ALIVE = 16

/** 一次正在播放的前台手势反馈（坐标已归一化到 0..1）。 */
private data class LiveForegroundTouchEffect(
    val sequence: Long,
    val swipe: Boolean,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val longPress: Boolean,
    val durationMs: Int,
    val startedAt: Long,
)

/**
 * 前台手势可视化：全屏、不可触摸、不可聚焦的透明无障碍悬浮窗。
 * 只负责把 [ForegroundTouchEffectBus] 里的事件画成和虚拟屏画布一致的触摸动画，
 * 完全不拦截触摸，也不参与业务点击；没有动画时窗口保持空白透明，不影响界面与截屏。
 */
private class ForegroundTouchFeedbackController(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val effects = MutableStateFlow<List<LiveForegroundTouchEffect>>(emptyList())
    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var attached = false
    private var cleanupJob: Job? = null
    /** 前台操作/手势动画期间的补挂巡检（只在激活时有，空闲时不存在定时器）。 */
    private var reattachJob: Job? = null

    fun start() {
        scope.launch {
            ForegroundOverlayBus.state.collect { state ->
                if (state.active) {
                    ensureShown()
                    startReattachWatchdog()
                } else if (effects.value.isEmpty()) {
                    stopReattachWatchdog()
                    detach()
                } else {
                    scheduleCleanup()
                }
            }
        }
        // 无障碍服务重连后补挂：只在有前台操作或手势动画播放期间每 800ms 巡检一次（空闲时不再常驻轮询）。
        scope.launch {
            ForegroundTouchEffectBus.effects.collect { effect ->
                ensureShown()
                startReattachWatchdog()
                val now = SystemClock.uptimeMillis()
                val live = LiveForegroundTouchEffect(
                    sequence = effect.sequence,
                    swipe = effect.swipe,
                    startX = effect.startX,
                    startY = effect.startY,
                    endX = effect.endX,
                    endY = effect.endY,
                    longPress = effect.longPress,
                    durationMs = effect.durationMs,
                    startedAt = effect.emittedAt,
                )
                effects.update { current ->
                    val alive = current.filter { now - it.startedAt < TOUCH_EFFECT_LIFETIME_MS }
                    (alive + live).takeLast(TOUCH_EFFECT_MAX_ALIVE)
                }
                scheduleCleanup()
            }
        }
    }

    private fun startReattachWatchdog() {
        if (reattachJob?.isActive == true) return
        reattachJob = scope.launch {
            while (isActive) {
                delay(800L)
                if (ForegroundOverlayBus.state.value.active || effects.value.isNotEmpty()) ensureShown() else break
            }
        }
    }

    private fun stopReattachWatchdog() {
        reattachJob?.cancel()
        reattachJob = null
    }

    private fun scheduleCleanup() {
        cleanupJob?.cancel()
        cleanupJob = scope.launch {
            delay(TOUCH_EFFECT_CLEANUP_DELAY_MS)
            val now = SystemClock.uptimeMillis()
            effects.update { current -> current.filter { now - it.startedAt < TOUCH_EFFECT_LIFETIME_MS } }
            if (effects.value.isEmpty() && !ForegroundOverlayBus.state.value.active) {
                stopReattachWatchdog()
                detach()
            }
        }
    }

    private fun ensureShown() {
        if (attached && composeView?.isAttachedToWindow == true) return
        if (composeView != null) detach()
        val owner = OverlayLifecycleOwner()
        val view = ComposeView(app).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent { ForegroundTouchFeedbackContent(effects) }
        }
        owner.attach()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "Vapor touch feedback"
            // 光效要一直贴到屏幕最顶端（状态栏/通知栏和挖孔区域），不能被系统栏 inset 挤到标题栏下面。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setFitInsetsTypes(0)
                setFitInsetsIgnoringVisibility(true)
            }
        }
        val added = VaporAccessibilityServiceOverlayBridge.add(view, params)
        if (!added) {
            runCatching { view.disposeComposition() }
            runCatching { owner.dispose() }
            return
        }
        lifecycleOwner = owner
        composeView = view
        attached = true
    }

    private fun detach() {
        cleanupJob?.cancel()
        cleanupJob = null
        val view = composeView
        composeView = null
        attached = false
        if (view != null) {
            runCatching { VaporAccessibilityServiceOverlayBridge.remove(view) }
            runCatching { view.disposeComposition() }
        }
        val owner = lifecycleOwner
        lifecycleOwner = null
        runCatching { owner?.dispose() }
        effects.value = emptyList()
    }
}

@Composable
private fun ForegroundTouchFeedbackContent(effectsFlow: StateFlow<List<LiveForegroundTouchEffect>>) {
    val effects by effectsFlow.collectAsState()
    val foregroundState by ForegroundOverlayBus.state.collectAsState()
    val virtualState by VirtualDisplayOverlayBus.state.collectAsState()
    val runState by AgentRunControl.state.collectAsState()
    // 与悬浮球同一套模式判定：两条总线同时保留时以最近动作的那一侧为准。
    val foregroundOperating = foregroundState.active &&
        (!virtualState.active || foregroundState.lastActionAt >= virtualState.lastActionAt)
    // 边缘流光只在真正执行前台动作时亮起：每次前台动作（lastActionAt 变化）亮一下，短暂停留后淡出；
    // 模型思考 / 等待期间不显示（之前按整轮 RUNNING 常亮，模型思考时也挂着绿框，像小帮手前台）。
    var edgeActive by remember { mutableStateOf(false) }
    LaunchedEffect(foregroundOperating, runState.phase, foregroundState.lastActionAt) {
        val canGlow = foregroundOperating && runState.phase == RunPhase.RUNNING
        val elapsed = System.currentTimeMillis() - foregroundState.lastActionAt
        if (!canGlow || foregroundState.lastActionAt <= 0L || elapsed >= EDGE_FLOW_ACTION_HOLD_MS) {
            edgeActive = false
            return@LaunchedEffect
        }
        edgeActive = true
        delay(EDGE_FLOW_ACTION_HOLD_MS - elapsed)
        // 停留期间有新动作 / 状态变化会重启本 effect，旧协程在这里已被取消，不会误关新亮起的光效。
        edgeActive = false
    }
    // 进入/退出前台操作时让边缘光效柔和地亮起、淡出，而不是突然出现或消失。
    val edgeAmount by animateFloatAsState(
        targetValue = if (edgeActive) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (edgeActive) 560 else 460,
            easing = FastOutSlowInEasing,
        ),
        label = "foregroundEdgeFlow",
    )
    var tick by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    val edgeRenderer = remember { ForegroundEdgeFlowRenderer() }
    // 前台动作触发的边缘强调色流光 + 手势反馈播放期间逐帧刷新。
    // 极致省电档改为约 12fps 的低频刷新：反馈仍在，但不再逐帧占满刷新率。
    val ultraPowerSave = VaporEffects.powerSaveLevel == PowerLevel.ULTRA
    val animating = effects.isNotEmpty() || edgeActive || edgeAmount > 0.002f
    LaunchedEffect(animating, ultraPowerSave) {
        if (!animating) return@LaunchedEffect
        while (true) {
            if (ultraPowerSave) delay(80L) else withFrameNanos { }
            tick = SystemClock.uptimeMillis()
        }
    }
    Canvas(modifier = Modifier.fillMaxSize()) {
        val now = maxOf(tick, SystemClock.uptimeMillis())
        if (edgeAmount > 0.002f) edgeRenderer.drawEdgeFlow(this, now, edgeAmount)
        effects.forEach { effect ->
            val age = (now - effect.startedAt).coerceAtLeast(0L)
            if (age < TOUCH_EFFECT_LIFETIME_MS) drawForegroundTouchEffect(effect, age)
        }
    }
}

private const val EDGE_FLOW_LAP_MS = 6_800L
/** 每次前台动作后边缘流光停留多久（毫秒）；之后未被新动作续上就淡出，思考阶段保持熄灭。 */
private const val EDGE_FLOW_ACTION_HOLD_MS = 1_800L
private const val EDGE_FLOW_SAMPLES = 240

/** 主强调色流光：优先用当前主题主强调色；若主题强调色是默认近白/无彩，则回落 Vapor 蓝，保证流光清晰可见。 */
private fun foregroundFlowAccent(): Color {
    val primary = VaporColors.Primary
    val chroma = maxOf(primary.red, primary.green, primary.blue) - minOf(primary.red, primary.green, primary.blue)
    return when {
        chroma >= 0.10f -> primary
        VaporColors.isLight -> VaporColors.TouchFlowFallback
        else -> VaporColors.TouchFlowFallback
    }
}

/**
 * 圆角矩形屏幕边缘的几何模型（顺时针，从顶边左侧圆角终点开始计数）。
 * 负责把扫掠渐变的角度换算成沿边周长距离，让光束沿屏幕边缘匀速行进，
 * 不会因为矩形长短边到中心的距离不同而在长边上被拉宽、短边上被压窄。
 */
private class RoundedRectEdge(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val radius: Float,
) {
    val cx: Float = (left + right) / 2f
    val cy: Float = (top + bottom) / 2f
    private val topLen = ((right - left) - 2f * radius).coerceAtLeast(0f)
    private val sideLen = ((bottom - top) - 2f * radius).coerceAtLeast(0f)
    private val arcLen = (PI.toFloat() / 2f) * radius
    val total: Float = 2f * (topLen + sideLen + 2f * arcLen)

    private val t1 = topLen
    private val t2 = t1 + arcLen
    private val t3 = t2 + sideLen
    private val t4 = t3 + arcLen
    private val t5 = t4 + topLen
    private val t6 = t5 + arcLen
    private val t7 = t6 + sideLen

    /** 从矩形中心沿 [theta]（0 = 正右方，屏幕坐标顺时针为正）射线打到圆角矩形边界的点，对应的周长距离。 */
    fun distanceAtAngle(theta: Float): Float {
        val dx = cos(theta)
        val dy = sin(theta)
        val tx = when {
            dx > 1e-5f -> (right - cx) / dx
            dx < -1e-5f -> (left - cx) / dx
            else -> Float.MAX_VALUE
        }
        val ty = when {
            dy > 1e-5f -> (bottom - cy) / dy
            dy < -1e-5f -> (top - cy) / dy
            else -> Float.MAX_VALUE
        }
        var t = minOf(tx, ty)
        var px = cx + dx * t
        var py = cy + dy * t
        val inCornerX = if (dx >= 0f) px > right - radius else px < left + radius
        val inCornerY = if (dy >= 0f) py > bottom - radius else py < top + radius
        if (inCornerX && inCornerY && radius > 0.5f) {
            val ccx = if (dx >= 0f) right - radius else left + radius
            val ccy = if (dy >= 0f) bottom - radius else top + radius
            val ox = cx - ccx
            val oy = cy - ccy
            val bq = 2f * (ox * dx + oy * dy)
            val cq = ox * ox + oy * oy - radius * radius
            val disc = (bq * bq - 4f * cq).coerceAtLeast(0f)
            t = (-bq + sqrt(disc)) / 2f
            px = cx + dx * t
            py = cy + dy * t
        }
        val eps = 1.2f
        val halfPi = PI.toFloat() / 2f
        return when {
            py <= top + eps && px >= left + radius - eps && px <= right - radius + eps ->
                px - (left + radius)
            px >= right - eps && py >= top + radius - eps && py <= bottom - radius + eps ->
                t2 + (py - (top + radius))
            py >= bottom - eps && px >= left + radius - eps && px <= right - radius + eps ->
                t4 + ((right - radius) - px)
            px <= left + eps && py >= top + radius - eps && py <= bottom - radius + eps ->
                t6 + ((bottom - radius) - py)
            px >= cx && py <= cy -> {
                val a = atan2(py - (top + radius), px - (right - radius))
                t1 + radius * (a + halfPi)
            }
            px >= cx -> {
                val a = atan2(py - (bottom - radius), px - (right - radius))
                t3 + radius * a
            }
            py >= cy -> {
                val a = atan2(py - (bottom - radius), px - (left + radius))
                t5 + radius * (a - halfPi)
            }
            else -> {
                var a = atan2(py - (top + radius), px - (left + radius))
                if (a < 0f) a += 2f * PI.toFloat()
                t7 + radius * (a - PI.toFloat())
            }
        }
    }
}

/**
 * 前台操作时的屏幕边缘光效。
 *
 * 用一张沿圆周展开的扫掠渐变把「边缘贴合的柔光带」一次画出来：
 * 两道头亮尾长的柔光绕屏慢游，光尾从青蓝渐变到主强调色、光锋提亮到近白，
 * 再加上贴边的细亮线与由窄到宽的多层辉光叠加，形成有呼吸感的柔和光晕。
 * 相比逐段画线，渐变采样是连续插值的，转角和长边都不会出现断层或速度突变。
 */
private class ForegroundEdgeFlowRenderer {
    private val path = AndroidPath()
    private val geoLock = Any()
    private var geo: RoundedRectEdge? = null
    private var pathKey = ""

    private val colors = IntArray(EDGE_FLOW_SAMPLES + 1)
    private val positions = FloatArray(EDGE_FLOW_SAMPLES + 1) { it / EDGE_FLOW_SAMPLES.toFloat() }

    /** 一层描边：宽度（dp）、不透明度与是否叠加发光；宽度逐层收窄，叠加出接近高斯衰减的光晕。 */
    private class StrokeLayer(val additive: Boolean, val widthDp: Float, val alpha: Float)

    private val layers = listOf(
        StrokeLayer(additive = true, widthDp = 30f, alpha = 0.014f),
        StrokeLayer(additive = true, widthDp = 23f, alpha = 0.022f),
        StrokeLayer(additive = true, widthDp = 17f, alpha = 0.032f),
        StrokeLayer(additive = true, widthDp = 12f, alpha = 0.052f),
        StrokeLayer(additive = true, widthDp = 8f, alpha = 0.078f),
        StrokeLayer(additive = true, widthDp = 5f, alpha = 0.125f),
        StrokeLayer(additive = false, widthDp = 1.25f, alpha = 0.58f),
        StrokeLayer(additive = true, widthDp = 2.2f, alpha = 0.88f),
    )
    private val layerPaints = layers.map { strokePaint(it.additive) }

    private fun strokePaint(additive: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        if (additive) xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }

    private fun ensureGeometry(left: Float, top: Float, right: Float, bottom: Float, radius: Float): RoundedRectEdge {
        val key = "$left|$top|$right|$bottom|$radius"
        synchronized(geoLock) {
            val existing = geo
            if (existing != null && key == pathKey) return existing
            val created = RoundedRectEdge(left, top, right, bottom, radius)
            path.reset()
            path.addRoundRect(left, top, right, bottom, radius, radius, AndroidPath.Direction.CW)
            geo = created
            pathKey = key
            return created
        }
    }

    fun drawEdgeFlow(scope: DrawScope, nowMs: Long, visibility: Float) {
        with(scope) {
            val accent = foregroundFlowAccent()
            val inset = 2.dp.toPx()
            val left = inset
            val top = inset
            val right = size.width - inset
            val bottom = size.height - inset
            if (right - left < 24f || bottom - top < 24f) return
            val radius = 26.dp.toPx().coerceAtMost(minOf((right - left) / 2f, (bottom - top) / 2f))
            val geometry = ensureGeometry(left, top, right, bottom, radius)
            val total = geometry.total
            if (total <= 1f) return

            val seconds = nowMs / 1000f
            // 缓慢的呼吸：光带整体亮度轻微起伏，避免看起来是死板的静态描边。
            val breath = 0.86f + 0.14f * sin(seconds * (2f * PI.toFloat() / 3.9f))
            val lap = ((nowMs % EDGE_FLOW_LAP_MS) / EDGE_FLOW_LAP_MS.toFloat())
            val headA = lap * total
            val headB = headA + total * 0.5f
            // 前缘收得紧、拖尾拉得长，像一颗柔和的彗星而不是对称的光斑。
            val leadSigma = total * 0.095f
            val tailSigma = total * 0.195f

            val ar = accent.red
            val ag = accent.green
            val ab = accent.blue
            // 光尾：主强调色向青蓝偏一点；光锋：向近白提亮。
            val deepR = lerp(ar, 0.214f, 0.38f)
            val deepG = lerp(ag, 0.788f, 0.38f)
            val deepB = lerp(ab, 1f, 0.38f)
            val hotR = lerp(ar, 1f, 0.86f)
            val hotG = lerp(ag, 1f, 0.86f)
            val hotB = lerp(ab, 1f, 0.86f)

            val twoPi = 2f * PI.toFloat()
            for (i in 0..EDGE_FLOW_SAMPLES) {
                val theta = (i / EDGE_FLOW_SAMPLES.toFloat()) * twoPi
                val s = geometry.distanceAtAngle(theta)
                val beam = maxOf(
                    beamIntensity(s, headA, total, tailSigma, leadSigma),
                    beamIntensity(s, headB, total, tailSigma, leadSigma),
                )
                val t = beam.coerceIn(0f, 1f)
                val baseMix = smoothstep(0f, 0.5f, t)
                val r0 = lerp(deepR, ar, baseMix)
                val g0 = lerp(deepG, ag, baseMix)
                val b0 = lerp(deepB, ab, baseMix)
                val hotMix = smoothstep(0.55f, 1f, t)
                val r = (lerp(r0, hotR, hotMix) * 255f).roundToInt().coerceIn(0, 255)
                val g = (lerp(g0, hotG, hotMix) * 255f).roundToInt().coerceIn(0, 255)
                val b = (lerp(b0, hotB, hotMix) * 255f).roundToInt().coerceIn(0, 255)
                // 光束之外保留一条很淡的常驻轮廓光，光束经过时整圈都跟着提亮。
                val alphaProfile = 0.13f + 0.87f * t
                val a = (alphaProfile * 255f).roundToInt().coerceIn(0, 255)
                colors[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }

            val shader = SweepGradient(geometry.cx, geometry.cy, colors, positions)
            val canvas = drawContext.canvas.nativeCanvas

            // 由外到内叠光：宽而淡的辉光逐层收窄 → 贴边细亮线 → 最亮的光锋。整组一起做呼吸与显隐。
            val overall = breath * visibility
            for (index in layers.indices) {
                val layer = layers[index]
                drawLayer(
                    canvas = canvas,
                    paint = layerPaints[index],
                    shader = shader,
                    width = layer.widthDp.dp.toPx(),
                    alpha = layer.alpha * overall,
                )
            }
        }
    }

    private fun drawLayer(
        canvas: android.graphics.Canvas,
        paint: Paint,
        shader: Shader,
        width: Float,
        alpha: Float,
    ) {
        if (alpha <= 0.001f) return
        paint.shader = shader
        paint.strokeWidth = width
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
        canvas.drawPath(path, paint)
    }

    /** 沿周长、按光束中心位置计算柔和高斯亮度；[s] 与 [head] 同为周长距离。 */
    private fun beamIntensity(s: Float, head: Float, total: Float, tailSigma: Float, leadSigma: Float): Float {
        var ds = (s - head) % total
        if (ds < 0f) ds += total
        if (ds > total * 0.5f) ds -= total
        val sigma = if (ds < 0f) tailSigma else leadSigma
        val q = ds / sigma
        return exp(-q * q)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

private fun DrawScope.drawForegroundTouchEffect(effect: LiveForegroundTouchEffect, ageMs: Long) {
    val age = ageMs.coerceAtLeast(0L).toFloat()
    val sx = effect.startX * size.width
    val sy = effect.startY * size.height
    val white = VaporColors.OnMedia
    if (!effect.swipe) {
        val dur = if (effect.longPress) 820f else 520f
        val baseR = (if (effect.longPress) 9.dp else 6.dp).toPx()
        val growR = (if (effect.longPress) 38.dp else 28.dp).toPx()
        for (layer in 0..1) {
            val p = ((age - layer * 120f) / dur).coerceIn(0f, 1f)
            if (p > 0f && p < 1f) {
                val alpha = (1f - p) * (1f - p) * 0.75f
                drawCircle(
                    color = white.copy(alpha = alpha),
                    radius = baseR + growR * p,
                    center = Offset(sx, sy),
                    style = Stroke(width = (2.2.dp.toPx() * (1f - p * 0.55f))),
                )
            }
        }
        val centerFade = (1f - (age / dur).coerceIn(0f, 1f)).coerceIn(0f, 1f)
        drawCircle(
            color = white.copy(alpha = 0.42f * centerFade),
            radius = 3.5.dp.toPx(),
            center = Offset(sx, sy),
        )
        if (effect.longPress) {
            val charge = (age / 650f).coerceIn(0f, 1f)
            drawCircle(
                color = white.copy(alpha = 0.28f * centerFade),
                radius = (14.dp + 5.dp * charge).toPx(),
                center = Offset(sx, sy),
                style = Stroke(width = 2.4.dp.toPx()),
            )
        }
    } else {
        val ex = effect.endX * size.width
        val ey = effect.endY * size.height
        val dur = effect.durationMs.coerceIn(160, 900).toFloat()
        val p = (age / dur).coerceIn(0f, 1f)
        val fadeAfter = (1f - ((age - dur) / 360f).coerceIn(0f, 1f)).coerceIn(0f, 1f)
        fun pointAt(t: Float): Offset = Offset(sx + (ex - sx) * t, sy + (ey - sy) * t)
        val segments = 16
        for (i in 0 until segments) {
            val t1 = p - i * 0.028f
            val t0 = t1 - 0.032f
            if (t1 <= 0f || t0 >= 1f) continue
            val c1 = t1.coerceIn(0f, 1f)
            val c0 = t0.coerceIn(0f, 1f)
            if (c1 <= c0) continue
            val tail = 1f - i / segments.toFloat()
            drawLine(
                color = white.copy(alpha = 0.62f * tail * fadeAfter),
                start = pointAt(c0),
                end = pointAt(c1),
                strokeWidth = (1.5.dp + 7.dp * tail).toPx(),
                cap = StrokeCap.Round,
            )
        }
        if (p < 1f) {
            drawCircle(
                color = white.copy(alpha = 0.9f * fadeAfter),
                radius = 9.dp.toPx(),
                center = pointAt(p),
            )
            drawCircle(
                color = white.copy(alpha = 0.3f * fadeAfter),
                radius = 16.dp.toPx(),
                center = pointAt(p),
            )
        }
    }
}

/** 应用进程入口调用一次：全局监听前台手势反馈事件。 */
internal object ForegroundTouchFeedbackHost {
    @Volatile
    private var controller: ForegroundTouchFeedbackController? = null

    fun install(app: Application) {
        if (controller != null) return
        synchronized(this) {
            if (controller == null) {
                ForegroundTouchFeedbackController(app).also { controller = it }.start()
            }
        }
    }
}