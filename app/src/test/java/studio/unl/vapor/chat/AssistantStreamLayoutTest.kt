// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.StreamPhase

class AssistantStreamLayoutTest {
    @Test
    fun streamingTextWithoutCallsYetIsProvisionalInsideWorkProcess() {
        // 模型还在流式写、还没出现工具调用：可能是阶段正文，也可能是最终回答，先放进工作过程、不算回答正文。
        val layout = assistantStreamLayout(
            roundCount = 1,
            lastText = "我先看一下设置。",
            lastHasCalls = false,
            hasRoundHistory = true,
            hasWork = true,
            pending = true,
            phase = StreamPhase.Answering,
        )
        assertEquals(0, layout.provisionalRoundIndex)
        assertFalse(layout.answerBodyVisible)
    }

    @Test
    fun toolCallArrivingTurnsProvisionalTextIntoStageRound() {
        // 工具调用到了：这一轮确认是阶段正文，不再算「未定性的正文」，不进回答正文、也不触发收起。
        val layout = assistantStreamLayout(
            roundCount = 1,
            lastText = "我先看一下设置。",
            lastHasCalls = true,
            hasRoundHistory = true,
            hasWork = true,
            pending = true,
            phase = StreamPhase.Waiting,
        )
        assertNull(layout.provisionalRoundIndex)
        assertFalse(layout.answerBodyVisible)
    }

    @Test
    fun roundEndingWithoutCallsConfirmsAnswerBody() {
        // 这一轮写完、不带工具调用：确认是最终回答，拿到工作过程之外，「思考时显示」据此收起。
        val layout = assistantStreamLayout(
            roundCount = 2,
            lastText = "已经帮你打开了。",
            lastHasCalls = false,
            hasRoundHistory = true,
            hasWork = true,
            pending = true,
            phase = StreamPhase.Waiting,
        )
        assertNull(layout.provisionalRoundIndex)
        assertTrue(layout.answerBodyVisible)
    }

    @Test
    fun completedAnswerStaysBodyAfterTurnEnds() {
        val layout = assistantStreamLayout(
            roundCount = 2,
            lastText = "已经帮你打开了。",
            lastHasCalls = false,
            hasRoundHistory = true,
            hasWork = true,
            pending = false,
            phase = null,
        )
        assertNull(layout.provisionalRoundIndex)
        assertTrue(layout.answerBodyVisible)
    }

    @Test
    fun chatWithoutWorkProcessKeepsStreamingTextInBody() {
        // 没有思考也没有工具（没有工作过程可容纳）：流式正文照旧直接显示在正文区。
        val layout = assistantStreamLayout(
            roundCount = 1,
            lastText = "你好，有什么可以帮你？",
            lastHasCalls = false,
            hasRoundHistory = true,
            hasWork = false,
            pending = true,
            phase = StreamPhase.Answering,
        )
        assertNull(layout.provisionalRoundIndex)
        assertFalse(layout.answerBodyVisible)
    }

    @Test
    fun thinkingPhaseHasNoProvisionalText() {
        val layout = assistantStreamLayout(
            roundCount = 1,
            lastText = "",
            lastHasCalls = false,
            hasRoundHistory = true,
            hasWork = true,
            pending = true,
            phase = StreamPhase.Thinking,
        )
        assertNull(layout.provisionalRoundIndex)
        assertFalse(layout.answerBodyVisible)
    }

    @Test
    fun legacyMessageWithoutRoundHistoryIsNeverProvisional() {
        val layout = assistantStreamLayout(
            roundCount = 1,
            lastText = "旧消息",
            lastHasCalls = false,
            hasRoundHistory = false,
            hasWork = true,
            pending = false,
            phase = null,
        )
        assertNull(layout.provisionalRoundIndex)
        assertTrue(layout.answerBodyVisible)
    }

    @Test
    fun emptyRoundListHasNothingToShow() {
        val layout = assistantStreamLayout(
            roundCount = 0,
            lastText = "",
            lastHasCalls = false,
            hasRoundHistory = true,
            hasWork = true,
            pending = true,
            phase = StreamPhase.Waiting,
        )
        assertNull(layout.provisionalRoundIndex)
        assertFalse(layout.answerBodyVisible)
    }
}