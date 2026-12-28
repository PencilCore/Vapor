// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ThinkingContent
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.UserMessage
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueTurnTest {
    private val system = SystemMessage(content = "sys")
    private val user = UserMessage.ofText("写一篇长文")

    private fun assistant(
        text: String,
        stopReason: StopReason = StopReason.STOP,
        thinking: String = "",
    ) = AssistantMessage(
        content = buildList {
            if (thinking.isNotBlank()) add(ThinkingContent(thinking))
            if (text.isNotBlank()) add(TextContent(text))
        },
        api = "openai-completions",
        provider = "openai",
        model = "test-model",
        stopReason = stopReason,
    )

    @Test
    fun partialFailureKeepsWrittenTextAndAddsContinueInstruction() {
        val failed = assistant("第一部分已经写完，", stopReason = StopReason.ERROR, thinking = "先列提纲")
        val prep = prepareContinuation(
            transcript = listOf(system, user, failed),
            api = "openai-completions",
            provider = "openai",
            model = "test-model",
        )
        assertEquals(ContinuePlan.ContinueFromPartial, prep.plan)
        assertEquals(4, prep.messages.size)
        val carried = prep.messages[2] as AssistantMessage
        assertEquals("第一部分已经写完，", carried.textContent)
        assertEquals("先列提纲", carried.reasoningContent)
        assertEquals(StopReason.STOP, carried.stopReason)
        val instruction = prep.messages[3] as UserMessage
        assertEquals(CONTINUE_INSTRUCTION, instruction.text)
    }

    @Test
    fun failedAfterToolResultWithPartialTextContinuesTextInsteadOfRerunningTool() {
        val toolResult = ToolResultMessage(
            toolCallId = "call-1",
            toolName = "web_search",
            content = listOf(TextContent("搜索结果")),
        )
        val failed = assistant("根据搜索结果，", stopReason = StopReason.ABORTED)
        val prep = prepareContinuation(listOf(system, user, toolResult, failed))
        assertEquals(ContinuePlan.ContinueFromPartial, prep.plan)
        val carried = prep.messages[3] as AssistantMessage
        assertEquals("根据搜索结果，", carried.textContent)
        assertTrue(prep.messages.last() is UserMessage && (prep.messages.last() as UserMessage).text == CONTINUE_INSTRUCTION)
    }

    @Test
    fun failedAfterToolResultWithoutTextResumesAgentLoop() {
        val toolResult = ToolResultMessage(
            toolCallId = "call-1",
            toolName = "web_search",
            content = listOf(TextContent("搜索结果")),
        )
        val failed = assistant("", stopReason = StopReason.ABORTED)
        val prep = prepareContinuation(listOf(system, user, toolResult, failed))
        assertEquals(ContinuePlan.ResumeFromTool, prep.plan)
        assertEquals(3, prep.messages.size)
        assertEquals(toolResult, prep.messages.last())
    }

    @Test
    fun restoredTranscriptFallsBackToVisibleBubbleText() {
        // 进程重启后失败消息已被清理：转录只剩 user，界面气泡仍保留部分正文。
        val prep = prepareContinuation(
            transcript = listOf(system, user),
            fallbackText = "界面里已经显示的半段",
            fallbackThinking = "已展示的思考",
        )
        assertEquals(ContinuePlan.ContinueFromPartial, prep.plan)
        val carried = prep.messages[2] as AssistantMessage
        assertEquals("界面里已经显示的半段", carried.textContent)
        assertEquals("已展示的思考", carried.reasoningContent)
        assertEquals(CONTINUE_INSTRUCTION, (prep.messages[3] as UserMessage).text)
    }

    @Test
    fun abortedEmptyFrameFallsBackToVisibleBubbleText() {
        // 用户点了停止：取消路径只往转录里补一条空的 ABORTED 帧，界面上仍留着已流出的半截正文。
        val prep = prepareContinuation(
            transcript = listOf(system, user, assistant("", stopReason = StopReason.ABORTED)),
            fallbackText = "已经写出来的半段",
            fallbackThinking = "想了一半的推理",
        )
        assertEquals(ContinuePlan.ContinueFromPartial, prep.plan)
        val carried = prep.messages[2] as AssistantMessage
        assertEquals("已经写出来的半段", carried.textContent)
        assertEquals("想了一半的推理", carried.reasoningContent)
        assertEquals(CONTINUE_INSTRUCTION, (prep.messages[3] as UserMessage).text)
    }

    @Test
    fun failureWithoutAnyOutputFallsBackToFreshRetry() {
        val failed = assistant("", stopReason = StopReason.ERROR)
        val prep = prepareContinuation(listOf(system, user, failed))
        assertEquals(ContinuePlan.RetryFresh, prep.plan)
        assertEquals(listOf<AgentMessage>(system, user, failed), prep.messages)
    }

    @Test
    fun repeatedContinueAfterEmptyFailureDoesNotDuplicateInstruction() {
        val first = prepareContinuation(
            transcript = listOf(system, user, assistant("已写一半", stopReason = StopReason.ERROR)),
        )
        val second = prepareContinuation(
            transcript = first.messages + assistant("", stopReason = StopReason.ERROR),
        )
        assertEquals(ContinuePlan.ContinueFromPartial, second.plan)
        assertEquals(first.messages.size, second.messages.size)
        assertEquals(CONTINUE_INSTRUCTION, (second.messages.last() as UserMessage).text)
    }

    @Test
    fun restoredDuringContinuationOnlyCarriesNewlyStreamedDelta() {
        val first = prepareContinuation(
            transcript = listOf(system, user, assistant("第一段", stopReason = StopReason.ERROR)),
        )
        // 进程在续写途中被杀：转录停在继续指令上，界面上同一气泡已经显示「第一段 + 第二段」。
        val prep = prepareContinuation(
            transcript = first.messages,
            fallbackText = "第一段第二段",
            fallbackThinking = "",
        )
        assertEquals(ContinuePlan.ContinueFromPartial, prep.plan)
        val carried = prep.messages[prep.messages.size - 2] as AssistantMessage
        assertEquals("第二段", carried.textContent)
        assertEquals(CONTINUE_INSTRUCTION, (prep.messages.last() as UserMessage).text)
    }

    @Test
    fun danglingToolCallAfterInterruptGetsPlaceholderResult() {
        // 模型刚发出工具调用、工具还没跑完进程就被杀：转录停在带 tool_calls 的助手消息上。
        val toolCall = AssistantMessage(
            content = listOf(ToolCallContent(id = "call-1", name = "terminal", arguments = JsonObject(emptyMap()))),
            api = "openai-completions",
            provider = "openai",
            model = "test-model",
            stopReason = StopReason.TOOL_USE,
        )
        val prep = prepareContinuation(listOf(system, user, toolCall))
        assertEquals(ContinuePlan.ResumeFromTool, prep.plan)
        assertEquals(4, prep.messages.size)
        val placeholder = prep.messages.last() as ToolResultMessage
        assertEquals("call-1", placeholder.toolCallId)
        assertEquals("terminal", placeholder.toolName)
        assertTrue(placeholder.isError)
    }

    @Test
    fun partiallyAnsweredToolBatchGetsMissingPlaceholder() {
        val toolCall = AssistantMessage(
            content = listOf(
                ToolCallContent(id = "call-1", name = "terminal", arguments = JsonObject(emptyMap())),
                ToolCallContent(id = "call-2", name = "browser_open", arguments = JsonObject(emptyMap())),
            ),
            api = "openai-completions",
            provider = "openai",
            model = "test-model",
            stopReason = StopReason.TOOL_USE,
        )
        val firstResult = ToolResultMessage(
            toolCallId = "call-1",
            toolName = "terminal",
            content = listOf(TextContent("ok")),
        )
        val prep = prepareContinuation(listOf(system, user, toolCall, firstResult))
        assertEquals(ContinuePlan.ResumeFromTool, prep.plan)
        assertEquals(5, prep.messages.size)
        assertEquals(firstResult, prep.messages[3])
        val placeholder = prep.messages.last() as ToolResultMessage
        assertEquals("call-2", placeholder.toolCallId)
        assertTrue(placeholder.isError)
    }

    @Test
    fun continuationTextAndThinkingAppend() {
        assertEquals("abc", appendContinuationText("abc", ""))
        assertEquals("abc", appendContinuationText("", "abc"))
        assertEquals("前半后半", appendContinuationText("前半", "后半"))
        assertEquals("旧的", appendContinuationThinking("旧的", "  "))
        assertEquals("新的", appendContinuationThinking("", "新的"))
        assertEquals("旧的\n\n新的", appendContinuationThinking("旧的", "新的"))
    }

    @Test
    fun continuationThinkingDeduplicatesRestatedReasoning() {
        val base = "先检查设置页的模型选择逻辑，再决定怎么改代码比较稳妥。"
        // 模型把已有思考原样重述一遍：保留一份，不重复显示。
        assertEquals(base, appendContinuationThinking(base, base))
        assertEquals(base, appendContinuationThinking(base, "  先检查设置页的模型选择逻辑  "))
        // 还在重述已有思考的前缀 / 结尾：先不追加。
        assertEquals(base, appendContinuationThinking(base, "先检查设置页的模型"))
        assertEquals(base, appendContinuationThinking(base, "再决定怎么改代码比较稳妥。"))
        // 从已有思考开头重述后继续往下写：只补新增部分。
        assertEquals(base + "然后改代码。", appendContinuationThinking(base, base + "然后改代码。"))
        // 接着已有思考的结尾继续写：合并重叠，只留一份。
        val tail = "再决定怎么改代码比较稳妥。"
        assertEquals(base + "先看看设置存储。", appendContinuationThinking(base, tail + "先看看设置存储。"))
        // 真正的新思考：用空行隔开追加，之前的思考原样保留。
        assertEquals(base + "\n\n另外还要补一个单测。", appendContinuationThinking(base, "另外还要补一个单测。"))
    }

    @Test
    fun multiRoundSegmentsAppendWithBlankLine() {
        // 同一轮工具循环里模型分多段输出的正文：下一段开始流式输出时不能覆盖前面的阶段正文。
        assertEquals("第一段", appendSegmentText("", "第一段"))
        assertEquals("第一段", appendSegmentText("第一段", ""))
        assertEquals("第一段\n\n第二段", appendSegmentText("第一段", "第二段"))
        assertEquals("第一段\n\n第二段\n\n最终回答", appendSegmentText("第一段\n\n第二段", "最终回答"))
        assertEquals("第一段\n第二段", appendSegmentText("第一段\n", "第二段"))
        assertEquals("第一段\n第二段", appendSegmentText("第一段", "\n第二段"))
    }
}