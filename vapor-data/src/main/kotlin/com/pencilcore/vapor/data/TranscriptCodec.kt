// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.ContentBlock
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.OutputAnomaly
import com.pencilcore.vapor.core.OutputAnomalyKind
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ThinkingContent
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.Usage
import com.pencilcore.vapor.core.UserMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 把 agent 转录（用户 / 助手 / 工具结果消息）编码为 JSON，并可从 JSON 还原。
 * SystemMessage 不落盘：恢复时由编排层按当前提示词与工具表重新装配，
 * 否则旧提示词或旧工具声明会在恢复后继续生效。
 */
object TranscriptCodec {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 转录检查点的结构版本：
     * v0 = 旧格式（裸 JSON 数组）；
     * v1 = `{"version":1,"messages":[...]}`，新增版本字段后以后改结构可以按 [decode] 里的分支逐级升级。
     */
    const val CURRENT_SCHEMA_VERSION = 1

    /**
     * 检查点里图片块的占位文本。
     *
     * 截图 / 浏览器截图的 base64 单张可达数百 KB，而检查点会随每次落盘整体重写、启动时还会一次性恢复全部会话，
     * 原样保存曾让历史会话的转录累积到几十 MB 并把常驻堆撑高几十 MB（低内存机直接 OOM 闪退）。
     * 这里只保留「此处原本有一张图片」的提示，不再保存 base64；需要看图时模型重新调用工具截屏即可。
     */
    const val OMITTED_IMAGE_TEXT = "（历史图片已省略）"

    fun encode(messages: List<AgentMessage>): String {
        val array = buildJsonArray {
            for (message in messages) {
                when (message) {
                    is UserMessage -> add(encodeUser(message))
                    is AssistantMessage -> add(encodeAssistant(message))
                    is ToolResultMessage -> add(encodeToolResult(message))
                    is SystemMessage -> Unit
                    else -> Unit
                }
            }
        }
        val root = buildJsonObject {
            put("version", CURRENT_SCHEMA_VERSION)
            put("messages", array)
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun decode(raw: String?): List<AgentMessage> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val array: JsonArray = when (root) {
            // v0 旧格式：裸数组
            is JsonArray -> root
            is JsonObject -> {
                val version = (root["version"] as? JsonPrimitive)?.intOrNull ?: 0
                // 比当前代码更新的转录（降级安装）：不猜结构，按空转录处理；界面消息本身不受影响。
                if (version > CURRENT_SCHEMA_VERSION) return emptyList()
                root["messages"] as? JsonArray ?: return emptyList()
            }
            else -> return emptyList()
        }
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            runCatching { decodeMessage(obj) }.getOrNull()
        }
    }

    private fun encodeUser(message: UserMessage): JsonObject = buildJsonObject {
        put("role", "user")
        put("content", encodeBlocks(message.content))
        put("timestamp", message.timestamp)
    }

    private fun encodeAssistant(message: AssistantMessage): JsonObject = buildJsonObject {
        put("role", "assistant")
        put("content", encodeBlocks(message.content))
        put("api", message.api)
        put("provider", message.provider)
        put("model", message.model)
        message.responseModel?.let { put("responseModel", it) }
        message.responseId?.let { put("responseId", it) }
        put("usage", encodeUsage(message.usage))
        put("stopReason", message.stopReason.wire)
        message.errorMessage?.let { put("errorMessage", it) }
        message.rawStopReason?.let { put("rawStopReason", it) }
        put("timestamp", message.timestamp)
        message.durationMs?.let { put("durationMs", it) }
        message.thinkingLevel?.let { put("thinkingLevel", it.wire) }
        message.outputAnomaly?.let { anomaly ->
            put("anomalyKind", anomaly.kind.code)
            put("anomalyDetail", anomaly.detail)
        }
    }

    private fun encodeToolResult(message: ToolResultMessage): JsonObject = buildJsonObject {
        put("role", "toolResult")
        put("toolCallId", message.toolCallId)
        put("toolName", message.toolName)
        put("content", encodeBlocks(message.content))
        put("details", message.details ?: JsonNull)
        put("structuredContent", message.structuredContent ?: JsonNull)
        message.usage?.let { put("usage", encodeUsage(it)) }
        put("isError", message.isError)
        put("timestamp", message.timestamp)
        message.durationMs?.let { put("durationMs", it) }
    }

    private fun encodeBlocks(blocks: List<ContentBlock>): JsonArray = buildJsonArray {
        for (block in blocks) {
            when (block) {
                is TextContent -> add(
                    buildJsonObject {
                        put("type", "text")
                        put("text", block.text)
                        block.textSignature?.let { put("textSignature", it) }
                    },
                )
                is ImageContent -> add(
                    // 不落盘 base64：旧数据体积过大且恢复时全量进内存，见 OMITTED_IMAGE_TEXT 的说明。
                    buildJsonObject {
                        put("type", "text")
                        put("text", OMITTED_IMAGE_TEXT)
                    },
                )
                is ThinkingContent -> add(
                    buildJsonObject {
                        put("type", "thinking")
                        put("thinking", block.thinking)
                        block.thinkingSignature?.let { put("thinkingSignature", it) }
                        put("redacted", block.redacted)
                    },
                )
                is ToolCallContent -> add(
                    buildJsonObject {
                        put("type", "toolCall")
                        put("id", block.id)
                        put("name", block.name)
                        put("arguments", block.arguments)
                        block.thoughtSignature?.let { put("thoughtSignature", it) }
                        block.namespace?.let { put("namespace", it) }
                        block.argumentsError?.let { put("argumentsError", it) }
                    },
                )
            }
        }
    }

    private fun encodeUsage(usage: Usage): JsonObject = buildJsonObject {
        put("input", usage.input)
        put("output", usage.output)
        put("cacheRead", usage.cacheRead)
        put("cacheWrite", usage.cacheWrite)
        usage.reasoning?.let { put("reasoning", it) }
        put("totalTokens", usage.totalTokens)
        put(
            "cost",
            buildJsonObject {
                put("input", usage.cost.input)
                put("output", usage.cost.output)
                put("cacheRead", usage.cost.cacheRead)
                put("cacheWrite", usage.cost.cacheWrite)
                put("total", usage.cost.total)
            },
        )
    }

    private fun decodeMessage(obj: JsonObject): AgentMessage? = when (obj.string("role")) {
        "user" -> UserMessage(
            content = decodeBlocks(obj["content"]),
            timestamp = obj.long("timestamp") ?: 0L,
        )
        "assistant" -> AssistantMessage(
            content = decodeBlocks(obj["content"]),
            api = obj.string("api") ?: "unknown",
            provider = obj.string("provider") ?: "unknown",
            model = obj.string("model") ?: "unknown",
            responseModel = obj.string("responseModel"),
            responseId = obj.string("responseId"),
            usage = (obj["usage"] as? JsonObject)?.let(::decodeUsage) ?: Usage.EMPTY,
            stopReason = StopReason.entries.firstOrNull { it.wire == obj.string("stopReason") } ?: StopReason.STOP,
            errorMessage = obj.string("errorMessage"),
            rawStopReason = obj.string("rawStopReason"),
            timestamp = obj.long("timestamp") ?: 0L,
            durationMs = obj.long("durationMs"),
            thinkingLevel = ThinkingLevel.fromWire(obj.string("thinkingLevel")),
            outputAnomaly = decodeAnomaly(obj),
        )
        "toolResult" -> ToolResultMessage(
            toolCallId = obj.string("toolCallId") ?: return null,
            toolName = obj.string("toolName") ?: return null,
            content = decodeBlocks(obj["content"]),
            details = (obj["details"] as? JsonObject)?.let { it } ?: (obj["details"] as? JsonArray)?.let { it }
                ?: (obj["details"] as? JsonPrimitive)?.takeIf { it !is JsonNull },
            structuredContent = (obj["structuredContent"] as? JsonObject)?.let { it }
                ?: (obj["structuredContent"] as? JsonArray)?.let { it }
                ?: (obj["structuredContent"] as? JsonPrimitive)?.takeIf { it !is JsonNull },
            usage = (obj["usage"] as? JsonObject)?.let(::decodeUsage),
            isError = obj.bool("isError") ?: false,
            timestamp = obj.long("timestamp") ?: 0L,
            durationMs = obj.long("durationMs"),
        )
        else -> null
    }

    private fun decodeAnomaly(obj: JsonObject): OutputAnomaly? {
        val code = obj.string("anomalyKind") ?: return null
        val kind = OutputAnomalyKind.entries.firstOrNull { it.code == code } ?: return null
        return OutputAnomaly(kind = kind, detail = obj.string("anomalyDetail").orEmpty())
    }

    private fun decodeBlocks(element: JsonElement?): List<ContentBlock> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            when (obj.string("type")) {
                "text" -> TextContent(
                    text = obj.string("text").orEmpty(),
                    textSignature = obj.string("textSignature"),
                )
                // 旧版本检查点里还有带 data 的图片块：解码时同样降级为占位文本，避免 base64 重新进内存。
                "image" -> TextContent(text = OMITTED_IMAGE_TEXT)
                "thinking" -> ThinkingContent(
                    thinking = obj.string("thinking").orEmpty(),
                    thinkingSignature = obj.string("thinkingSignature"),
                    redacted = obj.bool("redacted") ?: false,
                )
                "toolCall" -> ToolCallContent(
                    id = obj.string("id").orEmpty(),
                    name = obj.string("name").orEmpty(),
                    arguments = obj["arguments"] as? JsonObject ?: JsonObject(emptyMap()),
                    thoughtSignature = obj.string("thoughtSignature"),
                    namespace = obj.string("namespace"),
                    argumentsError = obj.string("argumentsError"),
                )
                else -> null
            }
        }
    }

    private fun decodeUsage(obj: JsonObject): Usage {
        val cost = obj["cost"] as? JsonObject
        return Usage(
            input = obj.long("input") ?: 0L,
            output = obj.long("output") ?: 0L,
            cacheRead = obj.long("cacheRead") ?: 0L,
            cacheWrite = obj.long("cacheWrite") ?: 0L,
            reasoning = obj.long("reasoning"),
            totalTokens = obj.long("totalTokens") ?: 0L,
            cost = Usage.Cost(
                input = cost?.double("input") ?: 0.0,
                output = cost?.double("output") ?: 0.0,
                cacheRead = cost?.double("cacheRead") ?: 0.0,
                cacheWrite = cost?.double("cacheWrite") ?: 0.0,
                total = cost?.double("total") ?: 0.0,
            ),
        )
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull

    private fun JsonObject.double(key: String): Double? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull
}