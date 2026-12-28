// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

/** 「返回」动作的落点。 */
enum class BackTarget {
    MAIN_SCREEN,
    VIRTUAL_DISPLAY,
}

/**
 * 自动识别返回操作的对象（纯逻辑，方便单测）：
 * - 没有虚拟屏：主屏；
 * - 主屏前台就是 Vapor 自己：主屏返回只会把 Vapor 自己返回掉，交给虚拟屏；
 * - 最近一次输入操作落在虚拟屏：交给虚拟屏（当前正在操作的就是它，主屏应用不受影响）；
 * - 其余：主屏。
 */
object BackRouting {
    fun resolve(
        hasVirtualDisplay: Boolean,
        mainForegroundIsSelf: Boolean,
        lastInteractionOnDisplay: Boolean,
    ): BackTarget = when {
        !hasVirtualDisplay -> BackTarget.MAIN_SCREEN
        mainForegroundIsSelf -> BackTarget.VIRTUAL_DISPLAY
        lastInteractionOnDisplay -> BackTarget.VIRTUAL_DISPLAY
        else -> BackTarget.MAIN_SCREEN
    }
}