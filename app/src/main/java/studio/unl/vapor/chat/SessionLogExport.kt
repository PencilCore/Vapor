// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import com.pencilcore.vapor.core.privacy.ExportRedactionLevel
import com.pencilcore.vapor.core.privacy.ExportRedactor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import studio.unl.vapor.ChatItem
import studio.unl.vapor.Conversation
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.ToolStep

private val SessionLogReadableTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
private val SessionLogFileTime = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

/** 会话日志文件名：`标题_日志_yyyyMMdd_HHmmss.log`。 */
internal fun sessionLogFileName(title: String, exportedAt: Long): String =
    "${sanitizeExportTitle(title)}_日志_${SessionLogFileTime.format(Date(exportedAt))}.log"

private fun sessionLogTime(millis: Long): String = SessionLogReadableTime.format(Date(millis))

private fun sessionLogDuration(ms: Long?): String = when {
    ms == null || ms < 0 -> ""
    ms >= 1000 -> String.format(Locale.US, "%.1f 秒", ms / 1000.0)
    else -> "$ms 毫秒"
}

private fun toolStatusText(status: ToolStatus): String = when (status) {
    ToolStatus.Running -> "进行中"
    ToolStatus.Success -> "成功"
    ToolStatus.Failed -> "失败"
}

/** 追加带缩进的多行块：第一行统一缩进，后续行对齐到同一层级。 */
private fun StringBuilder.appendLogBlock(label: String, text: String, indent: String = "      ") {
    val body = text.trimEnd()
    if (body.isEmpty()) return
    appendLine("$indent$label:")
    body.split('\n').forEach { line -> appendLine("$indent  $line") }
}

private fun StringBuilder.appendSessionToolStep(
    index: Int,
    step: ToolStep,
    redact: (String) -> String,
) {
    val head = buildString {
        append("        [").append(index).append("] ").append(step.toolName)
        append(" · ").append(toolStatusText(step.status))
        val duration = sessionLogDuration(step.durationMs)
        if (duration.isNotEmpty()) append(" · ").append(duration)
        if (step.startedAt > 0L) append(" · 开始 ").append(sessionLogTime(step.startedAt))
        if (step.images.isNotEmpty()) append(" · 图片 ").append(step.images.size).append(" 张")
    }
    appendLine(head)
    val args = redact(step.argumentsSummary.trim())
    if (args.isNotEmpty()) appendLogBlock("参数", args, indent = "          ")
    val command = redact(step.command?.trim().orEmpty())
    if (command.isNotEmpty() && command != args) appendLogBlock("命令", command, indent = "          ")
    val result = redact(step.resultSummary?.trim().orEmpty())
    if (result.isNotEmpty()) appendLogBlock("结果", result, indent = "          ")
    step.images.forEach { path -> appendLine("          图片: ${redact(path)}") }
}

private fun StringBuilder.appendSessionAssistant(
    item: ChatItem,
    redact: (String) -> String,
) {
    val durations = sessionLogDuration(item.elapsedMs)
    val meta = buildList {
        durations.takeIf { it.isNotEmpty() }?.let { add("耗时 $it") }
        item.tokens?.let { add("Token $it") }
        if (item.rounds.isNotEmpty()) add("轮次 ${item.rounds.size}")
        if (item.tools.isNotEmpty()) add("工具 ${item.tools.size} 次")
        if (item.pending) add("进行中")
    }
    if (meta.isNotEmpty()) appendLine("      " + meta.joinToString(" · "))

    val printedCalls = HashSet<String>()
    var toolIndex = 0
    fun printTool(step: ToolStep) {
        toolIndex += 1
        appendSessionToolStep(toolIndex, step, redact)
    }

    if (item.rounds.isNotEmpty()) {
        item.rounds.forEachIndexed { roundIndex, round ->
            appendLine("      --- 轮次 ${roundIndex + 1}/${item.rounds.size} ---")
            appendLogBlock("思考", redact(round.thinking), indent = "      ")
            appendLogBlock("正文", redact(round.text), indent = "      ")
            round.callIds.forEach { callId ->
                val step = item.tools.firstOrNull { it.callId == callId }
                if (step != null && printedCalls.add(callId)) printTool(step)
            }
        }
    } else {
        appendLogBlock("思考", redact(item.thinking), indent = "      ")
        appendLogBlock("正文", redact(item.text), indent = "      ")
    }
    // 没挂到任何轮次上的工具调用（旧数据 / 收尾阶段）按出现顺序补在末尾。
    item.tools.filterNot { it.callId in printedCalls }.forEach { step -> printTool(step) }

    if (item.images.isNotEmpty()) {
        appendLine("      输出图片 (${item.images.size}):")
        item.images.forEach { path -> appendLine("        - ${redact(path)}") }
    }
    if (item.deliveredFiles.isNotEmpty()) {
        appendLine("      交付文件 (${item.deliveredFiles.size}):")
        item.deliveredFiles.forEach { file ->
            appendLine("        - ${redact(file.name)}（${file.subtitle}） · ${redact(file.localPath)}")
        }
    }
    if (item.knowledgeRefs.isNotEmpty()) {
        appendLine("      参考资料 (${item.knowledgeRefs.size}):")
        item.knowledgeRefs.forEach { ref ->
            val title = redact(ref.title).ifBlank { "未命名" }
            val score = String.format(Locale.US, "%.2f", ref.score)
            appendLine("        - $title · 相关度 $score · ${redact(ref.source)}")
        }
    }
}

/**
 * 把会话当前分支渲染为诊断日志（.log）：
 * 会话元信息 + 诊断摘要（耗时 / Token / 工具状态 / 系统通知）+ 逐条事件（正文、思考、工具调用、附件与错误详情）。
 * 与「导出对话」相比保留更多运行细节，用于排查模型、工具或运行失败问题；默认只遮蔽凭据。
 */
internal fun renderSessionLog(
    conversation: Conversation,
    exportedAt: Long = System.currentTimeMillis(),
    level: ExportRedactionLevel = ExportRedactionLevel.Secrets,
): String {
    fun redact(text: String): String = ExportRedactor.apply(text, level)

    val items = conversation.visibleItems()
    val assistants = items.filter { it.role == "assistant" }
    val tools = assistants.flatMap { it.tools }
    val notices = items.mapNotNull { it.notice }

    val totalElapsed = assistants.sumOf { it.elapsedMs ?: 0L }
    val totalTokens = assistants.sumOf { it.tokens ?: 0L }
    val roundCount = assistants.sumOf { item ->
        when {
            item.rounds.isNotEmpty() -> item.rounds.size
            item.text.isNotBlank() || item.thinking.isNotBlank() -> 1
            else -> 0
        }
    }
    val noticeSummary = notices
        .groupingBy { it.kind.name }
        .eachCount()
        .entries
        .joinToString(" · ") { "${it.key}×${it.value}" }
    val failureCodes = notices.mapNotNull { it.failureCode?.takeIf { code -> code.isNotBlank() } }.distinct()

    return buildString {
        appendLine("Vapor 会话日志")
        appendLine("==================================================")
        appendLine("会话: ${redact(conversation.title.trim()).ifEmpty { "未命名对话" }}")
        appendLine("会话 ID: ${conversation.id}")
        appendLine("模式: ${if (conversation.chatOnly) "聊天模式" else "任务模式"}")
        appendLine("创建时间: ${sessionLogTime(conversation.createdAt)}")
        appendLine("最近更新: ${sessionLogTime(conversation.updatedAt)}")
        appendLine("导出时间: ${sessionLogTime(exportedAt)}")
        appendLine("当前分支消息数: ${items.size}")
        if (conversation.ephemeral) appendLine("临时会话: 是")
        if (conversation.tags.isNotEmpty()) appendLine("标签: ${conversation.tags.joinToString("、") { redact(it) }}")
        conversation.personaId?.takeIf { it.isNotBlank() }?.let { appendLine("人格: ${redact(it)}") }
        if (conversation.knowledgeBaseIds.isNotEmpty()) {
            appendLine("知识库: ${conversation.knowledgeBaseIds.joinToString(", ")}")
        }
        appendLine()
        appendLine("-------- 诊断摘要 --------")
        appendLine("消息: ${items.size}（用户 ${items.count { it.role == "user" }} · 助手 ${assistants.size} · 通知 ${items.count { it.role == "notice" }}）")
        appendLine("助手耗时合计: ${sessionLogDuration(totalElapsed).ifEmpty { "0 毫秒" }}")
        appendLine("助手 Token 合计: $totalTokens")
        appendLine("模型轮次: $roundCount")
        if (tools.isNotEmpty()) {
            appendLine(
                "工具调用: ${tools.size}（成功 ${tools.count { it.status == ToolStatus.Success }} · " +
                    "失败 ${tools.count { it.status == ToolStatus.Failed }} · " +
                    "进行中 ${tools.count { it.status == ToolStatus.Running }}）",
            )
        }
        if (notices.isNotEmpty()) appendLine("系统通知: ${notices.size}（$noticeSummary）")
        if (failureCodes.isNotEmpty()) appendLine("错误码: ${failureCodes.joinToString(", ")}")
        appendLine()
        appendLine("-------- 事件记录 --------")

        items.forEachIndexed { index, item ->
            val seq = (index + 1).toString().padStart(3, '0')
            when (item.role) {
                "user" -> {
                    appendLine("[$seq] user  #${item.id}")
                    appendLogBlock("文本", redact(item.text))
                    val prompt = item.prompt?.let { redact(it) }
                    if (!prompt.isNullOrBlank() && prompt != redact(item.text)) appendLogBlock("提示词", prompt)
                    if (item.attachments.isNotEmpty()) {
                        appendLine("      附件 (${item.attachments.size}):")
                        item.attachments.forEach { att ->
                            val detail = listOf(
                                att.kind,
                                redact(att.name),
                                att.summary,
                                redact(att.localPath),
                            ).filter { it.isNotBlank() }.joinToString(" · ")
                            appendLine("        - $detail")
                        }
                    }
                }
                "assistant" -> {
                    appendLine("[$seq] assistant  #${item.id}")
                    appendSessionAssistant(item) { text -> redact(text) }
                }
                "notice" -> {
                    val notice = item.notice
                    appendLine("[$seq] notice  #${item.id}")
                    if (notice == null) {
                        appendLogBlock("内容", redact(item.text))
                    } else {
                        appendLine("      类型: ${notice.kind.name}")
                        appendLine("      标题: ${redact(notice.title)}")
                        notice.failureCode?.takeIf { it.isNotBlank() }?.let { appendLine("      错误码: ${redact(it)}") }
                        if (notice.attempt > 0 || notice.maxAttempts > 0) {
                            appendLine(
                                "      重试: ${notice.attempt}/${notice.maxAttempts} · " +
                                    "进行中=${notice.retrying} · 已恢复=${notice.retryRecovered}",
                            )
                        }
                        appendLogBlock("详情", redact(notice.detail.orEmpty()))
                        appendLogBlock("文本", redact(item.text))
                    }
                }
                "command" -> {
                    appendLine("[$seq] command  #${item.id}")
                    appendLogBlock("文本", redact(item.text))
                }
                else -> {
                    appendLine("[$seq] ${item.role}  #${item.id}")
                    appendLogBlock("文本", redact(item.text))
                }
            }
            appendLine()
        }
    }.trimEnd() + "\n"
}