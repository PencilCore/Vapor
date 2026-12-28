// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.project.Project as VaporProject
import android.content.Context
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.AutomationScreen
import studio.unl.vapor.Conversation
import studio.unl.vapor.MessageContentHit
import studio.unl.vapor.historyRoleLabel
import studio.unl.vapor.highlightMatchRanges
import studio.unl.vapor.MemoryKnowledgeScreen
import studio.unl.vapor.MemoryTrashController
import studio.unl.vapor.Persona
import studio.unl.vapor.ConversationFolder
import com.pencilcore.vapor.core.privacy.ExportRedactionLevel
import com.pencilcore.vapor.data.ConversationTags
import studio.unl.vapor.chat.ConversationExportFormat
import studio.unl.vapor.chat.ConversationExportStore
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.chat.renderConversationExport
import studio.unl.vapor.chat.renderSessionLog
import studio.unl.vapor.chat.shareText
import studio.unl.vapor.ui.components.LocalHomeTabActive
import studio.unl.vapor.ui.components.VaporChevron
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporCornerActions
import studio.unl.vapor.ui.components.VaporDropdownMenu
import studio.unl.vapor.ui.components.VaporEffects
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporInputDialog
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporMenuItem
import studio.unl.vapor.ui.components.VaporRangeSelectState
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.rangePickTap
import studio.unl.vapor.ui.components.rangeSelectionIndices
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporSolidIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporLogo
import studio.unl.vapor.ui.components.VaporLogoLoadingState
import studio.unl.vapor.ui.components.VaporLogoState
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporEdgeBlur
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.work.SheenCycleMillis
import studio.unl.vapor.work.ShimmerCaption
import studio.unl.vapor.work.streamSheen

/**
 * 主界面：全屏会话列表（没有虚拟屏，虚拟屏在对话页向右滑出的虚拟屏页里）。
 * - 顶栏左侧是对话模式筛选切换（任务 / 聊天，只保留这两段、不再提供「全部」），只显示对应模式（chatOnly）的会话；点「新对话」时新建页跟随当前选中的模式；点搜索条左侧筛选图标（带生效筛选数量角标）打开底部「菜单与筛选」面板；
 * - 「菜单与筛选」面板按 项目 / 人格 / 文件夹 / 标签 / 时间 / 排序 分区即选即生效，实时显示匹配数量，支持一键重置；项目入口（切换项目 / 新建项目 / 管理项目）并入「项目」页签，不另占一行；
 * - 搜索：结果区上下平分（1/2 + 1/2）——上半展示标题（含标签）命中的会话，下半展示消息正文命中的片段（关键词高亮）；
 * - 底栏只保留唯一主操作「新对话」，不再重复堆放设置类入口；
 * - 会话卡片只显示标题一行（左对齐、字号略大），有标签时下方再跟一行标签小徽章（最多两个 + N）；
 *   不再展示预览、文件夹等注释文本，右侧保留置顶圆点与时间；操作菜单改为长按卡片呼出（不再有常驻三点按钮）；
 * - 多选：由主界面顶栏「会话管理」左侧的多选按钮进入，可批量分享 / 标签 / 归档 / 删除；
 * - 点击某个对话 / 新建对话进入对话页；对话页顶栏左上角返回这里。
 */
@Composable
fun HomeScreen(
    conversations: List<Conversation>,
    folders: List<ConversationFolder>,
    /** 项目列表：用于「菜单与筛选」的项目页签、生效筛选胶囊与「移动到项目…」。 */
    projects: List<VaporProject> = emptyList(),
    /** 当前选中的项目筛选：null = 全部（不按项目过滤）；"" = 未分类（不归属任何项目）；其他 = 项目 id。 */
    projectFilter: String? = null,
    onProjectFilterChange: (String?) -> Unit = {},
    onOpenProjectManager: () -> Unit = {},
    /** 打开新建项目弹层（不切走页面）。 */
    onCreateProject: () -> Unit = {},
    /** 「移动到项目… → 新建项目…」：新建后把该会话移入新项目。 */
    onCreateProjectForConversation: (Conversation) -> Unit = {},
    onConversationMoveToProject: (Conversation, String?) -> Unit = { _, _ -> },
    /** 正在执行 AI 轮次（含后台继续跑的）的会话 id：列表里这些会话行用流光标出运行状态。 */
    runningConversationIds: Set<String> = emptySet(),
    /** 主界面当前是否停在屏内：控制运行流光（离开时停掉，回来再恢复）。 */
    active: Boolean = true,
    /** 会话列表多选模式：由主界面顶栏「会话管理」左侧的多选按钮打开；打开后点行勾选，可批量分享 / 标签 / 归档 / 删除。 */
    selectionMode: Boolean = false,
    onSelectionModeChange: (Boolean) -> Unit = {},
    selectedIds: Set<String> = emptySet(),
    onSelectedIdsChange: (Set<String>) -> Unit = {},
    onNewConversation: () -> Unit,
    /** 点击会话（第二个参数保留标题边界回报位，常驻顶栏不再需要飞入起点）。 */
    onConversationSelected: (Conversation, Rect?) -> Unit,
    /** 手指按下会话条目（还没抬手点击）时回调：提前懒加载该会话的消息正文。 */
    onConversationPrefetch: (Conversation) -> Unit = {},
    onConversationTogglePin: (Conversation) -> Unit,
    onConversationRename: (Conversation, String) -> Unit,
    onConversationDelete: (Conversation) -> Unit,
    onConversationsDelete: (List<Conversation>) -> Unit,
    onConversationMoveToFolder: (Conversation, String?) -> Unit,
    onFolderCreate: (String) -> ConversationFolder?,
    onFolderRename: (ConversationFolder, String) -> Unit,
    onFolderDelete: (ConversationFolder) -> Unit,
    /** 设置某个会话的完整标签列表（单个会话的标签编辑弹层）。 */
    onConversationSetTags: (Conversation, List<String>) -> Unit = { _, _ -> },
    /** 给一批选中的会话追加同一个标签（多选批量打标签）。 */
    onConversationsAddTag: (List<Conversation>, String) -> Unit = { _, _ -> },
    /** 全局重命名标签。 */
    onTagRename: (String, String) -> Unit = { _, _ -> },
    /** 全局删除标签（只从会话上移除，不删会话）。 */
    onTagDelete: (String) -> Unit = {},
    /** 单个会话菜单「提炼为经验卡」：调用前会弹统一确认框。 */
    onConversationExtractExperience: (Conversation) -> Unit = {},
    /** 单个会话菜单「归纳标题」：让模型把整个会话重新归纳成一个短标题。 */
    onConversationSummarizeTitle: (Conversation) -> Unit = {},
    /** 单个会话菜单「复用聊天配置」：把该会话的模式 / 人格 / 知识库 / 项目带到新建页。 */
    onConversationReuseConfig: (Conversation) -> Unit = {},
    /** 单个会话菜单「归档」：收进会话管理 → 归档。 */
    onConversationArchive: (Conversation) -> Unit = {},
    /** 多选批量归档。 */
    onConversationsArchive: (List<Conversation>) -> Unit = {},
    /** 「库」页顶栏回收站按钮的跨页请求控制器。 */
    memoryTrashController: MemoryTrashController = remember { MemoryTrashController() },
    onOpenSettings: () -> Unit,
    /** 打开「模型与接口」（设置 → 模型 → 提供商）页。 */
    onOpenProviders: () -> Unit = onOpenSettings,
    /** 打开记忆库页。 */
    onOpenMemory: () -> Unit = {},
    /** 当前生效模型名称：侧边栏「模型与接口」入口的副标题。 */
    activeModelLabel: String = "",
    /** 主界面顶栏人格筛选：null = 全部；"" = 默认人格（未绑定）；其他 = 对应人格 id。 */
    personaFilter: String? = null,
    /** 会话列表是否已从本地库恢复完成；false 且列表为空时显示云朵转圈加载 Logo。 */
    conversationsLoaded: Boolean = true,
    /** 顶栏文件夹筛选入口控制器：顶栏点击 → 打开这里的筛选面板。 */
    filterController: HomeFilterController = remember { HomeFilterController() },
    /** 人格列表与人格筛选回调（筛选面板内选择）。 */
    personas: List<Persona> = emptyList(),
    onPersonaFilterChange: (String?) -> Unit = {},
    /** 主界面顶栏对话模式筛选：false = 任务；true = 聊天（只保留这两段，不再有「全部」）。 */
    modeFilter: Boolean = false,
    /** 主界面分页里嵌入「记忆与知识」/「自动化」页时复用会话 ViewModel。 */
    viewModel: ChatViewModel? = null,
    /** 当前分页变化时回调（0 会话 / 1 库 / 2 自动化），供固定顶栏切换标题。 */
    onTabChange: (Int) -> Unit = {},
    /** 自增即请求翻到「自动化」分页（自动化 · 学习录制结束后自动打开学习详情用）。 */
    jumpToTabTick: Int = 0,
    /** 自增即请求翻到「库」分页（底部「闪记已保存 · 点击查看」胶囊等外部请求，走主屏幕同款库界面）。 */
    jumpToLibraryTick: Int = 0,
    /** 翻到「库」分页的请求已消费：把共享状态里的计数清零，避免离开主界面再回来时重复跳页。 */
    onJumpToLibraryHandled: () -> Unit = {},
    /** 双栏布局：作为左侧常驻会话栏渲染（只组合会话列表页，不铺状态栏间距——外部已处理；底部 dock 的跳转交给外层路由）。 */
    sidebar: Boolean = false,
    /** 当前对话页正在看的会话 id：列表里高亮这一行。 */
    currentConversationId: String = "",
    /** 侧栏形态下底部 dock 的高亮分页由外层路由（对话 0 / 库 1 / 自动化 2）决定；null 时用内部翻页状态。 */
    dockSelectedTab: Int? = null,
    /** 侧栏形态下点底部 dock 的跳转回调；null 时内部翻页。 */
    onDockSelect: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var searchQuery by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Conversation?>(null) }
    var deleting by remember { mutableStateOf<Conversation?>(null) }
    var folderRenaming by remember { mutableStateOf<ConversationFolder?>(null) }
    var folderDeleting by remember { mutableStateOf<ConversationFolder?>(null) }
    var folderCreating by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<Conversation?>(null) }
    var movingToProject by remember { mutableStateOf<Conversation?>(null) }
    var newFolderForMove by remember { mutableStateOf<Conversation?>(null) }
    var batchDeleting by remember { mutableStateOf<List<Conversation>>(emptyList()) }
    var exporting by remember { mutableStateOf<Conversation?>(null) }
    var tagEditing by remember { mutableStateOf<Conversation?>(null) }
    var batchTagging by remember { mutableStateOf<List<Conversation>?>(null) }
    var tagRenaming by remember { mutableStateOf<String?>(null) }
    var tagDeleting by remember { mutableStateOf<String?>(null) }
    val allTags = remember(conversations) {
        conversations.flatMap { it.tags }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
    }
    val exportContext = LocalContext.current
    val exportScope = rememberCoroutineScope()

    // 离开主界面（翻到对话页 / 工作台）时退出多选，下次回来回到普通列表。
    LaunchedEffect(active) {
        if (!active) {
            onSelectionModeChange(false)
            onSelectedIdsChange(emptySet())
        }
    }
    // 多选模式下按系统返回键先退出多选，而不是直接退出主界面。
    BackHandler(enabled = active && selectionMode) {
        onSelectionModeChange(false)
        onSelectedIdsChange(emptySet())
    }

    // 会话菜单「分享」/ 多选批量「分享」：把会话渲染成纯文本（与导出同源，默认只遮凭据），直接调起系统分享面板。
    // 多个会话按选中列表顺序拼接；总长截断到 6 万字以内，避免超出系统 Intent 的传输上限导致分享面板打不开。
    val shareConversations: (List<Conversation>) -> Unit = { targets ->
        exportScope.launch {
            val parts = withContext(Dispatchers.Default) {
                targets.mapNotNull { target ->
                    // 摘要态会话先懒加载全文再渲染导出文本。
                    val full = viewModel?.loadFullConversation(target.id) ?: target
                    runCatching { renderConversationExport(full, ConversationExportFormat.Text) }
                        .getOrNull()
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                }
            }
            val raw = parts.joinToString("\n\n\n")
            val text = if (raw.length <= 60_000) raw
            else raw.take(60_000).trimEnd() + "\n\n…" + VaporI18n.localize("内容较长，已截断")
            if (text.isBlank()) {
                Toast.makeText(exportContext, VaporI18n.localize("没有可分享的文本"), Toast.LENGTH_SHORT).show()
            } else if (!exportContext.shareText(text, VaporI18n.localize("分享对话"))) {
                Toast.makeText(exportContext, VaporI18n.localize("没有可用于分享的应用"), Toast.LENGTH_SHORT).show()
            }
        }
    }
    val shareConversation: (Conversation) -> Unit = { target -> shareConversations(listOf(target)) }
    // 会话菜单「导出日志」/ 导出对话弹层的「会话日志」：把该会话的诊断日志（消息、工具调用、耗时、Token、系统通知）写成 .log 并调起分享。
    val exportConversationLog: (Conversation, ExportRedactionLevel) -> Unit = { target, level ->
        exportScope.launch {
            val full = viewModel?.loadFullConversation(target.id) ?: target
            val result = ConversationExportStore.exportSessionLog(exportContext, full, level = level)
            if (result == null) {
                Toast.makeText(exportContext, VaporI18n.localize("导出失败"), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(exportContext, VaporI18n.localize("已导出到 ${result.locationLabel}"), Toast.LENGTH_LONG).show()
                ConversationExportStore.share(exportContext, result, VaporI18n.localize("分享日志"))
            }
        }
    }

    HomePanel(
        conversations = conversations,
        folders = folders,
        projects = projects,
        projectFilter = projectFilter,
        onProjectFilterChange = onProjectFilterChange,
        onOpenProjectManager = onOpenProjectManager,
        onCreateProject = onCreateProject,
        onCreateProjectForConversation = onCreateProjectForConversation,
        runningConversationIds = runningConversationIds,
        active = active,
        glintPlaying = active,
        searchQuery = searchQuery,
        onSearchMessageHits = { q -> viewModel?.searchMessageContentHits(q).orEmpty() },
        onSearchChange = { searchQuery = it },
        onNewConversation = {
            searchQuery = ""
            onNewConversation()
        },
        onConversationSelected = { conversation, titleBounds ->
            searchQuery = ""
            onConversationSelected(conversation, titleBounds)
        },
        // 手指按下条目就先懒加载这条会话的消息正文：读取和点击后的页面转场重叠，揭开时正文通常已就位。
        onConversationPrefetch = { conversation ->
            onConversationPrefetch(conversation)
            viewModel?.ensureConversationLoaded(conversation.id)
        },
        onConversationTogglePin = onConversationTogglePin,
        onConversationRename = { renaming = it },
        onConversationDelete = { deleting = it },
        onConversationMoveToFolder = { moving = it },
        onConversationMoveToProject = { movingToProject = it },
        onConversationExport = { exporting = it },
        onConversationLogExport = { target -> exportConversationLog(target, ExportRedactionLevel.Secrets) },
        onConversationShare = shareConversation,
        onConversationEditTags = { tagEditing = it },
        onConversationExtractExperience = onConversationExtractExperience,
        onConversationSummarizeTitle = onConversationSummarizeTitle,
        onConversationReuseConfig = onConversationReuseConfig,
        onConversationArchive = onConversationArchive,
        onConversationsArchive = onConversationsArchive,
        onConversationsShare = shareConversations,
        memoryTrashController = memoryTrashController,
        onFolderCreate = { folderCreating = true },
        onFolderRename = { folderRenaming = it },
        onFolderDelete = { folderDeleting = it },
        onTagRename = { tagRenaming = it },
        onTagDelete = { tagDeleting = it },
        selectionMode = selectionMode,
        onSelectionModeChange = onSelectionModeChange,
        selectedIds = selectedIds,
        onSelectedIdsChange = onSelectedIdsChange,
        onBatchDelete = { batchDeleting = it },
        onBatchTag = { batchTagging = it },
        onOpenSettings = onOpenSettings,
        onOpenProviders = onOpenProviders,
        onOpenMemory = onOpenMemory,
        activeModelLabel = activeModelLabel,
        personaFilter = personaFilter,
        filterController = filterController,
        personas = personas,
        onPersonaFilterChange = onPersonaFilterChange,
        modeFilter = modeFilter,
        conversationsLoaded = conversationsLoaded,
        viewModel = viewModel,
        onTabChange = onTabChange,
        jumpToTabTick = jumpToTabTick,
        jumpToLibraryTick = jumpToLibraryTick,
        onJumpToLibraryHandled = onJumpToLibraryHandled,
        sidebar = sidebar,
        currentConversationId = currentConversationId,
        dockSelectedTab = dockSelectedTab,
        onDockSelect = onDockSelect,
        modifier = modifier,
    )

    renaming?.let { target ->
        VaporInputDialog(
            title = "重命名对话",
            initialValue = target.title,
            confirmText = "保存",
            placeholder = "对话标题",
            onConfirm = { value ->
                onConversationRename(target, value)
                renaming = null
            },
            onDismiss = { renaming = null },
        )
    }

    deleting?.let { target ->
        VaporConfirmDialog(
            title = "删除对话",
            message = "「${target.title}」将移入回收站，「会话管理 → 回收站」里可以恢复或彻底删除。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                onConversationDelete(target)
                deleting = null
            },
            onDismiss = { deleting = null },
        )
    }

    folderRenaming?.let { target ->
        VaporInputDialog(
            title = "重命名文件夹",
            initialValue = target.name,
            confirmText = "保存",
            placeholder = "文件夹名称",
            onConfirm = { value ->
                onFolderRename(target, value)
                folderRenaming = null
            },
            onDismiss = { folderRenaming = null },
        )
    }

    folderDeleting?.let { target ->
        val count = conversations.count { it.folderId == target.id }
        VaporConfirmDialog(
            title = "删除文件夹",
            message = "「${target.name}」将被删除" +
                if (count > 0) "，其中的 $count 个对话会移回未分类，对话内容不会丢失。" else "。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                onFolderDelete(target)
                folderDeleting = null
            },
            onDismiss = { folderDeleting = null },
        )
    }

    if (folderCreating) {
        VaporInputDialog(
            title = "新建文件夹",
            initialValue = "",
            confirmText = "创建",
            placeholder = "文件夹名称",
            onConfirm = { value ->
                onFolderCreate(value)
                folderCreating = false
            },
            onDismiss = { folderCreating = false },
        )
    }

    moving?.let { target ->
        MoveToFolderSheet(
            target = target,
            folders = folders,
            onSelect = { folderId ->
                onConversationMoveToFolder(target, folderId)
                moving = null
            },
            onCreateFolder = {
                moving = null
                newFolderForMove = target
            },
            onDismiss = { moving = null },
        )
    }

    movingToProject?.let { target ->
        MoveToProjectSheet(
            target = target,
            projects = projects,
            onSelect = { projectId ->
                val targetId = projectId?.takeIf { id -> projects.any { it.id == id } }
                if (target.projectId != targetId) onConversationMoveToProject(target, targetId)
                movingToProject = null
            },
            onCreateProject = {
                movingToProject = null
                onCreateProjectForConversation(target)
            },
            onDismiss = { movingToProject = null },
        )
    }

    exporting?.let { target ->
        ExportConversationSheet(
            target = target,
            onSelect = { format, level ->
                exporting = null
                exportScope.launch {
                    // 摘要态会话先懒加载全文，避免导出 / 复制出空内容。
                    val full = viewModel?.loadFullConversation(target.id) ?: target
                    val result = ConversationExportStore.export(exportContext, full, format, level = level)
                    if (result == null) {
                        Toast.makeText(exportContext, VaporI18n.localize("导出失败"), Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(exportContext, VaporI18n.localize("已导出到 ${result.locationLabel}"), Toast.LENGTH_LONG).show()
                        ConversationExportStore.share(exportContext, result, "分享对话")
                    }
                }
            },
            onSelectLog = { level ->
                exporting = null
                exportConversationLog(target, level)
            },
            onCopyAll = { level ->
                exporting = null
                exportScope.launch {
                    val full = viewModel?.loadFullConversation(target.id) ?: target
                    // 渲染放到后台线程，长会话也不会卡住弹层收起。
                    val text = withContext(Dispatchers.Default) {
                        runCatching { renderConversationExport(full, ConversationExportFormat.Text, level = level) }.getOrNull()
                    }
                    copyExportToClipboard(
                        exportContext,
                        text,
                        copiedMessage = "已复制全部文本（${text?.length ?: 0} 字）",
                        tooLongMessage = "文本过长，复制失败，请改用纯文本导出",
                    )
                }
            },
            onCopyMarkdown = { level ->
                exporting = null
                exportScope.launch {
                    val full = viewModel?.loadFullConversation(target.id) ?: target
                    val text = withContext(Dispatchers.Default) {
                        runCatching { renderConversationExport(full, ConversationExportFormat.Markdown, level = level) }.getOrNull()
                    }
                    copyExportToClipboard(
                        exportContext,
                        text,
                        copiedMessage = "已复制 Markdown（${text?.length ?: 0} 字）",
                        tooLongMessage = "文本过长，复制失败，请改用纯文本导出",
                    )
                }
            },
            onCopyLog = { level ->
                exporting = null
                exportScope.launch {
                    val full = viewModel?.loadFullConversation(target.id) ?: target
                    val text = withContext(Dispatchers.Default) {
                        runCatching { renderSessionLog(full, level = level) }.getOrNull()
                    }
                    copyExportToClipboard(
                        exportContext,
                        text,
                        copiedMessage = "已复制日志（${text?.length ?: 0} 字）",
                        tooLongMessage = "日志过长，复制失败，请改用导出日志",
                    )
                }
            },
            onDismiss = { exporting = null },
        )
    }

    newFolderForMove?.let { target ->
        VaporInputDialog(
            title = "新建文件夹",
            initialValue = "",
            confirmText = "创建",
            placeholder = "文件夹名称",
            message = "创建后会把「${target.title}」移入这个文件夹。",
            onConfirm = { value ->
                val name = value.trim()
                if (name.isNotEmpty()) {
                    val created = onFolderCreate(name)
                    if (created != null) onConversationMoveToFolder(target, created.id)
                }
                newFolderForMove = null
            },
            onDismiss = { newFolderForMove = null },
        )
    }

    if (batchDeleting.isNotEmpty()) {
        val count = batchDeleting.size
        VaporConfirmDialog(
            title = "删除 $count 个对话",
            message = "选中的 $count 个对话将移入回收站，可在「会话管理 → 回收站」恢复或彻底删除。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                onConversationsDelete(batchDeleting)
                onSelectionModeChange(false)
                onSelectedIdsChange(emptySet())
                batchDeleting = emptyList()
            },
            onDismiss = { batchDeleting = emptyList() },
        )
    }

    tagEditing?.let { target ->
        TagEditorSheet(
            target = target,
            allTags = allTags,
            onSave = { tags ->
                onConversationSetTags(target, tags)
                tagEditing = null
            },
            onDismiss = { tagEditing = null },
        )
    }

    batchTagging?.let { targets ->
        AddTagSheet(
            targets = targets,
            allTags = allTags,
            onApply = { tag ->
                onConversationsAddTag(targets, tag)
                batchTagging = null
            },
            onDismiss = { batchTagging = null },
        )
    }

    tagRenaming?.let { oldName ->
        VaporInputDialog(
            title = "重命名标签",
            initialValue = oldName,
            confirmText = "保存",
            placeholder = "标签名称",
            onConfirm = { value ->
                val next = value.trim()
                if (next.isNotEmpty()) onTagRename(oldName, next)
                tagRenaming = null
            },
            onDismiss = { tagRenaming = null },
        )
    }

    tagDeleting?.let { name ->
        val count = conversations.count { name in it.tags }
        VaporConfirmDialog(
            title = "删除标签",
            message = "「$name」将从 $count 个对话上移除，对话内容不会丢失。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                onTagDelete(name)
                tagDeleting = null
            },
            onDismiss = { tagDeleting = null },
        )
    }
}


@Composable
private fun HomePanel(
    conversations: List<Conversation>,
    folders: List<ConversationFolder>,
    projects: List<VaporProject> = emptyList(),
    projectFilter: String? = null,
    onProjectFilterChange: (String?) -> Unit = {},
    onOpenProjectManager: () -> Unit = {},
    onCreateProject: () -> Unit = {},
    onCreateProjectForConversation: (Conversation) -> Unit = {},
    runningConversationIds: Set<String>,
    /** 主界面是否停在屏内：控制运行流光与列表入场动画。 */
    active: Boolean = true,
    /** 主界面在屏内时才让运行中会话的流光跑帧循环（翻走时停掉，回来再恢复）。 */
    glintPlaying: Boolean,
    searchQuery: String,
    /** 在消息正文里搜索命中关键词的消息（含展示片段；已加载会话扫内存 + 摘要态会话查数据库），供输入防抖后调用。 */
    onSearchMessageHits: suspend (String) -> List<MessageContentHit>,
    onSearchChange: (String) -> Unit,
    onNewConversation: () -> Unit,
    onConversationSelected: (Conversation, Rect?) -> Unit,
    /** 手指按下会话条目（还没抬手点击）时回调：提前懒加载该会话的消息正文，让读库 / 解码和页面转场重叠。 */
    onConversationPrefetch: (Conversation) -> Unit = {},
    onConversationTogglePin: (Conversation) -> Unit,
    onConversationRename: (Conversation) -> Unit,
    onConversationDelete: (Conversation) -> Unit,
    onConversationMoveToFolder: (Conversation) -> Unit,
    onConversationMoveToProject: (Conversation) -> Unit = {},
    onConversationExport: (Conversation) -> Unit,
    onConversationLogExport: (Conversation) -> Unit = {},
    onConversationShare: (Conversation) -> Unit = {},
    onConversationEditTags: (Conversation) -> Unit,
    onConversationExtractExperience: (Conversation) -> Unit = {},
    onConversationSummarizeTitle: (Conversation) -> Unit = {},
    onConversationReuseConfig: (Conversation) -> Unit = {},
    onConversationArchive: (Conversation) -> Unit = {},
    onConversationsArchive: (List<Conversation>) -> Unit = {},
    onConversationsShare: (List<Conversation>) -> Unit = {},
    memoryTrashController: MemoryTrashController = remember { MemoryTrashController() },
    onFolderCreate: () -> Unit,
    onFolderRename: (ConversationFolder) -> Unit,
    onFolderDelete: (ConversationFolder) -> Unit,
    onTagRename: (String) -> Unit,
    onTagDelete: (String) -> Unit,
    selectionMode: Boolean,
    onSelectionModeChange: (Boolean) -> Unit,
    selectedIds: Set<String>,
    onSelectedIdsChange: (Set<String>) -> Unit,
    onBatchDelete: (List<Conversation>) -> Unit,
    onBatchTag: (List<Conversation>) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenMemory: () -> Unit,
    activeModelLabel: String,
    personaFilter: String? = null,
    filterController: HomeFilterController,
    personas: List<Persona> = emptyList(),
    onPersonaFilterChange: (String?) -> Unit = {},
    /** 主界面顶栏对话模式筛选：false = 任务；true = 聊天（只保留这两段，不再有「全部」）。 */
    modeFilter: Boolean = false,
    conversationsLoaded: Boolean = true,
    viewModel: ChatViewModel? = null,
    onTabChange: (Int) -> Unit = {},
    jumpToTabTick: Int = 0,
    jumpToLibraryTick: Int = 0,
    onJumpToLibraryHandled: () -> Unit = {},
    /** 双栏布局：作为左侧常驻会话栏渲染（只有会话列表页，外部已处理状态栏间距）。 */
    sidebar: Boolean = false,
    /** 当前对话页正在看的会话 id：列表里高亮这一行。 */
    currentConversationId: String = "",
    /** 侧栏形态下底部 dock 高亮的分页（由外层路由决定）；null 时用内部分页状态。 */
    dockSelectedTab: Int? = null,
    /** 侧栏形态下点底部 dock 的跳转回调；null 时内部翻页。 */
    onDockSelect: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // 筛选状态：按文件夹、标签、时间范围与排序方式组合过滤；搜索词与筛选条件叠加生效。
    var folderFilter by remember { mutableStateOf<DrawerFolderFilter>(DrawerFolderFilter.All) }
    var tagFilter by remember { mutableStateOf<String?>(null) }
    var timeFilter by remember { mutableStateOf(DrawerTimeFilter.All) }
    var sortMode by remember { mutableStateOf(DrawerSort.Recent) }
    // 筛选面板（由顶栏文件夹入口或搜索条左侧筛选按钮打开）。
    var filterSheetVisible by remember { mutableStateOf(false) }
    LaunchedEffect(filterController.openRequest) {
        if (filterController.openRequest > 0) {
            filterSheetVisible = true
            filterController.consumeOpen()
        }
    }

    val activeProject = projectFilter?.takeIf { it.isNotEmpty() }?.let { id -> projects.firstOrNull { it.id == id } }
    val hasProjectFilter = projectFilter == "" || activeProject != null
    LaunchedEffect(projects, projectFilter) {
        if (!projectFilter.isNullOrEmpty() && projects.none { it.id == projectFilter }) onProjectFilterChange(null)
    }
    val folderIds = remember(folders) { folders.map { it.id }.toSet() }
    // 文件夹被删除后，指向它的筛选自动回落到「全部」。
    val activeFolderFilter = when (val filter = folderFilter) {
        is DrawerFolderFilter.Folder -> if (filter.id in folderIds) filter else DrawerFolderFilter.All
        else -> filter
    }
    LaunchedEffect(folderIds) {
        val filter = folderFilter
        if (filter is DrawerFolderFilter.Folder && filter.id !in folderIds) {
            folderFilter = DrawerFolderFilter.All
        }
    }
    // 标签全集：从所有会话的标签汇总；标签被重命名 / 删除后，指向旧名字的筛选自动失效。
    val allTags = remember(conversations) {
        conversations.flatMap { it.tags }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
    }
    val activeTag = tagFilter?.takeIf { it in allTags }
    LaunchedEffect(allTags) {
        if (tagFilter != null && tagFilter !in allTags) tagFilter = null
    }
    val query = searchQuery.trim()
    // 消息正文搜索：摘要态历史会话的消息不在内存里，输入停顿 150ms 后交给 ViewModel 查（已加载会话仍扫内存）。
    // 结果带关键词周围的正文片段，供搜索界面的「内容」区展示。
    var messageHits by remember { mutableStateOf<List<MessageContentHit>>(emptyList()) }
    var contentSearchPending by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        if (query.isEmpty()) {
            messageHits = emptyList()
            contentSearchPending = false
            return@LaunchedEffect
        }
        contentSearchPending = true
        messageHits = emptyList()
        delay(150)
        messageHits = runCatching { onSearchMessageHits(query) }.getOrDefault(emptyList())
        contentSearchPending = false
    }
    val messageMatchIds = remember(messageHits) { messageHits.mapTo(HashSet()) { it.conversationId } }
    val activePersonaLabel: String? = when (val filter = personaFilter) {
        null -> null
        "" -> "默认人格"
        else -> personas.firstOrNull { it.id == filter }?.name ?: "人格"
    }
    // 主界面顶栏的「任务 / 聊天」是常驻的视图分页（不再有「全部」），不计入筛选角标，也不随「重置」清除。
    val hasActiveFilter = hasProjectFilter ||
        activeFolderFilter != DrawerFolderFilter.All ||
        activeTag != null ||
        timeFilter != DrawerTimeFilter.All ||
        sortMode != DrawerSort.Recent ||
        personaFilter != null
    val activeFilterCount = (if (hasProjectFilter) 1 else 0) +
        (if (activeFolderFilter != DrawerFolderFilter.All) 1 else 0) +
        (if (activeTag != null) 1 else 0) +
        (if (timeFilter != DrawerTimeFilter.All) 1 else 0) +
        (if (sortMode != DrawerSort.Recent) 1 else 0) +
        (if (personaFilter != null) 1 else 0)
    val activeFolder = (activeFolderFilter as? DrawerFolderFilter.Folder)?.let { filter ->
        folders.firstOrNull { it.id == filter.id }
    }
    SideEffect {
        filterController.label = when (activeFolderFilter) {
            DrawerFolderFilter.All -> "全部对话"
            DrawerFolderFilter.Root -> "未分类"
            is DrawerFolderFilter.Folder -> activeFolder?.name ?: "文件夹"
        }
    }

    // 项目筛选先过一层：全部对话 / 未分类 / 指定项目下的会话；其余筛选与搜索都在此基础上叠加。
    val projectMatched = remember(conversations, projectFilter, activeProject?.id) {
        when {
            projectFilter == null -> conversations
            projectFilter.isEmpty() -> conversations.filter { it.projectId.isNullOrBlank() }
            activeProject != null -> conversations.filter { it.projectId == activeProject.id }
            else -> conversations
        }
    }
    // 「菜单与筛选 → 项目」页签的计数：按人格 / 模式 / 搜索词统计，不受当前项目筛选影响，便于直接切换项目。
    val projectCountBase = remember(conversations, personaFilter, modeFilter, searchQuery, messageMatchIds) {
        val q = searchQuery.trim()
        conversations.filter { conv ->
            val personaOk = when (personaFilter) {
                null -> true
                "" -> conv.personaId.isNullOrBlank()
                else -> conv.personaId == personaFilter
            }
            val modeOk = conv.chatOnly == modeFilter
            val queryOk = q.isEmpty() ||
                conv.title.contains(q, ignoreCase = true) ||
                conv.tags.any { it.contains(q, ignoreCase = true) } ||
                conv.id in messageMatchIds
            personaOk && modeOk && queryOk
        }
    }
    val projectCounts = remember(projectCountBase) {
        projectCountBase.groupingBy { conv -> conv.projectId?.takeIf { it.isNotBlank() } ?: "" }.eachCount()
    }
    // 主界面顶栏人格筛选先过一层：全部 / 默认人格（未绑定）/ 指定人格；侧栏统计与列表都基于这一层。
    val personaMatched = remember(projectMatched, personaFilter) {
        when (personaFilter) {
            null -> projectMatched
            "" -> projectMatched.filter { it.personaId.isNullOrBlank() }
            else -> projectMatched.filter { it.personaId == personaFilter }
        }
    }
    // 主界面顶栏的模式筛选再过一层：false = 任务（完整智能体）；true = 聊天（chatOnly）。
    val modeMatched = remember(personaMatched, modeFilter) {
        personaMatched.filter { it.chatOnly == modeFilter }
    }
    // 仅按搜索词匹配（供筛选面板统计各文件夹命中数量）。
    val searchMatched = remember(modeMatched, searchQuery, messageMatchIds) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            modeMatched
        } else {
            modeMatched.filter { conv ->
                conv.title.contains(q, ignoreCase = true) ||
                    conv.tags.any { it.contains(q, ignoreCase = true) } ||
                    conv.id in messageMatchIds
            }
        }
    }
    val filtered = remember(searchMatched, activeFolderFilter, activeTag, timeFilter, sortMode, folderIds) {
        val startToday = startOfDayMillis(System.currentTimeMillis())
        val last7Start = startToday - 6L * DAY_MILLIS
        val last30Start = startToday - 29L * DAY_MILLIS
        val byFolder = searchMatched.filter { conv ->
            when (activeFolderFilter) {
                DrawerFolderFilter.All -> true
                DrawerFolderFilter.Root -> conv.folderId == null || conv.folderId !in folderIds
                is DrawerFolderFilter.Folder -> conv.folderId == activeFolderFilter.id
            }
        }
        val byTag = byFolder.filter { conv -> activeTag == null || activeTag in conv.tags }
        val byTime = byTag.filter { conv ->
            when (timeFilter) {
                DrawerTimeFilter.All -> true
                DrawerTimeFilter.Today -> conv.updatedAt >= startToday
                DrawerTimeFilter.Last7 -> conv.updatedAt >= last7Start
                DrawerTimeFilter.Last30 -> conv.updatedAt >= last30Start
                DrawerTimeFilter.Older -> conv.updatedAt < last30Start
            }
        }
        val comparator = when (sortMode) {
            DrawerSort.Recent -> compareByDescending<Conversation> { it.pinned }.thenByDescending { it.updatedAt }
            DrawerSort.Oldest -> compareByDescending<Conversation> { it.pinned }.thenBy { it.createdAt }
            DrawerSort.Title -> compareByDescending<Conversation> { it.pinned }.thenBy { it.title.lowercase() }
        }
        byTime.sortedWith(comparator)
    }
    // 主界面搜索：结果区上下平分——上半展示标题（含标签）命中的会话，下半展示消息正文命中的片段。
    val titleMatched = remember(filtered, query) {
        if (query.isEmpty()) filtered else filtered.filter { conv ->
            conv.title.contains(query, ignoreCase = true) ||
                conv.tags.any { tag -> tag.contains(query, ignoreCase = true) }
        }
    }
    val contentMatched = remember(messageHits, filtered, query) {
        if (query.isEmpty()) {
            emptyList()
        } else {
            val hitsByConv = messageHits.groupBy { it.conversationId }
            filtered.flatMap { conv -> hitsByConv[conv.id].orEmpty().map { hit -> conv to hit } }
        }
    }
    val groups = remember(filtered) { filtered.groupForDrawer() }
    // 列表实际展示顺序（分组展开后的展平顺序）：按标题 / 最早排序时分组顺序可能与 filtered 不同，连选区间按这个顺序算。
    val displayOrder = remember(groups) { groups.flatMap { group -> group.items.map { it.id } } }
    // 正在执行的会话按列表顺序排号：多条同时在跑时，流光按这个顺序一条接一条接力扫过。
    val runningOrder = remember(groups, runningConversationIds) {
        val order = HashMap<String, Int>()
        groups.forEach { group ->
            group.items.forEach { conversation ->
                if (conversation.id in runningConversationIds) order[conversation.id] = order.size
            }
        }
        order
    }
    val countsInFolder = remember(searchMatched, folders) {
        folders.associate { folder -> folder.id to searchMatched.count { it.folderId == folder.id } }
    }
    val rootCount = remember(searchMatched, folderIds) {
        searchMatched.count { it.folderId == null || it.folderId !in folderIds }
    }
    val countInTag = remember(searchMatched, allTags) {
        allTags.associateWith { tag -> searchMatched.count { tag in it.tags } }
    }
    val selectedConversations = remember(conversations, selectedIds) {
        conversations.filter { it.id in selectedIds }
    }
    val exitSelection: () -> Unit = {
        onSelectedIdsChange(emptySet())
        onSelectionModeChange(false)
    }
    // 连选（从这里选择到…，只在多选里可用）：按钮只是状态开关；打开后由用户自己先点一行作起点、再点一行作终点。
    var rangeMode by remember { mutableStateOf(false) }
    var rangeStartId by remember { mutableStateOf<String?>(null) }
    // 退出多选（取消 / 批量操作完成）后关闭连选并清掉起点。
    LaunchedEffect(selectionMode) {
        if (!selectionMode) {
            rangeMode = false
            rangeStartId = null
        }
    }
    // 列表滚动位置记忆：进会话再返回、甚至杀进程重开都回到上次停留的位置。
    // 「任务 / 聊天」两个分页各记各的位置：切换分页不重置列表，切回某分页时落回它上次停留的位置。
    // 以首项下标 + 像素偏移存进 SharedPreferences：HomeScreen 离开主界面会被销毁，返回时从存档恢复。
    val scrollContext = LocalContext.current
    val scrollPrefs = remember { scrollContext.getSharedPreferences("vapor_home_list_scroll", android.content.Context.MODE_PRIVATE) }
    // 任务分页沿用旧版唯一的 index / offset 存档，聊天分页用独立键，互不覆盖。
    val taskListState = rememberLazyListState(
        initialFirstVisibleItemIndex = scrollPrefs.getInt("index", 0),
        initialFirstVisibleItemScrollOffset = scrollPrefs.getInt("offset", 0),
    )
    val chatListState = rememberLazyListState(
        initialFirstVisibleItemIndex = scrollPrefs.getInt("chat_index", 0),
        initialFirstVisibleItemScrollOffset = scrollPrefs.getInt("chat_offset", 0),
    )
    val listState = if (modeFilter) chatListState else taskListState
    // 滚动过程中防抖落盘；离开组合时再补存一次，避免快速点进会话丢掉最后位置（两个分页的状态各存各的）。
    PersistentHomeScroll(taskListState, scrollPrefs, "index", "offset")
    PersistentHomeScroll(chatListState, scrollPrefs, "chat_index", "chat_offset")
    // 列表入场动画：筛选或搜索变化时换一代 token，条目依次缓缓上滑浮现。
    // 冷启动数据载入完成不算「筛选变化」：列表刚出现时条目本来就会以初始 token 播一遍入场，
    // 若把 conversationsLoaded 也算进 key，数据落库完成会紧跟着再换一代 token，把整屏条目重置成透明重播，
    // 冷启动列表就会明显闪一下、卡一下。
    var entranceToken by remember { mutableIntStateOf(0) }
    var entranceReady by remember { mutableStateOf(false) }
    val entranceSettled = remember { mutableStateMapOf<String, Int>() }
    LaunchedEffect(query, activeFolderFilter, activeTag, timeFilter, sortMode, personaFilter, modeFilter, projectFilter) {
        if (!entranceReady) {
            entranceReady = true
            return@LaunchedEffect
        }
        entranceToken += 1
    }
    // 离开主界面（glintPlaying true→false）绝不能换 token：否则点进会话的同一瞬间所有卡片会被重置成透明、
    // 再从头重播上滑入场，主界面淡出的这 300ms 里列表是整片空的。只有重新回到主界面（false→true）才重播入场。
    var entranceWasLive by remember { mutableStateOf(glintPlaying) }
    LaunchedEffect(glintPlaying) {
        if (glintPlaying && !entranceWasLive) entranceToken += 1
        entranceWasLive = glintPlaying
    }
    // 筛选条件变化后回到列表顶部（首次进入组合除外，避免把刚恢复的滚动位置冲掉）。
    // 「任务 / 聊天」分页切换不算筛选变化：两个分页各有独立的 LazyListState，切过去落回该分页自己的位置。
    var filterScrollReady by remember { mutableStateOf(false) }
    LaunchedEffect(activeFolderFilter, activeTag, timeFilter, sortMode, searchQuery, personaFilter, projectFilter) {
        if (!filterScrollReady) {
            filterScrollReady = true
            return@LaunchedEffect
        }
        listState.scrollToItem(0)
    }

    val showSecondaryPills = hasProjectFilter ||
        activeTag != null ||
        timeFilter != DrawerTimeFilter.All ||
        sortMode != DrawerSort.Recent
    // 人格列表变化后，若筛选指向的人格已被删除，自动回落到「全部」。
    LaunchedEffect(personas, personaFilter) {
        val filter = personaFilter
        if (!filter.isNullOrEmpty() && personas.none { it.id == filter }) {
            onPersonaFilterChange(null)
        }
    }
    val personaConversationCounts = remember(conversations) {
        val defaultCount = conversations.count { it.personaId.isNullOrBlank() }
        val byId = conversations.mapNotNull { it.personaId?.takeIf { id -> id.isNotBlank() } }
            .groupingBy { it }.eachCount()
        byId + ("" to defaultCount)
    }
    val density = LocalDensity.current
    // 侧栏形态：状态栏间距由 HomeSidebar 统一处理（它顶部还有一行 44dp 的 Logo / 模式切换 / 操作），这里不再重复让位；
    // 顶栏（56dp）也不在侧栏里（由 HomeSidebar 头部替代），只剩搜索区 58dp。
    val statusTopDp = if (sidebar) 0.dp else with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    val navBottomDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
    // 顶栏 56dp + 搜索区 58dp（46dp 搜索条 + 上下留白）；有生效的项目 / 标签 / 时间 / 排序胶囊时再让出 34dp。
    val headerHeight = (if (sidebar) 0.dp else VaporSize.BarHeight) + 58.dp + if (showSecondaryPills) 34.dp else 0.dp
    val dockReserve = 96.dp

    // ---------- 连选：从这里选择到…（仅多选里可用，按钮只是状态开关） ----------
    // 打开连选后不替用户决定起点 / 终点：用户第一次点的行记为起点（行内标「起点」），
    // 第二次点的行记为终点，把两行之间（含两端，向上向下都行）整段加入已选，随后自动关闭连选；原有勾选保留。
    fun toggleRangeMode() {
        if (!selectionMode) return
        rangeMode = !rangeMode
        rangeStartId = null
    }
    fun clearRangeMode() {
        rangeMode = false
        rangeStartId = null
    }
    fun handleRangeTap(conversationId: String) {
        if (!rangeMode) return
        val (startId, endId) = rangePickTap(rangeStartId, conversationId)
        if (endId == null) {
            rangeStartId = startId
            return
        }
        val anchorIndex = displayOrder.indexOf(startId)
        val endIndex = displayOrder.indexOf(endId)
        val indices = rangeSelectionIndices(displayOrder.size, anchorIndex, endIndex)
        if (indices != null) {
            onSelectedIdsChange(selectedIds + displayOrder.subList(indices.first, indices.last + 1))
        }
        clearRangeMode()
    }
    // 筛选 / 搜索条件变化后起点已不在同一列表里，直接关闭连选。
    LaunchedEffect(activeFolderFilter, activeTag, timeFilter, sortMode, searchQuery, personaFilter, modeFilter, projectFilter, query) {
        clearRangeMode()
    }
    // 连选打开时按返回只关闭连选，仍留在多选里（外层返回键处理普通多选退出）。
    BackHandler(enabled = rangeMode) {
        clearRangeMode()
    }

    // 主界面三个左右滑动分页：会话 / 库（页内分段：记忆库｜闪记）/ 自动化（经验库｜学习｜计划任务）；顶栏与底栏始终固定不动。
    // 侧栏形态只有会话分页（库 / 自动化由双栏右栏承载，底部 dock 只是右栏导航的高亮指示）。
    val homePagerState = rememberPagerState(pageCount = { if (sidebar) 1 else 3 })
    val homeScope = rememberCoroutineScope()
    LaunchedEffect(homePagerState.currentPage) { onTabChange(homePagerState.currentPage) }
    // 自动化 · 学习：录制结束回到 Vapor 时由外层触发，翻到「自动化」分页（2）。
    LaunchedEffect(jumpToTabTick) {
        if (jumpToTabTick > 0 && !sidebar) {
            homeScope.launch { homePagerState.animateScrollToPage(2) }
        }
    }
    // 底部「闪记已保存 · 点击查看」胶囊 / 外部请求：翻到「库」分页（1），显示主屏幕同款的嵌入式库界面。
    LaunchedEffect(jumpToLibraryTick) {
        if (jumpToLibraryTick > 0 && !sidebar) {
            onJumpToLibraryHandled()
            homeScope.launch { homePagerState.animateScrollToPage(1) }
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
    ) {
        HorizontalPager(
            state = homePagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            when (page) {
                0 -> Box(modifier = Modifier.fillMaxSize()) {
        // 列表层铺满整屏：顶部与底部做和对话页同款的真实渐变模糊。
        // 顶部模糊带与对话页完全一致（状态栏 + 顶栏 56dp + 12dp 渐隐，不做实色遮罩），
        // 搜索条和底部浮条各自浮在列表之上，不再额外叠第二层遮罩或把模糊带拉到搜索区下方。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .vaporEdgeBlur(
                    topExtent = if (sidebar) 0.dp else statusTopDp + VaporSize.BarHeight + 12.dp,
                    bottomExtent = navBottomDp + dockReserve,
                    topRadius = VaporSize.EdgeBlurRadius,
                    bottomRadius = VaporSize.EdgeBlurRadius,
                    topMaxAlpha = 0f,
                    bottomMaxAlpha = 0f,
                ),
        ) {
            if (query.isNotEmpty()) {
                // 主界面搜索：上 1/2 显示标题（含标签）命中，下 1/2 显示消息正文命中并展示关键词片段。
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            start = VaporSize.ChatBarPadding,
                            end = VaporSize.ChatBarPadding,
                            top = statusTopDp + headerHeight + 8.dp,
                            bottom = navBottomDp + dockReserve + 8.dp,
                        ),
                ) {
                    Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        SearchSectionHeader(label = "标题", count = titleMatched.size)
                        if (titleMatched.isEmpty()) {
                            SearchSectionEmpty(text = "没有标题匹配的对话", modifier = Modifier.weight(1f))
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                contentPadding = PaddingValues(bottom = 4.dp),
                            ) {
                                itemsIndexed(
                                    titleMatched,
                                    key = { _, conv -> "search-title-${conv.id}" },
                                ) { index, conversation ->
                                    StaggeredListEntrance(
                                        token = entranceToken,
                                        settledKey = "search-title-${conversation.id}",
                                        index = index,
                                        settled = entranceSettled,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp),
                                    ) {
                                    DrawerConversationItem(
                                        conversation = conversation,
                                        isFirstInGroup = index == 0,
                                        isLastInGroup = index == titleMatched.lastIndex,
                                        running = conversation.id in runningConversationIds,
                                        runningIndex = runningOrder[conversation.id] ?: 0,
                                        runningCount = runningOrder.size,
                                        glintPlaying = glintPlaying,
                                        checked = conversation.id in selectedIds,
                                        current = conversation.id == currentConversationId,
                                        selectionMode = selectionMode,
                                        selectedIds = selectedIds,
                                        onSelectedIdsChange = onSelectedIdsChange,
                                        rangeMode = rangeMode,
                                        rangeAnchor = rangeMode && rangeStartId == conversation.id,
                                        onRangeTap = { target -> handleRangeTap(target.id) },
                                        onConversationSelected = onConversationSelected,
                                        onConversationPrefetch = onConversationPrefetch,
                                        onConversationTogglePin = onConversationTogglePin,
                                        onConversationRename = onConversationRename,
                                        onConversationMoveToFolder = onConversationMoveToFolder,
                                        onConversationMoveToProject = onConversationMoveToProject,
                                        onConversationExport = onConversationExport,
                                        onConversationLogExport = onConversationLogExport,
                                        onConversationShare = onConversationShare,
                                        onConversationEditTags = onConversationEditTags,
                                        onConversationExtractExperience = onConversationExtractExperience,
                                        onConversationSummarizeTitle = onConversationSummarizeTitle,
                                        onConversationReuseConfig = onConversationReuseConfig,
                                        onConversationArchive = onConversationArchive,
                                        onConversationDelete = onConversationDelete,
                                    )
                                    }
                                    }
                                }
                            }
                        }
                    }
                    // 上下两半之间的细分隔线。
                    Box(
                        modifier = Modifier
                            .padding(vertical = 8.dp)
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(VaporColors.Hairline),
                    )
                    Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        SearchSectionHeader(label = "内容", count = contentMatched.size)
                        if (contentMatched.isEmpty()) {
                            SearchSectionEmpty(
                                text = if (contentSearchPending) "正在搜索消息内容…" else "没有内容匹配的消息",
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                contentPadding = PaddingValues(bottom = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                itemsIndexed(
                                    contentMatched,
                                    key = { _, row ->
                                        "search-content-${row.second.conversationId}-${row.second.ordinal}"
                                    },
                                ) { _, row ->
                                    val hitConv = row.first
                                    val hit = row.second
                                    SearchContentHitCard(
                                        query = query,
                                        conversation = hitConv,
                                        hit = hit,
                                        selectionMode = selectionMode,
                                        selected = hitConv.id in selectedIds,
                                        onPrefetch = { onConversationPrefetch(hitConv) },
                                        onClick = {
                                            if (selectionMode) {
                                                onSelectedIdsChange(
                                                    if (hitConv.id in selectedIds) selectedIds - hitConv.id else selectedIds + hitConv.id,
                                                )
                                            } else {
                                                onConversationSelected(hitConv, null)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
            // 「任务 / 聊天」两个分页各用一个独立的 LazyListState：按分页 key 挂载列表，切换分页后直接落到该分页上次停留的位置。
            key(modeFilter) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = VaporSize.ChatBarPadding,
                    end = VaporSize.ChatBarPadding,
                    top = statusTopDp + headerHeight + 8.dp,
                    bottom = navBottomDp + dockReserve + 8.dp,
                ),
            ) {
                if (activeFolderFilter != DrawerFolderFilter.All) {
                    item(key = "folder-context-${activeFolder?.id ?: "root"}") {
                        FolderContextHeader(
                            name = when (activeFolderFilter) {
                                DrawerFolderFilter.Root -> "未分类"
                                is DrawerFolderFilter.Folder -> activeFolder?.name ?: "文件夹"
                                DrawerFolderFilter.All -> ""
                            },
                            isRoot = activeFolderFilter == DrawerFolderFilter.Root,
                            count = filtered.size,
                            onClear = { folderFilter = DrawerFolderFilter.All },
                            onRename = activeFolder?.let { folder -> { onFolderRename(folder) } },
                            onDelete = activeFolder?.let { folder -> { onFolderDelete(folder) } },
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
                if (filtered.isEmpty()) {
                    val loadingConversations = !conversationsLoaded && conversations.isEmpty() && !hasActiveFilter && query.isEmpty()
                    if (loadingConversations) {
                        item(key = "conversation-loading") {
                            VaporLogoLoadingState(modifier = Modifier.padding(top = 40.dp), verticalPadding = 32.dp)
                        }
                    } else {
                    val noConversationsAtAll = conversations.isEmpty() && !hasActiveFilter && query.isEmpty()
                    // 有会话、但没有当前顶栏分页（任务 / 聊天）的：给出该模式专属的空状态，不提示「清除筛选」。
                    val modeHasNoConversations = conversations.isNotEmpty() && !hasActiveFilter && query.isEmpty()
                    item(key = "empty") {
                        VaporEmptyState(
                            title = when {
                                noConversationsAtAll -> "还没有对话"
                                modeHasNoConversations -> if (modeFilter) "还没有聊天对话" else "还没有任务对话"
                                else -> "没有符合条件的对话"
                            },
                            subtitle = when {
                                noConversationsAtAll || modeHasNoConversations -> null
                                query.isNotEmpty() && hasActiveFilter -> "换个关键词，或调整筛选条件"
                                query.isNotEmpty() -> "换个关键词试试"
                                else -> "调整筛选条件，或清除筛选"
                            },
                            modifier = Modifier.padding(top = 40.dp),
                            action = if (!noConversationsAtAll && !modeHasNoConversations && (hasActiveFilter || query.isNotEmpty())) {
                                {
                                    VaporTextButton(
                                        text = "清除筛选",
                                        onClick = {
                                            onSearchChange("")
                                            onProjectFilterChange(null)
                                            folderFilter = DrawerFolderFilter.All
                                            tagFilter = null
                                            timeFilter = DrawerTimeFilter.All
                                            sortMode = DrawerSort.Recent
                                            onPersonaFilterChange(null)
                                        },
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                    }
                }
                // 统一时间线：不再把文件夹铺成一棵两层的树，文件夹归属以行内小标签呈现，
                // 选中某个文件夹后再切到单文件夹上下文（顶部展示文件夹名与重命名/删除入口）。
                groups.forEach { group ->
                    // 今天分组不画分组标题（「今天」文字与计数都不显示）：今天的会话直接置顶排列，省掉顶部一行视觉噪音。
                    if (group.key != "today") item(key = "group-${group.key}") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizonEdgeListItem(
                                    listState = listState,
                                    key = "group-${group.key}",
                                    strength = 0.55f,
                                )
                                .padding(top = 18.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VaporText(
                                text = group.label,
                                modifier = Modifier.weight(1f),
                                style = VaporType.Overline.copy(
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.4.sp,
                                ),
                                color = VaporColors.OnSurfaceVariant,
                            )
                            VaporText(
                                text = group.items.size.toString(),
                                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                                color = VaporColors.TextTertiary,
                                maxLines = 1,
                            )
                        }
                    }
                    itemsIndexed(group.items, key = { _, item -> "conv-${item.id}" }) { index, conversation ->
                        StaggeredListEntrance(
                            token = entranceToken,
                            settledKey = "conv-${conversation.id}",
                            index = index,
                            settled = entranceSettled,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                        // 顶部 / 底部地平线：整行作为卡片，只在滚进屏幕上下边缘的窄带时倾斜 / 收窄 / 渐淡，中间保持原样。
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .horizonEdgeListItem(listState, "conv-${conversation.id}"),
                        ) {
                        DrawerConversationItem(
                            conversation = conversation,
                            isFirstInGroup = index == 0,
                            isLastInGroup = index == group.items.lastIndex,
                            running = conversation.id in runningConversationIds,
                            runningIndex = runningOrder[conversation.id] ?: 0,
                            runningCount = runningOrder.size,
                            glintPlaying = glintPlaying,
                            checked = conversation.id in selectedIds,
                            current = conversation.id == currentConversationId,
                            selectionMode = selectionMode,
                            selectedIds = selectedIds,
                            onSelectedIdsChange = onSelectedIdsChange,
                            rangeMode = rangeMode,
                            rangeAnchor = rangeMode && rangeStartId == conversation.id,
                            onRangeTap = { target -> handleRangeTap(target.id) },
                            onConversationSelected = onConversationSelected,
                            onConversationPrefetch = onConversationPrefetch,
                            onConversationTogglePin = onConversationTogglePin,
                            onConversationRename = onConversationRename,
                            onConversationMoveToFolder = onConversationMoveToFolder,
                            onConversationMoveToProject = onConversationMoveToProject,
                            onConversationExport = onConversationExport,
                            onConversationLogExport = onConversationLogExport,
                            onConversationShare = onConversationShare,
                            onConversationEditTags = onConversationEditTags,
                            onConversationExtractExperience = onConversationExtractExperience,
                            onConversationSummarizeTitle = onConversationSummarizeTitle,
                            onConversationReuseConfig = onConversationReuseConfig,
                            onConversationArchive = onConversationArchive,
                            onConversationDelete = onConversationDelete,
                        )
                        }
                        }
                    }
                }
            }
            }
            }
        }

        // 顶部渐隐遮罩交给根容器最上层的常驻顶栏统一绘制（主界面与对话页共用同一条 0.90→0.12 + 12dp 渐隐，浅色更实；
        // 浅色主界面栏底收在 0.12，与深色同样柔和淡出，薄薄一段落到 2dp 下的搜索条上几乎不可见），
        // 这里不再单独叠 VaporTopScrim，否则顶栏会被两层遮罩叠成近乎实黑、模糊被盖住。

        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .then(if (sidebar) Modifier else Modifier.windowInsetsPadding(WindowInsets.statusBars)),
        ) {
            // 主界面不再自带顶栏：与对话页共用 ChatScreen 根容器最上层那条常驻顶栏（Vapor logo / 标题+模型副标题 / 右侧图标），
            // 这里只留同高的空占位，保证搜索条与列表的排布高度不变。（侧栏形态没有那条顶栏，由 HomeSidebar 头部替代，不留占位。）
            // 项目入口不再单独占一行：筛选 / 项目切换 / 新建与管理统一收进搜索条左侧的「菜单与筛选」面板。
            if (!sidebar) Spacer(modifier = Modifier.height(VaporSize.BarHeight))
            // Search bar matches the chat composer: glass surface, 1dp hairline, VaporUI 12dp corners; filter trigger sits on the left.
            HomeSearchRow(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = "搜索对话",
                filterActiveCount = activeFilterCount,
                onOpenFilter = { filterSheetVisible = true },
            )
            if (showSecondaryPills) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 20.dp, end = 20.dp)
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (activeProject != null) {
                        ActiveFilterPill(
                            icon = Icons.Outlined.FolderOpen,
                            label = "${activeProject.icon} ${activeProject.name}",
                            onRemove = { onProjectFilterChange(null) },
                        )
                    } else if (projectFilter == "") {
                        ActiveFilterPill(
                            icon = Icons.Outlined.FolderOpen,
                            label = "未分类",
                            onRemove = { onProjectFilterChange(null) },
                        )
                    }
                    if (activeTag != null) {
                        ActiveFilterPill(
                            icon = VaporIcons.Tag,
                            label = "#$activeTag",
                            onRemove = { tagFilter = null },
                        )
                    }
                    if (timeFilter != DrawerTimeFilter.All) {
                        ActiveFilterPill(
                            icon = Icons.Outlined.Schedule,
                            label = timeFilter.label,
                            onRemove = { timeFilter = DrawerTimeFilter.All },
                        )
                    }
                    if (sortMode != DrawerSort.Recent) {
                        ActiveFilterPill(
                            icon = Icons.Outlined.Sort,
                            label = "按${sortMode.label}",
                            onRemove = { sortMode = DrawerSort.Recent },
                        )
                    }
                }
            }
        }

        // 底部渐隐遮罩：与对话页底部遮罩镜像，输入区换成主界面的浮动底栏。
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(if (VaporEffects.blurEnabled) navBottomDp + dockReserve else navBottomDp + 76.dp)
                .background(
                    if (VaporEffects.blurEnabled) {
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to VaporColors.SurfaceOpaque.copy(alpha = 0.90f),
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.15f to VaporColors.SurfaceOpaque.copy(alpha = 0.30f),
                            0.4f to VaporColors.SurfaceOpaque.copy(alpha = 0.68f),
                            0.7f to VaporColors.SurfaceOpaque.copy(alpha = 0.94f),
                            1f to VaporColors.SurfaceOpaque,
                        )
                    },
                ),
        )

        // 底部两角悬浮按钮（会话分页）：放在分页内，左右切页时随页移动，与「库 / 自动化」分页里的按钮一致；搜索态不显示。
        if (query.isEmpty()) {
            // 用 derivedStateOf 只在「滚离顶部 / 回到顶部」翻转时触发重组，避免滚动过程中逐帧重组整个会话页。
            val showToTop by remember(listState) {
                derivedStateOf {
                    listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8
                }
            }
            val rangeStartTitle = rangeStartId?.let { id -> filtered.firstOrNull { it.id == id }?.title }.orEmpty()
            VaporCornerActions(
                toTopVisible = showToTop,
                onToTop = { homeScope.launch { listState.animateScrollToItem(0) } },
                bottomInset = navBottomDp + if (selectionMode && sidebar) 66.dp else 74.dp,
                // 「从这里选择到…」只在多选里出现，它只是连选开关：点一下打开，再点一下关闭；起点和终点由用户自己在列表里点。
                rangeSelect = when {
                    !selectionMode -> null
                    rangeMode -> VaporRangeSelectState(
                        active = true,
                        onClick = { toggleRangeMode() },
                        hint = if (rangeStartTitle.isEmpty()) {
                            "点一行作为起点，再点一行作为终点"
                        } else {
                            "起点：「${rangeStartTitle.take(18)}」· 再点一行作为终点"
                        },
                    )
                    displayOrder.size > 1 -> VaporRangeSelectState(
                        active = false,
                        onClick = { toggleRangeMode() },
                    )
                    else -> null
                },
            )
        }
                }
                1 -> Box(modifier = Modifier.fillMaxSize()) {
                    val vm = viewModel
                    if (vm != null) {
                        CompositionLocalProvider(LocalHomeTabActive provides (homePagerState.currentPage == 1)) {
                            MemoryKnowledgeScreen(
                                viewModel = vm,
                                onBack = { homeScope.launch { homePagerState.animateScrollToPage(0) } },
                                embedded = true,
                                trashController = memoryTrashController,
                            )
                        }
                    }
                }
                2 -> Box(modifier = Modifier.fillMaxSize()) {
                    val vm = viewModel
                    if (vm != null) {
                        CompositionLocalProvider(LocalHomeTabActive provides (homePagerState.currentPage == 2)) {
                            AutomationScreen(
                                viewModel = vm,
                                onBack = { homeScope.launch { homePagerState.animateScrollToPage(0) } },
                                embedded = true,
                                onOpenPlannedConversation = { convId ->
                                    val target = conversations.firstOrNull { it.id == convId }
                                    if (target != null) onConversationSelected(target, null)
                                },
                            )
                        }
                    }
                }
            }
        }

        if (selectionMode) {
            SelectionActionBar(
                count = selectedConversations.size,
                onCancel = exitSelection,
                onTag = { if (selectedConversations.isNotEmpty()) onBatchTag(selectedConversations) },
                onShare = {
                    if (selectedConversations.isNotEmpty()) {
                        onConversationsShare(selectedConversations)
                        exitSelection()
                    }
                },
                onArchive = {
                    if (selectedConversations.isNotEmpty()) {
                        onConversationsArchive(selectedConversations)
                        exitSelection()
                    }
                },
                onDelete = { if (selectedConversations.isNotEmpty()) onBatchDelete(selectedConversations) },
                compact = sidebar,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        } else {
            HomeDock(
                selectedTab = dockSelectedTab ?: homePagerState.currentPage,
                onSelectTab = { index ->
                    // 侧栏形态：dock 是全应用导航（对话 0 / 库 1 / 自动化 2），点按交给外层路由切右栏；
                    // 单栏：翻主界面内部的三页 Pager。
                    if (onDockSelect != null) {
                        onDockSelect(index)
                    } else {
                        homeScope.launch { homePagerState.animateScrollToPage(index) }
                    }
                },
                onNewConversation = onNewConversation,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        // 筛选面板：由搜索条左侧的「菜单与筛选」按钮打开（项目 / 人格 / 文件夹 / 标签 / 时间 / 排序）。
        if (filterSheetVisible) {
            VaporSheet(onDismissRequest = { filterSheetVisible = false }) {
                HomeFilterSheetContent(
                    folders = folders,
                    folderFilter = activeFolderFilter,
                    totalCount = searchMatched.size,
                    matchCount = filtered.size,
                    rootCount = rootCount,
                    countInFolder = countsInFolder,
                    projects = projects,
                    projectFilter = projectFilter,
                    projectCounts = projectCounts,
                    onProjectFilterChange = onProjectFilterChange,
                    tags = allTags,
                    tagFilter = activeTag,
                    timeFilter = timeFilter,
                    sortMode = sortMode,
                    personaFilter = personaFilter,
                    personas = personas,
                    personaCounts = personaConversationCounts,
                    onFolderFilterChange = { folderFilter = it },
                    onTagFilterChange = { tagFilter = it },
                    onTimeFilterChange = { timeFilter = it },
                    onSortChange = { sortMode = it },
                    onPersonaFilterChange = onPersonaFilterChange,
                    onReset = {
                        onProjectFilterChange(null)
                        folderFilter = DrawerFolderFilter.All
                        tagFilter = null
                        timeFilter = DrawerTimeFilter.All
                        sortMode = DrawerSort.Recent
                        onPersonaFilterChange(null)
                    },
                    onCreateProject = {
                        filterSheetVisible = false
                        onCreateProject()
                    },
                    onOpenProjectManager = {
                        filterSheetVisible = false
                        onOpenProjectManager()
                    },
                    onCreateFolder = onFolderCreate,
                    onRenameFolder = onFolderRename,
                    onDeleteFolder = onFolderDelete,
                    onDismiss = { filterSheetVisible = false },
                )
            }
        }    }
}

/**
 * 把主界面会话列表当前的滚动位置（首项下标 + 像素偏移）防抖写进 SharedPreferences，
 * 离开组合时再补存一次，避免快速点进会话丢掉最后位置。
 * 「任务 / 聊天」两个分页各传各的 [state] 与键，互不覆盖。
 */
@Composable
private fun PersistentHomeScroll(
    state: LazyListState,
    prefs: android.content.SharedPreferences,
    indexKey: String,
    offsetKey: String,
) {
    LaunchedEffect(state) {
        snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
            .collectLatest { (index, offset) ->
                delay(120)
                prefs.edit().putInt(indexKey, index).putInt(offsetKey, offset).apply()
            }
    }
    DisposableEffect(state) {
        onDispose {
            // apply() 立刻更新内存缓存、异步落盘：这里正处在离开主界面的转场末尾（整层移出组合），
            // 同步 commit() 的主线程磁盘写入会卡掉一帧。
            prefs.edit()
                .putInt(indexKey, state.firstVisibleItemIndex)
                .putInt(offsetKey, state.firstVisibleItemScrollOffset)
                .apply()
        }
    }
}

/**
 * 顶部 / 底部地平线效果：列表中间绝大部分区域完全保持原样（scale=1、无倾斜），
 * 只有项的中心滚进屏幕顶部或底部的窄带时，才随深入程度逐渐向后倾斜、收窄并变淡，
 * 像从远方地平线滚入、又滚向远方消失。
 *
 * 变换在 graphicsLayer 的 lambda 里计算并读取 [LazyListState.layoutInfo]：滚动时只重算图层变换并重绘，
 * 不触发重组；点击判定跟随图层变换，边缘处的点击区域与看到的卡片一致。
 */
/**
 * 主界面会话列表入场：每次加载或条件变化时，每个条目在首次进入屏幕时缓缓上滑并渐显，
 * 第一屏按序号错峰；滚动时才进入屏幕的后续条目也照常播一次，播过记入 [settled] 不重复。
 * 曲线用缓入缓出的长滑行，避免「突突」弹跳。
 */
@Composable
private fun StaggeredListEntrance(
    token: Int,
    settledKey: String,
    index: Int,
    settled: MutableMap<String, Int>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val alreadySettled = settled[settledKey] == token
    val progress = remember(token, settledKey) { Animatable(if (alreadySettled) 1f else 0f) }
    LaunchedEffect(token, settledKey) {
        if (settled[settledKey] == token) return@LaunchedEffect
        if (progress.value < 1f) {
            // 错峰延迟封顶：滚动进入的条目在数据里的 index 可能很大，不能按 index 线性拉长。
            delay(index.coerceAtMost(9) * 18L)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = VaporMotion.DurationPageSlide, easing = VaporMotion.Standard),
            )
        }
        settled[settledKey] = token
    }
    Box(
        modifier = modifier.graphicsLayer {
            val p = progress.value.coerceIn(0f, 1f)
            translationY = (1f - p) * 14.dp.toPx()
            alpha = (p / 0.62f).coerceIn(0f, 1f)
        },
    ) {
        content()
    }
}

private fun Modifier.horizonEdgeListItem(
    listState: LazyListState,
    key: Any,
    /** 力度倍率（1 = 卡片；分组标题用 <1 的倍率减轻倾斜与缩放，保证小字可读）。 */
    strength: Float = 1f,
): Modifier = graphicsLayer {
    val info = listState.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return@graphicsLayer
    // LazyList 的 item.offset 以内容区顶部（已减掉 beforeContentPadding）为原点；
    // viewportEndOffset + beforeContentPadding 正好还原成整块列表容器高度（整屏高）。
    val screenHeight = (info.viewportEndOffset + info.beforeContentPadding).toFloat()
    if (screenHeight <= 0f) return@graphicsLayer
    val itemCenterY = item.offset + item.size * 0.5f + info.beforeContentPadding
    // 只在整块屏幕最顶端 / 最底端各 2% 高度的极窄带里生效，其余 96% 区域完全平坦。
    val topBand = screenHeight * 0.02f
    val bottomBandStart = screenHeight * 0.98f
    val u: Float
    val direction: Float
    when {
        itemCenterY < topBand -> {
            u = (1f - itemCenterY / topBand).coerceIn(0f, 1f)
            direction = 1f // 顶部：上边缘向后翻
        }
        itemCenterY > bottomBandStart -> {
            u = ((itemCenterY - bottomBandStart) / (screenHeight - bottomBandStart)).coerceIn(0f, 1f)
            direction = -1f // 底部：下边缘向后翻
        }
        else -> {
            u = 0f
            direction = 1f
        }
    }
    if (u <= 0f) {
        // 平坦区：显式复位，滚出边缘带后立即恢复正常卡片。
        scaleX = 1f
        scaleY = 1f
        rotationX = 0f
        alpha = 1f
        return@graphicsLayer
    }
    // 极窄带内也保持克制：最边缘约 30° 后翻、横向 72%、淡到 65%。
    val k = u.pow(1.7f) * strength
    scaleX = 1f - 0.28f * k
    scaleY = 1f
    rotationX = direction * 30f * k
    cameraDistance = 14f * density
    alpha = 1f - 0.35f * k
}

@Composable
private fun DrawerConversationItem(
    conversation: Conversation,
    /** 是否为所属时间分组的首项 / 末项：整组拼成一块连续玻璃面板，只在首尾描上下外框。 */
    isFirstInGroup: Boolean,
    isLastInGroup: Boolean,
    /** 该会话的 AI 是否正在执行（含切走后继续在后台跑的）：整行叠一道流光 + 状态行显示正在执行。 */
    running: Boolean,
    /** 运行中会话在列表里的顺序 / 总数：多条同时在跑时流光错开相位，一条一条接力扫过。 */
    runningIndex: Int,
    runningCount: Int,
    glintPlaying: Boolean,
    checked: Boolean,
    /** 是否为当前对话页正在看的会话（双栏左侧会话栏里高亮这一行）。 */
    current: Boolean = false,
    selectionMode: Boolean,
    selectedIds: Set<String>,
    onSelectedIdsChange: (Set<String>) -> Unit,
    /** 连选已打开：点这一行不是切换勾选，而是交给连选状态机（先点起点、再点终点）。 */
    rangeMode: Boolean = false,
    /** 连选起点：要点作起点的那一行，标题旁标「起点」并高亮。 */
    rangeAnchor: Boolean = false,
    onRangeTap: (Conversation) -> Unit = {},
    onConversationSelected: (Conversation, Rect?) -> Unit,
    onConversationPrefetch: (Conversation) -> Unit = {},
    onConversationTogglePin: (Conversation) -> Unit,
    onConversationRename: (Conversation) -> Unit,
    onConversationMoveToFolder: (Conversation) -> Unit,
    onConversationMoveToProject: (Conversation) -> Unit = {},
    onConversationExport: (Conversation) -> Unit,
    onConversationLogExport: (Conversation) -> Unit = {},
    onConversationShare: (Conversation) -> Unit = {},
    onConversationEditTags: (Conversation) -> Unit,
    onConversationExtractExperience: (Conversation) -> Unit,
    onConversationSummarizeTitle: (Conversation) -> Unit = {},
    onConversationReuseConfig: (Conversation) -> Unit = {},
    onConversationArchive: (Conversation) -> Unit,
    onConversationDelete: (Conversation) -> Unit,
) {
    DrawerConversationRow(
        conversation = conversation,
        isFirstInGroup = isFirstInGroup,
        isLastInGroup = isLastInGroup,
        running = running,
        runningIndex = runningIndex,
        runningCount = runningCount,
        glintPlaying = glintPlaying,
        checked = checked,
        current = current,
        selectionMode = selectionMode,
        rangeAnchor = rangeAnchor,
        onClick = { titleBounds ->
            if (selectionMode) {
                if (rangeMode) {
                    onRangeTap(conversation)
                } else {
                    onSelectedIdsChange(
                        if (conversation.id in selectedIds) selectedIds - conversation.id else selectedIds + conversation.id,
                    )
                }
            } else {
                onConversationSelected(conversation, titleBounds)
            }
        },
        onPrefetch = { onConversationPrefetch(conversation) },
        onTogglePin = { onConversationTogglePin(conversation) },
        onRename = { onConversationRename(conversation) },
        onReuseConfig = { onConversationReuseConfig(conversation) },
        onSummarizeTitle = { onConversationSummarizeTitle(conversation) },
        onShare = { onConversationShare(conversation) },
        onMoveToFolder = { onConversationMoveToFolder(conversation) },
        onMoveToProject = { onConversationMoveToProject(conversation) },
        onExport = { onConversationExport(conversation) },
        onExportLog = { onConversationLogExport(conversation) },
        onEditTags = { onConversationEditTags(conversation) },
        onExtractExperience = { onConversationExtractExperience(conversation) },
        onArchive = { onConversationArchive(conversation) },
        onDelete = { onConversationDelete(conversation) },
    )
}

/** 连选起点徽标：多选连选中贴在起点那一行标题旁的小号主色徽标。 */
@Composable
private fun RangeAnchorBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(VaporCorners.Soft)
            .background(VaporColors.Primary)
            .padding(horizontal = 5.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = "起点",
            style = VaporType.Caption.copy(fontSize = 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold),
            color = VaporColors.OnPrimary,
            maxLines = 1,
        )
    }
}

/** 生效中的筛选条件胶囊：强调色浅底圆角胶囊，点击整颗胶囊即移除该条件。 */
@Composable
private fun ActiveFilterPill(
    icon: ImageVector,
    label: String,
    onRemove: () -> Unit,
) {
    val interactionSource = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    Row(
        modifier = Modifier
            .height(26.dp)
            .clip(shape)
            .background(VaporColors.PrimaryTint)
            .border(1.dp, VaporColors.Primary.copy(alpha = 0.26f), shape)
            .then(Modifier.vaporPressOverlay(interactionSource))
            .vaporClickable(interactionSource, onClick = onRemove)
            .padding(start = 10.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(12.dp),
            tint = VaporColors.Primary.copy(alpha = 0.85f),
        )
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium),
            color = VaporColors.Primary,
            maxLines = 1,
        )
        VaporIcon(
            imageVector = VaporIcons.Close,
            contentDescription = VaporI18n.localize("移除筛选"),
            modifier = Modifier.size(11.dp),
            tint = VaporColors.Primary.copy(alpha = 0.7f),
        )
    }
}

/** 文件夹筛选生效时的顶部上下文行：玻璃卡片 + 文件夹名 + 数量 + 清除筛选 + 重命名/删除入口。 */
@Composable
private fun FolderContextHeader(
    name: String,
    isRoot: Boolean,
    count: Int,
    onClear: () -> Unit,
    onRename: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val shape = VaporCorners.Soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .background(VaporColors.GlassSurfaceSoft)
            .border(1.dp, VaporColors.GlassBorder, shape)
            .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaporIcon(
            imageVector = if (isRoot) Icons.Outlined.FolderOpen else Icons.Outlined.Folder,
            contentDescription = null,
            modifier = Modifier.size(17.dp),
            tint = VaporColors.Primary,
        )
        VaporText(
            text = name,
            modifier = Modifier.weight(1f),
            style = VaporType.BodySmall.copy(
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = VaporColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        VaporText(
            text = "$count 个对话",
            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
            color = VaporColors.TextTertiary,
            maxLines = 1,
        )
        VaporIconButton(
            icon = VaporIcons.Close,
            contentDescription = VaporI18n.localize("清除文件夹筛选"),
            onClick = onClear,
            buttonSize = 30.dp,
            iconSize = 15.dp,
            tint = VaporColors.OnSurfaceVariant,
        )
        if (onRename != null && onDelete != null) {
            Box {
                VaporIconButton(
                    icon = VaporSolidIcons.More,
                    contentDescription = VaporI18n.localize("文件夹更多"),
                    onClick = { menuOpen = true },
                    buttonSize = 40.dp,
                    iconSize = 20.dp,
                    tint = VaporColors.OnSurfaceVariant,
                )
                VaporDropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    VaporMenuItem(
                        text = "重命名文件夹",
                        icon = Icons.Outlined.Edit,
                        onClick = { menuOpen = false; onRename() },
                    )
                    VaporMenuItem(
                        text = "删除文件夹",
                        icon = Icons.Outlined.Delete,
                        onClick = { menuOpen = false; onDelete() },
                        isDanger = true,
                    )
                }
            }
        }
    }
}


@Composable
private fun SelectionActionBar(
    count: Int,
    onCancel: () -> Unit,
    onTag: () -> Unit,
    onShare: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    /** 双栏左侧会话栏（最窄 280dp）：收窄外边距与按钮内边距，保证「已选 N 项」+ 5 个动作排得下。 */
    compact: Boolean = false,
) {
    val shape = VaporCorners.Bottom
    val hasSelection = count > 0
    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(
                start = if (compact) 8.dp else 20.dp,
                end = if (compact) 8.dp else 20.dp,
                bottom = if (compact) 8.dp else 14.dp,
            )
            .height(if (compact) 48.dp else 56.dp)
            .clip(shape)
            .background(VaporColors.ComposerSurface.copy(alpha = 0.94f))
            .border(1.dp, VaporColors.ComposerBorder, shape)
            .padding(start = if (compact) 10.dp else 16.dp, end = if (compact) 2.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 1.dp),
    ) {
        VaporText(
            text = "已选 $count 项",
            modifier = Modifier.weight(1f),
            style = VaporType.BodySmall.copy(
                fontSize = if (compact) 13.sp else 14.sp,
                lineHeight = if (compact) 18.sp else 19.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
        SelectionBarAction(
            text = "取消",
            onClick = onCancel,
            compact = compact,
        )
        SelectionBarAction(
            text = "标签",
            onClick = onTag,
            enabled = hasSelection,
            compact = compact,
        )
        SelectionBarAction(
            text = "分享",
            onClick = onShare,
            enabled = hasSelection,
            compact = compact,
        )
        SelectionBarAction(
            text = "归档",
            onClick = onArchive,
            enabled = hasSelection,
            compact = compact,
        )
        SelectionBarAction(
            text = "删除",
            onClick = onDelete,
            enabled = hasSelection,
            isDanger = true,
            compact = compact,
        )
    }
}

/** 多选底部操作条里的紧凑文字按钮：计数 + 5 个动作（取消 / 标签 / 分享 / 归档 / 删除）在窄屏也排得下。 */
@Composable
private fun SelectionBarAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    isDanger: Boolean = false,
    compact: Boolean = false,
) {
    val interactionSource = rememberVaporInteractionSource()
    val height = if (compact) 36.dp else VaporSize.TextButtonHeight
    Box(
        modifier = Modifier
            .height(height)
            .alpha(if (enabled) 1f else 0.42f)
            .then(Modifier.vaporPressOverlay(interactionSource, enabled))
            .vaporClickable(interactionSource, enabled, onClick)
            .padding(horizontal = if (compact) 4.dp else 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.TextButton.copy(
                fontSize = if (compact) 13.sp else 14.sp,
                lineHeight = if (compact) 18.sp else 20.sp,
            ),
            color = if (isDanger) VaporColors.Error else VaporColors.Primary,
            maxLines = 1,
        )
    }
}

/** 把已渲染好的导出文本 / 会话日志写入剪贴板，并按结果给出轻提示。 */
private fun copyExportToClipboard(
    context: Context,
    text: String?,
    copiedMessage: String,
    tooLongMessage: String,
) {
    when {
        text.isNullOrBlank() -> Toast.makeText(context, VaporI18n.localize("没有可复制的文本"), Toast.LENGTH_SHORT).show()
        context.copyToClipboard(text) -> Toast.makeText(context, VaporI18n.localize(copiedMessage), Toast.LENGTH_SHORT).show()
        else -> Toast.makeText(context, VaporI18n.localize(tooLongMessage), Toast.LENGTH_LONG).show()
    }
}

/** 导出对话弹层：纯文本 / Markdown / JSON / 会话日志 保存到 下载/Vapor 并分享，也可把文本、Markdown 或日志复制到剪贴板。 */
@Composable
private fun ExportConversationSheet(
    target: Conversation,
    onSelect: (ConversationExportFormat, ExportRedactionLevel) -> Unit,
    onSelectLog: (ExportRedactionLevel) -> Unit,
    onCopyAll: (ExportRedactionLevel) -> Unit,
    onCopyMarkdown: (ExportRedactionLevel) -> Unit,
    onCopyLog: (ExportRedactionLevel) -> Unit,
    onDismiss: () -> Unit,
) {
    var level by remember { mutableStateOf(ExportRedactionLevel.Secrets) }
    val levels = listOf(ExportRedactionLevel.Secrets, ExportRedactionLevel.SecretsAndPii)
    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(title = "导出对话", subtitle = "「${target.title}」")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            VaporSegmentedTabs(
                tabs = levels.map { it.label },
                selectedIndex = levels.indexOf(level).coerceAtLeast(0),
                onSelect = { index -> levels.getOrNull(index)?.let { level = it } },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                small = true,
            )
            VaporText(
                text = "${level.description}；导出副本使用不可逆的 *** 遮蔽。",
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 6.dp),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
            ExportFormatRow(
                format = ConversationExportFormat.Text,
                icon = Icons.Outlined.Article,
                onClick = { onSelect(ConversationExportFormat.Text, level) },
            )
            ExportFormatRow(
                format = ConversationExportFormat.Markdown,
                icon = Icons.Outlined.Description,
                onClick = { onSelect(ConversationExportFormat.Markdown, level) },
            )
            ExportFormatRow(
                format = ConversationExportFormat.Json,
                icon = Icons.Outlined.DataObject,
                onClick = { onSelect(ConversationExportFormat.Json, level) },
            )
            ExportActionRow(
                label = "会话日志",
                description = "含耗时、Token、工具调用与错误详情，用于排查问题",
                icon = Icons.Outlined.BugReport,
                onClick = { onSelectLog(level) },
            )
            VaporText(
                text = "保存到 下载/Vapor/ 并打开分享面板",
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp)
                    .height(1.dp)
                    .background(VaporColors.Hairline),
            )
            ExportActionRow(
                label = "复制全部文本",
                description = "按当前档位脱敏后写入剪贴板",
                icon = Icons.Outlined.ContentCopy,
                onClick = { onCopyAll(level) },
            )
            ExportActionRow(
                label = "复制 Markdown",
                description = "按 Markdown 语法复制全部内容",
                icon = Icons.Outlined.ContentCopy,
                onClick = { onCopyMarkdown(level) },
            )
            ExportActionRow(
                label = "复制日志",
                description = "含诊断信息，按当前档位脱敏后写入剪贴板",
                icon = Icons.Outlined.ContentCopy,
                onClick = { onCopyLog(level) },
            )
        }
    }
}

@Composable
private fun ExportFormatRow(
    format: ConversationExportFormat,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    ExportActionRow(
        label = format.label,
        description = format.description,
        icon = icon,
        onClick = onClick,
    )
}

@Composable
private fun ExportActionRow(
    label: String,
    description: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    val interactionSource = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(Modifier.vaporPressOverlay(interactionSource, color = VaporColors.StateOverlayHover))
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = VaporColors.Primary,
        )
        Column(modifier = Modifier.weight(1f)) {
            VaporText(
                text = label,
                style = VaporType.BodySmall.copy(
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
            VaporText(
                text = description,
                modifier = Modifier.padding(top = 2.dp),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MoveToFolderSheet(
    target: Conversation,
    folders: List<ConversationFolder>,
    onSelect: (String?) -> Unit,
    onCreateFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(title = "移动到文件夹", subtitle = "「${target.title}」")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp),
        ) {
            FolderPickerRow(
                label = "未分类",
                selected = target.folderId == null,
                leadingIcon = Icons.Outlined.FolderOpen,
                onClick = { onSelect(null) },
            )
            folders.forEach { folder ->
                FolderPickerRow(
                    label = folder.name,
                    selected = target.folderId == folder.id,
                    leadingIcon = Icons.Outlined.Folder,
                    onClick = { onSelect(folder.id) },
                )
            }
            FolderPickerRow(
                label = "新建文件夹…",
                selected = false,
                leadingIcon = Icons.Outlined.Add,
                onClick = onCreateFolder,
            )
        }
    }
}

@Composable
private fun FolderPickerRow(
    label: String,
    selected: Boolean,
    leadingIcon: ImageVector,
    onClick: () -> Unit,
) {
    val interactionSource = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(Modifier.vaporPressOverlay(interactionSource, color = VaporColors.StateOverlayHover))
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        VaporIcon(
            imageVector = leadingIcon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = VaporColors.OnSurfaceVariant,
        )
        VaporText(
            text = label,
            modifier = Modifier.weight(1f),
            style = VaporType.BodySmall.copy(
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = VaporColors.OnSurface,
            maxLines = 2,
        )
        if (selected) {
            VaporIcon(
                imageVector = VaporIcons.Check,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = VaporColors.Primary,
            )
        }
    }
}

@Composable
private fun MoveToProjectSheet(
    target: Conversation,
    projects: List<VaporProject>,
    onSelect: (String?) -> Unit,
    onCreateProject: () -> Unit,
    onDismiss: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(title = "移动到项目", subtitle = "「${target.title}」")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp),
        ) {
            FolderPickerRow(
                label = "不归属项目",
                selected = target.projectId == null,
                leadingIcon = Icons.Outlined.FolderOpen,
                onClick = { onSelect(null) },
            )
            projects.forEach { project ->
                FolderPickerRow(
                    label = "${project.icon} ${project.name}",
                    selected = target.projectId == project.id,
                    leadingIcon = Icons.Outlined.Folder,
                    onClick = { onSelect(project.id) },
                )
            }
            FolderPickerRow(
                label = "新建项目…",
                selected = false,
                leadingIcon = Icons.Outlined.Add,
                onClick = onCreateProject,
            )
        }
    }
}

/** 与对话页输入卡同语言的玻璃搜索条：左侧内嵌侧边栏入口（导航快捷入口 + 筛选，带生效数量角标）+ 搜索输入与清除。 */
@Composable
private fun HomeSearchRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    filterActiveCount: Int,
    onOpenFilter: () -> Unit,
) {
    val shape = VaporCorners.Soft
    val filterInteraction = rememberVaporInteractionSource()
    val active = filterActiveCount > 0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = VaporSize.ChatBarPadding, end = VaporSize.ChatBarPadding, top = 2.dp, bottom = 10.dp)
            .height(48.dp)
            .clip(shape)
            .background(VaporColors.ComposerSurface.copy(alpha = 0.92f))
            .border(1.dp, VaporColors.ComposerBorder, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 侧边栏入口放在搜索条最左侧（导航快捷入口 + 会话筛选），和搜索区用一条细竖线隔开；右侧只留清除按钮，输入区更宽。
        Box(
            modifier = Modifier
                .size(48.dp)
                .then(Modifier.vaporPressOverlay(filterInteraction, color = VaporColors.StateOverlayHover))
                .vaporClickable(filterInteraction, onClick = onOpenFilter),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Menu,
                contentDescription = VaporI18n.localize(if (active) "菜单与筛选（已启用 $filterActiveCount 项）" else "菜单与筛选"),
                modifier = Modifier.size(20.dp),
                tint = if (active) VaporColors.Primary else VaporColors.OnSurfaceVariant,
            )
            if (active) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 6.dp)
                        .size(15.dp)
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.Primary),
                    contentAlignment = Alignment.Center,
                ) {
                    VaporText(
                        text = filterActiveCount.toString(),
                        style = VaporType.Caption.copy(
                            fontSize = 9.sp,
                            lineHeight = 11.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = VaporColors.OnPrimary,
                        maxLines = 1,
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(18.dp)
                .background(VaporColors.ComposerBorder),
        )
        VaporIcon(
            imageVector = VaporIcons.Search,
            contentDescription = null,
            modifier = Modifier
                .padding(start = 12.dp)
                .size(19.dp),
            tint = VaporColors.OnSurfaceVariant,
        )
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
            textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp, color = VaporColors.OnSurface),
            cursorBrush = SolidColor(VaporColors.Primary),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        VaporText(
                            text = placeholder,
                            style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp),
                            color = VaporColors.Placeholder,
                            maxLines = 1,
                        )
                    }
                    innerTextField()
                }
            },
        )
        if (value.isNotEmpty()) {
            VaporIconButton(
                icon = VaporIcons.Close,
                contentDescription = VaporI18n.localize("清除搜索"),
                onClick = { onValueChange("") },
                buttonSize = 34.dp,
                iconSize = 16.dp,
                tint = VaporColors.OnSurfaceVariant,
            )
        }
    }
}

/** 长标题跑马灯里相邻两遍标题之间的空隙。 */
private val TitleMarqueeGap = 36.dp

/** 跑马灯标题左右边缘的渐隐宽度（两侧对称：标题从左边淡入、向右边淡出，都被柔和裁在容器里）。 */
private val TitleMarqueeFadeWidth = 22.dp

/** 跑马灯缓动：标准 ease-in-out，起步和收尾速度都平滑降到 0。 */
private val TitleMarqueeEasing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

/** 每一遍滚动开始前的停顿（毫秒）：停 1 秒后缓入缓出滚一遍，滚完无缝接回停顿。 */
internal const val TitleMarqueeHoldMillis = 1000

/**
 * 长标题跑马灯的起跑时刻表：key → 首次开始滚动的时刻（与 [withFrameNanos] 同源的单调时钟纳秒）。
 * 放在组合外的文件级对象里：离开主界面（进设置 / 会话 / 别的页面，HomeScreen 整层被销毁）再回来时，
 * 仍按原来的起跑时刻算当前进度，动画从断点接着走，不会回到停顿起点重来。
 */
internal object TitleMarqueeClock {
    private const val MAX_ENTRIES = 512
    private val anchors = HashMap<String, Long>()

    /** 取出（首次则记录）[key] 的起跑时刻；记录后不再变动，直到被清掉。 */
    @Synchronized
    fun anchor(key: String, nowNanos: Long): Long =
        anchors.getOrPut(key) {
            if (anchors.size >= MAX_ENTRIES) anchors.clear()
            nowNanos
        }

    /** 只读已有起跑时刻（没有返回 null）：供组合阶段取初值，不在组合里写表。 */
    @Synchronized
    fun peek(key: String): Long? = anchors[key]

    @Synchronized
    fun forget(key: String) {
        anchors.remove(key)
    }
}

/**
 * 跑马灯按流逝时间算进度：一圈 = 先停 [holdMs]（进度 0），再用 [TitleMarqueeEasing] 缓入缓出从 0 滚到 1；
 * 滚完无缝回到 0 重新停住，周而复始。
 */
internal fun titleMarqueeProgress(elapsedNanos: Long, holdMs: Int, travelMs: Int): Float {
    val safeHold = holdMs.coerceAtLeast(0)
    val safeTravel = travelMs.coerceAtLeast(1)
    val cycleNanos = (safeHold + safeTravel).toLong() * 1_000_000L
    val tNanos = ((elapsedNanos % cycleNanos) + cycleNanos) % cycleNanos
    val holdNanos = safeHold.toLong() * 1_000_000L
    if (tNanos <= holdNanos) return 0f
    val u = ((tNanos - holdNanos).toFloat() / (safeTravel * 1_000_000f)).coerceIn(0f, 1f)
    return TitleMarqueeEasing.transform(u)
}

/**
 * 会话标题：单行显示完整标题，不出省略号；文字超出可用宽度（过长）时，
 * 变成公交车屏幕那种无限跑马灯——标题后隔一段空隙再接一遍同样的标题，整条内容一直朝同一方向平移；
 * 一遍走完时第二遍恰好顶到开头的位置，循环复位看不出接缝，周而复始。
 * 滚动时左侧渐隐带贴着列表项最左边缘（宽度 = [leadingInset]，文字从卡片边淡入），右侧在标题区右缘 22dp 淡出；
 * 停住（或本来就不超宽）时标题完整显示、不出省略号，也不被左侧渐隐盖住。
 * [scrollKey] 用来在组合外记住这条标题的起跑时刻：从其他页面回到主界面时按真实流逝时间接着走，不重置动画。
 */
@Composable
private fun ConversationTitle(
    text: String,
    live: Boolean,
    style: TextStyle,
    tint: Color,
    phaseOffsetMillis: Int,
    scrollKey: String,
    /**
     * 标题静止时起点距容器左边缘的缩进（即列表项左边距）。
     * 滚动时这段宽度就是贴着列表项最左边缘的渐隐带：文字从卡片最左沿透明淡入，到缩进右端恢复不透明；
     * 停住时标题正好从渐隐带右端起排，不会被左侧渐变盖住。
     */
    leadingInset: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    // 与 VaporText 同源做本地化并按当前界面语言设 locale：量出来的宽度才和实际绘制的文字一致，
    // 不会因为量窄了漏判成「不滚动」而被裁掉一截。
    val displayText = VaporI18n.localize(text)
    val localeTag = VaporI18n.localeTag
    val measureStyle = remember(style, localeTag) {
        style.copy(localeList = LocaleList(localeTag))
    }
    val textWidthPx = remember(displayText, measureStyle, measurer) {
        measurer.measure(
            text = displayText,
            style = measureStyle,
            softWrap = false,
            maxLines = 1,
        ).size.width
    }
    // 容器横向铺到列表项最左边缘（标题静止时从 leadingInset 处起排），可用宽度在组合期直接拿，
    // 不用等首帧 onSizeChanged 回传：从别的页面回来第一帧就能按断点进度直接画出来，不会先闪一下开头。
    BoxWithConstraints(modifier = modifier) {
        val viewportWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
        val insetPx = with(density) { leadingInset.toPx() }
        // 静态可完整展示的宽度 = 容器宽度减去左侧缩进（文字静止时从缩进右端开始）。
        val contentWidthPx = (viewportWidth - insetPx).coerceAtLeast(0f)
        val marquee = viewportWidth > 0 && textWidthPx > contentWidthPx
        // 滚动时才加两侧渐隐：左侧渐隐带贴着列表项最左边缘（宽度 = leadingInset，从透明淡入到不透明），
        // 静止的标题正好从渐隐带右端起排，不会被左侧渐变盖住；右侧在标题区右缘用 22dp 淡出。
        val edgeFadeModifier = if (marquee) {
            Modifier
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val w = size.width
                    if (w > 0f) {
                        val leftFade = leadingInset.toPx().coerceIn(0f, w)
                        val rightFade = TitleMarqueeFadeWidth.toPx().coerceIn(0f, (w - leftFade).coerceAtLeast(0f))
                        if (leftFade > 0f || rightFade > 0f) {
                            val leftStop = leftFade / w
                            val rightStop = 1f - rightFade / w
                            val stops = buildList {
                                if (leftFade > 0f) {
                                    add(0f to Color.Transparent)
                                    add(leftStop to Color.Black)
                                } else {
                                    add(0f to Color.Black)
                                }
                                if (rightFade > 0f) {
                                    add(rightStop to Color.Black)
                                    add(1f to Color.Transparent)
                                } else {
                                    add(1f to Color.Black)
                                }
                            }.toTypedArray()
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colorStops = stops,
                                    startX = 0f,
                                    endX = w,
                                ),
                                topLeft = Offset.Zero,
                                size = Size(w, size.height),
                                blendMode = BlendMode.DstIn,
                            )
                        }
                    }
                }
        } else {
            Modifier
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clipToBounds()
                .then(edgeFadeModifier),
        ) {
            if (marquee) {
                val gapPx = with(density) { TitleMarqueeGap.toPx() }
                val cyclePx = textWidthPx + gapPx
                // 按约 55dp/s 的阅读速度算一遍（标题 + 空隙）的移动时长，标题再长也不会忽快忽慢。
                val travelMs = (cyclePx / density.density / 55f * 1000f).toInt().coerceIn(2600, 9000)
                val holdMs = TitleMarqueeHoldMillis
                // 以「会话 id + 文案 + 文本宽度 + 视口宽度」为 key 记住起跑时刻：从其他页面回来接着原进度走；
                // 换标题 / 换宽度才另起一轮。
                val clockKey = "$scrollKey|${displayText.hashCode()}|$textWidthPx|$viewportWidth"
                // 初值直接从已记录的起跑时刻算：回来后的第一帧就停在当前进度，不从开头重来。
                val progress = remember(clockKey, holdMs, travelMs) {
                    val existing = TitleMarqueeClock.peek(clockKey)
                    mutableFloatStateOf(
                        if (existing != null) {
                            titleMarqueeProgress(System.nanoTime() - existing, holdMs, travelMs)
                        } else {
                            0f
                        },
                    )
                }
                LaunchedEffect(clockKey, holdMs, travelMs) {
                    val anchor = TitleMarqueeClock.anchor(clockKey, System.nanoTime())
                    // 只在 graphicsLayer 块里读取 progress：每帧只更新图层平移（RenderNode 属性），
                    // 不触发重组、不重新测量、不重新栅格化文字，长标题滚动时保持满帧。
                    while (true) {
                        withFrameNanos { now ->
                            progress.floatValue = titleMarqueeProgress(now - anchor, holdMs, travelMs)
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    // 左内边距放进滚动层内部：静止时第一遍标题从 leadingInset 处起排（不被左侧渐隐带盖住），
                    // 平移后第二遍标题滚到同一位置接上，循环无缝。
                    modifier = Modifier
                        .graphicsLayer { translationX = -cyclePx * progress.floatValue }
                        .wrapContentWidth(Alignment.Start, unbounded = true)
                        .padding(start = leadingInset),
                ) {
                    ShimmerCaption(
                        text = text,
                        live = live,
                        style = style,
                        tint = tint,
                        phaseOffsetMillis = phaseOffsetMillis,
                        overflow = TextOverflow.Clip,
                        softWrap = false,
                    )
                    Spacer(modifier = Modifier.width(TitleMarqueeGap))
                    ShimmerCaption(
                        text = text,
                        live = live,
                        style = style,
                        tint = tint,
                        phaseOffsetMillis = phaseOffsetMillis,
                        overflow = TextOverflow.Clip,
                        softWrap = false,
                    )
                }
            } else {
                // 不滚动时也显示完整标题（Clip 不出省略号）；标题本来就没超出可用宽度，不会裁到字。
                ShimmerCaption(
                    text = text,
                    live = live,
                    style = style,
                    tint = tint,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = leadingInset),
                    phaseOffsetMillis = phaseOffsetMillis,
                    overflow = TextOverflow.Clip,
                    softWrap = false,
                )
            }
        }
    }
}

/** 正在执行状态前的小圆点：强调色缓慢呼吸（只读动画值到绘制层，不逐帧重组）。 */
@Composable
private fun RunningPulseDot(color: Color, modifier: Modifier = Modifier) {
    val clock = rememberInfiniteTransition(label = "home_running_dot")
    val pulse by clock.animateFloat(
        initialValue = 0.32f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 760, easing = VaporMotion.Standard),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "home_running_dot_alpha",
    )
    Box(
        modifier = modifier
            .size(6.dp)
            .graphicsLayer { alpha = pulse }
            .clip(CircleShape)
            .background(color),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerConversationRow(
    conversation: Conversation,
    isFirstInGroup: Boolean,
    isLastInGroup: Boolean,
    running: Boolean,
    runningIndex: Int,
    runningCount: Int,
    glintPlaying: Boolean,
    checked: Boolean,
    /** 是否为当前对话页正在看的会话：双栏左侧会话栏里用强调色浅底 + 强调色描边高亮这一行。 */
    current: Boolean = false,
    selectionMode: Boolean,
    /** 连选起点：多选连选中被选作起点的那一行，标题旁标「起点」。 */
    rangeAnchor: Boolean = false,
    onClick: (Rect?) -> Unit,
    onPrefetch: () -> Unit = {},
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onReuseConfig: () -> Unit,
    onSummarizeTitle: () -> Unit,
    onShare: () -> Unit,
    onMoveToFolder: () -> Unit,
    onMoveToProject: () -> Unit,
    onExport: () -> Unit,
    onExportLog: () -> Unit,
    onEditTags: () -> Unit,
    onExtractExperience: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var titleBounds by remember { mutableStateOf<Rect?>(null) }
    val interactionSource = rememberVaporInteractionSource()
    val pressed by interactionSource.collectIsPressedAsState()
    // 手指一按下（还没抬手触发点击）就先懒加载这条会话的消息正文：读库 / 解码和点击后的页面转场重叠，
    // 转场揭开时正文通常已经就位，不用先空一拍、再整块弹出来。多选模式下只是勾选，不预热。
    LaunchedEffect(pressed) {
        if (pressed && !selectionMode) onPrefetch()
    }
    // 每条会话是一张独立的 8dp 小圆角玻璃卡片，底色与描边和上方搜索框完全一致：
    // ComposerSurface 92% 玻璃底 + ComposerBorder 细描边；不随壁纸局部明暗或按压状态改变底色与描边。
    // 例外：当前对话（双栏左侧会话栏里）、多选勾选、连选起点用强调色高亮（勾选优先，其次连选起点）。
    val shape = VaporCorners.Soft
    val background = when {
        checked -> VaporColors.ComposerSurface.copy(alpha = 0.92f)
        rangeAnchor -> VaporColors.Primary.copy(alpha = 0.10f)
        current -> VaporColors.Primary.copy(alpha = 0.10f)
        else -> VaporColors.ComposerSurface.copy(alpha = 0.92f)
    }
    val borderColor = when {
        checked -> VaporColors.Primary.copy(alpha = 0.45f)
        rangeAnchor -> VaporColors.Primary.copy(alpha = 0.55f)
        current -> VaporColors.Primary.copy(alpha = 0.35f)
        else -> VaporColors.ComposerBorder
    }
    val timeLabel = remember(conversation.updatedAt) { drawerTimeLabel(conversation.updatedAt) }
    // 标题样式复用同一份实例，避免每次重组新建 TextStyle 让跑马灯重新测量；正在执行时由 ShimmerCaption 叠流光。
    val titleStyle = remember {
        VaporType.BodySmall.copy(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
    }
    // 该会话正在执行且主界面在屏内：整行卡片叠一道流光 + 标题下方显示「正在执行任务…」。
    val runningLive = running && glintPlaying
    // 多条会话同时在跑时流光错开相位：一条扫完再扫下一条，一条一条接力，而不是所有行一起闪。
    val sheenOffsetMs = if (runningLive && runningCount > 0) {
        SheenCycleMillis * runningIndex / runningCount
    } else {
        0
    }
    // 标题静止起点距卡片左沿的缩进：普通列表行把左边距挪进标题容器（标题容器从卡片最左沿铺起，
    // 左侧渐隐带贴着卡片边缘，静止标题从渐隐带右端起排不被覆盖）；多选时行保留 16dp 左边距，标题紧跟复选框。
    val titleLeadingInset = if (selectionMode) 0.dp else 16.dp
    val titleLeadingInsetPx = with(LocalDensity.current) { titleLeadingInset.toPx() }

    Box(modifier = Modifier.fillMaxWidth()) {
        // 卡片底板：流光、玻璃底、描边与按压反馈单独一层，正文内容压在它上面。
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(shape)
                .streamSheen(runningLive, phaseOffsetMillis = sheenOffsetMs)
                .background(background)
                .border(1.dp, borderColor, shape)
                .drawBehind {
                    // 按压只在原底色上叠一层很淡的按压反馈，不改卡片本身底色。
                    if (pressed && !checked) {
                        drawRect(color = VaporColors.StateOverlayPress)
                    }
                },
        )
        // 内容行：只负责布局与手势；标题左对齐，不放前置图标。
        // 行高保持不变：原来右侧的 40dp「更多」三点按钮 + 上下 5.5dp 内边距把每行撑到 51dp；
        // 按钮去掉改为长按菜单后，用同样的最小高度 51dp 撑满（有标签时 21 + 2 + 14 + 11 也正好 51dp），
        // 多选复选框只有 20dp，不会把行撑高；仅正在执行时临时多出的运行状态行会让它自然长高。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 51.dp)
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = { onClick(titleBounds) },
                    // 长按列表项呼出会话菜单（置顶 / 重命名 / 分享 / 归档 / 删除等）；多选模式下长按不弹菜单。
                    onLongClick = { if (!selectionMode) menuOpen = true },
                )
                // 普通行不留左内边距：让标题容器从卡片最左沿铺起（左边距见 titleLeadingInset）；多选行保留 16dp 放复选框。
                .padding(start = if (selectionMode) 16.dp else 0.dp, end = 16.dp, top = 5.5.dp, bottom = 5.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selectionMode) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(VaporCorners.Soft)
                        .background(if (checked) VaporColors.Primary else VaporColors.SurfaceContainerHighest)
                        .border(1.dp, if (checked) VaporColors.Primary else VaporColors.Outline, VaporCorners.Soft),
                    contentAlignment = Alignment.Center,
                ) {
                    if (checked) {
                        VaporIcon(
                            imageVector = VaporIcons.Check,
                            contentDescription = VaporI18n.localize("已选中"),
                            modifier = Modifier.size(14.dp),
                            tint = VaporColors.OnPrimary,
                        )
                    }
                }
            }
            // 左侧只放标题（左对齐）：预览、标签、文件夹归属等注释文本全部收起，降低列表的认知负担。
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // 唯一一行：只有标题（过长时缓入缓出跑马灯）与置顶圆点；时间挪到最右侧、整行垂直居中。
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // 标题边界随布局上报（常驻顶栏不再需要飞入起点，保留回报位）。
                    ConversationTitle(
                        text = conversation.title,
                        live = runningLive,
                        style = titleStyle,
                        tint = VaporColors.OnSurface,
                        phaseOffsetMillis = sheenOffsetMs,
                        // 跑马灯起跑时刻的稳定 key：同一会话在页面往返后仍能接上原来的进度。
                        scrollKey = conversation.id,
                        // 标题静止起点缩进（= 左侧贴边渐隐带宽度），滚动时文字从卡片最左沿淡入。
                        leadingInset = titleLeadingInset,
                        modifier = Modifier
                            .weight(1f)
                            .onGloballyPositioned {
                                // 容器左侧多包了 leadingInset 宽的渐隐带；上报时扣掉它，标题区域与改前一致。
                                val b = it.boundsInRoot()
                                titleBounds = Rect(b.left + titleLeadingInsetPx, b.top, b.right, b.bottom)
                            },
                    )
                    if (conversation.pinned) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(VaporCorners.Soft)
                                .background(VaporColors.Primary),
                        )
                    }
                    if (rangeAnchor) RangeAnchorBadge()
                }
                // 标签行：有标签才占一行，最多显示两个，其余折叠成 +N。
                if (conversation.tags.isNotEmpty()) {
                    Row(
                        modifier = Modifier.padding(start = titleLeadingInset),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        val shownTags = conversation.tags.take(2)
                        shownTags.forEach { tag ->
                            ConversationTagBadge(text = "#$tag")
                        }
                        if (conversation.tags.size > shownTags.size) {
                            ConversationTagBadge(text = "+${conversation.tags.size - shownTags.size}")
                        }
                    }
                }
                // 仅正在执行时临时多出一行运行状态（圆点呼吸 + 文字流光，与整行流光同相位）；空闲时不占第二行。
                if (running) {
                    Row(
                        modifier = Modifier.padding(start = titleLeadingInset),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        RunningPulseDot(color = VaporColors.Primary)
                        ShimmerCaption(
                            text = "正在执行任务…",
                            live = glintPlaying,
                            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
                            tint = VaporColors.Primary,
                            modifier = Modifier.weight(1f),
                            phaseOffsetMillis = sheenOffsetMs,
                            liveAlpha = 0.86f,
                        )
                    }
                }
            }
            // 时间放在最右侧、整行垂直居中，有标签的条目也不再挂在标题那一行上。
            if (timeLabel.isNotEmpty()) {
                VaporText(
                    text = timeLabel,
                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            }
        }
        // 长按整行呼出的会话菜单：锚定整张卡片（右边缘对齐卡片右沿、贴在卡片下方），
        // 下方空间不够时自动翻到卡片上方；不再需要右侧常驻的三点按钮。
        VaporDropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
        ) {
            VaporMenuItem(
                text = if (conversation.pinned) "取消置顶" else "置顶",
                icon = Icons.Outlined.PushPin,
                onClick = { menuOpen = false; onTogglePin() },
            )
            VaporMenuItem(
                text = "重命名",
                icon = Icons.Outlined.Edit,
                onClick = { menuOpen = false; onRename() },
            )
            VaporMenuItem(
                text = "复用聊天配置",
                icon = Icons.Outlined.ContentCopy,
                onClick = { menuOpen = false; onReuseConfig() },
            )
            VaporMenuItem(
                text = "归纳标题",
                icon = Icons.Outlined.AutoAwesome,
                onClick = { menuOpen = false; onSummarizeTitle() },
            )
            VaporMenuItem(
                text = "分享",
                icon = Icons.Outlined.Share,
                onClick = { menuOpen = false; onShare() },
            )
            VaporMenuItem(
                text = "移动到文件夹…",
                icon = Icons.Outlined.FolderOpen,
                onClick = { menuOpen = false; onMoveToFolder() },
            )
            VaporMenuItem(
                text = "移动到项目…",
                icon = Icons.Outlined.Folder,
                onClick = { menuOpen = false; onMoveToProject() },
            )
            VaporMenuItem(
                text = "编辑标签…",
                icon = VaporIcons.Tag,
                onClick = { menuOpen = false; onEditTags() },
            )
            VaporMenuItem(
                text = "导出对话",
                icon = Icons.Outlined.Download,
                onClick = { menuOpen = false; onExport() },
            )
            VaporMenuItem(
                text = "导出日志",
                icon = Icons.Outlined.BugReport,
                onClick = { menuOpen = false; onExportLog() },
            )
            VaporMenuItem(
                text = "提炼为经验卡",
                icon = Icons.Outlined.Bookmarks,
                onClick = { menuOpen = false; onExtractExperience() },
            )
            VaporMenuItem(
                text = "归档",
                icon = Icons.Outlined.Archive,
                onClick = { menuOpen = false; onArchive() },
                dividerBefore = true,
            )
            VaporMenuItem(
                text = "删除",
                icon = Icons.Outlined.Delete,
                onClick = { menuOpen = false; onDelete() },
                isDanger = true,
            )
        }
    }
}


private data class ConversationDrawerGroup(
    val key: String,
    val label: String,
    val items: List<Conversation>,
)

private const val DAY_MILLIS = 24L * 60 * 60 * 1000

/** 统一时间线分组：置顶 → 今天 → 昨天 → 近 7 天 → 近 30 天 → 更早，顺序固定。 */
private fun List<Conversation>.groupForDrawer(): List<ConversationDrawerGroup> {
    if (isEmpty()) return emptyList()
    val now = System.currentTimeMillis()
    val buckets = linkedMapOf<String, Pair<String, MutableList<Conversation>>>()
    for (conversation in this) {
        val (key, label) = conversation.drawerBucket(now)
        buckets.getOrPut(key) { label to mutableListOf() }.second += conversation
    }
    return buckets.map { (key, value) -> ConversationDrawerGroup(key = key, label = value.first, items = value.second) }
}

private fun Conversation.drawerBucket(now: Long): Pair<String, String> {
    if (pinned) return "pinned" to "置顶"
    val startToday = startOfDayMillis(now)
    return when {
        updatedAt >= startToday -> "today" to "今天"
        updatedAt >= startToday - DAY_MILLIS -> "yesterday" to "昨天"
        updatedAt >= startToday - 6L * DAY_MILLIS -> "last7" to "近 7 天"
        updatedAt >= startToday - 29L * DAY_MILLIS -> "last30" to "近 30 天"
        else -> "older" to "更早"
    }
}

private fun startOfDayMillis(timestampMillis: Long): Long {
    return Calendar.getInstance().apply {
        timeInMillis = timestampMillis
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}

private fun isSameDay(a: Long, b: Long): Boolean {
    val ca = Calendar.getInstance().apply { timeInMillis = a }
    val cb = Calendar.getInstance().apply { timeInMillis = b }
    return ca.get(Calendar.ERA) == cb.get(Calendar.ERA) &&
        ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) &&
        ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
}

private fun drawerTimeLabel(timestampMillis: Long): String {
    if (timestampMillis <= 0L) return ""
    val now = Calendar.getInstance()
    val target = Calendar.getInstance().apply { timeInMillis = timestampMillis }
    return when {
        isSameDay(timestampMillis, now.timeInMillis) ->
            "%02d:%02d".format(target.get(Calendar.HOUR_OF_DAY), target.get(Calendar.MINUTE))
        isSameDay(timestampMillis, now.timeInMillis - 24L * 60 * 60 * 1000) -> "昨天"
        now.get(Calendar.YEAR) == target.get(Calendar.YEAR) ->
            "${target.get(Calendar.MONTH) + 1}月${target.get(Calendar.DAY_OF_MONTH)}日"
        else -> "${target.get(Calendar.YEAR)}/${target.get(Calendar.MONTH) + 1}/${target.get(Calendar.DAY_OF_MONTH)}"
    }
}

/** 会话行里的小标签：主色浅底 + 细描边，最多显示两个，其余折叠成 +N。 */
@Composable
private fun ConversationTagBadge(text: String, modifier: Modifier = Modifier) {
    VaporText(
        text = text,
        modifier = modifier
            .widthIn(max = 72.dp)
            .clip(VaporCorners.Soft)
            .background(VaporColors.PrimaryTint)
            .border(1.dp, VaporColors.Primary.copy(alpha = 0.22f), VaporCorners.Soft)
            .padding(horizontal = 5.dp, vertical = 0.5.dp),
        style = VaporType.Caption.copy(fontSize = 10.5.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium),
        color = VaporColors.Primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 标签输入条：输入框 + 右侧文字按钮，回车或点按钮提交。 */
@Composable
private fun TagInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = VaporCorners.Soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(shape)
            .background(VaporColors.ComposerSurface.copy(alpha = 0.92f))
            .border(1.dp, VaporColors.ComposerBorder, shape)
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = { onValueChange(it.take(ConversationTags.MAX_NAME_LENGTH)) },
            modifier = Modifier.weight(1f),
            textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp, color = VaporColors.OnSurface),
            cursorBrush = SolidColor(VaporColors.Primary),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onAction() }),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        VaporText(
                            text = placeholder,
                            style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp),
                            color = VaporColors.Placeholder,
                            maxLines = 1,
                        )
                    }
                    innerTextField()
                }
            },
        )
        VaporTextButton(
            text = actionLabel,
            onClick = onAction,
            enabled = value.isNotBlank(),
        )
    }
}

/** 单个会话的标签编辑弹层：已有标签点选切换，新标签可在下方输入后加入。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagEditorSheet(
    target: Conversation,
    allTags: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember(target.id) { mutableStateOf(target.tags) }
    var input by remember(target.id) { mutableStateOf("") }
    val knownTags = remember(allTags, target.tags) { (target.tags + allTags).distinct() }

    fun addTypedTag() {
        val clean = ConversationTags.normalizeName(input) ?: return
        selected = ConversationTags.normalize(selected + clean)
        input = ""
    }

    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(title = "编辑标签", subtitle = "「${target.title}」")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (knownTags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    knownTags.forEach { tag ->
                        val on = tag in selected
                        VaporChip(
                            text = tag,
                            selected = on,
                            icon = if (on) VaporIcons.Check else null,
                            onClick = {
                                selected = if (on) {
                                    selected.filterNot { it == tag }
                                } else {
                                    ConversationTags.normalize(selected + tag)
                                }
                            },
                        )
                    }
                }
            } else {
                VaporText(
                    text = "还没有标签，在下面输入一个吧",
                    style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                    color = VaporColors.OnSurfaceVariant,
                )
            }
            TagInputRow(
                value = input,
                onValueChange = { input = it },
                placeholder = "输入标签名，例如 小帮手",
                actionLabel = "添加",
                onAction = { addTypedTag() },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(modifier = Modifier.weight(1f))
                VaporTextButton(
                    text = "取消",
                    onClick = onDismiss,
                )
                VaporTextButton(
                    text = "完成",
                    onClick = {
                        val finalTags = ConversationTags.normalize(
                            if (input.isNotBlank()) selected + input else selected,
                        )
                        onSave(finalTags)
                    },
                )
            }
        }
    }
}

/** 多选批量打标签弹层：点已有标签或输入新标签，直接给所有选中会话追加该标签。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddTagSheet(
    targets: List<Conversation>,
    allTags: List<String>,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val commonTags = remember(targets) {
        targets.map { it.tags.toSet() }.reduceOrNull { acc, set -> acc intersect set }.orEmpty()
    }
    val candidates = remember(allTags, commonTags) {
        (commonTags.sortedWith(String.CASE_INSENSITIVE_ORDER) + allTags).distinct()
    }

    fun apply(raw: String) {
        val clean = ConversationTags.normalizeName(raw) ?: return
        onApply(clean)
    }

    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(title = "添加标签", subtitle = "为选中的 ${targets.size} 个对话添加标签")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TagInputRow(
                value = input,
                onValueChange = { input = it },
                placeholder = "输入新标签名",
                actionLabel = "添加",
                onAction = { apply(input) },
            )
            if (candidates.isNotEmpty()) {
                VaporText(
                    text = "选择已有标签",
                    style = VaporType.Overline,
                    color = VaporColors.OnSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    candidates.forEach { tag ->
                        val already = tag in commonTags
                        VaporChip(
                            text = tag,
                            selected = already,
                            icon = if (already) VaporIcons.Check else null,
                            onClick = { apply(tag) },
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(modifier = Modifier.weight(1f))
                VaporTextButton(
                    text = "取消",
                    onClick = onDismiss,
                )
            }
        }
    }
}

/** 搜索分区的标题行：「标题 / 内容」+ 命中数量。 */
@Composable
private fun SearchSectionHeader(label: String, count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 2.dp, end = 2.dp, top = 2.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaporText(
            text = label,
            style = VaporType.Overline.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
            ),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
        VaporText(
            text = count.toString(),
            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
            color = VaporColors.TextTertiary,
            maxLines = 1,
        )
    }
}

/** 搜索分区为空 / 搜索中时的占位提示。 */
@Composable
private fun SearchSectionEmpty(text: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = VaporColors.TextTertiary,
            maxLines = 2,
        )
    }
}

/** 「内容」搜索结果卡片：会话标题 + 角色 + 时间 + 高亮关键词的正文片段；点击打开对应会话。 */
@Composable
private fun SearchContentHitCard(
    query: String,
    conversation: Conversation,
    hit: MessageContentHit,
    selectionMode: Boolean,
    selected: Boolean,
    onPrefetch: () -> Unit = {},
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = rememberVaporInteractionSource()
    // 与列表条目一致：按下（还没抬手）就预热该会话的消息正文。
    val pressed by interactionSource.collectIsPressedAsState()
    LaunchedEffect(pressed) {
        if (pressed && !selectionMode) onPrefetch()
    }
    val shape = VaporCorners.Soft
    val borderColor = if (selected) VaporColors.Primary.copy(alpha = 0.45f) else VaporColors.ComposerBorder
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(VaporColors.ComposerSurface.copy(alpha = 0.92f))
            .border(1.dp, borderColor, shape)
            .then(Modifier.vaporPressOverlay(interactionSource))
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selectionMode) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(VaporCorners.Soft)
                        .background(if (selected) VaporColors.Primary else VaporColors.SurfaceContainerHighest)
                        .border(1.dp, if (selected) VaporColors.Primary else VaporColors.Outline, VaporCorners.Soft),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        VaporIcon(
                            imageVector = VaporIcons.Check,
                            contentDescription = VaporI18n.localize("已选中"),
                            modifier = Modifier.size(11.dp),
                            tint = VaporColors.OnPrimary,
                        )
                    }
                }
            }
            VaporText(
                text = conversation.title,
                modifier = Modifier.weight(1f),
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
            VaporText(
                text = historyRoleLabel(hit.role),
                style = VaporType.Caption.copy(fontSize = 10.5.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
                color = VaporColors.Primary,
                maxLines = 1,
            )
            val timeLabel = remember(conversation.updatedAt) { drawerTimeLabel(conversation.updatedAt) }
            if (timeLabel.isNotEmpty()) {
                VaporText(
                    text = timeLabel,
                    style = VaporType.Caption.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            }
        }
        SearchSnippetText(
            snippet = hit.snippet,
            query = query,
            modifier = Modifier.fillMaxWidth(),
            maxLines = 2,
        )
    }
}

/** 正文片段：关键词（忽略大小写）用主色加粗高亮。 */
@Composable
private fun SearchSnippetText(
    snippet: String,
    query: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 2,
) {
    val accent = VaporColors.Primary
    val annotated = remember(snippet, query, accent) {
        buildAnnotatedString {
            append(snippet)
            val highlight = SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)
            highlightMatchRanges(snippet, query).forEach { range ->
                if (!range.isEmpty()) addStyle(highlight, range.first, range.last + 1)
            }
        }
    }
    VaporText(
        text = annotated,
        modifier = modifier,
        style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
        color = VaporColors.OnSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}
