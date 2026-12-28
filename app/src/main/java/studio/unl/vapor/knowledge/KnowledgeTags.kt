// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.knowledge

import android.content.Context
import com.pencilcore.vapor.data.KbEntryEntity
import com.pencilcore.vapor.data.KbTagEntity
import com.pencilcore.vapor.data.KnowledgeDao
import com.pencilcore.vapor.data.VaporDatabase
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 知识库「标签」体系：一套模板（schema）驱动的通用记录流程。
 *
 * 闪记 → 模型按标签模板抽取字段并打标签 → 写入该标签下的一条结构化记录（[KbEntry]）。
 * 「记账」只是内置的第一个模板；以后记体重、吃药、车牌……只要新建一个模板，流程完全复用，不改代码。
 */

/** 标签模板里的一个字段。 */
data class TagField(
    val key: String,
    val label: String,
    /** string / number / datetime / enum / bool */
    val type: String = TYPE_STRING,
    val unit: String = "",
    val options: List<String> = emptyList(),
    val required: Boolean = false,
    val hint: String = "",
) {
    companion object {
        const val TYPE_STRING = "string"
        const val TYPE_NUMBER = "number"
        const val TYPE_DATETIME = "datetime"
        const val TYPE_ENUM = "enum"
        const val TYPE_BOOL = "bool"

        val types = listOf(TYPE_STRING, TYPE_NUMBER, TYPE_DATETIME, TYPE_ENUM, TYPE_BOOL)

        fun normalizeType(raw: String?): String = when (raw?.trim()?.lowercase()) {
            TYPE_NUMBER, "int", "integer", "double", "float", "number" -> TYPE_NUMBER
            TYPE_DATETIME, "date", "time", "datetime" -> TYPE_DATETIME
            TYPE_ENUM, "options", "select" -> TYPE_ENUM
            TYPE_BOOL, "boolean", "bool" -> TYPE_BOOL
            else -> TYPE_STRING
        }
    }
}

/** 一个标签模板：名称 + 描述 + 字段约定。 */
data class TagTemplate(
    val id: String,
    val name: String,
    val description: String = "",
    val fields: List<TagField> = emptyList(),
    /** 闪记自动分析命中该标签时，是否自动记入知识库。 */
    val autoAnalyze: Boolean = true,
    val builtin: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    /**
     * 内置模板的版本号（[BuiltinTags] 清单版本）；自定义模板恒为 0。
     * 旧版落库的 kb_tag 行迁移后是 0：没被用户改过的会按 [BuiltinTags] 升级到最新，
     * 用户改过的只记录版本号、不覆盖用户内容。
     */
    val templateVersion: Int = 0,
) {
    /** 内容（不含版本号 / 时间戳 / 自动记入开关）是否与另一模板一致。 */
    fun sameContent(other: TagTemplate): Boolean =
        name == other.name && description == other.description && fields == other.fields

    fun field(key: String): TagField? = fields.firstOrNull { it.key == key }

    fun labelOf(key: String): String = field(key)?.label ?: key

    /** 紧凑字段说明（给模型看的一行）：金额(amount:number 元 必填)；类别(category:enum[餐饮/交通/…])。 */
    fun compactSchema(): String = fields.joinToString("; ") { f ->
        buildString {
            append(f.label).append("(").append(f.key).append(":").append(f.type)
            if (f.options.isNotEmpty()) append("[").append(f.options.joinToString("/")).append("]")
            if (f.unit.isNotBlank()) append(" ").append(f.unit)
            if (f.required) append(" required")
            append(")")
        }
    }

    /** 给模型看的完整字段说明（多行）。 */
    fun promptSchema(): String = buildString {
        append("- ").append(name)
        if (description.isNotBlank()) append(" (").append(description).append(")")
        append("\n  fields: ").append(compactSchema().ifBlank { "(no fields; record raw text only)" }).append("\n")
        fields.forEach { f ->
            val notes = buildList {
                if (f.options.isNotEmpty()) add("options: ${f.options.joinToString(" / ")}")
                if (f.unit.isNotBlank()) add("unit: ${f.unit}")
                if (f.required) add("required")
                if (f.hint.isNotBlank()) add(f.hint)
            }
            if (notes.isNotEmpty()) append("  · ").append(f.label).append(": ").append(notes.joinToString("; ")).append("\n")
        }
    }
}

/** 标签下的一条记录（知识库按标签分类的条目）。 */
data class KbEntry(
    val id: String,
    val tagId: String,
    val fields: Map<String, String>,
    val noteId: String? = null,
    val noteTitle: String? = null,
    val rawText: String? = null,
    val auto: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/** 记入一条记录的结果：成功返回条目；缺必填字段等情况返回失败说明。 */
sealed class RecordResult {
    data class Success(val entry: KbEntry, val tag: TagTemplate, val missingOptional: List<String> = emptyList()) : RecordResult()
    data class Failure(val message: String, val missing: List<TagField> = emptyList()) : RecordResult()
}

data class KbAggregateQuery(
    val tag: String,
    val sumField: String? = null,
    val groupBy: String? = null,
    val filterField: String? = null,
    val filterValue: String? = null,
    val dateField: String? = null,
    val fromMillis: Long? = null,
    val toMillis: Long? = null,
    val top: Int = 20,
)

data class KbAggregateResult(
    val total: Double,
    val count: Int,
    val groups: List<Pair<String, Double>>,
    val sumUsed: Boolean,
)

/** 标签概览卡片（如 记账：本月支出 ¥128 · 3 笔 · 餐饮 45%）。 */
data class TagOverview(
    val tagId: String,
    val tagName: String,
    val title: String,
    val value: String,
    val detail: String,
    val shares: List<Pair<String, Double>>,
)

/** 格式化与解析：字段值显示、金额、日期时间、数字。 */
object TagFormat {
    private val dateFormats = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd")

    fun parseNumber(raw: String?): Double? {
        val text = raw?.trim().orEmpty()
            .replace(",", "").replace("¥", "").replace("￥", "").replace("元", "").trim()
        if (text.isEmpty()) return null
        return text.toDoubleOrNull() ?: Regex("-?\\d+(\\.\\d+)?").find(text)?.value?.toDoubleOrNull()
    }

    /** 归一化数字字符串（去掉 ¥、元、千分位，保留有效数字）；解析不了返回原文本。 */
    fun normalizeNumber(raw: String): String {
        val value = parseNumber(raw) ?: return raw.trim()
        return formatPlainNumber(value)
    }

    fun formatPlainNumber(value: Double): String {
        val rounded = (value * 100.0).roundToLong() / 100.0
        return if (rounded == floor(rounded)) rounded.toLong().toString() else rounded.toString()
    }

    fun formatMoney(value: Double): String {
        val rounded = (value * 100.0).roundToLong() / 100.0
        return if (rounded == floor(rounded)) "¥${rounded.toLong()}" else "¥${String.format(Locale.CHINA, "%.2f", rounded)}"
    }

    /** 数字字段带单位的显示：元 → ¥25；其它单位 → 25 kg。 */
    fun formatNumberWithUnit(value: Double, unit: String = ""): String =
        if (unit == "元" || unit == "块钱" || unit == "¥") formatMoney(value) else buildString {
            append(formatPlainNumber(value))
            if (unit.isNotBlank()) append(" ").append(unit)
        }

    fun parseDateMillis(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.length < 8) return null
        val normalized = text.replace('/', '-').replace('T', ' ').substringBefore('.').trim()
        if (!Regex("^\\d{4}-\\d{1,2}-\\d{1,2}").containsMatchIn(normalized)) return null
        for (pattern in dateFormats) {
            val parsed = runCatching { SimpleDateFormat(pattern, Locale.CHINA).parse(normalized)?.time }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    fun formatTime(millis: Long, pattern: String = "yyyy-MM-dd HH:mm"): String =
        SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))

    fun normalizeDatetime(raw: String): String {
        val millis = parseDateMillis(raw) ?: return raw.trim()
        val hasTime = raw.contains(':')
        return formatTime(millis, if (hasTime) "yyyy-MM-dd HH:mm" else "yyyy-MM-dd")
    }

    fun normalizeFlag(raw: String): String = when (raw.trim().lowercase()) {
        "true", "1", "yes", "y", "是", "对" -> "true"
        "false", "0", "no", "n", "否", "不是" -> "false"
        else -> raw.trim()
    }

    /** 字段值的展示文本：金额带 ¥、数字带单位、布尔为 是/否，其余原样。 */
    fun fieldValue(field: TagField?, raw: String): String = when (field?.type) {
        TagField.TYPE_NUMBER -> parseNumber(raw)?.let { formatNumberWithUnit(it, field.unit) } ?: raw
        TagField.TYPE_BOOL -> if (normalizeFlag(raw) == "true") "是" else "否"
        else -> raw
    }

    /** 模板驱动的字段摘要（卡片/回执里的一行）：记账 → ¥25 · 餐饮 · 麦当劳 · 徐汇。 */
    fun headline(template: TagTemplate?, fields: Map<String, String>, maxFields: Int = 4): String {
        if (template == null) {
            return fields.entries.take(maxFields).joinToString(" · ") { (k, v) -> "$k $v" }
        }
        val ordered = template.fields.mapNotNull { f -> fields[f.key]?.takeIf { it.isNotBlank() }?.let { f to it } }
        if (ordered.isEmpty()) return ""
        return ordered.take(maxFields).joinToString(" · ") { (f, v) -> fieldValue(f, v) }
    }

    fun monthRange(now: Long): Pair<Long, Long> {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis
        cal.add(Calendar.MONTH, 1)
        return start to cal.timeInMillis
    }

    fun parseDayStart(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).parse(text.replace('/', '-'))?.time
        }.getOrNull()
    }
}

/** 内置标签模板。 */
object BuiltinTags {
    const val LEDGER_ID = "tag_ledger"
    const val LEDGER_NAME = "记账"
    /**
     * 内置「记账」模板的版本号。改动 [ledgerFields] / 名称 / 描述等内置定义时 +1，
     * 并把改动前的定义追加进 [ledgerHistory]（升级时靠它判断用户有没有改过模板）。
     */
    const val LEDGER_TEMPLATE_VERSION = 1

    val ledgerFields: List<TagField> = listOf(
        TagField(
            key = "amount",
            label = "金额",
            type = TagField.TYPE_NUMBER,
            unit = "元",
            required = true,
            hint = "实际支付或收入的数字金额（正数）",
        ),
        TagField(
            key = "merchant",
            label = "商户/程序",
            type = TagField.TYPE_STRING,
            hint = "收款方、店铺，或发生消费的 App（如 聊天、支付、生活服务、交通卡）",
        ),
        TagField(
            key = "content",
            label = "消费内容",
            type = TagField.TYPE_STRING,
            hint = "买了什么、做了什么（如 午饭、打车、会员充值）",
        ),
        TagField(
            key = "category",
            label = "类别",
            type = TagField.TYPE_ENUM,
            options = listOf("餐饮", "交通", "购物", "娱乐", "居住", "医疗", "学习", "人情", "其他"),
        ),
        TagField(key = "location", label = "地点", type = TagField.TYPE_STRING),
        TagField(
            key = "time",
            label = "时间",
            type = TagField.TYPE_DATETIME,
            hint = "yyyy-MM-dd HH:mm；内容里没有就用闪记时间",
        ),
    )

    val ledger: TagTemplate = TagTemplate(
        id = LEDGER_ID,
        name = LEDGER_NAME,
        description = "记录一笔消费或收入",
        fields = ledgerFields,
        autoAnalyze = true,
        builtin = true,
        templateVersion = LEDGER_TEMPLATE_VERSION,
    )
    /** 「记账」的历史内置定义（从旧到新），不含当前版本。改动内置模板时把上一版快照追加到这里。 */
    val ledgerHistory: List<TagTemplate> = listOf(
        // v0：引入 templateVersion 之前的默认记账模板（字段与 v1 相同，仅没有版本号）
        ledger.copy(templateVersion = 0),
    )

    /** 每个内置模板 id 对应的历史定义。 */
    val history: Map<String, List<TagTemplate>> = mapOf(LEDGER_ID to ledgerHistory)

    fun all(): List<TagTemplate> = listOf(ledger)

    fun find(id: String): TagTemplate? = all().firstOrNull { it.id == id }
}

/** 内置模板被用户删除后的墓碑记录：防止下次启动 [TagKnowledgeStore.ensureDefaults] 又把它建回来。 */
interface TagTombstones {
    fun isDeleted(builtinId: String): Boolean
    fun markDeleted(builtinId: String)
    fun clear(builtinId: String)
}

/** 默认实现（进程内）：测试或没有 Context 的场景使用。 */
class InMemoryTombstones : TagTombstones {
    private val deleted = LinkedHashSet<String>()
    override fun isDeleted(builtinId: String): Boolean = deleted.contains(builtinId)
    override fun markDeleted(builtinId: String) { deleted.add(builtinId) }
    override fun clear(builtinId: String) { deleted.remove(builtinId) }
}

/** SharedPreferences 持久化的墓碑（独立文件 vapor_knowledge_tags，不跟设置 / 隐私数据混在一起）。 */
class PrefsTombstones(context: Context) : TagTombstones {
    private val prefs = context.applicationContext.getSharedPreferences("vapor_knowledge_tags", Context.MODE_PRIVATE)
    override fun isDeleted(builtinId: String): Boolean = prefs.getBoolean(KEY_PREFIX + builtinId, false)
    override fun markDeleted(builtinId: String) { prefs.edit().putBoolean(KEY_PREFIX + builtinId, true).apply() }
    override fun clear(builtinId: String) { prefs.edit().remove(KEY_PREFIX + builtinId).apply() }

    private companion object {
        const val KEY_PREFIX = "deleted_"
    }
}

/** 标签模板 / 记录 / 聚合的仓库：全部落本机 Room（kb_tag / kb_entry），不额外引入服务。 */
class TagKnowledgeStore(
    private val dao: KnowledgeDao,
    private val tombstones: TagTombstones = InMemoryTombstones(),
) {
    private val revisionState = MutableStateFlow(0L)
    val revision: StateFlow<Long> = revisionState

    /** 最近一次读到的标签列表快照：给系统提示词（非挂起上下文）注入「当前标签模板」用。 */
    @Volatile
    private var cachedTagList: List<TagTemplate> = emptyList()

    fun cachedTags(): List<TagTemplate> = cachedTagList

    private fun bump() {
        revisionState.value = revisionState.value + 1
    }

    private suspend fun refreshCacheLocked() {
        cachedTagList = dao.tags().map { it.toTemplate() }
    }

    // ---- 模板 ----

    /**
     * 按 id 补齐 / 升级内置标签模板：
     * - 没见过的内置模板（且没被墓碑标记删除过）自动新建；
     * - 已存在、版本比当前内置定义旧、且内容与本内置模板的任一历史定义一致（用户没改过）→ 升级到最新定义，
     *   保留用户自己的 id / createdAt / autoAnalyze 开关；
     * - 用户改过的旧模板不覆盖内容，只把 templateVersion 记到最新，避免每次启动重复比较；
     * - 用户删过的内置模板（墓碑）不重建。
     * @return 是否有写库变动
     */
    suspend fun ensureDefaults(): Boolean = withContext(Dispatchers.IO) {
        val stamped = System.currentTimeMillis()
        var changed = false
        val existingById = dao.tags().associateBy { it.id }
        for (builtin in BuiltinTags.all()) {
            if (tombstones.isDeleted(builtin.id)) continue
            val existing = existingById[builtin.id]
            if (existing == null) {
                dao.upsertTag(builtin.toEntity(stamped))
                changed = true
                continue
            }
            val stored = existing.toTemplate()
            if (stored.templateVersion >= builtin.templateVersion) continue
            val history = BuiltinTags.history[builtin.id].orEmpty()
            val untouched = stored.sameContent(builtin) || history.any { stored.sameContent(it) }
            val upgraded = if (untouched) {
                stored.copy(
                    name = builtin.name,
                    description = builtin.description,
                    fields = builtin.fields,
                    templateVersion = builtin.templateVersion,
                )
            } else {
                stored.copy(templateVersion = builtin.templateVersion)
            }
            dao.upsertTag(upgraded.toEntity(stamped, createdAt = existing.createdAt))
            changed = true
        }
        if (changed) {
            refreshCacheLocked()
            bump()
        }
        changed
    }

    suspend fun listTags(): List<TagTemplate> = withContext(Dispatchers.IO) {
        ensureDefaults()
        dao.tags().map { it.toTemplate() }.also { cachedTagList = it }
    }

    /** 按 id 或名称（忽略首尾空白、大小写）查找标签。 */
    suspend fun findTag(ref: String?): TagTemplate? = withContext(Dispatchers.IO) {
        val key = ref?.trim().orEmpty()
        if (key.isEmpty()) return@withContext null
        ensureDefaults()
        val all = dao.tags().map { it.toTemplate() }
        cachedTagList = all
        all.firstOrNull { it.id == key } ?: all.firstOrNull { it.name.equals(key, ignoreCase = true) }
    }

    suspend fun createTag(
        name: String,
        description: String,
        fields: List<TagField>,
        autoAnalyze: Boolean = true,
    ): Result<TagTemplate> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanName = name.trim().take(16)
            require(cleanName.isNotEmpty()) { "标签名称不能为空" }
            ensureDefaults()
            val existing = dao.tags().firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
            require(existing == null) { "已有同名标签「${existing?.name ?: cleanName}」，直接用它即可" }
            val cleanFields = sanitizeFields(fields)
            require(cleanFields.isNotEmpty()) { "标签至少需要一个字段（如 金额 / 日期 / 数值）" }
            val now = System.currentTimeMillis()
            val template = TagTemplate(
                id = "tag_" + UUID.randomUUID().toString().replace("-", "").take(12),
                name = cleanName,
                description = description.trim().take(60),
                fields = cleanFields,
                autoAnalyze = autoAnalyze,
                builtin = false,
                createdAt = now,
                updatedAt = now,
            )
            dao.upsertTag(template.toEntity(now))
            refreshCacheLocked()
            bump()
            template
        }
    }

    suspend fun updateTag(template: TagTemplate): Result<TagTemplate> = withContext(Dispatchers.IO) {
        runCatching {
            val now = System.currentTimeMillis()
            val clean = template.copy(
                name = template.name.trim().take(16),
                description = template.description.trim().take(60),
                fields = sanitizeFields(template.fields),
                updatedAt = now,
            )
            require(clean.name.isNotEmpty()) { "标签名称不能为空" }
            require(clean.fields.isNotEmpty()) { "标签至少需要一个字段" }
            dao.upsertTag(clean.toEntity(now, createdAt = template.createdAt.takeIf { it > 0 } ?: now))
            refreshCacheLocked()
            bump()
            clean
        }
    }

    /** 删除标签及其下全部记录（单事务）；内置模板额外写墓碑，之后不再自动重建。 */
    suspend fun deleteTag(tagId: String): Boolean = withContext(Dispatchers.IO) {
        val tag = dao.tag(tagId) ?: return@withContext false
        dao.deleteTagWithEntries(tagId)
        if (tag.builtin || BuiltinTags.find(tagId) != null) tombstones.markDeleted(tagId)
        refreshCacheLocked()
        bump()
        true
    }

    private fun sanitizeFields(fields: List<TagField>): List<TagField> {
        val used = HashSet<String>()
        return fields.mapIndexedNotNull { index, raw ->
            val label = raw.label.trim().take(16)
            if (label.isEmpty()) return@mapIndexedNotNull null
            var key = raw.key.trim().lowercase().replace(Regex("[^a-z0-9_]"), "_").trim('_')
            if (key.isEmpty()) key = "field_${index + 1}"
            while (!used.add(key)) key = "${key}_${index + 1}"
            val type = TagField.normalizeType(raw.type)
            raw.copy(
                key = key,
                label = label,
                type = type,
                unit = raw.unit.trim().take(8),
                options = if (type == TagField.TYPE_ENUM) {
                    raw.options.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(20)
                } else {
                    emptyList()
                },
                hint = raw.hint.trim().take(60),
            )
        }
    }

    // ---- 记录 ----

    /**
     * 按标签模板校验并记入一条记录。
     * @param ref 标签 id 或名称
     * @param at 记录时间（默认当前时间）；模板里的时间字段缺失时用它补齐
     */
    suspend fun record(
        ref: String,
        fields: Map<String, String>,
        noteId: String? = null,
        noteTitle: String? = null,
        rawText: String? = null,
        auto: Boolean = false,
        at: Long = System.currentTimeMillis(),
    ): RecordResult = withContext(Dispatchers.IO) {
        val template = findTag(ref) ?: return@withContext RecordResult.Failure("找不到标签「$ref」。先用 kb_tag_list 看有哪些标签，或用 kb_tag_create 新建模板。")
        val normalized = normalizeFields(template, fields, at)
        val missing = template.fields.filter { it.required && normalized[it.key].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            return@withContext RecordResult.Failure(
                "「${template.name}」缺少必填字段：" + missing.joinToString("、") { "${it.label}(${it.key})" },
                missing = missing,
            )
        }
        val now = System.currentTimeMillis()
        val cleanNoteId = noteId?.takeIf { it.isNotBlank() }
        val entry = KbEntry(
            id = "e-" + UUID.randomUUID().toString().replace("-", "").take(14),
            tagId = template.id,
            fields = normalized,
            noteId = cleanNoteId,
            noteTitle = noteTitle?.trim()?.take(60)?.takeIf { it.isNotEmpty() },
            rawText = rawText?.trim()?.take(2000)?.takeIf { it.isNotEmpty() },
            auto = auto,
            createdAt = at,
            updatedAt = now,
        )
        if (!auto && cleanNoteId != null) {
            // 同一条闪记此前被后台自动分析写过的自动记录（auto=true）：模型手动 kb_record 记入时以手动这条为准，
            // 删掉旧的自动记录，避免同一条闪记在知识库/统计里出现「自动一条 + 手动一条」的重复。
            dao.entriesByNote(cleanNoteId).map { it.toEntry() }.filter { it.auto }.forEach { dao.deleteEntry(it.id) }
        }
        dao.upsertEntry(entry.toEntity())
        bump()
        RecordResult.Success(entry, template, missingOptional = template.fields
            .filter { !it.required && normalized[it.key].isNullOrBlank() }
            .map { it.label })
    }

    /**
     * 用一次分析结果替换某条闪记名下的记录：先删旧的自动记录，再把每条 items 记入（任一条缺必填就跳过该条）。
     * 返回当前这条闪记名下的记录（新写入的，或保留的手动记录）；没写入任何东西时返回空列表。
     *
     * [keepManual]（默认跟随 [auto]）：
     * - true：后台自动分析只替换自动记录（auto=true），模型用 kb_record 记下的手动记录（auto=false）原样保留；
     *   只要这条闪记已有手动记录，后台分析就不再重复写一份，避免「刚记好又被后台分析删掉 / 写重」。
     * - false：用户明确点「记入 / 更新知识库记录」时整体替换这条闪记名下的全部记录。
     */
    suspend fun replaceNoteEntries(
        ref: String?,
        items: List<Map<String, String>>,
        noteId: String,
        noteTitle: String?,
        rawText: String?,
        auto: Boolean,
        at: Long,
        keepManual: Boolean = auto,
    ): List<KbEntry> = withContext(Dispatchers.IO) {
        val existing = dao.entriesByNote(noteId).map { it.toEntry() }
        val keptManual = if (keepManual) existing.filter { !it.auto } else emptyList()
        val stale = if (keepManual) existing.filter { it.auto } else existing
        stale.forEach { dao.deleteEntry(it.id) }
        if (keptManual.isNotEmpty()) {
            // 这条闪记已经由模型手动记入过：后台分析不再重复写一份，只清掉旧的自动记录。
            if (stale.isNotEmpty()) bump()
            return@withContext keptManual
        }
        val tagRef = ref?.trim().orEmpty()
        if (tagRef.isEmpty() || items.isEmpty()) {
            if (stale.isNotEmpty()) bump()
            return@withContext emptyList()
        }
        val written = ArrayList<KbEntry>()
        items.forEach { item ->
            when (val result = record(tagRef, item, noteId, noteTitle, rawText, auto, at)) {
                is RecordResult.Success -> written += result.entry
                is RecordResult.Failure -> Unit
            }
        }
        bump()
        written
    }

    suspend fun entries(): List<KbEntry> = withContext(Dispatchers.IO) { dao.entries().map { it.toEntry() } }

    suspend fun entriesByTag(tagId: String): List<KbEntry> = withContext(Dispatchers.IO) {
        dao.entriesByTag(tagId).map { it.toEntry() }
    }

    suspend fun entriesByNote(noteId: String): List<KbEntry> = withContext(Dispatchers.IO) {
        dao.entriesByNote(noteId).map { it.toEntry() }
    }

    suspend fun entry(id: String): KbEntry? = withContext(Dispatchers.IO) { dao.entry(id)?.toEntry() }

    suspend fun deleteEntry(id: String): Boolean = withContext(Dispatchers.IO) {
        val existed = dao.entry(id) != null
        if (existed) {
            dao.deleteEntry(id)
            bump()
        }
        existed
    }

    suspend fun deleteEntriesByNote(noteId: String) = withContext(Dispatchers.IO) {
        dao.deleteEntriesByNote(noteId)
        bump()
    }

    /** 清空全部知识库标签记录（保留标签模板），返回删除条数。 */
    suspend fun clearAllEntries(): Int = withContext(Dispatchers.IO) {
        val count = dao.entries().size
        if (count > 0) {
            dao.deleteAllEntries()
            bump()
        }
        count
    }

    // ---- 校验 / 聚合 / 概览 ----

    private fun normalizeFields(template: TagTemplate, raw: Map<String, String>, at: Long): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val fallbackTime = if (at > 0) TagFormat.formatTime(at, "yyyy-MM-dd HH:mm") else ""
        for (field in template.fields) {
            var value = raw[field.key]?.trim().orEmpty()
            if (value.isEmpty()) {
                if (field.type == TagField.TYPE_DATETIME && fallbackTime.isNotEmpty() && isPrimaryTimeField(field)) {
                    value = fallbackTime
                }
                if (value.isEmpty()) continue
            }
            value = when (field.type) {
                TagField.TYPE_NUMBER -> TagFormat.normalizeNumber(value)
                TagField.TYPE_DATETIME -> TagFormat.normalizeDatetime(value)
                TagField.TYPE_BOOL -> TagFormat.normalizeFlag(value)
                else -> value.take(120)
            }
            if (value.isNotBlank()) out[field.key] = value
        }
        return out
    }

    private fun isPrimaryTimeField(field: TagField): Boolean = field.key in setOf(
        "time", "date", "occurredat", "occurred_at", "at", "startat", "start_at", "createdat", "created_at",
    )

    /** 通用聚合：对某标签下的记录按数值字段求和 / 计数、分组、过滤、日期范围。 */
    suspend fun aggregate(query: KbAggregateQuery): KbAggregateResult = withContext(Dispatchers.IO) {
        val template = findTag(query.tag) ?: return@withContext KbAggregateResult(0.0, 0, emptyList(), query.sumField != null)
        val list = dao.entriesByTag(template.id).map { it.toEntry() }
        aggregateEntries(template, list, query)
    }

    fun aggregateEntries(template: TagTemplate, entries: List<KbEntry>, query: KbAggregateQuery): KbAggregateResult =
        aggregateOf(template, entries, query)

    private fun normalizeFilterValue(value: String): String = when (value.trim().lowercase()) {
        "true", "1", "yes", "y", "是" -> "true"
        "false", "0", "no", "n", "否" -> "false"
        else -> value.trim().lowercase()
    }

    /** 按标签模板自动算概览：有数值字段 → 本月合计 + 条数 + 首个枚举字段的占比；没有数值字段返回 null。 */
    fun overview(template: TagTemplate, entries: List<KbEntry>, now: Long = System.currentTimeMillis()): TagOverview? =
        overviewOf(template, entries, now)

    private fun <T> Sequence<T>.compactMapFirstNotNull(transform: (T) -> Long?): Long? {
        for (element in this) transform(element)?.let { return it }
        return null
    }

    companion object {
        /** 通用聚合（纯函数版，不依赖 DAO）：数值字段求和 / 计数、分组、过滤、日期范围。 */
        fun aggregateOf(template: TagTemplate, entries: List<KbEntry>, query: KbAggregateQuery): KbAggregateResult {
            val sumField = query.sumField?.takeIf { it.isNotBlank() }
            val groupBy = query.groupBy?.takeIf { it.isNotBlank() }
            val filterField = query.filterField?.takeIf { it.isNotBlank() }
            val filterValue = normalizeFilter(query.filterValue.orEmpty())
            var total = 0.0
            var count = 0
            val buckets = LinkedHashMap<String, Double>()
            val dateKeys = listOfNotNull(query.dateField?.takeIf { it.isNotBlank() }, "time", "date", "occurredAt")
            for (entry in entries) {
                val item = entry.fields
                if (filterField != null && normalizeFilter(item[filterField].orEmpty()) != filterValue) continue
                var itemTime: Long? = null
                for (key in dateKeys) {
                    val parsed = TagFormat.parseDateMillis(item[key])
                    if (parsed != null) {
                        itemTime = parsed
                        break
                    }
                }
                val time = itemTime ?: entry.createdAt
                if (query.fromMillis != null && time < query.fromMillis) continue
                if (query.toMillis != null && time >= query.toMillis) continue
                val value = if (sumField == null) 1.0 else TagFormat.parseNumber(item[sumField]) ?: continue
                total += value
                count += 1
                val group = if (groupBy != null) item[groupBy].orEmpty().ifBlank { "未分类" } else "合计"
                buckets[group] = (buckets[group] ?: 0.0) + value
            }
            val groups = buckets.entries.sortedByDescending { it.value }.take(query.top.coerceIn(1, 100)).map { it.key to it.value }
            return KbAggregateResult(total = total, count = count, groups = groups, sumUsed = sumField != null)
        }

        private fun normalizeFilter(value: String): String = when (value.trim().lowercase()) {
            "true", "1", "yes", "y", "是" -> "true"
            "false", "0", "no", "n", "否" -> "false"
            else -> value.trim().lowercase()
        }

        /** 纯函数版概览（不依赖 DAO，UI / 单测可直接调用）。 */
        fun overviewOf(template: TagTemplate, entries: List<KbEntry>, now: Long = System.currentTimeMillis()): TagOverview? {
            val numberField = template.fields.firstOrNull { it.type == TagField.TYPE_NUMBER && it.key == "amount" }
                ?: template.fields.firstOrNull { it.type == TagField.TYPE_NUMBER }
                ?: return null
            val dateField = template.fields.firstOrNull { it.type == TagField.TYPE_DATETIME }
            val enumField = template.fields.firstOrNull { it.type == TagField.TYPE_ENUM }
            val (monthStart, monthEnd) = TagFormat.monthRange(now)
            val rows = entries.mapNotNull { entry ->
                val time = dateField?.let { entry.fields[it.key] }?.let { TagFormat.parseDateMillis(it) } ?: entry.createdAt
                if (time < monthStart || time >= monthEnd) return@mapNotNull null
                val value = TagFormat.parseNumber(entry.fields[numberField.key]) ?: return@mapNotNull null
                entry to value
            }
            if (rows.isEmpty()) return null
            val total = rows.sumOf { it.second }
            val groups = if (enumField != null) {
                rows.groupBy { it.first.fields[enumField.key].orEmpty().ifBlank { "未分类" } }
                    .mapValues { (_, list) -> list.sumOf { second -> second.second } }
                    .entries.sortedByDescending { it.value }
                    .map { it.key to it.value }
            } else {
                emptyList()
            }
            val isLedger = template.id == BuiltinTags.LEDGER_ID
            return TagOverview(
                tagId = template.id,
                tagName = template.name,
                title = if (isLedger) "本月支出" else "本月${template.name}",
                value = TagFormat.formatNumberWithUnit(total, numberField.unit),
                detail = "${rows.size} ${if (isLedger) "笔" else "条"}",
                shares = if (total > 0) groups.map { it.first to it.second / total } else emptyList(),
            )
        }
    }
}

/** 进程内单例：聊天工具、记忆库后台分析与 UI 共用同一个标签仓库（共用 revision）。 */
object KnowledgeVault {
    @Volatile
    private var instance: TagKnowledgeStore? = null

    fun get(context: Context): TagKnowledgeStore =
        instance ?: synchronized(this) {
            instance ?: TagKnowledgeStore(
                VaporDatabase.create(context.applicationContext).knowledgeDao(),
                PrefsTombstones(context.applicationContext),
            ).also { instance = it }
        }
}

// ---- Room 实体 ↔ 领域模型 ----

private val tagJson = Json { ignoreUnknownKeys = true; isLenient = true }

internal fun TagTemplate.toEntity(now: Long, createdAt: Long = this.createdAt.takeIf { it > 0 } ?: now): KbTagEntity =
    KbTagEntity(
        id = id,
        name = name,
        description = description,
        fieldsJson = fieldsToJson(fields),
        autoAnalyze = autoAnalyze,
        builtin = builtin,
        createdAt = createdAt,
        updatedAt = now,
        templateVersion = templateVersion,
    )

internal fun KbTagEntity.toTemplate(): TagTemplate = TagTemplate(
    id = id,
    name = name,
    description = description,
    fields = fieldsFromJson(fieldsJson),
    autoAnalyze = autoAnalyze,
    builtin = builtin,
    createdAt = createdAt,
    updatedAt = updatedAt,
    templateVersion = templateVersion,
)

internal fun KbEntry.toEntity(): KbEntryEntity = KbEntryEntity(
    id = id,
    tagId = tagId,
    fieldsJson = fieldsToJson(fields),
    noteId = noteId,
    noteTitle = noteTitle,
    rawText = rawText,
    auto = auto,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun KbEntryEntity.toEntry(): KbEntry = KbEntry(
    id = id,
    tagId = tagId,
    fields = fieldsFromJsonString(fieldsJson),
    noteId = noteId,
    noteTitle = noteTitle,
    rawText = rawText,
    auto = auto,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun fieldsToJson(fields: List<TagField>): String = buildJsonArray {
    fields.forEach { f ->
        add(buildJsonObject {
            put("key", f.key)
            put("label", f.label)
            put("type", f.type)
            if (f.unit.isNotBlank()) put("unit", f.unit)
            if (f.options.isNotEmpty()) put("options", buildJsonArray { f.options.forEach { add(JsonPrimitive(it)) } })
            if (f.required) put("required", true)
            if (f.hint.isNotBlank()) put("hint", f.hint)
        })
    }
}.toString()

internal fun fieldsFromJson(raw: String?): List<TagField> {
    val array = runCatching { tagJson.parseToJsonElement(raw.orEmpty()) as? JsonArray }.getOrNull() ?: return emptyList()
    return array.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val label = obj.string("label")?.trim().orEmpty()
        if (label.isEmpty()) return@mapNotNull null
        val key = obj.string("key")?.trim().orEmpty().ifEmpty { label }
        TagField(
            key = key,
            label = label,
            type = TagField.normalizeType(obj.string("type")),
            unit = obj.string("unit").orEmpty(),
            options = (obj["options"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                ?.filter { it.isNotEmpty() }.orEmpty(),
            required = obj["required"]?.let { it is JsonPrimitive && it.contentOrNull == "true" } ?: false,
            hint = obj.string("hint").orEmpty(),
        )
    }
}

internal fun fieldsToJson(fields: Map<String, String>): String = buildJsonObject {
    fields.forEach { (k, v) -> put(k, v) }
}.toString()

internal fun fieldsArrayToJson(items: List<Map<String, String>>): String = buildJsonArray {
    items.forEach { item ->
        add(buildJsonObject { item.forEach { (k, v) -> put(k, v) } })
    }
}.toString()

internal fun fieldsFromJsonString(raw: String?): Map<String, String> {
    val obj = runCatching { tagJson.parseToJsonElement(raw.orEmpty()) as? JsonObject }.getOrNull() ?: return emptyMap()
    val out = LinkedHashMap<String, String>()
    obj.forEach { (key, value) ->
        val text = (value as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (text.isNotEmpty()) out[key] = text
    }
    return out
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** 把 JSON 对象/数组字符串读成 Map（给工具的 fields 参数做宽松解析用）。 */
internal fun parseJsonFieldsObject(raw: String?): Map<String, String> = fieldsFromJsonString(raw)

/** 把模型输出/工具参数里的 JSON 数组读成多个字段 Map。 */
internal fun parseJsonFieldsArray(raw: String?): List<Map<String, String>> {
    val array = runCatching { tagJson.parseToJsonElement(raw.orEmpty()) as? JsonArray }.getOrNull() ?: return emptyList()
    return array.mapNotNull { element ->
        (element as? JsonObject)?.let { obj ->
            val out = LinkedHashMap<String, String>()
            obj.forEach { (key, value) ->
                val text = when (value) {
                    is JsonPrimitive -> value.contentOrNull
                    else -> value.toString()
                }?.trim().orEmpty()
                if (text.isNotEmpty()) out[key] = text
            }
            out.takeIf { it.isNotEmpty() }
        }
    }
}

/** 把 JsonObject 的各个字段宽松转成字符串 Map（嵌套对象/数组用 json 文本）。 */
internal fun JsonObject.toStringFieldMap(): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    forEach { (key, value) ->
        val text = when (value) {
            is JsonPrimitive -> if (value.contentOrNull == "null") null else value.contentOrNull
            else -> value.toString()
        }?.trim().orEmpty()
        if (text.isNotEmpty()) out[key] = text
    }
    return out
}

private fun JsonObject.optString(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** 从 JsonObject 解析 TagField 列表（kb_tag_create 的 fields 参数）。 */
internal fun parseTagFieldsArgument(element: Any?): List<TagField> {
    val obj = element as? JsonObject ?: return emptyList()
    val array = obj["fields"] as? JsonArray ?: return emptyList()
    return array.mapNotNull { item ->
        val fieldObj = item as? JsonObject ?: run {
            val label = (item as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            return@mapNotNull if (label.isEmpty()) null else TagField(key = label, label = label)
        }
        val label = fieldObj.optString("label")?.trim().orEmpty().ifEmpty { fieldObj.optString("key")?.trim().orEmpty() }
        if (label.isEmpty()) return@mapNotNull null
        val options = (fieldObj["options"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.filter { it.isNotEmpty() }.orEmpty()
        val required = when (val r = fieldObj["required"]) {
            is JsonPrimitive -> r.contentOrNull == "true"
            else -> false
        }
        TagField(
            key = fieldObj.optString("key")?.trim().orEmpty(),
            label = label,
            type = TagField.normalizeType(fieldObj.optString("type")),
            unit = fieldObj.optString("unit").orEmpty().trim(),
            options = options,
            required = required,
            hint = fieldObj.optString("hint").orEmpty().trim(),
        )
    }
}