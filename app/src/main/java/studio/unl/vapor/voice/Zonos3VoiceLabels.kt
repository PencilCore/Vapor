// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import studio.unl.vapor.i18n.VaporI18n

/**
 * ZONOS3-Mini 27 个内置音色的中文展示信息（名字 / 语种 / 性别 / 风格）与分组顺序。
 * 原始目录 [Zonos3ModelCatalog.VOICES] 只有英文 label，这里只做展示层映射，不参与模型请求。
 */
object Zonos3VoiceLabels {
    data class Info(
        val index: Int,
        /** 中文展示名。 */
        val name: String,
        /** 目录里的原始英文名（用于搜索与对照）。 */
        val alias: String,
        /** 语种代码：zh / en / fr / de / hi / it / ko / pt / es / te。 */
        val languageCode: String,
        val languageLabel: String,
        /** 女声 / 男声。 */
        val gender: String,
        /** 风格标签（活力、播音、ASMR 等，普通音色为「自然」）。 */
        val style: String,
    ) {
        val searchable: String = "$name $alias $languageLabel $gender $style".lowercase()
    }

    /** 按目录顺序（index 0..26）排列。 */
    val ALL: List<Info> = listOf(
        Info(0, "基利安", "Cillian", "en", "英语", "男声", "爱尔兰口音"),
        Info(1, "伊莫金", "Imogen", "en", "英语", "女声", "英式口音"),
        Info(2, "杰特", "Jett", "en", "英语", "男声", "活力"),
        Info(3, "莫甘娜", "Morgana", "en", "英语", "女声", "女巫风"),
        Info(4, "鲁珀特", "Rupert", "en", "英语", "男声", "英式口音"),
        Info(5, "樱", "Sakura", "en", "英语", "女声", "日系动漫"),
        Info(6, "萨凡纳", "Savannah", "en", "英语", "女声", "美式口音"),
        Info(7, "萨迪厄斯", "Thaddeus", "en", "英语", "男声", "播音腔"),
        Info(8, "薇洛", "Willow", "en", "英语", "女声", "助眠 ASMR"),
        Info(9, "怀亚特", "Wyatt", "en", "英语", "男声", "美式口音"),
        Info(10, "加斯帕尔", "Gaspard", "fr", "法语", "男声", "自然"),
        Info(11, "莉泽尔", "Liesel", "de", "德语", "女声", "自然"),
        Info(12, "沃尔夫冈", "Wolfgang", "de", "德语", "男声", "自然"),
        Info(13, "阿南亚", "Ananya", "hi", "印地语", "女声", "自然"),
        Info(14, "阿俊", "Arjun", "hi", "印地语", "男声", "自然"),
        Info(15, "吉内芙拉", "Ginevra", "it", "意大利语", "女声", "自然"),
        Info(16, "洛伦佐", "Lorenzo", "it", "意大利语", "男声", "自然"),
        Info(17, "敏俊", "Minjun", "ko", "韩语", "男声", "自然"),
        Info(18, "书妍", "Seoyeon", "ko", "韩语", "女声", "自然"),
        Info(19, "浩然", "Haoran", "zh", "中文", "男声", "活力"),
        Info(20, "梅琳", "Meilin", "zh", "中文", "女声", "活力"),
        Info(21, "莱昂诺尔", "Leonor", "pt", "葡萄牙语", "女声", "自然"),
        Info(22, "蒂亚戈", "Thiago", "pt", "葡萄牙语", "男声", "自然"),
        Info(23, "罗德里戈", "Rodrigo", "es", "西班牙语", "男声", "自然"),
        Info(24, "希梅娜", "Ximena", "es", "西班牙语", "女声", "自然"),
        Info(25, "柴坦尼亚", "Chaitanya", "te", "泰卢固语", "男声", "自然"),
        Info(26, "施拉维娅", "Sravya", "te", "泰卢固语", "女声", "自然"),
    )

    /** 列表分组顺序：中文优先，其余按目录出现顺序。 */
    val LANGUAGE_ORDER: List<String> = listOf("zh", "en", "ko", "fr", "de", "it", "pt", "es", "hi", "te")

    private val LANGUAGE_EN = mapOf(
        "zh" to "Chinese",
        "en" to "English",
        "ko" to "Korean",
        "fr" to "French",
        "de" to "German",
        "it" to "Italian",
        "pt" to "Portuguese",
        "es" to "Spanish",
        "hi" to "Hindi",
        "te" to "Telugu",
    )

    private val STYLE_EN = mapOf(
        "爱尔兰口音" to "Irish Accent",
        "英式口音" to "British Accent",
        "美式口音" to "American Accent",
        "活力" to "Lively",
        "女巫风" to "Witchy",
        "日系动漫" to "Anime",
        "播音腔" to "Broadcast",
        "助眠 ASMR" to "Sleep ASMR",
        "自然" to "Natural",
    )

    /** 界面展示名：中文界面显示中文名，英文界面直接使用目录里的英文名。 */
    fun displayName(info: Info): String = VaporI18n.t(info.name, info.alias)

    /** 中文界面显示「中文名 · 英文名」对照，英文界面只显示英文名，避免重复。 */
    fun displayNameWithAlias(info: Info): String = VaporI18n.t("${info.name} · ${info.alias}", info.alias)

    fun displayLanguage(info: Info): String =
        VaporI18n.t(info.languageLabel, LANGUAGE_EN[info.languageCode] ?: info.languageLabel)

    fun displayGender(info: Info): String =
        VaporI18n.t(info.gender, if (info.gender == "女声") "Female" else "Male")

    fun displayStyle(info: Info): String = VaporI18n.t(info.style, STYLE_EN[info.style] ?: info.style)

    /** 音色描述：语种 · 性别 · 风格。 */
    fun displaySummary(info: Info): String =
        "${displayLanguage(info)} · ${displayGender(info)} · ${displayStyle(info)}"

    fun localizedLanguageLabel(code: String): String =
        VaporI18n.t(languageLabel(code), LANGUAGE_EN[code] ?: "Other")

    private fun searchText(info: Info): String = buildString {
        append(info.searchable)
        LANGUAGE_EN[info.languageCode]?.let { append(' ').append(it) }
        STYLE_EN[info.style]?.let { append(' ').append(it) }
        append(' ').append(if (info.gender == "女声") "female" else "male")
    }.lowercase()

    fun info(index: Int): Info? = ALL.getOrNull(index)

    fun languageLabel(code: String): String = when (code) {
        "zh" -> "中文"
        "en" -> "英语"
        "ko" -> "韩语"
        "fr" -> "法语"
        "de" -> "德语"
        "it" -> "意大利语"
        "pt" -> "葡萄牙语"
        "es" -> "西班牙语"
        "hi" -> "印地语"
        "te" -> "泰卢固语"
        else -> "其他"
    }

    /** 搜索：空格分词，全部命中名字 / 英文名 / 语种 / 性别 / 风格之一。 */
    fun matches(info: Info, query: String): Boolean {
        val terms = query.trim().lowercase().split(' ', '　').filter { it.isNotEmpty() }
        if (terms.isEmpty()) return true
        val haystack = searchText(info)
        return terms.all { it in haystack }
    }

    /** 语种筛选：all / zh / en / other。 */
    fun matchesLanguage(info: Info, filter: String): Boolean = when (filter) {
        "zh" -> info.languageCode == "zh"
        "en" -> info.languageCode == "en"
        "other" -> info.languageCode != "zh" && info.languageCode != "en"
        else -> true
    }

    /** 性别筛选：all / F / M。 */
    fun matchesGender(info: Info, filter: String): Boolean = when (filter) {
        "F" -> info.gender == "女声"
        "M" -> info.gender == "男声"
        else -> true
    }

    /**
     * 音色选择页的试听短句：中文音色读中文，其余音色读英文。
     * （引擎当前按文本自动判定语种：假名→ja、汉字→cmn、其余→en_us。）
     */
    fun previewText(index: Int): String {
        val info = info(index) ?: return "你好呀，我是 Vapor。"
        return if (info.languageCode == "zh") {
            "你好呀，我是${info.name}，很高兴认识你。"
        } else {
            "Hi, I'm ${info.alias}."
        }
    }
}