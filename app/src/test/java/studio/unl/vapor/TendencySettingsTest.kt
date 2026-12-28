// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.orchestrator.ToolExposure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TendencySettingsTest {

    @Test
    fun networkTendencyParseDefaultsToAuto() {
        assertEquals(NetworkTendency.BROWSER, NetworkTendency.fromPersisted("browser"))
        assertEquals(NetworkTendency.AUTO, NetworkTendency.fromPersisted("auto"))
        assertEquals(NetworkTendency.WEB_SEARCH, NetworkTendency.fromPersisted("web_search"))
        assertEquals(NetworkTendency.WEB_SEARCH_ONLY, NetworkTendency.fromPersisted("web_search_only"))
        assertEquals(NetworkTendency.BROWSER_ONLY, NetworkTendency.fromPersisted("browser_only"))
        assertEquals(NetworkTendency.DEFAULT, NetworkTendency.fromPersisted("nope"))
        assertEquals(NetworkTendency.DEFAULT, NetworkTendency.fromPersisted(null))
        // 二维开关矩阵：行（倾向 / 仅）× 列（联网搜索 / 浏览器）。
        assertEquals(listOf(NetworkTendency.WEB_SEARCH, NetworkTendency.BROWSER), NetworkTendency.MATRIX[0])
        assertEquals(listOf(NetworkTendency.WEB_SEARCH_ONLY, NetworkTendency.BROWSER_ONLY), NetworkTendency.MATRIX[1])
        assertTrue(NetworkTendency.WEB_SEARCH_ONLY.only)
        assertTrue(NetworkTendency.BROWSER_ONLY.preferBrowser)
        assertFalse(NetworkTendency.BROWSER.only)
        assertTrue(NetworkTendency.WEB_SEARCH.preferWebSearch)
        assertFalse(NetworkTendency.BROWSER.preferWebSearch)
        assertFalse(NetworkTendency.AUTO.preferWebSearch)
        assertFalse(NetworkTendency.AUTO.preferBrowser)
    }

    @Test
    fun screenTendencyParseDefaultsToAuto() {
        assertEquals(ScreenTendency.VIRTUAL, ScreenTendency.fromPersisted("virtual"))
        assertEquals(ScreenTendency.AUTO, ScreenTendency.fromPersisted("auto"))
        assertEquals(ScreenTendency.FOREGROUND, ScreenTendency.fromPersisted("foreground"))
        assertEquals(ScreenTendency.VIRTUAL_ONLY, ScreenTendency.fromPersisted("virtual_only"))
        assertEquals(ScreenTendency.FOREGROUND_ONLY, ScreenTendency.fromPersisted("foreground_only"))
        assertEquals(ScreenTendency.DEFAULT, ScreenTendency.fromPersisted("nope"))
        assertEquals(ScreenTendency.DEFAULT, ScreenTendency.fromPersisted(null))
        // 二维开关矩阵：行（倾向 / 仅）× 列（虚拟屏 / 前台）。
        assertEquals(listOf(ScreenTendency.VIRTUAL, ScreenTendency.FOREGROUND), ScreenTendency.MATRIX[0])
        assertEquals(listOf(ScreenTendency.VIRTUAL_ONLY, ScreenTendency.FOREGROUND_ONLY), ScreenTendency.MATRIX[1])
        assertTrue(ScreenTendency.FOREGROUND_ONLY.preferForeground)
        assertTrue(ScreenTendency.FOREGROUND_ONLY.only)
        assertFalse(ScreenTendency.VIRTUAL.preferForeground)
    }

    @Test
    fun normalizedClampsInvalidTendencies() {
        val stored = VaporSettings(
            networkTendency = "garbage",
            screenTendency = "garbage",
        )
        val normalized = stored.normalized()
        assertEquals(NetworkTendency.AUTO.persisted, normalized.networkTendency)
        assertEquals(ScreenTendency.AUTO.persisted, normalized.screenTendency)
    }

    @Test
    fun screenTendencyChangesOnlyDevicePolicy() {
        val s = VaporSettings().copy(screenTendency = ScreenTendency.FOREGROUND.persisted)
        assertEquals(ScreenTendency.FOREGROUND, s.activeScreenTendency)
        assertTrue(VaporPrompts.devicePolicy(s).contains("Screen tendency is foreground"))
        val virtual = s.copy(screenTendency = ScreenTendency.VIRTUAL.persisted)
        assertTrue(VaporPrompts.devicePolicy(virtual).contains("Screen tendency is virtual display"))
        val auto = s.copy(screenTendency = ScreenTendency.AUTO.persisted)
        assertTrue(VaporPrompts.devicePolicy(auto).contains("Use display (background"))
        assertFalse(VaporPrompts.devicePolicy(auto).contains("Screen tendency is"))
    }

    @Test
    fun foregroundTendencyRoutesEveryAppGuidanceToForeground() {
        val s = VaporSettings().copy(screenTendency = ScreenTendency.FOREGROUND.persisted)
        val policy = VaporPrompts.devicePolicy(s, virtualDisplaySupported = true)
        assertTrue(policy.contains("operate apps on the real main screen with foreground (not display)"))
        assertTrue(policy.contains("inside that app's own UI through foreground"))
        assertFalse(policy.contains("through display"))
        // 加速模式也不能再让模型去调 display(action="sequence")。
        val speed = VaporPrompts.devicePolicy(s.copy(speedMode = true), virtualDisplaySupported = true)
        assertFalse(speed.contains("display(action=\"sequence\")"))
        // 自动 / 虚拟屏倾向保持原样：App 路由仍指向 display。
        val auto = VaporPrompts.devicePolicy(VaporSettings(), virtualDisplaySupported = true)
        assertTrue(auto.contains("inside that app's own UI through display"))
        val virtual = VaporPrompts.devicePolicy(VaporSettings().copy(screenTendency = ScreenTendency.VIRTUAL.persisted), virtualDisplaySupported = true)
        assertTrue(virtual.contains("inside that app's own UI through display"))
    }

    @Test
    fun foregroundTendencySwapsDefaultToolExposureAndUserOverrideWins() {
        assertEquals(ToolExposure.DIRECT, exposureOf("foreground", screenTendency = ScreenTendency.FOREGROUND))
        assertEquals(ToolExposure.DEFERRED, exposureOf("display", screenTendency = ScreenTendency.FOREGROUND))
        // 其它倾向沿用默认常驻表：display 常驻、foreground 按需。
        assertEquals(ToolExposure.DIRECT, exposureOf("display", screenTendency = ScreenTendency.AUTO))
        assertEquals(ToolExposure.DIRECT, exposureOf("display", screenTendency = ScreenTendency.VIRTUAL))
        assertEquals(ToolExposure.DEFERRED, exposureOf("foreground", screenTendency = ScreenTendency.AUTO))
        assertEquals(ToolExposure.DEFERRED, exposureOf("foreground", screenTendency = ScreenTendency.VIRTUAL))
        // 用户在编排页手动改过的曝光优先于倾向调整。
        assertEquals(
            ToolExposure.DIRECT,
            exposureOf("display", directOverrides = setOf("display"), screenTendency = ScreenTendency.FOREGROUND),
        )
        assertEquals(
            ToolExposure.DEFERRED,
            exposureOf("foreground", deferredOverrides = setOf("foreground"), screenTendency = ScreenTendency.FOREGROUND),
        )
        assertEquals(SCREEN_TENDENCY_TOOLS.toSet(), setOf("display", "foreground"))
    }

    @Test
    fun virtualDisplayOffFallsBackToForegroundOnlyExposure() {
        val off = VaporSettings().copy(toolEnabledOverrides = mapOf("display" to false))
        assertFalse(off.virtualDisplayEnabled())
        assertTrue(VaporSettings().copy(toolEnabledOverrides = mapOf("display" to true)).virtualDisplayEnabled())
        assertTrue(VaporSettings().virtualDisplayEnabled())
        // 关闭虚拟屏能力：按前台倾向处理默认曝光（foreground 常驻、display 按需），用户手动覆盖仍优先。
        assertEquals(
            ToolExposure.DIRECT,
            exposureOf("foreground", screenTendency = ScreenTendency.AUTO, virtualDisplayEnabled = false),
        )
        assertEquals(
            ToolExposure.DEFERRED,
            exposureOf("display", screenTendency = ScreenTendency.VIRTUAL, virtualDisplayEnabled = false),
        )
        assertEquals(
            ToolExposure.DEFERRED,
            exposureOf("foreground", deferredOverrides = setOf("foreground"), screenTendency = ScreenTendency.AUTO, virtualDisplayEnabled = false),
        )
        // 没有后台虚拟屏时的手机操作政策直说走 foreground 主屏。
        val policy = VaporPrompts.devicePolicy(off, virtualDisplaySupported = false)
        assertTrue(policy.contains("No background virtual display here"))
        assertFalse(policy.contains("through display"))
    }

    @Test
    fun webTendencyChangesWebPolicy() {
        val base = VaporSettings().copy(webSearch = VaporSettings().webSearch.copy(enabled = true))
        val browser = base.copy(
            networkTendency = NetworkTendency.BROWSER.persisted,
            webSearch = base.webSearch.copy(prefer = "browser"),
        )
        val browserPolicy = VaporPrompts.webPolicy(browser)
        assertTrue(browserPolicy.contains("Browser-first: use `browser`"))
        assertFalse(browserPolicy.contains("Auto:"))

        val webSearch = base.copy(
            networkTendency = NetworkTendency.WEB_SEARCH.persisted,
            webSearch = base.webSearch.copy(prefer = "web_search"),
        )
        val webSearchPolicy = VaporPrompts.webPolicy(webSearch)
        assertTrue(webSearchPolicy.contains("Web-search-first: web_search"))

        val auto = base.copy(networkTendency = NetworkTendency.AUTO.persisted)
        val autoPolicy = VaporPrompts.webPolicy(auto)
        assertTrue(autoPolicy.contains("Auto: web_search for quick facts"))
        assertFalse(autoPolicy.contains("browser` first"))
    }

    @Test
    fun autoTendencyIgnoresStaleBrowserPrefer() {
        // 从「浏览器」切回「自动」后 prefer 仍可能是 browser：自动段不得再被它推成浏览器优先（两句冲突）。
        val settings = VaporSettings().copy(
            networkTendency = NetworkTendency.AUTO.persisted,
            webSearch = VaporSettings().webSearch.copy(enabled = true, prefer = "browser"),
        )
        val policy = VaporPrompts.webPolicy(settings)
        assertTrue(policy.contains("Auto: web_search for quick facts"))
        assertFalse(policy.contains("Browser-first"))
        assertFalse(policy.contains("browser` first"))
    }

    @Test
    fun autoTendencyWithWebSearchOffSaysBrowserOnly() {
        val settings = VaporSettings().copy(
            networkTendency = NetworkTendency.AUTO.persisted,
            webSearch = VaporSettings().webSearch.copy(enabled = false, prefer = "browser"),
        )
        val policy = VaporPrompts.webPolicy(settings)
        assertTrue(policy.contains("web search off: `browser` is the only web entry"))
        assertFalse(policy.contains("web_search for quick facts"))
    }

    @Test
    fun networkOnlyTendenciesUseStrictPolicy() {
        val base = VaporSettings().copy(webSearch = VaporSettings().webSearch.copy(enabled = true))

        val webOnly = base.copy(networkTendency = NetworkTendency.WEB_SEARCH_ONLY.persisted)
        val webOnlyPolicy = VaporPrompts.webPolicy(webOnly)
        assertTrue(webOnlyPolicy.contains("Web-search-only: use web_search and web_fetch for all web work; `browser` is disabled under this tendency"))
        assertFalse(webOnlyPolicy.contains("Web-search-first"))
        assertFalse(webOnlyPolicy.contains("never open"))

        val browserOnly = base.copy(networkTendency = NetworkTendency.BROWSER_ONLY.persisted)
        val browserOnlyPolicy = VaporPrompts.webPolicy(browserOnly)
        assertTrue(browserOnlyPolicy.contains("Browser-only: use `browser` for all web work; web_search/web_fetch are disabled under this tendency"))
        assertFalse(browserOnlyPolicy.contains("Browser-first"))

        // 仅浏览器但浏览器已关：提示用户开启浏览器或切换倾向，web_search 仍保持停用；仅联网但联网搜索已关：同理。
        val browserOff = browserOnly.copy(browser = browserOnly.browser.copy(enabled = false))
        assertTrue(VaporPrompts.webPolicy(browserOff).contains("Browser-only, but `browser` is off"))
        val webOff = webOnly.copy(webSearch = webOnly.webSearch.copy(enabled = false))
        assertTrue(VaporPrompts.webPolicy(webOff).contains("Web-search-only, but web search is off"))
        // 注册表里另一组已被停用（browserAvailable=false）时，提示文案不依赖它是否可用。
        assertTrue(
            VaporPrompts.webPolicy(webOnly, webSearchAvailable = true, browserAvailable = false)
                .contains("`browser` is disabled under this tendency"),
        )
        assertTrue(
            VaporPrompts.webPolicy(browserOnly, webSearchAvailable = false, browserAvailable = true)
                .contains("web_search/web_fetch are disabled under this tendency"),
        )
    }

    @Test
    fun networkOnlyTendenciesBlockOppositeTools() {
        // 「仅」在工具注册表里硬停用另一组联网工具；「倾向」/ 自动不停用（只调曝光）。
        assertEquals(setOf("browser"), networkTendencyBlockedTools(NetworkTendency.WEB_SEARCH_ONLY))
        assertEquals(setOf("web_search", "web_fetch"), networkTendencyBlockedTools(NetworkTendency.BROWSER_ONLY))
        assertTrue(networkTendencyBlockedTools(NetworkTendency.WEB_SEARCH).isEmpty())
        assertTrue(networkTendencyBlockedTools(NetworkTendency.BROWSER).isEmpty())
        assertTrue(networkTendencyBlockedTools(NetworkTendency.AUTO).isEmpty())
    }

    @Test
    fun networkTendencyAdjustsToolExposure() {
        // 倾向联网：web_search / web_fetch 常驻，browser 按需。
        assertEquals(ToolExposure.DIRECT, exposureOf("web_search", networkTendency = NetworkTendency.WEB_SEARCH))
        assertEquals(ToolExposure.DIRECT, exposureOf("web_fetch", networkTendency = NetworkTendency.WEB_SEARCH))
        assertEquals(ToolExposure.DEFERRED, exposureOf("browser", networkTendency = NetworkTendency.WEB_SEARCH))
        // 倾向浏览器：browser 常驻，web_search / web_fetch 按需。
        assertEquals(ToolExposure.DIRECT, exposureOf("browser", networkTendency = NetworkTendency.BROWSER))
        assertEquals(ToolExposure.DEFERRED, exposureOf("web_search", networkTendency = NetworkTendency.BROWSER))
        assertEquals(ToolExposure.DEFERRED, exposureOf("web_fetch", networkTendency = NetworkTendency.BROWSER))
        // 仅：所选方向同样常驻（另一组由 enabled 停用）。
        assertEquals(ToolExposure.DIRECT, exposureOf("web_search", networkTendency = NetworkTendency.WEB_SEARCH_ONLY))
        assertEquals(ToolExposure.DIRECT, exposureOf("web_fetch", networkTendency = NetworkTendency.WEB_SEARCH_ONLY))
        assertEquals(ToolExposure.DEFERRED, exposureOf("browser", networkTendency = NetworkTendency.WEB_SEARCH_ONLY))
        assertEquals(ToolExposure.DIRECT, exposureOf("browser", networkTendency = NetworkTendency.BROWSER_ONLY))
        assertEquals(ToolExposure.DEFERRED, exposureOf("web_search", networkTendency = NetworkTendency.BROWSER_ONLY))
        // 自动沿用默认：三件联网工具都按需。
        listOf("web_search", "web_fetch", "browser").forEach { name ->
            assertEquals(ToolExposure.DEFERRED, exposureOf(name, networkTendency = NetworkTendency.AUTO))
        }
        // 用户在编排页手动改过的曝光优先于倾向。
        assertEquals(
            ToolExposure.DEFERRED,
            exposureOf("web_search", deferredOverrides = setOf("web_search"), networkTendency = NetworkTendency.WEB_SEARCH),
        )
        assertEquals(
            ToolExposure.DIRECT,
            exposureOf("browser", directOverrides = setOf("browser"), networkTendency = NetworkTendency.WEB_SEARCH),
        )
        // 与屏幕倾向互不影响。
        assertEquals(
            ToolExposure.DIRECT,
            exposureOf("foreground", screenTendency = ScreenTendency.FOREGROUND, networkTendency = NetworkTendency.WEB_SEARCH),
        )
        assertEquals(ToolExposure.DEFERRED, exposureOf("display", screenTendency = ScreenTendency.FOREGROUND, networkTendency = NetworkTendency.BROWSER))
    }

    @Test
    fun tendencyFallsBackToAutoWhenPreferredEntryIsOff() {
        // 默认 webSearch.enabled=false、browser.enabled=true：倾向联网但联网搜索没开 → 按自动处理，别把 browser 也压成按需并排除召回。
        val webPref = VaporSettings().copy(networkTendency = NetworkTendency.WEB_SEARCH.persisted)
        assertEquals(NetworkTendency.AUTO, effectiveNetworkTendency(webPref))
        assertEquals(
            NetworkTendency.WEB_SEARCH,
            effectiveNetworkTendency(webPref.copy(webSearch = webPref.webSearch.copy(enabled = true))),
        )
        // 仅联网搜索时联网搜索开关关着 → 同样按自动处理（另一组 browser 仍被注册表停用，不受影响）。
        val webOnly = VaporSettings().copy(
            networkTendency = NetworkTendency.WEB_SEARCH_ONLY.persisted,
            browser = VaporSettings().browser.copy(enabled = true),
        )
        assertEquals(NetworkTendency.AUTO, effectiveNetworkTendency(webOnly))
        // 倾向浏览器但浏览器开关没开、联网搜索还开着 → 同样按自动处理。
        val browserPref = VaporSettings().copy(
            networkTendency = NetworkTendency.BROWSER.persisted,
            webSearch = VaporSettings().webSearch.copy(enabled = true),
            browser = VaporSettings().browser.copy(enabled = false),
        )
        assertEquals(NetworkTendency.AUTO, effectiveNetworkTendency(browserPref))
        // 自动倾向、以及「仅」但首选开着：原样返回。
        assertEquals(NetworkTendency.AUTO, effectiveNetworkTendency(VaporSettings()))
        assertEquals(
            NetworkTendency.WEB_SEARCH_ONLY,
            effectiveNetworkTendency(webOnly.copy(webSearch = webOnly.webSearch.copy(enabled = true))),
        )
    }

    @Test
    fun chatModeGetsOneLineNetworkTendency() {
        val bothOn = VaporSettings().copy(
            webSearch = VaporSettings().webSearch.copy(enabled = true),
            browser = VaporSettings().browser.copy(enabled = true),
        )
        // 自动不占提示词。
        assertTrue(VaporPrompts.chatNetworkTendency(bothOn).isEmpty())
        assertTrue(VaporPrompts.chatNetworkTendency(bothOn.copy(networkTendency = NetworkTendency.WEB_SEARCH.persisted)).contains("prefer web_search"))
        assertTrue(VaporPrompts.chatNetworkTendency(bothOn.copy(networkTendency = NetworkTendency.BROWSER.persisted)).contains("prefer the browser panel"))
        assertTrue(
            VaporPrompts.chatNetworkTendency(bothOn.copy(networkTendency = NetworkTendency.WEB_SEARCH_ONLY.persisted))
                .contains("the browser is disabled"),
        )
        assertTrue(
            VaporPrompts.chatNetworkTendency(bothOn.copy(networkTendency = NetworkTendency.BROWSER_ONLY.persisted))
                .contains("web_search is disabled"),
        )
        // 联网全关、或首选入口没开时不输出倾向说明。
        val allOff = bothOn.copy(
            webSearch = bothOn.webSearch.copy(enabled = false),
            browser = bothOn.browser.copy(enabled = false),
            networkTendency = NetworkTendency.WEB_SEARCH.persisted,
        )
        assertTrue(VaporPrompts.chatNetworkTendency(allOff).isEmpty())
        val webOff = bothOn.copy(webSearch = bothOn.webSearch.copy(enabled = false), networkTendency = NetworkTendency.WEB_SEARCH.persisted)
        assertTrue(VaporPrompts.chatNetworkTendency(webOff).isEmpty())
    }

    @Test
    fun screenOnlyTendenciesUseStrictDevicePolicy() {
        val virtualOnly = VaporSettings().copy(screenTendency = ScreenTendency.VIRTUAL_ONLY.persisted)
        val virtualPolicy = VaporPrompts.devicePolicy(virtualOnly, virtualDisplaySupported = true)
        assertTrue(virtualPolicy.contains("Screen tendency is virtual display only"))
        assertTrue(virtualPolicy.contains("inside that app's own UI through display"))
        assertFalse(virtualPolicy.contains("through foreground"))

        // 没有 display 时也不回退前台。
        val noDisplay = VaporPrompts.devicePolicy(virtualOnly, virtualDisplaySupported = false)
        assertTrue(noDisplay.contains("never fall back to foreground"))
        assertFalse(noDisplay.contains("through foreground"))

        val fgOnly = VaporSettings().copy(screenTendency = ScreenTendency.FOREGROUND_ONLY.persisted)
        val fgPolicy = VaporPrompts.devicePolicy(fgOnly, virtualDisplaySupported = true)
        assertTrue(fgPolicy.contains("Screen tendency is foreground only"))
        assertTrue(fgPolicy.contains("inside that app's own UI through foreground"))
        assertFalse(fgPolicy.contains("through display"))

        // 曝光：仅前台与倾向前台一致；仅虚拟屏沿用默认（display 常驻、foreground 按需）。
        assertEquals(ToolExposure.DIRECT, exposureOf("foreground", screenTendency = ScreenTendency.FOREGROUND_ONLY))
        assertEquals(ToolExposure.DEFERRED, exposureOf("display", screenTendency = ScreenTendency.FOREGROUND_ONLY))
        assertEquals(ToolExposure.DIRECT, exposureOf("display", screenTendency = ScreenTendency.VIRTUAL_ONLY))
        assertEquals(ToolExposure.DEFERRED, exposureOf("foreground", screenTendency = ScreenTendency.VIRTUAL_ONLY))
    }

    @Test
    fun modelSheetProviderActionRoutesToProviderSectionNotSettingsRoot() {
        // 模型弹层右上角「前往服务商设置」必须落到服务商列表（depth 1），而不是设置首页（depth 0）。
        assertEquals(1, settingsDepthForSection("providers"))
        assertEquals(1, settingsDepthForSection("服务商"))
        assertEquals(1, settingsDepthForSection("提供商"))
        assertEquals(1, settingsDepthForSection("模型服务"))
        assertEquals(0, settingsDepthForSection("root"))
        assertNull(settingsDepthForSection("not-a-section"))
    }
}