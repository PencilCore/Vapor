// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "conversation",
    indices = [Index("folderId"), Index("projectId")],
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val pinned: Boolean,
    /** 所属文件夹 id；null 表示根目录（未分组）。删除文件夹时由 DAO 事务置空，绝不删除会话。 */
    val folderId: String? = null,
    /** 所属项目 id；null 表示未归属项目。删除项目时只置空此字段，会话与消息保留。 */
    val projectId: String? = null,
    /** 会话树当前停留的叶子节点 id；null 表示旧数据或空会话。 */
    val activeLeafId: Long? = null,
    /** 该会话选中的知识库 id（逗号分隔）；null 表示未选择。 */
    val knowledgeBaseIds: String? = null,
    /** 该会话绑定的人格 id（见 App 侧 PersonaStore）；null 表示没有使用人格。 */
    val personaId: String? = null,
    /** 会话标签（逗号分隔，见 [ConversationTags]）；null 表示没有标签。 */
    val tags: String? = null,
    /** 聊天模式：true 时不向模型下发任何工具，只做纯对话。 */
    @ColumnInfo(defaultValue = "0") val chatOnly: Boolean = false,
    /** 进入回收站的时间；null 表示不在回收站。 */
    val trashedAt: Long? = null,
    /** 归档时间；null 表示未归档。 */
    val archivedAt: Long? = null,
)

/**
 * 会话文件夹：仅用于历史抽屉分组与 AI 工具管理。
 * 文件夹本身不持有会话外键约束；删除文件夹时在同一个事务里把其下会话的 folderId 置 null。
 */
@Entity(tableName = "folder")
data class FolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * 项目：一个独立的长期工作区，归档多条会话、项目指令与项目文件夹里的资料。
 * 项目文件本身放在应用私有目录 `files/projects/<projectId>/`，由 App 侧 ProjectStore 管理。
 */
@Entity(tableName = "project")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val icon: String = "📁",
    val description: String = "",
    /** 项目指令：自动注入项目内所有会话的系统提示词。 */
    val instructions: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * 消息行：payloadJson 存整条 [MessageRecord] 的 JSON。
 * rowId 自增仅用于存储；ordinal 决定会话内的展示顺序（重试通知可能插在助手占位之前）。
 */
@Entity(
    tableName = "message",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("conversationId")],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val conversationId: String,
    val ordinal: Int,
    val payloadJson: String,
)

/**
 * 闪记条目：三指上滑 / 小帮手摘取的一屏内容（截图 + 读屏文本 + 来源），只属于知识库。
 * imagePath 指向应用私有目录里的截图文件（可能为空：纯文字记录或截图失败）；
 * 与记忆库（memory 表）隔离，不参与用户画像与每轮召回；AI 分析结果记在这里，结构化记录写入 kb_entry。
 */
@Entity(tableName = "flash_capture", indices = [Index("createdAt")])
data class FlashCaptureEntity(
    @PrimaryKey val id: String,
    val createdAt: Long,
    val title: String,
    val text: String,
    val imagePath: String? = null,
    val sourcePackage: String? = null,
    val sourceApp: String? = null,
    val sourceTitle: String? = null,
    val source: String = "gesture",
    /** AI 分析结果：分类（记账 / 待办 / 日程 …）。null 表示尚未分析。 */
    val aiCategory: String? = null,
    /** AI 分析结果：一句话摘要。 */
    val aiSummary: String? = null,
    /** AI 分析结果：要点 / 结构化提取。 */
    val aiDetails: String? = null,
    /** AI 分析结果：标签，逗号分隔。 */
    val aiTags: String? = null,
    /** AI 分析结果：结构化字段（JSON 对象字符串），按分类模板约定。 */
    val aiFields: String? = null,
    /** AI 分析结果：多条同类记录（JSON 数组字符串），如记账的多笔明细。 */
    val aiItems: String? = null,
    /** 最近一次 AI 分析完成的时间；null 表示尚未分析。 */
    val analyzedAt: Long? = null,
    /** 进入回收站的时间；null 表示在正常闪记列表中。 */
    val trashedAt: Long? = null,
    /** 移入回收站时一并从知识库移除的记录条数（恢复时按这个数重新记入）。 */
    @ColumnInfo(defaultValue = "0") val trashedKbEntries: Int = 0,
)

/**
 * 记忆库条目（只属于记忆库）：文字笔记与长期事实 / 偏好。
 */
@Entity(tableName = "memory", indices = [Index("createdAt")])
data class MemoryEntity(
    @PrimaryKey val id: String,
    val createdAt: Long,
    val title: String,
    val text: String,
    val imagePath: String? = null,
    val sourcePackage: String? = null,
    val sourceApp: String? = null,
    val sourceTitle: String? = null,
    val source: String = "note",
    /** 条目类型：note 文字笔记；fact 长期事实；preference 长期偏好。fact / preference 组成常驻用户画像。 */
    val kind: String = "note",
    /** 置信度 0..1（显式保存为 1.0，自动提炼可更低）。 */
    val confidence: Float = 1f,
    /** 最近一次被自动召回使用的时间；null 表示从未被召回。 */
    val lastUsedAt: Long? = null,
    /** 被自动召回的次数。 */
    val hitCount: Int = 0,
    /** true = 模型/系统自动写入；false = 用户或手动动作写入。 */
    val auto: Boolean = false,
    val pinned: Boolean = false,
    /** AI 分析结果：分类（记账 / 待办 / 日程 …）。null 表示尚未分析。 */
    val aiCategory: String? = null,
    /** AI 分析结果：一句话摘要。 */
    val aiSummary: String? = null,
    /** AI 分析结果：要点 / 结构化提取（如记账的金额、商户、时间、分类）。 */
    val aiDetails: String? = null,
    /** AI 分析结果：标签，逗号分隔。 */
    val aiTags: String? = null,
    /** AI 分析结果：结构化字段（JSON 对象字符串），按分类模板约定。 */
    val aiFields: String? = null,
    /** AI 分析结果：多条同类记录（JSON 数组字符串），如记账的多笔明细。 */
    val aiItems: String? = null,
    /** 最近一次整理（AI 分析或手动填写）完成的时间；null 表示尚未分析 / 未手动填写过。 */
    val analyzedAt: Long? = null,
    /** 写入知识库后对应的 knowledge_item.id；null 表示尚未写入。 */
    val knowledgeItemId: String? = null,
    /** 所属人格 id（空串 = 默认人格）；记忆按人格隔离，只参与该人格会话的画像注入与自动召回。 */
    @ColumnInfo(defaultValue = "''") val personaId: String = "",
    /** 进入回收站的时间；null 表示在正常列表中。 */
    val trashedAt: Long? = null,
)

/**
 * 经验卡（自动化 · 经验库）：任务成功完成后由模型自动提炼，或由模型/用户手动保存的可复用操作经验。
 * 内容结构化：触发条件 → 步骤 → 坑 → 验证方式；带来源会话、置信度与复用反馈，用于下次类似任务召回。
 * 独立于会话保存：删除会话不会删除已经沉淀的经验。
 */
@Entity(tableName = "experience", indices = [Index("updatedAt"), Index("status")])
data class ExperienceEntity(
    @PrimaryKey val id: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** 经验名称（不超过 18 字）。 */
    val title: String,
    /** 触发条件：什么场景/意图下该用这条经验。 */
    val trigger: String,
    /** 关键词，逗号分隔（检索用）。 */
    val keywords: String,
    /** 针对的 App（应用名/包名，JSON 字符串数组；旧数据为 null）。 */
    val appHints: String? = null,
    /** 步骤列表（JSON 字符串数组）。 */
    val stepsJson: String,
    /** 前置条件。 */
    val preconditions: String? = null,
    /** 坑 / 注意事项（JSON 字符串数组）。 */
    val pitfallsJson: String = "[]",
    /** 验证方式：怎么确认做成了。 */
    val verification: String? = null,
    /** 来源会话 id / 标题，可追溯；手动保存可为空。 */
    val sourceConversationId: String? = null,
    val sourceTitle: String? = null,
    /** procedure（操作流程）/ preference（偏好做法）/ fact（事实型经验）。 */
    val kind: String = "procedure",
    /** 置信度 0..1，随反馈升降。 */
    val confidence: Float = 0.65f,
    /** 被反馈「有效」的复用次数。 */
    val hitCount: Int = 0,
    /** 最近一次反馈时间。 */
    val lastUsedAt: Long? = null,
    /** active（有效）/ needs_review（待复核）/ archived（已停用）。 */
    val status: String = "active",
    /** true = 自动提炼，false = 手动保存。 */
    val auto: Boolean = true,
    /** 最近一次反馈备注。 */
    val lastFeedback: String? = null,
    /** 连续失败次数（success=true 后清零）；>= 2 的卡不再自动召回。 */
    val failCount: Int = 0,
    /** 最近一次失败反馈的时间。 */
    val lastFailedAt: Long? = null,
)

@Entity(tableName = "run", indices = [Index("conversationId")])
data class RunEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val status: String,
    val startedAt: Long,
    val endedAt: Long?,
)

/**
 * 每个会话一行，保存最近一次可回放的模型转录（不含 SystemMessage，恢复时由编排层重新装配）。
 * transcriptJson 由 [TranscriptCodec] 生成。
 */
@Entity(tableName = "run_checkpoint", indices = [Index("conversationId")])
data class RunCheckpointEntity(
    @PrimaryKey val conversationId: String,
    val runId: String?,
    val transcriptJson: String,
    val updatedAt: Long,
)

/** 会话转录大小元信息：分行读取时先拿长度再分块，避免单行超过 CursorWindow 限制触发 SQLiteBlobTooBigException。 */
data class CheckpointSize(
    val conversationId: String,
    val charCount: Int,
)

/**
 * 模型用量流水：每行记录一次带回 usage 的模型响应（助手消息，或带 usage 的工具结果 / 子 Agent）。
 * [id] 由消息内容确定，同一会话重复落盘不会重复累计；独立于会话与转录保存，
 * 上下文压缩、分支切换、甚至删除会话后，已经发生过的消耗仍会计入「总用量」。
 */
@Entity(tableName = "usage_record", indices = [Index("conversationId"), Index("timestamp")])
data class UsageRecordEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val model: String,
    val input: Long,
    val output: Long,
    val cacheRead: Long,
    val cacheWrite: Long,
    val reasoning: Long,
    val durationMs: Long,
    val timestamp: Long,
    val isSubagent: Boolean,
)