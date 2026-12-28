// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageObservationStoreTest {
    private fun el(ref: Int, label: String) = ObservedElement(ref, "a|$label|https://x/$label")

    @Test
    fun firstObservationIsFullAndSecondIsDelta() {
        val store = PageObservationStore()
        val first = store.record(1L, generation = 0, url = "https://a.com", title = "A", elements = listOf(el(0, "首页"), el(1, "登录")))
        assertFalse(first.isDelta)
        assertEquals(listOf(0, 1), first.added)

        // 同一页面同一代次：0 消失、1 变化、2 新增
        val second = store.record(
            1L,
            generation = 0,
            url = "https://a.com",
            title = "A",
            elements = listOf(el(1, "登录中"), el(2, "注册")),
        )
        assertTrue(second.isDelta)
        assertEquals(listOf(2), second.added)
        assertEquals(listOf(0), second.removed)
        assertEquals(listOf(1), second.changed)
        assertEquals(second.observation.id, first.observation.id + 1)
    }

    @Test
    fun forceFullSkipsDelta() {
        val store = PageObservationStore()
        store.record(1L, 0, "https://a.com", "A", listOf(el(0, "首页")))
        val full = store.record(1L, 0, "https://a.com", "A", listOf(el(0, "首页")), forceFull = true)
        assertFalse(full.isDelta)
        assertEquals(listOf(0), full.added)
    }

    @Test
    fun newGenerationOrPageResetsToFull() {
        val store = PageObservationStore()
        store.record(1L, 0, "https://a.com", "A", listOf(el(0, "首页")))
        val afterNav = store.record(1L, 1, "https://b.com", "B", listOf(el(0, "首页")))
        assertFalse(afterNav.isDelta)
        val otherPage = store.record(2L, 1, "https://c.com", "C", listOf(el(3, "x")))
        assertFalse(otherPage.isDelta)
    }

    @Test
    fun refChecksEnforceObservationAndGeneration() {
        val store = PageObservationStore()
        assertEquals(RefStatus.NO_OBSERVATION, store.checkRef(1L, 0, 0).status)

        store.record(1L, 0, "https://a.com", "A", listOf(el(4, "登录")))
        assertEquals(RefStatus.VALID, store.checkRef(1L, 0, 4).status)
        assertEquals(RefStatus.NOT_FOUND, store.checkRef(1L, 0, 9).status)
        // 文档重新加载：代次变化，旧观察失效
        assertEquals(RefStatus.STALE_DOCUMENT, store.checkRef(1L, 1, 4).status)
        // 其它页面的引用不通用
        assertEquals(RefStatus.STALE_DOCUMENT, store.checkRef(2L, 0, 4).status)

        store.invalidate()
        assertEquals(RefStatus.NO_OBSERVATION, store.checkRef(1L, 0, 4).status)
    }
}