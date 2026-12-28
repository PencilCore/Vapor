// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.os.SystemClock
import kotlinx.coroutines.delay

/**
 * 真实主屏上的「用户是否正在操作」监测：
 * 无障碍服务通过系统的 TYPE_TOUCH_INTERACTION_START / END 事件（只观察、不拦截触摸）写入状态；
 * 前台操作在真正注入点击 / 滑动 / 输入之前调用 [awaitIdle]：用户手指还在屏幕上操作时先等着，不抢着点。
 */
object UserInteractionMonitor {
    @Volatile
    private var touching = false

    @Volatile
    private var lastTouchAt = 0L

    fun onTouchDown(at: Long = SystemClock.uptimeMillis()) {
        touching = true
        lastTouchAt = at
    }

    fun onTouchMove(at: Long = SystemClock.uptimeMillis()) {
        // 移动事件必然意味着有手指在屏幕上：即便错过了 DOWN（例如刚好落在那段很短的自注入手势屏蔽窗口里），
        // 这里也能把「用户正在操作」补回来。
        touching = true
        lastTouchAt = at
    }

    fun onTouchUp(at: Long = SystemClock.uptimeMillis()) {
        touching = false
        lastTouchAt = at
    }

    fun reset() {
        touching = false
        lastTouchAt = 0L
    }

    val isTouching: Boolean get() = touching

    /**
     * 挂起等待用户停止触摸并保持静默 [quietMs] 毫秒；超过 [timeoutMs] 兜底放行，避免任务被永久卡住。
     */
    suspend fun awaitIdle(quietMs: Long = 420L, timeoutMs: Long = 8_000L) {
        val last = lastTouchAt
        if (!touching && (last == 0L || SystemClock.uptimeMillis() - last >= quietMs)) return
        val start = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - start < timeoutMs) {
            val now = SystemClock.uptimeMillis()
            if (!touching && now - lastTouchAt >= quietMs) return
            delay(50L)
        }
    }
}