// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 宽松读取 JSON：字段缺失、类型不符一律返回 null，由调用方降级处理。 */

internal fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject

internal fun JsonObject.string(key: String): String? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun JsonObject.intValue(key: String): Int? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return primitive.contentOrNull?.trim()?.toIntOrNull()
}

internal fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray

internal fun JsonPrimitive.intOrNull(): Int? = contentOrNull?.trim()?.toIntOrNull()