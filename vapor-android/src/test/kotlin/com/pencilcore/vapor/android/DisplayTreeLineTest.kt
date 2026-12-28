// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayTreeLineTest {
    @Test
    fun formatsCompactNodeLine() {
        // 缩进 1 空格/层，只保留中心坐标，标记单字。
        assertEquals(
            "「返回」#back[点](84,78)",
            VaporAccessibilityService.formatDisplayNodeLine(0, "返回", "back", "点", 84, 78),
        )
        assertEquals(
            "   「设置为默认」#title(100,200)",
            VaporAccessibilityService.formatDisplayNodeLine(3, "设置为默认", "title", "", 100, 200),
        )
        // 无文字的节点不写「（无文字）」占位，只留 id / 标记 / 坐标。
        assertEquals(
            "  #icon[点](1040,160)",
            VaporAccessibilityService.formatDisplayNodeLine(2, "", "icon", "点", 1040, 160),
        )
        // 缩进最多 6 层（旧格式按 2 空格 × 深度，最深能到 60 个空格）。
        assertEquals(
            "      (5,6)",
            VaporAccessibilityService.formatDisplayNodeLine(25, "", "", "", 5, 6),
        )
    }

    @Test
    fun truncatesLongLabelsAndIdsToOneLine() {
        val line = VaporAccessibilityService.formatDisplayNodeLine(
            1,
            "x".repeat(240),
            "a".repeat(40),
            "点滚",
            7,
            8,
        )
        assertEquals(
            " 「" + "x".repeat(100) + "…」#" + "a".repeat(24) + "[点滚](7,8)",
            line,
        )
    }

    @Test
    fun addsHintAndClassNameForUnlabeledNodes() {
        // 可编辑输入框：空文字时用 hintText 说明它是什么输入框。
        assertEquals(
            " #input[输]提示「发消息…」(425,2181)",
            VaporAccessibilityService.formatDisplayNodeLine(1, "", "input", "输", 425, 2181, hint = "发消息…"),
        )
        // 无文字、无提示的节点补控件类名，方便判断它是图标按钮还是文本。
        assertEquals(
            "  #icon[点]<ImageView>(1040,160)",
            VaporAccessibilityService.formatDisplayNodeLine(2, "", "icon", "点", 1040, 160, className = "ImageView"),
        )
        // 有文字时不加控件类名（省 token）。
        assertEquals(
            "「发送」#send[点](941,2189)",
            VaporAccessibilityService.formatDisplayNodeLine(0, "发送", "send", "点", 941, 2189),
        )
    }

    @Test
    fun summarizesEditableFieldsForUiHeader() {
        val fields = listOf(
            DisplayEditableField(
                label = "",
                hint = "发消息…",
                viewId = "input",
                focused = false,
                boundsLeft = 40,
                boundsTop = 2128,
                boundsRight = 810,
                boundsBottom = 2235,
            ),
            DisplayEditableField(
                label = "搜索",
                hint = "",
                viewId = null,
                focused = true,
                boundsLeft = 0,
                boundsTop = 100,
                boundsRight = 200,
                boundsBottom = 160,
            ),
        )
        val summary = VaporAccessibilityService.formatEditableSummary(fields)
        assertEquals(
            "可编辑输入框 2 个（直接 tap 中心坐标后即可 display(action=\"text\") 输入，delete 可清除）：\n" +
                " · #input「发消息…」中心(425,2181) 范围(40,2128)-(810,2235) 未聚焦\n" +
                " · 「搜索」中心(100,130) 范围(0,100)-(200,160) 已聚焦",
            summary,
        )
        assertEquals("", VaporAccessibilityService.formatEditableSummary(emptyList()))
    }
}