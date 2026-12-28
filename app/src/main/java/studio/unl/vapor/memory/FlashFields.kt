// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import studio.unl.vapor.knowledge.TagField
import studio.unl.vapor.knowledge.TagFormat
import studio.unl.vapor.knowledge.TagTemplate

/**
 * 闪记结构化字段的手动填写 / 编辑逻辑（纯函数，不依赖 Android，便于单测）。
 *
 * 字段顺序始终跟随所属标签模板（[TagTemplate.fields]），值按字段类型归一化；
 * 模板之外的旧字段（模板后来改过）原样保留，避免丢数据。
 */

private val flashDefaultTimeKeys = setOf(
    "time", "date", "occurredat", "occurred_at", "at", "startat", "start_at", "createdat", "created_at",
)

/** 模板里代表「发生时间」的日期时间字段（为空时用手动填写时这条闪记的时间补上）。 */
internal fun flashDefaultTimeField(template: TagTemplate): TagField? =
    template.fields.firstOrNull { it.type == TagField.TYPE_DATETIME && it.key.lowercase() in flashDefaultTimeKeys }

/** 给一条字段草稿补上默认时间（只在该字段为空时），返回新的字段表。 */
internal fun withFlashDefaultTime(
    template: TagTemplate,
    item: Map<String, String>,
    createdAt: Long,
): Map<String, String> {
    val field = flashDefaultTimeField(template) ?: return item
    if (!item[field.key].isNullOrBlank()) return item
    return item + (field.key to TagFormat.formatTime(createdAt, "yyyy-MM-dd HH:mm"))
}

/** 单个字段值的归一化：数字、日期时间、布尔按模板类型规整，文本去首尾空白并限长；空值返回空串。 */
internal fun normalizeFlashFieldValue(field: TagField, raw: String?): String {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return ""
    return when (field.type) {
        TagField.TYPE_NUMBER -> TagFormat.normalizeNumber(text)
        TagField.TYPE_DATETIME -> TagFormat.normalizeDatetime(text)
        TagField.TYPE_BOOL -> TagFormat.normalizeFlag(text)
        else -> text.take(120)
    }
}

/**
 * 把编辑页的草稿整理成可落库的结构化条目：
 * - 按模板字段顺序收拢并归一化，空值丢弃；
 * - 模板外的旧字段保留在原条目里，避免丢数据；
 * - 整条都为空的条目丢弃。
 */
internal fun normalizeFlashFieldItems(
    template: TagTemplate?,
    items: List<Map<String, String>>,
): List<Map<String, String>> {
    val out = ArrayList<Map<String, String>>()
    for (raw in items) {
        val clean = LinkedHashMap<String, String>()
        if (template != null) {
            for (field in template.fields) {
                val value = normalizeFlashFieldValue(field, raw[field.key])
                if (value.isNotEmpty()) clean[field.key] = value
            }
            for ((key, rawValue) in raw) {
                if (template.field(key) != null) continue
                val value = rawValue.trim().take(120)
                if (value.isNotEmpty() && key !in clean) clean[key] = value
            }
        } else {
            for ((key, rawValue) in raw) {
                if (key.isBlank()) continue
                val value = rawValue.trim().take(120)
                if (value.isNotEmpty()) clean[key] = value
            }
        }
        if (clean.isNotEmpty()) out += clean
    }
    return out
}

/**
 * 手动保存前的校验：至少填一项、每条记录不能缺必填字段、数字字段必须是数字。
 * 返回给用户看的错误文案；null 表示通过。
 */
internal fun validateFlashFieldItems(template: TagTemplate?, items: List<Map<String, String>>): String? {
    val normalized = normalizeFlashFieldItems(template, items)
    if (normalized.isEmpty()) {
        return if (template == null) "请先选择记录类型并填写字段" else "请至少填写一个字段"
    }
    if (template == null) return null
    normalized.forEachIndexed { index, item ->
        val missing = template.fields.filter { it.required && item[it.key].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            val labels = missing.joinToString("、") { it.label }
            return if (normalized.size > 1) {
                "第 ${index + 1} 条缺少必填字段：$labels"
            } else {
                "缺少必填字段：$labels"
            }
        }
        for (field in template.fields) {
            if (field.type != TagField.TYPE_NUMBER) continue
            val value = item[field.key] ?: continue
            if (TagFormat.parseNumber(value) == null) {
                return if (normalized.size > 1) {
                    "第 ${index + 1} 条「${field.label}」请填写数字"
                } else {
                    "「${field.label}」请填写数字"
                }
            }
        }
    }
    return null
}