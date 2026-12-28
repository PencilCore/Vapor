// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.goal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 持续目标（Goal）纯逻辑单测：创建 / 更新 / 自动续跑预算 / 暂停恢复 / 提示词文本。 */
class GoalLogicTest {

    private val t0 = 1_000L

    private fun activeGoal(maxTurns: Int = 3): Goal =
        (GoalLogic.create(null, "复习完五份作业", "不要提交", maxTurns, t0) as GoalActionResult.Ok).goal!!

    // ---- create ----

    @Test
    fun createRejectsBlankObjective() {
        val result = GoalLogic.create(null, "   ", "", null, t0)
        assertTrue(result is GoalActionResult.Error)
    }

    @Test
    fun createBuildsActiveGoalWithDefaultBudget() {
        val goal = activeGoal(maxTurns = Goal.DEFAULT_MAX_TURNS)
        assertEquals(GoalStatus.ACTIVE, goal.status)
        assertEquals("复习完五份作业", goal.objective)
        assertEquals("不要提交", goal.constraints)
        assertEquals(Goal.DEFAULT_MAX_TURNS, goal.maxTurns)
        assertEquals(0, goal.continuationTurns)
        assertTrue(goal.isActive)
    }

    @Test
    fun createClampsMaxTurnsIntoAllowedRange() {
        val tooBig = (GoalLogic.create(null, "x", "", 500, t0) as GoalActionResult.Ok).goal!!
        assertEquals(Goal.MAX_TURNS_CAP, tooBig.maxTurns)
        val tooSmall = (GoalLogic.create(null, "x", "", 0, t0) as GoalActionResult.Ok).goal!!
        assertEquals(1, tooSmall.maxTurns)
        val defaulted = (GoalLogic.create(null, "x", "", null, t0) as GoalActionResult.Ok).goal!!
        assertEquals(Goal.DEFAULT_MAX_TURNS, defaulted.maxTurns)
    }

    @Test
    fun createRejectsWhenAnotherGoalIsActiveButAllowsAfterItEnds() {
        val active = activeGoal()
        assertTrue(GoalLogic.create(active, "另一个目标", "", null, t0 + 1) is GoalActionResult.Error)

        val finished = active.copy(status = GoalStatus.COMPLETE, outcome = "done")
        val next = GoalLogic.create(finished, "另一个目标", "", null, t0 + 2)
        assertTrue(next is GoalActionResult.Ok)
        assertEquals("另一个目标", (next as GoalActionResult.Ok).goal!!.objective)
    }

    // ---- update ----

    @Test
    fun updateRequiresExistingGoal() {
        assertTrue(GoalLogic.update(null, "progress", "step", t0) is GoalActionResult.Error)
    }

    @Test
    fun updateRejectsUnknownStatus() {
        assertTrue(GoalLogic.update(activeGoal(), "banana", "x", t0) is GoalActionResult.Error)
    }

    @Test
    fun progressRecordsCheckpointWithoutChangingStatus() {
        val goal = activeGoal()
        val result = GoalLogic.update(goal, "progress", "第 1 题做完", t0 + 5) as GoalActionResult.Ok
        val updated = result.goal!!
        assertEquals(GoalStatus.ACTIVE, updated.status)
        assertEquals("第 1 题做完", updated.progress)
        assertEquals(t0 + 5, updated.updatedAt)
        assertTrue(result.text.contains("第 1 题做完"))
    }

    @Test
    fun progressRequiresSummary() {
        assertTrue(GoalLogic.update(activeGoal(), "progress", "  ", t0) is GoalActionResult.Error)
    }

    @Test
    fun completeRequiresEvidenceAndMarksComplete() {
        val goal = activeGoal()
        assertTrue(GoalLogic.update(goal, "complete", "", t0) is GoalActionResult.Error)
        val result = GoalLogic.update(goal, "complete", "五份作业全部提交，截图见附件", t0 + 9) as GoalActionResult.Ok
        val updated = result.goal!!
        assertEquals(GoalStatus.COMPLETE, updated.status)
        assertEquals("五份作业全部提交，截图见附件", updated.outcome)
        // 已结束的目标不能再更新。
        assertTrue(GoalLogic.update(updated, "progress", "x", t0 + 10) is GoalActionResult.Error)
    }

    @Test
    fun blockedRequiresReasonAndMarksBlocked() {
        val goal = activeGoal()
        assertTrue(GoalLogic.update(goal, "blocked", "", t0) is GoalActionResult.Error)
        val result = GoalLogic.update(goal, "blocked", "要求扫码登录，当前无法操作", t0 + 9) as GoalActionResult.Ok
        val updated = result.goal!!
        assertEquals(GoalStatus.BLOCKED, updated.status)
        assertEquals("要求扫码登录，当前无法操作", updated.outcome)
    }

    @Test
    fun statusAliasesAreNormalized() {
        val done = GoalLogic.update(activeGoal(), "done", "ok", t0) as GoalActionResult.Ok
        assertEquals(GoalStatus.COMPLETE, done.goal!!.status)
        val stuck = GoalLogic.update(activeGoal(), "stuck", "原因", t0) as GoalActionResult.Ok
        assertEquals(GoalStatus.BLOCKED, stuck.goal!!.status)
        val note = GoalLogic.update(activeGoal(), "checkpoint", "进度", t0) as GoalActionResult.Ok
        assertEquals(GoalStatus.ACTIVE, note.goal!!.status)
        assertEquals("进度", note.goal!!.progress)
    }

    // ---- 自动续跑 ----

    @Test
    fun nextContinuationConsumesBudgetAndAutoPausesWhenExhausted() {
        var goal: Goal = activeGoal(maxTurns = 2)

        val (afterFirst, firstReminder) = GoalLogic.nextContinuation(goal, t0 + 1)
        assertNotNull(firstReminder)
        assertEquals(GoalStatus.ACTIVE, afterFirst!!.status)
        assertEquals(1, afterFirst.continuationTurns)
        assertTrue(firstReminder!!.contains("1/2"))
        assertTrue(firstReminder.contains("复习完五份作业"))

        val (afterSecond, secondReminder) = GoalLogic.nextContinuation(afterFirst, t0 + 2)
        assertNotNull(secondReminder)
        assertEquals(2, afterSecond!!.continuationTurns)
        assertTrue(secondReminder!!.contains("2/2"))

        // 预算用尽：不再续跑，自动转 paused（pauseReason = budget）。
        val (afterThird, thirdReminder) = GoalLogic.nextContinuation(afterSecond, t0 + 3)
        assertNull(thirdReminder)
        assertEquals(GoalStatus.PAUSED, afterThird!!.status)
        assertEquals(GoalPauseReason.BUDGET, afterThird.pauseReason)
        assertEquals(2, afterThird.continuationTurns)
    }

    @Test
    fun nextContinuationDoesNothingForNonActiveOrMissingGoals() {
        val paused = activeGoal().copy(status = GoalStatus.PAUSED)
        val (p1, r1) = GoalLogic.nextContinuation(paused, t0)
        assertSame(paused, p1)
        assertNull(r1)

        val completed = activeGoal().copy(status = GoalStatus.COMPLETE, outcome = "done")
        val (p2, r2) = GoalLogic.nextContinuation(completed, t0)
        assertSame(completed, p2)
        assertNull(r2)

        val (p3, r3) = GoalLogic.nextContinuation(null, t0)
        assertNull(p3)
        assertNull(r3)
    }

    // ---- 暂停 / 恢复 ----

    @Test
    fun pauseOnlyAffectsActiveGoal() {
        val goal = activeGoal()
        val paused = GoalLogic.pause(goal, GoalPauseReason.USER_STOP, t0 + 7)!!
        assertEquals(GoalStatus.PAUSED, paused.status)
        assertEquals(GoalPauseReason.USER_STOP, paused.pauseReason)

        // 已经 paused 的目标不会被再次暂停改写原因。
        val again = GoalLogic.pause(paused, GoalPauseReason.BUDGET, t0 + 8)
        assertEquals(paused, again)
    }

    @Test
    fun resumeResetsBudgetAndOnlyAffectsPausedGoal() {
        val paused = GoalLogic.pause(activeGoal(), GoalPauseReason.BUDGET, t0)!!
            .copy(continuationTurns = 3, progress = "做到一半")
        val resumed = GoalLogic.resume(paused, t0 + 10)!!
        assertEquals(GoalStatus.ACTIVE, resumed.status)
        assertEquals(0, resumed.continuationTurns)
        assertEquals("", resumed.pauseReason)
        assertEquals("做到一半", resumed.progress)

        val active = activeGoal()
        assertEquals(active, GoalLogic.resume(active, t0 + 11))
        assertNull(GoalLogic.resume(null, t0))
    }

    // ---- describe / 提示词 ----

    @Test
    fun describeCoversEveryState() {
        assertTrue(GoalLogic.describe(null).contains("没有持续目标"))
        val active = activeGoal().copy(continuationTurns = 1, maxTurns = 5)
        assertTrue(GoalLogic.describe(active).contains("进行中"))
        assertTrue(GoalLogic.describe(active).contains("1/5"))
        assertTrue(GoalLogic.describe(active.copy(status = GoalStatus.PAUSED)).contains("已暂停"))
        assertTrue(GoalLogic.describe(active.copy(status = GoalStatus.BLOCKED, outcome = "需要登录")).contains("需要登录"))
        assertTrue(GoalLogic.describe(active.copy(status = GoalStatus.COMPLETE, outcome = "全部完成")).contains("全部完成"))
    }

    @Test
    fun contextBlockGuidesModelDifferentlyPerStatus() {
        val active = activeGoal()
        val activeBlock = GoalPrompts.contextBlock(active)
        assertTrue(activeBlock.contains("[Goal · active]"))
        assertTrue(activeBlock.contains("update_goal"))
        assertTrue(activeBlock.contains("复习完五份作业"))
        assertTrue(activeBlock.contains("不要提交"))

        val pausedBlock = GoalPrompts.contextBlock(
            active.copy(status = GoalStatus.PAUSED, pauseReason = GoalPauseReason.USER_STOP),
        )
        assertTrue(pausedBlock.contains("[Goal · paused]"))
        assertTrue(pausedBlock.contains("the user stopped the run"))
        assertTrue(pausedBlock.contains("Do not auto-continue"))

        val blockedBlock = GoalPrompts.contextBlock(
            active.copy(status = GoalStatus.BLOCKED, outcome = "缺少验证码"),
        )
        assertTrue(blockedBlock.contains("[Goal · blocked]"))
        assertTrue(blockedBlock.contains("缺少验证码"))

        val completeBlock = GoalPrompts.contextBlock(
            active.copy(status = GoalStatus.COMPLETE, outcome = "五份都做完"),
        )
        assertTrue(completeBlock.contains("[Goal · complete]"))
        assertTrue(completeBlock.contains("no longer auto-continues"))
    }

    @Test
    fun continuationReminderStatesBudgetAndObjective() {
        val goal = activeGoal(maxTurns = 4).copy(continuationTurns = 2, progress = "做到第 3 份")
        val reminder = GoalPrompts.continuationReminder(goal)
        assertTrue(reminder.contains("auto-continuation 2/4"))
        assertTrue(reminder.contains("复习完五份作业"))
        assertTrue(reminder.contains("做到第 3 份"))
        assertTrue(reminder.contains("remaining after this one: 2"))
        assertTrue(reminder.contains("update_goal(status=\"complete\""))
    }

    @Test
    fun turnsLeftNeverGoesNegative() {
        val goal = activeGoal(maxTurns = 2).copy(continuationTurns = 5)
        assertEquals(0, goal.turnsLeft)
        assertFalse(goal.copy(continuationTurns = 1).turnsLeft < 0)
    }
}