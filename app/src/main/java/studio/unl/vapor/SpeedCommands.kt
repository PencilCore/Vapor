// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

/**
 * 加速模式·本地快指令（借鉴 Freefall / Opensky 的「本地指令不调模型」思路）：
 * 用户说出高确定性的短指令（滑动 / 返回 / 回桌面 / 打开某应用 / 再滑一次 / 截图）时，
 * 不经过大模型推理，直接调用 `display` 工具在后台虚拟屏上执行并本地自检，把一轮往返压到几十到几百毫秒。
 *
 * 设计原则：**只认高置信度的整句短指令**，任何带额外条件、复杂句式或可能指代不清的话都返回 null，
 * 交回正常模型流程处理，避免误触发。
 */
sealed interface SpeedCommand {
    /** 滑动屏幕；[label] 是给用户看的中文描述。 */
    data class Swipe(val direction: SwipeDirection, val label: String) : SpeedCommand

    /** 系统按键（BACK / HOME）。 */
    data class Key(val keyCode: Int, val label: String) : SpeedCommand

    /** 打开应用（[query] 为应用名，稍后由 AppResolver 解析成包名）。 */
    data class OpenApp(val query: String) : SpeedCommand

    /** 重复上一次滑动（本地记忆在 ChatViewModel 里）。 */
    data object RepeatSwipe : SpeedCommand

    /** 截取当前虚拟屏画面（直接附带截图给用户，不调模型）。 */
    data object Screenshot : SpeedCommand
}

enum class SwipeDirection {
    /** 手指向上划：内容往下滚，看下面的内容。 */
    FingerUp,

    /** 手指向下划：内容往上滚，回看上面的内容。 */
    FingerDown,

    /** 手指向左划：看右边一屏。 */
    FingerLeft,

    /** 手指向右划：看左边一屏。 */
    FingerRight,
}

object SpeedCommands {
    private const val KEYCODE_HOME = 3
    private const val KEYCODE_BACK = 4

    /** 整句最大长度：快指令都是短口令，过长的话多半是复杂需求，不走本地直通。 */
    private const val MAX_COMMAND_LENGTH = 24

    private val TRAILING_PUNCTUATION = Regex("[\\s。.!！~～,，、]+$")
    private val SPACES = Regex("\\s+")

    /** 可选的礼貌前缀 + 场景前缀（如「帮我」「在后台屏」）。 */
    private const val PREFIX = "(?:(?:请|帮我|帮忙|你|麻烦|用后台屏|在后台屏里?|后台屏|用虚拟屏|在虚拟屏里?|虚拟屏里?)\\s*)*"

    private val BACK_PATTERNS = listOf(
        Regex("^${PREFIX}(?:按|点)?(?:返回键?|后退|退回|返回上一页|返回一下|退一下|退出去?)$"),
        Regex("^${PREFIX}go\\s*back$"),
    )

    private val HOME_PATTERNS = listOf(
        Regex("^${PREFIX}(?:回|回到|返回)?(?:桌面|主屏|主屏幕|主页|首页|主界面)$"),
        Regex("^${PREFIX}回home$"),
        Regex("^${PREFIX}home$"),
    )

    private val SWIPE_UP_PATTERNS = listOf(
        // 「向下滑 / 往下滑 / 下滑 / 向下滚动 / 往下翻」= 看下面的内容 → 手指向上划
        Regex("^${PREFIX}(?:稍微|再|继续)?(?:向下|往下|下)(?:滑动?|滚动?|翻|滑一下|滑一点|翻一页|翻页|拉)(?:一下|一点|一屏|一页)?$"),
        Regex("^${PREFIX}(?:看|翻到|滑到|滚到)(?:下面|下方|下边|下一屏|下一段|后面|底部)$"),
    )

    private val SWIPE_DOWN_PATTERNS = listOf(
        // 「向上滑 / 往上滑 / 上滑 / 向上滚动 / 回顶部」= 回看上面的内容 → 手指向下划
        Regex("^${PREFIX}(?:稍微|再)?(?:向上|往上|上)(?:滑动?|滚动?|翻|滑一下|滑一点|翻一页|翻页|拉)(?:一下|一点|一屏|一页)?$"),
        Regex("^${PREFIX}(?:看|回|回到|翻到|滑到|滚到|拉到)(?:上面|上方|上边|上一屏|上一段|顶部|最上面)$"),
    )

    private val SWIPE_LEFT_PATTERNS = listOf(
        // 「向左滑 / 往左滑」= 看右边 → 手指向左划
        Regex("^${PREFIX}(?:稍微|再)?(?:向左|往左|左)(?:滑动?|滑一下|划|划一下|翻|翻一页)(?:一下|一点)?$"),
        Regex("^${PREFIX}(?:看|翻到|滑到)(?:右边|右侧|下一张|下一屏|下一页)$"),
        Regex("^${PREFIX}(?:下一张|下一页)$"),
    )

    private val SWIPE_RIGHT_PATTERNS = listOf(
        Regex("^${PREFIX}(?:稍微|再)?(?:向右|往右|右)(?:滑动?|滑一下|划|划一下|翻|翻一页)(?:一下|一点)?$"),
        Regex("^${PREFIX}(?:看|翻到|滑到)(?:左边|左侧|上一张|上一屏|上一页)$"),
        Regex("^${PREFIX}(?:上一张|上一页)$"),
    )

    private val REPEAT_SWIPE_PATTERNS = listOf(
        Regex("^${PREFIX}(?:再|继续)(?:滑|翻|滚|往下|向下|往下看|往下翻|往下滑|滑一下|滑一次|来回)(?:一下|一次|一点|一屏|一页)?$"),
        Regex("^${PREFIX}(?:再|继续)?来(?:一下|一次)$"),
        Regex("^${PREFIX}多滑(?:一点|一些|一下)$"),
    )

    // 截图：整句只能是「截个图 / 截图 / 看看现在屏幕」这类单纯要画面的短口令；带「截图发给…」等额外动作不会整句匹配。
    private val SCREENSHOT_PATTERNS = listOf(
        Regex("^${PREFIX}(?:截个?图|截张图|截一下图|截个?屏|截一下屏|屏幕截图|截个屏幕|截一下屏幕|截个全屏|截取屏幕|截取画面|截取当前屏幕|截当前屏幕|截一下当前屏幕|截现在屏幕|截屏一下|截屏看看|看看截图)$"),
        Regex("^${PREFIX}(?:看一?下|看看|看|来一张|来张)(?:现在|当前|目前)?的?(?:屏幕|画面|屏)(?:截图|截屏|画面)?$"),
    )

    private val OPEN_APP_PATTERN = Regex(
        "^${PREFIX}(?:打开|启动|进入)(?:一下|下)?\\s*([A-Za-z0-9\\u4e00-\\u9fa5·.\\-]{1,16})$",
    )

    /** 解析一句用户输入；不是高置信度快指令时返回 null（交给正常模型流程）。 */
    fun parse(raw: String): SpeedCommand? {
        val text = raw.trim().replace(SPACES, " ").replace(TRAILING_PUNCTUATION, "")
        if (text.isEmpty() || text.length > MAX_COMMAND_LENGTH) return null
        val compact = text.replace(" ", "")
        if (compact.isEmpty()) return null
        val lower = compact.lowercase()

        if (BACK_PATTERNS.any { it.matches(lower) }) return SpeedCommand.Key(KEYCODE_BACK, "返回")
        if (HOME_PATTERNS.any { it.matches(lower) }) return SpeedCommand.Key(KEYCODE_HOME, "回桌面")
        if (SWIPE_UP_PATTERNS.any { it.matches(text) || it.matches(compact) }) {
            return SpeedCommand.Swipe(SwipeDirection.FingerUp, "向下滑（看下面）")
        }
        if (SWIPE_DOWN_PATTERNS.any { it.matches(text) || it.matches(compact) }) {
            return SpeedCommand.Swipe(SwipeDirection.FingerDown, "向上滑（看上面）")
        }
        if (SWIPE_LEFT_PATTERNS.any { it.matches(text) || it.matches(compact) }) {
            return SpeedCommand.Swipe(SwipeDirection.FingerLeft, "向左滑（看右边）")
        }
        if (SWIPE_RIGHT_PATTERNS.any { it.matches(text) || it.matches(compact) }) {
            return SpeedCommand.Swipe(SwipeDirection.FingerRight, "向右滑（看左边）")
        }
        if (REPEAT_SWIPE_PATTERNS.any { it.matches(text) || it.matches(compact) }) return SpeedCommand.RepeatSwipe
        if (SCREENSHOT_PATTERNS.any { it.matches(text) || it.matches(compact) }) return SpeedCommand.Screenshot

        // 打开应用：整句只能是「打开 + 一个应用名」，避免把「打开某应用搜一下…」这类复杂任务截胡。
        val open = OPEN_APP_PATTERN.matchEntire(compact) ?: return null
        val appQuery = open.groupValues[1].trim()
        if (appQuery.isEmpty()) return null
        // 明显是系统开关 / 非应用名的话术交回模型（如「打开蓝牙」「打开WiFi设置」）。
        if (NON_APP_TARGETS.any { appQuery.equals(it, ignoreCase = true) || appQuery.startsWith(it, ignoreCase = true) }) {
            return null
        }
        // 「打开某应用搜一下今天的新闻」「打开某应用给张三发消息」：带动作/句子成分的不是单纯打开应用，交回模型。
        if (INVALID_APP_QUERY_HINTS.any { appQuery.contains(it) }) return null
        return SpeedCommand.OpenApp(appQuery)
    }

    /** 出现这些词说明句子还包含额外动作/疑问/陈述成分，不是「打开某应用」的单纯指令。 */
    private val INVALID_APP_QUERY_HINTS = listOf(
        "然后", "搜一下", "搜索", "查一下", "查询", "看一下", "看看", "给", "发给", "发消息", "找一下",
        "下载", "安装", "卸载", "设置", "播放", "怎么", "什么", "为什么", "多少", "哪个", "哪里", "一下",
        "的", "了", "吗", "呢", "吧", "和", "跟", "把", "在", "是", "要", "想", "能", "帮", "请", "不用", "不要", "别",
    )

    private val NON_APP_TARGETS = listOf(
        "蓝牙", "wifi", "wi-fi", "热点", "飞行模式", "省电", "静音", "手电筒", "定位", "亮度", "音量",
        "设置", "相机", "文件", "相册", "日历", "时钟", "计算器", "浏览器", "网页", "链接", "网址", "应用", "app",
    )
}