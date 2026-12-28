// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import studio.unl.vapor.chat.formatMessageElapsed
import studio.unl.vapor.chat.formatMessageTokens
import studio.unl.vapor.work.ToolStep
import studio.unl.vapor.work.workHeaderElapsedMs

class WorkElapsedTest {
    private fun tool(id: String, ms: Long?) = ToolStep(
        callId = id,
        toolName = "display",
        argumentsSummary = "",
        durationMs = ms,
    )

    @Test
    fun recordedWallClockElapsedWinsOverToolSum() {
        // 模型思考 20 秒、工具只跑了 0.2 秒：顶部应显示真实耗时 20.2 秒，而不是工具耗时之和。
        val tools = listOf(tool("a", 150L), tool("b", 50L))
        assertEquals(20_200L, workHeaderElapsedMs(20_200L, tools))
    }

    @Test
    fun legacyMessageWithoutRecordedElapsedFallsBackToToolSum() {
        val tools = listOf(tool("a", 150L), tool("b", 50L))
        assertEquals(200L, workHeaderElapsedMs(null, tools))
    }

    @Test
    fun noRecordedElapsedAndNoToolDurationsReturnsNull() {
        assertNull(workHeaderElapsedMs(null, listOf(tool("a", null))))
        assertNull(workHeaderElapsedMs(null, emptyList()))
    }

    @Test
    fun zeroElapsedIsStillReal() {
        assertEquals(0L, workHeaderElapsedMs(0L, listOf(tool("a", 500L))))
    }

    @Test
    fun tokenCountIsCompactNumber() {
        assertEquals("0", formatMessageTokens(0L))
        assertEquals("999", formatMessageTokens(999L))
        assertEquals("1k", formatMessageTokens(1_000L))
        assertEquals("1.2k", formatMessageTokens(1_234L))
        assertEquals("12.3k", formatMessageTokens(12_345L))
        assertEquals("123k", formatMessageTokens(123_456L))
        assertEquals("1M", formatMessageTokens(999_999L))
        assertEquals("1M", formatMessageTokens(1_000_000L))
        assertEquals("1.2M", formatMessageTokens(1_234_567L))
    }

    @Test
    fun elapsedIsCompactNumber() {
        assertNull(formatMessageElapsed(null))
        assertNull(formatMessageElapsed(0L))
        assertNull(formatMessageElapsed(99L))
        assertEquals("0.1s", formatMessageElapsed(120L))
        assertEquals("0.5s", formatMessageElapsed(500L))
        assertEquals("1s", formatMessageElapsed(1_000L))
        assertEquals("1.2s", formatMessageElapsed(1_200L))
        assertEquals("1.5s", formatMessageElapsed(1_500L))
        assertEquals("12s", formatMessageElapsed(12_000L))
        assertEquals("1:00", formatMessageElapsed(60_000L))
        assertEquals("1:05", formatMessageElapsed(65_000L))
    }
}