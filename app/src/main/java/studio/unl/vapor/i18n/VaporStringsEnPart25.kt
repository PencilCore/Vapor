// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 英文词典 · 分块 25（自定义服务商协议选择与模型启停开关）。 */
internal fun vEnExact25(): Map<String, String> = mapOf(
    "自定义提供商" to "Custom provider",
    "协议类型" to "Protocol type",
    "Anthropic 协议" to "Anthropic protocol",
    "Gemini 协议" to "Gemini protocol",
    "Messages API · Claude 官方及兼容网关" to "Messages API · Claude official and compatible gateways",
    "generateContent API · Google Gemini 及兼容网关" to "generateContent API · Google Gemini and compatible gateways",
    "Chat Completions · 各类兼容网关与本地服务" to "Chat Completions · compatible gateways and local services",
    "启用模型" to "Enable model",
    "切换协议只改变请求格式与默认地址，已填写的 API Key 与模型列表会保留。" to "Switching the protocol only changes the request format and default URL; your API key and model list are kept.",
    "换个关键词，或清除搜索后选择「自定义提供商」" to "Try another keyword, or clear the search and pick “Custom provider”",
    // 默认人格自定义与恢复默认
    "已自定义" to "Customized",
    "恢复默认人格" to "Restore default persona",
    "编辑默认人格" to "Edit default persona",
    "已恢复默认人格" to "Default persona restored",
    "恢复默认人格？" to "Restore default persona?",
    "默认人格的自定义设定会被清除，回到出厂的「不附加额外设定，保持 Vapor 默认风格」。" to "The default persona's custom settings will be cleared and reset to Vapor's factory default style with no extra instructions.",
)

internal fun vEnPattern25(): List<Pair<String, String>> = listOf(
    "停用 {}" to "Disable {}",
    "启用 {}" to "Enable {}",
)