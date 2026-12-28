// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebToolsTest {

    private val enabledConfig = WebSearchConfig(
        enabled = true,
        provider = WebProviderIds.TAVILY,
        apiKey = "tvly-" + "test",
        maxResults = 5,
        fetchMaxChars = 8000,
    )

    private fun toolsWith(
        config: WebSearchConfig,
        transport: HttpTransport,
        resolver: HostResolver = fakeResolver("example.com" to "93.184.216.34"),
    ): WebTools = WebTools(configProvider = { config }, transport = transport, resolver = resolver)

    private fun textOf(result: com.pencilcore.vapor.core.AgentToolResult<*>): String =
        (result.content.first() as com.pencilcore.vapor.core.TextContent).text

    @Test
    fun searchToolFormatsResultsAndHonorsMaxResults() = runTest {
        val body = """
            {"results":[
              {"title":"结果一","url":"https://a.example.com/1","content":"简介一","published_date":"2026-12-17"},
              {"title":"结果二","url":"https://b.example.com/2","content":"简介二"},
              {"title":"结果三","url":"https://c.example.com/3","content":"简介三"}
            ]}
        """.trimIndent()
        val transport = FakeTransport { jsonResponse(body) }
        val tools = toolsWith(enabledConfig, transport)

        val result = tools.searchTool.execute(
            "call-1",
            buildJsonObject {
                put("query", "上海 天气")
                put("max_results", 2)
            },
            null,
            null,
        )

        assertFalse(result.isError)
        val text = textOf(result)
        assertTrue(text.startsWith("Search results for \"上海 天气\" (tavily):"))
        assertTrue(text.contains("1. 结果一"))
        assertTrue(text.contains("   https://a.example.com/1"))
        assertTrue(text.contains("2026-12-17 · 简介一"))
        assertTrue(text.contains("2. 结果二"))
        assertFalse(text.contains("结果三"))
        assertTrue(transport.requests.single().body!!.contains("\"max_results\":2"))

        val details = result.details as JsonObject
        assertEquals("tavily", (details["provider"] as JsonPrimitive).contentOrNull)
        assertEquals("2", (details["resultCount"] as JsonPrimitive).contentOrNull)
    }

    @Test
    fun searchToolUsesConfiguredDefaultMaxResults() = runTest {
        val body = (1..6).joinToString(",", prefix = """{"results":[""", postfix = "]}") { i ->
            """{"title":"r$i","url":"https://e$i.example.com/","content":"s$i"}"""
        }
        val transport = FakeTransport { jsonResponse(body) }
        val tools = toolsWith(enabledConfig.copy(maxResults = 3), transport)
        val result = tools.searchTool.execute(
            "call-1",
            buildJsonObject { put("query", "新闻") },
            null,
            null,
        )
        assertFalse(result.isError)
        val text = textOf(result)
        assertTrue(text.contains("3. r3"))
        assertFalse(text.contains("4. r4"))
        assertTrue(transport.requests.single().body!!.contains("\"max_results\":3"))
    }

    @Test
    fun searchToolEmptyResultsGiveGuidance() = runTest {
        val transport = FakeTransport { jsonResponse("""{"results":[]}""") }
        val result = toolsWith(enabledConfig, transport).searchTool.execute(
            "call-1",
            buildJsonObject { put("query", "非常冷门的关键词") },
            null,
            null,
        )
        assertFalse(result.isError)
        val text = textOf(result)
        assertTrue(text.contains("No web results for"))
        assertTrue(text.contains("Try shorter or English keywords"))
    }

    @Test
    fun searchToolOutputIsTruncatedToBudget() = runTest {
        val body = (1..10).joinToString(",", prefix = """{"results":[""", postfix = "]}") { i ->
            """{"title":"${"标".repeat(80)}$i","url":"https://site$i.example.com/path/$i","content":"${"摘".repeat(280)}"}"""
        }
        val transport = FakeTransport { jsonResponse(body) }
        val tools = toolsWith(enabledConfig.copy(maxResults = 10), transport)
        val result = tools.searchTool.execute(
            "call-1",
            buildJsonObject { put("query", "长输出") },
            null,
            null,
        )
        assertFalse(result.isError)
        val text = textOf(result)
        assertTrue(text.length <= WebTools.MAX_OUTPUT_CHARS)
        assertTrue(text.contains("results truncated"))
    }

    @Test
    fun searchToolReportsDisabledAndMissingConfigAndBadArgs() = runTest {
        val transport = FakeTransport { jsonResponse("{}") }

        val disabled = toolsWith(enabledConfig.copy(enabled = false), transport).searchTool.execute(
            "c1", buildJsonObject { put("query", "q") }, null, null,
        )
        assertTrue(disabled.isError)
        assertTrue(textOf(disabled).contains("尚未开启"))

        val missingKey = toolsWith(enabledConfig.copy(apiKey = ""), transport).searchTool.execute(
            "c2", buildJsonObject { put("query", "q") }, null, null,
        )
        assertTrue(missingKey.isError)
        assertTrue(textOf(missingKey).contains("API Key"))

        val noQuery = toolsWith(enabledConfig, transport).searchTool.execute(
            "c3", buildJsonObject {}, null, null,
        )
        assertTrue(noQuery.isError)
        assertTrue(textOf(noQuery).contains("需要 query"))

        val tooLong = toolsWith(enabledConfig, transport).searchTool.execute(
            "c4", buildJsonObject { put("query", "x".repeat(201)) }, null, null,
        )
        assertTrue(tooLong.isError)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun searchToolSurfacesBackendErrorAsText() = runTest {
        val transport = FakeTransport { jsonResponse("bad key", code = 401) }
        val result = toolsWith(enabledConfig, transport).searchTool.execute(
            "c1", buildJsonObject { put("query", "q") }, null, null,
        )
        assertTrue(result.isError)
        assertTrue(textOf(result).contains("鉴权失败"))
    }

    @Test
    fun testConnectionIgnoresEnabledFlagButValidatesKey() = runTest {
        val body = """{"results":[{"title":"ok","url":"https://ok.example.com","content":"x"}]}"""
        val transport = FakeTransport { jsonResponse(body) }
        val tools = toolsWith(enabledConfig.copy(enabled = false), transport)
        val response = tools.testConnection(enabledConfig.copy(enabled = false))
        assertEquals(1, response.results.size)
        assertEquals(1, transport.requests.size)

        try {
            tools.testConnection(enabledConfig.copy(apiKey = ""))
            org.junit.Assert.fail("expected WebToolException")
        } catch (e: WebToolException) {
            assertTrue(e.message!!.contains("API Key"))
        }
    }

    @Test
    fun fetchToolFormatsTitleUrlContentAndTruncates() = runTest {
        val html = """
            <html><head><title>示例页面</title></head>
            <body><script>bad()</script><p>${"正".repeat(2000)}</p></body></html>
        """.trimIndent()
        val transport = FakeTransport { htmlResponse(html, finalUrl = "https://example.com/page") }
        val tools = toolsWith(enabledConfig.copy(fetchMaxChars = 1000), transport)

        val result = tools.fetchTool.execute(
            "call-1",
            buildJsonObject {
                put("url", "https://example.com/page")
                put("max_chars", 1000)
            },
            null,
            null,
        )

        assertFalse(result.isError)
        val text = textOf(result)
        assertTrue(text.startsWith("Title: 示例页面\nURL: https://example.com/page\nContent:\n正"))
        assertTrue(text.contains("(truncated, total"))
        assertFalse(text.contains("bad()"))
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals(false, request.followRedirects)
        assertEquals(WebSearchConfig.FETCH_MAX_BYTES, request.maxBytes)
        val details = result.details as JsonObject
        assertEquals("true", (details["truncated"] as JsonPrimitive).contentOrNull)
    }

    @Test
    fun fetchToolBlocksLocalhostAndUnsupportedTypesAndErrors() = runTest {
        val transport = FakeTransport { htmlResponse("<html><body>should not read</body></html>") }
        val tools = toolsWith(enabledConfig, transport)

        val local = tools.fetchTool.execute(
            "c1", buildJsonObject { put("url", "http://127.0.0.1:80/.git/config") }, null, null,
        )
        assertTrue(local.isError)
        assertTrue(textOf(local).contains("内网") || textOf(local).contains("80 / 443"))
        assertTrue(transport.requests.isEmpty())

        val disabled = toolsWith(enabledConfig.copy(enabled = false), transport).fetchTool.execute(
            "c2", buildJsonObject { put("url", "https://example.com/") }, null, null,
        )
        assertTrue(disabled.isError)
        assertTrue(textOf(disabled).contains("尚未开启"))

        val pdfTools = toolsWith(
            enabledConfig,
            FakeTransport { htmlResponse("%PDF", contentType = "application/pdf", finalUrl = "https://example.com/a.pdf") },
        )
        val pdf = pdfTools.fetchTool.execute(
            "c3", buildJsonObject { put("url", "https://example.com/a.pdf") }, null, null,
        )
        assertTrue(pdf.isError)
        assertTrue(textOf(pdf).contains("不支持的内容类型"))
    }

    @Test
    fun fetchFollowsPublicRedirectAndRejectsRedirectToPrivateHost() = runTest {
        val publicTransport = FakeTransport { req ->
            when (req.url) {
                "https://example.com/start" -> htmlResponse(
                    "",
                    code = 302,
                    headers = mapOf("location" to "/next"),
                    finalUrl = "https://example.com/start",
                )
                else -> htmlResponse(
                    "<html><head><title>Next</title></head><body><p>到达</p></body></html>",
                    finalUrl = "https://example.com/next",
                )
            }
        }
        val tools = toolsWith(enabledConfig, publicTransport)
        val ok = tools.fetchTool.execute(
            "c1", buildJsonObject { put("url", "https://example.com/start") }, null, null,
        )
        assertFalse(ok.isError)
        assertTrue(textOf(ok).contains("到达"))
        assertEquals(2, publicTransport.requests.size)
        assertEquals("https://example.com/next", publicTransport.requests[1].url)

        val evilTransport = FakeTransport {
            htmlResponse("", code = 302, headers = mapOf("location" to "http://127.0.0.1/secret"))
        }
        val blocked = toolsWith(enabledConfig, evilTransport).fetchTool.execute(
            "c2", buildJsonObject { put("url", "https://example.com/start") }, null, null,
        )
        assertTrue(blocked.isError)
        assertTrue(textOf(blocked).contains("本机或内网"))
        assertEquals(1, evilTransport.requests.size)
    }

    @Test
    fun searchToolDescriptionDefersToDedicatedApps() {
        val description = toolsWith(enabledConfig, FakeTransport { jsonResponse("{}") }).searchTool.description
        assertTrue(description.contains("general lookups only"))
        assertTrue(description.contains("specific installed phone app"))
        assertTrue(description.contains("go through that app's UI first"))
    }

    @Test
    fun fetchReports404AndBodyTruncation() = runTest {
        val notFound = toolsWith(
            enabledConfig,
            FakeTransport { htmlResponse("missing", code = 404) },
        ).fetchTool.execute("c1", buildJsonObject { put("url", "https://example.com/x") }, null, null)
        assertTrue(notFound.isError)
        assertTrue(textOf(notFound).contains("HTTP 404"))

        val big = toolsWith(
            enabledConfig,
            FakeTransport { htmlResponse("<html><body>短</body></html>", bodyTruncated = true, finalUrl = "https://example.com/big") },
        ).fetchTool.execute("c2", buildJsonObject { put("url", "https://example.com/big") }, null, null)
        assertFalse(big.isError)
        assertTrue(textOf(big).contains("body truncated at 2 MB"))
    }

    @Test
    fun searchToolCleansConversationalQueryBeforeSending() = runTest {
        val body = """{"results":[{"title":"ok","url":"https://ok.example.com","content":"x"}]}"""
        val transport = FakeTransport { jsonResponse(body) }
        val result = toolsWith(enabledConfig, transport).searchTool.execute(
            "call-1",
            buildJsonObject { put("query", "请问帮我搜一下上海迪士尼门票多少钱？") },
            null,
            null,
        )
        assertFalse(result.isError)
        assertTrue(transport.requests.single().body!!.contains("\"query\":\"上海迪士尼门票\""))
        assertTrue(textOf(result).startsWith("Search results for \"上海迪士尼门票\""))
    }

    @Test
    fun searchToolRejectsOverlongOrFillerOnlyQueryWithRewriteHint() = runTest {
        val transport = FakeTransport { jsonResponse("{}") }
        val tools = toolsWith(enabledConfig, transport)

        val tooLong = tools.searchTool.execute(
            "call-1",
            buildJsonObject { put("query", "上海迪士尼门票价格".repeat(15)) },
            null,
            null,
        )
        assertTrue(tooLong.isError)
        assertTrue(textOf(tooLong).contains("搜索词太长"))
        assertTrue(textOf(tooLong).contains("重写"))

        val fillerOnly = tools.searchTool.execute(
            "call-2",
            buildJsonObject { put("query", "请问一下") },
            null,
            null,
        )
        assertTrue(fillerOnly.isError)
        assertTrue(textOf(fillerOnly).contains("需要 query"))
        assertTrue(transport.requests.isEmpty())
    }
}