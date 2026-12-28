// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import kotlin.math.abs

/**
 * 界面树输出精简：
 * - 丢弃不可交互的纯符号/装饰文字节点（如分隔符「·」「›」「|」）；
 * - 同一文字在相邻坐标重复出现（父容器与子控件都暴露同一段文字、WebView 包装节点重复文字）只保留一条；
 * - 若先出现的是不可交互文字、随后同位置出现可交互节点（例如父节点文字 + 子的[点]按钮），保留可交互那条。
 *
 * 只做纯内存判断，方便在 helper（UiAutomation）与无障碍服务两条链路复用和单测。
 */
internal class DisplayTreeCompaction {
    private data class Seen(val cx: Int, val cy: Int, val interactive: Boolean)

    private val seen = HashMap<String, MutableList<Seen>>()

    /**
     * 是否输出这条带文字标签的节点。
     * [interactive] 为 true 表示节点带 [点]/[输]/[滚]/勾选等操作标记（保留）。
     * 文字为空的节点始终放行（由调用方按标记/类名决定是否输出）。
     */
    fun shouldEmit(label: String, cx: Int, cy: Int, interactive: Boolean): Boolean {
        if (label.isEmpty()) return true
        if (!interactive && DECORATIVE_ONLY.matches(label)) return false
        val entries = seen.getOrPut(label) { ArrayList() }
        val near = entries.filter { abs(it.cx - cx) <= DEDUPE_RADIUS_PX && abs(it.cy - cy) <= DEDUPE_RADIUS_PX }
        val skip = when {
            near.isEmpty() -> false
            // 不可交互的重复文字：父节点/前一个节点已经输出过，丢掉。
            !interactive -> true
            // 同一位置已经有可交互节点：重复的按钮文字丢掉。
            near.any { it.interactive } -> true
            // 之前只有不可交互文字、现在才是可交互节点（例如父容器文字 + 子按钮）：保留可交互这条。
            else -> false
        }
        if (!skip) entries.add(Seen(cx, cy, interactive))
        return !skip
    }

    companion object {
        const val MAX_LABEL_CHARS = 100
        private const val DEDUPE_RADIUS_PX = 24
        private val DECORATIVE_ONLY = Regex("^[\\p{P}\\p{S}\\s]+$")
    }
}