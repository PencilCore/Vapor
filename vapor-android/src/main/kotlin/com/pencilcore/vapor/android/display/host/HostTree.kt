// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display.host

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.graphics.Rect
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.SparseArray
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.pencilcore.vapor.android.display.DisplayTreeCompaction
import com.pencilcore.vapor.android.display.TextInputFlow
import com.pencilcore.vapor.android.display.UiTreeMapper
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Proxy

/**
 * 特权 helper 内的界面树读取（Vapor 独立实现）。
 *
 * 思路参考 dsh-Go（AGPL-3.0）的 PrivilegedTreeAccess / BackgroundTree：在 helper（system uid）进程内
 * 用一次性的 UiAutomation 连接按 displayId 读取目标虚拟屏。上游为 AGPL-3.0，Vapor 未复制其源码，
 * 连接生命周期、失败上报与窗口解析均为自行编写：
 * - 通过 IAccessibilityManager.registerUiTestAutomationService 注册一次性 UiAutomation 连接，
 *   再用 getWindowsOnAllDisplays() 按 displayId 取窗口，读的是目标虚拟屏而不是 App 自己的无障碍服务；
 * - 每次读取结束立刻 disconnect + unregister，不长期占用无障碍通道；
 * - 节点文本格式与 VaporAccessibilityService.collectDisplayNode 完全一致（同一套 formatDisplayNodeLine）。
 *
 * 只应在 helper 的串行 worker 线程调用。
 */
internal class HostTreeAccess(private val context: Context) {

    class Failure(val code: String, val detail: String? = null) : Exception(detail ?: code)

    private val serviceClientClass: Class<*> = Class.forName("android.accessibilityservice.IAccessibilityServiceClient")
    private val accessibilityManagerClass: Class<*> = Class.forName("android.view.accessibility.IAccessibilityManager")
    private val connectionClass: Class<*> = Class.forName("android.app.IUiAutomationConnection")

    private val systemManager: Any? = runCatching {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, Context.ACCESSIBILITY_SERVICE) as? IBinder ?: return@runCatching null
        // asInterface 定义在 IAccessibilityManager.Stub 上，接口类本身没有；必须经 $Stub 解析。
        Class.forName("android.view.accessibility.IAccessibilityManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)
    }.getOrNull()

    /**
     * 打开一次短连接执行 [body]，结束必断开。连接/注册失败抛 [Failure]（TREE_UNAVAILABLE）。
     * [targetPackage] 非空时只订阅该包的事件（减少系统侧 EventDispatch 负担）。
     */
    fun <T> read(display: Display, targetPackage: String?, body: (UiAutomation) -> T): T {
        if (Build.VERSION.SDK_INT < 34) throw Failure("TREE_UNAVAILABLE", "界面树读取需要 Android 14 及以上系统")
        val manager = systemManager ?: throw Failure("TREE_UNAVAILABLE", "无障碍服务不可用")
        val session = AutomationSession(manager, targetPackage)
        try {
            val automation = session.open(display)
            session.registrationFailure?.let { cause ->
                throw Failure("TREE_UNAVAILABLE", "无障碍通道注册失败: ${cause.message ?: cause.javaClass.simpleName}")
            }
            // 刚注册的短连接需要等窗口管理器把各屏窗口列表回调过来（系统侧异步缓存）。
            // 慢设备上回调可能晚几十到几百毫秒，不等就直接读会拿到空列表（读树/输入框捕获全空）。
            val waitStart = android.os.SystemClock.uptimeMillis()
            while (android.os.SystemClock.uptimeMillis() - waitStart < 2500L) {
                val list = windowsOnAllDisplays(automation)?.get(display.displayId)
                if (!list.isNullOrEmpty()) break
                try {
                    Thread.sleep(50L)
                } catch (_: InterruptedException) {
                    break
                }
            }
            return body(automation)
        } catch (e: Failure) {
            throw e
        } catch (t: Throwable) {
            val cause = if (t is java.lang.reflect.InvocationTargetException) (t.targetException ?: t) else t
            throw Failure("TREE_UNAVAILABLE", cause.message ?: cause.javaClass.simpleName)
        } finally {
            session.close()
        }
    }

    /** 一次性的 UiAutomation 会话：open 建立连接并注册服务；close 负责 disconnect + 反注册（幂等）。 */
    private inner class AutomationSession(
        private val manager: Any,
        private val targetPackage: String?,
    ) {
        private val binderToken = Binder()
        private var serviceClient: Any? = null
        private var registered = false
        private var disposed = false
        private var automation: UiAutomation? = null
        var registrationFailure: Throwable? = null
            private set

        private val connectionProxy: Any = Proxy.newProxyInstance(
            connectionClass.classLoader,
            arrayOf(connectionClass),
        ) { proxy, method, args ->
            when (method.name) {
                "asBinder" -> binderToken
                "connect" -> {
                    val client = args!![0]!!
                    serviceClient = client
                    // 注册失败不让代理抛异常：UiAutomation 会走到自己的超时状态，随后由 registrationFailure 统一上报。
                    runCatching { registerService(client) }.onFailure { registrationFailure = it }
                    null
                }
                "disconnect" -> {
                    unregisterService()
                    null
                }
                "toString" -> "VaporTreeSession"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> throw UnsupportedOperationException("unsupported connection method: ${method.name}")
            }
        }

        fun open(display: Display): UiAutomation {
            val created = UiAutomation::class.java
                .getConstructor(Context::class.java, connectionClass)
                .newInstance(context.createDisplayContext(display), connectionProxy) as UiAutomation
            automation = created
            UiAutomation::class.java
                .getMethod("connectWithTimeout", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType)
                .invoke(created, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, 3000L)
            return created
        }

        private fun registerService(client: Any) {
            registered = true
            val info = AccessibilityServiceInfo().apply {
                // 不按包名过滤：虚拟屏里页面经常跳到别的包（例如「设置」的搜索页实际由 SettingsIntelligence 承载），
                // 按包名过滤会让窗口列表看不到目标屏上的窗口，导致读树 / 输入框捕获 / ACTION_SET_TEXT 全部变空。
                packageNames = null
                feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
                eventTypes = AccessibilityEvent.TYPES_ALL_MASK
                flags = FLAG_RETRIEVE_INTERACTIVE_WINDOWS or FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or FLAG_REPORT_VIEW_IDS
            }
            // CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT 是隐藏常量，反射取位值后经 setCapabilities 写入。
            val capability = runCatching {
                AccessibilityServiceInfo::class.java
                    .getDeclaredField("CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT")
                    .apply { isAccessible = true }
                    .getInt(null)
            }.getOrDefault(1 shl 1)
            runCatching {
                AccessibilityServiceInfo::class.java
                    .getMethod("setCapabilities", Int::class.javaPrimitiveType)
                    .invoke(info, capability)
            }
            val userId = runCatching {
                Class.forName("android.os.UserHandle")
                    .getMethod("getUserId", Int::class.javaPrimitiveType)
                    .invoke(null, context.applicationInfo.uid)
            }.getOrDefault(0) as Int
            accessibilityManagerClass
                .getMethod(
                    "registerUiTestAutomationService",
                    IBinder::class.java,
                    serviceClientClass,
                    AccessibilityServiceInfo::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                )
                .invoke(manager, binderToken, client, info, userId, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        }

        /** 反注册必须传 register 时拿到的 IAccessibilityServiceClient（不是 connection 的 Binder token），且只做一次。 */
        private fun unregisterService() {
            if (!registered) return
            registered = false
            val client = serviceClient ?: return
            runCatching {
                accessibilityManagerClass
                    .getMethod("unregisterUiTestAutomationService", serviceClientClass)
                    .invoke(manager, client)
            }
        }

        fun close() {
            if (disposed) return
            disposed = true
            runCatching { automation?.let { UiAutomation::class.java.getMethod("disconnect").invoke(it) } }
            unregisterService()
        }
    }

    companion object {
        // AccessibilityServiceInfo 标志位（稳定 AOSP 位值；部分为隐藏常量，避免直接引用编译失败）
        private const val FLAG_INCLUDE_NOT_IMPORTANT_VIEWS = 1 shl 3
        private const val FLAG_REPORT_VIEW_IDS = 1 shl 4
        private const val FLAG_RETRIEVE_INTERACTIVE_WINDOWS = 1 shl 6

        @Suppress("UNCHECKED_CAST")
        internal fun windowsOnAllDisplays(automation: UiAutomation): SparseArray<List<AccessibilityWindowInfo>>? = runCatching {
            val m = UiAutomation::class.java.getMethod("getWindowsOnAllDisplays")
            m.invoke(automation) as? SparseArray<List<AccessibilityWindowInfo>>
        }.getOrNull()

        internal fun clearCache(automation: UiAutomation) {
            runCatching { UiAutomation::class.java.getMethod("clearCache").invoke(automation) }
        }

        internal fun windowTypeName(type: Int): String = when (type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> "APPLICATION"
            AccessibilityWindowInfo.TYPE_SYSTEM -> "SYSTEM"
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "IME"
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "ACCESSIBILITY_OVERLAY"
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "SPLIT_SCREEN_DIVIDER"
            AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> "MAGNIFICATION_OVERLAY"
            else -> type.toString()
        }
    }
}

/** 一次界面树读取的结果（与 App 侧 DisplayTreeDump 对应）。 */
internal data class HostTreeDump(
    val windowCount: Int,
    val text: String,
    val availableDisplayIds: List<Int>,
    val editableFields: List<HostEditableField>,
    val activePackage: String,
    val activeTitle: String,
    val windowSignature: String,
)

internal data class HostEditableField(
    val label: String,
    val hint: String,
    val viewId: String?,
    val focused: Boolean,
    val boundsLeft: Int,
    val boundsTop: Int,
    val boundsRight: Int,
    val boundsBottom: Int,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("label", label)
        .put("hint", hint)
        .put("viewId", viewId ?: JSONObject.NULL)
        .put("focused", focused)
        .put("boundsLeft", boundsLeft)
        .put("boundsTop", boundsTop)
        .put("boundsRight", boundsRight)
        .put("boundsBottom", boundsBottom)
}

/** 节点抓取 / 文本写入 / 粘贴按钮的结果（JSON 化交给 App 侧转成 InputFieldSnapshot 等）。 */
internal data class HostInputField(
    val packageName: String?,
    val text: String,
    val hint: String,
    val viewId: String?,
    val focused: Boolean,
    val boundsLeft: Int,
    val boundsTop: Int,
    val boundsRight: Int,
    val boundsBottom: Int,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("packageName", packageName ?: JSONObject.NULL)
        .put("text", text)
        .put("hint", hint)
        .put("viewId", viewId ?: JSONObject.NULL)
        .put("focused", focused)
        .put("boundsLeft", boundsLeft)
        .put("boundsTop", boundsTop)
        .put("boundsRight", boundsRight)
        .put("boundsBottom", boundsBottom)
}

/**
 * 界面树渲染与控件读写（纯 UiAutomation 操作；格式逐行对齐 VaporAccessibilityService.dumpDisplayTree）。
 */
internal object HostTree {
    private const val MAX_DISPLAY_NODES = 400
    private const val MAX_DISPLAY_DEPTH = 48
    private const val MAX_DISPLAY_INDENT_DEPTH = 6
    private const val MAX_DISPLAY_LABEL_CHARS = DisplayTreeCompaction.MAX_LABEL_CHARS
    private const val MAX_DISPLAY_HINT_CHARS = 40
    private const val MAX_DISPLAY_CLASS_CHARS = 24
    private const val MAX_DISPLAY_ID_CHARS = 24
    private val WHITESPACE_RUN = Regex("\\s+")

    private fun displayWindows(automation: UiAutomation, displayId: Int): Pair<List<AccessibilityWindowInfo>, List<Int>> {
        val byDisplay = HostTreeAccess.windowsOnAllDisplays(automation)
        val available = byDisplay?.let { arr -> (0 until arr.size()).map { arr.keyAt(it) } }.orEmpty()
        val list = byDisplay?.get(displayId).orEmpty()
        return list to available
    }

    fun windowCount(automation: UiAutomation, displayId: Int): Pair<Int, List<Int>> {
        val (windows, available) = displayWindows(automation, displayId)
        return windows.size to available
    }

    /** 导出指定 displayId 上所有窗口的界面树（只读目标屏自己的窗口，不并入主屏悬浮窗/小窗）。 */
    fun dump(automation: UiAutomation, displayId: Int): HostTreeDump {
        val (displayWindows, availableIds) = displayWindows(automation, displayId)
        if (displayWindows.isEmpty()) {
            // 系统窗口列表明确列出了这块屏（只是当前没有窗口）→ 如实返回空树，绝不能退回 rootInActiveWindow：
            // 那样会把主屏窗口（displayId 不在本屏）当成虚拟屏内容读出来。
            if (availableIds.contains(displayId)) {
                return HostTreeDump(0, "", availableIds, emptyList(), "", "", "")
            }
            // 只有 ROM 的全显示器窗口列表完全不认识自定义虚拟屏时，才退回该 UiAutomation 的活动窗口根节点。
            val root = runCatching { automation.rootInActiveWindow }.getOrNull()?.takeIf { it.packageName != null }
                ?: return HostTreeDump(0, "", availableIds, emptyList(), "", "", "")
            val lines = ArrayList<String>()
            val editables = ArrayList<HostEditableField>()
            val pkg = root.packageName.toString()
            lines.add("窗口 #active type=APPLICATION pkg=$pkg active=true（来自 getRootInActiveWindow(displayId)）")
            collectWindowNode(root, lines, editables)
            return HostTreeDump(
                windowCount = 1,
                text = lines.joinToString("\n"),
                availableDisplayIds = availableIds,
                editableFields = editables,
                activePackage = pkg,
                activeTitle = "",
                windowSignature = "active|$pkg",
            )
        }
        val lines = ArrayList<String>()
        val editables = ArrayList<HostEditableField>()
        val signature = ArrayList<String>()
        var activePkg = ""
        var activeTitle = ""
        val activeRoot by lazy { runCatching { automation.rootInActiveWindow }.getOrNull() }
        displayWindows.sortedWith(
            compareByDescending<AccessibilityWindowInfo> { it.isActive }.thenBy { it.type },
        ).forEach { window ->
            val isActive = runCatching { window.isActive }.getOrDefault(false)
            val root = runCatching { window.root }.getOrNull()?.takeIf { it.packageName != null }
                ?: if (isActive) activeRoot else null
            val pkg = root?.packageName?.toString().orEmpty()
            val title = runCatching { window.title?.toString() }.getOrNull().orEmpty()
            signature += "${window.id}|${window.type}|$pkg|$title"
            if (isActive || activePkg.isEmpty()) {
                activePkg = pkg
                activeTitle = title
            }
            val bounds = Rect()
            runCatching { window.getBoundsInScreen(bounds) }
            lines.add(
                "窗口 #${window.id} type=${HostTreeAccess.windowTypeName(window.type)} pkg=${pkg.ifBlank { "?" }}" +
                    (if (title.isNotBlank()) " title=「$title」" else "") +
                    " active=${runCatching { window.isActive }.getOrDefault(false)}" +
                    " bounds=(${bounds.left},${bounds.top},${bounds.right},${bounds.bottom})",
            )
            val isImeWindow = runCatching { window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }.getOrDefault(false)
            if (root == null) {
                lines.add("  （无法读取该窗口的根节点）")
            } else if (isImeWindow) {
                lines.add("  （输入法窗口：键盘已弹出，按键节点已略）")
            } else {
                collectWindowNode(root, lines, editables)
            }
        }
        return HostTreeDump(
            windowCount = displayWindows.size,
            text = lines.joinToString("\n"),
            availableDisplayIds = availableIds,
            editableFields = editables,
            activePackage = activePkg,
            activeTitle = activeTitle,
            windowSignature = signature.joinToString("||"),
        )
    }

    /**
     * 收集一个窗口根节点下的界面树。
     *
     * 正常路径仍只收 `isVisibleToUser=true` 的节点，避免把隐藏页/离屏 View 混进来；
     * 但部分系统/ROM 会把虚拟屏上正常显示的窗口节点全部标成不可见（或自定义渲染只给出布局树），
     * 这时整窗收不到任何内容节点，会被上层误判成「空壳屏」。因此正常收集为空时，再用同一棵树做一次
     * 放宽可见性的布局兜底：只保留有非空 bounds 的文字/可交互/WebView 节点，避免空壳误报。
     */
    private fun collectWindowNode(
        root: AccessibilityNodeInfo,
        lines: MutableList<String>,
        editables: MutableList<HostEditableField>,
    ) {
        val before = lines.size
        collectDisplayNode(root, 1, lines, editables)
        if (lines.size > before) return
        val fallbackLines = ArrayList<String>()
        val fallbackEditables = ArrayList<HostEditableField>()
        collectDisplayNode(root, 1, fallbackLines, fallbackEditables, requireVisible = false)
        if (fallbackLines.isNotEmpty()) {
            lines.add("  （节点被系统标为不可见，按布局兜底收集）")
            lines.addAll(fallbackLines)
            editables.addAll(fallbackEditables)
        }
    }

    private fun collectDisplayNode(
        node: AccessibilityNodeInfo?,
        depth: Int,
        budget: MutableList<String>,
        editables: MutableList<HostEditableField>? = null,
        compaction: DisplayTreeCompaction = DisplayTreeCompaction(),
        markEditable: Boolean = true,
        insideWebView: Boolean = false,
        requireVisible: Boolean = true,
    ) {
        if (node == null || depth > MAX_DISPLAY_DEPTH || budget.size >= MAX_DISPLAY_NODES) return
        val rawLabel = runCatching { node.text?.toString() }.getOrNull()?.trim().orEmpty()
        val rawDescription = runCatching { node.contentDescription?.toString() }.getOrNull()?.trim().orEmpty()
        val rawStateDescription = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { node.stateDescription?.toString() }.getOrNull()?.trim().orEmpty()
        } else {
            ""
        }
        val identifier = runCatching { node.viewIdResourceName }.getOrNull()?.substringAfterLast('/').orEmpty()
        val hintText = runCatching { node.hintText?.toString() }.getOrNull()?.trim().orEmpty()
        val className = runCatching { node.className?.toString() }.getOrNull()?.substringAfterLast('.').orEmpty()
        val webView = UiTreeMapper.isWebViewContainer(node)
        val editable = runCatching { node.isEditable }.getOrDefault(false)
        // 占位提示：EditText 的 hintText；部分控件 / WebView 还会把 placeholder 写进 text 与 contentDescription。
        // 可编辑节点上等于占位提示的文字不是已输入内容：不当作节点文字展示，只标成 提示「…」，避免模型误读/误删。
        val placeholderHint = when {
            hintText.isNotEmpty() -> hintText
            editable && rawLabel.isNotEmpty() && rawDescription == rawLabel -> rawDescription
            else -> ""
        }
        val isPlaceholderText = editable && placeholderHint.isNotEmpty() && rawLabel == placeholderHint
        val label = if (isPlaceholderText) "" else rawLabel
        val description = if (editable && placeholderHint.isNotEmpty() && rawDescription == placeholderHint) "" else rawDescription
        val stateDescription = if (editable && placeholderHint.isNotEmpty() && rawStateDescription == placeholderHint) "" else rawStateDescription
        val shown = when {
            label.isNotEmpty() && description.isNotEmpty() && label != description -> "$label（$description）"
            label.isNotEmpty() -> label
            description.isNotEmpty() -> description
            stateDescription.isNotEmpty() -> stateDescription
            else -> ""
        }
        val clickable = runCatching { node.isClickable }.getOrDefault(false)
        val longClickable = runCatching { node.isLongClickable }.getOrDefault(false)
        val scrollable = runCatching { node.isScrollable }.getOrDefault(false)
        val checkable = runCatching { node.isCheckable }.getOrDefault(false)
        val checked = runCatching { node.isChecked }.getOrDefault(false)
        val selected = runCatching { node.isSelected }.getOrDefault(false)
        val focused = runCatching { node.isFocused }.getOrDefault(false)
        val enabled = runCatching { node.isEnabled }.getOrDefault(true)
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }
        val hasBounds = rect.width() > 0 && rect.height() > 0
        // WebView 子树可见性放宽：Chromium 偶尔把真实文字节点报成不可见，进入 WebView 后仍要求非空 bounds。
        // 兜底通道（requireVisible=false）仅要求节点有非空 bounds，用于整窗都拿不到可见节点时恢复布局树。
        val visibleEffective = when {
            !requireVisible -> hasBounds
            visible -> true
            insideWebView && hasBounds -> true
            else -> false
        }
        val interactive = clickable || longClickable || editable || scrollable || checkable
        if (visibleEffective && (shown.isNotEmpty() || interactive || webView)) {
            val flags = buildList {
                if (clickable) add("可点击")
                if (longClickable) add("可长按")
                if (editable && markEditable) add("可输入")
                if (scrollable) add("可滚动")
                if (checkable) add(if (checked) "已勾选" else "未勾选")
                if (selected) add("已选中")
                if (focused) add("已聚焦")
                if (!enabled) add("禁用")
            }.joinToString("|")
            val cx = rect.centerX()
            val cy = rect.centerY()
            val hintLine = if (editable && placeholderHint.isNotEmpty() && placeholderHint != shown && placeholderHint != description) placeholderHint else ""
            val classText = when {
                shown.isEmpty() && hintLine.isEmpty() -> if (webView) "WebView" else className
                webView -> className.ifEmpty { "WebView" }
                else -> ""
            }
            if (compaction.shouldEmit(shown, cx, cy, interactive)) {
                budget.add(
                    formatDisplayNodeLine(
                        depth, shown, identifier, flags.toString(), cx, cy,
                        hintLine, classText, if (interactive) rect else null,
                    ),
                )
            }
            if (editable && editables != null) {
                editables.add(
                    HostEditableField(
                        label = shown,
                        hint = placeholderHint,
                        viewId = identifier.ifEmpty { null },
                        focused = focused,
                        boundsLeft = rect.left,
                        boundsTop = rect.top,
                        boundsRight = rect.right,
                        boundsBottom = rect.bottom,
                    ),
                )
            }
        }
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (index in 0 until count) {
            if (budget.size >= MAX_DISPLAY_NODES) break
            collectDisplayNode(
                    runCatching { node.getChild(index) }.getOrNull(), depth + 1, budget, editables, compaction, markEditable,
                    insideWebView || webView, requireVisible,
                )
        }
    }

    private fun formatDisplayNodeLine(
        depth: Int,
        text: String,
        identifier: String,
        flags: String,
        centerX: Int,
        centerY: Int,
        hint: String = "",
        className: String = "",
        bounds: Rect? = null,
    ): String {
        val line = StringBuilder()
        repeat(depth.coerceIn(0, MAX_DISPLAY_INDENT_DEPTH)) { line.append(' ') }
        val flat = WHITESPACE_RUN.replace(text, " ").trim()
        if (flat.isNotEmpty()) {
            val label = if (flat.length <= MAX_DISPLAY_LABEL_CHARS) flat else flat.take(MAX_DISPLAY_LABEL_CHARS) + "…"
            line.append('「').append(label).append('」')
        }
        if (identifier.isNotEmpty()) line.append('#').append(identifier.take(MAX_DISPLAY_ID_CHARS))
        if (flags.isNotEmpty()) line.append('[').append(flags).append(']')
        if (className.isNotEmpty()) line.append('<').append(className.take(MAX_DISPLAY_CLASS_CHARS)).append('>')
        val flatHint = WHITESPACE_RUN.replace(hint, " ").trim()
        if (flatHint.isNotEmpty()) {
            val label = if (flatHint.length <= MAX_DISPLAY_HINT_CHARS) flatHint else flatHint.take(MAX_DISPLAY_HINT_CHARS) + "…"
            line.append("提示「").append(label).append('」')
        }
        line.append('(').append(centerX).append(',').append(centerY).append(')')
        if (bounds != null && !bounds.isEmpty) {
            line.append('[')
                .append(bounds.left).append(',').append(bounds.top).append(',')
                .append(bounds.right).append(',').append(bounds.bottom)
                .append(']')
        }
        return line.toString()
    }

    // ---------- 输入框抓取 / 写入 / 粘贴按钮 ----------

    private fun displayRoots(automation: UiAutomation, displayId: Int): List<AccessibilityNodeInfo> {
        val (windows, _) = displayWindows(automation, displayId)
        val roots = ArrayList<AccessibilityNodeInfo>()
        windows.sortedWith(compareByDescending<AccessibilityWindowInfo> { it.isActive }.thenBy { it.type }).forEach { w ->
            runCatching { w.root }.getOrNull()?.takeIf { it.packageName != null }?.let { roots += it }
        }
        if (roots.isEmpty()) {
            runCatching { automation.rootInActiveWindow }.getOrNull()?.let { roots += it }
        }
        return roots
    }

    private fun collectEditableNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (node == null || depth > 48 || out.size >= 120) return
        if (runCatching { node.isEditable && node.isVisibleToUser && node.isEnabled }.getOrDefault(false)) out += node
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            if (out.size >= 120) break
            collectEditableNodes(runCatching { node.getChild(i) }.getOrNull(), out, depth + 1)
        }
    }

    /** 输入框提示：优先 hintText，其次 contentDescription（去空白、去空）。 */
    private fun nodeHint(node: AccessibilityNodeInfo): String = sequenceOf(
        runCatching { node.hintText?.toString() }.getOrNull(),
        runCatching { node.contentDescription?.toString() }.getOrNull(),
    ).mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }.firstOrNull().orEmpty()

    /** 输入框真实文字：与提示语相同的节点文字只是占位提示（placeholder），按空内容处理。 */
    private fun nodeEditableText(node: AccessibilityNodeInfo): String {
        val raw = runCatching { node.text?.toString() }.getOrNull()
        return TextInputFlow.effectiveText(raw, nodeHint(node))
    }

    /** 抓取指定显示器上的输入框（逻辑与 VaporAccessibilityService.captureInputField 一致）。 */
    fun captureInputField(automation: UiAutomation, displayId: Int, tapX: Float?, tapY: Float?): HostInputField? {
        val roots = displayRoots(automation, displayId)
        if (roots.isEmpty()) return null
        val editable = ArrayList<AccessibilityNodeInfo>()
        roots.forEach { collectEditableNodes(it, editable) }
        if (editable.isEmpty()) return null
        val focusedNode = roots.firstNotNullOfOrNull { root ->
            runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                ?.takeIf { runCatching { it.isEditable && it.isVisibleToUser }.getOrDefault(false) }
        } ?: editable.firstOrNull { runCatching { it.isFocused }.getOrDefault(false) }
        val hit = if (tapX != null && tapY != null) {
            editable.mapNotNull { node ->
                val r = Rect()
                runCatching { node.getBoundsInScreen(r) }.getOrNull()
                if (r.contains(tapX.toInt(), tapY.toInt())) node to (r.width() * r.height()).coerceAtLeast(1) else null
            }.minByOrNull { it.second }?.first
        } else null
        val target = when {
            tapX != null || tapY != null -> hit ?: focusedNode
            else -> focusedNode ?: editable.firstOrNull()
        } ?: return null
        val rect = Rect()
        runCatching { target.getBoundsInScreen(rect) }
        val pkg = runCatching { target.packageName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: roots.firstOrNull()?.let { runCatching { it.packageName?.toString() }.getOrNull() }?.takeIf { it.isNotBlank() }
        val hint = nodeHint(target)
        return HostInputField(
            packageName = pkg,
            text = nodeEditableText(target),
            hint = hint,
            viewId = runCatching { target.viewIdResourceName }.getOrNull()?.substringAfterLast('/'),
            focused = runCatching { target.isFocused }.getOrDefault(false),
            boundsLeft = rect.left,
            boundsTop = rect.top,
            boundsRight = rect.right,
            boundsBottom = rect.bottom,
        )
    }

    data class SetTextResult(val applied: Boolean, val readBack: String?)

    /** 通过 ACTION_SET_TEXT 整段替换焦点输入框文字（与 VaporAccessibilityService.setTextOnDisplay 一致）。 */
    fun setText(automation: UiAutomation, displayId: Int, text: String): SetTextResult {
        val roots = displayRoots(automation, displayId)
        if (roots.isEmpty()) return SetTextResult(false, null)
        val editable = ArrayList<AccessibilityNodeInfo>()
        roots.forEach { collectEditableNodes(it, editable) }
        val target = roots.firstNotNullOfOrNull { root ->
            runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                ?.takeIf { runCatching { it.isEditable }.getOrDefault(false) }
        } ?: editable.firstOrNull { runCatching { it.isFocused }.getOrDefault(false) } ?: editable.firstOrNull()
            ?: return SetTextResult(false, null)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            // 显式把光标放到写入文字的末尾，避免控件默认把选区留在开头导致退格无效。
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, text.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, text.length)
        }
        val applied = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
        var readBack = runCatching { target.text?.toString() }.getOrNull()?.let { TextInputFlow.effectiveText(it, nodeHint(target)) }
        if (applied) {
            // 动作后节点可能已重建：再抓一次焦点输入框回读。
            val after = runCatching { captureInputField(automation, displayId, null, null) }.getOrNull()
            if (after != null) readBack = after.text
        }
        return SetTextResult(applied, readBack)
    }

    data class PasteHit(val found: Boolean, val clicked: Boolean, val x: Int, val y: Int)

    /** 找可见的「粘贴/Paste」节点并尝试 ACTION_CLICK（逻辑与 VaporAccessibilityService.clickPasteButtonOnDisplay 一致）。 */
    fun clickPaste(automation: UiAutomation, displayId: Int): PasteHit {
        val roots = displayRoots(automation, displayId)
        if (roots.isEmpty()) return PasteHit(false, false, 0, 0)
        val hits = ArrayList<AccessibilityNodeInfo>()
        roots.forEach { collectPasteButtons(it, hits) }
        val target = hits.firstOrNull() ?: return PasteHit(false, false, 0, 0)
        val clickable = generateSequence(target) { runCatching { it.parent }.getOrNull() }
            .take(8)
            .firstOrNull { runCatching { it.isClickable }.getOrDefault(false) }
        val rect = Rect()
        runCatching { target.getBoundsInScreen(rect) }
        val clicked = clickable != null &&
            runCatching { clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        return PasteHit(true, clicked, rect.centerX(), rect.centerY())
    }

    private fun collectPasteButtons(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (node == null || depth > 48 || out.size >= 12) return
        val label = runCatching { node.text?.toString() }.getOrNull()
        val description = runCatching { node.contentDescription?.toString() }.getOrNull()
        if (runCatching { node.isVisibleToUser }.getOrDefault(false) &&
            (TextInputFlow.isPasteButtonLabel(label) || TextInputFlow.isPasteButtonLabel(description))
        ) {
            out += node
        }
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            if (out.size >= 12) break
            collectPasteButtons(runCatching { node.getChild(i) }.getOrNull(), out, depth + 1)
        }
    }
}

/** 把 HostTreeDump 编码成 JSON 响应字段。 */
internal fun HostTreeDump.applyTo(json: JSONObject): JSONObject {
    val fields = JSONArray()
    editableFields.forEach { fields.put(it.toJson()) }
    val ids = JSONArray()
    availableDisplayIds.forEach { ids.put(it) }
    return json
        .put("windowCount", windowCount)
        .put("text", text)
        .put("availableDisplayIds", ids)
        .put("editableFields", fields)
        .put("activePackage", activePackage)
        .put("activeTitle", activeTitle)
        .put("windowSignature", windowSignature)
}