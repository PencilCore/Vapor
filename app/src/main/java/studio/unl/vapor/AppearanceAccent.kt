// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「自动」强调色的解析结果（0xRRGGBB）：
 * - 动态渐变壁纸：直接取当前渐变配色里最鲜明的一色；
 * - 图片壁纸：在后台对壁纸做 48px 小图解码并提取主色；
 * - 没有背景或取不到彩色：回落默认近白。
 */
@Composable
fun rememberAutoAccentRgb(appearance: AppearanceSettings, isLight: Boolean = false): Int {
    val background = appearance.background(isLight)
    val gradient = background.gradientPalette
    if (gradient != null) {
        return remember(gradient) { autoAccentFromColors(gradient) }
    }
    // 纯色背景：纯色本身够鲜明时取纯色，过于接近中性灰 / 黑白时回落（否则按钮、开关会变成灰黑色）。
    val solid = background.solidColorArgb
    if (solid != null) {
        val r = ((solid shr 16) and 0xFF) / 255f
        val g = ((solid shr 8) and 0xFF) / 255f
        val b = (solid and 0xFF) / 255f
        val chroma = maxOf(r, g, b) - minOf(r, g, b)
        return if (chroma >= 0.12f) solid else AUTO_ACCENT_FALLBACK
    }
    val path = background.wallpaperPath?.takeIf { it.isNotBlank() && background.hasImageWallpaper }
        ?: return AUTO_ACCENT_FALLBACK
    val accent by produceState<Int?>(initialValue = null, key1 = path) {
        value = withContext(Dispatchers.IO) { autoAccentFromWallpaperFile(path) }
    }
    return accent ?: AUTO_ACCENT_FALLBACK
}

/**
 * 浅色模式的默认强调色：近白预设（默认 / 自动回落）在浅底上不再硬生生变成纯黑反色，
 * 而是换成 Logo 蓝 [studio.unl.vapor.ui.theme.VaporColors.LightDefaultAccent]（#00B0FF，与蓝色预设同色、不压暗）。
 */
val LightDefaultAccent: Color
    get() = studio.unl.vapor.ui.theme.VaporColors.LightDefaultAccent

/**
 * 浅色模式下的强调色适配：
 * - 预设强调色（[mode] = [AccentMode.PRESET]）使用 VaporColors.LightAccentOverrides 中手工校过的浅色专用色；
 * - 自定义取色（[AccentMode.CUSTOM]）不查预设替换表、不会被换成别的预设色：保留所选色相与饱和度，
 *   只把过亮的明度二分压到相对亮度 ≤ 0.16（对浅底约 4.5:1 对比度）；
 * - 自动取色（[AccentMode.AUTO]）的近白 / 无彩回落色换成 Logo 蓝 [LightDefaultAccent]，其余同样只压明度。
 * 深色模式原样返回，保证原有观感不变。
 */
fun themeAccentFor(color: Color, isLight: Boolean, mode: AccentMode): Color {
    if (!isLight) return color
    val argb = 0xFF000000L or (color.toArgb().toLong() and 0xFFFFFFL)
    if (mode == AccentMode.PRESET) {
        studio.unl.vapor.ui.theme.VaporColors.LightAccentOverrides[argb]?.let { return it }
    }
    val r = color.red
    val g = color.green
    val b = color.blue
    val max = maxOf(r, g, b)
    val chroma = max - minOf(r, g, b)
    // 近白 / 无彩：只有自动取色的回落色才换成默认蓝；自定义近白色继续走下面的明度压暗，不被换色。
    if (mode == AccentMode.AUTO && max > 0.9f && chroma < 0.08f) return LightDefaultAccent
    if (color.luminance() <= 0.16f) return Color(r, g, b, 1f)

    val hsv = argbToHsv(0xFF000000.toInt() or (argb and 0xFFFFFFL).toInt())
    var lo = 0f
    var hi = hsv[2]
    var best = 0f
    repeat(16) {
        val mid = (lo + hi) / 2f
        val candidate = studio.unl.vapor.ui.theme.opaqueRgb(hsvToArgb(hsv[0], hsv[1], mid) and 0xFFFFFF)
        if (candidate.luminance() <= 0.16f) {
            best = mid
            lo = mid
        } else {
            hi = mid
        }
    }
    return studio.unl.vapor.ui.theme.opaqueRgb(hsvToArgb(hsv[0], hsv[1], best) and 0xFFFFFF)
}

/**
 * 装饰水印用的强调色（浏览器默认页的 Logo 图案等淡化装饰）：
 * 保留所选强调色的原始色相与明度，不走浅色模式的压暗——压暗后的墨色淡化在白底上只会发灰、看不出强调色；
 * 浅色模式下近白 / 无彩（白色预设、自动取色的近白回落）换成 Logo 蓝 [LightDefaultAccent]，避免图案在白底上消失。
 * 深色模式与 [rememberRawAccent] 一致，原样返回。
 */
fun patternAccentFor(raw: Color, isLight: Boolean): Color {
    if (!isLight) return raw
    val max = maxOf(raw.red, raw.green, raw.blue)
    val chroma = max - minOf(raw.red, raw.green, raw.blue)
    return if (max > 0.9f && chroma < 0.08f) LightDefaultAccent else raw
}

/** 当前强调色的原始颜色（不做浅色模式的压暗适配）：预设 / 自定义取所选色，自动跟随背景取色（取不到彩色回落近白）。 */
@Composable
fun rememberRawAccent(appearance: AppearanceSettings, isLight: Boolean = false): Color {
    return when (appearance.accentMode) {
        AccentMode.PRESET -> appearance.accent.color
        AccentMode.CUSTOM -> appearance.customAccentColor
        AccentMode.AUTO -> studio.unl.vapor.ui.theme.opaqueRgb(rememberAutoAccentRgb(appearance, isLight))
    }
}

/** 当前生效的强调色：预设 / 自定义色盘取色 / 自动跟随背景，浅色模式下自动压暗到可读墨色。 */
@Composable
fun rememberResolvedAccent(appearance: AppearanceSettings, isLight: Boolean = false): Color {
    val raw = rememberRawAccent(appearance, isLight)
    val mode = appearance.accentMode
    return remember(raw, isLight, mode) { themeAccentFor(raw, isLight, mode) }
}