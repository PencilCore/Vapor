// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/**
 * 한국어界面词典：中文原文 → 한국어译文。
 * 键与英文词典一致（同一份中文原文），匹配逻辑复用 [VaporStringTable]；
 * 查不到时由 [VaporI18n] 回退英文，再回退中文原文。
 */
internal object VaporStringsKo {

    val exact: Map<String, String> by lazy {
        HashMap<String, String>(4096).apply {
            putAll(vKoExact1())
            putAll(vKoExact2())
            putAll(vKoExact3())
            putAll(vKoExact4())
            putAll(vKoExact5())
            putAll(vKoExact6())
            putAll(vKoExact7())
            putAll(vKoExact8())
            putAll(vKoExact9())
            putAll(vKoExact10())
            putAll(vKoExact11())
            putAll(vKoExact12())
            putAll(vKoExact13())
            putAll(vKoExact14())
            putAll(vKoExact15())
            putAll(vKoExact16())
            putAll(vKoExact18())
            putAll(vKoExact19())
            putAll(vKoExact20())
            putAll(vKoExact21())
            putAll(vKoExact22())
            putAll(vKoExact23())
            putAll(vKoExact24())
            putAll(vKoExact25())
            putAll(vKoExact26())
            putAll(vKoExact27())
            putAll(vKoExact28())
            putAll(vKoExact29())
        }
    }

    val patterns: List<Pair<String, String>> by lazy {
        buildList {
            addAll(vKoPattern1())
            addAll(vKoPattern2())
            addAll(vKoPattern3())
            addAll(vKoPattern4())
            addAll(vKoPattern16())
            addAll(vKoPattern18())
            addAll(vKoPattern19())
            addAll(vKoPattern20())
            addAll(vKoPattern21())
            addAll(vKoPattern22())
            addAll(vKoPattern23())
            addAll(vKoPattern25())
            addAll(vKoPattern26())
            addAll(vKoPattern27())
            addAll(vKoPattern28())
            addAll(vKoPattern29())
        }
    }

    private val table = VaporStringTable({ exact }, { patterns })

    fun resetCompiled() {
        table.resetCompiled()
    }

    /** 한국어查词：精确匹配 → 模板匹配 → 未命中返回 null。 */
    fun translate(text: String): String? = table.translate(text)
}
