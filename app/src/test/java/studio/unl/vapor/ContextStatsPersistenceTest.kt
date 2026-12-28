// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.Usage
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.data.TranscriptCodec
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.chat.rebuildTranscriptFromItems

class ContextStatsPersistenceTest {

    private fun sampleTranscript() = listOf(
        UserMessage.ofText("帮我查一下天气"),
        AssistantMessage(
            content = listOf(
                TextContent(""),
                ToolCallContent(id = "c1", name = "get_weather", arguments = JsonObject(emptyMap())),
            ),
            model = "gpt-test",
            responseModel = "gpt-test-2026",
            usage = Usage(input = 1200, output = 180, cacheRead = 500, cacheWrite = 100, reasoning = 40, totalTokens = 1380),
            stopReason = StopReason.TOOL_USE,
            durationMs = 1500,
        ),
        ToolResultMessage(
            toolCallId = "c1",
            toolName = "get_weather",
            content = listOf(TextContent("晴")),
            durationMs = 200,
        ),
        AssistantMessage(
            content = listOf(TextContent("今天晴。")),
            model = "gpt-test",
            responseModel = "gpt-test-2026",
            usage = Usage(input = 1500, output = 60, cacheRead = 800, cacheWrite = 0, reasoning = 20, totalTokens = 1560),
            stopReason = StopReason.STOP,
            durationMs = 800,
        ),
    )

    @Test
    fun restoredTranscriptKeepsContextUsageAfterRestart() {
        val transcript = sampleTranscript()
        val decoded = TranscriptCodec.decode(TranscriptCodec.encode(transcript))
        val expected = computeContextStats(transcript)
        // 模拟进程重启后 Agent 尚未创建：只能从 run_checkpoint 恢复出来的转录取数。
        val restored = conversationContextStats(
            liveMessages = null,
            restoredTranscript = decoded,
            visibleItems = emptyList(),
        )

        assertFalse(restored.estimated)
        assertFalse(restored.isEmpty)
        assertEquals(expected.contextTokens, restored.contextTokens)
        assertEquals(1560, restored.contextTokens)
        assertEquals(expected.turns, restored.turns)
        assertEquals(2, restored.steps)
        assertEquals(1, restored.toolCalls)
        assertEquals(expected.totalInput, restored.totalInput)
        assertEquals(expected.totalOutput, restored.totalOutput)
        assertEquals(expected.totalCacheRead, restored.totalCacheRead)
        assertEquals(expected.totalCacheWrite, restored.totalCacheWrite)
        assertEquals(expected.totalReasoning, restored.totalReasoning)
        assertEquals(expected.llmMs, restored.llmMs)
        assertEquals(expected.toolMs, restored.toolMs)
        assertEquals(2300L, restored.llmMs)
        assertEquals(200L, restored.toolMs)
        assertEquals("gpt-test-2026", restored.lastModel)
    }

    @Test
    fun liveAgentTranscriptTakesPriorityOverRestored() {
        val live = sampleTranscript().take(2)
        val restored = conversationContextStats(
            liveMessages = live,
            restoredTranscript = sampleTranscript(),
            visibleItems = listOf(ChatItem(1L, "user", "界面消息")),
        )
        assertEquals(computeContextStats(live).contextTokens, restored.contextTokens)
        assertEquals(1, restored.steps)
    }

    @Test
    fun fallsBackToVisibleItemsWhenNoTranscriptExists() {
        val items = listOf(
            ChatItem(1L, "user", "你好"),
            ChatItem(2L, "assistant", "你好，有什么可以帮你？"),
        )
        val stats = conversationContextStats(
            liveMessages = null,
            restoredTranscript = null,
            visibleItems = items,
        )
        assertTrue(stats.estimated)
        assertFalse(stats.isEmpty)
        assertEquals(1, stats.turns)
        assertEquals(1, stats.steps)
        assertEquals(
            computeContextStats(rebuildTranscriptFromItems(items)).contextTokens,
            stats.contextTokens,
        )
    }

    @Test
    fun estimatedTranscriptWithoutSystemMessageGetsStaticPrefix() {
        // 分支重建 / 没有 usage 的恢复转录里没有 SystemMessage：只估算对话正文会漏掉系统提示 + 全部工具声明，
        // 必须补上宿主给的静态前缀（与真实请求同口径）。
        val rebuilt = rebuildTranscriptFromItems(
            listOf(
                ChatItem(1L, "user", "你好"),
                ChatItem(2L, "assistant", "你好，有什么可以帮你？"),
            ),
        )
        val stats = conversationContextStats(
            liveMessages = null,
            restoredTranscript = rebuilt,
            visibleItems = emptyList(),
            staticPrefixTokens = { 24_000 },
        )
        assertTrue(stats.estimated)
        assertEquals(computeContextStats(rebuilt).contextTokens + 24_000, stats.contextTokens)
    }

    @Test
    fun staticPrefixIsNotAddedWhenNotNeeded() {
        // 已有真实 usage：不退回估算，不取静态前缀。
        val withUsage = conversationContextStats(
            liveMessages = null,
            restoredTranscript = sampleTranscript(),
            visibleItems = emptyList(),
            staticPrefixTokens = { throw AssertionError("有 usage 时不应再补静态前缀") },
        )
        assertEquals(1560, withUsage.contextTokens)

        // 转录里已经有 SystemMessage（活的 Agent）：提示词与工具已按 estimateTokens 计入，不能重复加。
        val withSystem = conversationContextStats(
            liveMessages = listOf(SystemMessage(content = "系统提示"), UserMessage.ofText("你好")),
            restoredTranscript = null,
            visibleItems = emptyList(),
            staticPrefixTokens = { throw AssertionError("已有 SystemMessage 时不应再补静态前缀") },
        )
        assertTrue(withSystem.estimated)
        assertEquals(
            computeContextStats(listOf(SystemMessage(content = "系统提示"), UserMessage.ofText("你好"))).contextTokens,
            withSystem.contextTokens,
        )
    }
}