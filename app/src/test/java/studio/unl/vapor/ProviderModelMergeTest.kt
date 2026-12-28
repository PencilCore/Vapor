// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 拉取模型列表的合并规则：已有模型保留原启用状态，新拉到的模型一律默认停用（由用户全选或手点启用）。 */
class ProviderModelMergeTest {

    @Test
    fun newlyFetchedModelsStartDisabled() {
        val existing = listOf(ProviderModel(modelId = "keep-on", enabled = true))
        val fetched = listOf(
            ProviderModel(modelId = "keep-on", enabled = true, contextLength = 128000),
            ProviderModel(modelId = "new-a", enabled = true, contextLength = 64000),
            ProviderModel(modelId = "new-b", enabled = true),
        )
        val merged = mergeFetchedModels(existing, fetched)
        assertEquals(listOf("keep-on", "new-a", "new-b"), merged.map { it.modelId })
        val kept = merged.first { it.modelId == "keep-on" }
        assertTrue(kept.enabled)
        assertEquals(128000, kept.contextLength)
        assertFalse(merged.first { it.modelId == "new-a" }.enabled)
        assertFalse(merged.first { it.modelId == "new-b" }.enabled)
    }

    @Test
    fun disabledExistingModelStaysDisabledAfterRefetch() {
        val existing = listOf(ProviderModel(modelId = "m1", enabled = false))
        val fetched = listOf(ProviderModel(modelId = "m1", enabled = true))
        val merged = mergeFetchedModels(existing, fetched)
        assertFalse(merged.single().enabled)
    }
}