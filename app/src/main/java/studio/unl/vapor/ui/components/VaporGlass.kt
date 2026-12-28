// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.theme.VaporMotion

/**
 * 毛玻璃背景控制器：Popup / Dialog / Sheet 打开时向宿主登记，宿主据此模糊并压暗底层内容，
 * 让半透明玻璃面板透出真实的后方模糊而不是一张纯色贴片。
 */
@Stable
class GlassBackdropState {
    var requests by mutableIntStateOf(0)
        private set

    val active: Boolean
        get() = requests > 0

    fun acquire() {
        requests += 1
    }

    fun release() {
        requests = (requests - 1).coerceAtLeast(0)
    }
}

val LocalGlassBackdrop = staticCompositionLocalOf<GlassBackdropState?> { null }

@Composable
fun rememberGlassBackdropState(): GlassBackdropState = remember { GlassBackdropState() }

/** 弹层显示期间登记背景模糊；组合离开时自动释放。 */
@Composable
fun GlassBackdropRequest() {
    val state = LocalGlassBackdrop.current ?: return
    DisposableEffect(state) {
        state.acquire()
        onDispose { state.release() }
    }
}

/**
 * 给遮罩层 / 弹层后面的内容加真实背景模糊（Android 12+ RenderEffect）。
 * [active] 变化时模糊半径与内容缩放平滑过渡，关闭后立即卸掉 RenderEffect 避免无谓开销。
 */
@Composable
fun Modifier.glassBackdrop(
    active: Boolean,
    radius: Dp = 18.dp,
    durationMillis: Int = 260,
): Modifier {
    val density = LocalDensity.current
    val blurAllowed = VaporEffects.blurEnabled
    val radiusPx by animateFloatAsState(
        targetValue = if (active && blurAllowed) with(density) { radius.toPx() } else 0f,
        animationSpec = tween(durationMillis, easing = VaporMotion.EmphDecelerate),
        label = "glassBackdropRadius",
    )
    return this.graphicsLayer {
        renderEffect = if (radiusPx > 0.5f) {
            BlurEffect(radiusPx, radiusPx, TileMode.Clamp)
        } else {
            null
        }
        clip = true
    }
}

/**
 * 跟手进度版背景模糊：模糊半径直接取 `radius × progress()`（0..1），
 * 在绘制阶段读取进度，拖到哪模糊到哪，不额外起动画；进度为 0 时不挂 RenderEffect。
 */
@Composable
fun Modifier.glassBackdrop(
    progress: () -> Float,
    radius: Dp = 18.dp,
): Modifier {
    if (!VaporEffects.blurEnabled) return this
    val radiusPx = with(LocalDensity.current) { radius.toPx() }
    return this.graphicsLayer {
        val current = radiusPx * progress().coerceIn(0f, 1f)
        renderEffect = if (current > 0.5f) {
            BlurEffect(current, current, TileMode.Clamp)
        } else {
            null
        }
        clip = true
    }
}
