// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ThinkingContent
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.Usage
import com.pencilcore.vapor.core.UserMessage
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptCodecTest {
    @Test
    fun roundTripsUserAssistantAndToolResult() {
        val callArgs = buildJsonObject { put("city", "上海") }
        val details = buildJsonObject {
            put("sensitive", true)
            put("command", "cat /proc/cpuinfo")
        }
        val original = listOf(
            UserMessage(
                content = listOf(
                    TextContent("今天天气怎么样"),
                    ImageContent(data = "aGVsbG8=", mimeType = "image/png"),
                ),
                timestamp = 100L,
            ),
            AssistantMessage(
                content = listOf(
                    ThinkingContent(thinking = "需要先查询", thinkingSignature = "sig-1"),
                    TextContent("我来查一下。"),
                    ToolCallContent(
                        id = "call-1",
                        name = "get_time",
                        arguments = callArgs,
                        argumentsError = null,
                    ),
                ),
                api = "openai-completions",
                provider = "openai",
                model = "gpt-test",
                responseModel = "gpt-test-2026",
                responseId = "resp-1",
                usage = Usage(
                    input = 12,
                    output = 34,
                    cacheRead = 5,
                    cacheWrite = 0,
                    reasoning = 7,
                    totalTokens = 58,
                    cost = Usage.Cost(input = 0.1, output = 0.2, total = 0.3),
                ),
                stopReason = StopReason.TOOL_USE,
                rawStopReason = "tool_calls",
                timestamp = 200L,
                durationMs = 950L,
                thinkingLevel = ThinkingLevel.MEDIUM,
            ),
            ToolResultMessage(
                toolCallId = "call-1",
                toolName = "get_time",
                content = listOf(TextContent("2026-12-16 22:00:00")),
                details = details,
                structuredContent = details,
                usage = Usage(input = 1, output = 2, totalTokens = 3),
                isError = false,
                timestamp = 300L,
                durationMs = 12L,
            ),
        )

        val decoded = TranscriptCodec.decode(TranscriptCodec.encode(original))

        assertEquals(3, decoded.size)
        val user = decoded[0] as UserMessage
        assertEquals(TextContent("今天天气怎么样"), user.content[0])
        // 图片 base64 不落检查点：编码后换成占位文本，避免恢复历史会话时把整段 base64 重新读进内存。
        assertEquals(TextContent(TranscriptCodec.OMITTED_IMAGE_TEXT), user.content[1])
        assertEquals(original[1], decoded[1])
        assertEquals(original[2], decoded[2])
    }

    @Test
    fun legacyImageBlockDecodesToOmittedPlaceholder() {
        val bigBase64 = "A".repeat(200_000)
        val raw = """
            [
              {"role":"user","content":[
                {"type":"text","text":"看看这张图"},
                {"type":"image","data":"$bigBase64","mimeType":"image/jpeg"}
              ],"timestamp":9}
            ]
        """.trimIndent()

        val decoded = TranscriptCodec.decode(raw)
        val user = decoded.single() as UserMessage
        assertEquals(TextContent("看看这张图"), user.content[0])
        assertEquals(TextContent(TranscriptCodec.OMITTED_IMAGE_TEXT), user.content[1])
        assertTrue(user.content.none { it is ImageContent })
    }

    @Test
    fun systemMessagesAreNotPersisted() {
        val encoded = TranscriptCodec.encode(
            listOf(
                SystemMessage(content = "你是一个助手", timestamp = 0L),
                UserMessage(listOf(TextContent("你好")), timestamp = 1L),
            ),
        )
        val decoded = TranscriptCodec.decode(encoded)
        assertEquals(1, decoded.size)
        assertTrue(decoded.single() is UserMessage)
    }

    @Test
    fun malformedInputReturnsEmptyList() {
        assertTrue(TranscriptCodec.decode(null).isEmpty())
        assertTrue(TranscriptCodec.decode("").isEmpty())
        assertTrue(TranscriptCodec.decode("{not json").isEmpty())
        assertTrue(TranscriptCodec.decode("{\"role\":\"user\"}").isEmpty())
    }

    @Test
    fun badEntryIsSkippedWithoutDroppingGoodOnes() {
        val raw = """
            [
              {"role":"user","content":[{"type":"text","text":"保留我"}],"timestamp":5},
              {"role":"assistant","content":"not-an-array","timestamp":6},
              {"role":"toolResult","toolName":"missing-id","content":[],"timestamp":7},
              {"role":"unknown","content":[],"timestamp":8}
            ]
        """.trimIndent()
        val decoded = TranscriptCodec.decode(raw)
        assertEquals(2, decoded.size)
        assertEquals("保留我", (decoded[0] as UserMessage).text)
        assertTrue(decoded[1] is AssistantMessage)
    }

    @Test
    fun versionedEnvelopeDecodesAndFutureVersionIsRejected() {
        val encoded = TranscriptCodec.encode(listOf(UserMessage(listOf(TextContent("hi")), timestamp = 1L)))
        assertTrue(encoded.contains("\"version\":${TranscriptCodec.CURRENT_SCHEMA_VERSION}"))
        assertEquals("hi", (TranscriptCodec.decode(encoded).single() as UserMessage).text)

        // 比当前代码新的转录（降级安装）：不猜结构，返回空转录而不是误读
        val future = """{"version":99,"messages":[{"role":"user","content":[{"type":"text","text":"未来格式"}],"timestamp":1}]}"""
        assertTrue(TranscriptCodec.decode(future).isEmpty())
    }
}