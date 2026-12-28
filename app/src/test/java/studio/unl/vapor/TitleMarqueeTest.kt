// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.home.TitleMarqueeClock
import studio.unl.vapor.home.TitleMarqueeHoldMillis
import studio.unl.vapor.home.titleMarqueeProgress

/** 主界面长标题跑马灯的纯时间逻辑：停留 1 秒 → 缓入缓出滚一遍 → 无缝循环；起跑时刻跨页面保留不重置。 */
class TitleMarqueeTest {
    @Test
    fun holdsOneSecondThenTravelsAndLoops() {
        assertEquals(1000, TitleMarqueeHoldMillis)
        val holdMs = TitleMarqueeHoldMillis
        val travelMs = 3000
        assertEquals(0f, titleMarqueeProgress(0L, holdMs, travelMs), 0f)
        assertEquals(0f, titleMarqueeProgress(999_000_000L, holdMs, travelMs), 0f)
        assertEquals(0f, titleMarqueeProgress(1_000_000_000L, holdMs, travelMs), 0f)
        // 滚动中段（ease-in-out 一半）应落在 0 与 1 之间。
        val mid = titleMarqueeProgress((holdMs + travelMs / 2) * 1_000_000L, holdMs, travelMs)
        assertTrue(mid > 0.3f && mid < 0.7f)
        // 滚完无缝回到起点重新停住（周期复位）。
        assertEquals(0f, titleMarqueeProgress((holdMs + travelMs) * 1_000_000L, holdMs, travelMs), 0f)
        // 下一圈同一相位与上一圈一致：纯时间驱动，循环连续。
        val nextMid = titleMarqueeProgress((holdMs + travelMs + holdMs + travelMs / 2) * 1_000_000L, holdMs, travelMs)
        assertEquals(mid, nextMid, 1e-4f)
    }

    @Test
    fun clockKeepsOriginalAnchorAcrossReentry() {
        val key = "title-marquee-test-conversation"
        TitleMarqueeClock.forget(key)
        val anchor = TitleMarqueeClock.anchor(key, 5_000_000_000L)
        assertEquals(5_000_000_000L, anchor)
        // 离开主界面（整层被销毁）再回来：同一 key 仍取到最初的起跑时刻，不重置动画。
        assertEquals(anchor, TitleMarqueeClock.anchor(key, 90_000_000_000L))
        assertEquals(anchor, TitleMarqueeClock.peek(key))
        TitleMarqueeClock.forget(key)
        assertNull(TitleMarqueeClock.peek(key))
    }
}