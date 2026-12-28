// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.UserMessage
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryObserverTest {
    private val context = TranscriptContext(listOf(UserMessage.ofText("hi")))

    private fun errorStream(message: String) = StreamFn { model, _, _ ->
        flow {
            emit(
                AssistantMessageEvent.Error(
                    StopReason.ERROR,
                    AssistantMessage(
                        content = emptyList(),
                        api = model.api,
                        provider = model.provider,
                        model = model.id,
                        stopReason = StopReason.ERROR,
                        errorMessage = message,
                    ),
                ),
            )
        }
    }

    private class RecordingObserver : RetryObserver {
        val scheduled = mutableListOf<List<Any>>()
        val settled = mutableListOf<Pair<Int, Boolean>>()
        override fun onRetryScheduled(attempt: Int, maxAttempts: Int, delayMs: Long, reason: String) {
            scheduled.add(listOf(attempt, maxAttempts, delayMs, reason))
        }

        override fun onRetrySettled(attempt: Int, recovered: Boolean) {
            settled.add(attempt to recovered)
        }
    }

    @Test
    fun observerSeesEachAttemptAndRecovery() = runTest {
        val observer = RecordingObserver()
        var calls = 0
        val flaky = StreamFn { model, context, options ->
            calls++
            if (calls < 3) {
                errorStream("HTTP 503 busy").stream(model, context, options)
            } else {
                textFlow("ok")
            }
        }
        val retrying = RetryingStreamFn(flaky, RetryPolicy(maxAttempts = 3, retryDelayMs = 10), observer)
        val events = retrying.stream(testModel, context, StreamOptions()).toList()

        assertEquals(3, calls)
        // 重试时长固定：每次重试前都等同样的 10ms，不随第几次重试递增。
        assertEquals(
            listOf(listOf(2, 3, 10L, "HTTP 503 busy"), listOf(3, 3, 10L, "HTTP 503 busy")),
            observer.scheduled,
        )
        assertEquals(listOf(3 to true), observer.settled)
        assertTrue(events.last() is AssistantMessageEvent.Done)
        assertTrue(events.none { it is AssistantMessageEvent.Error })
    }

    @Test
    fun observerSeesExhaustedRetriesForTransientFailures() = runTest {
        val exhaustedObserver = RecordingObserver()
        var calls503 = 0
        val always503 = RetryingStreamFn(
            StreamFn { model, ctx, options ->
                calls503++
                errorStream("HTTP 503 busy").stream(model, ctx, options)
            },
            RetryPolicy(maxAttempts = 2, retryDelayMs = 5),
            exhaustedObserver,
        )
        val exhausted = always503.stream(testModel, context, StreamOptions()).toList()

        assertEquals(2, calls503)
        assertEquals(listOf(listOf(2, 2, 5L, "HTTP 503 busy")), exhaustedObserver.scheduled)
        assertEquals(listOf(2 to false), exhaustedObserver.settled)
        assertTrue(exhausted.single() is AssistantMessageEvent.Error)
    }

    @Test
    fun deterministicClientErrorsAreNotRetried() = runTest {
        // 401（Key 无效）等确定性错误重试也不会变：只请求一次，观察者看不到任何重试与放弃。
        val authObserver = RecordingObserver()
        var authCalls = 0
        val always401 = RetryingStreamFn(
            StreamFn { model, ctx, options ->
                authCalls++
                errorStream("HTTP 401: bad key").stream(model, ctx, options)
            },
            RetryPolicy(maxAttempts = 3, retryDelayMs = 5),
            authObserver,
        )
        val failed = always401.stream(testModel, context, StreamOptions()).toList()

        assertEquals(1, authCalls)
        assertTrue(authObserver.scheduled.isEmpty())
        assertTrue(authObserver.settled.isEmpty())
        assertTrue(failed.single() is AssistantMessageEvent.Error)

        // 400 / 403 / 404 / 413 / 422 同样属于确定性错误：不重试，一次就把原始错误透传出去。
        for (code in listOf(400, 403, 404, 413, 422)) {
            var calls = 0
            val fn = RetryingStreamFn(
                StreamFn { model, ctx, options ->
                    calls++
                    errorStream("HTTP $code: deterministic").stream(model, ctx, options)
                },
                RetryPolicy(maxAttempts = 3, retryDelayMs = 1),
            )
            val events = fn.stream(testModel, context, StreamOptions()).toList()
            assertEquals("HTTP $code 不应重试", 1, calls)
            assertTrue(events.single() is AssistantMessageEvent.Error)
        }

        // 429 限流 / 5xx / 内容拦截仍是瞬时性失败：照常重试满 3 次。
        for (message in listOf("HTTP 429: rate limit", "HTTP 500: oops", "HTTP 502: bad gateway", "content filter")) {
            var calls = 0
            val fn = RetryingStreamFn(
                StreamFn { model, ctx, options ->
                    calls++
                    errorStream(message).stream(model, ctx, options)
                },
                RetryPolicy(maxAttempts = 3, retryDelayMs = 1),
            )
            fn.stream(testModel, context, StreamOptions()).toList()
            assertEquals("$message 仍应重试满 3 次", 3, calls)
        }
    }
}