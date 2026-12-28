// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

private const val BLINK_CLOSE_FRACTION = 0.30f

private fun smooth01(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/**
 * 一次眨眼的时间包络（[envelope] 输入归一化进度 0..1，输出闭合量 0..1）。
 * 眼睛在绘制时只沿眼球自身局部 y 轴（竖直方向）压到 20%，不做整体等比缩放。
 */
internal enum class BlinkStyle(
    /** 本次眨眼的时长（秒）。 */
    val durationSeconds: Float,
) {
    /** 单次随机眨眼（以及戳一下）：0.30s，对称缓闭缓睁。 */
    Smooth(0.30f) {
        override fun envelope(x: Float): Float = sin(PI.toFloat() * x.coerceIn(0f, 1f))
    },

    /** 连眨两次的第一下：0.16s 快眨，干净利落。 */
    Fast(0.16f) {
        override fun envelope(x: Float): Float = sin(PI.toFloat() * x.coerceIn(0f, 1f))
    },

    /** 连眨两次的第二下：0.52s，前 30% 闭眼、后 70% 慢慢睁开并缓出收尾。 */
    SlowEaseOut(0.52f) {
        override fun envelope(x: Float): Float {
            val t = x.coerceIn(0f, 1f)
            return if (t < BLINK_CLOSE_FRACTION) {
                smooth01(t / BLINK_CLOSE_FRACTION)
            } else {
                val u = (t - BLINK_CLOSE_FRACTION) / (1f - BLINK_CLOSE_FRACTION)
                1f - smooth01(u)
            }
        }
    };

    abstract fun envelope(x: Float): Float
}

/**
 * Vapor Logo 的随机眨眼节拍：每 6–15 秒随机触发一次，不改动云朵大小；
 * 单次为慢眨一下（[BlinkStyle.Smooth]），有一定概率连眨两下——第一下快（[BlinkStyle.Fast]），
 * 隔约 0.42 秒第二下缓出（[BlinkStyle.SlowEaseOut]）；每次眨眼都带轻微歪头。
 *
 * 纯计时逻辑（不读写快照状态），由 [VaporLogoMotion.step] 每帧推进；随机源可注入，方便单测。
 */
internal class VaporBouncyBlinkScheduler(
    private val random: () -> Float = { Random.nextFloat() },
) {
    private var nextEventIn = 0f
    private var pendingSecondIn = -1f
    private var started = false

    /** 重新开始计时：随机下一个 6–15s 的间隔，并取消尚未发生的连眨第二下。 */
    fun reset() {
        started = true
        nextEventIn = randomInterval()
        pendingSecondIn = -1f
    }

    /**
     * 推进 [dt] 秒；返回本帧应播放的眨眼样式列表（通常是空列表；触发的那一帧有 1 项，极端大 dt 下可能更多）。
     */
    fun advance(dt: Float): List<BlinkStyle> {
        if (!started) reset()
        if (dt <= 0f) return emptyList()
        var pulses: MutableList<BlinkStyle>? = null
        fun emit(style: BlinkStyle) {
            val list = pulses ?: ArrayList<BlinkStyle>(2).also { pulses = it }
            list.add(style)
        }
        if (pendingSecondIn >= 0f) {
            pendingSecondIn -= dt
            if (pendingSecondIn <= 0f) {
                pendingSecondIn = -1f
                emit(BlinkStyle.SlowEaseOut)
            }
        }
        nextEventIn -= dt
        while (nextEventIn <= 0f) {
            nextEventIn += randomInterval()
            if (pendingSecondIn < 0f && random() < DOUBLE_CHANCE) {
                pendingSecondIn = DOUBLE_GAP_SECONDS
                emit(BlinkStyle.Fast)
            } else {
                emit(BlinkStyle.Smooth)
            }
        }
        return pulses ?: emptyList()
    }

    private fun randomInterval(): Float {
        val r = random().coerceIn(0f, 1f)
        return MIN_INTERVAL_SECONDS + (MAX_INTERVAL_SECONDS - MIN_INTERVAL_SECONDS) * r
    }

    internal companion object {
        const val MIN_INTERVAL_SECONDS = 6f
        const val MAX_INTERVAL_SECONDS = 15f

        /** 连眨两下的概率。 */
        const val DOUBLE_CHANCE = 0.4f

        /** 连眨两下之间的间隔（秒）：第一下约 0.16s，留一点停顿再眨第二下，避免糊成一下。 */
        const val DOUBLE_GAP_SECONDS = 0.42f
    }
}