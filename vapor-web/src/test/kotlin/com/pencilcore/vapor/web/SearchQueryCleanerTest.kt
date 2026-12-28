// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchQueryCleanerTest {

    @Test
    fun stripsPolitePrefixesPunctuationAndQuestionWords() {
        assertEquals("上海迪士尼门票", SearchQueryCleaner.clean("请问帮我搜一下上海迪士尼门票多少钱？"))
        assertEquals("上海天气", SearchQueryCleaner.clean("你好，上海天气怎么样？"))
        assertEquals("Kotlin 2.2 的新特性", SearchQueryCleaner.clean("帮我查一下 Kotlin 2.2 的新特性是什么？"))
        assertEquals("2026年诺贝尔物理学奖", SearchQueryCleaner.clean("我想问一下2026年诺贝尔物理学奖是谁"))
        assertEquals("北京到上海的高铁票", SearchQueryCleaner.clean("请帮我找一下北京到上海的高铁票"))
        assertEquals("上海迪士尼门票价格", SearchQueryCleaner.clean("上海迪士尼门票价格是多少"))
    }

    @Test
    fun keepsWellFormedQueriesUntouched() {
        assertEquals("上海 天气", SearchQueryCleaner.clean("上海 天气"))
        assertEquals("site:gov.cn 上海 高考 报名", SearchQueryCleaner.clean("site:gov.cn 上海 高考 报名"))
        assertEquals("\"Kotlin 2.2\" release notes", SearchQueryCleaner.clean("\"Kotlin 2.2\" release notes"))
        assertEquals("OPPO Find X8 值得买", SearchQueryCleaner.clean("OPPO Find X8 值得买吗"))
        // 正常词不以单字「搜 / 查 / 请」开头被误剥（只剥「搜索算法」末尾的疑问短语，开头的「搜索」保留）
        assertEquals("搜索算法", SearchQueryCleaner.clean("搜索算法 有哪些"))
        assertEquals("查尔斯顿 天气", SearchQueryCleaner.clean("查尔斯顿 天气"))
    }

    @Test
    fun stripsWrappingQuotesButKeepsInnerQuotes() {
        assertEquals("上海 迪士尼 门票", SearchQueryCleaner.clean("“上海 迪士尼 门票？”"))
        assertEquals("上海 迪士尼 门票", SearchQueryCleaner.clean("\"上海 迪士尼 门票\""))
    }

    @Test
    fun collapsesWhitespaceAndFullWidthSpaces() {
        assertEquals("上海 天气", SearchQueryCleaner.clean("  上海\u3000\u3000天气  "))
        assertEquals("上海 天气", SearchQueryCleaner.clean("上海，天气"))
    }

    @Test
    fun returnsEmptyWhenOnlyFiller() {
        assertEquals("", SearchQueryCleaner.clean("请问"))
        assertEquals("", SearchQueryCleaner.clean("请问一下"))
        assertEquals("", SearchQueryCleaner.clean("？？"))
        assertEquals("", SearchQueryCleaner.clean("   "))
    }

    @Test
    fun cleanIsIdempotent() {
        val samples = listOf(
            "请问帮我搜一下上海迪士尼门票多少钱？",
            "你好，上海天气怎么样？",
            "帮我查一下 Kotlin 2.2 的新特性是什么？",
            "“上海 迪士尼 门票？”",
        )
        for (sample in samples) {
            val once = SearchQueryCleaner.clean(sample)
            assertEquals(once, SearchQueryCleaner.clean(once))
        }
    }
}