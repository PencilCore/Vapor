// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.bridge

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

class VaporCdpServerTest {
    private class FakeHost : CdpHost {
        val pages = mutableListOf(
            CdpPageInfo("tab-1", "必应搜索", "https://cn.bing.com/search?q=vapor"),
            CdpPageInfo("tab-2", "新标签页", "about:blank"),
        )
        val calls = mutableListOf<Triple<String, String, JsonObject>>()

        override suspend fun pages(): List<CdpPageInfo> = pages.toList()

        override suspend fun dispatch(pageId: String, method: String, params: JsonObject): JsonObject {
            calls.add(Triple(pageId, method, params))
            return when (method) {
                "Runtime.evaluate" -> buildJsonObject {
                    put(
                        "result",
                        buildJsonObject {
                            put("type", "number")
                            put("value", 42)
                        },
                    )
                }
                "Page.navigate" -> buildJsonObject { put("frameId", "vapor-frame-1") }
                else -> throw CdpException(-32601, "Method not implemented: $method")
            }
        }
    }

    private class ProbeListener : WebSocket.Listener {
        val queue = LinkedBlockingQueue<String>()
        val backlog = ArrayDeque<String>()
        private val text = StringBuilder()

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            text.append(data)
            if (last) {
                queue.offer(text.toString())
                text.setLength(0)
            }
            return null.also { webSocket.request(1) }
        }

        override fun onOpen(webSocket: WebSocket) {
            webSocket.request(1)
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            queue.offer("ERROR:" + error.message)
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var host: FakeHost
    private lateinit var server: VaporCdpServer
    private var port = 0
    private val http: HttpClient = HttpClient.newHttpClient()

    @Before
    fun setUp() {
        host = FakeHost()
        server = VaporCdpServer(host, token = "test-token", preferredPort = 0)
        port = server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun get(path: String): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path")).GET().build()
        return http.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private fun connect(path: String): Pair<WebSocket, ProbeListener> {
        val listener = ProbeListener()
        val ws = http.newWebSocketBuilder()
            .buildAsync(URI.create("ws://127.0.0.1:$port$path"), listener)
            .get(5, TimeUnit.SECONDS)
        return ws to listener
    }

    private fun awaitMessage(listener: ProbeListener, timeoutMs: Long = 4000, predicate: (String) -> Boolean): String {
        val hit = listener.backlog.firstOrNull(predicate)
        if (hit != null) {
            listener.backlog.remove(hit)
            return hit
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
            val msg = listener.queue.poll(remaining, TimeUnit.MILLISECONDS) ?: break
            if (predicate(msg)) return msg
            listener.backlog.addLast(msg)
        }
        throw AssertionError("timeout waiting for websocket message")
    }

    @Test
    fun httpDiscoveryRequiresTokenAndListsPages() {
        assertEquals(401, get("/json/version").statusCode())
        val version = get("/json/version?token=test-token")
        assertEquals(200, version.statusCode())
        val versionObj = json.parseToJsonElement(version.body()).jsonObject
        assertEquals("Vapor/0.3 (Android WebView)", versionObj["Browser"]?.jsonPrimitive?.contentOrNull)
        assertTrue(versionObj["webSocketDebuggerUrl"]!!.jsonPrimitive.content.contains("/devtools/browser?token=test-token"))

        val list = get("/json/list?token=test-token")
        assertEquals(200, list.statusCode())
        val pages = json.parseToJsonElement(list.body()).jsonArray
        assertEquals(2, pages.size)
        assertEquals("tab-1", pages[0].jsonObject["id"]?.jsonPrimitive?.contentOrNull)
        assertTrue(pages[0].jsonObject["webSocketDebuggerUrl"]!!.jsonPrimitive.content.contains("/devtools/page/tab-1?token=test-token"))

        // 也可以走 Header 鉴权
        val headerReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/json/version"))
            .header("X-Vapor-Token", "test-token").GET().build()
        assertEquals(200, http.send(headerReq, HttpResponse.BodyHandlers.ofString()).statusCode())
    }

    @Test
    fun pageSocketDispatchesCommandsToTheScopedPage() {
        val (ws, listener) = connect("/devtools/page/tab-1?token=test-token")
        ws.sendText("""{"id":1,"method":"Runtime.evaluate","params":{"expression":"1+1","returnByValue":true}}""", true).get(3, TimeUnit.SECONDS)
        val msg = awaitMessage(listener) { it.contains("\"id\":1") }
        val obj = json.parseToJsonElement(msg).jsonObject
        val result = obj["result"]!!.jsonObject["result"]!!.jsonObject
        assertEquals("number", result["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("42", result["value"]?.jsonPrimitive?.contentOrNull)
        assertEquals(1, host.calls.size)
        assertEquals("tab-1", host.calls[0].first)
        assertEquals("Runtime.evaluate", host.calls[0].second)

        // 未知方法返回 -32601
        ws.sendText("""{"id":2,"method":"SystemInfo.getInfo","params":{}}""", true).get(3, TimeUnit.SECONDS)
        val errMsg = awaitMessage(listener) { it.contains("\"id\":2") }
        assertEquals("-32601", json.parseToJsonElement(errMsg).jsonObject["error"]!!.jsonObject["code"]!!.jsonPrimitive.contentOrNull)
        ws.abort()
    }

    @Test
    fun browserSocketAttachesTargetsAndRoutesFlatSessions() {
        host.pages.removeAt(1)
        val (ws, listener) = connect("/devtools/browser?token=test-token")

        ws.sendText("""{"id":10,"method":"Target.getTargets"}""", true).get(3, TimeUnit.SECONDS)
        val targetsMsg = awaitMessage(listener) { it.contains("\"id\":10") }
        val infos = json.parseToJsonElement(targetsMsg).jsonObject["result"]!!.jsonObject["targetInfos"]!!.jsonArray
        assertEquals(1, infos.size)
        assertEquals("tab-1", infos[0].jsonObject["targetId"]?.jsonPrimitive?.contentOrNull)

        ws.sendText("""{"id":11,"method":"Target.attachToTarget","params":{"targetId":"tab-1","flatten":true}}""", true).get(3, TimeUnit.SECONDS)
        val attachResp = awaitMessage(listener) { it.contains("\"id\":11") }
        val sessionId = json.parseToJsonElement(attachResp).jsonObject["result"]!!.jsonObject["sessionId"]!!.jsonPrimitive.content
        assertNotNull(sessionId)
        val attachedEvent = awaitMessage(listener) { it.contains("Target.attachedToTarget") }
        assertEquals(sessionId, json.parseToJsonElement(attachedEvent).jsonObject["params"]!!.jsonObject["sessionId"]!!.jsonPrimitive.content)

        // 扁平会话：命令带 sessionId，响应也带同一 sessionId
        ws.sendText("""{"id":12,"sessionId":"$sessionId","method":"Runtime.evaluate","params":{"expression":"1+1"}}""", true).get(3, TimeUnit.SECONDS)
        val evalResp = awaitMessage(listener) { it.contains("\"id\":12") }
        val evalObj = json.parseToJsonElement(evalResp).jsonObject
        assertEquals(sessionId, evalObj["sessionId"]!!.jsonPrimitive.content)
        assertEquals("42", evalObj["result"]!!.jsonObject["result"]!!.jsonObject["value"]!!.jsonPrimitive.contentOrNull)

        // 事件总线 → 已附加会话收到带 sessionId 的事件
        server.events().emit("tab-1", "Page.loadEventFired", buildJsonObject { put("timestamp", 1.5) })
        val eventMsg = awaitMessage(listener) { it.contains("Page.loadEventFired") }
        val eventObj = json.parseToJsonElement(eventMsg).jsonObject
        assertEquals(sessionId, eventObj["sessionId"]!!.jsonPrimitive.content)
        assertFalse(eventMsg.contains("\"id\""))
        ws.abort()
    }

    @Test
    fun pageSocketReceivesOnlyItsOwnEventsAndRejectsBadToken() {
        val (ws, listener) = connect("/devtools/page/tab-2?token=test-token")
        server.events().emit("tab-1", "Page.loadEventFired", buildJsonObject { put("timestamp", 1.0) })
        server.events().emit("tab-2", "Page.frameStartedLoading", buildJsonObject { put("frameId", "f2") })
        val msg = awaitMessage(listener) { it.contains("Page.") }
        assertTrue(msg.contains("Page.frameStartedLoading"))
        assertFalse(msg.contains("Page.loadEventFired"))
        ws.abort()

        val bad = http.newWebSocketBuilder()
            .buildAsync(URI.create("ws://127.0.0.1:$port/devtools/page/tab-1?token=wrong"), ProbeListener())
        val failed = runCatching { bad.get(3, TimeUnit.SECONDS) }.isFailure || bad.isCompletedExceptionally
        assertTrue("WS with wrong token must not connect", failed)
    }
}