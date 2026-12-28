// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 会话运行态登记表：宿主在会话开始 / 结束一轮 Agent 运行时同步维护。
 *
 * 虚拟屏归属校验用它判断原所属会话（旧任务）是否已经空闲：
 * 旧任务空闲时，新任务可以直接接管虚拟屏 owner（直接抢归属），而不是报 OWNER_MISMATCH；
 * 只有旧任务仍在运行时才继续拒绝跨会话操作。
 *
 * 同时对外暴露 [runningIds]（StateFlow）：悬浮球等全局浮层据此判断「是否有任意会话正在运行」，
 * 不再只看当前正在查看的那个会话的运行态。
 */
object ConversationRunState {
    private val _runningIds = MutableStateFlow<Set<String>>(emptySet())
    /** 当前正在执行 Agent 轮次的会话 id 集合（任意会话变化都会推送）。 */
    val runningIds: StateFlow<Set<String>> = _runningIds.asStateFlow()

    /** 标记某个会话是否正在执行一轮 Agent 任务（开始 / 结束轮次时由宿主调用）。 */
    fun setRunning(conversationId: String, running: Boolean) {
        val id = conversationId.trim()
        if (id.isEmpty()) return
        _runningIds.value = if (running) _runningIds.value + id else _runningIds.value - id
    }

    /** 指定会话是否正在运行。 */
    fun isRunning(conversationId: String?): Boolean {
        val id = conversationId?.trim().orEmpty()
        return id.isNotEmpty() && id in _runningIds.value
    }

    /** 指定会话是否已空闲（没有正在运行的 Agent 轮次）。 */
    fun isIdle(conversationId: String?): Boolean = !isRunning(conversationId)

    /** 清空全部运行标记（仅用于解绑 / 重置等兜底场景）。 */
    fun clear() {
        _runningIds.value = emptySet()
    }
}