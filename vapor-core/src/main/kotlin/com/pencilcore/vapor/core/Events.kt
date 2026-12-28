// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement

/**
 * Event protocol for one assistant response (port of pi-ai `AssistantMessageEvent`).
 *
 * Successful flows emit [Start] first, then block events, then terminate with [Done].
 * Failures terminate with [Error]. `partial` is a live snapshot of the response so far.
 */
sealed interface AssistantMessageEvent {
    /** Live snapshot of the response so far; null for the terminal [Done]/[Error] events. */
    val partial: AssistantMessage? get() = null

    data class Start(override val partial: AssistantMessage) : AssistantMessageEvent
    data class TextStart(val contentIndex: Int, override val partial: AssistantMessage) : AssistantMessageEvent
    data class TextDelta(val contentIndex: Int, val delta: String, override val partial: AssistantMessage) : AssistantMessageEvent
    data class TextEnd(val contentIndex: Int, val content: String, override val partial: AssistantMessage) : AssistantMessageEvent
    data class ThinkingStart(val contentIndex: Int, override val partial: AssistantMessage) : AssistantMessageEvent
    data class ThinkingDelta(val contentIndex: Int, val delta: String, override val partial: AssistantMessage) : AssistantMessageEvent
    data class ThinkingEnd(val contentIndex: Int, val content: String, override val partial: AssistantMessage) : AssistantMessageEvent
    data class ToolCallStart(val contentIndex: Int, override val partial: AssistantMessage) : AssistantMessageEvent
    data class ToolCallDelta(val contentIndex: Int, val delta: String, override val partial: AssistantMessage) : AssistantMessageEvent
    data class ToolCallEnd(val contentIndex: Int, val toolCall: ToolCallContent, override val partial: AssistantMessage) : AssistantMessageEvent
    /** Provider returned an image block (e.g. OpenRouter `delta.images` or a content-part array). */
    data class ImageDelta(
        val contentIndex: Int,
        val data: String,
        val mimeType: String,
        override val partial: AssistantMessage,
    ) : AssistantMessageEvent
    data class Done(val reason: StopReason, val message: AssistantMessage) : AssistantMessageEvent
    data class Error(val reason: StopReason, val error: AssistantMessage) : AssistantMessageEvent
}

/** A cold flow of assistant message events; collecting it performs the request. */
typealias AssistantMessageEventStream = Flow<AssistantMessageEvent>

/** Events emitted by the agent for UI updates. Port of pi-agent-core `AgentEvent`. */
sealed interface AgentEvent {
    data object AgentStart : AgentEvent
    data class AgentEnd(val messages: List<AgentMessage>) : AgentEvent
    data object TurnStart : AgentEvent
    data class TurnEnd(val message: AgentMessage, val toolResults: List<ToolResultMessage>) : AgentEvent
    data class MessageStart(val message: AgentMessage) : AgentEvent
    data class MessageUpdate(val message: AgentMessage, val assistantMessageEvent: AssistantMessageEvent) : AgentEvent
    data class MessageEnd(val message: AgentMessage) : AgentEvent
    data class ToolExecutionStart(val toolCallId: String, val toolName: String, val args: JsonElement?) : AgentEvent
    data class ToolExecutionUpdate(
        val toolCallId: String,
        val toolName: String,
        val args: JsonElement?,
        val partialResult: AgentToolResult<*>,
    ) : AgentEvent
    data class ToolExecutionEnd(
        val toolCallId: String,
        val toolName: String,
        val result: AgentToolResult<*>,
        val isError: Boolean,
        val durationMs: Long?,
    ) : AgentEvent

    /** 工具调用循环已被熔断，附带一次性提示信息；UI 据此展示异常通知。 */
    data class OutputGuardTriggered(val anomaly: OutputAnomaly) : AgentEvent
}

typealias AgentEventSink = suspend (AgentEvent) -> Unit