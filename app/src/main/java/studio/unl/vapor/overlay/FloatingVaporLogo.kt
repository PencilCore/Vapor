// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.overlay

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import studio.unl.vapor.ui.components.VaporEffects
import studio.unl.vapor.ui.components.VaporLogo
import studio.unl.vapor.ui.components.VaporLogoState
import studio.unl.vapor.ui.theme.VaporColors

/** 悬浮球 Logo 的直径（dp）与默认云朵自转周期（ms）：前台/虚拟屏悬浮球与操作面板共用同一套外观。 */
internal const val FloatingLogoSizeDp = 58
private const val FloatingLogoSpinPeriodMs = 6200f

/**
 * 统一悬浮球 Logo：透明底、无底板，只有强调色 Vapor 云朵球（跟随当前主题强调色，深浅色都用解析后的强调色）。
 * 云朵匀速自转，眼睛固定望向屏幕内侧上方（贴左边缘向右上看，贴右边缘向左上看）；
 * 贴边半藏的悬浮球不显示眼睛（[showEyes] 为 false），只露出旋转的云朵。
 * 眼神偏移比上一版再往球心收回一档（横向 96→72、向上 84→63），不顶到云朵边缘。
 * 只在前台操作 / 虚拟屏操作期间显示；朗读时不显示任何悬浮 Logo。
 *
 * 帧率优化：
 * - 自转由自己的限帧帧循环按经过时间算角度，写进一个只在绘制阶段读取的 State（经 [VaporLogo] 的
 *   `cloudSpinDegProvider`），逐帧只重绘 Canvas，不再触发整棵悬浮球 Composable 的重组；
 * - 常规 60fps、省电档（[VaporEffects.powerSave]）降到 30fps；[spinning] 为 false（球被胶囊盖住保活 / 隐藏中）时停循环、停重绘。
 */
@Composable
internal fun FloatingVaporLogo(
    sideIsLeft: Boolean,
    modifier: Modifier = Modifier,
    contentDescription: String? = "Vapor",
    spinning: Boolean = true,
    showEyes: Boolean = true,
) {
    val spinDeg = remember { mutableFloatStateOf(0f) }
    val spinEnabled = spinning
    LaunchedEffect(spinEnabled) {
        if (!spinEnabled) {
            spinDeg.floatValue = 0f
            return@LaunchedEffect
        }
        var startNanos = 0L
        var lastPushNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (startNanos == 0L) {
                    startNanos = now
                    lastPushNanos = now
                }
                val interval = if (VaporEffects.powerSave) 33_333_333L else 16_666_667L
                if (now - lastPushNanos >= interval) {
                    lastPushNanos = now
                    val elapsedMs = (now - startNanos) / 1_000_000f
                    spinDeg.floatValue = (elapsedMs % FloatingLogoSpinPeriodMs) / FloatingLogoSpinPeriodMs * 360f
                }
            }
        }
    }
    val inward = if (sideIsLeft) 1f else -1f
    Box(modifier = modifier) {
        // Loading 预设本身不动眼睛，外部只覆盖云朵旋转角：云朵持续转、眼神固定。
        VaporLogo(
            modifier = Modifier.fillMaxSize(),
            state = VaporLogoState.Loading,
            playing = false,
            tint = VaporColors.Primary,
            contentDescription = contentDescription,
            gaze = Offset(inward * 72f, -63f),
            cloudSpinDegProvider = { spinDeg.floatValue },
            showEyes = showEyes,
        )
    }
}