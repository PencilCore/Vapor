// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.anthropic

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
import com.pencilcore.vapor.provider.openai.StreamErrorException
import com.pencilcore.vapor.provider.openai.defaultOkHttpClient
import com.pencilcore.vapor.provider.openai.nonVisionImageNote
import com.pencilcore.vapor.provider.providerEventStream
import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
 * Anthropic 原生 Messages API 流式服务商（`POST {baseUrl}/v1/messages`，SSE）。
 *
 * 请求侧：system 单独字段；历史里的 tool_use / tool_result 按 Anthropic content block 还原，
 * 同角色相邻消息合并为一轮（tool_result 属于 user 轮）；图片走 base64 source；工具声明用 `input_schema`。
 * 响应侧：message_start / content_block_* / message_delta / message_stop 事件映射到与 OpenAI 通道相同的
 * [AssistantMessageEvent] 与 [StreamAccumulator] 输出保护。
 */
class AnthropicProvider(
    private val client: OkHttpClient = defaultOkHttpClient(),
    private val outputGuardPolicy: OutputGuardPolicy = OutputGuardPolicy.DEFAULT,
) : StreamFn {

    override fun stream(model: Model, context: TranscriptContext, options: StreamOptions): AssistantMessageEventStream {
        val state = AnthropicStreamState()
        return providerEventStream(
            model = model,
            context = context,
            options = options,
            client = client,
            outputGuardPolicy = outputGuardPolicy,
            buildRequest = { buildAnthropicRequest(model, context, options) },
            handleData = { chunk, accumulator, emit -> state.handle(chunk, accumulator, emit) },
        )
    }

    private fun buildAnthropicRequest(
        model: Model,
        context: TranscriptContext,
        options: StreamOptions,
    ): Request {
        val body = buildAnthropicRequestBody(model, context, options)
        val url = ProviderEndpoints.anthropicMessagesUrl(model.baseUrl)
        // 对话内容与 API Key 不走公网明文 HTTP：本机/局域网自建服务放行，其余远程端点要求 HTTPS。
        if (!EndpointPolicy.isPlainHttpAllowed(url)) {
            throw IOException(EndpointPolicy.rejectionMessage(EndpointPolicy.hostOf(url) ?: "远程地址"))
        }
        val explicitHeaders = model.headers + options.headers
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
        if (explicitHeaders.keys.none { it.equals("anthropic-version", ignoreCase = true) }) {
            builder.header("anthropic-version", ProviderEndpoints.ANTHROPIC_VERSION)
        }
        options.apiKey?.takeIf { it.isNotBlank() }?.let { builder.header("x-api-key", it) }
        for ((name, value) in explicitHeaders) {
            builder.header(name, value)
        }
        return builder.post(body.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
    }
}

/** 组装 Anthropic Messages 请求体（独立出来便于单测直接断言请求结构）。 */
fun buildAnthropicRequestBody(
    model: Model,
    context: TranscriptContext,
    options: StreamOptions,
): JsonObject = buildJsonObject {
    val messages = context.messages
    put("model", model.id)
    put("stream", true)

    val systemPrompt = getCurrentSystemPrompt(messages)
    if (systemPrompt.isNotEmpty()) {
        put(
            "system",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("type", "text")
                        put("text", systemPrompt)
                    },
                )
            },
        )
    }

    put("messages", buildAnthropicMessages(messages, allowImages = model.input.contains("image")))

    val tools = getCurrentTools(messages)
    if (tools.isNotEmpty()) {
        put(
            "tools",
            buildJsonArray {
                for (tool in tools) {
                    add(
                        buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("input_schema", tool.parameters)
                        },
                    )
                }
            },
        )
    }

    val requestedMax = (options.maxTokens ?: model.maxTokens.takeIf { it > 0 } ?: DEFAULT_ANTHROPIC_MAX_TOKENS)
        .coerceAtLeast(1L)
    var maxTokens = requestedMax
    var thinkingActive = false
    if (model.reasoning && options.reasoning != null && options.reasoning != ThinkingLevel.OFF) {
        val desiredBudget = when (options.reasoning) {
            ThinkingLevel.MINIMAL -> 1024L
            ThinkingLevel.LOW -> 2048L
            ThinkingLevel.MEDIUM -> 4096L
            ThinkingLevel.HIGH -> 8192L
            ThinkingLevel.XHIGH -> 16384L
            ThinkingLevel.MAX -> 24576L
            else -> 8192L // DEFAULT：开思考但不指定档位
        }
        // Anthropic 要求 budget_tokens < max_tokens 且 >= 1024；窗口放不下就宁可不带 thinking 字段。
        val budget = desiredBudget.coerceAtMost(maxTokens - MIN_ANTHROPIC_THINKING_BUDGET)
        if (budget >= MIN_ANTHROPIC_THINKING_BUDGET) {
            maxTokens = maxTokens.coerceAtLeast(budget + MIN_ANTHROPIC_THINKING_BUDGET)
            thinkingActive = true
            put(
                "thinking",
                buildJsonObject {
                    put("type", "enabled")
                    put("budget_tokens", budget)
                },
            )
        }
    }
    put("max_tokens", maxTokens)
    // 开启 extended thinking 时 Anthropic 只接受 temperature = 1（不传即默认 1），此时忽略用户的采样温度。
    if (!thinkingActive) options.temperature?.let { put("temperature", it) }
}

private const val DEFAULT_ANTHROPIC_MAX_TOKENS = 8192L
private const val MIN_ANTHROPIC_THINKING_BUDGET = 1024L

private class AnthropicTurn(val role: String, val blocks: MutableList<JsonObject>)

private fun buildAnthropicMessages(messages: List<LlmMessage>, allowImages: Boolean): JsonArray {
    val turns = mutableListOf<AnthropicTurn>()
    fun addTurn(role: String, blocks: List<JsonObject>) {
        if (blocks.isEmpty()) return
        val last = turns.lastOrNull()
        if (last != null && last.role == role) last.blocks.addAll(blocks) else turns.add(AnthropicTurn(role, blocks.toMutableList()))
    }

    for (message in messages) {
        when (message) {
            is SystemMessage -> Unit // 已并入顶部 system 字段
            is UserMessage -> {
                val blocks = buildList {
                    for (block in message.content) {
                        when (block) {
                            is TextContent -> if (block.text.isNotEmpty()) add(anthropicTextBlock(block.text))
                            is ImageContent -> if (allowImages) add(anthropicImageBlock(block))
                            else -> Unit
                        }
                    }
                }
                addTurn("user", blocks)
            }
            is AssistantMessage -> {
                val blocks = buildList {
                    val text = message.textContent
                    if (text.isNotEmpty()) add(anthropicTextBlock(text))
                    for (call in message.toolCalls) {
                        add(
                            buildJsonObject {
                                put("type", "tool_use")
                                put("id", call.id)
                                put("name", call.name)
                                put("input", call.arguments)
                            },
                        )
                    }
                }
                addTurn("assistant", blocks)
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
                val content: JsonElement = if (images.isEmpty() || !allowImages) {
                    JsonPrimitive(text.ifEmpty { "(no tool output)" })
                } else {
                    buildJsonArray {
                        if (text.isNotEmpty()) add(anthropicTextBlock(text))
                        for (image in images) add(anthropicImageBlock(image))
                    }
                }
                addTurn(
                    "user",
                    listOf(
                        buildJsonObject {
                            put("type", "tool_result")
                            put("tool_use_id", message.toolCallId)
                            put("content", content)
                            if (message.isError) put("is_error", true)
                        },
                    ),
                )
            }
        }
    }
    // Anthropic 要求第一条消息必须是 user；历史以 assistant 开头时补一条极简 user 消息占位。
    if (turns.firstOrNull()?.role == "assistant") {
        turns.add(0, AnthropicTurn("user", mutableListOf(anthropicTextBlock("Continue."))))
    }
    return buildJsonArray {
        for (turn in turns) {
            add(
                buildJsonObject {
                    put("role", turn.role)
                    put("content", JsonArray(turn.blocks))
                },
            )
        }
    }
}

private fun anthropicTextBlock(text: String): JsonObject = buildJsonObject {
    put("type", "text")
    put("text", text)
}

private fun anthropicImageBlock(image: ImageContent): JsonObject {
    val data = image.data
    return buildJsonObject {
        put("type", "image")
        put(
            "source",
            buildJsonObject {
                put("type", "base64")
                put("media_type", image.mimeType.ifBlank { "image/png" })
                put("data", data)
            },
        )
    }
}

/** Anthropic SSE 事件流的状态机。 */
private class AnthropicStreamState {
    private class BlockRef(val kind: String, var accIndex: Int = -1)

    private val blocks = HashMap<Int, BlockRef>()
    private var inputTokens = 0L
    private var outputTokens = 0L
    private var cacheRead = 0L
    private var cacheWrite = 0L
    private var usageDirty = false

    suspend fun handle(
        chunk: JsonObject,
        accumulator: StreamAccumulator,
        emit: suspend (AssistantMessageEvent) -> Unit,
    ): Boolean {
        when (chunk.str("type")) {
            "message_start" -> {
                val message = chunk["message"] as? JsonObject ?: JsonObject(emptyMap())
                accumulator.setResponseInfo(message.str("id"), message.str("model"))
                applyUsage(message["usage"] as? JsonObject)
                flushUsage(accumulator)
            }
            "content_block_start" -> {
                val index = chunk.int("index") ?: return false
                val block = chunk["content_block"] as? JsonObject ?: return false
                when (block.str("type")) {
                    "text" -> {
                        blocks[index] = BlockRef("text")
                        block.str("text")?.takeIf { it.isNotEmpty() }?.let { text ->
                            accumulator.appendTextDelta(text).forEach { emit(it) }
                        }
                    }
                    "thinking" -> {
                        blocks[index] = BlockRef("thinking")
                        block.str("thinking")?.takeIf { it.isNotEmpty() }?.let { thinking ->
                            accumulator.appendThinkingDelta(thinking).forEach { emit(it) }
                        }
                    }
                    "redacted_thinking" -> blocks[index] = BlockRef("ignored")
                    "tool_use" -> {
                        val (accIndex, events) = accumulator.beginToolCall(
                            id = block.str("id").orEmpty(),
                            name = block.str("name").orEmpty(),
                        )
                        blocks[index] = BlockRef("tool_use", accIndex)
                        events.forEach { emit(it) }
                        val input = block["input"] as? JsonObject
                        if (input != null && input.isNotEmpty()) {
                            accumulator.appendToolCallDelta(accIndex, input.toString()).forEach { emit(it) }
                        }
                    }
                    else -> blocks[index] = BlockRef("ignored")
                }
            }
            "content_block_delta" -> {
                val index = chunk.int("index") ?: return false
                val delta = chunk["delta"] as? JsonObject ?: return false
                when (delta.str("type")) {
                    "text_delta" -> delta.str("text")?.takeIf { it.isNotEmpty() }?.let { text ->
                        accumulator.appendTextDelta(text).forEach { emit(it) }
                    }
                    "thinking_delta" -> delta.str("thinking")?.takeIf { it.isNotEmpty() }?.let { thinking ->
                        accumulator.appendThinkingDelta(thinking).forEach { emit(it) }
                    }
                    "signature_delta" -> Unit // 仅用于回传 thinking 块，Vapor 历史不回放思考块
                    "input_json_delta" -> {
                        val ref = blocks[index]
                        val partial = delta.str("partial_json")
                        if (ref?.kind == "tool_use" && !partial.isNullOrEmpty()) {
                            accumulator.appendToolCallDelta(ref.accIndex, partial).forEach { emit(it) }
                        }
                    }
                }
            }
            "content_block_stop" -> {
                val index = chunk.int("index") ?: return false
                val ref = blocks[index]
                if (ref?.kind == "tool_use" && ref.accIndex >= 0) {
                    accumulator.finishToolCall(ref.accIndex).forEach { emit(it) }
                }
            }
            "message_delta" -> {
                val delta = chunk["delta"] as? JsonObject
                val stopReason = delta?.str("stop_reason")?.takeIf { it.isNotEmpty() }
                if (stopReason != null) {
                    when (stopReason) {
                        "end_turn", "stop_sequence", "pause_turn" ->
                            accumulator.setTerminalStopReason(StopReason.STOP, stopReason)
                        "max_tokens", "model_context_window_exceeded" ->
                            accumulator.setTerminalStopReason(StopReason.LENGTH, stopReason)
                        "tool_use" -> accumulator.setTerminalStopReason(StopReason.TOOL_USE, stopReason)
                        "refusal" -> {
                            accumulator.markContentFiltered("模型拒绝回答（stop_reason: refusal）")
                            accumulator.setTerminalStopReason(StopReason.ERROR, stopReason)
                        }
                        else -> accumulator.setTerminalStopReason(StopReason.STOP, stopReason)
                    }
                }
                applyUsage(chunk["usage"] as? JsonObject)
                flushUsage(accumulator)
            }
            "message_stop" -> return true
            "error" -> {
                val error = chunk["error"] as? JsonObject
                val message = error?.str("message") ?: error?.toString() ?: "Anthropic stream error"
                throw StreamErrorException(message)
            }
            else -> Unit // ping 等无关事件
        }
        return false
    }

    private fun applyUsage(usage: JsonObject?) {
        if (usage == null) return
        usage.long("input_tokens")?.let { inputTokens = it }
        usage.long("output_tokens")?.let { outputTokens = it }
        usage.long("cache_read_input_tokens")?.let { cacheRead = it }
        usage.long("cache_creation_input_tokens")?.let { cacheWrite = it }
        usageDirty = true
    }

    private fun flushUsage(accumulator: StreamAccumulator) {
        if (!usageDirty) return
        // Anthropic 语义：input_tokens 不含缓存部分；Vapor 统一约定 Usage.input = 含缓存的全部输入。
        val totalInput = inputTokens + cacheRead + cacheWrite
        accumulator.updateUsage(
            Usage(
                input = totalInput,
                output = outputTokens,
                cacheRead = cacheRead,
                cacheWrite = cacheWrite,
                totalTokens = totalInput + outputTokens,
            ),
        )
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull