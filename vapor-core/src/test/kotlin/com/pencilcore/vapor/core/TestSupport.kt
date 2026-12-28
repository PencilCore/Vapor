// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

val testModel = Model(id = "test-model", name = "Test Model", provider = "test", baseUrl = "http://localhost")

class RecordingStreamFn(
    private val responder: (Int, TranscriptContext) -> Flow<AssistantMessageEvent>,
) : StreamFn {
    val contexts = mutableListOf<TranscriptContext>()

    override fun stream(model: Model, context: TranscriptContext, options: StreamOptions): Flow<AssistantMessageEvent> {
        val index = contexts.size
        contexts.add(context)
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
    val blocks = mutableListOf<ContentBlock>()
    for (call in calls) {
        val idx = blocks.size
        val emptyBlock = ToolCallContent(id = call.id, name = call.name)
        blocks.add(emptyBlock)
        emit(AssistantMessageEvent.ToolCallStart(idx, base.copy(content = blocks.toList())))
        emit(AssistantMessageEvent.ToolCallDelta(idx, call.argumentsJson, base.copy(content = blocks.toList())))
        val parsed = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }
            .getOrElse { JsonObject(emptyMap()) }
        val finalBlock = emptyBlock.copy(arguments = parsed)
        blocks[idx] = finalBlock
        emit(AssistantMessageEvent.ToolCallEnd(idx, finalBlock, base.copy(content = blocks.toList())))
    }
    val finalMessage = base.copy(content = blocks.toList(), stopReason = stopReason)
    emit(AssistantMessageEvent.Done(stopReason, finalMessage))
}

fun makeTool(
    name: String,
    executionMode: ToolExecutionMode? = null,
    parameters: JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("value", buildJsonObject { put("type", "string") })
        })
    },
    pauseStaleExempt: ((kotlinx.serialization.json.JsonElement) -> Boolean)? = null,
    independentBatch: ((kotlinx.serialization.json.JsonElement) -> Boolean)? = null,
    execute: suspend (String, kotlinx.serialization.json.JsonElement, AbortSignal?, ToolUpdateCallback?) -> AgentToolResult<*> = { _, _, _, _ ->
        AgentToolResult<Any?>(content = listOf(TextContent("ok")), details = null)
    },
): AgentTool = AgentTool(
    name = name,
    description = "test tool $name",
    parameters = parameters,
    executionMode = executionMode,
    pauseStaleExempt = pauseStaleExempt,
    independentBatch = independentBatch,
    execute = execute,
)

fun okResult(text: String = "ok"): AgentToolResult<Any?> =
    AgentToolResult<Any?>(content = listOf(TextContent(text)), details = null)

fun jsonString(text: String): JsonPrimitive = JsonPrimitive(text)