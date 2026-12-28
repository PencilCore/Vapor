// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class HapticFeedbackSettings(
    val enabled: Boolean = true,
    val outputPulse: Boolean = true,
    val beat: HapticBeat = HapticBeat.CHAR,
    val strength: HapticStrength = HapticStrength.MEDIUM,
    val accent: Boolean = true,
    val finishCue: Boolean = true,
    val motor: HapticMotor = HapticMotor.LINEAR,
)

/** 跟字密度。字距越短越接近机械打字，越长越舒缓。 */
@Serializable
enum class HapticBeat(val label: String) {
    CHAR("跟字"),
    SOFT("舒缓"),
    PUNCTUATION("仅标点"),
}

@Serializable
enum class HapticStrength(val label: String) {
    LIGHT("轻"),
    MEDIUM("中"),
    STRONG("重"),
}

/** 马达类型决定走合成基元还是固定时长脉冲。 */
@Serializable
enum class HapticMotor(val label: String) {
    LINEAR("线性马达（LRA）"),
    ECCENTRIC("转子马达（ERM）"),
}

class HapticSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("vapor_haptic", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): HapticFeedbackSettings {
        val raw = prefs.getString(KEY, null) ?: return HapticFeedbackSettings()
        return runCatching { json.decodeFromString<HapticFeedbackSettings>(raw) }.getOrNull()
            ?: HapticFeedbackSettings()
    }

    fun save(settings: HapticFeedbackSettings) {
        prefs.edit().putString(KEY, json.encodeToString(settings)).apply()
    }

    private companion object {
        const val KEY = "haptic_json"
    }
}
