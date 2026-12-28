// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** MediaLogic：音量/亮度百分比换算与回读判定的纯 JVM 测试。 */
class MediaLogicTest {
    // ---------- 音量百分比 → 档位 ----------

    @Test
    fun percentToIndexRoundsAndNeverDropsPositivePercentToZero() {
        // 铃声流常见 max=16：50% 必须是 8（之前被系统静音压成 0 的正是这个请求）
        assertEquals(8, MediaLogic.percentToIndex(50, 16))
        assertEquals(0, MediaLogic.percentToIndex(0, 16))
        assertEquals(16, MediaLogic.percentToIndex(100, 16))
        // 1% 四舍五入为 0 档会让用户以为没生效，>0 的百分比至少给 1 档
        assertEquals(1, MediaLogic.percentToIndex(1, 16))
        // 33% * 16 = 5.28 → 5；45% * 10 = 4.5 → 5（四舍五入，不是截断）
        assertEquals(5, MediaLogic.percentToIndex(33, 16))
        assertEquals(5, MediaLogic.percentToIndex(45, 10))
        // 媒体流 max=160：50% → 80
        assertEquals(80, MediaLogic.percentToIndex(50, 160))
        // 非法/越界输入
        assertEquals(0, MediaLogic.percentToIndex(150, 0))
        assertEquals(16, MediaLogic.percentToIndex(150, 16))
        assertEquals(0, MediaLogic.percentToIndex(-5, 16))
    }

    @Test
    fun indexToPercentRoundsToNearestInteger() {
        assertEquals(50, MediaLogic.indexToPercent(8, 16))
        assertEquals(0, MediaLogic.indexToPercent(0, 16))
        assertEquals(100, MediaLogic.indexToPercent(16, 16))
        assertEquals(100, MediaLogic.indexToPercent(9, 9))
        assertEquals(1, MediaLogic.indexToPercent(2, 160))
        assertEquals(0, MediaLogic.indexToPercent(3, 0))
    }

    // ---------- 静音模式判定 ----------

    @Test
    fun silentModeLocksRingAndNotificationStreamsOnly() {
        assertTrue(MediaLogic.lockedBySilentMode(MediaLogic.Stream.RING))
        assertTrue(MediaLogic.lockedBySilentMode(MediaLogic.Stream.NOTIFICATION))
        assertFalse(MediaLogic.lockedBySilentMode(MediaLogic.Stream.MUSIC))
        assertFalse(MediaLogic.lockedBySilentMode(MediaLogic.Stream.ALARM))
        assertFalse(MediaLogic.lockedBySilentMode(MediaLogic.Stream.CALL))
    }

    // ---------- set_volume 回读判定 ----------

    @Test
    fun evaluateVolumeAppliedWhenReadbackMatchesRequest() {
        val r = MediaLogic.evaluateVolume(MediaLogic.Stream.RING, 8, 8, 16, ringerSilent = false)
        assertEquals(MediaLogic.VolumeResult.Applied(8, 16), r)
    }

    @Test
    fun evaluateVolumeReportsSilentBlockInsteadOfFakeSuccess() {
        // 复现场景：静音模式下请求 50%（8/16），系统回读 0/16
        val r = MediaLogic.evaluateVolume(MediaLogic.Stream.RING, 8, 0, 16, ringerSilent = true)
        assertEquals(MediaLogic.VolumeResult.BlockedBySilentMode(0, 16), r)
        // 目标本来就是 0 档时算生效
        val zero = MediaLogic.evaluateVolume(MediaLogic.Stream.RING, 0, 0, 16, ringerSilent = true)
        assertEquals(MediaLogic.VolumeResult.Applied(0, 16), zero)
    }

    @Test
    fun evaluateVolumeReportsNotAppliedForOtherStreamsOrWhenNotSilent() {
        // 静音模式不影响媒体流；回读不一致只能归因为系统策略
        val music = MediaLogic.evaluateVolume(MediaLogic.Stream.MUSIC, 80, 40, 160, ringerSilent = true)
        assertEquals(MediaLogic.VolumeResult.NotApplied(40, 160), music)
        // 非静音时铃声没设上（例如被勿扰覆盖）
        val ring = MediaLogic.evaluateVolume(MediaLogic.Stream.RING, 8, 0, 16, ringerSilent = false)
        assertEquals(MediaLogic.VolumeResult.NotApplied(0, 16), ring)
    }

    // ---------- 亮度百分比与回读判定 ----------

    @Test
    fun brightnessFromPercentRoundsAndAllowsZero() {
        assertEquals(0, MediaLogic.brightnessFromPercent(0))
        assertEquals(255, MediaLogic.brightnessFromPercent(100))
        assertEquals(128, MediaLogic.brightnessFromPercent(50))
        assertEquals(3, MediaLogic.brightnessFromPercent(1))
        assertEquals(0, MediaLogic.brightnessFromPercent(-10))
        assertEquals(255, MediaLogic.brightnessFromPercent(120))
    }

    @Test
    fun evaluateBrightnessDetectsAutoModeAndMismatch() {
        assertEquals(
            MediaLogic.BrightnessResult.APPLIED,
            MediaLogic.evaluateBrightness(128, 128, MediaLogic.BRIGHTNESS_MODE_MANUAL),
        )
        assertEquals(
            MediaLogic.BrightnessResult.AUTO_MODE,
            MediaLogic.evaluateBrightness(128, 128, MediaLogic.BRIGHTNESS_MODE_AUTO),
        )
        assertEquals(
            MediaLogic.BrightnessResult.MISMATCH,
            MediaLogic.evaluateBrightness(128, 100, MediaLogic.BRIGHTNESS_MODE_MANUAL),
        )
        assertEquals(
            MediaLogic.BrightnessResult.UNREADABLE,
            MediaLogic.evaluateBrightness(128, null, MediaLogic.BRIGHTNESS_MODE_MANUAL),
        )
        assertEquals(
            MediaLogic.BrightnessResult.UNREADABLE,
            MediaLogic.evaluateBrightness(128, 128, null),
        )
    }
}