// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import androidx.compose.ui.text.style.TextAlign
import java.time.LocalDate
import studio.unl.vapor.markdown.MdBlock.Bullets
import studio.unl.vapor.markdown.MdBlock.Fence
import studio.unl.vapor.markdown.MdBlock.Formula
import studio.unl.vapor.markdown.MdBlock.Grid
import studio.unl.vapor.markdown.MdBlock.Heading
import studio.unl.vapor.markdown.MdBlock.Para
import studio.unl.vapor.markdown.MdBlock.Quote
import studio.unl.vapor.markdown.MdBlock.Title

/**
 * 完整 LaTeX 文档（`\documentclass … \begin{document} … \end{document}`）解析器。
 *
 * 聊天里模型常把整篇论文源码放进 ```latex 围栏；RaTeX 只排数学公式，整段送进去必然失败。
 * 这里把文档骨架翻译成现有 [MdBlock]（标题区、章节、段落、公式、列表、表格、代码块……），
 * 交给原有 Markdown 渲染管线；导言区只取 `\title` / `\author` / `\date`，其余命令不产生内容。
 *
 * 只有找到闭合的 `\begin{document}` … `\end{document}` 才返回结果，流式输出中途返回 null（调用方回退为源码）。
 */
internal object LatexDocumentParser {

    private val BEGIN_DOCUMENT = Regex("""\\begin\s*\{document\}""")
    private val END_DOCUMENT = Regex("""\\end\s*\{document\}""")

    fun parse(source: String, today: LocalDate = LocalDate.now()): List<MdBlock>? {
        // 绝大多数 ```math 围栏只是公式，先做一次廉价的短路判断。
        if (!source.contains("document")) return null
        val text = stripLatexComments(source.replace("\r\n", "\n").replace('\r', '\n'))
        val begin = BEGIN_DOCUMENT.find(text) ?: return null
        val end = END_DOCUMENT.find(text, begin.range.last + 1) ?: return null
        val preamble = text.substring(0, begin.range.first)
        val body = text.substring(begin.range.last + 1, end.range.first)

        val ctx = DocContext(today = formatChineseDate(today))
        ctx.title = inlineMetadata(preamble, "title", ctx)
        ctx.author = inlineMetadata(preamble, "author", ctx)
        val rawDate = commandArgument(preamble, "date")
        ctx.date = when {
            // 没写 \date 时 LaTeX 默认打印 \today；写空 \date{} 则不显示日期。
            rawDate == null -> listOf(Piece.Word(ctx.today))
            rawDate.isBlank() -> emptyList()
            else -> LatexInlineParser.parse(rawDate.trim(), InlineStyle(), ctx)
        }
        return BodyParser(body, ctx).parseAll()
    }

    private fun inlineMetadata(preamble: String, name: String, ctx: DocContext): List<Piece> {
        val raw = commandArgument(preamble, name) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return LatexInlineParser.parse(raw.trim(), InlineStyle(), ctx)
    }
}

private class DocContext(val today: String) {
    var title: List<Piece> = emptyList()
    var author: List<Piece> = emptyList()
    var date: List<Piece> = emptyList()
    val sectionCounters = IntArray(3)
}

private fun formatChineseDate(date: LocalDate): String =
    "${date.year}年${date.monthValue}月${date.dayOfMonth}日"

// ---------------------------------------------------------------- 注释与导言区

private val VERBATIM_BEGIN = Regex("""\\begin\s*\{(verbatim\*?|lstlisting|minted|alltt)\}""")
private val VERBATIM_END = Regex("""\\end\s*\{(verbatim\*?|lstlisting|minted|alltt)\}""")

/** 去掉 `%` 行注释；verbatim / lstlisting 等原样代码环境内部不处理。 */
private fun stripLatexComments(source: String): String {
    if (!source.contains('%')) return source
    val out = StringBuilder(source.length)
    var verbatim = false
    var lineStart = 0
    while (lineStart <= source.length) {
        var lineEnd = source.indexOf('\n', lineStart)
        if (lineEnd < 0) lineEnd = source.length
        val line = source.substring(lineStart, lineEnd)
        if (verbatim) {
            out.append(line)
            if (VERBATIM_END.containsMatchIn(line)) verbatim = false
        } else {
            val cleaned = stripLineComment(line)
            out.append(cleaned)
            if (VERBATIM_BEGIN.containsMatchIn(cleaned)) verbatim = true
        }
        if (lineEnd < source.length) out.append('\n')
        lineStart = lineEnd + 1
    }
    return out.toString()
}

private fun stripLineComment(line: String): String {
    var i = 0
    while (i < line.length) {
        val ch = line[i]
        if (ch == '\\') {
            i += 2
            continue
        }
        if (ch == '%') return line.substring(0, i)
        i += 1
    }
    return line
}

/** 在导言区里找一个命令的花括号参数（跳过可选参数），找不到返回 null。 */
private fun commandArgument(text: String, name: String): String? {
    val needle = "\\$name"
    var from = 0
    while (from < text.length) {
        val index = text.indexOf(needle, from)
        if (index < 0) return null
        if (isEscaped(text, index)) {
            from = index + 1
            continue
        }
        var cursor = index + needle.length
        val after = text.getOrNull(cursor)
        if (after != null && isAsciiLetter(after)) {
            from = cursor
            continue
        }
        cursor = skipSpaces(text, cursor)
        if (cursor < text.length && text[cursor] == '[') {
            val close = findClosingBracket(text, cursor)
            if (close > cursor) cursor = skipSpaces(text, close)
        }
        if (cursor < text.length && text[cursor] == '{') {
            val close = matchingBrace(text, cursor)
            if (close > cursor) return text.substring(cursor + 1, close - 1)
        }
        from = index + 1
    }
    return null
}

// ---------------------------------------------------------------- 块级解析

private val HEADING_COMMANDS = setOf("section", "subsection", "subsubsection", "paragraph", "subparagraph")

/** 没有参数、出现时直接吞掉的排版命令。 */
private val SKIP_NO_ARG_COMMANDS = setOf(
    "noindent", "indent", "centering", "raggedright", "raggedleft",
    "bigskip", "medskip", "smallskip", "vfill", "hfill", "strut",
    "newpage", "clearpage", "pagebreak", "nopagebreak", "enlargethispage",
    "tableofcontents", "listoffigures", "listoftables", "appendix",
    "frontmatter", "mainmatter", "backmatter", "sloppy", "fussy",
    "protect", "relax", "ignorespaces", "leavevmode",
)

/** 带参数、出现时连同参数一起吞掉的排版命令（定义、尺寸、间距、引用等，不产生正文）。 */
private val SKIP_ARG_COMMANDS = setOf(
    "vspace", "hspace", "setlength", "addtolength", "setcounter", "addtocounter",
    "newcommand", "renewcommand", "providecommand", "def", "let",
    "title", "author", "date",
    "bibliography", "bibliographystyle", "pagestyle", "thispagestyle",
    "graphicspath", "hypersetup", "documentclass", "usepackage",
    "include", "input", "includegraphics", "phantom", "hphantom", "vphantom",
    "addcontentsline", "rule", "raisebox", "label", "index", "linespread",
)

/** 段落扫描时遇到这些命令（花括号深度 0、非数学）就结束当前段落。 */
private val BLOCK_BOUNDARY_COMMANDS = setOf(
    "section", "subsection", "subsubsection", "paragraph", "subparagraph",
    "maketitle", "caption", "item",
    "newpage", "clearpage", "pagebreak", "tableofcontents", "appendix",
    "bibliography", "bibliographystyle",
)

/** RaTeX 实测可编译的数学环境；文档里其余公式环境会先改写成 aligned。 */
private val MATH_ENVS = setOf(
    "equation", "equation*", "align", "align*", "alignat", "alignat*",
    "gather", "gather*", "multline", "multline*", "flalign", "flalign*",
    "eqnarray", "eqnarray*", "displaymath", "math",
    "aligned", "split", "cases", "dcases", "rcases", "array",
    "matrix", "pmatrix", "bmatrix", "Bmatrix", "vmatrix", "Vmatrix", "smallmatrix",
)

private val TABLE_RULE_COMMANDS = setOf(
    "hline", "toprule", "midrule", "bottomrule", "addlinespace", "morecmidrules",
    "specialrule", "cline", "cdashline", "cmidrule", "hhline",
    "endhead", "endfirsthead", "endfoot", "endlastfoot",
    "rowcolor", "noalign",
)

/** 带内容参数的外壳命令：`\resizebox{\linewidth}{!}{ \begin{tabular}… }` 等，取最后一个花括号参数当正文块。 */
private val WRAP_CONTENT_COMMANDS = setOf("resizebox", "scalebox", "rotatebox")

/** `\begin{...}` 后先跟一个宽度参数（`\textwidth` 等）再跟列格式的表格环境。 */
private val TABULAR_WIDTH_ENVS = setOf("tabular*", "tabularx", "xltabular", "xltabular*")

/** 浮动体环境在 `\begin{...}` 后带可选位置参数 `[htbp]` 等。 */
private val FLOAT_ENVS = setOf("figure", "figure*", "table", "table*", "wrapfigure", "wrapfigure*")

private class CommandName(val name: String, val end: Int)

private class EnvToken(val name: String, val end: Int)

private class RawItem(val label: String?, val content: String)

private class BodyParser(private val text: String, private val ctx: DocContext) {

    private var pos = 0

    fun parseAll(): List<MdBlock> {
        val out = ArrayList<MdBlock>()
        while (pos < text.length) {
            skipWhitespace()
            if (pos >= text.length) break
            val before = pos
            nextBlock(out)
            if (pos == before) pos += 1
        }
        return out
    }

    private fun skipWhitespace() {
        while (pos < text.length) {
            val c = text[pos]
            if (c == ' ' || c == '\t' || c == '\n') pos += 1 else break
        }
    }

    private fun nextBlock(out: MutableList<MdBlock>) {
        val c = text[pos]
        when {
            c == '\\' -> backslashBlock(out)
            c == '$' && text.startsWith("$$", pos) -> dollarDisplayBlock(out)
            else -> paragraph(out)
        }
    }

    private fun dollarDisplayBlock(out: MutableList<MdBlock>) {
        val close = findUnescaped(text, "$$", pos + 2)
        if (close < 0) {
            pos += 2
            return
        }
        val raw = text.substring(pos, close + 2).trim()
        val latex = text.substring(pos + 2, close).trim()
        pos = close + 2
        if (latex.isNotEmpty()) out += Formula(latex, raw)
    }

    private fun backslashBlock(out: MutableList<MdBlock>) {
        if (text.startsWith("\\[", pos)) {
            val close = findUnescaped(text, "\\]", pos + 2)
            if (close > pos) {
                val raw = text.substring(pos, close + 2).trim()
                val latex = text.substring(pos + 2, close).trim()
                pos = close + 2
                if (latex.isNotEmpty()) out += Formula(latex, raw)
                return
            }
        }
        if (text.startsWith("\\\\", pos)) {
            pos = skipLineBreakSuffix(text, pos + 2)
            return
        }
        val cmd = readCommandName(text, pos)
        if (cmd == null) {
            paragraph(out)
            return
        }
        when {
            cmd.name == "maketitle" -> {
                pos = cmd.end
                if (ctx.title.isNotEmpty() || ctx.author.isNotEmpty() || ctx.date.isNotEmpty()) {
                    out += Title(ctx.title, ctx.author, ctx.date)
                }
            }
            cmd.name == "begin" -> environmentBlock(out)
            cmd.name == "end" -> pos = readEnvToken(text, pos)?.end ?: (cmd.end + 1)
            cmd.name in HEADING_COMMANDS -> parseHeading(cmd, out)
            cmd.name == "caption" -> parseCaption(cmd, out)
            cmd.name == "item" -> pos = skipOptionalLabel(text, cmd.end)
            cmd.name in WRAP_CONTENT_COMMANDS -> wrapContentBlock(cmd, out)
            cmd.name in SKIP_NO_ARG_COMMANDS -> pos = skipNoArgCommandSuffix(text, cmd.end)
            cmd.name in SKIP_ARG_COMMANDS -> pos = skipCommandSuffixArgs(text, cmd.end)
            else -> paragraph(out)
        }
    }

    /** `\resizebox{宽}{高}{正文}` / `\scalebox{倍率}{正文}`：跳过尺寸参数，把最后一个花括号参数当初级块组合递归排版。 */
    private fun wrapContentBlock(cmd: CommandName, out: MutableList<MdBlock>) {
        val group = lastBracedArg(text, cmd.end)
        if (group == null) {
            pos = cmd.end
            return
        }
        pos = group.second
        val inner = text.substring(group.first, group.second - 1)
        out += BodyParser(inner, ctx).parseAll()
    }

    private fun parseCaption(cmd: CommandName, out: MutableList<MdBlock>) {
        var cursor = cmd.end
        if (cursor < text.length && text[cursor] == '*') cursor += 1
        cursor = skipSpaces(text, cursor)
        if (cursor < text.length && text[cursor] == '[') {
            val close = findClosingBracket(text, cursor)
            if (close > cursor) cursor = skipSpaces(text, close)
        }
        if (cursor < text.length && text[cursor] == '{') {
            val close = matchingBrace(text, cursor)
            if (close > cursor) {
                val arg = text.substring(cursor + 1, close - 1).trim()
                pos = close
                val pieces = LatexInlineParser.parse(arg, InlineStyle(italic = true), ctx)
                if (pieces.isNotEmpty()) out += Para(pieces)
                return
            }
        }
        pos = cmd.end
    }

    private fun parseHeading(cmd: CommandName, out: MutableList<MdBlock>) {
        var cursor = cmd.end
        val starred = cursor < text.length && text[cursor] == '*'
        if (starred) cursor += 1
        cursor = skipSpaces(text, cursor)
        if (cursor < text.length && text[cursor] == '[') {
            val close = findClosingBracket(text, cursor)
            if (close > cursor) cursor = skipSpaces(text, close)
        }
        if (cursor >= text.length || text[cursor] != '{') {
            pos = cmd.end
            return
        }
        val close = matchingBrace(text, cursor)
        if (close <= cursor) {
            pos = cmd.end
            return
        }
        val rawTitle = text.substring(cursor + 1, close - 1).trim()
        pos = close
        val level = when (cmd.name) {
            "section" -> 1
            "subsection" -> 2
            "subsubsection" -> 3
            "paragraph" -> 4
            else -> 5
        }
        val pieces = ArrayList<Piece>()
        if (!starred && level <= 3) {
            val counters = ctx.sectionCounters
            counters[level - 1] += 1
            for (k in level until counters.size) counters[k] = 0
            val number = (0 until level).joinToString(".") { counters[it].toString() }
            pieces += Piece.Word("$number  ")
        }
        pieces += LatexInlineParser.parse(rawTitle, InlineStyle(), ctx)
        if (pieces.isNotEmpty()) out += Heading(level, pieces)
    }

    private fun environmentBlock(out: MutableList<MdBlock>) {
        val start = pos
        val head = readEnvToken(text, pos)
        if (head == null) {
            pos += 1
            return
        }
        val env = head.name
        val endIndex = findEnvEnd(text, head.end, env)
        if (endIndex < 0) {
            pos = head.end
            return
        }
        val afterEnd = readEnvToken(text, endIndex)?.end ?: (endIndex + 1)
        val contentStart = head.end
        val contentEnd = endIndex
        pos = afterEnd

        if (env in MATH_ENVS) {
            val source = text.substring(start, afterEnd).trim()
            val latex = mathEnvironmentSource(env, text.substring(contentStart, contentEnd))
            if (latex.isNotBlank()) out += Formula(latex, source)
            return
        }
        when (env) {
            "itemize", "enumerate", "description" -> {
                val headerEnd = skipListHeader(contentStart)
                parseList(env, text.substring(headerEnd, contentEnd))?.let { out += it }
            }
            "thebibliography" -> {
                val headerEnd = skipBracedAt(text, skipSpaces(text, contentStart))
                parseBibliography(text.substring(headerEnd, contentEnd))?.let { out += it }
            }
            "abstract", "quote", "quotation" -> {
                val blocks = BodyParser(text.substring(contentStart, contentEnd), ctx).parseAll()
                if (blocks.isNotEmpty()) out += Quote(blocks)
            }
            "verbatim", "verbatim*", "lstlisting", "alltt" -> {
                out += Fence("", text.substring(contentStart, contentEnd).trim('\n'))
            }
            "minted" -> {
                val argStart = skipSpaces(text, contentStart)
                val argEnd = skipBracedAt(text, argStart)
                val lang = if (argEnd > argStart) text.substring(argStart + 1, argEnd - 1).trim() else ""
                out += Fence(lang, text.substring(argEnd, contentEnd).trim('\n'))
            }
            "tabular", "tabular*", "tabularx", "xltabular", "xltabular*",
            "longtable", "longtable*", "supertabular" -> parseTabular(env, contentStart, contentEnd)?.let { out += it }
            "minipage" -> {
                val headerEnd = skipBracedAt(text, skipSpaces(text, contentStart))
                out += BodyParser(text.substring(headerEnd, contentEnd), ctx).parseAll()
            }
            else -> {
                // center / flushleft / figure / table / theorem 等：去掉环境外壳，内部照常排版。
                val innerStart = if (env in FLOAT_ENVS) skipOptionalBracketArgs(text, contentStart) else contentStart
                out += BodyParser(text.substring(innerStart, contentEnd), ctx).parseAll()
            }
        }
    }

    private fun skipListHeader(from: Int): Int {
        var cursor = skipSpaces(text, from)
        if (cursor < text.length && text[cursor] == '[') {
            val close = findClosingBracket(text, cursor)
            if (close > cursor) cursor = skipSpaces(text, close)
        }
        return cursor
    }

    private fun parseList(env: String, inner: String): MdBlock? {
        val items = splitCommandItems(inner, "item")
        if (items.isEmpty()) return null
        val blocks = ArrayList<List<MdBlock>>(items.size)
        for (item in items) {
            val itemBlocks = ArrayList(BodyParser(item.content, ctx).parseAll())
            val label = item.label?.trim().orEmpty()
            if (label.isNotEmpty()) {
                val labelPieces = LatexInlineParser.parse(label, InlineStyle(bold = true), ctx)
                val first = itemBlocks.firstOrNull()
                if (first is Para) {
                    itemBlocks[0] = Para(labelPieces + Piece.Word("  ") + first.pieces)
                } else if (labelPieces.isNotEmpty()) {
                    itemBlocks.add(0, Para(labelPieces))
                }
            }
            blocks += itemBlocks
        }
        return Bullets(env == "enumerate", 1, blocks)
    }

    private fun parseBibliography(inner: String): MdBlock? {
        val items = splitCommandItems(inner, "bibitem")
        if (items.isEmpty()) return null
        val newblock = Regex("""\\newblock\b""")
        val blocks = items.map { item ->
            val content = item.content.replace(newblock, " ").trim()
            BodyParser(content, ctx).parseAll()
        }
        return Bullets(ordered = true, start = 1, items = blocks)
    }

    private fun splitCommandItems(source: String, command: String): List<RawItem> {
        val marks = ArrayList<Int>()
        var brace = 0
        var env = 0
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            if (c == '\\') {
                if (i + 1 >= n) {
                    i += 1
                    continue
                }
                val next = source[i + 1]
                if (next == '\\') {
                    i += 2
                    continue
                }
                if (!isAsciiLetter(next)) {
                    i += 2
                    continue
                }
                var j = i + 1
                while (j < n && isAsciiLetter(source[j])) j += 1
                val name = source.substring(i + 1, j)
                if (name == "begin" || name == "end") {
                    val token = readEnvToken(source, i)
                    if (name == "begin") env += 1 else if (env > 0) env -= 1
                    i = token?.end ?: j
                    continue
                }
                if (name == command && brace == 0 && env == 0) marks += i
                i = j
                continue
            }
            if (c == '{') brace += 1
            else if (c == '}') {
                if (brace > 0) brace -= 1
            }
            i += 1
        }
        if (marks.isEmpty()) return emptyList()
        val items = ArrayList<RawItem>(marks.size)
        for (index in marks.indices) {
            val mark = marks[index]
            var cursor = mark + 1 + command.length
            val segEnd = if (index + 1 < marks.size) marks[index + 1] else n
            cursor = minOf(skipSpaces(source, cursor), segEnd)
            var label: String? = null
            if (cursor < segEnd && source[cursor] == '[') {
                val close = findClosingBracket(source, cursor)
                if (close > cursor && close <= segEnd) {
                    label = source.substring(cursor + 1, close - 1)
                    cursor = close
                }
            }
            if (command == "bibitem") {
                cursor = minOf(skipSpaces(source, cursor), segEnd)
                if (cursor < segEnd && source[cursor] == '{') {
                    val close = matchingBrace(source, cursor)
                    if (close > cursor && close <= segEnd) cursor = close
                }
            }
            items += RawItem(label, source.substring(cursor, segEnd).trim())
        }
        return items
    }

    // ------------------------------------------------------------ 表格

    private fun parseTabular(env: String, contentStart: Int, contentEnd: Int): List<MdBlock>? {
        var cursor = skipSpaces(text, contentStart)
        if (cursor < text.length && text[cursor] == '[') {
            val close = findClosingBracket(text, cursor)
            if (close > cursor) cursor = skipSpaces(text, close)
        }
        if (env in TABULAR_WIDTH_ENVS) {
            cursor = skipSpaces(text, skipBracedAt(text, cursor))
            if (cursor < text.length && text[cursor] == '[') {
                val close = findClosingBracket(text, cursor)
                if (close > cursor) cursor = skipSpaces(text, close)
            }
        }
        if (cursor >= text.length || text[cursor] != '{') return null
        val specEnd = matchingBrace(text, cursor)
        if (specEnd <= cursor) return null
        val spec = text.substring(cursor + 1, specEnd - 1)
        val rawBody = text.substring(specEnd, contentEnd)
        val (captions, body) = extractTableCaptions(rawBody)
        val rows = splitTableRows(body).map { expandTableSpans(it) }
        if (rows.isEmpty()) return null
        val columnAlign = parseColumnSpec(spec)
        val columns = maxOf(rows.maxOf { it.size }, columnAlign.size)
        if (columns <= 0) return null
        val aligns = List(columns) { index -> columnAlign.getOrElse(index) { TextAlign.Start } }
        val parsed: List<List<List<Piece>>> = rows.map { row ->
            List(columns) { index ->
                val cell = row.getOrElse(index) { "" }.trim()
                if (cell.isEmpty()) emptyList() else LatexInlineParser.parse(cell, InlineStyle(), ctx)
            }
        }
        val blocks = ArrayList<MdBlock>()
        for (caption in captions) {
            val pieces = LatexInlineParser.parse(caption, InlineStyle(italic = true), ctx)
            if (pieces.isNotEmpty()) blocks += Para(pieces)
        }
        blocks += Grid(aligns, parsed.first(), parsed.drop(1))
        return blocks
    }

    /**
     * 长表（`longtable` / `xltabular`）或直接写在 tabular 壳里的 `\caption{...}` 抽出来，
     * 返回（标题列表, 去掉标题后的表体），由调用方排成斜体说明段放在表格前面。
     */
    private fun extractTableCaptions(body: String): Pair<List<String>, String> {
        if (!body.contains("\\caption")) return emptyList<String>() to body
        val captions = ArrayList<String>()
        val rest = StringBuilder(body.length)
        var i = 0
        val n = body.length
        while (i < n) {
            val idx = body.indexOf("\\caption", i)
            if (idx < 0) {
                rest.append(body, i, n)
                break
            }
            if (isEscaped(body, idx)) {
                rest.append(body, i, idx + 1)
                i = idx + 1
                continue
            }
            var cursor = idx + "\\caption".length
            if (cursor < n && isAsciiLetter(body[cursor])) {
                rest.append(body, i, idx + 1)
                i = idx + 1
                continue
            }
            if (cursor < n && body[cursor] == '*') cursor += 1
            cursor = skipSpaces(body, cursor)
            if (cursor < n && body[cursor] == '[') {
                val close = findClosingBracket(body, cursor)
                if (close > cursor) cursor = skipSpaces(body, close)
            }
            if (cursor < n && body[cursor] == '{') {
                val close = matchingBrace(body, cursor)
                if (close > cursor) {
                    val caption = body.substring(cursor + 1, close - 1).trim()
                    if (caption.isNotEmpty()) captions += caption
                    rest.append(body, i, idx)
                    i = close
                    continue
                }
            }
            rest.append(body, i, idx + 1)
            i = idx + 1
        }
        return captions to rest.toString()
    }

    /** `\multicolumn{n}{align}{text}` 展开成 n 个单元格（首格文字、其余留空），避免后面的列整体左移。 */
    private fun expandTableSpans(row: List<String>): List<String> {
        val out = ArrayList<String>(row.size)
        for (cell in row) {
            val span = multicolumnCell(cell)
            if (span == null) {
                out += cell
            } else {
                val (cols, content) = span
                out += content
                repeat(cols - 1) { out += "" }
            }
        }
        return out
    }

    private fun multicolumnCell(raw: String): Pair<Int, String>? {
        val cell = raw.trim()
        val command = "\\multicolumn"
        if (!cell.startsWith(command)) return null
        var cursor = command.length
        if (cursor < cell.length && isAsciiLetter(cell[cursor])) return null
        cursor = skipSpaces(cell, cursor)
        if (cursor >= cell.length || cell[cursor] != '{') return null
        val firstEnd = matchingBrace(cell, cursor)
        if (firstEnd <= cursor) return null
        val cols = cell.substring(cursor + 1, firstEnd - 1).trim().toIntOrNull()?.coerceIn(1, 32) ?: 1
        cursor = skipSpaces(cell, firstEnd)
        // 第二组参数是列对齐（c / l / r / @{...}），跳过；剩下的是单元格文字。
        if (cursor < cell.length && cell[cursor] == '{') {
            val secondEnd = matchingBrace(cell, cursor)
            if (secondEnd > cursor) cursor = skipSpaces(cell, secondEnd)
        }
        var content = cell.substring(cursor).trim()
        if (content.startsWith("{")) {
            val close = matchingBrace(content, 0)
            if (close == content.length) content = content.substring(1, content.length - 1).trim()
        }
        return cols to content
    }

    private fun splitTableRows(body: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        val cells = ArrayList<String>()
        val cur = StringBuilder()
        var brace = 0
        var inMath = false
        var i = 0
        val n = body.length

        fun pushCell() {
            cells.add(cur.toString())
            cur.setLength(0)
        }
        fun pushRow() {
            pushCell()
            if (cells.any { it.isNotBlank() }) rows.add(ArrayList(cells))
            cells.clear()
        }

        while (i < n) {
            val c = body[i]
            if (c == '\\') {
                if (i + 1 < n && body[i + 1] == '\\') {
                    if (brace == 0 && !inMath) {
                        pushRow()
                        var j = i + 2
                        if (j < n && body[j] == '*') j += 1
                        val sp = skipSpaces(body, j)
                        if (sp < n && body[sp] == '[') {
                            val close = findClosingBracket(body, sp)
                            if (close > sp) j = close
                        }
                        i = j
                    } else {
                        // \makecell{a\\b}、\shortstack 这类花括号（或公式）里的换行属于单元格内容。
                        cur.append("\\\\")
                        i += 2
                    }
                    continue
                }
                if (i + 1 < n && isAsciiLetter(body[i + 1])) {
                    var j = i + 1
                    while (j < n && isAsciiLetter(body[j])) j += 1
                    val name = body.substring(i + 1, j)
                    if (brace == 0 && name in TABLE_RULE_COMMANDS) {
                        i = skipCommandSuffixArgs(body, j)
                        continue
                    }
                    if (name == "begin" || name == "end") {
                        val tokenEnd = readEnvToken(body, i)?.end ?: j
                        cur.append(body, i, tokenEnd)
                        i = tokenEnd
                        continue
                    }
                    cur.append('\\').append(name)
                    i = j
                    continue
                }
                // 转义字符（\&、\$、\%、\{、\} 等）整对保留，交给行内解析，不能当列分隔符或改动花括号深度。
                val end = minOf(i + 2, n)
                cur.append(body, i, end)
                i = end
                continue
            }
            if (c == '$') {
                inMath = !inMath
                cur.append(c)
                i += 1
                continue
            }
            if (c == '{') {
                brace += 1
                cur.append(c)
                i += 1
                continue
            }
            if (c == '}') {
                if (brace > 0) brace -= 1
                cur.append(c)
                i += 1
                continue
            }
            if (c == '&' && brace == 0 && !inMath) {
                pushCell()
                i += 1
                continue
            }
            cur.append(c)
            i += 1
        }
        pushRow()
        return rows
    }

    // ------------------------------------------------------------ 段落

    private fun paragraph(out: MutableList<MdBlock>) {
        val start = pos
        val end = paragraphEnd(start)
        if (end <= start) {
            pos += 1
            return
        }
        val raw = text.substring(start, end).trim()
        pos = end
        if (raw.isEmpty()) return
        val pieces = LatexInlineParser.parse(raw, InlineStyle(), ctx)
        if (pieces.isNotEmpty()) out += Para(pieces)
    }

    private fun paragraphEnd(start: Int): Int {
        var i = start
        var braceDepth = 0
        var dollar = false
        var parenMath = false
        while (i < text.length) {
            val c = text[i]
            if (c == '$') {
                if (text.startsWith("$$", i)) return i
                dollar = !dollar
                i += 1
                continue
            }
            if (c == '\\') {
                if (i + 1 >= text.length) {
                    i += 1
                    continue
                }
                val next = text[i + 1]
                if (next == '\\') {
                    i += 2
                    continue
                }
                if (next == '(') {
                    parenMath = true
                    i += 2
                    continue
                }
                if (next == ')') {
                    parenMath = false
                    i += 2
                    continue
                }
                if (next == '[') {
                    if (!dollar && !parenMath && braceDepth == 0) return i
                    i += 2
                    continue
                }
                if (next == ']') {
                    i += 2
                    continue
                }
                if (!isAsciiLetter(next)) {
                    i += 2
                    continue
                }
                var j = i + 1
                while (j < text.length && isAsciiLetter(text[j])) j += 1
                val name = text.substring(i + 1, j)
                if (dollar || parenMath) {
                    i = j
                    continue
                }
                if (braceDepth == 0 && name in BLOCK_BOUNDARY_COMMANDS) return i
                if (braceDepth == 0 && (name == "begin" || name == "end")) return i
                i = j
                continue
            }
            if (c == '{') {
                braceDepth += 1
                i += 1
                continue
            }
            if (c == '}') {
                if (braceDepth > 0) braceDepth -= 1
                i += 1
                continue
            }
            if (c == '\n') {
                var k = i + 1
                while (k < text.length && (text[k] == ' ' || text[k] == '\t')) k += 1
                if (k < text.length && text[k] == '\n') return i
                i += 1
                continue
            }
            i += 1
        }
        return text.length
    }
}

// ---------------------------------------------------------------- 通用小工具

private fun isAsciiLetter(ch: Char): Boolean = ch in 'a'..'z' || ch in 'A'..'Z'

private fun skipSpaces(text: String, from: Int): Int {
    var i = from
    while (i < text.length && (text[i] == ' ' || text[i] == '\t' || text[i] == '\n')) i += 1
    return i
}

/** 行内命令与参数之间只允许空白跨一个换行，空行视为段落结束，不再向后吞参数。 */
private fun skipArgSpaces(text: String, from: Int): Int {
    var i = from
    var newlines = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '\n') {
            newlines += 1
            if (newlines >= 2) break
            i += 1
            continue
        }
        if (c == ' ' || c == '\t') {
            i += 1
            continue
        }
        break
    }
    return i
}

/** `open` 处是 `{` 时返回配对 `}` 之后的下标，否则 -1。 */
private fun matchingBrace(text: String, open: Int): Int {
    if (open >= text.length || text[open] != '{') return -1
    var depth = 0
    var i = open
    while (i < text.length) {
        val c = text[i]
        if (c == '\\') {
            i += 2
            continue
        }
        if (c == '{') {
            depth += 1
        } else if (c == '}') {
            depth -= 1
            if (depth == 0) return i + 1
        }
        i += 1
    }
    return -1
}

/** `open` 处是 `[` 时返回配对 `]` 之后的下标，否则 -1。 */
private fun findClosingBracket(text: String, open: Int): Int {
    if (open >= text.length || text[open] != '[') return -1
    var depth = 0
    var i = open
    while (i < text.length) {
        val c = text[i]
        if (c == '\\') {
            i += 2
            continue
        }
        if (c == '[') depth += 1
        if (c == ']') {
            depth -= 1
            if (depth == 0) return i + 1
        }
        i += 1
    }
    return -1
}

private fun skipBracedAt(text: String, index: Int): Int {
    if (index >= text.length || text[index] != '{') return index
    val close = matchingBrace(text, index)
    return if (close > index) close else index
}

private fun readCommandName(text: String, index: Int): CommandName? {
    if (index >= text.length || text[index] != '\\') return null
    var i = index + 1
    if (i >= text.length || !isAsciiLetter(text[i])) return null
    val start = i
    while (i < text.length && isAsciiLetter(text[i])) i += 1
    return CommandName(text.substring(start, i), i)
}

private fun readEnvToken(text: String, index: Int): EnvToken? {
    val isBegin = text.startsWith("\\begin", index)
    val isEnd = !isBegin && text.startsWith("\\end", index)
    if (!isBegin && !isEnd) return null
    var cursor = index + if (isBegin) 6 else 4
    cursor = skipSpaces(text, cursor)
    if (cursor >= text.length || text[cursor] != '{') return null
    val close = text.indexOf('}', cursor + 1)
    if (close < 0) return null
    val name = text.substring(cursor + 1, close).trim()
    if (name.isEmpty() || name.any { it.isWhitespace() }) return null
    return EnvToken(name, close + 1)
}

/** 从 `from` 起找与 `\begin{env}` 配对的 `\end{env}` 起始下标；找不到返回 -1。 */
private fun findEnvEnd(text: String, from: Int, env: String): Int {
    var depth = 1
    var cursor = from
    while (cursor < text.length) {
        val nextBegin = text.indexOf("\\begin", cursor)
        val nextEnd = text.indexOf("\\end", cursor)
        val next = when {
            nextBegin < 0 -> nextEnd
            nextEnd < 0 -> nextBegin
            else -> minOf(nextBegin, nextEnd)
        }
        if (next < 0) return -1
        val token = readEnvToken(text, next)
        if (token == null) {
            cursor = next + 1
            continue
        }
        if (token.name == env) {
            if (text.startsWith("\\begin", next)) {
                depth += 1
            } else {
                depth -= 1
                if (depth == 0) return next
            }
        }
        cursor = token.end
    }
    return -1
}

private fun skipLineBreakSuffix(text: String, from: Int): Int {
    var cursor = from
    if (cursor < text.length && text[cursor] == '*') cursor += 1
    val sp = skipSpaces(text, cursor)
    if (sp < text.length && text[sp] == '[') {
        val close = findClosingBracket(text, sp)
        if (close > sp) return close
    }
    return cursor
}

private fun skipNoArgCommandSuffix(text: String, from: Int): Int {
    var cursor = from
    if (cursor < text.length && text[cursor] == '*') cursor += 1
    val sp = skipSpaces(text, cursor)
    if (sp < text.length && text[sp] == '[') {
        val close = findClosingBracket(text, sp)
        if (close > sp) return close
    }
    return cursor
}

private fun skipOptionalBracketArgs(text: String, from: Int): Int {
    var cursor = skipArgSpaces(text, from)
    while (cursor < text.length && text[cursor] == '[') {
        val close = findClosingBracket(text, cursor)
        if (close <= cursor) break
        cursor = skipArgSpaces(text, close)
    }
    return cursor
}

/** 跳过命令名之后的 `*`、可选 `[...]` 与连续若干个 `{...}` 参数。 */
private fun skipCommandSuffixArgs(text: String, from: Int): Int {
    var cursor = skipSpaces(text, from)
    if (cursor < text.length && text[cursor] == '*') cursor = skipSpaces(text, cursor + 1)
    while (cursor < text.length) {
        when (text[cursor]) {
            '[' -> {
                val close = findClosingBracket(text, cursor)
                if (close <= cursor) return cursor
                cursor = skipSpaces(text, close)
            }
            '(' -> {
                // \cmidrule(lr){2-3} 这类圆括号修饰参数。
                val close = findClosingParen(text, cursor)
                if (close <= cursor) return cursor
                cursor = skipSpaces(text, close)
            }
            '{' -> {
                val close = matchingBrace(text, cursor)
                if (close <= cursor) return cursor
                cursor = skipSpaces(text, close)
            }
            else -> return cursor
        }
    }
    return cursor
}

/** 跳过 `\item` 后面的可选标签 `[...]`。 */
private fun skipOptionalLabel(text: String, from: Int): Int {
    var cursor = skipSpaces(text, from)
    if (cursor < text.length && text[cursor] == '[') {
        val close = findClosingBracket(text, cursor)
        if (close > cursor) return close
    }
    return cursor
}

/** `open` 处是 `(` 时返回配对 `)` 之后的下标，否则 -1。 */
private fun findClosingParen(text: String, open: Int): Int {
    if (open >= text.length || text[open] != '(') return -1
    var depth = 0
    var i = open
    while (i < text.length) {
        val c = text[i]
        if (c == '\\') {
            i += 2
            continue
        }
        if (c == '(') depth += 1
        if (c == ')') {
            depth -= 1
            if (depth == 0) return i + 1
        }
        i += 1
    }
    return -1
}

/**
 * 跳过命令后的可选参数（`*`、`[...]`、`(...)`）与若干花括号参数，
 * 返回最后一个 `{...}` 参数的（内容起点, 结束下标后一位）；没有花括号参数返回 null。
 */
private fun lastBracedArg(text: String, from: Int): Pair<Int, Int>? {
    var cursor = skipSpaces(text, from)
    if (cursor < text.length && text[cursor] == '*') cursor = skipSpaces(text, cursor + 1)
    var result: Pair<Int, Int>? = null
    while (cursor < text.length) {
        val c = text[cursor]
        if (c == '[') {
            val close = findClosingBracket(text, cursor)
            if (close <= cursor) return result
            cursor = skipSpaces(text, close)
        } else if (c == '(') {
            val close = findClosingParen(text, cursor)
            if (close <= cursor) return result
            cursor = skipSpaces(text, close)
        } else if (c == '{') {
            val close = matchingBrace(text, cursor)
            if (close <= cursor) return result
            result = (cursor + 1) to close
            cursor = skipSpaces(text, close)
        } else {
            return result
        }
    }
    return result
}

private fun mathEnvironmentSource(env: String, body: String): String {
    val inner = body.trim()
    return when (env) {
        "displaymath", "math" -> inner
        "multline", "multline*", "flalign", "flalign*" ->
            "\\begin{aligned}\n$inner\n\\end{aligned}"
        "eqnarray", "eqnarray*" -> {
            val fixed = inner
                .replace(Regex("""&\s*=\s*&"""), "&=")
                .replace(Regex("""&\s*<\s*&"""), "&<")
                .replace(Regex("""&\s*>\s*&"""), "&>")
            "\\begin{aligned}\n$fixed\n\\end{aligned}"
        }
        else -> "\\begin{$env}\n$inner\n\\end{$env}"
    }
}

private fun parseColumnSpec(spec: String): List<TextAlign> {
    val result = ArrayList<TextAlign>()
    var i = 0
    while (i < spec.length) {
        when (spec[i]) {
            'l' -> {
                result += TextAlign.Start
                i += 1
            }
            'c' -> {
                result += TextAlign.Center
                i += 1
            }
            'r' -> {
                result += TextAlign.End
                i += 1
            }
            'X', 'Y' -> {
                result += TextAlign.Start
                i += 1
            }
            'p', 'm', 'b' -> {
                result += TextAlign.Start
                val next = skipSpaces(spec, i + 1)
                i = if (next < spec.length && spec[next] == '{') {
                    val close = matchingBrace(spec, next)
                    if (close > next) close else next + 1
                } else {
                    next
                }
            }
            '*', '>', '<', '@', '!' -> {
                val next = skipSpaces(spec, i + 1)
                i = if (next < spec.length && spec[next] == '{') {
                    val close = matchingBrace(spec, next)
                    if (close > next) close else next + 1
                } else {
                    next
                }
            }
            else -> i += 1
        }
    }
    return result
}

// ---------------------------------------------------------------- 行内解析

private fun isCjkChar(ch: Char): Boolean =
    ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' || ch in '\u3000'..'\u303F' || ch in '\uFF00'..'\uFFEF'

private fun lastVisibleChar(buf: StringBuilder, out: List<Piece>): Char? {
    if (buf.isNotEmpty()) return buf[buf.length - 1]
    for (index in out.indices.reversed()) {
        when (val piece = out[index]) {
            is Piece.Word -> if (piece.text.isNotEmpty()) return piece.text.last()
            is Piece.Math -> return 'x'
        }
    }
    return null
}

private fun findDollarClose(text: String, start: Int): Int {
    var j = start + 1
    while (j < text.length) {
        val ch = text[j]
        if (ch == '\\') {
            j += 2
            continue
        }
        if (ch == '$') return j
        j += 1
    }
    return -1
}

private fun mergeWords(pieces: List<Piece>): List<Piece> {
    if (pieces.size <= 1) return pieces
    val merged = ArrayList<Piece>(pieces.size)
    for (piece in pieces) {
        val last = merged.lastOrNull()
        if (piece is Piece.Word && last is Piece.Word &&
            piece.bold == last.bold && piece.italic == last.italic &&
            piece.strike == last.strike && piece.code == last.code && piece.href == last.href
        ) {
            merged[merged.size - 1] = last.copy(text = last.text + piece.text)
        } else {
            merged += piece
        }
    }
    return merged
}

/**
 * 行内 LaTeX → [Piece]：`$...$` / `\(...\)` 公式，`\textbf` 等样式命令，`\href` / `\url`，
 * 常见符号命令与转义字符；未知命令只保留它的最后一个花括号参数（没有参数就丢弃命令名）。
 */
private object LatexInlineParser {

    fun parse(source: String, style: InlineStyle, ctx: DocContext): List<Piece> {
        val out = ArrayList<Piece>()
        val buf = StringBuilder()

        fun flush() {
            if (buf.isEmpty()) return
            out += Piece.Word(
                text = buf.toString(),
                bold = style.bold,
                italic = style.italic,
                strike = style.strike,
                code = style.code,
                href = style.href,
            )
            buf.setLength(0)
        }

        fun groupAt(start: Int): Pair<String, Int>? {
            val open = skipArgSpaces(source, start)
            if (open >= source.length || source[open] != '{') return null
            val close = matchingBrace(source, open)
            if (close <= open) return null
            return source.substring(open + 1, close - 1) to close
        }

        fun appendNested(text: String, nextStyle: InlineStyle) {
            flush()
            out += parse(text, nextStyle, ctx)
        }

        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]

            if (c == '$') {
                val close = findDollarClose(source, i)
                if (close > i) {
                    flush()
                    val inner = source.substring(i + 1, close).trim()
                    if (inner.isNotEmpty()) out += Piece.Math(inner, source.substring(i, close + 1))
                    i = close + 1
                } else {
                    buf.append(c)
                    i += 1
                }
                continue
            }

            if (c == '~') {
                buf.append('\u00A0')
                i += 1
                continue
            }
            if (c == '{' || c == '}') {
                i += 1
                continue
            }
            if (c == '`' && i + 1 < n && source[i + 1] == '`') {
                buf.append('“')
                i += 2
                continue
            }
            if (c == '\'' && i + 1 < n && source[i + 1] == '\'') {
                buf.append('”')
                i += 2
                continue
            }

            if (c == ' ' || c == '\t' || c == '\n') {
                var j = i
                while (j < n && (source[j] == ' ' || source[j] == '\t' || source[j] == '\n')) j += 1
                val prev = lastVisibleChar(buf, out)
                val next = source.getOrNull(j)
                // 中文之间的换行不保留成空格，英文按普通空白折叠成一个空格。
                if (prev != null && next != null && !(isCjkChar(prev) && isCjkChar(next))) {
                    buf.append(' ')
                }
                i = j
                continue
            }

            if (c != '\\') {
                buf.append(c)
                i += 1
                continue
            }

            if (i + 1 >= n) {
                buf.append('\\')
                i += 1
                continue
            }
            val next = source[i + 1]

            if (next == '(' || next == '[') {
                val closer = if (next == '(') "\\)" else "\\]"
                val close = findUnescaped(source, closer, i + 2)
                if (close > i) {
                    flush()
                    val inner = source.substring(i + 2, close).trim()
                    if (inner.isNotEmpty()) out += Piece.Math(inner, source.substring(i, close + 2))
                    i = close + 2
                    continue
                }
            }
            if (next == '\\') {
                while (buf.isNotEmpty() && (buf[buf.length - 1] == ' ' || buf[buf.length - 1] == '\t')) {
                    buf.setLength(buf.length - 1)
                }
                flush()
                buf.append('\n')
                // 换行命令后的空白不保留（`\makecell{甲 \\ 乙}` 排成两行，而不是第二行带缩进空格）。
                i = skipSpaces(source, skipLineBreakSuffix(source, i + 2))
                continue
            }
            if (!isAsciiLetter(next)) {
                when (next) {
                    ' ', ';', ':' -> buf.append(' ')
                    '%', '&', '_', '#', '$', '{', '}' -> buf.append(next)
                    ',', '!', '-', '@' -> Unit
                    else -> {
                        buf.append('\\')
                        i += 1
                        continue
                    }
                }
                i += 2
                continue
            }

            var j = i + 1
            while (j < n && isAsciiLetter(source[j])) j += 1
            val name = source.substring(i + 1, j)
            i = j

            when (name) {
                "textbf", "bf", "mathbf", "bm", "boldsymbol" -> {
                    val group = groupAt(i)
                    if (group != null) {
                        appendNested(group.first, style.copy(bold = true))
                        i = group.second
                    }
                }
                "textit", "emph", "textsl", "it", "mathit" -> {
                    val group = groupAt(i)
                    if (group != null) {
                        appendNested(group.first, style.copy(italic = true))
                        i = group.second
                    }
                }
                "texttt", "mathtt" -> {
                    val group = groupAt(i)
                    if (group != null) {
                        appendNested(group.first, style.copy(code = true))
                        i = group.second
                    }
                }
                "sout", "st" -> {
                    val group = groupAt(i)
                    if (group != null) {
                        appendNested(group.first, style.copy(strike = true))
                        i = group.second
                    }
                }
                "textrm", "textsf", "textnormal", "textup", "textmd", "textsc",
                "underline", "uline", "mathrm", "mathsf", "mathcal", "mathbb",
                "mbox", "text", "fbox", "frame", "enquote", "caption" -> {
                    val group = groupAt(i)
                    if (group != null) {
                        appendNested(group.first, style)
                        i = group.second
                    }
                }
                "textcolor", "colorbox" -> {
                    val first = groupAt(i)
                    if (first != null) {
                        val second = groupAt(first.second)
                        if (second != null) {
                            appendNested(second.first, style)
                            i = second.second
                        } else {
                            i = first.second
                        }
                    }
                }
                // \multirow[vpos]{nrows}[bigstruts]{width}[vmove]{text}：没有行合并能力，只保留文字。
                "multirow" -> {
                    var cursor = skipOptionalBracketArgs(source, i)
                    cursor = skipBracedAt(source, skipArgSpaces(source, cursor))
                    cursor = skipOptionalBracketArgs(source, cursor)
                    cursor = skipBracedAt(source, skipArgSpaces(source, cursor))
                    val text = groupAt(cursor)
                    if (text != null) {
                        appendNested(text.first, style)
                        i = text.second
                    } else {
                        i = cursor
                    }
                }
                "href" -> {
                    val urlGroup = groupAt(i)
                    if (urlGroup != null) {
                        val labelGroup = groupAt(urlGroup.second)
                        if (labelGroup != null) {
                            appendNested(labelGroup.first, style.copy(href = urlGroup.first.trim()))
                            i = labelGroup.second
                        } else {
                            i = urlGroup.second
                        }
                    }
                }
                "url" -> {
                    val group = groupAt(i)
                    if (group != null) {
                        val url = group.first.trim()
                        flush()
                        out += Piece.Word(
                            text = url,
                            bold = style.bold,
                            italic = style.italic,
                            strike = style.strike,
                            code = style.code,
                            href = url,
                        )
                        i = group.second
                    }
                }
                "today" -> buf.append(ctx.today)
                "LaTeX" -> buf.append("LaTeX")
                "TeX" -> buf.append("TeX")
                "XeLaTeX" -> buf.append("XeLaTeX")
                "LuaLaTeX" -> buf.append("LuaLaTeX")
                "pdfLaTeX" -> buf.append("pdfLaTeX")
                "ldots", "dots", "textellipsis" -> buf.append('…')
                "textbackslash" -> buf.append('\\')
                "textasciitilde" -> buf.append('~')
                "textasciicircum" -> buf.append('^')
                "textbar" -> buf.append('|')
                "textless" -> buf.append('<')
                "textgreater" -> buf.append('>')
                "textunderscore" -> buf.append('_')
                "textbraceleft" -> buf.append('{')
                "textbraceright" -> buf.append('}')
                "newline", "linebreak", "break", "par" -> {
                    flush()
                    buf.append('\n')
                }
                "and" -> buf.append('、')
                "quad" -> buf.append("  ")
                "qquad" -> buf.append("    ")
                "enspace", "space" -> buf.append(' ')
                "thinspace" -> buf.append('\u2009')
                "hfill", "hfil", "vfill" -> buf.append(' ')
                "ref", "eqref", "pageref", "autoref", "cref", "Cref", "nameref" -> {
                    val group = groupAt(i)
                    if (group != null) {
                        buf.append("(?)")
                        i = group.second
                    }
                }
                "cite", "citep", "citet", "citealp", "citealt", "citeauthor", "citeyear" -> {
                    val cursor = skipOptionalBracketArgs(source, i)
                    if (cursor < n && source[cursor] == '{') {
                        val close = matchingBrace(source, cursor)
                        if (close > cursor) {
                            buf.append("[?]")
                            i = close
                        }
                    }
                }
                "nocite", "label", "thanks" -> {
                    val group = groupAt(i)
                    if (group != null) i = group.second
                }
                "footnote" -> {
                    val group = groupAt(i)
                    if (group != null) {
                        flush()
                        buf.append('（')
                        flush()
                        out += parse(group.first, style, ctx)
                        buf.append('）')
                        i = group.second
                    }
                }
                "verb" -> {
                    if (i < n && source[i] == '*') i += 1
                    if (i < n) {
                        val delim = source[i]
                        val close = source.indexOf(delim, i + 1)
                        if (close > i) {
                            flush()
                            out += Piece.Word(
                                text = source.substring(i + 1, close),
                                bold = style.bold,
                                italic = style.italic,
                                strike = style.strike,
                                code = true,
                                href = style.href,
                            )
                            i = close + 1
                        } else {
                            i += 1
                        }
                    }
                }
                "begin", "end" -> {
                    val token = readEnvToken(source, i - 1 - name.length)
                    if (token != null) i = token.end
                }
                in SKIP_NO_ARG_COMMANDS -> i = skipNoArgCommandSuffix(source, i)
                in SKIP_ARG_COMMANDS -> i = skipCommandSuffixArgs(source, i)
                "item" -> i = skipOptionalLabel(source, i)
                else -> {
                    var cursor = skipOptionalBracketArgs(source, i)
                    var last: Pair<String, Int>? = null
                    while (cursor < n && source[cursor] == '{') {
                        val close = matchingBrace(source, cursor)
                        if (close <= cursor) break
                        last = source.substring(cursor + 1, close - 1) to close
                        cursor = skipArgSpaces(source, close)
                    }
                    if (last != null) {
                        appendNested(last.first, style)
                        i = cursor
                    } else {
                        i = cursor
                    }
                }
            }
        }
        flush()
        return mergeWords(out)
    }
}