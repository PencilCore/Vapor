// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.openai

import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.UserMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 图片输入（image_url data URL）与 OpenCode Go 网关默认请求头的请求构造测试。 */
class OpenAiCompatibleRequestImageTest {

    private val model = Model(
        id = "vision-model",
        name = "Vision Model",
        api = "openai-completions",
        provider = "openai",
        baseUrl = "https://example.com/v1",
    )

    private fun userContent(body: String): JsonArray {
        val json = Json.parseToJsonElement(body).jsonObject
        val messages = json["messages"]!!.jsonArray
        val user = messages.map { it.jsonObject }.last { it["role"]!!.jsonPrimitive.content == "user" }
        return user["content"]!!.jsonArray
    }

    @Test
    fun userMessageWithTextAndImageBecomesContentParts() {
        val context = TranscriptContext(
            listOf(
                UserMessage(
                    listOf(
                        TextContent("看看这张图"),
                        ImageContent(data = "QUJD", mimeType = "image/jpeg"),
                    ),
                ),
            ),
        )
        val body = buildRequestBody(model, context, StreamOptions()).toString()
        val parts = userContent(body)
        assertEquals(2, parts.size)

        val text = parts[0].jsonObject
        assertEquals("text", text["type"]!!.jsonPrimitive.content)
        assertEquals("看看这张图", text["text"]!!.jsonPrimitive.content)

        val image = parts[1].jsonObject
        assertEquals("image_url", image["type"]!!.jsonPrimitive.content)
        assertEquals(
            "data:image/jpeg;base64,QUJD",
            image["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun imageOnlyMessageSkipsEmptyTextPart() {
        val context = TranscriptContext(
            listOf(UserMessage(listOf(TextContent(""), ImageContent(data = "QUJD", mimeType = "image/png")))),
        )
        val body = buildRequestBody(model, context, StreamOptions()).toString()
        val parts = userContent(body)
        assertEquals(1, parts.size)
        val image = parts[0].jsonObject
        assertEquals("image_url", image["type"]!!.jsonPrimitive.content)
        assertEquals(
            "data:image/png;base64,QUJD",
            image["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun plainTextMessageStaysStringContent() {
        val context = TranscriptContext(listOf(UserMessage.ofText("hi")))
        val json = Json.parseToJsonElement(buildRequestBody(model, context, StreamOptions()).toString()).jsonObject
        val user = json["messages"]!!.jsonArray.map { it.jsonObject }.last { it["role"]!!.jsonPrimitive.content == "user" }
        assertEquals("hi", user["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun toolResultImagesAreNotDroppedSlideWindowByDefault() {
        val messages = buildList {
            for (i in 1..3) {
                add(
                    com.pencilcore.vapor.core.AssistantMessage(
                        content = listOf(
                            com.pencilcore.vapor.core.ToolCallContent(
                                id = "call-$i",
                                name = "display",
                            ),
                        ),
                    ),
                )
                add(
                    com.pencilcore.vapor.core.ToolResultMessage(
                        toolCallId = "call-$i",
                        toolName = "display",
                        content = listOf(
                            TextContent("shot $i"),
                            ImageContent(data = "QUJD", mimeType = "image/png"),
                        ),
                    ),
                )
            }
        }
        val visionModel = model.copy(input = listOf("text", "image"))
        val json = Json.parseToJsonElement(
            buildRequestBody(visionModel, TranscriptContext(messages), StreamOptions()).toString(),
        ).jsonObject
        val imageMessages = json["messages"]!!.jsonArray.map { it.jsonObject }.count { msg ->
            msg["role"]?.jsonPrimitive?.content == "user" &&
                msg["content"].toString().contains("image_url")
        }
        // 默认 maxToolImages=0：不按“最近 N 张”滑动丢旧截图，避免历史前缀被逐条改写。
        assertEquals(3, imageMessages)
    }

    @Test
    fun parallelToolCallsWithScreenshotKeepAllToolMessagesBeforeImageMessage() {
        // 同一轮里 screenshot 与 web_search 并行调用：两条 tool 结果必须紧跟在 assistant 的 tool_calls 后面，
        // 截图改写的 user 图片消息要等这批 tool 消息都输出完再追加，否则网关会 400 Invalid request。
        val assistant = com.pencilcore.vapor.core.AssistantMessage(
            content = listOf(
                com.pencilcore.vapor.core.ToolCallContent(id = "call-shot", name = "foreground"),
                com.pencilcore.vapor.core.ToolCallContent(id = "call-search", name = "web_search"),
            ),
        )
        val shot = com.pencilcore.vapor.core.ToolResultMessage(
            toolCallId = "call-shot",
            toolName = "foreground",
            content = listOf(
                TextContent("shot"),
                ImageContent(data = "QUJD", mimeType = "image/png"),
            ),
        )
        val search = com.pencilcore.vapor.core.ToolResultMessage(
            toolCallId = "call-search",
            toolName = "web_search",
            content = listOf(TextContent("results")),
        )
        val visionModel = model.copy(input = listOf("text", "image"))
        val json = Json.parseToJsonElement(
            buildRequestBody(visionModel, TranscriptContext(listOf(assistant, shot, search)), StreamOptions()).toString(),
        ).jsonObject
        val messages = json["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(
            listOf("assistant", "tool", "tool", "user"),
            messages.map { it["role"]!!.jsonPrimitive.content },
        )
        assertEquals("call-shot", messages[1]["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("call-search", messages[2]["tool_call_id"]!!.jsonPrimitive.content)
        val parts = messages[3]["content"]!!.jsonArray
        assertTrue(parts.any { it.jsonObject["type"]?.jsonPrimitive?.content == "image_url" })
        assertEquals(
            "data:image/png;base64,QUJD",
            parts.last().jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun openCodeGatewayHeadersFillSessionAndUserAgent() {
        val headers = openCodeGatewayHeaders(
            url = "https://opencode.ai/inference/go/openai/v1/chat/completions",
            explicitHeaders = emptyMap(),
            sessionId = "conv-27-1797488062212",
        )
        assertEquals("conv-27-1797488062212", headers["x-opencode-session"])
        assertEquals("vapor-agent/1.0", headers["User-Agent"])
    }

    @Test
    fun openCodeGatewaySessionFallsBackToStableId() {
        val headers = openCodeGatewayHeaders(
            url = "https://opencode.ai/inference/go/openai/v1/chat/completions",
            explicitHeaders = emptyMap(),
            sessionId = null,
        )
        assertEquals("vapor-agent", headers["x-opencode-session"])
    }

    @Test
    fun openCodeGatewayRespectsExplicitHeaders() {
        val headers = openCodeGatewayHeaders(
            url = "https://opencode.ai/inference/go/openai/v1/chat/completions",
            explicitHeaders = mapOf("X-OpenCode-Session" to "custom", "User-Agent" to "my-client/2.0"),
            sessionId = "ignored",
        )
        assertTrue(headers.isEmpty())
    }

    @Test
    fun openCodeGatewayOnlyMatchesOpenCodeHosts() {
        val headers = openCodeGatewayHeaders(
            url = "https://api.example.com/v1/chat/completions",
            explicitHeaders = emptyMap(),
            sessionId = "conv-1",
        )
        assertTrue(headers.isEmpty())
        assertFalse(
            openCodeGatewayHeaders(
                url = "https://sub.opencode.ai/v1/chat/completions",
                explicitHeaders = emptyMap(),
                sessionId = null,
            ).isEmpty(),
        )
    }
}