// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/**
 * 英文界面词典。
 *
 * - [exact]：中文原文 → 英文译文（整段精确匹配，适合固定文案）；
 * - [patterns]：带变量的模板（键里的 `{}` 是占位符，按出现顺序捕获；值里用 `{}` 顺序回填，
 *   或用 `{0}` `{1}` 指定第几个占位符，例如 "{} of {}" 这类需要调序的句子）。
 *
 * 词典按 chunk 拆分（每个 mapOf 不超过约 200 条），避免单个方法字节码超限。
 * 新增文案时直接把条目加到对应的 chunk 里即可；查不到的文案会原样回退中文。
 * 匹配逻辑见 [VaporStringTable]，与繁中 / 日 / 韩 / 西 / 英各语言共用。
 */
internal object VaporStringsEn {

    private val table = VaporStringTable({ exact }, { patterns })

    fun resetCompiled() {
        table.resetCompiled()
    }

    /** 英文查词：精确匹配 → 模板匹配 → 未命中返回 null。 */
    fun translate(text: String): String? = table.translate(text)

    // ---- 词典内容 ----

    val exact: Map<String, String> by lazy {
        HashMap<String, String>(2048).apply {
            putAll(exactChunk0())
            putAll(vEnExact1())
            putAll(vEnExact2())
            putAll(vEnExact3())
            putAll(vEnExact4())
            putAll(vEnExact5())
            putAll(vEnExact6())
            putAll(vEnExact7())
            putAll(vEnExact8())
            putAll(vEnExact9())
            putAll(vEnExact10())
            putAll(vEnExact11())
            putAll(vEnExact12())
            putAll(vEnExact13())
            putAll(vEnExact14())
            putAll(vEnExact16())
            putAll(vEnExact17())
            putAll(vEnExact18())
            putAll(vEnExact19())
            putAll(vEnExact20())
            putAll(vEnExact21())
            putAll(vEnExact22())
            putAll(vEnExact23())
            putAll(vEnExact24())
            putAll(vEnExact25())
            putAll(vEnExact26())
            putAll(vEnExact27())
            putAll(vEnExact28())
            putAll(vEnExact29())
        }
    }

    val patterns: List<Pair<String, String>> by lazy {
        buildList {
            addAll(patternChunk0())
            addAll(vEnPattern1())
            addAll(vEnPattern2())
            addAll(vEnPattern3())
            addAll(vEnPattern4())
            addAll(vEnPattern5())
            addAll(vEnPattern6())
            addAll(vEnPattern7())
            addAll(vEnPattern8())
            addAll(vEnPattern9())
            addAll(vEnPattern10())
            addAll(vEnPattern15())
            addAll(vEnPattern16())
            addAll(vEnPattern17())
            addAll(vEnPattern18())
            addAll(vEnPattern19())
            addAll(vEnPattern20())
            addAll(vEnPattern21())
            addAll(vEnPattern22())
            addAll(vEnPattern23())
            addAll(vEnPattern25())
            addAll(vEnPattern26())
            addAll(vEnPattern27())
            addAll(vEnPattern28())
            addAll(vEnPattern29())
        }
    }

    private fun exactChunk0(): Map<String, String> = mapOf(
        // 通用操作
        "确定" to "OK",
        "取消" to "Cancel",
        "保存" to "Save",
        "删除" to "Delete",
        "完成" to "Done",
        "返回" to "Back",
        "关闭" to "Close",
        "复制" to "Copy",
        "已复制" to "Copied",
        "重试" to "Retry",
        "知道了" to "Got it",
        "跟随系统" to "Follow system",
        "简体中文" to "简体中文",
        "语言" to "Language",
        "设置" to "Settings",
    )

    private fun patternChunk0(): List<Pair<String, String>> = listOf(
        "已选择 {} 项" to "{} selected",
    )
}