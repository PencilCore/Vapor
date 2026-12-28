// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import java.util.Locale
import com.pencilcore.vapor.android.LowSdkPolicy
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import com.pencilcore.vapor.knowledge.KnowledgeBaseInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.chat.AskQuestionNoticeHost
import studio.unl.vapor.chat.ChatAttachment
import studio.unl.vapor.chat.ChatAvatar
import studio.unl.vapor.chat.ChatGlyphs
import studio.unl.vapor.chat.ChatMessageRow
import studio.unl.vapor.chat.ReadingFollowSession
import studio.unl.vapor.chat.ChatMoreButton
import studio.unl.vapor.chat.ChatQueueReducer
import studio.unl.vapor.chat.ChatQueueStrip
import studio.unl.vapor.chat.ComposerDraftStore
import studio.unl.vapor.chat.ExperienceSuggestionCard
import studio.unl.vapor.chat.FollowUpSuggestionsCard
import studio.unl.vapor.chat.GoalStrip
import studio.unl.vapor.chat.QueueRecall
import studio.unl.vapor.chat.QueuedMessage
import studio.unl.vapor.chat.visibleSlotKeys
import studio.unl.vapor.ui.components.InlineNoticeTone
import studio.unl.vapor.ui.components.VaporBackButton
import studio.unl.vapor.ui.components.VaporBar
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporDropdownMenu
import studio.unl.vapor.ui.components.VaporEffects
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporMenuItem
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporSolidIcons
import studio.unl.vapor.ui.components.VaporInlineNotice
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTopScrim
import studio.unl.vapor.ui.components.vaporEdgeBlur
import studio.unl.vapor.ui.components.VaporLogo
import studio.unl.vapor.ui.components.VaporLogoLoadingState
import studio.unl.vapor.ui.components.VaporLogoState
import studio.unl.vapor.ui.components.VaporPetOverlay
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporPressScale
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.rememberScreenBottomCornerRadiusPx
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.voice.ComposerVoiceBar
import studio.unl.vapor.voice.TtsText
import studio.unl.vapor.voice.VoiceCaptureStrip
import studio.unl.vapor.voice.VoiceController
import studio.unl.vapor.voice.VoiceFeedbackBanner
import studio.unl.vapor.voice.VoiceListeningOverlay
import studio.unl.vapor.voice.VoiceModelSheet
import studio.unl.vapor.voice.appendRecognizedText
import studio.unl.vapor.work.ChatStickyState
import studio.unl.vapor.work.LocalChatStickyState
import studio.unl.vapor.work.PinnedHeaderOverlay
import studio.unl.vapor.work.StickyBackdropFade
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.workspace.WorkspaceScreen
import studio.unl.vapor.workspace.WorkspaceSessions
import studio.unl.vapor.home.HomeSurface
import studio.unl.vapor.home.HomeUiState
import studio.unl.vapor.home.ReturnToConversationChip
import studio.unl.vapor.home.VirtualScreenPage
import studio.unl.vapor.project.ProjectCreateSheet
import studio.unl.vapor.project.ProjectManagerScreen
import studio.unl.vapor.overlay.ForegroundBallHost
import studio.unl.vapor.workspace.VaporPage
import studio.unl.vapor.workspace.VaporPagerState
import studio.unl.vapor.workspace.vaporPagerSwipe

/**
 * 聊天页对方（助手）的头像：绑定了人格就用该人格的头像（emoji / 图片）；未绑定走默认人格，
 * 默认人格没自定义 emoji 时显示内置人形图标（与其他列表里的默认人格头像一致）。
 */
private fun chatAssistantAvatarSpec(persona: Persona?, defaultPersona: Persona?): ChatAvatar =
    if (persona != null) {
        ChatAvatar(avatar = persona.avatar, name = persona.name, imagePath = persona.avatarImage)
    } else {
        ChatAvatar(
            avatar = defaultPersona?.avatar.orEmpty(),
            name = defaultPersona?.name ?: PersonaStore.DEFAULT_NAME,
            personIcon = true,
        )
    }

@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    /** 三页横向翻页状态（虚拟屏页 / 对话页 / 工作台页），由 VaporApp 持有，跨设置等页面往返保持当前页。 */
    pager: VaporPagerState,
    /** 主界面（会话列表，没有虚拟屏）是否在最上层：true 时整页显示主界面；false 时显示 虚拟屏 ⇄ 对话页 ⇄ 工作台 翻页。 */
    mainListOpen: Boolean,
    onMainListOpenChange: (Boolean) -> Unit,
    hapticSettings: HapticFeedbackSettings,
    onOpenSettings: () -> Unit,
    onOpenProviders: () -> Unit = onOpenSettings,
    onOpenMemory: () -> Unit = {},
    /** 打开 Linux 沙盒文件管理页：页面由应用根层承载（背景与返回键统一管理）。 */
    onOpenLinuxFiles: () -> Unit = {},
    /** 根层 Linux 文件页当前是否打开。 */
    linuxFilesOpen: Boolean = false,
    /** 让根层收起 Linux 文件页（离开工作台全屏终端上下文时调用）。 */
    onCloseLinuxFiles: () -> Unit = {},
    /** 宽屏双栏布局：true 时主界面（会话列表）由左侧常驻会话栏承载，本组件只负责右栏的 对话 / 虚拟屏 / 工作台。 */
    twoPane: Boolean = false,
    /** 主界面共享状态（多选 / 筛选 / 二级页开关）：与双栏左侧会话栏共用同一份，单栏时由本组件自己持有。 */
    homeState: HomeUiState = remember { HomeUiState() },
) {
    val conversationId = viewModel.currentConversationId
    val items = viewModel.items
    // 文件页只属于「对话页 → 工作台页 → 全屏终端」：模型导航切页 / 终端收起 / 回到主界面时自动收起，
    // 避免返回键被已经看不见的页面接管。离开顶层页面（进设置等）由 VaporApp 负责收起。
    val linuxFilesContext = pager.settledPage == VaporPage.WORKSPACE && pager.fullscreenOpen
    LaunchedEffect(linuxFilesOpen, linuxFilesContext) {
        if (linuxFilesOpen && !linuxFilesContext) onCloseLinuxFiles()
    }
    // 摘要态会话打开后要懒加载消息正文：加载期间显示加载占位，不把「还没读到」当成空会话（否则会闪欢迎页 / 误发消息）。
    val conversationLoading = viewModel.currentConversationLoading
    // 长会话分页窗口化：LazyColumn 只组合 / 测量 / 绘制最近窗口内的消息（默认最近 CHAT_WINDOW_INITIAL 条），
    // 会话一长，整列消息（每条的工作过程、Markdown、代码块）的排版与绘制成本不再随总消息数线性膨胀；
    // 更早的消息点列表顶部的「加载更早消息」按页（CHAT_WINDOW_PAGE 条）向前补进来。
    // 窗口起点在打开会话（或首次超出初始窗口）时锁定，之后新消息追加不会把顶部正在看的旧消息顶出窗口。
    var windowStartFixed by remember(conversationId) { mutableStateOf<Int?>(null) }
    val windowStart = (windowStartFixed ?: (items.size - CHAT_WINDOW_INITIAL).coerceAtLeast(0))
        .coerceIn(0, items.lastIndex.coerceAtLeast(0))
    val windowHeaderCount = if (windowStart > 0) 1 else 0
    // 最后一条消息在 LazyColumn 里的下标（「加载更早消息」行占 1 项）。
    val tailLazyIndex = (items.lastIndex - windowStart + windowHeaderCount).coerceAtLeast(0)
    LaunchedEffect(conversationId, items.size) {
        if (windowStartFixed == null && items.size > CHAT_WINDOW_INITIAL) {
            windowStartFixed = items.size - CHAT_WINDOW_INITIAL
        }
    }
    // 每个会话各用一份滚动状态：切换对话时不沿用上一段对话的滚动位置。
    val listStates = remember { mutableMapOf<String, LazyListState>() }
    val listState = remember(conversationId, items.isNotEmpty()) {
        if (items.isEmpty()) {
            // 摘要态会话的正文还在懒加载（items 暂空）：这时 tailLazyIndex 还是 0，先用一份临时状态，绝不入缓存；
            // 否则加载完成后会沿用 index=0 的旧状态，先在第一项（「加载更早消息」/ 最早的消息）排版一帧再猛地跳到底部。
            LazyListState()
        } else {
            listStates.getOrPut(conversationId) {
                // 首次打开就从窗口内最后一条消息开始排版，避免先停在对话顶部再跳到末尾。
                LazyListState(firstVisibleItemIndex = tailLazyIndex)
            }
        }
    }
    // 点「加载更早消息」后要落到的全局消息下标：等窗口扩完再滚，落到新补进来那一页的第一条。
    var pendingEarlierTarget by remember(conversationId) { mutableStateOf<Int?>(null) }
    LaunchedEffect(windowStart) {
        val target = pendingEarlierTarget ?: return@LaunchedEffect
        pendingEarlierTarget = null
        val lazyIndex = (target - windowStart + (if (windowStart > 0) 1 else 0)).coerceAtLeast(0)
        listState.scrollToItem(lazyIndex)
        // 下标 > 0 时 scrollToItem 会把该项贴在列表视口最顶端（顶栏下面）；往回滚一个顶部内边距，
        // 让它落在顶栏下沿刚好露出来，和正常滚动停在某条消息时的位置一致。
        if (lazyIndex > 0) {
            listState.scrollBy(-listState.layoutInfo.beforeContentPadding.toFloat())
        }
    }
    var showModelSheet by remember { mutableStateOf(false) }
    // 会话管理 / 项目管理全屏页、新建项目弹层、主界面多选与筛选：都在 HomeUiState 里（与双栏左侧会话栏共用，见 VaporApp）。
    // 对话页顶栏右上角「更多」二级菜单（收纳会话树 / 记忆库 / 编排 / 设置）。
    var barMenuOpen by remember { mutableStateOf(false) }
    // 路线图面板：仅在正式对话页右上角展开，按会话事件时间线回看本轮过程。
    var roadmapOpen by remember { mutableStateOf(false) }
    // 回答引用详情：点消息下方「参考资料」里的某一条时打开（null 表示未打开）。
    var knowledgeRefPreview by remember { mutableStateOf<KnowledgeRef?>(null) }
    // 从「当前模型看不到图片」弹窗进入模型面板时，默认按「视觉」能力筛选；平时打开不筛选。
    var modelSheetVisionOnly by remember { mutableStateOf(false) }
    // 统一提示框确认「选择视觉模型」后递增：这里监听并打开只显示视觉模型的模型面板。
    LaunchedEffect(viewModel.visionModelSheetTick) {
        if (viewModel.visionModelSheetTick > 0) {
            modelSheetVisionOnly = true
            showModelSheet = true
        }
    }
    // 统一提示框确认「去添加模型 / 去填 API Key」后递增：直接打开服务商与模型设置页，不用用户自己找路径。
    // 处理完立刻归零，避免从设置返回对话页时又弹一次。
    LaunchedEffect(viewModel.providerSetupTick) {
        if (viewModel.providerSetupTick > 0) {
            viewModel.consumeProviderSetupRequest()
            onOpenProviders()
        }
    }
    // 离线语音模型弹层：highlight 记录从哪个入口进来（缺失的模型会在弹层里高亮并说明）。
    var showVoiceSheet by remember { mutableStateOf(false) }
    var voiceSheetHighlight by remember { mutableStateOf<String?>(null) }
    // 按住说话上滑进入「松开取消」态：输入区把状态上报到对话页，独立悬浮的聆听层据此变成取消警示色。
    var voiceCancelArmed by remember { mutableStateOf(false) }
    val currentConversation = viewModel.conversations.firstOrNull { it.id == viewModel.currentConversationId }
    // 聊天页消息头像（气泡式）：仅在「显示与文字」里打开开关后、且只在对话页给消息行传入；
    // 对方（助手）头像显示在其消息上方，自己右侧显示用户头像（可在设置 → 人格 → 我的人设里选图 / 填 emoji）。
    val chatShowAvatars = viewModel.appearance.chatShowAvatars
    val chatAssistantAvatar = if (chatShowAvatars) {
        chatAssistantAvatarSpec(viewModel.activePersona, viewModel.defaultPersona)
    } else {
        null
    }
    val chatUserAvatar = if (chatShowAvatars) {
        ChatAvatar(
            avatar = viewModel.userPersona.avatar,
            name = viewModel.userPersona.displayName,
            imagePath = viewModel.userPersona.avatarImage,
        )
    } else {
        null
    }
    // 从 settings 派生、只在结果真的变化时才通知的值统一包进 derivedStateOf：
    // 切换某个开关（比如新建页的虚拟屏 / 网络搜索）时 settings 换了新引用，但当前模型、宠物品牌、
    // 两侧入口状态都没变 → 不算变化，不会把整张对话页（虚拟屏页、工作台页、消息列表…）一起拖着重组。
    // 重组抢帧正是新建页切换状态时 Logo 动画「卡一下」的来源。
    val activeModelLabel by remember {
        derivedStateOf { viewModel.settings.activeModel?.title?.ifBlank { "未配置模型" } ?: "未配置模型" }
    }
    // 新建对话页 Logo 的宠物头饰跟着「当前使用的模型」走：DeepSeek 模型 → 鲸鱼；其它模型 → 对应品牌图标；
    // 模型和服务商都认不出品牌时为 null（不戴）。头饰只出现在新建对话页，顶栏小 Logo 不戴；
    // 颜色不跟品牌走，按明暗统一（浅色白 / 深色主题色，见 PeekVaporLogo）。
    val chatPetBrandKey by remember {
        derivedStateOf { vaporPetBrandKey(viewModel.settings.activeProvider, viewModel.settings.activeModel) }
    }
    // 新建页两侧翻页入口的状态：右侧文字（任务「工作台」/ 聊天「浏览器」）与左侧「虚拟屏」入口是否显示。
    // 包进 derivedStateOf 并只在 IntroStage 内部读取（传 linkState 读取器）：切开关 / 切模式时只重组 IntroStage，
    // 不牵连整张对话页，Logo 位移动画不会被抢帧卡一下。
    val introLinks by remember {
        derivedStateOf {
            IntroLinks(
                rightLabel = if (viewModel.activeChatOnly) "浏览器" else "工作台",
                // 左侧「虚拟屏」入口只在虚拟屏能力真正可用时显示：任务模式 + 系统支持后台虚拟屏 +
                // 工具能力开启 + display（后台虚拟屏）工具未被单独关掉；任一项不满足文字就隐藏，
                // Logo 随之用约 3 秒临界阻尼弹簧缓冲移到聊天框宽度左 1/3 处（见 IntroStage）。
                leftVisible = !viewModel.activeChatOnly &&
                    LowSdkPolicy.supportsVirtualDisplay &&
                    viewModel.activeToolsEnabled &&
                    viewModel.isToolEnabled("display"),
            )
        }
    }
    // 任务完成后内联在对话流末尾的经验卡建议（不再弹居中确认框）。
    val experienceSuggestion = viewModel.experienceSuggestion
    // 「推测三个问题」：跟在最后一条助手回复后面的三条可点击追问。
    val followUpSuggestions = viewModel.followUpSuggestions
    val suggestThreeQuestionsOn = viewModel.settings.suggestThreeQuestions

    // 模型输出跟字触感：监测当前流式 assistant 条目的正文增量，按设置节拍喂给马达。
    val context = androidx.compose.ui.platform.LocalContext.current
    val streamHaptics = remember { AgentStreamHaptics(context) }
    // 工作台（对话页向左滑进入）：会话宿主挂在 ChatViewModel 上，与 AI 的 browser_* 工具共用同一实例。
    val workspaceSessions = viewModel.workspaceSessions
    // 工作台面板放大进度（0~1）：驱动会话标题栏 / 顶部与底部遮罩同步渐隐。
    val workspaceExpandProgress = remember { mutableFloatStateOf(0f) }
    // 虚拟屏页槽位放大进度（0~1）：与工作台同款，放大时顶栏随进度渐隐，退出全屏再渐显。
    val virtualExpandProgress = remember { mutableFloatStateOf(0f) }
    // 只在阈值翻转时重组，避免逐帧刷新整页；逐帧渐隐交给 graphicsLayer 读进度。
    // 虚拟屏页 / 工作台页各自维护展开进度：按当前停在哪一页取对应的那份。
    val workspaceChromeHidden by remember {
        derivedStateOf {
            val expand = if (pager.progress.floatValue < 0.5f) virtualExpandProgress.floatValue else workspaceExpandProgress.floatValue
            pager.fullscreenOpen && expand >= 0.999f
        }
    }
    // 应用内导航触发的面板动作（模型不提供切页能力）：模型面板 / 主界面（含旧 history 别名）/ 虚拟屏页 / 工作台 / 对话页 / 收起面板。
    val vaporNavigation = viewModel.navigation
    LaunchedEffect(vaporNavigation?.id) {
        val nav = vaporNavigation ?: return@LaunchedEffect
        when (nav.target) {
            "model_sheet" -> {
                modelSheetVisionOnly = false
                showModelSheet = true
                if (mainListOpen) {
                    pager.jumpToChat()
                    onMainListOpenChange(false)
                } else {
                    pager.openChat()
                }
                viewModel.consumeNavigation(nav.id)
            }
            "home", "history" -> {
                showModelSheet = false
                onMainListOpenChange(true)
                viewModel.consumeNavigation(nav.id)
            }
            "virtual" -> {
                showModelSheet = false
                onMainListOpenChange(false)
                pager.openVirtual()
                viewModel.consumeNavigation(nav.id)
            }
            "workspace" -> {
                showModelSheet = false
                onMainListOpenChange(false)
                pager.openWorkspace()
                viewModel.consumeNavigation(nav.id)
            }
            "chat", "close_panels" -> {
                showModelSheet = false
                if (mainListOpen) {
                    pager.jumpToChat()
                    onMainListOpenChange(false)
                } else {
                    pager.openChat()
                }
                viewModel.consumeNavigation(nav.id)
            }
        }
    }
    var lastFedId by remember { mutableStateOf(-1L) }
    var lastFedLength by remember { mutableStateOf(0) }
    var wasRunning by remember { mutableStateOf(false) }
    val streamingItem = items.lastOrNull { it.role == "assistant" && it.pending }
    LaunchedEffect(streamingItem?.id, streamingItem?.text, hapticSettings) {
        val id = streamingItem?.id ?: return@LaunchedEffect
        val text = streamingItem.text
        if (id != lastFedId) {
            lastFedId = id
            lastFedLength = 0
        }
        if (text.length > lastFedLength) {
            streamHaptics.feed(text.substring(lastFedLength), hapticSettings)
            lastFedLength = text.length
        }
    }
    LaunchedEffect(viewModel.isRunning) {
        if (viewModel.isRunning) {
            wasRunning = true
        } else if (wasRunning) {
            wasRunning = false
            streamHaptics.finish(hapticSettings)
            streamHaptics.cancel()
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { streamHaptics.cancel() }
    }

    val idle = !viewModel.isRunning && !viewModel.compacting
    // 编辑已发出的用户消息：不弹层，直接把原文回填到主输入框里改，发送即按修改后的内容重新提问（原分支保留在会话树里）。
    var editingItemId by remember(conversationId) { mutableStateOf<Long?>(null) }
    val editingTarget = editingItemId?.let { id -> items.firstOrNull { it.id == id && it.role == "user" } }
    // 目标消息已不在当前分支（被删除 / 切了分支 / 切了会话）：自动退出编辑，输入框恢复草稿。
    LaunchedEffect(editingItemId, editingTarget == null) {
        if (editingItemId != null && editingTarget == null) editingItemId = null
    }
    // 历史消息重试 / 重新生成：若后面还有轮次，先走统一确认提示（会删掉之后的对话）；最新一轮直接重跑。
    val requestRegenerate: (Long) -> Unit = { itemId ->
        val later = viewModel.laterTurnCount(itemId)
        if (later > 0) {
            viewModel.showPrompt(
                title = "重新生成回复？",
                message = "重新生成这条消息，后续 $later 轮回复会保留为另一条分支。",
                tone = VaporPromptTone.Warning,
                eyebrow = "对话",
                confirmText = "重新生成",
                dismissText = "取消",
                onConfirm = { viewModel.regenerateFrom(itemId) },
            )
        } else {
            viewModel.regenerateFrom(itemId)
        }
    }

    // 智能跟随：流式输出增长时贴住最后一条消息的底部；用户上滑查看历史时立刻暂停跟随（可打断），
    // 滑回底部或点「回到底部」悬浮按钮自动恢复；用户刚发出新消息时无论此前滚到哪里都回到底部。
    var followTail by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    // 三页翻页状态持有翻页协程作用域；翻离对话页（虚拟屏页 / 工作台）或回到主界面时收起键盘并清焦点，避免输入法挡住其它页。
    pager.scope = scope
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(pager.settledPage, mainListOpen) {
        if (mainListOpen || pager.settledPage != VaporPage.CHAT) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }
    // 系统返回键：虚拟屏页 / 工作台页（且没有全屏展开）翻回对话页；对话页返回主界面；主界面交给系统退出。
    BackHandler(enabled = !mainListOpen && pager.settledPage == VaporPage.WORKSPACE && !pager.fullscreenOpen) {
        pager.openChat()
    }
    BackHandler(enabled = !mainListOpen && pager.settledPage == VaporPage.VIRTUAL && !pager.fullscreenOpen) {
        pager.openChat()
    }
    BackHandler(enabled = !mainListOpen && !twoPane && pager.settledPage == VaporPage.CHAT) {
        onMainListOpenChange(true)
    }
    // 主界面 ⇄ 翻页层：1 = 翻页层（虚拟屏页 / 对话页 / 工作台页）在屏内，0 = 主界面（会话列表）在屏内。
    // 顶栏是两者共用、钉在最上层的一条常驻栏（见下方常驻顶栏），进出对话时它原地不动；
    // 只有顶栏以下的内容区做过渡：主界面轻轻缩小淡出，对话页从顶栏下沿自上而下展开并渐变显形。返回时按同一条曲线反向收回。
    // 双栏时会话列表常驻左栏，右栏永远是翻页层，进度固定为 1（旋转跨过断点时直接落位，不重放入场动画）。
    val mainReveal = remember { Animatable(if (mainListOpen) 0f else 1f) }
    LaunchedEffect(mainListOpen, twoPane) {
        if (twoPane) {
            mainReveal.snapTo(1f)
        } else {
            mainReveal.animateTo(
                targetValue = if (mainListOpen) 0f else 1f,
                animationSpec = tween(durationMillis = VaporMotion.DurationPage, easing = VaporMotion.Standard),
            )
        }
    }
    val mainLayerPresent by remember(mainListOpen) {
        derivedStateOf { mainListOpen || mainReveal.value < 0.999f }
    }
    // 顶栏左侧 主界面 Vapor logo ⇄ 对话页返回键 的协同进度：0 = 主界面（logo 原大），1 = 对话页（返回键完全滑入）。
    // 进对话：logo 原地缩小收走（不淡出），返回键从左侧滑入；标题统一由 AnimatedBarTitle 从左侧向右滑入。
    // 返回主界面：返回键向左收回，logo 原地放大回来，主界面标题也由 AnimatedBarTitle 滑入。
    // 时长 / 缓动与 AnimatedBarTitle 的标题滑动完全一致，保证「返回键和标题一起滑进来」。
    val barNavProgress = remember { Animatable(if (mainListOpen) 0f else 1f) }
    LaunchedEffect(mainListOpen, twoPane) {
        if (twoPane) {
            barNavProgress.snapTo(1f)
        } else {
            barNavProgress.animateTo(
                targetValue = if (mainListOpen) 0f else 1f,
                animationSpec = tween(durationMillis = BarNavTransitionMs, easing = VaporMotion.Standard),
            )
        }
    }
    // 从主界面点会话 / 新对话：翻页层直接落在对话页（不做页内翻页动画），再由主界面淡出、对话页展开。
    val enterChatFromMain: () -> Unit = {
        pager.jumpToChat()
        onMainListOpenChange(false)
    }
    val draggingList by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(conversationId) {
        followTail = true
    }
    // 新一轮启动（发送 / 重试 / 队列自动发送 / 插话）：无论之前滚到哪里，都回到底部展示等待与流式输出。
    LaunchedEffect(viewModel.turnStartedTick) {
        if (viewModel.turnStartedTick > 0) followTail = true
    }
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
    val lastItem = items.lastOrNull()
    // —— 朗读跟随：读到哪里，聊天页就显示到哪里 ——
    // 正在朗读的那条助手消息把「当前句」交给 ReadingFollowSession：正文渲染层据此高亮当前句并登记每块文本的位置，
    // 下面的滚动 effect 再把当前句滚进可见区。开关关闭时什么都不挂，和以前一样。
    val voiceState = viewModel.voice
    val followReadingEnabled = viewModel.settings.voice.followReading
    val readingFollowSession = remember(conversationId) { ReadingFollowSession() }
    val voiceReading = voiceState.speaking || voiceState.liveSpeaking
    // 记当前这次朗读跟的是哪条消息：实时朗读收尾（liveSpeaking 先结束、尾音还在播）或预览文本
    // 跟正文有细微排版差异导致 isSpeakingText 没匹配上时，仍保持这一条在跟随，不会中途掉回整段显示。
    var readingItemTarget by remember(conversationId) { mutableStateOf<Long?>(null) }
    val matchedReadingId = if (voiceReading) {
        items.lastOrNull { it.role == "assistant" && voiceState.isSpeakingText(it.text) }?.id
    } else {
        null
    }
    val fallbackReadingId = if (voiceReading && voiceState.liveSpeaking && viewModel.isRunning) {
        // 实时朗读刚开始（模型还没吐出完整的首句、spoken preview 还没建立）时先认当前回合的助手消息。
        items.lastOrNull { it.role == "assistant" }?.id
    } else {
        null
    }
    val keptReadingId = if (voiceReading && matchedReadingId == null && readingItemTarget != null &&
        items.any { it.id == readingItemTarget && it.role == "assistant" }
    ) {
        readingItemTarget
    } else {
        null
    }
    val readingItemId = if (voiceReading) {
        matchedReadingId ?: fallbackReadingId ?: keptReadingId
    } else {
        null
    }
    SideEffect {
        if (!voiceReading) {
            readingItemTarget = null
        } else if (readingItemId != null) {
            readingItemTarget = readingItemId
        }
    }
    val readingFollowActive = voiceReading && followReadingEnabled && readingItemId != null
    val readingSentence = voiceState.speakingSentence.ifBlank {
        // 实时朗读预览截到 40 字可能横跨两句：只取第一句 / 第一分句，避免开读瞬间先多显示再缩回去。
        val preview = voiceState.speakingPreview
        if (preview.isBlank()) "" else TtsText.splitForSpeech(preview).firstOrNull().orEmpty()
    }
    SideEffect {
        readingFollowSession.sentence = if (readingFollowActive) readingSentence else ""
        if (!readingFollowActive) readingFollowSession.clear()
    }
    DisposableEffect(readingFollowSession) {
        onDispose { readingFollowSession.clear() }
    }
    // 全屏 Logo 与抽屉头部 Logo 的动画状态：待机 AFK；运行中按 等待(轻柔呼吸) → 思考 → 搜索(工具运行) → 气泡呼吸(正文输出) 切换。
    val logoState = vaporLogoStateOf(lastItem, viewModel.isRunning)
    // 主界面筛选控制器（人格 / 模式 / 项目）与「库」回收站控制器都在 HomeUiState 里，与双栏左侧会话栏共用。
    var homeTab by remember { mutableIntStateOf(0) }
    // 自动化 · 学习：录制结束回到 Vapor 时自动切回主界面并翻到「自动化」分页（学习详情由 LearnBank.pendingOpenId 打开）。
    var homeJumpTabTick by remember { mutableIntStateOf(0) }
    val learnJumpTick = studio.unl.vapor.automation.LearnBank.jumpToAutomationTick
    LaunchedEffect(learnJumpTick) {
        // 只有确实有待打开的学习记录才跳（避免 Activity 重建后凭旧的 tick 又跳一次分页）。
        if (learnJumpTick > 0 && studio.unl.vapor.automation.LearnBank.pendingOpenId != null) {
            onMainListOpenChange(true)
            homeJumpTabTick++
        }
    }
    // 人格被删除后，主界面若正按它筛选，自动回到「全部人格」，避免列表突然空掉（预设人格不可删除，始终在可选项里）。
    LaunchedEffect(viewModel.allPersonas) {
        val current = homeState.personaFilter
        if (!current.isNullOrEmpty() && viewModel.allPersonas.none { it.id == current }) {
            homeState.personaFilter = null
        }
    }
    // 从对话页返回主界面时，把顶栏筛选切到刚离开会话所属的模式：只保留两段后，它属于哪个分页就停在哪个分页，
    // 在对话里切换过模式再返回也不会「找不到」刚才的会话。
    LaunchedEffect(mainListOpen) {
        if (mainListOpen) {
            // 离开对话页 / 新建页：取消尚未发出的临时会话开关；当前若是临时会话则离开即弃（丢弃后回到空白新建页）。
            viewModel.onMainListOpened()
            val openedId = viewModel.currentConversationId
            // 回到主界面时把顶栏筛选切到刚离开会话所属的模式（只作列表筛选）。
            // 新建页的模式由新建时当前分页决定（HomeSurface / 项目页新建都传 chatOnlyOverride = modeFilter）。
            homeState.modeFilter = if (openedId.isNotEmpty()) {
                viewModel.chatOnlyForConversation(openedId)
            } else {
                viewModel.pendingChatOnly
            }
        }
    }
    // 双栏：左侧会话栏常驻，右栏切换会话时同样把模式筛选切到该会话所属的模式（与单栏返回主界面同一规则）。
    // 只跟 conversationId 走：手动点左侧 任务/聊天 胶囊只改筛选，不会被这里覆盖（除非再切会话）。
    LaunchedEffect(twoPane, conversationId) {
        if (twoPane) {
            homeState.modeFilter = if (conversationId.isNotEmpty()) {
                viewModel.chatOnlyForConversation(conversationId)
            } else {
                viewModel.pendingChatOnly
            }
        }
    }
    // 工作过程摘要行吸顶参数：钳在顶栏下沿，摘要行自身上下留白对称 + 列表滚动信号（绘制阶段读取，不触发重组）。
    // 在尾部贴底逻辑之前建好：自动收起工作过程时两边要错开，避免互相拉扯。
    val stickyState = remember(listState) {
        ChatStickyState().apply {
            scrollSignal = {
                listState.firstVisibleItemIndex.toLong() * 1_000_000L +
                    listState.firstVisibleItemScrollOffset.toLong()
            }
            animateScrollBy = { deltaPx, spec ->
                listState.animateScrollBy(deltaPx, spec)
            }
            // 工作过程自动收起时把每帧缩掉的高度同步补进滚动，让下面的正文停在屏幕原位不被带着上移；
            // 只在对尾部跟随时生效：用户正翻看历史时不打扰阅读位置。
            scrollByRaw = { deltaPx ->
                if (followTail) listState.dispatchRawDelta(deltaPx) else 0f
            }
        }
    }
    // 主界面项目筛选（菜单与筛选 → 项目页签）：在 HomeUiState.projectFilter（与双栏左侧会话栏共用）。
    val contentTick = (lastItem?.let { it.text.length * 31 + it.thinking.length * 7 + it.tools.size * 3 } ?: 0) +
        (if (lastItem?.pending == true) 1 else 0)
    // 经验卡建议是否跟在当前会话最后一条助手消息后面（列表里会多出这一项，跟随滚动要把它的下标算进去）。
    val experienceSuggestionVisible = experienceSuggestion != null &&
        experienceSuggestion.conversationId == conversationId &&
        items.lastOrNull()?.id == experienceSuggestion.assistantItemId
    // 「推测三个问题」是否跟在当前会话最后一条助手消息后面（同样会在列表末尾多出一项）。
    val followUpSuggestionsVisible = suggestThreeQuestionsOn &&
        followUpSuggestions != null &&
        followUpSuggestions.conversationId == conversationId &&
        items.lastOrNull()?.id == followUpSuggestions.assistantItemId
    // 末尾附带的建议卡片数量（经验卡 / 猜你想问），滚动到尾部时要把它们占的下标算进去。
    val trailingSuggestionCount = (if (experienceSuggestionVisible) 1 else 0) +
        (if (followUpSuggestionsVisible) 1 else 0)
    LaunchedEffect(
        listState,
        items.size,
        tailLazyIndex,
        lastItem?.role,
        contentTick,
        followTail,
        experienceSuggestionVisible,
        followUpSuggestionsVisible,
        readingFollowActive,
    ) {
        if (items.isEmpty()) return@LaunchedEffect
        if (lastItem?.role == "user") followTail = true
        // 手指拖动或惯性滑动期间绝不自动滚动，避免把用户正在进行的滚动拽回底部；
        // 跟随时贴住最后一条消息的底部（长回答超过一屏也始终显示最新几行）。
        // 朗读跟随期间滚动位置交给朗读句，贴底跟随让位，避免两边来回抢。
        if (followTail && !readingFollowActive && !listState.isScrollInProgress) {
            listState.scrollToTail(tailLazyIndex + trailingSuggestionCount, animated = false)
        }
    }
    // 末条消息排完版后高度还会变：流式收尾时左下角操作条（复制/朗读/重新生成等）挂到正文下面、
    // 末尾建议卡出现，都会把底边往下撑。上一个 effect 跑在重新排版之前，量到的是旧高度，
    // 操作条就被顶到可视区外只剩文字。这里盯住「尾部项底边 - 正文底边」的溢出量，
    // 跟随状态下一旦被撑出屏就再贴回底边，把按钮露出来；用户自己往上滑过（followTail=false）则不打扰。
    LaunchedEffect(listState, tailLazyIndex, trailingSuggestionCount, readingFollowActive) {
        if (items.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            // 工作过程正在自动收起时让位：收起动画自己按帧把缩掉的高度补进滚动、让正文停在屏幕原位，
            // 这里再贴底会把它拉回去，两边抵消后到动画结束会猛地向上抽一下。
            // 读取收起计数：动画结束计数归零时 flow 会重新算一次溢出，再把操作条稳稳露出来。
            if (stickyState.autoFoldsInProgress > 0) return@snapshotFlow 0
            if (readingFollowActive || !followTail) return@snapshotFlow 0
            val info = listState.layoutInfo
            val target = tailLazyIndex + trailingSuggestionCount
            val tail = info.visibleItemsInfo.lastOrNull { it.index == target } ?: return@snapshotFlow 0
            val contentBottom = info.viewportEndOffset - info.afterContentPadding
            (tail.offset + tail.size - contentBottom).coerceAtLeast(0)
        }
            .distinctUntilChanged()
            .collect { overflow ->
                if (overflow > 0 && followTail && !readingFollowActive && !listState.isScrollInProgress &&
                    stickyState.autoFoldsInProgress == 0
                ) {
                    listState.scrollToTail(tailLazyIndex + trailingSuggestionCount, animated = false)
                }
            }
    }
    // 输入法弹起 / 收起、输入区长高（多行输入、附件、答题面板）都会改变正文可视区的底边（视口底 − 底部留白）：
    // 底边收缩（键盘弹起、输入框长高）时按差值同步补滚，让正文跟着输入框一起上移——贴底跟随时最后一条仍贴着
    // 输入框上沿，上翻历史时当前看的那段也停在输入框上方、不被输入框压住。
    // 底边回扩（键盘收起、发送后输入框变矮）时：贴底跟随时 LazyList 量到尾部空出来会自己回滚补齐全新底边，
    // 这里再反向补滚会多退一截，把最后一条消息的底边顶进输入框 / 屏幕外（看着像最下方没显示全、留了一点）；
    // 只有上翻历史（没在跟随）时才反向补滚，让当前看的那段跟着输入框一起回落。
    LaunchedEffect(listState) {
        var lastContentBottom = -1
        snapshotFlow {
            val info = listState.layoutInfo
            info.viewportEndOffset - info.afterContentPadding
        }.collect { contentBottom ->
            val previous = lastContentBottom
            lastContentBottom = contentBottom
            // 首帧（0）或列表还没排版时不参与；拖动 / 惯性滑动中不打扰用户。
            if (previous <= 0 || contentBottom <= 0 || contentBottom == previous || listState.isScrollInProgress) {
                return@collect
            }
            // 同步补滚（不走 scroll 互斥锁的挂起滚动，避免和「贴底跟随 / 回到底部」的滚动互相取消）：
            // 底边收缩 → 向前滚同样的距离；底边回扩 → 仅上翻历史时反向滚回，贴底跟随交给列表自身回退。
            val delta = previous - contentBottom
            if (delta > 0 || !followTail) {
                listState.dispatchRawDelta(delta.toFloat())
            }
        }
    }
    // 用户向上翻看历史（跟随已暂停且下方还有内容）时，右下角给出快速回到底部的入口。
    val showJumpToTail = items.isNotEmpty() && !followTail && listState.canScrollForward

    val density = LocalDensity.current
    val jumpTolerancePx = with(density) { 2.dp.roundToPx() }
        // 悬浮「上一条信息」按钮是否可用：最顶部的可见消息还有上文可跳——当前消息只露出一半时可滚回它的开头；
        // 若它已停在顶栏下沿的静止位置（消息开头正好露出），则跳到上一条消息。首条消息已停在开头时为 false。
        val canJumpPrev by remember(listState, windowHeaderCount, jumpTolerancePx) {
            derivedStateOf {
                val info = listState.layoutInfo
                val firstMsg = info.visibleItemsInfo.firstOrNull { it.index >= windowHeaderCount }
                    ?: return@derivedStateOf false
                val atRest = firstMsg.offset <= info.beforeContentPadding + jumpTolerancePx
                if (atRest) firstMsg.index > windowHeaderCount else firstMsg.index >= windowHeaderCount
            }
        }
        val statusTopDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
        val navBottomDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
        // 关闭模糊（手动禁用或省电模式自动禁用）时吸顶摘要行改用抠底+渐隐退路，上边距略微增大一点。
        val stickyTopMargin = if (VaporEffects.blurEnabled) 0.dp else 6.dp
        stickyState.pinTopPx = with(density) { (statusTopDp + VaporSize.BarHeight + stickyTopMargin).toPx() }
        // 吸顶摘要行期间顶部模糊带的下边界（恒定：贴紧顶栏 → 摘要行底 → 再渐隐一段）。
        val bandEndPx = stickyState.bandEndPx
        val bandActive = bandEndPx > 0.5f && VaporEffects.blurEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val bandBottomDp = with(density) { bandEndPx.toDp() }
        // 吸顶期间把顶栏同一条渐变模糊延伸到摘要行底部再渐隐，不额外叠第二层模糊；
        // 吸顶 / 取消吸顶时用短动画平滑过渡，避免模糊带和遮罩突然跳变。
        val targetTopEdgeExtentDp = if (bandActive) {
            bandBottomDp + StickyBackdropFade
        } else {
            statusTopDp + VaporSize.BarHeight + 12.dp
        }
        val topEdgeExtentDp by animateDpAsState(
            targetValue = targetTopEdgeExtentDp,
            animationSpec = tween(durationMillis = VaporMotion.DurationSymbol, easing = VaporMotion.Standard),
            label = "sticky_top_edge_extent",
        )
        var bottomBarPx by remember { mutableIntStateOf(0) }
        val bottomBarHeightDp = with(density) { bottomBarPx.toDp() }
        val bottomFadeDp = (bottomBarHeightDp - navBottomDp).coerceAtLeast(0.dp)
        // 底部渐隐/模糊带：从输入框背景约一半高度处到屏幕底部，固定高度，不随输入框内容伸缩缩放。
        val bottomBlurHeightDp = navBottomDp + 72.dp
        val windowHeightPx = LocalWindowInfo.current.containerSize.height.toFloat()
        // 朗读跟随滚动：当前句所在文本块不在安全可见区（顶栏下沿 ~ 输入区上沿）时，把那一句滚到舒服的位置。
        // 已经在可见区内不动，避免每换一句就轻微挪一下；用户手指拖动中不打扰。
        LaunchedEffect(
            listState,
            readingFollowActive,
            readingFollowSession,
            readingSentence,
            voiceState.speakingIndex,
        ) {
            if (!readingFollowActive || readingSentence.isBlank()) return@LaunchedEffect
            // 新的一句可能落在刚排版出来的块里：等它登记进会话（最多等一小会儿，等不到就算了）
            val bounds = withTimeoutOrNull(1200L) {
                snapshotFlow { readingFollowSession.findBounds(readingSentence) }
                    .first { it != null }
            } ?: return@LaunchedEffect
            if (listState.isScrollInProgress) return@LaunchedEffect
            val topSafe = with(density) { (statusTopDp + VaporSize.BarHeight + 12.dp).toPx() }
            val bottomSafe = windowHeightPx - bottomBarPx - with(density) { 12.dp.toPx() }
            if (bottomSafe - topSafe < 80f) return@LaunchedEffect
            val span = bottomSafe - topSafe
            if (bounds.top >= topSafe && bounds.bottom <= bottomSafe) return@LaunchedEffect
            val targetTop = if (bounds.top < topSafe) {
                topSafe + span * 0.12f
            } else {
                topSafe + span * 0.66f - bounds.height
            }
            val delta = bounds.top - targetTop
            if (kotlin.math.abs(delta) < 4f) return@LaunchedEffect
            listState.animateScrollBy(delta, tween(durationMillis = 280, easing = VaporMotion.EmphDecelerate))
        }
        // 对话页内容挂载条件：历史恢复完成，或用户主动点了「新建对话」（不等会话列表恢复，首屏立刻可用），
        // 或新对话已经发出首条消息建出了当前会话（此时 items 非空，恢复尚未结束时也要把对话页挂出来）。
        // 恢复完成前 conversations 还是空的，若此时直接渲染 EmptyStage，有上次会话的用户会看到欢迎页闪一下再被替换。
        val chatReady = viewModel.restoreDone || viewModel.newChatRequested || items.isNotEmpty()
        // 空会话（「有什么可以帮你」介绍页）：输入框搬到页面中央，底部不再保留输入区；发第一条消息后回到底部。
        // 正在懒加载消息正文的会话不算空会话，先显示加载占位。
        val introVisible = chatReady && items.isEmpty() && !conversationLoading

        // —— 新对话首屏 → 对话页的衔接（在空会话里发出第一条消息时）——
        // 第一步（introExit 0→1）：首屏（居中的聊天框 + Logo + 上方多选项）自下而上以竖向渐变淡出；
        // 第二步（chatEnter 0→1）：对话页正文与底部输入区从下方上移渐显。
        // 其它切换（点开已有会话 / 回到新对话页 / 恢复历史）不播过渡，直接落到终态。
        val introExit = remember { Animatable(0f) }
        val chatEnter = remember { Animatable(1f) }
        var introExiting by remember { mutableStateOf(false) }
        // 由输入框的 onSend 置位：只有「空会话里发出的消息真的生成了会话」才播过渡（没配模型等发送失败不会误触发）。
        var firstSendFromIntro by remember { mutableStateOf(false) }
        // 底部输入区仅在有消息且首屏退场结束后挂载（退场期间 chatEnter=0 本就不可见，提前挂载只会白做一份输入框组合、抢帧）。
        val bottomDockVisible = chatReady && items.isNotEmpty() &&
            chatContentShouldMount(introVisible, introExiting, firstSendFromIntro)
        // 首屏顶部的四个快捷按钮（网络搜索 / 屏幕 / 人格 / 工具）随首屏一起布局，不再依赖独立面板的显隐判断。
        LaunchedEffect(conversationId, items.isNotEmpty(), chatReady) {
            if (firstSendFromIntro) {
                // 顺序讲究：先把正文 / 底部输入区藏到 0（此时首屏还在、flag 仍为 true），再切到退场层，最后才清 flag，
                // 期间「introVisible || introExiting || firstSendFromIntro」始终为真，不会闪出一帧空屏或未对齐的画面。
                chatEnter.snapTo(0f)
                introExit.snapTo(0f)
                introExiting = true
                firstSendFromIntro = false
                introExit.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = IntroExitDurationMillis, easing = VaporMotion.EmphAccelerate),
                )
                introExiting = false
                chatEnter.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = ChatEnterDurationMillis, easing = VaporMotion.EmphDecelerate),
                )
            } else {
                introExiting = false
                if (introExit.value != 0f) introExit.snapTo(0f)
                if (chatEnter.value != 1f) chatEnter.snapTo(1f)
            }
        }
        
        // ask_question 不再弹独立对话框：问题与选项作为一张上滑面板贴在聊天输入框上方，
        // 自定义答案直接在主输入框里输入并发送。这里持有答题进度状态，供面板与输入框共享。
        val pendingAsk = viewModel.pendingAskQuestionFor(viewModel.currentConversationId)
        val liveAskState = remember(pendingAsk?.id) { pendingAsk?.let { AskQuestionDraftState(it) } }
        var lastAskState by remember { mutableStateOf<AskQuestionDraftState?>(null) }
        LaunchedEffect(liveAskState) { if (liveAskState != null) lastAskState = liveAskState }
        var askDraftResetKey by remember { mutableIntStateOf(0) }
        val submitAskCustomAnswer: (String) -> Unit = { customText ->
            val state = liveAskState
            if (state != null) {
                state.submitCustom(customText) { answers ->
                    viewModel.submitAskQuestion(state.pendingId, answers)
                }
                askDraftResetKey += 1
            }
        }

        val composerNotices: @Composable () -> Unit = {
            val currentError = viewModel.error
            if (currentError != null) {
                VaporInlineNotice(
                    text = currentError,
                    modifier = Modifier.padding(horizontal = VaporSize.ChatBarPadding, vertical = 4.dp),
                    tone = InlineNoticeTone.Error,
                    onDismiss = { viewModel.dismissError() },
                )
            }
            // 其他会话挂起的 ask_question：应用内提醒条，点击回到对应会话作答。
            AskQuestionNoticeHost(
                notices = viewModel.pendingAskNotices,
                onOpen = { viewModel.openPendingAskConversation(it) },
                modifier = Modifier.padding(horizontal = VaporSize.ChatBarPadding, vertical = 4.dp),
            )
            // 自动总结标题失败时的短暂提示：几秒后自动收起，点「重试」再试一次。
            viewModel.titleSummaryFailureUi?.let { failure ->
                key(failure.id) {
                    TitleSummaryFailureBanner(
                        failure = failure,
                        onRetry = { viewModel.retryTitleSummary() },
                    )
                }
            }
            // 开启分支成功后的短暂提示：说明已复制到新会话、原会话保留，可直接返回原会话。
            viewModel.branchCreatedUi?.takeIf { it.conversationId == conversationId }?.let { notice ->
                key(notice.id) {
                    BranchCreatedBanner(
                        notice = notice,
                        onReturn = { viewModel.returnToBranchSource() },
                        onDismiss = { viewModel.dismissBranchCreated() },
                    )
                }
            }
            // 新建页沿用原会话配置的提示：说明模式 / 人格 / 知识库 / 项目来自原会话，可在这里调整后再发送。
            viewModel.newChatCarryNotice?.takeIf { conversationId.isEmpty() }?.let { notice ->
                key(notice.id) {
                    NewChatCarryBanner(
                        notice = notice,
                        onDismiss = { viewModel.dismissNewChatCarryNotice() },
                    )
                }
            }
            // 离线语音反馈（未下载模型 / 缺少麦克风权限 / 识别失败）：带「去下载」可一键打开模型弹层。
            viewModel.voice.feedback?.let { voiceFeedback ->
                VoiceFeedbackBanner(
                    feedback = voiceFeedback,
                    onAction = { modelId ->
                        voiceSheetHighlight = modelId
                        showVoiceSheet = true
                    },
                    onDismiss = { viewModel.voice.dismissFeedback() },
                    horizontalPadding = VaporSize.ChatBarPadding,
                )
            }
            // 持续目标（Goal）：当前会话有目标时贴在输入框上方常驻（模型默认调 create_goal 或 /goal 建的都在这里），
            // 收起态一行状态 + 目标，点开展开进度 / 约束并操作暂停 / 继续推进 / 清除；随 goalRevision 刷新。
            val goalRevision = viewModel.goalRevision
            val goal = remember(conversationId, goalRevision) {
                viewModel.goalForConversation(conversationId)
            }
            if (goal != null) {
                GoalStrip(
                    goal = goal,
                    onPause = { viewModel.pauseCurrentGoal(conversationId) },
                    onResume = { viewModel.resumeCurrentGoal(conversationId) },
                    onClear = { viewModel.clearCurrentGoal(conversationId) },
                    modifier = Modifier.padding(
                        start = VaporSize.ChatBarPadding,
                        end = VaporSize.ChatBarPadding,
                        bottom = 6.dp,
                    ),
                )
            }
            if (viewModel.queuedMessages.isNotEmpty()) {
                ChatQueueStrip(
                    queued = viewModel.queuedMessages,
                    running = viewModel.isRunning,
                    onSteer = { viewModel.sendQueuedNow(it) },
                    onRecall = { viewModel.recallQueued(it) },
                    onRemove = { viewModel.removeQueued(it) },
                    modifier = Modifier.padding(
                        start = VaporSize.ChatBarPadding,
                        end = VaporSize.ChatBarPadding,
                        bottom = 6.dp,
                    ),
                )
            }
        }

        // introStage：同一套输入区在新建页首屏（true）和对话页底部（false）各挂一份，首屏的模型 / 命令弹层走固定高度 + 独立悬浮居中。
        val composerContent: @Composable (Boolean) -> Unit = { introStage ->
            // 建议新开会话：轮次/上下文/缓存/压缩任一命中都会给出；运行中、压缩中、等用户回答或还有排队消息时先不打扰。
            val suggestion = viewModel.newChatSuggestion?.takeIf {
                !viewModel.isRunning &&
                    !viewModel.compacting &&
                    viewModel.pendingAskQuestionFor(viewModel.currentConversationId) == null &&
                    viewModel.queuedMessages.isEmpty() &&
                    editingTarget == null
            }
            Composer(
                suggestion = suggestion,
                draftKey = conversationId,
                // 当前人格名：默认人格为 null（占位显示「和Vapor对话」），自定义人格显示「和{名字}对话」。
                personaName = viewModel.activePersona?.name,
                onStartNewChat = { viewModel.startNewChatFromSuggestion() },
                onDismissSuggestion = { viewModel.dismissNewChatSuggestion() },
                settings = viewModel.settings,
                running = viewModel.isRunning,
                stats = viewModel.contextStats,
                contextWindow = effectiveContextLength(viewModel.settings.activeModel),
                compacting = viewModel.compacting,
                canCompactContext = viewModel.items.isNotEmpty() && !viewModel.isRunning && !viewModel.compacting,
                onCompactContext = { viewModel.compactCurrentContext() },
                onSelectModel = { providerId, modelId -> viewModel.selectModel(providerId, modelId) },
                onSelectEffort = { option -> viewModel.selectEffort(option.level.name) },
                onOpenAllModels = { modelSheetVisionOnly = false; showModelSheet = true },
                onTogglePinnedModel = { providerId, modelId -> viewModel.togglePinnedModel(providerId, modelId) },
                onSend = { text ->
                    // 空会话首屏发出的第一条消息：发送成功后由上面的过渡协程接管画面切换（首屏向上渐隐 → 正文向上渐出）。
                    val fromIntro = viewModel.items.isEmpty() && viewModel.currentConversationId.isEmpty()
                    viewModel.send(text)
                    if (fromIntro && viewModel.currentConversationId.isNotEmpty() && viewModel.items.isNotEmpty()) {
                        firstSendFromIntro = true
                    }
                },
                onSendInterrupt = { viewModel.sendInterrupting(it) },
                onStop = { viewModel.stop() },
                onOpenSettings = onOpenSettings,
                attachments = viewModel.pendingAttachments,
                attachmentBusy = viewModel.attachmentBusy,
                onAttachUris = { uris -> viewModel.attachUris(uris) },
                onRemoveAttachment = { id -> viewModel.removePendingAttachment(id) },
                knowledgeEnabled = viewModel.settings.knowledge.enabled,
                selectedKnowledgeBaseIds = viewModel.selectedKnowledgeBaseIds,
                knowledgeRevision = viewModel.knowledgeRepository.revision.collectAsState().value,
                loadKnowledgeBases = { viewModel.knowledgeRepository.listAllBases() },
                onKnowledgeSelectionChange = { ids -> viewModel.setSelectedKnowledgeBases(ids) },
                queued = viewModel.queuedMessages,
                queueRecall = viewModel.queueRecall,
                onConsumeQueueRecall = { viewModel.consumeQueueRecall() },
                voice = viewModel.voice,
                onOpenVoiceModels = { modelId ->
                    voiceSheetHighlight = modelId
                    showVoiceSheet = true
                },
                askQuestionActive = liveAskState != null,
                askDraftResetKey = askDraftResetKey,
                onSubmitAskText = submitAskCustomAnswer,
                // 输入框内编辑已发出的用户消息：原文回填输入框，发送即按修改后的内容重新提问。
                editTarget = editingTarget,
                onCancelEdit = { editingItemId = null },
                onSubmitEdit = { text ->
                    val targetId = editingItemId
                    editingItemId = null
                    if (targetId != null) viewModel.editUserMessage(targetId, text)
                },
                // 聊天框选取技能：斜杠面板「技能」分区选中后出胶囊，发送时正文直接进本轮提示词。
                skills = remember(viewModel.skillsRevision) { viewModel.skillInfos() },
                selectedSkills = viewModel.selectedSkills,
                onToggleSkill = { name -> viewModel.toggleSkillSelection(name) },
                onClearSkills = { viewModel.clearSelectedSkills() },
                onVoiceCancelArmedChange = { voiceCancelArmed = it },
                introStage = introStage,
            )
        }

        // 新建页聊天框下方展示的 token 估算：按首轮真实请求口径（系统提示词 + 随请求下发的全部工具声明，
        // 见 viewModel.initialPromptTokens()），随快照依赖的状态在后台线程异步重算（见 IntroPromptTokensEffect）。
        // 值只在 IntroStage 里读取，重算不牵引整页重组、也不占切换开关 / 模式那一帧的主线程。
        val introPromptTokens = remember { mutableStateOf<Int?>(null) }
        IntroPromptTokensEffect(viewModel, introPromptTokens)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(VaporColors.Surface)
                .imePadding(),
        ) {
            // 翻页层（虚拟屏页(0) ⇄ 对话页(1) ⇄ 工作台页(2)）：主界面在下面时整层收起不可见；
            // 点主界面的会话时从顶部向下展开（纵向裁切随 mainReveal 增大 + 整体淡入 + 轻微自上落下），
            // 不做横向推屏。clipToBounds 必须保留：翻到对话页 / 工作台页后虚拟屏页平移在左侧屏外（translationX = -宽度），
            // 横屏双栏时内容层左让出侧栏宽度，没有裁剪它会正好压在左侧会话栏上「浮」出来（主界面在屏内时也会透出虚拟屏槽位残影）。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val reveal = mainReveal.value.coerceIn(0f, 1f)
                        // 整页始终铺满屏幕（只做淡入 + 轻微缩放，不裁切、不上移），切换时底部不会露出下层背景。
                        alpha = (reveal / 0.55f).coerceIn(0f, 1f)
                        val s = 0.988f + 0.012f * reveal
                        scaleX = s
                        scaleY = s
                    }
                    .clipToBounds()
                    .then(if (mainListOpen) Modifier else Modifier.vaporPagerSwipe(pager)),
            ) {
            // 虚拟屏页（第 0 页）：整页只有虚拟屏槽位；从对话页向右滑出，向左滑回对话页。
            // 低版本 Android（API < 34）没有后台虚拟屏：翻页区间已收窄到 对话页 ⇄ 工作台页，这一页不组合任何内容。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationX = -pager.progress.floatValue * size.width },
            ) {
                if (LowSdkPolicy.supportsVirtualDisplay) VirtualScreenPage(
                    active = pager.settledPage == VaporPage.VIRTUAL,
                    appearance = viewModel.appearance.withPersonaBackground(viewModel.activePersona?.id, VaporColors.isLight),
                    onFullscreenChange = { pager.fullscreenOpen = it },
                    expandProgress = virtualExpandProgress,
                    onOpenVirtualPage = {
                        // 模型调 display_present 时用户可能停在别的页（或主界面会话列表）：把虚拟屏页滑进来显示全屏接管画面。
                        if (mainListOpen) onMainListOpenChange(false)
                        pager.openVirtual()
                    },
                    currentConversationId = conversationId,
                    onOpenConversation = { targetConvId ->
                        // 虚拟屏槽位不属于当前会话：直接切到发起该任务的会话并回到对话页。
                        if (targetConvId != viewModel.currentConversationId) viewModel.selectConversation(targetConvId)
                        if (mainListOpen) onMainListOpenChange(false)
                        pager.openChat()
                    },
                    onReturnToConversation = {
                        if (mainListOpen) onMainListOpenChange(false)
                        pager.openChat()
                    },
                )
            }

            // 对话页（第 1 页）：夹在虚拟屏页与工作台页之间，随翻页进度左右平移；向右滑出虚拟屏页，向左滑出进工作台。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // 不钳制进度：拉过边界时的少量橡皮筋越界位移要真实画出来，松手由弹簧弹回。
                    .graphicsLayer { translationX = (1f - pager.progress.floatValue) * size.width },
            ) {
            // 正文层铺满整屏：顶部做真实渐变模糊（与主界面同一套参数：状态栏 + 顶栏 + 12dp 渐隐、EdgeBlurRadius），
// 半透明渐隐由根层的顶栏遮罩叠加（浅色对话页与浅色主界面同一条遮罩曲线）。
            // 壁纸与页面底色不在这里画：全应用只有根容器那一份壁纸（VaporApp），聊天页 / 工作台页都保持透明叠在上面。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .vaporEdgeBlur(
                        topExtent = topEdgeExtentDp,
                        // 首屏退场期间底部输入区还没挂载：不提前开启底部模糊带，等正文入场时再一起出现。
                        bottomExtent = if (bottomDockVisible) bottomBlurHeightDp else 0.dp,
                        topRadius = VaporSize.EdgeBlurRadius,
                        bottomRadius = VaporSize.EdgeBlurRadius,
                        topMaxAlpha = 0f,
                        bottomMaxAlpha = 0f,
                    ),
            ) {
                // 等本地会话恢复完成（或用户主动开了新对话）再决定渲染欢迎页还是会话内容。
                if (chatReady) {
                    // 首屏（IntroStage）放在 key(conversationId) 之外：空会话发出第一条消息会立刻建出新会话 id，
                    // 若跟着 key 一起重建，PeekVaporLogo 的旋转相位 / VaporLogoMotion 会重新归零，退场时云朵会「卡/跳」一下。
                    // 首屏退场期间（introExiting）继续留在屏上播竖向渐隐；firstSendFromIntro 也算在内：
                    // 从发送到过渡协程接管之间的那一两帧，首屏不能先消失。
                    if (introStageShouldMount(introVisible, introExiting, firstSendFromIntro)) {
                        IntroStage(
                            playing = pager.settledPage == VaporPage.CHAT,
                            onOpenHome = { pager.openVirtual() },
                            onOpenWorkspace = { pager.openWorkspace() },
                            // 两侧翻页入口的显示状态（右侧「工作台 / 浏览器」、左侧「虚拟屏」显隐）：
                            // 传读取器、由 IntroStage 在自己的重组作用域里读，切开关 / 切模式只重组首屏本身，
                            // 不牵连整张对话页（避免抢帧让 Logo 位移动画卡一下）。
                            linkState = { introLinks },
                            banners = composerNotices,
                            // 一排统一快捷按钮（网络搜索 / 屏幕 / 人格 / 工具能力 / 经验库 / 库）整体上提 48dp，靠得更近 Logo 而不挤压输入框。
                            topOptions = {
                                IntroOptionsMenu(
                                    viewModel = viewModel,
                                    onOpenSettings = onOpenSettings,
                                    // 首屏退场时：快捷入口在 Logo / 聊天框扫完之后跟着淡出。
                                    exitProgress = if (introExiting || firstSendFromIntro) ({ introExit.value }) else null,
                                    modifier = Modifier.offset(y = (-48).dp),
                                )
                            },
                            exitProgress = if (introExiting || firstSendFromIntro) ({ introExit.value }) else null,
                            // 聊天框下方展示首轮请求 token 估算（系统提示词 + 随请求下发的工具声明，后台异步重算）。
                            promptTokens = { introPromptTokens.value },
                            composer = { composerContent(true) },
                            petBrandKey = chatPetBrandKey,
                            voiceActive = viewModel.voice.recording || viewModel.voice.transcribing || viewModel.voice.correcting,
                            voiceOverlay = {
                                VoiceListeningOverlay(
                                    voice = viewModel.voice,
                                    cancelArmed = voiceCancelArmed,
                                )
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = statusTopDp + VaporSize.BarHeight, bottom = navBottomDp),
                        )
                    }
                    // 切换对话直接整段换成目标会话：不做交叉淡化 / 位移，也不保留旧会话的列表，
                    // 旧会话的行随 key 一起销毁，不会和新会话的内容叠在同一屏上。
                    key(conversationId) {
                        // 首屏退场期间正文与底部输入区都先不挂载（此时本就不可见），退场结束后再挂载、由 chatEnter 驱动上移渐显；
                        // 避免退场那一帧同时组合整列消息 + 第二份输入框抢帧，让正在渐隐的 Logo 动画卡一下。
                        val chatContentMounted = chatContentShouldMount(introVisible, introExiting, firstSendFromIntro)
                        if (chatContentMounted && conversationLoading) {
                            // 摘要态会话正在读取消息正文：居中显示云朵加载占位（不挂列表 / 输入区）。
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = statusTopDp + VaporSize.BarHeight, bottom = navBottomDp),
                                contentAlignment = Alignment.Center,
                            ) {
                                VaporLogoLoadingState(verticalPadding = 0.dp)
                            }
                        } else if (chatContentMounted) {
                            val lastUserIndex = items.indexOfLast { it.role == "user" }
                            // 只把窗口内的消息交给 LazyColumn；items 是不可变列表，窗口或内容变化时重新切一份引用很便宜。
                            val visibleItems = remember(items, windowStart) {
                                if (windowStart == 0) items else items.subList(windowStart, items.size).toList()
                            }
                            // 列表 key 按会话树槽位（父节点 + 角色）取，不按消息 id：切换候选回复 / 重新生成时同一槽位
                            // 只是换了节点，用槽位 key 让 LazyColumn 原地换内容，而不是删旧行插新行（旧行消失动画的残影会和
                            // 新行叠在同一位置，导致文字、操作条重叠）。
                            val visibleKeys = remember(visibleItems) { visibleSlotKeys(visibleItems) }
                            CompositionLocalProvider(
                                LocalChatStickyState provides stickyState,
                            ) {
                                LazyColumn(
                                    // 从新对话首屏开聊时：正文由 chatEnter 驱动自下而上渐显；其余时候该层恒为 alpha=1 / 位移 0。
                                    // firstSendFromIntro 期间强制为 0：过渡协程还没把 chatEnter 归零前的这一两帧正文不能被看见。
                                    modifier = Modifier
                                        .fillMaxSize()
                                        // 正文层只上移不淡入：里面可能有工作过程的云朵 Logo，云朵永远不半透明。
                                        .chatEnterLayer({ if (firstSendFromIntro) 0f else chatEnter.value }, fade = false),
                                    state = listState,
                                    contentPadding = PaddingValues(
                                        start = VaporSize.ChatContentPadding,
                                        end = VaporSize.ChatContentPadding,
                                        // 顶部留出状态栏 + 顶栏，底部留出输入区：首尾内容不被栏遮住。
                                        top = statusTopDp + VaporSize.BarHeight + 12.dp,
                                        bottom = bottomBarHeightDp + 12.dp,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    // 窗口外还有更早的消息：列表最顶部放一行无背景的居中「加载更早消息」。
                                    if (windowHeaderCount > 0) {
                                        item(key = "chat-load-earlier", contentType = "chat-load-earlier") {
                                            ChatMoreButton(
                                                text = "加载更早消息",
                                                onClick = {
                                                    val delta = windowStart.coerceAtMost(CHAT_WINDOW_PAGE)
                                                    val newStart = windowStart - delta
                                                    // 窗口扩一页后，把视图落到新补进来那一页的第一条（滚动在 LaunchedEffect 里做）。
                                                    pendingEarlierTarget = newStart
                                                    windowStartFixed = newStart
                                                },
                                            )
                                        }
                                    }
                                    itemsIndexed(
                                        items = visibleItems,
                                        key = { index, item -> visibleKeys.getOrElse(index) { item.id } },
                                    ) { index, item ->
                                        val globalIndex = windowStart + index
                                        // 行入场 / 移位动画的 Modifier 固定复用一份：流式每个 token 都会重组列表内容，
                                        // 每次新建 Modifier.animateItem 会让所有可见行参数变化而跟着整行重组，滚动时卡顿。
                                        val rowAnimateModifier = remember {
                                            Modifier.animateItem(
                                                fadeInSpec = tween(VaporMotion.DurationEnter, easing = VaporMotion.Decelerate),
                                                placementSpec = tween(VaporMotion.DurationPage, easing = VaporMotion.Standard),
                                            )
                                        }
                                        // 槽位 key 不变、节点 id 变了（切换候选回复 / 重新生成 / 编辑）：按消息 id 播一次淡入上移 / 淡出上移，
                                        // 重试或切换分支会话时不会瞬间硬切；行内临时状态（已复制提示、展开状态、预览等）仍随 id 重建不串味。
                                        AnimatedContent(
                                            targetState = item,
                                            contentKey = { it.id },
                                            transitionSpec = {
                                                (fadeIn(tween(VaporMotion.DurationEnter, easing = VaporMotion.Decelerate)) +
                                                    slideInVertically(tween(VaporMotion.DurationEnter, easing = VaporMotion.Decelerate)) { it / 24 }) togetherWith
                                                    (fadeOut(tween(VaporMotion.DurationControl, easing = VaporMotion.Accelerate)) +
                                                        slideOutVertically(tween(VaporMotion.DurationControl, easing = VaporMotion.Accelerate)) { -it / 24 })
                                            },
                                            label = "chatMessageSwap",
                                        ) { rowItem ->
                                        val swipe = if (rowItem.role == "assistant" && !rowItem.pending) viewModel.branchSwipeInfo(rowItem.id) else null
                                        key(rowItem.id) {
                                        ChatMessageRow(
                                            item = rowItem,
                                            swipeIndex = swipe?.index ?: -1,
                                            swipeCount = swipe?.count ?: 0,
                                            onSwipePrev = { viewModel.switchSiblingBranch(rowItem.id, -1) },
                                            onSwipeNext = { viewModel.switchSiblingBranch(rowItem.id, 1) },
                                            latestTurn = globalIndex >= lastUserIndex,
                                            idle = idle,
                                            suppressWaiting = globalIndex > 0 && items[globalIndex - 1].notice?.retrying == true,
                                            onRetry = requestRegenerate,
                                            onContinue = { viewModel.continueLastTurn(rowItem.id) },
                                            onRegenerate = requestRegenerate,
                                            onEdit = { editingItemId = it },
                                            // 开启分支：把到这条消息为止的上下文复制成独立新会话并立即切过去。
                                            onBranch = { target -> viewModel.forkToNewConversation(target) },
                                            // 用这条消息开新对话：回到新建页、正文填入输入框，并沿用本会话配置。
                                            onNewChatFromMessage = { target -> viewModel.openNewChatWithMessage(target) },
                                            speaking = viewModel.voice.isSpeakingText(rowItem.text),
                                            onSpeak = { viewModel.toggleSpeak(rowItem.text) },
                                            readingFollow = if (readingFollowActive && rowItem.id == readingItemId) readingFollowSession else null,
                                            onOpenKnowledgeRef = { knowledgeRefPreview = it },
                                            onDeleteTurn = { target ->
                                                val later = viewModel.laterTurnCount(target)
                                                viewModel.showPrompt(
                                                    title = if (later > 0) "删除对话？" else "删除本轮对话？",
                                                    message = if (later > 0) {
                                                        "删除这条消息及之后 ${later + 1} 轮对话，不可恢复。"
                                                    } else {
                                                        "删除这条消息和本轮回复，不可恢复。"
                                                    },
                                                    tone = VaporPromptTone.Error,
                                                    eyebrow = "对话",
                                                    confirmText = "删除",
                                                    dismissText = "取消",
                                                    danger = true,
                                                    onConfirm = { viewModel.deleteTurnFrom(target) },
                                                )
                                            },
                                            assistantAvatar = chatAssistantAvatar,
                                            userAvatar = chatUserAvatar,
                                            // 消息行不配消失动画（fadeOutSpec = null）：删掉的行立即消失，不留一层淡出的旧画面；
                                            // 切换候选回复 / 删行时旧行残影不会和新行叠在同一位置。
                                            modifier = rowAnimateModifier,
                                        )
                                        }
                                        }
                                    }
                                    // 经验卡建议：只跟在最后一条助手正文后面，随对话流一起滚动（不弹居中确认框）。
                                    if (experienceSuggestion != null &&
                                        experienceSuggestion.conversationId == conversationId &&
                                        items.lastOrNull()?.id == experienceSuggestion.assistantItemId
                                    ) {
                                        item(
                                            key = "experience-suggestion-${experienceSuggestion.assistantItemId}",
                                            contentType = "experience-suggestion",
                                        ) {
                                            ExperienceSuggestionCard(
                                                stepCount = experienceSuggestion.stepCount,
                                                threshold = experienceSuggestion.threshold,
                                                onConfirm = { viewModel.confirmExperienceSuggestion() },
                                                onDismiss = { viewModel.dismissExperienceSuggestion() },
                                                // 同样不配消失动画：确认 / 忽略后直接移除，不残留一层淡出的旧卡片。
                                                modifier = Modifier.animateItem(
                                                    fadeInSpec = tween(VaporMotion.DurationEnter, easing = VaporMotion.Decelerate),
                                                    placementSpec = tween(VaporMotion.DurationPage, easing = VaporMotion.Standard),
                                                ),
                                            )
                                        }
                                    }
                                    // 「推测三个问题」：只跟在最后一条助手正文后面，随对话流一起滚动；点一条直接发出。
                                    if (followUpSuggestionsVisible && followUpSuggestions != null) {
                                        item(
                                            key = "follow-up-suggestions-${followUpSuggestions.assistantItemId}",
                                            contentType = "follow-up-suggestions",
                                        ) {
                                            FollowUpSuggestionsCard(
                                                questions = followUpSuggestions.questions,
                                                onSelect = { question -> viewModel.selectFollowUpQuestion(question) },
                                                modifier = Modifier.animateItem(
                                                    fadeInSpec = tween(VaporMotion.DurationEnter, easing = VaporMotion.Decelerate),
                                                    placementSpec = tween(VaporMotion.DurationPage, easing = VaporMotion.Standard),
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 翻看历史时的悬浮按钮组（圆角矩形，与顶栏「更多」菜单统一形状）：仅在用户上翻查看历史时出现在输入区右上方。
            // ↑「上一条信息」：一条一条往上跳，每次把上一条消息滚到顶栏下沿（当前消息只露出一半时先回到它的开头）；
            // ↓「回到底部」：平滑滚回最新消息并恢复跟随。
            AnimatedVisibility(
                visible = showJumpToTail,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = VaporSize.ChatBarPadding, bottom = bottomBarHeightDp + 12.dp),
                enter = fadeIn(tween(VaporMotion.DurationSymbol)) +
                    scaleIn(tween(VaporMotion.DurationSymbol), initialScale = 0.86f),
                exit = fadeOut(tween(VaporMotion.DurationControl)) +
                    scaleOut(tween(VaporMotion.DurationControl), targetScale = 0.86f),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val upInteraction = rememberVaporInteractionSource()
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .graphicsLayer { alpha = if (canJumpPrev) 1f else 0.38f }
                            .clip(VaporCorners.Floating)
                            .background(VaporColors.ChatJumpSurface)
                            .border(1.dp, VaporColors.ChatJumpBorder, VaporCorners.Floating)
                            .then(Modifier.vaporPressOverlay(upInteraction, canJumpPrev))
                            .vaporClickable(upInteraction, canJumpPrev) {
                                val info = listState.layoutInfo
                                val firstMsg = info.visibleItemsInfo.firstOrNull { it.index >= windowHeaderCount }
                                    ?: return@vaporClickable
                                val atRest = firstMsg.offset <= info.beforeContentPadding + jumpTolerancePx
                                val target = if (atRest) firstMsg.index - 1 else firstMsg.index
                                if (target < windowHeaderCount) return@vaporClickable
                                followTail = false
                                scope.launch {
                                    listState.scrollToMessageTop(target, animated = true)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        VaporIcon(
                            imageVector = ChatGlyphs.ArrowUp,
                            contentDescription = VaporI18n.localize("上一条信息"),
                            modifier = Modifier.size(24.dp),
                            tint = VaporColors.OnSurface,
                        )
                    }
                    val jumpInteraction = rememberVaporInteractionSource()
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(VaporCorners.Floating)
                            .background(VaporColors.ChatJumpSurface)
                            .border(1.dp, VaporColors.ChatJumpBorder, VaporCorners.Floating)
                            .vaporPressOverlay(jumpInteraction)
                            .vaporClickable(jumpInteraction) {
                                // 目标是窗口内最后一条消息（或末尾的建议卡片）的 LazyColumn 下标（「加载更早消息」行可能占了第 0 项）。
                                val target = tailLazyIndex + trailingSuggestionCount
                                if (target < 0) return@vaporClickable
                                scope.launch {
                                    listState.scrollToTail(target, animated = true)
                                    followTail = true
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        VaporIcon(
                            imageVector = ChatGlyphs.ArrowDown,
                            contentDescription = VaporI18n.localize("回到底部"),
                            modifier = Modifier.size(24.dp),
                            tint = VaporColors.OnSurface,
                        )
                    }
                }
            }

            // 底部输入区仅在有消息时出现；空会话的介绍页把输入框搬到页面中央（见 IntroStage）。
            if (bottomDockVisible) {
                // 底部渐隐遮罩：与顶部同款半透明渐隐（配合正文层底部真实模糊），从输入框背景约一半高度处开始，到屏幕底部 80% 透明底。
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(if (VaporEffects.blurEnabled) bottomBlurHeightDp else navBottomDp + 56.dp)
                        .chatEnterLayer(progress = { if (firstSendFromIntro) 0f else chatEnter.value })
                        .background(
                            if (VaporEffects.blurEnabled) {
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    1f to VaporColors.SurfaceOpaque.copy(alpha = 0.90f),
                                )
                            } else {
                                // 禁用模糊时不做整块实心：仅在输入框底部到屏幕底部之间保留一小段黑色渐变过渡。
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.15f to VaporColors.SurfaceOpaque.copy(alpha = 0.30f),
                                    0.4f to VaporColors.SurfaceOpaque.copy(alpha = 0.68f),
                                    0.7f to VaporColors.SurfaceOpaque.copy(alpha = 0.94f),
                                    1f to VaporColors.SurfaceOpaque,
                                )
                            }
                        ),
                )

                // 底部输入区：背景透明、浮在正文层上；底色由底部渐隐遮罩过渡到实底。
                // 答题面板的高度不再靠 weight 抢：先用 BoxWithConstraints 量出「键盘上方还剩多少」（maxHeight），
                // 扣掉实测的输入框块高度后给面板定高——正常时给顶栏让位，空间紧张时贴着顶栏，实在放不下改紧凑条。
                // 这样键盘弹起（横屏 / 分屏 / 小窗 / 大字体尤其明显）时，面板不会被挤成 0 高度从眼前消失。
                BoxWithConstraints(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        // 从新对话首屏开聊时：底部输入区与正文同一条进度自下而上渐显。
                        .chatEnterLayer(progress = { if (firstSendFromIntro) 0f else chatEnter.value }),
                ) {
                    val topReserve = statusTopDp + VaporSize.BarHeight + 8.dp
                    val minGap = statusTopDp + 4.dp
                    var inputBlockPx by remember { mutableIntStateOf(0) }
                    val inputBlockDp = with(density) { inputBlockPx.toDp() }
                    val panelMaxHeight = askPanelMaxHeight(
                        available = maxHeight,
                        inputBlock = inputBlockDp,
                        topReserve = topReserve,
                        minGap = minGap,
                    )
                    // 完整面板都放不下（键盘弹起 + 横屏 / 分屏等）时改用一行题干紧凑条，点一下收键盘展开。
                    val askCompact = pendingAsk != null && panelMaxHeight == null
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            // bottomBarPx 只记录底部输入区本身的高度：正文底边 padding、回到底部按钮、语音浮层都按它定位。
                            // 不要把给答题面板算上限用的 topReserve（状态栏 + 顶栏）混进来，否则正文整体被顶高一大截。
                            .onSizeChanged { bottomBarPx = it.height },
                    ) {
                        // ask_question：答题面板从输入框上方上滑展开，贴着聊天输入框；不再弹独立对话框。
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
                                            focusManager.clearFocus()
                                            keyboard?.hide()
                                        },
                                    )
                                } else {
                                    val fromTitle = pendingAsk
                                        ?.takeIf { it.convId != viewModel.currentConversationId }
                                        ?.let { ask -> viewModel.conversations.firstOrNull { it.id == ask.convId }?.title }
                                    AskQuestionPanel(
                                        state = panelState,
                                        fromConversationTitle = fromTitle,
                                        onSelectOption = { label -> liveAskState?.toggleOption(label) },
                                        onSubmitSelected = {
                                            val state = liveAskState
                                            if (state != null) {
                                                state.submitSelected { answers ->
                                                    viewModel.submitAskQuestion(state.pendingId, answers)
                                                }
                                                askDraftResetKey += 1
                                            }
                                        },
                                        onBack = { liveAskState?.goBack() },
                                        onSkip = {
                                            pendingAsk?.let { viewModel.skipAskQuestion(it.id) }
                                            askDraftResetKey += 1
                                        },
                                        modifier = Modifier.heightIn(max = panelMaxHeight ?: AskPanelFullMinHeight),
                                    )
                                }
                            }
                        }
                        // 输入框块（提示条 + 输入框）实测高度：永远完整保留，面板只吃它上面的剩余空间。
                        Column(modifier = Modifier.onSizeChanged { inputBlockPx = it.height }) {
                            composerNotices()
                            composerContent(false)
                        }
                    }
                }
            }

            // 语音输入悬浮层：独立浮在输入框上方，不占输入框高度；Logo 动画随音量呼吸，文字提示松开发送 / 上滑取消。
            if (bottomDockVisible) {
                VoiceListeningOverlay(
                    voice = viewModel.voice,
                    cancelArmed = voiceCancelArmed,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomBarHeightDp + 12.dp),
                )
            }
            // 新建页打开临时会话后的状态提示：位于顶栏设置按钮下方，右沿与聊天输入框卡片（ChatBarPadding）对齐；
            // 从右侧滑入并渐显，关闭开关 / 首屏退场时向右滑出淡出。
            TemporarySessionNotice(
                visible = (introVisible || introExiting || firstSendFromIntro) &&
                    (viewModel.pendingEphemeral || viewModel.currentConversationEphemeral),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = statusTopDp + VaporSize.BarHeight + 2.dp, end = VaporSize.ChatBarPadding),
            )
            }

            // 工作台页（第 2 页）：同一会话标题下的第二页，始终留在组合里随翻页进度从右侧平移进场；
            // 页面常驻让 WebView 不会被拆掉重建，浏览器标签与终端会话都保持现场。
            // 页面本身完全透明：壁纸（根容器唯一一份）和页面底色（本组件根 Box 一层 Surface）
            // 都不随翻页重绘、平移，翻页时只有内容在动。
            // 独立成 WorkspacePageLayer：它在里面读的账户 / 模式 / 设置状态只让这一层重组，
            // 切换开关不会把整张对话页（虚拟屏页、消息列表…）一起拖着重组。
            WorkspacePageLayer(
                viewModel = viewModel,
                pager = pager,
                sessions = workspaceSessions,
                expandProgress = workspaceExpandProgress,
                onOpenLinuxFiles = onOpenLinuxFiles,
                statusTopDp = statusTopDp,
                navBottomDp = navBottomDp,
            )

            // 会话标题栏与顶部遮罩已上移为根容器最上层的「常驻顶栏」：主界面与三页翻页共用同一条，不随本层位移 / 裁切 / 淡入。
            }

            // 主界面（会话列表，没有虚拟屏）：对话页顶栏左上角返回这里；点某个对话 / 新对话再进对话页。
            // 进入对话时不再向左滑出，而是原地轻微缩小（约 2.5%）并快速淡出，把舞台让给从顶部展开的对话页。
            // 淡出结束后整层移出组合；淡出途中也拦截触摸，避免隐形的会话列表继续吃掉对话页里的点击。
            // 双栏时会话列表常驻左栏（HomeSidebar），本组件这一层永远不出现。
            if (!twoPane && mainLayerPresent) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (mainListOpen) {
                            Modifier
                        } else {
                            Modifier.pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                    }
                                }
                            }
                        },
                    )
                    .graphicsLayer {
                        val reveal = mainReveal.value.coerceIn(0f, 1f)
                        // 项目管理 / 会话管理全屏页盖在上面时，主界面留在组合里（保留列表滚动位置）但整层不可见：
                        // 这两页的底色是半透明的（要透出壁纸），主界面若继续绘制，列表文字会从页面底下透出来。
                        alpha = if (homeState.projectManagerOpen || homeState.sessionManagerOpen) {
                            0f
                        } else {
                            (1f - reveal / 0.72f).coerceIn(0f, 1f)
                        }
                        val scale = 1f - 0.025f * reveal
                        scaleX = scale
                        scaleY = scale
                    },
            ) {
                    HomeSurface(
                        viewModel = viewModel,
                        home = homeState,
                        active = mainListOpen,
                        sidebar = false,
                        onEnterConversation = enterChatFromMain,
                        onOpenSettings = onOpenSettings,
                        onOpenProviders = onOpenProviders,
                        onOpenMemory = onOpenMemory,
                        activeModelLabel = activeModelLabel,
                        onTabChange = { tab ->
                            homeTab = tab
                            // 多选只属于会话列表：滑到其他分页时顺带退出多选。
                            if (tab != 0 && (homeState.selectionMode || homeState.selectedIds.isNotEmpty())) {
                                homeState.selectionMode = false
                                homeState.selectedIds = emptySet()
                            }
                        },
                        jumpToTabTick = homeJumpTabTick,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // 常驻顶栏：主界面与三页翻页共用同一条，钉在根容器最上层——不参与转场位移 / 缩放 / 裁切 / 淡入，永远原地不动；
            // 进出对话时只有顶栏以下的内容区过渡，顶栏里只做标题切换（旧标题向右渐隐、新标题划入）。
            // 面板 / 虚拟屏槽位放大展开时整条收起，让全屏内容盖住整屏。
            if ((mainListOpen || !workspaceChromeHidden) && !homeState.sessionManagerOpen && !homeState.projectManagerOpen) {
                val titleBottom = statusTopDp + VaporSize.BarHeight
                val scrimBlur = VaporEffects.blurEnabled
                // 吸顶时顶部渐变随正文模糊带一起向下延伸；主界面不参与吸顶，固定和普通对话页一样的「顶栏 + 12dp 渐隐」。
                // 主界面三个分页都只覆盖顶栏自身高度，不再单独延伸到搜索条区域（与对话页 / 二级页的顶栏模糊带一致）。
                // 浅色主界面：不再用抬高后的 0.55 栏底不透明度硬切在栏底（会和下面的搜索条之间出现一条硬边），
                // 而是和深色同一条曲线形状——顶端近实（0.98），一路渐隐到栏底只剩薄雾（0.12），再 12dp 淡出到 0；
                // 尾部落到下面 2dp 处的搜索条上只有不到 0.1 的近白底色，看不出压暗，搜索框不受影响。
                val mainListLight = mainListOpen && VaporColors.isLight
                val scrimBarBottom = when {
                    mainListOpen -> titleBottom
                    else -> (topEdgeExtentDp - 12.dp).coerceAtLeast(titleBottom)
                }
                val scrimTotal = scrimBarBottom + 12.dp
                // 顶栏背底不透明度：深色 0.90 → 0.12，浅色二级页抬高（见 VaporColors.TopBarScrim*），滚过的正文在浅底上透出更少；
                // 浅色主界面与浅色对话页走同一条「0.98 → 0.12 + 12dp 淡出」曲线，像主界面那样轻透，不再在栏底硬压到 0.55；
                // 虚拟屏页 / 工作台 / 二级页仍保留 TopBarScrimBottom（0.55）。
                val lightChatBar = VaporColors.isLight && !mainListOpen && pager.settledPage == VaporPage.CHAT
                val scrimTopAlpha = VaporColors.TopBarScrimTop
                val scrimBottomAlpha = if (mainListLight || lightChatBar) LightMainListScrimBottom else VaporColors.TopBarScrimBottom
                val upperAlpha = if (mainListOpen) {
                    scrimBottomAlpha
                } else {
                    scrimTopAlpha - (scrimTopAlpha - scrimBottomAlpha) *
                        (titleBottom.value / scrimBarBottom.value.coerceAtLeast(0.001f)).coerceIn(0f, 1f)
                }
                val lowerScrimHeight = (scrimTotal - titleBottom).coerceAtLeast(0.dp)
                val chromeFade = Modifier.graphicsLayer {
                    alpha = if (mainListOpen) {
                        // 主界面侧边栏只在顶栏下方展开，常驻顶栏始终保留显示，不再随抽屉淡出。
                        1f
                    } else if (pager.fullscreenOpen) {
                        val expand = if (pager.progress.floatValue < 0.5f) virtualExpandProgress.floatValue else workspaceExpandProgress.floatValue
                        (1f - expand).coerceIn(0f, 1f)
                    } else {
                        1f
                    }
                }
                // 吸顶的工作过程摘要行与下方延伸渐变属于对话页内容：随翻页层一起淡入，不跟顶栏常驻层抢位。
                val stickyFadeIn = if (mainListOpen) {
                    Modifier
                } else {
                    Modifier.graphicsLayer { alpha = mainReveal.value.coerceIn(0f, 1f) }
                }
                // 顶栏下沿 12dp 渐隐段：主界面与（非吸顶的）对话页一致接在顶栏背底之下（浅色主界面栏底只留薄层，这里同样平滑淡出）。
                if (scrimBlur && lowerScrimHeight > 0.dp) {
                    val holdStop = ((scrimBarBottom - titleBottom).value / lowerScrimHeight.value.coerceAtLeast(0.001f)).coerceIn(0f, 0.999f)
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(y = titleBottom)
                            .fillMaxWidth()
                            .height(lowerScrimHeight)
                            .then(chromeFade)
                            .then(stickyFadeIn)
                            .background(
                                Brush.verticalGradient(
                                    0f to VaporColors.SurfaceOpaque.copy(alpha = upperAlpha),
                                    holdStop to VaporColors.SurfaceOpaque.copy(alpha = scrimBottomAlpha),
                                    1f to Color.Transparent,
                                ),
                            ),
                    )
                }
                if (!mainListOpen) {
                    Box(modifier = Modifier.align(Alignment.TopStart).then(stickyFadeIn)) {
                        PinnedHeaderOverlay(
                            stickyState = stickyState,
                            chatPageProgress = { pager.progress.floatValue },
                        )
                    }
                }
                // 顶栏背底：顶端实色向栏底渐隐（吸顶时栏底 alpha 与下方延伸段衔接），主界面 / 对话页 / 进出过渡中都是同一块。
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .height(titleBottom)
                        .then(chromeFade)
                        .background(
                            if (scrimBlur) {
                                Brush.verticalGradient(
                                    0f to VaporColors.SurfaceOpaque.copy(alpha = scrimTopAlpha),
                                    1f to VaporColors.SurfaceOpaque.copy(alpha = upperAlpha),
                                )
                            } else {
                                SolidColor(VaporColors.SurfaceOpaque)
                            },
                        ),
                )
                // 主界面顶栏只留左侧 Vapor logo（不要标题）；对话页只显示当前会话标题，不再显示「Vapor · 模型」副标题。
                // 主界面分页 / 筛选入口、新对话标题、会话标题统一走同一个带「向右滑入」动画的标题宿主。
                val barTitleSpec: BarTitleSpec = if (mainListOpen) {
                    when (homeTab) {
                        0 -> BarTitleSpec.HomeMode
                        1 -> BarTitleSpec.Plain("库", startGap = HomeTitleStartGap)
                        else -> BarTitleSpec.Plain("自动化", startGap = HomeTitleStartGap)
                    }
                } else {
                    BarTitleSpec.Plain(currentConversation?.title ?: "Vapor")
                }
                // 右上角操作区当前该显示哪一组按钮：进/出对话、切主界面分页、翻到虚拟屏页、首屏退场都会换组，
                // 换组时和左侧标题一样带滑入动画（旧按钮向左滑出渐隐、新按钮从右侧滑入渐显，见下方 actions）。
                val barActionsKey: String = when {
                    mainListOpen -> "home:$homeTab"
                    pager.settledPage == VaporPage.VIRTUAL -> "virtual"
                    introVisible || introExiting || firstSendFromIntro -> "intro"
                    else -> "chat"
                }
                VaporBar(
                    title = "",
                    subtitle = null,
                    subtitleContent = null,
                    modifier = Modifier.align(Alignment.TopStart).then(chromeFade),
                    // 左侧 48dp 槽位：主界面是纯 Vapor logo（不是按钮）；进对话时 logo 在原地缩小收走（不做淡出：
                    // 云朵永远不半透明），返回键从左侧滑入（与标题同步）；退回主界面时反向：返回键向左收回，logo 原地放大回来。
                    leading = {
                        // 双栏：左侧常驻会话栏顶部已有 Logo，右栏顶栏不再放 logo / 返回键，
                        // 标题直接从左侧约 8dp 起排，把宽度留给标题与右上角操作区。
                        if (!twoPane) {
                        val leadSlidePx = with(LocalDensity.current) { BarNavSlideDp.toPx() }
                        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            // 停在对话页时彻底移除 logo，不空转 logo 动画；停在主界面时彻底移除返回键。
                            val showLogo by remember { derivedStateOf { barNavProgress.value < 0.999f } }
                            val showBack by remember { derivedStateOf { barNavProgress.value > 0.001f } }
                            if (showLogo) {
                                // VaporBar 横向内边距 6dp，48dp 前导槽里居中的 32dp logo 左缘在 14dp，
                                // 比主界面 20dp 内容线（搜索条 / 会话卡片 / 输入区）靠左 6dp；
                                // 右移 6dp 让 logo 视觉左缘对齐 20dp 内容线（返回键仍留在槽位正中）。
                                val logoAlignShift = VaporSize.ChatBarPadding - 6.dp - (48.dp - 32.dp) / 2
                                VaporLogo(
                                    modifier = Modifier
                                        .offset(x = logoAlignShift)
                                        .size(32.dp)
                                        .graphicsLayer {
                                            val p = barNavProgress.value.coerceIn(0f, 1f)
                                            // 云朵永远不半透明：不淡出，只原地缩小到 0 收走。
                                            val s = (1f - p).coerceAtLeast(0.001f)
                                            scaleX = s
                                            scaleY = s
                                        },
                                    state = logoState,
                                    playing = true,
                                    // Logo 主色：浅色模式统一跟随强调色；深色保持原来的墨白观感。
                                    tint = VaporColors.LogoAccent,
                                    contentDescription = "Vapor",
                                )
                            }
                            if (showBack) {
                                VaporBackButton(
                                    onClick = { if (!mainListOpen) onMainListOpenChange(true) },
                                    modifier = Modifier.graphicsLayer {
                                        val p = barNavProgress.value.coerceIn(0f, 1f)
                                        translationX = -(1f - p) * leadSlidePx
                                        alpha = p
                                    },
                                )
                            }
                        }
                        }
                    },
                    centerContent = null,
                    // 主界面顶栏左侧（LOGO 右侧）的模式筛选切换（任务 / 聊天）/ 分页标题，以及对话页标题，
                    // 统一用带切换动画的 AnimatedBarTitle：新标题从左侧向右滑入，旧标题向右滑出（同一标题内切换模式不触发滑动）。
                    titleContent = {
                        AnimatedBarTitle(
                            spec = barTitleSpec,
                            onFilterClick = { homeState.filterController.requestOpen() },
                            homeMode = homeState.modeFilter,
                            // 顶栏胶囊只筛选列表里的会话；新建页仍用「上次新建会话的配置」。
                            onModeFilterSelect = { homeState.modeFilter = it },
                            // 主界面标题多出的 4dp 左侧留白由标题规格自己带（见 BarTitleSpec.startGap），
                            // 这里不再按 mainListOpen 瞬间切换：进出对话时旧标题先被凭空挪 4dp 再滑的「卡一下」就没有了。
                        )
                    },
                    // 右上角操作区：设置永远在，其余按钮随主界面分页变化：
                    // - 会话分页：多选（在会话管理左侧，进入批量分享 / 标签 / 归档 / 删除）+ 会话管理（回收站 / 归档 / 工具）；
                    // - 库分页：回收站（记忆回收站）；
                    // - 自动化分页：不显示额外按钮；
                    // - 新对话页（主页面）：设置齿轮放顶栏右上角；多选项入口居中放在 Vapor Logo 正上方（见 IntroStage 的 topOptions）；
                    // - 正式对话页：新建对话页的快捷入口（网络搜索 / 屏幕 / 人格 / 工具）与对话模式开关一起收在右上角多选按钮里，
                    //   一起收在右上角多选按钮里，点开才显示（网络搜索 / 屏幕 / 工具 弹同款底部二级菜单）。首屏退场途中先不出现，等正文入场时再补上。
                    actions = {
                        // 和左侧 Logo 同一条时长与曲线：最右边那颗固定按钮（主界面 / 新对话页是设置齿轮，对话页 / 虚拟屏页是更多菜单）
                        // 原地不动、不参与动画；它左边的按钮组像 Logo 一样原地放缩（旧组缩到 0 收走、新组从 0 放大回来，不淡出、不横移）。
                        var shownActionsKey by remember { mutableStateOf(barActionsKey) }
                        var leavingActionsKey by remember { mutableStateOf<String?>(null) }
                        val actionsProgress = remember { Animatable(1f) }
                        LaunchedEffect(barActionsKey) {
                            if (barActionsKey == shownActionsKey) return@LaunchedEffect
                            leavingActionsKey = shownActionsKey
                            shownActionsKey = barActionsKey
                            actionsProgress.snapTo(0f)
                            actionsProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(durationMillis = BarNavTransitionMs, easing = VaporMotion.Standard),
                            )
                            leavingActionsKey = null
                        }

                        // 设置齿轮左边那组随状态变化的按钮：每颗按钮各自原地放缩（和 Logo 一样绕自己中心缩放）。
                        @Composable
                        fun BarSideButtons(key: String, scale: () -> Float) {
                            val scaleMod = Modifier.graphicsLayer {
                                val s = scale().coerceIn(0f, 1f).coerceAtLeast(0.001f)
                                scaleX = s
                                scaleY = s
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                // 多选入口：紧挨「会话管理」左侧。点一下进入多选模式（再点退出），
                                // 列表行出现复选框，可批量分享 / 标签 / 归档 / 删除。
                                if (key == "home:0") {
                                    VaporIconButton(
                                        icon = VaporSolidIcons.MultiSelect,
                                        contentDescription = VaporI18n.localize(if (homeState.selectionMode) "退出多选" else "多选对话"),
                                        onClick = {
                                            homeState.selectionMode = !homeState.selectionMode
                                            homeState.selectedIds = emptySet()
                                        },
                                        modifier = scaleMod,
                                        tint = if (homeState.selectionMode) VaporColors.Primary else VaporColors.IconAccent,
                                    )
                                    VaporIconButton(
                                        icon = VaporSolidIcons.SessionManage,
                                        contentDescription = VaporI18n.localize("会话管理"),
                                        onClick = { homeState.sessionManagerOpen = true },
                                        modifier = scaleMod,
                                    )
                                }
                                if (key == "home:1") {
                                    VaporIconButton(
                                        icon = VaporSolidIcons.Trash,
                                        contentDescription = VaporI18n.localize("回收站"),
                                        onClick = { homeState.trashController.requestOpen() },
                                        modifier = scaleMod,
                                    )
                                }
                                // 虚拟屏页顶栏：直接给「返回会话」，一点滑回当前对话页。
                                if (key == "virtual") {
                                    ReturnToConversationChip(
                                        onClick = { pager.openChat() },
                                        modifier = scaleMod.padding(end = 4.dp),
                                    )
                                }
                                // 新对话首屏（主页面）：设置齿轮左边的「语音通话」「临时会话」，随首屏退场淡出。
                                if (key == "intro") {
                                    val introSettingsAlpha = if (introExiting || firstSendFromIntro) {
                                        (1f - introExit.value).coerceIn(0f, 1f)
                                    } else {
                                        1f
                                    }
                                    val tempSessionOn = viewModel.pendingEphemeral
                                    VaporIconButton(
                                        icon = Icons.Rounded.Call,
                                        contentDescription = VaporI18n.localize("语音通话"),
                                        onClick = {
                                            studio.unl.vapor.call.CallMode.start(viewModel)
                                            // 立刻退出 Vapor 前台：回到进入前所在的 App / 桌面，语音操控直接落在真实主屏上；
                                            // Vapor 退到后台后由无障碍系统悬浮胶囊（小声波 + 字幕）接管。
                                            var actCtx: android.content.Context? = context
                                            while (actCtx != null) {
                                                if (actCtx is android.app.Activity) {
                                                    runCatching { actCtx.moveTaskToBack(true) }
                                                    break
                                                }
                                                actCtx = (actCtx as? android.content.ContextWrapper)?.baseContext
                                            }
                                        },
                                        modifier = scaleMod.then(Modifier.graphicsLayer { alpha = introSettingsAlpha }),
                                        tint = VaporColors.IconAccent,
                                    )
                                    VaporIconButton(
                                        icon = VaporSolidIcons.Ephemeral,
                                        contentDescription = VaporI18n.localize(if (tempSessionOn) "关闭临时会话" else "打开临时会话"),
                                        onClick = { viewModel.updatePendingEphemeral(!tempSessionOn) },
                                        modifier = scaleMod.then(Modifier.graphicsLayer { alpha = introSettingsAlpha }),
                                        tint = if (tempSessionOn) VaporColors.Primary else VaporColors.IconAccent,
                                    )
                                }
                                // 正式对话页
                                if (key == "chat") {
                                    VaporIconButton(
                                        icon = VaporSolidIcons.Roadmap,
                                        contentDescription = VaporI18n.localize("路线图"),
                                        onClick = { roadmapOpen = true },
                                        modifier = scaleMod,
                                    )
                                }
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Box(contentAlignment = Alignment.CenterEnd) {
                                leavingActionsKey?.let { key ->
                                    BarSideButtons(
                                        key = key,
                                        scale = { 1f - actionsProgress.value },
                                    )
                                }
                                BarSideButtons(
                                    key = shownActionsKey,
                                    scale = { actionsProgress.value },
                                )
                            }
                            // 最右边的固定按钮：设置齿轮（主界面 / 新对话页）⇄ 更多菜单（对话页 / 虚拟屏页），位置不动、不做动画。
                            if (barActionsKey == "chat" || barActionsKey == "virtual") {
                                ChatOptionsMenu(
                                    viewModel = viewModel,
                                    onOpenSettings = onOpenSettings,
                                    // 对话页下拉右沿与下方聊天输入框卡片的右沿对齐。
                                    alignRightToComposer = barActionsKey == "chat",
                                )
                            } else {
                                VaporIconButton(
                                    icon = VaporSolidIcons.Settings,
                                    contentDescription = VaporI18n.localize("设置"),
                                    onClick = onOpenSettings,
                                )
                            }
                        }
                    },
                )
            }
        }

    ApprovalDialog(viewModel)
    // 回答引用详情：消息下方「参考资料」点开后的片段 / 原文弹层（只读，条目被删仍可看片段快照）。
    knowledgeRefPreview?.let { ref ->
        KnowledgeRefSheet(
            ref = ref,
            repository = viewModel.knowledgeRepository,
            onDismiss = { knowledgeRefPreview = null },
        )
    }

    AnimatedVisibility(
        visible = roadmapOpen,
        modifier = Modifier.fillMaxSize(),
        enter = slideInHorizontally(
            animationSpec = tween(VaporMotion.DurationEnter, easing = VaporMotion.EmphDecelerate),
            initialOffsetX = { it },
        ) + fadeIn(tween(VaporMotion.DurationDismiss)),
        exit = slideOutHorizontally(
            animationSpec = tween(VaporMotion.DurationDismiss, easing = VaporMotion.EmphAccelerate),
            targetOffsetX = { it },
        ) + fadeOut(tween(VaporMotion.DurationDismiss)),
    ) {
        RoadmapPanel(
            viewModel = viewModel,
            onDismiss = { roadmapOpen = false },
            onJumpToMessage = { itemId ->
                val globalIndex = items.indexOfFirst { it.id == itemId }
                if (globalIndex >= 0) {
                    followTail = false
                    if (globalIndex < windowStart) {
                        // 目标在窗口之外：把窗口起点扩到目标消息，由 LaunchedEffect(windowStart) 滚到它。
                        pendingEarlierTarget = globalIndex
                        windowStartFixed = globalIndex
                    } else {
                        val lazyIndex = (globalIndex - windowStart + windowHeaderCount).coerceAtLeast(0)
                        scope.launch { listState.scrollToMessageTop(lazyIndex, animated = true) }
                    }
                }
            },
        )
    }

    AnimatedVisibility(
        visible = homeState.sessionManagerOpen,
        modifier = Modifier.fillMaxSize(),
        enter = slideInHorizontally(
            animationSpec = tween(VaporMotion.DurationEnter, easing = VaporMotion.EmphDecelerate),
            initialOffsetX = { it },
        ) + fadeIn(tween(VaporMotion.DurationDismiss)),
        exit = slideOutHorizontally(
            animationSpec = tween(VaporMotion.DurationDismiss, easing = VaporMotion.EmphAccelerate),
            targetOffsetX = { it },
        ) + fadeOut(tween(VaporMotion.DurationDismiss)),
    ) {
        SessionManagementScreen(
            viewModel = viewModel,
            onBack = { homeState.sessionManagerOpen = false },
        )
    }

    AnimatedVisibility(
        visible = homeState.projectManagerOpen,
        modifier = Modifier.fillMaxSize(),
        enter = slideInHorizontally(
            animationSpec = tween(VaporMotion.DurationEnter, easing = VaporMotion.EmphDecelerate),
            initialOffsetX = { it },
        ) + fadeIn(tween(VaporMotion.DurationDismiss)),
        exit = slideOutHorizontally(
            animationSpec = tween(VaporMotion.DurationDismiss, easing = VaporMotion.EmphAccelerate),
            targetOffsetX = { it },
        ) + fadeOut(tween(VaporMotion.DurationDismiss)),
    ) {
        ProjectManagerScreen(
            viewModel = viewModel,
            initialProjectId = homeState.projectManagerInitialId,
            onBack = {
                homeState.projectManagerOpen = false
            },
            onOpenConversation = { convId ->
                viewModel.selectConversation(convId)
                homeState.projectManagerOpen = false
                enterChatFromMain()
            },
            onStartProjectConversation = { projectId ->
                viewModel.newConversation(projectId, chatOnlyOverride = homeState.modeFilter)
                homeState.projectManagerOpen = false
                enterChatFromMain()
            },
        )
    }

    // 新建项目弹层：直接盖在当前页面上（不经过项目管理页）；从「移动到项目…」进入时创建后自动把该会话移入新项目。
    if (homeState.projectCreateOpen) {
        ProjectCreateSheet(
            viewModel = viewModel,
            onCreated = { created ->
                homeState.projectCreateOpen = false
                homeState.projectCreateMoveTarget?.let { target ->
                    viewModel.moveConversationToProject(target.id, created.id)
                }
                homeState.projectCreateMoveTarget = null
            },
            onDismiss = {
                homeState.projectCreateOpen = false
                homeState.projectCreateMoveTarget = null
            },
        )
    }

    // 其余对话页提示（视觉能力 / 重新生成 / 删除轮次等）统一走根页面的 VaporPromptHost，
    // 这里仅保留工具审批（需要展示工具参数与权限详情）。

    if (showModelSheet) {
        AgentModelSheet(
            settings = viewModel.settings,
            onSelectModel = { providerId, modelId -> viewModel.selectModel(providerId, modelId) },
            onTogglePin = { providerId, modelId -> viewModel.togglePinnedModel(providerId, modelId) },
            onOpenProviders = {
                showModelSheet = false
                modelSheetVisionOnly = false
                onOpenProviders()
            },
            onDismiss = {
                showModelSheet = false
                modelSheetVisionOnly = false
            },
            initialCapabilityFilter = if (modelSheetVisionOnly) setOf(ModelCapabilities.VISION) else emptySet(),
        )
    }

    if (showVoiceSheet) {
        VoiceModelSheet(
            voice = viewModel.voice,
            highlightModelId = voiceSheetHighlight,
            onDismiss = {
                showVoiceSheet = false
                voiceSheetHighlight = null
            },
        )
    }
}

/**
 * 工作台页（第 2 页）常驻层：始终留在组合里随翻页进度从右侧平移进场，WebView 不会被拆掉重建。
 * 从 [ChatScreen] 拆出来单独成层：这里读的状态（是否聊天模式、浏览器 / 终端设置、是否运行中）
 * 只让这一层重组，不会因为切个开关就把整张对话页一起拖着重组。
 */
@Composable
private fun WorkspacePageLayer(
    viewModel: ChatViewModel,
    pager: VaporPagerState,
    sessions: WorkspaceSessions,
    expandProgress: MutableFloatState,
    onOpenLinuxFiles: () -> Unit,
    statusTopDp: Dp,
    navBottomDp: Dp,
) {
    // 都包进 derivedStateOf：结果没变（切开关时浏览器 / 终端设置、模式都不变）就不触发本层重组。
    val browserOnly by remember { derivedStateOf { viewModel.activeChatOnly } }
    val browserSettings by remember { derivedStateOf { viewModel.settings.browser } }
    val terminalSettings by remember { derivedStateOf { viewModel.settings.terminal } }
    val agentActive by remember { derivedStateOf { viewModel.isRunning } }
    Box(
        modifier = Modifier
            .fillMaxSize()
            // 不钳制进度：与聊天页一起体现橡皮筋越界位移。
            .graphicsLayer { translationX = (2f - pager.progress.floatValue) * size.width },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // 顶部真实模糊（不做实色遮罩），半透明渐隐由 VaporTopScrim 叠加；全屏面板自带界面，不再模糊。
                .then(
                    if (pager.fullscreenOpen) {
                        Modifier
                    } else {
                        Modifier.vaporEdgeBlur(
                            topExtent = statusTopDp + VaporSize.BarHeight + 12.dp,
                            bottomExtent = navBottomDp + 44.dp,
                            topRadius = VaporSize.EdgeBlurRadius,
                            bottomRadius = VaporSize.EdgeBlurRadius,
                            topMaxAlpha = 0f,
                            bottomMaxAlpha = 0f,
                        )
                    },
                ),
        ) {
            // 按当前对话的工作台会话重建工作台 UI：切换对话时两个会话的浏览器 / 终端互不串台。
            key(sessions) {
                WorkspaceScreen(
                    sessions = sessions,
                    modifier = Modifier.fillMaxSize(),
                    onFullscreenChange = { pager.fullscreenOpen = it },
                    expandProgress = expandProgress,
                    onSendElementToModel = { text -> viewModel.send(text) },
                    agentActive = agentActive,
                    // 聊天模式右侧只保留浏览器：不显示终端面板。
                    browserOnly = browserOnly,
                    onOpenLinuxSettings = { viewModel.navigateSelf("settings", "linux") },
                    onOpenLinuxFiles = onOpenLinuxFiles,
                    // 浏览器 / 终端设置：与 设置 → 能力与性能 → 网络能力 / 终端 共用同一份 VaporSettings。
                    browserSettings = browserSettings,
                    terminalSettings = terminalSettings,
                    onBrowserSettingsChange = { next ->
                        viewModel.updateSettings(viewModel.settings.copy(browser = next))
                    },
                    onTerminalSettingsChange = { next ->
                        viewModel.updateSettings(viewModel.settings.copy(terminal = next))
                    },
                )
            }
            // 工作台页底部不铺黑色渐隐遮罩：预览下方直接露出壁纸，避免屏幕底部出现一条黑条。
        }
    }
}

/**
 * 输入框顶部的「正在编辑消息」状态条：编辑已发出的用户消息不再另开编辑页，
 * 原文直接回填到底部主输入框里改，点发送即以修改后的内容重新提问（原消息与后续回复保留为另一条分支）；
 * 点「取消」退出编辑并恢复进入编辑前的草稿。
 */
@Composable
private fun EditMessageStrip(
    hasAttachments: Boolean,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(VaporCorners.Soft)
            .background(VaporColors.StateOverlayHover)
            .border(1.dp, VaporColors.BorderStrong, VaporCorners.Soft)
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            VaporText(
                text = "正在编辑消息",
                style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                color = VaporColors.Primary,
                maxLines = 1,
            )
            VaporText(
                text = if (hasAttachments) {
                    "发送即重新提问，原附件与原对话保留"
                } else {
                    "发送即按新内容重新提问，原对话保留"
                },
                style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 14.sp),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        VaporTextButton(text = "取消", onClick = onCancel)
    }
}

/**
 * 主界面顶栏筛选入口：居中显示当前文件夹（或「全部对话」），点击打开筛选面板。
 */
@Composable
private fun HomeFilterEntry(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(VaporCorners.Soft)
            .vaporClickable(interaction, onClick = onClick)
            .padding(end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        VaporText(
            text = label,
            modifier = Modifier.widthIn(max = 160.dp),
            // 与对话页 / 主界面分页标题统一为同一号字形（BarTitle 17sp Bold），切页时大小不跳变。
            style = VaporType.BarTitle,
            color = VaporColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        VaporIcon(
            imageVector = VaporIcons.ChevronRight,
            contentDescription = null,
            modifier = Modifier
                .size(16.dp)
                .graphicsLayer { rotationZ = 90f },
            tint = VaporColors.OnSurfaceVariant,
        )
    }
}

/** 主界面顶栏模式筛选胶囊：单段宽 / 高 / 内边距（与新建对话页的 任务 / 聊天 胶囊同一套观感，略矮以贴合顶栏）。 */
private val HomeModeSegmentWidth = 48.dp
private val HomeModeCapsuleHeight = 32.dp
private val HomeModeCapsuleInset = 2.dp

/**
 * 主界面顶栏的对话模式筛选切换：任务 / 聊天 两段胶囊（不再提供「全部」）。
 * 与新建对话页的「任务 / 聊天」切换胶囊同款：玻璃底 + 细描边 + 全圆角，选中态是一块实心药丸在轨道内滑动。
 * - 任务（false）：只显示任务模式（chatOnly = false，完整智能体）的会话；
 * - 聊天（true）：只显示聊天模式（chatOnly = true，轻量提示词）的会话。
 */
@Composable
internal fun HomeModeFilterSwitch(
    selected: Boolean,
    onSelect: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 两段顺序固定：任务 → 聊天；与筛选状态的映射：false / true。
    val options = listOf(false, true)
    val labels = listOf(VaporI18n.localize("任务"), VaporI18n.localize("聊天"))
    val selectedIndex = if (selected) 1 else 0
    val slide by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = tween(durationMillis = VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
        label = "homeModeFilterSlide",
    )
    Box(
        modifier = modifier
            .height(HomeModeCapsuleHeight)
            .clip(VaporCorners.Pill)
            .background(VaporColors.ComposerSurface.copy(alpha = 0.92f))
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Pill)
            .drawBehind {
                val insetPx = HomeModeCapsuleInset.toPx()
                val segmentPx = HomeModeSegmentWidth.toPx()
                val thumbHeight = size.height - insetPx * 2f
                drawRoundRect(
                    color = VaporColors.SelectionFill,
                    topLeft = Offset(insetPx + segmentPx * slide, insetPx),
                    size = Size(segmentPx, thumbHeight),
                    cornerRadius = CornerRadius(thumbHeight / 2f, thumbHeight / 2f),
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier.height(HomeModeCapsuleHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, label ->
                val isSelected = index == selectedIndex
                val interaction = rememberVaporInteractionSource()
                val labelColor by animateColorAsState(
                    targetValue = if (isSelected) VaporColors.OnSelectionFill else VaporColors.OnSurfaceVariant,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                    label = "homeModeFilterLabel$index",
                )
                Box(
                    modifier = Modifier
                        .width(HomeModeSegmentWidth)
                        .height(HomeModeCapsuleHeight)
                        .clip(VaporCorners.Pill)
                        .then(
                            Modifier.vaporPressOverlay(
                                interactionSource = interaction,
                                color = if (isSelected) VaporColors.OnSelectionFill.copy(alpha = 0.08f) else VaporColors.StateOverlayPress,
                            ),
                        )
                        .selectable(
                            selected = isSelected,
                            interactionSource = interaction,
                            indication = null,
                            role = Role.RadioButton,
                            onClick = { if (!isSelected) onSelect(options[index]) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    VaporText(
                        text = label,
                        style = VaporType.BodySmall.copy(
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = labelColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

private val IntroPeekLogoSize = 96.dp
// 输入框卡片上沿到区块顶部的距离：Composer 自带 10dp 上外边距，所以卡片实际上沿在 59 + 10 = 69dp。
// 96dp 的 Logo 绕两眼连线中点顺时针旋转时，双眼任何角度都留在框沿之上，云朵下半部则压在输入框后面，
// 形成趴在框沿探出半个身子、还慢慢打转的效果。
private val IntroPeekStripHeight = 59.dp
// Logo 露在输入框卡片上沿之外的可见部分下沿：59dp 条带 + Composer 自带 10dp 上外边距 = 69dp。
private val IntroPeekLogoVisibleBottom = IntroPeekStripHeight + 10.dp
// Logo 内眼球在 1000×1000 视口坐标里的上移量：负 y = 往上看。
private const val IntroPeekGazeUp = -38f
// 外圈云朵常驻慢转一圈的时长（秒）；眼睛通过反向补偿保持正立不动。
// 慢转方向跟 Logo 位置走：居中（左侧入口可见）时顺时针，停在聊天框左 1/3（入口隐藏）时逆时针，见 introPeekSpinDir。
private const val IntroPeekSpinSeconds = 28f
// 左侧「虚拟屏」入口消失 / 回来时，Logo 横移 + 云朵附加旋转的动画参数：
// 用临界阻尼弹簧驱动（约 3 秒落定，阻尼比 1 不回弹），起步 / 收尾都有自然缓冲；
// 云朵在位移过程中额外转一整圈（逆时针去、顺时针回），眼球保持正立。
internal const val IntroLogoShiftDurationMillis = 3000
private const val IntroLogoShiftExtraSpinDeg = 360f
// 弹簧刚度 = ω²：ω ≈ 2.47 rad/s 时约 3 秒落到阈值内（误差 0.005 × 360° ≈ 1.8°，收尾看不出跳变）。
private const val IntroLogoShiftStiffness = 6.1f
private const val IntroLogoShiftVisibilityThreshold = 0.005f

/**
 * 新建页 Logo 随左侧「虚拟屏」入口显隐产生的横向位移（px）。
 * [hiddenProgress] = 0 时 Logo 居中于聊天框（聊天框宽度的 1/2 处）；= 1 时移到聊天框宽度左 1/3 处。
 * 位移 = 聊天框宽度 × (1/3 − 1/2) = −聊天框宽度 / 6（聊天框宽度 = 容器宽 − 2 × 左右留白）。
 */
internal fun introLogoShiftPx(
    containerWidthPx: Float,
    horizontalPaddingPx: Float,
    hiddenProgress: Float,
): Float {
    if (containerWidthPx <= 0f) return 0f
    val chatBoxWidth = (containerWidthPx - horizontalPaddingPx * 2f).coerceAtLeast(0f)
    return -(chatBoxWidth / 6f) * hiddenProgress.coerceIn(0f, 1f)
}

/** 云朵随位移的附加旋转角（度，负 = 逆时针）：入口消失 0 → −360°；入口回来反向即顺时针转回 0°。 */
internal fun introLogoExtraSpinDeg(hiddenProgress: Float): Float =
    -IntroLogoShiftExtraSpinDeg * hiddenProgress.coerceIn(0f, 1f)

/**
 * 云朵常驻慢转（28 秒一圈）的方向系数：Logo 居中（左侧「虚拟屏」入口可见，进度 0）时顺时针 +1；
 * Logo 停在左侧（入口隐藏，进度 1）时逆时针 −1；位移过渡途中按进度线性过渡。
 */
internal fun introPeekSpinDir(hiddenProgress: Float): Float =
    1f - 2f * hiddenProgress.coerceIn(0f, 1f)
// Logo 宠物头饰的头饰位置用固定画布比例，与云朵取景无关，这里不再保留宠物专用原点常量。


/**
 * 新建页两侧翻页入口的状态：右侧文字（任务「工作台」/ 聊天「浏览器」）与左侧「虚拟屏」入口是否显示。
 * 作为 [IntroStage] 的 `linkState` 读取器返回，让状态只在 IntroStage 自己的重组作用域里被读取。
 */
private data class IntroLinks(
    val rightLabel: String = "工作台",
    val leftVisible: Boolean = true,
)

/**
 * 空会话介绍页：页面中央是一只输入框，顶部框沿趴着露出半个身子的 Vapor Logo，
 * 左右两侧各有一枚圆角半括号箭头，分别通往「虚拟屏」与「工作台」；
 * 四枚统一快捷按钮（网络搜索 / 屏幕 / 人格 / 工具）居中浮在 Vapor Logo 正上方，点击后从底部弹出二级菜单弹层；
 * 开始正式聊天后这组入口并入顶栏右上角的多选下拉面板（见 [ChatOptionsMenu]），对话模式仍可在面板里切换。
 */
@Composable
private fun IntroStage(
    playing: Boolean,
    onOpenHome: () -> Unit,
    onOpenWorkspace: () -> Unit,
    /**
     * 两侧翻页入口的显示状态读取器：右侧文字（标准模式「工作台」，聊天模式只显示浏览器 → 「浏览器」）+
     * 左侧虚拟屏入口是否显示（虚拟屏能力关闭：聊天模式 / 不支持 / 工具能力关 / display 关闭 时隐藏）。
     * 传读取器而不是值：状态在 IntroStage 自己的重组作用域里读取，切开关 / 切模式只重组首屏本身，不牵连整张对话页。
     */
    linkState: () -> IntroLinks = { IntroLinks() },
    banners: @Composable () -> Unit,
    /** 聊天框下方的首轮输入 token 估算读取器（仅新建页首屏显示；null 不显示）。 */
    promptTokens: (() -> Int?)? = null,
    composer: @Composable () -> Unit,
    /** 居中浮在 Vapor Logo 正上方的快捷入口（点击后从底部弹出二级菜单弹层）。 */
    topOptions: @Composable () -> Unit = {},
    /** 首屏退场进度读取器（0 = 正常显示 → 1 = 完全淡出）；非过渡期间传 null。 */
    exitProgress: (() -> Float)? = null,
    /** Logo 宠物头饰对应的模型品牌 key（见 [vaporPetBrandKey]）；null 不戴宠物。 */
    petBrandKey: String? = null,
    voiceOverlay: @Composable () -> Unit = {},
    voiceActive: Boolean = false,
    modifier: Modifier = Modifier,
) {
    // 在 IntroStage 自己的重组作用域里读取两侧入口状态：切换开关 / 模式时只重组本页，不牵连整张对话页。
    val links = linkState()
    val leftLinkVisible = links.leftVisible
    // 状态读取同样放在这里（而不是调用方）：token 估算异步算完后只重组 IntroStage 自己。
    val tokens = promptTokens?.invoke()
    // 左侧「虚拟屏」入口的显隐驱动 Logo 位移动画：
    // 文字消失（0→1）时 Logo 用约 3 秒临界阻尼弹簧缓冲移到聊天框宽度左 1/3 处，云朵同步逆时针转一圈（仅云朵，眼球保持正立），
    // 停在左侧期间云朵的常驻慢转也改为逆时针（见 introPeekSpinDir）；
    // 文字重新出现（1→0）时反向：云朵顺时针转回，Logo 回到聊天框正中，慢转恢复顺时针。首次进入直接落在当前状态，不播入场动画。
    // 不套固定时长的 tween：弹簧起步 / 收尾会自动减速缓冲，中途来回切模式时保留当前速度平滑折返，不会急停重启。
    val logoShift = remember { Animatable(if (leftLinkVisible) 0f else 1f) }
    LaunchedEffect(leftLinkVisible) {
        val target = if (leftLinkVisible) 0f else 1f
        if (logoShift.value != target) {
            logoShift.animateTo(
                targetValue = target,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = IntroLogoShiftStiffness,
                    visibilityThreshold = IntroLogoShiftVisibilityThreshold,
                ),
            )
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 提示条（如「请先下载模型」）放到输入框下方显示，见本函数末尾。
            // 快捷入口：Vapor Logo 正上方居中（退场时由 IntroOptionsMenu 自己按 exitProgress 淡出）。
            topOptions()
            Spacer(Modifier.height(6.dp))
            // 外框不套渐隐遮罩：退场时云朵 Logo 只跟随上移，等透明边界扫到输入框卡片上沿时整只收起，
            // 不参与竖向渐变（云朵永远不半透明）；其余部分（两侧入口 / 输入框）仍按原样自下而上渐变淡出。
            var exitBoxHeightPx by remember { mutableFloatStateOf(0f) }
            var exitBoxWidthPx by remember { mutableFloatStateOf(0f) }
            Box(modifier = Modifier.fillMaxWidth()) {
                if (!voiceActive) {
                    val logoVisibleBottomPx = with(LocalDensity.current) { IntroPeekLogoVisibleBottom.toPx() }
                    // 先画 Logo，再由上方覆盖的输入框卡片盖住下半部分；语音聆听期间让位给独立悬浮的聆听 Logo。
                    PeekVaporLogo(
                        playing = playing,
                        petBrandKey = petBrandKey,
                        cloudShiftProgress = { logoShift.value },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .size(IntroPeekLogoSize)
                            .graphicsLayer {
                                val e = exitProgress?.invoke()?.coerceIn(0f, 1f) ?: 0f
                                // 左侧「虚拟屏」入口隐藏时横移到聊天框宽度左 1/3（位移 −聊天框宽度 / 6）；入口回来时回中。
                                translationX = introLogoShiftPx(
                                    containerWidthPx = exitBoxWidthPx,
                                    horizontalPaddingPx = VaporSize.ChatBarPadding.toPx(),
                                    hiddenProgress = logoShift.value,
                                )
                                translationY = -IntroExitRise.toPx() * e
                                // 透明边界 a = h - e(h + feather) 扫到输入框卡片上沿时整只隐藏（0/1 硬切，不做半透明）。
                                val h = exitBoxHeightPx
                                val a = if (h > 0f) h - e * (h + h * IntroExitFeatherFraction) else Float.MAX_VALUE
                                alpha = if (e <= 0f || a >= logoVisibleBottomPx) 1f else 0f
                            },
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned {
                            exitBoxHeightPx = it.size.height.toFloat()
                            exitBoxWidthPx = it.size.width.toFloat()
                        }
                        // 发出第一条消息后：虚拟屏/工作台入口 + 聊天框这一整块自下而上竖向渐变淡出（见 introExitLayer）；
                        // 底部先透明（聊天框先消失），透明边界一路向上扫过两侧入口。
                        .then(if (exitProgress != null) Modifier.introExitLayer(exitProgress) else Modifier),
                ) {
                    // Top row: virtual screen on the left and workspace on the right use rounded half-bracket arrows, text only.
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(start = VaporSize.ChatBarPadding, end = VaporSize.ChatBarPadding, top = 24.dp)
                            .height(40.dp),
                    ) {
                        if (leftLinkVisible) {
                            IntroPageLink(
                                label = "虚拟屏",
                                pointsLeft = true,
                                onClick = onOpenHome,
                                modifier = Modifier.align(Alignment.CenterStart),
                            )
                        }
                        IntroPageLink(
                            label = links.rightLabel,
                            pointsLeft = false,
                            onClick = onOpenWorkspace,
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                    // Logo 已移到外层不参与遮罩，这里保留同尺寸占位，布局高度与原版一致。
                    if (!voiceActive) {
                        Spacer(modifier = Modifier.align(Alignment.TopCenter).size(IntroPeekLogoSize))
                    }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Spacer(Modifier.height(IntroPeekStripHeight))
                        Box(modifier = Modifier.fillMaxWidth()) {
                            composer()
                            // 语音输入悬浮层：不参与输入框布局（输入框不变高），浮在输入框上沿之外。
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .graphicsLayer { translationY = -size.height - 8.dp.toPx() },
                            ) {
                                voiceOverlay()
                            }
                            // 聊天框下方居中显示首轮输入 token 估算：落在输入框底部 20dp 留白里，
                            // 不增加布局高度、不挤压输入框与其它元素；数值变化时用克制的淡入上滑过渡。
                            if (tokens != null) {
                                IntroPromptTokensHint(
                                    tokens = tokens,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 1.dp),
                                )
                            }
                        }
                    }
                }
            }
            // 各种提示条（未下载模型 / 缺权限 / 报错等）统一显示在输入框下方，
            // 不再挤在 Logo 和输入框上方；退场时随首屏一起淡出。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .then(if (exitProgress != null) Modifier.introExitLayer(exitProgress) else Modifier),
            ) {
                banners()
            }
        }
    }
}

/**
 * 新建页首条消息 token 估算的后台刷新：按首轮真实请求口径（系统提示词 + 随请求下发的全部工具声明，
 * 见 [ChatViewModel.initialPromptTokens]）随依赖版本号变化重算，结果写进 [target]（旧值保留到新值算完，不闪动）。
 *
 * 两个要点：
 * - 独立成一个重组单元：内部读的版本号 / 人格 / 会话状态只让本分组失效，不带动对话页主体重组；
 * - 计算放后台线程：切换开关 / 模式那一下不再在主线程同步拼整份系统提示 + 工具声明 JSON，
 *   正在播放的新建页 Logo 动画不会被这一下卡掉帧。
 */
@Composable
private fun IntroPromptTokensEffect(
    viewModel: ChatViewModel,
    target: MutableState<Int?>,
) {
    val orchestrationRevision = viewModel.orchestrationRevision
    val skillsRevision = viewModel.skillsRevision
    val toolRetrievalRevision = viewModel.toolRetrievalRevision
    val activePersona = viewModel.activePersona
    val conversationId = viewModel.currentConversationId
    val pendingPersonaId = viewModel.pendingPersonaId
    val pendingProjectId = viewModel.pendingProjectId
    LaunchedEffect(
        orchestrationRevision,
        skillsRevision,
        toolRetrievalRevision,
        activePersona,
        conversationId,
        pendingPersonaId,
        pendingProjectId,
    ) {
        val tokens = withContext(Dispatchers.Default) {
            runCatching { viewModel.initialPromptTokens() }.getOrNull()
        } ?: return@LaunchedEffect
        target.value = tokens
    }
}

/**
 * 新建页聊天框下方的首轮输入 token 估算：小号三级文字居中一行，只显示数字与 tokens 单位，不带说明文字；
 * 数值变化时按思考强度说明同款淡入上滑 / 淡出上移动画过渡（克制、不抢输入框的视觉重心）。
 */
@Composable
private fun IntroPromptTokensHint(
    tokens: Int,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = tokens,
        modifier = modifier,
        transitionSpec = {
            (fadeIn(tween(180, easing = VaporMotion.Decelerate)) +
                slideInVertically(tween(190, easing = VaporMotion.Decelerate)) { it / 2 }) togetherWith
                (fadeOut(tween(100, easing = VaporMotion.Accelerate)) +
                    slideOutVertically(tween(110, easing = VaporMotion.Accelerate)) { -it / 2 })
        },
        contentAlignment = Alignment.Center,
        label = "introPromptTokens",
    ) { value ->
        VaporText(
            text = "${String.format(Locale.US, "%,d", value)} tokens",
            style = VaporType.Caption.copy(
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
            ),
            color = VaporColors.TextTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// —— 新对话首屏 → 对话页的衔接动画参数 ——
// 首屏退场：整块首屏「上实下虚」的竖向渐变逐渐向上收紧——透明边界从底边一路扫到顶边（聊天框 / 两侧入口先后消失），
// 同时整体轻微上移；云朵 Logo 不参与渐变（永远不半透明），等透明边界扫到输入框卡片上沿时整只收起；退场完成后对话页正文再从下方上移。
private val IntroExitRise = 16.dp
private const val IntroExitFeatherFraction = 0.42f
private val ChatEnterRise = 28.dp
// 两段时长都比旧版（240ms / 300ms）放慢约一倍：退场渐隐看得清，正文入场也更柔和。
internal const val IntroExitDurationMillis = 520
internal const val ChatEnterDurationMillis = 640

/**
 * 首屏（IntroStage）是否应保持挂载：空会话、首屏退场中、或首条消息已发出但过渡协程尚未接管的那一两帧。
 * 首屏不挂在 key(conversationId) 里，首条消息建出新会话 id 时不能重建，否则 Logo 的旋转相位会归零、看起来「卡」一下。
 */
internal fun introStageShouldMount(introVisible: Boolean, introExiting: Boolean, firstSendFromIntro: Boolean): Boolean =
    introVisible || introExiting || firstSendFromIntro

/** 对话正文层与底部输入区是否该挂载：首屏退场结束前不挂载，避免隐藏内容抢帧让退场中的 Logo 动画卡顿。 */
internal fun chatContentShouldMount(introVisible: Boolean, introExiting: Boolean, firstSendFromIntro: Boolean): Boolean =
    !introVisible && !introExiting && !firstSendFromIntro

/** 首屏退场层：按 [progress]（0→1）竖向渐变向上淡出 + 轻微上移；进度在绘制阶段读取，不触发重组。 */
private fun Modifier.introExitLayer(progress: () -> Float): Modifier = this
    .graphicsLayer {
        val e = progress().coerceIn(0f, 1f)
        translationY = -IntroExitRise.toPx() * e
        compositingStrategy = CompositingStrategy.Offscreen
    }
    .drawWithContent {
        drawContent()
        val e = progress().coerceIn(0f, 1f)
        if (e <= 0f) return@drawWithContent
        val h = size.height.coerceAtLeast(1f)
        val feather = h * IntroExitFeatherFraction
        // 不透明边界 a 从 h 扫到 -feather，透明边界 b = a + feather 从 h + feather 扫到 0：
        // e=0 整块可见；e=1 整块透明；中间阶段底部先透明、透明边界逐步向上推进。
        val a = h - e * (h + feather)
        val b = a + feather
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Black, Color.Black, Color.Transparent, Color.Transparent),
                startY = a,
                endY = b,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

/** 对话页入场层：按 [progress]（0→1）从下方 [ChatEnterRise] 处上移归位并渐显；
 *  [fade] 为 false 时只做位移 + 0/1 硬切显示（含云朵 Logo 的正文层不淡入，云朵永远不半透明）。 */
private fun Modifier.chatEnterLayer(progress: () -> Float, fade: Boolean = true): Modifier = this.graphicsLayer {
    val p = progress().coerceIn(0f, 1f)
    alpha = if (fade) p else if (p > 0f) 1f else 0f
    translationY = ChatEnterRise.toPx() * (1f - p)
}

/**
 * 趴在输入框上沿的 Vapor Logo：眼睛往上看并保持正立，外圈云朵缓缓旋转（一转 28s；Logo 居中时顺时针，
 * 停在左侧时逆时针，见 introPeekSpinDir）；
 * 右上角固定戴对应模型的宠物（不随云朵转、不影响云朵大小）。
 * [cloudShiftProgress] 是左侧「虚拟屏」入口隐藏进度（0→1）：云朵在这段进度上再额外转一整圈（逆时针去、顺时针回），
 * 停在左侧（进度 1）期间云朵的常驻慢转方向翻转为逆时针，回到中间后恢复顺时针；
 * 眼球按总旋转角反向补偿保持正立，宠物头饰独立叠层不跟着转。
 */
@Composable
private fun PeekVaporLogo(
    playing: Boolean,
    modifier: Modifier = Modifier,
    petBrandKey: String? = null,
    cloudShiftProgress: () -> Float = { 0f },
) {
    var rotation by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceAtMost(0.1f)
                    // 常驻慢转方向随 Logo 位置翻转：居中顺时针(+1)，停在左侧逆时针(−1)。
                    val spinDir = introPeekSpinDir(cloudShiftProgress())
                    rotation = (rotation + dt * 360f / IntroPeekSpinSeconds * spinDir) % 360f
                }
                lastNanos = now
            }
        }
    }
    Box(modifier = modifier) {
        VaporLogo(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    // 只让云朵这一层绕两眼连线的中点旋转；眼球在绘制时按总旋转角反向补偿，始终正立留在框沿上方。
                    // 入口隐藏过程中叠加的额外旋转见 introLogoExtraSpinDeg（0→-360° 逆时针，回来时反向顺时针转回）。
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.652f, 0.451f)
                    rotationZ = rotation + introLogoExtraSpinDeg(cloudShiftProgress())
                },
            state = VaporLogoState.Afk,
            playing = playing,
            // 新建页大 Logo：浅色模式用强调色，深色保持墨白。
            tint = VaporColors.LogoAccent,
            gaze = Offset(0f, IntroPeekGazeUp),
            cloudSpinDeg = 0f,
            eyeCounterRotateDeg = { -rotation - introLogoExtraSpinDeg(cloudShiftProgress()) },
            contentDescription = "Vapor",
        )
        // 宠物头饰独立叠在右上角：不跟云朵旋转、也不参与取景（云朵大小不受影响）。
        // 新建页宠物颜色统一（不分品牌）：浅色模式白色、深色模式主题色，与新建页 Logo 主色相反
        //（Logo 浅色用主题色、深色用墨白）。
        if (petBrandKey != null) {
            VaporPetOverlay(
                brandKey = petBrandKey,
                modifier = Modifier.matchParentSize(),
                playing = playing,
                unifiedTint = if (VaporColors.isLight) Color.White else VaporColors.Primary,
            )
        }
    }
}

/** 介绍页左右翻页入口：「虚拟屏」与「工作台」。 */
@Composable
private fun IntroPageLink(
    label: String,
    pointsLeft: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    val contentColor = VaporColors.OnSurface.copy(alpha = 0.88f)
    Row(
        modifier = modifier
            .height(40.dp)
            .vaporPressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription = VaporI18n.localize(if (pointsLeft) "前往虚拟屏" else "前往$label")
            }
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (pointsLeft) {
            HalfBracketArrow(
                pointsLeft = true,
                tint = contentColor,
                modifier = Modifier.size(width = 12.dp, height = 20.dp),
            )
            IntroLinkLabel(label, contentColor)
        } else {
            IntroLinkLabel(label, contentColor)
            HalfBracketArrow(
                pointsLeft = false,
                tint = contentColor,
                modifier = Modifier.size(width = 12.dp, height = 20.dp),
            )
        }
    }
}

@Composable
private fun IntroLinkLabel(text: String, color: Color) {
    VaporText(
        text = text,
        style = VaporType.BodySmall.copy(
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
            letterSpacing = 0.3.sp,
        ),
        color = color,
        maxLines = 1,
    )
}

/**
 * Rounded half-bracket arrow: one half of a chevron with round caps and a round join, no shaft.
 */
@Composable
private fun HalfBracketArrow(
    pointsLeft: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = 2.dp.toPx()
        val mx = w - 2.dp.toPx() // symmetric to the left vertex so the round cap stays inside the canvas
        val vertex = Offset(2.dp.toPx().coerceAtMost(w * 0.25f), h * 0.5f)
        val tipX = mx.coerceAtLeast(w * 0.58f)
        val topY = h * 0.10f
        val bottomY = h * 0.90f
        val path = Path().apply {
            if (pointsLeft) {
                moveTo(tipX, topY)
                lineTo(vertex.x, vertex.y)
                lineTo(tipX, bottomY)
            } else {
                moveTo(w - tipX, topY)
                lineTo(w - vertex.x, vertex.y)
                lineTo(w - tipX, bottomY)
            }
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(
                width = stroke,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

/** 生成中：三个点依次呼吸，替代静态省略号。透明度在绘制阶段读取，逐帧只重绘不重组。 */
@Composable
private fun TypingDots() {
    val transition = rememberInfiniteTransition(label = "typing")
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            val dotAlpha = transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 600, delayMillis = index * 140, easing = VaporMotion.Standard),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "dot$index",
            )
            Box(
                modifier = Modifier
                    .padding(end = 5.dp)
                    .size(5.dp)
                    .graphicsLayer { alpha = dotAlpha.value }
                    .background(VaporColors.OnSurfaceVariant),
            )
        }
    }
}

/** 聊天输入区（模型胶囊 / 语音 / 附件 / 上下文 / 发送）：对话页与小帮手浮层共用同一套体验。 */
/** 输入法在光标处插入了单个换行（多行输入框里的回车）：答题期间用它把「回车」识别成发送。 */
private fun isEnterNewlineInsertion(previous: TextFieldValue, next: TextFieldValue): Boolean {
    val oldText = previous.text
    val newText = next.text
    if (newText.length != oldText.length + 1) return false
    val caret = next.selection.start
    if (caret <= 0 || caret > newText.length) return false
    if (newText[caret - 1] != '\n') return false
    return newText.substring(0, caret - 1) + newText.substring(caret) == oldText
}

@Composable
internal fun Composer(
    settings: VaporSettings,
    running: Boolean,
    stats: ContextStats,
    contextWindow: Int,
    compacting: Boolean,
    canCompactContext: Boolean,
    onCompactContext: () -> Unit,
    onSelectModel: (providerId: String, modelId: String) -> Unit,
    onSelectEffort: (EffortOption) -> Unit,
    onOpenAllModels: () -> Unit,
    onTogglePinnedModel: ((providerId: String, modelId: String) -> Unit)? = null,
    onSend: (String) -> Unit,
    onSendInterrupt: (String) -> Unit = {},
    onStop: () -> Unit,
    onOpenSettings: () -> Unit,
    attachments: List<ChatAttachment> = emptyList(),
    attachmentBusy: String? = null,
    onAttachUris: (List<Uri>) -> Unit = {},
    onRemoveAttachment: (String) -> Unit = {},
    knowledgeEnabled: Boolean = false,
    selectedKnowledgeBaseIds: List<String> = emptyList(),
    knowledgeRevision: Long = 0L,
    loadKnowledgeBases: suspend () -> List<KnowledgeBaseInfo> = { emptyList() },
    onKnowledgeSelectionChange: (List<String>) -> Unit = {},
    queued: List<QueuedMessage> = emptyList(),
    queueRecall: QueueRecall? = null,
    onConsumeQueueRecall: () -> Unit = {},
    voice: VoiceController,
    onOpenVoiceModels: (String?) -> Unit,
    askQuestionActive: Boolean = false,
    askDraftResetKey: Int = 0,
    onSubmitAskText: (String) -> Unit = {},
    /** 正在输入框里编辑的已发出用户消息：非空时输入框回填它的原文，发送走 [onSubmitEdit]。 */
    editTarget: ChatItem? = null,
    onCancelEdit: () -> Unit = {},
    onSubmitEdit: (String) -> Unit = {},
    /** 可选技能（斜杠面板「技能」分区）与当前预选；预选后正文随本轮提示词注入。 */
    skills: List<OrchestrationSkillInfo> = emptyList(),
    selectedSkills: List<String> = emptyList(),
    onToggleSkill: (String) -> Unit = {},
    onClearSkills: () -> Unit = {},
    /** 按住说话上滑进入「松开取消」态时上报，供输入框外的语音聆听悬浮层同步显示取消警示色。 */
    onVoiceCancelArmedChange: (Boolean) -> Unit = {},
    /** 首次组合后自动开始一次「点按聆听」（小帮手唤起且开启自动聆听时用）：只说不停留，文字回填输入框、不自动发送。 */
    autoListenOnShow: Boolean = false,
    /** 首次组合后把焦点交给输入框并弹出键盘（小帮手唤起但没有走自动聆听时用）。 */
    autoFocusOnShow: Boolean = false,
    /** 草稿归属：会话 id（空串 = 主界面进来的新对话窗口），输入的文字按它存成草稿。 */
    draftKey: String = "",
    /** 当前人格名：null = 默认人格（占位显示「和Vapor对话」），非空时显示「和{名字}对话」。 */
    personaName: String? = null,
    /** 输入框顶部的一行「建议新开会话」毛玻璃条；null 时不占位。 */
    suggestion: NewChatSuggestion? = null,
    onStartNewChat: () -> Unit = {},
    onDismissSuggestion: () -> Unit = {},
    /** 是否挂在新建页首屏：底部按钮点开的模型 / 命令弹层改为固定高度 [ComposerIntroPopupHeight]，并独立悬浮在屏幕垂直中央（不挤压输入框等元素）。 */
    introStage: Boolean = false,
) {
    val localContext = androidx.compose.ui.platform.LocalContext.current
    val draftStore = remember { ComposerDraftStore(localContext) }
    // 用 TextFieldValue 而不是纯 String：语音回填、取消恢复、斜杠补全都显式把光标放到文本末尾，
    // 否则外部改文案时光标会停在最左边。
    // 草稿按 draftKey（会话 id / 空串 = 新对话窗口）读取：退出去再进来，把上次没发送的文字原样恢复。
    var textField by remember(draftKey) { mutableStateOf(TextFieldValue(draftStore.load(draftKey))) }
    // 输入框内编辑：editingId 为正在编辑的消息 id，editBaseline 保存进入编辑前的草稿（取消 / 外部退出时恢复）。
    var editingId by remember(draftKey) { mutableStateOf<Long?>(null) }
    var editBaseline by remember(draftKey) { mutableStateOf<TextFieldValue?>(null) }
    // 不在进聊天页时预热识别模型：流式 + 整句两份模型常驻 native 内存可达数百 MB（退后台/空闲也占着），
    // 改为用户第一次按麦克风时按需加载，空闲超时与退后台时由 VoiceController 释放。
    val text = textField.text
    // 输入框文字一变就写回草稿；编辑已发消息 / 回答 ask_question 时的临时文字不算草稿，不写入。
    fun syncDraft() {
        if (editingId == null && !askQuestionActive) draftStore.save(draftKey, textField.text)
    }
    fun setText(value: String, selection: TextRange = TextRange(value.length)) {
        textField = TextFieldValue(value, selection)
        syncDraft()
    }
    var modelPopupOpen by remember { mutableStateOf(false) }
    var slashMenuOpen by remember { mutableStateOf(false) }
    var slashPanelOpen by remember { mutableStateOf(false) }
    var attachMenuOpen by remember { mutableStateOf(false) }
    var knowledgePickerOpen by remember { mutableStateOf(false) }
    var knowledgeBases by remember { mutableStateOf<List<KnowledgeBaseInfo>>(emptyList()) }
    var contextPopupOpen by remember { mutableStateOf(false) }
    LaunchedEffect(knowledgeEnabled, knowledgeRevision, knowledgePickerOpen) {
        if (knowledgeEnabled) {
            knowledgeBases = runCatching { loadKnowledgeBases() }.getOrDefault(emptyList())
        } else {
            knowledgeBases = emptyList()
            knowledgePickerOpen = false
        }
    }
    // 相册多选（系统 Photo Picker，无需存储权限）与文件多选（系统文档选择器）。
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) onAttachUris(uris)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onAttachUris(uris)
    }
    // 拍照：用系统相机把照片写到 cache/camera，再经 FileProvider 转成 Uri 交给同一套附件导入流程。
    // 路径 / Uri 用 rememberSaveable 保存，相机把应用挤到后台再回来（甚至进程重建）也能接上这张照片。
    var pendingCameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCameraUriText by rememberSaveable { mutableStateOf<String?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = pendingCameraUriText?.let { Uri.parse(it) }
        val file = pendingCameraPath?.let(::File)
        pendingCameraUriText = null
        pendingCameraPath = null
        if (success && uri != null) {
            onAttachUris(listOf(uri))
        } else {
            file?.let { runCatching { it.delete() } }
        }
    }
    fun launchCamera() {
        runCatching {
            val dir = File(localContext.cacheDir, "camera").apply { mkdirs() }
            val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            dir.listFiles()?.forEach { old ->
                if (old.isFile && old.lastModified() < cutoff) old.delete()
            }
            val file = File(dir, "photo_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(localContext, "${localContext.packageName}.fileprovider", file)
            pendingCameraPath?.let { old -> File(old).takeIf { it.exists() }?.delete() }
            pendingCameraPath = file.absolutePath
            pendingCameraUriText = uri.toString()
            cameraLauncher.launch(uri)
        }.onFailure {
            pendingCameraPath?.let { old -> runCatching { File(old).delete() } }
            pendingCameraPath = null
            pendingCameraUriText = null
        }
    }
    // 离线语音输入：先确认麦克风权限，再交给 VoiceController（模型未下载时它会给出反馈而不是录音）。
    var pendingInputFocus by remember { mutableStateOf(false) }
    var voiceBaseText by remember { mutableStateOf("") }
    var voiceBound by remember { mutableStateOf(false) }
    // 按住说话松手后置真：等识别/纠错收尾完自动发送（有低置信候选时改为留在输入框里确认）。
    var voiceAutoSend by remember { mutableStateOf(false) }
    // 按住说话时手指上滑进入「松开取消」态：松手直接丢弃本次录音，不回填、不发送。
    var voiceCancelArmed by remember { mutableStateOf(false) }
    fun setVoiceCancelArmed(armed: Boolean) {
        if (voiceCancelArmed == armed) return
        voiceCancelArmed = armed
        onVoiceCancelArmedChange(armed)
    }
    // 进入 / 切换「输入框内编辑」：暂存当前草稿，把消息原文回填输入框并聚焦；
    // 目标消失（外部取消、消息被删、切了会话）时恢复进入编辑前的草稿。
    fun restoreEditBaseline() {
        editingId = null
        textField = editBaseline ?: TextFieldValue("")
        editBaseline = null
        voiceAutoSend = false
        slashMenuOpen = false
        syncDraft()
    }
    LaunchedEffect(editTarget?.id) {
        val target = editTarget
        if (target != null) {
            if (editingId != target.id) {
                if (editingId == null) editBaseline = textField
                editingId = target.id
                voiceBound = false
                voiceAutoSend = false
                if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
                setText(target.text)
                slashMenuOpen = false
                attachMenuOpen = false
                modelPopupOpen = false
                contextPopupOpen = false
                knowledgePickerOpen = false
                pendingInputFocus = true
            }
        } else if (editingId != null) {
            restoreEditBaseline()
        }
    }
    // 语音返回的是“本次语音的全文”（边说边出的预览、定稿、后台校正都会回调），
    // 输入框显示为「开始录音前的内容 + 语音全文」；用户中途手动编辑后立即解绑，不再覆盖。
    fun applyVoiceText(full: String) {
        if (!voiceBound) return
        setText(appendRecognizedText(voiceBaseText, full))
        if (!voice.recording && !voiceAutoSend) pendingInputFocus = true
    }
    // 语音输入两种触发方式（底部语音长条）：
    // - 点击：进入「点按聆听」，说完自动停或再点一下结束，文字只回填输入框、不自动发送；
    // - 长按：按住说话，松手立即结束并自动定稿发送。
    // 待授权的启动意图：0 无 / 1 点击 / 2 长按；授权回来后按原意图启动（长按还要求手指仍按着）。
    var voicePendingMode by remember { mutableIntStateOf(0) }
    var voiceHoldActive by remember { mutableStateOf(false) }
    fun startVoiceSession(holdToTalk: Boolean) {
        voiceBaseText = textField.text
        voiceBound = true
        voiceAutoSend = holdToTalk
        setVoiceCancelArmed(false)
        // 长按说话期间不聚焦输入框、不弹键盘。
        pendingInputFocus = !holdToTalk
        voice.startListening(
            silenceAutoStop = !holdToTalk,
            pressAndHold = holdToTalk,
            draftText = voiceBaseText,
            hotwords = settings.voice.hotwords,
            voiceSettings = settings.voice,
        ) { full -> applyVoiceText(full) }
    }
    // 麦克风权限：授权回来后按挂起的模式继续点按 / 按住语音输入。
    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            when (voicePendingMode) {
                2 -> {
                    voicePendingMode = 0
                    // 授权回来时手指还按着才开始按住说话；已经抬手就不启动，避免松手后反而开始录音。
                    if (voiceHoldActive && !voice.recording && !voice.transcribing) {
                        startVoiceSession(holdToTalk = true)
                    } else {
                        voiceHoldActive = false
                    }
                }
                1 -> {
                    voicePendingMode = 0
                    if (!voice.recording && !voice.transcribing && !voice.correcting) {
                        startVoiceSession(holdToTalk = false)
                    }
                }
                else -> Unit
            }
        } else {
            voicePendingMode = 0
            voiceHoldActive = false
            voiceAutoSend = false
            voice.reportMicUnavailable()
        }
    }
    fun prepareVoice(mode: Int): Boolean {
        voiceAutoSend = false
        // 在线收音未配置 / 离线识别模型没下载：只弹反馈（带「去下载」或提示去配置），不录音也不改输入框内容。
        if (!voice.canListen(settings.voice)) {
            voice.startListening(voiceSettings = settings.voice) { }
            return false
        }
        if (localContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voicePendingMode = mode
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        return true
    }
    /** 长按：按住说话（长按阈值触发后开始），松手结束并自动发送。 */
    fun beginVoicePress() {
        if (voice.transcribing || voice.correcting) return
        if (voice.recording) return
        voiceHoldActive = true
        if (prepareVoice(2)) startVoiceSession(holdToTalk = true)
    }
    /** 长按松手：结束录音并定稿，识别/纠错收尾后自动发送。 */
    fun endVoicePress() {
        voiceHoldActive = false
        setVoiceCancelArmed(false)
        if (voice.recording && voice.holdToTalk) {
            voice.stopListening()
        } else if (!voice.recording) {
            // 还停在权限弹窗 / 模型检查阶段就松手：取消这次长按启动。
            if (voicePendingMode == 2) voicePendingMode = 0
            voiceAutoSend = false
        }
    }
    /** 按住说话时上滑取消：丢弃本次录音，输入框恢复成开始录音前的内容，不发送。 */
    fun cancelVoicePress() {
        voiceHoldActive = false
        voiceAutoSend = false
        setVoiceCancelArmed(false)
        if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
        if (voicePendingMode == 2) voicePendingMode = 0
        val wasBound = voiceBound
        voiceBound = false
        // 录音期间边说边出字已写进输入框：解绑后撤销回开始录音前的草稿（用户中途手动编辑过则保留手动内容）。
        if (wasBound) setText(voiceBaseText)
    }
    /** 点击：开始点按聆听；录音中再点一下结束（只回填输入框，不自动发送）。 */
    fun toggleVoiceTap() {
        if (voice.recording) {
            if (!voice.holdToTalk) voice.stopListening()
            return
        }
        if (voice.transcribing || voice.correcting) return
        voiceHoldActive = false
        if (prepareVoice(1)) startVoiceSession(holdToTalk = false)
    }
    // 小帮手唤起：开启自动聆听就在出现后直接开始一次「点按聆听」（等同点一下语音长条）；
    // 否则把焦点交给输入框并弹键盘，与主界面新对话首屏的默认行为一致。只在首次组合时触发一次。
    LaunchedEffect(Unit) {
        if (autoListenOnShow) {
            if (!voice.recording && !voice.transcribing && !voice.correcting && prepareVoice(1)) {
                voiceHoldActive = false
                startVoiceSession(holdToTalk = false)
            }
        } else if (autoFocusOnShow) {
            pendingInputFocus = true
        }
    }
    // 按钮打开的命令面板是聚焦弹层（点空白收起）；手打 "/" 自动弹出的面板不抢输入框焦点与键盘。
    var slashMenuFocusable by remember { mutableStateOf(true) }
    val inputFocusRequester = remember { FocusRequester() }
    var anchorLeftPx by remember { mutableIntStateOf(0) }
    var anchorTopPx by remember { mutableIntStateOf(0) }
    var anchorWidthPx by remember { mutableIntStateOf(0) }
    val activeProvider = settings.activeProvider
    val activeModel = settings.activeModel
    // 胶囊显示实际生效的档位：跟随用户设置并按当前模型能力归一（不再原样显示一个发不出去的档位）；加速模式降低思考时同步显示 low。
    val effort = remember(
        settings.thinkingLevel,
        settings.selectedProviderId,
        settings.selectedModelId,
        settings.providers,
        settings.speedMode,
        settings.speedLowThinking,
    ) {
        EffortOption.fromWire(effectiveEffortLevel(settings).name)
    }
    val effortTopOption = remember(settings.providers, settings.selectedProviderId, settings.selectedModelId) {
        effortOptionsFor(activeProvider, activeModel).lastOrNull()
    }
    // 非推理模型没有可调档位：胶囊改显示模型名，不再挂一个与模型无关的思考强度。
    val thinkingSupported = effortTopOption != null

    // 撤回排队消息：把文本回填到输入框（已有草稿则换行追加），并聚焦让用户继续编辑。
    val currentDraft by rememberUpdatedState(textField.text)
    // ask_question 进入下一题 / 提交 / 跳过后清空输入框，避免上一题的自定义答案残留到下一题或聊天草稿。
    LaunchedEffect(askDraftResetKey) {
        if (askDraftResetKey > 0) {
            voiceBound = false
            voiceAutoSend = false
            if (textField.text.isNotEmpty()) setText("")
            slashMenuOpen = false
        }
    }
    LaunchedEffect(askQuestionActive) {
        if (askQuestionActive) {
            slashMenuOpen = false
            attachMenuOpen = false
        } else {
            // 答题面板收起（提交 / 跳过）后，把输入框当前内容同步为草稿：答题期间清空的输入不会留旧草稿。
            syncDraft()
        }
    }
    LaunchedEffect(queueRecall?.seq) {
        val recall = queueRecall ?: return@LaunchedEffect
        setText(ChatQueueReducer.mergeRecallText(currentDraft, recall.text))
        slashMenuOpen = false
        pendingInputFocus = true
        onConsumeQueueRecall()
    }

    // 选中命令后等弹层退出焦点，再把光标交回输入框，方便接着写正文。
    LaunchedEffect(slashMenuOpen, pendingInputFocus) {
        if (pendingInputFocus && !slashMenuOpen) {
            pendingInputFocus = false
            inputFocusRequester.requestFocus()
        }
    }

    val density = LocalDensity.current
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val screenCornerPx = rememberScreenBottomCornerRadiusPx()
    // 输入框底边到窗口底部的距离（含底部留白与导航栏占位）；布局后回填。
    var bottomGapPx by remember { mutableIntStateOf(0) }
    // 圆角屏：输入框下沿贴近屏幕底部圆角时，底部两角按「屏幕圆角半径 − 离底距离」内收。
    // 底边距与左右边距同为 ChatPadding 时，圆弧圆心与屏幕圆角圆心重合，整圈间隙均匀；直角屏、远离底部或被键盘顶起时半径为 0。
    // 圆角取 VaporCorners.SoftRadius（VaporUI 12dp）。
    val bottomCorner = with(density) { (screenCornerPx - bottomGapPx).coerceAtLeast(0).toDp() }
    // 统一小圆角：顶部两角固定 8dp；底部两角取 8dp 与屏幕圆角内收半径中的较大者，贴屏幕圆角时仍保持同心。
    val composerTopCorner = VaporCorners.SoftRadius
    val composerBottomCorner = maxOf(bottomCorner, VaporCorners.SoftRadius)
    val composerShape = RoundedCornerShape(
        topStart = composerTopCorner,
        topEnd = composerTopCorner,
        bottomEnd = composerBottomCorner,
        bottomStart = composerBottomCorner,
    )

    val editing = editingId != null && editTarget?.id == editingId
    val editHasAttachments = editTarget?.attachments?.isNotEmpty() == true
    // 输入框卡片上方的外边距：卡片顶边 = 外层节点顶边 + 这段距离（弹层锚点按卡片顶边计算）。
    val composerTopPadding = 10.dp

    // 统一提交入口：输入框内编辑 → 重发该条；答题面板等待回答 → 作为当前问题的自定义答案；
    // 其余情况 → 正常发送 / 排队 / 插话。发送按钮、回车发送、语音松手自动发送都走这里。
    fun submitDraft(interrupt: Boolean) {
        // 读 MutableState 的当前值：语音定稿回填后再自动发送时不会拿到旧文案。
        val value = textField.text
        voiceAutoSend = false
        if (editing) {
            // 输入框内编辑：不新建一轮对话，按修改后的内容重发这一条（原消息与后续回复保留为另一条分支）。
            if (value.isNotBlank() || editHasAttachments) {
                if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
                voiceBound = false
                // 恢复进入编辑前输入框里的草稿（没有草稿就是空输入框），与旧弹层编辑的体验一致。
                val draft = editBaseline
                editBaseline = null
                editingId = null
                textField = draft ?: TextFieldValue("")
                syncDraft()
                slashMenuOpen = false
                attachMenuOpen = false
                onSubmitEdit(value)
            }
            return
        }
        if (askQuestionActive) {
            // 提问面板在等回答时，输入框里的文字作为当前问题的自定义答案提交，不发给聊天。
            if (value.isNotBlank()) {
                if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
                voiceBound = false
                setText("")
                slashMenuOpen = false
                attachMenuOpen = false
                onSubmitAskText(value)
            }
            return
        }
        if (value.isNotBlank() || attachments.isNotEmpty()) {
            if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
            voiceBound = false
            setText("")
            slashMenuOpen = false
            attachMenuOpen = false
            if (interrupt) onSendInterrupt(value) else onSend(value)
        }
    }

    Column(
        modifier = Modifier
            // 锚点量的是 padding 之外的外层节点矩形，再手动扣掉四周留白还原成输入框卡片：
            // 左右沿 = 外层左沿 + ChatBarPadding，宽 = 外层宽 − 2 × ChatBarPadding，顶边 = 外层顶边 + composerTopPadding。
            // 不能把 onGloballyPositioned 挪到 padding 之后再量：那里拿到的宽度会多出一侧留白（20dp），
            // 模型 / 命令 / 附件 / 上下文弹层的右沿会伸出卡片，和输入框对不齐。
            .onGloballyPositioned { coords ->
                val outer = coords.positionInWindow()
                val horizontalPad = with(density) { VaporSize.ChatBarPadding.roundToPx() }
                val topPad = with(density) { composerTopPadding.roundToPx() }
                val bottomPad = with(density) { VaporSize.ChatBarPadding.roundToPx() }
                anchorLeftPx = outer.x.roundToInt() + horizontalPad
                anchorTopPx = outer.y.roundToInt() + topPad
                anchorWidthPx = (coords.size.width - horizontalPad * 2).coerceAtLeast(0)
                val bottom = outer.y.roundToInt() + coords.size.height - bottomPad
                bottomGapPx = (windowHeightPx - bottom).coerceAtLeast(0)
            }
            .fillMaxWidth()
            // 左右与底部都用 ChatBarPadding（20dp）：上下栏统一对齐到 20dp，底边抬高后与圆角屏的圆弧同心。
            .padding(start = VaporSize.ChatBarPadding, end = VaporSize.ChatBarPadding, top = composerTopPadding, bottom = VaporSize.ChatBarPadding)
            .clip(composerShape)
            .background(VaporColors.ComposerSurface, composerShape)
            .border(1.dp, VaporColors.ComposerBorder, composerShape)
            .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 8.dp),
    ) {
        // 输入框内编辑状态条：消息原文已回填，发送即按修改后的内容重新提问；取消恢复进入编辑前的草稿。
        if (editing) {
            EditMessageStrip(
                hasAttachments = editHasAttachments,
                onCancel = {
                    if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
                    voiceBound = false
                    restoreEditBaseline()
                    onCancelEdit()
                },
            )
        }
        // 语音输入状态（Logo 动画 + 状态文字）不放在输入框里：输入框高度保持固定不跳变，
        // 改由输入框外独立的悬浮层 VoiceListeningOverlay 显示（见对话页 / 介绍页的悬浮层）。
        // 待发送附件：图片缩略图 / 文件小卡，可单个移除；附件解析中显示进度提示。
        PendingAttachmentStrip(
            attachments = attachments,
            busyText = attachmentBusy,
            onRemove = onRemoveAttachment,
        )
        // 聊天框预选的技能：显示成可移除的胶囊，发送时正文直接注入本轮提示词。
        ComposerSkillChips(
            skills = selectedSkills,
            onRemove = onToggleSkill,
            onClear = onClearSkills,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 40.dp)
                .padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                // 占位文案只画成一个兄弟 Text，BasicTextField 为空时读屏 / uiautomator 看不到它；
                // 同一份文案同时挂到输入框的 contentDescription 上，空输入时无障碍树里也能读到 placeholder。
                val composerPlaceholder = when {
                    editing -> "输入修改后的消息…"
                    askQuestionActive -> "输入自定义答案…"
                    running && attachments.isNotEmpty() -> "添加说明，发送后排队"
                    running -> "输入消息加入排队…"
                    attachments.isNotEmpty() -> "添加说明，或直接发送"
                    else -> personaName?.trim()?.takeIf { it.isNotEmpty() }?.let { "和${it}对话" } ?: "和Vapor对话"
                }
                if (text.isEmpty()) {
                    VaporText(
                        text = composerPlaceholder,
                        style = VaporType.Body.copy(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.1.sp),
                        color = VaporColors.Placeholder,
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = textField,
                    onValueChange = { value ->
                        // 用户手动改输入框：立刻停止语音回填与松手自动发送，避免后续流式更新/迟到校正覆盖或误发手动编辑。
                        if (voiceBound) voiceBound = false
                        voiceAutoSend = false
                        if (askQuestionActive && isEnterNewlineInsertion(textField, value)) {
                            // 答题期间：多行输入框里软键盘回车会以插入换行进来，这里把回车当发送，提交换行前的内容。
                            slashMenuOpen = false
                            submitDraft(interrupt = false)
                        } else {
                            textField = value
                            syncDraft()
                            if (askQuestionActive) {
                                // 答题期间输入框只用于填写自定义答案，不触发斜杠命令补全。
                                if (slashMenuOpen) slashMenuOpen = false
                            } else {
                                // 与 Pi 一致：输入 "/" 开头就实时弹出补全并按前缀过滤；命令与启用中的技能一起匹配，
                                // 出现空白（进入参数区）或两边都没有匹配项时收起。
                                val query = SlashCommands.queryOf(value.text)
                                val hasMatch = query != null && (
                                    SlashCommands.matching(query).isNotEmpty() ||
                                        SlashCommands.matchingSkills(skills, query).isNotEmpty()
                                    )
                                if (hasMatch) {
                                    if (!slashMenuOpen || slashMenuFocusable) {
                                        slashMenuOpen = true
                                        slashMenuFocusable = false
                                    }
                                } else if (slashMenuOpen && !slashMenuFocusable) {
                                    slashMenuOpen = false
                                }
                            }
                        }
                    },
                    textStyle = VaporType.Body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = VaporColors.BodyText),
                    cursorBrush = SolidColor(VaporColors.Primary),
                    maxLines = 5,
                    // 答题面板等待回答时：键盘动作键切成「发送」，回车直接提交当前输入框里的自定义答案。
                    keyboardOptions = KeyboardOptions(imeAction = if (askQuestionActive) ImeAction.Send else ImeAction.Default),
                    keyboardActions = KeyboardActions(
                        onSend = { if (askQuestionActive) submitDraft(interrupt = false) },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(inputFocusRequester)
                        .semantics {
                            if (text.isEmpty()) contentDescription = composerPlaceholder
                        }
                        .then(
                            if (askQuestionActive) {
                                // 硬件 / 外接键盘回车：直接提交自定义答案（Shift+回车仍换行）；输入为空时也吞掉回车，不往框里插换行。
                                Modifier.onPreviewKeyEvent { event ->
                                    val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter
                                    if (!isEnter || event.isShiftPressed) return@onPreviewKeyEvent false
                                    if (event.type == KeyEventType.KeyDown) submitDraft(interrupt = false)
                                    true
                                }
                            } else {
                                Modifier
                            },
                        ),
                )
            }
            // 一键清空：输入框里有内容时右侧出现 ×，点一下把已输入的文字连同草稿一起清掉。
            AnimatedVisibility(
                visible = text.isNotEmpty(),
                enter = fadeIn(tween(VaporMotion.DurationSymbol)) +
                    scaleIn(tween(VaporMotion.DurationSymbol), initialScale = 0.8f),
                exit = fadeOut(tween(VaporMotion.DurationControl)) +
                    scaleOut(tween(VaporMotion.DurationControl), targetScale = 0.8f),
                modifier = Modifier.align(Alignment.CenterVertically),
            ) {
                VaporIconButton(
                    icon = VaporIcons.Close,
                    contentDescription = VaporI18n.localize("清空输入"),
                    onClick = {
                        if (voiceBound) voiceBound = false
                        voiceAutoSend = false
                        if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
                        slashMenuOpen = false
                        setText("")
                    },
                    buttonSize = 32.dp,
                    iconSize = 16.dp,
                    tint = VaporColors.OnSurfaceVariant,
                )
            }
        }

        // 斜杠命令面板：输入框手打 "/" 自动补全，或左侧 "/" 按钮直接打开。
        if (slashMenuOpen || slashPanelOpen) {
            ComposerSlashPopup(
                anchorLeftPx = anchorLeftPx,
                anchorTopPx = anchorTopPx,
                anchorWidthPx = anchorWidthPx,
                query = SlashCommands.queryOf(text).orEmpty(),
                focusable = slashPanelOpen,
                // 只给「/」按钮点开的二级弹层上固定高度并垂直悬浮居中；手打 "/" 的自动补全仍按内容自适应，避免键盘弹起时面板过高。
                floatCentered = introStage && slashPanelOpen,
                onSelect = { command ->
                    setText("/${command.name} ")
                    slashMenuOpen = false
                    slashPanelOpen = false
                    pendingInputFocus = true
                },
                onDismissRequest = { slashMenuOpen = false; slashPanelOpen = false },
                skills = skills,
                selectedSkills = selectedSkills,
                onToggleSkill = { name ->
                    onToggleSkill(name)
                    // 从 "/usa" 选技能后清掉输入框里的半截斜杠前缀，避免发送时残留无用文本。
                    if (text.startsWith("/")) setText("")
                    slashMenuOpen = false
                    slashPanelOpen = false
                    pendingInputFocus = true
                },
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 与上方输入文字行相同的 4dp 横向内边距：模型胶囊左沿、发送按钮右沿与文字起点 / 终点对齐。
                .padding(start = 4.dp, end = 4.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // 左半区：模型胶囊 + 附件入口 + 快捷指令；可横向滑动。右侧是上下文球与麦克风、发送。
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    ComposerModelPill(
                        modelName = activeModel?.title ?: "未选模型",
                        modelId = activeModel?.modelId,
                        providerName = activeProvider?.name ?: "Vapor",
                        providerBaseUrl = activeProvider?.baseUrl,
                        providerBrand = activeProvider?.brand,
                        effortLabel = effort.label,
                        showEffort = thinkingSupported,
                        effortIsTop = thinkingSupported && effortTopOption != EffortOption.OFF && effort == effortTopOption,
                        expanded = modelPopupOpen,
                        enabled = true,
                        onClick = {
                            modelPopupOpen = !modelPopupOpen
                            if (modelPopupOpen) {
                                slashMenuOpen = false
                                contextPopupOpen = false
                                attachMenuOpen = false
                                knowledgePickerOpen = false
                            }
                        },
                    )
                    if (modelPopupOpen) {
                        ComposerModelPopup(
                            anchorLeftPx = anchorLeftPx,
                            anchorTopPx = anchorTopPx,
                            anchorWidthPx = anchorWidthPx,
                            settings = settings,
                            onSelectModel = onSelectModel,
                            onOpenAllModels = {
                                modelPopupOpen = false
                                onOpenAllModels()
                            },
                            onSelectEffort = onSelectEffort,
                            onTogglePin = onTogglePinnedModel,
                            onDismissRequest = { modelPopupOpen = false },
                            floatCentered = introStage,
                        )
                    }
                }

                // 附件入口：点击弹出「图片 / 拍照 / 文件」来源选择。
                Box {
                    ComposerAttachButton(
                        expanded = attachMenuOpen,
                        enabled = attachmentBusy == null,
                        onClick = {
                            if (attachMenuOpen) {
                                attachMenuOpen = false
                            } else {
                                attachMenuOpen = true
                                modelPopupOpen = false
                                slashMenuOpen = false
                                contextPopupOpen = false
                                knowledgePickerOpen = false
                            }
                        },
                    )
                    if (attachMenuOpen) {
                        ComposerAttachPopup(
                            anchorLeftPx = anchorLeftPx,
                            anchorTopPx = anchorTopPx,
                            anchorWidthPx = anchorWidthPx,
                            onPickImages = {
                                attachMenuOpen = false
                                runCatching {
                                    imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                }
                            },
                            onPickFiles = {
                                attachMenuOpen = false
                                runCatching { filePicker.launch(arrayOf("*/*")) }
                            },
                            onTakePhoto = {
                                attachMenuOpen = false
                                launchCamera()
                            },
                            onDismissRequest = { attachMenuOpen = false },
                        )
                    }
                }

                // 快捷指令入口：弹出斜杠命令 / 技能面板。
                ComposerSlashButton(
                    expanded = slashPanelOpen,
                    onClick = {
                        if (slashPanelOpen) {
                            slashPanelOpen = false
                        } else {
                            slashPanelOpen = true
                            modelPopupOpen = false
                            slashMenuOpen = false
                            attachMenuOpen = false
                            contextPopupOpen = false
                            knowledgePickerOpen = false
                        }
                    },
                )
            }

            // 右半区：上下文球、麦克风与发送，靠右排列。
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            ) {
                // 上下文球：圆环显示当前会话占模型上下文窗口的比例，点击弹出用量面板。
                // 空会话还没有任何用量时「此刻没用的就不出现」：不出空环占位，等有第一条用量后再显示。
                val showContextBall = !stats.isEmpty || suggestion != null || compacting || contextPopupOpen
                if (showContextBall) Box {
                    ContextUsageButton(
                        stats = stats,
                        contextWindow = contextWindow,
                        expanded = contextPopupOpen,
                        suggestion = suggestion,
                        onClick = {
                            contextPopupOpen = !contextPopupOpen
                            if (contextPopupOpen) {
                                modelPopupOpen = false
                                slashMenuOpen = false
                                attachMenuOpen = false
                                knowledgePickerOpen = false
                            }
                        },
                    )
                    if (contextPopupOpen) {
                        ContextUsagePopup(
                            anchorLeftPx = anchorLeftPx,
                            anchorTopPx = anchorTopPx,
                            anchorWidthPx = anchorWidthPx,
                            stats = stats,
                            contextWindow = contextWindow,
                            compacting = compacting,
                            canCompact = canCompactContext,
                            onCompact = onCompactContext,
                            suggestion = suggestion,
                            onStartNewChat = onStartNewChat,
                            onDismissSuggestion = onDismissSuggestion,
                            onDismissRequest = { contextPopupOpen = false },
                            cost = remember(stats, settings) { stats.costWith(settings.providers) },
                            onOpenPricing = onOpenSettings,
                        )
                    }
                }

                val sendInteraction = rememberVaporInteractionSource()
                val haptic = LocalHapticFeedback.current
                val hasDraft = text.isNotBlank() || attachments.isNotEmpty() || (editing && editHasAttachments)
                val showStreamingSend = running && hasDraft && !askQuestionActive && !editing

                // 麦克风：与发送按钮同尺寸，点按聆听、长按说话、上滑取消。
                ComposerVoiceBar(
                    recording = voice.recording,
                    transcribing = voice.transcribing,
                    correcting = voice.correcting,
                    holdToTalk = voice.holdToTalk,
                    elapsedMs = voice.elapsedMs,
                    level = voice.level,
                    enabled = voice.recording || (!voice.transcribing && !voice.correcting),
                    cancelArmed = voiceCancelArmed,
                    onCancelArmedChange = { setVoiceCancelArmed(it) },
                    onClick = { toggleVoiceTap() },
                    onLongPressStart = { beginVoicePress() },
                    onLongPressEnd = { endVoicePress() },
                    onLongPressCancel = { cancelVoicePress() },
                    compact = true,
                )

                // 长按说话松手后的定稿：识别/校正收尾后自动发送；低置信候选或空结果不发送，留在输入框里让用户确认。
                val voiceBusy = voice.recording || voice.transcribing || voice.correcting
                LaunchedEffect(voiceBusy) {
                    if (voiceBusy || !voiceAutoSend) return@LaunchedEffect
                    voiceAutoSend = false
                    if (!voiceBound) return@LaunchedEffect
                    // 识别结束和最终文本回填在相邻主线程任务里提交，稍等一帧再取最新输入框内容。
                    delay(80)
                    if (!voiceBound) return@LaunchedEffect
                    val correction = voice.lastCorrection
                    if (correction == null || correction.rawText.isBlank()) return@LaunchedEffect
                    if (correction.hasUncertainty) {
                        voiceBound = false
                        pendingInputFocus = true
                        return@LaunchedEffect
                    }
                    submitDraft(interrupt = false)
                }

                if (showStreamingSend) {
                    // 运行中已有新草稿：主按钮负责排队发送（长按=立即插话），左侧额外给出停止按钮。
                    val stopInteraction = rememberVaporInteractionSource()
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(VaporCorners.Soft)
                            .background(VaporColors.SurfaceContainerHighest)
                            .then(Modifier.vaporPressOverlay(stopInteraction))
                            .then(Modifier.vaporPressScale(stopInteraction))
                            .vaporClickable(stopInteraction) { onStop() },
                        contentAlignment = Alignment.Center,
                    ) {
                        VaporIcon(
                            imageVector = Icons.Outlined.Stop,
                            contentDescription = VaporI18n.localize("停止生成"),
                            modifier = Modifier.size(20.dp),
                            tint = VaporColors.OnSurface,
                        )
                    }
                }
                val stopMode = running && !hasDraft && !askQuestionActive && !editing
                val askInputEmpty = askQuestionActive && text.isBlank()
                // 空闲且没有可发送的内容（没打字 / 没附件 / 编辑时空了）：发送键退成灰态，不再是一颗亮色主按钮却按了没反应。
                val idleNoDraft = !running && !askQuestionActive && !hasDraft
                val sendInactive = stopMode || askInputEmpty || idleNoDraft
                val sendColor by androidx.compose.animation.animateColorAsState(
                    targetValue = if (sendInactive) VaporColors.SurfaceContainerHighest else VaporColors.Primary,
                    animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Standard),
                    label = "sendColor",
                )
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(VaporCorners.Soft)
                        .background(sendColor)
                        .then(Modifier.vaporPressOverlay(sendInteraction))
                        .then(Modifier.vaporPressScale(sendInteraction))
                        .combinedClickable(
                            interactionSource = sendInteraction,
                            indication = null,
                            onClick = {
                                if (stopMode) {
                                    onStop()
                                } else if (!idleNoDraft) {
                                    submitDraft(interrupt = false)
                                }
                            },
                            onLongClick = if (showStreamingSend) {
                                {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    submitDraft(interrupt = true)
                                }
                            } else {
                                null
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedContent(
                        targetState = stopMode,
                        transitionSpec = {
                            (scaleIn(tween(VaporMotion.DurationControl, easing = VaporMotion.EmphDecelerate), initialScale = 0.5f) +
                                fadeIn(tween(VaporMotion.DurationControl))) togetherWith
                                (scaleOut(tween(VaporMotion.DurationPress), targetScale = 0.5f) +
                                    fadeOut(tween(VaporMotion.DurationPress)))
                        },
                        label = "sendIcon",
                    ) { stop ->
                        VaporIcon(
                            imageVector = if (stop) Icons.Outlined.Stop else Icons.Outlined.ArrowUpward,
                            contentDescription = when {
                                stop -> "停止"
                                askQuestionActive -> "提交自定义回答"
                                editing -> "保存并重试"
                                showStreamingSend -> "排队发送，长按立即插话"
                                else -> "发送"
                            },
                            modifier = Modifier.size(20.dp),
                            tint = if (stop || askInputEmpty || idleNoDraft) VaporColors.OnSurfaceVariant else VaporColors.OnPrimary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 工具调用审批弹窗：对话页与小帮手浮层共用。
 * [onlyConvId] 非空时只显示该会话自己的审批（小帮手浮层不替后台会话弹窗）。
 */
@Composable
internal fun ApprovalDialog(viewModel: ChatViewModel, onlyConvId: String? = null) {
    val approval = viewModel.pendingApproval ?: return
    if (onlyConvId != null && approval.convId != onlyConvId) return
    Dialog(onDismissRequest = { viewModel.respondApproval(false) }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(VaporCorners.Soft)
                .background(VaporColors.SheetSurface)
                .border(1.dp, VaporColors.OutlineVariant, VaporCorners.Soft)
                .padding(18.dp),
        ) {
            val spec = studio.unl.vapor.work.specOf(approval.request.toolName)
            val entries = studio.unl.vapor.work.toolArgumentEntries(approval.request.arguments)
            VaporText(text = "允许调用「${spec.title}」？", style = VaporType.ItemHeadline, color = VaporColors.OnSurface)
            // 后台会话（用户已切到别的对话）发起的审批：标明它来自哪个会话，避免不知道是哪个任务在请求。
            if (approval.convId != viewModel.currentConversationId) {
                val fromTitle = viewModel.conversations.firstOrNull { it.id == approval.convId }?.title
                if (!fromTitle.isNullOrBlank()) {
                    VaporText(
                        text = "来自后台会话「$fromTitle」",
                        style = VaporType.Caption,
                        color = VaporColors.Primary,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            VaporText(
                text = "${approval.request.toolName} · ${spec.groupLabel} · ${approval.request.description}",
                style = VaporType.BodySmall,
                color = VaporColors.OnSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            if (entries.isEmpty()) {
                VaporText(
                    text = "（无参数）",
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    entries.take(6).forEach { (key, value) ->
                        Row(verticalAlignment = Alignment.Top) {
                            VaporText(
                                text = key,
                                style = VaporType.Caption,
                                color = VaporColors.TextTertiary,
                                modifier = Modifier.width(72.dp),
                            )
                            VaporText(
                                text = if (value.length > 120) value.take(119) + "…" else value,
                                style = VaporType.Caption,
                                color = VaporColors.OnSurface,
                                maxLines = 3,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    if (entries.size > 6) {
                        VaporText(
                            text = "…另有 ${entries.size - 6} 项参数",
                            style = VaporType.Caption,
                            color = VaporColors.TextTertiary,
                        )
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                VaporButton(
                    text = "拒绝",
                    onClick = { viewModel.respondApproval(false) },
                    style = studio.unl.vapor.ui.components.VaporButtonStyle.Ghost,
                    modifier = Modifier.weight(1f),
                )
                VaporButton(
                    text = "允许",
                    onClick = { viewModel.respondApproval(true) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * 自动总结标题失败时的即时提示条：短暂说明失败原因，出现几秒后自动收起，不常驻；
 * 点「重试」立即用同一轮内容重新请求一次。ViewModel 侧在 5.4 秒后清空状态，避免切走再回来又重新弹一次。
 */
@Composable
internal fun TitleSummaryFailureBanner(failure: TitleSummaryFailureUi, onRetry: () -> Unit) {
    var visible by remember(failure.id) { mutableStateOf(true) }
    LaunchedEffect(failure.id) {
        delay(5_000)
        visible = false
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        VaporInlineNotice(
            // 原因单独先本地化：外层模板替换参数时不会再把参数翻一遍。
            text = "自动总结标题失败：${VaporI18n.localize(failure.reason)}",
            modifier = Modifier.padding(horizontal = VaporSize.ChatBarPadding, vertical = 4.dp),
            tone = InlineNoticeTone.Warning,
            actionLabel = "重试",
            onAction = onRetry,
            maxLines = 3,
        )
    }
}

/**
 * 开启分支成功后的短暂提示条（与标题失败提示条同款内联样式）：说明对话已复制到新会话、
 * 原会话保留，点「返回原会话」一键切回；出现几秒后自动收起，ViewModel 侧在 8.4 秒后清空状态。
 */
@Composable
internal fun BranchCreatedBanner(notice: BranchCreatedUi, onReturn: () -> Unit, onDismiss: () -> Unit) {
    var visible by remember(notice.id) { mutableStateOf(true) }
    LaunchedEffect(notice.id) {
        delay(8_000)
        visible = false
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        VaporInlineNotice(
            text = "已开启分支：此前对话已复制到新会话，原会话「${notice.sourceTitle}」保持不变。",
            modifier = Modifier.padding(horizontal = VaporSize.ChatBarPadding, vertical = 4.dp),
            tone = InlineNoticeTone.Success,
            actionLabel = "返回原会话",
            onAction = onReturn,
            onDismiss = onDismiss,
            maxLines = 4,
        )
    }
}

/**
 * 新建页沿用原会话配置的提示条：说明当前新建页的模式 / 人格 / 知识库 / 项目来自原会话
 * （用消息开新对话 / 主页长按「复用聊天配置」），可在这里直接调整后再发送。用户可点「知道了」收起。
 */
@Composable
private fun NewChatCarryBanner(notice: NewChatCarryNotice, onDismiss: () -> Unit) {
    VaporInlineNotice(
        text = "已沿用原会话「${notice.sourceTitle}」的配置（模式 / 人格 / 知识库 / 项目），可在此调整后再发送。",
        modifier = Modifier.padding(horizontal = VaporSize.ChatBarPadding, vertical = 4.dp),
        tone = InlineNoticeTone.Info,
        onDismiss = onDismiss,
        maxLines = 4,
    )
}

/**
 * 悬浮「上一条信息」按钮：把第 [index] 条消息滚到顶栏下沿（和正常滚动停在一条消息开头时的位置一致）。
 * LazyColumn 的 scrollToItem(index, 0) 会把该项贴在视口最顶端（被状态栏和顶栏压住）；
 * 传负的 scrollOffset（-顶部 contentPadding）让它一次动画就落在顶栏下沿，不会先滚到顶再瞬间往下补一截。
 */
private suspend fun LazyListState.scrollToMessageTop(index: Int, animated: Boolean) {
    if (index < 0) return
    if (index == 0) {
        if (animated) animateScrollToItem(0) else scrollToItem(0)
        return
    }
    val topPadding = layoutInfo.beforeContentPadding
    if (animated) {
        animateScrollToItem(index, scrollOffset = -topPadding)
    } else {
        scrollToItem(index)
        scrollBy(-topPadding.toFloat())
    }
}

/**
 * 把列表滚到第 [index] 条（通常是最后一条消息）的最底部：
 * 条目比一屏还长时 scrollToItem 只会把它顶部对齐视口，这里再按实际测量高度补滚差额，
 * 保证流式跟随时始终看到最新输出的最后一行。[animated] 为 true 时平滑滚动，过程中可被手指拖动打断。
 */
internal suspend fun LazyListState.scrollToTail(index: Int, animated: Boolean) {
    if (index < 0) return
    var last = layoutInfo.visibleItemsInfo.lastOrNull { it.index == index }
    if (last == null) {
        if (animated) animateScrollToItem(index) else scrollToItem(index)
        last = layoutInfo.visibleItemsInfo.lastOrNull { it.index == index }
    }
    if (last != null) {
        // viewportEndOffset 含底部 contentPadding（输入区高度），真实内容底边要减掉 afterContentPadding，
        // 否则会停在输入区上沿多出的那段距离，看着像到底了其实还差一截。
        val contentBottom = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
        val overflow = last.offset + last.size - contentBottom
        if (overflow != 0) {
            // 溢出（最后一条的底边超出正文底边）往前补滚；空出来（底边比最后一条还低，比如发送后输入区变矮 /
            // 正文变短）往回补滚——两个方向都把最后一条贴齐底边，不在底部留出一条或藏掉一截。
            if (animated) animateScrollBy(overflow.toFloat()) else scrollBy(overflow.toFloat())
        }
    }
}

/** 长会话窗口化：初始只把最近这么多条消息交给 LazyColumn 排版；点「加载更早消息」每次再向前补这么多条。 */
private const val CHAT_WINDOW_INITIAL = 40
private const val CHAT_WINDOW_PAGE = 40

/** 根据当前会话状态推导 Vapor Logo 的动画预设：待机 AFK；等待模型回复（首 token / 类似等待操作）用悠闲的 AFK 待机动画；思考；工具运行搜索；正文流式输出气泡呼吸。 */
private fun vaporLogoStateOf(item: ChatItem?, running: Boolean): VaporLogoState {
    if (!running) return VaporLogoState.Afk
    val active = item?.takeIf { it.role == "assistant" && it.pending } ?: return VaporLogoState.Afk
    return when {
        active.tools.any { it.status == ToolStatus.Running } -> VaporLogoState.Searching
        active.text.isNotBlank() -> VaporLogoState.Bubble
        active.thinking.isNotBlank() -> VaporLogoState.Thinking
        else -> VaporLogoState.Afk
    }
}

/** 顶栏主标题内容：主界面筛选入口 / 分页标题 / 对话标题统一成同一种可动画切换的标题数据。 */
private sealed class BarTitleSpec {
    abstract val key: String

    /**
     * 标题在顶栏里的左基准留白：主界面标题比对话标题多 4dp（与云朵 Logo 留点呼吸间距）。
     * 跟着每个标题自己走，不用 mainListOpen 统一加减：进出对话时旧标题从自己的基准滑出、新标题停在自己的基准，
     * 不会在动画开始前被整体瞬间挪 4dp（看起来像标题先往左/右跳一下再滑）。
     */
    open val startGap: Dp get() = 0.dp

    data class Filter(val label: String) : BarTitleSpec() {
        override val key: String get() = "filter:$label"
        override val startGap: Dp get() = HomeTitleStartGap
    }

    /** 主界面顶栏的对话模式筛选切换（任务 / 聊天）：选中值单独传入，切换模式不触发标题滑入滑出。 */
    data object HomeMode : BarTitleSpec() {
        override val key: String get() = "homeMode"
        override val startGap: Dp get() = HomeTitleStartGap
    }

    data class Plain(val text: String, override val startGap: Dp = 0.dp) : BarTitleSpec() {
        override val key: String get() = "plain:$text"
    }
}

/** 主界面顶栏标题（模式胶囊 / 分页标题）比对话标题多出的左侧留白。 */
private val HomeTitleStartGap = 4.dp

/**
 * 常驻顶栏的标题切换动画（主界面筛选入口、主界面切页、主界面 ⇄ 对话页、会话之间切换全部共用）：
 * 旧标题向右滑出并渐隐，新标题从左侧向右滑入并渐显（与之前副标题同一条滑入方向与 Vapor 曲线）。
 * 标题区固定 38dp 高并垂直居中，所有标题统一用 [VaporType.BarTitle]，切换时字号与基线不跳变；
 * 动画期间标题列的容器裁掉滑出部分，不压到右侧图标。
 */
@Composable
private fun AnimatedBarTitle(
    spec: BarTitleSpec,
    onFilterClick: () -> Unit,
    homeMode: Boolean,
    onModeFilterSelect: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf(spec) }
    var leaving by remember { mutableStateOf<BarTitleSpec?>(null) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(spec.key) {
        if (spec.key == shown.key) {
            shown = spec
            return@LaunchedEffect
        }
        leaving = shown
        shown = spec
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = BarNavTransitionMs, easing = VaporMotion.Standard),
        )
        leaving = null
    }
    val slidePx = with(LocalDensity.current) { BarNavSlideDp.toPx() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .clipToBounds(),
        contentAlignment = Alignment.CenterStart,
    ) {
        val out = leaving
        if (out != null) {
            BarTitleContent(
                spec = out,
                onFilterClick = onFilterClick,
                homeMode = homeMode,
                onModeFilterSelect = onModeFilterSelect,
                modifier = Modifier.graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    translationX = p * slidePx
                    alpha = 1f - p
                },
            )
        }
        BarTitleContent(
            spec = shown,
            onFilterClick = onFilterClick,
            homeMode = homeMode,
            onModeFilterSelect = onModeFilterSelect,
            modifier = Modifier.graphicsLayer {
                val p = progress.value.coerceIn(0f, 1f)
                translationX = -(1f - p) * slidePx
                alpha = p
            },
        )
    }
}

@Composable
private fun BarTitleContent(
    spec: BarTitleSpec,
    onFilterClick: () -> Unit,
    homeMode: Boolean,
    onModeFilterSelect: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 左基准留白加在 graphicsLayer 里面：滑入滑出的位移叠在标题自己的基准位置上。
    val gapModifier = modifier.padding(start = spec.startGap)
    when (spec) {
        is BarTitleSpec.Filter -> HomeFilterEntry(
            label = spec.label,
            onClick = onFilterClick,
            modifier = gapModifier,
        )
        is BarTitleSpec.HomeMode -> HomeModeFilterSwitch(
            selected = homeMode,
            onSelect = onModeFilterSelect,
            modifier = gapModifier,
        )
        is BarTitleSpec.Plain -> VaporText(
            text = spec.text,
            modifier = gapModifier,
            style = VaporType.BarTitle,
            color = VaporColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
        )
    }
}

/** 顶栏「主界面 ⇄ 对话页」切换时长：logo 缩小、返回键 / 标题滑入滑出共用同一条 cubic 曲线。 */
private const val BarNavTransitionMs = 280

/** 顶栏返回键 / 标题从左侧滑入的距离（dp）。 */
private val BarNavSlideDp = 24.dp

/**
 * 浅色主界面 / 浅色对话页顶栏背底的栏底不透明度：与深色栏底（0.12）同档，让顶栏从顶端的 0.98 一路柔和渐隐下来、
 * 再接 12dp 淡出，不在栏底留一条硬边（原 0.55 直接切在栏底，看起来像一块硬白板）。
 * 主界面顶栏下面 2dp 处就是搜索条 / 分段条，薄薄一层淡出压过去几乎不可见，不影响搜索框。
 * 浅色对话页与主界面用同一条曲线 + 同款顶栏模糊；虚拟屏页 / 工作台 / 二级页仍用
 * [studio.unl.vapor.ui.theme.VaporColors.TopBarScrimBottom]（0.55）。
 */
private const val LightMainListScrimBottom = 0.12f

/**
 * 新建页「临时会话已打开」状态提示。
 * 位于顶栏设置按钮正下方、右沿与聊天输入框卡片右沿对齐；从右侧滑入并渐显，文字用主题色横向渐变。
 */
@Composable
private fun TemporarySessionNotice(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInHorizontally(
            animationSpec = tween(VaporMotion.DurationEnter, easing = VaporMotion.EmphDecelerate),
            initialOffsetX = { it },
        ) + fadeIn(tween(VaporMotion.DurationEnter, easing = VaporMotion.Standard)),
        exit = slideOutHorizontally(
            animationSpec = tween(VaporMotion.DurationDismiss, easing = VaporMotion.EmphAccelerate),
            targetOffsetX = { it },
        ) + fadeOut(tween(VaporMotion.DurationDismiss)),
    ) {
        val gradient = Brush.horizontalGradient(
            colors = listOf(
                VaporColors.Primary,
                VaporColors.Primary.copy(alpha = 0.55f),
            ),
        )
        VaporText(
            text = VaporI18n.localize("临时会话已打开"),
            style = VaporType.Caption.copy(
                fontWeight = FontWeight.Medium,
                brush = gradient,
            ),
            color = Color.Unspecified,
            maxLines = 1,
            softWrap = false,
        )
    }
}
