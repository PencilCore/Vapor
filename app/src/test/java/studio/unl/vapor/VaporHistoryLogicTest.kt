// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.chat.ChatAttachment
import studio.unl.vapor.chat.NoticeKind
import studio.unl.vapor.chat.ChatNotice
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.ToolStep

class VaporHistoryLogicTest {

    private fun conv(items: List<ChatItem>, id: String = "conv-1", title: String = "测试会话") =
        Conversation(id = id, title = title, items = items, updatedAt = 1_700_000_000_000L)

    private fun item(id: Long, role: String, text: String) = ChatItem(id = id, role = role, text = text)

    @Test
    fun historyRoleNormalizerAcceptsAliasesAndRejectsUnknown() {
        assertEquals(HISTORY_ROLE_ALL, normalizeHistoryRole(null))
        assertEquals(HISTORY_ROLE_ALL, normalizeHistoryRole("全部"))
        assertEquals("user", normalizeHistoryRole("用户"))
        assertEquals("assistant", normalizeHistoryRole("AI"))
        assertNull(normalizeHistoryRole("system"))

        assertEquals("用户", historyRoleLabel("user"))
        assertEquals("助手", historyRoleLabel("assistant"))
        assertEquals("系统通知", historyRoleLabel("notice"))
    }

    @Test
    fun logPageReturnsLatestWindowAndKeepsOriginalIndices() {
        val items = listOf(
            item(1, "user", "第一条"),
            item(2, "assistant", "第二条"),
            item(3, "user", "第三条"),
            item(4, "assistant", "第四条"),
            item(5, "user", "第五条"),
        )
        val page = selectConversationLogPage(items, HISTORY_ROLE_ALL, limit = 2, offset = 0)
        assertEquals(5, page.total)
        assertEquals(3, page.windowStart)
        assertEquals(5, page.windowEnd)
        assertEquals(listOf(3, 4), page.entries.map { it.index })
        assertEquals(listOf("第四条", "第五条"), page.entries.map { it.item.text })

        val older = selectConversationLogPage(items, HISTORY_ROLE_ALL, limit = 2, offset = 2)
        assertEquals(listOf(1, 2), older.entries.map { it.index })
    }

    @Test
    fun logPageFiltersByRoleBeforePaging() {
        val items = listOf(
            item(1, "user", "问一"),
            item(2, "assistant", "答一"),
            item(3, "user", "问二"),
            item(4, "assistant", "答二"),
        )
        val page = selectConversationLogPage(items, "user", limit = 1, offset = 0)
        assertEquals(2, page.total)
        assertEquals(listOf(2), page.entries.map { it.index })
        assertEquals("问二", page.entries.single().item.text)
    }

    @Test
    fun logPageOffsetBeyondOldestReturnsEmptyWithoutCrashing() {
        val page = selectConversationLogPage(listOf(item(1, "user", "hi")), HISTORY_ROLE_ALL, limit = 10, offset = 5)
        assertEquals(0, page.entries.size)
        assertEquals(1, page.total)
    }

    @Test
    fun formattedLogIncludesBodiesToolsAttachmentAndPagingHint() {
        val tool = ToolStep(
            callId = "c1",
            toolName = "web_search",
            argumentsSummary = "query=循环输出",
            status = ToolStatus.Success,
            resultSummary = "ok",
        )
        val attachment = ChatAttachment(id = "a1", kind = "file", name = "notes.txt")
        val items = listOf(
            item(1, "user", "帮我看看为什么循环输出"),
            ChatItem(id = 2, role = "assistant", text = "因为之前上下文被压缩了", tools = listOf(tool)),
            ChatItem(id = 3, role = "notice", text = "", notice = ChatNotice(kind = NoticeKind.Stopped)),
            ChatItem(id = 4, role = "user", text = "最后一条", attachments = listOf(attachment)),
        )
        val page = selectConversationLogPage(items, HISTORY_ROLE_ALL, limit = 3, offset = 0)
        val text = formatConversationLog(conv(items), page, includeThinking = false, includeTools = true)

        assertTrue(text.contains("会话「测试会话」"))
        assertTrue(text.contains("[2] 助手"))
        assertTrue(text.contains("因为之前上下文被压缩了"))
        assertTrue(text.contains("web_search"))
        assertTrue(text.contains("完成"))
        assertTrue(text.contains("[3] 系统通知：已停止生成"))
        assertTrue(text.contains("[附件] notes.txt"))
        assertTrue(text.contains("offset=3"))
        assertFalse(text.contains("[1] 用户"))
    }

    @Test
    fun formattedLogClipsLongMessagesAndMarksTruncation() {
        val long = "甲".repeat(500)
        val items = listOf(item(1, "assistant", long))
        val page = selectConversationLogPage(items, HISTORY_ROLE_ALL, limit = 10, offset = 0)
        val text = formatConversationLog(conv(items), page, includeThinking = false, includeTools = false, maxChars = 200)
        assertTrue(text.contains("已截断"))
        assertTrue(text.contains("原文共 500 字"))
        assertFalse(text.contains("甲".repeat(201)))
    }

    @Test
    fun searchMatchesTitlesAndMessageTextIgnoringCase() {
        val c1 = conv(
            listOf(
                item(1, "user", "帮我整理历史绘画"),
                item(2, "assistant", "好的，已经整理完 51 个会话"),
            ),
            id = "conv-1",
            title = "整理 历史 绘画",
        )
        val c2 = conv(
            listOf(item(3, "assistant", "the LOOP output happened again")),
            id = "conv-2",
            title = "别的对话",
        )
        val hits = searchConversationHistory(listOf(c1, c2), "loop")
        assertEquals(1, hits.size)
        assertEquals("conv-2", hits.single().conversationId)
        assertEquals(0, hits.single().itemIndex)
        assertEquals("assistant", hits.single().role)
        assertTrue(hits.single().snippet.contains("LOOP"))

        val titleHits = searchConversationHistory(listOf(c1, c2), "绘画")
        assertTrue(titleHits.any { it.conversationId == "conv-1" && it.itemIndex == -1 })
        assertTrue(titleHits.any { it.conversationId == "conv-1" && it.itemIndex == 0 })
    }

    @Test
    fun searchRespectsRoleFilterAndLimit() {
        val c = conv(
            listOf(
                item(1, "user", "关键词 一"),
                item(2, "assistant", "关键词 二"),
                item(3, "user", "关键词 三"),
            ),
        )
        val users = searchConversationHistory(listOf(c), "关键词", roleFilter = "user", limit = 10)
        assertEquals(listOf(0, 2), users.map { it.itemIndex })

        val limited = searchConversationHistory(listOf(c), "关键词", limit = 1)
        assertEquals(1, limited.size)
    }

    @Test
    fun messageContentHitBuildsSnippetAndRejectsMisses() {
        assertNull(messageContentHitFor("conv-1", 0, "user", "完全无关的内容", "关键词"))
        assertNull(messageContentHitFor("conv-1", 0, "user", "关键词", ""))

        val hit = messageContentHitFor("conv-1", 2, "assistant", "前面一段话，关键词出现在这里，后面还有内容", "关键词")
        assertEquals("conv-1", hit?.conversationId)
        assertEquals(2, hit?.ordinal)
        assertEquals("assistant", hit?.role)
        assertTrue(hit?.snippet.orEmpty().contains("关键词"))

        val longHit = messageContentHitFor("conv-2", 0, "user", "甲".repeat(200) + "Needle" + "乙".repeat(200), "needle")
        assertTrue(longHit?.snippet.orEmpty().startsWith("…"))
        assertTrue(longHit?.snippet.orEmpty().endsWith("…"))
        assertTrue(longHit?.snippet.orEmpty().contains("Needle"))
    }

    @Test
    fun highlightMatchRangesFindsAllCaseInsensitiveOccurrences() {
        assertEquals(listOf(0 until 4, 9 until 13), highlightMatchRanges("Loop abc LOOP", "loop"))
        assertTrue(highlightMatchRanges("abc", "").isEmpty())
        assertTrue(highlightMatchRanges("abc", "zzz").isEmpty())
    }
}