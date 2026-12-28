// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.foundation.Canvas
import studio.unl.vapor.ui.theme.VaporColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Gemini 式「流光声波」：几条彼此错开相位的柔和正弦光带叠在一起，带内颜色沿横向缓缓流动，
 * 中间振幅大、两端收成一条细线——朗读 / 实时播报时用来表示「正在说话」。
 *
 * 只负责画，不做显隐：需要时由调用方放进界面，不朗读时直接移出组合树（帧循环随之停止，不空转）。
 */
@Composable
fun VoiceGlowWave(
    modifier: Modifier = Modifier,
    active: Boolean = true,
) {
    var seconds by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) {
                    // 单帧上限 50ms：掉帧时动画也不会突然跳一大段
                    seconds += ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
                }
                last = now
            }
        }
    }
    Canvas(modifier = modifier.semantics { contentDescription = VaporI18n.localize("正在朗读") }) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val cy = h / 2f
        val t = seconds
        val layers = 3
        // 三层光带：不同频率、速度、颜色与相位 —— 叠加出丝带一样的流光
        for (layer in 0 until layers) {
            val phase = layer * 1.37f
            val amp = h * (0.30f - layer * 0.055f)
            val freq1 = (2.2f + layer * 0.55f) * PI.toFloat() / w
            val freq2 = (5.1f - layer * 0.7f) * PI.toFloat() / w
            val speed1 = 1.55f + layer * 0.35f
            val speed2 = -1.15f - layer * 0.22f
            val path = Path()
            val steps = 56
            for (i in 0..steps) {
                val u = i / steps.toFloat()
                val x = u * w
                val env = sin(PI.toFloat() * u).coerceAtLeast(0f).pow(0.85f)
                val y = cy + env * amp * (
                    sin(freq1 * x + t * speed1 + phase) * 0.72f +
                        sin(freq2 * x + t * speed2 + phase * 2.1f) * 0.28f
                    )
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            // 沿横向流动的流光渐变：色标起点随时间平移，像光带在缓缓流动
            val shift = ((t * 0.14f + layer * 0.23f) % 1f + 1f) % 1f
            val colors = glowLayerColors(layer)
            val brush = Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    colors[0].copy(alpha = 0.88f),
                    colors[1].copy(alpha = 0.96f),
                    colors[2].copy(alpha = 0.88f),
                    Color.Transparent,
                ),
                start = Offset(w * (shift - 0.62f), cy),
                end = Offset(w * (shift + 0.62f), cy),
            )
            // 由外到内叠三层：宽而淡的光晕 → 主光带 → 细亮芯，营造柔和的发光边缘
            val scale = 1f - layer * 0.16f
            drawPath(path, brush, alpha = 0.16f, style = Stroke(width = 11f.dp.toPx() * scale, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, brush, alpha = 0.52f, style = Stroke(width = 5.5f.dp.toPx() * scale, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, brush, alpha = 0.95f, style = Stroke(width = 1.8f.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** 每层光带的三种渐变色：蓝 → 紫 → 粉，参考 Gemini 语音光晕的配色。 */
private fun glowLayerColors(layer: Int): List<Color> = when (layer) {
    0 -> VaporColors.VoiceWavePrimary
    1 -> VaporColors.VoiceWaveSecondary
    else -> VaporColors.VoiceWaveCore
}