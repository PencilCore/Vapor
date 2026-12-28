// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayScaleTest {
    @Test
    fun defaultsAreStandard() {
        val s = AppearanceSettings().normalized()
        assertEquals(1f, s.uiScale, 0.0001f)
        assertEquals(1f, s.fontScale, 0.0001f)
    }

    @Test
    fun valuesNormalizeToFivePercentStepsWithinRange() {
        assertEquals(MIN_UI_SCALE, normalizeUiScale(0.5f), 0.0001f)
        assertEquals(MAX_UI_SCALE, normalizeUiScale(9f), 0.0001f)
        assertEquals(1.15f, normalizeUiScale(1.13f), 0.0001f)
        assertEquals(DEFAULT_UI_SCALE, normalizeUiScale(Float.NaN), 0.0001f)
        assertEquals(MIN_FONT_SCALE, normalizeFontScale(0.1f), 0.0001f)
        assertEquals(MAX_FONT_SCALE, normalizeFontScale(5f), 0.0001f)
        assertEquals(1.2f, normalizeFontScale(1.22f), 0.0001f)
        assertEquals(DEFAULT_FONT_SCALE, normalizeFontScale(Float.POSITIVE_INFINITY), 0.0001f)
        // 预设档位归一后必须与字面量完全相等（分段页签靠相等匹配选中项）。
        assertEquals(1.15f, normalizeUiScale(1.15f))
        assertEquals(1.25f, normalizeUiScale(1.25f))
        assertEquals(1.35f, normalizeFontScale(1.35f))
        assertEquals(0.9f, normalizeFontScale(0.9f))
    }

    @Test
    fun normalizedSettingsClampOutOfRangeScale() {
        val s = AppearanceSettings(uiScale = 3f, fontScale = 0.1f).normalized()
        assertEquals(MAX_UI_SCALE, s.uiScale, 0.0001f)
        assertEquals(MIN_FONT_SCALE, s.fontScale, 0.0001f)
    }

    @Test
    fun scalePercentFormatsAsWholePercent() {
        assertEquals("100%", formatScalePercent(1f))
        assertEquals("115%", formatScalePercent(1.15f))
        assertEquals("85%", formatScalePercent(0.85f))
    }

    @Test
    fun settingsSectionAliasesRouteToDisplayScalePage() {
        assertEquals(25, settingsDepthForSection("display_scale"))
        assertEquals(25, settingsDepthForSection("界面与字体"))
        assertEquals(25, settingsDepthForSection("字体大小"))
        assertEquals(25, settingsDepthForSection("ui_scale"))
    }

    @Test
    fun hundredPercentUsesFormerOneHundredFivePercentAsBaseline() {
        assertEquals(0.9975f, UI_SCALE_BASELINE, 0.0001f)
        assertEquals(0.9975f, effectiveUiScale(1f), 0.0001f)
        assertEquals(0.9975f * 1.15f, effectiveUiScale(1.15f), 0.0003f)
        assertEquals(0.9975f * 0.85f, effectiveUiScale(0.85f), 0.0003f)
        // 上一版 105% 的实际观感就是本版默认 100%，换基准后尺寸不变。
        assertEquals(1.05f * 0.95f, effectiveUiScale(1f), 0.0001f)
    }

    @Test
    fun previousVersionSavedScaleIsRebasedToOneHundredFiveBecomesHundred() {
        // 上一版 105% 升级后就是本版默认 100%，观感保持不变。
        assertEquals(DEFAULT_UI_SCALE, rebaseUiScaleFromV1(1.05f), 0.0001f)
        assertEquals(0.95f, rebaseUiScaleFromV1(1f), 0.0001f)
        assertEquals(0.8f, rebaseUiScaleFromV1(0.85f), 0.0001f)
        assertEquals(1.1f, rebaseUiScaleFromV1(1.15f), 0.0001f)
        assertEquals(1.25f, rebaseUiScaleFromV1(1.3f), 0.0001f)
        assertEquals(MIN_UI_SCALE, rebaseUiScaleFromV1(MIN_UI_SCALE), 0.0001f)
    }

    @Test
    fun originalSavedScaleIsRebasedThroughBothBaselines() {
        // 无基准版先按旧 95% → v1 100%，再按 v1 105% → 本版 100%。
        assertEquals(1f, rebaseUiScaleFromV0(1f), 0.0001f)
        assertEquals(0.95f, rebaseUiScaleFromV0(0.95f), 0.0001f)
        assertEquals(0.85f, rebaseUiScaleFromV0(0.85f), 0.0001f)
        assertEquals(1.15f, rebaseUiScaleFromV0(1.15f), 0.0001f)
        assertEquals(1.25f, rebaseUiScaleFromV0(1.25f), 0.0001f)
        assertEquals(1.25f, rebaseUiScaleFromV0(1.3f), 0.0001f)
        assertEquals(MIN_UI_SCALE, rebaseUiScaleFromV0(0.8f), 0.0001f)
    }
}