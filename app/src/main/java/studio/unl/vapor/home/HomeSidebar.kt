// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.HomeModeFilterSwitch
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporLogo
import studio.unl.vapor.ui.components.VaporSolidIcons
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporSize

/**
 * 宽屏双栏布局的左侧常驻会话栏：顶部一行「Logo + 任务/聊天模式筛选 + 多选 / 会话管理 / 设置」，
 * 下面整块是主界面（会话列表）本身——与单栏时的会话列表是同一个 [HomeSurface]，筛选 / 多选 / 滚动状态互通。
 *
 * 右栏（内容区）负责 对话 / 虚拟屏 / 工作台 / 设置 / 库 / 用量 / 自动化 等页面；在这里点会话、新建对话，
 * 都通过 [onOpenConversation] 让右栏切回对话。
 */
@Composable
fun HomeSidebar(
    width: Dp,
    viewModel: ChatViewModel,
    home: HomeUiState,
    /** 底部 dock 高亮的分页：0 = 对话（含虚拟屏 / 工作台），1 = 库，2 = 自动化；由右栏路由 depth 派生。 */
    activeNavTab: Int,
    /** 底部 dock 点按：切右栏到 对话 / 库 / 自动化。 */
    onNavigateTab: (Int) -> Unit,
    onOpenConversation: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenMemory: () -> Unit,
    activeModelLabel: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(width)
            .fillMaxHeight()
            .background(VaporColors.SurfaceOpaque.copy(alpha = 0.86f))
            .drawBehind {
                // 右侧 1dp 分隔线（画在内部最后一列像素，不占布局宽度）。
                val stroke = 1.dp.toPx()
                drawRect(
                    color = VaporColors.OutlineVariant,
                    topLeft = Offset(size.width - stroke, 0f),
                    size = Size(stroke, size.height),
                )
            }
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(VaporSize.SidebarBarHeight)
                .padding(start = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporLogo(
                modifier = Modifier.size(24.dp),
                playing = false,
                tint = VaporColors.LogoAccent,
                contentDescription = null,
            )
            Spacer(Modifier.width(10.dp))
            HomeModeFilterSwitch(
                selected = home.modeFilter,
                onSelect = { home.modeFilter = it },
            )
            Spacer(Modifier.weight(1f))
            // 多选入口：点一下进入多选模式（再点退出），会话行出现复选框，可批量分享 / 标签 / 归档 / 删除。
            VaporIconButton(
                icon = VaporSolidIcons.MultiSelect,
                contentDescription = VaporI18n.localize(if (home.selectionMode) "退出多选" else "多选对话"),
                onClick = {
                    home.selectionMode = !home.selectionMode
                    home.selectedIds = emptySet()
                },
                tint = if (home.selectionMode) VaporColors.Primary else VaporColors.IconAccent,
                buttonSize = 36.dp,
                iconSize = 20.dp,
            )
            VaporIconButton(
                icon = VaporSolidIcons.SessionManage,
                contentDescription = VaporI18n.localize("会话管理"),
                onClick = { home.sessionManagerOpen = true },
                buttonSize = 36.dp,
                iconSize = 20.dp,
            )
            VaporIconButton(
                icon = VaporSolidIcons.Settings,
                contentDescription = VaporI18n.localize("设置"),
                onClick = onOpenSettings,
                buttonSize = 36.dp,
                iconSize = 20.dp,
            )
        }
        HomeSurface(
            viewModel = viewModel,
            home = home,
            active = true,
            sidebar = true,
            onEnterConversation = onOpenConversation,
            onOpenSettings = onOpenSettings,
            onOpenProviders = onOpenProviders,
            onOpenMemory = onOpenMemory,
            activeModelLabel = activeModelLabel,
            currentConversationId = viewModel.currentConversationId,
            dockSelectedTab = activeNavTab,
            onDockSelect = onNavigateTab,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )
    }
}