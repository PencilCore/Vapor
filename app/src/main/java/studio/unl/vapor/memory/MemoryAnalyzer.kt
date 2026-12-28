// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import android.util.Log
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.ImageContent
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
import studio.unl.vapor.SmallModelTasks
import studio.unl.vapor.VaporSettings
import studio.unl.vapor.chat.AttachmentStore
import studio.unl.vapor.knowledge.TagFormat
import studio.unl.vapor.knowledge.TagTemplate
import studio.unl.vapor.knowledge.toStringFieldMap
import studio.unl.vapor.toRetryPolicy

/**
 * 记忆库的 AI 自动归类（由替补模型执行）：把一条闪记按「知识库标签模板」打标签并抽取结构化字段。
 * 替补模型未指定 / 已失效，「闪记 AI 分析」开关关闭时改由当前对话模型执行。
 *
 * - 标签与字段约定来自 [TagTemplate]（内置「记账」，也可以在对话里让模型新建其它标签模板）；
 * - 一条闪记可以抽出多条记录（如账单页一屏多笔），统一放在 items 里，每条是一个字段对象；
 * - 输入是读屏 / OCR 文字；分析模型标了「视觉」能力且这条闪记有截图时，把截图一起附带（没有文字时也可以只靠截图分析）；
 * - 只在本机配置的模型上分析，不额外引入新的服务。
 */
internal object MemoryAnalyzer {
    private const val TAG = "VaporMemory"
    private const val MAX_INPUT_CHARS = 8000
    private const val MAX_OUTPUT_TOKENS = 1400L
    private val provider = ProviderRegistry.shared

    data class Analysis(
        /** 命中的标签名（来自标签模板）；没有贴切的标签时为 null。 */
        val tag: String?,
        /** 每条记录一组字段（key 按标签模板）；可能多条。 */
        val items: List<Map<String, String>>,
        /** 摘要（不超过 100 字）：不论是否命中记录类型都要写。 */
        val summary: String,
        /** 关键词（人名、地名、商品、主题等）。 */
        val keywords: List<String>,
        /** 模型原始输出的标签文本（没匹配上模板时保留，便于排查）。 */
        val rawTag: String? = null,
    )

    /** 组装分类提示词：每个记录类型一行模板说明；[withImage] 为 true 时说明还附带了屏幕截图。 */
    fun buildSystemPrompt(tags: List<TagTemplate>, withImage: Boolean = false): String = buildString {
        append("You are Vapor's quick-note organizing assistant. The user gives you one \"quick note\" captured from the phone screen (title, source app, page title, screen text")
        if (withImage) append(", screen screenshot")
        append(").\n")
        append("Do two things: 1) decide whether it belongs to one of the record types below; if so, extract structured fields per that type's field template; 2) whether or not a record type matches, write a fluent summary and keywords.\n")
        if (tags.isEmpty()) {
            append("There are no record types currently; always set tag to null and items to [].\n")
        } else {
            append("Available record types and field conventions:\n")
            tags.forEach { append(it.promptSchema()) }
        }
        append("Output only one JSON object, no markdown code block, no extra explanation, in this format:\n")
        append("{\"tag\":\"<record type name or null>\",\"items\":[{...}],\"summary\":\"<summary>\",\"keywords\":[\"...\"]}\n")
        append("Rules:\n")
        append("1. tag must be chosen verbatim from the record type names above; if none fits, write null — never invent a new type;\n")
        append("2. items is the array of records extracted for that record type: if one screen has several, output several, each a field object (keys from the template); with a single record still put it inside items;\n")
        append("3. Extract only information that actually appears in the content; omit missing fields and never invent values (amounts, dates, places, names follow the source); write date-time as yyyy-MM-dd HH:mm;\n")
        append("4. summary must be understandable without the original screen: 2–3 fluent sentences stating \"what this is + key information\" (matters, people, time, place, quantities, amounts, to-dos), keeping proper nouns and numbers from the source; do not copy screen fragments, do not start with \"this quick note\" or \"this screenshot\"; at most 100 characters;\n")
        append("5. keywords: 2–5 short keywords (people, places, organizations, products, topics; prefer words from the source);\n")
        append("6. when tag is null, items must be []. ")
        if (withImage) {
            append("\n7. When a screen screenshot is attached, use the text and UI content in the screenshot to decide and extract; if it is unclear or lacks relevant fields, just omit them.")
        }
    }

    /**
     * 用替补模型（未指定或失效时回退当前对话模型）分析一条记忆；没有配置模型、没有可分析的内容或请求失败时返回 null。
     *
     * [imagePath] 指向闪记截图：只有分析模型标了「视觉」能力时才会把图片随请求附上，
     * 没有读屏文字时靠截图也能分析；模型不支持视觉时仅用 [text]（调用方负责先用本地 OCR 把截图文字提出来）。
     */
    suspend fun analyze(
        settings: VaporSettings,
        tags: List<TagTemplate>,
        title: String,
        text: String,
        appLabel: String?,
        pageTitle: String?,
        imagePath: String? = null,
    ): Analysis? {
        val clean = text.trim()
        val resolved = SmallModelTasks.resolveLightModel(settings, SmallModelTasks.LightTask.MEMORY_ANALYSIS) ?: run {
            Log.i(TAG, "analysis skipped: no active provider configured")
            return null
        }
        val image = if (resolved.model.supportsVision && !imagePath.isNullOrBlank()) {
            AttachmentStore.readImageBase64(imagePath)?.let { (data, mime) ->
                ImageContent(data = data, mimeType = mime)
            }
        } else {
            null
        }
        if (clean.isBlank() && image == null) {
            Log.i(TAG, "analysis skipped: no text and no vision image")
            return null
        }
        val model = SmallModelTasks.buildModel(resolved)
        val apiKey = resolved.profile.apiKey
        val userText = buildString {
            appLabel?.takeIf { it.isNotBlank() }?.let { appendLine("Source app: $it") }
            pageTitle?.takeIf { it.isNotBlank() && it != title }?.let { appendLine("Page title: $it") }
            appendLine("Title: $title")
            if (clean.isNotBlank()) {
                appendLine("Content:")
                append(clean.take(MAX_INPUT_CHARS))
            } else {
                appendLine("Content: (no screen text; read the attached screenshot directly to extract the content)")
            }
        }
        val context = TranscriptContext(
            listOf(
                SystemMessage(content = buildSystemPrompt(tags, withImage = image != null)),
                UserMessage.ofText(userText, listOfNotNull(image)),
            ),
        )
        var raw = ""
        try {
            // 轻量任务同样走统一的瞬时错误重试（限流 / 超时 / 5xx），避免一次抖动就丢掉闪记分析。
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
                    is AssistantMessageEvent.Error -> Log.w(TAG, "analysis model error: ${event.reason}")
                    else -> Unit
                }
            }
        } catch (error: Throwable) {
            Log.w(TAG, "analysis request failed: ${error.message}")
            return null
        }
        val analysis = parse(raw, tags)
        if (analysis == null) Log.w(TAG, "analysis produced no usable output (len=${raw.length})")
        return analysis
    }

    /**
     * 把模型输出的字段名对齐到标签模板的 key：
     * - key 大小写不同（Amount / AMOUNT）→ 归到 amount；
     * - 模型偶尔直接写中文 label（金额 / 商户）或「商户/程序」这种组合 label → 也归到对应 key；
     * - 认不出的字段丢弃。
     * 不做这一步时，模型一旦把 key 写成中文，整条 items 会被滤空：闪记明明命中了「记账」，却抽不出字段、进不了知识库。
     */
    internal fun normalizeItemKeys(template: TagTemplate, raw: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        raw.forEach { (rawKey, value) ->
            val name = rawKey.trim()
            if (name.isEmpty() || value.isBlank()) return@forEach
            val compact = name.replace(" ", "").replace("／", "/")
            val field = template.fields.firstOrNull { it.key.equals(name, ignoreCase = true) }
                ?: template.fields.firstOrNull { it.label == name }
                ?: template.fields.firstOrNull { it.label.replace(" ", "") == compact }
                ?: template.fields.firstOrNull { it.label.equals(name, ignoreCase = true) }
                ?: template.fields.firstOrNull { f ->
                    // 「商户」也能对上「商户/程序」这类组合 label
                    f.label.split('/').any { part -> part.isNotBlank() && part.trim() == compact }
                }
                ?: template.fields.firstOrNull { f ->
                    // 「消费」也能对上「消费内容」这类前缀写法（至少两个字，避免过于宽松）
                    compact.length >= 2 && f.label.replace(" ", "").startsWith(compact)
                }
                ?: return@forEach
            if (out[field.key].isNullOrBlank()) out[field.key] = value.trim()
        }
        return out
    }

    /**
     * 解析模型输出。只有按模板匹配到标签时才保留 items（字段 key 会按模板过滤/对齐）；
     * 解析失败时退化为把原文当作摘要、tag = null，避免这一条白分析。
     */
    fun parse(raw: String, tags: List<TagTemplate> = emptyList()): Analysis? {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            if (s.endsWith("```")) s = s.removeSuffix("```").trim()
        }
        val start = s.indexOf('{')
        val end = s.lastIndexOf('}')
        if (start >= 0 && end > start) {
            runCatching {
                val obj = Json.parseToJsonElement(s.substring(start, end + 1)) as? JsonObject
                    ?: return@runCatching null
                val rawTag = obj.stringField("tag")?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                // 有模板时必须是模板里的标签名；没有传模板（单测/旧数据）时原样接受。
                val template = rawTag?.let { t -> tags.firstOrNull { it.name.equals(t.trim(), true) } }
                val matchedTag = when {
                    rawTag == null -> null
                    tags.isEmpty() -> rawTag.trim().take(16)
                    else -> template?.name
                }
                val rawItems = readItems(obj)
                val items: List<Map<String, String>> = if (matchedTag != null) {
                    if (template != null) {
                        rawItems.map { item -> normalizeItemKeys(template, item) }
                            .filter { it.isNotEmpty() }
                    } else {
                        rawItems
                    }
                } else {
                    emptyList()
                }
                var summary = obj.stringField("summary").orEmpty().trim()
                if (summary.isBlank() && items.isNotEmpty() && template != null) {
                    summary = TagFormat.headline(template, items.first(), maxFields = 6)
                }
                if (summary.isBlank()) return@runCatching null
                val keywords = (obj.listField("keywords") + obj.listField("tags")).distinct().take(8)
                Analysis(
                    tag = matchedTag,
                    items = items.take(20),
                    summary = summary.take(240),
                    keywords = keywords,
                    rawTag = rawTag,
                )
            }.getOrNull()?.let { return it }
            // 是 JSON 但缺少可用摘要：不要拿 JSON 原文当摘要，按失败处理。
            return null
        }
        if (s.isBlank()) return null
        // 模型没按 JSON 输出：仍把可读文本保存成摘要，tag = null。
        val compact = s.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        if (compact.isBlank()) return null
        return Analysis(tag = null, items = emptyList(), summary = compact.take(160), keywords = emptyList())
    }

    /** 读 items 数组；兼容模型把单条写进 fields / 直接写成对象的情况。 */
    private fun readItems(obj: JsonObject): List<Map<String, String>> {
        val out = ArrayList<Map<String, String>>()
        val itemsElement = obj["items"]
        if (itemsElement is JsonArray) {
            itemsElement.forEach { element ->
                (element as? JsonObject)?.toStringFieldMap()?.takeIf { it.isNotEmpty() }?.let { out += it }
            }
        } else if (itemsElement is JsonObject) {
            itemsElement.toStringFieldMap().takeIf { it.isNotEmpty() }?.let { out += it }
        }
        if (out.isEmpty()) {
            val fields = obj["fields"]
            if (fields is JsonObject) fields.toStringFieldMap().takeIf { it.isNotEmpty() }?.let { out += it }
        }
        return out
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

    private fun JsonObject.listField(key: String): List<String> {
        val element = this[key] ?: return emptyList()
        return when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                .filter { it.isNotEmpty() }
            is JsonPrimitive -> element.contentOrNull.orEmpty()
                .split(',', '，', '、', '#')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            else -> emptyList()
        }.map { it.take(24) }.distinct().take(8)
    }
}