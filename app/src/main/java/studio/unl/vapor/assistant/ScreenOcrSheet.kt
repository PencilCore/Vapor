// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.privacy.OcrLine
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType
import kotlin.math.min
import kotlin.math.roundToInt

/** 右上角「识屏」入口：图标 +「识屏」文字，样式与闪记按钮一致。 */
@Composable
fun HelperOcrButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    Row(
        modifier = modifier
            .height(32.dp)
            .clip(shape)
            .background(VaporColors.SurfaceContainerHighest.copy(alpha = 0.72f))
            .border(1.dp, VaporColors.ComposerBorder, shape)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        VaporIcon(
            imageVector = VaporGhostIcons.Screen,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = VaporColors.Primary,
        )
        VaporText(
            text = VaporI18n.localize("识屏"),
            style = VaporType.Chip.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

/**
 * 识屏识别中的等待提示：小帮手 Logo 右侧的「正在识屏」+ 三个依次跳动的圆点。
 * Home 面板放在 Logo 右侧（聆听状态文案同位置），对话面板放在标题下方的副标题位置。
 */
@Composable
fun HelperOcrBusyStatus(
    modifier: Modifier = Modifier,
    style: TextStyle = VaporType.Caption.copy(
        fontSize = 13.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    textColor: Color = VaporColors.OnSurface,
    dotColor: Color = VaporColors.Primary,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaporText(
            text = "正在识屏",
            style = style,
            color = textColor,
            maxLines = 1,
        )
        OcrBouncingDots(color = dotColor)
    }
}

/** 三个圆点依次向上弹起再落下（相位错开），作为「正在识屏」的等待动画。 */
@Composable
private fun OcrBouncingDots(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "ocrDots")
    Row(
        modifier = modifier.height(16.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        repeat(3) { index ->
            val bounce by transition.animateFloat(
                initialValue = 0f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    animation = keyframes {
                        durationMillis = 900
                        0f at 0
                        1f at 180 using LinearEasing
                        0f at 360 using LinearEasing
                        0f at 900
                    },
                    repeatMode = RepeatMode.Restart,
                    initialStartOffset = StartOffset(index * 130),
                ),
                label = "ocrDot$index",
            )
            Box(
                modifier = Modifier
                    .offset { IntOffset(0, -(bounce * 5.dp.roundToPx()).roundToInt()) }
                    .size(5.dp)
                    .background(color.copy(alpha = 0.35f + 0.65f * bounce), CircleShape),
            )
        }
    }
}

/**
 * 识屏结果浮层：整屏截图原样呈现，不再在截图上叠一层识别文字。
 * 直接在画面上按住拖动选中文字（按字粒度，可跨行；松手后拖两端手柄微调），轻点某一行选中整行；
 * 选中的字用半透明高亮标出，底部给出所选文字预览与「复制全部 / 复制选中 / 关闭」。
 * 坐标按截图源像素换算到显示画面。
 */
@Composable
fun ScreenOcrSheet(result: ScreenOcrRecognizer.Result, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    // 选中的首尾字符在 [glyphs] 里的下标（含两端）；-1 表示没有选区。
    var selStart by remember(result) { mutableStateOf(-1) }
    var selEnd by remember(result) { mutableStateOf(-1) }

    // 识屏结果页整块纯黑底：截图浮在黑底上，四周留白与底部操作栏都是黑色。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            val bw = result.bitmap.width.coerceAtLeast(1)
            val bh = result.bitmap.height.coerceAtLeast(1)
            val maxW = constraints.maxWidth.toFloat()
            val maxH = constraints.maxHeight.toFloat()
            // 底部留给所选文字预览 + 操作按钮，截图只在上方可用区域里居中缩放。
            val barReservePx = with(density) { 96.dp.toPx() }
            val availH = (maxH - barReservePx).coerceAtLeast(1f)
            // constraints 与 offset 都是像素；size(...) 吃的是 dp，必须用当前 density 把 px 换算成 dp，
            // 否则整屏截图会按「px 数当成 dp」放大数倍，只露出左上角一块，看不到整屏。
            val scale = min(maxW / bw, availH / bh)
            val imgW = bw * scale
            val imgH = bh * scale
            val dX = (maxW - imgW) / 2f
            val dY = (availH - imgH) / 2f

            // 每个字符格在显示坐标里的位置：OCR 只给了整行框，按字宽权重把行框切给每个字符（中文 1、西文约 0.5）。
            val glyphs = remember(result, maxW, maxH) {
                buildOcrGlyphs(result.lines, scale, dX, dY)
            }
            val hasSelection = selStart in glyphs.indices && selEnd in glyphs.indices && selEnd >= selStart
            val picked = if (hasSelection) selectedOcrText(glyphs, selStart, selEnd) else ""
            val handleRadiusPx = with(density) { OcrHandleRadius.toPx() }
            val handleStemPx = with(density) { OcrHandleStem.toPx() }

            Image(
                bitmap = result.bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .offset { IntOffset(dX.roundToInt(), dY.roundToInt()) }
                    .size(with(density) { imgW.toDp() }, with(density) { imgH.toDp() }),
                contentScale = ContentScale.Fit,
            )

            // 选区高亮 + 两端拖动手柄：只画半透明色块，不在截图上叠任何文字。
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (hasSelection) {
                    val highlight = VaporColors.Primary.copy(alpha = 0.34f)
                    val corner = CornerRadius(3.dp.toPx())
                    var i = selStart
                    while (i <= selEnd && i < glyphs.size) {
                        val line = glyphs[i].lineIndex
                        var j = i
                        while (j + 1 <= selEnd && j + 1 < glyphs.size && glyphs[j + 1].lineIndex == line) j++
                        val left = glyphs[i].left
                        val top = glyphs[i].top
                        val right = glyphs[j].right
                        val bottom = glyphs[j].bottom
                        drawRoundRect(
                            color = highlight,
                            topLeft = Offset(left, top),
                            size = Size(right - left, bottom - top),
                            cornerRadius = corner,
                        )
                        i = j + 1
                    }
                    drawOcrHandle(glyphs[selStart], atLeft = true, stemPx = handleStemPx, radiusPx = handleRadiusPx)
                    drawOcrHandle(glyphs[selEnd], atLeft = false, stemPx = handleStemPx, radiusPx = handleRadiusPx)
                }
            }

            // 手势层：只覆盖截图可用区域（不盖底部操作栏）。
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .height(with(density) { availH.toDp() })
                    .pointerInput(glyphs) {
                        if (glyphs.isEmpty()) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val hitRadius = OcrHandleHitRadius.toPx()
                            val radiusPx = OcrHandleRadius.toPx()
                            val stemPx = OcrHandleStem.toPx()
                            val slop = viewConfiguration.touchSlop
                            val curStart = selStart
                            val curEnd = selEnd
                            val hasSelNow = curStart in glyphs.indices && curEnd in glyphs.indices && curEnd >= curStart
                            // 先看是不是按在选区两端的拖动手柄上：是则只移动对应的那一端。
                            val startKnob = if (hasSelNow) {
                                ocrHandleKnob(glyphs[curStart], atLeft = true, stemPx = stemPx, radiusPx = radiusPx)
                            } else {
                                null
                            }
                            val endKnob = if (hasSelNow) {
                                ocrHandleKnob(glyphs[curEnd], atLeft = false, stemPx = stemPx, radiusPx = radiusPx)
                            } else {
                                null
                            }
                            val startDist = startKnob?.let { (down.position - it).getDistance() } ?: Float.MAX_VALUE
                            val endDist = endKnob?.let { (down.position - it).getDistance() } ?: Float.MAX_VALUE
                            val grabStart = hasSelNow && startDist <= hitRadius && startDist <= endDist
                            val grabEnd = hasSelNow && endDist <= hitRadius && !grabStart
                            if (grabStart || grabEnd) {
                                drag(down.id) { change ->
                                    val idx = ocrGlyphAt(glyphs, change.position) ?: return@drag
                                    if (grabStart) {
                                        selStart = idx.coerceAtMost(selEnd)
                                    } else {
                                        selEnd = idx.coerceAtLeast(selStart)
                                    }
                                    change.consume()
                                }
                            } else {
                                val anchor = ocrGlyphAt(glyphs, down.position)
                                if (anchor == null) {
                                    // 点在文字之外：清空选区。
                                    selStart = -1
                                    selEnd = -1
                                } else {
                                    selStart = anchor
                                    selEnd = anchor
                                    var dragged = false
                                    drag(down.id) { change ->
                                        if (!dragged && (change.position - down.position).getDistance() > slop) {
                                            dragged = true
                                        }
                                        if (dragged) {
                                            val idx = ocrGlyphAt(glyphs, change.position) ?: return@drag
                                            selStart = minOf(anchor, idx)
                                            selEnd = maxOf(anchor, idx)
                                        }
                                        change.consume()
                                    }
                                    if (!dragged) {
                                        // 轻点某个字：选中它所在的整行（一行一选，点一下即可复制）。
                                        val line = glyphs[anchor].lineIndex
                                        var s = anchor
                                        while (s > 0 && glyphs[s - 1].lineIndex == line) s--
                                        var e = anchor
                                        while (e < glyphs.lastIndex && glyphs[e + 1].lineIndex == line) e++
                                        selStart = s
                                        selEnd = e
                                    }
                                }
                            }
                        }
                    },
            )

            AnimatedVisibility(
                visible = result.lines.isEmpty(),
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(120)),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .height(with(density) { availH.toDp() }),
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    VaporText(
                        text = "未识别到屏幕文字",
                        style = VaporType.Caption,
                        color = VaporColors.OnMediaMuted,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (picked.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(VaporCorners.Soft)
                            .background(VaporColors.SurfaceContainerHighest.copy(alpha = 0.92f))
                            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        VaporText(
                            text = picked,
                            localize = false,
                            style = VaporType.Caption,
                            color = VaporColors.OnSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (result.lines.isNotEmpty() && picked.isEmpty()) {
                        VaporText(
                            text = "拖动选择文字",
                            modifier = Modifier.weight(1f),
                            style = VaporType.Caption,
                            color = VaporColors.OnMediaMuted,
                            maxLines = 1,
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    VaporTextButton(
                        text = "复制全部",
                        contentColor = VaporColors.OnMedia,
                        onClick = {
                            context.copyToClipboard(result.lines.joinToString("\n") { it.text })
                        },
                    )
                    VaporTextButton(
                        text = "复制选中",
                        enabled = picked.isNotEmpty(),
                        contentColor = VaporColors.OnMedia,
                        onClick = { context.copyToClipboard(picked) },
                    )
                    VaporTextButton(
                        text = "关闭",
                        contentColor = VaporColors.OnMedia,
                        onClick = onDismiss,
                    )
                }
            }
        }
    }
}

// ── 识屏选区：字符格 / 命中 / 取文本 ─────────────────────────────────────────

private val OcrHandleRadius = 9.dp
private val OcrHandleStem = 13.dp
private val OcrHandleHitRadius = 26.dp

/** 识别文字里的一个字符格（显示坐标，单位 px）：[lineIndex] 是它所属的 OCR 行，跨行选区取文本时据此补换行。 */
private data class OcrGlyph(
    val ch: Char,
    val lineIndex: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/** 按字宽权重把 OCR 行框切成逐字字符格；行与行之间不插字符，换行由 [selectedOcrText] 按 [OcrGlyph.lineIndex] 补。 */
private fun buildOcrGlyphs(lines: List<OcrLine>, scale: Float, dX: Float, dY: Float): List<OcrGlyph> {
    val glyphs = ArrayList<OcrGlyph>()
    lines.forEachIndexed { lineIndex, line ->
        val text = line.text
        if (text.isEmpty()) return@forEachIndexed
        val box = line.box
        val left = dX + box.left * scale
        val top = dY + box.top * scale
        val width = box.width() * scale
        val height = box.height() * scale
        if (width <= 0f || height <= 0f) return@forEachIndexed
        val weights = FloatArray(text.length) { ocrCharWeight(text[it]) }
        var total = 0f
        for (w in weights) total += w
        if (total <= 0f) total = 1f
        var acc = 0f
        for (i in text.indices) {
            val gl = left + width * acc / total
            acc += weights[i]
            val gr = left + width * acc / total
            glyphs.add(OcrGlyph(text[i], lineIndex, gl, top, gr, top + height))
        }
    }
    return glyphs
}

/** 估算字符相对宽度：全角（中文 / 假名 / 韩文等）记 1，西文字母数字约 0.58，标点与空格更窄。 */
private fun ocrCharWeight(ch: Char): Float = when {
    ch == ' ' || ch == '\t' || ch == '\u3000' -> 0.40f
    ch.code < 0x80 -> if (ch.isLetterOrDigit()) 0.58f else 0.42f
    else -> 1f
}

/** 点 (pos) 命中的字符：取与触点到字符格矩形距离最近的那个（拖出文字外时自然贴到最近的行尾 / 行首）。 */
private fun ocrGlyphAt(glyphs: List<OcrGlyph>, pos: Offset): Int? {
    if (glyphs.isEmpty()) return null
    var bestIndex = -1
    var bestDist = Float.MAX_VALUE
    for (i in glyphs.indices) {
        val g = glyphs[i]
        val dx = when {
            pos.x < g.left -> g.left - pos.x
            pos.x > g.right -> pos.x - g.right
            else -> 0f
        }
        val dy = when {
            pos.y < g.top -> g.top - pos.y
            pos.y > g.bottom -> pos.y - g.bottom
            else -> 0f
        }
        val d = dx * dx + dy * dy
        if (d < bestDist) {
            bestDist = d
            bestIndex = i
        }
    }
    return bestIndex.takeIf { it >= 0 }
}

/** 选区 [start..end] 对应的文字：同一行内直接拼接，跨行时在行与行之间补换行符。 */
private fun selectedOcrText(glyphs: List<OcrGlyph>, start: Int, end: Int): String {
    if (start !in glyphs.indices || end < start) return ""
    val last = end.coerceAtMost(glyphs.lastIndex)
    val sb = StringBuilder()
    var lastLine = -1
    for (i in start..last) {
        val g = glyphs[i]
        if (lastLine != -1 && g.lineIndex != lastLine) sb.append('\n')
        sb.append(g.ch)
        lastLine = g.lineIndex
    }
    return sb.toString()
}

/** 选区手柄的圆点中心：起点在首字左下角、终点在末字右下角，向下伸出一小段细杆。 */
private fun ocrHandleKnob(glyph: OcrGlyph, atLeft: Boolean, stemPx: Float, radiusPx: Float): Offset =
    Offset(if (atLeft) glyph.left else glyph.right, glyph.bottom + stemPx + radiusPx)

private fun DrawScope.drawOcrHandle(glyph: OcrGlyph, atLeft: Boolean, stemPx: Float, radiusPx: Float) {
    val knob = ocrHandleKnob(glyph, atLeft, stemPx, radiusPx)
    drawLine(
        color = VaporColors.Primary,
        start = Offset(knob.x, glyph.bottom),
        end = Offset(knob.x, knob.y),
        strokeWidth = 2.dp.toPx(),
        cap = StrokeCap.Round,
    )
    drawCircle(color = Color.White, radius = radiusPx + 1.5.dp.toPx(), center = knob)
    drawCircle(color = VaporColors.Primary, radius = radiusPx, center = knob)
}