// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolStepMergeTest {
    private fun call(id: String, name: String, arg: String = ""): ToolCallContent =
        ToolCallContent(
            id = id,
            name = name,
            arguments = if (arg.isEmpty()) JsonObject(emptyMap()) else JsonObject(mapOf("query" to JsonPrimitive(arg))),
        )

    private fun result(id: String, name: String, text: String, error: Boolean = false): ToolResultMessage =
        ToolResultMessage(
            toolCallId = id,
            toolName = name,
            content = listOf(TextContent(text)),
            isError = error,
            durationMs = 12L,
        )

    private fun ToolCallContent.apply(
        steps: List<ToolStep>,
        text: String = "ok",
        error: Boolean = false,
    ): List<ToolStep> = mergeToolResult(mergeToolSteps(steps, listOf(this)), result(id, name, text, error))

    @Test
    fun laterAssistantStepAppendsAfterEarlierCalls() {
        // 第 1 步：并行两个调用 → 第 2 步：又出现一个新调用
        var steps = mergeToolSteps(emptyList(), listOf(call("c1", "get_time"), call("c2", "get_battery_status")))
        steps = mergeToolResult(steps, result("c1", "get_time", "12:00"))
        steps = mergeToolResult(steps, result("c2", "get_battery_status", "80%"))
        steps = mergeToolSteps(steps, listOf(call("c3", "web_search", "天气")))

        assertEquals(listOf("c1", "c2", "c3"), steps.map { it.callId })
        // 已有步骤的结果与状态不被冲掉，新步骤为 Running
        assertEquals(ToolStatus.Success, steps[0].status)
        assertEquals("12:00", steps[0].resultSummary)
        assertEquals(ToolStatus.Success, steps[1].status)
        assertEquals("80%", steps[1].resultSummary)
        assertEquals(ToolStatus.Running, steps[2].status)
        assertEquals("天气", steps[2].argumentsSummary)
    }

    @Test
    fun repeatedSnapshotsKeepOrderAndRefreshArguments() {
        // 流式快照：同一步的调用参数逐渐补全
        var steps = mergeToolSteps(emptyList(), listOf(call("c1", "get_time")))
        steps = mergeToolSteps(steps, listOf(call("c1", "get_time"), call("c2", "web_search", "上海天气")))
        steps = mergeToolResult(steps, result("c2", "web_search", "晴"))
        steps = mergeToolSteps(steps, listOf(call("c1", "get_time"), call("c2", "web_search", "上海天气 明天")))

        assertEquals(listOf("c1", "c2"), steps.map { it.callId })
        assertEquals(ToolStatus.Success, steps[1].status)
        assertEquals("晴", steps[1].resultSummary)
        assertEquals("上海天气 明天", steps[1].argumentsSummary)
    }

    @Test
    fun threeStepsKeepChronologicalOrder() {
        var steps = emptyList<ToolStep>()
        steps = call("a", "tool_search", "search").apply(steps, "found")
        steps = call("b", "web_search", "q1").apply(steps, "r1")
        steps = call("c", "web_search", "q2").apply(steps, "r2")
        steps = call("d", "get_time").apply(steps, "now")
        assertEquals(listOf("a", "b", "c", "d"), steps.map { it.callId })
        // 每个调用都是独立派生步骤，末尾再挂尚未归属的当前思考。
        val entries = assembleEntries("最后再想一想", false, null, steps, "k")
        assertEquals(5, entries.size)
        assertEquals("d", (entries[3] as WorkEntry.Call).step.callId)
        val tail = entries[4] as WorkEntry.Thought
        assertEquals("最后再想一想", tail.content)
    }

    @Test
    fun leadThinkingTravelsWithItsDerivedStep() {
        var steps = mergeToolSteps(emptyList(), listOf(call("c1", "get_time")), leadThinking = "先看现在几点")
        assertEquals("先看现在几点", steps[0].leadThinking)
        steps = mergeToolResult(steps, result("c1", "get_time", "12:00"))
        steps = mergeToolSteps(steps, listOf(call("c2", "web_search", "天气")), leadThinking = "再查一下天气")
        assertEquals("先看现在几点", steps[0].leadThinking)
        assertEquals("再查一下天气", steps[1].leadThinking)
    }

    @Test
    fun thoughtsAndCallsInterleaveAsSeparateEntries() {
        var steps = mergeToolSteps(emptyList(), listOf(call("c1", "get_time")), leadThinking = "先看现在几点")
        steps = mergeToolResult(steps, result("c1", "get_time", "12:00"))
        steps = mergeToolSteps(
            steps,
            listOf(call("c2", "web_search", "天气"), call("c3", "web_search", "温度")),
            leadThinking = "再查一下天气",
        )
        val entries = assembleEntries("最后再想一想", false, null, steps, "tail")

        // 思考、调用、思考、调用、调用、末尾思考——每个独立成行，并行调用共享的思考只出现一次。
        assertEquals(6, entries.size)
        assertEquals("先看现在几点", (entries[0] as WorkEntry.Thought).content)
        assertEquals("c1", (entries[1] as WorkEntry.Call).step.callId)
        assertEquals("再查一下天气", (entries[2] as WorkEntry.Thought).content)
        assertEquals("c2", (entries[3] as WorkEntry.Call).step.callId)
        assertEquals("c3", (entries[4] as WorkEntry.Call).step.callId)
        assertEquals("最后再想一想", (entries[5] as WorkEntry.Thought).content)
        assertEquals(3, countThoughtBlocks("最后再想一想", steps))
    }

    @Test
    fun resultWithoutMatchingCallIsAppendedOnce() {
        var steps = mergeToolSteps(emptyList(), listOf(call("c1", "get_time")))
        val orphan = result("c9", "get_battery_status", "50%")
        steps = mergeToolResult(steps, orphan)
        // 之后助手快照才带上该调用：保留原位置与结果，不重复追加
        steps = mergeToolSteps(steps, listOf(call("c9", "get_battery_status")))

        assertEquals(listOf("c1", "c9"), steps.map { it.callId })
        assertEquals(ToolStatus.Success, steps[1].status)
        assertEquals("50%", steps[1].resultSummary)
    }

    @Test
    fun resultImagesAttachToMatchingStepInOrderWithoutDuplicates() {
        var steps = mergeToolSteps(emptyList(), listOf(call("c1", "display"), call("c2", "web_search", "q")))
        steps = mergeToolResult(
            steps,
            result("c1", "display", "截图已保存"),
            images = listOf("/tmp/shot-1.jpg"),
        )
        // 同一个工具结果重复通知时不重复追加图片。
        steps = mergeToolResult(
            steps,
            result("c1", "display", "截图已保存"),
            images = listOf("/tmp/shot-1.jpg", "/tmp/shot-2.jpg"),
        )

        assertEquals(listOf("/tmp/shot-1.jpg", "/tmp/shot-2.jpg"), steps[0].images)
        assertEquals(emptyList<String>(), steps[1].images)
    }
}