// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporInputDialog
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.vaporSettingsContentPadding

/** 重试时长文案：按秒显示，满 1 分钟显示「1 分钟」。 */
internal fun formatRetryDuration(ms: Int): String {
    val maxSeconds = VaporSettings.MAX_MODEL_RETRY_BASE_DELAY_MS / 1000
    val seconds = (ms / 1000).coerceIn(1, maxSeconds)
    return if (seconds >= maxSeconds) "1 分钟" else "$seconds 秒"
}

/** 设置首页「模型重试」行右侧摘要：最多尝试次数 + 重试时长。 */
internal fun modelRetrySummary(settings: VaporSettings): String {
    val attempts = settings.modelRetryMaxAttempts.coerceIn(
        VaporSettings.MIN_MODEL_RETRY_ATTEMPTS,
        VaporSettings.MAX_MODEL_RETRY_ATTEMPTS,
    )
    val retryDelayMs = settings.modelRetryBaseDelayMs.coerceIn(
        VaporSettings.MIN_MODEL_RETRY_BASE_DELAY_MS,
        VaporSettings.MAX_MODEL_RETRY_BASE_DELAY_MS,
    )
    return "$attempts 次 · ${formatRetryDuration(retryDelayMs)}"
}

/**
 * 设置 → 模型 → 模型重试（二级页）：模型请求自动重试。
 *
 * - 模型请求最多尝试次数：1–5 次为固定快捷档位；分段最右侧的「自定义」档位点开可输入
 *   1–30 次，已设自定义值时该档位直接显示当前次数（如「12 次」）。
 * - 重试时长：每次重试前固定等待这么久，1 秒–1 分钟滑杆，步进 1 秒。
 */
@Composable
fun ModelRetrySettingsScreen(
    settings: VaporSettings,
    onSettingsChange: (VaporSettings) -> Unit,
    onBack: () -> Unit,
) {
    val minAttempts = VaporSettings.MIN_MODEL_RETRY_ATTEMPTS
    val maxAttempts = VaporSettings.MAX_MODEL_RETRY_ATTEMPTS
    val attempts = settings.modelRetryMaxAttempts.coerceIn(minAttempts, maxAttempts)
    val retryDelayMs = settings.modelRetryBaseDelayMs.coerceIn(
        VaporSettings.MIN_MODEL_RETRY_BASE_DELAY_MS,
        VaporSettings.MAX_MODEL_RETRY_BASE_DELAY_MS,
    )
    val presetRange = minAttempts..VaporSettings.PRESET_MODEL_RETRY_ATTEMPTS
    val presetCount = presetRange.count()
    val isCustom = attempts > VaporSettings.PRESET_MODEL_RETRY_ATTEMPTS
    var showCustomDialog by remember { mutableStateOf(false) }

    VaporLazyPage(
        title = "模型重试",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-retry") {
            VaporGroupTitle(title = "重试策略", ghost = VaporGhostIcons.Refresh)
        }
        item(key = "card-retry") {
            SettingsCard {
                SettingsSegmentBlock(
                    title = "模型请求最多尝试次数",
                    tabs = presetRange.map { "$it 次" } + (if (isCustom) "$attempts 次" else "自定义"),
                    selectedIndex = if (isCustom) presetCount else attempts - minAttempts,
                    onSelect = { index ->
                        if (index >= presetCount) {
                            showCustomDialog = true
                        } else {
                            onSettingsChange(settings.copy(modelRetryMaxAttempts = minAttempts + index))
                        }
                    },
                )
                SettingsRowDivider()
                SettingsSliderBlock(
                    title = "重试时长",
                    valueText = formatRetryDuration(retryDelayMs),
                    value = retryDelayMs.toFloat(),
                    valueRange = VaporSettings.MIN_MODEL_RETRY_BASE_DELAY_MS.toFloat()..
                        VaporSettings.MAX_MODEL_RETRY_BASE_DELAY_MS.toFloat(),
                    onValueChange = { raw ->
                        val step = VaporSettings.MODEL_RETRY_BASE_DELAY_STEP_MS
                        val next = ((raw / step).roundToInt() * step).coerceIn(
                            VaporSettings.MIN_MODEL_RETRY_BASE_DELAY_MS,
                            VaporSettings.MAX_MODEL_RETRY_BASE_DELAY_MS,
                        )
                        if (next != retryDelayMs) {
                            onSettingsChange(settings.copy(modelRetryBaseDelayMs = next))
                        }
                    },
                    minLabel = "1 秒",
                    maxLabel = "1 分钟",
                )
            }
        }
    }

    if (showCustomDialog) {
        VaporInputDialog(
            title = "自定义最多尝试次数",
            initialValue = if (isCustom) attempts.toString() else "",
            confirmText = "保存",
            onConfirm = { raw ->
                val parsed = raw.trim().toIntOrNull()
                if (parsed != null) {
                    onSettingsChange(
                        settings.copy(
                            modelRetryMaxAttempts = parsed.coerceIn(minAttempts, maxAttempts),
                        ),
                    )
                }
                showCustomDialog = false
            },
            onDismiss = { showCustomDialog = false },
            dismissText = "取消",
            placeholder = "输入 $minAttempts–$maxAttempts 的整数",
            message = "范围 $minAttempts–$maxAttempts 次（含首次）；1 表示关闭自动重试。",
        )
    }
}