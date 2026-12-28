// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 把一次助手快照里的工具调用合并进本轮已累计的步骤列表。
 *
 * 一轮运行里 Agent 会先后产生多条 AssistantMessage，每条快照只携带自己那一步的 toolCalls。
 * 合并规则只有一条：**只追加、不重排**——已有步骤保持原有相对顺序，新出现的调用按模型给出的顺序
 * 追加到末尾（同一步里的并行调用也按出现顺序）；已有步骤只刷新参数摘要，不覆盖状态 / 结果 / 耗时。
 */
internal fun mergeToolSteps(
    previous: List<ToolStep>,
    calls: List<ToolCallContent>,
    leadThinking: String? = null,
): List<ToolStep> {
    if (calls.isEmpty()) return previous
    val thinking = leadThinking?.takeIf { it.isNotBlank() }
    val result = previous.toMutableList()
    val indexById = HashMap<String, Int>(result.size)
    result.forEachIndexed { index, step -> indexById[step.callId] = index }
    calls.forEach { call ->
        val existingIndex = indexById[call.id]
        if (existingIndex != null) {
            val existing = result[existingIndex]
            result[existingIndex] = existing.copy(
                toolName = call.name,
                argumentsSummary = summarizeToolCallArguments(call).ifBlank { existing.argumentsSummary },
                command = prettyToolCallArguments(call) ?: existing.command,
                leadThinking = thinking?.takeIf { existing.leadThinking.isBlank() || existing.leadThinking.length < it.length }
                    ?: existing.leadThinking,
            )
        } else {
            indexById[call.id] = result.size
            result += ToolStep(
                callId = call.id,
                toolName = call.name,
                argumentsSummary = summarizeToolCallArguments(call),
                command = prettyToolCallArguments(call),
                status = ToolStatus.Running,
                startedAt = System.currentTimeMillis(),
                leadThinking = thinking.orEmpty(),
            )
        }
    }
    return result
}

/** 把工具结果写回对应步骤；找不到对应调用时单独补一条，避免结果丢失。 */
internal fun mergeToolResult(
    tools: List<ToolStep>,
    message: ToolResultMessage,
    images: List<String> = emptyList(),
): List<ToolStep> {
    val resultText = message.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }.trim()
    val status = if (message.isError) ToolStatus.Failed else ToolStatus.Success
    val attached = images.filter { it.isNotBlank() }.distinct()
    var matched = false
    val updated = tools.map { step ->
        if (step.callId == message.toolCallId) {
            matched = true
            step.copy(
                resultSummary = resultText.ifEmpty { if (message.isError) "失败" else "完成" },
                status = status,
                durationMs = message.durationMs,
                images = (step.images + attached).distinct(),
            )
        } else {
            step
        }
    }
    if (matched) return updated
    return updated + ToolStep(
        callId = message.toolCallId,
        toolName = message.toolName,
        argumentsSummary = toolDisplayName(message.toolName),
        resultSummary = resultText.ifEmpty { if (message.isError) "失败" else "完成" },
        status = status,
        durationMs = message.durationMs,
        images = attached,
    )
}

/** 从参数 JSON 里挑一个最能说明「这次调用来干什么」的摘要。 */
internal fun summarizeToolCallArguments(call: ToolCallContent): String {
    val args = call.arguments
    val preferred = listOf("query", "path", "command", "expression", "text", "prompt", "name", "id", "city")
    val value = preferred.firstNotNullOfOrNull { key ->
        (args[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    } ?: (args.values.firstOrNull() as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    if (value == null) return ""
    // 模型调用参数里的占位符在本机展示时还原成真值（执行前也会再还原一次）。
    val restored = value.replace('\n', ' ')
    return restored.let { if (it.length > 44) it.take(43) + "…" else it }
}

private val PrettyToolArgsJson = Json { prettyPrint = true }

internal fun prettyToolCallArguments(call: ToolCallContent): String? {
    if (call.arguments.isEmpty()) return null
    val encoded = runCatching { PrettyToolArgsJson.encodeToString(JsonObject.serializer(), call.arguments) }.getOrNull() ?: return null
    return encoded
}