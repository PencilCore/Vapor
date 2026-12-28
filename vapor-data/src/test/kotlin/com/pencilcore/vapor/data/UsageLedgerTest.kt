// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.Usage
import com.pencilcore.vapor.core.UserMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageLedgerTest {
    @Test
    fun extractsAssistantAndSubagentUsage() {
        val messages = listOf(
            UserMessage.ofText("你好"),
            AssistantMessage(
                content = listOf(TextContent("在的")),
                model = "deepseek-chat",
                responseModel = "deepseek-v3",
                responseId = "resp-1",
                usage = Usage(input = 100, output = 40, cacheRead = 60, cacheWrite = 5, reasoning = 10),
                stopReason = StopReason.STOP,
                timestamp = 1000,
                durationMs = 2500,
            ),
            // 没有 usage 的失败消息不应入账
            AssistantMessage(
                content = emptyList(),
                model = "deepseek-chat",
                usage = Usage(),
                stopReason = StopReason.ERROR,
                timestamp = 1100,
            ),
            ToolResultMessage(
                toolCallId = "call-sub-1",
                toolName = "subagent",
                content = listOf(TextContent("子任务完成")),
                usage = Usage(input = 300, output = 100, cacheRead = 20),
                timestamp = 2000,
            ),
        )
        val records = usageRecordsFromTranscript("conv-1", messages)
        assertEquals(2, records.size)

        val main = records[0]
        assertEquals("conv-1", main.conversationId)
        assertEquals("deepseek-v3", main.model)
        assertEquals(100, main.input)
        assertEquals(40, main.output)
        assertEquals(60, main.cacheRead)
        assertEquals(5, main.cacheWrite)
        assertEquals(10, main.reasoning)
        assertEquals(2500, main.durationMs)
        assertEquals(1000, main.timestamp)
        assertEquals(false, main.isSubagent)

        val sub = records[1]
        assertEquals("子 Agent", sub.model)
        assertEquals(true, sub.isSubagent)
        assertEquals(400L, sub.totalTokens)
        assertEquals(0L, sub.durationMs)
    }

    @Test
    fun usesModelFieldWhenResponseModelMissingAndStableIdsForDedupe() {
        val message = AssistantMessage(
            content = listOf(TextContent("ok")),
            model = "glm-4.6",
            responseId = null,
            usage = Usage(input = 10, output = 2),
            stopReason = StopReason.STOP,
            timestamp = 123456,
            durationMs = 800,
        )
        val first = usageRecordsFromTranscript("conv-a", listOf(message))
        val second = usageRecordsFromTranscript("conv-a", listOf(message))
        assertEquals(1, first.size)
        assertEquals("glm-4.6", first.single().model)
        assertEquals(first.single().id, second.single().id)
        assertTrue(first.single().id.contains("conv-a"))
    }

    @Test
    fun ignoresMessagesWithoutTokenUsage() {
        val messages = listOf(
            UserMessage.ofText("hi"),
            AssistantMessage(
                content = listOf(TextContent("回复")),
                stopReason = StopReason.STOP,
                timestamp = 10,
            ),
            ToolResultMessage(
                toolCallId = "call-1",
                toolName = "subagent",
                content = listOf(TextContent("done")),
                usage = Usage(),
                timestamp = 20,
            ),
        )
        assertTrue(usageRecordsFromTranscript("conv-empty", messages).isEmpty())
    }
}