// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackRoutingTest {
    @Test fun backWithoutVirtualDisplayAlwaysGoesToMainScreen() {
        assertEquals(BackTarget.MAIN_SCREEN, BackRouting.resolve(hasVirtualDisplay = false, mainForegroundIsSelf = false, lastInteractionOnDisplay = false))
        assertEquals(BackTarget.MAIN_SCREEN, BackRouting.resolve(hasVirtualDisplay = false, mainForegroundIsSelf = true, lastInteractionOnDisplay = true))
    }

    @Test fun backGoesToVirtualDisplayWhenMainForegroundIsVaporItself() {
        // 主屏前台是 Vapor 自己时，返回给主屏只会把 Vapor 自己返回掉 —— 交给虚拟屏。
        assertEquals(BackTarget.VIRTUAL_DISPLAY, BackRouting.resolve(hasVirtualDisplay = true, mainForegroundIsSelf = true, lastInteractionOnDisplay = false))
        assertEquals(BackTarget.VIRTUAL_DISPLAY, BackRouting.resolve(hasVirtualDisplay = true, mainForegroundIsSelf = true, lastInteractionOnDisplay = true))
    }

    @Test fun backFollowsTheLastInteractedVirtualDisplay() {
        assertEquals(BackTarget.VIRTUAL_DISPLAY, BackRouting.resolve(hasVirtualDisplay = true, mainForegroundIsSelf = false, lastInteractionOnDisplay = true))
        assertEquals(BackTarget.MAIN_SCREEN, BackRouting.resolve(hasVirtualDisplay = true, mainForegroundIsSelf = false, lastInteractionOnDisplay = false))
    }

    @Test fun inputTargetTracksMostRecentOperation() {
        InputTarget.noteMain()
        assertFalse(InputTarget.lastIsDisplay())
        assertNull(InputTarget.lastDisplayId())

        InputTarget.noteDisplay("vd-12")
        assertTrue(InputTarget.lastIsDisplay())
        assertEquals("vd-12", InputTarget.lastDisplayId())
        assertTrue(InputTarget.isCurrent("vd-12"))
        assertFalse(InputTarget.isCurrent("vd-13"))
        // 空白 id 不改变落点
        InputTarget.noteDisplay("  ")
        assertEquals("vd-12", InputTarget.lastDisplayId())

        InputTarget.noteMain()
        assertFalse(InputTarget.lastIsDisplay())
        assertFalse(InputTarget.isCurrent("vd-12"))
    }
}