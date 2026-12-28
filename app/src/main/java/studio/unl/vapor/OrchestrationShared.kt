// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

// 原「编排」页各子页（现平铺在设置 → 能力）共用的字阶与行组件。

// 与「设置」页同一套字阶：15.5/21 行标题，12/16 行说明，13/18 行右侧值。
internal val OrchestrationRowTitle = VaporType.BodySmall.copy(
    fontSize = 15.5.sp,
    lineHeight = 21.sp,
    fontWeight = FontWeight.Medium,
)
internal val OrchestrationBody = VaporType.BodySmall.copy(fontSize = 13.5.sp, lineHeight = 20.sp)
internal val OrchestrationValue = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 18.sp)

internal val OrchestrationFootnote = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 8.dp)

/** 设置子页里的入口行：前导图标 + 标题 + 可选右侧值 + 箭头。 */
@Composable
internal fun OrchestrationLinkRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIconBadge(icon = icon, modifier = Modifier.padding(end = 12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            VaporText(
                text = title,
                style = SettingsTitleStyle,
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (value != null) {
            VaporText(
                text = value,
                modifier = Modifier.padding(start = 10.dp),
                style = OrchestrationValue,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
        VaporIcon(
            imageVector = VaporIcons.ChevronRight,
            contentDescription = null,
            modifier = Modifier.padding(start = 2.dp).size(20.dp),
            tint = VaporColors.TextTertiary,
        )
    }
}

/** 把 token 数缩成短文案：12345 → 12.3k，不足 1000 原样显示。 */
internal fun formatOrchTokenCount(tokens: Int): String =
    if (tokens >= 1000) {
        String.format(Locale.US, "%.1fk", tokens / 1000f).replace(".0k", "k")
    } else {
        tokens.toString()
    }