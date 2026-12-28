// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class TtsTextTest {
    @Test
    fun stripsRoundAndSquareBracketsBeforeSpeaking() {
        assertEquals("你好，世界。", TtsText.toSpeakable("你好（停顿），**世界**（注：【重点】）。"))
        assertEquals("调用 f 然后 结束", TtsText.toSpeakable("调用 f(x) 然后 [1] 结束"))
        assertEquals("前后", TtsText.toSpeakable("前（外（内）外）后"))
    }

    @Test
    fun keepsLinkTextButDropsItsUrlAndAnnotation() {
        assertEquals("点这里 看", TtsText.toSpeakable("[点这里](https://example.com) 看（说明）"))
    }

    @Test
    fun dropsUnclosedBracketTail() {
        assertEquals("好的", TtsText.toSpeakable("好的（笑"))
        assertEquals("好的", TtsText.toSpeakable("好的【注"))
    }

    @Test
    fun leavesTextWithoutBracketsUntouched() {
        assertEquals("你好，世界。", TtsText.toSpeakable("你好，世界。"))
    }

    @Test
    fun liveReadingHoldsBackUntilBracketCloses() {
        val unclosed = "你好（今天天气"
        assertEquals(unclosed.indexOf('（'), TtsText.safeEndOutsideBrackets(unclosed, 0, unclosed.length))
        val closed = "你好（今天天气）不错"
        assertEquals(closed.length, TtsText.safeEndOutsideBrackets(closed, 0, closed.length))
    }

    @Test
    fun liveReadingDoesNotCutInsideBrackets() {
        val raw = "你好（今天。天气）不错。下一句"
        assertEquals(raw.indexOf("。下一句") + 1, TtsText.lastBracketAwareCut(raw, 0, raw.length, setOf('。')))
        val onlyInside = "你好（今天。天气）"
        assertEquals(-1, TtsText.lastBracketAwareCut(onlyInside, 0, onlyInside.length, setOf('。')))
    }
}