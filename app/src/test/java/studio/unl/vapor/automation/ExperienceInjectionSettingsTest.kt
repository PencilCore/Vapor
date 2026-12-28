// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.AutomationSettings
import studio.unl.vapor.VAPOR_SETTINGS_SCHEMA_VERSION
import studio.unl.vapor.VaporSettings
import studio.unl.vapor.migrateSettingsJson

/** 经验库手动注入设置：injectIds 默认空、去重限长；v4 → v5 迁移移除旧的自动召回字段。 */
class ExperienceInjectionSettingsTest {

    @Test
    fun defaultsInjectNothing() {
        assertTrue(AutomationSettings().injectIds.isEmpty())
        assertTrue(AutomationSettings().clamped().injectIds.isEmpty())
    }

    @Test
    fun injectIdsAreTrimmedDeduplicatedAndCapped() {
        val raw = listOf(" a ", "", "b", "a", "c", "d", "e", "f", "g")
        val clamped = AutomationSettings(injectIds = raw).clamped()
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), clamped.injectIds)
        assertEquals(AutomationSettings.MAX_INJECT_CARDS, clamped.injectIds.size)
    }

    @Test
    fun normalizedSettingsClampInjectIds() {
        val normalized = VaporSettings(automation = AutomationSettings(injectIds = listOf(" x ", "x", ""))).normalized()
        assertEquals(listOf("x"), normalized.automation.injectIds)
    }

    @Test
    fun v4ToV5MigrationDropsAutoRecallFields() {
        val legacy = Json.parseToJsonElement(
            """{"schemaVersion":4,"automation":{"enabled":true,"promptExtract":true,"promptThreshold":16,"recallEnabled":true,"topK":3,"minScore":0.5,"recallCalibrated":true}}""",
        ).jsonObject
        val migrated = migrateSettingsJson(legacy, 4).jsonObject
        assertEquals(JsonPrimitive(VAPOR_SETTINGS_SCHEMA_VERSION), migrated["schemaVersion"])
        val automation = migrated["automation"] as JsonObject
        assertFalse(automation.containsKey("recallEnabled"))
        assertFalse(automation.containsKey("topK"))
        assertFalse(automation.containsKey("minScore"))
        assertFalse(automation.containsKey("recallCalibrated"))
        assertEquals(JsonPrimitive(16), automation["promptThreshold"])
    }
}