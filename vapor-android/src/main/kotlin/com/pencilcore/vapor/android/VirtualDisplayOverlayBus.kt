// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 虚拟屏操作悬浮球状态：只在 display 工具真正操作后台虚拟屏时激活。 */
data class VirtualDisplayOverlayState(
    val active: Boolean = false,
    val sessionId: String? = null,
    val packageName: String? = null,
    val appLabel: String? = null,
    /** 最近一次虚拟屏动作（中文短语）。 */
    val actionNote: String = "",
    /** 最近一次虚拟屏动作时间戳（毫秒）：长时间没有动作时自动收起悬浮球。 */
    val lastActionAt: Long = 0L,
)

/**
 * vapor-android 与 app 层之间的桥：display 工具每次操作虚拟屏时写入当前会话，
 * app 层复用同一个 Vapor 云朵悬浮球（平时只是一个球）；用户点球后才把虚拟屏放大弹出。
 */
object VirtualDisplayOverlayBus {
    private val _state = MutableStateFlow(VirtualDisplayOverlayState())
    val state: StateFlow<VirtualDisplayOverlayState> = _state.asStateFlow()

    fun activate(sessionId: String?, packageName: String?, appLabel: String? = null, actionNote: String = "") {
        val id = sessionId?.takeIf { it.isNotBlank() } ?: _state.value.sessionId
        _state.value = VirtualDisplayOverlayState(
            active = true,
            sessionId = id,
            packageName = packageName?.takeIf { it.isNotBlank() } ?: _state.value.packageName,
            appLabel = appLabel?.takeIf { it.isNotBlank() } ?: _state.value.appLabel,
            actionNote = actionNote.takeIf { it.isNotBlank() } ?: _state.value.actionNote,
            lastActionAt = System.currentTimeMillis(),
        )
    }

    fun dismiss() {
        _state.value = VirtualDisplayOverlayState()
    }
}