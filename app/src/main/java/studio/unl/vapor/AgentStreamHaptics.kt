// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.roundToInt
import kotlin.random.Random

class AgentStreamHaptics(context: Context) {

    /** 设备实际可用的触感通道，供设置页说明当前设备能给出什么效果。 */
    enum class Channel {
        /** 支持合成基元，脉冲最跟手。 */
        PRIMITIVES,

        /** 只能给固定时长的振幅脉冲 / 预定义效果。 */
        AMPLITUDE,

        /** 没有可用振动器。 */
        NONE,
    }

    private val appContext = context.applicationContext

    private val vibrator: Vibrator? = acquireVibrator(appContext)

    /** 是否支持自定义振动强度（振幅）。老式转子马达为 false，只能开关震动。 */
    private val hasAmplitude: Boolean = runCatching {
        vibrator?.hasAmplitudeControl() == true
    }.getOrDefault(false)

    private val tickSupported: Boolean = primitiveSupported(vibrator, VibrationEffect.Composition.PRIMITIVE_TICK)
    private val clickSupported: Boolean = primitiveSupported(vibrator, VibrationEffect.Composition.PRIMITIVE_CLICK)
    private val lowTickSupported: Boolean = primitiveSupported(vibrator, VibrationEffect.Composition.PRIMITIVE_LOW_TICK)

    /** API 30+ 才带使用场景属性（USAGE_TOUCH 能让系统按「触摸反馈」策略管理）；旧系统为 null。 */
    private val attributes: VibrationAttributes? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_TOUCH)
                .build()
        } else {
            null
        }

    private val random = Random(SystemClock.uptimeMillis())

    private var lastFeedUptime = 0L
    private var lastPulseUptime = 0L
    private var finished = true

    val channel: Channel
        get() = when {
            vibrator == null -> Channel.NONE
            tickSupported -> Channel.PRIMITIVES
            else -> Channel.AMPLITUDE
        }

    /**
     * 喂入本帧新显现的文本切片。切片可能包含多个字素，是否真正震动由节拍闸门决定。
     * 停顿超过 [RUN_BREAK_MS] 后再次喂入视为新的一轮输出，先给一次起手脉冲。
     */
    fun feed(text: CharSequence, settings: HapticFeedbackSettings) {
        if (text.isEmpty()) return
        if (!settings.enabled || !settings.outputPulse) {
            finished = true
            return
        }
        val vibrator = vibrator ?: return

        val now = SystemClock.uptimeMillis()
        val idleGap = now - lastFeedUptime
        lastFeedUptime = now

        if (finished || idleGap > RUN_BREAK_MS) {
            finished = false
            pulse(vibrator, Pulse.START, settings)
            lastPulseUptime = now
            return
        }

        if (now - lastPulseUptime < beatIntervalMillis(settings.beat)) return

        val strong = text.any { it in STRONG_PUNCTUATION }
        val soft = text.any { it in SOFT_PUNCTUATION }
        if (settings.beat == HapticBeat.PUNCTUATION && !strong && !soft) return

        lastPulseUptime = now
        pulse(
            vibrator = vibrator,
            pulse = when {
                settings.accent && strong -> Pulse.ACCENT_STRONG
                settings.accent && soft -> Pulse.ACCENT_SOFT
                else -> Pulse.CHAR
            },
            settings = settings,
        )
    }

    /** 一轮输出收尾：给一次比正文略重的结束脉冲，避免文字停了但手感突然消失。 */
    fun finish(settings: HapticFeedbackSettings) {
        if (finished) return
        finished = true
        if (!settings.enabled || !settings.finishCue) return
        val vibrator = vibrator ?: return
        // 文字早已停下才走到这里时不必再补一记，避免离开页面或切换会话时误触。
        if (SystemClock.uptimeMillis() - lastFeedUptime > FINISH_WINDOW_MS) return
        vibrate(vibrator, finishEffect(settings))
    }

    /** 页面销毁或切走时清空跨帧状态。 */
    fun cancel() {
        lastFeedUptime = 0L
        lastPulseUptime = 0L
        finished = true
    }

    /** 设置页试听：一串逐渐收紧的脉冲，听完即可判断强度与节奏是否符合预期。 */
    fun preview(settings: HapticFeedbackSettings) {
        val vibrator = vibrator ?: return
        vibrate(vibrator, previewEffect(settings))
    }

    /** 统一入口：API 30+ 带 UseCase 属性，旧系统直接 vibrate(effect)。失败静默，不让触感拖垮主流程。 */
    private fun vibrate(vibrator: Vibrator, effect: VibrationEffect) {
        runCatching {
            val attrs = attributes
            if (attrs != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                vibrator.vibrate(effect, attrs)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect)
            }
        }
    }

    private fun pulse(
        vibrator: Vibrator,
        pulse: Pulse,
        settings: HapticFeedbackSettings,
    ) {
        val strengthFactor = when (settings.strength) {
            HapticStrength.LIGHT -> 0.78f
            HapticStrength.MEDIUM -> 1f
            HapticStrength.STRONG -> 1.28f
        }
        val jitter = 0.94f + random.nextFloat() * 0.12f
        val scale = (pulse.amplitude * strengthFactor * jitter).coerceIn(0.08f, 1f)
        val effect = when {
            // 用户选了转子马达：只有时长和振幅都能自己控制的脉冲才不会被硬件抹平。
            settings.motor == HapticMotor.ECCENTRIC -> oneShot(pulse.duration(HapticMotor.ECCENTRIC), scale)
            // 支持合成基元（API 31+ 且马达上报支持）：最跟手的一档。
            tickSupported -> VibrationEffect.startComposition()
                .addPrimitive(pulse.primitiveId(lowTickSupported, clickSupported), scale)
                .compose()
            // 不支持基元：退回固定时长脉冲（振幅可控就带强度，不可控就用系统默认强度）。
            else -> oneShot(pulse.duration(HapticMotor.LINEAR), scale)
        }
        vibrate(vibrator, effect)
    }

    /** 全机型通用的基础脉冲：API 26+ 的 createOneShot，无振幅控制的马达会忽略振幅参数。 */
    private fun oneShot(durationMs: Long, scale: Float): VibrationEffect =
        VibrationEffect.createOneShot(
            durationMs,
            if (hasAmplitude) toAmplitude(scale) else VibrationEffect.DEFAULT_AMPLITUDE,
        )

    private fun finishEffect(settings: HapticFeedbackSettings): VibrationEffect {
        if (settings.motor != HapticMotor.ECCENTRIC) {
            if (tickSupported) {
                return VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.45f)
                    .addPrimitive(
                        VibrationEffect.Composition.PRIMITIVE_CLICK,
                        if (clickSupported) 0.85f else 0.7f,
                        FINISH_CLICK_DELAY_MILLIS,
                    )
                    .compose()
            }
            // 不支持基元：用「轻-重」两段波形代替双击效果，所有机型都能播放。
            return waveform(
                timings = longArrayOf(0L, 24L, 50L, 32L),
                amplitudes = intArrayOf(0, 130, 0, 220),
            )
        }
        return waveform(
            timings = longArrayOf(0L, 22L, 46L, 30L),
            amplitudes = intArrayOf(0, 140, 0, 210),
        )
    }

    private fun previewEffect(settings: HapticFeedbackSettings): VibrationEffect {
        val scale = when (settings.strength) {
            HapticStrength.LIGHT -> 0.32f
            HapticStrength.MEDIUM -> 0.46f
            HapticStrength.STRONG -> 0.62f
        }
        val stepMillis = beatIntervalMillis(settings.beat)
            .coerceAtLeast(PREVIEW_STEP_MIN_MILLIS)
            .toInt()
        if (!useOneShot(settings) && tickSupported) {
            val composition = VibrationEffect.startComposition()
            repeat(PREVIEW_PULSES) { index ->
                val grow = scale * (0.8f + index * 0.08f)
                composition.addPrimitive(
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                    grow.coerceAtMost(1f),
                    if (index == 0) 0 else stepMillis,
                )
            }
            return composition
                .addPrimitive(
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                    if (clickSupported) 0.8f else 0.7f,
                    stepMillis,
                )
                .compose()
        }
        val timings = LongArray(PREVIEW_PULSES * 2 + 1)
        val amplitudes = IntArray(PREVIEW_PULSES * 2 + 1)
        for (index in 0 until PREVIEW_PULSES) {
            timings[index * 2] = if (index == 0) 0L else stepMillis - PREVIEW_ON_MILLIS
            amplitudes[index * 2] = 0
            timings[index * 2 + 1] = PREVIEW_ON_MILLIS
            amplitudes[index * 2 + 1] = toAmplitude(scale)
        }
        timings[PREVIEW_PULSES * 2] = stepMillis - PREVIEW_ON_MILLIS
        amplitudes[PREVIEW_PULSES * 2] = 0
        return waveform(timings, amplitudes)
    }

    /** 有振幅控制时按振幅表播放；老马达只有开关两态，退回纯时长波形。 */
    private fun waveform(timings: LongArray, amplitudes: IntArray): VibrationEffect =
        if (hasAmplitude) {
            VibrationEffect.createWaveform(timings, amplitudes, -1)
        } else {
            VibrationEffect.createWaveform(timings, -1)
        }

    /**
     * 线性马达优先走合成基元；转子马达或基元不可用时退回固定时长脉冲，
     * 因为转子马达起停慢，基元的极短包络容易被硬件吞掉。
     */
    private fun useOneShot(settings: HapticFeedbackSettings): Boolean =
        settings.motor == HapticMotor.ECCENTRIC || !tickSupported

    private fun toAmplitude(scale: Float): Int =
        (scale * 255f).roundToInt().coerceIn(1, 255)

    private fun beatIntervalMillis(beat: HapticBeat): Long = when (beat) {
        HapticBeat.CHAR -> BEAT_CHAR_MILLIS
        HapticBeat.SOFT -> BEAT_SOFT_MILLIS
        HapticBeat.PUNCTUATION -> BEAT_PUNCTUATION_MILLIS
    }

    private enum class Pulse(val amplitude: Float) {
        START(0.40f),
        CHAR(0.38f),
        ACCENT_SOFT(0.50f),
        ACCENT_STRONG(0.62f),
        ;

        fun primitiveId(lowTickAvailable: Boolean, clickAvailable: Boolean): Int = when (this) {
            START -> if (lowTickAvailable) {
                VibrationEffect.Composition.PRIMITIVE_LOW_TICK
            } else {
                VibrationEffect.Composition.PRIMITIVE_TICK
            }

            ACCENT_STRONG -> if (clickAvailable) {
                VibrationEffect.Composition.PRIMITIVE_CLICK
            } else {
                VibrationEffect.Composition.PRIMITIVE_TICK
            }

            else -> VibrationEffect.Composition.PRIMITIVE_TICK
        }

        fun duration(motor: HapticMotor): Long {
            val linear = when (this) {
                START -> 18L
                CHAR -> 14L
                ACCENT_SOFT -> 20L
                ACCENT_STRONG -> 26L
            }
            return if (motor == HapticMotor.ECCENTRIC) (linear * 1.8f).toLong() else linear
        }
    }

    companion object {
        /** 字距：52ms 约 19Hz，接近 Grok 正文的手感。 */
        private const val BEAT_CHAR_MILLIS = 52L
        private const val BEAT_SOFT_MILLIS = 76L
        private const val BEAT_PUNCTUATION_MILLIS = 96L

        /** 两段输出之间的停顿阈值，超过即视为新一轮并补起手脉冲。 */
        private const val RUN_BREAK_MS = 900L

        /** 收尾脉冲只在文字刚停下时补，避免延迟回调误触。 */
        private const val FINISH_WINDOW_MS = 2_500L

        private const val FINISH_CLICK_DELAY_MILLIS = 70

        private const val PREVIEW_PULSES = 6
        private const val PREVIEW_STEP_MIN_MILLIS = 86L
        private const val PREVIEW_ON_MILLIS = 16L

        private val STRONG_PUNCTUATION = charArrayOf('。', '！', '？', '.', '!', '?', '；', ';')
        private val SOFT_PUNCTUATION = charArrayOf('，', '、', '：', ',', ':')

        /** 老系统（API < 31）没有 VibratorManager，回退旧的 VIBRATOR_SERVICE。 */
        @Suppress("DEPRECATION")
        private fun acquireVibrator(context: Context): Vibrator? {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            return vibrator?.takeIf { runCatching { it.hasVibrator() }.getOrDefault(false) }
        }

        /** 合成基元 API 31+ 才有；低版本和任何抛异常的机型一律视为不支持。 */
        private fun primitiveSupported(vibrator: Vibrator?, primitiveId: Int): Boolean {
            if (vibrator == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
            return runCatching {
                vibrator.arePrimitivesSupported(primitiveId).firstOrNull() == true
            }.getOrDefault(false)
        }
    }
}
