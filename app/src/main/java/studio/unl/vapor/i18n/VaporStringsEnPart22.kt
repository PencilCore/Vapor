// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 英文词典 · 分块 22（新建页快捷二级菜单：状态摘要、倾向释义、空态与旧菜单欠翻译的文案）。 */
internal fun vEnExact22(): Map<String, String> = mapOf(
    // 菜单标题 / 开关 / 分组
    "网络搜索" to "Web search",
    "联网倾向" to "Network tendency",
    "搜索引擎" to "Search engine",
    "虚拟屏能力" to "Virtual screen",
    "屏幕倾向" to "Screen tendency",
    "工具能力" to "Tool access",
    "对话模式" to "Conversation mode",
    "预设人格" to "Preset personas",
    "角色扮演" to "Roleplay",
    // 开关状态（覆盖旧分块里过于书面 / 不准确的译法）
    "已开启" to "On",
    "已关闭" to "Off",
    // 状态摘要与禁用提示
    "工具能力未开启" to "Tool access is off",
    "虚拟屏已关闭" to "Virtual screen is off",
    "仅任务模式可用" to "Task mode only",
    "已关闭虚拟屏能力：模型只能在前台操作主屏" to "Virtual screen is off: the model can only operate the main screen in the foreground",
    "已关闭虚拟屏能力：当前为仅虚拟屏倾向，模型不会改在前台操作；请开启虚拟屏能力或切换倾向" to "Virtual screen is off and the tendency is virtual screen only: the model will not fall back to the foreground; turn on Virtual screen or switch the tendency",
    "先开启「工具能力」后才能使用屏幕操作" to "Turn on “Tool access” before using screen control",
    "聊天模式只下发下方开启的工具" to "Chat mode only sends the tools enabled below",
    "先开启「工具能力」后再打开经验库" to "Turn on “Tool access” first, then enable the Experience Bank",
    // 联网 / 屏幕倾向的一句话释义
    "优先用内置浏览器搜索、打开并阅读网页" to "Prefer the built-in browser to search, open and read pages",
    "由模型按需选择：查资料用联网搜索，需要交互时用浏览器" to "Let the model choose: web search for lookups, browser for interactive pages",
    "优先用联网搜索，需要点击、登录或看完整网页时再用浏览器" to "Prefer web search; use the browser only for clicking, login or full pages",
    "在后台虚拟屏里操作，不打断当前屏幕" to "Work in a background virtual screen without interrupting the current screen",
    "由模型按需选择，默认使用后台虚拟屏" to "Let the model choose; background virtual screen by default",
    "直接在真实主屏上操作，过程可见" to "Work directly on the real main screen, visible to you",
    // 倾向标签 / 二维开关
    "联网" to "Web",
    "前台" to "Foreground",
    "倾向" to "Prefer",
    "仅" to "Only",
    "倾向联网" to "Prefer web search",
    "倾向浏览器" to "Prefer browser",
    "仅联网" to "Web search only",
    "仅浏览器" to "Browser only",
    "倾向虚拟屏" to "Prefer virtual screen",
    "倾向前台" to "Prefer foreground",
    "仅虚拟屏" to "Virtual screen only",
    "仅前台" to "Foreground only",
    "只用内置浏览器，不调用联网搜索" to "Use only the built-in browser; never web search",
    "只用联网搜索，不调用内置浏览器" to "Use only web search; never the built-in browser",
    "只在后台虚拟屏里操作，不使用真实主屏" to "Operate only in the background virtual screen; never the real main screen",
    "只在真实主屏上操作，不使用虚拟屏" to "Operate only on the real main screen; never the virtual screen",
    // 经验库空态 / 知识库
    "完成任务后会自动提炼经验卡并保存在这里" to "Experience cards are distilled and saved here once tasks complete",
    "搜索知识标题与内容" to "Search knowledge titles and content",
    "已导入文件，正在后台解析并建立索引" to "File imported; parsing and indexing in the background",
    // 设置 → 显示与文字 → 思考过程（分档滑块）
    "思考过程" to "Reasoning",
    "默认展开方式" to "Default expansion",
    "全折叠" to "Collapsed",
    "思考时显示" to "Show while thinking",
    "仅显示阶段文本" to "Stage text only",
    "全显示" to "Always shown",
)

internal fun vEnPattern22(): List<Pair<String, String>> = listOf(
    "已开启 · {} · {}" to "On · {} · {}",
    "已开启 · 已启用 {} / {}" to "On · {} of {} enabled",
    "已开启 · 已选择 {} 项" to "On · {} selected",
    "已开启 · {}" to "On · {}",
    "已有 {} 条经验" to "{} experiences",
)