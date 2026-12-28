// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.ToolResultMessage

/**
 * 从模型转录中抽取「用量流水」条目。
 *
 * - 每条返回过非零 usage 的助手消息记一条；
 * - 带 usage 的工具结果（目前只有子 Agent）单独记一条，模型名按来源标记；
 * - id 由消息自身的稳定字段拼出：同一会话转录反复落盘、上下文压缩后仍保留的历史条目都按 id 去重，
 *   删除会话不会删除流水，已消耗的 token 依旧计入总用量。
 */
fun usageRecordsFromTranscript(conversationId: String, messages: List<AgentMessage>): List<UsageRecord> {
    val out = ArrayList<UsageRecord>()
    for (message in messages) {
        when (message) {
            is AssistantMessage -> {
                val usage = message.usage
                if (usage.input > 0L || usage.output > 0L) {
                    val model = message.responseModel?.takeIf { it.isNotBlank() } ?: message.model
                    val reasoning = usage.reasoning ?: 0L
                    val anchor = message.responseId?.takeIf { it.isNotBlank() } ?: message.timestamp.toString()
                    out += UsageRecord(
                        id = "a|$conversationId|$anchor|$model|${usage.input}|${usage.output}|${usage.cacheRead}|${usage.cacheWrite}|$reasoning",
                        conversationId = conversationId,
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
                }
            }
            is ToolResultMessage -> {
                val usage = message.usage
                if (usage != null && (usage.input > 0L || usage.output > 0L)) {
                    val model = if (message.toolName == "subagent") "子 Agent" else "工具 ${message.toolName}"
                    val reasoning = usage.reasoning ?: 0L
                    out += UsageRecord(
                        id = "t|$conversationId|${message.toolCallId}|$model|${usage.input}|${usage.output}|${usage.cacheRead}|${usage.cacheWrite}|$reasoning",
                        conversationId = conversationId,
                        model = model,
                        input = usage.input,
                        output = usage.output,
                        cacheRead = usage.cacheRead,
                        cacheWrite = usage.cacheWrite,
                        reasoning = reasoning,
                        durationMs = 0L,
                        timestamp = message.timestamp,
                        isSubagent = true,
                    )
                }
            }
            else -> Unit
        }
    }
    return out
}