// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.vaporSettingsContentPadding

/**
 * 设置 → 虚拟屏：虚拟屏的预览性能、数量上限，以及一轮任务结束后的自动处理方式
 * （「自动交回给用户」移交给主屏前台、「释放以省电」释放后台虚拟屏）。
 */
@Composable
fun VirtualDisplaySettingsScreen(
    settings: VaporSettings,
    onSettingsChange: (VaporSettings) -> Unit,
    onBack: () -> Unit,
) {
    VaporLazyPage(
        title = "虚拟屏",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-display") {
            VaporGroupTitle(title = "画面与数量", ghost = VaporGhostIcons.Screen)
        }
        item(key = "card-display") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "虚拟屏高性能模式",
                    leadingIcon = Icons.Outlined.Speed,
                    checked = settings.virtualDisplayHighPerf,
                    onCheckedChange = { onSettingsChange(settings.copy(virtualDisplayHighPerf = it)) },
                )
                SettingsRowDivider()
                SettingsSeatsRow(
                    value = settings.virtualDisplayMaxCount,
                    onValueChange = { onSettingsChange(settings.copy(virtualDisplayMaxCount = it)) },
                )
            }
        }

        item(key = "group-finish") {
            VaporGroupTitle(title = "任务结束后", ghost = VaporGhostIcons.Bolt)
        }
        item(key = "card-finish") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "自动交回给用户",
                    leadingIcon = Icons.Outlined.OpenInNew,
                    checked = settings.virtualDisplayAutoHandBack,
                    onCheckedChange = { onSettingsChange(settings.copy(virtualDisplayAutoHandBack = it)) },
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "释放以省电",
                    leadingIcon = Icons.Outlined.BatteryFull,
                    checked = settings.virtualDisplayReleaseToSavePower,
                    onCheckedChange = { onSettingsChange(settings.copy(virtualDisplayReleaseToSavePower = it)) },
                )
                SettingsRowDivider()
                val delayEnabled = settings.virtualDisplayAutoHandBack || settings.virtualDisplayReleaseToSavePower
                val delaySec = VirtualDisplayReleaseDelay.normalize(settings.virtualDisplayReleaseDelaySec)
                SettingsSliderBlock(
                    title = "结束后延迟释放",
                    valueText = virtualDisplayDelayLabel(delaySec),
                    value = VirtualDisplayReleaseDelay.positionOf(delaySec),
                    valueRange = 0f..1f,
                    onValueChange = { raw ->
                        // 滑条位置按档位表换算：5 分钟内 5 秒一档，之后 10 分钟 / 20 分钟 / 40 分钟 / 1 小时 / 不释放。
                        val next = VirtualDisplayReleaseDelay.secondsAt(raw)
                        if (next != delaySec) {
                            onSettingsChange(settings.copy(virtualDisplayReleaseDelaySec = next))
                        }
                    },
                    enabled = delayEnabled,
                    minLabel = "立即",
                    maxLabel = "不释放",
                )
            }
        }
        }
}

/** 虚拟屏延迟释放的当前值文案：-1 显示「不释放」，0 显示「立即」，其余显示秒 / 分秒 / 分钟 / 小时。 */
internal fun virtualDisplayDelayLabel(seconds: Int): String {
    if (seconds == VirtualDisplayReleaseDelay.NEVER) return "不释放"
    val sec = seconds.coerceAtLeast(0)
    return when {
        sec == 0 -> "立即"
        sec < 60 -> "$sec 秒"
        sec == 3600 -> "1 小时"
        sec % 60 == 0 -> "${sec / 60} 分钟"
        else -> "${sec / 60} 分 ${sec % 60} 秒"
    }
}