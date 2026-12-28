// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/**
 * 日本語界面词典：中文原文 → 日本語译文。
 * 键与英文词典一致（同一份中文原文），匹配逻辑复用 [VaporStringTable]；
 * 查不到时由 [VaporI18n] 回退英文，再回退中文原文。
 */
internal object VaporStringsJa {

    val exact: Map<String, String> by lazy {
        HashMap<String, String>(4096).apply {
            putAll(vJaExact1())
            putAll(vJaExact2())
            putAll(vJaExact3())
            putAll(vJaExact4())
            putAll(vJaExact5())
            putAll(vJaExact6())
            putAll(vJaExact7())
            putAll(vJaExact8())
            putAll(vJaExact9())
            putAll(vJaExact10())
            putAll(vJaExact11())
            putAll(vJaExact12())
            putAll(vJaExact13())
            putAll(vJaExact14())
            putAll(vJaExact15())
            putAll(vJaExact16())
            putAll(vJaExact18())
            putAll(vJaExact19())
            putAll(vJaExact20())
            putAll(vJaExact21())
            putAll(vJaExact22())
            putAll(vJaExact23())
            putAll(vJaExact24())
            putAll(vJaExact25())
            putAll(vJaExact26())
            putAll(vJaExact27())
            putAll(vJaExact28())
            putAll(vJaExact29())
        }
    }

    val patterns: List<Pair<String, String>> by lazy {
        buildList {
            addAll(vJaPattern1())
            addAll(vJaPattern2())
            addAll(vJaPattern3())
            addAll(vJaPattern4())
            addAll(vJaPattern16())
            addAll(vJaPattern18())
            addAll(vJaPattern19())
            addAll(vJaPattern20())
            addAll(vJaPattern21())
            addAll(vJaPattern22())
            addAll(vJaPattern23())
            addAll(vJaPattern25())
            addAll(vJaPattern26())
            addAll(vJaPattern27())
            addAll(vJaPattern28())
            addAll(vJaPattern29())
        }
    }

    private val table = VaporStringTable({ exact }, { patterns })

    fun resetCompiled() {
        table.resetCompiled()
    }

    /** 日本語查词：精确匹配 → 模板匹配 → 未命中返回 null。 */
    fun translate(text: String): String? = table.translate(text)
}
