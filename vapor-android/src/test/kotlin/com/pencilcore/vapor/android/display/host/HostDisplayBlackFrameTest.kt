// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display.host

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 黑帧判定：深色页面里少量文字/图标不能被误判成全黑，否则界面树空壳的应用会被误报成空壳屏。 */
class HostDisplayBlackFrameTest {
    @Test
    fun pureBlackFrameIsBlack() {
        assertTrue(HostDisplay.isMostlyBlack(120, 240) { _, _ -> 0xFF000000.toInt() })
    }

    @Test
    fun darkGrayBackgroundWithSparseBrightContentIsNotBlack() {
        // 0xFF101010 亮度 16，本来就不该算黑帧；深色主题背景常见。
        assertFalse(HostDisplay.isMostlyBlack(120, 240) { _, _ -> 0xFF101010.toInt() })
        // 纯黑底上 100 个亮点（约 0.35% 采样点）：旧版 98% 阈值会放过，新版应视为有内容。
        assertFalse(
            HostDisplay.isMostlyBlack(120, 240) { x, y ->
                if (x < 10 && y < 10) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
            },
        )
        // 只有极少数噪点（10 个，约 0.035%）仍按全黑处理。
        assertTrue(
            HostDisplay.isMostlyBlack(120, 240) { x, y ->
                if (x < 2 && y < 5) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
            },
        )
    }
}