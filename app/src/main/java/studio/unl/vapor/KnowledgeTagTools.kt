// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import studio.unl.vapor.knowledge.KbAggregateQuery
import studio.unl.vapor.knowledge.KbEntry
import studio.unl.vapor.knowledge.KnowledgeVault
import studio.unl.vapor.knowledge.TagField
import studio.unl.vapor.knowledge.TagFormat
import studio.unl.vapor.knowledge.TagTemplate
import studio.unl.vapor.knowledge.parseJsonFieldsObject
import studio.unl.vapor.knowledge.parseTagFieldsArgument
import studio.unl.vapor.knowledge.toStringFieldMap
import studio.unl.vapor.memory.FlashBank
import kotlin.math.roundToInt

internal const val KNOWLEDGE_TAG_GROUP = "knowledge_tags"

internal data class KnowledgeTagToolEntry(
    val tool: AgentTool,
    val exposure: ToolExposure = ToolExposure.DIRECT,
    val sensitive: Boolean = false,
)

/**
 * 「记录类型」工具组（group = "knowledge_tags"）：模板驱动的通用记录流程。
 *
 * 注意：这里操作的是「记录」（闪记下的结构化记录，入口在「库 → 闪记 → 记录」），不是知识库资料
 * （knowledge_item 由 KnowledgeTools 的 kb_list / kb_search / kb_read / kb_manage 管理）。
 * 模型侧描述 / 标签 / 回执一律称「记录」「记录类型」，不要自称 knowledge base——否则模型会把记录当知识库来导入资料。
 * 本组随 settings.knowledge.enabled 总开关启停（见 ChatViewModel）。
 *
 * kb_tag_list / kb_tag_get / kb_tag_create —— 看记录类型、新建记录类型（如 体重 / 吃药 / 车牌）
 * kb_record —— 按记录类型的字段记成该类型下的一条记录（可关联闪记 note_id）
 * kb_entry_list / kb_entry_delete —— 查 / 删某类型下的结构化记录
 * kb_aggregate —— 对某记录类型的记录求和 / 计数 / 分组
 */
internal class KnowledgeTagTools(private val context: Context) {
    private val vault get() = KnowledgeVault.get(context)

    fun all(): List<KnowledgeTagToolEntry> = listOf(
        KnowledgeTagToolEntry(tagListTool()),
        KnowledgeTagToolEntry(tagGetTool()),
        KnowledgeTagToolEntry(tagCreateTool(), sensitive = true),
        KnowledgeTagToolEntry(recordTool()),
        KnowledgeTagToolEntry(entryListTool()),
        KnowledgeTagToolEntry(aggregateTool()),
        KnowledgeTagToolEntry(entryDeleteTool(), sensitive = true),
    )

    private fun ok(text: String): AgentToolResult<Any?> =
        AgentToolResult(content = listOf(TextContent(text)), details = null, isError = false)

    private fun fail(text: String): AgentToolResult<Any?> =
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

    private fun fieldsBlock(tag: TagTemplate, fields: Map<String, String>): String =
        tag.fields.joinToString("；") { f ->
            val v = fields[f.key]
            if (v.isNullOrBlank()) "${f.label} —" else "${f.label} ${TagFormat.fieldValue(f, v)}"
        }

    // ---- kb_tag_list ----

    private fun tagListTool(): AgentTool = AgentTool(
        name = "kb_tag_list",
        description = "List all record types (tag templates): name, one-line description, field names, recorded count. " +
            "These are structured records (e.g. expenses, weight), NOT the knowledge base — never use them to import documents. " +
            "When the user wants to record some kind of information (e.g. \"I want to track expenses\", \"log my weight\"), check here first for a suitable record type; " +
            "use kb_tag_get(tag) for the full field spec, and kb_tag_create to create one when none fits.",
        label = "查看记录类型",
        parameters = schema(),
    ) { _, _, _, _ ->
        val tags = vault.listTags()
        if (tags.isEmpty()) return@AgentTool ok("还没有任何记录类型。可以用 kb_tag_create 新建一个。")
        val entries = vault.entries()
        val counts = entries.groupingBy { it.tagId }.eachCount()
        ok(buildString {
            append("记录类型 ${tags.size} 个：\n")
            tags.forEach { tag ->
                append("- ${tag.name} · ${tag.description.ifBlank { "（无描述）" }}")
                append(" · 已记 ${counts[tag.id] ?: 0} 条")
                append(" · 字段：").append(tag.fields.joinToString("、") { it.label })
                if (!tag.autoAnalyze) append(" · 自动归档已关")
                append("\n")
            }
            append("要按某个记录类型记入：先 kb_tag_get(tag) 看字段 key，再用 kb_record(tag, fields, note_id?) 记入。")
        })
    }

    // ---- kb_tag_get ----

    private fun tagGetTool(): AgentTool = AgentTool(
        name = "kb_tag_get",
        description = "Read the full field spec of one record type (tag template): each field's key, label, type, unit, options, required.",
        label = "读取记录字段",
        parameters = schema(required = listOf("tag")) {
            put("tag", strProp("Record type name or id, e.g. the built-in ledger type"))
        },
    ) { _, params, _, _ ->
        val ref = params.argStr("tag") ?: return@AgentTool fail("缺少 tag 参数")
        val tag = vault.findTag(ref) ?: return@AgentTool fail("找不到记录「$ref」。可用 kb_tag_list 看已有记录，或 kb_tag_create 新建。")
        val count = vault.entriesByTag(tag.id).size
        ok(buildString {
            appendLine("记录：${tag.name}（id=${tag.id}）")
            if (tag.description.isNotBlank()) appendLine("描述：${tag.description}")
            appendLine("闪记命中后自动归档到记录：${if (tag.autoAnalyze) "开" else "关"}")
            appendLine("已记入：$count 条")
            appendLine("字段（${tag.fields.size} 个）：")
            tag.fields.forEach { f ->
                append("- ").append(f.label).append("  key=").append(f.key)
                append("  类型=").append(f.type)
                if (f.unit.isNotBlank()) append("  单位=").append(f.unit)
                if (f.options.isNotEmpty()) append("  可选值=").append(f.options.joinToString("/"))
                if (f.required) append("  必填")
                if (f.hint.isNotBlank()) append("  （").append(f.hint).append("）")
                append("\n")
            }
            append("记入时 fields 用 key 作为字段名，如：{\"${tag.fields.firstOrNull()?.key ?: "field"}\":\"...\"}")
        })
    }

    // ---- kb_tag_create ----

    private fun tagCreateTool(): AgentTool = AgentTool(
        name = "kb_tag_create",
        description = "Create a record type (tag template, NOT a knowledge base): when a quick note or conversation later mentions this kind of information, the model extracts fields with this template and records them under the type. " +
            "Example: the user says \"log my weight from now on\" → create record type \"weight\" with fields weight(weight:number kg required), date(date:datetime). " +
            "Check with kb_tag_list first that no record type with the same name exists. Write actions need user approval.",
        label = "新建记录",
        parameters = schema(required = listOf("name", "fields")) {
            put("name", strProp("Record type name, 2–8 characters, e.g. weight / medication / car plate"))
            put("description", strProp("One sentence describing what this record type records"))
            put("fields", buildJsonObject {
                put("type", "array")
                put("description", "Field template array. label (display name) is required; key is lowercase English/underscore (defaults to label); type is string/number/datetime/enum/bool; required; unit; options only for enum; hint is a filling hint")
                put("items", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                put("key", strProp("Field key, lowercase English/underscore, e.g. weight"))
                put("label", strProp("Field label, e.g. weight"))
                put("type", strProp("Field type: string / number / datetime / enum / bool"))
                put("required", boolProp("Whether the field is required"))
                put("unit", strProp("Optional: unit, e.g. kg / yuan"))
                        put("options", buildJsonObject {
                            put("type", "array")
                    put("description", "Optional: only for enum type")
                            put("items", buildJsonObject { put("type", "string") })
                        })
                put("hint", strProp("Optional: filling hint"))
                    })
                    put("required", buildJsonArray { add(JsonPrimitive("label")) })
                })
            })
            put("auto_analyze", boolProp("Optional: whether a matching quick note is recorded under this record type automatically, default true"))
        },
    ) { _, params, _, _ ->
        val name = params.argStr("name") ?: return@AgentTool fail("缺少 name 参数")
        val fields = parseTagFieldsArgument(params)
        if (fields.isEmpty()) return@AgentTool fail("fields 至少需要一个字段（每个字段含 label，可选 key/type/required/options/unit）")
        val result = vault.createTag(
            name = name,
            description = params.argStr("description").orEmpty(),
            fields = fields,
            autoAnalyze = params.argBool("auto_analyze") ?: true,
        )
        result.fold(
            onSuccess = { tag ->
                ok(buildString {
                    append("已创建记录「${tag.name}」（id=${tag.id}）：\n")
                    tag.fields.forEach { f ->
                        append("- ").append(f.label).append("(").append(f.key).append(":").append(f.type)
                        if (f.options.isNotEmpty()) append("[").append(f.options.joinToString("/")).append("]")
                        if (f.unit.isNotBlank()) append(" ").append(f.unit)
                        if (f.required) append(" 必填")
                        append(")\n")
                    }
                    append("以后用户说「记…」或闪记内容命中这个模板时，用 kb_record(\"${tag.name}\", fields) 记入。")
                })
            },
            onFailure = { error -> fail("创建记录失败：${error.message ?: "未知错误"}") },
        )
    }

    // ---- kb_record ----

    private fun recordTool(): AgentTool = AgentTool(
        name = "kb_record",
        description = "Record one structured entry under a record type (tag template). This writes a RECORD, not a knowledge-base document — records are listed under Library → Quick notes → Records; do not use it to store documents or reference material. " +
            "fields must use field keys returned by kb_tag_get; fill only information that actually appears in the content, omit missing fields and never invent them; " +
            "when extracting from a quick note pass note_id to link the source (check first before recording the same note twice to avoid duplicates). " +
            "If one piece of content contains several entries, call it once per entry.",
        label = "记入记录",
        parameters = schema(required = listOf("tag", "fields")) {
            put("tag", strProp("Record type name or id, e.g. the built-in ledger type"))
            put("fields", buildJsonObject {
                put("type", "object")
                put("description", "Field object: key is a field key from kb_tag_get, value is the extracted value (e.g. {\"amount\":\"25\",\"merchant\":\"McDonald's\",\"category\":\"dining\",\"content\":\"lunch\",\"location\":\"downtown\"})")
                put("additionalProperties", buildJsonObject { put("type", "string") })
            })
            put("note_id", strProp("Optional: source flash capture id (links the record to that quick note)"))
            put("note_title", strProp("Optional: source title"))
        },
    ) { _, params, _, _ ->
        val ref = params.argStr("tag") ?: return@AgentTool fail("缺少 tag 参数")
        val fieldsMap: Map<String, String> = when (val f = (params as? JsonObject)?.get("fields")) {
            is JsonObject -> f.toStringFieldMap()
            is JsonPrimitive -> parseJsonFieldsObject(f.contentOrNull)
            else -> emptyMap()
        }
        if (fieldsMap.isEmpty()) return@AgentTool fail("fields 不能为空：按 kb_tag_get 返回的字段 key 填值，如 {\"amount\":\"25\"}")
        val noteId = params.argStr("note_id")
        val note = noteId?.let { runCatching { FlashBank.find(it) }.getOrNull() }
        val result = vault.record(
            ref = ref,
            fields = fieldsMap,
            noteId = noteId,
            noteTitle = params.argStr("note_title") ?: note?.title,
            rawText = note?.text,
            auto = false,
        )
        when (result) {
            is studio.unl.vapor.knowledge.RecordResult.Success -> {
                val entry = result.entry
                ok(buildString {
                    append("已记入「${result.tag.name}」（entry_id=${entry.id}）：")
                    append(TagFormat.headline(result.tag, entry.fields, maxFields = 6).ifBlank { entry.fields.toString() })
                    append("\n字段：").append(fieldsBlock(result.tag, entry.fields))
                    if (result.missingOptional.isNotEmpty()) {
                        append("\n未填写的可选字段：").append(result.missingOptional.joinToString("、"))
                    }
                    if (entry.noteId != null) append("\n已关联闪记：${entry.noteId}")
                })
            }
            is studio.unl.vapor.knowledge.RecordResult.Failure -> {
                fail(
                    result.message + "\n可先用 kb_tag_get(\"$ref\") 查看字段约定，补齐必填字段后再调用 kb_record。",
                )
            }
        }
    }

    // ---- kb_entry_list ----

    private fun entryListTool(): AgentTool = AgentTool(
        name = "kb_entry_list",
        description = "List structured records under one record type (omit the tag for all record types): each row shows time, record type, field summary, entry_id and source quick note. " +
            "Records are NOT knowledge-base documents. " +
            "Supports keyword query and date range from / to (yyyy-MM-dd, inclusive, by the record's date field or record time). Use kb_aggregate for statistics.",
        label = "查看记录",
        parameters = schema {
            put("tag", strProp("Optional: record type name or id, e.g. bookkeeping; omit to list all record types"))
            put("query", strProp("Optional: keyword (matches field values and source title)"))
            put("from", strProp("Optional: start date yyyy-MM-dd (inclusive)"))
            put("to", strProp("Optional: end date yyyy-MM-dd (inclusive)"))
            put("limit", intProp("Max entries to return (default 12, max 50)"))
        },
    ) { _, params, _, _ ->
        val tagRef = params.argStr("tag")
        val template = if (tagRef != null) {
            vault.findTag(tagRef) ?: return@AgentTool fail("找不到记录「$tagRef」。可用 kb_tag_list 看已有记录。")
        } else null
        val templates = vault.listTags().associateBy { it.id }
        val needle = params.argStr("query")?.lowercase()
        val from = params.argStr("from")?.let { TagFormat.parseDayStart(it) }
        val to = params.argStr("to")?.let { TagFormat.parseDayStart(it) }?.plus(24L * 3600 * 1000 - 1)
        val limit = (params.argInt("limit") ?: 12).coerceIn(1, 50)
        val filtered = vault.entries().asSequence()
            .filter { entry -> template == null || entry.tagId == template.id }
            .filter { entry ->
                if (needle == null) true else {
                    entry.fields.values.any { it.lowercase().contains(needle) } ||
                        entry.noteTitle.orEmpty().lowercase().contains(needle) ||
                        entry.rawText.orEmpty().lowercase().contains(needle) ||
                        templates[entry.tagId]?.name.orEmpty().lowercase().contains(needle)
                }
            }
            .filter { entry ->
                val time = entryTime(entry, templates[entry.tagId])
                (from == null || time >= from) && (to == null || time <= to)
            }
            .take(limit)
            .toList()
        if (filtered.isEmpty()) {
            val scopeText = listOfNotNull(template?.name, needle?.let { "关键词「$it」" }).joinToString("、").ifBlank { "当前条件" }
            return@AgentTool ok("没有符合条件的记录（$scopeText）。可以用 kb_tag_list 看看有哪些记录类型，或用 kb_record 记入。")
        }
        ok(buildString {
            val title = template?.name ?: "全部记录"
            append("记录（$title）${filtered.size} 条：\n")
            filtered.forEachIndexed { index, entry ->
                val tag = templates[entry.tagId]
                append("${index + 1}. [${TagFormat.formatTime(entry.createdAt)}] ${tag?.name ?: entry.tagId} · ")
                append(TagFormat.headline(tag, entry.fields, maxFields = 6).ifBlank { entry.fields.toString() })
                append("\n   entry_id=${entry.id}")
                if (!entry.noteId.isNullOrBlank()) append(" · 来自闪记：${entry.noteTitle?.take(30) ?: entry.noteId}（note_id=${entry.noteId}）")
                append("\n   字段：").append(if (tag != null) fieldsBlock(tag, entry.fields) else entry.fields.toString())
                append("\n")
            }
        })
    }

    private fun entryTime(entry: KbEntry, template: TagTemplate?): Long {
        val dateField = template?.fields?.firstOrNull { it.type == TagField.TYPE_DATETIME }
        val raw = dateField?.let { entry.fields[it.key] }
            ?: listOf("time", "date", "occurredAt", "startAt").asSequence().mapNotNull { entry.fields[it] }.firstOrNull()
        return TagFormat.parseDateMillis(raw) ?: entry.createdAt
    }

    // ---- kb_aggregate ----

    private fun aggregateTool(): AgentTool = AgentTool(
        name = "kb_aggregate",
        description = "Aggregate structured records under one record type (NOT knowledge-base documents): sum_field sums a numeric field (omit to count), group_by groups, " +
            "filter_field / filter_value filters, from / to (yyyy-MM-dd, inclusive) limits by the record's date field. " +
            "Prefer it for bookkeeping, statistics and summary questions (e.g. \"how much did I spend on dining this month\", \"what's my average weight\") instead of listing with kb_entry_list and adding up yourself.",
        label = "统计记录",
        parameters = schema(required = listOf("tag")) {
            put("tag", strProp("Record type name or id, e.g. the built-in ledger type"))
            put("sum_field", strProp("Optional: numeric field key to sum (e.g. amount / weight); empty just counts"))
            put("group_by", strProp("Optional: group-by field key (e.g. category / merchant)"))
            put("filter_field", strProp("Optional: filter field key (e.g. category); use together with filter_value"))
            put("filter_value", strProp("Optional: filter value (e.g. dining)"))
            put("from", strProp("Optional: start date yyyy-MM-dd (inclusive)"))
            put("to", strProp("Optional: end date yyyy-MM-dd (inclusive)"))
            put("limit", intProp("Optional: max groups to return (default 20, max 50)"))
        },
    ) { _, params, _, _ ->
        val ref = params.argStr("tag") ?: return@AgentTool fail("缺少 tag 参数")
        val template = vault.findTag(ref) ?: return@AgentTool fail("找不到记录「$ref」。可用 kb_tag_list 看已有记录。")
        val from = params.argStr("from")?.let { TagFormat.parseDayStart(it) }
        val to = params.argStr("to")?.let { TagFormat.parseDayStart(it) }?.plus(24L * 3600 * 1000 - 1)
        val sumField = params.argStr("sum_field")
        val sumFieldDef = sumField?.let { key -> template.field(key) }
        if (sumField != null && sumFieldDef == null) {
            return@AgentTool fail("记录「${template.name}」没有字段 $sumField。可用字段：${template.fields.joinToString("、") { "${it.label}(${it.key})" }}")
        }
        val agg = vault.aggregate(
            KbAggregateQuery(
                tag = template.name,
                sumField = sumField,
                groupBy = params.argStr("group_by"),
                filterField = params.argStr("filter_field"),
                filterValue = params.argStr("filter_value"),
                fromMillis = from,
                toMillis = to,
                top = (params.argInt("limit") ?: 20).coerceIn(1, 50),
            ),
        )
        if (agg.count == 0) {
            return@AgentTool ok("「${template.name}」在指定条件下没有可统计的记录。可先用 kb_entry_list(tag=\"${template.name}\") 看看有哪些内容。")
        }
        ok(buildString {
            val filterText = params.argStr("filter_field")?.let { f ->
                "，筛选 ${template.field(f)?.label ?: f}=${params.argStr("filter_value").orEmpty()}"
            }.orEmpty()
            val rangeText = listOfNotNull(params.argStr("from"), params.argStr("to")).joinToString("～").let { if (it.isBlank()) "" else "，日期 $it" }
            appendLine("「${template.name}」统计：")
            appendLine("- 条数：${agg.count}$filterText$rangeText")
            if (agg.sumUsed) {
                val unit = sumFieldDef?.unit.orEmpty()
                appendLine("- 合计：${TagFormat.formatNumberWithUnit(agg.total, unit)}")
            }
            if (params.argStr("group_by") != null) {
                appendLine("- 分组（${params.argStr("group_by")}）：")
                agg.groups.forEach { (name, value) ->
                    val valueText = if (agg.sumUsed) TagFormat.formatNumberWithUnit(value, sumFieldDef?.unit.orEmpty()) else "${value.toInt()} 条"
                    val pct = if (agg.sumUsed && agg.total > 0) "（${(value / agg.total * 100).roundToInt()}%）" else ""
                    appendLine("  · $name：$valueText$pct")
                }
            }
            append("需要明细可用 kb_entry_list(tag=\"${template.name}\")。")
        })
    }

    // ---- kb_entry_delete ----

    private fun entryDeleteTool(): AgentTool = AgentTool(
        name = "kb_entry_delete",
        description = "Delete one structured record under a record type (entry_id comes from kb_entry_list). Deletion cannot be undone; confirm first; the source quick note itself is not deleted.",
        label = "删除记录",
        parameters = schema(required = listOf("entry_id")) {
            put("entry_id", strProp("Record entry_id to delete (entry_id=...)"))
        },
    ) { _, params, _, _ ->
        val id = params.argStr("entry_id") ?: return@AgentTool fail("缺少 entry_id 参数")
        if (vault.deleteEntry(id)) ok("已删除记录：$id") else fail("找不到记录：$id（可先用 kb_entry_list 确认）")
    }
}