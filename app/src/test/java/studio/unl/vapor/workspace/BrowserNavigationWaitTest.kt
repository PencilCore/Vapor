// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 点击 / 输入后判断「是否真的开始了新的导航」的回归测试：
 * 会话日志里出现过对 contenteditable 输入框的点击并不跳转、却每次都等满 16 秒加载超时——
 * 原因是 loading 残留被误当成新导航开始。这里锁定判定边界。
 */
class BrowserNavigationWaitTest {
    @Test
    fun idleClickHasNoNavigationStart() {
        // 动作前后都空闲、代次未变、wait 未完成：1300ms 窗口内判为没有开始新导航。
        assertFalse(navigationWaitStarted(genBefore = 4, genNow = 4, wasLoading = false, loadingNow = false, waiterCompleted = false))
    }

    @Test
    fun staleLoadingIsNotTreatedAsNavigationStart() {
        // 动作前 loading 就亮着（旧加载残留），代次未变：不能当成新导航开始，否则会白等满 16 秒。
        assertFalse(navigationWaitStarted(genBefore = 4, genNow = 4, wasLoading = true, loadingNow = true, waiterCompleted = false))
        assertFalse(navigationWaitOutcome(genBefore = 4, genNow = 4, loadingNow = true, finished = false))
    }

    @Test
    fun freshLoadStartIsNavigation() {
        // 动作前空闲、动作后进入加载：新导航开始，加载完成后算已跳转。
        assertTrue(navigationWaitStarted(genBefore = 4, genNow = 5, wasLoading = false, loadingNow = true, waiterCompleted = false))
        assertTrue(navigationWaitOutcome(genBefore = 4, genNow = 5, loadingNow = false, finished = true))
    }

    @Test
    fun loadStartAloneIsNotEnoughWhenFinishTimesOut() {
        // 开始了新文档加载但 16 秒内没有 onPageFinished：按未跳转处理，调用方会读当前页面。
        assertTrue(navigationWaitStarted(genBefore = 4, genNow = 5, wasLoading = false, loadingNow = true, waiterCompleted = false))
        assertFalse(navigationWaitOutcome(genBefore = 4, genNow = 5, loadingNow = true, finished = false))
    }

    @Test
    fun spaRouteChangeCountsWithoutWaitingForLoad() {
        // SPA 路由切换只换代次、不进入加载，也不会触发 onPageFinished：立即判为已跳转。
        assertTrue(navigationWaitStarted(genBefore = 4, genNow = 5, wasLoading = false, loadingNow = false, waiterCompleted = false))
        assertTrue(navigationWaitOutcome(genBefore = 4, genNow = 5, loadingNow = false, finished = false))
        assertTrue(navigationWaitOutcome(genBefore = 4, genNow = 5, loadingNow = false, finished = true))
    }

    @Test
    fun oldLoadFinishingDuringWaitIsNotNavigation() {
        // 动作前就在进行的旧加载恰好收尾（wait 完成），但文档代次没变：不算这次动作触发了跳转。
        assertTrue(navigationWaitStarted(genBefore = 4, genNow = 4, wasLoading = true, loadingNow = false, waiterCompleted = true))
        assertFalse(navigationWaitOutcome(genBefore = 4, genNow = 4, loadingNow = false, finished = true))
    }

    @Test
    fun navigationFinishedBeforeWaitBeginsStillCounts() {
        // 跳转很快完成（onPageStarted + onPageFinished 都发生在进入等待之前）：代次已变且 loading 已落回。
        assertTrue(navigationWaitStarted(genBefore = 4, genNow = 5, wasLoading = false, loadingNow = false, waiterCompleted = true))
        assertTrue(navigationWaitOutcome(genBefore = 4, genNow = 5, loadingNow = false, finished = true))
    }
}