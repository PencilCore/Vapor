// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.ContentBlock
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ThinkingContent
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.core.getCurrentSystemMessage
import com.pencilcore.vapor.core.getCurrentTools
import java.util.WeakHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Transcript compaction used through vapor-core's `transformContext` hook.
 *
 * 每次请求模型前都会经过这里（一轮多步工具循环里同一会话的每一步都会调用）：
 *
 * 1. **旧工具输出瘦身**：较早的工具结果只保留开头一小段 + 省略提示，并去掉其中的截图
 *    （provider 本来也只发最近两张工具截图）；最近 [keepRecentToolResults] 条保持完整。
 *    只作用于本次请求的上下文视图，不写回 transcript，也不影响界面展示。
 * 2. **滚动摘要**：估算 token 超过 [maxTokens] 时，把较早的消息压成一条摘要、保留最近
 *    [keepRecentMessages] 条（同时受 [keepRecentTokenBudget] 约束，最近消息太大时窗口自动收窄）。
 *    窗口边界永远不会落在孤立的 ToolResultMessage 上（会把发起该调用的 assistant 一起保留，
 *    避免 OpenAI 协议下出现没有前序 tool_calls 的 role=tool 消息）。
 *    传入会话 [key] 时摘要结果按会话缓存：
 *    - 缓存的摘要若已覆盖旧消息、且「摘要 + 未覆盖消息」仍在上限内，直接复用，**不再调用模型**；
 *    - 只有视图再次超限时才把摘要边界向前推进，并只把「新增对话」连同已有摘要交给
 *      [summarize] 做增量合并，避免长会话每走一步都重复摘要同一段历史；
 *    - 缓存视图超限时按「system + 摘要之后剩余多少预算」动态收窄最近窗口，而不是死守固定预算。
 *    不传 [key] 时保持一次性压缩语义（供测试 / 预览使用）。
 *
 * token 估算（[estimateTextTokens]）按 CJK 字 1 token、其余字符 4 字 1 token 计，
 * 图片按 [IMAGE_BLOCK_TOKENS] 计——这些值只用于压缩阈值判断，不是计费口径。
 */
class ContextCompactor(
    /** 触发摘要的 token 阈值；跟随模型上下文窗口动态调整（见 ChatViewModel.compactionBudgetFor），也可在编排页自定义。 */
    var maxTokens: Int,
    /** 压缩时保留的最近消息条数（「保留最近轮次」，至少保留最尾 1 条）：可在编排页调整。 */
    var keepRecentMessages: Int = 6,
    /** 生成摘要：`older` 为本次需要覆盖的消息（增量模式下只含新增部分），`previousSummary` 为已有摘要（没有则 null）。 */
    private val summarize: suspend (older: List<AgentMessage>, previousSummary: String?) -> String,
    /** 最近多少条工具结果保持原样，更早的按 [olderToolHeadChars] 截断并去掉图片。默认 2；保留越多每一步 prompt 越大。 */
    var keepRecentToolResults: Int = DEFAULT_KEEP_RECENT_TOOL_RESULTS,
    /** 旧工具输出瘦身的保留开头字符数。 */
    private val olderToolHeadChars: Int = DEFAULT_OLDER_TOOL_HEAD_CHARS,
    /**
     * 最近消息窗口的 token 预算上限：在 [keepRecentMessages] 的条数上限之内，从最新一条往前保留，
     * 超出预算就提前收窄窗口（至少保留最后 1 条）。0 表示只按条数限制。
     */
    private val keepRecentTokenBudget: Int = DEFAULT_KEEP_RECENT_TOKEN_BUDGET,
    /**
     * 可中止、带会话 id 的摘要实现（自动压缩走这条）：传 AbortSignal 让用户点停止能中断
     * 摘要请求；sessionId 供需要会话路由的网关做提示缓存归属。非 null 时优先于 [summarize]。
     */
    private val summarizeWithContext: (suspend (List<AgentMessage>, String?, AbortSignal?, String?) -> String)? = null,
) {
    /**
     * 自动压缩总开关（编排页 → 上下文压缩 可关）：
     * 关闭后不再自动把旧消息摘要成一条（旧工具输出瘦身仍生效），手动「立即压缩上下文 / /compact」照常可用。
     */
    var autoCompact: Boolean = true
    private class SummaryState(
        val covered: List<AgentMessage>,
        val summary: String,
    )

    /** 已批量裁剪过的旧工具结果 id（按顺序）；同一会话后续请求保持同样的裁剪形状，前缀缓存不失效。 */
    private class PruneState(val prunedIds: List<String>)

    private val stateLock = Any()
    private val states = WeakHashMap<Any, SummaryState>()
    private val pruneStates = WeakHashMap<Any, PruneState>()
    /** 每个会话 key 发生过多少次「批量裁剪旧工具结果」（形状真的变了才计数），供显示层判断界面树增量基线是否仍有效。 */
    private val pruneCounts = WeakHashMap<Any, Int>()
    private val summaryLocks = WeakHashMap<Any, Mutex>()
    /** 每个会话 key 累计写入 / 采用摘要的次数（新开会话建议据此判断「本会话已压缩过」）。 */
    private val compactionCounts = WeakHashMap<Any, Int>()

    /** 某个会话 key 的上下文压缩次数；没有压缩过返回 0。 */
    fun compactionCount(key: Any): Int = synchronized(stateLock) { compactionCounts[key] ?: 0 }

    /** 某个会话 key 批量裁剪过旧工具结果的次数（每次裁剪都会把较早的工具输出截断，早先附带的界面树/截图随之失效）。 */
    fun pruneCount(key: Any): Int = synchronized(stateLock) { pruneCounts[key] ?: 0 }

    private fun recordCompactionLocked(key: Any) {
        compactionCounts[key] = (compactionCounts[key] ?: 0) + 1
    }

    /**
     * 把多条 SystemMessage（首条完整系统提示 + 若干只带工具增量的空消息）折叠成一条等效头消息：
     * 正文按顺序拼接、sections 合并、toolsAdded 为按增量回放后的当前工具集（[getCurrentSystemMessage] 口径）。
     * 只作用于本次请求视图，不改写转录；provider 本来也把所有 SystemMessage 合并成一条 system prompt，
     * 这里提前收敛，避免每步重复回放越来越长的增量链。
     */
    private fun collapseSystemDeltas(messages: List<AgentMessage>): List<AgentMessage> {
        val systems = messages.filterIsInstance<SystemMessage>()
        if (systems.size <= 1) return messages
        val merged = getCurrentSystemMessage(systems) ?: return messages
        val rest = messages.filterNot { it is SystemMessage }
        return listOf(merged) + rest
    }

    suspend fun compact(messages: List<AgentMessage>): List<AgentMessage> = compact(messages, null)

    suspend fun compact(messages: List<AgentMessage>, key: Any?): List<AgentMessage> =
        compact(messages, key, signal = null, sessionId = null)

    suspend fun compact(
        messages: List<AgentMessage>,
        key: Any?,
        signal: AbortSignal?,
        sessionId: String? = null,
    ): List<AgentMessage> {
        if (maxTokens <= 0) return collapseSystemDeltas(messages)
        var slim = if (key == null) {
            pruneOldToolResults(messages)
        } else {
            // 提示缓存要求历史消息前缀逐字节一致：不能每来一条新工具结果就滑动裁掉一条旧结果。
            // 批量裁剪（攒够一批才裁一次，裁过的一直保持裁过的视图），中间多步前缀完全不变。
            pruneOldToolResultsBatched(messages, key, force = false)
        }
        // 多轮工具循环会在转录尾部累积一串只带 toolsAdded/toolsRemoved 的空 SystemMessage 增量；
        // 请求视图里把它们折叠成一条「当前完整系统提示 + 当前工具集」的头消息，避免增量消息永久堆积。
        slim = collapseSystemDeltas(slim)
        if (estimateTokens(slim) > maxTokens && key != null) {
            // 预算吃紧时一次性多裁几条（留出后续几步余量），仍然避免每步滑一条，也尽量不触发摘要重写。
            slim = collapseSystemDeltas(pruneOldToolResultsBatched(messages, key, force = true))
        }
        if (estimateTokens(slim) <= maxTokens) return slim
        // 关闭自动压缩：只保留旧工具输出瘦身，不再把旧消息摘要成一条（上下文继续增长，由用户手动压缩）。
        if (!autoCompact) return slim

        val systemMessages = slim.filterIsInstance<SystemMessage>()
        val conversation = slim.filterNot { it is SystemMessage }
        if (conversation.size <= 1) return slim
        if (key == null) return compactOnce(systemMessages, conversation, signal, sessionId)

        val lock = synchronized(stateLock) {
            summaryLocks.getOrPut(key) { Mutex() }
        }
        return lock.withLock {
            val cached = synchronized(stateLock) { states[key] }?.takeIf { prefixMatches(conversation, it.covered) }
            if (cached != null) {
                val coveredCount = cached.covered.size
                val cachedSummaryMessage = summaryMessage(cached.summary)
                val cachedView = systemMessages + cachedSummaryMessage +
                    conversation.subList(coveredCount, conversation.size)
                if (estimateTokens(cachedView) <= maxTokens) return@withLock cachedView

                // 缓存视图仍超限：按「system + 已有摘要之后还剩多少 token」动态收窄最近窗口，
                // 避免 system/摘要本身较大时一直卡在固定预算上、上下文持续高于阈值。
                val baseTokens = estimateTokens(systemMessages) + estimateMessageTokens(cachedSummaryMessage)
                val remaining = (maxTokens - baseTokens - BUDGET_SAFETY_TOKENS).coerceAtLeast(0)
                val budget = postCompactionRecentBudget(remaining)
                // budget<=0 也要把最近窗口压到只剩最后 1 条，而不是当成「无预算限制」。
                val rawBoundary = recentWindowStart(conversation, coveredCount, budget.coerceAtLeast(1))
                val boundary = safeRecentWindowStart(conversation, rawBoundary, coveredCount)
                if (boundary <= coveredCount) return@withLock cachedView
                val delta = conversation.subList(coveredCount, boundary)
                val summaryText = trySummarize(delta, cached.summary, signal, sessionId)
                    ?: return@withLock cachedView
                synchronized(stateLock) {
                    states[key] = SummaryState(conversation.subList(0, boundary).toList(), summaryText)
                    recordCompactionLocked(key)
                }
                return@withLock systemMessages + summaryMessage(summaryText) +
                    conversation.subList(boundary, conversation.size)
            }

            val rawBoundary = recentWindowStart(conversation, 0, postCompactionRecentBudget(keepRecentTokenBudget))
            val boundary = safeRecentWindowStart(conversation, rawBoundary, 0)
            // 最近窗口本身就占满预算、摘要边界无法前进：保持原样。
            if (boundary <= 0) return@withLock slim
            val delta = conversation.subList(0, boundary)
            val summaryText = trySummarize(delta, null, signal, sessionId) ?: return@withLock slim
            synchronized(stateLock) {
                states[key] = SummaryState(conversation.subList(0, boundary).toList(), summaryText)
                recordCompactionLocked(key)
            }
            systemMessages + summaryMessage(summaryText) + conversation.subList(boundary, conversation.size)
        }
    }

    /**
     * 手动压缩（/compact、上下文面板按钮）的拆分：先用与自动压缩相同的最近窗口规则
     * （条数 + token 预算 + 工具调用边界）拆出「要摘要的旧消息」与「保留的最近消息」。
     * 手动压缩不受「上下文还短 / 保留条数占满」限制：常规窗口切不出旧消息时，
     * 退回到只保留最后 1 条（连同它依赖的 tool-call 块），其余全部拿去摘要。
     * 只有 1 条消息、或工具调用边界使最后一条无法单独保留时，第一项为空。
     */
    fun splitForManualCompaction(conversation: List<AgentMessage>): Pair<List<AgentMessage>, List<AgentMessage>> {
        if (conversation.size <= 1) return emptyList<AgentMessage>() to conversation
        val rawBoundary = recentWindowStart(conversation, 0, keepRecentTokenBudget)
        val boundary = safeRecentWindowStart(conversation, rawBoundary, 0)
        if (boundary in 1 until conversation.size) {
            return conversation.subList(0, boundary).toList() to conversation.subList(boundary, conversation.size).toList()
        }
        // 上下文很短（消息数 <= 保留条数，或全在 token 预算内）也响应用户的手动压缩请求：至少保留最后 1 条。
        val fallbackBoundary = safeRecentWindowStart(conversation, conversation.size - 1, 0)
        if (fallbackBoundary <= 0 || fallbackBoundary >= conversation.size) return emptyList<AgentMessage>() to conversation
        return conversation.subList(0, fallbackBoundary).toList() to conversation.subList(fallbackBoundary, conversation.size).toList()
    }

    /**
     * 手动压缩完成后把新摘要登记进缓存：下一次自动压缩直接复用，不再把刚压好的历史拿去摘要一遍。
     * [covered] 必须与新 transcript 去掉 SystemMessage 后的前缀一致（通常就是那条摘要 UserMessage）。
     */
    fun adoptSummary(key: Any, covered: List<AgentMessage>, summary: String) {
        val text = summary.trim()
        if (text.isEmpty()) return
        synchronized(stateLock) {
            states[key] = SummaryState(covered.toList(), text)
            recordCompactionLocked(key)
        }
    }

    private suspend fun trySummarize(
        older: List<AgentMessage>,
        previousSummary: String?,
        signal: AbortSignal? = null,
        sessionId: String? = null,
    ): String? = try {
        val text = summarizeWithContext?.invoke(older, previousSummary, signal, sessionId)
            ?: summarize(older, previousSummary)
        text?.trim()?.takeIf { it.isNotEmpty() }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        null
    }

    /** 不缓存的一次性压缩（兼容旧调用方式）。 */
    private suspend fun compactOnce(
        systemMessages: List<SystemMessage>,
        conversation: List<AgentMessage>,
        signal: AbortSignal? = null,
        sessionId: String? = null,
    ): List<AgentMessage> {
        val rawBoundary = recentWindowStart(conversation, 0, keepRecentTokenBudget)
        val boundary = safeRecentWindowStart(conversation, rawBoundary, 0)
        if (boundary <= 0) return systemMessages + conversation
        val older = conversation.subList(0, boundary).toList()
        val recent = conversation.subList(boundary, conversation.size).toList()
        val summaryText = trySummarize(older, null, signal, sessionId) ?: return systemMessages + conversation
        return systemMessages + summaryMessage(summaryText) + recent
    }

    private fun summaryMessage(summaryText: String): UserMessage = UserMessage(
        content = listOf(TextContent("$SUMMARY_PREFIX\n$summaryText")),
    )

    private fun toolResultText(message: ToolResultMessage): String =
        message.content.filterIsInstance<TextContent>().joinToString("") { it.text }

    /** 缓存摘要覆盖的消息是否仍是当前对话的前缀（分支切换 / 编辑重发 / 回退后会失配）。 */
    private fun prefixMatches(conversation: List<AgentMessage>, covered: List<AgentMessage>): Boolean {
        if (covered.size > conversation.size) return false
        for (index in covered.indices) {
            val current = conversation[index]
            val old = covered[index]
            if (current == old) continue
            // 旧工具结果之后被 pruneOldToolResults 截短（同一次调用，只是内容瘦身）不算前缀变化，
            // 否则每到瘦身点缓存就作废、整段历史重新摘要一遍。但内容必须确实是旧文本的前缀（或相同），
            // 同 callId 下内容被替换则视为前缀变化。
            if (current is ToolResultMessage && old is ToolResultMessage &&
                current.toolCallId == old.toolCallId && current.toolName == old.toolName
            ) {
                val currentText = toolResultText(current)
                val oldText = toolResultText(old)
                // 瘦身后的文本可能是「开头片段 + 省略提示」，比较省略提示之前的头部即可。
                val currentHead = currentText.substringBefore("\n…(Earlier tool output omitted")
                if (currentText == oldText || oldText.startsWith(currentHead)) continue
            }
            return false
        }
        return true
    }

    /**
     * 压缩触发后的「落点预算」：在 [limit]（离阈值还剩多少 token）与 [keepRecentTokenBudget] 的较小值之内，
     * 再主动留出最多 [COMPACTION_HEADROOM_TOKENS] 的余量（最多砍掉一半）。这样摘要重写后能连续走好几步
     * 都不再超限——每重写一次摘要都会多一次摘要请求，并让提示前缀变化、前缀缓存失效。
     * `keepRecentTokenBudget <= 0`（只按条数限制）时保持原语义，不做收窄。
     */
    private fun postCompactionRecentBudget(limit: Int): Int {
        if (keepRecentTokenBudget <= 0) return limit
        val capped = minOf(keepRecentTokenBudget, limit.coerceAtLeast(0))
        if (capped <= 0) return limit.coerceAtLeast(0)
        val headroom = minOf(capped / 2, COMPACTION_HEADROOM_TOKENS)
        return (capped - headroom).coerceAtLeast(1)
    }

    /**
     * 最近消息窗口的起点：最多保留 [keepRecentMessages] 条，且在 [tokenBudget]（默认
     * [keepRecentTokenBudget]）之内——从最新一条往前数，超预算就停；最后 1 条无论多大都保留，
     * 保证模型能看到最新一步。返回值不会小于 [floor]（已摘要覆盖的范围不退回）。
     */
    private fun recentWindowStart(
        conversation: List<AgentMessage>,
        floor: Int,
        tokenBudget: Int = keepRecentTokenBudget,
    ): Int {
        if (keepRecentMessages <= 0) return conversation.size
        val byCount = maxOf(conversation.size - keepRecentMessages, floor)
        if (tokenBudget <= 0) return byCount
        var start = byCount
        var tokens = 0
        var index = conversation.size - 1
        while (index >= byCount) {
            val cost = estimateMessageTokens(conversation[index])
            if (index < conversation.size - 1 && tokens + cost > tokenBudget) break
            tokens += cost
            start = index
            index--
        }
        return start
    }

    /**
     * 把窗口起点修正为合法边界：
     * - 不能从孤立的 ToolResultMessage 开始（OpenAI 协议要求 role=tool 必须紧跟带 tool_calls 的 assistant）；
     *   优先回退把发起该调用的 assistant 一起放进最近窗口；若回退会越过 [floor]（已摘要范围不退回），
     *   则把整段连续的工具结果划入摘要，从其后一条消息开始（至少保留最后一条消息）。
     */
    private fun safeRecentWindowStart(conversation: List<AgentMessage>, rawStart: Int, floor: Int): Int {
        val size = conversation.size
        val start = rawStart.coerceIn(floor, size)
        if (start >= size || conversation[start] !is ToolResultMessage) return start
        var blockStart = start
        while (blockStart > floor && conversation[blockStart] is ToolResultMessage) blockStart--
        val before = conversation.getOrNull(blockStart)
        if (blockStart > floor && before is AssistantMessage && before.toolCalls.isNotEmpty()) {
            return blockStart
        }
        var after = start
        while (after < size && conversation[after] is ToolResultMessage) after++
        // 工具结果一直延伸到末尾：不能把最新结果划进摘要，保留到 blockStart（可能是 floor，表示本次无法推进）。
        return if (after < size) after else blockStart
    }

    /**
     * 只保留最近 [keepRecentToolResults] 条工具结果全文，更早的截成「开头片段 + 省略提示」并去掉图片。
     * 无状态版本：每次按当前消息列表滑动裁剪（供无会话缓存的一次性调用 / 测试使用）。
     */
    internal fun pruneOldToolResults(messages: List<AgentMessage>): List<AgentMessage> {
        if (keepRecentToolResults < 0 || olderToolHeadChars < 0) return messages
        val toolIndices = ArrayList<Int>()
        messages.forEachIndexed { index, message ->
            if (message is ToolResultMessage && message.toolName !in PINNED_TOOL_RESULT_NAMES) toolIndices += index
        }
        if (toolIndices.size <= keepRecentToolResults) return messages
        val pruneIndices = toolIndices.subList(0, toolIndices.size - keepRecentToolResults).toHashSet()
        var changed = false
        val out = ArrayList<AgentMessage>(messages.size)
        for ((index, message) in messages.withIndex()) {
            if (index !in pruneIndices || message !is ToolResultMessage) {
                out += message
                continue
            }
            val pruned = pruneToolResultMessage(message)
            if (pruned == null) out += message else { out += pruned; changed = true }
        }
        return if (changed) out else messages
    }

    /**
     * 按会话批量、粘滞地裁剪旧工具结果：
     * - [PruneState] 记住已经裁过的工具结果 id，之后每次请求都保持同样的裁剪形状，直到下一次批量裁剪；
     * - 平时只在「未裁剪的旧工具结果」攒到超过 [keepRecentToolResults] + 3 条时一次裁完（每 4 步左右一次），
     *   不再每新增一条结果就改写历史中段导致前缀缓存失效；
     * - [force] 为预算吃紧路径：一次性多裁一些（只留约一半最近结果），换取后续几步不再触发裁剪。
     */
    private fun pruneOldToolResultsBatched(
        messages: List<AgentMessage>,
        key: Any,
        force: Boolean,
    ): List<AgentMessage> {
        if (keepRecentToolResults < 0 || olderToolHeadChars < 0) return messages
        val toolIndices = ArrayList<Int>()
        messages.forEachIndexed { index, message ->
            if (message is ToolResultMessage && message.toolName !in PINNED_TOOL_RESULT_NAMES) toolIndices += index
        }
        if (toolIndices.isEmpty()) return messages
        fun idAt(index: Int): String = (messages[index] as ToolResultMessage).toolCallId
        val previous = synchronized(stateLock) { pruneStates[key]?.prunedIds }.orEmpty()
        val availableIds = toolIndices.mapTo(HashSet()) { idAt(it) }
        val stickyIds = previous.filterTo(LinkedHashSet()) { it in availableIds }
        val stickyIndices = toolIndices.filter { idAt(it) in stickyIds }
        val unprunedIndices = toolIndices.filter { idAt(it) !in stickyIds }
        val recentTarget = if (force) (keepRecentToolResults / 2).coerceAtLeast(1) else keepRecentToolResults
        val shouldBatch = unprunedIndices.size > keepRecentToolResults + PRUNE_BATCH_SLACK
        val pruneIndices = LinkedHashSet<Int>()
        pruneIndices.addAll(stickyIndices)
        if (force || shouldBatch) {
            val cut = (unprunedIndices.size - recentTarget).coerceAtLeast(0)
            pruneIndices.addAll(unprunedIndices.subList(0, cut))
        }
        val newIds = pruneIndices.sorted().map(::idAt)
        if (newIds != previous) {
            synchronized(stateLock) {
                pruneStates[key] = PruneState(newIds)
                pruneCounts[key] = (pruneCounts[key] ?: 0) + 1
            }
        }
        if (pruneIndices.isEmpty()) return messages
        var changed = false
        val out = ArrayList<AgentMessage>(messages.size)
        for ((index, message) in messages.withIndex()) {
            if (index in pruneIndices && message is ToolResultMessage) {
                val pruned = pruneToolResultMessage(message)
                if (pruned == null) out += message else { out += pruned; changed = true }
            } else {
                out += message
            }
        }
        return if (changed) out else messages
    }

    /** 生成单条旧工具结果的瘦身副本；无需改动时返回 null。 */
    private fun pruneToolResultMessage(message: ToolResultMessage): ToolResultMessage? {
        val text = message.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
        val images = message.content.filterIsInstance<ImageContent>()
        val trimmedText = if (text.length > olderToolHeadChars + PRUNE_MIN_SAVING_CHARS) {
            // display 输出开头基本是固定图例/抬头，直接 take 只会留下没有信息量的模板行；
            // 改为优先保留动作结论、自动检查结论、弹窗/错误标记与可见文字摘要，让旧操作在裁剪后仍可追溯。
            val head = if (message.toolName == "display") {
                summarizeDisplayToolOutput(text, olderToolHeadChars)
            } else {
                text.take(olderToolHeadChars)
            }
            head +
                "\n…(Earlier tool output omitted; original was ${text.length} chars — call the tool again if you need the full content)"
        } else {
            text
        }
        if (trimmedText == text && images.isEmpty()) return null
        val parts = buildList {
            if (trimmedText.isNotBlank()) add(trimmedText)
            if (images.isNotEmpty()) add("…(Earlier tool screenshots omitted — call the tool again if needed)")
        }
        val otherBlocks = message.content.filter { it !is TextContent && it !is ImageContent }
        return message.copy(content = listOf(TextContent(parts.joinToString("\n").ifBlank { "(Earlier tool output omitted)" })) + otherBlocks)
    }

    /** display 旧工具结果的一句话回执：跳过固定图例行，保留动作/检查结论 + 少量可见文字。 */
    private fun summarizeDisplayToolOutput(text: String, budget: Int): String {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val important = lines.filter { line ->
            line.startsWith("[自动检查]") || line.startsWith("[连续执行]") ||
                line.startsWith("[动作后界面树") || line.startsWith("[界面树未变化]") ||
                line.startsWith("[重置后界面树]") || line.startsWith("[当前界面树]") ||
                line.startsWith("⚠️") || line.startsWith("⛔") ||
                line.contains("已点击") || line.contains("已输入") || line.contains("已滑动") ||
                line.contains("已等待") || line.contains("未检测到") || line.contains("界面已变化") ||
                line.contains("画面有变化") || line.contains("出现新窗口")
        }.distinct()
        val labels = Regex("「([^」]{1,24})」").findAll(text)
            .map { it.groupValues[1].trim() }
            .filterNot {
                it in setOf("文字", "输入框提示", "提示", "动作后界面树", "重置后界面树", "当前界面树", "界面树未变化") ||
                    it.startsWith("动作后界面树") || it.startsWith("重置后界面树") || it.startsWith("当前界面树")
            }
            .distinct()
            .take(4)
            .toList()
        val sb = StringBuilder("[旧工具回执·display] ")
        if (important.isEmpty()) {
            sb.append(lines.firstOrNull().orEmpty().take(140))
        } else {
            sb.append(important.take(2).joinToString(" | ") { it.take(130) })
        }
        if (labels.isNotEmpty()) sb.append("；可见文字：").append(labels.joinToString(" / "))
        return sb.toString().take(budget + 80)
    }

    companion object {
        const val DEFAULT_KEEP_RECENT_TOOL_RESULTS = 2
        /** Goal 进度/计划类工具结果永不裁剪：长任务续跑要靠它们记住目标和做到哪一步。 */
        private val PINNED_TOOL_RESULT_NAMES = setOf("create_goal", "get_goal", "update_goal")
        /** 未裁剪旧工具结果超过 keep + 这个余量时批量裁一次，避免每步滑动改写历史前缀。 */
        private const val PRUNE_BATCH_SLACK = 3
        const val DEFAULT_OLDER_TOOL_HEAD_CHARS = 240
        /** 最近消息窗口默认的 token 预算（估算值）。 */
        const val DEFAULT_KEEP_RECENT_TOKEN_BUDGET = 2500
        /** 压缩重写后主动留出的余量（总估算上限内的 token 数）：减少摘要反复重写与缓存失效。 */
        const val COMPACTION_HEADROOM_TOKENS = 2000
        /** 图片块按这个 token 数估算（一张虚拟屏截图实际约 1k 左右，远大于旧值 256）。 */
        const val IMAGE_BLOCK_TOKENS = 1000
        /** 摘要消息的统一前缀：自动与手动压缩、缓存复用、以及摘要输入过滤都依赖它。 */
        const val SUMMARY_PREFIX = "[Summary of earlier conversation]"
        /** 给摘要模型的材料上限（按字符计）。 */
        const val SUMMARY_TRANSCRIPT_MAX_CHARS = 12000
        const val SUMMARY_PREVIOUS_MAX_CHARS = 8000
        /** 单条消息进入摘要材料的字符上限，避免一条超长工具输出挤掉其余所有消息。 */
        const val SUMMARY_MESSAGE_MAX_CHARS = 2000
        const val SUMMARY_TOOL_RESULT_MAX_CHARS = 1200
        /** 计算最近窗口可用预算时预留的余量，避免贴线导致每一步都判定超限。 */
        private const val BUDGET_SAFETY_TOKENS = 64
        /** 旧工具输出去掉的字符数不足这个值时不折腾（避免省不了几个字却多出省略提示）。 */
        private const val PRUNE_MIN_SAVING_CHARS = 80

        /**
         * 粗估文本 token 数：CJK 字符（汉字/假名/全角符号/emoji 等 U+2E80 以上）按 1 字 1 token，
         * 其余（ASCII 等）按 4 字 1 token。旧实现一律 4 字 1 token，中文会被低估约 4 倍，
         * 导致压缩阈值实际 2~3 万 token 才触发。
         */
        fun estimateTextTokens(text: String): Int {
            if (text.isEmpty()) return 0
            var wide = 0
            var narrow = 0
            for (ch in text) {
                if (ch.code >= 0x2E80) wide++ else narrow++
            }
            return wide + (narrow + 3) / 4
        }

        /** 没有正文、只有字符量时的估算（系统提示 + 常驻工具声明多为英文，按 4 字符 1 token 向上取整）。 */
        fun estimateCharsTokens(chars: Int): Int = if (chars <= 0) 0 else (chars + 3) / 4

        /**
         * 估算一条消息实际会随请求发送的 token 数。
         * AssistantMessage 里的 ThinkingContent 不会被重新发回模型（OpenAI 兼容协议只回传正文与工具调用），
         * 不计入预算，避免思考一长就提前触发摘要。
         * 单条 SystemMessage 只算正文与分段：工具 schema 不在这条消息里逐条累加，
         * 由 [estimateTokens] 按最终生效的工具集统一算一次（见那里的说明）。
         */
        fun estimateMessageTokens(message: AgentMessage): Int = 4 + when (message) {
            is SystemMessage -> estimateTextTokens(systemText(message))
            is UserMessage -> message.content.sumOf { blockTokens(it) }
            is AssistantMessage -> {
                val errorTokens = message.errorMessage?.let { estimateTextTokens(it) } ?: 0
                message.content.sumOf { if (it is ThinkingContent) 0 else blockTokens(it) } + errorTokens
            }
            is ToolResultMessage -> message.content.sumOf { blockTokens(it) }
            else -> 0
        }

        private fun systemText(message: SystemMessage): String {
            val sectionsText = message.sections?.values?.filterNotNull()?.joinToString("\n").orEmpty()
            return message.content + sectionsText
        }

        /**
         * 估算整个上下文实际发送的 token 数。
         * 系统消息逐条只算正文 + 分段；工具 schema 与真实请求的 tools 字段一致，只按
         * [getCurrentTools] 解析出的**最终生效工具集**算一次——不能把每条历史 SystemMessage 的
         * toolsAdded 全累加（邀请声明的增量会随聊天↔任务模式切换、按需工具回收、开关变化不断追加），
         * 也不能忽略 toolsRemoved，否则同一份 schema 会被重复计入多遍，估算虚高、过早触发摘要。
         */
        fun estimateTokens(messages: List<AgentMessage>): Int {
            var total = 0
            for (message in messages) {
                if (message is SystemMessage) {
                    total += 4 + estimateTextTokens(systemText(message))
                } else {
                    total += estimateMessageTokens(message)
                }
            }
            val tools = getCurrentTools(messages)
            if (tools.isNotEmpty()) {
                val toolsText = tools.joinToString("\n") { tool ->
                    tool.name + "\n" + tool.description + "\n" + tool.parameters.toString()
                }
                total += estimateTextTokens(toolsText) + tools.size * 4
            }
            return total
        }

        /**
         * 把待摘要消息拼成给摘要模型的文本：**优先保留最近的消息**（新的状态、用户纠正比开头更重要），
         * 超出 [maxChars] 时只裁掉最旧的一端；单条消息也会截断，避免一条超大工具输出挤掉其余历史。
         */
        fun buildSummaryTranscript(
            messages: List<AgentMessage>,
            maxChars: Int = SUMMARY_TRANSCRIPT_MAX_CHARS,
        ): String {
            if (messages.isEmpty() || maxChars <= 0) return ""
            val picked = ArrayList<String>()
            var used = 0
            var consumed = 0
            for (index in messages.indices.reversed()) {
                val message = messages[index]
                val raw = summaryLine(message)
                if (raw.isBlank()) {
                    consumed++
                    continue
                }
                val limit = if (message is ToolResultMessage) SUMMARY_TOOL_RESULT_MAX_CHARS else SUMMARY_MESSAGE_MAX_CHARS
                val clipped = if (raw.length > limit) raw.take(limit) + "…(truncated)" else raw
                val cost = clipped.length + 1
                if (used + cost > maxChars) {
                    if (picked.isEmpty()) {
                        picked += clipped.take(maxChars)
                        consumed++
                    }
                    break
                }
                picked += clipped
                used += cost
                consumed++
            }
            val omitted = (messages.size - consumed).coerceAtLeast(0)
            val body = picked.asReversed().joinToString("\n")
            return if (omitted > 0) "($omitted earlier messages omitted due to length limits)\n$body" else body
        }

        /** 截中部保留首尾：用于压缩「已有摘要」输入，不能只留开头把「未完成 / 关键事实」切掉。 */
        fun clipMiddle(text: String, maxChars: Int): String {
            if (maxChars <= 0 || text.length <= maxChars) return text
            if (maxChars <= 16) return text.take(maxChars)
            val head = maxChars * 3 / 5
            val tail = maxChars - head
            val omitted = text.length - maxChars
            return text.take(head) + "\n…($omitted chars omitted in the middle)…\n" + text.takeLast(tail)
        }

        private fun summaryLine(message: AgentMessage): String = when (message) {
            is UserMessage -> "User: ${message.text}"
            is AssistantMessage -> buildString {
                append("Assistant: ").append(message.textContent)
                if (message.toolCalls.isNotEmpty()) {
                    append(" [tool calls: ").append(message.toolCalls.joinToString { it.name }).append("]")
                }
            }
            is ToolResultMessage -> "Tool(${message.toolName}): " +
                message.content.filterIsInstance<TextContent>().joinToString(" ") { it.text }
            else -> ""
        }

        private fun blockTokens(block: ContentBlock): Int = when (block) {
            is TextContent -> estimateTextTokens(block.text)
            is ThinkingContent -> estimateTextTokens(block.thinking)
            is ImageContent -> IMAGE_BLOCK_TOKENS
            is ToolCallContent -> estimateTextTokens(block.name + block.arguments.toString())
        }
    }
}