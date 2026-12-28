// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.Conversation

/** 每会话选择的知识库 id 通过 ChatPersistence 在 UI 模型与 Room 记录之间往返。 */
class KnowledgeConversationPersistenceTest {

    @Test
    fun knowledgeBaseIdsRoundTripThroughRecord() {
        val conversation = Conversation(
            id = "conv-kb",
            title = "带知识库的会话",
            items = emptyList(),
            updatedAt = 1L,
            knowledgeBaseIds = listOf("kb_alpha", "kb_beta"),
        )
        val record = conversation.toRecord { false }
        val restored = record.toUi()

        assertEquals(listOf("kb_alpha", "kb_beta"), restored.knowledgeBaseIds)
    }

    @Test
    fun emptyKnowledgeBaseIdsStayEmpty() {
        val conversation = Conversation(id = "conv-empty", title = "普通会话", items = emptyList(), updatedAt = 1L)
        val restored = conversation.toRecord { false }.toUi()
        assertTrue(restored.knowledgeBaseIds.isEmpty())
    }
}