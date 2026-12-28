// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

/** 一次搜索请求。 */
data class WebSearchRequest(
    val query: String,
    val maxResults: Int = 5,
)

/** 归一化后的单条搜索结果。 */
data class WebSearchResult(
    val title: String,
    val url: String,
    val snippet: String,
    val publishedAt: String? = null,
)

/** 归一化后的搜索响应。 */
data class WebSearchResponse(
    val query: String,
    val provider: String,
    val results: List<WebSearchResult>,
    val elapsedMs: Long = 0,
)

/** 带用户/模型可读文案的工具错误；不直接暴露给循环之外。 */
class WebToolException(message: String) : Exception(message)

/** 非 2xx 的 HTTP 响应；任何状态码都按请求失败重试一次（见 WebSearchClient.withRetry）。 */
internal class HttpFailure(val code: Int, val detail: String = "") : Exception("HTTP $code")

internal const val MSG_WEB_DISABLED = "联网搜索尚未开启：请到 设置 → 能力与性能 → 网络能力 打开开关并完成配置。"

internal const val MSG_DUCKDUCKGO_BLOCKED =
    "DuckDuckGo 暂时限制了自动查询（触发验证码或风控），请稍后重试或切换其他搜索服务商。"

internal const val MSG_BING_BLOCKED =
    "Bing 暂时限制了自动查询（触发人机校验或风控），请稍后重试或切换其他搜索服务商。"

internal fun missingConfigMessage(detail: String): String =
    "联网搜索尚未配置：$detail。请到 设置 → 能力与性能 → 网络能力 完成设置。"

internal fun httpErrorMessage(code: Int, providerId: String = WebProviderIds.TAVILY): String = when {
    providerId == WebProviderIds.DUCKDUCKGO && (code == 202 || code == 403 || code == 429) ->
        "DuckDuckGo 暂时限制了自动查询（HTTP $code），请稍后重试或切换其他搜索服务商。"
    providerId == WebProviderIds.BING && (code == 403 || code == 429) ->
        "Bing 暂时限制了自动查询（HTTP $code），请稍后重试或切换其他搜索服务商。"
    code == 401 || code == 403 -> "联网搜索鉴权失败（HTTP $code）：请检查 API Key 是否正确。"
    code == 429 -> "搜索服务限流（HTTP 429），请稍后再试。"
    code in 500..599 -> "搜索服务暂时不可用（HTTP $code）。"
    else -> "联网搜索请求失败（HTTP $code）。"
}