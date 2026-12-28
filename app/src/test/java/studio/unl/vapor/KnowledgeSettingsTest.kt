// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 知识库设置的默认值、范围钳制与整体归一化。 */
class KnowledgeSettingsTest {

    @Test
    fun defaultsMatchPlan() {
        val defaults = KnowledgeSettings()
        assertFalse(defaults.enabled)
        assertTrue(defaults.autoInject)
        assertEquals(12000, defaults.maxInjectChars)
        assertEquals(5, defaults.defaultTopK)
        assertEquals(0.28f, defaults.minScore, 1e-6f)
    }

    @Test
    fun clampedKeepsValuesInsideSafeRanges() {
        val tooLow = KnowledgeSettings(maxInjectChars = 10, defaultTopK = -3, minScore = 0.01f).clamped()
        assertEquals(1000, tooLow.maxInjectChars)
        assertEquals(1, tooLow.defaultTopK)
        assertEquals(0.10f, tooLow.minScore, 1e-6f)

        val tooHigh = KnowledgeSettings(maxInjectChars = 999_999, defaultTopK = 77, minScore = 5f).clamped()
        assertEquals(30000, tooHigh.maxInjectChars)
        assertEquals(20, tooHigh.defaultTopK)
        assertEquals(0.60f, tooHigh.minScore, 1e-6f)

        val inRange = KnowledgeSettings(
            enabled = true,
            autoInject = false,
            maxInjectChars = 8000,
            defaultTopK = 12,
            minScore = 0.35f,
        ).clamped()
        assertEquals(KnowledgeSettings(true, false, 8000, 12, 0.35f), inRange)
    }

    @Test
    fun vaporSettingsNormalizedClampsKnowledge() {
        val normalized = VaporSettings(
            knowledge = KnowledgeSettings(
                enabled = true,
                autoInject = false,
                maxInjectChars = 500,
                defaultTopK = 99,
            ),
        ).normalized()
        assertTrue(normalized.knowledge.enabled)
        assertFalse(normalized.knowledge.autoInject)
        assertEquals(1000, normalized.knowledge.maxInjectChars)
        assertEquals(20, normalized.knowledge.defaultTopK)
    }
}