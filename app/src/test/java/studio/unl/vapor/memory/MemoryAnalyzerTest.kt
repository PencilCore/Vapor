// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.knowledge.BuiltinTags

class MemoryAnalyzerTest {
    private val ledger = BuiltinTags.ledger

    @Test
    fun parsesTaggedLedgerAnalysis() {
        val raw = """
            {"tag":"记账","items":[{"amount":"32","merchant":"xx面馆","content":"午饭","category":"餐饮","location":"徐汇"}],"summary":"午餐支出 32 元，餐饮分类","keywords":["午饭","餐饮"]}
        """.trimIndent()
        val result = MemoryAnalyzer.parse(raw, listOf(ledger))
        assertNotNull(result)
        assertEquals("记账", result!!.tag)
        assertEquals(1, result.items.size)
        assertEquals("32", result.items[0]["amount"])
        assertEquals("xx面馆", result.items[0]["merchant"])
        assertEquals("餐饮", result.items[0]["category"])
        assertEquals("午餐支出 32 元，餐饮分类", result.summary)
        assertEquals(listOf("午饭", "餐饮"), result.keywords)
    }

    @Test
    fun parsesFencedJsonWithMultipleItemsAndFiltersUnknownKeys() {
        val raw = """
            ```json
            {"tag":"记账","items":[{"amount":"12","category":"餐饮","hallucinated":"x"},{"amount":"8","category":"交通"}],"summary":"两笔消费","keywords":"早餐, 地铁"}
            ```
        """.trimIndent()
        val result = MemoryAnalyzer.parse(raw, listOf(ledger))
        assertNotNull(result)
        assertEquals("记账", result!!.tag)
        assertEquals(2, result.items.size)
        assertEquals("12", result.items[0]["amount"])
        assertTrue(!result.items[0].containsKey("hallucinated"))
        assertEquals("交通", result.items[1]["category"])
        assertEquals(listOf("早餐", "地铁"), result.keywords)
    }

    @Test
    fun unknownTagBecomesNullAndKeepsNoItems() {
        val raw = """{"tag":"灵感","items":[{"amount":"1"}],"summary":"随手记一句","keywords":[]}"""
        val result = MemoryAnalyzer.parse(raw, listOf(ledger))
        assertNotNull(result)
        assertNull(result!!.tag)
        assertTrue(result.items.isEmpty())
        assertEquals("随手记一句", result.summary)
        assertEquals("灵感", result.rawTag)
    }

    @Test
    fun summaryFallsBackToTemplateHeadlineWhenMissing() {
        val raw = """{"tag":"记账","items":[{"amount":"25","category":"餐饮","merchant":"麦当劳"}],"keywords":[]}"""
        val result = MemoryAnalyzer.parse(raw, listOf(ledger))
        assertNotNull(result)
        assertEquals("记账", result!!.tag)
        assertTrue(result.summary.contains("¥25"))
        assertTrue(result.summary.contains("餐饮"))
    }

    @Test
    fun fallsBackToPlainTextSummary() {
        val result = MemoryAnalyzer.parse("这是一段没有 JSON 的整理结果\n第二行")
        assertNotNull(result)
        assertNull(result!!.tag)
        assertTrue(result.items.isEmpty())
        assertTrue(result.summary.startsWith("这是一段没有 JSON"))
    }

    @Test
    fun blankOrMissingSummaryReturnsNull() {
        assertNull(MemoryAnalyzer.parse("   "))
        assertNull(MemoryAnalyzer.parse("{\"tag\":\"记账\",\"items\":[{\"amount\":\"1\"}]}"))
        assertNull(MemoryAnalyzer.parse("{\"tag\":\"记账\",\"keywords\":[\"x\"]}"))
    }

    @Test
    fun tagWithoutTemplateIsAcceptedAsIs() {
        val raw = """{"tag":"体重","items":[{"weight":"72.5"}],"summary":"体重 72.5kg"}"""
        val result = MemoryAnalyzer.parse(raw)
        assertEquals("体重", result!!.tag)
        assertEquals("72.5", result.items[0]["weight"])
    }
}