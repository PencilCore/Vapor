// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.anthropic

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.OutputAnomalyKind
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ThinkingContent
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.Tool
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.provider.ProviderEndpoints
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicProviderTest {

    private val timeTool = Tool(
        name = "get_time",
        description = "Get current time",
        parameters = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "tz",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Time zone")
                        },
                    )
                },
            )
            put("required", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("tz"))))
        },
    )

    private fun testModel(baseUrl: String = "https://example.test/v1", reasoning: Boolean = false) = Model(
        id = "claude-test",
        name = "Claude Test",
        api = "anthropic-messages",
        provider = "anthropic",
        baseUrl = baseUrl,
        reasoning = reasoning,
    )

    private fun withServer(handler: (HttpExchange) -> Unit, block: (baseUrl: String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try {
                handler(exchange)
            } finally {
                exchange.close()
            }
        }
        server.executor = Executors.newSingleThreadExecutor()
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    private fun writeSse(exchange: HttpExchange, body: String, status: Int = 200) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "text/event-stream")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.write(bytes)
        exchange.responseBody.flush()
    }

    private fun transcript() = TranscriptContext(
        listOf(
            SystemMessage(content = "sys prompt", toolsAdded = listOf(timeTool)),
            UserMessage.ofText("hi"),
            AssistantMessage(
                content = listOf(
                    TextContent("calling"),
                    ToolCallContent(
                        id = "c1",
                        name = "get_time",
                        arguments = buildJsonObject { put("tz", "UTC") },
                    ),
                ),
                stopReason = StopReason.TOOL_USE,
            ),
            ToolResultMessage(
                toolCallId = "c1",
                toolName = "get_time",
                content = listOf(TextContent("12:00")),
            ),
        ),
    )

    @Test
    fun buildsMessagesRequestFromTranscript() {
        val body = buildAnthropicRequestBody(
            testModel("https://api.anthropic.com/v1"),
            transcript(),
            StreamOptions(apiKey = "k", maxTokens = 256, temperature = 0.2),
        )

        assertEquals("claude-test", body["model"]?.jsonPrimitive?.content)
        assertEquals(true, body["stream"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals(256, body["max_tokens"]?.jsonPrimitive?.content?.toInt())
        assertEquals(0.2, body["temperature"]?.jsonPrimitive?.content?.toDouble()!!, 0.0001)
        assertNull(body["thinking"])

        val system = body["system"]!!.jsonArray[0].jsonObject
        assertEquals("sys prompt", system["text"]?.jsonPrimitive?.content)

        val messages = body["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), messages.map { it["role"]?.jsonPrimitive?.content })

        val userContent = messages[0]["content"]!!.jsonArray[0].jsonObject
        assertEquals("text", userContent["type"]?.jsonPrimitive?.content)
        assertEquals("hi", userContent["text"]?.jsonPrimitive?.content)

        val assistantBlocks = messages[1]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals("text", assistantBlocks[0]["type"]?.jsonPrimitive?.content)
        assertEquals("calling", assistantBlocks[0]["text"]?.jsonPrimitive?.content)
        assertEquals("tool_use", assistantBlocks[1]["type"]?.jsonPrimitive?.content)
        assertEquals("c1", assistantBlocks[1]["id"]?.jsonPrimitive?.content)
        assertEquals("get_time", assistantBlocks[1]["name"]?.jsonPrimitive?.content)
        assertEquals("UTC", assistantBlocks[1]["input"]?.jsonObject?.get("tz")?.jsonPrimitive?.content)

        val toolResult = messages[2]["content"]!!.jsonArray[0].jsonObject
        assertEquals("tool_result", toolResult["type"]?.jsonPrimitive?.content)
        assertEquals("c1", toolResult["tool_use_id"]?.jsonPrimitive?.content)
        assertEquals("12:00", toolResult["content"]?.jsonPrimitive?.content)

        val tools = body["tools"]!!.jsonArray[0].jsonObject
        assertEquals("get_time", tools["name"]?.jsonPrimitive?.content)
        assertEquals("object", tools["input_schema"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
    }

    @Test
    fun mergesConsecutiveToolResultsIntoOneUserTurn() {
        val context = TranscriptContext(
            listOf(
                UserMessage.ofText("go"),
                AssistantMessage(
                    content = listOf(
                        ToolCallContent(id = "c1", name = "get_time", arguments = buildJsonObject { put("tz", "UTC") }),
                        ToolCallContent(id = "c2", name = "get_time", arguments = buildJsonObject { put("tz", "CST") }),
                    ),
                    stopReason = StopReason.TOOL_USE,
                ),
                ToolResultMessage(toolCallId = "c1", toolName = "get_time", content = listOf(TextContent("12:00"))),
                ToolResultMessage(toolCallId = "c2", toolName = "get_time", content = listOf(TextContent("20:00")), isError = true),
            ),
        )
        val body = buildAnthropicRequestBody(testModel(), context, StreamOptions())
        val messages = body["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), messages.map { it["role"]?.jsonPrimitive?.content })
        val blocks = messages[2]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, blocks.size)
        assertEquals("c1", blocks[0]["tool_use_id"]?.jsonPrimitive?.content)
        assertEquals("c2", blocks[1]["tool_use_id"]?.jsonPrimitive?.content)
        assertEquals(true, blocks[1]["is_error"]?.jsonPrimitive?.content?.toBoolean())
    }

    @Test
    fun sendsImagesOnlyForVisionModels() {
        val context = TranscriptContext(
            listOf(
                UserMessage(
                    content = listOf(
                        TextContent("look"),
                        ImageContent(data = "QUJD", mimeType = "image/png"),
                    ),
                    timestamp = 1L,
                ),
                ToolResultMessage(
                    toolCallId = "c1",
                    toolName = "display",
                    content = listOf(TextContent("shot"), ImageContent(data = "REVG", mimeType = "image/jpeg")),
                ),
            ),
        )

        val vision = buildAnthropicRequestBody(
            testModel().copy(input = listOf("text", "image")),
            context,
            StreamOptions(),
        )
        val visionTurns = vision["messages"]!!.jsonArray
        // user 消息与 tool_result（同样属于 user 轮）合并成同一条消息。
        assertEquals(1, visionTurns.size)
        val visionBlocks = visionTurns[0].jsonObject["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals("text", visionBlocks[0]["type"]?.jsonPrimitive?.content)
        assertEquals("image", visionBlocks[1]["type"]?.jsonPrimitive?.content)
        val source = visionBlocks[1]["source"]!!.jsonObject
        assertEquals("base64", source["type"]?.jsonPrimitive?.content)
        assertEquals("image/png", source["media_type"]?.jsonPrimitive?.content)
        assertEquals("QUJD", source["data"]?.jsonPrimitive?.content)

        val visionToolResult = visionBlocks[2]
        assertEquals("tool_result", visionToolResult["type"]?.jsonPrimitive?.content)
        val toolContent = visionToolResult["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals("text", toolContent[0]["type"]?.jsonPrimitive?.content)
        assertEquals("image", toolContent[1]["type"]?.jsonPrimitive?.content)

        val textOnly = buildAnthropicRequestBody(testModel(), context, StreamOptions())
        val textBlocks = textOnly["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, textBlocks.size)
        assertEquals("text", textBlocks[0]["type"]?.jsonPrimitive?.content)
        val note = textBlocks[1]["content"]?.jsonPrimitive?.content.orEmpty()
        assertTrue(note.contains("does not accept image input"))
    }

    @Test
    fun enablesThinkingWithBudgetClampedToMaxTokens() {
        val body = buildAnthropicRequestBody(
            testModel(reasoning = true),
            TranscriptContext(listOf(UserMessage.ofText("hi"))),
            StreamOptions(maxTokens = 4096, temperature = 0.3, reasoning = ThinkingLevel.HIGH),
        )
        val thinking = body["thinking"]!!.jsonObject
        assertEquals("enabled", thinking["type"]?.jsonPrimitive?.content)
        assertEquals(3072, thinking["budget_tokens"]?.jsonPrimitive?.content?.toInt())
        assertEquals(4096, body["max_tokens"]?.jsonPrimitive?.content?.toInt())
        // Anthropic 开启思考时 temperature 只能为 1（不传即默认），这里不再发送用户采样温度。
        assertNull(body["temperature"])
    }

    @Test
    fun omitsThinkingWhenDisabledOrNotReasoningModel() {
        val disabled = buildAnthropicRequestBody(
            testModel(reasoning = true),
            TranscriptContext(listOf(UserMessage.ofText("hi"))),
            StreamOptions(reasoning = ThinkingLevel.OFF),
        )
        assertNull(disabled["thinking"])
        assertEquals(0.4, buildAnthropicRequestBody(
            testModel(reasoning = false),
            TranscriptContext(listOf(UserMessage.ofText("hi"))),
            StreamOptions(reasoning = ThinkingLevel.HIGH, temperature = 0.4),
        )["temperature"]?.jsonPrimitive?.content?.toDouble()!!, 0.0001)
    }

    @Test
    fun resolvesMessagesAndModelsUrl() {
        assertEquals("https://api.anthropic.com/v1/messages", ProviderEndpoints.anthropicMessagesUrl("https://api.anthropic.com"))
        assertEquals("https://api.anthropic.com/v1/messages", ProviderEndpoints.anthropicMessagesUrl("https://api.anthropic.com/v1/"))
        assertEquals("https://api.anthropic.com/v1/messages", ProviderEndpoints.anthropicMessagesUrl("https://api.anthropic.com/v1/messages"))
        assertEquals("https://relay.test/anthropic/v1/messages", ProviderEndpoints.anthropicMessagesUrl("https://relay.test/anthropic"))
        assertEquals("https://api.anthropic.com/v1/models", ProviderEndpoints.anthropicModelsUrl("https://api.anthropic.com"))
        assertEquals("https://api.anthropic.com/v1/models", ProviderEndpoints.anthropicModelsUrl("https://api.anthropic.com/v1/messages"))
    }

    @Test
    fun streamsSseTextThinkingToolCallAndUsageIntoEvents() {
        val capturedPath = AtomicReference<String?>()
        val capturedKey = AtomicReference<String?>()
        val capturedVersion = AtomicReference<String?>()
        val capturedBody = AtomicReference<String?>()
        val sse = listOf(
            "event: message_start",
            "data: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"model\":\"claude-test\",\"usage\":{\"input_tokens\":10,\"cache_read_input_tokens\":4,\"cache_creation_input_tokens\":2,\"output_tokens\":1}}}",
            "",
            "event: content_block_start",
            "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\"}}",
            "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"hmm \"}}",
            "",
            "event: content_block_stop",
            "data: {\"type\":\"content_block_stop\",\"index\":0}",
            "",
            "event: content_block_start",
            "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}",
            "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"你好\"}}",
            "",
            "event: content_block_stop",
            "data: {\"type\":\"content_block_stop\",\"index\":1}",
            "",
            "event: content_block_start",
            "data: {\"type\":\"content_block_start\",\"index\":2,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"get_time\",\"input\":{}}}",
            "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":2,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"tz\\\":\"}}",
            "",
            "event: content_block_delta",
            "data: {\"type\":\"content_block_delta\",\"index\":2,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"\\\"UTC\\\"}\"}}",
            "",
            "event: content_block_stop",
            "data: {\"type\":\"content_block_stop\",\"index\":2}",
            "",
            "event: message_delta",
            "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\",\"stop_sequence\":null},\"usage\":{\"output_tokens\":20}}",
            "",
            "event: message_stop",
            "data: {\"type\":\"message_stop\"}",
            "",
        ).joinToString("\n")

        withServer({ exchange ->
            capturedPath.set(exchange.requestURI.toString())
            capturedKey.set(exchange.requestHeaders.getFirst("x-api-key"))
            capturedVersion.set(exchange.requestHeaders.getFirst("anthropic-version"))
            capturedBody.set(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            writeSse(exchange, sse)
        }) { baseUrl ->
            val model = testModel("$baseUrl/v1")
            val events = runBlocking {
                AnthropicProvider().stream(model, transcript(), StreamOptions(apiKey = "k")).toList()
            }
            assertTrue(events.first() is AssistantMessageEvent.Start)
            val deltas = events.filterIsInstance<AssistantMessageEvent.TextDelta>().joinToString("") { it.delta }
            assertEquals("你好", deltas)
            val thinking = events.filterIsInstance<AssistantMessageEvent.ThinkingDelta>().joinToString("") { it.delta }
            assertEquals("hmm ", thinking)
            val toolEnds = events.filterIsInstance<AssistantMessageEvent.ToolCallEnd>()
            assertEquals(1, toolEnds.size)
            assertEquals("toolu_1", toolEnds[0].toolCall.id)
            assertEquals("get_time", toolEnds[0].toolCall.name)
            assertEquals("UTC", toolEnds[0].toolCall.arguments["tz"]?.jsonPrimitive?.content)

            val done = events.filterIsInstance<AssistantMessageEvent.Done>().single()
            assertEquals(StopReason.TOOL_USE, done.reason)
            val message = done.message
            assertEquals("msg_1", message.responseId)
            assertEquals("claude-test", message.responseModel)
            assertEquals("tool_use", message.rawStopReason)
            assertEquals(16L, message.usage.input)
            assertEquals(20L, message.usage.output)
            assertEquals(4L, message.usage.cacheRead)
            assertEquals(2L, message.usage.cacheWrite)
            assertEquals(36L, message.usage.totalTokens)
            assertEquals(3, message.content.size)
            assertTrue(message.content[0] is ThinkingContent)
            assertEquals("hmm ", (message.content[0] as ThinkingContent).thinking)
            assertEquals("你好", (message.content[1] as TextContent).text)
            val call = message.content[2] as ToolCallContent
            assertEquals("toolu_1", call.id)
            assertEquals("UTC", call.arguments["tz"]?.jsonPrimitive?.content)

            assertEquals("/v1/messages", capturedPath.get())
            assertEquals("k", capturedKey.get())
            assertEquals("2023-06-01", capturedVersion.get())
            assertTrue(capturedBody.get().orEmpty().contains("\"stream\":true"))
        }
    }

    @Test
    fun reportsHttpErrorWithServerMessage() {
        withServer({ exchange ->
            val bytes = "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"invalid x-api-key\"}}".toByteArray()
            exchange.sendResponseHeaders(401, bytes.size.toLong())
            exchange.responseBody.write(bytes)
        }) { baseUrl ->
            val events = runBlocking {
                AnthropicProvider().stream(testModel("$baseUrl/v1"), TranscriptContext(listOf(UserMessage.ofText("hi"))), StreamOptions(apiKey = "bad")).toList()
            }
            val error = events.filterIsInstance<AssistantMessageEvent.Error>().single()
            assertEquals(StopReason.ERROR, error.reason)
            assertTrue(error.error.errorMessage.orEmpty().contains("HTTP 401: invalid x-api-key"))
        }
    }

    @Test
    fun refusalStopReasonMarksContentFiltered() {
        val sse = listOf(
            "data: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_2\",\"model\":\"claude-test\",\"usage\":{\"input_tokens\":5,\"output_tokens\":1}}}",
            "",
            "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}",
            "",
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"I cannot\"}}",
            "",
            "data: {\"type\":\"content_block_stop\",\"index\":0}",
            "",
            "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"refusal\"},\"usage\":{\"output_tokens\":2}}",
            "",
            "data: {\"type\":\"message_stop\"}",
            "",
        ).joinToString("\n")
        withServer({ exchange -> writeSse(exchange, sse) }) { baseUrl ->
            val events = runBlocking {
                AnthropicProvider().stream(testModel("$baseUrl/v1"), TranscriptContext(listOf(UserMessage.ofText("hi"))), StreamOptions(apiKey = "k")).toList()
            }
            val done = events.filterIsInstance<AssistantMessageEvent.Done>().single()
            assertEquals(StopReason.ERROR, done.reason)
            assertEquals(OutputAnomalyKind.CONTENT_FILTER, done.message.outputAnomaly?.kind)
            assertTrue(done.message.content.isEmpty())
            assertNotNull(done.message.errorMessage)
        }
    }

    @Test
    fun truncatedStreamWithoutStopReasonReportsInterrupted() {
        val sse = "data: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_3\",\"model\":\"claude-test\",\"usage\":{\"input_tokens\":5,\"output_tokens\":1}}}\n\n" +
            "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n" +
            "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"半截\"}}\n\n"
        withServer({ exchange -> writeSse(exchange, sse) }) { baseUrl ->
            val events = runBlocking {
                AnthropicProvider().stream(testModel("$baseUrl/v1"), TranscriptContext(listOf(UserMessage.ofText("hi"))), StreamOptions(apiKey = "k")).toList()
            }
            val error = events.filterIsInstance<AssistantMessageEvent.Error>().single()
            assertTrue(error.error.errorMessage.orEmpty().contains("中断"))
            assertEquals("半截", (error.error.content.first() as TextContent).text)
        }
    }
}