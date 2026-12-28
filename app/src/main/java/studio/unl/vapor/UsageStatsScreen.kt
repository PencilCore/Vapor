// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporLogoLoading
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporPressScale
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType

/** 模型列表与会话排行默认只显示前几条，其余折叠，避免把首屏挤满。 */
private const val USAGE_PREVIEW_COUNT = 3

/** 展开明细后的次要数据字号。 */
private val UsageDetailStyle = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp)

/**
 * 用量统计页：首屏只留一个总数，接着按模型 / 会话看去向。
 * 缓存命中、请求次数、用时、时间范围等次要数字默认收在「更多统计」里，模型与会话行点开才看明细，
 * 避免一屏堆满数字。数据仍来自本机持久化的用量流水（与上下文压缩 / 删除会话无关），
 * 进入页面、切回前台、一轮对话结束时重新聚合；价格来自设置，改完价格回到本页会立刻重算。
 */
@Composable
internal fun UsageStatsScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    onAskPricing: () -> Unit = {},
    onOpenModelPricing: () -> Unit = {},
) {
    var summary by remember { mutableStateOf<TotalUsage?>(null) }
    var loading by remember { mutableStateOf(true) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var sortByCost by remember { mutableStateOf(false) }
    var showAllModels by remember { mutableStateOf(false) }
    var showAllConversations by remember { mutableStateOf(false) }
    // 明细只在点开时显示：同时只展开一个模型 / 一个会话；状态提到页面层，滚出屏幕后也不会被回收。
    var expandedModel by remember { mutableStateOf<String?>(null) }
    var expandedConversation by remember { mutableStateOf<String?>(null) }
    var showDetails by remember { mutableStateOf(false) }
    val running = viewModel.isRunning
    val conversationCount = viewModel.conversations.size
    val providers = viewModel.settings.providers

    // 展示币种的汇率过期时顺便刷新（未过期不联网）；换算只影响展示，不改写模型价格。
    LaunchedEffect(Unit) { DisplayCurrency.refreshRateIfStale() }

    LaunchedEffect(refreshTick, running, conversationCount) {
        loading = true
        summary = viewModel.totalUsageSummary()
        loading = false
    }

    // 系统返回键 / 返回手势与顶栏返回键一致：回到进入本页前的页面，而不是直接退出整个 App。
    BackHandler { onBack() }

    VaporLazyPage(
        title = "用量统计",
        onBack = onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        actions = {
            VaporIconButton(
                icon = Icons.Outlined.AutoAwesome,
                contentDescription = VaporI18n.localize("让 AI 按模型定价总结"),
                onClick = onAskPricing,
                tint = VaporColors.Primary,
            )
            VaporIconButton(
                icon = Icons.Outlined.Refresh,
                contentDescription = VaporI18n.localize("刷新用量"),
                onClick = { refreshTick++ },
                enabled = !loading,
                tint = VaporColors.OnSurfaceVariant,
            )
        },
    ) {
        val data = summary?.withPrices(providers)
        if (data == null) {
            item(key = "usage-loading") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 88.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    VaporLogoLoading(size = 56.dp)
                    VaporText(
                        text = "正在统计本机用量…",
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurfaceVariant,
                    )
                }
            }
        } else if (data.requests == 0) {
            item(key = "usage-empty") { UsageEmptyCard() }
        } else {
            item(key = "usage-hero") { UsageHeroCard(data) }

            if (data.unpricedModels.isNotEmpty()) {
                item(key = "usage-unpriced") {
                    UsageUnpricedCard(
                        unpriced = data.unpricedModels,
                        onOpenPricing = onOpenModelPricing,
                        onAskPricing = onAskPricing,
                    )
                }
            }

            if (data.byModel.isNotEmpty()) {
                item(key = "usage-models-header") {
                    VaporGroupTitle(
                        title = "按模型",
                        aside = "${data.byModel.size} 个",
                        ghost = Icons.Outlined.Storage,
                    )
                }
                item(key = "usage-models-sort") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VaporText(
                            text = "排序",
                            style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                            color = VaporColors.TextTertiary,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(10.dp))
                        UsageTextAction(
                            text = "按 Token",
                            highlighted = !sortByCost,
                            onClick = { sortByCost = false },
                        )
                        Spacer(Modifier.width(4.dp))
                        UsageTextAction(
                            text = "按费用",
                            highlighted = sortByCost,
                            onClick = { sortByCost = true },
                        )
                    }
                }
                val rows = if (sortByCost) {
                    data.byModel.sortedWith(
                        compareByDescending<UsageModelRow> { it.cost ?: -1.0 }.thenByDescending { it.totalTokens },
                    )
                } else {
                    data.byModel
                }
                val maxModelTokens = rows.maxOfOrNull { it.totalTokens }?.coerceAtLeast(1L) ?: 1L
                val shownModels = if (showAllModels) rows else rows.take(USAGE_PREVIEW_COUNT)
                shownModels.forEachIndexed { index, row ->
                    val modelKey = row.model
                    item(key = "usage-model-$modelKey-$index") {
                        UsageModelCard(
                            row = row,
                            maxTokens = maxModelTokens,
                            expanded = expandedModel == modelKey,
                            onToggle = { expandedModel = if (expandedModel == modelKey) null else modelKey },
                            onOpenPricing = onOpenModelPricing,
                        )
                    }
                }
                if (rows.size > USAGE_PREVIEW_COUNT) {
                    item(key = "usage-models-more") {
                        UsageExpandAllRow(
                            text = if (showAllModels) "收起" else "展开全部 ${rows.size} 个",
                            onClick = { showAllModels = !showAllModels },
                        )
                    }
                }
            }

            if (data.byConversation.isNotEmpty()) {
                item(key = "usage-conv-header") {
                    VaporGroupTitle(
                        title = "会话排行",
                        aside = "${data.byConversation.size} 个",
                        ghost = VaporGhostIcons.Chat,
                    )
                }
                val shown = if (showAllConversations) {
                    data.byConversation
                } else {
                    data.byConversation.take(USAGE_PREVIEW_COUNT)
                }
                shown.forEachIndexed { index, row ->
                    val conversationId = row.conversationId
                    item(key = "usage-conv-$conversationId") {
                        UsageConversationRow(
                            rank = index + 1,
                            row = row,
                            top = index == 0,
                            expanded = expandedConversation == conversationId,
                            onToggle = {
                                expandedConversation = if (expandedConversation == conversationId) null else conversationId
                            },
                        )
                    }
                }
                if (data.byConversation.size > USAGE_PREVIEW_COUNT) {
                    item(key = "usage-conv-more") {
                        UsageExpandAllRow(
                            text = if (showAllConversations) "收起" else "展开全部 ${data.byConversation.size} 个",
                            onClick = { showAllConversations = !showAllConversations },
                        )
                    }
                }
            }

            item(key = "usage-more") {
                UsageMoreStatsCard(
                    data = data,
                    expanded = showDetails,
                    onToggle = { showDetails = !showDetails },
                )
            }
        }
    }
}

@Composable
private fun UsageHeroCard(data: TotalUsage) {
    val displayCurrency = DisplayCurrency.active
    val usdToCny = DisplayCurrency.usdToCny
    val converted = data.hasCost && ModelPricing.needsConversion(data.costByCurrency, displayCurrency)
    val totalCost = ModelPricing.convertTotals(data.costByCurrency, displayCurrency, usdToCny)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = if (data.hasCost) "本机累计费用" else "本机累计用量",
                modifier = Modifier.weight(1f),
                style = VaporType.Caption.copy(
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.4.sp,
                ),
                color = VaporColors.OnSurfaceVariant,
            )
            if (data.hasCost) {
                // 币种切换：点另一个币种即手动切换并记住（之后改界面语言也不再跟随）。
                UsageCurrencySwitch(displayCurrency)
            } else {
                VaporText(
                    text = "全部会话",
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            VaporText(
                text = if (data.hasCost) {
                    ModelPricing.formatCost(totalCost ?: 0.0, displayCurrency)
                } else {
                    formatUsageCompact(data.totalTokens)
                },
                modifier = Modifier.weight(1f, fill = false),
                style = VaporType.LargeHeadline.copy(
                    fontSize = if (data.hasCost) 34.sp else 38.sp,
                    lineHeight = if (data.hasCost) 40.sp else 44.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.6).sp,
                ),
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(7.dp))
            VaporText(
                text = if (data.hasCost) "预估" else "tokens",
                modifier = Modifier.padding(bottom = 7.dp),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
        }
        if (data.hasCost) {
            VaporText(
                text = "${formatUsageCompact(data.totalTokens)} tokens",
                modifier = Modifier.padding(top = 4.dp),
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(14.dp))
        if (data.totalTokens > 0L) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .background(VaporColors.SurfaceContainerHighest),
            ) {
                if (data.input > 0L) {
                    Box(
                        modifier = Modifier
                            .weight(data.input.toFloat())
                            .fillMaxHeight()
                            .background(VaporColors.Primary),
                    )
                }
                if (data.output > 0L) {
                    Box(
                        modifier = Modifier
                            .weight(data.output.toFloat())
                            .fillMaxHeight()
                            .background(VaporColors.Primary.copy(alpha = 0.38f)),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        // 图例只给占比，不再摆原始 tokens 数（具体数在模型 / 会话明细里）。
        Row(verticalAlignment = Alignment.CenterVertically) {
            UsageLegendDot(VaporColors.Primary)
            VaporText(
                text = "输入 ${formatUsageShare(data.input, data.totalTokens)}",
                style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
            Spacer(Modifier.width(16.dp))
            UsageLegendDot(VaporColors.Primary.copy(alpha = 0.38f))
            VaporText(
                text = "输出 ${formatUsageShare(data.output, data.totalTokens)}",
                style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
        if (converted) {
            VaporText(
                text = exchangeRateNote(usdToCny, fetched = DisplayCurrency.rateUpdatedAt > 0L),
                modifier = Modifier.padding(top = 8.dp),
                style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Hero 右上角的展示币种切换：高亮当前币种，点另一个即手动切换（记住选择，不再跟随界面语言）。 */
@Composable
private fun UsageCurrencySwitch(active: String) {
    val activeCode = ModelPricing.normalizeCurrency(active)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DisplayCurrency.manualOptions.forEach { code ->
            val selected = activeCode == code
            VaporChip(
                text = ModelPricing.currencySymbol(code),
                selected = selected,
                small = true,
                onClick = { if (!selected) DisplayCurrency.select(code) },
            )
        }
    }
}

/** 未定价提示：费用合计不完整时给出「去填写」与「让 AI 查价」两个出口。 */
@Composable
private fun UsageUnpricedCard(
    unpriced: List<String>,
    onOpenPricing: () -> Unit,
    onAskPricing: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Warning.copy(alpha = 0.10f))
            .border(1.dp, VaporColors.Warning.copy(alpha = 0.32f), VaporCorners.Soft)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        VaporText(
            text = "${unpriced.size} 个模型未定价",
            style = VaporType.BodySmall.copy(fontSize = 13.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
            color = VaporColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        VaporText(
            text = unpriced.joinToString("、"),
            modifier = Modifier.padding(top = 3.dp),
            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            UsageTextAction(text = "去填写", highlighted = false, onClick = onOpenPricing)
            Spacer(Modifier.width(4.dp))
            UsageTextAction(text = "让 AI 查价", highlighted = true, onClick = onAskPricing)
        }
    }
}

@Composable
private fun UsageTextAction(text: String, highlighted: Boolean, onClick: () -> Unit) {
    val interaction = rememberVaporInteractionSource()
    VaporText(
        text = text,
        modifier = Modifier
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium),
        color = if (highlighted) VaporColors.Primary else VaporColors.OnSurfaceVariant,
        maxLines = 1,
    )
}

/** 「展开全部 N 个 / 收起」文字按钮行。 */
@Composable
private fun UsageExpandAllRow(text: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        UsageTextAction(text = text, highlighted = false, onClick = onClick)
    }
}

@Composable
private fun UsageLegendDot(color: Color) {
    Box(
        modifier = Modifier
            .padding(end = 5.dp)
            .size(7.dp)
            .clip(CircleShape)
            .background(color),
    )
}

/** 可展开卡片的箭头：收起朝下、展开转 180°。 */
@Composable
private fun UsageDisclosureChevron(expanded: Boolean) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "usageDisclosureChevron",
    )
    VaporIcon(
        imageVector = VaporIcons.ExpandMore,
        contentDescription = if (expanded) "收起明细" else "展开明细",
        modifier = Modifier.size(18.dp).rotate(rotation),
        tint = VaporColors.TextTertiary,
    )
}

/** 展开区顶部的发丝线。 */
@Composable
private fun UsageDetailDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(VaporColors.Hairline))
}

@Composable
private fun UsageModelCard(
    row: UsageModelRow,
    maxTokens: Long,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenPricing: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val displayCurrency = DisplayCurrency.active
    val displayCost = row.cost?.let { ModelPricing.convert(it, row.currency, displayCurrency, DisplayCurrency.usdToCny) }
    val fraction = (row.totalTokens.toFloat() / maxTokens.toFloat()).coerceIn(0f, 1f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .vaporPressScale(interaction)
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onToggle)
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            VaporText(
                text = row.model,
                modifier = Modifier.weight(1f),
                style = VaporType.ItemHeadline,
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(10.dp))
            VaporText(
                text = displayCost?.let { ModelPricing.formatCost(it, displayCurrency) } ?: if (row.priceable) "未定价" else "无单价",
                style = VaporType.ItemHeadline.copy(fontWeight = FontWeight.Bold),
                color = when {
                    row.cost != null -> VaporColors.OnSurface
                    row.priceable -> VaporColors.Warning
                    else -> VaporColors.OnSurfaceVariant
                },
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(9.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .background(VaporColors.SurfaceContainerHighest),
        ) {
            if (fraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .fillMaxHeight()
                        .background(VaporColors.Primary),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        // 收起时一行只有 tokens 总数，输入 / 输出 / 缓存 / 次数 / 用时点开才看。
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = "${formatUsageCompact(row.totalTokens)} tokens",
                modifier = Modifier.weight(1f),
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
            UsageDisclosureChevron(expanded)
        }
        if (expanded) {
            Spacer(Modifier.height(10.dp))
            UsageDetailDivider()
            Spacer(Modifier.height(10.dp))
            UsageModelDetails(row = row, onOpenPricing = onOpenPricing)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsageModelDetails(row: UsageModelRow, onOpenPricing: () -> Unit) {
    // 单价与费用同一口径：按当前展示币种换算展示（只影响显示，不改模型保存的价格）。
    val unitSummary = if (row.cost != null) {
        ModelPricing.unitSummary(row.price, DisplayCurrency.active, DisplayCurrency.usdToCny)
    } else {
        row.unitSummary
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        VaporText(
            text = "输入 ${formatUsageCompact(row.input)} · 输出 ${formatUsageCompact(row.output)}",
            style = UsageDetailStyle,
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val extra = buildList {
            if (row.cacheRead > 0L) add("缓存命中 ${formatUsageCompact(row.cacheRead)}")
            if (row.reasoning > 0L) add("推理 ${formatUsageCompact(row.reasoning)}")
            if (row.cacheWrite > 0L) add("缓存写入 ${formatUsageCompact(row.cacheWrite)}")
        }
        if (extra.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                extra.forEach { part ->
                    VaporText(
                        text = part,
                        style = UsageDetailStyle,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
        val meta = buildList {
            add("${row.requests} 次请求")
            if (row.durationMs > 0L) add("用时 ${formatUsageDuration(row.durationMs)}")
        }
        VaporText(
            text = meta.joinToString(" · "),
            style = UsageDetailStyle,
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                row.cost != null -> VaporText(
                    text = "单价 $unitSummary",
                    modifier = Modifier.weight(1f),
                    style = UsageDetailStyle,
                    color = VaporColors.TextTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                !row.priceable -> VaporText(
                    text = unitSummary,
                    modifier = Modifier.weight(1f),
                    style = UsageDetailStyle,
                    color = VaporColors.TextTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                else -> Spacer(Modifier.weight(1f))
            }
            if (row.cost == null && row.priceable) {
                UsageTextAction(text = "去定价", highlighted = true, onClick = onOpenPricing)
            }
        }
    }
}

@Composable
private fun UsageConversationRow(
    rank: Int,
    row: UsageConversationRow,
    top: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .vaporPressScale(interaction)
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onToggle)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = rank.toString(),
                modifier = Modifier.width(24.dp),
                style = VaporType.BodySmall.copy(
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (top) VaporColors.Primary else VaporColors.TextTertiary,
                maxLines = 1,
            )
            VaporText(
                text = row.title.replace('\n', ' '),
                modifier = Modifier.weight(1f),
                style = VaporType.BodySmall.copy(fontSize = 14.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium),
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (row.current) {
                Spacer(Modifier.width(6.dp))
                VaporText(
                    text = "当前",
                    modifier = Modifier
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.PrimaryTint)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                    style = VaporType.Caption.copy(fontSize = 10.5.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold),
                    color = VaporColors.Primary,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                VaporText(
                    text = formatUsageCompact(row.totalTokens),
                    style = VaporType.ItemHeadline.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold),
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                )
                VaporText(
                    text = "tokens",
                    style = VaporType.Caption.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(4.dp))
            UsageDisclosureChevron(expanded)
        }
        if (expanded) {
            Spacer(Modifier.height(9.dp))
            UsageDetailDivider()
            Spacer(Modifier.height(9.dp))
            VaporText(
                text = "${row.requests} 次请求 · 最近 ${timeFmt.format(Date(row.lastTimestamp))}",
                style = UsageDetailStyle,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            VaporText(
                text = "输入 ${formatUsageCompact(row.input)} · 输出 ${formatUsageCompact(row.output)} · 缓存命中 ${formatUsageCompact(row.cacheRead)}",
                style = UsageDetailStyle,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 次要统计（请求、缓存、耗时、覆盖会话、时间范围）：默认折叠，点开才看。 */
@Composable
private fun UsageMoreStatsCard(data: TotalUsage, expanded: Boolean, onToggle: () -> Unit) {
    val interaction = rememberVaporInteractionSource()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .vaporPressScale(interaction)
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onToggle)
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = "更多统计",
                    style = VaporType.ItemHeadline,
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                )
                Spacer(Modifier.height(2.dp))
                VaporText(
                    text = "请求、缓存、耗时与时间范围",
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            UsageDisclosureChevron(expanded)
        }
        if (expanded) {
            Spacer(Modifier.height(10.dp))
            UsageDetailDivider()
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                UsageDetailLine(label = "请求次数", value = "${data.requests} 次")
                if (data.subagentRequests > 0) {
                    UsageDetailLine(label = "子 Agent", value = "${data.subagentRequests} 次")
                }
                UsageDetailLine(label = "缓存命中", value = "${formatUsageCompact(data.cacheRead)} tokens")
                UsageDetailLine(
                    label = "缓存命中率",
                    value = data.cacheHitRate?.let { String.format(Locale.US, "%.1f%%", it * 100f) } ?: "—",
                )
                if (data.cacheWrite > 0L) {
                    UsageDetailLine(label = "缓存写入", value = "${formatUsageCompact(data.cacheWrite)} tokens")
                }
                if (data.reasoning > 0L) {
                    UsageDetailLine(label = "推理", value = "${formatUsageCompact(data.reasoning)} tokens")
                }
                UsageDetailLine(label = "模型用时", value = formatUsageDuration(data.modelDurationMs))
                UsageDetailLine(label = "覆盖会话", value = "${data.activeConversationsWithUsage} 个")
                if (data.deletedConversationCount > 0) {
                    UsageDetailLine(label = "已删除会话", value = "${data.deletedConversationCount} 个")
                }
                UsageDetailLine(label = "统计时间", value = formatUsageTimeRange(data.firstTimestamp, data.lastTimestamp))
            }
        }
    }
}

/** 「更多统计」里的一行：左边名称、右边数值。 */
@Composable
private fun UsageDetailLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
        Spacer(Modifier.width(12.dp))
        VaporText(
            text = value,
            modifier = Modifier.weight(1f),
            style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
            color = VaporColors.OnSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun UsageEmptyCard() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(horizontal = 20.dp, vertical = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        VaporText(
            text = "还没有可统计的模型用量",
            style = VaporType.ItemHeadline,
            color = VaporColors.OnSurface,
        )
        Spacer(Modifier.height(6.dp))
        VaporText(
            text = "完成一次模型回复后显示。",
            style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
            color = VaporColors.OnSurfaceVariant,
        )
    }
}

/**
 * 紧凑数字：不足 1 万原样千分位；1 万以上取 3 位有效数字（12.3K / 1.23M / 12.3M）。
 * 大数字只保留量级，避免满屏长串数字。
 */
internal fun formatUsageCompact(value: Long): String {
    if (value < 10_000L) return formatUsageCount(value)
    val units = longArrayOf(1_000L, 1_000_000L, 1_000_000_000L)
    val suffixes = arrayOf("K", "M", "B")
    var index = 0
    while (index < units.lastIndex && value >= units[index + 1]) index++
    var scaled = value.toDouble() / units[index]
    var text = compactDecimal(scaled)
    // 999,999 这类四舍五入后变成 1000K 的，进位到下一个单位（1M）。
    if (text == "1000" && index < units.lastIndex) {
        index++
        scaled = value.toDouble() / units[index]
        text = compactDecimal(scaled)
    }
    val trimmed = if (text.contains('.')) text.trimEnd('0').trimEnd('.') else text
    return trimmed + suffixes[index]
}

private fun compactDecimal(scaled: Double): String = when {
    scaled >= 100.0 -> String.format(Locale.US, "%.0f", scaled)
    scaled >= 10.0 -> String.format(Locale.US, "%.1f", scaled)
    else -> String.format(Locale.US, "%.2f", scaled)
}

/** 占比取整；非零但不足 1% 显示 <1%，避免四舍五入成 0% 让人误以为没有。 */
internal fun formatUsageShare(part: Long, total: Long): String {
    if (part <= 0L || total <= 0L) return "0%"
    val percent = part * 100.0 / total
    return when {
        percent >= 99.95 -> "100%"
        percent < 1.0 -> "<1%"
        else -> String.format(Locale.US, "%.0f%%", percent)
    }
}

/** 统计时间范围：只保留时分与日期；跨年时补上年份，避免整行过长。 */
private fun formatUsageTimeRange(first: Long, last: Long): String {
    val nowYear = Calendar.getInstance().get(Calendar.YEAR)
    val cal = Calendar.getInstance()
    fun fmt(ts: Long): String {
        cal.timeInMillis = ts
        val pattern = if (cal.get(Calendar.YEAR) == nowYear) "MM-dd HH:mm" else "yyyy-MM-dd HH:mm"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ts))
    }
    return "${fmt(first)} ～ ${fmt(last)}"
}