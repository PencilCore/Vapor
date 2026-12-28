// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class PlannedTaskRunLogicTest {
    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            set(year, month - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun dailyTaskFiresAtTriggerMomentThenRollsToNextDay() {
        val scheduled = at(2026, 12, 21, 8, 0)
        val daily = PlannedTask(
            id = "t",
            title = "每日早报",
            prompt = "汇总今天的资讯",
            repeat = PlannedRepeat.DAILY,
            hour = 8,
            minute = 0,
            enabled = true,
        )
        // 排下一次时能看到今天的 08:00。
        assertEquals(scheduled, plannedNextRun(daily, scheduled - 60_000))
        // 闹钟正好在 08:00 触发后再算下一次：必须是明天 08:00，不能还是同一时刻（否则会重复触发）。
        val next = plannedNextRun(daily, scheduled)!!
        val cal = Calendar.getInstance().apply { timeInMillis = next }
        assertEquals(22, cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, cal.get(Calendar.MINUTE))
    }

    @Test
    fun onceTaskHasNoNextRunAtTriggerMoment() {
        val scheduled = at(2026, 12, 21, 8, 0)
        val once = PlannedTask(
            id = "t",
            title = "一次性任务",
            prompt = "交电费",
            repeat = PlannedRepeat.ONCE,
            hour = 8,
            minute = 0,
            onceAt = scheduled,
            enabled = true,
        )
        assertEquals(scheduled, plannedNextRun(once, scheduled - 60_000))
        org.junit.Assert.assertNull(plannedNextRun(once, scheduled))
    }

    @Test
    fun runStoreRoundTripsAndToleratesBadData() {
        val runs = listOf(
            PlannedTaskRun(
                taskId = "a",
                status = PlannedTaskRunStatus.SUCCESS,
                startedAtMs = 1_000,
                finishedAtMs = 2_000,
                conversationId = "conv-1",
                preview = "早报已完成",
            ),
            PlannedTaskRun(
                taskId = "b",
                status = PlannedTaskRunStatus.FAILED,
                startedAtMs = 3_000,
                finishedAtMs = 4_000,
                error = "请先在 设置 → 模型服务 里添加服务商和模型",
            ),
        )
        val decoded = PlannedTaskRunStore.decode(PlannedTaskRunStore.encode(runs))
        assertEquals(setOf("a", "b"), decoded.keys)
        assertEquals(PlannedTaskRunStatus.SUCCESS, decoded.getValue("a").status)
        assertEquals("早报已完成", decoded.getValue("a").preview)
        assertEquals("conv-1", decoded.getValue("a").conversationId)
        assertEquals(PlannedTaskRunStatus.FAILED, decoded.getValue("b").status)
        assertEquals("请先在 设置 → 模型服务 里添加服务商和模型", decoded.getValue("b").error)
        assertTrue(PlannedTaskRunStore.decode("not-json").isEmpty())
        assertTrue(PlannedTaskRunStore.decode(null).isEmpty())
    }

    @Test
    fun runLabelShowsStatusAndDetail() {
        val success = PlannedTaskRun(
            taskId = "a",
            status = PlannedTaskRunStatus.SUCCESS,
            startedAtMs = 1_000,
            finishedAtMs = 2_000,
            preview = "今天的早报摘要",
        )
        assertTrue(plannedRunLabel(success).contains("已完成"))
        assertTrue(plannedRunLabel(success).contains("今天的早报摘要"))

        val failed = PlannedTaskRun(
            taskId = "a",
            status = PlannedTaskRunStatus.FAILED,
            finishedAtMs = 2_000,
            error = "API Key 无效",
        )
        assertTrue(plannedRunLabel(failed).contains("失败"))
        assertTrue(plannedRunLabel(failed).contains("API Key 无效"))

        val running = PlannedTaskRun(taskId = "a", status = PlannedTaskRunStatus.RUNNING, startedAtMs = 2_000)
        assertTrue(plannedRunLabel(running).contains("正在执行"))
    }
}