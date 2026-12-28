// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryGestureTest {
    // 真机（OnePlus 11 / ColorOS 16）上 `getevent -pl` 的输出片段
    private val sampleGeteventPl = """
        add device 1: /dev/input/event11
          name:     "uinput_nav"
          events:
            KEY (0001): KEY_F4
        add device 4: /dev/input/event8
          name:     "touchpanel"
          events:
            KEY (0001): BTN_TOUCH
            ABS (0003): ABS_X                 : value 0, min 0, max 23040, fuzz 0, flat 0, resolution 0
                        ABS_Y                 : value 0, min 0, max 50688, fuzz 0, flat 0, resolution 0
                        ABS_MT_SLOT           : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0
                        ABS_MT_POSITION_X     : value 0, min 0, max 23040, fuzz 0, flat 0, resolution 0
                        ABS_MT_POSITION_Y     : value 0, min 0, max 50688, fuzz 0, flat 0, resolution 0
                        ABS_MT_TRACKING_ID    : value 0, min 0, max 65535, fuzz 0, flat 0, resolution 0
          input props:
            INPUT_PROP_DIRECT
        add device 5: /dev/input/event3
          name:     "oplus_fp_input"
          events:
            ABS (0003): ABS_MT_POSITION_X     : value 0, min 0, max 1000, fuzz 0, flat 0, resolution 0
    """.trimIndent()

    private fun absLine(ts: Double, code: String, value: Long): String =
        "[%12.6f] EV_ABS       %-20s %08x".format(java.util.Locale.US, ts, code, value)

    private fun syn(ts: Double): String = "[%12.6f] EV_SYN       SYN_REPORT           00000000".format(java.util.Locale.US, ts)

    private fun slot(ts: Double, index: Int) = absLine(ts, "ABS_MT_SLOT", index.toLong())
    private fun down(ts: Double, slotIndex: Int, trackingId: Int, x: Int, y: Int): List<String> = listOf(
        slot(ts, slotIndex),
        absLine(ts, "ABS_MT_TRACKING_ID", trackingId.toLong()),
        absLine(ts, "ABS_MT_POSITION_X", x.toLong()),
        absLine(ts, "ABS_MT_POSITION_Y", y.toLong()),
    )
    private fun move(ts: Double, slotIndex: Int, x: Int, y: Int): List<String> = listOf(
        slot(ts, slotIndex),
        absLine(ts, "ABS_MT_POSITION_X", x.toLong()),
        absLine(ts, "ABS_MT_POSITION_Y", y.toLong()),
    )
    private fun up(ts: Double, slotIndex: Int): List<String> = listOf(
        slot(ts, slotIndex),
        absLine(ts, "ABS_MT_TRACKING_ID", 0xffffffffL),
    )

    private fun feed(detector: ThreeFingerSwipeDetector, lines: List<String>): Int {
        var triggers = 0
        for (line in lines) if (detector.onLine(line)) triggers++
        return triggers
    }

    @Test
    fun parseTouchscreenPicksDirectMultiTouchPanel() {
        val spec = parseTouchscreen(sampleGeteventPl)
        assertNotNull(spec)
        assertEquals("/dev/input/event8", spec!!.path)
        assertEquals("touchpanel", spec.name)
        assertEquals(23040, spec.xMax)
        assertEquals(50688, spec.yMax)
    }

    @Test
    fun parseTouchscreenReturnsNullWhenNoMultiTouchDevice() {
        val output = """
            add device 1: /dev/input/event0
              name:     "gpio-keys"
              events:
                KEY (0001): KEY_VOLUMEUP
        """.trimIndent()
        assertNull(parseTouchscreen(output))
    }

    @Test
    fun threeFingerSwipeUpTriggersOncePerGesture() {
        val detector = ThreeFingerSwipeDetector(yMax = 50688, xMax = 23040)
        val lines = buildList {
            addAll(down(1.00, 0, 200, 8000, 40000))
            addAll(down(1.00, 1, 201, 11000, 40000))
            addAll(down(1.00, 2, 202, 14000, 40000))
            add(syn(1.00))
            // 上移 4000（≈7.9%），还不够
            addAll(move(1.05, 0, 8000, 36000)); addAll(move(1.05, 1, 11000, 36000)); addAll(move(1.05, 2, 14000, 36000)); add(syn(1.05))
            // 上移 8000（≈15.8%），达标
            addAll(move(1.10, 0, 8000, 32000)); addAll(move(1.10, 1, 11000, 32000)); addAll(move(1.10, 2, 14000, 32000)); add(syn(1.10))
        }
        assertEquals(1, feed(detector, lines))
        assertTrue(detector.isTriggered)

        val rest = buildList {
            // 继续上移不再重复触发
            addAll(move(1.15, 0, 8000, 24000)); addAll(move(1.15, 1, 11000, 24000)); addAll(move(1.15, 2, 14000, 24000)); add(syn(1.15))
            addAll(up(1.20, 0)); addAll(up(1.20, 1)); addAll(up(1.20, 2)); add(syn(1.20))
        }
        assertEquals(0, feed(detector, rest))
        assertFalse(detector.isTriggered)

        // 手指全部抬起后，再来一次同样的手势应再次触发
        val second = buildList {
            addAll(down(3.00, 0, 300, 8000, 42000))
            addAll(down(3.00, 1, 301, 11000, 42000))
            addAll(down(3.00, 2, 302, 14000, 42000))
            add(syn(3.00))
            addAll(move(3.08, 0, 8000, 32000)); addAll(move(3.08, 1, 11000, 32000)); addAll(move(3.08, 2, 14000, 32000)); add(syn(3.08))
        }
        assertEquals(1, feed(detector, second))
    }

    @Test
    fun twoFingerSwipeDoesNotTrigger() {
        val detector = ThreeFingerSwipeDetector(yMax = 50688, xMax = 23040)
        val lines = buildList {
            addAll(down(1.00, 0, 200, 8000, 40000))
            addAll(down(1.00, 1, 201, 11000, 40000))
            add(syn(1.00))
            addAll(move(1.10, 0, 8000, 20000)); addAll(move(1.10, 1, 11000, 20000)); add(syn(1.10))
        }
        assertEquals(0, feed(detector, lines))
    }

    @Test
    fun threeFingerShortSwipeDoesNotTrigger() {
        val detector = ThreeFingerSwipeDetector(yMax = 50688, xMax = 23040)
        val lines = buildList {
            addAll(down(1.00, 0, 200, 8000, 40000))
            addAll(down(1.00, 1, 201, 11000, 40000))
            addAll(down(1.00, 2, 202, 14000, 40000))
            add(syn(1.00))
            // 只上移 1200（≈2.4%）
            addAll(move(1.08, 0, 8000, 38800)); addAll(move(1.08, 1, 11000, 38800)); addAll(move(1.08, 2, 14000, 38800)); add(syn(1.08))
        }
        assertEquals(0, feed(detector, lines))
    }

    @Test
    fun threeFingerSwipeDownAndSidewaysDoNotTrigger() {
        val detector = ThreeFingerSwipeDetector(yMax = 50688, xMax = 23040)
        val downLines = buildList {
            addAll(down(1.00, 0, 200, 8000, 20000))
            addAll(down(1.00, 1, 201, 11000, 20000))
            addAll(down(1.00, 2, 202, 14000, 20000))
            add(syn(1.00))
        }
        assertEquals(0, feed(detector, downLines))

        // 三指下滑
        val slideDown = buildList {
            addAll(move(1.10, 0, 8000, 40000)); addAll(move(1.10, 1, 11000, 40000)); addAll(move(1.10, 2, 14000, 40000)); add(syn(1.10))
        }
        assertEquals(0, feed(detector, slideDown))

        // 三指横向滑动（X 大幅变化、Y 不变）
        val slideSide = buildList {
            addAll(move(1.20, 0, 20000, 20000)); addAll(move(1.20, 1, 22000, 20000)); addAll(move(1.20, 2, 23000, 20000)); add(syn(1.20))
        }
        assertEquals(0, feed(detector, slideSide))
    }

    @Test
    fun staggeredFingerLandingBeyondWindowDoesNotTrigger() {
        val detector = ThreeFingerSwipeDetector(yMax = 50688, xMax = 23040)
        val lines = buildList {
            addAll(down(1.00, 0, 200, 8000, 40000))
            add(syn(1.00))
            addAll(down(2.20, 1, 201, 11000, 40000))
            addAll(down(2.20, 2, 202, 14000, 40000))
            add(syn(2.20))
            addAll(move(2.30, 0, 8000, 28000)); addAll(move(2.30, 1, 11000, 28000)); addAll(move(2.30, 2, 14000, 28000)); add(syn(2.30))
        }
        assertEquals(0, feed(detector, lines))
        assertFalse(detector.isTriggered)
    }
}

/** 二进制 evdev 流（`cat /dev/input/eventX`）解析测试：跨块拼接、16/24 字节布局、错位识别。 */
class EvdevDecoderTest {
    private fun ev(tsSec: Double, type: Int, code: Int, value: Int, structSize: Int = 24): ByteArray {
        val sec = kotlin.math.floor(tsSec).toLong()
        val usec = ((tsSec - sec) * 1_000_000.0).toLong()
        val buf = java.nio.ByteBuffer.allocate(structSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (structSize == 24) {
            buf.putLong(sec)
            buf.putLong(usec)
        } else {
            buf.putInt(sec.toInt())
            buf.putInt(usec.toInt())
        }
        buf.putShort(type.toShort())
        buf.putShort(code.toShort())
        buf.putInt(value)
        return buf.array()
    }

    @Test
    fun decodes24ByteStreamAcrossArbitraryChunkBoundaries() {
        val events = listOf(
            ev(1.5, Evdev.EV_ABS, Evdev.ABS_MT_SLOT, 0),
            ev(1.5, Evdev.EV_ABS, Evdev.ABS_MT_TRACKING_ID, 200),
            ev(1.5, Evdev.EV_ABS, Evdev.ABS_MT_POSITION_X, 8000),
            ev(1.5, Evdev.EV_ABS, Evdev.ABS_MT_POSITION_Y, 40000),
            ev(1.5, Evdev.EV_SYN, Evdev.SYN_REPORT, 0),
        )
        val raw = events.fold(ByteArray(0)) { acc, bytes -> acc + bytes }
        val decoder = EvdevDecoder(24)
        val out = ArrayList<EvdevEvent>()
        // 按 5 字节一段乱切，验证不足一条事件的尾巴会留到下一块拼接
        var offset = 0
        while (offset < raw.size) {
            val n = minOf(5, raw.size - offset)
            decoder.feed(raw.copyOfRange(offset, offset + n), n) { out += it }
            offset += n
        }
        assertEquals(5, out.size)
        assertEquals(1500L, out[0].timeMs)
        assertEquals(Evdev.EV_ABS, out[1].type)
        assertEquals(Evdev.ABS_MT_TRACKING_ID, out[1].code)
        assertEquals(200, out[1].value)
        assertEquals(40000, out[3].value)
        assertEquals(Evdev.EV_SYN, out[4].type)
        assertEquals(Evdev.SYN_REPORT, out[4].code)
        assertFalse(decoder.looksGarbled)
    }

    @Test
    fun decodes16ByteStreamOn32BitAbi() {
        val raw = ev(2.25, Evdev.EV_ABS, Evdev.ABS_MT_POSITION_Y, 32000, structSize = 16) +
            ev(2.25, Evdev.EV_SYN, Evdev.SYN_REPORT, 0, structSize = 16)
        val decoder = EvdevDecoder(16)
        val out = ArrayList<EvdevEvent>()
        decoder.feed(raw, raw.size) { out += it }
        assertEquals(2, out.size)
        assertEquals(2250L, out[0].timeMs)
        assertEquals(Evdev.ABS_MT_POSITION_Y, out[0].code)
        assertEquals(32000, out[0].value)
        assertEquals(Evdev.EV_SYN, out[1].type)
    }

    @Test
    fun binaryStreamDrivesDetectorAndTriggersOnce() {
        val decoder = EvdevDecoder(24)
        val detector = ThreeFingerSwipeDetector(yMax = 50688, xMax = 23040)
        var triggers = 0
        fun feed(t: Double, type: Int, code: Int, value: Int) {
            val bytes = ev(t, type, code, value)
            decoder.feed(bytes, bytes.size) { e ->
                if (detector.onEvent(e.timeMs, e.type, e.code, e.value)) triggers++
            }
        }
        fun fingerDown(t: Double, slotIndex: Int, id: Int, x: Int, y: Int) {
            feed(t, Evdev.EV_ABS, Evdev.ABS_MT_SLOT, slotIndex)
            feed(t, Evdev.EV_ABS, Evdev.ABS_MT_TRACKING_ID, id)
            feed(t, Evdev.EV_ABS, Evdev.ABS_MT_POSITION_X, x)
            feed(t, Evdev.EV_ABS, Evdev.ABS_MT_POSITION_Y, y)
        }
        fun fingerMove(t: Double, slotIndex: Int, x: Int, y: Int) {
            feed(t, Evdev.EV_ABS, Evdev.ABS_MT_SLOT, slotIndex)
            feed(t, Evdev.EV_ABS, Evdev.ABS_MT_POSITION_X, x)
            feed(t, Evdev.EV_ABS, Evdev.ABS_MT_POSITION_Y, y)
        }
        fun syn(t: Double) = feed(t, Evdev.EV_SYN, Evdev.SYN_REPORT, 0)

        fingerDown(1.00, 0, 200, 8000, 40000)
        fingerDown(1.00, 1, 201, 11000, 40000)
        fingerDown(1.00, 2, 202, 14000, 40000)
        syn(1.00)
        for (slotIndex in 0..2) fingerMove(1.10, slotIndex, 8000 + slotIndex * 3000, 32000)
        syn(1.10)
        assertEquals(1, triggers)
        // 继续上移不重复触发
        for (slotIndex in 0..2) fingerMove(1.15, slotIndex, 8000 + slotIndex * 3000, 24000)
        syn(1.15)
        assertEquals(1, triggers)
        assertTrue(decoder.parsedEvents > 0)
        assertFalse(decoder.looksGarbled)
    }

    @Test
    fun wrongStructSizeIsFlaggedAsGarbled() {
        // 真实的 24 字节流被当成 16 字节解析（或反之）：type 字段大面积越界，应触发重连换大小
        val one = ev(300005.0, Evdev.EV_ABS, Evdev.ABS_MT_POSITION_X, 8000, structSize = 24)
        val stream = ByteArray(one.size * 12)
        for (k in 0 until 12) System.arraycopy(one, 0, stream, k * one.size, one.size)
        val decoder = EvdevDecoder(16)
        decoder.feed(stream, stream.size) { }
        assertTrue(decoder.parsedEvents >= 8)
        assertTrue(decoder.looksGarbled)
    }
}
