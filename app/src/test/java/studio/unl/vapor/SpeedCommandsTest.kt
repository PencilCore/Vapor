// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedCommandsTest {
    @Test
    fun parsesVerticalSwipes() {
        assertEquals(
            SpeedCommand.Swipe(SwipeDirection.FingerUp, "向下滑（看下面）"),
            SpeedCommands.parse("向下滑"),
        )
        assertEquals(SwipeDirection.FingerUp, (SpeedCommands.parse("往下翻一页") as SpeedCommand.Swipe).direction)
        assertEquals(SwipeDirection.FingerUp, (SpeedCommands.parse("下滑一下") as SpeedCommand.Swipe).direction)
        assertEquals(SwipeDirection.FingerDown, (SpeedCommands.parse("向上滑") as SpeedCommand.Swipe).direction)
        assertEquals(SwipeDirection.FingerDown, (SpeedCommands.parse("回顶部") as SpeedCommand.Swipe).direction)
    }

    @Test
    fun parsesHorizontalSwipes() {
        assertEquals(SwipeDirection.FingerLeft, (SpeedCommands.parse("往左滑") as SpeedCommand.Swipe).direction)
        assertEquals(SwipeDirection.FingerLeft, (SpeedCommands.parse("下一页") as SpeedCommand.Swipe).direction)
        assertEquals(SwipeDirection.FingerRight, (SpeedCommands.parse("向右滑一下") as SpeedCommand.Swipe).direction)
        assertEquals(SwipeDirection.FingerRight, (SpeedCommands.parse("上一页") as SpeedCommand.Swipe).direction)
    }

    @Test
    fun parsesKeysAndRepeat() {
        val back = SpeedCommands.parse("返回") as SpeedCommand.Key
        assertEquals(4, back.keyCode)
        val home = SpeedCommands.parse("回桌面") as SpeedCommand.Key
        assertEquals(3, home.keyCode)
        assertEquals(SpeedCommand.Key(3, "回桌面"), SpeedCommands.parse("返回桌面。"))
        assertEquals(SpeedCommand.RepeatSwipe, SpeedCommands.parse("再滑一次"))
        assertEquals(SpeedCommand.RepeatSwipe, SpeedCommands.parse("继续往下看"))
    }

    @Test
    fun parsesOpenAppOnlyForShortCommands() {
        assertEquals(SpeedCommand.OpenApp("星图"), SpeedCommands.parse("打开星图"))
        assertEquals(SpeedCommand.OpenApp("青鸟"), SpeedCommands.parse("帮我打开青鸟。"))
        assertEquals(SpeedCommand.OpenApp("云帆"), SpeedCommands.parse("启动云帆"))
        assertEquals(SpeedCommand.OpenApp("大众点评"), SpeedCommands.parse("打开大众点评"))
        assertEquals(SpeedCommand.OpenApp("搜狗输入法"), SpeedCommands.parse("打开搜狗输入法"))
        assertNull(SpeedCommands.parse("打开星图搜一下今天的新闻"))
        assertNull(SpeedCommands.parse("打开蓝牙"))
        assertNull(SpeedCommands.parse("帮我打开设置"))
    }

    @Test
    fun complexOrAmbiguousSentencesFallThrough() {
        assertNull(SpeedCommands.parse(""))
        assertNull(SpeedCommands.parse("你好"))
        assertNull(SpeedCommands.parse("帮我写一段 Python 滑动窗口代码"))
        assertNull(SpeedCommands.parse("为什么下载速度这么慢"))
        assertNull(SpeedCommands.parse("继续"))
        assertNull(SpeedCommands.parse("把这个页面返回给用户"))
        assertNull(SpeedCommands.parse("返回上一步的界面并截图"))
        assertNull(SpeedCommands.parse("打开星图然后给张三发消息"))
    }

    @Test
    fun parsesScreenshotOnlyForPureScreenshotCommands() {
        assertEquals(SpeedCommand.Screenshot, SpeedCommands.parse("截图"))
        assertEquals(SpeedCommand.Screenshot, SpeedCommands.parse("帮我截个图。"))
        assertEquals(SpeedCommand.Screenshot, SpeedCommands.parse("截一下当前屏幕"))
        assertEquals(SpeedCommand.Screenshot, SpeedCommands.parse("看看现在屏幕"))
        assertNull(SpeedCommands.parse("截图发给张三"))
        assertNull(SpeedCommands.parse("看看这个应用为什么卡"))
    }

    @Test
    fun prefixFormsAreAccepted() {
        assertTrue(SpeedCommands.parse("请返回") is SpeedCommand.Key)
        assertTrue(SpeedCommands.parse("在后台屏向下滑") is SpeedCommand.Swipe)
        assertEquals(SpeedCommand.OpenApp("星图"), SpeedCommands.parse("用后台屏打开星图"))
    }
}