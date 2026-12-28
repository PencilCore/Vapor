// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.graphics.Bitmap
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.theme.VaporColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 工作过程「注释文字」（思考过程正文与状态行、阶段正文、摘要行、工具调用标题 / 结果 / 耗时、等待行）的实时可读性适配：
 *
 * 这些文字直接画在半透明页面底色上，没有卡片底板。深色模式把「页面底色 叠在 实时壁纸」之后，
 * 文字正后方那块背景的真实颜色会随时间变化（动态渐变流动、壁纸透出、翻页位移），
 * 固定墨色在亮色渐变 / 浅色照片上会糊成一片。这里参考成熟开源做法实时纠正：
 * - 按 WCAG 相对亮度 / 对比度公式（AOSP ColorUtils.calculateLuminance / calculateContrast 同款）度量文字正后方区域；
 * - 参考 AndroidX Palette Swatch「黑墨白墨按各自对比度择优」：白字对比不过时改用近黑墨，而不是硬叠底板；
 * - 背景偏亮但还轮不到换墨，按目标对比度反推最小压暗底板（HarmonyOS EffectKit createColorPicker 按区域取色
 *   再算最小遮罩透明度的思路）；细节越花，字缘暗色柔光越明显，并适当提亮文字。
 *
 * 壁纸层每渲染一帧就把低分辨率像素发布到 [LiveBackdrop]，每块文字以约 5Hz 轮询自己所在区域的统计量，
 * 量化后仅在需要变化时才更新，避免逐帧重组与文字忽明忽暗。
 */

/** 思考过程正文基准字号（sp）：比旧版 13.5sp 略大，配合实时墨色提升长段可读性。 */
const val ThoughtTextFontSizeSp = 14f

/** sRGB 通道（0..1）线性化后按 WCAG 权重求相对亮度：0 黑、1 白。 */
internal fun relativeLuminance(r: Float, g: Float, b: Float): Float {
    fun linear(c: Float): Float {
        val v = c.coerceIn(0f, 1f)
        return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    }
    return 0.2126f * linear(r) + 0.7152f * linear(g) + 0.0722f * linear(b)
}

/** 实时背景网格边长：与 [TwallpaperRenderer.SIZE] 一致（50×50），覆盖整屏。 */
internal const val BackdropGridSize = 50

/** 页面底色（与 VaporColors.SurfaceOpaque 深色值一致）。 */
private const val AnnotationSurfaceRgb = 0x111111

/** 亮墨（近白 OnSurface #FCFCFC）的相对亮度。 */
private const val AnnotationWhiteLuminance = 0.973f

/** 深墨（#111111）的相对亮度：与页面深色底同色，亮背景上作为「反色墨」。 */
private const val AnnotationDarkLuminance = 0.0056f

/** 注释文字的目标对比度：与思考文字一致，取略高于 WCAG AA 4.5:1 的 6:1。 */
private const val TargetAnnotationContrast = 6.0f

/** 深墨 / 亮墨切换的滞回余量：另一侧必须稳压 15% 才换墨，避免背景临界时反复变色。 */
private const val AnnotationInkSwitchMargin = 1.15f

/** 轮询间隔：渐变流速不高，5Hz 足够「实时」，又不会让页面逐帧重组。 */
private const val AnnotationInkSampleIntervalMs = 200L

/** 深色模式亮背景上改用的近黑墨色（不是纯黑，保留一点深灰质感）。 */
internal val AnnotationDarkInk: Color get() = VaporColors.AnnotationInk

/** 一帧低分辨率背景（0xRRGGBB 像素，行优先，尺寸 [gridSize]×[gridSize]）。 */
class LiveBackdropFrame internal constructor(
    val pixels: IntArray,
    val gridSize: Int,
)

/**
 * 实时背景帧的进程内单一数据源：壁纸层（动态渐变 / 静态壁纸）把当前实际显示的背景低分辨率像素发布到这里，
 * 注释文字的采样器随时读取最新一帧。这里只持有普通引用（原子替换），不写入 Compose 快照状态，
 * 所以逐帧发布不会触发重组；读取方按自己的节奏轮询。
 */
object LiveBackdrop {
    private val latest = AtomicReference<LiveBackdropFrame?>(null)

    /** 发布新一帧背景像素。[pixels] 交给本对象只读持有，发布后调用方不要再改它。 */
    fun publish(pixels: IntArray, gridSize: Int) {
        if (gridSize <= 0 || pixels.size < gridSize * gridSize) return
        latest.set(LiveBackdropFrame(pixels, gridSize))
    }

    /** 主动清空实时背景帧（例如确认页面不再显示壁纸时），下一次读取按「无背景」回到默认墨色。 */
    fun clear() {
        latest.set(null)
    }

    fun peek(): LiveBackdropFrame? = latest.get()
}

/**
 * 注释文字正后方一块区域的背景统计（已把页面底色按 [surfaceAlpha] 叠上去）：
 * - [meanLuminance]：平均相对亮度；
 * - [brightLuminance]：偏亮处（90 百分位），决定亮墨需要多少压暗；
 * - [darkLuminance]：偏暗处（10 百分位），决定深墨需要多少提亮；
 * - [busyness]：细节繁忙度 0..1（相邻格平均亮度差 ×7），决定字缘柔光强度。
 */
@Immutable
data class RegionBackdrop(
    val meanLuminance: Float,
    val brightLuminance: Float,
    val darkLuminance: Float,
    val busyness: Float,
)

/**
 * 从实时背景帧里统计归一化区域 [left]/[top]/[right]/[bottom]（相对根视图 0..1）的背景画像。
 * 区域向外扩 [padCells] 格，避免文字正好压在明暗交界时只采到半格；区域完全移出屏幕时返回 null（保持上一帧墨色）。
 */
internal fun regionBackdrop(
    pixels: IntArray,
    gridSize: Int,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    surfaceAlpha: Float,
    padCells: Int = 1,
): RegionBackdrop? {
    val n = gridSize
    if (n <= 0 || pixels.size < n * n) return null
    if (!(right > left) || !(bottom > top)) return null
    if (right <= 0f || left >= 1f || bottom <= 0f || top >= 1f) return null
    val x0 = (floor(left * n).toInt() - padCells).coerceIn(0, n - 1)
    val x1 = (ceil(right * n).toInt() - 1 + padCells).coerceIn(0, n - 1)
    val y0 = (floor(top * n).toInt() - padCells).coerceIn(0, n - 1)
    val y1 = (ceil(bottom * n).toInt() - 1 + padCells).coerceIn(0, n - 1)
    if (x1 < x0 || y1 < y0) return null

    val w = x1 - x0 + 1
    val h = y1 - y0 + 1
    val count = w * h
    val alpha = surfaceAlpha.coerceIn(0f, 1f)
    val keep = 1f - alpha
    // 页面底色预先乘上自己的不透明度：合成公式 = 壁纸 × (1 - α) + 底色 × α。
    val sr = ((AnnotationSurfaceRgb ushr 16) and 0xFF) / 255f * alpha
    val sg = ((AnnotationSurfaceRgb ushr 8) and 0xFF) / 255f * alpha
    val sb = (AnnotationSurfaceRgb and 0xFF) / 255f * alpha

    val lum = FloatArray(count)
    var sum = 0f
    var i = 0
    for (y in y0..y1) {
        val row = y * n
        for (x in x0..x1) {
            val c = pixels[row + x]
            val r = ((c ushr 16) and 0xFF) / 255f * keep + sr
            val g = ((c ushr 8) and 0xFF) / 255f * keep + sg
            val b = (c and 0xFF) / 255f * keep + sb
            val l = relativeLuminance(r, g, b)
            lum[i++] = l
            sum += l
        }
    }
    val mean = sum / count

    val sorted = lum.copyOf()
    sorted.sort()
    val p10 = sorted[((count - 1) * 0.10f).roundToInt().coerceIn(0, count - 1)]
    val p90 = sorted[((count - 1) * 0.90f).roundToInt().coerceIn(0, count - 1)]

    var diffSum = 0f
    var diffCount = 0
    for (y in 0 until h) {
        val row = y * w
        for (x in 1 until w) {
            diffSum += abs(lum[row + x] - lum[row + x - 1])
            diffCount++
        }
    }
    for (y in 1 until h) {
        val row = y * w
        val prev = row - w
        for (x in 0 until w) {
            diffSum += abs(lum[row + x] - lum[prev + x])
            diffCount++
        }
    }
    val meanDiff = if (diffCount > 0) diffSum / diffCount else 0f
    return RegionBackdrop(
        meanLuminance = mean,
        brightLuminance = p90,
        darkLuminance = p10,
        busyness = (meanDiff * 7f).coerceIn(0f, 1f),
    )
}

/**
 * 注释文字的自适应墨色参数：
 * - [darkInk]：改用近黑墨（背景整体偏亮，白字对比怎么压都不如深字）；
 * - [lift]：亮墨提亮强度 0..1（越亮 / 越花越接近纯白）；
 * - [haloAlpha] / [haloRadiusDp]：字缘暗色柔光；
 * - [plateAlpha]：文字身后压平背景的底板不透明度（亮墨 = 黑底板，深墨 = 白底板）。
 * 深色安静背景下全部为 0，即 [Baseline]：调用点保持原样式。
 */
@Immutable
data class AnnotationInk(
    val darkInk: Boolean = false,
    val lift: Float = 0f,
    val haloAlpha: Float = 0f,
    val haloRadiusDp: Float = 0f,
    val plateAlpha: Float = 0f,
) {
    val adapted: Boolean
        get() = darkInk || lift > 0.001f || haloAlpha > 0.02f || plateAlpha > 0f

    companion object {
        /** 安静深色背景：不改任何样式。 */
        val Baseline = AnnotationInk()
    }
}

/**
 * 由区域背景画像推导注释墨色（纯函数，便于单测）：
 * 1. 亮墨按偏亮处（p90）算最差对比度，深墨按偏暗处（p10）算最差对比度；
 * 2. 谁的最差对比度高用谁，换墨带 [AnnotationInkSwitchMargin] 滞回（[previousDarkInk] 为上一次用墨）；
 * 3. 当前墨色达不到 [TargetAnnotationContrast] 时反推最小底板不透明度（上限：黑底板 0.72 / 白底板 0.6），
 *    细节越花再补字缘柔光并提亮文字 / 加深墨色。
 */
internal fun annotationInkFor(
    sample: RegionBackdrop,
    previousDarkInk: Boolean = false,
): AnnotationInk {
    val bright = sample.brightLuminance.coerceIn(0f, 1f)
    val dark = sample.darkLuminance.coerceIn(0f, 1f)
    val busy = sample.busyness.coerceIn(0f, 1f)

    val lightContrast = (AnnotationWhiteLuminance + 0.05f) / (bright + 0.05f)
    val darkContrast = (dark + 0.05f) / (AnnotationDarkLuminance + 0.05f)
    val useDarkInk = if (previousDarkInk) {
        darkContrast * AnnotationInkSwitchMargin >= lightContrast
    } else {
        darkContrast >= lightContrast * AnnotationInkSwitchMargin
    }

    if (!useDarkInk) {
        // 亮墨：把最亮处的对比度压到目标值所需的黑底板不透明度。
        val targetBg = ((AnnotationWhiteLuminance + 0.05f) / TargetAnnotationContrast - 0.05f).coerceAtLeast(0.004f)
        val lumPlate = if (bright <= targetBg) {
            0f
        } else {
            (1f - (targetBg / bright).pow(1f / 2.2f)).coerceIn(0f, 0.72f)
        }
        val busyPlate = (busy - 0.10f).coerceAtLeast(0f) * 0.32f
        val plateRaw = maxOf(lumPlate, busyPlate)
        val plateAlpha = if (plateRaw < 0.03f) 0f else plateRaw.coerceAtMost(0.72f)
        val brightPressure = (plateAlpha / 0.5f).coerceIn(0f, 1f)
        val busyPressure = ((busy - 0.08f) / 0.45f).coerceIn(0f, 1f)
        val haloAlpha = (busyPressure * 0.82f).coerceIn(0f, 0.82f)
        return AnnotationInk(
            darkInk = false,
            lift = brightPressure,
            haloAlpha = haloAlpha,
            haloRadiusDp = if (haloAlpha > 0f) 2.4f + 2.6f * busyPressure else 0f,
            plateAlpha = plateAlpha,
        )
    }

    // 深墨：把最暗处抬到目标对比度所需的白底板不透明度（在白底方向解 sRGB 合成）。
    val targetBg = (TargetAnnotationContrast * (AnnotationDarkLuminance + 0.05f) - 0.05f).coerceAtLeast(0.05f)
    val lumPlate = if (dark >= targetBg) {
        0f
    } else {
        val d = dark.pow(1f / 2.2f)
        val t = targetBg.pow(1f / 2.2f)
        ((t - d) / (1f - d).coerceAtLeast(0.001f)).coerceIn(0f, 0.6f)
    }
    val busyPlate = (busy - 0.10f).coerceAtLeast(0f) * 0.28f
    val plateRaw = maxOf(lumPlate, busyPlate)
    val plateAlpha = if (plateRaw < 0.03f) 0f else plateRaw.coerceAtMost(0.6f)
    return AnnotationInk(
        darkInk = true,
        lift = (plateAlpha / 0.45f).coerceIn(0f, 1f),
        haloAlpha = 0f,
        haloRadiusDp = 0f,
        plateAlpha = plateAlpha,
    )
}

/** 量化墨色参数：只在跨过一档时更新状态，避免背景微动导致文字逐帧闪动与频繁重组。 */
internal fun AnnotationInk.quantized(): AnnotationInk {
    fun step(value: Float, size: Float): Float = (value / size).roundToInt() * size
    val qLift = step(lift.coerceIn(0f, 1f), 0.08f).coerceIn(0f, 1f)
    val qHalo = step(haloAlpha.coerceIn(0f, 0.82f), 0.08f).coerceIn(0f, 0.82f)
    val qPlate = step(plateAlpha.coerceIn(0f, 0.72f), 0.05f).coerceIn(0f, 0.72f)
    return AnnotationInk(
        darkInk = darkInk,
        lift = qLift,
        haloAlpha = qHalo,
        haloRadiusDp = if (qHalo <= 0f) 0f else step(haloRadiusDp.coerceIn(0f, 5f), 0.5f).coerceIn(0f, 5f),
        plateAlpha = qPlate,
    )
}

/** 把（可能是调整后的）墨色解析成实际用色。[muted] = 次要注释（结果摘要 / 耗时 / 非运行中的工具标题）。 */
internal fun AnnotationInk.tint(base: Color, baseAlpha: Float = 1f, muted: Boolean = false): Color {
    val b = baseAlpha.coerceIn(0f, 1f)
    if (darkInk) {
        // 亮背景改深墨：弱化注释保留更浅一档的层次。
        val alpha = if (muted) 0.74f else (b + 0.04f).coerceIn(0.74f, 0.97f)
        return AnnotationDarkInk.copy(alpha = alpha)
    }
    if (!adapted) return base.copy(alpha = b)
    val lift01 = lift.coerceIn(0f, 1f)
    val boost = maxOf(lift01, haloAlpha.coerceIn(0f, 1f) * 0.35f)
    return if (muted) {
        // 弱化注释原本是灰色，亮 / 花背景上先糊；提回近白主墨色并提高不透明度。
        VaporColors.OnSurface.copy(alpha = (0.78f + 0.18f * boost).coerceIn(0f, 0.96f))
    } else {
        base.copy(alpha = (b + (1f - b) * boost).coerceIn(0f, 1f))
    }
}

/** 文字身后底板颜色：亮墨配黑底板，深墨配白底板。只在阶段正文块（StageNoteBlock）里绘制。 */
internal fun AnnotationInk.plateColor(): Color =
    if (darkInk) {
        Color.White.copy(alpha = plateAlpha.coerceIn(0f, 0.6f))
    } else {
        Color.Black.copy(alpha = plateAlpha.coerceIn(0f, 0.72f))
    }

/** 把墨色柔光参数转成 TextStyle 可用的 Shadow；不需要柔光时返回 null。 */
@Composable
internal fun rememberAnnotationHalo(ink: AnnotationInk, density: Density): Shadow? =
    remember(ink.haloAlpha, ink.haloRadiusDp, density) {
        if (ink.haloAlpha <= 0.02f || ink.haloRadiusDp <= 0f) {
            null
        } else {
            Shadow(
                color = Color.Black.copy(alpha = ink.haloAlpha),
                offset = Offset.Zero,
                blurRadius = with(density) { ink.haloRadiusDp.dp.toPx() },
            )
        }
    }

/** 一块注释文字的实时墨色状态：调用点通过 [Modifier.annotationInkRegion] 上报自己的位置，这里轮询实时背景推导墨色。 */
@Stable
internal class AnnotationInkState {
    var ink: AnnotationInk by mutableStateOf(AnnotationInk.Baseline)
        internal set

    /** 文字块在根视图坐标系里的位置（px），由布局回调写入，采样协程读取。 */
    internal var boundsPx: Rect? = null
}

/** 标记一块注释文字的位置：布局确定 / 滚动 / 翻页后都会回调，供 [rememberAnnotationInkState] 实时采样正后方背景。 */
internal fun Modifier.annotationInkRegion(state: AnnotationInkState): Modifier =
    onGloballyPositioned { coordinates ->
        if (coordinates.isAttached) state.boundsPx = coordinates.boundsInRoot()
    }

/** 用当前实时背景帧刷新一次墨色（未到阈值时保持原状态，不触发重组）。 */
private fun AnnotationInkState.refresh(hostView: View) {
    val bounds = boundsPx
    val frame = LiveBackdrop.peek()
    val surface = VaporColors.Surface
    val hostWidth = hostView.width
    val hostHeight = hostView.height
    if (VaporColors.isLight || frame == null || surface.alpha >= 0.999f ||
        hostWidth <= 0 || hostHeight <= 0 || bounds == null || bounds.isEmpty
    ) {
        // 浅色主题 / 无壁纸 / 页面底色不透明 / 还没拿到位置：保持默认墨色。
        if (ink != AnnotationInk.Baseline) ink = AnnotationInk.Baseline
        return
    }
    val sample = regionBackdrop(
        pixels = frame.pixels,
        gridSize = frame.gridSize,
        left = bounds.left / hostWidth,
        top = bounds.top / hostHeight,
        right = bounds.right / hostWidth,
        bottom = bounds.bottom / hostHeight,
        surfaceAlpha = surface.alpha,
    ) ?: return
    val next = annotationInkFor(sample, previousDarkInk = ink.darkInk).quantized()
    if (next != ink) ink = next
}

/**
 * 给一块注释文字接入实时可读性适配：返回的状态对象同时用作 [annotationInkRegion] 的位置标记与 [ink] 读取。
 * 在组合期间以 [AnnotationInkSampleIntervalMs] 轮询 [LiveBackdrop] 的最新帧，与滚动位置无关地跟随背景变色。
 */
@Composable
internal fun rememberAnnotationInkState(): AnnotationInkState {
    val state = remember { AnnotationInkState() }
    val hostView = LocalView.current
    LaunchedEffect(state, hostView) {
        while (isActive) {
            state.refresh(hostView)
            delay(AnnotationInkSampleIntervalMs)
        }
    }
    return state
}

/**
 * 把静态壁纸位图采样成 [BackdropGridSize]×[BackdropGridSize] 的背景帧（供 [LiveBackdrop.publish] 发布）：
 * 只取 WallpaperImage 实际露出的区域——ContentScale.Crop 居中裁切后再放大 1.06 倍的中心部分。
 * 位图可能很大，只做 2500 次 getPixel，调用方放到 IO 线程执行。
 */
internal fun sampleWallpaperBackdrop(bitmap: Bitmap, aspect: Float, gridSize: Int = BackdropGridSize): IntArray? {
    val iw = bitmap.width
    val ih = bitmap.height
    if (iw <= 0 || ih <= 0 || gridSize <= 0) return null
    val rootAspect = aspect.takeIf { it.isFinite() && it > 0f } ?: (iw.toFloat() / ih)
    val imageAspect = iw.toFloat() / ih
    val zoom = 1.06f
    val visibleWFrac: Float
    val visibleHFrac: Float
    if (imageAspect > rootAspect) {
        visibleHFrac = 1f / zoom
        visibleWFrac = (rootAspect / imageAspect) / zoom
    } else {
        visibleWFrac = 1f / zoom
        visibleHFrac = (imageAspect / rootAspect) / zoom
    }
    val out = IntArray(gridSize * gridSize)
    for (gy in 0 until gridSize) {
        val ny = (gy + 0.5f) / gridSize - 0.5f
        val sy = (ih * 0.5f + ny * visibleHFrac * ih).toInt().coerceIn(0, ih - 1)
        for (gx in 0 until gridSize) {
            val nx = (gx + 0.5f) / gridSize - 0.5f
            val sx = (iw * 0.5f + nx * visibleWFrac * iw).toInt().coerceIn(0, iw - 1)
            out[gy * gridSize + gx] = bitmap.getPixel(sx, sy)
        }
    }
    return out
}