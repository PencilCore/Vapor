// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.chat.goalPauseDetail
import studio.unl.vapor.chat.goalStatusLabel
import studio.unl.vapor.goal.Goal
import studio.unl.vapor.goal.GoalPauseReason
import studio.unl.vapor.goal.GoalStatus

/** 持续目标状态条（GoalStrip）的文案映射 + 默认调用规则。 */
class GoalStripTest {

    @Test
    fun statusLabelsCoverEveryState() {
        assertEquals("持续目标 · 进行中", goalStatusLabel(GoalStatus.ACTIVE))
        assertEquals("持续目标 · 已暂停", goalStatusLabel(GoalStatus.PAUSED))
        assertEquals("持续目标 · 已受阻", goalStatusLabel(GoalStatus.BLOCKED))
        assertEquals("持续目标 · 已完成", goalStatusLabel(GoalStatus.COMPLETE))
        assertEquals("持续目标", goalStatusLabel("unknown"))
    }

    @Test
    fun pauseDetailExplainsWhyItPaused() {
        val paused = Goal(status = GoalStatus.PAUSED)
        assertEquals("已暂停：你点了停止", goalPauseDetail(paused.copy(pauseReason = GoalPauseReason.USER_STOP)))
        assertEquals("已暂停：你暂停了目标", goalPauseDetail(paused.copy(pauseReason = GoalPauseReason.USER_COMMAND)))
        assertEquals(
            "已暂停：自动续跑次数已用尽，点「继续推进」重置次数",
            goalPauseDetail(paused.copy(pauseReason = GoalPauseReason.BUDGET)),
        )
        // 非暂停状态不显示暂停原因（即使旧字段里残留了 pauseReason）。
        assertEquals("", goalPauseDetail(Goal(status = GoalStatus.ACTIVE, pauseReason = GoalPauseReason.USER_STOP)))
        assertEquals("", goalPauseDetail(Goal(status = GoalStatus.COMPLETE)))
    }

    @Test
    fun goalPolicyTellsModelToCreateGoalByDefaultWithoutAsking() {
        val policy = VaporPrompts.GOAL_POLICY
        // 默认调用：长任务由模型自己建目标，不等用户敲命令 / 不先问。
        assertTrue(policy.contains("By default"))
        assertTrue(policy.contains("create_goal"))
        assertTrue(policy.contains("without asking"))
        // 过程中记进度、完成 / 受阻要有证据。
        assertTrue(policy.contains("update_goal(status=\"progress\")"))
        assertTrue(policy.contains("complete"))
        assertTrue(policy.contains("blocked"))
        // 普通单轮问答不建目标；规则里不出现 /goal 命令（用户态入口不进系统提示）。
        assertTrue(policy.contains("single-turn"))
        assertTrue(!policy.contains("/goal"))
    }
}