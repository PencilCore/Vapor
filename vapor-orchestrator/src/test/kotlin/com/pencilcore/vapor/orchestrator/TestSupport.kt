// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.TranscriptContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

val testModel = Model(id = "test-model", name = "Test Model", provider = "test", baseUrl = "http://localhost")

class RecordingStreamFn(
    private val responder: (Int, TranscriptContext) -> Flow<AssistantMessageEvent>,
) : StreamFn {
    val contexts = mutableListOf<TranscriptContext>()
    val optionsList = mutableListOf<StreamOptions>()

    override fun stream(model: Model, context: TranscriptContext, options: StreamOptions): Flow<AssistantMessageEvent> {
        val index = contexts.size
        contexts.add(context)
        optionsList.add(options)
        return responder(index, context)
    }
}

fun assistantBase(model: Model = testModel) = AssistantMessage(
    content = emptyList(),
    api = model.api,
    provider = model.provider,
    model = model.id,
)

fun textFlow(text: String, model: Model = testModel): Flow<AssistantMessageEvent> = flow {
    val base = assistantBase(model)
    emit(AssistantMessageEvent.Start(base))
    emit(AssistantMessageEvent.TextStart(0, base.copy(content = listOf(TextContent("")))))
    val streaming = base.copy(content = listOf(TextContent(text)))
    emit(AssistantMessageEvent.TextDelta(0, text, streaming))
    emit(AssistantMessageEvent.TextEnd(0, text, streaming))
    emit(AssistantMessageEvent.Done(StopReason.STOP, streaming.copy(stopReason = StopReason.STOP)))
}

data class ScriptedCall(val id: String, val name: String, val argumentsJson: String)

fun toolCallFlow(
    calls: List<ScriptedCall>,
    stopReason: StopReason = StopReason.TOOL_USE,
    model: Model = testModel,
): Flow<AssistantMessageEvent> = flow {
    val base = assistantBase(model)
    emit(AssistantMessageEvent.Start(base))
    val blocks = mutableListOf<com.pencilcore.vapor.core.ContentBlock>()
    for (call in calls) {
        val idx = blocks.size
        val emptyBlock = com.pencilcore.vapor.core.ToolCallContent(id = call.id, name = call.name)
        blocks.add(emptyBlock)
        emit(AssistantMessageEvent.ToolCallStart(idx, base.copy(content = blocks.toList())))
        emit(AssistantMessageEvent.ToolCallDelta(idx, call.argumentsJson, base.copy(content = blocks.toList())))
        val parsed = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrElse { JsonObject(emptyMap()) }
        val finalBlock = emptyBlock.copy(arguments = parsed)
        blocks[idx] = finalBlock
        emit(AssistantMessageEvent.ToolCallEnd(idx, finalBlock, base.copy(content = blocks.toList())))
    }
    val finalMessage = base.copy(content = blocks.toList(), stopReason = stopReason)
    emit(AssistantMessageEvent.Done(stopReason, finalMessage))
}

fun makeTool(
    name: String,
    description: String = "test tool $name",
    execute: suspend (String, JsonElement, com.pencilcore.vapor.core.AbortSignal?, com.pencilcore.vapor.core.ToolUpdateCallback?) -> AgentToolResult<*> = { _, _, _, _ ->
        okResult("ok")
    },
): AgentTool = AgentTool(
    name = name,
    description = description,
    parameters = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("value", buildJsonObject { put("type", "string") })
                put("task", buildJsonObject { put("type", "string") })
                put("query", buildJsonObject { put("type", "string") })
                put("tools", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
            },
        )
    },
    execute = execute,
)

fun okResult(text: String = "ok"): AgentToolResult<Any?> = AgentToolResult<Any?>(content = listOf(TextContent(text)), details = null)

@Suppress("unused")
private fun unused(messages: List<AgentMessage>) = messages.size