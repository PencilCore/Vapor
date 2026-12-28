// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 持久目标（Goal）续跑口子的循环级验证：
 * Agent 即将停下时，goalContinuation 返回的提醒以一条隐藏 UserMessage 进入上下文并继续下一轮；
 * 返回 null 时循环正常结束。
 */
class GoalContinuationLoopTest {
    private val userPrompt = UserMessage.ofText("推进任务")

    @Test
    fun goalContinuationInjectsHiddenReminderAndContinuesUntilCallbackReturnsNull() = runTest {
        var calls = 0
        val stream = RecordingStreamFn { index, _ -> textFlow("step $index") }

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(
                model = testModel,
                goalContinuation = {
                    calls++
                    if (calls == 1) "keep going: finish the goal" else null
                },
            ),
            emit = {},
            streamFn = stream,
        )

        // 回调被调用两次：第一次给出提醒并续跑，第二次返回 null 收尾。
        assertEquals(2, calls)
        // 模型被请求了两轮：首轮 + 续跑轮。
        assertEquals(2, stream.contexts.size)
        // 第二轮请求的上下文里带着那条隐藏提醒（UserMessage），且在首条回复之后。
        val secondContext = stream.contexts[1].messages
        val reminder = secondContext.filterIsInstance<UserMessage>().firstOrNull { it.text == "keep going: finish the goal" }
        assertTrue("续跑提醒应进入第二轮上下文", reminder != null)
        assertTrue(
            "续跑提醒应排在首条助手回复之后",
            secondContext.indexOf(reminder!!) > secondContext.indexOfFirst { it is AssistantMessage },
        )
        // 本轮新增消息：用户输入 → 助手回复 → 隐藏提醒 → 续跑后的助手回复。
        assertEquals(4, newMessages.size)
        assertTrue(newMessages[0] is UserMessage)
        assertEquals("step 0", (newMessages[1] as AssistantMessage).textContent)
        assertTrue(newMessages[2] is UserMessage)
        assertEquals("keep going: finish the goal", (newMessages[2] as UserMessage).text)
        assertEquals("step 1", (newMessages[3] as AssistantMessage).textContent)
    }

    @Test
    fun noGoalContinuationLeavesLoopBehaviorUnchanged() = runTest {
        val stream = RecordingStreamFn { index, _ -> textFlow("done $index") }

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        assertEquals(1, stream.contexts.size)
        assertEquals(2, newMessages.size)
        assertEquals("done 0", (newMessages[1] as AssistantMessage).textContent)
    }
}