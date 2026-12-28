// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.gemini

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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiProviderTest {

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
                            put("additionalProperties", false)
                            put("nullable", true)
                        },
                    )
                    put(
                        "mode",
                        buildJsonObject {
                            put("type", buildJsonArray { add(JsonPrimitive("string")); add(JsonPrimitive("null")) })
                            put("enum", buildJsonArray { add(JsonPrimitive("fast")); add(JsonPrimitive("slow")) })
                        },
                    )
                },
            )
            put("required", JsonArray(listOf(JsonPrimitive("tz"))))
            put("$" + "schema", JsonPrimitive("https://json-schema.org/draft/2020-12/schema"))
        },
    )

    private fun testModel(
        baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
        input: List<String> = listOf("text"),
        reasoning: Boolean = false,
    ) = Model(
        id = "gemini-test",
        name = "Gemini Test",
        api = "gemini-generative-ai",
        provider = "gemini",
        baseUrl = baseUrl,
        reasoning = reasoning,
        input = input,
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
            block("http://127.0.0.1:${server.address.port}/v1beta")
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
                        thoughtSignature = "sig-call",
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
    fun buildsGenerateContentRequestFromTranscript() {
        val body = buildGeminiRequestBody(
            testModel(input = listOf("text", "image"), reasoning = true),
            transcript(),
            StreamOptions(maxTokens = 512, temperature = 0.3, reasoning = ThinkingLevel.MEDIUM),
        )

        val system = body["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject
        assertEquals("sys prompt", system["text"]?.jsonPrimitive?.content)

        val contents = body["contents"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "model", "user"), contents.map { it["role"]?.jsonPrimitive?.content })
        assertEquals("hi", contents[0]["parts"]!!.jsonArray[0].jsonObject["text"]?.jsonPrimitive?.content)

        val modelParts = contents[1]["parts"]!!.jsonArray.map { it.jsonObject }
        assertEquals("calling", modelParts[0]["text"]?.jsonPrimitive?.content)
        val functionCall = modelParts[1]["functionCall"]!!.jsonObject
        assertEquals("get_time", functionCall["name"]?.jsonPrimitive?.content)
        assertEquals("UTC", functionCall["args"]?.jsonObject?.get("tz")?.jsonPrimitive?.content)
        assertEquals("sig-call", modelParts[1]["thoughtSignature"]?.jsonPrimitive?.content)

        val functionResponse = contents[2]["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject
        assertEquals("c1", functionResponse["id"]?.jsonPrimitive?.content)
        assertEquals("get_time", functionResponse["name"]?.jsonPrimitive?.content)
        assertEquals("12:00", functionResponse["response"]?.jsonObject?.get("output")?.jsonPrimitive?.content)

        val declaration = body["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject
        assertEquals("get_time", declaration["name"]?.jsonPrimitive?.content)
        val parameters = declaration["parameters"]!!.jsonObject
        assertEquals("object", parameters["type"]?.jsonPrimitive?.content)
        assertFalse(parameters.containsKey("$" + "schema"))
        val props = parameters["properties"]!!.jsonObject
        val tz = props["tz"]!!.jsonObject
        assertFalse(tz.containsKey("additionalProperties"))
        assertEquals(true, tz["nullable"]?.jsonPrimitive?.content?.toBoolean())
        val mode = props["mode"]!!.jsonObject
        assertEquals("string", mode["type"]?.jsonPrimitive?.content)
        assertEquals(true, mode["nullable"]?.jsonPrimitive?.content?.toBoolean())

        val generation = body["generationConfig"]!!.jsonObject
        assertEquals(512, generation["maxOutputTokens"]?.jsonPrimitive?.content?.toInt())
        assertEquals(0.3, generation["temperature"]?.jsonPrimitive?.content?.toDouble()!!, 0.0001)
        val thinking = generation["thinkingConfig"]!!.jsonObject
        assertEquals(true, thinking["includeThoughts"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals(4096, thinking["thinkingBudget"]?.jsonPrimitive?.content?.toInt())
    }

    @Test
    fun sendsImagesAsInlineDataOnlyForVisionModels() {
        val context = TranscriptContext(
            listOf(
                UserMessage(
                    content = listOf(TextContent("look"), ImageContent(data = "QUJD", mimeType = "image/png")),
                    timestamp = 1L,
                ),
            ),
        )
        val vision = buildGeminiRequestBody(testModel(input = listOf("text", "image")), context, StreamOptions())
        val parts = vision["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray.map { it.jsonObject }
        val inline = parts[1]["inlineData"]!!.jsonObject
        assertEquals("image/png", inline["mimeType"]?.jsonPrimitive?.content)
        assertEquals("QUJD", inline["data"]?.jsonPrimitive?.content)

        val textOnly = buildGeminiRequestBody(testModel(), context, StreamOptions())
        val textParts = textOnly["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray.map { it.jsonObject }
        assertEquals(1, textParts.size)
        assertEquals("look", textParts[0]["text"]?.jsonPrimitive?.content)
    }

    @Test
    fun omitsThinkingConfigWhenOffOrNotReasoning() {
        val off = buildGeminiRequestBody(
            testModel(reasoning = true),
            TranscriptContext(listOf(UserMessage.ofText("hi"))),
            StreamOptions(reasoning = ThinkingLevel.OFF),
        )
        assertNull(off["generationConfig"]?.jsonObject?.get("thinkingConfig"))

        val notReasoning = buildGeminiRequestBody(
            testModel(reasoning = false),
            TranscriptContext(listOf(UserMessage.ofText("hi"))),
            StreamOptions(reasoning = ThinkingLevel.HIGH),
        )
        assertNull(notReasoning["generationConfig"]?.jsonObject?.get("thinkingConfig"))
    }

    @Test
    fun resolvesStreamAndModelsUrl() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse",
            ProviderEndpoints.geminiStreamUrl("https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-pro"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse",
            ProviderEndpoints.geminiStreamUrl("https://generativelanguage.googleapis.com/v1beta/", "models/gemini-2.5-pro"),
        )
        assertEquals(
            "https://relay.test/gemini/models/gemini-2.5-pro:streamGenerateContent?alt=sse",
            ProviderEndpoints.geminiStreamUrl("https://relay.test/gemini", "gemini-2.5-pro"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models",
            ProviderEndpoints.geminiModelsUrl("https://generativelanguage.googleapis.com/v1beta"),
        )
    }

    @Test
    fun streamsSseThinkingTextFunctionCallAndUsageIntoEvents() {
        val capturedPath = AtomicReference<String?>()
        val capturedKey = AtomicReference<String?>()
        val capturedBody = AtomicReference<String?>()
        val sse = listOf(
            "data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"想一下\",\"thought\":true},{\"text\":\"你好\"}]}}],\"usageMetadata\":{\"promptTokenCount\":10,\"candidatesTokenCount\":5,\"thoughtsTokenCount\":3,\"totalTokenCount\":18},\"modelVersion\":\"gemini-test\",\"responseId\":\"resp_1\"}",
            "",
            "data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"functionCall\":{\"name\":\"get_time\",\"args\":{\"tz\":\"UTC\"}},\"thoughtSignature\":\"sig123\"}]}}]}",
            "",
            "data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":10,\"candidatesTokenCount\":8,\"thoughtsTokenCount\":3,\"totalTokenCount\":21}}",
            "",
        ).joinToString("\n")

        withServer({ exchange ->
            capturedPath.set(exchange.requestURI.toString())
            capturedKey.set(exchange.requestHeaders.getFirst("x-goog-api-key"))
            capturedBody.set(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            writeSse(exchange, sse)
        }) { baseUrl ->
            val events = runBlocking {
                GeminiProvider().stream(testModel(baseUrl), transcript(), StreamOptions(apiKey = "k")).toList()
            }
            assertTrue(events.first() is AssistantMessageEvent.Start)
            assertEquals("想一下", events.filterIsInstance<AssistantMessageEvent.ThinkingDelta>().joinToString("") { it.delta })
            assertEquals("你好", events.filterIsInstance<AssistantMessageEvent.TextDelta>().joinToString("") { it.delta })
            val toolEnds = events.filterIsInstance<AssistantMessageEvent.ToolCallEnd>()
            assertEquals(1, toolEnds.size)
            assertEquals("get_time", toolEnds[0].toolCall.name)
            assertEquals("gemini_call_0", toolEnds[0].toolCall.id)
            assertEquals("sig123", toolEnds[0].toolCall.thoughtSignature)
            assertEquals("UTC", toolEnds[0].toolCall.arguments["tz"]?.jsonPrimitive?.content)

            val done = events.filterIsInstance<AssistantMessageEvent.Done>().single()
            assertEquals(StopReason.TOOL_USE, done.reason)
            val message = done.message
            assertEquals("resp_1", message.responseId)
            assertEquals("gemini-test", message.responseModel)
            assertEquals("STOP", message.rawStopReason)
            assertEquals(10L, message.usage.input)
            assertEquals(11L, message.usage.output)
            assertEquals(3L, message.usage.reasoning)
            assertEquals(21L, message.usage.totalTokens)
            assertTrue(message.content[0] is ThinkingContent)
            assertEquals("你好", (message.content[1] as TextContent).text)
            val call = message.content[2] as ToolCallContent
            assertEquals("get_time", call.name)
            assertEquals("sig123", call.thoughtSignature)

            assertEquals("/v1beta/models/gemini-test:streamGenerateContent?alt=sse", capturedPath.get())
            assertEquals("k", capturedKey.get())
            assertTrue(capturedBody.get().orEmpty().contains("\"systemInstruction\""))
        }
    }

    @Test
    fun reportsHttpErrorWithServerMessage() {
        withServer({ exchange ->
            val bytes = "{\"error\":{\"code\":400,\"message\":\"API key not valid\",\"status\":\"INVALID_ARGUMENT\"}}".toByteArray()
            exchange.sendResponseHeaders(400, bytes.size.toLong())
            exchange.responseBody.write(bytes)
        }) { baseUrl ->
            val events = runBlocking {
                GeminiProvider().stream(testModel(baseUrl), TranscriptContext(listOf(UserMessage.ofText("hi"))), StreamOptions(apiKey = "bad")).toList()
            }
            val error = events.filterIsInstance<AssistantMessageEvent.Error>().single()
            assertEquals(StopReason.ERROR, error.reason)
            assertTrue(error.error.errorMessage.orEmpty().contains("HTTP 400: API key not valid"))
        }
    }

    @Test
    fun safetyFinishReasonMarksContentFiltered() {
        val sse = listOf(
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"partial\"}]}}]}",
            "",
            "data: {\"candidates\":[{\"content\":{\"parts\":[]},\"finishReason\":\"SAFETY\"}]}",
            "",
        ).joinToString("\n")
        withServer({ exchange -> writeSse(exchange, sse) }) { baseUrl ->
            val events = runBlocking {
                GeminiProvider().stream(testModel(baseUrl), TranscriptContext(listOf(UserMessage.ofText("hi"))), StreamOptions(apiKey = "k")).toList()
            }
            val done = events.filterIsInstance<AssistantMessageEvent.Done>().single()
            assertEquals(StopReason.ERROR, done.reason)
            assertEquals(OutputAnomalyKind.CONTENT_FILTER, done.message.outputAnomaly?.kind)
            assertTrue(done.message.content.isEmpty())
            assertTrue(done.message.errorMessage.orEmpty().contains("SAFETY"))
        }
    }

    @Test
    fun sanitizeGeminiSchemaDropsUnsupportedKeywords() {
        val schema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put("properties", buildJsonObject { put("x", buildJsonObject { put("type", "string"); put("oneOf", JsonNull) }) })
            put("oneOf", buildJsonArray { add(buildJsonObject { put("type", "string") }); add(buildJsonObject { put("type", "number") }) })
            put("default", JsonPrimitive("a"))
        }
        val sanitized = sanitizeGeminiSchema(schema) as JsonObject
        assertFalse(sanitized.containsKey("additionalProperties"))
        assertEquals("object", sanitized["type"]?.jsonPrimitive?.content)
        assertEquals("a", sanitized["default"]?.jsonPrimitive?.content)
        assertEquals(2, sanitized["anyOf"]?.jsonArray?.size)
        val x = sanitized["properties"]!!.jsonObject["x"]!!.jsonObject
        assertFalse(x.containsKey("oneOf"))
        assertEquals("string", x["type"]?.jsonPrimitive?.content)
    }
}