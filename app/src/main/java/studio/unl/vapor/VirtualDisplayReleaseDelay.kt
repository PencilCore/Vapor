// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 虚拟屏「任务结束后延迟释放」的档位表与滑条映射。
 *
 * 档位（秒，由小到大）：
 * - 0–5 分钟：每 5 秒一档（0、5、10 … 300）；
 * - 5 分钟之后：按倍数上增（10 分钟、20 分钟、40 分钟），最高封顶到 1 小时；
 * - 末档 [NEVER]（-1）：不释放。
 *
 * 滑条不按秒数线性排布：前 70% 的行程留给 0–5 分钟的细调段，后 30% 均分给 5 分钟以上的高档位，
 * 否则 10 分钟 … 1 小时与「不释放」会全挤在最右端的几像素里，拖不准。
 */
internal object VirtualDisplayReleaseDelay {
    /** 不释放：任务结束后不自动交回，也不自动释放虚拟屏。 */
    const val NEVER = -1

    /** 细调段的步进秒数（5 秒一档）。 */
    const val FINE_STEP_SEC = 5

    /** 细调段的上限秒数（5 分钟）。 */
    const val FINE_MAX_SEC = 300

    /** 最大有限延迟秒数（1 小时）。 */
    const val MAX_SEC = 3600

    /** 细调段占滑条行程的比例。 */
    private const val FINE_PORTION = 0.7f

    /** 细调段的档位数（0 … 细调上限，含两端）。 */
    private const val FINE_STOP_COUNT = FINE_MAX_SEC / FINE_STEP_SEC + 1

    /** 全部档位（秒），由小到大，末档为 [NEVER]。 */
    val stops: List<Int> = buildList {
        var sec = 0
        while (sec <= FINE_MAX_SEC) {
            add(sec)
            sec += FINE_STEP_SEC
        }
        var coarse = FINE_MAX_SEC * 2
        while (coarse < MAX_SEC) {
            add(coarse)
            coarse *= 2
        }
        add(MAX_SEC)
        add(NEVER)
    }

    /** 5 分钟以上的高档位数（10 分钟、20 分钟、40 分钟、1 小时、不释放）。 */
    private val coarseCount: Int = stops.size - FINE_STOP_COUNT

    /** 把任意秒数吸附到合法档位：负数一律按 [NEVER]（不释放）处理，其余取最近的档位（等距时取较小档）。 */
    fun normalize(seconds: Int): Int {
        if (seconds < 0) return NEVER
        var best = 0
        var bestDistance = Int.MAX_VALUE
        for (stop in stops) {
            if (stop == NEVER) continue
            val distance = abs(stop - seconds)
            if (distance < bestDistance) {
                best = stop
                bestDistance = distance
            }
        }
        return best
    }

    /** 秒数在档位表里的下标。 */
    fun indexOf(seconds: Int): Int = stops.indexOf(normalize(seconds))

    /** 滑条位置（0..1）对应的档位下标：前段是 0–5 分钟细调，后段均分给高档位。 */
    fun indexAt(position: Float): Int {
        val p = position.coerceIn(0f, 1f)
        val fineLast = FINE_STOP_COUNT - 1
        if (p <= FINE_PORTION) {
            return (p / FINE_PORTION * fineLast).roundToInt().coerceIn(0, fineLast)
        }
        val t = (p - FINE_PORTION) / (1f - FINE_PORTION)
        // 后段 5 档均分；t 很小时也至少落到第一档（10 分钟）。
        val coarseIndex = (t * coarseCount).roundToInt().coerceIn(1, coarseCount)
        return fineLast + coarseIndex
    }

    /** 档位下标 → 滑条位置（0..1）。 */
    fun positionOfIndex(index: Int): Float {
        val clamped = index.coerceIn(0, stops.lastIndex)
        val fineLast = FINE_STOP_COUNT - 1
        if (clamped <= fineLast) return clamped / fineLast.toFloat() * FINE_PORTION
        val coarseIndex = clamped - fineLast
        return FINE_PORTION + (1f - FINE_PORTION) * (coarseIndex / coarseCount.toFloat())
    }

    /** 秒数 → 滑条位置（0..1）。 */
    fun positionOf(seconds: Int): Float = positionOfIndex(indexOf(seconds))

    /** 滑条位置（0..1）→ 秒数档位。 */
    fun secondsAt(position: Float): Int = stops[indexAt(position)]
}