// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.call

import android.app.Application
import android.graphics.Color as AndroidColor
import android.graphics.PixelFormat
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pencilcore.vapor.android.VaporAccessibilityService
import com.pencilcore.vapor.android.display.UiTreeNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import studio.unl.vapor.overlay.ForegroundBallHost
import studio.unl.vapor.overlay.OverlayLifecycleOwner
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporTheme
import studio.unl.vapor.ui.theme.VaporType
import kotlin.math.roundToInt

/**
 * 无障碍标注层（调试用，系统级悬浮层）：
 * - 复用悬浮球同款 TYPE_ACCESSIBILITY_OVERLAY 悬浮窗（不用悬浮窗权限，Vapor 自己的浮层窗口天然被界面树过滤）；
 * - 数据来自 [VaporAccessibilityService.captureUiTree]（主屏 DEFAULT_DISPLAY），bounds 是屏幕原始像素 1:1；
 * - 只给可交互节点（点/长按/输入/滚动/开关）画框 + 胶囊标签；默认纯看整窗触摸穿透，可切「可点模式」；
 * - 标签文字：contentDescription（alt 无障碍替代文本）优先 → text → 角色名「按钮 / 输入框 / 列表 / 开关」；
 * - 标注层自己编号（1..N），不改模型看到的界面树文本；语音「点 3 号」「点 设置」由本层按快照映射后直接点。
 */
object AccessibilityLabelOverlay {
    private const val MAX_LABELS = 60
    /**
     * 轮询间隔：窗口切换事件会即时触发刷新，轮询负责同窗内的内容变化。
     * 一次快照 300~700ms 时如果还按 900ms×2 退避，体感就是界面变了 2 秒后才重新编号；
     * 现在起步 600ms、慢界面按「本次耗时 + 350ms」自适应（最长 1.6s），只有录音/转写短窗口才暂停，
     * 模型思考/执行工具期间继续刷新，工具结束再主动补刷一次。
     */
    private const val POLL_INTERVAL_MS = 600L
    /** 单次快照 >= 这个耗时，就认为当前界面是「慢界面」，下次轮询间隔按耗时自适应拉长。 */
    private const val SLOW_CAPTURE_MS = 150L
    private const val MAX_POLL_INTERVAL_MS = 1600L
    /** 窗口变化事件合并防抖（滚动/列表刷新会连发很多条）。 */
    private const val WINDOW_DEBOUNCE_MS = 70L
    /** 两次刷新之间的最小间隔（节流）。 */
    private const val WINDOW_MIN_INTERVAL_MS = 180L

    /** 每次读屏刷新耗时回调：(耗时ms, 标出的节点数, 包名, 快照是否变化)；语音操控模式用来打日志。 */
    var onRefreshTiming: ((Long, Int, String, Boolean) -> Unit)? = null

    data class LabeledNode(
        val number: Int,
        val node: UiTreeNode,
        /** 标注牌主文字：alt（contentDescription）优先 → text → 角色名。 */
        val title: String,
        /** 无障碍替代文本（alt）：contentDescription，缺省回退 text。 */
        val alt: String,
        val role: String,
    )

    data class OverlaySnapshot(
        val pkg: String = "",
        val nodes: List<LabeledNode> = emptyList(),
        val at: Long = 0L,
    )

    var enabled by mutableStateOf(false)
        private set
    /** 可点模式（false = 纯看，整层触摸穿透；true = 标注牌可点、空白处转发给底层 App）。 */
    var clickable by mutableStateOf(false)
        private set
    /** 第二档密度：除可交互节点外，把有文字的静态节点也标出来。 */
    var verbose by mutableStateOf(false)
        private set
    /** 关键词过滤：非空时只标 alt / text 含该关键词的节点。 */
    var keyword by mutableStateOf("")
        private set
    val snapshot = mutableStateOf(OverlaySnapshot())
    var selected by mutableStateOf<LabeledNode?>(null)
        private set

    private var app: Application? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pollJob: Job? = null
    private var observerJob: Job? = null
    private var injectionShield = false
    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var attached = false
    private var refreshing = false
    private var pendingRefresh = false
    private var lastRefreshAt = 0L
    private var debounceJob: Job? = null
    /** 最近一次快照耗时（ms）：用来把轮询间隔按慢界面自适应拉长。 */
    @Volatile
    private var lastCostMs = 0L
    /** 后台轮询 / 窗口事件刷新的暂停开关：录音、转写、模型思考期间暂停，把主线程和 binder 让给语音链路。 */
    @Volatile
    private var pollingPaused = false

    private val injectionShieldListener: (Boolean) -> Unit = { active ->
        injectionShield = active
        updateTouchFlags()
    }

    /** 前台窗口切换 / 内容变化 → 尽快刷新标注（不再等 400ms 轮询）。 */
    private val windowListener: () -> Unit = { scheduleWindowRefresh() }

    fun install(app: Application) {
        if (this.app != null) return
        this.app = app
        VaporAccessibilityService.addInjectionShieldListener(injectionShieldListener)
        VaporAccessibilityService.addWindowChangeListener(windowListener)
        pollJob = scope.launch {
            while (true) {
                if (enabled && !pollingPaused && !ForegroundBallHost.vaporUiForegroundFlow.value) {
                    refreshNow()
                }
                // 慢界面按「上次耗时 ×2」拉长间隔（最快 900ms，最慢 3s），不再把后台线程喂满。
                val cost = lastCostMs
                val wait = if (cost >= SLOW_CAPTURE_MS) {
                    (cost + 350L).coerceIn(POLL_INTERVAL_MS, MAX_POLL_INTERVAL_MS)
                } else {
                    POLL_INTERVAL_MS
                }
                delay(wait)
            }
        }
        observerJob = scope.launch {
            snapshotFlow { enabled to clickable }
                .collect { syncWindow() }
        }
        scope.launch {
            ForegroundBallHost.vaporUiForegroundFlow.collect { syncWindow() }
        }
    }

    fun show() {
        if (!enabled) {
            enabled = true
            selected = null
            scope.launch { syncWindow() }
        }
    }

    fun hide() {
        if (enabled) {
            enabled = false
            selected = null
            scope.launch { syncWindow() }
        }
    }

    fun toggle() {
        if (enabled) hide() else show()
    }

    fun applyClickable(value: Boolean) {
        if (clickable != value) {
            clickable = value
            updateTouchFlags()
        }
    }

    fun toggleClickable() = applyClickable(!clickable)

    fun applyVerbose(value: Boolean) {
        if (verbose != value) {
            verbose = value
            scope.launch { refreshNow() }
        }
    }

    fun applyKeyword(value: String) {
        val next = value.trim()
        if (keyword != next) {
            keyword = next
            scope.launch { refreshNow() }
        }
    }

    fun dismissSelected() {
        selected = null
    }

    fun select(item: LabeledNode) {
        selected = item
    }

    /**
     * 暂停/恢复后台自动刷新（录音、转写、模型思考期间暂停；窗口事件和主动 refreshNow 不受影响）。
     * 恢复时立刻补刷一次，保证标号不过期。
     */
    fun setPollingPaused(paused: Boolean) {
        if (pollingPaused == paused) return
        pollingPaused = paused
        if (!paused && enabled && !ForegroundBallHost.vaporUiForegroundFlow.value) {
            scope.launch { refreshNow() }
        }
    }

    /** 窗口变化触发的即时刷新：防抖合并 + 最小间隔节流（Main.immediate）；暂停期间直接跳过。 */
    private fun scheduleWindowRefresh() {
        if (!enabled || pollingPaused || ForegroundBallHost.vaporUiForegroundFlow.value || !VaporAccessibilityService.isConnected()) return
        if (debounceJob?.isActive == true) return
        debounceJob = scope.launch {
            delay(WINDOW_DEBOUNCE_MS)
            val wait = lastRefreshAt + WINDOW_MIN_INTERVAL_MS - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            refreshNow()
        }
    }

    /** 读一次当前主屏界面树并重建标注快照（主线程调用即可）。走轻量读树，不拼树文本、不触发触摸探索重读。 */
    suspend fun refreshNow() {
        if (refreshing) {
            // 上一轮还在跑（慢界面常见）：只记个标记、本轮直接返回，不在这里排队连轴转地抓树。
            pendingRefresh = true
            return
        }
        refreshing = true
        try {
            pendingRefresh = false
            refreshOnce()
        } finally {
            refreshing = false
        }
        // 抓树期间又收到窗口变化/工具结束的刷新请求：补刷一次，不要等下一轮 600ms 轮询。
        if (pendingRefresh) {
            pendingRefresh = false
            if (enabled && !pollingPaused && !ForegroundBallHost.vaporUiForegroundFlow.value) {
                scope.launch {
                    delay(60L)
                    refreshNow()
                }
            }
        }
    }

    private suspend fun refreshOnce() {
        val startedAt = System.currentTimeMillis()
        val tree = runCatching { VaporAccessibilityService.captureOverlayTree(Display.DEFAULT_DISPLAY) }.getOrNull() ?: return
        lastCostMs = System.currentTimeMillis() - startedAt
        val app = app ?: return
        val metrics = app.resources.displayMetrics
        val next = buildOverlaySnapshot(
            roots = tree.nodes,
            pkg = tree.activePackage,
            verbose = verbose,
            keyword = keyword,
            screenW = metrics.widthPixels,
            screenH = metrics.heightPixels,
        )
        lastRefreshAt = System.currentTimeMillis()
        val current = snapshot.value
        val changed = next.pkg != current.pkg || next.nodes != current.nodes
        onRefreshTiming?.invoke(lastRefreshAt - startedAt, next.nodes.size, next.pkg, changed)
        if (!changed) return
        snapshot.value = next
        val sel = selected
        if (sel != null) selected = next.nodes.firstOrNull { it.number == sel.number }
    }

    /** 按当前快照的编号找节点（1-based，与悬浮标注牌上的编号一致）。 */
    fun findNodeByNumber(number: Int): LabeledNode? =
        snapshot.value.nodes.firstOrNull { it.number == number }

    /**
     * 语音「点击 xxx」：按 alt（contentDescription）/ text 关键词匹配当前快照。
     * 精确匹配优先，其次包含匹配；同池里可交互节点优先。
     */
    fun findNodeByKeyword(text: String): LabeledNode? {
        val key = text.trim()
        if (key.isEmpty()) return null
        val nodes = snapshot.value.nodes
        val exact = nodes.filter { it.alt.equals(key, true) || it.node.text.equals(key, true) }
        val pool = if (exact.isNotEmpty()) exact else nodes.filter {
            it.alt.contains(key, true) || it.node.text.contains(key, true)
        }
        return pool.firstOrNull { isInteractive(it.node) } ?: pool.firstOrNull()
    }

    /** 点标注牌：在节点中心注入一次无障碍点击（当前快照编号）。 */
    fun tapNumber(number: Int, onResult: ((String) -> Unit)? = null): Boolean {
        val item = findNodeByNumber(number) ?: return false
        tapNode(item, onResult)
        return true
    }

    /** 语音「点 xxx」：按 alt / text 关键词匹配当前快照里唯一或首个可点节点。 */
    fun tapByKeyword(text: String, onResult: ((String) -> Unit)? = null): Boolean {
        val target = findNodeByKeyword(text) ?: return false
        tapNode(target, onResult)
        return true
    }

    fun tapNode(item: LabeledNode, onResult: ((String) -> Unit)? = null) {
        selected = item
        scope.launch {
            val result = runCatching {
                VaporAccessibilityService.tap(item.node.centerX.toFloat(), item.node.centerY.toFloat())
            }.getOrNull().orEmpty()
            onResult?.invoke(result.ifBlank { "已点 ${item.number} 号" })
        }
    }

    /** 可点模式空白处的点击转发给底层 App。 */
    fun forwardTap(x: Float, y: Float) {
        if (selected != null) {
            selected = null
            return
        }
        scope.launch {
            runCatching { VaporAccessibilityService.tap(x, y) }
        }
    }

    fun isInteractive(node: UiTreeNode): Boolean =
        node.clickable || node.longClickable || node.editable || node.scrollable || node.checkable

    private fun syncWindow() {
        val app = app ?: return
        val shouldShow = enabled && !ForegroundBallHost.vaporUiForegroundFlow.value && VaporAccessibilityService.isConnected()
        if (shouldShow) ensureShown(app) else detachWindow()
        updateTouchFlags()
    }

    private fun ensureShown(app: Application) {
        if (attached && composeView?.isAttachedToWindow == true) return
        if (composeView != null) detachWindow()
        val owner = OverlayLifecycleOwner()
        val view = ComposeView(app).apply {
            setBackgroundColor(AndroidColor.TRANSPARENT)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent { VaporTheme { LabelOverlayContent() } }
        }
        owner.attach()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            overlayWindowFlags(),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (!VaporAccessibilityService.addOverlayView(view, params)) {
            runCatching { view.disposeComposition() }
            runCatching { owner.dispose() }
            return
        }
        composeView = view
        lifecycleOwner = owner
        windowParams = params
        attached = true
        scope.launch { refreshNow() }
    }

    private fun detachWindow() {
        val view = composeView ?: return
        runCatching { VaporAccessibilityService.removeOverlayView(view) }
        runCatching { view.disposeComposition() }
        runCatching { lifecycleOwner?.dispose() }
        composeView = null
        lifecycleOwner = null
        windowParams = null
        attached = false
    }

    private fun overlayWindowFlags(): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        // 纯看模式 / 服务正在注入手势（包括本层自己的点击）：整窗触摸穿透。
        if (!clickable || injectionShield) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return flags
    }

    private fun updateTouchFlags() {
        val view = composeView ?: return
        val params = windowParams ?: return
        val flags = overlayWindowFlags()
        if (params.flags != flags) {
            params.flags = flags
            runCatching { VaporAccessibilityService.updateOverlayView(view, params) }
        }
    }
}

/** 纯函数：把界面树根节点拍平成带编号的标注节点（方便单测）。 */
internal fun buildOverlaySnapshot(
    roots: List<UiTreeNode>,
    pkg: String,
    verbose: Boolean,
    keyword: String,
    screenW: Int,
    screenH: Int,
): AccessibilityLabelOverlay.OverlaySnapshot {
    val all = ArrayList<UiTreeNode>()
    fun walk(node: UiTreeNode, depth: Int) {
        if (depth > 64) return
        all.add(node)
        node.children.forEach { walk(it, depth + 1) }
    }
    roots.forEach { walk(it, 0) }
    val kw = keyword.trim()
    val seen = HashSet<String>()
    val picked = ArrayList<UiTreeNode>()
    for (node in all) {
        if (!node.visible) continue
        val b = node.bounds
        if (b.width() <= 6 || b.height() <= 6) continue
        if (b.right <= 0 || b.bottom <= 0 || b.left >= screenW || b.top >= screenH) continue
        val interactive = AccessibilityLabelOverlay.isInteractive(node)
        if (!interactive && !verbose) continue
        if (kw.isNotEmpty()) {
            val hit = node.label.contains(kw, ignoreCase = true) ||
                node.description.contains(kw, ignoreCase = true) ||
                node.text.contains(kw, ignoreCase = true)
            if (!hit) continue
        }
        val key = "${b.left},${b.top},${b.right},${b.bottom}|${node.text}|${node.description}"
        if (!seen.add(key)) continue
        picked.add(node)
        if (picked.size >= 60) break
    }
    val labeled = picked.mapIndexed { index, node ->
        val role = roleOf(node)
        val alt = node.description.ifBlank { node.text }.trim()
        val title = alt.ifBlank { role }
        AccessibilityLabelOverlay.LabeledNode(
            number = index + 1,
            node = node,
            title = title,
            alt = alt,
            role = role,
        )
    }
    return AccessibilityLabelOverlay.OverlaySnapshot(pkg = pkg, nodes = labeled, at = System.currentTimeMillis())
}

internal fun roleOf(node: UiTreeNode): String = when {
    node.editable -> "输入框"
    node.checkable -> "开关"
    node.scrollable -> "列表"
    node.clickable || node.longClickable -> "按钮"
    else -> "文字"
}

@Composable
private fun LabelOverlayContent() {
    val snap by AccessibilityLabelOverlay.snapshot
    val clickable = AccessibilityLabelOverlay.clickable
    val selected = AccessibilityLabelOverlay.selected
    val density = LocalDensity.current
    val screenW = LocalContext.current.resources.displayMetrics.widthPixels.toFloat()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(clickable) {
                if (clickable) {
                    detectTapGestures { pos -> AccessibilityLabelOverlay.forwardTap(pos.x, pos.y) }
                }
            },
    ) {
        if (snap.nodes.isNotEmpty()) {
            Canvas(Modifier.fillMaxSize()) {
                snap.nodes.forEach { item ->
                    val b = item.node.bounds
                    val color = when {
                        item.node.editable -> VaporColors.Primary
                        item.node.checkable || item.node.scrollable -> VaporColors.Primary.copy(alpha = 0.82f)
                        else -> VaporColors.Primary
                    }
                    drawRoundRect(
                        color = color.copy(alpha = 0.92f),
                        topLeft = Offset(b.left.toFloat(), b.top.toFloat()),
                        size = Size(b.width().toFloat(), b.height().toFloat()),
                        cornerRadius = CornerRadius(6.dp.toPx()),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
            snap.nodes.forEach { item -> LabelBadge(item = item, clickable = clickable, maxX = screenW) }
            StatusChip(snap = snap, clickable = clickable)
        }
        if (selected != null) SelectedInfoBar(item = selected!!)
    }
}

@Composable
private fun LabelBadge(item: AccessibilityLabelOverlay.LabeledNode, clickable: Boolean, maxX: Float) {
    val density = LocalDensity.current
    val b = item.node.bounds
    val badgeH = with(density) { 22.dp.toPx() }
    val clampPx = with(density) { 170.dp.toPx() }
    val x = b.left.coerceIn(0, (maxX - clampPx).coerceAtLeast(0f).roundToInt())
    val y = (b.top - badgeH).coerceAtLeast(0f).roundToInt()
    Box(
        modifier = Modifier
            .offset { IntOffset(x, y) }
            .background(VaporColors.GlassSurfaceStrong, VaporCorners.Pill)
            .border(1.dp, VaporColors.Primary.copy(alpha = 0.55f), VaporCorners.Pill)
            .then(
                if (clickable) {
                    Modifier.pointerInput(item.number, item.node.bounds) {
                        detectTapGestures(
                            onTap = { AccessibilityLabelOverlay.tapNode(item) },
                            onLongPress = { AccessibilityLabelOverlay.select(item) },
                        )
                    }
                } else Modifier
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .background(VaporColors.Primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                VaporText(
                    text = item.number.toString(),
                    style = VaporType.Caption.copy(fontSize = 9.sp, lineHeight = 11.sp),
                    color = VaporColors.OnPrimary,
                    maxLines = 1,
                    localize = false,
                )
            }
            VaporText(
                text = item.title.take(14),
                style = VaporType.Caption.copy(fontSize = 10.sp, lineHeight = 12.sp),
                color = VaporColors.OnSurface,
                maxLines = 1,
                localize = false,
            )
        }
    }
}

@Composable
private fun StatusChip(snap: AccessibilityLabelOverlay.OverlaySnapshot, clickable: Boolean) {
    val pkg = snap.pkg.substringAfterLast('.')
    val label = buildString {
        append("无障碍标注 · ")
        if (pkg.isNotBlank()) append(pkg).append(" · ")
        append(snap.nodes.size).append(" 个")
        append(if (clickable) " · 可点" else " · 只看")
    }
    Box(
        modifier = Modifier
            .padding(start = 12.dp, top = 40.dp)
            .background(VaporColors.GlassSurfaceStrong.copy(alpha = 0.78f), VaporCorners.Pill)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Pill)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 10.sp, lineHeight = 12.sp),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
            localize = false,
        )
    }
}

@Composable
private fun SelectedInfoBar(item: AccessibilityLabelOverlay.LabeledNode) {
    val b = item.node.bounds
    Box(
        modifier = Modifier
            .fillMaxSize(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Row(
            modifier = Modifier
                .padding(bottom = 36.dp)
                .background(VaporColors.GlassSurfaceStrong, VaporCorners.Pill)
                .border(1.dp, VaporColors.GlassBorder, VaporCorners.Pill)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(
                text = "#${item.number} ${item.role} · ${item.title.take(16)} · ${b.left},${b.top} ${b.width()}×${b.height()}",
                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp),
                color = VaporColors.OnSurface,
                maxLines = 1,
                localize = false,
            )
            Box(
                modifier = Modifier
                    .background(VaporColors.Primary.copy(alpha = 0.16f), VaporCorners.Pill)
                    .border(1.dp, VaporColors.Primary.copy(alpha = 0.5f), VaporCorners.Pill)
                    .pointerInput(item.number) {
                        detectTapGestures {
                            CallMode.sendCommandText("点 ${item.number} 号")
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                VaporText(text = "让模型点", style = VaporType.Caption.copy(fontSize = 11.sp), color = VaporColors.Primary, maxLines = 1)
            }
            Spacer(Modifier.width(2.dp))
            Box(
                modifier = Modifier
                    .pointerInput(Unit) {
                        detectTapGestures { AccessibilityLabelOverlay.dismissSelected() }
                    }
                    .padding(4.dp),
            ) {
                VaporText(text = "关闭", style = VaporType.Caption.copy(fontSize = 11.sp), color = VaporColors.TextTertiary, maxLines = 1)
            }
        }
    }
}