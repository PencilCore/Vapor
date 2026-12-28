// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.openai

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.AssistantMessageEventStream
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.OutputAnomalyKind
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ThinkingContent
import com.pencilcore.vapor.core.Tool
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.UserMessage
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCompatibleProviderTest {

    private val timeTool = Tool(
        name = "get_time",
        description = "Get current time",
        parameters = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
        },
    )

    private fun testModel(baseUrl: String) = Model(
        id = "test-model",
        name = "Test Model",
        api = "openai-completions",
        provider = "openai",
        baseUrl = baseUrl,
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
            block("http://127.0.0.1:${server.address.port}/v1")
        } finally {
            server.stop(0)
        }
    }

    private fun writeSse(exchange: HttpExchange, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "text/event-stream")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.write(bytes)
        exchange.responseBody.flush()
    }

    @Test
    fun buildsChatCompletionsRequestFromTranscript() {
        val context = TranscriptContext(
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

        val body = buildRequestBody(
            testModel("https://example.test/v1"),
            context,
            StreamOptions(apiKey = "k", maxTokens = 256, temperature = 0.2),
        )

        assertEquals("test-model", body["model"]?.jsonPrimitive?.content)
        assertEquals(true, body["stream"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals(true, body["stream_options"]?.jsonObject?.get("include_usage")?.jsonPrimitive?.content?.toBoolean())
        assertEquals(256, body["max_tokens"]?.jsonPrimitive?.content?.toInt())
        assertEquals(0.2, body["temperature"]?.jsonPrimitive?.content?.toDouble()!!, 0.0001)

        val messages = body["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("system", "user", "assistant", "tool"), messages.map { it["role"]?.jsonPrimitive?.content })
        assertEquals("sys prompt", messages[0]["content"]?.jsonPrimitive?.content)
        assertEquals("hi", messages[1]["content"]?.jsonPrimitive?.content)
        assertEquals("calling", messages[2]["content"]?.jsonPrimitive?.content)
        val toolCall = messages[2]["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("c1", toolCall["id"]?.jsonPrimitive?.content)
        assertEquals("get_time", toolCall["function"]?.jsonObject?.get("name")?.jsonPrimitive?.content)
        assertEquals("{\"tz\":\"UTC\"}", toolCall["function"]?.jsonObject?.get("arguments")?.jsonPrimitive?.content)
        assertEquals("c1", messages[3]["tool_call_id"]?.jsonPrimitive?.content)
        assertEquals("12:00", messages[3]["content"]?.jsonPrimitive?.content)

        val tools = body["tools"]!!.jsonArray
        assertEquals(1, tools.size)
        assertEquals("get_time", tools[0].jsonObject["function"]?.jsonObject?.get("name")?.jsonPrimitive?.content)
    }

    @Test
    fun deepSeekReplaysReasoningContentOnAssistantHistory() {
        val deepSeek = Model(
            id = "deepseek-flash",
            name = "DeepSeek Flash",
            api = "openai-completions",
            provider = "openai",
            baseUrl = "https://api.deepseek.com/v1",
            reasoning = true,
            brand = "DEEPSEEK",
        )
        val context = TranscriptContext(
            listOf(
                SystemMessage(content = "sys prompt", toolsAdded = listOf(timeTool)),
                UserMessage.ofText("hi"),
                AssistantMessage(
                    content = listOf(
                        ThinkingContent("我需要调用 get_time 查时间。"),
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

        val body = buildRequestBody(deepSeek, context, StreamOptions(apiKey = "k", maxTokens = 256))
        val messages = body["messages"]!!.jsonArray.map { it.jsonObject }
        val assistant = messages[2]
        assertEquals("assistant", assistant["role"]?.jsonPrimitive?.content)
        assertEquals("我需要调用 get_time 查时间。", assistant["reasoning_content"]?.jsonPrimitive?.content)
        assertEquals("c1", assistant["tool_calls"]!!.jsonArray[0].jsonObject["id"]?.jsonPrimitive?.content)
    }

    @Test
    fun nonDeepSeekModelDoesNotSendReasoningContent() {
        val context = TranscriptContext(
            listOf(
                SystemMessage(content = "sys prompt", toolsAdded = listOf(timeTool)),
                UserMessage.ofText("hi"),
                AssistantMessage(
                    content = listOf(
                        ThinkingContent("先想想"),
                        TextContent("calling"),
                        ToolCallContent(
                            id = "c1",
                            name = "get_time",
                            arguments = buildJsonObject { put("tz", "UTC") },
                        ),
                    ),
                    stopReason = StopReason.TOOL_USE,
                ),
            ),
        )

        val body = buildRequestBody(
            testModel("https://example.test/v1").copy(reasoning = true, brand = "OPENAI"),
            context,
            StreamOptions(apiKey = "k", maxTokens = 256),
        )
        val assistant = body["messages"]!!.jsonArray.map { it.jsonObject }[2]
        assertNull(assistant["reasoning_content"])
    }

    @Test
    fun resolvesChatCompletionsUrl() {
        assertEquals("https://api.test/v1/chat/completions", resolveChatCompletionsUrl("https://api.test/v1/"))
        assertEquals("https://api.test/v1/chat/completions", resolveChatCompletionsUrl("https://api.test/v1/chat/completions"))
    }

    @Test
    fun streamsSseTextToolCallAndUsageIntoPiEvents() {
        val capturedAuth = AtomicReference<String?>()
        val capturedBody = AtomicReference<String?>()
        val sse = listOf(
            """data: {"id":"cmpl-1","model":"test-model","choices":[{"index":0,"delta":{"role":"assistant","content":"Hel"},"finish_reason":null}]}""",
            """data: {"id":"cmpl-1","choices":[{"index":0,"delta":{"content":"lo"},"finish_reason":null}]}""",
            """data: {"id":"cmpl-1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_abc","type":"function","function":{"name":"get_time","arguments":"{\"tz\":"}}]},"finish_reason":null}]}""",
            """data: {"id":"cmpl-1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"UTC\"}"}}]},"finish_reason":null}]}""",
            """data: {"id":"cmpl-1","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
            """data: {"id":"cmpl-1","choices":[],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15,"prompt_tokens_details":{"cached_tokens":2},"completion_tokens_details":{"reasoning_tokens":1}}}""",
            "data: [DONE]",
        ).joinToString("\n\n") + "\n\n"

        withServer({ exchange ->
            capturedAuth.set(exchange.requestHeaders.getFirst("Authorization"))
            capturedBody.set(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            writeSse(exchange, sse)
        }) { baseUrl ->
            val context = TranscriptContext(
                listOf(
                    SystemMessage(content = "be brief", toolsAdded = listOf(timeTool)),
                    UserMessage.ofText("what time is it?"),
                ),
            )
            val provider = OpenAiCompatibleProvider()
            val events: List<AssistantMessageEvent> = runBlocking {
                provider.stream(
                    testModel(baseUrl),
                    context,
                    StreamOptions(apiKey = "secret-key"),
                ).toList()
            }

            assertTrue(events.first() is AssistantMessageEvent.Start)
            val deltas = events.filterIsInstance<AssistantMessageEvent.TextDelta>().map { it.delta }
            assertEquals(listOf("Hel", "lo"), deltas)
            assertTrue(events.any { it is AssistantMessageEvent.TextEnd })
            val toolCallEnds = events.filterIsInstance<AssistantMessageEvent.ToolCallEnd>()
            assertEquals(1, toolCallEnds.size)
            val toolCall = toolCallEnds[0].toolCall
            assertEquals("call_abc", toolCall.id)
            assertEquals("get_time", toolCall.name)
            assertEquals("{\"tz\":\"UTC\"}", toolCall.arguments.toString())
            assertNull(toolCall.argumentsError)
            assertTrue(events.any { it is AssistantMessageEvent.ToolCallDelta })

            val done = events.last() as AssistantMessageEvent.Done
            assertEquals(StopReason.TOOL_USE, done.reason)
            val message = done.message
            assertEquals("Hello", message.textContent)
            assertEquals("cmpl-1", message.responseId)
            assertEquals("test-model", message.responseModel)
            assertEquals("tool_calls", message.rawStopReason)
            assertEquals(10L, message.usage.input)
            assertEquals(5L, message.usage.output)
            assertEquals(2L, message.usage.cacheRead)
            assertEquals(1L, message.usage.reasoning)
            assertEquals(15L, message.usage.totalTokens)
            assertEquals(1, message.toolCalls.size)

            assertEquals("Bearer secret-key", capturedAuth.get())
            val requestJson = Json.parseToJsonElement(capturedBody.get()!!).jsonObject
            assertEquals("test-model", requestJson["model"]?.jsonPrimitive?.content)
            val requestMessages = requestJson["messages"]!!.jsonArray
            assertEquals("system", requestMessages[0].jsonObject["role"]?.jsonPrimitive?.content)
            assertEquals("be brief", requestMessages[0].jsonObject["content"]?.jsonPrimitive?.content)
            assertEquals("what time is it?", requestMessages[1].jsonObject["content"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun invalidToolArgumentsBecomeArgumentsErrorInsteadOfThrowing() {
        val sse = listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_bad","type":"function","function":{"name":"get_time","arguments":"{\"tz\":"}}]},"finish_reason":null}]}""",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
            "data: [DONE]",
        ).joinToString("\n\n") + "\n\n"

        withServer({ exchange -> writeSse(exchange, sse) }) { baseUrl ->
            val events = runBlocking {
                OpenAiCompatibleProvider().stream(
                    testModel(baseUrl),
                    TranscriptContext(listOf(UserMessage.ofText("hi"))),
                    StreamOptions(apiKey = "k"),
                ).toList()
            }
            val done = events.last() as AssistantMessageEvent.Done
            assertEquals(StopReason.TOOL_USE, done.reason)
            val call = done.message.toolCalls.single()
            assertEquals("call_bad", call.id)
            assertEquals("get_time", call.name)
            assertNotNull(call.argumentsError)
            assertTrue(call.arguments.toString() == "{}")
        }
    }

    @Test
    fun httpErrorBecomesErrorEvent() {
        withServer({ exchange ->
            val body = """{"error":{"message":"bad key","type":"invalid_request_error"}}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(401, body.size.toLong())
            exchange.responseBody.write(body)
        }) { baseUrl ->
            val events = runBlocking {
                OpenAiCompatibleProvider().stream(
                    testModel(baseUrl),
                    TranscriptContext(listOf(UserMessage.ofText("hi"))),
                    StreamOptions(apiKey = "wrong"),
                ).toList()
            }
            assertEquals(1, events.size)
            val error = events[0] as AssistantMessageEvent.Error
            assertEquals(StopReason.ERROR, error.reason)
            assertEquals(StopReason.ERROR, error.error.stopReason)
            assertTrue(error.error.errorMessage!!.contains("HTTP 401"))
            assertTrue(error.error.errorMessage!!.contains("bad key"))
        }
    }

    @Test
    fun midStreamErrorKeepsAlreadyStreamedContent() {
        withServer({ exchange ->
            val body = buildString {
                append("data: {\"choices\":[{\"delta\":{\"content\":\"半截回答\"}}]}\n\n")
                append("data: {broken json}\n\n")
            }
            writeSse(exchange, body)
        }) { baseUrl ->
            val events = runBlocking {
                OpenAiCompatibleProvider().stream(
                    testModel(baseUrl),
                    TranscriptContext(listOf(UserMessage.ofText("hi"))),
                    StreamOptions(apiKey = "k"),
                ).toList()
            }
            val error = events.filterIsInstance<AssistantMessageEvent.Error>().single()
            assertEquals(StopReason.ERROR, error.reason)
            assertEquals(StopReason.ERROR, error.error.stopReason)
            assertEquals("半截回答", error.error.textContent)
            assertNotNull(error.error.errorMessage)
        }
    }

    @Test
    fun streamClosedWithoutCompletionMarkerBecomesInterruptedError() {
        // 模拟网络 / 代理在流中途直接关连接：既不送 finish_reason 也不送 [DONE]。
        withServer({ exchange ->
            val body = buildString {
                append("data: {\"choices\":[{\"delta\":{\"content\":\"写到一半\"}}]}\n\n")
            }
            writeSse(exchange, body)
        }) { baseUrl ->
            val events = runBlocking {
                OpenAiCompatibleProvider().stream(
                    testModel(baseUrl),
                    TranscriptContext(listOf(UserMessage.ofText("写一篇长文"))),
                    StreamOptions(apiKey = "k"),
                ).toList()
            }
            val error = events.filterIsInstance<AssistantMessageEvent.Error>().single()
            assertEquals(StopReason.ERROR, error.reason)
            assertEquals(StopReason.ERROR, error.error.stopReason)
            assertEquals("写到一半", error.error.textContent)
            assertNotNull(error.error.errorMessage)
        }
    }

    @Test
    fun repeatedTextStreamIsTruncatedAndMarkedAsOutputAnomaly() {
        val unit = "这是一段模型陷入循环之后反复输出的完整句子，用来验证流式重复检测能够准确截断重复内容。"
        val body = buildString {
            repeat(12) {
                append("""data: {"choices":[{"index":0,"delta":{"content":${JsonPrimitive(unit)}},"finish_reason":null}]}""")
                append("\n\n")
            }
            append("""data: {"choices":[{"index":0,"delta":{},"finish_reason":"length"}]}""")
            append("\n\n")
            append("data: [DONE]\n\n")
        }
        withServer({ exchange -> writeSse(exchange, body) }) { baseUrl ->
            val events = runBlocking {
                OpenAiCompatibleProvider().stream(
                    testModel(baseUrl),
                    TranscriptContext(listOf(UserMessage.ofText("hi"))),
                    StreamOptions(apiKey = "k"),
                ).toList()
            }
            val done = events.last() as AssistantMessageEvent.Done
            assertEquals(StopReason.OUTPUT_ANOMALY, done.reason)
            val anomaly = done.message.outputAnomaly
            assertNotNull(anomaly)
            assertEquals(OutputAnomalyKind.REPEATED_TEXT, anomaly!!.kind)
            assertEquals(unit, done.message.textContent)
        }
    }

    @Test
    fun abortedSignalBeforeStartEmitsAbortedError() {
        val signal = com.pencilcore.vapor.core.AbortSignal().apply { abort() }
        val events = runBlocking {
            OpenAiCompatibleProvider().stream(
                testModel("http://127.0.0.1:1/v1"),
                TranscriptContext(listOf(UserMessage.ofText("hi"))),
                StreamOptions(apiKey = "k", signal = signal),
            ).toList()
        }
        val error = events.single() as AssistantMessageEvent.Error
        assertEquals(StopReason.ABORTED, error.reason)
        assertEquals(StopReason.ABORTED, error.error.stopReason)
    }

    @Test
    fun finishReasonMaxTokensAliasMapsToLength() {
        val sse = listOf(
            """data: {"choices":[{"index":0,"delta":{"content":"写了一半"},"finish_reason":null}]}""",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"max_tokens"}]}""",
            "data: [DONE]",
        ).joinToString("\n\n") + "\n\n"
        withServer({ exchange -> writeSse(exchange, sse) }) { baseUrl ->
            val events = runBlocking {
                OpenAiCompatibleProvider().stream(
                    testModel(baseUrl),
                    TranscriptContext(listOf(UserMessage.ofText("hi"))),
                    StreamOptions(apiKey = "k"),
                ).toList()
            }
            val done = events.last() as AssistantMessageEvent.Done
            assertEquals(StopReason.LENGTH, done.reason)
            assertEquals(StopReason.LENGTH, done.message.stopReason)
            assertEquals("写了一半", done.message.textContent)
        }
    }

    @Test
    fun stopReportedWhenUsageHitsRequestedLimitBecomesLength() {
        val sse = listOf(
            """data: {"choices":[{"index":0,"delta":{"content":"正好写满输出上限"},"finish_reason":null}]}""",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
            """data: {"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}""",
            "data: [DONE]",
        ).joinToString("\n\n") + "\n\n"
        withServer({ exchange -> writeSse(exchange, sse) }) { baseUrl ->
            val events = runBlocking {
                OpenAiCompatibleProvider().stream(
                    testModel(baseUrl),
                    TranscriptContext(listOf(UserMessage.ofText("hi"))),
                    StreamOptions(apiKey = "k", maxTokens = 5),
                ).toList()
            }
            val done = events.last() as AssistantMessageEvent.Done
            assertEquals(StopReason.LENGTH, done.reason)
            assertEquals(StopReason.LENGTH, done.message.stopReason)
        }
    }

    @Test
    fun safetyFinishReasonIsTreatedAsContentFilter() {
        val sse = listOf(
            """data: {"choices":[{"index":0,"delta":{"content":"被拦截前的内容"},"finish_reason":null}]}""",
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"safety"}]}""",
            "data: [DONE]",
        ).joinToString("\n\n") + "\n\n"
        withServer({ exchange -> writeSse(exchange, sse) }) { baseUrl ->
            val events = runBlocking {
                OpenAiCompatibleProvider().stream(
                    testModel(baseUrl),
                    TranscriptContext(listOf(UserMessage.ofText("hi"))),
                    StreamOptions(apiKey = "k"),
                ).toList()
            }
            val done = events.last() as AssistantMessageEvent.Done
            assertEquals(StopReason.ERROR, done.reason)
            assertNotNull(done.message.outputAnomaly)
            assertEquals(OutputAnomalyKind.CONTENT_FILTER, done.message.outputAnomaly!!.kind)
        }
    }

    @Test
    fun orphanToolResultIsDroppedAndMissingToolResultIsStubbed() {
        val assistant = AssistantMessage(
            content = listOf(
                ToolCallContent(id = "c1", name = "get_time"),
                ToolCallContent(id = "c2", name = "get_time"),
            ),
        )
        val onlyC1 = ToolResultMessage(toolCallId = "c1", toolName = "get_time", content = listOf(TextContent("12:00")))
        val orphan = ToolResultMessage(toolCallId = "ghost", toolName = "get_time", content = listOf(TextContent("??")))
        val context = TranscriptContext(listOf(UserMessage.ofText("hi"), assistant, onlyC1, orphan))
        val messages = buildRequestBody(testModel("https://example.test/v1"), context, StreamOptions())
            .getValue("messages").jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "tool", "tool"), messages.map { it["role"]?.jsonPrimitive?.content })
        assertEquals("c1", messages[2]["tool_call_id"]?.jsonPrimitive?.content)
        assertEquals("c2", messages[3]["tool_call_id"]?.jsonPrimitive?.content)
        assertEquals(MISSING_TOOL_RESULT_TEXT, messages[3]["content"]?.jsonPrimitive?.content)
        assertTrue(messages.none { it["tool_call_id"]?.jsonPrimitive?.content == "ghost" })
    }

    @Test
    fun healingRepairsInvalidHistoricalToolArgumentsOnlyWhenRequested() {
        val displayTool = Tool(
            name = "display",
            description = "display",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("action", buildJsonObject { put("type", "string") }) })
                put("required", JsonArray(listOf(JsonPrimitive("action"))))
            },
        )
        val badCall = ToolCallContent(
            id = "c1",
            name = "display",
            arguments = buildJsonObject { put("steps", "[{\"action\":\"wait\"}]") },
        )
        val context = TranscriptContext(
            listOf(
                SystemMessage(content = "sys", toolsAdded = listOf(displayTool)),
                UserMessage.ofText("hi"),
                AssistantMessage(content = listOf(badCall)),
                ToolResultMessage(toolCallId = "c1", toolName = "display", content = listOf(TextContent("Validation failed"))),
            ),
        )
        // 平时不发修复版：历史前缀保持原样，提示缓存不失效。
        val normal = buildRequestBody(testModel("https://example.test/v1"), context, StreamOptions())
            .getValue("messages").jsonArray.map { it.jsonObject }
        assertTrue(normal[2]["tool_calls"].toString().contains("steps"))
        val healed = buildRequestBody(
            testModel("https://example.test/v1"),
            context,
            StreamOptions(),
            repairHistoricalToolCalls = true,
        ).getValue("messages").jsonArray.map { it.jsonObject }
        val args = healed[2]["tool_calls"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["arguments"]!!
            .jsonPrimitive.content
        assertEquals("{}", args)
    }

    @Test
    fun http400InvalidRequestRetriesWithHealedHistory() {
        val hits = java.util.concurrent.atomic.AtomicInteger(0)
        val capturedBodies = java.util.Collections.synchronizedList(mutableListOf<String>())
        withServer({ exchange ->
            capturedBodies.add(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            if (hits.incrementAndGet() == 1) {
                val body = """{"error":{"message":"Invalid request","type":"invalid_request_error"}}""".toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(400, body.size.toLong())
                exchange.responseBody.write(body)
            } else {
                writeSse(
                    exchange,
                    "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"好了\"},\"finish_reason\":null}]}\n\n" +
                        "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n",
                )
            }
        }) { baseUrl ->
            val displayTool = Tool(
                name = "display",
                description = "display",
                parameters = buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject { put("action", buildJsonObject { put("type", "string") }) })
                    put("required", JsonArray(listOf(JsonPrimitive("action"))))
                },
            )
            val context = TranscriptContext(
                listOf(
                    SystemMessage(content = "sys", toolsAdded = listOf(displayTool)),
                    UserMessage.ofText("hi"),
                    AssistantMessage(
                        content = listOf(
                            ToolCallContent(
                                id = "c1",
                                name = "display",
                                arguments = buildJsonObject { put("steps", "[{\"action\":\"wait\"}]") },
                            ),
                        ),
                    ),
                    ToolResultMessage(toolCallId = "c1", toolName = "display", content = listOf(TextContent("Validation failed"))),
                ),
            )
            val events = runBlocking {
                OpenAiCompatibleProvider().stream(testModel(baseUrl), context, StreamOptions(apiKey = "k")).toList()
            }
            assertTrue(events.last() is AssistantMessageEvent.Done)
            assertEquals(2, hits.get())
            assertTrue(capturedBodies[0].contains("\"arguments\":\"{\\\"steps\\\""))
            assertTrue(capturedBodies[1].contains("\"arguments\":\"{}\""))
        }
    }

    @Test
    fun maxTokens400IsNotRetriedAsInvalidRequest() {
        val hits = java.util.concurrent.atomic.AtomicInteger(0)
        withServer({ exchange ->
            hits.incrementAndGet()
            val body = """{"error":{"message":"Requested max_tokens 393220 exceeds the model maximum of 393216","type":"invalid_request_error"}}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(400, body.size.toLong())
            exchange.responseBody.write(body)
        }) { baseUrl ->
            val events = runBlocking {
                OpenAiCompatibleProvider().stream(
                    testModel(baseUrl),
                    TranscriptContext(listOf(UserMessage.ofText("hi"))),
                    StreamOptions(apiKey = "k"),
                ).toList()
            }
            assertEquals(1, hits.get())
            val error = events.single() as AssistantMessageEvent.Error
            assertTrue(error.error.errorMessage!!.contains("max_tokens"))
        }
    }
}