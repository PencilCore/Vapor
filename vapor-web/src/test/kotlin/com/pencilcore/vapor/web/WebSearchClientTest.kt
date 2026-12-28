// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WebSearchClientTest {

    private val tavilyConfig = WebSearchConfig(
        enabled = true,
        provider = WebProviderIds.TAVILY,
        apiKey = "tvly-" + "test",
    )

    private fun client(transport: HttpTransport, sleeps: MutableList<Long>? = null): WebSearchClient =
        WebSearchClient(transport, sleep = { sleeps?.add(it) })

    @Test
    fun tavilyBuildsRequestAndParsesResults() = runTest {
        val body = """
            {"results":[
              {"title":"上海天气预报","url":"https://www.weather.com.cn/weather/101020100.shtml?utm_source=x","content":"今天多云转晴","published_date":"2026-12-17"},
              {"title":"坏链接","url":"ftp://example.com/file","content":"skip me"},
              {"title":"","url":"https://news.example.com/a/","content":""}
            ]}
        """.trimIndent()
        val transport = FakeTransport { jsonResponse(body) }
        val response = client(transport).search("上海 天气", 3, tavilyConfig)

        val req = transport.requests.single()
        assertEquals("POST", req.method)
        assertEquals("https://api.tavily.com/search", req.url)
        assertEquals("Bearer tvly-test", req.headers["Authorization"])
        assertTrue(req.body!!.contains("\"query\":\"上海 天气\""))
        assertTrue(req.body!!.contains("\"max_results\":3"))
        assertTrue(req.body!!.contains("\"search_depth\":\"basic\""))

        assertEquals("tavily", response.provider)
        assertEquals(2, response.results.size)
        assertEquals("上海天气预报", response.results[0].title)
        assertEquals("https://www.weather.com.cn/weather/101020100.shtml", response.results[0].url)
        assertEquals("2026-12-17", response.results[0].publishedAt)
        // 空标题回退到主机名（去掉 www.）
        assertEquals("news.example.com", response.results[1].title)
        assertEquals("https://news.example.com/a", response.results[1].url)
    }

    @Test
    fun searxngBuildsGetRequestAndParsesCamelCaseDate() = runTest {
        val body = """
            {"results":[
              {"title":"SearXNG 结果","url":"https://example.org/doc","content":"摘要内容","publishedDate":"2026-12-16T10:00:00"}
            ]}
        """.trimIndent()
        val transport = FakeTransport { jsonResponse(body) }
        val config = WebSearchConfig(
            enabled = true,
            provider = WebProviderIds.SEARXNG,
            baseUrl = "https://searx.example.com/",
        )
        val response = client(transport).search("上海 天气", null, config)

        val req = transport.requests.single()
        assertEquals("GET", req.method)
        assertTrue(req.url.startsWith("https://searx.example.com/search?q="))
        assertTrue(req.url.contains("format=json"))
        assertTrue(req.url.contains("q=%E4%B8%8A%E6%B5%B7+%E5%A4%A9%E6%B0%94"))
        assertFalse(req.headers.containsKey("Authorization"))

        assertEquals(1, response.results.size)
        assertEquals("2026-12-16T10:00:00", response.results[0].publishedAt)
    }

    @Test
    fun bochaBuildsRequestAndParsesWebPages() = runTest {
        val body = """
            {"code":200,"data":{"webPages":{"value":[
              {"name":"博查结果","url":"https://news.example.cn/1","snippet":"简短","summary":"更完整的摘要","datePublished":"2026-12-17"}
            ]}}}
        """.trimIndent()
        val transport = FakeTransport { jsonResponse(body) }
        val config = WebSearchConfig(
            enabled = true,
            provider = WebProviderIds.BOCHA,
            apiKey = "bocha-" + "key",
        )
        val response = client(transport).search("AI 新闻", 3, config)

        val req = transport.requests.single()
        assertEquals("POST", req.method)
        assertEquals("https://api.bochaai.com/v1/web-search", req.url)
        assertEquals("Bearer bocha-key", req.headers["Authorization"])
        assertTrue(req.body!!.contains("\"count\":3"))
        assertTrue(req.body!!.contains("\"summary\":true"))

        assertEquals("bocha", response.provider)
        assertEquals("博查结果", response.results[0].title)
        assertEquals("更完整的摘要", response.results[0].snippet)
        assertEquals("2026-12-17", response.results[0].publishedAt)
    }

    @Test
    fun bochaErrorCodeInsideHttp200SurfacesMessage() = runTest {
        val transport = FakeTransport { jsonResponse("""{"code":403,"msg":"余额不足"}""") }
        val config = WebSearchConfig(enabled = true, provider = WebProviderIds.BOCHA, apiKey = "k")
        try {
            client(transport).search("q", 3, config)
            fail("expected WebToolException")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("余额不足"))
        }
    }

    @Test
    fun emptyResultsReturnEmptyResponse() = runTest {
        val transport = FakeTransport { jsonResponse("""{"results":[]}""") }
        val response = client(transport).search("nothing", 3, tavilyConfig)
        assertTrue(response.results.isEmpty())
        assertEquals("nothing", response.query)
    }

    @Test
    fun nonJsonBodyThrowsParseMessageWithoutRetry() = runTest {
        val transport = FakeTransport { jsonResponse("<html>blocked</html>") }
        try {
            client(transport).search("q", 3, tavilyConfig)
            fail("expected WebToolException")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("无法解析"))
        }
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun authErrorIsRetriedOnceThenMapsTo401Message() = runTest {
        val transport = FakeTransport { jsonResponse("""{"error":"bad key"}""", code = 401) }
        val sleeps = mutableListOf<Long>()
        try {
            client(transport, sleeps).search("q", 3, tavilyConfig)
            fail("expected WebToolException")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("鉴权失败"))
            assertTrue(e.message!!.contains("401"))
            assertTrue(e.message!!.contains("API Key"))
        }
        // 任何请求失败都重试一次：401 也先重试，仍是 401 才报错。
        assertEquals(2, transport.requests.size)
        assertEquals(1, sleeps.size)
    }

    @Test
    fun rateLimitRetriesOnceThenSucceeds() = runTest {
        var calls = 0
        val transport = FakeTransport {
            calls++
            if (calls == 1) {
                jsonResponse("rate limited", code = 429)
            } else {
                jsonResponse("""{"results":[{"title":"ok","url":"https://ok.example.com","content":"done"}]}""")
            }
        }
        val sleeps = mutableListOf<Long>()
        val response = client(transport, sleeps).search("q", 3, tavilyConfig)
        assertEquals(1, response.results.size)
        assertEquals(2, transport.requests.size)
        assertEquals(listOf(WebSearchClient.RETRY_DELAY_MS), sleeps)
    }

    @Test
    fun rateLimitPersistingReports429AfterOneRetry() = runTest {
        val transport = FakeTransport { jsonResponse("slow down", code = 429) }
        val sleeps = mutableListOf<Long>()
        try {
            client(transport, sleeps).search("q", 3, tavilyConfig)
            fail("expected WebToolException")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("限流"))
            assertTrue(e.message!!.contains("429"))
        }
        assertEquals(2, transport.requests.size)
        assertEquals(1, sleeps.size)
    }

    @Test
    fun serverErrorRetriesOnceThenReports5xx() = runTest {
        val transport = FakeTransport { jsonResponse("boom", code = 503) }
        try {
            client(transport).search("q", 3, tavilyConfig)
            fail("expected WebToolException")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("暂时不可用"))
            assertTrue(e.message!!.contains("503"))
        }
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun timeoutAndIoFailureRetryOnceThenReportNetworkMessage() = runTest {
        var calls = 0
        val transport = FakeTransport {
            calls++
            throw IOException("timeout $calls")
        }
        val sleeps = mutableListOf<Long>()
        try {
            client(transport, sleeps).search("q", 3, tavilyConfig.copy(timeoutSec = 15))
            fail("expected WebToolException")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("网络不可用或超时"))
            assertTrue(e.message!!.contains("15s"))
        }
        assertEquals(2, transport.requests.size)
        assertEquals(1, sleeps.size)
    }

    @Test
    fun validationErrorsCoverDisabledMissingKeyAndSearxngBaseUrl() = runTest {
        val transport = FakeTransport { error("should not be called") }

        try {
            client(transport).search("q", 3, tavilyConfig.copy(enabled = false))
            fail("expected disabled error")
        } catch (e: WebToolException) {
            assertEquals(MSG_WEB_DISABLED, e.message)
        }

        try {
            client(transport).search("q", 3, tavilyConfig.copy(apiKey = "  "))
            fail("expected missing key error")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("尚未配置"))
            assertTrue(e.message!!.contains("API Key"))
        }

        try {
            client(transport).search("q", 3, WebSearchConfig(enabled = true, provider = WebProviderIds.SEARXNG))
            fail("expected missing base url error")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("SearXNG"))
        }

        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun resultsAreNormalizedDedupedAndLimited() {
        val longSnippet = "字".repeat(400)
        val raw = listOf(
            WebSearchResult("一", "https://a.example.com/p?utm_source=x&id=1", longSnippet),
            WebSearchResult("重复", "https://a.example.com/p/?id=1", "dup"),
            WebSearchResult("二", "javascript:alert(1)", "bad"),
            WebSearchResult("三", "https://b.example.com/", "  a \n  b  "),
            WebSearchResult("四", "https://c.example.com/", "c"),
        )
        val results = normalizeResults(raw, 2)
        assertEquals(2, results.size)
        assertEquals("https://a.example.com/p?id=1", results[0].url)
        assertTrue(results[0].snippet.length <= 300)
        assertTrue(results[0].snippet.endsWith("…"))
        assertEquals("https://b.example.com/", results[1].url)
        assertEquals("a b", results[1].snippet)
    }

    @Test
    fun cancellationPropagatesToTransport() = runTest {
        val transport = FakeTransport { awaitCancellation() }
        val job = launch {
            try {
                client(transport).search("q", 3, tavilyConfig)
            } catch (_: Exception) {
                // 取消即符合预期
            }
        }
        // 让挂起真正进入传输层
        kotlinx.coroutines.yield()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(1, transport.requests.size)
    }

    private val duckFixture = """
        <html><body>
        <div class="result results_links web-result">
          <h2 class="result__title">
            <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fpage%3Fa%3D1&amp;rut=abc">示例 <b>结果</b></a>
          </h2>
          <a class="result__snippet" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fpage%3Fa%3D1&amp;rut=abc">这是 <b>摘要</b> 内容</a>
        </div>
        <div class="result">
          <a class="result__a" href="https://direct.example.org/news">Direct Result</a>
          <a class="result__snippet" href="https://direct.example.org/news">Direct snippet</a>
        </div>
        <div class="result">
          <a class="result__a" href="https://duckduckgo.com/y.js?ad_domain=foo.com">Sponsored</a>
        </div>
        </body></html>
    """.trimIndent()

    @Test
    fun duckDuckGoBuildsFormPostAndParsesHtmlResults() = runTest {
        val transport = FakeTransport { htmlResponse(duckFixture, contentType = "text/html; charset=utf-8") }
        val config = WebSearchConfig(enabled = true, provider = WebProviderIds.DUCKDUCKGO)
        val response = client(transport).search("上海 天气", 3, config)

        val req = transport.requests.single()
        assertEquals("POST", req.method)
        assertEquals("https://html.duckduckgo.com/html/", req.url)
        assertEquals("application/x-www-form-urlencoded; charset=utf-8", req.contentType)
        assertEquals("q=%E4%B8%8A%E6%B5%B7+%E5%A4%A9%E6%B0%94&kl=wt-wt", req.body)
        assertFalse(req.headers.containsKey("Authorization"))

        assertEquals("duckduckgo", response.provider)
        assertEquals(2, response.results.size)
        assertEquals("示例 结果", response.results[0].title)
        assertEquals("https://example.com/page?a=1", response.results[0].url)
        assertEquals("这是 摘要 内容", response.results[0].snippet)
        assertEquals("Direct Result", response.results[1].title)
        assertEquals("https://direct.example.org/news", response.results[1].url)
    }

    @Test
    fun duckDuckGoSupportsCustomMirrorBaseUrl() = runTest {
        val transport = FakeTransport { htmlResponse(duckFixture, contentType = "text/html") }
        val config = WebSearchConfig(
            enabled = true,
            provider = WebProviderIds.DUCKDUCKGO,
            baseUrl = "https://ddg.mirror.example/",
        )
        val response = client(transport).search("q", 2, config)
        assertEquals("https://ddg.mirror.example/html/", transport.requests.single().url)
        assertEquals(2, response.results.size)
    }

    @Test
    fun duckDuckGoChallengePageAnd202GiveClearBlockedMessage() = runTest {
        val challenge = FakeTransport {
            htmlResponse("<html><body><div class=\"anomaly-modal\">verify</div></body></html>", contentType = "text/html")
        }
        try {
            client(challenge).search(
                "q",
                3,
                WebSearchConfig(enabled = true, provider = WebProviderIds.DUCKDUCKGO),
            )
            fail("expected challenge error")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("DuckDuckGo"))
            assertTrue(e.message!!.contains("风控"))
        }
        assertEquals(1, challenge.requests.size)

        var calls = 0
        val retryThenOk = FakeTransport {
            calls++
            if (calls == 1) htmlResponse("", code = 202, contentType = "text/html")
            else htmlResponse(duckFixture, contentType = "text/html; charset=utf-8")
        }
        val sleeps = mutableListOf<Long>()
        val ok = client(retryThenOk, sleeps).search(
            "q",
            3,
            WebSearchConfig(enabled = true, provider = WebProviderIds.DUCKDUCKGO),
        )
        assertEquals(2, ok.results.size)
        assertEquals(2, retryThenOk.requests.size)
        assertEquals(listOf(WebSearchClient.RETRY_DELAY_MS), sleeps)

        val alwaysBlocked = FakeTransport { htmlResponse("", code = 202, contentType = "text/html") }
        try {
            client(alwaysBlocked).search(
                "q",
                3,
                WebSearchConfig(enabled = true, provider = WebProviderIds.DUCKDUCKGO),
            )
            fail("expected 202 error")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("DuckDuckGo"))
            assertTrue(e.message!!.contains("202"))
        }
        assertEquals(2, alwaysBlocked.requests.size)
    }

    private val bingFixture = """
        <html><body><ol id="b_results">
        <li class="b_algo" data-id iid=SERP.1>
          <h2><a target="_blank" href="https://www.bing.com/ck/a?!&amp;&amp;p=abc&amp;u=a1aHR0cHM6Ly9leGFtcGxlLmNvbS9wYWdlP2E9MQ&amp;ntb=1">示例 <b>结果</b></a></h2>
          <div class="b_caption"><p class="b_lineclamp2">这是 <b>摘要</b> 内容&nbsp;更多</p></div>
        </li>
        <li class="b_algo">
          <h2><a href="https://direct.example.org/news">Direct Result</a></h2>
          <p>Direct snippet</p>
        </li>
        <li class="b_algo">
          <h2><a href="https://www.bing.com/images/search?q=test">Bing Images</a></h2>
          <p>站内链接不应返回</p>
        </li>
        <li class="b_algo">
          <h2><a href="https://www.bing.com/ck/a?!&amp;p=x&amp;u=a1aHR0cHM6Ly9uZXdzLmV4YW1wbGUuY24vMjAyNi8xMi8yMS9haQ&amp;ntb=1">No Snippet</a></h2>
        </li>
        </ol></body></html>
    """.trimIndent()

    @Test
    fun bingBuildsGetRequestAndParsesHtmlResults() = runTest {
        val transport = FakeTransport { htmlResponse(bingFixture, contentType = "text/html; charset=utf-8") }
        val config = WebSearchConfig(enabled = true, provider = WebProviderIds.BING)
        val response = client(transport).search("上海 天气", 3, config)

        val req = transport.requests.single()
        assertEquals("GET", req.method)
        assertEquals(
            "https://www.bing.com/search?q=%E4%B8%8A%E6%B5%B7+%E5%A4%A9%E6%B0%94&count=3&setlang=zh-CN",
            req.url,
        )
        assertFalse(req.headers.containsKey("Authorization"))

        assertEquals("bing", response.provider)
        assertEquals(3, response.results.size)
        assertEquals("示例 结果", response.results[0].title)
        // ck/a 跳转里的 u=a1<base64url> 还原为真实目标地址
        assertEquals("https://example.com/page?a=1", response.results[0].url)
        assertEquals("这是 摘要 内容 更多", response.results[0].snippet)
        assertEquals("Direct Result", response.results[1].title)
        assertEquals("https://direct.example.org/news", response.results[1].url)
        assertEquals("Direct snippet", response.results[1].snippet)
        // 站内图片搜索链接被过滤，无摘要的结果保留空摘要
        assertEquals("No Snippet", response.results[2].title)
        assertEquals("https://news.example.cn/2026/12/21/ai", response.results[2].url)
        assertEquals("", response.results[2].snippet)
    }

    @Test
    fun bingSupportsCustomMirrorBaseUrl() = runTest {
        val transport = FakeTransport { htmlResponse(bingFixture, contentType = "text/html") }
        val config = WebSearchConfig(
            enabled = true,
            provider = WebProviderIds.BING,
            baseUrl = "https://cn.bing.com/",
        )
        val response = client(transport).search("q", 2, config)
        val req = transport.requests.single()
        assertTrue(req.url.startsWith("https://cn.bing.com/search?q=q&count=2"))
        assertEquals(2, response.results.size)
    }

    @Test
    fun bingChallengePageAnd403GiveClearBlockedMessage() = runTest {
        val challenge = FakeTransport {
            htmlResponse(
                "<html><body><div>Please solve the captcha to continue</div></body></html>",
                contentType = "text/html",
            )
        }
        try {
            client(challenge).search("q", 3, WebSearchConfig(enabled = true, provider = WebProviderIds.BING))
            fail("expected challenge error")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("Bing"))
            assertTrue(e.message!!.contains("风控"))
        }
        assertEquals(1, challenge.requests.size)

        val forbidden = FakeTransport { htmlResponse("blocked", code = 403, contentType = "text/html") }
        try {
            client(forbidden).search("q", 3, WebSearchConfig(enabled = true, provider = WebProviderIds.BING))
            fail("expected 403 error")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("Bing"))
            assertTrue(e.message!!.contains("403"))
        }
        // 任意 HTTP 失败都会先重试一次，403 也一样。
        assertEquals(2, forbidden.requests.size)

        // 429 与其它后端一致：自动重试一次后成功
        var calls = 0
        val retryThenOk = FakeTransport {
            calls++
            if (calls == 1) htmlResponse("slow down", code = 429, contentType = "text/html")
            else htmlResponse(bingFixture, contentType = "text/html; charset=utf-8")
        }
        val sleeps = mutableListOf<Long>()
        val ok = client(retryThenOk, sleeps).search(
            "q",
            3,
            WebSearchConfig(enabled = true, provider = WebProviderIds.BING),
        )
        assertEquals(3, ok.results.size)
        assertEquals(2, retryThenOk.requests.size)
        assertEquals(listOf(WebSearchClient.RETRY_DELAY_MS), sleeps)
    }
}