// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.AgentAbortException
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.AssistantMessageEventStream
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.TranscriptContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/**
 * 加速模式的「多并发对冲请求」（hedged requests，参考 DeskDive 的多路并发与尾延迟思路）：
 *
 * 回合制 HTTP 下每走一步都要等一个完整请求。开启加速模式时，同一个请求先发第一路；
 * 若 [hedgeDelayMs] 之后这一路还没产出任何内容（思考 / 正文 / 工具调用一个都没来），
 * 立刻并发补发第二路；**哪一路先产出内容（或先结束），就把哪一路的事件交给上层，另一路的连接当场取消**。
 *
 * - 正常情况只发一路、不增加任何开销；只有首 token 迟迟不到时才用「多花一份 token」换更低的尾延迟。
 * - 收到 [AssistantMessageEvent.Start] 只说明网关已受理、开始处理，并不代表马上会有输出：首 token 卡在排队 / 冷预填 /
 *   长思考时，光等第一路可能要等满整个推理过程；所以 [Signal.HedgeDue] 不再因为「已 Start」而放弃补发，
 *   只要还没有任何一路产出内容就补第二路。两路共享同一份 prompt，命中前缀缓存时 prefill 很快。
 * - 对外仍是一份连续的 [AssistantMessageEvent] 流：`Start` 会先暂存，等胜出分支确定后随首个内容一起转发，
 *   不会出现两路事件混在一起或重复 `Start` / `Done` 的情况。
 * - 第一路在首字前报错/提前结束时，第二路会立刻顶上（不用等对冲计时器）；两路都失败时只上报一次错误，
 *   交给外层 [RetryingStreamFn] 决定是否按原策略重试。
 */
class HedgedStreamFn(
    private val delegate: StreamFn,
    /** 由宿主实时读取「加速模式」开关；关闭时完全透传，不做任何并发。 */
    private val enabled: () -> Boolean = { false },
    /** 第一路多久还没产出内容就补发第二路。太短会白白多花 token，太长起不到对冲尾延迟的作用。 */
    private val hedgeDelayMs: Long = DEFAULT_HEDGE_DELAY_MS,
    private val maxAttempts: Int = 2,
) : StreamFn {

    override fun stream(
        model: Model,
        context: TranscriptContext,
        options: StreamOptions,
    ): AssistantMessageEventStream = channelFlow {
        val parentSignal = options.signal
        if (!enabled() || maxAttempts <= 1 || parentSignal?.isAborted == true) {
            delegate.stream(model, context, options).collect { send(it) }
            return@channelFlow
        }

        val signals = List(maxAttempts) { LinkedSignal(parentSignal) }
        val inbox = Channel<Signal>(Channel.UNLIMITED)
        val jobs = mutableListOf<Job>()

        fun launchAttempt(index: Int) {
            jobs += launch {
                try {
                    delegate.stream(model, context, options.copy(signal = signals[index].signal)).collect { event ->
                        inbox.trySend(Signal.Event(index, event))
                    }
                    inbox.trySend(Signal.Ended(index))
                } catch (error: CancellationException) {
                    // 被取消的输家，或父级中止：一律作为该路结束上报，由协调循环判断去向。
                    inbox.trySend(Signal.Failed(index, error))
                } catch (error: Throwable) {
                    inbox.trySend(Signal.Failed(index, error))
                }
            }
        }

        launchAttempt(0)
        var launched = 1
        jobs += launch {
            delay(hedgeDelayMs)
            inbox.trySend(Signal.HedgeDue)
        }

        val starts = arrayOfNulls<AssistantMessageEvent.Start>(maxAttempts)
        var winner = -1
        val failed = mutableSetOf<Int>()
        var firstError: AssistantMessageEvent.Error? = null
        var firstThrowable: Throwable? = null
        var completed = false

        fun abortAllExcept(keep: Int) {
            for (index in signals.indices) {
                if (index != keep) signals[index].abort()
            }
        }

        fun launchNextIfAny() {
            if (launched < maxAttempts) {
                launchAttempt(launched)
                launched++
            }
        }

        fun exhausted(): Boolean = launched >= maxAttempts && failed.size >= maxAttempts

        suspend fun failOut() {
            val errorEvent = firstError
            if (errorEvent != null) {
                send(errorEvent)
                completed = true
                return
            }
            val thrown = firstThrowable
            if (thrown != null) throw thrown
            // 两路都没产出任何内容就结束（极罕见）：按可重试错误收尾。
            val message = AssistantMessage(
                content = emptyList(),
                api = model.api,
                provider = model.provider,
                model = model.id,
                stopReason = StopReason.ERROR,
                errorMessage = "All parallel branches finished before producing any content",
            )
            send(AssistantMessageEvent.Error(StopReason.ERROR, message))
            completed = true
        }

        try {
            while (!completed) {
                val signal = inbox.receive()
                parentSignal?.throwIfAborted()
                when (signal) {
                    Signal.HedgeDue -> {
                        // 首 token 对冲：计时器到点时只要还没有任何一路产出内容就补发第二路——
                        // 哪怕第一路已经收到 Start（那只代表请求被受理，首 token 可能还卡在排队 / 冷预填 / 长思考）。
                        if (winner == -1) launchNextIfAny()
                    }

                    is Signal.Event -> {
                        if (winner != -1 && signal.attempt != winner) continue
                        val event = signal.event
                        if (winner == -1) {
                            when (event) {
                                is AssistantMessageEvent.Start -> {
                                    starts[signal.attempt] = event
                                    continue
                                }

                                is AssistantMessageEvent.Error -> {
                                    if (signal.attempt !in failed) {
                                        failed += signal.attempt
                                        if (firstError == null) firstError = event
                                    }
                                    if (exhausted()) {
                                        failOut()
                                    } else {
                                        launchNextIfAny()
                                    }
                                    continue
                                }

                                is AssistantMessageEvent.Done -> {
                                    winner = signal.attempt
                                    starts[winner]?.let { send(it) }
                                    send(event)
                                    completed = true
                                    abortAllExcept(winner)
                                    continue
                                }

                                else -> {
                                    // 第一路真正吐出内容（正文 / 思考 / 工具调用 / 图片）：它就是赢家。
                                    winner = signal.attempt
                                    starts[winner]?.let { send(it) }
                                    send(event)
                                    abortAllExcept(winner)
                                }
                            }
                        } else {
                            send(event)
                            if (event is AssistantMessageEvent.Done || event is AssistantMessageEvent.Error) {
                                completed = true
                            }
                        }
                    }

                    is Signal.Failed -> {
                        if (winner == signal.attempt) {
                            // 赢家在输出过程中异常/被取消（父级中止时走 AgentAbortException）。
                            val error = signal.error
                            if (parentSignal?.isAborted == true || error is AgentAbortException) {
                                throw AgentAbortException("Request was aborted")
                            }
                            throw error ?: AgentAbortException("stream cancelled")
                        }
                        if (winner == -1 && failed.add(signal.attempt)) {
                            if (firstThrowable == null) firstThrowable = signal.error
                            if (exhausted()) {
                                failOut()
                            } else {
                                launchNextIfAny()
                            }
                        }
                    }

                    is Signal.Ended -> {
                        if (winner == signal.attempt) {
                            // 赢家没发 Done/Error 就结束了（异常流）；按结束处理，避免永久挂起。
                            completed = true
                        } else if (winner == -1 && failed.add(signal.attempt)) {
                            if (exhausted()) {
                                failOut()
                            } else {
                                launchNextIfAny()
                            }
                        }
                    }
                }
            }
        } finally {
            signals.forEach { it.dispose() }
            jobs.forEach { it.cancel() }
            inbox.close()
        }
    }

    private sealed interface Signal {
        data class Event(val attempt: Int, val event: AssistantMessageEvent) : Signal
        data class Failed(val attempt: Int, val error: Throwable?) : Signal
        data class Ended(val attempt: Int) : Signal
        data object HedgeDue : Signal
    }

    /** 每一路独立的 AbortSignal：既能单独取消输家，又继承父级停止信号。 */
    private class LinkedSignal(private val parent: AbortSignal?) {
        val signal = AbortSignal()
        private val listener: (() -> Unit)? = parent?.let { p ->
            val callback = { signal.abort() }
            p.onAbort(callback)
            callback
        }

        fun abort() = signal.abort()

        fun dispose() {
            listener?.let { parent?.removeListener(it) }
        }
    }

    companion object {
        /**
         * 首 token 对冲延迟：2500ms 内思考 / 正文 / 工具调用一个都没产出就补发第二路
         * （连响应头都没收到，或已收到 Start 但首 token 迟迟不出，两种情况都算）。
         * 800ms 太激进：推理模型 + 网关排队时首包经常超过 1s，会让几乎每一步都发两份完整请求，
         * 两份请求互相争同一个并发/限流额度、还都要冷预填，结果反而更慢、token 翻倍。
         */
        const val DEFAULT_HEDGE_DELAY_MS = 2500L
    }
}