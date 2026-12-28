// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/**
 * 繁體中文界面词典：中文原文 → 繁體中文译文。
 * 键与英文词典一致（同一份中文原文），匹配逻辑复用 [VaporStringTable]；
 * 查不到时由 [VaporI18n] 回退英文，再回退中文原文。
 */
internal object VaporStringsZhHant {

    val exact: Map<String, String> by lazy {
        HashMap<String, String>(4096).apply {
            putAll(vZhHantExact1())
            putAll(vZhHantExact2())
            putAll(vZhHantExact3())
            putAll(vZhHantExact4())
            putAll(vZhHantExact5())
            putAll(vZhHantExact6())
            putAll(vZhHantExact7())
            putAll(vZhHantExact8())
            putAll(vZhHantExact9())
            putAll(vZhHantExact10())
            putAll(vZhHantExact11())
            putAll(vZhHantExact12())
            putAll(vZhHantExact13())
            putAll(vZhHantExact14())
            putAll(vZhHantExact15())
            putAll(vZhHantExact16())
            putAll(vZhHantExact18())
            putAll(vZhHantExact19())
            putAll(vZhHantExact20())
            putAll(vZhHantExact21())
            putAll(vZhHantExact22())
            putAll(vZhHantExact23())
            putAll(vZhHantExact24())
            putAll(vZhHantExact25())
            putAll(vZhHantExact26())
            putAll(vZhHantExact27())
            putAll(vZhHantExact28())
            putAll(vZhHantExact29())
        }
    }

    val patterns: List<Pair<String, String>> by lazy {
        buildList {
            addAll(vZhHantPattern1())
            addAll(vZhHantPattern2())
            addAll(vZhHantPattern3())
            addAll(vZhHantPattern4())
            addAll(vZhHantPattern16())
            addAll(vZhHantPattern18())
            addAll(vZhHantPattern19())
            addAll(vZhHantPattern20())
            addAll(vZhHantPattern21())
            addAll(vZhHantPattern22())
            addAll(vZhHantPattern23())
            addAll(vZhHantPattern25())
            addAll(vZhHantPattern26())
            addAll(vZhHantPattern27())
            addAll(vZhHantPattern28())
            addAll(vZhHantPattern29())
        }
    }

    private val table = VaporStringTable({ exact }, { patterns })

    fun resetCompiled() {
        table.resetCompiled()
    }

    /** 繁體中文查词：精确匹配 → 模板匹配 → 未命中返回 null。 */
    fun translate(text: String): String? = table.translate(text)
}
