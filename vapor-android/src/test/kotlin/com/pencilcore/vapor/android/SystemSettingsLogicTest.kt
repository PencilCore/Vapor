// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemSettingsLogicTest {
    @Test
    fun whitelistEntriesHaveUniqueIdsAndValidNamespaces() {
        val ids = SystemSettingsLogic.specs.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val namespaces = setOf("global", "system", "secure")
        SystemSettingsLogic.specs.forEach { spec ->
            assertTrue("命名空间不合法：${spec.namespace}", spec.namespace in namespaces)
            assertTrue(spec.key.isNotBlank() && spec.label.isNotBlank() && spec.description.isNotBlank())
            assertEquals("同 id 必须能查回同一条", spec, SystemSettingsLogic.find(spec.id))
        }
    }

    @Test
    fun lookupAcceptsIdAndNamespaceAliasButRejectsUnknownKeys() {
        val lowPower = SystemSettingsLogic.find("low_power")
        assertNotNull(lowPower)
        assertEquals(lowPower, SystemSettingsLogic.find("global:low_power"))
        assertEquals(lowPower, SystemSettingsLogic.find(" LOW_POWER "))
        assertEquals("screen_off_timeout", SystemSettingsLogic.find("system:screen_off_timeout")?.id)

        assertNull(SystemSettingsLogic.find(""))
        assertNull(SystemSettingsLogic.find("reboot"))
        assertNull(SystemSettingsLogic.find("secure:low_power"))
        assertNull(SystemSettingsLogic.find("vendor:low_power"))
        assertNull(SystemSettingsLogic.find(":low_power"))
    }

    @Test
    fun boolValuesAreNormalizedAndInvalidInputIsRejected() {
        val spec = SystemSettingsLogic.find("low_power")!!
        listOf("1", "true", "ON", "开", "开启", "打开", "enabled").forEach { raw ->
            assertEquals("输入 $raw", "1", SystemSettingsLogic.normalize(spec, raw).getOrThrow())
        }
        listOf("0", "false", "off", "关", "关闭", "disabled").forEach { raw ->
            assertEquals("输入 $raw", "0", SystemSettingsLogic.normalize(spec, raw).getOrThrow())
        }
        listOf("", "2", "1; reboot", "maybe").forEach { raw ->
            assertTrue("应拒绝：$raw", SystemSettingsLogic.normalize(spec, raw).isFailure)
        }
    }

    @Test
    fun intValuesRespectRangeAndMustBeNumeric() {
        val timeout = SystemSettingsLogic.find("screen_off_timeout")!!
        assertEquals("60000", SystemSettingsLogic.normalize(timeout, " 60000 ").getOrThrow())
        assertTrue(SystemSettingsLogic.normalize(timeout, "4999").isFailure)
        assertTrue(SystemSettingsLogic.normalize(timeout, "1800001").isFailure)
        assertTrue(SystemSettingsLogic.normalize(timeout, "abc").isFailure)

        val stayOn = SystemSettingsLogic.find("stay_on_while_plugged_in")!!
        assertEquals("7", SystemSettingsLogic.normalize(stayOn, "7").getOrThrow())
        assertTrue(SystemSettingsLogic.normalize(stayOn, "8").isFailure)
    }

    @Test
    fun rootCommandsAreBuiltOnlyFromWhitelistedValues() {
        val spec = SystemSettingsLogic.find("low_power")!!
        assertEquals("settings get global low_power", SystemSettingsLogic.getCommand(spec))
        assertEquals("settings put global low_power 1", SystemSettingsLogic.putCommand(spec, "1"))
        assertEquals(
            "settings put system screen_off_timeout 60000",
            SystemSettingsLogic.putCommand(SystemSettingsLogic.find("screen_off_timeout")!!, "60000"),
        )
        var threw = false
        try {
            SystemSettingsLogic.putCommand(spec, "1; reboot")
        } catch (error: IllegalArgumentException) {
            threw = true
        }
        assertTrue("含 shell 元字符的写入值必须被拒绝", threw)
    }

    @Test
    fun displayValueTranslatesBoolAndTimeout() {
        val lowPower = SystemSettingsLogic.find("low_power")!!
        assertEquals("开（1）", SystemSettingsLogic.displayValue(lowPower, "1"))
        assertEquals("关（0）", SystemSettingsLogic.displayValue(lowPower, "0"))
        assertEquals("未知", SystemSettingsLogic.displayValue(lowPower, null))

        val timeout = SystemSettingsLogic.find("screen_off_timeout")!!
        assertEquals("60000 毫秒（1 分 0 秒）", SystemSettingsLogic.displayValue(timeout, "60000"))
        assertEquals("30000 毫秒（30 秒）", SystemSettingsLogic.displayValue(timeout, "30000"))
    }
}