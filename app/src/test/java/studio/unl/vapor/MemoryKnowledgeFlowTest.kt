// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.knowledge.BuiltinTags
import studio.unl.vapor.memory.MemoryAnalyzer
import studio.unl.vapor.memory.resolveAutoKnowledgeFlag

/**
 * 「闪记命中标签 → 自动记入知识库」链路的回归测试：
 * 1. 字段名写成中文 label / 大小写不同时仍能对齐到模板 key，不会把 items 滤空；
 * 2. 自动记入开关的迁移规则：旧键开着、新键残留关着的老机器会被纠正为开，修过一次后尊重用户手动关闭。
 */
class MemoryKnowledgeFlowTest {

    @Test
    fun chineseLabelFieldsAreAlignedToTemplateKeys() {
        val raw = """
            {"tag":"记账","items":[{"金额":"25元","商户/程序":"麦当劳","类别":"餐饮","时间":"2026-12-20 12:30","备注":"不要"}],
             "summary":"午饭麦当劳","keywords":["麦当劳","午饭"]}
        """.trimIndent()
        val analysis = MemoryAnalyzer.parse(raw, listOf(BuiltinTags.ledger))
        assertTrue(analysis != null)
        val item = analysis!!.items.single()
        assertEquals("记账", analysis.tag)
        assertEquals("25元", item["amount"])
        assertEquals("麦当劳", item["merchant"])
        assertEquals("餐饮", item["category"])
        assertEquals("2026-12-20 12:30", item["time"])
        assertFalse(item.containsKey("备注"))
    }

    @Test
    fun uppercaseAndShortLabelsAreAccepted() {
        val item = MemoryAnalyzer.normalizeItemKeys(
            BuiltinTags.ledger,
            mapOf("AMOUNT" to "23.62", "商户" to "中油好客e站", "消费" to "92号汽油 2.96L", "地点" to "人民西路站"),
        )
        assertEquals("23.62", item["amount"])
        assertEquals("中油好客e站", item["merchant"])
        assertEquals("92号汽油 2.96L", item["content"])
        assertEquals("人民西路站", item["location"])
    }

    @Test
    fun canonicalKeysSurviveUnchanged() {
        val raw = """
            {"tag":"记账","items":[{"amount":"23.62","merchant":"中油好客e站","content":"92号汽油 2.96L","category":"交通","location":"上海南汇人民西路站","time":"2026-12-20 12:28:26"}],
             "summary":"加油实付23.62元","keywords":["加油"]}
        """.trimIndent()
        val analysis = MemoryAnalyzer.parse(raw, listOf(BuiltinTags.ledger))!!
        val item = analysis.items.single()
        assertEquals("23.62", item["amount"])
        assertEquals("上海南汇人民西路站", item["location"])
        assertEquals(6, item.size)
    }

    @Test
    fun staleOffFlagIsRepairedOnceFromLegacyKey() {
        // 线上现场：旧键 auto_knowledge=true，新键 auto_knowledge_v2=false，未做过修复 → 纠正为开
        assertTrue(resolveAutoKnowledgeFlag(hasNew = true, current = false, legacy = true, repaired = false))
        // 没迁移过新键：沿用旧键
        assertTrue(resolveAutoKnowledgeFlag(hasNew = false, current = true, legacy = true, repaired = false))
        assertFalse(resolveAutoKnowledgeFlag(hasNew = false, current = true, legacy = false, repaired = false))
    }

    @Test
    fun manualOffAfterRepairIsRespected() {
        assertFalse(resolveAutoKnowledgeFlag(hasNew = true, current = false, legacy = true, repaired = true))
        assertTrue(resolveAutoKnowledgeFlag(hasNew = true, current = true, legacy = false, repaired = true))
    }
}