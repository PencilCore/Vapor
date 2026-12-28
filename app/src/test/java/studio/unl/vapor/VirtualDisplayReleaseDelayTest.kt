// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Test

class VirtualDisplayReleaseDelayTest {

    @Test
    fun stopsAreFiveSecondStepsThenMultiplesToOneHourThenNever() {
        val stops = VirtualDisplayReleaseDelay.stops
        assertEquals((0..300 step 5).toList(), stops.take(61))
        assertEquals(
            listOf(600, 1200, 2400, 3600, VirtualDisplayReleaseDelay.NEVER),
            stops.drop(61),
        )
        assertEquals(3600, VaporSettings.MAX_VIRTUAL_DISPLAY_RELEASE_DELAY_SEC)
        assertEquals(-1, VaporSettings.VIRTUAL_DISPLAY_RELEASE_DELAY_NEVER_SEC)
    }

    @Test
    fun normalizeKeepsNeverAndSnapsOtherValuesToNearestStop() {
        assertEquals(VirtualDisplayReleaseDelay.NEVER, VirtualDisplayReleaseDelay.normalize(-1))
        assertEquals(VirtualDisplayReleaseDelay.NEVER, VirtualDisplayReleaseDelay.normalize(-20))
        assertEquals(0, VirtualDisplayReleaseDelay.normalize(0))
        assertEquals(135, VirtualDisplayReleaseDelay.normalize(137))
        assertEquals(300, VirtualDisplayReleaseDelay.normalize(300))
        assertEquals(300, VirtualDisplayReleaseDelay.normalize(350))
        assertEquals(600, VirtualDisplayReleaseDelay.normalize(500))
        assertEquals(1200, VirtualDisplayReleaseDelay.normalize(1000))
        assertEquals(2400, VirtualDisplayReleaseDelay.normalize(2000))
        assertEquals(3600, VirtualDisplayReleaseDelay.normalize(3600))
        assertEquals(3600, VirtualDisplayReleaseDelay.normalize(99_999))
    }

    @Test
    fun normalizedSettingsAcceptNeverAndCapAtOneHour() {
        assertEquals(
            VirtualDisplayReleaseDelay.NEVER,
            VaporSettings(virtualDisplayReleaseDelaySec = -1).normalized().virtualDisplayReleaseDelaySec,
        )
        assertEquals(
            3600,
            VaporSettings(virtualDisplayReleaseDelaySec = 99_999).normalized().virtualDisplayReleaseDelaySec,
        )
        assertEquals(
            600,
            VaporSettings(virtualDisplayReleaseDelaySec = 600).normalized().virtualDisplayReleaseDelaySec,
        )
    }

    @Test
    fun sliderRoundTripsEveryStop() {
        val stops = VirtualDisplayReleaseDelay.stops
        for (index in stops.indices) {
            val position = VirtualDisplayReleaseDelay.positionOfIndex(index)
            assertEquals("档位 $index 的位置 $position 应映射回自身", index, VirtualDisplayReleaseDelay.indexAt(position))
            assertEquals(
                "秒数 ${stops[index]} 应映射回档位 $index",
                index,
                VirtualDisplayReleaseDelay.indexOf(stops[index]),
            )
            assertEquals(stops[index], VirtualDisplayReleaseDelay.secondsAt(position))
        }
    }

    @Test
    fun sliderPositionsGiveFineStepsTheFrontPartAndCoarseStopsTheBackPart() {
        assertEquals(0f, VirtualDisplayReleaseDelay.positionOf(0), 0.0001f)
        assertEquals(0.7f, VirtualDisplayReleaseDelay.positionOf(300), 0.0001f)
        assertEquals(0.76f, VirtualDisplayReleaseDelay.positionOf(600), 0.0001f)
        assertEquals(0.82f, VirtualDisplayReleaseDelay.positionOf(1200), 0.0001f)
        assertEquals(0.88f, VirtualDisplayReleaseDelay.positionOf(2400), 0.0001f)
        assertEquals(0.94f, VirtualDisplayReleaseDelay.positionOf(3600), 0.0001f)
        assertEquals(1f, VirtualDisplayReleaseDelay.positionOf(VirtualDisplayReleaseDelay.NEVER), 0.0001f)

        // 5 分钟以内保持 5 秒一档；越过 5 分钟后落到高档位，最右端是「不释放」。
        assertEquals(0, VirtualDisplayReleaseDelay.secondsAt(0f))
        assertEquals(150, VirtualDisplayReleaseDelay.secondsAt(0.35f))
        assertEquals(300, VirtualDisplayReleaseDelay.secondsAt(0.7f))
        assertEquals(600, VirtualDisplayReleaseDelay.secondsAt(0.71f))
        assertEquals(3600, VirtualDisplayReleaseDelay.secondsAt(0.95f))
        assertEquals(
            VirtualDisplayReleaseDelay.NEVER,
            VirtualDisplayReleaseDelay.secondsAt(1f),
        )
    }

    @Test
    fun labelsCoverImmediateFineMinutesHourAndNever() {
        assertEquals("立即", virtualDisplayDelayLabel(0))
        assertEquals("5 秒", virtualDisplayDelayLabel(5))
        assertEquals("55 秒", virtualDisplayDelayLabel(55))
        assertEquals("1 分钟", virtualDisplayDelayLabel(60))
        assertEquals("1 分 5 秒", virtualDisplayDelayLabel(65))
        assertEquals("5 分钟", virtualDisplayDelayLabel(300))
        assertEquals("10 分钟", virtualDisplayDelayLabel(600))
        assertEquals("1 小时", virtualDisplayDelayLabel(3600))
        assertEquals("不释放", virtualDisplayDelayLabel(-1))
    }
}