// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.serialization.json.JsonElement

enum class ToolExecutionMode { SEQUENTIAL, PARALLEL }

/** Controls how many queued messages are injected at a queue drain point. */
enum class QueueMode { ALL, ONE_AT_A_TIME }

enum class ThinkingLevel(val wire: String) {
    OFF("off"),

    /** 交给服务商默认策略：不发送强度参数（有些模型只支持思考开/关，用这一档表示「开」）。 */
    DEFAULT("default"),
    MINIMAL("minimal"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high"),
    XHIGH("xhigh"),
    MAX("max");

    companion object {
        fun fromWire(value: String?): ThinkingLevel? =
            entries.firstOrNull { it.wire == value || it.name.equals(value, ignoreCase = true) }
    }
}

data class Model(
    val id: String = "unknown",
    val name: String = "unknown",
    val api: String = "openai-completions",
    val provider: String = "unknown",
    val baseUrl: String = "",
    val reasoning: Boolean = false,
    val input: List<String> = listOf("text"),
    val contextWindow: Long = 0,
    val maxTokens: Long = 0,
    val headers: Map<String, String> = emptyMap(),
    /** 服务商品牌 key（如 OPENAI / ALIYUN / DEEPSEEK / OPENROUTER），用于按服务商适配思考参数；空则按 baseUrl 推断。 */
    val brand: String = "",
)

/** Normalized request context: prompt and tool declarations live in the transcript's system messages. */
data class TranscriptContext(
    val messages: List<LlmMessage>,
)

data class StreamOptions(
    val apiKey: String? = null,
    val reasoning: ThinkingLevel? = null,
    val sessionId: String? = null,
    val maxTokens: Long? = null,
    val temperature: Double? = null,
    val signal: AbortSignal? = null,
    val headers: Map<String, String> = emptyMap(),
)

/**
 * Stream function used by the agent loop (port of `StreamFn`).
 *
 * Contract:
 * - Failures must be encoded in the returned flow via [AssistantMessageEvent.Error]
 *   with a final message whose stopReason is ERROR or ABORTED.
 */
fun interface StreamFn {
    fun stream(model: Model, context: TranscriptContext, options: StreamOptions): AssistantMessageEventStream
}

/** Global fallback stream function (port of `stream-fn.ts`). */
object DefaultStreamFn {
    @Volatile
    private var current: StreamFn? = null

    fun set(streamFn: StreamFn?) {
        current = streamFn
    }

    fun get(): StreamFn =
        current ?: error("No default stream function configured. Pass streamFn explicitly or call DefaultStreamFn.set().")

    fun getOrNull(): StreamFn? = current
}

data class AgentContext(
    val messages: MutableList<AgentMessage> = mutableListOf(),
    val tools: List<AgentTool>? = null,
)

// ---------------------------------------------------------------------------
// Hooks
// ---------------------------------------------------------------------------

data class BeforeToolCallResult(
    val block: Boolean = false,
    val reason: String? = null,
    val terminate: Boolean = false,
)

/** Field-by-field partial override of a tool result; null fields keep the original value. */
data class AfterToolCallResult(
    val content: List<ContentBlock>? = null,
    val details: JsonElement? = null,
    val structuredContent: JsonElement? = null,
    val isError: Boolean? = null,
    val usage: Usage? = null,
    val terminate: Boolean? = null,
)

data class BeforeToolCallContext(
    val assistantMessage: AssistantMessage,
    val toolCall: ToolCallContent,
    val args: JsonElement,
    val context: AgentContext,
)

data class AfterToolCallContext(
    val assistantMessage: AssistantMessage,
    val toolCall: ToolCallContent,
    val args: JsonElement,
    val result: AgentToolResult<*>,
    val isError: Boolean,
    val context: AgentContext,
)

/** Context passed to completed-turn callbacks. */
data class AgentTurnContext(
    val message: AssistantMessage,
    val toolResults: List<ToolResultMessage>,
    val context: AgentContext,
    val newMessages: List<AgentMessage>,
)

sealed interface AgentTurnDecision {
    data object Continue : AgentTurnDecision
    data object End : AgentTurnDecision
}

/** Replacement runtime state used by the agent loop before starting another provider request. */
data class AgentLoopTurnUpdate(
    val context: AgentContext? = null,
    val messages: List<AgentMessage>? = null,
    val model: Model? = null,
    val thinkingLevel: ThinkingLevel? = null,
)

data class PrepareRequestContext(
    val context: AgentContext,
    val model: Model,
    val thinkingLevel: ThinkingLevel,
)

data class AgentRequestUpdate(
    val context: AgentContext? = null,
    val model: Model? = null,
    val thinkingLevel: ThinkingLevel? = null,
)

typealias PrepareNextTurnContext = AgentTurnContext

typealias FinishTurn = suspend (AgentTurnContext, AbortSignal?) -> AgentTurnDecision?
typealias PrepareRequest = suspend (PrepareRequestContext, AbortSignal?) -> AgentRequestUpdate?
typealias PrepareNextTurn = suspend (PrepareNextTurnContext) -> AgentLoopTurnUpdate?
typealias BeforeToolCallHook = suspend (BeforeToolCallContext, AbortSignal?) -> BeforeToolCallResult?
typealias AfterToolCallHook = suspend (AfterToolCallContext, AbortSignal?) -> AfterToolCallResult?

/** Filters app-only messages before the request reaches the model. */
fun defaultConvertToLlm(messages: List<AgentMessage>): List<LlmMessage> =
    messages.filterIsInstance<LlmMessage>()

/**
 * 模型正常停止（stopReason=STOP）且没有工具调用、但回复明显没写完时的自动续跑策略。
 *
 * 命中 [IncompleteReplyDetector.looksUnfinished] 时，Agent 循环会注入一条内部提醒（不显示为聊天气泡）
 * 让模型接着把下一步做完，最多自动续跑 [maxAutoContinues] 次，避免无意义的死循环。
 */
data class IncompleteReplyAutoContinueConfig(
    val maxAutoContinues: Int = 2,
    val reminder: String = DEFAULT_REMINDER,
    /**
     * 模型正常 stop、没有调用工具，但只宣布了「下一步要做什么」（如「先查查浏览器叫什么名字～」）时
     * 注入的内部提醒：要求它直接调用工具动手，而不是只口头描述下一步。
     */
    val actionAnnouncementReminder: String = DEFAULT_ACTION_REMINDER,
    /** 是否把「只宣布下一步、没有真的调用工具」也当作未完成自动续跑；聊天模式可关闭。 */
    val autoContinueOnActionAnnouncement: Boolean = true,
) {
    companion object {
        const val DEFAULT_REMINDER =
            "Your last reply stopped mid-sentence or mid-structure (it ended with an unfinished signal such as a dangling colon/comma/ellipsis/connective, or an unclosed code block, formula, bracket or quote) and you did not call any tool, so the task is not actually done. " +
                "Continue it right now from where it stopped: if you need to operate the phone or look up information, call the appropriate tool directly; do not repeat what was already said and do not just describe the next step."

        const val DEFAULT_ACTION_REMINDER =
            "Your last reply only announced or described what you were about to do (a next step) but did not call any tool and did not give the user a final result. " +
                "If the task is not finished, call the appropriate tool right now to actually perform that step — do not just narrate it. " +
                "If the task is already complete, give the user a complete final answer that directly addresses their request."
    }
}

data class AgentLoopConfig(
    val model: Model = Model(),
    val reasoning: ThinkingLevel? = null,
    val apiKey: String? = null,
    val sessionId: String? = null,
    val maxTokens: Long? = null,
    val temperature: Double? = null,
    val headers: Map<String, String> = emptyMap(),
    val convertToLlm: suspend (List<AgentMessage>) -> List<LlmMessage> = { defaultConvertToLlm(it) },
    val transformContext: (suspend (List<AgentMessage>, AbortSignal?) -> List<AgentMessage>)? = null,
    val getApiKey: (suspend (provider: String) -> String?)? = null,
    val finishTurn: FinishTurn? = null,
    val prepareRequest: PrepareRequest? = null,
    val prepareNextTurn: PrepareNextTurn? = null,
    val getSteeringMessages: (suspend () -> List<AgentMessage>)? = null,
    val getFollowUpMessages: (suspend () -> List<AgentMessage>)? = null,
    val toolExecution: ToolExecutionMode = ToolExecutionMode.PARALLEL,
    val beforeToolCall: BeforeToolCallHook? = null,
    val afterToolCall: AfterToolCallHook? = null,
    /**
     * 模型点名了一个当前工具表里没有的工具时的兜底解析器（例如宿主把按需加载的隐藏工具
     * 当场激活）。返回非 null 时直接用返回的工具继续参数校验与审批，不再报 not found。
     */
    val resolveTool: (suspend (toolName: String) -> AgentTool?)? = null,
    val repeatToolBreaker: RepeatToolBreakerConfig? = null,
    /** 正常 stop 但回复停在冒号 / 省略号等半句话上时，自动注入内部提醒让模型继续（null 表示不启用）。 */
    val incompleteReplyAutoContinue: IncompleteReplyAutoContinueConfig? = null,
    /**
     * 持久目标（Goal，参考 pi-goal 的「durable goal + hidden continuation」思路独立实现）的续跑口子。
     *
     * Agent 本来要停下时（无工具调用、无排队消息、无显式续跑）调用一次：返回非空文本就把它作为一条
     * 隐藏的内部 UserMessage 接着跑下一轮；返回 null 表示不续跑（目标已完成 / 已暂停 / 超出预算）。
     * 轮次计数、预算与持久化都归宿主（回调实现方）管理，core 只提供这一处续跑点。
     */
    val goalContinuation: (suspend () -> String?)? = null,
)