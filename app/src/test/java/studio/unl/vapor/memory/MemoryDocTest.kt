// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import com.pencilcore.vapor.data.FlashRecord
import com.pencilcore.vapor.data.MemoryRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryDocTest {
    private fun memory(
        id: String,
        title: String,
        text: String,
        kind: String = MemoryRecord.KIND_NOTE,
        trashedAt: Long? = null,
    ) = MemoryRecord(
        id = id,
        createdAt = 1_000L,
        title = title,
        text = text,
        source = "note",
        kind = kind,
        trashedAt = trashedAt,
    )

    private fun flash(
        title: String,
        text: String,
        summary: String? = null,
    ) = FlashRecord(
        id = "flash-1",
        createdAt = 1_000L,
        title = title,
        text = text,
        aiSummary = summary,
    )

    @Test
    fun templateAloneIsNotAssembled() {
        assertFalse(MemoryDoc.hasEntries(MemoryDoc.DEFAULT_TEMPLATE))
        assertNull(MemoryDoc.assemble(MemoryDoc.DEFAULT_TEMPLATE, maxChars = 2000))
        assertNull(MemoryDoc.assemble("  \n", maxChars = 2000))
    }

    @Test
    fun assembleWrapsWholeMemoryFileVerbatim() {
        val text = "# 记忆\n\n## 关于我\n- 在上海读书\n\n## 偏好\n- 喜欢美式\n"
        assertTrue(MemoryDoc.hasEntries(text))
        val block = MemoryDoc.assemble(text, maxChars = 2000)
        assertNotNull(block)
        assertTrue(block!!.contains("memory.md"))
        assertTrue(block.contains("- 在上海读书"))
        assertTrue(block.contains("- 喜欢美式"))
        assertTrue(block.contains("<<<memory.md"))
    }

    @Test
    fun assembleTruncatesOverBudgetAndMentionsMemoryRead() {
        val text = "# 记忆\n\n## 其他\n" + (1..60).joinToString("\n") { "- 第 $it 条记忆内容" }
        val block = MemoryDoc.assemble(text, maxChars = 300)!!
        assertTrue(block.contains("已截断"))
        assertTrue(block.contains("memory_read"))
        // 完整原文长度提示在
        assertTrue(block.contains("${text.trim().length} 字"))
    }

    @Test
    fun normalizeTrimsTrailingBlanksAndUnifiesNewlines() {
        assertEquals("a\nb\n", MemoryDoc.normalize("  a\r\nb\r\n\r\n"))
        assertEquals("\n", MemoryDoc.normalize("   "))
    }

    @Test
    fun migrateBuildsSectionsFromLegacyRecordsAndInstructions() {
        val text = MemoryDoc.migrate(
            records = listOf(
                memory("1", "城市", "在上海上学", kind = MemoryRecord.KIND_FACT),
                memory("2", "咖啡", "喜欢喝美式", kind = MemoryRecord.KIND_PREFERENCE),
                memory("3", "停车费", "停车场 B2 缴费 15 元"),
                memory("4", "已删除", "这条在回收站里", trashedAt = 123L),
            ),
            instructions = "回答尽量简短\n先给结论",
        )
        assertNotNull(text)
        assertTrue(text!!.contains("## 关于我\n- 在上海上学"))
        assertTrue(text.contains("## 偏好\n- 喜欢喝美式"))
        assertTrue(text.contains("**停车费**：停车场 B2 缴费 15 元"))
        assertTrue(text.contains("## 约定\n- 回答尽量简短\n- 先给结论"))
        assertFalse(text.contains("这条在回收站里"))
        assertTrue(MemoryDoc.hasEntries(text))
    }

    @Test
    fun migrateReturnsNullWhenNothingToMigrate() {
        assertNull(MemoryDoc.migrate(emptyList(), ""))
        assertNull(MemoryDoc.migrate(listOf(memory("1", "空", "   ")), "  \n "))
    }

    @Test
    fun migrateKeepsDocumentWithinMaxChars() {
        val huge = (1..400).joinToString("\n") { "- 第 $it 条很长很长的旧记忆内容，会被拼进 memory.md 里" }
        val text = MemoryDoc.migrate(listOf(memory("1", "长笔记", huge)), "")!!
        assertTrue(text.length <= MemoryDoc.MAX_CHARS)
    }

    @Test
    fun flashBulletUsesSummaryThenTitleAndFlattensText() {
        val bullet = MemoryDoc.flashBullet(flash("停车场缴费", "停车场 B2\n缴费 15 元", summary = "停车缴费 15 元"), "12-23")
        assertNotNull(bullet)
        assertTrue(bullet!!.startsWith("- [12-23] **停车缴费 15 元**："))
        assertTrue(bullet.contains("停车场 B2 缴费 15 元"))

        val noSummary = MemoryDoc.flashBullet(flash("停车场缴费", "停车场 B2 缴费 15 元"), "12-23")!!
        assertTrue(noSummary.contains("**停车场缴费**"))

        assertNull(MemoryDoc.flashBullet(flash("空", "   "), "12-23"))
    }
}