// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.theme.VaporSans
import kotlin.math.PI
import kotlin.math.sin

/** 一个字自己的排版结果，以及它在整段文字里的左边界（px，取自整段排版，逐字绘制时不会累积取整误差）。 */
private class WaveGlyph(val layout: TextLayoutResult, val x: Float)

/** 一个波动周期：2 秒，慢而轻。 */
private const val WAVE_PERIOD_MILLIS = 2000

/** 相邻两个字之间的相位差（弧度）：约 7 个字铺满一个完整波形，短打码串上也能看出波纹向右手边传。 */
private const val WAVE_PHASE_STEP = 0.9f

/** 最低明暗：波谷处压到 72%，配合上下浮动带出明显的「呼吸」感，同时不抢视线。 */
private const val WAVE_MIN_ALPHA = 0.72f

/**
 * 被去敏保护的内容：轻微的文字波动动画。
 *
 * 每个字沿正弦波微微上下浮动、明暗随之轻微起伏，相邻字错开相位，整段文字看起来像一道缓慢向右传的小波纹。
 * 只读取动画值到绘制层（不逐帧重组、不重新排版）：整段文字只排版一次，每帧只按现有的字位重画一遍字形。
 * 传入的 [text] 应当是已经打码 / 占位的展示文本（如「映射明细」里的 `310••••32`），原文不会进入这里。
 */
@Composable
fun VaporWaveText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    /** 上下浮动幅度；默认 1.6dp，保持「微微」的程度又能一眼看出在动。 */
    amplitude: Dp = 1.6.dp,
    periodMillis: Int = WAVE_PERIOD_MILLIS,
    phaseStep: Float = WAVE_PHASE_STEP,
) {
    if (text.isEmpty()) return
    // 代理对（emoji 等）不做逐字绘制，退回静态文字，避免把代理项截成半个字。
    if (text.any { it.isHighSurrogate() || it.isLowSurrogate() }) {
        VaporText(
            text = text,
            modifier = modifier,
            style = style,
            color = color,
            maxLines = 1,
            localize = false,
        )
        return
    }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val measurer = rememberTextMeasurer()
    val mergedStyle = remember(style, color) {
        style.copy(
            fontFamily = style.fontFamily ?: VaporSans,
            color = color,
            localeList = LocaleList(VaporI18n.localeTag),
        )
    }
    val measured = remember(text, mergedStyle, density, layoutDirection, measurer) {
        measurer.measure(
            text = text,
            style = mergedStyle,
            overflow = TextOverflow.Clip,
            softWrap = false,
            maxLines = 1,
            layoutDirection = layoutDirection,
            density = density,
        )
    }
    val glyphs = remember(text, measured, mergedStyle, density, layoutDirection, measurer) {
        List(text.length) { index ->
            WaveGlyph(
                layout = measurer.measure(
                    text = text.substring(index, index + 1),
                    style = mergedStyle,
                    overflow = TextOverflow.Clip,
                    softWrap = false,
                    maxLines = 1,
                    layoutDirection = layoutDirection,
                    density = density,
                ),
                x = measured.getHorizontalPosition(index, usePrimaryDirection = true),
            )
        }
    }
    val transition = rememberInfiniteTransition(label = "vapor_wave_text")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = periodMillis, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "vapor_wave_text_phase",
    )
    val width = with(density) { measured.size.width.toDp() }
    val height = with(density) { measured.size.height.toDp() }
    Canvas(
        modifier = modifier
            .size(width, height)
            .semantics { contentDescription = text },
    ) {
        val amplitudePx = amplitude.toPx()
        val base = phase.value
        for (index in glyphs.indices) {
            val glyph = glyphs[index]
            val wave = sin(base - index * phaseStep)
            val alpha = color.alpha * (WAVE_MIN_ALPHA + (1f - WAVE_MIN_ALPHA) * (0.5f + 0.5f * wave))
            drawText(
                textLayoutResult = glyph.layout,
                color = color.copy(alpha = alpha),
                topLeft = Offset(glyph.x, wave * amplitudePx),
            )
        }
    }
}