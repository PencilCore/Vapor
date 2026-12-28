// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.bridge

/** 元素引用校验结果。 */
enum class RefStatus { VALID, NO_OBSERVATION, STALE_DOCUMENT, NOT_FOUND }

data class RefCheck(val status: RefStatus, val message: String = "")

/** 一次页面观察里的一个可交互元素：稳定编号 + 签名（标签 / 文字 / 提示）。 */
data class ObservedElement(val ref: Int, val signature: String)

/** 一次页面观察（对应一个页面代次 generation）。 */
data class PageObservation(
    val id: Long,
    val pageId: Long,
    val generation: Int,
    val url: String,
    val title: String,
    val elements: Map<Int, String>,
)

/** 全量或增量观察结果：added / removed / changed 是相对上一次同页同代观察的差异。 */
data class ObservationDelta(
    val observation: PageObservation,
    val added: List<Int>,
    val removed: List<Int>,
    val changed: List<Int>,
    val isDelta: Boolean,
)

/**
 * 页面观察存储（参考常见的 snapshot / delta 观察模型）：
 * - 每个页面一份「最近一次观察」，元素编号稳定，跨快照复用；
 * - 同一页面、同一代次（文档未重新加载）再次观察时可只返回变化；
 * - 导航 / 重载 / 重建会让 generation 递增，旧观察与旧元素引用自动失效；
 * - 点击等引用动作前必须通过 [checkRef] 校验引用属于当前文档的最近观察。
 */
class PageObservationStore {
    private var nextId = 1L
    private var last: PageObservation? = null

    val current: PageObservation? get() = last

    fun invalidate() {
        last = null
    }

    /**
     * 记录一次观察。同一页面、同一代次且未强制全量时返回相对上次的增量。
     */
    fun record(
        pageId: Long,
        generation: Int,
        url: String,
        title: String,
        elements: List<ObservedElement>,
        forceFull: Boolean = false,
    ): ObservationDelta {
        val map = LinkedHashMap<Int, String>()
        for (element in elements) map[element.ref] = element.signature
        val prev = last
        val canDiff = !forceFull && prev != null && prev.pageId == pageId && prev.generation == generation
        val observation = PageObservation(nextId++, pageId, generation, url, title, map)
        last = observation
        if (!canDiff || prev == null) {
            return ObservationDelta(observation, map.keys.toList(), emptyList(), emptyList(), isDelta = false)
        }
        val prevElements = prev.elements
        val added = map.keys.filter { it !in prevElements }
        val removed = prevElements.keys.filter { it !in map }
        val changed = map.keys.filter { it in prevElements && prevElements[it] != map[it] }
        return ObservationDelta(observation, added, removed, changed, isDelta = true)
    }

    /**
     * 校验元素编号是否属于该页面当前文档的最近一次观察。
     * [currentUrl] 为当前标签地址（可选）：SPA 路由变了但代次还没来得及递增时，观察 URL 与当前地址不一致同样判过期。
     */
    fun checkRef(pageId: Long, generation: Int, ref: Int, currentUrl: String? = null): RefCheck {
        val observation = last
            ?: return RefCheck(RefStatus.NO_OBSERVATION, "尚未观察当前页面：请先调用 browser(action=\"snapshot\") 获取元素编号。")
        if (observation.pageId != pageId || observation.generation != generation) {
            return RefCheck(
                RefStatus.STALE_DOCUMENT,
                "页面已变更或重新加载（观察 #${observation.id} 已失效）：请重新调用 browser(action=\"snapshot\") 获取最新编号。",
            )
        }
        if (!currentUrl.isNullOrBlank() && observation.url.isNotBlank() &&
            observation.url.trim().substringBefore('#') != currentUrl.trim().substringBefore('#')
        ) {
            return RefCheck(
                RefStatus.STALE_DOCUMENT,
                "页面路由已变化（观察时的地址是 ${observation.url.take(80)}）：旧编号已失效，请重新调用 browser(action=\"snapshot\") 获取最新编号。",
            )
        }
        if (ref !in observation.elements) {
            return RefCheck(
                RefStatus.NOT_FOUND,
                "编号 #$ref 不属于当前页面观察 #${observation.id}（页面元素可能已变化）：请重新调用 browser(action=\"snapshot\")。",
            )
        }
        return RefCheck(RefStatus.VALID)
    }
}