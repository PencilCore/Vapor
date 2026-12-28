// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TwallpaperRendererTest {
    private val size = TwallpaperRenderer.SIZE

    private fun frame(
        colors: IntArray,
        phase: Int = 0,
        tail: Int = 0,
        tails: Int = TwallpaperRenderer.DEFAULT_TAILS,
    ): IntArray {
        val out = IntArray(size * size)
        TwallpaperRenderer.render(colors, TwallpaperRenderer.anchorsAt(phase, tail, tails), out)
        return out
    }

    @Test
    fun singleColorFillsCoveredPixelsWithThatColor() {
        val color = 0x336699
        val out = frame(intArrayOf(color))
        val expected = (0xFF shl 24) or color
        // 只有一颗色球时，离色球超过 0.9 的角落权重为 0，按原版行为落到黑色兜底；
        // 其余像素都是纯色本身。
        val covered = out.count { it == expected }
        // 实际约 87%（2177/2500）的像素被色球覆盖，其余角落是兜底黑。
        assertTrue(covered > out.size * 4 / 5)
        assertTrue(out.all { it == expected || it == 0xFF000000.toInt() })
    }

    @Test
    fun everyPixelIsOpaque() {
        val colors = GradientWallpaper.AURORA.rgbColors.toIntArray()
        val out = frame(colors, phase = 3, tail = 45)
        assertTrue(out.all { (it ushr 24) == 0xFF })
    }

    @Test
    fun anchorRotationMatchesOriginalPositions() {
        // 原版 getPositions：相位 0 取 positions 下标 0/2/4/6，相位 1 取 1/3/5/7。
        val p0 = TwallpaperRenderer.anchors(0)
        assertEquals(0.8f, p0[0], 0f)
        assertEquals(0.1f, p0[1], 0f)
        assertEquals(0.35f, p0[2], 0f)
        assertEquals(0.25f, p0[3], 0f)
        assertEquals(0.2f, p0[4], 0f)
        assertEquals(0.9f, p0[5], 0f)
        assertEquals(0.65f, p0[6], 0f)
        assertEquals(0.75f, p0[7], 0f)

        val p1 = TwallpaperRenderer.anchors(1)
        assertEquals(0.6f, p1[0], 0f)
        assertEquals(0.2f, p1[1], 0f)
        assertEquals(0.25f, p1[2], 0f)
        assertEquals(0.6f, p1[3], 0f)

        // 负相位与 8 个相位之后都应绕回。
        assertTrue(TwallpaperRenderer.anchors(-1).contentEquals(TwallpaperRenderer.anchors(7)))
        assertTrue(TwallpaperRenderer.anchors(TwallpaperRenderer.PHASES).contentEquals(p0))
    }

    @Test
    fun tailInterpolatesBetweenAdjacentPhases() {
        val start = TwallpaperRenderer.anchors(0)
        val next = TwallpaperRenderer.anchors(1)
        val mid = TwallpaperRenderer.anchorsAt(0, 45, 90)
        for (i in start.indices) {
            assertEquals((start[i] + next[i]) / 2f, mid[i], 1e-4f)
        }
        // tail=0 就是当前相位；tail 走到整圈等价于取模后的 0。
        assertTrue(TwallpaperRenderer.anchorsAt(0, 0, 90).contentEquals(start))
        assertTrue(TwallpaperRenderer.anchorsAt(0, 90, 90).contentEquals(start))
    }

    @Test
    fun advanceStepsTailAndWrapsPhase() {
        assertEquals(0 to 1, TwallpaperRenderer.advance(0, 0, 90))
        assertEquals(1 to 0, TwallpaperRenderer.advance(0, 89, 90))
        assertEquals(0 to 0, TwallpaperRenderer.advance(TwallpaperRenderer.PHASES - 1, 89, 90))
    }

    @Test
    fun animationChangesTheFrame() {
        val colors = GradientWallpaper.AURORA.rgbColors.toIntArray()
        val start = frame(colors, 0, 0)
        val mid = frame(colors, 0, 45)
        val next = frame(colors, 1, 0)
        assertNotEquals(start.toList(), mid.toList())
        assertNotEquals(start.toList(), next.toList())
        assertNotEquals(mid.toList(), next.toList())
    }

    @Test
    fun cycleRepeatsAfterAllPhases() {
        val colors = GradientWallpaper.DUSK.rgbColors.toIntArray()
        val first = frame(colors, 0, 0)
        val wrapped = frame(colors, TwallpaperRenderer.PHASES, 0)
        assertEquals(first.toList(), wrapped.toList())
    }

    @Test
    fun presetsCoverWholeFrameAcrossPhases() {
        // 四色预设的色球足以覆盖整个画面，任何相位都不应落到纯黑兜底（预设里没有纯黑色）。
        for (preset in GradientWallpaper.entries) {
            val rgb = preset.rgbColors.toIntArray()
            for (phase in 0 until TwallpaperRenderer.PHASES) {
                val out = frame(rgb, phase, 0)
                assertTrue(
                    "${preset.id} phase $phase 出现纯黑兜底像素",
                    out.none { (it and 0xFFFFFF) == 0 && it == 0xFF000000.toInt() },
                )
            }
        }
    }

    @Test
    fun presetsResolveAndStayInRgbRange() {
        assertEquals(GradientWallpaper.AURORA, GradientWallpaper.fromId("aurora"))
        assertEquals(GradientWallpaper.AURORA, GradientWallpaper.fromId(" AURORA "))
        assertEquals(GradientWallpaper.AURORA, GradientWallpaper.fromInput("极光"))
        assertEquals(null, GradientWallpaper.fromId("missing"))
        assertTrue(GradientWallpaper.entries.size >= 6)
        assertTrue(GradientWallpaper.entries.all { it.rgbColors.size == 4 })
        assertTrue(GradientWallpaper.entries.all { preset -> preset.rgbColors.all { it in 0..0xFFFFFF } })
    }

    @Test
    fun settingsNormalizeGradientWallpaper() {
        val valid = AppearanceSettings(gradientWallpaper = "dusk").normalized()
        val validBg = valid.background(false)
        assertTrue(validBg.hasGradientWallpaper)
        assertTrue(validBg.hasWallpaper)
        assertEquals(GradientWallpaper.DUSK, validBg.gradient)
        assertEquals(1f, validBg.surfaceAlpha(), 0f)

        val transparent = valid.copy(wallpaperTransparency = 1f).normalized()
        assertEquals(0f, transparent.background(false).surfaceAlpha(), 0f)

        val bogus = AppearanceSettings(gradientWallpaper = "not-a-preset").normalized()
        assertEquals(null, bogus.gradientWallpaper)
        assertTrue(!bogus.background(false).hasWallpaper)
        assertEquals(1f, bogus.background(false).surfaceAlpha(), 0f)
    }

    @Test
    fun hexColorsNormalizeAndRejectGarbage() {
        assertEquals("#AABBCC", normalizeGradientHex("#abc"))
        assertEquals("#4A7DFF", normalizeGradientHex(" 4a7dff "))
        assertEquals("#4A7DFF", normalizeGradientHex("##4A7DFF"))
        assertEquals(0x4A7DFF, parseGradientHexOrNull("#4A7DFF"))
        assertEquals(null, normalizeGradientHex("#12345"))
        assertEquals(null, normalizeGradientHex("#11223344"))
        assertEquals(null, normalizeGradientHex("zzzzzz"))
        assertEquals(null, parseGradientHexOrNull("not-a-color"))
        assertEquals("#00ABCD", formatGradientHex(0xFF00ABCD.toInt()))
    }

    @Test
    fun customGradientSettingsNormalizeAndResolvePalette() {
        val custom = AppearanceSettings(
            gradientWallpaper = CUSTOM_GRADIENT_ID,
            gradientColors = listOf("#abc", "4a7dff", "zzz", "#12345", "#FF7E5F", "#AABBCC"),
        ).normalized()
        val customBg = custom.background(false)
        assertTrue(customBg.isCustomGradient)
        assertTrue(customBg.hasGradientWallpaper)
        assertTrue(customBg.hasWallpaper)
        assertEquals(listOf("#AABBCC", "#4A7DFF", "#FF7E5F", "#AABBCC"), custom.gradientColors)
        assertEquals(listOf(0xAABBCC, 0x4A7DFF, 0xFF7E5F, 0xAABBCC), customBg.gradientPalette)
        assertEquals("自定义", customBg.gradientLabel)

        // 自定义但没有有效颜色：回退到「无渐变」，而不是一片黑。
        val emptyCustom = AppearanceSettings(
            gradientWallpaper = CUSTOM_GRADIENT_ID,
            gradientColors = listOf("nope"),
        ).normalized()
        assertEquals(null, emptyCustom.gradientWallpaper)
        assertTrue(!emptyCustom.background(false).hasGradientWallpaper)
        assertTrue(!emptyCustom.background(false).hasWallpaper)

        // 预设仍按枚举解析，自定义配色保留不影响预设生效。
        val preset = AppearanceSettings(
            gradientWallpaper = "aurora",
            gradientColors = listOf("#010203"),
        ).normalized()
        assertEquals(GradientWallpaper.AURORA.rgbColors, preset.background(false).gradientPalette)
        assertEquals(listOf("#010203"), preset.gradientColors)
        assertEquals("极光", preset.background(false).gradientLabel)
    }

    @Test
    fun gradientSpeedClampsAndMapsToTails() {
        assertEquals(90, AppearanceSettings(gradientSpeed = 1f).background(false).gradientTails())
        assertEquals(45, AppearanceSettings(gradientSpeed = 2f).background(false).gradientTails())
        assertEquals(30, AppearanceSettings(gradientSpeed = 3f).background(false).gradientTails())
        assertEquals(360, AppearanceSettings(gradientSpeed = 0.25f).background(false).gradientTails())
        assertEquals(360, AppearanceSettings(gradientSpeed = 0.01f).background(false).gradientTails())
        assertEquals(MAX_GRADIENT_SPEED, AppearanceSettings(gradientSpeed = 99f).normalized().gradientSpeed, 0f)
        assertEquals(MIN_GRADIENT_SPEED, AppearanceSettings(gradientSpeed = -1f).normalized().gradientSpeed, 0f)
        assertEquals(DEFAULT_GRADIENT_SPEED, AppearanceSettings(gradientSpeed = Float.NaN).normalized().gradientSpeed, 0f)
    }
}