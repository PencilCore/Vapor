// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.mcp

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ContentBlock
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.mcp.McpClient
import com.pencilcore.vapor.mcp.McpRemoteTool
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * 把一个远程 MCP 工具包成 Vapor 的 [AgentTool]：
 * - 参数 schema 原样透传（补齐 type / properties），validateArguments = false，交给远程服务端校验；
 * - 执行走 [McpClient.callTool]，content 映射为 TextContent / ImageContent；
 * - 远程失败不抛异常，返回 isError = true 的清晰文本，避免打断模型回合。
 */
object McpToolAdapter {
    private const val MAX_DESCRIPTION_CHARS = 1800

    fun create(
        localName: String,
        serverName: String,
        remote: McpRemoteTool,
        client: McpClient,
    ): AgentTool {
        val desc = buildString {
            append("External MCP tool `").append(remote.name).append("` from server \"").append(serverName).append("\".")
            val body = remote.description.trim()
            if (body.isNotEmpty()) {
                append('\n')
                append(if (body.length > MAX_DESCRIPTION_CHARS) body.take(MAX_DESCRIPTION_CHARS) + "…" else body)
            }
        }
        return AgentTool(
            name = localName,
            description = desc,
            parameters = normalizeInputSchema(remote.inputSchema),
            label = "MCP · $serverName · ${remote.name}",
            validateArguments = false,
        ) { _, params, _, _ ->
            val args = params as? JsonObject ?: JsonObject(emptyMap())
            try {
                val result = client.callTool(remote.name, args)
                val blocks = result.content.mapNotNull { part ->
                    when (part["type"]?.jsonPrimitive?.contentOrNull) {
                        "text" -> TextContent(part["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                        "image" -> {
                            val data = part["data"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            val mime = part["mimeType"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                                ?: "image/png"
                            if (data.isEmpty()) TextContent("[image content]") else ImageContent(data, mime)
                        }
                        else -> TextContent(part.toString())
                    }
                }.ifEmpty {
                    val structured = result.structuredContent
                    listOf(TextContent(if (structured != null) structured.toString() else ""))
                }
                AgentToolResult<Any?>(
                    content = blocks,
                    structuredContent = result.structuredContent,
                    isError = result.isError,
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                AgentToolResult<Any?>(
                    content = listOf(TextContent("MCP tool `${remote.name}` on server \"$serverName\" failed: ${t.message ?: t.javaClass.simpleName}")),
                    isError = true,
                )
            }
        }
    }

    /** 远程 inputSchema 补齐 `type: object` 与空的 `properties`，其余字段原样保留。 */
    fun normalizeInputSchema(schema: JsonObject): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(schema)
        val type = out["type"] as? JsonPrimitive
        if (type == null || type.contentOrNull.isNullOrBlank()) out["type"] = JsonPrimitive("object")
        if (out["properties"] !is JsonObject) out["properties"] = JsonObject(emptyMap())
        return JsonObject(out)
    }
}