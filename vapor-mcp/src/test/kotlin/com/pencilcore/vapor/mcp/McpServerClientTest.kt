// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.mcp

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class McpServerClientTest {
    private class FakeHost : McpServerHost {
        val initCount = AtomicInteger(0)
        val calls = mutableListOf<Pair<String, JsonObject>>()

        override fun serverName(): String = "vapor-test"
        override fun serverVersion(): String = "9.9"
        override fun instructions(): String = "test guide"

        override suspend fun listTools(): List<McpToolDef> = listOf(
            McpToolDef(
                name = "echo",
                description = "Echo back text",
                inputSchema = buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject { put("text", buildJsonObject { put("type", "string") }) })
                },
            ),
            McpToolDef(name = "boom", description = "Always throws", inputSchema = JsonObject(emptyMap())),
        )

        override suspend fun callTool(name: String, arguments: JsonObject, context: McpClientContext): McpCallResult {
            calls.add(name to arguments)
            return when (name) {
                "echo" -> McpCallResult.text("echo:" + (arguments["text"]?.jsonPrimitive?.contentOrNull ?: ""))
                "boom" -> throw IllegalStateException("kaboom")
                else -> McpCallResult.text("unknown tool", isError = true)
            }
        }
    }

    private lateinit var host: FakeHost
    private lateinit var server: McpServer
    private lateinit var client: McpClient
    private var port = 0
    private val token = "secret-token-123"

    @Before
    fun setUp() {
        host = FakeHost()
        server = McpServer(host, token = token, preferredPort = 0, bindAddress = "127.0.0.1")
        port = server.start()
        client = McpClient("http://127.0.0.1:$port/mcp", headers = mapOf("Authorization" to "Bearer $token"))
    }

    @After
    fun tearDown() {
        runCatching { client.close() }
        runCatching { server.close() }
    }

    private fun rawPost(body: String, headers: Map<String, String> = emptyMap()): Triple<Int, Map<String, String>, String> {
        val conn = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Accept", "application/json, text/event-stream")
        for ((k, v) in headers) conn.setRequestProperty(k, v)
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val respHeaders = conn.headerFields.mapValues { it.value.firstOrNull().orEmpty() }
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return Triple(code, respHeaders, text)
    }

    @Test
    fun initializeListAndCallRoundTrip() {
        client.initialize()
        assertNotNull(client.sessionId)
        assertEquals(McpProtocol.LATEST, client.negotiatedVersion)
        assertEquals("vapor-test", client.serverInfo?.get("name")?.jsonPrimitive?.contentOrNull)

        val tools = client.listTools()
        assertEquals(listOf("echo", "boom"), tools.map { it.name })
        assertEquals("Echo back text", tools[0].description)

        val result = client.callTool("echo", buildJsonObject { put("text", "hi") })
        assertFalse(result.isError)
        assertEquals("echo:hi", result.content.first()["text"]?.jsonPrimitive?.contentOrNull)
        assertEquals("echo" to buildJsonObject { put("text", "hi") }, host.calls.last())

        assertTrue(client.ping())
    }

    @Test
    fun toolExceptionIsReportedAsErrorResult() {
        val result = client.callTool("boom")
        assertTrue(result.isError)
        assertTrue(result.content.first()["text"]?.jsonPrimitive?.contentOrNull.orEmpty().contains("kaboom"))
    }

    @Test
    fun wrongOrMissingTokenGets401() {
        val body = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
        val missing = rawPost(body)
        assertEquals(401, missing.first)
        assertTrue(missing.second.keys.any { it.equals("WWW-Authenticate", ignoreCase = true) })
        val wrong = rawPost(body, mapOf("Authorization" to "Bearer nope"))
        assertEquals(401, wrong.first)
    }

    @Test
    fun unknownMethodGetsMethodNotFound() {
        val out = rawPost(
            """{"jsonrpc":"2.0","id":7,"method":"resources/list"}""",
            mapOf("Authorization" to "Bearer $token"),
        )
        assertEquals(200, out.first)
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(out.third).jsonObject
        assertEquals(-32601, obj["error"]!!.jsonObject["code"]!!.jsonPrimitive.contentOrNull?.toInt())
    }

    @Test
    fun sseOnlyClientGetsEventStreamResponse() {
        val init = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}"""
        val out = rawPost(init, mapOf("Authorization" to "Bearer $token", "Accept" to "text/event-stream"))
        assertEquals(200, out.first)
        val ct = out.second.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value.orEmpty()
        assertTrue("content-type=$ct", ct.startsWith("text/event-stream"))
        assertTrue(out.third.startsWith("event: message\ndata: "))
        assertTrue(out.third.contains("\"protocolVersion\":\"2025-06-18\""))
    }

    @Test
    fun notificationGets202AndEvilOriginIs403() {
        val init = rawPost(
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            mapOf("Authorization" to "Bearer $token"),
        )
        assertEquals(202, init.first)
        assertTrue(init.third.isEmpty())

        // HttpURLConnection 会丢弃受限的 Origin 头，这里用 java.net.http 客户端直发。
        val evilReq = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:$port/mcp"))
            .header("Authorization", "Bearer $token")
            .header("Origin", "http://evil.example")
            .header("Content-Type", "application/json")
            .POST(java.net.http.HttpRequest.BodyPublishers.ofString("""{"jsonrpc":"2.0","id":1,"method":"ping"}"""))
            .build()
        val evil = java.net.http.HttpClient.newHttpClient()
            .send(evilReq, java.net.http.HttpResponse.BodyHandlers.discarding())
        assertEquals(403, evil.statusCode())
    }

    @Test
    fun sessionExpiryReinitializesAndRetries() {
        client.initialize()
        val sid = client.sessionId!!
        // 客户端主动 DELETE 结束会话
        val conn = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
        conn.requestMethod = "DELETE"
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Mcp-Session-Id", sid)
        assertEquals(200, conn.responseCode)
        conn.disconnect()
        // 再次 tools/list：服务端 404 → 客户端自动重新 initialize 并重试
        val tools = client.listTools()
        assertEquals(2, tools.size)
        assertTrue(client.sessionId != null && client.sessionId != sid)
    }

    @Test
    fun getOnEndpointIs405() {
        val conn = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.setRequestProperty("Authorization", "Bearer $token")
        assertEquals(405, conn.responseCode)
        conn.disconnect()
    }
}