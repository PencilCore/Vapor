// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.mcp

import java.io.Closeable
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * MCP Streamable HTTP 客户端（Vapor 调用外部 MCP Server）：
 *
 * - `initialize` → `notifications/initialized` → `tools/list`（cursor 翻页）→ `tools/call`；
 * - 兼容 `application/json` 与 `text/event-stream` 两种响应；
 * - 维护 `Mcp-Session-Id`，收到 404（会话过期）自动重新 initialize 并重试一次；
 * - 阻塞式 API（内部一把锁串行请求），App 层放到 IO 调度器里调用。
 */
class McpClient(
    private val endpointUrl: String,
    private val headers: Map<String, String> = emptyMap(),
    private val clientName: String = "vapor",
    private val clientVersion: String = "0.1.0",
    private val connectTimeoutMs: Long = 15_000L,
    private val defaultTimeoutMs: Long = 120_000L,
) : Closeable {
    private val json = Json { ignoreUnknownKeys = true }
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(defaultTimeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(30_000L, TimeUnit.MILLISECONDS)
        .callTimeout(defaultTimeoutMs + 5_000L, TimeUnit.MILLISECONDS)
        .build()
    private val lock = ReentrantLock()
    private val nextId = AtomicLong(1)

    @Volatile
    private var initialized = false

    @Volatile
    var sessionId: String? = null
        private set

    @Volatile
    var negotiatedVersion: String = McpProtocol.LATEST
        private set

    @Volatile
    var serverInfo: JsonObject? = null
        private set

    private data class RpcReply(val result: JsonObject?, val sessionHeader: String?)

    fun initialize() = lock.withLock { ensureInitializedLocked() }

    /** 确保已握手；连接 / 握手失败抛 [McpException]。 */
    fun ensureInitialized() = lock.withLock { ensureInitializedLocked() }

    private fun ensureInitializedLocked() {
        if (initialized) return
        val params = buildJsonObject {
            put("protocolVersion", McpProtocol.LATEST)
            put("capabilities", JsonObject(emptyMap()))
            put("clientInfo", buildJsonObject {
                put("name", clientName)
                put("version", clientVersion)
            })
        }
        val reply = executeLocked("initialize", params, useSession = false, timeoutMs = null)
        val result = reply.result ?: JsonObject(emptyMap())
        reply.sessionHeader?.takeIf { it.isNotBlank() }?.let { sessionId = it }
        negotiatedVersion = (result["protocolVersion"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: McpProtocol.LATEST
        serverInfo = result["serverInfo"] as? JsonObject
        initialized = true
        // notifications/initialized：无 id，服务端回 202；失败不影响已建立的会话
        runCatching { notificationLocked("notifications/initialized", null) }
    }

    /** 拉取远程工具清单（自动翻页）。 */
    fun listTools(): List<McpRemoteTool> = lock.withLock {
        ensureInitializedLocked()
        val out = ArrayList<McpRemoteTool>()
        val seenCursors = HashSet<String>()
        var cursor: String? = null
        var pages = 0
        while (pages++ < MAX_PAGES) {
            val params = cursor?.let { c -> buildJsonObject { put("cursor", c) } }
            val result = rpcLocked("tools/list", params, timeoutMs = null) ?: JsonObject(emptyMap())
            val arr = result["tools"] as? JsonArray ?: JsonArray(emptyList())
            for (el in arr) {
                val o = el as? JsonObject ?: continue
                val name = (o["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty()) continue
                val desc = (o["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val schema = o["inputSchema"] as? JsonObject ?: buildJsonObject {
                    put("type", "object")
                    put("properties", JsonObject(emptyMap()))
                }
                out.add(McpRemoteTool(name, desc, schema))
            }
            val next = (result["nextCursor"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            if (next == null || !seenCursors.add(next)) break
            cursor = next
        }
        out
    }

    fun callTool(
        name: String,
        arguments: JsonObject = JsonObject(emptyMap()),
        timeoutMs: Long? = null,
    ): McpCallResult = lock.withLock {
        val params = buildJsonObject {
            put("name", name)
            put("arguments", arguments)
        }
        val result = rpcLocked("tools/call", params, timeoutMs = timeoutMs) ?: JsonObject(emptyMap())
        val content = (result["content"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val isError = (result["isError"] as? JsonPrimitive)?.booleanOrNull == true
        McpCallResult(content = content, isError = isError, structuredContent = result["structuredContent"])
    }

    fun ping(): Boolean = lock.withLock {
        ensureInitializedLocked()
        runCatching { rpcLocked("ping", null, timeoutMs = null) }.isSuccess
    }

    override fun close() {
        runCatching { http.dispatcher.executorService.shutdown() }
        runCatching { http.connectionPool.evictAll() }
    }

    // ───────────── 内部 ─────────────

    private fun rpcLocked(method: String, params: JsonObject?, timeoutMs: Long?): JsonObject? {
        if (method != "initialize") ensureInitializedLocked()
        return try {
            executeLocked(method, params, useSession = method != "initialize", timeoutMs = timeoutMs).result
        } catch (e: McpException) {
            if (e.httpStatus == 404 && method != "initialize") {
                // 会话过期：重新握手后重试一次
                initialized = false
                sessionId = null
                ensureInitializedLocked()
                executeLocked(method, params, useSession = true, timeoutMs = timeoutMs).result
            } else {
                throw e
            }
        }
    }

    private fun executeLocked(method: String, params: JsonObject?, useSession: Boolean, timeoutMs: Long?): RpcReply {
        val id = nextId.getAndIncrement()
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }
        val builder = Request.Builder()
            .url(endpointUrl)
            .header("Content-Type", McpProtocol.JSON)
            .header("Accept", "application/json, text/event-stream")
            .header("User-Agent", "$clientName/$clientVersion")
        for ((k, v) in headers) builder.header(k, v)
        if (useSession) {
            sessionId?.let { builder.header(McpServer.SESSION_HEADER, it) }
            builder.header("MCP-Protocol-Version", negotiatedVersion)
        }
        builder.post(payload.toString().toRequestBody(JSON_MEDIA))

        val effectiveTimeout = (timeoutMs ?: defaultTimeoutMs).coerceAtLeast(1_000L)
        val client = if (timeoutMs != null && timeoutMs != defaultTimeoutMs) {
            http.newBuilder()
                .callTimeout(effectiveTimeout + 5_000L, TimeUnit.MILLISECONDS)
                .readTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                .build()
        } else {
            http
        }
        val call = client.newCall(builder.build())
        val resp = try {
            call.execute()
        } catch (e: SocketTimeoutException) {
            throw McpException("请求超时（${effectiveTimeout}ms）")
        } catch (e: IOException) {
            throw McpException("连接失败：${e.message ?: e.javaClass.simpleName}")
        }
        resp.use { r ->
            val code = r.code
            val sessionHeader = r.header(McpServer.SESSION_HEADER)
            if (code == 401 || code == 403) {
                throw McpException("鉴权失败（HTTP $code），请检查请求头里的 token", httpStatus = code)
            }
            if (code == 404) {
                throw McpException("服务端返回 404（会话已过期或地址不对）", httpStatus = 404)
            }
            if (code !in 200..299) {
                val body = runCatching { r.body?.string() }.getOrNull().orEmpty().take(200)
                throw McpException("HTTP $code：$body", httpStatus = code)
            }
            if (code == 202) return RpcReply(null, sessionHeader)
            val contentType = r.header("Content-Type").orEmpty().lowercase()
            val text = r.body?.string().orEmpty()
            val messages = if (contentType.contains(McpProtocol.SSE)) parseSseMessages(text) else parseJsonMessages(text)
            val matched = messages.firstOrNull { (it["id"] as? JsonPrimitive)?.contentOrNull == id.toString() }
                ?: messages.lastOrNull()
                ?: throw McpException("服务端返回空响应")
            val error = matched["error"] as? JsonObject
            if (error != null) {
                val errorCode = (error["code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                val message = (error["message"] as? JsonPrimitive)?.contentOrNull ?: "未知错误"
                throw McpException(message, code = errorCode)
            }
            return RpcReply(matched["result"] as? JsonObject, sessionHeader)
        }
    }

    private fun notificationLocked(method: String, params: JsonObject?) {
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            if (params != null) put("params", params)
        }
        val builder = Request.Builder()
            .url(endpointUrl)
            .header("Content-Type", McpProtocol.JSON)
            .header("Accept", "application/json, text/event-stream")
            .header("User-Agent", "$clientName/$clientVersion")
        for ((k, v) in headers) builder.header(k, v)
        sessionId?.let { builder.header(McpServer.SESSION_HEADER, it) }
        builder.header("MCP-Protocol-Version", negotiatedVersion)
        builder.post(payload.toString().toRequestBody(JSON_MEDIA))
        http.newCall(builder.build()).execute().use { /* 202 / 空响应，丢弃 */ }
    }

    private fun parseJsonMessages(text: String): List<JsonObject> {
        if (text.isBlank()) return emptyList()
        val element: JsonElement = try {
            json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw McpException("服务端响应不是合法 JSON：${e.message}")
        }
        return when (element) {
            is JsonObject -> listOf(element)
            is JsonArray -> element.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
    }

    private fun parseSseMessages(text: String): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        val data = StringBuilder()
        fun flush() {
            if (data.isEmpty()) return
            val raw = data.toString().trim()
            data.setLength(0)
            if (raw.isEmpty()) return
            runCatching { json.parseToJsonElement(raw) }.getOrNull()?.let { element ->
                when (element) {
                    is JsonObject -> out.add(element)
                    is JsonArray -> out.addAll(element.mapNotNull { it as? JsonObject })
                    else -> Unit
                }
            }
        }
        for (line in text.lineSequence()) {
            when {
                line.isEmpty() -> flush()
                line.startsWith("data:") -> {
                    val chunk = line.removePrefix("data:").trimStart()
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(chunk)
                }
                else -> Unit // event: / id: / retry: / 注释行忽略
            }
        }
        flush()
        return out
    }

    private companion object {
        const val MAX_PAGES = 50
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}