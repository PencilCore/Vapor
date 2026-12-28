// SPDX-License-Identifier: GPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.TranscriptContext
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HedgingTest {

    private fun errorFlow(message: String) = flow {
        val base = assistantBase()
        emit(AssistantMessageEvent.Start(base))
        emit(
            AssistantMessageEvent.Error(
                StopReason.ERROR,
                base.copy(stopReason = StopReason.ERROR, errorMessage = message),
            ),
        )
    }

    @Test
    fun disabledHedgePassesThroughWithoutConcurrency() = runTest {
        val calls = AtomicInteger()
        val delegate = StreamFn { _, _, _ ->
            calls.incrementAndGet()
            textFlow("ok")
        }
        val hedged = HedgedStreamFn(delegate, enabled = { false }, hedgeDelayMs = 10)
        val events = hedged.stream(testModel, TranscriptContext(emptyList()), StreamOptions()).toList()

        assertEquals(1, calls.get())
        assertEquals(1, events.count { it is AssistantMessageEvent.Start })
        assertEquals(1, events.count { it is AssistantMessageEvent.Done })
    }

    @Test
    fun fastFirstAttemptNeverLaunchesSecondRequest() = runTest {
        val calls = AtomicInteger()
        val delegate = StreamFn { _, _, _ ->
            calls.incrementAndGet()
            textFlow("fast")
        }
        val hedged = HedgedStreamFn(delegate, enabled = { true }, hedgeDelayMs = 5_000)
        val events = hedged.stream(testModel, TranscriptContext(emptyList()), StreamOptions()).toList()

        assertEquals(1, calls.get())
        assertEquals("fast", events.filterIsInstance<AssistantMessageEvent.TextEnd>().joinToString("") { it.content })
        assertEquals(1, events.count { it is AssistantMessageEvent.Done })
    }

    @Test
    fun silentFirstAttemptIsHedgedAndLoserAborted() = runTest {
        val calls = AtomicInteger()
        val signals = mutableListOf<AbortSignal?>()
        val delegate = StreamFn { _, _, options ->
            signals += options.signal
            if (calls.incrementAndGet() == 1) {
                flow {
                    // 连响应头都没有：模拟链路卡住 / 网关排队，对冲计时器到点后应补发第二路。
                    delay(10_000)
                }
            } else {
                textFlow("second")
            }
        }
        val hedged = HedgedStreamFn(delegate, enabled = { true }, hedgeDelayMs = 100)
        val events = hedged.stream(testModel, TranscriptContext(emptyList()), StreamOptions()).toList()

        assertEquals(2, calls.get())
        assertTrue(signals[0]?.isAborted == true)
        assertEquals("second", events.filterIsInstance<AssistantMessageEvent.TextEnd>().joinToString("") { it.content })
        // 只有胜出分支的事件被转发：一个 Start、一个 Done，没有两路拼在一起的迹象。
        assertEquals(1, events.count { it is AssistantMessageEvent.Start })
        assertEquals(1, events.count { it is AssistantMessageEvent.Done })
        assertTrue(events.none { it is AssistantMessageEvent.Error })
    }

    @Test
    fun startedAttemptWithContentBeforeHedgeIsNotDoubled() = runTest {
        val calls = AtomicInteger()
        val delegate = StreamFn { _, _, _ ->
            calls.incrementAndGet()
            flow {
                val base = assistantBase()
                emit(AssistantMessageEvent.Start(base))
                // 已收到响应头且在对冲计时器到点前就吐出内容（思考/正文）：正常只发一路，不重复烧 token。
                delay(10)
                val streaming = base.copy(content = listOf(TextContent("thought-through")))
                emit(AssistantMessageEvent.TextStart(0, base.copy(content = listOf(TextContent("")))))
                emit(AssistantMessageEvent.TextDelta(0, "thought-through", streaming))
                emit(AssistantMessageEvent.TextEnd(0, "thought-through", streaming))
                emit(AssistantMessageEvent.Done(StopReason.STOP, streaming.copy(stopReason = StopReason.STOP)))
            }
        }
        val hedged = HedgedStreamFn(delegate, enabled = { true }, hedgeDelayMs = 50)
        val events = hedged.stream(testModel, TranscriptContext(emptyList()), StreamOptions()).toList()

        assertEquals(1, calls.get())
        assertEquals("thought-through", events.filterIsInstance<AssistantMessageEvent.TextEnd>().joinToString("") { it.content })
        assertEquals(1, events.count { it is AssistantMessageEvent.Done })
    }

    @Test
    fun startedButStalledFirstAttemptIsHedgedAndLoserAborted() = runTest {
        val calls = AtomicInteger()
        val signals = mutableListOf<AbortSignal?>()
        val delegate = StreamFn { _, _, options ->
            signals += options.signal
            if (calls.incrementAndGet() == 1) {
                flow {
                    val base = assistantBase()
                    emit(AssistantMessageEvent.Start(base))
                    // 已收到响应头但首 token 迟迟不出（排队 / 冷预填 / 长思考）：对冲计时器到点后仍应补发第二路。
                    delay(2_000)
                    val streaming = base.copy(content = listOf(TextContent("slow-first")))
                    emit(AssistantMessageEvent.TextStart(0, base.copy(content = listOf(TextContent("")))))
                    emit(AssistantMessageEvent.TextDelta(0, "slow-first", streaming))
                    emit(AssistantMessageEvent.TextEnd(0, "slow-first", streaming))
                    emit(AssistantMessageEvent.Done(StopReason.STOP, streaming.copy(stopReason = StopReason.STOP)))
                }
            } else {
                textFlow("fast-second")
            }
        }
        val hedged = HedgedStreamFn(delegate, enabled = { true }, hedgeDelayMs = 50)
        val events = hedged.stream(testModel, TranscriptContext(emptyList()), StreamOptions()).toList()

        assertEquals(2, calls.get())
        assertTrue(signals[0]?.isAborted == true)
        assertEquals("fast-second", events.filterIsInstance<AssistantMessageEvent.TextEnd>().joinToString("") { it.content })
        // 只有胜出分支的事件被转发：一个 Start、一个 Done，没有两路拼在一起的迹象。
        assertEquals(1, events.count { it is AssistantMessageEvent.Start })
        assertEquals(1, events.count { it is AssistantMessageEvent.Done })
    }

    @Test
    fun firstErrorBeforeContentLaunchesSecondImmediately() = runTest {
        val calls = AtomicInteger()
        val delegate = StreamFn { _, _, _ ->
            if (calls.incrementAndGet() == 1) {
                errorFlow("boom")
            } else {
                textFlow("recovered")
            }
        }
        val hedged = HedgedStreamFn(delegate, enabled = { true }, hedgeDelayMs = 5_000)
        val events = hedged.stream(testModel, TranscriptContext(emptyList()), StreamOptions()).toList()

        assertEquals(2, calls.get())
        assertTrue("不应等满 5 秒对冲计时器才补发", testScheduler.currentTime < 5_000)
        assertTrue(events.none { it is AssistantMessageEvent.Error })
        assertEquals("recovered", events.filterIsInstance<AssistantMessageEvent.TextEnd>().joinToString("") { it.content })
        assertEquals(1, events.count { it is AssistantMessageEvent.Start })
        assertEquals(1, events.count { it is AssistantMessageEvent.Done })
    }

    @Test
    fun allAttemptsFailingReportsSingleErrorWithoutStart() = runTest {
        val calls = AtomicInteger()
        val delegate = StreamFn { _, _, _ ->
            calls.incrementAndGet()
            errorFlow("fail")
        }
        val hedged = HedgedStreamFn(delegate, enabled = { true }, hedgeDelayMs = 50)
        val events = hedged.stream(testModel, TranscriptContext(emptyList()), StreamOptions()).toList()

        assertEquals(2, calls.get())
        assertEquals(0, events.count { it is AssistantMessageEvent.Start })
        val errors = events.filterIsInstance<AssistantMessageEvent.Error>()
        assertEquals(1, errors.size)
        assertEquals("fail", errors.single().error.errorMessage)
    }

    @Test
    fun parentAbortAbortsAllBranches() = runTest {
        val parent = AbortSignal()
        val childSignals = mutableListOf<AbortSignal?>()
        val delegate = StreamFn { _, _, options ->
            childSignals += options.signal
            flow {
                // 两路都拿不到响应头，对冲计时器到点后同时挂起两路，等待父级中止。
                delay(10_000)
            }
        }
        val hedged = HedgedStreamFn(delegate, enabled = { true }, hedgeDelayMs = 50)
        val job = launch {
            hedged.stream(testModel, TranscriptContext(emptyList()), StreamOptions(signal = parent)).collect { }
        }
        advanceTimeBy(120)
        runCurrent()
        assertEquals(2, childSignals.size)
        parent.abort()
        advanceUntilIdle()
        assertTrue(childSignals.all { it?.isAborted == true })
        assertTrue(job.isCompleted)
    }
}