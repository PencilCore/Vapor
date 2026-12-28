// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

/**
 * 搜索词清洗：把模型写进 `query` 的整句话机械整理成「搜索框里会输入的样子」，再交给搜索后端。
 *
 * 模型常见的毛病是把用户原话连寒暄带问号整句塞进来（「请问帮我查一下上海迪士尼门票多少钱？」），
 * 这里只做与语义无关的清理：剥掉成对包裹的引号 / 括号 → 句读和全角标点转空格 → 去开头的寒暄、
 * 请求、搜索动作短语 → 去结尾的语气词和疑问短语 → 合并空白。不改写词语、不翻译、不猜实体；
 * 清完为空就返回空串，由调用方退回「需要 query」的错误提示让模型重写。
 * 真正教模型怎么写关键词靠 web_search 的 description 与联网政策（webPolicy），这里只是兜底。
 */
internal object SearchQueryCleaner {

    private val WHITESPACE = Regex("[\\s\\u3000]+")

    /** 句读与全角标点转空格；保留 ASCII 的 `:`（site: 等操作符）、`-`、`.` 和句子内部的引号。 */
    private val PUNCTUATION = Regex("[？?！!。，,；;：、~～…]+")

    private val SEPARATORS = "，,：:、；;。.！!？?~～…".toSet()

    /**
     * 开头的寒暄 / 请求 / 搜索动作短语，长词在前。
     * 只收多字短语：单字「请 / 搜 / 查」会误伤「请柬」「搜索算法」「查尔斯顿」这类正常查询词；
     * 英文短语自带尾随空格，避免「hi」误伤「hi-fi」。
     */
    private val LEADING_PHRASES: List<String> = listOf(
        "你好", "您好", "哈喽",
        "请问一下", "请问",
        "请帮我搜一下", "请帮我查一下", "请帮我找一下", "请帮我", "麻烦帮我",
        "能不能帮我", "可以帮我", "你能帮我",
        "我想请问一下", "我想请问", "我想问一下", "我想问", "我想知道", "我想了解", "我想搜一下", "我想搜",
        "想知道", "想了解",
        "帮我搜索一下", "帮我搜一下", "帮我搜一搜", "帮我搜搜", "帮我搜索", "帮我搜",
        "帮我查一查", "帮我查一下", "帮我查查", "帮我查", "帮我找一下", "帮我找", "帮我看看", "帮我",
        "帮忙搜一下", "帮忙查一下", "帮忙",
        "给我搜一下", "给我查一下", "给我搜", "给我查",
        "搜索一下", "搜一下", "搜一搜", "搜搜", "搜下",
        "查询一下", "查一查", "查一下", "查查", "查下",
        "找一下", "找一找", "找找", "看一下", "看看",
        "please ", "hello ", "hi ", "hey ",
    ).sortedByDescending { it.length }

    /** 结尾的语气词与疑问短语，长词在前。只在词尾剥；剥完剩空就不剥。 */
    private val TRAILING_PHRASES: List<String> = listOf(
        "怎么样", "怎么办", "怎么回事", "怎么弄", "是怎样的", "是怎么", "是什么", "是啥",
        "是多少", "有哪些", "有什么", "为什么", "在哪里", "在哪", "多少钱", "多少",
        "如何", "怎样", "是谁", "吗", "呢", "啊", "呀", "吧", "嘛", "啦",
    ).sortedByDescending { it.length }

    fun clean(raw: String): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""
        text = stripEdges(text)
        text = collapse(PUNCTUATION.replace(text, " "))
        if (text.isEmpty()) return ""
        text = stripLeading(text)
        text = stripTrailing(text)
        return collapse(stripEdges(text))
    }

    private fun collapse(text: String): String = WHITESPACE.replace(text, " ").trim()

    private fun stripEdges(input: String): String {
        var start = 0
        var end = input.length
        while (start < end && isEdge(input[start])) start++
        while (end > start && isEdge(input[end - 1])) end--
        // 只剥成对包裹的引号 / 括号：`"Kotlin 2.2" release notes` 里的内部引号要保留。
        while (start < end && isPair(input[start], input[end - 1])) {
            val inner = input.substring(start + 1, end - 1)
            if (inner.isEmpty() || inner.contains(input[start])) break
            start++
            end--
            while (start < end && isEdge(input[start])) start++
            while (end > start && isEdge(input[end - 1])) end--
        }
        return input.substring(start, end)
    }

    private fun isEdge(ch: Char): Boolean = ch.isWhitespace() || ch in SEPARATORS

    private fun isPair(open: Char, close: Char): Boolean = when (open) {
        '"' -> close == '"'
        '\'' -> close == '\''
        '`' -> close == '`'
        '“' -> close == '”'
        '‘' -> close == '’'
        '「' -> close == '」'
        '『' -> close == '』'
        '《' -> close == '》'
        '(' -> close == ')'
        '（' -> close == '）'
        '[' -> close == ']'
        '【' -> close == '】'
        else -> false
    }

    private fun stripLeading(input: String): String {
        var text = input
        while (true) {
            val phrase = LEADING_PHRASES.firstOrNull { text.startsWith(it, ignoreCase = true) } ?: return text
            val rest = text.substring(phrase.length).trimStart { it.isWhitespace() || it in SEPARATORS }
            if (rest.isEmpty()) return ""
            text = rest
        }
    }

    private fun stripTrailing(input: String): String {
        var text = input.trimEnd()
        while (true) {
            val phrase = TRAILING_PHRASES.firstOrNull { text.endsWith(it) } ?: return text
            val rest = text.substring(0, text.length - phrase.length)
                .trimEnd { it.isWhitespace() || it in SEPARATORS }
            if (rest.isEmpty()) return text
            text = rest
        }
    }
}