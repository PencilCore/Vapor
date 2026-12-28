// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import studio.unl.vapor.i18n.VaporI18n
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AdsClick
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.pointerInput
import studio.unl.vapor.BrowserSettings
import studio.unl.vapor.BrowserSettingsSheet
import studio.unl.vapor.TerminalSettings
import studio.unl.vapor.TerminalSettingsSheet
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.workspace.linux.LinuxInstallStage
import studio.unl.vapor.workspace.linux.LinuxSandboxPhase
import studio.unl.vapor.workspace.linux.LinuxSandboxSpec
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporMono
import studio.unl.vapor.ui.theme.VaporSans
import studio.unl.vapor.work.streamSheen
import studio.unl.vapor.ui.theme.VaporCorners

// 工作台两块预览按可用高度 flex 均分（各 weight 1），不套卡片框，外框统一取全局小档圆角（VaporCorners.Soft，8dp）；
// 浅色模式下沿卡片外沿补一圈 1dp 淡边框（WorkspaceFrameBorder）定界，深色模式保持无边框。
private val BrowserTabStripHeight = 44.dp
private val TerminalTabStripHeight = 44.dp
private val BrowserBottomBarHeight = 54.dp
private val AiBannerGreen: Color get() = VaporColors.Success

// 浏览器 / 终端共用的工具栏配色：深色沿用深灰，浅色用白色页面 + 浅灰工具栏，层级自然清晰。
private val BrowserPageBg: Color
    get() = VaporColors.WorkspacePageBackground
private val BrowserChrome: Color
    get() = VaporColors.WorkspaceChrome
private val BrowserTabActive: Color
    get() = VaporColors.WorkspaceTabActive
private val BrowserPillBg: Color
    get() = VaporColors.WorkspacePillSurface
private val BrowserPillBorder: Color
    get() = VaporColors.BorderStrong
private val BrowserChipBg: Color
    get() = VaporColors.WorkspaceChip

private val TerminalTextStyle = TextStyle(
    fontFamily = VaporMono,
    fontSize = 11.5.sp,
    lineHeight = 17.sp,
)

private enum class WorkspacePanel { Browser, Terminal }

private val ExpandEasing = VaporMotion.Expand
private const val EXPAND_OPEN_MS = 340
private const val EXPAND_CLOSE_MS = 260
private const val FOCUS_SCRIM_ALPHA = 0.5f

/**
 * 工作台页：与聊天页同处一个会话标题之下，向右滑回聊天、向左滑进来。
 * 两块实时预览从上到下 —— 浏览器、终端，不套卡片框：预览里直接就是浏览器（标签条 + 地址栏 + 网页）和终端（标签条 + 回显 + 输入行）。
 * 点按任意预览从它的位置放大展开为全屏实时视图，返回时沿原路缩回。全屏时同一时刻只承载一个面板，WebView 实例在预览与全屏之间转移。
 */
@Composable
fun WorkspaceScreen(
    sessions: WorkspaceSessions,
    modifier: Modifier = Modifier,
    onFullscreenChange: (Boolean) -> Unit = {},
    expandProgress: MutableFloatState? = null,
    onSendElementToModel: (String) -> Unit = {},
    /** 智能体整轮运行中：冻结浏览器逻辑视口尺寸，窗口尺寸变化只做视觉缩放，不触发页面重排。 */
    agentActive: Boolean = false,
    /** 聊天模式：工作台只保留浏览器面板（整页都是浏览器），不显示终端。 */
    browserOnly: Boolean = false,
    /** Linux 沙盒未就绪时占位页的「前往设置」：跳到 设置 → Linux 工具环境。 */
    onOpenLinuxSettings: () -> Unit = {},
    /** 浏览器设置（UA / 默认大小）：全屏浏览器右下角「浏览器设置」与 设置 → 能力与性能 → 网络能力（浏览器） 共用同一份。 */
    browserSettings: BrowserSettings = BrowserSettings(),
    onBrowserSettingsChange: (BrowserSettings) -> Unit = {},
    /** 终端设置（字号 / 行高）：全屏终端键盘条右下角设置与 设置 → 能力与性能 → 终端 共用同一份。 */
    terminalSettings: TerminalSettings = TerminalSettings(),
    onTerminalSettingsChange: (TerminalSettings) -> Unit = {},
    /** 打开 Linux 沙盒文件管理页：由应用根层统一承载（背景复用根壁纸、退出与转场归页面栈管）。 */
    onOpenLinuxFiles: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // 冻结的逻辑视口尺寸（WebView 实际像素尺寸）；为零表示跟随窗口实时重排。
    var frozenWebSize by remember { mutableStateOf(IntSize.Zero) }
    // 当前输入法占用的高度：targetSdk 37 强制边到边，键盘弹起不会改变窗口尺寸，而是通过 imePadding 压矮内容区。
    // 图层高度 + 输入法高度 ≈ 无键盘时的整页可用高度，两者同帧更新，求和不受键盘动画影响。
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val statusTopPx = WindowInsets.statusBars.getTop(density)
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)

    // rendered：当前正在放大 / 收起的面板。
    var rendered by remember { mutableStateOf<WorkspacePanel?>(null) }
    /** 单条进度同时驱动「遮罩压暗 / 其它面板与标题渐隐」与「面板按窗口方式放大」，两步并行。 */
    val progress = remember { Animatable(0f) }
    val cardRects = remember { mutableStateMapOf<WorkspacePanel, Rect>() }
    var startRect by remember { mutableStateOf(Rect.Zero) }
    var layerOrigin by remember { mutableStateOf(Offset.Zero) }
    val layerSize = remember { mutableStateOf(IntSize.Zero) }
    // 浏览器 WebView 不搬容器：工作台只保留一个常驻宿主，按小窗/全屏内容区的位置逐帧重排，
    // 展开收起时只改大小位置，不 detach/attach，所以从预览放大到全屏不会闪。
    var previewWebRect by remember { mutableStateOf(Rect.Zero) }
    var fullWebRect by remember { mutableStateOf(Rect.Zero) }
    var browserPicking by remember { mutableStateOf(false) }
    LaunchedEffect(rendered) { if (rendered != WorkspacePanel.Browser) browserPicking = false }

    val fullscreenOpen = rendered != null
    LaunchedEffect(fullscreenOpen) { onFullscreenChange(fullscreenOpen) }
    // 智能体开始运行时，固定这一轮的标准手机逻辑视口（宽 360dp，高按无键盘时的工作台可用高度推算）。
    // 以前直接抓 WebView 的实时尺寸：用户在输入法弹起时发送消息，抓到的就是键盘压矮后的小窗尺寸（320×155），
    // 而且整轮都被锁在这个畸形视口里。现在逻辑视口与窗口 / 输入法 / 预览面板大小无关，外层只做等比缩放。
    LaunchedEffect(agentActive) {
        frozenWebSize = if (agentActive) {
            logicalAgentViewport(
                density = density,
                fullContainerHeightPx = layerSize.value.height + imeBottomPx,
                statusTopPx = statusTopPx,
                navBottomPx = navBottomPx,
            )
        } else {
            IntSize.Zero
        }
    }
    LaunchedEffect(progress) {
        snapshotFlow { progress.value }.collect { expandProgress?.floatValue = it }
    }

    fun closePanel() {
        if (rendered == null) return
        scope.launch {
            progress.animateTo(0f, tween(durationMillis = EXPAND_CLOSE_MS, easing = ExpandEasing))
            rendered = null
            progress.snapTo(0f)
            // 全屏宿主已卸载：让工作台小窗的 WebView 宿主把 WebView 重新挂回来，避免退出后黑屏。
            sessions.browser.requestHostRebind()
        }
    }

    BackHandler(enabled = fullscreenOpen) { closePanel() }

    fun openPanel(panel: WorkspacePanel) {
        if (rendered != null) return
        val rect = cardRects[panel] ?: return
        startRect = rect
        // 刚展开的第一帧全屏内容还没回报尺寸：先沿用预览区的位置，避免宿主跳到 0 尺寸闪一下。
        if (panel == WorkspacePanel.Browser) fullWebRect = previewWebRect
        rendered = panel
        scope.launch {
            progress.snapTo(0f)
            withFrameNanos { }
            progress.animateTo(1f, tween(durationMillis = EXPAND_OPEN_MS, easing = ExpandEasing))
        }
    }

    val statusTopDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    val navBottomDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }

    // 不铺页面背景：底图（壁纸 + 页面底色）由外层聊天页/模糊层统一提供，这里保持透明。
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned {
                layerOrigin = it.positionInRoot()
                layerSize.value = it.size
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = VaporSize.ChatPadding,
                    end = VaporSize.ChatPadding,
                    // 与聊天正文一致：顶部让出状态栏 + 会话标题栏，内容从标题栏下沿滚过。
                    top = statusTopDp + VaporSize.BarHeight + 12.dp,
                    bottom = navBottomDp + VaporSize.PageBottomPadding,
                ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 面板按剩余高度 flex 均分，铺满整页。没被点的面板随动画进度渐隐；聊天模式只显示浏览器一块。
            LivePreview(
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer {
                        alpha = if (rendered == null || rendered == WorkspacePanel.Browser) 1f else (1f - progress.value).coerceIn(0f, 1f)
                    },
                onBounds = { cardRects[WorkspacePanel.Browser] = it },
                onOpen = { openPanel(WorkspacePanel.Browser) },
            ) {
                BrowserLiveContent(
                    session = sessions.browser,
                    fullscreen = false,
                    onWebBounds = { previewWebRect = it },
                )
            }

            if (!browserOnly) {
                LivePreview(
                    modifier = Modifier
                        .weight(1f)
                        .graphicsLayer {
                            alpha = if (rendered == null || rendered == WorkspacePanel.Terminal) 1f else (1f - progress.value).coerceIn(0f, 1f)
                        },
                    onBounds = { cardRects[WorkspacePanel.Terminal] = it },
                    onOpen = { openPanel(WorkspacePanel.Terminal) },
                ) {
                    TerminalLiveContent(
                        sessions = sessions,
                        fullscreen = false,
                        onOpenLinuxSettings = onOpenLinuxSettings,
                        terminalSettings = terminalSettings,
                        onTerminalSettingsChange = onTerminalSettingsChange,
                    )
                }
            }
        }

        val panel = rendered
        if (panel != null) {
            // 遮罩：同步压暗其它区域。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(1f)
                    .drawBehind {
                        val p = progress.value.coerceIn(0f, 1f)
                        drawRect(Color.Black.copy(alpha = FOCUS_SCRIM_ALPHA * p))
                    },
            )
            // 放大层：像 Windows 最大化窗口一样，按真实宽高逐帧重排内容（保持比例不拉伸、不跳布局）。
            // 只做一层 layout：外框背景 + 内容（让出状态栏）在同一次测量里完成，减少每帧布局开销。
            val statusPx = WindowInsets.statusBars.getTop(density)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(2f)
                    .drawBehind {
                        val p = progress.value.coerceIn(0f, 1f)
                        val left = lerp(startRect.left - layerOrigin.x, 0f, p)
                        val top = lerp(startRect.top - layerOrigin.y, 0f, p)
                        val width = lerp(startRect.width, size.width, p)
                        val height = lerp(startRect.height, size.height, p)
                        // Corner shrinks from the 12dp VaporUI preview radius to full-screen square as expandProgress rises.
                        val radius = VaporCorners.SoftRadius.toPx() * (1f - p)
                        drawRoundRect(
                            color = BrowserPageBg,
                            topLeft = Offset(left, top),
                            size = Size(width, height),
                            cornerRadius = CornerRadius(radius, radius),
                        )
                    }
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
                // Content is clipped to the animated 12dp → 0dp preview corner so no square edge peeks out during expansion.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = progress.value.coerceIn(0f, 1f)
                            shape = RoundedCornerShape(VaporCorners.SoftRadius * (1f - p))
                            clip = true
                        },
                ) {
                    FullscreenPanelBody(
                        panel = panel,
                        sessions = sessions,
                        onBack = { closePanel() },
                        expandProgress = { progress.value },
                        picking = browserPicking,
                        onTogglePick = { browserPicking = !browserPicking },
                        onOpenLinuxSettings = onOpenLinuxSettings,
                        onOpenLinuxFiles = onOpenLinuxFiles,
                        onWebBounds = { fullWebRect = it },
                        browserSettings = browserSettings,
                        onBrowserSettingsChange = onBrowserSettingsChange,
                        terminalSettings = terminalSettings,
                        onTerminalSettingsChange = onTerminalSettingsChange,
                    )
                }
            }
        }

        // 常驻的浏览器 WebView 宿主：小窗与全屏共用同一个容器，只跟着内容区矩形重排，不迁移父容器，因此放大/收起都不闪。
        val browserExpanded = rendered == WorkspacePanel.Browser
        if (previewWebRect.width > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (browserExpanded) 2.5f else 0.5f)
                    .graphicsLayer {
                        alpha = if (rendered == WorkspacePanel.Terminal) {
                            (1f - progress.value).coerceIn(0f, 1f)
                        } else {
                            1f
                        }
                    }
                    .positionAtRect(
                        rect = { if (rendered == WorkspacePanel.Browser) fullWebRect else previewWebRect },
                        origin = { layerOrigin },
                    )
                    // Preview clips to 12dp, then expands to square in sync with the preview card's outer radius.
                    .graphicsLayer {
                        val p = if (rendered == WorkspacePanel.Browser) progress.value.coerceIn(0f, 1f) else 0f
                        shape = RoundedCornerShape(VaporCorners.SoftRadius * (1f - p))
                        clip = true
                    },
            ) {
                // 冻结期间真实网页的 WebView 始终保持运行开始时的逻辑尺寸，外面按当前矩形等比缩放居中，
                // 所以用户改窗口 / 展开全屏只改变视觉大小，不触发页面重排、旧坐标不失效（起始页例外，见下）。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(BrowserPageBg),
                    contentAlignment = Alignment.Center,
                ) {
                    val frozen = frozenWebSize
                    // 起始页是一块纯 CSS 的背景板（没有交互与观察坐标），不参与冻结视口的等比缩放：
                    // 直接跟随当前浏览器框重排，瓦片按原生尺寸平铺，始终铺满且不会被拉变形。
                    val activeOnStartPage = sessions.browser.activeTab?.startPage == true
                    val frozenViewport = frozen.width > 0 && frozen.height > 0 && !activeOnStartPage
                    val innerModifier = if (frozenViewport) {
                        Modifier
                            .fixedPxSize { frozenWebSize }
                            .graphicsLayer {
                                val tr = if (rendered == WorkspacePanel.Browser) fullWebRect else previewWebRect
                                if (tr.width > 0f && tr.height > 0f) {
                                    val s = minOf(tr.width / frozen.width, tr.height / frozen.height)
                                    scaleX = s
                                    scaleY = s
                                }
                            }
                    } else {
                        Modifier.fillMaxSize()
                    }
                    Box(modifier = innerModifier) {
                        BrowserWebHost(
                            session = sessions.browser,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        // 小窗预览时 WebView 宿主在预览层之上，补一层点击捕获，点网页区域同样进入全屏。
        if (rendered == null && previewWebRect.width > 0f) {
            val clickSource = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(0.8f)
                    .positionAtRect({ previewWebRect }, { layerOrigin })
                    .clickable(
                        interactionSource = clickSource,
                        indication = null,
                        onClick = { openPanel(WorkspacePanel.Browser) },
                    ),
            )
        }

        // 浅色模式淡描边：浏览器 / 终端两块预览都是白底，叠在浅色画布上边界不明显，沿卡片外沿补一圈 1dp 淡边框定界
        // （深色模式 token 为透明，不描边）。必须画在常驻 WebView 宿主（0.5）与点击捕获层（0.8）之上，否则浏览器网页区
        // 会盖住卡片边缘；展开时被放大的那块由全屏层（2.0）接管不再描边，另一块随预览按同一进度渐隐。
        if (VaporColors.isLight) {
            WorkspacePanel.entries.forEach { panel ->
                if (panel == WorkspacePanel.Terminal && browserOnly) return@forEach
                if (cardRects[panel] == null) return@forEach
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(0.9f)
                        .positionAtRect(rect = { cardRects[panel] ?: Rect.Zero }, origin = { layerOrigin }),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = if (rendered == null || rendered == panel) {
                                    1f
                                } else {
                                    (1f - progress.value).coerceIn(0f, 1f)
                                }
                            }
                            .border(1.dp, VaporColors.WorkspaceFrameBorder, VaporCorners.Soft),
                    )
                }
            }
        }

        // 点选页面元素：覆盖在常驻 WebView 之上（层级高于 WebView 宿主），点哪拾取哪。
        if (browserExpanded && browserPicking) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(2.8f)
                    .positionAtRect({ fullWebRect }, { layerOrigin }),
            ) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(VaporColors.StateOverlayHover)
                        .pointerInput(sessions.browser, sessions.browser.activeTabId) {
                            detectTapGestures { offset ->
                                browserPicking = false
                                // 覆盖层按全屏网页区矩形测量，而 WebView 在冻结期间按逻辑视口测量并等比缩放，
                                // 所以这里换算成 0..1 归一化坐标再交给页面脚本，避免两套尺寸错位。
                                val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                scope.launch {
                                    val text = sessions.browser.pickElementAtNormalized(nx, ny)
                                    if (!text.isNullOrBlank()) onSendElementToModel(text)
                                }
                            }
                        },
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.GlassSurfaceStrong)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporIcon(
                        imageVector = Icons.Outlined.AdsClick,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = VaporColors.OnSurface,
                    )
                    VaporText(
                        text = "点选页面元素发送给模型",
                        style = VaporType.Caption.copy(fontSize = 12.sp),
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 智能体整轮运行期间使用的固定逻辑视口（WebView 像素尺寸）：宽 360dp（常见手机 CSS 宽度），
 * 高按「无键盘时的工作台整页可用高度」扣掉状态栏 / 导航栏 / 标题与全屏浏览器工具条后推算，并限制在 480–780dp。
 * 与输入法、预览面板和窗口尺寸都无关，外层 [fixedPxSize] + 等比缩放负责呈现，网页整轮不会重排。
 */
private fun logicalAgentViewport(
    density: Density,
    fullContainerHeightPx: Int,
    statusTopPx: Int,
    navBottomPx: Int,
): IntSize = with(density) {
    val width = 360.dp.roundToPx()
    val minHeight = 480.dp.roundToPx()
    val maxHeight = 780.dp.roundToPx()
    val usable = fullContainerHeightPx - statusTopPx - navBottomPx
    val height = if (usable > 0) {
        // 150dp ≈ 标题栏 + 间距 + 全屏浏览器上下工具条，让逻辑视口贴近真实全屏网页区大小。
        (usable - 150.dp.roundToPx()).coerceIn(minHeight, maxHeight)
    } else {
        640.dp.roundToPx()
    }
    IntSize(width, height)
}

/** 按指定像素尺寸测量子内容（不跟随父约束），用于冻结逻辑视口。 */
private fun Modifier.fixedPxSize(size: () -> IntSize): Modifier = layout { measurable, _ ->
    val s = size()
    val w = s.width.coerceAtLeast(1)
    val h = s.height.coerceAtLeast(1)
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(w, h) {
        placeable.place(0, 0)
    }
}

/** 把整块覆盖层按给定的根坐标矩形摆放，子内容以该矩形尺寸测量；只改位置和尺寸，不重建内容。 */
private fun Modifier.positionAtRect(rect: () -> Rect, origin: () -> Offset): Modifier = layout { measurable, constraints ->
    val rootW = constraints.maxWidth
    val rootH = constraints.maxHeight
    val r = rect()
    if (r.width <= 0f || r.height <= 0f) {
        layout(rootW, rootH) {}
    } else {
        val o = origin()
        val left = (r.left - o.x).roundToInt()
        val top = (r.top - o.y).roundToInt()
        val width = r.width.roundToInt().coerceAtLeast(1)
        val height = r.height.roundToInt().coerceAtLeast(1)
        val placeable = measurable.measure(Constraints.fixed(width, height))
        layout(rootW, rootH) {
            placeable.place(left, top)
        }
    }
}

private fun panelTitle(panel: WorkspacePanel): String = when (panel) {
    WorkspacePanel.Browser -> "浏览器"
    WorkspacePanel.Terminal -> "终端"
}

private fun panelSubtitle(panel: WorkspacePanel, sessions: WorkspaceSessions): String = when (panel) {
    WorkspacePanel.Browser -> sessions.browser.statusLine()
    WorkspacePanel.Terminal -> sessions.terminalSummary()
}

/**
 * 工作台列表里的实时预览：不套卡片外框、不要标题栏，外框统一取全局小档圆角（VaporCorners.Soft，8dp），
 * 与页面内卡片同一套圆角语言；整块区域直接就是浏览器 / 终端本体（标签条、画面、底栏一应俱全），
 * 高度由调用方 flex 分配；点按任意位置 → 从这块区域放大成全屏。
 * 浅色模式下的 1dp 淡边框由 [WorkspaceScreen] 顶层统一描在最上层（盖住常驻的浏览器 WebView 宿主），不在这里画。
 */
@Composable
private fun LivePreview(
    modifier: Modifier = Modifier,
    onBounds: (Rect) -> Unit,
    onOpen: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { onBounds(it.boundsInRoot()) }
            .clip(VaporCorners.Soft)
            .background(BrowserPageBg),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            content()
        }
        // 预览只做展示：点按任意位置进入全屏，触摸不落到内部 WebView / 输入框上。
        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onOpen,
                ),
        )
    }
}

/** 全屏面板：不再单独占一条标题栏，返回按钮并入浏览器 / 终端自己的顶栏；状态栏让位随放大进度从 0 平滑长到实际高度。 */
@Composable
private fun FullscreenPanelBody(
    panel: WorkspacePanel,
    sessions: WorkspaceSessions,
    onBack: () -> Unit,
    expandProgress: () -> Float = { 1f },
    picking: Boolean = false,
    onTogglePick: () -> Unit = {},
    onOpenLinuxSettings: () -> Unit = {},
    onOpenLinuxFiles: () -> Unit = {},
    onWebBounds: (Rect) -> Unit = {},
    browserSettings: BrowserSettings = BrowserSettings(),
    onBrowserSettingsChange: (BrowserSettings) -> Unit = {},
    terminalSettings: TerminalSettings = TerminalSettings(),
    onTerminalSettingsChange: (TerminalSettings) -> Unit = {},
) {
    when (panel) {
        WorkspacePanel.Browser -> BrowserLiveContent(
            session = sessions.browser,
            fullscreen = true,
            onBack = onBack,
            expandProgress = expandProgress,
            picking = picking,
            onTogglePick = onTogglePick,
            onWebBounds = onWebBounds,
            browserSettings = browserSettings,
            onBrowserSettingsChange = onBrowserSettingsChange,
            modifier = Modifier.fillMaxSize(),
        )
        WorkspacePanel.Terminal -> TerminalLiveContent(
            sessions = sessions,
            fullscreen = true,
            onBack = onBack,
            expandProgress = expandProgress,
            onOpenLinuxSettings = onOpenLinuxSettings,
            onOpenLinuxFiles = onOpenLinuxFiles,
            terminalSettings = terminalSettings,
            onTerminalSettingsChange = onTerminalSettingsChange,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun LiveIndicator() {
    val transition = rememberInfiniteTransition(label = "livePulse")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "livePulseAlpha",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .graphicsLayer { alpha = pulse }
                .background(VaporColors.Success),
        )
        VaporText(text = "实时", style = VaporType.Overline, color = VaporColors.Success, maxLines = 1)
    }
}

// ───────────────────────────── 浏览器内容 ─────────────────────────────

/**
 * 浏览器（多标签风格）：顶部标签条（多标签 + 新建）→ 进度线 → 智能体状态条 → 实时网页 → 底部工具栏
 * （后退 / 前进 + 地址栏 + 刷新 / 停止 + 菜单）。
 */
@Composable
private fun BrowserLiveContent(
    session: BrowserSession,
    fullscreen: Boolean = false,
    onBack: (() -> Unit)? = null,
    expandProgress: (() -> Float)? = null,
    picking: Boolean = false,
    onTogglePick: () -> Unit = {},
    onWebBounds: ((Rect) -> Unit)? = null,
    browserSettings: BrowserSettings = BrowserSettings(),
    onBrowserSettingsChange: (BrowserSettings) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val activeId = session.activeTabId
    val active = session.activeTab
    // 进入面板 / 切回本会话时保证当前标签有 WebView（切走时被回收过的按 URL 重建）。
    LaunchedEffect(session) { session.ensureActiveWebView() }
    // 明暗模式 / 强调色切换后，停在起始页的标签跟着当前外观重绘；其余页面不动。
    val lightTheme = VaporColors.isLight
    val accentColor = VaporColors.Primary
    LaunchedEffect(lightTheme, accentColor) { session.refreshStartPageTheme() }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(BrowserPageBg),
    ) {
        // 顶部标签条同样随展开/收起进度展开高度并向上滑出、渐隐，内容区同步平滑让位。
        if (fullscreen || onBack != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val p = (expandProgress?.invoke() ?: 1f).coerceIn(0f, 1f)
                        val placeable = measurable.measure(constraints)
                        val h = (placeable.height * p).roundToInt()
                        layout(placeable.width, h) {
                            placeable.place(0, h - placeable.height)
                        }
                    }
                    .graphicsLayer {
                        alpha = (expandProgress?.invoke() ?: 1f).coerceIn(0f, 1f)
                    },
            ) {
                BrowserTabStrip(session = session, activeId = activeId, onBack = onBack)
            }
        }
        // 加载进度线：loading 时按 progress 生长，空闲时是一条静止底轨。
        val loading = active?.loading == true
        val progress = (active?.progress ?: 0).coerceIn(0, 100)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(VaporColors.SurfaceContainerHighest),
        ) {
            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress / 100f)
                        .height(2.dp)
                        .background(VaporColors.Primary),
                )
            }
        }
        BrowserAgentBanner(session = session)
        BrowserNoticeBar(session = session)
        // 网页内容占位：真正的 WebView 在根层常驻宿主里，按这里回报的矩形逐帧重排，避免放大时搬动 WebView 闪屏。
        // 用未裁剪的布局尺寸 + 根坐标位置：工作台左右滑动时 boundsInRoot 会被屏幕裁掉一部分，
        // 导致宽度逐帧变窄、WebView 跟着重排缩放；这里只跟位置走，尺寸固定不变。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .onGloballyPositioned { coords ->
                    onWebBounds?.invoke(
                        Rect(
                            coords.positionInRoot(),
                            Size(coords.size.width.toFloat(), coords.size.height.toFloat()),
                        ),
                    )
                },
        )
        // 小窗预览只展示网页内容本身，不显示底部操作栏；全屏时出现操作栏：
        // 操作栏高度随进度展开/收起（网页内容区同步流畅变高变矮），同时下滑并渐隐，不再生硬消失或留下空白。
        if (fullscreen || onBack != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val p = (expandProgress?.invoke() ?: 1f).coerceIn(0f, 1f)
                        val placeable = measurable.measure(constraints)
                        val h = (placeable.height * p).roundToInt()
                        layout(placeable.width, h) {
                            placeable.place(0, h - placeable.height)
                        }
                    }
                    .graphicsLayer {
                        alpha = (expandProgress?.invoke() ?: 1f).coerceIn(0f, 1f)
                    },
            ) {
                BrowserBottomBar(
                    session = session,
                    tab = active,
                    picking = picking,
                    onTogglePick = onTogglePick,
                    browserSettings = browserSettings,
                    onBrowserSettingsChange = onBrowserSettingsChange,
                )
            }
        }
    }
}

/**
 * 实时网页宿主：一个常驻的 FrameLayout 作为所有标签页 WebView 的挂载点。
 * 切换标签 / 重进工作台时只是把活跃标签的 WebView 换进这个容器，不销毁 AndroidView，也不销毁 WebView，
 * 所以网页不会因为翻页、切标签而消失或重新加载。
 */
@Composable
private fun BrowserWebHost(session: BrowserSession, active: Boolean = true, visible: Boolean = true, modifier: Modifier = Modifier) {
    // 在组合阶段读取活动标签与它的 WebView 引用：标签切换、后台标签回收 / 重建完成时都会触发重组，
    // 保证 AndroidView 的 update 一定会把新建的 WebView 挂进容器、把其它视图隐藏，不会停在旧画面或空白。
    val activeTab = session.activeTab
    val activeId = activeTab?.id
    val activeView = activeTab?.peekWebView()
    val hostEpoch = session.hostEpoch
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            BrowserWebContainer(ctx).apply { setBackgroundColor(BrowserPageBg.toArgb()) }
        },
        onRelease = { container ->
            runCatching { while (container.childCount > 0) container.removeViewAt(0) }
        },
        update = { container ->
            @Suppress("UNUSED_EXPRESSION") hostEpoch
            container.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            if (!active) return@AndroidView
            // 只挂已经存在的 WebView：后台标签被回收后由 ensureActiveWebView 按需重建，不在这里偷偷新建。
            var view = activeView ?: session.tabs.firstOrNull { it.id == activeId }?.peekWebView()
            if (activeTab != null && view == null) {
                session.ensureActiveWebView()
                view = activeTab.peekWebView()
            }
            val liveViews = session.tabs.mapNotNull { it.peekWebView() }.toSet()
            for (i in container.childCount - 1 downTo 0) {
                val child = container.getChildAt(i)
                if (child !in liveViews) container.removeViewAt(i)
            }
            // 标签切换不再把旧 WebView 摘掉再加新的（detach/attach 会让 WebView 闪一帧）；
            // 现有 WebView 都留在容器里，只切换可见性并置顶，切回来立即可见。
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                child.visibility = if (child === view) View.VISIBLE else View.INVISIBLE
            }
            if (view != null && view.parent !== container) {
                (view.parent as? ViewGroup)?.removeView(view)
                container.addView(
                    view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
                view.visibility = View.VISIBLE
            }
            if (view != null) container.bringChildToFront(view)
        },
    )
}

/**
 * 浏览器 WebView 的常驻挂载容器。WebView 触摸时会调用 requestDisallowInterceptTouchEvent(true) 声明
 * 「这次手势归网页」，这里无条件把请求向上转发给 Compose 互操作宿主（AndroidViewHolder），
 * 让互操作层在 Main pass 消费指针事件，外层工作台翻页 / 会话抽屉的手势就不会被网页内滑动唤起。
 * 不复用 ViewGroup 的标志缓存：AI 通过 CDP 合成触摸直接派发给 WebView，不经过本容器的
 * dispatchTouchEvent，本地标志没机会在抬手时清掉，会吞掉之后真实触摸的请求。
 */
private class BrowserWebContainer(context: Context) : FrameLayout(context) {
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        (parent as? ViewParent)?.requestDisallowInterceptTouchEvent(disallowIntercept)
    }
}

/** 顶部标签条：小档圆角标签（VaporCorners.Soft，8dp；图标 + 标题 + 关闭）横向滚动，切换 / 新建 / 关闭后自动把当前标签滚进视野，右侧 + 新建。 */
@Composable
private fun BrowserTabStrip(session: BrowserSession, activeId: Long, onBack: (() -> Unit)? = null) {
    val tabs = session.tabs.toList()
    val listState = rememberLazyListState()
    val selectedIndex = tabs.indexOfFirst { it.id == activeId }.let { found ->
        if (found >= 0) found else if (activeId == 0L && tabs.isNotEmpty()) 0 else -1
    }
    LaunchedEffect(selectedIndex, tabs.size) {
        if (selectedIndex >= 0) listState.animateScrollToItem(selectedIndex)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(BrowserTabStripHeight)
            .background(if (onBack != null) VaporColors.GlassSurface else BrowserChrome)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (onBack != null) {
            VaporIconButton(
                icon = VaporIcons.Back,
                contentDescription = VaporI18n.localize("返回工作台"),
                onClick = onBack,
            )
        }
        LazyRow(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(tabs, key = { it.id }) { tab ->
                val selected = tab.id == activeId || (activeId == 0L && tab === tabs.firstOrNull())
                // 智能体正在操作这个标签时（并发搜索时可以有多个标签同时被驱动），整个标签（底色 + 图标 + 标题）叠一道自左向右扫过的流光。
                val aiDriving = tab.id in session.aiBusyTabIds
                val tabInteraction = rememberVaporInteractionSource()
                // 切换标签时底色、图标与标题颜色短促渐变，避免高亮块生硬跳变。
                val tabBackground by animateColorAsState(
                    targetValue = if (selected) BrowserTabActive else Color.Transparent,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                    label = "browserTabBackground",
                )
                val tabIconTint by animateColorAsState(
                    targetValue = if (selected) VaporColors.Primary else VaporColors.TextTertiary,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                    label = "browserTabIconTint",
                )
                val tabTextColor by animateColorAsState(
                    targetValue = if (selected) VaporColors.OnSurface else VaporColors.OnSurfaceVariant,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                    label = "browserTabTextColor",
                )
                Row(
                    modifier = Modifier
                        .height(32.dp)
                        .width(128.dp)
                        .clip(VaporCorners.Soft)
                        .streamSheen(aiDriving)
                        .background(tabBackground)
                        .vaporPressOverlay(tabInteraction)
                        .vaporClickable(tabInteraction) { session.selectTab(tab.id) }
                        .padding(start = 10.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    VaporIcon(
                        imageVector = Icons.Outlined.Language,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = tabIconTint,
                    )
                    VaporText(
                        text = tab.tabTitle,
                        modifier = Modifier.weight(1f),
                        style = VaporType.Caption.copy(
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        ),
                        color = tabTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val closeInteraction = rememberVaporInteractionSource()
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .vaporPressOverlay(closeInteraction)
                            .vaporClickable(closeInteraction) { session.closeTab(tab.id) },
                        contentAlignment = Alignment.Center,
                    ) {
                        VaporIcon(
                            imageVector = VaporIcons.Close,
                            contentDescription = VaporI18n.localize("关闭标签页"),
                            modifier = Modifier.size(12.dp),
                            tint = VaporColors.TextTertiary,
                        )
                    }
                }
            }
        }
        val addInteraction = rememberVaporInteractionSource()
        Box(
            modifier = Modifier
                .size(32.dp)
                .vaporPressOverlay(addInteraction)
                .vaporClickable(addInteraction) { session.newTab() },
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = VaporIcons.Add,
                contentDescription = VaporI18n.localize("新建标签页"),
                modifier = Modifier.size(18.dp),
                tint = VaporColors.OnSurfaceVariant,
            )
        }
    }
}

/** 底部工具栏：后退 / 前进 + 地址栏（点击变输入，右侧出现清空与前往）+ 刷新(停止) + 菜单。 */
@Composable
private fun BrowserBottomBar(
    session: BrowserSession,
    tab: BrowserTab?,
    picking: Boolean = false,
    onTogglePick: () -> Unit = {},
    browserSettings: BrowserSettings = BrowserSettings(),
    onBrowserSettingsChange: (BrowserSettings) -> Unit = {},
) {
    var editing by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf(TextFieldValue("")) }
    var menuOpen by remember { mutableStateOf(false) }
    // 浏览器设置弹层（右下角菜单 → 浏览器设置：User-Agent / 默认大小）。
    var settingsOpen by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    // 切标签：退出编辑态、收起键盘并回填地址，避免上一条标签的输入焦点和菜单带到新标签。
    LaunchedEffect(tab?.id) {
        if (editing) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
        editing = false
        menuOpen = false
        settingsOpen = false
        field = TextFieldValue(tab?.addressText.orEmpty())
    }
    // 页面自身跳转 / 新站加载完：未在编辑时同步地址栏。
    LaunchedEffect(tab?.url, tab?.startPage, tab?.loading) {
        if (!editing) field = TextFieldValue(tab?.addressText.orEmpty())
    }

    fun go() {
        val input = field.text
        editing = false
        session.load(input)
        keyboard?.hide()
        focusManager.clearFocus()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(BrowserChrome)
            .navigationBarsPadding(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(VaporColors.Hairline),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(BrowserBottomBarHeight)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            BrowserNavButton(
                icon = Icons.AutoMirrored.Outlined.ArrowBack,
                description = "后退",
                // 被回收 / 应用重启后 WebView 需要重新载入，此时仍可用标签自维护的历史后退。
                enabled = tab?.canGoBack == true,
                onClick = { session.goBack() },
            )
            BrowserNavButton(
                icon = Icons.AutoMirrored.Outlined.ArrowForward,
                description = "前进",
                enabled = tab?.canGoForward == true,
                onClick = { session.goForward() },
            )
            // 地址栏：未编辑时显示当前地址，点一下变成可输入的网址 / 搜索框。
            val looksLikeUrl = field.text.startsWith("http://", true) || field.text.startsWith("https://", true)
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(VaporCorners.Soft)
                    .background(BrowserPillBg)
                    .border(1.dp, if (editing) VaporColors.Primary else BrowserPillBorder, VaporCorners.Soft)
                    .padding(start = 12.dp, end = if (editing) 4.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VaporIcon(
                    imageVector = if (looksLikeUrl) Icons.Outlined.Lock else Icons.Outlined.Search,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = VaporColors.TextTertiary,
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (field.text.isEmpty()) {
                        VaporText(
                            text = "搜索或输入网址",
                            style = VaporType.BodySmall.copy(fontSize = 13.sp),
                            color = VaporColors.Placeholder,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = field,
                        onValueChange = { field = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { state ->
                                if (state.isFocused) {
                                    if (!editing) {
                                        editing = true
                                        // 第一次点进来全选，直接输入就能替换旧网址。
                                        if (field.text.isNotEmpty()) {
                                            field = field.copy(selection = TextRange(0, field.text.length))
                                        }
                                    }
                                } else if (editing) {
                                    editing = false
                                    field = TextFieldValue(tab?.addressText.orEmpty())
                                }
                            },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontFamily = VaporSans,
                            fontSize = 13.sp,
                            color = VaporColors.OnSurface,
                        ),
                        cursorBrush = SolidColor(VaporColors.Primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri),
                        keyboardActions = KeyboardActions(onGo = { go() }),
                    )
                }
                if (editing) {
                    if (field.text.isNotEmpty()) {
                        val clearInteraction = rememberVaporInteractionSource()
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .vaporPressOverlay(clearInteraction)
                                .vaporClickable(clearInteraction) { field = TextFieldValue("") },
                            contentAlignment = Alignment.Center,
                        ) {
                            VaporIcon(
                                imageVector = VaporIcons.Close,
                                contentDescription = VaporI18n.localize("清空地址"),
                                modifier = Modifier.size(13.dp),
                                tint = VaporColors.OnSurfaceVariant,
                            )
                        }
                    }
                    val goInteraction = rememberVaporInteractionSource()
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(VaporCorners.Soft)
                            .background(VaporColors.Primary)
                            .vaporPressOverlay(goInteraction)
                            .vaporClickable(goInteraction) { go() },
                        contentAlignment = Alignment.Center,
                    ) {
                        VaporIcon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                            contentDescription = VaporI18n.localize("前往"),
                            modifier = Modifier.size(16.dp),
                            tint = VaporColors.OnPrimary,
                        )
                    }
                }
            }
            val loading = tab?.loading == true
            BrowserNavButton(
                icon = if (loading) Icons.Outlined.Close else Icons.Outlined.Refresh,
                description = if (loading) "停止加载" else "刷新",
                enabled = tab != null,
                onClick = { session.reloadOrStop() },
            )
            // 点选页面元素发送给模型（再点一次取消）：使用「点击拾取」图标，跟随主题着色。
            val pickInteraction = rememberVaporInteractionSource()
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(VaporCorners.Soft)
                    .background(if (picking) VaporColors.Primary.copy(alpha = 0.22f) else Color.Transparent)
                    .vaporPressOverlay(pickInteraction)
                    .vaporClickable(pickInteraction) { onTogglePick() },
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = Icons.Outlined.AdsClick,
                    contentDescription = VaporI18n.localize(if (picking) "取消点选元素" else "点选元素发送给模型"),
                    modifier = Modifier.size(20.dp),
                    tint = if (picking) VaporColors.Primary else VaporColors.OnSurface,
                )
            }
            BrowserNavButton(
                icon = VaporIcons.More,
                description = "浏览器菜单",
                enabled = true,
                onClick = { menuOpen = true },
            )
        }
    }
    if (menuOpen) {
        BrowserMenuSheet(
            session = session,
            tab = tab,
            onOpenSettings = {
                menuOpen = false
                settingsOpen = true
            },
            onDismiss = { menuOpen = false },
        )
    }
    if (settingsOpen) {
        BrowserSettingsSheet(
            settings = browserSettings,
            onChange = onBrowserSettingsChange,
            onDismissRequest = { settingsOpen = false },
        )
    }
}

@Composable
private fun BrowserNavButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .size(38.dp)
            .vaporPressOverlay(interaction, enabled = enabled)
            .vaporClickable(interaction, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = description,
            modifier = Modifier.size(20.dp),
            tint = if (enabled) VaporColors.OnSurface else VaporColors.TextTertiary.copy(alpha = 0.4f),
        )
    }
}

/** 浏览器菜单（底部弹层）：浏览器设置、新建标签页、回到起始页、复制 / 外部打开当前链接、关闭当前标签页。 */
@Composable
private fun BrowserMenuSheet(
    session: BrowserSession,
    tab: BrowserTab?,
    onOpenSettings: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val url = tab?.takeIf { !it.startPage }?.url.orEmpty()
    val hasUrl = url.isNotBlank()
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp),
        ) {
            VaporText(
                text = "浏览器",
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp),
                style = VaporType.SheetTitle,
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
            // 浏览器设置入口：UA、默认大小等（与 设置 → 能力与性能 → 网络能力（浏览器） 同一份设置）。
            BrowserMenuRow(icon = Icons.Outlined.Settings, label = "浏览器设置") {
                onDismiss()
                onOpenSettings()
            }
            // 电脑版访问：按当前标签切换（手机版看不全的网站用），不改变全局默认访问方式。
            BrowserMenuRow(
                icon = Icons.Outlined.Computer,
                label = "电脑版访问",
                enabled = tab != null,
                checked = tab?.desktopSite == true,
            ) {
                onDismiss()
                tab?.let { session.setDesktopSite(it, !it.desktopSite) }
            }
            BrowserMenuRow(icon = Icons.Outlined.Add, label = "新建标签页") {
                onDismiss()
                session.newTab()
            }
            BrowserMenuRow(icon = Icons.Outlined.Home, label = "回到起始页") {
                onDismiss()
                session.goHome()
            }
            BrowserMenuRow(icon = Icons.Outlined.ContentCopy, label = "复制当前链接", enabled = hasUrl) {
                onDismiss()
                context.copyToClipboard(url)
            }
            BrowserMenuRow(icon = Icons.Outlined.OpenInBrowser, label = "在系统浏览器打开", enabled = hasUrl) {
                onDismiss()
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
            BrowserMenuRow(icon = Icons.Outlined.Close, label = "关闭当前标签页") {
                onDismiss()
                tab?.let { session.closeTab(it.id) }
            }
        }
    }
}

@Composable
private fun BrowserMenuRow(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    checked: Boolean? = null,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.36f }
            .then(Modifier.vaporPressOverlay(interaction, enabled, color = VaporColors.StateOverlayHover))
            .vaporClickable(interaction, enabled, onClick)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = VaporColors.OnSurfaceVariant,
        )
        VaporText(
            text = label,
            modifier = Modifier.weight(1f),
            style = VaporType.BodySmall.copy(fontSize = 15.sp),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
        if (checked == true) {
            VaporIcon(
                imageVector = VaporIcons.Check,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = VaporColors.Primary,
            )
        }
    }
}

/** 智能体状态条：AI 正在驱动内置浏览器时从标签条下方展开，显示「智能体正在使用此页面」与当前动作。 */
@Composable
private fun BrowserAgentBanner(session: BrowserSession) {
    val status = session.aiStatus
    var lastStatus by remember { mutableStateOf("") }
    LaunchedEffect(status) { if (status != null) lastStatus = status }
    AnimatedVisibility(
        visible = status != null,
        enter = expandVertically(tween(durationMillis = 180, easing = VaporMotion.EmphDecelerate)) + fadeIn(tween(durationMillis = 180)),
        exit = shrinkVertically(tween(durationMillis = 160, easing = VaporMotion.Standard)) + fadeOut(tween(durationMillis = 120)),
    ) {
        val pulse = rememberInfiniteTransition(label = "agentPulse")
        val dotAlpha by pulse.animateFloat(
            initialValue = 1f,
            targetValue = 0.3f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 700, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "agentDotAlpha",
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(VaporColors.SuccessContainer)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .graphicsLayer { alpha = dotAlpha }
                    .background(AiBannerGreen),
            )
            VaporText(
                text = "智能体正在使用此页面",
                style = VaporType.Caption.copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold),
                color = AiBannerGreen,
                maxLines = 1,
            )
            VaporText(
                text = lastStatus,
                modifier = Modifier.weight(1f),
                style = VaporType.Caption.copy(fontSize = 11.5.sp),
                color = VaporColors.OnSuccessContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 提示条：渲染进程崩溃已重建 / 页面无响应已重载 / 后台标签闲置被回收等；点一下立即收起，6 秒后自动消失。 */
@Composable
private fun BrowserNoticeBar(session: BrowserSession) {
    val notice = session.notice
    var lastNotice by remember { mutableStateOf("") }
    LaunchedEffect(notice) {
        if (notice != null) {
            lastNotice = notice
            kotlinx.coroutines.delay(6000)
            if (session.notice == notice) session.dismissNotice()
        }
    }
    AnimatedVisibility(
        visible = notice != null,
        enter = expandVertically(tween(durationMillis = 160, easing = VaporMotion.EmphDecelerate)) + fadeIn(tween(durationMillis = 160)),
        exit = shrinkVertically(tween(durationMillis = 140, easing = VaporMotion.Standard)) + fadeOut(tween(durationMillis = 100)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(VaporColors.WarningContainer)
                .clickable { session.dismissNotice() }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporText(
                text = lastNotice,
                modifier = Modifier.weight(1f),
                style = VaporType.Caption.copy(fontSize = 11.5.sp),
                color = VaporColors.OnWarningContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            VaporText(
                text = "知道了",
                style = VaporType.Caption.copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold),
                color = VaporColors.OnWarningContainer,
                maxLines = 1,
            )
        }
    }
}

// ───────────────────────────── 终端内容 ─────────────────────────────

/** 终端：标签条（Android 终端 / Linux 沙盒）→ 终端内容（Android 回显输入或 Ubuntu 沙盒安装/终端）。 */
@Composable
private fun TerminalLiveContent(
    sessions: WorkspaceSessions,
    fullscreen: Boolean = false,
    onBack: (() -> Unit)? = null,
    expandProgress: (() -> Float)? = null,
    onOpenLinuxSettings: () -> Unit = {},
    onOpenLinuxFiles: () -> Unit = {},
    terminalSettings: TerminalSettings = TerminalSettings(),
    onTerminalSettingsChange: (TerminalSettings) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val diagCount = remember { intArrayOf(0) }
    diagCount[0]++
    Log.d("VDIAG", "TLive#${System.identityHashCode(sessions)} recompose=${diagCount[0]} kind=${sessions.terminalKind} full=$fullscreen p=${expandProgress?.invoke()}")
    if (sessions.webViewsSuspended) {
        // 退到后台已回收终端 WebView：这里不再组合 AndroidTerminalBody，原节点 onDispose 时 destroy；
        // 回到前台 restoreActive() 复位 webViewsSuspended 后，终端 WebView 与 shell 按需重建。
        Box(modifier = modifier.fillMaxSize().background(BrowserPageBg))
        return
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(BrowserPageBg),
    ) {
        if (fullscreen || onBack != null) {
            val diagLastAlpha = remember { floatArrayOf(-1f) }
            val diagLastLayout = remember { arrayOfNulls<Float>(2) }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawWithContent {
                        Log.d("VDIAG", "stripDraw size=$size")
                        drawContent()
                    }
                    .onGloballyPositioned { Log.d("VDIAG", "stripPos bounds=${it.boundsInRoot()} size=${it.size} kind=${sessions.terminalKind}") }
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val p = (expandProgress?.invoke() ?: 1f).coerceIn(0f, 1f)
                        val placeable = measurable.measure(constraints)
                        val h = (placeable.height * p).roundToInt()
                        if (diagLastLayout[0] != p || diagLastLayout[1] != h.toFloat()) {
                            diagLastLayout[0] = p; diagLastLayout[1] = h.toFloat()
                            Log.d("VDIAG", "stripLayout p=$p childH=${placeable.height} h=$h maxH=${constraints.maxHeight}")
                        }
                        layout(placeable.width, h) {
                            placeable.place(0, h - placeable.height)
                        }
                    }
                    .graphicsLayer {
                        val a = (expandProgress?.invoke() ?: 1f).coerceIn(0f, 1f)
                        if (diagLastAlpha[0] != a) {
                            diagLastAlpha[0] = a
                            Log.d("VDIAG", "stripLayer alpha=$a")
                        }
                        alpha = a
                    },
            ) {
                TerminalTabStrip(sessions = sessions, onBack = onBack, onOpenLinuxFiles = onOpenLinuxFiles)
            }
        }
        val showOperator = fullscreen || onBack != null
        when (sessions.terminalKind) {
            TerminalKind.Android -> AndroidTerminalBody(
                session = sessions.terminal,
                showOperator = showOperator,
                expandProgress = expandProgress,
                typography = terminalSettings,
                onTypographyChange = onTerminalSettingsChange,
                commandLog = sessions.terminalCommandLog,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
            TerminalKind.Linux -> LinuxSandboxBody(
                sessions = sessions,
                showOperator = showOperator,
                expandProgress = expandProgress,
                onOpenSettings = onOpenLinuxSettings,
                typography = terminalSettings,
                onTypographyChange = onTerminalSettingsChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }
    }
}

/**
 * 终端标签条：与浏览器标签同一套小档圆角样式（VaporCorners.Soft，8dp），选中项为高亮底 + 主色图标。
 *
 * 布局：返回键固定宽度，两个页签放进一个占满剩余宽度的容器里按权重自适应宽度（放不下时收窄、文案省略号），
 * 右上角「管理 Linux 文件」入口固定贴在最右。
 * 之前页签按内容自然宽度排布，360dp 窄屏（中文 + 「已就绪」徽标）下整行需求约 364dp，
 * 超出屏幕的部分被全屏层裁掉，最右侧的文件夹入口直接看不见了；现在任何宽度 / 字号下都不会溢出。
 */
@Composable
private fun TerminalTabStrip(
    sessions: WorkspaceSessions,
    onBack: (() -> Unit)? = null,
    onOpenLinuxFiles: () -> Unit = {},
) {
    val linuxState by sessions.linuxSandbox.state.collectAsState()
    val diagStripRe = remember { intArrayOf(0) }
    diagStripRe[0]++
    Log.d("VDIAG", "TTabStrip recompose=${diagStripRe[0]} kind=${sessions.terminalKind} back=${onBack != null}")
    val linuxBadge = when {
        linuxState.phase == LinuxSandboxPhase.READY -> "已就绪"
        linuxState.running && linuxState.stage == LinuxInstallStage.DOWNLOAD ->
            "${(linuxState.stageProgress * 100).toInt().coerceIn(0, 100)}%"
        linuxState.running -> "安装中"
        linuxState.paused -> "已暂停"
        linuxState.hasPartialDownload -> "可续传"
        else -> null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(TerminalTabStripHeight)
            .background(if (onBack != null) VaporColors.GlassSurface else BrowserChrome)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (onBack != null) {
            VaporIconButton(
                icon = VaporIcons.Back,
                contentDescription = VaporI18n.localize("返回工作台"),
                onClick = onBack,
            )
        }
        // 页签容器占满中间剩余宽度；两个页签 fill = false：宽度够时保持自然宽度，不够时才按权重收缩。
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TerminalKind.entries.forEach { kind ->
                val selected = sessions.terminalKind == kind
                val interaction = rememberVaporInteractionSource()
                // 终端页签切换同样用底色 / 图标 / 文字颜色的短促渐变。
                val tabBackground by animateColorAsState(
                    targetValue = if (selected) BrowserTabActive else Color.Transparent,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                    label = "terminalTabBackground",
                )
                val tabIconTint by animateColorAsState(
                    targetValue = if (selected) VaporColors.Primary else VaporColors.TextTertiary,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                    label = "terminalTabIconTint",
                )
                val tabTextColor by animateColorAsState(
                    targetValue = if (selected) VaporColors.OnSurface else VaporColors.OnSurfaceVariant,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                    label = "terminalTabTextColor",
                )
                // Linux 页签多带一枚状态徽标（已就绪 / 百分比 / 安装中…），分到略宽一点的权重。
                Row(
                    modifier = Modifier
                        .weight(if (kind == TerminalKind.Linux) 0.55f else 0.45f, fill = false)
                        .height(32.dp)
                        .clip(VaporCorners.Soft)
                        .background(tabBackground)
                        .vaporPressOverlay(interaction)
                        .vaporClickable(interaction) { sessions.selectTerminalKind(kind) }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                ) {
                    VaporIcon(
                        imageVector = Icons.Outlined.Terminal,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = tabIconTint,
                    )
                    VaporText(
                        text = kind.label,
                        modifier = Modifier.weight(1f, fill = false),
                        style = VaporType.Caption.copy(
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = tabTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                    )
                    if (kind == TerminalKind.Linux && linuxBadge != null) {
                        val ready = linuxState.phase == LinuxSandboxPhase.READY
                        Box(
                            modifier = Modifier
                                .clip(VaporCorners.Soft)
                                .background(
                                    if (ready) VaporColors.Success.copy(alpha = 0.16f) else VaporColors.SurfaceContainerHighest,
                                )
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            VaporText(
                                text = linuxBadge,
                                style = VaporType.Overline.copy(fontSize = 9.sp),
                                color = if (ready) VaporColors.Success else VaporColors.OnSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
        // Linux 终端右上角的文件夹入口：进入沙盒文件管理页，可浏览整个 Linux 根文件系统。
        // 放在页签容器外面（而不是靠 Spacer(weight) 顶开），窄屏下也永远贴在最右、不会被挤出屏幕。
        if (sessions.terminalKind == TerminalKind.Linux && linuxState.phase == LinuxSandboxPhase.READY) {
            VaporIconButton(
                icon = Icons.Outlined.FolderOpen,
                contentDescription = VaporI18n.localize("管理 Linux 文件"),
                onClick = onOpenLinuxFiles,
                buttonSize = 32.dp,
                iconSize = 17.dp,
                tint = VaporColors.OnSurface,
            )
        }
    }
}


private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/** 截取窗口内指定区域（含 WebView 等原生视图）的一帧位图，用于展开/收起动画的首尾帧。 */
private fun captureWindow(activity: Activity, rect: android.graphics.Rect, onReady: (Bitmap?) -> Unit) {
    if (Build.VERSION.SDK_INT < 26 || rect.width() <= 0 || rect.height() <= 0) {
        onReady(null)
        return
    }
    val bitmap = runCatching { Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888) }.getOrNull()
    if (bitmap == null) {
        onReady(null)
        return
    }
    try {
        PixelCopy.request(
            activity.window,
            rect,
            bitmap,
            { result ->
                if (result == PixelCopy.SUCCESS) {
                    onReady(bitmap)
                } else {
                    bitmap.recycle()
                    onReady(null)
                }
            },
            Handler(Looper.getMainLooper()),
        )
    } catch (_: Throwable) {
        bitmap.recycle()
        onReady(null)
    }
}
