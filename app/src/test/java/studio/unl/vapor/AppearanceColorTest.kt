// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceColorTest {
    @Test
    fun hsvRoundTripsPrimaryColors() {
        assertEquals(0xFFFF0000.toInt(), hsvToArgb(0f, 1f, 1f))
        assertEquals(0xFF00FF00.toInt(), hsvToArgb(120f, 1f, 1f))
        assertEquals(0xFF0000FF.toInt(), hsvToArgb(240f, 1f, 1f))
        assertEquals(0xFFFFFFFF.toInt(), hsvToArgb(37f, 0f, 1f))
        assertEquals(0xFF000000.toInt(), hsvToArgb(300f, 1f, 0f))

        val red = argbToHsv(0xFFFF0000.toInt())
        assertEquals(0f, red[0], 0.01f)
        assertEquals(1f, red[1], 0.01f)
        assertEquals(1f, red[2], 0.01f)

        val sample = 0xFF4A7DFF.toInt()
        val hsv = argbToHsv(sample)
        val back = hsvToArgb(hsv[0], hsv[1], hsv[2])
        assertEquals(sample, back)
    }

    @Test
    fun canvasBackdropLuminanceDecidesLightInkOnDarkBackgrounds() {
        // 浅色暖白画布亮度高，深墨 #333333 可读。
        assertTrue(relativeLuminanceOfRgb(0xF5F5F3) > CANVAS_DARK_INK_LUMINANCE_THRESHOLD)
        // 深色纯色 / 深色渐变底：平均亮度低于阈值，浅色模式正文应改用亮墨。
        assertTrue(relativeLuminanceOfRgb(0x111111) < CANVAS_DARK_INK_LUMINANCE_THRESHOLD)
        assertTrue(relativeLuminanceOfRgb(0x1C1C1E) < CANVAS_DARK_INK_LUMINANCE_THRESHOLD)
        assertTrue(averageLuminanceOfColors(listOf(0x0B1B30, 0x102040, 0x050A14, 0x0A1628)) < CANVAS_DARK_INK_LUMINANCE_THRESHOLD)
        // 浅色默认底色罩在深色壁纸上：不透明度高时仍是浅底，透出较多壁纸时变成深底。
        val white = relativeLuminanceOfRgb(0xFFFFFF)
        val darkWallpaper = relativeLuminanceOfRgb(0x101010)
        assertTrue(effectiveSurfaceLuminance(darkWallpaper, white, 0.90f) > CANVAS_DARK_INK_LUMINANCE_THRESHOLD)
        assertTrue(effectiveSurfaceLuminance(darkWallpaper, white, 0.20f) < CANVAS_DARK_INK_LUMINANCE_THRESHOLD)
    }

    @Test
    fun autoAccentPicksMostVividGradientColor() {
        val aurora = autoAccentFromColors(GradientWallpaper.AURORA.rgbColors)
        val auroraHsv = argbToHsv(aurora)
        assertTrue("自动强调色应当有足够饱和度", auroraHsv[1] >= 0.6f)
        assertTrue("自动强调色应当足够亮", auroraHsv[2] >= 0.75f)
        // 极光里最鲜明的是青色 #2DE2E6（色相约 180°）。
        assertTrue(auroraHsv[0] > 160f && auroraHsv[0] < 200f)
        assertNotEquals(AUTO_ACCENT_FALLBACK, aurora)

        // 全是中性灰时回落默认近白。
        assertEquals(
            AUTO_ACCENT_FALLBACK,
            autoAccentFromColors(listOf(0x111111, 0x808080, 0xF5F5F5)),
        )
    }

    @Test
    fun autoAccentEveryGradientPresetResolvesToReadableColor() {
        for (preset in GradientWallpaper.entries) {
            val accent = autoAccentFromColors(preset.rgbColors)
            val hsv = argbToHsv(accent)
            assertTrue("${preset.id} 自动强调色饱和度过低", hsv[1] >= 0.55f)
            assertTrue("${preset.id} 自动强调色偏暗", hsv[2] >= 0.75f)
        }
    }

    @Test
    fun gradientPresetsExpandedWithUniqueIdsAndLabels() {
        assertTrue(GradientWallpaper.entries.size >= 18)
        assertEquals(GradientWallpaper.entries.size, GradientWallpaper.entries.map { it.id }.toSet().size)
        assertEquals(GradientWallpaper.entries.size, GradientWallpaper.entries.map { it.label }.toSet().size)
        assertTrue(GradientWallpaper.entries.all { it.rgbColors.size == 4 })
        // 原有预设 id 保持不变，旧存档不失效。
        assertEquals(GradientWallpaper.AURORA, GradientWallpaper.fromId("aurora"))
        assertEquals(GradientWallpaper.ABYSS, GradientWallpaper.fromId("abyss"))
        assertEquals(GradientWallpaper.NEON, GradientWallpaper.fromInput("霓虹"))
    }

    @Test
    fun settingsSupportAutoAndCustomAccent() {
        val auto = AppearanceSettings(accentColor = ACCENT_AUTO, paletteVersion = CURRENT_PALETTE_VERSION).normalized()
        assertEquals(AccentMode.AUTO, auto.accentMode)
        assertEquals("自动", auto.accentLabel)
        assertEquals(ACCENT_AUTO, auto.accentColor)

        val custom = AppearanceSettings(
            accentColor = ACCENT_CUSTOM,
            accentCustom = "#abc",
            paletteVersion = CURRENT_PALETTE_VERSION,
        ).normalized()
        assertEquals(AccentMode.CUSTOM, custom.accentMode)
        assertEquals("#AABBCC", custom.accentCustom)
        assertEquals("自定义 #AABBCC", custom.accentLabel)

        val broken = AppearanceSettings(
            accentColor = ACCENT_CUSTOM,
            accentCustom = "not-a-color",
            paletteVersion = CURRENT_PALETTE_VERSION,
        ).normalized()
        assertEquals(DEFAULT_CUSTOM_ACCENT, broken.accentCustom)

        val unknown = AppearanceSettings(
            accentColor = "rainbow",
            paletteVersion = CURRENT_PALETTE_VERSION,
        ).normalized()
        assertEquals(AccentMode.PRESET, unknown.accentMode)
        assertEquals(AccentColor.BLUE, unknown.accent)

        // 旧版存档按版本迁移到当前默认的蓝色强调色。
        val legacy = AppearanceSettings(accentColor = ACCENT_AUTO, paletteVersion = 0).normalized()
        assertEquals(AccentColor.BLUE.persistedValue, legacy.accentColor)
    }

    @Test
    fun defaultAppearanceIsDarkThemeWithBlueAccent() {
        val defaults = AppearanceSettings().normalized()
        assertEquals(ThemeMode.DARK, defaults.theme)
        assertEquals(AccentMode.PRESET, defaults.accentMode)
        assertEquals(AccentColor.BLUE, defaults.accent)
        assertEquals(AccentColor.BLUE.persistedValue, defaults.accentColor)
    }

    @Test
    fun wallpaperBlurSupportsFixedAndMinMaxModes() {
        // 固定模式：主界面与聊天页用同一个模糊值。
        val fixed = AppearanceSettings(
            wallpaperBlur = 0.5f,
            wallpaperBlurMode = WallpaperBlurMode.FIXED.persistedValue,
            wallpaperBlurMin = 0.1f,
            wallpaperBlurMax = 0.8f,
            paletteVersion = CURRENT_PALETTE_VERSION,
        ).normalized()
        val fixedBg = fixed.background(false)
        assertTrue(!fixedBg.isRangeWallpaperBlur)
        assertEquals(0.5f * MAX_WALLPAPER_BLUR_DP, fixedBg.wallpaperBlurDp(onMainScreen = true), 0.001f)
        assertEquals(0.5f * MAX_WALLPAPER_BLUR_DP, fixedBg.wallpaperBlurDp(onMainScreen = false), 0.001f)

        // 最小–最大模式：主界面取最小模糊，聊天页取最大模糊。
        val range = AppearanceSettings(
            wallpaperBlur = 0.5f,
            wallpaperBlurMode = WallpaperBlurMode.RANGE.persistedValue,
            wallpaperBlurMin = 0.1f,
            wallpaperBlurMax = 0.8f,
            paletteVersion = CURRENT_PALETTE_VERSION,
        ).normalized()
        val rangeBg = range.background(false)
        assertTrue(rangeBg.isRangeWallpaperBlur)
        assertEquals(0.1f * MAX_WALLPAPER_BLUR_DP, rangeBg.wallpaperBlurDp(onMainScreen = true), 0.001f)
        assertEquals(0.8f * MAX_WALLPAPER_BLUR_DP, rangeBg.wallpaperBlurDp(onMainScreen = false), 0.001f)

        // 最小 / 最大写反或超出 0–1 时规范化：自动排成小–大并夹紧。
        val crossed = AppearanceSettings(
            wallpaperBlurMode = WallpaperBlurMode.RANGE.persistedValue,
            wallpaperBlurMin = 1.5f,
            wallpaperBlurMax = 0.25f,
            paletteVersion = CURRENT_PALETTE_VERSION,
        ).normalized()
        assertEquals(0.25f, crossed.background(false).wallpaperBlurMin, 0.001f)
        assertEquals(1f, crossed.background(false).wallpaperBlurMax, 0.001f)

        // 未知模式回落固定；旧存档（缺字段）保持单滑杆行为。
        val legacy = AppearanceSettings(wallpaperBlur = 0.25f, wallpaperBlurMode = "bogus").normalized()
        assertEquals(WallpaperBlurMode.FIXED, legacy.background(false).blurMode)
        assertEquals(0.25f * MAX_WALLPAPER_BLUR_DP, legacy.background(false).wallpaperBlurDp(onMainScreen = true), 0.001f)
    }

    @Test
    fun twallpaperFrameSamplingStaysInBounds() {
        val frame = renderTwallpaperFrame(GradientWallpaper.DUSK.rgbColors)
        assertEquals(TwallpaperRenderer.SIZE * TwallpaperRenderer.SIZE, frame.size)
        assertTrue(frame.all { it in 0..0xFFFFFF })
        assertEquals(sampleFrameAt(frame, 0f, 0f), sampleFrameAt(frame, 0f, 0f))
        assertEquals(sampleFrameAt(frame, 0f, 0f), sampleFrameAt(frame, 0.0001f, 0.0001f))
        // 越界坐标被夹到边缘像素（x 夹到右缘、y 夹到上缘），不抛异常。
        assertEquals(sampleFrameAt(frame, 1f, 0f), sampleFrameAt(frame, 2f, -1f))
        assertEquals(sampleFrameAt(frame, 0f, 1f), sampleFrameAt(frame, -3f, 9f))
    }

    @Test
    fun colorPickerPresetsAreRichAndUnique() {
        assertTrue("预设色数量应明显增多", COLOR_PICKER_PRESETS.size >= 40)
        assertEquals(COLOR_PICKER_PRESETS.size, COLOR_PICKER_PRESETS.toSet().size)
        assertTrue(COLOR_PICKER_PRESETS.all { it in 0..0xFFFFFF })
    }

    @Test
    fun darkAndLightBackgroundsAreIndependent() {
        val settings = AppearanceSettings(
            paletteVersion = CURRENT_PALETTE_VERSION,
            backgroundSplitVersion = CURRENT_BACKGROUND_SPLIT_VERSION,
            wallpaperPath = "/dark.jpg",
            wallpaperTransparency = 0.25f,
            lightWallpaperPath = "/light.jpg",
            lightWallpaperTransparency = 0.75f,
            lightWallpaperBlur = 0.4f,
        ).normalized()
        val dark = settings.background(isLight = false)
        val light = settings.background(isLight = true)
        assertEquals("/dark.jpg", dark.wallpaperPath)
        assertEquals("/light.jpg", light.wallpaperPath)
        assertEquals(0.75f, dark.surfaceAlpha(), 0.001f)
        assertEquals(0.25f, light.surfaceAlpha(), 0.001f)
        assertEquals(0.4f * MAX_WALLPAPER_BLUR_DP, light.wallpaperBlurDp(), 0.001f)

        val updated = settings.withBackground(true, light.copy(wallpaperPath = "/new-light.jpg"))
        assertEquals("/dark.jpg", updated.background(false).wallpaperPath)
        assertEquals("/new-light.jpg", updated.background(true).wallpaperPath)
    }

    @Test
    fun legacySharedBackgroundSeedsBothModesOnce() {
        val legacy = AppearanceSettings(
            paletteVersion = CURRENT_PALETTE_VERSION,
            gradientWallpaper = "aurora",
            wallpaperTransparency = 0.6f,
        ).normalized()
        assertEquals(CURRENT_BACKGROUND_SPLIT_VERSION, legacy.backgroundSplitVersion)
        assertEquals(legacy.background(false), legacy.background(true))

        val split = AppearanceSettings(
            paletteVersion = CURRENT_PALETTE_VERSION,
            backgroundSplitVersion = CURRENT_BACKGROUND_SPLIT_VERSION,
            wallpaperPath = "/dark.jpg",
        ).normalized()
        assertTrue(split.background(false).hasImageWallpaper)
        assertTrue(!split.background(true).hasWallpaper)
    }

    @Test
    fun surfaceAlphaCoversFullOpacityRange() {
        assertEquals(1f, AppearanceBackground(wallpaperPath = "/x.jpg").surfaceAlpha(), 0f)
        assertEquals(0.6f, AppearanceBackground(wallpaperPath = "/x.jpg", wallpaperTransparency = 0.4f).surfaceAlpha(), 0.001f)
        assertEquals(0f, AppearanceBackground(wallpaperPath = "/x.jpg", wallpaperTransparency = 1f).surfaceAlpha(), 0f)
        // 纯色 / 无背景画布保持不透明，透明度只作用于图片与渐变背景。
        assertEquals(1f, AppearanceBackground(solidBackgroundColor = "#FFFFFF", wallpaperTransparency = 1f).surfaceAlpha(), 0f)
    }

    @Test
    fun solidBackgroundDoesNotOverrideThemeMode() {
        val darkWithLightSolid = AppearanceSettings(
            themeMode = ThemeMode.DARK.persistedValue,
            solidBackgroundColor = "#FFFFFF",
            paletteVersion = CURRENT_PALETTE_VERSION,
        ).normalized()
        assertTrue(!darkWithLightSolid.effectiveLight(systemInDark = false))
        assertTrue(!darkWithLightSolid.effectiveLight(systemInDark = true))

        val lightWithDarkSolid = AppearanceSettings(
            themeMode = ThemeMode.LIGHT.persistedValue,
            solidBackgroundColor = "#111111",
            paletteVersion = CURRENT_PALETTE_VERSION,
        ).normalized()
        assertTrue(lightWithDarkSolid.effectiveLight(systemInDark = true))
        assertTrue(lightWithDarkSolid.effectiveLight(systemInDark = false))
    }
}