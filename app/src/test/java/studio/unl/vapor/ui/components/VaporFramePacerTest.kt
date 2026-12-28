// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VaporFramePacerTest {
    private val ms = 1_000_000L

    @Test
    fun sixtyHertzStepsEveryFrameEvenWithJitterBelowSixteenPointSevenMs() {
        // 60Hz 屏实测帧间隔常在 16.6ms 左右：旧逻辑拿它和 16_666_667ns 硬比会隔帧丢步，这里必须每帧都步进。
        val pacer = VaporFramePacer(60)
        var now = 1_000L * ms
        assertEquals(0f, pacer.onFrame(now), 0f)
        var steps = 0
        repeat(60) {
            now += 16_600_000L
            val dt = pacer.onFrame(now)
            if (dt > 0f) {
                steps++
                assertEquals(0.0166f, dt, 0.0005f)
            }
        }
        assertEquals(60, steps)
    }

    @Test
    fun nativeRefreshModeStepsOnEveryVsync() {
        val pacer = VaporFramePacer(0)
        var now = 5L * ms
        pacer.onFrame(now)
        var steps = 0
        repeat(120) {
            now += 8_333_333L
            if (pacer.onFrame(now) > 0f) steps++
        }
        assertEquals(120, steps)
    }

    @Test
    fun sixtyFpsCapOn120HzStepsEveryOtherFrameWithoutLosingTime() {
        val pacer = VaporFramePacer(60)
        var now = 0L
        pacer.onFrame(now)
        val dts = ArrayList<Float>()
        repeat(120) {
            now += 8_333_333L
            val dt = pacer.onFrame(now)
            if (dt > 0f) dts.add(dt)
        }
        assertEquals(60, dts.size)
        // 不丢时间：每步 dt 约 16.67ms，总和约 1 秒。
        assertEquals(1f, dts.sum(), 0.02f)
    }

    @Test
    fun powerSaveThirtyFpsAccumulatesInsteadOfDroppingFrames() {
        val pacer = VaporFramePacer(30)
        var now = 0L
        pacer.onFrame(now)
        val dts = ArrayList<Float>()
        repeat(60) {
            now += 16_600_000L
            val dt = pacer.onFrame(now)
            if (dt > 0f) dts.add(dt)
        }
        assertEquals(30, dts.size)
        assertEquals(1f, dts.sum(), 0.05f)
        assertTrue(dts.all { it in 0.030f..0.036f })
    }

    @Test
    fun maxFpsCanChangeMidStream() {
        val pacer = VaporFramePacer(0)
        var now = 0L
        pacer.onFrame(now)
        var steps = 0
        repeat(10) {
            now += 8_333_333L
            if (pacer.onFrame(now) > 0f) steps++
        }
        assertEquals(10, steps)
        pacer.maxFps = 30
        steps = 0
        repeat(12) {
            now += 8_333_333L
            if (pacer.onFrame(now) > 0f) steps++
        }
        assertTrue("切换 30fps 后 12 帧（≈100ms）应只步进 3 次左右，实际 $steps", steps in 2..4)
    }
}