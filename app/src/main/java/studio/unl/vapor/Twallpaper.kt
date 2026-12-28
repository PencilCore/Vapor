// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 自定义配色的 gradientWallpaper 取值：配色本身存在 AppearanceSettings.gradientColors。 */
const val CUSTOM_GRADIENT_ID = "custom"

/**
 * 动态渐变壁纸预设：配色取自 twallpaper 演示与 Telegram 风格的流动渐变。
 * 持久化的是 [id]，枚举改名时只改 label 不会让旧存档失效。
 */
enum class GradientWallpaper(
    val id: String,
    val label: String,
    private val hexColors: List<String>,
) {
    AURORA("aurora", "极光", listOf("#2DE2E6", "#4A7DFF", "#8B5CF6", "#B8F2E6")),
    DUSK("dusk", "暮霞", listOf("#FF9A8B", "#FFB88C", "#D88CFF", "#8E7BFF")),
    SAKURA("sakura", "樱雾", listOf("#FFD1E3", "#FF9EC4", "#C9A7FF", "#FFE9C9")),
    BREEZE("breeze", "青岚", listOf("#DBDDBB", "#6BA587", "#D5D88D", "#88B884")),
    EMBER("ember", "曜橙", listOf("#FF7E5F", "#FEB47B", "#FFD166", "#FF5E9A")),
    ABYSS("abyss", "深海", listOf("#0F2027", "#203A43", "#2C5364", "#3A7D8C")),
    CANDY("candy", "糖果", listOf("#FF9A9E", "#FAD0C4", "#A1C4FD", "#C2E9FB")),
    LEMON("lemon", "柠夏", listOf("#F6D365", "#FDA085", "#FFE29F", "#A1FFCE")),
    FOREST("forest", "森屿", listOf("#134E5E", "#71B280", "#A8E063", "#56AB2F")),
    VIOLET("violet", "紫霞", listOf("#7F00FF", "#E100FF", "#B06AB3", "#4568DC")),
    OCEAN("ocean", "碧海", listOf("#2E3192", "#1BFFFF", "#00C6FF", "#0072FF")),
    SUNSET("sunset", "落日", listOf("#FF512F", "#DD2476", "#FF8C42", "#FFD26F")),
    MINT("mint", "薄荷", listOf("#43E97B", "#38F9D7", "#A8FF78", "#78FFD6")),
    ROSE("rose", "玫瑰", listOf("#F857A6", "#FF5858", "#FFC3A0", "#FFAFBD")),
    PEACH("peach", "蜜桃", listOf("#FFECD2", "#FCB69F", "#FF8C94", "#FFAAA5")),
    INDIGO("indigo", "靛夜", listOf("#1A1446", "#3B2F7A", "#5B4BC4", "#8A6CFF")),
    NEON("neon", "霓虹", listOf("#00F5A0", "#00D9F5", "#7B2FF7", "#F107A3")),
    DAWN("dawn", "晨雾", listOf("#89F7FE", "#66A6FF", "#A18CD1", "#FBC2EB"));

    /** 0xRRGGBB 列表，供 [TwallpaperRenderer] 直接使用（最多 4 个）。 */
    val rgbColors: List<Int> = hexColors.map(::parseHexRgb)

    companion object {
        val DEFAULT: GradientWallpaper = AURORA

        fun fromId(value: String?): GradientWallpaper? {
            val key = value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.id == key }
        }

        /** 接受预设 id（aurora）或中文名（极光），供模型工具调用。 */
        fun fromInput(value: String?): GradientWallpaper? {
            val key = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.id.equals(key, ignoreCase = true) || it.label == key }
        }
    }
}

/** 校验并规范化十六进制颜色为 "#RRGGBB"（接受 #RGB / RRGGBB / 带空格写法）；非法输入返回 null。 */
fun normalizeGradientHex(raw: String): String? {
    var body = raw.trim().trimStart('#').trim()
    if (body.length == 3 && body.all(::isHexDigit)) {
        body = body.map { "$it$it" }.joinToString("")
    }
    if (body.length != 6 || !body.all(::isHexDigit)) return null
    return "#" + body.uppercase()
}

private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

/** 解析 "#RRGGBB" / "#RGB" 为 0xRRGGBB；非法输入回落到中灰，保证渲染不崩。 */
internal fun parseHexRgb(hex: String): Int = parseGradientHexOrNull(hex) ?: 0x808080

/** 解析十六进制颜色为 0xRRGGBB；非法输入返回 null。 */
fun parseGradientHexOrNull(raw: String): Int? = normalizeGradientHex(raw)?.substring(1)?.toInt(16)

/** 0xRRGGBB → "#RRGGBB"。 */
fun formatGradientHex(rgb: Int): String = String.format(java.util.Locale.US, "#%06X", rgb and 0xFFFFFF)

/**
 * crashmax-dev/twallpaper（MIT, Copyright (c) 2022 Vitalij Ryndin）渲染核心的 Kotlin 移植。
 * 原版在 50×50 的低分辨率 canvas 上逐像素求解「四色锚点 + 旋涡扭曲」的加权渐变，
 * 再交给 CSS 拉伸铺满屏幕；这里保持完全一致的 50×50 网格、锚点轨迹与逐帧步进。
 */
internal object TwallpaperRenderer {
    const val SIZE = 50
    const val PHASES = 8
    const val DEFAULT_TAILS = 90
    const val DEFAULT_FPS = 30

    /** 八个锚点（x, y），取自 twallpaper constants.ts 的 positions。 */
    private val BASE_POSITIONS = floatArrayOf(
        0.8f, 0.1f,
        0.6f, 0.2f,
        0.35f, 0.25f,
        0.25f, 0.6f,
        0.2f, 0.9f,
        0.4f, 0.8f,
        0.65f, 0.75f,
        0.75f, 0.4f,
    )

    /**
     * 取当前相位对应的 4 个锚点：把 8 个点按 shift 轮转后隔一个取一个，
     * 等价于原版 getPositions() 平移后取 positions[i]（i 为偶数）。
     */
    fun anchors(phase: Int): FloatArray {
        val shift = ((phase % PHASES) + PHASES) % PHASES
        val out = FloatArray(8)
        for (i in 0 until 4) {
            val src = (shift + i * 2) % PHASES
            out[i * 2] = BASE_POSITIONS[src * 2]
            out[i * 2 + 1] = BASE_POSITIONS[src * 2 + 1]
        }
        return out
    }

    /**
     * 当前相位与下一相位之间按 tail/tails 做线性插值：tail=0 即当前锚点，
     * 走满 tails 步正好抵达下一相位（对应原版 curPosition() 的 tail 补间）。
     */
    fun anchorsAt(phase: Int, tail: Int, tails: Int): FloatArray {
        val steps = tails.coerceAtLeast(1)
        val progress = ((tail % steps) + steps) % steps
        val current = anchors(phase)
        if (progress == 0) return current
        val next = anchors(phase + 1)
        val t = progress.toFloat() / steps
        for (i in current.indices) {
            current[i] += (next[i] - current[i]) * t
        }
        return current
    }

    /**
     * 渲染一帧到 [out]（长度 SIZE*SIZE 的 ARGB 像素）。
     * @param rgb 1–4 个 0xRRGGBB 颜色
     * @param anchors 长度 8 的锚点坐标（4 组 x, y）
     */
    fun render(rgb: IntArray, anchors: FloatArray, out: IntArray) {
        val colorCount = minOf(rgb.size, 4, anchors.size / 2).coerceAtLeast(1)
        var offset = 0
        for (y in 0 until SIZE) {
            val directPixelY = y.toFloat() / SIZE
            val centerDistanceY = directPixelY - 0.5f
            val centerDistanceY2 = centerDistanceY * centerDistanceY
            for (x in 0 until SIZE) {
                val directPixelX = x.toFloat() / SIZE
                val centerDistanceX = directPixelX - 0.5f
                val centerDistance = sqrt(centerDistanceX * centerDistanceX + centerDistanceY2)
                // 离中心越远旋转越强，形成原版标志性的旋涡状色带。
                val swirlFactor = 0.35f * centerDistance
                val theta = swirlFactor * swirlFactor * 0.8f * 8f
                val sinTheta = sin(theta)
                val cosTheta = cos(theta)
                val pixelX = (0.5f + centerDistanceX * cosTheta - centerDistanceY * sinTheta).coerceIn(0f, 1f)
                val pixelY = (0.5f + centerDistanceX * sinTheta + centerDistanceY * cosTheta).coerceIn(0f, 1f)

                var distanceSum = 0f
                var r = 0f
                var g = 0f
                var b = 0f
                for (i in 0 until colorCount) {
                    val colorX = anchors[i * 2]
                    val colorY = anchors[i * 2 + 1]
                    val distanceX = pixelX - colorX
                    val distanceY = pixelY - colorY
                    val distance = (0.9f - sqrt(distanceX * distanceX + distanceY * distanceY)).coerceAtLeast(0f)
                    val distance2 = distance * distance
                    val weight = distance2 * distance2
                    distanceSum += weight
                    val c = rgb[i]
                    r += weight * ((c ushr 16) and 0xFF) / 255f
                    g += weight * ((c ushr 8) and 0xFF) / 255f
                    b += weight * (c and 0xFF) / 255f
                }
                val pixel = if (distanceSum > 0f) {
                    // JS 的 Uint8ClampedArray 写入时四舍五入，这里保持一致，避免浮点截断偏暗 1。
                    val rr = ((r / distanceSum) * 255f).roundToInt().coerceIn(0, 255)
                    val gg = ((g / distanceSum) * 255f).roundToInt().coerceIn(0, 255)
                    val bb = ((b / distanceSum) * 255f).roundToInt().coerceIn(0, 255)
                    (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                } else {
                    // 原版此处得到 NaN，写入 Uint8ClampedArray 后为全黑不透明。
                    0xFF000000.toInt()
                }
                out[offset++] = pixel
            }
        }
    }

    /**
     * 逐帧步进：每帧 tail +1，走满 tails 步后相位 +1（对应原版 changeTail(1)）。
     * @return Pair(新相位, 新尾步)
     */
    fun advance(phase: Int, tail: Int, tails: Int): Pair<Int, Int> {
        val steps = tails.coerceAtLeast(1)
        var nextTail = tail + 1
        var nextPhase = phase
        if (nextTail >= steps) {
            nextTail = 0
            nextPhase = (nextPhase + 1) % PHASES
        }
        return nextPhase to nextTail
    }
}

private fun renderTwallpaperBitmap(rgb: IntArray, phase: Int, tail: Int, tails: Int): ImageBitmap {
    val pixels = IntArray(TwallpaperRenderer.SIZE * TwallpaperRenderer.SIZE)
    TwallpaperRenderer.render(rgb, TwallpaperRenderer.anchorsAt(phase, tail, tails), pixels)
    val bitmap = Bitmap.createBitmap(pixels, TwallpaperRenderer.SIZE, TwallpaperRenderer.SIZE, Bitmap.Config.ARGB_8888)
    return bitmap.asImageBitmap()
}

/**
 * 根壁纸专用的帧渲染：同一份像素数组除了建位图，还发布到 [LiveBackdrop] 供注释文字实时采样背景。
 * 只在 [TwallpaperBackground]（全应用唯一的壁纸层）里用；设置页预览 / 流光板不发布，避免旧画面顶掉实时帧。
 */
private fun renderBackdropFrame(rgb: IntArray, phase: Int, tail: Int, tails: Int): ImageBitmap {
    val size = TwallpaperRenderer.SIZE
    val pixels = IntArray(size * size)
    TwallpaperRenderer.render(rgb, TwallpaperRenderer.anchorsAt(phase, tail, tails), pixels)
    // createBitmap 会把像素拷进位图，不会改动这个数组；发布后由 LiveBackdrop 只读持有。
    val bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    LiveBackdrop.publish(pixels, size)
    return bitmap.asImageBitmap()
}

/** 动态渐变壁纸：铺满容器并持续流动；无人可见时 Compose 帧时钟停摆，协程自然挂起不耗电。 */
@Composable
fun TwallpaperBackground(
    colors: List<Int>,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    fps: Int = TwallpaperRenderer.DEFAULT_FPS,
    tails: Int = TwallpaperRenderer.DEFAULT_TAILS,
    /** 是否把当前帧发布给 [LiveWallpaperFrame] 供浮层复用；根壁纸层为 true，独立窗口本地兜底绘制传 false。 */
    publishFrame: Boolean = true,
) {
    val rgb = remember(colors) { colors.toIntArray() }
    val steps = tails.coerceAtLeast(1)
    var frame by remember(rgb) { mutableStateOf(renderBackdropFrame(rgb, 0, 0, steps)) }
    // 把当前帧同步给 LiveWallpaperFrame：独立浮层（系统小帮手等）直接复用这一帧做背景，不再另起动画。
    if (publishFrame) SideEffect { LiveWallpaperFrame.publish(frame) }
    LaunchedEffect(rgb, animate, fps, steps) {
        if (!animate) {
            frame = renderBackdropFrame(rgb, 0, 0, steps)
            return@LaunchedEffect
        }
        val frameNanos = 1_000_000_000L / fps.coerceAtLeast(1)
        var last = 0L
        var phase = 0
        var tail = 0
        while (true) {
            withFrameNanos { now ->
                // 与 twallpaper 一致：按 fps 节流，而不是跟着屏幕刷新率跑满。
                if (last == 0L || now - last >= frameNanos) {
                    last = now
                    val (nextPhase, nextTail) = TwallpaperRenderer.advance(phase, tail, steps)
                    phase = nextPhase
                    tail = nextTail
                    frame = renderBackdropFrame(rgb, phase, tail, steps)
                }
            }
        }
    }
    Image(
        bitmap = frame,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        filterQuality = FilterQuality.Low,
        modifier = modifier,
    )
}

/**
 * 流光板：可交互的实时动态渐变画布，与真实壁纸同源（同一套 [TwallpaperRenderer] 渲染与流速）。
 *
 * - 自动按 [fps] 流动；[playing] 为 false 时冻结当前帧；
 * - 按住左右拖动可亲手「拨动」流光：按拖动距离在当前相位 / 尾步上前进或回退，松手后从当前位置继续流动；
 * - 颜色或流速变化时立即以新的配色 / 步数重绘，方便边调边看。
 */
@Composable
fun TwallpaperFlowBoard(
    colors: List<Int>,
    tails: Int,
    modifier: Modifier = Modifier,
    fps: Int = TwallpaperRenderer.DEFAULT_FPS,
    playing: Boolean = true,
) {
    val rgb = remember(colors) {
        colors.take(MAX_GRADIENT_COLORS).toIntArray().takeIf { it.isNotEmpty() } ?: intArrayOf(0x808080)
    }
    val steps = tails.coerceAtLeast(1)
    // 相位 / 尾步跨配色变化保留：实时调色（颜色每帧都在变）时流光不会被打回起点重播。
    var phase by remember { mutableIntStateOf(0) }
    var tail by remember { mutableIntStateOf(0) }
    var frame by remember { mutableStateOf(renderTwallpaperBitmap(rgb, 0, 0, steps)) }
    var scrubbing by remember { mutableStateOf(false) }
    val latestScrubbing by rememberUpdatedState(scrubbing)
    val latestPlaying by rememberUpdatedState(playing)
    val latestRgb by rememberUpdatedState(rgb)

    LaunchedEffect(rgb, fps, steps) {
        // 步数变少（调快流速）时把尾步收回合法范围，避免跳相位。
        if (tail >= steps) tail = 0
        // 配色 / 流速变化：立刻按当前相位和尾步重绘一帧，不等下一次推进。
        frame = renderTwallpaperBitmap(rgb, phase, tail, steps)
        val frameNanos = 1_000_000_000L / fps.coerceAtLeast(1)
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (latestScrubbing || !latestPlaying) {
                    last = 0L
                } else if (last == 0L || now - last >= frameNanos) {
                    last = now
                    val (nextPhase, nextTail) = TwallpaperRenderer.advance(phase, tail, steps)
                    phase = nextPhase
                    tail = nextTail
                    frame = renderTwallpaperBitmap(rgb, nextPhase, nextTail, steps)
                }
            }
        }
    }

    Box(
        modifier = modifier.pointerInput(steps) {
            val widthPx = size.width.coerceAtLeast(1).toFloat()
            var carry = 0f
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true)
                scrubbing = true
                carry = 0f
                try {
                    drag(down.id) { change ->
                        val dx = change.position.x - change.previousPosition.x
                        // 横向划过整个板宽 ≈ 前进一个相位的 90%，手感跟手且不会太灵敏。
                        carry += dx * (steps * 0.9f) / widthPx
                        val moved = carry.toInt()
                        if (moved != 0) {
                            carry -= moved
                            val cycle = steps * TwallpaperRenderer.PHASES
                            var total = phase * steps + tail + moved
                            total = ((total % cycle) + cycle) % cycle
                            val nextPhase = total / steps
                            val nextTail = total % steps
                            phase = nextPhase
                            tail = nextTail
                            frame = renderTwallpaperBitmap(latestRgb, nextPhase, nextTail, steps)
                        }
                        change.consume()
                    }
                } finally {
                    scrubbing = false
                }
            }
        },
    ) {
        Image(
            bitmap = frame,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            filterQuality = FilterQuality.Low,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** 设置页色板用的静态单帧预览：只渲染一次，不启动动画。 */
@Composable
fun TwallpaperSwatch(
    colors: List<Int>,
    modifier: Modifier = Modifier,
    phase: Int = 0,
) {
    val rgb = remember(colors) { colors.toIntArray() }
    val frame = remember(rgb, phase) { renderTwallpaperBitmap(rgb, phase, 0, TwallpaperRenderer.DEFAULT_TAILS) }
    Image(
        bitmap = frame,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        filterQuality = FilterQuality.Low,
        modifier = modifier,
    )
}