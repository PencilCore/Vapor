// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** 界面语言选项：跟随系统 / 简体中文 / 繁體中文 / 日本語 / 한국어 / Español / English。 */
enum class VaporLanguage(val id: String, val labelZh: String, val labelEn: String) {
    SYSTEM("system", "跟随系统", "Follow system"),
    ZH("zh", "简体中文", "简体中文"),
    ZH_HANT("zh-Hant", "繁體中文", "繁體中文"),
    JA("ja", "日本語", "日本語"),
    KO("ko", "한국어", "한국어"),
    ES("es", "Español", "Español"),
    EN("en", "English", "English"),
    ;

    /** 当前界面语言下该选项的显示名称（非「跟随系统」的选项用各语言母语名，方便任何界面下辨认）。 */
    fun optionLabel(): String = if (this == SYSTEM) VaporI18n.t(labelZh, labelEn) else labelZh

    companion object {
        fun fromId(id: String?): VaporLanguage = entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

/**
 * 轻量应用内 i18n 引擎：
 * - 语言选择持久化在 SharedPreferences（vapor_i18n/language），Compose 状态驱动重组；
 * - 界面文字统一在渲染层（[studio.unl.vapor.ui.components.VaporText]）通过 [localize] 按当前语言查词典：
 *   中文原文 → 目标语言译文；新语言查不到时回退英文，英文也查不到（动态内容、用户输入、未收录文案）
 *   原样返回中文，不会破坏原文；
 * - 非渲染层（Toast、通知等）用 [localize] / [t] 显式取文案。
 */
object VaporI18n {
    private const val PREFS_NAME = "vapor_i18n"
    private const val KEY_LANGUAGE = "language"

    @Volatile
    private var appContext: Context? = null

    /** 当前选择的语言（Compose 状态：切换后读取它的界面自动重组）。 */
    var language by mutableStateOf(VaporLanguage.SYSTEM)
        private set

    /** 实际生效的界面语言：SYSTEM 时按系统 locale 解析（简中 / 繁中 / 日 / 韩 / 西 / 英）。 */
    val effectiveLanguage: VaporLanguage
        get() = when (val selected = language) {
            VaporLanguage.SYSTEM -> resolveSystemLanguage()
            else -> selected
        }

    /** 进程启动时（VaporApplication.onCreate）装载已保存的语言。 */
    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val saved = runCatching {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_LANGUAGE, null)
        }.getOrNull()
        language = VaporLanguage.fromId(saved)
        clearCache()
    }

    /** 切换界面语言并持久化；立即生效（Compose 读取 [language] 的界面会重组）。 */
    fun selectLanguage(value: VaporLanguage) {
        if (language == value) return
        language = value
        clearCache()
        appContext?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LANGUAGE, value.id)
                    .apply()
            }
        }
    }

    /** 当前是否英文界面：仅选 English 或跟随系统且系统语言不是中 / 日 / 韩 / 西时成立。 */
    fun isEnglish(): Boolean = effectiveLanguage == VaporLanguage.EN

    /** 当前是否中文界面（简体或繁体）。 */
    fun isChinese(): Boolean = when (effectiveLanguage) {
        VaporLanguage.ZH, VaporLanguage.ZH_HANT -> true
        else -> false
    }

    /** Compose 文本排版用的 locale 标签（影响断行规则、字体回退与标点字形）。 */
    val localeTag: String
        get() = when (effectiveLanguage) {
            VaporLanguage.ZH -> "zh-Hans-CN"
            VaporLanguage.ZH_HANT -> "zh-Hant-TW"
            VaporLanguage.JA -> "ja-JP"
            VaporLanguage.KO -> "ko-KR"
            VaporLanguage.ES -> "es-ES"
            VaporLanguage.EN, VaporLanguage.SYSTEM -> "en-US"
        }

    /** 跟随系统时按系统 locale 选择语言：繁体中文地区（台 / 港 / 澳或 Hant 脚本）用繁體中文，其余外语默认英文。 */
    private fun resolveSystemLanguage(): VaporLanguage {
        val locale = Locale.getDefault()
        val lang = locale.language.lowercase(Locale.ROOT)
        return when (lang) {
            "zh" -> {
                val script = locale.script
                val country = locale.country.uppercase(Locale.ROOT)
                if (script.equals("Hant", ignoreCase = true) || country == "TW" || country == "HK" || country == "MO") {
                    VaporLanguage.ZH_HANT
                } else {
                    VaporLanguage.ZH
                }
            }
            "ja" -> VaporLanguage.JA
            "ko" -> VaporLanguage.KO
            "es" -> VaporLanguage.ES
            else -> VaporLanguage.EN
        }
    }

    /**
     * 运行时取文案：简体中文直接取中文、英文取英文；
     * 繁中 / 日 / 韩 / 西按中文原文查词典（先精确匹配再模板匹配），查不到回退英文。
     */
    fun t(zh: String, en: String): String = when (effectiveLanguage) {
        VaporLanguage.ZH -> zh
        VaporLanguage.EN -> en
        else -> translate(zh) ?: en
    }

    /**
     * 渲染层入口：按当前界面语言查词典（先精确匹配，再模板匹配）；
     * 新语言查不到时回退英文，仍查不到原样返回；简体中文直接返回原文（零开销快速路径）。
     */
    fun localize(text: String): String {
        if (text.isEmpty()) return text
        val lang = effectiveLanguage
        if (lang == VaporLanguage.ZH) return text
        if (lang != cachedFor) {
            // SYSTEM 模式下系统 locale 变化（或语言切换）时，旧语言的缓存必须作废。
            synchronized(this) {
                if (lang != cachedFor) {
                    clearCache()
                    cachedFor = lang
                }
            }
        }
        exactCache[text]?.let { return it }
        val translated = if (lang == VaporLanguage.EN) {
            VaporStringsEn.translate(text)
        } else {
            translate(text) ?: VaporStringsEn.translate(text)
        }
        val result = translated ?: text
        // 命中 / 未命中（回退原文）都缓存；超长动态文本不进缓存，避免把缓存冲掉。
        cachePut(text, result)
        return result
    }

    /** 查当前语言（非简中 / 非英文）的词典，未命中返回 null。 */
    private fun translate(text: String): String? = when (effectiveLanguage) {
        VaporLanguage.ZH_HANT -> VaporStringsZhHant.translate(text)
        VaporLanguage.JA -> VaporStringsJa.translate(text)
        VaporLanguage.KO -> VaporStringsKo.translate(text)
        VaporLanguage.ES -> VaporStringsEs.translate(text)
        VaporLanguage.ZH, VaporLanguage.EN, VaporLanguage.SYSTEM -> null
    }

    // ---- 词典匹配缓存（语言切换时清空） ----

    private val exactCache = ConcurrentHashMap<String, String>()
    @Volatile
    private var cachedFor: VaporLanguage? = null
    private const val MAX_CACHE_ENTRIES = 8192
    private const val MAX_CACHEABLE_LENGTH = 120

    internal fun cachePut(text: String, result: String) {
        if (text.length > MAX_CACHEABLE_LENGTH) return
        if (exactCache.size >= MAX_CACHE_ENTRIES) exactCache.clear()
        exactCache[text] = result
    }

    internal fun clearCache() {
        exactCache.clear()
        cachedFor = null
        VaporStringsEn.resetCompiled()
        VaporStringsZhHant.resetCompiled()
        VaporStringsJa.resetCompiled()
        VaporStringsKo.resetCompiled()
        VaporStringsEs.resetCompiled()
    }
}