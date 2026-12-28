// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** display(action="sequence") 的 steps 解析 / 校验 / 摘要纯逻辑测试。 */
class DisplaySequenceTest {

    @Test
    fun parseValidStepsWithExpectAndAllowNoChange() {
        val json = """
            [
              {"action":"tap","x":540,"y":410,"expect":"搜索"},
              {"action":"text","text":"天气"},
              {"action":"key","key_code":66,"expect":"天气"},
              {"action":"swipe","x1":540,"y1":1800,"x2":540,"y2":900,"duration_ms":260},
              {"action":"wait","ms":800},
              {"action":"delete","count":3,"clear_all":false},
              {"action":"double_tap","x":500,"y":900,"interval_ms":80},
              {"action":"long_press","x":500,"y":900,"duration_ms":800}
            ]
        """.trimIndent()
        val parsed = DisplaySequence.parse(json)
        assertTrue(parsed is DisplayStepsParse.Ok)
        val steps = (parsed as DisplayStepsParse.Ok).steps
        assertEquals(8, steps.size)

        assertEquals("tap", steps[0].action)
        assertEquals(540f, steps[0].x!!, 0.001f)
        assertEquals(410f, steps[0].y!!, 0.001f)
        assertEquals("搜索", steps[0].expect)
        assertFalse(steps[0].allowNoChange)
        assertTrue(steps[0].isCoordinateAction)

        assertEquals("text", steps[1].action)
        assertEquals("天气", steps[1].text)
        assertNull(steps[1].expect)
        assertFalse(steps[1].isCoordinateAction)

        assertEquals("key", steps[2].action)
        assertEquals(66, steps[2].keyCode)

        assertEquals("swipe", steps[3].action)
        assertEquals(260L, steps[3].durationMs)

        assertEquals("wait", steps[4].action)
        assertEquals(800L, steps[4].waitMs)
        assertFalse(steps[4].isAction)

        assertEquals("delete", steps[5].action)
        assertEquals(3, steps[5].count)

        assertEquals("double_tap", steps[6].action)
        assertEquals(80L, steps[6].intervalMs)

        assertEquals("long_press", steps[7].action)
        assertEquals(500f, steps[7].x!!, 0.001f)
        assertEquals(900f, steps[7].y!!, 0.001f)
        assertEquals(800L, steps[7].durationMs)
        assertTrue(steps[7].isCoordinateAction)
    }

    @Test
    fun longPressAliasesAndMissingCoordsAreHandled() {
        val parsed = DisplaySequence.parse("""[{"action":"longpress","x":10,"y":20},{"action":"长按","x":30,"y":40}]""")
        assertTrue(parsed is DisplayStepsParse.Ok)
        val steps = (parsed as DisplayStepsParse.Ok).steps
        assertEquals("long_press", steps[0].action)
        assertEquals("long_press", steps[1].action)
        assertNull(steps[0].durationMs)
        assertTrue(DisplaySequence.parse("""[{"action":"long_press","x":10}]""") is DisplayStepsParse.Error)
    }

    @Test
    fun parseAcceptsWrapperObjectAndRawJsonArrayString() {
        val wrapped = """{"steps":[{"action":"tap","x":1,"y":2,"allow_no_change":true}]}"""
        val a = DisplaySequence.parse(wrapped) as DisplayStepsParse.Ok
        assertEquals(1, a.steps.size)
        assertTrue(a.steps[0].allowNoChange)

        val rawArray = """[{"action":"tap","x":1,"y":2}]"""
        val b = DisplaySequence.parse(rawArray) as DisplayStepsParse.Ok
        assertEquals("tap", b.steps[0].action)
        assertFalse(b.steps[0].continueOnPageChange)

        val pageSwitch = """[{"action":"tap","x":1,"y":2,"continue_on_page_change":true},{"action":"text","text":"ok"}]"""
        val c = DisplaySequence.parse(pageSwitch) as DisplayStepsParse.Ok
        assertTrue(c.steps[0].continueOnPageChange)
        assertFalse(c.steps[1].continueOnPageChange)
    }

    @Test
    fun parseRejectsInvalidInputWithClearMessage() {
        assertTrue(DisplaySequence.parse("") is DisplayStepsParse.Error)
        assertTrue(DisplaySequence.parse(null) is DisplayStepsParse.Error)
        assertTrue(DisplaySequence.parse("not json") is DisplayStepsParse.Error)
        assertTrue(DisplaySequence.parse("[]") is DisplayStepsParse.Error)
        assertTrue(DisplaySequence.parse("""[1,2]""") is DisplayStepsParse.Error)
        assertTrue(DisplaySequence.parse("""[{"action":"fly"}]""") is DisplayStepsParse.Error)
        assertTrue(DisplaySequence.parse("""[{"action":"tap","x":10}]""") is DisplayStepsParse.Error)
        assertTrue(DisplaySequence.parse("""[{"action":"text"}]""") is DisplayStepsParse.Error)
        assertTrue(DisplaySequence.parse("""[{"action":"key"}]""") is DisplayStepsParse.Error)
        assertTrue(DisplaySequence.parse("""[{"action":"swipe","x1":1,"y1":2,"x2":3}]""") is DisplayStepsParse.Error)
        val err = DisplaySequence.parse("""[{"action":"tap","x":1,"y":2},{"action":"text"}]""") as DisplayStepsParse.Error
        assertTrue(err.message.contains("第 2 步"))
    }

    @Test
    fun parseHasNoStepCountCap() {
        // 不限制 sequence 步数：一次编排几十步下滑也应被接受。
        val many = (1..100).joinToString(",", "[", "]") { """{"action":"tap","x":$it,"y":1}""" }
        val parsed = DisplaySequence.parse(many)
        assertTrue(parsed is DisplayStepsParse.Ok)
        assertEquals(100, (parsed as DisplayStepsParse.Ok).steps.size)
    }

    @Test
    fun waitIsClampedAndDefaults() {
        val min = (DisplaySequence.parse("""[{"action":"wait","ms":1}]""") as DisplayStepsParse.Ok).steps[0]
        assertEquals(DisplaySequence.MIN_WAIT_MS, min.waitMs)
        val max = (DisplaySequence.parse("""[{"action":"wait","ms":999999}]""") as DisplayStepsParse.Ok).steps[0]
        assertEquals(DisplaySequence.MAX_WAIT_MS, max.waitMs)
        val def = (DisplaySequence.parse("""[{"action":"wait"}]""") as DisplayStepsParse.Ok).steps[0]
        assertEquals(300L, def.waitMs)
    }

    @Test
    fun summariesAreSingleLineAndCompact() {
        val steps = (DisplaySequence.parse(
            """[{"action":"tap","x":540,"y":1200},{"action":"text","text":"天气"},{"action":"swipe","x1":1,"y1":2,"x2":3,"y2":4},{"action":"key","key_code":66},{"action":"delete","clear_all":true},{"action":"wait","ms":500},{"action":"long_press","x":540,"y":1200,"duration_ms":650}]""",
        ) as DisplayStepsParse.Ok).steps
        assertEquals("tap(540,1200)", DisplaySequence.summary(steps[0]))
        assertEquals("text(\"天气\")", DisplaySequence.summary(steps[1]))
        assertEquals("swipe(1,2→3,4)", DisplaySequence.summary(steps[2]))
        assertEquals("key(66)", DisplaySequence.summary(steps[3]))
        assertEquals("delete(clear_all)", DisplaySequence.summary(steps[4]))
        assertEquals("wait(500ms)", DisplaySequence.summary(steps[5]))
        assertEquals("long_press(540,1200,650ms)", DisplaySequence.summary(steps[6]))
        val longText = DisplaySequence.summary(DisplayStep(action = "text", text = "一".repeat(30)))
        assertTrue(longText.length < 30)
        assertTrue(longText.contains("…"))
    }
}