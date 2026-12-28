// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 掉线检测纯逻辑：任务消失（taskGone）与确认掉线（appOffline）的判定边界。 */
class VirtualDisplayHealthTest {
    private fun health(
        hostAlive: Boolean = true,
        hasFrame: Boolean = true,
        ageMs: Long = 20_000L,
        windowCount: Int? = 2,
        onVirtual: Boolean? = true,
        onMain: Boolean? = false,
        mainForeground: Boolean? = false,
        appOffline: Boolean = false,
    ) = VirtualDisplayHealth(
        hostAlive = hostAlive,
        hasFrame = hasFrame,
        ageMs = ageMs,
        accessibilityEnabled = true,
        accessibilityConnected = true,
        accessibilityWindowCount = windowCount,
        taskOnVirtual = onVirtual,
        taskOnMain = onMain,
        taskMainForeground = mainForeground,
        appOffline = appOffline,
    )

    @Test
    fun `healthy screen is normal`() {
        val h = health()
        assertFalse(h.taskGone)
        assertFalse(h.appOffline)
        assertFalse(h.abnormal)
    }

    @Test
    fun `task missing on virtual and not on main foreground is taskGone candidate not yet abnormal`() {
        val h = health(onVirtual = false, onMain = false, mainForeground = false, windowCount = 0)
        assertTrue(h.taskGone)
        assertFalse(h.movedToMain)
        // 候选阶段（未持续确认）不升级为异常，避免冷启动/短暂切换误报。
        assertFalse(h.abnormal)
    }

    @Test
    fun `confirmed offline is abnormal and counted as taskGone`() {
        val h = health(onVirtual = false, windowCount = 0, appOffline = true)
        assertTrue(h.taskGone)
        assertTrue(h.appOffline)
        assertTrue(h.abnormal)
    }

    @Test
    fun `moved to main foreground is not offline`() {
        val h = health(onVirtual = false, onMain = true, mainForeground = true)
        assertTrue(h.movedToMain)
        assertFalse(h.taskGone)
        assertTrue(h.abnormal)
    }

    @Test
    fun `task moved to main background counts as gone but not moved`() {
        val h = health(onVirtual = false, onMain = true, mainForeground = false)
        assertTrue(h.taskGone)
        assertFalse(h.movedToMain)
    }

    @Test
    fun `host dead is abnormal and never reported as taskGone`() {
        val h = health(hostAlive = false, onVirtual = null, onMain = null, mainForeground = null)
        assertTrue(h.abnormal)
        assertFalse(h.taskGone)
        assertFalse(h.appOffline)
    }

    @Test
    fun `no frame within grace window is frameMissing`() {
        val h = health(hasFrame = false, ageMs = VirtualDisplayHealth.NO_FRAME_GRACE_MS + 1)
        assertTrue(h.frameMissing)
        assertTrue(h.abnormal)
    }

    @Test
    fun `frame reset restarts the frame-missing grace window`() {
        // 会话已经开了很久（ageMs 很大），但刚切完横竖屏（frameAgeMs 很小）：新尺寸还没出帧不算掉线。
        val h = VirtualDisplayHealth(
            hostAlive = true,
            hasFrame = false,
            ageMs = 60_000L,
            frameAgeMs = 1_000L,
            accessibilityEnabled = true,
            accessibilityConnected = true,
            accessibilityWindowCount = 2,
            taskOnVirtual = true,
            taskOnMain = false,
            taskMainForeground = false,
            appOffline = false,
        )
        assertFalse(h.frameMissing)
        assertFalse(h.abnormal)
    }

    @Test
    fun `window list empty with valid frame is not accessibility blind`() {
        // 免 root/非可信降级虚拟屏上读屏窗口列表恒为空，但画面正常 → 不能判失明反复自动重启。
        val h = health(windowCount = 0, hasFrame = true, ageMs = 30_000L)
        assertFalse(h.accessibilityBlind)
        assertFalse(h.abnormal)
    }

    @Test
    fun `window list empty without any valid frame is accessibility blind`() {
        val h = health(windowCount = 0, hasFrame = false, ageMs = 30_000L)
        assertTrue(h.accessibilityBlind)
        assertTrue(h.abnormal)
    }
}