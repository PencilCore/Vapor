// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.gemini

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.AssistantMessageEventStream
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.LlmMessage
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.OutputGuardPolicy
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.Usage
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.core.getCurrentSystemPrompt
import com.pencilcore.vapor.core.getCurrentTools
import com.pencilcore.vapor.core.privacy.EndpointPolicy
import com.pencilcore.vapor.provider.ProviderEndpoints
import com.pencilcore.vapor.provider.openai.JSON_MEDIA_TYPE
import com.pencilcore.vapor.provider.openai.StreamAccumulator
import com.pencilcore.vapor.provider.openai.defaultOkHttpClient
import com.pencilcore.vapor.provider.openai.nonVisionImageNote
import com.pencilcore.vapor.provider.providerEventStream
import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Google Gemini 原生 generateContent 流式服务商
 * （`POST {baseUrl}/models/{model}:streamGenerateContent?alt=sse`）。
 *
 * 请求侧：systemInstruction 单独字段；contents 用 user / model 两角色（工具结果翻转成 user 的 functionResponse）；
 * 工具声明走 functionDeclarations（参数 schema 按 Gemini Schema 白名单清洗）；思考强度映射成 thinkingConfig。
 * 响应侧：每个 SSE data 是一个 GenerateContentResponse，解析 parts 里的 text / thought / functionCall / inlineData。
 */
class GeminiProvider(
    private val client: OkHttpClient = defaultOkHttpClient(),
    private val outputGuardPolicy: OutputGuardPolicy = OutputGuardPolicy.DEFAULT,
) : StreamFn {

    override fun stream(model: Model, context: TranscriptContext, options: StreamOptions): AssistantMessageEventStream {
        val state = GeminiStreamState()
        return providerEventStream(
            model = model,
            context = context,
            options = options,
            client = client,
            outputGuardPolicy = outputGuardPolicy,
            buildRequest = { buildGeminiRequest(model, context, options) },
            handleData = { chunk, accumulator, emit -> state.handle(chunk, accumulator, emit) },
        )
    }

    private fun buildGeminiRequest(model: Model, context: TranscriptContext, options: StreamOptions): Request {
        val body = buildGeminiRequestBody(model, context, options)
        val url = ProviderEndpoints.geminiStreamUrl(model.baseUrl, model.id)
        if (!EndpointPolicy.isPlainHttpAllowed(url)) {
            throw IOException(EndpointPolicy.rejectionMessage(EndpointPolicy.hostOf(url) ?: "远程地址"))
        }
        val explicitHeaders = model.headers + options.headers
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
        options.apiKey?.takeIf { it.isNotBlank() }?.let { builder.header("x-goog-api-key", it) }
        for ((name, value) in explicitHeaders) {
            builder.header(name, value)
        }
        return builder.post(body.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
    }
}

/** 组装 Gemini generateContent 请求体（独立出来便于单测直接断言请求结构）。 */
fun buildGeminiRequestBody(
    model: Model,
    context: TranscriptContext,
    options: StreamOptions,
): JsonObject = buildJsonObject {
    val messages = context.messages
    val systemPrompt = getCurrentSystemPrompt(messages)
    if (systemPrompt.isNotEmpty()) {
        put(
            "systemInstruction",
            buildJsonObject {
                put(
                    "parts",
                    buildJsonArray {
                        add(buildJsonObject { put("text", systemPrompt) })
                    },
                )
            },
        )
    }
    put("contents", buildGeminiContents(messages, allowImages = model.input.contains("image")))

    val tools = getCurrentTools(messages)
    if (tools.isNotEmpty()) {
        put(
            "tools",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put(
                            "functionDeclarations",
                            buildJsonArray {
                                for (tool in tools) {
                                    add(
                                        buildJsonObject {
                                            put("name", tool.name)
                                            put("description", tool.description)
                                            put("parameters", sanitizeGeminiSchema(tool.parameters))
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            },
        )
    }

    val generationConfig = buildJsonObject {
        (options.maxTokens ?: model.maxTokens.takeIf { it > 0 })?.let { put("maxOutputTokens", it) }
        options.temperature?.let { put("temperature", it) }
        if (model.reasoning && options.reasoning != null && options.reasoning != ThinkingLevel.OFF) {
            put(
                "thinkingConfig",
                buildJsonObject {
                    put("includeThoughts", true)
                    when (options.reasoning) {
                        ThinkingLevel.MINIMAL -> put("thinkingBudget", 512)
                        ThinkingLevel.LOW -> put("thinkingBudget", 1024)
                        ThinkingLevel.MEDIUM -> put("thinkingBudget", 4096)
                        ThinkingLevel.HIGH -> put("thinkingBudget", 8192)
                        ThinkingLevel.XHIGH -> put("thinkingBudget", 16384)
                        ThinkingLevel.MAX -> put("thinkingBudget", 24576)
                        // DEFAULT：只请求思考摘要，预算交给模型自行决定
                        else -> Unit
                    }
                },
            )
        }
    }
    if (generationConfig.isNotEmpty()) put("generationConfig", generationConfig)
}

private class GeminiTurn(val role: String, val parts: MutableList<JsonObject>)

private fun buildGeminiContents(messages: List<LlmMessage>, allowImages: Boolean): JsonArray {
    val turns = mutableListOf<GeminiTurn>()
    fun addTurn(role: String, parts: List<JsonObject>) {
        if (parts.isEmpty()) return
        val last = turns.lastOrNull()
        if (last != null && last.role == role) last.parts.addAll(parts) else turns.add(GeminiTurn(role, parts.toMutableList()))
    }

    for (message in messages) {
        when (message) {
            is SystemMessage -> Unit // 已并入 systemInstruction
            is UserMessage -> {
                val parts = buildList {
                    for (block in message.content) {
                        when (block) {
                            is TextContent -> if (block.text.isNotEmpty()) add(geminiTextPart(block.text))
                            is ImageContent -> if (allowImages) add(geminiImagePart(block))
                            else -> Unit
                        }
                    }
                }
                addTurn("user", parts)
            }
            is AssistantMessage -> {
                val parts = buildList {
                    for (block in message.content) {
                        when (block) {
                            is TextContent -> {
                                if (block.text.isEmpty()) continue
                                add(
                                    buildJsonObject {
                                        put("text", block.text)
                                        block.textSignature?.takeIf { it.isNotEmpty() }?.let { put("thoughtSignature", it) }
                                    },
                                )
                            }
                            is ToolCallContent -> add(
                                buildJsonObject {
                                    put(
                                        "functionCall",
                                        buildJsonObject {
                                            put("name", block.name)
                                            put("args", block.arguments)
                                        },
                                    )
                                    block.thoughtSignature?.takeIf { it.isNotEmpty() }?.let { put("thoughtSignature", it) }
                                },
                            )
                            else -> Unit // 思考块不回放
                        }
                    }
                }
                addTurn("model", parts)
            }
            is ToolResultMessage -> {
                val images = message.content.filterIsInstance<ImageContent>()
                val raw = message.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
                val note = if (images.isNotEmpty() && !allowImages) nonVisionImageNote(message.toolName) else null
                val body = raw
                val text = when {
                    note.isNullOrBlank() || body.contains(note) -> body
                    body.isBlank() -> note
                    else -> body + "\n" + note
                }
                val parts = buildList {
                    add(
                        buildJsonObject {
                            put(
                                "functionResponse",
                                buildJsonObject {
                                    if (message.toolCallId.isNotBlank()) put("id", message.toolCallId)
                                    put("name", message.toolName)
                                    put(
                                        "response",
                                        buildJsonObject {
                                            if (message.isError) {
                                                put("error", text.ifEmpty { "Tool execution failed" })
                                            } else {
                                                put("output", text.ifEmpty { "(no tool output)" })
                                            }
                                        },
                                    )
                                },
                            )
                        },
                    )
                    if (allowImages && images.isNotEmpty()) {
                        for (image in images) add(geminiImagePart(image))
                    }
                }
                addTurn("user", parts)
            }
        }
    }
    return buildJsonArray {
        for (turn in turns) {
            add(
                buildJsonObject {
                    put("role", turn.role)
                    put("parts", JsonArray(turn.parts))
                },
            )
        }
    }
}

private fun geminiTextPart(text: String): JsonObject = buildJsonObject { put("text", text) }

private fun geminiImagePart(image: ImageContent): JsonObject {
    val data = image.data
    return buildJsonObject {
        put(
            "inlineData",
            buildJsonObject {
                put("mimeType", image.mimeType.ifBlank { "image/png" })
                put("data", data)
            },
        )
    }
}

/** Gemini Schema 允许的字段白名单；其余（additionalProperties / $schema / oneOf 等）会被 REST 接口 400 拒绝。 */
private val GEMINI_SCHEMA_KEYS = setOf(
    "type", "format", "title", "description", "nullable", "enum", "maxItems", "minItems",
    "properties", "required", "minProperties", "maxProperties", "minLength", "maxLength",
    "pattern", "example", "anyOf", "propertyOrdering", "default", "items", "minimum", "maximum",
)

/** 把标准 JSON Schema 清洗成 Gemini 接受的结构子集（递归处理 properties / items / anyOf）。 */
internal fun sanitizeGeminiSchema(element: JsonElement): JsonElement {
    val obj = element as? JsonObject ?: return element
    val result = LinkedHashMap<String, JsonElement>()
    var nullable = (obj["nullable"] as? JsonPrimitive)?.booleanOrNull == true
    for ((key, value) in obj) {
        when (key) {
            "type" -> {
                if (value is JsonArray) {
                    val types = value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    if (types.any { it.equals("null", ignoreCase = true) }) nullable = true
                    types.firstOrNull { !it.equals("null", ignoreCase = true) }?.let { result["type"] = JsonPrimitive(it) }
                } else {
                    result["type"] = value
                }
            }
            "properties" -> {
                val props = value as? JsonObject ?: continue
                result["properties"] = JsonObject(props.mapValues { (_, v) -> sanitizeGeminiSchema(v) })
            }
            "items" -> result["items"] = sanitizeGeminiSchema(value)
            "anyOf" -> {
                val branches = value as? JsonArray ?: continue
                result["anyOf"] = JsonArray(branches.map { sanitizeGeminiSchema(it) })
            }
            "oneOf" -> {
                // Gemini 只认 anyOf：语义上「多选一」与 anyOf 近似，转过去比丢弃更能保留参数形态。
                if ("anyOf" !in obj) {
                    val branches = value as? JsonArray ?: continue
                    result["anyOf"] = JsonArray(branches.map { sanitizeGeminiSchema(it) })
                }
            }
            "allOf" -> Unit // 不支持；约束信息由描述文本兜底
            "enum" -> {
                val values = value as? JsonArray ?: continue
                val kept = values.filterNot { it is JsonPrimitive && it.contentOrNull == null }
                if (kept.isNotEmpty()) result["enum"] = JsonArray(kept)
            }
            in GEMINI_SCHEMA_KEYS -> result[key] = value
            else -> Unit // additionalProperties / $schema / $defs / oneOf 外的扩展关键字
        }
    }
    if (nullable && "nullable" !in result) result["nullable"] = JsonPrimitive(true)
    return JsonObject(result)
}

/** Gemini SSE 流的状态机。 */
private class GeminiStreamState {
    private var generatedCallIds = 0
    private var sawToolCall = false

    suspend fun handle(
        chunk: JsonObject,
        accumulator: StreamAccumulator,
        emit: suspend (AssistantMessageEvent) -> Unit,
    ): Boolean {
        accumulator.setResponseInfo(chunk.str("responseId"), chunk.str("modelVersion"))
        (chunk["usageMetadata"] as? JsonObject)?.let { usage ->
            val prompt = usage.long("promptTokenCount") ?: 0
            val cached = usage.long("cachedContentTokenCount") ?: 0
            val candidates = usage.long("candidatesTokenCount") ?: 0
            val thoughts = usage.long("thoughtsTokenCount") ?: 0
            val total = usage.long("totalTokenCount") ?: (prompt + candidates + thoughts)
            accumulator.updateUsage(
                Usage(
                    input = prompt,
                    output = candidates + thoughts,
                    cacheRead = cached,
                    reasoning = thoughts.takeIf { it > 0 },
                    totalTokens = total,
                ),
            )
        }

        (chunk["promptFeedback"] as? JsonObject)?.str("blockReason")?.takeIf { it.isNotEmpty() }?.let { reason ->
            accumulator.markContentFiltered("Gemini 拦截了本次请求（blockReason: $reason）")
            accumulator.setTerminalStopReason(StopReason.ERROR, reason)
            accumulator.stopReadingNow()
            return true
        }

        val candidate = (chunk["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return false
        val parts = ((candidate["content"] as? JsonObject)?.get("parts") as? JsonArray).orEmpty()
        for (partElement in parts) {
            val part = partElement as? JsonObject ?: continue
            val signature = part.str("thoughtSignature")
            val text = part.str("text")
            if (text != null) {
                if ((part["thought"] as? JsonPrimitive)?.booleanOrNull == true) {
                    accumulator.appendThinkingDelta(text).forEach { emit(it) }
                } else if (text.isNotEmpty()) {
                    accumulator.appendTextDelta(text).forEach { emit(it) }
                }
                if (!signature.isNullOrEmpty()) accumulator.attachTextSignature(signature)
            }
            val functionCall = part["functionCall"] as? JsonObject
            if (functionCall != null) {
                sawToolCall = true
                val name = functionCall.str("name").orEmpty()
                val args = (functionCall["args"] as? JsonObject)?.toString() ?: "{}"
                val id = functionCall.str("id")?.takeIf { it.isNotBlank() } ?: "gemini_call_${generatedCallIds++}"
                val (index, startEvents) = accumulator.beginToolCall(id, name, signature)
                startEvents.forEach { emit(it) }
                accumulator.appendToolCallDelta(index, args).forEach { emit(it) }
                accumulator.finishToolCall(index).forEach { emit(it) }
            }
            val inlineData = part["inlineData"] as? JsonObject
            if (inlineData != null) {
                val data = inlineData.str("data")
                if (!data.isNullOrEmpty()) {
                    accumulator.appendImageBase64(data, inlineData.str("mimeType").orEmpty()).forEach { emit(it) }
                }
            }
        }

        candidate.str("finishReason")?.takeIf { it.isNotEmpty() }?.let { reason ->
            when (reason) {
                "STOP" -> accumulator.setTerminalStopReason(if (sawToolCall) StopReason.TOOL_USE else StopReason.STOP, reason)
                "MAX_TOKENS" -> accumulator.setTerminalStopReason(StopReason.LENGTH, reason)
                "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY" -> {
                    accumulator.markContentFiltered("Gemini 内容安全拦截（finishReason: $reason）")
                    accumulator.setTerminalStopReason(StopReason.ERROR, reason)
                }
                "MALFORMED_FUNCTION_CALL" -> {
                    accumulator.setTerminalError("Gemini 返回了无法解析的工具调用（finishReason: MALFORMED_FUNCTION_CALL）")
                    accumulator.setTerminalStopReason(StopReason.ERROR, reason)
                }
                else -> accumulator.setTerminalStopReason(StopReason.STOP, reason)
            }
        }
        return false
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull