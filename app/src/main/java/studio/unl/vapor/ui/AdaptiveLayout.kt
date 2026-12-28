// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.theme.VaporSize

/**
 * 宽屏双栏布局的纯函数工具（不依赖 Compose 运行时，可直接单测）。
 *
 * 输入宽度一律是「已按界面缩放折算后的 dp」（即 [studio.unl.vapor.VaporDisplayScale] 里的
 * 局部密度下的窗口宽度），所以放大界面缩放会更晚进入双栏，语义正确。
 */

/** 窗口宽（dp）达到阈值即启用「左侧会话栏 + 右栏内容」双栏布局；竖屏手机与窄分屏窗保持单栏。 */
fun vaporIsTwoPane(width: Dp): Boolean = width >= VaporSize.TwoPaneMinWidth

/** 双栏左侧会话栏宽度：按窗口宽度 32% 取，钳在 280–340dp 之间（720→280，915→293，1280→340）。 */
fun vaporSidebarWidth(width: Dp): Dp =
    (width * 0.32f).coerceIn(VaporSize.SidebarMinWidth, VaporSize.SidebarMaxWidth)

/** 双栏右栏（内容区）宽度 = 窗口宽 − 侧栏宽。 */
fun vaporContentPaneWidth(width: Dp): Dp =
    (width - vaporSidebarWidth(width)).coerceAtLeast(0.dp)