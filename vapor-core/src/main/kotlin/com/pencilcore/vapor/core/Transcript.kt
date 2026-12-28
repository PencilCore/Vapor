// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

/**
 * Transcript replay helpers (port of `pi-ai/src/utils/transcript.ts`).
 * System messages in the transcript carry both the prompt and tool declarations.
 */

fun createInitialSystemMessage(systemPrompt: String?, tools: List<Tool>?): SystemMessage? {
    val hasSystemPrompt = !systemPrompt.isNullOrEmpty()
    val hasTools = !tools.isNullOrEmpty()
    if (!hasSystemPrompt && !hasTools) return null
    return SystemMessage(
        content = systemPrompt ?: "",
        toolsAdded = tools?.takeIf { it.isNotEmpty() },
        timestamp = 0L,
    )
}

/** Fold `systemPrompt` / `tools` shorthand into a leading system message. */
fun normalizeContext(
    messages: List<LlmMessage>,
    systemPrompt: String? = null,
    tools: List<Tool>? = null,
): TranscriptContext {
    val initial = createInitialSystemMessage(systemPrompt, tools)
    return TranscriptContext(if (initial != null) listOf(initial) + messages else messages)
}

/** Resolve the tools available after applying every transcript delta in order. */
fun getCurrentTools(messages: List<AgentMessage>): List<Tool> {
    val tools = LinkedHashMap<String, Tool>()
    for (message in messages) {
        if (message !is SystemMessage) continue
        message.toolsRemoved?.forEach { tools.remove(it.name) }
        message.toolsAdded?.forEach { tools[it.name] = it }
    }
    return tools.values.toList()
}

/** Replay every system message into one leading system message holding the current prompt and tools. */
fun getCurrentSystemMessage(messages: List<AgentMessage>): SystemMessage? {
    val content = mutableListOf<String>()
    val sections = LinkedHashMap<String, String>()
    var timestamp: Long? = null
    for (message in messages) {
        if (message !is SystemMessage) continue
        if (timestamp == null) timestamp = message.timestamp
        if (message.content.isNotEmpty()) content.add(message.content)
        message.sections?.forEach { (name, value) ->
            if (value == null) sections.remove(name) else sections[name] = value
        }
    }
    val tools = getCurrentTools(messages)
    if (timestamp == null && tools.isEmpty()) return null
    return SystemMessage(
        content = content.joinToString("\n\n"),
        sections = sections.takeIf { it.isNotEmpty() },
        toolsAdded = tools.takeIf { it.isNotEmpty() },
        timestamp = timestamp ?: 0L,
    )
}

/** Render the current system prompt text after replaying every system message. */
fun getCurrentSystemPrompt(messages: List<AgentMessage>): String {
    val message = getCurrentSystemMessage(messages) ?: return ""
    return getSystemMessageText(message)
}

fun getSystemMessageText(message: SystemMessage): String {
    val parts = mutableListOf<String>()
    if (message.content.isNotEmpty()) parts.add(message.content)
    message.sections?.values?.filterNotNull()?.filter { it.isNotEmpty() }?.forEach { parts.add(it) }
    return parts.joinToString("\n\n")
}

/** Strip executable and display-only fields from a tool before transcript comparison or persistence. */
fun toToolDeclaration(tool: Tool): Tool = Tool(
    name = tool.name,
    description = tool.description,
    parameters = tool.parameters,
)

/** Declaration for an executable [AgentTool] (drops the runtime `execute` closure). */
fun toToolDeclaration(tool: AgentTool): Tool = Tool(
    name = tool.name,
    description = tool.description,
    parameters = tool.parameters,
)

/** Rebuild the transcript for APIs without mid-conversation system messages. */
fun collapseSystemMessages(context: TranscriptContext): TranscriptContext {
    val head = getCurrentSystemMessage(context.messages)
    val rest = context.messages.filter { it !is SystemMessage }
    return TranscriptContext(if (head != null) listOf(head) + rest else rest)
}

/** Whether two tools declare the same interface to the model. */
fun declarationsEqual(left: Tool, right: Tool): Boolean =
    toToolDeclaration(left) == toToolDeclaration(right)

data class ToolStateChanges(
    val toolsAdded: List<Tool>,
    val toolsRemoved: List<ToolReference>,
)

/** Compare two complete tool states. A changed definition is a removal followed by an addition. */
fun getToolStateChanges(previous: List<Tool>, current: List<Tool>): ToolStateChanges {
    val previousTools = previous.associateBy { it.name }
    val currentTools = current.associateBy { it.name }
    val added = current.filter { tool ->
        val prev = previousTools[tool.name]
        prev == null || !declarationsEqual(prev, tool)
    }.map { toToolDeclaration(it) }
    val removed = previous.filter { tool ->
        val cur = currentTools[tool.name]
        cur == null || !declarationsEqual(tool, cur)
    }.map { ToolReference(it.name) }
    return ToolStateChanges(added, removed)
}

/** Every definition referenced by transcript tool state, in first-declaration order. */
fun getDeclaredTools(messages: List<AgentMessage>): List<Tool> {
    val definitions = LinkedHashMap<String, Tool>()
    for (message in messages) {
        if (message !is SystemMessage) continue
        message.toolsAdded?.forEach { definitions[it.name] = it }
    }
    return definitions.values.toList()
}