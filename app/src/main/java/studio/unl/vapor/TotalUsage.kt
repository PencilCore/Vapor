// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.data.UsageRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 按模型聚合的一行用量。 */
internal data class UsageModelRow(
    val model: String,
    val requests: Int,
    val input: Long,
    val output: Long,
    val cacheRead: Long,
    val cacheWrite: Long,
    val reasoning: Long,
    val durationMs: Long,
    /** 设置里该模型的价格（每百万 tokens）；未定价为 null。费用不在流水里存，由 [TotalUsage.withPrices] 套用。 */
    val price: ModelPrice? = null,
    /** 按 [price] 算出的预估费用；未定价为 null。 */
    val cost: Double? = null,
) {
    val totalTokens: Long get() = input + output
    val priced: Boolean get() = cost != null
    /** 能否按单价估算：子 Agent / 工具消耗行没有独立单价，不算「未定价模型」。 */
    val priceable: Boolean get() = !ModelPricing.isLedgerPseudoModel(model)
    val currency: String get() = price?.currency ?: ModelPricing.DEFAULT_CURRENCY
    val usage: TokenUsage get() = TokenUsage(input, output, cacheRead, cacheWrite)
    val unitSummary: String get() = if (priceable) ModelPricing.unitSummary(price) else "子 Agent / 工具消耗 · 无独立单价"
}

/** 按会话聚合的一行用量。 */
internal data class UsageConversationRow(
    val conversationId: String,
    val title: String,
    val current: Boolean,
    val lastTimestamp: Long,
    val requests: Int,
    val input: Long,
    val output: Long,
    val cacheRead: Long,
) {
    val totalTokens: Long get() = input + output
}

/**
 * 「总用量」汇总结果：来自本机持久化的用量流水（[UsageRecord]），
 * 与当前转录是否已被压缩/改写无关，删除会话后的历史消耗也仍计入总计。
 */
internal data class TotalUsage(
    val requests: Int,
    val subagentRequests: Int,
    val subagentTokens: Long,
    val input: Long,
    val output: Long,
    val cacheRead: Long,
    val cacheWrite: Long,
    val reasoning: Long,
    val modelDurationMs: Long,
    val firstTimestamp: Long,
    val lastTimestamp: Long,
    val byModel: List<UsageModelRow>,
    val byConversation: List<UsageConversationRow>,
    val activeConversationsWithUsage: Int,
    val deletedConversationCount: Int,
    val deletedTokens: Long,
    val scopedConversationId: String?,
    /** 按币种分组的预估总费用（只含已定价模型）；价格未套用时为空。 */
    val costByCurrency: Map<String, Double> = emptyMap(),
    /** 已定价 / 未定价的模型数与清单，供页面与工具提示「去填写价格」。 */
    val pricedModelCount: Int = 0,
    val unpricedModels: List<String> = emptyList(),
) {
    val totalTokens: Long get() = input + output

    /** 缓存命中率 = 缓存读取 / 输入（输入含缓存命中部分，与上下文统计口径一致）。 */
    val cacheHitRate: Float?
        get() = if (input > 0L) (cacheRead.toFloat() / input.toFloat()).coerceIn(0f, 1f) else null

    val hasCost: Boolean get() = costByCurrency.isNotEmpty()
}

/**
 * 把设置里的模型价格套到汇总结果上：给每个模型行补价格与预估费用，并统计按币种的合计与未定价清单。
 * 价格来自设置而不是用量流水，所以每次进页面 / 改完价格都重新套一次。
 */
internal fun TotalUsage.withPrices(providers: List<ProviderProfile>): TotalUsage {
    if (byModel.isEmpty()) return this
    val rows = byModel.map { row ->
        val price = ModelPricing.priceFor(providers, row.model)
        row.copy(price = price, cost = ModelPricing.cost(row.usage, price))
    }
    val costByCurrency = rows
        .filter { it.cost != null }
        .groupBy { it.currency }
        .mapValues { (_, list) -> list.sumOf { it.cost ?: 0.0 } }
    return copy(
        byModel = rows,
        costByCurrency = costByCurrency,
        pricedModelCount = rows.count { it.cost != null },
        // 子 Agent / 工具消耗行没有独立单价，不列入「未定价模型」，避免页面与 AI 查价去查一个不存在价格的条目。
        unpricedModels = rows.filter { it.cost == null && it.priceable }.map { it.model },
    )
}

/**
 * 聚合用量流水。
 *
 * @param onlyConversationId 非空时只统计该会话（调用方已确认会话存在，或按会话 id 查询）。
 */
internal fun summarizeUsage(
    records: List<UsageRecord>,
    conversations: List<Conversation>,
    currentConversationId: String,
    onlyConversationId: String? = null,
): TotalUsage {
    val scoped = if (onlyConversationId.isNullOrEmpty()) {
        records
    } else {
        records.filter { it.conversationId == onlyConversationId }
    }
    val convById = conversations.associateBy { it.id }

    var requests = 0
    var subagentRequests = 0
    var subagentTokens = 0L
    var input = 0L
    var output = 0L
    var cacheRead = 0L
    var cacheWrite = 0L
    var reasoning = 0L
    var modelDurationMs = 0L
    var firstTimestamp = Long.MAX_VALUE
    var lastTimestamp = 0L

    val modelAcc = LinkedHashMap<String, ModelAccumulator>()
    val convAcc = LinkedHashMap<String, ConvAccumulator>()
    val deletedConvIds = HashSet<String>()
    var deletedTokens = 0L

    for (record in scoped) {
        val tokens = record.totalTokens
        if (tokens <= 0L) continue
        requests++
        input += record.input
        output += record.output
        cacheRead += record.cacheRead
        cacheWrite += record.cacheWrite
        reasoning += record.reasoning
        if (record.isSubagent) {
            subagentRequests++
            subagentTokens += tokens
        } else {
            modelDurationMs += record.durationMs
        }
        if (record.timestamp in 1 until firstTimestamp) firstTimestamp = record.timestamp
        if (record.timestamp > lastTimestamp) lastTimestamp = record.timestamp

        modelAcc.getOrPut(record.model) { ModelAccumulator(record.model) }.add(record)

        val conv = convById[record.conversationId]
        if (conv == null) {
            deletedConvIds += record.conversationId
            deletedTokens += tokens
        } else {
            val acc = convAcc.getOrPut(record.conversationId) {
                ConvAccumulator(
                    conversationId = record.conversationId,
                    title = conv.title.takeIf { it.isNotBlank() } ?: "（未命名会话）",
                    current = record.conversationId == currentConversationId,
                )
            }
            acc.add(record)
        }
    }

    val byModel = modelAcc.values
        .map { it.toRow() }
        .sortedWith(compareByDescending<UsageModelRow> { it.totalTokens }.thenBy { it.model })
    val byConversation = convAcc.values
        .map { it.toRow() }
        .sortedWith(compareByDescending<UsageConversationRow> { it.totalTokens }.thenBy { it.title })

    return TotalUsage(
        requests = requests,
        subagentRequests = subagentRequests,
        subagentTokens = subagentTokens,
        input = input,
        output = output,
        cacheRead = cacheRead,
        cacheWrite = cacheWrite,
        reasoning = reasoning,
        modelDurationMs = modelDurationMs,
        firstTimestamp = if (firstTimestamp == Long.MAX_VALUE) 0L else firstTimestamp,
        lastTimestamp = lastTimestamp,
        byModel = byModel,
        byConversation = byConversation,
        activeConversationsWithUsage = convAcc.size,
        deletedConversationCount = deletedConvIds.size,
        deletedTokens = deletedTokens,
        scopedConversationId = onlyConversationId?.takeIf { it.isNotEmpty() },
    )
}

private class ModelAccumulator(val model: String) {
    var requests = 0
    var input = 0L
    var output = 0L
    var cacheRead = 0L
    var cacheWrite = 0L
    var reasoning = 0L
    var durationMs = 0L

    fun add(record: UsageRecord) {
        requests++
        input += record.input
        output += record.output
        cacheRead += record.cacheRead
        cacheWrite += record.cacheWrite
        reasoning += record.reasoning
        if (!record.isSubagent) durationMs += record.durationMs
    }

    fun toRow() = UsageModelRow(
        model = model,
        requests = requests,
        input = input,
        output = output,
        cacheRead = cacheRead,
        cacheWrite = cacheWrite,
        reasoning = reasoning,
        durationMs = durationMs,
    )
}

private class ConvAccumulator(
    val conversationId: String,
    val title: String,
    val current: Boolean,
) {
    var requests = 0
    var input = 0L
    var output = 0L
    var cacheRead = 0L
    var lastTimestamp = 0L

    fun add(record: UsageRecord) {
        requests++
        input += record.input
        output += record.output
        cacheRead += record.cacheRead
        if (record.timestamp > lastTimestamp) lastTimestamp = record.timestamp
    }

    fun toRow() = UsageConversationRow(
        conversationId = conversationId,
        title = title,
        current = current,
        lastTimestamp = lastTimestamp,
        requests = requests,
        input = input,
        output = output,
        cacheRead = cacheRead,
    )
}

/**
 * 把汇总结果整理成面向模型 / 用户的文本。
 * 传 [displayCurrency] 时额外给出按展示币种换算后的合计（各币种原币种小计与模型单价保持不变）。
 */
internal fun formatTotalUsage(
    summary: TotalUsage,
    scopeTitle: String?,
    limit: Int,
    displayCurrency: String? = null,
    usdToCny: Double = 1.0,
    rateFetched: Boolean = true,
): String {
    if (summary.requests == 0) {
        return if (summary.scopedConversationId != null) {
            "该会话还没有可统计的模型用量：至少完成一次返回 usage 的模型回复后才会产生记录。"
        } else {
            "还没有可统计的模型用量：至少完成一次返回 usage 的模型回复后才会产生记录。"
        }
    }
    val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    val shortFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    val lines = ArrayList<String>()
    lines += if (summary.scopedConversationId == null) {
        "总用量（本机累计 · 全部会话）"
    } else {
        "总用量（${scopeTitle ?: "会话 ${summary.scopedConversationId}"}）"
    }
    lines += "- 总 Token：${formatUsageCount(summary.totalTokens)}（输入 ${formatUsageCount(summary.input)} / 输出 ${formatUsageCount(summary.output)}）"
    val rate = summary.cacheHitRate?.let { String.format(Locale.US, "%.1f%%", it * 100f) } ?: "—"
    lines += "- 缓存命中：${formatUsageCount(summary.cacheRead)}（命中率 $rate） · 缓存写入 ${formatUsageCount(summary.cacheWrite)} · 推理 ${formatUsageCount(summary.reasoning)}"
    val requestLine = StringBuilder("- 请求次数：${summary.requests} 次")
    if (summary.subagentRequests > 0) {
        requestLine.append("（其中子 Agent ${summary.subagentRequests} 次，消耗 ${formatUsageCount(summary.subagentTokens)} tokens，已计入总计）")
    }
    lines += requestLine.toString()
    lines += "- 模型用时：${formatUsageDuration(summary.modelDurationMs)} · 时间范围：${timeFmt.format(Date(summary.firstTimestamp))} ～ ${timeFmt.format(Date(summary.lastTimestamp))}"
    if (summary.scopedConversationId == null) {
        val cover = StringBuilder("- 覆盖会话：${summary.activeConversationsWithUsage} 个有用量记录的会话")
        if (summary.deletedConversationCount > 0) {
            cover.append("；另有 ${summary.deletedConversationCount} 个已删除会话的历史消耗 ${formatUsageCount(summary.deletedTokens)} tokens 已计入总计")
        }
        lines += cover.toString()
    }

    if (summary.byModel.isNotEmpty()) {
        lines += ""
        lines += "按模型（总 Token 降序）"
        for (row in summary.byModel) {
            val sb = StringBuilder("- ${row.model}：${formatUsageCount(row.totalTokens)}（输入 ${formatUsageCount(row.input)} / 输出 ${formatUsageCount(row.output)}")
            if (row.cacheRead > 0L) sb.append("，缓存命中 ${formatUsageCount(row.cacheRead)}")
            sb.append("） · ${row.requests} 次")
            if (row.durationMs > 0L) sb.append(" · ${formatUsageDuration(row.durationMs)}")
            if (row.cost != null) {
                sb.append(" · 约 ${ModelPricing.formatCost(row.cost, row.currency)}（${row.unitSummary}）")
            } else if (!row.priceable) {
                sb.append(" · ${row.unitSummary}")
            } else {
                sb.append(" · 未定价")
            }
            lines += sb.toString()
        }
    }

    if (summary.hasCost || summary.unpricedModels.isNotEmpty()) {
        lines += ""
        lines += "预估费用（按已定价模型的单价估算，不含未定价模型）"
        if (summary.costByCurrency.isEmpty()) {
            lines += "- 合计：还没有任何模型填写价格"
        } else {
            summary.costByCurrency.forEach { (currency, amount) ->
                lines += "- 合计（$currency）：${ModelPricing.formatCost(amount, currency)}"
            }
            val display = displayCurrency?.let { ModelPricing.normalizeCurrency(it) }?.takeIf { it.isNotEmpty() }
            if (display != null && ModelPricing.needsConversion(summary.costByCurrency, display)) {
                val total = ModelPricing.convertTotals(summary.costByCurrency, display, usdToCny) ?: 0.0
                lines += "- 按展示币种（$display）换算：约 ${ModelPricing.formatCost(total, display)}（${exchangeRateNote(usdToCny, rateFetched)}）"
            }
        }
        if (summary.unpricedModels.isNotEmpty()) {
            lines += "- 未定价模型（未计入）：${summary.unpricedModels.joinToString("、")}"
            lines += "- 可在「设置 → 模型 → 提供商 → 编辑模型」填写价格，或让模型用 vapor_get_prices / vapor_set_model_price 查价后写回。"
        }
    }

    if (summary.scopedConversationId == null && limit > 0 && summary.byConversation.isNotEmpty()) {
        val shown = summary.byConversation.take(limit)
        lines += ""
        lines += "会话排行（按总 Token，前 ${shown.size} / 共 ${summary.byConversation.size} 个）"
        shown.forEachIndexed { index, row ->
            val title = row.title.replace('\n', ' ')
            lines += "${index + 1}. ${if (row.current) "[当前] " else ""}$title · id=${row.conversationId} · ${formatUsageCount(row.totalTokens)}（输入 ${formatUsageCount(row.input)} / 输出 ${formatUsageCount(row.output)}） · ${row.requests} 次 · ${shortFmt.format(Date(row.lastTimestamp))}"
        }
    }

    lines += ""
    lines += "说明：数据来自 Vapor 本机持久化的用量流水（随回复落盘并按消息去重），只统计模型返回过 usage 的请求（含子 Agent）；上下文压缩、分支切换或删除会话都不会抹掉已消耗的用量，不含其他客户端或网页端用量。"
    return lines.joinToString("\n")
}

internal fun formatUsageCount(value: Long): String = String.format(Locale.US, "%,d", value)

internal fun formatUsageDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "0 秒"
    val totalSeconds = durationMs / 1000.0
    return when {
        totalSeconds >= 3600 -> {
            val hours = (totalSeconds / 3600).toInt()
            val minutes = ((totalSeconds % 3600) / 60).toInt()
            String.format(Locale.US, "%d 小时 %02d 分", hours, minutes)
        }
        totalSeconds >= 60 -> {
            val minutes = (totalSeconds / 60).toInt()
            val seconds = (totalSeconds % 60).toInt()
            String.format(Locale.US, "%d 分 %02d 秒", minutes, seconds)
        }
        totalSeconds >= 10 -> String.format(Locale.US, "%.0f 秒", totalSeconds)
        else -> String.format(Locale.US, "%.1f 秒", totalSeconds)
    }
}