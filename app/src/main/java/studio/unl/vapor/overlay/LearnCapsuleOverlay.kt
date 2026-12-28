// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.overlay

import android.app.Application
import android.graphics.Color as AndroidColor
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.scale
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pencilcore.vapor.android.learn.LearnPhase
import com.pencilcore.vapor.android.learn.LearnRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import studio.unl.vapor.automation.LearnText
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType
import kotlin.math.roundToInt

/**
 * 自动化 · 学习：录制胶囊宿主（在 VaporApplication.onCreate 里安装一次）。
 * 胶囊不常驻：用户在「自动化 · 学习」页点「准备录制」后先以「待开始」状态挂出（显示「开始 / ×」），
 * 只有用户手动点胶囊上的「开始」才真正开始录制，不会自动开始；录制中 / 已暂停显示「暂停·继续 / 结束」；
 * 结束录制（点「结束」或胶囊上的关闭按钮）后自动收起，空闲时不占屏幕。
 * 待开始时点「×」只收起胶囊，不产生学习记录。
 */
object LearnCapsuleHost {
    private var controller: LearnCapsuleController? = null

    fun install(app: Application) {
        if (controller != null) return
        controller = LearnCapsuleController(app).also { it.start() }
    }
}

/**
 * 录制胶囊控制器：在待开始（显示「开始 / ×」）、录制中（显示「暂停 / 结束」）和已暂停（显示「继续 / 结束」）时挂出，
 * 空闲时完全收起；录制由用户在「自动化 · 学习」页调出胶囊后，手动点胶囊上的「开始」才真正开始，不会自动开录。
 * 按住状态/计时区域可上下左右拖动；点胶囊本身不会计入录制步骤——LearnRecorder 忽略 Vapor 包名的事件，
 * 并且这里把胶囊窗口在屏幕上的矩形上报给 LearnRecorder，落在矩形里的点击会被再次过滤。
 */
private class LearnCapsuleController(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var params: WindowManager.LayoutParams? = null
    private var attached = false
    /** 录制期间的补挂巡检（只在录制中运行，空闲时没有定时器）。 */
    private var reattachJob: Job? = null

    fun start() {
        scope.launch {
            LearnRecorder.state.collect { state ->
                if (!state.active) {
                    // 空闲（未开始录制 / 已结束）：收起胶囊，屏幕干干净净，不再常驻一颗「就绪」胶囊。
                    stopReattachWatchdog()
                    detach()
                    return@collect
                }
                ensureShown()
                startReattachWatchdog()
            }
        }
    }

    /** 无障碍服务被系统重连 / 悬浮窗被清掉后补挂：只在录制中每 800ms 巡检一次，录制结束即停。 */
    private fun startReattachWatchdog() {
        if (reattachJob?.isActive == true) return
        reattachJob = scope.launch {
            while (isActive) {
                delay(800L)
                if (!LearnRecorder.state.value.active) break
                if (!attached || composeView?.isAttachedToWindow != true) {
                    detach()
                    ensureShown()
                }
            }
        }
    }

    private fun stopReattachWatchdog() {
        reattachJob?.cancel()
        reattachJob = null
    }

    private fun ensureShown() {
        if (attached && composeView?.isAttachedToWindow == true) return
        if (composeView != null) detach()
        val owner = OverlayLifecycleOwner()
        val view = ComposeView(app).apply {
            setBackgroundColor(AndroidColor.TRANSPARENT)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                LearnCapsuleContent(
                    onDrag = ::moveBy,
                    onBegin = { LearnRecorder.begin() },
                    onPause = { LearnRecorder.pause() },
                    onResume = { LearnRecorder.resume() },
                    onStop = { LearnRecorder.stop() },
                    // 关闭按钮：待开始时取消并收起（不产生记录）；录制中 / 已暂停时结束本次录制（结果照常保存）并收起。
                    onClose = { LearnRecorder.stop() },
                )
            }
        }
        owner.attach()
        val density = app.resources.displayMetrics.density
        val wmParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            // 初始停在屏幕顶部居中、状态栏下方，像一颗横着的悬浮球。
            y = (84 * density).toInt()
            title = "Vapor learn capsule"
        }
        val added = VaporAccessibilityServiceOverlayBridge.add(view, wmParams)
        if (!added) {
            runCatching { view.disposeComposition() }
            runCatching { owner.dispose() }
            return
        }
        lifecycleOwner = owner
        composeView = view
        params = wmParams
        attached = true
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> reportCapsuleBounds() }
        view.post { reportCapsuleBounds() }
    }

    private fun detach() {
        val view = composeView
        composeView = null
        params = null
        attached = false
        LearnRecorder.clearCapsuleBounds()
        if (view != null) {
            runCatching { VaporAccessibilityServiceOverlayBridge.remove(view) }
            runCatching { view.disposeComposition() }
        }
        val owner = lifecycleOwner
        lifecycleOwner = null
        runCatching { owner?.dispose() }
    }

    /** 手指拖动增量 → 更新悬浮窗位置（重力 TOP|CENTER_HORIZONTAL：x 是相对屏幕中线的偏移）。 */
    private fun moveBy(dx: Float, dy: Float) {
        val view = composeView ?: return
        val p = params ?: return
        val metrics = app.resources.displayMetrics
        val vw = view.width.coerceAtLeast(1)
        val vh = view.height.coerceAtLeast(1)
        val maxX = ((metrics.widthPixels - vw) / 2).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - vh).coerceAtLeast(0)
        p.x = (p.x + dx.roundToInt()).coerceIn(-maxX, maxX)
        p.y = (p.y + dy.roundToInt()).coerceIn(0, maxY)
        runCatching { VaporAccessibilityServiceOverlayBridge.update(view, p) }
        view.post { reportCapsuleBounds() }
    }

    /** 把胶囊当前在屏幕上的矩形告诉录制引擎：落在胶囊上的点击一律不算步骤。 */
    private fun reportCapsuleBounds() {
        val view = composeView ?: return
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        LearnRecorder.setCapsuleBounds(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
    }
}

@Composable
private fun LearnCapsuleContent(
    onDrag: (Float, Float) -> Unit,
    onBegin: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onClose: () -> Unit,
) {
    val state by LearnRecorder.state.collectAsState()
    // 空闲（未开始录制 / 已结束）不画胶囊：控制器随即会把窗口收起，这里提前返回避免闪出空闲态。
    if (!state.active) return
    var tick by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(state.phase) {
        // 只有真正在录制时才需要每 250ms 刷新计时；待开始 / 暂停时不计时，不跑定时器。
        while (state.phase == LearnPhase.RECORDING) {
            tick = SystemClock.uptimeMillis()
            delay(250L)
        }
    }
    val elapsed = remember(tick, state.phase, state.sessionId) { LearnRecorder.elapsedMs() }
    val phase = state.phase
    val ready = phase == LearnPhase.READY
    val paused = phase == LearnPhase.PAUSED
    val recording = phase == LearnPhase.RECORDING
    val dotColor by animateColorAsState(
        targetValue = when (phase) {
            LearnPhase.READY -> VaporColors.Primary
            LearnPhase.PAUSED -> VaporColors.Warning
            else -> VaporColors.Error
        },
        animationSpec = tween(220),
        label = "capsuleDotColor",
    )
    val pulse = rememberInfiniteTransition(label = "capsulePulse")
    val dotScale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = if (recording) 1.35f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(650, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "capsuleDotScale",
    )
    val label = when (phase) {
        LearnPhase.READY -> "待开始"
        LearnPhase.PAUSED -> "已暂停"
        else -> "录制中"
    }
    val shape = VaporCorners.Pill
    Row(
        modifier = Modifier
            .clip(shape)
            .background(VaporColors.OverlayCapsuleSurface)
            .border(1.dp, VaporColors.OverlayCapsuleBorder, shape)
            // 按住胶囊（状态/计时区域）可以拖动；胶囊自身吞掉所有触摸，不会穿透到下面的应用。
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.x, dragAmount.y)
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {}
            .height(44.dp)
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(8.dp)
                .scale(dotScale)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(7.dp))
        VaporText(
            text = label,
            style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold),
            color = if (paused) VaporColors.OnSurfaceVariant else VaporColors.OnSurface,
            maxLines = 1,
        )
        if (!ready) {
            Spacer(Modifier.width(8.dp))
            VaporText(
                text = LearnText.formatDuration(elapsed),
                style = VaporType.BodySmall.copy(
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum",
                ),
                color = if (paused) VaporColors.OnSurfaceVariant else VaporColors.OnSurface,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(10.dp))
        AnimatedContent(
            targetState = phase,
            transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
            label = "capsuleActions",
        ) { current ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                when (current) {
                    // 待开始：只给「开始」，由用户手动点击后才真正开录；不会自动开始。
                    LearnPhase.READY -> CapsuleTextButton(
                        text = "开始",
                        tint = VaporColors.OnPrimary,
                        background = VaporColors.Primary,
                        border = VaporColors.Primary,
                        onClick = onBegin,
                    )
                    LearnPhase.PAUSED -> CapsuleTextButton(
                        text = "继续",
                        tint = VaporColors.Primary,
                        onClick = onResume,
                    )
                    else -> CapsuleTextButton(
                        text = "暂停",
                        tint = VaporColors.OnSurface,
                        onClick = onPause,
                    )
                }
                if (current != LearnPhase.READY) {
                    Spacer(Modifier.width(4.dp))
                    CapsuleTextButton(
                        text = "结束",
                        tint = VaporColors.Error,
                        background = VaporColors.Error.copy(alpha = 0.14f),
                        border = VaporColors.Error.copy(alpha = 0.24f),
                        onClick = onStop,
                    )
                }
                Spacer(Modifier.width(4.dp))
                CapsuleCloseButton(onClick = onClose)
            }
        }
    }
}

/** 胶囊最右侧的关闭按钮（×）：结束本次录制并收起胶囊。 */
@Composable
private fun CapsuleCloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = VaporCorners.Pill
    Box(
        modifier = modifier
            .size(30.dp)
            .clip(shape)
            .background(VaporColors.StateOverlayHover)
            .border(1.dp, VaporColors.BorderStrong, shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = VaporIcons.Close,
            contentDescription = "关闭录制胶囊",
            modifier = Modifier.size(16.dp),
            tint = VaporColors.OnSurfaceVariant,
        )
    }
}

@Composable
private fun CapsuleTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = VaporColors.OnSurface,
    background: Color = VaporColors.StateOverlayHover,
    border: Color = VaporColors.BorderStrong,
) {
    val shape = VaporCorners.Pill
    Box(
        modifier = modifier
            .height(30.dp)
            .clip(shape)
            .background(background)
            .border(1.dp, border, shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.BodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
            color = tint,
            maxLines = 1,
        )
    }
}
