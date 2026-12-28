// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.orchestrator.ToolRegistry
import com.pencilcore.vapor.web.WebPreferIds
import com.pencilcore.vapor.web.WebProviderIds
import com.pencilcore.vapor.web.WebSearchConfig
import com.pencilcore.vapor.web.WebTools
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchSettingsTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun legacySettingsJsonWithoutWebSearchFieldUsesDefaults() {
        val raw = """{"providers":[],"selectedProviderId":"","selectedModelId":"","thinkingLevel":"OFF"}"""
        val settings = json.decodeFromString<VaporSettings>(raw)
        assertEquals(WebSearchConfig(), settings.webSearch)
        assertFalse(settings.webSearch.enabled)
    }

    @Test
    fun webSearchConfigRoundTripsAndClampsInNormalized() {
        val stored = VaporSettings(
            webSearch = WebSearchConfig(
                enabled = true,
                provider = " BOCHA ",
                apiKey = " key ",
                baseUrl = "https://api.bochaai.com/",
                maxResults = 99,
                timeoutSec = 1,
                fetchMaxChars = 99999,
            ),
        )
        val normalized = stored.normalized()
        val web = normalized.webSearch
        assertEquals("bocha", web.provider)
        assertEquals("key", web.apiKey)
        assertEquals("https://api.bochaai.com", web.baseUrl)
        assertEquals(10, web.maxResults)
        assertEquals(5, web.timeoutSec)
        assertEquals(20000, web.fetchMaxChars)

        val encoded = json.encodeToString(normalized)
        val decoded = json.decodeFromString<VaporSettings>(encoded)
        assertEquals(web, decoded.webSearch)
        assertTrue(decoded.webSearch.enabled)
    }

    @Test
    fun unknownProviderFallsBackToTavilyAndMissingRequirementIsReported() {
        val cfg = WebSearchConfig(enabled = true, provider = "none", apiKey = "").clamped()
        assertEquals("tavily", cfg.provider)
        assertTrue(cfg.missingRequirement()!!.contains("API Key"))

        assertTrue(WebSearchConfig(provider = "searxng").missingRequirement()!!.contains("SearXNG"))
        assertNull(WebSearchConfig(provider = "searxng", baseUrl = "https://s.example.com").missingRequirement())
        assertNull(WebSearchConfig(provider = "tavily", apiKey = "k").missingRequirement())
        // DuckDuckGo 免 Key，开箱即用
        assertEquals("duckduckgo", WebSearchConfig(provider = "DuckDuckGo ").clamped().provider)
        assertTrue(WebSearchConfig(enabled = true, provider = "duckduckgo").missingRequirement() == null)
        // Bing 同为免 Key 后端，可在服务商列表中选择
        assertEquals("bing", WebSearchConfig(provider = " Bing ").clamped().provider)
        assertNull(WebSearchConfig(enabled = true, provider = "bing").missingRequirement())
        assertTrue(WebProviderIds.ALL.contains(WebProviderIds.BING))
    }

    @Test
    fun preferDefaultsToWebSearchAndNormalizesBrowserAliases() {
        assertEquals(WebPreferIds.WEB_SEARCH, WebSearchConfig().prefer)
        assertFalse(WebSearchConfig().browserFirst)

        val browser = WebSearchConfig(prefer = " Browser ").clamped()
        assertEquals(WebPreferIds.BROWSER, browser.prefer)
        assertTrue(browser.browserFirst)

        // 旧版设置没有 prefer 字段时回退「优先联网搜索」
        val legacy = """{"enabled":true,"provider":"duckduckgo"}"""
        val decoded = json.decodeFromString<WebSearchConfig>(legacy)
        assertEquals(WebPreferIds.WEB_SEARCH, decoded.prefer)

        // 未知值回退默认，并随设置一起往返序列化
        assertEquals(WebPreferIds.WEB_SEARCH, WebSearchConfig(prefer = "nope").clamped().prefer)
        val normalized = VaporSettings(webSearch = WebSearchConfig(prefer = "browser")).normalized()
        assertEquals(WebPreferIds.BROWSER, normalized.webSearch.prefer)
        assertEquals(
            WebPreferIds.BROWSER,
            json.decodeFromString<VaporSettings>(json.encodeToString(normalized)).webSearch.prefer,
        )
    }

    @Test
    fun registryEnableToggleControlsVisibilityOfWebTools() {
        val tools = WebTools(configProvider = { WebSearchConfig() })
        val registry = ToolRegistry()
            .register(tools.searchTool, group = "web", enabled = false)
            .register(tools.fetchTool, group = "web", enabled = false)

        assertTrue(registry.visibleTools().isEmpty())

        registry.setEnabled("web_search", true)
        registry.setEnabled("web_fetch", true)
        assertEquals(
            listOf("web_fetch", "web_search"),
            registry.visibleTools().map { it.name }.sorted(),
        )

        registry.setEnabled("web_search", false)
        registry.setEnabled("web_fetch", false)
        assertTrue(registry.visibleTools().isEmpty())
    }
}