// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Minimal JSON Schema validator with the same coercion spirit as pi-schema
 * (`compile(schema, { coerce: true })`): numeric strings to numbers, "true"/"false"
 * to booleans, a single value to a one-item array, null in an optional property dropped.
 *
 * Supported keywords: type, properties, required, additionalProperties (boolean),
 * items, enum, minimum, maximum, minLength, maxLength, pattern, anyOf, oneOf, allOf, nullable.
 */
object ToolArgumentValidator {
    private val prettyJson = Json { prettyPrint = true }

    private data class SchemaError(val path: String, val message: String)

    fun validateToolArguments(tool: Tool, toolCall: ToolCallContent): JsonElement =
        validateToolArguments(tool.name, tool.parameters, toolCall)

    fun validateToolArguments(tool: AgentTool, toolCall: ToolCallContent): JsonElement =
        validateToolArguments(tool.name, tool.parameters, toolCall)

    private fun validateToolArguments(toolName: String, parameters: JsonObject, toolCall: ToolCallContent): JsonElement {
        toolCall.argumentsError?.let {
            throw IllegalArgumentException("Invalid arguments for tool \"$toolName\": $it")
        }
        val errors = mutableListOf<SchemaError>()
        val coerced = coerce(parameters, toolCall.arguments, "", errors)
        if (errors.isEmpty() && coerced != null) return coerced

        val details = errors.joinToString("\n") { error ->
            "  - ${if (error.path.isEmpty()) "root" else error.path}: ${error.message}"
        }
        val received = prettyJson.encodeToString(
            JsonElement.serializer(),
            toolCall.arguments,
        )
        // 校验失败时把该工具的参数签名一并带上：模型往往只是写错了字段名或缺了必填项，
        // 看到 number/body? 这样的签名就能立刻按正确名字重试，而不是连续猜错。
        val signature = toolSignature(toolName, parameters)
        throw IllegalArgumentException(
            "Validation failed for tool \"$toolName\":\n$details\n\nExpected parameters: $signature\nReceived arguments:\n$received",
        )
    }

    private fun coerce(
        schema: JsonElement,
        value: JsonElement,
        path: String,
        errors: MutableList<SchemaError>,
    ): JsonElement? {
        if (schema !is JsonObject) return value

        // Combinators
        (schema["anyOf"] as? JsonArray)?.let { branches ->
            return matchBranches(branches, value, path, errors, "anyOf")
        }
        (schema["oneOf"] as? JsonArray)?.let { branches ->
            return matchBranches(branches, value, path, errors, "oneOf")
        }
        (schema["allOf"] as? JsonArray)?.let { branches ->
            var current = value
            for (branch in branches) {
                val next = coerce(branch, current, path, errors) ?: return null
                current = next
            }
            return current
        }

        val types = typesOf(schema)

        // null handling
        if (value is JsonNull) {
            if (types.isEmpty() || "null" in types || schema["nullable"]?.jsonPrimitive?.booleanOrNull == true ||
                schema["properties"] == null && schema["items"] == null && schema["enum"] == null
            ) {
                return value
            }
            errors.add(SchemaError(path, "expected ${types.joinToString(" or ")}, got null"))
            return null
        }

        val effectiveType = types.firstOrNull { it != "null" }
        val coercedValue = when {
            effectiveType == "object" || (effectiveType == null && schema["properties"] != null) ->
                coerceObject(schema, value, path, errors)
            effectiveType == "array" || (effectiveType == null && schema["items"] != null) ->
                coerceArray(schema, value, path, errors)
            effectiveType == "string" -> coerceString(value, path, errors)
            effectiveType == "number" || effectiveType == "integer" ->
                coerceNumber(value, path, errors, integer = effectiveType == "integer")
            effectiveType == "boolean" -> coerceBoolean(value, path, errors)
            effectiveType == "null" -> {
                errors.add(SchemaError(path, "expected null"))
                null
            }
            else -> value
        } ?: return null

        // enum 校验放在类型强制转换之后：数值枚举被模型以字符串 "1" 传进来时先转成 1 再比对。
        (schema["enum"] as? JsonArray)?.let { options ->
            val ok = options.any { option ->
                option == coercedValue ||
                    (option is JsonPrimitive && coercedValue is JsonPrimitive &&
                        option.isString == coercedValue.isString && option.content == coercedValue.content)
            }
            if (!ok) {
                errors.add(
                    SchemaError(
                        path,
                        "must be one of ${options.joinToString(", ") { it.toString() }}",
                    ),
                )
                return null
            }
        }

        if (coercedValue is JsonPrimitive) {
            if (coercedValue.isString) {
                val length = coercedValue.content.length
                (schema["minLength"] as? JsonPrimitive)?.intOrNull?.let {
                    if (length < it) errors.add(SchemaError(path, "must be at least $it characters"))
                }
                (schema["maxLength"] as? JsonPrimitive)?.intOrNull?.let {
                    if (length > it) errors.add(SchemaError(path, "must be at most $it characters"))
                }
                (schema["pattern"] as? JsonPrimitive)?.contentOrNull?.let { raw ->
                    val regex = runCatching { Regex(raw) }.getOrNull()
                    if (regex != null && !regex.containsMatchIn(coercedValue.content)) {
                        errors.add(SchemaError(path, "must match pattern $raw"))
                    }
                }
            } else {
                val number = coercedValue.content.toDoubleOrNull()
                if (number != null) {
                    (schema["minimum"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.let {
                        if (number < it) errors.add(SchemaError(path, "must be >= $it"))
                    }
                    (schema["maximum"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.let {
                        if (number > it) errors.add(SchemaError(path, "must be <= $it"))
                    }
                }
            }
        }
        return coercedValue
    }

    private fun matchBranches(
        branches: JsonArray,
        value: JsonElement,
        path: String,
        errors: MutableList<SchemaError>,
        keyword: String,
    ): JsonElement? {
        var lastBranchErrors: List<SchemaError> = emptyList()
        for (branch in branches) {
            val branchErrors = mutableListOf<SchemaError>()
            val coerced = coerce(branch, value, path, branchErrors)
            if (branchErrors.isEmpty() && coerced != null) return coerced
            lastBranchErrors = branchErrors
        }
        errors.add(
            SchemaError(
                path,
                "does not match $keyword" + if (lastBranchErrors.isNotEmpty()) " (${lastBranchErrors.first().message})" else "",
            ),
        )
        return null
    }

    private fun coerceObject(
        schema: JsonObject,
        value: JsonElement,
        path: String,
        errors: MutableList<SchemaError>,
    ): JsonElement? {
        if (value !is JsonObject) {
            errors.add(SchemaError(path, "expected object, got ${describe(value)}"))
            return null
        }
        val properties = schema["properties"] as? JsonObject
        val required = (schema["required"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
        val additional = schema["additionalProperties"]
        val result = LinkedHashMap<String, JsonElement>()

        for (key in required) {
            if (!value.containsKey(key) || value[key] is JsonNull) {
                errors.add(SchemaError(childPath(path, key), "missing"))
            }
        }

        for ((key, raw) in value) {
            val propSchema = properties?.get(key)
            if (propSchema == null) {
                if (additional is JsonPrimitive &&
                    (additional.booleanOrNull == false ||
                        (additional.isString && additional.contentOrNull.equals("false", ignoreCase = true)))
                ) {
                    if (key !in required) {
                        errors.add(SchemaError(childPath(path, key), "unexpected property"))
                    }
                } else {
                    result[key] = raw
                }
                continue
            }
            if (raw is JsonNull) {
                // null in an optional property is dropped
                if (key in required) {
                    errors.add(SchemaError(childPath(path, key), "expected non-null value"))
                }
                continue
            }
            val coerced = coerce(propSchema, raw, childPath(path, key), errors)
            if (coerced != null) result[key] = coerced
        }

        return JsonObject(result)
    }

    private fun coerceArray(
        schema: JsonObject,
        value: JsonElement,
        path: String,
        errors: MutableList<SchemaError>,
    ): JsonElement? {
        val itemSchema = schema["items"]
        if (value is JsonArray) {
            val result = ArrayList<JsonElement>(value.size)
            value.forEachIndexed { index, item ->
                val itemPath = childPath(path, index.toString())
                if (itemSchema != null) {
                    val coerced = coerce(itemSchema, item, itemPath, errors)
                    if (coerced != null) result.add(coerced)
                } else {
                    result.add(item)
                }
            }
            return JsonArray(result)
        }
        // Coercion: a single value becomes a one-item array
        if (itemSchema != null) {
            val coerced = coerce(itemSchema, value, childPath(path, "0"), errors)
            return if (coerced != null) JsonArray(listOf(coerced)) else null
        }
        return JsonArray(listOf(value))
    }

    private fun coerceString(value: JsonElement, path: String, errors: MutableList<SchemaError>): JsonElement? {
        if (value is JsonPrimitive && value.isString) return value
        if (value is JsonPrimitive) return JsonPrimitive(value.content)
        // 模型常把「JSON 字符串」参数直接传成真正的数组 / 对象（如 display 的 steps 写成 [...]）。
        // 按紧凑 JSON 文本接收，别回一条 validation failed 让整轮空转（运行时解析本来就两种都认）。
        if (value is JsonArray || value is JsonObject) return JsonPrimitive(value.toString())
        errors.add(SchemaError(path, "expected string, got ${describe(value)}"))
        return null
    }

    private fun coerceNumber(
        value: JsonElement,
        path: String,
        errors: MutableList<SchemaError>,
        integer: Boolean,
    ): JsonElement? {
        if (value !is JsonPrimitive) {
            errors.add(SchemaError(path, "expected ${if (integer) "integer" else "number"}, got ${describe(value)}"))
            return null
        }
        if (!value.isString) {
            val number = value.doubleOrNull
            if (number == null) {
                errors.add(SchemaError(path, "expected ${if (integer) "integer" else "number"}, got ${describe(value)}"))
                return null
            }
            return value
        }
        val text = value.content.trim()
        if (integer) {
            val long = text.toLongOrNull()
            if (long != null) return JsonPrimitive(long)
            val double = text.toDoubleOrNull()
            if (double != null && double == Math.floor(double) && !double.isInfinite()) {
                return JsonPrimitive(double.toLong())
            }
            errors.add(SchemaError(path, "expected integer, got string"))
            return null
        }
        val double = text.toDoubleOrNull()
        if (double == null) {
            errors.add(SchemaError(path, "expected number, got string"))
            return null
        }
        return JsonPrimitive(double).let { prim ->
            if (prim.doubleOrNull != null && text.toLongOrNull() != null && !text.contains('.')) JsonPrimitive(text.toLong()) else prim
        }
    }

    private fun coerceBoolean(value: JsonElement, path: String, errors: MutableList<SchemaError>): JsonElement? {
        if (value !is JsonPrimitive) {
            errors.add(SchemaError(path, "expected boolean, got ${describe(value)}"))
            return null
        }
        if (!value.isString) {
            if (value.booleanOrNull != null) return value
            errors.add(SchemaError(path, "expected boolean, got number"))
            return null
        }
        return when (value.content.trim().lowercase()) {
            "true" -> JsonPrimitive(true)
            "false" -> JsonPrimitive(false)
            else -> {
                errors.add(SchemaError(path, "expected boolean, got string"))
                null
            }
        }
    }

    private fun typesOf(schema: JsonObject): List<String> {
        val typeElement = schema["type"] ?: return emptyList()
        return when (typeElement) {
            is JsonPrimitive -> listOfNotNull(typeElement.contentOrNull)
            is JsonArray -> typeElement.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            else -> emptyList()
        }
    }

    private fun childPath(path: String, child: String): String = if (path.isEmpty()) child else "$path.$child"

    private fun describe(value: JsonElement): String = when {
        value is JsonObject -> "object"
        value is JsonArray -> "array"
        value is JsonNull -> "null"
        value is JsonPrimitive -> if (value.isString) "string" else "number"
        else -> "value"
    }
}