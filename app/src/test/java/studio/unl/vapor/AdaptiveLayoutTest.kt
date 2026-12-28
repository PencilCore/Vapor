// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.ui.vaporContentPaneWidth
import studio.unl.vapor.ui.vaporIsTwoPane
import studio.unl.vapor.ui.vaporSidebarWidth

class AdaptiveLayoutTest {
    @Test
    fun twoPaneStartsAt720Dp() {
        // 竖屏手机（~360-430dp）与 16:9 老手机横屏（~640dp）保持单栏。
        assertFalse(vaporIsTwoPane(360.dp))
        assertFalse(vaporIsTwoPane(600.dp))
        assertFalse(vaporIsTwoPane(719.dp))
        // 折线本身、平板横屏、宽分屏窗进入双栏。
        assertTrue(vaporIsTwoPane(720.dp))
        assertTrue(vaporIsTwoPane(915.dp))
        assertTrue(vaporIsTwoPane(1280.dp))
    }

    @Test
    fun sidebarWidthIs32PercentClampedTo280Through340() {
        // 720 × 0.32 = 230.4 → 钳到下界 280。
        assertEquals(280f, vaporSidebarWidth(720.dp).value, 0.001f)
        // 915 × 0.32 = 292.8（区间内）。
        assertEquals(292.8f, vaporSidebarWidth(915.dp).value, 0.01f)
        // 1000 × 0.32 = 320（区间内）。
        assertEquals(320f, vaporSidebarWidth(1000.dp).value, 0.01f)
        // 1280 × 0.32 = 409.6 → 钳到上界 340。
        assertEquals(340f, vaporSidebarWidth(1280.dp).value, 0.001f)
    }

    @Test
    fun contentPaneTakesTheRest() {
        assertEquals(940f, vaporContentPaneWidth(1280.dp).value, 0.001f)
        assertEquals(440f, vaporContentPaneWidth(720.dp).value, 0.001f)
    }
}