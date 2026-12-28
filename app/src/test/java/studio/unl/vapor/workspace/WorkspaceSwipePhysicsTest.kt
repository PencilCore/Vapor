// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceSwipePhysicsTest {

    @Test
    fun fastFlingWinsEvenWhenDraggedOnlyALittle() {
        // 1080px 屏上 450dp/s ≈ 1350px/s：停对话页时向左轻甩一下就该翻到工作台，哪怕只拖了 8%。
        assertEquals(2, vaporPagerTarget(p = 1.08f, vx = -2000f, flingThreshold = 1350f))
        // 停对话页时向右轻甩 → 回主界面。
        assertEquals(0, vaporPagerTarget(p = 0.92f, vx = 2000f, flingThreshold = 1350f))
        // 停主界面时向左甩 → 进对话页；继续向左甩到头就停住。
        assertEquals(1, vaporPagerTarget(p = 0.08f, vx = -2000f, flingThreshold = 1350f))
        assertEquals(2, vaporPagerTarget(p = 1.95f, vx = -2000f, flingThreshold = 1350f))
        // 停工作台页时向右甩 → 回对话页。
        assertEquals(1, vaporPagerTarget(p = 1.92f, vx = 2000f, flingThreshold = 1350f))
        // 停主界面时向右甩（边界）：留在主界面。
        assertEquals(0, vaporPagerTarget(p = 0.05f, vx = 2000f, flingThreshold = 1350f))
    }

    @Test
    fun flingMidDragSnapsToAdjacentPageInsteadOfJumpingTwoPages() {
        // 从对话页向左拖过一半（已接近工作台）又往回轻甩：只退回脚下的对话页，不会一路跳回虚拟屏页。
        assertEquals(1, vaporPagerTarget(p = 1.6f, vx = 2000f, flingThreshold = 1350f))
        assertEquals(1, vaporPagerTarget(p = 1.9f, vx = 2000f, flingThreshold = 1350f))
        // 从对话页向右拖过一半（已接近虚拟屏页）又往回轻甩：只回到对话页，不会跳到更右的工作台。
        assertEquals(1, vaporPagerTarget(p = 0.4f, vx = -2000f, flingThreshold = 1350f))
        assertEquals(1, vaporPagerTarget(p = 0.1f, vx = -2000f, flingThreshold = 1350f))
        // 正常方向甩动照旧翻到相邻页。
        assertEquals(2, vaporPagerTarget(p = 1.4f, vx = -2000f, flingThreshold = 1350f))
        assertEquals(0, vaporPagerTarget(p = 0.6f, vx = 2000f, flingThreshold = 1350f))
    }

    @Test
    fun flingFromExactPageBoundaryStillMovesOnePage() {
        // 刚好停在整页上甩动（浮点进度为整数）仍应翻到相邻页，而不是原地不动。
        assertEquals(2, vaporPagerTarget(p = 1f, vx = -1350f, flingThreshold = 1350f))
        assertEquals(0, vaporPagerTarget(p = 1f, vx = 1350f, flingThreshold = 1350f))
        assertEquals(1, vaporPagerTarget(p = 2f, vx = 1350f, flingThreshold = 1350f))
        assertEquals(2, vaporPagerTarget(p = 2f, vx = -1350f, flingThreshold = 1350f))
        // 低版本没有虚拟屏页时，minPage=1 兜住边界。
        assertEquals(1, vaporPagerTarget(p = 1f, vx = 1350f, flingThreshold = 1350f, minPage = 1))
        assertEquals(2, vaporPagerTarget(p = 1f, vx = -1350f, flingThreshold = 1350f, minPage = 1))
    }

    @Test
    fun slowReleaseSnapsByHalfwayPosition() {
        // 慢拖只看位置：就近吸附，拖过一半才换页。
        assertEquals(0, vaporPagerTarget(p = 0.49f, vx = 0f, flingThreshold = 1350f))
        assertEquals(1, vaporPagerTarget(p = 0.5f, vx = 0f, flingThreshold = 1350f))
        assertEquals(1, vaporPagerTarget(p = 1.49f, vx = 0f, flingThreshold = 1350f))
        assertEquals(2, vaporPagerTarget(p = 1.5f, vx = 0f, flingThreshold = 1350f))
        // 速度没到阈值时方向不影响结果。
        assertEquals(2, vaporPagerTarget(p = 1.8f, vx = 300f, flingThreshold = 1350f))
        assertEquals(0, vaporPagerTarget(p = 0.2f, vx = -300f, flingThreshold = 1350f))
        // 一次拖过两页也可以直接就近落到主界面或工作台。
        assertEquals(0, vaporPagerTarget(p = 0.2f, vx = 0f, flingThreshold = 1350f))
        assertEquals(2, vaporPagerTarget(p = 1.8f, vx = 0f, flingThreshold = 1350f))
    }

    @Test
    fun velocityExactlyAtThresholdCountsAsFling() {
        assertEquals(2, vaporPagerTarget(p = 1.02f, vx = -1350f, flingThreshold = 1350f))
        assertEquals(0, vaporPagerTarget(p = 0.98f, vx = 1350f, flingThreshold = 1350f))
    }

    @Test
    fun rubberBandStartsLinearAndSaturatesBelowLimit() {
        val limit = 48f // 16dp @ 3x
        assertEquals(0f, workspaceRubberBand(0f, limit), 0f)
        assertEquals(0f, workspaceRubberBand(-5f, limit), 0f)
        assertEquals(0f, workspaceRubberBand(10f, 0f), 0f)
        // 刚越过边界时接近 1:1 跟手。
        assertEquals(0.1f, workspaceRubberBand(0.1f, limit), 0.001f)
        // 越拉越沉，单调递增且永远到不了上限（不硬截断）。
        val a = workspaceRubberBand(10f, limit)
        val b = workspaceRubberBand(40f, limit)
        val c = workspaceRubberBand(10_000f, limit)
        assertTrue(a < b && b < c && c < limit)
        assertTrue(c > limit - 1f)
    }

    @Test
    fun settleVelocityOnlyKeepsComponentTowardTarget() {
        // 目标在下一页（1）：手指还在朝反方向（进度速度 < 0）时不带入反向速度。
        assertEquals(0f, workspaceSettleVelocity(from = 0.3f, target = 1f, progressVelocity = -2f), 0f)
        // 朝目标的正常速度原样带入。
        assertEquals(4f, workspaceSettleVelocity(from = 0.3f, target = 1f, progressVelocity = 4f), 0.0001f)
        // 回上一页（0）：负速度原样带入。
        assertEquals(-3f, workspaceSettleVelocity(from = 0.6f, target = 0f, progressVelocity = -3f), 0.0001f)
    }

    @Test
    fun settleVelocityIsCappedSoCriticalSpringNeverOvershoots() {
        // 离目标很近时，速度再大也只给到 sqrt(k)·距离，保证临界阻尼一路减速不冲过整页边界。
        val d = 0.1f
        val expected = sqrt(WorkspaceSettleStiffness) * d
        assertEquals(expected, workspaceSettleVelocity(from = 0.9f, target = 1f, progressVelocity = 50f), 0.0001f)
        // 离得远时受全局速度上限封顶。
        assertEquals(
            WorkspaceMaxSettleVelocity,
            workspaceSettleVelocity(from = 0f, target = 1f, progressVelocity = 99f),
            0.0001f,
        )
        // 已在吸附死区内直接归零。
        assertEquals(0f, workspaceSettleVelocity(from = 0.9999f, target = 1f, progressVelocity = 0.5f), 0f)
    }
}