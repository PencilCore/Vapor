// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 单个搜索服务商的请求构造与响应解析（只负责「翻译」，重试/归一化在 [WebSearchClient]）。 */
interface WebSearchProvider {
    val id: String
    suspend fun search(request: WebSearchRequest, config: WebSearchConfig, transport: HttpTransport): List<WebSearchResult>
}

object WebSearchProviders {
    fun create(id: String): WebSearchProvider = when (id.trim().lowercase()) {
        WebProviderIds.SEARXNG -> SearxngProvider
        WebProviderIds.BOCHA -> BochaProvider
        WebProviderIds.DUCKDUCKGO -> DuckDuckGoProvider
        WebProviderIds.BING -> BingProvider
        else -> TavilyProvider
    }

    fun label(id: String): String = WebProviderIds.label(id)
}

internal fun checkHttp(res: HttpResponse) {
    if (res.code in 200..299) return
    throw HttpFailure(res.code, res.body.toString(Charsets.UTF_8).take(200))
}

internal fun parseJsonObject(res: HttpResponse): JsonObject {
    val text = res.body.toString(Charsets.UTF_8)
    val element = try {
        Json.parseToJsonElement(text)
    } catch (_: Exception) {
        throw WebToolException("搜索服务返回了无法解析的内容。")
    }
    return element as? JsonObject ?: throw WebToolException("搜索服务返回了无法解析的内容。")
}

private fun isWebUrl(url: String): Boolean {
    val lower = url.trim().lowercase()
    return lower.startsWith("http://") || lower.startsWith("https://")
}

private const val TAVILY_DEFAULT_BASE = "https://api.tavily.com"
private const val BOCHA_DEFAULT_BASE = "https://api.bochaai.com"

/** Tavily：POST /search，Bearer 鉴权，results[].{title,url,content,published_date}。 */
internal object TavilyProvider : WebSearchProvider {
    override val id: String = WebProviderIds.TAVILY

    override suspend fun search(
        request: WebSearchRequest,
        config: WebSearchConfig,
        transport: HttpTransport,
    ): List<WebSearchResult> {
        val base = config.baseUrl.ifBlank { TAVILY_DEFAULT_BASE }.trimEnd('/')
        val endpoint = if (base.endsWith("/search")) base else "$base/search"
        val body = buildJsonObject {
            put("query", request.query)
            put("max_results", request.maxResults)
            put("search_depth", "basic")
            put("include_answer", false)
        }.toString().toByteArray(Charsets.UTF_8)
        val res = transport.execute(
            method = "POST",
            url = endpoint,
            headers = mapOf(
                "Authorization" to "Bearer ${config.apiKey}",
                "Accept" to "application/json",
            ),
            body = body,
            contentType = "application/json; charset=utf-8",
            timeoutSec = config.timeoutSec,
        )
        checkHttp(res)
        val root = parseJsonObject(res)
        val results = root.array("results") ?: return emptyList()
        return results.mapNotNull { element ->
            val obj = element.asObjectOrNull() ?: return@mapNotNull null
            val url = obj.string("url")?.takeIf(::isWebUrl) ?: return@mapNotNull null
            WebSearchResult(
                title = obj.string("title").orEmpty(),
                url = url,
                snippet = obj.string("content").orEmpty(),
                publishedAt = obj.string("published_date"),
            )
        }
    }
}

/** SearXNG：GET {baseUrl}/search?format=json，无需 Key；结果字段 publishedDate 为驼峰。 */
internal object SearxngProvider : WebSearchProvider {
    override val id: String = WebProviderIds.SEARXNG

    override suspend fun search(
        request: WebSearchRequest,
        config: WebSearchConfig,
        transport: HttpTransport,
    ): List<WebSearchResult> {
        val base = config.baseUrl.trimEnd('/')
        val encoded = URLEncoder.encode(request.query, "UTF-8")
        val endpoint = if (base.endsWith("/search")) {
            "$base?q=$encoded&format=json&language=zh-CN&safesearch=0"
        } else {
            "$base/search?q=$encoded&format=json&language=zh-CN&safesearch=0"
        }
        val res = transport.execute(
            method = "GET",
            url = endpoint,
            headers = mapOf("Accept" to "application/json"),
            timeoutSec = config.timeoutSec,
        )
        checkHttp(res)
        val root = parseJsonObject(res)
        val results = root.array("results") ?: return emptyList()
        return results.mapNotNull { element ->
            val obj = element.asObjectOrNull() ?: return@mapNotNull null
            val url = obj.string("url")?.takeIf(::isWebUrl) ?: return@mapNotNull null
            WebSearchResult(
                title = obj.string("title").orEmpty(),
                url = url,
                snippet = obj.string("content").orEmpty(),
                publishedAt = obj.string("publishedDate") ?: obj.string("published_date"),
            )
        }
    }
}

/** 博查 Bocha：POST /v1/web-search，Bearer 鉴权，data.webPages.value[]；summary 优先于 snippet。 */
internal object BochaProvider : WebSearchProvider {
    override val id: String = WebProviderIds.BOCHA

    override suspend fun search(
        request: WebSearchRequest,
        config: WebSearchConfig,
        transport: HttpTransport,
    ): List<WebSearchResult> {
        val base = config.baseUrl.ifBlank { BOCHA_DEFAULT_BASE }.trimEnd('/')
        val endpoint = if (base.endsWith("/v1/web-search")) base else "$base/v1/web-search"
        val body = buildJsonObject {
            put("query", request.query)
            put("count", request.maxResults)
            put("summary", true)
            put("freshness", "noLimit")
        }.toString().toByteArray(Charsets.UTF_8)
        val res = transport.execute(
            method = "POST",
            url = endpoint,
            headers = mapOf(
                "Authorization" to "Bearer ${config.apiKey}",
                "Accept" to "application/json",
            ),
            body = body,
            contentType = "application/json; charset=utf-8",
            timeoutSec = config.timeoutSec,
        )
        checkHttp(res)
        val root = parseJsonObject(res)
        val bodyCode = root.intValue("code")
        if (bodyCode != null && bodyCode !in 200..299) {
            val detail = root.string("msg") ?: root.string("message") ?: "code=$bodyCode"
            throw WebToolException("搜索服务返回错误：$detail")
        }
        val data = root["data"].asObjectOrNull()
        val webPages = data?.get("webPages").asObjectOrNull()
        val values = webPages?.array("value") ?: return emptyList()
        return values.mapNotNull { element ->
            val obj = element.asObjectOrNull() ?: return@mapNotNull null
            val url = obj.string("url")?.takeIf(::isWebUrl) ?: return@mapNotNull null
            WebSearchResult(
                title = obj.string("name").orEmpty(),
                url = url,
                snippet = obj.string("summary") ?: obj.string("snippet").orEmpty(),
                publishedAt = obj.string("datePublished") ?: obj.string("dateLastCrawled"),
            )
        }
    }
}

/**
 * DuckDuckGo：免 Key 的网页版 HTML 端点（POST 表单，解析 result__a / result__snippet）。
 * 结果链接常是 //duckduckgo.com/l/?uddg=<encoded> 跳转，需要还原成真实目标地址。
 * 该端点为非官方接口，可能返回验证码/风控页（HTTP 202 或 challenge HTML），此时给出明确提示。
 */
internal object DuckDuckGoProvider : WebSearchProvider {
    override val id: String = WebProviderIds.DUCKDUCKGO

    private const val DEFAULT_BASE = "https://html.duckduckgo.com"
    private val anchorRegex = Regex(
        """<a\b([^>]*)>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val attrRegex = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val tagRegex = Regex("""<[^>]+>""")

    private data class Anchor(val className: String, val href: String, val text: String)

    override suspend fun search(
        request: WebSearchRequest,
        config: WebSearchConfig,
        transport: HttpTransport,
    ): List<WebSearchResult> {
        val endpoint = resolveEndpoint(config.baseUrl)
        val form = "q=" + URLEncoder.encode(request.query, "UTF-8") + "&kl=wt-wt"
        val res = transport.execute(
            method = "POST",
            url = endpoint,
            headers = mapOf(
                "Accept" to "text/html,application/xhtml+xml",
                "Content-Type" to "application/x-www-form-urlencoded; charset=utf-8",
            ),
            body = form.toByteArray(Charsets.UTF_8),
            contentType = "application/x-www-form-urlencoded; charset=utf-8",
            timeoutSec = config.timeoutSec,
        )
        if (res.code == 202 || res.code == 403 || res.code == 429) throw HttpFailure(res.code)
        checkHttp(res)
        val html = res.body.toString(Charsets.UTF_8)
        if (isChallengePage(html)) throw WebToolException(MSG_DUCKDUCKGO_BLOCKED)
        return parseResults(html).take(request.maxResults)
    }

    private fun resolveEndpoint(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/').ifBlank { DEFAULT_BASE }
        return when {
            base.endsWith("/html") -> "$base/"
            base.endsWith("/html/") -> base
            else -> "$base/html/"
        }
    }

    private fun isChallengePage(html: String): Boolean {
        val lower = html.lowercase()
        if (lower.contains("anomaly-modal") || lower.contains("if this error persists")) return true
        return lower.contains("captcha") && !lower.contains("result__a")
    }

    private fun parseResults(html: String): List<WebSearchResult> {
        val anchors = anchorRegex.findAll(html).map { match ->
            val attrs = parseAttrs(match.groupValues[1])
            val text = HtmlExtractor.collapseWhitespace(
                HtmlExtractor.decodeEntities(tagRegex.replace(match.groupValues[2], " ")),
            )
            Anchor(
                className = attrs["class"].orEmpty(),
                href = attrs["href"].orEmpty(),
                text = text,
            )
        }.toList()

        val results = mutableListOf<WebSearchResult>()
        var i = 0
        while (i < anchors.size) {
            val anchor = anchors[i]
            if (!anchor.className.split(' ').any { it == "result__a" }) {
                i++
                continue
            }
            val url = resolveDuckUrl(anchor.href)
            var snippet = ""
            var j = i + 1
            while (j < anchors.size) {
                val next = anchors[j]
                if (next.className.split(' ').any { it == "result__a" }) break
                if (next.className.split(' ').any { it == "result__snippet" }) {
                    snippet = next.text
                    break
                }
                j++
            }
            if (url != null) {
                results += WebSearchResult(title = anchor.text, url = url, snippet = snippet)
            }
            i = j
        }
        return results
    }

    private fun parseAttrs(raw: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (match in attrRegex.findAll(raw)) {
            val value = match.groupValues[2].ifEmpty { match.groupValues[3] }
            map[match.groupValues[1].lowercase()] = HtmlExtractor.decodeEntities(value)
        }
        return map
    }

    /** 还原 /l/?uddg= 跳转链接；过滤站内广告与无法解析的地址。 */
    private fun resolveDuckUrl(rawHref: String): String? {
        var href = rawHref.trim()
        if (href.isEmpty()) return null
        if (href.startsWith("//")) href = "https:$href"
        val uri = runCatching { URI(href) }.getOrNull() ?: return href.takeIf(::isWebUrl)
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.rawPath.orEmpty()
        if (host.endsWith("duckduckgo.com")) {
            if (path.startsWith("/l/")) {
                val uddg = uri.rawQuery.orEmpty()
                    .split('&')
                    .firstOrNull { it.substringBefore('=') == "uddg" }
                    ?.substringAfter('=', "")
                    .orEmpty()
                val decoded = runCatching { URLDecoder.decode(uddg, "UTF-8") }.getOrNull()
                return decoded?.takeIf(::isWebUrl)
            }
            // y.js 广告与站内其它链接不作为普通结果返回
            return null
        }
        return href.takeIf(::isWebUrl)
    }
}

/**
 * Bing：免 Key 的网页搜索结果（GET {base}/search?q=<enc>&count=<n>&setlang=zh-CN）。
 * 解析 `li.b_algo` 结果块：`<h2><a href=…>` 为标题与链接，块内首段 `<p>` 为摘要。
 * 结果链接通常是 `https://www.bing.com/ck/a?...&u=a1<base64url>` 跳转，去掉前缀 `a1` 后 base64url 解码即真实地址。
 * 该端点为非官方接口，可能返回人机校验页或 403/429，此时给出明确提示。
 */
internal object BingProvider : WebSearchProvider {
    override val id: String = WebProviderIds.BING

    private const val DEFAULT_BASE = "https://www.bing.com"
    private const val REDIRECT_PREFIX = "a1"
    private const val MAX_BLOCK_CHARS = 20_000

    private val blockStartRegex = Regex(
        """<li\b[^>]*\bclass\s*=\s*"[^"]*\bb_algo\b[^"]*"[^>]*>""",
        RegexOption.IGNORE_CASE,
    )
    private val headingRegex = Regex(
        """<h2\b[^>]*>\s*<a\b[^>]*\bhref\s*=\s*"([^"]+)"[^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val paragraphRegex = Regex(
        """<p\b[^>]*>(.*?)</p>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val tagRegex = Regex("""<[^>]+>""")

    override suspend fun search(
        request: WebSearchRequest,
        config: WebSearchConfig,
        transport: HttpTransport,
    ): List<WebSearchResult> {
        val endpoint = buildEndpoint(config.baseUrl, request)
        val res = transport.execute(
            method = "GET",
            url = endpoint,
            headers = mapOf(
                "Accept" to "text/html,application/xhtml+xml",
                "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
            ),
            timeoutSec = config.timeoutSec,
        )
        checkHttp(res)
        val html = res.body.toString(Charsets.UTF_8)
        val results = parseResults(html)
        if (results.isEmpty() && isChallengePage(html)) throw WebToolException(MSG_BING_BLOCKED)
        return results.take(request.maxResults)
    }

    private fun buildEndpoint(baseUrl: String, request: WebSearchRequest): String {
        val base = baseUrl.trim().trimEnd('/').ifBlank { DEFAULT_BASE }
        val count = request.maxResults.coerceIn(WebSearchConfig.MIN_RESULTS, WebSearchConfig.MAX_RESULTS)
        val query = "q=" + URLEncoder.encode(request.query, "UTF-8") + "&count=$count&setlang=zh-CN"
        return if (base.endsWith("/search")) "$base?$query" else "$base/search?$query"
    }

    private fun isChallengePage(html: String): Boolean {
        val lower = html.lowercase()
        return lower.contains("captcha") || lower.contains("unusual traffic") || lower.contains("verify you are human")
    }

    private fun parseResults(html: String): List<WebSearchResult> {
        val starts = blockStartRegex.findAll(html).map { it.range.first }.toList()
        if (starts.isEmpty()) return emptyList()
        val results = mutableListOf<WebSearchResult>()
        for ((index, start) in starts.withIndex()) {
            val next = starts.getOrNull(index + 1) ?: html.length
            val block = html.substring(start, minOf(next, start + MAX_BLOCK_CHARS))
            val heading = headingRegex.find(block) ?: continue
            val url = resolveBingUrl(HtmlExtractor.decodeEntities(heading.groupValues[1])) ?: continue
            val snippet = paragraphRegex.find(block)?.let { plainText(it.groupValues[1]) }.orEmpty()
            results += WebSearchResult(
                title = plainText(heading.groupValues[2]),
                url = url,
                snippet = snippet,
            )
        }
        return results
    }

    private fun plainText(rawHtml: String): String =
        HtmlExtractor.collapseWhitespace(HtmlExtractor.decodeEntities(tagRegex.replace(rawHtml, " ")))

    /** 还原 bing.com/ck/a 跳转链接；过滤 Bing 站内其它链接（图片、视频、站内搜索等）。 */
    private fun resolveBingUrl(rawHref: String): String? {
        var href = rawHref.trim()
        if (href.isEmpty()) return null
        if (href.startsWith("//")) href = "https:$href"
        val uri = runCatching { URI(href) }.getOrNull() ?: return href.takeIf(::isWebUrl)
        val host = uri.host?.lowercase().orEmpty()
        if (host.endsWith("bing.com") || host.endsWith("bing.net")) {
            if (uri.rawPath.orEmpty().startsWith("/ck/a")) {
                val param = uri.rawQuery.orEmpty()
                    .split('&')
                    .firstOrNull { it.substringBefore('=') == "u" }
                    ?.substringAfter('=', "")
                    .orEmpty()
                return decodeRedirectTarget(param)
            }
            return null
        }
        return href.takeIf(::isWebUrl)
    }

    /** u 参数为 a1<base64url(目标地址)>；极少数情况是 URL 编码后的明文地址。 */
    private fun decodeRedirectTarget(raw: String): String? {
        if (raw.isEmpty()) return null
        val target = if (raw.startsWith(REDIRECT_PREFIX)) {
            val payload = raw.substring(REDIRECT_PREFIX.length)
            val padded = payload.padEnd((payload.length + 3) / 4 * 4, '=')
            runCatching { String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8) }.getOrNull()
        } else {
            runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull()
        }
        return target?.trim()?.takeIf(::isWebUrl)
    }
}