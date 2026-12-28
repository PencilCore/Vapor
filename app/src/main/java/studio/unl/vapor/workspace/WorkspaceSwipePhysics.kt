// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 吸附弹簧刚度：临界阻尼下整页落位约 0.3s，和 VaporMotion.DurationPage 同一档。 */
internal const val WorkspaceSettleStiffness = 600f
/** 松手初速度上限（屏/秒），极端甩动也不至于把页面甩飞。 */
internal const val WorkspaceMaxSettleVelocity = 9f

/**
 * 翻页松手后的落点（返回值 0 = 虚拟屏页，1 = 对话页，2 = 工作台页）：
 * - 甩动速度够快：按当前进度 [p] 朝甩动方向落到相邻的下一站——
 *   向左甩落到当前已越过的那一页（floor(p)+1），向右甩落回当前已越过的那一页（ceil(p)-1）；
 *   即使手指已经拖过两页之间的大半再从反方向回甩，也只会退回脚下这一页，不会一下跳回两页之外（旧实现按 settledPage±1 会跳过中间页）；
 * - 慢拖松手：就近吸附，离哪一页近就回哪一页（拖过一半才换页）。
 * [vx] 为手指横向速度（px/s，左负右正），[flingThreshold] 为触发甩动的速度阈值（px/s）。
 * [minPage] 为最左可停靠页：低版本 Android 没有虚拟屏时传 [VaporPage.CHAT]，落点不会落到虚拟屏页。
 */
internal fun vaporPagerTarget(
    p: Float,
    vx: Float,
    flingThreshold: Float,
    minPage: Int = VaporPage.VIRTUAL,
): Int {
    val lowest = minPage.coerceIn(VaporPage.VIRTUAL, VaporPage.CHAT)
    val clamped = p.coerceIn(lowest.toFloat(), VaporPage.WORKSPACE.toFloat())
    // 1e-4 的修正：刚好停在整页（p 为整数）时，甩动仍要落到相邻页而不是原地；
    // 同时压住浮点误差，避免 1.0000001 这类进度把落点算错一页。
    val next = when {
        // 向左甩 → 下一面页（进度增大）。
        vx <= -flingThreshold -> floor(clamped + PAGE_EPS).toInt() + 1
        // 向右甩 → 上一面页（进度减小）。
        vx >= flingThreshold -> ceil(clamped - PAGE_EPS).toInt() - 1
        else -> clamped.roundToInt()
    }
    return next.coerceIn(lowest, VaporPage.WORKSPACE)
}

/** 判整页边界用的极小容差（单位：页）。 */
private const val PAGE_EPS = 1e-4f

/**
 * 越界阻尼：把越界的拖拽距离 [excess] 平滑映射到 [0, limit)。
 * 刚越过边界时斜率接近 1（仍然跟手），越往外拉越沉，渐近上限而不是硬截断。
 */
internal fun workspaceRubberBand(excess: Float, limit: Float): Float =
    if (excess <= 0f || limit <= 0f) 0f else limit * excess / (excess + limit)

/**
 * 把松手时的进度速度（progress/秒，正 = 朝工作台）换算成带入吸附弹簧的初速度：
 * - 只保留朝目标方向的分量，反方向的残余速度不带入（松手时不会先往回顿一下）；
 * - 不超过临界阻尼「刚好不越过目标」的上限 sqrt(k)·|距离|，否则快速甩动会冲过整页边界再弹回来；
 * - 同时受 [WorkspaceMaxSettleVelocity] 封顶。
 * 返回值带符号（正 = 朝工作台），距离已小于吸附死区时返回 0。
 */
internal fun workspaceSettleVelocity(from: Float, target: Float, progressVelocity: Float): Float {
    val distance = target - from
    if (abs(distance) <= 0.0005f) return 0f
    val direction = if (distance > 0f) 1f else -1f
    val maxUseful = min(WorkspaceMaxSettleVelocity, sqrt(WorkspaceSettleStiffness) * abs(distance))
    val toward = (progressVelocity * direction).coerceIn(0f, maxUseful)
    return toward * direction
}