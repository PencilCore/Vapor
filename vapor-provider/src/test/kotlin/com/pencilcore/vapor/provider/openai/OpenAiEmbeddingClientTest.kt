// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.openai

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OpenAI 兼容嵌入客户端单测：请求构造、响应解析、维度探测、错误映射与重试。 */
class OpenAiEmbeddingClientTest {

    private data class Req(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private data class Resp(val code: Int, val body: String)

    /** 极简本地 HTTP/1.1 服务，避免额外测试依赖。 */
    private class TinyServer(private val respond: (Req, Int) -> Resp) : Closeable {
        val requests = CopyOnWriteArrayList<Req>()
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val pool = Executors.newCachedThreadPool()
        val baseUrl: String get() = "http://127.0.0.1:${server.localPort}"

        init {
            pool.submit {
                while (!server.isClosed) {
                    val socket = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    pool.submit { handle(socket) }
                }
            }
        }

        private fun handle(socket: Socket) {
            socket.use { s ->
                s.soTimeout = 5000
                val input = s.getInputStream()
                val headerBytes = ArrayList<Byte>()
                var state = 0
                while (state < 4) {
                    val b = input.read()
                    if (b == -1) return
                    headerBytes += b.toByte()
                    state = when {
                        state == 0 && b == '\r'.code -> 1
                        state == 1 && b == '\n'.code -> 2
                        state == 2 && b == '\r'.code -> 3
                        state == 3 && b == '\n'.code -> 4
                        b == '\r'.code -> 1
                        else -> 0
                    }
                }
                val lines = String(headerBytes.toByteArray(), Charsets.ISO_8859_1)
                    .split("\r\n")
                    .filter { it.isNotEmpty() }
                val requestLine = lines.firstOrNull() ?: return
                val parts = requestLine.split(" ")
                val headers = LinkedHashMap<String, String>()
                for (line in lines.drop(1)) {
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val length = headers["content-length"]?.toIntOrNull() ?: 0
                val bodyBytes = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = input.read(bodyBytes, read, length - read)
                    if (n == -1) break
                    read += n
                }
                val req = Req(
                    method = parts.getOrElse(0) { "" },
                    path = parts.getOrElse(1) { "" },
                    headers = headers,
                    body = String(bodyBytes, 0, read, Charsets.UTF_8),
                )
                requests += req
                val resp = respond(req, requests.size)
                val respBytes = resp.body.toByteArray(Charsets.UTF_8)
                val statusText = when (resp.code) {
                    200 -> "OK"
                    401 -> "Unauthorized"
                    404 -> "Not Found"
                    429 -> "Too Many Requests"
                    500 -> "Internal Server Error"
                    else -> "Status"
                }
                val out = s.getOutputStream()
                out.write(
                    ("HTTP/1.1 ${resp.code} $statusText\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${respBytes.size}\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
                )
                out.write(respBytes)
                out.flush()
            }
        }

        override fun close() {
            runCatching { server.close() }
            pool.shutdownNow()
        }
    }

    private fun okEmbedding(vararg vectors: String): Resp =
        Resp(200, """{"data":[${vectors.mapIndexed { i, v -> """{"index":$i,"embedding":$v}""" }.joinToString(",")}]}""")

    private suspend fun captureError(client: OpenAiEmbeddingClient): EmbeddingException {
        try {
            client.embed("m", listOf("x"))
        } catch (e: EmbeddingException) {
            return e
        }
        throw AssertionError("expected EmbeddingException")
    }

    @Test
    fun resolveEmbeddingsUrlHandlesCommonBaseUrlShapes() {
        assertEquals("https://api.example.com/v1/embeddings", OpenAiEmbeddingClient.resolveEmbeddingsUrl("https://api.example.com/v1"))
        assertEquals("https://api.example.com/v1/embeddings", OpenAiEmbeddingClient.resolveEmbeddingsUrl("https://api.example.com/v1/"))
        assertEquals("https://api.example.com/v1/embeddings", OpenAiEmbeddingClient.resolveEmbeddingsUrl("https://api.example.com/v1/chat/completions"))
        assertEquals("https://api.example.com/v1/embeddings", OpenAiEmbeddingClient.resolveEmbeddingsUrl("https://api.example.com/v1/embeddings"))
        assertEquals("http://x/embeddings", OpenAiEmbeddingClient.resolveEmbeddingsUrl(" http://x "))
    }

    @Test(expected = IllegalArgumentException::class)
    fun resolveEmbeddingsUrlRejectsBlank() {
        OpenAiEmbeddingClient.resolveEmbeddingsUrl("   ")
    }

    @Test
    fun normalizeCosineAndVectorCodec() {
        val normalized = OpenAiEmbeddingClient.normalize(floatArrayOf(3f, 4f))
        assertEquals(0.6f, normalized[0], 1e-5f)
        assertEquals(0.8f, normalized[1], 1e-5f)

        val zero = OpenAiEmbeddingClient.normalize(floatArrayOf(0f, 0f))
        assertArrayEquals(floatArrayOf(0f, 0f), zero, 0f)

        val a = OpenAiEmbeddingClient.normalize(floatArrayOf(1f, 0f, 0f))
        val b = OpenAiEmbeddingClient.normalize(floatArrayOf(0f, 1f, 0f))
        assertEquals(0.0, OpenAiEmbeddingClient.cosine(a, b), 1e-6)
        assertEquals(1.0, OpenAiEmbeddingClient.cosine(a, a), 1e-6)
        assertEquals(Double.NEGATIVE_INFINITY, OpenAiEmbeddingClient.cosine(a, floatArrayOf(1f)), 0.0)

        val raw = floatArrayOf(0.1f, -2.5f, 1234.5678f, 0f)
        val decoded = OpenAiEmbeddingClient.decodeVector(OpenAiEmbeddingClient.encodeVector(raw))
        assertArrayEquals(raw, decoded, 0f)
    }

    @Test
    fun embedPostsOpenAiCompatibleRequestAndSortsByIndex() = runBlocking {
        TinyServer { _, _ ->
            Resp(200, """{"data":[{"index":1,"embedding":[0.3,0.4]},{"index":0,"embedding":[0.1,0.2]}]}""")
        }.use { server ->
            val client = OpenAiEmbeddingClient(
                baseUrl = server.baseUrl + "/v1",
                apiKey = "sk-test",
                customHeaders = mapOf("X-Trace" to "vapor"),
            )
            val vectors = client.embed(" text-embedding-3-small ", listOf("你好", "hello"))
            assertEquals(2, vectors.size)
            assertArrayEquals(floatArrayOf(0.1f, 0.2f), vectors[0], 1e-6f)
            assertArrayEquals(floatArrayOf(0.3f, 0.4f), vectors[1], 1e-6f)

            val req = server.requests.single()
            assertEquals("POST", req.method)
            assertEquals("/v1/embeddings", req.path)
            assertEquals("Bearer sk-test", req.headers["authorization"])
            assertEquals("vapor", req.headers["x-trace"])
            assertEquals("vapor-agent/1.0", req.headers["user-agent"])
            assertTrue(req.headers["content-type"]!!.startsWith("application/json"))
            val json = Json.parseToJsonElement(req.body).jsonObject
            assertEquals("text-embedding-3-small", json["model"]!!.jsonPrimitive.content)
            assertEquals(listOf("你好", "hello"), json["input"]!!.jsonArray.map { it.jsonPrimitive.content })
        }
    }

    @Test
    fun customHeadersOverrideAuthorizationAndUserAgentAndChatPathNormalizes() = runBlocking {
        TinyServer { _, _ -> okEmbedding("[0.5,0.5,0.5]") }.use { server ->
            val client = OpenAiEmbeddingClient(
                baseUrl = server.baseUrl + "/v1/chat/completions",
                apiKey = "sk-ignored",
                customHeaders = mapOf("authorization" to "Token custom", "User-Agent" to "my-ua"),
            )
            val dims = client.probeDimensions("embed-v2")
            assertEquals(3, dims)
            val req = server.requests.single()
            assertEquals("/v1/embeddings", req.path)
            assertEquals("Token custom", req.headers["authorization"])
            assertEquals("my-ua", req.headers["user-agent"])
        }
    }

    @Test
    fun emptyInputsReturnEmptyWithoutRequest() = runBlocking {
        TinyServer { _, _ -> okEmbedding("[1.0]") }.use { server ->
            val client = OpenAiEmbeddingClient(server.baseUrl, "k")
            assertTrue(client.embed("m", emptyList()).isEmpty())
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankModelIsRejected() {
        runBlocking {
            TinyServer { _, _ -> okEmbedding("[1.0]") }.use { server ->
                OpenAiEmbeddingClient(server.baseUrl, "k").embed("   ", listOf("x"))
            }
        }
    }

    @Test
    fun authErrorIsRetriedOnceThenMapsToChineseMessage() = runBlocking {
        TinyServer { _, _ -> Resp(401, """{"error":{"message":"invalid key"}}""") }.use { server ->
            val client = OpenAiEmbeddingClient(server.baseUrl, "bad")
            val error = captureError(client)
            assertEquals(401, error.statusCode)
            assertTrue(error.message!!.contains("鉴权失败"))
            assertTrue(error.message!!.contains("invalid key"))
            // 任何请求失败都重试一次：401 也先重试，仍是 401 才报错。
            assertEquals(2, server.requests.size)
        }
    }

    @Test
    fun notFoundAndRateLimitMessagesAreMapped() = runBlocking {
        TinyServer { _, _ -> Resp(404, """{"error":"model missing"}""") }.use { server ->
            val error = captureError(OpenAiEmbeddingClient(server.baseUrl, "k"))
            assertEquals(404, error.statusCode)
            assertTrue(error.message!!.contains("嵌入接口或模型不存在"))
            assertTrue(error.message!!.contains("model missing"))
        }
    }

    @Test
    fun rateLimitRetriesOnceThenSucceeds() = runBlocking {
        TinyServer { _, index ->
            if (index == 1) Resp(429, """{"error":"slow down"}""")
            else okEmbedding("[0.1,0.2]")
        }.use { server ->
            val client = OpenAiEmbeddingClient(server.baseUrl, "k")
            val vectors = client.embed("m", listOf("x"))
            assertArrayEquals(floatArrayOf(0.1f, 0.2f), vectors.single(), 1e-6f)
            assertEquals(2, server.requests.size)
        }
    }

    @Test
    fun rateLimitTwiceFailsWithRateLimitMessage() = runBlocking {
        TinyServer { _, _ -> Resp(429, """{"error":"slow down"}""") }.use { server ->
            val error = captureError(OpenAiEmbeddingClient(server.baseUrl, "k"))
            assertEquals(429, error.statusCode)
            assertTrue(error.message!!.contains("限流"))
            assertEquals(2, server.requests.size)
        }
    }

    @Test
    fun serverErrorRetriesOnceThenFails() = runBlocking {
        TinyServer { _, _ -> Resp(500, "oops") }.use { server ->
            val error = captureError(OpenAiEmbeddingClient(server.baseUrl, "k"))
            assertEquals(500, error.statusCode)
            assertTrue(error.message!!.contains("暂时不可用"))
            assertEquals(2, server.requests.size)
        }
    }

    @Test
    fun responseParsingRejectsMalformedAndInconsistentPayloads() = runBlocking {
        val cases = listOf(
            Triple(Resp(200, "not-json"), listOf("a"), "不是合法 JSON"),
            Triple(Resp(200, """{"error":{"message":"boom"}}"""), listOf("a"), "嵌入服务返回错误：boom"),
            Triple(Resp(200, """{"object":"list"}"""), listOf("a"), "缺少 data 数组"),
            Triple(Resp(200, """{"data":[{"index":0,"embedding":[1.0]}]}"""), listOf("a", "b"), "条数不匹配"),
            Triple(
                Resp(200, """{"data":[{"index":0,"embedding":[1.0,2.0]},{"index":1,"embedding":[3.0]}]}"""),
                listOf("a", "b"),
                "维度不一致",
            ),
            Triple(Resp(200, """{"data":[{"index":0,"embedding":[]}]}"""), listOf("a"), "空向量"),
            Triple(Resp(200, """{"data":[{"index":0,"embedding":[1.0,"x"]}]}"""), listOf("a"), "非数值元素"),
            Triple(Resp(200, """{"data":[{"index":0}]}"""), listOf("a"), "缺少 embedding"),
        )
        for ((response, inputs, expected) in cases) {
            TinyServer { _, _ -> response }.use { server ->
                val client = OpenAiEmbeddingClient(server.baseUrl, "k")
                try {
                    client.embed("m", inputs)
                    throw AssertionError("expected EmbeddingException for $expected")
                } catch (e: EmbeddingException) {
                    assertNull(e.statusCode)
                    assertTrue("expected '$expected' in '${e.message}'", e.message!!.contains(expected))
                }
            }
        }
    }
}