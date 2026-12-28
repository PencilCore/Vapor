// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 思考过程流式正文的「逐字淡入」开关：只在思考块正在流式输出时 provide(true)。
 * 拿到 true 的行内段落改为逐字绘制：新到的字同一帧一起起步，走同一条先快后缓的曲线做 淡入 + 2dp 上移（不回弹、不缩放），
 * 落定后与静态文字完全一致；流式结束后回到普通 BasicText（可选可复制，支持行内公式）。
 */
internal val LocalStreamCharPop = staticCompositionLocalOf { false }

/** 单个字从出现到落定的时长：短促收尾，不拖慢文字显示。 */
private const val PopDurationNanos = 130L * 1_000_000L

/** 段落第一次出现时，文本不超过这么多字才逐个淡入；更长的（中途重建 / 重新展开）直接落定，避免整屏闪动。 */
private const val PopSeedMaxChars = 32

/** 淡入起始下坠距离：从下方 2dp 轻轻上移到位（只淡入 + 上移，不回弹、不缩放）。 */
private val PopRise = 2.dp

/** 判断文本里有没有代理对（emoji 等）：逐字绘制会把代理项拆坏，这类文本退回普通排版。 */
internal fun AnnotatedString.hasSurrogatePair(): Boolean = text.any { it.isHighSurrogate() || it.isLowSurrogate() }

/**
 * 流式逐字淡入的正文：排版仍走 [TextMeasurer]（与 BasicText 完全相同的排版参数），
 * 只是绘制改为按「到达批次」分区进行——新到的字同一帧一起起步，用先快后缓的曲线做 淡入 + 2dp 上移，
 * 130ms 落定（不回弹、不缩放、不排队，文字到达即全部可见）；
 * 已落定的前半段每帧整块画一次（用一条两段式裁剪路径把新字让出来）。
 *
 * 新字区域直接用整段排版结果的裁剪绘制，不再给每个单字单独 measure / 缓存 TextLayoutResult：
 * 新 token 到达时不再触发几十次单字排版，逐帧只重画、不重组也不重新排版。
 */
@Composable
internal fun StreamPopText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier,
    onTextLayout: (TextLayoutResult) -> Unit = {},
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val plan = remember { CharPopPlan() }
    plan.onText(text.text, System.nanoTime())
    val holder = remember { PopLayoutHolder() }
    var frameNanos by remember { mutableLongStateOf(System.nanoTime()) }

    // 有新字在排队 / 弹出时逐帧推进时钟（跟随屏幕刷新率，不降帧）；全部落定后停下，不再占帧。
    LaunchedEffect(plan.generation) {
        if (!plan.hasPending()) return@LaunchedEffect
        while (true) {
            val nanos = withFrameNanos { it }
            plan.settle(nanos)
            frameNanos = nanos
            if (!plan.hasPending()) break
        }
    }

    val popDraw = Modifier.drawBehind {
        val layout = holder.layout ?: return@drawBehind
        drawStreamPop(
            layout = layout,
            text = text,
            plan = plan,
            nowNanos = frameNanos,
            risePx = PopRise.toPx(),
            holder = holder,
        )
    }
    Layout(
        modifier = modifier.then(popDraw),
        content = {},
    ) { _, constraints ->
        val result = measurer.measure(
            text = text,
            style = style,
            overflow = TextOverflow.Clip,
            softWrap = true,
            maxLines = Int.MAX_VALUE,
            constraints = constraints,
            layoutDirection = layoutDirection,
            density = density,
        )
        holder.layout = result
        onTextLayout(result)
        layout(result.size.width, result.size.height) {}
    }
}

/** 最近一次排版的产物与可复用的绘制临时对象；只在测量 / 绘制里读写，不参与重组。 */
private class PopLayoutHolder {
    var layout: TextLayoutResult? = null
    /** 已落定前缀的裁剪路径。 */
    val settledPath: Path = Path()
    /** 新字区间分组裁剪路径。 */
    val rangePath: Path = Path()
    /** 新字分批淡入时的 saveLayer 透明度画笔。 */
    val alphaPaint: Paint = Paint()
}

/**
 * 每个字的出现时刻表（帧时钟纳秒）。
 * 文本追加时把新出现的后缀统一排在到达的那一帧；[freshStart] 之前的字已经落定，按整块绘制。
 */
private class CharPopPlan {
    private var initialized = false
    private var text = ""
    private var starts = LongArray(0)
    var freshStart = 0
        private set
    var generation = 0
        private set

    fun onText(value: String, nowNanos: Long) {
        if (initialized && value == text) return
        val length = value.length
        if (!initialized) {
            initialized = true
            starts = LongArray(length)
            if (length <= PopSeedMaxChars) {
                schedule(0, length, nowNanos)
                freshStart = 0
            } else {
                freshStart = length
            }
            text = value
            generation++
            return
        }
        val old = text
        // 流式绝大多数是纯追加：先比较长度与前缀，命中时不用逐个字符比对整段旧文。
        var common = 0
        val limit = minOf(old.length, length)
        if (length > old.length && value.startsWith(old)) {
            common = old.length
        } else {
            while (common < limit && old[common] == value[common]) common++
        }
        if (starts.size < length) starts = starts.copyOf(length)
        if (common < length) {
            // 追加（或被改写的）后缀重新排期；被改写位置之前的字若还在弹，保留各自原来的节拍。
            schedule(common, length, nowNanos)
            freshStart = minOf(freshStart, common)
        } else if (common < old.length && freshStart > common) {
            // 文本被截短：已经不存在的字直接落定。
            freshStart = minOf(freshStart, common)
        }
        text = value
        generation++
    }

    fun startAt(index: Int): Long = if (index in starts.indices) starts[index] else 0L

    /** 把已经播完的字并入落定区，返回是否还有字在排队 / 弹出。 */
    fun settle(nowNanos: Long) {
        while (freshStart < text.length && starts[freshStart] + PopDurationNanos <= nowNanos) freshStart++
    }

    fun hasPending(): Boolean = freshStart < text.length

    private fun schedule(from: Int, to: Int, nowNanos: Long) {
        for (index in from until to) starts[index] = nowNanos
    }
}

/** 曲线：先快后缓收束（ease-out cubic），到位即停，不回弹不过冲。 */
private fun popEase(t: Float): Float {
    val u = 1f - t.coerceIn(0f, 1f)
    return 1f - u * u * u
}

/** 透明度包络：跟着同一条缓动曲线升到不透明，字一出现就接近全亮。 */
private fun popAlpha(t: Float): Float = popEase(t)

private fun DrawScope.drawStreamPop(
    layout: TextLayoutResult,
    text: AnnotatedString,
    plan: CharPopPlan,
    nowNanos: Long,
    risePx: Float,
    holder: PopLayoutHolder,
) {
    val total = text.length
    if (total <= 0) return
    val fresh = plan.freshStart.coerceIn(0, total)
    if (fresh >= total) {
        drawText(layout)
        return
    }
    // 已落定的前半段每帧整块画一次：新字是文本后缀，只可能落在最后几行，用两段矩形拼出的路径把新字区域让出来。
    val line = layout.getLineForOffset(fresh)
    val lineTop = layout.getLineTop(line)
    val lineBottom = layout.getLineBottom(line)
    val startX = layout.getHorizontalPosition(fresh, usePrimaryDirection = true)
    if (lineTop > 0f || startX > 0f) {
        val settled = holder.settledPath
        settled.reset()
        settled.addRect(Rect(0f, 0f, size.width, lineTop))
        if (startX > 0f) settled.addRect(Rect(0f, lineTop, startX, lineBottom))
        clipPath(settled) { drawText(layout) }
    }
    // 新到的字按到达批次分组（同一帧追加的字共用一个起点），每批整体裁剪绘制：
    // 整段排版结果只画一次，不再逐字 measure。
    var i = fresh
    while (i < total) {
        val startTime = plan.startAt(i)
        var j = i + 1
        while (j < total && plan.startAt(j) == startTime) j++
        val t = ((nowNanos - startTime).toFloat() / PopDurationNanos).coerceIn(0f, 1f)
        if (t > 0f && hasVisibleChar(text, i, j)) {
            drawPopRange(layout, text, i, j, t, risePx, holder)
        }
        i = j
    }
}

private fun hasVisibleChar(text: AnnotatedString, from: Int, to: Int): Boolean {
    for (index in from until to) {
        if (!text[index].isWhitespace()) return true
    }
    return false
}

/** 计算 [from, to) 这批字在排版结果里的裁剪区域，按行拆成矩形并返回整体包围盒。 */
private fun buildRangeClip(layout: TextLayoutResult, from: Int, to: Int, outPath: Path): Rect {
    outPath.reset()
    var left = Float.MAX_VALUE
    var top = Float.MAX_VALUE
    var right = -Float.MAX_VALUE
    var bottom = -Float.MAX_VALUE
    val firstLine = layout.getLineForOffset(from)
    val lastLine = layout.getLineForOffset((to - 1).coerceAtLeast(from))
    for (line in firstLine..lastLine) {
        val lineStart = layout.getLineStart(line)
        val lineEnd = layout.getLineEnd(line, visibleEnd = false)
        val s = maxOf(from, lineStart)
        val e = minOf(to, lineEnd)
        if (e <= s) continue
        val x1 = layout.getHorizontalPosition(s, usePrimaryDirection = true)
        val x2 = if (e >= lineEnd) layout.getLineRight(line) else layout.getHorizontalPosition(e, usePrimaryDirection = true)
        val l = minOf(x1, x2) - 2f
        val r = maxOf(x1, x2) + 2f
        val t = layout.getLineTop(line) - 1f
        val b = layout.getLineBottom(line) + 1f
        outPath.addRect(Rect(l, t, r, b))
        left = minOf(left, l)
        top = minOf(top, t)
        right = maxOf(right, r)
        bottom = maxOf(bottom, b)
    }
    return if (right <= left) Rect.Zero else Rect(left, top, right, bottom)
}

private fun DrawScope.drawPopRange(
    layout: TextLayoutResult,
    text: AnnotatedString,
    from: Int,
    to: Int,
    t: Float,
    risePx: Float,
    holder: PopLayoutHolder,
) {
    val path = holder.rangePath
    val bounds = buildRangeClip(layout, from, to, path)
    if (bounds.width <= 0f || bounds.height <= 0f) return
    if (t >= 1f) {
        clipPath(path) { drawText(layout) }
        return
    }
    val dy = risePx * (1f - popEase(t))
    val alpha = popAlpha(t)
    val canvas = drawContext.canvas
    canvas.save()
    canvas.translate(0f, dy)
    val paint = holder.alphaPaint
    paint.alpha = alpha
    // 只为这一小批新字开一层小尺寸离屏层做整体淡入（包围盒只有几行高），不遮整段文字。
    canvas.saveLayer(bounds, paint)
    canvas.clipPath(path)
    drawText(layout)
    canvas.restore()
    canvas.restore()
}