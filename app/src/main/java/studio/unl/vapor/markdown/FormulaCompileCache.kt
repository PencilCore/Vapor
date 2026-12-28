// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import io.ratex.DisplayList

/**
 * 公式编译结果缓存：HashMap + 顺序队列做 FIFO 淘汰，成功与失败结果都会记住。
 * 流式输出时同一公式会在每次刷新中重复出现，命中缓存后不再进入原生编译。
 */
internal class FormulaCompileCache(
    private val source: FormulaLayoutSource = RatexLayoutSource,
    private val limit: Int = 256,
) {
    private data class Slot(val body: String, val display: Boolean)

    private val guard = Any()
    private val slots = HashMap<Slot, DisplayList?>()
    private val order = ArrayDeque<Slot>()

    fun compile(latex: String, display: Boolean): DisplayList? {
        val key = Slot(latex.trim(), display)
        if (key.body.isEmpty()) return null
        if (key.body.length > MAX_CACHED_CHARS) return source.compile(key.body, display)

        synchronized(guard) {
            if (slots.containsKey(key)) return slots[key]
        }
        val compiled = source.compile(key.body, display)
        synchronized(guard) {
            if (!slots.containsKey(key)) {
                if (order.size >= limit) slots.remove(order.removeFirst())
                order.addLast(key)
            }
            slots[key] = compiled
        }
        return compiled
    }

    private companion object {
        const val MAX_CACHED_CHARS = 4096
    }
}

internal val formulaCompileCache = FormulaCompileCache()