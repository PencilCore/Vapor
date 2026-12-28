// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.learn

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.pencilcore.vapor.android.AppResolver
import com.pencilcore.vapor.android.VaporAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/** 学习录制状态：空闲 / 待开始 / 录制中 / 已暂停。 */
enum class LearnPhase { IDLE, READY, RECORDING, PAUSED }

data class LearnState(
    val phase: LearnPhase = LearnPhase.IDLE,
    val sessionId: String = "",
    val startedAt: Long = 0L,
    val stepCount: Int = 0,
) {
    val active: Boolean get() = phase != LearnPhase.IDLE
    /** 是否真的在录制（含暂停）；「待开始」时胶囊已挂出但还没有开始计时和记步。 */
    val recording: Boolean get() = phase == LearnPhase.RECORDING || phase == LearnPhase.PAUSED
}

/** 录制到的一步操作，附带当时的界面树（紧凑文本，已按预算截断）。 */
data class LearnedStep(
    /** 1 开始的步骤序号。 */
    val index: Int = 0,
    /** 该步骤发生时的录制时间（已扣除暂停时长，毫秒）。 */
    val atMs: Long = 0L,
    /** click / long_click / input / scroll / window / page */
    val action: String = "",
    /** 点击 / 长按 / 输入 / 滑动 / 切换 / 页面 */
    val actionLabel: String = "",
    val packageName: String = "",
    val appName: String = "",
    val pageTitle: String = "",
    /** 操作目标（控件文字 / 描述 / id / 类名），没有就是空串。 */
    val target: String = "",
    /** 这一步的完整描述，如 点击「搜索」。 */
    val detail: String = "",
    val viewId: String? = null,
    val className: String? = null,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    /** 当时的界面树（已按预算截断）；[treeReuse] 为 true 表示与上一步相同、这里为空。 */
    val tree: String = "",
    val treeReuse: Boolean = false,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val hasBounds: Boolean get() = right > left && bottom > top
}

/** 一次学习录制结束后的结果（步骤 + 时长 + 起始时间）。 */
data class LearnedSession(
    val id: String,
    val createdAt: Long,
    val durationMs: Long,
    val steps: List<LearnedStep>,
)

/**
 * 自动化 · 学习：录制用户在手机上的操作步骤与每一步的界面树。
 *
 * - 由 [arm] / [begin] / [pause] / [resume] / [stop] 控制（界面层调用，主线程）：
 *   [arm] 只挂出胶囊进入「待开始」，用户手动点胶囊上的「开始」调用 [begin] 才真正开始录制，不会自动开始；
 * - [VaporAccessibilityService] 在 onAccessibilityEvent 里转发事件，本对象从中提取
 *   点击 / 长按 / 输入 / 滑动 / 窗口切换 步骤并附上当时的界面树快照；
 * - Vapor 自己包名的事件（录制胶囊、结束提示、Vapor 自己的界面）一律忽略：点击胶囊不计入步骤；
 * - 录制过程中把当前界面上的其他窗口记录进界面树时，由无障碍服务过滤掉 Vapor 自己的无障碍浮层；
 * - 同一次输入连续触发多次 text_changed 会合并成一步，连续滑动也会合并，避免刷屏；
 * - 只保存在内存里，结束时通过 [finished] 交给界面层转存到本机文件，不改动任何已有数据。
 */
object LearnRecorder {
    private const val MAX_STEPS = 80
    private const val MAX_TREE_CHARS = 2600
    private const val CLICK_DEDUPE_MS = 450L
    private const val INPUT_MERGE_MS = 2600L
    private const val SCROLL_MERGE_MS = 1600L
    private const val MAX_LABEL_CHARS = 40
    private const val MAX_PAGE_TITLE_CHARS = 40
    private val WHITESPACE = Regex("\\s+")

    private val _state = MutableStateFlow(LearnState())
    val state: StateFlow<LearnState> = _state.asStateFlow()

    /** 每次 [stop] 发布一次会话结果；界面层消费后调用 [clearFinished]。 */
    private val _finished = MutableStateFlow<LearnedSession?>(null)
    val finished: StateFlow<LearnedSession?> = _finished.asStateFlow()

    @Volatile
    private var appContext: Context? = null
    private var imePackage: String = ""
    private var startedAtWall = 0L
    private var segmentStartUptime = 0L
    private var accumulatedMs = 0L
    private val steps = ArrayList<LearnedStep>()
    private var lastTree = ""
    private var lastPackage = ""
    private var lastWindowClass = ""
    private var lastStepUptime = 0L
    private val labelCache = HashMap<String, String>()
    /** 系统桌面包名：按 Home 回桌面 / 在桌面点图标只是打开目标 App 的中转，不记为学习步骤。 */
    private var homePackages: Set<String> = emptySet()

    /** 常见厂商桌面包名兜底（部分 ROM 的 HOME intent 解析不到当前桌面）。 */
    private val knownHomePackages = setOf(
        "com.miui.home",
        "com.huawei.android.launcher",
        "com.hihonor.android.launcher",
        "com.oppo.launcher",
        "com.coloros.launcher",
        "com.vivo.launcher",
        "com.bbk.launcher2",
        "com.android.launcher",
        "com.android.launcher2",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.sec.android.app.launcher",
        "com.oneplus.launcher",
        "com.transsion.hilauncher",
    )

    /** 录制胶囊窗口在屏幕上的范围（录制层布局后上报）；落在其中的点击一律不算步骤。 */
    @Volatile
    private var capsuleRect: Rect? = null

    /** 当前是否处于一次学习录制会话里（待开始 / 录制中 / 已暂停，胶囊可见）。无障碍服务导出界面树时据此过滤自身浮层。 */
    val isActive: Boolean get() = _state.value.active

    fun setCapsuleBounds(left: Int, top: Int, right: Int, bottom: Int) {
        capsuleRect = if (right > left && bottom > top) Rect(left, top, right, bottom) else null
    }

    fun clearCapsuleBounds() {
        capsuleRect = null
    }

    // ---- 录制控制 ----

    /**
     * 挂出录制胶囊并进入「待开始」：只准备环境，不自动开始录制（不计时、不记步）。
     * 等用户手动点胶囊上的「开始」由 [begin] 真正开录；已经在录制 / 待开始 / 暂停时返回 false。
     */
    @Synchronized
    fun arm(context: Context): Boolean {
        if (_state.value.active) return false
        val app = context.applicationContext
        appContext = app
        imePackage = runCatching {
            Settings.Secure.getString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.substringBefore('/')
                ?.takeIf { it.isNotBlank() }
        }.getOrNull().orEmpty()
        startedAtWall = 0L
        segmentStartUptime = 0L
        accumulatedMs = 0L
        steps.clear()
        lastTree = ""
        lastPackage = ""
        lastWindowClass = ""
        lastStepUptime = 0L
        labelCache.clear()
        homePackages = runCatching { AppResolver.homePackages(app) }.getOrDefault(emptySet()) + knownHomePackages
        _finished.value = null
        _state.value = LearnState(phase = LearnPhase.READY)
        return true
    }

    /** 用户在胶囊上点「开始」后调用：从「待开始」进入录制中，从这一刻开始计时和记步；不在待开始状态返回 false。 */
    @Synchronized
    fun begin(): Boolean {
        if (_state.value.phase != LearnPhase.READY) return false
        startedAtWall = System.currentTimeMillis()
        segmentStartUptime = SystemClock.uptimeMillis()
        accumulatedMs = 0L
        val id = "learn-$startedAtWall-${(1000..9999).random()}"
        _state.value = LearnState(LearnPhase.RECORDING, id, startedAtWall, 0)
        return true
    }

    @Synchronized
    fun pause() {
        if (_state.value.phase != LearnPhase.RECORDING) return
        accumulatedMs += (SystemClock.uptimeMillis() - segmentStartUptime).coerceAtLeast(0L)
        _state.value = _state.value.copy(phase = LearnPhase.PAUSED)
    }

    @Synchronized
    fun resume() {
        if (_state.value.phase != LearnPhase.PAUSED) return
        segmentStartUptime = SystemClock.uptimeMillis()
        _state.value = _state.value.copy(phase = LearnPhase.RECORDING)
    }

    /** 结束录制并发布结果；当前没有在录制时返回 null。待开始阶段点「关闭 / 取消」直接收起，不产生记录。 */
    @Synchronized
    fun stop(): LearnedSession? {
        val current = _state.value
        if (!current.active) return null
        if (current.phase == LearnPhase.READY) {
            _state.value = LearnState()
            steps.clear()
            return null
        }
        if (current.phase == LearnPhase.RECORDING) {
            accumulatedMs += (SystemClock.uptimeMillis() - segmentStartUptime).coerceAtLeast(0L)
        }
        val session = LearnedSession(
            id = current.sessionId,
            createdAt = current.startedAt,
            durationMs = accumulatedMs,
            steps = steps.toList(),
        )
        _state.value = LearnState()
        steps.clear()
        lastTree = ""
        _finished.value = session
        return session
    }

    @Synchronized
    fun clearFinished() {
        _finished.value = null
    }

    /** 已录制时长（毫秒）：录制中实时增长，暂停期间冻结，待开始时为 0。 */
    @Synchronized
    fun elapsedMs(): Long {
        val current = _state.value
        return when (current.phase) {
            LearnPhase.RECORDING -> accumulatedMs + (SystemClock.uptimeMillis() - segmentStartUptime).coerceAtLeast(0L)
            LearnPhase.PAUSED -> accumulatedMs
            LearnPhase.READY, LearnPhase.IDLE -> 0L
        }
    }

    // ---- 无障碍事件 ----

    /**
     * 由 VaporAccessibilityService 在 onAccessibilityEvent（主线程）里调用。
     * 只处理录制中（未暂停）的事件；Vapor 自己包名的窗口（含录制胶囊）一律忽略。
     */
    @Synchronized
    fun onAccessibilityEvent(event: AccessibilityEvent, service: VaporAccessibilityService) {
        if (_state.value.phase != LearnPhase.RECORDING) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isBlank()) return
        // 录制胶囊、结束提示和 Vapor 自己的界面：点击胶囊不计入步骤。
        if (pkg == service.packageName) return
        if (pkg == "com.android.systemui") return
        if (imePackage.isNotBlank() && pkg == imePackage) return
        // 系统桌面只是中转：按 Home 回桌面、在桌面点应用图标都不记为步骤（否则每条记录都会先出现「系统桌面」）。
        if (pkg in homePackages) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> onWindowStateChanged(event, service, pkg)
            AccessibilityEvent.TYPE_VIEW_CLICKED -> onViewClicked(event, service, pkg, longClick = false)
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> onViewClicked(event, service, pkg, longClick = true)
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> onTextChanged(event, service, pkg)
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> onScrolled(event, service, pkg)
        }
    }

    private fun onWindowStateChanged(event: AccessibilityEvent, service: VaporAccessibilityService, pkg: String) {
        val cls = event.className?.toString().orEmpty()
        val clsChanged = cls.isNotBlank() && cls != lastWindowClass
        val pkgChanged = pkg != lastPackage
        if (!pkgChanged && !clsChanged) return
        lastPackage = pkg
        lastWindowClass = cls
        // 从 Vapor 按 Home 键回到桌面只是中转，不记为步骤（免得每条学习记录都以「打开桌面」开头）。
        if (pkgChanged && (cls.contains("launcher", ignoreCase = true) || pkg.contains("launcher", ignoreCase = true))) return
        val appName = appLabel(service, pkg)
        val title = event.text
            ?.mapNotNull { it?.toString()?.trim() }
            ?.firstOrNull { it.isNotBlank() && it.length <= MAX_PAGE_TITLE_CHARS }
            .orEmpty()
        if (pkgChanged) {
            addStep(
                service = service,
                action = "window",
                actionLabel = "切换",
                pkg = pkg,
                appName = appName,
                pageTitle = title,
                target = appName,
                detail = "打开「$appName」",
                viewId = null,
                className = cls.takeIf { it.isNotBlank() },
                rect = null,
            )
        } else {
            val page = title.ifBlank { cls.substringAfterLast('.') }
            addStep(
                service = service,
                action = "page",
                actionLabel = "页面",
                pkg = pkg,
                appName = appName,
                pageTitle = title,
                target = page,
                detail = "进入页面「$page」",
                viewId = null,
                className = cls.takeIf { it.isNotBlank() },
                rect = null,
            )
        }
    }

    private fun onViewClicked(event: AccessibilityEvent, service: VaporAccessibilityService, pkg: String, longClick: Boolean) {
        if (pkg != lastPackage) lastPackage = pkg
        val node = runCatching { event.source }.getOrNull()
        val rect = boundsOf(node)
        if (rect != null && insideCapsule(rect)) return
        val label = nodeLabel(node, event)
        val viewId = node?.viewIdResourceName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        val cls = (node?.className ?: event.className)?.toString()?.substringAfterLast('.')?.takeIf { it.isNotBlank() }
        val target = label.ifEmpty { viewId ?: cls ?: "控件" }
        val detail = (if (longClick) "长按「" else "点击「") + target + "」"
        val nowUp = SystemClock.uptimeMillis()
        val last = steps.lastOrNull()
        if (last != null && last.action == (if (longClick) "long_click" else "click") &&
            last.packageName == pkg && last.target == target && nowUp - lastStepUptime < CLICK_DEDUPE_MS
        ) {
            return
        }
        addStep(
            service = service,
            action = if (longClick) "long_click" else "click",
            actionLabel = if (longClick) "长按" else "点击",
            pkg = pkg,
            appName = appLabel(service, pkg),
            pageTitle = "",
            target = target,
            detail = detail,
            viewId = viewId,
            className = cls,
            rect = rect,
        )
    }

    private fun onTextChanged(event: AccessibilityEvent, service: VaporAccessibilityService, pkg: String) {
        if (pkg != lastPackage) lastPackage = pkg
        val node = runCatching { event.source }.getOrNull()
        val rawText = event.text?.joinToString("") { it?.toString().orEmpty() }.orEmpty()
            .ifEmpty { runCatching { node?.text?.toString() }.getOrNull().orEmpty() }
        val viewId = node?.viewIdResourceName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        val hint = sequenceOf(
            runCatching { node?.hintText?.toString() }.getOrNull(),
            runCatching { node?.contentDescription?.toString() }.getOrNull(),
        ).mapNotNull { it?.let(::cleanLabel)?.takeIf { label -> label.isNotEmpty() } }.firstOrNull()
        val label = hint ?: viewId ?: "输入框"
        val password = runCatching { node?.isPassword == true }.getOrDefault(false)
        val detail = when {
            rawText.isEmpty() -> "清空「$label」"
            password -> "在「$label」输入密码（内容已隐藏）"
            else -> "在「$label」输入「${cleanLabel(rawText).take(60)}」"
        }
        val nowUp = SystemClock.uptimeMillis()
        val last = steps.lastOrNull()
        if (last != null && last.action == "input" && last.packageName == pkg && last.target == label &&
            nowUp - lastStepUptime < INPUT_MERGE_MS
        ) {
            // 连续输入（每个字符都触发一次 text_changed）合并成一步：保留原序号/时间/界面树，只更新文字。
            if (last.detail != detail) {
                steps[steps.size - 1] = last.copy(detail = detail)
            }
            lastStepUptime = nowUp
            return
        }
        addStep(
            service = service,
            action = "input",
            actionLabel = "输入",
            pkg = pkg,
            appName = appLabel(service, pkg),
            pageTitle = "",
            target = label,
            detail = detail,
            viewId = viewId,
            className = node?.className?.toString()?.substringAfterLast('.')?.takeIf { it.isNotBlank() },
            rect = boundsOf(node),
        )
    }

    private fun onScrolled(event: AccessibilityEvent, service: VaporAccessibilityService, pkg: String) {
        if (pkg != lastPackage) lastPackage = pkg
        val nowUp = SystemClock.uptimeMillis()
        val last = steps.lastOrNull()
        if (last != null && last.action == "scroll" && last.packageName == pkg && nowUp - lastStepUptime < SCROLL_MERGE_MS) {
            return
        }
        val node = runCatching { event.source }.getOrNull()
        val viewId = node?.viewIdResourceName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        val label = sequenceOf(
            runCatching { node?.contentDescription?.toString() }.getOrNull(),
            viewId,
        ).mapNotNull { it?.let(::cleanLabel)?.takeIf { label -> label.isNotEmpty() } }.firstOrNull()
        val direction = scrollDirection(event)
        val detail = buildString {
            if (direction.isNotEmpty()) append(direction) else append("滑动")
            if (!label.isNullOrEmpty()) append("「").append(label).append("」") else append("页面")
        }
        addStep(
            service = service,
            action = "scroll",
            actionLabel = "滑动",
            pkg = pkg,
            appName = appLabel(service, pkg),
            pageTitle = "",
            target = label ?: "",
            detail = detail,
            viewId = viewId,
            className = node?.className?.toString()?.substringAfterLast('.')?.takeIf { it.isNotBlank() },
            rect = boundsOf(node),
            captureTree = false,
        )
    }

    /** 由 AccessibilityEvent 的滚动增量推断方向；拿不到增量时返回空串（显示为「滑动」）。 */
    private fun scrollDirection(event: AccessibilityEvent): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return ""
        val dx = runCatching { event.scrollDeltaX }.getOrDefault(0)
        val dy = runCatching { event.scrollDeltaY }.getOrDefault(0)
        if (dx == 0 && dy == 0) return ""
        return if (abs(dy) >= abs(dx)) {
            if (dy > 0) "向下滚动" else "向上滚动"
        } else {
            if (dx > 0) "向右滚动" else "向左滚动"
        }
    }

    // ---- 步骤与界面树 ----

    private fun addStep(
        service: VaporAccessibilityService,
        action: String,
        actionLabel: String,
        pkg: String,
        appName: String,
        pageTitle: String,
        target: String,
        detail: String,
        viewId: String?,
        className: String?,
        rect: Rect?,
        captureTree: Boolean = true,
    ) {
        if (steps.size >= MAX_STEPS) return
        val tree = if (captureTree) captureTree(service) else ""
        val reuse = if (captureTree) {
            val same = tree.isNotEmpty() && tree == lastTree
            if (tree.isNotEmpty()) lastTree = tree
            same
        } else {
            lastTree.isNotEmpty()
        }
        val step = LearnedStep(
            index = steps.size + 1,
            atMs = elapsedMsLocked(),
            action = action,
            actionLabel = actionLabel,
            packageName = pkg,
            appName = appName,
            pageTitle = pageTitle,
            target = target,
            detail = detail,
            viewId = viewId,
            className = className,
            left = rect?.left ?: 0,
            top = rect?.top ?: 0,
            right = rect?.right ?: 0,
            bottom = rect?.bottom ?: 0,
            tree = if (reuse) "" else tree,
            treeReuse = reuse,
        )
        steps.add(step)
        lastStepUptime = SystemClock.uptimeMillis()
        _state.value = _state.value.copy(stepCount = steps.size)
    }

    private fun elapsedMsLocked(): Long {
        val current = _state.value
        return when (current.phase) {
            LearnPhase.RECORDING -> accumulatedMs + (SystemClock.uptimeMillis() - segmentStartUptime).coerceAtLeast(0L)
            LearnPhase.PAUSED -> accumulatedMs
            LearnPhase.READY, LearnPhase.IDLE -> 0L
        }
    }

    /** 读取当前主屏应用的界面树（跳过 Vapor 自己的无障碍浮层），压成一行行文本并按预算截断。 */
    private fun captureTree(service: VaporAccessibilityService): String {
        val text = runCatching { service.dumpLearnTree() }.getOrDefault("")
        if (text.isBlank()) return ""
        val compact = text.lineSequence()
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
        if (compact.isEmpty()) return ""
        val safe = compact
        return if (safe.length <= MAX_TREE_CHARS) safe else safe.take(MAX_TREE_CHARS) + "…"
    }

    private fun boundsOf(node: AccessibilityNodeInfo?): Rect? {
        if (node == null) return null
        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }.getOrNull() ?: return null
        return rect.takeIf { it.right > it.left && it.bottom > it.top }
    }

    private fun insideCapsule(rect: Rect): Boolean {
        val capsule = capsuleRect ?: return false
        return capsule.contains(rect.centerX(), rect.centerY())
    }

    /** 取控件最像「名字」的文字：可见文字 → 内容描述 → 事件携带文字；都空返回空串。 */
    private fun nodeLabel(node: AccessibilityNodeInfo?, event: AccessibilityEvent): String {
        val candidates = ArrayList<String>(6)
        runCatching { node?.text?.toString() }.getOrNull()?.let { candidates += it }
        runCatching { node?.contentDescription?.toString() }.getOrNull()?.let { candidates += it }
        event.text?.forEach { text -> text?.toString()?.let { candidates += it } }
        return candidates.asSequence()
            .map(::cleanLabel)
            .firstOrNull { it.isNotEmpty() }
            ?.take(MAX_LABEL_CHARS)
            ?: ""
    }

    private fun cleanLabel(raw: String): String = WHITESPACE.replace(raw, " ").trim()

    private fun appLabel(service: VaporAccessibilityService, pkg: String): String {
        labelCache[pkg]?.let { return it }
        val fromPm = runCatching {
            val pm = service.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrNull()
        // 部分 ROM 对第三方应用拿不到 ApplicationInfo：回退到启动器应用索引里的应用名，最后才用包名兜底。
        val label = sequenceOf(fromPm, AppResolver.labelForPackage(service, pkg))
            .mapNotNull { it?.let(::cleanLabel)?.takeIf { text -> text.isNotEmpty() } }
            .firstOrNull()
            ?: pkg
        labelCache[pkg] = label
        return label
    }
}