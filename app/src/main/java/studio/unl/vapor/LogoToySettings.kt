// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import studio.unl.vapor.ui.components.VaporLogoPreset
import studio.unl.vapor.ui.components.VaporLogoToyPresets
import studio.unl.vapor.ui.components.vaporLogoToyPreset

/**
 * 「我的 Vapor」小玩具的参数存档，字段与 `design/logo-studio.html` 的 DEFAULTS 一一对应
 * （也是聊天页 VaporLogoPreset 的完整参数集）。
 *
 * presetId 只决定「当前是哪套动作」与参数面板的 chip 选中态；一旦手动改滑条 / 捏合 / 随机，
 * 参数仍记在这套预设名下（同一 id 的实时改参走短过渡，手感跟手），下次进入玩具页原样恢复。
 * petWhale 是宠物系统的第一只宠物：DeepSeek 鲸鱼头饰，默认自动佩戴在云朵右上角。
 */
@Serializable
data class LogoToySettings(
    val presetId: String = "standard",
    /** 宠物：DeepSeek 鲸鱼头饰（常驻云朵右上角，压住一点云边）；默认自动佩戴。 */
    val petWhale: Boolean = true,
    val cloudSpin: Boolean = true,
    val cloudSpinPeriod: Float = 12f,
    val cloudSpinDir: Float = 1f,
    val rotAuto: Boolean = true,
    val rotPeriod: Float = 3.6f,
    val rotAmp: Float = 1f,
    val orbitTilt: Float = 22f,
    val orbitBend: Float = 48f,
    val ballAuto: Boolean = true,
    val ballPeriod: Float = 3.6f,
    val eyeGain: Float = 1f,
    val eyeShrink: Boolean = true,
    val eyeShrinkAmp: Float = 0.10f,
    val eyeShrinkRate: Float = 14f,
    val scale: Float = 1f,
    val breathe: Boolean = true,
    val breatheAmp: Float = 0.10f,
    val breatheRate: Float = 14f,
    val innerRatio: Float = 0.80f,
    val innerAnim: Boolean = false,
    val innerAmp: Float = 0.08f,
    val innerRate: Float = 10f,
    val ease: List<Float> = listOf(0.37f, 0f, 0.63f, 1f),
)

private val VALID_TOY_PRESET_IDS: Set<String> = VaporLogoToyPresets.map { it.id }.toSet()

private fun clampF(value: Float, lo: Float, hi: Float, fallback: Float): Float =
    if (value.isFinite()) value.coerceIn(lo, hi) else fallback

/** 越界 / NaN 一律收敛回合法范围（防止旧存档或异常输入把动画算崩）。 */
fun LogoToySettings.clamped(): LogoToySettings {
    val cleanEase = if (ease.size == 4 && ease.all { it.isFinite() }) {
        ease.map { it.coerceIn(0f, 1f) }
    } else {
        listOf(0.37f, 0f, 0.63f, 1f)
    }
    return LogoToySettings(
        presetId = if (presetId in VALID_TOY_PRESET_IDS) presetId else "standard",
        petWhale = petWhale,
        cloudSpin = cloudSpin,
        cloudSpinPeriod = clampF(cloudSpinPeriod, 0.4f, 60f, 12f),
        cloudSpinDir = if (cloudSpinDir < 0f) -1f else 1f,
        rotAuto = rotAuto,
        rotPeriod = clampF(rotPeriod, 0.3f, 30f, 3.6f),
        rotAmp = clampF(rotAmp, 0f, 2f, 1f),
        orbitTilt = clampF(orbitTilt, 0f, 90f, 22f),
        orbitBend = clampF(orbitBend, 0f, 150f, 48f),
        ballAuto = ballAuto,
        ballPeriod = clampF(ballPeriod, 0.3f, 30f, 3.6f),
        eyeGain = clampF(eyeGain, 0f, 2f, 1f),
        eyeShrink = eyeShrink,
        eyeShrinkAmp = clampF(eyeShrinkAmp, 0f, 0.9f, 0.1f),
        eyeShrinkRate = clampF(eyeShrinkRate, 1f, 300f, 14f),
        scale = clampF(scale, 0.2f, 1.25f, 1f),
        breathe = breathe,
        breatheAmp = clampF(breatheAmp, 0f, 0.9f, 0.1f),
        breatheRate = clampF(breatheRate, 1f, 300f, 14f),
        innerRatio = clampF(innerRatio, 0f, 1f, 0.8f),
        innerAnim = innerAnim,
        innerAmp = clampF(innerAmp, 0f, 1f, 0.08f),
        innerRate = clampF(innerRate, 1f, 240f, 10f),
        ease = cleanEase,
    )
}

/** 转成渲染器认识的预设：id / label 取自 chip 对应的那套预设，数值用存档里的实时参数。 */
internal fun LogoToySettings.toPreset(): VaporLogoPreset {
    val base = vaporLogoToyPreset(presetId)
    val e = ease.takeIf { it.size == 4 } ?: listOf(0.37f, 0f, 0.63f, 1f)
    return VaporLogoPreset(
        id = base.id,
        label = base.label,
        cloudSpin = cloudSpin,
        cloudSpinPeriod = cloudSpinPeriod,
        cloudSpinDir = cloudSpinDir,
        rotAuto = rotAuto,
        rotPeriod = rotPeriod,
        rotAmp = rotAmp,
        orbitTilt = orbitTilt,
        orbitBend = orbitBend,
        ballAuto = ballAuto,
        ballPeriod = ballPeriod,
        eyeGain = eyeGain,
        eyeShrink = eyeShrink,
        eyeShrinkAmp = eyeShrinkAmp,
        eyeShrinkRate = eyeShrinkRate,
        scale = scale,
        breathe = breathe,
        breatheAmp = breatheAmp,
        breatheRate = breatheRate,
        innerRatio = innerRatio,
        innerAnim = innerAnim,
        innerAmp = innerAmp,
        innerRate = innerRate,
        ease = floatArrayOf(e[0], e[1], e[2], e[3]),
    )
}

/** 用一套内置预设的初始数值覆盖当前存档（保留该预设的 id，供 chip 选中使用）。 */
internal fun LogoToySettings.withPreset(preset: VaporLogoPreset): LogoToySettings = LogoToySettings(
    presetId = preset.id,
    petWhale = petWhale,
    cloudSpin = preset.cloudSpin,
    cloudSpinPeriod = preset.cloudSpinPeriod,
    cloudSpinDir = preset.cloudSpinDir,
    rotAuto = preset.rotAuto,
    rotPeriod = preset.rotPeriod,
    rotAmp = preset.rotAmp,
    orbitTilt = preset.orbitTilt,
    orbitBend = preset.orbitBend,
    ballAuto = preset.ballAuto,
    ballPeriod = preset.ballPeriod,
    eyeGain = preset.eyeGain,
    eyeShrink = preset.eyeShrink,
    eyeShrinkAmp = preset.eyeShrinkAmp,
    eyeShrinkRate = preset.eyeShrinkRate,
    scale = preset.scale,
    breathe = preset.breathe,
    breatheAmp = preset.breatheAmp,
    breatheRate = preset.breatheRate,
    innerRatio = preset.innerRatio,
    innerAnim = preset.innerAnim,
    innerAmp = preset.innerAmp,
    innerRate = preset.innerRate,
    ease = preset.ease.toList(),
).clamped()

/** 小玩具参数的本机存档（SharedPreferences + JSON，独立于模型设置）。 */
class LogoToyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("vapor_logo_toy", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): LogoToySettings {
        val raw = prefs.getString(KEY, null) ?: return LogoToySettings()
        return runCatching { json.decodeFromString<LogoToySettings>(raw) }.getOrNull()?.clamped()
            ?: LogoToySettings()
    }

    fun save(settings: LogoToySettings) {
        prefs.edit().putString(KEY, json.encodeToString(settings.clamped())).apply()
    }

    private companion object {
        const val KEY = "toy_json"
    }
}