// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

/** 行内片段已继承的样式标记。 */
internal data class InlineStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strike: Boolean = false,
    val code: Boolean = false,
    val href: String? = null,
)

/**
 * 行内解析：识别 `$...$`、`$$...$$`、`\(...\)`、`\[...\]` 数学，以及代码、粗体、斜体、删除线与链接。
 * 只有确认闭合的公式才会成为 [Piece.Math]，未闭合或像货币的 `$` 按普通文字保留，流式输出时不会闪烁吞字。
 */
internal object InlineParser {

    fun parse(text: String): List<Piece> {
        val pieces = ArrayList<Piece>()
        scan(text, InlineStyle(), pieces)
        return mergeAdjacent(pieces)
    }

    private class MathSpan(val latex: String, val end: Int)

    private fun scan(text: String, style: InlineStyle, out: MutableList<Piece>) {
        val buffer = StringBuilder()
        fun flush() {
            if (buffer.isNotEmpty()) {
                out += Piece.Word(
                    text = buffer.toString(),
                    bold = style.bold,
                    italic = style.italic,
                    strike = style.strike,
                    code = style.code,
                    href = style.href,
                )
                buffer.setLength(0)
            }
        }

        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]

            // 反斜杠：优先识别 \(...\) 与 \[...\] 两种 TeX 行内定界符，其次处理转义字符。
            if (c == '\\' && i + 1 < n) {
                val next = text[i + 1]
                if (next == '(' || next == '[') {
                    val closer = if (next == '(') "\\)" else "\\]"
                    val close = findUnescaped(text, closer, i + 2)
                    if (close >= 0 && text.substring(i + 2, close).isNotBlank()) {
                        flush()
                        out += Piece.Math(text.substring(i + 2, close).trim(), text.substring(i, close + 2))
                        i = close + 2
                        continue
                    }
                }
                if (next in "\\`*_{}[]()#+-.!~$|>") {
                    buffer.append(next)
                    i += 2
                    continue
                }
                buffer.append(c)
                i += 1
                continue
            }

            if (c == '`') {
                var run = 1
                while (i + run < n && text[i + run] == '`') run += 1
                val close = findBacktickClose(text, i + run, run)
                if (close >= 0) {
                    flush()
                    var body = text.substring(i + run, close)
                    if (body.length >= 2 && body.first() == ' ' && body.last() == ' ' && body.isNotBlank()) {
                        body = body.substring(1, body.length - 1)
                    }
                    out += Piece.Word(
                        text = body,
                        bold = style.bold,
                        italic = false,
                        strike = style.strike,
                        code = true,
                        href = style.href,
                    )
                    i = close + run
                } else {
                    buffer.append(c)
                    i += 1
                }
                continue
            }

            if (c == '$') {
                val math = matchDollarMath(text, i)
                if (math != null) {
                    flush()
                    out += Piece.Math(math.latex, text.substring(i, math.end))
                    i = math.end
                } else {
                    buffer.append(c)
                    i += 1
                }
                continue
            }

            if (c == '~' && i + 1 < n && text[i + 1] == '~') {
                val close = findUnescaped(text, "~~", i + 2)
                val first = text.getOrNull(i + 2)
                if (close >= 0 && first != null && !first.isWhitespace() && text.substring(i + 2, close).isNotBlank()) {
                    flush()
                    scan(text.substring(i + 2, close), style.copy(strike = true), out)
                    i = close + 2
                } else {
                    buffer.append("~~")
                    i += 2
                }
                continue
            }

            if (c == '*' || c == '_') {
                val consumed = scanEmphasis(text, i, c, style, out) { flush() }
                if (consumed > 0) {
                    i += consumed
                } else {
                    buffer.append(c)
                    i += 1
                }
                continue
            }

            if (c == '[') {
                val labelEnd = findUnescaped(text, "]", i + 1)
                if (labelEnd > i + 1 && labelEnd + 1 < n && text[labelEnd + 1] == '(') {
                    val urlEnd = findUnescaped(text, ")", labelEnd + 2)
                    if (urlEnd > labelEnd + 2) {
                        val label = text.substring(i + 1, labelEnd)
                        val url = text.substring(labelEnd + 2, urlEnd).trim()
                        if (url.isNotEmpty()) {
                            flush()
                            scan(label, style.copy(href = url), out)
                            i = urlEnd + 1
                            continue
                        }
                    }
                }
                buffer.append(c)
                i += 1
                continue
            }

            // 裸露的 http(s):// 或 www. 链接：自动识别成可点击链接（已在链接标签内部时不重复嵌套）。
            if (style.href == null && (c == 'h' || c == 'H' || c == 'w' || c == 'W') && isUrlBoundary(text.getOrNull(i - 1))) {
                val bare = matchBareUrl(text, i)
                if (bare != null) {
                    flush()
                    val href = if (bare.startsWith("www.", ignoreCase = true)) "https://$bare" else bare
                    out += Piece.Word(
                        text = bare,
                        bold = style.bold,
                        italic = style.italic,
                        strike = style.strike,
                        code = false,
                        href = href,
                    )
                    i += bare.length
                    continue
                }
            }

            buffer.append(c)
            i += 1
        }
        flush()
    }

    /** 尝试把 i 处的 `*` / `_` 当作强调前缀；成功返回消费长度，失败返回 0。 */
    private fun scanEmphasis(
        text: String,
        i: Int,
        marker: Char,
        style: InlineStyle,
        out: MutableList<Piece>,
        flush: () -> Unit,
    ): Int {
        val n = text.length
        var run = 0
        while (i + run < n && text[i + run] == marker) run += 1
        run = minOf(run, 3)
        val prev = text.getOrNull(i - 1)
        if (marker == '_' && prev != null && prev.isAsciiAlphaNumeric()) return 0

        val attempts = if (run >= 2) intArrayOf(3, 2) else intArrayOf(1)
        for (take in attempts) {
            if (take > run) continue
            val firstInner = text.getOrNull(i + take) ?: continue
            if (firstInner.isWhitespace()) continue
            val close = findClosingRun(text, i + take, marker, take) ?: continue
            val inner = text.substring(i + take, close)
            if (inner.isBlank()) continue
            if (marker == '_' && text.getOrNull(close + take)?.isAsciiAlphaNumeric() == true) continue
            val nextStyle = when (take) {
                3 -> style.copy(bold = true, italic = true)
                2 -> style.copy(bold = true)
                else -> style.copy(italic = true)
            }
            flush()
            scan(inner, nextStyle, out)
            return (close + take) - i
        }
        return 0
    }

    /** 从 from 起找到一段长度恰为 size、前面不是空白且未被转义的定界符。 */
    private fun findClosingRun(text: String, from: Int, marker: Char, size: Int): Int? {
        var j = from
        val n = text.length
        while (j < n) {
            if (text[j] != marker) {
                j += 1
                continue
            }
            var run = 1
            while (j + run < n && text[j + run] == marker) run += 1
            if (run == size && j > from && !text[j - 1].isWhitespace() && !isEscaped(text, j)) {
                return j
            }
            j += run
        }
        return null
    }

    private fun matchDollarMath(text: String, start: Int): MathSpan? {
        val n = text.length
        if (start + 1 < n && text[start + 1] == '$') {
            if (start + 2 < n && text[start + 2] == '$') return null
            val close = findUnescaped(text, "$$", start + 2)
            if (close < 0) return null
            val inner = text.substring(start + 2, close)
            if (inner.isBlank()) return null
            return MathSpan(inner.trim(), close + 2)
        }

        // 单个 $：开定界符后不能是空白；前一个字符不能是字母数字或 $，这样 "a$b" 之类不会误判。
        val afterOpen = text.getOrNull(start + 1) ?: return null
        if (afterOpen.isWhitespace()) return null
        val beforeOpen = text.getOrNull(start - 1)
        if (beforeOpen != null && (beforeOpen.isAsciiAlphaNumeric() || beforeOpen == '$')) return null

        var j = start + 1
        while (j < n) {
            val ch = text[j]
            if (ch == '\\') {
                j += 2
                continue
            }
            if (ch == '$') {
                // 相邻 $$ 不作为单 $ 的闭合；前空白（如 "$4 和 $20"）说明这不是公式，放弃这个开定界符。
                if (j + 1 < n && text[j + 1] == '$') return null
                if (text[j - 1].isWhitespace()) return null
                val afterClose = text.getOrNull(j + 1)
                if (afterClose != null && (afterClose.isAsciiAlphaNumeric() || afterClose == '$')) return null
                val inner = text.substring(start + 1, j)
                if (inner.isBlank()) return null
                return MathSpan(inner.trim(), j + 1)
            }
            j += 1
        }
        return null
    }

    private fun findBacktickClose(text: String, from: Int, run: Int): Int {
        var j = from
        val n = text.length
        while (j < n) {
            if (text[j] == '`') {
                var r = 1
                while (j + r < n && text[j + r] == '`') r += 1
                if (r == run) return j
                j += r
            } else {
                j += 1
            }
        }
        return -1
    }

    /** 链接起始字符的前一个字符必须是边界：ASCII 字母数字或链接常用连接符说明处在一段更长的串里；汉字、空白、标点都算边界。 */
    private fun isUrlBoundary(prev: Char?): Boolean {
        if (prev == null) return true
        if (prev in 'a'..'z' || prev in 'A'..'Z' || prev in '0'..'9') return false
        return prev !in "./:@_-"
    }

    /**
     * 从 [start] 起匹配一条裸露的链接（`https://…`、`http://…` 或 `www.…`），返回原始文本（不含末尾标点）。
     * 只吃 ASCII 可见字符，遇到空白、汉字、全角标点或 Markdown 标记字符就停，末尾句点 / 逗号 / 不成对的右括号会被剥掉。
     */
    private fun matchBareUrl(text: String, start: Int): String? {
        val https = text.regionMatches(start, "https://", 0, 8, ignoreCase = true)
        val http = !https && text.regionMatches(start, "http://", 0, 7, ignoreCase = true)
        val www = !https && !http && text.regionMatches(start, "www.", 0, 4, ignoreCase = true)
        if (!https && !http && !www) return null
        val bodyStart = start + when {
            https -> 8
            http -> 7
            else -> 4
        }
        var end = bodyStart
        while (end < text.length) {
            val ch = text[end]
            if (ch.code <= 0x20 || ch.code > 0x7E) break
            if (ch == '<' || ch == '>' || ch == '"' || ch == '\'' || ch == '`' || ch == '|' || ch == '\\' || ch == '*') break
            end += 1
        }
        while (end > bodyStart) {
            val ch = text[end - 1]
            val body = text.substring(bodyStart, end)
            val trim = when (ch) {
                '.', ',', ';', ':', '!', '?' -> true
                ')' -> body.count { it == ')' } > body.count { it == '(' }
                ']' -> body.count { it == ']' } > body.count { it == '[' }
                '}' -> body.count { it == '}' } > body.count { it == '{' }
                else -> false
            }
            if (!trim) break
            end -= 1
        }
        if (end <= bodyStart) return null
        val host = text.substring(bodyStart, end).substringBefore('/').substringBefore('?').substringBefore('#')
        if (host.isEmpty()) return null
        // 至少要有一个像域名的宿主：含点，或 localhost；避免把「http://」后直接跟路径分段的残片当成链接。
        if ('.' !in host && !host.equals("localhost", ignoreCase = true)) return null
        return text.substring(start, end)
    }

    private fun mergeAdjacent(pieces: List<Piece>): List<Piece> {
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

    private fun Char.isAsciiAlphaNumeric(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '_'
}

internal fun findUnescaped(text: String, needle: String, from: Int): Int {
    var index = text.indexOf(needle, from)
    while (index >= 0) {
        if (!isEscaped(text, index)) return index
        index = text.indexOf(needle, index + 1)
    }
    return -1
}

internal fun isEscaped(text: String, index: Int): Boolean {
    var backslashes = 0
    var cursor = index - 1
    while (cursor >= 0 && text[cursor] == '\\') {
        backslashes += 1
        cursor -= 1
    }
    return backslashes % 2 == 1
}