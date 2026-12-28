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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import studio.unl.vapor.SmallModelTasks
import studio.unl.vapor.VaporSettings
import studio.unl.vapor.toRetryPolicy

/** 一次经验提炼的结果：提炼出草稿 / 判断没有可复用经验 / 输出不可用。 */
internal sealed interface ExperienceExtraction {
    data class Draft(
        val title: String,
        val trigger: String,
        val keywords: List<String>,
        val preconditions: String?,
        val steps: List<String>,
        val pitfalls: List<String>,
        val verification: String?,
        val confidence: Float,
        /** 这张卡针对的 App（应用名或包名）；通用做法可为空。 */
        val appHints: List<String> = emptyList(),
    ) : ExperienceExtraction

    data object NotUseful : ExperienceExtraction
    data object Invalid : ExperienceExtraction
}

/**
 * 自动化 · 经验提炼器（由替补模型执行；未指定 / 失效或「经验卡提炼」开关关闭时回退当前对话模型）：
 * 把一次成功完成的任务（用户请求 + 工具调用摘要 + 最终回答）提炼成结构化「经验卡」：
 * 触发条件 → 步骤 → 坑 → 验证方式。只提炼真实发生过的做法，不编造。
 */
internal object ExperienceAnalyzer {
    private const val TAG = "VaporExperience"
    private const val MAX_OUTPUT_TOKENS = 1600L
    private val provider = ProviderRegistry.shared

    fun buildSystemPrompt(): String = buildString {
        append("You are Vapor's \"Automation · Experience Library\" extraction assistant. The user gives you a record of a task that was completed successfully: the user's request, the tool-call log (tool names, key arguments, result summaries) and the assistant's final answer.\n")
        append("Decide whether it contains \"operating experience reusable the next time a similar task comes up\", and distill it into one experience card.\n")
        append("Extract only procedural know-how — how to get a thing done: which tools were used, key arguments, order of steps, pitfalls actually hit, and how success was confirmed. Do not extract small talk, general-knowledge Q&A or one-off specific content.\n")
        append("Output only one JSON object, no markdown code block, no extra explanation, in this format:\n")
        append("{\"useful\":true,\"title\":\"a name of at most 18 characters\",\"trigger\":\"in what situation / user intent should this experience be used\",\"keywords\":[\"retrieval keywords\"],\"apps\":[\"apps involved (app name or package; empty array if generic or unsure)\"],\"preconditions\":\"preconditions, empty string if none\",\"steps\":[\"step 1\",\"step 2\",\"step 3\"],\"pitfalls\":[\"real pitfalls or caveats encountered\"],\"verification\":\"how to confirm it worked\",\"confidence\":0.0~1.0}\n")
        append("Rules:\n")
        append("1. Write only what actually happened in the record; never invent tool names, arguments or results; omit missing information;\n")
        append("2. steps: 3–7 items, one sentence each — say what to do, then the tool name or control name / visible text in parentheses, e.g. \"open the target web page with browser (browser action=open), then read the body\"; absolutely no screen coordinates, pixel positions or \"tap (x,y)\" style content (UIs change and coordinates cannot be reused);\n")
        append("3. Generalize: replace or omit one-off details (specific conversation titles, file names, numbers), keeping what transfers to similar tasks;\n")
        append("4. pitfalls: only real failures / corrections / easy-to-miss points from the record; [] if none. verification: an observable confirmation state on screen (e.g. a certain text/title appears, a toggle state, a list item changes) — no empty phrases like \"it is done\";\n")
        append("5. keywords: 2–6 short keywords: prefer words the user would naturally say and the objects operated on (intent words / synonyms such as trending, hot search, price, export, install), optionally tool names; do not list only tool names like open_app or display — recall matches against the user's question;\n")
        append("6. This card will only be used as a reference hypothesis later and the UI may have changed: steps must say \"which control or text to look for and what to do\", not depend on fixed screen positions;\n")
        append("7. For virtual-display / phone-operation experience do not write \"call display ui again to get coordinates before every action\" or \"confirm with a screenshot\" — action responses already carry the latest UI tree and renew the coordinate credential; repeated screen reads or screenshots only trap future tasks in a look-look-look loop; also do not make \"close and reopen the app\" or \"restart the app\" a regular step (unless the task itself is reopening) — continue from the current page when possible;\n")
        append("8. verification must be the user's requested goal itself being achieved (e.g. actually opening the target page/ranking and reading its content); do not count a detour page (e.g. a recommendation list on a search page, someone else's retelling) as success;\n")
        append("9. apps: only apps explicitly present in the record: app name or package name (e.g. ExampleApp, com.example.app); for a generic method with no specific app, output [];\n")
        append("10. If there is no reusable operating experience (e.g. plain Q&A, task not completed, or random chat), output only {\"useful\":false}.")
    }

    /** 用替补模型（未指定或失效时回退当前对话模型）提炼一次任务记录；无模型/请求失败/无有效经验时返回 Invalid 或 NotUseful。 */
    suspend fun analyze(settings: VaporSettings, digest: String): ExperienceExtraction {
        if (digest.isBlank()) return ExperienceExtraction.Invalid
        val resolved = SmallModelTasks.resolveLightModel(settings, SmallModelTasks.LightTask.EXPERIENCE_EXTRACT) ?: run {
            Log.i(TAG, "extract skipped: no active provider configured")
            return ExperienceExtraction.Invalid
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
            // 轻量任务同样走统一的瞬时错误重试（限流 / 超时 / 5xx），避免一次抖动就丢掉经验卡提炼。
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
                    is AssistantMessageEvent.Error -> Log.w(TAG, "extract model error: ${event.reason}")
                    else -> Unit
                }
            }
        } catch (error: Throwable) {
            Log.w(TAG, "extract request failed: ${error.message}")
            return ExperienceExtraction.Invalid
        }
        val result = parse(raw)
        if (result is ExperienceExtraction.Invalid) Log.w(TAG, "extract produced no usable output (len=${raw.length})")
        return result
    }

    fun parse(raw: String): ExperienceExtraction {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            if (s.endsWith("```")) s = s.removeSuffix("```").trim()
        }
        val start = s.indexOf('{')
        val end = s.lastIndexOf('}')
        if (start < 0 || end <= start) return ExperienceExtraction.Invalid
        val obj = runCatching {
            Json.parseToJsonElement(s.substring(start, end + 1)) as? JsonObject
        }.getOrNull() ?: return ExperienceExtraction.Invalid
        val useful = obj.boolField("useful")
        if (useful == false) return ExperienceExtraction.NotUseful
        val title = obj.stringField("title").orEmpty().take(30)
        val trigger = obj.stringField("trigger").orEmpty().take(240)
        val steps = ExperienceText.normalizeSteps(obj.listField("steps")).filterNot { ExperienceText.isProtocolConflictAdvice(it) }
        if (title.isBlank() || trigger.isBlank() || steps.isEmpty()) {
            // 模型有时只给 {"useful":false} 或非结构化文本：没有可用的标题/触发/步骤都按无效处理。
            return if (useful == null && obj.isEmpty()) ExperienceExtraction.NotUseful else ExperienceExtraction.Invalid
        }
        val pitfalls = ExperienceText.normalizeSteps(obj.listField("pitfalls"))
            .filterNot { ExperienceText.isProtocolConflictAdvice(it) }
            .map { it.take(140) }
            .take(6)
        val confidence = (obj.doubleField("confidence")?.toFloat() ?: 0.65f).coerceIn(0.3f, 0.95f)
        return ExperienceExtraction.Draft(
            title = title,
            trigger = trigger,
            keywords = ExperienceText.normalizeKeywords(obj.listField("keywords", splitComma = true)),
            preconditions = obj.stringField("preconditions")?.takeIf { it.isNotBlank() }?.take(240),
            steps = steps.take(8),
            pitfalls = pitfalls,
            verification = obj.stringField("verification")?.takeIf { it.isNotBlank() }?.take(240),
            confidence = confidence,
            appHints = ExperienceText.normalizeAppHints(obj.listField("apps", splitComma = true)),
        )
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

    private fun JsonObject.boolField(key: String): Boolean? {
        val element = this[key] as? JsonPrimitive ?: return null
        return element.booleanOrNull ?: when (element.contentOrNull?.trim()?.lowercase()) {
            "true", "yes", "是" -> true
            "false", "no", "否" -> false
            else -> null
        }
    }

    private fun JsonObject.doubleField(key: String): Double? {
        val element = this[key] as? JsonPrimitive ?: return null
        return element.doubleOrNull ?: element.contentOrNull?.toDoubleOrNull()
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