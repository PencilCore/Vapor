// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.KeyEvent
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import com.pencilcore.vapor.core.VisionCapability

/** 无障碍动作工具（6 个）：点击文字、坐标点击、滑动、输入文本、全局动作、截屏。 */
internal class AccessibilityTools(private val env: ToolEnv) {
    private val context = env.context

    /** 主屏前台是否就是 Vapor 自己：此时无障碍工具操作到的是 Vapor 自身界面，而不是虚拟屏里的 App。 */
    private suspend fun selfForeground(): Boolean =
        VaporAccessibilityService.foregroundPackage() == context.packageName

    /** 低版本 Android（API < 34）没有后台虚拟屏：直接返回 false，避免无谓地初始化虚拟屏管理器。 */
    private fun hasVirtualDisplay(): Boolean {
        if (!LowSdkPolicy.supportsVirtualDisplay) return false
        return runCatching { VirtualDisplayManager.get(context).list().isNotEmpty() }.getOrDefault(false)
    }

    /**
     * 有后台虚拟屏会话且主屏前台是 Vapor 自己时，无障碍的点击/滑动/输入都会打到 Vapor 自身界面
     * （典型的“想操作虚拟屏，结果把 Vapor 自己点返回了”）。拦截并提示改用 display 工具。
     */
    private suspend fun selfHitGuard(): String? {
        if (!hasVirtualDisplay() || !selfForeground()) return null
        return "主屏前台是 Vapor 自己，无障碍动作会操作到 Vapor 自身界面；操作后台虚拟屏请用 display(action=\"tap\"/\"swipe\"/\"key\"/\"text\")；调整 Vapor 自身请优先用 vapor_* 工具；返回用 global_action(back)，会自动交给当前虚拟屏"
    }

    fun all(): List<DeviceTool> = listOf(
        clickText(),
        tapCoordinates(),
        globalAction(),
        swipeScreen(),
        setInputText(),
        takeScreenshot(),
    )

    private fun readyError(): String? {
        if (!VaporAccessibilityService.isEnabled(context)) {
            return "无障碍服务未开启：请到权限中心或 系统设置 → 无障碍 → Vapor 屏幕读取 中开启"
        }
        if (!VaporAccessibilityService.isConnected()) {
            return "无障碍服务已开启但尚未连接，请到权限中心重新开关一次服务"
        }
        return null
    }

    /** 无障碍旧工具直接操作真实主屏前台时，同样激活 Vapor 悬浮球与屏幕边缘强调色流光。 */
    private suspend fun markMainScreenForeground(actionNote: String) {
        runCatching { ForegroundOverlayBus.activateForCurrentForeground(context, actionNote) }
    }

    private fun clickText(): DeviceTool = env.tool(
        name = "click_text",
        label = "点击文字",
        description = "Find a UI control whose text or content description matches the given text and click it via accessibility service. Requires user approval.",
        parameters = toolSchema(required = listOf("text")) {
            put("text", stringParam("Text on the control to click."))
            put("exact", boolParam("Exact match instead of contains, default false."))
            put("index", intParam("Which match to click (0-based), default 0."))
        },
        capability = DeviceCapability.ACCESSIBILITY_ACTIONS,
        group = "accessibility",
        sensitive = true,
        tier = PermissionTier.ACCESSIBILITY,
        grantable = true,
    ) { params ->
        val text = params.stringArg("text")?.trim().orEmpty()
        if (text.isEmpty()) return@tool errorResult("缺少 text 参数")
        readyError()?.let { return@tool errorResult(it) }
        selfHitGuard()?.let { return@tool errorResult(it) }
        val exact = params.boolArg("exact") ?: false
        val index = (params.intArg("index") ?: 0).coerceAtLeast(0)
        val message = VaporAccessibilityService.clickText(text, exact, index)
            ?: return@tool errorResult("无障碍服务未连接")
        if (message.startsWith("已点击")) {
            InputTarget.noteMain()
            markMainScreenForeground("点击文字")
            okResult(message)
        } else errorResult(message)
    }

    private fun tapCoordinates(): DeviceTool = env.tool(
        name = "tap_coordinates",
        label = "坐标点击",
        description = "Tap at absolute screen pixels (x, y) on the real main screen via accessibility gesture — legacy raw-pixel tool; prefer foreground(action=\"tap\") or display(action=\"tap\") whose coordinates match the attached screenshot. Requires user approval.",
        parameters = toolSchema(required = listOf("x", "y")) {
            put("x", numberParam("X coordinate in screen pixels."))
            put("y", numberParam("Y coordinate in screen pixels."))
        },
        capability = DeviceCapability.ACCESSIBILITY_ACTIONS,
        group = "accessibility",
        sensitive = true,
        tier = PermissionTier.ACCESSIBILITY,
        grantable = true,
    ) { params ->
        val x = params.doubleArg("x") ?: return@tool errorResult("缺少 x 参数")
        val y = params.doubleArg("y") ?: return@tool errorResult("缺少 y 参数")
        if (x < 0 || y < 0) return@tool errorResult("坐标不能为负数：($x, $y)")
        readyError()?.let { return@tool errorResult(it) }
        selfHitGuard()?.let { return@tool errorResult(it) }
        val message = VaporAccessibilityService.tap(x.toFloat(), y.toFloat())
            ?: return@tool errorResult("无障碍服务未连接")
        if (message.startsWith("已点击")) {
            InputTarget.noteMain()
            markMainScreenForeground("点击屏幕")
            okResult(message)
        } else errorResult(message)
    }

    private fun swipeScreen(): DeviceTool = env.tool(
        name = "swipe_screen",
        label = "滑动屏幕",
        description = "Swipe from (x1,y1) to (x2,y2) in raw screen pixels over durationMs via accessibility gesture — legacy raw-pixel tool; prefer foreground or display swipe whose coordinates match the attached screenshot. Requires user approval.",
        parameters = toolSchema(required = listOf("x1", "y1", "x2", "y2")) {
            put("x1", numberParam("Start X in screen pixels."))
            put("y1", numberParam("Start Y in screen pixels."))
            put("x2", numberParam("End X in screen pixels."))
            put("y2", numberParam("End Y in screen pixels."))
            put("duration_ms", intParam("Swipe duration in milliseconds, default 300."))
        },
        capability = DeviceCapability.ACCESSIBILITY_ACTIONS,
        group = "accessibility",
        sensitive = true,
        tier = PermissionTier.ACCESSIBILITY,
        grantable = true,
    ) { params ->
        val x1 = params.doubleArg("x1") ?: return@tool errorResult("缺少 x1 参数")
        val y1 = params.doubleArg("y1") ?: return@tool errorResult("缺少 y1 参数")
        val x2 = params.doubleArg("x2") ?: return@tool errorResult("缺少 x2 参数")
        val y2 = params.doubleArg("y2") ?: return@tool errorResult("缺少 y2 参数")
        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return@tool errorResult("坐标不能为负数")
        val duration = (params.intArg("duration_ms") ?: 300).coerceIn(20, 5000)
        readyError()?.let { return@tool errorResult(it) }
        selfHitGuard()?.let { return@tool errorResult(it) }
        val message = VaporAccessibilityService.swipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), duration.toLong())
            ?: return@tool errorResult("无障碍服务未连接")
        if (message.startsWith("已从")) {
            InputTarget.noteMain()
            markMainScreenForeground("滑动屏幕")
            okResult(message)
        } else errorResult(message)
    }

    private fun setInputText(): DeviceTool = env.tool(
        name = "set_input_text",
        label = "输入文本",
        description = "Set the text of the currently focused editable field (or the first editable field) via accessibility. Requires user approval.",
        parameters = toolSchema(required = listOf("text")) {
            put("text", stringParam("Text to put into the input field."))
        },
        capability = DeviceCapability.ACCESSIBILITY_ACTIONS,
        group = "accessibility",
        sensitive = true,
        tier = PermissionTier.ACCESSIBILITY,
        grantable = true,
    ) { params ->
        val text = params.stringArg("text").orEmpty()
        if (text.isEmpty()) return@tool errorResult("缺少 text 参数")
        readyError()?.let { return@tool errorResult(it) }
        selfHitGuard()?.let { return@tool errorResult(it) }
        val message = VaporAccessibilityService.setText(text)
            ?: return@tool errorResult("无障碍服务未连接")
        if (message.startsWith("已在输入框")) {
            InputTarget.noteMain()
            markMainScreenForeground("输入文字")
            okResult(message)
        } else errorResult(message)
    }

    private fun globalAction(): DeviceTool = env.tool(
        name = "global_action",
        label = "全局动作",
        description = "Perform a system global action via accessibility: back, home, recents, notifications, quick_settings (Android 12+), lock (Android 9+). Requires user approval. " +
            "There is NO screenshot action: this tool never captures or returns what is on the screen (do not call it to look at or verify the screen — use foreground(action=\"ui\") / display(action=\"ui\") or read_screen for that). " +
            "back auto-routes: if a background virtual display is the current target (or Vapor itself is in the foreground on the main screen), back is sent to that virtual display without affecting the main-screen app; otherwise it acts on the main screen.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("Action: back/home/recents/notifications/quick_settings/lock."))
        },
        capability = DeviceCapability.ACCESSIBILITY_ACTIONS,
        group = "accessibility",
        sensitive = true,
        tier = PermissionTier.ACCESSIBILITY,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase()?.replace('-', '_').orEmpty()
        if (action == "quick_settings" || action == "quicksettings") {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@tool errorResult("quick_settings 需要 Android 12（API 31）及以上")
        }
        if (action == "lock" || action == "lock_screen") {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return@tool errorResult("lock 需要 Android 9（API 28）及以上")
        }
        // screenshot 曾映射到 GLOBAL_ACTION_TAKE_SCREENSHOT（系统截屏快捷键）：只会存相册/弹通知，不给模型返回任何图片或文字，
        // 文本模型却常把它当成「截个屏看看界面」。已彻底移除，并明确指引用 ui / read_screen 读屏。
        if (action == "screenshot" || action == "screen_capture" || action == "capture_screen") {
            return@tool errorResult(
                "global_action 没有截图/读屏动作：系统截屏只会把图片存到系统相册（通知栏提示），不会返回图片或文字给模型，无法用来查看或验证屏幕。" +
                    "要看当前屏幕请改用 foreground(action=\"ui\") 或 display(action=\"ui\") 读取屏幕文字与界面树。",
            )
        }
        val actionId: Int = when (action) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents", "recent" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications", "notification_shade" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "quicksettings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "lock", "lock_screen" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            else -> return@tool errorResult("不支持的动作：$action。可用：back/home/recents/notifications/quick_settings/lock。读屏请用 foreground(action=\"ui\") 或 display(action=\"ui\")")
        }
        val self = selfForeground()
        // 返回自动识别对象：有后台虚拟屏且它就是当前操作目标（或主屏前台是 Vapor 自己）时，返回交给虚拟屏。
        if (actionId == AccessibilityService.GLOBAL_ACTION_BACK) {
            val manager = VirtualDisplayManager.get(context)
            val hasDisplay = runCatching { manager.list().isNotEmpty() }.getOrDefault(false)
            if (BackRouting.resolve(hasDisplay, self, InputTarget.lastIsDisplay()) == BackTarget.VIRTUAL_DISPLAY) {
                val session = runCatching { manager.current() }.getOrNull()
                if (session != null) {
                    val ok = runCatching { manager.key(session.id, KeyEvent.KEYCODE_BACK) }.getOrDefault(false)
                    return@tool if (ok) {
                        okResult("返回已由后台虚拟屏 ${session.id}（${session.packageName}）接管：已向虚拟屏发送返回键，主屏未受影响")
                    } else {
                        errorResult("向虚拟屏 ${session.id} 发送返回键失败：按键注入失败（主屏未受影响，可改用 display(action=\"key\", key_code=4) 重试）")
                    }
                }
            }
        }
        readyError()?.let { return@tool errorResult(it) }
        // 主屏返回若前台是 Vapor 自己，会把 Vapor 自己返回掉（没有虚拟屏可接管时的兜底拦截）。
        if (actionId == AccessibilityService.GLOBAL_ACTION_BACK && self) {
            return@tool errorResult("已拦截：global_action(back) 只作用于主屏，而主屏前台正是 Vapor 自己，执行会把 Vapor 自己返回掉。请说明你要返回的是哪个主屏应用")
        }
        val message = VaporAccessibilityService.globalAction(actionId)
            ?: return@tool errorResult("无障碍服务未连接")
        if (message.startsWith("已执行")) {
            InputTarget.noteMain()
            markMainScreenForeground("系统操作")
            okResult(message)
        } else errorResult(message)
    }

    private fun takeScreenshot(): DeviceTool = env.tool(
        name = "take_screenshot",
        label = "截屏",
        description = "Take a screenshot via accessibility (Android 11+), save it as PNG in the app cache and return its path and size. Requires user approval. " +
            "Only vision-capable models can see the image; a text-only model cannot see it and must NOT call this to look at or verify the screen — use read_screen / foreground(action=\"ui\") / display(action=\"ui\") instead (screen reading returns text).",
        parameters = toolSchema(),
        capability = DeviceCapability.ACCESSIBILITY_ACTIONS,
        group = "accessibility",
        sensitive = true,
        tier = PermissionTier.ACCESSIBILITY,
        grantable = true,
    ) { _ ->
        if (!VisionCapability.currentModelSeesImages) {
            return@tool errorResult(
                "当前模型不支持图片输入（文本模型），看不到截图：take_screenshot 只保存 PNG 文件路径，不能用来查看或验证屏幕。" +
                    "请改用 read_screen（屏幕读取）或 foreground(action=\"ui\") / display(action=\"ui\") 读取屏幕文字。",
            )
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return@tool errorResult("take_screenshot 需要 Android 11（API 30）及以上")
        }
        readyError()?.let { return@tool errorResult(it) }
        val message = VaporAccessibilityService.screenshot()
            ?: return@tool errorResult("无障碍服务未连接")
        if (message.startsWith("截图已保存")) {
            markMainScreenForeground("查看画面")
            okResult(message)
        } else errorResult(message)
    }
}