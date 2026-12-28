// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 虚拟屏空壳屏 / 自动重启无效 的兜底逻辑：空壳判定、熔断阈值与提示文案。 */
class VirtualDisplayFallbackTest {
    /** 故障现场：虚拟屏只有一个窗口行（来自 getRootInActiveWindow 兜底），正文没有任何内容节点。 */
    private val shellTree = "窗口 #active type=APPLICATION pkg=com.tencent.mm active=true（来自 getRootInActiveWindow(displayId)）"

    private val normalTree = "窗口 #1 type=APPLICATION pkg=com.demo active=true\n「搜索」[点](500,100)\n「聊天应用」#tab[点](100,2200)"

    @Test
    fun shellTreeIsWindowHeaderWithoutContentNodes() {
        assertTrue(isEmptyShellTree(1, shellTree))
        // 占位说明行 / 主屏几何行都不算内容节点。
        assertTrue(
            isEmptyShellTree(
                1,
                "screen=1080x2400\n$shellTree\n（无法读取该窗口的根节点）\n（输入法窗口：键盘已弹出，按键节点已略）",
            ),
        )
        assertTrue(
            isEmptyShellTree(
                2,
                "$shellTree\n窗口 #2 type=APPLICATION pkg=com.tencent.mm active=false",
            ),
        )
        // 只要有一个真实节点就不是空壳。
        assertFalse(isEmptyShellTree(1, normalTree))
        assertFalse(isEmptyShellTree(1, "$shellTree\n  [滚](540,1200)"))
        // 没有窗口不叫空壳（那是 windowCount=0 的另一种空树）。
        assertFalse(isEmptyShellTree(0, shellTree))
        assertFalse(isEmptyShellTree(1, ""))
        assertFalse(isEmptyShellTree(1, "   "))
    }

    @Test
    fun bodyLinesSkipWindowPlaceholderAndScreenHeader() {
        val lines = treeBodyLines(
            "screen=1080x2400\n窗口 #1 pkg=com.demo\n（占位）\n「确定」(1,2)\n  \n「取消」(3,4)",
        )
        assertEquals(listOf("「确定」(1,2)", "「取消」(3,4)"), lines)
        assertTrue(treeBodyLines("").isEmpty())
    }

    @Test
    fun breakerTripsOnlyAfterLimit() {
        assertEquals(2, AUTO_RESTART_INEFFECTIVE_LIMIT)
        assertFalse(autoRestartBreakerTripped(0))
        assertFalse(autoRestartBreakerTripped(1))
        assertTrue(autoRestartBreakerTripped(2))
        assertTrue(autoRestartBreakerTripped(3))
    }

    @Test
    fun shellFallbackTellsModelToRestartOnceThenUseForeground() {
        val text = formatShellScreenFallback("com.tencent.mm", "vd-3")
        assertTrue(text.contains("空壳屏"))
        assertTrue(text.contains("display(action=\"restart\""))
        assertTrue(text.contains("vd-3"))
        assertTrue(text.contains("foreground(action=\"open_app\", package=\"com.tencent.mm\")"))
        assertTrue(text.contains("别再重启或盲点") || text.contains("别再重启"))
        // 重启后仍是空壳：不再劝模型再 restart 一次，直接走 foreground。
        val afterRestart = formatShellScreenFallback("com.tencent.mm", "vd-3", afterRestart = true)
        assertFalse(afterRestart.contains("display(action=\"restart\""))
        assertTrue(afterRestart.contains("foreground(action=\"open_app\", package=\"com.tencent.mm\")"))
    }

    @Test
    fun exhaustedNoticeStopsAutoRestartAndPointsToForeground() {
        val text = formatAutoRestartExhaustedNotice("com.tencent.mm", "vd-3", 2)
        assertTrue(text.contains("自动重启熔断"))
        assertTrue(text.contains("2 次"))
        assertTrue(text.contains("已停止重启"))
        assertTrue(text.contains("foreground(action=\"open_app\", package=\"com.tencent.mm\")"))
    }

    @Test
    fun shellOnlyNeedsRestartWhenNoValidFrame() {
        // 聊天应用现场：界面树空壳，但画面正常（视觉模型能看图操作）→ 不能自动重启。
        assertFalse(shellScreenNeedsRestart(treeIsShell = true, hasValidFrame = true))
        // 真的没渲染：空壳且探不到有效画面（黑帧/无帧）→ 才按异常自动重启。
        assertTrue(shellScreenNeedsRestart(treeIsShell = true, hasValidFrame = false))
        assertFalse(shellScreenNeedsRestart(treeIsShell = false, hasValidFrame = false))
        assertFalse(shellScreenNeedsRestart(treeIsShell = false, hasValidFrame = true))
    }

    @Test
    fun shellTreeRouteHintNamesTheReadPath() {
        // 兜底路线：树来自 getRootInActiveWindow（窗口列表没列出该屏）。
        assertTrue(shellTreeRouteHint(shellTree).contains("rootInActiveWindow 兜底"))
        // 窗口列表路线：窗口在，但 root 读不到。
        val rootNull = "窗口 #7 type=APPLICATION pkg=com.tencent.mm active=true bounds=(0,0,1080,2376)\n  （无法读取该窗口的根节点）"
        assertTrue(shellTreeRouteHint(rootNull).contains("root=null"))
        // 窗口列表路线：root 拿到了，但子树里没有可见/带字节点。
        val noNodes = "窗口 #7 type=APPLICATION pkg=com.tencent.mm active=true bounds=(0,0,1080,2376)"
        assertTrue(shellTreeRouteHint(noNodes).contains("无可见/带字节点"))
        // 线索只附加在文案里，不影响原有兜底指引。
        val text = formatShellScreenFallback("com.tencent.mm", "vd-3", afterRestart = true, routeHint = shellTreeRouteHint(shellTree))
        assertTrue(text.contains("线索：rootInActiveWindow 兜底"))
        assertTrue(text.contains("foreground(action=\"open_app\", package=\"com.tencent.mm\")"))
        assertFalse(text.contains("（线索：）"))
    }

    @Test
    fun shellScreenHealthCountsAsAbnormal() {
        val h = VirtualDisplayHealth(
            hostAlive = true,
            hasFrame = true,
            ageMs = 20_000L,
            accessibilityEnabled = true,
            accessibilityConnected = true,
            accessibilityWindowCount = 1,
            taskOnVirtual = true,
            shellScreen = true,
        )
        // 有帧信号（黑帧摘要也会让 hasFrame=true）不代表正常：空壳屏本身就是异常。
        assertFalse(h.frameMissing)
        assertTrue(h.shellScreen)
        assertTrue(h.abnormal)
    }

    @Test
    fun firstRenderWaitOnlyAppliesToEmptyOrShellTreeDuringStartupWindow() {
        // 刚建屏、窗口列表还没出来 / 只有窗口行：在宽限期内继续等渲染，别立刻判空壳。
        assertTrue(needsFirstRenderWait(windowCount = 0, treeText = "", sessionAgeMs = 500L))
        assertTrue(needsFirstRenderWait(windowCount = 1, treeText = shellTree, sessionAgeMs = 3_000L))
        // 页面已有内容节点，或已经过了首屏宽限期，就不再等。
        assertFalse(needsFirstRenderWait(windowCount = 1, treeText = normalTree, sessionAgeMs = 500L))
        assertFalse(needsFirstRenderWait(windowCount = 0, treeText = "", sessionAgeMs = FIRST_RENDER_WAIT_MS))
        assertFalse(needsFirstRenderWait(windowCount = 1, treeText = shellTree, sessionAgeMs = FIRST_RENDER_WAIT_MS + 1))
    }

    @Test
    fun shellTreeWithValidFrameNeverTellsModelToRestart() {
        // 空壳树 + 有效画面但取帧失败：不能再复用「空壳屏→restart/foreground」文案，否则会误拆正常会话。
        val vision = formatShellTreeWithFrameNotice("com.tencent.mm", "vd-3", routeHint = shellTreeRouteHint(shellTree), visionModel = true)
        assertTrue(vision.contains("画面正常"))
        assertFalse(vision.contains("display(action=\"restart\""))
        assertFalse(vision.contains("foreground(action="))
        assertTrue(vision.contains("screenshot"))
        assertTrue(vision.contains("未能附带画面"))

        val nonVision = formatShellTreeWithFrameNotice("com.tencent.mm", "vd-3", visionModel = false)
        assertTrue(nonVision.contains("画面正常"))
        assertFalse(nonVision.contains("display(action=\"restart\""))
        assertTrue(nonVision.contains("restart 无效"))
        assertTrue(nonVision.contains("foreground(action=\"open_app\", package=\"com.tencent.mm\")"))
        assertTrue(nonVision.contains("支持视觉的模型"))
    }
}