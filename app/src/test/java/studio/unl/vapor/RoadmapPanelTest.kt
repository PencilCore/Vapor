// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.chat.ChatNotice
import studio.unl.vapor.chat.NoticeKind

class RoadmapPanelTest {
    @Test
    fun assistantNodeShowsOnlyStageMessagesAndMainText() {
        // 三轮模型输出：前两轮带工具调用（阶段消息），最后一轮不带工具调用（主文本）。
        // 每轮思考过程都不进路线图，阶段消息与主文本按发生顺序各归各位。
        val item = ChatItem(
            id = 2,
            role = "assistant",
            text = "我先打开设置。\n\n已经打开，看看界面。\n\n这是最终回复。",
            thinking = "内部思考：不要出现在路线图里",
            rounds = listOf(
                AssistantRound(text = "我先打开设置。", thinking = "思考一", callIds = listOf("c1")),
                AssistantRound(text = "已经打开，看看界面。", thinking = "思考二", callIds = listOf("c2")),
                AssistantRound(text = "这是最终回复。", thinking = "尾部思考", callIds = emptyList()),
            ),
        )
        val events = roadmapEvents(listOf(item))
        val assistant = events.single() as RoadmapEvent.Assistant

        assertEquals(listOf("我先打开设置。", "已经打开，看看界面。"), assistant.stages.map { it.text })
        assertEquals("这是最终回复。", assistant.text)
        assertFalse(assistant.running)
        assertEquals(RoadmapPhase.Done, assistant.phase)
        assertFalse(assistant.stages.any { it.text.contains("思考") })
        assertFalse(assistant.text.contains("思考"))

        val summary = roadmapSummary(events)
        assertEquals(1, summary.nodes)
        assertEquals(2, summary.stages)
        assertEquals(0, summary.failed)
        assertFalse(summary.running)
    }

    @Test
    fun legacyMessageWithoutRoundsFallsBackToWholeText() {
        // 旧消息只有整段正文与整段思考：没有阶段消息可取，主文本退回整段正文。
        val item = ChatItem(
            id = 5,
            role = "assistant",
            text = "旧消息的最终回复。",
            thinking = "旧消息的思考过程",
        )
        val assistant = roadmapEvents(listOf(item)).single() as RoadmapEvent.Assistant
        assertTrue(assistant.stages.isEmpty())
        assertEquals("旧消息的最终回复。", assistant.text)
    }

    @Test
    fun runningAssistantWithOnlyStageMessageShowsRunningAndEmptyMainText() {
        // 正在运行：已有一轮阶段消息、主文本还没开始写，节点保持运行态，主文本为空由界面显示占位。
        val item = ChatItem(
            id = 7,
            role = "assistant",
            text = "我先看一下设置。",
            rounds = listOf(
                AssistantRound(text = "我先看一下设置。", thinking = "思考", callIds = listOf("c1")),
                AssistantRound(text = "", thinking = "还在想"),
            ),
            pending = true,
            streamPhase = StreamPhase.Thinking,
        )
        val events = roadmapEvents(listOf(item))
        val assistant = events.single() as RoadmapEvent.Assistant
        assertEquals(listOf("我先看一下设置。"), assistant.stages.map { it.text })
        assertEquals("", assistant.text)
        assertTrue(assistant.running)
        assertEquals(RoadmapPhase.Running, assistant.phase)
        assertTrue(roadmapSummary(events).running)
    }

    @Test
    fun duplicatedStageTextIsDroppedAndFailedNoticeIsCounted() {
        val assistantItem = ChatItem(
            id = 9,
            role = "assistant",
            text = "",
            rounds = listOf(
                AssistantRound(text = "同一句阶段消息", callIds = listOf("c1")),
                AssistantRound(text = "同一句阶段消息", callIds = listOf("c2")),
                AssistantRound(text = "最终回复", callIds = emptyList()),
            ),
        )
        val noticeItem = ChatItem(
            id = 10,
            role = "notice",
            text = "",
            notice = ChatNotice(kind = NoticeKind.RuntimeFailed),
        )
        val events = roadmapEvents(listOf(assistantItem, noticeItem))
        val assistant = events[0] as RoadmapEvent.Assistant
        assertEquals(1, assistant.stages.size)
        val notice = events[1] as RoadmapEvent.Notice
        assertTrue(notice.failed)
        val summary = roadmapSummary(events)
        assertEquals(2, summary.nodes)
        assertEquals(1, summary.stages)
        assertEquals(1, summary.failed)
    }
}