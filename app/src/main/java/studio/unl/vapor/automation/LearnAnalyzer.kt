// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import android.util.Log
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.orchestrator.RetryingStreamFn
import com.pencilcore.vapor.provider.ProviderRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import studio.unl.vapor.SmallModelTasks
import studio.unl.vapor.VaporSettings
import studio.unl.vapor.toRetryPolicy

/** 一次学习总结的结果：总结出的步骤清单 / 输出不可用（无模型、请求失败或无法解析）。 */
internal sealed interface LearnExtraction {
    data class Draft(
        val title: String,
        val goal: String,
        val steps: List<LearnSummaryStep>,
        val notes: List<String>,
        val keywords: List<String>,
    ) : LearnExtraction

    data object Invalid : LearnExtraction
}

/**
 * 自动化 · 学习（由替补模型执行；未指定 / 失效或「学习步骤总结」开关关闭时回退当前对话模型）：
 * 把「录制的步骤 + 界面树 + 用户介绍」总结成清晰、可复用的操作步骤清单。
 * 只总结录制里真实出现过的东西，不编造 App / 页面 / 操作。
 */
internal object LearnAnalyzer {
    private const val TAG = "VaporLearn"
    private const val MAX_OUTPUT_TOKENS = 1800L
    private const val MAX_STEPS = 12
    private val provider = ProviderRegistry.shared

    fun buildSystemPrompt(): String = buildString {
        append("You are Vapor's \"Automation · Learning\" step-summary assistant. The user recorded themselves doing something on the phone (each step's action and the UI tree at the time) and wrote a short introduction.\n")
        append("Summarize this recording into a clear, reusable list of operating steps. Output only one JSON object, no markdown code block, no extra explanation, in this format:\n")
        append("{\"title\":\"a name of at most 18 characters\",\"goal\":\"one sentence saying what is to be achieved\",\"steps\":[{\"app\":\"App name\",\"action\":\"tap/type/long-press/swipe/switch etc.\",\"target\":\"object of the action (control text or description)\",\"text\":\"one-sentence step, e.g.: on the ExampleApp home page tap Search at the top right\"}],\"notes\":[\"caveats\"],\"keywords\":[\"retrieval keywords\"]}\n")
        append("Rules:\n")
        append("1. Use the user's introduction as the main basis for understanding the goal; fill details it omits from the recorded steps and UI trees; never invent an app, page or action that did not appear in the recording;\n")
        append("2. Merge duplicate, accidental or back-and-forth steps; give 2–12 steps in the real order, each doing one thing;\n")
        append("3. Each step's text states clearly \"in which app / page, what was done to which control\"; app = app name, action = a short verb, target = control text or description;\n")
        append("4. notes: things easy to get wrong or needing special attention in the recording ([] if none); keywords: 2–6 short keywords for recalling by task description later;\n")
        append("5. title at most 18 characters, goal states the purpose in one sentence.")
    }

    /** 用替补模型（未指定或失效时回退当前对话模型）总结一次录制；无模型 / 请求失败 / 输出不可解析时返回 [LearnExtraction.Invalid]。 */
    suspend fun analyze(settings: VaporSettings, digest: String): LearnExtraction {
        if (digest.isBlank()) return LearnExtraction.Invalid
        val resolved = SmallModelTasks.resolveLightModel(settings, SmallModelTasks.LightTask.LEARN_SUMMARY) ?: run {
            Log.i(TAG, "summarize skipped: no active provider configured")
            return LearnExtraction.Invalid
        }
        val model = SmallModelTasks.buildModel(resolved)
        val apiKey = resolved.profile.apiKey
        val context = TranscriptContext(
            listOf(
                SystemMessage(content = buildSystemPrompt()),
                UserMessage.ofText(digest),
            ),
        )
        var raw = ""
        try {
            // 轻量任务同样走统一的瞬时错误重试（限流 / 超时 / 5xx），避免一次抖动就丢掉学习步骤总结。
            RetryingStreamFn(provider, settings.toRetryPolicy()).stream(
                model,
                context,
                StreamOptions(
                    apiKey = apiKey,
                    maxTokens = MAX_OUTPUT_TOKENS,
                ),
            ).collect { event ->
                when (event) {
                    is AssistantMessageEvent.Done -> raw = event.message.textContent
                    is AssistantMessageEvent.Error -> Log.w(TAG, "summarize model error: ${event.reason}")
                    else -> Unit
                }
            }
        } catch (error: Throwable) {
            Log.w(TAG, "summarize request failed: ${error.message}")
            return LearnExtraction.Invalid
        }
        val result = parse(raw)
        if (result is LearnExtraction.Invalid) Log.w(TAG, "summarize produced no usable output (len=${raw.length})")
        return result
    }

    fun parse(raw: String): LearnExtraction {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            if (s.endsWith("```")) s = s.removeSuffix("```").trim()
        }
        val start = s.indexOf('{')
        val end = s.lastIndexOf('}')
        if (start < 0 || end <= start) return LearnExtraction.Invalid
        val obj = runCatching {
            Json.parseToJsonElement(s.substring(start, end + 1)) as? JsonObject
        }.getOrNull() ?: return LearnExtraction.Invalid
        val title = obj.stringField("title").orEmpty().trim().take(30)
        val goal = obj.stringField("goal").orEmpty().trim().take(240)
        val steps = parseSteps(obj["steps"])
        if (title.isBlank() || steps.isEmpty()) return LearnExtraction.Invalid
        val notes = obj.listField("notes").map { it.take(140) }.filter { it.isNotBlank() }.distinct().take(6)
        val keywords = obj.listField("keywords", splitComma = true)
            .map { it.trim().trim('#').take(16) }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(8)
        return LearnExtraction.Draft(
            title = title,
            goal = goal,
            steps = steps,
            notes = notes,
            keywords = keywords,
        )
    }

    private fun parseSteps(element: JsonElement?): List<LearnSummaryStep> {
        val items: List<LearnSummaryStep> = when (element) {
            is JsonArray -> element.mapNotNull { item ->
                when (item) {
                    is JsonObject -> {
                        val action = item.stringField("action").orEmpty().trim().take(20)
                        val app = item.stringField("app").orEmpty().trim().take(30)
                        val target = item.stringField("target").orEmpty().trim().take(60)
                        val text = item.stringField("text").orEmpty().trim().take(200)
                            .ifBlank { listOf(action, target).filter { it.isNotBlank() }.joinToString(" ") }
                        if (text.isBlank()) null else LearnSummaryStep(app = app, action = action, target = target, text = text)
                    }
                    is JsonPrimitive -> item.contentOrNull?.trim()?.take(200)
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { LearnSummaryStep(text = it) }
                    else -> null
                }
            }
            is JsonPrimitive -> element.contentOrNull.orEmpty()
                .split('\n', '；', ';')
                .map { it.trim().replace(Regex("^(\\d+[.、)）]|[-*•·])\\s*"), "").trim() }
                .filter { it.isNotEmpty() }
                .map { LearnSummaryStep(text = it.take(200)) }
            else -> emptyList()
        }
        return items.distinctBy { it.text }.take(MAX_STEPS)
    }

    private fun JsonObject.stringField(key: String): String? {
        val element: JsonElement = this[key] ?: return null
        return when (element) {
            is JsonPrimitive -> element.contentOrNull
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .filter { it.isNotBlank() }.joinToString("\n")
            else -> element.toString()
        }?.trim()
    }

    private fun JsonObject.listField(key: String, splitComma: Boolean = false): List<String> {
        val element = this[key] ?: return emptyList()
        return when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                .filter { it.isNotEmpty() }
            is JsonPrimitive -> run {
                val separators = if (splitComma) charArrayOf('\n', '；', ';', '，', ',', '、') else charArrayOf('\n', '；', ';')
                element.contentOrNull.orEmpty()
                    .split(*separators)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }
            else -> emptyList()
        }
    }
}