// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 繁體中文詞典 · 分塊 25（自訂服務商協定選擇與模型啟停開關）。 */
internal fun vZhHantExact25(): Map<String, String> = mapOf(
    "自定义提供商" to "自訂提供商",
    "协议类型" to "協定類型",
    "Anthropic 协议" to "Anthropic 協定",
    "Gemini 协议" to "Gemini 協定",
    "Messages API · Claude 官方及兼容网关" to "Messages API · Claude 官方及相容閘道",
    "generateContent API · Google Gemini 及兼容网关" to "generateContent API · Google Gemini 及相容閘道",
    "Chat Completions · 各类兼容网关与本地服务" to "Chat Completions · 各類相容閘道與本機服務",
    "启用模型" to "啟用模型",
    "切换协议只改变请求格式与默认地址，已填写的 API Key 与模型列表会保留。" to "切換協定只會改變請求格式與預設位址，已填寫的 API Key 與模型清單會保留。",
    "换个关键词，或清除搜索后选择「自定义提供商」" to "換個關鍵字，或清除搜尋後選擇「自訂提供商」",
    // 預設人格自訂與恢復預設
    "已自定义" to "已自訂",
    "恢复默认人格" to "恢復預設人格",
    "编辑默认人格" to "編輯預設人格",
    "已恢复默认人格" to "已恢復預設人格",
    "恢复默认人格？" to "恢復預設人格？",
    "默认人格的自定义设定会被清除，回到出厂的「不附加额外设定，保持 Vapor 默认风格」。" to "預設人格的自訂設定會被清除，回到出廠的「不附加額外設定，保持 Vapor 預設風格」。",
)

internal fun vZhHantPattern25(): List<Pair<String, String>> = listOf(
    "停用 {}" to "停用 {}",
    "启用 {}" to "啟用 {}",
)