// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 全应用通用的拟人化输入参数（纯逻辑，方便单测）。
 *
 * 只做单指操作的时序/轨迹变化：按压时长、滑动时长、落点微偏移、轨迹弧度和速度曲线。
 * 不制造多指假动作、不改设备/系统标识，也不依赖加速模式开关。
 */
object HumanizedInput {
    /** 普通点击的按压时长范围（毫秒）。 */
    const val SHORT_TAP_MIN_MS = 55L
    const val SHORT_TAP_MAX_MS = 125L

    /** 达到这个时长按长按处理，保持调用方传入值，不做缩短。 */
    const val LONG_PRESS_MIN_MS = 300L

    /** 点击/长按：普通点击随机 55–125ms；长按（>=300ms）保持原值。 */
    fun tapDurationMs(requestedMs: Long, random: Random = Random.Default): Long {
        if (requestedMs >= LONG_PRESS_MIN_MS) return requestedMs
        return random.nextLong(SHORT_TAP_MIN_MS, SHORT_TAP_MAX_MS + 1)
    }

    /**
     * 长按保持时长：以请求值为中心做 0%–8% 的下压抖动，下限 300ms，不拉长长按。
     * 多数长按落在 300–600ms；更长的保持（拖拽起手等）按比例小幅收窄，避免每次按住时长完全一致。
     */
    fun longPressHoldMs(requestedMs: Long, random: Random = Random.Default): Long {
        val base = requestedMs.coerceIn(LONG_PRESS_MIN_MS, 5_000L)
        if (base <= LONG_PRESS_MIN_MS) return base
        val factor = 0.92 + random.nextDouble() * 0.16
        return (base * factor).toLong().coerceIn(LONG_PRESS_MIN_MS, base)
    }

    /**
     * 滑动时长：以调用方给定值为中心做约 ±12% 的抖动。
     * 标准滑动（<=600ms）限制在 220–600ms；超过 600ms 的长滑只允许 0%–8% 的上浮，不缩短长滑。
     */
    fun swipeDurationMs(requestedMs: Long, random: Random = Random.Default): Long {
        val base = requestedMs.coerceAtLeast(220L)
        val factor = 0.88 + random.nextDouble() * 0.24
        val jittered = (base * factor).toLong()
        return if (base > 600L) {
            jittered.coerceIn(base, (base * 1.08).toLong().coerceAtLeast(base))
        } else {
            jittered.coerceIn(220L, 600L)
        }
    }

    data class Point(val x: Float, val y: Float)

    /**
     * 点击落点小幅随机偏移（默认最大 1px，圆内均匀取点），并夹在屏幕范围内。
     * 偏移很小，不改变点击目标语义。原 2.5px 偏移在密集控件/小图标上偶尔会落到相邻控件导致点不中，已收窄。
     */
    fun jitterPoint(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        maxRadiusPx: Float = 1.0f,
        random: Random = Random.Default,
    ): Point {
        if (width <= 0f || height <= 0f) return Point(x, y)
        val radius = maxRadiusPx.coerceAtLeast(0f) * sqrt(random.nextFloat().toDouble()).toFloat()
        val angle = random.nextFloat() * (Math.PI * 2.0).toFloat()
        val jx = (x + cos(angle) * radius).coerceIn(0f, width)
        val jy = (y + sin(angle) * radius).coerceIn(0f, height)
        return Point(jx, jy)
    }

    /**
     * 给无障碍 dispatchGesture 生成轻微弧线路径用的三次贝塞尔控制点：
     * 返回 [c1x, c1y, c2x, c2y]。端点保持调用方指定坐标不变；
     * 垂直方向偏移 1.5–6px（长度很短时按长度封顶），避免直线滑动过于规则。
     */
    fun curveControlPoints(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        random: Random = Random.Default,
    ): FloatArray {
        val dx = x2 - x1
        val dy = y2 - y1
        val length = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (length < 1f) return floatArrayOf(x1, y1, x2, y2)
        val nx = -dy / length
        val ny = dx / length
        val sign = if (random.nextBoolean()) 1f else -1f
        val amp = minOf(6f, maxOf(1.5f, length * 0.008f)) * (0.55f + random.nextFloat() * 0.75f) * sign
        val c1t = 0.30f + random.nextFloat() * 0.10f
        val c2t = 0.60f + random.nextFloat() * 0.10f
        val c1x = x1 + dx * c1t + nx * amp
        val c1y = y1 + dy * c1t + ny * amp
        val c2Scale = 0.35f + random.nextFloat() * 0.35f
        val c2x = x1 + dx * c2t + nx * amp * c2Scale
        val c2y = y1 + dy * c2t + ny * amp * c2Scale
        return floatArrayOf(c1x, c1y, c2x, c2y)
    }

    /**
     * 单指滑动的缓动曲线：起步稍慢 → 中段加速 → 末段减速。
     * [power] 在 1.35–1.85 之间随机时，每次滑动的速度曲线略有差异。
     */
    fun easeInOutPower(t: Float, power: Float): Float {
        val x = t.coerceIn(0f, 1f)
        val p = power.coerceIn(1.1f, 2.4f)
        return if (x < 0.5f) {
            0.5f * Math.pow(2.0 * x, p.toDouble()).toFloat()
        } else {
            1f - 0.5f * Math.pow(2.0 * (1.0 - x), p.toDouble()).toFloat()
        }
    }

    /** 每次滑动约 50% 概率拆成「快滑 + 快停」：匀加速冲刺 → 急停 → 终点停住再抬手。 */
    const val QUICK_STOP_SPLIT_PROBABILITY = 0.5f

    /** 滑动轨迹上的一个采样点：[timeFrac] 为距移动开始的归一化时间 [0,1]，[progress] 为沿起点→终点的归一化进度 [0,1]。 */
    data class SwipeSample(val timeFrac: Float, val progress: Float)

    /**
     * 一次滑动的运动规划。
     * - [quickStop] = true：快滑 + 快停。前段从静止匀加速（[accelerationPxPerMs2]），
     *   到快滑末速度 [peakVelocityPxPerMs]，再用极短时间匀减速急停（[decelerationPxPerMs2]，远大于加速度），
     *   最后在终点原地停顿 [stopDwellMs] 再抬手；
     * - [quickStop] = false：常规缓入缓出，加速度/减速度/停顿均为 0。
     */
    data class SwipeMotion(
        val quickStop: Boolean,
        val samples: List<SwipeSample>,
        val accelerationPxPerMs2: Float,
        val decelerationPxPerMs2: Float,
        val peakVelocityPxPerMs: Float,
        val fastPhaseMs: Float,
        val brakePhaseMs: Float,
        val stopDwellMs: Long,
    )

    /** 50% 概率掷出「快滑 + 快停」拆分。 */
    fun shouldSplitQuickStop(random: Random = Random.Default): Boolean =
        random.nextFloat() < QUICK_STOP_SPLIT_PROBABILITY

    /**
     * 规划一次滑动的采样轨迹（[durationMs] 是整段移动时间，停顿也含在内，不额外拉长动作耗时）。
     * [distancePx] 是起点到终点的直线距离，用来换算真实的加速度/减速度（px/ms²）。
     * 距离太短（<24px）时无从谈「快滑」，仍走常规缓动。
     */
    fun planSwipe(
        durationMs: Long,
        distancePx: Float,
        random: Random = Random.Default,
        quickStop: Boolean = shouldSplitQuickStop(random),
    ): SwipeMotion {
        val totalMs = durationMs.coerceAtLeast(40L).toFloat()
        val distance = distancePx.coerceAtLeast(0f)
        if (quickStop && distance >= 24f) {
            // 快停：到达终点前匀减速急停，再在终点原地停住 dwellMs 后才抬手。
            var dwellMs = (totalMs * (0.26f + random.nextFloat() * 0.12f)).toLong().coerceIn(55L, 140L)
            dwellMs = minOf(dwellMs, (totalMs * 0.45f).toLong()).coerceAtLeast(20L)
            // 快停段取移动时长的 8%–14%：减速度 b = a / r，远大于加速度 a → 急停。
            val r = 0.08f + random.nextFloat() * 0.06f
            val moveMs = (totalMs - dwellMs).coerceAtLeast(24f)
            val fastMs = moveMs / (1f + r)
            val brakeMs = (moveMs - fastMs).coerceAtLeast(1f)
            // 运动学推导（从静止匀加速到 v_peak，再以匀减速在 brakeMs 内刹停）：
            //   D1 = ½·a·t1²，v_peak = a·t1，D2 = ½·v_peak·t2，t2 = r·t1
            //   D = D1 + D2 = ½·a·t1²·(1+r) → a = 2D / (t1²·(1+r))
            val acceleration = 2f * distance / (fastMs * fastMs * (1f + r))
            val peakVelocity = acceleration * fastMs
            val deceleration = peakVelocity / brakeMs
            val samples = ArrayList<SwipeSample>(24)
            // 快滑（匀加速）：s(t) = ½·a·t² → progress = (t/t1)² / (1+r)
            val accelSteps = (fastMs / 8f).toInt().coerceIn(4, 80)
            for (i in 1..accelSteps) {
                val u = i.toFloat() / accelSteps
                val t = u * fastMs
                samples.add(SwipeSample((t / totalMs).coerceIn(0f, 1f), (u * u / (1f + r)).coerceAtMost(1f)))
            }
            // 快停（匀减速到 0）：剩余进度 = (r/(1+r))·(1−u)² → progress = 1 − (r/(1+r))·(1−u)²
            val brakeSteps = (brakeMs / 4f).toInt().coerceIn(2, 6)
            for (i in 1..brakeSteps) {
                val u = i.toFloat() / brakeSteps
                val t = fastMs + u * brakeMs
                val progress = 1f - (r / (1f + r)) * (1f - u) * (1f - u)
                samples.add(SwipeSample((t / totalMs).coerceIn(0f, 1f), progress.coerceAtMost(1f)))
            }
            // 停住：终点位置零位移采样；抬手前留出足够长的静止窗口，滑动停止判定看到的末速度≈0，不再惯性抛飞。
            val dwellSteps = (dwellMs / 18f).toInt().coerceIn(2, 6)
            for (i in 1..dwellSteps) {
                val t = fastMs + brakeMs + dwellMs * i / dwellSteps
                samples.add(SwipeSample((t / totalMs).coerceIn(0f, 1f), 1f))
            }
            samples[samples.size - 1] = SwipeSample(1f, 1f)
            return SwipeMotion(
                quickStop = true,
                samples = samples,
                accelerationPxPerMs2 = acceleration,
                decelerationPxPerMs2 = deceleration,
                peakVelocityPxPerMs = peakVelocity,
                fastPhaseMs = fastMs,
                brakePhaseMs = brakeMs,
                stopDwellMs = dwellMs,
            )
        }
        // 常规：随机步进权重 + 缓入缓出幂函数（起步慢 → 中段加速 → 末段减速）。
        val steps = (durationMs.coerceAtLeast(40L) / 9L).coerceIn(5L, 160L).toInt()
        val weights = FloatArray(steps) { 0.72f + random.nextFloat() * 0.56f }
        val totalWeight = weights.sum().coerceAtLeast(0.001f)
        val easePower = 1.35f + random.nextFloat() * 0.50f
        val samples = ArrayList<SwipeSample>(steps)
        var acc = 0f
        for (i in 0 until steps) {
            acc += weights[i]
            val t = (acc / totalWeight).coerceAtMost(1f)
            samples.add(SwipeSample(t, easeInOutPower(t, easePower)))
        }
        samples[steps - 1] = SwipeSample(1f, 1f)
        return SwipeMotion(
            quickStop = false,
            samples = samples,
            accelerationPxPerMs2 = 0f,
            decelerationPxPerMs2 = 0f,
            peakVelocityPxPerMs = 0f,
            fastPhaseMs = 0f,
            brakePhaseMs = 0f,
            stopDwellMs = 0L,
        )
    }
}