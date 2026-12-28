// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkTimelineVisibilityTest {
    private fun call(id: String, thinking: String = "") = ToolStep(
        callId = id,
        toolName = "browser_open",
        argumentsSummary = "",
        leadThinking = thinking,
        status = ToolStatus.Success,
    )

    @Test
    fun stageOnlyKeepsOnlyStageTextInOriginalOrder() {
        // 时间线里既有思考块又有两次工具调用，阶段正文分别挂在两次调用前。
        val calls = listOf(call("c1", thinking = "先看看设置页面。"), call("c2", thinking = "再确认一下结果。"))
        val entries = assembleEntries(
            thought = "最后总结一下。",
            thoughtStreaming = false,
            thoughtSeconds = null,
            calls = calls,
            thoughtKey = "work-1-thought",
        )
        val stageNotes = listOf(
            WorkStageNote(callIds = listOf("c1"), text = "我先打开设置看看。"),
            WorkStageNote(callIds = listOf("c2"), text = "设置里已经打开了，我再读一遍确认。"),
        )
        val full = buildTimeline(entries, stageNotes)
        // 完整时间线：阶段正文紧挨在对应工具调用前，普通节点（思考 / 工具调用）都在。
        assertTrue(full.any { it is TimelineItem.Node })
        assertTrue(full.any { it is TimelineItem.Stage })

        // 仅显示阶段文本：思考块与工具调用全部被隐藏，只剩两段阶段正文，顺序不变。
        val visible = visibleTimeline(full, stageOnly = true)
        assertEquals(2, visible.size)
        assertEquals(
            listOf("我先打开设置看看。", "设置里已经打开了，我再读一遍确认。"),
            visible.map { (it as TimelineItem.Stage).note.text },
        )
    }

    @Test
    fun otherModesKeepFullTimeline() {
        val entries = assembleEntries(
            thought = "想一想。",
            thoughtStreaming = false,
            thoughtSeconds = null,
            calls = listOf(call("c1")),
            thoughtKey = "work-1-thought",
        )
        val stageNotes = listOf(WorkStageNote(callIds = listOf("c1"), text = "我先查一下。"))
        val full = buildTimeline(entries, stageNotes)
        assertEquals(full, visibleTimeline(full, stageOnly = false))
    }

    @Test
    fun stageOnlyWithoutStageNotesIsEmpty() {
        val entries = assembleEntries(
            thought = "只有思考。",
            thoughtStreaming = false,
            thoughtSeconds = null,
            calls = listOf(call("c1")),
            thoughtKey = "work-1-thought",
        )
        val full = buildTimeline(entries, emptyList())
        assertTrue(visibleTimeline(full, stageOnly = true).isEmpty())
    }
}