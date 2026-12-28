// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.AssistantMessageEventStream
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.TranscriptContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow

/**
 * 模型请求的自动重试策略。
 *
 * 默认策略：**瞬时性失败才重试**（连接中断、超时、5xx、429 限流、响应流半截断开、服务商把失败包在
 * `Done(stopReason = ERROR)` 里如内容拦截等，一律重试）；**确定性错误不重试**——HTTP 400 / 401 / 403 / 404 /
 * 413 / 422（请求格式错误、Key 无效、无权限、模型/路径不存在、体积过大、参数不合法）以及用户主动中止
 * （[StopReason.ABORTED]）：重试只会原样失败，白白等掉退避时间，还把「Key 填错了」拖成三轮才报错。
 * 总尝试次数（含首次）由 [maxAttempts] 控制；每次重试前固定等待 [retryDelayMs] 毫秒。
 */
data class RetryPolicy(
    val maxAttempts: Int = 3,
    val retryDelayMs: Long = 1000,
    val isRetryable: (AssistantMessage) -> Boolean = ::defaultRetryable,
) {
    companion object {
        /** 确定性 HTTP 状态码：重试结果不会变。 */
        private val NON_RETRYABLE_HTTP_CODES = setOf("400", "401", "403", "404", "413", "422")

        /** 服务商错误文案形如 "HTTP 401: ..."（见 OpenAiCompatibleProvider）。 */
        private val HTTP_STATUS = Regex("""HTTP\s+(\d{3})""")

        fun defaultRetryable(message: AssistantMessage): Boolean {
            if (message.stopReason == StopReason.ABORTED) return false
            val code = HTTP_STATUS.find(message.errorMessage.orEmpty())?.groupValues?.getOrNull(1)
            if (code != null && code in NON_RETRYABLE_HTTP_CODES) return false
            return true
        }
    }
}

/**
 * 重试过程的观察者。宿主用它把“正在重试第几次”“重试是否成功”呈现给用户，
 * 默认实现全部为空，不关心重试过程的调用方无需传入。
 */
interface RetryObserver {
    /** 第 [attempt] 次尝试（总上限 [maxAttempts]）失败后，准备等待 [delayMs] 毫秒再试。 */
    fun onRetryScheduled(attempt: Int, maxAttempts: Int, delayMs: Long, reason: String) {}

    /** 重试流程结束。[attempt] 为最终尝试序号，[recovered] 表示这次尝试拿到了正常响应。 */
    fun onRetrySettled(attempt: Int, recovered: Boolean) {}

    /**
     * 带会话 id 的版本：多个会话可同时在后台运行，宿主据此把重试提示挂到对应会话的那一轮上。
     * 默认转发给不带 sessionId 的旧方法，老实现无需改动。
     */
    fun onRetryScheduled(sessionId: String?, attempt: Int, maxAttempts: Int, delayMs: Long, reason: String) {
        onRetryScheduled(attempt, maxAttempts, delayMs, reason)
    }

    fun onRetrySettled(sessionId: String?, attempt: Int, recovered: Boolean) {
        onRetrySettled(attempt, recovered)
    }
}

/**
 * Wraps a [StreamFn] with retry-on-failure.
 *
 * 默认策略（[RetryPolicy.defaultRetryable]）下瞬时性失败才重试（受 [RetryPolicy.maxAttempts] 限制），
 * 400/401/403/404/413/422 等确定性错误与用户主动中止不重试：
 * - 还没产出任何内容就失败（5xx、429、超时、连接失败等）：静默重发一次请求；
 * - 已经收到响应流（`Start`）甚至已经流式输出了半截内容后失败（连接中断、网关掐流等）：
 *   同样从头重发，并再次发出 [AssistantMessageEvent.Start]；消费方（Agent 循环）据此用新的
 *   partial 替换上一次未完成的那条助手消息，保证上下文里只留最终这一份，不出现重复内容；
 * - 服务商把失败包在 `Done(stopReason = ERROR)` 里（如内容拦截）或流没有结束事件就断掉，也按失败重试。
 *
 * 本类无可变状态：同一个实例可被多个会话并发使用（重试计数是每次 [stream] 调用的局部变量）。
 */
class RetryingStreamFn(
    private val delegate: StreamFn,
    private val policy: RetryPolicy = RetryPolicy(),
    private val observer: RetryObserver? = null,
) : StreamFn {
    override fun stream(
        model: Model,
        context: TranscriptContext,
        options: StreamOptions,
    ): AssistantMessageEventStream = flow {
        var attempt = 1
        var retried = false
        while (true) {
            var failureEvent: AssistantMessageEvent? = null
            var thrown: Throwable? = null
            var terminal = false

            try {
                delegate.stream(model, context, options).collect { event ->
                    if (failureEvent != null) return@collect
                    when (event) {
                        is AssistantMessageEvent.Start -> {
                            // 一拿到响应流就算这次重试成功，不必等整段输出结束才收起“正在重试”。
                            if (retried) {
                                observer?.onRetrySettled(options.sessionId, attempt, true)
                                retried = false
                            }
                            emit(event)
                        }
                        is AssistantMessageEvent.Error -> {
                            // 先扣下，统一按重试策略处理：还能重试就静默重来，否则把原始错误事件透传出去。
                            failureEvent = event
                        }
                        is AssistantMessageEvent.Done -> {
                            terminal = true
                            if (event.message.stopReason == StopReason.ERROR && policy.isRetryable(event.message)) {
                                // 部分服务商把失败包在 Done(stopReason=ERROR) 里（如内容拦截），同样按失败重试。
                                failureEvent = event
                            } else {
                                emit(event)
                            }
                        }
                        else -> emit(event)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                thrown = error
            }

            // 流既没有 Done 也没有 Error 就结束了（连接被静默掐断等）：同样按请求失败处理并重试。
            if (failureEvent == null && thrown == null && !terminal) {
                failureEvent = AssistantMessageEvent.Error(
                    StopReason.ERROR,
                    AssistantMessage(
                        content = emptyList(),
                        api = model.api,
                        provider = model.provider,
                        model = model.id,
                        stopReason = StopReason.ERROR,
                        errorMessage = "响应流在返回结果前结束（未收到结束事件）",
                    ),
                )
            }

            val failedEvent = failureEvent
            val failedMessage = when (failedEvent) {
                is AssistantMessageEvent.Error -> failedEvent.error
                is AssistantMessageEvent.Done -> failedEvent.message
                else -> null
            }
            if (failedEvent != null && failedMessage != null) {
                if (canRetry(options, attempt, failedMessage)) {
                    scheduleRetry(options.sessionId, attempt, failedMessage.errorMessage ?: "error")
                    retried = true
                    attempt++
                    continue
                }
                finishRetry(options.sessionId, attempt, retried, recovered = false)
                emit(failedEvent)
                return@flow
            }

            val failure = thrown
            if (failure != null) {
                val message = failure.message ?: failure.toString()
                val errorMessage = AssistantMessage(
                    content = emptyList(),
                    api = model.api,
                    provider = model.provider,
                    model = model.id,
                    stopReason = StopReason.ERROR,
                    errorMessage = message,
                )
                if (canRetry(options, attempt, errorMessage)) {
                    scheduleRetry(options.sessionId, attempt, message)
                    retried = true
                    attempt++
                    continue
                }
                finishRetry(options.sessionId, attempt, retried, recovered = false)
                emit(AssistantMessageEvent.Error(StopReason.ERROR, errorMessage))
                return@flow
            }

            finishRetry(options.sessionId, attempt, retried, recovered = true)
            return@flow
        }
    }

    /** 用户主动中止、次数用尽、或确定性错误（[RetryPolicy.isRetryable] 返回 false）时不重试。 */
    private fun canRetry(options: StreamOptions, attempt: Int, message: AssistantMessage): Boolean =
        options.signal?.isAborted != true && attempt < policy.maxAttempts && policy.isRetryable(message)

    private suspend fun scheduleRetry(sessionId: String?, attempt: Int, reason: String) {
        val delayMs = retryDelayMs(reason)
        observer?.onRetryScheduled(sessionId, attempt + 1, policy.maxAttempts, delayMs, reason)
        delay(delayMs)
    }

    /**
     * 每次重试前固定等待 [RetryPolicy.retryDelayMs]（不随第几次重试递增，也不按错误类型翻倍）；
     * 服务端在响应里给出更长的 Retry-After 时按 Retry-After 等待，最多 60 秒。
     */
    private fun retryDelayMs(reason: String): Long {
        val configured = policy.retryDelayMs.coerceIn(MIN_RETRY_DELAY_MS, MAX_RETRY_DELAY_MS)
        val lower = reason.lowercase()
        val retryAfterSeconds = RETRY_AFTER_SECONDS.find(lower)?.groupValues?.getOrNull(1)?.toLongOrNull()
        if (retryAfterSeconds != null) {
            return (retryAfterSeconds * 1000L).coerceAtLeast(configured).coerceAtMost(MAX_RETRY_DELAY_MS)
        }
        return configured
    }

    private companion object {
        const val MIN_RETRY_DELAY_MS = 1L
        const val MAX_RETRY_DELAY_MS = 60_000L
        val RETRY_AFTER_SECONDS = Regex("retry[-_ ]?after[^0-9]{0,4}(\\d{1,3})")
    }

    private fun finishRetry(sessionId: String?, attempt: Int, retried: Boolean, recovered: Boolean) {
        if (retried) observer?.onRetrySettled(sessionId, attempt, recovered)
    }
}