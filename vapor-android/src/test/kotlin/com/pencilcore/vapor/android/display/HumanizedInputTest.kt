// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HumanizedInputTest {
    @Test
    fun `short tap duration stays in human range and long press is preserved`() {
        val random = kotlin.random.Random(7)
        repeat(300) {
            val d = HumanizedInput.tapDurationMs(60L, random)
            assertTrue(d in HumanizedInput.SHORT_TAP_MIN_MS..HumanizedInput.SHORT_TAP_MAX_MS)
        }
        assertEquals(650L, HumanizedInput.tapDurationMs(650L, random))
        assertEquals(300L, HumanizedInput.tapDurationMs(300L, random))
    }

    @Test
    fun `long press hold stays above floor and is not lengthened`() {
        val random = kotlin.random.Random(23)
        repeat(300) {
            val hold = HumanizedInput.longPressHoldMs(650L, random)
            assertTrue(hold in 300L..650L)
        }
        assertEquals(300L, HumanizedInput.longPressHoldMs(300L, random))
        assertTrue(HumanizedInput.longPressHoldMs(9_000L, random) in 300L..5_000L)
    }

    @Test
    fun `swipe duration jitter never drops below 220ms and long swipes are not shortened`() {
        val random = kotlin.random.Random(19)
        repeat(300) {
            val normal = HumanizedInput.swipeDurationMs(300L, random)
            assertTrue(normal in 220L..600L)
            val long = HumanizedInput.swipeDurationMs(800L, random)
            assertTrue(long in 800L..864L)
        }
    }

    @Test
    fun `tap jitter stays inside small radius and screen bounds`() {
        val random = kotlin.random.Random(3)
        repeat(300) {
            val p = HumanizedInput.jitterPoint(500f, 500f, 1000f, 1000f, 2.5f, random)
            assertTrue(hypot((p.x - 500f).toDouble(), (p.y - 500f).toDouble()) <= 2.5001)
            // 默认偏移半径已收窄到 1px，避免密集控件点不中。
            val d = HumanizedInput.jitterPoint(500f, 500f, 1000f, 1000f, random = random)
            assertTrue(hypot((d.x - 500f).toDouble(), (d.y - 500f).toDouble()) <= 1.0001)
        }
        val edge = HumanizedInput.jitterPoint(0f, 0f, 1000f, 1000f, 2.5f, random)
        assertTrue(edge.x >= 0f && edge.y >= 0f)
    }

    @Test
    fun `curve control points keep endpoints and stay near the straight line`() {
        val random = kotlin.random.Random(11)
        repeat(100) {
            val c = HumanizedInput.curveControlPoints(100f, 100f, 500f, 800f, random)
            assertEquals(4, c.size)
            // 控制点应在起点—终点附近，不会偏离到屏幕外。
            for (i in 0 until 4 step 2) {
                assertTrue(c[i] in 50f..550f)
                assertTrue(c[i + 1] in 50f..850f)
            }
        }
        val degenerate = HumanizedInput.curveControlPoints(10f, 10f, 10f, 10f, random)
        assertEquals(listOf(10f, 10f, 10f, 10f), degenerate.toList())
    }

    @Test
    fun `swipe plans split into quick stop about half the time`() {
        val random = kotlin.random.Random(1234)
        var split = 0
        repeat(600) {
            if (HumanizedInput.planSwipe(300L, 600f, random).quickStop) split++
        }
        assertTrue("split=$split", split in 250..350)
    }

    @Test
    fun `quick stop swipe accelerates then brakes hard and dwells at the endpoint`() {
        val random = kotlin.random.Random(5)
        repeat(50) {
            val distance = 300f + random.nextFloat() * 900f
            val duration = 260L + random.nextInt(200).toLong()
            val m = HumanizedInput.planSwipe(duration, distance, random, quickStop = true)
            assertTrue(m.quickStop)
            assertTrue(m.samples.isNotEmpty())
            // 加速度由位移与快滑时长算出，峰值速度 = a·t1，减速度 = v_peak / t2 且远大于加速度（急停）。
            assertTrue(m.accelerationPxPerMs2 > 0f)
            assertTrue(m.decelerationPxPerMs2 > m.accelerationPxPerMs2 * 3f)
            assertEquals(m.accelerationPxPerMs2 * m.fastPhaseMs, m.peakVelocityPxPerMs, m.peakVelocityPxPerMs * 0.001f)
            assertEquals(m.peakVelocityPxPerMs / m.brakePhaseMs, m.decelerationPxPerMs2, m.decelerationPxPerMs2 * 0.001f)
            // 时间与进度单调不减，起止与进度终点精确。
            var prevT = -1f
            var prevP = -1f
            for (s in m.samples) {
                assertTrue(s.timeFrac in 0f..1f)
                assertTrue(s.progress in 0f..1f)
                assertTrue(s.timeFrac >= prevT)
                assertTrue(s.progress >= prevP - 0.0001f)
                prevT = s.timeFrac
                prevP = s.progress
            }
            assertEquals(1f, m.samples.last().timeFrac, 0.0001f)
            assertEquals(1f, m.samples.last().progress, 0.0001f)
            // 快滑段：从静止匀加速 s = ½·a·t²，progress 与加速度一致。
            val totalMs = duration.toFloat()
            for (s in m.samples) {
                val t = s.timeFrac * totalMs
                if (t <= m.fastPhaseMs + 0.05f) {
                    val expected = 0.5f * m.accelerationPxPerMs2 * t * t / distance
                    assertEquals(expected, s.progress, 0.002f)
                }
            }
            // 快停后：至少 2 个零位移采样停在终点，覆盖时长约等于 stopDwellMs。
            val dwellStart = m.fastPhaseMs + m.brakePhaseMs
            val dwell = m.samples.filter { it.timeFrac * totalMs > dwellStart + 0.05f }
            assertTrue(dwell.size >= 2)
            for (s in dwell) assertEquals(1f, s.progress, 0.0001f)
            assertEquals(totalMs, m.samples.last().timeFrac * totalMs, 0.5f)
            assertTrue(m.stopDwellMs in 20L..140L)
        }
    }

    @Test
    fun `regular swipe plan stays eased and short distances never split`() {
        val m = HumanizedInput.planSwipe(300L, 600f, kotlin.random.Random(9), quickStop = false)
        assertFalse(m.quickStop)
        assertEquals(0f, m.accelerationPxPerMs2, 0f)
        assertEquals(0f, m.decelerationPxPerMs2, 0f)
        assertEquals(0L, m.stopDwellMs)
        assertEquals(1f, m.samples.last().timeFrac, 0.0001f)
        assertEquals(1f, m.samples.last().progress, 0.0001f)
        var prev = -1f
        for (s in m.samples) {
            assertTrue(s.progress >= prev - 0.0001f)
            prev = s.progress
        }
        val random = kotlin.random.Random(2)
        repeat(100) {
            val short = HumanizedInput.planSwipe(300L, 12f, random)
            assertFalse(short.quickStop)
        }
    }

    @Test
    fun `easing is monotonic with exact endpoints`() {
        for (power in listOf(1.35f, 1.6f, 1.85f)) {
            assertEquals(0f, HumanizedInput.easeInOutPower(0f, power), 0.0001f)
            assertEquals(1f, HumanizedInput.easeInOutPower(1f, power), 0.0001f)
            var previous = -1f
            for (i in 0..100) {
                val v = HumanizedInput.easeInOutPower(i / 100f, power)
                assertTrue(v >= previous - 0.0001f)
                previous = v
            }
        }
    }
}