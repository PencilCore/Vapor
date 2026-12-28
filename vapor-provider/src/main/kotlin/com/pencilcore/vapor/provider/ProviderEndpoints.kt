// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider

/**
 * 三种协议各自的 URL 解析与默认端点。
 * 用户填写 Base URL 的习惯各不相同（带不带 /v1、带不带 /messages、末尾有没有斜杠），
 * 统一在这里归一，Provider 实现与模型目录抓取共用同一套规则。
 */
object ProviderEndpoints {
    const val ANTHROPIC_DEFAULT_BASE_URL = "https://api.anthropic.com/v1"
    const val ANTHROPIC_VERSION = "2023-06-01"
    const val GEMINI_DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"

    /** Anthropic Messages 端点：`https://api.anthropic.com` / `.../v1` / `.../v1/messages` 都能落到 `/v1/messages`。 */
    fun anthropicMessagesUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "Model baseUrl must not be empty" }
        if (trimmed.endsWith("/messages")) return trimmed
        return if (trimmed.endsWith("/v1")) "$trimmed/messages" else "$trimmed/v1/messages"
    }

    /** Anthropic 模型目录端点（GET）：与 messages 同源，落到 `/v1/models`。 */
    fun anthropicModelsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "Model baseUrl must not be empty" }
        val root = trimmed.removeSuffix("/messages")
        return when {
            root.endsWith("/models") -> root
            root.endsWith("/v1") -> "$root/models"
            else -> "$root/v1/models"
        }
    }

    /** Gemini 的模型名可带 `models/` 前缀（目录接口就返回这种）；拼进路径前统一去掉。 */
    fun geminiModelId(modelId: String): String = modelId.trim().removePrefix("models/")

    /**
     * Gemini 流式生成端点：`{base}/models/{model}:streamGenerateContent?alt=sse`。
     * baseUrl 形如 `https://generativelanguage.googleapis.com/v1beta`（也可自带到 `/models` 结尾的中转地址）。
     */
    fun geminiStreamUrl(baseUrl: String, modelId: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "Model baseUrl must not be empty" }
        val id = geminiModelId(modelId)
        require(id.isNotEmpty()) { "Model id must not be empty" }
        if (trimmed.contains(":streamGenerateContent")) {
            return if (trimmed.contains("alt=sse")) trimmed else "$trimmed&alt=sse"
        }
        val endpoint = if (trimmed.endsWith("/models")) "$trimmed/$id:streamGenerateContent" else "$trimmed/models/$id:streamGenerateContent"
        return "$endpoint?alt=sse"
    }

    /** Gemini 模型目录端点（GET）：`{base}/models`。 */
    fun geminiModelsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "Model baseUrl must not be empty" }
        return if (trimmed.endsWith("/models")) trimmed else "$trimmed/models"
    }
}