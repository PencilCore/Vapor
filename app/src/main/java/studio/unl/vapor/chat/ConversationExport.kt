// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import com.pencilcore.vapor.core.privacy.ExportRedactionLevel
import com.pencilcore.vapor.core.privacy.ExportRedactor
import studio.unl.vapor.ChatItem
import studio.unl.vapor.Conversation
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.ToolStep

/** 对话导出的格式。 */
enum class ConversationExportFormat(
    val extension: String,
    val mimeType: String,
    val label: String,
    val description: String,
) {
    /** 干净的纯文本：没有 Markdown 标记，适合整段复制粘贴或存成 .txt。 */
    Text("txt", "text/plain", "纯文本", "无 Markdown 标记，方便直接复制粘贴"),

    /** 人类可读的 Markdown：正文 + 折叠的思考过程 + 工具调用摘要。 */
    Markdown("md", "text/markdown", "Markdown 文档", "正文与思考过程，便于阅读和分享"),

    /** 结构化 JSON：完整保留轮次、思考、工具调用、附件与通知，便于备份或二次分析。 */
    Json("json", "application/json", "JSON 数据", "完整字段（含思考与工具调用），便于备份分析"),
}

private val ExportJson = Json {
    prettyPrint = true
    encodeDefaults = true
}

private val ExportFileTime = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
private val ExportReadableTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

/** 导出文件名里的标题：去掉文件系统非法字符并压短，空标题退化为「对话」。 */
internal fun sanitizeExportTitle(raw: String): String {
    val cleaned = raw.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
        .replace(Regex("\\s+"), "_")
        .replace(Regex("_+"), "_")
        .trim('_', '.')
    return cleaned.take(40).trim('_').ifEmpty { "对话" }
}

/** 生成导出文件名：`标题_yyyyMMdd_HHmmss.ext`。 */
internal fun conversationExportFileName(title: String, exportedAt: Long, format: ConversationExportFormat): String =
    "${sanitizeExportTitle(title)}_${ExportFileTime.format(Date(exportedAt))}.${format.extension}"

private fun formatReadableTime(millis: Long): String = ExportReadableTime.format(Date(millis))

private fun toolStatusLabel(status: ToolStatus): String = when (status) {
    ToolStatus.Running -> "进行中"
    ToolStatus.Success -> "完成"
    ToolStatus.Failed -> "失败"
}

private fun formatDuration(ms: Long?): String = when {
    ms == null || ms < 0 -> ""
    ms >= 1000 -> String.format(Locale.US, "%.1f 秒", ms / 1000.0)
    else -> "$ms 毫秒"
}

/** 多行文本续行缩进，保证列表项 / 引用块里的换行不会打断结构。 */
private fun StringBuilder.appendIndented(prefix: String, continuation: String, text: String) {
    val lines = text.trimEnd().split('\n')
    lines.forEachIndexed { index, line ->
        append(if (index == 0) prefix else continuation)
        appendLine(line)
    }
}

private fun StringBuilder.appendThinkingBlock(thinking: String) {
    val body = thinking.trim()
    if (body.isEmpty()) return
    appendLine("<details>")
    appendLine("<summary>思考过程</summary>")
    appendLine()
    appendLine(body)
    appendLine()
    appendLine("</details>")
    appendLine()
}

private fun StringBuilder.appendToolStep(step: ToolStep, level: ExportRedactionLevel) {
    val head = buildString {
        append("- **工具调用** `").append(step.toolName).append('`')
        append(" · ").append(toolStatusLabel(step.status))
        val duration = formatDuration(step.durationMs)
        if (duration.isNotEmpty()) append(" · ").append(duration)
    }
    appendLine(head)
    val args = ExportRedactor.apply(step.argumentsSummary.trim(), level)
    if (args.isNotEmpty()) appendIndented("  - 参数：", "    ", args)
    val command = ExportRedactor.apply(step.command?.trim().orEmpty(), level)
    if (command.isNotEmpty() && command != args) appendIndented("  - 命令：", "    ", command)
    val result = ExportRedactor.apply(step.resultSummary?.trim().orEmpty(), level)
    if (result.isNotEmpty()) appendIndented("  - 结果：", "    ", result)
}

private fun StringBuilder.appendAssistantItem(item: ChatItem, level: ExportRedactionLevel) {
    val rounds = item.rounds
    val printedCalls = HashSet<String>()
    if (rounds.isNotEmpty()) {
        rounds.forEach { round ->
            appendThinkingBlock(ExportRedactor.apply(round.thinking, level))
            val text = ExportRedactor.apply(round.text.trim(), level)
            if (text.isNotEmpty()) {
                appendLine(text)
                appendLine()
            }
            round.callIds.forEach { callId ->
                val step = item.tools.firstOrNull { it.callId == callId } ?: return@forEach
                if (printedCalls.add(callId)) appendToolStep(step, level)
            }
        }
    } else {
        appendThinkingBlock(ExportRedactor.apply(item.thinking, level))
        val text = ExportRedactor.apply(item.text.trim(), level)
        if (text.isNotEmpty()) {
            appendLine(text)
            appendLine()
        }
    }
    // 未挂到任何轮次上的工具调用（旧数据或收尾阶段）按出现顺序补在末尾。
    item.tools.filterNot { it.callId in printedCalls }.forEach { step -> appendToolStep(step, level) }
    if (item.images.isNotEmpty()) {
        appendLine("- 模型输出图片：${item.images.size} 张")
        item.images.forEach { path -> appendLine("  - `${ExportRedactor.apply(path, level)}`") }
    }
    if (item.deliveredFiles.isNotEmpty()) {
        appendLine("- 交付文件：${item.deliveredFiles.size} 个")
        item.deliveredFiles.forEach { file ->
            appendLine("  - ${ExportRedactor.apply(file.name, level)}（${file.subtitle}）`${ExportRedactor.apply(file.localPath, level)}`")
        }
    }
}

/** 把会话当前分支格式化为 Markdown 文档。 */
internal fun exportConversationMarkdown(
    conversation: Conversation,
    exportedAt: Long = System.currentTimeMillis(),
    level: ExportRedactionLevel = ExportRedactionLevel.Secrets,
): String = buildString {
    val items = conversation.visibleItems()
    appendLine("# ${ExportRedactor.apply(conversation.title.trim(), level).ifEmpty { "未命名对话" }}")
    appendLine()
    appendLine("- 导出时间：${formatReadableTime(exportedAt)}")
    appendLine("- 创建时间：${formatReadableTime(conversation.createdAt)}")
    appendLine("- 最近更新：${formatReadableTime(conversation.updatedAt)}")
    appendLine("- 消息数：${items.size}")
    appendLine()
    appendLine("---")
    appendLine()
    items.forEach { item ->
        when (item.role) {
            "user" -> {
                appendLine("## 用户")
                appendLine()
                val text = ExportRedactor.apply(item.text.trim(), level)
                if (text.isNotEmpty()) {
                    appendLine(text)
                    appendLine()
                }
                if (item.attachments.isNotEmpty()) {
                    appendLine("- 附件：${item.attachments.joinToString("、") { att -> val name = ExportRedactor.apply(att.name, level); if (att.isImage) "${name}（图片）" else name }}")
                    appendLine()
                }
            }
            "assistant" -> {
                appendLine("## 助手")
                appendLine()
                appendAssistantItem(item, level)
            }
            "notice" -> {
                val notice = item.notice
                val title = notice?.let { "系统通知：${ExportRedactor.apply(it.title, level)}" } ?: "系统通知"
                appendLine("> $title")
                val detail = ExportRedactor.apply(notice?.detail?.trim().orEmpty(), level)
                if (detail.isNotEmpty()) {
                    appendLine(">")
                    detail.split('\n').forEach { line -> appendLine("> $line") }
                }
                val code = notice?.failureCode?.takeIf { it.isNotBlank() }?.let { ExportRedactor.apply(it, level) }
                if (code != null) appendLine(">")
                if (code != null) appendLine("> 错误码：$code")
                appendLine()
            }
            "command" -> {
                appendLine("> 命令：${ExportRedactor.apply(item.text.trim(), level).replace("\n", "\n> ")}")
                appendLine()
            }
            else -> {
                appendLine("## ${item.role}")
                appendLine()
                appendLine(ExportRedactor.apply(item.text.trim(), level))
                appendLine()
            }
        }
        appendLine("---")
        appendLine()
    }
}.trimEnd() + "\n"

private fun StringBuilder.appendPlainThinking(thinking: String) {
    val body = thinking.trim()
    if (body.isEmpty()) return
    appendLine("〔思考过程〕")
    appendLine(body)
    appendLine()
}

private fun StringBuilder.appendPlainToolStep(step: ToolStep, level: ExportRedactionLevel) {
    val head = buildString {
        append("〔工具调用〕").append(step.toolName)
        append(" · ").append(toolStatusLabel(step.status))
        val duration = formatDuration(step.durationMs)
        if (duration.isNotEmpty()) append(" · ").append(duration)
    }
    appendLine(head)
    val args = ExportRedactor.apply(step.argumentsSummary.trim(), level)
    if (args.isNotEmpty()) appendIndented("  参数：", "    ", args)
    val command = ExportRedactor.apply(step.command?.trim().orEmpty(), level)
    if (command.isNotEmpty() && command != args) appendIndented("  命令：", "    ", command)
    val result = ExportRedactor.apply(step.resultSummary?.trim().orEmpty(), level)
    if (result.isNotEmpty()) appendIndented("  结果：", "    ", result)
    appendLine()
}

private fun StringBuilder.appendPlainAssistantItem(item: ChatItem, level: ExportRedactionLevel) {
    val rounds = item.rounds
    val printedCalls = HashSet<String>()
    if (rounds.isNotEmpty()) {
        rounds.forEach { round ->
            appendPlainThinking(ExportRedactor.apply(round.thinking, level))
            val text = ExportRedactor.apply(round.text.trim(), level)
            if (text.isNotEmpty()) {
                appendLine(text)
                appendLine()
            }
            round.callIds.forEach { callId ->
                val step = item.tools.firstOrNull { it.callId == callId } ?: return@forEach
                if (printedCalls.add(callId)) appendPlainToolStep(step, level)
            }
        }
    } else {
        appendPlainThinking(ExportRedactor.apply(item.thinking, level))
        val text = ExportRedactor.apply(item.text.trim(), level)
        if (text.isNotEmpty()) {
            appendLine(text)
            appendLine()
        }
    }
    // 未挂到任何轮次上的工具调用（旧数据或收尾阶段）按出现顺序补在末尾。
    item.tools.filterNot { it.callId in printedCalls }.forEach { step -> appendPlainToolStep(step, level) }
    if (item.images.isNotEmpty()) {
        appendLine("模型输出图片：${item.images.size} 张")
        item.images.forEach { path -> appendLine("  ${ExportRedactor.apply(path, level)}") }
        appendLine()
    }
    if (item.deliveredFiles.isNotEmpty()) {
        appendLine("交付文件：${item.deliveredFiles.size} 个")
        item.deliveredFiles.forEach { file ->
            appendLine("  ${ExportRedactor.apply(file.name, level)}（${file.subtitle}）${ExportRedactor.apply(file.localPath, level)}")
        }
        appendLine()
    }
}

/** 把会话当前分支格式化为干净的纯文本：不带任何 Markdown 标记，整段复制粘贴不会夹带语法符号。 */
internal fun exportConversationPlainText(
    conversation: Conversation,
    exportedAt: Long = System.currentTimeMillis(),
    level: ExportRedactionLevel = ExportRedactionLevel.Secrets,
): String = buildString {
    val items = conversation.visibleItems()
    val divider = "────────────────────────────────────────"
    appendLine(ExportRedactor.apply(conversation.title.trim(), level).ifEmpty { "未命名对话" })
    appendLine("导出时间：${formatReadableTime(exportedAt)}")
    appendLine("创建时间：${formatReadableTime(conversation.createdAt)}")
    appendLine("最近更新：${formatReadableTime(conversation.updatedAt)}")
    appendLine("消息数：${items.size}")
    items.forEach { item ->
        appendLine()
        appendLine(divider)
        appendLine()
        when (item.role) {
            "user" -> {
                appendLine("【用户】")
                val text = ExportRedactor.apply(item.text.trim(), level)
                if (text.isNotEmpty()) {
                    appendLine(text)
                    appendLine()
                }
                if (item.attachments.isNotEmpty()) {
                    appendLine("附件：${item.attachments.joinToString("、") { att -> val name = ExportRedactor.apply(att.name, level); if (att.isImage) "${name}（图片）" else name }}")
                    appendLine()
                }
            }
            "assistant" -> {
                appendLine("【助手】")
                appendPlainAssistantItem(item, level)
            }
            "notice" -> {
                val notice = item.notice
                val title = notice?.let { "系统通知：${ExportRedactor.apply(it.title, level)}" } ?: "系统通知"
                appendLine("【$title】")
                val detail = ExportRedactor.apply(notice?.detail?.trim().orEmpty(), level)
                if (detail.isNotEmpty()) {
                    appendLine(detail)
                    appendLine()
                }
                val code = notice?.failureCode?.takeIf { it.isNotBlank() }?.let { ExportRedactor.apply(it, level) }
                if (code != null) {
                    appendLine("错误码：$code")
                    appendLine()
                }
            }
            "command" -> {
                appendLine("【命令】")
                appendLine(ExportRedactor.apply(item.text.trim(), level))
                appendLine()
            }
            else -> {
                appendLine("【${item.role}】")
                appendLine(ExportRedactor.apply(item.text.trim(), level))
                appendLine()
            }
        }
    }
}.trimEnd() + "\n"

private fun toolStepJson(step: ToolStep, level: ExportRedactionLevel): JsonObject = buildJsonObject {
    put("callId", step.callId)
    put("toolName", step.toolName)
    put("argumentsSummary", ExportRedactor.apply(step.argumentsSummary, level))
    val command = ExportRedactor.applyNullable(step.command, level)
    if (command != null) put("command", command) else put("command", JsonNull)
    val resultSummary = ExportRedactor.applyNullable(step.resultSummary, level)
    if (resultSummary != null) put("resultSummary", resultSummary) else put("resultSummary", JsonNull)
    put("status", step.status.name)
    if (step.durationMs != null) put("durationMs", step.durationMs) else put("durationMs", JsonNull)
    put("startedAt", step.startedAt)
    put("leadThinking", ExportRedactor.apply(step.leadThinking, level))
}

private fun messageJson(item: ChatItem, level: ExportRedactionLevel): JsonObject = buildJsonObject {
    put("id", item.id)
    put("role", item.role)
    put("text", ExportRedactor.apply(item.text, level))
    put("thinking", ExportRedactor.apply(item.thinking, level))
    val prompt = ExportRedactor.applyNullable(item.prompt, level)
    if (prompt != null) put("prompt", prompt) else put("prompt", JsonNull)
    put("pending", item.pending)
    if (item.parentId != null) put("parentId", item.parentId) else put("parentId", JsonNull)
    putJsonArray("rounds") {
        item.rounds.forEach { round ->
            add(
                buildJsonObject {
                    put("text", ExportRedactor.apply(round.text, level))
                    put("thinking", ExportRedactor.apply(round.thinking, level))
                    put("callIds", JsonArray(round.callIds.map { JsonPrimitive(it) }))
                },
            )
        }
    }
    putJsonArray("tools") { item.tools.forEach { add(toolStepJson(it, level)) } }
    putJsonArray("attachments") {
        item.attachments.forEach { att ->
            add(
                buildJsonObject {
                    put("id", att.id)
                    put("kind", att.kind)
                    put("name", ExportRedactor.apply(att.name, level))
                    put("mimeType", att.mimeType)
                    put("sizeBytes", att.sizeBytes)
                    put("localPath", ExportRedactor.apply(att.localPath, level))
                    put("textChars", att.textChars)
                    put("width", att.width)
                    put("height", att.height)
                },
            )
        }
    }
    putJsonArray("images") { item.images.forEach { add(JsonPrimitive(ExportRedactor.apply(it, level))) } }
    putJsonArray("deliveredFiles") {
        item.deliveredFiles.forEach { file ->
            add(
                buildJsonObject {
                    put("id", file.id)
                    put("kind", file.kind)
                    put("name", ExportRedactor.apply(file.name, level))
                    put("mimeType", file.mimeType)
                    put("sizeBytes", file.sizeBytes)
                    put("localPath", ExportRedactor.apply(file.localPath, level))
                    put("width", file.width)
                    put("height", file.height)
                },
            )
        }
    }
    val notice = item.notice
    if (notice != null) {
        putJsonObject("notice") {
            put("kind", notice.kind.name)
            val detail = ExportRedactor.applyNullable(notice.detail, level)
            if (detail != null) put("detail", detail) else put("detail", JsonNull)
            val failureCode = ExportRedactor.applyNullable(notice.failureCode, level)
            if (failureCode != null) put("failureCode", failureCode) else put("failureCode", JsonNull)
            put("attempt", notice.attempt)
            put("maxAttempts", notice.maxAttempts)
            put("retrying", notice.retrying)
            put("retryRecovered", notice.retryRecovered)
        }
    } else {
        put("notice", JsonNull)
    }
}

/** 把会话当前分支格式化为结构化 JSON。 */
internal fun exportConversationJson(
    conversation: Conversation,
    exportedAt: Long = System.currentTimeMillis(),
    level: ExportRedactionLevel = ExportRedactionLevel.Secrets,
): String {
    val items = conversation.visibleItems()
    val root = buildJsonObject {
        put("format", "vapor-conversation")
        put("version", 1)
        put("exportedAt", exportedAt)
        putJsonObject("conversation") {
            put("id", conversation.id)
            put("title", ExportRedactor.apply(conversation.title, level))
            put("createdAt", conversation.createdAt)
            put("updatedAt", conversation.updatedAt)
            put("pinned", conversation.pinned)
            putJsonArray("messages") { items.forEach { add(messageJson(it, level)) } }
        }
    }
    return ExportJson.encodeToString(JsonObject.serializer(), root) + "\n"
}

/** 按格式把会话渲染为文本（默认只遮凭据，避免备份/分享副本带出密码和密钥）。 */
internal fun renderConversationExport(
    conversation: Conversation,
    format: ConversationExportFormat,
    exportedAt: Long = System.currentTimeMillis(),
    level: ExportRedactionLevel = ExportRedactionLevel.Secrets,
): String = when (format) {
    ConversationExportFormat.Text -> exportConversationPlainText(conversation, exportedAt, level)
    ConversationExportFormat.Markdown -> exportConversationMarkdown(conversation, exportedAt, level)
    ConversationExportFormat.Json -> exportConversationJson(conversation, exportedAt, level)
}