// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer

/** 简化后的 HTTP 响应（纯 JVM，便于测试用假传输层替换）。 */
data class HttpResponse(
    val code: Int,
    val finalUrl: String,
    val contentType: String? = null,
    /** 响应头，键统一小写，同名取第一个值。 */
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0),
    /** 读取超过 maxBytes 时置位。 */
    val bodyTruncated: Boolean = false,
)

/** HTTP 传输抽象：生产走 OkHttp，单测注入假实现，不需要访问公网。 */
interface HttpTransport {
    suspend fun execute(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
        timeoutSec: Int = 20,
        followRedirects: Boolean = true,
        maxBytes: Int? = null,
    ): HttpResponse
}

const val VAPOR_WEB_USER_AGENT: String = "VaporAgent/0.3"

/** 基于 OkHttp 的异步传输：用 enqueue 挂起，协程取消时同步取消 HTTP 请求。 */
class OkHttpTransport(
    private val baseClient: OkHttpClient = defaultClient(),
) : HttpTransport {

    override suspend fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        contentType: String?,
        timeoutSec: Int,
        followRedirects: Boolean,
        maxBytes: Int?,
    ): HttpResponse = suspendCancellableCoroutine { continuation ->
        val client = baseClient.newBuilder()
            .connectTimeout(minOf(CONNECT_TIMEOUT_SEC, timeoutSec).toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SEC.toLong(), TimeUnit.SECONDS)
            .callTimeout((timeoutSec + CALL_TIMEOUT_EXTRA_SEC).toLong(), TimeUnit.SECONDS)
            .followRedirects(followRedirects)
            .followSslRedirects(followRedirects)
            .build()

        val builder = Request.Builder().url(url).header("User-Agent", VAPOR_WEB_USER_AGENT)
        for ((name, value) in headers) builder.header(name, value)
        val methodName = method.uppercase()
        val requestBody = when {
            body != null -> body.toRequestBody(contentType?.toMediaTypeOrNull())
            methodName == "GET" || methodName == "HEAD" -> null
            else -> ByteArray(0).toRequestBody(null)
        }
        val request = builder.method(methodName, requestBody).build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { runCatching { call.cancel() } }

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isCancelled) return
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching { readResponse(response, maxBytes) }
                if (!continuation.isActive) return
                result.fold(
                    onSuccess = { continuation.resume(it) },
                    onFailure = { continuation.resumeWithException(it) },
                )
            }
        })
    }

    private fun readResponse(response: Response, maxBytes: Int?): HttpResponse = response.use { res ->
        val source = res.body.source()
        val sink = Buffer()
        var truncated = false
        if (maxBytes == null) {
            sink.writeAll(source)
        } else {
            var remaining = maxBytes.toLong()
            while (remaining > 0) {
                val read = source.read(sink, minOf(READ_CHUNK_BYTES, remaining))
                if (read == -1L) break
                remaining -= read
            }
            if (remaining == 0L) {
                truncated = source.read(Buffer(), 1) != -1L
            }
        }
        val headers = res.headers.toMultimap().entries.associate { (key, values) ->
            key.lowercase() to values.firstOrNull().orEmpty()
        }
        HttpResponse(
            code = res.code,
            finalUrl = res.request.url.toString(),
            contentType = res.header("Content-Type"),
            headers = headers,
            body = sink.readByteArray(),
            bodyTruncated = truncated,
        )
    }

    companion object {
        private const val CONNECT_TIMEOUT_SEC = 10
        private const val WRITE_TIMEOUT_SEC = 15
        private const val CALL_TIMEOUT_EXTRA_SEC = 5
        private const val READ_CHUNK_BYTES = 8192L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SEC.toLong(), TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SEC.toLong(), TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}