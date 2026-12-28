// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VaporBouncyBlinkSchedulerTest {
    @Test
    fun firstPulseHappensWithinSixToFifteenSeconds() {
        // random() = 0 → 最短间隔 6s（且连眨判定命中 → 第一下是 Fast）。
        val fast = VaporBouncyBlinkScheduler { 0f }
        var t = 0f
        var pulses = 0
        while (t < 5.9f) {
            t += 0.05f
            pulses += fast.advance(0.05f).size
        }
        assertEquals(0, pulses)
        // 5.9s 时还差 0.1s：再推 0.05s 仍不触发，到 6.0s 才触发。
        assertTrue(fast.advance(0.05f).isEmpty())
        assertEquals(listOf(BlinkStyle.Fast), fast.advance(0.05f))

        // random() = 0.999 → 接近最长间隔 15s 且不连眨（Smooth）：14.5s 前不应触发。
        val slow = VaporBouncyBlinkScheduler { 0.999f }
        t = 0f
        pulses = 0
        while (t < 14.5f) {
            t += 0.05f
            pulses += slow.advance(0.05f).size
        }
        assertEquals(0, pulses)
        var slowPulses = 0
        var styles: List<BlinkStyle> = emptyList()
        while (t < 15.1f) {
            t += 0.05f
            val got = slow.advance(0.05f)
            slowPulses += got.size
            if (got.isNotEmpty()) styles = got
        }
        assertEquals(listOf(BlinkStyle.Smooth), styles)
        assertTrue("15s 内应触发一次，实际 $slowPulses", slowPulses == 1)
    }

    @Test
    fun doublePulseIsFastThenSlowEaseOut() {
        // 随机序列：间隔取 0（6s），触发时连眨判定 < 0.4 → 连眨两下，下一次间隔再取 0（6s）。
        val values = ArrayDeque(listOf(0f, 0f, 0f, 0f, 0f, 0.9f))
        val scheduler = VaporBouncyBlinkScheduler { values.removeFirst() }

        var t = 0f
        while (t < 5.9f) {
            t += 0.05f
            assertTrue(scheduler.advance(0.05f).isEmpty())
        }
        // 5.9s 时还差 0.1s：再推 0.05s 仍不触发，到 6.0s 触发第一下（快）。
        assertTrue(scheduler.advance(0.05f).isEmpty())
        assertEquals("6s 处应第一次随机眨眼（快）", listOf(BlinkStyle.Fast), scheduler.advance(0.05f))

        // 0.42s 后第二次：前 0.40s 不触发，随后触发且为缓出。
        repeat(8) {
            assertTrue(scheduler.advance(0.05f).isEmpty())
        }
        var second: List<BlinkStyle> = emptyList()
        repeat(2) {
            val got = scheduler.advance(0.02f)
            if (got.isNotEmpty()) second = got
        }
        assertEquals("连眨第二下应为缓出", listOf(BlinkStyle.SlowEaseOut), second)
    }

    @Test
    fun singlePulseWhenDoubleRollFails() {
        // 间隔取 0（6s），连眨判定 0.9 ≥ 0.4 → 只眨一次（Smooth）；之后 0.5s 内不再有第二次。
        val values = ArrayDeque(listOf(0f, 0f, 0.9f, 0f))
        val scheduler = VaporBouncyBlinkScheduler { values.removeFirst() }
        val styles = ArrayList<BlinkStyle>()
        var t = 0f
        while (t < 6.05f) {
            t += 0.02f
            styles += scheduler.advance(0.02f)
        }
        assertEquals(listOf(BlinkStyle.Smooth), styles)
        repeat(25) {
            assertTrue(scheduler.advance(0.02f).isEmpty())
        }
    }

    @Test
    fun resetRearmsIntervalAndDropsPendingSecond() {
        // 消耗顺序：初启间隔 0、6s 处的间隔 0、连眨判定 0（→ 进入待发第二下）、
        // reset 的新间隔 0（仍为 6s）、重置后 6s 处的间隔 0.9、判定 0.9（→ 单次 Smooth）。
        val values = ArrayDeque(listOf(0f, 0f, 0f, 0f, 0.9f, 0.9f))
        val scheduler = VaporBouncyBlinkScheduler { values.removeFirst() }
        var t = 0f
        var first = 0
        while (t < 6.05f) {
            t += 0.05f
            first += scheduler.advance(0.05f).size
        }
        assertEquals(1, first)
        // 此时正处于「连眨等待第二下」的窗口里：reset 应把待发的第二下清掉。
        scheduler.reset()
        repeat(20) { assertTrue(scheduler.advance(0.05f).isEmpty()) }
        // 重置后已过 1.0s，再等 4.9s（合计 5.9s < 6s）仍不应眨眼。
        t = 0f
        var pulses = 0
        while (t < 4.9f) {
            t += 0.05f
            pulses += scheduler.advance(0.05f).size
        }
        assertEquals(0, pulses)
        // 满 6s 后才眨一下（且是单次 Smooth，说明待发的第二下确实被清掉了）。
        repeat(4) { pulses += scheduler.advance(0.05f).size }
        assertEquals(1, pulses)
    }

    @Test
    fun pulsesRepeatEverySixToFifteenSeconds() {
        // 固定间隔 10.5s（random() = 0.5 → 6 + 9*0.5 = 10.5），不连眨（0.9 ≥ 0.4）。
        val seq = ArrayDeque(listOf(0.5f, 0.5f, 0.9f, 0.5f, 0.9f, 0.5f, 0.9f, 0.5f, 0.9f))
        val scheduler = VaporBouncyBlinkScheduler { seq.removeFirst() }
        val times = ArrayList<Float>()
        var t = 0f
        while (t < 35f) {
            t += 0.05f
            if (scheduler.advance(0.05f).isNotEmpty()) times.add(t)
        }
        assertEquals(3, times.size)
        assertEquals(10.5f, times[0], 0.06f)
        assertEquals(10.5f, times[1] - times[0], 0.06f)
        assertEquals(10.5f, times[2] - times[1], 0.06f)
    }
}