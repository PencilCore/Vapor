// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

data class TermPosting(val chunkId: String, val term: String, val tf: Int)

data class TermDf(val term: String, val df: Int)

data class ChunkLength(val id: String, val tokenCount: Int)

data class ChunkVectorRow(
    val chunkId: String,
    val itemId: String,
    val unitIndex: Int,
    val embeddingId: String,
    val dimensions: Int,
    val vector: ByteArray,
)

@Dao
abstract class KnowledgeDao {
    // ---- 知识库 ----

    @Query("SELECT * FROM knowledge_base ORDER BY updatedAt DESC")
    abstract suspend fun bases(): List<KnowledgeBaseEntity>

    @Query("SELECT * FROM knowledge_base WHERE id = :id")
    abstract suspend fun base(id: String): KnowledgeBaseEntity?

    @Upsert
    abstract suspend fun upsertBase(base: KnowledgeBaseEntity)

    @Query("DELETE FROM knowledge_base WHERE id = :id")
    abstract suspend fun deleteBase(id: String)

    @Query("DELETE FROM knowledge_base")
    abstract suspend fun deleteAllBases()

    /** 清空全部知识库：库配置删掉后资料 / 全文 / 分块 / 倒排词项随外键级联，再清掉无主向量。 */
    @Transaction
    open suspend fun clearAllBases() {
        deleteAllBases()
        deleteOrphanEmbeddings()
    }

    // ---- 资料条目 ----

    @Query("SELECT * FROM knowledge_item WHERE baseId = :baseId ORDER BY createdAt ASC")
    abstract suspend fun items(baseId: String): List<KnowledgeItemEntity>

    @Query("SELECT * FROM knowledge_item WHERE id = :id")
    abstract suspend fun item(id: String): KnowledgeItemEntity?

    @Query("SELECT baseId FROM knowledge_item WHERE id = :id")
    abstract suspend fun itemBaseId(id: String): String?

    @Query("SELECT * FROM knowledge_item WHERE status IN ('preparing', 'processing', 'reading', 'embedding')")
    abstract suspend fun activeItems(): List<KnowledgeItemEntity>

    @Query("SELECT * FROM knowledge_item WHERE status = 'deleting'")
    abstract suspend fun deletingItems(): List<KnowledgeItemEntity>

    @Upsert
    abstract suspend fun upsertItem(item: KnowledgeItemEntity)

    @Query("UPDATE knowledge_item SET status = :status, error = :error, updatedAt = :updatedAt WHERE id = :id")
    abstract suspend fun updateItemStatus(id: String, status: String, error: String?, updatedAt: Long)

    @Query("UPDATE knowledge_item SET status = :status, error = :error, chunkCount = :chunkCount, updatedAt = :updatedAt WHERE id = :id")
    abstract suspend fun completeItem(id: String, status: String, error: String?, chunkCount: Int, updatedAt: Long)

    @Query("UPDATE knowledge_item SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    abstract suspend fun renameItem(id: String, title: String, updatedAt: Long)

    @Query("DELETE FROM knowledge_item WHERE id = :id")
    abstract suspend fun deleteItemRow(id: String)

    // ---- 全文 ----

    @Upsert
    abstract suspend fun upsertDocument(document: KnowledgeDocumentEntity)

    @Query("SELECT * FROM knowledge_document WHERE itemId = :itemId")
    abstract suspend fun document(itemId: String): KnowledgeDocumentEntity?

    @Query("SELECT * FROM knowledge_document WHERE baseId = :baseId")
    abstract suspend fun documents(baseId: String): List<KnowledgeDocumentEntity>

    @Query("DELETE FROM knowledge_document WHERE itemId = :itemId")
    abstract suspend fun deleteDocument(itemId: String)

    // ---- 分块 ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertChunks(chunks: List<KnowledgeChunkEntity>)

    @Query("SELECT * FROM knowledge_chunk WHERE itemId = :itemId ORDER BY unitIndex ASC")
    abstract suspend fun chunks(itemId: String): List<KnowledgeChunkEntity>

    @Query("SELECT * FROM knowledge_chunk WHERE baseId = :baseId ORDER BY itemId ASC, unitIndex ASC")
    abstract suspend fun chunksByBase(baseId: String): List<KnowledgeChunkEntity>

    @Query("DELETE FROM knowledge_chunk WHERE itemId = :itemId")
    abstract suspend fun deleteChunks(itemId: String)

    @Query("DELETE FROM knowledge_chunk WHERE baseId = :baseId")
    abstract suspend fun deleteChunksByBase(baseId: String)

    @Query("UPDATE knowledge_chunk SET embeddingHash = :embeddingHash WHERE id = :chunkId")
    abstract suspend fun setChunkEmbedding(chunkId: String, embeddingHash: String)

    // ---- BM25 倒排 ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertTerms(terms: List<KnowledgeTermEntity>)

    @Query("DELETE FROM knowledge_term WHERE baseId = :baseId")
    abstract suspend fun deleteTermsByBase(baseId: String)

    @Query("DELETE FROM knowledge_term WHERE chunkId IN (SELECT id FROM knowledge_chunk WHERE itemId = :itemId)")
    abstract suspend fun deleteTermsByItem(itemId: String)

    @Query("SELECT chunkId, term, tf FROM knowledge_term WHERE baseId = :baseId AND term IN (:terms)")
    abstract suspend fun postings(baseId: String, terms: List<String>): List<TermPosting>

    @Query("SELECT term, COUNT(*) AS df FROM knowledge_term WHERE baseId = :baseId AND term IN (:terms) GROUP BY term")
    abstract suspend fun documentFrequencies(baseId: String, terms: List<String>): List<TermDf>

    @Query("SELECT COUNT(*) FROM knowledge_chunk WHERE baseId = :baseId")
    abstract suspend fun chunkCount(baseId: String): Int

    @Query("SELECT AVG(tokenCount) FROM knowledge_chunk WHERE baseId = :baseId")
    abstract suspend fun avgTokenCount(baseId: String): Double?

    @Query("SELECT id, tokenCount FROM knowledge_chunk WHERE baseId = :baseId")
    abstract suspend fun chunkLengths(baseId: String): List<ChunkLength>

    // ---- 向量 ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertEmbeddings(embeddings: List<KnowledgeEmbeddingEntity>)

    /** 按 id 批量查已有向量：重新索引时复用内容未变分块的向量，跳过重复嵌入请求。 */
    @Query("SELECT * FROM knowledge_embedding WHERE id IN (:ids)")
    abstract suspend fun embeddingsByIds(ids: List<String>): List<KnowledgeEmbeddingEntity>

    @Query(
        "SELECT c.id AS chunkId, c.itemId AS itemId, c.unitIndex AS unitIndex, " +
            "e.id AS embeddingId, e.dimensions AS dimensions, e.vector AS vector " +
            "FROM knowledge_chunk c INNER JOIN knowledge_embedding e ON e.id = c.embeddingHash " +
            "WHERE c.baseId = :baseId AND c.embeddingHash IS NOT NULL",
    )
    abstract suspend fun chunkVectors(baseId: String): List<ChunkVectorRow>

    @Query("DELETE FROM knowledge_embedding WHERE id NOT IN (SELECT DISTINCT embeddingHash FROM knowledge_chunk WHERE embeddingHash IS NOT NULL)")
    abstract suspend fun deleteOrphanEmbeddings()

    // ---- 知识库标签模板 ----

    @Query("SELECT * FROM kb_tag ORDER BY builtin DESC, createdAt ASC")
    abstract suspend fun tags(): List<KbTagEntity>

    @Query("SELECT * FROM kb_tag WHERE id = :id")
    abstract suspend fun tag(id: String): KbTagEntity?

    @Upsert
    abstract suspend fun upsertTag(tag: KbTagEntity)

    @Query("DELETE FROM kb_tag WHERE id = :id")
    abstract suspend fun deleteTag(id: String)

    /** 删除标签及其名下全部记录（单事务：中途失败不会留下没有归属标签的孤儿条目）。 */
    @Transaction
    open suspend fun deleteTagWithEntries(tagId: String) {
        entriesByTag(tagId).forEach { deleteEntry(it.id) }
        deleteTag(tagId)
    }

    // ---- 标签下的结构化记录 ----

    @Query("SELECT * FROM kb_entry ORDER BY createdAt DESC, updatedAt DESC")
    abstract suspend fun entries(): List<KbEntryEntity>

    @Query("SELECT * FROM kb_entry WHERE tagId = :tagId ORDER BY createdAt DESC, updatedAt DESC")
    abstract suspend fun entriesByTag(tagId: String): List<KbEntryEntity>

    @Query("SELECT * FROM kb_entry WHERE id = :id")
    abstract suspend fun entry(id: String): KbEntryEntity?

    @Query("SELECT * FROM kb_entry WHERE noteId = :noteId ORDER BY createdAt ASC")
    abstract suspend fun entriesByNote(noteId: String): List<KbEntryEntity>

    @Upsert
    abstract suspend fun upsertEntry(entry: KbEntryEntity)

    @Query("DELETE FROM kb_entry WHERE id = :id")
    abstract suspend fun deleteEntry(id: String)

    @Query("DELETE FROM kb_entry WHERE noteId = :noteId")
    abstract suspend fun deleteEntriesByNote(noteId: String)

    @Query("DELETE FROM kb_entry")
    abstract suspend fun deleteAllEntries()
}