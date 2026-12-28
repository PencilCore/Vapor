// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.Manifest
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import studio.unl.vapor.attachments.AttachmentLibrary
import studio.unl.vapor.attachments.AttachmentTools
import studio.unl.vapor.attachments.ATTACHMENT_TOOL_GROUP
import java.io.File
import studio.unl.vapor.resources.ResourceCatalog
import studio.unl.vapor.resources.ResourceManager
import studio.unl.vapor.resources.ResourceStatus
import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.toResourceSpec
import studio.unl.vapor.wake.WakeRuntime
import studio.unl.vapor.wake.WakeSettings
import studio.unl.vapor.wake.WakeStatus
import studio.unl.vapor.wake.WakeStore
import studio.unl.vapor.assistant.SystemHelperSettings
import studio.unl.vapor.assistant.SystemHelperStore
import studio.unl.vapor.workspace.linux.LinuxSandboxController
import studio.unl.vapor.workspace.linux.LinuxSandboxSpec
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.Agent
import com.pencilcore.vapor.core.AgentEvent
import com.pencilcore.vapor.core.AgentInitialState
import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AgentOptions
import com.pencilcore.vapor.core.AgentRequestUpdate
import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.ContentBlock
import com.pencilcore.vapor.core.ConversationRunState
import com.pencilcore.vapor.core.ConversationScope
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.IncompleteReplyAutoContinueConfig
import com.pencilcore.vapor.core.IncompleteReplyDetector
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.OutputAnomalyKind
import com.pencilcore.vapor.core.RepeatToolBreakerConfig
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ThinkingContent
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolExecutionMode
import com.pencilcore.vapor.core.ToolProtocolGuard
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.core.VisionCapability
import com.pencilcore.vapor.core.privacy.EndpointPolicy
import com.pencilcore.vapor.android.AccessibilityDiagnostics
import com.pencilcore.vapor.android.AccessibilityHealth
import com.pencilcore.vapor.android.AccessibilityRestartResult
import com.pencilcore.vapor.android.AppResolver
import com.pencilcore.vapor.android.BuiltinBrowser
import com.pencilcore.vapor.android.BuiltinTerminal
import com.pencilcore.vapor.android.CapabilityGate
import com.pencilcore.vapor.android.CapabilityStatus
import com.pencilcore.vapor.android.DeviceTools
import com.pencilcore.vapor.android.ForegroundOverlayBus
import com.pencilcore.vapor.android.VirtualDisplayOverlayBus
import com.pencilcore.vapor.android.ManagedPermission
import com.pencilcore.vapor.android.PermissionAutoRestore
import com.pencilcore.vapor.android.PermissionCenter
import com.pencilcore.vapor.android.PermissionTier
import com.pencilcore.vapor.android.RootAccess
import com.pencilcore.vapor.android.RootState
import com.pencilcore.vapor.android.LowSdkPolicy
import com.pencilcore.vapor.android.ShizukuGateway
import com.pencilcore.vapor.android.display.VirtualDisplayInfo
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import studio.unl.vapor.workspace.BrowserCdpRuntime
import studio.unl.vapor.overlay.AgentRunControl
import studio.unl.vapor.overlay.ForegroundBallHost
import studio.unl.vapor.overlay.ForegroundScreenAwakeHost
import studio.unl.vapor.workspace.WorkspaceSessionStore
import studio.unl.vapor.workspace.WorkspaceSessions
import com.pencilcore.vapor.orchestrator.ApprovalGate
import com.pencilcore.vapor.orchestrator.ApprovalRequest
import com.pencilcore.vapor.orchestrator.ContextCompactor
import com.pencilcore.vapor.orchestrator.CorePrompts
import com.pencilcore.vapor.orchestrator.HedgedStreamFn
import com.pencilcore.vapor.orchestrator.PromptBudgetReport
import com.pencilcore.vapor.orchestrator.PromptSectionView
import com.pencilcore.vapor.orchestrator.ResolvedToolEmbedder
import com.pencilcore.vapor.orchestrator.RetryObserver
import com.pencilcore.vapor.orchestrator.RetryingStreamFn
import com.pencilcore.vapor.orchestrator.ToolEmbedder
import com.pencilcore.vapor.orchestrator.ToolRetrievalResult
import com.pencilcore.vapor.orchestrator.VaporOrchestrator
import com.pencilcore.vapor.orchestrator.Skill
import com.pencilcore.vapor.orchestrator.SkillCatalog
import com.pencilcore.vapor.orchestrator.ToolExposure
import com.pencilcore.vapor.orchestrator.ToolRegistry
import com.pencilcore.vapor.knowledge.KnowledgeFileReadException
import com.pencilcore.vapor.knowledge.KnowledgeFileReader
import com.pencilcore.vapor.knowledge.KnowledgeTools
import com.pencilcore.vapor.provider.ProviderApi
import com.pencilcore.vapor.provider.ProviderRegistry
import studio.unl.vapor.knowledge.KnowledgeContextAugmenter
import studio.unl.vapor.knowledge.KnowledgeRepository
import com.pencilcore.vapor.web.WebPreferIds
import com.pencilcore.vapor.web.WebSearchConfig
import com.pencilcore.vapor.web.WebSearchResponse
import com.pencilcore.vapor.web.WebTools
import studio.unl.vapor.chat.AttachmentImportResult
import studio.unl.vapor.chat.AttachmentStore
import studio.unl.vapor.chat.ChatAttachment
import studio.unl.vapor.chat.ChatFailures
import studio.unl.vapor.chat.ChatNotice
import studio.unl.vapor.chat.ChatQueueReducer
import studio.unl.vapor.chat.ContinuePlan
import studio.unl.vapor.chat.DeliveredFile
import studio.unl.vapor.chat.mergeDeliveredFiles
import studio.unl.vapor.delivery.DeliverFilesTool
import studio.unl.vapor.delivery.resolveDeliverableSource
import studio.unl.vapor.delivery.parseDeliveredFilesDetails
import studio.unl.vapor.chat.NoticeKind
import studio.unl.vapor.chat.PermissionRequestNotice
import studio.unl.vapor.chat.QueueRecall
import studio.unl.vapor.chat.QueuedMessage
import studio.unl.vapor.chat.RunNotice
import studio.unl.vapor.chat.TurnHistory
import studio.unl.vapor.chat.appendContinuationText
import studio.unl.vapor.chat.appendContinuationThinking
import studio.unl.vapor.chat.appendSegmentText
import studio.unl.vapor.chat.appendNode
import studio.unl.vapor.chat.deepestLeafId
import studio.unl.vapor.chat.editUserBranch
import studio.unl.vapor.chat.hasInterruptedRunState
import studio.unl.vapor.chat.pathTo
import studio.unl.vapor.chat.rebuildTranscriptFromItems
import studio.unl.vapor.chat.removeNode
import studio.unl.vapor.chat.removeSubtree
import studio.unl.vapor.chat.resolvedLeafId
import studio.unl.vapor.chat.visibleItems
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.chat.prepareContinuation
import studio.unl.vapor.chat.repairInterruptedConversation
import studio.unl.vapor.chat.toRecord
import studio.unl.vapor.chat.toChatItems
import studio.unl.vapor.chat.toUi
import studio.unl.vapor.project.Project
import studio.unl.vapor.goal.Goal
import studio.unl.vapor.goal.GoalActionResult
import studio.unl.vapor.goal.GoalLogic
import studio.unl.vapor.goal.GoalPauseReason
import studio.unl.vapor.goal.GoalPrompts
import studio.unl.vapor.goal.GoalStatus
import studio.unl.vapor.goal.GoalStore
import studio.unl.vapor.project.ProjectFile
import studio.unl.vapor.project.ProjectImportResult
import studio.unl.vapor.project.ProjectStore
import com.pencilcore.vapor.data.ProjectRecord
import studio.unl.vapor.mcp.McpClientManager.Companion.MCP_TOOL_GROUP
import studio.unl.vapor.mcp.McpClientManager
import studio.unl.vapor.mcp.McpServerRuntime
import studio.unl.vapor.automation.ExperienceBank
import studio.unl.vapor.automation.ExperienceExtractOutcome
import studio.unl.vapor.automation.ExperienceTurnInput
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.memory.MemoryBank
import studio.unl.vapor.memory.isTrashExpired
import com.pencilcore.vapor.provider.openai.stripLeakedToolMarkup
import com.pencilcore.vapor.data.ConversationTags
import com.pencilcore.vapor.data.RunStatus
import com.pencilcore.vapor.data.TranscriptCodec
import com.pencilcore.vapor.data.UsageRecord
import com.pencilcore.vapor.data.VaporDatabase
import com.pencilcore.vapor.data.VaporStore
import com.pencilcore.vapor.data.usageRecordsFromTranscript
import studio.unl.vapor.work.ScreenWatchSampler
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.ToolStep
import studio.unl.vapor.work.WorkStage
import studio.unl.vapor.work.clipStageText
import studio.unl.vapor.work.detectWorkStage
import studio.unl.vapor.work.mergeToolResult
import studio.unl.vapor.work.mergeToolSteps
import studio.unl.vapor.work.specOf
import studio.unl.vapor.work.workStageLine
import java.util.concurrent.Executors
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private const val KEY_CURRENT_CONVERSATION = "current_conversation_id"
private const val KEY_CONVERSATION_MODEL_PREFIX = "conversation_model_v1_"
private const val PERSIST_DEBOUNCE_MS = 500L

/**
 * 助手回答按模型轮次切开的片段：一轮模型输出 = 一段正文（阶段正文或最终回答）+ 该轮思考过程 + 该轮发起的工具调用。
 * 界面上按「正文 → 思考过程 → 正文 → 思考过程」交替排布。
 */
data class AssistantRound(
    val text: String = "",
    val thinking: String = "",
    val callIds: List<String> = emptyList(),
)

/**
 * 助手消息运行期「此刻正在产出什么」：等待模型 / 流式思考 / 流式正文。
 * 只用于工作过程顶部准确显示阶段文案（避免模型已停下写字、正在等待或思考时还挂着「正在撰写回答…」），
 * 属于瞬时运行态，不落库；轮次结束后置回 null。
 */
enum class StreamPhase { Waiting, Thinking, Answering }

/** 把最新一轮（最后一轮）模型输出按 [transform] 更新，其余轮次原样保留。 */
private fun updateLastRound(
    rounds: List<AssistantRound>,
    transform: (AssistantRound) -> AssistantRound,
): List<AssistantRound> {
    if (rounds.isEmpty()) return listOf(transform(AssistantRound()))
    return rounds.dropLast(1) + transform(rounds.last())
}

/** 把这一轮流式快照里的工具调用 id 合并进该轮，保留首次出现顺序、去重。 */
private fun mergeRoundCallIds(existing: List<String>, incoming: List<String>): List<String> {
    if (incoming.isEmpty()) return existing
    val merged = existing.toMutableList()
    incoming.forEach { if (it !in merged) merged += it }
    return merged
}

/** 一条回答引用的知识库片段（自动召回实际注入的命中，顺序对应正文里的 `[Source N]`）；随消息一起落库。 */
data class KnowledgeRef(
    val baseId: String = "",
    val itemId: String = "",
    val chunkId: String = "",
    /** 条目标题快照（条目后续改名或删除后仍能展示引用）。 */
    val title: String = "",
    /** 来源说明快照（文件名 / 链接 / 「笔记」等）。 */
    val source: String = "",
    /** 命中片段的正文快照（超长截断后保存）。 */
    val content: String = "",
    /** 混合检索命中的相关性分数（0~1）。 */
    val score: Double = 0.0,
)

data class ChatItem(
    val id: Long,
    val role: String, // "user" | "assistant" | "command" | "notice"
    val text: String,
    val thinking: String = "",
    /** 助手回答按轮次切分的片段（正文 / 思考 / 工具调用），用于正文与思考过程交替排布；随消息一起落库。 */
    val rounds: List<AssistantRound> = emptyList(),
    val pending: Boolean = false,
    /** 本轮回答触发过的工具调用（按出现顺序），在 ChatScreen 中渲染为工作过程时间线。 */
    val tools: List<ToolStep> = emptyList(),
    /** 用户消息真正发给模型的提示词（模板展开后可能与气泡显示文本不同），重试 / 重新生成时复用。 */
    val prompt: String? = null,
    /** role == "notice" 时的系统通知内容（模型重试 / 运行失败 / 中断 / 停止 / 空结果）。 */
    val notice: ChatNotice? = null,
    /** 用户消息附带的图片 / 文件附件（按添加顺序）。 */
    val attachments: List<ChatAttachment> = emptyList(),
    /** 助手回复里由模型输出的图片（应用私有目录里的本地文件绝对路径，按出现顺序）。 */
    val images: List<String> = emptyList(),
    /** 模型通过 deliver_files 交付给用户的文件 / 图片（按交付顺序，聊天里展示为图片预览 + 文件卡片）；旧消息为空。 */
    val deliveredFiles: List<DeliveredFile> = emptyList(),
    /** 本轮回答引用的知识库片段（自动召回实际注入的命中，用于消息下方的「参考资料」面板）；旧消息为空。 */
    val knowledgeRefs: List<KnowledgeRef> = emptyList(),
    /** 会话树父节点 id；null 表示根节点（旧数据加载时补链）。 */
    val parentId: Long? = null,
    /** 运行期瞬时阶段：当前正在等待模型 / 思考 / 写正文；不落库，轮次结束或重新加载后为 null。 */
    val streamPhase: StreamPhase? = null,
    /** 本轮真实墙钟耗时（毫秒）：从发起这一轮到收尾完成，包含思考、等待与工具执行，不是工具耗时之和。 */
    val elapsedMs: Long? = null,
    /** 本轮模型 Token 消耗总量（输入 + 输出，含子 Agent）；本地快指令 / 旧消息为 null。 */
    val tokens: Long? = null,
)

/**
 * 把本轮用户提示词拆成内容块（用户文字 + 图片）；文字原样发送。
 */
internal fun userPromptContent(
    prompt: String,
    images: List<ImageContent> = emptyList(),
): List<ContentBlock> = buildList {
    if (prompt.isNotEmpty()) add(TextContent(prompt))
    addAll(images)
}

/**
 * 当前模型不是视觉模型时随用户消息附上的说明：图片没有发给模型，避免模型误以为看到了图。
 * 正常视觉模型不走这段文字——图片直接作为 image content 随消息发送。
 */
internal fun visionUnsupportedNote(images: List<ChatAttachment>): String =
    "（当前模型不支持图片输入，附带的图片未发送：${images.joinToString("、") { it.name.ifBlank { "未命名图片" } }}）"

/** 一条本地会话：标题、消息树、最后活跃时间、置顶标记与所属文件夹。 */
data class Conversation(
    val id: String,
    val title: String,
    /** 会话树的全部节点（扁平存放，父子关系见 [ChatItem.parentId]）；界面展示的是 activeLeafId 所在分支。 */
    val items: List<ChatItem>,
    val updatedAt: Long,
    val pinned: Boolean = false,
    val createdAt: Long = updatedAt,
    /** 所属文件夹 id；null 表示根目录。删除文件夹时只置空此字段，会话与消息保留。 */
    val folderId: String? = null,
    /** 所属项目 id；null 表示未归属项目。删除项目时只置空此字段，会话与消息保留。 */
    val projectId: String? = null,
    /** 会话树当前停留的叶子节点 id；null 表示旧数据或空会话（取末尾）。 */
    val activeLeafId: Long? = null,
    /** 该会话选中的知识库 id（自动召回与 kb_* 工具的 scope）。 */
    val knowledgeBaseIds: List<String> = emptyList(),
    /** 该会话绑定的人格 id；null 表示未使用人格。 */
    val personaId: String? = null,
    /** 会话标签（规范化后的标签名列表，保序去重）。 */
    val tags: List<String> = emptyList(),
    /** 对话模式：true = 聊天模式（轻量提示词，不挂 tool_search / subagent，也不做工具检索 / 任务分诊 / 知识召回；工具能力开启时只下发「聊天模式工具」清单里的普通工具，联网工具独立于工具能力和清单按联网总开关下发），false = 任务模式（完整 Agent）。 */
    val chatOnly: Boolean = false,
    /** 进入回收站的时间；null 表示不在回收站。 */
    val trashedAt: Long? = null,
    /** 归档时间；null 表示未归档。 */
    val archivedAt: Long? = null,
    /** 数据库摘要里的列表预览（未懒加载时用；已加载后改用 items 现算）。 */
    val preview: String = "",
    /** 数据库摘要里的消息条数（未懒加载时用于计数展示；-1 表示未知，新会话按 items 现算）。 */
    val messageCount: Int = -1,
    /** 消息正文是否已从数据库懒加载进 [items]；新会话与已加载会话为 true，启动时的历史会话摘要为 false。 */
    val itemsLoaded: Boolean = true,
    /** 临时会话：离开即弃，不落库、不进主列表 / 归档 / 回收站；在对话页右上角下拉里可关闭临时会话模式转为普通会话。 */
    val ephemeral: Boolean = false,
)

/** 从消息 payload 原文里抠附件路径时的结束字符（引号、转义符、空白、逗号 / 花括号）。 */
private val ATTACHMENT_PATH_TERMINATORS = charArrayOf('"', '\\', ' ', '\n', '\r', '\t', ',', '}')

/** 会话消息条数：已加载按内存消息数，未加载用数据库摘要里的计数。 */
internal fun Conversation.displayMessageCount(): Int = if (itemsLoaded) items.size else messageCount.coerceAtLeast(0)

/** 会话列表预览文本（60 字以内）：已加载取最后一条可展示消息，未加载直接用数据库摘要里清洗好的预览。 */
internal fun Conversation.displayPreview(): String {
    if (!itemsLoaded) return preview
    val raw = items.lastOrNull { it.role != "tool" && it.role != "notice" && it.text.isNotBlank() }
        ?.text.orEmpty().replace('\n', ' ').trim()
    if (raw.isEmpty()) return ""
    return if (raw.length <= 60) raw else raw.take(60).trimEnd() + "…"
}

/** 会话文件夹：只用于历史抽屉分组，不持有消息。 */
data class ConversationFolder(
    val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
)

data class PendingApproval(
    /** 发起这次工具调用的会话 id（多个会话可同时在后台运行，审批按会话归属排队）。 */
    val convId: String,
    val request: ApprovalRequest,
    val continuation: CancellableContinuation<Boolean>,
)

/** 进行中的一轮运行：记录会话、所属 agent 与占位助手消息，供重试观察与统一收尾使用。 */
private class ActiveTurn(
    val convId: String,
    val agent: Agent,
    /** 本轮当前正在写入的助手气泡；运行中收到胶囊追问时会在追问下面开一条新气泡，这里随之切换。 */
    var assistantItemId: Long,
    val runId: String,
    /** 本轮开始的单调时钟时间戳（elapsedRealtime），用于收尾时计算真实墙钟耗时。 */
    val startedAtMs: Long,
    /** 「继续」复用旧气泡时，之前几轮已经累计的真实耗时。 */
    val baseElapsedMs: Long = 0L,
    /** 「继续」复用旧气泡时，之前几轮已经累计的 Token 消耗量。 */
    val baseTokens: Long = 0L,
    /** 「继续」时复用已有助手气泡：新输出拼在这段已展示的正文 / 思考后面，而不是开新气泡。 */
    var appending: Boolean = false,
    var baseText: String = "",
    var baseThinking: String = "",
    /**
     * 当前这一轮模型输出要接在末尾的「已有思考」前缀：每轮开始时取气泡里此刻展示的思考
     * （「继续」首轮为续写前的已有思考），新一轮的思考接在它后面，并把重述合并掉——
     * 上一轮已经展示出来的思考不会被下一轮覆盖 / 吞掉。
     */
    var tailThinkingBase: String = baseThinking,
) {
    var retryNoticeId: Long? = null

    /** 本轮是否由用户点了停止（或插话打断），用来区分“主动停止”与“意外中断”。每轮独立，不与其他会话串台。 */
    var stopRequested: Boolean = false

    /** 已经追加进消息流、等待模型消费的胶囊追问文本（按提交顺序）；模型转录里出现对应 UserMessage 时依次消费。 */
    val pendingSupplements = ArrayDeque<String>()

    /** 追问前的助手气泡已收尾：切到追问下的新气泡，本轮累计正文 / 轮次状态从空白重新开始。 */
    fun beginFollowUpSegment() {
        committedText = ""
        finishedSegments = 0
        roundOpen = false
        retryNoticeId = null
        appending = false
        baseText = ""
        baseThinking = ""
        tailThinkingBase = ""
    }

    /** 本轮已写完的各段模型正文（跨多步工具循环累加），下一段流式输出时作为前缀保留，不覆盖前面的正文。 */
    var committedText: String = baseText
        private set

    /** 本轮已完成的模型输出段数；「继续」的首段仍按原始续写拼接，后续段之间用空行隔开。 */
    private var finishedSegments: Int = 0

    /** 当前是否已为正在流式输出的这条 AssistantMessage 建好对应的 [AssistantRound]。 */
    var roundOpen: Boolean = false

    /** 本轮「边生成边朗读」会话的归属标识（[VoiceController.beginLiveSpeak] 的返回值）；null 表示本轮没有在实时朗读。 */
    var liveSpeechOwner: Any? = null

    /** 当前这段正在实时朗读的模型输出对应的 token（每段新的 AssistantMessage 开始时清空换新）。 */
    var liveSpeakToken: Any? = null

    /** 本轮累计 Token 消耗量：每条模型响应的 input + output（优先用服务商返回的 totalTokens），含子 Agent。 */
    var totalTokens: Long = baseTokens
        private set

    fun addUsage(usage: com.pencilcore.vapor.core.Usage?) {
        if (usage == null) return
        val used = usage.totalTokens.takeIf { it > 0L } ?: (usage.input.coerceAtLeast(0L) + usage.output.coerceAtLeast(0L))
        if (used > 0L) totalTokens += used
    }

    /** 把当前正在流式输出的这一段正文接到此前已写完的正文后面。 */
    fun composeText(segment: String): String = when {
        finishedSegments == 0 && appending -> appendContinuationText(baseText, segment)
        else -> appendSegmentText(committedText, segment)
    }

    /** 一段模型输出收尾后计入已完成正文（阶段正文与最终回答都按正文累计）。 */
    fun commitText(segment: String) {
        committedText = composeText(segment)
        finishedSegments += 1
    }

    /** 服务商内容拦截：半截内容已清空，连同已完成正文与续写基数一起归零。 */
    fun handleContentFiltered() {
        committedText = ""
        finishedSegments = 0
    }
}

/**
 * 「Vapor 自身控制」工具触发的界面导航请求。由 MainActivity 负责顶层页面切换，
 * 对应页面（聊天 / 设置 / 编排）消费具体分区后通过 [ChatViewModel.consumeNavigation] 清空。
 */
data class VaporNavigation(
    val id: Long,
    val target: String,
    val section: String? = null,
)

/**
 * 默认「常用工具」白名单（每轮随请求直接下发给模型）：按工具优先级分析纳入 P0 核心 + P1 高频，
 * 并保留此前常驻的状态/记忆工具；其余工具一律按需加载（DEFERRED），由模型调用 tool_search 激活。
 * 用户可在「编排 → 工具」页逐个把工具在「常用 / 按需」之间自由移动，覆盖结果持久化到本地。
 */
internal val ALWAYS_DIRECT_TOOLS: Set<String> = setOf(
    // P0 核心：对话 / 记忆 / 知识库基础能力，必须常驻，避免热路径多一轮 tool_search
    "get_time",
    "memory_read", "memory_write", "kb_record", "kb_search", "kb_read",
    // P1 高频：设备状态、应用列表、虚拟屏、位置/联系人/日程/计时
    "get_device_info",
    "get_battery_status", "get_network_status",
    "list_apps",
    "display",
    "get_location", "search_contacts", "list_calendar_events",
    "set_timer",
    // 原有常驻：状态快照与总用量查看
    "get_memory_status", "get_device_state", "vapor_get_state", "vapor_get_usage",
    // 统一设置写入（键 → 值 的 changes）：改外观 / 触感 / 思考 / 审批 / 功能开关 / 工具开关一步到位；
    // 键名 / 允许值 / 范围先用 vapor_search_settings 按需查（键目录不再常驻在写入工具 schema 里）
    "vapor_search_settings", "vapor_update_settings",
    // 交互：需要向用户澄清时随时可问
    "ask_question",
    // 持久目标（Goal）：长任务跨轮 / 跨压缩持续推进，模型要随时能看到这三个小 schema（create / get / update）
    CREATE_GOAL_TOOL_NAME, GET_GOAL_TOOL_NAME, UPDATE_GOAL_TOOL_NAME,
)

// 以下工具已从默认常驻表移到按需（DEFERRED）：仍完整注册、仍出现在系统提示「Tools on demand」索引里，
// 模型可以按名字直接调用，首次调用时由 orchestrator 自动激活并加载 schema；也随时可用 tool_search / 检索召回。
// 移出原因都是「低频使用 + schema 很大」或「按需联网」：
//   - web_search / web_fetch / browser：联网搜索与内置浏览器默认不下发（不占每轮上下文），
//     在「编排 → 工具 → 联网与浏览器」里由各自的分级开关切到「常驻」时才会每轮直接下发
//   - foreground（用户明确要求操作主屏时才用）
//   - vapor_read_conversation、vapor_get_prices、vapor_set_model_price（查看旧会话 / 查价写价，低频）
//   - experience_save、experience_feedback（任务结束才用）
//   - kb_tag_list、kb_tag_get、kb_entry_list、kb_aggregate（知识库/记账的查询与统计，记录仍由常驻的 kb_record 写入）
//   - terminal（854 tokens）、screenshot（598）、deliver_files（579）、experience_search（437）：
//     schema 偏大且只在特定任务用；索引里带必填参数名，可按名直调或由检索 / tool_search 激活
// 用户手动设为「常用」的覆盖优先于这里的默认值，不受影响。
internal val ON_DEMAND_MOVED_TOOLS: Set<String> = setOf(
    "web_search", "web_fetch", "browser",
    "foreground",
    "vapor_read_conversation",
    "vapor_get_prices", "vapor_set_model_price",
    "experience_save", "experience_feedback",
    "kb_tag_list", "kb_tag_get", "kb_entry_list", "kb_aggregate",
    "terminal", "screenshot", "deliver_files", "experience_search",
)

private const val KEY_TOOL_DIRECT_OVERRIDES = "tool_exposure_direct_v1"
private const val KEY_TOOL_DEFERRED_OVERRIDES = "tool_exposure_deferred_v1"
/** 屏幕倾向会调整默认曝光的一对屏幕工具：前台倾向时 foreground 常驻、display 按需。 */
internal val SCREEN_TENDENCY_TOOLS: List<String> = listOf("display", "foreground")
/** 联网搜索一组工具（web_search / web_fetch），与内置浏览器 browser 是联网倾向二维开关的两列。 */
internal val NETWORK_SEARCH_TOOLS: List<String> = listOf("web_search", "web_fetch")
/** 联网倾向会调整默认曝光 / 在「仅」时停用的三件联网工具。 */
internal val NETWORK_TENDENCY_TOOLS: List<String> = NETWORK_SEARCH_TOOLS + "browser"

/**
 * 知识库资料工具（knowledge 组，`KnowledgeTools.TOOL_GROUP`）：只管理知识库资料（笔记 / 文件 / 链接），随 `settings.knowledge.enabled` 启停。
 * 与 [KNOWLEDGE_RECORD_TOOLS] 分开，系统提示里两套工具要分开描述（记录不是知识库资料）。
 */
internal val KNOWLEDGE_DOC_TOOLS: Set<String> = setOf("kb_list", "kb_search", "kb_read", "kb_manage")

/**
 * 记录工具（knowledge_tags 组，`KNOWLEDGE_TAG_GROUP`）：只操作「库 → 闪记 → 记录」里的结构化记录，
 * 不是知识库资料；同样随 `settings.knowledge.enabled` 启停（总开关关着时不能只剩这套 kb_* 工具，否则模型会把记录当成知识库来导入资料）。
 */
internal val KNOWLEDGE_RECORD_TOOLS: Set<String> = setOf(
    "kb_tag_list", "kb_tag_get", "kb_tag_create", "kb_record", "kb_entry_list", "kb_aggregate", "kb_entry_delete",
)

/**
 * 联网倾向为「仅」时在工具注册表里硬停用的联网工具：仅联网停用 browser，仅浏览器停用 web_search / web_fetch。
 * 停用后不下发、不进按需索引、tool_search 搜不到、按名直调也会被 orchestrator 拒绝；「倾向」不在这里处理（只调曝光）。
 */
internal fun networkTendencyBlockedTools(tendency: NetworkTendency): Set<String> = when (tendency) {
    NetworkTendency.WEB_SEARCH_ONLY -> setOf("browser")
    NetworkTendency.BROWSER_ONLY -> NETWORK_SEARCH_TOOLS.toSet()
    else -> emptySet()
}
/** 联网搜索工具组（web_search / web_fetch），总开关是 settings.webSearch.enabled。 */
internal const val GROUP_WEB = "web"
/** 内置浏览器工具组（browser），总开关是 settings.browser.enabled。 */
internal const val GROUP_BROWSER = "browser"

/**
 * 已被 `display`（后台虚拟屏）/ `foreground`（真实主屏）完整取代的旧无障碍/旧打开工具：
 * 默认不启用（仍注册、可在「编排 → 工具」里手动打开，也仍可按名调用）。
 * 这些工具和 display 的描述高度重合，留在启用池里会占检索候选名额、被 tool_search 顺手激活、
 * 甚至诱导模型走旧路径（先 open_app/read_screen 绕几圈才换 display），白白多出好几步和几万 token。
 */
internal val LEGACY_TOOLS_REPLACED_BY_SCREEN_TOOLS: Set<String> = setOf(
    "open_app", "read_screen", "take_screenshot",
    "click_text", "tap_coordinates", "swipe_screen", "set_input_text",
)

/** 旧版新对话首屏上次选中的人格 id；只在还没有整份配置快照（[KEY_LAST_NEW_CHAT_CONFIG]）时作兜底。 */
private const val KEY_PERSONA_ID = "pending_persona_id_v1"
/** 旧版新对话首屏上次选中的对话模式（true = 聊天模式）；只在还没有整份配置快照时作兜底。 */
private const val KEY_PENDING_CHAT_ONLY = "pending_chat_only_v2"
/** 上次新建会话的整份聊天配置（[NewChatConfig] JSON）：新建页默认沿用它。 */
private const val KEY_LAST_NEW_CHAT_CONFIG = "last_new_chat_config_v1"
/** chat / task 两种对话模式各自记住的开关快照（工具能力 / 联网搜索 / 虚拟屏）前缀。 */
private const val KEY_MODE_SWITCH_MEMORY_PREFIX = "mode_switch_memory_v1_"
/** 每个会话已忽略的「新开会话建议」最高等级（SharedPreferences key 前缀 + 会话 id）。 */
private const val KEY_SUGGESTION_DISMISSED_PREFIX = "new_chat_suggestion_dismissed_"
/** 用量统计的清零水位（毫秒时间戳）：早于等于该时间的转录用量不再计入流水（设置 → 清空数据 → 用量统计）。 */
private const val KEY_USAGE_CLEARED_AT = "usage_cleared_at"

/** 虚拟屏能力（后台虚拟屏 display 工具）是否开启：读工具开关里的单工具覆盖，默认开启。 */
internal fun VaporSettings.virtualDisplayEnabled(): Boolean = toolEnabledOverrides["display"] != false

/** 注册时的曝光策略：白名单内 DIRECT 常驻，其余默认 DEFERRED；用户覆盖 > 屏幕倾向 / 联网倾向调整 > 默认白名单。 */
internal fun exposureOf(
    name: String,
    directOverrides: Set<String> = emptySet(),
    deferredOverrides: Set<String> = emptySet(),
    screenTendency: ScreenTendency = ScreenTendency.AUTO,
    /** 虚拟屏能力是否开启；关闭时与前台倾向同样处理：foreground 提为常驻、display 移入按需。 */
    virtualDisplayEnabled: Boolean = true,
    /**
     * 联网倾向：倾向联网 / 仅联网把 web_search、web_fetch 提为常驻、browser 移入按需；
     * 倾向浏览器 / 仅浏览器反过来把 browser 提为常驻、web_search、web_fetch 移入按需；自动沿用默认（三者按需）。
     * 「仅」对另一组工具的硬停用走 enabled（见 [networkTendencyBlockedTools]），不靠曝光。
     */
    networkTendency: NetworkTendency = NetworkTendency.AUTO,
): ToolExposure {
    val foregroundOnly = screenTendency.preferForeground || !virtualDisplayEnabled
    return when {
        name in directOverrides -> ToolExposure.DIRECT
        name in deferredOverrides -> ToolExposure.DEFERRED
        // 屏幕倾向是前台（倾向前台 / 仅前台）或虚拟屏能力已关：foreground 提为常驻，display 移入按需（仍可按名直调 / tool_search 调出作兜底），
        // 避免模型只看到 display 的完整 schema 而继续走后台虚拟屏。
        foregroundOnly && name == "foreground" -> ToolExposure.DIRECT
        foregroundOnly && name == "display" -> ToolExposure.DEFERRED
        // 联网倾向：选中的方向提为常驻（每轮直接下发完整 schema），另一方向保持 / 移入按需（仍可 tool_search 调出作兜底）。
        networkTendency.preferBrowser && name == "browser" -> ToolExposure.DIRECT
        networkTendency.preferBrowser && name in NETWORK_SEARCH_TOOLS -> ToolExposure.DEFERRED
        networkTendency.preferWebSearch && name in NETWORK_SEARCH_TOOLS -> ToolExposure.DIRECT
        networkTendency.preferWebSearch && name == "browser" -> ToolExposure.DEFERRED
        name in ALWAYS_DIRECT_TOOLS -> ToolExposure.DIRECT
        else -> ToolExposure.DEFERRED
    }
}

/**
 * 曝光与自动召回用的有效联网倾向：所选方向的联网开关没开、但另一方向还开着时按自动处理，
 * 避免把唯一还能用的另一入口也压成按需并排除召回（提示词里也写明「首选入口已关，另一入口是唯一联网入口」）；
 * 「仅」时另一组本来就被停用，无论首选开没开都不影响。
 */
internal fun effectiveNetworkTendency(settings: VaporSettings): NetworkTendency {
    val tendency = settings.activeNetworkTendency
    return when {
        tendency.preferWebSearch && !settings.webSearch.enabled && settings.browser.enabled -> NetworkTendency.AUTO
        tendency.preferBrowser && !settings.browser.enabled && settings.webSearch.enabled -> NetworkTendency.AUTO
        else -> tendency
    }
}

/** 编排页展示用的工具快照。 */
data class OrchestrationToolInfo(
    val name: String,
    val group: String,
    val description: String,
    val deferred: Boolean,
    val sensitive: Boolean,
    val enabled: Boolean,
    val tier: PermissionTier = PermissionTier.NORMAL,
)

/** 编排页展示用的提示词段快照；[requiresTools] 非空表示该段只在对应工具可见时才注入。 */
data class OrchestrationPromptSection(
    val id: String,
    val priority: Int,
    val title: String?,
    val content: String,
    val requiresTools: List<String> = emptyList(),
)

/** 编排页「提示词分段」里的未参与分段：已注册但本次没有拼进系统提示词，以及原因。 */
data class OrchestrationSkippedSection(
    val id: String,
    val priority: Int,
    val title: String?,
    val reason: String,
)

/** 编排页提示词页快照：分段、未参与分段与拼装预览同源，三者逐段对得上。 */
data class OrchestrationPromptSnapshot(
    val sections: List<OrchestrationPromptSection>,
    val skipped: List<OrchestrationSkippedSection>,
    val preview: String,
)

/** 编排页展示用的技能快照。 */
data class OrchestrationSkillInfo(
    val name: String,
    val description: String,
    val allowedTools: List<String>?,
    val bodyLength: Int,
    /** builtin = 内置（只读，可禁用）；user = 用户导入 / 自建。 */
    val source: String = Skill.SOURCE_BUILTIN,
    val enabled: Boolean = true,
    /** 用户技能目录里随包安装的附带资源（相对路径，不含 SKILL.md）。 */
    val files: List<String> = emptyList(),
)

/**
 * 任务完成后的内联经验卡建议：跟在最后一条助手正文后面、随对话流一起滚动显示，
 * 不再用居中弹框打断用户；用户点「提炼为经验卡」后才真正请求模型。
 */
data class ExperienceSuggestion(
    val conversationId: String,
    val assistantItemId: Long,
    val conversationTitle: String,
    val stepCount: Int,
    val threshold: Int,
    val turn: ExperienceTurnInput,
)

/**
 * 「推测三个问题」：跟在最后一条助手正文后面的 3 个可点击追问（由本次对话请求的模型根据本轮对话推测）。
 * 只在 [conversationId] 会话里、且会话最后一条消息仍是 [assistantItemId] 时显示；点任意一条即作为用户消息发出。
 */
data class FollowUpSuggestions(
    val conversationId: String,
    val assistantItemId: Long,
    val questions: List<String>,
)

/**
 * 自动总结标题失败时在输入区上方展示的提示数据（内联提示条，出现几秒后自动收起）。
 * [id] 递增：连续失败时界面能重新弹出并重新计时。
 */
data class TitleSummaryFailureUi(
    val id: Long,
    val conversationId: String,
    val assistantItemId: Long,
    /** 失败原因（中文原文，界面层按词典本地化）。 */
    val reason: String,
)

/**
 * 开启分支成功后的短暂提示（输入区上方内联提示条，几秒后自动收起）：
 * 说明已复制成新会话、原会话保留，并提供「返回原会话」。
 */
data class BranchCreatedUi(
    val id: Long,
    /** 刚创建出来的分支会话 id：提示条只在当前正看这个会话时显示。 */
    val conversationId: String,
    val sourceConversationId: String,
    val sourceTitle: String,
)

/**
 * 新建页沿用原会话配置时的提示条数据：说明当前新建页的模式 / 人格 / 知识库 / 项目
 * 是从原会话带过来的（用消息开新对话 / 主页长按「复用聊天配置」），可在这里调整后再发送。
 */
data class NewChatCarryNotice(
    val id: Long,
    val sourceTitle: String,
)

/** 旧版默认标题保留的字符数：超出时截断并补「…」。只用于识别 / 迁移历史会话的默认标题。 */
private const val DEFAULT_TITLE_MAX_CHARS = 20
/** 「推测三个问题」拼上下文时每条消息最多带的字符数（避免一条超长回答把前面的对话全挤掉）。 */
private const val MAX_FOLLOW_UP_TURN_CHARS = 800

/**
 * 默认会话标题：取首条消息首行原文，不截断、不加省略号（过长时由主界面列表用跑马灯展示完整标题）；
 * 没有文字时退回「新对话」。
 */
internal fun defaultConversationTitle(firstPrompt: String): String {
    val line = firstPrompt.lineSequence().firstOrNull().orEmpty().trim()
    return line.ifEmpty { "新对话" }
}

/** 旧版默认标题规则（首行超 20 字截断并补「…」）：只用来识别历史会话是否还停留在默认标题。 */
internal fun legacyDefaultConversationTitle(firstPrompt: String): String {
    val line = firstPrompt.lineSequence().firstOrNull().orEmpty().trim()
    if (line.isEmpty()) return "新对话"
    return if (line.length <= DEFAULT_TITLE_MAX_CHARS) line else line.take(DEFAULT_TITLE_MAX_CHARS).trimEnd() + "…"
}

/**
 * 把旧版截断的默认标题（前 20 字 + 「…」）还原成首条消息的完整标题；不是旧版默认标题时返回 null。
 * 只在消息正文已加载（拿得到首条用户消息原文）时调用。
 */
internal fun upgradeLegacyDefaultTitle(items: List<ChatItem>, currentTitle: String): String? {
    if (!currentTitle.endsWith("…")) return null
    val firstUser = items.firstOrNull { it.role == "user" } ?: return null
    val firstPrompt = firstUser.text.ifEmpty { firstUser.attachments.firstOrNull()?.name.orEmpty() }
    if (currentTitle != legacyDefaultConversationTitle(firstPrompt)) return null
    return defaultConversationTitle(firstPrompt).takeIf { it != currentTitle }
}

/**
 * 自动总结标题前判断「会话标题是否仍是系统生成的默认标题」。
 * 建会话时的标题用 `displayText.ifEmpty { 首个附件名 }` 生成（只发一张图时标题就是图片名）；
 * 带开场白的人格建会话时，标题直接取人格名（开场白成为第一条消息，参见 createConversation），
 * 这里必须按同一套规则比较；否则按空文字算出的「新对话」永远对不上（只发图的会话），
 * 人格名也对不上首条消息（带开场白的会话），它们就永远不会自动总结标题。
 *
 * [greetingDefaultTitle]：会话以人格开场白开头时，建会话用的默认标题（人格名）；其他情况传 null。
 */
internal fun isTitleStillDefaultForFirstUser(
    firstUser: ChatItem,
    currentTitle: String,
    greetingDefaultTitle: String? = null,
): Boolean {
    val firstPrompt = firstUser.text.ifEmpty { firstUser.attachments.firstOrNull()?.name.orEmpty() }
    // 兼容旧版截断标题（前 20 字 + 「…」）：历史会话仍能被认作默认标题，继续走自动总结。
    return currentTitle == defaultConversationTitle(firstPrompt) ||
        currentTitle == legacyDefaultConversationTitle(firstPrompt) ||
        (!greetingDefaultTitle.isNullOrEmpty() && currentTitle == greetingDefaultTitle)
}

class ChatViewModel(application: Application) : AndroidViewModel(application) {
    init { StartupPerf.start("ChatViewModel 构造") }

    /** 成员函数里取 Application（AndroidViewModel 的 application 属性在新版 lifecycle 中不可见）。 */
    private val appContext: Application get() = getApplication()

    /** 工作台会话仓库：按对话 id 隔离各自的浏览器与终端；随 ViewModel 存活，划出划入不丢现场。 */
    val workspaceStore = WorkspaceSessionStore(application)

    /** 当前对话的工作台会话（浏览器 / 终端各自独立，切换对话自动切到那套）。 */
    val workspaceSessions: WorkspaceSessions
        get() = workspaceStore.forConversation(currentConversationId)

    /** 外部 CDP 桥：127.0.0.1 自建 WebSocket + HTTP 发现服务器，token / 端口见 logcat 的 VaporCdp。 */
    private val cdpRuntime = BrowserCdpRuntime(workspaceStore)

    init {
        // 必须在 deviceTools / orchestrator 构建之前注册：工具注册时 CapabilityGate 要判定内置浏览器可用。
        // driver 是按界面当前会话路由的兜底；driverResolver 让每个后台会话的 AI 都落到自己那份工作台上。
        BuiltinBrowser.driver = workspaceStore.driver
        BuiltinBrowser.driverResolver = { convId -> workspaceStore.driverFor(convId) }
        BuiltinTerminal.driver = workspaceStore.terminalDriver
        BuiltinTerminal.driverResolver = { convId -> workspaceStore.terminalDriverFor(convId) }
        BuiltinTerminal.linuxDriver = workspaceStore.linuxTerminalDriver
        BuiltinTerminal.linuxDriverResolver = { convId -> workspaceStore.linuxTerminalDriverFor(convId) }
        // 外部 CDP 桥（WebView 调试开关 + 本地端口监听）不在这里启动：冷启动时它可能耗时数秒，
        // 挪到首屏恢复完成之后再异步启动，见 startCdpRuntimeDeferred()。
        // 虚拟屏浮层的暂停/继续/停止/补充落到当前聊天 run；浮层只通过这个桥接调用。
        AgentRunControl.bind(
            onStop = { onMainThread { stop() } },
            onSupplement = { text -> onMainThread { supplementRunningTurn(text) } },
        )
        StartupPerf.lap("构造·工具绑定")
        }

    /**
     * 外部 CDP 桥延后启动：等首屏会话列表发布、[restoreDone] 置真之后再在后台线程启动，
     * 不占用冷启动关键路径。失败时退回主线程再试一次（个别系统要求 WebView 相关调用在主线程）。
     */
    private fun startCdpRuntimeDeferred() {
        viewModelScope.launch(Dispatchers.IO) {
            val started = runCatching { cdpRuntime.start() }
            if (started.isFailure) {
                android.util.Log.w("VaporCdp", "CDP 桥后台启动失败，改在主线程重试", started.exceptionOrNull())
                withContext(Dispatchers.Main) {
                    runCatching { cdpRuntime.start() }.onFailure {
                        android.util.Log.w("VaporCdp", "CDP 桥主线程重试仍失败", it)
                    }
                }
            }
        }
    }

    private val store = SettingsStore(application)
    /** 用户技能与内置技能开关的本机存储；编排页导入 / 编辑 / 删除后立即生效。 */
    private val skillStore by lazy { SkillStore(getApplication()) }
    /** 离线语音：模型按需下载、输入框语音识别、回复朗读（与聊天页共用同一实例，跨页面保持下载与播放状态）。 */
    val voice = studio.unl.vapor.voice.VoiceController(application)
    private val provider = ProviderRegistry.shared
    private val deviceGate = CapabilityGate(application)
    private val deviceToolsOwner = DeviceTools(application, deviceGate)
    private val deviceTools = deviceToolsOwner.all()
    private val permissionCenter = PermissionCenter(application, deviceGate)
    private val toolTiers: Map<String, PermissionTier> = deviceTools.associate { it.tool.name to it.tier }

    /** 会话持久化：单线程调度器保证「开始运行 → 保存会话 → 结束运行」的写入顺序。 */
    private val database = VaporDatabase.create(application)
    private val vaporStore = VaporStore(database.dao())
    private val persistDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val sessionPrefs = application.getSharedPreferences("vapor_ui", Context.MODE_PRIVATE)
    init { StartupPerf.lap("构造·数据库+首选项+设备工具") }

    /** 人格列表的本地持久化（JSON）。 */
    private val personaStore = PersonaStore(application)

    /** 用户侧人设（{{user}}）：全局一份。 */
    var userPersona by mutableStateOf(personaStore.loadUserPersona())

    /** 各会话的宏变量表（{{setvar}} / {{addvar}} 写入；进程重启后清空）；并发表：新建页 token 估算会在后台线程读人格宏。 */
    private val roleplayVars = java.util.concurrent.ConcurrentHashMap<String, MutableMap<String, String>>()

    /** 全部人格：新建 / 编辑 / 删除都整体更新并落盘。 */
    var personas by mutableStateOf(PersonaStore.orderPersonas(personaStore.load()))
        private set

    /** 预设人格的覆盖提示词 + 全局覆盖提示词；保存后下一轮开跑时按最新内容重拼系统提示词。 */
    var personaOverrides by mutableStateOf(personaStore.loadOverrides())
        private set

    /**
     * 用户自定义的「默认人格」设定；null = 出厂默认（不附加额外设定，保持 Vapor 默认风格）。
     * 独立于 [personas] 存档，不占用待选人格 id；会话仍是「未绑定人格」，只是拼系统提示词时把这份设定当作默认人格的 Persona 段。
     */
    var defaultPersona by mutableStateOf(personaStore.loadDefaultPersona())
        private set

    /** 默认人格是否被用户改过（「恢复默认」可用的前提）。 */
    val defaultPersonaCustomized: Boolean
        get() = defaultPersona != null

    /** 内置预设人格：可直接当作人格选用（id 形如 "preset:tutor"），只读，可在其上叠加覆盖提示词。 */
    val presetPersonas: List<Persona>
        get() = PersonaStore.presetPersonas()

    /** 所有可选人格：我的人格（置顶优先）在前，内置预设人格在后。 */
    val allPersonas: List<Persona>
        get() = personas + presetPersonas

    /** 按 id 查找可选人格（自定义人格或预设人格）；空串 / 找不到时返回 null。 */
    fun findPersonaById(personaId: String?): Persona? {
        val id = personaId?.trim().orEmpty()
        if (id.isEmpty()) return null
        return allPersonas.firstOrNull { it.id == id }
    }

    /**
     * 上次新建会话的聊天配置（模式 / 人格 / 知识库 / 项目）：新建页默认整份沿用它。
     * 旧版本只有分散保存的待选模式 / 人格、没有整份快照时用它们兜底（知识库 / 项目为空）。
     * 用 Compose 状态持有：设置页「新对话默认人格」等界面经 [defaultNewChatPersonaId] 读它，切换后要立刻重组刷新。
     */
    private var lastNewChatConfig: NewChatConfig by mutableStateOf(
        NewChatConfig.decode(
            sessionPrefs.getString(KEY_LAST_NEW_CHAT_CONFIG, null),
        ) ?: NewChatConfig(
            chatOnly = sessionPrefs.getBoolean(KEY_PENDING_CHAT_ONLY, false),
            personaId = sessionPrefs.getString(KEY_PERSONA_ID, "").orEmpty(),
        ),
    )

    /** 新对话首屏待用的人格 id；空串表示不使用人格。默认取「上次新建会话的配置」，在新建页里可临时调整。 */
    var pendingPersonaId by mutableStateOf(
        lastNewChatConfig.personaId.takeIf { id -> allPersonas.any { it.id == id } }.orEmpty(),
    )
        private set

    /** 新对话首屏待用的对话模式：true = 聊天模式（轻量提示词），false = 任务模式（完整 Agent）。默认取「上次新建会话的配置」。 */
    var pendingChatOnly by mutableStateOf(lastNewChatConfig.chatOnly)
        private set

    /** 新建页右上角「临时会话」开关：仅内存态；开启后首条消息建出的会话离开即弃，不落库也不进主列表。 */
    var pendingEphemeral by mutableStateOf(false)
        private set

    // 工具「常用 / 按需」的用户覆盖：只保存与默认策略不同的工具名，默认名单以后调整也能自动跟随。
    private val toolDirectOverrides: MutableSet<String> =
        sessionPrefs.getStringSet(KEY_TOOL_DIRECT_OVERRIDES, emptySet()).orEmpty().toMutableSet()
    private val toolDeferredOverrides: MutableSet<String> =
        sessionPrefs.getStringSet(KEY_TOOL_DEFERRED_OVERRIDES, emptySet()).orEmpty().toMutableSet()

    /** 当前生效的曝光策略 = 用户覆盖 > 屏幕倾向 / 联网倾向调整 > 默认 P0/P1 白名单（虚拟屏能力关闭时按前台倾向处理）。 */
    private fun exposureFor(name: String): ToolExposure =
        exposureOf(
            name,
            toolDirectOverrides,
            toolDeferredOverrides,
            settings.activeScreenTendency,
            settings.virtualDisplayEnabled(),
            effectiveNetworkTendency(settings),
        )

    /** 启动恢复的模型转录，按会话缓存；首次为该会话创建 Agent 时消费。只在主线程读写。 */
    private val restoredTranscripts = mutableMapOf<String, List<AgentMessage>>()
    /**
     * 转录读取状态：已读入 / 已被本进程改写 / 已被 Agent 消费的会话 id。
     * 后台补读完成前，[ensureTranscriptLoaded] 据此判断要不要为某个会话临时同步读一次；
     * 后台补读也据此跳过这些会话，不覆盖本进程已经改过的转录。
     */
    private val transcriptsSettled = HashSet<String>()
    /** 从归档 / 回收站恢复的会话：后台补读已完成，但这些会话的转录需要重新按需读一次。 */
    private val transcriptReloadNeeded = HashSet<String>()
    /** 全部历史会话的模型转录是否已在后台补读完；为 true 后缺失转录即代表该会话确实没有转录。 */
    private var transcriptsBackfillDone = false
    /** 启动时处于「被中断」状态、转录尾部需要清理的会话 id（后台补读清理转录时用）。 */
    private var restoredInterruptedIds: Set<String> = emptySet()
    /** 已写入用量流水的记录 id；只在 persistDispatcher 单线程上读写，避免同一响应重复累计。 */
    private val recordedUsageIds = HashSet<String>()
    private val persistJobs = mutableMapOf<String, Job>()
    /** 聊天数据代次：清空全部聊天数据时自增；已排队的旧落盘任务据此放弃写入，避免把刚清空的数据写回去。 */
    @Volatile
    private var chatDataGeneration = 0
    private val activeRunIds = mutableMapOf<String, String>()
    /** 计划任务执行观察者：convId → 本轮收尾回调（一轮结束或启动前校验失败时恰好调用一次）。 */
    private val plannedTaskWatchers = mutableMapOf<String, (PlannedTaskTurnResult) -> Unit>()
    private var persistLoaded = false
    private var runSeq = 0
    private var askQuestionSeq = 0L

    /**
     * 启动恢复是否已结束（无论成功与否）。
     * 恢复是异步的：完成前 [conversations] 暂时为空，若此时直接渲染空状态欢迎页，
     * 有上次会话的用户会先看到欢迎页闪一下，再被恢复出来的会话替换。
     */
    var restoreDone by mutableStateOf(false)
        private set

    /**
     * 用户本次启动后主动点过「新建对话」：首屏（空会话介绍页）不必等历史列表恢复完就能立刻显示，
     * 恢复协程也不会再把「上次打开的会话」自动选中而顶掉用户刚打开的新对话。
     */
    var newChatRequested by mutableStateOf(false)
        private set

    /** 应用外观与触感设置由 ViewModel 持有，设置页与「Vapor 自身控制」工具改同一份状态，界面即时生效。 */
    private val appearanceStore = AppearanceStore(application)
    private val hapticStore = HapticSettingsStore(application)
    private val logoToyStore = LogoToyStore(application)
    var appearance by mutableStateOf(appearanceStore.load().normalized())
        private set
    var haptic by mutableStateOf(hapticStore.load())
        private set

    /** 「我的 Vapor」小玩具的参数：独立存档，退出玩具页 / 重启 App 后原样恢复。 */
    var logoToy by mutableStateOf(logoToyStore.load())
        private set

    /** 当前顶层页面（chat / settings / orchestration），供 vapor_get_state 读取。 */
    var activePage by mutableStateOf("chat")
        private set

    private var navigationSeq = 0L
    var navigation by mutableStateOf<VaporNavigation?>(null)
        private set

    var settings by mutableStateOf(store.load())
        private set
    init { StartupPerf.lap("构造·设置/人格/外观读取") }

    init {
        // 命令白名单 / 当前审批模式模板的命令黑名单都由用户在设置页手动维护（vapor_update_settings 也可改，同样弹窗确认）：
        // 每次 ShellPolicy 筛查时实时读取当前设置（改完立即生效）。
        com.pencilcore.vapor.android.ShellPolicy.whitelistProvider = { settings.toolApproval.commandWhitelist }
        com.pencilcore.vapor.android.ShellPolicy.blacklistProvider = { settings.toolApproval.activeTemplate().commandBlacklist }
        // 工作台浏览器设置（UA / 默认大小）跟随全局设置：启动时先把已保存的值灌给工作台仓库。
        runCatching { workspaceStore.updateBrowserSettings(settings.browser) }
    }

    /** App 前后台切换（VaporApplication 生命周期回调）：进入后台时把仍挂起的权限 / 提问请求用通知提醒出来。 */
    fun onAppForegroundChanged(@Suppress("UNUSED_PARAMETER") foreground: Boolean) {
        runCatching { syncPermissionNotification() }
    }

    /**
     * 权限请求通知（ask_question / 工具确认）的唯一出口：
     * - 没有待处理请求，或 App 在前台且停在对话页（界面已直接展示提问面板 / 确认框）→ 收回通知；
     * - 其余情况（后台运行、停在设置等其它页面）→ 按通知设置决定是否发一条通知，处理完自动收回。
     */
    private fun syncPermissionNotification() {
        val app = getApplication<Application>()
        val notice = PermissionRequestNotice.from(pendingAskQuestions, pendingApprovals)
        val visibleInUi = WakeRuntime.appForeground && activePage == "chat"
        if (notice == null || visibleInUi || !settings.notification.allows(NotificationKind.PERMISSION_REQUEST)) {
            RunNotice.cancelPermissionRequest(app)
            return
        }
        val convTitle = conversations.firstOrNull { it.id == notice.conversationId }?.title.orEmpty()
        RunNotice.notifyPermissionRequest(
            context = app,
            settings = settings.notification,
            notice = notice,
            conversationTitle = convTitle,
        )
    }

    /** 全部会话，新活跃的在前；空会话不落列表，首条消息发出时才建。 */
    var conversations by mutableStateOf<List<Conversation>>(emptyList())
        private set

    /** 已归档会话：不在主列表显示，可在会话管理 → 归档里查看、恢复或删除。 */
    var archivedConversations by mutableStateOf<List<Conversation>>(emptyList())
        private set

    /** 回收站里的会话：软删除后可恢复或彻底删除。 */
    var trashedConversations by mutableStateOf<List<Conversation>>(emptyList())
        private set

    private fun findConversationAnywhere(id: String): Conversation? =
        conversations.firstOrNull { it.id == id }
            ?: archivedConversations.firstOrNull { it.id == id }
            ?: trashedConversations.firstOrNull { it.id == id }

    /** 会话文件夹，按创建时间升序。 */
    var folders by mutableStateOf<List<ConversationFolder>>(emptyList())
        private set

    /** 项目列表，最近更新的在前。 */
    var projects by mutableStateOf<List<Project>>(emptyList())
        private set

    /** 各项目的文件清单（projectId → files），由 ProjectStore 扫描项目独立文件夹得到。 */
    var projectFiles by mutableStateOf<Map<String, List<ProjectFile>>>(emptyMap())
        private set

    /** 正在导入文件的 projectId（界面显示进度并禁用重复点击）。 */
    var projectImportingId by mutableStateOf<String?>(null)
        private set

    /** 新建会话时自动归属的项目 id；新建页默认取「上次新建会话的配置」，在项目里新建对话时临时覆盖。 */
    var pendingProjectId by mutableStateOf(lastNewChatConfig.projectId)
        private set

    /** 当前会话 id；空串表示停在首屏空状态。 */
    var currentConversationId by mutableStateOf("")
        private set

    val items: List<ChatItem>
        get() = conversations.firstOrNull { it.id == currentConversationId }?.visibleItems() ?: emptyList()

    /** 正在懒加载消息正文的会话 id 集合（界面据此显示加载态，避免把「还没读到」误当成空会话）。 */
    var conversationLoadingIds by mutableStateOf<Set<String>>(emptySet())
        private set

    /**
     * 当前会话是否正在从数据库懒加载消息正文。
     * 用 derivedStateOf 收口：手指按在别条会话上后台预热时只会改 conversationLoadingIds 集合，
     * 当前会话的加载态布尔值没变，读它的界面不会跟着白重组一次。
     */
    private val currentConversationLoadingState = derivedStateOf {
        currentConversationId.isNotEmpty() && currentConversationId in conversationLoadingIds
    }
    val currentConversationLoading: Boolean
        get() = currentConversationLoadingState.value

    /** 每个会话只跑一个懒加载任务：convId → 任务完成信号（awaitConversationLoaded 等它）。 */
    private val conversationLoadTasks = HashMap<String, CompletableDeferred<Unit>>()

    /**
     * 懒加载某个会话的消息正文（主线程调用）：摘要态会话（itemsLoaded = false）从数据库读回全部消息、
     * 清理泄漏工具标记并补树形父子链，再并回最新会话（期间可能改名 / 置顶 / 改标签，不能覆盖这些元信息）。
     * 已加载或正在加载的会话直接返回。
     */
    fun ensureConversationLoaded(convId: String) {
        if (convId.isEmpty()) return
        val existing = findConversationAnywhere(convId) ?: return
        if (existing.itemsLoaded || convId in conversationLoadTasks) return
        val task = CompletableDeferred<Unit>()
        conversationLoadTasks[convId] = task
        conversationLoadingIds = conversationLoadingIds + convId
        viewModelScope.launch {
            try {
                val records = withContext(persistDispatcher) { vaporStore.loadConversationMessages(convId) }
                val loadedItems = withContext(Dispatchers.Default) { records.toChatItems() }
                // 回主线程并回最新元信息（加载期间可能被改名 / 置顶 / 归档 / 移动 / 删除）。
                val latest = findConversationAnywhere(convId)
                if (latest != null) {
                    // 历史会话的默认标题曾被截成「前 20 字 + …」：正文加载出来后还原成完整原文，列表不再出现省略号。
                    val upgradedTitle = upgradeLegacyDefaultTitle(loadedItems, latest.title)
                    val updated = latest.copy(
                        title = upgradedTitle ?: latest.title,
                        items = loadedItems,
                        itemsLoaded = true,
                        preview = "",
                        messageCount = -1,
                    )
                    replaceConversation(updated)
                    if (upgradedTitle != null) flushPersist(convId)
                    if (convId == currentConversationId) refreshContextStats()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Throwable) {
                android.util.Log.w("VaporStore", "懒加载会话消息失败 $convId", e)
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    conversationLoadTasks.remove(convId)
                    conversationLoadingIds = conversationLoadingIds - convId
                    task.complete(Unit)
                }
            }
        }
    }

    /** 挂起等待某个会话的消息正文加载完成（已加载则立即返回）；返回最新会话，不存在返回 null。 */
    suspend fun awaitConversationLoaded(convId: String): Conversation? {
        if (convId.isEmpty()) return null
        withContext(Dispatchers.Main) { ensureConversationLoaded(convId) }
        val task = withContext(Dispatchers.Main) { conversationLoadTasks[convId] }
        task?.await()
        return withContext(Dispatchers.Main) { findConversationAnywhere(convId) }
    }

    /** 导出等场景用：确保会话已加载全文并返回（不存在返回 null）。 */
    suspend fun loadFullConversation(convId: String): Conversation? = awaitConversationLoaded(convId)

    /** 把一个会话更新后的副本同步回它所在的列表（正常 / 归档 / 回收站），并保持各自排序。 */
    private fun replaceConversation(updated: Conversation) {
        if (conversations.any { it.id == updated.id }) {
            conversations = conversations.map { if (it.id == updated.id) updated else it }
                .sortedWith(compareByDescending<Conversation> { it.pinned }.thenByDescending { it.updatedAt })
        } else if (archivedConversations.any { it.id == updated.id }) {
            archivedConversations = archivedConversations.map { if (it.id == updated.id) updated else it }
                .sortedByDescending { it.archivedAt ?: 0L }
        } else if (trashedConversations.any { it.id == updated.id }) {
            trashedConversations = trashedConversations.map { if (it.id == updated.id) updated else it }
                .sortedByDescending { it.trashedAt ?: 0L }
        }
    }

    /**
     * 首页搜索用：找出消息正文命中关键词的消息并返回展示片段（标题匹配由调用方自己判断）。
     * 已加载会话扫内存消息，摘要态会话走数据库原文粗筛 + 解码核对，不把历史会话全量读进内存。
     */
    suspend fun searchMessageContentHits(query: String, maxHits: Int = 40): List<MessageContentHit> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val snapshot = withContext(Dispatchers.Main) { conversations.toList() }
        val unloadedIds = snapshot.filter { !it.itemsLoaded }.mapTo(HashSet()) { it.id }
        val dbRowsByConv: Map<String, List<com.pencilcore.vapor.data.TextMessageHit>> = if (unloadedIds.isNotEmpty()) {
            val rows = withContext(persistDispatcher) {
                runCatching {
                    vaporStore.findMessagesByText(needle, conversationId = null, roleFilter = null, limit = 500, maxRows = 800)
                }.getOrDefault(emptyList())
            }
            rows.filter { it.conversationId in unloadedIds }.groupBy { it.conversationId }
        } else {
            emptyMap()
        }
        val hits = ArrayList<MessageContentHit>()
        val seen = HashSet<String>()
        for (conv in snapshot) {
            if (hits.size >= maxHits) break
            if (conv.itemsLoaded) {
                for ((index, item) in conv.items.withIndex()) {
                    if (hits.size >= maxHits) break
                    val text = if (item.role == "notice") item.notice?.detail.orEmpty() else item.text
                    val hit = messageContentHitFor(conv.id, index, item.role, text, needle) ?: continue
                    if (seen.add("${conv.id}:$index")) hits += hit
                }
            } else {
                for (row in dbRowsByConv[conv.id].orEmpty()) {
                    if (hits.size >= maxHits) break
                    val rawText = if (row.message.role == "notice") row.message.notice?.detail.orEmpty() else row.message.text
                    // 数据库里存的是未清洗的原文：展示片段前做一次泄漏标记清理（只处理命中的单条消息）。
                    val hit = messageContentHitFor(
                        conversationId = conv.id,
                        ordinal = row.ordinal,
                        role = row.message.role,
                        text = stripLeakedToolMarkup(rawText),
                        needle = needle,
                    ) ?: continue
                    if (seen.add("${conv.id}:${row.ordinal}")) hits += hit
                }
            }
        }
        return hits
    }

    /**
     * 挂起版历史搜索（vapor_search_conversations 全量搜索用）：标题 + 已加载会话的内存消息 +
     * 摘要态会话的数据库原文（粗筛后解码核对），按会话列表顺序返回命中记录。
     */
    internal suspend fun searchConversationHistory(
        query: String,
        roleFilter: String = HISTORY_ROLE_ALL,
        limit: Int = 20,
    ): List<ConversationSearchHit> {
        val needle = query.trim()
        if (needle.isEmpty() || limit <= 0) return emptyList()
        val snapshot = withContext(Dispatchers.Main) { conversations.toList() }
        val unloadedIds = snapshot.filter { !it.itemsLoaded }.mapTo(HashSet()) { it.id }
        val dbRowsByConv: Map<String, List<com.pencilcore.vapor.data.TextMessageHit>> = if (unloadedIds.isNotEmpty()) {
            val rows = withContext(persistDispatcher) {
                runCatching {
                    vaporStore.findMessagesByText(needle, conversationId = null, roleFilter = roleFilter, limit = 500, maxRows = 800)
                }.getOrDefault(emptyList())
            }
            rows.filter { it.conversationId in unloadedIds }.groupBy { it.conversationId }
        } else {
            emptyMap()
        }
        val hits = ArrayList<ConversationSearchHit>()
        for (conv in snapshot) {
            if (hits.size >= limit) break
            if (conv.title.contains(needle, ignoreCase = true)) {
                hits += ConversationSearchHit(
                    conversationId = conv.id,
                    conversationTitle = conv.title,
                    itemIndex = -1,
                    role = "title",
                    snippet = "标题匹配：${flattenWhitespace(conv.title)}",
                )
                if (hits.size >= limit) break
            }
            if (conv.itemsLoaded) {
                for (match in searchConversationHistory(listOf(conv), needle, roleFilter, limit - hits.size)) {
                    if (match.itemIndex < 0) continue // 标题命中上面已经加过
                    if (hits.size >= limit) break
                    hits += match
                }
            } else {
                for (row in dbRowsByConv[conv.id].orEmpty()) {
                    if (hits.size >= limit) break
                    val rawText = if (row.message.role == "notice") row.message.notice?.detail.orEmpty() else row.message.text
                    // 数据库里存的是未清洗的原文：展示片段前做一次泄漏标记清理（只处理命中的单条消息）。
                    val text = stripLeakedToolMarkup(rawText)
                    if (!text.contains(needle, ignoreCase = true)) continue
                    hits += ConversationSearchHit(
                        conversationId = conv.id,
                        conversationTitle = conv.title,
                        itemIndex = row.ordinal,
                        role = row.message.role,
                        snippet = snippetAround(text, needle),
                    )
                }
            }
        }
        return hits
    }

    /**
     * 正在执行的会话 id 集合（可多个：切到别的会话时，原会话那一轮继续在后台跑，不会被暂停）。
     * 侧边栏据此给正在执行的会话画流光；[isRunning] 只反映当前会话。
     */
    var runningConversationIds by mutableStateOf<Set<String>>(emptySet())
        private set

    /** 任意会话是否正在运行（后台任务运行期间仍允许切换模型、修改模型配置，不再据此锁定设置）。 */
    val anyRunning: Boolean
        get() = runningConversationIds.isNotEmpty()

    /** 当前会话是否正在运行。 */
    val isRunning: Boolean
        get() = currentConversationId in runningConversationIds

    var error by mutableStateOf<String?>(null)
        private set

    /** 待用户确认的敏感工具审批队列：多个会话同时请求时按到达顺序逐个弹出，不互相覆盖。 */
    var pendingApprovals by mutableStateOf<List<PendingApproval>>(emptyList())
        private set

    val pendingApproval: PendingApproval?
        get() = pendingApprovals.firstOrNull()

    /** 待用户回答的 ask_question 提问队列（多会话并行时按到达顺序排队展示）。 */
    var pendingAskQuestions by mutableStateOf<List<PendingAskQuestion>>(emptyList())
        private set

    val pendingAskQuestion: PendingAskQuestion?
        get() = pendingAskQuestionFor(currentConversationId) ?: pendingAskQuestions.firstOrNull()

    /** 指定会话的待回答提问；答题面板与提醒过滤都按会话归属取，避免串会话或误隐藏。 */
    fun pendingAskQuestionFor(convId: String?): PendingAskQuestion? {
        if (convId.isNullOrBlank()) return null
        return pendingAskQuestions.firstOrNull { it.convId == convId }
    }

    /** 其他会话挂起的 ask_question 应用内提醒：点击回到对应会话作答。 */
    val pendingAskNotices: List<PendingAskNotice>
        get() {
            val shownId = pendingAskQuestionFor(currentConversationId)?.id
            return pendingAskQuestions
                .filter { it.convId != currentConversationId && it.id != shownId }
                .map { pending ->
                    val title = conversations.firstOrNull { it.id == pending.convId }?.title.orEmpty()
                    val question = pending.questions.firstOrNull()?.question.orEmpty()
                        .trim().replace(Regex("\\s+"), " ").take(80)
                    PendingAskNotice(
                        id = pending.id,
                        convId = pending.convId,
                        conversationTitle = title,
                        question = question,
                        questionCount = pending.questions.size,
                    )
                }
        }

    /** 点击应用内提醒：切到发起提问的会话，答题面板随会话一起出现。 */
    fun openPendingAskConversation(convId: String) {
        navigateSelf("chat")
        selectConversation(convId)
    }

    /** 自动总结标题失败时输入区上方的短暂提示（几秒后自动收起）；null 表示没有。 */
    var titleSummaryFailureUi by mutableStateOf<TitleSummaryFailureUi?>(null)
        private set
    private var titleSummaryFailureDismissJob: Job? = null
    private var titleSummaryFailureSeq = 0L

    /** 开启分支成功后的短暂提示（输入区上方内联提示条，几秒后自动收起）；null 表示没有。 */
    var branchCreatedUi by mutableStateOf<BranchCreatedUi?>(null)
        private set
    private var branchCreatedDismissJob: Job? = null
    private var branchCreatedSeq = 0L

    /** 新建页沿用原会话配置时的提示条；null 表示当前没有沿用。 */
    var newChatCarryNotice by mutableStateOf<NewChatCarryNotice?>(null)
        private set
    private var newChatCarrySeq = 0L

    init {
        // 权限 / 提问请求（ask_question、敏感工具确认）统一观察：界面看不到时发通知，处理完自动收回。
        // 放在这些挂起队列声明之后：viewModelScope 用 Main.immediate，launch 会立刻执行并读取它们。
        startPermissionNoticeObserver()
    }

    /** 单独成函数，避免把协程 / lambda 字节码塞进已经很庞大的构造函数里（Kotlin 编译器 codegen 优化会崩）。 */
    private fun startPermissionNoticeObserver() {
        viewModelScope.launch {
            snapshotFlow {
                PermissionRequestNotice.from(pendingAskQuestions, pendingApprovals)
            }.collect {
                runCatching { syncPermissionNotification() }
            }
        }
    }

    /**
     * 统一提示队列：确认框、错误提示、自动化确认等全部通过 [showPrompt] 进入同一队列，
     * 由根页面的 [VaporPromptHost] 统一渲染成同一个弹框（一次只显示一个，其余排队）。
     */
    var activePrompt by mutableStateOf<VaporPrompt?>(null)
        private set
    private val promptQueue = ArrayDeque<VaporPrompt>()
    /** 已经弹过提炼提示的回合（convId|assistantItemId），避免同一回合重复询问。 */
    private val experiencePromptedTurns = mutableSetOf<String>()

    /**
     * 内联经验卡建议（只显示在当前会话聊天流末尾，跟在助手正文后面；切换会话/发出新消息后自然隐藏）。
     */
    var experienceSuggestion by mutableStateOf<ExperienceSuggestion?>(null)
        private set

    /** 点击内联建议里的「提炼为经验卡」：收起建议，并真正调用模型提炼。 */
    fun confirmExperienceSuggestion() {
        val suggestion = experienceSuggestion ?: return
        experienceSuggestion = null
        extractConfirmedExperience(suggestion.conversationId, suggestion.conversationTitle, suggestion.turn)
    }

    /** 点击内联建议里的「暂不提炼」或关闭按钮。 */
    fun dismissExperienceSuggestion() {
        experienceSuggestion = null
    }

    /**
     * 「推测三个问题」：当前正显示的三条追问建议（只显示在当前会话聊天流末尾、跟在最后一条助手正文后面）；
     * null 表示没有。仅内存态，不落盘。
     */
    var followUpSuggestions by mutableStateOf<FollowUpSuggestions?>(null)
        private set

    /** 正在为某个会话推测三个问题：会话 id → 协程；同一会话再次触发时取消上一次还在跑的推测。 */
    private val followUpSuggestionJobs = mutableMapOf<String, Job>()

    /**
     * 对话页右上角下拉里的「推测三个问题」开关（全局持久设置）：
     * - 关闭：立刻收起正在显示的建议，并取消还在生成的推测请求；
     * - 打开：当前会话最后一条正好是已完成的助手回复时，立刻补一次推测，不用等下一轮。
     */
    fun setSuggestThreeQuestionsEnabled(enabled: Boolean) {
        if (settings.suggestThreeQuestions == enabled) return
        updateSettings(settings.copy(suggestThreeQuestions = enabled))
        if (!enabled) {
            followUpSuggestionJobs.values.forEach { it.cancel() }
            followUpSuggestionJobs.clear()
            followUpSuggestions = null
            return
        }
        val convId = currentConversationId
        if (convId.isEmpty() || isRunning || compacting) return
        val last = items.lastOrNull() ?: return
        if (last.role == "assistant" && !last.pending && last.text.isNotBlank()) {
            maybeSuggestFollowUpQuestions(convId, last.id)
        }
    }

    /** 点选一条推测出来的问题：收起建议，并把它作为用户消息发出（与用户手动输入走同一条发送通道）。 */
    fun selectFollowUpQuestion(question: String) {
        val current = followUpSuggestions
        followUpSuggestions = null
        val text = question.trim()
        if (text.isEmpty()) return
        if (current != null && current.conversationId != currentConversationId) return
        send(text)
    }

    /** 指定会话开始新一轮 / 来了新追问时清掉它名下已显示的建议，并取消还在跑的推测。 */
    private fun clearFollowUpSuggestions(convId: String) {
        if (followUpSuggestions?.conversationId == convId) followUpSuggestions = null
        followUpSuggestionJobs.remove(convId)?.cancel()
    }

    /**
     * 「推测三个问题」：由本次对话请求所用的模型（当前选中的服务商 / 模型，不走替补模型）根据最近几轮对话推测
     * 3 个用户可能想继续追问的问题，结果显示在最后一条助手回复下面。
     * - 只在该助手消息仍是会话最后一条时展示（期间用户又发了新消息 / 重新生成 / 删掉了，旧结果直接丢弃）；
     * - 失败安静忽略，不弹提示、不打断对话。
     */
    private fun maybeSuggestFollowUpQuestions(convId: String, assistantItemId: Long) {
        if (!settings.suggestThreeQuestions) return
        val conv = conversations.firstOrNull { it.id == convId } ?: return
        val visible = conv.visibleItems()
        val assistant = visible.firstOrNull { it.id == assistantItemId } ?: return
        if (assistant.role != "assistant" || assistant.pending || assistant.text.isBlank()) return
        // 最近几轮对话作为上下文：最近 4 条有正文的用户 / 助手消息（含本条回复）。
        val context = buildString {
            visible.asSequence()
                .filter { (it.role == "user" || it.role == "assistant") && !it.pending && it.text.isNotBlank() }
                .toList()
                .takeLast(4)
                .forEach { item ->
                    if (item.role == "user") {
                        append("User: ")
                        append((item.prompt ?: item.text).trim().take(MAX_FOLLOW_UP_TURN_CHARS))
                    } else {
                        append("Assistant: ")
                        append(item.text.trim().take(MAX_FOLLOW_UP_TURN_CHARS))
                    }
                    appendLine()
                }
        }.trim()
        if (context.isEmpty()) return
        val settingsSnapshot = settings
        followUpSuggestionJobs.remove(convId)?.cancel()
        val job = viewModelScope.launch {
            try {
                val questions = SmallModelTasks.suggestFollowUpQuestions(settingsSnapshot, context) { msg ->
                    recordLightweightUsage(convId, msg)
                }
                if (questions.isEmpty()) return@launch
                val latest = conversations.firstOrNull { it.id == convId }?.visibleItems()?.lastOrNull()?.id
                if (latest == assistantItemId && settings.suggestThreeQuestions) {
                    followUpSuggestions = FollowUpSuggestions(convId, assistantItemId, questions)
                }
            } finally {
                if (followUpSuggestionJobs[convId] === kotlin.coroutines.coroutineContext[Job]) followUpSuggestionJobs.remove(convId)
            }
        }
        followUpSuggestionJobs[convId] = job
    }

    private val promptMainHandler = android.os.Handler(Looper.getMainLooper())

    /** 统一提示入口：所有提示（错误 / 成功 / 确认 / 自动化）都走这里。 */
    fun showPrompt(
        title: String,
        message: String,
        tone: VaporPromptTone = VaporPromptTone.Info,
        eyebrow: String? = null,
        badge: String? = null,
        confirmText: String = "知道了",
        dismissText: String? = null,
        danger: Boolean = false,
        onConfirm: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
    ) {
        val prompt = VaporPrompt(
            id = System.nanoTime(),
            title = title,
            message = message,
            tone = tone,
            eyebrow = eyebrow,
            badge = badge,
            confirmText = confirmText,
            dismissText = dismissText,
            danger = danger,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
        if (Looper.myLooper() == Looper.getMainLooper()) {
            enqueuePrompt(prompt)
        } else {
            promptMainHandler.post { enqueuePrompt(prompt) }
        }
    }

    /** 统一错误提示：标题默认「出错了」，红色错误样式。传了 [confirmText] 就显示成带动作的按钮（如「去添加模型」）。 */
    fun showErrorPrompt(
        message: String,
        title: String = "出错了",
        eyebrow: String? = "提示",
        confirmText: String? = null,
        dismissText: String? = null,
        onConfirm: (() -> Unit)? = null,
    ) {
        showPrompt(
            title = title,
            message = message,
            tone = VaporPromptTone.Error,
            eyebrow = eyebrow,
            confirmText = confirmText ?: "知道了",
            dismissText = dismissText,
            onConfirm = onConfirm,
        )
    }

    /** 统一展示经验提炼结果（成功 / 无可用经验 / 失败），手动提炼和确认提炼共用。 */
    fun showExtractionOutcome(outcome: ExperienceExtractOutcome) {
        when (outcome) {
            is ExperienceExtractOutcome.Saved -> showPrompt(
                title = if (outcome.merged) "经验卡已合并更新" else "已沉淀为经验卡",
                message = outcome.message,
                tone = VaporPromptTone.Success,
                eyebrow = "自动化 · 经验卡",
            )
            ExperienceExtractOutcome.NotUseful -> showPrompt(
                title = "没有提炼出经验卡",
                message = outcome.message,
                tone = VaporPromptTone.Info,
                eyebrow = "自动化 · 经验卡",
            )
            ExperienceExtractOutcome.Skipped -> showPrompt(
                title = "已跳过提炼",
                message = outcome.message,
                tone = VaporPromptTone.Info,
                eyebrow = "自动化 · 经验卡",
            )
            ExperienceExtractOutcome.Failed -> showPrompt(
                title = "提炼失败",
                message = outcome.message,
                tone = VaporPromptTone.Error,
                eyebrow = "自动化 · 经验卡",
            )
            is ExperienceExtractOutcome.SensitiveBlocked -> showPrompt(
                title = "已拦截保存",
                message = outcome.message,
                tone = VaporPromptTone.Error,
                eyebrow = "自动化 · 经验卡",
            )
        }
    }

    private fun enqueuePrompt(prompt: VaporPrompt) {
        if (activePrompt != null) promptQueue.addLast(prompt) else activePrompt = prompt
    }

    private fun advancePrompt() {
        if (activePrompt == null) activePrompt = promptQueue.removeFirstOrNull()
    }

    /** 点击确认按钮：先关闭当前弹框并执行回调，再展示队列里的下一条提示。 */
    fun confirmPrompt() {
        val current = activePrompt ?: return
        activePrompt = null
        runCatching { current.onConfirm?.invoke() }
        advancePrompt()
    }

    /** 点击取消 / 空白处 / 返回键：关闭当前弹框并执行取消回调，再展示下一条提示。 */
    fun dismissPrompt() {
        val current = activePrompt ?: return
        activePrompt = null
        runCatching { current.onDismiss?.invoke() }
        advancePrompt()
    }

    /** 需要打开「只选视觉模型」的模型面板时递增；对话页 / 系统小帮手监听后弹出模型选择。 */
    var visionModelSheetTick by mutableIntStateOf(0)
        private set

    /**
     * 请求直达「服务商与模型」设置页的计数器：对话页提示框里点「去添加模型 / 去填 API Key」后递增，
     * 对话页监听并消费后调用 onOpenProviders()，不用用户自己找「设置 → 模型 → 提供商」的路径。
     */
    var providerSetupTick by mutableIntStateOf(0)
        private set

    fun requestProviderSetup() {
        providerSetupTick++
    }

    /** 对话页已处理过一次跳转请求，归零避免返回对话页时重复弹出设置页。 */
    fun consumeProviderSetupRequest() {
        if (providerSetupTick != 0) providerSetupTick = 0
    }

    /** 当前模型没标「视觉」却带了图片：拦下发送并通过统一提示框引导切换模型。 */
    private fun showVisionBlockPrompt() {
        val modelName = settings.activeModel?.title ?: SettingsStore.DEFAULT_MODEL
        showPrompt(
            title = "当前模型看不到图片",
            message = "「$modelName」没有标注「视觉」能力，发送的图片会被模型忽略。请切换到带「视觉」标记的模型，再点发送。",
            tone = VaporPromptTone.Warning,
            eyebrow = "模型能力",
            confirmText = "选择视觉模型",
            dismissText = "取消",
            onConfirm = { visionModelSheetTick++ },
        )
    }

    /** 当前会话的上下文占用与会话统计，随消息结束 / 压缩 / 切换会话刷新。 */
    var contextStats by mutableStateOf(ContextStats())
        private set

    /**
     * 持续目标（Goal）的变更计数：模型调 create_goal / update_goal、/goal 命令、界面上的暂停 / 继续 / 清除
     * 改了目标后递增；对话页输入框上方的目标条以它为 key 重新读取当前会话的目标。
     */
    var goalRevision by mutableIntStateOf(0)
        private set

    /**
     * 当前会话的「建议新开会话」提示：按现有统计 + 压缩状态在本地判定，不发额外请求。
     * 已忽略过的等级不会重复出现；运行中 / 压缩中由界面层隐藏。
     */
    var newChatSuggestion by mutableStateOf<NewChatSuggestion?>(null)
        private set

    /** 各会话已忽略的最高建议等级（内存缓存 + SharedPreferences 持久化）。 */
    private val dismissedSuggestionLevels = mutableMapOf<String, Int>()

    private fun dismissedSuggestionLevel(convId: String): Int =
        dismissedSuggestionLevels[convId]
            ?: sessionPrefs.getInt(KEY_SUGGESTION_DISMISSED_PREFIX + convId, 0)

    /** 建议条的「新开会话」：本会话不再提示，然后切到空白新会话。 */
    fun startNewChatFromSuggestion() {
        dismissSuggestionForCurrent(NewChatSuggestionLevel.STRONG.value)
        newConversation()
    }

    /** 建议条的「继续聊」：只关闭当前等级，后续等级升级时仍可再提示一次。 */
    fun dismissNewChatSuggestion() {
        val level = newChatSuggestion?.level?.value ?: return
        dismissSuggestionForCurrent(level)
    }

    private fun dismissSuggestionForCurrent(level: Int) {
        val convId = currentConversationId
        if (convId.isNotEmpty()) {
            val next = maxOf(dismissedSuggestionLevel(convId), level)
            dismissedSuggestionLevels[convId] = next
            sessionPrefs.edit().putInt(KEY_SUGGESTION_DISMISSED_PREFIX + convId, next).apply()
        }
        newChatSuggestion = null
    }

    /** /compact 正在调用模型生成摘要的会话 id 集合；该会话期间不允许再发送或再次压缩。 */
    private var compactingIds by mutableStateOf<Set<String>>(emptySet())

    /** 当前会话是否正在压缩上下文。 */
    val compacting: Boolean
        get() = currentConversationId in compactingIds

    /** 输入框里已附加、尚未发送的图片 / 文件（发送成功后清空并交给用户消息）。 */
    var pendingAttachments by mutableStateOf<List<ChatAttachment>>(emptyList())
        private set

    /** 附件导入 / 解析中的提示文案；null 表示空闲。 */
    var attachmentBusy by mutableStateOf<String?>(null)
        private set

    /** 各会话排队等待自动发送的用户消息（按会话 id 隔离；切走不丢，后台跑完照常续发自己的队列）。 */
    private var queues by mutableStateOf<Map<String, List<QueuedMessage>>>(emptyMap())

    /** 当前会话的排队消息（FIFO；队首可带立即插话标记）。 */
    val queuedMessages: List<QueuedMessage>
        get() = queues[currentConversationId].orEmpty()

    private fun setQueued(convId: String, list: List<QueuedMessage>) {
        queues = if (list.isEmpty()) queues - convId else queues + (convId to list)
    }

    /** 撤回排队消息后回填输入框的一次性请求；Composer 消费后调用 [consumeQueueRecall] 清掉。 */
    var queueRecall by mutableStateOf<QueueRecall?>(null)
        private set

    /** 新的一轮启动信号：自增时聊天列表回到底部，保证等待 / 流式内容立即可见。 */
    var turnStartedTick by mutableStateOf(0)
        private set

    private var nextQueueId = 1L
    private var queueRecallSeq = 0L

    private val compactor = ContextCompactor(
        // 初始值会在 init → syncSpeedMode 里按当前模型的上下文窗口重算。
        maxTokens = 6000,
        keepRecentMessages = 8,
        summarize = { older, previousSummary -> summarizeWithModel(older, previousSummary = previousSummary) },
        // 最近消息预算：中文按 1 字 ≈ 1 token 估算，8 条大工具输出（界面树等）很容易超过 2500，
        // 超出后窗口自动收窄，避免「摘要 + 最近窗口」合起来又直接顶到阈值。
        keepRecentTokenBudget = 2500,
        // 自动压缩走可中止、带会话 id 的路径：用户点停止能中断摘要请求，网关也能按会话路由缓存。
        summarizeWithContext = { older, previousSummary, signal, sessionId ->
            summarizeWithModel(older, previousSummary = previousSummary, signal = signal, sessionId = sessionId)
        },
    )

    init {
        syncSpeedMode(settings)
        syncPrivacy(settings)
        VisionCapability.currentModelSeesImages = "image" in buildModel(settings).input
    }

    /** 把设置里的「允许明文 HTTP 远程端点」同步给端点策略（出站请求会读取）。模型视觉能力在 applyModelAndEffort 里随模型同步。 */
    private fun syncPrivacy(s: VaporSettings) {
        EndpointPolicy.allowInsecureHttp = s.privacy.allowInsecureHttp
    }

    /** 压缩阈值跟着模型窗口走，默认落在约 220k tokens 的黄金区间（过早压缩与撑到窗口上限的综合成本都更高），
     * 小窗口模型则给输出与协议开销留出空间。估算已含工具 schema（见 ContextCompactor.estimateMessageTokens）。 */
    private fun compactionBudgetFor(s: VaporSettings): Int {
        val context = effectiveContextLength(s.activeModel)
        if (context <= 0) return 12_000
        val output = effectiveMaxOutputTokens(s.activeModel).coerceAtLeast(0)
        return (context - output - 1024).coerceIn(2_000, CompactionSettings.GOLDEN_THRESHOLD)
    }

    /** 加速模式：工具截图不按“最近几张”滑动截断；旧截图随旧工具结果由 ContextCompactor 批量裁剪。 */
    private fun syncSpeedMode(s: VaporSettings) {
        // 两种模式都只保留最近 2 条完整工具结果：保留更多只会让后续每一步多带几棵界面树/几张截图，
        // prompt 更大、首字更慢，还会更早触发摘要（重写历史→前缀缓存整体失效）。
        provider.maxToolResultImages = 0
        compactor.keepRecentToolResults = 2
        syncCompaction(s)
    }

    /** 上下文压缩设置同步：自动压缩开关 / 压缩阈值（0 = 跟随模型窗口）/ 保留最近消息条数。 */
    private fun syncCompaction(s: VaporSettings) {
        val c = s.compaction.clamped()
        compactor.autoCompact = c.autoCompact
        compactor.keepRecentMessages = c.keepRecentMessages
        compactor.maxTokens = if (c.thresholdTokens > 0) c.thresholdTokens else compactionBudgetFor(s)
    }

    /**
     * 实际生效的思考强度：沿用用户设置，并按当前模型能力归一到真正支持的档位。
     * 加速模式开启「加速时降低思考」时把高于 low 的档位压到 low（与界面胶囊共用 effectiveThinkingLevelFor）。
     */
    private fun effectiveThinkingLevel(s: VaporSettings): ThinkingLevel = effectiveThinkingLevelFor(s)

    /** 模型流式输出/思考期间虚拟屏保温预取的最小间隔。 */
    private var lastDisplayWarmAt = 0L

    /** 加速模式·本地快指令记忆的上一次滑动（按会话存，供「再滑一次 / 继续往下」复用）。 */
    private val lastSpeedSwipe = java.util.concurrent.ConcurrentHashMap<String, SpeedCommand.Swipe>()

    /**
     * 加速模式本地快指令：滑动坐标按模型坐标尺寸（= 屏幕像素，与附图 1:1，如 1080x2376）换算（居中竖向/横向滑半屏多）。
     * display 工具的 swipe 入参统一是屏幕像素坐标：这里按同一尺寸算比例，manager 会自动换算回源屏像素。
     */
    private fun swipeArgsFor(width: Int, height: Int, displayId: String, command: SpeedCommand.Swipe): JsonObject {
        val w = width.toDouble()
        val h = height.toDouble()
        val (x1, y1, x2, y2) = when (command.direction) {
            SwipeDirection.FingerUp -> listOf(w * 0.50, h * 0.76, w * 0.50, h * 0.28)
            SwipeDirection.FingerDown -> listOf(w * 0.50, h * 0.28, w * 0.50, h * 0.76)
            SwipeDirection.FingerLeft -> listOf(w * 0.84, h * 0.50, w * 0.16, h * 0.50)
            SwipeDirection.FingerRight -> listOf(w * 0.16, h * 0.50, w * 0.84, h * 0.50)
        }
        return buildJsonObject {
            put("action", "swipe")
            put("display_id", displayId)
            put("x1", x1)
            put("y1", y1)
            put("x2", x2)
            put("y2", y2)
        }
    }

    /**
     * 加速模式·本地快指令直通（借鉴 Freefall / Opensky）：命中高置信度短指令时不调用大模型，
     * 直接在当前会话自己的后台虚拟屏上执行 `display` 工具，并把这次调用与结果按正常工具步骤写回聊天。
     * 返回 true 表示已经处理并写好了助手消息；false 表示交回正常模型流程。
     */
    private suspend fun tryLocalSpeedCommand(convId: String, assistantId: Long, text: String, agent: Agent): Boolean {
        val parsed = SpeedCommands.parse(text) ?: return false
        val displayTool = orchestrator.registry.registration("display")?.takeIf { it.enabled }?.tool ?: return false
        val manager = VirtualDisplayManager.get(appContext)
        fun ownedDisplay(): VirtualDisplayInfo? =
            manager.list().firstOrNull { it.ownerConversationId == convId }
                ?: manager.list().firstOrNull { it.ownerConversationId == null }

        var label: String
        val args: JsonObject
        when (parsed) {
            is SpeedCommand.Swipe -> {
                val info = ownedDisplay() ?: return false
                val (coordW, coordH) = manager.modelCoordSize(info.id)
                args = swipeArgsFor(coordW, coordH, info.id, parsed)
                label = parsed.label
                lastSpeedSwipe[convId] = parsed
            }
            is SpeedCommand.Key -> {
                val info = ownedDisplay() ?: return false
                args = buildJsonObject {
                    put("action", "key")
                    put("display_id", info.id)
                    put("key_code", parsed.keyCode)
                }
                label = parsed.label
            }
            is SpeedCommand.OpenApp -> {
                val lookup = withContext(Dispatchers.IO) { AppResolver.lookup(appContext, parsed.query) }
                val found = lookup as? AppResolver.Lookup.Found ?: return false
                args = buildJsonObject {
                    put("action", "open_app")
                    put("package", found.pkg)
                }
                label = "打开 ${found.label}"
            }
            SpeedCommand.RepeatSwipe -> {
                val swipe = lastSpeedSwipe[convId] ?: SpeedCommand.Swipe(SwipeDirection.FingerUp, "向下滑（看下面）")
                val info = ownedDisplay() ?: return false
                // 与 Swipe 分支一致：swipeArgsFor 要的是模型坐标尺寸（modelCoordSize=最近一次附图/截图的像素尺寸），不是源屏宽高。
                val (coordW, coordH) = manager.modelCoordSize(info.id)
                args = swipeArgsFor(coordW, coordH, info.id, swipe)
                label = swipe.label
            }
            SpeedCommand.Screenshot -> {
                val info = ownedDisplay() ?: return false
                args = buildJsonObject {
                    put("action", "screenshot")
                    put("display_id", info.id)
                }
                label = "截图"
            }
        }
        val callId = "local-speed-${System.nanoTime()}"
        val call = ToolCallContent(callId, displayTool.name, args)
        updateItem(convId, assistantId) { it.copy(tools = mergeToolSteps(it.tools, listOf(call))) }
        val startedAt = System.currentTimeMillis()
        val result = try {
            displayTool.execute(callId, args, null, null)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            AgentToolResult(
                content = listOf(TextContent("本地快指令执行失败：${t.message ?: t.javaClass.simpleName}")),
                details = null,
                isError = true,
                terminate = false,
            )
        }
        val durationMs = System.currentTimeMillis() - startedAt
        val resultMessage = ToolResultMessage(
            toolCallId = callId,
            toolName = displayTool.name,
            content = result.content,
            isError = result.isError,
            durationMs = durationMs,
        )
        // 截图等带图片返回的本地快指令：把图片直接挂到这条回复上（与模型回复里的生成图片同样落盘显示）。
        // 虚拟屏截图工具已把原分辨率截图存进 image 目录并写在 details.savedScreenshot 里，直接用它（不再把工具结果里的截图另存一份）；
        // 其余带 ImageContent 的结果仍按原样落盘到 generated/。
        val savedShot = savedScreenshotPath(result.details as? JsonElement)
        val imageBlocks = result.content.filterIsInstance<ImageContent>()
        val savedImages = when {
            savedShot != null -> listOf(savedShot)
            imageBlocks.isEmpty() -> emptyList()
            else -> withContext(Dispatchers.IO) {
                imageBlocks.mapNotNull { block -> AttachmentStore.saveGeneratedImage(getApplication(), block.data, block.mimeType) }
            }
        }
        // 图片同时挂到对应工具步骤上，界面按工具节点顺序直接渲染进消息流，不再统一堆到整条回复底部。
        updateItem(convId, assistantId) {
            it.copy(
                tools = mergeToolResult(it.tools, resultMessage, savedImages),
                images = if (savedImages.isEmpty()) it.images else (it.images + savedImages).distinct(),
            )
        }
        val lines = result.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
            .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val headline = lines.firstOrNull()?.take(140).orEmpty()
        val checkLine = lines.firstOrNull { it.startsWith("[自动检查]") }
            ?.let { if (it.length > 220) it.take(220) + "…" else it }
            .orEmpty()
        val reply = buildString {
            append("⚡ 加速模式·本地快指令「").append(label).append("」直接执行（").append(durationMs).append("ms，未调用大模型）")
            if (result.isError) append("失败")
            append("。")
            if (headline.isNotEmpty()) append("\n").append(headline)
            if (checkLine.isNotEmpty()) append("\n").append(checkLine)
            append("\n继续操作可直接说「再滑一次」「返回」「回桌面」「打开某应用」「截图」。")
        }
        updateItem(convId, assistantId) {
            it.copy(
                text = reply,
                pending = false,
                streamPhase = null,
            )
        }
        // 本地快指令没走 Agent 循环：把这一轮（用户口令 + 本地执行摘要）补进 agent 转录，
        // 否则下一轮模型看不到刚才滑过/按过什么，上下文断片（例如接着说「点第一个」时不知道上一屏已经滑过）。
        // 只记文字摘要、不记截图 base64：图片已挂在聊天消息上，模型需要看画面可以再调 display。
        runCatching {
            val summaryForModel = buildString {
                append("（加速模式 · 本地快指令直通，未调用大模型）已直接执行 display(").append(args).append(")")
                if (result.isError) append("，执行失败")
                append("。\n")
                if (headline.isNotEmpty()) append(headline)
                if (checkLine.isNotEmpty()) append("\n").append(checkLine)
            }
            agent.state.messages = agent.state.messages + listOf(
                UserMessage.ofText(text),
                AssistantMessage(
                    content = listOf(TextContent(summaryForModel)),
                    api = "local-speed",
                    provider = "local-speed",
                    model = "local-speed",
                    stopReason = StopReason.STOP,
                ),
            )
        }
        return true
    }

    /** 各会话正在跑的一轮（同一会话同一时刻只允许一轮；不同会话互不影响、可同时在后台跑）。 */
    private val activeTurns = mutableMapOf<String, ActiveTurn>()

    /** 是否还有会话在后台跑回答：用于延后后台的桌面图标切换，避免切换回收进程时打断正在进行的回答。 */
    fun hasActiveTurns(): Boolean = activeTurns.isNotEmpty()

    /** 任务结束后延迟释放虚拟屏的待执行任务（会话 id → Job）：等待期间同一会话重新开跑时取消。 */
    private val pendingVirtualDisplayRelease = mutableMapOf<String, Job>()

    /**
     * 任务结束后延迟执行的虚拟屏收尾（自动交回 / 释放以省电）。
     * takeoverId 在执行当下重新读取：等待期间用户接管了虚拟屏就不动它。
     */
    private suspend fun runVirtualDisplayFinish(
        displayManager: VirtualDisplayManager,
        convId: String,
        autoHandBack: Boolean,
        releaseToSavePower: Boolean,
    ) {
        val takeoverDisplayId = AgentRunControl.state.value.takeoverId
        runCatching {
            displayManager.onRunFinished(
                ownerConversationId = convId,
                autoHandBack = autoHandBack,
                releaseToSavePower = releaseToSavePower,
                takeoverId = takeoverDisplayId,
            )
        }
    }

    /** 编排层自动重试模型请求时，把每次重试的进度写成消息流里的系统通知（按 sessionId 找对应会话的那一轮）。 */
    private val retryObserver = object : RetryObserver {
        override fun onRetryScheduled(
            sessionId: String?,
            attempt: Int,
            maxAttempts: Int,
            delayMs: Long,
            reason: String,
        ) {
            onMainThread {
                val turn = activeTurns[sessionId] ?: return@onMainThread
                val notice = ChatNotice(
                    kind = NoticeKind.ModelRetry,
                    detail = reason,
                    attempt = attempt,
                    maxAttempts = maxAttempts,
                    retrying = true,
                )
                val existingId = turn.retryNoticeId
                if (existingId != null && findItem(turn.convId, existingId) != null) {
                    updateItem(turn.convId, existingId) { it.copy(notice = notice) }
                } else {
                    turn.retryNoticeId = insertItemBefore(
                        turn.convId,
                        beforeId = turn.assistantItemId,
                        item = ChatItem(nextId(), "notice", "", notice = notice),
                    )
                }
            }
        }

        override fun onRetrySettled(sessionId: String?, attempt: Int, recovered: Boolean) {
            onMainThread {
                val turn = activeTurns[sessionId] ?: return@onMainThread
                val noticeId = turn.retryNoticeId ?: return@onMainThread
                updateItem(turn.convId, noticeId) { item ->
                    val notice = item.notice ?: return@updateItem item
                    item.copy(
                        notice = notice.copy(
                            attempt = attempt,
                            retrying = false,
                            retryRecovered = recovered,
                        ),
                    )
                }
                // 保留 retryNoticeId：同一条模型输出中途失败再次重试时，把这条通知翻回“正在重试”，
                // 而不是新插一条；下一轮模型请求开始时再重置。
            }
        }
    }

    /** ask_question：模型向用户发起带选项的澄清提问，挂起工具调用直到用户回答/跳过。 */
    private val askQuestionTool = AskQuestionTool(ask = { questions -> askUserQuestions(questions) })

    /** 联网搜索工具：配置从 settings 实时读取，设置页保存后下一次调用立即生效。 */
    private val webTools = WebTools(configProvider = { settings.webSearch })

    /** 本地知识库：Room v6 + raw/ 原文副本 + 异步索引 + BM25/hybrid 检索。 */
    val knowledgeRepository = KnowledgeRepository(application, database.knowledgeDao(), { settings })

    /** 简化后的知识库 scope：不再按会话选库；知识库开启时全部知识条目（唯一默认库；兼容遗留多库）都参与召回与 kb_* 工具。 */
    private suspend fun knowledgeScopeFor(@Suppress("UNUSED_PARAMETER") convId: String?): Set<String> {
        if (!settings.knowledge.enabled) return emptySet()
        return runCatching {
            val bases = knowledgeRepository.listAllBases()
            if (bases.isNotEmpty()) bases.map { it.id }.toSet() else setOf(knowledgeRepository.defaultBaseId())
        }.getOrDefault(emptySet())
    }

    private val knowledgeTools = KnowledgeTools(
        store = knowledgeRepository,
        fileReader = KnowledgeFileReader { rawPath ->
            val convId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId.orEmpty()
            withContext(Dispatchers.IO) {
                // 与 deliver_files 同一套路径解析：项目文件夹 / 终端工作目录相对路径、/root/workspace 沙盒、Android 绝对路径。
                val projectDir = projectIdForWorkspace(convId)?.let { id -> runCatching { projectStore.directory(id) }.getOrNull() }
                val terminalDir = runCatching { workspaceStore.forConversation(convId).workingDirectory() }.getOrNull()
                val linuxWorkspaceDir = runCatching { workspaceStore.forConversation(convId).linuxWorkspaceDirectory() }.getOrNull()
                val rootfs = runCatching { LinuxSandboxController.get(application).rootfsDir() }.getOrNull()
                val file = resolveDeliverableSource(rawPath, projectDir, terminalDir, application.filesDir, rootfs, linuxWorkspaceDir)
                    ?: throw KnowledgeFileReadException(
                        "找不到或无法读取笔记文件：$rawPath（相对路径按项目文件夹 / 终端工作目录解析；也支持 /root/workspace/... 与 Android 绝对路径）。",
                    )
                val maxBytes = 4L * 1024 * 1024
                if (file.length() > maxBytes) {
                    throw KnowledgeFileReadException("笔记文件过大（${(file.length() + 1023) / 1024} KB，上限 4 MB）。")
                }
                file.readText(Charsets.UTF_8)
            }
        },
    ) { convId -> knowledgeScopeFor(convId) }

    /**
     * 附件本地库：文件留在应用私有目录，上下文只注入文件清单，正文由模型按需调用附件工具读取；
     * 图片附件不走这里，直接随用户消息发给模型。
     */
    private val attachmentLibrary = AttachmentLibrary(application)
    /** 持续目标（Goal）：按会话保存在 SharedPreferences（vapor_goals），不进 Room。 */
    private val goalStore = GoalStore(application)
    private val goalTools = GoalTools(store = goalStore)
    private val projectStore = ProjectStore(application, attachmentLibrary)
    init {
        // 项目会话的工作目录解析：普通会话返回 null（沿用各自的 terminal 目录）；项目会话返回项目独立文件夹。
        workspaceStore.projectDirResolver = { key ->
            projectIdForWorkspace(key)?.let { id -> runCatching { projectStore.directory(id) }.getOrNull() }
        }
        // 目标变更（模型工具 / /goal 命令 / 界面操作 / 删除会话）后切回主线程刷新目标条。
        goalStore.addListener { onMainThread { goalRevision++ } }
    }
    private val attachmentTools = AttachmentTools(application, attachmentLibrary) { convId ->
        conversations.firstOrNull { it.id == convId }?.projectId?.takeIf { it.isNotBlank() }
    }

    /**
     * 产出交付工具：模型把创建好的文件 / 图片路径交给它，它复制到私有交付目录 files/delivered/<id>/<name> 并在
     * 结果的 details.deliveredFiles 里登记；ChatViewModel 收到工具结果后挂到助手消息上，聊天里显示图片预览 / 文件卡片。
     */
    private val deliverFilesTool = DeliverFilesTool(
        context = application,
        projectDirResolver = { convId ->
            projectIdForWorkspace(convId)?.let { id -> runCatching { projectStore.directory(id) }.getOrNull() }
        },
        terminalDirResolver = { convId ->
            runCatching { workspaceStore.forConversation(convId).workingDirectory() }.getOrNull()
        },
        linuxWorkspaceDirResolver = { convId ->
            // 项目会话是项目文件夹，普通会话是全局共用的 Linux 沙盒工作区。
            runCatching { workspaceStore.forConversation(convId).linuxWorkspaceDirectory() }.getOrNull()
        },
        rootfsDirProvider = { runCatching { LinuxSandboxController.get(application).rootfsDir() }.getOrNull() },
    )

    private val knowledgeContextAugmenter = KnowledgeContextAugmenter(
        repository = knowledgeRepository,
        // 总开关与「每轮自动召回」都要打开才注入；kb_* 工具仍可显式检索。
        autoInjectEnabled = { settings.knowledge.enabled && settings.knowledge.autoInject },
        maxInjectChars = { settings.knowledge.maxInjectChars },
        scopeProvider = { convId -> knowledgeScopeFor(convId) },
    )

    private val orchestrator: VaporOrchestrator = VaporOrchestrator(
        // 创建 Agent 时的初始模型（ensureAgent 随后会按该会话自己的模型再覆盖一次）。
        modelProvider = { buildModel(settings) },
        // 每次模型请求前按「发起请求的会话」解析模型：每个会话用自己正在用的模型，
        // 后台会话并行运行时不会被别的会话切模型带跑（含子代理）。
        scopedModelProvider = {
            val scopeConvId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId
            modelForConversation(scopeConvId ?: currentConversationId)
        },
        // 运行中改思考强度：下一次模型请求前对齐，无需等本轮结束。
        thinkingLevelProvider = { effectiveThinkingLevel(settings) },
        // 加速模式：同一模型请求并发对冲（2.5s 内首 token 没来就补发第二路——连响应头都没到、或已 Start 但一直不出内容都算；谁先出内容用谁，另一路立即取消）。
        streamFn = HedgedStreamFn(provider, enabled = { settings.speedMode }),
        // API Key 跟着会话的模型所属服务商走：不同服务商的会话同时后台运行也不会拿错 Key。
        getApiKey = { _ ->
            val scopeConvId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId
            apiKeyForConversation(scopeConvId ?: currentConversationId)
        },
        registry = ToolRegistry().apply {
            register(DemoTools.getTime, group = "time", exposure = exposureFor(DemoTools.getTime.name), keywords = specOf(DemoTools.getTime.name).keywords)
            // 交互工具：ask_question，模型需要澄清时向用户提问并等待选择。
            register(
                askQuestionTool.tool,
                group = ASK_QUESTION_GROUP,
                exposure = exposureFor(askQuestionTool.tool.name),
                keywords = specOf(askQuestionTool.tool.name).keywords,
            )
            // 持久目标工具组（goal）：create_goal / get_goal / update_goal。
            // 目标每轮由 contextAugmenter 作为动态附注注入；模型停下时由 core 的 goalContinuation 口子自动续跑。
            goalTools.all().forEach { entry ->
                register(
                    entry.tool,
                    group = GOAL_TOOL_GROUP,
                    exposure = exposureFor(entry.tool.name),
                    sensitive = entry.sensitive,
                    keywords = specOf(entry.tool.name).keywords,
                )
            }
            register(DemoTools.deviceInfo, group = "device", exposure = exposureFor(DemoTools.deviceInfo.name), sensitive = true, keywords = specOf(DemoTools.deviceInfo.name).keywords)
            register(DemoTools.rollDice, group = "fun", exposure = exposureFor(DemoTools.rollDice.name), keywords = specOf(DemoTools.rollDice.name).keywords)
            register(webTools.searchTool, group = "web", exposure = exposureFor(webTools.searchTool.name), enabled = settings.webSearch.enabled, keywords = specOf(webTools.searchTool.name).keywords)
            register(webTools.fetchTool, group = "web", exposure = exposureFor(webTools.fetchTool.name), enabled = settings.webSearch.enabled, keywords = specOf(webTools.fetchTool.name).keywords)
            // 能力判定通过的工具才注册进编排层；无障碍与 Root 两级的授权可随时在系统里变化，
            // 工具始终注册，由执行时再做动态检查；不可用的能力在编排页仍可见其判定结果。
            deviceTools.forEach { device ->
                if (device.grantable || device.tier != PermissionTier.NORMAL || deviceGate.isAvailable(device.capability)) {
                    register(
                        device.tool,
                        group = device.group,
                        exposure = exposureFor(device.tool.name),
                        sensitive = device.sensitive,
                        enabled = device.tool.name !in LEGACY_TOOLS_REPLACED_BY_SCREEN_TOOLS &&
                            (device.group != GROUP_BROWSER || settings.browser.enabled),
                        keywords = specOf(device.tool.name).keywords,
                    )
                }
            }
            // 「Vapor 自身控制」工具组（vapor）：读取/切换自身页面、设置、工具开关、模型、外观与触感。
            VaporSelfTools(this@ChatViewModel).all().forEach { entry ->
                register(
                    entry.tool,
                    group = VAPOR_TOOL_GROUP,
                    exposure = exposureFor(entry.tool.name),
                    sensitive = entry.sensitive,
                    keywords = specOf(entry.tool.name).keywords,
                )
            }
            // 记忆工具组（memory）：读写 memory.md（memory_read / memory_write）；随「记忆」总开关启停。
            MemoryTools().all().forEach { entry ->
                register(
                    entry.tool,
                    group = MEMORY_TOOL_GROUP,
                    exposure = exposureFor(entry.tool.name),
                    sensitive = entry.sensitive,
                    enabled = settings.memory.enabled,
                    keywords = specOf(entry.tool.name).keywords,
                )
            }
            // 自动化 · 经验库工具组（experience）：经验卡检索 / 保存 / 反馈，随「自动化」总开关启停。
            ExperienceTools().all().forEach { entry ->
                register(
                    entry.tool,
                    group = EXPERIENCE_TOOL_GROUP,
                    exposure = exposureFor(entry.tool.name),
                    sensitive = entry.sensitive,
                    enabled = settings.automation.enabled,
                    keywords = specOf(entry.tool.name).keywords,
                )
            }
            // 记录类型工具组（knowledge_tags）：模板驱动的通用记录流程——看模板/建模板、按模板记入、查记录、统计。
            // 记录属于知识库模块（入口在「库 → 闪记 → 记录」，不是知识库资料），随知识库总开关启停：
            // 总开关关着时不能只剩这套 kb_* 工具，否则模型会把记录当成知识库来导入资料（实测踩过）。
            KnowledgeTagTools(application).all().forEach { entry ->
                register(
                    entry.tool,
                    group = KNOWLEDGE_TAG_GROUP,
                    exposure = exposureFor(entry.tool.name),
                    sensitive = entry.sensitive,
                    enabled = settings.knowledge.enabled,
                    keywords = specOf(entry.tool.name).keywords,
                )
            }
            // 知识库工具组（knowledge）：kb_list / kb_search / kb_read / kb_manage，scope = 总开关打开时的全部可用知识库。
            knowledgeTools.all().forEach { entry ->
                register(
                    entry.tool,
                    group = KnowledgeTools.TOOL_GROUP,
                    exposure = exposureFor(entry.tool.name),
                    sensitive = entry.sensitive,
                    enabled = settings.knowledge.enabled,
                    keywords = specOf(entry.tool.name).keywords,
                )
            }
            // 附件工具组（attachments）：file_info / file_read / doc_extract / ocr / file_search，只服务文件附件。
            attachmentTools.all().forEach { entry ->
                register(
                    entry.tool,
                    group = ATTACHMENT_TOOL_GROUP,
                    exposure = exposureFor(entry.tool.name),
                    sensitive = entry.sensitive,
                    keywords = specOf(entry.tool.name).keywords,
                )
            }
            // 产出交付（attachments）：deliver_files 把模型产出的文件 / 图片发给用户，聊天里展示为图片预览 / 文件卡片。
            register(
                deliverFilesTool.tool,
                group = ATTACHMENT_TOOL_GROUP,
                exposure = exposureFor(deliverFilesTool.tool.name),
                keywords = specOf(deliverFilesTool.tool.name).keywords,
            )
            // 用户手动改过的单工具开关（settings.toolEnabledOverrides）覆盖默认值，重启后保留；
            // 分组总开关关闭的组不应用覆盖，避免绕过总开关把工具打开。
            val groupMasters = mapOf(
                GROUP_WEB to settings.webSearch.enabled,
                GROUP_BROWSER to settings.browser.enabled,
                MEMORY_TOOL_GROUP to settings.memory.enabled,
                KnowledgeTools.TOOL_GROUP to settings.knowledge.enabled,
                KNOWLEDGE_TAG_GROUP to settings.knowledge.enabled,
                EXPERIENCE_TOOL_GROUP to settings.automation.enabled,
            )
            settings.toolEnabledOverrides.forEach { (toolName, on) ->
                val reg = registration(toolName) ?: return@forEach
                if (groupMasters[reg.group] == false) return@forEach
                setEnabled(toolName, on)
            }
            // 联网倾向为「仅」时，另一组联网工具开机即停用（与 projectToolEnablement 同口径）。
            networkTendencyBlockedTools(settings.activeNetworkTendency).forEach { setEnabled(it, false) }
        },
        skills = SkillCatalog(initialSkills()),
        // 通用核心（原则/风格/边界）用编排层默认值；身份段换成 Vapor 自己的；聊天模式用一句最简身份。
        corePrompts = CorePrompts(identity = VaporPrompts.IDENTITY, chatIdentity = VaporPrompts.CHAT_IDENTITY),
        approvalGate = ApprovalGate { request -> requestApproval(request) },
        compactor = compactor,
        retryObserver = retryObserver,
        // 模型请求重试策略实时读设置页的「模型重试」：改了立即对下一次请求（含子代理、压缩摘要）生效。
        retryPolicyProvider = { settings.toRetryPolicy() },
    ).apply {
        // 自动裁剪/压缩后作废界面树增量基线：旧工具结果被截成 240 字 / 历史被摘要后，
        // 模型手里不再有完整上一棵界面树，虚拟屏下一次动作后必须回传全量树。
        onContextTrimmed = { convId ->
            if (convId.isNotBlank()) runCatching { VirtualDisplayManager.get(appContext).invalidateTreeBaseline(convId) }
        }
        // 聊天模式只下发精简版内置浏览器（描述短、结果截断），尽量省 token。
        chatModeBrowserTool = deviceToolsOwner.chatModeBrowserTool.tool
        // 聊天模式的「联网」开关：统一后的联网总开关关闭时不下发内置浏览器，系统提示退回纯聊天无工具说明。
        chatModeWebEnabled = { this@ChatViewModel.activeWebEnabled }
        // 聊天/任务模式各自的「工具能力」开关（读取该模式的记忆；默认开启，关闭时不下发普通工具）。
        modeToolsEnabled = { chatOnlyMode -> this@ChatViewModel.toolsEnabledInMode(chatOnlyMode) }
        // 网络搜索 / 内置浏览器独立于「工具能力」开关：两组工具由联网总开关单独控制，任务 / 聊天模式下关闭工具能力时仍正常下发，
        // 聊天模式也不再要求列入 chatModeTools 清单。
        networkToolGroups = setOf(GROUP_WEB, GROUP_BROWSER)
        // 聊天模式「工具能力」开启时允许下发的非联网工具清单：在「编排 → 工具 → 工具清单」每行正式开关下方的聊天模式开关里调节，默认含 ask_question、知识库读取与记忆工具。
        chatModeToolNames = { settings.chatModeTools.toSet() }
        // 经验库仅在 task 模式启动：即使旧清单里勾过经验工具，聊天模式也一律不下发。
        chatModeDisabledGroups = setOf(EXPERIENCE_TOOL_GROUP)
        // 对话模式附加段：当前模型说明 + 一句联网倾向（自动时为空）+ 知识库 / 记忆指引（聊天模式启用对应能力时）。
        // 聊天模式现在是精简提示词 + 知识库资料与记忆可用（自动召回 / memory.md 注入与 kb_* / memory_* 工具）。
        chatModePromptSections = {
            buildList {
                val modelLine = VaporPrompts.currentModelLine(activeModelPromptLabel())
                if (modelLine.isNotEmpty()) {
                    add(PromptSectionView(id = "model_identity", priority = 5, title = null, content = modelLine))
                }
                val webTendency = VaporPrompts.chatNetworkTendency(settings)
                if (webTendency.isNotEmpty()) {
                    add(PromptSectionView(id = "web_tendency", priority = 45, title = null, content = webTendency))
                }
                val knowledgeAvailable = settings.knowledge.enabled && toolsEnabledInMode(true) &&
                    settings.chatModeTools.any { it in CHAT_MODE_KNOWLEDGE_TOOLS }
                if (knowledgeAvailable) {
                    add(PromptSectionView(id = "chat_knowledge", priority = 44, title = null, content = VaporPrompts.chatKnowledgePolicy()))
                }
                val memoryAvailable = settings.memory.enabled && toolsEnabledInMode(true) &&
                    settings.chatModeTools.any { it in CHAT_MODE_MEMORY_TOOLS }
                if (memoryAvailable) {
                    add(PromptSectionView(id = "chat_memory", priority = 43, title = null, content = VaporPrompts.chatMemoryPolicy()))
                }
            }
        }
        // 子代理系统提示里的产品政策段：按子代理实际拿到的工具名裁剪，不向子代理提它没有的工具。
        subagentPromptSections = { names -> subagentProductPromptSections(names) }
        // 工具检索（RAG over tool descriptions）：向量索引复用知识库第一个配置了嵌入模型的知识库，
        // 未配置或调用失败时 ToolRetriever 自动回退关键词打分。
        enableToolRetrieval = settings.toolRetrieval.enabled
        toolRetrievalTopK = settings.toolRetrieval.topK
        toolRetrievalMinScore = settings.toolRetrieval.minScore
        // 屏幕倾向前台（倾向前台 / 仅前台）时 display 已降为按需：自动召回也要排除它，否则任何手机任务都会把它重新召回进工具表；
        // 仅虚拟屏时同理排除 foreground，避免「只用虚拟屏」时又被自动召回前台工具。
        // 联网倾向同理：倾向 / 仅联网时排除 browser，倾向 / 仅浏览器时排除 web_search、web_fetch（偏好入口已常驻或可用，别把另一入口召回进来）。
        toolRetrievalExcluded = { name ->
            val screenTendency = settings.activeScreenTendency
            val networkTendency = effectiveNetworkTendency(settings)
            (name == "display" && screenTendency.preferForeground) ||
                (name == "foreground" && screenTendency == ScreenTendency.VIRTUAL_ONLY) ||
                (name == "browser" && networkTendency.preferWebSearch) ||
                (name in NETWORK_SEARCH_TOOLS && networkTendency.preferBrowser)
        }
        toolEmbedderResolver = resolver@{
            val cfg = knowledgeRepository.toolEmbeddingConfig() ?: return@resolver null
            ResolvedToolEmbedder(
                cacheKey = "knowledge:${cfg.providerId}:${cfg.modelId}:${cfg.dimensions}",
                embedder = ToolEmbedder { texts -> knowledgeRepository.embedForToolRetrieval(cfg, texts) },
            )
        }
        // 人格段按会话动态注入（见 createAgent / refreshSystemPrompt 的 personaPrompt 参数），
        // 不再挂在全局 PromptBuilder 上，避免不同会话互相串人格。
        // 只放会话内稳定的事实；当前日期与时间由 get_time 工具提供，
        // 避免跨午夜过期，也避免每天变动的系统提示破坏前缀缓存。
        // 身份段覆盖默认 Vapor 身份：带上「当前配置的模型」，随模型切换刷新系统提示（不覆盖人格；模型只作为运行环境说明）。
        promptBuilder.section("identity", priority = 0) { VaporPrompts.identity(activeModelPromptLabel()) }
        promptBuilder.section("input_handling", priority = 20) { VaporPrompts.INPUT_HANDLING }
        // 时间规则只在 get_time 可用时注入（工具能力关闭 / 工具被关掉时不出现幽灵指令）。
        promptBuilder.section("environment", priority = 25, requiresTools = listOf("get_time")) { VaporPrompts.TIME_RULE }
        // 视觉能力说明：当前模型是文本模型（不支持图片输入）时才注入，明确禁止用 screenshot 验证屏幕，指引用 ui 读屏。
        // 只在屏幕类工具可用时出现；具体提到哪种读屏路径按实际启用的工具拼装。
        promptBuilder.section(
            "vision_policy",
            priority = 26,
            title = "Vision",
            requiresTools = listOf("display", "foreground", "read_screen"),
        ) {
            val names = promptAvailableToolNames()
            VaporPrompts.visionPolicy(
                seesImages = VisionCapability.currentModelSeesImages,
                displayAvailable = "display" in names,
                foregroundAvailable = "foreground" in names,
                readScreenAvailable = "read_screen" in names,
            )
        }
        // 朗读规则：只看设置开关（不读语音模型异步就绪态），系统提示跨轮稳定。
        promptBuilder.section("voice_policy", priority = 27) {
            VaporPrompts.voicePolicy(autoReadEnabled = settings.voice.autoReadReplies)
        }
        promptBuilder.section(
            "memory_policy",
            priority = 28,
            title = "Memory & knowledge base",
            requiresTools = listOf("memory_", "kb_"),
        ) {
            val names = promptAvailableToolNames()
            VaporPrompts.memoryPolicy(
                memoryToolsAvailable = names.any { it.startsWith("memory_") },
                // 知识库资料工具（kb_list / kb_search / kb_read / kb_manage）与记录工具（knowledge_tags 组）分开判断：
                // 只有记录工具可用时不能讲「knowledge base holds ... records」，否则模型会把记录当知识库资料来导入。
                knowledgeToolsAvailable = names.any { it in KNOWLEDGE_DOC_TOOLS },
                recordToolsAvailable = names.any { it in KNOWLEDGE_RECORD_TOOLS },
            )
        }
        // 产出交付规则：产出型任务收尾要调 deliver_files 把文件 / 图片发到聊天里（图片预览 / 文件卡片），
        // 不能只在正文里贴本地路径。工具不可用（聊天模式 / 被关掉）时不注入，避免幽灵指令。
        promptBuilder.section(
            "deliver_files_policy",
            priority = 29,
            requiresTools = listOf("deliver_files"),
        ) { VaporPrompts.DELIVER_FILES_POLICY }
        // 持续目标默认调用：工具可用（任务模式）时告诉模型长任务默认自己 create_goal 并 update_goal 记进度，
        // 不等用户敲 /goal；聊天模式 / 工具关掉时 create_goal 不可用，不注入（不写幽灵指令）。
        promptBuilder.section(
            "goal_policy",
            priority = 30,
            title = "Goals",
            requiresTools = listOf("create_goal", "update_goal"),
        ) { VaporPrompts.GOAL_POLICY }
        promptBuilder.section(
            "vapor_policy",
            priority = 40,
            title = "Phone operating rules",
            requiresTools = listOf("display", "foreground"),
        ) {
            val names = promptAvailableToolNames()
            // 用户关掉「虚拟屏能力」（display 工具开关）后按没有后台虚拟屏处理：屏幕指引与路由全部改走 foreground 主屏。
            val displayAvailable = "display" in names
            VaporPrompts.devicePolicy(
                settings,
                virtualDisplaySupported = displayAvailable,
                webToolsAvailable = names.any { it == "browser" || it == "web_search" || it == "web_fetch" },
                shellAvailable = names.any { it == "shell" || it == "run_command" || it == "terminal" || it == "root_command" },
                toolSearchAvailable = orchestrator.enableToolSearch,
                vaporListToolsAvailable = "vapor_list_tools" in names,
                listAppsAvailable = "list_apps" in names,
                vaporToolsAvailable = names.any { it.startsWith("vapor_") },
                displayToolAvailable = displayAvailable,
            )
        }
        promptBuilder.section(
            "web_policy",
            priority = 45,
            title = "Web policy",
            requiresTools = listOf("browser", "web_search", "web_fetch"),
        ) {
            val names = promptAvailableToolNames()
            VaporPrompts.webPolicy(
                settings,
                webSearchAvailable = "web_search" in names || "web_fetch" in names,
                browserAvailable = "browser" in names,
            )
        }
        // 知识库自动召回 + 虚拟屏状态变化（用户接管/交还、应用被切到主屏前台）：
        // 以临时 UserMessage 追加在当前对话尾部，而不是 SystemMessage——provider 会把所有
        // SystemMessage 合并进最开头的 system prompt，临时内容一变就让整段历史前缀缓存失效。
        contextAugmenter = augment@{ messages, _ ->
            val scopeConvId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId
            val key = scopeConvId?.takeIf { it.isNotBlank() } ?: "__default__"
            // 聊天模式不做经验库注入，也不追加虚拟屏相关附注：保持纯对话。
            // 知识库（用户主动开启「对话时自动参考」）与记忆（memory.md）一样在聊天模式同样注入 / 自动召回；
            // 两者都不依赖任务工具，聊天模式用户也能直接用知识库资料。
            val chatOnly = !scopeConvId.isNullOrEmpty() && chatOnlyForConversation(scopeConvId)
            // 每轮只算一次：项目清单扫描、知识库召回、memory.md 拼装、经验卡注入都依赖磁盘 IO 或本轮状态，
            // 同一轮多个工具步骤复用缓存结果，不再每一步重跑嵌入 / 文件扫描（也保证每步附注内容一致，前缀缓存不抖）。
            val static = turnStaticContextFor(key, scopeConvId, chatOnly, messages)
            val blocks = ArrayList<String>()
            // 持续目标（Goal）：每次请求都现读最新目标状态（不跟着本轮静态缓存走），
            // update_goal 改了状态 / 进度后下一步请求立刻生效；没有目标或已清理时不占上下文。
            val goalBlock = scopeConvId?.takeIf { it.isNotBlank() }
                ?.let { id -> runCatching { goalStore.load(id) }.getOrNull() }
                ?.let { goal -> GoalPrompts.contextBlock(goal) }
                .orEmpty()
            if (!chatOnly && goalBlock.isNotEmpty()) blocks += goalBlock
            if (static.projectBlock.isNotEmpty()) blocks += static.projectBlock
            if (static.knowledgeBlock.isNotEmpty()) blocks += static.knowledgeBlock
            if (static.memoryBlock.isNotEmpty()) blocks += static.memoryBlock
            if (static.experienceBlock.isNotEmpty()) blocks += static.experienceBlock
            if (!chatOnly) {
                // 控制权变化 / 虚拟屏状态变化说明：每步吐出的新通知追加进本轮累计列表，不因为只消费一次而中途丢失；
                // 中途发生的用户接管 / 交还会一直留到本轮结束。
                val takeoverNew = AgentRunControl.consumeNotices(scopeConvId)
                appendCumulativeNotices(TURN_TAKEOVER, key, takeoverNew)
                val takeoverCumulative = snapshotCumulativeNotices(TURN_TAKEOVER, key)
                if (takeoverCumulative.isNotEmpty()) {
                    blocks += clipContextBlock(
                        "[System notice · virtual display control change (user action)]\n" + takeoverCumulative.joinToString("\n") +
                            "\nThese changes happened after your last action; decide the next step accordingly (during user takeover do not operate the virtual display; after it is handed back, read the current UI ONCE, then continue the original goal from the current screen — do not restart from scratch or close/reopen the app).",
                        MAX_NOTICE_CONTEXT_CHARS,
                    )
                }
                val displayNew = VirtualDisplayManager.get(application).consumeModelNotices(scopeConvId)
                appendCumulativeNotices(TURN_DISPLAY, key, displayNew)
                val displayCumulative = snapshotCumulativeNotices(TURN_DISPLAY, key)
                if (displayCumulative.isNotEmpty()) {
                    blocks += clipContextBlock(
                        "[System notice · virtual display state change (automatic detection / auto-restart)]\n" + displayCumulative.joinToString("\n") +
                            "\nThese changes happened after your last action; decide the next step accordingly. If a display was auto-restarted, its new display_id is given above: read the new screen ONCE with display(action=\"ui\") (screenshot only if the current model supports images, otherwise never call it) and never reuse the old display_id, old frames or guessed coordinates.",
                        MAX_NOTICE_CONTEXT_CHARS,
                    )
                }
                // 加速模式 · 执行期屏幕变化感知（借鉴同类后台看屏思路）：模型上次读屏之后屏幕又变了 →
                // 给下一步请求追加一条动态附注，提醒别拿旧截图 / 旧坐标操作。抽帧只在本地 diff，不把图发给模型；
                // 同一变化只告知一次，每步最多一条。
                if (settings.speedMode) {
                    val change = ScreenWatchSampler.latestChange()
                    val lastRead = ScreenWatchSampler.lastScreenReadAt()
                    if (change != null) {
                        val alreadyNotified = synchronized(turnContextLock) { speedWatchNoticeAt[key] } ?: 0L
                        // 模型已经读到了比这次变化更新的画面就不必再提醒。
                        if (change.timestampMs > alreadyNotified && change.timestampMs > lastRead) {
                            val nowMs = System.currentTimeMillis()
                            val ageSec = (nowMs - change.timestampMs).coerceAtLeast(0L) / 1000.0
                            val ageText = if (ageSec < 1.0) "just now" else "%.1fs ago".format(java.util.Locale.US, ageSec)
                            val sinceRead = if (lastRead > 0L) {
                                "last screen read %.1fs ago".format(java.util.Locale.US, (nowMs - lastRead).coerceAtLeast(0L) / 1000.0)
                            } else {
                                "no screen read yet"
                            }
                            val pkg = change.packageName?.let { " ($it)" }.orEmpty()
                            val size = if (change.width > 0 && change.height > 0) " ${change.width}x${change.height}" else ""
                            blocks += clipContextBlock(
                                "[System notice · live screen watch (speed mode)]\nThe screen changed $ageText ($sinceRead) — ${change.source}$pkg$size. Do not act on an older screenshot or its coordinates: read the screen again (display(action=\"ui\") or foreground(action=\"ui\"); add a screenshot only if your model supports images) before the next action.",
                                MAX_NOTICE_CONTEXT_CHARS,
                            )
                            synchronized(turnContextLock) { speedWatchNoticeAt[key] = change.timestampMs }
                        }
                    }
                }
            }
            val note = joinTurnContextBlocks(blocks)
            if (note.isEmpty()) {
                messages
            } else {
                // 所有临时附注合成单条 UserMessage，插到最后一条真实用户消息之前：
                // 不把多条连续 user 消息堆在尾部；多步工具循环里位置固定，不改变已发历史的前缀。
                val noteMessage = UserMessage.ofText(note)
                val insertIndex = messages.indexOfLast { it is UserMessage }
                if (insertIndex < 0) {
                    messages + noteMessage
                } else {
                    ArrayList<AgentMessage>(messages.size + 1).apply {
                        addAll(messages.subList(0, insertIndex))
                        add(noteMessage)
                        addAll(messages.subList(insertIndex, messages.size))
                    }
                }
            }
        }
    }

    // ── 本轮动态上下文（临时附注）的缓存与累计状态 ──────────────────────────────
    // 同一轮的静态部分只算一次；通知类每步累积；都在 launchTurn 开始 / 结束时清空。
    private data class TurnStaticContext(
        val projectBlock: String = "",
        val knowledgeBlock: String = "",
        val memoryBlock: String = "",
        val experienceBlock: String = "",
        /** 本轮知识库实际注入的命中（引用面板展示用）；无知识召回时为空。 */
        val knowledgeRefs: List<KnowledgeRef> = emptyList(),
    )

    private val turnStaticContext = mutableMapOf<String, TurnStaticContext>()
    private val takeoverNoticeCache = mutableMapOf<String, MutableList<String>>()
    private val displayNoticeCache = mutableMapOf<String, MutableList<String>>()
    /** 加速模式「屏幕已变化」附注已告知到的变化时间戳（每个会话本轮各自记，轮次结束清空）。 */
    private val speedWatchNoticeAt = mutableMapOf<String, Long>()
    private val turnContextLock = Any()

    private object TURN_TAKEOVER
    private object TURN_DISPLAY

    private fun resetTurnContextCache(convId: String) {
        val key = convId.ifBlank { "__default__" }
        synchronized(turnContextLock) {
            turnStaticContext.remove(key)
            takeoverNoticeCache.remove(key)
            displayNoticeCache.remove(key)
            speedWatchNoticeAt.remove(key)
        }
    }

    // ── 加速模式 · 执行期屏幕变化采样循环 ──────────────────────────────────────
    // 只在「加速模式开着 + 至少一个任务模式会话正在执行」时以约 250ms 间隔抓帧做变化检测；
    // 不跑时立刻停抓并清空环形缓存（熄屏在采样器内部直接返回，零抓屏开销）。
    private fun startSpeedScreenWatch() {
        viewModelScope.launch {
            var watching = false
            while (true) {
                val should = settings.speedMode &&
                    runningConversationIds.any { !chatOnlyForConversation(it) }
                if (!should) {
                    if (watching) {
                        watching = false
                        runCatching { ScreenWatchSampler.reset() }
                    }
                    delay(200L)
                    continue
                }
                watching = true
                val startedAt = SystemClock.elapsedRealtime()
                runCatching { ScreenWatchSampler.sampleOnce(appContext) }
                val spent = SystemClock.elapsedRealtime() - startedAt
                delay((SCREEN_WATCH_INTERVAL_MS - spent).coerceAtLeast(60L))
            }
        }
    }

    init {
        startSpeedScreenWatch()
    }

    private fun appendCumulativeNotices(kind: Any, key: String, fresh: List<String>) {
        if (fresh.isEmpty()) return
        synchronized(turnContextLock) {
            val target = if (kind === TURN_TAKEOVER) takeoverNoticeCache else displayNoticeCache
            val list = target.getOrPut(key) { mutableListOf() }
            fresh.forEach { if (it !in list) list += it }
        }
    }

    private fun snapshotCumulativeNotices(kind: Any, key: String): List<String> = synchronized(turnContextLock) {
        val target = if (kind === TURN_TAKEOVER) takeoverNoticeCache else displayNoticeCache
        target[key]?.toList().orEmpty()
    }

    private suspend fun turnStaticContextFor(
        key: String,
        scopeConvId: String?,
        chatOnly: Boolean,
        messages: List<AgentMessage>,
    ): TurnStaticContext {
        synchronized(turnContextLock) { turnStaticContext[key] }?.let { return it }
        // 项目会话：按磁盘扫描项目文件夹，只给文件清单（元数据，不含正文）作为临时附注；聊天模式也带上。
        var projectBlock = ""
        val scopeProjectId = scopeConvId?.takeIf { it.isNotBlank() }?.let { findProjectIdForConversation(it) }
        if (!scopeProjectId.isNullOrBlank() && projects.any { it.id == scopeProjectId }) {
            val manifest = runCatching {
                withContext(Dispatchers.IO) { projectStore.syncFiles(scopeProjectId) }
                attachmentLibrary.projectManifestBlock(scopeProjectId)
            }.getOrNull()
            if (!manifest.isNullOrBlank()) {
                val hint = if (chatOnly) {
                    "The files above are the project's reference list; this chat has no file tools, so do not claim to have read a file unless its content is in the conversation."
                } else {
                    "Use file_* tools with these ids to inspect files when needed; do not assume file content without reading it. " +
                        "Relative paths are under the project folder (Android terminal cwd; Linux sandbox /root/workspace)."
                }
                projectBlock = clipContextBlock("[Project context · files in this project]\n$manifest\n$hint", MAX_PROJECT_CONTEXT_CHARS)
            }
        }
        // 知识库自动召回：只对第一条用户提问算一次，取出 augmenter 追加的附注正文与实际注入的命中（之后每步复用）。
        // 聊天模式同样参与召回（用户开启知识库「对话时自动参考」即生效），不再只限任务模式。
        var knowledgeBlock = ""
        var knowledgeRefs: List<KnowledgeRef> = emptyList()
        runCatching {
            val result = knowledgeContextAugmenter.augment(messages)
            val augmented = result.messages
            val block = if (augmented.size > messages.size) {
                augmented.drop(messages.size)
                    .filterIsInstance<UserMessage>()
                    .joinToString("\n\n") { it.text }
                    .trim()
            } else {
                ""
            }
            block to result.hits
        }.getOrNull()?.let { (block, hits) ->
            knowledgeBlock = clipContextBlock(block, MAX_KNOWLEDGE_CONTEXT_CHARS)
            // 引用只保存展示与回查需要的字段，正文快照截断到上限避免消息 payload 过大。
            knowledgeRefs = hits.take(MAX_KNOWLEDGE_REFS).map { hit ->
                KnowledgeRef(
                    baseId = hit.baseId,
                    itemId = hit.itemId,
                    chunkId = hit.chunkId,
                    title = hit.title.take(120),
                    source = hit.source.take(200),
                    content = hit.content.take(MAX_KNOWLEDGE_REF_CHARS),
                    score = hit.score,
                )
            }
        }
        // 记忆（memory.md）：一份用户可见、可编辑的 Markdown 文件，总开关打开时整份原样拼进本轮临时附注；
        // 没有实际条目 / 总开关关闭时不注入、不占上下文。
        var memoryBlock = ""
        val memorySettings = settings.memory
        if (memorySettings.enabled) {
            memoryBlock = runCatching { MemoryBank.promptBlock(memorySettings.maxChars) }
                .getOrNull().orEmpty()
                .let { clipContextBlock(it, MAX_MEMORY_CONTEXT_CHARS) }
        }
        // 自动化 · 经验库手动注入：只把用户勾选的注入卡算一次（已删除 / 已停用的卡自动跳过）。
        var experienceBlock = ""
        if (!chatOnly) {
            val automation = settings.automation
            if (automation.enabled && automation.injectIds.isNotEmpty()) {
                experienceBlock = runCatching {
                    val cards = ExperienceBank.injectableRecords(automation.injectIds)
                    ExperienceBank.buildInjectBlock(cards, budget = MAX_EXPERIENCE_CONTEXT_CHARS).orEmpty()
                }.getOrDefault("").let { clipContextBlock(it, MAX_EXPERIENCE_CONTEXT_CHARS) }
            }
        }
        val computed = TurnStaticContext(projectBlock, knowledgeBlock, memoryBlock, experienceBlock, knowledgeRefs)
        synchronized(turnContextLock) { turnStaticContext[key] = computed }
        return computed
    }

    /** 本轮知识库命中（供回答收尾时挂到助手消息上做「参考资料」）；本轮还没算过 / 已清缓存时为空。 */
    private fun knowledgeRefsForTurn(convId: String): List<KnowledgeRef> {
        val key = convId.ifBlank { "__default__" }
        return synchronized(turnContextLock) { turnStaticContext[key]?.knowledgeRefs }.orEmpty()
    }

    /** 合并两次命中的引用：按 chunkId 去重，保留最近的 MAX_KNOWLEDGE_REFS 条（「继续」复用旧气泡时旧引用不丢）。 */
    private fun mergeKnowledgeRefs(existing: List<KnowledgeRef>, incoming: List<KnowledgeRef>): List<KnowledgeRef> {
        if (incoming.isEmpty()) return existing
        val seen = HashSet<String>()
        val merged = ArrayList<KnowledgeRef>(existing.size + incoming.size)
        for (ref in existing + incoming) {
            val key = ref.chunkId.ifBlank { "${ref.itemId}:${ref.content.hashCode()}" }
            if (seen.add(key)) merged += ref
        }
        return if (merged.size <= MAX_KNOWLEDGE_REFS) merged else merged.takeLast(MAX_KNOWLEDGE_REFS)
    }

    private fun clipContextBlock(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val keep = maxChars.coerceAtLeast(0)
        if (keep <= 30) return text.take(keep)
        return text.take(keep - 20).trimEnd() + "\n…(truncated)"
    }

    /** 把各块临时附注合成一条消息正文，并施加总字符预算（先保前面的段，超出部分截断并停止）。 */
    private fun joinTurnContextBlocks(blocks: List<String>): String {
        val sb = StringBuilder()
        for (raw in blocks) {
            val block = raw.trim()
            if (block.isEmpty()) continue
            val separator = if (sb.isEmpty()) 0 else 2
            val remaining = MAX_TURN_CONTEXT_CHARS - sb.length - separator
            if (remaining <= 60) break
            if (sb.isNotEmpty()) sb.append("\n\n")
            if (block.length <= remaining) {
                sb.append(block)
            } else {
                sb.append(clipContextBlock(block, remaining))
                break
            }
        }
        return sb.toString()
    }

    /** 当前配置模型的展示名（身份段里的「Current model」；未配置时为空串）。 */
    private fun activeModelPromptLabel(): String {
        val model = runCatching { settings.activeModel }.getOrNull() ?: return ""
        val title = model.title.trim()
        val id = model.modelId.trim()
        return when {
            title.isEmpty() -> id
            id.isEmpty() || id == title -> title
            else -> "$title ($id)"
        }
    }

    /** 系统提示分段按「当前模式下实际可用的工具名」判断：任务模式开工具能力用全部已启用工具，关闭时只剩联网工具。 */
    private fun promptAvailableToolNames(): Set<String> {
        val enabled = orchestrator.registry.all().filter { it.enabled }
        return if (toolsEnabledInMode(false)) {
            enabled.mapTo(HashSet()) { it.tool.name }
        } else {
            val network = orchestrator.networkToolGroups
            enabled.filter { it.group in network }.mapTo(HashSet()) { it.tool.name }
        }
    }

    /**
     * 子代理系统提示里的产品政策段：仅按子代理实际可见工具名 [names] 生成，
     * 不向子代理提它没有的工具（不同于主提示里的 tool_search / vapor_* 等说明）。
     */
    private fun subagentProductPromptSections(names: Set<String>): List<PromptSectionView> {
        val s = settings
        return buildList {
            if ("get_time" in names) {
                add(PromptSectionView(id = "environment", priority = 25, title = null, content = VaporPrompts.TIME_RULE))
            }
            if (names.any { it == "display" || it == "foreground" || it == "read_screen" }) {
                val vision = VaporPrompts.visionPolicy(
                    seesImages = VisionCapability.currentModelSeesImages,
                    displayAvailable = "display" in names,
                    foregroundAvailable = "foreground" in names,
                    readScreenAvailable = "read_screen" in names,
                )
                if (vision.isNotEmpty()) {
                    add(PromptSectionView(id = "vision_policy", priority = 26, title = "Vision", content = vision))
                }
            }
            val memoryAvailable = names.any { it.startsWith("memory_") }
            val knowledgeAvailable = names.any { it in KNOWLEDGE_DOC_TOOLS }
            val recordToolsAvailable = names.any { it in KNOWLEDGE_RECORD_TOOLS }
            val memory = VaporPrompts.memoryPolicy(memoryAvailable, knowledgeAvailable, recordToolsAvailable)
            if (memory.isNotEmpty()) {
                add(PromptSectionView(id = "memory_policy", priority = 28, title = "Memory & knowledge base", content = memory))
            }
            if (names.any { it == "display" || it == "foreground" }) {
                val device = VaporPrompts.devicePolicy(
                    s,
                    virtualDisplaySupported = "display" in names,
                    webToolsAvailable = names.any { it == "browser" || it == "web_search" || it == "web_fetch" },
                    shellAvailable = names.any { it == "shell" || it == "run_command" || it == "terminal" || it == "root_command" },
                    toolSearchAvailable = false,
                    vaporListToolsAvailable = "vapor_list_tools" in names,
                    listAppsAvailable = "list_apps" in names,
                    vaporToolsAvailable = names.any { it.startsWith("vapor_") },
                    displayToolAvailable = "display" in names,
                )
                if (device.isNotEmpty()) {
                    add(PromptSectionView(id = "vapor_policy", priority = 40, title = "Phone operating rules", content = device))
                }
            }
            val web = VaporPrompts.webPolicy(
                s,
                webSearchAvailable = "web_search" in names || "web_fetch" in names,
                browserAvailable = "browser" in names,
            )
            if (web.isNotEmpty()) {
                add(PromptSectionView(id = "web_policy", priority = 45, title = "Web policy", content = web))
            }
        }
    }

    /** MCP Client：全局调用外部 MCP Server 的工具（注册进 orchestrator.registry，所有会话共享）。 */
    private val mcpClientManager: McpClientManager by lazy {
        McpClientManager(orchestrator.registry, onChanged = { onMcpClientChanged() }, toolEnabledOverride = { name -> settings.toolEnabledOverrides[name] })
    }

    /** 设置页「MCP」用：观察外部 server 的连接状态与工具清单。 */
    val mcpManager: McpClientManager get() = mcpClientManager

    /** 全局工具注册表（MCP Server 桥接层读取工具定义与执行）。 */
    val toolRegistry: ToolRegistry get() = orchestrator.registry

    /** 上次同步给 Agent 的 MCP 工具名集合，用于判断工具表是否真的变了。 */
    private var lastMcpToolNames: Set<String> = emptySet()

    /** MCP Client 工具注册 / 状态变化回调（主线程）。工具表变化时同步给已创建的 Agent 并刷新检索索引。 */
    private fun onMcpClientChanged() {
        val names = mcpClientManager.registeredToolNames()
        if (names != lastMcpToolNames) {
            lastMcpToolNames = names
            agents.values.forEach { agent ->
                runCatching { orchestrator.refreshSystemPrompt(agent, syncTools = true) }
            }
            viewModelScope.launch {
                runCatching { withContext(Dispatchers.IO) { orchestrator.warmUpToolIndex() } }
            }
        }
        orchestrationRevision++
        toolRetrievalRevision++
    }

    init {
        // 后台预热工具向量索引：不阻塞首屏与首条消息；未配置嵌入模型时立即跳过（每轮回退关键词）。
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { orchestrator.warmUpToolIndex() } }
        }
        // MCP Client：启动时异步同步一次外部 server（仅启用项会连接）。
        runCatching { mcpClientManager.sync(settings.mcp) }
        // 外部 MCP Server：按已保存的访问档位恢复监听（默认 off 不监听）。
        runCatching { McpServerRuntime.updateSettings(settings) }
    }

    override fun onCleared() {
        AgentRunControl.unbind()
        ConversationRunState.clear()
        runCatching { shizukuObserver?.close() }
        shizukuObserver = null
        BuiltinBrowser.driver = null
        BuiltinBrowser.driverResolver = null
        BuiltinTerminal.driver = null
        BuiltinTerminal.driverResolver = null
        BuiltinTerminal.linuxDriver = null
        BuiltinTerminal.linuxDriverResolver = null
        com.pencilcore.vapor.android.ShellPolicy.whitelistProvider = { emptyList() }
        runCatching { cdpRuntime.close() }
        runCatching { workspaceStore.close() }
        runCatching { voice.shutdown() }
        super.onCleared()
    }

    /**
     * 退到后台：当前没有 AI 任务在跑时，连当前标签的浏览器 WebView 与终端 WebView 一起释放
     * （后台运行中的会话由 [workspaceStore] 的 pinned 保护，不打断自动化）；同时释放常驻的语音识别 / 合成引擎。
     * 回到前台由 [onAppForeground] 按需重建，浏览器按 URL 重载、终端重开 shell。
     */
    fun onAppBackground() {
        runCatching { workspaceStore.trimMemory(aggressive = !isRunning) }
        runCatching { voice.releaseForBackground() }
    }

    /** 回到前台：把后台被回收掉的当前标签 WebView / 终端 shell 按需恢复。 */
    fun onAppForeground() {
        runCatching { workspaceStore.restoreActive() }
        // 语音唤醒：开关开着但服务没在跑（进程被回收 / 系统清理过）时，回到前台静默拉起一次（前台启动才被系统允许）。
        restoreWakeOnForeground()
        // 计划任务：到点了却没送达（闹钟被系统压掉 / 进程被杀）的场次，回到前台立刻补跑。
        runCatching { PlannedTaskScheduler.catchUpMissed(getApplication()) }
        // ZONOS3-Mini：退后台如果被回收（内存吃紧 / 超时重置），回前台在后台悄悄把 899 MB 权重重新预热好，
        // 免得第一次试听 / 朗读又要现场等几十秒。已经是热的会直接复用。
        runCatching { voice.prewarmTts(settings.voice) }
    }

    /** 系统内存吃紧回调：等级达到 MODERATE 时连当前标签的 WebView 也一起回收，回到前台按 URL 重载；同时释放语音引擎。 */
    fun onTrimMemoryLevel(level: Int) {
        runCatching { workspaceStore.trimMemory(aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            runCatching { voice.releaseForBackground(aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) }
        }
    }

    /** 离线语音设置（自动朗读 / 语速 / 音色）：不随运行中的「禁止修改设置」限制，随时可调。 */
    fun updateVoiceSettings(next: VoiceSettings) {
        persistSettings(settings.copy(voice = next.normalized()))
    }

    /** 聊天里点朗读：同一段正在读就停，否则朗读；模型未下载时由 [voice] 给出「去下载」反馈。 */
    fun toggleSpeak(text: String) {
        voice.toggleSpeak(text, settings.voice)
    }

    private val agents = mutableMapOf<String, Agent>()
    private var nextItemId = 1L
    private var nextConversationSeq = 1

    /** 每轮对话里已经展示过的思考文本，用于把模型在工具循环中复述/累积的推理去重。 */
    private val turnReasoning = mutableMapOf<String, MutableList<String>>()

    fun updateAppearance(next: AppearanceSettings) {
        val normalized = next.normalized()
        appearanceStore.save(normalized)
        appearance = normalized
    }

    fun updateHaptic(next: HapticFeedbackSettings) {
        hapticStore.save(next)
        haptic = next
    }

    fun updateLogoToy(next: LogoToySettings) {
        val normalized = next.clamped()
        logoToy = normalized
        logoToyStore.save(normalized)
    }

    fun reportPage(page: String) {
        if (activePage == page) return
        activePage = page
        // 停在对话页时提问 / 确认直接显示在界面里，收回通知；切到设置等其它页面时改由通知提醒。
        runCatching { syncPermissionNotification() }
    }

    internal fun navigateSelf(target: String, section: String? = null) {
        navigation = VaporNavigation(++navigationSeq, target, section)
    }

    fun consumeNavigation(id: Long? = null) {
        if (id == null || navigation?.id == id) navigation = null
    }

    /**
     * 保存设置并同步到模型 / 工具注册表。
     * 不再因为后台有任务在运行就丢弃修改：模型能力（如「视觉」）、上下文长度、服务商配置与当前模型
     * 都允许随时设置，改动经 [applyModelAndEffort] 立即同步给已创建的 Agent，从下一次请求起生效。
     */
    fun updateSettings(newSettings: VaporSettings) {
        persistSettings(newSettings)
    }

    // ---- 人格 ----

    /**
     * 人格选择器切换人格：空会话首屏改「待选人格」（只作用于本次新建页）；
     * 已建会话则把当前会话改绑到该人格（空串 = 默认人格），下一轮开跑时刷新系统提示词。
     * 已建会话里改绑不影响新建页默认（新建页取「上次新建会话的配置」）。
     */
    fun applyPersonaSelection(personaId: String) {
        val clean = personaId.takeIf { id -> allPersonas.any { it.id == id } }.orEmpty()
        if (currentConversationId.isEmpty()) {
            setPendingPersona(clean)
            return
        }
        val conv = conversations.firstOrNull { it.id == currentConversationId } ?: return
        val target = clean.ifEmpty { null }
        if (conv.personaId == target) return
        mutateConversation(conv.id) { it.copy(personaId = target) }
        flushPersist(conv.id)
        orchestrationRevision++
    }

    // ---- 对话模式（聊天 / 任务）与各模式独立记住的工具 / 联网搜索 / 虚拟屏开关 ----

    /** 指定会话（"" 表示空会话首屏）是否为聊天模式（false = 任务模式）。 */
    fun chatOnlyForConversation(convId: String): Boolean {
        if (convId.isEmpty()) return pendingChatOnly
        return conversations.firstOrNull { it.id == convId }?.chatOnly == true
    }

    /** 当前会话 / 空会话首屏是否为聊天模式。 */
    val activeChatOnly: Boolean
        get() = chatOnlyForConversation(currentConversationId)

    /** 模式开关快照变更计数：快照存在 SharedPreferences 里本身不可观察，自增它驱动界面重读 [activeToolsEnabled]。 */
    private var modeMemoryRevision by mutableStateOf(0)

    /**
     * 本次设置写入应该记到哪个模式的开关快照：默认跟随当前会话模式（activeChatOnly），
     * 只有「按目标模式恢复快照」这种主动写入会临时指定（见 [restoreModeSwitches]）。
     * 不能总是用 activeChatOnly 推断：小帮手切到空会话后才恢复目标模式，此刻 activeChatOnly 还是新建页待选模式。
     */
    private var modeMemoryWriteTarget: Boolean? = null

    private fun modeSwitchKey(chatOnly: Boolean): String =
        KEY_MODE_SWITCH_MEMORY_PREFIX + if (chatOnly) "chat" else "task"

    /** 某模式记住的开关快照；还没存过时联网开关 / 屏幕倾向沿用当前实时设置，工具能力默认开启。 */
    private fun modeSwitchMemory(chatOnly: Boolean): ModeSwitchMemory =
        ModeSwitchMemory.decode(sessionPrefs.getString(modeSwitchKey(chatOnly), null))
            ?: ModeSwitchMemory(
                toolsEnabled = true,
                webSearchEnabled = activeWebEnabled,
                screenTendency = settings.activeScreenTendency,
            )

    private fun storeModeSwitchMemory(chatOnly: Boolean, memory: ModeSwitchMemory) {
        val encoded = memory.encode()
        if (sessionPrefs.getString(modeSwitchKey(chatOnly), null) == encoded) return
        sessionPrefs.edit().putString(modeSwitchKey(chatOnly), encoded).apply()
        modeMemoryRevision++
    }

    /** 某模式下「工具能力」是否开启（每种模式各自记住；聊天模式开启时只下发「聊天模式工具」里选中的工具）。 */
    fun toolsEnabledInMode(chatOnly: Boolean): Boolean = modeSwitchMemory(chatOnly).toolsEnabled

    /** 当前会话 / 空会话首屏的「工具能力」是否开启（按当前模式各自的记忆）。 */
    val activeToolsEnabled: Boolean
        get() {
            modeMemoryRevision
            return toolsEnabledInMode(activeChatOnly)
        }

    /** 工具能力开关：只改当前模式的「工具能力」并记进该模式的快照，不切换对话模式。 */
    fun applyToolsEnabled(enabled: Boolean) {
        val chatOnly = activeChatOnly
        if (toolsEnabledInMode(chatOnly) == enabled) return
        storeModeSwitchMemory(chatOnly, modeSwitchMemory(chatOnly).copy(toolsEnabled = enabled))
        // 同模式的会话一起刷新工具表与系统提示（聊天模式按「聊天模式工具」清单下发）。
        agents.forEach { (id, agent) ->
            if (chatOnlyForConversation(id) == chatOnly) {
                runCatching { orchestrator.setChatOnly(agent, chatOnly) }
            }
        }
        orchestrationRevision++
    }

    /**
     * 对话模式开关：聊天 ↔ 任务。切换前记下旧模式的开关快照，切过去后恢复目标模式自己的快照。
     * 对话创建后也可从右上角菜单随时切换：改写会话的 chatOnly 并立即把系统提示词 / 工具表换成目标模式的版本，
     * 落盘检查点里保存的也是切换后的提示词；下一轮开跑即按新模式生效。
     */
    fun applyChatMode(chatOnly: Boolean) {
        val previousChatOnly = activeChatOnly
        val modeChanged = previousChatOnly != chatOnly
        if (modeChanged) {
            // 离开旧模式前，把实时联网开关 / 屏幕倾向连同工具能力一起记到旧模式名下。
            storeModeSwitchMemory(
                previousChatOnly,
                modeSwitchMemory(previousChatOnly).copy(
                    webSearchEnabled = activeWebEnabled,
                    screenTendency = settings.activeScreenTendency,
                ),
            )
        }
        // 只有新建页切模式才改待选模式；已建会话里切模式只改写该会话自己的 chatOnly，
        // 不改写新建页默认（新建页取「上次新建会话的配置」）。
        if (currentConversationId.isEmpty()) updatePendingChatOnly(chatOnly)
        val convId = currentConversationId
        var conversationSwitched = false
        if (convId.isNotEmpty()) {
            val conv = conversations.firstOrNull { it.id == convId }
            if (conv != null && conv.chatOnly != chatOnly) {
                mutateConversation(conv.id) { it.copy(chatOnly = chatOnly) }
                val liveAgent = agents[conv.id]
                if (liveAgent != null) {
                    runCatching { orchestrator.setChatOnly(liveAgent, chatOnly) }
                } else {
                    // 重启后刚打开的会话还没建 Agent：先改写恢复转录里的系统提示词，下一轮建 Agent 时直接沿用。
                    refreshRestoredTranscriptSystemPrompt(conv.id, chatOnly)
                }
                conversationSwitched = true
            }
        }
        // 先恢复目标模式的开关快照（联网 / 屏幕指引会再次刷新系统提示），再落盘检查点与上下文统计。
        if (modeChanged) restoreModeSwitches(chatOnly)
        if (conversationSwitched) {
            flushPersist(convId)
            refreshContextStats()
            orchestrationRevision++
        }
    }

    /**
     * 把「已恢复转录、但还没建 Agent」的会话首条系统提示词同步成目标模式的版本。
     * 与对活 Agent 的 setChatOnly 做法一致：只改写首条系统消息正文；工具声明差异留给下一轮
     * declareToolChanges 以增量系统消息补齐，避免破坏历史里已有的工具增删记录。
     */
    private fun refreshRestoredTranscriptSystemPrompt(convId: String, chatOnly: Boolean) {
        val history = restoredTranscripts[convId] ?: return
        val first = history.firstOrNull() as? SystemMessage ?: return
        val persona = personaForConversation(convId)
        val desired = orchestrator.previewSystemPrompt(
            personaPrompt = personaPromptOf(persona, convId),
            chatOnly = chatOnly,
            projectPrompt = projectPromptOf(convId),
        )
        if (first.content == desired) return
        restoredTranscripts[convId] = listOf(first.copy(content = desired)) + history.drop(1)
    }

    /** 切换到别的会话后如果对话模式变了（比如从任务会话切到聊天会话），同样按模式记忆存取开关。 */
    private fun syncModeSwitchesAfterConversationSwitch(previousChatOnly: Boolean) {
        val nextChatOnly = activeChatOnly
        if (previousChatOnly == nextChatOnly) return
        storeModeSwitchMemory(
            previousChatOnly,
            modeSwitchMemory(previousChatOnly).copy(
                webSearchEnabled = activeWebEnabled,
                screenTendency = settings.activeScreenTendency,
            ),
        )
        restoreModeSwitches(nextChatOnly)
    }

    /** 把目标模式上次记住的联网开关 / 屏幕倾向恢复到实时设置；没存过快照时保持当前值不变。 */
    private fun restoreModeSwitches(chatOnly: Boolean) {
        val stored = ModeSwitchMemory.decode(sessionPrefs.getString(modeSwitchKey(chatOnly), null)) ?: return
        if (activeWebEnabled == stored.webSearchEnabled && settings.activeScreenTendency == stored.screenTendency) return
        // 这次设置写入是「恢复到目标模式的快照」：记回目标模式自己的键，不能按 activeChatOnly 推断。
        modeMemoryWriteTarget = chatOnly
        try {
            updateSettings(
                settings.copy(
                    webSearch = settings.webSearch.copy(enabled = stored.webSearchEnabled),
                    browser = settings.browser.copy(enabled = stored.webSearchEnabled),
                    screenTendency = stored.screenTendency.persisted,
                ),
            )
        } finally {
            modeMemoryWriteTarget = null
        }
    }

    /** 新建页切换「任务 / 聊天」胶囊：只改本次新建页的待选模式（发送建会话时才写入「上次新建会话的配置」）。 */
    fun updatePendingChatOnly(chatOnly: Boolean) {
        if (pendingChatOnly == chatOnly) return
        // 在新建页主动切换模式：收起沿用原会话的提示，这次选择只作用于本次新建页。
        if (currentConversationId.isEmpty()) clearNewChatCarryOnUserEdit()
        pendingChatOnly = chatOnly
        orchestrationRevision++
    }

    // ---- 联网倾向 / 前台实现 / 逐项开关 ----

    val activeNetworkTendency: NetworkTendency
        get() = settings.activeNetworkTendency

    val activeScreenTendency: ScreenTendency
        get() = settings.activeScreenTendency

    /** 统一后的「网络搜索」总开关：联网搜索与内置浏览器两组工具同开同关，任一关闭即视为离线；独立于「工具能力」开关。 */
    val activeWebEnabled: Boolean
        get() = settings.webSearch.enabled && settings.browser.enabled

    /** 网络搜索总开关：同时写入「联网搜索」与「内置浏览器」两个分组总闸，新建页只留一个入口；不受「工具能力」开关限制。 */
    fun applyWebEnabled(enabled: Boolean) {
        if (settings.webSearch.enabled == enabled && settings.browser.enabled == enabled) return
        updateSettings(
            settings.copy(
                webSearch = settings.webSearch.copy(enabled = enabled),
                browser = settings.browser.copy(enabled = enabled),
            ),
        )
    }

    /** 联网倾向：同步写入联网方式优先级；工具层效果（倾向入口常驻 / 另一入口按需，「仅」停用另一组）由 persistSettings 投影，立即生效。 */
    fun applyNetworkTendency(tendency: NetworkTendency) {
        val updated = settings.copy(
            networkTendency = tendency.persisted,
            webSearch = settings.webSearch.copy(
                prefer = when (tendency) {
                    NetworkTendency.BROWSER, NetworkTendency.BROWSER_ONLY -> "browser"
                    NetworkTendency.WEB_SEARCH, NetworkTendency.WEB_SEARCH_ONLY -> "web_search"
                    NetworkTendency.AUTO -> settings.webSearch.prefer
                },
            ),
        )
        updateSettings(updated)
    }

    fun applyScreenTendency(tendency: ScreenTendency) {
        updateSettings(settings.copy(screenTendency = tendency.persisted))
    }

    /**
     * 虚拟屏能力开关：与「工具能力」窗口里「后台虚拟屏」是同一个开关（写进 toolEnabledOverrides）。
     * 关闭后不再下发 display 工具，屏幕指引与默认曝光改为前台主屏路线（foreground 提为常驻），
     * 新对话页左侧的「虚拟屏」入口也随之隐藏。
     */
    fun applyVirtualDisplayEnabled(enabled: Boolean) {
        if (isToolEnabled("display") == enabled) return
        setToolEnabled("display", enabled)
    }

    fun applyWebSearchEnabled(enabled: Boolean) {
        updateSettings(settings.copy(webSearch = settings.webSearch.copy(enabled = enabled)))
    }

    /** 内置浏览器总开关：关闭后模型不再下发 / 不能调用 `browser` 工具（工作台人工浏览器不受影响）。 */
    fun applyBrowserEnabled(enabled: Boolean) {
        updateSettings(settings.copy(browser = settings.browser.copy(enabled = enabled)))
    }

    /** 聊天模式「工具能力」开启时可用的非联网工具清单（编排 → 工具 → 工具清单每行的聊天模式开关）：按已注册工具名收敛并去重；联网工具不入清单。 */
    fun setChatModeTools(names: Collection<String>): List<String> {
        val known = toolInfos().filter { it.group != GROUP_WEB && it.group != GROUP_BROWSER }.map { it.name }.toSet()
        val cleaned = names.map { it.trim() }.filter { it in known }.distinct()
        if (cleaned != settings.chatModeTools) {
            updateSettings(settings.copy(chatModeTools = cleaned))
        }
        return cleaned
    }

    /** 在「聊天模式工具」里勾选 / 取消一个工具。 */
    fun toggleChatModeTool(name: String, enabled: Boolean) {
        val current = settings.chatModeTools
        setChatModeTools(if (enabled) current + name else current - name)
    }

    fun applyKnowledgeEnabled(enabled: Boolean) {
        updateSettings(settings.copy(knowledge = settings.knowledge.copy(enabled = enabled)))
    }

    /** 记忆总开关：关闭后不把 memory.md 拼进对话、不注册 memory_* 工具（memory.md 内容保留）。 */
    fun applyMemoryEnabled(enabled: Boolean) {
        updateSettings(settings.copy(memory = settings.memory.copy(enabled = enabled)))
    }

    fun applyAutomationEnabled(enabled: Boolean) {
        updateSettings(settings.copy(automation = settings.automation.copy(enabled = enabled)))
    }

    /** 经验库 · 用户手动勾选 / 取消一条经验卡参与每轮注入（仅用户界面调用；injectIds 不在模型可改的设置注册表里）。 */
    fun setExperienceInjected(id: String, injected: Boolean) {
        val clean = id.trim()
        if (clean.isEmpty()) return
        val current = settings.automation.injectIds
        val next = if (injected) {
            if (clean in current) current else (current + clean).take(AutomationSettings.MAX_INJECT_CARDS)
        } else {
            current - clean
        }
        if (next == current) return
        updateSettings(settings.copy(automation = settings.automation.copy(injectIds = next)))
    }

    /** 经验库 · 取消全部手动注入。 */
    fun clearExperienceInjection() {
        if (settings.automation.injectIds.isEmpty()) return
        updateSettings(settings.copy(automation = settings.automation.copy(injectIds = emptyList())))
    }

    /** 保存设置并同步到模型 / 工具注册表；工具调用期间（isRunning=true）也允许修改。 */
    private fun persistSettings(newSettings: VaporSettings): VaporSettings {
        val base = newSettings.normalized()
        // 外部 MCP 服务开启时自动生成 64 位 hex token（只保存到本机设置，不进日志；可在 MCP 页重置）。
        val normalized = if (!base.mcp.security.isOff && base.mcp.token.isBlank()) {
            base.copy(mcp = base.mcp.copy(token = McpServerRuntime.generateToken()))
        } else {
            base
        }
        val previous = settings
        // 外部 MCP Server：按访问档位 / 端口 / 监听范围 / token 启停或重启（off 即停服）。
        runCatching { McpServerRuntime.updateSettings(normalized) }
        val speedChanged = normalized.speedMode != previous.speedMode
        // 联网倾向变化（含有效倾向变化：首选方向的联网开关被关 / 打开时自动在倾向与自动之间切换）：
        // 要调整联网工具的默认曝光（倾向入口常驻 / 另一入口按需），「仅」还要在注册表停用另一组工具。
        val networkTendencyChanged = normalized.networkTendency != previous.networkTendency ||
            effectiveNetworkTendency(normalized) != effectiveNetworkTendency(previous)
        // 联网方式优先级 / 联网搜索开关 / 内置浏览器总开关会改写系统提示里的联网指引（web_search 与 builtin_browser 两段），需立即同步给已创建的 Agent。
        val webGuidanceChanged = normalized.webSearch.prefer != previous.webSearch.prefer ||
            normalized.webSearch.enabled != previous.webSearch.enabled ||
            normalized.browser.enabled != previous.browser.enabled ||
            networkTendencyChanged
        // 屏幕倾向变化、或虚拟屏能力（display 工具开关）变化，都会改写手机操作指引与屏幕工具的默认曝光。
        val deviceGuidanceChanged = normalized.screenTendency != previous.screenTendency ||
            normalized.virtualDisplayEnabled() != previous.virtualDisplayEnabled()
        store.save(normalized)
        settings = normalized
        // 模型选中项变了（设置页 / Vapor 自控工具等非 selectModel 入口改的）：当前会话的模型绑定跟着改到新选中项，
        // 让「每会话各自用自己选过的模型」在这些入口也生效。在会话内通过 selectModel 切模型时绑定已先写好，结果一致。
        if (currentConversationId.isNotEmpty() &&
            (normalized.selectedProviderId != previous.selectedProviderId || normalized.selectedModelId != previous.selectedModelId)
        ) {
            val profile = normalized.activeProvider
            val model = normalized.activeModel
            if (profile != null && model != null) {
                bindConversationModel(currentConversationId, profile.id, model.modelId)
            } else {
                clearConversationModel(currentConversationId)
            }
        }
        // 模式开关记忆：联网开关 / 屏幕倾向变化时记进当前模式的快照；切换模式恢复快照时写入的正是该模式快照的值，重复写入无副作用。
        if (normalized.webSearch.enabled != previous.webSearch.enabled ||
            normalized.browser.enabled != previous.browser.enabled ||
            normalized.screenTendency != previous.screenTendency
        ) {
            val mode = modeMemoryWriteTarget ?: activeChatOnly
            storeModeSwitchMemory(
                mode,
                modeSwitchMemory(mode).copy(
                    webSearchEnabled = normalized.webSearch.enabled && normalized.browser.enabled,
                    screenTendency = normalized.activeScreenTendency,
                ),
            )
        }
        // 回收站保留天数改了：立即清掉已经超过新期限的会话 / 闪记。
        if (normalized.memory.trashRetentionDays != previous.memory.trashRetentionDays) {
            runCatching { purgeExpiredConversationTrash() }
            viewModelScope.launch {
                runCatching { FlashBank.purgeExpiredTrashNow() }
            }
        }
        // 工作台内置浏览器的 UA / 默认大小：实时同步到已打开的浏览器 WebView。
        if (normalized.browser != previous.browser) {
            runCatching { workspaceStore.updateBrowserSettings(normalized.browser) }
        }
        // 通知设置改了（总开关 / 权限请求提醒）：仍挂起的请求立即按新设置补发或收回通知。
        if (normalized.notification != previous.notification) {
            runCatching { syncPermissionNotification() }
        }
        // 悬浮球总开关：设置页里的「悬浮球」开关立即生效（关掉后立刻收起当前显示的球 / 胶囊）。
        runCatching { ForegroundBallHost.setEnabled(normalized.floatingBallEnabled) }
        // 省电策略「前台屏时恒亮屏」：开关变化立即同步（关掉立刻释放常亮锁；开启且前台操作进行中立刻持有）。
        runCatching { ForegroundScreenAwakeHost.setKeepScreenOnForeground(normalized.powerSave.keepScreenOnForeground) }
        syncSpeedMode(normalized)
        syncPrivacy(normalized)
        applyModelAndEffort()
        // 联网搜索 / 内置浏览器总开关同步到工具注册表（先更新注册表，再刷新系统提示与运行时工具表）。
        val toolsEnabledChanged = normalized.webSearch.enabled != previous.webSearch.enabled
        val browserToolsChanged = normalized.browser.enabled != previous.browser.enabled
        val memoryChanged = normalized.memory.enabled != previous.memory.enabled
        val knowledgeChanged = normalized.knowledge.enabled != previous.knowledge.enabled
        val automationChanged = normalized.automation.enabled != previous.automation.enabled
        val chatToolsChanged = normalized.chatModeTools != previous.chatModeTools
        val mcpChanged = normalized.mcp != previous.mcp
        projectToolEnablement(normalized)
        // 屏幕倾向变化：同步 display / foreground 的常驻 / 按需归属（前台倾向时把 foreground 提为常驻、display 降为按需）。
        projectScreenToolExposure(normalized, deviceGuidanceChanged)
        // 联网倾向变化：同步 web_search / web_fetch / browser 的常驻 / 按需归属（倾向入口常驻、另一入口按需；「仅」的另一组已在 projectToolEnablement 停用）。
        projectNetworkToolExposure(normalized, networkTendencyChanged)
        if (mcpChanged || normalized.mcp.enabled != previous.mcp.enabled) {
            orchestrator.registry.setGroupEnabled(MCP_TOOL_GROUP, normalized.mcp.enabled)
            runCatching { mcpClientManager.sync(normalized.mcp) }
        }
        val retrieval = normalized.toolRetrieval
        val wasRetrievalEnabled = orchestrator.enableToolRetrieval
        orchestrator.enableToolRetrieval = retrieval.enabled
        orchestrator.toolRetrievalTopK = retrieval.topK
        orchestrator.toolRetrievalMinScore = retrieval.minScore
        when {
            wasRetrievalEnabled && !retrieval.enabled -> orchestrator.clearAutoRetrievedTools()
            !wasRetrievalEnabled && retrieval.enabled -> orchestrator.clearAllToolActivations()
        }
        val retrievalModeChanged = wasRetrievalEnabled != retrieval.enabled
        // 语音策略会改写系统提示分段（voice_policy），同样要立即同步给已有 Agent。
        val policyTextChanged = normalized.voice != previous.voice
        if (speedChanged || webGuidanceChanged || deviceGuidanceChanged || toolsEnabledChanged || browserToolsChanged || memoryChanged || knowledgeChanged || automationChanged || chatToolsChanged || mcpChanged || retrievalModeChanged || policyTextChanged) {
            // 系统提示 / 运行时工具表随设置变化：在注册表更新之后同步给所有已创建的 Agent，
            // 不只改提示文本，也把 state.tools 一起对齐（之前 syncTools=false 会留下旧工具表直到下一轮）。
            val syncTools = toolsEnabledChanged || browserToolsChanged || memoryChanged || knowledgeChanged || automationChanged || chatToolsChanged || mcpChanged || retrievalModeChanged || deviceGuidanceChanged || networkTendencyChanged
            agents.values.forEach { agent ->
                runCatching { orchestrator.refreshSystemPrompt(agent, syncTools = syncTools) }
            }
        }
        orchestrationRevision++
        toolRetrievalRevision++
        return normalized
    }

    /** 「Vapor 自身控制」工具的设置写入入口：不受界面「运行中禁止修改」限制。 */
    internal fun applySelfSettings(transform: (VaporSettings) -> VaporSettings): VaporSettings =
        persistSettings(transform(settings))

    /** 「Vapor 自身控制」工具：系统小帮手设置（独立 SharedPreferences，与设置页同一份；Compose 状态供设置页同步刷新）。 */
    var systemHelperSettings by mutableStateOf(SystemHelperStore(application).load())
        private set

    internal fun applySystemHelperAutoListen(enabled: Boolean): SystemHelperSettings {
        val next = systemHelperSettings.copy(autoListen = enabled)
        SystemHelperStore(appContext).save(next)
        systemHelperSettings = next
        return next
    }

    internal fun applySystemHelperPreferForeground(enabled: Boolean): SystemHelperSettings {
        val next = systemHelperSettings.copy(preferForeground = enabled)
        SystemHelperStore(appContext).save(next)
        systemHelperSettings = next
        // 已创建的小帮手会话同步刷新系统提示（下次小帮手会话本来就会按新值生成）。
        agents.forEach { (convId, agent) ->
            if (isSystemHelperConversation(convId)) {
                runCatching { orchestrator.refreshSystemPrompt(agent, syncTools = false, promptOverrides = helperPromptOverrides()) }
            }
        }
        return next
    }

    /** 「Vapor 自身控制」工具：语音唤醒开关。返回 null 表示已开启，否则返回不能开启的原因（缺权限 / 电池优化）。 */
    internal fun enableWakeFromTool(): String? {
        if (wakeEnabled) return null
        if (wakeMissingPermissions().isNotEmpty()) {
            return "语音唤醒缺少麦克风或通知权限，请到「设置 → 系统小帮手 → 语音唤醒」页手动打开开关并授权"
        }
        if (!WakeRuntime.batteryUnrestricted(appContext)) {
            return "语音唤醒需要先关闭电池优化，请到「设置 → 系统小帮手 → 语音唤醒」页手动打开开关并按提示允许"
        }
        onWakeSwitch(true)
        return null
    }

    /** 当前 Linux 工具环境镜像 id（vapor_get_state 展示）。 */
    internal fun currentLinuxMirrorId(): String =
        LinuxSandboxController.get(appContext).state.value.selectedMirrorId
            ?: LinuxSandboxSpec.MIRRORS.first().id

    /** 「Vapor 自身控制」工具：Linux 工具环境镜像源切换；环境安装 / 运行中或镜像未知时返回 false。 */
    internal fun selectLinuxMirrorFromTool(mirrorId: String): Boolean {
        val controller = LinuxSandboxController.get(appContext)
        if (controller.state.value.running) return false
        if (LinuxSandboxSpec.mirrorById(mirrorId) == null) return false
        controller.selectMirror(mirrorId)
        return true
    }

    /** 设置页「测试搜索」：用表单里的配置试搜一次，不走 enabled 开关。 */
    suspend fun testWebSearchConnection(config: WebSearchConfig): WebSearchResponse =
        webTools.testConnection(config)

    /**
     * 当前选中模型 / 思考强度变化后，同步到所有已创建的 Agent。
     * 每个会话用自己绑定的模型（没有绑定 / 绑定失效的退回全局选中模型）；思考强度仍全局统一。
     */
    private fun applyModelAndEffort() {
        val level = effectiveThinkingLevel(settings)
        // 视觉能力必须跟着「当前会话」的模型走：之前只在设置持久化时同步，左下角胶囊 selectModel 切到文本模型后标志会停留在旧值，
        // 导致文本模型仍被当作视觉模型（截图不被拦截、提示词也不说它看不到图）。
        val currentModel = modelForConversation(currentConversationId)
        val seesBefore = VisionCapability.currentModelSeesImages
        val seesNow = "image" in currentModel.input
        VisionCapability.currentModelSeesImages = seesNow
        // 身份段里带「当前模型」说明：某个会话的模型变了（即使同为文本或同为视觉模型）也要刷新系统的提示。
        var anyModelChanged = false
        agents.forEach { (convId, agent) ->
            val model = modelForConversation(convId)
            val old = agent.state?.model
            if (old == null || old != model) anyModelChanged = true
            agent.state?.model = model
            agent.state?.thinkingLevel = level
        }
        if (seesBefore != seesNow || anyModelChanged) {
            agents.values.forEach { agent ->
                runCatching { orchestrator.refreshSystemPrompt(agent, syncTools = false) }
            }
        }
    }

    /** 编排页状态变更计数：切换工具开关等操作后自增，驱动 Compose 重新读取快照。 */
    var orchestrationRevision by mutableStateOf(0)
        private set

    /** 一次性设置页跳转请求：快捷菜单的「更多」指向对应设置页。 */
    var requestedSettingsSection by mutableStateOf<Int?>(null)
        private set

    fun requestSettingsSection(depth: Int) {
        requestedSettingsSection = depth
    }

    fun consumeRequestedSettingsSection(): Int? {
        val depth = requestedSettingsSection
        requestedSettingsSection = null
        return depth
    }

    /**
     * 编排页提示词页快照：真正参与拼装的分段、未参与的分段及原因、拼好的系统提示词，全部来自
     * 编排器同一份解析结果（[com.pencilcore.vapor.orchestrator.VaporOrchestrator.resolveSystemPrompt]），
     * 保证「提示词分段」与「拼装预览」逐段一致。
     */
    fun promptSnapshot(): OrchestrationPromptSnapshot {
        val resolved = orchestrator.resolveSystemPrompt(
            personaPrompt = personaPromptOf(activePersona, currentConversationId),
            chatOnly = activeChatOnly,
            projectPrompt = projectPromptOf(currentConversationId),
        )
        return OrchestrationPromptSnapshot(
            sections = resolved.sections.map {
                OrchestrationPromptSection(
                    id = it.id,
                    priority = it.priority,
                    title = it.title,
                    content = it.content,
                    requiresTools = it.requiresTools,
                )
            },
            skipped = resolved.skipped.map {
                OrchestrationSkippedSection(
                    id = it.id,
                    priority = it.priority,
                    title = it.title,
                    reason = it.reason,
                )
            },
            preview = resolved.text,
        )
    }

    /** 当前会话实际参与系统提示词拼装的分段（与「拼装预览」同源，按 priority 排序）。 */
    fun promptSections(): List<OrchestrationPromptSection> = promptSnapshot().sections

    /** 实际发送给模型的系统提示词：按当前模式与已启用工具集合拼装，与真实请求保持一致（不随本轮召回抖动）。 */
    fun promptPreview(): String = promptSnapshot().preview

    /**
     * 新建页聊天框下方展示的首条消息 token 估算：按真实首轮请求口径——系统提示词 + 随请求下发的工具声明
     * （含 tool_search / subagent 等元工具），由 [VaporOrchestrator.estimateFirstRequestTokens] 按请求体 JSON 形态估算。
     * 读版本号与 [promptSnapshot] 里的会话 / 模式 / 人格状态，让调用方随编排设置变化即时重算。
     */
    fun initialPromptTokens(): Int {
        orchestrationRevision
        skillsRevision
        toolRetrievalRevision
        modeMemoryRevision
        return orchestrator.estimateFirstRequestTokens(
            personaPrompt = personaPromptOf(activePersona, currentConversationId),
            chatOnly = activeChatOnly,
            projectPrompt = projectPromptOf(currentConversationId),
        ).total
    }

    /** 静态开销体检（编排快照页展示）：系统提示各段、常驻工具 schema、按需索引各占多少字符。 */
    fun promptBudgetReport(): PromptBudgetReport = orchestrator.promptBudgetReport(
        personaPrompt = personaPromptOf(activePersona, currentConversationId),
        chatOnly = activeChatOnly,
        // 与 promptSnapshot 保持一致：把项目指令段也算进静态体检（否则系统提示字符数 / 分段和拼装预览对不上）。
        projectPrompt = projectPromptOf(currentConversationId),
    )

    fun toolInfos(): List<OrchestrationToolInfo> =
        orchestrator.registry.all().map { reg ->
            OrchestrationToolInfo(
                name = reg.tool.name,
                group = reg.group,
                description = reg.tool.description,
                deferred = reg.exposure == ToolExposure.DEFERRED,
                sensitive = reg.sensitive,
                enabled = reg.enabled,
                tier = toolTiers[reg.tool.name] ?: PermissionTier.NORMAL,
            )
        }

    /** 某个工具当前是否启用（已叠加总开关与单工具覆盖）；读取 [orchestrationRevision] 让设置变化驱动界面刷新。 */
    fun isToolEnabled(name: String): Boolean {
        orchestrationRevision
        return orchestrator.registry.registration(name)?.enabled == true
    }

    // ---- 自动化 · 经验库（程序性记忆） ----

    /** 手动提炼的候选：会话里最近一次「用到工具」的任务回合。 */
    data class ExperienceCandidate(
        val conversationId: String,
        val conversationTitle: String,
        val turn: ExperienceTurnInput,
    )

    fun latestExperienceCandidate(): ExperienceCandidate? {
        for (conv in conversations.sortedByDescending { it.updatedAt }) {
            // 摘要态会话还没有内存消息：同步版本跳过它，需要全量扫描请用 findLatestExperienceCandidate()。
            if (!conv.itemsLoaded) continue
            latestExperienceCandidateFor(conv)?.let { return it }
        }
        return null
    }

    /** 挂起版：按最近更新时间逐个会话确保消息正文已懒加载，再找最近一次「用到工具」的任务回合。 */
    suspend fun findLatestExperienceCandidate(): ExperienceCandidate? {
        val ids = withContext(Dispatchers.Main) {
            conversations.sortedByDescending { it.updatedAt }.map { it.id }
        }
        for (id in ids) {
            val conv = awaitConversationLoaded(id) ?: continue
            if (!conv.itemsLoaded) continue
            latestExperienceCandidateFor(conv)?.let { return it }
        }
        return null
    }

    /** 指定会话里最近一次「用到工具」的任务回合。 */
    private fun latestExperienceCandidateFor(conv: Conversation): ExperienceCandidate? {
        val visible = conv.visibleItems()
        for (index in visible.indices.reversed()) {
            val item = visible[index]
            if (item.role != "assistant" || item.tools.isEmpty() || item.pending) continue
            val user = visible.subList(0, index).lastOrNull { it.role == "user" } ?: continue
            return ExperienceCandidate(
                conversationId = conv.id,
                conversationTitle = conv.title,
                turn = ExperienceTurnInput(
                    userText = user.prompt ?: user.text,
                    assistantText = item.text,
                    toolLines = experienceToolLines(item.tools),
                ),
            )
        }
        return null
    }

    /**
     * 主界面会话菜单「提炼为经验卡」：先弹统一确认框（明确告知会额外调用一次模型），
     * 确认后才提炼该会话最近一次用到工具的任务；没有可提炼的回合时只做轻提示。
     */
    fun requestExtractExperience(conversationId: String) {
        viewModelScope.launch {
            // 摘要态会话先懒加载消息正文，再判断有没有可提炼的任务回合。
            val conv = awaitConversationLoaded(conversationId) ?: return@launch
            val candidate = latestExperienceCandidateFor(conv)
            if (candidate == null) {
                showPrompt(
                    title = "这个会话还没有可提炼的任务",
                    message = "需要先在会话里完成一次用到工具的任务，才能提炼成经验卡。",
                    tone = VaporPromptTone.Info,
                    eyebrow = "自动化 · 经验卡",
                    confirmText = "知道了",
                )
                return@launch
            }
            val steps = candidate.turn.toolLines.size
            showPrompt(
                title = "把这个会话提炼为经验卡？",
                message = "将用替补模型（未指定则用当前模型）分析「${conv.title.ifBlank { "未命名对话" }}」里最近一次用到工具的任务，整理成「触发条件 → 步骤 → 坑 → 验证」经验卡。\n\n会额外调用一次模型，消耗 token。",
                tone = VaporPromptTone.Automation,
                eyebrow = "自动化 · 经验卡",
                badge = "最近任务 $steps 步工具调用",
                confirmText = "提炼为经验卡",
                dismissText = "取消",
                onConfirm = { extractConfirmedExperience(conv.id, conv.title, candidate.turn) },
            )
        }
    }

    /** 「自动化」板块的手动提炼：把最近一次用到工具的任务交给当前模型提炼经验卡（不受自动开关限制）。 */
    suspend fun extractLatestExperience(): ExperienceExtractOutcome {
        val candidate = findLatestExperienceCandidate() ?: return ExperienceExtractOutcome.NotUseful
        return ExperienceBank.extractManually(settings, candidate.conversationId, candidate.conversationTitle, candidate.turn)
    }

    /** 用户在 12 步提示里点「提炼为经验卡」后才真正调用模型；结果再通过统一提示框展示。 */
    private fun extractConfirmedExperience(
        conversationId: String,
        conversationTitle: String,
        turn: ExperienceTurnInput,
    ) {
        viewModelScope.launch {
            val snapshot = settings
            val outcome = withContext(Dispatchers.IO) {
                ExperienceBank.extractManually(snapshot, conversationId, conversationTitle, turn)
            }
            showExtractionOutcome(outcome)
        }
    }

    private fun experienceTurnOf(conv: Conversation, assistant: ChatItem): ExperienceTurnInput? {
        val visible = conv.visibleItems()
        val index = visible.indexOfFirst { it.id == assistant.id }
        if (index < 0) return null
        val user = visible.subList(0, index).lastOrNull { it.role == "user" } ?: return null
        return ExperienceTurnInput(
            userText = user.prompt ?: user.text,
            assistantText = assistant.text,
            toolLines = experienceToolLines(assistant.tools),
        )
    }

    private fun experienceToolLines(tools: List<ToolStep>): List<String> = tools.map { step ->
        val status = when (step.status) {
            ToolStatus.Success -> "成功"
            ToolStatus.Failed -> "失败"
            ToolStatus.Running -> "未完成"
        }
        buildString {
            append(step.toolName).append(" [").append(status).append("] ")
            if (step.argumentsSummary.isNotBlank()) append("参数:").append(step.argumentsSummary.take(140)).append(" ")
            step.resultSummary?.takeIf { it.isNotBlank() }?.let { append("→ ").append(it.take(180)) }
        }.trim()
    }

    // ---- 权限中心（普通 / 无障碍 / Shizuku / Root 四级统一管理） ----

    var permissionRevision by mutableStateOf(0)
        private set

    var rootChecking by mutableStateOf(false)
        private set

    /** 正在等待 Shizuku 授权弹窗结果（权限中心 Shizuku 行显示「授权中…」并禁用重复点击）。 */
    var shizukuRequesting by mutableStateOf(false)
        private set

    /** Shizuku 状态变化订阅句柄（onCleared 时注销）。 */
    private var shizukuObserver: AutoCloseable? = null

    init {
        // Shizuku 状态变化（授权结果 / 服务上线或断开）：刷新权限中心里 Shizuku 行的状态。
        shizukuObserver = ShizukuGateway.observe { requestCode ->
            if (requestCode == null || requestCode == ShizukuGateway.PERMISSION_REQUEST_CODE) {
                shizukuRequesting = false
            }
            permissionRevision++
        }
    }

    /** 最近一次无障碍健康检测结果（开启 / 连接 / 可见显示器）。 */
    var accessibilityHealth by mutableStateOf<AccessibilityHealth?>(null)
        private set

    /** 正在重启无障碍服务（按钮显示「重启中…」并禁用重复点击）。 */
    var accessibilityRestarting by mutableStateOf(false)
        private set

    /** 权限中心无障碍页顶部的一次性提示（检测 / 重启结果）。 */
    var accessibilityNotice by mutableStateOf<String?>(null)
        private set

    private var accessibilityDetecting = false

    /** 已有检测在跑时又收到新的检测请求（如手动刷新），本轮结束后立刻补测一次，不吞请求。 */
    private var accessibilityDetectPending = false

    /** 补测时是否需要弹出「检测结果」提示。 */
    private var accessibilityDetectAnnounce = false

    /** 手动刷新 / 进入无障碍页时的一次带反馈检测（徽标显示「检测中…」）；后台定时轮询不改它，避免闪烁。 */
    var accessibilityChecking by mutableStateOf(false)
        private set

    private var rootState: RootState = run {
        RootAccess.bind(application)
        RootAccess.cachedState()
    }

    fun permissionItems(): List<ManagedPermission> =
        permissionCenter.snapshot(RootAccess.cachedState(), accessibilityHealth)

    /**
     * 从系统设置 / 权限弹窗返回后刷新状态。
     * 若 Root 已授权但无障碍在重装后被系统清掉，这里顺带用 Root 自动写回。
     */
    fun refreshPermissions(announceAccessibility: Boolean = true) {
        permissionRevision++
        // 手动刷新 / 从系统设置返回时顺带重新做一次无障碍状态检测：旧逻辑只刷新普通权限，无障碍行一直显示旧结果。
        detectAccessibilityHealth(announce = announceAccessibility)
        viewModelScope.launch {
            if (RootAccess.cachedState() == RootState.GRANTED) {
                val restored = PermissionAutoRestore.restoreAccessibilityWithRoot(getApplication())
                if (restored) detectAccessibilityHealth(announce = announceAccessibility)
            }
            permissionRevision++
        }
    }

    // ---- 语音唤醒（设置 → 系统小帮手 · 语音唤醒卡片） ----

    private val wakeStore = WakeStore(application)

    /** 用户开关意图（持久化）；服务实际是否在听以 [wakeStatus] 为准。 */
    var wakeEnabled by mutableStateOf(wakeStore.load().enabled)
        private set

    /** 「仅充电时监听」：拔电释放麦克风，插电自动恢复监听（持久化）。 */
    var wakeChargeOnly by mutableStateOf(wakeStore.load().chargeOnly)
        private set

    /** 语音唤醒状态版本号：系统小帮手设置页停留期间每秒自增，驱动状态点 / 提示重算。 */
    var wakeRevision by mutableStateOf(0)
        private set

    /** 语音唤醒卡片下方的一次性提示（拒绝原因 / 启动失败 / 权限被收回）。 */
    var wakeNotice by mutableStateOf<String?>(null)
        private set

    /** 授权流程等用户操作：需要在系统小帮手设置页拉起系统「忽略电池优化」弹窗时自增。 */
    var wakeBatteryRequest by mutableStateOf(0)
        private set

    /** 已发出电池优化弹窗请求、等待用户在系统弹窗里选择。 */
    var wakeAwaitingBattery by mutableStateOf(false)
        private set

    /** 当前语音唤醒卡片的状态快照（权限 / 电池优化 / 模型 / 服务 / 是否正在听）。 */
    fun wakeStatus(): WakeStatus = WakeRuntime.snapshot(appContext, wakeEnabled, wakeChargeOnly)

    /** 「仅充电时监听」开关：只改持久化偏好，监听/释放由服务循环调用 [WakeRuntime.shouldListen] 自动生效。 */
    fun onWakeChargeOnlyChange(on: Boolean) {
        wakeStore.save(WakeSettings(enabled = wakeEnabled, chargeOnly = on))
        wakeChargeOnly = on
        wakeRevision++
    }

    /** 还缺哪些运行时权限：麦克风（必需）、通知（Android 13+，常驻监听通知）。 */
    fun wakeMissingPermissions(): List<String> = buildList {
        if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            add(Manifest.permission.RECORD_AUDIO)
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** 系统小帮手设置页打开开关：无权限时界面先申请，有权限时直接回调 [onWakePermissionResult]；关闭则立即停服务。 */
    fun onWakeSwitch(on: Boolean) {
        if (on) {
            wakeNotice = null
            wakeRevision++
            if (wakeMissingPermissions().isEmpty()) {
                onWakePermissionResult(true)
            }
        } else {
            wakeAwaitingBattery = false
            wakeStore.save(WakeSettings(enabled = false, chargeOnly = wakeChargeOnly))
            wakeEnabled = false
            wakeNotice = null
            WakeRuntime.stopService(appContext)
            wakeRevision++
        }
    }

    /** 麦克风 / 通知权限申请结果：都允许才继续下一步（电池优化），被拒则回弹并给出原因。 */
    fun onWakePermissionResult(granted: Boolean) {
        if (!granted) {
            failWakeEnable("未授予麦克风或通知权限，语音唤醒没有开启")
            return
        }
        // 权限齐了：下一步检查电池优化白名单
        if (WakeRuntime.batteryUnrestricted(appContext)) {
            completeWakeEnable()
        } else {
            wakeAwaitingBattery = true
            wakeBatteryRequest++
            wakeRevision++
        }
    }

    /** 系统「忽略电池优化」弹窗返回：已允许则下载模型并启动服务，否则回弹关闭。 */
    fun onWakeBatteryDialogReturned() {
        if (!wakeAwaitingBattery) return
        wakeAwaitingBattery = false
        if (WakeRuntime.batteryUnrestricted(appContext)) {
            completeWakeEnable()
        } else {
            failWakeEnable("未关闭电池优化，语音唤醒没有开启；请在弹窗里选「允许」")
        }
        wakeRevision++
    }

    /** 系统小帮手设置页停留期间每秒调用：同步状态；发现权限被收回 / 服务异常时自动收回开关。 */
    fun refreshWakeStatus() {
        wakeRevision++
        if (!wakeEnabled) return
        if (wakeAwaitingBattery) return
        val missing = wakeMissingPermissions()
        if (missing.isNotEmpty()) {
            // 权限在系统设置里被手动收回：自动把开关降回关闭，避免显示开着却监听不了
            wakeStore.save(WakeSettings(enabled = false, chargeOnly = wakeChargeOnly))
            wakeEnabled = false
            WakeRuntime.stopService(appContext)
            wakeNotice = if (missing.contains(Manifest.permission.RECORD_AUDIO)) {
                "麦克风权限已被收回，语音唤醒已自动关闭；请重新打开开关授权"
            } else {
                "通知权限已被收回，语音唤醒已自动关闭；请重新打开开关授权"
            }
            wakeRevision++
            return
        }
        if (!WakeRuntime.serviceRunning) {
            if (WakeRuntime.startFailures >= 2) {
                wakeStore.save(WakeSettings(enabled = false, chargeOnly = wakeChargeOnly))
                wakeEnabled = false
                wakeNotice = "语音唤醒启动失败：${WakeRuntime.lastError ?: "系统限制了前台服务"}"
                WakeRuntime.startFailures = 0
                wakeRevision++
                return
            }
            if (SystemClock.elapsedRealtime() - WakeRuntime.lastStartRequestAt >= 2_500L) {
                WakeRuntime.startService(appContext)
            }
        }
    }

    /** 开关成功打开：落盘意图 → 缺模型就下载（约 5.4 MB，魔搭直连）→ 拉起唤醒前台服务。 */
    private fun completeWakeEnable() {
        wakeStore.save(WakeSettings(enabled = true, chargeOnly = wakeChargeOnly))
        wakeEnabled = true
        wakeNotice = null
        wakeAwaitingBattery = false
        WakeRuntime.startFailures = 0
        WakeRuntime.lastError = null
        val manager = ResourceManager.get(appContext)
        val spec = VoiceModels.WAKE.toResourceSpec()
        if (!manager.isReady(spec)) {
            val status = manager.statusOf(spec)
            if (status !is ResourceStatus.Downloading && status !is ResourceStatus.Installing) manager.download(spec)
        }
        runCatching { studio.unl.vapor.wake.WakeKeywords.ensureFile(appContext) }
        WakeRuntime.startService(appContext)
        wakeRevision++
    }

    private fun failWakeEnable(reason: String) {
        wakeAwaitingBattery = false
        wakeNotice = reason
        wakeRevision++
    }

    /** 回到前台时恢复：开关开着、权限齐、但服务没跑 → 静默拉起一次。 */
    private fun restoreWakeOnForeground() {
        if (!wakeEnabled || wakeAwaitingBattery) return
        if (WakeRuntime.serviceRunning) return
        if (wakeMissingPermissions().isNotEmpty()) return
        if (SystemClock.elapsedRealtime() - WakeRuntime.lastStartRequestAt < 2_500L) return
        WakeRuntime.startService(appContext)
    }

    /** 一次无障碍状态检测对应的提示文案。 */
    private fun accessibilityHealthNotice(health: AccessibilityHealth): String = when {
        !health.enabled -> "检测结果：无障碍服务未开启"
        !health.connected -> "检测结果：系统已开启但服务未连接，可点「重启服务」修复"
        else -> "检测结果：服务已连接 · 可见显示器 ${health.visibleDisplayIds.joinToString(",").ifBlank { "无" }}（${health.windowCount} 个窗口）"
    }

    /**
     * 无障碍健康检测：刷新开启 / 连接状态与服务可见的显示器列表（权限中心无障碍页定时调用）。
     *
     * 旧实现的问题：无 try/finally（一旦 probe 抛异常，accessibilityDetecting 永远为 true，后续检测全部被吞、
     * 异常还会取消整个 viewModelScope）；每次轮询都新建 AccessibilityHealth 触发整页重组；
     * 检测进行中收到的新请求直接丢弃。
     */
    fun detectAccessibilityHealth(announce: Boolean = false) {
        if (accessibilityRestarting) return
        if (accessibilityDetecting) {
            accessibilityDetectPending = true
            if (announce) {
                accessibilityDetectAnnounce = true
                accessibilityChecking = true
            }
            return
        }
        accessibilityDetecting = true
        if (announce) {
            accessibilityChecking = true
            accessibilityNotice = "正在检测无障碍服务状态…"
            permissionRevision++
        }
        viewModelScope.launch {
            try {
                var announceNow = announce
                while (true) {
                    val app = getApplication<Application>()
                    val health = try {
                        AccessibilityDiagnostics.probe(app)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        null
                    }
                    if (!accessibilityRestarting) {
                        if (health == null) {
                            if (announceNow) {
                                accessibilityNotice = "检测失败：无法读取无障碍服务状态"
                                permissionRevision++
                            }
                        } else {
                            val changed = !health.sameStateAs(accessibilityHealth)
                            if (changed) accessibilityHealth = health
                            if (announceNow) {
                                accessibilityNotice = accessibilityHealthNotice(health)
                                permissionRevision++
                            } else if (changed) {
                                // 后台轮询只改真实变化的状态；若顶部还挂着旧的「检测结果」文案，一并同步成最新结果。
                                if (accessibilityNotice?.startsWith("检测结果：") == true) {
                                    accessibilityNotice = accessibilityHealthNotice(health)
                                }
                                permissionRevision++
                            }
                        }
                    }
                    if (!accessibilityDetectPending) break
                    accessibilityDetectPending = false
                    announceNow = accessibilityDetectAnnounce
                    accessibilityDetectAnnounce = false
                }
            } finally {
                accessibilityDetecting = false
                accessibilityDetectPending = false
                accessibilityDetectAnnounce = false
                accessibilityChecking = false
            }
        }
    }

    /** 权限中心「重启服务」：通过 Root 断开并重新写回无障碍服务，等待重连后刷新检测结果。 */
    fun restartAccessibility() {
        if (accessibilityRestarting) return
        accessibilityRestarting = true
        accessibilityNotice = "正在重启无障碍服务…"
        permissionRevision++
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                if (RootAccess.cachedState() != RootState.GRANTED) {
                    val checked = RootAccess.check()
                    rootState = checked
                    if (checked == RootState.GRANTED) FlashBank.onRootStateChanged()
                }
                val result: AccessibilityRestartResult = AccessibilityDiagnostics.restart(app)
                accessibilityHealth = result.health ?: AccessibilityDiagnostics.probe(app)
                accessibilityNotice = result.message
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                accessibilityNotice = "重启无障碍服务失败：${error.message ?: error.javaClass.simpleName}"
            } finally {
                accessibilityRestarting = false
                permissionRevision++
            }
        }
    }

    fun clearAccessibilityNotice() {
        accessibilityNotice = null
    }

    /** 触发一次 su 检测（可能弹出 Root 授权窗口）；拿到 Root 后自动恢复被重装清掉的无障碍服务。 */
    fun checkRoot() {
        if (rootChecking) return
        rootChecking = true
        permissionRevision++
        viewModelScope.launch {
            rootState = RootAccess.check()
            if (rootState == RootState.GRANTED) {
                val restored = PermissionAutoRestore.restoreAccessibilityWithRoot(getApplication())
                if (restored) detectAccessibilityHealth(announce = false)
                FlashBank.onRootStateChanged()
            }
            rootChecking = false
            permissionRevision++
        }
    }

    /**
     * 权限中心「Shizuku（虚拟屏备用通道）」行：
     * 未授权时弹出 Shizuku 授权弹窗（结果由 ShizukuGateway.observe 回调刷新）；
     * 其余状态（未运行 / 已授权）只重新检测状态。
     */
    fun checkShizuku() {
        if (shizukuRequesting) return
        val status = ShizukuGateway.status(getApplication())
        if (status is ShizukuGateway.Status.NoPermission && ShizukuGateway.requestPermission()) {
            shizukuRequesting = true
        }
        permissionRevision++
    }

    fun skillInfos(): List<OrchestrationSkillInfo> =
        orchestrator.skills.all().map {
            OrchestrationSkillInfo(
                name = it.name,
                description = it.description,
                allowedTools = it.allowedTools,
                bodyLength = it.body.length,
                source = it.source,
                enabled = it.enabled,
                files = if (it.source == Skill.SOURCE_USER) skillStore.resourceFiles(it.name) else emptyList(),
            )
        }

    /** 内置技能（按存储的禁用状态）+ 用户技能，作为编排层的初始技能目录。 */
    private fun initialSkills(): List<Skill> {
        val disabled = skillStore.disabledBuiltins()
        return BuiltinSkills.all().map { it.copy(enabled = it.name !in disabled) } + skillStore.userSkills()
    }

    /** 编排页列表变化后调用，让界面与提示词索引刷新。 */
    var skillsRevision by mutableIntStateOf(0)
        private set

    /** 聊天框里预选的技能名；发送时把正文注入本轮提示词，发完清空。 */
    var selectedSkills by mutableStateOf<List<String>>(emptyList())
        private set

    fun toggleSkillSelection(name: String) {
        val skill = orchestrator.skills.get(name) ?: return
        if (!skill.enabled) return
        selectedSkills = if (name in selectedSkills) selectedSkills - name else selectedSkills + name
    }

    fun clearSelectedSkills() {
        selectedSkills = emptyList()
    }

    /** 启用 / 禁用一个技能：内置与用户技能都只记开关（禁用不动 SKILL.md，重启后仍保持禁用）。 */
    fun setSkillEnabled(name: String, enabled: Boolean) {
        if (!orchestrator.skills.setEnabled(name, enabled)) return
        skillStore.setSkillEnabled(name, enabled)
        if (!enabled) selectedSkills = selectedSkills - name
        skillsRevision++
    }

    /**
     * 新建或覆盖一个用户技能；成功后刷新目录并返回实际技能名。编辑已有技能时保留它原来的启用状态。
     * [keywords] 为 null 时沿用已有技能的搜索关键词（编辑正文不会把别名弄丢）；新建时为空。
     */
    fun saveUserSkill(
        name: String,
        description: String,
        body: String,
        allowedTools: List<String>? = null,
        keywords: List<String>? = null,
    ): String? {
        val cleanName = skillStore.sanitize(name) ?: return null
        if (BuiltinSkills.all().any { it.name == cleanName }) return null
        val previous = orchestrator.skills.get(cleanName)
        val skill = Skill(
            name = cleanName,
            description = description.trim(),
            body = body.trim(),
            allowedTools = allowedTools?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() },
            source = Skill.SOURCE_USER,
            enabled = previous?.enabled ?: true,
            keywords = (keywords ?: previous?.keywords.orEmpty()).map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        )
        if (!skillStore.save(skill)) return null
        // 新建（或复用曾被删除的旧名字）时清掉遗留的禁用记录，确保新技能立即可用。
        if (previous == null) skillStore.setSkillEnabled(cleanName, true)
        orchestrator.skills.register(skill)
        skillsRevision++
        return cleanName
    }

    /** 导入一份 SKILL.md（front matter 可选）；解析失败返回 null。 */
    fun importSkillMarkdown(text: String, fallbackName: String = "imported-skill"): String? {
        if (text.isBlank()) return null
        val parsed = Skill.parseMarkdown(text, fallbackName = fallbackName, source = Skill.SOURCE_USER)
        if (parsed.body.isBlank()) return null
        return saveUserSkill(parsed.name, parsed.description, parsed.body, parsed.allowedTools, parsed.keywords.takeIf { it.isNotEmpty() })
    }

    /**
     * 从链接安装技能：支持 zip 包、单个 SKILL.md、GitHub 仓库 / 文件页（模型可在聊天里直接给链接）。
     * 下载在 IO 线程完成；返回的结果带实际来源与随包写入的资源数。
     */
    suspend fun installSkillFromUrl(rawUrl: String): SkillInstallResult {
        val fetched = SkillImport.fetch(rawUrl).getOrElse { e ->
            return SkillInstallResult(error = e.message ?: "下载失败")
        }
        return installSkillBytes(
            bytes = fetched.bytes,
            sourceUrl = fetched.url,
            fallbackName = SkillImport.fallbackNameOf(rawUrl),
        )
    }

    /**
     * 安装一份技能文件内容：
     * - zip：取最浅的 SKILL.md，把它所在目录下的其它文件作为附带资源写到技能目录；
     * - 文本：按 SKILL.md 解析（拒绝空内容与网页 HTML）。
     * 同名用户技能会被覆盖，与内置技能重名时拒绝。
     */
    fun installSkillBytes(
        bytes: ByteArray,
        sourceUrl: String? = null,
        fallbackName: String = "imported-skill",
    ): SkillInstallResult {
        if (SkillImport.isZip(bytes)) {
            val pkg = SkillImport.readZip(bytes) ?: return SkillInstallResult(error = "压缩包里没有找到 SKILL.md")
            if (pkg.markdown.isBlank()) return SkillInstallResult(error = "压缩包里的 SKILL.md 是空的")
            val parsed = Skill.parseMarkdown(pkg.markdown, fallbackName = fallbackName, source = Skill.SOURCE_USER)
            if (parsed.body.isBlank()) return SkillInstallResult(error = "压缩包里的 SKILL.md 没有可用的正文")
            val result = installParsedSkill(parsed, sourceUrl)
            if (!result.ok) return result
            val count = if (pkg.files.isNotEmpty()) skillStore.saveResourceFiles(result.name.orEmpty(), pkg.files) else 0
            return result.copy(files = count)
        }
        val text = bytes.toString(Charsets.UTF_8)
        if (text.isBlank()) return SkillInstallResult(error = "文件内容为空")
        if (SkillImport.looksLikeHtml(text)) return SkillInstallResult(error = "这不是技能文件（像是网页 HTML）")
        val parsed = Skill.parseMarkdown(text, fallbackName = fallbackName, source = Skill.SOURCE_USER)
        if (parsed.body.isBlank()) return SkillInstallResult(error = "这份文件没有可用的技能正文")
        return installParsedSkill(parsed, sourceUrl)
    }

    private fun installParsedSkill(parsed: Skill, sourceUrl: String?): SkillInstallResult {
        val cleanName = skillStore.sanitize(parsed.name) ?: return SkillInstallResult(error = "技能名不合法：${parsed.name}")
        if (BuiltinSkills.all().any { it.name == cleanName }) {
            return SkillInstallResult(error = "名称与内置技能冲突：$cleanName（可先复制内置技能为自定义再改名）")
        }
        val previous = orchestrator.skills.get(cleanName)
        val saved = saveUserSkill(cleanName, parsed.description, parsed.body, parsed.allowedTools, parsed.keywords.takeIf { it.isNotEmpty() })
            ?: return SkillInstallResult(error = "保存失败：名称只能包含字母、数字、- 与 _")
        // 覆盖安装时清掉旧的附带资源，避免残留上一次技能包里的文件。
        if (previous != null && previous.source == Skill.SOURCE_USER) skillStore.clearResourceFiles(saved)
        return SkillInstallResult(name = saved, overwritten = previous?.source == Skill.SOURCE_USER, sourceUrl = sourceUrl)
    }

    /** 删除一个用户技能（内置技能不可删，只能禁用）。 */
    fun deleteUserSkill(name: String): Boolean {
        val skill = orchestrator.skills.get(name) ?: return false
        if (skill.source != Skill.SOURCE_USER) return false
        if (!skillStore.delete(name)) return false
        orchestrator.skills.unregister(name)
        skillStore.setSkillEnabled(name, true)
        selectedSkills = selectedSkills - name
        skillsRevision++
        return true
    }

    /** 把内置技能复制成一份可编辑的用户技能。 */
    fun copyBuiltinAsUser(name: String): String? {
        val skill = orchestrator.skills.get(name) ?: return null
        if (skill.source != Skill.SOURCE_BUILTIN) return null
        return saveUserSkill("$name-copy", skill.description, skill.body, skill.allowedTools, skill.keywords)
    }

    /** 技能正文拼成的提示词前缀；没有可用技能时返回空串。 */
    private fun skillPromptBlock(names: List<String>): String {
        val skills = names.mapNotNull { orchestrator.skills.get(it) }.filter { it.enabled }
        if (skills.isEmpty()) return ""
        return buildString {
            appendLine("The user picked these skills for this turn. Follow their instructions; do not call load_skill for them.")
            skills.forEach { skill ->
                appendLine()
                appendLine("## Skill: ${skill.name} — ${skill.description}")
                skill.allowedTools?.takeIf { it.isNotEmpty() }?.let { appendLine("Preferred tools: ${it.joinToString(", ")}") }
                appendLine(skill.body)
            }
        }.trim()
    }

    /** 用量统计页「AI 定价总结」：以 usage-cost 技能发起一轮，用户可全程看到过程并审批写回价格。 */
    fun askUsagePricing() {
        submit(
            rawText = "请按模型定价总结我的用量：先用 vapor_get_usage 与 vapor_get_prices 汇总各模型消耗、已配置价格和每个服务商的定价页；" +
                "对还没定价的模型按它所在的服务商查价——官方直连用该厂商官方定价页，聚合/中转站用该站自己的标价并用原厂定价页核对，" +
                "找不到再联网搜索；把确认过的价格用 vapor_set_model_price 写回（我会逐条确认）；" +
                "最后给出按模型的费用总结表和合计，每项注明价格来源与币种。",
            interrupt = false,
            originTag = "usage_pricing",
            skills = listOf(BuiltinSkills.usageCost.name),
            displayOverride = "按模型定价总结用量",
        )
    }

    fun capabilityInfos(): List<CapabilityStatus> = deviceGate.all()

    /** 技能正文（编辑弹层留空正文时用来保留原文）。 */
    fun skillBody(name: String): String? = orchestrator.skills.get(name)?.body

    /**
     * 单个工具开关：settings 是唯一真相源，registry 只做投影（persistSettings 里统一写入）。
     * - web / 内置浏览器 / 知识库 / 经验库 / MCP 各组受各自总开关约束：总开关关着时把组内某个工具打开，会连同总开关一起打开；
     * - 其余工具记进 settings.toolEnabledOverrides，重启后仍然保留。
     */
    fun setToolEnabled(name: String, enabled: Boolean) {
        val group = orchestrator.registry.registration(name)?.group ?: return
        // 「仅」联网倾向停用的那组联网工具由倾向管：先把倾向切走才能打开，手动开关不能绕过。
        if (enabled && name in networkTendencyBlockedTools(settings.activeNetworkTendency)) return
        val overrides = settings.toolEnabledOverrides + (name to enabled)
        val next = when (group) {
            GROUP_WEB -> settings.copy(
                webSearch = settings.webSearch.copy(enabled = enabled || settings.webSearch.enabled),
                toolEnabledOverrides = overrides,
            )
            GROUP_BROWSER -> settings.copy(
                browser = settings.browser.copy(enabled = enabled || settings.browser.enabled),
                toolEnabledOverrides = overrides,
            )
            KnowledgeTools.TOOL_GROUP, KNOWLEDGE_TAG_GROUP -> settings.copy(
                knowledge = settings.knowledge.copy(enabled = enabled || settings.knowledge.enabled),
                toolEnabledOverrides = overrides,
            )
            MEMORY_TOOL_GROUP -> settings.copy(
                memory = settings.memory.copy(enabled = enabled || settings.memory.enabled),
                toolEnabledOverrides = overrides,
            )
            EXPERIENCE_TOOL_GROUP -> settings.copy(
                automation = settings.automation.copy(enabled = enabled || settings.automation.enabled),
                toolEnabledOverrides = overrides,
            )
            MCP_TOOL_GROUP -> settings.copy(
                mcp = settings.mcp.copy(enabled = enabled || settings.mcp.enabled),
                toolEnabledOverrides = overrides,
            )
            else -> settings.copy(toolEnabledOverrides = overrides)
        }
        updateSettings(next)
    }

    /** 编排页工具分组上的「全部开启 / 全部关闭」：一次切换该分组下所有工具（同样写回 settings）。 */
    fun setToolGroupEnabled(group: String, enabled: Boolean) {
        val blocked = networkTendencyBlockedTools(settings.activeNetworkTendency)
        val names = orchestrator.registry.all().filter { it.group == group }.map { it.tool.name }.filterNot { enabled && it in blocked }
        if (names.isEmpty()) return
        val overrides = settings.toolEnabledOverrides + names.map { it to enabled }
        val next = when (group) {
            GROUP_WEB -> settings.copy(
                webSearch = settings.webSearch.copy(enabled = enabled || settings.webSearch.enabled),
                toolEnabledOverrides = overrides,
            )
            GROUP_BROWSER -> settings.copy(
                browser = settings.browser.copy(enabled = enabled || settings.browser.enabled),
                toolEnabledOverrides = overrides,
            )
            KnowledgeTools.TOOL_GROUP, KNOWLEDGE_TAG_GROUP -> settings.copy(
                knowledge = settings.knowledge.copy(enabled = enabled || settings.knowledge.enabled),
                toolEnabledOverrides = overrides,
            )
            MEMORY_TOOL_GROUP -> settings.copy(
                memory = settings.memory.copy(enabled = enabled || settings.memory.enabled),
                toolEnabledOverrides = overrides,
            )
            EXPERIENCE_TOOL_GROUP -> settings.copy(
                automation = settings.automation.copy(enabled = enabled || settings.automation.enabled),
                toolEnabledOverrides = overrides,
            )
            MCP_TOOL_GROUP -> settings.copy(
                mcp = settings.mcp.copy(enabled = enabled),
                toolEnabledOverrides = overrides,
            )
            else -> settings.copy(toolEnabledOverrides = overrides)
        }
        updateSettings(next)
    }

    /** 分组是否有「总开关」；普通分组恒为可开。 */
    private fun groupMasterEnabled(s: VaporSettings, group: String): Boolean = when (group) {
        GROUP_WEB -> s.webSearch.enabled
        GROUP_BROWSER -> s.browser.enabled
        MEMORY_TOOL_GROUP -> s.memory.enabled
        KnowledgeTools.TOOL_GROUP -> s.knowledge.enabled
        KNOWLEDGE_TAG_GROUP -> s.knowledge.enabled
        EXPERIENCE_TOOL_GROUP -> s.automation.enabled
        MCP_TOOL_GROUP -> s.mcp.enabled
        else -> true
    }

    /**
     * 把 settings 里的工具开关投影到 registry（除初始化外的唯一写入通道）：
     * 先按总开关批量设置，再叠加单工具覆盖；总开关关闭的组不应用覆盖；
     * 最后按联网倾向「仅」停用另一组联网工具（覆盖与总开关都不能绕过倾向的硬约束）。
     */
    private fun projectToolEnablement(target: VaporSettings) {
        val registry = orchestrator.registry
        registry.setEnabled("web_search", target.webSearch.enabled)
        registry.setEnabled("web_fetch", target.webSearch.enabled)
        registry.setGroupEnabled(GROUP_BROWSER, target.browser.enabled)
        registry.setGroupEnabled(MEMORY_TOOL_GROUP, target.memory.enabled)
        registry.setGroupEnabled(KnowledgeTools.TOOL_GROUP, target.knowledge.enabled)
        registry.setGroupEnabled(KNOWLEDGE_TAG_GROUP, target.knowledge.enabled)
        registry.setGroupEnabled(EXPERIENCE_TOOL_GROUP, target.automation.enabled)
        registry.setGroupEnabled(MCP_TOOL_GROUP, target.mcp.enabled)
        target.toolEnabledOverrides.forEach { (toolName, on) ->
            val reg = registry.registration(toolName) ?: return@forEach
            if (!groupMasterEnabled(target, reg.group)) return@forEach
            registry.setEnabled(toolName, on)
        }
        // 「仅」倾向：另一组联网工具在注册表里直接停用——不下发、不进按需索引、tool_search 搜不到、按名直调也会被 orchestrator 拒绝。
        networkTendencyBlockedTools(target.activeNetworkTendency).forEach { registry.setEnabled(it, false) }
    }

    /**
     * 把当前屏幕倾向（或虚拟屏能力关闭 = 前台路线）对应的默认曝光写进工具注册表（display / foreground）。
     * 倾向前台（或虚拟屏能力关闭）时 foreground 常驻、display 按需；否则恢复默认（display 常驻、foreground 按需）。
     * 用户手动在编排页改过的曝光（toolDirectOverrides / toolDeferredOverrides）优先，不受影响。
     */
    private fun projectScreenToolExposure(target: VaporSettings, screenTendencyChanged: Boolean = false) {
        val tendency = target.activeScreenTendency
        val displayEnabled = target.virtualDisplayEnabled()
        val registry = orchestrator.registry
        for (name in SCREEN_TENDENCY_TOOLS) {
            val reg = registry.registration(name) ?: continue
            val desired = exposureOf(name, toolDirectOverrides, toolDeferredOverrides, tendency, displayEnabled)
            if (reg.exposure != desired) registry.setExposure(name, desired)
        }
        // 切到前台倾向（倾向前台 / 仅前台）/ 关闭虚拟屏能力时清掉 display 的旧激活（比如之前手动设为按需、又被自动召回进工具表的），
        // 否则曝光没变时 setExposure 不会触发清理，display 仍会留在当前会话工具表里；仅虚拟屏时反向清掉 foreground 的旧激活。
        if ((screenTendencyChanged && tendency.preferForeground) || !displayEnabled) {
            registry.clearActivationEverywhere("display")
        }
        if (screenTendencyChanged && tendency == ScreenTendency.VIRTUAL_ONLY) {
            registry.clearActivationEverywhere("foreground")
        }
    }

    /**
     * 把当前联网倾向对应的默认曝光写进工具注册表（web_search / web_fetch / browser）：
     * 倾向联网 / 仅联网 → web_search、web_fetch 常驻，browser 按需；倾向浏览器 / 仅浏览器 → browser 常驻，web_search、web_fetch 按需；
     * 自动沿用默认（三者都按需）。用户手动在编排页改过的曝光优先，不受影响。
     * 「仅」的另一组工具由 [projectToolEnablement] 直接停用，不靠曝光；切换倾向时清掉不再优先的那组工具的旧按需激活，
     * 否则曝光没变时 setExposure 不会触发清理，它仍会留在当前会话工具表里。
     */
    private fun projectNetworkToolExposure(target: VaporSettings, networkTendencyChanged: Boolean = false) {
        val tendency = effectiveNetworkTendency(target)
        val registry = orchestrator.registry
        for (name in NETWORK_TENDENCY_TOOLS) {
            val reg = registry.registration(name) ?: continue
            val desired = exposureOf(
                name,
                toolDirectOverrides,
                toolDeferredOverrides,
                target.activeScreenTendency,
                target.virtualDisplayEnabled(),
                tendency,
            )
            if (reg.exposure != desired) registry.setExposure(name, desired)
        }
        if (networkTendencyChanged) {
            if (tendency.preferBrowser) NETWORK_SEARCH_TOOLS.forEach { registry.clearActivationEverywhere(it) }
            if (tendency.preferWebSearch) registry.clearActivationEverywhere("browser")
        }
    }

    /**
     * 把单个工具在「常用（每轮直接下发）/ 按需加载（tool_search 调出）」之间移动。
     * 与默认策略不同的选择写入本地偏好，重启后继续生效。
     */
    fun setToolExposure(name: String, deferred: Boolean) {
        val target = if (deferred) ToolExposure.DEFERRED else ToolExposure.DIRECT
        val current = orchestrator.registry.registration(name) ?: return
        if (current.exposure == target) return
        if (!orchestrator.registry.setExposure(name, target)) return
        if (target == exposureOf(
                name,
                screenTendency = settings.activeScreenTendency,
                virtualDisplayEnabled = settings.virtualDisplayEnabled(),
                networkTendency = effectiveNetworkTendency(settings),
            )
        ) {
            toolDirectOverrides.remove(name)
            toolDeferredOverrides.remove(name)
        } else if (target == ToolExposure.DIRECT) {
            toolDirectOverrides.add(name)
            toolDeferredOverrides.remove(name)
        } else {
            toolDeferredOverrides.add(name)
            toolDirectOverrides.remove(name)
        }
        persistToolExposureOverrides()
        orchestrationRevision++
    }

    /** 整组一键切为「常用」或「按需加载」。 */
    fun setToolGroupExposure(group: String, deferred: Boolean) {
        val names = orchestrator.registry.all().filter { it.group == group }.map { it.tool.name }
        names.forEach { name -> setToolExposure(name, deferred) }
    }

    fun hasToolExposureOverrides(): Boolean =
        toolDirectOverrides.isNotEmpty() || toolDeferredOverrides.isNotEmpty()

    /** 清空所有自定义，回到默认 P0/P1 常用清单（含当前屏幕倾向 / 联网倾向 / 虚拟屏能力开关的默认归属）。 */
    fun resetToolExposures() {
        val tendency = settings.activeScreenTendency
        val displayEnabled = settings.virtualDisplayEnabled()
        val networkTendency = effectiveNetworkTendency(settings)
        orchestrator.registry.all().forEach { reg ->
            orchestrator.registry.setExposure(
                reg.tool.name,
                exposureOf(
                    reg.tool.name,
                    screenTendency = tendency,
                    virtualDisplayEnabled = displayEnabled,
                    networkTendency = networkTendency,
                ),
            )
        }
        toolDirectOverrides.clear()
        toolDeferredOverrides.clear()
        persistToolExposureOverrides()
        orchestrationRevision++
    }

    private fun persistToolExposureOverrides() {
        sessionPrefs.edit()
            .putStringSet(KEY_TOOL_DIRECT_OVERRIDES, toolDirectOverrides.toSet())
            .putStringSet(KEY_TOOL_DEFERRED_OVERRIDES, toolDeferredOverrides.toSet())
            .apply()
    }

    fun setSubagentEnabled(enabled: Boolean) {
        orchestrator.enableSubagent = enabled
        orchestrationRevision++
    }

    fun isSubagentEnabled(): Boolean = orchestrator.enableSubagent

    fun setToolSearchEnabled(enabled: Boolean) {
        orchestrator.enableToolSearch = enabled
        orchestrationRevision++
    }

    fun isToolSearchEnabled(): Boolean = orchestrator.enableToolSearch

    /** 工具检索相关状态变更计数：驱动编排页 / 快照重新读取本轮召回结果。 */
    var toolRetrievalRevision by mutableStateOf(0)
        private set

    fun isToolRetrievalEnabled(): Boolean = orchestrator.enableToolRetrieval

    fun toolRetrievalTopK(): Int = orchestrator.toolRetrievalTopK

    fun toolRetrievalMinScore(): Float = orchestrator.toolRetrievalMinScore

    fun setToolRetrievalEnabled(enabled: Boolean) {
        updateSettings(settings.copy(toolRetrieval = settings.toolRetrieval.copy(enabled = enabled).clamped()))
    }

    fun setToolRetrievalTopK(topK: Int) {
        updateSettings(settings.copy(toolRetrieval = settings.toolRetrieval.copy(topK = topK).clamped()))
    }

    fun setToolRetrievalMinScore(minScore: Float) {
        updateSettings(settings.copy(toolRetrieval = settings.toolRetrieval.copy(minScore = minScore).clamped()))
    }

    /** 编排页显示的嵌入来源说明：复用知识库嵌入模型，或提示当前走关键词回退。 */
    suspend fun toolRetrievalEmbeddingLabel(): String {
        val cfg = knowledgeRepository.toolEmbeddingConfig()
            ?: return "未找到带嵌入模型的知识库 · 当前回退关键词检索（无需 API）"
        return "复用知识库嵌入模型：${cfg.providerName} · ${cfg.modelId}（${cfg.dimensions} 维）"
    }

    /** 当前会话最近一次工具检索结果（快照页展示）。 */
    fun lastToolRetrieval(): ToolRetrievalResult? {
        val convId = currentConversationId.ifEmpty { return null }
        val agent = agents[convId] ?: return null
        return orchestrator.lastToolRetrieval(agent)
    }

    fun setMaxSubagentTurns(turns: Int) {
        orchestrator.maxSubagentTurns = turns.coerceIn(1, 20)
        orchestrationRevision++
    }

    fun maxSubagentTurns(): Int = orchestrator.maxSubagentTurns

    fun compactionSummary(): String {
        val stats = contextStats
        val max = compactor.maxTokens
        val used = stats.contextTokens
        val percent = if (max > 0) used * 100 / max else 0
        val autoText = if (compactor.autoCompact) "自动压缩已开启" else "自动压缩已关闭（只手动压缩，旧工具输出仍会瘦身）"
        return "当前上下文约 $used tokens（压缩阈值 $max tokens 的 $percent%，$autoText）；触发时会把较早消息压成摘要并增量合并，保留最近 ${compactor.keepRecentMessages} 条（超出预算时自动收窄）与全部系统消息。"
    }

    fun maxContextTokens(): Int = compactor.maxTokens

    fun keepRecentMessages(): Int = compactor.keepRecentMessages

    /** 自动压缩总开关（编排页 → 上下文压缩）。 */
    fun isAutoCompactEnabled(): Boolean = compactor.autoCompact

    fun setAutoCompactEnabled(enabled: Boolean) {
        updateSettings(settings.copy(compaction = settings.compaction.copy(autoCompact = enabled).clamped()))
    }

    /** 用户自定义的压缩阈值（tokens）；0 表示跟随模型上下文窗口自动。 */
    fun compactionThresholdSetting(): Int = settings.compaction.thresholdTokens

    /** 当前模型窗口下「跟随模型」时的默认压缩阈值（供界面显示对照）。 */
    fun autoCompactionBudgetTokens(): Int = compactionBudgetFor(settings)

    /** 自定义压缩阈值；传 0 恢复为跟随模型窗口自动。 */
    fun setCompactionThresholdTokens(tokens: Int) {
        updateSettings(settings.copy(compaction = settings.compaction.copy(thresholdTokens = tokens).clamped()))
    }

    /** 压缩时保留最近消息条数（约等于保留最近几轮）。 */
    fun setKeepRecentMessages(count: Int) {
        updateSettings(settings.copy(compaction = settings.compaction.copy(keepRecentMessages = count).clamped()))
    }

    init {
        // 先从本地库恢复历史会话与转录，再在后台补全模型元数据。
        StartupPerf.start("恢复开始")
        viewModelScope.launch {
            try {
                loadPersistedConversations()
            } finally {
                restoreDone = true
                StartupPerf.lap("恢复完成→restoreDone")
                // 首屏列表已发布：外部 CDP 桥此刻再异步启动，不再挡在冷启动关键路径上。
                startCdpRuntimeDeferred()
            }
        }
        viewModelScope.launch { autoFillModelMetadata() }
        // 重装 / 覆盖安装后的权限自愈：复核 Root（全新安装时自动申请一次），再用 Root 把无障碍服务写回。
        viewModelScope.launch {
            PermissionAutoRestore.ensureRestored(application)
            FlashBank.onRootStateChanged()
            permissionRevision++
        }
    }

    /**
     * 启动恢复（分三段，首屏只读摘要，消息正文与转录都放后面）：
     * A. 首屏必需：把上次进程遗留的 RUNNING 运行标成 INTERRUPTED；只读会话元信息 + 消息条数 + 最后一条消息前缀
     *    （[VaporStore.loadConversationSummaries]），历史会话以「摘要态」发布会话列表（itemsLoaded = false）——
     *    消息正文与泄漏标记清理等都推迟到打开具体会话时懒加载。只有被中断的可疑会话（孤儿运行对应的、
     *    或原文里残留 pending / 运行中工具标记的）才读全文、修复并马上落库；再读文件夹、发布会话列表、
     *    恢复上次打开的会话 —— 到这里 [restoreDone] 置真，主页列表与新建对话首屏立即可用。
     * B. 后台补读（[backfillTranscriptsAndUsage]）：各会话的模型转录（run_checkpoint，可达数十 MB）与历史用量流水补记，
     *    不影响列表显示；期间若某条会话先被用到（[ensureAgent] 等），由 [ensureTranscriptLoaded] 为它单独同步读一次。
     */
    private suspend fun loadPersistedConversations() {
        val inMemoryMaxId = conversations.flatMap { conv -> conv.items.map { it.id } }.maxOrNull() ?: 0L
        val first = withContext(persistDispatcher) {
            val t0 = SystemClock.elapsedRealtime()
            val orphans = vaporStore.interruptOrphanRuns()
            StartupPerf.note("  ①-a interruptOrphanRuns ${SystemClock.elapsedRealtime() - t0}ms")
            val summaries = vaporStore.loadConversationSummaries()
            StartupPerf.note("  ①-b loadConversationSummaries ${SystemClock.elapsedRealtime() - t0}ms")
            // 只挑出原文里残留「待完成 / 运行中」标记的可疑会话，逐个读全文核对（其余历史会话不读正文）。
            val markerConvIds = runCatching { vaporStore.conversationIdsWithActiveMarkers() }.getOrDefault(emptySet())
            val orphanConvIds = orphans.mapTo(HashSet()) { it.conversationId }
            val suspectIds = orphanConvIds + markerConvIds
            var maxItemId = maxOf(
                inMemoryMaxId,
                summaries.maxOfOrNull { it.lastItemId } ?: 0L,
            )
            val now = System.currentTimeMillis()
            // 不能只认孤儿运行：运行记录可能没来得及写、或上次修复只停留在内存没落库，
            // 只要会话里还残留「正在撰写」的 pending 状态或运行中的工具，就按中断收尾。
            val interruptedConvIds = LinkedHashSet<String>()
            val restored = summaries.map { summary ->
                if (summary.record.id !in suspectIds) {
                    // 普通历史会话：摘要态发布，正文等打开会话时再懒加载。
                    summary.toUi()
                } else {
                    val records = vaporStore.loadConversationMessages(summary.record.id)
                    val conv = summary.record.copy(items = records).toUi()
                    if (conv.id in orphanConvIds || conv.hasInterruptedRunState()) {
                        interruptedConvIds += conv.id
                        maxItemId = maxOf(maxItemId, records.maxOfOrNull { it.id } ?: 0L)
                        // 把挂起的「撰写中 / 运行中」状态按中断收尾并落库。
                        val repaired = repairInterruptedConversation(conv, now) { ++maxItemId }
                        vaporStore.saveConversation(repaired.toRecord { name -> orchestrator.registry.isSensitive(name) })
                        repaired
                    } else {
                        // 原文粗筛命中但实际没有残留：已读到全文，直接按已加载会话返回，避免之后再读一遍。
                        conv
                    }
                }
            }
            StartupPerf.note("  ①-c 摘要映射+可疑会话修复 ${SystemClock.elapsedRealtime() - t0}ms (可疑 ${suspectIds.size}，中断 ${interruptedConvIds.size})")
            // 文件夹表很小，和会话列表同一批读完（少一次主线程 ↔ IO 线程来回，发布更快）。
            val loadedFolders = vaporStore.loadFolders()
            val loadedProjects = runCatching { vaporStore.loadProjects() }.getOrDefault(emptyList())
            val loadedProjectFiles = loadedProjects.associate { project ->
                project.id to runCatching { projectStore.syncFiles(project.id) }.getOrDefault(emptyList())
            }
            LoadedFirst(
                restored,
                interruptedConvIds,
                summaries.mapTo(HashSet()) { it.record.id },
                maxItemId,
                loadedFolders,
                loadedProjects,
                loadedProjectFiles,
            )
        }
        StartupPerf.lap("① 读会话摘要+修复+落库")
        nextItemId = maxOf(nextItemId, first.maxItemId + 1)
        restoredInterruptedIds = first.interruptedConvIds
        // 以上一次 IO 往返就拿到了首屏要的全部数据：下面一路在主线程同步发布，不再有挂起点。
        folders = first.folders.map { it.toUi() }
        projects = first.projects.map { it.toUi() }
        projectFiles = first.projectFiles
        val restored = first.restored
        val restoredActive = restored.filter { it.trashedAt == null && it.archivedAt == null }
        val restoredArchived = restored.filter { it.trashedAt == null && it.archivedAt != null }
        val restoredTrashed = restored.filter { it.trashedAt != null }
        val merged = (conversations + restoredActive)
            .distinctBy { it.id }
            .sortedWith(compareByDescending<Conversation> { it.pinned }.thenByDescending { it.updatedAt })
        conversations = merged
        archivedConversations = (archivedConversations + restoredArchived)
            .distinctBy { it.id }
            .sortedByDescending { it.archivedAt ?: 0L }
        trashedConversations = (trashedConversations + restoredTrashed)
            .distinctBy { it.id }
            .sortedByDescending { it.trashedAt ?: 0L }
        // 回收站自动删除：启动时按「回收站保留天数」清掉已过期的会话（0 = 永不自动删除）。
        purgeExpiredConversationTrash()
        nextConversationSeq = maxOf(nextConversationSeq, restored.size + 1)
        val savedSelection = sessionPrefs.getString(KEY_CURRENT_CONVERSATION, "").orEmpty()
        // 用户在这次恢复期间已经主动点了「新建对话」：不要再把他跳回上次的会话。
        if (currentConversationId.isEmpty() && !newChatRequested && merged.any { it.id == savedSelection }) {
            // 启动恢复到上次的会话：与手动切会话（switchConversation）同口径，先记下离开模式的当前开关，
            // 再按目标模式记住的 工具能力 / 联网搜索 / 虚拟屏倾向 重新同步，避免恢复出来的会话沿用另一模式的开关。
            val previousChatOnly = activeChatOnly
            currentConversationId = savedSelection
            // 每个会话用自己记住的模型：恢复到上次会话后，把模型选中项对齐回它自己的模型（没绑定过的绑到当前选中项）。
            syncConversationModelSelection(savedSelection)
            syncModeSwitchesAfterConversationSwitch(previousChatOnly)
            workspaceStore.select(savedSelection)
            refreshContextStats()
        } else if (currentConversationId.isEmpty() && !newChatRequested) {
            // 启动后停在新建页：待选配置取「上次新建会话的配置」（项目列表刚恢复，失效引用在此剔除），
            // 并把待选模式自己的开关快照（联网搜索 / 屏幕倾向）恢复回来。
            applyNewChatConfigToPending(lastNewChatConfig)
            restoreModeSwitches(pendingChatOnly)
        }
        persistLoaded = true
        // 加载期间新建的会话落库（首屏列表已发布，这条只是补写）。
        for (conv in merged) {
            if (conv.id !in first.storedIds) writeConversation(conv.id)
        }
        StartupPerf.lap("② 列表已发布（转录转后台）")
        // 恢复的上次会话 / 桌面快捷方式点开的会话若还是摘要态，进入后懒加载消息正文。
        if (currentConversationId.isNotEmpty()) ensureConversationLoaded(currentConversationId)
        // 孤儿文件清理与转录补读都放到列表发布之后后台做，不挡首屏。
        scheduleOrphanCleanup(restored)
        backfillTranscriptsAndUsage()
    }

    /**
     * 孤儿附件 / 生成图清理：fork 会共享同一批路径，删除会话时不直接删文件；按启动时的全库存量引用在后台扫一遍，
     * 只删 24 小时前创建、且不再被任何会话或保留的原始消息行引用的文件。
     * 纯磁盘清理，不挡会话列表首屏，放到 IO 线程执行。
     */
    private fun scheduleOrphanCleanup(conversationsSnapshot: List<Conversation>) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val t0 = SystemClock.elapsedRealtime()
                val referenced = HashSet<String>()
                for (conv in conversationsSnapshot) {
                    // 懒加载后的摘要态会话没有内存消息，改由下面的数据库原文路径兜底。
                    if (!conv.itemsLoaded) continue
                    for (item in conv.items) {
                        item.attachments.forEach { att ->
                            if (att.localPath.isNotBlank()) referenced += att.localPath
                            if (att.originalPath.isNotBlank()) referenced += att.originalPath
                        }
                        referenced += item.images
                        item.deliveredFiles.forEach { file ->
                            if (file.localPath.isNotBlank()) referenced += file.localPath
                        }
                    }
                }
                val preserved = vaporStore.preservedPayloads()
                // 未懒加载的历史会话：从数据库原文里把附件 / 生成图 / 截图 / 交付文件的路径抠出来补进引用集合，
                // 避免还没打开过的会话仍在使用的文件被当成孤儿删掉。
                val filesRoot = getApplication<Application>().filesDir.absolutePath.trimEnd('/')
                val dirMarkers = listOf("$filesRoot/attachments/", "$filesRoot/generated/", "$filesRoot/images/", "$filesRoot/delivered/")
                val rawPayloads = preserved + vaporStore.attachmentPayloads()
                for (payload in rawPayloads) {
                    for (marker in dirMarkers) {
                        var from = payload.indexOf(marker)
                        while (from >= 0) {
                            var end = from + marker.length
                            while (end < payload.length && payload[end] !in ATTACHMENT_PATH_TERMINATORS) end++
                            if (end > from + marker.length) referenced += payload.substring(from, end)
                            from = payload.indexOf(marker, end.coerceAtLeast(from + 1))
                        }
                    }
                }
                val removedFiles = AttachmentStore.pruneOrphans(
                    getApplication(),
                    referenced,
                    preserved,
                )
                if (removedFiles > 0) {
                    StartupPerf.note("  后台清理孤儿文件 $removedFiles 个（${SystemClock.elapsedRealtime() - t0}ms）")
                }
            }
        }
    }

    /**
     * 后台补读重启前留下的模型转录（run_checkpoint）并补记历史用量流水。不挡首屏：
     * 优先读当前打开的会话，其余按会话列表顺序；每条读完回主线程登记，
     * 已被本进程改写 / 消费 / 打开的会话（[transcriptsSettled]）直接跳过，不覆盖。
     */
    private fun backfillTranscriptsAndUsage() {
        viewModelScope.launch {
            try {
                val sizes = withContext(Dispatchers.IO) {
                    runCatching { vaporStore.loadCheckpointSizes() }.getOrDefault(emptyList())
                }.associate { it.conversationId to it.charCount }
                val order = buildList {
                    val current = currentConversationId
                    if (current.isNotEmpty() && current in sizes) add(current)
                    conversations.forEach { conv -> if (conv.id in sizes && conv.id != current) add(conv.id) }
                }
                val interrupted = restoredInterruptedIds
                val pending = order.filter { it !in transcriptsSettled }
                var index = 0
                while (index < pending.size) {
                    // 当前会话单独先读（一条到位）；其余按每批 8 条成批读写，减少主线程 / IO 线程来回的次数。
                    val batchSize = if (pending[index] == currentConversationId) 1 else 8
                    val batch = pending.subList(index, minOf(pending.size, index + batchSize))
                    index += batch.size
                    // 读库 + JSON 解码都在后台线程完成（含事务提交），结果回到主线程再登记。
                    val loaded = withContext(Dispatchers.Default) {
                        batch.mapNotNull { id ->
                            val chars = sizes[id] ?: return@mapNotNull null
                            val raw = runCatching { vaporStore.readCheckpoint(id, chars) }.getOrNull()
                                ?: return@mapNotNull null
                            val messages = runCatching { TranscriptCodec.decode(raw) }.getOrNull()
                                ?: return@mapNotNull null
                            id to sanitizeOrphanTranscript(messages, id in interrupted)
                        }.toMap()
                    }
                    // 回到主线程登记：读库期间这条会话可能已被打开（ensureTranscriptLoaded）、改写或删除。
                    for (id in batch) {
                        if (id in transcriptsSettled) continue
                        transcriptsSettled += id
                        val restored = loaded[id] ?: continue
                        if (restored.isNotEmpty()) {
                            restoredTranscripts[id] = restored
                            if (id == currentConversationId) refreshContextStats()
                        }
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Throwable) {
                // 补读失败不影响已发布的首屏；缺失转录的会话之后由 ensureTranscriptLoaded 兜底。
            } finally {
                transcriptsBackfillDone = true
            }
            StartupPerf.note("③ 后台转录补读完成（未结算 ${restoredTranscripts.size} 条留存）")
            // 被中断会话的清理后转录写回检查点：先落库，避免进程再次被杀时残留半截状态（与原逻辑一致，只写没有活 Agent 的）。
            for (id in restoredInterruptedIds) {
                if (agents[id] == null) writeConversation(id)
            }
            // 补记历史用量流水：升级后首次启动也能把尚在转录里的历史用量补上。
            // CPU 重的解析放默认线程池，落库仍走 persistDispatcher 单线程（recordedUsageIds 约定）。
            val transcriptSnapshot = restoredTranscripts.toMap()
            val all = withContext(Dispatchers.Default) {
                runCatching {
                    usageRecordsSinceReset(
                        transcriptSnapshot.flatMap { (convId, messages) -> usageRecordsFromTranscript(convId, messages) },
                    )
                }.getOrDefault(emptyList())
            }
            if (all.isEmpty()) return@launch
            withContext(persistDispatcher) {
                runCatching {
                    recordedUsageIds += vaporStore.loadUsageRecords().mapTo(HashSet()) { it.id }
                    val fresh = all.filter { it.id !in recordedUsageIds }
                    if (fresh.isNotEmpty()) {
                        vaporStore.saveUsageRecords(fresh)
                        recordedUsageIds += fresh.map { it.id }
                    }
                }
            }
            StartupPerf.note("④ 后台历史用量补记完成（${all.size} 条）")
        }
    }

    /**
     * 确保某个会话的持久化转录已读入内存：后台补读还没轮到它、但用户已经要接着这条会话跑
     * （[ensureAgent] / 回退分支等）时，同步只读这一个会话的检查点，避免以空上下文继续旧对话。
     * 读完登记 [transcriptsSettled]，后台补读不会再覆盖它。
     */
    private fun ensureTranscriptLoaded(convId: String) {
        if (convId in transcriptsSettled) return
        if (transcriptsBackfillDone && convId !in transcriptReloadNeeded) return
        val decoded = runBlocking(Dispatchers.IO) {
            runCatching {
                val chars = vaporStore.loadCheckpointSizes().firstOrNull { it.conversationId == convId }?.charCount
                    ?: return@runCatching null
                if (chars <= 0) return@runCatching emptyList<AgentMessage>()
                val raw = vaporStore.readCheckpoint(convId, chars) ?: return@runCatching null
                TranscriptCodec.decode(raw)
            }.getOrNull()
        }
        if (convId in transcriptsSettled) return
        transcriptsSettled += convId
        transcriptReloadNeeded -= convId
        if (decoded == null) return
        val sanitized = sanitizeOrphanTranscript(decoded, convId in restoredInterruptedIds)
        if (sanitized.isNotEmpty()) restoredTranscripts[convId] = sanitized
        if (convId == currentConversationId) refreshContextStats()
    }

    /** [loadPersistedConversations] 第一段（读会话 + 修复并落库）的结果。 */
    private data class LoadedFirst(
        val restored: List<Conversation>,
        val interruptedConvIds: Set<String>,
        val storedIds: Set<String>,
        val maxItemId: Long,
        val folders: List<com.pencilcore.vapor.data.FolderRecord>,
        val projects: List<ProjectRecord> = emptyList(),
        val projectFiles: Map<String, List<ProjectFile>> = emptyMap(),
    )

    /**
     * 编辑 / 重试 / 删除某一轮时如果在转录里找不到对应用户消息（典型原因：该段历史已被压缩成一条摘要），
     * 保留系统消息与摘要消息本身，至少让模型知道更早的上下文概要，而不是只剩系统提示词。
     */
    private fun preservedPrefixWithoutTurn(transcript: List<AgentMessage>): List<AgentMessage> {
        val system = transcript.filterIsInstance<SystemMessage>()
        val summaries = transcript.filterIsInstance<UserMessage>()
            .filter { it.text.startsWith(ContextCompactor.SUMMARY_PREFIX) }
            .takeLast(1)
        return system + summaries
    }

    /**
     * 中断会话的转录若停在未完成的助手消息上，摘掉尾部这些消息，避免恢复后发给模型的是半截状态。
     * 无论是否中断都跑一遍 [ToolProtocolGuard.sanitize]：用户手动停止后会话状态已是 ABORTED，
     * 不会进入 restoredInterruptedIds，但检查点里同样可能留下没有配对结果的 tool_calls，
     * 不修复的话恢复后下一句普通消息会被服务端 400 拒绝。
     */
    private fun sanitizeOrphanTranscript(messages: List<AgentMessage>, interrupted: Boolean): List<AgentMessage> {
        val result = messages.toMutableList()
        if (interrupted) {
            while (result.isNotEmpty()) {
                val last = result.last()
                if (last is AssistantMessage &&
                    (last.stopReason == StopReason.PENDING || last.stopReason == StopReason.ERROR || last.stopReason == StopReason.ABORTED)
                ) {
                    result.removeAt(result.lastIndex)
                } else {
                    break
                }
            }
        }
        return ToolProtocolGuard.sanitize(result)
    }

    /**
     * 自动获取上下文长度：
     * 1. 先用公共模型目录（models.dev；选用公共目录的常见做法）按模型 ID 补全；
     * 2. 活跃服务商如果仍有模型缺上下文长度，再拉一次该服务商的 /models，把接口返回的
     *    context_length / context_window 等字段补进已有模型（不会自动新增/启用模型）。
     */
    private suspend fun autoFillModelMetadata() {
        val registry = runCatching { ModelRegistry.load(getApplication()) }.getOrDefault(emptyMap())
        var next = settings
        if (registry.isNotEmpty()) {
            next = next.copy(
                providers = next.providers.map { provider ->
                    provider.copy(models = ModelRegistry.enrichModels(provider.models, registry))
                },
            )
        }
        val active = next.activeProvider
        if (active != null &&
            active.models.any { it.contextLength <= 0 } &&
            active.baseUrl.isNotBlank() &&
            active.apiKey.isNotBlank()
        ) {
            val headers = active.customHeaders
                .mapKeys { it.key.trim() }
                .filter { it.key.isNotEmpty() && it.value.isNotBlank() }
            val fetched = runCatching {
                ModelCatalogFetcher.fetch(active.baseUrl, active.apiKey, headers, type = active.type)
            }.getOrNull()?.getOrNull().orEmpty()
            if (fetched.isNotEmpty()) {
                next = next.copy(
                    providers = next.providers.map { provider ->
                        if (provider.id != active.id) {
                            provider
                        } else {
                            provider.copy(
                                models = fillMissingModelMeta(
                                    ModelRegistry.enrichModels(provider.models, registry),
                                    fetched,
                                ),
                            )
                        }
                    },
                )
            }
        }
        if (next != settings) {
            store.save(next)
            settings = store.load()
            syncSpeedMode(settings)
            applyModelAndEffort()
        }
    }

    /**
     * 选择模型（来自左下角胶囊 / 全部模型面板）。后台有任务运行时也允许切换。
     * 在会话里切换只改「这个会话」的模型：会话记住自己用过的模型，别的会话（包括后台在跑的）不受影响；
     * 新建页（还没进任何会话）里切换改的是全局选中项，新会话沿用它。
     */
    fun selectModel(providerId: String, modelId: String) {
        val next = settings.selectModel(providerId, modelId).normalized()
        store.save(next)
        settings = next
        // 自动压缩预算跟着当前会话的模型上下文窗口走（换了上下文更小 / 更大的模型立即生效）。
        syncCompaction(next)
        val convId = currentConversationId
        if (convId.isNotBlank()) {
            // 只绑定仍启用的模型；选了失效项（服务商 / 模型已被删或停用）就清掉绑定，回退到全局选中项。
            val profile = next.providers.firstOrNull { it.id == providerId && it.enabled }
            val model = profile?.enabledModels?.firstOrNull { it.modelId == modelId }
            if (profile != null && model != null) {
                bindConversationModel(convId, profile.id, model.modelId)
            } else {
                clearConversationModel(convId)
            }
        }
        applyModelAndEffort()
    }

    // ---- 每会话模型：会话记住自己用的模型（providerId + modelId），切回会话时切回它的模型 ----

    /** 读取某会话绑定的模型引用（providerId to modelId）；没绑定返回 null。 */
    private fun boundModelRef(convId: String?): Pair<String, String>? {
        if (convId.isNullOrBlank()) return null
        val raw = sessionPrefs.getString(KEY_CONVERSATION_MODEL_PREFIX + convId, null) ?: return null
        val sep = raw.indexOf('\u0000')
        if (sep <= 0 || sep >= raw.lastIndex) return null
        val providerId = raw.substring(0, sep).trim()
        val modelId = raw.substring(sep + 1).trim()
        if (providerId.isEmpty() || modelId.isEmpty()) return null
        return providerId to modelId
    }

    /** 把模型记为某会话正在用的模型（传空表示清掉绑定）。 */
    private fun bindConversationModel(convId: String, providerId: String, modelId: String) {
        if (convId.isBlank()) return
        val key = KEY_CONVERSATION_MODEL_PREFIX + convId
        if (providerId.isBlank() || modelId.isBlank()) {
            sessionPrefs.edit().remove(key).apply()
        } else {
            sessionPrefs.edit().putString(key, "$providerId\u0000$modelId").apply()
        }
    }

    private fun clearConversationModel(convId: String) {
        if (convId.isBlank()) return
        sessionPrefs.edit().remove(KEY_CONVERSATION_MODEL_PREFIX + convId).apply()
    }

    /** 某会话绑定的模型（仍启用）→ 对应服务商与模型；绑定失效（服务商 / 模型被删或停用）返回 null。 */
    private fun boundModelOf(convId: String?): Pair<ProviderProfile, ProviderModel>? {
        val ref = boundModelRef(convId) ?: return null
        val settingsNow = settings
        val provider = settingsNow.providers.firstOrNull { it.id == ref.first && it.enabled } ?: return null
        val model = provider.enabledModels.firstOrNull { it.modelId == ref.second } ?: return null
        return provider to model
    }

    /** 该会话实际应该用的模型：绑定的模型仍可用就用它，否则退回全局当前选中的模型。 */
    private fun modelForConversation(convId: String?): Model {
        val bound = boundModelOf(convId)
        return if (bound != null) buildModelFor(bound.first, bound.second) else buildModel(settings)
    }

    /** 该会话应该用的 API Key（跟着会话的模型所属服务商走）。 */
    private fun apiKeyForConversation(convId: String?): String {
        val bound = boundModelOf(convId)
        return bound?.first?.apiKey ?: settings.activeProvider?.apiKey ?: ""
    }

    /**
     * 确保会话已经绑定模型：还没绑定（新会话 / 旧会话 / 绑定失效）就绑到当前全局选中的模型。
     * 返回该会话最终使用的「服务商 + 模型」；全局也没有可用模型时返回 null。
     */
    private fun ensureConversationModel(convId: String): Pair<ProviderProfile, ProviderModel>? {
        boundModelOf(convId)?.let { return it }
        val provider = settings.activeProvider ?: return null
        val model = settings.activeModel ?: return null
        bindConversationModel(convId, provider.id, model.modelId)
        return provider to model
    }

    /** 切换会话时把全局选中项对齐到该会话的模型（还没绑定的会话先绑到当前全局选中项）。 */
    private fun syncConversationModelSelection(convId: String) {
        if (convId.isBlank()) return
        val (provider, model) = ensureConversationModel(convId) ?: return
        if (settings.selectedProviderId == provider.id && settings.selectedModelId == model.modelId) return
        val next = settings.copy(selectedProviderId = provider.id, selectedModelId = model.modelId).normalized()
        store.save(next)
        settings = next
        // 自动压缩预算按该会话的模型上下文窗口重算。
        syncCompaction(next)
        applyModelAndEffort()
    }

    /** 置顶 / 取消置顶某个模型（来自模型选择弹层、全部模型面板或模型服务详情页）。 */
    fun togglePinnedModel(providerId: String, modelId: String) {
        val next = settings.togglePinnedModel(providerId, modelId).normalized()
        store.save(next)
        settings = next
    }

    /** 调整思考强度（来自左下角胶囊的滑杆）。 */
    fun selectEffort(levelName: String) {
        val next = settings.copy(thinkingLevel = levelName)
        store.save(next)
        settings = next
        applyModelAndEffort()
    }

    /** 重新计算当前会话的上下文统计（消息结束、压缩、切换/删除会话后调用）。 */
    private fun refreshContextStats() {
        val convId = currentConversationId
        if (convId.isEmpty()) {
            contextStats = ContextStats()
            newChatSuggestion = null
            return
        }
        val stats = conversationContextStats(
            liveMessages = agents[convId]?.state?.messages,
            restoredTranscript = restoredTranscripts[convId],
            visibleItems = conversations.firstOrNull { it.id == convId }?.visibleItems().orEmpty(),
            staticPrefixTokens = { staticContextPrefixTokens(convId) },
        )
        contextStats = stats
        // 「压缩过」两个来源：转录里已有摘要消息（手动 /compact，重启后仍在），
        // 或编排层记录过自动摘要重写次数（自动压缩不改写转录，只在请求视图里生效）。
        val agent = agents[convId]
        val compacted = stats.compacted || (agent != null && orchestrator.compactionCount(agent) > 0)
        newChatSuggestion = NewChatSuggestionPolicy.evaluate(
            stats = stats,
            // 按这个会话自己的模型算上下文窗口（切换会话后全局选中项已对齐到该会话的模型）。
            contextWindow = effectiveContextLength(boundModelOf(convId)?.second ?: settings.activeModel),
            compacted = compacted,
            dismissedLevel = dismissedSuggestionLevel(convId),
        )
    }

    /** 后台会话的事件只刷新它自己的数据，不打扰当前界面正显示的统计。 */
    private fun refreshContextStatsIfCurrent(convId: String) {
        if (convId == currentConversationId) refreshContextStats()
    }

    /**
     * 当前配置下新会话首条请求的静态前缀（系统提示词 + 全部可见工具声明）估算，与真实请求同源。
     * 重启恢复的检查点、分支重建的转录里没有 SystemMessage，退回估算时靠它补齐底数，
     * 否则数字只剩对话正文、远小于真实占用。
     */
    private fun staticContextPrefixTokens(convId: String): Int = runCatching {
        orchestrator.estimateStaticContextTokens(
            personaPrompt = personaPromptOf(personaForConversation(convId), convId),
            chatOnly = chatOnlyForConversation(convId),
            projectPrompt = projectPromptOf(convId),
        )
    }.getOrDefault(0)

    /** 上下文面板里的「压缩上下文」：与 /compact 共用同一套手动压缩逻辑。 */
    fun compactCurrentContext() {
        val convId = currentConversationId
        if (convId.isEmpty() || isRunning || compacting) return
        // 同步占位 compactingIds 再启动协程，避免点击后到协程开始之间的竞态窗口里还能再发消息。
        compactingIds = compactingIds + convId
        viewModelScope.launch { compactNow(convId, "") }
    }

    // ---- 会话树 ----

    /**
     * 跳到会话树上的某个节点并从那里继续：把当前分支指针移到该节点，聊天页只显示根到它的路径；
     * 下次发消息会作为它的子节点长出新分支，旧分支原样保留在树上。
     * 模型转录按新路径的纯文本消息重建（工具调用细节不还原）。
     */
    fun jumpToBranch(nodeId: Long) {
        val convId = currentConversationId
        if (convId.isEmpty() || isRunning || compacting) return
        val conv = conversations.firstOrNull { it.id == convId } ?: return
        if (conv.items.none { it.id == nodeId }) return
        if (conv.resolvedLeafId() == nodeId) return
        val target = conv.copy(activeLeafId = nodeId)
        val path = target.visibleItems()
        val rebuilt = rebuildTranscriptFromItems(path)
        val existing = agents[convId]
        if (existing != null) {
            val systemMessages = existing.state.messages.filterIsInstance<SystemMessage>()
            existing.state.messages = systemMessages + rebuilt
        } else {
            // 按新路径重建的转录是权威结果：标记已结算，后台补读不会再用旧检查点覆盖它。
            transcriptsSettled += convId
            restoredTranscripts[convId] = rebuilt
        }
        mutateConversation(convId) { c -> c.copy(activeLeafId = nodeId) }
        error = null
        flushPersist(convId)
        refreshContextStats()
    }

    /** 一条消息的同级分支（如多个候选回复 / 多个开场白）：当前是第几条、共几条。 */
    data class BranchSwipe(val index: Int, val count: Int)

    /** 当前会话里 [itemId] 所在同级分支（同一父节点 + 同 role）的序号与总数；只有一个分支时返回 null。 */
    fun branchSwipeInfo(itemId: Long): BranchSwipe? {
        val conv = conversations.firstOrNull { it.id == currentConversationId } ?: return null
        val item = conv.items.firstOrNull { it.id == itemId } ?: return null
        val siblings = conv.items.filter { it.parentId == item.parentId && it.role == item.role }.sortedBy { it.id }
        if (siblings.size <= 1) return null
        val index = siblings.indexOfFirst { it.id == itemId }
        if (index < 0) return null
        return BranchSwipe(index = index, count = siblings.size)
    }

    /** 左右切换同级分支（delta = -1 上一条 / +1 下一条，循环）：跳到目标分支最深处的叶子，保留该分支后续对话。 */
    fun switchSiblingBranch(itemId: Long, delta: Int) {
        if (isRunning || compacting) return
        val convId = currentConversationId
        val conv = conversations.firstOrNull { it.id == convId } ?: return
        val item = conv.items.firstOrNull { it.id == itemId } ?: return
        val siblings = conv.items.filter { it.parentId == item.parentId && it.role == item.role }.sortedBy { it.id }
        if (siblings.size <= 1) return
        val index = siblings.indexOfFirst { it.id == itemId }
        if (index < 0) return
        val target = siblings[Math.floorMod(index + delta, siblings.size)]
        val leaf = deepestLeafId(conv, target.id)
        jumpToBranch(leaf)
    }

    /**
     * 把根到 [nodeId] 的这条分支复制成一个新会话（原会话不受影响），并立刻切过去。
     * 新会话里的节点 id 重新分配，沿用同一棵树形父子关系；当前叶子就是 [nodeId] 对应的新节点。
     * 转录保留到 [nodeId] 为止的完整上下文（含末尾那条用户消息本身），新会话接着聊时模型能真正看到之前的内容。
     */
    fun forkToNewConversation(nodeId: Long): String? {
        if (isRunning || compacting) return null
        val src = conversations.firstOrNull { it.id == currentConversationId } ?: return null
        // 摘要态会话还没懒加载消息正文：先触发加载，避免把空 items 当成路径。
        if (!src.itemsLoaded) {
            ensureConversationLoaded(src.id)
            return null
        }
        val path = src.pathTo(nodeId)
        if (path.isEmpty()) return null
        val now = System.currentTimeMillis()
        val newId = "conv-${nextConversationSeq++}-$now"
        val idMap = HashMap<Long, Long>()
        val copied = path.map { item ->
            val fresh = nextId()
            idMap[item.id] = fresh
            item.copy(id = fresh, parentId = item.parentId?.let { idMap[it] }, pending = false, streamPhase = null)
        }
        val title = "分支 · ${src.title}".take(40)
        val folderId = src.folderId
        val ephemeral = src.ephemeral
        val created = Conversation(
            id = newId,
            title = title,
            items = copied,
            updatedAt = now,
            pinned = false,
            createdAt = now,
            folderId = folderId,
            projectId = src.projectId,
            activeLeafId = copied.lastOrNull()?.id,
            knowledgeBaseIds = src.knowledgeBaseIds,
            personaId = src.personaId,
            tags = src.tags,
            chatOnly = src.chatOnly,
            ephemeral = ephemeral,
        )
        transcriptsSettled += newId
        // 分叉点在用户消息上时也要保留这条用户消息：它是新会话可见历史的最后一轮，
        // 之后在这条消息上「重新生成 / 编辑 / 删除本轮」也要靠转录里的 user 边界来定位。
        restoredTranscripts[newId] = rebuildTranscriptFromItems(copied, includeTrailingUser = true)
        conversations = listOf(created) + conversations
        currentConversationId = newId
        // 分支会话沿用原会话用的模型（模型绑定跟着一起复制）。
        boundModelRef(src.id)?.let { bindConversationModel(newId, it.first, it.second) }
        newChatRequested = false
        error = null
        saveSelectedConversation()
        flushPersist(newId)
        // 从临时会话分叉出的分支同样是临时会话；原临时会话离开即弃（分支共用附件文件，保留仍被引用的路径）。
        if (ephemeral) {
            val keepPaths = copied.flatMapTo(HashSet()) { item -> item.attachments.flatMap { it.storagePaths } }
            discardEphemeralConversation(src, takeOverSelection = false, keepAttachmentPaths = keepPaths)
        }
        refreshContextStats()
        if (!ephemeral) showBranchCreated(newId, src)
        return newId
    }

    /** 弹出开启分支成功提示：说明对话已复制成新会话、原会话保留，并支持一键返回原会话。 */
    private fun showBranchCreated(newId: String, source: Conversation) {
        val ui = BranchCreatedUi(
            id = ++branchCreatedSeq,
            conversationId = newId,
            sourceConversationId = source.id,
            sourceTitle = source.title.ifBlank { "未命名对话" },
        )
        branchCreatedUi = ui
        branchCreatedDismissJob?.cancel()
        branchCreatedDismissJob = viewModelScope.launch {
            delay(BRANCH_CREATED_BANNER_MS)
            if (branchCreatedUi?.id == ui.id) {
                branchCreatedUi = null
                branchCreatedDismissJob = null
            }
        }
    }

    /** 收起开启分支提示条（点「知道了」/ 返回原会话 / 超时 / 切走会话时调用）。 */
    fun dismissBranchCreated() {
        branchCreatedDismissJob?.cancel()
        branchCreatedDismissJob = null
        branchCreatedUi = null
    }

    /** 点提示条上的「返回原会话」：收起提示并切回开启分支前的会话。 */
    fun returnToBranchSource() {
        val notice = branchCreatedUi ?: return
        dismissBranchCreated()
        if (conversations.any { it.id == notice.sourceConversationId }) {
            selectConversation(notice.sourceConversationId)
        }
    }

    /**
     * 用当前会话里的某条消息开新对话：不复制上下文、也不立刻建会话，而是回到新建页，
     * 把这条消息的正文放进新建页输入框，并把当前会话的配置（模式 / 人格 / 知识库 / 项目）带到新建页，
     * 让用户先调整别的参数再发送。发出的首条消息按这份配置创建新会话，它随即成为「上次新建会话的配置」。
     * 返回 false 表示当前不可用（不在会话里 / 消息未加载 / 没有可填入的文字）。
     */
    fun openNewChatWithMessage(nodeId: Long): Boolean {
        val convId = currentConversationId
        if (convId.isEmpty()) return false
        val conv = conversations.firstOrNull { it.id == convId } ?: return false
        if (!conv.itemsLoaded) {
            ensureConversationLoaded(convId)
            return false
        }
        val item = conv.items.firstOrNull { it.id == nodeId } ?: return false
        // 用户消息优先用气泡显示文本；模板展开的提示词只作兜底。助手 / 通知 / 命令输出直接取其文本。
        val text = item.text.trim().ifEmpty { item.prompt?.trim().orEmpty() }
        if (text.isEmpty()) return false

        openNewChatWithConfig(configOfConversation(conv), conv)
        // 复用撤回排队消息的回填通道：消息正文进入新建页输入框（与原有草稿合并）并聚焦。
        restoreComposerText(text)
        return true
    }

    /**
     * 复用某个已有会话的聊天配置（模式 / 人格 / 知识库 / 项目）开新对话：切到新建页并把该会话的配置带过去，
     * 可先调整别的参数再发送（与「用这条消息开新对话」同一套沿用提示条）。
     * 发出的首条消息按这份配置创建新会话；它随即成为「上次新建会话的配置」，之后新建页默认沿用它。
     * 返回 false 表示会话不存在。
     */
    fun reuseConversationConfig(conversationId: String): Boolean {
        val conv = conversations.firstOrNull { it.id == conversationId } ?: return false
        openNewChatWithConfig(configOfConversation(conv), conv)
        return true
    }

    /** 把某个已有会话的聊天配置整理成新建页可用的 [NewChatConfig]（失效引用剔除）。 */
    private fun configOfConversation(conv: Conversation): NewChatConfig = NewChatConfig(
        chatOnly = conv.chatOnly,
        personaId = conv.personaId?.takeIf { id -> allPersonas.any { it.id == id } }.orEmpty(),
        knowledgeBaseIds = conv.knowledgeBaseIds,
        projectId = conv.projectId?.takeIf { id -> projects.any { it.id == id } },
    )

    /** 把 [config] 带到新建页并弹出「沿用原会话配置」提示条（消息开新对话 / 复用聊天配置共用）。 */
    private fun openNewChatWithConfig(config: NewChatConfig, source: Conversation) {
        newChatCarryNotice = NewChatCarryNotice(
            id = ++newChatCarrySeq,
            sourceTitle = source.title.ifBlank { "未命名对话" },
        )
        enterNewChat(config)
    }

    /** 收起新建页沿用原会话配置的提示条（只收起提示，不改设置）。 */
    fun dismissNewChatCarryNotice() {
        newChatCarryNotice = null
    }

    /** 收起沿用提示（离开新建页 / 建成会话 / 用户在新建页改动配置时调用）。 */
    private fun dismissNewChatCarryState() {
        newChatCarryNotice = null
    }

    /** 用户在新建页主动改了设置：收起沿用提示，这次改动只作用于本次新建页。 */
    private fun clearNewChatCarryOnUserEdit() {
        if (newChatCarryNotice == null) return
        newChatCarryNotice = null
    }

    /** 把一份配置记成「上次新建会话的配置」：之后的建页默认整份沿用它（同时落盘，重启后仍生效）。 */
    private fun rememberLastNewChatConfig(config: NewChatConfig) {
        val clean = config.normalized()
        lastNewChatConfig = clean
        sessionPrefs.edit().putString(KEY_LAST_NEW_CHAT_CONFIG, clean.encode()).apply()
    }

    /** 剔除配置里已失效的引用：被删掉的人格回到默认人格，被删掉的项目回到未归属。 */
    private fun sanitizeNewChatConfig(config: NewChatConfig): NewChatConfig = config.copy(
        personaId = config.personaId.takeIf { id -> allPersonas.any { it.id == id } }.orEmpty(),
        projectId = config.projectId?.takeIf { id -> projects.any { it.id == id } },
    )

    /** 把一份配置套到新建页的待选状态（不切会话、不动模式开关快照）。 */
    private fun applyNewChatConfigToPending(config: NewChatConfig) {
        val clean = sanitizeNewChatConfig(config)
        pendingChatOnly = clean.chatOnly
        pendingPersonaId = clean.personaId
        pendingKnowledgeBaseIds = clean.knowledgeBaseIds
        pendingProjectId = clean.projectId
        orchestrationRevision++
    }

    /** 删除 / 归档 / 清空当前会话后回到新建页：收起沿用提示，按「上次新建会话的配置」重置待选值。 */
    private fun resetNewChatDraftToLastConfig() {
        dismissNewChatCarryState()
        applyNewChatConfigToPending(lastNewChatConfig)
    }

    // ---- 会话管理 ----

    /**
     * 新建会话：只把界面切到空白首屏；首条消息发出时才真正建条目。当前会话若在运行，继续留在后台跑完。
     * 新建页使用「上次新建会话的配置」（模式 / 人格 / 知识库 / 项目）；
     * [projectId] 非空（从项目页 / 主页项目筛选里新建）时项目归属以它为准；
     * [chatOnlyOverride] 非空（主界面按「任务 / 聊天」分页点新建）时对话模式以当前分页为准，
     * 同步写回「上次新建会话的配置」，让主界面分页与新建页模式保持一致。
     */
    fun newConversation(projectId: String? = null, chatOnlyOverride: Boolean? = null) {
        dismissNewChatCarryState()
        if (chatOnlyOverride != null) {
            rememberLastNewChatConfig(lastNewChatConfig.copy(chatOnly = chatOnlyOverride))
        }
        val config = if (projectId != null) lastNewChatConfig.copy(projectId = projectId) else lastNewChatConfig
        enterNewChat(config)
    }

    /**
     * 切到新建页首屏并应用 [config]（模式 / 人格 / 知识库 / 项目）。
     * 先记下离开前的模式：待选模式若与它不同，切到空会话时按模式快照存取开关（联网搜索 / 屏幕倾向）。
     */
    private fun enterNewChat(config: NewChatConfig) {
        val previousChatOnly = activeChatOnly
        applyNewChatConfigToPending(config)
        // 每次进入新建页都从普通会话开始；临时会话要在新建页右上角重新打开。
        pendingEphemeral = false
        // 用户主动开新对话：不等历史列表恢复完，首屏立刻可用（恢复协程也不会再自动跳回上次的会话）。
        newChatRequested = true
        switchConversation("", previousChatOnlyOverride = previousChatOnly)
        // 草稿工作台的终端 / Linux 沙盒工作目录跟着项目切换。
        workspaceStore.refreshProjectDir("")
    }

    /**
     * 系统小帮手（默认助理唤起界面）提交的提问：
     * 与主界面「新对话首屏发第一条消息」走同一条路径——先切到空会话，再由 [submit] 新建会话并立即发送，
     * 只额外给新会话打上「小帮手」标签。
     * 小帮手新会话默认（且固定）任务模式：不再沿用当前聊天会话 / 新建页待选模式；若当前是聊天模式，
     * 先恢复任务模式的开关快照（工具 / 联网 / 虚拟屏），让这一轮按任务模式生成（只作用于这一条会话，不改写「新对话待选模式」的持久偏好）。
     * 人格使用用户当前选择的人格（当前会话绑定的；空会话首屏即新建页待选人格），同样只作用于这一条会话。
     * 小帮手会话默认拥有后台虚拟屏（display）与前台（foreground）能力，手机操作规则默认按「倾向前台」生成（优先前台操作，可在小帮手设置里关掉；见 [ensureAgent] 与 [helperPromptOverrides]）。
     * 小帮手底部就是对话页同款输入框：输入区里已经挂好的附件、选好的知识库不能被切会话清掉，原样带进这一轮。
     */
    fun startSystemHelperTurn(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty() && pendingAttachments.isEmpty()) return
        // 系统小帮手是独立会话，不沿用新建页的临时会话开关。
        pendingEphemeral = false
        val carryKnowledge = selectedKnowledgeBaseIds
        // 人格跟随用户当前选择（当前会话绑定的人格；空会话首屏即新建页待选人格）；不改变新建页的待选配置。
        val helperPersonaId = activePersona?.id.orEmpty()
        // 系统小帮手 / 计划任务等自动会话不归入用户当前选中的项目。
        pendingProjectId = null
        if (currentConversationId.isNotEmpty()) switchConversation("", clearInput = false)
        // 切空会话后 activeChatOnly 是新建页待选模式；小帮手固定任务模式，若当前是聊天模式，
        // 先把工具 / 联网 / 虚拟屏开关恢复到任务模式的快照，新建的任务会话就能按任务模式直接开跑。
        if (activeChatOnly) restoreModeSwitches(false)
        // 空会话首屏的待选知识库沿用刚才输入区里的选择，createConversation 时带入新会话。
        setSelectedKnowledgeBases(carryKnowledge)
        submit(
            trimmed,
            interrupt = false,
            originTag = ConversationTags.SYSTEM_HELPER,
            chatOnlyOverride = false,
            personaIdOverride = helperPersonaId,
        )
    }

    // ---- 实时语音操控模式（独立模式：不是会话、不写会话历史、不进聊天气泡） ----

    /** 前台屏幕工具（group = foreground）的 AgentTool；语音操控模式只下发这一个工具。 */
    internal fun voiceControlForegroundTool(): AgentTool? =
        deviceTools.firstOrNull { it.tool.name == "foreground" }?.tool

    /** 当前选中的模型是否可用（有服务商 + 模型 + API Key）。 */
    internal fun voiceControlModelReady(): Boolean =
        settings.activeProvider?.let { it.apiKey.isNotBlank() } == true && settings.activeModel != null

    /**
     * 为实时语音操控模式创建一个独立的 [Agent]：
     * - 不是会话：不进 conversations / agents，不产生聊天气泡，不落盘；
     * - 用当前选中的模型、当前思考强度、加速模式流式请求，每步请求前对齐设置变化；
     * - 只下发调用方给的工具（前台屏幕工具 foreground），不挂 tool_search / subagent / 会话压缩；
     * - 上下文只在这个模式内滚动保留（[pruneVoiceControlContext]），退出模式即丢弃。
     */
    internal fun createVoiceControlAgent(systemPrompt: String, tools: List<AgentTool>): Agent {
        return Agent(
            AgentOptions(
                initialState = AgentInitialState(
                    systemPrompt = systemPrompt,
                    model = modelForConversation(null),
                    thinkingLevel = effectiveThinkingLevel(settings),
                    tools = tools,
                ),
                streamFn = HedgedStreamFn(provider, enabled = { settings.speedMode }),
                getApiKey = { settings.activeProvider?.apiKey ?: "" },
                prepareRequest = { requestContext, _ ->
                    val fresh = modelForConversation(null)
                    val freshThinking = effectiveThinkingLevel(settings)
                    val modelChanged = fresh != requestContext.model
                    val thinkingChanged = freshThinking != requestContext.thinkingLevel
                    if (!modelChanged && !thinkingChanged) {
                        null
                    } else {
                        AgentRequestUpdate(
                            model = if (modelChanged) fresh else null,
                            thinkingLevel = if (thinkingChanged) freshThinking else null,
                        )
                    }
                },
                transformContext = { messages, _ -> pruneVoiceControlContext(messages) },
                toolExecution = ToolExecutionMode.SEQUENTIAL,
                repeatToolBreaker = RepeatToolBreakerConfig(),
            ),
        )
    }

    /** 语音操控独立 Agent 的上下文瘦身：旧工具结果截断 + 超限时从最早的整轮（UserMessage 边界）开始丢。 */
    private fun pruneVoiceControlContext(messages: List<AgentMessage>): List<AgentMessage> {
        val system = messages.firstOrNull() as? SystemMessage
        var rest = if (system != null) messages.drop(1) else messages
        rest = rest.mapIndexed { index, message ->
            if (message is ToolResultMessage && index < rest.size - 4) {
                message.copy(content = message.content.map { block ->
                    if (block is TextContent && block.text.length > 900) {
                        TextContent(block.text.take(900) + "\n…(较早的工具输出已截断)")
                    } else {
                        block
                    }
                })
            } else {
                message
            }
        }
        fun roughChars(list: List<AgentMessage>): Int = list.sumOf { message ->
            when (message) {
                is AssistantMessage -> message.content.sumOf { block ->
                    when (block) {
                        is TextContent -> block.text.length
                        is ThinkingContent -> block.thinking.length
                        else -> 64
                    }
                }
                is ToolResultMessage -> message.content.sumOf { block ->
                    when (block) {
                        is TextContent -> block.text.length
                        else -> 64
                    }
                }
                is SystemMessage -> message.content.length
                else -> 64
            }
        }
        while (rest.size > 4 && roughChars(rest) > 40_000) {
            val nextUser = rest.drop(1).indexOfFirst { it is UserMessage }
            if (nextUser < 0) break
            rest = rest.drop(nextUser + 1)
        }
        return if (system != null) listOf(system) + rest else rest
    }

    /**
     * 计划任务到点执行入口（由 PlannedTaskRunner 在主线程调用）：
     * 等本地历史恢复完成后，用任务内容新建一条独立会话并跑一轮——不切换用户当前会话，也不打断其他正在运行的会话。
     * [onFinished] 保证恰好回调一次：启动前校验失败立即回报；正常开跑后在一轮收尾（[completeTurn]）时回报。
     */
    fun startPlannedTaskTurn(taskTitle: String, prompt: String, onFinished: (PlannedTaskTurnResult) -> Unit) {
        val cleanPrompt = prompt.trim()
        // 保证 onFinished 恰好回调一次：正常收尾 / 启动前校验失败 / 启动途中抛异常都会回报，
        // 否则 PlannedTaskRunner 的 inFlight / 唤醒锁 / 执行记录会卡在「运行中」，这个任务之后再也不触发。
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val once: (PlannedTaskTurnResult) -> Unit = { result ->
            if (finished.compareAndSet(false, true)) onFinished(result)
        }
        var plannedConvId: String? = null
        viewModelScope.launch {
            try {
                while (!restoreDone) delay(30)
                if (cleanPrompt.isEmpty()) {
                    once(PlannedTaskTurnResult("", "", failed = true, error = "任务内容为空"))
                    return@launch
                }
                val activeProvider = settings.activeProvider
                val activeModel = settings.activeModel
                val configError = when {
                    activeProvider == null || activeModel == null -> "请先在 设置 → 模型 → 提供商 里添加服务商和模型"
                    activeProvider.apiKey.isBlank() -> "请先在 设置 → 模型 → 提供商 里填写 API Key"
                    else -> null
                }
                if (configError != null) {
                    once(PlannedTaskTurnResult("", "", failed = true, error = configError))
                    return@launch
                }
                val convId = createPlannedTaskConversation(taskTitle, cleanPrompt)
                plannedConvId = convId
                plannedTaskWatchers[convId] = once
                val userId = nextId()
                mutateConversation(convId) { conv ->
                    conv.appendNode(ChatItem(userId, "user", cleanPrompt, prompt = cleanPrompt))
                        .copy(updatedAt = System.currentTimeMillis())
                }
                flushPersist(convId)
                                runCatching { launchTurn(convId, promptText = cleanPrompt, continueRun = false) }
                // 极端情况下 launchTurn 没能真正开跑（例如同会话被判定为运行中 / 压缩中）：立刻按失败回报，避免任务永远停在「运行中」。
                if (plannedTaskWatchers[convId] != null && convId !in runningConversationIds) {
                    plannedTaskWatchers.remove(convId)?.invoke(
                        PlannedTaskTurnResult(convId, "", failed = true, error = "任务未能启动"),
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                // 会话已建但还没交给 launchTurn：收掉挂着的 watcher，避免残留。
                plannedConvId?.let { plannedTaskWatchers.remove(it) }
                once(
                    PlannedTaskTurnResult(
                        conversationId = plannedConvId.orEmpty(),
                        text = "",
                        failed = true,
                        error = t.message?.takeIf { it.isNotBlank() } ?: "任务启动失败",
                    ),
                )
            }
        }
    }

    /**
     * 外部 MCP 工具 vapor_task 的执行入口：新建一条独立会话「MCP 任务 · <摘要>」并跑一轮（复用现有单会话运行管线）。
     * [onReady] 恰好回调一次：会话创建成功给出 convId，或启动前校验失败给出 error；[onFinished] 在轮次收尾时回调一次。
     */
    fun startMcpTaskTurn(
        taskTitle: String,
        prompt: String,
        onReady: (convId: String, error: String?) -> Unit,
        onFinished: (PlannedTaskTurnResult) -> Unit,
    ) {
        val cleanPrompt = prompt.trim()
        val readySent = java.util.concurrent.atomic.AtomicBoolean(false)
        val ready: (String, String?) -> Unit = { convId, err ->
            if (readySent.compareAndSet(false, true)) runCatching { onReady(convId, err) }
        }
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val once: (PlannedTaskTurnResult) -> Unit = { result ->
            if (finished.compareAndSet(false, true)) runCatching { onFinished(result) }
        }
        var taskConvId: String? = null
        viewModelScope.launch {
            try {
                while (!restoreDone) delay(30)
                if (cleanPrompt.isEmpty()) {
                    val msg = "任务内容为空"
                    ready("", msg)
                    once(PlannedTaskTurnResult("", "", failed = true, error = msg))
                    return@launch
                }
                val activeProvider = settings.activeProvider
                val activeModel = settings.activeModel
                val configError = when {
                    activeProvider == null || activeModel == null -> "请先在 设置 → 模型 → 提供商 里添加服务商和模型"
                    activeProvider.apiKey.isBlank() -> "请先在 设置 → 模型 → 提供商 里填写 API Key"
                    else -> null
                }
                if (configError != null) {
                    ready("", configError)
                    once(PlannedTaskTurnResult("", "", failed = true, error = configError))
                    return@launch
                }
                val convId = createMcpTaskConversation(taskTitle, cleanPrompt)
                taskConvId = convId
                plannedTaskWatchers[convId] = once
                val userId = nextId()
                mutateConversation(convId) { conv ->
                    conv.appendNode(ChatItem(userId, "user", cleanPrompt, prompt = cleanPrompt))
                        .copy(updatedAt = System.currentTimeMillis())
                }
                flushPersist(convId)
                ready(convId, null)
                                runCatching { launchTurn(convId, promptText = cleanPrompt, continueRun = false) }
                if (plannedTaskWatchers[convId] != null && convId !in runningConversationIds) {
                    plannedTaskWatchers.remove(convId)?.invoke(
                        PlannedTaskTurnResult(convId, "", failed = true, error = "任务未能启动"),
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                taskConvId?.let { plannedTaskWatchers.remove(it) }
                val msg = t.message?.takeIf { it.isNotBlank() } ?: "任务启动失败"
                ready(taskConvId.orEmpty(), msg)
                once(PlannedTaskTurnResult(taskConvId.orEmpty(), "", failed = true, error = msg))
            }
        }
    }

    /** 给 MCP 任务新建独立会话「MCP 任务 · <摘要>」：不切换用户当前会话，也不绑定人格 / 知识库。 */
    private fun createMcpTaskConversation(taskTitle: String, prompt: String): String {
        val now = System.currentTimeMillis()
        val id = "conv-${nextConversationSeq++}-$now"
        val base = taskTitle.trim().ifBlank { prompt.lineSequence().firstOrNull().orEmpty().trim().take(20) }
        val title = "MCP 任务 · ${base.ifBlank { "外部任务" }}".take(40)
        conversations = listOf(
            Conversation(
                id = id,
                title = title,
                items = emptyList(),
                updatedAt = now,
                pinned = false,
                createdAt = now,
                tags = emptyList(),
                chatOnly = false,
            ),
        ) + conversations
        return id
    }

    /** 取消指定会话正在跑的一轮（外部 MCP vapor_task_cancel 用）。 */
    fun abortConversation(convId: String) {
        abortTurn(convId)
    }

    /** 指定会话最近一条助手消息的工具步骤数（vapor_task 返回的 steps）。 */
    fun mcpTaskSteps(convId: String): Int {
        val conv = conversations.firstOrNull { it.id == convId } ?: return 0
        return conv.visibleItems().lastOrNull { it.role == "assistant" }?.tools?.size ?: 0
    }

    /** 给计划任务新建一条独立会话：不切换 [currentConversationId]，用户正在看 / 正在聊的会话不受影响。 */
    private fun createPlannedTaskConversation(taskTitle: String, prompt: String): String {
        val now = System.currentTimeMillis()
        val id = "conv-${nextConversationSeq++}-$now"
        val base = taskTitle.trim().ifBlank { prompt.lineSequence().firstOrNull().orEmpty().trim().take(20) }
        val title = "计划 · ${base.ifBlank { "计划任务" }}".take(40)
        conversations = listOf(
            Conversation(
                id = id,
                title = title,
                items = emptyList(),
                updatedAt = now,
                pinned = false,
                createdAt = now,
                tags = ConversationTags.normalize(listOf(ConversationTags.PLANNED_TASK)),
                chatOnly = false,
            ),
        ) + conversations
        return id
    }

    /**
     * 选择会话：只切换界面显示哪一份会话，**不中止**原来那一轮。
     * 之前会话的 AI 继续在后台流式输出 / 调工具，跑完后结果照常写回它自己的消息列表，侧边栏一直用流光标着它仍在执行。
     */
    fun selectConversation(id: String) {
        if (id == currentConversationId) {
            // 同一条会话再次点击：若它还停在摘要态（或上次加载失败），重试懒加载。
            if (id.isNotEmpty()) ensureConversationLoaded(id)
            return
        }
        switchConversation(id)
    }

    // ---- 临时会话（离开即弃） ----

    /** 新建页右上角「临时会话」开关：只作用于尚未发消息的新建页；开启后首条消息建出的会话即临时会话。 */
    fun updatePendingEphemeral(enabled: Boolean) {
        if (currentConversationId.isNotEmpty()) return
        if (pendingEphemeral == enabled) return
        pendingEphemeral = enabled
    }

    /** 当前会话是否为临时会话（离开即弃、不落库）。 */
    val currentConversationEphemeral: Boolean
        get() = currentConversationId.isNotEmpty() &&
            conversations.firstOrNull { it.id == currentConversationId }?.ephemeral == true

    /** 对话页下拉里的「临时会话」开关关闭：临时会话转为普通会话并立即落库，离开后不再丢弃。 */
    fun closeEphemeralSession() {
        val id = currentConversationId
        if (id.isEmpty()) return
        val conv = conversations.firstOrNull { it.id == id } ?: return
        if (!conv.ephemeral) return
        conversations = conversations.map { if (it.id == id) it.copy(ephemeral = false) else it }
        flushPersist(id)
    }

    /**
     * 回到主界面（离开对话页 / 新建页）：
     * - 尚未发出的临时会话开关取消；
     * - 当前若是临时会话，离开即弃：中止运行并直接丢弃（不落库、不进主列表 / 回收站）。
     */
    fun onMainListOpened() {
        pendingEphemeral = false
        val id = currentConversationId
        if (id.isEmpty()) return
        val conv = conversations.firstOrNull { it.id == id } ?: return
        if (conv.ephemeral) discardEphemeralConversation(conv)
    }

    /**
     * 切换当前会话。[clearInput] 为 false 时保留输入区里尚未发送的附件（小帮手唤起时用：
     * 底部用的是对话页同款输入框，用户挂好的附件要跟着首条消息带进新建的小帮手会话）。
     * [previousChatOnlyOverride] 用于进入新建页时：调用方在改写待选配置前先记下离开前的模式（默认取当前 activeChatOnly）。
     */
    private fun switchConversation(
        id: String,
        clearInput: Boolean = true,
        previousChatOnlyOverride: Boolean? = null,
    ) {
        val previousChatOnly = previousChatOnlyOverride ?: activeChatOnly
        // 临时会话离开即弃：切到别的会话 / 新建对话后立刻丢弃刚离开的临时会话（不落库、不进主列表）。
        val leavingId = currentConversationId
        val leavingEphemeral = if (leavingId.isNotEmpty() && leavingId != id) {
            conversations.firstOrNull { it.id == leavingId && it.ephemeral }
        } else {
            null
        }
        // 离开新建页：收起沿用原会话配置的提示条（下次进新建页会按「上次新建会话的配置」重置待选值）。
        if (id.isNotEmpty()) dismissNewChatCarryState()
        // 边生成边朗读只服务用户正在看的会话：切走时立刻停掉离开会话这一轮的实时播报（声音 +「正在朗读」状态），
        // 它之后在后台跑完也不再出声；若切回来时该轮刚结束且自动朗读仍开着，会按整段朗读补读。
        val leaving = activeTurns[currentConversationId]
        val leavingOwner = leaving?.liveSpeechOwner
        if (leaving != null && leavingOwner != null) {
            leaving.liveSpeechOwner = null
            leaving.liveSpeakToken = null
            voice.cancelLiveSpeak(leavingOwner)
        }
        currentConversationId = id
        // 每个会话用自己记住的模型：切到某个会话就把全局选中项对齐回它自己的模型
        // （还没绑定过的旧会话 / 新会话先绑到当前选中项）。新建页（id 为空）保持当前选中项。
        if (id.isNotEmpty()) syncConversationModelSelection(id)
        // 开启分支提示只属于刚建出的那个新会话：切到别的会话就收起，避免之后切回来又看到过期提示。
        if (branchCreatedUi != null && branchCreatedUi?.conversationId != id) dismissBranchCreated()
        // 切到某个已有会话就不再算「用户点了新建对话」，恢复协程可以照常恢复其他状态。
        if (id.isNotEmpty()) {
            newChatRequested = false
            pendingEphemeral = false
        }
        saveSelectedConversation()
        // 聊天会话 ↔ 任务会话：恢复目标模式记住的 工具能力 / 联网搜索 / 虚拟屏 开关（并记下离开模式的当前状态）。
        syncModeSwitchesAfterConversationSwitch(previousChatOnly)
        error = null
        // 排队消息与撤回回填都归各自会话所有：切走不丢，切回来还在；只清掉属于上一个输入框的一次性回填请求。
        queueRecall = null
        if (clearInput) clearPendingAttachments()
        refreshContextStats()
        // 摘要态会话在这里开始懒加载消息正文；加载完成后会再次刷新上下文统计。
        if (id.isNotEmpty()) ensureConversationLoaded(id)
        // 切到新会话的选中态与模式同步都处理完后，再清理刚离开的临时会话。
        if (leavingEphemeral != null) discardEphemeralConversation(leavingEphemeral, takeOverSelection = false)
    }

    /** 中止指定会话正在跑的一轮（删除会话 / 插话打断用）；与停止按钮同一套收尾。 */
    private fun abortTurn(convId: String) {
        val turn = activeTurns[convId]
        if (turn != null) {
            turn.stopRequested = true
            turn.agent.abort()
        } else if (convId in runningConversationIds) {
            // 异常残留：没有可中止轮次却还标着运行中，直接把运行标记复位，保证后续操作不会被永久锁住。
            runningConversationIds = runningConversationIds - convId
            ConversationRunState.setRunning(convId, false)
            workspaceStore.setRunning(convId, false)
            if (activeTurns.isEmpty()) stopRunService()
        }
    }

    fun renameConversation(id: String, title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        mutateConversation(id) { it.copy(title = trimmed) }
        flushPersist(id)
    }

    fun togglePinConversation(id: String) {
        mutateConversation(id) { it.copy(pinned = !it.pinned) }
        flushPersist(id)
    }

    // ---- 会话文件夹 ----

    private var nextFolderSeq = 1

    /** 新建文件夹并返回它；名称为空返回 null。 */
    fun createFolder(name: String): ConversationFolder? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val now = System.currentTimeMillis()
        val folder = ConversationFolder(
            id = "folder-${nextFolderSeq++}-$now",
            name = trimmed,
            createdAt = now,
            updatedAt = now,
        )
        folders = folders + folder
        viewModelScope.launch {
            withContext(persistDispatcher) {
                vaporStore.saveFolder(
                    com.pencilcore.vapor.data.FolderRecord(
                        id = folder.id,
                        name = folder.name,
                        createdAt = folder.createdAt,
                        updatedAt = folder.updatedAt,
                    ),
                )
            }
        }
        return folder
    }

    fun renameFolder(folderId: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || folders.none { it.id == folderId }) return
        val now = System.currentTimeMillis()
        folders = folders.map { if (it.id == folderId) it.copy(name = trimmed, updatedAt = now) else it }
        viewModelScope.launch {
            withContext(persistDispatcher) { vaporStore.renameFolder(folderId, trimmed, now) }
        }
    }

    /** 删除文件夹：其下会话只移回根目录（folderId 置 null），会话与消息保留。 */
    fun deleteFolder(folderId: String) {
        if (folders.none { it.id == folderId }) return
        folders = folders.filterNot { it.id == folderId }
        val affected = conversations.filter { it.folderId == folderId }.map { it.id }
        if (affected.isNotEmpty()) {
            conversations = conversations.map { conv ->
                if (conv.folderId == folderId) conv.copy(folderId = null) else conv
            }
            affected.forEach { flushPersist(it) }
        }
        viewModelScope.launch {
            withContext(persistDispatcher) { vaporStore.deleteFolder(folderId) }
        }
    }

    // ---- 项目 / 专案 ----

    /** 该会话/草稿 key 对应的项目 id：草稿首屏读 [pendingProjectId]，已建会话读会话归属。 */
    private fun projectIdForWorkspace(key: String): String? =
        if (key.isBlank()) pendingProjectId else findProjectIdForConversation(key)

    private fun findProjectIdForConversation(convId: String): String? {
        val conv = conversations.firstOrNull { it.id == convId }
            ?: archivedConversations.firstOrNull { it.id == convId }
            ?: trashedConversations.firstOrNull { it.id == convId }
        return conv?.projectId?.takeIf { it.isNotBlank() }
    }

    /** 会话所属项目；未归属或项目已删除时返回 null。 */
    fun projectForConversation(convId: String): Project? =
        findProjectIdForConversation(convId)?.let { id -> projects.firstOrNull { it.id == id } }

    /** 当前会话（含首屏草稿）所属项目。 */
    val activeProject: Project?
        get() = if (currentConversationId.isEmpty()) {
            projects.firstOrNull { it.id == pendingProjectId }
        } else {
            projectForConversation(currentConversationId)
        }

    /** 项目指令段：项目名、说明、工作目录以及用户写的项目指令。 */
    fun projectPromptOf(convId: String): String {
        // 草稿首屏（convId 为空）按待选项目解析，与 [activeProject] 一致：
        // 新建页的拼装预览 / token 估算要算上 Project 段，否则发出首条消息后系统提示凭空多一段。
        val project = if (convId.isEmpty()) {
            projects.firstOrNull { it.id == pendingProjectId }
        } else {
            projectForConversation(convId)
        } ?: return ""
        return buildString {
            append("Project: ").append(project.icon).append(' ').append(project.name).append('\n')
            if (project.description.isNotBlank()) {
                append("Description: ").append(project.description.trim()).append('\n')
            }
            append("Project folder: files/projects/").append(project.id).append("/\n")
            append("The Android terminal starts in this project folder; in the Linux sandbox it is mounted at /root/workspace. Save project deliverables there so they persist across conversations in this project.\n")
            if (project.instructions.isNotBlank()) {
                append("Project instructions (specific to this project; follow them in every conversation and let them take precedence over general persona/style defaults when they conflict):\n")
                append(project.instructions.trim()).append('\n')
            }
        }.trim()
    }

    /** 项目编辑 / 移动会话后刷新该项目所有活跃 Agent 的系统提示。 */
    private fun refreshProjectPromptForProject(projectId: String) {
        val convIds = (conversations + archivedConversations + trashedConversations)
            .filter { it.projectId == projectId }
            .map { it.id }
        for (convId in convIds) refreshProjectPromptForConversation(convId)
    }

    private fun refreshProjectPromptForConversation(convId: String) {
        val agent = agents[convId] ?: return
        runCatching {
            orchestrator.refreshSystemPrompt(
                agent,
                personaPrompt = personaPromptOf(personaForConversation(convId), convId),
                projectPrompt = projectPromptOf(convId),
            )
        }
    }

    /** 新建项目（同时创建独立文件夹），返回新项目；名称为空返回 null。 */
    fun createProject(
        name: String,
        icon: String = "📁",
        description: String = "",
        instructions: String = "",
    ): Project? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val now = System.currentTimeMillis()
        val id = projectStore.newProjectId(now)
        val cleanIcon = icon.trim().ifEmpty { "📁" }
        val project = Project(
            id = id,
            name = trimmed,
            icon = cleanIcon,
            description = description.trim(),
            instructions = instructions.trim(),
            createdAt = now,
            updatedAt = now,
        )
        runCatching { projectStore.directory(id) }
        projects = (listOf(project) + projects).sortedByDescending { it.updatedAt }
        projectFiles = projectFiles + (id to emptyList())
        persistProject(project)
        return project
    }

    /** 编辑项目名称 / 图标 / 说明 / 项目指令；项目指令立即刷新到该项目的已有会话。 */
    fun updateProject(
        projectId: String,
        name: String,
        icon: String,
        description: String,
        instructions: String,
    ): Project? {
        val current = projects.firstOrNull { it.id == projectId } ?: return null
        val trimmedName = name.trim().ifEmpty { current.name }
        val now = System.currentTimeMillis()
        val updated = current.copy(
            name = trimmedName,
            icon = icon.trim().ifEmpty { "📁" },
            description = description.trim(),
            instructions = instructions.trim(),
            updatedAt = now,
        )
        projects = projects.map { if (it.id == projectId) updated else it }.sortedByDescending { it.updatedAt }
        persistProject(updated)
        refreshProjectPromptForProject(projectId)
        return updated
    }

    private fun touchProject(projectId: String) {
        val current = projects.firstOrNull { it.id == projectId } ?: return
        val updated = current.copy(updatedAt = System.currentTimeMillis())
        projects = projects.map { if (it.id == projectId) updated else it }.sortedByDescending { it.updatedAt }
        persistProject(updated)
    }

    private fun persistProject(project: Project) {
        viewModelScope.launch {
            withContext(persistDispatcher) {
                runCatching {
                    vaporStore.saveProject(
                        ProjectRecord(
                            id = project.id,
                            name = project.name,
                            icon = project.icon,
                            description = project.description,
                            instructions = project.instructions,
                            createdAt = project.createdAt,
                            updatedAt = project.updatedAt,
                        ),
                    )
                }
            }
        }
    }

    /**
     * 删除项目：项目内会话只解除归属（projectId 置 null），会话与消息完整保留。
     * [deleteFiles] 为 true 时同时删除项目独立文件夹与项目文件索引；默认保留文件夹。
     */
    fun deleteProject(projectId: String, deleteFiles: Boolean = false) {
        if (projects.none { it.id == projectId }) return
        projects = projects.filterNot { it.id == projectId }
        projectFiles = projectFiles - projectId
        if (pendingProjectId == projectId) pendingProjectId = null
        // 「上次新建会话的配置」里若记着这个项目，一并清掉（下次新建页不再尝试归属已删项目）。
        if (lastNewChatConfig.projectId == projectId) rememberLastNewChatConfig(lastNewChatConfig.copy(projectId = null))
        val affected = (conversations + archivedConversations + trashedConversations)
            .filter { it.projectId == projectId }
            .map { it.id }
        if (affected.isNotEmpty()) {
            conversations = conversations.map { if (it.projectId == projectId) it.copy(projectId = null) else it }
            archivedConversations = archivedConversations.map { if (it.projectId == projectId) it.copy(projectId = null) else it }
            trashedConversations = trashedConversations.map { if (it.projectId == projectId) it.copy(projectId = null) else it }
        }
        affected.forEach { convId ->
            flushPersist(convId)
            workspaceStore.refreshProjectDir(convId)
            refreshProjectPromptForConversation(convId)
        }
        viewModelScope.launch {
            withContext(persistDispatcher) { runCatching { vaporStore.deleteProject(projectId) } }
            if (deleteFiles) {
                withContext(Dispatchers.IO) { runCatching { projectStore.deleteProjectDir(projectId) } }
                withContext(Dispatchers.Main) { projectFiles = projectFiles - projectId }
            }
        }
        orchestrationRevision++
    }

    /** 把会话移入项目，projectId 为 null 时移出项目（回到未归属）。 */
    fun moveConversationToProject(conversationId: String, projectId: String?) {
        val conv = findConversationAnywhere(conversationId) ?: return
        // 临时会话不参与项目归属。
        if (conv.ephemeral) return
        val target = projectId?.takeIf { id -> projects.any { it.id == id } }
        if (conv.projectId == target) return
        conversations = conversations.map { if (it.id == conversationId) it.copy(projectId = target) else it }
        archivedConversations = archivedConversations.map { if (it.id == conversationId) it.copy(projectId = target) else it }
        trashedConversations = trashedConversations.map { if (it.id == conversationId) it.copy(projectId = target) else it }
        flushPersist(conversationId)
        workspaceStore.refreshProjectDir(conversationId)
        refreshProjectPromptForConversation(conversationId)
        if (projects.isNotEmpty() && target != null) touchProject(target)
        orchestrationRevision++
    }

    /** 重新扫描项目文件夹（终端 / 模型可能在磁盘上增删了文件），更新界面文件清单。 */
    fun refreshProjectFiles(projectId: String) {
        if (projects.none { it.id == projectId }) return
        viewModelScope.launch {
            val files = withContext(Dispatchers.IO) {
                runCatching { projectStore.syncFiles(projectId) }.getOrDefault(emptyList())
            }
            if (projects.any { it.id == projectId }) projectFiles = projectFiles + (projectId to files)
        }
    }

    /** 通过系统文件选择器导入文件到项目根目录；完成后回调（主线程）。 */
    fun importProjectFiles(
        projectId: String,
        uris: List<Uri>,
        onDone: (ProjectImportResult?) -> Unit = {},
    ) {
        if (uris.isEmpty() || projects.none { it.id == projectId }) {
            onDone(null)
            return
        }
        if (projectImportingId != null) {
            onDone(null)
            return
        }
        projectImportingId = projectId
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    runCatching { projectStore.importUris(projectId, uris) }.getOrNull()
                }
                val files = withContext(Dispatchers.IO) {
                    runCatching { projectStore.syncFiles(projectId) }.getOrDefault(emptyList())
                }
                if (projects.any { it.id == projectId }) {
                    projectFiles = projectFiles + (projectId to files)
                    touchProject(projectId)
                }
                onDone(result)
            } finally {
                projectImportingId = null
            }
        }
    }

    /** 删除项目文件夹里的单个文件。 */
    fun deleteProjectFile(projectId: String, fileId: String) {
        viewModelScope.launch {
            val files = withContext(Dispatchers.IO) {
                runCatching {
                    projectStore.deleteFile(projectId, fileId)
                    projectStore.syncFiles(projectId)
                }.getOrDefault(emptyList())
            }
            if (projects.any { it.id == projectId }) {
                projectFiles = projectFiles + (projectId to files)
                touchProject(projectId)
            }
        }
    }

    /** 首屏空会话时的待选知识库（首条消息创建会话时带入）；默认取「上次新建会话的配置」。 */
    private var pendingKnowledgeBaseIds by mutableStateOf(lastNewChatConfig.knowledgeBaseIds)

    /** 当前会话选中的知识库 id（空会话时取待选值）。 */
    val selectedKnowledgeBaseIds: List<String>
        get() = conversations.firstOrNull { it.id == currentConversationId }?.knowledgeBaseIds ?: pendingKnowledgeBaseIds

    /** 设置当前会话（或首屏空会话）的知识库选择；写回会话并持久化。 */
    fun setSelectedKnowledgeBases(ids: List<String>) {
        val clean = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val convId = currentConversationId
        if (convId.isEmpty() || conversations.none { it.id == convId }) {
            if (pendingKnowledgeBaseIds == clean) return
            // 在新建页主动改知识库：收起沿用原会话的提示，这次选择只作用于本次新建页。
            if (currentConversationId.isEmpty()) clearNewChatCarryOnUserEdit()
            pendingKnowledgeBaseIds = clean
            return
        }
        val conv = conversations.firstOrNull { it.id == convId } ?: return
        if (conv.knowledgeBaseIds == clean) return
        mutateConversation(convId) { it.copy(knowledgeBaseIds = clean) }
        flushPersist(convId)
    }

    // ---- 人格 ----

    /** 指定会话（"" 表示空会话首屏）当前应使用的人格；绑定的 id 已失效时返回 null。自定义人格与内置预设人格都可以被绑定。 */
    fun personaForConversation(convId: String): Persona? {
        if (convId.isEmpty()) return allPersonas.firstOrNull { it.id == pendingPersonaId }
        val conv = conversations.firstOrNull { it.id == convId } ?: return null
        return conv.personaId?.let { pid -> allPersonas.firstOrNull { it.id == pid } }
    }

    /** 当前会话 / 空会话首屏使用的人格（首屏读待选人格）。 */
    val activePersona: Persona?
        get() = personaForConversation(currentConversationId)

    /** 把人格格式化成注入系统提示词的 Persona 段正文；没有设定内容时返回空串。预设/全局覆盖提示词追加在末尾并声明优先。 */
    private fun personaPromptOf(persona: Persona?, convId: String = currentConversationId): String {
        // 选的是「默认人格」（persona == null）且用户改过默认人格设定时，把这份自定义设定当成普通人格来拼 Persona 段。
        val effective = persona ?: defaultPersona
        val globalOverride = personaOverrides.globalPrompt
        // 只有预设人格（id = preset:<预设id>）会带上该预设自己的覆盖提示词；自定义人格 / 默认人格只吃全局覆盖。
        val presetOverride = PersonaStore.presetIdOf(effective?.id)
            ?.let { presetId -> personaOverrides.presetPrompts[presetId] }
            .orEmpty()
        if (effective == null && globalOverride.isBlank()) return ""
        // 系统提示里的人格段必须跨轮稳定：宏按确定性哈希展开（不掷随机），世界书移出系统提示（见 composeRoleplayPrompt）。
        val ctx = macroContextFor(effective, convId, deterministic = true)
        return buildPersonaPrompt(
            effective,
            ctx = ctx,
            userPersona = userPersona,
            overridePrompt = presetOverride,
            globalOverride = globalOverride,
        )
    }

    /** 当前会话的宏上下文：角色名取人格名，用户名取用户人设，变量表按会话隔离，并让 {{setvar}} 写回。 */
    private fun macroContextFor(persona: Persona?, convId: String, deterministic: Boolean = false): MacroContext {
        val key = convId.ifEmpty { "__pending__" }
        val vars = roleplayVars.computeIfAbsent(key) { java.util.concurrent.ConcurrentHashMap() }
        return MacroContext(
            charName = persona?.name?.trim().orEmpty(),
            userName = userPersona.displayName,
            vars = vars,
            deterministic = deterministic,
        )
    }

    /** 按最近消息（扫描深度 loreScanDepth）触发当前人格的世界书条目。 */
    private fun activateLore(persona: Persona?, convId: String, extraText: String): WorldInfoEngine.Result? {
        if (persona == null || persona.lorebook.isEmpty()) return null
        val conv = conversations.firstOrNull { it.id == convId }
        val depth = persona.loreScanDepth.coerceIn(1, 50)
        val recent = conv?.visibleItems().orEmpty()
            .filter { it.role == "user" || it.role == "assistant" }
            .takeLast(depth)
            .map { (it.prompt ?: it.text).ifBlank { it.text } }
            .filter { it.isNotBlank() }
        // 片段按旧 → 新传入：条目配了 scanDepth 时引擎自己只取最后 N 条；没配的吃满全局扫描深度。
        val segments = recent + listOfNotNull(extraText.takeIf { it.isNotBlank() })
        // 概率掷骰种子：同一会话同一输入（同一轮）稳定，重试 / 重算不抖；换轮或改字重掷。
        val seed = (convId + "\u0000" + extraText).hashCode()
        return WorldInfoEngine.activateSegments(persona.lorebook, segments, persona.loreBudgetChars, seed)
    }

    /**
     * 每轮开跑前追加到用户消息前（或后）的动态上下文：深度注入的世界书条目、作者注释、历史后置指令。
     * 只影响本轮发给模型的文本，界面气泡仍显示原文；系统提示保持稳定，不破坏前缀缓存。
     */
    private fun composeRoleplayPrompt(convId: String, promptText: String): String {
        val persona = personaForConversation(convId) ?: return promptText
        val ctx = macroContextFor(persona, convId)
        val lore = activateLore(persona, convId, extraText = promptText)
        fun m(raw: String): String = if (raw.isBlank()) "" else RoleplayMacros.expand(raw, ctx).trim()
        val blocks = ArrayList<String>()
        // 世界书所有位置都随本轮消息触发，统一放进本轮动态附注（不进系统提示，保住前缀缓存）。
        // 相对顺序对齐酒馆语义：before_char 在最上 → after_char → 作者注释 → at_depth（depth 越小越靠近本轮输入）
        lore?.before.orEmpty().forEach { entry ->
            val text = m(entry.content)
            if (text.isNotEmpty()) blocks += text
        }
        lore?.after.orEmpty().forEach { entry ->
            val text = m(entry.content)
            if (text.isNotEmpty()) blocks += text
        }
        val note = m(persona.authorNote)
        if (note.isNotEmpty()) blocks += "[Author's note] $note"
        lore?.atDepth.orEmpty().forEach { entry ->
            val text = m(entry.content)
            if (text.isNotEmpty()) {
                // 单条动态附注无法真正切换消息角色：用标签标出 assistant / user 侧，system 不加标签。
                val tag = when (entry.role) {
                    "user" -> "[user-side note] "
                    "assistant" -> "[assistant-side note] "
                    else -> ""
                }
                blocks += tag + text
            }
        }
        val post = m(persona.postHistoryInstructions)
        if (blocks.isEmpty() && post.isEmpty()) return promptText
        val contextBlock = blocks.joinToString("\n\n")
        return when {
            contextBlock.isNotEmpty() && post.isNotEmpty() ->
                "[System note — background context for this turn, not spoken by the user]\n$contextBlock\n[End system note]\n\n$promptText\n\n$post"
            contextBlock.isNotEmpty() ->
                "[System note — background context for this turn, not spoken by the user]\n$contextBlock\n[End system note]\n\n$promptText"
            else -> "$promptText\n\n$post"
        }
    }

    /** 保存用户侧人设（{{user}}）。头像字段默认沿用当前值，避免只改名字 / 设定时把头像清掉。 */
    fun saveUserPersona(
        name: String,
        description: String,
        avatar: String = userPersona.avatar,
        avatarImage: String = userPersona.avatarImage,
    ) {
        val next = PersonaStore.normalizeUserPersona(
            UserPersona(name = name, description = description, avatar = avatar, avatarImage = avatarImage),
        )
        userPersona = next
        personaStore.saveUserPersona(next)
        orchestrationRevision++
    }

    /** 用户头像图片落盘（覆盖同一个私有文件），并立即更新 / 保存到用户人设；返回文件绝对路径。 */
    fun saveUserAvatar(bytes: ByteArray): String? {
        val dir = java.io.File(appContext.filesDir, "personas").apply { mkdirs() }
        val file = java.io.File(dir, "user-avatar.png")
        val path = runCatching {
            file.writeBytes(bytes)
            file.absolutePath
        }.getOrNull() ?: return null
        val next = PersonaStore.normalizeUserPersona(userPersona.copy(avatarImage = path))
        userPersona = next
        personaStore.saveUserPersona(next)
        return path
    }

    /** 移除用户头像图片（保留 emoji / 名字首字头像）。 */
    fun clearUserAvatarImage() {
        if (userPersona.avatarImage.isBlank()) return
        val next = PersonaStore.normalizeUserPersona(userPersona.copy(avatarImage = ""))
        userPersona = next
        personaStore.saveUserPersona(next)
    }

    /** 保存某个预设人格的覆盖提示词（空串 = 清除覆盖，回到预设原文）。预设本身保持只读。 */
    fun savePresetOverride(presetId: String, text: String) {
        val preset = PersonaStore.presetById(presetId) ?: return
        val clean = text.trim()
        if (personaOverrides.presetPrompts[preset.id].orEmpty() == clean) return
        val map = personaOverrides.presetPrompts.toMutableMap()
        if (clean.isEmpty()) map.remove(preset.id) else map[preset.id] = clean
        personaOverrides = personaOverrides.copy(presetPrompts = map)
        personaStore.saveOverrides(personaOverrides)
        orchestrationRevision++
    }

    /** 保存全局覆盖提示词（对所有会话、所有人格生效；空串 = 关闭）。 */
    fun saveGlobalOverride(text: String) {
        val clean = text.trim()
        if (personaOverrides.globalPrompt == clean) return
        personaOverrides = personaOverrides.copy(globalPrompt = clean)
        personaStore.saveOverrides(personaOverrides)
        orchestrationRevision++
    }

    /**
     * 保存「默认人格」的自定义设定（名字固定、酒馆卡字段一律清空）。
     * 什么都没填时等同恢复默认（回到出厂默认）；保存后下一轮开跑与新建页 token 估算立即按新设定重算。
     */
    fun saveDefaultPersona(persona: Persona) {
        val now = System.currentTimeMillis()
        val clean = PersonaStore.normalizeDefaultPersona(persona).copy(
            createdAt = defaultPersona?.createdAt ?: now,
            updatedAt = now,
        )
        val next = clean.takeIf { PersonaStore.hasDefaultPersonaContent(it) }
        defaultPersona = next
        personaStore.saveDefaultPersona(next)
        orchestrationRevision++
    }

    /** 「默认人格」恢复出厂默认：清掉用户写的自定义设定，回到「不附加额外设定，保持 Vapor 默认风格」。 */
    fun resetDefaultPersona() {
        if (defaultPersona == null) return
        defaultPersona = null
        personaStore.saveDefaultPersona(null)
        orchestrationRevision++
    }

    /** 角色卡头像图片落盘：写到应用私有目录，返回绝对路径。 */
    fun savePersonaAvatar(personaId: String, bytes: ByteArray): String? {
        val dir = java.io.File(appContext.filesDir, "personas").apply { mkdirs() }
        val file = java.io.File(dir, "avatar-$personaId.png")
        return runCatching {
            file.writeBytes(bytes)
            file.absolutePath
        }.getOrNull()
    }

    /**
     * 导入角色卡（PNG / JSON）：生成一个新人格并落盘。重名时自动追加序号；
     * 头像图片（PNG 原件）另存为头像。返回保存后的新人格。
     */
    fun importPersonaCard(parsed: CharacterCard.Parsed, avatarBytes: ByteArray? = null): Persona {
        val id = newPersonaId()
        val avatarImage = avatarBytes?.let { savePersonaAvatar(id, it) }.orEmpty()
        val baseName = parsed.name.trim().ifBlank { "导入的角色" }.take(PersonaStore.MAX_NAME_LENGTH)
        val uniqueName = PersonaStore.uniqueName(baseName, allPersonas)
        val saved = savePersona(
            Persona(
                id = id,
                name = uniqueName,
                description = parsed.creatorNotes.trim().take(60),
                prompt = parsed.description.trim(),
                tags = parsed.tags.map { it.take(8) }.take(PersonaStore.MAX_TAGS),
                examples = parsed.examples.trim(),
                personality = parsed.personality.trim(),
                scenario = parsed.scenario.trim(),
                firstMes = parsed.firstMes.trim(),
                alternateGreetings = parsed.alternateGreetings.map { it.trim() }.filter { it.isNotEmpty() },
                systemPrompt = parsed.systemPrompt.trim(),
                postHistoryInstructions = parsed.postHistoryInstructions.trim(),
                lorebook = parsed.lorebook,
                category = if (parsed.isRoleplayCard) "角色扮演" else "助手",
                avatarImage = avatarImage,
                avatar = if (parsed.isRoleplayCard) "🎭" else "📄",
                creator = parsed.creator.trim(),
                characterVersion = parsed.characterVersion.trim(),
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            ),
        )
        orchestrationRevision++
        return saved
    }

    /** 新建页切换人格（空串 = 不使用人格）：只改本次新建页的待选值（发送建会话时写入「上次新建会话的配置」）。 */
    fun setPendingPersona(personaId: String) {
        val clean = personaId.takeIf { id -> allPersonas.any { it.id == id } }.orEmpty()
        if (pendingPersonaId == clean) return
        // 在新建页主动改人格：收起沿用原会话的提示，这次选择只作用于本次新建页。
        if (currentConversationId.isEmpty()) clearNewChatCarryOnUserEdit()
        pendingPersonaId = clean
        orchestrationRevision++
    }

    /** 设置页「新对话默认人格」的选中项：读「上次新建会话的配置」里记着的人格。 */
    val defaultNewChatPersonaId: String
        get() = lastNewChatConfig.personaId

    /**
     * 设置页「新对话默认人格」：直接改写「上次新建会话的配置」里的人格，
     * 之后新建页默认沿用它（若当前正停在新建页，待选人格同步更新）。
     */
    fun setDefaultNewChatPersona(personaId: String) {
        val clean = personaId.takeIf { id -> allPersonas.any { it.id == id } }.orEmpty()
        if (lastNewChatConfig.personaId != clean) {
            rememberLastNewChatConfig(lastNewChatConfig.copy(personaId = clean))
        }
        if (pendingPersonaId != clean) {
            pendingPersonaId = clean
            orchestrationRevision++
        }
    }

    /** 生成一个当前人格列表里没用过的全新人格 id。 */
    fun newPersonaId(): String {
        val now = System.currentTimeMillis()
        var seq = 0
        var id: String
        do {
            id = "persona-$now-${seq++}"
        } while (personas.any { it.id == id })
        return id
    }

    /** 新建或更新人格；返回规范化后的人格。置顶的排前面。已绑定它的会话在下一轮开跑时按最新内容刷新系统提示词。 */
    fun savePersona(persona: Persona): Persona {
        val now = System.currentTimeMillis()
        // 预设人格是内置只读的：任何走 savePersona 的写入都不能占用 "preset:" 命名空间。
        val safeId = if (PersonaStore.isPresetPersona(persona.id)) newPersonaId() else persona.id
        val existing = personas.firstOrNull { it.id == safeId }
        val saved = persona.copy(
            id = safeId,
            name = persona.name.trim().ifBlank { "未命名人格" },
            description = persona.description.trim(),
            prompt = persona.prompt.trim(),
            avatar = PersonaStore.normalizeAvatar(persona.avatar),
            tags = PersonaStore.normalizeTags(persona.tags),
            category = PersonaStore.normalizeCategory(persona.category),
            examples = persona.examples.trim(),
            personality = persona.personality.trim(),
            scenario = persona.scenario.trim(),
            firstMes = persona.firstMes.trim(),
            alternateGreetings = persona.alternateGreetings.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            systemPrompt = persona.systemPrompt.trim(),
            postHistoryInstructions = persona.postHistoryInstructions.trim(),
            authorNote = persona.authorNote.trim(),
            authorNoteDepth = persona.authorNoteDepth.coerceIn(0, 99),
            lorebook = PersonaStore.normalizeLore(persona.lorebook),
            loreScanDepth = persona.loreScanDepth.coerceIn(1, 50),
            loreBudgetChars = persona.loreBudgetChars.coerceIn(200, 100_000),
            avatarImage = persona.avatarImage.trim(),
            creator = persona.creator.trim().take(60),
            characterVersion = persona.characterVersion.trim().take(32),
            createdAt = existing?.createdAt ?: persona.createdAt.takeIf { it > 0 } ?: now,
            updatedAt = now,
        )
        val merged = if (existing == null) personas + saved else personas.map { if (it.id == saved.id) saved else it }
        val next = PersonaStore.orderPersonas(merged)
        personas = next
        personaStore.save(next)
        orchestrationRevision++
        return saved
    }

    /** 复制一个人格为新副本（名字自动避开重名、不置顶），返回新副本。 */
    fun duplicatePersona(personaId: String): Persona? {
        val source = personas.firstOrNull { it.id == personaId } ?: return null
        val copyName = PersonaStore.uniqueName("${source.name} 副本", allPersonas)
        return savePersona(
            source.copy(
                id = newPersonaId(),
                name = copyName,
                pinned = false,
                createdAt = 0L,
                updatedAt = 0L,
            ),
        )
    }

    /** 置顶 / 取消置顶人格：只调整排序，不改变提示词注入内容。 */
    fun setPersonaPinned(personaId: String, pinned: Boolean) {
        val target = personas.firstOrNull { it.id == personaId } ?: return
        if (target.pinned == pinned) return
        val next = PersonaStore.orderPersonas(
            personas.map {
                if (it.id == personaId) it.copy(pinned = pinned, updatedAt = System.currentTimeMillis()) else it
            },
        )
        personas = next
        personaStore.save(next)
    }

    /** 删除人格：解除它对待选新对话与所有会话的绑定，其余状态保留。 */
    fun deletePersona(personaId: String) {
        if (personas.none { it.id == personaId }) return
        val next = personas.filterNot { it.id == personaId }
        personas = next
        personaStore.save(next)
        // 人格删掉后清掉它的专属背景，避免 wallpaper 和存档里留下无主条目。
        PersonaBackgrounds.clear(personaId)
        if (pendingPersonaId == personaId) pendingPersonaId = ""
        // 「上次新建会话的配置」里若记着这个人格，一并清掉（下次新建页回到默认人格）。
        if (lastNewChatConfig.personaId == personaId) rememberLastNewChatConfig(lastNewChatConfig.copy(personaId = ""))
        val affected = conversations.filter { it.personaId == personaId }.map { it.id }
        if (affected.isNotEmpty()) {
            conversations = conversations.map { if (it.personaId == personaId) it.copy(personaId = null) else it }
            affected.forEach { flushPersist(it) }
        }
        orchestrationRevision++
    }

    /** 把会话移动到指定文件夹；folderId 为 null 时移回根目录。 */
    fun moveConversationToFolder(conversationId: String, folderId: String?) {
        val conv = conversations.firstOrNull { it.id == conversationId } ?: return
        // 临时会话不参与文件夹归属。
        if (conv.ephemeral) return
        val target = folderId?.takeIf { id -> folders.any { it.id == id } }
        if (conv.folderId == target) return
        mutateConversation(conversationId) { it.copy(folderId = target) }
        flushPersist(conversationId)
    }

    // ---- 会话标签 ----

    /** 直接设置某个会话的完整标签列表（规范化、去重后写回并落盘）。 */
    fun setConversationTags(conversationId: String, tags: List<String>) {
        val conv = conversations.firstOrNull { it.id == conversationId } ?: return
        val clean = ConversationTags.normalize(tags)
        if (conv.tags == clean) return
        mutateConversation(conversationId) { it.copy(tags = clean) }
        flushPersist(conversationId)
    }

    /** 给一批会话追加同一个标签（批量打标签）；已有该标签的会话跳过。 */
    fun addTagToConversations(ids: Collection<String>, tag: String) {
        val clean = ConversationTags.normalizeName(tag) ?: return
        val targets = ids.mapNotNull { id -> conversations.firstOrNull { it.id == id } }
            .filter { clean !in it.tags }
        if (targets.isEmpty()) return
        val targetIds = targets.map { it.id }.toSet()
        conversations = conversations.map { conv ->
            if (conv.id in targetIds) conv.copy(tags = ConversationTags.normalize(conv.tags + clean)) else conv
        }
        targets.forEach { flushPersist(it.id) }
    }

    /** 从一批会话移除同一个标签。 */
    fun removeTagFromConversations(ids: Collection<String>, tag: String) {
        val clean = ConversationTags.normalizeName(tag) ?: return
        val targets = ids.mapNotNull { id -> conversations.firstOrNull { it.id == id } }
            .filter { clean in it.tags }
        if (targets.isEmpty()) return
        val targetIds = targets.map { it.id }.toSet()
        conversations = conversations.map { conv ->
            if (conv.id in targetIds) conv.copy(tags = conv.tags.filterNot { it == clean }) else conv
        }
        targets.forEach { flushPersist(it.id) }
    }

    /** 全局重命名标签：所有带旧标签的会话改为新标签；若新标签已存在则合并去重。 */
    fun renameConversationTag(oldName: String, newName: String) {
        val from = ConversationTags.normalizeName(oldName) ?: return
        val to = ConversationTags.normalizeName(newName) ?: return
        if (from == to) return
        val affected = conversations.filter { from in it.tags }.map { it.id }.toSet()
        if (affected.isEmpty()) return
        conversations = conversations.map { conv ->
            if (conv.id in affected) {
                conv.copy(tags = ConversationTags.normalize(conv.tags.map { if (it == from) to else it }))
            } else {
                conv
            }
        }
        affected.forEach { flushPersist(it) }
    }

    /** 全局删除标签：从所有会话上移除该标签，会话本身保留。 */
    fun deleteConversationTag(name: String) {
        val target = ConversationTags.normalizeName(name) ?: return
        val affected = conversations.filter { target in it.tags }.map { it.id }.toSet()
        if (affected.isEmpty()) return
        conversations = conversations.map { conv ->
            if (conv.id in affected) conv.copy(tags = conv.tags.filterNot { it == target }) else conv
        }
        affected.forEach { flushPersist(it) }
    }

    /** 批量删除会话（抽屉多选）：逐个移入回收站。 */
    fun deleteConversations(ids: Collection<String>) {
        ids.toList().forEach { deleteConversation(it) }
    }

    /** 把会话移入回收站（软删除）：可在 会话管理 → 回收站 恢复或彻底删除。 */
    fun deleteConversation(id: String) {
        val conv = conversations.firstOrNull { it.id == id }
            ?: archivedConversations.firstOrNull { it.id == id }
            ?: return
        // 临时会话离开即弃：不进回收站，直接丢弃。
        if (conv.ephemeral) {
            discardEphemeralConversation(conv)
            return
        }
        // 正在跑的 Agent 不能 reset（会抛异常），直接丢弃引用即可，收尾到 completeTurn 时会因为会话已不在列表而自动跳过。
        detachRunningConversation(id)
        val trashed = conv.copy(trashedAt = System.currentTimeMillis(), archivedAt = null)
        conversations = conversations.filterNot { it.id == id }
        archivedConversations = archivedConversations.filterNot { it.id == id }
        trashedConversations = (trashedConversations.filterNot { it.id == id } + trashed)
            .sortedByDescending { it.trashedAt ?: 0L }
        if (id == currentConversationId) {
            currentConversationId = ""
            saveSelectedConversation()
            // 回到新建页：先按「上次新建会话的配置」重置待选值，再按「离开的模式 → 新建页待选模式」恢复开关快照，
            // 否则新建页显示的是待选模式，联网/屏幕开关却还是刚删会话那个模式的。
            resetNewChatDraftToLastConfig()
            syncModeSwitchesAfterConversationSwitch(conv.chatOnly)
            refreshContextStats()
        }
        // 无论删的是不是当前会话，它的残留排队消息都一并丢弃（连附件副本）；附件文件保留，恢复后仍可用。
        clearQueuedMessages(id)
        workspaceStore.remove(id)
        flushPersist(id)
    }

    /** 从回收站恢复会话到主列表。 */
    fun restoreConversation(id: String) {
        val conv = trashedConversations.firstOrNull { it.id == id } ?: return
        trashedConversations = trashedConversations.filterNot { it.id == id }
        val restored = conv.copy(trashedAt = null, archivedAt = null)
        conversations = (conversations.filterNot { it.id == id } + restored)
            .distinctBy { it.id }
            .sortedWith(compareByDescending<Conversation> { it.pinned }.thenByDescending { it.updatedAt })
        markTranscriptReload(id)
        flushPersist(id)
    }

    /** 彻底删除回收站里的会话（不可恢复）。 */
    fun purgeTrashedConversation(id: String) {
        val conv = trashedConversations.firstOrNull { it.id == id } ?: return
        purgeConversation(conv)
    }

    /** 清空会话回收站：彻底删除其中全部会话。 */
    fun emptyConversationTrash() {
        trashedConversations.toList().forEach { purgeConversation(it) }
    }

    /** 清理回收站里已超过保留期的会话（按设置的 memory.trashRetentionDays，默认 30 天；0 = 永不自动删除）。 */
    fun purgeExpiredConversationTrash(now: Long = System.currentTimeMillis()) {
        val days = settings.memory.trashRetentionDays
        if (days <= 0) return
        val expired = trashedConversations.filter { isTrashExpired(it.trashedAt, now, days) }
        if (expired.isEmpty()) return
        for (conv in expired) purgeConversation(conv)
    }

    /** 归档会话：从主列表收进「会话管理 → 归档」，之后可取消归档或删除。 */
    fun archiveConversation(id: String) = archiveConversations(listOf(id))

    fun archiveConversations(ids: Collection<String>) {
        val wanted = ids.toSet()
        if (wanted.isEmpty()) return
        val matched = conversations.filter { it.id in wanted }
        if (matched.isEmpty()) return
        // 临时会话离开即弃：归档等同于离开，直接丢弃，不进归档列表。
        val ephemeralTargets = matched.filter { it.ephemeral }
        if (ephemeralTargets.isNotEmpty()) {
            val currentBefore = currentConversationId
            ephemeralTargets.forEach {
                discardEphemeralConversation(it, takeOverSelection = it.id == currentBefore)
            }
        }
        val targets = matched.filterNot { it.ephemeral }
        if (targets.isEmpty()) return
        val previousChatOnly = activeChatOnly
        val now = System.currentTimeMillis()
        targets.forEach { detachRunningConversation(it.id) }
        val targetIds = targets.map { it.id }.toSet()
        conversations = conversations.filterNot { it.id in targetIds }
        archivedConversations = (archivedConversations.filterNot { it.id in targetIds } + targets.map { it.copy(archivedAt = now) })
            .distinctBy { it.id }
            .sortedByDescending { it.archivedAt ?: 0L }
        if (currentConversationId in targetIds) {
            currentConversationId = ""
            saveSelectedConversation()
            // 回到新建页：按「上次新建会话的配置」重置待选值，再按「离开的模式 → 新建页待选模式」恢复开关快照。
            resetNewChatDraftToLastConfig()
            syncModeSwitchesAfterConversationSwitch(previousChatOnly)
            refreshContextStats()
        }
        targets.forEach { conv ->
            clearQueuedMessages(conv.id)
            workspaceStore.remove(conv.id)
            flushPersist(conv.id)
        }
    }

    /** 取消归档：把归档会话放回主列表。 */
    fun unarchiveConversation(id: String) = unarchiveConversations(listOf(id))

    fun unarchiveConversations(ids: Collection<String>) {
        val wanted = ids.toSet()
        val targets = archivedConversations.filter { it.id in wanted }
        if (targets.isEmpty()) return
        archivedConversations = archivedConversations.filterNot { it.id in wanted }
        val restored = targets.map { it.copy(archivedAt = null) }
        conversations = (conversations.filterNot { it.id in wanted } + restored)
            .distinctBy { it.id }
            .sortedWith(compareByDescending<Conversation> { it.pinned }.thenByDescending { it.updatedAt })
        restored.forEach { conv ->
            markTranscriptReload(conv.id)
            flushPersist(conv.id)
        }
    }

    /** 把没有消息的空会话移入回收站，返回处理数量。 */
    fun cleanupEmptyConversations(): Int {
        val empties = conversations.filter { it.displayMessageCount() == 0 }.map { it.id }
        empties.forEach { deleteConversation(it) }
        return empties.size
    }

    /** 中止运行、收声并释放 Agent，但不删数据：归档 / 移入回收站前调用。 */
    private fun detachRunningConversation(id: String) {
        val liveTurn = activeTurns[id]
        if (liveTurn != null) abortTurn(id)
        val liveOwner = liveTurn?.liveSpeechOwner
        if (liveTurn != null && liveOwner != null) {
            liveTurn.liveSpeechOwner = null
            liveTurn.liveSpeakToken = null
            voice.cancelLiveSpeak(liveOwner)
        }
        val agent = agents.remove(id)
        if (agent != null) {
            // 归档 / 移入回收站后 Agent 会被释放：把当前转录留在内存里，随后的落库仍能写回检查点，恢复时上下文不丢。
            val liveTranscript = agent.state.messages
            if (liveTranscript.isNotEmpty()) {
                restoredTranscripts[id] = liveTranscript.toList()
                transcriptsSettled += id
                transcriptReloadNeeded -= id
            }
        }
        if (liveTurn == null) agent?.reset()
        turnReasoning.remove(id)
        activeRunIds.remove(id)
    }

    private fun markTranscriptReload(id: String) {
        if (id !in restoredTranscripts) {
            transcriptsSettled.remove(id)
            transcriptReloadNeeded += id
        }
    }

    /** 永久删除会话及其附件、检查点、运行记录；仅由回收站彻底删除 / 清空回收站调用。 */
    private fun purgeConversation(conv: Conversation) {
        val id = conv.id
        val previousChatOnly = conv.chatOnly
        detachRunningConversation(id)
        transcriptsSettled += id
        transcriptReloadNeeded -= id
        restoredTranscripts.remove(id)
        if (conv.itemsLoaded) {
            discardAttachmentFiles(conv.items.flatMap { item -> item.attachments.flatMap { it.storagePaths } })
        } else {
            // 摘要态会话没有内存消息：先读一次全文拿到附件路径再删文件（纯磁盘清理，不挡会话删除本身；
            // 读库任务先于下面的删除任务入队 persistDispatcher 单线程，保证读到时行还在）。
            viewModelScope.launch {
                val records = runCatching {
                    withContext(persistDispatcher) { vaporStore.loadConversationMessages(id) }
                }.getOrDefault(emptyList())
                discardAttachmentFiles(records.flatMap { item -> item.attachments.flatMap { listOf(it.localPath, it.originalPath) } })
            }
        }
        conversations = conversations.filterNot { it.id == id }
        archivedConversations = archivedConversations.filterNot { it.id == id }
        trashedConversations = trashedConversations.filterNot { it.id == id }
        // 会话彻底删掉了：顺便清掉它记住的模型绑定，避免残留。
        clearConversationModel(id)
        if (id == currentConversationId) {
            currentConversationId = ""
            saveSelectedConversation()
            // 回到新建页：按「上次新建会话的配置」重置待选值，再按「离开的模式 → 新建页待选模式」恢复开关快照（与 switchConversation 一致）。
            resetNewChatDraftToLastConfig()
            syncModeSwitchesAfterConversationSwitch(previousChatOnly)
            refreshContextStats()
        }
        clearQueuedMessages(id)
        workspaceStore.remove(id)
        deletePersistedConversation(id)
    }

    /**
     * 丢弃一条临时会话（离开即弃）：中止运行、释放 Agent、删除附件文件、清掉排队消息 / 工作台 / 转录缓存与可能的落库残留。
     * 不进回收站、不进主列表。[takeOverSelection] 为 true 时（离开到主界面）把选中态切回空白新建页并同步模式开关；
     * 在 [switchConversation] / [forkToNewConversation] 等已经切到新会话的路径里传 false。
     * [keepAttachmentPaths] 用于从临时会话分叉：与新分支共用的附件路径不删。
     */
    private fun discardEphemeralConversation(
        conv: Conversation,
        takeOverSelection: Boolean = true,
        keepAttachmentPaths: Set<String> = emptySet(),
    ) {
        val id = conv.id
        val previousChatOnly = conv.chatOnly
        detachRunningConversation(id)
        transcriptsSettled += id
        transcriptReloadNeeded -= id
        restoredTranscripts.remove(id)
        turnReasoning.remove(id)
        activeRunIds.remove(id)
        titleSummarizingIds -= id
        titleSummaryAttempts.remove(id)
        persistJobs.remove(id)?.cancel()
        pendingVirtualDisplayRelease.remove(id)?.cancel()
        if (conv.itemsLoaded) {
            val paths = conv.items
                .flatMap { item -> item.attachments.flatMap { it.storagePaths } }
                .filterNot { it in keepAttachmentPaths }
            discardAttachmentFiles(paths)
        }
        conversations = conversations.filterNot { it.id == id }
        archivedConversations = archivedConversations.filterNot { it.id == id }
        trashedConversations = trashedConversations.filterNot { it.id == id }
                if (takeOverSelection && id == currentConversationId) {
            currentConversationId = ""
            pendingEphemeral = false
            saveSelectedConversation()
            // 回到新建页：临时会话的配置不写回默认，按「上次新建会话的配置」重置待选值，再同步模式开关快照。
            resetNewChatDraftToLastConfig()
            syncModeSwitchesAfterConversationSwitch(previousChatOnly)
            refreshContextStats()
        }
        clearQueuedMessages(id)
        // 临时会话离开即弃：清掉它记住的模型绑定。
        clearConversationModel(id)
        workspaceStore.remove(id)
        deletePersistedConversation(id)
    }

    fun clearChat() {
        if (isRunning) return
        val id = currentConversationId
        if (id.isEmpty()) return
        val previousChatOnly = activeChatOnly
        agents.remove(id)?.reset()
        turnReasoning.remove(id)
        transcriptsSettled += id
        restoredTranscripts.remove(id)
        activeRunIds.remove(id)
        val currentConv = conversations.firstOrNull { it.id == id }
        if (currentConv != null && !currentConv.itemsLoaded) {
            // 摘要态会话还没懒加载消息：先读一次全文拿附件路径，再随删除任务一起清理文件。
            viewModelScope.launch {
                val records = runCatching {
                    withContext(persistDispatcher) { vaporStore.loadConversationMessages(id) }
                }.getOrDefault(emptyList())
                discardAttachmentFiles(records.flatMap { item -> item.attachments.flatMap { listOf(it.localPath, it.originalPath) } })
            }
        } else {
            discardAttachmentFiles(currentConv?.items?.flatMap { item -> item.attachments.flatMap { it.storagePaths } }.orEmpty())
        }
        conversations = conversations.filterNot { it.id == id }
        currentConversationId = ""
        saveSelectedConversation()
        // 清空聊天同样回到新建页：按「上次新建会话的配置」重置待选值，再按「离开的模式 → 新建页待选模式」恢复开关快照。
        resetNewChatDraftToLastConfig()
        syncModeSwitchesAfterConversationSwitch(previousChatOnly)
        clearQueuedMessages(id)
        error = null
        refreshContextStats()
        workspaceStore.remove(id)
        deletePersistedConversation(id)
    }

    /**
     * 清空全部聊天数据：所有会话（含归档与回收站）、消息、文件夹、检查点、运行记录，
     * 以及附件 / 生成图 / 截图文件；正在运行的会话会先被中止。返回清空的会话数。
     * 设置、模型、密钥、记忆库、知识库等其它数据不受影响。需在主线程调用。
     */
    fun clearAllChatData(): Int {
        // 代次先自增：此前在 persistDispatcher 上排队、尚未执行的旧落盘任务（writeConversation）会主动放弃写入。
        chatDataGeneration++
        val all = conversations + archivedConversations + trashedConversations
        val ids = all.map { it.id }.toSet()
        for (id in ids) {
            // 先中止运行并释放 Agent（detach 会把进行中的转录暂存回 restoredTranscripts，随后一并清掉）。
            detachRunningConversation(id)
            transcriptsSettled += id
            transcriptReloadNeeded -= id
            restoredTranscripts.remove(id)
            turnReasoning.remove(id)
            activeRunIds.remove(id)
            clearQueuedMessages(id)
            workspaceStore.remove(id)
            persistJobs.remove(id)?.cancel()
        }
        restoredInterruptedIds = restoredInterruptedIds - ids
        conversations = emptyList()
        archivedConversations = emptyList()
        trashedConversations = emptyList()
        folders = emptyList()
        projects = emptyList()
        projectFiles = emptyMap()
        currentConversationId = ""
        pendingEphemeral = false
        // 清空全部聊天数据后回到新建页：项目已清空、失效引用剔除，按「上次新建会话的配置」重置待选值。
        resetNewChatDraftToLastConfig()
        saveSelectedConversation()
        newChatRequested = false
        queueRecall = null
        error = null
        clearPendingAttachments()
        refreshContextStats()
        viewModelScope.launch {
            withContext(persistDispatcher) { runCatching { vaporStore.clearAllConversations() } }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { AttachmentStore.clearAll(getApplication<Application>()) }
            runCatching { projectStore.clearAll() }
            attachmentLibrary.clear()
        }
        return all.size
    }

    // ---- 会话持久化 ----

    private fun saveSelectedConversation() {
        val id = currentConversationId
        // 临时会话不写入「上次选中的会话」：进程被杀重启后不指向已不存在的会话，也不留痕。
        val selected = if (id.isNotEmpty() && findConversationAnywhere(id)?.ephemeral == true) "" else id
        sessionPrefs.edit().putString(KEY_CURRENT_CONVERSATION, selected).apply()
        // 切到对应对话的工作台：上一个会话的重型资源（WebView / shell）在这里释放，新会话按需重建。
        workspaceStore.select(id)
    }

    /** 流式输出期间节流写库：同一会话每 500ms 最多落一次盘。 */
    private fun schedulePersist(convId: String) {
        if (!persistLoaded) return
        // 临时会话不落库：离开即弃，期间不排队 / 写库。
        if (findConversationAnywhere(convId)?.ephemeral == true) return
        if (persistJobs[convId]?.isActive == true) return
        persistJobs[convId] = viewModelScope.launch {
            delay(PERSIST_DEBOUNCE_MS)
            writeConversation(convId)
        }
    }

    /** 立即写一次当前快照（会话消息 + 该会话的模型转录）。 */
    private fun writeConversation(convId: String) {
        if (!persistLoaded) return
        val conv = findConversationAnywhere(convId) ?: return
        // 临时会话不落盘：不写会话 / 消息 / 检查点 / 用量流水，离开直接丢弃；进程被杀也不留痕迹。
        if (conv.ephemeral) return
        // 进程重启后会话可能还没创建 Agent：此时用从检查点恢复的转录，撤销分支 / 分叉新会话的转录才能落盘。
        val transcript = agents[convId]?.state?.messages ?: restoredTranscripts[convId]
        val runId = activeRunIds[convId]
        val now = System.currentTimeMillis()
        val generation = chatDataGeneration
        viewModelScope.launch {
            withContext(persistDispatcher) {
                if (generation != chatDataGeneration) return@withContext
                // 快照组装（toRecord 遍历全部消息与工具步骤）也放到 IO 线程，长会话每 500ms 一次的落盘不再在主线程抖一下。
                val snapshot = conv.toRecord { name -> orchestrator.registry.isSensitive(name) }
                if (conv.itemsLoaded) {
                    vaporStore.saveConversation(snapshot)
                } else {
                    // 还没懒加载消息正文：只更新会话行元信息，绝不能走 saveConversation（空 items 会把历史消息删掉）。
                    vaporStore.saveConversationMeta(snapshot)
                }
                if (transcript != null) {
                    vaporStore.saveCheckpoint(convId, runId, transcript, now)
                    recordUsageLocked(convId, transcript)
                }
            }
        }
    }

    /**
     * 把转录里带 usage 的模型响应记入持久化用量流水（按消息 id 去重）。
     * 必须在 [persistDispatcher] 单线程上调用。
     */
    private suspend fun recordUsageLocked(convId: String, transcript: List<AgentMessage>) {
        val fresh = usageRecordsSinceReset(usageRecordsFromTranscript(convId, transcript))
            .filter { it.id !in recordedUsageIds }
        if (fresh.isEmpty()) return
        vaporStore.saveUsageRecords(fresh)
        recordedUsageIds += fresh.map { it.id }
    }

    /** 过滤掉「清空用量统计」水位（[KEY_USAGE_CLEARED_AT]）之前的记录，避免旧转录把已清空的用量重新回填。 */
    private fun usageRecordsSinceReset(records: List<UsageRecord>): List<UsageRecord> {
        val floor = sessionPrefs.getLong(KEY_USAGE_CLEARED_AT, 0L)
        return if (floor <= 0L) records else records.filter { it.timestamp > floor }
    }

    /** 持久化用量流水条数（设置 → 清空数据页展示用）。 */
    suspend fun usageRecordCount(): Int = withContext(persistDispatcher) {
        runCatching { vaporStore.loadUsageRecords().size }.getOrDefault(0)
    }

    /**
     * 清空用量统计：删除全部用量流水并记下清零水位，之后旧转录不会再被回填成流水
     * （水位之后新产生的用量照常统计）。返回删除的流水条数。
     */
    suspend fun clearUsageStats(): Int = withContext(persistDispatcher) {
        val removed = runCatching { vaporStore.loadUsageRecords().size }.getOrDefault(0)
        sessionPrefs.edit().putLong(KEY_USAGE_CLEARED_AT, System.currentTimeMillis()).apply()
        runCatching { vaporStore.clearUsageRecords() }
        recordedUsageIds.clear()
        removed
    }

    /**
     * 「总用量」汇总：先把各会话最新转录补记入账（含正在运行、尚未持久化的用量），
     * 再按持久化流水聚合；[onlyConversationId] 非空时只看该会话。
     */
    internal suspend fun totalUsageSummary(onlyConversationId: String? = null): TotalUsage {
        // 临时会话不入用量流水（不落库）：汇总时跳过它们，避免把临时会话的用量补记成持久化记录。
        val transcripts = conversations
            .filterNot { it.ephemeral }
            .associate { conv ->
                val messages = agents[conv.id]?.state?.messages ?: restoredTranscripts[conv.id]
                conv.id to messages?.toList()
            }
        val records = withContext(persistDispatcher) {
            transcripts.forEach { (convId, messages) ->
                if (!messages.isNullOrEmpty()) recordUsageLocked(convId, messages)
            }
            vaporStore.loadUsageRecords().filter { onlyConversationId == null || it.conversationId == onlyConversationId }
        }
        // 归档 / 回收站里的会话也是「存在的会话」，带上标题参与汇总；否则它们的流水会被算成「已删除会话」。
        return summarizeUsage(
            records,
            conversations.filterNot { it.ephemeral } + archivedConversations + trashedConversations,
            currentConversationId,
            onlyConversationId,
        )
    }

    /** 结构性变化 / 一轮结束后立即落库，取消尚未触发的节流任务。 */
    private fun flushPersist(convId: String) {
        persistJobs.remove(convId)?.cancel()
        writeConversation(convId)
    }

    private fun startRunService() {
        runCatching { studio.unl.vapor.chat.startAgentRunService(getApplication()) }
    }

    private fun stopRunService() {
        runCatching { studio.unl.vapor.chat.stopAgentRunService(getApplication()) }
    }

    private fun deletePersistedConversation(convId: String) {
        persistJobs.remove(convId)?.cancel()
        // 会话没了，它的持续目标也一并清掉，避免以后同 id 会话（导入 / 恢复）凭空捡到旧目标。
        runCatching { goalStore.clear(convId) }
        viewModelScope.launch {
            withContext(persistDispatcher) { vaporStore.deleteConversation(convId) }
        }
    }

    fun dismissError() {
        error = null
    }

    fun respondApproval(approved: Boolean) {
        val pending = pendingApprovals.firstOrNull() ?: return
        pendingApprovals = pendingApprovals.drop(1)
        if (pending.continuation.isActive) {
            pending.continuation.resume(approved)
        }
    }

    /** 用户提交 ask_question 的回答：移除对应挂起请求，把答案回传给正在等待的模型工具调用。 */
    fun submitAskQuestion(id: Long, answers: List<AskAnswer>) {
        val pending = pendingAskQuestions.firstOrNull { it.id == id } ?: return
        pendingAskQuestions = pendingAskQuestions.filterNot { it.id == id }
        if (pending.continuation.isActive) {
            pending.continuation.resume(AskOutcome(answers = answers))
        }
    }

    /** 用户跳过 / 关闭 ask_question 面板：回传明确跳过结果，让模型继续处理而不是一直挂起。 */
    fun skipAskQuestion(id: Long) {
        val pending = pendingAskQuestions.firstOrNull { it.id == id } ?: return
        pendingAskQuestions = pendingAskQuestions.filterNot { it.id == id }
        if (pending.continuation.isActive) {
            pending.continuation.resume(AskOutcome(skipped = true))
        }
    }

    // ---- 附件（图片 / 文件）----

    /**
     * 系统分享（ACTION_SEND / ACTION_SEND_MULTIPLE）入口：分享过来的文件导入为待发送附件，
     * 分享的文字（网页链接、文本片段等）回填到输入框；当前已经有会话内容时切到新对话承载这次分享。
     * 只挂在输入区、不自动发送，由用户确认后自己点发送。
     */
    fun acceptSharedContent(uris: List<Uri>, text: String?) {
        if (currentConversationId.isNotEmpty()) newConversation()
        if (!text.isNullOrBlank()) queueRecall = QueueRecall(++queueRecallSeq, text)
        if (uris.isNotEmpty()) attachUris(uris)
    }

    /**
     * 把相册 / 文件选择器返回的 Uri 导入为待发送附件：
     * 图片压缩重编码、文本与 docx 抽取正文、PDF 前几页渲染成图片。
     */
    fun attachUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            attachmentBusy = if (uris.size <= 1) "正在处理附件…" else "正在处理 ${uris.size} 个附件…"
            val added = mutableListOf<ChatAttachment>()
            val errors = mutableListOf<String>()
            for (uri in uris) {
                when (val result = AttachmentStore.import(app, uri)) {
                    is AttachmentImportResult.Success -> added += result.attachments
                    is AttachmentImportResult.Failure -> errors += result.message
                }
            }
            pendingAttachments = pendingAttachments + added
            attachmentBusy = null
            if (errors.isNotEmpty()) showErrorPrompt(errors.distinct().joinToString("\n"), title = "附件导入失败")
        }
    }

    /** 从输入区移除一个尚未发送的附件，并删掉它的私有副本。 */
    fun removePendingAttachment(id: String) {
        val target = pendingAttachments.firstOrNull { it.id == id } ?: return
        pendingAttachments = pendingAttachments.filterNot { it.id == id }
        discardAttachmentFiles(listOf(target.localPath))
    }

    /** 清空输入区里尚未发送的附件。 */
    fun clearPendingAttachments() {
        val removed = pendingAttachments
        if (removed.isEmpty()) return
        pendingAttachments = emptyList()
        discardAttachmentFiles(removed.map { it.localPath })
    }

    private fun discardAttachmentFiles(paths: List<String>) {
        val existing = paths.filter { it.isNotBlank() }
        if (existing.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { AttachmentStore.deleteFiles(existing) }
        }
    }

    fun send(rawText: String) {
        submit(rawText, interrupt = false)
    }

    /**
     * 「闪记 → 发给 AI」：闪记文字照常发送；带截图时先把闪记截图导入为图片附件（与手动选图同一条附件通道），
     * 再连同正文一起发出——图片会直接随本轮消息发给模型（模型未标「视觉」时改在文字里注明图片未发送）。
     */
    fun sendFlashMessage(text: String, imagePath: String?, title: String) {
        val path = imagePath?.takeIf { it.isNotBlank() }
        if (path == null) {
            send(text)
            return
        }
        viewModelScope.launch {
            val attachment = withContext(Dispatchers.IO) {
                AttachmentStore.importLocalImage(getApplication(), path, title)
            }
            if (attachment != null) {
                pendingAttachments = pendingAttachments + attachment
            }
            send(text)
        }
    }

        /** 运行中立即插话：中断当前轮次，等它收尾后优先发出这条消息。 */
        fun sendInterrupting(rawText: String) {
            submit(rawText, interrupt = true)
        }

        /**
         * 悬浮胶囊 / 虚拟屏操作栏的「追加」追问：不打断正在跑的这一轮，也不另起会话。
         * 追问立即作为一条用户消息追加进所属会话的消息流；同时用 steer 注入正在运行的 Agent，
         * 模型在当前这段输出结束后的下一步就能读到追问，接着把回答写在追问下面的新气泡里。
         */
        private fun supplementRunningTurn(rawText: String) {
            val text = rawText.trim()
            if (text.isEmpty()) return
            // 归属会话取受监督运行所属的那个会话（胶囊 / 虚拟屏操作栏对应的任务），拿不到再退回当前会话。
            val convId = AgentRunControl.state.value.conversationId.ifBlank { currentConversationId }
            val turn = activeTurns[convId]?.takeIf { !it.stopRequested }
            if (turn == null) {
                // 这一轮刚好收尾 / 没有可注入的运行中轮次：当普通新消息发往该会话，不吞掉用户的追问。
                deliverSupplementAsNewTurn(convId, text)
                return
            }
            val userItem = ChatItem(
                id = nextId(),
                role = "user",
                text = text,
                prompt = text,
            )
            clearFollowUpSuggestions(convId)
            mutateConversation(convId) { conv ->
                conv.appendNode(userItem).copy(updatedAt = System.currentTimeMillis())
            }
            turn.pendingSupplements.addLast(text)
            turn.agent.steer(UserMessage.ofText(text))
            refreshContextStatsIfCurrent(convId)
        }

        /** 追问没有可注入的运行中轮次时的兜底：作为该会话下一条普通用户消息发出（还在跑就排进它自己的队列）。 */
        private fun deliverSupplementAsNewTurn(convId: String, text: String) {
            val target = when {
                convId.isNotEmpty() && findConversationAnywhere(convId) != null -> convId
                currentConversationId.isNotEmpty() && findConversationAnywhere(currentConversationId) != null -> currentConversationId
                else -> createConversation(text)
            }
            val conv = findConversationAnywhere(target)
            if (conv != null && !conv.itemsLoaded) {
                // 正文还没懒加载出来：不往空 items 上追加，至少把原文还回输入框（当前会话在看着时）。
                if (target == currentConversationId) restoreComposerText(text)
                return
            }
            if (target in runningConversationIds || target in compactingIds) {
                setQueued(target, ChatQueueReducer.enqueue(queues[target].orEmpty(), QueuedMessage(nextQueueId++, text, text)))
                return
            }
            startUserTurn(target, text, text, emptyList())
        }

        /**
         * 追问（steer 的 UserMessage）真正进入模型上下文时调用：把追问前面的助手气泡收尾（空占位直接摘掉），
         * 在追问这条用户消息下面开一条新的助手气泡继续写这一轮——追问后的输出接在追问下面，
         * 而不是继续长在追问上方的旧气泡里。
         */
        private fun splitAssistantBubbleForFollowUp(turn: ActiveTurn) {
            val convId = turn.convId
            val previousId = turn.assistantItemId
            val previous = findItem(convId, previousId)
            val previousBlank = previous == null || (
                previous.text.isBlank() && previous.thinking.isBlank() && previous.tools.isEmpty() &&
                    previous.images.isEmpty() && previous.deliveredFiles.isEmpty()
                )
            val elapsedSoFar = turn.baseElapsedMs + (SystemClock.elapsedRealtime() - turn.startedAtMs).coerceAtLeast(0L)
            val tokensSoFar = turn.totalTokens.takeIf { it > 0L }
            val nextAssistantId = nextId()
            mutateConversation(convId) { conv ->
                var changed = conv
                if (previous != null) {
                    changed = if (previousBlank) {
                        // 旧气泡还是空占位（模型还没产出就被追问）：摘掉，别在追问上方留一条空回答。
                        changed.removeNode(previousId)
                    } else {
                        changed.copy(items = changed.items.map { item ->
                            if (item.id == previousId) {
                                item.copy(
                                    pending = false,
                                    streamPhase = null,
                                    elapsedMs = elapsedSoFar,
                                    tokens = tokensSoFar,
                                )
                            } else {
                                item
                            }
                        })
                    }
                }
                changed.appendNode(
                    ChatItem(nextAssistantId, "assistant", "", pending = true, streamPhase = StreamPhase.Waiting),
                ).copy(updatedAt = System.currentTimeMillis())
            }
            turn.assistantItemId = nextAssistantId
            turn.beginFollowUpSegment()
        }

        /**
         * 发送入口：空闲时直接开跑；运行中则排进队列等待本轮结束后自动发出，
         * [interrupt] 为真时置顶为插话并中止当前轮次。运行中不解析斜杠命令，整段按普通文本排队。
         * [skills] 是本轮预选的技能（聊天框选中或「AI 定价总结」按钮），正文会拼进提示词；
         * [displayOverride] 用于按钮触发时给用户看一句简短说明，而不是整段提示词。
         */
        private fun submit(
            rawText: String,
            interrupt: Boolean,
            originTag: String? = null,
            skills: List<String> = selectedSkills,
            displayOverride: String? = null,
            /** 非空时本次新建的会话直接用这个模式（小帮手继承用户当前选中的模式）；null 时沿用 [pendingChatOnly]。 */
            chatOnlyOverride: Boolean? = null,
            /**
             * 非空时本次新建的会话绑定这个人格 id（小帮手继承用户当前选中的人格；空串表示默认人格）；
             * null 时沿用 [pendingPersonaId]。
             */
            personaIdOverride: String? = null,
        ) {
            val input = rawText.trim()
            val attachments = pendingAttachments
            if (input.isEmpty() && attachments.isEmpty()) return
            // 当前会话还在懒加载消息正文：先等它读完，避免把新消息追加到空 items 上覆盖还没读出来的历史。
            val pendingConv = conversations.firstOrNull { it.id == currentConversationId }
            if (pendingConv != null && !pendingConv.itemsLoaded) {
                ensureConversationLoaded(pendingConv.id)
                error = "会话正在加载，请稍候再发送"
                // 输入框在提交瞬间已经清空：把刚提交的原文还回输入框，别让这次早退把用户打的字吞掉。
                restoreComposerText(displayOverride ?: rawText)
                return
            }
            var displayText = displayOverride ?: input
            var promptText = input
            // 带附件时不再把开头当斜杠命令解析，整段文字都作为随附文件的说明发给模型；运行中/压缩中排队也不解析。
            val invocation = if (attachments.isEmpty() && !isRunning && !compacting) SlashCommands.parse(input) else null
            var invokedSkill: String? = null
            if (invocation != null) {
                when (val command = invocation.command) {
                    // 内置命令由宿主直接执行，不进入模型上下文（对应 Pi 的 built-in commands）。
                    is SlashCommand.BuiltIn -> {
                        executeBuiltIn(command.name, invocation.args)
                        return
                    }
                    // 提示词模板：与 Pi 一致，先展开再交给 agent；聊天气泡仍显示用户敲的命令。
                    is SlashCommand.Template -> {
                        promptText = command.template.expand(invocation.args)
                        displayText = input
                    }
                }
            } else if (attachments.isEmpty() && !isRunning && !compacting) {
                // 聊天框直接调用技能：/技能名 [附加要求]，效果等同在斜杠面板选中该技能后发送。
                val enabledSkillNames = orchestrator.skills.all().filter { it.enabled }.map { it.name }
                val skillCall = SlashCommands.parseSkill(input, enabledSkillNames)
                if (skillCall != null) {
                    invokedSkill = skillCall.name
                    promptText = skillCall.args.ifBlank { "请按这个技能的说明执行，完成后用中文简要汇报结果。" }
                }
            }
            // 预选技能（含斜杠直接调用的技能）：正文拼在本轮提示词最前面（等价于模型自己调用 load_skill）。
            // 注意：选中态要等前置校验全部通过、本轮确定会发出之后再清（见下方 error = null 之后），
            // 否则「未配模型 / 未填 API Key」早退时技能会被白白扣掉。
            val turnSkills = (skills + listOfNotNull(invokedSkill)).distinct()
            val skillBlock = skillPromptBlock(turnSkills)
            if (skillBlock.isNotEmpty()) {
                promptText = "$skillBlock\n\n$promptText"
            }
            val activeProvider = settings.activeProvider
            if (activeProvider == null || settings.activeModel == null) {
                showErrorPrompt(
                    "还没有可用的模型。添加服务商和模型后就能发送，当前输入的文字会保留在输入框中。",
                    title = "还不能发送",
                    confirmText = "去添加模型",
                    dismissText = "取消",
                    onConfirm = { requestProviderSetup() },
                )
                restoreComposerText(displayOverride ?: rawText)
                return
            }
            if (activeProvider.apiKey.isBlank()) {
                showErrorPrompt(
                    "当前服务商还未填写 API Key。填好后就能发送，当前输入的文字会保留在输入框中。",
                    title = "还不能发送",
                    confirmText = "去填 API Key",
                    dismissText = "取消",
                    onConfirm = { requestProviderSetup() },
                )
                restoreComposerText(displayOverride ?: rawText)
                return
            }
            error = null
            if (turnSkills.isNotEmpty()) selectedSkills = selectedSkills - turnSkills.toSet()

            // 附件处理：文件附件在私有目录登记元数据、提示词注入文件清单，正文由模型按需调用附件工具读取；
            // 图片附件不进清单，直接作为 image content 随本轮用户消息发给模型（聊天模式 / 任务模式一致）。
            val manifestBlock = attachmentLibrary.manifestBlock(attachments)
            val finalPrompt = when {
                manifestBlock.isEmpty() -> promptText
                promptText.isBlank() -> manifestBlock
                else -> "$promptText\n\n$manifestBlock"
            }
            pendingAttachments = emptyList()
            // 已确认要发出的文本进入语音纠错的前文索引（最近 5 条，自动去重）。
            voice.rememberConfirmedText(displayText)

            if (isRunning || compacting) {
                // 压缩中或运行中都排队，不再静默丢弃用户输入；压缩结束后由 compactNow 的 finally 续发队列。
                val queued = QueuedMessage(
                    id = nextQueueId++,
                    text = displayText,
                    prompt = finalPrompt,
                    attachments = attachments,
                    immediateInterrupt = interrupt && isRunning,
                )
                val runningConvId = currentConversationId
                setQueued(runningConvId, ChatQueueReducer.enqueue(queuedMessages, queued))
                if (interrupt && isRunning) interruptRunningTurnForQueue()
                return
            }
            val convId = currentConversationId.ifEmpty {
                createConversation(
                    displayText.ifEmpty { attachments.firstOrNull()?.name.orEmpty() },
                    originTag = originTag,
                    chatOnlyOverride = chatOnlyOverride,
                    personaIdOverride = personaIdOverride,
                )
            }
            val leftoverQueue = queues[convId].orEmpty()
            if (leftoverQueue.isNotEmpty()) {
                // 空闲却仍有残留队列（异常收尾）：新消息排到队尾，先发队首。
                val queued = QueuedMessage(nextQueueId++, displayText, finalPrompt, attachments)
                val pending = leftoverQueue + queued
                setQueued(convId, pending.drop(1).map { it.copy(immediateInterrupt = false) })
                val next = pending.first()
                startUserTurn(convId, next.text, next.prompt, next.attachments)
            } else {
                startUserTurn(convId, displayText, finalPrompt, attachments)
            }
        }

        /** 追加一条用户消息并启动一轮运行（发送、队列自动发送、历史重试共用）。 */
        private fun startUserTurn(
            convId: String,
            displayText: String,
            finalPrompt: String,
            attachments: List<ChatAttachment>,
        ) {
            // 新一轮开始了：上一轮回复下面的「推测三个问题」立刻收起，还在跑的旧推测也一并取消。
            clearFollowUpSuggestions(convId)
            val userId = nextId()
            mutateConversation(convId) { conv ->
                conv.appendNode(
                    ChatItem(
                        userId,
                        "user",
                        displayText,
                        prompt = finalPrompt,
                        attachments = attachments,
                    ),
                ).copy(updatedAt = System.currentTimeMillis())
            }
            launchTurn(
                convId,
                promptText = finalPrompt,
                images = attachments.filter { it.isImage },
                continueRun = false,
            )
        }

        /** 中止当前会话的那一轮以让队首插话消息尽快发出；没有活动轮次时直接复位后发出。 */
        private fun interruptRunningTurnForQueue() {
            val convId = currentConversationId
            val turn = activeTurns[convId]
            if (turn != null) {
                turn.stopRequested = true
                turn.agent.abort()
            } else {
                runningConversationIds = runningConversationIds - convId
                ConversationRunState.setRunning(convId, false)
                workspaceStore.setRunning(convId, false)
                drainQueueAfterTurn(convId, stoppedByUser = false)
                if (activeTurns.isEmpty()) stopRunService()
            }
        }

        /** 让当前会话的某条排队消息立即发出：运行中置顶为插话并打断当前轮次；空闲时直接移出队列开跑。 */
        fun sendQueuedNow(id: Long) {
            val convId = currentConversationId
            val queue = queues[convId].orEmpty()
            val target = queue.firstOrNull { it.id == id } ?: return
            if (isRunning) {
                if (queue.firstOrNull()?.id == id && target.immediateInterrupt) {
                    val turn = activeTurns[convId]
                    if (turn != null && !turn.stopRequested) interruptRunningTurnForQueue()
                    return
                }
                setQueued(convId, ChatQueueReducer.promoteToInterrupt(queue, id))
                interruptRunningTurnForQueue()
                return
            }
            if (compacting) {
                // 压缩期间不能插队发送：给明确提示（消息仍留在队列里，压缩结束会自动续发），不要点了没反应。
                showErrorPrompt("当前会话正在压缩上下文，这条排队消息会等压缩结束后自动发出；想立刻发送请稍等压缩完成再点。", title = "暂时不能发送")
                return
            }
            setQueued(convId, queue.filterNot { it.id == id }.map { it.copy(immediateInterrupt = false) })
            val targetConvId = convId.ifEmpty {
                createConversation(target.text.ifEmpty { target.attachments.firstOrNull()?.name.orEmpty() })
            }
            if (targetConvId != convId) queues = queues - convId
            startUserTurn(targetConvId, target.text, target.prompt, target.attachments)
        }

        /** 从当前会话的队列移除一条消息，并删掉它尚未发送的附件副本。 */
        fun removeQueued(id: Long) {
            val convId = currentConversationId
            val queue = queues[convId].orEmpty()
            val target = queue.firstOrNull { it.id == id } ?: return
            setQueued(convId, queue.filterNot { it.id == id }.map { it.copy(immediateInterrupt = false) })
            discardAttachmentFiles(target.attachments.flatMap { it.storagePaths })
        }

        /** 撤回当前会话的一条排队消息：附件退回输入区，文本回填输入框等待修改后再发。 */
        fun recallQueued(id: Long) {
            val convId = currentConversationId
            val queue = queues[convId].orEmpty()
            val target = queue.firstOrNull { it.id == id } ?: return
            setQueued(convId, queue.filterNot { it.id == id }.map { it.copy(immediateInterrupt = false) })
            if (target.attachments.isNotEmpty()) {
                val existingIds = pendingAttachments.map { it.id }.toSet()
                pendingAttachments = pendingAttachments + target.attachments.filterNot { it.id in existingIds }
            }
            queueRecall = QueueRecall(++queueRecallSeq, target.text)
        }

        /** 输入框已消费一次撤回回填请求。 */
        fun consumeQueueRecall() {
            queueRecall = null
        }

        /**
         * 发送被前置校验拦下（会话还在加载 / 未配置模型或 API Key）时，把提交瞬间被输入框清掉的原文还回输入框：
         * 走与「撤回排队消息」相同的 [queueRecall] 回填通道，Composer 消费后合并进当前草稿并聚焦，用户不用重打。
         */
        private fun restoreComposerText(rawText: String) {
            if (rawText.isBlank()) return
            queueRecall = QueueRecall(++queueRecallSeq, rawText)
        }

        /** 清空指定会话的排队消息；连同它们的附件私有副本一起丢弃。 */
        private fun clearQueuedMessages(convId: String = currentConversationId) {
            val removed = queues[convId].orEmpty()
            if (removed.isNotEmpty()) queues = queues - convId
            queueRecall = null
            if (removed.isNotEmpty()) {
                discardAttachmentFiles(removed.flatMap { item -> item.attachments.flatMap { it.storagePaths } })
            }
        }

        /** 一轮结束后处理该会话的排队消息：正常结束自动发出队首；用户主动停止则保留队列。后台会话也照常续跑。 */
        private fun drainQueueAfterTurn(convId: String, stoppedByUser: Boolean) {
            if (convId in runningConversationIds || convId in compactingIds) return
            val queue = queues[convId].orEmpty()
            if (queue.isEmpty()) return
            val (remaining, next) = ChatQueueReducer.pollNextAfterRun(queue, stoppedByUser)
            setQueued(convId, remaining)
            if (next != null) {
                startUserTurn(convId, next.text, next.prompt, next.attachments)
            }
        }

        /**
         * 启动一轮运行：先给当前会话挂一条 pending 的助手占位消息，再让 agent 开始工作。
         * 事件回调负责把流式输出与工具步骤写进消息列表；失败 / 中断 / 空结果统一在 [completeTurn] 收尾。
         */
        private fun launchTurn(
            convId: String,
            promptText: String?,
            continueRun: Boolean,
            images: List<ChatAttachment> = emptyList(),
            continueFromItemId: Long? = null,
        ) {
            if (convId in runningConversationIds || convId in compactingIds) return
            // 真实耗时从这里开始计时：覆盖任务分诊、提示词装配、模型思考、工具执行与收尾。
            val turnStartedAtMs = SystemClock.elapsedRealtime()
            // 浏览器驱动不再用全局绑定：本轮在 ConversationScope(convId) 里执行，browser_* 工具按协程上下文
            // 自动落到发起会话自己的工作台；多个会话同时后台运行时也不会串台。
            val agent = ensureAgent(convId)
            val chatOnly = chatOnlyForConversation(convId)
            // 新一轮开始：清掉上一轮的临时附注缓存（项目清单 / 知识库 / 记忆 / 经验 / 累计通知），本轮重新计算。
            resetTurnContextCache(convId)
            // 聊天模式会话：同步关闭工具表与工具提示，下一轮即使从标准模式切过来也立即生效。
            orchestrator.setChatOnly(agent, chatOnly)
            // 「只宣布下一步要做什么、却没真的调用工具」的自动续跑只在任务模式启用：
            // 聊天模式里随口一句「我先去查查」通常只是聊天，不需要把模型拉回来接着调工具。
            agent.incompleteReplyAutoContinue = IncompleteReplyAutoContinueConfig(
                maxAutoContinues = 2,
                autoContinueOnActionAnnouncement = !chatOnly,
            )
            // 每个用户回合只在这里推进一次激活轮次：闲置回收与「上轮调用过的工具」粘性保留都依赖它。
            orchestrator.beginUserTurn(agent)
            // 编排开关（阶段进度提示等）或人格设定可能刚变化：先把最新系统提示同步给已有 Agent，再开跑。
            val rpPersona = personaForConversation(convId)
            orchestrator.refreshSystemPrompt(
                agent,
                personaPrompt = personaPromptOf(rpPersona, convId),
                projectPrompt = projectPromptOf(convId),
            )
            turnReasoning.remove(convId)
            val appending = continueFromItemId != null
            val baseText = continueFromItemId?.let { findItem(convId, it)?.text }.orEmpty()
            val baseThinking = continueFromItemId?.let { findItem(convId, it)?.thinking }.orEmpty()
            val baseElapsedMs = continueFromItemId?.let { findItem(convId, it)?.elapsedMs } ?: 0L
            val baseTokens = continueFromItemId?.let { findItem(convId, it)?.tokens } ?: 0L
            // 继续时把气泡里已有的思考当作去重基线：模型若从头重述已有思考，visibleThinking 只留新增部分，
            // 不会把同一段思考再接一遍，也不会把已经展示过的思考覆盖掉。
            if (appending && baseThinking.isNotBlank()) recordCompletedReasoning(convId, baseThinking)
            val assistantId = continueFromItemId ?: nextId()
            if (continueFromItemId != null && findItem(convId, continueFromItemId) != null) {
                // 继续：复用失败 / 中断前的那条助手气泡，新输出直接接着原内容往下写。
                // 气泡里已有的旧正文不算「正在撰写」，先标成等待模型，收到新输出后再按实际类型切换。
                updateItem(convId, continueFromItemId) { it.copy(pending = true, streamPhase = StreamPhase.Waiting) }
            } else {
                mutateConversation(convId) { conv ->
                    conv.appendNode(ChatItem(assistantId, "assistant", "", pending = true, streamPhase = StreamPhase.Waiting))
                        .copy(updatedAt = System.currentTimeMillis())
                }
            }
            val runId = "run-${System.currentTimeMillis()}-${runSeq++}"
            activeRunIds[convId] = runId
            val turn = ActiveTurn(
                convId = convId,
                agent = agent,
                assistantItemId = assistantId,
                runId = runId,
                startedAtMs = turnStartedAtMs,
                baseElapsedMs = baseElapsedMs,
                baseTokens = baseTokens,
                appending = appending,
                baseText = baseText,
                baseThinking = baseThinking,
            ).also { created ->
                // 实时朗读：自动朗读打开且用户正在看这个会话时，阶段正文 / 回答随模型流式输出按句播报；
                // 模型没下载时 beginLiveSpeak 返回 null，轮次结束后仍走原来的整段朗读（给出下载提示）。
                if (settings.voice.autoReadReplies && convId == currentConversationId) {
                    created.liveSpeechOwner = voice.beginLiveSpeak(settings.voice)
                }
            }
            activeTurns[convId] = turn
            // 同一会话又开始新一轮：取消上一轮任务结束后还在等待的延迟释放，虚拟屏继续留给新任务用。
            pendingVirtualDisplayRelease.remove(convId)?.cancel()
            runningConversationIds = runningConversationIds + convId
            ConversationRunState.setRunning(convId, true)
            workspaceStore.setRunning(convId, true)
            if (convId == currentConversationId) AgentRunControl.onRunStarted(convId)
            // 只有当前会话开跑才自动回到底部；后台会话开跑 / 续跑不能把用户正在看的会话列表拽走。
            if (convId == currentConversationId) turnStartedTick++
            startRunService()
            // 临时会话不写运行记录（不落盘）；收尾时 finishRun 更新不到行会自然空操作。
            if (conversations.firstOrNull { it.id == convId }?.ephemeral != true) {
                viewModelScope.launch {
                    withContext(persistDispatcher) {
                        vaporStore.startRun(convId, runId, System.currentTimeMillis())
                    }
                }
            }

            viewModelScope.launch {
                var terminalHandled = false
                var lastStopReason: StopReason? = null
                var failure: Throwable? = null

                val unsubscribe = agent.subscribe { event, _ ->
                    when (event) {
                        is AgentEvent.MessageStart -> when (val message = event.message) {
                            // 工具结果一到就先把对应步骤标成完成，不必等整条结果消息结束。
                            is ToolResultMessage -> updateItem(convId, turn.assistantItemId) { item ->
                                // 加速模式·执行期屏幕变化感知：记下模型最近一次读屏的时间，供「屏幕已变化」附注计算距上次读屏多久。
                                if (!message.isError && message.toolName in SPEED_SCREEN_READ_TOOLS) {
                                    ScreenWatchSampler.noteScreenRead()
                                }
                                // 虚拟屏截图（display action=screenshot）是真正的截图产物：工具已把原图存进 image 目录并写在
                                // details.savedScreenshot 里，挂到对应工具步骤上按出现顺序进入消息流，同时保留在消息图片列表里用于持久化 / 导出。
                                val shot = savedScreenshotPath(message.details)
                                val shots = listOfNotNull(shot)
                                // deliver_files 的产出：工具把交付副本写进 details.deliveredFiles，挂到消息上渲染成图片预览 / 文件卡片。
                                val delivered = parseDeliveredFilesDetails(message.details)
                                item.copy(
                                    tools = mergeToolResult(item.tools, message, shots),
                                    images = shots.fold(item.images) { acc, path -> if (path in acc) acc else acc + path },
                                    deliveredFiles = mergeDeliveredFiles(item.deliveredFiles, delivered),
                                )
                            }
                            // 新的助手消息 = 新一轮模型输出：先占一个空轮次，后续流式正文 / 思考 / 工具调用都写进这一轮。
                            is AssistantMessage -> when {
                                !turn.roundOpen -> {
                                    turn.roundOpen = true
                                    // 新的一段模型输出：实时朗读换一个新 token，从头开始读这段正文。
                                    turn.liveSpeakToken = null
                                    // 新一轮模型请求重新挂一条重试通知，不复用上一轮已结束的重试通知。
                                    turn.retryNoticeId = null
                                    // 新一轮的思考接在气泡里已经展示的思考后面，不覆盖前面展示过的内容。
                                    turn.tailThinkingBase = findItem(convId, turn.assistantItemId)?.thinking.orEmpty()
                                    updateItem(convId, turn.assistantItemId) { item ->
                                        item.copy(rounds = item.rounds + AssistantRound(), streamPhase = StreamPhase.Waiting)
                                    }
                                }
                                // 模型请求中途失败后自动重试（Start 的 partial 为 PENDING）：同一条模型输出从头重来，
                                // 清掉这一轮未完成的半截正文 / 思考 / 运行中的工具步骤；运行失败的收尾消息（ABORTED / ERROR）
                                // 不清空已经流出的半截内容。
                                message.stopReason == StopReason.PENDING -> {
                                    turn.liveSpeakToken = null
                                    updateItem(convId, turn.assistantItemId) { item ->
                                        item.copy(
                                            rounds = updateLastRound(item.rounds) { AssistantRound() },
                                            tools = item.tools.filterNot { it.status == ToolStatus.Running },
                                            streamPhase = StreamPhase.Waiting,
                                        )
                                    }
                                }
                                else -> Unit
                            }
                            else -> Unit
                        }
                        is AgentEvent.MessageUpdate -> {
                            // 预取保温：模型流式输出期间让虚拟屏后台预览保持在 30fps 热区，
                            // 工具调用一到就能直接取到新鲜帧，不用等下一帧。低版本 Android（API < 34）没有虚拟屏，跳过。
                            val nowWarm = android.os.SystemClock.uptimeMillis()
                            if (nowWarm - lastDisplayWarmAt > 800L) {
                                lastDisplayWarmAt = nowWarm
                                if (LowSdkPolicy.supportsVirtualDisplay) {
                                    runCatching { VirtualDisplayManager.get(getApplication()).keepWarm() }
                                }
                            }
                            val partial = event.message as? AssistantMessage
                            if (partial != null) {
                                val segmentText = formatAssistant(partial, streaming = true)
                                val rawThinking = visibleThinking(convId, thinkingOf(partial))
                                val previous = findItem(convId, turn.assistantItemId)?.tools.orEmpty()
                                val previousImages = findItem(convId, turn.assistantItemId)?.images.orEmpty()
                                val images = resolveAssistantImages(partial, previousImages)
                                // 出现工具调用就把这一轮思考挂到派生步骤上，界面上收成步骤标签；
                                // 还没有工具调用的轮次，思考作为当前思考块默认展开显示。
                                val hasCalls = partial.toolCalls.isNotEmpty()
                                // 模型中途输出的阶段正文和最终回答都按正文累计，不丢弃。
                                val text = turn.composeText(segmentText)
                                // 正在写新的一轮（没收到对应的 MessageStart）：这一轮的思考接在气泡里已展示的思考后面。
                                val startsNewRound = !turn.roundOpen
                                if (startsNewRound) {
                                    turn.roundOpen = true
                                    turn.tailThinkingBase = findItem(convId, turn.assistantItemId)?.thinking.orEmpty()
                                }
                                // 新一轮的思考接在已有思考后面、重述部分合并掉：之前展示过的思考既不会被覆盖（吞掉），也不会重复显示。
                                // 出现工具调用时这一轮的思考收成对应步骤的标签，尾部只保留此前已展示的思考前缀。
                                val shownThinking = when {
                                    hasCalls -> turn.tailThinkingBase
                                    else -> appendContinuationThinking(turn.tailThinkingBase, rawThinking)
                                }
                                // 浮层思考流只跟随界面当前正在看的会话；后台会话的思考不覆盖它。
                                if (convId == currentConversationId) AgentRunControl.setThought(shownThinking.ifBlank { rawThinking })
                                val callIds = partial.toolCalls.map { it.id }
                                // 只按「这一条模型输出此刻的产出类型」判定阶段：
                                // 正在吐工具调用参数 → 等待；有正文 → 撰写回答；只有思考 → 思考。
                                // 不能拿整条气泡累计的 text / thinking 判断，否则多轮工具循环里上一轮的正文会让后续等待、思考都被误标成「正在撰写回答」。
                                val phase = when {
                                    partial.toolCalls.isNotEmpty() -> StreamPhase.Waiting
                                    segmentText.isNotBlank() -> StreamPhase.Answering
                                    // 用原始思考判阶段，避免阶段标签误闪回等待。
                                    partial.reasoningContent.isNotBlank() -> StreamPhase.Thinking
                                    else -> StreamPhase.Waiting
                                }
                                updateItem(convId, turn.assistantItemId) { item ->
                                    val baseRounds = if (startsNewRound || item.rounds.isEmpty()) {
                                        item.rounds + AssistantRound()
                                    } else {
                                        item.rounds
                                    }
                                    item.copy(
                                        text = text,
                                        thinking = shownThinking,
                                        rounds = updateLastRound(baseRounds) { round ->
                                            round.copy(
                                                text = segmentText,
                                                thinking = rawThinking,
                                                callIds = mergeRoundCallIds(round.callIds, callIds),
                                            )
                                        },
                                        tools = mergeToolSteps(
                                            previous,
                                            partial.toolCalls,
                                            leadThinking = if (hasCalls) rawThinking else null,
                                        ),
                                        images = images,
                                        pending = true,
                                        streamPhase = phase,
                                    )
                                }
                                // 实时朗读：这段输出的正文一多出完整句子就马上送去合成播报（不等整轮结束）。
                                val liveOwner = turn.liveSpeechOwner
                                if (liveOwner != null && segmentText.isNotBlank()) {
                                    val token = turn.liveSpeakToken ?: Any().also { turn.liveSpeakToken = it }
                                    voice.appendLiveSpeak(liveOwner, token, segmentText, done = false)
                                }
                            }
                        }
                        is AgentEvent.MessageEnd -> when (val message = event.message) {
                            // 胶囊追问（steer 注入）真正进入模型上下文：追问前的助手气泡收尾，追问下面开一条新的助手气泡。
                            is UserMessage -> {
                                if (turn.pendingSupplements.isNotEmpty() && message.text == turn.pendingSupplements.first()) {
                                    turn.pendingSupplements.removeFirst()
                                    splitAssistantBubbleForFollowUp(turn)
                                }
                            }
                            is AssistantMessage -> {
                                turn.addUsage(message.usage)
                                val rawText = formatAssistant(message)
                                val rawThinking = thinkingOf(message)
                                val contentFiltered = message.outputAnomaly?.kind == OutputAnomalyKind.CONTENT_FILTER
                                val failed = message.stopReason == StopReason.ERROR ||
                                    message.stopReason == StopReason.ABORTED ||
                                    message.stopReason == StopReason.OUTPUT_ANOMALY
                                val visibleThought = visibleThinking(convId, rawThinking)
                                val segmentText = if (failed && rawText.isBlank()) "" else rawText
                                val hasCalls = message.toolCalls.isNotEmpty()
                                // 阶段正文同样作为正文保留（按轮次与思考过程交替排布）。
                                val text = turn.composeText(segmentText)
                                val previous = findItem(convId, turn.assistantItemId)?.tools.orEmpty()
                                val previousImages = findItem(convId, turn.assistantItemId)?.images.orEmpty()
                                val images = resolveAssistantImages(message, previousImages)
                                val startsNewRound = !turn.roundOpen
                                if (startsNewRound) {
                                    turn.roundOpen = true
                                    turn.tailThinkingBase = findItem(convId, turn.assistantItemId)?.thinking.orEmpty()
                                }
                                val callIds = message.toolCalls.map { it.id }
                                updateItem(convId, turn.assistantItemId) { item ->
                                    val baseRounds = if (startsNewRound || item.rounds.isEmpty()) {
                                        item.rounds + AssistantRound()
                                    } else {
                                        item.rounds
                                    }
                                    item.copy(
                                        // 失败帧可能不带正文：保留已经流出的部分输出；内容拦截则彻底清空半截内容。
                                        text = when {
                                            contentFiltered -> ""
                                            failed && rawText.isBlank() -> item.text
                                            else -> text
                                        },
                                        thinking = when {
                                            contentFiltered -> ""
                                            // 有工具调用：这一轮的思考收成步骤标签，尾部思考保持本轮开始前的已有前缀。
                                            hasCalls -> turn.tailThinkingBase
                                            failed && rawThinking.isBlank() -> item.thinking
                                            // 没有工具调用：新思考接在已有思考后面（重述合并掉），之前展示过的思考保留。
                                            else -> appendContinuationThinking(turn.tailThinkingBase, visibleThought)
                                        },
                                        rounds = if (contentFiltered) {
                                            emptyList()
                                        } else {
                                            updateLastRound(baseRounds) { round ->
                                                round.copy(
                                                    text = if (failed && rawText.isBlank()) round.text else segmentText,
                                                    thinking = if (failed && rawThinking.isBlank()) round.thinking else visibleThought,
                                                    callIds = mergeRoundCallIds(round.callIds, callIds),
                                                )
                                            }
                                        },
                                        tools = if (contentFiltered) {
                                            emptyList()
                                        } else {
                                            mergeToolSteps(
                                                previous,
                                                message.toolCalls,
                                                leadThinking = if (hasCalls) visibleThought else null,
                                            )
                                        },
                                        images = if (contentFiltered) emptyList() else images,
                                        pending = true,
                                        // 这条模型输出已经写完：后续要么进工具循环、要么整轮结束，都不该再显示「正在撰写回答」。
                                        streamPhase = StreamPhase.Waiting,
                                    )
                                }
                                // 这段模型输出写完：把最后没有句末标点的尾巴冲刷出来（实时朗读收尾这一段）。
                                val liveOwner = turn.liveSpeechOwner
                                if (liveOwner != null) {
                                    if (!contentFiltered && segmentText.isNotBlank()) {
                                        val token = turn.liveSpeakToken ?: Any().also { turn.liveSpeakToken = it }
                                        voice.appendLiveSpeak(liveOwner, token, segmentText, done = true)
                                    }
                                    turn.liveSpeakToken = null
                                }
                                turn.roundOpen = false
                                lastStopReason = message.stopReason
                                if (contentFiltered) {
                                    // 内容拦截：半截内容已清空，本轮不再保留任何已完成正文。
                                    turn.handleContentFiltered()
                                } else if (!(failed && rawText.isBlank())) {
                                    turn.commitText(segmentText)
                                }
                                if (failed) {
                                    terminalHandled = true
                                    handleTerminalAssistant(turn, message)
                                } else {
                                    recordCompletedReasoning(convId, rawThinking)
                                }
                                refreshContextStatsIfCurrent(convId)
                            }
                            is ToolResultMessage -> {
                                // 加速模式·执行期屏幕变化感知：模型刚读完屏（成功）→ 记下时间，比这次读屏更早的画面变化不再提醒。
                                if (!message.isError && message.toolName in SPEED_SCREEN_READ_TOOLS) {
                                    ScreenWatchSampler.noteScreenRead()
                                }
                                turn.addUsage(message.usage)
                                updateItem(convId, turn.assistantItemId) { item ->
                                    val shot = savedScreenshotPath(message.details)
                                    val shots = listOfNotNull(shot)
                                    val delivered = parseDeliveredFilesDetails(message.details)
                                    item.copy(
                                        tools = mergeToolResult(item.tools, message, shots),
                                        images = shots.fold(item.images) { acc, path -> if (path in acc) acc else acc + path },
                                        deliveredFiles = mergeDeliveredFiles(item.deliveredFiles, delivered),
                                    )
                                }
                                refreshContextStatsIfCurrent(convId)
                            }
                            else -> Unit
                        }
                        is AgentEvent.OutputGuardTriggered -> {
                            terminalHandled = true
                            appendNotice(
                                convId,
                                ChatNotice(
                                    kind = NoticeKind.OutputAnomaly,
                                    detail = event.anomaly.detail.takeIf { it.isNotBlank() },
                                    failureCode = event.anomaly.kind.code,
                                ),
                            )
                        }
                        else -> Unit
                    }
                }
                try {
                    // 整轮（模型请求 + 工具执行 + 审批 / 重试回调）都在「本会话」的协程上下文里跑：
                    // 即使界面切到别的会话，这一轮也继续在后台执行，且工具 / 审批知道自己属于哪个会话。
                    withContext(ConversationScope(convId)) {
                        // 用户可能在工具检索 / 读图片等前置阶段就点了停止：此时 agent 还没开始运行，abort 是空操作，
                        // 这里显式检查，避免「已点停止却照常开跑」。
                        if (turn.stopRequested) return@withContext
                        if (continueRun) {
                            agent.continueRun()
                        } else {
                            // 加速模式·本地快指令直通（免模型，参考 Opensky/DeskDive 的 local command 短路）：
                            // 短口令（滑动/返回/回桌面/打开某应用/再滑一次）直接调用 display 工具执行并本地自检，
                            // 把一轮往返压到几十到几百毫秒；没命中再走模型。
                            if (!chatOnly && toolsEnabledInMode(false) && settings.speedMode && images.isEmpty() && promptText.orEmpty().isNotBlank()) {
                                if (tryLocalSpeedCommand(convId, turn.assistantItemId, promptText.orEmpty(), agent)) {
                                    lastStopReason = StopReason.STOP
                                    terminalHandled = true
                                    return@withContext
                                }
                            }
                            // 工具检索（RAG）：先把本轮提问做嵌入并与全部工具描述比对，只把 top-k 相关工具
                            // 放进本轮工具表；嵌入缺失 / 失败时 ToolRetriever 自动回退关键词打分。
                            // 加速模式直接用本地关键词打分：嵌入是一次串行网络往返，会让首字多等 0.3–1s。
                            val retrievalQuery = promptText.orEmpty()
                            if (!chatOnly && toolsEnabledInMode(false) && retrievalQuery.isNotBlank()) {
                                try {
                                    orchestrator.retrieveToolsForTurn(
                                        agent = agent,
                                        query = retrievalQuery,
                                        allowEmbedding = !settings.speedMode,
                                    )
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (t: Throwable) {
                                    runCatching {
                                        android.util.Log.w(
                                            "VaporToolRetrieval",
                                            "retrieve failed: ${t.javaClass.simpleName}: ${t.message}",
                                        )
                                    }
                                }
                                if (convId == currentConversationId) toolRetrievalRevision++
                                // 工具表已由 retrieveToolsForTurn 更新；这里只刷系统提示（人格 / 模式等变化）。
                                // 注意：分段门槛按「所有已启用工具」判断，本轮没召回的工具仍会保留其分段说明，
                                // 这是为了系统提示跨轮字节稳定、不破坏前缀缓存。
                                orchestrator.refreshSystemPrompt(agent, syncTools = false)
                            }
                            if (turn.stopRequested) return@withContext
                            // 用户发出的图片附件直接随本轮用户消息发给模型（聊天模式 / 任务模式一致），不需要再调用工具查看。
                            // 模型明确标了能力但没有「视觉」时无法直接看图：图片不发，只在文字里注明有哪些图片没发出去。
                            // 按这个会话自己的模型判断视觉能力（不是别的会话正在用的全局选中模型）。
                            val visionOk = "image" in modelForConversation(convId).input
                            val imageBlocks = if (images.isEmpty() || !visionOk) {
                                emptyList()
                            } else {
                                withContext(Dispatchers.IO) {
                                    images.mapNotNull { attachment ->
                                        val source = attachment.originalPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                                        val processed = File(attachment.localPath).takeIf { it.isFile } ?: source
                                        val path = processed?.absolutePath ?: attachment.localPath
                                        AttachmentStore.readImageBase64(path)?.let { (data, mime) ->
                                            // 用户手动上传的附件图片原样出站。
                                            ImageContent(data = data, mimeType = mime)
                                        }
                                    }
                                }
                            }
                            if (turn.stopRequested) return@withContext
                            // 动态上下文（深度注入的世界书条目、作者注释、历史后置指令）只附在本轮发出的文本里。
                            val augmentedPrompt = composeRoleplayPrompt(convId, promptText.orEmpty())
                            // 文件附件清单已拼在 promptText 末尾，随正文一起发出。
                            val content = userPromptContent(augmentedPrompt, imageBlocks).toMutableList()
                            if (images.isNotEmpty() && !visionOk) content += TextContent(visionUnsupportedNote(images))
                            agent.prompt(listOf(UserMessage(content = content)))
                        }
                    }
                } catch (cancel: CancellationException) {
                    // 用户停止或 ViewModel 被清理；收尾交给 finally。
                } catch (t: Throwable) {
                    failure = t
                } finally {
                    unsubscribe()
                    // 只取消属于本轮会话的待审批请求（别的会话的审批不能误伤）。
                    val staleApprovals = pendingApprovals.filter { it.convId == turn.convId }
                    if (staleApprovals.isNotEmpty()) {
                        pendingApprovals = pendingApprovals.filterNot { it.convId == turn.convId }
                        staleApprovals.forEach { pending ->
                            if (pending.continuation.isActive) pending.continuation.cancel()
                        }
                    }
                    // 同理收掉本会话挂起的 ask_question 提问，避免停止后留下无法回答的面板。
                    val staleQuestions = pendingAskQuestions.filter { it.convId == turn.convId }
                    if (staleQuestions.isNotEmpty()) {
                        pendingAskQuestions = pendingAskQuestions.filterNot { it.convId == turn.convId }
                        staleQuestions.forEach { pending ->
                            if (pending.continuation.isActive) pending.continuation.cancel()
                        }
                    }
                    completeTurn(turn, failure, terminalHandled, lastStopReason)
                    resetTurnContextCache(turn.convId)
                }
            }
        }

        /** 助手消息以失败 / 中断收尾：收掉空白占位，并在其后追加一条系统通知。 */
        private fun handleTerminalAssistant(turn: ActiveTurn, message: AssistantMessage) {
            val convId = turn.convId
            val item = findItem(convId, turn.assistantItemId)
            if (item != null && item.text.isBlank() && item.thinking.isBlank() && item.tools.isEmpty() &&
                item.images.isEmpty() && item.deliveredFiles.isEmpty()
            ) {
                removeItem(convId, item.id)
            }
            val notice = when {
                message.stopReason == StopReason.ABORTED && turn.stopRequested ->
                    ChatNotice(kind = NoticeKind.Stopped)
                message.stopReason == StopReason.ABORTED -> ChatNotice(
                    kind = NoticeKind.Interrupted,
                    detail = message.errorMessage?.takeIf { it.isNotBlank() } ?: "任务在执行过程中被中断",
                    failureCode = "ABORTED",
                )
                message.outputAnomaly != null -> {
                    val anomaly = message.outputAnomaly!!
                    ChatNotice(
                        kind = NoticeKind.OutputAnomaly,
                        detail = anomaly.detail.takeIf { it.isNotBlank() } ?: message.errorMessage,
                        failureCode = anomaly.kind.code,
                    )
                }
                else -> failureNotice(message.errorMessage?.takeIf { it.isNotBlank() } ?: "未知错误")
            }
            appendNotice(convId, notice)
        }

        private fun failureNotice(detail: String): ChatNotice = ChatNotice(
            kind = NoticeKind.RuntimeFailed,
            detail = detail,
            failureCode = ChatFailures.codeOf(detail),
        )

        /** 一轮运行的统一收尾：摘掉空占位、停掉临时状态，必要时补上“失败 / 已停止 / 空结果”通知。 */
        private fun completeTurn(
            turn: ActiveTurn,
            failure: Throwable?,
            terminalHandled: Boolean,
            lastStopReason: StopReason?,
        ) {
            val convId = turn.convId
            // 真实墙钟耗时：从 launchTurn 开始计时到本轮收尾，思考 / 等待 / 工具执行全部计入。
            val turnElapsedMs = turn.baseElapsedMs + (SystemClock.elapsedRealtime() - turn.startedAtMs).coerceAtLeast(0L)
            // 本轮知识库实际注入的命中：收尾前还在本轮静态上下文缓存里（resetTurnContextCache 在 finally 里才清）。
            val turnKnowledgeRefs = knowledgeRefsForTurn(convId)
            mutateConversation(convId) { conv ->
                val cleaned = run {
                    val blankPlaceholder = conv.items.any { item ->
                        item.id == turn.assistantItemId && item.role == "assistant" &&
                            item.text.isBlank() && item.thinking.isBlank() &&
                            item.tools.isEmpty() && item.images.isEmpty() && item.deliveredFiles.isEmpty()
                    }
                    if (blankPlaceholder) conv.removeNode(turn.assistantItemId).items else conv.items
                }
                    .map { item ->
                        val isTurnAssistant = item.id == turn.assistantItemId && item.role == "assistant"
                        if (item.role == "assistant" &&
                            (isTurnAssistant || item.pending || item.streamPhase != null || item.tools.any { it.status == ToolStatus.Running })
                        ) {
                            item.copy(
                                pending = false,
                                streamPhase = null,
                                elapsedMs = if (isTurnAssistant) turnElapsedMs else item.elapsedMs,
                                tokens = if (isTurnAssistant) turn.totalTokens.takeIf { it > 0L } else item.tokens,
                                knowledgeRefs = if (isTurnAssistant) {
                                    mergeKnowledgeRefs(item.knowledgeRefs, turnKnowledgeRefs)
                                } else {
                                    item.knowledgeRefs
                                },
                                tools = item.tools.map { tool ->
                                    if (tool.status == ToolStatus.Running) {
                                        tool.copy(status = ToolStatus.Failed, resultSummary = tool.resultSummary ?: "已中断")
                                    } else {
                                        tool
                                    }
                                },
                            )
                        } else {
                            item
                        }
                    }
                conv.copy(items = cleaned, updatedAt = System.currentTimeMillis())
            }
            val stoppedByUser = turn.stopRequested
            if (!terminalHandled) {
                val item = findItem(convId, turn.assistantItemId)
                val hasPartial = item != null &&
                    (item.text.isNotBlank() || item.thinking.isNotBlank() || item.tools.isNotEmpty() || item.images.isNotEmpty() ||
                        item.deliveredFiles.isNotEmpty())
                // 最后一轮模型输出（只在它没有调用工具时取正文）：用于判断「只宣布下一步却没动手」。
                // 旧数据没有 rounds 时退回整条正文。
                val lastRound = item?.rounds?.lastOrNull()
                val finalRoundText = when {
                    lastRound != null -> if (lastRound.callIds.isEmpty()) lastRound.text else ""
                    else -> item?.text.orEmpty()
                }
                when {
                    failure != null -> appendNotice(
                        convId,
                        failureNotice(failure.message?.takeIf { it.isNotBlank() } ?: failure.toString()),
                    )
                    stoppedByUser -> appendNotice(convId, ChatNotice(kind = NoticeKind.Stopped))
                    // 模型写满输出上限被截断：正文通常停在半句话上，补一条带「继续」的通知让用户接着写。
                    lastStopReason == StopReason.LENGTH && hasPartial ->
                        appendNotice(convId, ChatNotice(kind = NoticeKind.Truncated))
                    // 模型正常结束（stop）却没调工具、正文停在「…：」这类半句话上，或者只说了「下一步要做什么」
                    // 却没真的去做（自动续跑用完仍是如此）：提示没写完并给出「继续」。
                    lastStopReason == StopReason.STOP && hasPartial &&
                        (
                            IncompleteReplyDetector.looksUnfinished(item?.text.orEmpty()) ||
                                (
                                    !chatOnlyForConversation(convId) &&
                                        IncompleteReplyDetector.announcesAction(finalRoundText)
                                    )
                            ) ->
                        appendNotice(convId, ChatNotice(kind = NoticeKind.Incomplete))
                    lastStopReason != null && item?.text.isNullOrBlank() && item?.images.isNullOrEmpty() &&
                        item?.deliveredFiles.isNullOrEmpty() ->
                        appendNotice(convId, ChatNotice(kind = NoticeKind.EmptyResult))
                }
            }
            // 追问的 steer 消息没来得及被模型取走（停止 / 输出异常 / 恰好收尾的竞态）：随轮次清掉残留的 steer，
            // 免得下一轮开头被突然注入旧追问；自然收尾的会在这轮收尾后把追问当下一轮接着发出去。
            val leftoverSupplements = turn.pendingSupplements.toList()
            if (leftoverSupplements.isNotEmpty()) {
                turn.pendingSupplements.clear()
                turn.agent.clearSteeringQueue()
            }
            // 只摘掉本轮自己的登记：同一会话不会有第二轮并行，其他会话的运行完全不受影响。
            if (activeTurns[convId] === turn) activeTurns.remove(convId)
            if (convId !in activeTurns.keys) {
                runningConversationIds = runningConversationIds - convId
                ConversationRunState.setRunning(convId, false)
                workspaceStore.setRunning(convId, false)
            }
            val failedRun = failure != null || lastStopReason == StopReason.ERROR || lastStopReason == StopReason.OUTPUT_ANOMALY
            // 浮层运行态：当前会话的轮次结束，或所有会话都跑完了，才把浮层切到结束；其他后台会话仍在跑时保持运行态。
            if (convId == currentConversationId || activeTurns.isEmpty()) {
                AgentRunControl.onRunFinished(failed = failedRun, conversationId = convId)
            }
            // 设置 → 虚拟屏：任务结束后按开关自动把本轮会话名下的虚拟屏「交回给用户」（应用落到主屏前台）或「释放以省电」（直接关闭虚拟屏）。
            // 「结束后延迟释放」为「不释放」时整段跳过，虚拟屏保持原样。低版本 Android（API < 34）没有虚拟屏，整段跳过。
            val vdAutoHandBack = settings.virtualDisplayAutoHandBack
            val vdReleasePower = settings.virtualDisplayReleaseToSavePower
            val delaySec = VirtualDisplayReleaseDelay.normalize(settings.virtualDisplayReleaseDelaySec)
            if ((vdAutoHandBack || vdReleasePower) &&
                LowSdkPolicy.supportsVirtualDisplay &&
                delaySec != VirtualDisplayReleaseDelay.NEVER
            ) {
                val displayManager = VirtualDisplayManager.get(appContext)
                pendingVirtualDisplayRelease.remove(convId)?.cancel()
                if (delaySec > 0) {
                    // 设置 → 虚拟屏「结束后延迟释放」：等设定秒数再交回 / 释放；期间同一会话又开新任务则取消。
                    var pending: Job? = null
                    val job = viewModelScope.launch {
                        try {
                            delay(delaySec * 1_000L)
                            if (activeTurns.containsKey(convId)) return@launch
                            // 等待期间改成了「不释放」：这次也不交回、不释放。
                            val currentDelay = VirtualDisplayReleaseDelay.normalize(settings.virtualDisplayReleaseDelaySec)
                            if (currentDelay == VirtualDisplayReleaseDelay.NEVER) return@launch
                            runVirtualDisplayFinish(displayManager, convId, vdAutoHandBack, vdReleasePower)
                        } finally {
                            if (pendingVirtualDisplayRelease[convId] === pending) {
                                pendingVirtualDisplayRelease.remove(convId)
                            }
                        }
                    }
                    pending = job
                    pendingVirtualDisplayRelease[convId] = job
                } else {
                    viewModelScope.launch {
                        runVirtualDisplayFinish(displayManager, convId, vdAutoHandBack, vdReleasePower)
                    }
                }
            }
            val runStatus = when {
                failedRun -> RunStatus.FAILED
                stoppedByUser -> RunStatus.ABORTED
                lastStopReason == StopReason.ABORTED -> RunStatus.INTERRUPTED
                else -> RunStatus.COMPLETED
            }
            viewModelScope.launch {
                withContext(persistDispatcher) {
                    vaporStore.finishRun(turn.runId, runStatus, System.currentTimeMillis())
                }
            }
            if (activeRunIds[convId] == turn.runId) activeRunIds.remove(convId)
            flushPersist(convId)
            // 计划任务：这一轮收尾后把结果（成功 / 失败 + 回答正文 + 会话 id）回报给 PlannedTaskRunner。
            plannedTaskWatchers.remove(convId)?.let { callback ->
                val finalText = findItem(convId, turn.assistantItemId)?.text.orEmpty().trim()
                val errorDetail = when {
                    failure != null -> failure.message?.takeIf { it.isNotBlank() } ?: failure.toString()
                    runStatus == RunStatus.COMPLETED -> null
                    stoppedByUser -> "任务被手动停止"
                    runStatus == RunStatus.INTERRUPTED -> "任务被中断"
                    lastStopReason == StopReason.OUTPUT_ANOMALY -> "输出异常，已终止"
                    lastStopReason == StopReason.ERROR -> "模型请求失败"
                    else -> "任务执行失败"
                }
                runCatching {
                    callback(
                        PlannedTaskTurnResult(
                            conversationId = convId,
                            text = finalText,
                            failed = runStatus != RunStatus.COMPLETED,
                            error = errorDetail,
                        ),
                    )
                }
            }
            refreshContextStatsIfCurrent(convId)
            // 自动化 · 经验卡提示：本轮正常完成且工具步骤达到阈值时，不自动调用模型，也不弹居中确认框，
            // 而是在对话流末尾（助手正文后面）内联显示建议，用户点确认后才请求一次模型（失败/中止/截断不提示）。
            val turnSucceeded = failure == null && !stoppedByUser && runStatus == RunStatus.COMPLETED && lastStopReason != StopReason.LENGTH
            // 小模型 · 自动总结标题：设置里开启后，首轮对话正常结束时用小模型把标题概括一下（开关默认关闭）。
            if (turnSucceeded && settings.smallModel.autoTitle) {
                maybeAutoSummarizeTitle(convId, turn.assistantItemId)
            }
            // 「推测三个问题」：开关打开且本轮正常结束时，用本次对话请求的模型根据最近对话推测 3 个可点击的追问，显示在回复下方。
            if (turnSucceeded && settings.suggestThreeQuestions) {
                maybeSuggestFollowUpQuestions(convId, turn.assistantItemId)
            }
            if (turnSucceeded) {
                val conv = conversations.firstOrNull { it.id == convId }
                val assistant = findItem(convId, turn.assistantItemId)
                if (conv != null && assistant != null && assistant.tools.isNotEmpty()) {
                    val stepCount = assistant.tools.size
                    if (!chatOnlyForConversation(convId) && ExperienceBank.shouldPromptExtraction(settings, stepCount)) {
                        val promptKey = "$convId|${assistant.id}"
                        if (experiencePromptedTurns.add(promptKey)) {
                            val experienceTurn = experienceTurnOf(conv, assistant)
                            if (experienceTurn != null) {
                                experienceSuggestion = ExperienceSuggestion(
                                    conversationId = convId,
                                    assistantItemId = assistant.id,
                                    conversationTitle = conv.title,
                                    stepCount = stepCount,
                                    threshold = settings.automation.clamped().promptThreshold,
                                    turn = experienceTurn,
                                )
                            }
                        }
                    }
                }
            }
            // 自动朗读：只朗读用户正看着的这个会话（后台会话结束时不突然出声）；本轮正常结束且开关打开时，
            // 用离线合成读出回答，模型未下载会给出下载提示。
            // 已开启「边生成边朗读」的轮次：阶段正文和最终回答在流式输出时就已经读过，这里只做收尾
            // （正常结束冲刷最后一句；失败 / 被停止则掐掉还没读完的部分，不再整段重读）。
            // 收尾不要求 convId 仍是当前会话：用户中途切走 / 删掉会话时也必须把实时朗读会话关掉，
            // 否则播放协程一直等下一句，「正在朗读」状态再也清不掉。
            val liveOwner = turn.liveSpeechOwner
            if (liveOwner != null) {
                turn.liveSpeechOwner = null
                if (failure == null && !stoppedByUser) voice.endLiveSpeak(liveOwner) else voice.cancelLiveSpeak(liveOwner)
            } else if (failure == null && !stoppedByUser && convId == currentConversationId && settings.voice.autoReadReplies) {
                val finalText = findItem(convId, turn.assistantItemId)?.text
                if (!finalText.isNullOrBlank()) voice.speak(finalText, settings.voice)
            }
            // 追问正好赶上这一轮自然收尾（极窄的竞态）：追问气泡已经在流里了，别让它悬空——直接作为下一轮接着跑
            // （不重复追加用户气泡）；被停止 / 失败 / 结果异常时不自动续跑，只保留流里的追问。
            if (leftoverSupplements.isNotEmpty() && !stoppedByUser && failure == null && !terminalHandled &&
                convId !in runningConversationIds && convId !in compactingIds
            ) {
                val first = leftoverSupplements.first()
                leftoverSupplements.drop(1).forEach { text ->
                    setQueued(convId, ChatQueueReducer.enqueue(queues[convId].orEmpty(), QueuedMessage(nextQueueId++, text, text)))
                }
                launchTurn(convId, promptText = first, continueRun = false, images = emptyList())
            }
            // 队列续跑：正常结束自动发出该会话的下一条排队消息（后台会话也照常续跑）；用户主动停止则保留队列，插话消息除外。
            drainQueueAfterTurn(convId, stoppedByUser)
            // 保活前台服务：必须放在 drainQueueAfterTurn 之后——队列续跑会在里面同步登记新的 activeTurn 并保持服务；
            // 若先停服务再续跑，App 在后台时 startForegroundService 会被系统拒绝，续跑的那一轮就没有前台服务保活。
            // 还有别的会话在后台跑、或队列已经续跑时 activeTurns 非空，不会停。
            if (activeTurns.isEmpty()) {
                stopRunService()
                // 任务在后台跑完：悬浮球收起后只用一条通知提醒结果（前台看着对话时不打扰）。
                if (!stoppedByUser &&
                    (runStatus == RunStatus.COMPLETED || runStatus == RunStatus.FAILED) &&
                    !studio.unl.vapor.wake.WakeRuntime.appForeground
                ) {
                    val convTitle = conversations.firstOrNull { it.id == convId }?.title.orEmpty()
                    val preview = findItem(convId, turn.assistantItemId)?.text.orEmpty()
                        .lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
                    runCatching {
                        studio.unl.vapor.chat.RunNotice.notifyFinished(
                            context = getApplication(),
                            settings = settings.notification,
                            conversationId = convId,
                            title = convTitle,
                            preview = preview,
                            failed = runStatus == RunStatus.FAILED,
                        )
                    }
                }
            }
        }

        /**
         * 编辑某条已发出的用户消息并自动重试：先在原消息的父节点下挂一条改过内容的同级用户消息并切过去，
         * 再把模型转录回退到这一轮之前立即重新发送；原消息与后续回复保留为另一条分支，可在会话树里切换。
         */
        fun editUserMessage(itemId: Long, newText: String) {
            val convId = currentConversationId
            if (convId.isEmpty()) return
            if (isRunning || compacting) {
                // 不能静默 return：输入框里的编辑态已被清掉，不给提示的话用户以为改了、其实没发出。
                // 把改好的文本还回输入框（引导等当前轮结束后再提交），并说明原因。
                showErrorPrompt(
                    if (compacting) "当前会话正在压缩上下文，暂时不能编辑重发。改好的内容已放回输入框，等压缩完成后再次发送即可。"
                    else "当前会话正在运行，暂时不能编辑重发。改好的内容已放回输入框，等这一轮结束（或先点停止）后再发送即可。",
                    title = "暂时不能修改",
                )
                restoreComposerText(newText)
                return
            }
            val conv = conversations.firstOrNull { it.id == convId } ?: return
            val visible = conv.visibleItems()
            val anchor = visible.firstOrNull { it.id == itemId }?.takeIf { it.role == "user" } ?: return
            val input = newText.trim()
            val attachments = anchor.attachments
            if (input.isEmpty() && attachments.isEmpty()) return
            val images = attachments.filter { it.isImage }
            val userItems = visible.filter { it.role == "user" }
            val anchorOrdinal = userItems.indexOfFirst { it.id == anchor.id }
            val agent = ensureAgent(convId)
            val transcript = agent.state.messages
            val boundary = TurnHistory.transcriptUserIndex(
                transcript = transcript,
                prompts = userItems.map { it.prompt ?: it.text },
                anchorOrdinal = anchorOrdinal,
            )
            agent.state.messages = if (boundary >= 0) {
                transcript.subList(0, boundary).toList()
            } else {
                // 该轮已被压缩成摘要（或转录里找不到）：保留系统消息与已有摘要，避免把摘要代表的更早上下文一起清空。
                preservedPrefixWithoutTurn(transcript)
            }
            // 编辑重发：文件附件仍注入清单，图片附件由 launchTurn 直接随消息发出。
            val manifestBlock = attachmentLibrary.manifestBlock(attachments)
            val finalPrompt = when {
                manifestBlock.isEmpty() -> input
                input.isBlank() -> manifestBlock
                else -> "$input\n\n$manifestBlock"
            }
            val edited = ChatItem(
                id = nextId(),
                role = "user",
                text = input,
                prompt = finalPrompt,
                attachments = attachments,
                parentId = anchor.parentId,
            )
            mutateConversation(convId) { c ->
                c.editUserBranch(anchor.id, edited).copy(updatedAt = System.currentTimeMillis())
            }
            error = null
            flushPersist(convId)
            launchTurn(
                convId,
                promptText = finalPrompt,
                continueRun = false,
                images = images,
            )
        }

        /**
         * 重试 / 重新生成某条消息所属轮次：回退转录到该用户消息之前，把当前分支指针移到这条用户消息，
         * 再从它重新发送。旧的后续回复不删除，而是作为同一父节点下的另一条分支保留在会话树里。
         */
        fun regenerateFrom(itemId: Long) {
            val convId = currentConversationId
            if (convId.isEmpty()) return
            if (isRunning || compacting) {
                // 不静默丢弃：明确告诉用户为什么现在不能重新生成。
                showErrorPrompt(
                    if (compacting) "当前会话正在压缩上下文，暂时不能重新生成。请等压缩完成后再试。"
                    else "当前会话正在运行，暂时不能重新生成。请等这一轮结束（或先点停止）后再试。",
                    title = "暂时不能重新生成",
                )
                return
            }
            val conv = conversations.firstOrNull { it.id == convId } ?: return
            val visible = conv.visibleItems()
            val anchorIndex = TurnHistory.anchorIndex(visible, itemId)
            if (anchorIndex < 0) return
            val anchor = visible[anchorIndex]
            val promptText = anchor.prompt ?: anchor.text
            val images = anchor.attachments.filter { it.isImage }
            val userItems = visible.filter { it.role == "user" }
            val anchorOrdinal = userItems.indexOfFirst { it.id == anchor.id }
            val agent = ensureAgent(convId)
            val transcript = agent.state.messages
            val boundary = TurnHistory.transcriptUserIndex(
                transcript = transcript,
                prompts = userItems.map { it.prompt ?: it.text },
                anchorOrdinal = anchorOrdinal,
            )
            agent.state.messages = if (boundary >= 0) {
                transcript.subList(0, boundary).toList()
            } else {
                // 该轮已被压缩成摘要（或转录里找不到）：保留系统消息与已有摘要，避免把摘要代表的更早上下文一起清空。
                preservedPrefixWithoutTurn(transcript)
            }
            mutateConversation(convId) { c ->
                c.copy(activeLeafId = anchor.id, updatedAt = System.currentTimeMillis())
            }
            error = null
            flushPersist(convId)
            launchTurn(
                convId,
                promptText = promptText,
                continueRun = false,
                images = images,
            )
        }

        /** 兼容旧入口：重试最新一轮。 */
        fun retryLastTurn() {
            val convId = currentConversationId
            if (convId.isEmpty()) return
            val lastUser = conversations.firstOrNull { it.id == convId }?.visibleItems()?.lastOrNull { it.role == "user" } ?: return
            regenerateFrom(lastUser.id)
        }

        /** 某条消息所属轮次之后还有多少轮对话（用于确认框提示）。 */
        fun laterTurnCount(itemId: Long): Int {
            val conv = conversations.firstOrNull { it.id == currentConversationId } ?: return 0
            return TurnHistory.laterTurnCount(conv.visibleItems(), itemId)
        }

        /**
         * 继续：保留已经完成的工具步骤与已展示的部分输出，把已流出的正文 / 思考放回模型上下文，
         * 并追加一条续写指令，让模型从断开的地方接着写；新输出继续追加到同一条助手气泡里。
         * 只有完全没有任何可承接内容时，才退化为 [retryLastTurn]。
         */
        fun continueLastTurn(noticeItemId: Long? = null) {
            val convId = currentConversationId
            if (convId.isEmpty() || isRunning || compacting) return
            val conv = conversations.firstOrNull { it.id == convId } ?: return
            val visible = conv.visibleItems()
            val lastUserIndex = visible.indexOfLast { it.role == "user" }
            if (lastUserIndex < 0) return
            val agent = ensureAgent(convId)
            val latestItems = visible.drop(lastUserIndex + 1)
            val partialItem = latestItems.lastOrNull { it.role == "assistant" }
            val stateModel = agent.state.model
            val preparation = prepareContinuation(
                transcript = agent.state.messages,
                fallbackText = partialItem?.text.orEmpty(),
                fallbackThinking = partialItem?.thinking.orEmpty(),
                api = stateModel.api,
                provider = stateModel.provider,
                model = stateModel.id,
            )
            if (preparation.plan == ContinuePlan.RetryFresh) {
                retryLastTurn()
                return
            }
            agent.state.messages = preparation.messages
            error = null
            // 续写开始后去掉旧失败 / 中断通知，避免旧错误一直挂在正在续写的气泡下面。
            val staleNoticeId = noticeItemId ?: latestItems.lastOrNull { it.role == "notice" }?.id
            if (staleNoticeId != null && findItem(convId, staleNoticeId)?.role == "notice") {
                removeItem(convId, staleNoticeId)
            }
            launchTurn(
                convId,
                promptText = null,
                continueRun = true,
                continueFromItemId = partialItem?.id,
            )
        }

        /** 删除某条消息所属轮次（该轮用户消息及其后的整棵子树），并同步回退转录；会话空了就一并移除。 */
        fun deleteTurnFrom(itemId: Long) {
            val convId = currentConversationId
            if (convId.isEmpty() || isRunning || compacting) return
            val conv = conversations.firstOrNull { it.id == convId } ?: return
            val visible = conv.visibleItems()
            val anchorIndex = TurnHistory.anchorIndex(visible, itemId)
            if (anchorIndex < 0) return
            val anchor = visible[anchorIndex]
            val userItems = visible.filter { it.role == "user" }
            val anchorOrdinal = userItems.indexOfFirst { it.id == anchor.id }
            // 还没创建 Agent 的会话（重启后直接删除某轮）也要同步回退恢复出来的转录。
            val liveAgent = agents[convId]
            // 后台补读还没轮到这条会话时先把它读出来，保证回退是在完整转录上做的（而不是当作空转录跳过）。
            ensureTranscriptLoaded(convId)
            transcriptsSettled += convId
            val transcript = liveAgent?.state?.messages ?: restoredTranscripts[convId]
            if (transcript != null) {
                val boundary = TurnHistory.transcriptUserIndex(
                    transcript = transcript,
                    prompts = userItems.map { it.prompt ?: it.text },
                    anchorOrdinal = anchorOrdinal,
                )
                val trimmed = if (boundary >= 0) {
                    transcript.subList(0, boundary).toList()
                } else {
                    preservedPrefixWithoutTurn(transcript)
                }
                if (liveAgent != null) {
                    liveAgent.state.messages = trimmed
                } else {
                    restoredTranscripts[convId] = trimmed
                }
            }
            val pruned = conv.removeSubtree(anchor.id)
            val remaining = pruned.items
            val removedItems = conv.items.filterNot { item -> remaining.any { it.id == item.id } }
            // 编辑消息会与原分支共用同一份附件文件：仍被其他分支节点引用的文件不能删。
            val remainingPaths = remaining.flatMapTo(HashSet()) { item -> item.attachments.flatMap { it.storagePaths } }
            val removedFiles = removedItems
                .flatMap { removed -> removed.attachments.flatMap { it.storagePaths } }
                .filterNot { it in remainingPaths }
            discardAttachmentFiles(removedFiles)
            if (remaining.isEmpty()) {
                agents.remove(convId)?.reset()
                turnReasoning.remove(convId)
                restoredTranscripts.remove(convId)
                conversations = conversations.filterNot { it.id == convId }
                currentConversationId = ""
                saveSelectedConversation()
                // 会话被删空回到新建页：按「上次新建会话的配置」重置待选值，再按「离开的模式 → 新建页待选模式」恢复开关快照。
                resetNewChatDraftToLastConfig()
                syncModeSwitchesAfterConversationSwitch(conv.chatOnly)
                clearQueuedMessages(convId)
                workspaceStore.remove(convId)
                deletePersistedConversation(convId)
            } else {
                mutateConversation(convId) { pruned.copy(updatedAt = System.currentTimeMillis()) }
                flushPersist(convId)
            }
            error = null
            refreshContextStats()
        }

        /** 停止当前会话正在跑的那一轮（其他后台会话不受影响，仍继续执行）。 */
        fun stop() {
            val turn = activeTurns[currentConversationId] ?: return
            turn.stopRequested = true
            turn.agent.abort()
            // 用户手动停止 = 暂停当前持续目标（对齐 pi-goal：中止正在进行的轮次会暂停目标，之后 /goal resume 继续）。
            pauseActiveGoal(currentConversationId, GoalPauseReason.USER_STOP)
        }

        /** 重试观察者可能在 IO 线程回调；统一切回主线程再改界面状态。 */
        private fun onMainThread(block: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                block()
            } else {
                viewModelScope.launch { block() }
            }
        }

        private fun appendNotice(convId: String, notice: ChatNotice): Long {
            val id = nextId()
            mutateConversation(convId) { conv ->
                conv.appendNode(ChatItem(id, "notice", "", notice = notice))
                    .copy(updatedAt = System.currentTimeMillis())
            }
            return id
        }

        /**
         * 把临时通知（如重试中）插到 [beforeId] 之前展示：树上把它串进链里（成为 before 的父节点，
         * before 改挂到通知下），这样当前分支的可见路径上它仍排在 before 前面。
         */
        private fun insertItemBefore(convId: String, beforeId: Long, item: ChatItem): Long {
            mutateConversation(convId) { conv ->
                val target = conv.items.firstOrNull { it.id == beforeId }
                if (target == null) {
                    conv.appendNode(item)
                } else {
                    val node = item.copy(parentId = target.parentId)
                    val rewired = conv.items.map { if (it.id == target.id) it.copy(parentId = node.id) else it }
                    conv.copy(items = rewired + node)
                }
            }
            return item.id
        }

        private fun removeItem(convId: String, itemId: Long) {
            mutateConversation(convId) { conv -> conv.removeNode(itemId) }
        }

    // ---- 斜杠内置命令（对应 Pi 的 built-in commands，由宿主本地执行）----

    private fun executeBuiltIn(name: String, argsRaw: String) {
        val args = argsRaw.trim()
        when (name) {
            "name" -> runNameCommand(args)
            "goal" -> runGoalCommand(args)
            "compact" -> {
                val convId = currentConversationId
                if (convId.isEmpty()) {
                    appendCommandNotice("当前没有可压缩的上下文")
                } else if (convId in runningConversationIds || convId in compactingIds) {
                    appendCommandNotice("当前会话正在运行或压缩中，请稍后再压缩", convId)
                } else {
                    compactingIds = compactingIds + convId
                    viewModelScope.launch { compactNow(convId, args) }
                }
            }
        }
    }

    internal fun resolveModel(query: String): Pair<ProviderProfile, ProviderModel>? {
        val groups = settings.enabledGroups
        val slash = query.indexOf('/')
        if (slash > 0) {
            val providerPart = query.substring(0, slash).trim()
            val modelPart = query.substring(slash + 1).trim()
            for ((provider, models) in groups) {
                if (provider.name.equals(providerPart, ignoreCase = true) ||
                    provider.id.equals(providerPart, ignoreCase = true)
                ) {
                    models.firstOrNull {
                        it.modelId.equals(modelPart, ignoreCase = true) || it.title.equals(modelPart, ignoreCase = true)
                    }?.let { return provider to it }
                }
            }
        }
        groups.forEach { (provider, models) ->
            models.firstOrNull {
                it.modelId.equals(query, ignoreCase = true) || it.title.equals(query, ignoreCase = true)
            }?.let { return provider to it }
        }
        groups.forEach { (provider, models) ->
            models.firstOrNull { it.modelId.contains(query, ignoreCase = true) || it.title.contains(query, ignoreCase = true) }
                ?.let { return provider to it }
        }
        return null
    }

    /** `/name [name]`：不带参数显示当前会话名，带参数重命名。 */
    private fun runNameCommand(args: String) {
        val conv = conversations.firstOrNull { it.id == currentConversationId }
        when {
            conv == null -> appendCommandNotice("当前没有会话")
            args.isEmpty() -> appendCommandNotice("当前会话名：${conv.title}")
            else -> {
                renameConversation(conv.id, args)
                appendCommandNotice("已重命名会话：$args")
            }
        }
    }

    /**
     * `/goal [参数]`：持续目标（Goal）的宿主侧入口，对应 pi-goal 的 /goal 命令。
     * - `/goal`：查看当前目标状态；
     * - `/goal <目标>`：新建目标并立刻发一条消息开始推进；
     * - `/goal pause` / `/goal resume` / `/goal clear`：暂停 / 恢复（重置自动续跑预算）/ 清除。
     */
    private fun runGoalCommand(args: String) {
        val convId = currentConversationId
        val target = convId.takeIf { it.isNotEmpty() }
        val goal = target?.let { id -> runCatching { goalStore.load(id) }.getOrNull() }
        when (val cmd = args.trim().lowercase()) {
            "", "status" -> appendCommandNotice(GoalLogic.describe(goal), target)
            "pause" -> {
                val paused = target != null && goal != null && goal.isActive &&
                    pauseActiveGoal(target, GoalPauseReason.USER_COMMAND)
                appendCommandNotice(if (paused) "已暂停持续目标，输入 /goal resume 继续" else "当前没有进行中的持续目标", target)
            }
            "resume" -> {
                if (target == null || goal == null || goal.status != GoalStatus.PAUSED) {
                    appendCommandNotice("当前没有已暂停的持续目标", target)
                } else {
                    GoalLogic.resume(goal, goalStore.now())?.let { goalStore.save(target, it) }
                    appendCommandNotice("已恢复持续目标，继续推进", target)
                    submit("继续推进当前持续目标。", interrupt = false)
                }
            }
            "clear" -> {
                if (target != null) runCatching { goalStore.clear(target) }
                appendCommandNotice("已清除持续目标", target)
            }
            else -> when {
                goal != null && goal.isActive ->
                    appendCommandNotice("当前已有进行中的持续目标，先完成或 /goal clear 后再新建", target)
                target == null -> appendCommandNotice("当前没有会话，无法创建持续目标")
                else -> when (val result = GoalLogic.create(goal, args, "", null, goalStore.now())) {
                    is GoalActionResult.Error -> appendCommandNotice(result.text, target)
                    is GoalActionResult.Ok -> {
                        result.goal?.let { goalStore.save(target, it) }
                        appendCommandNotice("已设置持续目标：$args", target)
                        // 直接以这段目标描述开跑：模型读到目标附注后开始执行；停下时由 goalContinuation 自动续跑。
                        submit(args, interrupt = false)
                    }
                }
            }
        }
    }

    /** 命令的本地输出：写成一条 role="command" 的提示条目，不进模型上下文；首屏没有会话时顺手建一个。 */
    private fun appendCommandNotice(text: String, targetConvId: String? = null) {
        val convId = targetConvId ?: currentConversationId.ifEmpty { createConversation("命令") }
        appendItem(convId, role = "command", text = text)
    }

    /** `/compact [instructions]`：立即把较早的消息压成一条摘要，保留最近若干条与系统消息。 */
    private suspend fun compactNow(convId: String, instructions: String) {
        // 调用方通常已同步占位 compactingIds；这里兜底兼容旧调用路径。
        if (convId !in compactingIds) compactingIds = compactingIds + convId
        try {
            // 重启后还没发过消息的会话也可压缩：ensureAgent 会挂回持久化的转录。
            val agent = ensureAgent(convId)
            val messages = agent.state.messages
            val systemMessages = messages.filterIsInstance<SystemMessage>()
            val conversation = messages.filterNot { it is SystemMessage }
            // 与自动压缩共用最近窗口规则（条数 + token 预算 + 工具调用边界），不再固定只按条数切。
            val (older, recent) = compactor.splitForManualCompaction(conversation)
            if (older.isEmpty()) {
                // 手动压缩不受上下文长短限制；走到这里只剩 1 条消息或工具调用边界无法拆分的情况。
                appendCommandNotice("当前没有可压缩的上下文", convId)
                return
            }
            // 已经压过一次（首条是摘要消息）时，把旧摘要作为 previousSummary 做增量合并，而不是把它当普通用户消息重摘。
            val existingSummary = (older.firstOrNull() as? UserMessage)?.text
                ?.takeIf { it.startsWith(ContextCompactor.SUMMARY_PREFIX) }
                ?.removePrefix(ContextCompactor.SUMMARY_PREFIX)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val delta = if (existingSummary != null) older.drop(1) else older
            val summary = if (delta.isEmpty() && existingSummary != null) {
                existingSummary
            } else {
                summarizeWithModel(delta, instructions, previousSummary = existingSummary, sessionId = convId).trim()
            }
            if (summary.isEmpty()) {
                appendCommandNotice("压缩失败：模型没有返回摘要", convId)
                return
            }
            val summaryMessage = UserMessage(
                content = listOf(TextContent("${ContextCompactor.SUMMARY_PREFIX}\n$summary")),
            )
            agent.state.messages = systemMessages + summaryMessage + recent
            // 同步登记到压缩缓存：下一次自动压缩直接复用，避免把刚压好的摘要再重摘一遍。
            orchestrator.adoptCompactionSummary(agent, listOf(summaryMessage), summary)
            // 历史被摘要重写：旧界面树可能已不在模型上下文里，作废虚拟屏的增量界面树基线（下一次动作回全量树）。
            runCatching { VirtualDisplayManager.get(appContext).invalidateTreeBaseline(convId) }
            appendCommandNotice("已压缩上下文：${older.size} 条消息 → 摘要 + 最近 ${recent.size} 条", convId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            appendCommandNotice("压缩失败：${t.message ?: t}", convId)
        } finally {
            compactingIds = compactingIds - convId
            refreshContextStatsIfCurrent(convId)
            flushPersist(convId)
            // 压缩期间新输入的消息在队列里，压缩结束后立刻续发。
            drainQueueAfterTurn(convId, stoppedByUser = false)
        }
    }

    private companion object {
        /** 自动总结标题每个会话最多尝试的次数（首轮失败后允许后续轮次重试）。 */
        const val MAX_TITLE_SUMMARY_ATTEMPTS = 3
        /** 自动总结标题失败提示条自动收起的时间（界面侧的淡出动画在 5 秒时开始）。 */
        const val TITLE_SUMMARY_FAILURE_BANNER_MS = 5_400L
        /** 开启分支提示条自动收起的时间（界面侧的淡出动画在 8 秒时开始）。 */
        const val BRANCH_CREATED_BANNER_MS = 8_400L

        /** 本轮临时附注总预算（字符）：项目清单 / 知识库 / 记忆 / 经验 / 通知合计不超过它，超出按块截断。 */
        const val MAX_TURN_CONTEXT_CHARS = 24_000
        const val MAX_PROJECT_CONTEXT_CHARS = 3_000
        const val MAX_KNOWLEDGE_CONTEXT_CHARS = 3_000
        /** 每条回答最多保留的引用条数（消息下方「参考资料」面板展示上限，与 [Source N] 顺序一致）。 */
        const val MAX_KNOWLEDGE_REFS = 8
        /** 单条引用保存的片段正文字符上限（避免消息 payload 过大）。 */
        const val MAX_KNOWLEDGE_REF_CHARS = 1_200
        const val MAX_MEMORY_CONTEXT_CHARS = 4_000
        /** 经验库手动注入块预算：必须远大于头部说明（约 1.3k 字）与卡片正文，否则卡片步骤会被截掉、模型看不到。 */
        const val MAX_EXPERIENCE_CONTEXT_CHARS = 10_000
        const val MAX_NOTICE_CONTEXT_CHARS = 2_000
        /** 加速模式执行期屏幕变化采样间隔（毫秒）：本地缩略图/摘要 diff 很轻，250ms 兼顾及时性与耗电。 */
        const val SCREEN_WATCH_INTERVAL_MS = 250L
        /** 视为「模型读屏」的工具名：结果成功返回即记下读屏时间。 */
        val SPEED_SCREEN_READ_TOOLS = setOf("display", "foreground", "screenshot")
    }

    private fun createConversation(
        firstPrompt: String,
        originTag: String? = null,
        /** 非空时覆盖新会话的对话模式（默认沿用 [pendingChatOnly]）。 */
        chatOnlyOverride: Boolean? = null,
        /**
         * 非空时覆盖新会话绑定的人格 id（空串表示默认人格；小帮手继承用户当前选中的人格）；
         * null 时沿用新建页待选人格 [pendingPersonaId]。
         */
        personaIdOverride: String? = null,
    ): String {
        val now = System.currentTimeMillis()
        val id = "conv-${nextConversationSeq++}-$now"
        val createdChatOnly = chatOnlyOverride ?: pendingChatOnly
        // 新建页打开了「临时会话」开关才建临时会话；系统小帮手 / 计划任务等程序化会话不走临时会话。开关随建会话消费掉。
        val ephemeral = pendingEphemeral && originTag == null && chatOnlyOverride == null
        pendingEphemeral = false
        // 项目会话：首屏在某个项目内新建时带入归属；失效 / 已删项目不再归属。
        val projectId = pendingProjectId?.takeIf { pid -> projects.any { it.id == pid } }
        // 新对话绑定首屏待选人格（没有选就是默认人格；自定义人格与预设人格都可以）；建会话后不再提供改绑入口。
        // 传入 personaIdOverride 时按覆盖的人格 id 绑定（小帮手继承用户当前选中的人格；空串即默认人格）。
        val targetPersonaId = personaIdOverride ?: pendingPersonaId
        val pendingPersona = allPersonas.firstOrNull { it.id == targetPersonaId }
        // 角色扮演人格带开场白：开场白与备选开场白作为同级根节点挂在树上，第一条为当前分支，可用滑动箭头切换。
        val greetingItems = pendingPersona?.let { buildGreetingItems(it) }.orEmpty()
        val title = if (greetingItems.isNotEmpty()) {
            pendingPersona?.name?.trim()?.takeIf { it.isNotEmpty() } ?: defaultConversationTitle(firstPrompt)
        } else {
            defaultConversationTitle(firstPrompt)
        }
        conversations = listOf(
            Conversation(
                id = id,
                title = title,
                items = greetingItems,
                updatedAt = now,
                pinned = false,
                createdAt = now,
                knowledgeBaseIds = pendingKnowledgeBaseIds,
                personaId = pendingPersona?.id,
                projectId = projectId,
                tags = ConversationTags.normalize(listOfNotNull(originTag)),
                chatOnly = createdChatOnly,
                activeLeafId = greetingItems.firstOrNull()?.id,
                ephemeral = ephemeral,
            ),
        ) + conversations
        // 新建页用的这份配置成为「上次新建会话的配置」：之后新建页默认整份沿用它（持久化，重启后仍生效）。
        // 系统小帮手（带 chatOnlyOverride / 来源标签）等程序化会话、以及临时会话（离开即弃，不留痕）不改写这份默认。
        if (originTag == null && chatOnlyOverride == null && personaIdOverride == null && !ephemeral) {
            rememberLastNewChatConfig(
                NewChatConfig(
                    chatOnly = createdChatOnly,
                    personaId = pendingPersona?.id.orEmpty(),
                    knowledgeBaseIds = pendingKnowledgeBaseIds,
                    projectId = projectId,
                ),
            )
        }
        // 新建页的待选值保持这次会话的配置（知识库 / 项目不再清空）；会话已建好，收起沿用原会话配置的提示条。
        dismissNewChatCarryState()
        // 空白首屏的草稿工作台（浏览器标签 / 终端）转正到新会话 id，发送首条消息后现场不丢。
        workspaceStore.rename("", id)
        currentConversationId = id
        // 新会话用当前胶囊上选中的模型（并记住这个绑定，之后在别的会话里切模型不会影响它）。
        ensureConversationModel(id)
        newChatRequested = false
        saveSelectedConversation()
        return id
    }

    /** 把人格的开场白（firstMes + alternateGreetings）展开成同级根节点：第一条为当前分支，其余可在消息上左右滑切换。 */
    private fun buildGreetingItems(persona: Persona): List<ChatItem> {
        val greetings = persona.greetings
        if (greetings.isEmpty()) return emptyList()
        val ctx = macroContextFor(persona, "")
        return greetings.mapIndexed { index, raw ->
            val text = RoleplayMacros.expand(raw, ctx).trim()
            ChatItem(
                id = nextId(),
                role = "assistant",
                text = text,
                parentId = null,
            )
        }.filter { it.text.isNotEmpty() }
    }

    /** 正在用小模型总结标题的会话，避免同一会话重复发请求。 */
    private val titleSummarizingIds = mutableSetOf<String>()

    /** 每个会话已经尝试过几次总结标题：首轮失败（超时 / 空输出）时后续轮次还能再试，最多 [MAX_TITLE_SUMMARY_ATTEMPTS] 次。 */
    private val titleSummaryAttempts = mutableMapOf<String, Int>()

    /**
     * 小模型 · 自动总结标题：
     * - 只有标题仍是系统按首条消息生成的默认标题（用户没手动改过名）时才覆盖；
     * - 首轮失败时后续轮次会重试，每个会话最多尝试 [MAX_TITLE_SUMMARY_ATTEMPTS] 次，避免模型一直失败还每轮都发请求；
     * - 总结失败时保持原标题，并在输入区上方短暂提示失败原因（可点「重试」再试一次）。
     */
    private fun maybeAutoSummarizeTitle(convId: String, assistantItemId: Long, manualRetry: Boolean = false) {
        if (convId in titleSummarizingIds) return
        val attempts = titleSummaryAttempts[convId] ?: 0
        if (!manualRetry && attempts >= MAX_TITLE_SUMMARY_ATTEMPTS) return
        val conv = conversations.firstOrNull { it.id == convId } ?: return
        val visible = conv.visibleItems()
        val userItems = visible.filter { it.role == "user" }
        if (userItems.isEmpty()) return
        val firstUser = userItems.first()
        val currentTitle = conv.title
        // 带开场白的人格建会话时标题取人格名（开场白是第一条消息，见 createConversation），
        // 要把人格名也认作默认标题，否则对不上首条用户消息、永远跳过自动总结。
        val greetingDefaultTitle = if (visible.firstOrNull()?.role == "assistant") {
            findPersonaById(conv.personaId)?.name?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        if (!isTitleStillDefaultForFirstUser(firstUser, currentTitle, greetingDefaultTitle)) return
        val userText = (firstUser.prompt ?: firstUser.text).trim()
        val replyText = findItem(convId, assistantItemId)?.text.orEmpty().trim()
        if (userText.isEmpty() && replyText.isEmpty()) return
        val settingsSnapshot = settings
        titleSummarizingIds += convId
        if (!manualRetry) titleSummaryAttempts[convId] = attempts + 1
        viewModelScope.launch {
            try {
                when (
                    val outcome = SmallModelTasks.summarizeTitle(settingsSnapshot, userText, replyText) { msg ->
                        recordLightweightUsage(convId, msg)
                    }
                ) {
                    is SmallModelTasks.TitleSummaryResult.Success -> {
                        mutateConversation(convId) { c ->
                            if (c.title == currentTitle) {
                                c.copy(title = outcome.title)
                            } else {
                                c
                            }
                        }
                        flushPersist(convId)
                        // 之前那次失败提示如果还挂着（比如用户点了「重试」），成功后立刻收起。
                        if (titleSummaryFailureUi?.conversationId == convId) dismissTitleSummaryFailure()
                    }
                    is SmallModelTasks.TitleSummaryResult.Failure -> {
                        // 只给用户正在看的会话弹提示条；后台会话静默保留原标题（最多再自动试几次）。
                        if (convId == currentConversationId) {
                            showTitleSummaryFailure(convId, assistantItemId, outcome.message)
                        }
                    }
                }
            } finally {
                titleSummarizingIds -= convId
            }
        }
    }

    /** 弹出自动总结标题失败的提示条（几秒后自动收起）。 */
    private fun showTitleSummaryFailure(convId: String, assistantItemId: Long, reason: String) {
        val ui = TitleSummaryFailureUi(
            id = ++titleSummaryFailureSeq,
            conversationId = convId,
            assistantItemId = assistantItemId,
            reason = reason,
        )
        titleSummaryFailureUi = ui
        titleSummaryFailureDismissJob?.cancel()
        titleSummaryFailureDismissJob = viewModelScope.launch {
            delay(TITLE_SUMMARY_FAILURE_BANNER_MS)
            if (titleSummaryFailureUi?.id == ui.id) {
                titleSummaryFailureUi = null
                titleSummaryFailureDismissJob = null
            }
        }
    }

    /** 收起自动总结标题失败提示条（点「重试」/ 经过几秒 / 总结成功后调用）。 */
    fun dismissTitleSummaryFailure() {
        titleSummaryFailureDismissJob?.cancel()
        titleSummaryFailureDismissJob = null
        titleSummaryFailureUi = null
    }

    /** 点提示条上的「重试」：用同一轮的用户消息与回复再请求一次自动总结标题（不占每会话的自动尝试次数）。 */
    fun retryTitleSummary() {
        val failure = titleSummaryFailureUi ?: return
        dismissTitleSummaryFailure()
        maybeAutoSummarizeTitle(failure.conversationId, failure.assistantItemId, manualRetry = true)
    }

    /** 正在手动归纳标题的会话：防止同一会话连点重复请求。 */
    private val manualTitleSummarizingIds = mutableSetOf<String>()

    /**
     * 主界面会话菜单「归纳标题」：把整个会话交给替补模型（未指定则当前模型）重新归纳一个短标题，
     * 成功后直接改写会话标题；没有内容 / 没有可用模型 / 模型没给出标题时用统一提示说明。
     */
    fun summarizeConversationTitle(conversationId: String) {
        if (!manualTitleSummarizingIds.add(conversationId)) return
        viewModelScope.launch {
            try {
                // 摘要态会话没有内存消息：先懒加载消息正文，再归纳标题。
                val conv = awaitConversationLoaded(conversationId) ?: return@launch
                val visible = conv.visibleItems()
                val userText = visible.filter { it.role == "user" }
                    .map { (it.prompt ?: it.text).trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                val replyText = visible.lastOrNull { it.role == "assistant" && !it.pending && it.text.isNotBlank() }
                    ?.text?.trim().orEmpty()
                if (userText.isEmpty() && replyText.isEmpty()) {
                    showPrompt(
                        title = "这个会话还没有内容",
                        message = "先聊上几句，再让模型归纳标题。",
                        tone = VaporPromptTone.Info,
                        eyebrow = "对话标题",
                        confirmText = "知道了",
                    )
                    return@launch
                }
                if (SmallModelTasks.resolveLightModel(settings) == null) {
                    showPrompt(
                        title = "没有可用的模型",
                        message = "请先在设置里配置模型或服务商，再归纳标题。",
                        tone = VaporPromptTone.Error,
                        eyebrow = "对话标题",
                    )
                    return@launch
                }
                val settingsSnapshot = settings
                when (
                    val outcome = SmallModelTasks.summarizeTitle(settingsSnapshot, userText, replyText) { msg ->
                        recordLightweightUsage(conversationId, msg)
                    }
                ) {
                    is SmallModelTasks.TitleSummaryResult.Success -> {
                        mutateConversation(conversationId) {
                            it.copy(title = outcome.title)
                        }
                        flushPersist(conversationId)
                        showPrompt(
                            title = "标题已更新",
                            message = "「${outcome.title}」",
                            tone = VaporPromptTone.Success,
                            eyebrow = "对话标题",
                        )
                    }
                    is SmallModelTasks.TitleSummaryResult.Failure -> {
                        showPrompt(
                            title = "未能归纳标题",
                            message = outcome.message,
                            tone = VaporPromptTone.Error,
                            eyebrow = "对话标题",
                        )
                    }
                }
            } finally {
                manualTitleSummarizingIds -= conversationId
            }
        }
    }

    private fun mutateConversation(id: String, transform: (Conversation) -> Conversation) {
        conversations = conversations.map { if (it.id == id) transform(it) else it }
        syncRunStage(id)
        schedulePersist(id)
    }

    /**
     * 把当前会话正在运行的那条助手消息的阶段提示同步给 AgentRunControl，
     * 供真实主屏前台操作悬浮球在水平轴上显示（与聊天页工作过程顶部同一个 workStageLine 结果）。
     */
    private fun syncRunStage(id: String) {
        if (id != currentConversationId) return
        val item = conversations.firstOrNull { it.id == id }?.items?.lastOrNull { it.role == "assistant" && it.pending }
        if (item == null) {
            AgentRunControl.setStage("")
            AgentRunControl.setStageOutput("")
            return
        }
        val running = item.tools.lastOrNull { it.status == ToolStatus.Running }
        // 悬浮球 / 胶囊一旦由前台或虚拟屏工具激活，就常驻到本轮运行结束（AgentRunControl.onRunFinished 收起）。
        // 不再因为切到别的工具、进入正文作答、或在 Vapor 界面里而中途 dismiss，避免胶囊“一会显示一会不显示”。
        val stage = detectWorkStage(
            pending = true,
            thinkingStreaming = item.streamPhase == StreamPhase.Thinking,
            runningTool = running,
            answering = item.streamPhase == StreamPhase.Answering,
            tools = item.tools,
        )
        val line = workStageLine(stage, running)?.let { clipStageText(it, 22) }.orEmpty()
        AgentRunControl.setStage(line)
        // 悬浮胶囊的「阶段输出」：本轮最近一段阶段正文（模型中途输出、随后发起了工具调用的那段正文），随流式输出实时更新。
        val stageOutput = item.rounds.lastOrNull { it.callIds.isNotEmpty() && it.text.isNotBlank() }?.text?.trim().orEmpty()
        AgentRunControl.setStageOutput(stageOutput)
    }

    /** 该会话是否由系统小帮手（唤起浮层）创建：带「小帮手」来源标签。 */
    private fun isSystemHelperConversation(convId: String): Boolean =
        findConversationAnywhere(convId)?.tags?.contains(ConversationTags.SYSTEM_HELPER) == true

    /**
     * 系统小帮手会话对内置提示词分段的覆盖：始终按「后台虚拟屏 display + 前台 foreground 都可用」生成
     * （见 [ensureAgent] 的 alwaysVisibleTools / forceTaskTools）。
     * 屏幕倾向默认「倾向前台」（小帮手设置 → 优先前台操作，默认开启）：直接在真实主屏上用 foreground 操作，
     * 虚拟屏只作回退；关掉该选项后回到「自动」（由模型按需选择）。
     * 手机操作规则段、视觉读屏段都单独按这个口径覆盖，不跟随全局屏幕倾向 / 虚拟屏能力开关。
     */
    private fun helperPromptOverrides(): Map<String, String> {
        // 小帮手会话固定拥有前后台屏能力（即使全局关掉「虚拟屏能力」或倾向排除了某一个），按两者都可用拼装。
        val names = promptAvailableToolNames() + setOf("display", "foreground")
        val tendency = if (systemHelperSettings.preferForeground) ScreenTendency.FOREGROUND else ScreenTendency.AUTO
        val device = VaporPrompts.devicePolicy(
            settings.copy(screenTendency = tendency.persisted),
            virtualDisplaySupported = true,
            webToolsAvailable = names.any { it == "browser" || it == "web_search" || it == "web_fetch" },
            shellAvailable = names.any { it == "shell" || it == "run_command" || it == "terminal" || it == "root_command" },
            toolSearchAvailable = orchestrator.enableToolSearch,
            vaporListToolsAvailable = "vapor_list_tools" in names,
            listAppsAvailable = "list_apps" in names,
            vaporToolsAvailable = names.any { it.startsWith("vapor_") },
            displayToolAvailable = true,
        )
        val overrides = mutableMapOf<String, String>()
        if (device.isNotBlank()) overrides["vapor_policy"] = device
        val vision = VaporPrompts.visionPolicy(
            seesImages = VisionCapability.currentModelSeesImages,
            displayAvailable = true,
            foregroundAvailable = true,
            readScreenAvailable = "read_screen" in names,
        )
        if (vision.isNotBlank()) overrides["vision_policy"] = vision
        return overrides
    }

    private fun ensureAgent(convId: String): Agent {
        agents[convId]?.let { return it }
        // 后台补读还没轮到这条会话时先同步读它自己的检查点，避免以空上下文续聊旧对话。
        ensureTranscriptLoaded(convId)
        transcriptsSettled += convId
        val restored = restoredTranscripts.remove(convId).orEmpty()
        val ensurePersona = personaForConversation(convId)
        // 系统小帮手会话：固定任务模式（不因会话记录里的旧 chatOnly 变回聊天模式），并强制任务模式工具表 +
        // 默认拥有后台虚拟屏 display 与前台 foreground 能力（不靠自动召回、不受屏幕倾向排除 / 虚拟屏能力开关影响），
        // 手机操作规则与读屏规则按小帮手设置的屏幕倾向覆盖：默认「倾向前台」（优先前台操作，虚拟屏回退），
        // 关掉该选项后回到默认（自动）倾向前后台都可用的版本生成（见 [helperPromptOverrides]）。
        val helperSession = isSystemHelperConversation(convId)
        val created = orchestrator.createAgent(
            initialMessages = restored,
            personaPrompt = personaPromptOf(ensurePersona, convId),
            chatOnly = if (helperSession) false else chatOnlyForConversation(convId),
            projectPrompt = projectPromptOf(convId),
            alwaysVisibleTools = if (helperSession) setOf("foreground", "display") else emptySet(),
            promptOverrides = if (helperSession) helperPromptOverrides() else emptyMap(),
            forceTaskTools = helperSession,
        )
        // 每个会话用自己稳定的 sessionId：OpenCode Go 等网关据此做路由和提示缓存，重启后同一会话仍是同一个值。
        created.sessionId = convId
        // 同步绑定到编排层：子代理与自动压缩摘要的请求也要带上同一个会话 id。
        orchestrator.bindSession(created, convId)
        // 模型正常 stop 却停在「点击 D 选项继续：」这类半句话上（或只宣布下一步、没调工具）时，
        // 自动提醒它接着做完（最多 2 次；拉起每轮时再按聊天 / 任务模式决定是否启用「只说不做」续跑）。
        created.incompleteReplyAutoContinue = IncompleteReplyAutoContinueConfig(maxAutoContinues = 2)
        // 持久目标（Goal，参考 pi-goal 的 hidden continuation 思路）：目标还 active 且没超预算时，
        // 模型停下（没调工具就收尾）后由 core 的 goalContinuation 回调注入一条隐藏提醒，自动接着推进。
        created.goalContinuation = { goalContinuationReminder(convId) }
        // 会话创建时按该会话自己的模型初始化：还没绑定过模型的会话先绑到当前选中项，
        // 之后在会话里切模型只改这个会话自己的模型，不会互相影响。
        ensureConversationModel(convId)
        created.state?.model = modelForConversation(convId)
        created.state?.thinkingLevel = effectiveThinkingLevel(settings)
        agents[convId] = created
        return created
    }

    /**
     * 持续目标（Goal）自动续跑决策：Agent 将要停下时由 core 的 goalContinuation 回调触发（同一协程上下文）。
     * - active 且还有预算 → 消耗 1 次并返回隐藏续跑提醒；
     * - 预算用尽 → 自动暂停（pauseReason = budget）并返回 null；
     * - 没有目标 / 已暂停 / 已完成 / 已受阻 → null（正常收尾）。
     */
    private fun goalContinuationReminder(convId: String): String? {
        if (convId.isBlank()) return null
        // 聊天模式是纯对话，不自动续跑目标（目标本身保留，切回任务模式继续）。
        if (chatOnlyForConversation(convId)) return null
        val current = runCatching { goalStore.load(convId) }.getOrNull() ?: return null
        val (updated, reminder) = GoalLogic.nextContinuation(current, goalStore.now())
        if (updated != null && updated != current) {
            runCatching { goalStore.save(convId, updated) }
        }
        return reminder
    }

    /** 把该会话里仍 active 的持续目标暂停（用户停止 / /goal pause）；返回是否真的改动了目标。 */
    private fun pauseActiveGoal(convId: String, reason: String): Boolean {
        if (convId.isBlank()) return false
        val goal = runCatching { goalStore.load(convId) }.getOrNull() ?: return false
        if (!goal.isActive) return false
        val paused = GoalLogic.pause(goal, reason, goalStore.now()) ?: return false
        runCatching { goalStore.save(convId, paused) }
        return true
    }

    /** 当前会话的持续目标（没有目标或会话为空时返回 null）；界面以 [goalRevision] 为 key 重新读取。 */
    fun goalForConversation(convId: String): Goal? =
        if (convId.isBlank()) null else runCatching { goalStore.load(convId) }.getOrNull()

    /** 界面按钮：暂停当前会话进行中的持续目标（只停自动续跑，不打断正在跑的这一轮）。 */
    fun pauseCurrentGoal(convId: String = currentConversationId) {
        pauseActiveGoal(convId, GoalPauseReason.USER_COMMAND)
    }

    /** 界面按钮：恢复已暂停的目标；当前空闲就立刻发一条推进消息，正在跑则等这一轮停下后自动续跑。 */
    fun resumeCurrentGoal(convId: String = currentConversationId) {
        if (convId.isBlank() || convId != currentConversationId) return
        val goal = goalForConversation(convId) ?: return
        if (goal.status != GoalStatus.PAUSED) return
        val resumed = GoalLogic.resume(goal, goalStore.now()) ?: return
        runCatching { goalStore.save(convId, resumed) }
        if (!isRunning && !compacting) submit("继续推进当前持续目标。", interrupt = false)
    }

    /** 界面按钮：清除当前会话的持续目标（不再自动续跑，历史消息保留）。 */
    fun clearCurrentGoal(convId: String = currentConversationId) {
        if (convId.isBlank()) return
        runCatching { goalStore.clear(convId) }
    }

    private fun findItem(convId: String, id: Long): ChatItem? =
        conversations.firstOrNull { it.id == convId }?.items?.firstOrNull { it.id == id }

    /**
     * 挂起当前工具调用，等用户在前端面板回答 ask_question。
     * 多会话并行时按到达顺序排队；本轮被停止/取消时 continuation 会被取消并自动清理。
     */
    private suspend fun askUserQuestions(questions: List<AskQuestionItem>): AskOutcome {
        val convId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId ?: currentConversationId
        return suspendCancellableCoroutine { continuation ->
            val pending = PendingAskQuestion(
                id = ++askQuestionSeq,
                convId = convId,
                questions = questions,
                continuation = continuation,
            )
            pendingAskQuestions = pendingAskQuestions + pending
            continuation.invokeOnCancellation {
                pendingAskQuestions = pendingAskQuestions.filterNot { it.id == pending.id }
            }
        }
    }

    private suspend fun requestApproval(request: ApprovalRequest): Boolean {
        // 用户在设置里手动维护的命令白名单：命中的完整命令绕过全部规则（含确认弹窗与命令黑名单）。
        if (isWhitelistedCommandCall(settings.toolApproval, request.toolName, request.arguments)) return true
        // 是否弹窗完全由当前启用的审批模式模板决定：模板关闭「敏感工具调用前确认」时（如无需确认 / 全部放行）
        // 所有工具（含 shell / root_command）直接执行不弹窗；此时命令仍会先过模板的命令黑名单与内置硬拦截。
        if (!shouldConfirmApproval(settings.toolApproval, request.toolName, sensitive = true)) return true
        // 多会话可同时在后台跑：审批按发起工具调用的会话排队（协程上下文里的 ConversationScope），
        // 后续会话的审批不会覆盖前一个正在等待确认的请求。
        val convId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId ?: currentConversationId
        return suspendCancellableCoroutine { continuation ->
            val pending = PendingApproval(convId, request, continuation)
            pendingApprovals = pendingApprovals + pending
            continuation.invokeOnCancellation {
                pendingApprovals = pendingApprovals.filterNot { it.continuation === continuation }
            }
        }
    }

    private suspend fun summarizeWithModel(
        older: List<AgentMessage>,
        instructions: String = "",
        previousSummary: String? = null,
        signal: AbortSignal? = null,
        sessionId: String? = null,
    ): String {
        // 优先保留最近的消息并裁掉最旧部分；旧实现 transcript.take(12000) 会把最关键的近期状态截掉。
        val transcript = ContextCompactor.buildSummaryTranscript(older)
        if (transcript.isEmpty()) return ""
        val extra = if (instructions.isNotBlank()) "\nAdditional instructions from the user: $instructions" else ""
        // 增量摘要（滚动压缩）：已有摘要 + 本次新落出窗口的对话，让模型合并成更新后的完整摘要，
        // 不再把整段旧历史重复喂一遍，省下每次摘要的 token 与耗时。已有摘要截中部保留首尾，
        // 避免旧实现 take(8000) 把末尾的「未完成 / 关键事实」直接切掉。
        val userContent = if (previousSummary.isNullOrBlank()) {
            transcript
        } else {
            "Existing summary (the compressed record of the earlier conversation):\n" +
                "${ContextCompactor.clipMiddle(previousSummary, ContextCompactor.SUMMARY_PREVIOUS_MAX_CHARS)}\n\n" +
                "New conversation:\n$transcript\n\n" +
                "Merge the new conversation into the existing summary and output one updated, complete summary: deduplicate, do not repeat what is already there; " +
                "keep the user's verbatim quotes, limits and corrections, and unfinished items from the existing summary."
        }
        val context = TranscriptContext(
            listOf(
                SystemMessage(content = COMPACTION_SUMMARY_SYSTEM_PROMPT + extra),
                UserMessage.ofText(userContent),
            ),
        )
        var summary = ""
        var doneMessage: AssistantMessage? = null
        // 摘要请求同样需要瞬时错误重试、AbortSignal 可中断以及会话 id（网关路由 / 提示缓存归属）。
        // 摘要用「发起压缩的那个会话」自己的模型与 Key（别的会话切模型不影响它）。
        val scopeConvId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId ?: sessionId
        val streamFn = RetryingStreamFn(provider, settings.toRetryPolicy(), retryObserver)
        streamFn.stream(
            modelForConversation(scopeConvId),
            context,
            StreamOptions(
                apiKey = apiKeyForConversation(scopeConvId),
                maxTokens = COMPACTION_SUMMARY_MAX_TOKENS,
                sessionId = sessionId,
                signal = signal,
            ),
        )
            .collect { event ->
                when (event) {
                    is AssistantMessageEvent.Done -> {
                        doneMessage = event.message
                        summary = event.message.textContent
                    }
                    is AssistantMessageEvent.Error -> summary = ""
                    else -> Unit
                }
            }
        // 摘要请求本身就是一次真实的模型调用（通常还带着整段旧历史）：用量也要记进持久化流水，否则自动/手动压缩的消耗完全不计入统计。
        recordLightweightUsage(sessionId, doneMessage)
        val clean = summary.trim()
        if (clean.isEmpty()) return ""
        // 模型写的摘要可能把用户的纠正/否定改写成相反的意思（实测出现过把「改设置，别杀」总结成正相反的操作）。
        // 因此把用户的原始消息逐字摘录放在摘要【前面】并标为最高优先级：低思考强度模型顺着最近内容走，
        // 摘要放前面时仍会被摘要带偏；放前面 + 末尾再次声明冲突时以原文为准，可显著降低目标漂移。
        val anchor = compactionVerbatimUserAnchor(older)
        if (anchor.isEmpty()) return clean
        return buildString {
            append(anchor)
            append("\n\n---\nModel-written summary (for reference only; may rewrite or omit things — when it conflicts with the original user messages above, the original text always prevails):\n")
            append(clean)
        }
    }

    /**
     * 轻量任务请求（上下文摘要、标题总结等不写进会话转录的模型调用）的用量记账：
     * 这类调用同样消耗 token，但不落在转录里，之前完全不计入「总用量」与清零水位。
     * 记录 id 以 `l|` 开头（与转录抽取的 `a|` / `t|` 区分），不会与 [usageRecordsFromTranscript] 的去重键冲突。
     */
    private suspend fun recordLightweightUsage(convId: String?, message: AssistantMessage?) {
        if (message == null) return
        val usage = message.usage
        if (usage.input <= 0L && usage.output <= 0L) return
        val ownerConvId = convId?.takeIf { it.isNotBlank() } ?: currentConversationId
        // 临时会话不入用量流水（不落库）。
        if (findConversationAnywhere(ownerConvId)?.ephemeral == true) return
        val model = message.responseModel?.takeIf { it.isNotBlank() } ?: message.model
        val reasoning = usage.reasoning ?: 0L
        val anchor = message.responseId?.takeIf { it.isNotBlank() } ?: "${message.timestamp}-${System.nanoTime()}"
        val record = UsageRecord(
            id = "l|$ownerConvId|$anchor|$model|${usage.input}|${usage.output}|${usage.cacheRead}|${usage.cacheWrite}|$reasoning",
            conversationId = ownerConvId,
            model = model,
            input = usage.input,
            output = usage.output,
            cacheRead = usage.cacheRead,
            cacheWrite = usage.cacheWrite,
            reasoning = reasoning,
            durationMs = message.durationMs ?: 0L,
            timestamp = message.timestamp,
            isSubagent = false,
        )
        // 尊重「清空用量统计」的水位：清空之前发生的调用不再回填。
        if (record.timestamp <= sessionPrefs.getLong(KEY_USAGE_CLEARED_AT, 0L)) return
        runCatching {
            withContext(persistDispatcher) { vaporStore.saveUsageRecords(listOf(record)) }
        }
    }

    private fun buildModel(s: VaporSettings): Model = buildModelFor(s.activeProvider, s.activeModel)

    /** 按指定的服务商档案与模型构造请求用的 [Model]（全局选中模型与会话自己的模型共用同一套映射）。 */
    private fun buildModelFor(profile: ProviderProfile?, model: ProviderModel?): Model {
        val headers = profile?.customHeaders.orEmpty()
            .mapKeys { it.key.trim() }
            .filter { it.key.isNotEmpty() && it.value.isNotBlank() }
        return Model(
            id = model?.modelId ?: SettingsStore.DEFAULT_MODEL,
            name = model?.title ?: SettingsStore.DEFAULT_MODEL,
            // 协议类型跟随服务商的 type：Anthropic / Gemini 走各自原生协议，其余走 OpenAI 兼容。
            api = ProviderApi.modelApi(profile?.type),
            provider = ProviderApi.providerName(profile?.type),
            baseUrl = profile?.baseUrl ?: SettingsStore.DEFAULT_BASE_URL,
            // 打开后左下角思考强度滑杆才会真正影响请求（reasoning_effort）；默认档位 OFF 时不发送该参数。
            // 模型能力里勾掉了「推理」才关闭；没勾任何能力的老数据保持开启。
            reasoning = model?.supportsReasoning ?: true,
            input = if (model == null || model.capabilities.isEmpty() || model.supportsVision) {
                listOf("text", "image")
            } else {
                listOf("text")
            },
            contextWindow = effectiveContextLength(model).toLong(),
            maxTokens = effectiveMaxOutputTokens(model).toLong(),
            headers = headers,
            // 品牌 key 供 provider 按服务商适配思考字段（reasoning_effort / thinking / enable_thinking 等）。
            brand = ProviderBrand.resolveKey(
                brand = profile?.brand,
                providerName = profile?.name,
                baseUrl = profile?.baseUrl,
                modelId = model?.modelId,
            ).orEmpty(),
        )
    }

    private fun nextId(): Long = nextItemId++

    private fun appendItem(
        convId: String,
        role: String,
        text: String,
        thinking: String = "",
        tools: List<ToolStep> = emptyList(),
    ): Long {
        val id = nextId()
        mutateConversation(convId) { conv ->
            conv.appendNode(ChatItem(id, role, text, thinking, tools = tools))
        }
        return id
    }

    private fun updateItem(convId: String, id: Long, transform: (ChatItem) -> ChatItem) {
        mutateConversation(convId) { conv ->
            conv.copy(items = conv.items.map { if (it.id == id) transform(it) else it })
        }
    }

    private fun thinkingOf(message: AssistantMessage): String = message.reasoningContent

    /**
     * 去掉模型在同一轮工具循环里复述的思考文本：
     * - 与上一条已展示的思考完全相同 → 不再显示；
     * - 上一条是当前这条的前缀（累积式推理） → 只显示新增部分；
     * - 当前还是上一条的前缀（流式复述中） → 暂时不显示。
     */
    private fun visibleThinking(convId: String, raw: String): String {
        if (raw.isBlank()) return ""
        val prev = turnReasoning[convId]?.lastOrNull()?.trim() ?: return raw
        if (prev.isEmpty()) return raw
        val current = raw.trim()
        return when {
            current == prev -> ""
            current.startsWith(prev) -> current.removePrefix(prev).trimStart()
            prev.startsWith(current) -> ""
            else -> raw
        }
    }

    private fun recordCompletedReasoning(convId: String, raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        val list = turnReasoning.getOrPut(convId) { mutableListOf() }
        val last = list.lastOrNull()
        // 累积式推理只保留最后一条完整版本，避免列表越滚越长
        if (last != null && (text == last || text.startsWith(last))) {
            list[list.size - 1] = text
        } else {
            list.add(text)
        }
    }

    /** 只取助手正文；失败信息改为独立的系统通知条目展示，不再拼进正文。 */
    private fun formatAssistant(message: AssistantMessage, @Suppress("UNUSED_PARAMETER") streaming: Boolean = false): String =
        message.textContent

    /**
     * 把助手消息里的 ImageContent 落盘成应用私有目录里的本地图片，并与本条消息已展示过的图片合并去重。
     * 模型在多步工具循环里可能分多条助手消息出图，所以这里是累加而不是覆盖。
     */
    private suspend fun resolveAssistantImages(message: AssistantMessage, previous: List<String>): List<String> {
        val blocks = message.content.filterIsInstance<ImageContent>()
        if (blocks.isEmpty()) return previous
        val app = getApplication<Application>()
        val saved = withContext(Dispatchers.IO) {
            blocks.mapNotNull { block -> AttachmentStore.saveGeneratedImage(app, block.data, block.mimeType) }
        }
        if (saved.isEmpty()) return previous
        return (previous + saved).distinct()
    }

    /**
     * 虚拟屏截图（display action=screenshot）落盘后的本地路径：工具把它写在结果 details.savedScreenshot 里
     * （见 vapor-android 的 VirtualDisplayTools / DisplayScreenshotStore，文件在 filesDir/images/）。
     * 读到路径就把它挂进回复气泡的 images 里给用户看，不再把工具结果里的截图另存一份。
     */
    private fun savedScreenshotPath(details: JsonElement?): String? {
        val obj = details as? JsonObject ?: return null
        return (obj["savedScreenshot"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }
}
/**
 * 上下文压缩摘要的系统提示。
 *
 * 真机日志里出现过摘要把用户「我让你改他的设置，没让你删除，装回来」总结成「用户要求彻底删除」，
 * 之后模型顺着错误摘要继续删东西。压缩摘要会被当成唯一历史，所以这里把「忠实、逐字保留用户指令与纠正、
 * 不把请求升级成授权」写成硬性规则，并在模型摘要后由代码再附一份用户原始消息（见 [compactionVerbatimUserAnchor]）。
 */
private const val COMPACTION_SUMMARY_MAX_TOKENS = 1200L

private const val COMPACTION_SUMMARY_SYSTEM_PROMPT =
    "You are compressing an earlier part of a conversation into a continuity summary. This summary will be the ONLY " +
        "remaining record of that part, so it must be faithful.\n" +
        "Rules:\n" +
        "- Record only what was explicitly said or actually done. Do not invent, infer or upgrade anything.\n" +
        "- Quote the user's latest instructions and corrections verbatim in their original language, including negations " +
        "such as \"don't\", \"do not\", \"not\" or \"I didn't ask you to\". Never turn a request to change/fix a setting into permission to " +
        "uninstall, delete or disable anything.\n" +
        "- List tool actions that were actually executed with their outcomes (success/failed). Do not describe intentions as done.\n" +
        "- If the user corrected the assistant or was upset about a mistake, record that correction as the current direction.\n" +
        "- Mark uncertain or unverified facts as uncertain. Keep open tasks and pending questions.\n" +
        "- When an existing summary is provided, merge and deduplicate it with the new conversation instead of appending: " +
        "drop stale or repeated details and keep the whole summary concise and bounded (roughly under 600 Chinese characters " +
        "or 400 English words, not counting the verbatim user quotes appended below).\n" +
        "- Write the summary in the user's language, using these headings:\n" +
        "  ### Current user request (verbatim quote)\n  ### User's explicit limits and corrections (verbatim quote)\n  ### Actions executed and their results\n  ### Unfinished / to-do\n  ### Key facts"

/** 模型摘要之后逐字附上最近的用户原始消息（过滤掉旧的压缩摘要消息），保证真实指令不被改写或丢掉。 */
private fun compactionVerbatimUserAnchor(older: List<AgentMessage>): String {
    val userTexts = older.filterIsInstance<UserMessage>()
        .map { it.text.trim() }
        .filter { text ->
            text.isNotEmpty() &&
                !text.startsWith(ContextCompactor.SUMMARY_PREFIX)
        }
        .takeLast(3)
    if (userTexts.isEmpty()) return ""
    return buildString {
        append("[Highest priority] Verbatim excerpt of the user's original messages (raw text, not rewritten by the model). The summary and all actions must follow this: whenever it conflicts with the model summary below, this prevails. Before completing the task and writing the final reply, check every requirement here one by one — do not do anything beyond what was asked.\n")
        userTexts.forEach { text ->
            val clipped = if (text.length > 600) text.take(600) + "…" else text
            append("- ").append(clipped.replace("\n", "\n  ")).append('\n')
        }
    }.trimEnd()
}

