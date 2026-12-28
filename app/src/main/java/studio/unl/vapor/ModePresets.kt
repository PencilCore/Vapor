// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

/**
 * 联网倾向：二维开关（方向 × 强度）+ 自动。
 * - 行（强度）：倾向 = 优先用该入口，必要时可回退另一入口；仅 = 只用该入口，不调用另一入口；
 * - 列（方向）：联网搜索（web_search / web_fetch）或内置浏览器（browser）；
 * - [AUTO] 不在矩阵里：由模型按需选择。
 *
 * [matrixRow] / [matrixColumn] 是二维开关里的坐标（行 0 = 倾向、1 = 仅；列 0 = 联网搜索、1 = 浏览器），AUTO 为 null。
 */
enum class NetworkTendency(
    val persisted: String,
    val label: String,
    val matrixRow: Int? = null,
    val matrixColumn: Int? = null,
) {
    WEB_SEARCH("web_search", "倾向联网", 0, 0),
    BROWSER("browser", "倾向浏览器", 0, 1),
    WEB_SEARCH_ONLY("web_search_only", "仅联网", 1, 0),
    BROWSER_ONLY("browser_only", "仅浏览器", 1, 1),
    AUTO("auto", "自动");

    /** 是否「仅」强度：只用选中的入口，不调用另一入口。 */
    val only: Boolean get() = matrixRow == 1

    /** 方向是否是联网搜索（倾向联网 / 仅联网）。 */
    val preferWebSearch: Boolean get() = matrixColumn == 0

    /** 方向是否是内置浏览器（倾向浏览器 / 仅浏览器）。 */
    val preferBrowser: Boolean get() = matrixColumn == 1

    companion object {
        val DEFAULT = AUTO

        fun fromPersisted(value: String?): NetworkTendency =
            entries.firstOrNull { it.persisted == value?.trim() } ?: DEFAULT

        /** 二维开关的四格，按「倾向行、仅行 × 联网搜索列、浏览器列」排列。 */
        val MATRIX: List<List<NetworkTendency>> = listOf(
            listOf(WEB_SEARCH, BROWSER),
            listOf(WEB_SEARCH_ONLY, BROWSER_ONLY),
        )
    }
}

/**
 * 屏幕倾向：二维开关（方向 × 强度）+ 自动。
 * - 行（强度）：倾向 = 优先用该入口，必要时可回退另一入口；仅 = 只用该入口，不调用另一入口；
 * - 列（方向）：后台虚拟屏（display）或真实主屏前台（foreground）；
 * - [AUTO] 不在矩阵里：由模型按需选择。
 */
enum class ScreenTendency(
    val persisted: String,
    val label: String,
    val matrixRow: Int? = null,
    val matrixColumn: Int? = null,
) {
    VIRTUAL("virtual", "倾向虚拟屏", 0, 0),
    FOREGROUND("foreground", "倾向前台", 0, 1),
    VIRTUAL_ONLY("virtual_only", "仅虚拟屏", 1, 0),
    FOREGROUND_ONLY("foreground_only", "仅前台", 1, 1),
    AUTO("auto", "自动");

    /** 是否「仅」强度：只用选中的入口，不调用另一入口。 */
    val only: Boolean get() = matrixRow == 1

    /** 方向是否是真实主屏前台（倾向前台 / 仅前台）。 */
    val preferForeground: Boolean get() = matrixColumn == 1

    companion object {
        val DEFAULT = AUTO

        fun fromPersisted(value: String?): ScreenTendency =
            entries.firstOrNull { it.persisted == value?.trim() } ?: DEFAULT

        /** 二维开关的四格，按「倾向行、仅行 × 虚拟屏列、前台列」排列。 */
        val MATRIX: List<List<ScreenTendency>> = listOf(
            listOf(VIRTUAL, FOREGROUND),
            listOf(VIRTUAL_ONLY, FOREGROUND_ONLY),
        )
    }
}

internal val VaporSettings.activeNetworkTendency: NetworkTendency
    get() = NetworkTendency.fromPersisted(networkTendency)

internal val VaporSettings.activeScreenTendency: ScreenTendency
    get() = ScreenTendency.fromPersisted(screenTendency)

/**
 * 某一种对话模式（聊天 / 任务）各自记住的开关快照：
 * - [toolsEnabled]：工具能力开关。任务模式开启 = 全部已启用工具；聊天模式开启 = 只下发「聊天模式工具」里选中的工具。
 * - [webSearchEnabled]：统一后的「联网」总开关（同时代表联网搜索与内置浏览器两组工具同开同关）。
 * - [screenTendency]：屏幕倾向（二维开关：倾向 / 仅 × 虚拟屏 / 前台，外加自动）。
 *
 * 两种模式各存一份：切换模式前把当前模式的快照写入，切过去后恢复目标模式的快照。
 * 还没存过快照的模式沿用当前实时设置（工具能力默认开启）。
 */
data class ModeSwitchMemory(
    val toolsEnabled: Boolean = true,
    val webSearchEnabled: Boolean = true,
    val screenTendency: ScreenTendency = ScreenTendency.DEFAULT,
) {
    /** 一行持久化串："工具能力:联网搜索:屏幕倾向"，例如 "1:1:virtual"（存 SharedPreferences）。 */
    fun encode(): String =
        "${if (toolsEnabled) 1 else 0}:${if (webSearchEnabled) 1 else 0}:${screenTendency.persisted}"

    companion object {
        /** 解析 [encode] 的持久化串；格式不对或屏幕倾向不认识时返回 null（当作还没记住，沿用实时设置）。 */
        fun decode(raw: String?): ModeSwitchMemory? {
            val parts = raw?.trim()?.split(':') ?: return null
            if (parts.size != 3) return null
            val tools = when (parts[0]) {
                "1" -> true
                "0" -> false
                else -> return null
            }
            val web = when (parts[1]) {
                "1" -> true
                "0" -> false
                else -> return null
            }
            val screen = ScreenTendency.entries.firstOrNull { it.persisted == parts[2] } ?: return null
            return ModeSwitchMemory(tools, web, screen)
        }
    }
}