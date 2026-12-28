// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.Agent
import com.pencilcore.vapor.core.AgentAbortException
import com.pencilcore.vapor.core.AgentInitialState
import com.pencilcore.vapor.core.AgentLoopTurnUpdate
import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AgentOptions
import com.pencilcore.vapor.core.AgentRequestUpdate
import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.BeforeToolCallHook
import com.pencilcore.vapor.core.BeforeToolCallResult
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.PrepareNextTurnContext
import com.pencilcore.vapor.core.RepeatToolBreakerConfig
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.ToolExecutionMode
import com.pencilcore.vapor.core.toToolDeclaration
import com.pencilcore.vapor.core.toolSignature
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Vapor's orchestration layer on top of the Pi-port skeleton ([Agent]).
 *
 * It wires independent, replaceable pieces into vapor-core's hooks:
 * - [PromptBuilder] -> initial system prompt (replayed through the transcript)
 * - [ToolRegistry] -> shared tool catalog; every agent gets its own activation scope and
 *   its own `tool_search` / `subagent` instances bound to that scope
 * - [SkillCatalog] -> on-demand skill search (via `tool_search`) + `load_skill` meta-tool
 * - [ApprovalGate] -> `beforeToolCall` gate for sensitive tools
 * - [ContextCompactor] -> `transformContext` compaction when the transcript grows too large
 * - [RetryingStreamFn] -> retry before any visible output
 * - [SubagentTool] -> nested agents on the same provider
 */
/**
 * 静态开销体检用的一行：某段提示词或某个工具声明的字符量。
 * token 仅按 chars / 3.8 粗估，用来比较各部分的相对占比。
 */
data class PromptBudgetLine(val id: String, val chars: Int)

/**
 * 新会话首条消息的请求体积估算结果（见 [VaporOrchestrator.estimateFirstRequestTokens]）。
 */
data class FirstRequestTokenEstimate(
    val messageTokens: Int,
    val toolCount: Int,
    val toolTokens: Int,
) {
    val total: Int get() = messageTokens + toolTokens
}

/**
 * 新会话静态开销快照：按当前开关、空转录的首轮请求口径，量出每轮固定发出的三块——
 * 系统提示词（按分段）、常驻工具声明、按需工具的索引。
 * 只用于诊断与预算守门（[PromptBudgetTest] 只覆盖 VaporPrompts 的几段，不包含索引与工具 schema）。
 */
data class PromptBudgetReport(
    val systemPromptChars: Int,
    /** 系统提示词各分段的字符量（与真实请求 / 分段预览同口径：聊天模式、关闭工具能力时按实际拼装的分段计）。 */
    val sections: List<PromptBudgetLine>,
    val residentToolCount: Int,
    /** 常驻工具声明（name + description + parameters JSON）的字符量合计，不含 tool_search / subagent。 */
    val residentToolChars: Int,
    /** 常驻工具逐个的字符量，降序。 */
    val residentTools: List<PromptBudgetLine>,
    val deferredToolCount: Int,
    /** 按需工具若全部下发 schema 的字符量（对照用，实际只发索引）。 */
    val deferredToolChars: Int,
    /** 系统提示里「Tools on demand」索引段的字符量。 */
    val onDemandIndexChars: Int,
    /** 系统提示里「Skills」段的字符量（默认只有按需发现指引，tool_search 关闭时才是完整索引）。 */
    val skillsIndexChars: Int,
) {
    /** 每轮固定发出的字符量：系统提示 + 常驻工具声明（按需工具只发索引，已含在系统提示里）。 */
    val staticChars: Int get() = systemPromptChars + residentToolChars
    val estimatedTokens: Int get() = (staticChars / 3.8).toInt()
}

/** 当前模式下没有拼进系统提示词的已注册分段及原因（编排页「提示词分段」的未参与列表用）。 */
data class PromptSectionSkip(
    val id: String,
    val priority: Int,
    val title: String?,
    val reason: String,
)

/**
 * 当前会话系统提示词的完整解析结果：[text] 就是严格按 [sections] 顺序拼出的正文，
 * 编排页「提示词分段」与「拼装预览」共用这一份结果，不再各算各的；
 * [skipped] 是已注册但本次没有参与拼装的分段（空段 / 缺少对应工具 / 当前模式不适用）及原因。
 */
data class ResolvedSystemPrompt(
    val sections: List<PromptSectionView>,
    val skipped: List<PromptSectionSkip>,
    val text: String,
)

class VaporOrchestrator(
    private val modelProvider: () -> Model,
    /**
     * 按会话解析本次请求实际要用的模型（优先级高于构造时的 [modelProvider]）：在协程里调用，
     * 宿主可以读 coroutineContext[ConversationScope] 取会话 id——每个会话用自己正在用的模型，
     * 别的会话切模型 / 后台会话并行运行时互不影响（模型、baseUrl、品牌、上下文窗口都跟着各自会话走）。
     * 为 null 时退回 [modelProvider]。
     */
    private val scopedModelProvider: (suspend () -> Model)? = null,
    /**
     * 最新生效的思考强度：每次发起模型请求前对齐 AgentLoopConfig。
     * 运行中用户拖动思考强度滑条（或加速模式 / 模型能力变化）时，下一次模型请求立即生效，
     * 不用等本轮结束或重新发言；返回 null 表示不参与对齐（保持创建时的档位）。
     */
    private val thinkingLevelProvider: (() -> ThinkingLevel)? = null,
    streamFn: StreamFn,
    private val getApiKey: (suspend (String) -> String?)? = null,
    val promptBuilder: PromptBuilder = PromptBuilder(),
    /** 通用核心提示词（身份 / 原则 / 风格 / 边界）。默认是通用智能体；Vapor 在 app 层传入自己的身份段。 */
    val corePrompts: CorePrompts = CorePrompts.generic(),
    val registry: ToolRegistry = ToolRegistry(),
    val skills: SkillCatalog = SkillCatalog(),
    var approvalGate: ApprovalGate = ApprovalGate.ALLOW_ALL,
    val compactor: ContextCompactor? = null,
    val retryPolicy: RetryPolicy = RetryPolicy(),
    private val sessionId: String? = null,
    retryObserver: RetryObserver? = null,
    /** 按请求实时解析重试策略（设置页可调）；为 null 时沿用构造时的 [retryPolicy]。 */
    private val retryPolicyProvider: (() -> RetryPolicy)? = null,
) {
    var maxSubagentTurns: Int = 8
    var enableSubagent: Boolean = true
    var enableToolSearch: Boolean = true

    /**
     * 工具检索（RAG over tool descriptions）开关：开启后每轮按用户提问从全部已启用工具中召回
     * top-k 个最相关工具加入本轮工具表，静态的「常用（DIRECT）常驻」策略停用；
     * 关闭后恢复「常用直接下发 + tool_search 按需激活」。
     */
    var enableToolRetrieval: Boolean = false

    /** 每轮召回进入工具表的 top-k 数量。 */
    var toolRetrievalTopK: Int = ToolRetriever.DEFAULT_TOP_K

    /** 混合相关度阈值：低于阈值的工具不进入本轮工具表。 */
    var toolRetrievalMinScore: Float = ToolRetriever.DEFAULT_MIN_SCORE

    /** 解析工具检索用的嵌入器；返回 null（未配置）或抛错时回退关键词检索。 */
    var toolEmbedderResolver: (suspend () -> ResolvedToolEmbedder?)? = null

    /**
     * 工具检索自动召回的排除项（按工具名）：由 app 层注入。
     * 例如屏幕倾向为前台时排除 display，避免它被自动召回重新塞回本轮工具表、压过常驻的 foreground。
     * 只影响自动召回；模型仍可按名直调或通过 tool_search 手动把被排除的工具调出来兜底。
     */
    var toolRetrievalExcluded: (String) -> Boolean = { false }

    /** 工具检索核心：内存向量索引 + 混合打分。 */
    val toolRetriever: ToolRetriever = ToolRetriever()

    /**
     * 聊天模式下使用的精简版 browser 工具（描述 / 参数说明更短、结果截断，少占 token）：
     * 由 app 层注入，未注入时退回注册表里的原版 browser 工具。
     */
    var chatModeBrowserTool: AgentTool? = null

    /**
     * 聊天模式的联网搜索开关：由 app 层注入（读取当前聊天模式记忆里的「联网搜索」）。
     * 关闭时聊天模式不下发内置浏览器，系统提示的 Chat mode 段也不提浏览器。
     */
    var chatModeWebEnabled: () -> Boolean = { true }

    /**
     * 某模式下的「工具能力」开关：由 app 层注入（读取聊天 / 任务模式各自记住的开关快照），默认开启。
     * 关闭时该模式不再下发普通工具，系统提示改为无工具说明；[networkToolGroups] 里的联网工具除外。
     */
    var modeToolsEnabled: (Boolean) -> Boolean = { true }

    /**
     * 独立于「工具能力」开关的联网工具组 id（由 app 层注入 `web` / `browser`）。
     * 网络搜索与内置浏览器是独立能力：聊天 / 任务模式关闭「工具能力」时，这两组里已启用的工具仍按自己的联网开关正常下发，
     * 聊天模式也不要求它们列入「聊天模式工具」清单；系统提示也会保留联网指引；默认空集合（仅普通工具行为）。
     */
    var networkToolGroups: Set<String> = emptySet()

    /**
     * 聊天模式「工具能力」开启时允许下发的非联网工具名：由 app 层注入（「编排 → 工具 → 工具清单」每行正式开关下方的聊天模式开关里配置的清单）。
     * 默认保留内置浏览器；不在名单里或未启用的工具不下发，也不挂 tool_search / subagent。
     * [networkToolGroups] 里的联网工具独立于「工具能力」与这份清单，不受此限制。
     */
    var chatModeToolNames: () -> Set<String> = { setOf(CHAT_MODE_TOOL_NAME) }

    /**
     * 聊天模式一律禁用的工具组（例如经验库只在 task 模式启动）：即使名字出现在 [chatModeToolNames] 里也不下发。
     */
    var chatModeDisabledGroups: Set<String> = emptySet()

    /**
     * 聊天模式最简提示词里的产品附加段：由 app 层注入，
     * 每次构建系统提示时现取（可读取最新设置）；未注入或返回空列表时不带任何附加段。
     */
    var chatModePromptSections: (() -> List<PromptSectionView>)? = null

    /**
     * 子代理系统提示里的产品政策段：由 app 层按子代理**实际可见工具名**生成（隐私 / 时间 / 视觉 / 记忆 / 手机操作 / 联网），
     * 让子代理继承工具的同时拿到对应政策，且不提及它没有的工具。未注入时子代理只有核心层 + 子代理前言。
     */
    var subagentPromptSections: ((Set<String>) -> List<PromptSectionView>)? = null

    /** 每个 Agent 最近一次工具检索结果（编排快照展示用）。 */
    private val lastRetrieval = java.util.WeakHashMap<Agent, ToolRetrievalResult>()
    private val retrievalLock = Any()

    /**
     * 延迟工具闲置回收阈值：一个已激活工具连续这么多轮没有被调用或重新激活就自动失效。
     * <= 0 表示不回收（激活集合在会话内只增不减）。
     */
    var deferredActivationTtlTurns: Int = 16

    /**
     * 每轮请求前的临时上下文增强（例如知识库自动召回注入）：在 compactor 之后执行，
     * 只作用于本次请求上下文副本，不写回 transcript。
     */
    var contextAugmenter: (suspend (List<AgentMessage>, AbortSignal?) -> List<AgentMessage>)? = null

    /**
     * 上下文被自动裁剪 / 压缩（旧工具结果被批量截断、或历史被摘要重写）后回调，参数为会话 id：
     * 显示层据此作废「增量界面树」的基线——早先那棵完整界面树可能已经被截成 240 字或摘要掉，
     * 模型手里不再有上一棵树，下一次动作后必须回传全量树。
     */
    var onContextTrimmed: ((String) -> Unit)? = null

    var toolExecution: ToolExecutionMode = ToolExecutionMode.PARALLEL
    var maxTokens: Long? = null
    var temperature: Double? = null

    // 每次请求都现取重试策略：设置页改了重试次数 / 等待时间，下一次模型请求立即生效（含子代理）。
    private val retryingStreamFn: StreamFn = StreamFn { model, context, options ->
        val policy = retryPolicyProvider?.invoke() ?: retryPolicy
        RetryingStreamFn(streamFn, policy, retryObserver).stream(model, context, options)
    }
    private var builtinsRegistered = false

    /**
     * 每个 Agent 绑定的工具集（含独立的延迟工具激活范围）；弱引用，Agent 回收后自动清理。
     * WeakHashMap 本身不是线程安全的（多会话并发跑时会在不同线程读写），这里套一层同步包装；
     * 遍历 keys 时仍需 synchronized(agentToolsets) 包住（见 clearAutoRetrievedTools / clearAllToolActivations）。
     */
    private val agentToolsets: MutableMap<Agent, AgentToolset> =
        java.util.Collections.synchronizedMap(java.util.WeakHashMap<Agent, AgentToolset>())

    /** Gate for sensitive tools; exposed so sub-agents share the same approval chain. */
    private val approvalHook: BeforeToolCallHook = { context, _ ->
        val registration = registry.registration(context.toolCall.name)
        if (registration != null && registration.sensitive) {
            val approved = approvalGate.request(
                ApprovalRequest(
                    toolCallId = context.toolCall.id,
                    toolName = registration.tool.name,
                    description = registration.tool.description,
                    // 展示模型原始参数（凭证仍是占位符），不把执行前还原出的真实 key / 密码显示在弹窗里。
                    arguments = context.toolCall.arguments,
                ),
            )
            if (approved) {
                null
            } else {
                BeforeToolCallResult(
                    block = true,
                    reason = "User denied approval for tool \"${registration.tool.name}\".",
                )
            }
        } else {
            null
        }
    }

    private fun registerBuiltins() {
        if (builtinsRegistered) return
        builtinsRegistered = true
        ensureLoadSkillRegistered()
    }

    /** 技能目录非空时确保 load_skill 已注册（技能稍后才加载进来也能补齐，避免技能段让模型调一个不存在的工具）。 */
    private fun ensureLoadSkillRegistered() {
        if (skills.all().isEmpty()) return
        if (registry.registration(LOAD_SKILL_TOOL_NAME) != null) return
        synchronized(registry) {
            if (registry.registration(LOAD_SKILL_TOOL_NAME) == null) {
                registry.register(skills.createLoadTool(), group = "skills", exposure = ToolExposure.DIRECT)
            }
        }
    }

    /**
     * Tools bound to one agent: a private deferred-activation scope plus the meta-tools that
     * must talk to that scope. Kept out of the shared registry so two conversations never
     * observe each other's activations.
     */
    private inner class AgentToolset {
        private val activation: ToolActivationScope = registry.newActivationScope()

        /** 本会话当前的人格设定正文（由 app 按会话/待选人格生成，空串表示默认无人格）。 */
        var personaPrompt: String = ""

        /** 本会话所属项目的指令段（项目名 / 说明 / 工作目录 / 项目指令；空串表示未归属项目）。 */
        var projectPrompt: String = ""

        /** 聊天模式：工具能力开启时只下发「聊天模式工具」清单里的普通工具；联网工具独立于工具能力开关与清单，不挂 tool_search / subagent。 */
        var chatOnly: Boolean = false

        /**
         * 本会话强制按任务模式工具表运行（忽略任务模式「工具能力」关闭开关）；小帮手会话固定任务模式、
         * 默认拥有前后台屏能力，用它保证即使全局工具能力关掉也照常下发任务工具与 system prompt 里的任务指引。
         */
        var forceTaskTools: Boolean = false

        /**
         * 本会话额外常驻下发的工具名（由 app 按会话注入）：即使全局曝光是「按需」/ 被倾向排除，
         * 只要工具已注册且启用，就始终出现在本会话的工具表里。小帮手会话用它注入 display 与 foreground 工具。
         * [forceTaskTools] 为 true 时即使该工具被全局开关停用（如关掉「虚拟屏能力」）也照常注入。
         */
        var alwaysVisibleTools: Set<String> = emptySet()

        /**
         * 本会话覆盖内置提示词分段的正文（段 id → 正文，由 app 按会话注入）：命中的分段用覆盖正文拼装，
         * 其余分段照常。小帮手会话用它把手机操作规则段固定成默认（自动）倾向、且前后台屏能力都可用的版本。
         */
        var promptOverrides: Map<String, String> = emptyMap()

        /** 宿主绑定的会话 id（ChatViewModel.ensureAgent 里在会话创建后绑定），供子代理网关路由使用。 */
        var boundSessionId: String? = null

        /** 动态读取开关：编排页切换后，已有会话在下一轮即可感知工具表变化。 */
        private val searchTool: AgentTool?
            get() = if (enableToolSearch) {
                registry.createToolSearchTool(
                    scope = activation,
                    includeDirect = { enableToolRetrieval },
                    excludeNames = {
                        retrievalPinnedNames() +
                            registry.all().filter { it.enabled && it.exposure == ToolExposure.DIRECT }.map { it.tool.name }
                    },
                    semanticSearch = { query, candidates, signal ->
                        semanticSearchToolCandidates(query, candidates, signal)
                    },
                    skillSearch = { query -> skills.searchHints(query) },
                )
            } else {
                null
            }

        private val subagentTool: AgentTool?
            get() = if (enableSubagent) {
                SubagentTool(
                    // 子代理只能用父会话当前可见的工具，但必须去掉交互/元工具：
                    // - tool_search 绑定的是父会话的激活作用域，子代理调用会污染父工具表且对子代理自己无效；
                    // - ask_question 会弹用户提问面板并阻塞在父会话里；
                    visibleTools = {
                        visibleTools().filter {
                            it.name != "tool_search" && it.name != "ask_question"
                        }
                    },
                    streamFn = retryingStreamFn,
                    modelProvider = { scopedModelProvider?.invoke() ?: modelProvider() },
                    getApiKey = getApiKey,
                    beforeToolCall = approvalHook,
                    sessionId = boundSessionId ?: sessionId,
                    maxTurns = { maxSubagentTurns },
                    systemPromptProvider = { availableNames -> buildSubagentSystemPrompt(availableNames) },
                ).tool
            } else {
                null
            }

        fun visibleTools(): List<AgentTool> {
            ensureLoadSkillRegistered()
            val toolsAllowed = forceTaskTools || modeToolsEnabled(chatOnly)
            // 聊天模式：联网工具（网络搜索 / 内置浏览器）独立于「工具能力」开关与「聊天模式工具」清单，按联网总开关下发；
            // 其余工具只在「工具能力」开启且列入清单时下发；不挂 tool_search / subagent，也不做工具检索。
            if (chatOnly) {
                return chatModeRegistrations()
                    .map { reg ->
                        if (reg.tool.name == CHAT_MODE_TOOL_NAME) {
                            chatModeBrowserTool?.takeIf { it.name == reg.tool.name } ?: reg.tool
                        } else {
                            reg.tool
                        }
                    }.distinctBy { it.name }
            }
            // 任务模式关闭了「工具能力」：普通工具全部不下发，只保留独立联网能力里已启用的工具。
            if (!toolsAllowed) {
                return registry.all()
                    .filter { it.enabled && isNetworkTool(it) }
                    .map { it.tool }
                    .distinctBy { it.name }
            }
            val tools = mutableListOf<AgentTool>()
            if (enableToolRetrieval) {
                // 工具检索模式：常用（DIRECT）工具与常驻入口永远下发，再叠加本轮召回和手动激活的工具。
                // 固定核心工具表不随召回抖动：手机操控等高频工具永远在 schema 里（避免模型先 tool_search），
                // 同时让常驻部分的 tools 列表保持稳定，提示缓存前缀不会每轮失效。
                val seen = HashSet<String>()
                registry.all()
                    .filter { it.enabled && (it.exposure == ToolExposure.DIRECT || isPinnedInRetrieval(it)) }
                    .forEach { reg -> if (seen.add(reg.tool.name)) tools += reg.tool }
                for (tool in registry.retrievedTools(activation)) {
                    if (seen.add(tool.name)) tools += tool
                }
            } else {
                tools += registry.visibleTools(activation)
            }
            // 会话级额外常驻工具（见 alwaysVisibleTools）：按名补进工具表，不受全局曝光 / 自动召回排除影响。
            if (alwaysVisibleTools.isNotEmpty()) {
                val present = tools.mapTo(HashSet()) { it.name }
                for (name in alwaysVisibleTools) {
                    if (name in present) continue
                    val reg = registry.registration(name)?.takeIf { it.enabled || forceTaskTools } ?: continue
                    tools += reg.tool
                    present += name
                }
            }
            searchTool?.let(tools::add)
            subagentTool?.let(tools::add)
            return tools
        }

        fun visibleToolNames(): Set<String> = visibleTools().mapTo(HashSet()) { it.name }

        /**
         * 模型直接点名调用一个「当前工具表里没有、但已注册且启用」的工具（按需加载 / 本轮未召回）：
         * 当场手动激活它并把工具本体交给 vapor-core 继续参数校验与审批，本次调用直接执行，
         * 不再先回一条 not found 再让模型重试。激活后后续轮次也能直接看到它的 schema。
         */
        fun resolveOnDemandTool(name: String): AgentTool? {
            if (chatOnly) return null
            val reg = registry.registration(name) ?: return null
            if (!reg.enabled && !(forceTaskTools && name in alwaysVisibleTools)) return null
            if (!modeToolsEnabled(chatOnly) && !forceTaskTools && !isNetworkTool(reg)) return null
            activation.markActive(name)
            return reg.tool
        }

        /**
         * 把本轮检索结果合并进自动召回集合（tool_search 手动激活的工具保留）。
         * 默认只增不减：工具表稳定，跨轮提示缓存不丢；需要重置时用 [clearAuto] / [clearAll]。
         */
        fun applyRetrievedTools(names: Collection<String>, maxAuto: Int = Int.MAX_VALUE) {
            activation.mergeAuto(names, maxAuto)
        }

        fun autoRetrievedNames(): Set<String> = activation.autoActiveNames()

        /** 上一轮真正调用过的自动召回工具（下一轮继续保留，避免同一任务反复召回/搜索）。 */
        fun recentAutoRetrievedNames(): Set<String> = activation.recentlyUsedAutoNames(1)

        fun clearAuto() = activation.clearAuto()

        fun clearAll() = activation.clear()

        /** 每完成一个模型步：刷新被调用工具的闲置计数。轮次推进只在每个用户回合开始时做一次。 */
        fun onTurnCompleted(turnContext: PrepareNextTurnContext) {
            val used = ArrayList<String>(turnContext.message.toolCalls.size + turnContext.toolResults.size)
            turnContext.message.toolCalls.forEach { used += it.name }
            turnContext.toolResults.forEach { used += it.toolName }
            activation.markUsed(used)
        }

        /** 新一轮用户消息开始时推进一次闲置轮次（每个用户回合只调用一次）。 */
        fun beginUserTurn() {
            activation.advanceTurn(deferredActivationTtlTurns)
        }
    }

    /**
     * Create a new agent whose transcript starts with the assembled system prompt.
     *
     * @param alwaysVisibleTools 本会话额外常驻下发的工具名（见 [AgentToolset.alwaysVisibleTools]）。
     * @param promptOverrides 本会话覆盖内置提示词分段的正文（见 [AgentToolset.promptOverrides]）。
     * @param forceTaskTools 本会话强制按任务模式工具表运行（忽略任务模式「工具能力」关闭开关，见 [AgentToolset.forceTaskTools]）。
     */
    fun createAgent(
        initialMessages: List<AgentMessage> = emptyList(),
        personaPrompt: String = "",
        chatOnly: Boolean = false,
        projectPrompt: String = "",
        alwaysVisibleTools: Set<String> = emptySet(),
        promptOverrides: Map<String, String> = emptyMap(),
        forceTaskTools: Boolean = false,
    ): Agent {
        registerBuiltins()
        val toolset = AgentToolset()
        toolset.personaPrompt = personaPrompt.trim()
        toolset.projectPrompt = projectPrompt.trim()
        toolset.chatOnly = chatOnly
        toolset.forceTaskTools = forceTaskTools
        toolset.alwaysVisibleTools = alwaysVisibleTools
        toolset.promptOverrides = promptOverrides
        val initialTools = toolset.visibleTools()
        val agent = Agent(
            AgentOptions(
                initialState = AgentInitialState(
                    systemPrompt = buildSystemPrompt(
                        toolset.personaPrompt,
                        toolset.chatOnly,
                        toolset.projectPrompt,
                        toolset.promptOverrides,
                        toolset.forceTaskTools,
                    ),
                    model = modelProvider(),
                    tools = initialTools,
                    messages = initialMessages,
                ),
                streamFn = retryingStreamFn,
                getApiKey = getApiKey,
                // 运行期间模型可能被切换（vapor_update_settings 的 model 键 / 模型面板 / 配置服务商后 select=true）。
                // 每轮请求前用最新的 modelProvider() / thinkingLevelProvider() 对齐：
                // 否则循环配置里的模型快照仍是旧模型（旧的 baseUrl / model id），而 getApiKey 已经返回新服务商的 Key，请求会 401；
                // 思考强度同理——运行中改档位要应用到下一次模型请求，而不是等下一轮对话。
                prepareRequest = { requestContext, _ ->
                    // 按会话解析模型：每个会话用自己的模型（模型 / baseUrl / 品牌 / 上下文窗口），
                    // 后台会话不会因为别的会话切了模型被静默换掉；getApiKey 也按同一个会话解析。
                    val fresh = scopedModelProvider?.invoke() ?: modelProvider()
                    val freshThinking = thinkingLevelProvider?.invoke()
                    val modelChanged = fresh != requestContext.model
                    val thinkingChanged = freshThinking != null && freshThinking != requestContext.thinkingLevel
                    if (!modelChanged && !thinkingChanged) {
                        null
                    } else {
                        AgentRequestUpdate(
                            model = if (modelChanged) fresh else null,
                            thinkingLevel = if (thinkingChanged) freshThinking else null,
                        )
                    }
                },
                beforeToolCall = approvalHook,
                resolveTool = { name -> toolset.resolveOnDemandTool(name) },
                transformContext = if (compactor == null && contextAugmenter == null) {
                    null
                } else {
                    { messages, signal ->
                        // 按会话（toolset 实例）缓存滚动摘要：长会话里每一步工具循环不再重复摘要整段旧历史。
                        val trimKey = toolset
                        val compactionBefore = compactor?.compactionCount(trimKey) ?: 0
                        val pruneBefore = compactor?.pruneCount(trimKey) ?: 0
                        val compacted = compactor?.compact(
                            messages = messages,
                            key = trimKey,
                            signal = signal,
                            sessionId = toolset.boundSessionId ?: sessionId,
                        ) ?: messages
                        // 这次请求真的裁剪/压缩了历史：通知宿主作废依赖「模型还记得旧界面树」的增量基线。
                        if (compactor != null && onContextTrimmed != null &&
                            (compactor.compactionCount(trimKey) > compactionBefore || compactor.pruneCount(trimKey) > pruneBefore)
                        ) {
                            runCatching { onContextTrimmed?.invoke(toolset.boundSessionId ?: sessionId.orEmpty()) }
                        }
                        contextAugmenter?.invoke(compacted, signal) ?: compacted
                    }
                },
                prepareNextTurnWithContext = { turnContext, _ ->
                    toolset.onTurnCompleted(turnContext)
                    val visible = toolset.visibleTools()
                    val current = turnContext.context.tools ?: emptyList()
                    val toolsChanged = !sameToolSet(visible, current)
                    // 运行途中切了对话模式（聊天 ↔ 任务）/ 改了会改写系统提示的设置：宿主已把新的系统提示写进
                    // agent.state.messages，但本轮 loop 手里还是开跑时的上下文快照，不跟上的话剩余步骤会出现
                    // 「系统提示还是旧模式 + 工具表已是新模式」的错位。这里把首条系统消息同步成当前模式应得的版本；
                    // 模式和设置都没变时它本来就相等，不重写（系统提示是提示缓存的最前缀，不能无故改写）。
                    val desiredPrompt = buildSystemPrompt(
                        toolset.personaPrompt,
                        toolset.chatOnly,
                        toolset.projectPrompt,
                        toolset.promptOverrides,
                        toolset.forceTaskTools,
                    )
                    val loopMessages = turnContext.context.messages
                    val promptIndex = loopMessages.indexOfFirst { it is SystemMessage }
                    val promptChanged = promptIndex >= 0 &&
                        (loopMessages[promptIndex] as SystemMessage).content != desiredPrompt
                    if (!toolsChanged && !promptChanged) {
                        null
                    } else {
                        val nextMessages = if (promptChanged) {
                            loopMessages.toMutableList().also {
                                it[promptIndex] = (it[promptIndex] as SystemMessage).copy(content = desiredPrompt)
                            }
                        } else {
                            loopMessages
                        }
                        // 工具表变了（按需工具刚被激活 / 本轮召回变化 / 切换模式）：只更新运行时 tools，并通过
                        // 下面这条空 SystemMessage 让 vapor-core 的 declareToolChanges 把
                        // toolsAdded/toolsRemoved 增量追加到 transcript 末尾。
                        AgentLoopTurnUpdate(
                            context = turnContext.context.copy(
                                messages = nextMessages,
                                tools = if (toolsChanged) visible else turnContext.context.tools,
                            ),
                            messages = if (toolsChanged) listOf(SystemMessage()) else emptyList(),
                        )
                    }
                },
                sessionId = sessionId,
                toolExecution = toolExecution,
                maxTokens = maxTokens,
                temperature = temperature,
                repeatToolBreaker = RepeatToolBreakerConfig(),
            ),
        )
        agentToolsets[agent] = toolset
        return agent
    }

    /**
     * 把最新的系统提示写回已有 Agent 的首条系统消息：编排开关切换后，当前会话下一轮也能感知，
     * 不必等到新建对话或重启恢复。
     *
     * 同时把运行时工具表同步为当前可见的工具：`tool_search` 激活的延迟工具、编排页开关切换后的
     * 工具变化，在新一轮用户消息的第一条请求里就生效，不会出现“上一轮已激活、这一轮却 not found”。
     */
    /**
     * @param syncTools 是否同时把运行时工具表同步为当前可见工具。
     * 工具检索刚召回完（`retrieveToolsForTurn` 已更新工具表）后刷新提示时传 false，
     * 不重复推进闲置计数。
     */
    fun refreshSystemPrompt(
        agent: Agent,
        syncTools: Boolean = true,
        personaPrompt: String? = null,
        projectPrompt: String? = null,
        promptOverrides: Map<String, String>? = null,
    ) {
        val toolset = agentToolsets[agent]
        if (syncTools) refreshAgentTools(agent)
        if (personaPrompt != null && toolset != null) toolset.personaPrompt = personaPrompt.trim()
        if (projectPrompt != null && toolset != null) toolset.projectPrompt = projectPrompt.trim()
        if (promptOverrides != null && toolset != null) toolset.promptOverrides = promptOverrides
        val messages = agent.state.messages
        val first = messages.firstOrNull() as? SystemMessage ?: return
        val desired = buildSystemPrompt(
            toolset?.personaPrompt.orEmpty(),
            toolset?.chatOnly == true,
            toolset?.projectPrompt.orEmpty(),
            toolset?.promptOverrides.orEmpty(),
            toolset?.forceTaskTools == true,
        )
        if (first.content == desired) return
        agent.state.messages = listOf(first.copy(content = desired)) + messages.drop(1)
    }

    /**
     * 切换某个 Agent 的对话模式：同步工具表、系统提示与按需工具解析。
     * 聊天模式按「聊天模式工具」清单下发普通工具（联网工具另算，独立于清单与开关），任务模式按全部已启用工具下发；
     * 两种模式各自的「工具能力」开关由 [modeToolsEnabled] 实时判断，关闭时不下发普通工具，
     * 但 [networkToolGroups] 里的联网工具仍按自己的联网开关下发。
     * 供会话创建、模式切换和每轮开跑前调用；不影响其它会话。
     */
    fun setChatOnly(agent: Agent, chatOnly: Boolean) {
        val toolset = agentToolsets[agent] ?: return
        if (toolset.chatOnly == chatOnly) {
            // 仍同步一次工具表与提示，处理设置变化等路径遗留的不一致。
            refreshSystemPrompt(agent, syncTools = true)
            return
        }
        toolset.chatOnly = chatOnly
        refreshSystemPrompt(agent, syncTools = true)
    }

    /** 某个 Agent 当前可见的工具名（用于提示词预览与分段门槛判断）。 */
    fun visibleToolNames(agent: Agent): Set<String> =
        agentToolsets[agent]?.visibleToolNames()
            ?: agent.state.tools.mapTo(HashSet()) { it.name }

    /**
     * 宿主手动压缩（/compact）写完新转录后调用：把新摘要登记到该会话的压缩缓存，
     * 下一次自动压缩直接复用缓存摘要，不会把刚压好的摘要 + 最近消息再送给模型重摘一遍。
     */
    fun adoptCompactionSummary(agent: Agent, covered: List<AgentMessage>, summary: String) {
        val toolset = agentToolsets[agent] ?: return
        compactor?.adoptSummary(toolset, covered, summary)
    }

    /** 某个 Agent 累计发生过多少次上下文压缩（自动摘要重写 + 手动 /compact）；用于新开会话建议。 */
    fun compactionCount(agent: Agent): Int {
        val toolset = agentToolsets[agent] ?: return 0
        return compactor?.compactionCount(toolset) ?: 0
    }

    /** 让 Agent 的运行时工具表与当前 registry / 激活范围保持一致（不推进轮次计数）。 */
    fun refreshAgentTools(agent: Agent) {
        val toolset = agentToolsets[agent] ?: return
        val visible = toolset.visibleTools()
        if (!sameToolSet(visible, agent.state.tools)) {
            agent.state.tools = visible
        }
    }

    /** 新一轮用户消息开始时调用：每个用户回合只推进一次激活轮次，用于闲置回收与「上轮调用过的工具」粘性保留。 */
    fun beginUserTurn(agent: Agent) {
        val toolset = agentToolsets[agent] ?: return
        toolset.beginUserTurn()
    }

    /** 宿主在会话创建 / 恢复后绑定会话 id，供工具检索摘要与子代理的网关会话路由使用。 */
    fun bindSession(agent: Agent, sessionId: String?) {
        agentToolsets[agent]?.boundSessionId = sessionId
    }

    /**
     * 每轮用户消息开始时调用：嵌入 query → 与所有已启用工具描述比对 → 取 top-k 写入本轮自动召回集合。
     * 返回结果同步更新 `agent.state.tools`，随后 agent.prompt 会通过 declareToolChanges 注入 toolsAdded/removed 增量。
     * 本轮无命中时沿用上一轮自动召回集合（对「继续」「好的」这类短追问更稳）。
     */
    suspend fun retrieveToolsForTurn(
        agent: Agent,
        query: String,
        signal: AbortSignal? = null,
        /** false 时跳过远程嵌入，直接用本地关键词打分（加速模式用：免掉首字前的一次网络往返）。 */
        allowEmbedding: Boolean = true,
    ): ToolRetrievalResult? {
        if (!enableToolRetrieval) return null
        val toolset = agentToolsets[agent] ?: return null
        if (toolset.chatOnly || !modeToolsEnabled(toolset.chatOnly)) return null
        val enabled = registry.all().filter { it.enabled }
        if (enabled.isEmpty()) return null
        val pinned = retrievalPinnedNames()
        // 候选池只放「不在常驻工具表里」的工具：DIRECT 工具（display/foreground/browser/terminal…）
        // 无论是否召回到都会随请求下发，让它们参与 top-k 只会白占名额、把真正按需的工具挤掉。
        val candidates = enabled
            .filter { it.exposure != ToolExposure.DIRECT && !toolRetrievalExcluded(it.tool.name) }
            .mapNotNull { reg -> reg.tool.name.takeIf { it !in pinned } }
            .toSet()
        if (candidates.isEmpty()) return null
        val embedder = if (allowEmbedding) resolveToolEmbedder() else null
        val raw = toolRetriever.retrieve(
            query = query,
            registrations = enabled,
            candidates = candidates,
            embedder = embedder,
            topK = effectiveToolRetrievalTopK(),
            minScore = toolRetrievalMinScore,
            signal = signal,
        )
        val effective = if (raw.hits.isNotEmpty()) {
            // 上轮实际调用过的工具继续留在本轮工具表里（最多多带 2 个），减少跨轮重复召回与 tool_search。
            // 合并而非替换：已在自动召回集合里的工具保留，工具表只增不减，跨轮前缀缓存保持稳定。
            val topK = effectiveToolRetrievalTopK()
            val sticky = toolset.recentAutoRetrievedNames().filter { it !in pinned }
            val desired = (raw.hits.map { it.name } + sticky).distinct()
            toolset.applyRetrievedTools(desired, maxAuto = topK + 2)
            raw
        } else {
            val previous = toolset.autoRetrievedNames()
            if (previous.isNotEmpty()) {
                toolset.applyRetrievedTools(previous)
                raw.copy(carriedOver = previous.toList())
            } else {
                toolset.applyRetrievedTools(emptyList())
                raw
            }
        }
        val visible = toolset.visibleTools()
        if (!sameToolSet(visible, agent.state.tools)) {
            agent.state.tools = visible
        }
        synchronized(retrievalLock) { lastRetrieval[agent] = effective }
        return effective
    }

    /** 某个 Agent 最近一次工具检索结果。 */
    fun lastToolRetrieval(agent: Agent): ToolRetrievalResult? =
        synchronized(retrievalLock) { lastRetrieval[agent] }

    /** 清掉所有会话的自动召回工具（关闭工具检索时调用，避免旧召回残留在静态工具表里）。 */
    fun clearAutoRetrievedTools() {
        val agents = synchronized(agentToolsets) { agentToolsets.keys.toList() }
        for (agent in agents) {
            val toolset = agentToolsets[agent] ?: continue
            toolset.clearAuto()
            val visible = toolset.visibleTools()
            if (!sameToolSet(visible, agent.state.tools)) agent.state.tools = visible
        }
    }

    /** 清掉所有会话的全部激活（自动召回 + 手动 tool_search），切换加载策略时调用。 */
    fun clearAllToolActivations() {
        val agents = synchronized(agentToolsets) { agentToolsets.keys.toList() }
        for (agent in agents) {
            val toolset = agentToolsets[agent] ?: continue
            toolset.clearAll()
            val visible = toolset.visibleTools()
            if (!sameToolSet(visible, agent.state.tools)) agent.state.tools = visible
        }
    }

    /** 后台预热或刷新工具向量索引；未配置嵌入器时返回 false（静默，随后走关键词回退）。 */
    suspend fun warmUpToolIndex(signal: AbortSignal? = null): Boolean {
        val enabled = registry.all().filter { it.enabled }
        if (enabled.isEmpty()) return false
        val embedder = resolveToolEmbedder() ?: return false
        return toolRetriever.warmUp(enabled, embedder, signal)
    }

    private fun effectiveToolRetrievalTopK(): Int = toolRetrievalTopK.coerceIn(1, ToolRetriever.MAX_TOP_K)

    private fun isPinnedInRetrieval(reg: ToolRegistration): Boolean =
        reg.group == "skills" || reg.tool.name == "ask_question" || reg.tool.name == "get_time"

    /** 工具检索模式下始终下发的入口：ask_question / get_time / load_skill / tool_search / subagent。 */
    private fun retrievalPinnedNames(): Set<String> = buildSet {
        registry.all().forEach { if (it.enabled && isPinnedInRetrieval(it)) add(it.tool.name) }
        if (enableToolSearch) add("tool_search")
        if (enableSubagent) add("subagent")
    }

    private suspend fun resolveToolEmbedder(): ResolvedToolEmbedder? {
        val resolver = toolEmbedderResolver ?: return null
        return try {
            resolver.invoke()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AgentAbortException) {
            throw e
        } catch (e: Throwable) {
            null
        }
    }

    /** tool_search 的语义检索路径：在候选池内用向量 + 关键词混合打分，失败返回 null 回退关键词。 */
    private suspend fun semanticSearchToolCandidates(
        query: String,
        candidates: List<ToolRegistration>,
        signal: AbortSignal?,
    ): List<ToolRegistration>? {
        if (candidates.isEmpty()) return null
        val embedder = resolveToolEmbedder() ?: return null
        val enabled = registry.all().filter { it.enabled }
        if (enabled.isEmpty()) return null
        val candidateNames = candidates.mapTo(HashSet()) { it.tool.name }
        val result = toolRetriever.retrieve(
            query = query,
            registrations = enabled,
            candidates = candidateNames,
            embedder = embedder,
            topK = effectiveToolRetrievalTopK(),
            minScore = toolRetrievalMinScore,
            signal = signal,
        )
        if (result.mode != ToolRetrievalMode.HYBRID) return null
        val byName = candidates.associateBy { it.tool.name }
        return result.hits.mapNotNull { byName[it.name] }
    }

    /** 编排页提示词预览用：与真实请求一致，按当前模式与已启用工具集合拼装系统提示词分段（含该会话的人格段）。 */
    fun previewSystemPrompt(
        personaPrompt: String = "",
        chatOnly: Boolean = false,
        projectPrompt: String = "",
    ): String = resolveSystemPrompt(personaPrompt, chatOnly, projectPrompt).text

    /**
     * 静态开销体检：量出「新会话首轮」固定会发出去的字节都是谁占的——
     * 系统提示（总长 + 各分段）、常驻工具声明、按需索引与技能索引。
     * 不改变任何状态，可随时调用（编排快照页展示；单测用于防止提示词悄悄膨胀）。
     */
    fun promptBudgetReport(
        personaPrompt: String = "",
        chatOnly: Boolean = false,
        projectPrompt: String = "",
    ): PromptBudgetReport {
        // 与真实请求、编排页分段预览同口径：统一走 resolveSystemPrompt，不再按「全部已启用工具」另拼一份。
        val resolved = resolveSystemPrompt(personaPrompt, chatOnly, projectPrompt)
        val systemPrompt = resolved.text
        val sections = resolved.sections.map { PromptBudgetLine(it.id, it.content.length) }
        val enabled = registry.all().filter { it.enabled }
        fun declarationChars(tool: AgentTool): Int {
            val decl = toToolDeclaration(tool)
            return decl.name.length + decl.description.length + decl.parameters.toString().length
        }
        // 常驻 / 按需工具与 AgentToolset.visibleTools() 的真实下发口径一致：
        // - 聊天模式：只下发 chatModeRegistrations()（联网工具 + 清单内工具，browser 用精简版声明），无按需索引与技能索引；
        // - 任务模式关闭工具能力：只下发独立联网工具，同样没有按需索引与技能索引；
        // - 任务模式开启工具能力：DIRECT（检索模式下再叠加常驻入口）+ DEFERRED 按需索引。
        val toolsAllowed = modeToolsEnabled(chatOnly)
        val residents: List<Pair<String, Int>>
        val deferred: List<ToolRegistration>
        val onDemandChars: Int
        val skillsChars: Int
        when {
            chatOnly -> {
                residents = chatModeRegistrations()
                    .map { reg ->
                        val tool = if (reg.tool.name == CHAT_MODE_TOOL_NAME) {
                            chatModeBrowserTool?.takeIf { it.name == reg.tool.name } ?: reg.tool
                        } else {
                            reg.tool
                        }
                        tool to declarationChars(tool)
                    }
                    .distinctBy { it.first.name }
                    .map { it.first.name to it.second }
                deferred = emptyList()
                onDemandChars = 0
                skillsChars = 0
            }
            !toolsAllowed -> {
                residents = enabled
                    .filter { isNetworkTool(it) }
                    .distinctBy { it.tool.name }
                    .map { it.tool.name to declarationChars(it.tool) }
                deferred = emptyList()
                onDemandChars = 0
                skillsChars = 0
            }
            else -> {
                residents = enabled
                    .filter { it.exposure == ToolExposure.DIRECT || (enableToolRetrieval && isPinnedInRetrieval(it)) }
                    .distinctBy { it.tool.name }
                    .map { it.tool.name to declarationChars(it.tool) }
                deferred = enabled.filter { it.exposure == ToolExposure.DEFERRED }
                onDemandChars = onDemandToolsText().orEmpty().length
                skillsChars = skillsSectionText().length
            }
        }
        return PromptBudgetReport(
            systemPromptChars = systemPrompt.length,
            sections = sections,
            residentToolCount = residents.size,
            residentToolChars = residents.sumOf { it.second },
            residentTools = residents
                .map { PromptBudgetLine(it.first, it.second) }
                .sortedByDescending { it.chars },
            deferredToolCount = deferred.size,
            deferredToolChars = deferred.sumOf { declarationChars(it.tool) },
            onDemandIndexChars = onDemandChars,
            skillsIndexChars = skillsChars,
        )
    }

    /**
     * 新会话首条消息的请求体积估算（和真实首轮请求同口径）：
     * - [messageTokens]：`system`（[resolveSystemPrompt] 拼出的系统提示）+ `user` 两条消息按 OpenAI 兼容请求体 JSON 形态估算；
     * - [toolTokens]：[toolCount] 个随请求下发的工具声明（name + description + parameters，含 tool_search / subagent 等元工具）的估算；
     * - [total]：两者之和，即新建页聊天框下方展示的「首条消息会消耗多少 tokens」。
     * 工具集合直接用新开的 [AgentToolset] 走 [AgentToolset.visibleTools]（与真实请求同一个口径，不改变任何已有会话状态）；
     * 首轮开跑前的工具检索召回（按用户提问动态加进来的 top-k）不在此列。
     */
    fun estimateFirstRequestTokens(
        personaPrompt: String = "",
        chatOnly: Boolean = false,
        projectPrompt: String = "",
    ): FirstRequestTokenEstimate {
        val payload = firstRequestPayload(personaPrompt, chatOnly, projectPrompt)
        return FirstRequestTokenEstimate(
            messageTokens = ContextCompactor.estimateTextTokens(payload.messagesJson),
            toolCount = payload.toolCount,
            toolTokens = ContextCompactor.estimateTextTokens(payload.toolsJson),
        )
    }

    /**
     * 静态上下文前缀估算（token）：当前配置下系统提示词 + 随请求下发的全部可见工具声明，
     * 与 [createAgent] 写进转录首条 SystemMessage 的内容同源、按 [ContextCompactor.estimateTokens] 同一口径计数。
     * 供上下文用量在转录里没有 SystemMessage（重启恢复的检查点 / 分支重建的转录）时补齐估算底数，
     * 否则只算对话正文会漏掉系统提示词与工具 schema 这一大块。
     */
    fun estimateStaticContextTokens(
        personaPrompt: String = "",
        chatOnly: Boolean = false,
        projectPrompt: String = "",
    ): Int {
        ensureLoadSkillRegistered()
        val resolved = resolveSystemPrompt(personaPrompt, chatOnly, projectPrompt)
        val toolset = AgentToolset().apply {
            this.personaPrompt = personaPrompt.trim()
            this.projectPrompt = projectPrompt.trim()
            this.chatOnly = chatOnly
        }
        val tools = toolset.visibleTools()
        val system = SystemMessage(
            content = resolved.text,
            toolsAdded = if (tools.isEmpty()) null else tools.map { toToolDeclaration(it) },
        )
        return ContextCompactor.estimateTokens(listOf(system))
    }

    private class FirstRequestPayload(val messagesJson: String, val toolsJson: String, val toolCount: Int)

    private fun firstRequestPayload(
        personaPrompt: String,
        chatOnly: Boolean,
        projectPrompt: String,
    ): FirstRequestPayload {
        ensureLoadSkillRegistered()
        val resolved = resolveSystemPrompt(personaPrompt, chatOnly, projectPrompt)
        val toolset = AgentToolset().apply {
            this.personaPrompt = personaPrompt.trim()
            this.projectPrompt = projectPrompt.trim()
            this.chatOnly = chatOnly
        }
        val tools = toolset.visibleTools()
        val messages = buildJsonArray {
            add(
                buildJsonObject {
                    put("role", "system")
                    put("content", resolved.text)
                },
            )
            add(
                buildJsonObject {
                    put("role", "user")
                    put("content", "")
                },
            )
        }
        val toolsJson = if (tools.isEmpty()) {
            ""
        } else {
            buildJsonArray {
                for (tool in tools) {
                    add(
                        buildJsonObject {
                            put("type", "function")
                            put(
                                "function",
                                buildJsonObject {
                                    put("name", tool.name)
                                    put("description", tool.description)
                                    put("parameters", tool.parameters)
                                },
                            )
                        },
                    )
                }
            }.toString()
        }
        return FirstRequestPayload(messages.toString(), toolsJson, tools.size)
    }

    private fun personaSections(personaPrompt: String): List<PromptSectionView> {
        val text = personaPrompt.trim()
        if (text.isEmpty()) return emptyList()
        return listOf(PromptSectionView(id = "persona", priority = 35, title = "Persona", content = text))
    }

    /** 项目指令段：排在人格段之后（priority 85），项目内会话始终带上项目名 / 工作目录 / 项目指令。 */
    private fun projectSections(projectPrompt: String): List<PromptSectionView> {
        val text = projectPrompt.trim()
        if (text.isEmpty()) return emptyList()
        return listOf(PromptSectionView(id = "project", priority = 85, title = "Project", content = text))
    }

    /**
     * 提示词分段（browser/terminal/kb/display 等）按「所有已启用的工具」判断，不看本轮召回/激活结果：
     * 工具激活与检索只改变请求里的 tools 列表并在 transcript 追加增量，不再改写 system prompt。
     * 系统提示是提示缓存的最前缀，必须跨轮保持稳定，否则每轮整段历史都会以全价重新预填充。
     */
    private fun enabledPromptToolNames(): Set<String> =
        registry.all().filter { it.enabled }.mapTo(HashSet()) { it.tool.name }

    /**
     * 聊天模式当前实际可下发的工具注册项：
     * - 联网工具（网络搜索 / 内置浏览器，见 [networkToolGroups]）：已启用就下发，独立于「工具能力」开关和
     *   「聊天模式工具」清单，工具能力关闭时也保留；内置浏览器另受 [chatModeWebEnabled] 约束。
     * - 其余工具：仅在「工具能力」开启且名字在 [chatModeToolNames] 清单里时下发。
     */
    private fun chatModeRegistrations(): List<ToolRegistration> {
        val allowed = chatModeToolNames()
        val toolsAllowed = modeToolsEnabled(true)
        return registry.all().filter { reg ->
            if (!reg.enabled || reg.group in chatModeDisabledGroups) return@filter false
            if (reg.tool.name == CHAT_MODE_TOOL_NAME && !chatModeWebEnabled()) return@filter false
            isNetworkTool(reg) || (toolsAllowed && reg.tool.name in allowed)
        }
    }

    private fun chatModeVisibleToolNames(): List<String> =
        chatModeRegistrations().map { it.tool.name }.distinct()

    /** 该工具是否属于独立于「工具能力」开关的联网工具组（网络搜索 / 内置浏览器）。 */
    private fun isNetworkTool(reg: ToolRegistration): Boolean = reg.group in networkToolGroups

    /** 独立联网能力里当前已启用的工具名（关闭「工具能力」时用于系统提示分段门槛）。 */
    private fun enabledNetworkPromptToolNames(): Set<String> =
        registry.all().filter { it.enabled && isNetworkTool(it) }.mapTo(HashSet()) { it.tool.name }

    /**
     * 解析当前模式下系统提示词的实际组成（真实请求、编排页「提示词分段」与「拼装预览」共用这一份结果）：
     * - [ResolvedSystemPrompt.sections]：真正拼进系统提示词的分段，按 priority 排序（含 persona / Chat mode / Tools 等额外注入段）；
     * - [ResolvedSystemPrompt.skipped]：已注册但本次没有参与拼装的分段及原因；
     * - [ResolvedSystemPrompt.text]：严格按 sections 拼出的系统提示词正文，与真实请求逐字节一致。
     */
    fun resolveSystemPrompt(
        personaPrompt: String = "",
        chatOnly: Boolean = false,
        projectPrompt: String = "",
        /** 会话级分段覆盖（段 id → 正文，见 [AgentToolset.promptOverrides]）：命中的分段用覆盖正文拼装。 */
        sectionOverrides: Map<String, String> = emptyMap(),
        /** 会话级强制任务模式工具表（见 [AgentToolset.forceTaskTools]）：忽略任务模式「工具能力」关闭开关。 */
        forceTaskTools: Boolean = false,
    ): ResolvedSystemPrompt {
        val registered = applySectionOverrides(promptBuilder.snapshot(), sectionOverrides)
        val toolsEnabled = forceTaskTools || modeToolsEnabled(chatOnly)
        // 任务模式关闭「工具能力」：保留核心四层与人格，去掉依赖普通工具的段，并明确说明当前没有普通工具；
        // 独立于工具开关的联网能力（网络搜索 / 内置浏览器）不受影响，按自己的开关保留联网指引。
        if (!chatOnly && !toolsEnabled) {
            val networkVisible = enabledNetworkPromptToolNames()
            val sections = registered
                .filter { it.id != "skills" && it.id != "tools_on_demand" }
                .filter { it.content.isNotEmpty() && it.matches(networkVisible) }
                .plus(toolsDisabledSection(networkVisible))
                .plus(personaSections(personaPrompt))
                .plus(projectSections(projectPrompt))
                .sortedBy { it.priority }
            val skipped = registered.mapNotNull { section ->
                when {
                    section.id == "skills" || section.id == "tools_on_demand" -> section.skip("工具能力关闭")
                    section.content.isEmpty() -> section.skip("空段")
                    !section.matches(networkVisible) -> section.skip("需要工具：${section.requiresTools.joinToString(" / ")}（工具能力关闭）")
                    else -> null
                }
            }
            return ResolvedSystemPrompt(sections, skipped, joinSections(sections))
        }
        if (!chatOnly) {
            val visible = enabledPromptToolNames()
            val sections = (registered.filter { it.content.isNotEmpty() && it.matches(visible) } +
                personaSections(personaPrompt) + projectSections(projectPrompt))
                .sortedBy { it.priority }
            val skipped = registered.mapNotNull { section ->
                when {
                    section.content.isEmpty() -> section.skip("空段")
                    !section.matches(visible) -> section.skip("需要工具：${section.requiresTools.joinToString(" / ")}")
                    else -> null
                }
            }
            return ResolvedSystemPrompt(sections, skipped, joinSections(sections))
        }
        // 聊天模式：最简化提示词——只有一句身份 + 人格 + Chat mode 说明；
        // 原则 / 风格 / 边界 / 输入容错 / 技能与工具索引等智能体长提示一律不带，尽量省 token。
        // 工具能力关闭时 [chatModeRegistrations] 只保留联网工具（网络搜索 / 内置浏览器）。
        val availableChatTools = chatModeVisibleToolNames()
        val modeGuide = if (availableChatTools.isNotEmpty()) {
            val names = availableChatTools.joinToString(", ") { "`$it`" }
            buildString {
                append("Tools available in this chat: $names. Use them when the user's request needs them; ")
                append("never call or pretend to call any other tool.")
                if (CHAT_MODE_TOOL_NAME in availableChatTools) {
                    append(" `browser` is the built-in browser panel beside the chat: use it for live web info ")
                    append("(news, prices, recent facts) or when the user asks you to search or read a page, and cite the source URL when you use web content.")
                }
            }
        } else {
            "This conversation is in chat mode: no tools are available. Don't call or pretend to call any tool; " +
                "answer in plain text from the conversation and what you already know."
        }
        val sections = buildList {
            add(PromptSectionView(id = "identity", priority = 0, title = null, content = corePrompts.chatIdentity.trim()))
            addAll(personaSections(personaPrompt))
            addAll(projectSections(projectPrompt))
            chatModePromptSections?.invoke()?.forEach { add(it) }
            add(PromptSectionView(id = "chat_only", priority = 95, title = "Chat mode", content = modeGuide))
        }
            .sortedBy { it.priority }
            .filter { it.content.isNotEmpty() }
        val activeIds = sections.mapTo(HashSet()) { it.id }
        val skipped = registered.filter { it.id !in activeIds }.map { it.skip("聊天模式不拼装") }
        return ResolvedSystemPrompt(sections, skipped, joinSections(sections))
    }

    private fun PromptSectionView.skip(reason: String): PromptSectionSkip =
        PromptSectionSkip(id = id, priority = priority, title = title, reason = reason)

    /** 用会话级覆盖正文替换同 id 分段的正文（见 [AgentToolset.promptOverrides]）；没有覆盖时原样返回。 */
    private fun applySectionOverrides(
        sections: List<PromptSectionView>,
        overrides: Map<String, String>,
    ): List<PromptSectionView> {
        if (overrides.isEmpty()) return sections
        return sections.map { section ->
            val replacement = overrides[section.id] ?: return@map section
            section.copy(content = replacement)
        }
    }

    private fun toolsDisabledSection(networkToolNames: Set<String> = emptySet()): PromptSectionView {
        val content = if (networkToolNames.isEmpty()) {
            "Tools are turned off for this conversation: no tools are available. Don't call, pretend to call or mention any tool; " +
                "answer in plain text from the conversation and what you already know."
        } else {
            val names = networkToolNames.sorted().joinToString(", ") { "`$it`" }
            "Tools are turned off for this conversation except network access: only $names are available. " +
                "Don't call, pretend to call or mention any other tool; answer in plain text otherwise."
        }
        return PromptSectionView(
            id = "tools_disabled",
            priority = 95,
            title = "Tools",
            content = content,
        )
    }

    /** 拼装唯一格式：有小标题的段写成 `## 标题\n正文`，没有小标题的段直接写正文，段间空一行。 */
    private fun joinSections(sections: List<PromptSectionView>): String =
        sections
            .filter { it.content.isNotEmpty() }
            .joinToString("\n\n") { section ->
                if (section.title.isNullOrBlank()) section.content else "## ${section.title}\n${section.content}"
            }

    /**
     * 子代理系统提示：子代理前言 + 核心层（principles / style / boundaries）+ app 层按 [available] 实际工具生成的产品政策段。
     * 不继承人格、Vapor 身份、输入容错、语音政策、技能与按需索引——子代理只对父代理给的任务负责；
     * 但它手里的工具必须带着与主代理一致的原则、边界、隐私和手机操作规则，且每条政策只提及它实际拿到的工具。
     */
    private fun buildSubagentSystemPrompt(available: Set<String>): String {
        val sections = ArrayList<PromptSectionView>()
        sections += PromptSectionView(
            id = "subagent",
            priority = 0,
            title = null,
            content = SubagentTool.DEFAULT_SYSTEM_PROMPT,
        )
        val coreIds = setOf("principles", "style", "boundaries")
        promptBuilder.snapshot()
            .filter { it.id in coreIds && it.content.isNotEmpty() }
            .forEach { sections += it }
        subagentPromptSections?.invoke(available)
            ?.filter { it.content.isNotEmpty() && it.matches(available) }
            ?.forEach { sections += it }
        return joinSections(sections.sortedBy { it.priority })
    }

    private fun buildSystemPrompt(
        personaPrompt: String = "",
        chatOnly: Boolean = false,
        projectPrompt: String = "",
        sectionOverrides: Map<String, String> = emptyMap(),
        forceTaskTools: Boolean = false,
    ): String = resolveSystemPrompt(personaPrompt, chatOnly, projectPrompt, sectionOverrides, forceTaskTools).text

    /**
     * 默认分段只注册一次（构造时）：核心四层 + 技能索引 + 按需工具索引 + 人格。
     * 内容按需读取当前状态（技能/工具启停变化后重新 build 即生效），分段字段本身跨轮稳定，保护前缀缓存。
     */
    private fun registerDefaultSections() {
        promptBuilder.section("identity", priority = 0) { corePrompts.identity }
        promptBuilder.section("principles", priority = 10, title = "Principles") { corePrompts.principles }
        promptBuilder.section("style", priority = 15, title = "Style") { corePrompts.style }
        promptBuilder.section("boundaries", priority = 30, title = "Boundaries") { corePrompts.boundaries }
        promptBuilder.section("skills", priority = 90, title = "Skills") { skillsSectionText() }
        promptBuilder.section("tools_on_demand", priority = 95, title = "Tools on demand") {
            onDemandToolsText().orEmpty()
        }
    }

    /**
     * 技能段：默认只给一句「按需发现」的指引，不在系统提示里常驻全部技能（名称 + 描述也不列，省 token）。
     * 模型用 tool_search 按关键词找技能（命中只回名称 + 一行简述），再用 load_skill 取正文；
     * 只有关闭 tool_search 时才回退为完整技能索引——否则模型没有任何途径知道有哪些技能。
     */
    private fun skillsSectionText(): String {
        if (skills.enabled().isEmpty()) return ""
        ensureLoadSkillRegistered()
        // 技能目录非空但 load_skill 被用户关掉：不再让模型去调一个不可用工具（否则就是幽灵指令）。
        if (registry.registration(LOAD_SKILL_TOOL_NAME)?.enabled != true) return ""
        if (!enableToolSearch) {
            return "Load a skill's full instructions with load_skill before using it:\n${skills.indexText()}"
        }
        return "Skills are instruction packs loaded on demand: when a task may match one, call tool_search with a short keyword to find it, then load_skill(name) for its full instructions."
    }

    /**
     * 按需工具池的稳定索引（按分组）：每项是 `name(必填参数, …)` 的紧凑签名。
     * 只随工具注册/启用开关变化，不随本轮召回或 tool_search 激活而增减，避免 system prompt 字节变化破坏前缀缓存。
     * 索引必须带必填参数名：模型会直接按名字调用未下发 schema 的工具，没有参数名就只能靠猜
     * （例如把 compose_sms 的 number/body 猜成 address/text，直接被参数校验打回）。
     * 可选参数名不进索引（省略为 `…`），完整参数表由 tool_search 返回：索引每轮都在，省下的字节是纯收益。
     */
    private fun onDemandToolsText(): String? {
        val hidden = registry.all().filter { it.enabled && it.exposure == ToolExposure.DEFERRED }
        if (hidden.isEmpty()) return null
        val lines = hidden.groupBy { it.group }.map { (group, regs) ->
            "- $group: ${regs.joinToString(", ") { toolSignature(it.tool, requiredOnly = true) }}"
        }
        val notation = "Each entry is name(required parameters, …) — optional parameters are omitted and marked by …; " +
            "int / number / bool / array / object show the type (no type means string); use these exact parameter names."
        val notationWithDetail = "$notation tool_search returns the full parameter list."
        val lead = when {
            enableToolSearch && enableToolRetrieval ->
                "More tools are available than the schemas loaded above. The default way to reach one is tool_search: call it " +
                    "with a short keyword to load the full schema and description, then call the tool. Some tools are " +
                    "auto-retrieved for each message; the rest are listed below by group. A tool whose exact parameter " +
                    "names you already know may also be called directly by name and loads on first use. $notationWithDetail"
            enableToolSearch ->
                "More tools are available than the schemas loaded above. The default way to reach one is tool_search: call it " +
                    "with a short keyword to load the full schema and description, then call the tool. The rest are listed " +
                    "below by group. A tool whose exact parameter names you already know may also be called directly by name " +
                    "and loads on first use. $notationWithDetail"
            enableToolRetrieval ->
                // tool_search 已关闭但仍在按检索索引：只能按名字直接调用（首调即加载）。
                "More tools are available than the schemas loaded above; some are auto-retrieved for each message. " +
                    "The rest are listed below by group: call one by its exact name with its listed parameters and it loads " +
                    "and runs on first use. $notation"
            else ->
                "More tools are available than the schemas loaded above: the rest are listed below by group. Call one by " +
                    "its exact name with its listed parameters and it loads and runs on first use. $notation"
        }
        return lead + "\n" + lines.joinToString("\n")
    }

    private fun sameToolSet(left: List<AgentTool>, right: List<AgentTool>): Boolean {
        if (left.size != right.size) return false
        val rightByName = right.associateBy { it.name }
        return left.all { tool ->
            val other = rightByName[tool.name] ?: return@all false
            toToolDeclaration(tool) == toToolDeclaration(other)
        }
    }

    init {
        // 构造时一次性注册默认分段（核心四层 + Skills + Tools on demand）；之后只按需替换/追加。
        registerDefaultSections()
    }

    companion object {
        /** 聊天模式的内置浏览器工具名：沿用精简版 chatModeBrowserTool，并受 chatModeWebEnabled 约束。 */
        const val CHAT_MODE_TOOL_NAME = "browser"

        /** 技能加载工具名（懒注册与提示词门槛共用）。 */
        const val LOAD_SKILL_TOOL_NAME = "load_skill"
    }
}
