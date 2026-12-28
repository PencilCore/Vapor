// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Test

/** 模型选择的「最近使用」：选择时记录到最前、去重、封顶，并能在菜单里解析成置顶条目。 */
class RecentModelsTest {

    private fun provider(id: String, vararg models: String, enabled: Boolean = true) = ProviderProfile(
        id = id,
        name = id,
        baseUrl = "https://example.com/v1",
        enabled = enabled,
        models = models.map { ProviderModel(modelId = it) },
    )

    @Test
    fun selectModelRecordsRecentNewestFirstAndDedupes() {
        var settings = VaporSettings(
            providers = listOf(provider("p1", "a", "b"), provider("p2", "c")),
        )
        settings = settings.selectModel("p1", "a")
        settings = settings.selectModel("p2", "c")
        settings = settings.selectModel("p1", "a")
        assertEquals(
            listOf(RecentModelRef("p1", "a"), RecentModelRef("p2", "c")),
            settings.recentModels,
        )
        // 清空选中模型（服务商增删时的占位调用）不改最近使用
        assertEquals(settings.recentModels, settings.selectModel("p2", "").recentModels)
    }

    @Test
    fun recentModelEntriesSkipMissingOrDisabledModelsAndKeepOrder() {
        val settings = VaporSettings(
            providers = listOf(
                provider("p1", "a", "b"),
                provider("p2", "c"),
                provider("p3", "d", enabled = false),
            ),
            recentModels = listOf(
                RecentModelRef("p2", "c"),
                RecentModelRef("p3", "d"),
                RecentModelRef("p1", "missing"),
                RecentModelRef("p1", "b"),
            ),
        )
        assertEquals(
            listOf("p2" to "c", "p1" to "b"),
            settings.recentModelEntries().map { (p, m) -> p.id to m.modelId },
        )
    }
}