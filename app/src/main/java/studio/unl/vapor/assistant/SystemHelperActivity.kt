// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.assistant

import studio.unl.vapor.i18n.VaporI18n
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Outline
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.pencilcore.vapor.android.OverlayOcclusion
import com.pencilcore.vapor.android.VaporAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.AgentModelSheet
import studio.unl.vapor.AppearanceSettings
import studio.unl.vapor.ApprovalDialog
import studio.unl.vapor.AskPanelFullMinHeight
import studio.unl.vapor.AskQuestionCompactStrip
import studio.unl.vapor.AskQuestionDraftState
import studio.unl.vapor.AskQuestionPanel
import studio.unl.vapor.askPanelMaxHeight
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.Composer
import studio.unl.vapor.Conversation
import studio.unl.vapor.displayPreview
import studio.unl.vapor.MainActivity
import studio.unl.vapor.rememberCanvasBackdropLuminance
import studio.unl.vapor.PersonaBackgrounds
import studio.unl.vapor.BranchCreatedBanner
import studio.unl.vapor.VaporApplication
import studio.unl.vapor.VaporDisplayScale
import studio.unl.vapor.VaporPageBackdrop
import studio.unl.vapor.VaporPromptHost
import studio.unl.vapor.chat.ChatMessageRow
import studio.unl.vapor.chat.LocalChatLeadingRatio
import studio.unl.vapor.chat.ChatQueueStrip
import studio.unl.vapor.effectiveContextLength
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.ui.components.InlineNoticeTone
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporInlineNotice
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporLogo
import studio.unl.vapor.ui.components.VaporLogoLoadingState
import studio.unl.vapor.ui.components.VaporLogoState
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporPalette
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.rememberResolvedAccent
import studio.unl.vapor.patternAccentFor
import studio.unl.vapor.rememberRawAccent
import studio.unl.vapor.scrollToTail
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import studio.unl.vapor.voice.VoiceController
import studio.unl.vapor.voice.VoiceFeedbackBanner
import studio.unl.vapor.voice.VoiceGlowWave
import studio.unl.vapor.voice.VoiceModelSheet
import studio.unl.vapor.work.LocalThinkingDisplay
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.toolDisplayName
import java.util.Calendar

/** 交给 MainActivity 的小帮手提问（旧入口保留）。 */
const val EXTRA_SYSTEM_HELPER_PROMPT = "studio.unl.vapor.extra.SYSTEM_HELPER_PROMPT"

/**
 * 系统小帮手右上角「闪记」：点一下立刻收起小帮手，等窗口真正退出屏幕后再截屏本屏（自动存入闪记）。
 * 延迟是为了避开 Activity 退场过程中窗口还在合成的那几帧，免得把小帮手面板一起截进闪记截图。
 */
internal const val HELPER_FLASH_CAPTURE_DELAY_MS = 220L

/** 浮层点「在 Vapor 中打开」：主界面直接进入对话页，显示浮层里这一轮所在的会话。 */
const val EXTRA_OPEN_CHAT = "studio.unl.vapor.extra.OPEN_CHAT"

/**
 * 系统小帮手（默认助理唤醒界面）。
 *
 * 当 Vapor 被设为系统默认助理后，系统的长按主页键 / 电源键 / 手势导航底角内滑会把
 * [Intent.ACTION_ASSIST] 发到这里（见 AndroidManifest 的 intent-filter）。
 *
 * 本 Activity 只是唤起入口：onCreate 里优先交给 [SystemHelperOverlay]（无障碍服务在线时）把界面挂成
 * TYPE_ACCESSIBILITY_OVERLAY 无障碍悬浮窗，挂好立刻 finish——不挡后面屏幕：读屏读到浮层背后实时的应用界面，
 * 截屏按底层窗口画面补齐（不含浮层，不用藏、不闪），Agent 注入的点击 / 滑动穿透到底层应用。
 * 无障碍服务未连接时才退回下面的透明 Activity 浮层兜底路径。
 *
 * 唤起后**只占屏幕底部一块**，不再整屏覆盖、不整屏压暗：底部这块面板用半透明底色（由 Compose 自己画，
 * 窗口背景保持全透明、不做跨窗口模糊，避免系统按窗口背景轮廓把窗口内容裁掉），面板以上完全透明，
 * 用户原本的屏幕原样可见。底部面板里是 Vapor Logo、聆听时的流光声波动画，以及与对话页完全同款（同一套逻辑）
 * 的 Composer 输入框。提交问题后底部面板升起成为对话面板，消息行、工作过程、输入区、审批弹窗全部复用对话页的
 * 同一套组件。两个舞台里点面板以外的任意空白处都会直接收起小帮手（只关窗口，不结束正在进行的会话）；只有用户点「在 Vapor 中打开」才切到 Vapor
 * 主界面。兜底 Activity 路径下读屏不把浮层临时藏起来：唤起时先抓一份原屏幕界面树快照，浮层显示期间读屏直接复用；
 * 截屏就是当前屏幕实际画面（含底部小帮手面板），避免浮层一藏一闪。
 *
 * 右上角提供「闪记」按钮：点一下直接收起小帮手（不播退场动画），等窗口退出屏幕后再截屏本屏，
 * 走 [FlashBank.captureNow] 摘取本屏并自动存入闪记列表（可在闪记详情里复制 / 发给 AI / 记入记录）——非 OPPO 机型上替代 ColorOS 一键闪记的入口。
 */
class SystemHelperActivity : ComponentActivity() {
    private var helperVm: ChatViewModel? = null
    private var handoffStarted = false
    private var overlayHider: OverlayOcclusion.Hider? = null
    private var flashMemoryAfterClose = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 与主界面共用进程内同一个 ChatViewModel：在浮层里直接把这一轮跑完，不需要跳去主界面。
        // 语音也直接用 viewModel.voice：听写、朗读、正在朗读高亮与对话页是同一条实例、同一套状态。
        val vm = (application as VaporApplication).chatViewModel()
        val autoListen = SystemHelperStore(this).load().autoListen
        // 系统以「键盘输入」为提示唤起（例如外接键盘的助理键）时，直接聚焦输入框弹键盘、不自动聆听。
        val keyboardHint = intent?.getBooleanExtra(Intent.EXTRA_ASSIST_INPUT_HINT_KEYBOARD, false) == true
        // 首选：无障碍服务在线时，小帮手和悬浮球 / 悬浮胶囊一样挂成无障碍悬浮窗（SystemHelperOverlay）。
        // 浮层不再盖成一个顶层 Activity：读屏读到浮层背后实时的应用界面树，截屏按底层窗口画面补齐，
        // Agent 注入的点击 / 滑动也直接穿透到底层应用——小帮手不挡后面的屏幕。这里只是唤起入口（ACTION_ASSIST 必须由 Activity 接），
        // 挂好后立刻 finish，不留透明 Activity 窗口。
        if (SystemHelperOverlay.show(applicationContext, vm, autoListen, keyboardHint)) {
            finish()
            return
        }
        // 兜底：无障碍服务未连接时退回透明 Activity 浮层（读屏用唤起那一刻抓到的原屏幕界面树快照，截屏含本面板；见 OverlayOcclusion）。
        helperVm = vm
        // 透明沉浸：状态栏 / 导航栏全透明、深色图标，内容自己吃 insets。
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        // 键盘避让交给 Compose 的 imePadding：edge-to-edge 下 adjustResize 不会缩小窗口，而是把 IME insets
        // 正常派发给 Compose，底部面板跟着键盘一起上浮。不要用 adjustNothing——部分 ROM 下 IME insets
        // 不会派发，面板会被键盘直接盖住、不跟输入法上浮。
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED,
        )
        // 窗口背景保持全透明（主题里已是 transparent），不再挂「只画底部一块」的跨窗口模糊背景：
        // 系统（尤其 ColorOS）会按窗口背景轮廓裁剪整个窗口的可见区域，键盘把面板顶高 / 打开会话、
        // 识屏、闪记等更大浮层时，超出底部轮廓的部分会被整段裁掉（看起来只显示底部一截、不跟输入法上浮）。
        // 面板底色改由 Compose 自己画：当前主题背景（壁纸 / 动态渐变 / 纯色画布）+ 页面底色层（见各面板里的 VaporPageBackdrop）。
        // 浮层标记：无障碍读屏据此把 Vapor 自己的浮层窗口从界面树里跳过，读到的还是用户原本的屏幕。
        window.decorView.contentDescription = OverlayOcclusion.OVERLAY_MARKER
        // 兜底路径专用：在浮层窗口挂出来之前记下用户原本的前台应用与界面树快照：之后 foreground 读屏/截屏要穿透浮层看它
        // （透明 Activity 作为顶层窗口盖住时无障碍窗口列表里只剩它自己的窗口，底下的应用窗口已经拿不到）。
        // 无障碍悬浮窗宿主（SystemHelperOverlay）不需要这套：读屏实时跳过自己的浮层窗口，截屏按底层窗口画面补齐。
        val underlying = runCatching { VaporAccessibilityService.foregroundPackageOnMain() }.getOrNull()
        val underlyingTree = runCatching { VaporAccessibilityService.foregroundTreeOnMain() }.getOrNull()
        val hider = OverlayOcclusion.Hider { hideOverlayForCapture() }
        overlayHider = hider
        OverlayOcclusion.register(hider, underlying, underlyingTree)

        setContent {
            SystemHelperContent(
                vm = vm,
                autoListen = autoListen,
                keyboardHint = keyboardHint,
                onOpenVapor = { handoffToMain() },
                onFlashMemory = { flashMemoryAndClose() },
                onClose = { finishHelper() },
            )
        }
    }

    override fun onStop() {
        super.onStop()
        // 用户按 Home / 切走 / 锁屏时直接收起小帮手；正在跑的这一轮不结束，留在共用 ViewModel 里继续。
        // 旋转屏幕等配置变化不收起（Manifest 已声明 configChanges，正常不会进这里；双保险）。
        if (!handoffStarted && !isFinishing && !isChangingConfigurations) finishHelper()
    }

    override fun onDestroy() {
        val flashAfterClose = flashMemoryAfterClose
        flashMemoryAfterClose = false
        overlayHider?.let { OverlayOcclusion.unregister(it) }
        overlayHider = null
        // 语音控制器与主界面共用：收起时只停掉本浮层发起 / 正在进行的收音与朗读，不释放主界面的实例。
        helperVm?.voice?.let { v ->
            runCatching {
                if (v.recording || v.transcribing || v.correcting) v.cancelListening()
                if (v.speaking) v.stopSpeaking()
            }
        }
        super.onDestroy()
        if (flashAfterClose) {
            // 「闪记」按钮：小帮手已经收起，等窗口真正从屏幕上移除后再截屏本屏（原界面），自动存入闪记列表。
            Handler(Looper.getMainLooper()).postDelayed({ FlashBank.captureNow() }, HELPER_FLASH_CAPTURE_DELAY_MS)
        }
    }

    /** 收起浮层：只关窗口，不结束会话——正在跑的这一轮留在共用 ViewModel 里继续，重新唤起小帮手或在 Vapor 中打开都能接着看。 */
    private fun finishHelper() {
        if (!isFinishing) finish()
    }

    /**
     * 右上角「闪记」：不走退场动画、直接收起小帮手（避免把正在淡出的面板截进截图），
     * 等 onDestroy 确认窗口退出后再触发 [FlashBank.captureNow] 截屏本屏。
     */
    private fun flashMemoryAndClose() {
        if (flashMemoryAfterClose) return
        flashMemoryAfterClose = true
        helperVm?.voice?.let { v ->
            runCatching { if (v.recording || v.transcribing || v.correcting) v.cancelListening() }
        }
        finishHelper()
    }

    /**
     * 截屏 / 读屏前把浮层整个藏起来（窗口透明 + 视图不可见），等窗口真正从画面上
     * 与无障碍窗口列表里消失后，再让无障碍去采集；采集结束后恢复原样。
     */
    private suspend fun hideOverlayForCapture(): () -> Unit {
        withContext(Dispatchers.Main.immediate) {
            runCatching {
                window.decorView.visibility = View.INVISIBLE
                val attrs = window.attributes
                attrs.alpha = 0f
                window.attributes = attrs
            }
        }
        // 给合成器与无障碍服务留出两帧左右刷新时间
        delay(90)
        return {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    runCatching {
                        val attrs = window.attributes
                        attrs.alpha = 1f
                        window.attributes = attrs
                        window.decorView.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    /** 点「在 Vapor 中打开」：切到 Vapor 主界面的对话页；共用的 ViewModel 还在，回答不会中断。 */
    private fun handoffToMain() {
        if (handoffStarted) return
        handoffStarted = true
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
            putExtra(EXTRA_OPEN_CHAT, true)
        }
        startActivity(intent)
        finish()
    }
}

private enum class HelperStage { Home, Chat }

/** 底部面板（Home 停靠面板 / Chat 对话面板）的顶部圆角：与全局「底部整块容器」同一档（18dp）。 */
private val HelperSheetRadius = VaporCorners.BottomRadius

/** 小帮手 Home 底部输入框的草稿归属键：与主界面新对话首屏 / 各会话草稿互相独立。 */
private const val HELPER_HOME_DRAFT_KEY = "system-helper"

/**
 * 小帮手界面的外层包装（与宿主无关）：强调色 / 行距 / 思考显示 / 界面缩放 / 字体大小都跟主界面外观设置走，
 * 浮层里的消息与输入区渲染与对话页一致。透明 Activity 兜底宿主与无障碍悬浮窗宿主（SystemHelperOverlay）共用。
 */
@Composable
internal fun SystemHelperContent(
    vm: ChatViewModel,
    autoListen: Boolean,
    keyboardHint: Boolean,
    onOpenVapor: () -> Unit,
    onFlashMemory: () -> Unit,
    onClose: () -> Unit,
) {
    // 与对话页同源的外观：强调色、聊天行距设置跟着主界面走，浮层里的消息与输入区渲染一致。
    val appearance = vm.appearance
    val isLight = appearance.effectiveLight(isSystemInDarkTheme())
    // 当前人格单独设置过背景时优先用它（与小帮手正在对话的人格一致），否则回落到全局外观背景。
    val personaBackground = PersonaBackgrounds.backgroundFor(vm.activePersona?.id)
    val activeAppearance = remember(appearance, personaBackground, isLight) {
        val personaModeBackground = personaBackground?.background(isLight)
        if (personaModeBackground != null) appearance.withBackground(isLight, personaModeBackground) else appearance
    }
    val activeBackground = activeAppearance.background(isLight)
    val resolvedAccent = rememberResolvedAccent(activeAppearance, isLight)
    val rawAccent = rememberRawAccent(activeAppearance, isLight)
    val patternAccent = remember(rawAccent, isLight) { patternAccentFor(rawAccent, isLight) }
    val solidCanvas = activeBackground.solidColorArgb?.let { Color(0xFF000000L or it.toLong()) }
    val canvasBackdropLuminance = rememberCanvasBackdropLuminance(activeBackground, isLight)
    val palette = remember(resolvedAccent, patternAccent, activeBackground, isLight, canvasBackdropLuminance) {
        VaporPalette(
            accent = resolvedAccent,
            patternAccent = patternAccent,
            surfaceAlpha = activeBackground.surfaceAlpha(),
            isLight = isLight,
            canvas = solidCanvas,
            backdropLuminance = canvasBackdropLuminance,
        )
    }
    SideEffect {
        VaporColors.applyPalette(palette)
    }
    CompositionLocalProvider(
        LocalChatLeadingRatio provides appearance.chatLeadingRatio,
        LocalThinkingDisplay provides appearance.thinkingMode,
    ) {
        // 与主界面一致的界面缩放 / 字体大小：浮层里的消息与输入区跟着外观设置一起缩放。
        VaporDisplayScale(uiScale = appearance.uiScale, fontScale = appearance.fontScale) {
            SystemHelperScreen(
                vm = vm,
                voice = vm.voice,
                autoListen = autoListen,
                keyboardHint = keyboardHint,
                onOpenVapor = onOpenVapor,
                onFlashMemory = onFlashMemory,
                onClose = onClose,
            )
        }
    }
}

/**
 * 小帮手界面（唤起时只占屏幕底部一块，不再整屏覆盖）：
 * - Home：底部面板 = Vapor Logo + 聆听流光动画（录音 / 识别时出现）+ 对话页同款 Composer 输入框；
 *   面板以上完全透明，用户原本的屏幕原样可见（窗口背景全透明，不做跨窗口模糊，避免系统按窗口背景轮廓裁内容）。
 * - Chat：提交后底部升起对话面板，消息行、工作过程、Markdown 正文、操作条与输入区全部复用对话页组件。
 * 两个舞台里点面板以外的任意空白处都会直接收起小帮手；返回键同样是收起。
 */
@Composable
internal fun SystemHelperScreen(
    vm: ChatViewModel,
    voice: VoiceController,
    autoListen: Boolean,
    keyboardHint: Boolean,
    onOpenVapor: () -> Unit,
    onFlashMemory: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    // 宿主视图：无障碍悬浮窗宿主（SystemHelperOverlay）下没有 Activity，收键盘 / 返回键都靠这个 View 的窗口 token。
    val hostView = LocalView.current
    // 当前外观（壁纸 / 动态渐变 / 纯色画布 / 底色透明度）：小帮手各面板底色跟随主题背景。
    val baseAppearance = vm.appearance
    val helperIsLight = baseAppearance.effectiveLight(isSystemInDarkTheme())
    // 与小帮手正在对话的人格保持一致：该人格有专属背景时优先用它，否则回落到全局外观背景。
    val personaBackground = PersonaBackgrounds.backgroundFor(vm.activePersona?.id)
    val appearance = remember(baseAppearance, personaBackground, helperIsLight) {
        val personaModeBackground = personaBackground?.background(helperIsLight)
        if (personaModeBackground != null) baseAppearance.withBackground(helperIsLight, personaModeBackground) else baseAppearance
    }
    var stage by remember { mutableStateOf(HelperStage.Home) }
    // 整窗透明、只有底部一块面板：状态栏区域背后是用户原本的界面；浅色主题的 Chat 面板才用深色系统栏图标。
    val lightSystemBars = VaporColors.isLight && stage != HelperStage.Home
    SideEffect {
        val w = (context as? Activity)?.window ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(w, w.decorView)
        controller.isAppearanceLightStatusBars = lightSystemBars
        controller.isAppearanceLightNavigationBars = lightSystemBars
    }

    // 首帧就画出底部面板（不再等一帧才开始长滑入）：只用一个 160ms 的小位移收尾，呼出即见。
    var enterProgressTarget by remember { mutableStateOf(0f) }
    val enterProgress by animateFloatAsState(
        targetValue = enterProgressTarget,
        animationSpec = tween(160, easing = VaporMotion.EmphDecelerate),
        label = "helperEnter",
    )
    var leaving by remember { mutableStateOf(false) }
    var pendingStart by remember { mutableStateOf<String?>(null) }
    var helperConvId by remember { mutableStateOf("") }
    // 历史会话浮窗：点 Home 面板右上角「会话」按钮从屏幕底部滑出，选一条历史会话继续聊。
    var showSessionSheet by remember { mutableStateOf(false) }
    // 屏幕摘取 / OCR：右上角「识屏」截取整屏并识别文字行，结果在浮层里复制 / 框选。
    var ocrResult by remember { mutableStateOf<ScreenOcrRecognizer.Result?>(null) }
    var ocrBusy by remember { mutableStateOf(false) }
    val ocrScope = rememberCoroutineScope()

    // 收起软键盘：会话列表 / 识屏结果都是整块浮层，键盘留着会盖住下半截。
    fun hideInputKeyboard() {
        runCatching {
            val activity = context as? Activity
            if (activity != null) {
                val w = activity.window
                WindowCompat.getInsetsController(w, w.decorView).hide(WindowInsetsCompat.Type.ime())
            } else {
                // 无障碍悬浮窗宿主（SystemHelperOverlay）没有 Activity 窗口：直接让系统收起当前聚焦输入框的软键盘。
                val imm = context.getSystemService(InputMethodManager::class.java)
                imm?.hideSoftInputFromWindow(hostView.windowToken, 0)
            }
        }
    }

    fun openOcr() {
        if (ocrBusy) return
        ocrBusy = true
        // 识屏截的是整屏：先把键盘收掉，否则键盘既会被截进图里，也会挡在结果页下半截前面。
        hideInputKeyboard()
        ocrScope.launch {
            // 给键盘收起留一点时间，避免截到键盘正在收起的中间帧。
            delay(220)
            val result = runCatching { ScreenOcrRecognizer.capture(context) }.getOrNull()
            ocrResult = result
            ocrBusy = false
        }
    }
    // 唤起即自动聆听（仅首次出现时由 Composer 触发一次）：能力与权限在这里先确认，不满足就退回键盘输入。
    val canAutoListen = remember {
        autoListen && !keyboardHint &&
            voice.canListen(vm.settings.voice) &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    // 面板底色不再用单一 SurfaceOpaque 半透明色：各面板内部先铺当前主题背景（壁纸 / 动态渐变 / 纯色画布），
    // 再叠页面底色层（随外观「底色透明度」透出壁纸），与主界面各页面同一套画法（见 VaporPageBackdrop + VaporColors.Surface）。

    fun requestClose() {
        showSessionSheet = false
        if (!leaving) leaving = true
    }

    // 选中历史会话：停掉进行中的收音，把共用 ViewModel 切到该会话，进入对话面板继续聊。
    fun openConversation(id: String) {
        if (leaving || pendingStart != null || id.isEmpty()) return
        if (stage != HelperStage.Home) return
        showSessionSheet = false
        if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
        vm.selectConversation(id)
        helperConvId = id
        stage = HelperStage.Chat
    }

    // 入场：底部面板首帧就在屏上，只是从下方 26dp 处快速归位（不再等一帧再跑 280ms 滑入）。
    LaunchedEffect(Unit) {
        enterProgressTarget = 1f
    }
    // 退场：缩短的淡出结束后收起浮层。
    LaunchedEffect(leaving) {
        if (!leaving) return@LaunchedEffect
        delay(165)
        onClose()
    }
    // 等共用 ViewModel 的历史恢复完成后真正开新会话并发送（与对话页首条消息同一条路径）。
    val startPrompt = pendingStart
    LaunchedEffect(startPrompt, vm.restoreDone) {
        if (startPrompt == null || !vm.restoreDone) return@LaunchedEffect
        pendingStart = null
        vm.startSystemHelperTurn(startPrompt)
        val convId = vm.currentConversationId
        if (convId.isNotEmpty()) {
            helperConvId = convId
        }
    }

    BackHandler(enabled = !leaving) {
        if (showSessionSheet) {
            // 历史会话浮窗开着时，返回键只收起浮窗，不收起小帮手。
            showSessionSheet = false
        } else {
            if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
            leaving = true
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { contentDescription = OverlayOcclusion.OVERLAY_MARKER },
    ) {
        // 底部面板舞台区：只有这一层吃键盘避让（imePadding），键盘弹起时把底部输入面板顶到键盘上方。
        // 历史会话 / 识屏结果等浮层挂在它外面，始终按整窗尺寸铺开——窗口向上拓展到浮层顶边，
        // 不会像之前那样被键盘压成键盘上方一截小窗。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
        ) {
            // 空白关闭层：铺满整屏但完全透明，不压暗、不遮罩——用户原本的屏幕保持原样。
            // 面板以外的任何位置（包括 Home 舞台上方的大片空白）点一下就直接收起小帮手。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .vaporClickable(
                        rememberVaporInteractionSource(),
                        enabled = !leaving,
                        onClick = { requestClose() },
                    ),
            )

            // Home 舞台：只在底部显示一块——Vapor Logo + 聆听动画 + 对话页同款对话输入框。
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
            ) {
                AnimatedVisibility(
                    // 只用滑动进出，不做淡入淡出：里面有小帮手云朵 Logo，云朵永远不半透明。
                    // 入场不再走 AnimatedVisibility 的长滑入：首帧直接可见，位移由外层 160ms 小位移补完。
                    visible = !leaving && stage == HelperStage.Home,
                    enter = EnterTransition.None,
                    exit = slideOutVertically(tween(150, easing = VaporMotion.EmphAccelerate)) { it / 3 },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer { translationY = (1f - enterProgress) * 26.dp.toPx() },
                    ) {
                        HelperHomeDock(
                        vm = vm,
                        voice = voice,
                        autoListenOnShow = canAutoListen,
                        autoFocusOnShow = !canAutoListen,
                        ocrBusy = ocrBusy,
                        appearance = appearance,
                        onSend = { prompt ->
                            if (!leaving && pendingStart == null && stage == HelperStage.Home) {
                                showSessionSheet = false
                                pendingStart = prompt
                                stage = HelperStage.Chat
                            }
                        },
                        onOpenSessions = {
                            if (!leaving && pendingStart == null && stage == HelperStage.Home) {
                                // 会话列表是从底部滑出的整块浮层：先收起键盘，别让键盘盖住列表下半截。
                                hideInputKeyboard()
                                showSessionSheet = true
                            }
                        },
                        onOpenVapor = onOpenVapor,
                        onFlashMemory = onFlashMemory,
                        onOpenOcr = { openOcr() },
                    )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
            ) {
                // Chat 舞台：底部对话面板浮在用户原本的屏幕之上，面板以外保持透明。
                // 同样只滑动、不淡入淡出（面板里加载态也有云朵 Logo，云朵永远不半透明）。
                AnimatedVisibility(
                    visible = !leaving && stage == HelperStage.Chat,
                    enter = slideInVertically(tween(260)) { it / 5 },
                    exit = slideOutVertically(tween(150, easing = VaporMotion.EmphAccelerate)) { it / 5 },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    HelperChatPanel(
                        vm = vm,
                        voice = voice,
                        conversationId = helperConvId,
                        appearance = appearance,
                        ocrBusy = ocrBusy,
                        onOpenVapor = onOpenVapor,
                        onFlashMemory = onFlashMemory,
                        onOpenOcr = { openOcr() },
                        onClose = { requestClose() },
                        onConversationChange = { helperConvId = it },
                    )
                }
            }
        }

        // 历史会话浮窗：从底部向上滑出的浮层，铺在小帮手面板之上；点遮罩 / 关闭只收起浮窗本身。
        // 挂在 imePadding 之外，会话列表才能按整窗高度向上拓展。
        AnimatedVisibility(
            visible = showSessionSheet && !leaving && stage == HelperStage.Home,
            enter = fadeIn(tween(VaporMotion.DurationControl)),
            exit = fadeOut(tween(VaporMotion.DurationControl)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.38f))
                    .vaporClickable(
                        rememberVaporInteractionSource(),
                        onClick = { showSessionSheet = false },
                    ),
            )
        }
        // 会话列表浮层：从底部向上滑出，按整窗高度向上拓展（挂在 imePadding 之外，不受键盘高度限制）。
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            AnimatedVisibility(
                visible = showSessionSheet && !leaving && stage == HelperStage.Home,
                enter = slideInVertically(
                    animationSpec = tween(VaporMotion.DurationSheet, easing = VaporMotion.EmphDecelerate),
                    initialOffsetY = { it },
                ) + fadeIn(tween(VaporMotion.DurationControl)),
                exit = slideOutVertically(
                    animationSpec = tween(VaporMotion.DurationDismiss, easing = VaporMotion.EmphAccelerate),
                    targetOffsetY = { it },
                ) + fadeOut(tween(VaporMotion.DurationControl)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                HelperSessionSheet(
                    conversations = vm.conversations,
                    restoreDone = vm.restoreDone,
                    runningIds = vm.runningConversationIds,
                    appearance = appearance,
                    onPick = { id -> openConversation(id) },
                    onDismiss = { showSessionSheet = false },
                )
            }
        }

        // 屏幕摘取 / OCR 结果浮层：铺满整个窗口（不受 imePadding 影响），点关闭按钮收起。
        ocrResult?.let { result ->
            ScreenOcrSheet(result = result, onDismiss = { ocrResult = null })
        }
    }

    // 工具审批沿用对话页同款弹窗；小帮手浮层只弹本次会话自己的审批，不替后台会话弹窗。
    ApprovalDialog(vm, onlyConvId = helperConvId.takeIf { it.isNotEmpty() })
}

/**
 * Chat 舞台的底部对话面板——沿用主聊天页的设计风格：
 * 顶栏与对话页同款 VaporBar 布局（左上角「‹ Vapor」返回 + 左对齐会话标题 / 运行状态 + 「在 Vapor 中打开」），
 * 面板本身是自带半透明底色的圆角面板（窗口背景全透明），点面板以外的任意空白处直接收起小帮手；
 * 消息列表直接复用对话页的 ChatMessageRow 与同一套边距 / 贴底跟随时序，
 * 底部输入区（ask_question 面板 + 提示条 + 排队条 + Composer）与对话页同一套组件和垂直排布，
 * 顶栏与输入区分别以对话页同款渐变遮罩浮在消息列表之上。
 */
@Composable
private fun HelperChatPanel(
    vm: ChatViewModel,
    voice: VoiceController,
    conversationId: String,
    appearance: AppearanceSettings,
    ocrBusy: Boolean,
    onOpenVapor: () -> Unit,
    onFlashMemory: () -> Unit,
    onOpenOcr: () -> Unit,
    onClose: () -> Unit,
    /** 面板内切换 / 新建了会话（如开启分支、返回原会话）时同步给外层 helperConvId。 */
    onConversationChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 只展示本次小帮手会话的消息：Home 提交后到新会话真正建好之前，vm 里可能还是上一次选中的会话。
    val items = if (conversationId.isNotEmpty() && vm.currentConversationId == conversationId) vm.items else emptyList()
    // 摘要态历史会话在浮窗里选中后要懒加载消息正文：加载期间显示云朵占位，不把「还没读到」当成空会话。
    val conversationLoading = conversationId.isNotEmpty() && vm.currentConversationId == conversationId && vm.currentConversationLoading
    val lastUserIndex = items.indexOfLast { it.role == "user" }
    val lastItem = items.lastOrNull()
    val assistant = lastItem?.takeIf { it.role == "assistant" } ?: items.lastOrNull { it.role == "assistant" }
    val running = vm.isRunning
    val idle = !running && !vm.compacting
    val panelShape = RoundedCornerShape(topStart = HelperSheetRadius, topEnd = HelperSheetRadius)
    val density = LocalDensity.current
    // 紧凑答题条点「展开作答」时收起键盘用。
    val helperFocusManager = LocalFocusManager.current
    val helperKeyboard = LocalSoftwareKeyboardController.current
    // 顶栏标题与对话页一致：当前会话标题；会话还没有标题时退回「Vapor 小帮手」。
    val title = vm.conversations.firstOrNull { it.id == conversationId }?.title?.takeIf { it.isNotBlank() } ?: "Vapor 小帮手"
    // 底部输入区实测高度：列表底部留白 / 渐隐遮罩按它对齐（与对话页同一套贴底逻辑）。
    var bottomBarPx by remember { mutableIntStateOf(0) }
    val bottomBarHeightDp = with(density) { bottomBarPx.toDp() }

    // 运行状态只在忙碌 / 出错时作为顶栏副标题出现（与 VaporBar 的标题 + 副标题结构一致），静息时顶栏只剩标题。
    val statusText: String? = when {
        running -> {
            val runningTool = assistant?.tools?.lastOrNull { it.status == ToolStatus.Running }
            when {
                runningTool != null -> "正在${toolDisplayName(runningTool.toolName)}…"
                !assistant?.thinking.isNullOrBlank() && assistant?.text.isNullOrBlank() -> "正在思考…"
                else -> "正在处理…"
            }
        }
        vm.error != null -> "出错了"
        assistant?.pending == true -> "正在处理…"
        else -> null
    }

    // 聊天记录的操作状态（与对话页一致）：编辑回填输入框、重试 / 重新生成 / 删除本轮先确认。
    var showModelSheet by remember { mutableStateOf(false) }
    // 统一提示框确认「选择视觉模型」后递增：这里监听并打开模型面板。
    LaunchedEffect(vm.visionModelSheetTick) {
        if (vm.visionModelSheetTick > 0) showModelSheet = true
    }
    var showVoiceSheet by remember { mutableStateOf(false) }
    var voiceSheetHighlight by remember { mutableStateOf<String?>(null) }
    var editingItemId by remember(conversationId) { mutableStateOf<Long?>(null) }
    val editingTarget = editingItemId?.let { id -> items.firstOrNull { it.id == id && it.role == "user" } }
    LaunchedEffect(editingItemId, editingTarget == null) {
        if (editingItemId != null && editingTarget == null) editingItemId = null
    }
    val requestRegenerate: (Long) -> Unit = { itemId ->
        val later = vm.laterTurnCount(itemId)
        if (later > 0) {
            vm.showPrompt(
                title = "重新生成回复？",
                message = "将从这条消息重新生成；原来的后续 $later 轮回复会保留为另一条分支，可在会话树里切换。",
                tone = studio.unl.vapor.VaporPromptTone.Warning,
                eyebrow = "对话",
                confirmText = "重新生成",
                dismissText = "取消",
                onConfirm = { vm.regenerateFrom(itemId) },
            )
        } else {
            vm.regenerateFrom(itemId)
        }
    }

    // ask_question：问题面板贴在输入区上方（与对话页一致），自定义答案直接在输入框里填写发送。
    val pendingAsk = vm.pendingAskQuestion
    val liveAskState = remember(pendingAsk?.id) { pendingAsk?.let { AskQuestionDraftState(it) } }
    var lastAskState by remember { mutableStateOf<AskQuestionDraftState?>(null) }
    LaunchedEffect(liveAskState) { if (liveAskState != null) lastAskState = liveAskState }
    var askDraftResetKey by remember { mutableIntStateOf(0) }
    val submitAskCustomAnswer: (String) -> Unit = { customText ->
        val state = liveAskState
        if (state != null) {
            state.submitCustom(customText) { answers ->
                vm.submitAskQuestion(state.pendingId, answers)
            }
            askDraftResetKey += 1
        }
    }

    // 跟对话页同款「贴底跟随」：流式增长时贴住最后一条消息底部；用户上滑查看历史时暂停跟随，滑回底部恢复。
    val listState = rememberLazyListState()
    var followTail by remember { mutableStateOf(true) }
    val draggingList by listState.interactionSource.collectIsDraggedAsState()
    val contentTick = (lastItem?.let { it.text.length * 31 + it.thinking.length * 7 + it.tools.size * 3 } ?: 0) +
        (if (lastItem?.pending == true) 1 else 0)
    LaunchedEffect(listState) {
        snapshotFlow { listState.canScrollForward }.collect { canScroll ->
            if (!canScroll) followTail = true
        }
    }
    LaunchedEffect(listState, draggingList) {
        if (draggingList) {
            snapshotFlow { listState.canScrollForward }.collect { canScroll ->
                if (canScroll) followTail = false
            }
        }
    }
    LaunchedEffect(listState, items.size, lastItem?.role, contentTick, followTail) {
        if (items.isEmpty()) return@LaunchedEffect
        if (lastItem?.role == "user") followTail = true
        if (followTail && !listState.isScrollInProgress) {
            listState.scrollToTail(items.lastIndex, animated = false)
        }
    }

    // 半屏对话面板：与主聊天页同一套版式——整块页面底色上，顶栏与底部输入区分别以渐变遮罩浮在消息列表之上，
    // 顶栏用 VaporBar 同款布局（返回键 + 左对齐标题 + 右侧操作），消息列表用对话页同款边距从栏下滚过。
    Box(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight(0.72f)
            .clip(panelShape)
            .border(1.dp, VaporColors.GlassBorder, panelShape)
            // 面板区域吃掉点击：面板内的空白点击不穿透到下面的「点空白关闭」层。
            .vaporClickable(rememberVaporInteractionSource(), onClick = {}),
    ) {
        // 面板底色 = 当前主题背景（壁纸 / 动态渐变 / 纯色画布）+ 页面底色层（随「底色透明度」透出壁纸），
        // 与主界面各页面同一套画法。
        VaporPageBackdrop(appearance = appearance, modifier = Modifier.matchParentSize())
        Box(modifier = Modifier.matchParentSize().background(VaporColors.Surface))
        // 消息列表：与对话页同一个 ChatMessageRow（用户气泡、AgentWorkProcess 工作过程、Markdown 正文、
        // 流式扫光、长消息折叠、操作条、通知与等待行全部同源）；顶部 / 底部让出顶栏与输入区。
        if (conversationLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                VaporLogoLoadingState(verticalPadding = 0.dp)
            }
        } else {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = VaporSize.ChatContentPadding,
                end = VaporSize.ChatContentPadding,
                top = VaporSize.BarHeight + 12.dp,
                bottom = bottomBarHeightDp + 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                ChatMessageRow(
                    item = item,
                    latestTurn = index >= lastUserIndex,
                    idle = idle,
                    suppressWaiting = index > 0 && items[index - 1].notice?.retrying == true,
                    onRetry = requestRegenerate,
                    onContinue = { vm.continueLastTurn(item.id) },
                    onRegenerate = requestRegenerate,
                    onEdit = { editingItemId = it },
                    onBranch = { target ->
                        // 小帮手面板跟的是外层 helperConvId：开启分支后同步到新会话，面板才会显示刚复制出的内容。
                        vm.forkToNewConversation(target)?.let(onConversationChange)
                    },
                    speaking = vm.voice.isSpeakingText(item.text),
                    onSpeak = { vm.toggleSpeak(item.text) },
                    onDeleteTurn = { target ->
                        val later = vm.laterTurnCount(target)
                        vm.showPrompt(
                            title = if (later > 0) "删除对话？" else "删除本轮对话？",
                            message = if (later > 0) {
                                "这条消息及之后 ${later + 1} 轮对话将被删除，模型上下文也会回退到这一轮之前。"
                            } else {
                                "这条用户消息和本轮的回复、通知会一起移除，模型上下文也会回退到这一轮之前。"
                            },
                            tone = studio.unl.vapor.VaporPromptTone.Error,
                            eyebrow = "对话",
                            confirmText = "删除",
                            dismissText = "取消",
                            danger = true,
                            onConfirm = { vm.deleteTurnFrom(target) },
                        )
                    },
                    modifier = Modifier.animateItem(
                        fadeInSpec = tween(VaporMotion.DurationEnter, easing = VaporMotion.Decelerate),
                        placementSpec = tween(VaporMotion.DurationPage, easing = VaporMotion.Standard),
                        fadeOutSpec = tween(VaporMotion.DurationControl),
                    ),
                )
            }
        }
        }

        // 顶栏背底：与对话页顶栏同款——顶端近实底渐隐到栏底最低不透明度再归零（浅色更实），消息从栏下滚过时自然淡出。
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .height(VaporSize.BarHeight + 12.dp)
                .background(
                    Brush.verticalGradient(
                        0f to VaporColors.SurfaceOpaque.copy(alpha = VaporColors.TopBarScrimTop),
                        VaporSize.BarHeight / (VaporSize.BarHeight + 12.dp) to
                            VaporColors.SurfaceOpaque.copy(alpha = VaporColors.TopBarScrimBottom),
                        1f to Color.Transparent,
                    ),
                ),
        )
        // 顶栏：与对话页同一套 VaporBar 布局（48dp 返回键 + 左对齐标题 / 运行状态 + 右侧操作）。
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .height(VaporSize.BarHeight)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左上角返回改成「‹ Vapor」：点一下收起小帮手，回到用户原本的界面。
            VaporBackButton(onClick = onClose)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 0.dp, end = 8.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                VaporText(
                    text = title,
                    modifier = Modifier.fillMaxWidth(),
                    style = VaporType.BarTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (ocrBusy) {
                    // 识屏识别中：标题下方显示「正在识屏」+ 三个点跳动动画（Home 面板在 Logo 右侧，这里沿用副标题位）。
                    HelperOcrBusyStatus(
                        modifier = Modifier.padding(top = 2.dp),
                        style = VaporType.BarSubtitle,
                        textColor = VaporColors.OnSurfaceVariant,
                    )
                } else if (statusText != null) {
                    VaporText(
                        text = statusText,
                        modifier = Modifier.fillMaxWidth(),
                        style = VaporType.BarSubtitle,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // 返回键（左侧）即收起小帮手，与对话页顶栏一致，不再重复放关闭按钮。
            VaporTextButton(
                text = "在 Vapor 中打开",
                onClick = onOpenVapor,
            )
            // 最右上角：闪记——点一下收起小帮手，随后截屏本屏并自动存入闪记。
            VaporTextButton(
                text = "闪记",
                onClick = onFlashMemory,
            )
            HelperOcrButton(onClick = onOpenOcr)
        }

        // 底部渐隐：与对话页输入区底部的渐隐遮罩同款，消息滚到输入区下方时平滑融进页面底色。
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(bottomBarHeightDp + 16.dp)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.42f to VaporColors.SurfaceOpaque.copy(alpha = 0.86f),
                        1f to VaporColors.SurfaceOpaque.copy(alpha = 0.90f),
                    ),
                ),
        )

        // 底部输入区：与对话页同一套垂直顺序（ask 面板 → 提示条 → 排队条 → Composer）与边距。
        // 答题面板高度不再用 weight 抢（与对话页同一套 askPanelMaxHeight 策略）：先量出键盘上方可用高度与输入区实测高度，
        // 空间不足时先压缩顶部让位、再改用紧凑条，键盘弹起（横屏 / 小窗半屏）时面板不会被挤成 0 高度。
        BoxWithConstraints(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            val topReserve = VaporSize.BarHeight + 8.dp
            val minGap = 8.dp
            var inputBlockPx by remember { mutableIntStateOf(0) }
            val inputBlockDp = with(density) { inputBlockPx.toDp() }
            val panelMaxHeight = askPanelMaxHeight(
                available = maxHeight,
                inputBlock = inputBlockDp,
                topReserve = topReserve,
                minGap = minGap,
            )
            val askCompact = pendingAsk != null && panelMaxHeight == null
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    // 只量输入区自身高度（正文底部 padding、底部渐隐都按它定位）；topReserve 只用于答题面板高度上限。
                    .onSizeChanged { bottomBarPx = it.height },
            ) {
                // ask_question：答题面板从输入框上方上滑展开，贴着输入框（与对话页一致）。
                AnimatedVisibility(
                    visible = pendingAsk != null,
                    enter = slideInVertically(
                        initialOffsetY = { it / 2 },
                        animationSpec = tween(VaporMotion.DurationEnter, easing = VaporMotion.EmphDecelerate),
                    ) + expandVertically(
                        expandFrom = Alignment.Bottom,
                        animationSpec = tween(VaporMotion.DurationEnter, easing = VaporMotion.EmphDecelerate),
                    ) + fadeIn(tween(VaporMotion.DurationDismiss)),
                    exit = slideOutVertically(
                        targetOffsetY = { it / 2 },
                        animationSpec = tween(VaporMotion.DurationDismiss, easing = VaporMotion.EmphAccelerate),
                    ) + shrinkVertically(
                        shrinkTowards = Alignment.Bottom,
                        animationSpec = tween(VaporMotion.DurationDismiss, easing = VaporMotion.EmphAccelerate),
                    ) + fadeOut(tween(VaporMotion.DurationControl)),
                ) {
                    val panelState = liveAskState ?: lastAskState
                    if (panelState != null) {
                        if (askCompact) {
                            AskQuestionCompactStrip(
                                state = panelState,
                                onExpand = {
                                    helperFocusManager.clearFocus()
                                    helperKeyboard?.hide()
                                },
                            )
                        } else {
                            AskQuestionPanel(
                                state = panelState,
                                fromConversationTitle = null,
                                onSelectOption = { label -> liveAskState?.toggleOption(label) },
                                onSubmitSelected = {
                                    val state = liveAskState
                                    if (state != null) {
                                        state.submitSelected { answers ->
                                            vm.submitAskQuestion(state.pendingId, answers)
                                        }
                                        askDraftResetKey += 1
                                    }
                                },
                                onBack = { liveAskState?.goBack() },
                                onSkip = {
                                    pendingAsk?.let { vm.skipAskQuestion(it.id) }
                                    askDraftResetKey += 1
                                },
                                modifier = Modifier.heightIn(max = panelMaxHeight ?: AskPanelFullMinHeight),
                            )
                        }
                    }
                }
                // 提示条 / 排队条 / 输入区实测高度：永远完整保留，面板只吃它上面的剩余空间。
                Column(modifier = Modifier.onSizeChanged { inputBlockPx = it.height }) {
        // 出错提示（对话页同款内联提示条，可关闭）。
        vm.error?.let { currentError ->
            VaporInlineNotice(
                text = currentError,
                modifier = Modifier.padding(horizontal = VaporSize.ChatBarPadding, vertical = 4.dp),
                tone = InlineNoticeTone.Error,
                onDismiss = { vm.dismissError() },
            )
        }
        // 开启分支成功后的短暂提示（对话页同款）：说明已复制到新会话、原会话保留，可直接返回原会话。
        vm.branchCreatedUi?.takeIf { it.conversationId == conversationId }?.let { notice ->
            BranchCreatedBanner(
                notice = notice,
                onReturn = {
                    vm.returnToBranchSource()
                    onConversationChange(vm.currentConversationId)
                },
                onDismiss = { vm.dismissBranchCreated() },
            )
        }
        // 离线语音反馈（未下载模型 / 缺少麦克风权限 / 识别失败），带「去下载」一键打开模型弹层。
        voice.feedback?.let { feedback ->
            VoiceFeedbackBanner(
                feedback = feedback,
                onAction = { modelId ->
                    voiceSheetHighlight = modelId
                    showVoiceSheet = true
                },
                onDismiss = { voice.dismissFeedback() },
                horizontalPadding = VaporSize.ChatBarPadding,
            )
        }
        // 排队消息条（运行中继续输入的新消息）。
        if (vm.queuedMessages.isNotEmpty()) {
            ChatQueueStrip(
                queued = vm.queuedMessages,
                running = vm.isRunning,
                onSteer = { vm.sendQueuedNow(it) },
                onRecall = { vm.recallQueued(it) },
                onRemove = { vm.removeQueued(it) },
                modifier = Modifier.padding(
                    start = VaporSize.ChatBarPadding,
                    end = VaporSize.ChatBarPadding,
                    bottom = 6.dp,
                ),
            )
        }
        // 对话页同款输入区：模型胶囊 / 语音 / 附件 / 上下文球 / 发送与停止，全部直接复用 Composer。
        Composer(
            suggestion = null,
            draftKey = conversationId,
            personaName = vm.activePersona?.name,
            settings = vm.settings,
            running = vm.isRunning,
            stats = vm.contextStats,
            contextWindow = effectiveContextLength(vm.settings.activeModel),
            compacting = vm.compacting,
            canCompactContext = items.isNotEmpty() && !vm.isRunning && !vm.compacting,
            onCompactContext = { vm.compactCurrentContext() },
            onSelectModel = { providerId, modelId -> vm.selectModel(providerId, modelId) },
            onSelectEffort = { option -> vm.selectEffort(option.level.name) },
            onOpenAllModels = { showModelSheet = true },
            onSend = { vm.send(it) },
            onSendInterrupt = { vm.sendInterrupting(it) },
            onStop = { vm.stop() },
            onOpenSettings = onOpenVapor,
            attachments = vm.pendingAttachments,
            attachmentBusy = vm.attachmentBusy,
            onAttachUris = { uris -> vm.attachUris(uris) },
            onRemoveAttachment = { id -> vm.removePendingAttachment(id) },
            knowledgeEnabled = vm.settings.knowledge.enabled,
            selectedKnowledgeBaseIds = vm.selectedKnowledgeBaseIds,
            knowledgeRevision = vm.knowledgeRepository.revision.collectAsState().value,
            loadKnowledgeBases = { vm.knowledgeRepository.listAllBases() },
            onKnowledgeSelectionChange = { ids -> vm.setSelectedKnowledgeBases(ids) },
            queued = vm.queuedMessages,
            queueRecall = vm.queueRecall,
            onConsumeQueueRecall = { vm.consumeQueueRecall() },
            voice = voice,
            onOpenVoiceModels = { modelId ->
                voiceSheetHighlight = modelId
                showVoiceSheet = true
            },
            askQuestionActive = liveAskState != null,
            askDraftResetKey = askDraftResetKey,
            onSubmitAskText = submitAskCustomAnswer,
            editTarget = editingTarget,
            onCancelEdit = { editingItemId = null },
            onSubmitEdit = { text ->
                val targetId = editingItemId
                editingItemId = null
                if (targetId != null) vm.editUserMessage(targetId, text)
            },
        )
                }
            }
        }
        // 统一提示框（视觉能力 / 经验卡确认 / 错误提示等）只叠在这块聊天框上：与聊天框同宽、背景只压暗，
        // 不另开窗口、不铺满整屏，后面的应用界面保持原样。
        VaporPromptHost(vm)
    }

    if (showModelSheet) {
        AgentModelSheet(
            settings = vm.settings,
            onSelectModel = { providerId, modelId -> vm.selectModel(providerId, modelId) },
            onOpenProviders = {
                showModelSheet = false
                onOpenVapor()
            },
            onDismiss = { showModelSheet = false },
        )
    }
    if (showVoiceSheet) {
        VoiceModelSheet(
            voice = voice,
            highlightModelId = voiceSheetHighlight,
            onDismiss = {
                showVoiceSheet = false
                voiceSheetHighlight = null
            },
        )
    }
    // 视觉能力 / 重新生成 / 删除确认等提示统一走 VaporPromptHost，这里只保留工具审批。
}

/**
 * Home 舞台的底部面板：Vapor Logo + 聆听流光动画 + 对话页同款输入框。
 * 面板只占屏幕底部这一块，上面是用户原本的屏幕；面板底色跟随当前主题背景（壁纸 / 动态渐变 / 纯色画布）
 * 并叠页面底色层（随外观「底色透明度」透出壁纸），与主界面各页面同一套画法。
 */
@Composable
private fun HelperHomeDock(
    vm: ChatViewModel,
    voice: VoiceController,
    autoListenOnShow: Boolean,
    autoFocusOnShow: Boolean,
    ocrBusy: Boolean,
    appearance: AppearanceSettings,
    onSend: (String) -> Unit,
    onOpenSessions: () -> Unit,
    onOpenVapor: () -> Unit,
    onFlashMemory: () -> Unit,
    onOpenOcr: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(topStart = HelperSheetRadius, topEnd = HelperSheetRadius)
    var showModelSheet by remember { mutableStateOf(false) }
    var showVoiceSheet by remember { mutableStateOf(false) }
    var voiceSheetHighlight by remember { mutableStateOf<String?>(null) }
    var voiceCancelArmed by remember { mutableStateOf(false) }
    val logoState = when {
        ocrBusy -> VaporLogoState.Searching
        voice.recording -> VaporLogoState.Searching
        voice.transcribing || voice.correcting -> VaporLogoState.Thinking
        else -> VaporLogoState.Afk
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, VaporColors.GlassBorder, shape)
            // 面板区域吃掉点击：点面板里的空白处不穿透到下面的「点空白关闭」层。
            .vaporClickable(rememberVaporInteractionSource(), onClick = {}),
    ) {
        // 面板底色 = 当前主题背景（壁纸 / 动态渐变 / 纯色画布）+ 页面底色层（随「底色透明度」透出壁纸）。
        VaporPageBackdrop(appearance = appearance, modifier = Modifier.matchParentSize())
        Box(modifier = Modifier.matchParentSize().background(VaporColors.Surface))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
        // 顶部一行：左侧 Vapor Logo + 聆听时的流光声波与状态文案，右侧历史会话入口。
        HelperListeningHeader(
            voice = voice,
            logoState = logoState,
            ocrBusy = ocrBusy,
            cancelArmed = voiceCancelArmed,
            onOpenSessions = onOpenSessions,
            onFlashMemory = onFlashMemory,
            onOpenOcr = onOpenOcr,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 22.dp, end = 16.dp, top = 12.dp),
        )
        // 离线语音反馈（未下载模型 / 缺少麦克风权限 / 识别失败），带「去下载」一键打开模型弹层。
        voice.feedback?.let { feedback ->
            VoiceFeedbackBanner(
                feedback = feedback,
                onAction = { modelId ->
                    voiceSheetHighlight = modelId
                    showVoiceSheet = true
                },
                onDismiss = { voice.dismissFeedback() },
                horizontalPadding = VaporSize.ChatBarPadding,
            )
        }
        // 对话页同款输入框：模型胶囊 / 语音 / 附件 / 知识库 / 上下文球 / 发送与停止，逻辑与对话页完全一致。
        Composer(
            suggestion = null,
            draftKey = HELPER_HOME_DRAFT_KEY,
            personaName = vm.activePersona?.name,
            settings = vm.settings,
            running = false,
            stats = vm.contextStats,
            contextWindow = effectiveContextLength(vm.settings.activeModel),
            compacting = false,
            canCompactContext = false,
            onCompactContext = {},
            onSelectModel = { providerId, modelId -> vm.selectModel(providerId, modelId) },
            onSelectEffort = { option -> vm.selectEffort(option.level.name) },
            onOpenAllModels = { showModelSheet = true },
            onSend = onSend,
            onSendInterrupt = onSend,
            onStop = {},
            onOpenSettings = onOpenVapor,
            attachments = vm.pendingAttachments,
            attachmentBusy = vm.attachmentBusy,
            onAttachUris = { uris -> vm.attachUris(uris) },
            onRemoveAttachment = { id -> vm.removePendingAttachment(id) },
            knowledgeEnabled = vm.settings.knowledge.enabled,
            selectedKnowledgeBaseIds = vm.selectedKnowledgeBaseIds,
            knowledgeRevision = vm.knowledgeRepository.revision.collectAsState().value,
            loadKnowledgeBases = { vm.knowledgeRepository.listAllBases() },
            onKnowledgeSelectionChange = { ids -> vm.setSelectedKnowledgeBases(ids) },
            queued = emptyList(),
            queueRecall = null,
            onConsumeQueueRecall = {},
            voice = voice,
            onOpenVoiceModels = { modelId ->
                voiceSheetHighlight = modelId
                showVoiceSheet = true
            },
            skills = remember(vm.skillsRevision) { vm.skillInfos() },
            selectedSkills = vm.selectedSkills,
            onToggleSkill = { name -> vm.toggleSkillSelection(name) },
            onClearSkills = { vm.clearSelectedSkills() },
            onVoiceCancelArmedChange = { voiceCancelArmed = it },
            autoListenOnShow = autoListenOnShow,
            autoFocusOnShow = autoFocusOnShow,
        )
        }
    }

    if (showModelSheet) {
        AgentModelSheet(
            settings = vm.settings,
            onSelectModel = { providerId, modelId -> vm.selectModel(providerId, modelId) },
            onOpenProviders = {
                showModelSheet = false
                onOpenVapor()
            },
            onDismiss = { showModelSheet = false },
        )
    }
    if (showVoiceSheet) {
        VoiceModelSheet(
            voice = voice,
            highlightModelId = voiceSheetHighlight,
            onDismiss = {
                showVoiceSheet = false
                voiceSheetHighlight = null
            },
        )
    }
}

/** 聆听 / 识别阶段的状态文案（给流光声波右侧用）。 */
private fun helperVoiceStatusText(voice: VoiceController, cancelArmed: Boolean): String {
    val seconds = (voice.elapsedMs / 1000).coerceAtLeast(0)
    val clock = "%d:%02d".format(seconds / 60, seconds % 60)
    return when {
        cancelArmed -> "松开取消"
        voice.recording -> "正在聆听 $clock"
        voice.transcribing && voice.streaming -> "正在收尾…"
        voice.transcribing -> "正在识别…"
        voice.correcting -> "正在校正识别结果…"
        else -> ""
    }
}

/**
 * 小帮手底部面板顶部的一行：左侧是 Vapor Logo（随实时音量呼吸，聆听时切到搜索动画）+ 接听聆听的流光声波与状态文案；
 * 右侧固定是「会话」按钮（打开历史会话浮窗）。空闲时左侧只显示 Logo，右侧按钮始终可点。
 */
@Composable
private fun HelperListeningHeader(
    voice: VoiceController,
    logoState: VaporLogoState,
    ocrBusy: Boolean,
    cancelArmed: Boolean,
    onOpenSessions: () -> Unit,
    onFlashMemory: () -> Unit,
    onOpenOcr: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val busy = voice.recording || voice.transcribing || voice.correcting
    val level = if (voice.recording) voice.level.coerceIn(0f, 1f) else 0f
    val smoothLevel by animateFloatAsState(
        targetValue = level,
        animationSpec = tween(durationMillis = 90, easing = LinearEasing),
        label = "helperListenLevel",
    )
    // Logo 主色与主程序一致（浅色跟随强调色、深色墨白）；取消手势时转警告红。
    val tint = if (cancelArmed) VaporColors.Error else VaporColors.LogoAccent
    val liveScale = if (cancelArmed) 0.92f else 1f + smoothLevel * 0.18f
    val energy = when {
        voice.recording -> 0.28f + 0.72f * smoothLevel
        voice.transcribing || voice.correcting -> 0.42f
        else -> 0f
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .graphicsLayer {
                    scaleX = liveScale
                    scaleY = liveScale
                },
            contentAlignment = Alignment.Center,
        ) {
            // 聆听时的柔光光晕：随实时音量明暗变化（与对话页语音聆听层的 Logo 同款风格）。
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (energy > 0f) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.minDimension * 0.8f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                tint.copy(alpha = (0.44f * energy).coerceIn(0f, 0.60f)),
                                Color.White.copy(alpha = (0.16f * energy).coerceIn(0f, 0.28f)),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = radius,
                        ),
                        radius = radius,
                        center = center,
                    )
                }
            }
            VaporLogo(
                modifier = Modifier.size(38.dp),
                state = logoState,
                playing = true,
                tint = tint,
                contentDescription = VaporI18n.localize("Vapor 小帮手"),
            )
        }
        // 接听聆听的流光声波 + 状态文案：只在语音忙的时候出现，固定在左侧（与 Logo 连成一组）；
        // 正在识屏时同一位置换成「正在识屏」+ 三个点跳动动画；空闲时这一块仍占满中间剩余宽度，把右侧按钮顶到最右边。
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            // 外层是 Row（RowScope 也有同名的 AnimatedVisibility 扩展），这里显式调用顶层版本。
            androidx.compose.animation.AnimatedVisibility(
                visible = ocrBusy,
                enter = fadeIn(tween(VaporMotion.DurationSymbol)),
                exit = fadeOut(tween(VaporMotion.DurationControl)),
            ) {
                HelperOcrBusyStatus()
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = busy && !ocrBusy,
                enter = fadeIn(tween(VaporMotion.DurationSymbol)),
                exit = fadeOut(tween(VaporMotion.DurationControl)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    VoiceGlowWave(
                        modifier = Modifier.weight(1f).height(30.dp),
                        active = true,
                    )
                    VaporText(
                        text = helperVoiceStatusText(voice, cancelArmed),
                        style = VaporType.Caption.copy(
                            fontSize = 13.sp,
                            lineHeight = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = if (cancelArmed) VaporColors.Error else VaporColors.OnSurface,
                        maxLines = 1,
                    )
                }
            }
        }
        // 右侧：历史会话入口——点一下从屏幕底部滑出历史会话浮窗。
        HelperSessionButton(onClick = onOpenSessions)
        // 最右上角：闪记——点一下收起小帮手，随后截屏本屏并自动存入闪记。
        HelperFlashButton(onClick = onFlashMemory)
        HelperOcrButton(onClick = onOpenOcr)
    }
}

/** Home 面板右上角的「闪记」入口：闪电图标 +「闪记」文字；点一下收起小帮手并截屏本屏。 */
@Composable
private fun HelperFlashButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    Row(
        modifier = modifier
            .height(32.dp)
            .clip(shape)
            .background(VaporColors.SurfaceContainerHighest.copy(alpha = 0.72f))
            .border(1.dp, VaporColors.ComposerBorder, shape)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        VaporIcon(
            imageVector = VaporIcons.Flash,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = VaporColors.Primary,
        )
        VaporText(
            text = "闪记",
            style = VaporType.Chip.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

/** Home 面板右上角的历史会话入口：时钟图标 +「会话」文字的小按钮。 */
@Composable
private fun HelperSessionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    Row(
        modifier = modifier
            .height(32.dp)
            .clip(shape)
            .background(VaporColors.SurfaceContainerHighest.copy(alpha = 0.72f))
            .border(1.dp, VaporColors.ComposerBorder, shape)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        VaporIcon(
            imageVector = VaporIcons.History,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = VaporColors.OnSurfaceVariant,
        )
        VaporText(
            text = "会话",
            style = VaporType.Chip.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * 历史会话浮窗：从屏幕底部滑出的一整块圆角面板（顶部 18dp 圆角，与底部面板同档）。
 * 列表顺序与主界面一致（置顶优先、其余按最近活跃倒序）；点某一条后由调用方切到该会话并进入对话面板继续聊。
 * 点遮罩 / 右上角关闭 / 返回键只收起浮窗本身，不收起小帮手。
 */
@Composable
private fun HelperSessionSheet(
    conversations: List<Conversation>,
    restoreDone: Boolean,
    runningIds: Set<String>,
    appearance: AppearanceSettings,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(topStart = HelperSheetRadius, topEnd = HelperSheetRadius)
    val ordered = remember(conversations) {
        conversations.sortedWith(
            compareByDescending<Conversation> { it.pinned }.thenByDescending { it.updatedAt },
        )
    }
    // 会话列表向上拓展：上限放到屏幕的 86%，窗口背景随之一起长上去，不再只占底部一小截。
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.86f).dp
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .clip(shape)
            .border(1.dp, VaporColors.GlassBorder, shape)
            // 面板区域吃掉点击：点面板空白处不穿透到下面的遮罩 / 点空白关闭层。
            .vaporClickable(rememberVaporInteractionSource(), onClick = {}),
    ) {
        // 面板底色同样跟随当前主题背景（壁纸 / 动态渐变 / 纯色画布）+ 页面底色层。
        VaporPageBackdrop(appearance = appearance, modifier = Modifier.matchParentSize())
        Box(modifier = Modifier.matchParentSize().background(VaporColors.Surface))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
        // 顶部抓手条（与全局底部弹层同款）。
        Box(
            modifier = Modifier
                .padding(top = 10.dp, bottom = 6.dp)
                .align(Alignment.CenterHorizontally)
                .size(width = 48.dp, height = 4.dp)
                .background(VaporColors.Outline, VaporCorners.Soft),
        )
        // 标题行：标题 + 副标题 + 右侧关闭按钮。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                VaporText(text = "历史会话", style = VaporType.SheetTitle, maxLines = 1)
                VaporText(
                    text = when {
                        ordered.isNotEmpty() -> "点一条会话继续聊"
                        restoreDone -> "还没有历史会话"
                        else -> "正在加载会话…"
                    },
                    modifier = Modifier.padding(top = 2.dp),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
            }
            VaporIconButton(
                icon = VaporIcons.Close,
                contentDescription = VaporI18n.localize("关闭会话列表"),
                onClick = onDismiss,
                buttonSize = 40.dp,
                iconSize = 20.dp,
                tint = VaporColors.OnSurfaceVariant,
            )
        }
        when {
            ordered.isNotEmpty() -> LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
            ) {
                itemsIndexed(ordered, key = { _, item -> item.id }) { index, conversation ->
                    HelperSessionRow(
                        conversation = conversation,
                        running = conversation.id in runningIds,
                        onClick = { onPick(conversation.id) },
                    )
                    if (index < ordered.lastIndex) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .height(1.dp)
                                .background(VaporColors.GlassBorder.copy(alpha = 0.6f)),
                        )
                    }
                }
            }
            !restoreDone -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 36.dp),
                contentAlignment = Alignment.Center,
            ) {
                VaporText(
                    text = "正在加载会话…",
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
            else -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 36.dp),
                contentAlignment = Alignment.Center,
            ) {
                VaporText(
                    text = "还没有历史会话",
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
        }
    }
}

/** 历史会话浮窗里的一行：标题 + 置顶点 + 时间，下面一行是内容预览（运行中的会话显示「正在执行任务…」）。 */
@Composable
private fun HelperSessionRow(
    conversation: Conversation,
    running: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    val preview = conversation.displayPreview().ifBlank { "还没有消息" }
    val timeLabel = remember(conversation.updatedAt) { helperConversationTimeLabel(conversation.updatedAt) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .vaporPressOverlay(interaction, color = VaporColors.StateOverlayHover)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 11.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            VaporText(
                text = conversation.title,
                modifier = Modifier.weight(1f),
                style = VaporType.BodySmall.copy(
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (conversation.pinned) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.Primary),
                )
            }
            if (timeLabel.isNotEmpty()) {
                VaporText(
                    text = timeLabel,
                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            }
        }
        Row(
            modifier = Modifier.padding(top = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (running) {
                VaporText(
                    text = "正在执行任务…",
                    modifier = Modifier.weight(1f),
                    style = VaporType.Caption.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = VaporColors.Primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                VaporText(
                    text = preview,
                    modifier = Modifier.weight(1f),
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 历史会话行右侧的时间：与主界面会话列表一致（今天显示时分、昨天、月日 / 年月日）。 */
private fun helperConversationTimeLabel(timestampMillis: Long): String {
    if (timestampMillis <= 0L) return ""
    val now = Calendar.getInstance()
    val target = Calendar.getInstance().apply { timeInMillis = timestampMillis }
    fun sameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.ERA) == b.get(Calendar.ERA) &&
            a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    val yesterday = Calendar.getInstance().apply { timeInMillis = now.timeInMillis - 24L * 60 * 60 * 1000 }
    return when {
        sameDay(target, now) -> "%02d:%02d".format(target.get(Calendar.HOUR_OF_DAY), target.get(Calendar.MINUTE))
        sameDay(target, yesterday) -> "昨天"
        now.get(Calendar.YEAR) == target.get(Calendar.YEAR) ->
            "${target.get(Calendar.MONTH) + 1}月${target.get(Calendar.DAY_OF_MONTH)}日"
        else -> "${target.get(Calendar.YEAR)}/${target.get(Calendar.MONTH) + 1}/${target.get(Calendar.DAY_OF_MONTH)}"
    }
}

/** Chat 面板左上角的返回：返回箭头 + 「Vapor」字样（点一下收起小帮手，回到用户原本的界面）。 */
@Composable
private fun VaporBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .height(VaporSize.BarHeight)
            .clip(VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(start = 8.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        VaporIcon(
            imageVector = VaporIcons.Back,
            contentDescription = VaporI18n.localize("返回 Vapor"),
            modifier = Modifier.size(22.dp),
            tint = VaporColors.OnSurface,
        )
        VaporText(
            text = "Vapor",
            style = VaporType.BarTitle,
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

