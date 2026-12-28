// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/**
 * 通用译文表：给任意目标语言复用同一套匹配逻辑。
 *
 * - [exactProvider]：中文原文 → 译文（整段精确匹配，适合固定文案）；
 * - [patternsProvider]：带变量的模板（键里的 `{}` 是占位符，按出现顺序捕获；值里用 `{}` 顺序回填，
 *   或用 `{0}` `{1}` 指定第几个占位符，例如 "{} of {}" 这类需要调序的句子）。
 *
 * 查不到的文案返回 null，由 [VaporI18n] 决定回退（英文 → 原文）。
 */
internal class VaporStringTable(
    private val exactProvider: () -> Map<String, String>,
    private val patternsProvider: () -> List<Pair<String, String>>,
) {
    private class Rule(val regex: Regex, val value: String, val literalLength: Int)

    private val exact: Map<String, String> by lazy(exactProvider)

    @Volatile
    private var byFirstChar: Map<Char, List<Rule>>? = null

    @Volatile
    private var wildcardRules: List<Rule>? = null

    @Volatile
    private var compiled: Boolean = false

    fun resetCompiled() {
        compiled = false
        byFirstChar = null
        wildcardRules = null
    }

    private fun ensureCompiled(): Pair<Map<Char, List<Rule>>, List<Rule>> {
        if (!compiled) {
            synchronized(this) {
                if (!compiled) {
                    val buckets = HashMap<Char, MutableList<Rule>>()
                    val wild = ArrayList<Rule>()
                    for ((key, value) in patternsProvider()) {
                        val parts = key.split("{}")
                        if (parts.size < 2) continue
                        val regex = Regex(
                            "^" + parts.joinToString("(.+?)") { Regex.escape(it) } + "$",
                            RegexOption.DOT_MATCHES_ALL,
                        )
                        val rule = Rule(regex, value, parts[0].length)
                        val first = parts[0].firstOrNull()
                        if (first != null) {
                            buckets.getOrPut(first) { ArrayList() }.add(rule)
                        } else {
                            wild.add(rule)
                        }
                    }
                    // 起始字面量更长的模板优先匹配，避免短模板抢先吃掉长句。
                    val sortedBuckets = buckets.mapValues { (_, list) -> list.sortedByDescending { it.literalLength } }
                    wild.sortByDescending { it.literalLength }
                    byFirstChar = sortedBuckets
                    wildcardRules = wild
                    compiled = true
                }
            }
        }
        return (byFirstChar ?: emptyMap()) to (wildcardRules ?: emptyList())
    }

    /** 按位置回填占位符：值里出现 `{n}` 时按序号取，否则按 `{}` 出现顺序依次回填。 */
    private fun render(value: String, groups: List<String>): String {
        if (value.contains('{')) {
            val positional = Regex("\\{(\\d+)\\}")
            if (positional.containsMatchIn(value)) {
                return positional.replace(value) { m ->
                    groups.getOrElse(m.groupValues[1].toIntOrNull() ?: 0) { "" }
                }
            }
            var index = 0
            return Regex("\\{\\}").replace(value) { groups.getOrElse(index++) { "" } }
        }
        return value
    }

    /** 查词：精确匹配 → 模板匹配 → 未命中返回 null。非中文文本直接跳过。 */
    fun translate(text: String): String? {
        if (text.isEmpty() || !containsCjk(text)) return null
        exact[text]?.let { return it }
        val (table, wild) = ensureCompiled()
        val first = text[0]
        table[first]?.let { rules ->
            for (rule in rules) {
                val m = rule.regex.matchEntire(text) ?: continue
                return render(rule.value, m.groupValues.drop(1))
            }
        }
        for (rule in wild) {
            val m = rule.regex.matchEntire(text) ?: continue
            return render(rule.value, m.groupValues.drop(1))
        }
        return null
    }

    companion object {
        fun containsCjk(text: String): Boolean {
            for (ch in text) {
                if (ch.code in 0x4E00..0x9FFF) return true
            }
            return false
        }
    }
}