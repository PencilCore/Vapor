// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationTagsTest {
    @Test
    fun normalizeNameCleansSeparatorsAndPrefix() {
        assertEquals("小帮手", ConversationTags.normalizeName("  小帮手  "))
        assertEquals("工作", ConversationTags.normalizeName("#工作"))
        assertEquals("工作 学习", ConversationTags.normalizeName("工作,学习"))
        assertEquals("工作 学习", ConversationTags.normalizeName("工作，学习；"))
        assertEquals("a b", ConversationTags.normalizeName("a\n\tb"))
        assertNull(ConversationTags.normalizeName("   "))
        assertNull(ConversationTags.normalizeName("##"))
        assertEquals(
            ConversationTags.MAX_NAME_LENGTH,
            ConversationTags.normalizeName("x".repeat(100))!!.length,
        )
    }

    @Test
    fun normalizeDedupesPreservingOrder() {
        assertEquals(
            listOf("小帮手", "工作"),
            ConversationTags.normalize(listOf("小帮手", " 小帮手 ", "#工作", "小帮手")),
        )
        assertEquals(
            ConversationTags.MAX_PER_CONVERSATION,
            ConversationTags.normalize((1..100).map { "tag$it" }).size,
        )
    }

    @Test
    fun encodeParseRoundTrip() {
        assertNull(ConversationTags.encode(emptyList()))
        assertNull(ConversationTags.encode(listOf(" ", "#")))
        val encoded = ConversationTags.encode(listOf("小帮手", "工作", "小帮手"))
        assertEquals("小帮手,工作", encoded)
        assertEquals(listOf("小帮手", "工作"), ConversationTags.parse(encoded))
        assertEquals(emptyList<String>(), ConversationTags.parse(null))
        assertEquals(emptyList<String>(), ConversationTags.parse(" , , "))
    }

    @Test
    fun storeRoundTripsConversationTags() = runBlocking {
        val dao = InMemoryTagDao()
        val store = VaporStore(dao)
        val base = ConversationRecord(
            id = "c1",
            title = "测试",
            items = listOf(MessageRecord(id = 1L, role = "user", text = "hi")),
            createdAt = 1L,
            updatedAt = 1L,
        )
        store.saveConversation(base.copy(tags = listOf("小帮手", "工作", "工作")))
        val loaded = store.loadConversations().first { it.id == "c1" }
        assertEquals(listOf("小帮手", "工作"), loaded.tags)

        store.saveConversation(loaded.copy(tags = emptyList()))
        assertEquals(emptyList<String>(), store.loadConversations().first { it.id == "c1" }.tags)
    }
}

/** 只测会话标签存取的最小内存 DAO。 */
private class InMemoryTagDao : VaporDao() {
    private val conversationRows = LinkedHashMap<String, ConversationEntity>()
    private val messageRows = mutableListOf<MessageEntity>()

    override suspend fun conversations(): List<ConversationEntity> = conversationRows.values.toList()
    override suspend fun allMessages(): List<MessageEntity> = messageRows.toList()
    override suspend fun messages(conversationId: String): List<MessageEntity> =
        messageRows.filter { it.conversationId == conversationId }

    override suspend fun recentMessageRows(): List<MessagePreviewRow> =
        messageRows.groupBy { it.conversationId }
            .flatMap { (convId, rows) ->
                val sorted = rows.sortedBy { it.ordinal }
                val maxOrdinal = sorted.lastOrNull()?.ordinal ?: return@flatMap emptyList()
                sorted.filter { it.ordinal >= maxOrdinal - 1 }
                    .map { MessagePreviewRow(convId, it.ordinal, it.payloadJson.take(1024)) }
            }

    override suspend fun messageCounts(): List<ConversationMessageCount> =
        messageRows.groupBy { it.conversationId }.map { (id, rows) -> ConversationMessageCount(id, rows.size) }

    override suspend fun rowsContainingText(query: String, limit: Int): List<MessagePreviewRow> =
        messageRows.filter { it.payloadJson.contains(query, ignoreCase = true) }
            .take(limit)
            .map { MessagePreviewRow(it.conversationId, it.ordinal, it.payloadJson) }

    override suspend fun conversationIdsWithActiveMarkers(): List<String> =
        messageRows
            .filter { it.payloadJson.contains("\"pending\":true") || it.payloadJson.contains("\"status\":\"Running\"") }
            .map { it.conversationId }
            .distinct()

    override suspend fun attachmentPayloads(): List<String> =
        messageRows
            .filter { it.payloadJson.contains("\"attachments\"") || it.payloadJson.contains("\"images\"") }
            .map { it.payloadJson }

    override suspend fun upsertConversation(conversation: ConversationEntity) {
        conversationRows[conversation.id] = conversation
    }

    override suspend fun clearMessages(conversationId: String) {
        messageRows.removeAll { it.conversationId == conversationId }
    }

    override suspend fun insertMessages(messages: List<MessageEntity>) {
        messageRows += messages
    }

    override suspend fun messagePayloads(conversationId: String): List<MessageOrdinalPayload> =
        messageRows.filter { it.conversationId == conversationId }
            .map { MessageOrdinalPayload(it.ordinal, it.payloadJson) }

    override suspend fun deleteMessagesFrom(conversationId: String, fromOrdinal: Int) {
        messageRows.removeAll { it.conversationId == conversationId && it.ordinal >= fromOrdinal }
    }

    override suspend fun updateMessagePayload(conversationId: String, ordinal: Int, payloadJson: String) {
        val index = messageRows.indexOfFirst { it.conversationId == conversationId && it.ordinal == ordinal }
        if (index >= 0) messageRows[index] = messageRows[index].copy(payloadJson = payloadJson)
    }

    override suspend fun deleteRunsForConversation(conversationId: String) = Unit

    override suspend fun deleteConversation(conversationId: String) {
        conversationRows.remove(conversationId)
    }

    override suspend fun deleteCheckpoint(conversationId: String) = Unit
    override suspend fun folders(): List<FolderEntity> = emptyList()
    override suspend fun folder(folderId: String): FolderEntity? = null
    override suspend fun upsertFolder(folder: FolderEntity) = Unit
    override suspend fun renameFolder(folderId: String, name: String, updatedAt: Long) = Unit
    override suspend fun updateConversationFolder(conversationId: String, folderId: String?) = Unit
    override suspend fun conversationsInFolder(folderId: String): List<ConversationEntity> = emptyList()
    override suspend fun moveConversationsToRoot(folderId: String) = Unit
    override suspend fun deleteFolder(folderId: String) = Unit
    override suspend fun deleteAllProjects() = Unit
    override suspend fun projects(): List<ProjectEntity> = emptyList()
    override suspend fun project(projectId: String): ProjectEntity? = null
    override suspend fun upsertProject(project: ProjectEntity) = Unit
    override suspend fun updateConversationProject(conversationId: String, projectId: String?) = Unit
    override suspend fun conversationsInProject(projectId: String): List<ConversationEntity> = emptyList()
    override suspend fun clearConversationsFromProject(projectId: String) = Unit
    override suspend fun deleteProject(projectId: String) = Unit
    override suspend fun memories(): List<MemoryEntity> = emptyList()
    override suspend fun memory(id: String): MemoryEntity? = null
    override suspend fun upsertMemory(memory: MemoryEntity) = Unit
    override suspend fun trashedMemories(): List<MemoryEntity> = emptyList()
    override suspend fun markMemoryTrashed(id: String, trashedAt: Long?) = Unit
    override suspend fun deleteMemory(id: String) = Unit
    override suspend fun deleteAllMemories() = Unit
    override suspend fun flashCaptures(): List<FlashCaptureEntity> = emptyList()
    override suspend fun trashedFlashCaptures(): List<FlashCaptureEntity> = emptyList()
    override suspend fun flashCapture(id: String): FlashCaptureEntity? = null
    override suspend fun upsertFlashCapture(flash: FlashCaptureEntity) = Unit
    override suspend fun deleteFlashCapture(id: String) = Unit
    override suspend fun deleteAllFlashCaptures() = Unit
    override suspend fun experiences(): List<ExperienceEntity> = emptyList()
    override suspend fun experience(id: String): ExperienceEntity? = null
    override suspend fun upsertExperience(experience: ExperienceEntity) = Unit
    override suspend fun deleteExperience(id: String) = Unit
    override suspend fun deleteAllExperiences() = Unit
    override suspend fun deleteAllRunCheckpoints() = Unit
    override suspend fun deleteAllRuns() = Unit
    override suspend fun deleteAllConversations() = Unit
    override suspend fun deleteAllFolders() = Unit
    override suspend fun deleteAllUsageRecords() = Unit
    override suspend fun insertRun(run: RunEntity) = Unit
    override suspend fun finishRun(runId: String, status: String, endedAt: Long) = Unit
    override suspend fun runningRuns(): List<RunEntity> = emptyList()
    override suspend fun upsertCheckpoint(checkpoint: RunCheckpointEntity) = Unit
    override suspend fun checkpoint(conversationId: String): RunCheckpointEntity? = null
    override suspend fun allCheckpoints(): List<RunCheckpointEntity> = emptyList()
    override suspend fun usageRecords(): List<UsageRecordEntity> = emptyList()
    override suspend fun insertUsageRecords(records: List<UsageRecordEntity>) = Unit
    override suspend fun checkpointSizes(): List<CheckpointSize> = emptyList()
    override suspend fun checkpointChunk(conversationId: String, start: Int, length: Int): String? = null
}