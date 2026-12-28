// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 内存假 DAO：只实现抽象原语，事务方法沿用 VaporDao 的默认实现。 */
private class InMemoryVaporDao : VaporDao() {
    val conversationRows = LinkedHashMap<String, ConversationEntity>()
    val messageRows = mutableListOf<MessageEntity>()
    val folderRows = LinkedHashMap<String, FolderEntity>()
    val projectRows = LinkedHashMap<String, ProjectEntity>()
    val checkpointRows = LinkedHashMap<String, RunCheckpointEntity>()
    val runRows = LinkedHashMap<String, RunEntity>()
    val memoryRows = LinkedHashMap<String, MemoryEntity>()
    val experienceRows = LinkedHashMap<String, ExperienceEntity>()
    val usageRows = LinkedHashMap<String, UsageRecordEntity>()
    val flashRows = LinkedHashMap<String, FlashCaptureEntity>()

    override suspend fun memories(): List<MemoryEntity> =
        memoryRows.values.sortedWith(
            compareByDescending<MemoryEntity> { it.pinned }.thenByDescending { it.createdAt },
        )

    override suspend fun memory(id: String): MemoryEntity? = memoryRows[id]

    override suspend fun upsertMemory(memory: MemoryEntity) {
        memoryRows[memory.id] = memory
    }

    override suspend fun trashedMemories(): List<MemoryEntity> =
        memoryRows.values.filter { it.trashedAt != null }.sortedByDescending { it.trashedAt }

    override suspend fun markMemoryTrashed(id: String, trashedAt: Long?) {
        memoryRows[id]?.let { memoryRows[id] = it.copy(trashedAt = trashedAt) }
    }

    override suspend fun deleteMemory(id: String) {
        memoryRows.remove(id)
    }

    override suspend fun deleteAllMemories() {
        memoryRows.clear()
    }

    override suspend fun flashCaptures(): List<FlashCaptureEntity> =
        flashRows.values.filter { it.trashedAt == null }.sortedByDescending { it.createdAt }

    override suspend fun trashedFlashCaptures(): List<FlashCaptureEntity> =
        flashRows.values.filter { it.trashedAt != null }.sortedByDescending { it.trashedAt }

    override suspend fun flashCapture(id: String): FlashCaptureEntity? = flashRows[id]

    override suspend fun upsertFlashCapture(flash: FlashCaptureEntity) {
        flashRows[flash.id] = flash
    }

    override suspend fun deleteFlashCapture(id: String) {
        flashRows.remove(id)
    }

    override suspend fun deleteAllFlashCaptures() {
        flashRows.clear()
    }

    override suspend fun experiences(): List<ExperienceEntity> =
        experienceRows.values.sortedByDescending { it.updatedAt }

    override suspend fun experience(id: String): ExperienceEntity? = experienceRows[id]

    override suspend fun upsertExperience(experience: ExperienceEntity) {
        experienceRows[experience.id] = experience
    }

    override suspend fun deleteExperience(id: String) {
        experienceRows.remove(id)
    }

    override suspend fun deleteAllExperiences() {
        experienceRows.clear()
    }

    override suspend fun deleteAllRunCheckpoints() {
        checkpointRows.clear()
    }

    override suspend fun deleteAllRuns() {
        runRows.clear()
    }

    override suspend fun deleteAllConversations() {
        conversationRows.clear()
        messageRows.clear()
    }

    override suspend fun deleteAllFolders() {
        folderRows.clear()
    }

    override suspend fun deleteAllProjects() {
        projectRows.clear()
    }

    override suspend fun deleteAllUsageRecords() {
        usageRows.clear()
    }

    override suspend fun conversations(): List<ConversationEntity> =
        conversationRows.values.sortedWith(
            compareByDescending<ConversationEntity> { it.pinned }.thenByDescending { it.updatedAt },
        )

    override suspend fun allMessages(): List<MessageEntity> =
        messageRows.sortedWith(compareBy(MessageEntity::conversationId, MessageEntity::ordinal))

    override suspend fun messages(conversationId: String): List<MessageEntity> =
        messageRows.filter { it.conversationId == conversationId }.sortedBy { it.ordinal }

    override suspend fun recentMessageRows(): List<MessagePreviewRow> =
        messageRows.groupBy { it.conversationId }
            .flatMap { (convId, rows) ->
                val sorted = rows.sortedBy { it.ordinal }
                val maxOrdinal = sorted.lastOrNull()?.ordinal ?: return@flatMap emptyList()
                sorted.filter { it.ordinal >= maxOrdinal - 1 }
                    .map { MessagePreviewRow(convId, it.ordinal, it.payloadJson.take(1024)) }
            }
            .sortedWith(compareBy(MessagePreviewRow::conversationId, MessagePreviewRow::ordinal))

    override suspend fun messageCounts(): List<ConversationMessageCount> =
        messageRows.groupBy { it.conversationId }.map { (id, rows) -> ConversationMessageCount(id, rows.size) }

    override suspend fun rowsContainingText(query: String, limit: Int): List<MessagePreviewRow> =
        messageRows.sortedWith(compareBy(MessageEntity::conversationId, MessageEntity::ordinal))
            .filter { it.payloadJson.contains(query, ignoreCase = true) }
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

    override suspend fun deleteRunsForConversation(conversationId: String) {
        runRows.values.removeAll { it.conversationId == conversationId }
    }

    override suspend fun deleteConversation(conversationId: String) {
        conversationRows.remove(conversationId)
        messageRows.removeAll { it.conversationId == conversationId }
    }

    override suspend fun deleteCheckpoint(conversationId: String) {
        checkpointRows.remove(conversationId)
    }

    override suspend fun folders(): List<FolderEntity> = folderRows.values.sortedBy { it.createdAt }

    override suspend fun folder(folderId: String): FolderEntity? = folderRows[folderId]

    override suspend fun upsertFolder(folder: FolderEntity) {
        folderRows[folder.id] = folder
    }

    override suspend fun renameFolder(folderId: String, name: String, updatedAt: Long) {
        folderRows[folderId]?.let { folderRows[folderId] = it.copy(name = name, updatedAt = updatedAt) }
    }

    override suspend fun updateConversationFolder(conversationId: String, folderId: String?) {
        conversationRows[conversationId]?.let { conversationRows[conversationId] = it.copy(folderId = folderId) }
    }

    override suspend fun conversationsInFolder(folderId: String): List<ConversationEntity> =
        conversationRows.values.filter { it.folderId == folderId }
            .sortedWith(compareByDescending<ConversationEntity> { it.pinned }.thenByDescending { it.updatedAt })

    override suspend fun moveConversationsToRoot(folderId: String) {
        conversationRows.entries.filter { it.value.folderId == folderId }.forEach { (id, entity) ->
            conversationRows[id] = entity.copy(folderId = null)
        }
    }

    override suspend fun deleteFolder(folderId: String) {
        folderRows.remove(folderId)
    }

    override suspend fun projects(): List<ProjectEntity> = projectRows.values.sortedByDescending { it.updatedAt }

    override suspend fun project(projectId: String): ProjectEntity? = projectRows[projectId]

    override suspend fun upsertProject(project: ProjectEntity) {
        projectRows[project.id] = project
    }

    override suspend fun updateConversationProject(conversationId: String, projectId: String?) {
        conversationRows[conversationId]?.let { conversationRows[conversationId] = it.copy(projectId = projectId) }
    }

    override suspend fun conversationsInProject(projectId: String): List<ConversationEntity> =
        conversationRows.values.filter { it.projectId == projectId }
            .sortedWith(compareByDescending<ConversationEntity> { it.pinned }.thenByDescending { it.updatedAt })

    override suspend fun clearConversationsFromProject(projectId: String) {
        conversationRows.entries.filter { it.value.projectId == projectId }.forEach { (id, entity) ->
            conversationRows[id] = entity.copy(projectId = null)
        }
    }

    override suspend fun deleteProject(projectId: String) {
        projectRows.remove(projectId)
    }

    override suspend fun insertRun(run: RunEntity) {
        runRows[run.id] = run
    }

    override suspend fun finishRun(runId: String, status: String, endedAt: Long) {
        runRows[runId]?.let { runRows[runId] = it.copy(status = status, endedAt = endedAt) }
    }

    override suspend fun runningRuns(): List<RunEntity> =
        runRows.values.filter { it.status == RunStatus.RUNNING.name }

    override suspend fun upsertCheckpoint(checkpoint: RunCheckpointEntity) {
        checkpointRows[checkpoint.conversationId] = checkpoint
    }

    override suspend fun checkpoint(conversationId: String): RunCheckpointEntity? = checkpointRows[conversationId]

    override suspend fun allCheckpoints(): List<RunCheckpointEntity> = checkpointRows.values.toList()

    override suspend fun usageRecords(): List<UsageRecordEntity> = usageRows.values.toList()

    override suspend fun insertUsageRecords(records: List<UsageRecordEntity>) {
        records.forEach { usageRows[it.id] = it }
    }

    override suspend fun checkpointSizes(): List<CheckpointSize> =
        checkpointRows.values.map { CheckpointSize(it.conversationId, it.transcriptJson.length) }

    override suspend fun checkpointChunk(conversationId: String, start: Int, length: Int): String? {
        val text = checkpointRows[conversationId]?.transcriptJson ?: return null
        if (start <= 0 || start > text.length) return ""
        val end = minOf(text.length, start - 1 + length)
        return text.substring(start - 1, end)
    }
}

class VaporStoreFolderTest {
    private fun conversation(id: String, updatedAt: Long = 100L) = ConversationRecord(
        id = id,
        title = "会话 $id",
        items = listOf(MessageRecord(id = 1L, role = "user", text = "hi")),
        createdAt = 10L,
        updatedAt = updatedAt,
        pinned = false,
        folderId = null,
    )

    private fun folder(id: String, name: String, createdAt: Long = 1L) =
        FolderRecord(id = id, name = name, createdAt = createdAt, updatedAt = createdAt)

    @Test
    fun folderCrudAndConversationFolderIdRoundTrip() = runBlocking {
        val dao = InMemoryVaporDao()
        val store = VaporStore(dao)

        store.saveFolder(folder("f1", "工作", 1L))
        store.saveFolder(folder("f2", "学习", 2L))
        assertEquals(listOf("f1", "f2"), store.loadFolders().map { it.id })
        assertEquals("工作", store.loadFolders().first().name)

        store.renameFolder("f1", "项目", 5L)
        val renamed = store.loadFolders().first { it.id == "f1" }
        assertEquals("项目", renamed.name)
        assertEquals(5L, renamed.updatedAt)

        store.saveConversation(conversation("c1"))
        store.saveConversation(conversation("c2").copy(folderId = "f1"))
        assertEquals("f1", store.loadConversations().first { it.id == "c2" }.folderId)
        assertNull(store.loadConversations().first { it.id == "c1" }.folderId)

        store.moveConversationToFolder("c1", "f2")
        assertEquals("f2", store.loadConversations().first { it.id == "c1" }.folderId)
        assertEquals(listOf("c1"), dao.conversationsInFolder("f2").map { it.id })

        store.moveConversationToFolder("c1", null)
        assertNull(store.loadConversations().first { it.id == "c1" }.folderId)
    }

    @Test
    fun memoryCrudAndSearch() = runBlocking {
        val dao = InMemoryVaporDao()
        val store = VaporStore(dao)
        store.saveMemory(
            MemoryRecord(
                id = "m1",
                createdAt = 100L,
                title = "上海攻略",
                text = "外滩夜景，周末人多",
                sourcePackage = "com.ss.android.ugc.aweme",
                sourceApp = "内容应用",
                source = "gesture",
            ),
        )
        store.saveMemory(
            MemoryRecord(id = "m2", createdAt = 200L, title = "取餐码", text = "A17 蜜雪冰城", source = "gesture"),
        )
        store.saveMemory(
            MemoryRecord(id = "m3", createdAt = 300L, title = "笔记", text = "买牛奶", source = "note", pinned = true),
        )

        // 置顶优先，其余按时间倒序
        assertEquals(listOf("m3", "m2", "m1"), store.loadMemories().map { it.id })

        // 空查询返回最近的条目
        assertEquals(listOf("m3", "m2"), store.searchMemories("", limit = 2).map { it.id })
        // 命中正文与应用名（大小写不敏感）
        assertEquals(listOf("m1"), store.searchMemories("外滩").map { it.id })
        assertEquals(listOf("m1"), store.searchMemories("内容应用").map { it.id })
        assertEquals(listOf("m2"), store.searchMemories("蜜雪").map { it.id })
        assertTrue(store.searchMemories("不存在的关键词").isEmpty())

        store.deleteMemory("m1")
        assertEquals(listOf("m3", "m2"), store.loadMemories().map { it.id })
        assertNull(store.findMemory("m1"))
    }

    @Test
    fun deleteFolderMovesConversationsToRootAndKeepsMessages() = runBlocking {
        val dao = InMemoryVaporDao()
        val store = VaporStore(dao)
        store.saveFolder(folder("f1", "工作"))
        store.saveConversation(conversation("c1").copy(folderId = "f1"))
        store.saveConversation(conversation("c2").copy(folderId = "f1"))
        store.saveConversation(conversation("c3").copy(folderId = null))

        val moved = store.deleteFolder("f1")

        assertEquals(2, moved)
        assertNull(store.loadFolders().firstOrNull { it.id == "f1" })
        val loaded = store.loadConversations()
        assertEquals(setOf("c1", "c2", "c3"), loaded.map { it.id }.toSet())
        assertTrue(loaded.all { it.folderId == null })
        // 会话内容与消息未丢
        assertTrue(loaded.all { it.items.size == 1 && it.items.first().text == "hi" })
        assertEquals(3, dao.messageRows.size)
    }

    @Test
    fun usageRecordsRoundTripAndSurviveConversationDeletion() = runBlocking {
        val dao = InMemoryVaporDao()
        val store = VaporStore(dao)
        val record = UsageRecord(
            id = "a|c1|resp-1|deepseek-v3|10|5|2|0|0",
            conversationId = "c1",
            model = "deepseek-v3",
            input = 10L,
            output = 5L,
            cacheRead = 2L,
            cacheWrite = 0L,
            reasoning = 0L,
            durationMs = 100L,
            timestamp = 1L,
            isSubagent = false,
        )
        store.saveUsageRecords(listOf(record, record.copy(id = "other", input = 8L)))
        assertEquals(2, store.loadUsageRecords().size)

        // 同一 id 重复落盘不会重复累计
        store.saveUsageRecords(listOf(record))
        assertEquals(2, store.loadUsageRecords().size)
        assertEquals(15L, store.loadUsageRecords().first { it.id == record.id }.totalTokens)

        // 删除会话不删除用量流水，历史消耗仍可统计
        store.saveConversation(conversation("c1"))
        store.deleteConversation("c1")
        assertNull(store.loadConversations().firstOrNull { it.id == "c1" })
        assertEquals(2, store.loadUsageRecords().size)
        assertEquals(false, store.loadUsageRecords().first { it.id == record.id }.isSubagent)
    }

    @Test
    fun unreadableMessageRowSurvivesResave() = runBlocking {
        val dao = InMemoryVaporDao()
        val store = VaporStore(dao)
        dao.conversationRows["c1"] = ConversationEntity(
            id = "c1",
            title = "旧会话",
            createdAt = 10L,
            updatedAt = 10L,
            pinned = false,
        )
        dao.messageRows += MessageEntity(
            conversationId = "c1",
            ordinal = 0,
            payloadJson = """{"id":1,"role":"user","text":"第一条"}""",
        )
        // 新版本解不出来的旧结构（id 类型对不上）：加载时跳过，但不能被后续保存删掉
        val unreadable = """{"id":"two","role":"assistant","legacy":"旧结构"}"""
        dao.messageRows += MessageEntity(conversationId = "c1", ordinal = 1, payloadJson = unreadable)
        dao.messageRows += MessageEntity(
            conversationId = "c1",
            ordinal = 2,
            payloadJson = """{"id":3,"role":"user","text":"第三条"}""",
        )

        val loaded = store.loadConversations().single()
        assertEquals(listOf(1L, 3L), loaded.items.map { it.id })

        // 继续聊天后整会话重写：读不出来的第 2 条原样保留，仍夹在中间
        store.saveConversation(
            loaded.copy(
                title = "改名",
                items = loaded.items + MessageRecord(id = 4L, role = "assistant", text = "新回复"),
            ),
        )
        val rows = dao.messageRows.filter { it.conversationId == "c1" }.sortedBy { it.ordinal }
        assertEquals(listOf(0, 1, 2, 3), rows.map { it.ordinal })
        assertEquals(unreadable, rows[1].payloadJson)
        assertEquals(listOf(1L, 3L, 4L), store.loadConversations().single().items.map { it.id })

        // 再次加载再保存，保留行仍然不丢
        val again = store.loadConversations().single()
        store.saveConversation(again.copy(title = "再改"))
        val after = dao.messageRows.filter { it.conversationId == "c1" }
        assertEquals(4, after.size)
        assertTrue(after.any { it.payloadJson == unreadable })

        // 删除会话后保留状态一并清掉
        store.deleteConversation("c1")
        assertTrue(dao.messageRows.none { it.conversationId == "c1" })
    }

    @Test
    fun replaceConversationIsIncrementalAndRemoveCleansRuns() = runBlocking {
        val dao = InMemoryVaporDao()
        val store = VaporStore(dao)
        store.saveConversation(conversation("c1"))
        val firstPayload = dao.messageRows.single().payloadJson

        // 只改会话标题：消息内容未变，落库行保持原样
        store.saveConversation(conversation("c1").copy(title = "新标题"))
        assertEquals(firstPayload, dao.messageRows.single().payloadJson)

        // 追加一条消息：只新增一行，原有行不动
        val loaded = store.loadConversations().single()
        store.saveConversation(loaded.copy(items = loaded.items + MessageRecord(id = 2L, role = "assistant", text = "收到")))
        assertEquals(2, dao.messageRows.size)
        assertEquals(firstPayload, dao.messageRows.first { it.ordinal == 0 }.payloadJson)
        assertEquals(listOf(0, 1), dao.messageRows.sortedBy { it.ordinal }.map { it.ordinal })

        // 删除会话时一并清掉 run 记录与消息
        dao.insertRun(RunEntity(id = "r1", conversationId = "c1", status = RunStatus.RUNNING.name, startedAt = 1L, endedAt = null))
        store.deleteConversation("c1")
        assertTrue(dao.runRows.isEmpty())
        assertTrue(dao.messageRows.isEmpty())
    }

    @Test
    fun clearAllConversationsClearsChatDataOnly() = runBlocking {
        val dao = InMemoryVaporDao()
        val store = VaporStore(dao)
        store.saveConversation(conversation("c1"))
        store.saveConversation(conversation("c2").copy(folderId = "f1"))
        store.saveFolder(FolderRecord(id = "f1", name = "文件夹", createdAt = 1L, updatedAt = 1L))
        store.saveProject(
            ProjectRecord(id = "p1", name = "毕业设计", createdAt = 1L, updatedAt = 1L),
        )
        dao.upsertCheckpoint(
            RunCheckpointEntity(conversationId = "c1", runId = null, transcriptJson = "[]", updatedAt = 1L),
        )
        dao.insertRun(RunEntity(id = "r1", conversationId = "c1", status = RunStatus.RUNNING.name, startedAt = 1L, endedAt = null))
        val usage = UsageRecord(
            id = "u1",
            conversationId = "c1",
            model = "deepseek-v3",
            input = 10L,
            output = 5L,
            cacheRead = 0L,
            cacheWrite = 0L,
            reasoning = 0L,
            durationMs = 100L,
            timestamp = 1L,
            isSubagent = false,
        )
        store.saveUsageRecords(listOf(usage))

        store.clearAllConversations()
        assertTrue(store.loadConversations().isEmpty())
        assertTrue(store.loadFolders().isEmpty())
        assertTrue(store.loadProjects().isEmpty())
        assertTrue(dao.messageRows.isEmpty())
        assertTrue(dao.checkpointRows.isEmpty())
        assertTrue(dao.runRows.isEmpty())
        // 清空聊天不清用量流水，用量统计由独立的 clearUsageRecords 负责。
        assertEquals(1, store.loadUsageRecords().size)

        store.clearUsageRecords()
        assertTrue(store.loadUsageRecords().isEmpty())
    }

    @Test
    fun projectCrudAndDeleteUnbindsConversationsWithoutDeletingThem() = runBlocking {
        val dao = InMemoryVaporDao()
        val store = VaporStore(dao)
        store.saveProject(
            ProjectRecord(
                id = "p1",
                name = "毕业设计",
                icon = "🎓",
                description = "任务管理应用",
                instructions = "先给方案再改代码",
                createdAt = 1L,
                updatedAt = 2L,
            ),
        )
        val loaded = store.loadProjects().single()
        assertEquals("毕业设计", loaded.name)
        assertEquals("🎓", loaded.icon)
        assertEquals("先给方案再改代码", loaded.instructions)

        store.saveConversation(conversation("c1").copy(projectId = "p1"))
        store.saveConversation(conversation("c2"))
        assertEquals("p1", store.loadConversations().first { it.id == "c1" }.projectId)
        assertNull(store.loadConversations().first { it.id == "c2" }.projectId)

        store.moveConversationToProject("c2", "p1")
        assertEquals(setOf("c1", "c2"), store.loadConversations().filter { it.projectId == "p1" }.map { it.id }.toSet())
        store.moveConversationToProject("c2", null)
        assertNull(store.loadConversations().first { it.id == "c2" }.projectId)

        val unbound = store.deleteProject("p1")
        assertEquals(1, unbound)
        assertTrue(store.loadProjects().isEmpty())
        val survivors = store.loadConversations()
        assertEquals(setOf("c1", "c2"), survivors.map { it.id }.toSet())
        assertTrue(survivors.all { it.projectId == null })
    }
}