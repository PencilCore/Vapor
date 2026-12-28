// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.Context

/** Root 检测结果的持久化快照：状态、可用的 su 路径与上次验证时间。 */
data class RootSnapshot(
    val state: RootState = RootState.UNKNOWN,
    val suPath: String? = null,
    val checkedAt: Long = 0L,
)

/** 把持久化的状态字符串解析回枚举；空值或损坏值退回 UNKNOWN。 */
fun parseRootState(name: String?): RootState =
    runCatching { RootState.valueOf(name.orEmpty()) }.getOrDefault(RootState.UNKNOWN)

/** 规范化快照：只有已授权时才保留 su 路径，时间戳不能为负。 */
fun sanitizeRootSnapshot(snapshot: RootSnapshot): RootSnapshot {
    val checkedAt = snapshot.checkedAt.coerceAtLeast(0L)
    val suPath = if (snapshot.state == RootState.GRANTED) snapshot.suPath?.takeIf { it.isNotBlank() } else null
    return snapshot.copy(suPath = suPath, checkedAt = checkedAt)
}

/** 把 Root 检测结果写到 SharedPreferences，避免进程重启后状态退回「未检测」。 */
class RootStateStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("vapor_root", Context.MODE_PRIVATE)

    fun load(): RootSnapshot {
        val state = parseRootState(prefs.getString(KEY_STATE, null))
        val path = prefs.getString(KEY_SU, null)?.takeIf { it.isNotBlank() }
        return sanitizeRootSnapshot(
            RootSnapshot(state = state, suPath = path, checkedAt = prefs.getLong(KEY_CHECKED_AT, 0L)),
        )
    }

    fun save(snapshot: RootSnapshot) {
        val clean = sanitizeRootSnapshot(snapshot)
        prefs.edit()
            .putString(KEY_STATE, clean.state.name)
            .putString(KEY_SU, clean.suPath)
            .putLong(KEY_CHECKED_AT, clean.checkedAt)
            .apply()
    }

    private companion object {
        const val KEY_STATE = "state"
        const val KEY_SU = "su_path"
        const val KEY_CHECKED_AT = "checked_at"
    }
}