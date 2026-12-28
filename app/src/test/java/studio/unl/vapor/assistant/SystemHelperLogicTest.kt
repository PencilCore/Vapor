// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.assistant

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.settingsDepthForSection

class SystemHelperLogicTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun suggestionsAllHaveLabelAndPrompt() {
        assertEquals(3, SystemHelperSuggestions.size)
        SystemHelperSuggestions.forEach { suggestion ->
            assertTrue(suggestion.label.isNotBlank())
            assertTrue(suggestion.prompt.isNotBlank())
            assertTrue(suggestion.prompt.length >= suggestion.label.length)
        }
    }

    @Test
    fun statusSummaryCoversDefaultAndFallback() {
        assertTrue(systemHelperStatusSummary(isDefault = true, canRequestRole = true).startsWith("已设为默认助理"))
        assertTrue(systemHelperStatusSummary(isDefault = true, canRequestRole = false).startsWith("已设为默认助理"))
        assertTrue(systemHelperStatusSummary(isDefault = false, canRequestRole = true).contains("设为默认助理"))
        assertTrue(systemHelperStatusSummary(isDefault = false, canRequestRole = false).contains("语音输入与助手"))
    }

    @Test
    fun settingsDefaultToAutoListenAndRoundTrip() {
        assertTrue(SystemHelperSettings().autoListen)
        val saved = SystemHelperSettings(autoListen = false)
        val decoded = json.decodeFromString<SystemHelperSettings>(json.encodeToString(saved))
        assertEquals(saved, decoded)
        // 旧存档缺字段时回落到默认值
        val legacy = json.decodeFromString<SystemHelperSettings>("{}")
        assertTrue(legacy.autoListen)
    }

    @Test
    fun preferForegroundDefaultsOnAndRoundTrips() {
        assertTrue(SystemHelperSettings().preferForeground)
        val saved = SystemHelperSettings(preferForeground = false)
        val decoded = json.decodeFromString<SystemHelperSettings>(json.encodeToString(saved))
        assertFalse(decoded.preferForeground)
        assertTrue(decoded.autoListen)
        // 旧存档缺字段时回落到默认开启
        val legacy = json.decodeFromString<SystemHelperSettings>("{}")
        assertTrue(legacy.preferForeground)
    }

    @Test
    fun settingsNavigationResolvesSystemHelperSection() {
        assertEquals(12, settingsDepthForSection("system_helper"))
        assertEquals(12, settingsDepthForSection("assistant"))
        assertEquals(12, settingsDepthForSection("默认助理"))
        assertEquals(12, settingsDepthForSection("系统小帮手"))
    }

    @Test
    fun autoListenDefaultCanBeTurnedOff() {
        assertFalse(SystemHelperSettings(autoListen = false).autoListen)
    }
}