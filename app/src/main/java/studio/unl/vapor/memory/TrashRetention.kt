// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

/** 回收站默认保留天数；0 表示不自动删除。 */
const val DEFAULT_TRASH_RETENTION_DAYS = 30

/** 回收站保留天数上限（365 天）。 */
const val MAX_TRASH_RETENTION_DAYS = 365

/** 一天的毫秒数（回收站到期计算用）。 */
const val TRASH_DAY_MS = 24L * 60L * 60L * 1000L

/** 把回收站保留天数收敛到 0..[MAX_TRASH_RETENTION_DAYS]（0 = 永不自动删除）。 */
fun clampTrashRetentionDays(days: Int): Int = days.coerceIn(0, MAX_TRASH_RETENTION_DAYS)

/** 这条回收站内容是否已超过保留期（[trashedAt] 为空或 [retentionDays] <= 0 都视为不过期）。 */
fun isTrashExpired(trashedAt: Long?, now: Long, retentionDays: Int): Boolean {
    if (trashedAt == null || trashedAt <= 0L) return false
    val days = clampTrashRetentionDays(retentionDays)
    if (days <= 0) return false
    return now - trashedAt >= days * TRASH_DAY_MS
}

/** 距离自动删除还剩几天（向上取整，至少 1）；永不自动删除、已过期或无时间戳返回 0。 */
fun trashDaysLeft(trashedAt: Long?, now: Long, retentionDays: Int): Int {
    if (trashedAt == null || trashedAt <= 0L) return 0
    val days = clampTrashRetentionDays(retentionDays)
    if (days <= 0) return 0
    val remaining = days * TRASH_DAY_MS - (now - trashedAt)
    if (remaining <= 0L) return 0
    return ((remaining + TRASH_DAY_MS - 1) / TRASH_DAY_MS).toInt()
}