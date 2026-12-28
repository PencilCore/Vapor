// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 真实主屏前台操作悬浮球状态：只有 foreground 工具真正操作主屏 App 时才激活。 */
data class ForegroundOverlayState(
    val active: Boolean = false,
    val packageName: String? = null,
    val appLabel: String? = null,
    /** 最近一次前台动作（中文短语），阶段文案为空时作为悬浮球旁的兜底提示。 */
    val actionNote: String = "",
    /** 最近一次 foreground 动作时间戳（毫秒）：长时间没有前台动作时自动收起悬浮球。 */
    val lastActionAt: Long = 0L,
)

/**
 * vapor-android 与 app 层之间的桥：ForegroundTools 写入当前前台操作状态，
 * app 层的 ForegroundBallController 监听并挂载系统级无障碍悬浮窗（Vapor Logo 悬浮球 + 径向菜单）。
 */
object ForegroundOverlayBus {
    private val _state = MutableStateFlow(ForegroundOverlayState())
    val state: StateFlow<ForegroundOverlayState> = _state.asStateFlow()

    fun activate(packageName: String?, appLabel: String? = null, actionNote: String = "") {
        val pkg = packageName?.takeIf { it.isNotBlank() }
        val wasActive = _state.value.active
        _state.value = ForegroundOverlayState(
            active = true,
            packageName = pkg ?: _state.value.packageName,
            appLabel = appLabel?.takeIf { it.isNotBlank() } ?: _state.value.appLabel,
            actionNote = actionNote.takeIf { it.isNotBlank() } ?: _state.value.actionNote,
            lastActionAt = System.currentTimeMillis(),
        )
        // 即将操作主屏前台：同步把无障碍订阅升到完整模式，随后读屏树立刻能用 viewId / 完整节点 / 网页增强内容。
        if (!wasActive) VaporAccessibilityService.refreshPowerMode()
    }

    /**
     * 通用前台操作入口（无障碍旧工具、传统 open_app/open_url 等不经过 foreground 工具的主屏动作）：
     * 只要确实在操作外部主屏 App，就激活 Vapor 悬浮球 + 屏幕边缘流光，避免“操作时 logo 不显示”。
     */
    suspend fun activateForCurrentForeground(
        context: Context,
        actionNote: String,
        packageName: String? = null,
        appLabel: String? = null,
    ) {
        val own = context.packageName
        val fg = packageName?.takeIf { it.isNotBlank() }
            ?: runCatching { VaporAccessibilityService.foregroundPackage() }.getOrNull()?.takeIf { it.isNotBlank() }
        if (fg == own) return
        val label = appLabel?.takeIf { it.isNotBlank() } ?: fg?.let { pkg ->
            runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrNull()
        } ?: _state.value.appLabel
        activate(fg, label, actionNote)
    }

    fun dismiss() {
        val wasActive = _state.value.active
        _state.value = ForegroundOverlayState()
        // 前台操作结束：无障碍订阅随之降回空闲省电档（若没有别的完整订阅持有者）。
        if (wasActive) VaporAccessibilityService.refreshPowerMode()
    }
}