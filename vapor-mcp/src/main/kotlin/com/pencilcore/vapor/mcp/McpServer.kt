// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.mcp

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 进程内 MCP Streamable HTTP 服务端（参考 miu-bridge 的形态：单端点 `POST /mcp`、JSON 响应、Bearer token）：
 *
 * - `POST /mcp`：JSON-RPC（initialize / tools/list / tools/call / ping / notifications 等）；
 *   默认回 `application/json`，客户端 `Accept` 只接受 `text/event-stream` 时回单条 SSE；
 * - `DELETE /mcp`：结束会话；`GET /mcp`：405（不提供服务端主动推送流）；
 * - 所有工具调用经一把全局 `Mutex` 串行（同一时刻只跑一个工具调用）；
 * - 鉴权：`Authorization: Bearer <token>` 常量时间比较；`token` 为空时拒绝一切请求；
 * - 只监听构造时给的 [bindAddress]（默认仅回环，由调用方决定是否开放局域网）。
 */
class McpServer(
    private val host: McpServerHost,
    private val token: String,
    val preferredPort: Int = DEFAULT_PORT,
    private val bindAddress: String = "0.0.0.0",
    private val callTimeoutMs: Long = DEFAULT_CALL_TIMEOUT_MS,
    private val maxBodyBytes: Int = DEFAULT_MAX_BODY_BYTES,
) : Closeable {
    private val json = Json { ignoreUnknownKeys = true }
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "vapor-mcp-http").apply { isDaemon = true } }
    private val callMutex = Mutex()
    private val sessions: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null

    /** 实际监听的端口（start() 成功后有效）。 */
    @Volatile
    var port: Int = -1
        private set

    /** 启动服务器并返回实际端口；端口被占用时从 [preferredPort] 起顺延最多 12 个。 */
    fun start(): Int {
        if (!running.compareAndSet(false, true)) return port
        if (token.isBlank()) {
            running.set(false)
            throw IllegalStateException("MCP server token must not be blank")
        }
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
            throw IllegalStateException("MCP 端口绑定失败（$bindAddress:$preferredPort 起）：${lastError?.message}")
        }
        serverSocket = ss
        pool.execute {
            while (running.get()) {
                val socket = try {
                    ss.accept()
                } catch (_: Exception) {
                    if (!running.get()) break else continue
                }
                pool.execute { runCatching { handleSocket(socket) } }
            }
        }
        return port
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        sessions.clear()
        pool.shutdownNow()
    }

    // ───────────── HTTP ─────────────

    private data class HttpHead(val method: String, val path: String, val headers: Map<String, String>)

    private class RpcError(val code: Int, message: String) : Exception(message)

    private fun authorized(head: HttpHead): Boolean {
        val raw = head.headers["authorization"]?.trim().orEmpty()
        if (raw.length <= 7 || !raw.startsWith("Bearer ", ignoreCase = true)) return false
        val provided = raw.substring(7).trim()
        return MessageDigest.isEqual(provided.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))
    }

    /** 防 DNS rebinding：出现 Origin 时只放行本机来源（CLI 客户端通常不带 Origin）。 */
    private fun originAllowed(head: HttpHead): Boolean {
        val origin = head.headers["origin"]?.trim()?.lowercase() ?: return true
        if (origin == "null") return false
        return origin.startsWith("http://localhost") || origin.startsWith("http://127.0.0.1") ||
            origin.startsWith("https://localhost") || origin.startsWith("https://127.0.0.1") ||
            origin.startsWith("http://[::1]") || origin.startsWith("https://[::1]")
    }

    private fun handleSocket(socket: Socket) {
        socket.use { s ->
            s.tcpNoDelay = true
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()
            val head = readHead(input) ?: return
            if (!authorized(head)) {
                writeResponse(output, 401, McpProtocol.JSON, """{"error":"unauthorized"}""".toByteArray(), mapOf("WWW-Authenticate" to "Bearer"))
                return
            }
            if (!originAllowed(head)) {
                writeResponse(output, 403, McpProtocol.JSON, """{"error":"origin not allowed"}""".toByteArray())
                return
            }
            when {
                head.path != ENDPOINT_PATH -> writeResponse(output, 404, McpProtocol.JSON, """{"error":"not found"}""".toByteArray())
                head.method == "GET" -> writeResponse(output, 405, McpProtocol.JSON, """{"error":"SSE stream not supported; use POST /mcp"}""".toByteArray(), mapOf("Allow" to "POST, DELETE"))
                head.method == "DELETE" -> {
                    head.headers["mcp-session-id"]?.let { sessions.remove(it) }
                    writeResponse(output, 200, null, ByteArray(0))
                }
                head.method == "POST" -> handlePost(s, input, output, head)
                else -> writeResponse(output, 405, McpProtocol.JSON, """{"error":"method not allowed"}""".toByteArray(), mapOf("Allow" to "POST, DELETE"))
            }
        }
    }

    private fun handlePost(socket: Socket, input: InputStream, output: OutputStream, head: HttpHead) {
        val contentType = head.headers["content-type"].orEmpty().lowercase()
        if (contentType.isNotBlank() && !contentType.startsWith(McpProtocol.JSON)) {
            writeResponse(output, 415, McpProtocol.JSON, """{"error":"Content-Type must be application/json"}""".toByteArray())
            return
        }
        val body = readBody(input, head.headers)
        if (body == null) {
            writeResponse(output, 413, McpProtocol.JSON, """{"error":"request body too large or malformed"}""".toByteArray())
            return
        }
        val headerSession = head.headers["mcp-session-id"]?.trim()?.takeIf { it.isNotEmpty() }
        if (headerSession != null && headerSession !in sessions) {
            writeResponse(output, 404, McpProtocol.JSON, """{"error":"session not found"}""".toByteArray())
            return
        }
        val accept = head.headers["accept"].orEmpty().lowercase()
        val wantsJson = accept.isBlank() || accept.contains(McpProtocol.JSON) || accept.contains("*/*") || accept.contains("application/*")
        val wantsSse = accept.contains(McpProtocol.SSE)
        if (!wantsJson && !wantsSse) {
            writeResponse(output, 406, McpProtocol.JSON, """{"error":"Accept must include application/json or text/event-stream"}""".toByteArray())
            return
        }

        val element: JsonElement = try {
            json.parseToJsonElement(String(body, Charsets.UTF_8))
        } catch (e: Exception) {
            val err = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", JsonNull)
                put("error", buildJsonObject {
                    put("code", -32700)
                    put("message", "Parse error")
                })
            }
            writeResponse(output, 200, "${McpProtocol.JSON}; charset=utf-8", err.toString().toByteArray())
            return
        }

        val ctx = McpClientContext(
            remoteAddress = runCatching { socket.inetAddress?.hostAddress }.getOrNull(),
            userAgent = head.headers["user-agent"],
            sessionId = headerSession,
        )
        var newSession: String? = null
        val response = processElement(element, ctx) { sid -> newSession = sid }
        val extra: Map<String, String> = newSession?.let { mapOf(SESSION_HEADER to it) } ?: emptyMap()
        if (response == null) {
            writeResponse(output, 202, null, ByteArray(0), extra)
            return
        }
        val payload = response.toString()
        if (!wantsJson && wantsSse) {
            val sse = "event: message\ndata: $payload\n\n"
            writeResponse(output, 200, "${McpProtocol.SSE}; charset=utf-8", sse.toByteArray(Charsets.UTF_8), extra)
        } else {
            writeResponse(output, 200, "${McpProtocol.JSON}; charset=utf-8", payload.toByteArray(Charsets.UTF_8), extra)
        }
    }

    private fun processElement(element: JsonElement, ctx: McpClientContext, onSession: (String) -> Unit): JsonElement? =
        when (element) {
            is JsonArray -> {
                val responses = buildJsonArray {
                    for (item in element) {
                        val obj = item as? JsonObject ?: continue
                        processOne(obj, ctx, onSession)?.let { add(it) }
                    }
                }
                if (responses.isEmpty()) null else responses
            }
            is JsonObject -> processOne(element, ctx, onSession)
            else -> errorResponse(null, -32600, "Invalid Request")
        }

    private fun processOne(msg: JsonObject, ctx: McpClientContext, onSession: (String) -> Unit): JsonObject? {
        val id = msg["id"]?.takeUnless { it is JsonNull }
        val method = (msg["method"] as? JsonPrimitive)?.contentOrNull
        if (method == null) {
            if (id == null) return null
            return errorResponse(id, -32600, "Invalid Request: missing method")
        }
        // 通知（notifications/initialized、notifications/cancelled…）不需要响应
        if (id == null) return null
        return try {
            val params = msg["params"] as? JsonObject
            resultResponse(id, dispatch(method, params, ctx, onSession))
        } catch (e: RpcError) {
            errorResponse(id, e.code, e.message ?: "error")
        } catch (e: Throwable) {
            errorResponse(id, -32603, "Internal error: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun dispatch(method: String, params: JsonObject?, ctx: McpClientContext, onSession: (String) -> Unit): JsonElement =
        when (method) {
            "initialize" -> {
                val requested = (params?.get("protocolVersion") as? JsonPrimitive)?.contentOrNull
                val negotiated = if (requested != null && requested in McpProtocol.SUPPORTED) requested else McpProtocol.LATEST
                val sid = UUID.randomUUID().toString()
                if (sessions.size >= MAX_SESSIONS) sessions.clear()
                sessions.add(sid)
                onSession(sid)
                buildJsonObject {
                    put("protocolVersion", negotiated)
                    put("capabilities", buildJsonObject {
                        put("tools", buildJsonObject { put("listChanged", false) })
                    })
                    put("serverInfo", buildJsonObject {
                        put("name", host.serverName())
                        put("version", host.serverVersion())
                    })
                    host.instructions()?.takeIf { it.isNotBlank() }?.let { put("instructions", it) }
                }
            }
            "ping" -> JsonObject(emptyMap())
            "tools/list" -> {
                val tools = runBlocking { host.listTools() }
                buildJsonObject {
                    put("tools", buildJsonArray {
                        for (t in tools) {
                            add(buildJsonObject {
                                put("name", t.name)
                                put("description", t.description)
                                put("inputSchema", t.inputSchema)
                            })
                        }
                    })
                }
            }
            "tools/call" -> {
                val name = (params?.get("name") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty()) throw RpcError(-32602, "Invalid params: missing tool name")
                val args = params?.get("arguments") as? JsonObject ?: JsonObject(emptyMap())
                val result = runBlocking {
                    try {
                        withTimeout(callTimeoutMs) {
                            callMutex.withLock { host.callTool(name, args, ctx) }
                        }
                    } catch (e: TimeoutCancellationException) {
                        McpCallResult.text("Error: tool call timed out after ${callTimeoutMs}ms", isError = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        McpCallResult.text("Error: ${e.message ?: e.javaClass.simpleName}", isError = true)
                    }
                }
                result.toJson()
            }
            else -> throw RpcError(-32601, "Method not found: $method")
        }

    private fun resultResponse(id: JsonElement, result: JsonElement): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun errorResponse(id: JsonElement?, code: Int, message: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id ?: JsonNull)
        put("error", buildJsonObject {
            put("code", code)
            put("message", message)
        })
    }

    private fun readHead(input: InputStream): HttpHead? {
        val requestLine = readLine(input) ?: return null
        if (requestLine.isBlank()) return null
        val parts = requestLine.trim().split(' ')
        if (parts.size < 2) return null
        val headers = LinkedHashMap<String, String>()
        var count = 0
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            if (++count > 128) return null
            val idx = line.indexOf(':')
            if (idx > 0) {
                val key = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                headers[key] = if (key in headers) headers.getValue(key) + ", " + value else value
            }
        }
        return HttpHead(parts[0].uppercase(), parts[1].substringBefore('?'), headers)
    }

    /** 读一行（以 \n 结尾），去掉行尾 \r；超过 16KB 视为异常请求。 */
    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) return buf.toString(Charsets.UTF_8.name()).trimEnd('\r')
            if (buf.size() >= MAX_LINE_BYTES) return null
            buf.write(b)
        }
    }

    /** 读取请求体；超过 [maxBodyBytes] 或格式错误返回 null。 */
    private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray? {
        val te = headers["transfer-encoding"]?.lowercase().orEmpty()
        if (te.contains("chunked")) {
            val out = ByteArrayOutputStream()
            while (true) {
                val line = readLine(input) ?: return null
                val size = line.trim().substringBefore(';').trim().toIntOrNull(16) ?: return null
                if (size == 0) {
                    while (true) {
                        val trailer = readLine(input) ?: break
                        if (trailer.isEmpty()) break
                    }
                    break
                }
                if (size < 0 || out.size() + size > maxBodyBytes) return null
                val chunk = ByteArray(size)
                if (!readFully(input, chunk)) return null
                out.write(chunk)
                readLine(input) // 块尾 CRLF
            }
            return out.toByteArray()
        }
        val len = headers["content-length"]?.trim()?.toIntOrNull() ?: return ByteArray(0)
        if (len < 0 || len > maxBodyBytes) return null
        val buf = ByteArray(len)
        if (!readFully(input, buf)) return null
        return buf
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    private fun writeResponse(
        output: OutputStream,
        status: Int,
        contentType: String?,
        body: ByteArray,
        extra: Map<String, String> = emptyMap(),
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(statusText(status)).append("\r\n")
        if (contentType != null) sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in extra) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun statusText(status: Int): String = when (status) {
        200 -> "OK"
        202 -> "Accepted"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        406 -> "Not Acceptable"
        413 -> "Payload Too Large"
        415 -> "Unsupported Media Type"
        else -> "Error"
    }

    companion object {
        const val DEFAULT_PORT = 8765
        const val ENDPOINT_PATH = "/mcp"
        const val SESSION_HEADER = "Mcp-Session-Id"
        const val DEFAULT_CALL_TIMEOUT_MS = 120_000L
        const val DEFAULT_MAX_BODY_BYTES = 8 * 1024 * 1024
        private const val PORT_SCAN = 12
        private const val MAX_LINE_BYTES = 16 * 1024
        private const val MAX_SESSIONS = 64
    }
}