// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import studio.unl.vapor.ProviderBrand
import studio.unl.vapor.rememberProviderLogoBitmap
import studio.unl.vapor.ui.theme.VaporColors
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * 宠物头饰叠层：独立覆盖在 Vapor 云朵 Logo 上方、固定右上角的模型小吉祥物（如 DeepSeek 小鲸鱼）。
 *
 * 单独成层（不参与 Logo 取景、不参与云朵旋转）：
 * - 不影响云朵 Logo 的大小，云朵始终按自身外接圆取景；
 * - 不随云朵自转 / 整体旋转，始终停在同一画布的右上角、压住一点云边；
 * - 只自己做轻微上下浮动与歪头。调用方让画布与 Logo 同尺寸即可（fillMaxSize / matchParentSize）。
 *
 * @param brandKey 对应模型品牌图标 key（见 [studio.unl.vapor.vaporPetBrandKey]）
 * @param playing 为 false 时暂停帧循环，只画静止姿态
 * @param tintFallback 非 DeepSeek 的单色 SVG 品牌图标跟随的 Logo 主色
 * @param unifiedTint 非 null 时忽略品牌配色，整只宠物统一着这一种颜色（新建页：浅色白、深色主题色）
 */
@Composable
internal fun VaporPetOverlay(
    brandKey: String,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
    tintFallback: Color = VaporColors.LogoAccent,
    unifiedTint: Color? = null,
) {
    val bitmap = rememberProviderLogoBitmap(brandKey, 512)
    val sprite = if (bitmap != null) vaporPetSprite(bitmap, brandKey, tintFallback, unifiedTint) else null
    if (sprite == null) return

    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        val pacer = VaporFramePacer(if (VaporEffects.powerSave) 30 else 60)
        while (true) {
            withFrameNanos { now ->
                pacer.maxFps = if (VaporEffects.powerSave) 30 else 60
                var remaining = pacer.onFrame(now)
                while (remaining > 0f) {
                    val slice = remaining.coerceAtMost(0.05f)
                    phase = ((phase + TAU_PET / PET_BOB_PERIOD * slice) % TAU_PET)
                    remaining -= slice
                }
            }
        }
    }

    Canvas(modifier = modifier) {
        val side = min(size.width, size.height)
        val cx = size.width * PET_CENTER_X
        val cy = size.height * PET_CENTER_Y
        val bob = sin(phase) * side * PET_BOB_FRACTION
        val sway = sin(phase * 0.5f) * PET_SWAY_DEG
        val box = (side * PET_SIZE).toInt().coerceAtLeast(1)
        withTransform({
            translate(0f, bob)
            rotate(sway, pivot = Offset(cx, cy))
            translate(cx - box / 2f, cy - box / 2f)
        }) {
            drawImage(
                image = sprite.bitmap,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(sprite.bitmap.width, sprite.bitmap.height),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(box, box),
                colorFilter = sprite.tint?.let { ColorFilter.tint(it) },
                filterQuality = FilterQuality.Medium,
            )
        }
    }
}

// ---- 固定位置与尺寸（相对同尺寸 Logo 画布边长的比例）----
// 云朵在画布里居中、半径约 0.485 边长；中心放在 (.81, .18) 正好压住云朵右上角并完整留在画布内。
private const val PET_CENTER_X = 0.81f
private const val PET_CENTER_Y = 0.18f

/** 宠物边长占画布边长的比例（约为云朵直径的 1/3）。 */
private const val PET_SIZE = 0.32f

/** 上下浮动幅度（占画布边长比例）与歪头角度。 */
private const val PET_BOB_FRACTION = 0.0075f
private const val PET_SWAY_DEG = 3.2f
private const val PET_BOB_PERIOD = 2.4f
private const val TAU_PET = (PI * 2.0).toFloat()

/** DeepSeek 品牌蓝：鲸鱼头饰的专属颜色，在深 / 浅色主题下都清晰可辨。 */
private val PetWhaleColor = Color(0xFF4D6BFE)

/** 宠物头饰的绘制素材：位图 + 着色（null 保留位图原色，如彩色 PNG）。 */
internal data class VaporPetSprite(val bitmap: ImageBitmap, val tint: Color?)

/**
 * 按模型品牌生成宠物头饰绘制素材：DeepSeek 固定品牌蓝（鲸鱼），
 * 其它品牌的单色 SVG 跟随 Logo 主色 [fallbackTint]，彩色 PNG 保留原色；
 * 传入 [unifiedTint] 时忽略品牌配色，鲸鱼与彩色 PNG 也统一着该色。
 */
internal fun vaporPetSprite(
    bitmap: ImageBitmap,
    brandKey: String,
    fallbackTint: Color,
    unifiedTint: Color? = null,
): VaporPetSprite {
    val tint = unifiedTint ?: when {
        brandKey == "DEEPSEEK" -> PetWhaleColor
        ProviderBrand.assetFile(brandKey)?.endsWith(".png", ignoreCase = true) == true -> null
        else -> fallbackTint
    }
    return VaporPetSprite(bitmap, tint)
}