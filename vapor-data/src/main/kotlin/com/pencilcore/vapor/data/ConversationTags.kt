// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

/**
 * 会话标签的规范化与编解码。
 *
 * 标签以英文逗号分隔保存在 `conversation.tags` 列里；单个标签不允许包含逗号 / 换行等分隔符，
 * 统一转成空格，保证 [parse] 与 [encode] 可逆。标签列表按首次出现顺序去重。
 */
object ConversationTags {
    /** 系统小帮手（默认助理唤起界面）创建的会话自动打上的来源标签。 */
    const val SYSTEM_HELPER = "小帮手"

    /** 计划任务到点执行时新建的会话自动打上的来源标签。 */
    const val PLANNED_TASK = "计划任务"

    /** 标签最大长度（字符）。 */
    const val MAX_NAME_LENGTH = 24

    /** 单个会话最多挂的标签数。 */
    const val MAX_PER_CONVERSATION = 24

    private const val SEPARATOR = ","
    private val INVALID_CHARS = Regex("[,#＃\\u3001，;；\\r\\n\\t]+")
    private val WHITESPACE = Regex("\\s+")

    /** 规范化单个标签名：去掉首尾空白与开头的 #，分隔符折成空格；空串返回 null。 */
    fun normalizeName(raw: String): String? {
        val cleaned = raw.trim()
            .trimStart('#', '＃')
            .replace(INVALID_CHARS, " ")
            .replace(WHITESPACE, " ")
            .trim()
        if (cleaned.isEmpty()) return null
        return cleaned.take(MAX_NAME_LENGTH).trim().ifEmpty { null }
    }

    /** 规范化一组标签：逐个清洗、保序去重，并限制数量。 */
    fun normalize(tags: Iterable<String>): List<String> {
        val result = LinkedHashSet<String>()
        for (tag in tags) {
            val name = normalizeName(tag) ?: continue
            result += name
            if (result.size >= MAX_PER_CONVERSATION) break
        }
        return result.toList()
    }

    /** 解析数据库里的逗号分隔字符串。 */
    fun parse(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return normalize(raw.split(SEPARATOR))
    }

    /** 编码为数据库存储字符串；空列表返回 null。 */
    fun encode(tags: Iterable<String>): String? =
        normalize(tags).takeIf { it.isNotEmpty() }?.joinToString(SEPARATOR)
}