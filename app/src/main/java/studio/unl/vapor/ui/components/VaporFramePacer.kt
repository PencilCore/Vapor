// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

/**
 * Logo 动画帧节拍器：把每次 vsync 回调的真实时间累积起来，累计到目标帧间隔后才交出一个步进 dt。
 *
 * 旧写法是「拿单帧间隔和固定阈值硬比」：60Hz 屏上相邻两帧的间隔经常是 16.6ms 出头（略小于 16.67ms），
 * 一比就判为不够、把这一帧丢掉，实际只有 30fps 左右且节奏不匀（120Hz 屏同理会被隔帧跳过）。
 * 这里改为累积时间 + 2ms 容差，剩余时间不清零：
 * - maxFps <= 0：每帧都步进（跟随屏幕刷新率，60 / 90 / 120Hz 都能跑满）；
 * - maxFps > 0：按目标上限节流（省电档 30fps / 聊天页 Logo 60fps），不丢时间、动画速度不随帧率变慢。
 */
internal class VaporFramePacer(var maxFps: Int) {
    private var lastFrameNanos = 0L
    private var pendingNanos = 0L

    /** 喂入一帧的 vsync 时间戳（纳秒）；返回本步应推进的秒数，0 表示这一帧不步进。 */
    fun onFrame(nowNanos: Long): Float {
        if (lastFrameNanos == 0L) {
            lastFrameNanos = nowNanos
            return 0f
        }
        val elapsed = nowNanos - lastFrameNanos
        lastFrameNanos = nowNanos
        if (elapsed <= 0L) return 0f
        pendingNanos += elapsed
        val fps = maxFps
        if (fps > 0) {
            val minInterval = NANOS_PER_SECOND / fps
            if (pendingNanos + FRAME_TOLERANCE_NANOS < minInterval) return 0f
        }
        val dt = pendingNanos / NANOS_PER_SECOND.toFloat()
        pendingNanos = 0L
        return dt
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L
        /** 容忍 60Hz 屏单帧 16.6ms 级的临界抖动，避免把整帧吞掉。 */
        const val FRAME_TOLERANCE_NANOS = 2_000_000L
    }
}