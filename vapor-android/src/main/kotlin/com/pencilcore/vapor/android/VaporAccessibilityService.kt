// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.TextView
import com.pencilcore.vapor.android.display.AppGuard
import com.pencilcore.vapor.android.display.DisplayTreeCompaction
import com.pencilcore.vapor.android.display.ScreenGeometry
import com.pencilcore.vapor.android.display.UiTreeMapper
import com.pencilcore.vapor.android.display.UiTreeSnapshot
import com.pencilcore.vapor.android.display.isWithheldRoot
import com.pencilcore.vapor.android.display.HumanizedInput
import com.pencilcore.vapor.android.display.TextInputFlow
import com.pencilcore.vapor.android.learn.LearnRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume

/** 轻量主屏采样帧：原分辨率 JPEG 字节 + 画面尺寸（加速模式执行期屏幕变化检测抽帧用）。 */
class ScreenSample(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
)

/** 界面树里的一个可编辑输入框（display(action="ui") 在头部汇总，模型可直接 tap 中心再 text 输入）。 */
data class DisplayEditableField(
    val label: String,
    val hint: String,
    val viewId: String?,
    val focused: Boolean,
    val boundsLeft: Int,
    val boundsTop: Int,
    val boundsRight: Int,
    val boundsBottom: Int,
) {
    val centerX: Int get() = (boundsLeft + boundsRight) / 2
    val centerY: Int get() = (boundsTop + boundsBottom) / 2

    /** 给模型看的短标签：优先提示语，其次已有文字，最后 viewId。 */
    fun displayLabel(): String = hint.trim().ifEmpty { label.trim() }.ifEmpty { viewId ?: "" }
}

/** 指定显示器上的无障碍界面树导出结果：windowCount=0 表示无障碍服务当前没看到该显示器的窗口。 */
data class DisplayTreeDump(
    val windowCount: Int,
    val text: String,
    val availableDisplayIds: List<Int> = emptyList(),
    /** 本次遍历到的可见可编辑输入框（按出现顺序）。 */
    val editableFields: List<DisplayEditableField> = emptyList(),
    /** 活动窗口的包名（动作后本地对比用）。 */
    val activePackage: String = "",
    /** 活动窗口标题（动作后本地对比用）。 */
    val activeTitle: String = "",
    /** 窗口摘要（id|type|pkg|title 拼接，不含坐标），用来判断窗口/页面是否切换。 */
    val windowSignature: String = "",
    /** 被应用主动清空无障碍节点（withheld，如部分聊天应用）的窗口包名；空表示没有命中。 */
    val withheldPackages: List<String> = emptyList(),
    /** 本次是否临时请求触摸探索（读完已还原）才拿到内容。 */
    val touchExplorationBoosted: Boolean = false,
)

/** 无障碍服务可见窗口概况：可见显示器 ID 与窗口总数。 */
data class WindowSummary(
    val displayIds: List<Int> = emptyList(),
    val windowCount: Int = 0,
)

/** 自动抓取到的输入框快照：包含当前文字、提示、位置，供界面展示、文字输入/删除与模型判断。 */
data class InputFieldSnapshot(
    val displayId: Int,
    val packageName: String?,
    val text: String,
    val hint: String,
    val viewId: String?,
    val focused: Boolean,
    val boundsLeft: Int,
    val boundsTop: Int,
    val boundsRight: Int,
    val boundsBottom: Int,
    val capturedAt: Long = System.currentTimeMillis(),
) {
    val centerX: Int get() = (boundsLeft + boundsRight) / 2
    val centerY: Int get() = (boundsTop + boundsBottom) / 2

    /** 界面上显示用的短标签：优先提示语，其次已有文字，最后 viewId。 */
    fun displayLabel(): String = hint.trim().ifEmpty { text.trim() }.ifEmpty { viewId ?: "输入框" }.take(18)

    /** 给模型看的完整描述。 */
    fun summary(): String = buildString {
        append("输入框")
        viewId?.let { append(" #$it") }
        append("（中心($centerX,$centerY)，范围($boundsLeft,$boundsTop,$boundsRight,$boundsBottom)）")
        if (hint.isNotBlank()) append(" 提示「${hint.take(40)}」")
        if (text.isNotEmpty()) {
            append(" 当前内容「${text.take(80)}」")
        } else {
            append(if (hint.isNotBlank()) " 当前为空（提示语是占位提示，不是已输入内容）" else " 当前为空")
        }
        if (!focused) append("（节点未报告输入焦点，点击后可重试抓取）")
    }
}

/** 界面树里命中的「粘贴」按钮：中心坐标（无障碍点击失败时由调用方注入触控点击）+ 是否已用 ACTION_CLICK 点成功。 */
data class PasteButtonHit(
    val centerX: Int,
    val centerY: Int,
    val clicked: Boolean,
)

/** 三指上滑闪记时从无障碍服务取到的一屏快照：读屏文本 + 来源 + 截图是否落盘。 */
data class MemoryScreenSnapshot(
    val text: String,
    val packageName: String?,
    val windowTitle: String?,
    val screenshotSaved: Boolean,
)

/**
 * Vapor 的无障碍服务：读屏（遍历当前窗口的文本、描述与可点击控件），
 * 并在用户通过工具请求时执行点击、滑动、文本输入、全局动作与截屏。
 * 服务是否开启完全由用户在系统设置中控制。
 */
class VaporAccessibilityService : AccessibilityService() {
    /** 最近一次窗口切换的包名（active 窗口信息拿不到时的兜底来源）。 */
    @Volatile
    private var lastPackageName: String? = null

    /** 最近一次整屏 takeScreenshot 请求时间（uptimeMillis）：系统对整屏截图有 333ms 间隔限制。 */
    @Volatile
    private var lastDisplayShotAt: Long = 0L

    /** 最近一次窗口 takeScreenshotOfWindow 请求时间（uptimeMillis）：同一窗口的窗口截图有 333ms 间隔限制。 */
    @Volatile
    private var lastWindowShotAt: Long = 0L

    /** 自己通过 dispatchGesture 注入手势的屏蔽截止时间：这段窗口内的触摸事件不算「用户正在操作」。 */
    @Volatile
    private var injectedGestureUntil: Long = 0L

    /** 手势结束后再保留一小段的收尾时间：收尾的触摸事件不误判成用户操作，也先别落回悬浮窗。 */
    private val injectedGestureTailMs: Long = 240L

    /** 悬浮球 / 胶囊等无障碍浮层当前是否已通知切成「注入期间触摸穿透」。 */
    @Volatile
    private var injectionShieldActive: Boolean = false

    /** 到点自动结束注入保护（主线程）。 */
    private val endInjectionRunnable = Runnable {
        if (SystemClock.uptimeMillis() < injectedGestureUntil) return@Runnable
        injectedGestureUntil = 0L
        setInjectionShield(false)
    }

    /** 同步通知 app 层的悬浮球 / 悬浮胶囊：Agent 开始注入手势时整窗切成不接收触摸，结束后恢复。 */
    private fun setInjectionShield(active: Boolean) {
        if (injectionShieldActive == active) return
        injectionShieldActive = active
        for (listener in injectionShieldListeners) {
            runCatching { listener(active) }
        }
    }

    private fun isInjectedGestureActive(): Boolean =
        injectionShieldActive || SystemClock.uptimeMillis() < injectedGestureUntil

    private fun beginInjectedGesture(durationMs: Long) {
        val hold = durationMs.coerceAtLeast(60L) + injectedGestureTailMs
        injectedGestureUntil = SystemClock.uptimeMillis() + hold
        mainHandler.removeCallbacks(endInjectionRunnable)
        mainHandler.postDelayed(endInjectionRunnable, hold + 24L)
        // 必须在 dispatchGesture 之前切好：否则模型落在悬浮球 / 胶囊位置上的点击会被它们截走，
        // 既操作不到主屏应用，还可能误触悬浮球打开胶囊。
        setInjectionShield(true)
    }

    /** 手势注入失败或被取消：立刻撤掉穿透保护，不要一直把悬浮球 / 胶囊留在不可触摸状态。 */
    private fun abortInjectedGesture() {
        injectedGestureUntil = 0L
        mainHandler.removeCallbacks(endInjectionRunnable)
        setInjectionShield(false)
    }

    /**
     * 真正把手势交给系统注入：先等约两帧，让悬浮窗刚改的 FLAG_NOT_TOUCHABLE 写进系统的输入窗口表，
     * 保证 DOWN 从第一下起就落到底层应用，而不是先被旧的可触摸悬浮窗接住。
     */
    private fun dispatchInjectedGesture(gesture: GestureDescription, onDone: ((Boolean) -> Unit)? = null): Boolean {
        mainHandler.postDelayed({
            val ok = runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
            if (!ok) abortInjectedGesture()
            onDone?.invoke(ok)
        }, OVERLAY_SHIELD_SETTLE_MS)
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // 自动化 · 学习：录制期间把用户的点击 / 长按 / 输入 / 滑动 / 窗口切换及当时的界面树记成步骤。
        // Vapor 自己包名的事件（录制胶囊、结束提示）在 LearnRecorder 内被忽略：点击胶囊不计入步骤。
        runCatching { LearnRecorder.onAccessibilityEvent(event, this) }
        // 悬浮标注 / 小条内容变化时**不**触发读屏刷新：
        // 富界面应用的 WINDOW_CONTENT_CHANGED 一秒几十上百条，跟着刷新会把主线程和读屏一起拖慢好几秒；
        // 界面内容变化交给标注层自己的低频轮询兜底，这里只处理真正切窗的两种事件。
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                if (windowChangeListeners.isNotEmpty()) {
                    for (listener in windowChangeListeners) runCatching { listener() }
                }
            }
            else -> Unit
        }
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }
                if (pkg != null) lastPackageName = pkg
            }
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
                if (!isInjectedGestureActive()) UserInteractionMonitor.onTouchDown()
            }
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> {
                if (!isInjectedGestureActive()) UserInteractionMonitor.onTouchUp()
            }
        }
    }

    override fun onInterrupt() = Unit

    /** 系统解除绑定时立即标记为未连接，不等 onDestroy，避免检测把已断开的服务当成仍连接。 */
    override fun onUnbind(intent: Intent?): Boolean {
        if (active === this) {
            active = null
            runCatching { ForegroundOverlayBus.dismiss() }
        }
        return super.onUnbind(intent)
    }

    private var powerScope: CoroutineScope? = null

    /** 最近一次写入系统的订阅模式（true=完整模式，false=空闲省电模式）；null=尚未写入。 */
    @Volatile
    private var richModeApplied: Boolean? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
        // 省电：连接后先落一份空闲精简订阅（不订阅界面内容变化、不开启网页增强/不重要视图），
        // 只有真正要读屏树、录制学习或语音纠错时才临时升到完整订阅；不用再改 XML 默认配置。
        // 服务重连时系统可能重置订阅配置：清掉上次写入的标记，强制重新 setServiceInfo。
        richModeApplied = null
        applyPowerMode(richModeWanted())
        powerScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { powerScope = it }
        scope.launch {
            combine(ForegroundOverlayBus.state, LearnRecorder.state, richHolders) { fg, learn, holders ->
                fg.active || learn.recording || holders.isNotEmpty()
            }.distinctUntilChanged().collect { applyPowerMode(it) }
        }
    }

    /**
     * 按需切换无障碍订阅：空闲省电模式只保留窗口切换与触摸开始/结束这类低频事件，
     * 去掉 TYPE_WINDOW_CONTENT_CHANGED（任何应用滚动/动画/输入都会高频打扰本进程）与
     * FLAG_REQUEST_ENHANCED_WEB_ACCESSIBILITY（会让浏览器常驻开启无障碍 DOM，CPU 开销明显）等重标志。
     * 仍保留 FLAG_RETRIEVE_INTERACTIVE_WINDOWS，读屏/点击等调用在升档后可立即拿到窗口。
     */
    @Synchronized
    private fun applyPowerMode(rich: Boolean) {
        if (richModeApplied == rich) return
        // getServiceInfo() 通过 binder 拿回的是系统侧信息的完整副本（含 XML 里配置的截图能力等字段），
        // 就地改订阅相关字段再写回，其余能力保持不变。
        val next = runCatching { serviceInfo }.getOrNull() ?: return
        if (rich) {
            next.eventTypes = RICH_EVENT_TYPES
            next.flags = RICH_FLAGS
            next.notificationTimeout = RICH_NOTIFICATION_TIMEOUT_MS
        } else {
            next.eventTypes = IDLE_EVENT_TYPES
            next.flags = IDLE_FLAGS
            next.notificationTimeout = IDLE_NOTIFICATION_TIMEOUT_MS
        }
        next.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        if (runCatching { setServiceInfo(next) }.isSuccess) richModeApplied = rich
    }

    override fun onDestroy() {
        powerScope?.cancel()
        powerScope = null
        richModeApplied = null
        UserInteractionMonitor.reset()
        // 服务销毁时若还停在注入保护中，恢复悬浮球 / 胶囊可触摸，避免它们残留成点不动的死窗。
        injectedGestureUntil = 0L
        mainHandler.removeCallbacks(endInjectionRunnable)
        setInjectionShield(false)
        // 无障碍服务被关闭 / 重连时先暂停录制，避免后续步骤悄悄缺失；服务恢复后可在胶囊上继续。
        runCatching { if (LearnRecorder.isActive) LearnRecorder.pause() }
        runCatching {
            val wm = getSystemService(WindowManager::class.java)
            synchronized(overlayViews) {
                overlayViews.toList().forEach { view -> runCatching { wm?.removeView(view) } }
                overlayViews.clear()
            }
            synchronized(overlayParams) { overlayParams.clear() }
        }
        if (active === this) {
            active = null
            runCatching { ForegroundOverlayBus.dismiss() }
        }
        super.onDestroy()
    }

    /** 把当前活动窗口的可见节点压成逐行文本。必须在主线程调用。 */
    fun dumpActiveWindow(): String {
        // 与虚拟屏界面树统一走同一套无线界面树导出；极少数 ROM 没有窗口列表时退回活动窗口根节点。
        val tree = runCatching { dumpDisplayTree(Display.DEFAULT_DISPLAY, applicationOnly = true).text }.getOrDefault("")
        if (tree.isNotBlank()) return tree
        val root = foregroundAppRoot() ?: return ""
        val lines = ArrayList<String>()
        collectDisplayNode(root, depth = 0, budget = lines)
        return lines.joinToString("\n")
    }

    /**
     * 当前主屏上其他应用窗口里的短文本标签（按钮、标题、标签页等），给语音识别纠错做动态词表。
     * 跳过 Vapor 自己的窗口（包括小帮手浮层）。无障碍未连接时返回空。必须在主线程调用。
     */
    fun collectCurrentScreenLabels(limit: Int = 48): List<String> {
        val roots = runCatching { displayRoots(Display.DEFAULT_DISPLAY) }
            .getOrDefault(emptyList())
            .filter { root -> runCatching { root.packageName?.toString() }.getOrNull() != packageName }
        if (roots.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 32 || out.size >= limit) return
            val nodePkg = runCatching { node.packageName?.toString() }.getOrNull()
            if (nodePkg == packageName) return
            val rawLabels = sequenceOf(
                runCatching { node.text?.toString() }.getOrNull(),
                runCatching { node.contentDescription?.toString() }.getOrNull(),
            )
            for (raw in rawLabels) {
                if (out.size >= limit) break
                val label = raw?.trim().orEmpty()
                if (label.length in 2..16 && label.none { it.isWhitespace() || Character.isISOControl(it) }) {
                    out += label
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until count) {
                if (out.size >= limit) break
                walk(runCatching { node.getChild(i) }.getOrNull(), depth + 1)
            }
        }
        roots.forEach { walk(it, 0) }
        return out.toList()
    }

    /**
     * 导出指定 displayId（可以是后台虚拟屏）上所有窗口的无障碍界面树。
     * 用 getWindowsOnAllDisplays() 按显示器取窗口（getWindows() 只含默认/活动显示器，拿不到虚拟屏）；必须在主线程调用。
     * [applicationOnly] 为 true 时只保留应用窗口（主屏读屏/闪记用，避免混入状态栏、输入法等系统窗）。
     * [excludeOwn] 为 true 时额外跳过 Vapor 自己的窗口（不依赖浮层是否已注册，用于小帮手唤起前的原屏幕快照）。
     * [allowWithheldBoost] 为 true 时，读到「应用主动清空节点」的空壳窗口（如部分聊天应用）会临时请求一次触摸探索再重读；
     * 调试/对照可传 false 只看原始结果。
     */
    fun dumpDisplayTree(
        displayId: Int,
        applicationOnly: Boolean = false,
        excludeOwn: Boolean = false,
        allowWithheldBoost: Boolean = true,
    ): DisplayTreeDump {
        val first = dumpDisplayTreeOnce(displayId, applicationOnly, excludeOwn)
        if (!allowWithheldBoost || first.withheldPackages.isEmpty()) return first
        // 部分聊天应用只在设备处于读屏/触摸探索态时才给节点，否则只回一个空壳根节点。
        // 临时给自己的无障碍服务挂上「请求触摸探索」标志，等系统状态翻转后重读一次，读完立刻还原。
        val boosted = dumpWithTouchExplorationBoost { dumpDisplayTreeOnce(displayId, applicationOnly, excludeOwn) }
        return if (boosted != null && boosted.withheldPackages.size < first.withheldPackages.size) {
            boosted.copy(touchExplorationBoosted = true)
        } else {
            first
        }
    }

    private fun dumpDisplayTreeOnce(displayId: Int, applicationOnly: Boolean, excludeOwn: Boolean): DisplayTreeDump {
        // 低版本兼容：Android 10 及以下没有 windowsOnAllDisplays() / getRootInActiveWindow(displayId) / 无障碍截屏，
        // 只能读默认显示器：窗口列表用 getWindows()，兜底根节点用 rootInActiveWindow；虚拟屏本身要求 Android 14+，低版本不存在多显示器读屏需求。
        val legacy = !LowSdkPolicy.supportsScreenCapture
        if (legacy && displayId != Display.DEFAULT_DISPLAY) return DisplayTreeDump(0, "")
        val byDisplay = if (legacy) null else runCatching { windowsOnAllDisplays }.getOrNull()
        val availableIds = if (legacy) {
            listOf(Display.DEFAULT_DISPLAY)
        } else {
            byDisplay?.let { arr -> (0 until arr.size()).map { arr.keyAt(it) } }.orEmpty()
        }
        val displayWindows = if (legacy) {
            runCatching { windows }.getOrNull().orEmpty()
        } else {
            byDisplay?.get(displayId).orEmpty().ifEmpty {
                // 兜底：部分 ROM 的 windows 列表也会带其他显示器的窗口。
                runCatching { windows }.getOrNull().orEmpty().filter { w ->
                    runCatching { w.displayId == displayId }.getOrDefault(false)
                }
            }
        }
        // 系统小帮手浮层盖在主屏上时，界面树要读的是浮层背后用户原本的屏幕，不能把 Vapor 自己的浮层窗口读进去；
        // 学习录制期间还要跳过录制胶囊这类无障碍浮层窗口，让界面树还原成用户真正在操作的应用。
        val filterOwn = OverlayOcclusion.isRegistered || excludeOwn
        val visibleWindows = when {
            displayId != Display.DEFAULT_DISPLAY -> displayWindows
            filterOwn -> displayWindows.filterNot { w ->
                runCatching { w.root?.packageName?.toString() == packageName }.getOrDefault(false) ||
                    isHelperOverlayWindow(w) ||
                    isHiddenOwnHelperWindow(w) ||
                    (excludeOwn && isOwnAccessibilityOverlayWindow(w))
            }
            LearnRecorder.isActive -> displayWindows.filterNot { isOwnAccessibilityOverlayWindow(it) }
            // 悬浮球 / 胶囊等 Vapor 自己的无障碍浮层窗口永远不属于用户屏幕（锁屏 / 主屏应用界面树都一样），一律过滤掉，
            // 避免模型把助手自己的悬浮控件当成待操作的应用内容。
            else -> displayWindows.filterNot { isOwnAccessibilityOverlayWindow(it) }
        }
        val appWindows = visibleWindows.filter { runCatching { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.getOrDefault(false) }
        val target = when {
            // 小帮手浮层在时，applicationOnly 读屏若拿不到应用窗，宁可退回 getRootInActiveWindow 也不能把状态栏当成应用界面返回。
            applicationOnly && appWindows.isNotEmpty() -> appWindows
            applicationOnly && filterOwn && displayId == Display.DEFAULT_DISPLAY -> emptyList()
            else -> visibleWindows
        }
        val activeRoot by lazy {
            if (legacy) {
                runCatching { rootInActiveWindow }.getOrNull()
            } else {
                runCatching { getRootInActiveWindow(displayId) }.getOrNull()
            }
        }
        if (target.isEmpty()) {
            // 某些 ROM 的全显示器窗口列表不含自定义虚拟屏，直接向系统请求该 displayId 的活动窗口根节点。
            val root = activeRoot
            if (root == null || root.packageName == null) return DisplayTreeDump(0, "", availableIds)
            val rootPkg = root.packageName.toString()
            // 小帮手浮层 / 悬浮球 / 胶囊等 Vapor 自己的窗口成为活动根节点时，不能把它当作用户屏幕读给模型。
            if (displayId == Display.DEFAULT_DISPLAY && rootPkg == packageName && (filterOwn || applicationOnly)) {
                return DisplayTreeDump(0, "", availableIds)
            }
            val lines = ArrayList<String>()
            val editables = ArrayList<DisplayEditableField>()
            val pkg = rootPkg
            lines.add("窗口 #active type=APPLICATION pkg=$pkg active=true（来自 getRootInActiveWindow(displayId)）")
            collectDisplayNode(root, 1, lines, editables)
            val withheld = if (isWithheldRoot(root, packageName)) listOf(pkg) else emptyList()
            return DisplayTreeDump(
                windowCount = 1,
                text = decorateMainDisplayText(displayId, lines.joinToString("\n")),
                availableDisplayIds = availableIds,
                editableFields = editables,
                activePackage = pkg,
                activeTitle = "",
                windowSignature = "active|$pkg",
                withheldPackages = withheld,
            )
        }
        val lines = ArrayList<String>()
        val editables = ArrayList<DisplayEditableField>()
        val signature = ArrayList<String>()
        val withheld = ArrayList<String>()
        var activePkg = ""
        var activeTitle = ""
        target.sortedWith(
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
                "窗口 #${window.id} type=${windowTypeName(window.type)} pkg=${pkg.ifBlank { "?" }}" +
                    (if (title.isNotBlank()) " title=「$title」" else "") +
                    " active=${runCatching { window.isActive }.getOrDefault(false)}" +
                    " bounds=(${bounds.left},${bounds.top},${bounds.right},${bounds.bottom})",
            )
            val isImeWindow = runCatching { window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }.getOrDefault(false)
            if (root == null) {
                lines.add("  （无法读取该窗口的根节点）")
            } else if (isImeWindow) {
                // 输入法窗口的几十个按键节点对理解界面没有帮助，还挤占节点预算；只保留窗口行说明键盘已弹出。
                lines.add("  （输入法窗口：键盘已弹出，按键节点已略）")
            } else {
                if (isWithheldRoot(root, packageName)) withheld += pkg
                collectDisplayNode(root, 1, lines, editables)
            }
        }
        return DisplayTreeDump(
            windowCount = target.size,
            text = decorateMainDisplayText(displayId, lines.joinToString("\n")),
            availableDisplayIds = availableIds,
            editableFields = editables,
            activePackage = activePkg,
            activeTitle = activeTitle,
            windowSignature = signature.joinToString("||"),
            withheldPackages = withheld.distinct(),
        )
    }

    /**
     * 临时把自己的无障碍服务切到「请求触摸探索」并执行 [block]，结束后无条件还原原 flags。
     * 系统翻转 touch exploration 是异步的：最多轮询 [TOUCH_EXPLORATION_WAIT_MS]；没翻转成功返回 null（不改全局状态）。
     * 已经处于触摸探索态（用户在开 TalkBack / 随选朗读）时直接返回 null，不重复请求。
     */
    private fun <T> dumpWithTouchExplorationBoost(block: () -> T): T? {
        val am = runCatching { getSystemService(AccessibilityManager::class.java) }.getOrNull() ?: return null
        if (am.isTouchExplorationEnabled) return null
        val flag = AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
        val base = runCatching { serviceInfo }.getOrNull() ?: return null
        if ((base.flags and flag) != 0) return null
        val boosted = runCatching { serviceInfo }.getOrNull() ?: base
        boosted.flags = base.flags or flag
        // 系统只对「朗读反馈（FEEDBACK_SPOKEN）+ 请求触摸探索」的服务翻转触摸探索状态，缺一不可。
        boosted.feedbackType = AccessibilityServiceInfo.FEEDBACK_SPOKEN
        if (!runCatching { setServiceInfo(boosted) }.isSuccess) return null
        val waitStart = SystemClock.uptimeMillis()
        try {
            var flipped = am.isTouchExplorationEnabled
            while (!flipped && SystemClock.uptimeMillis() - waitStart < TOUCH_EXPLORATION_WAIT_MS) {
                SystemClock.sleep(30L)
                flipped = am.isTouchExplorationEnabled
            }
            lastBoostDiag = "requested=true flipped=$flipped waitMs=${SystemClock.uptimeMillis() - waitStart}"
            if (!flipped) return null
            return block()
        } finally {
            val restore = runCatching { serviceInfo }.getOrNull()
            if (restore != null) {
                restore.flags = restore.flags and flag.inv()
                restore.feedbackType = base.feedbackType
                runCatching { setServiceInfo(restore) }
            }
            lastBoostDiag += " restoredTouchExploration=${am.isTouchExplorationEnabled}"
        }
    }

    /**
     * 主屏界面树头部加一行屏幕几何信息（源分辨率 / 状态栏 / 导航栏 / 刘海偏移），
     * 由 ForegroundModelSpace 按读屏图比例换算成当前坐标空间，供模型识别顶部系统栏/刘海位置；虚拟屏不适用。
     */
    private fun decorateMainDisplayText(displayId: Int, text: String): String {
        if (displayId != Display.DEFAULT_DISPLAY || text.isEmpty()) return text
        val header = runCatching { ScreenGeometry.from(applicationContext).toHeaderLine() }.getOrDefault("")
        return if (header.isEmpty()) text else "$header\n$text"
    }

    /** 无障碍窗口是否就是 Vapor 自己的系统小帮手浮层（靠浮层内容里的标记识别）。 */
    private fun isHelperOverlayWindow(window: AccessibilityWindowInfo): Boolean {
        val root = runCatching { window.root }.getOrNull() ?: return false
        if (root.packageName?.toString() != packageName) return false
        return runCatching { containsOverlayMarker(root, 0) }.getOrDefault(false)
    }

    /**
     * 读屏前浮层被临时隐藏（decorView INVISIBLE + alpha=0）后，无障碍窗口列表里仍挂着这个 APPLICATION 窗口，
     * 但它的 root 已经取不到（pkg 显示成 ?，浮层标记也读不出来），靠包名/标记都过滤不掉，
     * 结果会把 Vapor 自己的「系统小帮手」当成主屏界面返回给模型（窗口 ... pkg=? title=「系统小帮手」+ 无法读取该窗口的根节点）。
     * 这里用窗口标题兜底把它认出来跳过。
     */
    private fun isHiddenOwnHelperWindow(window: AccessibilityWindowInfo): Boolean {
        val type = runCatching { window.type }.getOrDefault(-1)
        if (type != AccessibilityWindowInfo.TYPE_APPLICATION) return false
        if (runCatching { window.root }.getOrNull() != null) return false
        val title = runCatching { window.title?.toString() }.getOrNull()
        return OverlayOcclusion.isHelperWindowTitle(title)
    }

    /** 无障碍窗口是否是 Vapor 自己挂的无障碍浮层（录制胶囊 / 前台悬浮球等 TYPE_ACCESSIBILITY_OVERLAY）。 */
    private fun isOwnAccessibilityOverlayWindow(window: AccessibilityWindowInfo): Boolean {
        val type = runCatching { window.type }.getOrDefault(-1)
        if (type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) return false
        return runCatching { window.root?.packageName?.toString() == packageName }.getOrDefault(false)
    }

    /** 学习录制：导出主屏当前应用的界面树（已跳过 Vapor 自己的无障碍浮层窗口）。必须在主线程调用。 */
    fun dumpLearnTree(): String = runCatching { dumpDisplayTree(Display.DEFAULT_DISPLAY, applicationOnly = true).text }.getOrDefault("")

    /**
     * 结构化界面树快照（自动化组对外接口）：窗口元信息取自 [dumpDisplayTree]，节点树经 [UiTreeMapper] 映射。
     * 坐标一律为源显示器像素空间，与 tap / swipe 手势同一坐标系。必须在主线程调用。
     */
    fun buildUiTreeSnapshot(displayId: Int): UiTreeSnapshot {
        val dump = dumpDisplayTree(displayId)
        val roots = displayRoots(displayId)
        return UiTreeSnapshot(
            displayId = displayId,
            windowCount = dump.windowCount,
            activePackage = dump.activePackage,
            activeTitle = dump.activeTitle,
            windowSignature = dump.windowSignature,
            availableDisplayIds = dump.availableDisplayIds,
            nodes = UiTreeMapper.fromRoots(roots),
        )
    }

    /** 悬浮标注轻量读树的窗口根节点集合（必须在主线程取，取根节点很快；遍历映射放到后台线程做）。 */
    class OverlayRoots(
        val roots: List<AccessibilityNodeInfo>,
        val activePackage: String,
        val signature: String,
    )

    /**
     * 收集当前显示器上的应用窗口根节点给悬浮标注用（必须在主线程调用，只做窗口枚举 + 取 root，很快）：
     * - 只取 TYPE_APPLICATION 窗口（跳过 Vapor 自己的悬浮胶囊/标注窗、状态栏、输入法）；
     * - 按是否活动 / 层级排序，活动窗口包名作为 activePackage。
     * 节点树遍历（可能很大，例如内容类应用）必须放到后台线程：见 [UiTreeMapper.fromRoots] 的调用方 [captureOverlayTree]。
     */
    fun collectOverlayRoots(displayId: Int): OverlayRoots {
        val legacy = !LowSdkPolicy.supportsScreenCapture
        val byDisplay = if (legacy) null else runCatching { windowsOnAllDisplays }.getOrNull()
        val displayWindows = byDisplay?.get(displayId).orEmpty().ifEmpty {
            runCatching { windows }.getOrNull().orEmpty().filter { w ->
                runCatching { w.displayId == displayId }.getOrDefault(false)
            }
        }
        val appWindows = displayWindows
            .filter { w ->
                runCatching { w.type == AccessibilityWindowInfo.TYPE_APPLICATION }.getOrDefault(false) &&
                    !runCatching { w.root?.packageName?.toString() == packageName }.getOrDefault(false)
            }
            .sortedWith(
                compareByDescending<AccessibilityWindowInfo> { runCatching { it.isActive }.getOrDefault(false) }
                    .thenByDescending { runCatching { it.layer }.getOrDefault(0) },
            )
        val roots = ArrayList<AccessibilityNodeInfo>()
        val signature = ArrayList<String>()
        var activePkg = ""
        for (window in appWindows) {
            val root = runCatching { window.root }.getOrNull()?.takeIf { it.packageName != null } ?: continue
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg == packageName) continue
            roots += root
            if (activePkg.isEmpty() || runCatching { window.isActive }.getOrDefault(false)) activePkg = pkg
            signature += "${window.id}|${window.type}|$pkg"
        }
        if (roots.isEmpty()) {
            // 部分 ROM 的窗口列表拿不到应用窗：退回活动窗口根节点（仍排除自己）。
            val root = runCatching {
                if (legacy) rootInActiveWindow else getRootInActiveWindow(displayId)
            }.getOrNull()
            val pkg = root?.packageName?.toString().orEmpty()
            if (root != null && pkg.isNotBlank() && pkg != packageName) {
                roots += root
                activePkg = pkg
                signature += "active|$pkg"
            }
        }
        return OverlayRoots(roots = roots, activePackage = activePkg, signature = signature.joinToString("||"))
    }

    /**
     * 悬浮标注用的轻量界面树快照（比 [buildUiTreeSnapshot] 快很多）：
     * - 只取应用窗口、不拼界面树文本、**不触发「触摸探索」重读**；
     * - **必须在主线程调用**；大工程的界面（富界面应用等）在主线程遍历会卡住整个进程，外部请优先用后台线程映射的 [captureOverlayTree]。
     */
    fun buildOverlayTreeSnapshot(displayId: Int): UiTreeSnapshot = overlaySnapshotOf(displayId, collectOverlayRoots(displayId))

    private fun overlaySnapshotOf(displayId: Int, data: OverlayRoots): UiTreeSnapshot = UiTreeSnapshot(
        displayId = displayId,
        windowCount = data.roots.size,
        activePackage = data.activePackage,
        activeTitle = "",
        windowSignature = data.signature,
        availableDisplayIds = listOf(displayId),
        nodes = if (data.roots.isEmpty()) emptyList() else UiTreeMapper.fromRoots(data.roots),
    )

    private fun containsOverlayMarker(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 12) return false
        val desc = runCatching { node.contentDescription?.toString() }.getOrNull()
        if (desc != null && desc.contains(OverlayOcclusion.OVERLAY_MARKER)) return true
        val text = runCatching { node.text?.toString() }.getOrNull()
        if (text != null && text.contains(OverlayOcclusion.OVERLAY_MARKER)) return true
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (containsOverlayMarker(child, depth + 1)) return true
        }
        return false
    }

    /** 无障碍服务当前可见的显示器与窗口统计（检测机制用；必须在主线程调用）。 */
    fun windowSummary(): WindowSummary {
        // 低版本兼容：Android 10 及以下没有 windowsOnAllDisplays()，只统计默认显示器上的 getWindows()。
        if (!LowSdkPolicy.supportsScreenCapture) {
            val count = runCatching { windows }.getOrNull().orEmpty().size
            return WindowSummary(displayIds = listOf(Display.DEFAULT_DISPLAY), windowCount = count)
        }
        val byDisplay = runCatching { windowsOnAllDisplays }.getOrNull() ?: return WindowSummary()
        val ids = (0 until byDisplay.size()).map { byDisplay.keyAt(it) }.sorted()
        var count = 0
        for (i in 0 until byDisplay.size()) {
            count += byDisplay.valueAt(i)?.size ?: 0
        }
        return WindowSummary(displayIds = ids, windowCount = count)
    }

    /** 指定显示器上的窗口数（不做界面树遍历，用于虚拟屏健康检测）。 */
    fun windowCountOn(displayId: Int): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
        val byDisplay = runCatching { windowsOnAllDisplays }.getOrNull()
        val fromMap = byDisplay?.get(displayId)?.size ?: 0
        if (fromMap > 0) return fromMap
        return runCatching { windows }.getOrNull().orEmpty().count { w ->
            runCatching { w.displayId == displayId }.getOrDefault(false)
        }
    }

    /** 归集指定显示器上所有窗口的根节点（供输入框抓取使用；必须在主线程调用）。 */
    private fun displayRoots(displayId: Int): List<AccessibilityNodeInfo> {
        // 低版本兼容：Android 10 及以下只有默认显示器的 getWindows() / rootInActiveWindow，没有按显示器枚举窗口的接口。
        val legacy = !LowSdkPolicy.supportsScreenCapture
        if (legacy && displayId != Display.DEFAULT_DISPLAY) return emptyList()
        val displayWindows = if (legacy) {
            runCatching { windows }.getOrNull().orEmpty()
        } else {
            val byDisplay = runCatching { windowsOnAllDisplays }.getOrNull()
            byDisplay?.get(displayId).orEmpty().ifEmpty {
                runCatching { windows }.getOrNull().orEmpty().filter { w ->
                    runCatching { w.displayId == displayId }.getOrDefault(false)
                }
            }
        }
        val roots = ArrayList<AccessibilityNodeInfo>()
        displayWindows.sortedWith(compareByDescending<AccessibilityWindowInfo> { it.isActive }.thenBy { it.type })
            .forEach { w ->
                runCatching { w.root }.getOrNull()?.takeIf { it.packageName != null }?.let { roots += it }
            }
        if (roots.isEmpty()) {
            val activeRoot = runCatching {
                if (legacy) rootInActiveWindow else getRootInActiveWindow(displayId)
            }.getOrNull()
            if (activeRoot != null) roots += activeRoot
        }
        return roots
    }

    private fun collectEditableNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (node == null || depth > 48 || out.size >= 120) return
        if (runCatching { node.isEditable && node.isVisibleToUser && node.isEnabled }.getOrDefault(false)) {
            out += node
        }
        for (i in 0 until node.childCount) {
            if (out.size >= 120) break
            collectEditableNodes(node.getChild(i), out, depth + 1)
        }
    }

    /** 输入框提示：优先 hintText，其次 contentDescription（去空白、去空）。 */
    private fun inputNodeHint(node: AccessibilityNodeInfo): String = sequenceOf(
        runCatching { node.hintText?.toString() }.getOrNull(),
        runCatching { node.contentDescription?.toString() }.getOrNull(),
    ).mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }.firstOrNull().orEmpty()

    /** 输入框真实文字：与提示语相同的节点文字只是占位提示（placeholder），按空内容处理。 */
    private fun inputNodeText(node: AccessibilityNodeInfo): String {
        val raw = runCatching { node.text?.toString() }.getOrNull()
        return TextInputFlow.effectiveText(raw, inputNodeHint(node))
    }

    /**
     * 自动抓取输入框：优先返回点击坐标落点所在的可编辑节点（用户/Agent 点击输入框时触发），
     * 没有点击坐标时取当前输入焦点或第一个可编辑节点。必须在主线程调用。
     */
    fun captureInputField(displayId: Int, tapX: Float? = null, tapY: Float? = null): InputFieldSnapshot? {
        // 非默认显示器（虚拟屏）只在 Android 11+ 可用；默认显示器走 displayRoots 里的低版本兼容路径。
        val roots = displayRoots(displayId)
        if (roots.isEmpty()) return null
        val editable = ArrayList<AccessibilityNodeInfo>()
        roots.forEach { collectEditableNodes(it, editable) }
        if (editable.isEmpty()) return null
        val focusedNode = roots.firstNotNullOfOrNull { root ->
            runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
                .getOrNull()
                ?.takeIf { runCatching { it.isEditable && it.isVisibleToUser }.getOrDefault(false) }
        } ?: editable.firstOrNull { runCatching { it.isFocused }.getOrDefault(false) }
        val hit = if (tapX != null && tapY != null) {
            editable.mapNotNull { node ->
                val r = Rect()
                runCatching { node.getBoundsInScreen(r) }.getOrNull()
                if (r.contains(tapX.toInt(), tapY.toInt())) {
                    val area = (r.width() * r.height()).coerceAtLeast(1)
                    node to area
                } else null
            }.minByOrNull { it.second }?.first
        } else null
        val target = when {
            tapX != null || tapY != null -> hit ?: focusedNode
            else -> focusedNode ?: editable.firstOrNull()
        } ?: return null
        val rect = Rect()
        runCatching { target.getBoundsInScreen(rect) }
        val pkg = target.packageName?.toString()?.takeIf { it.isNotBlank() }
            ?: roots.firstOrNull()?.packageName?.toString()?.takeIf { it.isNotBlank() }
        val hint = inputNodeHint(target)
        return InputFieldSnapshot(
            displayId = displayId,
            packageName = pkg,
            text = inputNodeText(target),
            hint = hint,
            viewId = runCatching { target.viewIdResourceName }.getOrNull()?.substringAfterLast('/'),
            focused = runCatching { target.isFocused }.getOrDefault(false),
            boundsLeft = rect.left,
            boundsTop = rect.top,
            boundsRight = rect.right,
            boundsBottom = rect.bottom,
        )
    }

    /**
     * 通过无障碍 ACTION_SET_TEXT 直接给指定显示器上的焦点输入框写入 [text]（整段替换）。
     * 用于注入通道（按键/粘贴）被自定义控件静默丢弃时的兜底写入；成功返回 true。必须在主线程调用。
     */
    fun setTextOnDisplay(displayId: Int, text: String): Boolean {
        // 默认显示器在 Android 10 及以下走 displayRoots 里的 getWindows() 兼容路径；非默认显示器仍要求 Android 11+。
        val roots = displayRoots(displayId)
        if (roots.isEmpty()) return false
        val editable = ArrayList<AccessibilityNodeInfo>()
        roots.forEach { collectEditableNodes(it, editable) }
        val target = roots.firstNotNullOfOrNull { root ->
            runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                ?.takeIf { runCatching { it.isEditable }.getOrDefault(false) }
        } ?: editable.firstOrNull { runCatching { it.isFocused }.getOrDefault(false) } ?: editable.firstOrNull() ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
    }

    /** 通过无障碍 ACTION_SET_TEXT 清空当前虚拟屏输入框；成功返回 true，失败/找不到输入框返回 false。 */
    fun clearTextOnDisplay(displayId: Int): Boolean = setTextOnDisplay(displayId, "")

    /**
     * 在指定显示器界面树里找可见的「粘贴」按钮（文字 / 描述恰为 粘贴 / Paste 的节点或其可点击祖先）并尝试点击。
     * 优先用无障碍 ACTION_CLICK；点不动时返回中心坐标，由调用方注入触控点击。找不到返回 null。必须在主线程调用。
     */
    fun clickPasteButtonOnDisplay(displayId: Int): PasteButtonHit? {
        // 默认显示器在 Android 10 及以下走 displayRoots 里的 getWindows() 兼容路径；非默认显示器仍要求 Android 11+。
        val roots = displayRoots(displayId)
        if (roots.isEmpty()) return null
        val hits = ArrayList<AccessibilityNodeInfo>()
        roots.forEach { collectPasteButtons(it, hits) }
        val target = hits.firstOrNull() ?: return null
        val clickable = generateSequence(target) { runCatching { it.parent }.getOrNull() }
            .take(8)
            .firstOrNull { runCatching { it.isClickable }.getOrDefault(false) }
        val rect = Rect()
        runCatching { target.getBoundsInScreen(rect) }
        val clicked = clickable != null &&
            runCatching { clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        return PasteButtonHit(rect.centerX(), rect.centerY(), clicked)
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
        for (i in 0 until node.childCount) {
            if (out.size >= 12) break
            collectPasteButtons(runCatching { node.getChild(i) }.getOrNull(), out, depth + 1)
        }
    }

    private fun windowTypeName(type: Int): String = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "APPLICATION"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "SYSTEM"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "IME"
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "ACCESSIBILITY_OVERLAY"
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "SPLIT_SCREEN_DIVIDER"
        AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> "MAGNIFICATION_OVERLAY"
        else -> type.toString()
    }

    /**
     * 把节点压成紧凑的一行（模型每步都会重读整棵树，格式必须省 token）：
     * `缩进(1 空格/层，最多 6 层)「文字」#id[标记]<控件类型>提示「hint」(中心x,中心y)`。
     * 标记用完整中文词、竖线分隔：可点击｜可长按｜可输入｜可滚动｜已勾选｜未勾选｜已选中｜已聚焦｜禁用。
     * 不用「点长输焦」这类单字缩写：中文模型经常拆不开，误以为是一个词。
     * 无文字的节点尽量用 hintText 或控件类名补足语义；可编辑节点同时登记进 [editables] 供头部汇总。
     * 不再输出 (l,t,r,b) 四至和「（无文字）」占位；tap/swipe 用中心坐标即可。
     */
    private fun collectDisplayNode(
        node: AccessibilityNodeInfo?,
        depth: Int,
        budget: MutableList<String>,
        editables: MutableList<DisplayEditableField>? = null,
        compaction: DisplayTreeCompaction = DisplayTreeCompaction(),
        insideWebView: Boolean = false,
    ) {
        if (node == null || depth > MAX_DISPLAY_DEPTH || budget.size >= MAX_DISPLAY_NODES) return
        val rawLabel = node.text?.toString()?.trim().orEmpty()
        val rawDescription = node.contentDescription?.toString()?.trim().orEmpty()
        val rawStateDescription = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { node.stateDescription?.toString() }.getOrNull()?.trim().orEmpty()
        } else {
            ""
        }
        val identifier = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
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
        // Chromium WebView 偶尔把真实文字节点报成不可见：进入 WebView 容器后放宽可见性判定，
        // 但仍要求节点有非空 bounds，避免把离屏 / 失效节点读进树。
        val visibleEffective = visible || (insideWebView && hasBounds)
        val interactive = clickable || longClickable || editable || scrollable || checkable
        if (visibleEffective && (shown.isNotEmpty() || interactive || webView)) {
            val flags = buildList {
                if (clickable) add("可点击")
                if (longClickable) add("可长按")
                if (editable) add("可输入")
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
                    DisplayEditableField(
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
            collectDisplayNode(node.getChild(index), depth + 1, budget, editables, compaction, insideWebView || webView)
        }
    }

    private fun collect(node: AccessibilityNodeInfo?, depth: Int, budget: MutableList<String>) {
        if (node == null || depth > MAX_DEPTH || budget.size >= MAX_NODES) return
        val label = node.text?.toString()?.trim().orEmpty()
        val description = node.contentDescription?.toString()?.trim().orEmpty()
        val identifier = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
        val shown = when {
            label.isNotEmpty() && description.isNotEmpty() && label != description -> "$label（$description）"
            label.isNotEmpty() -> label
            description.isNotEmpty() -> description
            else -> ""
        }
        if (shown.isNotEmpty() || node.isClickable) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val flags = buildList {
                if (node.isClickable) add("可点击")
                if (node.isEditable) add("可编辑")
                if (node.isEnabled.not()) add("禁用")
            }
            val tag = if (identifier.isNotEmpty()) " #$identifier" else ""
            val flagsText = if (flags.isEmpty()) "" else " [${flags.joinToString("、")}]"
            val line = "${"  ".repeat(depth)}「${shown.ifEmpty { "（无文字）" }}」$tag$flagsText (${rect.left},${rect.top},${rect.right},${rect.bottom})"
            budget += line
        }
        for (index in 0 until node.childCount) {
            if (budget.size >= MAX_NODES) break
            collect(node.getChild(index), depth + 1, budget)
        }
    }

    // region 无障碍动作

    /**
     * 主屏真正在前台的应用（非 Vapor 自己）的根节点。
     * 用户刚点过悬浮球 / 胶囊时，rootInActiveWindow 可能短暂变成 Vapor 自己的无障碍悬浮窗；
     * click_text / text 输入必须退回底层应用窗口，绝不能把模型的操作落到助手自己的悬浮控件上。
     */
    private fun foregroundAppRoot(): AccessibilityNodeInfo? {
        val own = packageName
        val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
        val activePkg = runCatching { activeRoot?.packageName?.toString() }.getOrNull()
        if (activeRoot != null && activePkg != null && activePkg != own) return activeRoot
        return runCatching { windows }.getOrNull().orEmpty()
            .asSequence()
            .filter { w -> runCatching { w.type == AccessibilityWindowInfo.TYPE_APPLICATION }.getOrDefault(false) }
            .sortedByDescending { w -> runCatching { w.layer }.getOrDefault(0) }
            .mapNotNull { w -> runCatching { w.root }.getOrNull() }
            .firstOrNull { r ->
                val pkg = runCatching { r.packageName?.toString() }.getOrNull()
                !pkg.isNullOrBlank() && pkg != own
            }
    }

    /** 在当前窗口查找匹配 text 或 contentDescription 的节点并点击（节点自身不可点时向上找可点击祖先）。 */
    fun clickByText(text: String, exact: Boolean, index: Int): String {
        val root = foregroundAppRoot() ?: return "当前没有活动窗口"
        val matches = ArrayList<AccessibilityNodeInfo>()
        search(root, text, exact, matches)
        if (matches.isEmpty()) return "没有找到文字匹配「$text」的控件"
        val target = matches.getOrNull(index) ?: return "共找到 ${matches.size} 个匹配「$text」的控件，idx=$index 超出范围"
        var clickable: AccessibilityNodeInfo? = target
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        val node = clickable ?: if (target.isClickable) target else null
        if (node == null) return "找到「$text」但该控件及其父控件都不可点击"
        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }
        val cx = rect.centerX().toFloat()
        val cy = rect.centerY().toFloat()
        val clickedByAction = runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        val ok = clickedByAction || runCatching { tapAt(cx, cy) }.getOrDefault(false)
        if (clickedByAction) {
            // 无障碍 ACTION_CLICK 不走 dispatchGesture，也要在控件中心补一枚点击水波，证明点了哪里。
            emitForegroundTouchEffect(swipe = false, sx = cx, sy = cy, ex = cx, ey = cy, longPress = false, durationMs = 60)
        }
        return if (ok) "已点击「$text」（第 ${index + 1}/${matches.size} 个匹配）" else "点击「$text」失败：控件可能已失效"
    }

    /** 把真实主屏像素坐标归一化后发给前台手势可视化悬浮层（与虚拟屏画布同一套动画）。 */
    private fun emitForegroundTouchEffect(
        swipe: Boolean,
        sx: Float,
        sy: Float,
        ex: Float,
        ey: Float,
        longPress: Boolean,
        durationMs: Int,
    ) {
        runCatching {
            val wm = getSystemService(WindowManager::class.java)
            val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) wm?.currentWindowMetrics?.bounds else null
            val dm = resources.displayMetrics
            val width = (bounds?.width() ?: dm.widthPixels).coerceAtLeast(1).toFloat()
            val height = (bounds?.height() ?: dm.heightPixels).coerceAtLeast(1).toFloat()
            ForegroundTouchEffectBus.emit(
                swipe = swipe,
                startX = sx / width,
                startY = sy / height,
                endX = ex / width,
                endY = ey / height,
                longPress = longPress,
                durationMs = durationMs,
            )
        }
    }

    private fun search(node: AccessibilityNodeInfo?, text: String, exact: Boolean, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null || out.size >= 40) return
        val label = node.text?.toString()?.trim().orEmpty()
        val description = node.contentDescription?.toString()?.trim().orEmpty()
        val hit = if (exact) label == text || description == text else label.contains(text) || description.contains(text)
        if (hit && node.isVisibleToUser) out += node
        for (index in 0 until node.childCount) {
            if (out.size >= 40) break
            search(node.getChild(index), text, exact, out)
        }
    }

    /** 单点点击；成功后 wait=true 会等待动作完成再返回。普通点击随机 55–125ms，并带 ≤1px 落点微偏移。 */
    fun tapAt(x: Float, y: Float): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat().coerceAtLeast(1f)
        val h = metrics.heightPixels.toFloat().coerceAtLeast(1f)
        val safeX = x.coerceIn(0f, w - 1f)
        val safeY = y.coerceIn(0f, h - 1f)
        val point = HumanizedInput.jitterPoint(safeX, safeY, w, h)
        val ms = HumanizedInput.tapDurationMs(60L)
        beginInjectedGesture(ms)
        val path = Path().apply { moveTo(point.x, point.y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, ms)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchInjectedGesture(gesture) { ok ->
            if (ok) {
                emitForegroundTouchEffect(
                    swipe = false, sx = point.x, sy = point.y, ex = point.x, ey = point.y,
                    longPress = false, durationMs = ms.toInt(),
                )
            }
        }
    }

    /**
     * 同一位置的快速双击：两次点击在 ~250–340ms 内连着发完，落在系统双击识别窗口（300ms，从第一下抬指到第二下落指）内。
     * 必须一次动作连着发——拆成两次工具调用会被动作间拟人化间隔（≥650ms）拉开，应用只会当成两次单击。
     * 第一下手势完成后间隔 [intervalMs] 毫秒在同一个落点再发第二下。
     */
    fun doubleTapAt(x: Float, y: Float, intervalMs: Long = 90L): Boolean {
        val metrics = resources.displayMetrics
        val point = HumanizedInput.jitterPoint(
            x, y, metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat(),
        )
        val ms = HumanizedInput.tapDurationMs(45L)
        val gap = intervalMs.coerceIn(40L, 140L)
        beginInjectedGesture(ms * 2 + gap)
        val path = Path().apply { moveTo(point.x, point.y) }
        fun tapGesture(): GestureDescription =
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, ms))
                .build()
        return dispatchInjectedGesture(tapGesture()) { ok ->
            if (!ok) return@dispatchInjectedGesture
            emitForegroundTouchEffect(
                swipe = false, sx = point.x, sy = point.y, ex = point.x, ey = point.y,
                longPress = false, durationMs = (ms * 2 + gap).toInt(),
            )
            mainHandler.postDelayed({
                val secondOk = runCatching { dispatchGesture(tapGesture(), null, null) }.getOrDefault(false)
                if (!secondOk) abortInjectedGesture()
            }, gap)
        }
    }

    /** 在 (x,y) 按住 durationMs 毫秒（主屏前台长按 / 拖拽起手）。 */
    fun pressAt(x: Float, y: Float, durationMs: Long): Boolean {
        val holdMs = HumanizedInput.longPressHoldMs(durationMs)
        beginInjectedGesture(holdMs)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, holdMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchInjectedGesture(gesture) { ok ->
            if (ok) {
                emitForegroundTouchEffect(swipe = false, sx = x, sy = y, ex = x, ey = y, longPress = true, durationMs = holdMs.toInt())
            }
        }
    }

    /** 从 (x1,y1) 滑动到 (x2,y2)，耗时 durationMs（Android 要求 > 0）；时长和轨迹带拟人化抖动，边缘起手保持直线。 */
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val ms = HumanizedInput.swipeDurationMs(durationMs.coerceIn(80L, 10_000L))
        beginInjectedGesture(ms)
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat().coerceAtLeast(1f)
        val h = metrics.heightPixels.toFloat().coerceAtLeast(1f)
        val sx1 = x1.coerceIn(0f, w - 1f)
        val sy1 = y1.coerceIn(0f, h - 1f)
        val sx2 = x2.coerceIn(0f, w - 1f)
        val sy2 = y2.coerceIn(0f, h - 1f)
        val nearEdge = sx1 <= 2f || sy1 <= 2f || sx1 >= w - 2f || sy1 >= h - 2f
        val length = kotlin.math.hypot((sx2 - sx1).toDouble(), (sy2 - sy1).toDouble())
        val path = Path().apply {
            moveTo(sx1, sy1)
            if (nearEdge || length < 32.0) {
                lineTo(sx2, sy2)
            } else {
                val c = HumanizedInput.curveControlPoints(sx1, sy1, sx2, sy2)
                cubicTo(
                    c[0].coerceIn(0f, w), c[1].coerceIn(0f, h),
                    c[2].coerceIn(0f, w), c[3].coerceIn(0f, h),
                    sx2, sy2,
                )
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, ms)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchInjectedGesture(gesture) { ok ->
            if (ok) {
                emitForegroundTouchEffect(swipe = true, sx = x1, sy = y1, ex = x2, ey = y2, longPress = false, durationMs = ms.toInt())
            }
        }
    }

    /** 给当前焦点输入框（或第一个可编辑节点）写入文本。 */
    fun setText(text: String): String {
        val root = foregroundAppRoot() ?: return "当前没有活动窗口"
        val focused = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        val editable = when {
            focused != null && focused.isEditable -> focused
            else -> findEditable(root)
        }
        if (editable == null) return "当前界面没有找到可输入的输入框"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = runCatching { editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
        return if (ok) "已在输入框写入 ${text.length} 个字符" else "写入文本失败：输入框可能不接受程序设置"
    }

    private fun findEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isEnabled && node.isVisibleToUser) return node
        for (index in 0 until node.childCount) {
            findEditable(node.getChild(index))?.let { return it }
        }
        return null
    }

    fun globalAction(action: Int): Boolean = performGlobalAction(action)

    /**
     * 截取主屏当前画面（PNG 或 JPEG）保存到 [target]；需要 API 30+。
     * 走 [captureOverlayFreeScreenBitmap]：给模型 / 用户的画面不包含 Vapor 自己的悬浮球 / 胶囊等无障碍浮层。
     */
    private suspend fun captureScreenshotTo(
        target: File,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG,
        quality: Int = 90,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val bitmap = captureOverlayFreeScreenBitmap() ?: return false
        return try {
            runCatching {
                target.parentFile?.mkdirs()
                FileOutputStream(target).use { out ->
                    bitmap.compress(format, quality, out)
                }
            }.getOrDefault(false)
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    /** 截取当前屏幕并写成 PNG；需要 API 30+。 */
    private suspend fun captureScreenshotPng(target: File): Boolean =
        captureScreenshotTo(target, Bitmap.CompressFormat.PNG, 100)

    /** 模型截图补齐结果：没有需要补的浮层 / 已用底层窗口画面补齐 / 底层窗口补不齐（需要临时隐藏浮层补拍）。 */
    private enum class OverlayPatchResult { NONE, PATCHED, NEEDS_HIDE }

    /** 浮层下方一个可截图的窗口：屏幕矩形 + 图层层级（越大越靠上）。 */
    private data class OverlayWindowTarget(val id: Int, val bounds: Rect, val layer: Int)

    /**
     * 模型视角的主屏截图：整屏底图保持系统实际画面（状态栏、输入法、对话框、弹窗都完整保留），
     * 只把 Vapor 自己悬浮在屏幕上的无障碍浮层（悬浮球 / 悬浮胶囊 / 提示 / 小帮手宿主等）占的矩形，
     * 用这些浮层底下各窗口的当前画面补齐——模型看到的是浮层下面真正的应用界面，而不是助手自己的球。
     *
     * 小帮手宿主是一整块整屏无障碍浮层（params.title 带 OVERLAY_MARKER）：它同样整屏按底层窗口画面补齐，
     * 面板以外的透明区域底图本来就露着原应用，补完就是完整、干净的真实屏幕。
     *
     * 不采用「整屏临时隐藏浮层再截图」：来回藏 / 显会让悬浮球在屏幕上闪一下。
     * API 34+ 才有 takeScreenshotOfWindow；更低版本退回普通整屏截图。
     */
    private suspend fun captureOverlayFreeScreenBitmap(): Bitmap? {
        val base = captureScreenBitmap() ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return base
        val result = runCatching {
            withContext(Dispatchers.Main.immediate) { patchOwnOverlayAreas(base) }
        }.getOrDefault(OverlayPatchResult.NONE)
        if (result != OverlayPatchResult.NEEDS_HIDE) return base
        // 浮层压在壁纸 / 半透明窗口上（例如桌面），下面窗口的截图拼不出完整背景：临时把 Vapor 自己的悬浮窗透明化补拍一帧。
        val hidden = captureWithOwnOverlaysHidden()
        if (hidden != null) {
            base.recycle()
            return hidden
        }
        return base
    }

    /**
     * 把 [base] 上 Vapor 自己无障碍浮层盖住的矩形，用浮层下方窗口的画面替换。必须在主线程调用。
     * 只替换完全不透明的像素：半透明浮层边缘仍保留原底图，不会在补图边缘糊出黑块。
     */
    private suspend fun patchOwnOverlayAreas(base: Bitmap): OverlayPatchResult {
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        if (allWindows.isEmpty()) return OverlayPatchResult.NONE
        val screenRect = Rect(0, 0, base.width, base.height)
        val screenArea = base.width.toLong() * base.height.toLong()
        val patches = ArrayList<Rect>()
        for (window in allWindows) {
            if (!isOwnAccessibilityOverlayWindow(window)) continue
            val bounds = Rect()
            if (!runCatching { window.getBoundsInScreen(bounds) }.isSuccess) continue
            if (bounds.isEmpty) continue
            // 整屏浮层（触摸反馈 / 边缘流光）不在补图范围：本身基本透明、不挡内容，整屏替换成本也高。
            val area = bounds.width().toLong() * bounds.height().toLong()
            if (area * 2L >= screenArea) continue
            if (!bounds.intersect(screenRect)) continue
            if (patches.none { it == bounds }) patches += bounds
        }
        // 悬浮球 / 胶囊拖动、滑入时每帧 updateViewLayout 改 params；无障碍窗口列表里的 bounds 可能慢半拍。
        // 同进程里直接用窗口参数（TOP|START 绝对定位的固定尺寸浮窗）拿到当前矩形，保证补图区域跟得上动画。
        synchronized(overlayParams) {
            for ((view, params) in overlayParams) {
                if (params.gravity != (Gravity.TOP or Gravity.START)) continue
                val w = if (params.width > 0) params.width else view.width
                val h = if (params.height > 0) params.height else view.height
                if (w <= 0 || h <= 0) continue
                val bounds = Rect(params.x, params.y, params.x + w, params.y + h)
                // 系统小帮手宿主是整屏的无障碍浮层（params.title 打了 OVERLAY_MARKER 标记）：和悬浮球一样不能挡住后面屏幕，
                // 整屏都按底层窗口画面补齐。它面板以外本来就是透明的（底图已经露出原应用），补完就是完整、干净的真实屏幕。
                val helperHost = params.title == OverlayOcclusion.OVERLAY_MARKER
                val area = bounds.width().toLong() * bounds.height().toLong()
                if (helperHost) {
                    bounds.set(screenRect)
                } else if (area * 2L >= screenArea) {
                    continue
                }
                if (!bounds.intersect(screenRect)) continue
                if (patches.none { it == bounds }) patches += bounds
            }
        }
        if (patches.isEmpty()) return OverlayPatchResult.NONE

        val union = Rect()
        for (rect in patches) union.union(rect)
        val targets = ArrayList<OverlayWindowTarget>()
        for (window in allWindows) {
            if (isOwnAccessibilityOverlayWindow(window)) continue
            val bounds = Rect()
            if (!runCatching { window.getBoundsInScreen(bounds) }.isSuccess) continue
            if (bounds.isEmpty || !Rect.intersects(bounds, union)) continue
            val id = runCatching { window.id }.getOrNull() ?: continue
            val layer = runCatching { window.layer }.getOrDefault(0)
            targets += OverlayWindowTarget(id, bounds, layer)
        }
        if (targets.isEmpty()) return OverlayPatchResult.NEEDS_HIDE
        targets.sortBy { it.layer }
        val captured = captureWindowsBatch(targets.map { it.id }.distinct())
        if (captured.isEmpty()) return OverlayPatchResult.NEEDS_HIDE
        val shots = targets.mapNotNull { target ->
            val bitmap = captured[target.id] ?: return@mapNotNull null
            // 防止极少数 ROM 返回整屏尺寸的窗口截图：宽高比和窗口矩形对不上就丢弃，宁可走隐藏补拍也不要把画面拉缩贴错。
            val aspectDiff = kotlin.math.abs(
                bitmap.width.toFloat() / bitmap.height.toFloat() -
                    target.bounds.width().toFloat() / target.bounds.height().toFloat(),
            )
            if (aspectDiff > 0.02f) {
                runCatching { bitmap.recycle() }
                null
            } else {
                target to bitmap
            }
        }
        if (shots.isEmpty()) return OverlayPatchResult.NEEDS_HIDE

        var applied = false
        var needsHide = false
        try {
            for (rect in patches) {
                val w = rect.width()
                val h = rect.height()
                val patchBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(patchBitmap)
                    val paint = Paint()
                    for ((target, bitmap) in shots) {
                        if (!Rect.intersects(target.bounds, rect)) continue
                        val dst = Rect(
                            target.bounds.left - rect.left,
                            target.bounds.top - rect.top,
                            target.bounds.right - rect.left,
                            target.bounds.bottom - rect.top,
                        )
                        paint.isFilterBitmap = bitmap.width != dst.width() || bitmap.height != dst.height()
                        canvas.drawBitmap(bitmap, null, dst, paint)
                    }
                    val source = IntArray(w * h)
                    patchBitmap.getPixels(source, 0, w, 0, 0, w, h)
                    var opaque = 0
                    var drawn = 0
                    for (pixel in source) {
                        val alpha = pixel ushr 24
                        if (alpha > 0) drawn++
                        if (alpha >= 250) opaque++
                    }
                    // 浮层底下没有完整的窗口画面（壁纸 / 模糊 / 半透明遮罩）：标记改走临时隐藏浮层补拍。
                    // 按「底层窗口真正画出来的像素」算还原率：整屏补图（小帮手宿主）时状态栏 / 导航栏本来就不在任何应用窗口里，
                    // 这些像素保持底图原样（就是真实系统栏），不算补不出来；只要窗口画出来的区域 ≥90% 不透明即可。
                    if (drawn == 0 || opaque * 10 < drawn * 9) {
                        needsHide = true
                        continue
                    }
                    val destination = IntArray(w * h)
                    base.getPixels(destination, 0, w, rect.left, rect.top, w, h)
                    var changed = false
                    for (i in source.indices) {
                        if ((source[i] ushr 24) >= 250) {
                            destination[i] = source[i]
                            changed = true
                        }
                    }
                    if (changed) {
                        base.setPixels(destination, 0, w, rect.left, rect.top, w, h)
                        applied = true
                    }
                } finally {
                    runCatching { patchBitmap.recycle() }
                }
            }
        } finally {
            for ((_, bitmap) in shots) runCatching { bitmap.recycle() }
        }
        return when {
            needsHide -> OverlayPatchResult.NEEDS_HIDE
            applied -> OverlayPatchResult.PATCHED
            else -> OverlayPatchResult.NONE
        }
    }

    /**
     * 同一批并发截取多个窗口的画面（takeScreenshotOfWindow，API 34+）。
     * 系统按窗口限频 333ms：本服务自己记上次窗口截图时间，间隔不够先等够再发，避免被系统以「间隔过短」拒绝。
     */
    @android.annotation.TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun captureWindowsBatch(ids: List<Int>): Map<Int, Bitmap> {
        if (ids.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return emptyMap()
        val waitMs = 350L - (SystemClock.uptimeMillis() - lastWindowShotAt)
        if (waitMs > 0) delay(waitMs)
        lastWindowShotAt = SystemClock.uptimeMillis()
        return suspendCancellableCoroutine { cont ->
            val results = HashMap<Int, Bitmap>()
            val remaining = java.util.concurrent.atomic.AtomicInteger(ids.size)
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            var timeout: Runnable? = null
            fun resumeIfActive() {
                if (cont.isActive) cont.resume(results.toMap())
            }
            val finishOne: () -> Unit = {
                if (!finished.get() && remaining.decrementAndGet() <= 0 && finished.compareAndSet(false, true)) {
                    timeout?.let { mainHandler.removeCallbacks(it) }
                    resumeIfActive()
                }
            }
            val timeoutRunnable = Runnable {
                if (finished.compareAndSet(false, true)) resumeIfActive()
            }
            timeout = timeoutRunnable
            mainHandler.postDelayed(timeoutRunnable, 1500L)
            cont.invokeOnCancellation {
                finished.set(true)
                mainHandler.removeCallbacks(timeoutRunnable)
            }
            for (id in ids) {
                val accepted = runCatching {
                    takeScreenshotOfWindow(
                        id,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val hardware = screenshot.hardwareBuffer
                                val bitmap = runCatching {
                                    Bitmap.wrapHardwareBuffer(hardware, screenshot.colorSpace)
                                        ?.copy(Bitmap.Config.ARGB_8888, false)
                                }.getOrNull()
                                runCatching { hardware.close() }
                                if (bitmap != null) {
                                    if (finished.get()) {
                                        runCatching { bitmap.recycle() }
                                    } else {
                                        results[id] = bitmap
                                    }
                                }
                                finishOne()
                            }

                            override fun onFailure(errorCode: Int) {
                                finishOne()
                            }
                        },
                    )
                }.isSuccess
                if (!accepted) finishOne()
            }
        }
    }

    /** 临时把 Vapor 自己的无障碍悬浮窗透明化（窗口 alpha 归零）后补拍一帧整屏（只在窗口补图失败时走）；结束后立刻恢复。 */
    private suspend fun captureWithOwnOverlaysHidden(): Bitmap? {
        val waitMs = 360L - (SystemClock.uptimeMillis() - lastDisplayShotAt)
        if (waitMs > 0) delay(waitMs)
        // Triple(view, params, 原 alpha)
        val hiddenWindows = ArrayList<Triple<View, WindowManager.LayoutParams, Float>>()
        withContext(Dispatchers.Main.immediate) {
            val wm = getSystemService(WindowManager::class.java)
            val pairs = ArrayList<Pair<View, WindowManager.LayoutParams>>()
            synchronized(overlayViews) {
                for (view in overlayViews) {
                    val params = synchronized(overlayParams) { overlayParams[view] }
                    if (params != null) pairs += view to params
                }
            }
            noticeView?.let { view -> noticeParams?.let { params -> pairs += view to params } }
            for ((view, params) in pairs) {
                runCatching {
                    if (view.isAttachedToWindow && params.alpha > 0f) {
                        hiddenWindows += Triple(view, params, params.alpha)
                        params.alpha = 0f
                        wm?.updateViewLayout(view, params)
                    }
                }
            }
        }
        if (hiddenWindows.isEmpty()) return null
        return try {
            // 给 WindowManager / SurfaceFlinger 两帧左右把窗口 alpha 刷下去
            delay(90L)
            captureScreenBitmap()
        } finally {
            mainHandler.post {
                val wm = getSystemService(WindowManager::class.java)
                for ((view, params, alpha) in hiddenWindows) {
                    runCatching {
                        params.alpha = alpha
                        wm?.updateViewLayout(view, params)
                    }
                }
            }
        }
    }

    /**
     * 截取主屏整屏为一份已拷贝的 ARGB bitmap（不写盘，含屏幕上所有浮层）。需要 API 30+；失败返回 null。
     * 给模型看的截图请走 [captureOverlayFreeScreenBitmap]（会把 Vapor 自己的悬浮球 / 胶囊区域用底层窗口画面补齐）。
     */
    private suspend fun captureScreenBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        lastDisplayShotAt = SystemClock.uptimeMillis()
        return suspendCancellableCoroutine { cont ->
            val executor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                mainExecutor
            } else {
                java.util.concurrent.Executor { command -> mainHandler.post(command) }
            }
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            val finish: (Bitmap?) -> Unit = { bitmap ->
                if (finished.compareAndSet(false, true) && cont.isActive) cont.resume(bitmap)
            }
            runCatching {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    executor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val hardware = screenshot.hardwareBuffer
                            val bitmap = runCatching {
                                Bitmap.wrapHardwareBuffer(hardware, screenshot.colorSpace)
                                    ?.copy(Bitmap.Config.ARGB_8888, true)
                            }.getOrNull()
                            runCatching { hardware.close() }
                            finish(bitmap)
                        }

                        override fun onFailure(errorCode: Int) = finish(null)
                    },
                )
            }.onFailure { finish(null) }
        }
    }

    /** 当前活动窗口的包名与标题。必须在主线程调用。 */
    private fun activeWindowInfo(): Pair<String?, String?> {
        val root = runCatching { rootInActiveWindow }.getOrNull()
        val pkg = root?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: lastPackageName
        val title = runCatching {
            windows.firstOrNull { it.isActive }?.title?.toString()?.takeIf { it.isNotBlank() }
        }.getOrNull()
        return pkg to title
    }

    /**
     * 闪记快照：主线程读屏文本与窗口信息，再异步截屏写到 [target]。
     * 当前运行的应用（包名 + 页面标题）取自主屏界面树导出的 active 窗口信息（已经过滤掉 Vapor 自己的浮层窗口），
     * 比 rootInActiveWindow 稳：小帮手刚收起时活动根节点可能还是 Vapor 自己的窗口或为 null。
     */
    private suspend fun snapshotForMemory(target: File): MemoryScreenSnapshot? = OverlayOcclusion.withOverlayHidden {
        val info = withContext(Dispatchers.Main.immediate) {
            val dump = runCatching { dumpDisplayTree(Display.DEFAULT_DISPLAY, applicationOnly = true) }.getOrNull()
            val text = dump?.text?.takeIf { it.isNotBlank() } ?: runCatching { dumpActiveWindow() }.getOrDefault("")
            val (fallbackPkg, fallbackTitle) = activeWindowInfo()
            val pkg = dump?.activePackage?.takeIf { it.isNotBlank() } ?: fallbackPkg
            val title = dump?.activeTitle?.takeIf { it.isNotBlank() } ?: fallbackTitle
            Triple(text, pkg, title)
        }
        val saved = runCatching { captureScreenshotTo(target) }.getOrDefault(false)
        MemoryScreenSnapshot(
            text = info.first,
            packageName = info.second,
            windowTitle = info.third,
            screenshotSaved = saved,
        )
    }

    private var noticeView: View? = null

    /** 底部悬浮提示的窗口参数（临时收起 / 透明化补拍时用）。 */
    private var noticeParams: WindowManager.LayoutParams? = null

    /** 在屏幕底部显示一枚可点击的悬浮提示（无障碍悬浮窗，不需要悬浮窗权限）。主线程调用。 */
    private fun showNotice(message: String, onClick: () -> Unit) {
        val wm = getSystemService(WindowManager::class.java) ?: return
        dismissNotice()
        val density = resources.displayMetrics.density
        val view = TextView(this).apply {
            text = message
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((18 * density).toInt(), (11 * density).toInt(), (18 * density).toInt(), (11 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 24 * density
                setColor(Color.parseColor("#EF2B2B2E"))
                setStroke((1 * density).toInt(), Color.parseColor("#40FFFFFF"))
            }
            elevation = 8 * density
            setOnClickListener {
                dismissNotice()
                runCatching { onClick() }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (112 * density).toInt()
        }
        runCatching {
            wm.addView(view, params)
            noticeView = view
            noticeParams = params
            mainHandler.postDelayed({ dismissNotice() }, 2600L)
        }
    }

    private fun dismissNotice() {
        val view = noticeView ?: return
        noticeView = null
        noticeParams = null
        runCatching { getSystemService(WindowManager::class.java)?.removeView(view) }
    }

    // endregion

    companion object {
        private const val MAX_NODES = 250
        private const val MAX_DEPTH = 24
        // 界面树要尽量读全（长列表/复杂页面/深层级都不截断）：节点与深度放宽，超出预算由调用方按字符截断。
        private const val MAX_DISPLAY_NODES = 400
        private const val MAX_DISPLAY_DEPTH = 48
        private const val MAX_DISPLAY_INDENT_DEPTH = 6
        private const val MAX_DISPLAY_LABEL_CHARS = DisplayTreeCompaction.MAX_LABEL_CHARS
        private const val MAX_DISPLAY_HINT_CHARS = 40
        private const val MAX_DISPLAY_CLASS_CHARS = 24
        private const val MAX_DISPLAY_ID_CHARS = 24
        private val WHITESPACE_RUN = Regex("\\s+")

        private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

        /**
         * 紧凑界面树的一行：`缩进(1 空格/层，最多 6 层)「文字」#id[标记]<控件类型>提示「hint」(中心x,中心y)`。
         * 空文字 / 无 id / 无标记的段直接省略；文字单行化并截断到 [MAX_DISPLAY_LABEL_CHARS] 字。
         */
        internal fun formatDisplayNodeLine(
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

        /** display(action="ui") / foreground(action="ui") 头部汇总：本次界面树里的可编辑输入框与可直接 tap 的中心坐标。 */
        internal fun formatEditableSummary(fields: List<DisplayEditableField>, actionName: String = "display"): String {
            if (fields.isEmpty()) return ""
            val out = StringBuilder("可编辑输入框 ${fields.size} 个（直接 tap 中心坐标后即可 $actionName(action=\"text\") 输入，delete 可清除）：")
            fields.forEach { f ->
                out.append("\n · ")
                f.viewId?.let { out.append('#').append(it.take(MAX_DISPLAY_ID_CHARS)) }
                val label = f.displayLabel()
                if (label.isNotEmpty()) out.append('「').append(label.take(MAX_DISPLAY_HINT_CHARS)).append('」')
                out.append("中心(").append(f.centerX).append(',').append(f.centerY).append(')')
                out.append(" 范围(").append(f.boundsLeft).append(',').append(f.boundsTop).append(")-(")
                    .append(f.boundsRight).append(',').append(f.boundsBottom).append(')')
                out.append(if (f.focused) " 已聚焦" else " 未聚焦")
            }
            return out.toString()
        }

        @Volatile
        private var active: VaporAccessibilityService? = null

        /** Agent 注入手势的状态监听（悬浮球 / 悬浮胶囊注册；在主线程同步回调）。 */
        private val injectionShieldListeners = java.util.concurrent.CopyOnWriteArrayList<(Boolean) -> Unit>()

        /** 悬浮窗改完 FLAG_NOT_TOUCHABLE 后等约两帧再注入，确保系统的输入窗口表已经刷新。 */
        private const val OVERLAY_SHIELD_SETTLE_MS = 40L

        /**
         * 订阅「Agent 正在通过 dispatchGesture 注入主屏手势」（true=开始注入，false=结束）。
         * 收到 true 时悬浮球 / 胶囊应立刻把整窗切成 FLAG_NOT_TOUCHABLE（触摸穿透），
         * 让模型注入的点击 / 滑动直接落到底层主屏应用，而不是被悬浮窗截走；false 后再恢复可触摸。
         */
        fun addInjectionShieldListener(listener: (Boolean) -> Unit) {
            if (injectionShieldListeners.none { it === listener }) injectionShieldListeners.add(listener)
            val svc = active ?: return
            if (svc.isInjectedGestureActive()) runCatching { listener(true) }
        }

        /** 退订「Agent 正在通过 dispatchGesture 注入主屏手势」（浮层收起时调用）。 */
        fun removeInjectionShieldListener(listener: (Boolean) -> Unit) {
            injectionShieldListeners.removeAll { it === listener }
        }

        // ---------- 无障碍订阅按需升档（省电） ----------
        private const val IDLE_NOTIFICATION_TIMEOUT_MS = 300L
        private const val RICH_NOTIFICATION_TIMEOUT_MS = 100L
        private const val IDLE_EVENT_TYPES = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START or
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_END
        private const val RICH_EVENT_TYPES = IDLE_EVENT_TYPES or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_VIEW_CLICKED or
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED or
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED
        private val IDLE_FLAGS: Int = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        private val RICH_FLAGS: Int = IDLE_FLAGS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
            AccessibilityServiceInfo.FLAG_REQUEST_ENHANCED_WEB_ACCESSIBILITY

        /** 临时需要完整订阅（读屏树 / 三指闪记 / 语音纠错 / 小帮手）的持有者；为空且前台总线未激活时走空闲省电订阅。 */
        private val richHolders = MutableStateFlow<Set<String>>(emptySet())

        /** 申请完整订阅（引用计数式，按 reason 去重）；同步生效，调用方随后读屏树即可拿到完整节点。 */
        fun holdRich(reason: String) {
            richHolders.update { it + reason }
            refreshPowerMode()
        }

        /** 归还完整订阅；没有其他持有者且前台总线/学习录制都空闲时回到空闲省电订阅。 */
        fun releaseRich(reason: String) {
            richHolders.update { it - reason }
            refreshPowerMode()
        }

        private fun richModeWanted(): Boolean =
            richHolders.value.isNotEmpty() ||
                ForegroundOverlayBus.state.value.active ||
                LearnRecorder.state.value.recording

        /** 立即按当前状态重新应用订阅模式（前台总线激活/收起时同步调用，不等 Flow 调度）。 */
        fun refreshPowerMode() {
            val svc = active ?: return
            runCatching { svc.applyPowerMode(richModeWanted()) }
        }

        /** 通过无障碍服务挂载的悬浮窗（含前台操作悬浮球），服务销毁时统一移除避免残留。 */
        private val overlayViews = ArrayList<View>()

        /** 每个悬浮窗当前的窗口参数对象：临时隐藏补拍时改窗口 alpha 用（与控制器共用同一个 params 实例）。 */
        private val overlayParams = HashMap<View, WindowManager.LayoutParams>()

        fun isConnected(): Boolean = active != null

        /** 窗口切换 / 窗口列表变化 / 界面内容变化时的轻量回调（给悬浮标注做即时刷新，不用纯等轮询）。 */
        private val windowChangeListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

        fun addWindowChangeListener(listener: () -> Unit) {
            windowChangeListeners.addIfAbsent(listener)
        }

        fun removeWindowChangeListener(listener: () -> Unit) {
            windowChangeListeners.remove(listener)
        }

        /** 当前是否处于 Vapor 自己通过 dispatchGesture 注入手势的时间窗内（含结束后的尾巴）；悬浮胶囊用它过滤 ACTION_OUTSIDE。 */
        fun isInjectingGesture(): Boolean = active?.isInjectedGestureActive() == true

        /** 当前主屏其他应用窗口里的短文本标签；无障碍未连接时返回空。必须在主线程调用。 */
        fun activeScreenLabels(): List<String> = active?.collectCurrentScreenLabels().orEmpty()

        /** 挂载无障碍悬浮窗（TYPE_ACCESSIBILITY_OVERLAY，不需要悬浮窗权限）。必须在主线程调用。 */
        fun addOverlayView(view: View, params: WindowManager.LayoutParams): Boolean {
            val svc = active ?: return false
            return runCatching {
                svc.getSystemService(WindowManager::class.java)?.addView(view, params)
                synchronized(overlayViews) {
                    if (overlayViews.none { it === view }) overlayViews.add(view)
                }
                synchronized(overlayParams) { overlayParams[view] = params }
                true
            }.getOrDefault(false)
        }

        /** 更新无障碍悬浮窗位置 / 尺寸 / flags。必须在主线程调用。 */
        fun updateOverlayView(view: View, params: WindowManager.LayoutParams) {
            val svc = active ?: return
            runCatching { svc.getSystemService(WindowManager::class.java)?.updateViewLayout(view, params) }
            synchronized(overlayParams) { if (overlayParams.containsKey(view)) overlayParams[view] = params }
        }

        /** 移除无障碍悬浮窗。必须在主线程调用。 */
        fun removeOverlayView(view: View) {
            val svc = active
            if (svc != null) runCatching { svc.getSystemService(WindowManager::class.java)?.removeView(view) }
            synchronized(overlayViews) { overlayViews.removeAll { it === view } }
            synchronized(overlayParams) { overlayParams.remove(view) }
        }

        /** 立刻移除无障碍悬浮窗（Compose Dialog 退场走 removeViewImmediate，同样要在本服务的窗口管理器上移除）。必须在主线程调用。 */
        fun removeOverlayViewImmediate(view: View) {
            val svc = active
            if (svc != null) runCatching { svc.getSystemService(WindowManager::class.java)?.removeViewImmediate(view) }
            synchronized(overlayViews) { overlayViews.removeAll { it === view } }
            synchronized(overlayParams) { overlayParams.remove(view) }
        }

        /** 服务可见显示器与窗口数；服务未连接返回 null。必须在主线程之外调用。 */
        suspend fun windowSummary(): WindowSummary? = onMain { it.windowSummary() }

        /** 指定显示器上的窗口数（不做界面树遍历，用于虚拟屏健康检测）；服务未连接返回 null。 */
        suspend fun windowCountOn(displayId: Int): Int? = onMain { it.windowCountOn(displayId) }

        /** 自动抓取指定显示器上的输入框；点击坐标可选（点击输入框时传入，优先抓落点所在输入框）。 */
        suspend fun captureInputField(displayId: Int, tapX: Float? = null, tapY: Float? = null): InputFieldSnapshot? =
            onMain { it.captureInputField(displayId, tapX, tapY) }

        /** 通过无障碍 ACTION_SET_TEXT 清空指定显示器上当前输入框文字。 */
        suspend fun clearTextOnDisplay(displayId: Int): Boolean = onMain { it.clearTextOnDisplay(displayId) } ?: false

        /** 通过无障碍 ACTION_SET_TEXT 直接给指定显示器上的焦点输入框写入文字（兜底写入通道）。 */
        suspend fun setTextOnDisplay(displayId: Int, text: String): Boolean = onMain { it.setTextOnDisplay(displayId, text) } ?: false

        /** 点指定显示器界面树里的「粘贴」按钮；找不到返回 null。 */
        suspend fun clickPasteButton(displayId: Int): PasteButtonHit? = onMain { it.clickPasteButtonOnDisplay(displayId) }

        /** 必须在主线程调用；服务未连接时返回 null。 */
        fun currentDump(): String? = active?.dumpActiveWindow()

        /** 导出指定显示器（含后台虚拟屏）的无障碍界面树；服务未连接返回 null。 */
        suspend fun dumpDisplayTree(displayId: Int, applicationOnly: Boolean = false): DisplayTreeDump? =
            onMain { it.dumpDisplayTree(displayId, applicationOnly) }

        /** 结构化界面树快照（自动化组对外接口）；服务未连接返回 null。 */
        suspend fun captureUiTree(displayId: Int): UiTreeSnapshot? =
            onMain { it.buildUiTreeSnapshot(displayId) }

        /**
         * 悬浮标注用的轻量界面树快照：
         * - 整个采集（枚举窗口取 root + 遍历属性）全部在后台线程做：`windows` / `window.root` / `node.text` 都是
         *   跨进程 binder 调用，目标 App 主线程忙时一次要等几十~几百毫秒，放主线程会把我们的主线程（字幕刷新、胶囊 UI）
         *   一起卡住（实测首条字幕延迟能到 11 秒）；
         * - 节点映射走 [UiTreeMapper.fromRootsLite]：少读无用属性、跳过不可见子树、节点数封顶；
         * - 个别 ROM 只允许主线程枚举窗口：后台调用抛错/拿不到时自动回退主线程取根。
         * 返回的节点 bounds 仍是屏幕原始像素。
         */
        suspend fun captureOverlayTree(displayId: Int): UiTreeSnapshot? {
            val svc = active ?: return null
            val t0 = System.currentTimeMillis()
            val offMain = withContext(Dispatchers.Default) {
                runCatching {
                    val rootsAt = System.currentTimeMillis()
                    val data = svc.collectOverlayRoots(displayId)
                    // 后台线程拿不到窗口（个别 ROM 限制在服务主线程枚举）时返回空：抛错走主线程回退，别把标注刷没。
                    if (data.roots.isEmpty()) error("overlay roots empty on worker thread")
                    val rootsMs = System.currentTimeMillis() - rootsAt
                    val mapAt = System.currentTimeMillis()
                    val nodes = if (data.roots.isEmpty()) emptyList() else UiTreeMapper.fromRootsLite(data.roots)
                    val mapMs = System.currentTimeMillis() - mapAt
                    val snapshot = UiTreeSnapshot(
                        displayId = displayId,
                        windowCount = data.roots.size,
                        activePackage = data.activePackage,
                        activeTitle = "",
                        windowSignature = data.signature,
                        availableDisplayIds = listOf(displayId),
                        nodes = nodes,
                    )
                    OverlayCaptureTiming.rootsMs = rootsMs
                    OverlayCaptureTiming.mapMs = mapMs
                    OverlayCaptureTiming.thread = "后台"
                    OverlayCaptureTiming.fallback = false
                    snapshot
                }.getOrNull()
            }
            if (offMain != null) {
                overlayCaptureDebug?.invoke(
                    "界面树明细：取根 ${OverlayCaptureTiming.rootsMs}ms + 遍历映射 ${OverlayCaptureTiming.mapMs}ms（${OverlayCaptureTiming.thread}线程，总 ${System.currentTimeMillis() - t0}ms）",
                )
                return offMain
            }
            // 回退：主线程取根（很快的机型），遍历映射仍放后台
            val rootsAt = System.currentTimeMillis()
            val data = onMain { svc.collectOverlayRoots(displayId) } ?: return null
            val rootsMs = System.currentTimeMillis() - rootsAt
            val snapshot = withContext(Dispatchers.Default) {
                val mapAt = System.currentTimeMillis()
                val nodes = if (data.roots.isEmpty()) emptyList() else UiTreeMapper.fromRootsLite(data.roots)
                OverlayCaptureTiming.rootsMs = rootsMs
                OverlayCaptureTiming.mapMs = System.currentTimeMillis() - mapAt
                OverlayCaptureTiming.thread = "主线程取根"
                OverlayCaptureTiming.fallback = true
                UiTreeSnapshot(
                    displayId = displayId,
                    windowCount = data.roots.size,
                    activePackage = data.activePackage,
                    activeTitle = "",
                    windowSignature = data.signature,
                    availableDisplayIds = listOf(displayId),
                    nodes = nodes,
                )
            }
            overlayCaptureDebug?.invoke(
                "界面树明细：取根 ${OverlayCaptureTiming.rootsMs}ms + 遍历映射 ${OverlayCaptureTiming.mapMs}ms（${OverlayCaptureTiming.thread}，总 ${System.currentTimeMillis() - t0}ms）",
            )
            return snapshot
        }

        /** 最近一次 [captureOverlayTree] 的分段耗时（排查界面树为什么慢用）。 */
        object OverlayCaptureTiming {
            @Volatile var rootsMs: Long = 0L
            @Volatile var mapMs: Long = 0L
            @Volatile var thread: String = ""
            @Volatile var fallback: Boolean = false
        }

        /** 每次 [captureOverlayTree] 结束后回调一行明细文字（语音操控模式接进时间线日志）。 */
        @Volatile
        var overlayCaptureDebug: ((String) -> Unit)? = null

        /**
         * 给屏幕摘取 / 识屏用的主屏整屏 bitmap；不可用或失败返回 null。
         * 与给模型看的截屏同源（[captureOverlayFreeScreenBitmap]）：悬浮球 / 胶囊 / 小帮手宿主等 Vapor 自己的无障碍浮层
         * 不再临时藏起来（会闪一下），而是按底层窗口画面补齐——识屏识别到的就是浮层背后的真实屏幕。
         */
        suspend fun captureScreenBitmapHidden(): Bitmap? = withContext(Dispatchers.Main.immediate) {
            active?.captureOverlayFreeScreenBitmap()
        }

        /** 导出主屏当前前台应用的界面树（只含应用窗口，过滤状态栏/导航栏等系统窗）。 */
        suspend fun dumpForegroundTree(): DisplayTreeDump? =
            onMain { it.dumpDisplayTree(Display.DEFAULT_DISPLAY, applicationOnly = true) }

        /**
         * 导出主屏锁屏界面上显示的文字（系统锁屏窗口 NotificationShade / 状态栏等，不限于应用窗口）。
         * 锁屏时真正的屏幕内容是系统锁屏界面，没有任何前台应用窗口；用 applicationOnly 读屏会把锁屏上的
         * 时间、日期、通知全部滤掉。仅在确认处于锁屏（KeyguardManager.isKeyguardLocked）时调用。
         */
        suspend fun dumpLockscreenTree(): DisplayTreeDump? =
            onMain { it.dumpDisplayTree(Display.DEFAULT_DISPLAY, applicationOnly = false) }

        /**
         * 主线程版前台包名查询（忽略 Vapor 自己的窗口）。
         * 小帮手 Activity 在 onCreate 里、自己的浮层窗口还没挂上之前调用，用来记住用户原本在看的应用。
         */
        fun foregroundPackageOnMain(): String? {
            val svc = active ?: return null
            val ownPkg = svc.packageName
            val rootPkg = runCatching { svc.rootInActiveWindow?.packageName?.toString() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() && it != ownPkg }
            if (rootPkg != null) return rootPkg
            return runCatching { svc.windows }.getOrNull().orEmpty()
                .filter { w -> runCatching { w.type == AccessibilityWindowInfo.TYPE_APPLICATION }.getOrDefault(false) }
                .sortedByDescending { w -> runCatching { w.layer }.getOrDefault(0) }
                .mapNotNull { w ->
                    runCatching { w.root?.packageName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() && it != ownPkg }
                }
                .firstOrNull()
        }

        /**
         * 主线程版：抓一份主屏前台应用的界面树（跳过 Vapor 自己的窗口）。
         * 小帮手 Activity 在 onCreate 里、自己的浮层窗口还没挂上之前调用，留作浮层背后的原屏幕快照：
         * 浮层成为顶层窗口后无障碍窗口列表里只剩它自己，底下的应用窗口就读不到了。
         */
        fun foregroundTreeOnMain(): DisplayTreeDump? {
            val svc = active ?: return null
            return runCatching { svc.dumpDisplayTree(Display.DEFAULT_DISPLAY, applicationOnly = true, excludeOwn = true) }.getOrNull()
        }

        /** 主屏当前前台应用的包名（取无障碍活动窗口，回退最近一次窗口切换事件）；无法判断时返回 null。 */
        suspend fun foregroundPackage(): String? = onMain { svc ->
            val ownPkg = svc.packageName
            val windows = runCatching { svc.windows }.getOrNull().orEmpty()
            // 系统小帮手浮层（Vapor 的透明 Activity）盖在别的 App 上时，rootInActiveWindow 是浮层自己；
            // 用户真正看的主屏前台是浮层背后那一层应用窗口，要把它当作前台包名，否则 foreground 会把浮层误判成 Vapor 而拒绝读屏/截屏。
            if (OverlayOcclusion.isRegistered) {
                // 小帮手打开时记录的原应用优先；即使此刻无障碍窗口列表因 ROM 差异拿不到浮层底下的窗口也能判断对。
                OverlayOcclusion.underlyingPackage?.takeIf { it != ownPkg }?.let { return@onMain it }
                val beneath = windows
                    .filter { w -> runCatching { w.type == AccessibilityWindowInfo.TYPE_APPLICATION }.getOrDefault(false) }
                    .filterNot { w -> svc.isHelperOverlayWindow(w) }
                    .sortedByDescending { w -> runCatching { w.layer }.getOrDefault(0) }
                    .mapNotNull { w ->
                        runCatching { w.root?.packageName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() && it != ownPkg }
                    }
                    .firstOrNull()
                if (beneath != null) return@onMain beneath
            }
            val rootPkg = runCatching { svc.rootInActiveWindow?.packageName?.toString() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
            // 前台操作悬浮球 / 输入条获得焦点时，活动无障碍窗口会变成 Vapor 自己的 TYPE_ACCESSIBILITY_OVERLAY 窗口；
            // 这时要回到底下真正的应用窗口，不能把悬浮球误判成「主屏前台是 Vapor 自己」。
            val hasOwnOverlay = windows.any { w ->
                runCatching {
                    w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                        w.root?.packageName?.toString() == ownPkg
                }.getOrDefault(false)
            }
            if (rootPkg != null && rootPkg != ownPkg && !hasOwnOverlay) return@onMain rootPkg
            if (hasOwnOverlay) {
                val topApp = windows
                    .filter { w -> runCatching { w.type == AccessibilityWindowInfo.TYPE_APPLICATION }.getOrDefault(false) }
                    .sortedByDescending { w -> runCatching { w.layer }.getOrDefault(0) }
                    .mapNotNull { w ->
                        runCatching { w.root?.packageName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
                    }
                    .firstOrNull()
                if (!topApp.isNullOrBlank()) return@onMain topApp
            }
            if (rootPkg != null && (rootPkg != ownPkg || !hasOwnOverlay)) return@onMain rootPkg
            svc.lastPackageName
        }

        /**
         * 判断 Vapor 无障碍服务当前是否已在系统里开启。
         *
         * 以 Secure 设置（enabled_accessibility_services + accessibility_enabled）为准：
         * - 与系统无障碍页的开关状态一致，Root 写回或用户刚在设置里打开后立刻可见；
         * - AccessibilityManager.getEnabledAccessibilityServiceList() 返回的是系统已绑定的缓存列表，
         *   在这些时机可能还是空的（旧逻辑只查它，会把已开启误报成「未开启」）。
         * 设置读不到或未命中时再退回已启用服务列表兜底。
         */
        fun isEnabled(context: Context): Boolean {
            val app = context.applicationContext
            val expected = ComponentName(app, VaporAccessibilityService::class.java)
            val fromSettings = runCatching {
                val resolver = app.contentResolver
                val master = android.provider.Settings.Secure.getInt(resolver, "accessibility_enabled", 0) == 1
                val raw = android.provider.Settings.Secure.getString(resolver, "enabled_accessibility_services")
                accessibilityEnabledInSettings(raw, master, expected.packageName, expected.className)
            }.getOrDefault(false)
            if (fromSettings) return true
            return managerListsService(app, expected)
        }

        /** 兜底：AccessibilityManager 当前已启用（已绑定）服务列表里是否包含 Vapor。 */
        private fun managerListsService(context: Context, expected: ComponentName): Boolean {
            val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
            val services = runCatching {
                manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            }.getOrDefault(emptyList())
            return services.any { info ->
                val serviceInfo = info.resolveInfo?.serviceInfo ?: return@any false
                val pkg = serviceInfo.packageName ?: return@any false
                val name = serviceInfo.name ?: return@any false
                accessibilityServiceEntryMatches("$pkg/$name", expected.packageName, expected.className)
            }
        }

        private suspend fun <T> onMain(block: (VaporAccessibilityService) -> T): T? = withContext(Dispatchers.Main.immediate) {
            val service = active ?: return@withContext null
            block(service)
        }

        /** 真实主屏动作前先等用户停止触摸（用户正在操作时先不操作）。 */
        private suspend fun awaitUserIdle() {
            runCatching { UserInteractionMonitor.awaitIdle() }
        }

        /**
         * 应用端硬拦截：主屏当前界面若是批量删除 / 清空照片、视频、文件等高危页，
         * 任何确认模式下都拒绝 Agent 的点击 / 滑动 / 输入；返回拒绝文案，未命中返回 null。
         */
        private suspend fun destructiveGuard(): String? {
            val dump = runCatching { dumpForegroundTree() }.getOrNull() ?: return null
            val verdict = AppGuard.inspectDestructive(dump.text) ?: return null
            return AppGuard.notice(verdict)
        }

        suspend fun clickText(text: String, exact: Boolean, index: Int): String? {
            awaitUserIdle()
            destructiveGuard()?.let { return it }
            return onMain { try { it.clickByText(text, exact, index) } catch (error: Exception) { "点击失败：${error.message}" } }
        }

        suspend fun tap(x: Float, y: Float): String? {
            awaitUserIdle()
            destructiveGuard()?.let { return it }
            return onMain {
                if (it.tapAt(x, y)) "已点击坐标 ($x, $y)" else "点击坐标失败：无障碍手势被系统拒绝"
            }
        }

        suspend fun doubleTap(x: Float, y: Float, intervalMs: Long = 90L): String? {
            awaitUserIdle()
            destructiveGuard()?.let { return it }
            val result = onMain {
                if (it.doubleTapAt(x, y, intervalMs)) "已在坐标 ($x, $y) 快速双击" else "双击失败：无障碍手势被系统拒绝"
            }
            // 等第二下也注入完再返回，工具返回后的界面检查看到的才是双击后的状态（含悬浮窗触摸穿透的约 40ms 等待）。
            if (result?.startsWith("已在") == true) kotlinx.coroutines.delay(440L)
            return result
        }

        suspend fun longPress(x: Float, y: Float, durationMs: Long = 650L): String? {
            awaitUserIdle()
            destructiveGuard()?.let { return it }
            return onMain {
                val ms = durationMs.coerceIn(300L, 5_000L)
                if (it.pressAt(x, y, ms)) "已在 ($x, $y) 长按 ${ms}ms" else "长按失败：无障碍手势被系统拒绝"
            }
        }

        suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): String? {
            awaitUserIdle()
            destructiveGuard()?.let { return it }
            return onMain {
                if (it.swipe(x1, y1, x2, y2, durationMs)) "已从 ($x1,$y1) 滑动到 ($x2,$y2)" else "滑动失败：无障碍手势被系统拒绝"
            }
        }

        suspend fun setText(text: String): String? {
            awaitUserIdle()
            destructiveGuard()?.let { return it }
            return onMain { it.setText(text) }
        }

        suspend fun globalAction(action: Int): String? {
            awaitUserIdle()
            return onMain {
                val name = globalActionName(action) ?: return@onMain "不支持的全局动作"
                if (it.globalAction(action)) "已执行全局动作：$name" else "全局动作失败：当前系统版本可能不支持 $name"
            }
        }

        suspend fun screenshot(): String? {
            val service = active ?: return null
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "截屏需要 Android 11（API 30）及以上"
            val dir = File(service.applicationContext.cacheDir, "screenshots").apply { mkdirs() }
            val file = File(dir, "shot-${System.currentTimeMillis()}.png")
            // 截屏不再临时隐藏系统小帮手浮层：藏/显一次会让浮层在屏幕上闪一下。
            // Vapor 自己的悬浮球 / 悬浮胶囊 / 小帮手宿主（无障碍悬浮窗）由 captureOverlayFreeScreenBitmap 按底层窗口画面补齐去掉，
            // 模型看到的是浮层下面的真实界面。
            val ok = service.captureScreenshotPng(file)
            return if (ok && file.exists() && file.length() > 0) {
                "截图已保存：${file.absolutePath}\n大小：${DeviceLogic.formatBytes(file.length())}"
            } else {
                "截图失败：无法获取屏幕画面"
            }
        }

        /**
         * 加速模式 · 主屏轻量抽帧：直接取整屏画面压成原分辨率 JPEG（不补浮层、不写盘、不签发任何凭据），
         * 只给后台变化检测 / 最新帧缓存用；给模型看或保存的截图仍走 [screenshot]。
         * 无障碍未连接、系统低于 Android 11 或截屏失败返回 null。
         */
        suspend fun sampleScreenJpeg(quality: Int = 60): ScreenSample? {
            val service = active ?: return null
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            val bitmap = runCatching { service.captureScreenBitmap() }.getOrNull() ?: return null
            return try {
                val out = ByteArrayOutputStream()
                val q = quality.coerceIn(30, 90)
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, q, out) && out.size() > 0) {
                    ScreenSample(out.toByteArray(), bitmap.width, bitmap.height)
                } else {
                    null
                }
            } catch (e: Throwable) {
                null
            } finally {
                runCatching { bitmap.recycle() }
            }
        }

        /**
         * 三指上滑闪记：从无障碍服务取当前屏幕的读屏文本与截图（写入 [target]）。
         * 服务未连接时返回 null；截图失败时仍返回文本（screenshotSaved=false）。
         */
        suspend fun snapshotForMemory(target: File): MemoryScreenSnapshot? = active?.snapshotForMemory(target)

        /**
         * 记忆库闪记成功后的底部悬浮提示；点击把 Vapor 拉到前台并打开记忆库页（Intent extra: open_memory）。
         * [flashId] 随 Intent 一起带过去（open_flash_id），回到库页后据此切到「闪记」页签并打开这条闪记的详情。
         * 无障碍服务未连接时静默忽略（调用方仍会把闪记写入本地库）。
         */
        fun showMemorySavedNotice(text: String, flashId: String? = null) {
            mainHandler.post {
                val svc = active ?: return@post
                svc.showNotice(text) {
                    val intent = svc.packageManager.getLaunchIntentForPackage(svc.packageName)
                    if (intent != null) {
                        intent.putExtra(EXTRA_OPEN_MEMORY, true)
                        flashId?.takeIf { it.isNotBlank() }?.let { intent.putExtra(EXTRA_OPEN_FLASH_ID, it) }
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        runCatching { svc.startActivity(intent) }
                    }
                }
            }
        }

        /** 学习录制结束后点击把 Vapor 带回前台（界面据 LearnBank 的待打开记录直接进入这次学习的总结页）。 */
        fun showLearnFinishedNotice(text: String) {
            mainHandler.post {
                val svc = active ?: return@post
                svc.showNotice(text) {
                    val intent = svc.packageManager.getLaunchIntentForPackage(svc.packageName)
                    if (intent != null) {
                        intent.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                        )
                        runCatching { svc.startActivity(intent) }
                    }
                }
            }
        }

        /** 主界面读取的 Intent extra：打开记忆库页。 */
        const val EXTRA_OPEN_MEMORY = "open_memory"

        /** 主界面读取的 Intent extra：点「闪记已保存」胶囊时带上的那条闪记 id。 */
        const val EXTRA_OPEN_FLASH_ID = "open_flash_id"

        suspend fun tapOrClickTextForTest(text: String, exact: Boolean, index: Int): String? = clickText(text, exact, index)

        /** 临时请求触摸探索后等系统翻转状态的最长时间。 */
        private const val TOUCH_EXPLORATION_WAIT_MS = 900L

        /** 最近一次触摸探索增强的诊断信息（调试探针用）。 */
        @Volatile
        private var lastBoostDiag: String = ""

        /**
         * 仅供调试/验证：主屏分别以「不增强 / 自动增强」各抓一次树，返回可直接查看的诊断文本。
         * 用来确认两件事：①临时请求触摸探索能否让系统真的翻转状态；②翻转后被清空节点的应用是否放行。
         */
        suspend fun debugProbeWithheldBoost(): String? = onMain { svc ->
            val am = runCatching { svc.getSystemService(AccessibilityManager::class.java) }.getOrNull()
            val sb = StringBuilder()
            sb.appendLine("touchExplorationStart=${am?.isTouchExplorationEnabled}")
            lastBoostDiag = ""
            val t0 = SystemClock.uptimeMillis()
            val plain = runCatching {
                svc.dumpDisplayTree(Display.DEFAULT_DISPLAY, applicationOnly = true, allowWithheldBoost = false)
            }.getOrNull()
            sb.appendLine("== plain (${SystemClock.uptimeMillis() - t0}ms) windows=${plain?.windowCount} withheld=${plain?.withheldPackages} ==")
            sb.appendLine(plain?.text?.take(3000).orEmpty())
            val t1 = SystemClock.uptimeMillis()
            val boosted = runCatching {
                svc.dumpDisplayTree(Display.DEFAULT_DISPLAY, applicationOnly = true)
            }.getOrNull()
            sb.appendLine(
                "== boost (${SystemClock.uptimeMillis() - t1}ms) windows=${boosted?.windowCount} " +
                    "withheld=${boosted?.withheldPackages} boosted=${boosted?.touchExplorationBoosted} " +
                    "touchExplorationEnd=${am?.isTouchExplorationEnabled} ==",
            )
            sb.appendLine("boostDiag=$lastBoostDiag")
            sb.appendLine(boosted?.text?.take(12000).orEmpty())
            sb.toString()
        }

        private fun globalActionName(action: Int): String? = when (action) {
            AccessibilityService.GLOBAL_ACTION_BACK -> "返回"
            AccessibilityService.GLOBAL_ACTION_HOME -> "回到桌面"
            AccessibilityService.GLOBAL_ACTION_RECENTS -> "打开最近任务"
            AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS -> "下拉通知栏"
            AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN -> "锁定屏幕"
            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (action) {
                    AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS -> "打开快捷设置"
                    AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT -> "系统截屏"
                    else -> null
                }
            } else {
                null
            }
        }
    }
}