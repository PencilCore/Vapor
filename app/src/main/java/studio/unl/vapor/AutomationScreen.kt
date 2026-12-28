// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.data.ExperienceRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.automation.ExperienceBank
import studio.unl.vapor.automation.LearnBank
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.LocalEmbeddedTopExtra
import studio.unl.vapor.ui.components.LocalHomeTabActive
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporCard
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporItem
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporPageHost
import studio.unl.vapor.ui.components.VaporScrollPage
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporSubBar
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporTabHost
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

private enum class AutomationRoute { ROOT, SETTINGS, EXP_DETAIL, LEARN_DETAIL }

/**
 * 「自动化」板块（底栏第 3 个入口）：经验库（程序性记忆）+ 学习（从操作中学习）+ 计划任务。
 *
 * 闭环：任务成功完成且工具步骤达到阈值（默认 12 步，可调）→ 弹出统一提示由用户确认是否提炼
 * → 确认后才调用一次模型提炼经验卡（触发 / 前置 / 步骤 / 坑 / 验证）→
 * 用户在经验库列表卡片右侧开关、经验详情页「注入到对话」或对话页「经验库」面板勾选一条或多条卡后，
 * 每轮任务把选中的卡作为参考注入给模型（不再自动召回）→ 照做后 experience_feedback 反馈是否奏效 → 置信度升降 / 待复核。
 *
 * 根页三个分段共用外层固定的胶囊分段条（经验库｜学习｜计划任务），计划任务分段直接复用原计划任务页。
 * 经验库首屏和「闪记」页签同款：搜索行（右侧筛选 / 经验设置齿轮）+ 分组标题 + 经验卡列表，
 * 开关、阈值与手动提炼都收进「经验设置」（搜索行右侧齿轮）。根页 ↔ 设置 ↔ 经验详情 ↔ 学习详情
 * 之间用 VaporPageHost 做转场，分段之间用 VaporTabHost 做轻量横移淡入。
 */
@Composable
fun AutomationScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    embedded: Boolean = false,
    /** 打开某条计划任务的结果会话（到点执行时自动新建的那条对话）。 */
    onOpenPlannedConversation: (String) -> Unit = {},
) {
    val records = ExperienceBank.experiences
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var section by rememberSaveable { mutableIntStateOf(0) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var learnDetailId by rememberSaveable { mutableStateOf<String?>(null) }
    /** 学习详情是否打开；关闭时只把 open 置 false、保留 id，让退场动画期间详情页还能取到那条记录。 */
    var learnDetailOpen by rememberSaveable { mutableStateOf(false) }

    val detail = detailId?.let { id -> records.firstOrNull { it.id == id } }
    // 详情退场动画期间 detailId 已经清空，用上一张记录兜底，避免退出页瞬间空白。
    var lastDetail by remember { mutableStateOf<ExperienceRecord?>(null) }
    LaunchedEffect(detail) {
        if (detail != null) lastDetail = detail
    }
    val shownDetail = detail ?: lastDetail

    val route = when {
        detailId != null -> AutomationRoute.EXP_DETAIL
        learnDetailOpen && !learnDetailId.isNullOrBlank() -> AutomationRoute.LEARN_DETAIL
        showSettings -> AutomationRoute.SETTINGS
        else -> AutomationRoute.ROOT
    }

    // 系统返回键：子页先回根页；根页不在「经验库」分段时先回「经验库」；否则交回外层（嵌入主界面时翻回「会话」分页）。
    // 只有当前分页才启用，避免 HorizontalPager 预组合的相邻分页 BackHandler 抢走返回键。
    BackHandler(enabled = LocalHomeTabActive.current) {
        when (route) {
            AutomationRoute.EXP_DETAIL -> detailId = null
            AutomationRoute.LEARN_DETAIL -> learnDetailOpen = false
            AutomationRoute.SETTINGS -> showSettings = false
            AutomationRoute.ROOT -> if (section != 0) section = 0 else onBack()
        }
    }

    // 录制结束 / 点了「结束录制」提示后回到 Vapor：自动切到「学习」并打开刚录完的那条记录（补充介绍 → 总结）。
    val pendingLearnId = LearnBank.pendingOpenId
    val learnSessions = LearnBank.sessions
    LaunchedEffect(pendingLearnId, learnSessions) {
        if (!pendingLearnId.isNullOrBlank() && learnSessions.any { it.id == pendingLearnId }) {
            section = 1
            learnDetailId = pendingLearnId
            learnDetailOpen = true
            LearnBank.consumePendingOpen()
        }
    }

    VaporPageHost(
        targetState = route,
        label = "automationRoute",
        modifier = Modifier.fillMaxSize(),
        forward = { initial, target -> target.ordinal > initial.ordinal },
    ) { current ->
        when (current) {
            AutomationRoute.ROOT -> AutomationRoot(
                viewModel = viewModel,
                records = records,
                section = section,
                onSelectSection = { section = it },
                embedded = embedded,
                onBack = onBack,
                onOpenDetail = { id -> detailId = id },
                onOpenSettings = { showSettings = true },
                onOpenLearnSession = { id ->
                    learnDetailId = id
                    learnDetailOpen = true
                },
                onOpenPlannedConversation = onOpenPlannedConversation,
            )
            AutomationRoute.SETTINGS -> AutomationSettingsPage(
                viewModel = viewModel,
                embedded = embedded,
                onBack = { showSettings = false },
            )
            AutomationRoute.EXP_DETAIL -> {
                val record = shownDetail
                if (record != null) {
                    val automation = viewModel.settings.automation
                    val injectable = record.status != "archived"
                    var detailNotice by remember(detailId) { mutableStateOf<String?>(null) }
                    var confirmDelete by remember { mutableStateOf(false) }
                    var showEdit by remember(detailId) { mutableStateOf(false) }
                    ExperienceDetailPage(
                        record = record,
                        notice = detailNotice,
                        injected = record.id in automation.injectIds && injectable,
                        injectEnabled = automation.enabled && injectable,
                        onToggleInject = { on -> viewModel.setExperienceInjected(record.id, on) },
                        embedded = embedded,
                        onBack = { detailId = null },
                        onEdit = { showEdit = true },
                        onFeedback = { success ->
                            scope.launch {
                                val updated = ExperienceBank.feedback(record.id, success)
                                detailNotice = when {
                                    updated == null -> "经验卡已不存在"
                                    success -> "已记录：有效 · 置信度 ${(updated.confidence * 100).toInt()}%"
                                    else -> "已记录：未奏效 · 置信度 ${(updated.confidence * 100).toInt()}%（${statusLabel(updated.status)}）"
                                }
                            }
                        },
                        onSetStatus = { status ->
                            scope.launch {
                                ExperienceBank.setStatus(record.id, status)
                                detailNotice = when (status) {
                                    "archived" -> "已标记为失效，不再参与注入"
                                    "active" -> "已恢复为有效"
                                    else -> "已转为待复核"
                                }
                            }
                        },
                        onRequestDelete = { confirmDelete = true },
                    )
                    if (showEdit) {
                        ExperienceEditSheet(
                            record = record,
                            onDismiss = { showEdit = false },
                            onSave = { draft ->
                                scope.launch {
                                    val updated = ExperienceBank.updateContent(
                                        id = record.id,
                                        title = draft.title,
                                        trigger = draft.trigger,
                                        steps = draft.steps,
                                        pitfalls = draft.pitfalls,
                                        verification = draft.verification,
                                        keywords = draft.keywords,
                                        preconditions = draft.preconditions,
                                    )
                                    if (updated != null) {
                                        showEdit = false
                                        detailNotice = "已保存修改"
                                        Toast.makeText(context, "已保存修改", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, "保存失败：标题、触发条件和步骤不能为空", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                        )
                    }
                    if (confirmDelete) {
                        VaporConfirmDialog(
                            title = "删除经验卡",
                            message = "删除「${record.title}」，删除后不再参与注入。",
                            confirmText = "删除",
                            danger = true,
                            onConfirm = {
                                confirmDelete = false
                                scope.launch {
                                    ExperienceBank.delete(record.id)
                                    detailId = null
                                }
                            },
                            onDismiss = { confirmDelete = false },
                        )
                    }
                }
            }
            AutomationRoute.LEARN_DETAIL -> LearnDetailPage(
                viewModel = viewModel,
                sessionId = learnDetailId.orEmpty(),
                embedded = embedded,
                onBack = { learnDetailOpen = false },
            )
        }
    }
}

/** 自动化根页：固定胶囊分段条（经验库｜学习｜计划任务）+ 可换页的三个分段内容。 */
@Composable
private fun AutomationRoot(
    viewModel: ChatViewModel,
    records: List<ExperienceRecord>,
    section: Int,
    onSelectSection: (Int) -> Unit,
    embedded: Boolean,
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLearnSession: (String) -> Unit,
    onOpenPlannedConversation: (String) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (embedded) Modifier else Modifier.background(VaporColors.Surface)),
    ) {
        CompositionLocalProvider(LocalEmbeddedTopExtra provides EmbeddedPillTabsExtra) {
            VaporTabHost(
                targetState = section.coerceIn(0, 2),
                label = "automationSection",
                modifier = Modifier.fillMaxSize(),
                forward = { initial, target -> target > initial },
            ) { current ->
                when (current) {
                    1 -> LearnHomePage(
                        viewModel = viewModel,
                        onOpenSession = onOpenLearnSession,
                    )
                    2 -> PlannedTasksPage(
                        onBack = { onSelectSection(0) },
                        embedded = true,
                        onOpenConversation = onOpenPlannedConversation,
                    )
                    else -> ExperienceListPage(
                        records = records,
                        injectedIds = viewModel.settings.automation.injectIds.toSet(),
                        injectEnabled = viewModel.settings.automation.enabled,
                        onToggleInject = { id, injected -> viewModel.setExperienceInjected(id, injected) },
                        onOpenDetail = onOpenDetail,
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        }
        // 固定胶囊分段条：与「库」同款同高（36dp、左右 16dp、上下各 4dp），只在根页显示；子页自己带页内返回栏。
        if (embedded) {
            EmbeddedPinnedPillTabs(
                labels = AutomationTabLabels,
                selectedIndex = section.coerceIn(0, 2),
                onSelect = onSelectSection,
                modifier = Modifier.align(Alignment.TopStart),
            )
        } else {
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(VaporColors.Surface)
                    .windowInsetsPadding(WindowInsets.statusBars),
            ) {
                VaporSubBar(title = "自动化", onBack = onBack)
                VaporPillTabs(
                    labels = AutomationTabLabels,
                    selectedIndex = section.coerceIn(0, 2),
                    onSelect = onSelectSection,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
                )
            }
        }
    }
}

/** 经验库（根页 · 经验库分段）：和「闪记」页签同款——搜索行（筛选 / 经验设置）+ 分组标题 + 经验卡列表。 */
@Composable
private fun ExperienceListPage(
    records: List<ExperienceRecord>,
    injectedIds: Set<String>,
    injectEnabled: Boolean,
    onToggleInject: (String, Boolean) -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var showFilter by remember { mutableStateOf(false) }
    val activeCount = records.count { it.status == "active" }
    val reviewCount = records.count { it.status == "needs_review" }
    val archivedCount = records.count { it.status == "archived" }
    val needle = query.trim().lowercase()
    val filtered = records.filter { record ->
        val statusOk = when (filter) {
            1 -> record.status == "active"
            2 -> record.status == "needs_review"
            3 -> record.status == "archived"
            else -> true
        }
        statusOk && (
            needle.isEmpty() || listOf(
                record.title,
                record.trigger,
                record.keywords.joinToString(" "),
                record.steps.joinToString(" "),
                record.sourceTitle.orEmpty(),
            ).any { it.lowercase().contains(needle) }
            )
    }

    VaporLazyPage(
        title = "自动化",
        onBack = null,
        contentPadding = PaddingValues(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        embedded = true,
        showToTop = true,
    ) {
        item(key = "exp-search") {
            VaultSearchRow(
                query = query,
                onQueryChange = { query = it },
                placeholder = "搜索经验卡",
            ) {
                VaporIconButton(
                    icon = Icons.Outlined.FilterList,
                    contentDescription = "筛选经验卡",
                    onClick = { showFilter = true },
                )
                VaporIconButton(
                    icon = VaporIcons.Settings,
                    contentDescription = "经验设置",
                    onClick = onOpenSettings,
                )
            }
        }
        item(key = "exp-group") {
            VaporGroupTitle(
                title = when {
                    needle.isNotEmpty() -> "搜索结果"
                    filter == 1 -> statusLabel("active")
                    filter == 2 -> statusLabel("needs_review")
                    filter == 3 -> statusLabel("archived")
                    else -> "全部经验"
                },
                aside = when {
                    records.isEmpty() -> null
                    needle.isEmpty() && filter == 0 -> "${records.size} 条"
                    else -> "${filtered.size} / ${records.size} 条"
                },
                ghost = VaporGhostIcons.Sparkle,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (records.isEmpty()) {
            item(key = "exp-empty") {
                VaporEmptyState(
                    title = "还没有经验卡",
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        } else if (filtered.isEmpty()) {
            item(key = "exp-no-match") {
                VaporEmptyState(
                    title = "没有匹配的经验卡",
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        } else {
            items(filtered.size, key = { index -> filtered[index].id }) { index ->
                val record = filtered[index]
                ExperienceCard(
                    record = record,
                    injected = record.id in injectedIds,
                    injectEnabled = injectEnabled && record.status != "archived",
                    onToggleInject = { on -> onToggleInject(record.id, on) },
                    onClick = { onOpenDetail(record.id) },
                )
            }
        }
    }

    if (showFilter) {
        ExperienceFilterSheet(
            totalCount = records.size,
            activeCount = activeCount,
            reviewCount = reviewCount,
            archivedCount = archivedCount,
            selected = filter,
            onSelect = {
                filter = it
                showFilter = false
            },
            onDismiss = { showFilter = false },
        )
    }
}

/** 经验筛选面板：状态单选（全部 / 有效 / 待复核 / 已停用）。 */
@Composable
private fun ExperienceFilterSheet(
    totalCount: Int,
    activeCount: Int,
    reviewCount: Int,
    archivedCount: Int,
    selected: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(
            title = "筛选经验卡",
            subtitle = when (selected) {
                1 -> "${statusLabel("active")} · $activeCount 条"
                2 -> "${statusLabel("needs_review")} · $reviewCount 条"
                3 -> "${statusLabel("archived")} · $archivedCount 条"
                else -> "全部 $totalCount 条"
            },
        )
        VaporText(
            text = "状态",
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp),
            style = VaporType.Caption,
            color = VaporColors.OnSurfaceVariant,
        )
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            ExperienceFilterRow(label = "全部", count = totalCount, selected = selected == 0, onClick = { onSelect(0) })
            ExperienceFilterRow(label = statusLabel("active"), count = activeCount, selected = selected == 1, onClick = { onSelect(1) })
            ExperienceFilterRow(label = statusLabel("needs_review"), count = reviewCount, selected = selected == 2, onClick = { onSelect(2) })
            ExperienceFilterRow(label = statusLabel("archived"), count = archivedCount, selected = selected == 3, onClick = { onSelect(3) })
        }
    }
}

/** 筛选面板单行：48dp 最小热区，选中态打勾 + 计数。 */
@Composable
private fun ExperienceFilterRow(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(VaporCorners.Soft)
            .vaporClickable(rememberVaporInteractionSource(), onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        VaporText(
            text = label,
            modifier = Modifier.weight(1f),
            style = VaporType.Body,
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
        VaporText(
            text = "$count",
            style = VaporType.Caption,
            color = VaporColors.OnSurfaceVariant,
        )
        if (selected) {
            VaporIcon(imageVector = VaporIcons.Check, contentDescription = null, tint = VaporColors.Primary)
        }
    }
}

/** 经验设置（二级页）：概览 + 提炼（总开关 / 提示提炼 / 阈值）+ 手动注入（说明 / 取消全部注入）+ 手动提炼。 */
@Composable
private fun AutomationSettingsPage(
    viewModel: ChatViewModel,
    embedded: Boolean = false,
    onBack: () -> Unit,
) {
    val records = ExperienceBank.experiences
    val extracting = ExperienceBank.extracting
    val auto = viewModel.settings.automation.clamped()
    val scope = rememberCoroutineScope()
    var manualBusy by remember { mutableStateOf(false) }
    var manualNotice by remember { mutableStateOf<String?>(null) }

    val activeCount = records.count { it.status == "active" }
    val reviewCount = records.count { it.status == "needs_review" }
    val totalHits = records.sumOf { it.hitCount }
    // 摘要态历史会话的消息不在内存：进页面后在后台确保相关会话已懒加载，再查找最近的「用到工具」回合。
    val candidateState = produceState<Pair<Boolean, ChatViewModel.ExperienceCandidate?>>(
        initialValue = false to null,
        key1 = records.size,
    ) {
        val found = runCatching { viewModel.findLatestExperienceCandidate() }.getOrNull()
        value = true to found
    }
    val candidateLoading = !candidateState.value.first
    val candidate = candidateState.value.second
    val candidateLabel = when {
        candidateLoading -> "正在查找可提炼的任务…"
        candidate != null -> "最近任务：${candidate.conversationTitle.ifBlank { "未命名会话" }}"
        else -> "还没有用到工具的任务回合可供提炼"
    }

    fun updateAuto(transform: (AutomationSettings) -> AutomationSettings) {
        viewModel.updateSettings(viewModel.settings.copy(automation = transform(viewModel.settings.automation.clamped())))
    }

    VaporLazyPage(
        title = "经验设置",
        onBack = if (embedded) null else onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        embedded = embedded,
    ) {
        if (embedded) {
            item(key = "auto-settings-bar") { KnowledgeEmbeddedBar(title = "经验设置", onBack = onBack) }
        }
        item(key = "auto-hero") {
            VaporCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VaporIcon(
                            imageVector = Icons.Outlined.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = VaporColors.Primary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        VaporText(
                            text = "经验自动化",
                            modifier = Modifier.weight(1f),
                            style = VaporType.ItemHeadline,
                            color = VaporColors.OnSurface,
                        )
                        VaporText(
                            text = "${records.size} 张经验卡",
                            style = VaporType.Caption,
                            color = VaporColors.OnSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HeroMetric("有效", "$activeCount", Modifier.weight(1f))
                        HeroMetric("累计复用", "$totalHits", Modifier.weight(1f))
                        HeroMetric("待复核", "$reviewCount", Modifier.weight(1f))
                    }
                }
            }
        }

        item(key = "auto-group-distill") {
            VaporGroupTitle(
                title = "提炼",
                aside = if (auto.enabled) "已开启" else "已关闭",
                ghost = VaporGhostIcons.Sparkle,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        item(key = "auto-distill-cards") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AutoSwitchCard(
                    title = "启用经验自动化",
                    checked = auto.enabled,
                    onCheckedChange = { value -> updateAuto { it.copy(enabled = value) } },
                )
                AutoSwitchCard(
                    title = "达到步数后提示提炼经验",
                    checked = auto.promptExtract,
                    enabled = auto.enabled,
                    onCheckedChange = { value -> updateAuto { it.copy(promptExtract = value) } },
                )
                VaporCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        VaporText(
                            text = "提示提炼阈值（工具步骤）",
                            style = VaporType.ItemHeadline,
                            color = VaporColors.OnSurface,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(12, 16, 20, 30, 50).forEach { value ->
                                VaporChip(
                                    text = "$value 步",
                                    selected = auto.promptThreshold == value,
                                    small = true,
                                    enabled = auto.enabled && auto.promptExtract,
                                    onClick = { updateAuto { it.copy(promptThreshold = value) } },
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "auto-group-recall") {
            val selectedCount = records.count { it.id in auto.injectIds && it.status != "archived" }
            VaporGroupTitle(
                title = "手动注入",
                aside = when {
                    !auto.enabled -> "已关闭"
                    selectedCount == 0 -> "未选择"
                    else -> VaporI18n.localize("已选择 $selectedCount 项")
                },
                ghost = VaporGhostIcons.Sparkle,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (auto.injectIds.isNotEmpty()) {
            item(key = "auto-recall-cards") {
                VaporCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                    VaporTextButton(
                        text = "取消全部注入",
                        onClick = { viewModel.clearExperienceInjection() },
                        enabled = auto.enabled,
                    )
                }
            }
        }

        item(key = "auto-group-manual") {
            VaporGroupTitle(
                title = "手动提炼",
                ghost = VaporGhostIcons.Bolt,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        item(key = "auto-manual") {
            VaporCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    VaporText(
                        text = candidateLabel,
                        style = VaporType.Caption,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    VaporButton(
                        text = when {
                            manualBusy -> "正在提炼…"
                            extracting -> "后台正在提炼另一条经验…"
                            else -> "从最近一次任务提炼经验"
                        },
                        onClick = {
                            if (manualBusy || extracting) return@VaporButton
                            manualBusy = true
                            manualNotice = "正在用替补模型分析最近一次任务，请稍候…"
                            scope.launch {
                                val outcome = withContext(Dispatchers.IO) { viewModel.extractLatestExperience() }
                                manualNotice = null
                                manualBusy = false
                                viewModel.showExtractionOutcome(outcome)
                            }
                        },
                        enabled = !manualBusy && !extracting && candidate != null,
                        style = VaporButtonStyle.Ghost,
                    )
                    manualNotice?.let { notice ->
                        VaporText(
                            text = notice,
                            style = VaporType.Caption,
                            color = VaporColors.OnSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private val AutomationTabLabels = listOf("经验库", "学习", "计划任务")

@Composable
private fun HeroMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        VaporText(
            text = value,
            style = VaporType.ItemHeadline.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
            color = VaporColors.Primary,
        )
        VaporText(text = label, style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
    }
}

@Composable
private fun AutoSwitchCard(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.GlassSurfaceSoft)
            .then(if (enabled) Modifier.vaporClickable(interaction) { onCheckedChange(!checked) } else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            VaporText(
                text = title,
                style = VaporType.ItemHeadline,
                color = if (enabled) VaporColors.OnSurface else VaporColors.TextTertiary,
            )
            if (subtitle != null) {
                VaporText(
                    text = subtitle,
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
        VaporSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

private fun statusLabel(status: String): String = when (status) {
    "active" -> "有效"
    "needs_review" -> "待复核"
    "archived" -> "已停用"
    else -> status
}

private fun statusColor(status: String): Color = when (status) {
    "active" -> VaporColors.Primary
    "needs_review" -> VaporColors.Warning
    else -> VaporColors.TextTertiary
}

@Composable
private fun StatusPill(status: String) {
    val color = statusColor(status)
    val background = when (status) {
        "active" -> VaporColors.PrimaryTint
        "needs_review" -> VaporColors.Warning.copy(alpha = 0.14f)
        else -> VaporColors.SurfaceContainer
    }
    Box(
        modifier = Modifier
            .clip(VaporCorners.Pill)
            .background(background)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        VaporText(
            text = statusLabel(status),
            style = VaporType.Caption,
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun InjectedPill() {
    Box(
        modifier = Modifier
            .clip(VaporCorners.Pill)
            .background(VaporColors.PrimaryTint)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        VaporText(
            text = "已注入",
            style = VaporType.Caption,
            color = VaporColors.Primary,
            maxLines = 1,
        )
    }
}

/** 经验卡片：和闪记卡片同款——56dp 主色图标块 + 标题 + 状态徽标 + 触发条件 + 元信息 + 右侧「注入」开关（点卡片仍进详情）。 */
@Composable
private fun ExperienceCard(
    record: ExperienceRecord,
    injected: Boolean,
    injectEnabled: Boolean,
    onToggleInject: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    VaporItem(
        modifier = Modifier.padding(bottom = 6.dp),
        onClick = onClick,
        twoLine = true,
        backgroundColor = VaporColors.Surface1,
    ) {
        val itemColors = colors
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(VaporCorners.Soft)
                .background(VaporColors.PrimaryTint),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = VaporGhostIcons.Sparkle,
                contentDescription = null,
                modifier = Modifier.size(26.dp),
                tint = VaporColors.Primary,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporText(
                    text = record.title,
                    modifier = Modifier.weight(1f),
                    style = VaporType.ItemHeadline,
                    color = itemColors.content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                StatusPill(record.status)
            }
            if (record.trigger.isNotBlank()) {
                VaporText(
                    text = record.trigger,
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            VaporText(
                text = "${record.steps.size} 步 · ${record.hitCount} 次奏效 · 置信度 ${(record.confidence * 100).toInt()}% · ${if (record.auto) "自动提炼" else "手动保存"}",
                style = VaporType.Caption,
                color = itemColors.supporting,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        VaporSwitch(
            checked = injected,
            onCheckedChange = onToggleInject,
            enabled = injectEnabled,
            contentDescription = "注入经验卡",
        )
    }
}

@Composable
private fun ExperienceDetailPage(
    record: ExperienceRecord,
    notice: String?,
    injected: Boolean,
    injectEnabled: Boolean,
    onToggleInject: (Boolean) -> Unit,
    embedded: Boolean = false,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onFeedback: (Boolean) -> Unit,
    onSetStatus: (String) -> Unit,
    onRequestDelete: () -> Unit,
) {
    val timeFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    VaporScrollPage(
        title = record.title,
        onBack = if (embedded) null else onBack,
        actions = {
            if (!embedded) {
                VaporIconButton(
                    icon = VaporGhostIcons.Edit,
                    contentDescription = "编辑经验卡",
                    onClick = onEdit,
                )
            }
        },
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        embedded = embedded,
    ) {
        // 嵌入主界面分页时顶栏由主界面常驻顶栏承载，详情页自己补一条页内返回栏，
        // 否则返回键会落在常驻顶栏下面被盖住，点不到也看不到。
        if (embedded) {
            KnowledgeEmbeddedBar(
                title = record.title,
                onBack = onBack,
                actions = {
                    VaporIconButton(
                        icon = VaporGhostIcons.Edit,
                        contentDescription = "编辑经验卡",
                        onClick = onEdit,
                    )
                },
            )
        }
        VaporCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    VaporText(
                        text = record.title,
                        modifier = Modifier.weight(1f),
                        style = VaporType.ItemHeadline.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                        color = VaporColors.OnSurface,
                    )
                    if (injected) InjectedPill()
                    StatusPill(record.status)
                }
                VaporText(
                    text = "置信度 ${(record.confidence * 100).toInt()}% · 已奏效 ${record.hitCount} 次 · ${if (record.auto) "自动提炼" else "手动保存"} · 更新于 ${timeFormat.format(Date(record.updatedAt))}",
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
                if (record.keywords.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        record.keywords.forEach { keyword ->
                            Box(
                                modifier = Modifier
                                    .clip(VaporCorners.Soft)
                                    .background(VaporColors.SurfaceContainer)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                VaporText(text = "#$keyword", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }

        AutoSwitchCard(
            title = "注入到对话",
            checked = injected,
            enabled = injectEnabled,
            onCheckedChange = onToggleInject,
        )

        DetailSection(title = "触发条件") {
            VaporText(text = record.trigger, style = VaporType.BodySmall, color = VaporColors.OnSurface)
        }
        if (!record.preconditions.isNullOrBlank()) {
            DetailSection(title = "前置条件") {
                VaporText(text = record.preconditions.orEmpty(), style = VaporType.BodySmall, color = VaporColors.OnSurface)
            }
        }
        DetailSection(title = "步骤") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                record.steps.forEachIndexed { index, step ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(VaporColors.Primary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            VaporText(
                                text = "${index + 1}",
                                style = VaporType.Caption.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp),
                                color = VaporColors.Primary,
                            )
                        }
                        VaporText(
                            text = step,
                            modifier = Modifier.weight(1f),
                            style = VaporType.BodySmall,
                            color = VaporColors.OnSurface,
                        )
                    }
                }
            }
        }
        if (record.pitfalls.isNotEmpty()) {
            DetailSection(title = "坑 / 注意事项") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    record.pitfalls.forEach { pitfall ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            VaporText(text = "•", style = VaporType.BodySmall, color = VaporColors.Warning)
                            VaporText(
                                text = pitfall,
                                modifier = Modifier.weight(1f),
                                style = VaporType.BodySmall,
                                color = VaporColors.OnSurface,
                            )
                        }
                    }
                }
            }
        }
        if (!record.verification.isNullOrBlank()) {
            DetailSection(title = "验证方式") {
                VaporText(text = record.verification.orEmpty(), style = VaporType.BodySmall, color = VaporColors.OnSurface)
            }
        }
        if (!record.sourceTitle.isNullOrBlank() || !record.sourceConversationId.isNullOrBlank()) {
            DetailSection(title = "来源会话") {
                VaporText(
                    text = listOfNotNull(
                        record.sourceTitle?.takeIf { it.isNotBlank() },
                        record.sourceConversationId?.takeIf { it.isNotBlank() },
                    ).joinToString(" · "),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }

        DetailSection(title = "复用反馈") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VaporButton(
                        text = "刚才照做有效",
                        onClick = { onFeedback(true) },
                        modifier = Modifier.weight(1f),
                        style = VaporButtonStyle.Primary,
                    )
                    VaporButton(
                        text = "没奏效",
                        onClick = { onFeedback(false) },
                        modifier = Modifier.weight(1f),
                        style = VaporButtonStyle.Ghost,
                    )
                }
                notice?.let { text ->
                    VaporText(text = text, style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                }
                record.lastFeedback?.takeIf { it.isNotBlank() }?.let { last ->
                    VaporText(
                        text = "最近反馈：$last",
                        style = VaporType.Caption,
                        color = VaporColors.OnSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (record.status == "archived") {
                        VaporTextButton(text = "恢复有效", onClick = { onSetStatus("active") })
                    } else {
                        VaporTextButton(text = "标记失效", onClick = { onSetStatus("archived") })
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    VaporTextButton(text = "删除", onClick = onRequestDelete, isDanger = true)
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun DetailSection(title: String, content: @Composable () -> Unit) {
    VaporCard(contentPadding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VaporText(
                text = title,
                style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
                color = VaporColors.Primary,
            )
            content()
        }
    }
}

/** 手动编辑弹层提交的内容（其它字段——来源、置信度、复用统计、状态变更——由 ExperienceBank 处理）。 */
private data class ExperienceEditDraft(
    val title: String,
    val trigger: String,
    val preconditions: String?,
    val steps: List<String>,
    val pitfalls: List<String>,
    val verification: String?,
    val keywords: List<String>,
)

/** 编辑经验卡弹层：标题 / 触发条件 / 前置条件 / 步骤 / 坑 / 验证方式 / 关键词。 */
@Composable
private fun ExperienceEditSheet(
    record: ExperienceRecord,
    onDismiss: () -> Unit,
    onSave: (ExperienceEditDraft) -> Unit,
) {
    var title by remember(record.id) { mutableStateOf(record.title) }
    var trigger by remember(record.id) { mutableStateOf(record.trigger) }
    var preconditions by remember(record.id) { mutableStateOf(record.preconditions.orEmpty()) }
    var verification by remember(record.id) { mutableStateOf(record.verification.orEmpty()) }
    var steps by remember(record.id) { mutableStateOf(record.steps.ifEmpty { listOf("") }) }
    var pitfalls by remember(record.id) { mutableStateOf(record.pitfalls) }
    var keywordsText by remember(record.id) { mutableStateOf(record.keywords.joinToString("，")) }
    var error by remember(record.id) { mutableStateOf<String?>(null) }

    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(title = "编辑经验卡")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ExperienceFieldLabel("标题")
            VaporTextField(
                value = title,
                onValueChange = {
                    title = it.take(30)
                    error = null
                },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "经验卡标题",
                singleLine = true,
            )

            ExperienceFieldLabel("触发条件", modifier = Modifier.padding(top = 4.dp))
            VaporTextField(
                value = trigger,
                onValueChange = {
                    trigger = it.take(240)
                    error = null
                },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "什么情况下该用这张卡",
                singleLine = false,
                minLines = 2,
                maxLines = 4,
            )

            ExperienceFieldLabel("前置条件（可选）", modifier = Modifier.padding(top = 4.dp))
            VaporTextField(
                value = preconditions,
                onValueChange = { preconditions = it.take(240) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "可选",
                singleLine = false,
                minLines = 1,
                maxLines = 3,
            )

            ExperienceFieldLabel("步骤（最多 8 步）", modifier = Modifier.padding(top = 4.dp))
            ExperienceLineEditor(
                items = steps,
                numbered = true,
                placeholder = "这一步要做什么",
                maxItems = 8,
                itemMaxChars = 160,
                addLabel = "+ 添加步骤",
                onChange = { index, value ->
                    steps = steps.toMutableList().also { it[index] = value }
                    error = null
                },
                onDelete = { index ->
                    steps = steps.toMutableList().also { it.removeAt(index) }.ifEmpty { listOf("") }
                },
                onAdd = { if (steps.size < 8) steps = steps + "" },
            )

            ExperienceFieldLabel("坑 / 注意事项（最多 6 条）", modifier = Modifier.padding(top = 4.dp))
            ExperienceLineEditor(
                items = pitfalls,
                numbered = false,
                placeholder = "容易踩的坑或注意事项",
                maxItems = 6,
                itemMaxChars = 140,
                addLabel = "+ 添加一条",
                onChange = { index, value ->
                    pitfalls = pitfalls.toMutableList().also { it[index] = value }
                },
                onDelete = { index ->
                    pitfalls = pitfalls.toMutableList().also { it.removeAt(index) }
                },
                onAdd = { if (pitfalls.size < 6) pitfalls = pitfalls + "" },
            )

            ExperienceFieldLabel("验证方式（可选）", modifier = Modifier.padding(top = 4.dp))
            VaporTextField(
                value = verification,
                onValueChange = { verification = it.take(240) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "怎么确认已经做成",
                singleLine = false,
                minLines = 1,
                maxLines = 3,
            )

            ExperienceFieldLabel("关键词（可选）", modifier = Modifier.padding(top = 4.dp))
            VaporTextField(
                value = keywordsText,
                onValueChange = { keywordsText = it.take(200) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "用逗号或空格分隔，用于检索匹配",
                singleLine = true,
            )

            error?.let { message ->
                VaporText(
                    text = message,
                    modifier = Modifier.padding(top = 2.dp),
                    style = VaporType.Caption,
                    color = VaporColors.Error,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    style = VaporButtonStyle.Ghost,
                )
                VaporButton(
                    text = "保存修改",
                    onClick = {
                        val cleanTitle = title.trim()
                        val cleanTrigger = trigger.trim()
                        val cleanSteps = steps.map { it.trim() }.filter { it.isNotEmpty() }
                        when {
                            cleanTitle.isEmpty() -> error = "标题不能为空"
                            cleanTrigger.isEmpty() -> error = "触发条件不能为空"
                            cleanSteps.isEmpty() -> error = "至少填写一个步骤"
                            else -> {
                                error = null
                                onSave(
                                    ExperienceEditDraft(
                                        title = cleanTitle,
                                        trigger = cleanTrigger,
                                        preconditions = preconditions.trim().takeIf { it.isNotEmpty() },
                                        steps = cleanSteps,
                                        pitfalls = pitfalls.map { it.trim() }.filter { it.isNotEmpty() },
                                        verification = verification.trim().takeIf { it.isNotEmpty() },
                                        keywords = parseExperienceKeywordInput(keywordsText),
                                    ),
                                )
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ExperienceFieldLabel(text: String, modifier: Modifier = Modifier) {
    VaporText(
        text = text,
        modifier = modifier.padding(start = 2.dp),
        style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
        color = VaporColors.OnSurfaceVariant,
    )
}

/** 可增删的一列输入框：步骤用编号圆点，坑用无编号行。 */
@Composable
private fun ExperienceLineEditor(
    items: List<String>,
    numbered: Boolean,
    placeholder: String,
    maxItems: Int,
    itemMaxChars: Int,
    addLabel: String,
    onChange: (Int, String) -> Unit,
    onDelete: (Int) -> Unit,
    onAdd: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEachIndexed { index, value ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (numbered) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(VaporColors.Primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        VaporText(
                            text = "${index + 1}",
                            style = VaporType.Caption.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp),
                            color = VaporColors.Primary,
                        )
                    }
                }
                VaporTextField(
                    value = value,
                    onValueChange = { onChange(index, it.take(itemMaxChars)) },
                    modifier = Modifier.weight(1f),
                    placeholder = placeholder,
                    singleLine = false,
                    minLines = 1,
                    maxLines = 3,
                )
                VaporIconButton(
                    icon = Icons.Outlined.Delete,
                    contentDescription = "删除这一条",
                    buttonSize = 36.dp,
                    iconSize = 18.dp,
                    tint = VaporColors.OnSurfaceVariant,
                    onClick = { onDelete(index) },
                )
            }
        }
        VaporTextButton(
            text = addLabel,
            onClick = onAdd,
            enabled = items.size < maxItems,
        )
    }
}

/** 关键词输入按中英文逗号、顿号、分号、井号与空白拆分（归一化交给 ExperienceBank）。 */
private fun parseExperienceKeywordInput(raw: String): List<String> =
    raw.split(Regex("[，,、;；#\\s]+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }