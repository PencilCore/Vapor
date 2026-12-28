// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import java.net.InetAddress

/** 记录请求、由用例脚本决定响应的假 HTTP 传输层（不发真实网络请求）。 */
class FakeTransport(
    private val handler: suspend (Request) -> HttpResponse,
) : HttpTransport {
    data class Request(
        val method: String,
        val url: String,
        val headers: Map<String, String>,
        val body: String?,
        val contentType: String?,
        val timeoutSec: Int,
        val followRedirects: Boolean,
        val maxBytes: Int?,
    )

    val requests: MutableList<Request> = mutableListOf()

    override suspend fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        contentType: String?,
        timeoutSec: Int,
        followRedirects: Boolean,
        maxBytes: Int?,
    ): HttpResponse {
        val request = Request(
            method = method,
            url = url,
            headers = headers,
            body = body?.toString(Charsets.UTF_8),
            contentType = contentType,
            timeoutSec = timeoutSec,
            followRedirects = followRedirects,
            maxBytes = maxBytes,
        )
        requests += request
        return handler(request)
    }
}

fun fakeResolver(vararg entries: Pair<String, String>): HostResolver {
    val table: Map<String, List<InetAddress>> = entries.associate { (host, address) ->
        host to listOf(InetAddress.getByName(address))
    }
    val ipv4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    return HostResolver { host ->
        table[host] ?: when {
            host.contains(':') || ipv4.matches(host) -> listOf(InetAddress.getByName(host))
            else -> throw java.net.UnknownHostException(host)
        }
    }
}

fun jsonResponse(
    body: String,
    code: Int = 200,
    contentType: String? = "application/json; charset=utf-8",
    headers: Map<String, String> = emptyMap(),
    finalUrl: String = "https://example.com/response",
    bodyTruncated: Boolean = false,
): HttpResponse = HttpResponse(
    code = code,
    finalUrl = finalUrl,
    contentType = contentType,
    headers = headers,
    body = body.toByteArray(Charsets.UTF_8),
    bodyTruncated = bodyTruncated,
)

fun htmlResponse(
    html: String,
    contentType: String? = "text/html; charset=utf-8",
    code: Int = 200,
    headers: Map<String, String> = emptyMap(),
    finalUrl: String = "https://example.com/page",
    body: ByteArray = html.toByteArray(Charsets.UTF_8),
    bodyTruncated: Boolean = false,
): HttpResponse = HttpResponse(
    code = code,
    finalUrl = finalUrl,
    contentType = contentType,
    headers = headers,
    body = body,
    bodyTruncated = bodyTruncated,
)