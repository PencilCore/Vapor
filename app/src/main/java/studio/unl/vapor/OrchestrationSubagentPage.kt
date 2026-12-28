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
internal fun SubagentPage(viewModel: ChatViewModel, onBack: () -> Unit) {
    val revision = viewModel.orchestrationRevision
    val subagentOn = remember(revision) { viewModel.isSubagentEnabled() }
    val savedTurns = remember(revision) { viewModel.maxSubagentTurns() }
    var turns by remember(savedTurns) { mutableFloatStateOf(savedTurns.toFloat()) }

    VaporLazyPage(
        title = "子 Agent",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-subagent") {
            VaporGroupTitle(title = "子 Agent", ghost = VaporGhostIcons.Bot)
        }
        item(key = "card-subagent") {
            SettingsCard {
                Column {
                    SettingsSwitchRow(
                        title = "启用子 Agent",
                        checked = subagentOn,
                        onCheckedChange = { viewModel.setSubagentEnabled(it) },
                    )
                    SettingsRowDivider()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            VaporText(
                                text = "回合上限",
                                modifier = Modifier.weight(1f),
                                style = OrchestrationRowTitle,
                                color = if (subagentOn) VaporColors.OnSurface else VaporColors.TextTertiary,
                            )
                            VaporText(
                                text = "${turns.roundToInt()} 回合",
                                style = OrchestrationValue,
                                color = VaporColors.OnSurfaceVariant,
                            )
                        }
                        VaporSlider(
                            value = turns,
                            onValueChange = { turns = it },
                            valueRange = 1f..20f,
                            enabled = subagentOn,
                            onValueChangeFinished = { viewModel.setMaxSubagentTurns(turns.roundToInt()) },
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Row(modifier = Modifier.fillMaxWidth()) {
                            VaporText(text = "1", style = VaporType.Caption, color = VaporColors.TextTertiary)
                            Spacer(Modifier.weight(1f))
                            VaporText(text = "20", style = VaporType.Caption, color = VaporColors.TextTertiary)
                        }
                    }
                }
            }
        }
        if (!subagentOn) {
            item(key = "subagent-off-hint") {
                VaporText(
                    text = "子 Agent 已关闭",
                    modifier = OrchestrationFootnote,
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                )
            }
        }
    }
}
