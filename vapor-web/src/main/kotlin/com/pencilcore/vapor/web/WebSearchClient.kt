// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import java.io.IOException
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay

/**
 * 搜索门面：校验配置 → 选后端 → 请求失败（任意 HTTP 错误 / 网络异常）重试一次 → 归一化结果（去重、截断、限额）。
 */
class WebSearchClient(
    private val transport: HttpTransport = OkHttpTransport(),
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun search(
        query: String,
        maxResults: Int?,
        config: WebSearchConfig,
    ): WebSearchResponse {
        val cfg = config.clamped()
        // 模型常把用户整句话写进 query：发出去之前先做一遍机械清洗（去寒暄 / 标点 / 语气词，见 SearchQueryCleaner）。
        val q = SearchQueryCleaner.clean(query)
        if (q.isEmpty()) throw WebToolException("搜索关键词不能为空。")
        if (!cfg.enabled) throw WebToolException(MSG_WEB_DISABLED)
        cfg.missingRequirement()?.let { throw WebToolException(missingConfigMessage(it)) }

        val limit = (maxResults ?: cfg.maxResults).coerceIn(WebSearchConfig.MIN_RESULTS, WebSearchConfig.MAX_RESULTS)
        val provider = WebSearchProviders.create(cfg.provider)
        val startedAt = System.nanoTime()
        val raw = withRetry(cfg.timeoutSec, provider.id) {
            provider.search(WebSearchRequest(q, limit), cfg, transport)
        }
        val results = normalizeResults(raw, limit)
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        return WebSearchResponse(q, provider.id, results, elapsedMs)
    }

    private suspend fun <T> withRetry(timeoutSec: Int, providerId: String, block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpFailure) {
                // 任何 HTTP 失败（无论状态码）都先重试一次，仍失败再把映射后的错误交给调用方。
                if (attempt == 0) {
                    attempt++
                    sleep(RETRY_DELAY_MS)
                    continue
                }
                throw WebToolException(httpErrorMessage(e.code, providerId))
            } catch (e: IOException) {
                if (attempt == 0) {
                    attempt++
                    sleep(RETRY_DELAY_MS)
                    continue
                }
                throw WebToolException("联网搜索请求失败：网络不可用或超时（${timeoutSec}s）。")
            }
        }
    }

    companion object {
        const val RETRY_DELAY_MS: Long = 800L
    }
}

internal const val SNIPPET_MAX_CHARS = 300

/** 去重（按归一化 URL）+ 补齐标题 + 压缩摘要 + 截到 limit 条。 */
internal fun normalizeResults(raw: List<WebSearchResult>, limit: Int): List<WebSearchResult> {
    val seen = HashSet<String>()
    val out = ArrayList<WebSearchResult>(limit)
    for (item in raw) {
        val url = normalizeResultUrl(item.url) ?: continue
        if (!seen.add(url)) continue
        val title = item.title.replace(Regex("\\s+"), " ").trim().ifBlank { hostOf(url).orEmpty() }
        out += WebSearchResult(
            title = title,
            url = url,
            snippet = cleanSnippet(item.snippet),
            publishedAt = item.publishedAt?.trim()?.takeIf { it.isNotEmpty() },
        )
        if (out.size >= limit) break
    }
    return out
}

internal fun cleanSnippet(raw: String): String {
    val text = HtmlExtractor.collapseWhitespace(raw)
    return if (text.length > SNIPPET_MAX_CHARS) text.take(SNIPPET_MAX_CHARS - 1) + "…" else text
}

/** 去掉 utm_* / spm 跟踪参数、fragment 与路径末尾斜杠；非 http(s) 返回 null。 */
internal fun normalizeResultUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val uri = runCatching { URI(trimmed) }.getOrNull()
    if (uri == null) {
        return trimmed.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.lowercase() ?: return null
    val query = uri.rawQuery
        ?.split('&')
        ?.filter { part -> part.isNotEmpty() && !isTrackingParam(part.substringBefore('=')) }
        ?.joinToString("&")
        ?.takeIf { it.isNotEmpty() }
    var path = uri.rawPath.orEmpty()
    if (path.length > 1 && path.endsWith("/")) path = path.trimEnd('/')
    return buildString {
        append(scheme).append("://").append(host)
        if (uri.port != -1) append(':').append(uri.port)
        append(path.ifEmpty { "/" })
        if (query != null) append('?').append(query)
    }
}

private fun isTrackingParam(key: String): Boolean {
    val lower = key.lowercase()
    return lower.startsWith("utm_") || lower == "spm"
}

private fun hostOf(url: String): String? =
    runCatching { URI(url).host }.getOrNull()?.removePrefix("www.")