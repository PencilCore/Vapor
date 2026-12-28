// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import studio.unl.vapor.i18n.VaporI18n
import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import io.ratex.DisplayList
import io.ratex.RaTeXRenderer
import kotlin.math.ceil
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.markdown.MdBlock.Bullets
import studio.unl.vapor.markdown.MdBlock.Fence
import studio.unl.vapor.markdown.MdBlock.Formula
import studio.unl.vapor.markdown.MdBlock.Grid
import studio.unl.vapor.markdown.MdBlock.Heading
import studio.unl.vapor.markdown.MdBlock.HtmlBox
import studio.unl.vapor.markdown.MdBlock.Image
import studio.unl.vapor.markdown.MdBlock.Para
import studio.unl.vapor.markdown.MdBlock.Quote
import studio.unl.vapor.markdown.MdBlock.Rule
import studio.unl.vapor.markdown.MdBlock.Title
import studio.unl.vapor.chat.ChatGlyphs
import studio.unl.vapor.chat.ChatIconAction
import studio.unl.vapor.chat.ChatImageViewerDialog
import studio.unl.vapor.chat.LocalReadingFollow
import studio.unl.vapor.chat.ReadingHighlightText
import studio.unl.vapor.chat.ReadingRevealGate
import studio.unl.vapor.chat.VaporPhoto
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.chat.openExternalUrl
import studio.unl.vapor.chat.rememberCopiedFlag
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporLocaleList
import studio.unl.vapor.ui.theme.VaporMono
import studio.unl.vapor.ui.theme.VaporSans

/**
 * 聊天正文的 Markdown + LaTeX 排版视图：
 * 正文、思考过程、工具结果等任意模型输出文本都可直接使用。
 * 解析同步进行并带小容量缓存（单条聊天消息通常几 KB，耗时在毫秒级），流式刷新时逐字即时排版；
 * 公式交给 RaTeX 原生引擎绘制，失败或未闭合时完整保留 LaTeX 原文；
 * 完整的 LaTeX 文档骨架由 LatexDocumentParser 拆成标题区、章节、段落与公式块再排。
 */
@Composable
fun VaporMarkdown(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = VaporType.Body,
    color: Color = VaporColors.BodyText,
    blockSpacing: Dp = 0.dp,
    selectable: Boolean = false,
) {
    val doc = remember(text) { MarkdownCache.parse(text) }
    VaporMarkdownBlocks(doc.blocks, modifier, style, color, blockSpacing, selectable)
}

/**
 * 给普通文本（用户气泡、命令输出等）提供与 Markdown 正文一致的长按选择 / 片段复制能力：
 * 选区高亮与两端手柄使用应用主题色，选中后由系统浮条提供「复制 / 全选」。
 *
 * 传入 [state] 时可由外部控制选区：`select(range)` 指定初始选区（如按词预选）、
 * `selectedTexts` 可观察选区是否被清空（复制完成 / 点空白）。
 */
@Composable
internal fun VaporSelectionContainer(
    modifier: Modifier = Modifier,
    state: SelectionState? = null,
    content: @Composable () -> Unit,
) {
    val colors = TextSelectionColors(
        handleColor = VaporColors.Primary,
        backgroundColor = VaporColors.Primary.copy(alpha = 0.30f),
    )
    CompositionLocalProvider(LocalTextSelectionColors provides colors) {
        if (state != null) {
            SelectionContainer(state = state, modifier = modifier, content = content)
        } else {
            SelectionContainer(modifier = modifier, content = content)
        }
    }
}

/** 已解析块列表的直接渲染入口：超长消息折叠时只渲染前缀块，正文仍走同一份解析缓存，不重复解析。 */
@Composable
internal fun VaporMarkdownBlocks(
    blocks: List<MdBlock>,
    modifier: Modifier = Modifier,
    style: TextStyle = VaporType.Body,
    color: Color = VaporColors.BodyText,
    blockSpacing: Dp = 0.dp,
    selectable: Boolean = false,
) {
    // 正文样式统一行盒：不裁首尾行距、超高行内公式撑高该行而不是压到上下行文字上。
    // locale 固定为简体中文：模型输出的是简体文案，不能跟随系统的繁体/英文语言把标点和字形切成 TC 版本。
    val bodyStyle = style.copy(
        fontFamily = style.fontFamily ?: VaporSans,
        localeList = style.localeList ?: VaporLocaleList,
        lineHeightStyle = MarkdownLineRhythm,
    )
    val mdStyle = MdStyle(
        body = bodyStyle,
        color = color,
        secondary = color.copy(alpha = 0.72f),
        plateInk = VaporColors.BodyText,
        plateSecondary = VaporColors.BodyText.copy(alpha = 0.72f),
        border = VaporColors.Hairline,
        divider = VaporColors.OutlineVariant,
        codeBg = VaporColors.SurfaceContainer,
        codeHeadBg = VaporColors.SurfaceContainerHigh,
        inlineCodeBg = VaporColors.SurfaceContainerHighest,
        codeText = VaporColors.CodeText,
        tableSurface = VaporColors.SurfaceContainer,
        tableHead = VaporColors.SurfaceContainerHigh,
        tableStripe = VaporColors.TableStripe,
        link = VaporColors.Primary,
        blockSpacing = blockSpacing,
    )
    if (selectable) {
        VaporSelectionContainer {
            BlockColumn(blocks, mdStyle, modifier, depth = 0)
        }
    } else {
        BlockColumn(blocks, mdStyle, modifier, depth = 0)
    }
}

/** 与聊天区一致的统一行距节奏（见 ChatLineRhythm）。 */
private val MarkdownLineRhythm = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
    mode = LineHeightStyle.Mode.Minimum,
)

/** 解析结果的 LRU 缓存：滚动长会话、重组同一消息时不重复解析。会话内容变多后 24 条很容易被挤出，调到 96 条。 */
internal object MarkdownCache {
    private const val CAPACITY = 96
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, MarkdownDoc>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MarkdownDoc>?): Boolean = size > CAPACITY
    }

    fun parse(source: String): MarkdownDoc {
        synchronized(lock) { entries[source]?.let { return it } }
        val parsed = VaporMarkdownParser.parse(source)
        synchronized(lock) { entries[source] = parsed }
        return parsed
    }
}

/** 单条消息折叠参数：正文超过 [MESSAGE_COLLAPSE_THRESHOLD] 字符才折叠，折叠态只渲染约 [MESSAGE_COLLAPSE_PREFIX] 字符的完整块。 */
internal const val MESSAGE_COLLAPSE_THRESHOLD = 1600
internal const val MESSAGE_COLLAPSE_PREFIX = 700

/**
 * 取 Markdown 块列表的前缀，使累计字符数不超过 [budget]；只在块边界截断，不会切坏公式、代码块、表格的行列结构。
 * 至少保留首块：首块本身就是超长段落 / 代码块时在块内部截断并补省略号。
 */
internal fun collapseMarkdownBlocks(blocks: List<MdBlock>, budget: Int): List<MdBlock> {
    if (blocks.isEmpty()) return blocks
    val out = ArrayList<MdBlock>()
    var used = 0
    for (block in blocks) {
        val cost = markdownBlockCharCount(block)
        if (out.isNotEmpty() && used + cost > budget) break
        out += block
        used += cost
    }
    if (out.size == 1 && used > budget) {
        truncateMarkdownBlock(out[0], budget)?.let { out[0] = it }
    }
    return out
}

/** 估算一个块折合多少正文字符，用于决定折叠前缀在哪里断开。 */
internal fun markdownBlockCharCount(block: MdBlock): Int = when (block) {
    is Para -> block.pieces.sumOf { pieceChars(it) }
    is Heading -> block.pieces.sumOf { pieceChars(it) } + 4
    is Fence -> block.code.length + 8
    is Quote -> block.blocks.sumOf { markdownBlockCharCount(it) } + 4
    is Bullets -> block.items.sumOf { item -> item.sumOf { markdownBlockCharCount(it) } + 2 }
    is Grid -> block.head.sumOf { cell -> cell.sumOf { pieceChars(it) } } +
        block.rows.sumOf { row -> row.sumOf { cell -> cell.sumOf { pieceChars(it) } } } +
        block.rows.size * 8
    is Formula -> block.latex.length + 4
    is Title -> block.title.sumOf { pieceChars(it) } + block.author.sumOf { pieceChars(it) } +
        block.date.sumOf { pieceChars(it) } + 4
    is Image -> 24
    is HtmlBox -> block.blocks.sumOf { markdownBlockCharCount(it) } + 4
    Rule -> 4
}

private fun pieceChars(piece: Piece): Int = when (piece) {
    is Piece.Word -> piece.text.length
    is Piece.Math -> piece.raw.length
}

private fun truncateMarkdownBlock(block: MdBlock, budget: Int): MdBlock? = when (block) {
    is Para -> truncatePieces(block.pieces, budget)?.let { block.copy(pieces = it) }
    is Heading -> truncatePieces(block.pieces, budget)?.let { block.copy(pieces = it) }
    is Fence -> if (block.code.length > budget) {
        block.copy(code = block.code.take(budget.coerceAtLeast(1)).trimEnd() + "\n…")
    } else {
        null
    }
    else -> null
}

private fun truncatePieces(pieces: List<Piece>, budget: Int): List<Piece>? {
    val out = ArrayList<Piece>()
    var used = 0
    for (piece in pieces) {
        val len = pieceChars(piece)
        if (used + len <= budget) {
            out += piece
            used += len
            continue
        }
        val remain = budget - used
        if (remain > 0 && piece is Piece.Word) {
            out += piece.copy(text = piece.text.take(remain).trimEnd())
        }
        out += Piece.Word("…")
        return out
    }
    return null
}

@Immutable
private data class MdStyle(
    val body: TextStyle,
    val color: Color,
    val secondary: Color,
    /** 画在自带浅色底板（表格 / 代码块顶栏 / 带底色的 HTML 卡片）上的墨色：浅色模式深底画布下也不跟着翻成亮墨，仍保持深墨可读。 */
    val plateInk: Color,
    val plateSecondary: Color,
    val border: Color,
    val divider: Color,
    val codeBg: Color,
    val codeHeadBg: Color,
    val inlineCodeBg: Color,
    val codeText: Color,
    val tableSurface: Color,
    val tableHead: Color,
    val tableStripe: Color,
    val link: Color,
    /** 相邻块（段落、列表项、引用内块）之间的垂直间距；思考过程等紧凑文本保持 0，助手正文用一点段落留白拉开节奏。 */
    val blockSpacing: Dp = 0.dp,
)

@Composable
private fun BlockColumn(
    blocks: List<MdBlock>,
    md: MdStyle,
    modifier: Modifier = Modifier,
    depth: Int,
) {
    // 块间距由调用方按场景指定：紧凑文本为 0（每行落在同一条行高节奏上），助手正文给段落之间一点呼吸。
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(md.blockSpacing)) {
        blocks.forEach { block -> BlockView(block, md, depth) }
    }
}

@Composable
private fun BlockView(block: MdBlock, md: MdStyle, depth: Int) {
    when (block) {
        is Para -> InlineText(block.pieces, md.body, md.color, md)
        is Heading -> InlineText(block.pieces, headingStyle(block.level, md.body), md.color, md)
        is Fence -> ReadingRevealGate { CodeBlockView(block, md) }
        is Quote -> QuoteView(block, md, depth)
        is Bullets -> BulletsView(block, md, depth)
        is Grid -> GridView(block, md)
        is Formula -> ReadingRevealGate { FormulaBlockView(block, md) }
        is Title -> TitleBlockView(block, md)
        is Image -> ReadingRevealGate { MarkdownImageView(block, md) }
        is HtmlBox -> ReadingRevealGate { HtmlBoxView(block, md, depth) }
        Rule -> ReadingRevealGate { Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(md.border)) }
    }
}

/** 简单 HTML `<div style="…">…</div>` 卡片块：按内联样式画圆角底色 / 描边与内边距，内部仍按 Markdown 子块排。 */
@Composable
private fun HtmlBoxView(block: HtmlBox, md: MdStyle, depth: Int) {
    val shape = RoundedCornerShape(block.cornerRadius.dp)
    val fontSize = block.fontSize ?: bodyFontSize(md.body)
    val innerBody = if (block.fontSize == null && !block.bold) {
        md.body
    } else {
        md.body.copy(
            fontSize = fontSize.sp,
            lineHeight = (fontSize * bodyLeadingRatio(md.body)).sp,
            fontWeight = if (block.bold) FontWeight.SemiBold else md.body.fontWeight,
        )
    }
    // 带底色 / 描边的 HTML 卡片有自己的底板：没指定文字颜色时按底板用常规正文墨色；透明卡片跟着画布正文墨色走。
    val contentColor = block.textColor ?: if (block.background != null) VaporColors.BodyText else md.color
    val innerMd = md.copy(
        body = innerBody,
        color = contentColor,
        secondary = contentColor.copy(alpha = 0.72f),
    )
    var boxModifier = Modifier.fillMaxWidth()
    block.background?.let { boxModifier = boxModifier.background(it, shape) }
    if (block.borderWidth > 0f && block.borderColor != null) {
        boxModifier = boxModifier.border(block.borderWidth.dp, block.borderColor, shape)
    }
    Box(
        modifier = boxModifier.padding(
            start = block.paddingStart.dp,
            top = block.paddingTop.dp,
            end = block.paddingEnd.dp,
            bottom = block.paddingBottom.dp,
        ),
    ) {
        BlockColumn(block.blocks, innerMd, Modifier.fillMaxWidth(), depth)
    }
}

/** 独占一行的 Markdown / HTML 图片：铺满正文宽度等比展示，点击打开全屏预览（可保存到相册）。 */
@Composable
private fun MarkdownImageView(block: Image, md: MdStyle) {
    var viewing by remember(block.url) { androidx.compose.runtime.mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        VaporPhoto(
            ref = block.url,
            contentDescription = VaporI18n.localize(block.alt.ifBlank { "图片" }),
            modifier = Modifier.fillMaxWidth(),
            corner = 14.dp,
            fitWidth = true,
            maxHeight = 420.dp,
            onClick = { viewing = true },
        )
    }
    if (viewing) {
        ChatImageViewerDialog(ref = block.url, onDismiss = { viewing = false })
    }
}

private const val DefaultBodyFontSize = 16f
private const val DefaultBodyLeadingRatio = 1.6f

private fun bodyFontSize(body: TextStyle): Float =
    if (body.fontSize.isSpecified) body.fontSize.value.coerceAtLeast(1f) else DefaultBodyFontSize

private fun bodyLineHeight(body: TextStyle): Float =
    if (body.lineHeight.isSpecified) body.lineHeight.value
    else bodyFontSize(body) * DefaultBodyLeadingRatio

/** 行高与字号的比例；改字号时按同一比例折算行高，保持正文的行距节奏。 */
private fun bodyLeadingRatio(body: TextStyle): Float {
    val size = bodyFontSize(body)
    return if (size > 0f) bodyLineHeight(body) / size else DefaultBodyLeadingRatio
}

/** 以正文字号为基准缩放，并保留与正文完全相同的行高比例（行高 = 字号 × 同一系数）。 */
private fun TextStyle.scaledByBody(scale: Float, weight: FontWeight? = null): TextStyle = copy(
    fontSize = (bodyFontSize(this) * scale).sp,
    lineHeight = (bodyLineHeight(this) * scale).sp,
    fontWeight = weight ?: fontWeight,
)

private fun headingStyle(level: Int, body: TextStyle): TextStyle {
    val scale = when (level) {
        1 -> 1.38f
        2 -> 1.2f
        3 -> 1.08f
        4 -> 1.0f
        5 -> 0.94f
        else -> 0.9f
    }
    return body.scaledByBody(scale, if (level <= 3) FontWeight.Bold else FontWeight.SemiBold)
}

/** 代码块 / 公式回退文本：等宽 13sp，行高统一 20sp（约 1.54 倍，比正文紧凑）；等宽字关闭额外字距，列才对得齐。 */
private fun codeStyle(): TextStyle {
    val codeFont = if (VaporType.Code.fontSize.isSpecified) VaporType.Code.fontSize.value else 13f
    return VaporType.Code.copy(
        fontSize = codeFont.sp,
        lineHeight = (codeFont * CODE_LINE_HEIGHT_RATIO).sp,
        letterSpacing = 0.sp,
        localeList = VaporType.Code.localeList ?: VaporLocaleList,
    )
}

/** 表格单元文字：比正文略小一号、行高按 1.45 倍收紧，关闭额外字距，让窄列也能多放几个字。 */
private fun tableCellStyle(body: TextStyle, header: Boolean): TextStyle {
    val size = bodyFontSize(body) * TABLE_FONT_SCALE
    return body.copy(
        fontSize = size.sp,
        lineHeight = (size * TABLE_LINE_RATIO).sp,
        fontWeight = if (header) FontWeight.SemiBold else body.fontWeight,
        letterSpacing = 0.sp,
        lineHeightStyle = MarkdownLineRhythm,
    )
}

// ---------------------------------------------------------------- 行内文本与行内公式

@Composable
private fun InlineText(
    pieces: List<Piece>,
    style: TextStyle,
    color: Color,
    md: MdStyle,
    modifier: Modifier = Modifier,
) {
    val mathPieces = remember(pieces) { pieces.filterIsInstance<Piece.Math>() }
    val layouts = remember(mathPieces) { mathPieces.map { formulaCompileCache.compile(it.latex, false) } }
    val fontsReady = if (mathPieces.isNotEmpty()) FormulaFontStore.rememberLoaded() else true

    val density = LocalDensity.current
    val resolver = LocalFontFamilyResolver.current
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val maxMathWidthPx = with(density) {
        val available = if (windowWidthPx > 0) windowWidthPx else screenWidthDp.dp.roundToPx()
        // 主界面横向留白：列表 10dp + 正文 12dp，再留一点安全余量。
        (available - 48.dp.roundToPx()).coerceAtLeast(80.dp.roundToPx())
    }

    val baseColor = if (color != Color.Unspecified) color else md.color
    // 外链点击：交给系统按默认应用打开（通常是默认浏览器）。
    val context = LocalContext.current
    val openLink: (String) -> Unit = remember(context) {
        { url -> context.openExternalUrl(url) }
    }
    val textPx = with(density) { if (style.fontSize.isSpecified) style.fontSize.toPx() else 16.sp.toPx() }
    val typeface = remember(resolver, style.fontFamily, style.fontWeight, style.fontStyle, style.fontSynthesis) {
        resolver.resolve(
            fontFamily = style.fontFamily,
            fontWeight = style.fontWeight ?: FontWeight.Normal,
            fontStyle = style.fontStyle ?: FontStyle.Normal,
            fontSynthesis = style.fontSynthesis ?: FontSynthesis.All,
        ).value as? Typeface
    }
    val fontMetrics = remember(typeface, textPx) {
        TextPaint().apply {
            isAntiAlias = true
            this.typeface = typeface
            textSize = textPx
        }.fontMetricsInt
    }

    val built = remember(pieces, layouts, md, style, baseColor, openLink) {
        val codeRanges = ArrayList<IntRange>()
        val text = buildAnnotatedString {
            var mathCursor = 0
            for (piece in pieces) {
                when (piece) {
                    is Piece.Word -> {
                        val start = length
                        appendWord(piece, style, md, openLink)
                        // 记录行内代码在整段文字里的偏移：底色不交给 SpanStyle.background（只能画直角矩形），
                        // 而是在下面的 drawBehind 里按排版结果逐行画圆角矩形。
                        if (piece.code && length > start) codeRanges += start until length
                    }
                    is Piece.Math -> {
                        val layout = layouts.getOrNull(mathCursor)
                        val id = INLINE_MATH_ID_PREFIX + mathCursor
                        mathCursor += 1
                        if (layout == null) {
                            // 排版失败或引擎不可用：保留原始 LaTeX 文本（按当前块的正文墨色淡化，表格等浅底板里也保持本地可读色）。
                            val fallbackSize = (if (style.fontSize.isSpecified) style.fontSize.value else 16f) * 0.88f
                            withStyle(
                                SpanStyle(
                                    fontFamily = VaporMono,
                                    fontSize = fallbackSize.sp,
                                    color = baseColor.copy(alpha = md.secondary.alpha),
                                ),
                            ) {
                                append(piece.raw)
                            }
                        } else {
                            appendInlineContent(id, piece.raw)
                        }
                    }
                }
            }
        }
        InlineAnnotatedText(text, codeRanges)
    }
    // 朗读跟随：读到哪里、显示到哪里。朗读中的那条消息把每个文本块登记给会话；
    // 没读到的块不占位不显示，读到哪一块就淡入浮现，当前块只显示到正在读的句子末尾（同块内后续句子直接接上，不再画高亮底色）。
    val readingFollow = LocalReadingFollow.current
    val readingBlockId = remember { Any() }
    val baseText = built.text
    DisposableEffect(readingFollow, readingBlockId, baseText) {
        readingFollow?.register(readingBlockId, baseText.text)
        onDispose { readingFollow?.unregister(readingBlockId) }
    }
    val followActive = readingFollow != null
    val anchorKnown = followActive && readingFollow.anchorId != null
    val isAnchor = followActive && (readingFollow.isAnchor(readingBlockId) || readingFollow.isAnchorText(baseText.text))
    val textRevealed = followActive && readingFollow.isTextRevealed(baseText.text)
    val followSentence = readingFollow?.sentence.orEmpty()
    // 刚开始朗读、会话还没完成首次定位时，直接用当前句在本块里做一次同步匹配：
    // 第一帧就卡在当前句上，不会先整段显示再突然收起，也不会闪一帧空白。
    val initialMatch = remember(baseText, followSentence, followActive, anchorKnown) {
        if (followActive && !anchorKnown && followSentence.isNotBlank()) {
            ReadingHighlightText.match(baseText.text, followSentence)
        } else {
            null
        }
    }
    val visibleEnd: Int = when {
        !followActive -> baseText.length
        isAnchor -> readingFollow.anchorEnd.coerceIn(0, baseText.length)
        textRevealed -> baseText.length
        !anchorKnown -> initialMatch?.let { (it.range.last + 1).coerceIn(0, baseText.length) } ?: 0
        else -> 0
    }
    // 整块浮现：还没读到的块先不显示，轮到它时由透明带一点上移柔和浮入；首句/当前块直接卡住。
    val enterProgress = remember { Animatable(if (!followActive || textRevealed) 1f else 0f) }
    LaunchedEffect(followActive, visibleEnd > 0) {
        if (!followActive) {
            enterProgress.snapTo(1f)
        } else if (visibleEnd > 0) {
            if (enterProgress.value < 1f) {
                enterProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 460, easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)),
                )
            }
        } else if (enterProgress.value != 0f) {
            enterProgress.snapTo(0f)
        }
    }
    // 同块内新读到一句时的柔和浮现：只让「刚刚新增的那一段」从透明淡入，已经显示过的文字始终是满不透明，
    // 不会把旧段重新变透明造成闪烁；上一段淡入还没结束就来下一句时，也只会把上一段锁成满透明，不会往回缩。
    var settledEnd by remember { mutableIntStateOf(visibleEnd) }
    var tailStart by remember { mutableIntStateOf(0) }
    var tailEnd by remember { mutableIntStateOf(0) }
    val tailAlpha = remember { Animatable(1f) }
    LaunchedEffect(followActive, visibleEnd) {
        if (!followActive) {
            settledEnd = visibleEnd
            tailStart = 0
            tailEnd = 0
            tailAlpha.snapTo(1f)
            return@LaunchedEffect
        }
        val prev = settledEnd
        when {
            visibleEnd <= 0 -> {
                settledEnd = 0
                tailStart = 0
                tailEnd = 0
                tailAlpha.snapTo(1f)
            }
            prev <= 0 || visibleEnd <= prev -> {
                // 本块第一次出现（由上面的整块浮现接管）或进度没有前进：不做段内淡入。
                settledEnd = visibleEnd
                tailStart = 0
                tailEnd = 0
                tailAlpha.snapTo(1f)
            }
            else -> {
                settledEnd = visibleEnd
                tailStart = prev
                tailEnd = visibleEnd
                tailAlpha.snapTo(0f)
                tailAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 420, easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)),
                )
                tailStart = 0
                tailEnd = 0
            }
        }
    }
    val readingModifier = if (readingFollow == null) {
        Modifier
    } else {
        Modifier.onGloballyPositioned { coords ->
            readingFollow.updateBounds(readingBlockId, coords.boundsInWindow())
        }
    }
    // 还没读到这一块：不画内容也不占位（上面的登记 / 定位钩子仍然保留，读到它时立刻能匹配上）。
    if (visibleEnd <= 0) return
    val visibleText: AnnotatedString = if (visibleEnd >= baseText.length) baseText else baseText.subSequence(0, visibleEnd)
    // 段内新句淡入：只给刚刚新增的文字区间叠透明度，已经显示过的文字始终保持满不透明。
    val tailAlphaValue = if (tailEnd > tailStart) tailAlpha.value.coerceIn(0f, 1f) else 1f
    val annotated: AnnotatedString = remember(visibleText, tailStart, tailEnd, tailAlphaValue, baseColor) {
        val from = tailStart.coerceIn(0, visibleText.length)
        val to = tailEnd.coerceIn(from, visibleText.length)
        if (to > from && tailAlphaValue < 0.999f) {
            buildAnnotatedString {
                append(visibleText)
                addStyle(
                    SpanStyle(color = baseColor.copy(alpha = tailAlphaValue)),
                    start = from,
                    end = to,
                )
            }
        } else {
            visibleText
        }
    }
    // 行内代码底色跟着排版结果走：换行后的每一段各自画一个圆角块，而不是整段一条直角长条。
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val onTextLayout: (TextLayoutResult) -> Unit = remember { { textLayout = it } }
    val shownCodeRanges = remember(built, visibleEnd, baseText) {
        if (visibleEnd >= baseText.length) {
            built.codeRanges
        } else {
            built.codeRanges.mapNotNull { range ->
                if (range.first >= visibleEnd) null else range.first..minOf(range.last, visibleEnd - 1)
            }
        }
    }
    val codeBackdrop = remember(md.inlineCodeBg, shownCodeRanges) {
        if (shownCodeRanges.isEmpty()) {
            Modifier
        } else {
            Modifier.drawBehind {
                val layout = textLayout ?: return@drawBehind
                drawInlineCodeBackdrops(
                    layout = layout,
                    ranges = shownCodeRanges,
                    color = md.inlineCodeBg,
                )
            }
        }
    }

    val inlineContent = remember(pieces, layouts, fontsReady, textPx, fontMetrics, baseColor, maxMathWidthPx, md) {
        if (layouts.none { it != null }) {
            emptyMap()
        } else {
            val map = LinkedHashMap<String, InlineTextContent>()
            var mathCursor = 0
            for ((index, piece) in pieces.withIndex()) {
                if (piece !is Piece.Math) continue
                val layout = layouts.getOrNull(mathCursor)
                val id = INLINE_MATH_ID_PREFIX + mathCursor
                mathCursor += 1
                if (layout == null) continue
                val gapLeft = if (endsWithCjk(pieces.getOrNull(index - 1))) CJK_MATH_GAP_EM else 0f
                val gapRight = if (startsWithCjk(pieces.getOrNull(index + 1))) CJK_MATH_GAP_EM else 0f
                val box = measureInlineMath(
                    widthEm = layout.width,
                    heightEm = layout.height,
                    depthEm = layout.depth,
                    hasInk = layout.items.isNotEmpty(),
                    textPx = textPx,
                    ascentPx = fontMetrics.ascent,
                    descentPx = fontMetrics.descent,
                    gapLeftEm = gapLeft,
                    gapRightEm = gapRight,
                    maxWidthPx = maxMathWidthPx,
                )
                val renderer = RaTeXRenderer(
                    if (fontsReady) layout.recolorInk(baseColor) else layout,
                    box.fontPx,
                    FormulaFontStore::lookup,
                )
                val placeholder = Placeholder(
                    width = with(density) { (box.boxWidthPx - 0.02f).coerceAtLeast(0.5f).toSp() },
                    height = with(density) { (box.boxHeightPx - 0.02f).coerceAtLeast(0.5f).toSp() },
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                )
                map[id] = InlineTextContent(placeholder) {
                    val contentWidth = with(density) { box.contentWidthPx.toDp() }
                    val drawModifier = Modifier
                        .width(contentWidth)
                        .fillMaxHeight()
                        .drawBehind {
                            if (!fontsReady) return@drawBehind
                            drawIntoCanvas { canvas ->
                                val native = canvas.nativeCanvas
                                native.save()
                                native.translate(box.drawLeftPx, box.drawTopPx)
                                renderer.draw(native)
                                native.restore()
                            }
                        }
                    if (box.scrollable) {
                        val scroll = rememberScrollState()
                        Box(modifier = Modifier.fillMaxSize().horizontalScroll(scroll)) {
                            Spacer(modifier = drawModifier)
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxSize()) {
                            Spacer(modifier = drawModifier)
                        }
                    }
                }
            }
            map
        }
    }

    // 流式流光：文字照常即时显示，文字墨色里一道渐变亮带循环向右滑过；流式结束后余晖 1 秒内淡尽。
    // 同一轮回复的所有段落共用聊天行提供的帧时钟：只有一个帧循环每帧推进相位（不降帧、不抽帧）。
    // 流光在文字画完之后用渐变画刷重绘一遍字形（只提亮笔画、不影响空白），
    // 逐帧只重绘本节点、不重组、不套离屏图层、不做 SrcAtop。
    val glintClock = LocalStreamGlintClock.current
    val glintActive = glintClock?.active == true
    val mergedStyle = style.copy(
        color = baseColor,
        fontFamily = style.fontFamily ?: VaporSans,
    )
    val glintModifier = if (glintActive && glintClock != null) {
        Modifier.drawWithContent {
            // 先画正文；随后在绘制阶段读时钟（每帧变化只触发重绘）叠一层流动高光。
            drawContent()
            val layout = textLayout ?: return@drawWithContent
            if (glintClock.active) drawStreamGlint(glintClock, layout)
        }
    } else {
        Modifier
    }
    val popLive = LocalStreamCharPop.current
    // 朗读跟随时用整体透明度做整块浮现（只在绘制层读取动画值，不逐帧重组）。
    val blockAlphaModifier = if (followActive) {
        Modifier.graphicsLayer {
            val p = enterProgress.value.coerceIn(0f, 1f)
            alpha = p
            translationY = (1f - p) * 10.dp.toPx()
        }
    } else {
        Modifier
    }
    val textModifier = modifier.then(readingModifier).then(blockAlphaModifier).then(codeBackdrop).then(glintModifier)
    if (popLive && inlineContent.isEmpty() && !annotated.hasSurrogatePair() && readingFollow == null) {
        // 思考过程流式逐字淡入：排版照旧，绘制改成按字淡入上移（动画只在绘制层读取，不逐帧重组）。
        StreamPopText(
            text = annotated,
            style = mergedStyle,
            modifier = textModifier,
            onTextLayout = onTextLayout,
        )
    } else {
        BasicText(
            text = annotated,
            modifier = textModifier,
            style = mergedStyle,
            inlineContent = inlineContent,
            onTextLayout = onTextLayout,
        )
    }
}

/** 组装好的行内文字，以及其中行内代码片段的字符范围。 */
private class InlineAnnotatedText(
    val text: AnnotatedString,
    val codeRanges: List<IntRange>,
)

/**
 * 给行内代码画圆角底色。
 * [TextLayoutResult] 的字符包围盒纵向是整行高度、直接拿来画会又高又挤，所以横向取字符盒子的左右边界，
 * 纵向按行基线自己算一个紧贴字形的胶囊高度；跨行的代码在每一行各画一段，段与段之间自然留出行距。
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawInlineCodeBackdrops(
    layout: TextLayoutResult,
    ranges: List<IntRange>,
    color: Color,
) {
    val content = layout.layoutInput.text
    val textLength = content.length
    if (textLength == 0) return
    // 行内代码字号相对正文略收（与 appendWord 里的 INLINE_CODE_FONT_SCALE 保持一致）。
    val baseFontSize = layout.layoutInput.style.fontSize
    val basePx = if (baseFontSize.isSpecified) baseFontSize.toPx() else 16.sp.toPx()
    val codePx = (basePx * INLINE_CODE_FONT_SCALE).coerceAtLeast(1f)
    val boxHeight = codePx * INLINE_CODE_BOX_HEIGHT_RATIO
    val halfHeight = boxHeight / 2f
    val padX = INLINE_CODE_BOX_PAD_X.toPx()
    val maxCorner = INLINE_CODE_CORNER_RADIUS.toPx().coerceAtMost(halfHeight)
    for (range in ranges) {
        if (range.isEmpty()) continue
        val start = range.first.coerceIn(0, textLength)
        val endExclusive = (range.last + 1).coerceIn(start, textLength)
        if (endExclusive <= start) continue
        val firstLine = layout.getLineForOffset(start)
        val lastLine = layout.getLineForOffset(endExclusive - 1)
        for (line in firstLine..lastLine) {
            val lineStart = layout.getLineStart(line)
            val lineEnd = layout.getLineEnd(line, visibleEnd = false)
            val segStart = maxOf(start, lineStart)
            var segEnd = minOf(endExclusive, lineEnd)
            // 不把行尾换行符算进底色。
            while (segEnd > segStart && (content[segEnd - 1] == '\n' || content[segEnd - 1] == '\r')) segEnd--
            if (segEnd <= segStart) continue
            var left = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            for (offset in segStart until segEnd) {
                val box = layout.getBoundingBox(offset)
                if (box.width > 0f) {
                    if (box.left < left) left = box.left
                    if (box.right > right) right = box.right
                }
            }
            if (!left.isFinite() || right <= left) {
                // 极端情况（全是零宽字符）退回到坐标接口，至少能画出一条窄底色。
                left = layout.getHorizontalPosition(segStart, usePrimaryDirection = true)
                val endX = layout.getHorizontalPosition(segEnd, usePrimaryDirection = true)
                right = if (endX > left) endX else left + codePx * 0.5f
            }
            left -= padX
            right += padX
            // 纵向以行基线为锚：字形中心大约在基线往上 0.32em，胶囊上下各留一点呼吸。
            val baseline = layout.getLineBaseline(line)
            val centerY = baseline - codePx * INLINE_CODE_BASELINE_CENTER_EM
            val radius = minOf(maxCorner, (right - left) / 2f)
            drawRoundRect(
                color = color,
                topLeft = Offset(left, centerY - halfHeight),
                size = Size(right - left, boxHeight),
                cornerRadius = CornerRadius(radius, radius),
            )
        }
    }
}

private fun AnnotatedString.Builder.appendWord(
    piece: Piece.Word,
    base: TextStyle,
    md: MdStyle,
    onOpenLink: (String) -> Unit,
) {
    val styled = piece.bold || piece.italic || piece.strike || piece.code || piece.href != null
    if (!styled) {
        append(piece.text)
        return
    }
    val baseSize = if (base.fontSize.isSpecified) base.fontSize.value else 16f
    val span = SpanStyle(
        color = when {
            piece.href != null -> md.link
            piece.code -> md.codeText
            else -> Color.Unspecified
        },
        // 行内代码底色由外层按排版结果画圆角矩形（SpanStyle.background 只能是直角），
        // 这里仍保留两侧窄空格当内边距，字不贴边。
        fontWeight = if (piece.bold) FontWeight.Bold else null,
        fontStyle = if (piece.italic) FontStyle.Italic else null,
        fontFamily = if (piece.code) VaporMono else null,
        fontSize = if (piece.code) (baseSize * INLINE_CODE_FONT_SCALE).sp else TextUnit.Unspecified,
        letterSpacing = if (piece.code) 0.sp else TextUnit.Unspecified,
        textDecoration = when {
            piece.href != null -> TextDecoration.Underline
            piece.strike -> TextDecoration.LineThrough
            else -> null
        },
    )
    val href = piece.href
    if (href != null) {
        // 链接必须挂 LinkAnnotation 才会被 BasicText 接管点击：按下变淡，松手交给 onOpenLink。
        withLink(
            LinkAnnotation.Url(
                url = href,
                styles = TextLinkStyles(
                    style = span,
                    pressedStyle = span.copy(color = md.link.copy(alpha = 0.55f)),
                ),
                linkInteractionListener = { onOpenLink(href) },
            ),
        ) {
            if (piece.code) append(INLINE_CODE_PAD)
            append(piece.text)
            if (piece.code) append(INLINE_CODE_PAD)
        }
        return
    }
    withStyle(span) {
        if (piece.code) append(INLINE_CODE_PAD)
        append(piece.text)
        if (piece.code) append(INLINE_CODE_PAD)
    }
}

/** 行内公式占位框的像素尺寸与绘制原点。 */
private class InlineMathBox(
    val boxWidthPx: Int,
    val boxHeightPx: Int,
    val contentWidthPx: Int,
    val fontPx: Float,
    val drawLeftPx: Float,
    val drawTopPx: Float,
    val scrollable: Boolean,
)

/**
 * 让行内公式的数学基线与宿主正文基线对齐。
 * 占位框按 TextCenter 对齐到宿主字体的 (ascent + descent) / 2；把框做成围绕这条中线对称、
 * 刚好包住公式基线上高度与基线下深度的尺寸，再反推出 drawTop 即可严丝合缝。
 * 公式比可用宽度宽时先等比缩小（最低 0.78 倍），仍然放不下就固定占位宽度并允许框内横向滚动。
 */
private fun measureInlineMath(
    widthEm: Double,
    heightEm: Double,
    depthEm: Double,
    hasInk: Boolean,
    textPx: Float,
    ascentPx: Int,
    descentPx: Int,
    gapLeftEm: Float,
    gapRightEm: Float,
    maxWidthPx: Int,
): InlineMathBox {
    val safeTextPx = textPx.coerceAtLeast(1f)
    val baseMathPx = safeTextPx * INLINE_MATH_SCALE
    val padLeft = (INLINE_PAD_EM + gapLeftEm) * safeTextPx
    val padRight = (INLINE_PAD_EM + gapRightEm) * safeTextPx
    val padTotal = padLeft + padRight
    val naturalPx = (widthEm * baseMathPx).toFloat().coerceAtLeast(0f)
    val limitPx = maxWidthPx.coerceAtLeast(ceil(padTotal + 8f).toInt())

    val fontPx: Float
    val scrollable: Boolean
    val contentPx: Int
    val boxPx: Int
    if (naturalPx + padTotal <= limitPx) {
        fontPx = baseMathPx
        scrollable = false
        contentPx = ceil(naturalPx + padTotal).toInt().coerceAtLeast(1)
        boxPx = contentPx
    } else {
        val fitScale = if (naturalPx > 0f) ((limitPx - padTotal).coerceAtLeast(1f) / naturalPx) else 1f
        if (fitScale >= MIN_INLINE_FIT_SCALE) {
            fontPx = baseMathPx * fitScale
            scrollable = false
            contentPx = ceil((widthEm * fontPx).toFloat() + padTotal).toInt().coerceIn(1, limitPx)
            boxPx = contentPx
        } else {
            fontPx = baseMathPx * OVERFLOW_INLINE_SCALE
            scrollable = true
            contentPx = ceil((widthEm * fontPx).toFloat() + padTotal).toInt().coerceAtLeast(limitPx)
            boxPx = limitPx
        }
    }

    val bleed = if (hasInk) 1f else 0f
    val abovePx = (heightEm * fontPx).toFloat() + bleed
    val belowPx = (depthEm * fontPx).toFloat() + bleed
    val textCenterPx = (ascentPx + descentPx) / 2f
    val halfSpanPx = maxOf(abovePx + textCenterPx, belowPx - textCenterPx).coerceAtLeast(1f)
    val boxHeightPx = ceil(2f * halfSpanPx).toInt() + 2
    val topFromBaselinePx = (ascentPx + descentPx - boxHeightPx) / 2
    val drawTopPx = -topFromBaselinePx.toFloat() - abovePx
    return InlineMathBox(boxPx, boxHeightPx, contentPx, fontPx, padLeft, drawTopPx, scrollable)
}

private fun endsWithCjk(piece: Piece?): Boolean = piece is Piece.Word && piece.text.lastOrNull()?.isCjk() == true

private fun startsWithCjk(piece: Piece?): Boolean = piece is Piece.Word && piece.text.firstOrNull()?.isCjk() == true

private fun Char.isCjk(): Boolean =
    this in '\u4E00'..'\u9FFF' || this in '\u3400'..'\u4DBF' || this in '\u3000'..'\u303F' || this in '\uFF00'..'\uFFEF'

// ---------------------------------------------------------------- 块级元素

@Composable
private fun FormulaBlockView(block: Formula, md: MdStyle) {
    val display = remember(block.latex) { formulaCompileCache.compile(block.latex, true) }
    if (display == null) {
        // 解析失败：保留带原始定界符的 LaTeX 源码，可横向滚动。
        val scroll = rememberScrollState()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scroll)
                .padding(vertical = 2.dp),
        ) {
            VaporText(text = block.raw, style = codeStyle(), color = md.secondary, softWrap = false, overflow = TextOverflow.Clip, localize = false)
        }
        return
    }
    val fontsReady = FormulaFontStore.rememberLoaded()
    val density = LocalDensity.current
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val availablePx = with(density) {
        val total = if (windowWidthPx > 0) windowWidthPx else screenWidthDp.dp.roundToPx()
        (total - 44.dp.roundToPx()).coerceAtLeast(120.dp.roundToPx())
    }
    val baseSize = if (md.body.fontSize.isSpecified) md.body.fontSize.value else 16f
    val basePx = with(density) { (baseSize * 1.15f).sp.toPx() }
    // 单行公式过宽时先等比收窄至多 0.72 倍；仍放不下再交给外层横向滚动。
    val naturalWidthPx = display.width.toFloat() * basePx
    val fitScale = if (naturalWidthPx > availablePx) {
        (availablePx.toFloat() / naturalWidthPx).coerceAtLeast(MIN_DISPLAY_FIT_SCALE)
    } else {
        1f
    }
    val fontPx = basePx * fitScale
    val renderer = remember(display, md.color, fontPx) {
        RaTeXRenderer(display.recolorInk(md.color), fontPx, FormulaFontStore::lookup)
    }
    val widthDp = with(density) { ceil(renderer.widthPx).coerceAtLeast(1f).toDp() }
    val heightDp = with(density) { ceil(renderer.totalHeightPx).coerceAtLeast(1f).toDp() }
    val scroll = rememberScrollState()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            .padding(horizontal = 4.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Spacer(
            modifier = Modifier
                .width(widthDp)
                .height(heightDp)
                .drawBehind {
                    if (!fontsReady) return@drawBehind
                    drawIntoCanvas { canvas -> renderer.draw(canvas.nativeCanvas) }
                },
        )
    }
}

/** 完整 LaTeX 文档的标题区：标题居中加粗放大，作者与日期居中排在下面。 */
@Composable
private fun TitleBlockView(block: Title, md: MdStyle) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (block.title.isNotEmpty()) {
            InlineText(
                pieces = block.title,
                style = md.body.scaledByBody(1.32f, FontWeight.Bold).copy(textAlign = TextAlign.Center),
                color = md.color,
                md = md,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (block.author.isNotEmpty()) {
            InlineText(
                pieces = block.author,
                style = md.body.scaledByBody(1.0f).copy(textAlign = TextAlign.Center),
                color = md.color,
                md = md,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (block.date.isNotEmpty()) {
            InlineText(
                pieces = block.date,
                style = md.body.scaledByBody(0.9f).copy(textAlign = TextAlign.Center),
                color = md.secondary,
                md = md,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun CodeBlockView(block: Fence, md: MdStyle) {
    val context = LocalContext.current
    val copied = rememberCopiedFlag()
    val scroll = rememberScrollState()
    val shape = VaporCorners.Soft
    val label = remember(block.lang) { codeBlockLabel(block.lang) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(shape)
            .background(md.codeBg)
            .border(1.dp, md.border, shape),
    ) {
        // 顶栏：语言标签 + 复制按钮。按钮热区 32dp，和聊天区操作条同一套按压反馈。
        // 语言标签不参与正文选择，避免跨块选择时把「python」「代码」这类装饰文字一起复制走。
        DisableSelection {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(md.codeHeadBg)
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaporText(
                    text = label,
                    modifier = Modifier.weight(1f),
                    style = VaporType.Code.copy(fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.sp),
                    color = md.plateSecondary,
                    maxLines = 1,
                )
                if (copied.show) {
                    VaporText(
                        text = "已复制",
                        style = VaporType.Caption,
                        color = VaporColors.Success,
                        maxLines = 1,
                    )
                }
                ChatIconAction(
                    icon = if (copied.show) ChatGlyphs.Copied else ChatGlyphs.Copy,
                    contentDescription = VaporI18n.localize(if (copied.show) "已复制代码" else "复制代码"),
                    tint = if (copied.show) VaporColors.Success else md.plateSecondary,
                    onClick = { if (context.copyToClipboard(block.code)) copied.trigger() },
                    buttonSize = 32.dp,
                    iconSize = 15.dp,
                )
            }
        }
        // 长行不折行、横向滚动；正文左对齐 14dp，与顶栏文字同一条左边线。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scroll)
                .padding(start = 14.dp, end = 14.dp, top = 9.dp, bottom = 12.dp),
        ) {
            // 不软折行、超出裁切而不是省略号：Ellipsis + softWrap=false 会把多行代码压成一行省略号；长行交给外层横向滚动。
            VaporText(
                text = block.code,
                style = codeStyle(),
                color = md.codeText,
                softWrap = false,
                overflow = TextOverflow.Clip,
                localize = false,
            )
        }
    }
}

/** 代码块顶栏标签：优先显示语言名（小写、截短），未标注时退回「代码」。 */
internal fun codeBlockLabel(lang: String): String {
    val cleaned = lang.trim().lowercase()
    if (cleaned.isEmpty()) return "代码"
    return if (cleaned.length > 20) cleaned.take(19) + "…" else cleaned
}

@Composable
private fun QuoteView(block: Quote, md: MdStyle, depth: Int) {
    BlockColumn(
        blocks = block.blocks,
        md = md.copy(color = md.secondary),
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(
                    color = md.border,
                    topLeft = Offset.Zero,
                    size = Size(2.dp.toPx(), size.height),
                )
            }
            .padding(start = 12.dp),
        depth = depth + 1,
    )
}

@Composable
private fun BulletsView(block: Bullets, md: MdStyle, depth: Int) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(md.blockSpacing),
    ) {
        block.items.forEachIndexed { index, itemBlocks ->
            Row(modifier = Modifier.fillMaxWidth()) {
                val marker = if (block.ordered) "${block.start + index}." else if (depth % 2 == 0) "•" else "◦"
                // 列表符号是排版装饰，不参与选择复制（复制出来的正文保持源文的样子）。
                DisableSelection {
                    VaporText(
                        text = marker,
                        modifier = Modifier.widthIn(min = 20.dp),
                        style = md.body,
                        color = md.secondary,
                    )
                }
                Spacer(Modifier.width(6.dp))
                BlockColumn(
                    blocks = itemBlocks,
                    md = md,
                    modifier = Modifier.weight(1f),
                    depth = depth + 1,
                )
            }
        }
    }
}

/** 表格列宽（dp）：[widthDp] 是整张表宽度，[columnsDp] 是各列宽度。 */
internal data class TableColumns(val widthDp: Float, val columnsDp: List<Float>)

/**
 * 按内容自然宽度分列：
 * - 自然宽度放得下：铺满可用宽度，富余空间只分给还能伸展的列（受保护列保持自然宽度）；
 * - 自然宽度放不下、但各列下限还排得下：水位法压低可压缩的列（普通列下限是最小列宽，受保护列以自然宽度为下限）；
 * - 连各列下限都排不下：按自然宽度撑开并横向滚动（单列封顶：普通表格 available × 0.6，
 *   含受保护列的表格放宽到 available × 0.75，尽量让公式整行显示）。
 *
 * [protectedColumns] 标记哪些列不能挤压换行（见 [tableProtectedColumns]）。
 */
internal fun measureTableColumns(
    naturalsDp: List<Float>,
    availableDp: Float,
    minColumnDp: Float,
    protectedColumns: List<Boolean> = emptyList(),
): TableColumns {
    if (naturalsDp.isEmpty()) return TableColumns(availableDp, emptyList())
    val count = naturalsDp.size
    val safeMin = minColumnDp.coerceAtLeast(1f)
    val available = if (availableDp.isFinite() && availableDp > 0f) availableDp else safeMin * count
    val natural = naturalsDp.map { dp -> if (dp.isFinite()) dp.coerceAtLeast(safeMin) else safeMin }
    val protected = List(count) { index -> protectedColumns.getOrElse(index) { false } }
    // 受保护列（整列都是公式 / 行内代码等不能拆行的内容）以自然宽度为下限，不参与挤压换行。
    val minimums = natural.mapIndexed { index, value -> if (protected[index]) value else safeMin }
    val minTotal = minimums.sum()

    if (minTotal > available + 0.5f) {
        val anyProtected = protected.any { it }
        val share = if (anyProtected) TABLE_PROTECTED_SCROLL_COLUMN_SHARE else TABLE_SCROLL_COLUMN_SHARE
        val cap = maxOf(available * share, safeMin)
        val slack = if (anyProtected) TABLE_SCROLL_COLUMN_SLACK_DP else 0f
        val columns = natural.map { minOf(it + slack, cap) }
        return TableColumns(columns.sum(), columns)
    }

    val naturalTotal = natural.sum()
    if (naturalTotal <= available + 0.5f) {
        val leftover = (available - naturalTotal).coerceAtLeast(0f)
        val flex = natural.mapIndexed { index, value -> value - minimums[index] }
        val flexTotal = flex.sum()
        val columns = if (flexTotal > 0.01f) {
            natural.mapIndexed { index, width -> width + leftover * flex[index] / flexTotal }
        } else {
            // 全是不可伸展的列：余量均分，谁都不被压窄。
            natural.map { it + leftover / count }
        }
        return TableColumns(available, columns)
    }

    val budget = (available - minTotal).coerceAtLeast(0f)
    val flex = natural.mapIndexed { index, value -> value - minimums[index] }
    val level = waterLevel(flex, budget)
    val columns = flex.mapIndexed { index, value -> minimums[index] + minOf(value, level) }
    return TableColumns(columns.sum(), columns)
}

/** 水位法：找一个统一上限 level，使 Σ min(flex_i, level) == budget；短列全额保留，长列被压到同一上限。 */
private fun waterLevel(flex: List<Float>, budget: Float): Float {
    val sorted = flex.sorted()
    var remaining = budget
    var open = sorted.size
    for (value in sorted) {
        if (open <= 0) break
        if (value * open <= remaining + 0.0001f) {
            remaining -= value
            open -= 1
        } else {
            return (remaining / open).coerceAtLeast(0f)
        }
    }
    return 0f
}

/**
 * 每列的自然宽度（dp）：取该列所有单元格里最宽的一行，按字符单位估算后换算成 dp，
 * 加上左右内边距。估算只用于分列，不参与实际排版。
 */
internal fun tableColumnNaturals(grid: Grid, fontSizeDp: Float, paddingHorizontalDp: Float): List<Float> {
    val columns = grid.head.size
    if (columns <= 0) return emptyList()
    val units = FloatArray(columns) { 1f }
    fun record(cells: List<List<Piece>>) {
        for (index in 0 until minOf(columns, cells.size)) {
            units[index] = maxOf(units[index], tableCellUnits(cells[index]))
        }
    }
    record(grid.head)
    grid.rows.forEach { record(it) }
    val unitDp = fontSizeDp.coerceAtLeast(1f) * 0.5f
    return units.map { it * unitDp + paddingHorizontalDp * 2f }
}

/**
 * 标记哪些列需要保住自然宽度、不参与挤压换行：只看表体（表头是普通文字，可以正常换行），
 * 该列每个非空单元格都得是「原子」内容——行内公式 / 行内代码，或零汉字、带数学符号或算式的公式样文本，
 * 比如 `(A ∧ B) ∨ C`。这类内容被压窄后会在运算符中间断成两截，读起来像乱码，宁可整张表横向滚动。
 * 含汉字的句子哪怕夹着 ∧、∨ 也算普通文字（如「括号里全 ∧，所有变量都出现」），照常折行。
 */
internal fun tableProtectedColumns(grid: Grid): List<Boolean> {
    val columns = grid.head.size
    if (columns <= 0 || grid.rows.isEmpty()) return List(columns) { false }
    return List(columns) { index ->
        var sawBodyCell = false
        var allAtomic = true
        for (row in grid.rows) {
            val cell = row.getOrNull(index) ?: continue
            if (cell.isEmpty()) continue
            sawBodyCell = true
            if (!isAtomicTableCell(cell)) {
                allAtomic = false
                break
            }
        }
        sawBodyCell && allAtomic
    }
}

/** 单元格是否为不应拆行的「原子」内容：整格公式 / 代码，或零汉字且带数学符号、算式的文本。 */
internal fun isAtomicTableCell(pieces: List<Piece>): Boolean {
    if (pieces.isEmpty()) return false
    val plain = StringBuilder()
    var hasMathOrCode = false
    for (piece in pieces) {
        when (piece) {
            is Piece.Math -> hasMathOrCode = true
            is Piece.Word -> {
                if (piece.code && piece.text.isNotBlank()) hasMathOrCode = true
                plain.append(piece.text)
            }
        }
    }
    val text = plain.toString()
    if (text.isBlank()) return hasMathOrCode
    if (text.any { it.isCjkIdeograph() }) return false
    if (hasMathOrCode) return true
    return text.any { it in FORMULA_SYMBOLS || it in EXPRESSION_CHARS }
}

/** 汉字。全角括号、顿号等标点不算，免得「（A ∨ B）」这类纯符号公式被误判成普通句子。 */
private fun Char.isCjkIdeograph(): Boolean =
    this in '\u3400'..'\u4DBF' || this in '\u4E00'..'\u9FFF' || this in '\uF900'..'\uFAFF'

/** 单元格显示宽度（单位：普通 ASCII 字符为 1，汉字/全角标点 2，行内代码按等宽加余量并计两侧窄空格）。 */
internal fun tableCellUnits(pieces: List<Piece>): Float {
    var widest = 0f
    var current = 0f
    fun finishLine() {
        if (current > widest) widest = current
        current = 0f
    }
    for (piece in pieces) {
        when (piece) {
            is Piece.Word -> {
                val factor = if (piece.code) TABLE_CODE_WIDTH_FACTOR else 1f
                for (ch in piece.text) {
                    if (ch == '\n') finishLine() else current += tableCharUnits(ch) * factor
                }
                if (piece.code) current += TABLE_INLINE_CODE_PAD_UNITS
            }
            is Piece.Math -> {
                for (ch in piece.latex) {
                    if (ch == '\n') finishLine() else current += tableCharUnits(ch) * 1.05f
                }
            }
        }
    }
    finishLine()
    return widest.coerceAtLeast(1f)
}

private fun tableCharUnits(ch: Char): Float = when {
    ch == '\t' -> 4f
    ch.isWideGlyph() -> 2f
    else -> 1f
}

/** 纯文本的显示宽度（单位同 [tableCellUnits]），取最宽的一行。 */
internal fun tableDemandUnits(text: String): Float = tableCellUnits(listOf(Piece.Word(text)))

/** 汉字、假名、谚文与全角标点按双宽计。 */
private fun Char.isWideGlyph(): Boolean =
    this in '\u1100'..'\u115F' || this in '\u2E80'..'\uA4CF' || this in '\uAC00'..'\uD7A3' ||
        this in '\uF900'..'\uFAFF' || this in '\uFE30'..'\uFE4F' || this in '\uFF00'..'\uFF60' ||
        this in '\uFFE0'..'\uFFE6'

@Composable
private fun GridView(grid: Grid, md: MdStyle) {
    val cellFontDp = bodyFontSize(md.body) * TABLE_FONT_SCALE
    val naturals = remember(grid, cellFontDp) {
        tableColumnNaturals(grid, cellFontDp, TABLE_CELL_PADDING_H_DP)
    }
    val protectedColumns = remember(grid) { tableProtectedColumns(grid) }
    val scroll = rememberScrollState()
    val shape = VaporCorners.Soft
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val available = maxWidth.takeIf { it.value.isFinite() && it.value > 0f } ?: 320.dp
        val metrics = remember(naturals, protectedColumns, available) {
            measureTableColumns(naturals, available.value, TABLE_MIN_COLUMN_DP, protectedColumns)
        }
        // 外层负责横向滚动；表格本体用算好的总宽度定宽，宽表滑着看，不留半边空白。
        Box(modifier = Modifier.fillMaxWidth().horizontalScroll(scroll)) {
            Column(
                modifier = Modifier
                    .width(metrics.widthDp.dp)
                    .clip(shape)
                    .background(md.tableSurface)
                    .border(1.dp, md.border, shape),
            ) {
                TableRow(grid.head, grid.align, metrics.columnsDp, md, header = true)
                grid.rows.forEachIndexed { index, row ->
                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(md.divider))
                    TableRow(row, grid.align, metrics.columnsDp, md, header = false, striped = index % 2 == 1)
                }
            }
        }
    }
}

@Composable
private fun TableRow(
    cells: List<List<Piece>>,
    aligns: List<TextAlign>,
    columnWidths: List<Float>,
    md: MdStyle,
    header: Boolean,
    striped: Boolean = false,
) {
    val background = when {
        header -> md.tableHead
        striped -> md.tableStripe
        else -> Color.Transparent
    }
    Row(modifier = Modifier.fillMaxWidth().background(background)) {
        cells.forEachIndexed { index, pieces ->
            val align = aligns.getOrElse(index) { TextAlign.Start }
            val columnWidth = columnWidths.getOrElse(index) { 0f }
            InlineText(
                pieces = pieces,
                style = tableCellStyle(md.body, header).copy(textAlign = align),
                color = md.plateInk,
                md = md,
                modifier = Modifier
                    .width(columnWidth.dp)
                    .padding(horizontal = TABLE_CELL_PADDING_H_DP.dp, vertical = TABLE_CELL_PADDING_V_DP.dp),
            )
        }
    }
}

private const val INLINE_MATH_ID_PREFIX = "vapor-inline-math-"
private const val INLINE_MATH_SCALE = 1.06f
private const val INLINE_PAD_EM = 0.04f
private const val CJK_MATH_GAP_EM = 0.12f
private const val MIN_INLINE_FIT_SCALE = 0.78f
private const val MIN_DISPLAY_FIT_SCALE = 0.72f
private const val OVERFLOW_INLINE_SCALE = 0.92f

/** 行内代码：字号相对正文略收，底色内两侧各垫一个窄空格（thin space）当内边距。 */
private const val INLINE_CODE_FONT_SCALE = 0.86f
private const val INLINE_CODE_PAD = "\u2009"

/** 行内代码圆角底色的几何：胶囊高约 1.4 倍代码字号，四角 4dp 圆角，左右再各外扩 2dp 留白。 */
private const val INLINE_CODE_BOX_HEIGHT_RATIO = 1.4f
private const val INLINE_CODE_BASELINE_CENTER_EM = 0.32f
private val INLINE_CODE_CORNER_RADIUS = 4.dp
private val INLINE_CODE_BOX_PAD_X = 2.dp

/** Code block: 13sp mono at 1.55 line height (about 20sp), VaporUI 12dp corners. */
private const val CODE_LINE_HEIGHT_RATIO = 1.55f

/** 表格：单元格字号为正文 0.92 倍、1.45 倍紧凑行高；最小列宽 72dp，列太多时按自然宽度横向滚动。 */
private const val TABLE_FONT_SCALE = 0.92f
private const val TABLE_LINE_RATIO = 1.45f
private const val TABLE_MIN_COLUMN_DP = 72f
private const val TABLE_SCROLL_COLUMN_SHARE = 0.6f
/** 含受保护列（公式 / 代码）的表格横向滚动时，单列封顶放宽到可用宽度的 75%，尽量让公式整行显示。 */
private const val TABLE_PROTECTED_SCROLL_COLUMN_SHARE = 0.75f
/** 滚动模式下每列多留的一点余量：自然宽度按字符单位估算，给差半个字的列留出空间，避免末字被单独挤到下一行。 */
private const val TABLE_SCROLL_COLUMN_SLACK_DP = 6f
private const val TABLE_CELL_PADDING_H_DP = 10f
private const val TABLE_CELL_PADDING_V_DP = 8f
private const val TABLE_CODE_WIDTH_FACTOR = 1.15f
private const val TABLE_INLINE_CODE_PAD_UNITS = 0.8f
private const val TABLE_CORNER_DP = 12f

/** 公式常用运算符：没有汉字、带这些符号的单元格按公式看待（普通英文句子几乎不会出现）。 */
private const val FORMULA_SYMBOLS = "∧∨¬⊕→←↔⇒⇔∀∃∅∈∉⊂⊃⊆⊇∪∩≤≥≠≈≡±×÷√∞∑∏∫∂∇⊥⊤⊢⊨"

/** ASCII 算式符号（不含连字符，免得把 `state-of-the-art` 这类词判成公式）。 */
private const val EXPRESSION_CHARS = "=<>+*/^_%"