// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 浅色默认画布（#F5F5F3）与深色默认画布（#111111）的 RGB，用于没有背景图片时的兜底亮度。 */
private const val LIGHT_CANVAS_RGB = 0xF5F5F3
private const val DARK_CANVAS_RGB = 0x111111

/**
 * 估算页面画布实际压在其上的背景平均相对亮度（0 黑..1 白），供 [studio.unl.vapor.ui.theme.VaporColors.CanvasBodyText] 判断正文墨色：
 * - 动态渐变 / 图片壁纸：取背景平均亮度，再按页面底色不透明度与底色混合（透明度越高壁纸占比越大）；
 * - 纯色背景：直接取纯色自身亮度；
 * - 什么都没设：取当前深浅模式默认画布色的亮度。
 * 图片壁纸在 IO 线程解码缩略图求平均，解码完成前先按默认画布兜底，完成后自动更新。
 */
@Composable
internal fun rememberCanvasBackdropLuminance(background: AppearanceBackground, isLight: Boolean): Float {
    val defaultSurfaceLuminance = remember(isLight) {
        relativeLuminanceOfRgb(if (isLight) LIGHT_CANVAS_RGB else DARK_CANVAS_RGB)
    }
    val solidLuminance = solidLuminanceOf(background)
    val gradientColors = background.gradientPalette
    val wallpaperPath = background.wallpaperPath?.takeIf { it.isNotBlank() }
    val surfaceAlpha = background.surfaceAlpha()
    var imageLuminance by remember(wallpaperPath) { mutableStateOf<Float?>(null) }
    LaunchedEffect(wallpaperPath) {
        imageLuminance = if (wallpaperPath == null) {
            null
        } else {
            withContext(Dispatchers.IO) { WallpaperBackdropLuminance.of(wallpaperPath) }
        }
    }
    return remember(solidLuminance, gradientColors, wallpaperPath, imageLuminance, defaultSurfaceLuminance, surfaceAlpha) {
        val backdrop = when {
            gradientColors != null -> averageLuminanceOfColors(gradientColors)
            wallpaperPath != null && imageLuminance != null -> imageLuminance!!
            else -> null
        }
        val surfaceLuminance = solidLuminance ?: defaultSurfaceLuminance
        if (backdrop == null) {
            // 没有图片 / 渐变壁纸：画布不透明，纯色优先，其次默认画布色。
            surfaceLuminance
        } else {
            effectiveSurfaceLuminance(
                backdropLuminance = backdrop,
                surfaceLuminance = surfaceLuminance,
                surfaceAlpha = surfaceAlpha,
            )
        }
    }
}

/** 设置了纯色背景时纯色自身的相对亮度；没设置返回 null。 */
private fun solidLuminanceOf(background: AppearanceBackground): Float? =
    background.solidColorArgb?.let { relativeLuminanceOfRgb(it) }

/** 图片壁纸平均亮度的小缓存：同一张壁纸反复进入组合 / 切换人格时不重复解码。 */
private object WallpaperBackdropLuminance {
    private val cache = HashMap<String, Float?>()

    fun of(path: String): Float? = synchronized(cache) {
        if (cache.containsKey(path)) return cache[path]
        val value = averageLuminanceFromWallpaperFile(path)
        cache[path] = value
        value
    }
}