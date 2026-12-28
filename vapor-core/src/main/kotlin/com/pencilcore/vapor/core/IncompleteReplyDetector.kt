// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

/**
 * 「模型正常停止（finish_reason=stop）但回复明显没写完」的启发式判断。
 *
 * 实测有些模型会先说一句「答案是 D。点击 D 选项继续：」然后直接 stop，却没有真正发出工具调用；
 * 还有些会停在没闭合的代码块 / 公式 / 括号里，或结尾挂在一个连接词上，用户看到的就是话说到
 * 一半被截断、也没有任何提示。这里只根据正文末尾的结构与词汇判断是不是半句话，命中后由 Agent
 * 循环自动续跑一轮，或在收尾时给用户一个带「继续 / 重试」的通知。
 */
object IncompleteReplyDetector {
    /** 末尾为这些符号时，几乎都在等下文（列举、点击、下一步操作）。 */
    private val TRAILING_CHARS = setOf('：', ':', '，', ',', '、', '；', ';', '→')

    /** 结尾是这些左括号 / 左引号，说明刚开口就断了。 */
    private val TRAILING_OPENERS = setOf('（', '(', '【', '[', '{', '「', '『', '《', '“', '‘')

    /** 末尾为这些片段时，同样表示话还没说完。 */
    private val TRAILING_FRAGMENTS = listOf("…", "...", "——", "->", "=>")

    /** Markdown 的行内强调 / 代码包装符号：只剥末尾，不影响正文判断。 */
    private val WRAPPER_CHARS = setOf('*', '_', '`', '~')

    /** 行尾可安全剥掉的收尾符号（右引号、右括号）。 */
    private val CLOSING_CHARS = setOf(
        '"', '”', '’', '\'', '）', ')', '】', ']', '}', '」', '』', '》',
    )

    /** 括号 / 引号配对：任一左多于右，说明断在结构中间。 */
    private val BRACKET_PAIRS = listOf(
        '（' to '）',
        '(' to ')',
        '【' to '】',
        '[' to ']',
        '{' to '}',
        '「' to '」',
        '『' to '』',
        '《' to '》',
        '“' to '”',
        '‘' to '’',
    )

    /** 结尾悬空的连接词 / 介词（中文）：后面显然还欠成分。只收多字词，避免「总和 / 参与」这类名词误伤。 */
    private val DANGLING_CN = listOf(
        "因为", "所以", "但是", "不过", "然后", "接着", "而且", "并且", "或者", "以及",
        "如果", "虽然", "尽管", "对于", "关于", "包括", "比如", "例如", "首先", "其次",
        "另外", "此外", "否则", "于是", "因此", "从而", "以便", "不仅", "而是", "就是",
        "还有", "那么", "既然", "只要", "只有", "除非", "无论", "不管", "譬如", "诸如",
        "甚至", "尤其",
    )

    /** 结尾悬空的英文虚词（整词匹配）。 */
    private val DANGLING_EN = setOf(
        "a", "an", "the", "and", "or", "but", "of", "to", "in", "on", "at", "by", "for",
        "with", "from", "as", "that", "which", "if", "because", "than", "then", "into",
        "onto", "about", "will", "would", "can", "could", "should", "may", "might", "must",
    )

    private val LAST_WORD = Regex("[A-Za-z]+$")

    /** 成对行内代码（`…`）；行内代码里的符号不参与括号 / 公式 / 粗体统计。 */
    private val INLINE_CODE = Regex("`[^`\\n]*`")

    fun looksUnfinished(text: String): Boolean {
        var tail = text.trimEnd()
        if (tail.isEmpty()) return false
        // 先看结构：没闭合的代码块 / 公式块 / 粗体 / 括号，说明断在中间。
        if (hasUnclosedStructure(tail)) return true
        // 去掉结尾闭合的代码块围栏（``` 单独成行），否则 "…继续：\n```" 的最后一个字符是 `。
        while (true) {
            val lastBreak = tail.lastIndexOf('\n')
            val lastLine = (if (lastBreak >= 0) tail.substring(lastBreak + 1) else tail).trim()
            if (lastLine.length >= 3 && lastLine.all { it == '`' || it == '~' }) {
                tail = if (lastBreak >= 0) tail.substring(0, lastBreak).trimEnd() else ""
            } else {
                break
            }
        }
        if (tail.isEmpty()) return false
        // 取最后一个非空行，剥掉行尾的强调 / 代码标记与右引号、右括号等收尾符号后再看标点。
        val lines = tail.lines()
        val lastLine = lines.lastOrNull { it.isNotBlank() }?.trimEnd() ?: return false
        // 以行内代码收尾时，末尾的英文词是代码里的标识符 / 关键字，不参与虚词判断。
        val endsWithInlineCode = lastLine.endsWith('`')
        var stripped = lastLine.trimEnd { it in WRAPPER_CHARS || it.isWhitespace() }
        stripped = stripped.trimEnd { ch -> ch in CLOSING_CHARS }
        if (stripped.isEmpty()) return false
        if (TRAILING_FRAGMENTS.any { stripped.endsWith(it) }) return true
        if (stripped.last() in TRAILING_CHARS || stripped.last() in TRAILING_OPENERS) return true
        if (!endsWithInlineCode) {
            if (DANGLING_CN.any { stripped.endsWith(it) }) return true
            LAST_WORD.find(stripped)?.value?.lowercase()?.let { if (it in DANGLING_EN) return true }
        }
        return false
    }

    /** 结尾是这些时表示话已经收尾（给出了结果 / 完成了动作），不是「只说要去做」。 */
    private val COMPLETION_ENDINGS = listOf(
        "了", "啦", "喽", "咯", "完成", "完毕", "搞定", "成功", "结束", "好了", "已", "已经",
        "结论", "答案", "结果", "查到", "找到", "看到", "拿到", "得出",
    )

    /** 面向用户的建议 / 提议句式：是让用户自己决定，不是模型宣布自己要去操作（如「需要我再帮你翻订单，就直说啊」）。 */
    private val ADVICE_MARKERS = listOf(
        "你可以", "您可以", "你试试", "你可以先", "您先", "建议你", "建议您", "不妨", "要不要", "的话可以", "你自己",
        "需要我", "要我", "就直说", "告诉我", "叫我", "喊我", "随时",
    )

    /** 动作动词：只有「意图词 + 动作」才算宣布下一步行动，避免把「这就是答案」误判成「这就去查」。 */
    private const val ACTION_VERBS =
        "查|看|试|读|抓|找|点|打开|下载|登录|进入|搜|问|写|跑|测|观察|操作|确认|检查|整理|翻|用|做|处理|弄|帮|建|装|调|改|发|填|刷新|重试|执行"

    /** 第一人称 / 句首的「马上要动手」说法（如「先查查浏览器叫什么名字」「本小姐这就点登录去」）。 */
    private val ACTION_INTENT = Regex(
        "(?:这就|马上|立刻|立即|接下来|下一步|再去|然后去)(?:去|来|再)?(?:$ACTION_VERBS)" +
            "|让(?:我|本小姐|咱)[^。！？!?，,你您不没别\\n]{0,10}(?:$ACTION_VERBS)" +
            "|(?:我|本小姐|咱)(?:这?就|先|再|要|来|去|马上|立刻|准备|开始)[^。！？!?，,你您不没别\\n]{0,10}(?:$ACTION_VERBS)" +
            "|(?<![你您])先(?:去|来|再)?(?:$ACTION_VERBS)",
    )

    /** 英文的同类说法（Let me check… / I'll open…）。 */
    private val ACTION_INTENT_EN = Regex(
        "\\b(?:let me|i'll|i will|i'm going to|i am going to|i'm gonna|next,? i(?:'ll| will)?)\\s+" +
            "(?:just\\s+|now\\s+)?(?:check|look|see|open|search|read|find|try|click|tap|type|fetch|load|query|verify|test|inspect|run|navigate|visit|log ?in|go)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** 英文的完成语气结尾（Done. / Found it. / Completed.）。 */
    private val COMPLETION_ENDINGS_EN = listOf("done", "finished", "complete", "completed", "found", "success")

    /**
     * 句末分隔：中文句末标点 / 波浪号 / 换行，以及英文句点（只在后面是空白或行尾时断句，
     * 避免切开 3.5、v1.2 这类小数 / 版本号）。必须按完整句末切最后一句，
     * 否则一整段英文会被当成一句，前面的「I'll look forward to it」也会把普通回复误判成「宣布下一步」。
     */
    private val SENTENCE_BREAK = Regex("[\\n。！？!?；;～~]+|\\.(?=\\s|$)")

    /** 英文里带动作词但不是「宣布马上操作」的惯用搭配；匹配前先抹掉，避免 I'll look forward to it 之类误报。 */
    private val EN_NON_ACTION_PHRASES = Regex("\\b(?:look forward to|see you|go for it)\\b", RegexOption.IGNORE_CASE)

    /**
     * 模型正常停止（stop）但只说了「下一步要做什么」（如「先查查浏览器叫什么名字～」），
     * 并没有真正发出工具调用，也没有给出最终答复。
     *
     * 实测有些模型会在工具调用前只吐一句口头预告就停下，界面上任务像「突然中断」一样没了下文。
     * 这里只根据最后一句的意图词与动作词判断：问句（在向用户确认）、建议用户去做、
     * 已带完成语气的结尾都不算，避免打断正常的最终回复。
     */
    fun announcesAction(text: String): Boolean {
        val tail = text.trimEnd()
        if (tail.isEmpty()) return false
        // 结尾在问用户：不是「只说不做」。
        if (tail.last() == '？' || tail.last() == '?') return false
        // 只看最后一句（按完整句末标点 / 换行切）；前面说过的内容不算数。
        val lastClause = SENTENCE_BREAK.split(tail)
            .lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (lastClause.isEmpty()) return false
        var stripped = lastClause.trimEnd {
            it in WRAPPER_CHARS || it.isWhitespace() || it == '～' || it == '。' || it == '.' || it == '!' || it == '！'
        }
        stripped = stripped.trimEnd { ch -> ch in CLOSING_CHARS }
        if (stripped.isEmpty()) return false
        if ('？' in stripped || '?' in stripped) return false
        if (ADVICE_MARKERS.any { stripped.contains(it) }) return false
        if (COMPLETION_ENDINGS.any { stripped.endsWith(it) }) return false
        val lower = stripped.lowercase()
        if (COMPLETION_ENDINGS_EN.any { lower.endsWith(" $it") || lower == it || lower.endsWith(".$it") || lower.endsWith("!$it") }) return false
        val englishScan = EN_NON_ACTION_PHRASES.replace(stripped, " ")
        return ACTION_INTENT.containsMatchIn(stripped) || ACTION_INTENT_EN.containsMatchIn(englishScan)
    }

    /**
     * 结构未闭合检查：
     * - 成对围栏代码块少一个闭合围栏（块内代码不参与后续括号 / 公式统计，避免代码符号误报）；
     * - `$$` 显示公式、`**` 粗体出现奇数次；
     * - 括号 / 引号左多于右。
     */
    private fun hasUnclosedStructure(text: String): Boolean {
        val prose = StringBuilder()
        var fenceChar: Char? = null
        var fenceLen = 0
        for (line in text.lineSequence()) {
            val trimmed = line.trimStart()
            val first = trimmed.firstOrNull()
            var run = 0
            if (first == '`' || first == '~') {
                while (run < trimmed.length && trimmed[run] == first) run++
            }
            if (fenceChar == null) {
                if (run >= 3) {
                    val rest = trimmed.substring(run).trim()
                    // 反引号围栏的 info 字符串里不能再出现反引号（否则是行内代码，不是围栏）。
                    if (!(first == '`' && rest.contains('`'))) {
                        fenceChar = first
                        fenceLen = run
                        prose.append('\n')
                        continue
                    }
                }
                prose.append(line).append('\n')
            } else {
                // 块内代码原样跳过；只有同字符、长度不小于开围栏、且不带 info 串的行才算闭合。
                if (first == fenceChar && run >= fenceLen && trimmed.substring(run).trim().isEmpty()) {
                    fenceChar = null
                    fenceLen = 0
                }
                prose.append('\n')
            }
        }
        if (fenceChar != null) return true

        val plain = INLINE_CODE.replace(prose.toString()) { " " }
        if (countOf(plain, "$$") % 2 == 1) return true
        if (countOf(plain, "**") % 2 == 1) return true
        for ((open, close) in BRACKET_PAIRS) {
            if (plain.count { it == open } > plain.count { it == close }) return true
        }
        // 最后一行有没闭合的行内代码：成对的已在上面的正则里换成空格，剩下的反引号出现奇数次即未闭合。
        val plainLastLine = plain.lines().lastOrNull { it.isNotBlank() } ?: return false
        return plainLastLine.count { it == '`' } % 2 == 1
    }

    private fun countOf(text: String, needle: String): Int {
        var count = 0
        var index = 0
        while (true) {
            val found = text.indexOf(needle, index)
            if (found < 0) return count
            count++
            index = found + needle.length
        }
    }
}