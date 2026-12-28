// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.pencilcore.vapor.android.LowSdkPolicy
import studio.unl.vapor.assistant.EXTRA_OPEN_CHAT
import studio.unl.vapor.assistant.EXTRA_SYSTEM_HELPER_PROMPT
import studio.unl.vapor.chat.LocalChatLeadingRatio
import studio.unl.vapor.chat.SharedPayload
import studio.unl.vapor.chat.parseSharedPayload
import androidx.compose.runtime.collectAsState
import studio.unl.vapor.home.HomeSidebar
import studio.unl.vapor.home.HomeUiState
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEffects
import studio.unl.vapor.ui.components.VaporPageHost
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporPalette
import studio.unl.vapor.ui.theme.colorSchemeFor
import studio.unl.vapor.ui.vaporIsTwoPane
import studio.unl.vapor.ui.vaporSidebarWidth
import studio.unl.vapor.work.LocalThinkingDisplay
import studio.unl.vapor.workspace.LINUX_FILES_DEFAULT_PATH
import studio.unl.vapor.workspace.LinuxFilesScreen
import studio.unl.vapor.workspace.VaporPage
import studio.unl.vapor.workspace.VaporPagerState

private const val EXTRA_OPEN_MEMORY = "open_memory"
/** 底部「闪记已保存 · 点击查看」胶囊带过来的闪记 id：回到库页后重新置为待打开，自动落到闪记页签并打开它的详情。 */
private const val EXTRA_OPEN_FLASH_ID = "open_flash_id"
/** 启动时直接落到设置页指定分区（如 linux → Linux 工具环境），供快捷入口 / adb 调试使用。 */
private const val EXTRA_OPEN_SETTINGS_SECTION = "open_settings_section"
/** adb 调试用：冷启动时自动继续 Linux 沙盒的下载/安装流程（已就绪时无效果）。 */
private const val EXTRA_LINUX_AUTO_INSTALL = "linux_auto_install"
private const val REQ_LOCAL_NETWORK = 0x4C4E

class MainActivity : ComponentActivity() {
    companion object {
        /** 悬浮球点按放大虚拟屏时带给 MainActivity 的请求：直接切到虚拟屏页。 */
        const val EXTRA_OPEN_VIRTUAL_SCREEN = "open_virtual_screen"
        /** 任务完成通知点击后带给 MainActivity 的请求：直接切到对应会话看结果。 */
        const val EXTRA_OPEN_CONVERSATION = "open_conversation_id"
    }

    private var chatViewModel: ChatViewModel? = null

    /** 打开记忆库页的请求计数（悬浮提示点击 / Intent extra 触发）；单栏走主界面「库」分页，双栏走右栏「库」页。 */
    private var startDepth by mutableIntStateOf(0)
    private var openMemoryTick by mutableIntStateOf(0)
    /** 「闪记已保存 · 点击查看」胶囊带过来的闪记 id。 */
    private var openFlashId by mutableStateOf<String?>(null)
    /** 系统小帮手（默认助理唤起界面）交过来的提问与请求计数。 */
    private var helperPrompt by mutableStateOf<String?>(null)
    private var helperPromptTick by mutableIntStateOf(0)
    /** 系统分享（ACTION_SEND / ACTION_SEND_MULTIPLE）交过来的文件与文字，等界面恢复完成后导入输入区。 */
    private var sharedPayload by mutableStateOf(SharedPayload())
    private var shareTick by mutableIntStateOf(0)
    /** 系统小帮手浮层点「在 Vapor 中打开」：直接进对话页看当前会话（不回到会话列表）。 */
    private var openChatTick by mutableIntStateOf(0)
    /** 任务完成通知携带的会话 id：打开对话页后切到这条会话。 */
    private var openConversationId by mutableStateOf<String?>(null)
    /** 悬浮球点按放大虚拟屏：把主界面切到顶层并翻到虚拟屏页。 */
    private var openVirtualTick by mutableIntStateOf(0)
    /** 启动 / 复用 Activity 时直接落到设置页某个分区（如 linux → Linux 工具环境）。 */
    private var openSettingsSection by mutableStateOf<String?>(null)
    private var openSettingsTick by mutableIntStateOf(0)
    /** 每次回到前台递增：确保系统小帮手 / 虚拟屏接管等独立 Activity 改过全局调色板后，主界面重新同步主题。 */
    private var foregroundTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        StartupPerf.start("MainActivity.onCreate")
        super.onCreate(savedInstanceState)
        runCatching { studio.unl.vapor.call.CallMode.install(application) }
        // 冷启动窗口底色跟随已保存的主题，避免浅色模式下先闪一帧黑底。
        runCatching {
            val saved = AppearanceStore(this).load()
            val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val light = saved.effectiveLight(systemDark)
            // 纯色背景时窗口底色直接用当前深浅模式的纯色，避免冷启动 / 转场时闪一下默认画布色。
            val bg = saved.background(light).solidColorArgb?.let { 0xFF000000.toInt() or it }
                ?: if (light) 0xFFF5F5F3.toInt() else 0xFF111111.toInt()
            window.setBackgroundDrawable(ColorDrawable(bg))
        }
        // Android 17 起本地网络（本机 / 局域网模型服务）需要运行时权限；未授予时请求一次。
        if (Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), REQ_LOCAL_NETWORK)
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_MEMORY, false) == true) {
            openMemoryTick = 1
            openFlashId = intent.getStringExtra(EXTRA_OPEN_FLASH_ID)?.takeIf { it.isNotBlank() }
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_CHAT, false) == true) {
            openChatTick = 1
            openConversationId = intent.getStringExtra(EXTRA_OPEN_CONVERSATION)?.takeIf { it.isNotBlank() }
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_VIRTUAL_SCREEN, false) == true) openVirtualTick = 1
        intent?.getStringExtra(EXTRA_OPEN_SETTINGS_SECTION)?.takeIf { it.isNotBlank() }?.let { openSettingsSection = it }
        if (intent?.getBooleanExtra(EXTRA_LINUX_AUTO_INSTALL, false) == true) {
            studio.unl.vapor.workspace.linux.LinuxSandboxController.get(applicationContext).startInstall()
        }
        intent?.getStringExtra(EXTRA_SYSTEM_HELPER_PROMPT)?.takeIf { it.isNotBlank() }?.let { prompt ->
            helperPrompt = prompt
            helperPromptTick = 1
        }
        // 系统分享进来的文件 / 文字：只在全新启动（savedInstanceState == null）时读取；
        // 界面重建（换语言、字体缩放等）沿用进程内 ViewModel 里已导入的状态，不重复导入同一份分享。
        if (savedInstanceState == null) {
            val shared = intent?.parseSharedPayload()
            if (shared != null && !shared.isEmpty) {
                sharedPayload = shared
                shareTick = 1
            }
        }
        setContent {
            // 主界面与系统小帮手共用进程内同一个 ChatViewModel：浮层里正在跑的回答切到主界面后不会中断。
            val vm: ChatViewModel = remember { (application as VaporApplication).chatViewModel() }
            chatViewModel = vm
            VaporApp(
                vm,
                startDepth = startDepth,
                openMemoryTick = openMemoryTick,
                openFlashId = openFlashId,
                helperPrompt = helperPrompt,
                helperPromptTick = helperPromptTick,
                sharedPayload = sharedPayload,
                shareTick = shareTick,
                openChatTick = openChatTick,
                openConversationId = openConversationId,
                openVirtualTick = openVirtualTick,
                openSettingsSection = openSettingsSection,
                openSettingsTick = openSettingsTick,
                resumeTick = foregroundTick,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        foregroundTick++
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_MEMORY, false)) {
            openFlashId = intent.getStringExtra(EXTRA_OPEN_FLASH_ID)?.takeIf { it.isNotBlank() }
            openMemoryTick++
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_CHAT, false)) {
            openChatTick++
            openConversationId = intent.getStringExtra(EXTRA_OPEN_CONVERSATION)?.takeIf { it.isNotBlank() }
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_VIRTUAL_SCREEN, false)) openVirtualTick++
        intent.getStringExtra(EXTRA_OPEN_SETTINGS_SECTION)?.takeIf { it.isNotBlank() }?.let { section ->
            openSettingsSection = section
            openSettingsTick++
        }
        intent.getStringExtra(EXTRA_SYSTEM_HELPER_PROMPT)?.takeIf { it.isNotBlank() }?.let { prompt ->
            helperPrompt = prompt
            helperPromptTick++
        }
        // 复用已存在的界面时收到新的系统分享：交给根界面按最新一份内容导入。
        val shared = intent.parseSharedPayload()
        if (!shared.isEmpty) {
            sharedPayload = shared
            shareTick++
        }
    }

    override fun onStart() {
        super.onStart()
        chatViewModel?.onAppForeground()
    }

    override fun onStop() {
        super.onStop()
        chatViewModel?.onAppBackground()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        chatViewModel?.onTrimMemoryLevel(level)
    }
}

@Composable
fun VaporApp(
    viewModel: ChatViewModel,
    startDepth: Int = 0,
    openMemoryTick: Int = 0,
    openFlashId: String? = null,
    helperPrompt: String? = null,
    helperPromptTick: Int = 0,
    sharedPayload: SharedPayload = SharedPayload(),
    shareTick: Int = 0,
    openChatTick: Int = 0,
    openConversationId: String? = null,
    openVirtualTick: Int = 0,
    openSettingsSection: String? = null,
    openSettingsTick: Int = 0,
    resumeTick: Int = 0,
) {
    // 0 = 对话页，1 = 设置页，2 = 编排页，3 = 记忆库页，4 = 用量统计页；层级越深，进场从右侧滑入。
    val extraSettingsDepth = remember(openSettingsSection) { openSettingsSection?.let { settingsDepthForSection(it) } }
    var depth by remember { mutableIntStateOf(if (extraSettingsDepth != null) 1 else startDepth) }
    // 打开设置页时先落到的层级：0 = 设置首页，1 = 提供商列表（主界面侧栏「提供商」直达）。
    var settingsInitialDepth by remember { mutableIntStateOf(extraSettingsDepth ?: 0) }
    // 用量统计页的返回目标：从设置进入回设置，从对话或应用内导航进入回对话。
    var usageReturnDepth by remember { mutableIntStateOf(0) }
    val appearance = viewModel.appearance
    // 明暗模式：深色 / 浅色 / 跟随系统（系统深浅色由 isSystemInDarkTheme 读取）。
    val systemInDark = isSystemInDarkTheme()
    // 明暗令牌：只由主题模式 / 系统深浅决定；纯色背景只替换页面底色，不切换深浅模式。
    val isLight = appearance.effectiveLight(systemInDark)
    val haptic = viewModel.haptic
    // 三页横向翻页状态（虚拟屏页 / 对话页 / 工作台页），默认停在对话页；放在顶层，进设置等页面再返回时保持原来停在哪一页。
    // 低版本 Android（API < 34）没有后台虚拟屏：翻页区间收窄为 对话页 ⇄ 工作台页，向右滑不会再滑出空白的虚拟屏页。
    val pager = remember {
        VaporPagerState(
            minPage = if (LowSdkPolicy.supportsVirtualDisplay) VaporPage.VIRTUAL else VaporPage.CHAT,
        )
    }
    // 主界面（会话列表，没有虚拟屏）是否在最上层：默认进来先看到主界面，点某个对话进对话页，对话页顶栏左上角返回这里。
    var mainListOpen by remember { mutableStateOf(true) }
    // 宽屏双栏预判：在进入 VaporDisplayScale 之前先用「窗口宽度 dp ÷ 界面缩放」估算（只是给壁纸人格这类早期派生值用；
    // 真正的布局判断在下面 VaporDisplayScale 里按实际可用宽度 maxWidth 算，两者口径一致）。
    val twoPaneByConfig = vaporIsTwoPane(
        (LocalConfiguration.current.screenWidthDp / effectiveUiScale(appearance.uiScale)).dp,
    )
    // 背景按人格切换：主界面 / 新对话首屏看「新对话待选人格」（与顶栏人格入口一致），对话页看当前会话绑定的人格；
    // 该人格单独设置过背景就用它的（深色 / 浅色各取对应一套），没设置过就回落到全局外观背景。
    // 用 derivedStateOf 收窄到「人格 id 变了才失效」，避免对话 / 消息状态变化带着整棵根组合重组。
    // 双栏时左侧会话栏常驻，右栏停在空的新建页才算「看主界面（待选人格）」。
    val backgroundPersonaId by remember(twoPaneByConfig) {
        derivedStateOf {
            val mainVisible = if (twoPaneByConfig) viewModel.currentConversationId.isEmpty() else mainListOpen
            if (mainVisible) {
                viewModel.pendingPersonaId
            } else {
                viewModel.personaForConversation(viewModel.currentConversationId)?.id.orEmpty()
            }
        }
    }
    val personaBackground = PersonaBackgrounds.backgroundFor(backgroundPersonaId)
    // 当前生效的一整套背景配置（人格专属背景优先，其次全局外观背景）。
    val activeBackground = personaBackground?.background(isLight) ?: appearance.background(isLight)
    // 把当前生效背景套进外观配置：根壁纸、自动强调色都按它来；设置页里编辑的仍是全局 appearance。
    val activeAppearance = remember(appearance, personaBackground, isLight) {
        val personaModeBackground = personaBackground?.background(isLight)
        if (personaModeBackground != null) appearance.withBackground(isLight, personaModeBackground) else appearance
    }
    // Linux 沙盒文件管理页（工作台 Linux 终端右上角进入的二级页）：状态放在应用根层统一承载。
    // 离开「工作台全屏终端」上下文（模型导航切页 / 回到主界面 / 终端收起）时自动退出，
    // 避免返回键被已经看不见的页面截走、下次回到工作台又莫名弹出；同时记住上次浏览的目录，重进从这里继续。
    var linuxFilesOpen by rememberSaveable { mutableStateOf(false) }
    var linuxFilesLastPath by rememberSaveable { mutableStateOf(LINUX_FILES_DEFAULT_PATH) }
    // 「Linux 文件页是否有效」依赖双栏判断（见下面 BoxWithConstraints 里的 linuxFilesAllowed），在布局处统一计算。

    // 记忆库悬浮提示点击 / Intent extra 的导航在下面 BoxWithConstraints 里（需要知道单栏 / 双栏）。

    // 复用已存在的界面时（onNewIntent）走与应用内导航相同的导航通道，直接打开设置页的指定分区。
    LaunchedEffect(openSettingsTick) {
        val section = openSettingsSection
        if (openSettingsTick > 0 && !section.isNullOrBlank()) {
            viewModel.navigateSelf("settings", section)
        }
    }

    // 系统小帮手浮层点「在 Vapor 中打开」/ 任务完成通知：回到对话页，直接显示对应的会话。
    LaunchedEffect(openChatTick, viewModel.restoreDone) {
        if (openChatTick > 0) {
            depth = 0
            mainListOpen = false
            pager.jumpToChat()
            val target = openConversationId
            if (!target.isNullOrBlank() && viewModel.restoreDone && viewModel.conversations.any { it.id == target }) {
                viewModel.selectConversation(target)
            }
        }
    }

    // 悬浮球点按放大虚拟屏：回到最顶层并直接翻到虚拟屏页（由虚拟屏页显示全屏接管画面）。
    LaunchedEffect(openVirtualTick) {
        if (openVirtualTick > 0) {
            depth = 0
            mainListOpen = false
            pager.openVirtual()
        }
    }

    // 系统小帮手交过来的提问：等本地会话恢复完，回到对话页、开一个新会话并自动发送。
    LaunchedEffect(helperPromptTick, viewModel.restoreDone) {
        val prompt = helperPrompt ?: return@LaunchedEffect
        if (!viewModel.restoreDone) return@LaunchedEffect
        depth = 0
        mainListOpen = false
        pager.jumpToChat()
        viewModel.startSystemHelperTurn(prompt)
    }

    // 系统分享（ACTION_SEND / ACTION_SEND_MULTIPLE）：等本地会话恢复完，回到对话页，
    // 分享的文件导入输入区待发送、分享的文字回填输入框，由用户确认后手动发送。
    LaunchedEffect(shareTick, viewModel.restoreDone) {
        if (shareTick <= 0 || !viewModel.restoreDone || sharedPayload.isEmpty) return@LaunchedEffect
        depth = 0
        mainListOpen = false
        linuxFilesOpen = false
        pager.jumpToChat()
        viewModel.acceptSharedContent(sharedPayload.uris, sharedPayload.text)
    }

    // 应用内导航请求（模型不提供切页能力）：顶层页面在此切换，分区由对应页面自行消费。
    // 这个 effect 以及「当前页面」上报都在下面 BoxWithConstraints 里：双栏时「回到主界面」不再切 mainListOpen，而是让右栏回对话。
    val navigation = viewModel.navigation
    val appearanceNav = navigation?.takeIf { it.target == "settings" }

    // 当前生效强调色：预设 / 自定义色盘取色 / 自动跟随背景（渐变取主色、图片采样取主色调）；浅色模式自动压成可读墨色。
    val resolvedAccent = rememberResolvedAccent(activeAppearance, isLight)
    // 桌面图标底色是否跟随强调色（外观设置可关）：开启时按原始强调色选图标版本（近白 / 无彩回落默认蓝），
    // 关闭时固定使用默认蓝色图标。通过 activity-alias 切换，状态没变时是幂等的空操作；
    // 若当前还是安装时默认启用的引导入口，切换会等应用退到后台再执行，改主题色不会被踢回桌面（见 VaporAppIcon）。
    val rawAccent = rememberRawAccent(activeAppearance, isLight)
    // 浏览器起始页图案等淡化装饰用强调色：保留所选强调色的原始色相，不做浅色压暗（近白回落默认蓝）。
    val patternAccent = remember(rawAccent, isLight) { patternAccentFor(rawAccent, isLight) }
    val iconFollowsAccent = appearance.iconFollowsAccent
    val appIcon = remember(rawAccent, iconFollowsAccent) {
        if (iconFollowsAccent) VaporAppIcon.variantFor(rawAccent) else VaporAppIcon.DEFAULT
    }
    val appIconContext = LocalContext.current.applicationContext
    LaunchedEffect(appIcon) { VaporAppIcon.apply(appIconContext, appIcon) }
    // 纯色背景：非空时替换调色板的页面底色画布，但不改变深浅令牌。
    val solidCanvas = activeBackground.solidColorArgb?.let { Color(0xFF000000L or it.toLong()) }
    // 画布实际平均亮度：浅色模式下背景较深（深色纯色 / 深色渐变 / 透出较多的深色壁纸）时，回答正文自动改用亮墨。
    val canvasBackdropLuminance = rememberCanvasBackdropLuminance(activeBackground, isLight)
    // 外观设置对应的调色板：只在生效强调色 / 当前模式背景 / 明暗模式真的变化时重算。
    val palette = remember(
        resolvedAccent, patternAccent, activeBackground, isLight, resumeTick, canvasBackdropLuminance,
    ) {
        VaporPalette(
            accent = resolvedAccent,
            patternAccent = patternAccent,
            surfaceAlpha = activeBackground.surfaceAlpha(),
            isLight = isLight,
            canvas = solidCanvas,
            backdropLuminance = canvasBackdropLuminance,
        )
    }
    // 调色板同步放到组合提交之后（SideEffect），不在组合期直接写全局快照状态：
    // 组合中写状态会让所有读色的页面在同一帧里连环失效重排，换色时会明显卡顿甚至卡死。
    SideEffect { VaporColors.applyPalette(palette) }

    // 状态栏 / 导航栏图标颜色跟随明暗：浅色底用深色图标，深色底用浅色图标。
    val activityWindow = (LocalContext.current as? Activity)?.window
    SideEffect {
        val window = activityWindow ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = isLight
        controller.isAppearanceLightNavigationBars = isLight
        // Android 15+ 已强制边到边、系统栏由页面内容垫底；更早版本系统栏本身不透明，显式染成页面底色，
        // 避免浅色模式下深色图标压在默认的黑色状态栏 / 导航栏上。
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = VaporColors.SurfaceOpaque.toArgb()
            window.navigationBarColor = VaporColors.SurfaceOpaque.toArgb()
        }
    }

    // 实时模糊总开关：手动禁用或处于省电档（省电策略 / 系统省电模式）且开了「省电模式下自动禁用」时
    // 关闭全部边缘/毛玻璃/壁纸模糊；具体档位由省电策略按当前电量与充电状态实时求值。
    val powerLevel = rememberPowerLevel(viewModel.settings.powerSave)
    val powerSaveActive = powerLevel != PowerLevel.NORMAL
    val blurEnabled = !appearance.disableBlur && !(appearance.disableBlurInPowerSave && powerSaveActive)
    SideEffect {
        VaporEffects.blurEnabled = blurEnabled
        VaporEffects.powerSaveLevel = powerLevel
    }

    // ColorScheme 每次调用都会新建实例；按调色板 remember，避免每次重组都换掉静态 CompositionLocal 触发整棵树重排。
    val colorScheme = remember(palette) { colorSchemeFor(palette) }

    // 聊天区统一行距比例由「设置 → 聊天行距」决定，所有聊天文字按同一比例缩放行高。
    val chatLeadingRatio = appearance.chatLineHeight / CHAT_BASE_FONT_SP
    MaterialTheme(colorScheme = colorScheme) {
        // 界面缩放（整体）+ 字体大小（仅文字）：在根组合处覆写密度，所有页面、弹层一起生效。
        VaporDisplayScale(uiScale = appearance.uiScale, fontScale = appearance.fontScale) {
        CompositionLocalProvider(
            LocalChatLeadingRatio provides chatLeadingRatio,
            // 思考过程默认展开方式（设置 → 显示与文字 → 思考过程）：全折叠 / 思考时显示 / 仅显示阶段文本 / 全显示。
            LocalThinkingDisplay provides appearance.thinkingMode,
        ) {
            // 根容器用 BoxWithConstraints 量出「界面缩放后」的实际可用宽度，据此决定单栏 / 宽屏双栏：
            // 宽屏（≥ 720dp，已按界面缩放折算）= 左侧常驻会话栏 + 右栏内容区；竖屏手机保持原来的单栏。
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val twoPane = vaporIsTwoPane(maxWidth)
                val sidebarWidth = remember(maxWidth) { vaporSidebarWidth(maxWidth) }
                // 横屏双栏下虚拟屏页要显示在左侧会话栏之上：停在虚拟屏页（且没有进设置等更深层级）时，
                // 内容层左移铺满整屏、盖住会话栏；回到对话 / 工作台页或其它页面时再让出侧栏宽度。
                // 内容层始终画在会话栏之后（上层），过渡期间随左移进度把下层会话栏淡出，避免半透明页面底色透出侧栏文字。
                val virtualOverSidebar by remember(twoPane) {
                    derivedStateOf { twoPane && depth == 0 && pager.settledPage == VaporPage.VIRTUAL }
                }
                val sidebarInset = animateDpAsState(
                    targetValue = if (twoPane && !virtualOverSidebar) sidebarWidth else 0.dp,
                    animationSpec = tween(durationMillis = VaporMotion.DurationPageSlide, easing = VaporMotion.Standard),
                    label = "two_pane_sidebar_inset",
                )
                // 主界面共享状态（会话筛选 / 多选 / 二级页开关）：单栏给 ChatScreen 内的主界面层用，双栏给左侧会话栏用。
                val homeState = remember { HomeUiState() }
                // 底部「闪记已保存 · 点击查看」胶囊 / Intent extra：单栏切回主界面并翻到「库」分页
                // （主屏幕同款的嵌入式库界面，顶栏仍是主界面常驻顶栏），不再以独立二级页（自带返回顶栏）盖在主界面上；
                // 双栏则右栏直接进「库」页。同时把胶囊对应的那条闪记重新置为待打开，库页会切到「闪记」页签并打开它的详情。
                LaunchedEffect(openMemoryTick) {
                    if (openMemoryTick > 0) {
                        openFlashId?.let { id -> FlashBank.requestOpenFlash(id) }
                        // 盖在主界面上的会话管理 / 项目管理全屏页先收起，否则库页会被它挡在后面。
                        homeState.sessionManagerOpen = false
                        homeState.projectManagerOpen = false
                        if (twoPane) {
                            depth = 3
                        } else {
                            depth = 0
                            mainListOpen = true
                            homeState.jumpToLibraryTick++
                        }
                    }
                }
                // 双栏时会话列表常驻左栏：传给 ChatScreen 的 mainListOpen 恒为 false（右栏永远是翻页层）。
                val effectiveMainListOpen = mainListOpen && !twoPane
                // 左侧会话栏「模型与接口」等入口的当前模型名（与 ChatScreen 主界面侧栏同一份口径）。
                val activeModelLabel by remember {
                    derivedStateOf { viewModel.settings.activeModel?.title?.ifBlank { "未配置模型" } ?: "未配置模型" }
                }
                // 最小–最大模糊模式：主界面（会话列表）与新建聊天页（空会话介绍页）用最小模糊，已有消息的聊天页 / 其它页面用最大模糊。
                // 摘要态历史会话正在懒加载消息正文时 items 也为空：必须同时要求确实停在空会话，避免把历史会话误判成新建对话首屏。
                val introChatOpen = depth == 0 && !effectiveMainListOpen &&
                    (viewModel.restoreDone || viewModel.newChatRequested) &&
                    viewModel.currentConversationId.isEmpty() && viewModel.items.isEmpty()
                // 双栏：左侧会话栏常驻不算「主界面铺在整屏」，只有右栏停在空的新建页时才是最小模糊档。
                val wallpaperHomeBlur = if (twoPane) {
                    depth == 0 && introChatOpen
                } else {
                    depth == 0 && (mainListOpen || introChatOpen)
                }
                // 文件页只在顶层对话页且未回到主界面时有效（双栏时左栏常驻不算「回到主界面」）；
                // 工作台 / 全屏终端这一层由 ChatScreen 自己盯着（它本来就在读 pager 状态，避免根组合跟着翻页频繁重组）。
                val linuxFilesAllowed = depth == 0 && (!mainListOpen || twoPane)
                LaunchedEffect(linuxFilesAllowed) {
                    if (linuxFilesOpen && !linuxFilesAllowed) linuxFilesOpen = false
                }
                // 应用内导航请求（模型不提供切页能力）：顶层页面在此切换，分区由对应页面自行消费。
                LaunchedEffect(navigation?.id) {
                    val target = navigation?.target ?: return@LaunchedEffect
                    when (target) {
                        "settings" -> {
                            settingsInitialDepth = 0
                            depth = 1
                        }
                        // 「编排」页已拆分进设置 → 能力：旧导航目标统一切到设置页对应分区。
                        "orchestration" -> {
                            settingsInitialDepth = settingsDepthForSection(navigation?.section) ?: 0
                            depth = 1
                            viewModel.consumeNavigation(navigation?.id)
                        }
                        "memory" -> depth = 3
                        "usage" -> {
                            // 已在用量统计页时不改写返回目标（否则从设置进入后被模型再次导航会把返回改到对话页）。
                            if (depth != 4) usageReturnDepth = 0
                            depth = 4
                            viewModel.consumeNavigation(navigation?.id)
                        }
                        "chat", "model_sheet", "workspace", "virtual", "close_panels" -> {
                            depth = 0
                            mainListOpen = false
                        }
                        "home", "history" -> {
                            // 双栏：会话列表常驻左栏，「回主界面」= 右栏切回对话；不把 mainListOpen 置真，否则转回竖屏会莫名停在主界面。
                            depth = 0
                            if (twoPane) {
                                mainListOpen = false
                                pager.jumpToChat()
                            } else {
                                mainListOpen = true
                            }
                        }
                    }
                }
                LaunchedEffect(depth, pager.settledPage, mainListOpen, twoPane) {
                    viewModel.reportPage(
                        when {
                            depth == 1 -> "settings"
                            depth == 3 -> "memory"
                            depth == 4 -> "usage"
                            depth == 5 -> "automation"
                            twoPane -> when (pager.settledPage) {
                                VaporPage.VIRTUAL -> "virtual"
                                VaporPage.WORKSPACE -> "workspace"
                                else -> "chat"
                            }
                            mainListOpen -> "home"
                            pager.settledPage == VaporPage.VIRTUAL -> "virtual"
                            pager.settledPage == VaporPage.WORKSPACE -> "workspace"
                            else -> "chat"
                        },
                    )
                }
                // 自动化 · 学习：双栏时右栏可能停在对话 / 其它页面；录制结束回到 Vapor 时把右栏切到「自动化」页
                // （学习详情由 AutomationScreen 自己读 LearnBank.pendingOpenId 打开）。单栏由 ChatScreen 里的同名 effect 切回主界面并翻到「自动化」分页。
                val learnJumpTick = studio.unl.vapor.automation.LearnBank.jumpToAutomationTick
                LaunchedEffect(learnJumpTick, twoPane) {
                    if (twoPane && learnJumpTick > 0 && studio.unl.vapor.automation.LearnBank.pendingOpenId != null) {
                        depth = 5
                    }
                }
                // 全应用唯一的壁纸层：只在这里画一份，独立于所有页面（聊天 / 工作台 / 设置 / 编排）。
                // 各页面只提供半透明底色或保持透明叠在上面，不再各自重绘壁纸；页面切换、左右翻页时壁纸保持不动。
                if (activeBackground.hasWallpaper) {
                    VaporWallpaper(
                        appearance = activeAppearance,
                        onMainScreen = wallpaperHomeBlur,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize().background(VaporColors.SurfaceOpaque))
                }
                // 独立浮层（系统小帮手等）重绘同款背景时，模糊档跟随根壁纸当前所处页面；动态渐变直接复用根壁纸的当前帧。
                CompositionLocalProvider(LocalWallpaperHomeBlur provides wallpaperHomeBlur) {
                // 左栏（仅宽屏双栏）：左侧常驻会话栏；右栏 = 原来的页面栈（对话 / 设置 / 库 / 用量 / 自动化 / Linux 文件）。
                // 用 Box 而不是 Row：内容层排在会话栏之后、天然画在侧栏之上，平时用左侧让位让出侧栏宽度（等价 Row 的左右分栏），
                // 停在虚拟屏页时让位动画到 0，虚拟屏整页铺满并盖在会话栏之上。单栏时没有侧栏，内容层就是整屏。
                Box(modifier = Modifier.fillMaxSize()) {
                    if (twoPane) {
                        HomeSidebar(
                            width = sidebarWidth,
                            viewModel = viewModel,
                            home = homeState,
                            // 左栏底部 dock：对话（含虚拟屏 / 工作台）/ 库 / 自动化；高亮跟着右栏当前页走。
                            activeNavTab = when (depth) {
                                3 -> 1
                                5 -> 2
                                else -> 0
                            },
                            onNavigateTab = { tab ->
                                when (tab) {
                                    0 -> {
                                        depth = 0
                                        mainListOpen = false
                                        pager.jumpToChat()
                                    }
                                    1 -> depth = 3
                                    else -> depth = 5
                                }
                            },
                            onOpenConversation = {
                                depth = 0
                                mainListOpen = false
                                pager.jumpToChat()
                            },
                            onOpenSettings = {
                                settingsInitialDepth = 0
                                depth = 1
                            },
                            onOpenProviders = {
                                settingsInitialDepth = 1
                                depth = 1
                            },
                            onOpenMemory = { depth = 3 },
                            activeModelLabel = activeModelLabel,
                            modifier = Modifier.graphicsLayer {
                                // 侧栏始终保留在左侧原位，被虚拟屏页盖住多少就淡出多少（覆盖完成为 0，不再透出）。
                                alpha = if (sidebarWidth > 0.dp) {
                                    // Dp / Dp → Float（0~1）：侧栏被盖住多少就淡出多少，覆盖完成为 0。
                                    (sidebarInset.value / sidebarWidth).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                            },
                        )
                    }
                    // 侧栏被虚拟屏页盖住后，内容层的翻页手势层铺满整屏并位于侧栏之上，触摸不会再落到下面不可见的会话栏。
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            // 布局阶段读让位宽度：每帧只重新测量 / 摆放内容层（等价 start padding），不触发根组合重组。
                            .layout { measurable, constraints ->
                                val start = sidebarInset.value.roundToPx().coerceIn(0, constraints.maxWidth)
                                val placeable = measurable.measure(
                                    Constraints(
                                        minWidth = (constraints.minWidth - start).coerceAtLeast(0),
                                        maxWidth = (constraints.maxWidth - start).coerceAtLeast(0),
                                        minHeight = constraints.minHeight,
                                        maxHeight = constraints.maxHeight,
                                    ),
                                )
                                layout(constraints.maxWidth, constraints.maxHeight) {
                                    placeable.placeRelative(start, 0)
                                }
                            },
                    ) {
                VaporPageHost(
                    targetState = depth,
                    label = "vaporPage",
                    forward = { initial, target -> target >= initial },
                ) { level ->
                    when (level) {
                        0 -> ChatScreen(
                            viewModel = viewModel,
                            pager = pager,
                            mainListOpen = effectiveMainListOpen,
                            onMainListOpenChange = { open ->
                                // 双栏：会话列表常驻左栏，不存在「回到主界面」——收到「打开」保持右栏原样；
                                // 收到「关闭」仍写回 mainListOpen=false，保证旋转回竖屏时落在对话页而不是主界面。
                                mainListOpen = if (twoPane) (if (open) mainListOpen else false) else open
                            },
                            hapticSettings = haptic,
                            onOpenSettings = {
                                settingsInitialDepth = 0
                                depth = 1
                            },
                            onOpenProviders = {
                                settingsInitialDepth = 1
                                depth = 1
                            },
                            onOpenMemory = { depth = 3 },
                            onOpenLinuxFiles = { linuxFilesOpen = true },
                            linuxFilesOpen = linuxFilesOpen,
                            onCloseLinuxFiles = { linuxFilesOpen = false },
                            twoPane = twoPane,
                            homeState = homeState,
                        )
                        1 -> SettingsScreen(
                            settings = viewModel.settings,
                            tools = viewModel.toolInfos(),
                            appearance = appearance,
                            haptic = haptic,
                            // 设置项在后台任务运行时也允许修改（视觉能力 / 切换模型不再被锁）。
                            enabled = true,
                            onSettingsChange = { viewModel.updateSettings(it) },
                            onTestWebSearch = { viewModel.testWebSearchConnection(it) },
                            onAppearanceChange = { next -> viewModel.updateAppearance(next) },
                            onHapticChange = { next -> viewModel.updateHaptic(next) },
                            voice = viewModel.voice,
                            viewModel = viewModel,
                            onVoiceSettingsChange = { next -> viewModel.updateVoiceSettings(next) },
                            knowledgeRepository = viewModel.knowledgeRepository,
                            logoToy = viewModel.logoToy,
                            onLogoToyChange = { next -> viewModel.updateLogoToy(next) },
                            onBack = { depth = 0 },
                            onOpenUsage = {
                                // 用量统计入口在设置首页；重置 initialDepth，避免之前从「模型与接口」直达留下的 1
                                // 让返回时重新创建的 SettingsScreen 落到服务商列表而不是设置首页。
                                settingsInitialDepth = 0
                                usageReturnDepth = 1
                                depth = 4
                            },
                            navigationId = appearanceNav?.id,
                            navigationSection = appearanceNav?.section,
                            onNavigationHandled = { id -> viewModel.consumeNavigation(id) },
                            initialDepth = settingsInitialDepth,
                        )
                        3 -> MemoryKnowledgeScreen(viewModel = viewModel, onBack = { depth = 0 })
                        // 自动化页（经验库 / 学习 / 计划任务）：双栏时在右栏以整页形式承载（左栏底部 dock 的「自动化」直达）；
                        // 单栏没有入口（仍走主界面的「自动化」分页）。
                        5 -> AutomationScreen(
                            viewModel = viewModel,
                            onBack = { depth = 0 },
                            embedded = false,
                            onOpenPlannedConversation = { convId ->
                                depth = 0
                                mainListOpen = false
                                pager.jumpToChat()
                                if (viewModel.conversations.any { it.id == convId }) {
                                    viewModel.selectConversation(convId)
                                }
                            },
                        )
                        else -> UsageStatsScreen(
                            viewModel = viewModel,
                            onBack = { depth = usageReturnDepth },
                            onAskPricing = {
                                // 回到对话页并以「按模型定价总结」技能发起一轮；用户能看到过程，也能审批写回价格。
                                depth = 0
                                mainListOpen = false
                                pager.jumpToChat()
                                viewModel.askUsagePricing()
                            },
                            onOpenModelPricing = {
                                settingsInitialDepth = 1
                                depth = 1
                            },
                        )
                    }
                }
                // Linux 沙盒文件管理页：应用根层的全屏二级页，盖在所有页面之上、回到原终端。
                // 背景与终端一致（页面自己铺终端底色，不叠根壁纸；根壁纸留在这层下面也不可见）。
                // 转场沿用其它二级页的「右侧轻推滑入 + 交叉淡化」，退场反向。
                // 显式调用顶层版本，避免解析到 BoxScope / RowScope 的 AnimatedVisibility 扩展（隐式接收者不匹配）。
                androidx.compose.animation.AnimatedVisibility(
                    visible = linuxFilesOpen && linuxFilesAllowed,
                    enter = slideInHorizontally(
                        animationSpec = tween(VaporMotion.DurationPageSlide, easing = VaporMotion.EmphDecelerate),
                        initialOffsetX = { it / 12 },
                    ) + fadeIn(tween(VaporMotion.DurationPageFade, easing = VaporMotion.Decelerate)),
                    exit = slideOutHorizontally(
                        animationSpec = tween(VaporMotion.DurationPageSlide, easing = VaporMotion.EmphDecelerate),
                        targetOffsetX = { it / 12 },
                    ) + fadeOut(tween(VaporMotion.DurationPageFade, easing = VaporMotion.Decelerate)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            // 吃掉落在空白处的触摸，避免穿透到下层终端 / 浏览器 WebView。
                            .pointerInput(Unit) { detectTapGestures { } },
                    ) {
                        LinuxFilesScreen(
                            rootDir = viewModel.workspaceSessions.linuxSandbox.rootfsDir(),
                            workspaceDir = viewModel.workspaceSessions.linuxWorkspaceDirectory(),
                            initialPath = linuxFilesLastPath,
                            onClose = { lastPath ->
                                linuxFilesLastPath = lastPath
                                linuxFilesOpen = false
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                } // Box(内容层)：双栏平时 = 右栏；虚拟屏页 = 盖住侧栏的整屏
            } // Box：双栏 = 侧栏在下层 + 内容层在上层；单栏 = 只有内容层
            // 语音操控模式（悬浮胶囊式）：不换页，底部浮一条 Vapor 语音胶囊 + 实时转写条；
            // 切到别的 App 时由系统级悬浮窗胶囊接管（见 CallMode）。
            studio.unl.vapor.call.CallModeDockHost(viewModel)
            // 全应用统一提示框：经验卡确认、错误提示、重新生成 / 删除确认等全部走这里。
            VaporPromptHost(viewModel)
                // 外部 MCP 敏感页确认框（standard 档命中支付/转账/登录/验证码/风控时弹出；60 秒超时自动拒绝）。
                val mcpBroker = remember { studio.unl.vapor.mcp.McpServerRuntime.approvalBroker() }
                if (mcpBroker != null) {
                    val pendingMcpApproval by mcpBroker.pending.collectAsState()
                    pendingMcpApproval?.let { req ->
                        VaporConfirmDialog(
                            title = req.title,
                            message = req.message,
                            confirmText = "允许",
                            dismissText = "拒绝",
                            danger = true,
                            onConfirm = { mcpBroker.resolve(req.id, true) },
                            onDismiss = { mcpBroker.resolve(req.id, false) },
                        )
                    }
                }
                }
            }
        }
        }
    }
}
