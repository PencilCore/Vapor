// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.coroutines.cancellation.CancellationException

/**
 * Agent loop that works with AgentMessage throughout.
 * Transforms to LlmMessage[] only at the LLM call boundary.
 *
 * Kotlin port of `@earendil-works/pi-agent-core` `agent-loop.ts` (commit f19bfcc).
 */

/** Start an agent loop with new prompt messages. The prompts are added to the context and events are emitted for them. */
suspend fun runAgentLoop(
    prompts: List<AgentMessage>,
    context: AgentContext,
    config: AgentLoopConfig,
    emit: AgentEventSink,
    signal: AbortSignal? = null,
    streamFn: StreamFn,
): List<AgentMessage> {
    val initialMessages = declareToolChanges(context, prompts)
    val newMessages: MutableList<AgentMessage> = initialMessages.toMutableList()
    val currentContext = context.copy(messages = (context.messages + initialMessages).toMutableList())

    emit(AgentEvent.AgentStart)
    emit(AgentEvent.TurnStart)
    for (message in initialMessages) {
        emit(AgentEvent.MessageStart(message))
        emit(AgentEvent.MessageEnd(message))
    }

    runLoop(currentContext, newMessages, config, signal, emit, streamFn)
    return newMessages
}

/**
 * Continue an agent loop from the current context without adding a new message.
 * The last message must convert to a `user` or `toolResult` message.
 */
suspend fun runAgentLoopContinue(
    context: AgentContext,
    config: AgentLoopConfig,
    emit: AgentEventSink,
    signal: AbortSignal? = null,
    streamFn: StreamFn,
): List<AgentMessage> {
    if (context.messages.isEmpty()) {
        throw IllegalStateException("Cannot continue: no messages in context")
    }
    if (context.messages.last().role == "assistant") {
        throw IllegalStateException("Cannot continue from message role: assistant")
    }

    val newMessages: MutableList<AgentMessage> = mutableListOf()
    val currentContext = context.copy(messages = context.messages.toMutableList())

    emit(AgentEvent.AgentStart)
    emit(AgentEvent.TurnStart)

    runLoop(currentContext, newMessages, config, signal, emit, streamFn)
    return newMessages
}

/** Main loop logic shared by runAgentLoop and runAgentLoopContinue. */
private suspend fun runLoop(
    initialContext: AgentContext,
    newMessages: MutableList<AgentMessage>,
    initialConfig: AgentLoopConfig,
    signal: AbortSignal?,
    emit: AgentEventSink,
    streamFunction: StreamFn,
) {
    var currentContext = initialContext
    var config = initialConfig
    var lastCompletedTurn: PrepareNextTurnContext? = null
    var explicitContinuation = false
    // Check for steering messages at start (user may have typed while waiting)
    var pendingMessages: List<AgentMessage> = config.getSteeringMessages?.invoke() ?: emptyList()
    var repeatGuard = config.repeatToolBreaker?.takeIf { it.enabled }?.let(::RepeatToolCallGuard)
    var pendingGuardAnomaly: OutputAnomaly? = null
    var autoContinueCount = 0
    // 连续多少轮工具批次因「暂停前旧计划」被整批作废：用于识别接管-交还抖动，先等闸门稳定再发下一次请求。
    var consecutiveStaleBailouts = 0
    // 暂停闸门按会话隔离：只认领当前运行所属会话的暂停（用户接管虚拟屏只暂停该虚拟屏所属会话，其它会话照常跑）。
    val pauseScope = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId
        ?: RunPauseGate.DEFAULT_SCOPE
    // 最近一次模型请求发出时的暂停纪元（发出前已记录），用于判断请求期间本会话是否发生过暂停。
    var lastRequestPauseEpoch = RunPauseGate.pauseEpoch(pauseScope)

    // Outer loop: continues when queued follow-up messages arrive after agent would stop
    while (true) {
        var hasMoreToolCalls = true

        // Inner loop: process tool calls and steering messages
        while (hasMoreToolCalls || pendingMessages.isNotEmpty()) {
            // 虚拟屏接管等场景可暂停运行：在每轮模型请求前等待放行。
            RunPauseGate.awaitIfPaused(pauseScope, signal)
            var preparedMessages: List<AgentMessage> = emptyList()
            val completedTurn = lastCompletedTurn
            if (completedTurn != null) {
                val nextTurnSnapshot = config.prepareNextTurn?.invoke(completedTurn)
                if (nextTurnSnapshot != null) {
                    currentContext = nextTurnSnapshot.context ?: currentContext
                    preparedMessages = nextTurnSnapshot.messages ?: emptyList()
                    config = applyTurnUpdate(config, nextTurnSnapshot.model, nextTurnSnapshot.thinkingLevel)
                }
                // Preparation can be long-running (for example, compaction). Pick up steering
                // queued while it ran. Only poll again if the earlier poll returned nothing;
                // otherwise one-at-a-time mode would deliver two messages in this turn.
                if (pendingMessages.isEmpty()) {
                    pendingMessages = config.getSteeringMessages?.invoke() ?: emptyList()
                }
                emit(AgentEvent.TurnStart)
            }

            // Process prepared and queued messages before the next assistant response.
            for (message in declareToolChanges(currentContext, preparedMessages + pendingMessages)) {
                emit(AgentEvent.MessageStart(message))
                emit(AgentEvent.MessageEnd(message))
                currentContext.messages.add(message)
                newMessages.add(message)
            }
            pendingMessages = emptyList()

            val requestUpdate = config.prepareRequest?.invoke(
                PrepareRequestContext(
                    context = currentContext,
                    model = config.model,
                    thinkingLevel = config.reasoning ?: ThinkingLevel.OFF,
                ),
                signal,
            )
            if (requestUpdate != null) {
                currentContext = requestUpdate.context ?: currentContext
                config = applyTurnUpdate(config, requestUpdate.model, requestUpdate.thinkingLevel)
            }

            // Stream assistant response
            // 记下请求发出前的暂停纪元：请求期间若发生过暂停（用户接管/手动暂停），它给出的工具调用就是旧计划。
            lastRequestPauseEpoch = RunPauseGate.pauseEpoch(pauseScope)
            val requestPauseEpoch = lastRequestPauseEpoch
            val message = streamAssistantResponse(currentContext, config, signal, emit, streamFunction)
            newMessages.add(message)

            if (message.stopReason == StopReason.ERROR ||
                message.stopReason == StopReason.ABORTED ||
                message.stopReason == StopReason.OUTPUT_ANOMALY
            ) {
                lastCompletedTurn = AgentTurnContext(message, emptyList(), currentContext, newMessages.toList())
                config.finishTurn?.invoke(lastCompletedTurn, signal)
                emit(AgentEvent.TurnEnd(message, emptyList()))
                emit(AgentEvent.AgentEnd(newMessages.toList()))
                return
            }

            // Check for tool calls
            val toolCalls = message.content.filterIsInstance<ToolCallContent>()
            val wrapUpRound = repeatGuard?.forcedWrapUp == true

            val toolResults = mutableListOf<ToolResultMessage>()
            hasMoreToolCalls = false
            if (toolCalls.isNotEmpty()) {
                // A "length" stop means the output was cut off by the token limit, so
                // every tool call in the message may carry truncated arguments. Fail
                // them all instead of executing potentially borked calls.
                val executedToolBatch = when {
                    wrapUpRound -> failToolCallsFromRepeatBreaker(toolCalls, emit)
                    message.stopReason == StopReason.LENGTH -> failToolCallsFromTruncatedMessage(toolCalls, emit)
                    else -> executeToolCalls(currentContext, message, config, signal, emit, requestPauseEpoch, pauseScope)
                }
                toolResults.addAll(executedToolBatch.messages)
                hasMoreToolCalls = !executedToolBatch.terminate

                // 暂停期间/刚放行时旧计划作废后，若紧接着的一轮又整批作废（接管-交还反复抖动会把每轮请求后的计划都判成旧计划），
                // 先等暂停闸门安静下来再发下一次请求，避免模型原地「重新观察 → 又被拒」直到熔断。
                if (executedToolBatch.staleBailout) {
                    consecutiveStaleBailouts++
                    if (consecutiveStaleBailouts >= 2) {
                        RunPauseGate.awaitStable(pauseScope, signal)
                        consecutiveStaleBailouts = 0
                    }
                } else {
                    consecutiveStaleBailouts = 0
                }

                for (result in toolResults) {
                    currentContext.messages.add(result)
                    newMessages.add(result)
                }

                if (wrapUpRound) {
                    // 收尾轮：模型仍试图调用工具（已被拒绝），本轮结束后直接停止。
                    hasMoreToolCalls = false
                } else if (repeatGuard != null && message.stopReason != StopReason.LENGTH) {
                    val decision = repeatGuard.onBatch(
                        signature = toolBatchSignature(toolCalls, config.repeatToolBreaker),
                        observationDigest = toolResults.joinToString("|") { toolResultDigest(it) },
                    )
                    when (decision) {
                        is RepeatBreakerDecision.Warn -> injectInternalReminder(
                            text = decision.message,
                            currentContext = currentContext,
                            newMessages = newMessages,
                            emit = emit,
                        )
                        is RepeatBreakerDecision.ForceWrapUp -> {
                            pendingGuardAnomaly = OutputAnomaly(OutputAnomalyKind.REPEATED_TOOL_CALLS, decision.detail)
                            // 即使本批次里有终止型工具，也强制再走一轮纯文本收尾
                            hasMoreToolCalls = true
                            injectInternalReminder(
                                text = decision.wrapUpInstruction,
                                currentContext = currentContext,
                                newMessages = newMessages,
                                emit = emit,
                            )
                        }
                        RepeatBreakerDecision.None -> Unit
                    }
                }
            }

            lastCompletedTurn = AgentTurnContext(message, toolResults.toList(), currentContext, newMessages.toList())
            val decision = config.finishTurn?.invoke(lastCompletedTurn, signal)
            if (wrapUpRound) {
                pendingGuardAnomaly?.let { anomaly ->
                    emit(AgentEvent.OutputGuardTriggered(anomaly))
                    pendingGuardAnomaly = null
                }
            }
            emit(AgentEvent.TurnEnd(message, toolResults.toList()))

            // 模型正常 stop、没有调用任何工具，但正文停在「…继续：」「…如下：」这类半句话上，
            // 或者只宣布了「下一步要做什么」（如「先查查浏览器叫什么名字～」）却没真的调工具：
            // 自动注入一条内部提醒让它接着把下一步做完（不显示成聊天气泡），避免整轮就这样截断。
            // 连续续跑超过上限后放弃，由宿主收尾时决定是否给用户显示带「继续」的通知。
            val autoContinueConfig = config.incompleteReplyAutoContinue?.takeIf { policy ->
                !wrapUpRound &&
                    decision !is AgentTurnDecision.End &&
                    toolCalls.isEmpty() &&
                    message.stopReason == StopReason.STOP &&
                    autoContinueCount < policy.maxAutoContinues &&
                    (
                        IncompleteReplyDetector.looksUnfinished(message.textContent) ||
                            (policy.autoContinueOnActionAnnouncement && IncompleteReplyDetector.announcesAction(message.textContent))
                        )
            }
            if (autoContinueConfig != null) {
                autoContinueCount++
                hasMoreToolCalls = true
                // 两种未完成用不同提醒：半句话让它接着说；只说不做要明确要求它现在直接调用工具。
                val announcedAction = !IncompleteReplyDetector.looksUnfinished(message.textContent)
                injectInternalReminder(
                    text = if (announcedAction) autoContinueConfig.actionAnnouncementReminder else autoContinueConfig.reminder,
                    currentContext = currentContext,
                    newMessages = newMessages,
                    emit = emit,
                )
            }

            if (decision is AgentTurnDecision.End || wrapUpRound) {
                if (!wrapUpRound) {
                    pendingGuardAnomaly?.let { emit(AgentEvent.OutputGuardTriggered(it)) }
                }
                emit(AgentEvent.AgentEnd(newMessages.toList()))
                return
            }

            explicitContinuation = decision is AgentTurnDecision.Continue
            pendingMessages = config.getSteeringMessages?.invoke() ?: emptyList()
            if (hasMoreToolCalls || pendingMessages.isNotEmpty()) {
                explicitContinuation = false
            }
        }

        // 用户接管虚拟屏 / 手动暂停期间不要结束任务：本次运行所属会话被暂停时在这里挂起等待，而不是收尾退出。
        // 交还放行后带着「虚拟屏控制权变化」系统提示继续同一任务（先重新观察再操作），其它会话的暂停与本会话无关。
        val pausedDuringLastResponse = RunPauseGate.isPausedFor(pauseScope) ||
            RunPauseGate.pauseEpoch(pauseScope) != lastRequestPauseEpoch
        if (pausedDuringLastResponse) {
            RunPauseGate.awaitIfPaused(pauseScope, signal)
            explicitContinuation = false
            continue
        }

        // Agent would stop here. Check for follow-up messages.
        val followUpMessages = config.getFollowUpMessages?.invoke() ?: emptyList()
        if (followUpMessages.isNotEmpty()) {
            explicitContinuation = false
            pendingMessages = followUpMessages
            continue
        }

        // No natural request was selected, so fulfill the continuation decision with one context-only turn.
        if (explicitContinuation) {
            explicitContinuation = false
            continue
        }

        // 持久目标（Goal）续跑：没有新消息、也不是显式续跑，但宿主说目标还 active 时，
        // 注入一条隐藏的内部 UserMessage 接着推进（参考 pi-goal 的 hidden continuation 思路）。
        // 回调返回 null 表示不续跑（目标已完成 / 被暂停 / 超出自动续跑预算），循环正常结束。
        val goalReminder = config.goalContinuation?.invoke()
        if (goalReminder != null) {
            explicitContinuation = false
            pendingMessages = listOf(UserMessage.ofText(goalReminder))
            continue
        }

        break
    }

    emit(AgentEvent.AgentEnd(newMessages.toList()))
}

private fun applyTurnUpdate(
    config: AgentLoopConfig,
    model: Model?,
    thinkingLevel: ThinkingLevel?,
): AgentLoopConfig {
    if (model == null && thinkingLevel == null) return config
    return config.copy(
        model = model ?: config.model,
        reasoning = thinkingLevel ?: config.reasoning,
    )
}

// ---------------------------------------------------------------------------
// Tool loadout changes
// ---------------------------------------------------------------------------

private val NO_CHANGES = ToolStateChanges(emptyList(), emptyList())

/**
 * Declare tool loadout changes to the model.
 *
 * `context.tools` is what the runtime can execute; the transcript's system messages declare
 * what the model may call. Before each request the difference becomes `toolsAdded` and
 * `toolsRemoved` on a system message.
 */
internal fun declareToolChanges(context: AgentContext, pendingMessages: List<AgentMessage>): List<AgentMessage> {
    var systemIndex = -1
    for (i in pendingMessages.indices.reversed()) {
        if (pendingMessages[i] is SystemMessage) {
            systemIndex = i
            break
        }
    }
    val pending = if (systemIndex >= 0) pendingMessages[systemIndex] as SystemMessage else null
    val baseline: List<AgentMessage> = if (pending != null) {
        pendingMessages.mapIndexed { index, message ->
            if (index == systemIndex) withToolChanges(pending, NO_CHANGES) else message
        }
    } else {
        pendingMessages
    }
    val currentTools = getCurrentTools(context.messages + baseline)
    val wantedTools = (context.tools ?: emptyList()).map { toToolDeclaration(it) }
    val changes = getToolStateChanges(currentTools, wantedTools)
    val unchanged = changes.toolsAdded.isEmpty() && changes.toolsRemoved.isEmpty()

    if (pending != null) {
        // Keep the caller's message object when it already declares no tool changes.
        if (unchanged && pending.toolsAdded.isNullOrEmpty() && pending.toolsRemoved.isNullOrEmpty()) {
            return pendingMessages
        }
        return baseline.mapIndexed { index, message ->
            if (index == systemIndex) withToolChanges(pending, changes) else message
        }
    }
    if (unchanged) return pendingMessages
    val update = withToolChanges(SystemMessage(content = "", timestamp = System.currentTimeMillis()), changes)
    val insertIndex = pendingMessages.indexOfFirst { it !is SystemMessage }
    val index = if (insertIndex == -1) pendingMessages.size else insertIndex
    return buildList {
        addAll(pendingMessages.subList(0, index))
        add(update)
        addAll(pendingMessages.subList(index, pendingMessages.size))
    }
}

/** Copy a system message with its tool fields replaced by `changes`; empty lists omit the field. */
private fun withToolChanges(message: SystemMessage, changes: ToolStateChanges): SystemMessage = message.copy(
    toolsAdded = changes.toolsAdded.takeIf { it.isNotEmpty() },
    toolsRemoved = changes.toolsRemoved.takeIf { it.isNotEmpty() },
)

// ---------------------------------------------------------------------------
// Streaming assistant response
// ---------------------------------------------------------------------------

/**
 * Stream an assistant response from the LLM.
 * This is where AgentMessage[] gets transformed to LlmMessage[] for the LLM.
 */
private suspend fun streamAssistantResponse(
    context: AgentContext,
    config: AgentLoopConfig,
    signal: AbortSignal?,
    emit: AgentEventSink,
    streamFunction: StreamFn,
): AssistantMessage {
    // Apply context transform if configured (AgentMessage[] -> AgentMessage[])
    var messages: List<AgentMessage> = context.messages
    config.transformContext?.let { transform ->
        messages = transform(messages, signal)
    }

    // Convert to LLM-compatible messages (AgentMessage[] -> LlmMessage[])
    val llmMessages = config.convertToLlm(messages)

    val llmContext = normalizeContext(llmMessages)

    // Resolve API key (important for expiring tokens)
    val resolvedApiKey = config.getApiKey?.invoke(config.model.provider) ?: config.apiKey

    val response = streamFunction.stream(
        config.model,
        llmContext,
        StreamOptions(
            apiKey = resolvedApiKey,
            reasoning = config.reasoning,
            sessionId = config.sessionId,
            maxTokens = config.maxTokens,
            temperature = config.temperature,
            signal = signal,
            headers = config.headers,
        ),
    )

    var partialMessage: AssistantMessage? = null
    var addedPartial = false
    var finalMessage: AssistantMessage? = null

    response.collect { event ->
        when (event) {
            is AssistantMessageEvent.Start -> {
                partialMessage = event.partial
                if (addedPartial) {
                    // 模型请求中途失败后自动重试：同一条响应从头重来，用新的 partial 替换上一次未完成的那条，
                    // 避免上下文里同时留下两份半截的助手消息。
                    context.messages[context.messages.lastIndex] = event.partial
                } else {
                    context.messages.add(event.partial)
                    addedPartial = true
                }
                emit(AgentEvent.MessageStart(event.partial))
            }

            is AssistantMessageEvent.TextStart,
            is AssistantMessageEvent.TextDelta,
            is AssistantMessageEvent.TextEnd,
            is AssistantMessageEvent.ThinkingStart,
            is AssistantMessageEvent.ThinkingDelta,
            is AssistantMessageEvent.ThinkingEnd,
            is AssistantMessageEvent.ToolCallStart,
            is AssistantMessageEvent.ToolCallDelta,
            is AssistantMessageEvent.ToolCallEnd,
            is AssistantMessageEvent.ImageDelta,
            -> {
                val partial = event.partial ?: return@collect
                if (partialMessage != null) {
                    partialMessage = partial
                    context.messages[context.messages.lastIndex] = partial
                    emit(AgentEvent.MessageUpdate(partial, event))
                }
            }

            is AssistantMessageEvent.Done -> {
                val fm = event.message
                if (addedPartial) {
                    context.messages[context.messages.lastIndex] = fm
                } else {
                    context.messages.add(fm)
                    emit(AgentEvent.MessageStart(fm))
                }
                emit(AgentEvent.MessageEnd(fm))
                finalMessage = fm
            }

            is AssistantMessageEvent.Error -> {
                val fm = event.error
                if (addedPartial) {
                    context.messages[context.messages.lastIndex] = fm
                } else {
                    context.messages.add(fm)
                    emit(AgentEvent.MessageStart(fm))
                }
                emit(AgentEvent.MessageEnd(fm))
                finalMessage = fm
            }
        }
    }

    return finalMessage ?: error("Stream ended without a done/error event")
}

// ---------------------------------------------------------------------------
// Tool execution
// ---------------------------------------------------------------------------

private data class ExecutedToolCallBatch(
    val messages: List<ToolResultMessage>,
    val terminate: Boolean,
    /** 本批里有会改状态的调用因「暂停前旧计划」被作废（未执行，回填了 stale 错误）。 */
    val staleBailout: Boolean = false,
)

private suspend fun injectInternalReminder(
    text: String,
    currentContext: AgentContext,
    newMessages: MutableList<AgentMessage>,
    emit: AgentEventSink,
) {
    val reminder = UserMessage.ofText(text)
    for (message in declareToolChanges(currentContext, listOf(reminder))) {
        emit(AgentEvent.MessageStart(message))
        emit(AgentEvent.MessageEnd(message))
        currentContext.messages.add(message)
        newMessages.add(message)
    }
}

/** 收尾轮中模型无视提醒仍调用工具：全部拒绝执行并回填错误结果，避免工具被重复触发。 */
private suspend fun failToolCallsFromRepeatBreaker(
    toolCalls: List<ToolCallContent>,
    emit: AgentEventSink,
): ExecutedToolCallBatch {
    val messages = mutableListOf<ToolResultMessage>()
    for (toolCall in toolCalls) {
        emit(
            AgentEvent.ToolExecutionStart(
                toolCallId = toolCall.id,
                toolName = toolCall.name,
                args = toolCall.arguments,
            ),
        )
        val finalized = AgentToolCallOutcome(
            toolCall = toolCall,
            result = createErrorToolResult(
                "Tool call \"${toolCall.name}\" was not executed: the tool-call loop breaker stopped this turn. " +
                    "Reply to the user with a text summary instead.",
            ),
            isError = true,
        )
        emitToolExecutionEnd(finalized, emit)
        val toolResultMessage = createToolResultMessage(finalized)
        emitToolResultMessage(toolResultMessage, emit)
        messages.add(toolResultMessage)
    }
    return ExecutedToolCallBatch(messages, terminate = true)
}

/**
 * Fail all tool calls from an assistant message that was truncated by the
 * output token limit. None of them are safe to execute.
 */
private suspend fun failToolCallsFromTruncatedMessage(
    toolCalls: List<ToolCallContent>,
    emit: AgentEventSink,
): ExecutedToolCallBatch {
    val messages = mutableListOf<ToolResultMessage>()
    for (toolCall in toolCalls) {
        emit(
            AgentEvent.ToolExecutionStart(
                toolCallId = toolCall.id,
                toolName = toolCall.name,
                args = toolCall.arguments,
            ),
        )
        val finalized = AgentToolCallOutcome(
            toolCall = toolCall,
            result = createErrorToolResult(
                "Tool call \"${toolCall.name}\" was not executed: the response hit the output token limit, " +
                    "so its arguments may be truncated. Re-issue the tool call with complete arguments.",
            ),
            isError = true,
        )
        emitToolExecutionEnd(finalized, emit)
        val toolResultMessage = createToolResultMessage(finalized)
        emitToolResultMessage(toolResultMessage, emit)
        messages.add(toolResultMessage)
    }
    return ExecutedToolCallBatch(messages, terminate = false)
}

/** Execute tool calls from an assistant message. */
private suspend fun executeToolCalls(
    currentContext: AgentContext,
    assistantMessage: AssistantMessage,
    config: AgentLoopConfig,
    signal: AbortSignal?,
    emit: AgentEventSink,
    requestPauseEpoch: Long,
    pauseScope: String,
): ExecutedToolCallBatch {
    val toolCalls = assistantMessage.content.filterIsInstance<ToolCallContent>()
    // 只读观察类调用（display 的 ui / screenshot / list 等）不改变任何状态：不参与暂停作废判断，照常放行。
    // 否则「让模型重新观察」的提示会再被 stale 拒掉，模型只能原样重试直到触发熔断。
    val exemptions = toolCalls.map { isPauseStaleExempt(currentContext, it) }
    // 接管/手动暂停时不要继续执行会改状态的工具（尤其虚拟屏点击 / 滑动），等放行后再处理。
    // 若从发出这次模型请求到现在发生过暂停（哪怕已经放行），这批调用就是暂停前的旧计划：
    // 暂停期间画面/状态可能已被用户改动，不能照旧执行——回填「未执行」错误，让模型重新观察后再决定。
    var staleAfterPause = false
    if (exemptions.any { !it }) {
        val waited = RunPauseGate.awaitIfPaused(pauseScope, signal)
        staleAfterPause = waited || RunPauseGate.pauseEpoch(pauseScope) != requestPauseEpoch
    }
    val hasSequentialToolCall = toolCalls.any { tc ->
        currentContext.tools?.find { it.name == tc.name }?.executionMode == ToolExecutionMode.SEQUENTIAL
    }
    // SEQUENTIAL 工具的整批调用默认按声明顺序逐条串行；但同一个工具的多次调用若都声明为互相独立
    // （例如模型同一轮并发搜索多个关键词、每次搜索各开一个标签），则改为并发执行并挂上 IndependentToolBatch 标记。
    val independentBatch = hasSequentialToolCall &&
        config.toolExecution != ToolExecutionMode.SEQUENTIAL &&
        isIndependentToolBatch(currentContext, toolCalls)
    return if (config.toolExecution == ToolExecutionMode.SEQUENTIAL || (hasSequentialToolCall && !independentBatch)) {
        executeToolCallsSequential(
            currentContext = currentContext,
            assistantMessage = assistantMessage,
            toolCalls = toolCalls,
            config = config,
            signal = signal,
            emit = emit,
            requestPauseEpoch = requestPauseEpoch,
            pauseScope = pauseScope,
            initialStaleAfterPause = staleAfterPause,
            exemptions = exemptions,
        )
    } else {
        executeToolCallsParallel(
            currentContext = currentContext,
            assistantMessage = assistantMessage,
            toolCalls = toolCalls,
            config = config,
            signal = signal,
            emit = emit,
            requestPauseEpoch = requestPauseEpoch,
            pauseScope = pauseScope,
            initialStaleAfterPause = staleAfterPause,
            exemptions = exemptions,
            independentBatch = independentBatch,
        )
    }
}

/**
 * 这一批调用是否互为独立：至少两条、全部来自同一个声明了 [AgentTool.independentBatch] 的 SEQUENTIAL 工具，
 * 且每一条的参数都满足判定。整批满足才允许并发，避免把有先后依赖的动作（如点击后快照）打乱。
 */
private fun isIndependentToolBatch(currentContext: AgentContext, toolCalls: List<ToolCallContent>): Boolean {
    if (toolCalls.size < 2) return false
    val firstName = toolCalls.first().name
    val tool = currentContext.tools?.find { it.name == firstName } ?: return false
    if (tool.executionMode != ToolExecutionMode.SEQUENTIAL) return false
    val predicate = tool.independentBatch ?: return false
    return toolCalls.all { tc ->
        tc.name == firstName && try {
            predicate(tc.arguments)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
    }
}

/** 这次工具调用是否属于「只读观察」：暂停期间 / 放行后也允许执行，不按暂停前旧计划作废。 */
private fun isPauseStaleExempt(currentContext: AgentContext, toolCall: ToolCallContent): Boolean {
    val tool = currentContext.tools?.find { it.name == toolCall.name } ?: return false
    val predicate = tool.pauseStaleExempt ?: return false
    return try {
        predicate(toolCall.arguments)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        false
    }
}

/** 暂停（用户接管虚拟屏 / 手动暂停）期间旧计划作废：告诉模型这一步没执行，先重新观察。 */
private fun staleAfterPauseMessage(toolName: String): String =
    "Tool call \"$toolName\" was not executed: the run was paused by the user (virtual-screen takeover or manual pause) " +
        "after this call was planned, so it is stale. The screen/state may have changed while you were paused; " +
        "re-observe the current state (for the virtual display use display(action=\"ui\") or display(action=\"screenshot\")) " +
        "and decide again before acting."

private suspend fun executeToolCallsSequential(
    currentContext: AgentContext,
    assistantMessage: AssistantMessage,
    toolCalls: List<ToolCallContent>,
    config: AgentLoopConfig,
    signal: AbortSignal?,
    emit: AgentEventSink,
    requestPauseEpoch: Long,
    pauseScope: String,
    initialStaleAfterPause: Boolean,
    exemptions: List<Boolean>,
): ExecutedToolCallBatch {
    val finalizedCalls = mutableListOf<AgentToolCallOutcome>()
    val messages = mutableListOf<ToolResultMessage>()
    var staleAfterPause = initialStaleAfterPause
    var staleBailout = false

    for ((index, toolCall) in toolCalls.withIndex()) {
        val exempt = exemptions.getOrElse(index) { false }
        // 用户接管虚拟屏 / 手动暂停时，一批工具调用中途也停在下一个会改状态的动作之前，不再继续点击或滑动。
        // 暂停（哪怕已放行）之后，这一批剩下的调用都是旧计划：不执行，回填「未执行」让模型重新观察。
        // 只读观察类调用（exempt：读界面树 / 截图 / 列表）例外：照常放行执行，保证模型随时能拿到最新界面。
        if (!exempt) {
            if (RunPauseGate.awaitIfPaused(pauseScope, signal)) staleAfterPause = true
            if (RunPauseGate.pauseEpoch(pauseScope) != requestPauseEpoch) staleAfterPause = true
        }
        emit(
            AgentEvent.ToolExecutionStart(
                toolCallId = toolCall.id,
                toolName = toolCall.name,
                args = toolCall.arguments,
            ),
        )

        if (!exempt && staleAfterPause) {
            staleBailout = true
            val finalized = AgentToolCallOutcome(
                toolCall = toolCall,
                result = createErrorToolResult(staleAfterPauseMessage(toolCall.name)),
                isError = true,
            )
            emitToolExecutionEnd(finalized, emit)
            val toolResultMessage = createToolResultMessage(finalized)
            emitToolResultMessage(toolResultMessage, emit)
            finalizedCalls.add(finalized)
            messages.add(toolResultMessage)
            continue
        }

        val preparation = prepareToolCall(currentContext, assistantMessage, toolCall, config, signal)
        val finalized: AgentToolCallOutcome = when (preparation) {
            is PreparedOrImmediate.Immediate -> AgentToolCallOutcome(
                toolCall = toolCall,
                result = preparation.result,
                isError = preparation.isError,
            )
            is PreparedOrImmediate.Prepared -> {
                val executed = executePreparedToolCall(preparation, signal, emitToolExecutionUpdate(toolCall, emit))
                finalizeExecutedToolCall(currentContext, assistantMessage, preparation, executed, config, signal)
            }
        }

        emitToolExecutionEnd(finalized, emit)
        val toolResultMessage = createToolResultMessage(finalized)
        emitToolResultMessage(toolResultMessage, emit)
        finalizedCalls.add(finalized)
        messages.add(toolResultMessage)
    }

    return ExecutedToolCallBatch(
        messages = messages,
        terminate = shouldTerminateToolBatch(finalizedCalls),
        staleBailout = staleBailout,
    )
}

private suspend fun executeToolCallsParallel(
    currentContext: AgentContext,
    assistantMessage: AssistantMessage,
    toolCalls: List<ToolCallContent>,
    config: AgentLoopConfig,
    signal: AbortSignal?,
    emit: AgentEventSink,
    requestPauseEpoch: Long,
    pauseScope: String,
    initialStaleAfterPause: Boolean,
    exemptions: List<Boolean>,
    independentBatch: Boolean = false,
): ExecutedToolCallBatch {
    val entries = mutableListOf<suspend () -> AgentToolCallOutcome>()
    val staleRejected = BooleanArray(toolCalls.size)
    // 独立并发批：把批信息放进协程上下文，工具据此给每次调用分配独立资源（如并发搜索各开一个标签并行加载）。
    val batchContext = if (independentBatch) IndependentToolBatch(toolCalls.size) else null

    for ((index, toolCall) in toolCalls.withIndex()) {
        val exempt = exemptions.getOrElse(index) { false }
        emit(
            AgentEvent.ToolExecutionStart(
                toolCallId = toolCall.id,
                toolName = toolCall.name,
                args = toolCall.arguments,
            ),
        )

        val preparation = prepareToolCall(currentContext, assistantMessage, toolCall, config, signal)
        if (preparation is PreparedOrImmediate.Immediate) {
            val finalized = AgentToolCallOutcome(
                toolCall = toolCall,
                result = preparation.result,
                isError = preparation.isError,
            )
            emitToolExecutionEnd(finalized, emit)
            entries.add { finalized }
            continue
        }
        val prepared = preparation as PreparedOrImmediate.Prepared
        val runEntry: suspend () -> AgentToolCallOutcome = {
            // 暂停中的会改状态调用在放行前不真正执行（被 abort 时按原有中止路径收尾）；只读观察类调用不受暂停影响。
            val waited = if (!exempt && signal?.isAborted != true) {
                runCatching { RunPauseGate.awaitIfPaused(pauseScope, signal) }.getOrDefault(false)
            } else {
                false
            }
            // 等待过放行、或请求发出后发生过暂停：调用已过期，不执行，回填「未执行」。
            val staleAfterPause = !exempt &&
                (initialStaleAfterPause || waited || RunPauseGate.pauseEpoch(pauseScope) != requestPauseEpoch)
            if (signal?.isAborted == true) {
                val finalized = AgentToolCallOutcome(
                    toolCall = toolCall,
                    result = createErrorToolResult("Operation aborted"),
                    isError = true,
                )
                emitToolExecutionEnd(finalized, emit)
                finalized
            } else if (staleAfterPause) {
                staleRejected[index] = true
                val finalized = AgentToolCallOutcome(
                    toolCall = toolCall,
                    result = createErrorToolResult(staleAfterPauseMessage(toolCall.name)),
                    isError = true,
                )
                emitToolExecutionEnd(finalized, emit)
                finalized
            } else {
                val executed = executePreparedToolCall(prepared, signal, emitToolExecutionUpdate(toolCall, emit))
                val finalized = finalizeExecutedToolCall(
                    currentContext,
                    assistantMessage,
                    prepared,
                    executed,
                    config,
                    signal,
                )
                emitToolExecutionEnd(finalized, emit)
                finalized
            }
        }
        entries.add {
            if (batchContext != null) withContext(batchContext) { runEntry() } else runEntry()
        }
    }

    val orderedFinalizedCalls = coroutineScope {
        entries.map { entry -> async { entry() } }.awaitAll()
    }

    val messages = mutableListOf<ToolResultMessage>()
    for (finalized in orderedFinalizedCalls) {
        val toolResultMessage = createToolResultMessage(finalized)
        emitToolResultMessage(toolResultMessage, emit)
        messages.add(toolResultMessage)
    }

    return ExecutedToolCallBatch(
        messages = messages,
        terminate = shouldTerminateToolBatch(orderedFinalizedCalls),
        staleBailout = staleRejected.any { it },
    )
}

private sealed interface PreparedOrImmediate {
    data class Prepared(
        val toolCall: ToolCallContent,
        val tool: AgentTool,
        val args: JsonElement,
    ) : PreparedOrImmediate

    data class Immediate(
        val result: AgentToolResult<*>,
        val isError: Boolean,
    ) : PreparedOrImmediate
}

private data class ExecutedToolCallOutcome(
    val result: AgentToolResult<*>,
    val isError: Boolean,
    val durationMs: Long,
)

private fun shouldTerminateToolBatch(finalizedCalls: List<AgentToolCallOutcome>): Boolean =
    finalizedCalls.isNotEmpty() && finalizedCalls.all { it.result.terminate }

private fun prepareToolCallArguments(tool: AgentTool, toolCall: ToolCallContent): ToolCallContent {
    val prepare = tool.prepareArguments ?: return toolCall
    val prepared = prepare(toolCall.arguments)
    return toolCall.copy(arguments = prepared)
}

private suspend fun prepareToolCall(
    currentContext: AgentContext,
    assistantMessage: AssistantMessage,
    toolCall: ToolCallContent,
    config: AgentLoopConfig,
    signal: AbortSignal?,
    tools: List<AgentTool>? = currentContext.tools,
): PreparedOrImmediate {
    // Once aborted, skip preparation and the hooks; callers still record this result.
    if (signal?.isAborted == true) {
        return PreparedOrImmediate.Immediate(createErrorToolResult("Operation aborted"), true)
    }
    // 当前工具表里没有时先问宿主的按需解析器（例如把按需加载的隐藏工具当场激活），
    // 解析不到才按不存在的工具名返回纠错提示，避免模型每次调用都先吃一次 not found。
    val declaredTool = tools?.find { it.name == toolCall.name }
    val tool = declaredTool
        ?: resolveOnDemandTool(config, toolCall.name)
        ?: return PreparedOrImmediate.Immediate(
            createErrorToolResult(toolNotFoundMessage(toolCall.name, tools)),
            true,
        )

    try {
        val preparedToolCall = prepareToolCallArguments(tool, toolCall)
        val validatedArgs = if (tool.validateArguments) {
            ToolArgumentValidator.validateToolArguments(tool, preparedToolCall)
        } else {
            preparedToolCall.arguments
        }
        if (config.beforeToolCall != null) {
            val beforeResult = config.beforeToolCall.invoke(
                BeforeToolCallContext(
                    assistantMessage = assistantMessage,
                    toolCall = toolCall,
                    args = validatedArgs,
                    context = currentContext,
                ),
                signal,
            )
            if (signal?.isAborted == true) {
                return PreparedOrImmediate.Immediate(createErrorToolResult("Operation aborted"), true)
            }
            if (beforeResult?.block == true) {
                val result = createErrorToolResult(beforeResult.reason ?: "Tool execution was blocked").asAnyResult()
                val finalized = if (beforeResult.terminate) result.copy(terminate = true) else result
                return PreparedOrImmediate.Immediate(finalized, true)
            }
        }
        return PreparedOrImmediate.Prepared(toolCall, tool, validatedArgs)
    } catch (e: AgentAbortException) {
        return PreparedOrImmediate.Immediate(createErrorToolResult("Operation aborted"), true)
    } catch (e: CancellationException) {
        throw e
    } catch (error: Throwable) {
        val message = error.message ?: error.toString()
        // 模型直接点名调用尚未下发的按需工具时，它没看过这个工具的 JSON Schema，参数名很容易靠猜。
        // 校验失败时除了报错，再附上完整参数说明（工具此时已被激活，下一轮请求就有完整 schema）。
        val text = if (declaredTool == null) message + "\n\n" + undeclaredToolHint(tool) else message
        return PreparedOrImmediate.Immediate(createErrorToolResult(text), true)
    }
}

/**
 * 按需工具第一次被直接点名调用却没通过参数校验时返回给模型的完整参数说明：
 * 每个参数的类型、是否必填、描述与可选值，以及一行签名，模型照着重试即可。
 */
internal fun undeclaredToolHint(tool: AgentTool): String {
    val properties = tool.parameters["properties"] as? JsonObject
    val required = (tool.parameters["required"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        ?.toSet()
        .orEmpty()
    return buildString {
        append("Tool \"").append(tool.name).append("\" is loaded on demand: it was not in your visible tool list yet, so it is now activated and its full schema will be attached to the next request.\n")
        append("Call ").append(tool.name).append(" again using these exact parameter names:\n")
        if (properties == null || properties.isEmpty()) {
            append("- (no parameters; call it with {})\n")
        } else {
            for ((key, raw) in properties) {
                val schema = raw as? JsonObject ?: JsonObject(emptyMap())
                val meta = listOfNotNull(schemaTypeLabel(schema), if (key in required) "required" else "optional").joinToString(", ")
                append("- ").append(key).append(" (").append(meta).append(")")
                (schema["description"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { append(": ").append(it) }
                (schema["enum"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let { values ->
                    append(" [one of: ").append(values.joinToString(" | ") { v -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }).append("]")
                }
                append('\n')
            }
        }
        if (required.isNotEmpty()) append("Required: ").append(required.joinToString(", ")).append('\n')
        append("Expected signature: ").append(toolSignature(tool.name, tool.parameters))
    }
}

private fun schemaTypeLabel(schema: JsonObject): String? {
    val type = schema["type"] ?: return null
    return when (type) {
        is JsonPrimitive -> type.contentOrNull
        is JsonArray -> type.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("|").takeIf { it.isNotEmpty() }
        else -> null
    }
}

private suspend fun resolveOnDemandTool(config: AgentLoopConfig, name: String): AgentTool? {
    val resolver = config.resolveTool ?: return null
    return try {
        resolver(name)
    } catch (e: CancellationException) {
        throw e
    } catch (e: AgentAbortException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}

private fun emitToolExecutionUpdate(toolCall: ToolCallContent, emit: AgentEventSink): ToolUpdateCallback =
    { partialResult ->
        emit(
            AgentEvent.ToolExecutionUpdate(
                toolCallId = toolCall.id,
                toolName = toolCall.name,
                args = toolCall.arguments,
                partialResult = partialResult,
            ),
        )
    }

/** Options for [runToolCall]. */
data class RunToolCallOptions(
    val tools: List<AgentTool>,
    val assistantMessage: AssistantMessage,
    val context: AgentContext,
    val signal: AbortSignal? = null,
    val onUpdate: ToolUpdateCallback? = null,
    val beforeToolCall: BeforeToolCallHook? = null,
    val afterToolCall: AfterToolCallHook? = null,
)

/**
 * Run one tool call through the same steps as a model-issued call: argument preparation,
 * schema validation, `beforeToolCall`, execution, and `afterToolCall`.
 *
 * Never throws for tool failures: aborted signals, unknown tools, validation errors,
 * blocked calls, and thrown errors come back as `isError = true`.
 */
suspend fun runToolCall(toolCall: ToolCallContent, options: RunToolCallOptions): AgentToolCallOutcome {
    val hooksConfig = AgentLoopConfig(
        beforeToolCall = options.beforeToolCall,
        afterToolCall = options.afterToolCall,
    )
    val preparation = prepareToolCall(
        currentContext = options.context,
        assistantMessage = options.assistantMessage,
        toolCall = toolCall,
        config = hooksConfig,
        signal = options.signal,
        tools = options.tools,
    )
    if (preparation is PreparedOrImmediate.Immediate) {
        return AgentToolCallOutcome(toolCall, preparation.result, preparation.isError)
    }
    val prepared = preparation as PreparedOrImmediate.Prepared
    val executed = executePreparedToolCall(prepared, options.signal, options.onUpdate ?: {})
    return finalizeExecutedToolCall(
        options.context,
        options.assistantMessage,
        prepared,
        executed,
        hooksConfig,
        options.signal,
    )
}

private suspend fun executePreparedToolCall(
    prepared: PreparedOrImmediate.Prepared,
    signal: AbortSignal?,
    onUpdate: ToolUpdateCallback,
): ExecutedToolCallOutcome {
    val startedAt = System.nanoTime()
    fun elapsedMs(): Long = (System.nanoTime() - startedAt) / 1_000_000

    try {
        val result = prepared.tool.execute(
            prepared.toolCall.id,
            prepared.args,
            signal,
            onUpdate,
        )
        return ExecutedToolCallOutcome(
            result = result,
            isError = result.isError,
            durationMs = elapsedMs(),
        )
    } catch (e: AgentAbortException) {
        return ExecutedToolCallOutcome(createErrorToolResult(e.message ?: "Operation aborted"), true, elapsedMs())
    } catch (e: CancellationException) {
        throw e
    } catch (error: Throwable) {
        return ExecutedToolCallOutcome(createErrorToolResult(error.message ?: error.toString()), true, elapsedMs())
    }
}

private suspend fun finalizeExecutedToolCall(
    currentContext: AgentContext,
    assistantMessage: AssistantMessage,
    prepared: PreparedOrImmediate.Prepared,
    executed: ExecutedToolCallOutcome,
    config: AgentLoopConfig,
    signal: AbortSignal?,
): AgentToolCallOutcome {
    var result = executed.result.asAnyResult()
    var isError = executed.isError

    if (config.afterToolCall != null) {
        try {
            val afterResult = config.afterToolCall.invoke(
                AfterToolCallContext(
                    assistantMessage = assistantMessage,
                    toolCall = prepared.toolCall,
                    args = prepared.args,
                    result = result,
                    isError = isError,
                    context = currentContext,
                ),
                signal,
            )
            if (afterResult != null) {
                // Structured content not replaced along with the content may no longer match it.
                val structuredContent: JsonElement? =
                    afterResult.structuredContent ?: if (afterResult.content != null) null else result.structuredContent
                result = result.copy(
                    content = afterResult.content ?: result.content,
                    details = afterResult.details ?: result.details,
                    usage = afterResult.usage ?: result.usage,
                    terminate = afterResult.terminate ?: result.terminate,
                    structuredContent = structuredContent,
                )
                isError = afterResult.isError ?: isError
            }
        } catch (e: AgentAbortException) {
            result = createErrorToolResult(e.message ?: "Operation aborted").asAnyResult()
            isError = true
        } catch (e: CancellationException) {
            throw e
        } catch (error: Throwable) {
            result = createErrorToolResult(error.message ?: error.toString()).asAnyResult()
            isError = true
        }
    }

    return AgentToolCallOutcome(
        toolCall = prepared.toolCall,
        result = result,
        isError = isError,
        durationMs = executed.durationMs,
    )
}

/**
 * 模型调用了当前工具表里不存在的工具名时返回的纠错信息。
 *
 * 只说 "not found" 模型往往会原样再试一次同一个名字，或者反复调其它也不存在的名字。
 * 这里给出：最接近的可用工具（按名字片段重合度排序）、按需工具的激活方式，以及明确的止损指令，
 * 让模型下一轮能立刻改用正确工具或如实告知用户，而不是空转。
 */
internal fun toolNotFoundMessage(name: String, tools: List<AgentTool>?): String {
    val available = tools.orEmpty().map { it.name }.distinct()
    val wanted = name.trim().lowercase()
    val tokens = wanted.split('_', '-', '.', ' ').filter { it.length >= 2 && it !in GENERIC_TOOL_TOKENS }.toSet()
    val related = available
        .mapNotNull { candidate ->
            val lower = candidate.lowercase()
            if (lower == wanted) return@mapNotNull null
            var score = 0
            if (tokens.isNotEmpty()) {
                val candTokens = lower.split('_', '-', '.').toSet()
                score += tokens.intersect(candTokens).size * 3
            }
            if (tokens.any { it.length >= 3 && lower.contains(it) }) score += 2
            if (lower.contains(wanted) || wanted.contains(lower)) score += 4
            if (score > 0) candidate to score else null
        }
        .sortedByDescending { it.second }
        .map { it.first }
        .take(6)
    return buildString {
        append("Tool ").append(name).append(" not found (no such tool in the current tool list)")
        if (related.isNotEmpty()) {
            append(". Did you mean: ").append(related.joinToString(", ")).append(" (choose from these; pass arguments per the tool's schema)")
        }
        append(". Do not call `").append(name).append("` again, and do not guess other tool names: ")
        append("pick the right name from the available tools above and call it directly (on-demand tools are loaded and executed automatically the first time they are called); ")
        append("if unsure of the name, call tool_search with a keyword; once activated, the tool can be called from the next model step; ")
        append("if tool_search cannot find it either, this device does not have that capability — finish with the existing tools or tell the user plainly that the capability is missing.")
    }
}

private val GENERIC_TOOL_TOKENS = setOf("to", "in", "on", "of", "the", "and", "a", "an", "for", "with")

private fun createErrorToolResult(message: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(message)), details = null)

@Suppress("UNCHECKED_CAST")
private fun AgentToolResult<*>.asAnyResult(): AgentToolResult<Any?> = this as AgentToolResult<Any?>

private suspend fun emitToolExecutionEnd(finalized: AgentToolCallOutcome, emit: AgentEventSink) {
    emit(
        AgentEvent.ToolExecutionEnd(
            toolCallId = finalized.toolCall.id,
            toolName = finalized.toolCall.name,
            result = finalized.result,
            isError = finalized.isError,
            durationMs = finalized.durationMs,
        ),
    )
}

private fun createToolResultMessage(finalized: AgentToolCallOutcome): ToolResultMessage = ToolResultMessage(
    toolCallId = finalized.toolCall.id,
    toolName = finalized.toolCall.name,
    content = finalized.result.content,
    details = finalized.result.details as? JsonElement,
    structuredContent = finalized.result.structuredContent,
    usage = finalized.result.usage,
    isError = finalized.isError,
    timestamp = System.currentTimeMillis(),
    durationMs = finalized.durationMs,
)

private suspend fun emitToolResultMessage(toolResultMessage: ToolResultMessage, emit: AgentEventSink) {
    emit(AgentEvent.MessageStart(toolResultMessage))
    emit(AgentEvent.MessageEnd(toolResultMessage))
}