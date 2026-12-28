// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.AgentAbortException
import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.toolSignature
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

enum class ToolExposure {
    /** Always visible to the model while enabled. */
    DIRECT,

    /** Hidden until activated (by [ToolRegistry.activateDeferred] or the `tool_search` meta-tool). */
    DEFERRED,
}

data class ToolRegistration(
    val tool: AgentTool,
    val group: String = "general",
    val exposure: ToolExposure = ToolExposure.DIRECT,
    val sensitive: Boolean = false,
    val enabled: Boolean = true,
    /** 额外的搜索关键词（例如界面层的中文别名），供 `tool_search` 匹配用。 */
    val keywords: List<String> = emptyList(),
)

/**
 * Per-agent record of which pool tools have been activated.
 * Every agent gets its own scope, so a `tool_search` call in one conversation can never
 * change which tools another conversation sees.
 *
 * 激活来源分两类：
 * - 手动激活（tool_search）：在 tool_search 命中后一直保留到闲置回收；
 * - 自动召回（工具检索）：每个用户回合整体替换，避免工具列表越滚越大。
 */
class ToolActivationScope {
    private val lock = Any()
    private val names = LinkedHashSet<String>()
    private val manualNames = HashSet<String>()
    private val autoNames = LinkedHashSet<String>()

    /** 每个已激活工具最后一次被激活或被调用的轮次，用于闲置回收。 */
    private val lastUsedTurn = mutableMapOf<String, Int>()
    /** 每个工具最后一次被模型真正调用的轮次（只由 markUsed 更新），用于下一轮保留刚用过的工具。 */
    private val lastCalledTurn = mutableMapOf<String, Int>()
    private var turn = 0

    /** 最近 [lookback] 轮里真正被调用过的自动召回工具：下一轮继续保留，避免同一个任务反复召回/搜索。 */
    fun recentlyUsedAutoNames(lookback: Int = 1): Set<String> = synchronized(lock) {
        if (lookback <= 0) return emptySet()
        autoNames.filter { name ->
            val called = lastCalledTurn[name] ?: return@filter false
            turn - called <= lookback
        }.toSet()
    }

    fun activeNames(): Set<String> = synchronized(lock) { names.toSet() }

    /** 当前由工具检索自动召回的集合（不含手动激活）。 */
    fun autoActiveNames(): Set<String> = synchronized(lock) { autoNames.toSet() }

    /** 当前由 tool_search 手动激活的集合。 */
    fun manualActiveNames(): Set<String> = synchronized(lock) { manualNames.toSet() }

    fun isActive(name: String): Boolean = synchronized(lock) { name in names }

    /** Returns true only for the first activation of [name] in this scope. */
    internal fun markActive(name: String): Boolean = synchronized(lock) {
        lastUsedTurn[name] = turn
        manualNames.add(name)
        autoNames.remove(name)
        names.add(name)
    }

    /** 用本轮检索结果整体替换自动召回集合；手动激活的工具不受影响。 */
    fun replaceAuto(namesDesired: Collection<String>) = synchronized(lock) {
        val desired = namesDesired.toSet()
        val removed = autoNames.filter { it !in desired }
        for (name in removed) {
            autoNames.remove(name)
            if (name !in manualNames) {
                names.remove(name)
                lastUsedTurn.remove(name)
                lastCalledTurn.remove(name)
            }
        }
        for (name in desired) {
            if (name in manualNames) continue
            val wasAuto = name in autoNames
            names.add(name)
            autoNames.add(name)
            // 只在首次进入自动召回集合时记录起始轮次；后续每轮重新命中不刷新，否则闲置回收永远不会生效。
            if (!wasAuto) lastUsedTurn[name] = turn
        }
    }

    /**
     * 合并式追加自动召回（提示缓存友好）：只把新命中的工具加入自动召回集合，不删除已在集合里的旧工具，
     * 总数不超过 [maxAuto]。这样同一会话里换个话题时工具表也不会整块重排/换血，已缓存的历史前缀不会全部失效；
     * 旧工具闲置回收仍由 [advanceTurn] 负责。返回本次新加入的工具名。
     */
    fun mergeAuto(namesDesired: Collection<String>, maxAuto: Int = Int.MAX_VALUE): Set<String> = synchronized(lock) {
        val added = LinkedHashSet<String>()
        val limit = maxAuto.coerceAtLeast(0)
        val desired = namesDesired.toList()
        // 本轮重新命中的自动召回工具要刷新闲置轮次，否则持续命中的工具仍会被 TTL 回收。
        for (name in desired) {
            if (name in autoNames) lastUsedTurn[name] = turn
        }
        for (name in desired) {
            if (name in manualNames || name in autoNames) continue
            if (limit <= 0) break
            if (autoNames.size >= limit) {
                // 满额时淘汰最久未用、且不在本轮命中列表里的自动召回成员，避免新命中的工具被饿死；
                // 手动激活的工具不在此列，本轮仍命中（或刚用过）的成员也不挤掉。
                val victim = autoNames
                    .filter { it !in desired }
                    .minByOrNull { lastUsedTurn[it] ?: Int.MIN_VALUE }
                    ?: break
                autoNames.remove(victim)
                names.remove(victim)
                lastUsedTurn.remove(victim)
                lastCalledTurn.remove(victim)
            }
            if (autoNames.size >= limit) break
            names.add(name)
            autoNames.add(name)
            lastUsedTurn[name] = turn
            added.add(name)
        }
        added
    }

    /** 清掉自动召回集合（手动激活保留）。 */
    fun clearAuto() = synchronized(lock) {
        val removed = autoNames.toList()
        autoNames.clear()
        for (name in removed) {
            if (name !in manualNames) {
                names.remove(name)
                lastUsedTurn.remove(name)
                lastCalledTurn.remove(name)
            }
        }
    }

    /** 标记这些工具在当前轮被调用过，重置它们的闲置计数。 */
    fun markUsed(toolNames: Collection<String>) = synchronized(lock) {
        for (name in toolNames) {
            if (name in names) {
                lastUsedTurn[name] = turn
                lastCalledTurn[name] = turn
            }
        }
    }

    /**
     * 进入下一轮：闲置超过 [ttlTurns] 轮的激活工具自动取消激活，避免长会话里激活集合只增不减。
     * [ttlTurns] <= 0 表示不回收。返回本轮被回收的工具名。
     */
    fun advanceTurn(ttlTurns: Int): List<String> = synchronized(lock) {
        turn++
        if (ttlTurns <= 0) return emptyList()
        val expired = names.filter { name -> turn - (lastUsedTurn[name] ?: turn) > ttlTurns }
        if (expired.isNotEmpty()) {
            names.removeAll(expired.toSet())
            expired.forEach {
                lastUsedTurn.remove(it)
                lastCalledTurn.remove(it)
                manualNames.remove(it)
                autoNames.remove(it)
            }
        }
        expired
    }

    fun clear() = synchronized(lock) {
        names.clear()
        manualNames.clear()
        autoNames.clear()
        lastUsedTurn.clear()
        lastCalledTurn.clear()
    }

    /** 用户在界面把工具改回「按需加载」时，立刻从已激活集合移除，避免旧会话仍直接可见。 */
    fun deactivate(name: String) = synchronized(lock) {
        names.remove(name)
        manualNames.remove(name)
        autoNames.remove(name)
        lastUsedTurn.remove(name)
        lastCalledTurn.remove(name)
    }
}

/**
 * Central tool registry: groups, enable switches, sensitivity flags and on-demand loading.
 * Activation of deferred tools is tracked per [ToolActivationScope]; a registry built without
 * a scope (tests, one-off scripts) falls back to a single default scope.
 */
class ToolRegistry {
    private val lock = Any()
    private val entries = LinkedHashMap<String, ToolRegistration>()

    /** Fallback scope used only by the scope-less overloads. */
    private val defaultScope = ToolActivationScope()

    /** 所有已发放的会话激活集合（弱引用）：切换曝光策略时同步清理，避免会话残留旧激活。 */
    private val scopes = java.util.WeakHashMap<ToolActivationScope, Boolean>()

    /** Create an isolated activation scope; pass it to the scope-aware methods for one agent. */
    fun newActivationScope(): ToolActivationScope = ToolActivationScope().also { scope ->
        synchronized(lock) { scopes[scope] = true }
    }

    fun register(
        tool: AgentTool,
        group: String = "general",
        exposure: ToolExposure = ToolExposure.DIRECT,
        sensitive: Boolean = false,
        enabled: Boolean = true,
        keywords: List<String> = emptyList(),
    ): ToolRegistry {
        synchronized(lock) {
            val previous = entries[tool.name]
            // 重新注册（例如开关切换后的同名工具）时，没显式给 keywords 就沿用旧的关键词。
            val mergedKeywords = if (keywords.isEmpty()) previous?.keywords.orEmpty() else keywords
            entries[tool.name] = ToolRegistration(tool, group, exposure, sensitive, enabled, mergedKeywords)
        }
        return this
    }

    fun unregister(name: String): Boolean = synchronized(lock) {
        entries.remove(name) != null
    }

    fun setEnabled(name: String, enabled: Boolean): Boolean = synchronized(lock) {
        val current = entries[name] ?: return false
        entries[name] = current.copy(enabled = enabled)
        true
    }

    fun setGroupEnabled(group: String, enabled: Boolean) {
        synchronized(lock) {
            for (key in entries.keys.toList()) {
                val current = entries.getValue(key)
                if (current.group == group) {
                    entries[key] = current.copy(enabled = enabled)
                }
            }
        }
    }

    fun setExposure(name: String, exposure: ToolExposure): Boolean = synchronized(lock) {
        val current = entries[name] ?: return false
        if (current.exposure == exposure) return true
        entries[name] = current.copy(exposure = exposure)
        if (exposure == ToolExposure.DEFERRED) {
            // 变成按需加载后，已激活的旧会话也要退回隐藏状态，下一次 tool_search 才能重新把它调出来。
            clearActivationEverywhereLocked(name)
        }
        true
    }

    /** 清掉所有会话作用域里对 [name] 的按需激活（自动召回 / 手动加载），不改曝光策略。 */
    fun clearActivationEverywhere(name: String) = synchronized(lock) {
        clearActivationEverywhereLocked(name)
    }

    private fun clearActivationEverywhereLocked(name: String) {
        scopes.keys.toList().forEach { it.deactivate(name) }
        defaultScope.deactivate(name)
    }

    fun all(): List<ToolRegistration> = synchronized(lock) { entries.values.toList() }

    fun registration(name: String): ToolRegistration? = synchronized(lock) { entries[name] }

    fun isSensitive(name: String): Boolean = synchronized(lock) { entries[name]?.sensitive == true }

    /**
     * 静态加载策略下的可见工具：DIRECT 常驻 + 已激活的 DEFERRED。
     * 工具检索模式下改用 [retrievedTools] 叠加编排层的常驻入口。
     */
    fun visibleTools(scope: ToolActivationScope = defaultScope): List<AgentTool> = synchronized(lock) {
        entries.values
            .filter { reg -> reg.enabled && (reg.exposure == ToolExposure.DIRECT || scope.isActive(reg.tool.name)) }
            .map { it.tool }
    }

    /** 工具检索模式下，当前被激活（自动召回或手动）的池内工具，按注册顺序返回。 */
    fun retrievedTools(scope: ToolActivationScope = defaultScope): List<AgentTool> = synchronized(lock) {
        entries.values
            .filter { reg -> reg.enabled && scope.isActive(reg.tool.name) }
            .map { it.tool }
    }

    fun deferredTools(): List<ToolRegistration> = synchronized(lock) {
        entries.values.filter { it.exposure == ToolExposure.DEFERRED }
    }

    /** Activate deferred tools by name within [scope]; returns the ones newly activated there. */
    fun activateDeferred(
        names: Collection<String>,
        scope: ToolActivationScope = defaultScope,
    ): List<ToolRegistration> = activateTools(names, scope, includeDirect = false)

    /**
     * 激活指定工具（手动 tool_search 或测试用）。
     * [includeDirect] 为 true 时不再限制 exposure：工具检索模式下 DIRECT/DEFERRED 都只是候选池。
     */
    fun activateTools(
        names: Collection<String>,
        scope: ToolActivationScope = defaultScope,
        includeDirect: Boolean = false,
    ): List<ToolRegistration> = synchronized(lock) {
        val activated = mutableListOf<ToolRegistration>()
        for (name in names) {
            val reg = entries[name] ?: continue
            if (!reg.enabled) continue
            if (reg.exposure != ToolExposure.DEFERRED && !includeDirect) continue
            if (scope.markActive(name)) activated.add(reg)
        }
        activated
    }

    fun activeDeferredNames(scope: ToolActivationScope = defaultScope): Set<String> = scope.activeNames()

    fun clearActivatedDeferred(scope: ToolActivationScope = defaultScope) = scope.clear()

    /**
     * Keyword search over enabled, not-yet-activated candidates in [scope].
     * [includeDirect] = true 时把 DIRECT 工具也纳入候选（工具检索模式下的 tool_search）。
     * An empty query lists all of them.
     */
    fun searchDeferred(
        query: String,
        scope: ToolActivationScope = defaultScope,
        includeDirect: Boolean = false,
        excludeNames: Set<String> = emptySet(),
    ): List<ToolRegistration> {
        val terms = toolQueryTopics(query)
        val candidates = synchronized(lock) {
            entries.values.filter {
                it.enabled && !scope.isActive(it.tool.name) && it.tool.name !in excludeNames &&
                    (includeDirect || it.exposure == ToolExposure.DEFERRED)
            }
        }
        if (terms.isEmpty()) return candidates
        return candidates
            .map { reg -> reg to toolKeywordScore(reg, terms) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    /**
     * 在已经激活（当前可用）的工具里按关键词找：用于 `tool_search` 没有搜到“未激活工具”时
     * 告诉模型“这些工具已经可用了，直接调用即可”，避免模型误以为工具不存在而反复搜索。
     */
    fun searchActiveDeferred(
        query: String,
        scope: ToolActivationScope = defaultScope,
        includeDirect: Boolean = false,
        excludeNames: Set<String> = emptySet(),
    ): List<ToolRegistration> {
        val terms = toolQueryTopics(query)
        if (terms.isEmpty()) return emptyList()
        val candidates = synchronized(lock) {
            entries.values.filter {
                it.enabled && scope.isActive(it.tool.name) && it.tool.name !in excludeNames &&
                    (includeDirect || it.exposure == ToolExposure.DEFERRED)
            }
        }
        return candidates
            .map { reg -> reg to toolKeywordScore(reg, terms) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    /**
     * Meta-tool the model calls to discover and activate tools.
     * Pass the scope of the agent that owns this instance; the default instance reads and
     * writes the registry's fallback scope.
     *
     * @param includeDirect 为 true 时候选包含 DIRECT 工具（工具检索模式）
     * @param excludeNames 常驻入口（tool_search / subagent / ask_question 等），不应被再次激活
     * @param semanticSearch 可选的语义检索回调：返回非空列表时优先采用；返回 null 表示不可用，回退关键词
     * @param skillSearch 可选的技能检索回调：按同一个 keyword 查匹配的技能，返回提示块（不会激活工具，技能正文另用 load_skill 读）
     */
    fun createToolSearchTool(
        scope: ToolActivationScope = defaultScope,
        includeDirect: () -> Boolean = { false },
        excludeNames: () -> Set<String> = { emptySet() },
        semanticSearch: (suspend (String, List<ToolRegistration>, AbortSignal?) -> List<ToolRegistration>?)? = null,
        skillSearch: ((String) -> String?)? = null,
    ): AgentTool = AgentTool(
        name = "tool_search",
        description = "Find and activate tools that are not loaded yet, or find matching skills (load a skill's full instructions with load_skill). " +
            "Pass a short keyword (a tool name works best); matched tools become callable from the next turn. " +
            "Already active tools can be called directly. " +
            "For several unrelated needs, issue several tool_search calls in the same turn.",
        label = "Search tools",
        parameters = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "query",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Keywords describing the capability you need")
                        },
                    )
                },
            )
            put("required", buildJsonArray { add(JsonPrimitive("query")) })
        },
    ) { _, params, signal, _ ->
        val args = params as? JsonObject ?: JsonObject(emptyMap())
        val query = (args["query"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
        if (query.isEmpty()) {
            // 空 query 绝不能退回 searchDeferred("")（那会把全部未加载工具一次性激活）。
            AgentToolResult<Any?>(
            content = listOf(TextContent("Provide keywords for the tool you want to search for (tool name or capability); no tools were loaded.")),
            )
        } else {
            val include = includeDirect()
            val excluded = excludeNames()
            val keywordMatches = searchDeferred(query, scope, includeDirect = include, excludeNames = excluded)
            val semanticMatches = if (semanticSearch != null) {
                try {
                    val candidates = searchDeferred("", scope, includeDirect = include, excludeNames = excluded)
                    semanticSearch.invoke(query, candidates, signal)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AgentAbortException) {
                    throw e
                } catch (e: Throwable) {
                    null
                }
            } else {
                null
            }
            // 限制单次激活数量，防止宽泛关键词一次把几十个工具全部塞进工具表。
            val matches = (semanticMatches?.takeIf { it.isNotEmpty() } ?: keywordMatches)
                .take(MAX_TOOL_SEARCH_RESULTS)
            val alreadyActive = searchActiveDeferred(query, scope, includeDirect = include, excludeNames = excluded)
            // 技能也按需发现：同一个关键词同时查匹配的技能（只给名称 + 一行简述，不激活任何工具）。
            val skillHints = runCatching { skillSearch?.invoke(query) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            if (matches.isEmpty()) {
                val text = when {
                    alreadyActive.isNotEmpty() -> buildString {
                        append("No unloaded tools match \"").append(query).append("\". ")
                        append("These tools are already active and callable right now — call them directly, do not search again:\n")
                        for (reg in alreadyActive) {
                            append("- ").append(toolSignature(reg.tool)).append(": ").append(briefToolSummary(reg)).append('\n')
                        }
                        if (skillHints != null) append("\n\n").append(skillHints).append('\n')
                    }.trimEnd()
                    skillHints != null -> skillHints
                    else -> "No unloaded tools match \"$query\"."
                }
                AgentToolResult<Any?>(content = listOf(TextContent(text)))
            } else {
                val activated = activateTools(matches.map { it.tool.name }, scope, includeDirect = include)
                val text = buildString {
                    append("Activated tools (available from the next turn):\n")
                    for (reg in activated) {
                        // 带上参数签名：即使模型本轮就急着按名字直接调用，也能先拿到正确的字段名。
                        append("- ").append(toolSignature(reg.tool))
                        if (activated.size <= 8) append(": ").append(briefToolSummary(reg))
                        append('\n')
                    }
                    if (alreadyActive.isNotEmpty()) {
                        append("Already active (callable right now): ")
                        append(alreadyActive.joinToString(", ") { toolSignature(it.tool) })
                    }
                    if (skillHints != null) append("\n\n").append(skillHints)
                }
                AgentToolResult<Any?>(content = listOf(TextContent(text.trimEnd())), details = null)
            }
        }
    }

    private companion object {
        /** 单次 tool_search 最多激活的工具数：对齐主流实现一次 3–5 个的口径，避免宽泛关键词一次把大量 schema 灌进上下文、整段前缀缓存失效。 */
        const val MAX_TOOL_SEARCH_RESULTS = 5
    }
}

/** tool_search 结果里的一行简述：取描述第一句并限长，完整说明由下一轮的 schema 提供。 */
internal fun briefToolSummary(reg: ToolRegistration): String {
    val raw = reg.tool.description.trim()
    if (raw.isEmpty()) return reg.tool.label ?: reg.tool.name
    return briefMeaningfulLine(raw)
}

/** 只起填充作用的双字窗口，不参与关键词命中，避免“怎么 / 一下 / 什么”蹭到工具描述。 */
private val QUERY_FILLER_BIGRAMS = setOf(
    "帮我", "帮忙", "一下", "怎么", "什么", "这个", "那个", "可以", "能不", "不能",
    "请问", "麻烦", "给我", "我想", "想要", "需要", "一个", "我的", "你的", "我们",
    "你们", "他们", "然后", "但是", "如果", "就是", "不是", "有没", "没有", "你能",
    "能否", "一些", "现在", "刚才",
)

/**
 * 把查询拆成关键词：先按空白/逗号分词；中文短语再补上 2 字滑窗，避免“读取会话历史记录”这种
 * 连写查询只能整串命中。纯填充双字窗（“一下”“什么”）会被过滤，减少靠描述蹭分的噪声。
 */
internal fun toolQueryTopics(query: String): List<String> {
    val raw = query.lowercase().split(Regex("[\\s,，、]+")).filter { it.isNotBlank() }
    val topics = LinkedHashSet<String>()
    for (term in raw) {
        topics += term
        if (term.any { it.code > 0x2E80 } && term.length > 2) {
            for (i in 0 until term.length - 1) {
                val pair = term.substring(i, i + 2)
                if (pair in QUERY_FILLER_BIGRAMS) continue
                if (pair.all { it.code > 0x2E80 || it.isLetterOrDigit() }) topics += pair
            }
        }
    }
    return topics.toList()
}

/** 关键词命中层级：数值越高越核心，用于同分排序（名字 > 别名/标签 > 分组 > 仅描述）。 */
internal object KeywordTier {
    const val NONE = 0
    const val DESCRIPTION = 1
    const val GROUP = 2
    const val LABEL = 3
    const val KEYWORDS = 4
    const val NAME = 5
}

/** 一次关键词打分：raw 为分数字面量，tier 为命中的最高层级。 */
internal data class ToolKeywordMatch(
    val raw: Double,
    val tier: Int,
)

internal fun toolKeywordMatch(reg: ToolRegistration, query: String): ToolKeywordMatch =
    toolKeywordMatch(reg, toolQueryTopics(query))

/**
 * 分层加权：工具名 +3.0、keywords 别名 +2.5、label +2.5、分组 +1.5、描述 +0.5。
 * 描述只在字面上有一两个词重合时权重压到 0.5，单靠描述命中不会越过默认阈值 0.28 的筛选。
 */
internal fun toolKeywordMatch(reg: ToolRegistration, terms: List<String>): ToolKeywordMatch {
    if (terms.isEmpty()) return ToolKeywordMatch(0.0, KeywordTier.NONE)
    val name = reg.tool.name.lowercase()
    val group = reg.group.lowercase()
    val keywords = reg.keywords.map { it.lowercase() }.filter { it.isNotBlank() }
    val label = reg.tool.label?.lowercase().orEmpty()
    val description = reg.tool.description.lowercase()
    var raw = 0.0
    var tier = KeywordTier.NONE
    for (term in terms) {
        val hitTier = when {
            name.contains(term) -> KeywordTier.NAME
            keywords.any { it.contains(term) || term.contains(it) } -> KeywordTier.KEYWORDS
            label.contains(term) -> KeywordTier.LABEL
            group.contains(term) -> KeywordTier.GROUP
            description.contains(term) -> KeywordTier.DESCRIPTION
            else -> KeywordTier.NONE
        }
        if (hitTier == KeywordTier.NONE) continue
        raw += when (hitTier) {
            KeywordTier.NAME -> 3.0
            KeywordTier.KEYWORDS, KeywordTier.LABEL -> 2.5
            KeywordTier.GROUP -> 1.5
            else -> 0.5
        }
        if (hitTier > tier) tier = hitTier
    }
    return ToolKeywordMatch(raw, tier)
}

internal fun toolKeywordScore(reg: ToolRegistration, query: String): Double =
    toolKeywordMatch(reg, query).raw

internal fun toolKeywordScore(reg: ToolRegistration, terms: List<String>): Double =
    toolKeywordMatch(reg, terms).raw