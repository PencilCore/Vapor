// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.knowledge

/** 知识库分块策略（structured：按 Markdown 结构断句；delimiter：按自定义分隔符切分）。策略命名参考常见分块方案。 */
enum class ChunkStrategy(val wire: String) {
    STRUCTURED("structured"),
    DELIMITER("delimiter"),
    ;

    companion object {
        fun fromWire(value: String?): ChunkStrategy = when (value) {
            DELIMITER.wire -> DELIMITER
            else -> STRUCTURED
        }
    }
}

/** 资料来源类型（directory 为 P1 预留）。 */
enum class KnowledgeItemType(val wire: String) {
    FILE("file"),
    NOTE("note"),
    URL("url"),
    DIRECTORY("directory"),
    ;

    companion object {
        fun fromWire(value: String?): KnowledgeItemType =
            entries.firstOrNull { it.wire == value } ?: FILE
    }
}

/** 条目生命周期状态。 */
enum class KnowledgeItemStatus(val wire: String) {
    PREPARING("preparing"),
    PROCESSING("processing"),
    READING("reading"),
    EMBEDDING("embedding"),
    COMPLETED("completed"),
    FAILED("failed"),
    DELETING("deleting"),
    ;

    val isActive: Boolean get() = this == PREPARING || this == PROCESSING || this == READING || this == EMBEDDING

    companion object {
        fun fromWire(value: String?): KnowledgeItemStatus =
            entries.firstOrNull { it.wire == value } ?: FAILED
    }
}

/** 检索分数的语义：ranking 为旧版纯排序分；relevance 为 [0,1] 的混合相关度分（当前检索统一返回 relevance）。 */
enum class ScoreKind { RANKING, RELEVANCE }

/** 本次检索实际走的链路：HYBRID = 向量 + 关键词融合；KEYWORD = 仅关键词（未配置嵌入或嵌入失败回退）。 */
enum class KnowledgeRetrievalMode(val label: String) {
    HYBRID("向量+关键词"),
    KEYWORD("关键词"),
}

data class KnowledgeBaseInfo(
    val id: String,
    val name: String,
    val description: String = "",
    val embeddingProviderId: String? = null,
    val embeddingModelId: String? = null,
    val embeddingDimensions: Int? = null,
    val rerankProviderId: String? = null,
    val rerankModelId: String? = null,
    val chunkSize: Int = 1024,
    val chunkOverlap: Int = 200,
    val chunkStrategy: ChunkStrategy = ChunkStrategy.STRUCTURED,
    val chunkSeparator: String = "\\n\\n",
    val threshold: Double? = null,
    val documentCount: Int = 5,
    val itemCount: Int = 0,
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val activeCount: Int = 0,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val usesEmbedding: Boolean
        get() = !embeddingModelId.isNullOrBlank() && embeddingDimensions != null && embeddingDimensions > 0

    val retrievalModeLabel: String get() = if (usesEmbedding) "向量+关键词" else "关键词"
}

data class KnowledgeItemInfo(
    val id: String,
    val baseId: String,
    val title: String,
    val type: KnowledgeItemType,
    val source: String,
    val status: KnowledgeItemStatus,
    val error: String? = null,
    val chunkCount: Int = 0,
    val relativePath: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

data class KnowledgeHit(
    val baseId: String,
    val baseName: String = "",
    val itemId: String,
    val chunkId: String,
    val unitIndex: Int = 0,
    val title: String,
    val source: String,
    val content: String,
    val score: Double,
    val scoreKind: ScoreKind = ScoreKind.RANKING,
    val rank: Int = 0,
    /** 本次检索实际使用的链路（混合 / 仅关键词）。 */
    val retrievalMode: KnowledgeRetrievalMode = KnowledgeRetrievalMode.KEYWORD,
    /** 配置了嵌入模型但本次向量路失败时的错误摘要；命中仍按关键词返回。 */
    val vectorFallback: String? = null,
)

data class DocumentSlice(
    val baseId: String,
    val itemId: String,
    val title: String,
    val text: String,
    val offset: Int,
    val totalChars: Int,
)

data class GrepMatch(
    val line: Int,
    val charStart: Int,
    val text: String,
)

/**
 * 知识库读写接口：工具层与检索只面向它，Room 实现放在 app 层，纯 JVM 单测可用 fake。
 */
interface KnowledgeStore {
    /** scope 为 null 表示不限制（用于 UI / 召回测试）；工具调用始终传 scope。 */
    suspend fun listBases(scope: Set<String>? = null): List<KnowledgeBaseInfo>

    suspend fun listItems(baseId: String): List<KnowledgeItemInfo>

    suspend fun itemInfo(itemId: String): KnowledgeItemInfo?

    suspend fun search(baseIds: List<String>, query: String, topK: Int): List<KnowledgeHit>

    suspend fun readDocument(itemId: String, offset: Int, limit: Int): DocumentSlice?

    suspend fun grepDocument(itemId: String, pattern: String, maxMatches: Int = 20): List<GrepMatch>

    suspend fun addNote(baseId: String, title: String, content: String): String

    suspend fun addUrl(baseId: String, url: String): String

    suspend fun deleteItem(itemId: String)

    suspend fun reindexItem(itemId: String)
}