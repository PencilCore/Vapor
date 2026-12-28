// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.knowledge

import android.util.Log
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.orchestrator.RetryingStreamFn
import com.pencilcore.vapor.provider.ProviderRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import studio.unl.vapor.SmallModelTasks
import studio.unl.vapor.VaporSettings
import studio.unl.vapor.toRetryPolicy

/**
 * 新建记录时的字段助手：根据用户填的「名称 + 说明」让模型生成字段草稿。
 * 用户只需要看到中文字段名；key / 类型 / 单位在这里定好，不暴露到界面。
 * 没配模型或请求失败时返回空列表，由界面兜底成单个通用字段。
 */
internal object RecordFieldAssistant {
    private const val TAG = "VaporKnowledge"
    private const val MAX_OUTPUT_TOKENS = 800L
    private val provider = ProviderRegistry.shared

    private const val SYSTEM_PROMPT =
        "Your job is to design which fields a kind of \"record\" should capture. The user gives you the record's name and a one-line description.\n" +
            "Output only one JSON object, no markdown code block, no explanation, in this format:\n" +
            "{\"fields\":[{\"label\":\"Amount\",\"key\":\"amount\",\"type\":\"number\",\"unit\":\"CNY\",\"required\":true,\"options\":[\"Dining\",\"Transport\"],\"hint\":\"\"}]}\n" +
            "Rules:\n" +
            "1. 3–6 fields in the order most often used when recording; label is a short field name in the same language as the user's input (for Chinese, 2–6 characters), and must not repeat the record's name;\n" +
            "2. key is an internal lowercase English name with underscores (e.g. amount, due_date);\n" +
            "3. type must be one of string / number / datetime / enum / bool: numbers → number, times → datetime, a fixed set of categories → enum with 2–6 options in options (in the user's language), yes/no → bool, everything else → string;\n" +
            "4. fill unit only for number fields (e.g. CNY, kg, ml), empty string otherwise; fill options only for enum fields, empty array otherwise;\n" +
            "5. mark required true only for the single most essential field (all false if unsure); hint may be empty;\n" +
            "6. fields must fit what this kind of record really captures; do not invent unrelated fields."

    /** 生成字段草稿；没有可用模型 / 请求失败 / 解析不到字段时返回空列表。 */
    suspend fun generate(settings: VaporSettings, name: String, description: String): List<TagField> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return emptyList()
        val resolved = SmallModelTasks.resolveLightModel(settings) ?: return emptyList()
        val model = SmallModelTasks.buildModel(resolved)
        val userText = buildString {
            appendLine("Name: $cleanName")
            if (description.isNotBlank()) appendLine("Description: ${description.trim().take(120)}")
        }
        val context = TranscriptContext(
            listOf(
                SystemMessage(content = SYSTEM_PROMPT),
                UserMessage.ofText(userText),
            ),
        )
        var raw = ""
        try {
            RetryingStreamFn(provider, settings.toRetryPolicy()).stream(
                model,
                context,
                StreamOptions(
                    apiKey = resolved.profile.apiKey,
                    maxTokens = MAX_OUTPUT_TOKENS,
                    reasoning = ThinkingLevel.OFF,
                ),
            ).collect { event ->
                when (event) {
                    is AssistantMessageEvent.Done -> raw = event.message.textContent
                    is AssistantMessageEvent.Error -> Log.w(TAG, "field generation model error: ${event.reason}")
                    else -> Unit
                }
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            Log.w(TAG, "field generation request failed: ${error.message}")
            return emptyList()
        }
        val fields = parse(raw)
        if (fields.isEmpty()) Log.w(TAG, "field generation produced no usable fields (len=${raw.length})")
        return fields
    }

    /** 解析模型输出：兼容 {"fields":[...]} 和直接输出数组；字段名缺失或认不出的条目直接丢弃。 */
    internal fun parse(raw: String): List<TagField> {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            if (s.endsWith("```")) s = s.removeSuffix("```").trim()
        }
        val objStart = s.indexOf('{')
        val arrStart = s.indexOf('[')
        val element = runCatching {
            when {
                objStart >= 0 && (arrStart < 0 || objStart < arrStart) -> {
                    val end = s.lastIndexOf('}')
                    if (end <= objStart) null else Json.parseToJsonElement(s.substring(objStart, end + 1))
                }
                arrStart >= 0 -> {
                    val end = s.lastIndexOf(']')
                    if (end <= arrStart) null else Json.parseToJsonElement(s.substring(arrStart, end + 1))
                }
                else -> null
            }
        }.getOrNull() ?: return emptyList()
        val arr = when (element) {
            is JsonArray -> element
            is JsonObject -> element["fields"] as? JsonArray
            else -> null
        } ?: return emptyList()

        val out = ArrayList<TagField>()
        val used = HashSet<String>()
        for (item in arr) {
            val obj = item as? JsonObject ?: continue
            val label = str(obj, "label")?.trim()?.take(16).orEmpty()
            if (label.isEmpty()) continue
            val type = TagField.normalizeType(str(obj, "type"))
            var key = str(obj, "key").orEmpty()
                .trim().lowercase()
                .replace(Regex("[^a-z0-9_]"), "_")
                .trim('_')
            if (key.isEmpty()) key = "field_${out.size + 1}"
            while (!used.add(key)) key = "${key}_${out.size + 1}"
            val options = (obj["options"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                ?.take(8)
                .orEmpty()
            out += TagField(
                key = key,
                label = label,
                type = type,
                unit = if (type == TagField.TYPE_NUMBER) str(obj, "unit")?.trim()?.take(8).orEmpty() else "",
                options = if (type == TagField.TYPE_ENUM) options else emptyList(),
                required = flag(obj, "required"),
                hint = str(obj, "hint")?.trim()?.take(60).orEmpty(),
            )
            if (out.size >= 8) break
        }
        return out
    }

    private fun str(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.contentOrNull

    private fun flag(obj: JsonObject, key: String): Boolean {
        val v = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: return false
        return v == "true" || v == "1" || v == "yes"
    }
}