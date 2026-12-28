// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 回收站自动删除（默认 30 天、可调 0–365 天）的纯逻辑测试。 */
class TrashRetentionTest {

    private val day = TRASH_DAY_MS

    @Test
    fun defaultRetentionIsThirtyDays() {
        assertEquals(30, DEFAULT_TRASH_RETENTION_DAYS)
        assertFalse(isTrashExpired(0L, now = 30 * day, retentionDays = DEFAULT_TRASH_RETENTION_DAYS))
    }

    @Test
    fun expiresExactlyAtRetentionBoundary() {
        val trashedAt = 1_000L * day
        assertFalse(isTrashExpired(trashedAt, now = trashedAt + 30 * day - 1, retentionDays = 30))
        assertTrue(isTrashExpired(trashedAt, now = trashedAt + 30 * day, retentionDays = 30))
        assertTrue(isTrashExpired(trashedAt, now = trashedAt + 31 * day, retentionDays = 30))
    }

    @Test
    fun retentionDaysIsAdjustable() {
        val trashedAt = 5 * day
        assertTrue(isTrashExpired(trashedAt, now = trashedAt + 8 * day, retentionDays = 7))
        assertFalse(isTrashExpired(trashedAt, now = trashedAt + 8 * day, retentionDays = 30))
        assertFalse(isTrashExpired(trashedAt, now = trashedAt + 200 * day, retentionDays = 0))
        // 超过上限按 365 天收敛
        assertEquals(365, clampTrashRetentionDays(9999))
        assertEquals(0, clampTrashRetentionDays(-5))
    }

    @Test
    fun missingTimestampNeverExpires() {
        assertFalse(isTrashExpired(null, now = 1000 * day, retentionDays = 30))
        assertFalse(isTrashExpired(0L, now = 1000 * day, retentionDays = 30))
    }

    @Test
    fun daysLeftRoundsUpAndZeroWhenNeverOrExpired() {
        val trashedAt = 10 * day
        assertEquals(30, trashDaysLeft(trashedAt, now = trashedAt, retentionDays = 30))
        assertEquals(1, trashDaysLeft(trashedAt, now = trashedAt + 29 * day + 1, retentionDays = 30))
        assertEquals(0, trashDaysLeft(trashedAt, now = trashedAt + 30 * day, retentionDays = 30))
        assertEquals(0, trashDaysLeft(trashedAt, now = trashedAt + 100 * day, retentionDays = 0))
        assertEquals(0, trashDaysLeft(null, now = trashedAt, retentionDays = 30))
    }
}