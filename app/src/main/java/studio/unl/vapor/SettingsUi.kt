// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSlider
import studio.unl.vapor.ui.components.VaporStepSlider
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

// ── 设置页统一组件（设置首页与所有二级设置页共用同一套卡片语言） ─────────────────
//
// 设计约定：
// - 一个分组 = VaporGroupTitle + 一张 SettingsCard（Surface1 底 + 1dp ComposerBorder + 8dp 圆角）。
// - 卡片内一行 = SettingsLinkRow / SettingsSwitchRow / SettingsSegmentBlock / SettingsSliderBlock / SettingsFieldBlock，
//   行间用 SettingsRowDivider 分隔；标题统一 15.5sp Medium，说明统一 12sp 三级文字。
// - 每个入口行带 SettingsIconBadge 前导图标（主色 12% 浅底 + 主色线性图标），方便扫读。

/** 设置项标题字：14sp–16sp 区间统一 15.5sp / 21sp 行高 / Medium。 */
internal val SettingsTitleStyle = VaporType.BodySmall.copy(
    fontSize = 15.5.sp,
    lineHeight = 21.sp,
    fontWeight = FontWeight.Medium,
)

/** 设置项说明字：12sp / 16sp 行高，三级文字色。 */
internal val SettingsSummaryStyle = VaporType.Caption.copy(
    fontSize = 12.sp,
    lineHeight = 16.sp,
)

/** 设置项前导图标：34dp 圆角块 + 19dp 线性图标，主色 12% 浅底。 */
@Composable
internal fun SettingsIconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = VaporColors.Primary,
) {
    Box(
        modifier = modifier
            .size(34.dp)
            .clip(VaporCorners.Soft)
            .background(tint.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(19.dp),
            tint = tint,
        )
    }
}

/** 卡片内块的标题行：左标题 + 可选右侧当前值。 */
@Composable
internal fun SettingsBlockHeader(
    title: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporText(
            text = title,
            modifier = Modifier.weight(1f),
            style = SettingsTitleStyle,
            color = if (enabled) VaporColors.OnSurface else VaporColors.OnSurface.copy(alpha = 0.5f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!value.isNullOrBlank()) {
            VaporText(
                text = value,
                modifier = Modifier.padding(start = 12.dp),
                style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** Segmented block: title plus VaporUI pill tabs on an inset container surface. */
@Composable
internal fun SettingsSegmentBlock(
    title: String,
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    equalWidth: Boolean = true,
    small: Boolean = true,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .alpha(if (enabled) 1f else 0.55f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SettingsBlockHeader(title = title, enabled = enabled)
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(VaporCorners.Pill)
                .background(VaporColors.SurfaceContainer)
                .padding(3.dp),
        ) {
            VaporSegmentedTabs(
                tabs = tabs,
                selectedIndex = selectedIndex,
                onSelect = { index -> if (enabled) onSelect(index) },
                small = small,
                equalWidth = equalWidth,
            )
        }
    }
}

/** 滑杆块：标题 + 右侧当前值 + 滑杆 + 可选两端刻度说明。 */
@Composable
internal fun SettingsSliderBlock(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
    minLabel: String? = null,
    maxLabel: String? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .alpha(if (enabled) 1f else 0.55f),
    ) {
        SettingsBlockHeader(title = title, value = valueText, enabled = enabled)
        Spacer(Modifier.height(2.dp))
        VaporSlider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            enabled = enabled,
            onValueChangeFinished = onValueChangeFinished,
        )
        if (minLabel != null || maxLabel != null) {
            Row(modifier = Modifier.fillMaxWidth()) {
                VaporText(
                    text = minLabel.orEmpty(),
                    style = SettingsSummaryStyle,
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                VaporText(
                    text = maxLabel.orEmpty(),
                    style = SettingsSummaryStyle,
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 分档滑杆块：标题 + 右侧当前档位 + 分档滑块 + 各档标签。 */
@Composable
internal fun SettingsStepSliderBlock(
    title: String,
    valueText: String,
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .alpha(if (enabled) 1f else 0.55f),
    ) {
        SettingsBlockHeader(title = title, value = valueText, enabled = enabled)
        Spacer(Modifier.height(2.dp))
        VaporStepSlider(
            selectedIndex = selectedIndex,
            onSelect = { index -> if (enabled) onSelect(index) },
            stopCount = labels.size,
            labels = labels,
            enabled = enabled,
            contentDescription = VaporI18n.localize(title) + "：" + VaporI18n.localize(valueText),
        )
    }
}

/** 输入框块：标题 + 输入框。 */
@Composable
internal fun SettingsFieldBlock(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    enabled: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        VaporText(
            text = label,
            style = SettingsTitleStyle,
            color = if (enabled) VaporColors.OnSurface else VaporColors.OnSurface.copy(alpha = 0.5f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        VaporTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = placeholder,
            enabled = enabled,
            visualTransformation = visualTransformation,
        )
    }
}

/** 卡片内子分组小标题（如服务商/敏感工具分组），左侧主色半粗小字，可带右侧计数。 */
@Composable
internal fun SettingsSubLabel(
    text: String,
    modifier: Modifier = Modifier,
    aside: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporText(
            text = text,
            modifier = Modifier.weight(1f),
            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
            color = VaporColors.Primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!aside.isNullOrBlank()) {
            VaporText(
                text = aside,
                modifier = Modifier.padding(start = 10.dp),
                style = SettingsSummaryStyle,
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

/** 页面脚注说明：卡片外、靠左的三级小字。 */
@Composable
internal fun SettingsFootnote(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = VaporColors.TextTertiary,
) {
    VaporText(
        text = text,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 4.dp),
        style = SettingsSummaryStyle.copy(lineHeight = 17.sp),
        color = color,
    )
}

/** 卡片内的操作块：统一 14dp 内边距，放按钮 / 结果提示。 */
@Composable
internal fun SettingsActionBlock(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        content = content,
    )
}