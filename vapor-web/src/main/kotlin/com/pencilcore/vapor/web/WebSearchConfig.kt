// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import kotlinx.serialization.Serializable

/** 搜索后端的稳定标识；持久化到设置里的是字符串，未知值回退默认。 */
object WebProviderIds {
    const val TAVILY = "tavily"
    const val SEARXNG = "searxng"
    const val BOCHA = "bocha"
    const val DUCKDUCKGO = "duckduckgo"
    const val BING = "bing"
    const val DEFAULT_ID = TAVILY

    val ALL: List<String> = listOf(TAVILY, SEARXNG, BOCHA, DUCKDUCKGO, BING)

    fun label(id: String): String = when (id) {
        TAVILY -> "Tavily"
        SEARXNG -> "SearXNG"
        BOCHA -> "博查"
        DUCKDUCKGO -> "DuckDuckGo"
        BING -> "Bing"
        else -> id
    }
}

/**
 * 联网方式优先级：两者都可用时，先让模型用哪种能力查资料。
 * - [WEB_SEARCH]：优先联网搜索（web_search / web_fetch），浏览器作为交互/渲染备选；
 * - [BROWSER]：优先内置浏览器（browser 的 search/open/read/snapshot），联网搜索作为备选。
 * 持久化字符串，未知值回退默认。
 */
object WebPreferIds {
    const val WEB_SEARCH = "web_search"
    const val BROWSER = "browser"
    const val DEFAULT_ID = WEB_SEARCH

    val ALL: List<String> = listOf(WEB_SEARCH, BROWSER)

    fun label(id: String): String = when (id) {
        BROWSER -> "优先浏览器"
        else -> "优先联网搜索"
    }

    /** 把别名（search / browser / 中文）归一为标准 id；无法识别时返回 null。 */
    fun parse(raw: String?): String? {
        val key = raw.orEmpty().trim().lowercase().replace('-', '_').replace(' ', '_')
        return when (key) {
            WEB_SEARCH, "search", "web", "联网搜索", "搜索" -> WEB_SEARCH
            BROWSER, "browser_first", "内置浏览器", "浏览器" -> BROWSER
            else -> null
        }
    }
}

/**
 * 联网搜索配置，随 [VaporSettings] 序列化保存。
 * 所有数值字段在使用前都过一遍 [clamped]，避免手改或旧数据越界。
 */
@Serializable
data class WebSearchConfig(
    val enabled: Boolean = false,
    val provider: String = WebProviderIds.DEFAULT_ID,
    val apiKey: String = "",
    /** SearXNG 实例地址；其他后端可留空走官方端点。 */
    val baseUrl: String = "",
    val maxResults: Int = 5,
    val timeoutSec: Int = 20,
    val fetchMaxChars: Int = 8000,
    /** 联网方式优先级：优先联网搜索还是优先内置浏览器，见 [WebPreferIds]。 */
    val prefer: String = WebPreferIds.DEFAULT_ID,
) {
    /** 是否由内置浏览器作为首选的联网入口。 */
    val browserFirst: Boolean get() = prefer == WebPreferIds.BROWSER

    fun clamped(): WebSearchConfig {
        val normalizedProvider = provider.trim().lowercase().let { if (it in WebProviderIds.ALL) it else WebProviderIds.DEFAULT_ID }
        return copy(
            provider = normalizedProvider,
            apiKey = apiKey.trim(),
            baseUrl = baseUrl.trim().trimEnd('/'),
            maxResults = maxResults.coerceIn(MIN_RESULTS, MAX_RESULTS),
            timeoutSec = timeoutSec.coerceIn(MIN_TIMEOUT_SEC, MAX_TIMEOUT_SEC),
            fetchMaxChars = fetchMaxChars.coerceIn(MIN_FETCH_CHARS, MAX_FETCH_CHARS),
            prefer = WebPreferIds.parse(prefer) ?: WebPreferIds.DEFAULT_ID,
        )
    }

    /** 缺少的必填项；null 表示配置完整。调用方应先 [clamped]。 */
    fun missingRequirement(): String? = when (provider) {
        WebProviderIds.SEARXNG -> if (baseUrl.isBlank()) "未填写 SearXNG 实例地址（Base URL）" else null
        // DuckDuckGo / Bing 走免 Key 的网页版端点，不需要任何必填项
        WebProviderIds.DUCKDUCKGO, WebProviderIds.BING -> null
        else -> if (apiKey.isBlank()) "未填写 API Key" else null
    }

    companion object {
        const val MIN_RESULTS = 1
        const val MAX_RESULTS = 10
        const val MIN_TIMEOUT_SEC = 5
        const val MAX_TIMEOUT_SEC = 60
        const val MIN_FETCH_CHARS = 1000
        const val MAX_FETCH_CHARS = 20000
        const val FETCH_MAX_BYTES = 2 * 1024 * 1024
    }
}