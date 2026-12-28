// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.android.PermissionTier
import com.pencilcore.vapor.orchestrator.ContextCompactor
import com.pencilcore.vapor.orchestrator.Skill
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporPageHost
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSlider
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.work.specOf
import studio.unl.vapor.work.toolDisplayName
import studio.unl.vapor.work.toolCategoryLabel as workToolGroupLabel
import studio.unl.vapor.workspace.LinuxSandboxSettingsScreen

internal enum class ToolFilter(val label: String) {
    All("全部"),
    Direct("常用"),
    Deferred("按需"),
    Enabled("已启用"),
    Disabled("已停用"),
    Sensitive("敏感"),
}

private fun ToolFilter.matches(tool: OrchestrationToolInfo): Boolean = when (this) {
    ToolFilter.All -> true
    ToolFilter.Enabled -> tool.enabled
    ToolFilter.Disabled -> !tool.enabled
    ToolFilter.Direct -> !tool.deferred
    ToolFilter.Deferred -> tool.deferred
    ToolFilter.Sensitive -> tool.sensitive
}

/** 原始分组 id → 界面显示名。未知分组原样返回。 */
internal fun toolGroupLabel(group: String): String = workToolGroupLabel(group)

// 分组展示顺序：常用设备能力在前，个人数据与无障碍动作居中，演示类在后。
private val TOOL_GROUP_ORDER = listOf(
    "vapor", "device", "system", "apps", "actions", "display", "foreground", "screenshot",
    "media", "network", "personal", "shell", "accessibility", "root", "web", "browser",
    "memory", "knowledge", "knowledge_tags", "attachments", "interaction",
    "time", "fun", "skills", "goal", "experience", "mcp", "other",
)

/** 分组排序权重；未知分组排在最后。 */
internal fun toolGroupRank(group: String): Int =
    TOOL_GROUP_ORDER.indexOf(group.lowercase()).let { if (it >= 0) it else TOOL_GROUP_ORDER.size }

/**
 * 按关键词与筛选条件过滤工具。关键词可匹配工具名、说明、原始分组 id 与分组中文名，
 * 多个关键词以空格分隔时要求全部命中。
 */
internal fun filterOrchestrationTools(
    tools: List<OrchestrationToolInfo>,
    query: String,
    filter: ToolFilter,
): List<OrchestrationToolInfo> {
    val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
    return tools.filter { tool ->
        filter.matches(tool) && (terms.isEmpty() || terms.all { term ->
            val spec = specOf(tool.name)
            tool.name.lowercase().contains(term) ||
                tool.description.lowercase().contains(term) ||
                tool.group.lowercase().contains(term) ||
                toolGroupLabel(tool.group).lowercase().contains(term) ||
                spec.title.lowercase().contains(term) ||
                spec.keywords.any { it.lowercase().contains(term) }
        })
    }
}

/** 把过滤后的工具按分组聚合，并按固定顺序排列。 */
internal fun groupOrchestrationTools(tools: List<OrchestrationToolInfo>): List<Pair<String, List<OrchestrationToolInfo>>> =
    tools.groupBy { it.group }
        .toList()
        .sortedWith(compareBy({ toolGroupRank(it.first) }, { it.first }))

@Composable
internal fun ToolsPage(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    onOpenWebSearch: () -> Unit = {},
    onOpenLinuxSandbox: () -> Unit = {},
    onOpenMcpSettings: () -> Unit = {},
) {
    val orchestrationRevision = viewModel.orchestrationRevision
    val tools = remember(orchestrationRevision) { viewModel.toolInfos() }
    var query by rememberSaveable { mutableStateOf("") }
    var listTab by rememberSaveable { mutableIntStateOf(0) }
    var filterKey by rememberSaveable { mutableStateOf(ToolFilter.All.name) }
    val listFilters = remember {
        listOf(ToolFilter.All, ToolFilter.Enabled, ToolFilter.Disabled, ToolFilter.Sensitive)
    }
    val filter = listFilters.firstOrNull { it.name == filterKey } ?: ToolFilter.All
    val searchOn = remember(orchestrationRevision) { viewModel.isToolSearchEnabled() }
    val retrievalOn = remember(orchestrationRevision) { viewModel.isToolRetrievalEnabled() }
    val customized = remember(orchestrationRevision) { viewModel.hasToolExposureOverrides() }
    val enabledCount = tools.count { it.enabled }
    // 工具清单按曝光策略拆成「常用 / 按需」双 tab，避免整份清单过长；聊天模式选择改为每行第二个开关。
    val scopedTools = remember(tools, listTab) { tools.filter { it.deferred == (listTab == 1) } }
    val chatSelected = viewModel.settings.chatModeTools.toSet()
    val matched = filterOrchestrationTools(scopedTools, query, filter)
    val grouped = groupOrchestrationTools(matched)

    VaporLazyPage(
        title = "工具",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-strategy") {
            VaporGroupTitle(title = "加载策略", ghost = VaporGhostIcons.Tune)
        }
        item(key = "card-strategy") {
            SettingsCard {
                Column {
                    SettingsSwitchRow(
                        title = "允许模型按需检索",
                        checked = searchOn,
                        onCheckedChange = { viewModel.setToolSearchEnabled(it) },
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        title = "工具检索（向量 RAG）",
                        checked = retrievalOn,
                        onCheckedChange = { viewModel.setToolRetrievalEnabled(it) },
                    )
                    if (retrievalOn) {
                        SettingsRowDivider()
                        ToolRetrievalOptions(viewModel)
                    }
                }
            }
        }

        item(key = "group-network") {
            VaporGroupTitle(title = "联网与浏览器", ghost = VaporGhostIcons.Globe)
        }
        item(key = "card-network") {
            NetworkCapabilityCard(viewModel, tools)
        }

        item(key = "group-tool-env") {
            VaporGroupTitle(title = "工具环境", ghost = VaporGhostIcons.Tune)
        }
        item(key = "card-tool-env") {
            SettingsCard {
                Column {
                    OrchestrationLinkRow(
                        icon = VaporGhostIcons.Globe,
                        title = "联网搜索设置",
                        value = if (viewModel.settings.webSearch.enabled) "已启用" else "已关闭",
                        onClick = onOpenWebSearch,
                    )
                    SettingsRowDivider()
                    OrchestrationLinkRow(
                        icon = VaporGhostIcons.Terminal,
                        title = "Linux 工具环境",
                        onClick = onOpenLinuxSandbox,
                    )
                    SettingsRowDivider()
                    OrchestrationLinkRow(
                        icon = VaporGhostIcons.Link,
                        title = "MCP 外部工具",
                        value = run {
                            val mcp = viewModel.settings.mcp
                            when {
                                mcp.servers.isEmpty() -> "未配置"
                                !mcp.enabled -> "已关闭"
                                else -> "${mcp.servers.size} 个服务"
                            }
                        },
                        onClick = onOpenMcpSettings,
                    )
                }
            }
        }

        item(key = "group-list") {
            VaporGroupTitle(title = "工具清单", aside = "$enabledCount/${tools.size}", ghost = VaporGhostIcons.Handyman)
        }
        item(key = "tools-tabs") {
            SettingsCard(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)) {
                VaporSegmentedTabs(
                    tabs = listOf("常用", "按需"),
                    selectedIndex = listTab,
                    onSelect = { listTab = it },
                    small = true,
                )
            }
        }
        item(key = "tools-chat-hint") {
            VaporText(
                text = "每行上方为工具开关，下方为聊天模式开关；任务模式只受上方开关影响。",
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 4.dp),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
        }
        item(key = "tools-search") {
            VaporSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索工具名称、说明或分组",
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            )
        }
        item(key = "tools-filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listFilters.forEach { option ->
                    VaporChip(
                        text = "${option.label} ${scopedTools.count { option.matches(it) }}",
                        selected = option == filter,
                        small = true,
                        onClick = { filterKey = if (option == filter) ToolFilter.All.name else option.name },
                    )
                }
            }
        }
        if (customized) {
            item(key = "tools-reset") {
                SettingsCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            VaporText(
                                text = "已自定义常用 / 按需清单",
                                style = OrchestrationRowTitle,
                                color = VaporColors.OnSurface,
                            )
                        }
                        VaporTextButton(text = "恢复默认", onClick = { viewModel.resetToolExposures() })
                    }
                }
            }
        }
        if (matched.isEmpty()) {
            item(key = "tools-empty") {
                VaporEmptyState(
                    title = "没有匹配的工具",
                    subtitle = if (query.isNotBlank()) "换个关键词，或清空搜索与筛选条件" else "当前筛选条件下没有工具",
                    action = {
                        VaporTextButton(
                            text = "清空筛选",
                            onClick = {
                                query = ""
                                filterKey = ToolFilter.All.name
                            },
                        )
                    },
                )
            }
        }
        grouped.forEach { (group, items) ->
            val groupTools = tools.filter { it.group == group }
            val groupEnabled = groupTools.count { it.enabled }
            val groupDirect = groupTools.count { !it.deferred }
            val groupDeferred = groupTools.size - groupDirect
            item(key = "group-$group") {
                VaporGroupTitle(
                    title = toolGroupLabel(group),
                    aside = "$groupEnabled/${groupTools.size}",
                    ghost = toolGroupGhostIcon(group),
                )
            }
            item(key = "group-card-$group") {
                SettingsCard {
                    Column {
                        items.forEachIndexed { index, tool ->
                            ToolRow(
                                tool = tool,
                                chatManaged = tool.group != GROUP_WEB && tool.group != GROUP_BROWSER,
                                chatChecked = tool.group != EXPERIENCE_TOOL_GROUP && tool.name in chatSelected,
                                chatEnabled = tool.enabled && tool.group != EXPERIENCE_TOOL_GROUP,
                                onToggle = { viewModel.setToolEnabled(tool.name, it) },
                                onChatToggle = { viewModel.toggleChatModeTool(tool.name, it) },
                                onExposureChange = { deferred -> viewModel.setToolExposure(tool.name, deferred) },
                            )
                            if (index != items.lastIndex) SettingsRowDivider()
                        }
                        SettingsRowDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VaporText(
                                text = "本组常用 $groupDirect · 按需 $groupDeferred",
                                modifier = Modifier.weight(1f),
                                style = VaporType.Caption,
                                color = VaporColors.TextTertiary,
                            )
                            VaporTextButton(
                                text = if (groupEnabled >= groupTools.size) "全部关闭" else "全部开启",
                                onClick = { viewModel.setToolGroupEnabled(group, groupEnabled < groupTools.size) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 工具检索开启后的内嵌参数区：与「联网搜索」页的滑块卡片同一排版。 */
@Composable
private fun ToolRetrievalOptions(viewModel: ChatViewModel) {
    val revision = viewModel.orchestrationRevision
    val savedTopK = remember(revision) { viewModel.toolRetrievalTopK() }
    val savedMinScore = remember(revision) { viewModel.toolRetrievalMinScore() }
    var topK by remember(savedTopK) { mutableFloatStateOf(savedTopK.toFloat()) }
    var minScore by remember(savedMinScore) { mutableFloatStateOf(savedMinScore) }
    var embeddingLabel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(revision) {
        embeddingLabel = runCatching { viewModel.toolRetrievalEmbeddingLabel() }.getOrNull()
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(text = "召回数量", modifier = Modifier.weight(1f), style = OrchestrationRowTitle, color = VaporColors.OnSurface)
            VaporText(text = "${topK.roundToInt()} 个", style = OrchestrationValue, color = VaporColors.OnSurfaceVariant)
        }
        VaporSlider(
            value = topK,
            onValueChange = { topK = it },
            valueRange = 3f..10f,
            onValueChangeFinished = { viewModel.setToolRetrievalTopK(topK.roundToInt()) },
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            VaporText(text = "3", style = VaporType.Caption, color = VaporColors.TextTertiary)
            Spacer(Modifier.weight(1f))
            VaporText(text = "10", style = VaporType.Caption, color = VaporColors.TextTertiary)
        }

        Spacer(Modifier.height(16.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(text = "相关度阈值", modifier = Modifier.weight(1f), style = OrchestrationRowTitle, color = VaporColors.OnSurface)
            VaporText(
                text = String.format(Locale.US, "%.2f", minScore),
                style = OrchestrationValue,
                color = VaporColors.OnSurfaceVariant,
            )
        }
        VaporSlider(
            value = minScore,
            onValueChange = { minScore = it },
            valueRange = 0.10f..0.60f,
            onValueChangeFinished = { viewModel.setToolRetrievalMinScore(minScore) },
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            VaporText(text = "0.10", style = VaporType.Caption, color = VaporColors.TextTertiary)
            Spacer(Modifier.weight(1f))
            VaporText(text = "0.60", style = VaporType.Caption, color = VaporColors.TextTertiary)
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporTextButton(
                text = "恢复默认",
                onClick = {
                    viewModel.setToolRetrievalTopK(5)
                    viewModel.setToolRetrievalMinScore(0.28f)
                },
                modifier = Modifier.offset(x = 12.dp),
            )
        }

        VaporText(
            text = embeddingLabel ?: "正在检查嵌入模型…",
            modifier = Modifier.padding(top = 6.dp),
            style = VaporType.Caption,
            color = VaporColors.OnSurfaceVariant,
        )
    }
}

/**
 * 联网搜索 / 内置浏览器的独立开关：总开关控制这项能力是否启用，
 * 分级开关控制下发级别（按需 = 不下发、按名直调或 tool_search 调出；常驻 = 每轮直接下发）。
 */
@Composable
private fun NetworkCapabilityCard(
    viewModel: ChatViewModel,
    tools: List<OrchestrationToolInfo>,
) {
    val settings = viewModel.settings
    val webGroupTools = tools.filter { it.group == "web" }
    val browserGroupTools = tools.filter { it.group == "browser" }
    val webDeferred = webGroupTools.isNotEmpty() && webGroupTools.all { it.deferred }
    val browserDeferred = browserGroupTools.isNotEmpty() && browserGroupTools.all { it.deferred }
    SettingsCard {
        Column {
            SettingsSwitchRow(
                title = "联网搜索",
                subtitle = "总开关 · web_search / web_fetch",
                checked = settings.webSearch.enabled,
                onCheckedChange = { viewModel.applyWebSearchEnabled(it) },
            )
            SettingsRowDivider()
            SettingsSegmentBlock(
                title = "联网搜索分级",
                tabs = listOf("按需", "常驻"),
                selectedIndex = if (webDeferred) 0 else 1,
                enabled = settings.webSearch.enabled,
                onSelect = { index -> viewModel.setToolGroupExposure("web", deferred = index == 0) },
            )
            SettingsRowDivider()
            SettingsSwitchRow(
                title = "内置浏览器",
                subtitle = "总开关 · browser",
                checked = settings.browser.enabled,
                onCheckedChange = { viewModel.applyBrowserEnabled(it) },
            )
            SettingsRowDivider()
            SettingsSegmentBlock(
                title = "内置浏览器分级",
                tabs = listOf("按需", "常驻"),
                selectedIndex = if (browserDeferred) 0 else 1,
                enabled = settings.browser.enabled,
                onSelect = { index -> viewModel.setToolGroupExposure("browser", deferred = index == 0) },
            )
            SettingsRowDivider()
            VaporText(
                text = "按需：不下发，由模型按名直调或 tool_search 调出；常驻：每轮直接下发。",
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
        }
    }
}

/** 工具分组 → 分组标题右侧的幽灵大图标；未知分组用通用工具图标。 */
private fun toolGroupGhostIcon(group: String): ImageVector = when (group.lowercase()) {
    "vapor" -> VaporGhostIcons.Bot
    "device" -> VaporGhostIcons.Screen
    "system" -> VaporGhostIcons.Tune
    "apps" -> VaporGhostIcons.Widgets
    "actions" -> VaporGhostIcons.Handyman
    "media" -> VaporGhostIcons.Mic
    "network" -> VaporGhostIcons.Hub
    "personal" -> VaporGhostIcons.FolderOpen
    "shell" -> VaporGhostIcons.Terminal
    "accessibility" -> VaporGhostIcons.Shield
    "root" -> VaporGhostIcons.Key
    "web" -> VaporGhostIcons.Globe
    "browser" -> VaporGhostIcons.Globe
    "display", "foreground" -> VaporGhostIcons.Screen
    "screenshot" -> VaporGhostIcons.Search
    "memory" -> VaporGhostIcons.History
    "knowledge" -> VaporGhostIcons.FolderOpen
    "knowledge_tags" -> VaporGhostIcons.Edit
    "attachments" -> VaporGhostIcons.Folder
    "interaction" -> VaporGhostIcons.Chat
    "experience" -> VaporGhostIcons.Bolt
    "mcp" -> VaporGhostIcons.Hub
    "time" -> VaporGhostIcons.History
    "fun" -> VaporGhostIcons.Sparkle
    "skills" -> VaporGhostIcons.Folder
    "goal" -> VaporGhostIcons.Flag
    "other" -> VaporGhostIcons.Widgets
    else -> VaporGhostIcons.Widgets
}

/** 单个工具行：标题/代码名 + 说明 + 常用/按需分段 + 正式开关 + 聊天模式开关（联网工具行不显示聊天模式开关，由联网总开关单独控制）。 */
@Composable
private fun ToolRow(
    tool: OrchestrationToolInfo,
    chatManaged: Boolean,
    chatChecked: Boolean,
    chatEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onChatToggle: (Boolean) -> Unit,
    onExposureChange: (Boolean) -> Unit,
) {
    val displayName = toolDisplayName(tool.name)
    val chatModeLabel = VaporI18n.localize("聊天模式")
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    VaporText(
                        text = displayName,
                        modifier = Modifier.weight(1f, fill = false),
                        style = OrchestrationRowTitle,
                        color = if (tool.enabled) VaporColors.OnSurface else VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                    VaporText(
                        text = tool.name,
                        modifier = Modifier.weight(1f),
                        style = VaporType.MonoSmall.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                }
                if (tool.description.isNotBlank()) {
                    VaporText(
                        text = tool.description,
                        modifier = Modifier.padding(top = 2.dp),
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                        maxLines = 2,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VaporSwitch(
                    checked = tool.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.padding(top = 1.dp),
                    contentDescription = displayName,
                )
                if (chatManaged) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VaporText(
                            text = "聊天模式",
                            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp),
                            color = if (chatEnabled) VaporColors.OnSurfaceVariant else VaporColors.TextTertiary,
                            maxLines = 1,
                        )
                        VaporSwitch(
                            checked = chatChecked,
                            onCheckedChange = onChatToggle,
                            enabled = chatEnabled,
                            contentDescription = "$displayName $chatModeLabel",
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporSegmentedTabs(
                tabs = listOf("常用", "按需"),
                selectedIndex = if (tool.deferred) 1 else 0,
                onSelect = { index -> onExposureChange(index == 1) },
                small = true,
                equalWidth = false,
            )
            val tags = buildList {
                if (!tool.enabled) add("已停用")
                if (tool.sensitive) add("需审批")
                when (tool.tier) {
                    PermissionTier.ACCESSIBILITY -> add("需无障碍")
                    PermissionTier.SHIZUKU -> add("需 Shizuku")
                    PermissionTier.ROOT -> add("需 Root")
                    PermissionTier.NORMAL -> Unit
                }
            }
            VaporText(
                text = buildString {
                    append(if (tool.deferred) "tool_search 调出" else "每轮直接下发")
                    if (tags.isNotEmpty()) append(" · ").append(tags.joinToString(" · "))
                },
                modifier = Modifier.weight(1f),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}
