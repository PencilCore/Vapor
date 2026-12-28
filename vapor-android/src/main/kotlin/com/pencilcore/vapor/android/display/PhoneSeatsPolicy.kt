// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

/** 当前允许并发操作手机虚拟屏的任务数（手机座位）及仅能一个时的原因。 */
data class SeatLimits(val max: Int, val reason: String?)

/**
 * 手机座位策略（来自 MIKA 的 ParallelCapability）：
 * - Android 14 以下：1（虚拟屏没有独立焦点，不能两块屏同时抢焦点）；
 * - 低内存设备：1；
 * - 其余按用户设置 2–4（默认 2，硬上限 4 个虚拟屏槽位）。
 */
object PhoneSeatsPolicy {
    const val MIN_SDK = 34
    const val MIN = 2
    const val DEFAULT_MAX = 2
    /** 虚拟屏槽位硬上限：最多 4 个。 */
    const val MAX = 4

    fun detect(sdk: Int, lowRam: Boolean, userMax: Int = DEFAULT_MAX): SeatLimits = when {
        sdk < MIN_SDK -> SeatLimits(1, "Android 14 以下仅支持 1 个后台虚拟屏")
        lowRam -> SeatLimits(1, "低内存设备仅支持 1 个后台虚拟屏")
        else -> SeatLimits(userMax.coerceIn(MIN, MAX), null)
    }
}