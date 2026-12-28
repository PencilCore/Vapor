// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import studio.unl.vapor.ui.theme.VaporColors

/**
 * 「我的 Vapor」小玩具与 Logo 渲染之间的指令通道。
 *
 * 手势只往 [VaporToyController] 里投递即时冲量（拖拽角度、惯性、视线位置、戳一下），
 * 真正的积分交给 [VaporToyLogo] 里的帧循环（与聊天页 Logo 共用同一套 motion 物理），
 * 所以玩具页面销毁后不会留下任何残留状态。
 */
class VaporToyController {
    internal var motion: VaporLogoMotion? = null
        private set

    internal fun attach(m: VaporLogoMotion) {
        motion = m
    }

    internal fun detach(m: VaporLogoMotion) {
        if (motion === m) motion = null
    }

    /** 按住云朵：暂停自动自转并清惯性；松手后恢复自动自转。 */
    fun holdSpin(held: Boolean) {
        motion?.toyHoldSpin(held)
    }

    /** 跟手旋转的角度增量（度）。 */
    fun dragSpin(deltaDeg: Float) {
        motion?.toyDragSpin(deltaDeg)
    }

    /** 松手惯性（度/秒）。 */
    fun flingSpin(velocityDegPerSec: Float) {
        motion?.toyFlingSpin(velocityDegPerSec)
    }

    /** 拖眼睛：传 -1.08..1.08 的视线位置；传 null 回到圆球自动跟随。 */
    fun look(x: Float?) {
        motion?.lookOverride = x?.coerceIn(-1.08f, 1.08f)
    }

    /** 戳一下：Q 弹 + 眨眼 + 轻晃。 */
    fun poke() {
        motion?.toyPoke()
    }

    /** 只眨一下眼。 */
    fun blink() {
        motion?.toyBlink()
    }
}

/**
 * 可互动的 Vapor 动态 Logo（「我的 Vapor」专用）。
 *
 * 与聊天页的 [VaporLogo] 共用同一份 [VaporLogoMotion] 与 [drawVaporLogo] 绘制：
 * - [preset] 变化时：换 id 走 650ms 预设平滑过渡；同一 id 的实时改参走 140ms 短过渡（滑条跟手）。
 * - 交互冲量（拖云朵旋转 / 拖眼跟随 / 戳一下）叠加在预设动画之上，不破坏原有相位。
 * - 帧循环用 [VaporFramePacer] 按真实 vsync 时间累计步进：常规档跟随屏幕刷新率（60 / 90 / 120Hz 跑满），
 *   省电档限 30fps；不再用固定阈值硬比单帧间隔而隔帧丢步。
 * - 宠物头饰（DeepSeek 小鲸鱼）是独立的固定右上角叠层 [VaporPetOverlay]，不参与取景、不影响云朵大小。
 */
@Composable
internal fun VaporToyLogo(
    preset: VaporLogoPreset,
    controller: VaporToyController,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
    tint: Color = VaporColors.LogoAccent,
    contentDescription: String? = "Vapor",
) {
    val motion = remember { VaporLogoMotion(preset) }
    val latestPreset by rememberUpdatedState(preset)

    DisposableEffect(controller) {
        controller.attach(motion)
        onDispose { controller.detach(motion) }
    }

    // 同一预设实时改参（滑条 / 捏合）：短过渡重定位；换预设时 toyRetarget 直接忽略，由 step 走 650ms 插值。
    // 用 SideEffect 按 preset 实例去重（remember(cfg) 保证每次改参才换新实例），滑条拖动不再每帧起停协程。
    val lastRetargeted = remember { arrayOfNulls<VaporLogoPreset>(1) }
    SideEffect {
        if (lastRetargeted[0] !== preset) {
            lastRetargeted[0] = preset
            motion.toyRetarget(preset)
        }
    }

    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        val pacer = VaporFramePacer(if (VaporEffects.powerSave) 30 else 0)
        while (true) {
            withFrameNanos { now ->
                pacer.maxFps = if (VaporEffects.powerSave) 30 else 0
                var remaining = pacer.onFrame(now)
                while (remaining > 0f) {
                    val slice = remaining.coerceAtMost(0.05f)
                    motion.step(slice, latestPreset)
                    remaining -= slice
                }
            }
        }
    }

    val description = contentDescription
    Canvas(
        modifier = modifier
            // 透明底 Logo：眼睛用 BlendMode.Clear 真正挖空，必须走离屏缓冲，否则会把底下的页面一起擦掉。
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .then(
                if (description != null) {
                    Modifier.semantics { this.contentDescription = description }
                } else {
                    Modifier
                },
            ),
    ) {
        drawVaporLogo(motion = motion, tint = tint)
    }
}