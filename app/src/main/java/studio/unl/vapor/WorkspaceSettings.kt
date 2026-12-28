// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.runtime.Immutable
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import studio.unl.vapor.i18n.VaporI18n

/**
 * 内置浏览器的偏好搜索引擎：地址栏 / 起始页输入关键词，以及智能体 browser(action=search)
 * 都按它拼搜索结果页 URL。默认必应（与旧版行为一致）。
 */
enum class BrowserSearchEngine(val persisted: String) {
    BING("bing"),
    BAIDU("baidu"),
    GOOGLE("google"),
    DUCKDUCKGO("duckduckgo");

    val label: String
        get() = when (this) {
            BING -> VaporI18n.t("必应", "Bing")
            BAIDU -> VaporI18n.t("百度", "Baidu")
            GOOGLE -> "Google"
            DUCKDUCKGO -> "DuckDuckGo"
        }

    /** 用该搜索引擎拼关键词搜索的 URL。 */
    fun searchUrl(query: String): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return when (this) {
            BING -> "https://cn.bing.com/search?q=$encoded"
            BAIDU -> "https://www.baidu.com/s?wd=$encoded"
            GOOGLE -> "https://www.google.com/search?q=$encoded"
            DUCKDUCKGO -> "https://duckduckgo.com/?q=$encoded"
        }
    }

    companion object {
        val DEFAULT = BING

        fun fromPersisted(value: String?): BrowserSearchEngine =
            entries.firstOrNull { it.persisted == value?.trim()?.lowercase() } ?: DEFAULT
    }
}

/**
 * 工作台内置浏览器的设置（浏览器右下角「浏览器设置」与 设置 → 能力与性能 → 网络能力（浏览器） 共用同一份数据）：
 * - [enabled]：内置浏览器工具的总开关（默认开启；关闭后模型不再下发、也不能调用 `browser` 工具，工作台里的人工浏览器不受影响）；
 * - [userAgentMode]：User-Agent 预设（默认跟随系统 WebView / Android 手机 Chrome / 桌面版 Chrome / iPhone Safari / 自定义）；
 * - [customUserAgent]：自定义 UA（仅 [UA_CUSTOM] 生效；留空回退系统默认）；
 * - [defaultSize]：默认大小（WebView 文字缩放 textZoom 百分比，50–200，100 为标准）；
 * - [searchEngine]：偏好搜索引擎（地址栏 / 起始页搜索与智能体 browser(action=search) 共用）；
 * - [defaultDesktopSite]：默认访问方式（false = 手机版，true = 电脑版）；浏览器菜单里还可以按标签临时切换。
 */
@Immutable
@Serializable
data class BrowserSettings(
    val enabled: Boolean = true,
    val userAgentMode: String = UA_DEFAULT,
    val customUserAgent: String = "",
    val defaultSize: Int = DEFAULT_SIZE,
    val searchEngine: String = SEARCH_ENGINE_DEFAULT,
    val defaultDesktopSite: Boolean = false,
) {
    fun normalized(): BrowserSettings = copy(
        userAgentMode = if (userAgentMode in UA_MODES) userAgentMode else UA_DEFAULT,
        customUserAgent = customUserAgent.trim().take(MAX_UA_LENGTH),
        defaultSize = defaultSize.coerceIn(MIN_SIZE, MAX_SIZE),
        searchEngine = BrowserSearchEngine.fromPersisted(searchEngine).persisted,
    )

    /** 当前生效的搜索引擎。 */
    val activeSearchEngine: BrowserSearchEngine
        get() = BrowserSearchEngine.fromPersisted(searchEngine)

    /** 用偏好搜索引擎拼关键词搜索的 URL。 */
    fun searchUrl(query: String): String = activeSearchEngine.searchUrl(query)

    /** 当前生效的 UA 字符串；[systemUserAgent] 是系统 WebView 的默认 UA。 */
    fun resolveUserAgent(systemUserAgent: String): String = when (userAgentMode) {
        UA_ANDROID -> UA_ANDROID_VALUE
        UA_DESKTOP -> UA_DESKTOP_VALUE
        UA_IPHONE -> UA_IPHONE_VALUE
        UA_CUSTOM -> customUserAgent.trim().ifEmpty { systemUserAgent }
        else -> systemUserAgent
    }

    /**
     * 这个标签实际使用的 UA：按标签切到「电脑版访问」时强制桌面 UA（让网站返回电脑版页面）；
     * 手机版则沿用 [resolveUserAgent] 的 UA 预设。
     */
    fun effectiveUserAgent(systemUserAgent: String, desktopSite: Boolean): String =
        if (desktopSite) UA_DESKTOP_VALUE else resolveUserAgent(systemUserAgent)

    /** 当前 UA 预设名称（设置页 / 菜单里展示）。 */
    val userAgentLabel: String
        get() = when (userAgentMode) {
            UA_ANDROID -> VaporI18n.t("手机 Chrome", "Mobile Chrome")
            UA_DESKTOP -> VaporI18n.t("桌面版", "Desktop")
            UA_IPHONE -> "iPhone"
            UA_CUSTOM -> VaporI18n.t("自定义", "Custom")
            else -> VaporI18n.t("默认", "Default")
        }

    /** 设置入口右侧的摘要：`桌面版 · 100%`；默认访问方式为电脑版时前置 `电脑版 · ` 提示。 */
    val summaryLabel: String
        get() = if (defaultDesktopSite) {
            "${VaporI18n.t("电脑版", "Desktop")} · $userAgentLabel · $defaultSize%"
        } else {
            "$userAgentLabel · $defaultSize%"
        }

    companion object {
        const val UA_DEFAULT = "default"
        const val UA_ANDROID = "android"
        const val UA_DESKTOP = "desktop"
        const val UA_IPHONE = "iphone"
        const val UA_CUSTOM = "custom"

        /** 预设顺序与设置页分段页签一一对应。 */
        val UA_MODES: List<String> = listOf(UA_DEFAULT, UA_ANDROID, UA_DESKTOP, UA_IPHONE, UA_CUSTOM)

        const val DEFAULT_SIZE = 100
        const val MIN_SIZE = 50
        const val MAX_SIZE = 200
        const val MAX_UA_LENGTH = 512

        /** 默认搜索引擎的持久化 id（必应，兼容旧版硬编码行为）。 */
        const val SEARCH_ENGINE_DEFAULT = "bing"

        const val UA_ANDROID_VALUE =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val UA_DESKTOP_VALUE =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val UA_IPHONE_VALUE =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.6 Mobile/15E148 Safari/604.1"
    }
}

/**
 * 工作台终端（Android 终端 / Linux 沙盒共用）的设置：
 * - [fontSize]：xterm 字号（sp，9–22，步进 0.5，默认 12.5）；
 * - [lineHeight]：xterm 行高倍数（1.0–1.6，步进 0.02，默认 1.16）。
 */
@Immutable
@Serializable
data class TerminalSettings(
    val fontSize: Float = DEFAULT_FONT_SIZE,
    val lineHeight: Float = DEFAULT_LINE_HEIGHT,
) {
    fun normalized(): TerminalSettings = copy(
        fontSize = ((fontSize.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE) * 2f).roundToInt() / 2f),
        lineHeight = ((lineHeight.coerceIn(MIN_LINE_HEIGHT, MAX_LINE_HEIGHT) * 100f).roundToInt() / 100f),
    )

    /** 字号短标签：`12.5` / `13`。 */
    val fontSizeLabel: String
        get() = formatTerminalNumber(fontSize)

    /** 行高短标签：`1.16`。 */
    val lineHeightLabel: String
        get() = String.format(Locale.US, "%.2f", lineHeight)

    /** 设置入口右侧的摘要：`12.5 sp`。 */
    val summaryLabel: String get() = "$fontSizeLabel sp"

    companion object {
        const val DEFAULT_FONT_SIZE = 12.5f
        const val MIN_FONT_SIZE = 9f
        const val MAX_FONT_SIZE = 22f
        const val DEFAULT_LINE_HEIGHT = 1.16f
        const val MIN_LINE_HEIGHT = 1.0f
        const val MAX_LINE_HEIGHT = 1.6f
    }
}

/** 12.5 → "12.5"，13.0 → "13"（避免显示成 13.0）。 */
internal fun formatTerminalNumber(value: Float): String =
    if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()