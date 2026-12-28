// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 工具检索设置的默认值、范围钳制与整体归一化。 */
class ToolRetrievalSettingsTest {

    @Test
    fun defaultsMatchToolRetrieverDefaults() {
        val defaults = ToolRetrievalSettings()
        assertTrue(defaults.enabled)
        assertEquals(5, defaults.topK)
        assertEquals(0.28f, defaults.minScore, 0.0001f)
    }

    @Test
    fun clampedKeepsTopKAndThresholdInsideSafeRanges() {
        val tooLow = ToolRetrievalSettings(topK = 1, minScore = 0.01f).clamped()
        assertEquals(3, tooLow.topK)
        assertEquals(0.10f, tooLow.minScore, 0.0001f)

        val tooHigh = ToolRetrievalSettings(topK = 99, minScore = 9f).clamped()
        assertEquals(10, tooHigh.topK)
        assertEquals(0.60f, tooHigh.minScore, 0.0001f)

        val inRange = ToolRetrievalSettings(enabled = false, topK = 8, minScore = 0.4f).clamped()
        assertEquals(ToolRetrievalSettings(false, 8, 0.4f), inRange)
    }

    @Test
    fun vaporSettingsNormalizedClampsToolRetrieval() {
        val normalized = VaporSettings(
            toolRetrieval = ToolRetrievalSettings(enabled = false, topK = 42, minScore = -1f),
        ).normalized()
        assertFalse(normalized.toolRetrieval.enabled)
        assertEquals(10, normalized.toolRetrieval.topK)
        assertEquals(0.10f, normalized.toolRetrieval.minScore, 0.0001f)
    }
}