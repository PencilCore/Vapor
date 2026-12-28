// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import com.pencilcore.vapor.data.FlashRecord
import studio.unl.vapor.knowledge.parseJsonFieldsArray
import studio.unl.vapor.knowledge.parseJsonFieldsObject

/**
 * 记忆 / 闪记相关的纯文本工具（不依赖 Android，便于单测）。
 */

/**
 * 把无障碍服务的窗口节点 dump 压成干净的纯文本。
 *
 * 节点行的形状是 `缩进「文字」#id[标记]<控件类型>提示「hint」(中心x,中心y)[l,t,r,b]`：
 * 除行首的 `「文字」` 外，`#id` / `[标记]` / `<类型>` / `提示「…」` / 坐标 / `[l,t,r,b]` 边界都可省略
 * （旧版还有 `(l,t,r,b)`、` 中心(cx,cy)` 的写法）。这里不绑定坐标和标记的具体格式，
 * 只要行首是 `「文字」` 就取引号里的文字，避免界面树格式一改（如给可点击节点补上 `[l,t,r,b]`）整类节点被丢掉；
 * 没有可见文字、只有占位提示的输入框行（`#id[输]提示「搜索」…`）取提示文字。
 * 窗口头（`窗口 #… type=…`）、屏幕几何头等不以行首引号开头的行自然跳过；
 * 相邻重复行（嵌套节点常重复同一段文字）只保留一条。
 */
internal fun cleanAccessibilityDump(dump: String): String {
    if (dump.isBlank()) return ""
    val labelPattern = Regex("""^「(.+?)」""")
    val hintPattern = Regex("""提示「(.+?)」""")
    val out = ArrayList<String>()
    fun add(value: String) {
        val label = value.trim()
        if (label.isEmpty() || label == "（无文字）") return
        if (out.lastOrNull() == label) return
        out += label
    }
    for (raw in dump.lineSequence()) {
        val line = raw.trim()
        val label = labelPattern.find(line)?.groupValues?.get(1)
        if (label != null) {
            add(label)
            // 带输入内容的输入框：占位提示也一并保留（如「张三」+ 提示「姓名」），避免丢掉字段语义。
            hintPattern.find(line)?.groupValues?.get(1)?.takeIf { it.trim() != label.trim() }?.let { add(it) }
            continue
        }
        // 没有可见文字、只有占位提示的行（通常是空输入框）：用提示文字作为这一项的内容。
        if (line.startsWith("#") || line.startsWith("[")) {
            hintPattern.find(line)?.groupValues?.get(1)?.let { add(it) }
        }
    }
    return out.joinToString("\n")
}

/** 给一条闪记起标题：优先窗口标题（像样的），否则取正文第一行，再不行用应用名 / 时间兜底。 */
internal fun deriveMemoryTitle(
    cleanText: String,
    windowTitle: String,
    appLabel: String?,
    packageName: String?,
): String {
    val title = windowTitle.trim()
    val usableTitle = title.isNotEmpty() &&
        title.length <= 24 &&
        !title.contains("/") &&
        title != packageName &&
        !title.equals(appLabel, ignoreCase = true) &&
        !title.startsWith("com.")
    val firstLine = cleanText.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.length >= 2 && it != appLabel && it.length <= 40 }
    val chosen = when {
        usableTitle -> title
        firstLine != null -> firstLine
        !appLabel.isNullOrBlank() -> "${appLabel}闪记"
        else -> "闪记"
    }
    return chosen.take(28)
}

/** 记忆列表里的摘要：把换行压成空格后截断。 */
internal fun memorySnippet(text: String, maxChars: Int = 70): String {
    val flat = text.replace(Regex("""\s+"""), " ").trim()
    return if (flat.length <= maxChars) flat else flat.take(maxChars).trimEnd() + "…"
}

/**
 * 一条闪记分析出的结构化记录列表：优先 aiItems（多条数组），其次 aiFields（单条对象）。
 * 字段 key 由所属标签模板定义，值的展示用 [studio.unl.vapor.knowledge.TagFormat.fieldValue]。
 */
internal fun memoryStructuredItems(record: FlashRecord): List<Map<String, String>> =
    structuredItems(record.aiItems, record.aiFields)

private fun structuredItems(aiItems: String?, aiFields: String?): List<Map<String, String>> {
    val items = parseJsonFieldsArray(aiItems)
    if (items.isNotEmpty()) return items
    val single = parseJsonFieldsObject(aiFields)
    return if (single.isEmpty()) emptyList() else listOf(single)
}