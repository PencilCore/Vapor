// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 定时提醒的纯逻辑：时刻解析与展示格式化，便于单元测试。 */
internal object ReminderLogic {
    /** 单次提醒最远支持 30 天。 */
    const val MAX_DELAY_MS = 30L * 24 * 60 * 60 * 1000

    /**
     * 解析用户给的触发时刻：
     * - "HH:mm"：今天该时刻；若已过则顺延到明天；
     * - "明天 HH:mm"：明天该时刻；
     * - "yyyy-MM-dd HH:mm" / "yyyy-MM-dd'T'HH:mm[:ss]"：绝对时刻（已过返回 null）。
     * 无法识别返回 null。
     */
    fun parseAt(text: String?, nowMs: Long = System.currentTimeMillis()): Long? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val now = Calendar.getInstance().apply { timeInMillis = nowMs }

        // 明天 HH:mm
        val tomorrow = Regex("^明天\\s*(\\d{1,2}):(\\d{2})$").matchEntire(raw)
        if (tomorrow != null) {
            return atClock(now, tomorrow.groupValues[1].toInt(), tomorrow.groupValues[2].toInt(), addDays = 1)
        }
        // HH:mm（今天，已过顺延明天）
        val clock = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(raw)
        if (clock != null) {
            val target = atClock(now, clock.groupValues[1].toInt(), clock.groupValues[2].toInt(), addDays = 0)
            if (target < 0) return null
            return if (target <= nowMs) target + 24L * 3600_000 else target
        }
        // 绝对日期时间
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
        )
        for (pattern in patterns) {
            val sdf = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            val parsed = runCatching { sdf.parse(raw) }.getOrNull() ?: continue
            val ms = parsed.time
            return if (ms > nowMs) ms else null
        }
        return null
    }

    private fun atClock(now: Calendar, hour: Int, minute: Int, addDays: Int): Long {
        if (hour !in 0..23 || minute !in 0..59) return -1L
        return (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (addDays > 0) add(Calendar.DAY_OF_MONTH, addDays)
        }.timeInMillis
    }

    fun formatDateTime(ms: Long): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

    /** 距离触发的人类可读剩余时间。 */
    fun formatRemaining(ms: Long, nowMs: Long = System.currentTimeMillis()): String {
        val diff = ms - nowMs
        if (diff <= 0) return "即将触发"
        val totalSeconds = diff / 1000
        val days = totalSeconds / 86_400
        val hours = (totalSeconds % 86_400) / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return buildString {
            if (days > 0) append("${days} 天 ")
            if (hours > 0) append("${hours} 小时 ")
            if (minutes > 0) append("${minutes} 分 ")
            if (days == 0L && hours == 0L && (minutes == 0L || seconds > 0)) append("${seconds} 秒")
        }.trim()
    }
}
