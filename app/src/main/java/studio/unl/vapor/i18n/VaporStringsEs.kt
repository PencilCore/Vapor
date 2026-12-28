// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/**
 * Español界面词典：中文原文 → Español译文。
 * 键与英文词典一致（同一份中文原文），匹配逻辑复用 [VaporStringTable]；
 * 查不到时由 [VaporI18n] 回退英文，再回退中文原文。
 */
internal object VaporStringsEs {

    val exact: Map<String, String> by lazy {
        HashMap<String, String>(4096).apply {
            putAll(vEsExact1())
            putAll(vEsExact2())
            putAll(vEsExact3())
            putAll(vEsExact4())
            putAll(vEsExact5())
            putAll(vEsExact6())
            putAll(vEsExact7())
            putAll(vEsExact8())
            putAll(vEsExact9())
            putAll(vEsExact10())
            putAll(vEsExact11())
            putAll(vEsExact12())
            putAll(vEsExact13())
            putAll(vEsExact14())
            putAll(vEsExact15())
            putAll(vEsExact16())
            putAll(vEsExact18())
            putAll(vEsExact19())
            putAll(vEsExact20())
            putAll(vEsExact21())
            putAll(vEsExact22())
            putAll(vEsExact23())
            putAll(vEsExact24())
            putAll(vEsExact25())
            putAll(vEsExact26())
            putAll(vEsExact27())
            putAll(vEsExact28())
            putAll(vEsExact29())
        }
    }

    val patterns: List<Pair<String, String>> by lazy {
        buildList {
            addAll(vEsPattern1())
            addAll(vEsPattern2())
            addAll(vEsPattern3())
            addAll(vEsPattern4())
            addAll(vEsPattern16())
            addAll(vEsPattern18())
            addAll(vEsPattern19())
            addAll(vEsPattern20())
            addAll(vEsPattern21())
            addAll(vEsPattern22())
            addAll(vEsPattern23())
            addAll(vEsPattern25())
            addAll(vEsPattern26())
            addAll(vEsPattern27())
            addAll(vEsPattern28())
            addAll(vEsPattern29())
        }
    }

    private val table = VaporStringTable({ exact }, { patterns })

    fun resetCompiled() {
        table.resetCompiled()
    }

    /** Español查词：精确匹配 → 模板匹配 → 未命中返回 null。 */
    fun translate(text: String): String? = table.translate(text)
}
