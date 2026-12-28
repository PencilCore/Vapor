// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.privacy.SensitiveFilter
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import studio.unl.vapor.memory.MemoryBank
import studio.unl.vapor.memory.MemoryDoc

internal const val MEMORY_TOOL_GROUP = "memory"

internal data class MemoryToolEntry(
    val tool: AgentTool,
    val exposure: ToolExposure = ToolExposure.DIRECT,
    val sensitive: Boolean = false,
)

private fun okResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = false)

private fun errorResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = true, terminate = false)

private fun strProp(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun boolProp(description: String): JsonObject = buildJsonObject {
    put("type", "boolean")
    put("description", description)
}

private fun intProp(description: String): JsonObject = buildJsonObject {
    put("type", "integer")
    put("description", description)
}

private fun schema(required: List<String> = emptyList(), block: JsonObjectBuilder.() -> Unit = {}): JsonObject =
    buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject(block))
        if (required.isNotEmpty()) {
            put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
        }
    }

internal fun JsonElement?.argStr(name: String): String? =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

/** 同 [argStr]，但保留原始空白与换行（整份文档类参数用，如 memory_write 的 content）。 */
internal fun JsonElement?.argRawStr(name: String): String? =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull

internal fun JsonElement?.argInt(name: String): Int? =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()

internal fun JsonElement?.argBool(name: String): Boolean? =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.let {
        when (it) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
    }

/**
 * 记忆工具组（group = "memory"）：整份记忆就是一份 `memory.md`（用户可见、可编辑，每轮原样拼进上下文）。
 * - `memory_read`：读取 memory.md 全文（上下文里通常会附上，被截断或想确认最新内容时用）；
 * - `memory_write`：用完整的新内容重写 memory.md。
 * 不再有逐条 id / 增删改查；闪记（三指上滑摘取）与结构化记录属于知识库，走 `kb_*` 工具。
 */
internal class MemoryTools {

    fun all(): List<MemoryToolEntry> = listOf(readTool(), writeTool())

    private fun readTool(): MemoryToolEntry = MemoryToolEntry(
        tool = AgentTool(
            name = "memory_read",
            description = "Read Vapor's local memory.md — the single markdown file that is assembled into every conversation as background about the user. " +
                "Its content is usually already attached to the context; call this when the attached copy was truncated or you need to confirm the latest content before editing. " +
                "To change it, call memory_write with the complete updated document.",
            label = "读取 memory.md",
            parameters = schema(),
        ) { _, _, _, _ ->
            val text = MemoryBank.content.trim()
            if (!MemoryDoc.hasEntries(text)) {
                okResult("memory.md 里还没有实际内容（只有模板）。可以用 memory_write 写入完整的新内容。")
            } else {
                okResult("memory.md（${text.length} 字，上限 ${MemoryBank.MAX_CHARS} 字）：\n<<<memory.md\n$text\n>>>")
            }
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

    private fun writeTool(): MemoryToolEntry = MemoryToolEntry(
        tool = AgentTool(
            name = "memory_write",
            description = "Replace Vapor's local memory.md with new complete content. " +
                "memory.md is assembled verbatim into every conversation as background about the user, so keep it short, well-organized in markdown sections, and up to date. " +
                "What belongs in it: durable, useful things — stable facts and preferences about the user (name, city, work/study, routines, likes & dislikes), important people or ongoing projects, and standing agreements. " +
                "What must NOT be written: one-off or transient details, secrets (passwords, verification codes, ID / card numbers, API keys). " +
                "Only call this when the user asks you to remember or forget something, or shares a lasting fact / preference worth keeping — not after every turn. " +
                "Read the existing memory.md first, merge or rewrite instead of piling up duplicates, and pass the COMPLETE updated document (including the parts you did not change).",
            label = "更新 memory.md",
            parameters = schema(required = listOf("content")) {
                put(
                    "content",
                    strProp(
                        "The complete new markdown content of memory.md, including unchanged sections. Max ${MemoryBank.MAX_CHARS} characters; keep it concise.",
                    ),
                )
            },
        ) { _, params, _, _ ->
            val raw = params.argRawStr("content")
                ?: return@AgentTool errorResult("Missing content parameter: pass the complete markdown text of memory.md (unchanged parts included).")
            val clean = MemoryDoc.normalize(raw)
            val sensitive = SensitiveFilter.hitAny(clean)
            if (sensitive != null) {
                return@AgentTool errorResult(
                    "Not saved: memory.md would contain ${sensitive.label} sensitive content. " +
                        "Remove passwords / verification codes / ID numbers / bank cards / API keys before saving.",
                )
            }
            val error = MemoryBank.save(clean)
            if (error != null) return@AgentTool errorResult(error)
            okResult(
                "Saved memory.md (${clean.trim().length} chars). It will be assembled into the conversation from the next turn on. " +
                    "Reply to the user now; do not repeat the file contents unless asked.",
            )
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )
}