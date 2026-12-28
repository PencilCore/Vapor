// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import com.pencilcore.vapor.provider.openai.stripLeakedToolMarkup
import com.pencilcore.vapor.data.AssistantRoundRecord
import com.pencilcore.vapor.data.ConversationRecord
import com.pencilcore.vapor.data.ConversationSummary
import com.pencilcore.vapor.data.FolderRecord
import com.pencilcore.vapor.data.KnowledgeRefRecord
import com.pencilcore.vapor.data.MessageRecord
import com.pencilcore.vapor.data.NoticeRecord
import com.pencilcore.vapor.data.ProjectRecord
import com.pencilcore.vapor.data.ToolStepRecord
import studio.unl.vapor.AssistantRound
import studio.unl.vapor.ChatItem
import studio.unl.vapor.Conversation
import studio.unl.vapor.ConversationFolder
import studio.unl.vapor.KnowledgeRef
import studio.unl.vapor.project.Project
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.ToolStep

/** 敏感工具结果落库时的占位文本：结果只在本次会话内可见，重启后不再保留原文。 */
internal const val SENSITIVE_RESULT_PLACEHOLDER = "（敏感结果未保存）"

internal fun Conversation.toRecord(isSensitive: (String) -> Boolean): ConversationRecord =
    ConversationRecord(
        id = id,
        title = title,
        items = items.map { it.toRecord(isSensitive) },
        createdAt = createdAt,
        updatedAt = updatedAt,
        pinned = pinned,
        folderId = folderId,
        projectId = projectId,
        activeLeafId = activeLeafId,
        knowledgeBaseIds = knowledgeBaseIds,
        personaId = personaId,
        tags = tags,
        chatOnly = chatOnly,
        trashedAt = trashedAt,
        archivedAt = archivedAt,
    )

internal fun FolderRecord.toUi(): ConversationFolder =
    ConversationFolder(
        id = id,
        name = name,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

internal fun ProjectRecord.toUi(): Project =
    Project(
        id = id,
        name = name,
        icon = icon,
        description = description,
        instructions = instructions,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

internal fun ChatItem.toRecord(isSensitive: (String) -> Boolean): MessageRecord =
    MessageRecord(
        id = id,
        role = role,
        text = text,
        thinking = thinking,
        rounds = rounds.map { it.toRecord() },
        pending = pending,
        tools = tools.map { it.toRecord(sensitive = isSensitive(it.toolName)) },
        prompt = prompt,
        notice = notice?.toRecord(),
        attachments = attachments.map { it.toRecord() },
        images = images,
        deliveredFiles = deliveredFiles.map { it.toRecord() },
        knowledgeRefs = knowledgeRefs.map { it.toRecord() },
        parentId = parentId,
        elapsedMs = elapsedMs,
        tokens = tokens,
    )

internal fun KnowledgeRef.toRecord(): KnowledgeRefRecord =
    KnowledgeRefRecord(
        baseId = baseId,
        itemId = itemId,
        chunkId = chunkId,
        title = title,
        source = source,
        content = content,
        score = score,
    )

internal fun KnowledgeRefRecord.toUi(): KnowledgeRef =
    KnowledgeRef(
        baseId = baseId,
        itemId = itemId,
        chunkId = chunkId,
        title = title,
        source = source,
        content = content,
        score = score,
    )

internal fun AssistantRound.toRecord(): AssistantRoundRecord =
    AssistantRoundRecord(text = text, thinking = thinking, callIds = callIds)

internal fun AssistantRoundRecord.toUi(): AssistantRound =
    AssistantRound(
        text = stripLeakedToolMarkup(text),
        thinking = stripLeakedToolMarkup(thinking),
        callIds = callIds,
    )

internal fun ToolStep.toRecord(sensitive: Boolean): ToolStepRecord =
    ToolStepRecord(
        callId = callId,
        toolName = toolName,
        argumentsSummary = argumentsSummary,
        command = command,
        resultSummary = if (sensitive && resultSummary != null) SENSITIVE_RESULT_PLACEHOLDER else resultSummary,
        status = status.name,
        durationMs = durationMs,
        startedAt = startedAt,
        leadThinking = leadThinking,
        images = images,
    )

internal fun ChatNotice.toRecord(): NoticeRecord =
    NoticeRecord(
        kind = kind.name,
        detail = detail,
        failureCode = failureCode,
        attempt = attempt,
        maxAttempts = maxAttempts,
        retrying = retrying,
        retryRecovered = retryRecovered,
    )

/** 列表预览用的最大字符数。 */
private const val PREVIEW_MAX_CHARS = 60
/** 预览清洗只截取原文前缀这么多字符，避免为一个 60 字预览清洗成百 KB 的长消息。 */
private const val PREVIEW_CLEAN_CHARS = 600

/**
 * 会话摘要 → 首屏列表用的轻量会话（itemsLoaded = false，items 为空）：
 * 预览取数据库里最后一条可展示消息的正文前缀，只对截断后的前缀做泄漏标记清理，不读消息正文。
 */
internal fun ConversationSummary.toUi(): Conversation {
    val raw = previewRaw.take(PREVIEW_CLEAN_CHARS)
    val cleaned = if (raw.isBlank()) {
        ""
    } else {
        stripLeakedToolMarkup(raw).replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
    }
    val preview = if (cleaned.length <= PREVIEW_MAX_CHARS) cleaned else cleaned.take(PREVIEW_MAX_CHARS).trimEnd() + "…"
    return record.toUi().copy(preview = preview, messageCount = messageCount, itemsLoaded = false)
}

/** 懒加载读出的消息记录 → 界面消息（补树形父子关系、清理旧数据里的泄漏工具标记）。 */
internal fun List<MessageRecord>.toChatItems(): List<ChatItem> = normalizeTreeParents(map { it.toUi() })

internal fun ConversationRecord.toUi(): Conversation {
    // 旧版本没有 parentId 的线性消息在这里补成一条链，后续的分支、跳转都以这套父子关系为准。
    val normalized = normalizeTreeParents(items.map { it.toUi() })
    return Conversation(
        id = id,
        title = title,
        items = normalized,
        updatedAt = updatedAt,
        pinned = pinned,
        createdAt = createdAt,
        folderId = folderId,
        projectId = projectId,
        activeLeafId = activeLeafId,
        knowledgeBaseIds = knowledgeBaseIds,
        personaId = personaId,
        tags = tags,
        chatOnly = chatOnly,
        trashedAt = trashedAt,
        archivedAt = archivedAt,
    )
}

internal fun MessageRecord.toUi(): ChatItem =
    ChatItem(
        id = id,
        role = role,
        // 旧版本落库的消息里可能还残留模型漏出的工具调用协议标记，展示前清理掉。
        text = stripLeakedToolMarkup(text),
        thinking = stripLeakedToolMarkup(thinking),
        rounds = rounds.map { it.toUi() },
        pending = pending,
        tools = tools.map { it.toUi() },
        prompt = prompt,
        notice = notice?.toUi(),
        attachments = attachments.map { it.toUi() },
        images = images,
        deliveredFiles = deliveredFiles.map { it.toUi() },
        knowledgeRefs = knowledgeRefs.map { it.toUi() },
        parentId = parentId,
        elapsedMs = elapsedMs,
        tokens = tokens,
    )

internal fun ToolStepRecord.toUi(): ToolStep =
    ToolStep(
        callId = callId,
        toolName = toolName,
        argumentsSummary = argumentsSummary,
        command = command,
        resultSummary = resultSummary,
        status = runCatching { ToolStatus.valueOf(status) }.getOrDefault(ToolStatus.Failed),
        durationMs = durationMs,
        startedAt = startedAt,
        leadThinking = stripLeakedToolMarkup(leadThinking),
        images = images,
    )

internal fun NoticeRecord.toUi(): ChatNotice? {
    val noticeKind = NoticeKind.entries.firstOrNull { it.name == kind } ?: return null
    return ChatNotice(
        kind = noticeKind,
        detail = detail,
        failureCode = failureCode,
        attempt = attempt,
        maxAttempts = maxAttempts,
        retrying = retrying,
        retryRecovered = retryRecovered,
    )
}

/**
 * 会话里是否还残留「运行中」的界面状态：有 pending 的助手气泡（以及等待 / 思考 / 撰写阶段），
 * 或还有标成 Running 的工具步骤。
 *
 * 进程被杀后这个状态会随会话一起落库。启动时只要看到它就说明上次运行没有正常收尾——
 * 不能只靠 RUNNING 运行记录来判断（运行记录可能没来得及写，或上一次修复结果没来得及落库）。
 */
internal fun Conversation.hasInterruptedRunState(): Boolean =
    items.any { item ->
        item.role == "assistant" &&
            (item.pending || item.streamPhase != null || item.tools.any { it.status == ToolStatus.Running })
    }

/**
 * 上次进程在运行中被终止时，修正该会话的展示状态：
 * - 丢掉空白且仍处于 pending 的助手占位；
 * - 仍 running 的工具步骤标记为失败（已中断）；
 * - 末尾追加一条「任务已中断」系统通知（挂在当前分支的叶子上），避免内容静默丢失。
 */
internal fun repairInterruptedConversation(
    conversation: Conversation,
    now: Long,
    newId: () -> Long,
): Conversation {
    val withoutPlaceholder = conversation.items.filterNot { item ->
        item.role == "assistant" && item.pending &&
            item.text.isBlank() && item.thinking.isBlank() && item.tools.isEmpty() &&
            item.images.isEmpty() && item.deliveredFiles.isEmpty()
    }
    val repaired = withoutPlaceholder.map { item ->
        val hasRunningTool = item.tools.any { it.status == ToolStatus.Running }
        if (item.role == "assistant" && (item.pending || hasRunningTool)) {
            item.copy(
                pending = false,
                streamPhase = null,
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
    val alreadyNotified = repaired.lastOrNull()?.notice?.kind == NoticeKind.Interrupted
    if (alreadyNotified) return conversation.copy(items = repaired, updatedAt = maxOf(conversation.updatedAt, now))
    val noticeId = newId()
    // 通知要接在「当前正在看的那条分支」后面；会话树有分支时末尾追加的节点不一定在当前分支上，
    // 挂错父节点会把界面切到另一条分支，原分支上的中断内容反而看不到。
    val leafId = conversation.copy(items = repaired).resolvedLeafId()
    val items = repaired + ChatItem(
        id = noticeId,
        role = "notice",
        text = "",
        notice = ChatNotice(
            kind = NoticeKind.Interrupted,
            detail = "任务在执行过程中被中断",
            failureCode = "ABORTED",
        ),
        parentId = leafId,
    )
    return conversation.copy(items = items, updatedAt = maxOf(conversation.updatedAt, now), activeLeafId = noticeId)
}