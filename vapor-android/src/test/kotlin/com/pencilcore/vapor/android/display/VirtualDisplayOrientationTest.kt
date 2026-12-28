// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 横竖屏方向纯逻辑：方向判定、参数解析、宽高互换（不改变长边 / 短边大小）。 */
class VirtualDisplayOrientationTest {
    @Test
    fun `orientation is decided by width versus height`() {
        assertEquals(VirtualDisplayOrientation.PORTRAIT, VirtualDisplayOrientation.of(1080, 2400))
        assertEquals(VirtualDisplayOrientation.LANDSCAPE, VirtualDisplayOrientation.of(2400, 1080))
        // 正方形按竖屏处理（避免抖动）
        assertEquals(VirtualDisplayOrientation.PORTRAIT, VirtualDisplayOrientation.of(1000, 1000))
    }

    @Test
    fun `parse accepts model wire names and chinese aliases`() {
        assertEquals(VirtualDisplayOrientation.LANDSCAPE, VirtualDisplayOrientation.parse("landscape"))
        assertEquals(VirtualDisplayOrientation.LANDSCAPE, VirtualDisplayOrientation.parse(" LANDSCAPE "))
        assertEquals(VirtualDisplayOrientation.LANDSCAPE, VirtualDisplayOrientation.parse("横屏"))
        assertEquals(VirtualDisplayOrientation.PORTRAIT, VirtualDisplayOrientation.parse("portrait"))
        assertEquals(VirtualDisplayOrientation.PORTRAIT, VirtualDisplayOrientation.parse("竖屏"))
        assertNull(VirtualDisplayOrientation.parse(""))
        assertNull(VirtualDisplayOrientation.parse(null))
        assertNull(VirtualDisplayOrientation.parse("diagonal"))
    }

    @Test
    fun `orient swaps long and short sides and keeps size`() {
        assertEquals(1080 to 2400, VirtualDisplayOrientation.orient(1080, 2400, VirtualDisplayOrientation.PORTRAIT))
        assertEquals(2400 to 1080, VirtualDisplayOrientation.orient(1080, 2400, VirtualDisplayOrientation.LANDSCAPE))
        assertEquals(1080 to 2400, VirtualDisplayOrientation.orient(2400, 1080, VirtualDisplayOrientation.PORTRAIT))
        assertEquals(2400 to 1080, VirtualDisplayOrientation.orient(2400, 1080, VirtualDisplayOrientation.LANDSCAPE))
        // null = 跟随主屏当前形状，不互换
        assertEquals(800 to 1280, VirtualDisplayOrientation.orient(800, 1280, null))
        assertEquals(1280 to 800, VirtualDisplayOrientation.orient(1280, 800, null))
    }

    @Test
    fun `flipped toggles between portrait and landscape`() {
        assertEquals(VirtualDisplayOrientation.LANDSCAPE, VirtualDisplayOrientation.PORTRAIT.flipped())
        assertEquals(VirtualDisplayOrientation.PORTRAIT, VirtualDisplayOrientation.LANDSCAPE.flipped())
        assertEquals("横屏", VirtualDisplayOrientation.LANDSCAPE.labelZh)
        assertEquals("竖屏", VirtualDisplayOrientation.PORTRAIT.labelZh)
    }

    @Test
    fun `info orientation follows width and height`() {
        val portrait = VirtualDisplayInfo("vd-1", 1, 1080, 2400, "com.example", 0, 0L)
        val landscape = VirtualDisplayInfo("vd-1", 1, 2400, 1080, "com.example", 0, 0L)
        assertEquals(VirtualDisplayOrientation.PORTRAIT, portrait.orientation)
        assertEquals(VirtualDisplayOrientation.LANDSCAPE, landscape.orientation)
        assertEquals(false, portrait.isLandscape)
        assertEquals(true, landscape.isLandscape)
    }
}