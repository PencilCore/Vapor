// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.ChatItem
import studio.unl.vapor.StreamPhase

class AssistantStreamSignalsTest {
    private fun assistant(
        text: String = "",
        thinking: String = "",
        pending: Boolean = true,
        phase: StreamPhase? = null,
    ) = ChatItem(
        id = 1L,
        role = "assistant",
        text = text,
        thinking = thinking,
        pending = pending,
        streamPhase = phase,
    )

    @Test
    fun waitingAfterEarlierTextIsNotReportedAsAnswering() {
        // 多轮工具循环里上一轮已经写过正文，新一轮还在等待模型 / 准备请求：
        // 不能因为整条气泡累计正文非空就一直显示「正在撰写回答…」。
        val item = assistant(text = "我先查一下资料。", phase = StreamPhase.Waiting)
        val signals = assistantStreamSignals(item, runningTool = false)
        assertFalse(signals.answering)
        assertFalse(signals.thinkingStreaming)
    }

    @Test
    fun thinkingAfterEarlierTextIsReportedAsThinkingOnly() {
        val item = assistant(text = "我先查一下资料。", thinking = "下一步要看搜索结果", phase = StreamPhase.Thinking)
        val signals = assistantStreamSignals(item, runningTool = false)
        assertFalse(signals.answering)
        assertTrue(signals.thinkingStreaming)
    }

    @Test
    fun answeringOnlyWhileTextIsActivelyStreaming() {
        val item = assistant(text = "完整回答正在输出", phase = StreamPhase.Answering)
        val signals = assistantStreamSignals(item, runningTool = false)
        assertTrue(signals.answering)
        assertFalse(signals.thinkingStreaming)
    }

    @Test
    fun runningToolSuppressesBothTextAndThinkingSignals() {
        val answering = assistant(text = "输出中", phase = StreamPhase.Answering)
        val thinking = assistant(thinking = "思考中", phase = StreamPhase.Thinking)
        assertFalse(assistantStreamSignals(answering, runningTool = true).answering)
        assertFalse(assistantStreamSignals(thinking, runningTool = true).thinkingStreaming)
    }

    @Test
    fun continueWithExistingTextStartsInWaitingPhase() {
        // 继续：复用旧气泡后旧正文立刻还在，但阶段先标 Waiting，收到新输出前不显示「正在撰写回答」。
        val item = assistant(text = "上次写到一半的正文", phase = StreamPhase.Waiting)
        assertFalse(assistantStreamSignals(item, runningTool = false).answering)
    }

    @Test
    fun finishedRunNeverReportsLiveSignals() {
        val done = assistant(text = "回答完成", thinking = "想完了", pending = false, phase = null)
        val signals = assistantStreamSignals(done, runningTool = false)
        assertFalse(signals.answering)
        assertFalse(signals.thinkingStreaming)
    }

    @Test
    fun legacyItemsWithoutPhaseFallBackToCumulativeText() {
        val withText = assistant(text = "已有正文", phase = null)
        assertTrue(assistantStreamSignals(withText, runningTool = false).answering)

        val blank = assistant(text = "", phase = null)
        val blankSignals = assistantStreamSignals(blank, runningTool = false)
        assertFalse(blankSignals.answering)
        assertTrue(blankSignals.thinkingStreaming)
    }
}