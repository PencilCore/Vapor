// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.orchestrator.ContextCompactor
import kotlinx.coroutines.delay
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.chat.rebuildTranscriptFromItems
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporPressScale
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporMono
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 上下文与用量快照：从模型转录派生，不单独存表；转录本身落在 `run_checkpoint`，
 * 所以重启后未创建 Agent 的会话也能用恢复出来的转录还原上次的用量。
 *
 * - [contextTokens]：下一次请求会带上的上下文大小。优先取最近一次带 usage 的回复的
 *   `input + output`；模型从未返回 usage 时退回 [ContextCompactor.estimateTokens] 估算。
 * - 累计指标（tokens / 用时 / 轮次）按会话内全部消息求和。
 */
data class ContextStats(
    val contextTokens: Int = 0,
    val estimated: Boolean = false,
    val turns: Int = 0,
    val steps: Int = 0,
    val toolCalls: Int = 0,
    val toolMs: Long = 0L,
    val llmMs: Long = 0L,
    val totalInput: Long = 0L,
    val totalOutput: Long = 0L,
    val totalCacheRead: Long = 0L,
    val totalCacheWrite: Long = 0L,
    val totalReasoning: Long = 0L,
    // 最近一次带 usage 的响应，用来画「上次请求构成」堆叠条
    val lastInput: Long = 0L,
    val lastCacheRead: Long = 0L,
    val lastCacheWrite: Long = 0L,
    val lastOutput: Long = 0L,
    val lastReasoning: Long = 0L,
    val lastModel: String = "",
    /** 转录里是否出现过压缩摘要（手动压缩会写入；自动压缩由编排层另行计数）。 */
    val compacted: Boolean = false,
    /**
     * 最近 3 次带 usage 的请求的缓存命中率（cacheRead / input 之和）。
     * 只有服务商确实上报过缓存字段（cacheRead 或 cacheWrite 非零）时才有值，
     * 避免不上报缓存的服务商被误判成「命中率 0%」。
     */
    val recentCacheHitRate: Float? = null,
    /** 会话累计按模型拆分：算费用时按各模型自己的单价，避免用 lastModel 的价格误算整个会话。 */
    val byModel: List<ContextModelUsage> = emptyList(),
) {
    val totalTokens: Long get() = totalInput + totalOutput
    val hasUsage: Boolean get() = totalInput > 0L || totalOutput > 0L
    val isEmpty: Boolean get() = turns == 0 && steps == 0 && toolCalls == 0 && !hasUsage

    /** 缓存命中率：最近一次请求中命中缓存的输入占全部输入（prompt_tokens 含缓存）的比例。 */
    val cacheHitRate: Float?
        get() {
            val denom = if (lastInput > 0L) lastInput else totalInput
            val hit = if (lastInput > 0L) lastCacheRead else totalCacheRead
            return if (denom > 0L) (hit.toFloat() / denom).coerceIn(0f, 1f) else null
        }

    /** 输出速度（tokens/s，按模型总用时折算）。 */
    val outputSpeed: Float?
        get() = if (llmMs > 0L && totalOutput > 0L) totalOutput * 1000f / llmMs else null
}

/** 会话内某一个模型的累计用量。 */
data class ContextModelUsage(
    val model: String,
    val requests: Int,
    val input: Long,
    val output: Long,
    val cacheRead: Long,
    val cacheWrite: Long,
    val reasoning: Long,
    val durationMs: Long,
) {
    val usage: TokenUsage get() = TokenUsage(input, output, cacheRead, cacheWrite)
}

/** 会话累计费用（按币种）与定价情况；价格来自设置，不写进转录。 */
data class ContextCost(
    val byCurrency: Map<String, Double> = emptyMap(),
    val pricedModels: List<String> = emptyList(),
    val unpricedModels: List<String> = emptyList(),
    /** 上次请求的预估费用；上次模型未定价时为 null。 */
    val lastRequestCost: Double? = null,
    val lastRequestCurrency: String = ModelPricing.DEFAULT_CURRENCY,
) {
    val hasCost: Boolean get() = byCurrency.isNotEmpty()

    /** 会话累计费用换算到展示币种（没有已定价模型时为 null）。 */
    fun totalIn(displayCurrency: String, usdToCny: Double): Double? =
        ModelPricing.convertTotals(byCurrency, displayCurrency, usdToCny)

    /** 上次请求费用换算到展示币种。 */
    fun lastRequestIn(displayCurrency: String, usdToCny: Double): Double? =
        lastRequestCost?.let { ModelPricing.convert(it, lastRequestCurrency, displayCurrency, usdToCny) }
}

/** 按设置里的模型价格算会话费用：每个模型用自己的单价，未定价的模型不进合计。 */
fun ContextStats.costWith(providers: List<ProviderProfile>): ContextCost {
    if (byModel.isEmpty() && lastModel.isBlank()) return ContextCost()
    val rows = byModel.map { row ->
        // 子 Agent / 工具消耗行没有独立单价（与总用量账本同一约定）：不参与定价，也不列入「未定价」。
        if (ModelPricing.isLedgerPseudoModel(row.model)) {
            Triple(row.model, null, null)
        } else {
            val price = ModelPricing.priceFor(providers, row.model)
            Triple(row.model, price, ModelPricing.cost(row.usage, price))
        }
    }
    val byCurrency = rows
        .filter { it.third != null }
        .groupBy { it.second?.currency ?: ModelPricing.DEFAULT_CURRENCY }
        .mapValues { (_, list) -> list.sumOf { it.third ?: 0.0 } }
    val lastPrice = ModelPricing.priceFor(providers, lastModel)
    val lastCost = ModelPricing.cost(
        TokenUsage(lastInput, lastOutput, lastCacheRead, lastCacheWrite),
        lastPrice,
    )
    return ContextCost(
        byCurrency = byCurrency,
        pricedModels = rows.filter { it.third != null }.map { it.first },
        unpricedModels = rows.filter { it.third == null && !ModelPricing.isLedgerPseudoModel(it.first) }.map { it.first },
        lastRequestCost = lastCost,
        lastRequestCurrency = lastPrice?.currency ?: ModelPricing.DEFAULT_CURRENCY,
    )
}

/** 与 UsageLedger 的伪模型命名保持一致：子 Agent 工具的结果记为「子 Agent」，其他带用量的工具记为「工具 <名字>」。 */
internal fun ledgerPseudoModelName(toolName: String): String =
    if (toolName == "subagent") "子 Agent" else "工具 $toolName"

/**
 * AgentLoop.injectInternalReminder 注入的提醒文案（重复调用警告 / 收尾指令 / 半句话续跑提醒）：
 * 它们被包成 UserMessage 写进转录，但不是用户发言，不能计入轮次。
 */
internal fun isInternalReminderText(text: String): Boolean {
    val t = text.trimStart()
    return t.startsWith("System reminder: the same tool calls have repeated") ||
        t.startsWith("Tool calls keep recurring in a ") ||
        t.startsWith("You have used exactly the same tool and arguments for ") ||
        t.startsWith("You have called only observation tools") ||
        t.startsWith("Your last reply stopped mid-sentence") ||
        t.startsWith("Your last reply only announced or described what you were about to do")
}

fun computeContextStats(messages: List<AgentMessage>): ContextStats {
    if (messages.isEmpty()) return ContextStats()
    var turns = 0
    var steps = 0
    var toolCalls = 0
    var toolMs = 0L
    var llmMs = 0L
    var totalInput = 0L
    var totalOutput = 0L
    var totalCacheRead = 0L
    var totalCacheWrite = 0L
    var totalReasoning = 0L
    var lastInput = 0L
    var lastCacheRead = 0L
    var lastCacheWrite = 0L
    var lastOutput = 0L
    var lastReasoning = 0L
    var lastModel = ""
    var lastContextTotal = -1
    var compacted = false
    var cacheReported = false
    var summaryTimestamp = 0L
    var lastUsageTimestamp = 0L
    val recentUsage = ArrayDeque<Pair<Long, Long>>() // (cacheRead, input) 最近 3 次
    // 按模型累加：费用要按各模型自己的单价算，不能只留 lastModel。
    val perModel = LinkedHashMap<String, LongArray>() // [requests, input, output, cacheRead, cacheWrite, reasoning, durationMs]

    fun addModelUsage(model: String, usage: com.pencilcore.vapor.core.Usage, durationMs: Long) {
        val key = model.ifBlank { "未知模型" }
        val bucket = perModel.getOrPut(key) { LongArray(7) }
        bucket[0] += 1
        bucket[1] += usage.input
        bucket[2] += usage.output
        bucket[3] += usage.cacheRead
        bucket[4] += usage.cacheWrite
        bucket[5] += usage.reasoning ?: 0L
        bucket[6] += durationMs
    }

    for (message in messages) {
        when (message) {
            is UserMessage -> {
                val text = message.text
                if (!compacted && text.trimStart().startsWith(ContextCompactor.SUMMARY_PREFIX)) {
                    // 压缩摘要也是 UserMessage，但它是压缩产物，不是一轮用户发言。
                    compacted = true
                    summaryTimestamp = message.timestamp
                } else if (!isInternalReminderText(text)) {
                    // AgentLoop 注入的重复调用警告 / 收尾指令 / 半句话续跑提醒同样包成 UserMessage，不计入轮次。
                    turns++
                }
            }
            is AssistantMessage -> {
                // 被中断 / 报错 / 还没真正结束的空壳消息不算一步。
                val failedStep = message.stopReason == StopReason.ERROR ||
                    message.stopReason == StopReason.ABORTED ||
                    message.stopReason == StopReason.PENDING ||
                    message.errorMessage != null
                if (!failedStep) steps++
                llmMs += message.durationMs ?: 0L
                val usage = message.usage
                if (usage.input > 0L || usage.output > 0L) {
                    totalInput += usage.input
                    totalOutput += usage.output
                    totalCacheRead += usage.cacheRead
                    totalCacheWrite += usage.cacheWrite
                    totalReasoning += usage.reasoning ?: 0L
                    lastInput = usage.input
                    lastOutput = usage.output
                    lastCacheRead = usage.cacheRead
                    lastCacheWrite = usage.cacheWrite
                    lastReasoning = usage.reasoning ?: 0L
                    lastModel = message.responseModel ?: message.model
                    addModelUsage(lastModel, usage, message.durationMs ?: 0L)
                    lastContextTotal = (usage.input + usage.output).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    lastUsageTimestamp = maxOf(lastUsageTimestamp, message.timestamp)
                    if (usage.cacheRead > 0L || usage.cacheWrite > 0L) cacheReported = true
                    recentUsage.addLast(usage.cacheRead.coerceAtLeast(0L) to usage.input.coerceAtLeast(0L))
                    while (recentUsage.size > RECENT_CACHE_WINDOW) recentUsage.removeFirst()
                }
            }
            is ToolResultMessage -> {
                toolCalls++
                toolMs += message.durationMs ?: 0L
                // 子 Agent 的用量挂在工具结果上：与气泡计数（ActiveTurn.addUsage）和总用量账本保持同一口径，
                // 计入累计与按模型统计；它不是主模型的上一次请求，不参与 lastContextTotal / 缓存命中率。
                val subUsage = message.usage
                if (subUsage != null && (subUsage.input > 0L || subUsage.output > 0L)) {
                    totalInput += subUsage.input
                    totalOutput += subUsage.output
                    totalCacheRead += subUsage.cacheRead
                    totalCacheWrite += subUsage.cacheWrite
                    totalReasoning += subUsage.reasoning ?: 0L
                    addModelUsage(ledgerPseudoModelName(message.toolName), subUsage, message.durationMs ?: 0L)
                }
            }
            else -> Unit
        }
    }

    // 手动压缩（/compact）写完的新转录 = 摘要消息 + 压缩时保留下来的最近消息：后者还带着压缩前那次请求的 usage，
    // 请求时间早于摘要消息，代表的是压缩前的大上下文，不能当「压缩后的占用」→ 丢弃该值、退回估算，
    // 等下一次新回复带上新 usage 再恢复真实值（否则压缩完数字还停在压缩前的峰值）。
    if (summaryTimestamp > 0L && lastUsageTimestamp < summaryTimestamp) lastContextTotal = -1

    val estimated = lastContextTotal < 0
    val contextTokens = if (estimated) ContextCompactor.estimateTokens(messages) else lastContextTotal
    val recentInput = recentUsage.sumOf { it.second }
    val recentCacheHitRate = if (cacheReported && recentInput > 0L) {
        (recentUsage.sumOf { it.first }.toFloat() / recentInput).coerceIn(0f, 1f)
    } else {
        null
    }
    return ContextStats(
        contextTokens = contextTokens,
        estimated = estimated,
        turns = turns,
        steps = steps,
        toolCalls = toolCalls,
        toolMs = toolMs,
        llmMs = llmMs,
        totalInput = totalInput,
        totalOutput = totalOutput,
        totalCacheRead = totalCacheRead,
        totalCacheWrite = totalCacheWrite,
        totalReasoning = totalReasoning,
        lastInput = lastInput,
        lastCacheRead = lastCacheRead,
        lastCacheWrite = lastCacheWrite,
        lastOutput = lastOutput,
        lastReasoning = lastReasoning,
        lastModel = lastModel,
        compacted = compacted,
        recentCacheHitRate = recentCacheHitRate,
        byModel = perModel.entries.map { (model, bucket) ->
            ContextModelUsage(
                model = model,
                requests = bucket[0].toInt(),
                input = bucket[1],
                output = bucket[2],
                cacheRead = bucket[3],
                cacheWrite = bucket[4],
                reasoning = bucket[5],
                durationMs = bucket[6],
            )
        },
    )
}

/** 最近缓存命中率只看最近这么多次带 usage 的请求。 */
private const val RECENT_CACHE_WINDOW = 3

/**
 * 某个会话的上下文统计来源：活的 Agent 转录 → 从 run_checkpoint 恢复的转录（进程重启 /
 * 会话切换后 Agent 尚未创建）→ 按当前分支界面消息重建的转录（旧数据无检查点时的估算兜底）。
 *
 * [staticPrefixTokens] 只在「退回估算且转录里没有 SystemMessage」时按需取值：
 * 检查点不保存 SystemMessage（恢复时由编排层按当前配置重新装配），分支重建的转录同样没有它；
 * 这类转录直接估算只算得到对话正文，漏掉系统提示词与随请求下发的全部工具声明（占上下文大头），
 * 数字会小一个量级。由宿主传入当前配置下这块静态前缀的估算值补齐。
 */
internal fun conversationContextStats(
    liveMessages: List<AgentMessage>?,
    restoredTranscript: List<AgentMessage>?,
    visibleItems: List<ChatItem>,
    staticPrefixTokens: () -> Int = { 0 },
): ContextStats {
    val messages = liveMessages
        ?: restoredTranscript?.takeIf { it.isNotEmpty() }
        ?: rebuildTranscriptFromItems(visibleItems)
    val stats = computeContextStats(messages)
    if (!stats.estimated || messages.any { it is SystemMessage }) return stats
    val prefix = staticPrefixTokens()
    return if (prefix > 0) stats.copy(contextTokens = stats.contextTokens + prefix) else stats
}

/** 上下文占用水位的主题色：低水位中性，≥75% 警告，≥92% 危险。 */
@Composable
private fun usageLevelColor(ratio: Float?): Color = when {
    ratio == null -> VaporColors.Outline
    ratio >= 0.92f -> VaporColors.Error
    ratio >= 0.75f -> VaporColors.Warning
    else -> VaporColors.OnSurfaceVariant
}

/** 聊天输入条右侧的上下文球：36dp 点击区 + 圆环进度；有「建议新开会话」时圆心里显示感叹号。点击展开上下文统计面板。 */
@Composable
fun ContextUsageButton(
    stats: ContextStats,
    contextWindow: Int,
    expanded: Boolean,
    suggestion: NewChatSuggestion? = null,
    onClick: () -> Unit,
) {
    val ratio = if (contextWindow > 0) stats.contextTokens.toFloat() / contextWindow else null
    val progressColor = usageLevelColor(ratio)
    val ringColor = if (expanded) VaporColors.Primary else progressColor
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(VaporCorners.Soft)
            .background(
                color = if (expanded) VaporColors.StateOverlayHover else Color.Transparent,
                shape = VaporCorners.Soft,
            )
            .border(
                1.dp,
                if (expanded) VaporColors.Primary.copy(alpha = 0.55f) else Color.Transparent,
                VaporCorners.Soft,
            )
            .then(Modifier.vaporPressOverlay(interaction))
            .then(Modifier.vaporPressScale(interaction))
            .vaporClickable(interaction, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (suggestion != null) {
            // 有「建议新开会话」时圆心里改成一个感叹号：点开面板可看原因并一键新开会话。
            Box(contentAlignment = Alignment.Center) {
                UsageRing(
                    ratio = ratio,
                    color = VaporColors.Warning,
                    track = VaporColors.OutlineVariant,
                    diameter = 17.dp,
                    stroke = 1.8.dp,
                    animate = false,
                )
                VaporText(
                    text = "!",
                    style = TextStyle(
                        fontSize = 11.sp,
                        lineHeight = 11.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = VaporColors.Warning,
                    maxLines = 1,
                )
            }
        } else {
            Box(contentAlignment = Alignment.Center) {
                UsageRing(
                    ratio = ratio,
                    color = ringColor,
                    track = VaporColors.OutlineVariant,
                    diameter = 17.dp,
                    stroke = 1.8.dp,
                    animate = false,
                )
                // 未配置上下文长度时在环心点一个小点，表示「有数据但无上限可比」
                if (ratio == null && !stats.isEmpty) {
                    Box(
                        modifier = Modifier
                            .size(2.5.dp)
                            .background(VaporColors.Outline, VaporCorners.Soft),
                    )
                }
            }
        }
    }
}

@Composable
private fun UsageRing(
    ratio: Float?,
    color: Color,
    track: Color,
    diameter: Dp,
    stroke: Dp,
    animate: Boolean,
) {
    val animated by animateFloatAsState(
        targetValue = (ratio ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(
            durationMillis = if (animate) VaporMotion.DurationEnter else 0,
            easing = VaporMotion.EmphDecelerate,
        ),
        label = "usageRing",
    )
    Canvas(modifier = Modifier.size(diameter)) {
        val strokePx = stroke.toPx()
        val inset = strokePx / 2f
        val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
        drawArc(
            color = track,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
        if (ratio != null && animated > 0.001f) {
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 360f * animated,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }
    }
}

/**
 * 点击上下文球后的用量面板：顶部环形占比 + 上下文长度、上次请求构成堆叠条、
 * 会话累计指标格、性能行，右下角悬浮「压缩上下文」图标按钮。
 */
@Composable
fun ContextUsagePopup(
    anchorLeftPx: Int,
    anchorTopPx: Int,
    anchorWidthPx: Int,
    stats: ContextStats,
    contextWindow: Int,
    compacting: Boolean,
    canCompact: Boolean,
    onCompact: () -> Unit,
    suggestion: NewChatSuggestion? = null,
    onStartNewChat: () -> Unit = {},
    onDismissSuggestion: () -> Unit = {},
    onDismissRequest: () -> Unit,
    /** 会话累计费用（按设置里的模型单价估算）；为 null 时不显示费用区。 */
    cost: ContextCost? = null,
    /** 「去填写价格」的出口；为空时只显示文字提示。 */
    onOpenPricing: (() -> Unit)? = null,
) {
    var entered by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    // 打开面板时顺便刷新汇率（缓存未过期不联网）；换算只影响展示口径。
    LaunchedEffect(Unit) { DisplayCurrency.refreshRateIfStale() }
    LaunchedEffect(closing) {
        if (closing) {
            delay(160)
            onDismissRequest()
        }
    }
    val shown = entered && !closing
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(if (shown) 150 else 110),
        label = "ctxPanelAlpha",
    )
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (shown) 260 else 160,
            easing = if (shown) VaporMotion.EmphDecelerate else VaporMotion.EmphAccelerate,
        ),
        label = "ctxPanelProgress",
    )
    val density = LocalDensity.current
    // 与输入框卡片同宽、左右沿对齐，底部紧贴卡片顶边（与模型 / 命令 / 附件弹层同一套规则；
    // 宽度按 px 定宽，见 composerPopupWidthPx 的说明）。
    val positionProvider = remember(anchorLeftPx, anchorTopPx, anchorWidthPx, density) {
        InputPopupPositionProvider(
            anchorLeftPx = anchorLeftPx,
            anchorWidthPx = anchorWidthPx,
            inputContainerTopPx = anchorTopPx,
            popupMarginPx = with(density) { ComposerPopupVerticalGap.roundToPx() },
        )
    }
    val requestClose = { if (!closing) closing = true }
    // 展示币种与汇率（Compose 状态：切换币种 / 刷新汇率后面板自动重组）。
    val displayCurrency = DisplayCurrency.active
    val usdToCny = DisplayCurrency.usdToCny

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = { requestClose() },
        properties = PopupProperties(focusable = true),
    ) {
        val ratio = if (contextWindow > 0) stats.contextTokens.toFloat() / contextWindow else null
        val levelColor = usageLevelColor(ratio)
        // 「压缩上下文」改成浮在面板右下角的图标按钮：不参与滚动内容的排版，
        // 内容滚到底时靠底部预留的 padding 让出按钮的位置。
        val showCompactFab = !stats.isEmpty && (canCompact || compacting)
        Box(
            modifier = Modifier
                .composerPopupWidthPx(anchorWidthPx)
                .graphicsLayer {
                    this.alpha = alpha
                    val s = 0.98f + 0.02f * progress
                    scaleX = s
                    scaleY = s
                    translationY = (1f - progress) * 10.dp.toPx()
                    transformOrigin = TransformOrigin(1f, 1f)
                }
                .clip(VaporCorners.Soft)
                .background(VaporColors.PopoverSurface)
                .border(1.dp, VaporColors.BorderSubtle, VaporCorners.Soft)
                .heightIn(max = 460.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = 14.dp,
                        bottom = if (showCompactFab) 64.dp else 14.dp,
                    ),
            ) {
                // 标题行
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VaporText(
                        text = "上下文用量",
                        style = VaporType.Caption.copy(
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp,
                        ),
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                    )
                    Spacer(Modifier.weight(1f))
                    val badge = when {
                        stats.estimated && !stats.isEmpty -> "估算值"
                        stats.lastModel.isNotBlank() -> stats.lastModel
                        else -> ""
                    }
                    if (badge.isNotEmpty()) {
                        VaporText(
                            text = badge,
                            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = VaporColors.TextTertiary,
                            maxLines = 1,
                        )
                    }
                }

                // 建议新开会话：圆圈里的感叹号点开后，这里给出原因和两个选择。
                if (suggestion != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                            .background(VaporColors.Warning.copy(alpha = 0.12f))
                            .border(1.dp, VaporColors.Warning.copy(alpha = 0.35f))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.Top) {
                            VaporText(
                                text = "!",
                                modifier = Modifier.padding(end = 6.dp),
                                style = TextStyle(
                                    fontSize = 13.sp,
                                    lineHeight = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = VaporColors.Warning,
                                maxLines = 1,
                            )
                            VaporText(
                                text = suggestion.message,
                                modifier = Modifier.weight(1f),
                                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                                color = VaporColors.OnSurface,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End,
                        ) {
                            PopupTextAction(
                                text = "继续聊",
                                highlighted = false,
                                onClick = {
                                    requestClose()
                                    onDismissSuggestion()
                                },
                            )
                            PopupTextAction(
                                text = "新开会话",
                                highlighted = true,
                                onClick = {
                                    requestClose()
                                    onStartNewChat()
                                },
                            )
                        }
                    }
                }

                if (stats.isEmpty) {
                    VaporText(
                        text = "还没有对话内容",
                        modifier = Modifier.padding(top = 14.dp),
                        style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                        color = VaporColors.OnSurfaceVariant,
                    )
                    return@Column
                }

                // 主区：环形占比 + 数字
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        UsageRing(
                            ratio = ratio,
                            color = levelColor,
                            track = VaporColors.OutlineVariant,
                            diameter = 74.dp,
                            stroke = 7.dp,
                            animate = true,
                        )
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            VaporText(
                                text = ratio?.let { "${(it * 100f).coerceIn(0f, 999f).roundToInt()}%" } ?: "—",
                                style = TextStyle(
                                    fontSize = 18.sp,
                                    lineHeight = 22.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = VaporMono,
                                ),
                                color = VaporColors.OnSurface,
                                maxLines = 1,
                            )
                            VaporText(
                                text = "已用",
                                style = VaporType.Caption.copy(fontSize = 10.sp, lineHeight = 13.sp),
                                color = VaporColors.TextTertiary,
                                maxLines = 1,
                            )
                        }
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            VaporText(
                                text = formatTokenCount(stats.contextTokens),
                                style = TextStyle(
                                    fontSize = 20.sp,
                                    lineHeight = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = VaporMono,
                                ),
                                color = VaporColors.OnSurface,
                                maxLines = 1,
                            )
                            VaporText(
                                text = " / ${if (contextWindow > 0) formatTokenCount(contextWindow) else "未设置"}",
                                style = TextStyle(
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFamily = VaporMono,
                                ),
                                color = VaporColors.OnSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        VaporText(
                            text = "tokens · 剩余 ${if (contextWindow > 0) formatTokenCount((contextWindow - stats.contextTokens).coerceAtLeast(0)) else "—"}",
                            modifier = Modifier.padding(top = 2.dp),
                            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = VaporColors.TextTertiary,
                            maxLines = 1,
                        )
                        when {
                            contextWindow <= 0 -> VaporText(
                                text = "未设置上下文长度，可在模型服务里填写",
                                modifier = Modifier.padding(top = 4.dp),
                                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                                color = VaporColors.Warning,
                                maxLines = 2,
                            )
                            ratio != null && ratio >= 0.75f -> VaporText(
                                text = if (ratio >= 0.92f) "接近上限，建议压缩上下文或新建会话" else "上下文偏长，可考虑压缩",
                                modifier = Modifier.padding(top = 4.dp),
                                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                                color = levelColor,
                                maxLines = 2,
                            )
                        }
                    }
                }

                // 占用水位条
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .height(5.dp)
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.OutlineVariant),
                ) {
                    if (ratio != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(ratio.coerceIn(0f, 1f))
                                .height(5.dp)
                                .clip(VaporCorners.Soft)
                                .background(levelColor),
                        )
                    }
                }

                // 上次请求构成
                if (stats.hasUsage) {
                    SectionLabel("上次请求构成", top = 16.dp)
                    val cached = stats.lastCacheRead.coerceAtLeast(0L)
                    val fresh = (stats.lastInput - cached - stats.lastCacheWrite.coerceAtLeast(0L)).coerceAtLeast(0L)
                    val out = stats.lastOutput.coerceAtLeast(0L)
                    val weightTotal = (cached + fresh + out).coerceAtLeast(1L)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .height(8.dp)
                            .clip(VaporCorners.Soft)
                            .background(VaporColors.OutlineVariant),
                        horizontalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        if (cached > 0L) CompositionSegment(Modifier.weight(cached.toFloat() / weightTotal), VaporColors.Success)
                        if (fresh > 0L) CompositionSegment(Modifier.weight(fresh.toFloat() / weightTotal), VaporColors.Primary)
                        if (out > 0L) CompositionSegment(Modifier.weight(out.toFloat() / weightTotal), VaporColors.Warning)
                    }
                    Column(
                        modifier = Modifier.padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        LegendRow("缓存命中", cached, VaporColors.Success)
                        LegendRow("新输入", fresh, VaporColors.Primary)
                        LegendRow(
                            label = if (stats.lastReasoning > 0L) "输出（含推理 ${formatTokenCount(stats.lastReasoning)}）" else "输出",
                            value = out,
                            color = VaporColors.Warning,
                        )
                    }
                    if (cost?.lastRequestCost != null) {
                        val shownCost = cost.lastRequestIn(displayCurrency, usdToCny) ?: cost.lastRequestCost
                        VaporText(
                            text = "上次请求约 ${ModelPricing.formatCost(shownCost, displayCurrency)}",
                            modifier = Modifier.padding(top = 6.dp, start = 2.dp),
                            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = VaporColors.TextTertiary,
                            maxLines = 1,
                        )
                    }
                }

                // 会话累计
                SectionLabel("会话累计", top = 16.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatCell("总 Token", formatTokenCount(stats.totalTokens), Modifier.weight(1f))
                    StatCell(
                        label = "缓存命中率",
                        value = stats.cacheHitRate?.let { "${(it * 100f).roundToInt()}%" } ?: "—",
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatCell("输入", formatTokenCount(stats.totalInput), Modifier.weight(1f))
                    StatCell("输出", formatTokenCount(stats.totalOutput), Modifier.weight(1f))
                }
                if (stats.totalReasoning > 0L || stats.totalCacheWrite > 0L) {
                    VaporText(
                        text = buildString {
                            if (stats.totalReasoning > 0L) append("推理 ${formatTokenCount(stats.totalReasoning)} tokens")
                            if (stats.totalCacheWrite > 0L) {
                                if (isNotEmpty()) append(" · ")
                                append("缓存写入 ${formatTokenCount(stats.totalCacheWrite)} tokens")
                            }
                        },
                        modifier = Modifier.padding(top = 6.dp, start = 2.dp),
                        style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                }

                // 会话累计费用：按各模型自己的单价估算；未定价模型不进合计。
                if (cost != null && stats.hasUsage) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatCell(
                            label = "预估费用",
                            value = if (cost.hasCost) {
                                ModelPricing.formatCost(cost.totalIn(displayCurrency, usdToCny) ?: 0.0, displayCurrency)
                            } else {
                                "未定价"
                            },
                            modifier = Modifier.weight(1f),
                        )
                        StatCell(
                            label = "已定价模型",
                            value = "${cost.pricedModels.size}/${stats.byModel.count { !ModelPricing.isLedgerPseudoModel(it.model) }}",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (cost.hasCost && ModelPricing.needsConversion(cost.byCurrency, displayCurrency)) {
                        VaporText(
                            text = exchangeRateNote(usdToCny, fetched = DisplayCurrency.rateUpdatedAt > 0L),
                            modifier = Modifier.padding(top = 4.dp, start = 2.dp),
                            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = VaporColors.TextTertiary,
                            maxLines = 1,
                        )
                    }
                    if (cost.unpricedModels.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VaporText(
                                text = "未定价：${cost.unpricedModels.joinToString("、")}",
                                modifier = Modifier.weight(1f),
                                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                                color = VaporColors.Warning,
                                maxLines = 2,
                            )
                            if (onOpenPricing != null) {
                                PopupTextAction(
                                    text = "去定价",
                                    highlighted = true,
                                    onClick = {
                                        requestClose()
                                        onOpenPricing()
                                    },
                                )
                            }
                        }
                    }
                }

                // 性能
                SectionLabel("运行节奏", top = 16.dp)
                Column(
                    modifier = Modifier.padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    DetailRow("轮次 / 步数 / 工具调用", "${stats.turns} / ${stats.steps} / ${stats.toolCalls}")
                    DetailRow("模型用时", formatDuration(stats.llmMs))
                    DetailRow("工具用时", formatDuration(stats.toolMs))
                    DetailRow(
                        "输出速度",
                        stats.outputSpeed?.let { String.format(Locale.US, "%.1f tok/s", it) } ?: "—",
                    )
                }
            }

            if (showCompactFab) {
                CompactContextFab(
                    compacting = compacting,
                    enabled = canCompact && !compacting,
                    onClick = onCompact,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
}

/**
 * 上下文面板右下角的悬浮「压缩上下文」图标按钮：浮在滚动内容之上，不占排版位置。
 * 压缩中换成进度环并禁用点击。
 */
@Composable
private fun CompactContextFab(
    compacting: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Floating
    Box(
        modifier = modifier
            .size(40.dp)
            .alpha(if (enabled) 1f else 0.55f)
            .then(Modifier.vaporPressScale(interaction, enabled))
            .shadow(6.dp, shape)
            .clip(shape)
            .background(VaporColors.Primary)
            .then(
                Modifier.vaporPressOverlay(
                    interaction,
                    enabled,
                    color = VaporColors.OnPrimary.copy(alpha = 0.14f),
                ),
            )
            .vaporClickable(interaction, enabled, onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (compacting) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = VaporColors.OnPrimary,
            )
        } else {
            VaporIcon(
                imageVector = VaporIcons.Compress,
                contentDescription = "压缩上下文",
                modifier = Modifier.size(20.dp),
                tint = VaporColors.OnPrimary,
            )
        }
    }
}

/** 与 ChatViewModel.compactor.keepRecentMessages 保持一致，仅用于面板文案。 */
private const val CONTEXT_KEEP_RECENT = 8

/** 面板里「新开会话 / 继续聊」的小号文字按钮。 */
@Composable
private fun PopupTextAction(
    text: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .height(30.dp)
            .then(Modifier.vaporPressOverlay(interaction))
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.Caption.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = if (highlighted) VaporColors.Primary else VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun SectionLabel(text: String, top: Dp) {
    VaporText(
        text = text,
        modifier = Modifier.padding(top = top),
        style = VaporType.Caption.copy(
            fontSize = 11.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp,
        ),
        color = VaporColors.OnSurfaceVariant,
        maxLines = 1,
    )
}

@Composable
private fun CompositionSegment(modifier: Modifier, color: Color) {
    Box(
        modifier = modifier
            .height(8.dp)
            .background(color),
    )
}

@Composable
private fun LegendRow(label: String, value: Long, color: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .background(color, VaporCorners.Soft),
        )
        Spacer(Modifier.width(7.dp))
        VaporText(
            text = label,
            modifier = Modifier.weight(1f),
            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
        VaporText(
            text = formatTokenCount(value),
            style = TextStyle(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = VaporMono,
            ),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(VaporColors.InsetFieldSurface, VaporCorners.Soft)
            .border(1.dp, VaporColors.InsetFieldBorder, VaporCorners.Soft)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
            color = VaporColors.TextTertiary,
            maxLines = 1,
        )
        VaporText(
            text = value,
            modifier = Modifier.padding(top = 2.dp),
            style = TextStyle(
                fontSize = 15.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = VaporMono,
            ),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporText(
            text = label,
            modifier = Modifier.weight(1f),
            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
        VaporText(
            text = value,
            style = TextStyle(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontFamily = VaporMono,
            ),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

/** 例如 12345 → 12,345；很大时保留精确千分位（面板内空间足够）。 */
private fun formatTokenCount(value: Int): String = String.format(Locale.US, "%,d", value)
private fun formatTokenCount(value: Long): String = String.format(Locale.US, "%,d", value)

private fun formatDuration(ms: Long): String = when {
    ms <= 0L -> "—"
    ms < 1000L -> "$ms ms"
    ms < 60_000L -> String.format(Locale.US, "%.1f s", ms / 1000f)
    else -> {
        val seconds = ms / 1000L
        String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    }
}