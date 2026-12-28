// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import java.nio.charset.Charset

/** 把 HTML 转成可读纯文本：去脚本样式、块级换行、实体解码、编码识别与截断。 */
object HtmlExtractor {
    data class Page(val title: String, val text: String)

    private val charsetHeaderRegex = Regex("""charset\s*=\s*["']?([a-zA-Z0-9_\-]+)""", RegexOption.IGNORE_CASE)
    private val titleRegex = Regex("""<title\b[^>]*>(.*?)</title\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val commentRegex = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private val dropBlockRegex = Regex(
        """<(script|style|noscript|svg|template|head)\b[^>]*>.*?</\1\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val brRegex = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val blockTagRegex = Regex(
        """</?(p|div|li|ul|ol|h[1-6]|tr|table|section|article|header|footer|blockquote|pre|hr|dd|dt|main|aside|nav)\b[^>]*>""",
        RegexOption.IGNORE_CASE,
    )
    private val anyTagRegex = Regex("""<[^>]+>""")
    private val inlineSpaceRegex = Regex("""[ \t\x0B\f\u00A0]+""")
    private val whitespaceRegex = Regex("""\s+""")
    private val manyNewlinesRegex = Regex("""\n{3,}""")
    private val entityRegex = Regex("""&(#x?[0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]+);""")

    private val namedEntities = mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to " ",
        "mdash" to "—",
        "ndash" to "–",
        "hellip" to "…",
        "laquo" to "«",
        "raquo" to "»",
        "copy" to "©",
        "reg" to "®",
        "trade" to "™",
        "middot" to "·",
        "bull" to "•",
        "ldquo" to "“",
        "rdquo" to "”",
        "lsquo" to "‘",
        "rsquo" to "’",
    )

    /** 依次看 BOM → Content-Type charset → HTML meta charset → 回退 UTF-8。 */
    fun detectCharset(contentType: String?, bytes: ByteArray): Charset {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return Charsets.UTF_8
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return Charsets.UTF_16BE
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return Charsets.UTF_16LE

        contentType?.let { header ->
            charsetHeaderRegex.find(header)?.groupValues?.get(1)?.let { parseCharset(it) }?.let { return it }
        }
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        charsetHeaderRegex.find(head)?.groupValues?.get(1)?.let { parseCharset(it) }?.let { return it }
        return Charsets.UTF_8
    }

    private fun parseCharset(name: String?): Charset? {
        if (name.isNullOrBlank()) return null
        val normalized = when (name.trim().lowercase()) {
            "gb2312", "gbk", "gb_2312-80", "x-gbk" -> "GB18030"
            else -> name.trim()
        }
        return runCatching { Charset.forName(normalized) }.getOrNull()
    }

    fun decode(bytes: ByteArray, contentType: String?): String =
        String(bytes, detectCharset(contentType, bytes))

    /** 提取标题与正文纯文本。 */
    fun extract(html: String): Page {
        val title = titleRegex.find(html)?.groupValues?.get(1)?.let { cleanInline(decodeEntities(it)) }.orEmpty()
        var text = html
        text = commentRegex.replace(text, " ")
        text = dropBlockRegex.replace(text, " ")
        text = brRegex.replace(text, "\n")
        text = blockTagRegex.replace(text, "\n")
        text = anyTagRegex.replace(text, " ")
        text = decodeEntities(text)
        val cleaned = text.split('\n')
            .map { cleanInline(it) }
            .joinToString("\n")
            .replace(manyNewlinesRegex, "\n\n")
            .trim()
        return Page(title, cleaned)
    }

    fun decodeEntities(input: String): String = entityRegex.replace(input) { match ->
        val body = match.groupValues[1]
        when {
            body.startsWith("#x", ignoreCase = true) ->
                body.substring(2).toIntOrNull(16)?.let(::safeChar) ?: match.value
            body.startsWith("#") ->
                body.substring(1).toIntOrNull()?.let(::safeChar) ?: match.value
            else -> namedEntities[body.lowercase()] ?: match.value
        }
    }

    private fun safeChar(codePoint: Int): String? {
        if (codePoint !in 1..0x10FFFF) return null
        if (codePoint in 0xD800..0xDFFF) return null
        return String(Character.toChars(codePoint))
    }

    private fun cleanInline(input: String): String = inlineSpaceRegex.replace(input, " ").trim()

    /** 超过 maxChars 时截断并附总长度说明。 */
    fun truncate(text: String, maxChars: Int): String {
        if (maxChars <= 0 || text.length <= maxChars) return text
        return text.substring(0, maxChars) + "\n\n(truncated, total ${text.length} chars)"
    }

    internal fun collapseWhitespace(input: String): String = whitespaceRegex.replace(input, " ").trim()
}