// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider

/**
 * 服务商协议类型（对应 `ProviderProfile.type`），并给出派生的 wire 名称。
 *
 * 目前支持三种：
 * - [OPENAI]：OpenAI 兼容的 Chat Completions（`/chat/completions`，SSE）；
 * - [ANTHROPIC]：Anthropic 原生 Messages API（`/v1/messages`，SSE）；
 * - [GEMINI]：Google Gemini 原生 generateContent API（`/v1beta/models/{model}:streamGenerateContent`，SSE）。
 */
object ProviderApi {
    const val OPENAI = "openai"
    const val ANTHROPIC = "anthropic"
    const val GEMINI = "gemini"

    /** 用户可选项，顺序即界面展示顺序（Anthropic → Gemini → OpenAI 兼容）。 */
    val supported: List<String> = listOf(ANTHROPIC, GEMINI, OPENAI)

    /** 把历史配置 / 别称归一成三种标准取值之一；未知值按 OpenAI 兼容处理。 */
    fun normalize(raw: String?): String {
        val value = raw?.trim()?.lowercase().orEmpty()
        return when {
            value == ANTHROPIC || value == "anthropic-messages" || value.contains("anthropic") -> ANTHROPIC
            value == GEMINI || value == "gemini-generative-ai" || value == "google-generative-ai" ||
                value.contains("gemini") || value.contains("google") -> GEMINI
            else -> OPENAI
        }
    }

    /** 写进 `Model.api` 的协议标识，[ProviderRegistry] 依此路由到对应实现。 */
    fun modelApi(raw: String?): String = when (normalize(raw)) {
        ANTHROPIC -> "anthropic-messages"
        GEMINI -> "gemini-generative-ai"
        else -> "openai-completions"
    }

    /** 写进 `Model.provider` 的协议名。 */
    fun providerName(raw: String?): String = normalize(raw)
}