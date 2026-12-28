// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInputPolicyTest {
    @Test
    fun stopTailWaitsForTrailingSpeech() {
        assertEquals(StopTailPolicy.TAIL_CAPTURE_MS, StopTailPolicy.tailMs(10_000L, 9_900L))
        assertEquals(StopTailPolicy.TAIL_CAPTURE_MS, StopTailPolicy.tailMs(10_000L, 9_501L))
        assertEquals(StopTailPolicy.BASE_DRAIN_MS, StopTailPolicy.tailMs(10_000L, 9_500L))
        assertEquals(StopTailPolicy.BASE_DRAIN_MS, StopTailPolicy.tailMs(10_000L, 8_000L))
        assertEquals(StopTailPolicy.BASE_DRAIN_MS, StopTailPolicy.tailMs(10_000L, 0L))
    }

    @Test
    fun previewStabilizerHoldsShrinkingText() {
        val stabilizer = PreviewStabilizer(holdMs = 600L)
        assertEquals("你好", stabilizer.offer("你好", 0L))
        assertEquals("你好世界", stabilizer.offer("你好世界", 100L))
        // 第一次变短先不收拢
        assertNull(stabilizer.offer("你好", 200L))
        assertNull(stabilizer.offer("你好", 700L))
        // 持续 600ms 仍没长回来才接受
        assertEquals("你好", stabilizer.offer("你好", 800L))
        // 长回来立即跟上
        assertEquals("你好世界啊", stabilizer.offer("你好世界啊", 900L))
    }

    @Test
    fun previewStabilizerRestartsWhenShortTextChanges() {
        val stabilizer = PreviewStabilizer(holdMs = 600L)
        assertEquals("你好世界", stabilizer.offer("你好世界", 0L))
        assertNull(stabilizer.offer("你好", 100L))
        assertNull(stabilizer.offer("你", 400L))
        assertNull(stabilizer.offer("你", 900L))
        assertEquals("你", stabilizer.offer("你", 1000L))
    }

    @Test
    fun previewStabilizerResetForgetsShownText() {
        val stabilizer = PreviewStabilizer(holdMs = 600L)
        assertEquals("你好", stabilizer.offer("你好", 0L))
        stabilizer.reset()
        assertEquals("嗯", stabilizer.offer("嗯", 10L))
    }

    @Test
    fun padForOfflineAsrAddsLeadAndTrailSilence() {
        val samples = floatArrayOf(0.1f, 0.2f, 0.3f)
        val padded = padForOfflineAsr(samples, sampleRate = 16000)
        val lead = 16000 * 160 / 1000
        val trail = 16000 * 320 / 1000
        assertEquals(lead + samples.size + trail, padded.size)
        assertTrue(padded.copyOfRange(0, lead).all { it == 0f })
        assertTrue(padded.copyOfRange(lead, lead + samples.size).contentEquals(samples))
        assertTrue(padded.copyOfRange(lead + samples.size, padded.size).all { it == 0f })
        assertTrue(padForOfflineAsr(FloatArray(0)).isEmpty())
    }

    @Test
    fun sampleBufferCopiesRangesWithinBounds() {
        val buffer = SampleBuffer(initialCapacity = 4)
        buffer.add(floatArrayOf(1f, 2f, 3f, 4f, 5f))
        assertTrue(floatArrayOf(2f, 3f, 4f).contentEquals(buffer.copyRange(1, 4)))
        assertTrue(buffer.copyRange(-3, 2).contentEquals(floatArrayOf(1f, 2f)))
        assertTrue(buffer.copyRange(4, 99).contentEquals(floatArrayOf(5f)))
        assertTrue(buffer.copyRange(9, 12).isEmpty())
        assertTrue(buffer.copyRange(3, 1).isEmpty())
    }
}