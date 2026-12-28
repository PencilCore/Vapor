// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Tool declaration visible to the model. `parameters` is a JSON Schema object. */
data class Tool(
    val name: String,
    val description: String,
    val parameters: JsonObject = JsonObject(emptyMap()),
)

data class ToolReference(val name: String)

/** Final or partial result produced by a tool. */
data class AgentToolResult<T>(
    val content: List<ContentBlock> = emptyList(),
    val details: T? = null,
    val structuredContent: JsonElement? = null,
    val usage: Usage? = null,
    val isError: Boolean = false,
    val terminate: Boolean = false,
)

typealias ToolUpdateCallback = suspend (AgentToolResult<*>) -> Unit

/**
 * Executable tool used by the agent loop. Port of `AgentTool` in pi-agent-core.
 */
class AgentTool(
    val name: String,
    val description: String,
    val parameters: JsonObject,
    val label: String = name,
    /** Per-tool override of the default execution mode. */
    val executionMode: ToolExecutionMode? = null,
    val replay: String? = null,
    val outputSchema: JsonObject? = null,
    /** Compatibility shim for raw tool-call arguments before schema validation. */
    val prepareArguments: ((JsonElement) -> JsonObject)? = null,
    /**
     * 是否用 vapor-core 的简化 schema 校验器校验参数。
     * 宿主若已有自己的宽松参数约定（参数由宿主工具执行器解析），可置 false 直接透传原始参数。
     */
    val validateArguments: Boolean = true,
    /**
     * 只读观察类调用的豁免判断：返回 true 表示这次调用不改变设备/界面状态（例如 display 的 ui / screenshot / list）。
     * 暂停（用户接管虚拟屏 / 手动暂停）期间或刚放行时，这类调用不会被当成「暂停前旧计划」作废——
     * 它们正是放行后重新观察界面所必需的，允许执行不会伤到任何状态；否则会出现「要求模型重新观察，却把重新观察也拒掉」的死循环。
     */
    val pauseStaleExempt: ((params: JsonElement) -> Boolean)? = null,
    /**
     * 「独立批」判定：同一个 [ToolExecutionMode.SEQUENTIAL] 工具在同一轮被多次调用时，若这些调用彼此互不依赖
     * （例如并发搜索多个关键词、每次搜索各开一个标签），返回 true 即可让这一批脱离串行、并发执行；
     * 执行期间协程上下文会带上 [IndependentToolBatch]，工具据此给每次调用分配独立资源。
     * 只有整批调用都来自同一个工具且每一条都返回 true 才并发；任何一条不满足仍按声明顺序串行。
     */
    val independentBatch: ((params: JsonElement) -> Boolean)? = null,
    val execute: suspend (
        toolCallId: String,
        params: JsonElement,
        signal: AbortSignal?,
        onUpdate: ToolUpdateCallback?,
    ) -> AgentToolResult<*>,
)

/** Final outcome of a tool call after hooks ran. */
data class AgentToolCallOutcome(
    val toolCall: ToolCallContent,
    val result: AgentToolResult<*>,
    val isError: Boolean,
    /** Milliseconds `execute()` took, measured with a monotonic clock; null when the tool did not run. */
    val durationMs: Long? = null,
)

/**
 * 工具执行的协程上下文标记：这一批调用被调度为「互相独立的并发批」
 * （同一个 SEQUENTIAL 工具的多条调用，[AgentTool.independentBatch] 全部为 true，例如模型同一轮发出的多个 browser 搜索）。
 * 工具可据此给每次调用分配独立资源（如各开一个浏览器标签并行加载）；普通的串行批 / 并行批里没有这个元素。
 */
class IndependentToolBatch(val size: Int) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<IndependentToolBatch>
}