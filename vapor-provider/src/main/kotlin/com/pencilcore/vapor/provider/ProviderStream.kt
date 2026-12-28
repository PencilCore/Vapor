// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider

import com.pencilcore.vapor.core.AgentAbortException
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.AssistantMessageEventStream
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.OutputGuardPolicy
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.getCurrentTools
import com.pencilcore.vapor.provider.openai.StreamAccumulator
import com.pencilcore.vapor.provider.openai.StreamErrorException
import com.pencilcore.vapor.provider.openai.buildErrorMessage
import com.pencilcore.vapor.provider.openai.extractErrorMessage
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * 原生协议（Anthropic Messages / Gemini generateContent）共用的 SSE 流式执行壳：
 * 发请求、解析 `data:` 事件、驱动 [StreamAccumulator] 的输出保护、收尾与错误处理都和 OpenAI 通道保持一致。
 * 各协议只负责构造 [Request] 与把单个事件 JSON 翻译成对 accumulator 的操作（[handleData]），
 * 返回 true 表示收到协议级结束事件（如 Anthropic 的 message_stop），可提前停读。
 */
internal fun providerEventStream(
    model: Model,
    context: TranscriptContext,
    options: StreamOptions,
    client: OkHttpClient,
    outputGuardPolicy: OutputGuardPolicy,
    buildRequest: () -> Request,
    handleData: suspend (
        chunk: JsonObject,
        accumulator: StreamAccumulator,
        emit: suspend (AssistantMessageEvent) -> Unit,
    ) -> Boolean,
): AssistantMessageEventStream = flow {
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

    val request = try {
        buildRequest()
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
    val abortListener: () -> Unit = { runCatching { call.cancel() } }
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
        val activeResponse = runCatching { call.execute() }.getOrElse { error ->
            if (signal?.isAborted == true || error is AgentAbortException) {
                throw AgentAbortException("Request was aborted")
            }
            throw error
        }
        response = activeResponse

        if (!activeResponse.isSuccessful) {
            val errorBody = runCatching { activeResponse.body.string() }.getOrNull().orEmpty()
            val detail = extractErrorMessage(errorBody) ?: errorBody.take(500)
            val message = "HTTP ${activeResponse.code}: $detail"
            emit(AssistantMessageEvent.Error(StopReason.ERROR, buildErrorMessage(model, message, StopReason.ERROR, startedAt)))
            return@flow
        }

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
                        done = dispatchSsePayload(dataBuffer.toString(), accumulator, handleData) { emit(it) }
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
                else -> Unit // event:, id:, retry: 由事件 JSON 自带的 type 字段区分，无需单独处理
            }
        }
        if (!done && !accumulator.shouldStopReading() && dataBuffer.isNotEmpty()) {
            done = dispatchSsePayload(dataBuffer.toString(), accumulator, handleData) { emit(it) }
        }
        if (accumulator.shouldStopReading()) done = true
        activeResponse.close()

        for (event in accumulator.finalizeOpenBlocks()) {
            emit(event)
        }
        // 没收到协议级结束信号连接就断了：多半是网络 / 代理把流掐断，按流中断上报并保留已输出内容。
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

private suspend fun dispatchSsePayload(
    payload: String,
    accumulator: StreamAccumulator,
    handleData: suspend (JsonObject, StreamAccumulator, suspend (AssistantMessageEvent) -> Unit) -> Boolean,
    emit: suspend (AssistantMessageEvent) -> Unit,
): Boolean {
    val trimmed = payload.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed == "[DONE]") return true
    val chunk = try {
        Json.parseToJsonElement(trimmed) as? JsonObject
    } catch (error: Throwable) {
        throw StreamErrorException("Invalid JSON in stream: ${error.message}")
    } ?: return false
    return handleData(chunk, accumulator) { event -> emit(event) }
}