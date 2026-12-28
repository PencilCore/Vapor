// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 工具声明的体检工具：静态检查 JSON Schema 是否自洽（参数名、必填项、类型），
 * 并能按 schema 生成一份最小合法参数，用 [ToolArgumentValidator] 跑一遍验证。
 *
 * 用途：单元测试里对全部工具逐个自检，避免某个工具因为 schema 写错 / 必填项漏写 /
 * 参数名与实现不一致而在真机上表现为「模型一调用就报 Validation failed」。
 */
object ToolSchemaAudit {
    private val allowedTypes = setOf("string", "number", "integer", "boolean", "array", "object", "null")

    /** 返回问题列表；空列表表示 schema 自洽。 */
    fun audit(tool: Tool): List<String> = audit(tool.name, tool.description, tool.parameters)

    fun audit(tool: AgentTool): List<String> = audit(tool.name, tool.description, tool.parameters)

    private fun audit(toolName: String, description: String, schema: JsonObject): List<String> {
        val problems = mutableListOf<String>()
        if (toolName.isBlank()) problems += "工具名为空"
        if (description.isBlank()) problems += "$toolName: description 为空"
        val type = (schema["type"] as? JsonPrimitive)?.contentOrNull
        if (type != "object") problems += "${toolName}: parameters.type 应为 object，实际为 ${type ?: "缺失"}"
        val properties = schema["properties"]
        if (properties !is JsonObject) {
            problems += "${toolName}: parameters.properties 缺失或不是对象"
        } else {
            for ((key, value) in properties) {
                if (key.isBlank()) problems += "${toolName}: 存在空参数名"
                auditSchema(toolName, key, value, problems)
            }
        }
        val required = schema["required"]
        if (required != null) {
            if (required !is JsonArray) {
                problems += "${toolName}: required 应为数组"
            } else {
                val names = required.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
                if (names.size != required.size) problems += "${toolName}: required 含非字符串项"
                val duplicates = names.groupingBy { it }.eachCount().filter { it.value > 1 }.keys
                if (duplicates.isNotEmpty()) problems += "${toolName}: required 重复项 $duplicates"
                val missing = names.filter { properties !is JsonObject || it !in properties }
                if (missing.isNotEmpty()) problems += "${toolName}: required 声明的参数不在 properties 里：$missing"
            }
        }
        return problems
    }

    private fun auditSchema(toolName: String, path: String, schema: JsonElement, problems: MutableList<String>) {
        if (schema !is JsonObject) {
            problems += "$toolName.$path: 参数定义应为对象"
            return
        }
        val typeElement = schema["type"]
        if (typeElement != null) {
            val types = when (typeElement) {
                is JsonPrimitive -> listOfNotNull(typeElement.contentOrNull)
                is JsonArray -> typeElement.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                else -> emptyList()
            }
            if (types.isEmpty()) problems += "$toolName.$path: type 为空"
            types.filter { it !in allowedTypes }.forEach { problems += "$toolName.$path: 未知类型 $it" }
            if ("array" in types) {
                val items = schema["items"]
                if (items == null) problems += "$toolName.$path: array 类型缺少 items"
                else auditSchema(toolName, "$path[]", items, problems)
            }
            if ("object" in types) {
                val nested = schema["properties"]
                if (nested == null) {
                    problems += "$toolName.$path: object 类型缺少 properties"
                } else if (nested is JsonObject) {
                    for ((key, value) in nested) auditSchema(toolName, "$path.$key", value, problems)
                } else {
                    problems += "$toolName.$path: properties 不是对象"
                }
            }
        }
        val enumValues = schema["enum"]
        if (enumValues != null && enumValues !is JsonArray) problems += "$toolName.$path: enum 应为数组"
        for (keyword in listOf("anyOf", "oneOf", "allOf")) {
            val branches = schema[keyword] ?: continue
            if (branches !is JsonArray || branches.isEmpty()) {
                problems += "$toolName.$path: $keyword 应为非空数组"
            } else {
                branches.forEachIndexed { index, branch -> auditSchema(toolName, "$path.$keyword[$index]", branch, problems) }
            }
        }
        if (typeElement == null && enumValues == null && schema["anyOf"] == null && schema["oneOf"] == null && schema["allOf"] == null) {
            problems += "$toolName.$path: 既没有 type 也没有 enum/anyOf/oneOf/allOf"
        }
    }

    /**
     * 按 schema 生成一份最小合法参数（只填必填项；[includeOptional] 为 true 时把可选参数也填上）。
     * 生成结果应能通过 [ToolArgumentValidator.validateToolArguments]。
     */
    fun sampleArguments(tool: AgentTool, includeOptional: Boolean = false): JsonObject =
        sampleArguments(tool.parameters, includeOptional)

    fun sampleArguments(tool: Tool, includeOptional: Boolean = false): JsonObject =
        sampleArguments(tool.parameters, includeOptional)

    fun sampleArguments(schema: JsonObject, includeOptional: Boolean = false): JsonObject {
        val properties = schema["properties"] as? JsonObject ?: return JsonObject(emptyMap())
        val required = (schema["required"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.toSet()
            .orEmpty()
        val result = LinkedHashMap<String, JsonElement>()
        for ((key, propSchema) in properties) {
            if (!includeOptional && key !in required) continue
            result[key] = sampleValue(propSchema, key)
        }
        return JsonObject(result)
    }

    private fun sampleValue(schema: JsonElement, key: String): JsonElement {
        val obj = schema as? JsonObject ?: return JsonPrimitive("sample")
        (obj["enum"] as? JsonArray)?.firstOrNull()?.let { return it }
        for (keyword in listOf("anyOf", "oneOf")) {
            val branches = obj[keyword] as? JsonArray ?: continue
            val branch = branches.firstOrNull { (it as? JsonObject)?.get("type")?.let { t -> (t as? JsonPrimitive)?.contentOrNull } != "null" }
                ?: branches.firstOrNull()
            if (branch != null) return sampleValue(branch, key)
        }
        if (obj["allOf"] is JsonArray) {
            val merged = LinkedHashMap<String, JsonElement>()
            for (branch in obj["allOf"] as JsonArray) {
                val value = sampleValue(branch, key)
                if (value is JsonObject) merged.putAll(value)
            }
            return JsonObject(merged)
        }
        val type = when (val t = obj["type"]) {
            is JsonPrimitive -> t.contentOrNull
            is JsonArray -> t.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.firstOrNull { it != "null" }
            else -> null
        } ?: if (obj["properties"] != null) "object" else "string"
        return when (type) {
            "integer" -> {
                val minimum = (obj["minimum"] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() } ?: 1L
                JsonPrimitive(maxOf(minimum, 1L))
            }
            "number" -> {
                val minimum = (obj["minimum"] as? JsonPrimitive)?.let { it.doubleOrNull } ?: 1.0
                JsonPrimitive(maxOf(minimum, 1.0))
            }
            "boolean" -> JsonPrimitive(true)
            "array" -> {
                val items = obj["items"]
                val minItems = (obj["minItems"] as? JsonPrimitive)?.intOrNull ?: 0
                val count = maxOf(minItems, 1)
                JsonArray(List(count) { sampleValue(items ?: JsonObject(emptyMap()), key) })
            }
            "object" -> sampleNestedObject(obj)
            "null" -> JsonNull
            else -> {
                val minLength = (obj["minLength"] as? JsonPrimitive)?.intOrNull ?: 1
                JsonPrimitive("x".repeat(maxOf(minLength, 1)))
            }
        }
    }

    private fun sampleNestedObject(schema: JsonObject): JsonObject {
        val properties = schema["properties"] as? JsonObject ?: return JsonObject(emptyMap())
        val required = (schema["required"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.toSet()
            .orEmpty()
        val result = LinkedHashMap<String, JsonElement>()
        for ((key, value) in properties) {
            if (key in required) result[key] = sampleValue(value, key)
        }
        return JsonObject(result)
    }
}