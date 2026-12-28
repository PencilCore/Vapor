// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.openai

import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.AgentAbortException
import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.AssistantMessageEventStream
import com.pencilcore.vapor.core.ContentBlock
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.LlmMessage
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.OutputAnomaly
import com.pencilcore.vapor.core.OutputAnomalyKind
import com.pencilcore.vapor.core.OutputGuardPolicy
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.StreamRepeatDetector
import com.pencilcore.vapor.core.ThinkingLoopDetector
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ThinkingContent
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.Tool
import com.pencilcore.vapor.core.ToolArgumentValidator
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.Usage
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.core.getCurrentSystemPrompt
import com.pencilcore.vapor.core.getCurrentTools
import com.pencilcore.vapor.core.privacy.EndpointPolicy
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * OpenAI-compatible Chat Completions streaming provider (SSE).
 *
 * Port of the request/response conversion logic in `pi-ai/src/providers/openai-completions.ts`
 * without the provider registry: pass a [Model] with `baseUrl` and an API key via [StreamOptions].
 */
class OpenAiCompatibleProvider(
    private val client: OkHttpClient = defaultOkHttpClient(),
    private val includeUsage: Boolean = true,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
    private val outputGuardPolicy: OutputGuardPolicy = OutputGuardPolicy.DEFAULT,
) : StreamFn {
    /** 真正发给模型的最近工具截图张数（默认 2；加速模式可由上层调到 4，用更多 token 换少截几次图）。 */
    var maxToolResultImages: Int = MAX_TOOL_RESULT_IMAGES

    override fun stream(model: Model, context: TranscriptContext, options: StreamOptions): AssistantMessageEventStream = flow {
        val startedAt = System.currentTimeMillis()
        val signal = options.signal

        if (signal?.isAborted == true) {
            emit(
                AssistantMessageEvent.Error(
                    StopReason.ABORTED,
                    buildErrorMessage(model, "Request was aborted", StopReason.ABORTED, startedAt),
                ),
            )
            return@flow
        }

        var currentCall: Call? = null
        val abortListener: () -> Unit = { runCatching { currentCall?.cancel() } }
        signal?.onAbort(abortListener)
        val accumulator = StreamAccumulator(
            model,
            startedAt,
            getCurrentTools(context.messages).map { it.name }.toSet(),
            outputGuardPolicy,
            options.maxTokens ?: model.maxTokens.takeIf { it > 0 },
        )

        var response: Response? = null
        try {
            // 历史里带工具调用时，网关 / 上游可能因为「回放的历史不合口味」回 HTTP 400 Invalid request
            // （实测：一次工具参数校验失败之后，后续每一轮都 400，重试也一样，整个会话直接卡死）。
            // 这时换更保守的请求体重发：先只把历史里参数不合 schema 的 tool_call 规范成 {}，再不行关掉
            // reasoning_content 回放。每次重试都是一次新请求，最多两次，只对 400 Invalid request 生效。
            val hasToolHistory = context.messages.any { it is AssistantMessage && it.toolCalls.isNotEmpty() }
            var replayReasoning = shouldReplayReasoningContent(model)
            var repairToolCalls = false
            var attempts = 0
            while (true) {
                val request = try {
                    buildRequest(model, context, options, replayReasoning, repairToolCalls)
                } catch (error: Throwable) {
                    emit(
                        AssistantMessageEvent.Error(
                            StopReason.ERROR,
                            buildErrorMessage(model, error.message ?: error.toString(), StopReason.ERROR, startedAt),
                        ),
                    )
                    return@flow
                }
                val call = client.newCall(request)
                currentCall = call
                val activeResponse = runCatching { call.execute() }.getOrElse { error ->
                    if (signal?.isAborted == true || error is AgentAbortException) {
                        throw AgentAbortException("Request was aborted")
                    }
                    throw error
                }
                if (activeResponse.isSuccessful) {
                    response = activeResponse
                    break
                }
                val errorBody = runCatching { activeResponse.body.string() }.getOrNull().orEmpty()
                val detail = extractErrorMessage(errorBody) ?: errorBody.take(500)
                val code = activeResponse.code
                activeResponse.close()
                if (hasToolHistory && attempts < 2 && shouldSelfHealInvalidRequest(code, detail)) {
                    attempts++
                    if (attempts == 1) repairToolCalls = true else replayReasoning = false
                    continue
                }
                val message = "HTTP $code: $detail"
                emit(AssistantMessageEvent.Error(StopReason.ERROR, buildErrorMessage(model, message, StopReason.ERROR, startedAt)))
                return@flow
            }
            val activeResponse = response ?: return@flow

            emit(AssistantMessageEvent.Start(accumulator.snapshot()))

            val source = activeResponse.body.source()
            val dataBuffer = StringBuilder()
            var done = false

            while (!done) {
                signal?.throwIfAborted()
                val rawLine = source.readUtf8Line() ?: break
                val line = rawLine.trimEnd('\r')
                when {
                    line.isEmpty() -> {
                        if (dataBuffer.isNotEmpty()) {
                            done = handleSseData(dataBuffer.toString(), accumulator) { emit(it) }
                            dataBuffer.clear()
                            if (accumulator.shouldStopReading()) {
                                done = true
                                break
                            }
                        }
                    }
                    line.startsWith(":") -> Unit // SSE comment / keep-alive
                    line.startsWith("data:") -> {
                        val value = line.removePrefix("data:").removePrefix(" ")
                        if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                        dataBuffer.append(value)
                    }
                    else -> Unit // event:, id:, retry: are not needed
                }
            }
            if (!done && !accumulator.shouldStopReading() && dataBuffer.isNotEmpty()) {
                handleSseData(dataBuffer.toString(), accumulator) { emit(it) }
            }
            if (accumulator.shouldStopReading()) done = true
            activeResponse.close()

            for (event in accumulator.finalizeOpenBlocks()) {
                emit(event)
            }
            // 既没收到 finish_reason 也没收到 [DONE] 连接就结束了：多半是网络 / 代理把流掐断。
            // 继续按正常结束处理会让半截回答看起来"写完了"，界面既不提示也不给「继续」，所以按流中断上报并保留已输出内容。
            if (!done && !accumulator.hasCompletionSignal()) {
                val reason = "响应流在完成前中断（未收到结束标记）"
                val partial = accumulator.errorSnapshot()
                val failure = if (partial.content.isEmpty()) {
                    buildErrorMessage(model, reason, StopReason.ERROR, startedAt)
                } else {
                    partial.copy(errorMessage = reason)
                }
                emit(AssistantMessageEvent.Error(StopReason.ERROR, failure))
                return@flow
            }
            val finalMessage = accumulator.finalMessage()
            emit(AssistantMessageEvent.Done(finalMessage.stopReason, finalMessage))
        } catch (error: AgentAbortException) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (signal?.isAborted == true) {
                throw AgentAbortException("Request was aborted")
            }
            val message = error.message ?: error.toString()
            // 流中途断开时保留已经累计的思考 / 正文，丢弃未完成的工具调用（避免留下悬空 tool_calls）。
            val partial = accumulator.errorSnapshot()
            val failure = if (partial.content.isEmpty()) {
                buildErrorMessage(model, message, StopReason.ERROR, startedAt)
            } else {
                partial.copy(errorMessage = message)
            }
            emit(AssistantMessageEvent.Error(StopReason.ERROR, failure))
        } finally {
            runCatching { response?.close() }
            signal?.removeListener(abortListener)
        }
    }.flowOn(Dispatchers.IO)

    private fun buildRequest(
        model: Model,
        context: TranscriptContext,
        options: StreamOptions,
        replayReasoningContent: Boolean = shouldReplayReasoningContent(model),
        repairHistoricalToolCalls: Boolean = false,
    ): Request {
        val body = buildRequestBody(
            model,
            context,
            options,
            includeUsage,
            maxToolImages = maxToolResultImages,
            replayReasoningContent = replayReasoningContent,
            repairHistoricalToolCalls = repairHistoricalToolCalls,
        )
        val url = resolveChatCompletionsUrl(model.baseUrl)
        // 对话内容与 API Key 不走公网明文 HTTP：本机/局域网自建服务放行，其余远程端点要求 HTTPS（可在隐私设置里显式放开）。
        if (!EndpointPolicy.isPlainHttpAllowed(url)) {
            throw IOException(EndpointPolicy.rejectionMessage(EndpointPolicy.hostOf(url) ?: "远程地址"))
        }
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
        options.apiKey?.takeIf { it.isNotBlank() }?.let { builder.header("Authorization", "Bearer $it") }
        val explicitHeaders = model.headers + options.headers
        for ((name, value) in explicitHeaders) {
            builder.header(name, value)
        }
        // OpenCode Go 网关额外要求客户端标识与会话 ID（否则 400 MissingSessionID）；未手动配置时自动补上。
        for ((name, value) in openCodeGatewayHeaders(url, explicitHeaders, options.sessionId)) {
            builder.header(name, value)
        }
        return builder.build()
    }
}

/**
 * OpenCode Go 网关（opencode.ai）的默认请求头：
 * - `x-opencode-session`：稳定的会话 ID（用于路由与提示缓存），未显式配置时用 [sessionId]，再退回固定值；
 * - `User-Agent`：网关要求客户端自报家门，拒绝通用的 HTTP 库 UA。
 * 非 opencode.ai 域名或调用方已显式配置同名头时返回空 / 只补缺的那一个。
 */
internal fun openCodeGatewayHeaders(
    url: String,
    explicitHeaders: Map<String, String>,
    sessionId: String?,
): Map<String, String> {
    val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty().lowercase()
    if (host != "opencode.ai" && !host.endsWith(".opencode.ai")) return emptyMap()
    val result = LinkedHashMap<String, String>()
    if (explicitHeaders.keys.none { it.equals("x-opencode-session", ignoreCase = true) }) {
        result["x-opencode-session"] = sessionId?.takeIf { it.isNotBlank() } ?: "vapor-agent"
    }
    if (explicitHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
        result["User-Agent"] = "vapor-agent/1.0"
    }
    return result
}

/** 出站图片的 data URL：原图直接拼成 base64（不再做本地 OCR 涂黑，避免干扰视觉模型）。 */
internal fun imageDataUrl(image: ImageContent): String {
    return "data:${image.mimeType};base64,${image.data}"
}

internal val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

/**
 * 流式响应两次收到数据之间的最长等待（秒）。以前是 0（永不超时）：连接被代理 / 网关“接住但不再吐字”时，
 * readUtf8Line 会永远阻塞，界面一直卡在运行中，点「继续」也一样。给一个足够宽松的空闲上限，
 * 超时后按普通网络错误收尾，让重试 / 继续按钮重新可用。
 */
internal const val STREAM_READ_TIMEOUT_SECONDS = 90L

internal fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
    // 参考 DeskDive 的 race_addresses：DNS 同时返回 IPv6/IPv4 时并发建连，谁先通走谁（Happy Eyeballs），
    // 避免 IPv6 不通时每次请求都先干等一轮连接超时。
    .fastFallback(true)
    .connectTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .readTimeout(STREAM_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    .build()

internal fun resolveChatCompletionsUrl(baseUrl: String): String {
    val trimmed = baseUrl.trim().trimEnd('/')
    require(trimmed.isNotEmpty()) { "Model baseUrl must not be empty" }
    return if (trimmed.endsWith("/chat/completions")) trimmed else "$trimmed/chat/completions"
}

/** Build the OpenAI Chat Completions request body from a transcript context. */
fun buildRequestBody(
    model: Model,
    context: TranscriptContext,
    options: StreamOptions,
    includeUsage: Boolean = true,
    maxToolImages: Int = MAX_TOOL_RESULT_IMAGES,
    replayReasoningContent: Boolean = shouldReplayReasoningContent(model),
    repairHistoricalToolCalls: Boolean = false,
): JsonObject = buildJsonObject {
    put("model", model.id)
    put("stream", true)
    if (includeUsage) {
        put("stream_options", buildJsonObject { put("include_usage", true) })
    }
    put(
        "messages",
        buildMessagesArray(
            context.messages,
            allowImages = model.input.contains("image"),
            maxToolImages = maxToolImages,
            replayReasoningContent = replayReasoningContent,
            repairHistoricalToolCalls = repairHistoricalToolCalls,
        ),
    )

    val tools = getCurrentTools(context.messages)
    if (tools.isNotEmpty()) {
        put(
            "tools",
            buildJsonArray {
                for (tool in tools) {
                    add(
                        buildJsonObject {
                            put("type", "function")
                            put(
                                "function",
                                buildJsonObject {
                                    put("name", tool.name)
                                    put("description", tool.description)
                                    put("parameters", tool.parameters)
                                },
                            )
                        },
                    )
                }
            },
        )
    }

    val maxTokens = options.maxTokens ?: model.maxTokens.takeIf { it > 0 }
    if (maxTokens != null) put("max_tokens", maxTokens)
    options.temperature?.let { put("temperature", it) }

    if (model.reasoning) {
        options.reasoning?.let { level -> applyReasoningFields(model, level, maxTokens) }
    }
}

private fun buildMessagesArray(
    messages: List<LlmMessage>,
    allowImages: Boolean = true,
    maxToolImages: Int = MAX_TOOL_RESULT_IMAGES,
    replayReasoningContent: Boolean = false,
    repairHistoricalToolCalls: Boolean = false,
): JsonArray {
    val toolDefinitions = if (repairHistoricalToolCalls) {
        getCurrentTools(messages).associateBy { it.name }
    } else {
        emptyMap()
    }
    val built = buildJsonArray {
    val systemPrompt = getCurrentSystemPrompt(messages)
    if (systemPrompt.isNotEmpty()) {
        add(
            buildJsonObject {
                put("role", "system")
                put("content", systemPrompt)
            },
        )
    }

    // 只有最近几张工具截图会真正发给模型：更早的截图换成文字占位，避免上下文被 base64 图片撑爆。
    // maxToolImages <= 0 表示不做滑动截断：旧截图统一交给 ContextCompactor 批量裁剪，
    // 否则每来一张新截图都会把上一张从图片改成文字，历史前缀被改写、整段提示缓存失效。
    val imageToolIndices = if (allowImages && maxToolImages > 0) {
        messages.mapIndexedNotNull { index, message ->
            if (message is ToolResultMessage && message.content.any { it is ImageContent }) index else null
        }.takeLast(maxToolImages.coerceAtMost(8)).toSet()
    } else {
        null
    }

    // 同一轮可能并行调多个工具（如 screenshot + web_search），assistant 的 tool_calls 后面必须紧跟这一批
    // 全部 tool 消息。图片只能改写成 user 消息（OpenAI 的 tool 消息只能放文本），绝不能插在两条 tool 之间，
    // 否则网关会报 HTTP 400: Invalid request。所以先把这一批工具结果里的图片攒起来，等这批 tool 消息都
    // 输出完再补一条带图的 user 消息。
    val pendingToolImages = mutableListOf<Pair<String, List<ImageContent>>>()
    fun flushToolImages() {
        if (pendingToolImages.isEmpty()) return
        add(convertToolImagesMessage(pendingToolImages))
        pendingToolImages.clear()
    }

    for ((index, message) in messages.withIndex()) {
        if (message !is ToolResultMessage) flushToolImages()
        when (message) {
            is SystemMessage -> Unit // merged into the leading system message
            is UserMessage -> add(convertUserMessage(message))
            is AssistantMessage -> convertAssistantMessage(message, replayReasoningContent, toolDefinitions)?.let { add(it) }
            is ToolResultMessage -> {
                val images = message.content.filterIsInstance<ImageContent>()
                when {
                    images.isEmpty() -> add(convertToolResultMessage(message))
                    !allowImages -> add(
                        convertToolResultMessage(message, imageNote = nonVisionImageNote(message.toolName)),
                    )
                    imageToolIndices != null && index !in imageToolIndices -> add(
                        convertToolResultMessage(
                            message,
                            imageNote = "(Earlier screen screenshot omitted to save context; call the screenshot tool again if you need it.)",
                        ),
                    )
                    else -> {
                        add(convertToolResultMessage(message))
                        pendingToolImages += message.toolName to images
                    }
                }
            }
        }
    }
    flushToolImages()
    }
    // 兜底协议合法性：assistant.tool_calls 与 role=tool 必须成对且相邻，缺的补占位结果、孤儿的 tool 消息丢弃。
    // 网关 / 上游对不合规的工具调用序列一律回 HTTP 400 Invalid request，一旦混进历史整段会话就再也发不出去。
    return JsonArray(sanitizeToolCallPairing(built.map { it as JsonObject }))
}

/** 历史 assistant.tool_calls 缺失对应结果时补的占位工具结果。 */
internal const val MISSING_TOOL_RESULT_TEXT =
    "(no tool result was recorded for this call — it was interrupted before returning; re-check the state before relying on it)"

/**
 * 让 messages 数组符合 OpenAI / DeepSeek 的工具调用协议：
 * - 每条带 `tool_calls` 的 assistant 后面必须紧跟这批 id 对应的 `role=tool` 结果；缺的补一条占位结果；
 * - 找不到对应 `tool_call` 的 `role=tool`（孤儿结果：历史被裁剪 / 回退 / 截断时可能留下）直接丢弃。
 */
internal fun sanitizeToolCallPairing(messages: List<JsonObject>): List<JsonObject> {
    val out = ArrayList<JsonObject>(messages.size)
    val pending = ArrayDeque<String>()
    fun flushPending() {
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            out.add(
                buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", id)
                    put("content", MISSING_TOOL_RESULT_TEXT)
                },
            )
        }
    }
    for (message in messages) {
        val role = (message["role"] as? JsonPrimitive)?.contentOrNull
        when (role) {
            "assistant" -> {
                flushPending()
                out.add(message)
                (message["tool_calls"] as? JsonArray)?.forEach { call ->
                    val id = ((call as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull
                    if (!id.isNullOrEmpty() && id !in pending) pending.addLast(id)
                }
            }
            "tool" -> {
                val id = (message["tool_call_id"] as? JsonPrimitive)?.contentOrNull
                // 只有（最近一条 assistant 声明过且）尚未应答的 id 才保留；重复的、孤儿的 tool 结果一律丢弃。
                if (id != null && pending.remove(id)) out.add(message)
            }
            else -> {
                flushPending()
                out.add(message)
            }
        }
    }
    flushPending()
    return out
}

/** 只有 400 且是笼统的 Invalid request（历史格式被拒）才值得换保守请求体自愈重试；max_tokens 超限之类不在此列。 */
internal fun shouldSelfHealInvalidRequest(code: Int, detail: String): Boolean =
    code == 400 && detail.contains("invalid request", ignoreCase = true)

/**
 * 400 自愈第一步：历史里 arguments 不合工具 schema 的 tool_call（当初被本地校验拦下、从未真正执行）
 * 把 arguments 规范成 `{}`，避免上游 / 网关回放这段历史时直接拒掉整个请求。
 */
private fun repairedToolCallArguments(call: ToolCallContent, tools: Map<String, Tool>): JsonElement {
    val tool = tools[call.name] ?: return call.arguments
    if (call.argumentsError != null) return JsonObject(emptyMap())
    val valid = runCatching {
        ToolArgumentValidator.validateToolArguments(tool, call)
    }.isSuccess
    return if (valid) call.arguments else JsonObject(emptyMap())
}

/** 非视觉模型下图片被丢弃时给模型的提示：按截图工具名给对应的纯文本替代路径（display 不再误指 browser）。 */
internal fun nonVisionImageNote(toolName: String): String = when (toolName) {
    "display" ->
        "(Screenshot was captured but not sent: the current model does not accept image input, so you cannot see it. " +
            "To view the virtual display, use display(action=\"ui\") to read the UI tree and node coordinates, then tap / swipe by coordinate; do not tap blindly from screenshots.)"
    "foreground" ->
        "(Screenshot was captured but not sent: the current model does not accept image input, so you cannot see it; use foreground(action=\"ui\") to read the UI tree and node coordinates.)"
    "browser" ->
        "(Screenshot was captured but not sent: the current model does not accept image input, so you cannot see it; do not tap blindly — " +
            "use browser(action=\"read\") / browser(action=\"snapshot\") to read text and element coordinates.)"
    else ->
        "(Screenshot was captured but not sent: the current model does not accept image input, so you cannot see it; use text-based tools to read the content.)"
}

/** 工具结果里的图片统一改写成位于整批 tool 消息之后的一条 user 消息（OpenAI tool 消息只能放文本，视觉输入走 user 消息）。 */
private fun convertToolImagesMessage(entries: List<Pair<String, List<ImageContent>>>): JsonObject = buildJsonObject {
    put("role", "user")
    put(
        "content",
        buildJsonArray {
            val names = entries.map { it.first.ifBlank { "tool" } }.distinct()
            val text = if (names.size == 1) {
                "Attached image(s) returned by the `${names.first()}` tool result above."
            } else {
                "Attached image(s) returned by the ${names.joinToString(", ") { "`$it`" }} tool results above."
            }
            add(
                buildJsonObject {
                    put("type", "text")
                    put("text", text)
                },
            )
            for ((_, images) in entries) {
                for (image in images) {
                    add(
                        buildJsonObject {
                            put("type", "image_url")
                            put(
                                "image_url",
                                buildJsonObject { put("url", imageDataUrl(image)) },
                            )
                        },
                    )
                }
            }
        },
    )
}

private fun convertUserMessage(message: UserMessage): JsonObject {
    val images = message.content.filterIsInstance<ImageContent>()
    if (images.isEmpty()) {
        return buildJsonObject {
            put("role", "user")
            put("content", message.content.filterIsInstance<TextContent>().joinToString("") { it.text })
        }
    }
    return buildJsonObject {
        put("role", "user")
        put(
            "content",
            buildJsonArray {
                for (block in message.content) {
                    when (block) {
                        // 只发图片 / 附件、没写文字时跳过空的 text 段，部分网关不接受空 text 内容块。
                        is TextContent -> if (block.text.isNotEmpty()) add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", block.text)
                            },
                        )
                        is ImageContent -> add(
                            buildJsonObject {
                                put("type", "image_url")
                                put(
                                    "image_url",
                                    buildJsonObject { put("url", imageDataUrl(block)) },
                                )
                            },
                        )
                        else -> Unit
                    }
                }
            },
        )
    }
}

/**
 * 是否需要把历史 assistant 的思考内容以 `reasoning_content` 回传。
 *
 * DeepSeek 思考模式下请求一旦携带 tools，服务端要求后续所有请求完整回传历史 assistant 的
 * `reasoning_content`，少一个字段就会返回 HTTP 400 Invalid request。官方域名按品牌/URL 识别；
 * 其它聚合网关（OpenCode Go、百炼等）上转发的 DeepSeek 模型同样按模型 id 识别。
 * 其他服务商的 OpenAI 兼容接口不认这个字段，不能发给它们。
 */
internal fun shouldReplayReasoningContent(model: Model): Boolean {
    if (!model.reasoning) return false
    if (resolveReasoningSource(model.brand, model.baseUrl) == ReasoningSource.DEEPSEEK) return true
    return model.id.trim().lowercase().startsWith("deepseek")
}

private fun convertAssistantMessage(
    message: AssistantMessage,
    replayReasoningContent: Boolean = false,
    toolDefinitions: Map<String, Tool> = emptyMap(),
): JsonObject? {
    val text = message.textContent
    val toolCalls = message.toolCalls
    if (text.isEmpty() && toolCalls.isEmpty()) return null
    return buildJsonObject {
        put("role", "assistant")
        if (text.isNotEmpty()) put("content", text) else put("content", JsonNull)
        if (replayReasoningContent) {
            // DeepSeek 思考模式携带 tools 时，历史 assistant 必须原样回传 reasoning_content，
            // 缺失（尤其是切到 deepseek-flash 后发送旧对话）会直接 400 Invalid request。
            put("reasoning_content", message.reasoningContent)
        }
        if (toolCalls.isNotEmpty()) {
            put(
                "tool_calls",
                buildJsonArray {
                    for (call in toolCalls) {
                        val arguments = if (toolDefinitions.isEmpty()) {
                            call.arguments
                        } else {
                            repairedToolCallArguments(call, toolDefinitions)
                        }
                        add(
                            buildJsonObject {
                                put("id", call.id)
                                put("type", "function")
                                put(
                                    "function",
                                    buildJsonObject {
                                        put("name", call.name)
                                        put("arguments", arguments.toString())
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }
    }
}

private fun convertToolResultMessage(message: ToolResultMessage, imageNote: String? = null): JsonObject {
    val raw = message.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
    val body = raw
    val text = if (imageNote.isNullOrBlank() || body.contains(imageNote)) body else {
        if (body.isBlank()) imageNote else body + "\n" + imageNote
    }
    return buildJsonObject {
        put("role", "tool")
        put("tool_call_id", message.toolCallId)
        put("content", text.ifEmpty { "(no tool output)" })
    }
}

// 0 = 不按“最近几张”滑动截断；旧截图由 ContextCompactor 批量裁剪，避免每步改写历史前缀。
private const val MAX_TOOL_RESULT_IMAGES = 0

internal fun extractErrorMessage(body: String): String? {
    if (body.isBlank()) return null
    val parsed = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
    val error = parsed["error"]
    val message = when (error) {
        is JsonObject -> (error["message"] as? JsonPrimitive)?.contentOrNull
        is JsonPrimitive -> error.contentOrNull
        else -> null
    }
    return message ?: (parsed["message"] as? JsonPrimitive)?.contentOrNull
}

internal fun buildErrorMessage(
    model: Model,
    message: String,
    stopReason: StopReason,
    startedAt: Long,
): AssistantMessage = AssistantMessage(
    content = emptyList(),
    api = model.api,
    provider = model.provider,
    model = model.id,
    usage = Usage.EMPTY,
    stopReason = stopReason,
    errorMessage = message,
    timestamp = startedAt,
    durationMs = System.currentTimeMillis() - startedAt,
)

private suspend fun handleSseData(
    data: String,
    accumulator: StreamAccumulator,
    emit: suspend (AssistantMessageEvent) -> Unit,
): Boolean {
    val trimmed = data.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed == "[DONE]") return true
    val chunk = try {
        Json.parseToJsonElement(trimmed) as? JsonObject
    } catch (error: Throwable) {
        throw StreamErrorException("Invalid JSON in stream: ${error.message}")
    } ?: return false
    for (event in accumulator.applyChunk(chunk)) emit(event)
    return false
}

internal class StreamErrorException(message: String) : Exception(message)

private sealed class BlockState {
    class Text(var text: String = "", var signature: String? = null) : BlockState()
    class Thinking(var thinking: String = "") : BlockState()
    class Image(val data: String, val mimeType: String) : BlockState()
    class ToolCall(
        val id: String,
        var name: String = "",
        val args: StringBuilder = StringBuilder(),
        var finished: Boolean = false,
        /** Gemini 原生协议回传的 thought signature：多轮工具调用时必须原样带回。 */
        var thoughtSignature: String? = null,
    ) : BlockState()
}

/** Accumulates OpenAI streaming chunks into an [AssistantMessage]. */
internal class StreamAccumulator(
    private val model: Model,
    private val startedAt: Long,
    private val knownTools: Set<String> = emptySet(),
    private val policy: OutputGuardPolicy = OutputGuardPolicy.DEFAULT,
    /** 本次请求发出的 max_tokens / max_output_tokens（未知为 null）：用于识别「打满输出上限却报了 stop」的网关。 */
    private val requestMaxTokens: Long? = null,
) {
    private val blocks = mutableListOf<BlockState>()
    /** 思考通道只清理泄漏的工具协议标记，不回收工具调用（模型常把草稿写在推理里）。 */
    private val thinkingFilter = LeakedToolMarkupFilter(recoverCalls = false, knownTools = knownTools)
    /** 正文通道除了清理，还会把模型误写进正文的工具调用回收成真正的调用。 */
    private val textFilter = LeakedToolMarkupFilter(recoverCalls = true, knownTools = knownTools)
    private val textRepeat = StreamRepeatDetector(
        policy = policy,
        kind = OutputAnomalyKind.REPEATED_TEXT,
        enabled = policy.checkText,
    )
    /** 思考通道用语义段 / 长片段检测（参考 DRY + OpenHands StuckDetector），不再套用正文的短周期字符阈值。 */
    private val thinkingRepeat = ThinkingLoopDetector(
        policy = policy,
        enabled = policy.checkThinking,
    )
    private var outputAnomaly: OutputAnomaly? = null
    private var stopReading = false
    private var recoveredToolCallCount = 0
    private var textIndex: Int? = null
    private var thinkingIndex: Int? = null
    private val toolCallIndex = LinkedHashMap<Int, Int>()
    private val imageDigests = HashSet<Int>()
    private var generatedToolIds = 0
    private var responseId: String? = null
    private var responseModel: String? = null
    private var rawFinishReason: String? = null
    /** 由协议实现明确给出的终止原因（Anthropic stop_reason / Gemini finishReason 的语义映射）。 */
    private var terminalStopReason: StopReason? = null
    private var terminalErrorMessage: String? = null
    private var contentFilterDetail: String? = null
    private var usage: Usage = Usage.EMPTY
    private var contentFiltered = false

    /** 是否收到过服务端的结束信号（finish_reason）。没有它且也没收到 [DONE] 就说明流被提前掐断。 */
    fun hasCompletionSignal(): Boolean = !rawFinishReason.isNullOrEmpty()

    /** 检测到输出异常时通知读取循环提前停读并关闭响应。 */
    fun shouldStopReading(): Boolean = stopReading

    /** 写入响应的服务端 id / 模型名（Anthropic message_start、Gemini 每个 chunk 都带）。 */
    fun setResponseInfo(id: String?, modelName: String?) {
        id?.takeIf { it.isNotBlank() }?.let { responseId = it }
        modelName?.takeIf { it.isNotBlank() }?.let { responseModel = it }
    }

    /** 协议实现换算好口径后的 usage（input 为含缓存的全部输入）。 */
    fun updateUsage(value: Usage) {
        usage = value
    }

    /**
     * 记录服务端结束原因：raw 保留协议原生值（写进 AssistantMessage.rawStopReason），
     * reason 是换算后的统一语义。收到它即视为拿到完成信号。
     */
    fun setTerminalStopReason(reason: StopReason, rawReason: String?) {
        terminalStopReason = reason
        if (!rawReason.isNullOrBlank()) rawFinishReason = rawReason
    }

    /** 服务端明确要求拦截内容（Anthropic refusal / Gemini SAFETY 等）：清空正文并按内容过滤异常收尾。 */
    fun markContentFiltered(detail: String? = null) {
        contentFiltered = true
        if (!detail.isNullOrBlank()) contentFilterDetail = detail
    }

    /** 给协议级错误（如 Gemini MALFORMED_FUNCTION_CALL）补一条面向用户的错误说明。 */
    fun setTerminalError(message: String) {
        if (message.isNotBlank()) terminalErrorMessage = message
    }

    /** 跳过输出保护的场景（如被拦截）直接结束读取。 */
    fun stopReadingNow() {
        stopReading = true
    }

    /** 追加正文增量（与 OpenAI 通道共用泄漏标记过滤、重复检测与异常熔断）。 */
    fun appendTextDelta(delta: String): List<AssistantMessageEvent> {
        if (stopReading || delta.isEmpty()) return emptyList()
        val events = mutableListOf<AssistantMessageEvent>()
        appendFilteredText(delta, events)
        return events
    }

    /** 追加思考增量（共用思考循环检测）。 */
    fun appendThinkingDelta(delta: String): List<AssistantMessageEvent> {
        if (stopReading || delta.isEmpty()) return emptyList()
        val events = mutableListOf<AssistantMessageEvent>()
        val cleaned = thinkingFilter.feed(delta)
        if (cleaned.isNotEmpty()) appendGuardedThinking(cleaned, events)
        return events
    }

    /**
     * 新建一个工具调用块并返回（块下标, 事件列表）。工具名 / id 由协议层给出；
     * 参数通过 [appendToolCallDelta] 逐段填入，[finishToolCall] 收尾并发出 ToolCallEnd。
     */
    fun beginToolCall(id: String, name: String, thoughtSignature: String? = null): Pair<Int, List<AssistantMessageEvent>> {
        if (stopReading) return -1 to emptyList()
        blocks.add(
            BlockState.ToolCall(
                id = id.ifBlank { "call_${generatedToolIds++}" },
                name = name,
                thoughtSignature = thoughtSignature?.takeIf { it.isNotEmpty() },
            ),
        )
        val index = blocks.lastIndex
        return index to listOf(AssistantMessageEvent.ToolCallStart(index, snapshot()))
    }

    /** 追加工具参数 JSON 片段（Gemini 的 args 一整块传入同样走这里）。 */
    fun appendToolCallDelta(index: Int, delta: String): List<AssistantMessageEvent> {
        if (stopReading || delta.isEmpty() || index < 0) return emptyList()
        val block = blocks.getOrNull(index) as? BlockState.ToolCall ?: return emptyList()
        block.args.append(delta)
        return listOf(AssistantMessageEvent.ToolCallDelta(index, delta, snapshot()))
    }

    /** 标记工具调用块结束并发出 ToolCallEnd（解析失败时带 argumentsError）。 */
    fun finishToolCall(index: Int): List<AssistantMessageEvent> {
        if (index < 0) return emptyList()
        val block = blocks.getOrNull(index) as? BlockState.ToolCall ?: return emptyList()
        if (block.finished) return emptyList()
        block.finished = true
        val content = snapshot().content.getOrNull(index) as? ToolCallContent ?: return emptyList()
        return listOf(AssistantMessageEvent.ToolCallEnd(index, content, snapshot()))
    }

    /** 服务端直接下发的 base64 图片块（Gemini inlineData）。 */
    fun appendImageBase64(data: String, mimeType: String): List<AssistantMessageEvent> {
        if (stopReading || data.isEmpty()) return emptyList()
        val events = mutableListOf<AssistantMessageEvent>()
        appendImageUrl("data:${mimeType.ifBlank { "image/png" }};base64,$data", events)
        return events
    }

    /** 给当前正文块挂上服务端下发的 signature（Gemini 3 思考签名，回传历史时必须原样带回）。 */
    fun attachTextSignature(signature: String) {
        if (signature.isEmpty()) return
        val idx = textIndex ?: run {
            blocks.add(BlockState.Text())
            textIndex = blocks.lastIndex
            blocks.lastIndex
        }
        (blocks[idx] as BlockState.Text).signature = signature
    }

    fun snapshot(stopReason: StopReason = StopReason.PENDING): AssistantMessage {
        val content: List<ContentBlock> = blocks.map { block ->
            when (block) {
                is BlockState.Text -> TextContent(block.text, textSignature = block.signature)
                is BlockState.Thinking -> ThinkingContent(block.thinking)
                is BlockState.Image -> ImageContent(data = block.data, mimeType = block.mimeType)
                is BlockState.ToolCall -> {
                    val (arguments, argumentsError) = parseToolArguments(block.args.toString(), block.finished)
                    ToolCallContent(
                        id = block.id,
                        name = block.name,
                        arguments = arguments,
                        thoughtSignature = block.thoughtSignature,
                        argumentsError = argumentsError,
                    )
                }
            }
        }
        return AssistantMessage(
            content = content,
            api = model.api,
            provider = model.provider,
            model = model.id,
            responseModel = responseModel,
            responseId = responseId,
            usage = usage,
            stopReason = stopReason,
            rawStopReason = rawFinishReason,
            timestamp = startedAt,
            durationMs = System.currentTimeMillis() - startedAt,
            outputAnomaly = outputAnomaly,
        )
    }

    /**
     * 流中途出错时的快照：只保留可靠已产出的正文 / 思考 / 图片，剔除 tool call。
     * 半截参数或未执行的 tool call 写进转录后没有配对的 tool 结果，会让后续每次请求都被 400 拒绝。
     */
    fun errorSnapshot(): AssistantMessage {
        val full = snapshot(StopReason.ERROR)
        if (full.content.none { it is ToolCallContent }) return full
        return full.copy(content = full.content.filterNot { it is ToolCallContent })
    }

    fun applyChunk(chunk: JsonObject): List<AssistantMessageEvent> {
        if (stopReading) return emptyList()
        val events = mutableListOf<AssistantMessageEvent>()

        (chunk["error"] as? JsonObject)?.let { err ->
            val message = (err["message"] as? JsonPrimitive)?.contentOrNull ?: err.toString()
            throw StreamErrorException(message)
        }

        (chunk["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { responseId = it }
        (chunk["model"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { responseModel = it }
        (chunk["usage"] as? JsonObject)?.let { usage = parseUsage(it) }

        val choice = (chunk["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return events
        (choice["delta"] as? JsonObject)?.let { applyDelta(it, events) }

        val finishReason = (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (!finishReason.isNullOrEmpty()) {
            rawFinishReason = finishReason
            if (finishReason.lowercase() in CONTENT_FILTER_FINISH_REASONS) contentFiltered = true
        }
        return events
    }

    private fun applyDelta(delta: JsonObject, events: MutableList<AssistantMessageEvent>) {
        if (stopReading) return
        val reasoning = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull
            ?: (delta["reasoning"] as? JsonPrimitive)?.contentOrNull
        if (!reasoning.isNullOrEmpty()) {
            val cleanedReasoning = thinkingFilter.feed(reasoning)
            if (cleanedReasoning.isNotEmpty()) {
                appendGuardedThinking(cleanedReasoning, events)
            }
            if (stopReading) return
        }

        val contentElement = delta["content"]
        val text = (contentElement as? JsonPrimitive)?.contentOrNull
        if (!text.isNullOrEmpty()) {
            appendFilteredText(text, events)
        } else if (contentElement is JsonArray) {
            // Some gateways stream content as an array of parts: {"type":"text","text":...} /
            // {"type":"image_url","image_url":{"url":"data:image/png;base64,..."}}.
            for (part in contentElement) {
                val obj = part as? JsonObject ?: continue
                when ((obj["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()) {
                    "text", "output_text", "input_text" ->
                        (obj["text"] as? JsonPrimitive)?.contentOrNull?.let { appendFilteredText(it, events) }
                    "image_url", "image", "output_image", "input_image" ->
                        extractImageUrl(obj)?.let { appendImageUrl(it, events) }
                }
            }
        }
        if (stopReading) return

        // OpenRouter-style image output: delta.images = [{"type":"image_url","image_url":{"url":"data:..."}}].
        val images = delta["images"] as? JsonArray
        if (images != null) {
            for (element in images) {
                when (element) {
                    is JsonObject -> extractImageUrl(element)?.let { appendImageUrl(it, events) }
                    is JsonPrimitive -> element.contentOrNull?.let { appendImageUrl(it, events) }
                    else -> Unit
                }
            }
        }

        val toolCalls = delta["tool_calls"] as? JsonArray ?: return
        for ((position, element) in toolCalls.withIndex()) {
            val toolCallDelta = element as? JsonObject ?: continue
            val openAiIndex = (toolCallDelta["index"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: position
            val function = toolCallDelta["function"] as? JsonObject
            val id = (toolCallDelta["id"] as? JsonPrimitive)?.contentOrNull
            val name = (function?.get("name") as? JsonPrimitive)?.contentOrNull
            val argsDelta = (function?.get("arguments") as? JsonPrimitive)?.contentOrNull

            var isNew = false
            var idx = toolCallIndex[openAiIndex]
            if (idx == null) {
                val resolvedId = id?.takeIf { it.isNotEmpty() } ?: "call_${generatedToolIds++}"
                blocks.add(BlockState.ToolCall(id = resolvedId))
                idx = blocks.lastIndex
                toolCallIndex[openAiIndex] = idx
                isNew = true
            }
            val block = blocks[idx] as BlockState.ToolCall
            if (!name.isNullOrEmpty() && block.name.isEmpty()) block.name = name
            if (!argsDelta.isNullOrEmpty()) block.args.append(argsDelta)

            if (isNew) events.add(AssistantMessageEvent.ToolCallStart(idx, snapshot()))
            if (!argsDelta.isNullOrEmpty()) events.add(AssistantMessageEvent.ToolCallDelta(idx, argsDelta, snapshot()))
        }
    }

    /** 正文先经泄漏标记过滤器清理，再交给重复检测器，只把允许的部分写入文本块。 */
    private fun appendFilteredText(raw: String, events: MutableList<AssistantMessageEvent>) {
        if (stopReading) return
        val cleaned = textFilter.feed(raw)
        if (cleaned.isNotEmpty()) appendGuardedText(cleaned, events)
    }

    private fun appendGuardedText(text: String, events: MutableList<AssistantMessageEvent>) {
        if (text.isEmpty() || stopReading) return
        val result = textRepeat.feed(text)
        if (result.allowed.isNotEmpty()) {
            var idx = textIndex
            if (idx == null) {
                blocks.add(BlockState.Text())
                idx = blocks.lastIndex
                textIndex = idx
                events.add(AssistantMessageEvent.TextStart(idx, snapshot()))
            }
            (blocks[idx] as BlockState.Text).text += result.allowed
            if (result.trip == null) {
                events.add(AssistantMessageEvent.TextDelta(idx, result.allowed, snapshot()))
            }
        }
        result.trip?.let { trip ->
            textIndex?.let { idx ->
                val block = blocks[idx] as BlockState.Text
                if (block.text.length > trip.cutOffset) {
                    block.text = block.text.take(trip.cutOffset)
                }
            }
            markAnomaly(OutputAnomaly(trip.kind, trip.detail))
        }
    }

    private fun appendGuardedThinking(thinking: String, events: MutableList<AssistantMessageEvent>) {
        if (thinking.isEmpty() || stopReading) return
        val result = thinkingRepeat.feed(thinking)
        if (result.allowed.isNotEmpty()) {
            var idx = thinkingIndex
            if (idx == null) {
                blocks.add(BlockState.Thinking())
                idx = blocks.lastIndex
                thinkingIndex = idx
                events.add(AssistantMessageEvent.ThinkingStart(idx, snapshot()))
            }
            (blocks[idx] as BlockState.Thinking).thinking += result.allowed
            if (result.trip == null) {
                events.add(AssistantMessageEvent.ThinkingDelta(idx, result.allowed, snapshot()))
            }
        }
        result.trip?.let { trip ->
            thinkingIndex?.let { idx ->
                val block = blocks[idx] as BlockState.Thinking
                if (block.thinking.length > trip.cutOffset) {
                    block.thinking = block.thinking.take(trip.cutOffset)
                }
            }
            markAnomaly(OutputAnomaly(trip.kind, trip.detail))
        }
    }

    private fun markAnomaly(anomaly: OutputAnomaly) {
        if (outputAnomaly == null) outputAnomaly = anomaly
        stopReading = true
    }

    /** 收尾时把过滤器里挂起的尾巴直接追加到块上（不补发 delta 事件）。 */
    private fun appendThinkingTail(raw: String) {
        if (raw.isEmpty()) return
        var idx = thinkingIndex
        if (idx == null) {
            blocks.add(BlockState.Thinking())
            idx = blocks.lastIndex
            thinkingIndex = idx
        }
        (blocks[idx] as BlockState.Thinking).thinking += raw
    }

    private fun appendTextTail(raw: String) {
        if (raw.isEmpty()) return
        var idx = textIndex
        if (idx == null) {
            blocks.add(BlockState.Text())
            idx = blocks.lastIndex
            textIndex = idx
        }
        (blocks[idx] as BlockState.Text).text += raw
    }

    private fun appendText(text: String, events: MutableList<AssistantMessageEvent>) {
        if (text.isEmpty()) return
        var idx = textIndex
        if (idx == null) {
            blocks.add(BlockState.Text())
            idx = blocks.lastIndex
            textIndex = idx
            events.add(AssistantMessageEvent.TextStart(idx, snapshot()))
        }
        (blocks[idx] as BlockState.Text).text += text
        events.add(AssistantMessageEvent.TextDelta(idx, text, snapshot()))
    }

    /**
     * Data URLs become real [ImageContent] blocks; remote http(s) URLs are emitted as a Markdown
     * image inside the text stream so the app can render (and lazily fetch) them.
     */
    private fun appendImageUrl(url: String, events: MutableList<AssistantMessageEvent>) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        if (trimmed.startsWith("data:", ignoreCase = true)) {
            val comma = trimmed.indexOf(',')
            if (comma < 0) return
            val header = trimmed.substring(5, comma)
            if (!header.lowercase().contains(";base64")) return
            val mime = header.substringBefore(';').ifBlank { "image/png" }
            val data = trimmed.substring(comma + 1).filterNot { it.isWhitespace() }
            if (data.isEmpty()) return
            // Gateways may repeat the same image in several chunks; keep a single block.
            val digest = 31 * mime.hashCode() + data.hashCode()
            if (!imageDigests.add(digest)) return
            blocks.add(BlockState.Image(data = data, mimeType = mime))
            val idx = blocks.lastIndex
            events.add(AssistantMessageEvent.ImageDelta(idx, data, mime, snapshot()))
            return
        }
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            val current = textIndex?.let { (blocks[it] as BlockState.Text).text }.orEmpty()
            val prefix = when {
                current.isEmpty() || current.endsWith("\n\n") -> ""
                current.endsWith("\n") -> "\n"
                else -> "\n\n"
            }
            appendText("$prefix![image]($trimmed)\n\n", events)
        }
    }

    /** Emit end events for any blocks still open when the stream terminates. */
    fun finalizeOpenBlocks(): List<AssistantMessageEvent> {
        val events = mutableListOf<AssistantMessageEvent>()
        // 先把流式过滤器里挂起的尾巴冲出来；未成形的泄漏标签会被直接丢掉。
        // 已被重复检测截断时不再补尾巴，避免把截断点之后的内容写回块里。
        if (outputAnomaly == null) {
            appendThinkingTail(thinkingFilter.finish())
            appendTextTail(textFilter.finish())
        }
        val recovered = if (outputAnomaly == null) textFilter.takeRecoveredCalls() else emptyList()
        if (recovered.isNotEmpty()) {
            textIndex?.let { idx ->
                val block = blocks[idx] as BlockState.Text
                block.text = trimTrailingToolCallLabel(block.text)
            }
        }
        textIndex?.let { idx ->
            val block = blocks[idx] as BlockState.Text
            if (block.text.isNotEmpty()) {
                events.add(AssistantMessageEvent.TextEnd(idx, block.text, snapshot()))
            }
        }
        thinkingIndex?.let { idx ->
            val block = blocks[idx] as BlockState.Thinking
            if (block.thinking.isNotEmpty()) {
                events.add(AssistantMessageEvent.ThinkingEnd(idx, block.thinking, snapshot()))
            }
        }
        if (outputAnomaly != null) return events
        for (idx in blocks.indices) {
            val block = blocks[idx] as? BlockState.ToolCall ?: continue
            if (block.finished) continue
            block.finished = true
            val content = snapshot().content.getOrNull(idx) as? ToolCallContent ?: continue
            events.add(AssistantMessageEvent.ToolCallEnd(idx, content, snapshot()))
        }
        // 正文里误写的工具调用（如写成残片 {"browser_screenshot</tool_call>）回收成真正的 ToolCall：
        // 否则这一轮会以「stop 且没有工具调用」收尾，看起来就像回答半截被截断、任务停住。
        for (call in recovered) {
            blocks.add(
                BlockState.ToolCall(
                    id = "call_leak_${generatedToolIds++}",
                    name = call.name,
                    args = StringBuilder(call.arguments.toString()),
                    finished = true,
                ),
            )
            val idx = blocks.lastIndex
            recoveredToolCallCount += 1
            events.add(AssistantMessageEvent.ToolCallStart(idx, snapshot()))
            val content = snapshot().content.getOrNull(idx) as? ToolCallContent ?: continue
            events.add(AssistantMessageEvent.ToolCallEnd(idx, content, snapshot()))
        }
        return events
    }

    fun finalMessage(): AssistantMessage {
        val anomaly = outputAnomaly
        if (anomaly != null) {
            // 异常截断：只保留裁剪后的正文/思考前缀，剔除半截/未执行的工具调用，避免写进上下文。
            val message = snapshot(StopReason.OUTPUT_ANOMALY).let { msg ->
                msg.copy(
                    content = msg.content.filterNot { it is ToolCallContent },
                    errorMessage = anomaly.detail,
                    outputAnomaly = anomaly,
                )
            }
            return message
        }
        val normalizedReason = rawFinishReason?.trim()?.lowercase()
        val detectedStopReason = when {
            contentFiltered -> StopReason.ERROR
            terminalStopReason != null -> terminalStopReason!!
            normalizedReason != null && normalizedReason in LENGTH_FINISH_REASONS -> StopReason.LENGTH
            normalizedReason == "stop" -> if (recoveredToolCallCount > 0) StopReason.TOOL_USE else StopReason.STOP
            normalizedReason == "tool_calls" || normalizedReason == "function_call" -> StopReason.TOOL_USE
            normalizedReason.isNullOrEmpty() -> if (blocks.any { it is BlockState.ToolCall }) StopReason.TOOL_USE else StopReason.STOP
            else -> if (blocks.any { it is BlockState.ToolCall }) StopReason.TOOL_USE else StopReason.STOP
        }
        // 兜底：有的网关输出打满 max_tokens 仍然报 stop；能拿到 usage 且刚好打满请求上限时按截断处理。
        val outputLimit = requestMaxTokens ?: model.maxTokens.takeIf { it > 0 }
        val stopReason = if (
            detectedStopReason == StopReason.STOP &&
            outputLimit != null && outputLimit > 0 &&
            usage.output >= outputLimit
        ) {
            StopReason.LENGTH
        } else {
            detectedStopReason
        }
        val message = snapshot(stopReason)
        if (contentFiltered) {
            // 内容被拦截时丢弃已流出的半截内容，避免污染后续上下文。
            val detail = contentFilterDetail ?: "Response blocked by content filter (finish_reason: content_filter)"
            return message.copy(
                content = emptyList(),
                errorMessage = detail,
                outputAnomaly = OutputAnomaly(OutputAnomalyKind.CONTENT_FILTER, detail),
            )
        }
        terminalErrorMessage?.let { detail -> return message.copy(errorMessage = detail) }
        // 空响应 / 乱码 / 超长兜底：这些情况以前只有枚举定义，从未真正检测过。
        val visibleText = message.textContent
        val hasToolCall = message.toolCalls.isNotEmpty()
        val hasImage = message.content.any { it is ImageContent }
        val hasThinking = message.reasoningContent.isNotBlank()
        if (!hasToolCall && !hasImage && !hasThinking && visibleText.isBlank()) {
            val detail = "模型没有返回任何正文或工具调用"
            return message.copy(
                content = emptyList(),
                stopReason = StopReason.OUTPUT_ANOMALY,
                errorMessage = detail,
                outputAnomaly = OutputAnomaly(OutputAnomalyKind.EMPTY_RESPONSE, detail),
            )
        }
        if (visibleText.isNotBlank()) {
            var bad = 0
            for (ch in visibleText) {
                if (ch == '\uFFFD' || (ch.isISOControl() && ch != '\n' && ch != '\r' && ch != '\t')) bad++
            }
            if (bad >= 8 && bad * 5 >= visibleText.length) {
                val detail = "检测到乱码输出（替换符/控制字符 $bad 个）"
                return message.copy(
                    content = message.content.filterNot { it is ToolCallContent },
                    stopReason = StopReason.OUTPUT_ANOMALY,
                    errorMessage = detail,
                    outputAnomaly = OutputAnomaly(OutputAnomalyKind.GARBLED_TEXT, detail),
                )
            }
            if (visibleText.length > MAX_OUTPUT_TEXT_CHARS) {
                var remaining = MAX_OUTPUT_TEXT_CHARS
                val clipped = message.content.mapNotNull { block ->
                    if (block !is TextContent) return@mapNotNull block
                    if (remaining <= 0) return@mapNotNull null
                    val piece = block.text.take(remaining)
                    remaining -= piece.length
                    if (piece.isEmpty()) null else block.copy(text = piece)
                }
                val detail = "模型输出超过 ${MAX_OUTPUT_TEXT_CHARS} 字符上限，已截断"
                return message.copy(
                    content = clipped.filterNot { it is ToolCallContent },
                    stopReason = StopReason.OUTPUT_ANOMALY,
                    errorMessage = detail,
                    outputAnomaly = OutputAnomaly(OutputAnomalyKind.TOO_LONG, detail),
                )
            }
        }
        return message
    }
}

/** 单条模型输出正文的兜底上限，防止失控循环把整段会话撑爆。 */
private const val MAX_OUTPUT_TEXT_CHARS = 120_000

/** 各家 OpenAI 兼容网关对「输出达到长度上限」的 finish_reason 写法不完全一致。 */
private val LENGTH_FINISH_REASONS = setOf(
    "length", "max_tokens", "max_output_tokens", "max_token", "max_length", "token_limit", "output_limit",
)

/** 内容拦截类 finish_reason（OpenAI: content_filter；其他网关: safety / recitation 等）。 */
private val CONTENT_FILTER_FINISH_REASONS = setOf(
    "content_filter", "content_filtered", "safety", "recitation", "blocklist", "prohibited_content", "spii", "refusal",
)

private fun extractImageUrl(obj: JsonObject): String? {
    val imageUrl = obj["image_url"]
    val direct = when (imageUrl) {
        is JsonObject -> (imageUrl["url"] as? JsonPrimitive)?.contentOrNull
        is JsonPrimitive -> imageUrl.contentOrNull
        else -> null
    }
    if (!direct.isNullOrBlank()) return direct
    val url = (obj["url"] as? JsonPrimitive)?.contentOrNull
    if (!url.isNullOrBlank()) return url
    val b64 = (obj["b64_json"] as? JsonPrimitive)?.contentOrNull
    if (!b64.isNullOrBlank()) {
        val mime = (obj["mime_type"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: "image/png"
        return "data:$mime;base64,$b64"
    }
    return null
}

private fun parseToolArguments(raw: String, finished: Boolean): Pair<JsonObject, String?> {
    if (!finished) return JsonObject(emptyMap()) to null
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return JsonObject(emptyMap()) to null
    val element = try {
        Json.parseToJsonElement(trimmed)
    } catch (error: Throwable) {
        return JsonObject(emptyMap()) to (error.message ?: "Invalid JSON")
    }
    val obj = element as? JsonObject
        ?: return JsonObject(emptyMap()) to "Tool arguments must be a JSON object"
    return obj to null
}

private fun parseUsage(obj: JsonObject): Usage {
    val prompt = obj.longOrZero("prompt_tokens")
    val completion = obj.longOrZero("completion_tokens")
    val promptDetails = obj["prompt_tokens_details"] as? JsonObject
    val completionDetails = obj["completion_tokens_details"] as? JsonObject
    // 统一约定：Usage.input = 总输入（含 cacheRead / cacheWrite 两个子集），计费与上下文占用都按这个口径算。
    // OpenAI 标准字段(cached_tokens) / DeepSeek(prompt_cache_hit_tokens) / details 里的 cache_read_tokens：
    // 这些来源的 prompt_tokens 本身已经是总输入，cacheRead 只是其中子集。
    val inclusiveCached = promptDetails?.longOrZero("cached_tokens")?.takeIf { it > 0 }
        ?: obj.longOrZero("prompt_cache_hit_tokens").takeIf { it > 0 }
        ?: promptDetails?.longOrZero("cache_read_tokens")?.takeIf { it > 0 }
    // Anthropic 顶层字段(cache_read_input_tokens / cache_creation_input_tokens)：原生语义里 input 不含缓存部分，
    // 单独上报；若网关已把它们并进 prompt_tokens（prompt >= 命中 + 写入，LiteLLM 等聚合层常见）则不再重复相加。
    val anthropicRead = obj.longOrZero("cache_read_input_tokens").takeIf { it > 0 }
    val cacheRead = inclusiveCached ?: anthropicRead ?: 0L
    // 缓存写入只认 Anthropic 风格的 cache_creation_* 字段。不能把 DeepSeek 的 prompt_cache_miss_tokens
    // 当 cacheWrite：DeepSeek 的 prompt = hit + miss，miss 就是未命中的普通输入，没有单独的「缓存写」计费项；
    // 错映射会让「新输入」被扣成 0、费用按 input 价再收一遍、缓存命中率永远显示 0%。
    val cacheWrite = promptDetails?.longOrZero("cache_creation_tokens")?.takeIf { it > 0 }
        ?: obj.longOrZero("cache_creation_input_tokens").takeIf { it > 0 }
        ?: 0L
    val anthropicExclusive = inclusiveCached == null && (anthropicRead != null || obj.longOrZero("cache_creation_input_tokens") > 0) &&
        prompt < cacheRead + cacheWrite
    val input = if (anthropicExclusive) prompt + cacheRead + cacheWrite else prompt
    val total = obj.longOrZero("total_tokens").takeIf { it > 0 } ?: (input + completion)
    val reasoning = completionDetails?.longOrZero("reasoning_tokens")?.takeIf { it > 0 }
        ?: obj.longOrZero("reasoning_tokens").takeIf { it > 0 }
        ?: completionDetails?.longOrZero("reasoning_tokens")
    return Usage(
        input = input,
        output = completion,
        cacheRead = cacheRead,
        cacheWrite = cacheWrite,
        reasoning = reasoning,
        totalTokens = total,
    )
}

private fun JsonObject.longOrZero(key: String): Long =
    (this[key] as? JsonPrimitive)?.longOrNull ?: 0L