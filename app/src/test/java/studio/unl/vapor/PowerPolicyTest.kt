// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerPolicyTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun legacySettingsWithoutPowerSaveDefaultToSmart() {
        val legacy = """{"providers":[],"selectedProviderId":"","selectedModelId":"","thinkingLevel":"OFF"}"""
        val decoded = json.decodeFromString<VaporSettings>(legacy)
        val saved = decoded.powerSave
        assertEquals(PowerSaveSettings.MODE_SMART, saved.mode)
        assertTrue(saved.followSystem)
        assertEquals(20, saved.batteryThreshold)
        assertTrue(saved.exitWhenCharging)
        // 旧存档没有「前台屏时恒亮屏」字段：默认开启。
        assertTrue(saved.keepScreenOnForeground)
        assertEquals("智能", saved.modeLabel)
    }

    @Test
    fun invalidValuesAreNormalized() {
        assertEquals(PowerSaveSettings.MODE_SMART, PowerSaveSettings(mode = "WHATEVER").normalized().mode)
        assertEquals(0, PowerSaveSettings(batteryThreshold = -5).normalized().batteryThreshold)
        assertEquals(0, PowerSaveSettings(batteryThreshold = 0).normalized().batteryThreshold)
        assertEquals(PowerSaveSettings.MIN_THRESHOLD, PowerSaveSettings(batteryThreshold = 1).normalized().batteryThreshold)
        assertEquals(PowerSaveSettings.MAX_THRESHOLD, PowerSaveSettings(batteryThreshold = 90).normalized().batteryThreshold)

        val vapor = VaporSettings(powerSave = PowerSaveSettings(mode = "NOPE", batteryThreshold = 999)).normalized()
        assertEquals(PowerSaveSettings.MODE_SMART, vapor.powerSave.mode)
        assertEquals(PowerSaveSettings.MAX_THRESHOLD, vapor.powerSave.batteryThreshold)
    }

    @Test
    fun smartModeFollowsSystemPowerSaveAndBatteryThreshold() {
        val settings = PowerSaveSettings() // 智能 / 跟随系统 / 20% / 插电退出
        assertEquals(PowerLevel.NORMAL, PowerPolicy.evaluate(settings, systemPowerSave = false, batteryPercent = 80, charging = false))
        assertEquals(PowerLevel.NORMAL, PowerPolicy.evaluate(settings, systemPowerSave = false, batteryPercent = 21, charging = false))
        assertEquals(PowerLevel.SAVER, PowerPolicy.evaluate(settings, systemPowerSave = false, batteryPercent = 20, charging = false))
        assertEquals(PowerLevel.SAVER, PowerPolicy.evaluate(settings, systemPowerSave = true, batteryPercent = 80, charging = false))

        // 不跟随系统省电模式：只有电量阈值生效
        val manual = settings.copy(followSystem = false)
        assertEquals(PowerLevel.NORMAL, PowerPolicy.evaluate(manual, systemPowerSave = true, batteryPercent = 80, charging = false))
        assertEquals(PowerLevel.SAVER, PowerPolicy.evaluate(manual, systemPowerSave = false, batteryPercent = 10, charging = false))

        // 阈值 0 = 不按电量触发
        val noThreshold = settings.copy(batteryThreshold = 0)
        assertEquals(PowerLevel.NORMAL, PowerPolicy.evaluate(noThreshold, systemPowerSave = false, batteryPercent = 5, charging = false))
    }

    @Test
    fun chargingExitsUnlessDisabled() {
        val settings = PowerSaveSettings()
        assertEquals(PowerLevel.NORMAL, PowerPolicy.evaluate(settings, systemPowerSave = true, batteryPercent = 10, charging = true))
        val stay = settings.copy(exitWhenCharging = false)
        assertEquals(PowerLevel.SAVER, PowerPolicy.evaluate(stay, systemPowerSave = true, batteryPercent = 10, charging = true))
    }

    @Test
    fun ultraModeIsAlwaysOnUntilCharging() {
        val ultra = PowerSaveSettings(mode = PowerSaveSettings.MODE_ULTRA)
        assertEquals(PowerLevel.ULTRA, PowerPolicy.evaluate(ultra, systemPowerSave = false, batteryPercent = 100, charging = false))
        assertEquals(PowerLevel.NORMAL, PowerPolicy.evaluate(ultra, systemPowerSave = false, batteryPercent = 100, charging = true))
        val stayUltra = ultra.copy(exitWhenCharging = false)
        assertEquals(PowerLevel.ULTRA, PowerPolicy.evaluate(stayUltra, systemPowerSave = false, batteryPercent = 100, charging = true))
    }

    @Test
    fun offModeKeepsLegacySystemPowerSaveBehavior() {
        val off = PowerSaveSettings(mode = PowerSaveSettings.MODE_OFF)
        assertEquals(PowerLevel.NORMAL, PowerPolicy.evaluate(off, systemPowerSave = false, batteryPercent = 5, charging = false))
        assertEquals(PowerLevel.SAVER, PowerPolicy.evaluate(off, systemPowerSave = true, batteryPercent = 5, charging = false))
        assertFalse(PowerLevel.NORMAL == PowerLevel.SAVER)
    }

    @Test
    fun keepForegroundScreenOnOnlyWhileOperatingForegroundScreen() {
        val on = PowerSaveSettings()
        assertTrue(on.keepScreenOnForeground)
        // 只有「开关开启 + 正在操作前台屏」才持有常亮锁。
        assertTrue(PowerPolicy.shouldKeepForegroundScreenOn(on, foregroundActive = true))
        assertFalse(PowerPolicy.shouldKeepForegroundScreenOn(on, foregroundActive = false))
        // 关掉开关：即使正在操作前台屏也不持有。
        val off = on.copy(keepScreenOnForeground = false)
        assertFalse(PowerPolicy.shouldKeepForegroundScreenOn(off, foregroundActive = true))
        // 不随省电档位变化（不启用 / 智能 / 极致都按开关本身生效）。
        assertTrue(
            PowerPolicy.shouldKeepForegroundScreenOn(
                on.copy(mode = PowerSaveSettings.MODE_ULTRA),
                foregroundActive = true,
            ),
        )
        assertTrue(
            PowerPolicy.shouldKeepForegroundScreenOn(
                on.copy(mode = PowerSaveSettings.MODE_OFF),
                foregroundActive = true,
            ),
        )
    }

    @Test
    fun powerSaveSettingsRoundTripThroughJson() {
        val original = VaporSettings(
            powerSave = PowerSaveSettings(
                mode = PowerSaveSettings.MODE_ULTRA,
                followSystem = false,
                batteryThreshold = 15,
                exitWhenCharging = false,
                keepScreenOnForeground = false,
            ),
        )
        val decoded = json.decodeFromString<VaporSettings>(json.encodeToString(original))
        assertEquals(PowerSaveSettings.MODE_ULTRA, decoded.powerSave.mode)
        assertFalse(decoded.powerSave.followSystem)
        assertEquals(15, decoded.powerSave.batteryThreshold)
        assertFalse(decoded.powerSave.exitWhenCharging)
        assertFalse(decoded.powerSave.keepScreenOnForeground)
        assertEquals("极致", decoded.powerSave.modeLabel)
        assertEquals("不启用", PowerSaveSettings(mode = PowerSaveSettings.MODE_OFF).modeLabel)
    }
}