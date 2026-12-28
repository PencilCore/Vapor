// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

/** 模型输出异常的类型；[code] 会作为失败详情里的错误码展示与持久化。 */
enum class OutputAnomalyKind(val code: String) {
    /** 正文流出现连续重复（字符 / 短语 / 句子 / 段落循环）。 */
    REPEATED_TEXT("OUTPUT_REPEATED_TEXT"),

    /** 思考过程出现连续重复。 */
    REPEATED_THINKING("OUTPUT_REPEATED_THINKING"),

    /** 连续多轮重复相同的工具调用批次。 */
    REPEATED_TOOL_CALLS("OUTPUT_REPEATED_TOOL_CALLS"),

    /** 模型没有返回任何可见正文，也没有工具调用。 */
    EMPTY_RESPONSE("OUTPUT_EMPTY"),

    /** 服务商内容拦截。 */
    CONTENT_FILTER("CONTENT_FILTER"),

    /** 大量非法替换符等乱码。 */
    GARBLED_TEXT("OUTPUT_GARBLED"),

    /** 正文超过单条消息的兜底字符上限，已截断。 */
    TOO_LONG("OUTPUT_TOO_LONG"),
}

/** 一次已检测到的输出异常；随最终 [AssistantMessage] 一起交给上层展示与持久化。 */
data class OutputAnomaly(
    val kind: OutputAnomalyKind,
    val detail: String,
)

/** 代码块模式：默认跳过代码块，避免误截正常的代码/测试数据；也可改为阈值翻倍。 */
enum class CodeBlockMode {
    SKIP,
    DOUBLE_THRESHOLD,
}

/** 流式重复检测策略；所有阈值集中在这里，便于测试注入小阈值或整体关闭。 */
data class OutputGuardPolicy(
    val enabled: Boolean = true,
    val checkText: Boolean = true,
    val checkThinking: Boolean = true,
    val codeBlockMode: CodeBlockMode = CodeBlockMode.SKIP,
    val maxPeriod: Int = 4096,
    val sameCharThreshold: Int = 64,
) {
    fun minRepeats(period: Int, inCodeBlock: Boolean = false): Int {
        val base = when {
            period == 1 -> sameCharThreshold
            period <= 16 -> 8
            period <= 64 -> 4
            else -> 3
        }
        return if (inCodeBlock && codeBlockMode == CodeBlockMode.DOUBLE_THRESHOLD) base * 2 else base
    }

    fun minSpan(period: Int, inCodeBlock: Boolean = false): Int {
        val base = when {
            period == 1 -> sameCharThreshold
            period <= 16 -> 96
            period <= 64 -> 192
            else -> 480
        }
        return if (inCodeBlock && codeBlockMode == CodeBlockMode.DOUBLE_THRESHOLD) base * 2 else base
    }

    companion object {
        val DEFAULT = OutputGuardPolicy()
    }
}

/** [StreamRepeatDetector.feed] 的结果：本次允许写入文本块的部分 + 可选的截断信息。 */
data class RepeatFeedResult(
    val allowed: String,
    val trip: RepeatTrip? = null,
)

/** [cutOffset] 是相对该通道（文本块 / 思考块）起始的保留长度；累加器据此回裁已输出的块文本。 */
data class RepeatTrip(
    val cutOffset: Int,
    val kind: OutputAnomalyKind,
    val detail: String,
)

/**
 * 逐字符跟踪 Markdown 数学公式定界符：`$…$`、`$$…$$`、`\(…\)`、`\[…\]`。
 *
 * [feed] 返回该字符是否属于公式（含定界符本身）。重复检测把公式内容按空格屏蔽，
 * 避免把深层嵌套 `\frac{...}{\frac{...}{...}}` 之类的合法 LaTeX 结构误判成模型循环输出。
 * 围栏代码块由调用方自行跳过，不会喂到这里。
 */
internal class MathDelimiterTracker {
    private enum class Mode { NONE, DOLLAR1, DOLLAR2, PAREN, BRACKET }

    private var mode = Mode.NONE
    /** 刚在正文里遇到 `$`：下一字符若仍是 `$` 则升级为 `$$` 块级公式。 */
    private var dollarOpening = false
    /** 在 `$$` 内刚遇到一个 `$`：下一字符若仍是 `$` 则闭合。 */
    private var dollarClosing = false
    /** 公式内上一字符是反斜杠：下一字符按转义处理（`\)` / `\]` 的闭合除外）。 */
    private var pendingEscape = false
    /** 正文上一字符是反斜杠：下一字符是 `(` 或 `[` 时进入公式。 */
    private var pendingBackslash = false

    fun feed(ch: Char): Boolean {
        if (mode == Mode.NONE) {
            if (pendingBackslash) {
                pendingBackslash = false
                if (ch == '(') {
                    mode = Mode.PAREN
                    return true
                }
                if (ch == '[') {
                    mode = Mode.BRACKET
                    return true
                }
                // 被转义的字符（含 \\ 与 \$）按普通正文处理。
                return false
            }
            if (ch == '$') {
                mode = Mode.DOLLAR1
                dollarOpening = true
                return true
            }
            if (ch == '\\') pendingBackslash = true
            return false
        }

        if (mode == Mode.DOLLAR1) {
            if (dollarOpening) {
                dollarOpening = false
                if (ch == '$') {
                    mode = Mode.DOLLAR2
                    return true
                }
            }
            if (pendingEscape) {
                pendingEscape = false
                return true
            }
            if (ch == '\\') {
                pendingEscape = true
                return true
            }
            if (ch == '$') mode = Mode.NONE
            return true
        }

        if (mode == Mode.DOLLAR2) {
            if (pendingEscape) {
                pendingEscape = false
                return true
            }
            if (ch == '\\') {
                pendingEscape = true
                return true
            }
            if (dollarClosing) {
                dollarClosing = false
                if (ch == '$') {
                    mode = Mode.NONE
                    return true
                }
            }
            if (ch == '$') dollarClosing = true
            return true
        }

        val closer = if (mode == Mode.PAREN) ')' else ']'
        if (pendingEscape) {
            pendingEscape = false
            if (ch == closer) mode = Mode.NONE
            return true
        }
        if (ch == '\\') pendingEscape = true
        return true
    }
}

/**
 * 流式周期重复检测器（正文与思考各持有一个实例）。
 *
 * 维护尾部滑动窗口，每次喂入清洗后的增量文本后检查窗口末尾是否存在周期 p 的重复段：
 * 只有完整重复次数和重复总长同时达到阈值才触发，触发时返回精确的保留偏移（保留第一份完整单元）。
 * 围栏代码块默认整段跳过；列表、引用、标题、表格等结构行不再重置检测历史，
 * 只有纯分隔符 / 空白组成的重复单元会被忽略，避免把重复输出的 Markdown 列表漏掉。
 * 行内 / 块级数学公式（`$…$`、`$$…$$`、`\(…\)`、`\[…\]`）整段按空白屏蔽，不参与重复判定：
 * 压力测试里刻意堆叠的深层 `\frac` / `\sqrt` 公式是合法内容，不能被当成复读截断。
 * 连续右括号（}、)、]、》）会先与前面未闭合的左括号配对抵消，合法的深层嵌套公式 / JSON 不会被当成重复字符。
 */
class StreamRepeatDetector(
    private val policy: OutputGuardPolicy = OutputGuardPolicy.DEFAULT,
    private val kind: OutputAnomalyKind = OutputAnomalyKind.REPEATED_TEXT,
    private val enabled: Boolean = true,
) {
    private var tail = StringBuilder()
    private var tailStart = 0L
    private var totalChars = 0L
    private var inCodeFence = false
    private val mathTracker = MathDelimiterTracker()
    /** 上一块末尾最多两个字符：用来识别被流式切块拆开的 ``` 围栏。 */
    private var fenceProbe = ""
    /** 滑窗裁掉的前缀里尚未闭合的左括号数量（按对应右括号索引），保证超长嵌套公式跨窗口仍能配对。 */
    private val carriedOpens = HashMap<Char, Int>()
    private var tripped = false
    private var trip: RepeatTrip? = null

    val isTripped: Boolean get() = tripped

    fun feed(delta: String): RepeatFeedResult {
        if (!policy.enabled || !enabled || tripped || delta.isEmpty()) {
            return RepeatFeedResult(if (tripped || !policy.enabled || !enabled) "" else delta, null)
        }

        val deltaStart = totalChars
        val hadFenceBefore = inCodeFence
        val fenceCount = countFences(fenceProbe + delta)
        fenceProbe = (fenceProbe + delta).takeLast(2)
        if (fenceCount % 2 == 1) inCodeFence = !inCodeFence
        val touchesFence = fenceCount > 0
        val skipCode = policy.codeBlockMode == CodeBlockMode.SKIP && (hadFenceBefore || inCodeFence || touchesFence)

        val deltaEnd = deltaStart + delta.length
        if (skipCode) {
            // 代码块：清空检测历史，不跨代码块判断重复；已输出内容不受影响。
            tail = StringBuilder()
            carriedOpens.clear()
            tailStart = deltaEnd
            totalChars = deltaEnd
            return RepeatFeedResult(delta, null)
        }

        // 数学公式里的重复结构（深层嵌套分式、根号等）是合法 LaTeX，按空格屏蔽后再检测；
        // 屏蔽不改变长度，tailStart 与全局偏移的对应关系保持不变。
        for (ch in delta) {
            tail.append(if (mathTracker.feed(ch)) ' ' else ch)
        }
        totalChars += delta.length
        trimTail()

        val found = findRepeat(tail, inCodeFence)
        if (found == null) {
            return RepeatFeedResult(delta, null)
        }

        val cutGlobal = tailStart + found.cutIndexInTail
        val allowedLen = (cutGlobal - deltaStart).coerceIn(0L, delta.length.toLong()).toInt()
        tripped = true
        totalChars = cutGlobal
        val detail = buildDetail(found.period, found.repeats)
        val repeatTrip = RepeatTrip(
            cutOffset = cutGlobal.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            kind = kind,
            detail = detail,
        )
        trip = repeatTrip
        return RepeatFeedResult(delta.substring(0, allowedLen), repeatTrip)
    }

    private fun trimTail() {
        if (tail.length > MAX_TAIL) {
            val drop = tail.length - MAX_TAIL
            carryDroppedPrefix(drop)
            tail.delete(0, drop)
            tailStart += drop
        }
    }

    /** 在裁掉窗口前缀前，把这部分里未闭合的左括号结转到 [carriedOpens]。 */
    private fun carryDroppedPrefix(drop: Int) {
        if (drop <= 0) return
        for ((closer, opener) in BRACKET_PAIRS) {
            var depth = carriedOpens[closer] ?: 0
            for (i in 0 until drop) {
                val ch = tail[i]
                if (ch == opener) depth++ else if (ch == closer && depth > 0) depth--
            }
            if (depth > 0) carriedOpens[closer] = depth else carriedOpens.remove(closer)
        }
    }

    private data class Found(val period: Int, val repeats: Int, val cutIndexInTail: Int)

    private fun findRepeat(s: CharSequence, inCode: Boolean): Found? {
        val n = s.length
        if (n < 3) return null
        // 嵌套公式 / JSON 收尾时会出现成串的右括号（例如 400 层 \sqrt 末尾的 }}}...）。
        // 这些括号是合法结构：先用前文尚未闭合的左括号抵消，只有抵消不掉的“多余右括号”
        // 达到单字符阈值时才按循环截断；整段合法时直接跳过周期检测。
        val lastChar = s[n - 1]
        val opener = BRACKET_PAIRS[lastChar]
        if (opener != null) {
            var runStart = n - 1
            while (runStart > 0 && s[runStart - 1] == lastChar) runStart--
            val runLength = n - runStart
            if (runLength >= policy.sameCharThreshold) {
                val opened = unmatchedOpenCount(s, runStart, opener, lastChar)
                val excess = runLength - opened
                if (excess < policy.sameCharThreshold) return null
                return Found(
                    period = 1,
                    repeats = excess,
                    cutIndexInTail = runStart + opened + 1,
                )
            }
        }
        val maxP = minOf(policy.maxPeriod, n / 2)
        for (p in 1..maxP) {
            if (s[n - 1] != s[n - 1 - p]) continue
            var matched = 1
            var i = n - 2
            while (i - p >= 0 && s[i] == s[i - p]) {
                matched++
                i--
            }
            val completeLen = ((matched + p) / p) * p
            val repeats = completeLen / p
            if (repeats < policy.minRepeats(p, inCode)) continue
            if (completeLen < policy.minSpan(p, inCode)) continue
            val runStart = n - completeLen
            val unitEnd = runStart + p
            if (isIgnorableUnit(s, runStart, unitEnd)) continue
            // 保证保留偏移落在窗口内（窗口起点之后的有效内容）；窗口被裁剪过也成立。
            return Found(period = p, repeats = repeats, cutIndexInTail = unitEnd)
        }
        return null
    }

    private fun isIgnorableUnit(s: CharSequence, start: Int, end: Int): Boolean {
        var hasNonWhitespace = false
        var onlySeparator = true
        for (i in start until end) {
            val ch = s[i]
            if (ch.isWhitespace()) continue
            hasNonWhitespace = true
            if (ch !in SEPARATOR_CHARS) onlySeparator = false
        }
        return !hasNonWhitespace || onlySeparator
    }

    /** 统计 `s[0 until endExclusive]` 中还没被右括号闭合的 [opener] 数量（按配对深度计）。 */
    private fun unmatchedOpenCount(s: CharSequence, endExclusive: Int, opener: Char, closer: Char): Int {
        var depth = carriedOpens[closer] ?: 0
        for (i in 0 until endExclusive) {
            val ch = s[i]
            if (ch == opener) depth++ else if (ch == closer && depth > 0) depth--
        }
        return depth
    }

    private fun buildDetail(period: Int, repeats: Int): String =
        if (period == 1) "检测到重复字符（连续 $repeats 次）"
        else "检测到重复片段（周期 $period 字，重复 $repeats 次）"

    private fun countFences(text: String): Int {
        var count = 0
        var index = text.indexOf("```")
        while (index >= 0) {
            count++
            index = text.indexOf("```", index + 3)
        }
        return count
    }

    companion object {
        private const val MAX_TAIL = 32768
        private val SEPARATOR_CHARS = "-=|*_+:#>~\u2500\u2501\u2502\u2503".toSet()
        /** 可合法成串出现的右括号 → 对应左括号；公式、代码、JSON 里的深层嵌套会连续输出它们。 */
        private val BRACKET_PAIRS = mapOf(
            ')' to '(',
            ']' to '[',
            '}' to '{',
            '）' to '（',
            '】' to '【',
            '》' to '《',
            '」' to '「',
            '』' to '『',
            '〕' to '〔',
            '〉' to '〈',
            '］' to '［',
            '｝' to '｛',
            '⟩' to '⟨',
        )
    }
}

/**
 * 思考通道专用的流式循环检测器（正文通道继续使用 [StreamRepeatDetector]）。
 *
 * 旧做法把正文那套「任意短周期字符重复」直接搬到思考流：思考本来就会反复推敲同一句话、
 * 复述同一段代码或数字，短周期阈值再怎么放大都容易误截。这里参考两个开源实现重写：
 *
 * - p-e-w/DRY（Don't Repeat Yourself，llama.cpp、exllamav2、text-generation-webui 的 DRY 惩罚）：
 *   短 n-gram 重复是正常语言现象，只有**足够长的连续片段被原样重复**才可疑；
 * - OpenHands StuckDetector（monologue / alternating 检测）：
 *   在句子 / 换行边界切分语义单元，连续多轮出现完全相同的句子或 A-B-A-B 循环才算卡死。
 *
 * 三层判定，全部要求「重复非常多次」才触发：
 * 1. 语义段连续重复：同一句（≥[MIN_SEGMENT_CHARS] 字）连续出现 12 次，或若干句按固定周期循环 ≥8 轮；
 * 2. 长片段原文重复：长度 p 的块被原样连续复制到阈值份数（p≥64 需 10 份，24≤p<64 需 50 份，9≤p<24 需 100 份）；
 * 3. 极端短周期兜底：单个文字字符连续 1024 次；2~8 字周期重复 ≥256 次且总长 ≥2048 字。
 * 围栏代码块里的行不参与语义段判定；数学公式同样按空格屏蔽，避免把刻意堆叠的 LaTeX 压力测试公式当成循环。
 * 触发时返回与 [StreamRepeatDetector] 相同的 [RepeatTrip]，保留第一份完整内容、切掉后面的重复。
 */
class ThinkingLoopDetector(
    private val policy: OutputGuardPolicy = OutputGuardPolicy.DEFAULT,
    private val enabled: Boolean = true,
) {
    private val buffer = StringBuilder()
    /** buffer 被裁掉的前缀长度，用于把 buffer 内下标换算回通道全局偏移。 */
    private var bufferStart = 0L
    private var totalChars = 0L
    private var inCodeFence = false
    private val mathTracker = MathDelimiterTracker()
    /** 末尾最多两个字符 + 当前字符：识别被流式切块拆开的 ``` 围栏。 */
    private var fenceProbe = ""
    private val currentSegment = StringBuilder()
    private val segments = ArrayDeque<Segment>()
    private var sinceChunkCheck = 0
    private var tripped = false

    val isTripped: Boolean get() = tripped

    private data class Segment(val normalized: String, val endOffset: Long)

    private data class Found(val cutOffset: Long, val detail: String)

    fun feed(delta: String): RepeatFeedResult {
        if (!policy.enabled || !enabled || tripped || delta.isEmpty()) {
            return RepeatFeedResult(if (tripped || !policy.enabled || !enabled) "" else delta, null)
        }
        val deltaStart = totalChars
        totalChars += delta.length
        buffer.append(delta)
        trimBuffer()

        // 1) 逐字符推进围栏状态与语义段切分。
        val skipFence = policy.codeBlockMode == CodeBlockMode.SKIP
        var pos = deltaStart
        var segmentFound: Found? = null
        for (ch in delta) {
            pos++
            fenceProbe = (fenceProbe + ch).takeLast(3)
            if (fenceProbe == "```") {
                inCodeFence = !inCodeFence
                fenceProbe = ""
            }
            if (skipFence && inCodeFence) {
                // 围栏代码块内容在缓冲区里抹成空格（保持长度不变，偏移不受影响），
                // 这样后续的长片段 / 兜底扫描不会把代码里的重复当成思考循环。
                val idx = (pos - 1 - bufferStart).toInt()
                if (idx >= 0 && idx < buffer.length) buffer[idx] = ' '
                currentSegment.setLength(0)
                continue
            }
            if (mathTracker.feed(ch)) {
                // 数学公式同样抹成空格：深层嵌套 LaTeX 的重复结构是合法内容，不算复读。
                val idx = (pos - 1 - bufferStart).toInt()
                if (idx >= 0 && idx < buffer.length) buffer[idx] = ' '
                currentSegment.setLength(0)
                continue
            }
            if (ch.isSegmentBoundary()) {
                currentSegment.append(ch)
                segmentFound = registerSegment(currentSegment, pos)
                currentSegment.setLength(0)
                if (segmentFound != null) break
            } else if (currentSegment.length < MAX_SEGMENT_CHARS) {
                currentSegment.append(ch)
            } else {
                // 超长无边界段落交给长片段检测，这里丢弃积累，避免无界增长。
                currentSegment.setLength(0)
            }
        }

        // 2) 长片段原文重复 / 极端短周期兜底：每隔一小段检查一次，降低长文本下的扫描开销。
        var found = segmentFound
        if (found == null) {
            sinceChunkCheck += delta.length
            if (sinceChunkCheck >= CHUNK_CHECK_INTERVAL) {
                sinceChunkCheck = 0
                if (!(skipFence && inCodeFence)) {
                    found = findLongChunkLoop() ?: findShortCycleBackstop()
                }
            }
        }
        if (found == null) {
            return RepeatFeedResult(delta, null)
        }

        val cutGlobal = found.cutOffset
        val allowedLen = (cutGlobal - deltaStart).coerceIn(0L, delta.length.toLong()).toInt()
        tripped = true
        totalChars = cutGlobal
        val repeatTrip = RepeatTrip(
            cutOffset = cutGlobal.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            kind = OutputAnomalyKind.REPEATED_THINKING,
            detail = found.detail,
        )
        return RepeatFeedResult(delta.substring(0, allowedLen), repeatTrip)
    }

    private fun trimBuffer() {
        if (buffer.length <= MAX_BUFFER) return
        val drop = buffer.length - MAX_BUFFER
        buffer.delete(0, drop)
        bufferStart += drop
    }

    /** 注册一个完整语义段并检查连续重复 / 周期循环；段太短或纯符号时忽略。 */
    private fun registerSegment(raw: CharSequence, endOffset: Long): Found? {
        val normalized = normalizeSegment(raw)
        if (normalized.length < MIN_SEGMENT_CHARS) return null
        if (!hasMeaningfulChar(normalized)) return null
        segments.addLast(Segment(normalized, endOffset))
        while (segments.size > MAX_SEGMENTS) segments.removeFirst()
        return findSegmentLoop()
    }

    private fun findSegmentLoop(): Found? {
        val n = segments.size
        if (n == 0) return null
        // 同一句连续出现（OpenHands monologue 的流式版本）。
        val last = segments[n - 1].normalized
        var run = 1
        while (run < n && segments[n - 1 - run].normalized == last) run++
        if (run >= SAME_SEGMENT_RUN) {
            val cut = segments[n - run].endOffset
            return Found(cut, "检测到思考内容重复（同一句连续出现 $run 次）")
        }
        // 多句周期循环（OpenHands alternating 的流式版本）。
        for (period in 2..MAX_SEGMENT_PERIOD) {
            val need = period * MIN_CYCLE_REPEATS
            if (n < need) continue
            val windowStart = n - need
            var periodic = true
            for (i in period until need) {
                if (segments[windowStart + i].normalized != segments[windowStart + i - period].normalized) {
                    periodic = false
                    break
                }
            }
            if (!periodic) continue
            // 向前延伸回整个循环段的起点，触发时只保留第一轮（而不是只保留最后窗口里的一轮）。
            var from = windowStart
            while (from - period >= 0 &&
                segments[from - 1].normalized == segments[from - 1 + period].normalized
            ) {
                from--
            }
            val cycleChars = (0 until period).sumOf { segments[from + it].normalized.length }
            if (cycleChars < MIN_CYCLE_CHARS) continue
            val cut = segments[from + period - 1].endOffset
            return Found(cut, "检测到思考内容循环（周期 $period 句，重复 $MIN_CYCLE_REPEATS 轮）")
        }
        return null
    }

    /** DRY 思路：只有足够长的块被原样连续复制很多份才算循环，保留第一份。 */
    private fun findLongChunkLoop(): Found? {
        val n = buffer.length
        if (n < MIN_CHUNK * 5) return null
        val lastChar = buffer[n - 1]
        val maxP = minOf(MAX_CHUNK, n / 5)
        for (p in MIN_CHUNK..maxP) {
            val need = minChunkCopies(p)
            if (need <= 0) continue
            val span = p * need
            if (n < span) continue
            if (buffer[n - 1 - p] != lastChar) continue
            var matched = 1
            var i = n - 2
            while (i - p >= 0 && buffer[i] == buffer[i - p]) {
                matched++
                i--
            }
            val periodicLen = matched + p
            if (periodicLen < span) continue
            val copies = periodicLen / p
            val runStart = n - periodicLen
            if (!hasMeaningfulChar(buffer, runStart, runStart + p)) continue
            // 只有「最小周期就是 p」才算长片段循环：把整段同字符 / 极短周期（1~8 字）的兜底留给
            // findShortCycleBackstop 用更高阈值与保留 1 份的精确偏移处理，避免提前在 64 字处误截。
            if (minimalPeriod(buffer, runStart, runStart + p) != p) continue
            return Found(bufferStart + runStart + p, "检测到重复片段（周期 $p 字，重复 $copies 次）")
        }
        return null
    }

    /** 极端兜底：防止短周期字符死循环无限输出；阈值故意设得很高，正常思考不会碰到。 */
    private fun findShortCycleBackstop(): Found? {
        val n = buffer.length
        if (n < 2) return null
        val lastChar = buffer[n - 1]
        if (lastChar.isLetterOrDigit()) {
            var run = 1
            while (run < n && buffer[n - 1 - run] == lastChar) run++
            if (run >= SINGLE_CHAR_SPAM) {
                val start = n - run
                return Found(bufferStart + start + 1, "检测到重复字符（连续 $run 次）")
            }
        }
        for (p in 2..SHORT_PERIOD_MAX) {
            if (n < p * SHORT_PERIOD_MIN_REPEATS) continue
            if (buffer[n - 1 - p] != lastChar) continue
            var matched = 1
            var i = n - 2
            while (i - p >= 0 && buffer[i] == buffer[i - p]) {
                matched++
                i--
            }
            val periodicLen = matched + p
            val repeats = periodicLen / p
            if (repeats < SHORT_PERIOD_MIN_REPEATS || periodicLen < SHORT_PERIOD_MIN_SPAN) continue
            val runStart = n - periodicLen
            if (!hasMeaningfulChar(buffer, runStart, runStart + p)) continue
            return Found(bufferStart + runStart + p, "检测到重复片段（周期 $p 字，重复 $repeats 次）")
        }
        return null
    }

    private fun minChunkCopies(p: Int): Int = when {
        p >= 64 -> 10
        p >= 24 -> 50
        p >= 9 -> 100
        else -> 0
    }

    private fun normalizeSegment(raw: CharSequence): String {
        val sb = StringBuilder(raw.length)
        var pendingSpace = false
        for (ch in raw) {
            if (ch.isWhitespace()) {
                if (sb.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun hasMeaningfulChar(s: CharSequence, start: Int = 0, end: Int = s.length): Boolean {
        for (i in start until end) {
            if (s[i].isLetterOrDigit()) return true
        }
        return false
    }

    /** 返回子段 `s[start until end)` 的最小周期（整段同字符时为 1，无更小周期时为段长）。 */
    private fun minimalPeriod(s: CharSequence, start: Int, end: Int): Int {
        val len = end - start
        for (d in 1..len / 2) {
            if (len % d != 0) continue
            var same = true
            for (i in start + d until end) {
                if (s[i] != s[i - d]) {
                    same = false
                    break
                }
            }
            if (same) return d
        }
        return len
    }

    private fun Char.isSegmentBoundary(): Boolean =
        this == '\n' || this == '。' || this == '！' || this == '？' || this == '!' || this == '?' ||
            this == '；' || this == ';' || this == '.' || this == '…'

    companion object {
        private const val MAX_BUFFER = 65536
        private const val MAX_SEGMENT_CHARS = 4096
        private const val MIN_SEGMENT_CHARS = 8
        private const val MAX_SEGMENTS = 64
        private const val SAME_SEGMENT_RUN = 12
        private const val MAX_SEGMENT_PERIOD = 6
        private const val MIN_CYCLE_REPEATS = 8
        private const val MIN_CYCLE_CHARS = 24
        private const val CHUNK_CHECK_INTERVAL = 32
        private const val MIN_CHUNK = 9
        private const val MAX_CHUNK = 4096
        private const val SINGLE_CHAR_SPAM = 1024
        private const val SHORT_PERIOD_MAX = 8
        private const val SHORT_PERIOD_MIN_REPEATS = 256
        private const val SHORT_PERIOD_MIN_SPAN = 2048
    }
}