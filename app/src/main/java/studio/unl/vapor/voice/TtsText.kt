// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

/**
 * 朗读前的文本处理：把 Markdown / LaTeX 清洗成适合 TTS 朗读的纯文本，并按句切块，
 * 让第一句尽快出声，也方便随时打断。
 */
object TtsText {
    private val fencedCode = Regex("```[\\s\\S]*?```")
    private val displayMathDollar = Regex("\\$\\$[\\s\\S]*?\\$\\$")
    private val displayMathBracket = Regex("\\\\\\[[\\s\\S]*?\\\\]")
    private val displayMathParen = Regex("\\\\\\([\\s\\S]*?\\\\\\)")
    private val inlineMath = Regex("\\$[^$\\n]+\\$")
    private val image = Regex("!\\[[^\\]]*\\]\\([^)]*\\)")
    private val link = Regex("\\[([^\\]]+)\\]\\([^)]*\\)")
    private val htmlTag = Regex("<[^>]+>")
    private val heading = Regex("(?m)^#{1,6}\\s*")
    private val blockquote = Regex("(?m)^>\\s?")
    private val unorderedList = Regex("(?m)^\\s*[-*+]\\s+")
    private val orderedList = Regex("(?m)^\\s*\\d+[.)、]\\s+")
    private val tableDivider = Regex("(?m)^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")
    private val horizontalRule = Regex("(?m)^\\s*([-*_]\\s*){3,}$")
    private val emphasis = Regex("[*_~`]+")
    private val spaces = Regex("[ \\t\\u00A0]+")
    private val newlines = Regex("\\s*\\n\\s*")

    /** 朗读时跳过的成对括号：圆括号 （） / ()、方括号 【】 / []，支持嵌套。 */
    private val bracketOpenToClose = mapOf('（' to '）', '(' to ')', '【' to '】', '[' to ']')
    private val bracketClosers = bracketOpenToClose.values.toSet()

    /** 清洗成适合朗读的纯文本：去掉代码块、公式、链接地址等符号，保留可读文字；括号里的内容不读。 */
    fun toSpeakable(markdown: String): String {
        var text = markdown.replace("\r\n", "\n").replace('\r', '\n')
        text = fencedCode.replace(text, "\n")
        text = displayMathDollar.replace(text, " ")
        text = displayMathBracket.replace(text, " ")
        text = displayMathParen.replace(text, " ")
        text = inlineMath.replace(text, " ")
        text = image.replace(text, "")
        text = link.replace(text, "$1")
        text = htmlTag.replace(text, " ")
        text = tableDivider.replace(text, "")
        text = horizontalRule.replace(text, "")
        text = heading.replace(text, "")
        text = blockquote.replace(text, "")
        text = unorderedList.replace(text, "")
        text = orderedList.replace(text, "")
        text = text.replace('|', '，')
        text = emphasis.replace(text, "")
        // 括号清洗放在链接 / 图片 / 公式 / 强调之后：链接的 (url) 已经去掉，这里的括号只可能是正文里的批注、补充说明。
        text = stripBracketed(text)
        text = spaces.replace(text, " ")
        text = newlines.replace(text, "\n").trim()
        return text
    }

    /**
     * 去掉括号及其中的内容（（）、()、【】、[]，支持嵌套），只留括号外的文字。
     * 未闭合的括号从该左括号起一直丢到文本末尾，避免把半截批注读出来。
     */
    fun stripBracketed(text: String): String {
        val out = StringBuilder(text.length)
        var depth = 0
        for (c in text) {
            if (c in bracketOpenToClose) {
                depth++
            } else if (c in bracketClosers) {
                if (depth > 0) depth-- else out.append(c)
            } else if (depth == 0) {
                out.append(c)
            }
        }
        return out.toString()
    }

    /**
     * 实时朗读用：返回 [raw] 在 [from]..[end) 区间内如果存在未闭合括号时，最外层那个左括号的位置；
     * 括号都已闭合时返回 [end]。这样边生成边朗读会等右括号到了再整段跳过，不会先读半个括号里的字。
     */
    fun safeEndOutsideBrackets(raw: String, from: Int, end: Int): Int {
        var depth = 0
        var firstOpen = -1
        for (i in from until end) {
            val c = raw[i]
            if (c in bracketOpenToClose) {
                if (depth == 0) firstOpen = i
                depth++
            } else if (c in bracketClosers && depth > 0) {
                depth--
            }
        }
        return if (depth > 0 && firstOpen >= from) firstOpen else end
    }

    /**
     * 实时朗读用：在 [raw] 的 [from]..[end) 区间里，找最后一个位于括号外的 [targets] 字符，
     * 返回它之后的位置（下标 +1）；没有则返回 -1。括号内的句读不参与断句。
     */
    fun lastBracketAwareCut(raw: String, from: Int, end: Int, targets: Set<Char>): Int {
        var depth = 0
        var last = -1
        for (i in from until end) {
            val c = raw[i]
            if (c in bracketOpenToClose) {
                depth++
            } else if (c in bracketClosers) {
                if (depth > 0) depth--
            } else if (depth == 0 && c in targets) {
                last = i + 1
            }
        }
        return last
    }

    /**
     * 按句切块：优先在句末标点（。！？；!?;…）后断开；没有句末标点的长句在逗号 / 顿号 / 空格处
     * 或达到 [maxChars] 时切分。
     *
     * 换行不单独断句：两侧文本会被拼成同一句连续朗读，避免逐行硬切成独立音频造成「像被截断」的听感。
     */
    fun splitForSpeech(text: String, maxChars: Int = 48): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        val sentenceEnders = setOf('。', '！', '？', '；', '!', '?', ';', '…')
        val softBreaks = setOf('，', '、', ',', '：', ':', ' ')
        val chunks = ArrayList<String>()
        val current = StringBuilder()
        fun joinAcrossNewline() {
            val last = current.lastOrNull() ?: return
            if (last in sentenceEnders || last in softBreaks || last == '，') return
            // 中文等非 ASCII 行尾补逗号形成自然停顿；英文单词之间补空格，避免单词粘连。
            current.append(if (last.code < 128 && last.isLetterOrDigit()) ' ' else '，')
        }
        for (ch in clean) {
            if (ch == '\n') {
                joinAcrossNewline()
                continue
            }
            current.append(ch)
            if (ch in sentenceEnders) {
                chunks.add(current.toString().trim())
                current.setLength(0)
            } else if (current.length >= maxChars && ch in softBreaks) {
                chunks.add(current.toString().trim())
                current.setLength(0)
            } else if (current.length >= maxChars * 2) {
                chunks.add(current.toString().trim())
                current.setLength(0)
            }
        }
        if (current.isNotBlank()) chunks.add(current.toString().trim())
        return chunks.filter { it.any { c -> c.isLetterOrDigit() } }
    }

    /** 把换行拼成连续语流：行尾已有标点/空格直接拼接；中文等非 ASCII 行尾补逗号；英文单词间补空格。 */
    private fun joinLinesForSpeech(text: String): String {
        val out = StringBuilder()
        val sentenceEnders = setOf('。', '！', '？', '；', '!', '?', ';', '…')
        val softBreaks = setOf('，', '、', ',', '：', ':', ' ', '；', ';')
        for (ch in text.trim()) {
            if (ch == '\n' || ch == '\r') {
                val last = out.lastOrNull() ?: continue
                if (last in sentenceEnders || last in softBreaks) continue
                out.append(if (last.code < 128 && last.isLetterOrDigit()) ' ' else '，')
            } else {
                out.append(ch)
            }
        }
        return out.toString()
    }

    /** 只按句末标点拆成句子（标点保留在句尾），逗号 / 顿号 / 换行都不切。 */
    private fun splitSentences(text: String): List<String> {
        val enders = setOf('。', '！', '？', '；', '!', '?', ';', '…')
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in text) {
            sb.append(ch)
            if (ch in enders) {
                val sentence = sb.toString().trim()
                if (sentence.isNotEmpty()) out.add(sentence)
                sb.setLength(0)
            }
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }

    /**
     * 整段合成引擎（ZONOS3-Mini 等）专用切分：短文本整段一次请求，标点 / 换行都不单独切块，
     * 避免逐句推理导致语气重置、句间静音与播放断流；超过 [maxChars] 字时才按句子打包成大块。
     */
    fun splitForUtterance(text: String, maxChars: Int = 420): List<String> {
        val joined = joinLinesForSpeech(text)
        if (joined.isBlank()) return emptyList()
        val softBreaks = setOf('，', '、', ',', '：', ':', ' ', '；', ';')
        val chunks = ArrayList<String>()
        val current = StringBuilder()
        fun flush() {
            val part = current.toString().trim()
            if (part.isNotEmpty()) chunks.add(part)
            current.setLength(0)
        }
        for (raw in splitSentences(joined)) {
            var sentence = raw
            // 单句过长（连续没有句末标点）时退到逗号 / 空格处切，兜底硬切。
            while (sentence.length > maxChars * 2) {
                var cut = -1
                val from = (maxChars / 2).coerceAtMost(sentence.length - 1)
                val to = maxChars.coerceAtMost(sentence.length - 1)
                for (i in to downTo from) {
                    if (sentence[i] in softBreaks) {
                        cut = i + 1
                        break
                    }
                }
                if (cut <= 0) cut = maxChars
                flush()
                chunks.add(sentence.substring(0, cut).trim())
                sentence = sentence.substring(cut).trim()
            }
            if (sentence.isEmpty()) continue
            if (current.isNotEmpty() && current.length + sentence.length > maxChars) flush()
            val prev = current.lastOrNull()
            val next = sentence.firstOrNull()
            if (prev != null && next != null && prev.code < 128 && next.code < 128 &&
                next.isLetterOrDigit() && (prev.isLetterOrDigit() || prev in ".!?;,")
            ) {
                current.append(' ')
            }
            current.append(sentence)
        }
        flush()
        return chunks.filter { part -> part.any { it.isLetterOrDigit() } }
    }
}