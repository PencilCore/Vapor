// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import androidx.compose.ui.text.style.TextAlign
import studio.unl.vapor.markdown.MdBlock.Bullets
import studio.unl.vapor.markdown.MdBlock.Fence
import studio.unl.vapor.markdown.MdBlock.Formula
import studio.unl.vapor.markdown.MdBlock.Grid
import studio.unl.vapor.markdown.MdBlock.Heading
import studio.unl.vapor.markdown.MdBlock.Image
import studio.unl.vapor.markdown.MdBlock.Para
import studio.unl.vapor.markdown.MdBlock.Quote
import studio.unl.vapor.markdown.MdBlock.Rule

/**
 * 聊天场景的 Markdown + LaTeX 块级解析器。
 *
 * 支持：ATX 标题、段落、围栏代码块（```math 视为块级公式；```latex / ```tex 里的完整
 * `\documentclass…\end{document}` 文档由 [LatexDocumentParser] 展开成标题区、章节、公式等块）、
 * 引用、有序/无序列表（可嵌套）、GFM 管道表格、分隔线，以及 `$$...$$` / `\[...\]` 独立公式块；
 * 常见的 `<div style="…">…</div>` 卡片块解析为 [MdBlock.HtmlBox]（见 HtmlDivBlock.kt）。
 * 解析是纯函数、不依赖 Android，可在后台线程调用；流式输出时未闭合的结构按普通文字显示，闭合后立即成块。
 */
object VaporMarkdownParser {

    private val MATH_LANGS = setOf("math", "latex", "tex", "katex")
    private val DOCUMENT_LANGS = setOf("latex", "tex")
    private val HEADING_CLOSE = Regex("""\s+#+\s*$""")
    private val TABLE_DELIM_CELL = Regex("""^:?-+:?$""")

    fun parse(source: String): MarkdownDoc {
        val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
        return MarkdownDoc(parseBlocks(normalized.split('\n')))
    }

    private fun parseBlocks(lines: List<String>): List<MdBlock> {
        val blocks = ArrayList<MdBlock>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) {
                i += 1
                continue
            }

            val fence = fenceOpen(line)
            if (fence != null) {
                val body = ArrayList<String>()
                var j = i + 1
                while (j < lines.size && !isFenceClose(lines[j], fence)) {
                    body.add(lines[j])
                    j += 1
                }
                val lastLine = if (j < lines.size) j else lines.size - 1
                val code = body.joinToString("\n")
                val lang = fence.lang.lowercase()
                if (lang in MATH_LANGS) {
                    // 完整 LaTeX 文档骨架（\documentclass…\begin{document}…\end{document}）按文档排版；
                    // 普通公式、以及流式输出里尚未写完的文档仍走 Formula（失败时回退原文）。
                    val document = if (lang in DOCUMENT_LANGS) LatexDocumentParser.parse(code) else null
                    if (document != null) {
                        blocks += document
                    } else {
                        blocks += Formula(code.trim(), lines.subList(i, lastLine + 1).joinToString("\n").trim())
                    }
                } else {
                    blocks += Fence(fence.lang, code)
                }
                i = if (j < lines.size) j + 1 else j
                continue
            }

            val display = displayMathAt(lines, i)
            if (display != null) {
                blocks += display.block
                i = display.next
                continue
            }

            // 模型常见写法：行首直接写 \begin{align}...\end{align}，不带 $ 定界符。
            val envBlock = bareEnvironmentAt(lines, i)
            if (envBlock != null) {
                blocks += envBlock.block
                i = envBlock.next
                continue
            }

            // 半行公式："推导如下：$$" 后接多行内容再以 "$$" 收尾。
            val trailing = trailingDisplayMathAt(lines, i)
            if (trailing != null) {
                val lead = trailing.prefix.trim()
                if (lead.isNotEmpty()) blocks += Para(InlineParser.parse(lead))
                blocks += trailing.block
                i = trailing.next
                continue
            }

            val heading = headingAt(line)
            if (heading != null) {
                blocks += Heading(heading.level, InlineParser.parse(heading.text))
                i += 1
                continue
            }

            if (isThematicBreak(line)) {
                blocks += Rule
                i += 1
                continue
            }

            imageBlockAt(line)?.let { image ->
                blocks += image
                i += 1
                continue
            }

            // 简单 HTML `<div style="…">…</div>` 卡片块：未闭合（流式输出未写完）时按普通文字显示，闭合后成块。
            parseHtmlDivBlock(lines, i) { inner -> parseBlocks(inner) }?.let { hit ->
                blocks += hit.block
                i = hit.next
                continue
            }

            if (quoteLine(line) != null) {
                val inner = ArrayList<String>()
                var j = i
                while (j < lines.size) {
                    val quoted = quoteLine(lines[j]) ?: break
                    inner.add(quoted)
                    j += 1
                }
                blocks += Quote(parseBlocks(inner))
                i = j
                continue
            }

            if (listMark(line) != null) {
                val (block, next) = collectList(lines, i)
                blocks += block
                i = next
                continue
            }

            if (line.contains('|') && i + 1 < lines.size && isTableDelimiter(lines[i + 1])) {
                val (grid, next) = collectTable(lines, i)
                blocks += grid
                i = next
                continue
            }

            val paragraph = ArrayList<String>()
            var j = i
            while (j < lines.size) {
                val current = lines[j]
                if (current.isBlank()) break
                if (j > i && startsNewBlock(lines, j)) break
                paragraph.add(current.trimEnd())
                j += 1
            }
            blocks += Para(InlineParser.parse(paragraph.joinToString("\n").trim()))
            i = j
        }
        return blocks
    }

    private fun startsNewBlock(lines: List<String>, index: Int): Boolean {
        val line = lines[index]
        if (fenceOpen(line) != null) return true
        if (headingAt(line) != null) return true
        if (isThematicBreak(line)) return true
        if (quoteLine(line) != null) return true
        if (listMark(line) != null) return true
        if (displayMathAt(lines, index) != null) return true
        if (bareEnvironmentAt(lines, index) != null) return true
        if (trailingDisplayMathAt(lines, index) != null) return true
        if (imageBlockAt(line) != null) return true
        if (isHtmlDivOpen(line)) return true
        return false
    }

    // ---------------------------------------------------------------- 图片块

    private val HTML_IMG_SRC = Regex("""(?i)\bsrc\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))""")
    private val HTML_IMG_ALT = Regex("""(?i)\balt\s*=\s*(?:"([^"]*)"|'([^']*)')""")

    /**
     * 独占一行的图片：Markdown 写法 `![alt](url)` / `![alt](url "title")`，
     * 或 HTML 写法 `<img src="url" ...>`。行内混排图片不在此处理（按普通文字显示）。
     */
    internal fun imageBlockAt(line: String): Image? {
        val trimmed = line.trim()
        if (trimmed.length < 5) return null
        if (trimmed.startsWith("![")) {
            val closeAlt = trimmed.indexOf(']', 2)
            if (closeAlt < 0 || closeAlt + 1 >= trimmed.length || trimmed[closeAlt + 1] != '(') return null
            if (!trimmed.endsWith(")")) return null
            val alt = trimmed.substring(2, closeAlt)
            val inner = trimmed.substring(closeAlt + 2, trimmed.length - 1).trim()
            if (inner.isEmpty()) return null
            val url = extractImageTarget(inner) ?: return null
            return Image(url = url, alt = alt)
        }
        if (trimmed.startsWith("<img", ignoreCase = true) && trimmed.endsWith(">")) {
            val src = HTML_IMG_SRC.find(trimmed) ?: return null
            val url = src.groupValues[1].ifEmpty { src.groupValues[2].ifEmpty { src.groupValues[3] } }.trim()
            if (url.isEmpty()) return null
            val alt = HTML_IMG_ALT.find(trimmed)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }.orEmpty()
            return Image(url = url, alt = alt)
        }
        return null
    }

    /** 从 `url "title"` 里取出 url：支持 `<url>` 包裹与 url 中含括号的写法。 */
    private fun extractImageTarget(inner: String): String? {
        if (inner.startsWith("<")) {
            val end = inner.indexOf('>')
            if (end > 1) return inner.substring(1, end).trim().ifEmpty { null }
        }
        var depth = 0
        for (index in inner.indices) {
            val ch = inner[index]
            when {
                ch == '(' -> depth += 1
                ch == ')' -> if (depth > 0) depth -= 1
                (ch == ' ' || ch == '\t') && depth == 0 -> {
                    return inner.substring(0, index).trim().ifEmpty { null }
                }
            }
        }
        return inner.trim().ifEmpty { null }
    }

    // ---------------------------------------------------------------- 围栏代码 / 公式块

    private data class FenceSpec(val char: Char, val length: Int, val lang: String)

    private fun fenceOpen(line: String): FenceSpec? {
        val start = indentOf(line)
        if (start > 3 || start >= line.length) return null
        val ch = line[start]
        if (ch != '`' && ch != '~') return null
        var run = 0
        while (start + run < line.length && line[start + run] == ch) run += 1
        if (run < 3) return null
        val info = line.substring(start + run).trim()
        if (ch == '`' && info.contains('`')) return null
        val lang = info.substringBefore(' ').substringBefore('\t').substringBefore('{').trim()
        return FenceSpec(ch, run, lang)
    }

    private fun isFenceClose(line: String, spec: FenceSpec): Boolean {
        val start = indentOf(line)
        if (start > 3 || start >= line.length || line[start] != spec.char) return false
        var run = 0
        while (start + run < line.length && line[start + run] == spec.char) run += 1
        return run >= spec.length && line.substring(start + run).isBlank()
    }

    private class DisplayMath(val block: Formula, val next: Int)

    private fun displayMathAt(lines: List<String>, start: Int): DisplayMath? {
        val first = lines[start]
        val indent = indentOf(first)
        if (indent > 3 || indent >= first.length) return null
        val rest = first.substring(indent)

        if (rest.startsWith("$$") && !rest.startsWith("$$$")) {
            val tail = rest.substring(2)
            val inlineClose = findUnescaped(tail, "$$", 0)
            if (inlineClose >= 0) {
                val inner = tail.substring(0, inlineClose)
                val afterClose = tail.substring(inlineClose + 2)
                // 同一行闭合后若还有正文，交给段落做行内解析，避免吞掉后半句。
                if (inner.isBlank() || afterClose.isNotBlank() || findUnescaped(inner, "$$", 0) >= 0) return null
                return DisplayMath(Formula(inner.trim(), first.trim()), start + 1)
            }
            for (k in start + 1 until lines.size) {
                val candidate = lines[k]
                if (fenceOpen(candidate) != null) return null
                val trimmed = candidate.trimEnd()
                if (trimmed.endsWith("$$") && !trimmed.endsWith("$$$") && !isEscaped(trimmed, trimmed.length - 2)) {
                    val head = trimmed.substring(0, trimmed.length - 2)
                    if (findUnescaped(head, "$$", 0) >= 0) return null
                    val body = buildString {
                        if (tail.isNotBlank()) append(tail).append('\n')
                        for (m in start + 1 until k) append(lines[m]).append('\n')
                        append(head)
                    }
                    if (body.isBlank()) return null
                    return DisplayMath(
                        Formula(body.trim(), lines.subList(start, k + 1).joinToString("\n").trim()),
                        k + 1,
                    )
                }
                if (findUnescaped(candidate, "$$", 0) >= 0) return null
            }
            return null
        }

        if (rest.startsWith("\\[")) {
            val tail = rest.substring(2)
            val sameLineClose = findUnescaped(tail, "\\]", 0)
            if (sameLineClose >= 0) {
                val inner = tail.substring(0, sameLineClose)
                val afterClose = tail.substring(sameLineClose + 2)
                if (inner.isBlank() || afterClose.isNotBlank()) return null
                return DisplayMath(Formula(inner.trim(), first.trim()), start + 1)
            }
            for (k in start + 1 until lines.size) {
                val candidate = lines[k]
                if (fenceOpen(candidate) != null) return null
                val idx = findUnescaped(candidate, "\\]", 0)
                if (idx >= 0) {
                    val body = buildString {
                        if (tail.isNotBlank()) append(tail).append('\n')
                        for (m in start + 1 until k) append(lines[m]).append('\n')
                        append(candidate.substring(0, idx))
                    }
                    if (body.isBlank()) return null
                    return DisplayMath(
                        Formula(body.trim(), lines.subList(start, k + 1).joinToString("\n").trim()),
                        k + 1,
                    )
                }
            }
            return null
        }

        return null
    }

    // ---------------------------------------------------------------- 裸 LaTeX 环境与半行公式块

    /** 不带定界符也能独立成块的 LaTeX 显示环境（仅收 RaTeX 实测能编译的环境）。 */
    private val BARE_MATH_ENVS = setOf(
        "align", "align*", "aligned", "alignat", "alignat*",
        "equation", "equation*", "gather", "gather*", "gathered", "split",
        "cases", "dcases", "rcases", "array",
        "matrix", "pmatrix", "bmatrix", "Bmatrix", "vmatrix", "Vmatrix", "smallmatrix",
    )

    private class EnvBlock(val block: Formula, val next: Int)

    private fun bareEnvironmentAt(lines: List<String>, start: Int): EnvBlock? {
        val first = lines[start]
        val indent = indentOf(first)
        if (indent > 3) return null
        val rest = first.substring(indent)
        if (!rest.startsWith("\\begin{")) return null
        val closeBrace = rest.indexOf('}', 7)
        if (closeBrace < 0) return null
        val env = rest.substring(7, closeBrace).trim()
        if (env !in BARE_MATH_ENVS) return null
        val endTag = "\\end{$env}"

        val sameLine = rest.indexOf(endTag, closeBrace + 1)
        if (sameLine >= 0) {
            if (rest.substring(sameLine + endTag.length).isNotBlank()) return null
            val body = rest.trim()
            return EnvBlock(Formula(body, first.trim()), start + 1)
        }
        for (k in start + 1 until lines.size) {
            val candidate = lines[k]
            val endAt = candidate.indexOf(endTag)
            if (endAt >= 0) {
                if (candidate.substring(endAt + endTag.length).isNotBlank()) return null
                val body = buildString {
                    append(rest).append('\n')
                    for (m in start + 1 until k) append(lines[m]).append('\n')
                    append(candidate.trimEnd())
                }
                return EnvBlock(
                    Formula(body.trim(), lines.subList(start, k + 1).joinToString("\n").trim()),
                    k + 1,
                )
            }
        }
        return null
    }

    private class TrailingDisplay(val prefix: String, val block: Formula, val next: Int)

    /** 识别 "正文前缀：$$" 作为跨行公式块起始的写法；前缀作为普通段落保留。 */
    private fun trailingDisplayMathAt(lines: List<String>, start: Int): TrailingDisplay? {
        val line = lines[start]
        if (indentOf(line) > 3) return null
        val trimmed = line.trimEnd()
        if (!trimmed.endsWith("$$") || trimmed.endsWith("$$$")) return null
        val openIndex = trimmed.length - 2
        if (isEscaped(trimmed, openIndex)) return null
        val prefix = line.substring(0, openIndex)
        if (prefix.isBlank()) return null
        if (prefix.trimStart().startsWith("$$")) return null
        // 前缀里已有成对的 $$（如 "公式 $$x$$"）说明这是行内公式而不是跨行块起始。
        if (findUnescaped(prefix, "$$", 0) >= 0) return null

        for (k in start + 1 until lines.size) {
            val candidate = lines[k]
            if (fenceOpen(candidate) != null) return null
            val t = candidate.trimEnd()
            if (t.endsWith("$$") && !t.endsWith("$$$") && !isEscaped(t, t.length - 2)) {
                val head = t.substring(0, t.length - 2)
                if (findUnescaped(head, "$$", 0) >= 0) return null
                val body = buildString {
                    for (m in start + 1 until k) append(lines[m]).append('\n')
                    append(head)
                }
                if (body.isBlank()) return null
                return TrailingDisplay(
                    prefix = prefix,
                    block = Formula(body.trim(), lines.subList(start, k + 1).joinToString("\n").trim()),
                    next = k + 1,
                )
            }
            if (findUnescaped(candidate, "$$", 0) >= 0) return null
        }
        return null
    }

    // ---------------------------------------------------------------- 标题 / 分隔线 / 引用

    private class HeadingHit(val level: Int, val text: String)

    private fun headingAt(line: String): HeadingHit? {
        val start = indentOf(line)
        if (start > 3) return null
        var level = 0
        while (start + level < line.length && line[start + level] == '#') level += 1
        if (level !in 1..6 || start + level >= line.length) return null
        val sep = line[start + level]
        if (sep != ' ' && sep != '\t') return null
        val raw = line.substring(start + level + 1).trim().replace(HEADING_CLOSE, "").trim()
        return HeadingHit(level, raw)
    }

    private fun isThematicBreak(line: String): Boolean {
        val trimmed = line.trim()
        if (trimmed.length < 3) return false
        val marker = trimmed[0]
        if (marker != '-' && marker != '*' && marker != '_') return false
        var count = 0
        for (ch in trimmed) {
            when (ch) {
                marker -> count += 1
                ' ', '\t' -> Unit
                else -> return false
            }
        }
        return count >= 3
    }

    private fun quoteLine(line: String): String? {
        val start = indentOf(line)
        if (start > 3 || start >= line.length || line[start] != '>') return null
        val body = line.substring(start + 1)
        return if (body.startsWith(" ")) body.substring(1) else body
    }

    // ---------------------------------------------------------------- 列表

    private class ListMark(
        val ordered: Boolean,
        val indent: Int,
        val markerEnd: Int,
        val start: Int,
        val content: String,
    )

    private fun listMark(line: String): ListMark? {
        val indent = indentOf(line)
        if (indent >= line.length) return null
        val ch = line[indent]
        if (ch == '-' || ch == '*' || ch == '+') {
            if (indent + 1 == line.length) return ListMark(false, indent, indent + 1, 1, "")
            if (line[indent + 1] != ' ' && line[indent + 1] != '\t') return null
            var cursor = indent + 1
            while (cursor < line.length && (line[cursor] == ' ' || line[cursor] == '\t')) cursor += 1
            return ListMark(false, indent, cursor, 1, line.substring(cursor))
        }
        if (ch in '0'..'9') {
            var cursor = indent
            while (cursor < line.length && line[cursor] in '0'..'9' && cursor - indent < 9) cursor += 1
            if (cursor >= line.length || (line[cursor] != '.' && line[cursor] != ')')) return null
            val afterMark = cursor + 1
            if (afterMark < line.length && line[afterMark] != ' ' && line[afterMark] != '\t') return null
            var contentStart = afterMark
            while (contentStart < line.length && (line[contentStart] == ' ' || line[contentStart] == '\t')) contentStart += 1
            val number = line.substring(indent, cursor).toIntOrNull() ?: 1
            return ListMark(true, indent, contentStart, number, line.substring(contentStart))
        }
        return null
    }

    private fun collectList(lines: List<String>, start: Int): Pair<Bullets, Int> {
        val first = listMark(lines[start]) ?: return Bullets(false, 1, emptyList()) to start + 1
        val ordered = first.ordered
        val baseIndent = first.indent
        val items = ArrayList<List<MdBlock>>()
        val total = lines.size
        var i = start
        while (i < total) {
            val mark = listMark(lines[i]) ?: break
            if (mark.indent != baseIndent || mark.ordered != ordered) break

            val itemLines = ArrayList<String>()
            itemLines.add(mark.content)
            val contentColumn = mark.markerEnd
            var j = i + 1
            while (j < total) {
                val line = lines[j]
                if (line.isBlank()) {
                    var k = j
                    while (k < total && lines[k].isBlank()) k += 1
                    if (k < total) {
                        val nextMark = listMark(lines[k])
                        val nextIndent = indentOf(lines[k])
                        if (nextMark != null && nextMark.indent == baseIndent && nextMark.ordered == ordered) break
                        if (nextIndent > baseIndent) {
                            itemLines.add("")
                            j = k
                            continue
                        }
                    }
                    break
                }
                val nextMark = listMark(line)
                val indent = indentOf(line)
                if (nextMark != null && nextMark.indent <= baseIndent) break
                if (indent > baseIndent) {
                    itemLines.add(line.substring(minOf(indent, contentColumn)))
                    j += 1
                } else if (nextMark == null) {
                    itemLines.add(line.trimStart())
                    j += 1
                } else {
                    break
                }
            }
            items.add(parseBlocks(itemLines))
            i = j

            // 跳过条目之间的空行，若后面仍是同级同类型条目则继续归入当前列表。
            var k = i
            while (k < total && lines[k].isBlank()) k += 1
            if (k < total) {
                val nextMark = listMark(lines[k])
                if (nextMark != null && nextMark.indent == baseIndent && nextMark.ordered == ordered) {
                    i = k
                } else {
                    break
                }
            } else {
                break
            }
        }
        return Bullets(ordered, first.start, items) to i
    }

    // ---------------------------------------------------------------- 表格

    private fun splitCells(row: String): List<String> {
        var text = row.trim()
        if (text.startsWith("|")) text = text.substring(1)
        if (text.endsWith("|") && !isEscaped(text, text.length - 1)) text = text.substring(0, text.length - 1)
        val cells = ArrayList<String>()
        val current = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < text.length && text[i + 1] == '|') {
                current.append('|')
                i += 2
                continue
            }
            if (ch == '|') {
                cells.add(current.toString().trim())
                current.setLength(0)
                i += 1
                continue
            }
            current.append(ch)
            i += 1
        }
        cells.add(current.toString().trim())
        return cells
    }

    private fun isTableDelimiter(line: String): Boolean {
        if (!line.contains('-') || !line.contains('|')) return false
        val cells = splitCells(line)
        if (cells.isEmpty()) return false
        return cells.all { TABLE_DELIM_CELL.matches(it) }
    }

    private fun collectTable(lines: List<String>, start: Int): Pair<Grid, Int> {
        val headRaw = splitCells(lines[start])
        val delim = splitCells(lines[start + 1])
        val columns = maxOf(headRaw.size, delim.size)
        val align = List(columns) { idx ->
            val cell = delim.getOrElse(idx) { "---" }
            when {
                cell.startsWith(":") && cell.endsWith(":") -> TextAlign.Center
                cell.endsWith(":") -> TextAlign.End
                else -> TextAlign.Start
            }
        }
        val head = List(columns) { idx -> InlineParser.parse(headRaw.getOrElse(idx) { "" }) }
        val rows = ArrayList<List<List<Piece>>>()
        var j = start + 2
        while (j < lines.size) {
            val line = lines[j]
            if (line.isBlank() || !line.contains('|')) break
            val cells = splitCells(line)
            rows.add(List(columns) { idx -> InlineParser.parse(cells.getOrElse(idx) { "" }) })
            j += 1
        }
        return Grid(align, head, rows) to j
    }

    /** 行首空白字符数（按字符计，返回值直接作为 substring 下标使用）。 */
    private fun indentOf(line: String): Int {
        var count = 0
        while (count < line.length && (line[count] == ' ' || line[count] == '\t')) count += 1
        return count
    }
}