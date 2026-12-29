// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CurrencyExchange
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pencilcore.vapor.web.WebProviderIds
import com.pencilcore.vapor.web.WebSearchConfig
import com.pencilcore.vapor.web.WebSearchResponse
import studio.unl.vapor.assistant.SystemHelperRole
import studio.unl.vapor.assistant.SystemHelperSettingsScreen
import studio.unl.vapor.assistant.systemHelperStatusSummary
import studio.unl.vapor.knowledge.KnowledgeRepository
import studio.unl.vapor.memory.MemoryBank
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.i18n.VaporLanguage
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporOptionSheet
import studio.unl.vapor.ui.components.VaporPageHost
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.resources.ResourceCatalog
import com.pencilcore.vapor.android.LowSdkPolicy
import studio.unl.vapor.resources.ResourceStatus
import studio.unl.vapor.resources.dirSize
import studio.unl.vapor.voice.VoiceController
import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.formatBytes
import studio.unl.vapor.workspace.LinuxSandboxSettingsScreen
import studio.unl.vapor.workspace.linux.LinuxInstallStage
import studio.unl.vapor.workspace.linux.LinuxSandboxController
import studio.unl.vapor.workspace.linux.LinuxSandboxPhase
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: VaporSettings,
    tools: List<OrchestrationToolInfo>,
    appearance: AppearanceSettings,
    haptic: HapticFeedbackSettings,
    enabled: Boolean,
    onSettingsChange: (VaporSettings) -> Unit,
    onTestWebSearch: suspend (WebSearchConfig) -> WebSearchResponse,
    onAppearanceChange: (AppearanceSettings) -> Unit,
    onHapticChange: (HapticFeedbackSettings) -> Unit,
    voice: VoiceController,
    viewModel: ChatViewModel,
    onVoiceSettingsChange: (VoiceSettings) -> Unit,
    knowledgeRepository: KnowledgeRepository,
    logoToy: LogoToySettings,
    onLogoToyChange: (LogoToySettings) -> Unit,
    onBack: () -> Unit,
    onOpenUsage: () -> Unit = {},
    navigationId: Long? = null,
    navigationSection: String? = null,
    onNavigationHandled: (Long) -> Unit = {},
    /** 首次进入设置页时停在哪一层：0 = 设置首页，1 = 提供商列表（主界面侧栏「提供商」直达）。 */
    initialDepth: Int = 0,
) {
    // 0 = 设置首页，1 = 提供商列表，2 = 提供商详情，3 = 外观与主题，4 = 触感反馈，6 / 22 = 网络能力（联网搜索 + 浏览器，兼容旧分区名），7 = 隐私（旧「工具权限」兼容入口），8 = 离线语音，9 = 我的 Vapor，10 = 库（记忆库｜闪记），11 = 资源管理，12 = 系统小帮手，13 = Linux 工具环境，14 = 隐私，15 = 替补模型（原「小模型」），16 = 人格，17 = 权限，18 = 性能与省电（省电策略 + 加速模式），19 = 虚拟屏，20 = MCP，21 = 通知，23 = 终端，24 = 备份与恢复，25 = 显示与文字（界面与字体 + 聊天行距），26 = 清空数据，27 = 提示词，28 = 存储管理（资源管理 / 备份与恢复 / 清空数据聚合页），29 = 工具，30 = 技能，31 = 上下文压缩，32 = 子 Agent，33 = 设备能力，35 = 模型重试；24 / 26 仅保留给按分区直达，首页入口已收进 28。
    var depth by remember(initialDepth) { mutableIntStateOf(initialDepth) }
    var detailProviderId by remember { mutableStateOf<String?>(null) }
    // 从「离线语音」等子页进入资源管理时，返回要回到原来的子页；从设置首页进入则回首页。
    var resourcesReturnDepth by remember { mutableIntStateOf(0) }
    // 语言选择底部选项表（跟随系统 / 简体中文 / English）。
    var languageSheetOpen by remember { mutableStateOf(false) }
    // 费用展示币种底部选项表（跟随语言 / 人民币 / 美元）。
    var currencySheetOpen by remember { mutableStateOf(false) }

    // 应用内导航打开设置页某个分区时，切到对应深度并消费请求。
    LaunchedEffect(navigationId, navigationSection) {
        val id = navigationId ?: return@LaunchedEffect
        resourcesReturnDepth = 0
        depth = settingsDepthForSection(navigationSection) ?: 0
        detailProviderId = null
        onNavigationHandled(id)
    }

    val requestedSection = viewModel.requestedSettingsSection
    LaunchedEffect(requestedSection) {
        if (requestedSection != null) {
            resourcesReturnDepth = 0
            depth = requestedSection
            detailProviderId = null
            viewModel.consumeRequestedSettingsSection()
        }
    }

    fun goBack() {
        when {
            depth == 2 -> depth = 1
            depth == 11 -> {
                depth = resourcesReturnDepth
                resourcesReturnDepth = 0
            }
            depth > 0 -> depth = 0
            else -> onBack()
        }
    }

    BackHandler { goBack() }
    VaporPageHost(
        targetState = depth,
        label = "settingsPage",
        forward = { initial, target -> target >= initial },
    ) { level ->
        when (level) {
            0 -> SettingsRootPage(
                settings = settings,
                onSettingsChange = onSettingsChange,
                onOpenProviders = { depth = 1 },
                onOpenPersona = { depth = 16 },
                onOpenPrompt = { depth = 27 },
                onOpenTools = { depth = 29 },
                onOpenSkills = { depth = 30 },
                onOpenContext = { depth = 31 },
                onOpenSubagent = { depth = 32 },
                onOpenCapabilities = { depth = 33 },
                onOpenLinuxSandbox = { depth = 13 },
                onOpenSmallModel = { depth = 15 },
                onOpenModelRetry = { depth = 35 },
                onOpenPrivacy = { depth = 14 },
                onOpenMcp = { depth = 20 },
                onOpenPermissions = { depth = 17 },
                onOpenAppearance = { depth = 3 },
                onOpenDisplayText = { depth = 25 },
                displayTextValue = displayScaleSummary(appearance),
                onOpenHaptic = { depth = 4 },
                onOpenNotification = { depth = 21 },
                onOpenPerformance = { depth = 18 },
                onOpenVirtualDisplay = { depth = 19 },
                onOpenVoice = { depth = 8 },
                onOpenStorage = { depth = 28 },
                onOpenProgramLog = { depth = 34 },
                onOpenLogoToy = { depth = 9 },
                onOpenSystemHelper = { depth = 12 },
                onOpenNetwork = { depth = 22 },
                onOpenTerminal = { depth = 23 },
                onOpenUsage = onOpenUsage,
                onOpenLanguage = { languageSheetOpen = true },
                onOpenCurrency = { currencySheetOpen = true },
                onBack = onBack,
            )
            1 -> ProviderListPage(
                settings = settings,
                onSettingsChange = onSettingsChange,
                onOpenProvider = { id ->
                    detailProviderId = id
                    depth = 2
                },
                onBack = { depth = 0 },
            )
            2 -> {
                val id = detailProviderId
                if (id == null) {
                    depth = 1
                } else {
                    ProviderDetailPage(
                        settings = settings,
                        providerId = id,
                        onSettingsChange = onSettingsChange,
                        onBack = { depth = 1 },
                    )
                }
            }
            3 -> AppearanceSettingsScreen(
                settings = appearance,
                onChange = onAppearanceChange,
                onBack = { depth = 0 },
                // 背景分区可按人格单独设置：personas 提供可选项（自定义 + 预设），写入人格专属背景存档。
                personas = viewModel.allPersonas,
                personaBackgrounds = PersonaBackgrounds.all,
                onPersonaBackgroundChange = { personaId, background ->
                    PersonaBackgrounds.set(personaId, background)
                },
            )
            4 -> HapticSettingsScreen(
                settings = haptic,
                onChange = onHapticChange,
                onBack = { depth = 0 },
            )
            // 6 为旧「联网搜索」、22 为旧「浏览器」分区名，统一落到「网络能力」页（联网搜索 + 浏览器）。
            6, 22 -> NetworkCapabilitySettingsScreen(
                settings = settings,
                enabled = enabled,
                onSettingsChange = onSettingsChange,
                onTestSearch = onTestWebSearch,
                onBack = { depth = 0 },
            )
            8 -> VoiceSettingsScreen(
                voice = voice,
                settings = settings.voice,
                onChange = onVoiceSettingsChange,
                onOpenResources = {
                    resourcesReturnDepth = 8
                    depth = 11
                },
                onBack = { depth = 0 },
            )
            9 -> VaporToyScreen(
                settings = logoToy,
                onChange = onLogoToyChange,
                haptic = haptic,
                onBack = { depth = 0 },
            )
            10 -> MemoryKnowledgeScreen(
                viewModel = viewModel,
                onBack = { depth = 0 },
            )
            11 -> ResourceSettingsScreen(
                voice = voice,
                onBack = {
                    depth = resourcesReturnDepth
                    resourcesReturnDepth = 0
                },
            )
            12 -> SystemHelperSettingsScreen(viewModel = viewModel, onBack = { depth = 0 })
            13 -> LinuxSandboxSettingsScreen(onBack = { depth = 0 })
            23 -> TerminalSettingsScreen(
                settings = settings.terminal,
                onChange = { onSettingsChange(settings.copy(terminal = it)) },
                onBack = { depth = 0 },
            )
            15 -> SmallModelSettingsScreen(
                settings = settings,
                onSettingsChange = onSettingsChange,
                onOpenProviders = { depth = 1 },
                onBack = { depth = 0 },
            )
            16 -> PersonaSettingsScreen(viewModel = viewModel, onBack = { depth = 0 })
            // 系统级授权独立成二级菜单「权限」；「隐私」保留工具调用审批与外部 MCP 调用 / 网络设置。
            17 -> PermissionCenterScreen(viewModel = viewModel, onBack = { depth = 0 })
            18 -> PowerSaveSettingsScreen(
                settings = settings,
                onSettingsChange = onSettingsChange,
                onBack = { depth = 0 },
            )
            19 -> if (LowSdkPolicy.supportsVirtualDisplay) {
                VirtualDisplaySettingsScreen(
                    settings = settings,
                    onSettingsChange = onSettingsChange,
                    onBack = { depth = 0 },
                )
            } else {
                // 低版本 Android 没有后台虚拟屏：被直接导航到这一页时退回设置首页，不展示无效设置项。
                androidx.compose.runtime.LaunchedEffect(Unit) { depth = 0 }
            }
            20 -> McpSettingsScreen(
                viewModel = viewModel,
                onBack = { depth = 0 },
                onOpenPrivacy = { depth = 14 },
            )
            21 -> NotificationSettingsScreen(
                settings = settings.notification,
                onChange = { onSettingsChange(settings.copy(notification = it)) },
                onBack = { depth = 0 },
            )
            24 -> BackupRestoreScreen(onBack = { depth = 0 })
            26 -> ClearDataScreen(
                viewModel = viewModel,
                knowledgeRepository = knowledgeRepository,
                onBack = { depth = 0 },
            )
            25 -> DisplayTextSettingsScreen(
                settings = appearance,
                onChange = onAppearanceChange,
                onBack = { depth = 0 },
            )
            27 -> PromptPage(viewModel = viewModel, onBack = { depth = 0 })
            29 -> ToolsPage(
                viewModel = viewModel,
                onBack = { depth = 0 },
                onOpenWebSearch = { depth = 22 },
                onOpenLinuxSandbox = { depth = 13 },
                onOpenMcpSettings = { depth = 20 },
            )
            30 -> SkillsPage(viewModel = viewModel, onBack = { depth = 0 })
            31 -> ContextPage(viewModel = viewModel, onBack = { depth = 0 })
            32 -> SubagentPage(viewModel = viewModel, onBack = { depth = 0 })
            33 -> CapabilitiesPage(viewModel = viewModel, onBack = { depth = 0 })
            34 -> ProgramLogScreen(onBack = { depth = 0 })
            35 -> ModelRetrySettingsScreen(
                settings = settings,
                onSettingsChange = onSettingsChange,
                onBack = { depth = 0 },
            )
            28 -> StorageHubScreen(
                voice = voice,
                viewModel = viewModel,
                knowledgeRepository = knowledgeRepository,
                onBack = { depth = 0 },
            )
            // 7 为旧「工具权限」深度，保留兼容但统一落到「隐私」页；14 是现行入口。
            7, 14 -> PrivacyScreen(
                settings = settings,
                tools = tools,
                enabled = enabled,
                onSettingsChange = onSettingsChange,
                onBack = { depth = 0 },
            )
            else -> Unit
        }
    }
    if (languageSheetOpen) {
        VaporOptionSheet(
            title = "语言",
            options = VaporLanguage.entries.map { it.optionLabel() },
            selectedIndex = VaporLanguage.entries.indexOf(VaporI18n.language),
            onSelect = { index -> VaporI18n.selectLanguage(VaporLanguage.entries[index]) },
            onDismissRequest = { languageSheetOpen = false },
        )
    }
    if (currencySheetOpen) {
        VaporOptionSheet(
            title = "显示币种",
            options = DISPLAY_CURRENCY_OPTION_LABELS,
            selectedIndex = displayCurrencyOptionIndex(DisplayCurrency.preference),
            onSelect = { index -> DisplayCurrency.select(DISPLAY_CURRENCY_OPTION_CODES[index]) },
            onDismissRequest = { currencySheetOpen = false },
        )
    }
}

/**
 * 设置首页：分组（模型 / 能力 / 安全 / 交互 / 存储与关于）沿用 VaporGroupTitle（主色 + 幽灵图标），
 * 每个列表项是独立的 Surface1 圆角描边卡片、卡片之间留缝，列表节奏与记忆库页一致。
 * 为控制条目数量：合并「界面与字体 + 聊天行距」为「显示与文字」、合并「省电策略 + 加速模式」为「性能与省电」、
 * 合并「联网搜索 + 浏览器」为「网络能力」、把「资源管理 / 备份与恢复 / 清空数据」收进「存储管理」二级页、
 * 把原本内嵌在首页的「模型重试」（最多尝试次数 + 重试时长）收进独立二级页；
 * 原「编排」页的子页（人格 / 提示词 / 工具 / 技能 / 上下文压缩 / 子 Agent / 设备能力）平铺在「能力」分组，
 * 「系统小帮手」「性能与省电」归到「交互」分组。
 */
@Composable
private fun SettingsRootPage(
    settings: VaporSettings,
    onSettingsChange: (VaporSettings) -> Unit,
    onOpenProviders: () -> Unit,
    onOpenPersona: () -> Unit,
    onOpenPrompt: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenContext: () -> Unit,
    onOpenSubagent: () -> Unit,
    onOpenCapabilities: () -> Unit,
    onOpenLinuxSandbox: () -> Unit = {},
    onOpenSmallModel: () -> Unit,
    onOpenModelRetry: () -> Unit = {},
    onOpenPrivacy: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenDisplayText: () -> Unit = {},
    displayTextValue: String = "",
    onOpenHaptic: () -> Unit,
    onOpenNotification: () -> Unit = {},
    onOpenPerformance: () -> Unit = {},
    onOpenVirtualDisplay: () -> Unit = {},
    onOpenVoice: () -> Unit,
    onOpenStorage: () -> Unit = {},
    onOpenProgramLog: () -> Unit = {},
    onOpenLogoToy: () -> Unit,
    onOpenSystemHelper: () -> Unit,
    onOpenNetwork: () -> Unit = {},
    onOpenTerminal: () -> Unit = {},
    onOpenUsage: () -> Unit,
    onOpenLanguage: () -> Unit = {},
    onOpenCurrency: () -> Unit = {},
    onBack: () -> Unit,
) {
    // 设置搜索：搜索框固定在列表第一项；输入非空时列表切换为按相关度排序的搜索结果。
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    var showUpdate by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val trimmedQuery = searchQuery.trim()
    val searchEntries = remember { settingsSearchEntries(LowSdkPolicy.supportsVirtualDisplay) }
    val searchResults = if (trimmedQuery.isEmpty()) {
        emptyList()
    } else {
        SettingsSearch.search(
            query = trimmedQuery,
            entries = searchEntries,
            displayTitle = { VaporI18n.localize(it.title) },
            displayGroup = { VaporI18n.localize(it.group) },
        )
    }
    val listState = rememberLazyListState()
    // 进入搜索时回到列表顶部，避免沿用原列表的滚动位置把搜索结果顶出屏幕。
    LaunchedEffect(trimmedQuery.isNotEmpty()) {
        if (trimmedQuery.isNotEmpty()) listState.scrollToItem(0)
    }
    // 点搜索结果：先清空搜索词（返回设置首页时恢复完整列表），再跳到对应设置页。
    fun openSearchTarget(target: SettingsSearchTarget) {
        searchQuery = ""
        when (target) {
            SettingsSearchTarget.Providers -> onOpenProviders()
            SettingsSearchTarget.SmallModel -> onOpenSmallModel()
            SettingsSearchTarget.Usage -> onOpenUsage()
            SettingsSearchTarget.Persona -> onOpenPersona()
            SettingsSearchTarget.Prompt -> onOpenPrompt()
            SettingsSearchTarget.Tools -> onOpenTools()
            SettingsSearchTarget.Skills -> onOpenSkills()
            SettingsSearchTarget.ContextCompaction -> onOpenContext()
            SettingsSearchTarget.Subagent -> onOpenSubagent()
            SettingsSearchTarget.Capabilities -> onOpenCapabilities()
            SettingsSearchTarget.LinuxSandbox -> onOpenLinuxSandbox()
            SettingsSearchTarget.Mcp -> onOpenMcp()
            SettingsSearchTarget.NetworkCapability -> onOpenNetwork()
            SettingsSearchTarget.Terminal -> onOpenTerminal()
            SettingsSearchTarget.VirtualScreen -> onOpenVirtualDisplay()
            SettingsSearchTarget.Privacy -> onOpenPrivacy()
            SettingsSearchTarget.Permissions -> onOpenPermissions()
            SettingsSearchTarget.Appearance -> onOpenAppearance()
            SettingsSearchTarget.DisplayText -> onOpenDisplayText()
            SettingsSearchTarget.Haptics -> onOpenHaptic()
            SettingsSearchTarget.Notifications -> onOpenNotification()
            SettingsSearchTarget.Language -> onOpenLanguage()
            SettingsSearchTarget.DisplayCurrency -> onOpenCurrency()
            SettingsSearchTarget.Voice -> onOpenVoice()
            SettingsSearchTarget.LogoToy -> onOpenLogoToy()
            SettingsSearchTarget.SystemHelper -> onOpenSystemHelper()
            SettingsSearchTarget.Performance -> onOpenPerformance()
            SettingsSearchTarget.Storage -> onOpenStorage()
            SettingsSearchTarget.ProgramLog -> onOpenProgramLog()
            SettingsSearchTarget.ModelRetry -> onOpenModelRetry()
            // 悬浮球与版本在结果行内直接展示 / 操作。
            SettingsSearchTarget.FloatingBall,
            SettingsSearchTarget.Version -> Unit
        }
    }
    VaporLazyPage(
        title = "设置",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        listState = listState,
    ) {
        item(key = "settings-search") {
            VaporSearchField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = "搜索设置",
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
            )
        }
        if (trimmedQuery.isNotEmpty()) {
            if (searchResults.isEmpty()) {
                item(key = "settings-search-empty") {
                    VaporEmptyState(
                        title = "没有匹配的设置",
                        subtitle = "换个关键词试试，支持中英文与模糊拼写",
                    )
                }
            } else {
                item(key = "settings-search-header") {
                    VaporGroupTitle(
                        title = "搜索结果",
                        aside = searchResults.size.toString(),
                        ghost = VaporGhostIcons.Search,
                    )
                }
                searchResults.forEach { hit ->
                    val entry = hit.entry
                    val title = VaporI18n.localize(entry.title)
                    val group = VaporI18n.localize(entry.group)
                    // 非英文界面把规范英文名挂在分组后面，方便理解英文关键词为什么命中这一项。
                    val subtitle = if (title.equals(entry.english, ignoreCase = true)) {
                        group
                    } else {
                        "$group · ${entry.english}"
                    }
                    item(key = "settings-search-result-${entry.target.name}") {
                        SettingsCard {
                            when (entry.target) {
                                SettingsSearchTarget.FloatingBall -> SettingsSwitchRow(
                                    title = entry.title,
                                    subtitle = subtitle,
                                    leadingIcon = entry.icon,
                                    checked = settings.floatingBallEnabled,
                                    onCheckedChange = { onSettingsChange(settings.copy(floatingBallEnabled = it)) },
                                )
                                SettingsSearchTarget.Version -> SettingsLinkRow(
                                    title = entry.title,
                                    subtitle = subtitle,
                                    value = BuildConfig.VERSION_NAME,
                                    leadingIcon = entry.icon,
                                    showChevron = false,
                                )
                                else -> SettingsLinkRow(
                                    title = entry.title,
                                    subtitle = subtitle,
                                    leadingIcon = entry.icon,
                                    onClick = { openSearchTarget(entry.target) },
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // ── 模型 ──────────────────────────────────────────────────────────────
            item(key = "group-model") {
                VaporGroupTitle(title = "模型", ghost = VaporGhostIcons.Hub)
            }
            item(key = "row-provider") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "提供商",
                        leadingIcon = Icons.Outlined.SmartToy,
                        onClick = onOpenProviders,
                    )
                }
            }
            item(key = "row-small-model") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "替补模型",
                        leadingIcon = Icons.Outlined.AutoAwesome,
                        onClick = onOpenSmallModel,
                    )
                }
            }
            item(key = "row-usage") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "用量统计",
                        leadingIcon = Icons.Outlined.History,
                        onClick = onOpenUsage,
                    )
                }
            }
            item(key = "row-model-retry") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "模型重试",
                        value = modelRetrySummary(settings),
                        leadingIcon = Icons.Outlined.Refresh,
                        onClick = onOpenModelRetry,
                    )
                }
            }

            // ── 能力 ──────────────────────────────────────────────────────────────
            item(key = "group-capabilities") {
                VaporGroupTitle(title = "能力", ghost = VaporGhostIcons.Handyman)
            }
            item(key = "row-persona") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "人格",
                        leadingIcon = Icons.Outlined.Person,
                        onClick = onOpenPersona,
                    )
                }
            }
            item(key = "row-prompt") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "提示词",
                        leadingIcon = Icons.Outlined.Description,
                        onClick = onOpenPrompt,
                    )
                }
            }
            item(key = "row-tools") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "工具",
                        leadingIcon = Icons.Outlined.Handyman,
                        onClick = onOpenTools,
                    )
                }
            }
            item(key = "row-skills") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "技能",
                        leadingIcon = Icons.Outlined.FolderOpen,
                        onClick = onOpenSkills,
                    )
                }
            }
            item(key = "row-context") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "上下文压缩",
                        leadingIcon = Icons.Outlined.Compress,
                        onClick = onOpenContext,
                    )
                }
            }
            item(key = "row-subagent") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "子 Agent",
                        leadingIcon = Icons.Outlined.SmartToy,
                        onClick = onOpenSubagent,
                    )
                }
            }
            item(key = "row-capabilities") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "设备能力",
                        leadingIcon = Icons.Outlined.Memory,
                        onClick = onOpenCapabilities,
                    )
                }
            }
            item(key = "row-linux-sandbox") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "Linux 工具环境",
                        leadingIcon = Icons.Outlined.Terminal,
                        onClick = onOpenLinuxSandbox,
                    )
                }
            }
            item(key = "row-mcp") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "MCP",
                        subtitle = if (settings.mcp.enabled || !settings.mcp.security.isOff) {
                            val levelZh = when (settings.mcp.security.accessLevel) {
                                McpSecuritySettings.LEVEL_READ_ONLY -> "只读"
                                McpSecuritySettings.LEVEL_STANDARD -> "标准"
                                McpSecuritySettings.LEVEL_FULL -> "完全"
                                else -> "关闭"
                            }
                            val levelEn = when (settings.mcp.security.accessLevel) {
                                McpSecuritySettings.LEVEL_READ_ONLY -> "Read-only"
                                McpSecuritySettings.LEVEL_STANDARD -> "Standard"
                                McpSecuritySettings.LEVEL_FULL -> "Full"
                                else -> "Off"
                            }
                            VaporI18n.t(
                                "外部工具 ${settings.mcp.servers.size} 个 · $levelZh",
                                "${settings.mcp.servers.size} tools · $levelEn",
                            )
                        } else {
                            null
                        },
                        leadingIcon = Icons.Outlined.AccountTree,
                        onClick = onOpenMcp,
                    )
                }
            }
            item(key = "row-network") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "网络能力",
                        value = networkCapabilitySummary(settings),
                        leadingIcon = Icons.Outlined.Language,
                        onClick = onOpenNetwork,
                    )
                }
            }
            item(key = "row-terminal") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "终端",
                        value = settings.terminal.normalized().summaryLabel,
                        leadingIcon = Icons.Outlined.Code,
                        onClick = onOpenTerminal,
                    )
                }
            }
            // 虚拟屏设置只对支持后台虚拟屏的系统（Android 14 / API 34 及以上）开放，低版本 Android 整行隐藏。
            if (LowSdkPolicy.supportsVirtualDisplay) {
                item(key = "row-virtual-display") {
                    SettingsCard {
                        SettingsLinkRow(
                            title = "虚拟屏",
                            value = "${settings.virtualDisplayMaxCount} 个 · ${if (settings.virtualDisplayHighPerf) "高性能" else "标准"}",
                            leadingIcon = Icons.Outlined.Smartphone,
                            onClick = onOpenVirtualDisplay,
                        )
                    }
                }
            }
            // ── 安全 ──────────────────────────────────────────────────────────────
            item(key = "group-security") {
                VaporGroupTitle(title = "安全", ghost = VaporGhostIcons.Shield)
            }
            item(key = "row-privacy") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "隐私",
                        leadingIcon = Icons.Outlined.VerifiedUser,
                        onClick = onOpenPrivacy,
                    )
                }
            }
            item(key = "row-permissions") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "权限",
                        leadingIcon = Icons.Outlined.Lock,
                        onClick = onOpenPermissions,
                    )
                }
            }

            // ── 交互 ──────────────────────────────────────────────────────────────
            item(key = "group-interaction") {
                VaporGroupTitle(title = "交互", ghost = VaporGhostIcons.Widgets)
            }
            item(key = "row-appearance") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "外观与主题",
                        leadingIcon = Icons.Outlined.Palette,
                        onClick = onOpenAppearance,
                    )
                }
            }
            item(key = "row-display-text") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "显示与文字",
                        value = displayTextValue,
                        leadingIcon = Icons.Outlined.FormatSize,
                        onClick = onOpenDisplayText,
                    )
                }
            }
            item(key = "row-haptic") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "触感反馈",
                        leadingIcon = Icons.Outlined.Vibration,
                        onClick = onOpenHaptic,
                    )
                }
            }
            item(key = "row-notification") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "通知",
                        value = if (settings.notification.enabled) null else "已关闭",
                        leadingIcon = Icons.Outlined.Notifications,
                        onClick = onOpenNotification,
                    )
                }
            }
            item(key = "row-floating-ball") {
                SettingsCard {
                    SettingsSwitchRow(
                        title = "悬浮球",
                        leadingIcon = Icons.Outlined.TouchApp,
                        checked = settings.floatingBallEnabled,
                        onCheckedChange = { onSettingsChange(settings.copy(floatingBallEnabled = it)) },
                    )
                }
            }
            item(key = "row-language") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "语言",
                        value = VaporI18n.language.optionLabel(),
                        leadingIcon = Icons.Outlined.Translate,
                        onClick = onOpenLanguage,
                    )
                }
            }
            item(key = "row-display-currency") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "显示币种",
                        value = displayCurrencyOptionLabel(DisplayCurrency.preference),
                        leadingIcon = Icons.Outlined.CurrencyExchange,
                        onClick = onOpenCurrency,
                    )
                }
            }
            item(key = "row-voice") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "语音",
                        leadingIcon = Icons.Outlined.Mic,
                        onClick = onOpenVoice,
                    )
                }
            }
            item(key = "row-logotoy") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "我的 Vapor",
                        leadingIcon = Icons.Outlined.AutoAwesome,
                        onClick = onOpenLogoToy,
                    )
                }
            }
            item(key = "row-system-helper") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "系统小帮手",
                        leadingIcon = Icons.Outlined.SupportAgent,
                        onClick = onOpenSystemHelper,
                    )
                }
            }
            item(key = "row-performance") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "性能与省电",
                        value = settings.powerSave.modeLabel,
                        leadingIcon = Icons.Outlined.BatteryFull,
                        onClick = onOpenPerformance,
                    )
                }
            }

            // ── 存储与关于 ────────────────────────────────────────────────────────
            item(key = "group-storage-about") {
                VaporGroupTitle(title = "存储与关于", ghost = VaporGhostIcons.Info)
            }
            item(key = "row-storage") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "存储管理",
                        leadingIcon = Icons.Outlined.FolderOpen,
                        onClick = onOpenStorage,
                    )
                }
            }
            item(key = "row-program-log") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "程序日志",
                        leadingIcon = Icons.Outlined.BugReport,
                        onClick = onOpenProgramLog,
                    )
                }
            }
            item(key = "row-licenses") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "开源许可",
                        leadingIcon = Icons.Outlined.Description,
                        onClick = { showLicenses = true },
                    )
                }
            }
            item(key = "row-github") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "GitHub",
                        subtitle = "github.com/PencilCore/vapor-agent",
                        leadingIcon = Icons.Outlined.Code,
                        onClick = { VaporUpdateInstaller.openExternalUrl(context, VaporUpdates.GITHUB_URL) },
                    )
                }
            }
            item(key = "row-update") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "检查更新并下载",
                        subtitle = "从 GitHub Releases 检查并下载新版本",
                        leadingIcon = Icons.Outlined.Refresh,
                        onClick = { showUpdate = true },
                    )
                }
            }
            item(key = "row-version") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "版本",
                        value = BuildConfig.VERSION_NAME,
                        leadingIcon = Icons.Outlined.Info,
                        showChevron = false,
                    )
                }
            }
        }
    }
    if (showLicenses) {
        OpenSourceLicensesDialog(onDismiss = { showLicenses = false })
    }
    if (showUpdate) {
        VaporUpdateDialog(onDismiss = { showUpdate = false })
    }
}

// ── 设置页通用组件（与「联网搜索」页同一套卡片语言） ─────────────────────────

/** 设置页卡片：8dp 圆角 + Surface1 底 + 1dp ComposerBorder 细描边，与联网搜索页卡片一致。 */
@Composable
internal fun SettingsCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1)
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(contentPadding),
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

/** 卡片内相邻两行之间的细分隔线（左右与行内边距对齐）。 */
@Composable
internal fun SettingsRowDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(1.dp)
            .background(VaporColors.Hairline),
    )
}

/**
 * 卡片内的通用设置行：可选前导图标 + 标题（可带一行副标题）+ 右侧值 / 箭头。
 * 顶部模型页把长模型名放在 [subtitle] 里，避免右侧值过长把标题挤成省略号。
 */
@Composable
internal fun SettingsLinkRow(
    title: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    /** 自定义右侧值内容（如给去敏打码的文字加波动动画时用）；非空时优先于 [value]。 */
    valueContent: (@Composable () -> Unit)? = null,
    subtitle: String? = null,
    leadingIcon: ImageVector? = null,
    titleColor: Color = VaporColors.OnSurface,
    enabled: Boolean = true,
    showChevron: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val interaction = rememberVaporInteractionSource()
    val clickable = onClick != null && enabled
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(if (clickable) Modifier.vaporPressOverlay(interaction) else Modifier)
            .then(if (clickable) Modifier.vaporClickable(interaction, onClick = onClick!!) else Modifier)
            .padding(start = 14.dp, end = if (showChevron) 10.dp else 14.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            SettingsIconBadge(
                icon = leadingIcon,
                modifier = Modifier.padding(end = 12.dp),
                tint = if (enabled) VaporColors.Primary else VaporColors.Primary.copy(alpha = 0.45f),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            VaporText(
                text = title,
                style = SettingsTitleStyle,
                color = if (enabled) titleColor else titleColor.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                VaporText(
                    text = subtitle,
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = if (enabled) VaporColors.OnSurfaceVariant else VaporColors.OnSurfaceVariant.copy(alpha = 0.5f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (valueContent != null) {
            Box(modifier = Modifier.padding(start = 12.dp)) {
                valueContent()
            }
        } else if (value != null) {
            VaporText(
                text = value,
                modifier = Modifier.padding(start = 12.dp),
                style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
        if (showChevron) {
            VaporIcon(
                imageVector = VaporIcons.ChevronRight,
                contentDescription = null,
                modifier = Modifier.padding(start = 2.dp).size(20.dp),
                tint = if (enabled) VaporColors.TextTertiary else VaporColors.TextTertiary.copy(alpha = 0.4f),
            )
        }
    }
}

/** 虚拟屏最大数量：2–4 三个档位分段选择，默认 2。 */
@Composable
internal fun SettingsSeatsRow(
    value: Int,
    onValueChange: (Int) -> Unit,
) {
    val selected = value.coerceIn(2, 4)
    SettingsSegmentBlock(
        title = "虚拟屏最大数量",
        tabs = listOf("2 个", "3 个", "4 个"),
        selectedIndex = selected - 2,
        onSelect = { index -> onValueChange(index + 2) },
    )
}

/** 卡片内的开关行：可选前导图标 + 标题（可带一行说明）+ VaporSwitch，点整行切换。 */
@Composable
internal fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    enabled: Boolean = true,
    subtitle: String? = null,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(if (enabled) Modifier.vaporClickable(interaction, onClick = { onCheckedChange(!checked) }) else Modifier)
            .padding(start = 14.dp, end = 12.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            SettingsIconBadge(
                icon = leadingIcon,
                modifier = Modifier.padding(end = 12.dp),
                tint = if (enabled) VaporColors.Primary else VaporColors.Primary.copy(alpha = 0.45f),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            VaporText(
                text = title,
                style = SettingsTitleStyle,
                color = if (enabled) VaporColors.OnSurface else VaporColors.OnSurface.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                VaporText(
                    text = subtitle,
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = if (enabled) VaporColors.OnSurfaceVariant else VaporColors.OnSurfaceVariant.copy(alpha = 0.5f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        VaporSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}
