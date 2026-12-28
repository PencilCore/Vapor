// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.web.WebSearchConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「有明确归属的 App 优先」守卫：
 * 当任务明显属于某个已安装 App（发消息、查订单、点餐、导航、刷内容等）时，提示词必须要求模型先走 App 自己的界面，
 * 而不是图省事直接用 browser / web_search / web_fetch / shell；同时保留用户明确要网页、无对应 App 或 App 路线失败时的回退。
 */
class AppFirstRoutingPromptTest {

    @Test
    fun standardPromptPrefersTheDedicatedAppBeforeWebOrShell() {
        val settings = VaporSettings()
        val device = VaporPrompts.devicePolicy(settings, virtualDisplaySupported = true)
        assertTrue(device.contains("Routing priority"))
        assertTrue(device.contains("clearly belongs to a specific installed app"))
        assertTrue(device.contains("inside that app's own UI through display"))
        assertTrue(device.contains("do not reach for browser, web_search, web_fetch or shell"))
        assertTrue(device.contains("general information with no dedicated app"))
        assertTrue(device.contains("user explicitly asks for the web"))
        assertTrue(device.contains("Shell is the last resort"))
        // 路由规则要排在交还用户 / 安全红线之前，模型先看到「优先 App」再看到何时停下。
        assertTrue(device.indexOf("Routing priority") < device.indexOf("Hand back to the user"))
        // 路由规则只在 Phone operating rules 一处说：身份段和联网政策不再重复「明确归属 App 时用 App」。
        assertFalse(VaporPrompts.IDENTITY.contains("clearly belongs to a specific installed app"))
        assertFalse(VaporPrompts.IDENTITY.contains("use that app rather than a browser"))
    }

    @Test
    fun noVirtualDisplayFallsBackToForegroundInsideTheApp() {
        val device = VaporPrompts.devicePolicy(VaporSettings(), virtualDisplaySupported = false)
        assertTrue(device.contains("clearly belongs to a specific installed app"))
        assertTrue(device.contains("inside that app's own UI through foreground"))
        assertFalse(device.contains("through display"))
    }

    @Test
    fun vaporItselfIsNeverOnDisplayButCanBeShownByForeground() {
        val display = VaporPrompts.devicePolicy(VaporSettings(), virtualDisplaySupported = true)
        assertTrue(display.contains("Vapor itself: never on display"))
        assertTrue(display.contains("foreground(open_app, package=Vapor) can show it"))
        assertTrue(display.contains("prefer vapor_* tools to change Vapor"))
        // 没有虚拟屏时不需要这条规则（只剩 foreground 一条路）。
        val noDisplay = VaporPrompts.devicePolicy(VaporSettings(), virtualDisplaySupported = false)
        assertFalse(noDisplay.contains("Vapor itself: never on display"))
    }

    @Test
    fun webPolicyOnlyCoversGeneralLookupsWithoutRepeatingRoutingRule() {
        val settings = listOf(
            VaporSettings(),
            VaporSettings(webSearch = WebSearchConfig(enabled = true, prefer = "browser")),
            VaporSettings(webSearch = WebSearchConfig(enabled = false)),
        )
        for (setting in settings) {
            val web = VaporPrompts.webPolicy(setting)
            assertTrue("webPolicy should scope itself to general lookups: $web", web.contains("For general lookups only"))
            // App 优先路由只在 devicePolicy 说一次，webPolicy 不再重复。
            assertFalse("webPolicy should not repeat routing rule: $web", web.contains("solve it in that app's UI first"))
            assertFalse("webPolicy should not repeat routing rule: $web", web.contains("app route failed"))
            assertTrue(web.contains("never guess URLs"))
        }
        // 联网工具全部关闭时不再输出无法执行的联网指引。
        val bothOff = VaporPrompts.webPolicy(VaporSettings(), webSearchAvailable = false, browserAvailable = false)
        assertTrue(bothOff.isEmpty())
    }

    @Test
    fun devicePolicyOmitsToolsThatAreNotAvailable() {
        val noTools = VaporPrompts.devicePolicy(
            VaporSettings(),
            virtualDisplaySupported = true,
            webToolsAvailable = false,
            shellAvailable = false,
            toolSearchAvailable = false,
            vaporListToolsAvailable = false,
            listAppsAvailable = false,
            vaporToolsAvailable = false,
        )
        assertFalse(noTools.contains("browser"))
        assertFalse(noTools.contains("web_search"))
        assertFalse(noTools.contains("shell"))
        assertFalse(noTools.contains("tool_search"))
        assertFalse(noTools.contains("vapor_list_tools"))
        assertFalse(noTools.contains("list_apps"))
        assertFalse(noTools.contains("vapor_*"))
        assertTrue(noTools.contains("Routing priority"))
    }
}