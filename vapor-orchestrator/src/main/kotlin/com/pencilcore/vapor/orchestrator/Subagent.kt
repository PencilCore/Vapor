// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.Agent
import com.pencilcore.vapor.core.AgentInitialState
import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AgentOptions
import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.AgentTurnDecision
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.BeforeToolCallHook
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.OutputAnomalyKind
import com.pencilcore.vapor.core.RepeatToolBreakerConfig
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.Usage
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Meta-tool that delegates a focused task to a nested [Agent] running on the same
 * stream function and a subset of the currently visible tools. Only the sub-agent's
 * final text comes back to the parent conversation.
 */
class SubagentTool(
    private val visibleTools: () -> List<AgentTool>,
    private val streamFn: StreamFn,
    /** 解析子代理要用的模型；suspend 以便按父会话（协程上下文里的会话作用域）取该会话自己的模型。 */
    private val modelProvider: suspend () -> Model,
    private val getApiKey: (suspend (String) -> String?)? = null,
    private val beforeToolCall: BeforeToolCallHook? = null,
    private val sessionId: String? = null,
    private val maxTurns: () -> Int = { 8 },
    /**
     * 按子代理实际拿到的工具名集合生成系统提示（默认只给一句子代理前言；编排器会注入核心层 + 对应产品政策，
     * 让子代理的工具表和提示词一致，继承的工具不再没有使用规则）。
     */
    private val systemPromptProvider: (Set<String>) -> String = { DEFAULT_SYSTEM_PROMPT },
    private val toolName: String = "subagent",
) {
    val tool: AgentTool = AgentTool(
        name = toolName,
        description = "Delegate a self-contained task to a sub-agent that works in its own context and " +
            "returns only its final answer. Use it for multi-step research or side work that would bloat the main conversation.",
        label = "Subagent",
        parameters = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "task",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Complete, self-contained task description for the sub-agent")
                        },
                    )
                    put(
                        "tools",
                        buildJsonObject {
                            put("type", "array")
                            put("description", "Optional subset of tool names the sub-agent may use")
                            put("items", buildJsonObject { put("type", "string") })
                        },
                    )
                },
            )
            put("required", buildJsonArray { add(JsonPrimitive("task")) })
        },
        execute = { _, params, signal, _ -> execute(params, signal) },
    )

    private suspend fun execute(params: JsonElement, parentSignal: AbortSignal?): AgentToolResult<*> {
        val args = params as? JsonObject ?: JsonObject(emptyMap())
        val task = (args["task"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (task.isEmpty()) {
            return AgentToolResult<Any?>(content = listOf(TextContent("Missing required parameter: task")), isError = true)
        }
        if (parentSignal?.isAborted == true) {
            return AgentToolResult<Any?>(
                content = listOf(TextContent("Sub-agent was aborted before starting.")),
                isError = true,
            )
        }
        val requestedTools = (args["tools"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.toSet()
        var available = visibleTools().filter { it.name != toolName }
        if (requestedTools != null) {
            available = available.filter { it.name in requestedTools }
        }
        val subagentPrompt = systemPromptProvider(available.mapTo(LinkedHashSet()) { it.name })

        var turns = 0
        val subAgent = Agent(
            AgentOptions(
                initialState = AgentInitialState(
                    systemPrompt = subagentPrompt,
                    model = modelProvider(),
                    // 子代理不跟随主会话的思考强度：用「默认」档，不额外发送强度参数（与旧行为一致）。
                    thinkingLevel = com.pencilcore.vapor.core.ThinkingLevel.DEFAULT,
                    tools = available,
                ),
                streamFn = streamFn,
                getApiKey = getApiKey,
                beforeToolCall = beforeToolCall,
                // 子代理没有会话级压缩器：至少要截断较早的大工具输出 / 超长历史，避免 8 轮工具循环把窗口撑爆。
                transformContext = { messages, _ -> pruneSubagentContext(messages) },
                finishTurn = { _, _ ->
                    turns++
                    if (turns >= maxTurns().coerceAtLeast(1)) AgentTurnDecision.End else null
                },
                sessionId = sessionId,
                repeatToolBreaker = RepeatToolBreakerConfig(),
            ),
        )

        // 父任务被中止（用户点停止 / 新建或切换对话）时，子 Agent 必须跟着中止：
        // 否则子 Agent 的流式请求不持有父级 AbortSignal，阻塞中的 HTTP 读取不会被取消，父任务会一直卡在等子 Agent 上。
        val abortChild: () -> Unit = { subAgent.abort() }
        parentSignal?.onAbort(abortChild)
        var failure: Throwable? = null
        try {
            if (parentSignal?.isAborted != true) subAgent.prompt(task)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            failure = error
        } finally {
            parentSignal?.removeListener(abortChild)
        }

        val assistantMessages = subAgent.state.messages.filterIsInstance<AssistantMessage>()
        val last = assistantMessages.lastOrNull()
        // 最后一步可能因为 maxTurns 用尽只留下一条带 toolCalls、没有正文的 assistant：
        // 此时回退到此前任何一条有正文的 assistant，而不是误报“没有输出”并把空结果当成功。
        val lastText = last?.textContent?.takeIf { text ->
            text.isNotBlank() && last.stopReason != StopReason.ERROR &&
                last.stopReason != StopReason.ABORTED && last.stopReason != StopReason.OUTPUT_ANOMALY
        }
        val earlierText = assistantMessages.asReversed()
            .firstOrNull { it.textContent.isNotBlank() && it.stopReason != StopReason.OUTPUT_ANOMALY }
            ?.textContent?.trim()
            ?.takeIf { it.isNotBlank() }
        val ranOutOfTurns = last != null && last.stopReason == StopReason.TOOL_USE && last.toolCalls.isNotEmpty()
        val text = when {
            lastText != null -> lastText
                ranOutOfTurns && earlierText != null -> "$earlierText\n\n(The subagent reached the maximum number of turns and the tool loop was interrupted; the text above is its last output before the interruption.)"
            ranOutOfTurns -> "Sub-agent reached max turns while still calling tools and produced no final answer."
            last?.errorMessage?.isNotBlank() == true -> last.errorMessage!!
            earlierText != null -> earlierText
            failure?.message?.isNotBlank() == true -> failure.message!!
            else -> "Sub-agent produced no output."
        }
        val isError = failure != null || last == null || ranOutOfTurns ||
            last.stopReason == StopReason.ERROR ||
            last.stopReason == StopReason.ABORTED ||
            last.stopReason == StopReason.OUTPUT_ANOMALY ||
            last.outputAnomaly != null
        val totalUsage = sumUsage(assistantMessages.map { it.usage })
        return AgentToolResult<Any?>(
            content = listOf(TextContent(text)),
            details = null,
            usage = totalUsage,
            isError = isError,
        )
    }

    companion object {
        val DEFAULT_SYSTEM_PROMPT = "You are a focused sub-agent. Complete the assigned task using the available tools, " +
            "then reply with a concise final answer. Do not ask follow-up questions."

        private const val MAX_SUBAGENT_CONTEXT_CHARS = 48_000
        private const val OLD_TOOL_RESULT_HEAD_CHARS = 600
        private const val KEEP_RECENT_TOOL_RESULTS_FULL = 4

        /** 子代理上下文瘦身：截断较早的工具输出、超限时只保留最近窗口，且不拆散 tool_call / tool_result 配对。 */
        internal fun pruneSubagentContext(messages: List<AgentMessage>): List<AgentMessage> {
            var fullToolsLeft = KEEP_RECENT_TOOL_RESULTS_FULL
            val slim = ArrayList<AgentMessage>(messages.size)
            for (index in messages.indices.reversed()) {
                val message = messages[index]
                if (message is ToolResultMessage) {
                    if (fullToolsLeft > 0) {
                        fullToolsLeft--
                        slim += message
                    } else {
                        var remaining = OLD_TOOL_RESULT_HEAD_CHARS
                        val blocks = message.content.mapNotNull { block ->
                            when (block) {
                                is TextContent -> {
                                    if (remaining <= 0) return@mapNotNull null
                                    val piece = block.text.take(remaining)
                                    remaining -= piece.length
            if (piece.isEmpty()) null else TextContent(piece + if (piece.length < block.text.length) "…(older subagent tool output was truncated)" else "")
                                }
                                is ImageContent -> null
                                else -> block
                            }
                        }
                        slim += message.copy(content = blocks)
                    }
                } else {
                    slim += message
                }
            }
            val prepared = slim.asReversed()
            if (prepared.sumOf { roughChars(it) } <= MAX_SUBAGENT_CONTEXT_CHARS) return prepared

            val firstSystem = prepared.firstOrNull() as? SystemMessage
            val rest = if (firstSystem != null) prepared.drop(1) else prepared
            var start = rest.size
            var used = 0
            while (start > 0) {
                val cost = roughChars(rest[start - 1])
                if (start < rest.size && used + cost > MAX_SUBAGENT_CONTEXT_CHARS) break
                used += cost
                start--
            }
            // 起点不能落在孤立的 ToolResultMessage 上：回退到发起它的 assistant（tool_calls 一起保留）。
            while (start > 0 && start < rest.size && rest[start] is ToolResultMessage) start--
            val kept = rest.subList(start, rest.size)
            return if (firstSystem != null) listOf(firstSystem) + kept else kept
        }

        private fun roughChars(message: AgentMessage): Int = when (message) {
            is SystemMessage -> message.content.length
            is AssistantMessage -> message.content.sumOf { block ->
                when (block) {
                    is TextContent -> block.text.length
                    else -> 64
                }
            }
            is ToolResultMessage -> message.content.sumOf { block ->
                when (block) {
                    is TextContent -> block.text.length
                    is ImageContent -> 4000
                    else -> 64
                }
            }
            else -> message.toString().length
        }
    }
}

/** Sum token usage across several assistant messages. */
fun sumUsage(usages: List<Usage>): Usage = usages.fold(Usage.EMPTY) { acc, usage ->
    val hasReasoning = acc.reasoning != null || usage.reasoning != null
    Usage(
        input = acc.input + usage.input,
        output = acc.output + usage.output,
        cacheRead = acc.cacheRead + usage.cacheRead,
        cacheWrite = acc.cacheWrite + usage.cacheWrite,
        reasoning = if (hasReasoning) (acc.reasoning ?: 0) + (usage.reasoning ?: 0) else null,
        totalTokens = acc.totalTokens + usage.totalTokens,
    )
}