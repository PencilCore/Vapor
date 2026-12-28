// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.AutomationSettings
import studio.unl.vapor.VaporSettings

class ExtractionPromptPolicyTest {

    @Test
    fun thresholdDefaultsAndClampsToTwelveSteps() {
        val defaults = AutomationSettings()
        assertTrue(defaults.promptExtract)
        assertEquals(12, defaults.promptThreshold)
        assertEquals(12, defaults.copy(promptThreshold = 3).clamped().promptThreshold)
        assertEquals(12, defaults.copy(promptThreshold = -1).clamped().promptThreshold)
        assertEquals(50, defaults.copy(promptThreshold = 99).clamped().promptThreshold)
        assertEquals(24, defaults.copy(promptThreshold = 24).clamped().promptThreshold)
    }

    @Test
    fun promptsOnlyWhenSuccessfulTurnReachesThreshold() {
        val settings = VaporSettings(automation = AutomationSettings(promptThreshold = 12))
        assertFalse(ExperienceBank.shouldPromptExtraction(settings, toolSteps = 11))
        assertTrue(ExperienceBank.shouldPromptExtraction(settings, toolSteps = 12))
        assertTrue(ExperienceBank.shouldPromptExtraction(settings, toolSteps = 40))
    }

    @Test
    fun respectsCustomThresholdAndSwitches() {
        val higher = VaporSettings(automation = AutomationSettings(promptThreshold = 20))
        assertFalse(ExperienceBank.shouldPromptExtraction(higher, toolSteps = 12))
        assertTrue(ExperienceBank.shouldPromptExtraction(higher, toolSteps = 20))

        val belowFloor = VaporSettings(automation = AutomationSettings(promptThreshold = 2))
        assertFalse(ExperienceBank.shouldPromptExtraction(belowFloor, toolSteps = 11))
        assertTrue(ExperienceBank.shouldPromptExtraction(belowFloor, toolSteps = 12))

        val promptOff = VaporSettings(automation = AutomationSettings(promptExtract = false))
        assertFalse(ExperienceBank.shouldPromptExtraction(promptOff, toolSteps = 30))

        val masterOff = VaporSettings(automation = AutomationSettings(enabled = false))
        assertFalse(ExperienceBank.shouldPromptExtraction(masterOff, toolSteps = 30))
    }
}