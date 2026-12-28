// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.bridge

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Vapor 外部 CDP 桥（参考常见 CDP bridge 设计，但跑在 Android 进程内、用自建 WebSocket 服务器）：
 *
 * - `GET /json/version`、`GET /json/list`：服务发现（需要 token，见下）；
 * - `ws://127.0.0.1:<port>/devtools/page/<pageId>?token=...`：单页面作用域的 CDP 子集；
 * - `ws://127.0.0.1:<port>/devtools/browser?token=...`：浏览器级 Target 域 + 扁平会话（sessionId）路由。
 *
 * 说明：Android WebView 没有可被 App 内直连的标准 CDP 端口，本服务器把页面级命令翻译成
 * Vapor [CdpHost] 的 evaluateJavascript / dispatchTouchEvent / 截图 等动作，因此只覆盖常用 CDP 子集，
 * 不保证与 Playwright `connectOverCDP` 的完整 handshake 兼容。
 *
 * 安全：只监听回环地址，且所有请求都必须携带 token（query `token=`、`X-Vapor-Token` 头或 `Authorization: Bearer`）。
 */
class VaporCdpServer(
    private val host: CdpHost,
    private val token: String,
    val preferredPort: Int = DEFAULT_PORT,
    private val bindAddress: String = "127.0.0.1",
) : Closeable {
    private val json = Json { ignoreUnknownKeys = true }
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "vapor-cdp-worker").apply { isDaemon = true } }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val connections = CopyOnWriteArrayList<WsConnection>()
    private val eventBus = CdpEventBus()
    private val eventSubscription = eventBus.subscribe { pageId, method, params -> broadcastEvent(pageId, method, params) }
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null

    /** 实际监听的端口（start() 成功后有效）。 */
    var port: Int = -1
        private set

    /** 供宿主 emit 事件（Page.frameStartedLoading / Page.loadEventFired 等）。 */
    fun events(): CdpEventBus = eventBus

    /** 启动服务器并返回实际端口；端口被占用时从 [preferredPort] 起顺延最多 12 个。 */
    fun start(): Int {
        if (!running.compareAndSet(false, true)) return port
        var bound: ServerSocket? = null
        var lastError: Exception? = null
        val candidates = if (preferredPort <= 0) listOf(0) else (preferredPort until preferredPort + PORT_SCAN).toList()
        for (p in candidates) {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(InetAddress.getByName(bindAddress), p))
                bound = ss
                port = ss.localPort
                break
            } catch (e: Exception) {
                lastError = e
            }
        }
        val ss = bound ?: run {
            running.set(false)
            throw IllegalStateException("CDP 端口绑定失败（$bindAddress:$preferredPort 起）：${lastError?.message}")
        }
        serverSocket = ss
        pool.execute {
            while (running.get()) {
                val socket = try {
                    ss.accept()
                } catch (_: Exception) {
                    if (!running.get()) break else continue
                }
                pool.execute { handleSocket(socket) }
            }
        }
        return port
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        connections.toList().forEach { it.close() }
        runCatching { eventSubscription.close() }
        scope.cancel()
        pool.shutdownNow()
    }

    // ───────────── HTTP / WebSocket 握手 ─────────────

    private data class HttpHead(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
    )

    private fun authorized(head: HttpHead): Boolean {
        if (token.isEmpty()) return true
        if (head.query["token"] == token) return true
        if (head.headers["x-vapor-token"] == token) return true
        return head.headers["authorization"] == "Bearer $token"
    }

    private fun handleSocket(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val head = readHead(input) ?: run { socket.close(); return }
            if (!authorized(head)) {
                writeHttp(output, 401, """{"error":"unauthorized: token required"}""")
                socket.close()
                return
            }
            val isWs = head.headers["upgrade"]?.lowercase() == "websocket"
            if (isWs) {
                val pageId: String?
                val browser: Boolean
                when {
                    head.path == BROWSER_PATH -> { browser = true; pageId = null }
                    head.path.startsWith(PAGE_PATH_PREFIX) -> {
                        browser = false
                        pageId = URLDecoder.decode(head.path.removePrefix(PAGE_PATH_PREFIX), "UTF-8")
                    }
                    else -> {
                        writeHttp(output, 404, """{"error":"unknown websocket endpoint"}""")
                        socket.close()
                        return
                    }
                }
                val key = head.headers["sec-websocket-key"]
                if (key.isNullOrBlank()) {
                    writeHttp(output, 400, """{"error":"missing Sec-WebSocket-Key"}""")
                    socket.close()
                    return
                }
                val accept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1").digest((key + WS_GUID).toByteArray(Charsets.US_ASCII)),
                )
                val response = "HTTP/1.1 101 Switching Protocols\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: $accept\r\n\r\n"
                output.write(response.toByteArray(Charsets.US_ASCII))
                output.flush()
                WsConnection(socket, input, output, browser, pageId).also { it.start() }
                return
            }
            when {
                head.method == "GET" && head.path == "/json/version" -> {
                    val body = buildJsonObject {
                        put("Browser", "Vapor/0.3 (Android WebView)")
                        put("Protocol-Version", "1.3")
                        put("User-Agent", "VaporCdp/0.3")
                        put("V8-Version", "")
                        put("WebKit-Version", "")
                        put("webSocketDebuggerUrl", "ws://$bindAddress:$port$BROWSER_PATH?token=${urlEncode(token)}")
                    }.toString()
                    writeHttp(output, 200, body)
                }
                head.method == "GET" && (head.path == "/json/list" || head.path == "/json") -> {
                    val body = buildJsonArray {
                        val pages = runBlocking { host.pages() }
                        for (p in pages) {
                            add(
                                buildJsonObject {
                                    put("id", p.id)
                                    put("type", "page")
                                    put("title", p.title)
                                    put("url", p.url.ifBlank { "about:blank" })
                                    put("description", "")
                                    put("faviconUrl", "")
                                    put("webSocketDebuggerUrl", "ws://$bindAddress:$port$PAGE_PATH_PREFIX${urlEncode(p.id)}?token=${urlEncode(token)}")
                                },
                            )
                        }
                    }.toString()
                    writeHttp(output, 200, body)
                }
                head.method == "GET" && head.path == "/json/protocol" -> writeHttp(output, 200, "{}")
                else -> writeHttp(output, 404, """{"error":"not found"}""")
            }
            socket.close()
        } catch (_: Exception) {
            runCatching { socket.close() }
        }
    }

    private fun writeHttp(output: OutputStream, code: Int, body: String) {
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            else -> "Error"
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(head.toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    // ───────────── WebSocket 连接 ─────────────

    private inner class WsConnection(
        private val socket: Socket,
        private val input: BufferedInputStream,
        private val output: OutputStream,
        val browser: Boolean,
        val pageId: String?,
    ) {
        private val writeLock = Any()
        private val closed = AtomicBoolean(false)
        private val sessions = ConcurrentHashMap<String, String>() // sessionId → pageId
        private val pageSessions = ConcurrentHashMap<String, String>() // pageId → sessionId

        fun start() {
            connections.add(this)
            pool.execute { readLoop() }
        }

        fun sessionOf(pageId: String): String? = pageSessions[pageId]

        fun pageOfSession(sessionId: String): String? = sessions[sessionId]

        fun attachSession(sessionId: String, pageId: String) {
            sessions[sessionId] = pageId
            pageSessions[pageId] = sessionId
        }

        fun detachSession(sessionId: String) {
            val page = sessions.remove(sessionId) ?: return
            if (pageSessions[page] == sessionId) pageSessions.remove(page)
        }

        fun firstAttachedPage(): String? = pageSessions.keys.firstOrNull()

        fun sendText(text: String) = sendFrame(0x1, text.toByteArray(Charsets.UTF_8))

        private fun sendFrame(opcode: Int, payload: ByteArray) {
            if (closed.get()) return
            synchronized(writeLock) {
                try {
                    val header = ByteArrayOutputStream()
                    header.write(0x80 or (opcode and 0x0f))
                    val len = payload.size
                    when {
                        len < 126 -> header.write(len)
                        len < 65536 -> {
                            header.write(126)
                            header.write((len shr 8) and 0xff)
                            header.write(len and 0xff)
                        }
                        else -> {
                            header.write(127)
                            for (i in 7 downTo 0) header.write(((len.toLong() shr (8 * i)) and 0xff).toInt())
                        }
                    }
                    output.write(header.toByteArray())
                    output.write(payload)
                    output.flush()
                } catch (_: Exception) {
                    close()
                }
            }
        }

        private fun readLoop() {
            val fragment = ByteArrayOutputStream()
            var fragmentOpcode = -1
            try {
                while (!closed.get()) {
                    val frame = readFrame(input) ?: break
                    when (frame.opcode) {
                        0x1, 0x2 -> {
                            if (frame.fin) {
                                if (frame.opcode == 0x1) onClientText(this, String(frame.payload, Charsets.UTF_8))
                            } else {
                                fragment.reset()
                                fragment.write(frame.payload)
                                fragmentOpcode = frame.opcode
                            }
                        }
                        0x0 -> {
                            if (fragmentOpcode >= 0) {
                                fragment.write(frame.payload)
                                if (frame.fin) {
                                    if (fragmentOpcode == 0x1) onClientText(this, fragment.toString(Charsets.UTF_8.name()))
                                    fragment.reset()
                                    fragmentOpcode = -1
                                }
                            }
                        }
                        0x8 -> {
                            sendFrame(0x8, frame.payload)
                            break
                        }
                        0x9 -> sendFrame(0xA, frame.payload)
                        0xA -> Unit
                    }
                }
            } catch (_: Exception) {
            } finally {
                close()
            }
        }

        fun close() {
            if (closed.compareAndSet(false, true)) {
                connections.remove(this)
                runCatching { socket.close() }
            }
        }
    }

    // ───────────── CDP 消息路由 ─────────────

    private fun onClientText(conn: WsConnection, text: String) {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val idEl: JsonElement? = obj["id"]
        val method = obj["method"]?.jsonPrimitive?.contentOrNull ?: return
        val params = (obj["params"] as? JsonObject) ?: JsonObject(emptyMap())
        val requestSessionId = obj["sessionId"]?.jsonPrimitive?.contentOrNull

        scope.launch {
            try {
                if (method.startsWith("Browser.") || method.startsWith("Target.")) {
                    val result = handleBrowserCommand(conn, method, params)
                    sendResult(conn, idEl, result, null)
                    return@launch
                }
                val targetPage = resolvePage(conn, requestSessionId)
                if (targetPage == null) {
                    sendError(conn, idEl, -32000, "No target page: attach a target first or use /devtools/page/<pageId>", requestSessionId)
                    return@launch
                }
                val responseSessionId = if (conn.browser) requestSessionId else null
                val result = host.dispatch(targetPage, method, params)
                sendResult(conn, idEl, result, responseSessionId)
            } catch (e: CdpException) {
                sendError(conn, idEl, e.code, e.message ?: "CDP error", if (conn.browser) requestSessionId else null)
            } catch (e: Exception) {
                sendError(conn, idEl, -32000, e.message ?: e.javaClass.simpleName, if (conn.browser) requestSessionId else null)
            }
        }
    }

    private suspend fun resolvePage(conn: WsConnection, sessionId: String?): String? {
        if (!conn.browser) return conn.pageId
        if (sessionId != null) return conn.pageOfSession(sessionId)
        return conn.firstAttachedPage() ?: host.pages().firstOrNull()?.id
    }

    private suspend fun handleBrowserCommand(conn: WsConnection, method: String, params: JsonObject): JsonObject {
        return when (method) {
            "Browser.getVersion" -> buildJsonObject {
                put("protocolVersion", "1.3")
                put("product", "Vapor/0.3 (Android WebView)")
                put("revision", "")
                put("userAgent", "VaporCdp/0.3")
                put("jsVersion", "0")
            }
            "Target.getTargets" -> {
                val pages = host.pages()
                buildJsonObject {
                    put(
                        "targetInfos",
                        buildJsonArray {
                            for (p in pages) add(targetInfo(p, attached = conn.sessionOf(p.id) != null))
                        },
                    )
                }
            }
            "Target.setDiscoverTargets" -> {
                val discover = params["discover"]?.jsonPrimitive?.booleanOrNull ?: false
                if (discover) {
                    for (p in host.pages()) {
                        conn.sendText(
                            buildJsonObject {
                                put("method", "Target.targetCreated")
                                put("params", buildJsonObject { put("targetInfo", targetInfo(p, attached = false)) })
                            }.toString(),
                        )
                    }
                }
                buildJsonObject {}
            }
            "Target.setAutoAttach" -> {
                val autoAttach = params["autoAttach"]?.jsonPrimitive?.booleanOrNull ?: false
                if (autoAttach) {
                    for (p in host.pages()) {
                        val sessionId = conn.sessionOf(p.id) ?: newSessionId().also { conn.attachSession(it, p.id) }
                        conn.sendText(
                            buildJsonObject {
                                put("method", "Target.attachedToTarget")
                                put(
                                    "params",
                                    buildJsonObject {
                                        put("sessionId", sessionId)
                                        put("targetInfo", targetInfo(p, attached = true))
                                        put("waitingForDebugger", false)
                                    },
                                )
                            }.toString(),
                        )
                    }
                }
                buildJsonObject {}
            }
            "Target.attachToTarget" -> {
                val targetId = params["targetId"]?.jsonPrimitive?.contentOrNull
                    ?: throw CdpException(-32602, "targetId required")
                val page = host.pages().firstOrNull { it.id == targetId }
                    ?: throw CdpException(-32602, "No target with id $targetId")
                val sessionId = conn.sessionOf(page.id) ?: newSessionId().also { conn.attachSession(it, page.id) }
                conn.sendText(
                    buildJsonObject {
                        put("method", "Target.attachedToTarget")
                        put(
                            "params",
                            buildJsonObject {
                                put("sessionId", sessionId)
                                put("targetInfo", targetInfo(page, attached = true))
                                put("waitingForDebugger", false)
                            },
                        )
                    }.toString(),
                )
                buildJsonObject { put("sessionId", sessionId) }
            }
            "Target.detachFromTarget" -> {
                val sessionId = params["sessionId"]?.jsonPrimitive?.contentOrNull
                if (sessionId != null) conn.detachSession(sessionId)
                buildJsonObject {}
            }
            else -> throw CdpException(-32601, "Browser/Target method not implemented: $method")
        }
    }

    private fun newSessionId(): String = "vapor-session-" + UUID.randomUUID().toString().take(8)

    private fun targetInfo(page: CdpPageInfo, attached: Boolean): JsonObject = buildJsonObject {
        put("targetId", page.id)
        put("type", "page")
        put("title", page.title)
        put("url", page.url.ifBlank { "about:blank" })
        put("attached", attached)
        put("canAccessOpener", false)
    }

    private fun sendResult(conn: WsConnection, idEl: JsonElement?, result: JsonObject, sessionId: String?) {
        if (idEl == null) return
        val payload = buildJsonObject {
            put("id", idEl)
            if (sessionId != null) put("sessionId", sessionId)
            put("result", result)
        }
        conn.sendText(payload.toString())
    }

    private fun sendError(conn: WsConnection, idEl: JsonElement?, code: Int, message: String, sessionId: String?) {
        if (idEl == null) return
        val payload = buildJsonObject {
            put("id", idEl)
            if (sessionId != null) put("sessionId", sessionId)
            put(
                "error",
                buildJsonObject {
                    put("code", code)
                    put("message", message)
                },
            )
        }
        conn.sendText(payload.toString())
    }

    private fun broadcastEvent(pageId: String?, method: String, params: JsonObject) {
        for (conn in connections) {
            try {
                if (conn.browser) {
                    val sessionId = pageId?.let { conn.sessionOf(it) } ?: continue
                    val event = buildJsonObject {
                        put("method", method)
                        put("params", params)
                        put("sessionId", sessionId)
                    }
                    conn.sendText(event.toString())
                } else if (pageId == null || conn.pageId == pageId) {
                    val event = buildJsonObject {
                        put("method", method)
                        put("params", params)
                    }
                    conn.sendText(event.toString())
                }
            } catch (_: Exception) {
            }
        }
    }

    // ───────────── RFC6455 帧与 HTTP 头解析 ─────────────

    private data class WsFrame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

    private fun readHead(input: BufferedInputStream): HttpHead? {
        fun readLine(): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
                if (b == '\n'.code) break
                if (b != '\r'.code) buf.write(b)
            }
            return buf.toString(Charsets.UTF_8.name())
        }
        val request = readLine()?.trim().orEmpty()
        if (request.isEmpty()) return null
        val parts = request.split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine() ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val rawTarget = parts[1]
        val qIdx = rawTarget.indexOf('?')
        val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
        val query = HashMap<String, String>()
        if (qIdx >= 0) {
            for (pair in rawTarget.substring(qIdx + 1).split('&')) {
                if (pair.isEmpty()) continue
                val kv = pair.split('=', limit = 2)
                val k = runCatching { URLDecoder.decode(kv[0], "UTF-8") }.getOrDefault(kv[0])
                val v = if (kv.size > 1) runCatching { URLDecoder.decode(kv[1], "UTF-8") }.getOrDefault(kv[1]) else ""
                query[k] = v
            }
        }
        return HttpHead(parts[0].uppercase(), path, query, headers)
    }

    private fun readExact(input: BufferedInputStream, n: Int): ByteArray? {
        if (n < 0) return null
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) return null
            off += r
        }
        return buf
    }

    private fun readFrame(input: BufferedInputStream): WsFrame? {
        val b1 = input.read()
        if (b1 < 0) return null
        val b2 = input.read()
        if (b2 < 0) return null
        val fin = (b1 and 0x80) != 0
        val opcode = b1 and 0x0f
        val masked = (b2 and 0x80) != 0
        var len = (b2 and 0x7f).toLong()
        if (len == 126L) {
            val ext = readExact(input, 2) ?: return null
            len = (((ext[0].toInt() and 0xff) shl 8) or (ext[1].toInt() and 0xff)).toLong()
        } else if (len == 127L) {
            val ext = readExact(input, 8) ?: return null
            var v = 0L
            for (i in 0 until 8) v = (v shl 8) or (ext[i].toLong() and 0xff)
            len = v
        }
        if (len < 0 || len > MAX_FRAME_BYTES) return null
        val mask = if (masked) readExact(input, 4) ?: return null else null
        val payload = if (len > 0) readExact(input, len.toInt()) ?: return null else ByteArray(0)
        if (mask != null) {
            for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        }
        return WsFrame(fin, opcode, payload)
    }

    companion object {
        const val DEFAULT_PORT = 9333
        private const val PORT_SCAN = 12
        private const val MAX_FRAME_BYTES = 16 * 1024 * 1024L
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val BROWSER_PATH = "/devtools/browser"
        private const val PAGE_PATH_PREFIX = "/devtools/page/"
    }
}