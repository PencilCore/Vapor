// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.AssistantRound
import studio.unl.vapor.ChatItem
import studio.unl.vapor.Conversation
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.ToolStep

class ConversationExportTest {

    private fun sampleConversation(): Conversation {
        val tool = ToolStep(
            callId = "call-1",
            toolName = "terminal",
            argumentsSummary = "ls -la",
            command = "ls -la",
            resultSummary = "total 4\ndrwxr-xr-x",
            status = ToolStatus.Success,
            durationMs = 1200,
            startedAt = 1000,
            leadThinking = "先看看目录",
        )
        val user = ChatItem(id = 1, role = "user", text = "帮我看看目录", parentId = null)
        val assistant = ChatItem(
            id = 2,
            role = "assistant",
            text = "目录里有这些文件",
            thinking = "先看看目录\n再总结",
            rounds = listOf(
                AssistantRound(
                    text = "我先查一下。",
                    thinking = "先看看目录",
                    callIds = listOf("call-1"),
                ),
                AssistantRound(
                    text = "目录里有这些文件",
                    thinking = "再总结",
                    callIds = emptyList(),
                ),
            ),
            tools = listOf(tool),
            parentId = 1,
        )
        val notice = ChatItem(
            id = 3,
            role = "notice",
            text = "",
            notice = ChatNotice(kind = studio.unl.vapor.chat.NoticeKind.Stopped),
            parentId = 2,
        )
        val abandonedSibling = ChatItem(id = 4, role = "user", text = "另一条分支", parentId = 3)
        return Conversation(
            id = "conv-1",
            title = "目录_查看/测试",
            items = listOf(user, assistant, notice, abandonedSibling),
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_100_000L,
            activeLeafId = 3,
        )
    }

    @Test
    fun markdownContainsTextThinkingToolsAndSkipsOtherBranch() {
        val md = exportConversationMarkdown(sampleConversation(), exportedAt = 1_700_000_200_000L)
        assertTrue(md.startsWith("# 目录_查看/测试"))
        assertTrue(md.contains("## 用户"))
        assertTrue(md.contains("帮我看看目录"))
        assertTrue(md.contains("## 助手"))
        assertTrue(md.contains("我先查一下。"))
        assertTrue(md.contains("目录里有这些文件"))
        assertTrue(md.contains("<summary>思考过程</summary>"))
        assertTrue(md.contains("先看看目录"))
        assertTrue(md.contains("再总结"))
        assertTrue(md.contains("**工具调用** `terminal` · 完成 · 1.2 秒"))
        assertTrue(md.contains("ls -la"))
        assertTrue(md.contains("total 4"))
        assertTrue(md.contains("> 系统通知：已停止生成"))
        assertFalse(md.contains("另一条分支"))
    }

    @Test
    fun plainTextExportIsCleanAndCopyable() {
        val text = exportConversationPlainText(sampleConversation(), exportedAt = 1_700_000_200_000L)
        assertTrue(text.startsWith("目录_查看/测试\n"))
        assertTrue(text.contains("导出时间："))
        assertTrue(text.contains("消息数：3"))
        assertTrue(text.contains("【用户】\n帮我看看目录"))
        assertTrue(text.contains("【助手】"))
        assertTrue(text.contains("〔思考过程〕\n先看看目录"))
        assertTrue(text.contains("我先查一下。"))
        assertTrue(text.contains("目录里有这些文件"))
        assertTrue(text.contains("〔工具调用〕terminal · 完成 · 1.2 秒"))
        assertTrue(text.contains("  参数：ls -la"))
        assertTrue(text.contains("  结果：total 4\n    drwxr-xr-x"))
        assertTrue(text.contains("【系统通知：已停止生成】"))
        assertFalse(text.contains("另一条分支"))
        assertFalse(text.contains("<details>"))
        assertFalse(text.contains("## "))
        assertFalse(text.contains("**工具调用**"))
        assertEquals(text.trimEnd() + "\n", renderConversationExport(sampleConversation(), ConversationExportFormat.Text, 1_700_000_200_000L))
    }

    @Test
    fun jsonExportCarriesStructuredFields() {
        val raw = exportConversationJson(sampleConversation(), exportedAt = 1_700_000_200_000L)
        val root = Json.parseToJsonElement(raw).jsonObject
        assertEquals("vapor-conversation", root["format"]!!.jsonPrimitive.content)
        assertEquals(1_700_000_200_000L, root["exportedAt"]!!.jsonPrimitive.content.toLong())
        val conv = root["conversation"]!!.jsonObject
        assertEquals("目录_查看/测试", conv["title"]!!.jsonPrimitive.content)
        val messages = conv["messages"]!!.jsonArray
        assertEquals(3, messages.size)
        val assistant = messages[1].jsonObject
        assertEquals("assistant", assistant["role"]!!.jsonPrimitive.content)
        val rounds = assistant["rounds"]!!.jsonArray
        assertEquals(2, rounds.size)
        assertEquals("先看看目录", rounds[0].jsonObject["thinking"]!!.jsonPrimitive.content)
        val tools = assistant["tools"]!!.jsonArray
        assertEquals(1, tools.size)
        val tool = tools[0].jsonObject
        assertEquals("terminal", tool["toolName"]!!.jsonPrimitive.content)
        assertEquals("Success", tool["status"]!!.jsonPrimitive.content)
        assertEquals(1200L, tool["durationMs"]!!.jsonPrimitive.content.toLong())
        val notice = messages[2].jsonObject
        assertEquals("Stopped", (notice["notice"] as JsonObject)["kind"]!!.jsonPrimitive.content)
    }

    @Test
    fun exportFileNameIsSanitizedAndTimestamped() {
        val name = conversationExportFileName(
            title = "  我的/对话: 测试?*  ",
            exportedAt = 0L,
            format = ConversationExportFormat.Markdown,
        )
        assertTrue(name.endsWith(".md"))
        assertFalse(name.contains("/"))
        assertFalse(name.contains(":"))
        assertFalse(name.contains("?"))
        assertFalse(name.contains("*"))
        assertTrue(name.startsWith("我的_对话_测试"))
        assertEquals("对话", sanitizeExportTitle("   "))
        assertEquals("a".repeat(40), sanitizeExportTitle("a".repeat(80)))
        assertTrue(conversationExportFileName("x", 0L, ConversationExportFormat.Json).endsWith(".json"))
        assertTrue(conversationExportFileName("x", 0L, ConversationExportFormat.Text).endsWith(".txt"))
    }
}