// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion

/**
 * VaporUI press feedback: no Material ripple. Components combine a subtle scale with a translucent state overlay
 * (90–140ms); pressed content keeps its semantic colors.
 */
@Composable
fun rememberVaporInteractionSource(): MutableInteractionSource = remember { MutableInteractionSource() }

@Composable
fun Modifier.vaporClickable(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    onClick: () -> Unit,
): Modifier = clickable(
    interactionSource = interactionSource,
    indication = null,
    enabled = enabled,
    onClick = onClick,
)

/** Press overlay: translucent state layer (default 12%) for icon buttons, cards and tiles. */
fun Modifier.vaporPressOverlay(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    color: Color = VaporColors.StateOverlayPress,
    durationMillis: Int = VaporMotion.DurationState,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val alpha by animateFloatAsState(
        targetValue = if (pressed && enabled) 1f else 0f,
        animationSpec = tween(durationMillis = durationMillis),
        label = "vaporPressOverlay",
    )
    drawWithContent {
        drawContent()
        if (alpha > 0f) {
            drawRect(color = color, alpha = alpha)
        }
    }
}

/** 按压时整体缩放到 0.985，对应原型 `button:active { transform: scale(.985) }`。 */
fun Modifier.vaporPressScale(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.985f else 1f,
        animationSpec = tween(durationMillis = VaporMotion.DurationPress, easing = VaporMotion.Standard),
        label = "vaporPressScale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
