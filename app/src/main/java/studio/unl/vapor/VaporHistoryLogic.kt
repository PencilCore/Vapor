// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.ToolStep

/** 会话日志角色过滤：全部消息。 */
internal const val HISTORY_ROLE_ALL = "all"

/** 把 role 参数归一为 all / user / assistant；未知值返回 null。 */
internal fun normalizeHistoryRole(raw: String?): String? = when (raw?.trim()?.lowercase()) {
    null, "", "all", "any", "全部", "所有", "全部消息" -> HISTORY_ROLE_ALL
    "user", "human", "用户" -> "user"
    "assistant", "ai", "bot", "model", "助手" -> "assistant"
    else -> null
}

/** 消息角色 → 中文标签（模型读日志、搜索命中时都用这套称呼）。 */
internal fun historyRoleLabel(role: String): String = when (role) {
    "user" -> "用户"
    "assistant" -> "助手"
    "command" -> "命令"
    "notice" -> "系统通知"
    else -> role
}

/** 读取会话时命中的一条消息：[index] 是它在整个会话条目列表里的 0 基下标。 */
internal data class ConversationLogEntry(val index: Int, val item: ChatItem)

/** 一次分页读取的结果：过滤后的总数、窗口范围（0 基，按时间顺序）与窗口内的条目。 */
internal data class ConversationLogPage(
    val total: Int,
    val windowStart: Int,
    val windowEnd: Int,
    val entries: List<ConversationLogEntry>,
)

/** 从会话条目里按 role 过滤，再从最新一条开始取最近的一页；offset 为从最新一条往前跳过的条数。 */
internal fun selectConversationLogPage(
    items: List<ChatItem>,
    roleFilter: String,
    limit: Int,
    offset: Int,
): ConversationLogPage {
    val filtered = items.withIndex().filter { (_, item) ->
        roleFilter == HISTORY_ROLE_ALL || item.role == roleFilter
    }
    val end = (filtered.size - offset.coerceAtLeast(0)).coerceIn(0, filtered.size)
    val start = (end - limit.coerceAtLeast(1)).coerceAtLeast(0)
    return ConversationLogPage(
        total = filtered.size,
        windowStart = start,
        windowEnd = end,
        entries = filtered.subList(start, end).map { ConversationLogEntry(it.index, it.value) },
    )
}

private fun clipLogText(raw: String, maxChars: Int): String {
    val text = raw.trim()
    if (text.length <= maxChars) return text
    return text.take(maxChars).trimEnd() + "\n…（已截断，原文共 ${text.length} 字）"
}

private fun toolStatusLabel(status: ToolStatus): String = when (status) {
    ToolStatus.Running -> "进行中"
    ToolStatus.Success -> "完成"
    ToolStatus.Failed -> "失败"
}

/** 把一条会话记录格式化成模型可读的文本块：序号、角色、正文，以及可选的附件 / 思考 / 工具调用摘要。 */
internal fun formatConversationLogEntry(
    entry: ConversationLogEntry,
    includeThinking: Boolean,
    includeTools: Boolean,
    maxChars: Int,
): String = buildString {
    val item = entry.item
    val title = if (item.role == "notice") {
        "系统通知：${item.notice?.title ?: "通知"}"
    } else {
        historyRoleLabel(item.role)
    }
    append("[${entry.index + 1}] $title")
    if (item.pending) append("（生成中）")
    appendLine("：")
    val body = if (item.role == "notice") {
        item.notice?.let { notice ->
            listOfNotNull(
                notice.detail?.trim()?.takeIf { it.isNotEmpty() },
                notice.failureCode?.takeIf { it.isNotBlank() }?.let { "错误码：$it" },
            ).joinToString("\n")
        }.orEmpty()
    } else {
        item.text.trim()
    }
    when {
        body.isNotEmpty() -> append(clipLogText(body, maxChars))
        item.tools.isNotEmpty() -> append("（无文字，仅有工具调用）")
        item.attachments.isNotEmpty() -> append("（无文字，仅有附件）")
        item.images.isNotEmpty() -> append("（无文字，仅有图片）")
        item.deliveredFiles.isNotEmpty() -> append("（无文字，仅有交付文件）")
        else -> append("（空）")
    }
    if (item.attachments.isNotEmpty()) {
        append("\n[附件] ")
        append(item.attachments.joinToString("、") { attachment ->
            if (attachment.isImage) "${attachment.name}（图片）" else attachment.name
        })
    }
    if (item.images.isNotEmpty()) {
        append("\n[图片] ${item.images.size} 张")
    }
    if (item.deliveredFiles.isNotEmpty()) {
        append("\n[交付文件] ")
        append(item.deliveredFiles.joinToString("、") { file -> if (file.isImage) "${file.name}（图片）" else file.name })
    }
    if (includeThinking && item.thinking.isNotBlank()) {
        append("\n[思考] ")
        append(clipLogText(item.thinking, minOf(maxChars, 1500)))
    }
    if (includeTools && item.tools.isNotEmpty()) {
        append("\n[工具调用]")
        item.tools.forEach { step ->
            append("\n  · ${step.toolName} · ${toolStatusLabel(step.status)}")
            val args = step.argumentsSummary.trim()
            if (args.isNotEmpty()) append(" · ").append(args.take(200))
        }
    }
}

/** 把一个会话的分页结果格式化成工具返回值。 */
internal fun formatConversationLog(
    conversation: Conversation,
    page: ConversationLogPage,
    includeThinking: Boolean,
    includeTools: Boolean,
    maxChars: Int = 4000,
): String = buildString {
    appendLine(
        "会话「${conversation.title}」· id=${conversation.id} · 共 ${conversation.displayMessageCount()} 条记录" +
            "（筛选后 ${page.total} 条）",
    )
    if (page.entries.isEmpty()) {
        if (page.total == 0) {
            append("没有符合条件的消息。")
        } else {
            append(
                "这个范围内没有消息：筛选后共 ${page.total} 条，offset=${page.total - page.windowEnd} " +
                    "已超出最早一条；把 offset 调小即可继续往前翻。",
            )
        }
        return@buildString
    }
    appendLine("显示筛选后的第 ${page.windowStart + 1}–${page.windowEnd} 条（按时间顺序，方括号里是消息在会话中的原始位置）：")
    page.entries.forEachIndexed { i, entry ->
        if (i > 0) appendLine()
        append(formatConversationLogEntry(entry, includeThinking, includeTools, maxChars))
        appendLine()
    }
    if (page.windowStart > 0) {
        val olderOffset = page.total - page.windowStart
        appendLine("—— 还有 ${page.windowStart} 条更早的消息，可传 offset=$olderOffset 继续往前读 ——")
    }
}.trimEnd()

/** 历史搜索命中的一条记录；[itemIndex] 为 -1 表示命中会话标题。 */
internal data class ConversationSearchHit(
    val conversationId: String,
    val conversationTitle: String,
    val itemIndex: Int,
    val role: String,
    val snippet: String,
)

internal fun flattenWhitespace(raw: String): String = raw.replace(Regex("\\s+"), " ").trim()

internal fun snippetAround(raw: String, needle: String, radius: Int = 60): String {
    val flat = flattenWhitespace(raw)
    val at = flat.indexOf(needle, ignoreCase = true).coerceAtLeast(0)
    val start = (at - radius).coerceAtLeast(0)
    val end = (at + needle.length + radius).coerceAtMost(flat.length)
    return buildString {
        if (start > 0) append("…")
        append(flat.substring(start, end).trim())
        if (end < flat.length) append("…")
    }
}

/** 主界面「内容」搜索结果的一条消息命中：带会话 id、消息下标、角色与关键词周围的正文片段。 */
data class MessageContentHit(
    val conversationId: String,
    val ordinal: Int,
    val role: String,
    val snippet: String,
)

/** 按关键词构造一条消息正文命中（忽略大小写）；正文不命中时返回 null。 */
internal fun messageContentHitFor(
    conversationId: String,
    ordinal: Int,
    role: String,
    text: String,
    needle: String,
): MessageContentHit? {
    if (needle.isEmpty() || !text.contains(needle, ignoreCase = true)) return null
    return MessageContentHit(conversationId, ordinal, role, snippetAround(text, needle))
}

/** 在展示文本里找出关键词（忽略大小写）的全部不重叠命中区间，供搜索结果片段高亮。 */
internal fun highlightMatchRanges(text: String, query: String): List<IntRange> {
    val needle = query.trim()
    if (needle.isEmpty() || text.isEmpty()) return emptyList()
    val ranges = ArrayList<IntRange>()
    var from = 0
    while (from <= text.length - needle.length) {
        val at = text.indexOf(needle, from, ignoreCase = true)
        if (at < 0) break
        ranges += at until (at + needle.length)
        from = at + needle.length
    }
    return ranges
}

/** 在若干会话的标题与消息正文里按关键词搜索（忽略大小写），按会话顺序返回命中记录。 */
internal fun searchConversationHistory(
    conversations: List<Conversation>,
    query: String,
    roleFilter: String = HISTORY_ROLE_ALL,
    limit: Int = 20,
): List<ConversationSearchHit> {
    val needle = query.trim()
    if (needle.isEmpty() || limit <= 0) return emptyList()
    val hits = ArrayList<ConversationSearchHit>()
    for (conv in conversations) {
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
        for ((index, item) in conv.items.withIndex()) {
            if (hits.size >= limit) break
            if (roleFilter != HISTORY_ROLE_ALL && item.role != roleFilter) continue
            val text = if (item.role == "notice") item.notice?.detail.orEmpty() else item.text
            if (!text.contains(needle, ignoreCase = true)) continue
            hits += ConversationSearchHit(
                conversationId = conv.id,
                conversationTitle = conv.title,
                itemIndex = index,
                role = item.role,
                snippet = snippetAround(text, needle),
            )
        }
    }
    return hits
}