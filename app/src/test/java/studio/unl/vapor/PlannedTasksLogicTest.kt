// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class PlannedTasksLogicTest {
    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            set(year, month - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun task(
        repeat: PlannedRepeat,
        hour: Int,
        minute: Int = 0,
        weekdays: Set<Int> = emptySet(),
        onceAt: Long? = null,
        enabled: Boolean = true,
    ) = PlannedTask(
        id = "t",
        title = "每日早报",
        prompt = "汇总今天的资讯",
        repeat = repeat,
        hour = hour,
        minute = minute,
        weekdays = weekdays,
        onceAt = onceAt,
        enabled = enabled,
    )

    @Test
    fun dailyTaskRollsToTomorrowWhenTimePassed() {
        val now = at(2026, 12, 21, 10, 15) // 周一 10:15
        val next = plannedNextRun(task(PlannedRepeat.DAILY, 8), now)!!
        val cal = Calendar.getInstance().apply { timeInMillis = next }
        assertEquals(Calendar.TUESDAY, cal.get(Calendar.DAY_OF_WEEK))
        assertEquals(8, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, cal.get(Calendar.MINUTE))
    }

    @Test
    fun dailyTaskRunsLaterTodayWhenTimeAhead() {
        val now = at(2026, 12, 21, 10, 15)
        val next = plannedNextRun(task(PlannedRepeat.DAILY, 12, 30), now)!!
        val cal = Calendar.getInstance().apply { timeInMillis = next }
        assertEquals(21, cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(12, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, cal.get(Calendar.MINUTE))
    }

    @Test
    fun weekdaysTaskSkipsWeekend() {
        val friday = at(2026, 12, 25, 10, 0) // 周五 10:00
        val next = plannedNextRun(task(PlannedRepeat.WEEKDAYS, 9), friday)!!
        val cal = Calendar.getInstance().apply { timeInMillis = next }
        assertEquals(Calendar.MONDAY, cal.get(Calendar.DAY_OF_WEEK))
        assertEquals(28, cal.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun weeklyTaskWaitsForSelectedWeekdayNextWeek() {
        val monday = at(2026, 12, 21, 10, 0) // 周一 10:00，已过 09:00
        val next = plannedNextRun(
            task(PlannedRepeat.WEEKLY, 9, weekdays = setOf(Calendar.MONDAY, Calendar.WEDNESDAY)),
            monday,
        )!!
        val cal = Calendar.getInstance().apply { timeInMillis = next }
        assertEquals(Calendar.WEDNESDAY, cal.get(Calendar.DAY_OF_WEEK))
        assertEquals(23, cal.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun onceTaskExpiresWhenPast() {
        val now = at(2026, 12, 21, 10, 0)
        assertNull(plannedNextRun(task(PlannedRepeat.ONCE, 8, onceAt = at(2026, 12, 21, 8, 0)), now))
        val future = at(2026, 12, 21, 12, 0)
        assertEquals(future, plannedNextRun(task(PlannedRepeat.ONCE, 12, onceAt = future), now))
    }

    @Test
    fun scheduleLabelsAreReadable() {
        val now = at(2026, 12, 21, 10, 0)
        assertEquals(
            "每周一、三 08:00",
            plannedScheduleLabel(task(PlannedRepeat.WEEKLY, 8, weekdays = setOf(Calendar.MONDAY, Calendar.WEDNESDAY))),
        )
        assertEquals("每天 08:00", plannedScheduleLabel(task(PlannedRepeat.DAILY, 8)))
        assertEquals("工作日 09:00", plannedScheduleLabel(task(PlannedRepeat.WEEKDAYS, 9)))
        val next = plannedNextRun(task(PlannedRepeat.DAILY, 8), now)!!
        assertTrue(next > now)
    }
}