// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

/**
 * 最近一次输入操作的落点：主屏，或某块后台虚拟屏。
 *
 * 「返回」这类语义动作在不同屏幕上含义不同：主屏上是让主屏前台应用退一层，
 * 虚拟屏上是让虚拟屏里的应用退一层。记录最近一次操作落在哪块屏上，
 * global_action(back) 就能自动把返回交给正确的对象，而不是一律打到主屏前台应用。
 */
object InputTarget {
    const val MAIN: String = "main"

    @Volatile
    private var lastTarget: String = MAIN

    /** 最近一次输入操作落在主屏（打开应用、无障碍点击/滑动/输入、系统设置页等）。 */
    fun noteMain() {
        lastTarget = MAIN
    }

    /** 最近一次输入操作落在某块虚拟屏（display_tap / swipe / key / text、浮层画布点按等）。 */
    fun noteDisplay(id: String) {
        if (id.isBlank()) return
        lastTarget = id
    }

    /** 最近一次操作是否落在虚拟屏上（尚无操作记录或落在主屏时为 false）。 */
    fun lastIsDisplay(): Boolean = lastTarget != MAIN

    /** 最近一次操作的虚拟屏 id；最近操作在主屏时为 null。 */
    fun lastDisplayId(): String? = lastTarget.takeIf { it != MAIN }

    fun isCurrent(id: String): Boolean = id.isNotBlank() && lastTarget == id
}