// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * 真实主屏前台手势的视觉反馈事件（归一化屏幕坐标 0..1）：
 * 点按水波、长按蓄力环、滑动流光尾迹，由 app 层全屏透明悬浮层像虚拟屏画布一样绘制出来，
 * 让用户能看到 Agent 到底点了哪里、滑了哪里。
 */
data class ForegroundTouchEffect(
    val sequence: Long,
    val swipe: Boolean,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val longPress: Boolean,
    val durationMs: Int,
    val emittedAt: Long = SystemClock.uptimeMillis(),
)

object ForegroundTouchEffectBus {
    private val _effects = MutableSharedFlow<ForegroundTouchEffect>(extraBufferCapacity = 32)
    val effects = _effects.asSharedFlow()
    private val effectSeq = AtomicLong(0L)

    fun emit(
        swipe: Boolean,
        startX: Float,
        startY: Float,
        endX: Float = startX,
        endY: Float = startY,
        longPress: Boolean = false,
        durationMs: Int = 0,
    ) {
        _effects.tryEmit(
            ForegroundTouchEffect(
                sequence = effectSeq.incrementAndGet(),
                swipe = swipe,
                startX = startX.coerceIn(0f, 1f),
                startY = startY.coerceIn(0f, 1f),
                endX = endX.coerceIn(0f, 1f),
                endY = endY.coerceIn(0f, 1f),
                longPress = longPress,
                durationMs = durationMs.coerceAtLeast(0),
                emittedAt = SystemClock.uptimeMillis(),
            ),
        )
    }
}