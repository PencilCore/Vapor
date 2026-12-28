// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 一行紧凑参数签名：`name(required, optional?, count: int, flag?: bool)`。
 *
 * 按需加载（DEFERRED）的工具不在模型请求的 tools 列表里，模型只能从系统提示的索引知道工具名；
 * 索引里带上参数名和必要的非字符串类型，模型第一次直接按名字调用时就能传对字段名，而不是靠猜
 * （典型错误：compose_sms 需要 number/body，模型却传了 address/text）。
 *
 * 约定：必填参数不带后缀，可选参数带 `?`；字符串是默认类型不写，其它类型写 `: int` / `: number` / `: bool` / `: array` / `: object`。
 * 完整参数说明仍然由 tool_search 激活后的 JSON Schema 提供。
 *
 * [requiredOnly] = true 时只列必填参数，可选参数省略并统一用 `…` 占位（`compose_sms(number, …)`）：
 * 系统提示的按需索引每轮都在，省掉可选参数名能明显压缩；完整参数表由 tool_search 返回。
 */
fun toolSignature(tool: Tool, requiredOnly: Boolean = false): String = toolSignature(tool.name, tool.parameters, requiredOnly)

fun toolSignature(tool: AgentTool, requiredOnly: Boolean = false): String = toolSignature(tool.name, tool.parameters, requiredOnly)

fun toolSignature(name: String, parameters: JsonObject, requiredOnly: Boolean = false): String {
    val properties = parameters["properties"] as? JsonObject ?: return name
    if (properties.isEmpty()) return name
    val required = (parameters["required"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        ?.toSet()
        .orEmpty()
    val requiredKeys = properties.keys.filter { it in required }
    val optionalKeys = properties.keys.filter { it !in required }
    if (requiredOnly) {
        val requiredParts = requiredKeys.map { key -> "$key${compactType(properties[key])}" }
        return when {
            optionalKeys.isEmpty() -> "$name(${requiredParts.joinToString(", ")})"
            requiredParts.isEmpty() -> "$name(…)"
            else -> "$name(${requiredParts.joinToString(", ")}, …)"
        }
    }
    val ordered = requiredKeys + optionalKeys
    val parts = ordered.map { key ->
        val optional = if (key in required) "" else "?"
        "$key$optional${compactType(properties[key])}"
    }
    return "$name(${parts.joinToString(", ")})"
}

/** 参数类型提示：字符串不写，其余只写最常见的几种短名；无法判断时留空。 */
private fun compactType(schema: JsonElement?): String {
    val obj = schema as? JsonObject ?: return ""
    val typeElement = obj["type"] ?: return ""
    val primary = when (typeElement) {
        is JsonPrimitive -> typeElement.contentOrNull
        is JsonArray -> typeElement.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.firstOrNull { it != "null" }
        else -> null
    } ?: return ""
    return when (primary) {
        "string" -> ""
        "integer" -> ": int"
        "number" -> ": number"
        "boolean" -> ": bool"
        "array" -> ": array"
        "object" -> ": object"
        else -> ""
    }
}