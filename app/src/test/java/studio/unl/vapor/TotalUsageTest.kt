// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.data.UsageRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TotalUsageTest {
    private fun conv(id: String, title: String, updatedAt: Long = 1_000L) =
        Conversation(id = id, title = title, items = emptyList(), updatedAt = updatedAt)

    private fun record(
        convId: String,
        model: String,
        input: Long,
        output: Long,
        cacheRead: Long = 0L,
        timestamp: Long = 1_000L,
        durationMs: Long = 2_000L,
        isSubagent: Boolean = false,
        id: String = "$convId|$model|$timestamp|$input|$output",
    ) = UsageRecord(
        id = id,
        conversationId = convId,
        model = model,
        input = input,
        output = output,
        cacheRead = cacheRead,
        cacheWrite = 0L,
        reasoning = 0L,
        durationMs = durationMs,
        timestamp = timestamp,
        isSubagent = isSubagent,
    )

    @Test
    fun summarizesAcrossConversationsModelsAndDeletedSessions() {
        val conversations = listOf(
            conv("c1", "当前对话"),
            conv("c2", "旧对话"),
        )
        val records = listOf(
            record("c1", "deepseek-v3", input = 600L, output = 100L, cacheRead = 300L, timestamp = 1_000L, durationMs = 5_000L),
            record("c1", "deepseek-v3", input = 200L, output = 50L, cacheRead = 100L, timestamp = 2_000L, durationMs = 3_000L),
            record("c1", "子 Agent", input = 300L, output = 100L, timestamp = 2_500L, isSubagent = true),
            record("c2", "glm-4.6", input = 400L, output = 100L, timestamp = 3_000L, durationMs = 4_000L),
            record("c-deleted", "glm-4.6", input = 40L, output = 10L, timestamp = 500L),
        )

        val summary = summarizeUsage(records, conversations, currentConversationId = "c1")

        assertEquals(5, summary.requests)
        assertEquals(1, summary.subagentRequests)
        assertEquals(400L, summary.subagentTokens)
        assertEquals(1_540L, summary.input)
        assertEquals(360L, summary.output)
        assertEquals(1_900L, summary.totalTokens)
        assertEquals(400L, summary.cacheRead)
        assertEquals(14_000L, summary.modelDurationMs)
        assertEquals(500L, summary.firstTimestamp)
        assertEquals(3_000L, summary.lastTimestamp)
        assertEquals(2, summary.activeConversationsWithUsage)
        assertEquals(1, summary.deletedConversationCount)
        assertEquals(50L, summary.deletedTokens)
        assertEquals(400f / 1540f, summary.cacheHitRate!!, 0.0001f)

        // 按模型：总 Token 降序
        assertEquals(listOf("deepseek-v3", "glm-4.6", "子 Agent"), summary.byModel.map { it.model })
        assertEquals(950L, summary.byModel[0].totalTokens)
        assertEquals(2, summary.byModel[0].requests)
        assertEquals(550L, summary.byModel[1].totalTokens)
        assertEquals(2, summary.byModel[1].requests)
        assertEquals(400L, summary.byModel[2].totalTokens)

        // 按会话：只包含现存会话，当前会话排第一
        assertEquals(listOf("c1", "c2"), summary.byConversation.map { it.conversationId })
        assertEquals(1_350L, summary.byConversation[0].totalTokens)
        assertTrue(summary.byConversation[0].current)
        assertEquals(3, summary.byConversation[0].requests)
        assertFalse(summary.byConversation[1].current)
    }

    @Test
    fun formatsTotalUsageTextForAllConversations() {
        val conversations = listOf(conv("c1", "当前对话"), conv("c2", "旧对话"))
        val records = listOf(
            record("c1", "deepseek-v3", input = 600L, output = 100L, cacheRead = 300L, timestamp = 1_700_000_000_000L, durationMs = 5_000L),
            record("c1", "子 Agent", input = 300L, output = 100L, timestamp = 1_700_000_001_000L, isSubagent = true),
            record("c2", "glm-4.6", input = 400L, output = 100L, timestamp = 1_700_000_002_000L, durationMs = 4_000L),
            record("c-gone", "glm-4.6", input = 40L, output = 10L, timestamp = 1_700_000_003_000L),
        )
        val summary = summarizeUsage(records, conversations, currentConversationId = "c1")
        val text = formatTotalUsage(summary, scopeTitle = null, limit = 10)

        assertTrue(text.contains("总用量（本机累计 · 全部会话）"))
        assertTrue(text.contains("总 Token：1,650（输入 1,340 / 输出 310）"))
        assertTrue(text.contains("请求次数：4 次（其中子 Agent 1 次"))
        assertTrue(text.contains("按模型（总 Token 降序）"))
        assertTrue(text.contains("- deepseek-v3：700（输入 600 / 输出 100"))
        assertTrue(text.contains("会话排行"))
        assertTrue(text.contains("[当前] 当前对话 · id=c1 · 1,100"))
        assertTrue(text.contains("已删除会话的历史消耗 50 tokens 已计入总计"))
        assertTrue(text.contains("命中率 22.4%"))
    }

    @Test
    fun scopedSummaryLimitsToOneConversationAndHidesRanking() {
        val conversations = listOf(conv("c1", "当前对话"), conv("c2", "旧对话"))
        val records = listOf(
            record("c1", "deepseek-v3", input = 600L, output = 100L, timestamp = 1_000L),
            record("c2", "glm-4.6", input = 400L, output = 100L, timestamp = 2_000L),
        )
        val scoped = summarizeUsage(records, conversations, "c1", onlyConversationId = "c1")
        assertEquals(700L, scoped.totalTokens)
        assertEquals(1, scoped.requests)
        assertEquals("c1", scoped.scopedConversationId)
        val text = formatTotalUsage(scoped, scopeTitle = "会话：当前对话", limit = 10)
        assertTrue(text.contains("总用量（会话：当前对话）"))
        assertFalse(text.contains("会话排行"))
        assertFalse(text.contains("覆盖会话"))

        val empty = summarizeUsage(emptyList(), conversations, "c1", onlyConversationId = "c1")
        assertTrue(formatTotalUsage(empty, "会话：当前对话", 10).contains("该会话还没有可统计的模型用量"))
    }

    @Test
    fun zeroLimitHidesConversationRanking() {
        val conversations = listOf(conv("c1", "当前对话"))
        val records = listOf(record("c1", "deepseek-v3", input = 600L, output = 100L, timestamp = 1_000L))
        val summary = summarizeUsage(records, conversations, "c1")
        val text = formatTotalUsage(summary, scopeTitle = null, limit = 0)
        assertTrue(text.contains("总用量（本机累计 · 全部会话）"))
        assertFalse(text.contains("会话排行"))
    }
}