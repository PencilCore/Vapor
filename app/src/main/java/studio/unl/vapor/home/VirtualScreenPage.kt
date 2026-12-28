// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import studio.unl.vapor.i18n.VaporI18n
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pencilcore.vapor.android.AccessibilityDiagnostics
import com.pencilcore.vapor.android.display.PresentedDisplay
import com.pencilcore.vapor.android.display.VirtualDisplayHealth
import com.pencilcore.vapor.android.display.VirtualDisplayInfo
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import studio.unl.vapor.AppearanceSettings
import studio.unl.vapor.PowerLevel
import studio.unl.vapor.SettingsStore
import studio.unl.vapor.ui.components.VaporEffects
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.glassBackdrop
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.overlay.AgentRunControl

private val VirtualExpandEasing = VaporMotion.Expand
private const val VIRTUAL_EXPAND_OPEN_MS = 340
private const val VIRTUAL_EXPAND_CLOSE_MS = 260

/**
 * 虚拟屏页（对话页向右滑出的那一页）：主体只有虚拟屏，顶栏与工作台一样常驻（由外层 ChatScreen 统一绘制）。
 * - 默认显示 1 个空槽位；有 N 块虚拟屏就并排显示 N 个实时槽位（一般就 1 块），点槽位进入二级界面（不自动接管）；
 * - 二级界面底部点「接管」后才暂停 Agent 并允许操作画布；接管期间系统返回键转发给虚拟屏内的应用，未接管时返回退出二级界面；
 * - 已「移交主屏」的应用以卡片留在本页，点「收回虚拟屏」可把主屏任务移回新的虚拟屏（display_recall 同款能力）；
 * - 停在对话页（或退后台）时槽位回到省电档，离开时自动收起展开层。
 */
@Composable
fun VirtualScreenPage(
    /** 本页当前是否停在屏内：控制虚拟屏交互帧率，以及离开时收起展开层。 */
    active: Boolean,
    /** 外观设置：二级界面的整屏背景按它铺（壁纸 / 纯色底，再压暗一层）。 */
    appearance: AppearanceSettings,
    onFullscreenChange: (Boolean) -> Unit = {},
    /** 槽位放大进度（0~1）回写给外层：外层用它像工作台一样让顶栏随放大渐隐。 */
    expandProgress: MutableFloatState? = null,
    /** 请求把虚拟屏页滑到屏内（模型调用 display_present 进入主屏全屏接管、而用户停在别的页时用）。 */
    onOpenVirtualPage: () -> Unit = {},
    /** 当前对话页所属会话 id：虚拟屏任务不属于当前会话时在槽位顶部显示「跳转」按钮。 */
    currentConversationId: String = "",
    /** 点击「跳转」时直接切到发起该虚拟屏任务的会话。 */
    onOpenConversation: (String) -> Unit = {},
    /** 点击「返回会话」时把页面滑回对话页（由外层翻页容器执行）。 */
    onReturnToConversation: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val manager = remember { VirtualDisplayManager.get(context) }
    val sessions by manager.sessionsFlow.collectAsState(initial = emptyList())
    val presented by manager.presentedFlow.collectAsState(initial = emptyList())
    val mainUseId by manager.mainUseFlow.collectAsState(initial = null)
    val notice by manager.noticeFlow.collectAsState(initial = null)
    val runState by AgentRunControl.state.collectAsState()
    // 健康检测状态：helper 存活 / 是否出画面 / 无障碍能否看到虚拟屏窗口；本页可见时每 2 秒刷新。
    var healthById by remember { mutableStateOf<Map<String, VirtualDisplayHealth>>(emptyMap()) }
    var restartingId by remember { mutableStateOf<String?>(null) }
    // 退后台（Activity 暂停）时也要把虚拟屏切回省电档，避免后台持续收帧耗电。
    val lifecycleOwner = LocalLifecycleOwner.current
    var appResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> appResumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> appResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val slotInteractive = active && appResumed
    var expandedId by remember { mutableStateOf<String?>(null) }
    // 放大二级界面 / 主屏接管期间，页面其它槽位被盖在下面不可见：只保留聚焦这一块的高帧率预览，其余屏暂停（多屏时显著降负载）。
    val focusedSessionId = mainUseId ?: expandedId
    // 本页可见时把虚拟屏切到交互预览档（默认 30fps，设置里开了高性能才 60fps；多屏同看时 AgentDisplay 会自动按屏数均摊总帧预算）；
    // 翻走 / 退后台回到省电档。展开到二级界面 / 主屏全屏接管期间那块屏用「原生分辨率 + 30fps」：整屏查看时画面要清晰、触控要跟手，但不为 60fps 额外耗电。
    // 省电策略：智能档强制关高性能并把交互预览降到约 15fps；极致档只有聚焦 / 主屏接管的那块保留低频交互预览，
    // 其余槽位退回静止档，且不再用原生分辨率。
    val powerLevel = VaporEffects.powerSaveLevel
    LaunchedEffect(sessions.map { it.id }, slotInteractive, mainUseId, expandedId, powerLevel) {
        val highPerf = runCatching { SettingsStore(context).load().virtualDisplayHighPerf }.getOrDefault(false)
        val powerSaving = powerLevel != PowerLevel.NORMAL
        val ultra = powerLevel == PowerLevel.ULTRA
        sessions.forEach {
            val focused = focusedSessionId == null || it.id == focusedSessionId
            val interactive = if (ultra) slotInteractive && it.id == focusedSessionId else slotInteractive && focused
            manager.setInteractive(
                it.id,
                interactive,
                highPerf && !powerSaving,
                nativeFullResolution = (it.id == mainUseId || it.id == expandedId) && !ultra,
                lowPower = powerSaving,
            )
        }
    }
    // 检测机制：本页可见时定时检测每块虚拟屏（后台服务是否存活、是否出画面、无障碍是否能看到窗口）。
    // 多块虚拟屏时降低检测频率，减少和实时预览抢 helper 的单线程请求队列。
    LaunchedEffect(sessions.map { it.id }, slotInteractive) {
        if (!slotInteractive) return@LaunchedEffect
        while (isActive) {
            val freshSessions = runCatching { manager.list() }.getOrDefault(emptyList())
            val next = buildMap {
                freshSessions.forEach { info ->
                    // 单块虚拟屏检测失败（超时/异常）不能带崩整个轮询循环，否则之后的掉线永远检测不到。
                    val h = runCatching { manager.health(info.id) }.getOrNull() ?: return@forEach
                    put(info.id, h)
                }
            }
            healthById = next
            delay(if (freshSessions.size > 1) 4_000L else 2_000L)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                VirtualDisplayManager.get(context).list().forEach { manager.setInteractive(it.id, false) }
            }
        }
    }

    var presenting by remember { mutableStateOf(false) }
    var recallingPackage by remember { mutableStateOf<String?>(null) }
    val progress = remember { Animatable(0f) }
    val slotRects = remember { mutableStateMapOf<String, Rect>() }
    var startRect by remember { mutableStateOf(Rect.Zero) }
    var layerOrigin by remember { mutableStateOf(Offset.Zero) }
    val scope = rememberCoroutineScope()
    var expandedSnapshot by remember { mutableStateOf<VirtualDisplayInfo?>(null) }
    val liveExpandedSession = expandedId?.let { id -> sessions.firstOrNull { it.id == id } }
    val expandedSession = liveExpandedSession
        ?: if (expandedId != null && expandedId == restartingId) expandedSnapshot else null
    LaunchedEffect(liveExpandedSession) {
        if (liveExpandedSession != null) expandedSnapshot = liveExpandedSession
    }
    val fullscreenOpen = expandedSession != null
    // 主屏全屏接管（移交主屏）：不搬任务，应用继续在这块虚拟屏上跑，本页整屏铺开它的实时画面并转发触控。
    val mainUseSession = mainUseId?.let { id -> sessions.firstOrNull { it.id == id } }
    val mainUseActive = mainUseSession != null
    val fullscreenAny = fullscreenOpen || mainUseActive
    LaunchedEffect(fullscreenAny, active) { onFullscreenChange(fullscreenAny && active) }
    // 主屏全屏接管淡入进度：驱动底层页面模糊与接管层透明度/缩放，避免硬切。
    val mainUseAnim = remember { Animatable(0f) }
    LaunchedEffect(mainUseActive) {
        mainUseAnim.animateTo(
            targetValue = if (mainUseActive) 1f else 0f,
            animationSpec = tween(durationMillis = if (mainUseActive) 300 else 200, easing = VirtualExpandEasing),
        )
    }
    // 进入二级界面只做预览，不自动接管；只有用户在二级界面点「接管」才暂停 Agent。
    // 退出二级界面（返回、翻走、会话被关闭/移交）时若仍在接管，自动交还并恢复 Agent。
    DisposableEffect(expandedId) {
        val id = expandedId
        onDispose {
            if (id != null) AgentRunControl.endTakeover()
        }
    }
    // 把展开进度回写给外层，和 WorkspaceScreen 一样由外层驱动顶栏渐隐 / 收起。
    // 主屏全屏接管时直接给满进度（顶栏完全收起），接管结束再按展开层实际进度回落。
    LaunchedEffect(progress, mainUseActive) {
        snapshotFlow { if (mainUseActive) 1f else progress.value }.collect { expandProgress?.floatValue = it }
    }
    // 会话被 Agent 关闭 / 移交主屏后，展开层直接收起（DisposableEffect 会顺带结束接管）。
    // 若是自动重启导致旧会话 id 消失、但同包应用已有新会话，则让展开层顺势跟到新会话，不突然掉回槽位列表。
    LaunchedEffect(sessions, expandedId, restartingId) {
        val currentId = expandedId
        if (currentId != null && currentId != restartingId && sessions.none { it.id == currentId }) {
            val prevPkg = expandedSnapshot?.packageName
            val replacement = if (!prevPkg.isNullOrBlank()) sessions.firstOrNull { it.packageName == prevPkg } else null
            if (replacement != null) {
                slotRects[replacement.id] = slotRects[currentId] ?: Rect.Zero
                expandedSnapshot = replacement
                expandedId = replacement.id
            } else {
                expandedId = null
                expandedSnapshot = null
                presenting = false
                progress.snapTo(0f)
            }
        }
    }
    // 主屏全屏接管：会话被关闭 / 重启后自动退出接管态。
    LaunchedEffect(mainUseId, sessions) {
        if (mainUseId != null && sessions.none { it.id == mainUseId }) manager.exitMainUse()
    }
    // 用户进入主屏全屏接管（presentToMain，仅用户界面触发，模型不可调用）时若停在别的页：把虚拟屏页滑进屏内，全屏画面才看得见。
    LaunchedEffect(mainUseId, active) {
        if (mainUseId != null && !active) onOpenVirtualPage()
    }
    // 全屏接管期间同样冻结 Agent（二级界面已经接管时无需重复处理）。
    // 只暂停这块虚拟屏所属会话的运行，其它会话的后台任务不受影响。
    LaunchedEffect(mainUseId, mainUseSession?.ownerConversationId, expandedId, active) {
        val id = mainUseId
        if (id != null && active && expandedId == null) {
            AgentRunControl.beginTakeover(id, mainUseSession?.ownerConversationId)
        }
    }
    // 翻回对话页 / 离开虚拟屏页时立即收起展开层并交还 Agent。
    // 槽位上的「接管」不经过展开层，之前没有清理入口：遗留的 takeover 会让下一轮（发送 / 重试 / 继续）
    // 在 RunPauseGate 永远等放行，看上去就是消息卡住不动。所以离开本页一律 endTakeover。
    LaunchedEffect(active) {
        if (!active) {
            if (expandedId != null) {
                expandedId = null
                presenting = false
                progress.snapTo(0f)
            }
            AgentRunControl.endTakeover()
        }
    }
    // 页面整体被销毁（退出主界面等）时同样不能把接管状态带出去。
    DisposableEffect(Unit) {
        onDispose { AgentRunControl.endTakeover() }
    }

    val density = LocalDensity.current

    // 槽位卡片内画面再留 2dp 内边距并按虚拟屏比例居中适配：把槽位卡片矩形换算成画面本身的矩形，
    // 展开起点 / 收起终点与槽位画面严丝合缝，首尾帧不出现尺寸跳变。
    fun slotCanvasRect(card: Rect, target: VirtualDisplayInfo): Rect {
        val inset = with(density) { 2.dp.toPx() }
        val innerW = (card.width - inset * 2f).coerceAtLeast(1f)
        val innerH = (card.height - inset * 2f).coerceAtLeast(1f)
        val aspect = (target.width.toFloat() / target.height.coerceAtLeast(1).toFloat()).coerceIn(0.25f, 4f)
        val w = minOf(innerW, innerH * aspect)
        val h = w / aspect
        val left = card.left + inset + (innerW - w) / 2f
        val top = card.top + inset + (innerH - h) / 2f
        return Rect(left, top, left + w, top + h)
    }

    fun closeExpanded() {
        if (expandedId == null) return
        scope.launch {
            progress.animateTo(0f, tween(durationMillis = VIRTUAL_EXPAND_CLOSE_MS, easing = VirtualExpandEasing))
            expandedId = null
            progress.snapTo(0f)
        }
    }

    fun openExpanded(session: VirtualDisplayInfo) {
        if (expandedId != null) return
        val rect = slotRects[session.id] ?: return
        startRect = slotCanvasRect(rect, session)
        expandedId = session.id
        scope.launch {
            progress.snapTo(0f)
            withFrameNanos { }
            progress.animateTo(1f, tween(durationMillis = VIRTUAL_EXPAND_OPEN_MS, easing = VirtualExpandEasing))
        }
    }

    // 进入虚拟屏接管：先暂停 Agent 允许操作，再从槽位位置放大展开到接管界面。
    // 只在用户明确点「接管」按钮时调用；点槽位本身只进入只读预览（openExpanded），不会自动接管。
    // 背景半透明 + 底层实时模糊，只保留输入 / 追加 / 退出接管 / 交回四个操作。
    fun enterTakeover(session: VirtualDisplayInfo) {
        if (expandedId == session.id) {
            AgentRunControl.beginTakeover(session.id, session.ownerConversationId)
            return
        }
        AgentRunControl.beginTakeover(session.id, session.ownerConversationId)
        openExpanded(session)
    }

    // 移交主屏：把应用从虚拟屏里交出去，放到真实主屏前台。
    // 不再进软件内的全屏接管层：优先整体迁移任务到主屏，迁移不可用则释放虚拟屏后重新拉起；
    // 成功后本页槽位消失、留下「已移交主屏」卡片（可随时「收回虚拟屏」），应用在主屏前台交给用户直接用。
    fun presentToMain(session: VirtualDisplayInfo) {
        if (presenting) return
        presenting = true
        scope.launch {
            // 移交期间冻结 Agent（接管暂停），避免搬移过程中 Agent 继续操作旧虚拟屏；
            // 成功后保持暂停——应用已交还用户在真实主屏上使用，虚拟屏已不存在，等用户回到对话页再恢复。
            val alreadyTakeover = AgentRunControl.state.value.takeover
            AgentRunControl.beginTakeover(session.id, session.ownerConversationId)
            runCatching { manager.handOverToMain(session.id) }
                .onSuccess { message ->
                    presenting = false
                    Toast.makeText(context, VaporI18n.localize(message), Toast.LENGTH_SHORT).show()
                }
                .onFailure { t ->
                    // 移交失败：恢复到移交前的接管/运行状态，虚拟屏仍保留可重试。
                    if (!alreadyTakeover) AgentRunControl.endTakeover()
                    presenting = false
                    Toast.makeText(context, VaporI18n.localize("移交失败：${t.message ?: "未知错误"}"), Toast.LENGTH_SHORT).show()
                }
        }
    }

    // 退出主屏全屏接管：二级界面展开着就退回二级界面（接管状态保留，可继续「交还」或「收起」）；
    // 从虚拟屏页直接进的接管则回到虚拟屏页并交还 Agent。应用始终留在原虚拟屏上，没有重启。
    fun exitMainUse() {
        val keepExpanded = expandedId != null
        manager.exitMainUse()
        if (!keepExpanded) AgentRunControl.endTakeover()
    }

    // 返回会话：收起二级界面 / 主屏接管层并交还 Agent，再由外层把虚拟屏页滑回对话页。
    fun returnToConversation() {
        if (expandedId != null) {
            expandedId = null
            expandedSnapshot = null
            presenting = false
            scope.launch { progress.snapTo(0f) }
        }
        if (mainUseId != null) manager.exitMainUse()
        AgentRunControl.endTakeover()
        onReturnToConversation()
    }

    // 重启虚拟屏：关闭旧会话并用同一应用重新建屏（虚拟屏读屏走 helper 内的 UiAutomation，不依赖/不重启 Vapor 无障碍服务）。
    fun restartSession(session: VirtualDisplayInfo) {
        if (restartingId != null || presenting) return
        val wasExpanded = expandedId == session.id
        val wasTakeover = runState.takeover &&
            (runState.takeoverId == null || runState.takeoverId == session.id)
        if (wasExpanded) expandedSnapshot = session
        restartingId = session.id
        scope.launch {
            var fresh: VirtualDisplayInfo? = null
            var failure: Throwable? = null
            try {
                val restarted = manager.restart(session.id)
                fresh = restarted.toInfo()
            } catch (t: Throwable) {
                failure = t
            }
            val f = fresh
            if (f != null) {
                if (wasExpanded) {
                    expandedSnapshot = f
                    slotRects[f.id] = slotRects[session.id] ?: Rect.Zero
                    expandedId = f.id
                    if (wasTakeover) {
                        // 等旧的 expandedId 副作用完成（会结束旧接管），再把接管状态挂到新会话 id 上。
                        delay(80L)
                        AgentRunControl.beginTakeover(f.id, f.ownerConversationId)
                    }
                }
                Toast.makeText(context, VaporI18n.localize("虚拟屏已重启"), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, VaporI18n.localize("重启失败：${failure?.message ?: "未知错误"}"), Toast.LENGTH_SHORT).show()
            }
            // 立即刷新检测结果，不等下一次 2 秒轮询。
            runCatching {
                val list = manager.list()
                healthById = list.mapNotNull { info -> manager.health(info.id)?.let { info.id to it } }.toMap()
            }
            restartingId = null
        }
    }

    // 系统返回键：接管/操作虚拟屏时先转发给虚拟屏里的应用（相当于应用内返回）；
// 只在「仅预览」或已无接管时退出二级界面。补充输入栏打开时由 VirtualScreenStage 的 BackHandler 优先收起。
// 主屏全屏接管期间返回键交给 MainUseScreen 自己的 BackHandler。
    BackHandler(enabled = fullscreenOpen && !mainUseActive) {
        val session = expandedSession
        if (runState.takeover && session != null) {
            scope.launch {
                runCatching { manager.key(session.id, android.view.KeyEvent.KEYCODE_BACK, byUser = true) }
            }
        } else {
            closeExpanded()
        }
    }

    val statusTopDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    val navBottomDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { layerOrigin = it.positionInRoot() },
    ) {
        // 整页：左侧虚拟屏预览（左对齐、垂直居中）+ 右侧一列操作按钮；顶部像工作台一样让出状态栏 + 会话标题栏（顶栏常驻不消失），页底直接露出壁纸。
        // 二级界面展开时整页槽位随进度隐去（露出最底层的页面背景：跟随外观设置的壁纸 / 纯色底，再叠压暗）；
        // 主屏接管期间对底层页面做真实模糊（毛玻璃背景），接管层本身只铺半透明压暗。
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 1f - progress.value.coerceIn(0f, 1f) }
                .glassBackdrop(progress = { maxOf(progress.value, mainUseAnim.value) })
                .padding(
                    start = 20.dp,
                    end = 20.dp,
                    top = statusTopDp + VaporSize.BarHeight + 12.dp,
                    bottom = navBottomDp + 14.dp,
                ),
        ) {
            // 顶部状态提示（例如：检测到应用被切到主屏前台、虚拟屏已自动释放）——可直接收回虚拟屏；
            val n = notice
            if (n != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .background(VaporColors.Warning.copy(alpha = 0.14f), VaporCorners.Soft)
                        .border(1.dp, VaporColors.Warning.copy(alpha = 0.55f), VaporCorners.Soft)
                        .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val pkg = n.packageName
                        if (!pkg.isNullOrBlank()) {
                            AppIcon(
                                packageName = pkg,
                                size = 20.dp,
                            )
                        }
                        VaporText(
                            text = n.message,
                            style = VaporType.Caption.copy(fontSize = 12.sp),
                            color = VaporColors.OnSurface,
                            maxLines = 3,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (!pkg.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .background(VaporColors.Primary, VaporCorners.Soft)
                                    .clickable(enabled = recallingPackage == null) {
                                        if (recallingPackage == null) {
                                            recallingPackage = pkg
                                            scope.launch {
                                                runCatching { manager.recallToDisplay(pkg) }
                                                    .onSuccess { manager.dismissNotice(n.id) }
                                                    .onFailure { t ->
                                                        Toast.makeText(
                                                            context,
                                                            VaporI18n.localize("收回失败：${t.message ?: "未知错误"}"),
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    }
                                                recallingPackage = null
                                            }
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 7.dp)
                                    .width(76.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                VaporText(
                                    text = if (recallingPackage == pkg) "收回中…" else "收回虚拟屏",
                                    style = VaporType.Caption.copy(fontSize = 11.sp),
                                    color = VaporColors.OnPrimary,
                                    maxLines = 1,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clickable { manager.dismissNotice(n.id) }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            VaporText(
                                text = "关闭",
                                style = VaporType.Caption.copy(fontSize = 11.sp),
                                color = VaporColors.TextTertiary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            VirtualScreenBoard(
                sessions = sessions,
                presented = presented,
                recallingPackage = recallingPackage,
                runState = runState,
                presenting = presenting,
                healthById = healthById,
                restartingId = restartingId,
                currentConversationId = currentConversationId,
                onOpenConversation = onOpenConversation,
                onSlotBounds = { id, rect -> slotRects[id] = rect },
                onExpand = { session -> openExpanded(session) },
                // 底部「接管」按钮是用户明确的接管动作：进入接管并展开二级界面。
                onTakeover = { session -> enterTakeover(session) },
                onResume = { AgentRunControl.resume() },
                onPresent = { session -> presentToMain(session) },
                onRestart = { session -> restartSession(session) },
                onRecallPresented = { item ->
                    if (recallingPackage == null) {
                        recallingPackage = item.packageName
                        scope.launch {
                            runCatching { manager.recallToDisplay(item.packageName) }
                                .onFailure { t ->
                                    Toast.makeText(
                                        context,
                                        VaporI18n.localize("收回失败：${t.message ?: "未知错误"}"),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            recallingPackage = null
                        }
                    }
                },
                live = slotInteractive,
                focusedSessionId = focusedSessionId,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }

        val session = expandedSession
        if (session != null) {
            // 整屏压暗：槽位小窗已经随进度隐去，这里在露出的页面背景上再按进度叠一层压暗（比普通页面更黑一点）。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(1f)
                    .drawBehind {
                        val p = progress.value.coerceIn(0f, 1f)
                        drawRect(Color.Black.copy(alpha = VirtualStageBackdropDim * p))
                    },
            )
            val statusPx = WindowInsets.statusBars.getTop(density)
            // 放大层：像最大化窗口一样按真实宽高逐帧重排内容（与工作台展开动画同款）。
            // 背景保持透明，露出下面整屏的页面背景 + 压暗（槽位小窗已被整片盖住）。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(2f)
                    .layout { measurable, constraints ->
                        val rootW = constraints.maxWidth
                        val rootH = constraints.maxHeight
                        val p = progress.value.coerceIn(0f, 1f)
                        val left = lerp(startRect.left - layerOrigin.x, 0f, p)
                        val top = lerp(startRect.top - layerOrigin.y, 0f, p)
                        val width = lerp(startRect.width, rootW.toFloat(), p).roundToInt().coerceAtLeast(1)
                        val height = lerp(startRect.height, rootH.toFloat(), p).roundToInt().coerceAtLeast(1)
                        val inset = (statusPx * p).roundToInt()
                        val placeable = measurable.measure(
                            Constraints.fixed(width, (height - inset).coerceAtLeast(1)),
                        )
                        layout(rootW, rootH) {
                            placeable.place(left.roundToInt(), top.roundToInt() + inset)
                        }
                    },
            ) {
                VirtualScreenStage(
                    session = session,
                    runState = runState,
                    presenting = presenting,
                    restarting = restartingId == session.id,
                    health = healthById[session.id],
                    onBack = { closeExpanded() },
                    onTakeover = { AgentRunControl.beginTakeover(session.id, session.ownerConversationId) },
                    onRestart = { restartSession(session) },
                    live = slotInteractive,
                    onReturnToConversation = { returnToConversation() },
                    // 展开进度传入接管界面：周围控件随进度渐显 / 隐藏，虚拟屏从槽位矩形无缝放大 / 缩回。
                    expandProgress = { progress.value },
                )
            }
        }

        // 主屏全屏接管层：盖在整页最上面（含二级界面），整屏显示虚拟屏实时画面并转发触控。
        val useSession = mainUseSession
        if (useSession != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(3f),
            ) {
                MainUseScreen(
                    session = useSession,
                    onExit = { exitMainUse() },
                    live = slotInteractive,
                    onReturnToConversation = { returnToConversation() },
                )
            }
        }
    }
}
