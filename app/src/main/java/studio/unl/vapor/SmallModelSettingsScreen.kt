// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Notes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.vaporSettingsContentPadding

/**
 * 设置 → 替补模型（原名「小模型」）：给各类轻量的总结 / 分析任务单独指定一个模型，
 * 并逐项开关哪些任务交给它做：
 * - 自动总结标题（默认关）；
 * - 闪记 AI 分析（归类 / 摘要 / 抽取字段 / 自动记入知识库；默认开）；
 * - 经验卡提炼与合并（默认开）；
 * - 自动化 · 学习的录制步骤总结（默认开）。
 * 后三项关闭后改由当前对话模型执行；未选择或所选模型失效时，这些任务统一回退到当前对话模型。
 */
@Composable
fun SmallModelSettingsScreen(
    settings: VaporSettings,
    onSettingsChange: (VaporSettings) -> Unit,
    onOpenProviders: () -> Unit,
    onBack: () -> Unit,
) {
    var showPicker by remember { mutableStateOf(false) }
    val smallModel = settings.smallModel
    val resolved = settings.resolveSmallModel()
    val selectionSummary = when {
        resolved != null -> "${resolved.first.name} · ${resolved.second.title}"
        smallModel.isConfigured -> "已失效"
        else -> "未选择"
    }
    VaporLazyPage(
        title = "替补模型",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-model") {
            VaporGroupTitle(title = "替补模型", ghost = VaporGhostIcons.Sparkle)
        }
        item(key = "card-model") {
            SettingsCard {
                // 模型名放标题下方单独一行，避免长模型名把标题挤成「选…」。
                SettingsLinkRow(
                    title = "选择替补模型",
                    subtitle = selectionSummary,
                    leadingIcon = Icons.Outlined.AutoAwesome,
                    onClick = { showPicker = true },
                )
                if (smallModel.isConfigured) {
                    SettingsRowDivider()
                    SettingsLinkRow(
                        title = "改回当前模型",
                        showChevron = false,
                        onClick = {
                            onSettingsChange(settings.copy(smallModel = smallModel.copy(providerId = "", modelId = "")))
                        },
                    )
                }
            }
        }

        item(key = "group-tasks") {
            VaporGroupTitle(title = "交给替补模型做的事", ghost = VaporGhostIcons.Tune)
        }
        item(key = "card-tasks") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "自动总结标题",
                    leadingIcon = Icons.Outlined.Bolt,
                    checked = smallModel.autoTitle,
                    onCheckedChange = { enabled ->
                        onSettingsChange(settings.copy(smallModel = smallModel.copy(autoTitle = enabled)))
                    },
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "闪记 AI 分析",
                    leadingIcon = Icons.Outlined.Bookmarks,
                    checked = smallModel.memoryAnalysis,
                    onCheckedChange = { enabled ->
                        onSettingsChange(settings.copy(smallModel = smallModel.copy(memoryAnalysis = enabled)))
                    },
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "经验卡提炼",
                    leadingIcon = Icons.Outlined.AutoAwesome,
                    checked = smallModel.experienceExtract,
                    onCheckedChange = { enabled ->
                        onSettingsChange(settings.copy(smallModel = smallModel.copy(experienceExtract = enabled)))
                    },
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "学习步骤总结",
                    leadingIcon = Icons.Outlined.Notes,
                    checked = smallModel.learnSummary,
                    onCheckedChange = { enabled ->
                        onSettingsChange(settings.copy(smallModel = smallModel.copy(learnSummary = enabled)))
                    },
                )
            }
        }
    }

    if (showPicker) {
        AgentModelSheet(
            settings = settings,
            onSelectModel = { providerId, modelId ->
                onSettingsChange(settings.copy(smallModel = smallModel.copy(providerId = providerId, modelId = modelId)))
                showPicker = false
            },
            onOpenProviders = {
                showPicker = false
                onOpenProviders()
            },
            onDismiss = { showPicker = false },
            // 高亮 / 副标题按已指定的替补模型来，而不是当前对话模型；未指定时传空引用（不高亮任何模型）。
            selected = RecentModelRef(smallModel.providerId, smallModel.modelId),
        )
    }
}