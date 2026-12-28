// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.data.TranscriptCodec
import org.junit.Assert.assertEquals
import org.junit.Test
import studio.unl.vapor.ChatItem

class TurnHistoryTest {

    private fun user(id: Long, text: String) = ChatItem(id, "user", text, prompt = text)
    private fun assistant(id: Long, text: String = "reply") = ChatItem(id, "assistant", text)
    private fun notice(id: Long) = ChatItem(id, "notice", "", notice = ChatNotice(kind = NoticeKind.Stopped))
    private fun sys() = SystemMessage("system prompt")
    private fun u(text: String) = UserMessage.ofText(text)
    private fun a(text: String = "reply") = AssistantMessage.empty("api", "provider", "model")

    @Test
    fun anchorIndexFindsOwningUserMessage() {
        val items = listOf(
            user(1, "q1"),
            assistant(2),
            notice(3),
            user(4, "q2"),
            assistant(5),
        )
        assertEquals(0, TurnHistory.anchorIndex(items, 1))
        assertEquals(0, TurnHistory.anchorIndex(items, 2))
        assertEquals(0, TurnHistory.anchorIndex(items, 3))
        assertEquals(3, TurnHistory.anchorIndex(items, 4))
        assertEquals(3, TurnHistory.anchorIndex(items, 5))
        assertEquals(-1, TurnHistory.anchorIndex(items, 99))
    }

    @Test
    fun laterTurnCountCountsSubsequentUserTurns() {
        val items = listOf(
            user(1, "q1"),
            assistant(2),
            user(3, "q2"),
            assistant(4),
            user(5, "q3"),
            assistant(6),
        )
        assertEquals(2, TurnHistory.laterTurnCount(items, 2))
        assertEquals(1, TurnHistory.laterTurnCount(items, 4))
        assertEquals(0, TurnHistory.laterTurnCount(items, 6))
        assertEquals(0, TurnHistory.laterTurnCount(items, 99))
    }

    @Test
    fun transcriptUserIndexLocatesEachTurn() {
        val transcript = listOf<AgentMessage>(sys(), u("q1"), a(), u("q2"), a(), u("q3"), a())
        val prompts = listOf("q1", "q2", "q3")
        assertEquals(5, TurnHistory.transcriptUserIndex(transcript, prompts, 2))
        assertEquals(3, TurnHistory.transcriptUserIndex(transcript, prompts, 1))
        assertEquals(1, TurnHistory.transcriptUserIndex(transcript, prompts, 0))
    }

    @Test
    fun transcriptUserIndexHandlesDuplicatePrompts() {
        val transcript = listOf<AgentMessage>(sys(), u("same"), a(), u("same"), a())
        val prompts = listOf("same", "same")
        assertEquals(3, TurnHistory.transcriptUserIndex(transcript, prompts, 1))
        assertEquals(1, TurnHistory.transcriptUserIndex(transcript, prompts, 0))
    }

    @Test
    fun transcriptUserIndexSkipsContinuationPrompts() {
        val transcript = listOf<AgentMessage>(
            sys(),
            u("q1"),
            a(),
            u(CONTINUE_INSTRUCTION),
            a(),
            u("q2"),
            a(),
        )
        val prompts = listOf("q1", "q2")
        assertEquals(5, TurnHistory.transcriptUserIndex(transcript, prompts, 1))
        assertEquals(1, TurnHistory.transcriptUserIndex(transcript, prompts, 0))
    }

    @Test
    fun transcriptUserIndexReturnsMinusOneWhenAnchorCompactedAway() {
        // q1 已被压缩成摘要，转录里只剩摘要系统和后面的轮次
        val transcript = listOf<AgentMessage>(sys(), u("q2"), a())
        val prompts = listOf("q1", "q2")
        assertEquals(-1, TurnHistory.transcriptUserIndex(transcript, prompts, 0))
        assertEquals(1, TurnHistory.transcriptUserIndex(transcript, prompts, 1))
    }

    @Test
    fun transcriptUserIndexToleratesMissingLaterTurn() {
        // q2 还没进入转录（或已被异常丢弃）：仍应找到 q1
        val transcript = listOf<AgentMessage>(sys(), u("q1"), a())
        val prompts = listOf("q1", "q2")
        assertEquals(1, TurnHistory.transcriptUserIndex(transcript, prompts, 0))
    }

    @Test
    fun transcriptUserIndexToleratesOmittedImagePlaceholders() {
        // 图片附件直接随消息发送后，转录存档恢复时图片块会变成「（历史图片已省略）」文本；提示词原文不变，仍要能匹配。
        val placeholder = TranscriptCodec.OMITTED_IMAGE_TEXT
        val transcript = listOf<AgentMessage>(
            sys(),
            u("看这张图" + placeholder + placeholder),
            a(),
            u("q2"),
            a(),
        )
        val prompts = listOf("看这张图", "q2")
        assertEquals(1, TurnHistory.transcriptUserIndex(transcript, prompts, 0))
        assertEquals(3, TurnHistory.transcriptUserIndex(transcript, prompts, 1))
    }

    @Test
    fun transcriptUserIndexRejectsInvalidOrdinal() {
        val transcript = listOf<AgentMessage>(sys(), u("q1"), a())
        assertEquals(-1, TurnHistory.transcriptUserIndex(transcript, listOf("q1"), -1))
        assertEquals(-1, TurnHistory.transcriptUserIndex(transcript, listOf("q1"), 1))
    }
}