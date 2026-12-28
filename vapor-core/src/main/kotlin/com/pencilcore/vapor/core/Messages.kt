// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Kotlin port of `@earendil-works/pi-ai` message / content types.
 * JSON values use kotlinx.serialization [JsonElement].
 */

sealed interface ContentBlock {
    val type: String
}

data class TextContent(
    val text: String,
    val textSignature: String? = null,
) : ContentBlock {
    override val type: String get() = "text"
}

data class ImageContent(
    val data: String,
    val mimeType: String,
) : ContentBlock {
    override val type: String get() = "image"
}

data class ThinkingContent(
    val thinking: String,
    val thinkingSignature: String? = null,
    val redacted: Boolean = false,
) : ContentBlock {
    override val type: String get() = "thinking"
}

data class ToolCallContent(
    val id: String,
    val name: String,
    val arguments: JsonObject = JsonObject(emptyMap()),
    val thoughtSignature: String? = null,
    val namespace: String? = null,
    /** Set when the model's complete arguments text was not a valid JSON object. `arguments` is then `{}`. */
    val argumentsError: String? = null,
) : ContentBlock {
    override val type: String get() = "toolCall"
}

enum class StopReason(val wire: String) {
    PENDING("pending"),
    STOP("stop"),
    LENGTH("length"),
    TOOL_USE("toolUse"),
    ERROR("error"),
    ABORTED("aborted"),
    DEFERRED("deferred"),
    OUTPUT_ANOMALY("outputAnomaly"),
}

data class Usage(
    val input: Long = 0,
    val output: Long = 0,
    val cacheRead: Long = 0,
    val cacheWrite: Long = 0,
    val reasoning: Long? = null,
    val totalTokens: Long = 0,
    val cost: Cost = Cost(),
) {
    data class Cost(
        val input: Double = 0.0,
        val output: Double = 0.0,
        val cacheRead: Double = 0.0,
        val cacheWrite: Double = 0.0,
        val total: Double = 0.0,
    )

    companion object {
        val EMPTY = Usage()
    }
}

/**
 * AgentMessage: union of LLM messages + custom messages.
 * `CustomMessage` lets apps add app-only messages; `convertToLlm` filters them out.
 */
sealed interface AgentMessage {
    val role: String
    val timestamp: Long
}

sealed interface LlmMessage : AgentMessage

data class SystemMessage(
    val content: String = "",
    val sections: Map<String, String?>? = null,
    /** Complete definitions of tools that become available at this point. */
    val toolsAdded: List<Tool>? = null,
    /** Tools that stop being available at this point. */
    val toolsRemoved: List<ToolReference>? = null,
    override val timestamp: Long = 0L,
) : LlmMessage {
    override val role: String get() = "system"
}

data class UserMessage(
    val content: List<ContentBlock>,
    override val timestamp: Long = System.currentTimeMillis(),
) : LlmMessage {
    override val role: String get() = "user"

    val text: String
        get() = content.filterIsInstance<TextContent>().joinToString("") { it.text }

    companion object {
        fun ofText(text: String, images: List<ImageContent> = emptyList()): UserMessage =
            UserMessage(buildList {
                add(TextContent(text))
                addAll(images)
            })
    }
}

data class AssistantMessage(
    val content: List<ContentBlock>,
    val api: String = "unknown",
    val provider: String = "unknown",
    val model: String = "unknown",
    val responseModel: String? = null,
    val responseId: String? = null,
    val usage: Usage = Usage(),
    val stopReason: StopReason = StopReason.PENDING,
    val errorMessage: String? = null,
    val rawStopReason: String? = null,
    override val timestamp: Long = System.currentTimeMillis(),
    val durationMs: Long? = null,
    val thinkingLevel: ThinkingLevel? = null,
    /** 输出异常（重复截断 / 内容拦截等）；正常消息为 null。 */
    val outputAnomaly: OutputAnomaly? = null,
) : LlmMessage {
    override val role: String get() = "assistant"

    val textContent: String
        get() = content.filterIsInstance<TextContent>().joinToString("") { it.text }

    val reasoningContent: String
        get() = content.filterIsInstance<ThinkingContent>().joinToString("\n\n") { it.thinking }

    val toolCalls: List<ToolCallContent>
        get() = content.filterIsInstance<ToolCallContent>()

    companion object {
        fun empty(
            api: String,
            provider: String,
            model: String,
            stopReason: StopReason = StopReason.PENDING,
            errorMessage: String? = null,
        ) = AssistantMessage(
            content = emptyList(),
            api = api,
            provider = provider,
            model = model,
            usage = Usage.EMPTY,
            stopReason = stopReason,
            errorMessage = errorMessage,
        )
    }
}

data class ToolResultMessage(
    val toolCallId: String,
    val toolName: String,
    val content: List<ContentBlock>,
    val details: JsonElement? = null,
    val structuredContent: JsonElement? = null,
    val usage: Usage? = null,
    val isError: Boolean = false,
    override val timestamp: Long = System.currentTimeMillis(),
    val durationMs: Long? = null,
) : LlmMessage {
    override val role: String get() = "toolResult"
}

/** App-only message; filtered out by `defaultConvertToLlm`. */
data class CustomMessage(
    val customRole: String,
    val payload: JsonElement? = null,
    override val timestamp: Long = System.currentTimeMillis(),
) : AgentMessage {
    override val role: String get() = customRole
}