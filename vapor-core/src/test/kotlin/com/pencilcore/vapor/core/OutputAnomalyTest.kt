// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputAnomalyTest {
    @Test
    fun repeatedSentenceTripsAndKeepsSingleCopy() {
        val unit = "这是一段模型陷入循环之后反复输出的完整句子，用来验证流式重复检测能够准确截断重复内容。"
        val detector = StreamRepeatDetector()
        val builder = StringBuilder()
        var trip: RepeatTrip? = null
        for (i in 0 until 12) {
            val result = detector.feed(unit)
            builder.append(result.allowed)
            if (result.trip != null) {
                trip = result.trip
                break
            }
        }
        assertNotNull(trip)
        assertTrue(detector.isTripped)
        val kept = builder.toString().take(trip!!.cutOffset)
        assertEquals(unit, kept)
        assertTrue(trip!!.detail.contains("重复"))
        // 已触发后不再放行任何内容
        assertEquals("", detector.feed("more text").allowed)
    }

    @Test
    fun singleCharacterSpamTripsAtThreshold() {
        val detector = StreamRepeatDetector()
        var trip: RepeatTrip? = null
        val allowed = StringBuilder()
        repeat(64) {
            val result = detector.feed("啊")
            allowed.append(result.allowed)
            if (result.trip != null) trip = result.trip
        }
        assertNotNull(trip)
        assertEquals(1, trip!!.cutOffset)
        assertEquals("啊", allowed.toString().take(trip!!.cutOffset))
    }

    @Test
    fun deepNestedLatexClosingBracesAreBalancedAndDoNotTrip() {
        // 400 层嵌套根号：结尾连续 400 个 } 是合法结构，不能当成重复字符截断。
        val formula = buildString {
            for (i in 1 until 400) append("\\sqrt{$i+")
            append("\\sqrt{400")
            repeat(400) { append('}') }
        }
        val detector = StreamRepeatDetector()
        val allowed = StringBuilder()
        var trip: RepeatTrip? = null
        var index = 0
        while (index < formula.length) {
            val end = minOf(index + 23, formula.length)
            val result = detector.feed(formula.substring(index, end))
            allowed.append(result.allowed)
            if (result.trip != null) trip = result.trip
            index = end
        }
        assertNull(trip)
        assertFalse(detector.isTripped)
        assertEquals(formula, allowed.toString())
    }

    @Test
    fun nestedBracesLongerThanTailWindowStillBalance() {
        // 超过 32K 滑窗的超深嵌套：前面的左括号已被窗口裁掉，需要靠结转计数继续配对。
        val formula = buildString {
            for (i in 1 until 4000) append("\\sqrt{$i+")
            append("\\sqrt{4000")
            repeat(4000) { append('}') }
        }
        assertTrue(formula.length > 40000)
        val detector = StreamRepeatDetector()
        var tripped = false
        var index = 0
        while (index < formula.length) {
            val end = minOf(index + 97, formula.length)
            if (detector.feed(formula.substring(index, end)).trip != null) tripped = true
            index = end
        }
        assertFalse(tripped)
        assertFalse(detector.isTripped)
    }

    @Test
    fun deepNestedParenthesesAreBalancedAndDoNotTrip() {
        val text = "(".repeat(90) + "x" + ")".repeat(90)
        val detector = StreamRepeatDetector()
        val result = detector.feed(text)
        assertNull(result.trip)
        assertFalse(detector.isTripped)
        assertEquals(text, result.allowed)
    }

    @Test
    fun latexStressTestFormulaInsideDisplayMathDoesNotTrip() {
        // 压力测试：几百层嵌套分式，源码里 \frac{\text{哎}}{ 大量重复，属于合法公式，不能按复读截断。
        val depth = 300
        val formula = buildString {
            append("$$")
            repeat(depth) { append("\\frac{\\text{哎}}{") }
            append("\\text{哎}")
            repeat(depth) { append('}') }
            append("$$")
        }
        val detector = StreamRepeatDetector()
        val allowed = StringBuilder()
        var trip: RepeatTrip? = null
        var index = 0
        while (index < formula.length) {
            val end = minOf(index + 11, formula.length)
            val result = detector.feed(formula.substring(index, end))
            allowed.append(result.allowed)
            if (result.trip != null) trip = result.trip
            index = end
        }
        assertNull(trip)
        assertFalse(detector.isTripped)
        assertEquals(formula, allowed.toString())
    }

    @Test
    fun latexStressTestFormulaInInlineAndBracketMathDoesNotTrip() {
        val inline = "$" + "\\sqrt{1+".repeat(200) + "x" + "}".repeat(200) + "$"
        val bracket = "\\[" + "\\frac{1}{".repeat(200) + "x" + "}".repeat(200) + "\\]"
        for (text in listOf(inline, bracket)) {
            val detector = StreamRepeatDetector()
            val allowed = StringBuilder()
            var trip: RepeatTrip? = null
            var index = 0
            while (index < text.length) {
                val end = minOf(index + 5, text.length)
                val result = detector.feed(text.substring(index, end))
                allowed.append(result.allowed)
                if (result.trip != null) trip = result.trip
                index = end
            }
            assertNull(trip)
            assertFalse(detector.isTripped)
            assertEquals(text, allowed.toString())
        }
    }

    @Test
    fun repetitionOutsideMathStillTripsAfterStressFormula() {
        val prefix = "$$" + "\\frac{1}{".repeat(120) + "x" + "}".repeat(120) + "$$"
        val unit = "这是一段模型陷入循环之后反复输出的完整句子，用来验证公式之后的正文重复仍然会被准确截断。"
        val detector = StreamRepeatDetector()
        val allowed = StringBuilder()
        var trip: RepeatTrip? = null
        allowed.append(detector.feed(prefix).allowed)
        repeat(12) {
            if (trip == null) {
                val result = detector.feed(unit)
                allowed.append(result.allowed)
                trip = result.trip
            }
        }
        assertNotNull(trip)
        assertTrue(detector.isTripped)
        assertEquals(prefix + unit, allowed.toString().take(trip!!.cutOffset))
    }

    @Test
    fun thinkingLatexStressTestFormulaDoesNotTrip() {
        val depth = 200
        val formula = "$$" + "\\frac{\\text{哎}}{".repeat(depth) + "\\text{哎}" + "}".repeat(depth) + "$$"
        val detector = ThinkingLoopDetector()
        val allowed = StringBuilder()
        var trip: RepeatTrip? = null
        var index = 0
        while (index < formula.length) {
            val end = minOf(index + 9, formula.length)
            val result = detector.feed(formula.substring(index, end))
            allowed.append(result.allowed)
            if (result.trip != null) trip = result.trip
            index = end
        }
        assertNull(trip)
        assertFalse(detector.isTripped)
        assertEquals(formula, allowed.toString())
    }

    @Test
    fun closingBraceSpamWithoutOpensStillTrips() {
        val detector = StreamRepeatDetector()
        var trip: RepeatTrip? = null
        val allowed = StringBuilder()
        repeat(80) {
            val result = detector.feed("}")
            allowed.append(result.allowed)
            if (result.trip != null) trip = result.trip
        }
        assertNotNull(trip)
        assertTrue(detector.isTripped)
        assertEquals(1, trip!!.cutOffset)
        assertEquals("}", allowed.toString().take(trip!!.cutOffset))
    }

    @Test
    fun excessClosingBracesBeyondOpenedPairsStillTrip() {
        val head = "\\sqrt{1}"
        val detector = StreamRepeatDetector()
        val result = detector.feed(head + "}".repeat(70))
        val trip = result.trip
        assertNotNull(trip)
        assertEquals("检测到重复字符（连续 70 次）", trip!!.detail)
        // 保留配平后的公式本体和第一份多余右括号
        assertEquals("\\sqrt{1}}", result.allowed.take(trip.cutOffset))
    }

    @Test
    fun normalProseDoesNotTrip() {
        val detector = StreamRepeatDetector()
        val text = buildString {
            repeat(3) {
                append("第${it + 1}步：先检查网络连接，然后重新运行构建命令，确认测试是否通过。\n")
            }
        }
        val result = detector.feed(text)
        assertNull(result.trip)
        assertFalse(detector.isTripped)
        assertEquals(text, result.allowed)
    }

    @Test
    fun repeatedMarkdownListIsDetectedInsteadOfResetByStructureMarker() {
        val item = "\n- 打开设置里的通知"
        val detector = StreamRepeatDetector()
        val allowed = StringBuilder()
        var trip: RepeatTrip? = null
        repeat(12) {
            if (trip == null) {
                val result = detector.feed(item)
                allowed.append(result.allowed)
                trip = result.trip
            }
        }
        assertNotNull(trip)
        assertTrue(detector.isTripped)
        assertEquals(item, allowed.toString().take(trip!!.cutOffset))
    }

    @Test
    fun repeatedLongParagraphBeyondOldMaxPeriodIsDetected() {
        val unit = buildString {
            for (i in 0 until 40) append("第${i}条说明用来把这段测试文本拉长到七百个字符以上，确保单个周期超过旧上限五百一十二也能被检测到。")
        }
        assertTrue(unit.length > 700)
        val detector = StreamRepeatDetector()
        val allowed = StringBuilder()
        var trip: RepeatTrip? = null
        repeat(4) {
            if (trip == null) {
                val result = detector.feed(unit)
                allowed.append(result.allowed)
                trip = result.trip
            }
        }
        assertNotNull(trip)
        assertEquals(unit, allowed.toString().take(trip!!.cutOffset))
    }

    @Test
    fun codeFenceSplitAcrossChunksStillSkipsCodeBlock() {
        val detector = StreamRepeatDetector()
        val codeLine = "val x = 1\n"
        var tripped = false
        for (chunk in listOf("`", "`", "`kotlin\n")) {
            if (detector.feed(chunk).trip != null) tripped = true
        }
        repeat(40) {
            if (detector.feed(codeLine).trip != null) tripped = true
        }
        for (chunk in listOf("``", "`")) {
            if (detector.feed(chunk).trip != null) tripped = true
        }
        assertFalse(tripped)
        assertFalse(detector.isTripped)
    }

    @Test
    fun fencedCodeBlockIsSkipped() {
        val detector = StreamRepeatDetector()
        val code = "```kotlin\n" + "val x = 1\n".repeat(40) + "```"
        val result = detector.feed(code)
        assertNull(result.trip)
        assertFalse(detector.isTripped)
    }

    @Test
    fun thinkingRepeatedSentenceTripsAndKeepsFirstCopy() {
        val unit = "让我再仔细核对一下这个边界条件是否正确，然后再继续往下推理。"
        val detector = ThinkingLoopDetector()
        var trip: RepeatTrip? = null
        val allowed = StringBuilder()
        repeat(12) {
            if (trip == null) {
                val result = detector.feed(unit)
                allowed.append(result.allowed)
                trip = result.trip
            }
        }
        assertNotNull(trip)
        assertTrue(detector.isTripped)
        assertEquals(OutputAnomalyKind.REPEATED_THINKING, trip!!.kind)
        assertTrue(trip.detail.contains("重复"))
        assertEquals(unit, allowed.toString().take(trip.cutOffset))
        assertEquals("", detector.feed("more").allowed)
    }

    @Test
    fun thinkingAlternatingSentenceCycleTrips() {
        val a = "检查一下模块A的初始化顺序是否正确。"
        val b = "再确认模块B的销毁流程有没有遗漏。"
        val detector = ThinkingLoopDetector()
        val text = (a + b).repeat(12)
        val result = detector.feed(text)
        assertNotNull(result.trip)
        assertTrue(detector.isTripped)
        // 连续观察满 8 轮（16 句）才触发；触发时切到循环窗口的第一轮之后，只保留一轮
        assertEquals(a + b, result.allowed)
    }

    @Test
    fun thinkingRepeatedLongBlockTripsAtThreshold() {
        val block = buildString {
            repeat(8) { append("第${it}个子步骤需要检查缓存命中率与响应时长之间的平衡关系。") }
        }
        assertTrue(block.length >= 64)
        val detector = ThinkingLoopDetector()
        val result = detector.feed(block.repeat(10))
        assertNotNull(result.trip)
        assertTrue(detector.isTripped)
        assertEquals(block, result.allowed)
    }

    @Test
    fun thinkingLegitimateDeliberationDoesNotTrip() {
        val detector = ThinkingLoopDetector()
        // 适度重复（4 次同句）+ 大量各不相同的推理，不应触发
        val normal = buildString {
            repeat(4) { append("让我再仔细核对一下这个边界条件是否正确，然后再继续往下推理。") }
            for (i in 0 until 60) {
                append("第${i}步需要考虑条件${(i * 13) % 97}以及另外几个变量之间的依赖关系，然后判断是否需要继续验证。\n")
            }
            repeat(30) { append("再检查一下第${it}项配置，确认没有遗漏后再继续。\n") }
        }
        assertTrue(normal.length > 3000)
        val result = detector.feed(normal)
        assertNull(result.trip)
        assertFalse(detector.isTripped)
        assertEquals(normal, result.allowed)
    }

    @Test
    fun thinkingFencedCodeBlockRepetitionIsIgnored() {
        val detector = ThinkingLoopDetector()
        val code = "```kotlin\n" + "val x = 1\n".repeat(40) + "```\n"
        val result = detector.feed(code + "代码写完了，继续下一步分析。")
        assertNull(result.trip)
        assertFalse(detector.isTripped)
    }

    @Test
    fun thinkingSingleCharacterSpamTripsAtBackstop() {
        val detector = ThinkingLoopDetector()
        var trip: RepeatTrip? = null
        val allowed = StringBuilder()
        repeat(1030) {
            if (trip == null) {
                val result = detector.feed("啊")
                allowed.append(result.allowed)
                trip = result.trip
            }
        }
        assertNotNull(trip)
        assertTrue(detector.isTripped)
        assertEquals(1, trip!!.cutOffset)
        assertEquals("啊", allowed.toString().take(trip.cutOffset))
    }

    @Test
    fun structureLinesResetHistory() {
        val policy = OutputGuardPolicy(maxPeriod = 32, sameCharThreshold = 10)
        val detector = StreamRepeatDetector(policy)
        // 先积累一段短重复，再被表格结构线打断，不应跨结构判断
        val result = detector.feed("--------------------------------------------------\n| a | b |\n| - | - |\n")
        assertNull(result.trip)
    }

    @Test
    fun toolBreakerWarnsAtThreeAndForcesAtSixWhenNoProgress() {
        val guard = RepeatToolCallGuard(RepeatToolBreakerConfig())
        var warnings = 0
        var forced: RepeatBreakerDecision.ForceWrapUp? = null
        repeat(6) { i ->
            when (val d = guard.onBatch("bash:{\"command\":\"ls\"}", "same-observation")) {
                is RepeatBreakerDecision.Warn -> warnings++
                is RepeatBreakerDecision.ForceWrapUp -> forced = d
                RepeatBreakerDecision.None -> Unit
            }
            if (i < 2) assertEquals(0, warnings)
            if (i == 2) assertEquals(1, warnings)
        }
        assertEquals(1, warnings)
        assertNotNull(forced)
        assertTrue(forced!!.detail.contains("6"))
        assertTrue(guard.forcedWrapUp)
    }

    @Test
    fun changingObservationsWarnButDoNotForceStop() {
        val guard = RepeatToolCallGuard(RepeatToolBreakerConfig())
        var warnings = 0
        var forced = false
        repeat(10) { i ->
            when (val d = guard.onBatch("bash:{\"command\":\"ls\"}", "observation-$i")) {
                is RepeatBreakerDecision.Warn -> warnings++
                is RepeatBreakerDecision.ForceWrapUp -> forced = true
                RepeatBreakerDecision.None -> Unit
            }
        }
        assertEquals(1, warnings)
        assertFalse(forced)
        assertFalse(guard.forcedWrapUp)
    }

    @Test
    fun repeatedScrollSwipesAreNeverWarnedOrForceStopped() {
        val guard = RepeatToolCallGuard(RepeatToolBreakerConfig())
        // 长列表连续下滑：参数完全相同、每次结果在变 —— 既不该提醒也不该强制收尾。
        repeat(30) { i ->
            val d = guard.onBatch(
                "display:{\"action\":\"swipe\",\"x1\":540,\"y1\":1700,\"x2\":540,\"y2\":700}",
                "list-page-$i",
            )
            assertEquals(RepeatBreakerDecision.None, d)
        }
        // sequence 里批量下滑同样不算重复调用；即使滑到底后结果不再变化也不熔断。
        repeat(30) {
            val d = guard.onBatch(
                "display:{\"action\":\"sequence\",\"steps\":\"[{\\\"action\\\":\\\"swipe\\\",\\\"x1\\\":540,\\\"y1\\\":1700,\\\"x2\\\":540,\\\"y2\\\":700}]\"}",
                "same-observation",
            )
            assertEquals(RepeatBreakerDecision.None, d)
        }
        assertFalse(guard.forcedWrapUp)
    }

    @Test
    fun alternatingToolCycleForcesWrapUp() {
        val guard = RepeatToolCallGuard(RepeatToolBreakerConfig())
        var forced: RepeatBreakerDecision.ForceWrapUp? = null
        repeat(8) { i ->
            val pair = if (i % 2 == 0) "read:{\"path\":\"a\"}" to "obs-a" else "read:{\"path\":\"b\"}" to "obs-b"
            val d = guard.onBatch(pair.first, pair.second)
            if (d is RepeatBreakerDecision.ForceWrapUp) forced = d
        }
        assertNotNull(forced)
        assertTrue(forced!!.detail.contains("period 2"))
    }

    @Test
    fun agentLoopForcesWrapUpAndRejectsToolCallsInWrapUpRound() = runTest {
        var executions = 0
        val tool = makeTool("echo") { _, _, _, _ ->
            executions++
            okResult("same")
        }
        val stream = RecordingStreamFn { index, _ ->
            if (index < 6) {
                toolCallFlow(listOf(ScriptedCall("call-$index", "echo", "{\"value\":\"x\"}")))
            } else {
                textFlow("总结完成")
            }
        }
        val events = mutableListOf<AgentEvent>()
        val config = AgentLoopConfig(
            model = testModel,
            repeatToolBreaker = RepeatToolBreakerConfig(),
        )
        val newMessages = runAgentLoop(
            prompts = listOf(UserMessage.ofText("go")),
            context = AgentContext(tools = listOf(tool)),
            config = config,
            emit = { events.add(it) },
            streamFn = stream,
        )
        // 第 3 轮提醒一次；第 6 轮后熔断，第 7 轮只允许纯文本收尾，不再执行工具
        assertEquals(6, executions)
        assertEquals(7, stream.contexts.size)
        val guardEvent = events.filterIsInstance<AgentEvent.OutputGuardTriggered>().single()
        assertEquals(OutputAnomalyKind.REPEATED_TOOL_CALLS, guardEvent.anomaly.kind)
        val lastAssistant = newMessages.filterIsInstance<AssistantMessage>().last()
        assertEquals("总结完成", lastAssistant.textContent)
        val reminders = newMessages.filterIsInstance<UserMessage>().filter { it.text.contains("tool") }
        assertTrue(reminders.any { it.text.contains("consecutive") && it.text.contains("wrap-up") })
    }

    @Test
    fun canonicalSignatureIgnoresKeyOrderAndShellCosmeticFields() {
        val config = RepeatToolBreakerConfig()
        val a = ToolCallContent(
            id = "1",
            name = "bash",
            arguments = buildJsonObject {
                put("command", JsonPrimitive("ls -la"))
                put("description", JsonPrimitive("list files"))
                put("timeout", JsonPrimitive(30))
            },
        )
        val b = ToolCallContent(
            id = "2",
            name = "bash",
            arguments = buildJsonObject {
                put("timeout", JsonPrimitive(60))
                put("command", JsonPrimitive("ls -la"))
                put("description", JsonPrimitive("another description"))
            },
        )
        assertEquals(toolBatchSignature(listOf(a), config), toolBatchSignature(listOf(b), config))

        val c = ToolCallContent(
            id = "3",
            name = "read",
            arguments = buildJsonObject { put("path", JsonPrimitive("x")); put("limit", JsonPrimitive(10)) },
        )
        val d = ToolCallContent(
            id = "4",
            name = "read",
            arguments = buildJsonObject { put("limit", JsonPrimitive(10)); put("path", JsonPrimitive("x")) },
        )
        assertEquals(toolBatchSignature(listOf(c), config), toolBatchSignature(listOf(d), config))
    }

    private fun browserDigest(text: String): String =
        toolResultDigest(ToolResultMessage(toolCallId = "call", toolName = "browser", content = listOf(TextContent(text))))

    @Test
    fun browserObservationCounterDoesNotHideNoProgressLoop() {
        // 每次 snapshot 首行的「观察 #N」都会自增，但页面正文没有变化 —— 不算进展，交替循环应被熔断。
        val guard = RepeatToolCallGuard(RepeatToolBreakerConfig())
        var forced: RepeatBreakerDecision.ForceWrapUp? = null
        repeat(8) { i ->
            val pair = if (i % 2 == 0) {
                "browser:{\"action\":\"type\",\"text\":\"abc\",\"index\":1}" to
                    browserDigest("已向输入框「密码」输入文本并尝试提交。")
            } else {
                "browser:{\"action\":\"snapshot\"}" to browserDigest(
                    "页面结构（观察 #${i + 1} · 页面代次 1 · 标签 #1）\n页面：The Password Game\n可交互元素：\n[1] input\n",
                )
            }
            val d = guard.onBatch(pair.first, pair.second)
            if (d is RepeatBreakerDecision.ForceWrapUp) forced = d
        }
        assertNotNull(forced)
        assertTrue(forced!!.detail.contains("period 2"))
    }

    @Test
    fun browserObservationOnlyCallsCountAsObservationStall() {
        // 连续只调用 browser 的观察类动作（snapshot / read）而不做任何操作：按「只观察不行动」熔断，不再只靠同签名重复。
        val guard = RepeatToolCallGuard(RepeatToolBreakerConfig())
        val digest = browserDigest("页面结构（观察 #1 · 页面代次 1 · 标签 #1）\n页面：The Password Game\n")
        var forced: RepeatBreakerDecision.ForceWrapUp? = null
        repeat(4) { i ->
            val d = guard.onBatch("browser:{\"action\":\"snapshot\"}", digest.replace("#1", "#${i + 1}"))
            if (d is RepeatBreakerDecision.ForceWrapUp) forced = d
        }
        assertNotNull(forced)
        assertTrue(forced!!.detail.contains("observed"))
    }

    @Test
    fun browserScrollIsNeverWarnedOrForceStopped() {
        val guard = RepeatToolCallGuard(RepeatToolBreakerConfig())
        repeat(20) {
            val d = guard.onBatch(
                "browser:{\"action\":\"scroll\",\"direction\":\"down\"}",
                browserDigest("已向下滚动到 y=1200（页面总高 2000）。"),
            )
            assertEquals(RepeatBreakerDecision.None, d)
        }
        assertFalse(guard.forcedWrapUp)
    }
}