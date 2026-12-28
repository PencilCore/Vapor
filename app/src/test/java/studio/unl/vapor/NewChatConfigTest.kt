// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 「上次新建会话的配置」的持久化编解码（模式 / 人格 / 知识库 / 项目）。 */
class NewChatConfigTest {

    @Test
    fun roundTripKeepsEverything() {
        val config = NewChatConfig(
            chatOnly = true,
            personaId = "persona-1",
            knowledgeBaseIds = listOf("kb-1", "kb-2"),
            projectId = "project-1",
        )
        assertEquals(config, NewChatConfig.decode(config.encode()))

        val defaults = NewChatConfig()
        assertEquals(defaults, NewChatConfig.decode(defaults.encode()))

        val taskWithProjectOnly = NewChatConfig(chatOnly = false, projectId = "p")
        assertEquals(taskWithProjectOnly, NewChatConfig.decode(taskWithProjectOnly.encode()))
    }

    @Test
    fun encodeNormalizesWhitespaceDuplicatesAndBlankValues() {
        val dirty = NewChatConfig(
            chatOnly = true,
            personaId = "  persona-1  ",
            knowledgeBaseIds = listOf(" kb-1 ", "", "kb-1", "kb-2"),
            projectId = "   ",
        )
        assertEquals(
            NewChatConfig(
                chatOnly = true,
                personaId = "persona-1",
                knowledgeBaseIds = listOf("kb-1", "kb-2"),
                projectId = null,
            ),
            NewChatConfig.decode(dirty.encode()),
        )
    }

    @Test
    fun unknownKeysAreIgnoredForForwardCompatibility() {
        assertEquals(
            NewChatConfig(chatOnly = true, personaId = "p"),
            NewChatConfig.decode("{\"chatOnly\":true,\"personaId\":\"p\",\"futureField\":1}"),
        )
    }

    @Test
    fun malformedOrEmptyIsTreatedAsUnset() {
        assertNull(NewChatConfig.decode(null))
        assertNull(NewChatConfig.decode(""))
        assertNull(NewChatConfig.decode("   "))
        assertNull(NewChatConfig.decode("not json"))
        assertNull(NewChatConfig.decode("{\"chatOnly\":\"yes\"}"))
    }
}