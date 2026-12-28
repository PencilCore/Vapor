// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/** 增量保存会话时读出的现有消息行（ordinal → payloadJson），用来判断哪些行真的变了。 */
data class MessageOrdinalPayload(
    val ordinal: Int,
    val payloadJson: String,
)

/**
 * 会话摘要 / 搜索用的消息行：[recentMessageRows] 只带 payloadJson 的前 1KB 前缀，[rowsContainingText] 带完整原文。
 */
data class MessagePreviewRow(
    val conversationId: String,
    val ordinal: Int,
    val payloadJson: String,
)

data class ConversationMessageCount(
    val conversationId: String,
    val msgCount: Int,
)

@Dao
abstract class VaporDao {
    @Query("SELECT * FROM conversation ORDER BY pinned DESC, updatedAt DESC")
    abstract suspend fun conversations(): List<ConversationEntity>

    @Query("SELECT * FROM message ORDER BY conversationId, ordinal")
    abstract suspend fun allMessages(): List<MessageEntity>

    @Query("SELECT * FROM message WHERE conversationId = :conversationId ORDER BY ordinal")
    abstract suspend fun messages(conversationId: String): List<MessageEntity>

    /** 每个会话最近两条消息（ordinal 最大的两条），payloadJson 只截取开头一段，够列表预览与解析最大 id。 */
    @Query(
        "SELECT m.conversationId AS conversationId, m.ordinal AS ordinal, substr(m.payloadJson, 1, 1024) AS payloadJson " +
            "FROM message m INNER JOIN (" +
            "SELECT conversationId, MAX(ordinal) AS maxOrdinal FROM message GROUP BY conversationId" +
            ") t ON m.conversationId = t.conversationId AND m.ordinal >= t.maxOrdinal - 1 " +
            "ORDER BY m.conversationId, m.ordinal",
    )
    abstract suspend fun recentMessageRows(): List<MessagePreviewRow>

    @Query("SELECT conversationId, COUNT(*) AS msgCount FROM message GROUP BY conversationId")
    abstract suspend fun messageCounts(): List<ConversationMessageCount>

    /** 原文包含关键词的消息候选行（按原文粗筛，调用方再解码核对 text 字段，避免误命中 JSON 字段名）。 */
    @Query(
        "SELECT conversationId, ordinal, payloadJson FROM message " +
            "WHERE instr(lower(payloadJson), lower(:query)) > 0 ORDER BY conversationId, ordinal LIMIT :limit",
    )
    abstract suspend fun rowsContainingText(query: String, limit: Int): List<MessagePreviewRow>

    /** 原文里仍带「待完成 / 运行中」标记的消息所属会话（粗筛，只用来挑出需要读全文核对的会话）。 */
    @Query(
        "SELECT DISTINCT conversationId FROM message " +
            "WHERE instr(payloadJson, '\"pending\":true') > 0 OR instr(payloadJson, '\"status\":\"Running\"') > 0",
    )
    abstract suspend fun conversationIdsWithActiveMarkers(): List<String>

    /** 引用过附件 / 生成图 / 交付文件的消息原始 payload（孤儿文件清理的保守引用兜底）。 */
    @Query(
        "SELECT payloadJson FROM message " +
            "WHERE instr(payloadJson, '\"attachments\"') > 0 OR instr(payloadJson, '\"images\"') > 0" +
            " OR instr(payloadJson, '\"deliveredFiles\"') > 0",
    )
    abstract suspend fun attachmentPayloads(): List<String>

    @Upsert
    abstract suspend fun upsertConversation(conversation: ConversationEntity)

    @Query("DELETE FROM message WHERE conversationId = :conversationId")
    abstract suspend fun clearMessages(conversationId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertMessages(messages: List<MessageEntity>)

    @Query("SELECT ordinal, payloadJson FROM message WHERE conversationId = :conversationId")
    abstract suspend fun messagePayloads(conversationId: String): List<MessageOrdinalPayload>

    @Query("DELETE FROM message WHERE conversationId = :conversationId AND ordinal >= :fromOrdinal")
    abstract suspend fun deleteMessagesFrom(conversationId: String, fromOrdinal: Int)

    @Query("UPDATE message SET payloadJson = :payloadJson WHERE conversationId = :conversationId AND ordinal = :ordinal")
    abstract suspend fun updateMessagePayload(conversationId: String, ordinal: Int, payloadJson: String)

    @Query("DELETE FROM conversation WHERE id = :conversationId")
    abstract suspend fun deleteConversation(conversationId: String)

    @Query("DELETE FROM run_checkpoint WHERE conversationId = :conversationId")
    abstract suspend fun deleteCheckpoint(conversationId: String)

    @Query("DELETE FROM run WHERE conversationId = :conversationId")
    abstract suspend fun deleteRunsForConversation(conversationId: String)

    /**
     * 保存会话与其消息：消息按 ordinal 增量 upsert / delete，只重写真正变化的行。
     * [messages] 的 ordinal 必须是从 0 开始连续递增（与 [VaporStore] 的落库行构造一致）；
     * 超出新消息数的尾部行会被删掉，其余行按 ordinal 对比 payload：相同跳过、不同更新、缺失插入。
     * 流式输出时通常只有末尾一条在变，写入量从「每次整表删插」降到 O(变化量)。
     */
    @Transaction
    open suspend fun replaceConversation(conversation: ConversationEntity, messages: List<MessageEntity>) {
        upsertConversation(conversation)
        val existing = messagePayloads(conversation.id).associate { it.ordinal to it.payloadJson }
        deleteMessagesFrom(conversation.id, messages.size)
        val toInsert = ArrayList<MessageEntity>()
        for (message in messages) {
            val old = existing[message.ordinal]
            when {
                old == null -> toInsert.add(message)
                old != message.payloadJson -> updateMessagePayload(conversation.id, message.ordinal, message.payloadJson)
                // 内容没变：跳过，避免无谓写盘
            }
        }
        if (toInsert.isNotEmpty()) insertMessages(toInsert)
    }

    /** 删除会话：连带删掉检查点、运行记录与消息（message 表通过外键级联）。 */
    @Transaction
    open suspend fun removeConversation(conversationId: String) {
        deleteCheckpoint(conversationId)
        deleteRunsForConversation(conversationId)
        deleteConversation(conversationId)
    }

    /** 清空全部聊天数据：检查点、运行记录、会话（消息随外键级联）、文件夹与项目。 */
    @Transaction
    open suspend fun clearAllConversations() {
        deleteAllRunCheckpoints()
        deleteAllRuns()
        deleteAllConversations()
        deleteAllFolders()
        deleteAllProjects()
    }

    @Query("DELETE FROM run_checkpoint")
    abstract suspend fun deleteAllRunCheckpoints()

    @Query("DELETE FROM run")
    abstract suspend fun deleteAllRuns()

    @Query("DELETE FROM conversation")
    abstract suspend fun deleteAllConversations()

    @Query("DELETE FROM folder")
    abstract suspend fun deleteAllFolders()

    @Query("DELETE FROM project")
    abstract suspend fun deleteAllProjects()

    // ---- 会话文件夹 ----

    @Query("SELECT * FROM folder ORDER BY createdAt ASC")
    abstract suspend fun folders(): List<FolderEntity>

    @Query("SELECT * FROM folder WHERE id = :folderId")
    abstract suspend fun folder(folderId: String): FolderEntity?

    @Upsert
    abstract suspend fun upsertFolder(folder: FolderEntity)

    @Query("UPDATE folder SET name = :name, updatedAt = :updatedAt WHERE id = :folderId")
    abstract suspend fun renameFolder(folderId: String, name: String, updatedAt: Long)

    @Query("UPDATE conversation SET folderId = :folderId WHERE id = :conversationId")
    abstract suspend fun updateConversationFolder(conversationId: String, folderId: String?)

    @Query("SELECT * FROM conversation WHERE folderId = :folderId ORDER BY pinned DESC, updatedAt DESC")
    abstract suspend fun conversationsInFolder(folderId: String): List<ConversationEntity>

    @Query("UPDATE conversation SET folderId = NULL WHERE folderId = :folderId")
    abstract suspend fun moveConversationsToRoot(folderId: String)

    @Query("DELETE FROM folder WHERE id = :folderId")
    abstract suspend fun deleteFolder(folderId: String)

    /**
     * 删除文件夹：先把其下会话全部移回根目录（folderId 置空，会话与消息保留），再删文件夹行。
     * 整个操作在单个事务内完成，绝不删除会话消息。
     */
    @Transaction
    open suspend fun removeFolder(folderId: String) {
        moveConversationsToRoot(folderId)
        deleteFolder(folderId)
    }

    // ---- 项目（独立工作区容器） ----

    @Query("SELECT * FROM project ORDER BY updatedAt DESC")
    abstract suspend fun projects(): List<ProjectEntity>

    @Query("SELECT * FROM project WHERE id = :projectId")
    abstract suspend fun project(projectId: String): ProjectEntity?

    @Upsert
    abstract suspend fun upsertProject(project: ProjectEntity)

    @Query("UPDATE conversation SET projectId = :projectId WHERE id = :conversationId")
    abstract suspend fun updateConversationProject(conversationId: String, projectId: String?)

    @Query("SELECT * FROM conversation WHERE projectId = :projectId ORDER BY pinned DESC, updatedAt DESC")
    abstract suspend fun conversationsInProject(projectId: String): List<ConversationEntity>

    @Query("UPDATE conversation SET projectId = NULL WHERE projectId = :projectId")
    abstract suspend fun clearConversationsFromProject(projectId: String)

    @Query("DELETE FROM project WHERE id = :projectId")
    abstract suspend fun deleteProject(projectId: String)

    /** 删除项目：先解绑其下全部会话（会话与消息保留），再删项目行。 */
    @Transaction
    open suspend fun removeProject(projectId: String) {
        clearConversationsFromProject(projectId)
        deleteProject(projectId)
    }

    // ---- 记忆库（只含文字笔记与画像；闪记在 flash_capture 表，见下方） ----

    @Query("SELECT * FROM memory WHERE trashedAt IS NULL AND source IN ('note', 'flash') ORDER BY pinned DESC, createdAt DESC")
    abstract suspend fun memories(): List<MemoryEntity>

    @Query("SELECT * FROM memory WHERE trashedAt IS NOT NULL AND source IN ('note', 'flash') ORDER BY trashedAt DESC")
    abstract suspend fun trashedMemories(): List<MemoryEntity>

    @Query("SELECT * FROM memory WHERE id = :id AND source IN ('note', 'flash')")
    abstract suspend fun memory(id: String): MemoryEntity?

    @Upsert
    abstract suspend fun upsertMemory(memory: MemoryEntity)

    @Query("UPDATE memory SET trashedAt = :trashedAt WHERE id = :id")
    abstract suspend fun markMemoryTrashed(id: String, trashedAt: Long?)

    @Query("DELETE FROM memory WHERE id = :id")
    abstract suspend fun deleteMemory(id: String)

    @Query("DELETE FROM memory")
    abstract suspend fun deleteAllMemories()

    // ---- 闪记（只属于知识库） ----

    @Query("SELECT * FROM flash_capture WHERE trashedAt IS NULL ORDER BY createdAt DESC")
    abstract suspend fun flashCaptures(): List<FlashCaptureEntity>

    @Query("SELECT * FROM flash_capture WHERE trashedAt IS NOT NULL ORDER BY trashedAt DESC")
    abstract suspend fun trashedFlashCaptures(): List<FlashCaptureEntity>

    @Query("SELECT * FROM flash_capture WHERE id = :id")
    abstract suspend fun flashCapture(id: String): FlashCaptureEntity?

    @Upsert
    abstract suspend fun upsertFlashCapture(flash: FlashCaptureEntity)

    @Query("DELETE FROM flash_capture WHERE id = :id")
    abstract suspend fun deleteFlashCapture(id: String)

    @Query("DELETE FROM flash_capture")
    abstract suspend fun deleteAllFlashCaptures()

    // ---- 自动化 · 经验库 ----

    @Query("SELECT * FROM experience ORDER BY updatedAt DESC")
    abstract suspend fun experiences(): List<ExperienceEntity>

    @Query("SELECT * FROM experience WHERE id = :id")
    abstract suspend fun experience(id: String): ExperienceEntity?

    @Upsert
    abstract suspend fun upsertExperience(experience: ExperienceEntity)

    @Query("DELETE FROM experience WHERE id = :id")
    abstract suspend fun deleteExperience(id: String)

    @Query("DELETE FROM experience")
    abstract suspend fun deleteAllExperiences()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertRun(run: RunEntity)

    @Query("UPDATE run SET status = :status, endedAt = :endedAt WHERE id = :runId")
    abstract suspend fun finishRun(runId: String, status: String, endedAt: Long)

    @Query("SELECT * FROM run WHERE status = 'RUNNING'")
    abstract suspend fun runningRuns(): List<RunEntity>

    @Upsert
    abstract suspend fun upsertCheckpoint(checkpoint: RunCheckpointEntity)

    @Query("SELECT * FROM run_checkpoint WHERE conversationId = :conversationId")
    abstract suspend fun checkpoint(conversationId: String): RunCheckpointEntity?

    @Query("SELECT * FROM run_checkpoint")
    abstract suspend fun allCheckpoints(): List<RunCheckpointEntity>

    /** 全部用量流水（模型响应的 token 消耗），用于「总用量」汇总。 */
    @Query("SELECT * FROM usage_record")
    abstract suspend fun usageRecords(): List<UsageRecordEntity>

    /** 写入用量流水；同 id 覆盖，重复落盘同一条消息不会重复累计。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertUsageRecords(records: List<UsageRecordEntity>)

    @Query("DELETE FROM usage_record")
    abstract suspend fun deleteAllUsageRecords()

    /** 只查元信息（会话 id 与转录字符数），不把大字段拉进 CursorWindow。 */
    @Query("SELECT conversationId, LENGTH(transcriptJson) AS charCount FROM run_checkpoint")
    abstract suspend fun checkpointSizes(): List<CheckpointSize>

    /** 按字符区间分块读取转录正文；单块足够小，任意长度的转录都不会撑爆 CursorWindow。 */
    @Query(
        "SELECT substr(transcriptJson, :start, :length) FROM run_checkpoint WHERE conversationId = :conversationId",
    )
    abstract suspend fun checkpointChunk(conversationId: String, start: Int, length: Int): String?

    @Transaction
    open suspend fun markOrphanRunsInterrupted(now: Long): List<RunEntity> {
        val orphans = runningRuns()
        for (run in orphans) {
            finishRun(run.id, RunStatus.INTERRUPTED.name, now)
        }
        return orphans
    }
}