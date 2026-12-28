// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VaporCornerActionsTest {

    @Test
    fun rangeSelectionIndicesCoversInclusiveRangeInBothDirections() {
        assertEquals(2..5, rangeSelectionIndices(10, 2, 5))
        assertEquals(2..5, rangeSelectionIndices(10, 5, 2))
        assertEquals(3..3, rangeSelectionIndices(10, 3, 3))
        assertEquals(0..9, rangeSelectionIndices(10, 0, 9))
    }

    @Test
    fun rangeSelectionIndicesRejectsOutOfBounds() {
        assertNull(rangeSelectionIndices(0, 0, 0))
        assertNull(rangeSelectionIndices(5, -1, 2))
        assertNull(rangeSelectionIndices(5, 1, 5))
        assertNull(rangeSelectionIndices(5, 2, 99))
    }

    @Test
    fun rangePickTapTakesFirstTapAsStartOnly() {
        // 连选打开后：第一次点谁，谁就是起点，还不出区间。
        assertEquals("c1" to null, rangePickTap(startId = null, tappedId = "c1"))
        assertEquals("c5" to null, rangePickTap(startId = null, tappedId = "c5"))
    }

    @Test
    fun rangePickTapTakesSecondTapAsEnd() {
        // 第二次点谁，谁就是终点：区间 = 起点..终点，由调用方按列表顺序归一（向上向下都行）。
        assertEquals("c1" to "c9", rangePickTap(startId = "c1", tappedId = "c9"))
        assertEquals("c9" to "c1", rangePickTap(startId = "c9", tappedId = "c1"))
        // 两次点同一行：只选这一行。
        assertEquals("c4" to "c4", rangePickTap(startId = "c4", tappedId = "c4"))
    }

    @Test
    fun rangePickTapPairFeedsSelectionIndices() {
        val (start, end) = rangePickTap(startId = "b", tappedId = "d")
        val order = listOf("a", "b", "c", "d", "e")
        val indices = rangeSelectionIndices(order.size, order.indexOf(start), order.indexOf(end))
        assertEquals(listOf("b", "c", "d"), indices?.let { order.subList(it.first, it.last + 1) })
    }
}