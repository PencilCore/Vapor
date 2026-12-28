// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.openai

import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.AgentAbortException
import com.pencilcore.vapor.core.privacy.EndpointPolicy
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** 嵌入调用错误：message 直接面向用户展示（带 HTTP 状态与中文原因）。 */
class EmbeddingException(message: String, val statusCode: Int? = null) : Exception(message)

/**
 * OpenAI 兼容的嵌入客户端：`POST {baseUrl}/embeddings`，请求 `{model, input:[...]}`，
 * 解析 `data[].embedding`（按 index 排序）。纯 JVM，供知识库索引与召回调用。
 */
class OpenAiEmbeddingClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val customHeaders: Map<String, String> = emptyMap(),
    private val client: OkHttpClient = defaultEmbeddingHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {
    /**
     * 批量嵌入。保持与 inputs 一一对应；空输入直接返回空列表。
     * 任何请求失败（任意 HTTP 状态 / 网络异常 / 响应解析失败）都重试一次（退避 800ms），signal 取消时立即中断。
     */
    suspend fun embed(
        model: String,
        inputs: List<String>,
        signal: AbortSignal? = null,
    ): List<FloatArray> {
        if (inputs.isEmpty()) return emptyList()
        require(model.isNotBlank()) { "嵌入模型 ID 不能为空" }
        val trimmedModel = model.trim()
        val url = resolveEmbeddingsUrl(baseUrl)
        if (!EndpointPolicy.isPlainHttpAllowed(url)) {
            throw EmbeddingException(EndpointPolicy.rejectionMessage(EndpointPolicy.hostOf(url) ?: "远程地址"))
        }
        val payload = buildJsonObject {
            put("model", trimmedModel)
            put("input", buildJsonArray { inputs.forEach { add(JsonPrimitive(it)) } })
        }.toString()

        var attempt = 0
        while (true) {
            signal?.throwIfAborted()
            attempt += 1
            try {
                return requestOnce(url, payload, inputs.size, signal)
            } catch (e: EmbeddingException) {
                // 任何请求失败都重试一次（不再只限 429 / 5xx）。
                if (attempt >= 2) throw e
            } catch (e: IOException) {
                if (signal?.isAborted == true) throw AgentAbortException("嵌入请求已取消")
                if (attempt >= 2) throw EmbeddingException("无法连接嵌入服务：${e.message ?: e.javaClass.simpleName}")
            }
            delay(800)
        }
    }

    /** 用一段短文本探测向量维度（同时验证端点与鉴权）。 */
    suspend fun probeDimensions(model: String, signal: AbortSignal? = null): Int {
        val vector = embed(model, listOf("ping"), signal).firstOrNull()
            ?: throw EmbeddingException("嵌入服务返回了空结果")
        return vector.size
    }

    private suspend fun requestOnce(
        url: String,
        payload: String,
        expectedCount: Int,
        signal: AbortSignal?,
    ): List<FloatArray> = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
        customHeaders.forEach { (key, value) -> builder.header(key, value) }
        if (customHeaders.keys.none { it.equals("Authorization", ignoreCase = true) } && apiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer ${apiKey.trim()}")
        }
        if (customHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            builder.header("User-Agent", "vapor-agent/1.0")
        }
        val call = client.newCall(builder.build())
        val abortListener: () -> Unit = { runCatching { call.cancel() } }
        signal?.onAbort(abortListener)
        try {
            call.execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw EmbeddingException(mapHttpError(response.code, body), response.code)
                }
                parseEmbeddings(body, expectedCount)
            }
        } finally {
            signal?.removeListener(abortListener)
        }
    }

    private fun parseEmbeddings(body: String, expectedCount: Int): List<FloatArray> {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: throw EmbeddingException("嵌入服务返回的不是合法 JSON")
        val error = root["error"]
        if (error != null) {
            val message = when (error) {
                is JsonObject -> error["message"]?.let { (it as? JsonPrimitive)?.contentOrNull }
                is JsonPrimitive -> error.contentOrNull
                else -> null
            }
            throw EmbeddingException("嵌入服务返回错误：${message ?: error.toString().take(200)}")
        }
        val data = root["data"] as? JsonArray
            ?: throw EmbeddingException("嵌入响应缺少 data 数组")
        data class Row(val index: Int, val vector: FloatArray)
        val rows = ArrayList<Row>(data.size)
        for ((position, element) in data.withIndex()) {
            val obj = element as? JsonObject ?: continue
            val index = (obj["index"] as? JsonPrimitive)?.intOrNull ?: position
            val array = obj["embedding"] as? JsonArray
                ?: throw EmbeddingException("嵌入响应第 ${index + 1} 条缺少 embedding")
            val vector = FloatArray(array.size)
            for (i in array.indices) {
                val value = (array[i] as? JsonPrimitive)?.doubleOrNull
                    ?: throw EmbeddingException("嵌入向量包含非数值元素")
                if (!value.isFinite()) throw EmbeddingException("嵌入向量包含非法数值")
                vector[i] = value.toFloat()
            }
            if (vector.isEmpty()) throw EmbeddingException("嵌入服务返回了空向量")
            rows += Row(index, vector)
        }
        rows.sortBy { it.index }
        if (rows.size != expectedCount) {
            throw EmbeddingException("嵌入响应条数不匹配：期望 $expectedCount 条，实际 ${rows.size} 条")
        }
        val dimensions = rows.first().vector.size
        val mismatch = rows.firstOrNull { it.vector.size != dimensions }
        if (mismatch != null) {
            throw EmbeddingException("嵌入响应维度不一致：期望 $dimensions 维，实际 ${mismatch.vector.size} 维")
        }
        return rows.map { it.vector }
    }

    private fun mapHttpError(code: Int, body: String): String {
        val detail = runCatching {
            val root = json.parseToJsonElement(body) as? JsonObject
            val err = root?.get("error")
            when (err) {
                is JsonObject -> (err["message"] as? JsonPrimitive)?.contentOrNull
                is JsonPrimitive -> err.contentOrNull
                else -> null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: body.take(160).replace('\n', ' ')
        return when (code) {
            401, 403 -> "嵌入服务鉴权失败（HTTP $code），请检查 API Key 或权限。${detail.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()}"
            404 -> "嵌入接口或模型不存在（HTTP 404），请检查 Base URL 与模型 ID。${detail.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()}"
            429 -> "嵌入服务限流（HTTP 429），请稍后重试。"
            in 500..599 -> "嵌入服务暂时不可用（HTTP $code），请稍后重试。"
            else -> "嵌入请求失败（HTTP $code）：$detail"
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultEmbeddingHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .build()

        /** 兼容 `https://host/v1`、`https://host/v1/chat/completions` 与已带 `/embeddings` 的写法。 */
        fun resolveEmbeddingsUrl(baseUrl: String): String {
            val trimmed = baseUrl.trim().trimEnd('/')
            require(trimmed.isNotEmpty()) { "Embedding baseUrl must not be empty" }
            return when {
                trimmed.endsWith("/embeddings") -> trimmed
                trimmed.endsWith("/chat/completions") -> trimmed.removeSuffix("/chat/completions") + "/embeddings"
                else -> "$trimmed/embeddings"
            }
        }

        /** L2 归一化（返回新数组）；零向量原样返回。 */
        fun normalize(vector: FloatArray): FloatArray {
            var sum = 0.0
            for (v in vector) sum += v.toDouble() * v.toDouble()
            val norm = sqrt(sum)
            if (norm <= 1e-12) return vector.copyOf()
            return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
        }

        /** 已归一化向量的余弦相似度 = 点积。 */
        fun cosine(a: FloatArray, b: FloatArray): Double {
            if (a.size != b.size) return Double.NEGATIVE_INFINITY
            var dot = 0.0
            for (i in a.indices) dot += a[i].toDouble() * b[i].toDouble()
            return dot
        }

        /** 小端 float32 编码（与 KnowledgeEmbeddingEntity.vector 存储一致）。 */
        fun encodeVector(vector: FloatArray): ByteArray {
            val out = ByteArray(vector.size * 4)
            var offset = 0
            for (value in vector) {
                val bits = java.lang.Float.floatToRawIntBits(value)
                out[offset] = (bits and 0xFF).toByte()
                out[offset + 1] = ((bits ushr 8) and 0xFF).toByte()
                out[offset + 2] = ((bits ushr 16) and 0xFF).toByte()
                out[offset + 3] = ((bits ushr 24) and 0xFF).toByte()
                offset += 4
            }
            return out
        }

        fun decodeVector(bytes: ByteArray): FloatArray {
            val size = bytes.size / 4
            val out = FloatArray(size)
            for (i in 0 until size) {
                val o = i * 4
                val bits = (bytes[o].toInt() and 0xFF) or
                    ((bytes[o + 1].toInt() and 0xFF) shl 8) or
                    ((bytes[o + 2].toInt() and 0xFF) shl 16) or
                    ((bytes[o + 3].toInt() and 0xFF) shl 24)
                out[i] = java.lang.Float.intBitsToFloat(bits)
            }
            return out
        }
    }
}
