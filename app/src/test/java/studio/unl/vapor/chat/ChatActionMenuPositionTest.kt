// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import androidx.compose.ui.unit.IntOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatActionMenuPositionTest {

    @Test
    fun menuOpensBelowPressPointCenteredHorizontally() {
        val offset = placeChatMenu(
            pressX = 500,
            pressY = 800,
            menuWidth = 400,
            menuHeight = 300,
            windowWidth = 1080,
            windowHeight = 2400,
            gap = 10,
            edge = 20,
        )
        assertEquals(IntOffset(300, 810), offset)
    }

    @Test
    fun menuFlipsAbovePressPointWhenBottomIsTight() {
        val offset = placeChatMenu(
            pressX = 500,
            pressY = 2200,
            menuWidth = 400,
            menuHeight = 300,
            windowWidth = 1080,
            windowHeight = 2400,
            gap = 10,
            edge = 20,
        )
        // 下方 2210 + 300 超出 2380；翻到上方 2200 - 10 - 300 = 1890。
        assertEquals(IntOffset(300, 1890), offset)
    }

    @Test
    fun menuClampsHorizontallyInsideScreenEdges() {
        val nearLeft = placeChatMenu(
            pressX = 40,
            pressY = 600,
            menuWidth = 400,
            menuHeight = 200,
            windowWidth = 1080,
            windowHeight = 2400,
            gap = 10,
            edge = 20,
        )
        assertEquals(20, nearLeft.x)

        val nearRight = placeChatMenu(
            pressX = 1060,
            pressY = 600,
            menuWidth = 400,
            menuHeight = 200,
            windowWidth = 1080,
            windowHeight = 2400,
            gap = 10,
            edge = 20,
        )
        assertEquals(1080 - 400 - 20, nearRight.x)
    }

    @Test
    fun menuSticksToBottomEdgeWhenNeitherSideFits() {
        val offset = placeChatMenu(
            pressX = 540,
            pressY = 500,
            menuWidth = 400,
            menuHeight = 700,
            windowWidth = 1080,
            windowHeight = 1000,
            gap = 10,
            edge = 20,
        )
        // 下方 510 + 700 越界；上方 500 - 10 - 700 也越界，只能尽量贴底。
        assertEquals(1000 - 700 - 20, offset.y)
    }

    @Test
    fun menuPrefersGoingAboveWhenFlippedPositionIsStillInsideWindow() {
        val offset = placeChatMenu(
            pressX = 540,
            pressY = 900,
            menuWidth = 400,
            menuHeight = 300,
            windowWidth = 1080,
            windowHeight = 1000,
            gap = 10,
            edge = 20,
        )
        // 下方 910 + 300 越界，上方 900 - 10 - 300 = 590 合法。
        assertEquals(590, offset.y)
    }

    @Test
    fun rightAlignedMenuPinsRightEdgeToComposerInset() {
        // 长按气泡菜单：忽略按压点横坐标，右沿 = 窗口右缘 - rightInset（与聊天输入框卡片右沿对齐）。
        val nearLeft = placeChatMenu(
            pressX = 60,
            pressY = 800,
            menuWidth = 400,
            menuHeight = 300,
            windowWidth = 1080,
            windowHeight = 2400,
            gap = 10,
            edge = 20,
            rightInset = 50,
        )
        assertEquals(IntOffset(1080 - 50 - 400, 810), nearLeft)

        val nearRight = placeChatMenu(
            pressX = 1040,
            pressY = 800,
            menuWidth = 400,
            menuHeight = 300,
            windowWidth = 1080,
            windowHeight = 2400,
            gap = 10,
            edge = 20,
            rightInset = 50,
        )
        assertEquals(nearLeft, nearRight)
    }

    @Test
    fun rightAlignedMenuStillClampsInsideScreenEdges() {
        // 菜单过宽（或右侧内缩过大）时仍夹在安全边距内，不越过左缘。
        val offset = placeChatMenu(
            pressX = 500,
            pressY = 800,
            menuWidth = 1020,
            menuHeight = 300,
            windowWidth = 1080,
            windowHeight = 2400,
            gap = 10,
            edge = 20,
            rightInset = 50,
        )
        // 右对齐理论左沿 1080 - 50 - 1020 = 10，越过了左侧安全边距 20，夹回 20。
        assertEquals(20, offset.x)
    }
}