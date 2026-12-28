// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporSize

/**
 * 主界面底部浮动底栏：左侧三个分页入口（会话 / 库 / 自动化）玻璃停靠条，
 * 右侧独立圆形「新对话」。记忆库与闪记统称为「库」、合并成一个入口（页内分段：记忆库｜闪记，记录并入闪记页签、懒加载），
 * 「自动化」内含经验库｜学习｜计划任务三个分段。
 */
@Composable
internal fun HomeDock(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onNewConversation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dockShape = VaporCorners.Bottom
    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = VaporSize.ChatBarPadding, end = VaporSize.ChatBarPadding, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(56.dp)
                .clip(dockShape)
                .background(VaporColors.ComposerSurface.copy(alpha = 0.94f))
                .border(1.dp, VaporColors.ComposerBorder, dockShape)
                .padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            HomeDockItem(
                icon = Icons.Outlined.ChatBubbleOutline,
                label = "会话",
                accent = selectedTab == 0,
                onClick = { onSelectTab(0) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            HomeDockItem(
                icon = Icons.Outlined.MenuBook,
                label = "库",
                accent = selectedTab == 1,
                onClick = { onSelectTab(1) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            HomeDockItem(
                icon = Icons.Outlined.AutoAwesome,
                label = "自动化",
                accent = selectedTab == 2,
                onClick = { onSelectTab(2) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
        // 独立圆形主操作：近白强调色底 + 黑色加号，和对话页发送键同一套黑白反转语言。
        val interaction = rememberVaporInteractionSource()
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(VaporColors.Primary)
                .then(Modifier.vaporPressOverlay(interaction, color = VaporColors.OnPrimary.copy(alpha = 0.18f)))
                .vaporClickable(interaction, onClick = onNewConversation)
                .semantics(mergeDescendants = true) {},
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Add,
                contentDescription = VaporI18n.localize("新对话"),
                modifier = Modifier.size(26.dp),
                tint = VaporColors.OnPrimary,
            )
        }
    }
}

@Composable
private fun HomeDockItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
) {
    val interaction = rememberVaporInteractionSource()
    // 选中态切换时图标颜色短促渐变，配合分页滑动给出明确的当前页反馈。
    val tint by animateColorAsState(
        targetValue = if (accent) VaporColors.Primary else VaporColors.OnSurfaceVariant,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "homeDockItemTint",
    )
    // 只显示图标、不显示文字：三个分页入口纯图标化，无障碍描述仍保留原名称。
    Box(
        modifier = modifier
            .clip(VaporCorners.BottomItem)
            .then(Modifier.vaporPressOverlay(interaction, color = VaporColors.StateOverlayPress))
            .vaporClickable(interaction, onClick = onClick)
            .semantics {
                contentDescription = VaporI18n.localize(label)
                selected = accent
            },
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = tint,
        )
    }
}
