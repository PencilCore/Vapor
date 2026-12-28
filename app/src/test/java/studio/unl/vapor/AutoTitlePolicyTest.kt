// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.chat.ATTACHMENT_KIND_IMAGE
import studio.unl.vapor.chat.ChatAttachment

class AutoTitlePolicyTest {
    @Test
    fun textFirstMessageMatchesDefaultTitle() {
        val item = ChatItem(id = 1, role = "user", text = "帮我看下这段 Kotlin 代码为什么编译不过")
        val title = defaultConversationTitle(item.text)
        assertTrue(isTitleStillDefaultForFirstUser(item, title))
        assertFalse(isTitleStillDefaultForFirstUser(item, "用户自己改的标题"))
    }

    @Test
    fun imageOnlyFirstMessageMatchesAttachmentBasedDefaultTitle() {
        val item = ChatItem(
            id = 1,
            role = "user",
            text = "",
            attachments = listOf(ChatAttachment(id = "a1", kind = ATTACHMENT_KIND_IMAGE, name = "1000060499.jpg")),
        )
        // 只发图时建会话用首个附件名当默认标题；旧逻辑按空文字算出「新对话」去比较，永远对不上 → 永远不自动总结。
        assertTrue(isTitleStillDefaultForFirstUser(item, "1000060499.jpg"))
        assertFalse(isTitleStillDefaultForFirstUser(item, "新对话"))
        assertFalse(isTitleStillDefaultForFirstUser(item, "已经总结过的标题"))
    }

    @Test
    fun personaGreetingConversationMatchesPersonaNameAsDefaultTitle() {
        val item = ChatItem(id = 1, role = "user", text = "今天吃什么")
        // 带开场白的人格建会话时标题取人格名（不是首条用户消息）：仍要认作默认标题，才能被自动总结覆盖。
        assertTrue(isTitleStillDefaultForFirstUser(item, "小春", greetingDefaultTitle = "小春"))
        assertFalse(isTitleStillDefaultForFirstUser(item, "用户自己改的标题", greetingDefaultTitle = "小春"))
        // 没有开场白的会话不把人格名当默认标题。
        assertFalse(isTitleStillDefaultForFirstUser(item, "小春"))
    }

    @Test
    fun defaultTitleKeepsFullFirstLineWithoutEllipsis() {
        val long = "一".repeat(40)
        val title = defaultConversationTitle(long)
        // 默认标题不再截断、不补省略号：完整首行原样展示（过长由主界面跑马灯滚动）。
        assertEquals(long, title)
        assertFalse(title.endsWith("…"))
        val item = ChatItem(id = 2, role = "user", text = long)
        assertTrue(isTitleStillDefaultForFirstUser(item, title))
        // 旧版截断标题（前 20 字 + …）仍识别为默认标题，历史会话能继续自动总结。
        val legacy = "一".repeat(20) + "…"
        assertTrue(isTitleStillDefaultForFirstUser(item, legacy))
        // 正文加载后能把旧版截断标题还原成完整标题；用户自己改的标题不动。
        assertEquals(long, upgradeLegacyDefaultTitle(listOf(item), legacy))
        assertEquals(null, upgradeLegacyDefaultTitle(listOf(item), "用户改的标题…"))
    }
}