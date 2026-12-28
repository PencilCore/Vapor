// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.android.PermissionTier
import com.pencilcore.vapor.orchestrator.ContextCompactor
import com.pencilcore.vapor.orchestrator.Skill
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporPageHost
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSlider
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.work.specOf
import studio.unl.vapor.work.toolDisplayName
import studio.unl.vapor.work.toolCategoryLabel as workToolGroupLabel
import studio.unl.vapor.workspace.LinuxSandboxSettingsScreen

@Composable
internal fun OrchestrationSwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.vaporClickable(interaction, onClick = { onCheckedChange(!checked) }) else Modifier)
            .padding(start = 14.dp, end = 12.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIconBadge(
            icon = icon,
            modifier = Modifier.padding(end = 12.dp),
            tint = if (enabled) VaporColors.Primary else VaporColors.Primary.copy(alpha = 0.45f),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            VaporText(
                text = title,
                style = SettingsTitleStyle,
                color = if (enabled) VaporColors.OnSurface else VaporColors.OnSurface.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        VaporSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}
@Composable
internal fun ContextPage(viewModel: ChatViewModel, onBack: () -> Unit) {
    val revision = viewModel.orchestrationRevision
    val maxTokens = remember(revision) { viewModel.maxContextTokens() }
    val autoCompact = remember(revision) { viewModel.isAutoCompactEnabled() }
    val savedThreshold = remember(revision) { viewModel.compactionThresholdSetting() }
    val autoBudget = remember(revision) { viewModel.autoCompactionBudgetTokens() }
    val savedKeepRecent = remember(revision) { viewModel.keepRecentMessages() }
    var customThreshold by remember(revision, savedThreshold) { mutableStateOf(savedThreshold > 0) }
    var thresholdValue by remember(revision, savedThreshold, autoBudget) {
        mutableFloatStateOf((if (savedThreshold > 0) savedThreshold else autoBudget).toFloat())
    }
    var keepValue by remember(revision, savedKeepRecent) { mutableFloatStateOf(savedKeepRecent.toFloat()) }

    fun snapThreshold(raw: Float): Int {
        val step = CompactionSettings.THRESHOLD_STEP
        val stepped = (raw / step).roundToInt() * step
        return stepped.coerceIn(CompactionSettings.MIN_THRESHOLD, CompactionSettings.MAX_THRESHOLD)
    }

    VaporLazyPage(
        title = "上下文压缩",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // 只保留全局压缩策略；上下文占用、本会话统计与「立即压缩上下文」属于当前会话，
        // 统一在聊天页的上下文面板里查看和操作。
        item(key = "group-rule") {
            VaporGroupTitle(title = "压缩策略", ghost = VaporGhostIcons.Refresh)
        }
        item(key = "rule-card") {
            SettingsCard {
                Column {
                    // 自动压缩开关：关掉后到阈值也不自动摘要，仍可手动压缩。
                    OrchestrationSwitchRow(
                        icon = VaporGhostIcons.Refresh,
                        title = "自动压缩",
                        checked = autoCompact,
                        onCheckedChange = { viewModel.setAutoCompactEnabled(it) },
                    )
                    SettingsRowDivider()
                    // 压缩阈值：跟随模型窗口（按上下文长度自动算）或自定义 tokens。
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                        SettingsBlockHeader(
                            title = "压缩阈值",
                            value = "${formatOrchTokenCount(maxTokens)} tokens",
                        )
                        Spacer(Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(VaporCorners.Soft)
                                .background(VaporColors.SurfaceContainer)
                                .padding(3.dp),
                        ) {
                            VaporSegmentedTabs(
                                tabs = listOf("跟随模型", "自定义"),
                                selectedIndex = if (customThreshold) 1 else 0,
                                onSelect = { index ->
                                    if (index == 1) {
                                        customThreshold = true
                                        viewModel.setCompactionThresholdTokens(snapThreshold(thresholdValue))
                                    } else {
                                        customThreshold = false
                                        viewModel.setCompactionThresholdTokens(0)
                                    }
                                },
                                small = true,
                            )
                        }
                    }
                    if (customThreshold) {
                        SettingsSliderBlock(
                            title = "自定义阈值",
                            valueText = "${snapThreshold(thresholdValue) / 1000}k tokens",
                            value = thresholdValue,
                            valueRange = CompactionSettings.MIN_THRESHOLD.toFloat()..CompactionSettings.MAX_THRESHOLD.toFloat(),
                            onValueChange = { thresholdValue = it },
                            onValueChangeFinished = { viewModel.setCompactionThresholdTokens(snapThreshold(thresholdValue)) },
                            minLabel = "2k",
                            maxLabel = "220k",
                        )
                    }
                    SettingsRowDivider()
                    // 保留最近消息：压缩时保留最近多少条（约等于保留最近几轮）。
                    SettingsSliderBlock(
                        title = "保留最近轮次",
                        valueText = "${keepValue.roundToInt()} 条",
                        value = keepValue,
                        valueRange = CompactionSettings.MIN_KEEP_RECENT.toFloat()..CompactionSettings.MAX_KEEP_RECENT.toFloat(),
                        onValueChange = { keepValue = it },
                        onValueChangeFinished = { viewModel.setKeepRecentMessages(keepValue.roundToInt()) },
                        minLabel = "${CompactionSettings.MIN_KEEP_RECENT} 条",
                        maxLabel = "${CompactionSettings.MAX_KEEP_RECENT} 条",
                    )
                    SettingsRowDivider()
                    SettingsLinkRow(
                        title = "系统消息",
                        value = "永不压缩",
                        showChevron = false,
                    )
                }
            }
        }
    }
}

@Composable
internal fun UsageBar(fraction: Float, modifier: Modifier = Modifier) {
    val safe = fraction.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(VaporCorners.Soft)
            .background(VaporColors.SurfaceContainerHighest),
    ) {
        if (safe > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(safe)
                    .height(6.dp)
                    .background(VaporColors.Primary),
            )
        }
    }
}

@Composable
internal fun OrchStatCell(value: String, label: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        VaporText(
            text = value,
            style = VaporType.PageTitle.copy(fontSize = 22.sp, lineHeight = 26.sp),
            color = VaporColors.OnSurface,
        )
        VaporText(
            text = label,
            modifier = Modifier.padding(top = 2.dp),
            style = VaporType.Caption,
            color = VaporColors.TextTertiary,
        )
    }
}
