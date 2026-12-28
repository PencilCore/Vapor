// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

/**
 * 发送给模型前的工具调用协议自检。
 *
 * OpenAI 兼容协议要求：每条带 `tool_calls` 的 assistant 消息后面必须紧跟对应数量的 `role=tool` 结果。
 * 但在真实运行中，下面这些路径都会破坏这个配对：
 * - 工具执行中途被用户停止（并行工具批次结果还没来得及写回）；
 * - 流式响应在工具调用参数输出到一半时断网 / 读超时；
 * - 进程被杀后从 checkpoint 恢复。
 *
 * 一旦转录里留下悬空 `tool_calls`，之后每一句普通消息都会被服务端 400 拒绝，且没有任何自动恢复路径。
 * 因此每次启动新运行前都统一走这里：缺的结果补一条错误占位，孤立的 tool 结果丢弃。
 */
object ToolProtocolGuard {
    private const val PLACEHOLDER_TEXT = "This tool call was not executed or its result was lost (the session was interrupted here); no output is available."

    fun sanitize(messages: List<AgentMessage>): List<AgentMessage> {
        val out = ArrayList<AgentMessage>(messages.size + 4)
        var pendingIds: LinkedHashSet<String>? = null
        var pendingAssistant: AssistantMessage? = null
        var changed = false

        fun flushPending() {
            val ids = pendingIds ?: return
            val assistant = pendingAssistant
            if (assistant != null) {
                for (call in assistant.toolCalls) {
                    if (call.id in ids) continue
                    out.add(
                        ToolResultMessage(
                            toolCallId = call.id,
                            toolName = call.name,
                            content = listOf(TextContent(PLACEHOLDER_TEXT)),
                            isError = true,
                            timestamp = assistant.timestamp,
                        ),
                    )
                    changed = true
                }
            }
            pendingIds = null
            pendingAssistant = null
        }

        for (message in messages) {
            when (message) {
                is AssistantMessage -> {
                    flushPending()
                    out.add(message)
                    if (message.toolCalls.isNotEmpty()) {
                        pendingIds = LinkedHashSet(message.toolCalls.map { it.id })
                        pendingAssistant = message
                    }
                }

                is ToolResultMessage -> {
                    val pending = pendingIds
                    if (pending != null && pending.remove(message.toolCallId)) {
                        out.add(message)
                        if (pending.isEmpty()) {
                            pendingIds = null
                            pendingAssistant = null
                        }
                    } else {
                        // 没有对应的前序 tool_call：服务端同样会拒绝孤立的 role=tool，直接丢弃。
                        changed = true
                    }
                }

                is SystemMessage -> {
                    // 系统消息不会出现在 OpenAI messages 数组里（会合并到首条 system），
                    // 不打断正在进行中的工具配对，原样保留顺序。
                    out.add(message)
                }

                else -> {
                    flushPending()
                    out.add(message)
                }
            }
        }
        flushPending()
        if (!changed && out.size == messages.size) return messages
        return out
    }
}