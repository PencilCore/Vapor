// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

/**
 * 真实主屏前台工具（foreground）的纯逻辑：action 规范化、系统键映射、侧边栏/抽屉使用的屏幕边缘滑动起点。
 * 抽成对象便于单测，不依赖 Android 运行时。
 */
internal object ForegroundLogic {
    /** 前台工具支持的 action（规范名）。 */
    val ACTIONS = listOf(
        "open_app", "status", "ui", "screenshot",
        "tap", "double_tap", "click_text", "long_press", "swipe",
        "text", "clear", "key",
        "back", "home", "recents", "notifications", "quick_settings",
    )

    fun normalizeAction(raw: String?): String {
        val cleaned = raw?.trim()?.lowercase().orEmpty()
            .removePrefix("foreground_")
            .replace("_", "")
            .replace("-", "")
        return when (cleaned) {
            "openapp", "open", "launch", "start" -> "open_app"
            "status", "state", "info", "list", "ls" -> "status"
            "ui", "tree", "uitree", "read", "readscreen", "screen" -> "ui"
            "screenshot", "screencap", "shot" -> "screenshot"
            "tap", "tapxy", "clickxy", "clickcoord", "coordinate", "coordinates" -> "tap"
            "doubletap", "doubleclick", "taptwice", "tap2", "twotaps", "双击" -> "double_tap"
            "click", "clicktext", "clickbytext", "textclick" -> "click_text"
            "longpress", "press", "hold", "presslong" -> "long_press"
            "swipe", "swipescreen", "drag", "scroll", "drawer", "sidebar", "侧边栏", "抽屉" -> "swipe"
            "text", "input", "type", "settext", "inputtext", "sendtext" -> "text"
            "delete", "clear", "cleartext", "erase", "backspace", "删除", "清空" -> "clear"
            "key", "keyevent", "keycode" -> "key"
            "back", "goback", "返回" -> "back"
            "home", "gohome", "主页", "桌面" -> "home"
            "recents", "recent", "recentapps", "overview", "多任务" -> "recents"
            "notifications", "notification", "通知" -> "notifications"
            "quicksettings", "quicksetting", "quickpanel", "控制中心" -> "quick_settings"
            else -> cleaned
        }
    }

    /**
     * 屏幕边缘起点：侧边栏/抽屉通常必须从屏幕最边缘起手，否则会被应用当作普通滑动。
     * @return 规范化后的 left/right/top/bottom；空或非法返回 null。
     */
    fun normalizeEdge(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        "left", "l", "左", "左侧" -> "left"
        "right", "r", "右", "右侧" -> "right"
        "top", "up", "t", "上", "顶部" -> "top"
        "bottom", "down", "b", "下", "底部" -> "bottom"
        else -> null
    }

    /**
     * 计算 edge 模式的滑动起点（像素坐标）：
     * - left/right 用 y1（缺省屏幕垂直中点），x 固定贴边；
     * - top/bottom 用 x1（缺省屏幕水平中点），y 固定贴边。
     */
    fun edgeStart(
        edge: String,
        x1: Double?,
        y1: Double?,
        width: Int,
        height: Int,
    ): Pair<Float, Float> {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        return when (edge) {
            "left" -> 1f to (y1?.toFloat() ?: h / 2f).coerceIn(0f, h - 1f)
            "right" -> (w - 2f).coerceAtLeast(0f) to (y1?.toFloat() ?: h / 2f).coerceIn(0f, h - 1f)
            "top" -> (x1?.toFloat() ?: w / 2f).coerceIn(0f, w - 1f) to 1f
            else -> (x1?.toFloat() ?: w / 2f).coerceIn(0f, w - 1f) to (h - 2f).coerceAtLeast(0f)
        }
    }

    /** Android KeyEvent 码 → 无障碍全局动作；只支持系统级按键，文本输入请用 text。 */
    fun globalActionForKeyCode(code: Int?): String? = when (code) {
        4 -> "back"
        3 -> "home"
        187, 188 -> "recents"
        1 -> "notifications"
        else -> null
    }

    /**
     * 主屏当前状态的一句话描述（status / ui / screenshot 提示用）：
     * 熄屏时截屏是全黑的；锁屏时屏幕上是锁屏界面（时间、通知），不是某个应用的界面。
     */
    fun screenStateLabel(interactive: Boolean, keyguardLocked: Boolean): String = when {
        !interactive -> "已熄屏"
        keyguardLocked -> "锁屏界面（未解锁）"
        else -> "已亮屏·已解锁"
    }

    /** 截屏亮暗判定阈值（0–255 亮度）：低于它的采样点算「黑」。 */
    const val BLACK_FRAME_LUMINANCE = 12

    /** 系统设置里 Vapor 自己的无障碍（屏幕读取）服务页 / 「停止 Vapor 屏幕读取?」确认框的强特征。 */
    private val OWN_A11Y_MARKERS = listOf(
        "vapor屏幕读取",
        "vapor屏幕朗读",
        "停止vapor屏幕读取",
        "vapor屏幕阅读",
        "vaporscreenreading",
        "stopvaporscreen",
    )

    /**
     * 当前主屏前台是不是「系统设置里的 Vapor 无障碍服务页」（或停用它的确认框）。
     *
     * Android 11 上这个页面是一个开关：已经开启时再点一下就是「关掉」，旁边还有一个「停止 Vapor 屏幕读取?」确认框，
     * 模型想「打开无障碍」时很容易反而把 Vapor 自己的屏幕读取关掉（系统随后把服务标成 crashed / accessibility_enabled=0）。
     * 所以这类页面必须硬性拒绝 Agent 点击，让模型改用工具自带的自动恢复或交给用户手动处理。
     */
    fun isOwnAccessibilitySettings(fgPackage: String?, screenText: String): Boolean {
        val pkg = fgPackage?.trim()?.lowercase().orEmpty()
        if (!pkg.contains("setting")) return false
        val compact = screenText.replace(Regex("\\s+"), "").lowercase()
        if (OWN_A11Y_MARKERS.any { compact.contains(it) }) return true
        // 英文/其他语言界面兜底：设置页 + 同时出现 Vapor 与无障碍开关相关字样。
        val hasVapor = compact.contains("vapor")
        val hasA11y = compact.contains("无障碍") || compact.contains("accessibility") || compact.contains("屏幕读取")
        val hasToggle = compact.contains("开启") || compact.contains("关闭") || compact.contains("允许") ||
            compact.contains("turnon") || compact.contains("turnoff") || compact.contains("allow") || compact.contains("stop")
        return hasVapor && hasA11y && hasToggle
    }

    /**
     * 主屏读屏结果归属校验：界面树里的活动窗口 [dumpPackage] 和前台记录 [expectedPackage] 对不上时返回给模型看的提示；
     * 对得上（或任一方为空、无法判断）返回 null。
     *
     * 典型故障：把应用「移交主屏」后主屏真正在前台的仍是 Vapor 自己（用户正在对话页），
     * 但前台包名记录还停留在目标应用 → 读回来的界面树其实是 Vapor 自己的界面，模型会把它当成目标应用去点。
     */
    fun foregroundTreeMismatchNote(expectedPackage: String?, dumpPackage: String, ownPackage: String): String? {
        val expected = expectedPackage?.trim().orEmpty()
        val actual = dumpPackage.trim()
        if (expected.isEmpty() || actual.isEmpty() || actual == expected) return null
        return if (actual == ownPackage) {
            "⚠️ 读屏结果对不上：界面树里的活动窗口其实是 Vapor 自己（不是 $expected）——主屏现在真正显示的是 Vapor 的界面，" +
                "这棵树不能当作 $expected 的界面来点（照这里的坐标点下去只会点到 Vapor）。" +
                "兜底：先 foreground(action=\"open_app\", package=\"$expected\") 把 $expected 重新拉到主屏前台后再读屏；" +
                "若仍读不到，改用 display 后台虚拟屏，或如实告知用户主屏被 Vapor 挡住、需要用户手动切到 $expected。"
        } else {
            "⚠️ 读屏结果对不上：界面树属于 $actual，而主屏前台记录是 $expected；下面这棵树是 $actual 的界面，不要把它当成 $expected 来操作。"
        }
    }

    /** 命中 [isOwnAccessibilitySettings] 时的停机文案：阻止 Agent 点开关，并给出正确的恢复路径。 */
    const val ACCESSIBILITY_SETTINGS_HALT =
        "已拦截：当前是系统设置里 Vapor 自己的无障碍（屏幕读取）服务页 / 停用确认框，Agent 不能操作这里的任何开关" +
            "（已经开启时再点一次就会把 Vapor 的屏幕读取关掉）。" +
            "无障碍掉线时前台工具会自动用 Root 重启服务；如果仍未恢复，请让用户手动去 设置 → 无障碍 → Vapor 屏幕读取 关开一次，" +
            "不要自己再点这个页面，也不要用其他工具绕过。"

    /**
     * 判断一组采样像素（ARGB）是否是「全黑帧」：所有采样点亮度都低于 [threshold]。
     * 用于识别息屏 / 受保护界面截出来的黑图，避免把一张全黑截图交给模型让它「看图读字」。
     */
    fun isNearlyBlack(argbSamples: IntArray, threshold: Int = BLACK_FRAME_LUMINANCE): Boolean {
        if (argbSamples.isEmpty()) return false
        return argbSamples.all { p ->
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            lum < threshold
        }
    }
}