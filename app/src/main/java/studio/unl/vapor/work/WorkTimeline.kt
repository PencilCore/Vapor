// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import studio.unl.vapor.annotationInkRegion
import studio.unl.vapor.tint
import studio.unl.vapor.rememberAnnotationInkState
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporLogo
import studio.unl.vapor.ui.components.VaporLogoState
import studio.unl.vapor.ui.theme.VaporColors

/**
 * 时间线节点：左侧槽位放状态徽章，右侧放内容。
 * 纵向导引线只在绘制阶段补两段，不占布局高度。
 */
@Composable
internal fun TimelineNode(
    icon: ImageVector? = null,
    logo: Boolean = false,
    phase: StepPhase,
    terminal: Boolean,
    upperLink: Boolean = true,
    modifier: Modifier = Modifier,
    body: @Composable () -> Unit,
) {
    val guideInk = VaporColors.OutlineVariant
    // 「已完成」的节点徽章也是直接画在页面底色上的注释图标：跟随实时壁纸亮度换墨，不再用固定灰。
    val inkState = rememberAnnotationInkState()
    val ink = inkState.ink
    // 浅色模式已完成节点的左侧小标志统一走强调色（和运行中的节点一致）；深色保持原来的墨白。
    val badgeTint = if (phase == StepPhase.Complete) {
        if (VaporColors.isLight) VaporColors.Primary else ink.tint(VaporColors.OnSurface, baseAlpha = 0.78f)
    } else {
        null
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .annotationInkRegion(inkState)
            .drawBehind {
                val axis = RailSlotWidth.toPx() / 2f
                val thick = 1.dp.toPx()
                val halo = phase != StepPhase.Complete
                val diameter = (if (halo) NodeOrbSize else NodeGlyphSize).toPx()
                val clearance = (if (halo) 2.5.dp else 3.5.dp).toPx()
                val centerY = RailRowHeight.toPx() / 2f
                val upperStop = centerY - diameter / 2f - clearance
                val lowerStart = centerY + diameter / 2f + clearance
                if (upperLink && upperStop > 0f) {
                    drawLine(
                        color = guideInk,
                        start = Offset(axis, 0f),
                        end = Offset(axis, upperStop),
                        strokeWidth = thick,
                        cap = StrokeCap.Round,
                    )
                }
                if (!terminal && size.height > lowerStart) {
                    drawLine(
                        color = guideInk,
                        start = Offset(axis, lowerStart),
                        end = Offset(axis, size.height),
                        strokeWidth = thick,
                        cap = StrokeCap.Round,
                    )
                }
            },
    ) {
        Box(
            modifier = Modifier
                .width(RailSlotWidth)
                .height(RailRowHeight),
            contentAlignment = Alignment.Center,
        ) {
            NodeBadge(icon = icon, logo = logo, phase = phase, iconTint = badgeTint)
        }
        Spacer(modifier = Modifier.width(RailTextGap))
        Box(modifier = Modifier.weight(1f)) {
            body()
        }
    }
}

@Composable
private fun NodeBadge(icon: ImageVector?, logo: Boolean, phase: StepPhase, iconTint: Color? = null) {
    val breathing = rememberOrbPulse(active = phase == StepPhase.Busy)
    when (phase) {
        StepPhase.Busy -> Box(
            modifier = Modifier
                .size(NodeOrbSize)
                // 云朵永远不半透明：只有普通图标参与呼吸透明度，云朵分支保持实心。
                .graphicsLayer { alpha = if (logo) 1f else (breathing?.value ?: 1f) }
                .background(VaporColors.PrimaryTint),
            contentAlignment = Alignment.Center,
        ) {
            if (logo) {
                VaporLogo(
                    modifier = Modifier.size(13.dp),
                    state = VaporLogoState.Thinking,
                    tint = VaporColors.Primary,
                    contentDescription = null,
                )
            } else if (icon != null) {
                VaporIcon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = VaporColors.Primary,
                )
            }
        }

        StepPhase.Error -> Box(
            modifier = Modifier
                .size(NodeOrbSize)
                .background(VaporColors.Error.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center,
        ) {
            if (logo) {
                VaporLogo(
                    modifier = Modifier.size(13.dp),
                    state = VaporLogoState.Afk,
                    playing = false,
                    tint = VaporColors.Error,
                    contentDescription = null,
                )
            } else if (icon != null) {
                VaporIcon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = VaporColors.Error,
                )
            }
        }

        StepPhase.Complete -> if (logo) {
            // 已完成的阶段条目用静止 Logo 姿态，不占帧循环重绘。
            VaporLogo(
                modifier = Modifier.size(NodeGlyphSize),
                state = VaporLogoState.Afk,
                playing = false,
                tint = iconTint ?: VaporColors.OnSurfaceVariant,
                contentDescription = null,
            )
        } else if (icon != null) {
            VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(NodeGlyphSize),
                tint = iconTint ?: VaporColors.TextTertiary,
            )
        }
    }
}