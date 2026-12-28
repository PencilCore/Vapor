// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import studio.unl.vapor.ui.theme.VaporColors

/**
 * 流式正文的「流光」时钟：仿 Grok 的流式微光 —— 文字照常即时显示（不遮挡、不延迟），
 * 文字墨色里有一道横向渐变亮带循环向右滑过；流式结束后余晖 1 秒内散尽，文字回到常态。
 *
 * 同一轮回复里的所有段落共用一份 [StreamGlintClock]（由聊天行 / 思考块在顶层 remember 并提供）：
 * 整条消息只有一个帧循环，跟随屏幕刷新率逐帧推进（不降帧、不抽帧）；各段落绘制时直接读同一个相位。
 * 流光不再给每段文字套离屏图层做 SrcAtop，而是每帧用 [drawText] 的渐变画刷重绘一遍字形：
 * 只有笔画被提亮、空白处不受影响，逐帧只重绘、不重组、不新建离屏缓冲。
 */
@Stable
internal class StreamGlintClock {
    /** 当前帧时间戳（纳秒，单调时钟）。只在绘制阶段读取，逐帧变化只触发重绘。 */
    var nowNanos by mutableLongStateOf(0L)
        private set

    /** 是否还有流光在屏（流式中，或流式结束后的 1 秒余晖）。组成阶段读取它来决定挂不挂流光绘制层。 */
    var active by mutableStateOf(false)
        private set

    /** 余晖起点；-1 表示尚未进入淡出。只在绘制阶段读取。 */
    private var fadeStartNanos by mutableLongStateOf(-1L)

    fun start(now: Long) {
        if (!active) {
            nowNanos = now
            active = true
        }
        fadeStartNanos = -1L
    }

    fun advance(frameNanos: Long) {
        nowNanos = frameNanos
    }

    fun beginFade(now: Long) {
        fadeStartNanos = now
        nowNanos = now
    }

    fun finishFade() {
        active = false
        fadeStartNanos = -1L
    }

    /** 流式中恒为 1；收尾余晖按 1 秒平方衰减到 0。 */
    fun fadeAlpha(): Float {
        val start = fadeStartNanos
        if (start < 0L) return 1f
        val u = ((nowNanos - start).toFloat() / GlintFadeAfterSlideNanos).coerceIn(0f, 1f)
        val v = 1f - u
        return v * v
    }
}

/** 流式微光时钟；没有提供时（普通文本）为 null，不跑帧循环也不画流光。 */
internal val LocalStreamGlintClock = staticCompositionLocalOf<StreamGlintClock?> { null }

/** 流式结束后余晖只再维持 1 秒。 */
internal const val GlintFadeAfterSlideMillis = 1000L
internal const val GlintFadeAfterSlideNanos = GlintFadeAfterSlideMillis * 1_000_000L
/** 亮带扫过整块文字宽度一趟的时间（偏慢，克制不抢眼）。 */
private const val GlintSweepPeriodNanos = 2400L * 1_000_000L
/** 亮带宽度占文字块宽度的比例（收窄，像一笔掠过的高光而不是一盏灯）。 */
private const val GlintBandFraction = 0.30f

/** 亮带内相对中心强度的采样点（两端淡入淡出、中间最亮）。 */
private val GlintStops = floatArrayOf(0.00f, 0.20f, 0.38f, 0.50f, 0.62f, 0.80f, 1.00f)
private val GlintStopAlphas = floatArrayOf(0f, 0.03f, 0.11f, 0.34f, 0.11f, 0.03f, 0f)

/**
 * 给整条流式消息用的时钟：流式期间每帧推进一次相位（不限制帧率，跟随屏幕刷新率），
 * 流式结束后继续推进 1 秒做余晖淡出，然后停下，不再占帧。
 */
@Composable
internal fun rememberStreamGlintClock(streaming: Boolean): StreamGlintClock {
    val clock = remember { StreamGlintClock() }
    LaunchedEffect(streaming) {
        if (streaming) {
            clock.start(System.nanoTime())
            while (true) {
                val frame = withFrameNanos { it }
                clock.advance(frame)
            }
        } else if (clock.active) {
            val fadeStart = withFrameNanos { it }
            clock.beginFade(fadeStart)
            while (true) {
                val frame = withFrameNanos { it }
                clock.advance(frame)
                if (frame - fadeStart >= GlintFadeAfterSlideNanos) break
            }
            clock.finishFade()
        }
    }
    return clock
}

/**
 * 在已经画好的文字上叠一层流动高光：只重描绘字形，亮带位置由时钟相位决定。
 * 画刷在亮带以外是全透明的，所以空白处完全不受影响（等价于原来的 SrcAtop 高光，但不需要离屏图层）。
 * 必须在绘制阶段调用（会读取时钟状态，逐帧变化只触发所在节点的绘制失效）。
 */
internal fun DrawScope.drawStreamGlint(clock: StreamGlintClock, layout: TextLayoutResult) {
    val fade = clock.fadeAlpha()
    if (fade <= 0.01f) return
    val w = layout.size.width.toFloat()
    if (w <= 0f) return
    val period = GlintSweepPeriodNanos
    val mod = clock.nowNanos % period
    val phase = (if (mod < 0) mod + period else mod) / period.toFloat()
    val band = w * GlintBandFraction
    val left = -band + phase * (w + band)
    val highlight = VaporColors.OnSurface
    val colors = List(GlintStops.size) { index ->
        highlight.copy(alpha = GlintStopAlphas[index] * fade)
    }
    val brush = Brush.linearGradient(
        colors = colors,
        start = Offset(left, 0f),
        end = Offset(left + band, 0f),
        tileMode = TileMode.Clamp,
    )
    drawText(
        textLayoutResult = layout,
        brush = brush,
        topLeft = Offset.Zero,
    )
}