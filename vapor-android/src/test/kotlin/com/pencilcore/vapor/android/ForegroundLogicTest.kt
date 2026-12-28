// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundLogicTest {
    @Test fun normalizesCommonActionAliases() {
        assertEquals("open_app", ForegroundLogic.normalizeAction("foreground_open_app"))
        assertEquals("open_app", ForegroundLogic.normalizeAction("launch"))
        assertEquals("ui", ForegroundLogic.normalizeAction("read_screen"))
        assertEquals("click_text", ForegroundLogic.normalizeAction("click"))
        assertEquals("long_press", ForegroundLogic.normalizeAction("long-press"))
        assertEquals("swipe", ForegroundLogic.normalizeAction("drawer"))
        assertEquals("swipe", ForegroundLogic.normalizeAction("侧边栏"))
        assertEquals("clear", ForegroundLogic.normalizeAction("delete"))
        assertEquals("back", ForegroundLogic.normalizeAction("返回"))
        assertEquals("quick_settings", ForegroundLogic.normalizeAction("quickSettings"))
    }

    @Test fun labelsScreenStateForLockedAndOffScreens() {
        assertEquals("已熄屏", ForegroundLogic.screenStateLabel(interactive = false, keyguardLocked = true))
        assertEquals("锁屏界面（未解锁）", ForegroundLogic.screenStateLabel(interactive = true, keyguardLocked = true))
        assertEquals("已亮屏·已解锁", ForegroundLogic.screenStateLabel(interactive = true, keyguardLocked = false))
    }

    @Test fun detectsAllBlackFramesOnlyWhenEverySampleIsDark() {
        val black = IntArray(64) { 0xFF000000.toInt() }
        // 全黑帧（息屏/受保护界面截出来的图）要判成黑图，不能交给模型去读字。
        assertTrue(ForegroundLogic.isNearlyBlack(black))
        // 只要有一个非黑采样点（例如锁屏上的通知/时间）就不算全黑。
        val withOneLight = black.copyOf().also { it[7] = 0xFFFFFFFF.toInt() }
        assertFalse(ForegroundLogic.isNearlyBlack(withOneLight))
        assertFalse(ForegroundLogic.isNearlyBlack(IntArray(0)))
    }

    @Test fun recognizesOwnHelperWindowTitles() {
        // 浮层被临时隐藏后 root 读不到、pkg 变成 ?，只能靠窗口标题认出 Vapor 自己的「系统小帮手」。
        assertTrue(OverlayOcclusion.isHelperWindowTitle("系统小帮手"))
        assertTrue(OverlayOcclusion.isHelperWindowTitle("System Helper"))
        assertTrue(OverlayOcclusion.isHelperWindowTitle("  系统小帮手 "))
        assertFalse(OverlayOcclusion.isHelperWindowTitle("聊天应用"))
        assertFalse(OverlayOcclusion.isHelperWindowTitle(null))
        assertFalse(OverlayOcclusion.isHelperWindowTitle(""))
    }

    @Test fun keepsUnderlyingScreenSnapshotWhileHelperOverlayIsRegistered() {
        val noop: () -> Unit = {}
        val helper = OverlayOcclusion.Hider { noop }
        val other = OverlayOcclusion.Hider { noop }
        val tree = DisplayTreeDump(windowCount = 1, text = "窗口 #1 type=APPLICATION pkg=com.android.launcher")
        try {
            OverlayOcclusion.register(helper, "com.android.launcher", tree)
            assertEquals(tree, OverlayOcclusion.underlyingTreeSnapshot())
            // 别的浮层再注册（不带原屏幕信息）不能把快照清掉。
            OverlayOcclusion.register(other)
            assertEquals("com.android.launcher", OverlayOcclusion.underlyingPackage)
            assertEquals(tree, OverlayOcclusion.underlyingTreeSnapshot())
            // 注销别的浮层不影响快照。
            OverlayOcclusion.unregister(other)
            assertEquals(tree, OverlayOcclusion.underlyingTreeSnapshot())
            // 小帮手注销后快照与原应用一起清空。
            OverlayOcclusion.unregister(helper)
            assertFalse(OverlayOcclusion.isRegistered)
            assertNull(OverlayOcclusion.underlyingPackage)
            assertNull(OverlayOcclusion.underlyingTreeSnapshot())
        } finally {
            OverlayOcclusion.unregister(helper)
            OverlayOcclusion.unregister(other)
        }
    }

    @Test fun edgeSwipeStartsAtScreenEdge() {
        assertEquals("left", ForegroundLogic.normalizeEdge("左"))
        assertEquals("right", ForegroundLogic.normalizeEdge("R"))
        assertEquals("bottom", ForegroundLogic.normalizeEdge("down"))
        assertNull(ForegroundLogic.normalizeEdge("middle"))

        assertEquals(1f to 1200f, ForegroundLogic.edgeStart("left", null, null, 1080, 2400))
        assertEquals(1078f to 900f, ForegroundLogic.edgeStart("right", null, 900.0, 1080, 2400))
        assertEquals(540f to 1f, ForegroundLogic.edgeStart("top", null, null, 1080, 2400))
        assertEquals(300f to 2398f, ForegroundLogic.edgeStart("bottom", 300.0, null, 1080, 2400))
    }

    @Test fun detectsOwnAccessibilitySettingsPageAndStopDialog() {
        // LG Android 11 无障碍详情页：Vapor 屏幕读取 + 开关。
        val detail = "无障碍\nVapor 屏幕读取\n开启\n允许 Vapor 读取当前屏幕上的文字"
        assertTrue(ForegroundLogic.isOwnAccessibilitySettings("com.android.settingsaccessibility", detail))
        // 「停止 Vapor 屏幕读取?」确认框。
        assertTrue(ForegroundLogic.isOwnAccessibilitySettings("com.android.settingsaccessibility", "停止 Vapor 屏幕读取? 取消 确定"))
        // 英文界面兜底。
        assertTrue(ForegroundLogic.isOwnAccessibilitySettings("com.android.settings", "Accessibility\nVapor screen reading\nTurn on\nAllow Vapor"))
        // 普通设置页 / 其他应用的开关页不能误伤。
        assertFalse(ForegroundLogic.isOwnAccessibilitySettings("com.android.settings", "Wi-Fi\n已开启\n可用网络"))
        assertFalse(ForegroundLogic.isOwnAccessibilitySettings("com.example.qa", "Vapor 屏幕读取 开启"))
        assertFalse(ForegroundLogic.isOwnAccessibilitySettings(null, detail))
    }

    @Test fun foregroundTreeMismatchDetectsVaporOnTopOfTargetApp() {
        val own = "studio.unl.vapor"
        // 对得上 / 信息不足 → 不提示。
        assertNull(ForegroundLogic.foregroundTreeMismatchNote("com.tencent.mm", "com.tencent.mm", own))
        assertNull(ForegroundLogic.foregroundTreeMismatchNote(null, "com.tencent.mm", own))
        assertNull(ForegroundLogic.foregroundTreeMismatchNote("com.tencent.mm", "", own))
        // 典型现场：前台记录是聊天应用，界面树的活动窗口却是 Vapor 自己 → 明确说不能当聊天应用点，并给出 foreground 兜底。
        val note = ForegroundLogic.foregroundTreeMismatchNote("com.tencent.mm", own, own)!!
        assertTrue(note.contains("Vapor 自己"))
        assertTrue(note.contains("foreground(action=\"open_app\", package=\"com.tencent.mm\")"))
        assertTrue(note.contains("display 后台虚拟屏"))
        // 其它应用错位：提醒以界面树为准，别说成目标应用。
        val other = ForegroundLogic.foregroundTreeMismatchNote("com.tencent.mm", "com.android.launcher", own)!!
        assertTrue(other.contains("com.android.launcher"))
        assertTrue(other.contains("com.tencent.mm"))
    }

    @Test fun mapsGlobalKeyCodesOnly() {
        assertEquals("back", ForegroundLogic.globalActionForKeyCode(4))
        assertEquals("home", ForegroundLogic.globalActionForKeyCode(3))
        assertEquals("recents", ForegroundLogic.globalActionForKeyCode(187))
        assertNull(ForegroundLogic.globalActionForKeyCode(66))
    }
}