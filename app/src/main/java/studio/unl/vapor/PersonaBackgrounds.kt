// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 一个人格的专属背景：深色 / 浅色两套，结构与全局外观背景（[AppearanceBackground]）完全一致
 * （图片 / 动态渐变 / 纯色、模糊、底色透明度都能单独调）。
 * 没在 [PersonaBackgrounds] 里登记过的人格跟随全局外观背景；登记过的人格按这里的配置显示。
 */
@Serializable
data class PersonaBackground(
    val dark: AppearanceBackground = AppearanceBackground(),
    val light: AppearanceBackground = AppearanceBackground(),
) {
    /** 按当前生效的深浅模式取对应背景配置。 */
    fun background(isLight: Boolean): AppearanceBackground = if (isLight) light else dark

    /** 只替换指定深浅模式的背景配置，另一套保持不变。 */
    fun withMode(isLight: Boolean, background: AppearanceBackground): PersonaBackground =
        if (isLight) copy(light = background) else copy(dark = background)

    fun normalized(): PersonaBackground = copy(dark = dark.normalized(), light = light.normalized())
}

/**
 * 人格专属背景的本地存档（SharedPreferences：vapor_persona_backgrounds）。
 * key = personaId（自定义人格 id 或 "preset:xxx"），value = 该人格的深色 / 浅色两套背景；
 * 没有条目 = 该人格跟随全局外观背景。只保存「已经单独设置过背景」的人格，删除人格时调用 [clear]。
 */
object PersonaBackgrounds {
    private const val PREFS_NAME = "vapor_persona_backgrounds"
    private const val KEY_BACKGROUNDS = "backgrounds_json"

    private val json = Json { ignoreUnknownKeys = true }
    private var prefs: SharedPreferences? = null
    private val state = mutableStateOf<Map<String, PersonaBackground>>(emptyMap())

    /** 所有人格专属背景（personaId → 背景）；Compose 读取它会随写入自动重组。 */
    val all: Map<String, PersonaBackground> get() = state.value

    /** 进程启动时装载（VaporApplication.onCreate，在备份恢复之后）。 */
    fun install(context: Context) {
        if (prefs != null) return
        val shared = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = shared
        state.value = runCatching {
            json.decodeFromString<Map<String, PersonaBackground>>(shared.getString(KEY_BACKGROUNDS, null).orEmpty())
        }.getOrDefault(emptyMap())
            .filterKeys { it.isNotBlank() }
            .mapValues { (_, background) -> background.normalized() }
    }

    /** 某人格的专属背景；null = 没有单独设置（跟随全局外观背景）。 */
    fun backgroundFor(personaId: String?): PersonaBackground? {
        val id = personaId?.trim().orEmpty()
        if (id.isEmpty()) return null
        return state.value[id]
    }

    /** 写入某人格的专属背景；传 null = 清除该人格的专属背景、恢复跟随全局。 */
    fun set(personaId: String, background: PersonaBackground?) {
        val id = personaId.trim()
        if (id.isEmpty()) return
        val next = state.value.toMutableMap()
        if (background == null) next.remove(id) else next[id] = background.normalized()
        state.value = next
        prefs?.edit()?.putString(KEY_BACKGROUNDS, json.encodeToString(next))?.apply()
    }

    /** 清除人格的专属背景（恢复跟随全局）。 */
    fun clear(personaId: String) = set(personaId, null)
}

/** 把人格专属背景套进外观配置（该人格没单独设置过背景时原样返回）；供独立浮层 / 虚拟屏页等按人格取背景复用。 */
fun AppearanceSettings.withPersonaBackground(personaId: String?, isLight: Boolean): AppearanceSettings {
    val personaBackground = PersonaBackgrounds.backgroundFor(personaId) ?: return this
    return withBackground(isLight, personaBackground.background(isLight))
}