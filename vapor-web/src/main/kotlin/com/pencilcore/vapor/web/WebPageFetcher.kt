// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import java.io.IOException
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * `web_fetch` 的抓取实现：逐跳校验 URL（防内网/SSRF）、限制类型与体积、提取正文并截断。
 * 任何请求失败（任意 HTTP 错误 / 网络异常）都重试一次（退避 800ms）。
 */
class WebPageFetcher(
    private val transport: HttpTransport = OkHttpTransport(),
    private val resolver: HostResolver = SystemHostResolver,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    data class FetchedPage(
        val title: String,
        val url: String,
        val text: String,
        val truncated: Boolean,
    )

    suspend fun fetch(rawUrl: String, maxChars: Int, timeoutSec: Int): FetchedPage {
        var attempt = 0
        while (true) {
            try {
                return fetchWithRedirects(rawUrl, maxChars, timeoutSec)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (attempt == 0) {
                    attempt++
                    sleep(RETRY_DELAY_MS)
                    continue
                }
                throw WebToolException("网页抓取失败：网络不可用或超时（${timeoutSec}s）。")
            } catch (e: HttpStatusFailure) {
                if (attempt == 0) {
                    attempt++
                    sleep(RETRY_DELAY_MS)
                    continue
                }
                throw WebToolException(fetchHttpMessage(e.code))
            }
        }
    }

    private suspend fun fetchWithRedirects(rawUrl: String, maxChars: Int, timeoutSec: Int): FetchedPage {
        var current = WebUrlNormalizer.normalize(rawUrl)
        var redirects = 0
        while (true) {
            // DNS 解析是阻塞调用，放到 IO 调度器上。
            withContext(Dispatchers.IO) { UrlGuard.validate(current, resolver) }
            val res = transport.execute(
                method = "GET",
                url = current,
                headers = mapOf(
                    "Accept" to "text/html,application/xhtml+xml,text/plain;q=0.9,application/json;q=0.5,*/*;q=0.1",
                ),
                timeoutSec = timeoutSec,
                followRedirects = false,
                maxBytes = WebSearchConfig.FETCH_MAX_BYTES,
            )
            if (res.code in 300..399) {
                val location = res.headers["location"]?.trim().orEmpty()
                if (location.isEmpty()) {
                    throw WebToolException("网页返回重定向（HTTP ${res.code}）但缺少目标地址。")
                }
                if (redirects >= MAX_REDIRECTS) {
                    throw WebToolException("网页重定向次数过多（超过 $MAX_REDIRECTS 次）。")
                }
                redirects++
                current = try {
                    URI(current).resolve(location).toString()
                } catch (_: Exception) {
                    throw WebToolException("重定向地址无效：$location")
                }
                continue
            }
            if (res.code !in 200..299) throw HttpStatusFailure(res.code)

            val mime = res.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty().ifBlank { "text/html" }
            if (mime !in SUPPORTED_TYPES) {
                throw WebToolException("不支持的内容类型：$mime（本工具不解析 PDF/图片等）")
            }

            val decoded = HtmlExtractor.decode(res.body, res.contentType)
            val page = if (mime == "text/html" || mime == "application/xhtml+xml") {
                HtmlExtractor.extract(decoded)
            } else {
                HtmlExtractor.Page(title = "", text = decoded.trim())
            }
            val finalUrl = res.finalUrl.ifBlank { current }
            val host = runCatching { URI(finalUrl).host }.getOrNull()?.removePrefix("www.").orEmpty()
            val title = page.title.ifBlank { host.ifBlank { finalUrl } }
            val textOverflow = page.text.length > maxChars
            val content = when {
                textOverflow -> HtmlExtractor.truncate(page.text, maxChars)
                res.bodyTruncated ->
                    page.text + "\n\n(body truncated at ${WebSearchConfig.FETCH_MAX_BYTES / (1024 * 1024)} MB)"
                else -> page.text
            }
            return FetchedPage(
                title = title,
                url = finalUrl,
                text = content,
                truncated = textOverflow || res.bodyTruncated,
            )
        }
    }

    private fun fetchHttpMessage(code: Int): String = when {
        code == 404 -> "网页不存在（HTTP 404）。"
        code == 401 || code == 403 -> "网页拒绝访问（HTTP $code）。"
        code == 429 -> "目标网站限流（HTTP 429），请稍后再试。"
        code in 500..599 -> "目标网站暂时不可用（HTTP $code）。"
        else -> "网页请求失败（HTTP $code）。"
    }

    companion object {
        const val MAX_REDIRECTS = 3
        const val RETRY_DELAY_MS: Long = 800L
        val SUPPORTED_TYPES: Set<String> = setOf(
            "text/html",
            "application/xhtml+xml",
            "text/plain",
            "text/markdown",
            "application/json",
        )
    }
}

/** 非 2xx 的 HTTP 响应（重定向已在抓取循环里处理），按请求失败重试一次。 */
private class HttpStatusFailure(val code: Int) : Exception("HTTP $code")