// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Note
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.knowledge.KnowledgeBaseInfo
import com.pencilcore.vapor.knowledge.KnowledgeHit
import com.pencilcore.vapor.knowledge.KnowledgeItemInfo
import com.pencilcore.vapor.knowledge.KnowledgeItemStatus
import com.pencilcore.vapor.knowledge.KnowledgeItemType
import com.pencilcore.vapor.knowledge.ScoreKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import studio.unl.vapor.knowledge.KbEntry
import studio.unl.vapor.knowledge.KnowledgeRepository
import studio.unl.vapor.knowledge.KnowledgeVault
import studio.unl.vapor.knowledge.TagKnowledgeStore
import studio.unl.vapor.knowledge.TagTemplate
import studio.unl.vapor.ui.components.LocalHomeTabActive
import studio.unl.vapor.ui.components.VaporBackButton
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporCard
import studio.unl.vapor.ui.components.VaporChevron
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporInputDialog
import studio.unl.vapor.ui.components.VaporItem
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporPageHost
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporLogoLoading
import studio.unl.vapor.ui.components.VaporLogoLoadingState
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

private val KnowledgeAccent: Color
    get() = VaporColors.CategoryBlue
private val KnowledgeAccentSoft: Color
    get() = KnowledgeAccent.copy(alpha = 0.15f)
private val KnowledgeNoteTone: Color
    get() = VaporColors.CategoryAmber
private val KnowledgeLinkTone: Color
    get() = VaporColors.CategoryGreen
private val KnowledgeDirTone: Color
    get() = VaporColors.CategoryViolet
private val KnowledgePinkTone: Color
    get() = VaporColors.CategoryPink
private val KnowledgeTones: List<Color>
    get() = listOf(KnowledgeAccent, KnowledgeLinkTone, KnowledgeNoteTone, KnowledgeDirTone, KnowledgePinkTone)

private enum class KnowledgeRoute { LIST, DETAIL, EDIT, SETTINGS, TAG, TAG_EDIT }

/**
 * 知识库（参考同类产品信息架构，按移动端重新设计）：
 * 知识库列表（卡片列表 + 新建）→ 详情（数据源入口：文件 / 笔记 / 链接 → 召回测试 → 资料表格）。
 * 新建 / 编辑配置 / 全局设置作为独立页面。
 *
 * 注意：「库」页签当前是「记忆库｜闪记｜知识库」，知识库页签用 [KnowledgeVaultUi]
 * （多知识库 + 知识条目增删改）；新建页「库」快捷面板只展示只读知识条目卡片 [VaultItemRow]。
 * 本页这套多库 / 嵌入配置 / 分块 / 标签 / 召回测试的完整管理模式不再挂入口，仅保留代码备查。
 * 知识库仓库、kb_* 工具、自动召回注入仍在使用。
 */
@Composable
fun KnowledgeSettingsPage(
    viewModel: ChatViewModel,
    repository: KnowledgeRepository,
    settings: KnowledgeSettings,
    onChange: (KnowledgeSettings) -> Unit,
    providers: List<ProviderProfile>,
    onBack: () -> Unit,
    /** 嵌入主界面分页时列表页不画自己的背景和顶栏。 */
    embedded: Boolean = false,
) {
    var route by remember { mutableStateOf(KnowledgeRoute.LIST) }
    var editBaseId by remember { mutableStateOf<String?>(null) }
    var selectedBaseId by remember { mutableStateOf<String?>(null) }
    var selectedTagId by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val tagStore = remember { KnowledgeVault.get(context) }
    // 返回时不清空 selectedBaseId / selectedTagId：转场退场动画期间子页还要用它们渲染内容。
    BackHandler(enabled = LocalHomeTabActive.current) {
        when (route) {
            KnowledgeRoute.LIST -> onBack()
            KnowledgeRoute.DETAIL -> route = KnowledgeRoute.LIST
            KnowledgeRoute.EDIT -> route = if (editBaseId != null) KnowledgeRoute.DETAIL else KnowledgeRoute.LIST
            KnowledgeRoute.SETTINGS -> route = KnowledgeRoute.LIST
            KnowledgeRoute.TAG -> route = KnowledgeRoute.LIST
            KnowledgeRoute.TAG_EDIT -> route = KnowledgeRoute.LIST
        }
    }
    // 列表 / 详情 / 编辑 / 设置 / 标签页之间统一走 VaporPageHost 滑动淡入淡出转场，方向按路由深度（枚举序号）判断。
    VaporPageHost(
        targetState = route,
        label = "knowledgeRoute",
        modifier = Modifier.fillMaxSize(),
        forward = { initial, target -> target.ordinal > initial.ordinal },
    ) { current ->
        when (current) {
            KnowledgeRoute.LIST -> KnowledgeListPage(
                embedded = embedded,
                repository = repository,
                tagStore = tagStore,
                onBack = onBack,
                onOpenBase = { id ->
                    selectedBaseId = id
                    route = KnowledgeRoute.DETAIL
                },
                onCreateBase = {
                    editBaseId = null
                    route = KnowledgeRoute.EDIT
                },
                onOpenSettings = { route = KnowledgeRoute.SETTINGS },
                onOpenTag = { id ->
                    selectedTagId = id
                    route = KnowledgeRoute.TAG
                },
                onCreateTag = { route = KnowledgeRoute.TAG_EDIT },
            )
            KnowledgeRoute.DETAIL -> KnowledgeDetailPage(
                repository = repository,
                baseId = selectedBaseId,
                embedded = embedded,
                onBack = { route = KnowledgeRoute.LIST },
                onEditBase = { id ->
                    editBaseId = id
                    route = KnowledgeRoute.EDIT
                },
                onBaseGone = { route = KnowledgeRoute.LIST },
            )
            KnowledgeRoute.EDIT -> KnowledgeEditPage(
                repository = repository,
                baseId = editBaseId,
                providers = providers,
                embedded = embedded,
                onBack = { route = if (editBaseId != null) KnowledgeRoute.DETAIL else KnowledgeRoute.LIST },
                onSaved = { id ->
                    selectedBaseId = id
                    route = KnowledgeRoute.DETAIL
                },
            )
            KnowledgeRoute.SETTINGS -> KnowledgeGlobalSettingsPage(
                repository = repository,
                settings = settings,
                onChange = onChange,
                embedded = embedded,
                onBack = { route = KnowledgeRoute.LIST },
            )
            KnowledgeRoute.TAG -> KnowledgeTagEntriesPage(
                store = tagStore,
                tagId = selectedTagId.orEmpty(),
                embedded = embedded,
                onBack = { route = KnowledgeRoute.LIST },
                onDeleted = { route = KnowledgeRoute.LIST },
            )
            KnowledgeRoute.TAG_EDIT -> KnowledgeTagEditorPage(
                store = tagStore,
                embedded = embedded,
                onBack = { route = KnowledgeRoute.LIST },
                onCreated = { tag ->
                    selectedTagId = tag.id
                    route = KnowledgeRoute.TAG
                },
            )
        }
    }
}

// ====================== 知识库列表页 ======================

/** 嵌入主界面分页时的内容级导航条：外层固定顶栏不动，子页在正文顶部给出返回与标题，避免双层顶栏。 */
@Composable
internal fun KnowledgeEmbeddedBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporBackButton(onClick = onBack)
        VaporText(
            text = title,
            modifier = Modifier.weight(1f).padding(start = 2.dp, end = 8.dp),
            style = VaporType.PageTitle,
            color = VaporColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            content = actions,
        )
    }
}

/** 知识库列表（资料库管理页，当前不再挂入口）：「记录」（按类型记录）+「资料库」两段；记录区另在「库 · 闪记」页签内复用 KnowledgeTagSummaryCard。 */
@Composable
private fun KnowledgeListPage(
    embedded: Boolean = false,
    repository: KnowledgeRepository,
    tagStore: TagKnowledgeStore,
    onBack: () -> Unit,
    onOpenBase: (String) -> Unit,
    onCreateBase: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTag: (String) -> Unit,
    onCreateTag: () -> Unit,
) {
    val revision by repository.revision.collectAsState()
    val tagRevision by tagStore.revision.collectAsState()
    var bases by remember { mutableStateOf<List<KnowledgeBaseInfo>?>(null) }
    var tags by remember { mutableStateOf<List<TagTemplate>>(emptyList()) }
    var tagEntries by remember { mutableStateOf<List<KbEntry>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var showCreateSheet by remember { mutableStateOf(false) }

    LaunchedEffect(revision) {
        bases = runCatching { repository.listAllBases() }.getOrDefault(emptyList())
    }
    LaunchedEffect(tagRevision) {
        tags = runCatching { tagStore.listTags() }.getOrDefault(emptyList())
        tagEntries = runCatching { tagStore.entries() }.getOrDefault(emptyList())
    }

    val needle = query.trim()
    val filteredTags = if (needle.isEmpty()) tags else tags.filter {
        it.name.contains(needle, ignoreCase = true) || it.description.contains(needle, ignoreCase = true)
    }
    val filtered = when {
        bases == null -> emptyList()
        needle.isEmpty() -> bases.orEmpty()
        else -> bases.orEmpty().filter {
            it.name.contains(needle, ignoreCase = true) || it.description.contains(needle, ignoreCase = true)
        }
    }

    BackHandler(enabled = LocalHomeTabActive.current) { onBack() }

    if (showCreateSheet) {
        KnowledgeCreateSheet(
            onDismiss = { showCreateSheet = false },
            onCreateBase = {
                showCreateSheet = false
                onCreateBase()
            },
            onCreateTag = {
                showCreateSheet = false
                onCreateTag()
            },
        )
    }

    VaporLazyPage(
        title = "知识库",
        onBack = onBack,
        largeTitle = !embedded,
        actions = {
            if (!embedded) {
                VaporIconButton(icon = VaporIcons.Settings, contentDescription = "知识库设置", onClick = onOpenSettings)
                VaporIconButton(icon = VaporIcons.Add, contentDescription = "新建", onClick = { showCreateSheet = true })
            }
        },
        contentPadding = if (embedded) {
            PaddingValues(horizontal = 20.dp)
        } else {
            vaporSettingsContentPadding(largeTitle = true)
        },
        verticalArrangement = Arrangement.spacedBy(2.dp),
        embedded = embedded,
    ) {
        item(key = "kb-search") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaporSearchField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    placeholder = "搜索记录和知识库",
                )
                if (embedded) {
                    VaporIconButton(icon = VaporIcons.Add, contentDescription = "新建", onClick = { showCreateSheet = true })
                    VaporIconButton(icon = VaporIcons.Settings, contentDescription = "知识库设置", onClick = onOpenSettings)
                }
            }
        }
        if (needle.isNotEmpty() && filteredTags.isEmpty() && filtered.isEmpty()) {
            item(key = "kb-no-match") {
                VaporEmptyState(
                    title = "没有匹配「$needle」的记录或资料库",
                    subtitle = "换个关键词，或点 ＋ 新建一个。",
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        } else {
            item(key = "tag-section-title") {
                VaporGroupTitle(
                    title = "记录",
                    aside = if (tags.isEmpty()) null else "${tags.size} 个",
                    ghost = VaporGhostIcons.Bolt,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (filteredTags.isEmpty()) {
                item(key = "tag-empty") {
                    VaporText(
                        text = if (needle.isEmpty()) {
                            "还没有记录。点右上角 ＋ 新建，或直接对 AI 说「我想记账」，它会帮你建好。"
                        } else {
                            "没有匹配「$needle」的记录"
                        },
                        modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 8.dp),
                        style = VaporType.Caption.copy(lineHeight = 18.sp),
                        color = VaporColors.TextTertiary,
                    )
                }
            }
            filteredTags.forEach { tag ->
                item(key = "tag-card-" + tag.id) {
                    val entries = tagEntries.filter { it.tagId == tag.id }
                    KnowledgeTagSummaryCard(tag = tag, entries = entries, onClick = { onOpenTag(tag.id) })
                }
            }
            item(key = "kb-section-title") {
                VaporGroupTitle(
                    title = "资料库",
                    aside = bases?.let { "${it.size} 个" },
                    ghost = VaporGhostIcons.FolderOpen,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            val all = bases
            if (all == null) {
                item(key = "kb-loading") {
                    VaporLogoLoadingState(modifier = Modifier.padding(top = 16.dp), verticalPadding = 32.dp)
                }
            } else if (all.isEmpty()) {
                // 资料库为空时只在整体没有任何内容且没在搜索时给一次引导，避免两段都堆空态。
                if (needle.isEmpty() && tags.isEmpty()) {
                    item(key = "kb-empty") {
                        VaporEmptyState(
                            title = "还没有知识库",
                            modifier = Modifier.padding(top = 12.dp),
                            action = { VaporButton(text = "新建知识库", onClick = onCreateBase, modifier = Modifier.fillMaxWidth()) },
                        )
                    }
                }
            } else {
                if (filtered.isEmpty()) {
                    item(key = "kb-no-match") {
                        VaporEmptyState(
                            title = "没有匹配「$needle」的记录或资料库",
                        )
                    }
                } else {
                    items(filtered.size, key = { index -> filtered[index].id }) { index ->
                        val base = filtered[index]
                        KnowledgeBaseCard(base = base, onClick = { onOpenBase(base.id) })
                    }
                }
            }
        }
    }
}

/** 知识库列表行：沿用记忆库 / 设置页的玻璃行卡片，不再画大块黑底与彩色独立大卡。 */
@Composable
private fun KnowledgeBaseCard(base: KnowledgeBaseInfo, onClick: () -> Unit) {
    val tone = KnowledgeTones[(base.id.hashCode() and Int.MAX_VALUE) % KnowledgeTones.size]
    VaporItem(
        modifier = Modifier.padding(bottom = 6.dp),
        onClick = onClick,
        twoLine = true,
    ) {
        val itemColors = colors
        Box(
            modifier = Modifier.size(40.dp).clip(VaporCorners.Soft).background(tone.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = VaporGhostIcons.FolderOpen,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = tone,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            VaporText(
                text = base.name,
                style = VaporType.ItemHeadline,
                color = itemColors.content,
                maxLines = 1,
            )
            if (base.activeCount > 0 || base.failedCount > 0) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (base.activeCount > 0) {
                        VaporText(
                            text = "处理中 ${base.activeCount}",
                            style = VaporType.Caption,
                            color = VaporColors.Warning,
                            maxLines = 1,
                        )
                    } else if (base.failedCount > 0) {
                        VaporText(
                            text = "失败 ${base.failedCount}",
                            style = VaporType.Caption,
                            color = VaporColors.Error,
                            maxLines = 1,
                        )
                    }
                }
            }
            if (base.activeCount > 0 && base.itemCount > 0) {
                val fraction = (base.completedCount.toFloat() / base.itemCount).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(2.dp).background(VaporColors.SurfaceContainerHighest),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(fraction).height(2.dp).background(tone),
                    )
                }
            }
        }
        VaporChevron(color = itemColors.trailing)
    }
}

// ====================== 知识库详情页 ======================

/** 知识库详情：库头部 + 数据源入口（文件 / 笔记 / 链接）+ 召回测试 + 资料表格（支持批量管理）。 */
@Composable
private fun KnowledgeDetailPage(
    repository: KnowledgeRepository,
    baseId: String?,
    embedded: Boolean = false,
    onBack: () -> Unit,
    onEditBase: (String) -> Unit,
    onBaseGone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val revision by repository.revision.collectAsState()
    var bases by remember { mutableStateOf<List<KnowledgeBaseInfo>?>(null) }
    var items by remember(baseId) { mutableStateOf<List<KnowledgeItemInfo>>(emptyList()) }
    var itemQuery by remember(baseId) { mutableStateOf("") }
    var statusFilter by remember(baseId) { mutableStateOf(0) }
    var notice by remember(baseId) { mutableStateOf<String?>(null) }
    var noteEditorOpen by remember { mutableStateOf(false) }
    var urlDialogOpen by remember { mutableStateOf(false) }
    var actionItem by remember { mutableStateOf<KnowledgeItemInfo?>(null) }
    var previewItem by remember { mutableStateOf<KnowledgeItemInfo?>(null) }
    var previewText by remember { mutableStateOf<String?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    var pendingDeleteItem by remember { mutableStateOf<KnowledgeItemInfo?>(null) }
    var confirmDeleteBase by remember { mutableStateOf(false) }
    var baseMenuOpen by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var hits by remember(baseId) { mutableStateOf<List<KnowledgeHit>?>(null) }
    var searchedQuery by remember(baseId) { mutableStateOf("") }
    var searchError by remember(baseId) { mutableStateOf<String?>(null) }
    var selectionMode by remember(baseId) { mutableStateOf(false) }
    var selectedIds by remember(baseId) { mutableStateOf<Set<String>>(emptySet()) }
    var pendingBatchDelete by remember { mutableStateOf(false) }

    LaunchedEffect(revision) {
        bases = runCatching { repository.listAllBases() }.getOrDefault(emptyList())
    }
    LaunchedEffect(bases, baseId) {
        val all = bases
        if (all != null && baseId != null && all.none { it.id == baseId }) onBaseGone()
    }
    LaunchedEffect(baseId, revision) {
        val id = baseId
        items = if (id == null) emptyList() else runCatching { repository.listItems(id) }.getOrDefault(emptyList())
    }
    LaunchedEffect(previewItem?.id) {
        val target = previewItem
        if (target == null) {
            previewText = null
            previewLoading = false
            return@LaunchedEffect
        }
        previewLoading = true
        previewText = runCatching { repository.documentText(target.id) }.getOrNull()
        previewLoading = false
    }

    BackHandler(enabled = LocalHomeTabActive.current) {
        if (selectionMode) {
            selectionMode = false
            selectedIds = emptySet()
        } else if (hits != null) {
            hits = null
            searchError = null
        } else {
            onBack()
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null && baseId != null) {
            scope.launch {
                runCatching { repository.importFile(baseId, uri) }
                    .onSuccess { notice = "已加入资料队列，正在后台解析与索引" }
                    .onFailure { notice = it.message ?: "导入文件失败" }
            }
        }
    }

    val current = bases?.firstOrNull { it.id == baseId }
    if (bases == null) {
        VaporLazyPage(
            title = "知识库",
            onBack = if (embedded) null else onBack,
            contentPadding = vaporSettingsContentPadding(),
            embedded = embedded,
        ) {
            if (embedded) item(key = "detail-bar") { KnowledgeEmbeddedBar(title = "知识库", onBack = onBack) }
            item { VaporLogoLoadingState() }
        }
        return
    }
    if (current == null) {
        VaporLazyPage(
            title = "知识库",
            onBack = if (embedded) null else onBack,
            contentPadding = vaporSettingsContentPadding(),
            embedded = embedded,
        ) {
            if (embedded) item(key = "detail-bar") { KnowledgeEmbeddedBar(title = "知识库", onBack = onBack) }
            item { VaporEmptyState("知识库不存在或已删除", modifier = Modifier.padding(top = 24.dp)) }
        }
        return
    }

    val runRetrieval: () -> Unit = {
        val q = itemQuery.trim()
        if (q.isNotEmpty() && !searching) {
            scope.launch {
                searching = true
                searchError = null
                runCatching { repository.search(listOf(current.id), q, 0) }
                    .onSuccess {
                        hits = it
                        searchedQuery = q
                    }
                    .onFailure {
                        hits = emptyList()
                        searchedQuery = q
                        searchError = it.message ?: "检索失败"
                    }
                searching = false
            }
        }
    }

    val q = itemQuery.trim()
    val filteredItems = items.filter { item ->
        val matchQuery = q.isEmpty() || item.title.contains(q, ignoreCase = true)
        val matchStatus = when (statusFilter) {
            1 -> item.status == KnowledgeItemStatus.COMPLETED
            2 -> item.status.isActive
            3 -> item.status == KnowledgeItemStatus.FAILED
            else -> true
        }
        matchQuery && matchStatus
    }
    val selectedInItems = items.filter { it.id in selectedIds }
    val completed = items.count { it.status == KnowledgeItemStatus.COMPLETED }
    val activeCount = items.count { it.status.isActive }
    val failed = items.count { it.status == KnowledgeItemStatus.FAILED }

    VaporLazyPage(
        title = current.name,
        onBack = if (embedded) null else onBack,
        actions = {
            if (!embedded) {
                VaporIconButton(icon = VaporGhostIcons.Edit, contentDescription = "编辑知识库", onClick = { onEditBase(current.id) })
                VaporIconButton(icon = VaporIcons.More, contentDescription = "更多操作", onClick = { baseMenuOpen = true })
            }
        },
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(0.dp),
        embedded = embedded,
    ) {
        if (embedded) {
            item(key = "detail-bar") {
                KnowledgeEmbeddedBar(
                    title = current.name,
                    onBack = onBack,
                    actions = {
                        VaporIconButton(icon = VaporGhostIcons.Edit, contentDescription = "编辑知识库", onClick = { onEditBase(current.id) })
                        VaporIconButton(icon = VaporIcons.More, contentDescription = "更多操作", onClick = { baseMenuOpen = true })
                    },
                )
            }
        }
        item(key = "base-header") {
            KnowledgeBaseHeader(current)
        }

        notice?.let { message ->
            item(key = "detail-notice") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.SurfaceContainerHigh)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VaporText(
                        text = message,
                        modifier = Modifier.weight(1f),
                        style = VaporType.Caption,
                        color = VaporColors.OnSurfaceVariant,
                    )
                    VaporText(
                        text = "知道了",
                        modifier = Modifier
                            .padding(start = 10.dp)
                            .vaporClickable(rememberVaporInteractionSource()) { notice = null },
                        style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
                        color = VaporColors.Primary,
                    )
                }
            }
        }

        item(key = "source-tiles") {
            KnowledgeSourceTiles(
                onImportFile = { runCatching { filePicker.launch(arrayOf("*/*")) } },
                onAddNote = { noteEditorOpen = true },
                onAddLink = { urlDialogOpen = true },
            )
        }

        item(key = "detail-search") {
            VaporSearchField(
                value = itemQuery,
                onValueChange = { value ->
                    itemQuery = value
                    if (hits != null || searchError != null) {
                        hits = null
                        searchError = null
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                placeholder = "搜索资料，或输入问题做召回测试",
            )
        }

        val results = hits
        if (results != null) {
            // ---------- 召回测试结果 ----------
            item(key = "recall-header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        VaporText(
                            text = if (searching) "召回测试 · 检索中…" else "召回测试 · 命中 ${results.size} 条",
                            style = VaporType.GroupTitle,
                            color = VaporColors.OnSurface,
                        )
                        VaporText(
                            text = "「${searchedQuery}」",
                            style = VaporType.Caption,
                            color = VaporColors.OnSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    VaporTextButton(
                        text = "退出",
                        onClick = {
                            hits = null
                            searchError = null
                            itemQuery = ""
                        },
                    )
                }
            }
            item(key = "recall-meta") {
                VaporText(
                    text = buildString {
                        append("${current.retrievalModeLabel}检索 · topK ${current.documentCount}")
                        if (current.threshold != null) append(" · 阈值 ${String.format(Locale.US, "%.2f", current.threshold)}")
                    },
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            if (searchError != null) {
                item(key = "recall-error") {
                    VaporText(
                        text = searchError.orEmpty(),
                        style = VaporType.Caption,
                        color = VaporColors.Error,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
            } else if (results.isEmpty()) {
                item(key = "recall-empty") {
                    VaporEmptyState(
                        title = "没有命中",
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            } else {
                items(count = results.size, key = { index -> "hit-${results[index].chunkId}-$index" }) { index ->
                    KnowledgeRecallHitCard(results[index])
                }
            }
        } else if (items.isEmpty()) {
            // ---------- 空资料：虚线投放区 ----------
            item(key = "items-empty") {
                KnowledgeEmptyDropZone()
            }
        } else {
            // ---------- 浏览资料 ----------
            if (q.isNotEmpty()) {
                item(key = "recall-entry") {
                    KnowledgeRecallEntry(
                        query = q,
                        enabled = !searching,
                        onClick = { runRetrieval() },
                    )
                }
            }
            if (activeCount > 0 || failed > 0) {
                item(key = "items-filters") {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VaporChip(text = "全部 ${items.size}", selected = statusFilter == 0, onClick = { statusFilter = 0 }, small = true)
                        VaporChip(text = "已完成 $completed", selected = statusFilter == 1, onClick = { statusFilter = 1 }, small = true)
                        if (activeCount > 0) {
                            VaporChip(text = "处理中 $activeCount", selected = statusFilter == 2, onClick = { statusFilter = 2 }, small = true)
                        }
                        if (failed > 0) {
                            VaporChip(text = "失败 $failed", selected = statusFilter == 3, onClick = { statusFilter = 3 }, small = true)
                        }
                    }
                }
            }
            item(key = "items-head") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VaporText(
                        text = if (q.isEmpty()) "资料" else "筛选结果",
                        style = VaporType.GroupTitle,
                        color = VaporColors.OnSurface,
                    )
                    VaporText(
                        text = if (q.isEmpty()) "${filteredItems.size}" else "${filteredItems.size} / ${items.size}",
                        modifier = Modifier.padding(start = 8.dp).weight(1f),
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                    )
                    if (items.size > 1 && !selectionMode) {
                        VaporTextButton(
                            text = "批量管理",
                            onClick = {
                                selectionMode = true
                                selectedIds = emptySet()
                            },
                        )
                    }
                }
            }
            if (selectionMode) {
                item(key = "selection-bar") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .clip(VaporCorners.Soft)
                            .background(VaporColors.SurfaceContainerHigh)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            VaporText(
                                text = "已选 ${selectedInItems.size} / ${items.size}",
                                modifier = Modifier.weight(1f),
                                style = VaporType.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = VaporColors.OnSurface,
                            )
                            VaporTextButton(
                                text = if (selectedInItems.size == items.size) "取消全选" else "全选",
                                onClick = {
                                    selectedIds = if (selectedInItems.size == items.size) emptySet() else items.map { it.id }.toSet()
                                },
                            )
                            VaporTextButton(
                                text = "完成",
                                onClick = {
                                    selectionMode = false
                                    selectedIds = emptySet()
                                },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VaporButton(
                                text = "重新索引",
                                onClick = {
                                    val ids = selectedInItems.map { it.id }
                                    if (ids.isNotEmpty()) {
                                        scope.launch {
                                            ids.forEach { id -> runCatching { repository.reindexItem(id) } }
                                            selectionMode = false
                                            selectedIds = emptySet()
                                            notice = "已提交 ${ids.size} 份资料重新索引"
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                enabled = selectedInItems.isNotEmpty(),
                                style = VaporButtonStyle.Ghost,
                            )
                            VaporButton(
                                text = "删除",
                                onClick = { pendingBatchDelete = true },
                                modifier = Modifier.weight(1f),
                                enabled = selectedInItems.isNotEmpty(),
                                style = VaporButtonStyle.Danger,
                            )
                        }
                    }
                }
            }
            if (filteredItems.isEmpty()) {
                item(key = "items-nomatch") {
                    VaporEmptyState(
                        title = "没有匹配的资料",
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            } else {
                item(key = "items-list") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(VaporCorners.Soft)
                            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft),
                    ) {
                        filteredItems.forEachIndexed { index, item ->
                            if (index > 0) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 58.dp)
                                        .height(1.dp)
                                        .background(VaporColors.Hairline),
                                )
                            }
                            KnowledgeItemRow(
                                item = item,
                                selectionMode = selectionMode,
                                selected = item.id in selectedIds,
                                onClick = { previewItem = item },
                                onToggleSelect = {
                                    selectedIds = if (item.id in selectedIds) selectedIds - item.id else selectedIds + item.id
                                },
                                onMore = { actionItem = item },
                            )
                        }
                    }
                }
                item(key = "items-hint") {
                }
            }
        }
    }

    if (baseMenuOpen) {
        KnowledgeBaseMenuSheet(
            base = current,
            busy = false,
            onDismiss = { baseMenuOpen = false },
            onEdit = {
                baseMenuOpen = false
                onEditBase(current.id)
            },
            onReindexAll = {
                baseMenuOpen = false
                val ids = items.filter { !it.status.isActive }.map { it.id }
                if (ids.isNotEmpty()) {
                    scope.launch {
                        ids.forEach { id -> runCatching { repository.reindexItem(id) } }
                        notice = "已提交 ${ids.size} 份资料重新索引"
                    }
                }
            },
            onDelete = {
                baseMenuOpen = false
                confirmDeleteBase = true
            },
        )
    }
    if (noteEditorOpen) {
        KnowledgeNoteEditorSheet(
            onDismiss = { noteEditorOpen = false },
            onSave = { title, content ->
                noteEditorOpen = false
                scope.launch {
                    runCatching { repository.addNote(current.id, title, content) }
                        .onFailure { notice = it.message ?: "添加笔记失败" }
                }
            },
        )
    }
    if (urlDialogOpen) {
        VaporInputDialog(
            title = "添加网页链接",
            initialValue = "",
            confirmText = "导入",
            placeholder = "https://example.com/article",
            onConfirm = { url ->
                urlDialogOpen = false
                val clean = url.trim()
                if (clean.isNotEmpty()) {
                    scope.launch {
                        runCatching { repository.addUrl(current.id, clean) }
                            .onFailure { notice = it.message ?: "添加链接失败" }
                    }
                }
            },
            onDismiss = { urlDialogOpen = false },
        )
    }
    actionItem?.let { target ->
        KnowledgeItemActionSheet(
            item = target,
            onDismiss = { actionItem = null },
            onPreview = {
                actionItem = null
                previewItem = target
            },
            onReindex = {
                actionItem = null
                scope.launch {
                    runCatching { repository.reindexItem(target.id) }
                        .onFailure { notice = it.message ?: "重新索引失败" }
                }
            },
            onDelete = {
                actionItem = null
                pendingDeleteItem = target
            },
        )
    }
    previewItem?.let { target ->
        KnowledgeItemPreviewSheet(
            item = target,
            text = previewText,
            loading = previewLoading,
            onDismiss = { previewItem = null },
        )
    }
    pendingDeleteItem?.let { target ->
        VaporConfirmDialog(
            title = "删除资料",
            message = "将删除「${target.title}」及其分块与向量记录，无法恢复。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                pendingDeleteItem = null
                scope.launch {
                    runCatching { repository.deleteItem(target.id) }
                        .onFailure { notice = it.message ?: "删除失败" }
                }
            },
            onDismiss = { pendingDeleteItem = null },
        )
    }
    if (pendingBatchDelete) {
        val ids = selectedInItems.map { it.id }
        VaporConfirmDialog(
            title = "删除所选资料",
            message = "将删除所选的 ${ids.size} 份资料及其分块与向量记录，无法恢复。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                pendingBatchDelete = false
                scope.launch {
                    ids.forEach { id -> runCatching { repository.deleteItem(id) } }
                    selectedIds = emptySet()
                    selectionMode = false
                }
            },
            onDismiss = { pendingBatchDelete = false },
        )
    }
    if (confirmDeleteBase) {
        VaporConfirmDialog(
            title = "删除知识库",
            message = "将删除「${current.name}」及全部 ${items.size} 份资料与索引，无法恢复。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                confirmDeleteBase = false
                scope.launch {
                    runCatching { repository.deleteBase(current.id) }
                        .onSuccess { onBack() }
                        .onFailure { notice = it.message ?: "删除失败" }
                }
            },
            onDismiss = { confirmDeleteBase = false },
        )
    }
}

/** 库头部：描述 + 资料统计 + 处理进度 + 检索配置一行摘要。 */
@Composable
private fun KnowledgeBaseHeader(base: KnowledgeBaseInfo) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (base.description.isNotBlank()) {
            VaporText(
                text = base.description,
                style = VaporType.BodySmall,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 2,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(
                text = "${base.itemCount} 份资料",
                style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
                color = VaporColors.OnSurface,
            )
            if (base.completedCount > 0) {
                VaporText(
                    text = "已完成 ${base.completedCount}",
                    style = VaporType.Caption,
                    color = VaporColors.Success,
                )
            }
            if (base.activeCount > 0) {
                VaporText(
                    text = "处理中 ${base.activeCount}",
                    style = VaporType.Caption,
                    color = VaporColors.Warning,
                )
            }
            if (base.failedCount > 0) {
                VaporText(
                    text = "失败 ${base.failedCount}",
                    style = VaporType.Caption,
                    color = VaporColors.Error,
                )
            }
        }
        if (base.activeCount > 0 && base.itemCount > 0) {
            val fraction = (base.completedCount.toFloat() / base.itemCount).coerceIn(0f, 1f)
            Box(
                modifier = Modifier.fillMaxWidth().height(2.dp).background(VaporColors.SurfaceContainerHighest),
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth(fraction).height(2.dp).background(KnowledgeAccent),
                )
            }
        }
        VaporText(
            text = "${base.retrievalModeLabel}检索 · topK ${base.documentCount} · 分块 ${base.chunkSize}/${base.chunkOverlap}" +
                if (base.threshold != null) " · 阈值 ${String.format(Locale.US, "%.2f", base.threshold)}" else "",
            style = VaporType.Caption,
            color = VaporColors.TextTertiary,
            maxLines = 1,
        )
    }
}

/** Knowledge source entrances: file / note / link cards in one row, sharing the VaporUI card surface. */
@Composable
private fun KnowledgeSourceTiles(
    onImportFile: () -> Unit,
    onAddNote: () -> Unit,
    onAddLink: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        KnowledgeSourceTile(
            icon = Icons.Outlined.Description,
            label = "文件",
            hint = "导入文档",
            tone = KnowledgeAccent,
            modifier = Modifier.weight(1f),
            onClick = onImportFile,
        )
        KnowledgeSourceTile(
            icon = Icons.Outlined.Note,
            label = "笔记",
            hint = "写一段文字",
            tone = KnowledgeNoteTone,
            modifier = Modifier.weight(1f),
            onClick = onAddNote,
        )
        KnowledgeSourceTile(
            icon = VaporGhostIcons.Link,
            label = "链接",
            hint = "抓取网页",
            tone = KnowledgeLinkTone,
            modifier = Modifier.weight(1f),
            onClick = onAddLink,
        )
    }
}

@Composable
private fun KnowledgeSourceTile(
    icon: ImageVector,
    label: String,
    hint: String,
    tone: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Column(
        modifier = modifier
            .height(98.dp)
            .clip(VaporCorners.Soft)
            .background(VaporColors.GlassSurfaceSoft).border(1.dp, VaporColors.GlassBorder, VaporCorners.Soft)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Box(
            modifier = Modifier.size(32.dp).clip(VaporCorners.Soft).background(tone.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(icon, null, Modifier.size(18.dp), tone)
        }
        Spacer(Modifier.height(4.dp))
        VaporText(
            text = label,
            style = VaporType.BodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
        VaporText(
            text = hint,
            style = VaporType.Caption,
            color = VaporColors.TextTertiary,
            maxLines = 1,
        )
    }
}

/** 输入问题后出现的召回测试入口。 */
@Composable
private fun KnowledgeRecallEntry(
    query: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(VaporCorners.Soft)
            .background(KnowledgeAccentSoft)
            .vaporClickable(interaction, enabled, onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        VaporIcon(VaporIcons.Search, null, Modifier.size(18.dp), KnowledgeAccent)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            VaporText(
                text = "在知识库中检索「${query.take(28)}」",
                style = VaporType.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
        }
        VaporText(
            text = "召回",
            style = VaporType.Caption.copy(fontWeight = FontWeight.Bold),
            color = KnowledgeAccent,
        )
    }
}

/** 空资料时的虚线投放区（参考同类产品的拖拽上传交互）。 */
@Composable
private fun KnowledgeEmptyDropZone() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(
                    color = VaporColors.OutlineVariant,
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                    ),
                )
            }
            .padding(horizontal = 16.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier.size(44.dp).clip(VaporCorners.Soft).background(KnowledgeAccentSoft),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(Icons.Outlined.Description, null, Modifier.size(22.dp), KnowledgeAccent)
        }
        VaporText("还没有资料", style = VaporType.ItemHeadline, color = VaporColors.OnSurface)
        VaporText(
            text = "支持 txt / md / docx 等，≤ 20MB",
            style = VaporType.BodySmall,
            color = VaporColors.OnSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** 资料行：类型图标 / 复选框 + 标题 + 类型·分块·时间 + 状态 + 更多（参考同类产品的表格行布局）。 */
@Composable
private fun KnowledgeItemRow(
    item: KnowledgeItemInfo,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onToggleSelect: () -> Unit,
    onMore: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (selected) KnowledgeAccentSoft else Color.Transparent)
            .vaporClickable(interaction, true) { if (selectionMode) onToggleSelect() else onClick() }
            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (selectionMode) {
            KnowledgeCheckbox(checked = selected)
        } else {
            val tone = knowledgeTypeTone(item.type)
            Box(
                modifier = Modifier.size(36.dp).clip(VaporCorners.Soft).background(tone.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = knowledgeItemTypeIcon(item.type),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = tone,
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            VaporText(
                text = item.title,
                style = VaporType.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
            val meta = buildList {
                add(knowledgeItemTypeLabel(item.type))
                if (item.chunkCount > 0) add("${item.chunkCount} 分块")
                knowledgeShortTime(item.updatedAt).takeIf { it.isNotBlank() }?.let { add(it) }
            }.joinToString(" · ")
            VaporText(
                text = meta,
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
            if (item.status == KnowledgeItemStatus.FAILED && !item.error.isNullOrBlank()) {
                VaporText(
                    text = item.error.orEmpty().take(60),
                    style = VaporType.Caption,
                    color = VaporColors.Error,
                    maxLines = 1,
                )
            }
        }
        KnowledgeStatusBadge(item.status)
        if (!selectionMode) {
            VaporIconButton(
                icon = VaporIcons.More,
                contentDescription = VaporI18n.localize("更多操作"),
                onClick = onMore,
                tint = VaporColors.OnSurfaceVariant,
                buttonSize = 36.dp,
                iconSize = 18.dp,
            )
        }
    }
}

@Composable
private fun KnowledgeCheckbox(checked: Boolean) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(VaporCorners.Soft)
            .background(if (checked) KnowledgeAccent else Color.Transparent)
            .border(1.5.dp, if (checked) KnowledgeAccent else VaporColors.Outline, VaporCorners.Soft),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            VaporIcon(
                imageVector = VaporIcons.Check,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = Color.White,
            )
        }
    }
}

private fun knowledgeItemTypeIcon(type: KnowledgeItemType): ImageVector = when (type) {
    KnowledgeItemType.NOTE -> Icons.Outlined.Note
    KnowledgeItemType.URL -> VaporGhostIcons.Link
    KnowledgeItemType.DIRECTORY -> VaporGhostIcons.Folder
    else -> Icons.Outlined.Description
}

private fun knowledgeTypeTone(type: KnowledgeItemType): Color = when (type) {
    KnowledgeItemType.NOTE -> KnowledgeNoteTone
    KnowledgeItemType.URL -> KnowledgeLinkTone
    KnowledgeItemType.DIRECTORY -> KnowledgeDirTone
    else -> KnowledgeAccent
}

private fun knowledgeShortTime(millis: Long): String =
    if (millis <= 0L) "" else SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))

@Composable
private fun KnowledgeStatusBadge(status: KnowledgeItemStatus) {
    val color = when (status) {
        KnowledgeItemStatus.COMPLETED -> VaporColors.Success
        KnowledgeItemStatus.FAILED -> VaporColors.Error
        KnowledgeItemStatus.DELETING -> VaporColors.OnSurfaceVariant
        else -> VaporColors.Warning
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(modifier = Modifier.size(6.dp).background(color))
        VaporText(
            text = knowledgeItemStatusLabel(status),
            style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
            color = color,
            maxLines = 1,
        )
    }
}

/** 召回测试命中的单个分块卡片：排名徽标、标题、分数、片段与来源。 */
@Composable
private fun KnowledgeRecallHitCard(hit: KnowledgeHit) {
    VaporCard(
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        contentPadding = PaddingValues(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier.size(24.dp).clip(VaporCorners.Soft).background(KnowledgeAccentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    VaporText(
                        text = "#${hit.rank}",
                        style = VaporType.Caption.copy(fontWeight = FontWeight.Bold),
                        color = KnowledgeAccent,
                        maxLines = 1,
                    )
                }
                VaporText(
                    text = hit.title,
                    style = VaporType.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                Box(
                    modifier = Modifier.clip(VaporCorners.Soft).background(KnowledgeAccentSoft).padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    VaporText(
                        text = String.format(Locale.US, "%.3f", hit.score),
                        style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                        color = KnowledgeAccent,
                        maxLines = 1,
                    )
                }
            }
            VaporText(
                text = hit.content,
                style = VaporType.BodySmall,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 6,
            )
            VaporText(
                text = "${hit.source.take(48)} · 分块 #${hit.unitIndex + 1} · ${if (hit.scoreKind == ScoreKind.RANKING) "排序分" else "相关度"}",
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

// ====================== 弹层 ======================

/** 「＋」弹出的新建选择：新建知识库 / 新建记录。 */
@Composable
private fun KnowledgeCreateSheet(
    onDismiss: () -> Unit,
    onCreateBase: () -> Unit,
    onCreateTag: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporText("新建", style = VaporType.ItemHeadline)
            KnowledgeSheetOption(
                icon = VaporGhostIcons.FolderOpen,
                title = "新建知识库",
                onClick = onCreateBase,
            )
            KnowledgeSheetOption(
                icon = VaporIcons.Tag,
                title = "新建记录",
                onClick = onCreateTag,
            )
            VaporButton(
                text = "取消",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                style = VaporButtonStyle.Ghost,
            )
        }
    }
}

@Composable
private fun KnowledgeBaseMenuSheet(
    base: KnowledgeBaseInfo,
    busy: Boolean,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onReindexAll: () -> Unit,
    onDelete: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporText(base.name, style = VaporType.ItemHeadline, maxLines = 2)
            KnowledgeSheetOption(
                icon = VaporIcons.Orchestration,
                title = "知识库设置",
                onClick = onEdit,
            )
            KnowledgeSheetOption(
                icon = VaporGhostIcons.Refresh,
                title = "重新索引全部资料",
                enabled = !busy && base.itemCount > 0,
                onClick = onReindexAll,
            )
            KnowledgeSheetOption(
                icon = Icons.Outlined.Delete,
                title = "删除知识库",
                danger = true,
                onClick = onDelete,
            )
            VaporButton(
                text = "取消",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                style = VaporButtonStyle.Ghost,
            )
        }
    }
}

@Composable
private fun KnowledgeSheetOption(
    icon: ImageVector,
    title: String,
    danger: Boolean = false,
    enabled: Boolean = true,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val tint = if (danger) VaporColors.Error else KnowledgeAccent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .vaporClickable(interaction, enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 11.dp)
            .then(if (enabled) Modifier else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(VaporCorners.Soft)
                .background(if (danger) VaporColors.Error.copy(alpha = 0.15f) else KnowledgeAccentSoft),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(imageVector = icon, contentDescription = null, modifier = Modifier.size(19.dp), tint = tint)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            VaporText(
                title,
                style = VaporType.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (danger) VaporColors.Error else VaporColors.OnSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                VaporText(
                    subtitle,
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun KnowledgeItemActionSheet(
    item: KnowledgeItemInfo,
    onDismiss: () -> Unit,
    onPreview: () -> Unit,
    onReindex: () -> Unit,
    onDelete: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporText(item.title, style = VaporType.ItemHeadline, maxLines = 2)
            VaporText(
                text = "${knowledgeItemTypeLabel(item.type)} · ${knowledgeStatusSummary(item.status, item.error)} · ${item.chunkCount} 个分块",
                style = VaporType.Caption,
                color = if (item.status == KnowledgeItemStatus.FAILED) VaporColors.Error else VaporColors.OnSurfaceVariant,
            )
            KnowledgeSheetOption(
                icon = Icons.Outlined.Description,
                title = "查看内容",
                onClick = onPreview,
            )
            KnowledgeSheetOption(
                icon = VaporGhostIcons.Refresh,
                title = if (item.status.isActive) "正在建立索引…" else "重新索引",
                enabled = !item.status.isActive,
                onClick = onReindex,
            )
            KnowledgeSheetOption(
                icon = Icons.Outlined.Delete,
                title = "删除资料",
                danger = true,
                onClick = onDelete,
            )
            VaporButton(
                text = "取消",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                style = VaporButtonStyle.Ghost,
            )
        }
    }
}

@Composable
private fun KnowledgeItemPreviewSheet(
    item: KnowledgeItemInfo,
    text: String?,
    loading: Boolean,
    onDismiss: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(item.title, style = VaporType.ItemHeadline, maxLines = 2)
            VaporText(
                text = "${knowledgeItemTypeLabel(item.type)} · ${knowledgeStatusSummary(item.status, item.error)} · ${item.chunkCount} 个分块",
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(VaporColors.Hairline))
            when {
                loading -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporLogoLoading(size = 20.dp, tint = VaporColors.OnSurfaceVariant)
                    VaporText("加载中…", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                }
                text == null -> VaporText(
                    "暂无可预览文本",
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurfaceVariant,
                )
                else -> Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    val preview = if (text.length > 4000) text.take(4000) + "\n\n…（仅预览前 4000 字，共 ${text.length} 字）" else text
                    VaporText(preview, style = VaporType.BodySmall, color = VaporColors.OnSurface)
                }
            }
            VaporButton(
                text = "关闭",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                style = VaporButtonStyle.Ghost,
            )
        }
    }
}