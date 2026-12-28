// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** MCP 协议常量（Streamable HTTP，2025-06-18 为主，兼容 2025-03-26 / 2024-11-05）。 */
object McpProtocol {
    const val LATEST = "2025-06-18"
    val SUPPORTED: List<String> = listOf("2025-06-18", "2025-03-26", "2024-11-05")
    const val JSON = "application/json"
    const val SSE = "text/event-stream"
}

/** MCP 调用 / 协议异常。code 为 JSON-RPC 错误码（如有），httpStatus 为 HTTP 状态码（如有）。 */
class McpException(
    message: String,
    val code: Int? = null,
    val httpStatus: Int? = null,
) : Exception(message)

/** 服务端对外暴露的一个 MCP 工具。 */
data class McpToolDef(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
)

/** 服务端每次调用携带的调用方信息（审计 / 权限判定 / 审批提示用）。 */
data class McpClientContext(
    val remoteAddress: String? = null,
    val userAgent: String? = null,
    val sessionId: String? = null,
)

/** MCP tools/call 的返回：content 为原始 MCP content 对象数组（text / image / …）。 */
data class McpCallResult(
    val content: List<JsonObject>,
    val isError: Boolean = false,
    val structuredContent: JsonElement? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("content", JsonArray(content))
        if (isError) put("isError", true)
        structuredContent?.let { put("structuredContent", it) }
    }

    companion object {
        fun text(text: String, isError: Boolean = false, structuredContent: JsonElement? = null): McpCallResult =
            McpCallResult(listOf(textPart(text)), isError = isError, structuredContent = structuredContent)

        fun textPart(text: String): JsonObject = buildJsonObject {
            put("type", "text")
            put("text", text)
        }

        fun imagePart(base64: String, mimeType: String): JsonObject = buildJsonObject {
            put("type", "image")
            put("data", base64)
            put("mimeType", mimeType)
        }
    }
}

/** 服务端工具宿主：listTools / callTool 由 App 层实现（桥接到 Vapor 的 ToolRegistry）。 */
interface McpServerHost {
    fun serverName(): String = "vapor"
    fun serverVersion(): String = "0.1.0"
    fun instructions(): String? = null
    suspend fun listTools(): List<McpToolDef>
    suspend fun callTool(name: String, arguments: JsonObject, context: McpClientContext): McpCallResult
}

/** MCP tools/list 返回的远程工具。 */
data class McpRemoteTool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
)

/** 从 content 对象里取文本（测试 / 适配层共用）。 */
internal fun JsonObject.mcpType(): String? = (this["type"] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.mcpText(): String? = (this["text"] as? JsonPrimitive)?.contentOrNull