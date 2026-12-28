// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.vaporSettingsContentPadding

/**
 * 设置 → 能力与性能 → 性能与省电：原「加速模式」（含「加速时降低思考」）与「省电策略」两页合并为一页。
 * - 性能：加速模式开关（更少的往返、更低的延迟），开启后显示「加速时降低思考」；
 * - 省电策略：档位（不启用 / 智能 / 极致）+ 前台屏时恒亮屏（操作真实主屏期间持有屏幕常亮锁，不受档位影响）；
 *   触发条件（仅非「不启用」时显示）：跟随系统省电模式、电量低于阈值自动进入（智能档）、插电时自动退出；
 *   标题旁注实时显示当前生效档位（正常 / 省电中 / 极致省电）。
 * 实际效果由 [PowerPolicy] 求值、经 VaporEffects 统一下发给各消费方（模糊 / Logo / 悬浮球 / 壁纸 / 虚拟屏 / 语音唤醒）；
 * 前台屏恒亮屏由 [studio.unl.vapor.overlay.ForegroundScreenAwakeHost] 监听前台操作状态获取 / 释放屏幕常亮锁。
 */
@Composable
fun PowerSaveSettingsScreen(
    settings: VaporSettings,
    onSettingsChange: (VaporSettings) -> Unit,
    onBack: () -> Unit,
) {
    val current = settings.powerSave.normalized()
    val modeIndex = PowerSaveSettings.MODES.indexOf(current.mode).coerceAtLeast(0)
    val level = rememberPowerLevel(current)

    VaporLazyPage(
        title = "性能与省电",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-speed") {
            VaporGroupTitle(title = "性能", ghost = VaporGhostIcons.Bolt)
        }
        item(key = "card-speed") {
            SettingsCard {
                Column {
                    SettingsSwitchRow(
                        title = "加速模式",
                        leadingIcon = Icons.Outlined.Bolt,
                        checked = settings.speedMode,
                        onCheckedChange = { onSettingsChange(settings.copy(speedMode = it)) },
                    )
                    if (settings.speedMode) {
                        SettingsRowDivider()
                        SettingsSwitchRow(
                            title = "加速时降低思考",
                            leadingIcon = Icons.Outlined.Speed,
                            checked = settings.speedLowThinking,
                            onCheckedChange = { onSettingsChange(settings.copy(speedLowThinking = it)) },
                        )
                    }
                }
            }
        }
        item(key = "group-power-mode") {
            VaporGroupTitle(title = "省电策略", aside = level.label, ghost = VaporGhostIcons.Bolt)
        }
        item(key = "card-power-mode") {
            SettingsCard {
                Column {
                    SettingsSegmentBlock(
                        title = "档位",
                        tabs = PowerSaveSettings.MODES.map { powerSaveModeLabel(it) },
                        selectedIndex = modeIndex,
                        onSelect = { index ->
                            onSettingsChange(
                                settings.copy(
                                    powerSave = current.copy(mode = PowerSaveSettings.MODES[index]).normalized(),
                                ),
                            )
                        },
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        title = "前台屏时恒亮屏",
                        subtitle = "操作真实主屏期间保持屏幕常亮",
                        leadingIcon = Icons.Outlined.LightMode,
                        checked = current.keepScreenOnForeground,
                        onCheckedChange = {
                            onSettingsChange(
                                settings.copy(powerSave = current.copy(keepScreenOnForeground = it).normalized()),
                            )
                        },
                    )
                }
            }
        }
        if (current.mode != PowerSaveSettings.MODE_OFF) {
            item(key = "group-power-trigger") {
                VaporGroupTitle(title = "触发条件", ghost = VaporGhostIcons.Info)
            }
            item(key = "card-power-trigger") {
                SettingsCard {
                    Column {
                        if (current.mode == PowerSaveSettings.MODE_SMART) {
                            SettingsSwitchRow(
                                title = "跟随系统省电模式",
                                leadingIcon = Icons.Outlined.BatteryFull,
                                checked = current.followSystem,
                                onCheckedChange = {
                                    onSettingsChange(
                                        settings.copy(powerSave = current.copy(followSystem = it).normalized()),
                                    )
                                },
                            )
                            SettingsRowDivider()
                            SettingsSliderBlock(
                                title = "电量低于阈值自动进入",
                                valueText = if (current.batteryThreshold <= 0) "不启用" else "${current.batteryThreshold}%",
                                value = current.batteryThreshold.toFloat(),
                                valueRange = 0f..PowerSaveSettings.MAX_THRESHOLD.toFloat(),
                                onValueChange = { raw ->
                                    val rounded = raw.roundToInt()
                                    if (rounded != current.batteryThreshold) {
                                        onSettingsChange(
                                            settings.copy(
                                                powerSave = current.copy(batteryThreshold = rounded).normalized(),
                                            ),
                                        )
                                    }
                                },
                                minLabel = "不启用",
                                maxLabel = "${PowerSaveSettings.MAX_THRESHOLD}%",
                            )
                            SettingsRowDivider()
                        }
                        SettingsSwitchRow(
                            title = "插电时自动退出",
                            leadingIcon = Icons.Outlined.Bolt,
                            checked = current.exitWhenCharging,
                            onCheckedChange = {
                                onSettingsChange(
                                    settings.copy(powerSave = current.copy(exitWhenCharging = it).normalized()),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun powerSaveModeLabel(mode: String): String = when (mode) {
    PowerSaveSettings.MODE_OFF -> "不启用"
    PowerSaveSettings.MODE_ULTRA -> "极致"
    else -> "智能"
}