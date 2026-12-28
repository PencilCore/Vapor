// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** Public agent state (port of pi-agent-core `AgentState`). */
class AgentState internal constructor(
    model: Model,
    thinkingLevel: ThinkingLevel,
    tools: List<AgentTool>,
    messages: List<AgentMessage>,
) {
    var model: Model = model
    var thinkingLevel: ThinkingLevel = thinkingLevel

    private var _tools: List<AgentTool> = tools.toList()
    private var _messages: List<AgentMessage> = messages.toList()

    var isStreaming: Boolean = false
        internal set

    /** Partial assistant message for the current streamed response, if any. */
    var streamingMessage: AgentMessage? = null
        internal set

    /** Tool call ids currently executing. */
    var pendingToolCalls: Set<String> = emptySet()
        internal set

    /** Error message from the most recent failed or aborted assistant turn, if any. */
    var errorMessage: String? = null
        internal set

    /** Current system prompt, replayed from the transcript's system messages. */
    val systemPrompt: String
        get() = getCurrentSystemPrompt(_messages)

    /** Executable tools. Assigning copies the top-level list. */
    var tools: List<AgentTool>
        get() = _tools
        set(value) {
            _tools = value.toList()
        }

    /** Conversation transcript. Assigning copies the top-level list. */
    var messages: List<AgentMessage>
        get() = _messages
        set(value) {
            _messages = value.toList()
        }

    internal fun appendMessage(message: AgentMessage) {
        _messages = _messages + message
    }
}

/** Initial state for [Agent]. `systemPrompt` and `tools` become the leading system message unless `messages` starts with one. */
data class AgentInitialState(
    val systemPrompt: String? = null,
    val model: Model? = null,
    val thinkingLevel: ThinkingLevel? = null,
    val tools: List<AgentTool>? = null,
    val messages: List<AgentMessage>? = null,
)

private fun createMutableAgentState(initialState: AgentInitialState?): AgentState {
    val tools = initialState?.tools?.toList() ?: emptyList()
    val messages = (initialState?.messages?.toList() ?: emptyList()).toMutableList()
    val initialMessage = createInitialSystemMessage(
        initialState?.systemPrompt,
        tools.map { toToolDeclaration(it) },
    )
    if (messages.firstOrNull() !is SystemMessage && initialMessage != null) {
        messages.add(0, initialMessage)
    }
    return AgentState(
        model = initialState?.model ?: Model(),
        thinkingLevel = initialState?.thinkingLevel ?: ThinkingLevel.OFF,
        tools = tools,
        messages = messages,
    )
}

/** Options for constructing an [Agent]. */
class AgentOptions(
    val initialState: AgentInitialState? = null,
    val convertToLlm: (suspend (List<AgentMessage>) -> List<LlmMessage>)? = null,
    val transformContext: (suspend (List<AgentMessage>, AbortSignal?) -> List<AgentMessage>)? = null,
    val streamFn: StreamFn? = null,
    val getApiKey: (suspend (provider: String) -> String?)? = null,
    val beforeToolCall: BeforeToolCallHook? = null,
    val afterToolCall: AfterToolCallHook? = null,
    val resolveTool: (suspend (toolName: String) -> AgentTool?)? = null,
    val finishTurn: FinishTurn? = null,
    val prepareRequest: PrepareRequest? = null,
    val prepareNextTurn: (suspend (AbortSignal?) -> AgentLoopTurnUpdate?)? = null,
    val prepareNextTurnWithContext: (suspend (PrepareNextTurnContext, AbortSignal?) -> AgentLoopTurnUpdate?)? = null,
    val steeringMode: QueueMode = QueueMode.ONE_AT_A_TIME,
    val followUpMode: QueueMode = QueueMode.ONE_AT_A_TIME,
    val sessionId: String? = null,
    val toolExecution: ToolExecutionMode = ToolExecutionMode.PARALLEL,
    val maxTokens: Long? = null,
    val temperature: Double? = null,
    val repeatToolBreaker: RepeatToolBreakerConfig? = null,
    val incompleteReplyAutoContinue: IncompleteReplyAutoContinueConfig? = null,
    /** 持久目标续跑回调（见 [AgentLoopConfig.goalContinuation]）：Agent 将要停下时调用，返回提醒文本则继续一轮。 */
    val goalContinuation: (suspend () -> String?)? = null,
)

private class PendingMessageQueue(mode: QueueMode) {
    private val lock = Any()
    private val messages = ArrayDeque<AgentMessage>()

    @Volatile
    var mode: QueueMode = mode

    fun enqueue(message: AgentMessage) = synchronized(lock) { messages.addLast(message) }

    fun hasItems(): Boolean = synchronized(lock) { messages.isNotEmpty() }

    fun peek(): List<AgentMessage> = synchronized(lock) { peekLocked() }

    fun drain(): List<AgentMessage> = synchronized(lock) {
        val drained = peekLocked()
        repeat(drained.size) { messages.removeFirst() }
        drained
    }

    fun clear() = synchronized(lock) { messages.clear() }

    private fun peekLocked(): List<AgentMessage> = when (mode) {
        QueueMode.ALL -> messages.toList()
        QueueMode.ONE_AT_A_TIME -> listOfNotNull(messages.firstOrNull())
    }
}

private class ActiveRun {
    val signal = AbortSignal()
    val completion = CompletableDeferred<Unit>()
    var job: Job? = null
}

/**
 * Stateful wrapper around the low-level agent loop (port of pi-agent-core `Agent`).
 *
 * `Agent` owns the current transcript, emits lifecycle events, executes tools,
 * and exposes queueing APIs for steering and follow-up messages.
 */
class Agent(options: AgentOptions = AgentOptions()) {
    private val _state: AgentState = createMutableAgentState(options.initialState)
    private val listeners = CopyOnWriteArrayList<suspend (AgentEvent, AbortSignal) -> Unit>()
    private val steeringQueue = PendingMessageQueue(options.steeringMode)
    private val followUpQueue = PendingMessageQueue(options.followUpMode)
    private val runLock = Any()
    // 写入在 runLock 内（runWithLifecycle），abort()/waitForIdle()/signal 等从其它线程无锁读取：
    // 用 @Volatile 保证可见性，避免停止按钮读到旧的 null 而无效。
    @Volatile
    private var activeRun: ActiveRun? = null

    var convertToLlm: suspend (List<AgentMessage>) -> List<LlmMessage> = options.convertToLlm ?: { defaultConvertToLlm(it) }
    var transformContext: (suspend (List<AgentMessage>, AbortSignal?) -> List<AgentMessage>)? = options.transformContext
    var streamFunction: StreamFn = options.streamFn ?: DefaultStreamFn.get()
    var getApiKey: (suspend (provider: String) -> String?)? = options.getApiKey
    var beforeToolCall: BeforeToolCallHook? = options.beforeToolCall
    var afterToolCall: AfterToolCallHook? = options.afterToolCall
    var resolveTool: (suspend (toolName: String) -> AgentTool?)? = options.resolveTool
    var finishTurn: FinishTurn? = options.finishTurn
    var prepareRequest: PrepareRequest? = options.prepareRequest
    var prepareNextTurn: (suspend (AbortSignal?) -> AgentLoopTurnUpdate?)? = options.prepareNextTurn
    var prepareNextTurnWithContext: (suspend (PrepareNextTurnContext, AbortSignal?) -> AgentLoopTurnUpdate?)? =
        options.prepareNextTurnWithContext

    /** Session identifier forwarded to providers for cache-aware backends. */
    var sessionId: String? = options.sessionId

    /** Tool execution strategy for assistant messages that contain multiple tool calls. */
    var toolExecution: ToolExecutionMode = options.toolExecution
    var maxTokens: Long? = options.maxTokens
    var temperature: Double? = options.temperature
    var repeatToolBreaker: RepeatToolBreakerConfig? = options.repeatToolBreaker
    var incompleteReplyAutoContinue: IncompleteReplyAutoContinueConfig? = options.incompleteReplyAutoContinue
    var goalContinuation: (suspend () -> String?)? = options.goalContinuation

    /**
     * Subscribe to agent lifecycle events. Listener lambdas are awaited in subscription order.
     * Returns an unsubscribe function.
     */
    fun subscribe(listener: suspend (AgentEvent, AbortSignal) -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    /** Current agent state. */
    val state: AgentState
        get() = _state

    var steeringMode: QueueMode
        get() = steeringQueue.mode
        set(value) {
            steeringQueue.mode = value
        }

    var followUpMode: QueueMode
        get() = followUpQueue.mode
        set(value) {
            followUpQueue.mode = value
        }

    /** Queue a message to be injected after the current assistant turn finishes. */
    fun steer(message: AgentMessage) = steeringQueue.enqueue(message)

    /** Queue a message to run only after the agent would otherwise stop. */
    fun followUp(message: AgentMessage) = followUpQueue.enqueue(message)

    fun clearSteeringQueue() = steeringQueue.clear()

    fun clearFollowUpQueue() = followUpQueue.clear()

    fun clearAllQueues() {
        clearSteeringQueue()
        clearFollowUpQueue()
    }

    fun hasQueuedMessages(): Boolean = steeringQueue.hasItems() || followUpQueue.hasItems()

    fun peekQueuedMessages(): List<AgentMessage> {
        val steering = steeringQueue.peek()
        return if (steering.isNotEmpty()) steering else followUpQueue.peek()
    }

    /** Active abort signal for the current run, if any. */
    val signal: AbortSignal?
        get() = activeRun?.signal

    /** Abort the current run, if one is active. */
    fun abort() {
        val run = activeRun ?: return
        run.signal.abort()
        run.job?.cancel(AgentAbortException())
    }

    /** Suspend until the current run and all awaited event listeners have finished. */
    suspend fun waitForIdle() {
        activeRun?.completion?.await()
    }

    /** Clear conversation state and queues while retaining the replayed prompt/tool baseline. */
    fun reset() {
        if (activeRun != null) {
            throw IllegalStateException("Agent is already processing. Wait for completion before resetting.")
        }
        val baseline = getCurrentSystemMessage(_state.messages)
        _state.messages = if (baseline != null) listOf(baseline) else emptyList()
        _state.isStreaming = false
        _state.streamingMessage = null
        _state.pendingToolCalls = emptySet()
        _state.errorMessage = null
        clearFollowUpQueue()
        clearSteeringQueue()
    }

    /** Start a new prompt from text. */
    suspend fun prompt(text: String, images: List<ImageContent> = emptyList()) {
        ensureIdle("Agent is already processing a prompt. Use steer() or followUp() to queue messages, or wait for completion.")
        runPromptMessages(listOf(UserMessage.ofText(text, images)))
    }

    /** Start a new prompt from one or more messages. */
    suspend fun prompt(messages: List<AgentMessage>) {
        ensureIdle("Agent is already processing a prompt. Use steer() or followUp() to queue messages, or wait for completion.")
        runPromptMessages(messages)
    }

    /** Continue from the current transcript. The last message must be a user or tool-result message. */
    suspend fun continueRun() {
        ensureIdle("Agent is already processing. Wait for completion before continuing.")

        val lastMessage = _state.messages.lastOrNull()
        if (lastMessage == null || _state.messages.all { it.role == "system" }) {
            throw IllegalStateException("No messages to continue from")
        }

        if (lastMessage.role == "assistant") {
            val queuedSteering = steeringQueue.drain()
            if (queuedSteering.isNotEmpty()) {
                runPromptMessages(queuedSteering, skipInitialSteeringPoll = true)
                return
            }
            val queuedFollowUps = followUpQueue.drain()
            if (queuedFollowUps.isNotEmpty()) {
                runPromptMessages(queuedFollowUps)
                return
            }
            throw IllegalStateException("Cannot continue from message role: assistant")
        }

        runContinuation()
    }

    private fun ensureIdle(message: String) {
        synchronized(runLock) {
            if (activeRun != null) throw IllegalStateException(message)
        }
    }

    private suspend fun runPromptMessages(
        messages: List<AgentMessage>,
        skipInitialSteeringPoll: Boolean = false,
    ) {
        repairToolProtocol()
        runWithLifecycle { signal ->
            runAgentLoop(
                prompts = messages,
                context = createContextSnapshot(),
                config = createLoopConfig(skipInitialSteeringPoll),
                emit = { event -> processEvents(event) },
                signal = signal,
                streamFn = streamFunction,
            )
        }
    }

    private suspend fun runContinuation() {
        repairToolProtocol()
        runWithLifecycle { signal ->
            runAgentLoopContinue(
                context = createContextSnapshot(),
                config = createLoopConfig(),
                emit = { event -> processEvents(event) },
                signal = signal,
                streamFn = streamFunction,
            )
        }
    }

    /** 启动运行前修复转录里的 tool_call / tool_result 配对，避免历史中断把后续请求永久打成 400。 */
    private fun repairToolProtocol() {
        val original = _state.messages
        val fixed = ToolProtocolGuard.sanitize(original)
        if (fixed !== original) _state.messages = fixed
    }

    private fun createContextSnapshot(): AgentContext = AgentContext(
        messages = _state.messages.toMutableList(),
        tools = _state.tools.toList(),
    )

    private fun createLoopConfig(skipInitialSteeringPoll: Boolean = false): AgentLoopConfig {
        var skip = skipInitialSteeringPoll
        val prepareNext: PrepareNextTurn? = if (prepareNextTurnWithContext != null || prepareNextTurn != null) {
            { context ->
                if (prepareNextTurnWithContext != null) {
                    prepareNextTurnWithContext?.invoke(context, signal)
                } else {
                    prepareNextTurn?.invoke(signal)
                }
            }
        } else {
            null
        }
        return AgentLoopConfig(
            model = _state.model,
            // 显式传档位（含 OFF）：OFF 由 provider 按服务商字段真正关闭思考，而不是省略参数让模型走默认。
            reasoning = _state.thinkingLevel,
            sessionId = sessionId,
            maxTokens = maxTokens,
            temperature = temperature,
            toolExecution = toolExecution,
            beforeToolCall = beforeToolCall,
            afterToolCall = afterToolCall,
            resolveTool = resolveTool,
            repeatToolBreaker = repeatToolBreaker,
            incompleteReplyAutoContinue = incompleteReplyAutoContinue,
            goalContinuation = goalContinuation,
            finishTurn = finishTurn,
            prepareRequest = prepareRequest,
            prepareNextTurn = prepareNext,
            convertToLlm = convertToLlm,
            transformContext = transformContext,
            getApiKey = getApiKey,
            getSteeringMessages = {
                if (skip) {
                    skip = false
                    emptyList()
                } else {
                    steeringQueue.drain()
                }
            },
            getFollowUpMessages = { followUpQueue.drain() },
        )
    }

    private suspend fun runWithLifecycle(executor: suspend (AbortSignal) -> Unit) {
        val run = ActiveRun()
        synchronized(runLock) {
            if (activeRun != null) throw IllegalStateException("Agent is already processing.")
            activeRun = run
        }
        run.job = currentCoroutineContext()[Job]
        run.signal.onAbort { run.job?.cancel(AgentAbortException()) }

        _state.isStreaming = true
        _state.streamingMessage = null
        _state.errorMessage = null

        try {
            executor(run.signal)
        } catch (e: CancellationException) {
            val aborted = run.signal.isAborted || e is AgentAbortException
            if (!aborted) {
                throw e
            }
            withContext(NonCancellable) { handleRunFailure(e, true) }
        } catch (error: Throwable) {
            withContext(NonCancellable) { handleRunFailure(error, run.signal.isAborted) }
        } finally {
            finishRun(run)
        }
    }

    private suspend fun handleRunFailure(error: Throwable, aborted: Boolean) {
        val failureMessage = AssistantMessage(
            content = listOf(TextContent("")),
            api = _state.model.api,
            provider = _state.model.provider,
            model = _state.model.id,
            usage = Usage.EMPTY,
            stopReason = if (aborted) StopReason.ABORTED else StopReason.ERROR,
            errorMessage = error.message ?: error.toString(),
            timestamp = System.currentTimeMillis(),
        )
        processEvents(AgentEvent.MessageStart(failureMessage))
        processEvents(AgentEvent.MessageEnd(failureMessage))
        processEvents(AgentEvent.TurnEnd(failureMessage, emptyList()))
        processEvents(AgentEvent.AgentEnd(listOf(failureMessage)))
    }

    private fun finishRun(run: ActiveRun) {
        _state.isStreaming = false
        _state.streamingMessage = null
        _state.pendingToolCalls = emptySet()
        synchronized(runLock) {
            if (activeRun === run) activeRun = null
        }
        run.completion.complete(Unit)
    }

    /**
     * Reduce internal state for a loop event, then await listeners.
     */
    private suspend fun processEvents(event: AgentEvent) {
        when (event) {
            is AgentEvent.MessageStart -> _state.streamingMessage = event.message
            is AgentEvent.MessageUpdate -> _state.streamingMessage = event.message
            is AgentEvent.MessageEnd -> {
                _state.streamingMessage = null
                _state.appendMessage(event.message)
            }
            is AgentEvent.ToolExecutionStart -> _state.pendingToolCalls = _state.pendingToolCalls + event.toolCallId
            is AgentEvent.ToolExecutionEnd -> _state.pendingToolCalls = _state.pendingToolCalls - event.toolCallId
            is AgentEvent.TurnEnd -> {
                val message = event.message
                if (message is AssistantMessage && message.errorMessage != null) {
                    _state.errorMessage = message.errorMessage
                }
            }
            is AgentEvent.AgentEnd -> _state.streamingMessage = null
            else -> Unit
        }

        val activeSignal = activeRun?.signal ?: error("Agent listener invoked outside active run")
        for (listener in listeners) {
            listener(event, activeSignal)
        }
    }
}