// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingHighlightTextTest {
    @Test
    fun matchesSentenceExactlyInRenderedText() {
        val match = ReadingHighlightText.match("你好，世界。今天天气不错。", "你好，世界。")
        assertNotNull(match)
        assertEquals(0..5, match!!.range)
    }

    @Test
    fun skipsBracketedTextWhenMatching() {
        // 朗读跳过（笑），渲染文本里还留着括号；匹配要跨过它并把整段（含括号）一起高亮。
        val display = "好的（笑）。然后走了。"
        val match = ReadingHighlightText.match(display, "好的。然后走了。")
        assertNotNull(match)
        assertEquals(0..display.length - 1, match!!.range)
    }

    @Test
    fun highlightsPrefixWhenSentenceContinuesInNextBlock() {
        val display = "第一段没有句号"
        val match = ReadingHighlightText.match(display, "第一段没有句号，第二段结束。")
        assertNotNull(match)
        assertEquals(0..display.length - 1, match!!.range)
    }

    @Test
    fun highlightsWholeShortBlockContainedInSentence() {
        val display = "第二段结束。"
        val match = ReadingHighlightText.match(display, "第一段没有句号，第二段结束。")
        assertNotNull(match)
        assertEquals(0..display.length - 1, match!!.range)
    }

    @Test
    fun returnsNullForUnrelatedBlock() {
        assertNull(ReadingHighlightText.match("完全无关的文字。", "你好，世界。"))
        assertNull(ReadingHighlightText.match("你好。", "（纯括号注释）"))
    }

    @Test
    fun sessionRevealsBlockByBlockAsSentenceAdvances() {
        val session = ReadingFollowSession()
        session.register("a", "第一句。")
        session.register("b", "第二句在下面。")
        session.updateBounds("a", Rect(0f, 0f, 100f, 40f))
        session.updateBounds("b", Rect(0f, 60f, 100f, 100f))

        session.sentence = "第一句。"
        assertEquals("a", session.anchorId)
        assertTrue(session.isAnchor("a"))
        assertEquals(4, session.anchorEnd)
        assertFalse(session.isTextRevealed("第二句在下面。"))
        assertEquals(Rect(0f, 0f, 100f, 40f), session.findBounds("第一句。"))

        session.sentence = "第二句在下面。"
        assertEquals("b", session.anchorId)
        assertEquals(7, session.anchorEnd)
        assertTrue(session.isTextRevealed("第一句。"))
        assertEquals(Rect(0f, 60f, 100f, 100f), session.findBounds("第二句在下面。"))

        session.sentence = "不存在的句子。"
        assertEquals("b", session.anchorId)

        session.clear()
        assertNull(session.anchorId)
        assertNull(session.findBounds("第二句在下面。"))
    }

    @Test
    fun repeatedSentenceAdvancesWithinSameBlock() {
        val display = "好的。继续。好的。"
        val first = ReadingHighlightText.match(display, "好的。")!!
        assertEquals(0..2, first.range)
        val next = ReadingHighlightText.match(display, "好的。", fromChar = first.range.last + 1)!!
        assertEquals(display.length - 3..display.length - 1, next.range)
    }
}