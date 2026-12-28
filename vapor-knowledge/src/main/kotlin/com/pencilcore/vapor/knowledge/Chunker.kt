// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.knowledge

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class TextChunk(
    val text: String,
    /** 含起始的 UTF-16 code unit 下标。 */
    val start: Int,
    /** 不含结束的 UTF-16 code unit 下标。 */
    val end: Int,
    val tokenCount: Int,
)

data class SplitOptions(
    /** 目标最大 tokens/chunk。 */
    val chunkSize: Int,
    /** 相邻 chunk 重叠 tokens。 */
    val chunkOverlap: Int,
    /** 用户分隔符（可为转义形式，如 "\\n\\n"）。 */
    val separator: String = "",
    val strategy: ChunkStrategy = ChunkStrategy.STRUCTURED,
)

/**
 * 结构感知分块器（Vapor 独立实现）。
 *
 * 采用常见的「按 Markdown 结构断句 + 字符预算滑动窗口」分块做法；
 * 本文件为清洁室重写：断点打分、回看窗口选点、代码围栏屏蔽与偏移裁剪均由 Vapor 自行设计实现，
 * 未复制其源码。
 *
 * 不变量：对每个输出 chunk，`source.substring(start, end) == text`（仅去掉首尾空白并同步收缩 offset）。
 */
object Chunker {
    /** 回看窗口占单块字符预算的比例。 */
    private const val LOOKBACK_RATIO = 0.22
    /** 远离目标切点时对断点分值施加的平方距离惩罚系数。 */
    private const val DISTANCE_PENALTY = 0.7
    /** 用户分隔符在结构模式下的断点分值（段落级，低于标题/代码围栏/分隔线）。 */
    private const val STRUCTURED_SEPARATOR_SCORE = 30
    /** 用户分隔符在纯分隔符模式下的断点分值（主切点）。 */
    private const val DELIMITER_SEPARATOR_SCORE = 100
    private const val HEADING_TOP_SCORE = 110
    private const val HEADING_LEVEL_STEP = 10
    private const val HORIZONTAL_RULE_SCORE = 60
    private const val CODE_FENCE_SCORE = 80
    private const val PARAGRAPH_SCORE = 20
    private const val LIST_ITEM_SCORE = 5
    private const val NEWLINE_SCORE = 1

    /** 纯分隔符模式下的兜底断点链（按分值从高到低依次生效，同一位置取最高分）。 */
    private val DELIMITER_FALLBACKS: List<Pair<String, Int>> = listOf(
        "\n\n" to PARAGRAPH_SCORE,
        "\n" to 12,
        "。" to 10,
        ". " to 8,
        " " to 3,
    )

    /** 结构模式下视为段落级的用户分隔符降级规则（转义后的字面量）。 */
    private val ESCAPES: Map<Char, Char> = mapOf(
        'n' to '\n',
        't' to '\t',
        'r' to '\r',
        '\\' to '\\',
    )

    fun unescapeSeparator(raw: String): String {
        if (raw.indexOf('\\') < 0) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                val decoded = ESCAPES[raw[i + 1]]
                if (decoded != null) {
                    out.append(decoded)
                    i += 2
                    continue
                }
            }
            out.append(ch)
            i += 1
        }
        return out.toString()
    }

    private class CharBudget(val maxChars: Int, val overlapChars: Int, val lookbackChars: Int)

    private fun budgetFor(text: String, options: SplitOptions): CharBudget {
        val tokenBudget = max(1, options.chunkSize)
        val tokenOverlap = max(0, min(options.chunkOverlap, tokenBudget - 1))
        val estimated = max(1, TokenEstimator.estimate(text))
        val charsPerToken = text.length.toDouble() / estimated
        val maxChars = max(1, (tokenBudget * charsPerToken).roundToInt())
        val overlapChars = min((tokenOverlap * charsPerToken).roundToInt(), maxChars - 1)
        val lookbackChars = max(1, (maxChars * LOOKBACK_RATIO).roundToInt())
        return CharBudget(maxChars, overlapChars, lookbackChars)
    }

    fun split(text: String, options: SplitOptions): List<TextChunk> {
        if (text.isBlank()) return emptyList()

        val budget = budgetFor(text, options)
        val separator = if (options.separator.isEmpty()) "" else unescapeSeparator(options.separator)
        val scores = IntArray(text.length + 1)
        val fenceMask: BooleanArray
        if (options.strategy == ChunkStrategy.STRUCTURED) {
            fillMarkdownBreakScores(text, scores)
            mergeLiteralBreaks(text, separator, STRUCTURED_SEPARATOR_SCORE, scores)
            fenceMask = fenceInsideMask(text)
        } else {
            mergeLiteralBreaks(text, separator, DELIMITER_SEPARATOR_SCORE, scores)
            for ((literal, weight) in DELIMITER_FALLBACKS) {
                mergeLiteralBreaks(text, literal, weight, scores)
            }
            fenceMask = BooleanArray(text.length + 1)
        }

        val chunks = ArrayList<TextChunk>()
        val length = text.length
        var cursor = 0
        while (cursor < length) {
            var endPos = min(cursor + budget.maxChars, length)
            if (endPos < length) {
                val chosen = chooseCutPosition(scores, endPos, budget.lookbackChars, fenceMask)
                if (chosen > cursor && chosen <= endPos) endPos = chosen
                endPos = stepOverSurrogatePair(text, endPos)
                if (endPos == cursor) endPos = min(length, cursor + 2)
            }

            trimmedSlice(text, cursor, endPos)?.let { chunks.add(it) }

            if (endPos >= length) break
            val next = stepOverSurrogatePair(text, endPos - budget.overlapChars)
            cursor = if (next > cursor) next else endPos
        }
        return chunks
    }

    /** 把 Markdown 结构断点写入 [scores]：位置为可切分的下标，值为该位置的最高断点分。 */
    private fun fillMarkdownBreakScores(text: String, scores: IntArray) {
        val n = text.length
        for (i in 0 until n) {
            if (text[i] != '\n') continue
            bump(scores, i, NEWLINE_SCORE)

            // 段落边界：连续换行只在第一枚换行处记分（与整段匹配的语义一致）。
            if (i + 1 < n && text[i + 1] == '\n' && (i == 0 || text[i - 1] != '\n')) {
                bump(scores, i, PARAGRAPH_SCORE)
            }
            if (i + 1 >= n) continue

            when (val next = text[i + 1]) {
                '#' -> {
                    val level = runLength(text, i + 1, '#')
                    if (level in 1..6) bump(scores, i, HEADING_TOP_SCORE - level * HEADING_LEVEL_STEP)
                }
                '`' -> if (text.startsWith("```", i + 1)) bump(scores, i, CODE_FENCE_SCORE)
                '-', '*', '_' -> {
                    if (isHorizontalRule(text, i + 1)) bump(scores, i, HORIZONTAL_RULE_SCORE)
                    if (next != '_' && i + 2 < n && isRegexSpace(text[i + 2])) bump(scores, i, LIST_ITEM_SCORE)
                }
                in '0'..'9' -> if (isOrderedListMarker(text, i + 1)) bump(scores, i, LIST_ITEM_SCORE)
            }
        }
    }

    private fun bump(scores: IntArray, pos: Int, value: Int) {
        if (pos in scores.indices && value > scores[pos]) scores[pos] = value
    }

    private fun runLength(text: String, from: Int, ch: Char): Int {
        var end = from
        while (end < text.length && text[end] == ch) end += 1
        return end - from
    }

    /** `\n(?:---|\*\*\*|___)\s*\n`：分隔线三个标记字符之后，空白串里必须出现换行。 */
    private fun isHorizontalRule(text: String, markerStart: Int): Boolean {
        val marker = when {
            text.startsWith("---", markerStart) -> 3
            text.startsWith("***", markerStart) -> 3
            text.startsWith("___", markerStart) -> 3
            else -> return false
        }
        var p = markerStart + marker
        while (p < text.length && isRegexSpace(text[p])) {
            if (text[p] == '\n') return true
            p += 1
        }
        return false
    }

    /** `\n\d+\.\s`：换行后是「一个以上数字 + 点 + 一个空白字符」。 */
    private fun isOrderedListMarker(text: String, digitsStart: Int): Boolean {
        var p = digitsStart
        while (p < text.length && text[p] in '0'..'9') p += 1
        if (p == digitsStart || p >= text.length || text[p] != '.') return false
        return p + 1 < text.length && isRegexSpace(text[p + 1])
    }

    private fun isRegexSpace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\n' || ch == '\u000B' || ch == '\u000C' || ch == '\r'

    /** 在每个字面量 [needle] 结束处记一个 [weight] 分断点（空串不处理）。 */
    private fun mergeLiteralBreaks(text: String, needle: String, weight: Int, scores: IntArray) {
        if (needle.isEmpty()) return
        var searchFrom = 0
        while (searchFrom <= text.length - needle.length) {
            val hit = text.indexOf(needle, searchFrom)
            if (hit < 0) break
            val cut = hit + needle.length
            bump(scores, cut, weight)
            searchFrom = cut
        }
    }

    /** 标记落在代码围栏内部的字符下标（围栏 = 成对的 `\n``` `，未闭合的围栏延伸到文末）。 */
    private fun fenceInsideMask(text: String): BooleanArray {
        val n = text.length
        val mask = BooleanArray(n + 1)
        val marks = ArrayList<Int>()
        var from = 0
        while (from <= n - 4) {
            val hit = text.indexOf("\n```", from)
            if (hit < 0) break
            marks.add(hit)
            from = hit + 4
        }
        val diff = IntArray(n + 2)
        var i = 0
        while (i < marks.size) {
            val open = marks[i]
            val endExclusive = if (i + 1 < marks.size) marks[i + 1] + 4 else n
            if (open + 1 < endExclusive) {
                diff[open + 1] += 1
                diff[endExclusive] -= 1
            }
            i += 2
        }
        var depth = 0
        for (pos in 0..n) {
            depth += diff[pos]
            mask[pos] = depth > 0
        }
        return mask
    }

    /**
     * 在 [target - lookback, target] 内选出「距离目标越近越优先、越远按平方衰减」后的最高分断点；
     * 落在代码围栏内的断点不参与，找不到时返回 [target]（由调用方硬切）。
     */
    private fun chooseCutPosition(scores: IntArray, target: Int, lookback: Int, fenceMask: BooleanArray): Int {
        val from = max(0, target - lookback)
        var winner = target
        var winnerWeight = -1.0
        for (pos in from..target) {
            val raw = scores[pos]
            if (raw <= 0 || fenceMask[pos]) continue
            val distance = (target - pos).toDouble() / lookback
            val weighted = raw * (1.0 - distance * distance * DISTANCE_PENALTY)
            if (weighted > winnerWeight) {
                winnerWeight = weighted
                winner = pos
            }
        }
        return winner
    }

    private fun trimmedSlice(text: String, from: Int, to: Int): TextChunk? {
        var first = -1
        for (i in from until to) {
            if (!text[i].isWhitespace()) {
                first = i
                break
            }
        }
        if (first < 0) return null
        var last = to - 1
        while (last > first && text[last].isWhitespace()) last -= 1
        val body = text.substring(first, last + 1)
        return TextChunk(body, first, last + 1, max(1, TokenEstimator.estimate(body)))
    }

    /** 如果 [index] 刚好落在代理对（emoji 等增补平面字符）中间，把切点后移到配对字符之后。 */
    private fun stepOverSurrogatePair(text: String, index: Int): Int {
        if (index <= 0) return 0
        if (index >= text.length) return text.length
        val splitsPair = text[index - 1].isHighSurrogate() && text[index].isLowSurrogate()
        return if (splitsPair) index + 1 else index
    }
}

/**
 * 知识库文档级分块（Vapor 独立实现）。
 *
 * 常见做法：每份文档各自分块，再把各块偏移映射回用空行拼接后的统一正文；
 * 拼接方式与偏移计算由 Vapor 自行实现，未复制其源码。
 */
object KnowledgeChunker {
    const val DOCUMENT_SEPARATOR = "\n\n"

    data class ChunkSpec(val unitIndex: Int, val charStart: Int, val charEnd: Int, val tokenCount: Int)

    data class ChunkedContent(val contentText: String, val chunks: List<ChunkSpec>)

    fun chunkDocuments(documents: List<String>, options: SplitOptions): ChunkedContent {
        val joined = StringBuilder()
        val specs = ArrayList<ChunkSpec>()
        var nextUnit = 0
        for ((docIndex, document) in documents.withIndex()) {
            if (docIndex > 0) joined.append(DOCUMENT_SEPARATOR)
            val docBase = joined.length
            for (chunk in Chunker.split(document, options)) {
                specs.add(
                    ChunkSpec(
                        unitIndex = nextUnit++,
                        charStart = docBase + chunk.start,
                        charEnd = docBase + chunk.end,
                        tokenCount = chunk.tokenCount,
                    ),
                )
            }
            joined.append(document)
        }
        return ChunkedContent(joined.toString(), specs)
    }
}