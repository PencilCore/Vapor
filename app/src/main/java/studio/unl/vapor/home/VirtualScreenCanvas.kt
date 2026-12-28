// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.android.display.AgentDisplay
import com.pencilcore.vapor.android.display.VirtualDisplayInfo
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import com.pencilcore.vapor.android.display.VirtualDisplayTouchEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.overlay.AgentRunControl
import studio.unl.vapor.overlay.RunPhase

/** 实时触控流相邻两个 MOVE 点的最小间隔（约 60Hz）：跟手，同时不把管道刷爆。 */
private const val TOUCH_MOVE_INTERVAL_MS = 16L

/* ------------------------------- 实时画布 ------------------------------- */

/**
 * 把虚拟屏画面按原始宽高比居中铺进给定区域。
 * [interactive] 为 true 时点按 / 长按 / 滑动直接作用到虚拟屏上（仅用户接管后开启）；
 * 为 false 时只作预览，不接收触控。触控坐标按画布归一化后交给 [VirtualDisplayManager]。
 */
@Composable
internal fun FitCanvas(
    session: VirtualDisplayInfo,
    modifier: Modifier = Modifier,
    shape: Shape = VaporCorners.Soft,
    interactive: Boolean = false,
    bordered: Boolean = true,
    /** 是否订阅实时预览帧：虚拟屏页不可见 / 槽位被放大层遮住时传 false，避免后台持续向 helper 取帧耗 CPU。 */
    live: Boolean = true,
) {
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val aspect = (session.width.toFloat() / session.height.coerceAtLeast(1).toFloat()).coerceIn(0.25f, 4f)
        val maxW = maxWidth
        val maxH = maxHeight
        var w: Dp = maxW
        var h: Dp = w / aspect
        if (h > maxH) {
            h = maxH
            w = h * aspect
        }
        DisplayCanvas(
            session = session,
            shape = shape,
            interactive = interactive,
            bordered = bordered,
            live = live,
            modifier = Modifier
                .width(w)
                .height(h),
        )
    }
}

@Composable
private fun DisplayCanvas(
    session: VirtualDisplayInfo,
    shape: Shape,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    bordered: Boolean = true,
    live: Boolean = true,
) {
    val context = LocalContext.current
    val manager = remember { VirtualDisplayManager.get(context) }
    val scope = rememberCoroutineScope()
    val display: AgentDisplay? = remember(session.id, session.displayId) { manager.displayFor(session.id) }
    // 不在实时档时退订预览流（flow 换成空流，订阅计数归零）；不可见时继续显示最后一帧，避免滑页过程中/切走时闪烁。
    val emptyFlow = remember { kotlinx.coroutines.flow.MutableStateFlow<Bitmap?>(null) }
    val frameFlow = remember(display, live) { if (live) display?.frames else null }
    val collectedFrame by (frameFlow ?: emptyFlow).collectAsState()
    var frozenFrame by remember(display) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(collectedFrame) { if (collectedFrame != null) frozenFrame = collectedFrame }
    val frame = if (live) collectedFrame else (collectedFrame ?: frozenFrame)
    // 预览帧来自 AgentDisplay 的复用池且不会被回收，直接包装即可，省掉每帧整张拷贝。
    val imageBitmap = remember(frame) { frame?.let { runCatching { it.asImageBitmap() }.getOrNull() } }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var dragStart by remember { mutableStateOf(Offset.Zero) }
    var dragLast by remember { mutableStateOf(Offset.Zero) }

    // 触碰反馈：点按水波 / 长按蓄力环 / 滑动流光尾迹
    // 多块虚拟屏共用同一条触控事件流：这里只收属于本屏的事件，否则操作一块屏时所有屏都会跟着播动画。
    val effects = remember(session.id) { mutableStateListOf<LiveEffect>() }
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(display, session.id) {
        manager.touchEffects.collect { e ->
            if (e.sessionId != session.id) return@collect
            effects.add(LiveEffect(e.sequence, e, SystemClock.uptimeMillis()))
            while (effects.size > 14) effects.removeAt(0)
        }
    }
    LaunchedEffect(effects.size) {
        while (effects.isNotEmpty()) {
            withFrameNanosCompat()
            tick = SystemClock.uptimeMillis()
            val now = tick
            effects.removeAll { now - it.startedAt > 1150L }
        }
    }

    // 退出交互 / 离开组合时兜底补发 ACTION_CANCEL，避免虚拟屏里的应用停在按下态。
    LaunchedEffect(interactive, session.id) {
        if (!interactive) manager.cancelTouch(session.id)
    }
    DisposableEffect(session.id) {
        onDispose { manager.cancelTouch(session.id) }
    }

    // 实时触控流：按下立刻发 down（应用即时出现按下态），拖动按 ~60Hz 持续发 move，抬手发 up。
    // 不再等手指抬起才合成一次 260ms 的滑动，所以拖动跟手、长按由应用自己判定、快速甩动有惯性。
    val gestureModifier = if (interactive) {
        Modifier.pointerInput(session.id, canvasSize) {
            val cw = canvasSize.width.toFloat()
            val ch = canvasSize.height.toFloat()
            if (cw <= 0f || ch <= 0f) return@pointerInput
            try {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val activeId = down.id
                    val downPos = down.position
                    manager.touchDown(session.id, downPos.x / cw, downPos.y / ch, byUser = true)
                    var lastSentAt = down.uptimeMillis
                    var lastSentPos = downPos
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == activeId }
                        if (change == null) {
                            // 指针丢失：按取消收尾，不让虚拟屏停在按下态。
                            manager.cancelTouch(session.id)
                            break
                        }
                        if (!change.pressed) {
                            change.consume()
                            val pos = change.position
                            if (pos != lastSentPos) {
                                manager.touchMove(session.id, pos.x / cw, pos.y / ch)
                            }
                            manager.touchUp(session.id, pos.x / cw, pos.y / ch, byUser = true)
                            break
                        }
                        if (change.positionChanged()) {
                            change.consume()
                            val pos = change.position
                            val now = SystemClock.uptimeMillis()
                            if (now - lastSentAt >= TOUCH_MOVE_INTERVAL_MS) {
                                lastSentAt = now
                                lastSentPos = pos
                                manager.touchMove(session.id, pos.x / cw, pos.y / ch)
                            }
                        }
                    }
                }
            } finally {
                // pointerInput 被取消（画布退出交互 / 重排）时补发取消；正常结束后这里是空操作。
                manager.cancelTouch(session.id)
            }
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .onSizeChanged { canvasSize = it }
            .clip(shape)
            .background(VaporColors.VirtualStageBackdrop)
            .then(if (bordered) Modifier.border(1.dp, VaporColors.OutlineVariant, shape) else Modifier)
            .then(gestureModifier),
        contentAlignment = Alignment.Center,
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap!!,
                contentDescription = VaporI18n.localize("虚拟屏实时画面"),
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape),
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(
                    color = VaporColors.OnSurfaceVariant,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = VaporI18n.localize("正在连接画面…"),
                    color = VaporColors.TextTertiary,
                    fontSize = 10.sp,
                )
            }
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val now = if (tick >= 0L) SystemClock.uptimeMillis() else 0L
            effects.forEach { live ->
                drawTouchEffect(live, now)
            }
        }
    }
}

private suspend fun withFrameNanosCompat() {
    androidx.compose.runtime.withFrameNanos { }
    delay(16)
}

private data class LiveEffect(
    val key: Long,
    val effect: VirtualDisplayTouchEffect,
    val startedAt: Long,
)

private fun DrawScope.drawTouchEffect(live: LiveEffect, now: Long) {
    val e = live.effect
    val age = (now - live.startedAt).coerceAtLeast(0L).toFloat()
    val sx = e.startX * size.width
    val sy = e.startY * size.height
    val white = VaporColors.OnMedia
    if (!e.swipe) {
        val dur = if (e.longPress) 820f else 520f
        val baseR = (if (e.longPress) 9.dp else 6.dp).toPx()
        val growR = (if (e.longPress) 38.dp else 28.dp).toPx()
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
        if (e.longPress) {
            val charge = (age / 650f).coerceIn(0f, 1f)
            drawCircle(
                color = white.copy(alpha = 0.28f * centerFade),
                radius = (14.dp + 5.dp * charge).toPx(),
                center = Offset(sx, sy),
                style = Stroke(width = 2.4.dp.toPx()),
            )
        }
    } else {
        val ex = e.endX * size.width
        val ey = e.endY * size.height
        val dur = e.durationMs.coerceIn(160, 900).toFloat()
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

/* ------------------------------- 通用小工具 ------------------------------- */

internal fun phaseLabel(phase: RunPhase): String = when (phase) {
    RunPhase.IDLE -> "待命"
    RunPhase.RUNNING -> "运行中"
    RunPhase.PAUSED -> "已暂停"
    RunPhase.FINISHED -> "已完成"
    RunPhase.FAILED -> "失败"
}

internal fun phaseColor(phase: RunPhase): Color = when (phase) {
    RunPhase.RUNNING -> VaporColors.Success
    RunPhase.PAUSED -> VaporColors.Warning
    RunPhase.FAILED -> VaporColors.Error
    RunPhase.FINISHED -> VaporColors.OnSurfaceVariant
    RunPhase.IDLE -> VaporColors.TextTertiary
}

internal fun shortPackage(pkg: String): String = when {
    pkg.isBlank() -> "未知应用"
    pkg == "com.android.settings" -> "系统设置"
    else -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
}

/** 槽位角标 / 状态行用：接管暂停时明确说明原因，运行中优先显示 Agent 当前思路。 */
internal fun slotStatusText(state: AgentRunControl.State): String = when {
    state.phase == RunPhase.PAUSED && state.takeover -> "用户接管中 · Agent 已暂停"
    state.phase == RunPhase.RUNNING -> state.thought.lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: "正在操作…"
    state.phase == RunPhase.PAUSED -> "已暂停"
    state.phase == RunPhase.FINISHED -> "已完成"
    state.phase == RunPhase.FAILED -> "执行失败"
    else -> "待命"
}

/** 二级界面顶栏的阶段标签：区分「用户接管中 / 手动暂停 / Agent 运行中」。 */
internal fun stagePhaseLabel(state: AgentRunControl.State): String = when {
    state.phase == RunPhase.PAUSED && state.takeover -> "用户接管中"
    else -> phaseLabel(state.phase)
}

/** 二级界面底部的说明行：告诉用户当前是谁在操作、点接管/交还会发生什么。 */
internal fun stageStatusText(state: AgentRunControl.State): String = when {
    state.phase == RunPhase.PAUSED && state.takeover -> "你已接管虚拟屏，Agent 已暂停 · 可直接操作画面"
    state.takeover -> "你已接管虚拟屏（Agent 当前未运行）· 可直接操作画面"
    state.phase == RunPhase.RUNNING -> slotStatusText(state)
    state.phase == RunPhase.PAUSED -> "Agent 已暂停 · 点「接管」后可操作画面"
    else -> slotStatusText(state)
}