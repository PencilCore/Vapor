// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 知识库配置。embedding 三字段同空（纯 BM25）或同非空（向量+关键词）。 */
@Entity(tableName = "knowledge_base")
data class KnowledgeBaseEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val embeddingProviderId: String? = null,
    val embeddingModelId: String? = null,
    val embeddingDimensions: Int? = null,
    val rerankProviderId: String? = null,
    val rerankModelId: String? = null,
    val chunkSize: Int = 1024,
    val chunkOverlap: Int = 200,
    val chunkStrategy: String = "structured",
    val chunkSeparator: String = "\\n\\n",
    val threshold: Double? = null,
    val documentCount: Int = 5,
    val createdAt: Long,
    val updatedAt: Long,
)

/** 知识库资料条目：用户添加的文件 / 笔记 / 链接（directory 为 P1 预留）。 */
@Entity(
    tableName = "knowledge_item",
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeBaseEntity::class,
            parentColumns = ["id"],
            childColumns = ["baseId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["baseId", "status"]),
        Index(value = ["baseId", "parentId"]),
        Index(value = ["baseId"]),
    ],
)
data class KnowledgeItemEntity(
    @PrimaryKey val id: String,
    val baseId: String,
    val parentId: String? = null,
    val type: String,
    val title: String,
    val source: String,
    val relativePath: String? = null,
    val status: String,
    val error: String? = null,
    val chunkCount: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
)

/** 规范化全文（派生数据，可由 raw/ 重新解析）。knowledge_chunk 的正文靠它切片得到。 */
@Entity(
    tableName = "knowledge_document",
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["itemId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["baseId"])],
)
data class KnowledgeDocumentEntity(
    @PrimaryKey val itemId: String,
    val baseId: String,
    val text: String,
    val contentHash: String,
    val updatedAt: Long,
)

/** 分块（派生数据）。不存正文，正文 = document.text.substring(charStart, charEnd)。 */
@Entity(
    tableName = "knowledge_chunk",
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["itemId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["itemId", "unitIndex"]),
        Index(value = ["baseId"]),
        Index(value = ["embeddingHash"]),
    ],
)
data class KnowledgeChunkEntity(
    @PrimaryKey val id: String,
    val baseId: String,
    val itemId: String,
    val unitIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val tokenCount: Int,
    val embeddingHash: String? = null,
)

/**
 * 知识库「标签模板」：定义一类记录的结构化字段（如 记账：金额 / 商户或程序 / 消费内容 / 类别 / 地点 / 时间）。
 * 闪记按模板抽取字段并打上标签，记录写入 [KbEntryEntity]；新类型只要新建一个标签，不改代码。
 */
@Entity(tableName = "kb_tag")
data class KbTagEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    /** 字段模板 JSON 数组：[{key,label,type,unit?,options?,required?,hint?}]。 */
    val fieldsJson: String,
    /** 闪记自动分析命中该标签时，是否自动记入知识库（默认开）。 */
    val autoAnalyze: Boolean = true,
    val builtin: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    /** 内置模板定义版本（非内置标签为 0）：用于 App 升级后把没被用户改过的内置模板同步到新版定义，见 KnowledgeTags.ensureDefaults。 */
    val templateVersion: Int = 0,
)

/** 标签下的一条结构化记录（知识库按标签分类的条目）：字段按所属标签的模板校验后存 fieldsJson。 */
@Entity(
    tableName = "kb_entry",
    indices = [
        Index(value = ["tagId"]),
        Index(value = ["noteId"]),
        Index(value = ["createdAt"]),
    ],
)
data class KbEntryEntity(
    @PrimaryKey val id: String,
    val tagId: String,
    val fieldsJson: String,
    /** 来源闪记（memory.id）；手动或无来源时为 null。 */
    val noteId: String? = null,
    val noteTitle: String? = null,
    val rawText: String? = null,
    /** 是否由闪记自动分析生成（false = 模型 / 用户手动记入）。 */
    val auto: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

/** 向量（派生数据）：小端 float32、L2 归一化；按 modelId + 文本哈希去重。 */
@Entity(tableName = "knowledge_embedding")
data class KnowledgeEmbeddingEntity(
    @PrimaryKey val id: String,
    val modelId: String,
    val dimensions: Int,
    val vector: ByteArray,
)

/** BM25 倒排表（派生数据）：chunkId + term 的词频。 */
@Entity(
    tableName = "knowledge_term",
    primaryKeys = ["chunkId", "term"],
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeChunkEntity::class,
            parentColumns = ["id"],
            childColumns = ["chunkId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["baseId", "term"])],
)
data class KnowledgeTermEntity(
    val chunkId: String,
    val term: String,
    val baseId: String,
    val tf: Int,
)