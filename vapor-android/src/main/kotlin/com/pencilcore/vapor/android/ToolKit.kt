// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ToolExecutionMode
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 工具层公共小工具：JSON Schema、参数读取、结果构造与设备工具装配。 */

internal fun okResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = false)

/** 同时携带文本元数据与一张图片（如浏览器截图）的工具结果，供视觉模型直接看图。 */
internal fun okResultWithImage(
    text: String,
    imageBase64: String?,
    mimeType: String = "image/jpeg",
): AgentToolResult<Any?> {
    val blocks = buildList {
        add(TextContent(text))
        if (!imageBase64.isNullOrBlank()) add(ImageContent(data = imageBase64, mimeType = mimeType))
    }
    return AgentToolResult(content = blocks, details = null, isError = false)
}

internal fun errorResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = true, terminate = false)

/** 与 [errorResult] 相同，但同时附带一张图片（如连续执行中止时的动作后画面）：视觉模型失败时也能看到当前界面。 */
internal fun errorResultWithImage(
    text: String,
    imageBase64: String?,
    mimeType: String = "image/jpeg",
): AgentToolResult<Any?> {
    val blocks = buildList {
        add(TextContent(text))
        if (!imageBase64.isNullOrBlank()) add(ImageContent(data = imageBase64, mimeType = mimeType))
    }
    return AgentToolResult(content = blocks, details = null, isError = true, terminate = false)
}

/** 与旧 DeviceTools 内部写法兼容：先放一个空 properties，再执行 block 覆盖。 */
internal fun objectSchema(schema: JsonObjectBuilder.() -> Unit = {}): JsonObject =
    buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {})
        schema()
    }

internal fun toolSchema(required: List<String> = emptyList(), build: JsonObjectBuilder.() -> Unit = {}): JsonObject =
    buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject(build))
        if (required.isNotEmpty()) {
            put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
        }
    }

internal fun stringParam(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
}

internal fun intParam(description: String): JsonObject = buildJsonObject {
    put("type", "integer")
    put("description", description)
}

internal fun numberParam(description: String): JsonObject = buildJsonObject {
    put("type", "number")
    put("description", description)
}

internal fun boolParam(description: String): JsonObject = buildJsonObject {
    put("type", "boolean")
    put("description", description)
}

internal fun JsonElement?.stringArg(name: String): String? =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull

internal fun JsonElement?.intArg(name: String): Int? = stringArg(name)?.trim()?.toIntOrNull()

internal fun JsonElement?.longArg(name: String): Long? = stringArg(name)?.trim()?.toLongOrNull()

internal fun JsonElement?.doubleArg(name: String): Double? = stringArg(name)?.trim()?.toDoubleOrNull()

internal fun JsonElement?.boolArg(name: String): Boolean? {
    val raw = (this as? JsonObject)?.get(name) ?: return null
    val primitive = raw as? JsonPrimitive ?: return null
    return primitive.booleanOrNull ?: primitive.contentOrNull?.trim()?.lowercase()?.let {
        when (it) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> null
        }
    }
}

/** 装配一条设备工具。 */
internal fun deviceTool(
    name: String,
    description: String,
    label: String,
    parameters: JsonObject,
    capability: DeviceCapability,
    group: String,
    exposure: ToolExposure = ToolExposure.DEFERRED,
    sensitive: Boolean = false,
    tier: PermissionTier = PermissionTier.NORMAL,
    grantable: Boolean = false,
    executionMode: ToolExecutionMode? = null,
    pauseStaleExempt: ((JsonElement) -> Boolean)? = null,
    independentBatch: ((JsonElement) -> Boolean)? = null,
    execute: suspend (JsonElement) -> AgentToolResult<Any?>,
): DeviceTool {
    val tool = AgentTool(
        name = name,
        description = description,
        label = label,
        parameters = parameters,
        executionMode = executionMode,
        pauseStaleExempt = pauseStaleExempt,
        independentBatch = independentBatch,
    ) { _, params, _, _ ->
        execute(params)
    }
    return DeviceTool(
        tool = tool,
        capability = capability,
        group = group,
        exposure = exposure,
        sensitive = sensitive,
        tier = tier,
        grantable = grantable,
    )
}

/** 供各工具实现类使用的上下文包装。 */
internal class ToolEnv(val context: android.content.Context, val gate: CapabilityGate) {
    fun tool(
        name: String,
        description: String,
        label: String,
        parameters: JsonObject,
        capability: DeviceCapability,
        group: String,
        exposure: ToolExposure = ToolExposure.DEFERRED,
        sensitive: Boolean = false,
        tier: PermissionTier = PermissionTier.NORMAL,
        grantable: Boolean = false,
        executionMode: ToolExecutionMode? = null,
        pauseStaleExempt: ((JsonElement) -> Boolean)? = null,
        independentBatch: ((JsonElement) -> Boolean)? = null,
        execute: suspend (JsonElement) -> AgentToolResult<Any?>,
    ): DeviceTool = deviceTool(
        name = name,
        description = description,
        label = label,
        parameters = parameters,
        capability = capability,
        group = group,
        exposure = exposure,
        sensitive = sensitive,
        tier = tier,
        grantable = grantable,
        executionMode = executionMode,
        pauseStaleExempt = pauseStaleExempt,
        independentBatch = independentBatch,
        execute = execute,
    )
}