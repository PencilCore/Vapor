// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** 一次工具调用的持久化快照；与界面层的 ToolStep 字段一一对应。 */
@Serializable
data class ToolStepRecord(
    val callId: String,
    val toolName: String,
    val argumentsSummary: String,
    val command: String? = null,
    val resultSummary: String? = null,
    val status: String = "Running",
    val durationMs: Long? = null,
    val startedAt: Long = 0L,
    /** 调用这次工具前，模型刚完成的思考过程；折叠在派生步骤标签内，点击展开查看。 */
    val leadThinking: String = "",
    /** 该次工具调用产生的截图 / 图片路径（按出现顺序）。 */
    val images: List<String> = emptyList(),
)

/** 消息流里系统通知的持久化快照。 */
@Serializable
data class NoticeRecord(
    val kind: String,
    val detail: String? = null,
    val failureCode: String? = null,
    val attempt: Int = 0,
    val maxAttempts: Int = 0,
    val retrying: Boolean = false,
    val retryRecovered: Boolean = false,
)

/**
 * 用户附加的图片 / 文件附件快照。
 * - kind = "image"：图片，localPath 指向应用私有目录里的压缩副本（JPEG/PNG），发送时转 base64 交给视觉模型；
 * - kind = "file"：文本类文件（含 docx 抽取），localPath 指向抽取出的纯文本，发送时把正文注入提示词；
 *   textChars 为正文长度（截断后的字符数）。
 */
@Serializable
data class AttachmentRecord(
    val id: String,
    val kind: String,
    val name: String,
    val mimeType: String = "application/octet-stream",
    val sizeBytes: Long = 0L,
    val localPath: String = "",
    val originalPath: String = "",
    val textChars: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
)

/** 助手回答里一轮模型输出的片段：正文 / 思考 / 本轮工具调用 id。 */
@Serializable
data class AssistantRoundRecord(
    val text: String = "",
    val thinking: String = "",
    val callIds: List<String> = emptyList(),
)

/**
 * 一条回答引用的知识库片段快照：自动召回本轮实际注入的命中（与正文里的 `[Source N]` 顺序一致）。
 * 只存展示与回查需要的字段，旧消息没有该字段时按空列表读取。
 */
@Serializable
data class KnowledgeRefRecord(
    val baseId: String = "",
    val itemId: String = "",
    val chunkId: String = "",
    /** 条目标题快照（条目后续改名或删除后仍能展示引用）。 */
    val title: String = "",
    /** 来源说明快照（文件名 / 链接 / 「笔记」等）；旧数据可为空。 */
    val source: String = "",
    /** 命中片段的正文快照（截断后的字符数见调用方上限）。 */
    val content: String = "",
    /** 混合检索命中的相关性分数（0~1）。 */
    val score: Double = 0.0,
)

/**
 * 模型通过 deliver_files 交付给用户的文件 / 图片快照（聊天里展示为图片预览或文件卡片）。
 * - kind = "image"：图片（聊天里铺开预览）；kind = "file"：普通文件（文件卡片，可打开 / 分享）；
 * - localPath 指向应用私有交付目录 files/delivered/<id>/<name> 里的副本，原始产物被改动或删除也不影响已交付内容。
 */
@Serializable
data class DeliveredFileRecord(
    val id: String,
    val kind: String,
    val name: String,
    val mimeType: String = "application/octet-stream",
    val sizeBytes: Long = 0L,
    val localPath: String = "",
    /** 模型给出（规范化后）的来源路径，仅用于排查。 */
    val sourcePath: String = "",
    val width: Int = 0,
    val height: Int = 0,
)

/** 单条界面消息的持久化快照；id 沿用会话内的全局消息序号，保证重启后仍唯一。 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class MessageRecord(
    val id: Long,
    val role: String,
    val text: String = "",
    val thinking: String = "",
    val rounds: List<AssistantRoundRecord> = emptyList(),
    val pending: Boolean = false,
    val tools: List<ToolStepRecord> = emptyList(),
    val prompt: String? = null,
    val notice: NoticeRecord? = null,
    /** 用户消息附带的图片 / 文件（按添加顺序）。 */
    val attachments: List<AttachmentRecord> = emptyList(),
    /** 助手回复里由模型输出的图片（应用私有目录里的本地文件绝对路径，按出现顺序）。 */
    val images: List<String> = emptyList(),
    /** 模型通过 deliver_files 交付给用户的文件 / 图片（按交付顺序）；旧数据为空。 */
    val deliveredFiles: List<DeliveredFileRecord> = emptyList(),
    /** 本轮回答引用的知识库片段（自动召回实际注入的命中）；旧数据为空。 */
    val knowledgeRefs: List<KnowledgeRefRecord> = emptyList(),
    /** 会话树里的父节点 id；null 表示根节点。旧数据在加载时按顺序补成一条链。 */
    val parentId: Long? = null,
    /** 本轮真实墙钟耗时（毫秒）：从发起请求到收尾，不是工具耗时之和；旧数据为 null。 */
    val elapsedMs: Long? = null,
    /** 本轮模型 Token 消耗总量（输入 + 输出）；本地快指令 / 旧数据为 null。 */
    val tokens: Long? = null,
    /**
     * 载荷结构版本：见 [MessagePayloadCodec] 的升级约定；旧存档没有该字段时按 v1 读取。
     * 始终写出（@EncodeDefault ALWAYS），让后续版本能明确知道每条消息是按哪版结构落盘的。
     */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
) {
    companion object {
        /** message.payloadJson 的当前结构版本：改名 / 删字段 / 改类型 / 改语义时必须 +1 并补 [MessagePayloadCodec.migrate]。 */
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/** 一条会话及其完整消息列表。 */
data class ConversationRecord(
    val id: String,
    val title: String,
    val items: List<MessageRecord>,
    val createdAt: Long,
    val updatedAt: Long,
    val pinned: Boolean = false,
    /** 所属文件夹 id；null 表示根目录。 */
    val folderId: String? = null,
    /** 所属项目 id；null 表示未归属项目。 */
    val projectId: String? = null,
    /** 会话树当前停留的叶子节点 id；null 表示旧数据 / 空会话（加载时按顺序补链并取末尾）。 */
    val activeLeafId: Long? = null,
    /** 该会话选中的知识库 id（自动召回与 kb_* 工具的 scope）。 */
    val knowledgeBaseIds: List<String> = emptyList(),
    /** 该会话绑定的人格 id；null 表示未使用人格。 */
    val personaId: String? = null,
    /** 会话标签（规范化后的标签名列表，保序去重）。 */
    val tags: List<String> = emptyList(),
    /** 聊天模式：true 时不向模型下发任何工具，只做纯对话。 */
    val chatOnly: Boolean = false,
    /** 进入回收站的时间；null 表示不在回收站。 */
    val trashedAt: Long? = null,
    /** 归档时间；null 表示未归档。 */
    val archivedAt: Long? = null,
)
/**
 * 首屏用的会话摘要：会话元信息 + 消息条数 + 最后一条可展示消息的正文前缀（取数据库 payload 开头一小段，不解码整条消息）。
 * 消息正文不在这里，打开具体会话时再用 [VaporStore.loadConversationMessages] 懒加载。
 */
data class ConversationSummary(
    val record: ConversationRecord,
    val messageCount: Int,
    /** 最后一条可展示消息的正文原始前缀（未做泄漏标记清理，调用方按展示场景自行截断 / 清洗）。 */
    val previewRaw: String,
    /** 该会话中最大的消息 id（恢复全局自增序号用）。 */
    val lastItemId: Long,
)

/** 数据库原文命中关键词的一条消息（未懒加载会话的搜索用，调用方已解码核对）。 */
data class TextMessageHit(
    val conversationId: String,
    val ordinal: Int,
    val message: MessageRecord,
)

data class FolderRecord(
    val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/** 项目记录：独立工作区容器，管理项目指令、项目文件和项目内会话。 */
data class ProjectRecord(
    val id: String,
    val name: String,
    val icon: String = "📁",
    val description: String = "",
    val instructions: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * 记忆库条目（只属于记忆库）：文字笔记与长期事实 / 偏好。
 * - source 固定为 "note"（手动或 AI 保存）；闪记不进记忆库，见 [FlashRecord]。
 * - kind = "note"：文字笔记；"fact" / "preference"：长期事实 / 偏好，属于常驻用户画像，每轮注入系统提示词。
 */
data class MemoryRecord(
    val id: String,
    val createdAt: Long,
    val title: String,
    val text: String,
    val imagePath: String? = null,
    val sourcePackage: String? = null,
    val sourceApp: String? = null,
    val sourceTitle: String? = null,
    val source: String = "note",
    val kind: String = KIND_NOTE,
    val confidence: Float = 1f,
    val lastUsedAt: Long? = null,
    val hitCount: Int = 0,
    val auto: Boolean = false,
    val pinned: Boolean = false,
    val aiCategory: String? = null,
    val aiSummary: String? = null,
    val aiDetails: String? = null,
    val aiTags: String? = null,
    /** 结构化字段（JSON 对象字符串）：由分类模板约定的单条记录字段，如待办的 dueAt / done。 */
    val aiFields: String? = null,
    /** 多条同类记录（JSON 数组字符串）：如记账一屏多笔明细，每项是一组键值。 */
    val aiItems: String? = null,
    val analyzedAt: Long? = null,
    val knowledgeItemId: String? = null,
    /** 所属人格 id（空串 = 默认人格）；按人格隔离记忆：会话只注入 / 召回自己人格名下的记忆。 */
    val personaId: String = "",
    /** 进入回收站的时间；null 表示在正常列表中。回收站内可恢复或彻底删除。 */
    val trashedAt: Long? = null,
) {
    /** 标签列表（存储为逗号分隔）。 */
    val tagList: List<String>
        get() = aiTags.orEmpty().split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }

    /** 是否已经有 AI 分析结果。 */
    val analyzed: Boolean get() = analyzedAt != null && !aiSummary.isNullOrBlank()

    /** 是否属于常驻用户画像（长期事实 / 偏好）。 */
    val isProfile: Boolean get() = kind == KIND_FACT || kind == KIND_PREFERENCE

    /** 是否在回收站中。 */
    val trashed: Boolean get() = trashedAt != null

    companion object {
        const val KIND_NOTE = "note"
        const val KIND_FACT = "fact"
        const val KIND_PREFERENCE = "preference"
    }
}

/**
 * 闪记（flash capture）：三指上滑 / 小帮手按钮摘取的一屏内容（截图 + 读屏文本 + 来源）。
 * 只属于知识库：存独立 flash_capture 表，经 AI 分析后记入知识库标签（kb_entry.noteId = 闪记 id）；
 * 不进记忆库，不参与用户画像与每轮召回。
 */
data class FlashRecord(
    val id: String,
    val createdAt: Long,
    val title: String,
    val text: String,
    val imagePath: String? = null,
    val sourcePackage: String? = null,
    val sourceApp: String? = null,
    val sourceTitle: String? = null,
    val source: String = "gesture",
    val aiCategory: String? = null,
    val aiSummary: String? = null,
    val aiDetails: String? = null,
    val aiTags: String? = null,
    /** 结构化字段（JSON 对象字符串）：由分类模板约定的单条记录字段，如待办的 dueAt / done。 */
    val aiFields: String? = null,
    /** 多条同类记录（JSON 数组字符串）：如记账一屏多笔明细，每项是一组键值。 */
    val aiItems: String? = null,
    val analyzedAt: Long? = null,
    /** 进入回收站的时间；null 表示在正常闪记列表中。 */
    val trashedAt: Long? = null,
    /** 移入回收站时一并从知识库移除的记录条数（恢复时按这个数重新记入）。 */
    val trashedKbEntries: Int = 0,
) {
    /** 标签列表（存储为逗号分隔）。 */
    val tagList: List<String>
        get() = aiTags.orEmpty().split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }

    /** 是否已经有 AI 分析结果。 */
    val analyzed: Boolean get() = analyzedAt != null && !aiSummary.isNullOrBlank()

    /** 是否在回收站中。 */
    val trashed: Boolean get() = trashedAt != null
}

/** 自动化 · 经验卡：可复用的操作经验（触发条件 → 步骤 → 坑 → 验证方式）。 */
data class ExperienceRecord(
    val id: String,
    val createdAt: Long,
    val updatedAt: Long,
    val title: String,
    val trigger: String,
    val keywords: List<String> = emptyList(),
    /** 这张卡针对的 App（应用名或包名，如「示例应用」「com.example.app」）：当前虚拟屏/前台正是它时召回加权。 */
    val appHints: List<String> = emptyList(),
    val steps: List<String> = emptyList(),
    val preconditions: String? = null,
    val pitfalls: List<String> = emptyList(),
    val verification: String? = null,
    val sourceConversationId: String? = null,
    val sourceTitle: String? = null,
    val kind: String = "procedure",
    val confidence: Float = 0.65f,
    val hitCount: Int = 0,
    val lastUsedAt: Long? = null,
    val status: String = "active",
    val auto: Boolean = true,
    val lastFeedback: String? = null,
    /** 连续失败次数（success=true 后清零）；>= 2 的卡不再自动召回，且状态转待复核。 */
    val failCount: Int = 0,
    /** 最近一次失败反馈的时间。 */
    val lastFailedAt: Long? = null,
) {
    val active: Boolean get() = status == "active"
}

/** 一次运行的终态。 */
enum class RunStatus {
    RUNNING,
    COMPLETED,
    FAILED,
    ABORTED,
    INTERRUPTED,
}

/** 运行记录（用于重启后识别悬挂的运行）。 */
data class RunRecord(
    val id: String,
    val conversationId: String,
    val status: RunStatus,
    val startedAt: Long,
    val endedAt: Long? = null,
)

/** 一次已发生的模型调用消耗（来自 [UsageRecordEntity]），用于「总用量」汇总。 */
data class UsageRecord(
    val id: String,
    val conversationId: String,
    val model: String,
    val input: Long,
    val output: Long,
    val cacheRead: Long,
    val cacheWrite: Long,
    val reasoning: Long,
    val durationMs: Long,
    val timestamp: Long,
    val isSubagent: Boolean = false,
) {
    val totalTokens: Long get() = input + output
}