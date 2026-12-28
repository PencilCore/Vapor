// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 西班牙文词典 · 分块 25（selector de protocolo del proveedor personalizado e interruptor de modelos）。 */
internal fun vEsExact25(): Map<String, String> = mapOf(
    "自定义提供商" to "Proveedor personalizado",
    "协议类型" to "Tipo de protocolo",
    "Anthropic 协议" to "Protocolo Anthropic",
    "Gemini 协议" to "Protocolo Gemini",
    "Messages API · Claude 官方及兼容网关" to "Messages API · Claude oficial y pasarelas compatibles",
    "generateContent API · Google Gemini 及兼容网关" to "generateContent API · Google Gemini y pasarelas compatibles",
    "Chat Completions · 各类兼容网关与本地服务" to "Chat Completions · pasarelas compatibles y servicios locales",
    "启用模型" to "Activar modelo",
    "切换协议只改变请求格式与默认地址，已填写的 API Key 与模型列表会保留。" to "Cambiar el protocolo solo modifica el formato de solicitud y la URL predeterminada; la clave API y la lista de modelos se conservan.",
    "换个关键词，或清除搜索后选择「自定义提供商」" to "Prueba con otra palabra clave o limpia la búsqueda y elige «Proveedor personalizado»",
    // Personalidad predeterminada: personalización y restauración
    "已自定义" to "Personalizado",
    "恢复默认人格" to "Restaurar personalidad predeterminada",
    "编辑默认人格" to "Editar personalidad predeterminada",
    "已恢复默认人格" to "Personalidad predeterminada restaurada",
    "恢复默认人格？" to "¿Restaurar personalidad predeterminada?",
    "默认人格的自定义设定会被清除，回到出厂的「不附加额外设定，保持 Vapor 默认风格」。" to "La configuración personalizada de la personalidad predeterminada se borrará y volverá al estilo predeterminado de fábrica de Vapor, sin instrucciones adicionales.",
)

internal fun vEsPattern25(): List<Pair<String, String>> = listOf(
    "停用 {}" to "Desactivar {}",
    "启用 {}" to "Activar {}",
)