// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import androidx.compose.ui.graphics.Color
import studio.unl.vapor.markdown.MdBlock.HtmlBox
import kotlin.math.roundToInt

/**
 * 简单 HTML `<div style="…">…</div>` 卡片块解析（模型、角色扮演人格写状态栏 / 提示卡时的常见写法）。
 *
 * 只认常见 CSS 内联声明：`background` / `background-color`、`color`、`border-radius`、
 * `padding`（1–4 值简写与 `padding-*` 长写）、`font-size`、`font-weight`、`border`（宽度 + 颜色）。
 * 长度按 CSS px 计（pt / em / rem 折算成 px），渲染层按 1px = 1dp / 1sp 映射；认不出的声明安静忽略。
 * div 内部内容继续按 Markdown 子块解析，`<br>` 视作换行；没有匹配的 `</div>`（如流式输出未写完）时不成块，
 * 仍按普通文字显示，闭合后立即成块。
 */
internal class HtmlDivHit(val block: HtmlBox, val next: Int)

private val DIV_TAG = Regex("""(?i)<(/?)div(?=[\s/>])""")
private val STYLE_ATTR = Regex("""(?i)\bstyle\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
private val CSS_DECL = Regex("""([a-zA-Z-]+)\s*:\s*([^;]*)""")
private val BR_TAG = Regex("""(?i)<br\s*/?>""")
private val LENGTH_VALUE = Regex("""^(-?\d+(?:\.\d+)?)\s*(px|pt|dp|sp|em|rem)?$""")
private val RGB_FUNC = Regex("""^rgba?\(([^)]*)\)$""")
private val HEX_COLOR = Regex("""^#([0-9a-fA-F]{3,8})$""")
private val WHITESPACE = Regex("""\s+""")

private const val MAX_RADIUS = 64f
private const val MAX_PADDING = 48f
private const val MAX_BORDER = 8f
private const val DEFAULT_PAD_V = 8f
private const val DEFAULT_PAD_H = 12f

/** 行首是否像 `<div …>` 开标签（最多缩进 3 格，标签名后必须是空白、`>` 或 `/`）。 */
internal fun isHtmlDivOpen(line: String): Boolean {
    val indent = indentWidth(line)
    if (indent > 3) return false
    return matchesDivOpen(line, indent)
}

/**
 * 从 [start] 行起尝试解析一个完整的 `<div …>…</div>` 块。
 * @param parseBlocks 解析 div 内部 Markdown 子块的回调（递归调用主解析器）。
 */
internal fun parseHtmlDivBlock(
    lines: List<String>,
    start: Int,
    parseBlocks: (List<String>) -> List<MdBlock>,
): HtmlDivHit? {
    val first = lines[start]
    val indent = indentWidth(first)
    if (indent > 3 || !matchesDivOpen(first, indent)) return null

    val joined = lines.subList(start, lines.size).joinToString("\n")
    val openEnd = findTagEnd(joined, indent + 4) ?: return null
    val openTag = joined.substring(indent, openEnd + 1)
    if (openTag.trimEnd().endsWith("/>")) return null

    var depth = 1
    var searchFrom = openEnd + 1
    var closeStart = -1
    var closeEnd = -1
    while (true) {
        val match = DIV_TAG.find(joined, searchFrom) ?: return null
        val tagEnd = findTagEnd(joined, match.range.last + 1) ?: return null
        val raw = joined.substring(match.range.first, tagEnd + 1)
        if (match.groupValues[1] == "/") {
            depth -= 1
            if (depth == 0) {
                closeStart = match.range.first
                closeEnd = tagEnd
                break
            }
        } else if (!raw.trimEnd().endsWith("/>")) {
            depth += 1
        }
        searchFrom = tagEnd + 1
    }

    val inner = BR_TAG.replace(joined.substring(openEnd + 1, closeStart), "\n")
    val innerLines = inner.split('\n').dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
    val blocks = if (innerLines.isEmpty()) emptyList() else parseBlocks(innerLines)
    val box = parseHtmlBoxStyle(styleAttribute(openTag), blocks)
    val consumed = joined.substring(0, closeEnd + 1).count { it == '\n' } + 1
    return HtmlDivHit(box, start + consumed)
}

private fun indentWidth(line: String): Int {
    var count = 0
    while (count < line.length && (line[count] == ' ' || line[count] == '\t')) count += 1
    return count
}

private fun matchesDivOpen(line: String, indent: Int): Boolean {
    if (!line.startsWith("<div", indent, ignoreCase = true)) return false
    val next = line.getOrNull(indent + 4) ?: return false
    return next == '>' || next == '/' || next.isWhitespace()
}

/** 从 [from] 起找开标签的 `>`，跳过引号里的 `>`（如 `style="…"` 里可能出现的字符）。 */
private fun findTagEnd(text: String, from: Int): Int? {
    var i = from
    var quote: Char? = null
    while (i < text.length) {
        val c = text[i]
        if (quote != null) {
            if (c == quote) quote = null
        } else {
            when (c) {
                '"', '\'' -> quote = c
                '>' -> return i
            }
        }
        i += 1
    }
    return null
}

/** 取开标签里的 `style` 属性原文（双引号 / 单引号 / 无引号三种写法）。 */
internal fun styleAttribute(openTag: String): String? {
    val m = STYLE_ATTR.find(openTag) ?: return null
    return m.groupValues[1].ifEmpty { m.groupValues[2].ifEmpty { m.groupValues[3] } }
}

/** 把内联 `style` 声明解析成 [HtmlBox] 的样式字段；[blocks] 为 div 内部已解析好的子块。 */
internal fun parseHtmlBoxStyle(style: String?, blocks: List<MdBlock>): HtmlBox {
    val decls = LinkedHashMap<String, String>()
    if (style != null) {
        for (m in CSS_DECL.findAll(style)) {
            val key = m.groupValues[1].lowercase()
            val value = m.groupValues[2].trim()
            if (value.isNotEmpty()) decls[key] = value
        }
    }

    val background = (decls["background-color"] ?: decls["background"])?.let(::parseCssColor)
    val textColor = decls["color"]?.let(::parseCssColor)
    val radius = decls["border-radius"]?.let(::parseBorderRadius) ?: 0f
    val fontSize = decls["font-size"]?.let(::parseCssLength)?.takeIf { it in 8f..48f }
    val weight = decls["font-weight"]?.lowercase()
    val bold = weight == "bold" || weight == "bolder" || (weight?.toIntOrNull() ?: 0) >= 600

    var top = 0f
    var end = 0f
    var bottom = 0f
    var startPad = 0f
    var hasPadding = false
    decls["padding"]?.let { raw ->
        val parts = raw.split(WHITESPACE).filter { it.isNotEmpty() }.mapNotNull(::parseCssLength)
        if (parts.isNotEmpty()) {
            hasPadding = true
            val v = parts.map { it.coerceIn(0f, MAX_PADDING) }
            when (v.size) {
                1 -> { top = v[0]; end = v[0]; bottom = v[0]; startPad = v[0] }
                2 -> { top = v[0]; bottom = v[0]; end = v[1]; startPad = v[1] }
                3 -> { top = v[0]; end = v[1]; startPad = v[1]; bottom = v[2] }
                else -> { top = v[0]; end = v[1]; bottom = v[2]; startPad = v[3] }
            }
        }
    }
    decls["padding-top"]?.let { raw -> parseCssLength(raw)?.let { top = it.coerceIn(0f, MAX_PADDING); hasPadding = true } }
    decls["padding-bottom"]?.let { raw -> parseCssLength(raw)?.let { bottom = it.coerceIn(0f, MAX_PADDING); hasPadding = true } }
    (decls["padding-left"] ?: decls["padding-inline-start"])?.let { raw ->
        parseCssLength(raw)?.let { startPad = it.coerceIn(0f, MAX_PADDING); hasPadding = true }
    }
    (decls["padding-right"] ?: decls["padding-inline-end"])?.let { raw ->
        parseCssLength(raw)?.let { end = it.coerceIn(0f, MAX_PADDING); hasPadding = true }
    }

    var borderWidth = 0f
    var borderColor: Color? = null
    decls["border"]?.let { raw ->
        for (token in raw.split(WHITESPACE).filter { it.isNotEmpty() }) {
            if (LENGTH_VALUE.matches(token)) {
                parseCssLength(token)?.let { borderWidth = it.coerceIn(0f, MAX_BORDER) }
            } else {
                parseCssColor(token)?.let { borderColor = it }
            }
        }
    }
    decls["border-width"]?.let { raw -> parseCssLength(raw)?.let { borderWidth = it.coerceIn(0f, MAX_BORDER) } }
    decls["border-color"]?.let { raw -> parseCssColor(raw)?.let { borderColor = it } }

    // 有底色或描边但没写 padding 时补一点内边距，避免文字贴着卡片边缘。
    if (!hasPadding && (background != null || borderWidth > 0f)) {
        top = DEFAULT_PAD_V
        bottom = DEFAULT_PAD_V
        startPad = DEFAULT_PAD_H
        end = DEFAULT_PAD_H
    }

    return HtmlBox(
        blocks = blocks,
        background = background,
        textColor = textColor,
        cornerRadius = radius,
        paddingTop = top,
        paddingEnd = end,
        paddingBottom = bottom,
        paddingStart = startPad,
        fontSize = fontSize,
        bold = bold,
        borderWidth = borderWidth,
        borderColor = borderColor,
    )
}

private fun parseBorderRadius(raw: String): Float =
    raw.trim().split(WHITESPACE).firstOrNull()?.let(::parseCssLength)?.coerceIn(0f, MAX_RADIUS) ?: 0f

/** CSS 长度（px / pt / em / rem）折算成 px；负值、百分比与未知单位返回 null。 */
internal fun parseCssLength(raw: String): Float? {
    val m = LENGTH_VALUE.matchEntire(raw.trim()) ?: return null
    val value = m.groupValues[1].toFloatOrNull() ?: return null
    if (value < 0f) return null
    return when (m.groupValues[2].lowercase()) {
        "", "px", "dp", "sp" -> value
        "pt" -> value * 4f / 3f
        "em", "rem" -> value * 16f
        else -> null
    }
}

/** CSS 颜色：`#rgb / #rgba / #rrggbb / #rrggbbaa`、`rgb()` / `rgba()` 与常见颜色名。 */
internal fun parseCssColor(rawValue: String): Color? {
    val raw = rawValue.trim().lowercase()
    if (raw.isEmpty()) return null
    NAMED_COLORS[raw]?.let { return Color(it) }
    if (raw.startsWith("#")) {
        val hex = HEX_COLOR.matchEntire(raw)?.groupValues?.get(1) ?: return null
        return parseHexColor(hex)
    }
    val func = RGB_FUNC.matchEntire(raw) ?: return null
    return parseRgbArgs(func.groupValues[1])
}

private fun parseHexColor(hex: String): Color? = when (hex.length) {
    3, 4 -> {
        val full = hex.map { "$it$it" }.joinToString("")
        val r = full.substring(0, 2).toInt(16)
        val g = full.substring(2, 4).toInt(16)
        val b = full.substring(4, 6).toInt(16)
        val a = if (full.length == 8) full.substring(6, 8).toInt(16) else 255
        Color(r, g, b, a)
    }
    6 -> Color(0xFF000000 or hex.toLong(16))
    8 -> {
        // CSS 写法是 RRGGBBAA，Compose / Android 是 AARRGGBB。
        val rgb = hex.substring(0, 6).toLong(16)
        val a = hex.substring(6, 8).toLong(16)
        Color((a shl 24) or rgb)
    }
    else -> null
}

private fun parseRgbArgs(args: String): Color? {
    val parts = args.split(',').flatMap { it.trim().split(WHITESPACE) }.filter { it.isNotEmpty() }
    if (parts.size !in 3..4) return null
    val channels = parts.take(3).map { part ->
        val value = if (part.endsWith("%")) {
            (part.dropLast(1).toFloatOrNull() ?: return null) * 2.55f
        } else {
            part.toFloatOrNull() ?: return null
        }
        value.roundToInt().coerceIn(0, 255)
    }
    val alpha = if (parts.size == 4) {
        val part = parts[3]
        val f = if (part.endsWith("%")) {
            (part.dropLast(1).toFloatOrNull() ?: return null) / 100f
        } else {
            part.toFloatOrNull() ?: return null
        }
        (f.coerceIn(0f, 1f) * 255f).roundToInt()
    } else {
        255
    }
    return Color(channels[0], channels[1], channels[2], alpha)
}

private val NAMED_COLORS: Map<String, Long> = mapOf(
    "transparent" to 0x00000000,
    "black" to 0xFF000000,
    "white" to 0xFFFFFFFF,
    "gray" to 0xFF808080,
    "grey" to 0xFF808080,
    "silver" to 0xFFC0C0C0,
    "lightgray" to 0xFFD3D3D3,
    "lightgrey" to 0xFFD3D3D3,
    "darkgray" to 0xFFA9A9A9,
    "darkgrey" to 0xFFA9A9A9,
    "gainsboro" to 0xFFDCDCDC,
    "whitesmoke" to 0xFFF5F5F5,
    "snow" to 0xFFFFFAFA,
    "ivory" to 0xFFFFFFF0,
    "beige" to 0xFFF5F5DC,
    "linen" to 0xFFFAF0E6,
    "wheat" to 0xFFF5DEB3,
    "cornsilk" to 0xFFFFF8DC,
    "oldlace" to 0xFFFDF5E6,
    "seashell" to 0xFFFFF5EE,
    "mintcream" to 0xFFF5FFFA,
    "honeydew" to 0xFFF0FFF0,
    "azure" to 0xFFF0FFFF,
    "aliceblue" to 0xFFF0F8FF,
    "lavender" to 0xFFE6E6FA,
    "red" to 0xFFFF0000,
    "crimson" to 0xFFDC143C,
    "firebrick" to 0xFFB22222,
    "darkred" to 0xFF8B0000,
    "maroon" to 0xFF800000,
    "salmon" to 0xFFFA8072,
    "tomato" to 0xFFFF6347,
    "coral" to 0xFFFF7F50,
    "orange" to 0xFFFFA500,
    "darkorange" to 0xFFFF8C00,
    "gold" to 0xFFFFD700,
    "yellow" to 0xFFFFFF00,
    "lightyellow" to 0xFFFFFFE0,
    "khaki" to 0xFFF0E68C,
    "olive" to 0xFF808000,
    "green" to 0xFF008000,
    "darkgreen" to 0xFF006400,
    "forestgreen" to 0xFF228B22,
    "seagreen" to 0xFF2E8B57,
    "lime" to 0xFF00FF00,
    "lightgreen" to 0xFF90EE90,
    "palegreen" to 0xFF98FB98,
    "teal" to 0xFF008080,
    "cyan" to 0xFF00FFFF,
    "lightcyan" to 0xFFE0FFFF,
    "paleturquoise" to 0xFFAFEEEE,
    "skyblue" to 0xFF87CEEB,
    "lightblue" to 0xFFADD8E6,
    "steelblue" to 0xFF4682B4,
    "dodgerblue" to 0xFF1E90FF,
    "royalblue" to 0xFF4169E1,
    "blue" to 0xFF0000FF,
    "navy" to 0xFF000080,
    "darkblue" to 0xFF00008B,
    "midnightblue" to 0xFF191970,
    "indigo" to 0xFF4B0082,
    "purple" to 0xFF800080,
    "violet" to 0xFFEE82EE,
    "magenta" to 0xFFFF00FF,
    "orchid" to 0xFFDA70D6,
    "plum" to 0xFFDDA0DD,
    "thistle" to 0xFFD8BFD8,
    "pink" to 0xFFFFC0CB,
    "lightpink" to 0xFFFFB6C1,
    "brown" to 0xFFA52A2A,
    "sienna" to 0xFFA0522D,
    "chocolate" to 0xFFD2691E,
    "tan" to 0xFFD2B48C,
    "rosybrown" to 0xFFBC8F8F,
    "slategray" to 0xFF708090,
)