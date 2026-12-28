// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnotationReadabilityTest {
    /** 用亮墨 / 深墨 + 底板合成后近似估算对比度（2.2 伽马近似）。 */
    private fun lightContrastAfterPlate(bgLuminance: Float, plateAlpha: Float): Float {
        val after = bgLuminance * (1f - plateAlpha).pow(2.2f)
        return (0.973f + 0.05f) / (after + 0.05f)
    }

    private fun darkContrastAfterPlate(bgLuminance: Float, plateAlpha: Float): Float {
        val lifted = (bgLuminance.pow(1f / 2.2f) * (1f - plateAlpha) + plateAlpha).pow(2.2f)
        return (lifted + 0.05f) / (0.0056f + 0.05f)
    }

    @Test
    fun relativeLuminanceMatchesWcagAnchors() {
        assertEquals(0f, relativeLuminance(0f, 0f, 0f), 0.0001f)
        assertEquals(1f, relativeLuminance(1f, 1f, 1f), 0.0001f)
        assertEquals(0.0056f, relativeLuminance(0x11 / 255f, 0x11 / 255f, 0x11 / 255f), 0.0005f)
    }

    @Test
    fun plainDarkBackgroundKeepsBaselineInk() {
        val pixels = IntArray(BackdropGridSize * BackdropGridSize) { 0x111111 }
        val sample = regionBackdrop(
            pixels = pixels,
            gridSize = BackdropGridSize,
            left = 0f,
            top = 0f,
            right = 1f,
            bottom = 1f,
            surfaceAlpha = 1f,
        )
        assertNotNull(sample)
        assertEquals(0.0056f, sample!!.meanLuminance, 0.0005f)
        assertEquals(0f, sample.busyness, 0.0001f)
        val ink = annotationInkFor(sample)
        assertEquals(AnnotationInk.Baseline, ink)
        assertTrue(!ink.adapted)
    }

    @Test
    fun opaqueSurfaceMakesAnyFrameBaselineDark() {
        // 页面底色不透明（无壁纸 / 透明度 0）：背景帧被底色完全盖住，亮墨最差对比度 18:1，维持默认墨色。
        val pixels = IntArray(BackdropGridSize * BackdropGridSize) { 0xFFFFFF }
        val sample = regionBackdrop(pixels, BackdropGridSize, 0.1f, 0.2f, 0.9f, 0.3f, surfaceAlpha = 1f)!!
        val ink = annotationInkFor(sample)
        assertEquals(AnnotationInk.Baseline, ink)
    }

    @Test
    fun brightTranslucentBackgroundSwitchesToDarkInk() {
        // 纯白壁纸 + 页面底色透明度拉满（α=0.5）：合成亮度约 0.24，白字只有 3.4:1，深墨胜出。
        val pixels = IntArray(BackdropGridSize * BackdropGridSize) { 0xFFFFFF }
        val sample = regionBackdrop(pixels, BackdropGridSize, 0.1f, 0.4f, 0.9f, 0.5f, surfaceAlpha = 0.5f)!!
        val expectedLum = relativeLuminance(
            0.5f + 0x11 / 255f * 0.5f,
            0.5f + 0x11 / 255f * 0.5f,
            0.5f + 0x11 / 255f * 0.5f,
        )
        assertEquals(expectedLum, sample.brightLuminance, 0.001f)
        val ink = annotationInkFor(sample, previousDarkInk = false)
        assertTrue("亮背景应改用深墨", ink.darkInk)
        assertTrue(ink.adapted)
        assertEquals(0f, ink.haloAlpha, 0.0001f)
        assertTrue("深墨补少量白底板后应达到目标对比度", darkContrastAfterPlate(sample.darkLuminance, ink.plateAlpha) >= 5.9f)
        assertTrue(ink.plateAlpha <= 0.6f)
    }

    @Test
    fun midBrightBackgroundKeepsLightInkWithDarkPlate() {
        // 中等偏亮（p90≈0.15）：白字 5.1:1 仍好于深墨 3.1:1，不换墨，改为按目标 6:1 反推最小黑底板。
        val sample = RegionBackdrop(meanLuminance = 0.14f, brightLuminance = 0.15f, darkLuminance = 0.12f, busyness = 0f)
        val ink = annotationInkFor(sample, previousDarkInk = false)
        assertTrue(!ink.darkInk)
        assertTrue(ink.plateAlpha >= 0.03f)
        assertTrue(ink.lift > 0f)
        assertTrue(lightContrastAfterPlate(sample.brightLuminance, ink.plateAlpha) >= 5.9f)
        assertEquals(0f, ink.haloAlpha, 0.0001f)
    }

    @Test
    fun busyBackgroundAddsHaloAndLiftWithoutCrossingGrayLimit() {
        val sample = RegionBackdrop(meanLuminance = 0.02f, brightLuminance = 0.03f, darkLuminance = 0.01f, busyness = 0.8f)
        val ink = annotationInkFor(sample, previousDarkInk = false)
        assertTrue(!ink.darkInk)
        assertTrue(ink.haloAlpha > 0.5f)
        assertTrue(ink.haloRadiusDp > 2.4f)
        assertTrue(ink.plateAlpha > 0f)
        assertTrue(ink.lift > 0f)
        assertTrue(ink.adapted)
    }

    @Test
    fun darkInkHysteresisStopsFlippingAtTheBoundary() {
        // 深墨对比度 3.9、亮墨 4.1：亮墨只领先约 5%，不到 15% 的滞回余量。
        val darkLum = 3.9f * 0.0556f - 0.05f
        val brightLum = (0.973f + 0.05f) / 4.1f - 0.05f
        val sample = RegionBackdrop(meanLuminance = 0.16f, brightLuminance = brightLum, darkLuminance = darkLum, busyness = 0f)
        assertTrue("上一次亮墨时不急着换深墨", !annotationInkFor(sample, previousDarkInk = false).darkInk)
        assertTrue("上一次深墨时也不急着换回亮墨", annotationInkFor(sample, previousDarkInk = true).darkInk)
    }

    @Test
    fun quantizedInkIsStableAcrossRepeatedQuantization() {
        val samples = listOf(
            RegionBackdrop(0.12f, 0.17f, 0.09f, 0.05f),
            RegionBackdrop(0.05f, 0.07f, 0.03f, 0.45f),
            RegionBackdrop(0.2f, 0.24f, 0.19f, 0.1f),
            RegionBackdrop(0.3f, 0.33f, 0.27f, 0.6f),
        )
        for (sample in samples) {
            val once = annotationInkFor(sample).quantized()
            val twice = once.quantized()
            assertEquals("量化后再量化不应再变化", once, twice)
            assertTrue(once.lift in 0f..1f && once.haloAlpha in 0f..0.82f && once.plateAlpha in 0f..0.72f)
        }
    }

    @Test
    fun regionSamplingOnlyLooksAtMarkedArea() {
        // 左半屏纯白、右半屏纯黑：只采左半边的标题区域应得到亮背景，只采右半边应得到暗背景。
        val n = BackdropGridSize
        val pixels = IntArray(n * n) { index ->
            if (index % n < n / 2) 0xFFFFFF else 0x000000
        }
        val left = regionBackdrop(pixels, n, 0.05f, 0.4f, 0.45f, 0.5f, surfaceAlpha = 0.5f, padCells = 0)!!
        val right = regionBackdrop(pixels, n, 0.55f, 0.4f, 0.95f, 0.5f, surfaceAlpha = 0.5f, padCells = 0)!!
        assertTrue("左半边应偏亮", left.brightLuminance > 0.2f)
        assertTrue("右半边应偏暗", right.brightLuminance < 0.01f)
        assertTrue(annotationInkFor(left).darkInk)
        assertTrue(!annotationInkFor(right).darkInk)
    }

    @Test
    fun regionOutsideViewportIsIgnored() {
        val pixels = IntArray(BackdropGridSize * BackdropGridSize) { 0xFFFFFF }
        assertNull(regionBackdrop(pixels, BackdropGridSize, 1.05f, 0.4f, 1.3f, 0.5f, surfaceAlpha = 0.5f))
        assertNull(regionBackdrop(pixels, BackdropGridSize, 0.1f, 0.4f, 0.1f, 0.5f, surfaceAlpha = 0.5f))
        assertNotNull(regionBackdrop(pixels, BackdropGridSize, 0.1f, 0.4f, 0.9f, 0.5f, surfaceAlpha = 0.5f))
    }
}