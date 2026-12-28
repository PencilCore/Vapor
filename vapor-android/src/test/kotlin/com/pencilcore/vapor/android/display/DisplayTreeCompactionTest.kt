// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayTreeCompactionTest {
    @Test
    fun dropsNonInteractiveDecorativeSymbols() {
        val c = DisplayTreeCompaction()
        assertFalse(c.shouldEmit("·", 100, 200, interactive = false))
        assertFalse(c.shouldEmit("›", 100, 200, interactive = false))
        assertFalse(c.shouldEmit(" | ", 100, 200, interactive = false))
        // 装饰符号即使可点也保留（可能是图标按钮）。
        assertTrue(c.shouldEmit("›", 100, 200, interactive = true))
    }

    @Test
    fun dedupesSameLabelAtNearbyCoordinates() {
        val c = DisplayTreeCompaction()
        assertTrue(c.shouldEmit("关注", 900, 1200, interactive = false))
        // 父容器与子控件暴露同一段文字、坐标几乎重合：只留一条。
        assertFalse(c.shouldEmit("关注", 902, 1203, interactive = false))
        // 列表里另一个位置的同名按钮不是重复项，保留。
        assertTrue(c.shouldEmit("关注", 900, 2400, interactive = false))
    }

    @Test
    fun keepsInteractiveNodeWhenNonInteractiveTextCameFirst() {
        val c = DisplayTreeCompaction()
        assertTrue(c.shouldEmit("发布", 540, 2000, interactive = false))
        // 同位置随后出现带 [点] 的按钮：保留可交互这条，之后重复的不可交互节点都丢掉。
        assertTrue(c.shouldEmit("发布", 540, 2000, interactive = true))
        assertFalse(c.shouldEmit("发布", 541, 2001, interactive = false))
        assertFalse(c.shouldEmit("发布", 540, 2000, interactive = true))
    }

    @Test
    fun emptyLabelsAreAlwaysPassedThrough() {
        val c = DisplayTreeCompaction()
        assertTrue(c.shouldEmit("", 10, 10, interactive = true))
        assertTrue(c.shouldEmit("", 10, 10, interactive = true))
    }
}