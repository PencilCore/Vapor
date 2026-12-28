// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import kotlinx.coroutines.CancellableContinuation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal const val ASK_QUESTION_TOOL_NAME = "ask_question"
internal const val ASK_QUESTION_GROUP = "interaction"

/** ask_question 工具里的单个选项。 */
data class AskOption(
    val label: String,
    val description: String = "",
)

/** ask_question 工具里的单个问题。options 为空时界面直接给自由输入框。 */
data class AskQuestionItem(
    val question: String,
    val header: String = "",
    val options: List<AskOption> = emptyList(),
    val multiSelect: Boolean = false,
)

/** 用户对一个问题的回答：可多选的选项 + 可选的「其他」自定义文本。 */
data class AskAnswer(
    val question: String,
    val header: String = "",
    val selected: List<String> = emptyList(),
    val custom: String? = null,
)

/** 一次 ask_question 调用的结果；skipped 表示用户关闭/跳过了提问面板。 */
data class AskOutcome(
    val answers: List<AskAnswer> = emptyList(),
    val skipped: Boolean = false,
)

/** 正在等待用户回答的 ask_question 请求。多会话并行时按到达顺序排队展示。 */
data class PendingAskQuestion(
    val id: Long,
    val convId: String,
    val questions: List<AskQuestionItem>,
    val continuation: CancellableContinuation<AskOutcome>,
)

/** 应用内提醒条目：挂起在其他会话的 ask_question，点击回到对应会话作答。 */
data class PendingAskNotice(
    val id: Long,
    val convId: String,
    val conversationTitle: String,
    val question: String,
    val questionCount: Int,
)

internal sealed interface AskQuestionParseResult {
    data class Ok(val questions: List<AskQuestionItem>) : AskQuestionParseResult
    data class Error(val message: String) : AskQuestionParseResult
}

private fun JsonObject.stringValue(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.booleanValue(vararg keys: String): Boolean? {
    for (key in keys) {
        val primitive = this[key] as? JsonPrimitive ?: continue
        primitive.booleanOrNull?.let { return it }
        when (primitive.contentOrNull?.trim()?.lowercase()) {
            "true", "1", "yes" -> return true
            "false", "0", "no" -> return false
        }
    }
    return null
}

/**
 * 解析并收紧 ask_question 参数：问题 1–4 个，选项 0–6 个（建议 2–4），
 * 兼容 options 写成纯字符串数组、字段名写成 text/value/desc 等常见变体。
 */
internal fun parseAskQuestions(params: JsonElement): AskQuestionParseResult {
    val root = params as? JsonObject
        ?: return AskQuestionParseResult.Error("arguments must be a JSON object")
    val array = root["questions"] as? JsonArray
        ?: return AskQuestionParseResult.Error("missing questions array")
    if (array.isEmpty()) return AskQuestionParseResult.Error("ask at least 1 question")
    if (array.size > 4) return AskQuestionParseResult.Error("at most 4 questions per call (got ${array.size})")

    val questions = mutableListOf<AskQuestionItem>()
    array.forEachIndexed { index, element ->
        val obj = element as? JsonObject
            ?: return AskQuestionParseResult.Error("question ${index + 1} must be an object")
        val question = (obj.stringValue("question") ?: obj.stringValue("title") ?: obj.stringValue("text"))
            ?: return AskQuestionParseResult.Error("question ${index + 1} is missing the question field")
        val header = (obj.stringValue("header") ?: obj.stringValue("label") ?: "").take(24)
        val multiSelect = obj.booleanValue("multiSelect", "multi_select", "multiple") ?: false

        val options = mutableListOf<AskOption>()
        val rawOptions = obj["options"]
        if (rawOptions is JsonArray) {
            for (raw in rawOptions) {
                val label: String
                val description: String
                when (raw) {
                    is JsonPrimitive -> {
                        label = raw.contentOrNull?.trim().orEmpty()
                        description = ""
                    }
                    is JsonObject -> {
                        label = (raw.stringValue("label") ?: raw.stringValue("text") ?: raw.stringValue("value") ?: raw.stringValue("title")).orEmpty()
                        description = (raw.stringValue("description") ?: raw.stringValue("desc") ?: raw.stringValue("detail")).orEmpty()
                    }
                    else -> continue
                }
                if (label.isBlank()) continue
                if (options.any { it.label == label }) continue
                options += AskOption(label = label.take(60), description = description.take(180))
                if (options.size >= 6) break
            }
        }
        questions += AskQuestionItem(
            question = question.take(300),
            header = header,
            options = options,
            multiSelect = multiSelect,
        )
    }
    if (questions.isEmpty()) return AskQuestionParseResult.Error("at least 1 valid question is required")
    return AskQuestionParseResult.Ok(questions)
}

/** 组装回传给模型的回答文本：首行给时间线做摘要，下方按问题逐条列出。 */
internal fun formatAskOutcome(outcome: AskOutcome): String {
    if (outcome.answers.isEmpty()) return "The user answered but gave no details."
    val first = outcome.answers.first()
    val firstAnswer = (first.selected + listOfNotNull(first.custom?.trim()?.takeIf { it.isNotEmpty() })).joinToString(", ")
    val summary = buildString {
        append("User answered: ")
        append(firstAnswer.ifBlank { "(empty)" }.take(48))
        if (outcome.answers.size > 1) append(" (+${outcome.answers.size - 1} more questions)")
    }
    return buildString {
        appendLine(summary)
        outcome.answers.forEachIndexed { index, answer ->
            val head = if (answer.header.isNotBlank()) "[${answer.header}] " else ""
            appendLine("${index + 1}. $head${answer.question}")
            val selected = answer.selected.map { it.trim() }.filter { it.isNotEmpty() }
            if (selected.isNotEmpty()) appendLine("   Selected: ${selected.joinToString(", ")}")
            answer.custom?.trim()?.takeIf { it.isNotEmpty() }?.let { appendLine("   Custom answer: $it") }
            if (selected.isEmpty() && answer.custom.isNullOrBlank()) appendLine("   Answer: (no answer)")
        }
        append("Continue the original task based on these answers; do not ask again what was already answered.")
    }.trim()
}

private fun askOutcomeJson(outcome: AskOutcome): JsonElement = buildJsonObject {
    put("answers", buildJsonArray {
        outcome.answers.forEach { answer ->
            add(buildJsonObject {
                if (answer.header.isNotBlank()) put("header", answer.header)
                put("question", answer.question)
                put("selected", buildJsonArray { answer.selected.forEach { add(JsonPrimitive(it)) } })
                answer.custom?.takeIf { it.isNotBlank() }?.let { put("custom", it) }
            })
        }
    })
}

private fun askQuestionSchema(): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", buildJsonObject {
        put("questions", buildJsonObject {
            put("type", "array")
            put("description", "List of 1–4 questions to ask the user. Each question focuses on one decision and stays short and clear.")
            put("items", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("question", buildJsonObject {
                        put("type", "string")
                        put("description", "The question to ask, one sentence describing what needs to be decided.")
                    })
                    put("header", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional short label (about 12 characters or fewer) shown at the top of the question panel, e.g. scope or style.")
                    })
                    put("multiSelect", buildJsonObject {
                        put("type", "boolean")
                        put("description", "Whether multiple options can be selected; default false (single choice).")
                    })
                    put("options", buildJsonObject {
                        put("type", "array")
                        put("description", "2–4 clear, mutually exclusive options. The UI always offers an \"Other\" free-text answer and a skip button.")
                        put("items", buildJsonObject {
                            put("anyOf", buildJsonArray {
                                add(buildJsonObject { put("type", "string") })
                                add(buildJsonObject {
                                    put("type", "object")
                                    put("properties", buildJsonObject {
                                        put("label", buildJsonObject {
                                            put("type", "string")
                                            put("description", "Short option name (about 1–12 characters if possible).")
                                        })
                                        put("description", buildJsonObject {
                                            put("type", "string")
                                            put("description", "Optional: what this option means or its trade-off.")
                                        })
                                    })
                                    put("required", buildJsonArray { add(JsonPrimitive("label")) })
                                })
                            })
                        })
                    })
                })
                put("required", buildJsonArray { add(JsonPrimitive("question")) })
            })
        })
    })
    put("required", buildJsonArray { add(JsonPrimitive("questions")) })
}

private fun askQuestionOk(text: String, outcome: AskOutcome? = null): AgentToolResult<Any?> =
    AgentToolResult(
        content = listOf(TextContent(text)),
        details = null,
        structuredContent = outcome?.let(::askOutcomeJson),
        isError = false,
    )

private fun askQuestionError(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = true)

/**
 * ask_question：让模型在任务中途向用户提出 1–4 个带选项的问题并等待回答。
 * 执行会挂起当前工具调用，用户提交后把答案回传给模型继续同一轮执行；用户跳过时模型也会收到明确结果。
 */
internal class AskQuestionTool(
    private val ask: suspend (List<AskQuestionItem>) -> AskOutcome,
) {
    val tool: AgentTool = AgentTool(
        name = ASK_QUESTION_TOOL_NAME,
        description = "Ask the user 1–4 short questions when clarification or a decision is genuinely needed, collecting answers with an option panel. " +
            "Each question has question, optional header, and 2–4 options (label + optional description); multiSelect=true allows multiple choices; " +
            "omit options for an open-ended input. The UI always includes an \"Other\" free-text field and a skip button. " +
            "The call pauses the current task until the user answers or skips; use the answers to continue. " +
            "Use it when the request is ambiguous, several approaches would materially change the result, or user preference/scope needs confirming. " +
            "Do not use it for small things already clear from context or for small talk. After getting the answer, continue the original task and do not re-ask what was already answered.",
        label = "询问用户",
        parameters = askQuestionSchema(),
        prepareArguments = { raw ->
            val obj = raw as? JsonObject
            if (obj != null && obj["questions"] == null && obj["question"] != null) {
                // 宽松兼容模型直接传单个问题对象：包装成 questions 数组。
                buildJsonObject { put("questions", buildJsonArray { add(obj) }) }
            } else {
                obj ?: JsonObject(emptyMap())
            }
        },
    ) { _, params, signal, _ ->
        signal?.throwIfAborted()
        when (val parsed = parseAskQuestions(params)) {
            is AskQuestionParseResult.Error -> askQuestionError(parsed.message)
            is AskQuestionParseResult.Ok -> {
                val outcome = ask(parsed.questions)
                if (outcome.skipped) {
                    askQuestionOk("The user skipped the questions without giving an answer. Continue the task, or ask in another way if really needed.")
                } else {
                    askQuestionOk(formatAskOutcome(outcome), outcome)
                }
            }
        }
    }
}