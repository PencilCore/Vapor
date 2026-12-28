// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** 自动取色 / 背景取色的纯色工具：HSV 换算、突出色提取、壁纸像素采样。 */

/** 背景接近中性灰、取不出可用强调色时的回落值（默认近白强调色）。 */
internal const val AUTO_ACCENT_FALLBACK = 0xFFFCFCFC.toInt()

/** HSV（色相 0–360，饱和度 0–1，明度 0–1）→ 不透明 ARGB。 */
fun hsvToArgb(hue: Float, saturation: Float, value: Float): Int {
    val h = ((hue % 360f) + 360f) % 360f
    val s = saturation.coerceIn(0f, 1f)
    val v = value.coerceIn(0f, 1f)
    val c = v * s
    val second = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = v - c
    val r1: Float
    val g1: Float
    val b1: Float
    when {
        h < 60f -> {
            r1 = c; g1 = second; b1 = 0f
        }
        h < 120f -> {
            r1 = second; g1 = c; b1 = 0f
        }
        h < 180f -> {
            r1 = 0f; g1 = c; b1 = second
        }
        h < 240f -> {
            r1 = 0f; g1 = second; b1 = c
        }
        h < 300f -> {
            r1 = second; g1 = 0f; b1 = c
        }
        else -> {
            r1 = c; g1 = 0f; b1 = second
        }
    }
    val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
    val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
    val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

/** ARGB → 长度 3 的 [色相 0–360, 饱和度 0–1, 明度 0–1]。 */
fun argbToHsv(argb: Int): FloatArray {
    val r = ((argb ushr 16) and 0xFF) / 255f
    val g = ((argb ushr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val hue = when {
        delta < 1e-6f -> 0f
        max == r -> 60f * (((g - b) / delta) % 6f)
        max == g -> 60f * ((b - r) / delta + 2f)
        else -> 60f * ((r - g) / delta + 4f)
    }
    val saturation = if (max <= 1e-6f) 0f else delta / max
    return floatArrayOf(((hue % 360f) + 360f) % 360f, saturation, max)
}

/**
 * 把从背景取到的颜色校正成适合深色界面的强调色：
 * 中性灰直接回落默认近白；彩色则保证足够饱和、足够亮，避免取到灰扑扑或发黑的强调色。
 */
fun vividAccentFromColor(rgb: Int): Int {
    val hsv = argbToHsv(rgb)
    if (hsv[1] < 0.10f) return AUTO_ACCENT_FALLBACK
    val saturation = hsv[1].coerceAtLeast(0.62f)
    val value = hsv[2].coerceIn(0.78f, 0.96f)
    return hsvToArgb(hsv[0], saturation, value)
}

/**
 * 自动强调色（动态渐变）：在一组背景配色里挑最鲜明的一色（饱和度高、不过暗），再校正为强调色。
 * 没有可用彩色时回落默认近白。
 */
fun autoAccentFromColors(colors: List<Int>): Int {
    var bestScore = -1f
    var bestColor = AUTO_ACCENT_FALLBACK
    for (color in colors) {
        val hsv = argbToHsv(color or (0xFF shl 24))
        if (hsv[1] < 0.10f) continue
        val score = hsv[1] * (0.35f + hsv[2])
        if (score > bestScore) {
            bestScore = score
            bestColor = color
        }
    }
    return if (bestScore < 0f) AUTO_ACCENT_FALLBACK else vividAccentFromColor(bestColor)
}

/**
 * 自动强调色（壁纸图片）：按 15° 色相分桶统计饱和度×明度权重，取权重最高的色相桶的平均色，
 * 再校正为强调色；整张图接近灰白 / 纯黑时回落默认近白。
 */
fun autoAccentFromBitmap(bitmap: Bitmap): Int {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return AUTO_ACCENT_FALLBACK
    val bins = 24
    val weights = FloatArray(bins)
    val sumR = FloatArray(bins)
    val sumG = FloatArray(bins)
    val sumB = FloatArray(bins)
    var total = 0f
    val stepX = (width / 40).coerceAtLeast(1)
    val stepY = (height / 40).coerceAtLeast(1)
    var y = 0
    while (y < height) {
        var x = 0
        while (x < width) {
            val pixel = bitmap.getPixel(x, y)
            val hsv = argbToHsv(pixel)
            if (hsv[1] >= 0.16f && hsv[2] >= 0.15f) {
                val bin = (hsv[0] / (360f / bins)).toInt().coerceIn(0, bins - 1)
                val weight = hsv[1] * hsv[2]
                weights[bin] += weight
                sumR[bin] += ((pixel ushr 16) and 0xFF) * weight
                sumG[bin] += ((pixel ushr 8) and 0xFF) * weight
                sumB[bin] += (pixel and 0xFF) * weight
                total += weight
            }
            x += stepX
        }
        y += stepY
    }
    if (total <= 0.001f) return AUTO_ACCENT_FALLBACK
    var bestBin = 0
    for (i in 1 until bins) {
        if (weights[i] > weights[bestBin]) bestBin = i
    }
    val w = weights[bestBin]
    if (w <= 0f) return AUTO_ACCENT_FALLBACK
    val avg = (0xFF shl 24) or
        ((sumR[bestBin] / w).roundToInt().coerceIn(0, 255) shl 16) or
        ((sumG[bestBin] / w).roundToInt().coerceIn(0, 255) shl 8) or
        (sumB[bestBin] / w).roundToInt().coerceIn(0, 255)
    return vividAccentFromColor(avg)
}

/** 把动态渐变的其中一帧渲染成 50×50 像素表（0xRRGGBB），供背景取色逐点采样。 */
fun renderTwallpaperFrame(colors: List<Int>): IntArray {
    val rgb = colors.take(MAX_GRADIENT_COLORS).toIntArray().takeIf { it.isNotEmpty() } ?: intArrayOf(0x808080)
    val pixels = IntArray(TwallpaperRenderer.SIZE * TwallpaperRenderer.SIZE)
    TwallpaperRenderer.render(rgb, TwallpaperRenderer.anchors(0), pixels)
    for (i in pixels.indices) pixels[i] = pixels[i] and 0xFFFFFF
    return pixels
}

/** 在 [renderTwallpaperFrame] 的像素表里按归一化坐标 (nx, ny) 取色。 */
fun sampleFrameAt(frame: IntArray, nx: Float, ny: Float): Int {
    val size = TwallpaperRenderer.SIZE
    if (frame.size < size * size) return 0x808080
    val x = (nx.coerceIn(0f, 0.9999f) * size).toInt().coerceIn(0, size - 1)
    val y = (ny.coerceIn(0f, 0.9999f) * size).toInt().coerceIn(0, size - 1)
    return frame[y * size + x]
}

/** 按 ContentScale.Crop 的显示方式，把预览框内 (nx, ny) 映射回位图像素并取色。 */
fun sampleCroppedBitmapAt(bitmap: Bitmap, nx: Float, ny: Float, boxWidth: Float, boxHeight: Float): Int {
    val bw = bitmap.width
    val bh = bitmap.height
    if (bw <= 0 || bh <= 0) return 0x808080
    val x = nx.coerceIn(0f, 1f)
    val y = ny.coerceIn(0f, 1f)
    val boxAspect = if (boxHeight > 0f && boxWidth > 0f) boxWidth / boxHeight else bw.toFloat() / bh
    val bitmapAspect = bw.toFloat() / bh
    val px: Float
    val py: Float
    if (bitmapAspect > boxAspect) {
        // 位图比预览框更宽：左右被裁掉，只显示中间一段。
        val visibleW = bh * boxAspect
        val left = (bw - visibleW) / 2f
        px = left + x * visibleW
        py = y * bh
    } else {
        val visibleH = bw / boxAspect
        val top = (bh - visibleH) / 2f
        px = x * bw
        py = top + y * visibleH
    }
    val cx = px.toInt().coerceIn(0, bw - 1)
    val cy = py.toInt().coerceIn(0, bh - 1)
    return bitmap.getPixel(cx, cy) and 0xFFFFFF
}

/** 对壁纸图片源文件做小图解码并提取自动强调色（在 IO 线程调用）；解码失败返回 null。 */
fun autoAccentFromWallpaperFile(path: String): Int? {
    val bitmap = AppearanceWallpaperStore.decodeFile(path, 48) ?: return null
    return try {
        autoAccentFromBitmap(bitmap)
    } finally {
        bitmap.recycle()
    }
}

/** 浅色模式画布正文（#333333 深墨）对比度不如亮墨时的画布亮度分界：画布平均相对亮度低于该值就改用亮墨。 */
const val CANVAS_DARK_INK_LUMINANCE_THRESHOLD = 0.24f

/** sRGB 单通道线性化（WCAG 相对亮度计算用）。 */
private fun srgbToLinear(channel: Float): Float =
    if (channel <= 0.03928f) channel / 12.92f else ((channel + 0.055f) / 1.055f).pow(2.4f)

/** 颜色（取低 24 位 RGB）的 WCAG 相对亮度：0 黑..1 白。 */
fun relativeLuminanceOfRgb(rgb: Int): Float {
    val r = srgbToLinear(((rgb ushr 16) and 0xFF) / 255f)
    val g = srgbToLinear(((rgb ushr 8) and 0xFF) / 255f)
    val b = srgbToLinear((rgb and 0xFF) / 255f)
    return 0.2126f * r + 0.7152f * g + 0.0722f * b
}

/** 一组背景配色（0xRRGGBB）的平均相对亮度：先按通道求平均色再算亮度，贴近人眼对整体明暗的观感。 */
fun averageLuminanceOfColors(colors: List<Int>): Float {
    if (colors.isEmpty()) return 0.5f
    var r = 0f
    var g = 0f
    var b = 0f
    for (color in colors) {
        r += ((color ushr 16) and 0xFF) / 255f
        g += ((color ushr 8) and 0xFF) / 255f
        b += (color and 0xFF) / 255f
    }
    val inv = 1f / colors.size
    val avg = (((r * inv) * 255f).roundToInt().coerceIn(0, 255) shl 16) or
        (((g * inv) * 255f).roundToInt().coerceIn(0, 255) shl 8) or
        ((b * inv) * 255f).roundToInt().coerceIn(0, 255)
    return relativeLuminanceOfRgb(avg)
}

/**
 * 页面画布最终呈现的平均相对亮度：背景平均亮度 [backdropLuminance] 上叠一层不透明度为 [surfaceAlpha] 的底色 [surfaceLuminance]。
 * 透明度 0（底色全不透明）时就是底色本身；透明度 1 时完全透出背景。
 */
fun effectiveSurfaceLuminance(backdropLuminance: Float, surfaceLuminance: Float, surfaceAlpha: Float): Float {
    val alpha = surfaceAlpha.coerceIn(0f, 1f)
    return backdropLuminance.coerceIn(0f, 1f) * (1f - alpha) + surfaceLuminance.coerceIn(0f, 1f) * alpha
}

/** 对壁纸图片源文件做小图解码并求平均相对亮度（在 IO 线程调用）；解码失败返回 null。 */
fun averageLuminanceFromWallpaperFile(path: String): Float? {
    val bitmap = AppearanceWallpaperStore.decodeFile(path, 48) ?: return null
    return try {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        var r = 0f
        var g = 0f
        var b = 0f
        var count = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val pixel = bitmap.getPixel(x, y)
                r += ((pixel ushr 16) and 0xFF) / 255f
                g += ((pixel ushr 8) and 0xFF) / 255f
                b += (pixel and 0xFF) / 255f
                count++
            }
        }
        if (count == 0) return null
        val avg = (((r / count) * 255f).roundToInt().coerceIn(0, 255) shl 16) or
            (((g / count) * 255f).roundToInt().coerceIn(0, 255) shl 8) or
            ((b / count) * 255f).roundToInt().coerceIn(0, 255)
        relativeLuminanceOfRgb(avg)
    } finally {
        bitmap.recycle()
    }
}