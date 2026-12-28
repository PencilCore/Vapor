// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.VaporOptionSheet
import studio.unl.vapor.ui.theme.VaporColors

@Composable
fun HapticSettingsScreen(
    settings: HapticFeedbackSettings,
    onChange: (HapticFeedbackSettings) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = remember(context) { AgentStreamHaptics(context) }
    var showMotorSheet by remember { mutableStateOf(false) }

    val channelLabel = when (haptics.channel) {
        AgentStreamHaptics.Channel.PRIMITIVES -> "合成基元"
        AgentStreamHaptics.Channel.AMPLITUDE -> "振幅脉冲"
        AgentStreamHaptics.Channel.NONE -> "无可用振动器"
    }
    val beatEnabled = settings.enabled && settings.outputPulse

    fun commit(next: HapticFeedbackSettings) {
        onChange(next)
    }

    VaporLazyPage(
        title = "触感反馈",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-main") {
            VaporGroupTitle(title = "输出触感", ghost = VaporGhostIcons.Tune)
        }
        item(key = "card-main") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "启用触感反馈",
                    leadingIcon = Icons.Outlined.Vibration,
                    checked = settings.enabled,
                    onCheckedChange = { enabled ->
                        val next = settings.copy(enabled = enabled)
                        commit(next)
                        if (enabled) haptics.preview(next)
                    },
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "模型输出跟字",
                    leadingIcon = Icons.Outlined.GraphicEq,
                    checked = settings.outputPulse,
                    enabled = settings.enabled,
                    onCheckedChange = { commit(settings.copy(outputPulse = it)) },
                )
            }
        }

        item(key = "group-beat") {
            VaporGroupTitle(title = "跟字节奏", ghost = VaporGhostIcons.Sparkle)
        }
        item(key = "card-beat") {
            SettingsCard {
                SettingsSegmentBlock(
                    title = "跟字密度",
                    tabs = HapticBeat.entries.map { it.label },
                    selectedIndex = settings.beat.ordinal,
                    enabled = beatEnabled,
                    onSelect = { index ->
                        val next = settings.copy(beat = HapticBeat.entries[index])
                        commit(next)
                        if (next.enabled && next.outputPulse) haptics.preview(next)
                    },
                )
                SettingsRowDivider()
                SettingsSegmentBlock(
                    title = "力度",
                    tabs = HapticStrength.entries.map { it.label },
                    selectedIndex = settings.strength.ordinal,
                    enabled = beatEnabled,
                    onSelect = { index ->
                        val next = settings.copy(strength = HapticStrength.entries[index])
                        commit(next)
                        if (next.enabled && next.outputPulse) haptics.preview(next)
                    },
                )
            }
        }

        item(key = "group-accent") {
            VaporGroupTitle(title = "强调与收尾", ghost = VaporGhostIcons.Bolt)
        }
        item(key = "card-accent") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "标点强调",
                    checked = settings.accent,
                    enabled = beatEnabled,
                    onCheckedChange = { commit(settings.copy(accent = it)) },
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "收尾脉冲",
                    checked = settings.finishCue,
                    enabled = beatEnabled,
                    onCheckedChange = { commit(settings.copy(finishCue = it)) },
                )
            }
        }

        item(key = "group-device") {
            VaporGroupTitle(title = "设备", ghost = VaporGhostIcons.Screen)
        }
        item(key = "card-device") {
            SettingsCard {
                SettingsLinkRow(
                    title = "马达类型",
                    value = settings.motor.label,
                    leadingIcon = Icons.Outlined.GraphicEq,
                    showChevron = false,
                    onClick = { showMotorSheet = true },
                )
                SettingsRowDivider()
                SettingsLinkRow(
                    title = "当前设备通道",
                    value = channelLabel,
                    leadingIcon = Icons.Outlined.Apps,
                    showChevron = false,
                )
                SettingsRowDivider()
                SettingsLinkRow(
                    title = "试听",
                    leadingIcon = Icons.Outlined.PlayArrow,
                    titleColor = if (settings.enabled) VaporColors.Primary else VaporColors.TextTertiary,
                    enabled = settings.enabled,
                    showChevron = false,
                    onClick = { haptics.preview(settings.copy(enabled = true, outputPulse = true)) },
                )
            }
        }
    }

    if (showMotorSheet) {
        VaporOptionSheet(
            title = "马达类型",
            options = HapticMotor.entries.map { it.label },
            selectedIndex = settings.motor.ordinal,
            onSelect = { index ->
                showMotorSheet = false
                commit(settings.copy(motor = HapticMotor.entries[index]))
            },
            onDismissRequest = { showMotorSheet = false },
        )
    }
}