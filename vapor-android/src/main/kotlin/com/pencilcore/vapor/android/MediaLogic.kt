// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

/** 声音与亮度工具里不依赖 Android 的纯逻辑，便于 JVM 单测。 */
object MediaLogic {
    /** 与 MediaTools.streamByName 对应的音频流种类。 */
    enum class Stream { MUSIC, RING, ALARM, NOTIFICATION, CALL }

    /** 与 Settings.System.SCREEN_BRIGHTNESS_MODE 的取值保持一致。 */
    const val BRIGHTNESS_MODE_MANUAL = 0
    const val BRIGHTNESS_MODE_AUTO = 1

    private fun roundHalfUp(value: Double): Int = Math.round(value).toInt()

    /** 百分比（0-100）→ 音量档位（0..max）：四舍五入；百分比 > 0 时至少给 1 档，0% 才是 0。 */
    fun percentToIndex(percent: Int, max: Int): Int {
        if (max <= 0) return 0
        val p = percent.coerceIn(0, 100)
        if (p == 0) return 0
        return roundHalfUp(p * max / 100.0).coerceIn(1, max)
    }

    /** 音量档位（0..max）→ 百分比（0-100，四舍五入）。 */
    fun indexToPercent(index: Int, max: Int): Int {
        if (max <= 0) return 0
        return roundHalfUp(index.coerceIn(0, max) * 100.0 / max).coerceIn(0, 100)
    }

    /** 静音模式下系统会把铃声/通知流锁死为 0，其它流不受影响。 */
    fun lockedBySilentMode(stream: Stream): Boolean = stream == Stream.RING || stream == Stream.NOTIFICATION

    sealed class VolumeResult {
        data class Applied(val actual: Int, val max: Int) : VolumeResult()
        data class BlockedBySilentMode(val actual: Int, val max: Int) : VolumeResult()
        data class NotApplied(val actual: Int, val max: Int) : VolumeResult()
    }

    /**
     * 判定 set_volume 是否真的生效：回读档位必须等于目标档位。
     * 不相等且当前是静音模式下的铃声/通知流，归因为静音锁定；否则归因为其它系统策略（勿扰等）。
     */
    fun evaluateVolume(
        stream: Stream,
        requestedIndex: Int,
        actualIndex: Int,
        max: Int,
        ringerSilent: Boolean,
    ): VolumeResult = when {
        actualIndex == requestedIndex -> VolumeResult.Applied(actualIndex, max)
        ringerSilent && lockedBySilentMode(stream) -> VolumeResult.BlockedBySilentMode(actualIndex, max)
        else -> VolumeResult.NotApplied(actualIndex, max)
    }

    /** 亮度百分比（0-100）→ 0..255：四舍五入，0% 就是 0。 */
    fun brightnessFromPercent(percent: Int): Int =
        roundHalfUp(percent.coerceIn(0, 100) * 255 / 100.0).coerceIn(0, 255)

    enum class BrightnessResult { APPLIED, AUTO_MODE, MISMATCH, UNREADABLE }

    /** 判定 set_brightness 是否真的生效（回读 SCREEN_BRIGHTNESS 与亮度模式）。 */
    fun evaluateBrightness(requested: Int, stored: Int?, mode: Int?): BrightnessResult = when {
        stored == null || mode == null -> BrightnessResult.UNREADABLE
        mode == BRIGHTNESS_MODE_AUTO -> BrightnessResult.AUTO_MODE
        stored != requested -> BrightnessResult.MISMATCH
        else -> BrightnessResult.APPLIED
    }
}