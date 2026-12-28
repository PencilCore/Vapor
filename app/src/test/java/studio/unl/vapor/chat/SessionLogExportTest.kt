// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.AssistantRound
import studio.unl.vapor.ChatItem
import studio.unl.vapor.Conversation
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.ToolStep

class SessionLogExportTest {
    @Test
    fun renderSessionLogIncludesDiagnosticsAndRedactsSecrets() {
        val secret = listOf("sk", "1234567890abcdefghijklmnopqrstuv").joinToString("-")
        val tool = ToolStep(
            callId = "call-1",
            toolName = "terminal",
            argumentsSummary = """{"command":"echo hi"}""",
            command = "echo hi",
            resultSummary = "hi",
            status = ToolStatus.Failed,
            durationMs = 1500,
            startedAt = 1_700_000_000_000,
        )
        val notice = ChatNotice(
            kind = NoticeKind.RuntimeFailed,
            detail = "HTTP 429 $secret",
            failureCode = "HTTP 429",
            attempt = 1,
            maxAttempts = 3,
        )
        val conversation = Conversation(
            id = "conv-1",
            title = "排查 $secret",
            items = listOf(
                ChatItem(id = 1, role = "user", text = "请帮我看看"),
                ChatItem(
                    id = 2,
                    role = "assistant",
                    text = "完成了",
                    thinking = "先检查环境",
                    rounds = listOf(
                        AssistantRound(text = "完成了", thinking = "先检查环境", callIds = listOf("call-1")),
                    ),
                    tools = listOf(tool),
                    elapsedMs = 2500,
                    tokens = 1234,
                    parentId = 1,
                ),
                ChatItem(id = 3, role = "notice", text = "", notice = notice, parentId = 2),
            ),
            updatedAt = 1_700_000_100_000,
            createdAt = 1_700_000_000_000,
        )

        val log = renderSessionLog(conversation, exportedAt = 1_700_000_200_000)

        assertTrue(log.contains("Vapor 会话日志"))
        assertTrue(log.contains("排查"))
        assertFalse(log.contains(secret))
        assertTrue(log.contains("terminal"))
        assertTrue(log.contains("失败"))
        assertTrue(log.contains("1.5 秒"))
        assertTrue(log.contains("Token 1234"))
        assertTrue(log.contains("HTTP 429"))
        assertTrue(log.contains("1/3"))
        assertTrue(log.contains("事件记录"))
    }
}