// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Note
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.data.KnowledgeChunkEntity
import com.pencilcore.vapor.knowledge.KnowledgeBaseInfo
import com.pencilcore.vapor.knowledge.KnowledgeHit
import com.pencilcore.vapor.knowledge.KnowledgeItemInfo
import com.pencilcore.vapor.knowledge.KnowledgeItemStatus
import com.pencilcore.vapor.knowledge.KnowledgeItemType
import studio.unl.vapor.knowledge.KnowledgeRepository
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import studio.unl.vapor.ui.components.InlineNoticeTone
import studio.unl.vapor.ui.components.LocalEmbeddedTopExtra
import studio.unl.vapor.ui.components.LocalHomeTabActive
import studio.unl.vapor.ui.components.VaporInlineNotice
import studio.unl.vapor.ui.components.VaporRangeSelectHost
import studio.unl.vapor.ui.components.VaporRangeSelectState
import studio.unl.vapor.ui.components.rangePickTap
import studio.unl.vapor.ui.components.rangeSelectionIndices
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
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
import studio.unl.vapor.ui.components.VaporLogoLoading
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporSwitchRow
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType

private val VaultAccent: Color get() = VaporColors.CategoryBlue
private val VaultNoteTone: Color get() = VaporColors.CategoryAmber
private val VaultFileTone: Color get() = VaporColors.CategoryBlue
private val VaultLinkTone: Color get() = VaporColors.CategoryGreen

/**
 * 知识库（「库」页第三个页签；新建页「库」快捷面板不直接复用本内容，只复用只读条目卡片 [VaultItemRow]）：
 * 简化机制：只有一份知识库（[KnowledgeRepository.vaultBase] / [KnowledgeRepository.defaultBaseId]），
 * 页面只放「资料」——笔记、导入的文件、网页链接；记录（kb_entry）不在本页显示，统一在「库 → 闪记 → 记录」。
 * 版式与「闪记」页签同款，切换页签时搜索框与第一个分组标题都在同一高度：
 * - 首行搜索行：按标题 + 正文摘要过滤资料；右侧 ＋ 添加资料、⚙ 知识库设置。
 * - 一行开关「对话时自动参考」：聊天的时是否自动参考这里的资料。
 * - 「资料」分组：右侧条数；下面一行类型筛选胶囊（全部 / 笔记 / 文件 / 链接，带计数）+ 最右「管理」（批量选择）。
 *   卡片为类型徽标 + 标题（最多 2 行）+ 摘要（最多 2 行）+ 类型 / 时间；只有整理中 / 失败才显示状态胶囊。
 * - 点卡片打开详情：全文阅读（原文 / 分段切换）、来源、字数 / 更新时间；底部常显 编辑（仅笔记）/ 重命名 / 重新整理 / 删除。
 * - 搜索框输入关键词只做标题 + 摘要过滤；「语义找一找」文字按钮走真实混合检索（查找测试）。
 * - ⚙ 知识库设置：嵌入模型（向量 + 关键词混合检索，未配置时纯关键词）、每轮自动召回、召回数量、相关度阈值与重新整理全部。
 */
@Composable
internal fun KnowledgeVaultScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
) {
    BackHandler(enabled = LocalHomeTabActive.current) { onBack() }
    // 连选状态宿主：页面内容在 SideEffect 里写入当前连选状态，VaporLazyPage 据此绘制左下角「从这里选择到…」按钮。
    val rangeSelectHost = remember { VaporRangeSelectHost() }
    VaporLazyPage(
        title = "知识库",
        onBack = onBack,
        embedded = true,
        contentPadding = PaddingValues(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        showToTop = true,
        rangeSelectHost = rangeSelectHost,
    ) {
        item(key = "knowledge-vault") {
            KnowledgeVaultContent(
                viewModel = viewModel,
                modifier = Modifier.fillMaxWidth(),
                rangeSelectHost = rangeSelectHost,
            )
        }
    }
}

/** 知识库内容（不滚动，由外层页面提供滚动容器）。 */
@Composable
internal fun KnowledgeVaultContent(
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier,
    rangeSelectHost: VaporRangeSelectHost? = null,
) {
    val repository = viewModel.knowledgeRepository
    val revision by repository.revision.collectAsState()
    val scope = rememberCoroutineScope()

    var items by remember { mutableStateOf<List<KnowledgeItemInfo>>(emptyList()) }
    var excerpts by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var charCounts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var baseIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var vaultBase by remember { mutableStateOf<KnowledgeBaseInfo?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeIsError by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    // 类型筛选（null = 全部）：全部 / 笔记 / 文件 / 链接，单选；搜索时自动回到「全部」。
    var typeFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableStateOf(0) }

    // 添加 / 编辑笔记
    var addSheetOpen by remember { mutableStateOf(false) }
    var urlDialogOpen by remember { mutableStateOf(false) }
    var editorOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<KnowledgeItemInfo?>(null) }
    var editingContent by remember { mutableStateOf("") }

    // 预览 / 单条操作 / 重命名 / 删除
    var previewItem by remember { mutableStateOf<KnowledgeItemInfo?>(null) }
    var previewText by remember { mutableStateOf<String?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    var actionItem by remember { mutableStateOf<KnowledgeItemInfo?>(null) }
    var renameTarget by remember { mutableStateOf<KnowledgeItemInfo?>(null) }
    var pendingDelete by remember { mutableStateOf<KnowledgeItemInfo?>(null) }

    // 批量管理
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingBatchDelete by remember { mutableStateOf(false) }

    // 连选（从这里选择到…，只在批量管理里可用）：按钮只是状态开关；打开后由用户自己先点一条作起点、再点一条作终点。
    var rangeMode by remember { mutableStateOf(false) }
    var rangeStartId by remember { mutableStateOf<String?>(null) }

    // 召回测试
    var searching by remember { mutableStateOf(false) }
    var hits by remember { mutableStateOf<List<KnowledgeHit>?>(null) }
    var searchedQuery by remember { mutableStateOf("") }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    var retrievalOpen by remember { mutableStateOf(false) }

    // 只有当前分页才接管返回键：HorizontalPager 预组合的相邻分页里这份状态还在，
    // 不守卫的话在「会话 / 自动化」分页按返回会被这个看不见的多选吞掉。
    // 连选打开时按返回只关闭连选，不退出批量管理。
    BackHandler(enabled = LocalHomeTabActive.current && (selectionMode || rangeMode)) {
        if (rangeMode) {
            rangeMode = false
            rangeStartId = null
        } else {
            selectionMode = false
            selectedIds = emptySet()
        }
    }
    // 退出批量管理（完成 / 取消 / 批量删除或重新整理）时关闭连选并清掉起点。
    LaunchedEffect(selectionMode) {
        if (!selectionMode) {
            rangeMode = false
            rangeStartId = null
        }
    }

    LaunchedEffect(revision, reloadKey) {
        // 简化机制：页签只有一个「知识库」列表，不再让用户切库。遗留的多个库（如「课程」「记忆库」）的资料一并列出，
        // 与对话召回 / kb_* 工具口径一致（knowledgeScopeFor 返回全部知识库），不再只显示最早创建的那一个库。
        val bases = runCatching { repository.listAllBases() }.getOrDefault(emptyList())
        vaultBase = runCatching { repository.vaultBase() }.getOrNull()
        baseIds = bases.map { it.id }
        val loadedItems = runCatching {
            bases.flatMap { repository.listItems(it.id) }
        }.getOrDefault(emptyList()).sortedByDescending { it.updatedAt }
        items = loadedItems
        val loadedExcerpts = HashMap<String, String>()
        val loadedChars = HashMap<String, Int>()
        for (item in loadedItems) {
            val excerpt = runCatching { repository.itemExcerpt(item.id) }.getOrNull() ?: continue
            loadedExcerpts[item.id] = excerpt.excerpt
            loadedChars[item.id] = excerpt.totalChars
        }
        excerpts = loadedExcerpts
        charCounts = loadedChars
        loaded = true
    }

    LaunchedEffect(previewItem?.id, revision) {
        val target = previewItem
        if (target == null) {
            previewText = null
            previewLoading = false
            return@LaunchedEffect
        }
        previewLoading = true
        previewText = runCatching { repository.itemText(target.id) }.getOrNull()
        previewLoading = false
    }

    // 导入文件：支持一次选多个；逐个导入并汇总结果（部分失败时把第一条原因带出来，不让用户猜）。
    fun importPickedFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            noticeIsError = false
            notice = if (uris.size == 1) "正在导入…" else "正在导入 ${uris.size} 个文件…"
            val outcome = runCatching {
                val baseId = repository.defaultBaseId()
                var ok = 0
                val failures = ArrayList<String>()
                for (uri in uris) {
                    runCatching { repository.importFile(baseId, uri) }
                        .onSuccess { ok++ }
                        .onFailure { error ->
                            val label = runCatching {
                                val segment = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
                                java.net.URLDecoder.decode(segment, "UTF-8")
                            }.getOrNull().orEmpty().ifBlank { "文件" }
                            failures += "$label：${error.message ?: "导入失败"}"
                        }
                }
                ok to failures
            }
            outcome.onSuccess { (ok, failures) ->
                when {
                    failures.isEmpty() -> {
                        notice = if (ok == 1) "已导入，正在后台整理" else "已导入 $ok 个文件，正在后台整理"
                        noticeIsError = false
                    }
                    ok > 0 -> {
                        notice = "已导入 $ok 个，${failures.size} 个失败：${failures.first()}"
                        noticeIsError = true
                    }
                    else -> {
                        notice = failures.firstOrNull() ?: "导入文件失败"
                        noticeIsError = true
                    }
                }
            }.onFailure {
                notice = it.message ?: "导入文件失败"
                noticeIsError = true
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        importPickedFiles(uris)
    }

    val enabled = viewModel.settings.knowledge.enabled
    val needle = query.trim()
    val activeType = KnowledgeItemType.entries.firstOrNull { it.wire == typeFilter }
    val typeItems = if (activeType == null) items else items.filter { it.type == activeType }
    val filteredItems = if (needle.isEmpty()) typeItems else typeItems.filter { item ->
        item.title.contains(needle, ignoreCase = true) || excerpts[item.id]?.contains(needle, ignoreCase = true) == true
    }
    val failedCount = typeItems.count { it.status == KnowledgeItemStatus.FAILED }
    val recallActive = searching || hits != null || searchError != null
    val selectedItems = typeItems.filter { it.id in selectedIds }
    val previewTarget = previewItem?.let { current -> items.firstOrNull { it.id == current.id } ?: current }

    fun exitRecall() {
        searchJob?.cancel()
        searchJob = null
        searching = false
        hits = null
        searchError = null
    }

    fun startRecall(q: String) {
        if (q.isEmpty()) return
        searchJob?.cancel()
        searchError = null
        hits = null
        searching = true
        searchedQuery = q
        searchJob = scope.launch {
            runCatching { repository.search(baseIds, q, 0) }
                .onSuccess { hits = it }
                .onFailure {
                    hits = emptyList()
                    searchError = it.message ?: "查找失败"
                }
            searching = false
        }
    }

    fun openPreview(target: KnowledgeItemInfo) {
        notice = null
        previewText = null
        previewLoading = true
        previewItem = target
    }

    // ---------- 连选：从这里选择到…（仅批量管理里可用，按钮只是状态开关） ----------
    // 打开连选后不替用户决定起点 / 终点：用户第一次点的条目记为起点（行内标「起点」），
    // 第二次点的条目记为终点，把两条之间（含两端，向上向下都行）整段加入已选，随后自动关闭连选；原有勾选保留。
    fun toggleRangeMode() {
        if (!selectionMode) return
        rangeMode = !rangeMode
        rangeStartId = null
    }
    fun clearRangeMode() {
        rangeMode = false
        rangeStartId = null
    }
    fun handleRangeTap(itemId: String) {
        if (!rangeMode) return
        val (startId, endId) = rangePickTap(rangeStartId, itemId)
        if (endId == null) {
            rangeStartId = startId
            return
        }
        val anchorIndex = filteredItems.indexOfFirst { it.id == startId }
        val endIndex = filteredItems.indexOfFirst { it.id == endId }
        val indices = rangeSelectionIndices(filteredItems.size, anchorIndex, endIndex)
        if (indices != null) {
            selectedIds = selectedIds + filteredItems.subList(indices.first, indices.last + 1).map { it.id }
        }
        clearRangeMode()
    }
    val canRangeSelect = items.size > 1 && needle.isEmpty() && !recallActive
    val rangeStartTitle = rangeStartId?.let { id -> filteredItems.firstOrNull { it.id == id }?.title }.orEmpty()
    LaunchedEffect(canRangeSelect) {
        if (!canRangeSelect && rangeMode) clearRangeMode()
    }
    LaunchedEffect(needle) {
        clearRangeMode()
        // 搜索时筛选自动回到「全部」，避免「搜了没结果」其实是类型筛选还卡着。
        if (needle.isNotEmpty() && typeFilter != null) typeFilter = null
    }
    val host = rangeSelectHost
    if (host != null) {
        SideEffect {
            host.state = when {
                // 连选开关：打开后主色「取消连选」，再点一下或按返回关闭；起点与终点由用户自己在列表里点。
                rangeMode && selectionMode && canRangeSelect -> VaporRangeSelectState(
                    active = true,
                    onClick = { toggleRangeMode() },
                    hint = if (rangeStartTitle.isEmpty()) {
                        "点一行作为起点，再点一行作为终点"
                    } else {
                        "起点：「${rangeStartTitle.take(18)}」· 再点一行作为终点"
                    },
                )
                // 「从这里选择到…」只在批量管理里出现：普通列表不显示，也不会把页面带进批量管理。
                selectionMode && canRangeSelect -> VaporRangeSelectState(
                    active = false,
                    onClick = { toggleRangeMode() },
                )
                else -> null
            }
        }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        VaultSearchRow(
            query = query,
            onQueryChange = { value ->
                query = value
                if (recallActive) exitRecall()
                if (selectionMode) {
                    selectionMode = false
                    selectedIds = emptySet()
                }
                clearRangeMode()
            },
            placeholder = "搜索资料",
        ) {
            VaporIconButton(
                icon = VaporIcons.Add,
                contentDescription = "添加资料",
                onClick = {
                    notice = null
                    addSheetOpen = true
                },
            )
            VaporIconButton(
                icon = VaporIcons.Settings,
                contentDescription = "知识库设置",
                onClick = {
                    notice = null
                    retrievalOpen = true
                },
            )
        }
        notice?.let { message ->
            VaporInlineNotice(
                text = message,
                modifier = Modifier.padding(bottom = 6.dp),
                tone = if (noticeIsError) InlineNoticeTone.Error else InlineNoticeTone.Info,
                dismissLabel = "知道了",
                onDismiss = {
                    notice = null
                    noticeIsError = false
                },
                maxLines = 3,
            )
        }

        if (recallActive) {
            // ---------- 查找测试 ----------
            VaporGroupTitle(
                title = "查找测试",
                aside = if (searching) "查找中…" else "找到 ${hits?.size ?: 0} 条",
                ghost = VaporGhostIcons.Search,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Spacer(modifier = Modifier.weight(1f))
                VaporTextButton(text = "退出", onClick = { exitRecall() })
            }
            when {
                searching -> Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporLogoLoading(size = 18.dp, tint = VaporColors.OnSurfaceVariant)
                    VaporText("正在查找…", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                }
                searchError != null -> VaporText(
                    text = searchError.orEmpty(),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = VaporColors.Error,
                )
                hits.isNullOrEmpty() -> VaporEmptyState(
                    title = "没有找到相关内容",
                    modifier = Modifier.padding(top = 12.dp),
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    hits.orEmpty().forEach { hit ->
                        VaultRecallHitCard(
                            hit = hit,
                            onClick = {
                                val target = items.firstOrNull { it.id == hit.itemId }
                                if (target != null) openPreview(target)
                            },
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                }
            }
        } else {
            // ---------- 对话时自动参考：一行细条开关，不再占一张大卡片 ----------
            VaporSwitchRow(
                title = "对话时自动参考",
                checked = enabled,
                onCheckedChange = { viewModel.applyKnowledgeEnabled(it) },
                modifier = Modifier.fillMaxWidth(),
            )

            // ---------- 资料：分组标题 + 类型筛选 / 管理 ----------
            VaporGroupTitle(
                title = if (needle.isEmpty()) "资料" else "搜索结果",
                aside = when {
                    needle.isNotEmpty() -> "${filteredItems.size} / ${items.size} 条"
                    items.isEmpty() -> null
                    else -> "${typeItems.size} 条" + if (failedCount > 0) " · 失败 $failedCount" else ""
                },
                ghost = Icons.Outlined.Description,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (needle.isEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VaporChip(
                            text = "全部 ${items.size}",
                            selected = activeType == null,
                            small = true,
                            onClick = {
                                typeFilter = null
                                selectedIds = emptySet()
                            },
                        )
                        VaultTypeFilterChips.forEach { (type, label) ->
                            VaporChip(
                                text = "$label ${items.count { it.type == type }}",
                                selected = activeType == type,
                                small = true,
                                onClick = {
                                    typeFilter = if (activeType == type) null else type.wire
                                    selectedIds = emptySet()
                                },
                            )
                        }
                    }
                    if (items.size > 1 && !recallActive) {
                        VaporTextButton(
                            text = if (selectionMode) "完成" else "管理",
                            onClick = {
                                selectionMode = !selectionMode
                                selectedIds = emptySet()
                            },
                        )
                    }
                }
            } else if (!selectionMode) {
                // 搜索框只做标题 + 摘要过滤；想按意思找，点右侧「语义找一找」走真实混合检索（查找测试）。
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(modifier = Modifier.weight(1f))
                    VaporTextButton(text = "语义找一找", onClick = { startRecall(needle) })
                }
            }
            if (selectionMode) {
                VaultSelectionBar(
                    total = typeItems.size,
                    selectedCount = selectedItems.size,
                    onToggleAll = {
                        val visibleIds = typeItems.map { it.id }.toSet()
                        selectedIds = if (visibleIds.isNotEmpty() && selectedItems.size == visibleIds.size) {
                            emptySet()
                        } else {
                            visibleIds
                        }
                    },
                    onReindex = {
                        val ids = selectedItems.map { it.id }
                        if (ids.isNotEmpty()) {
                            scope.launch {
                                ids.forEach { id -> runCatching { repository.reindexItem(id) } }
                                selectionMode = false
                                selectedIds = emptySet()
                                notice = "已开始重新整理 ${ids.size} 条资料"
                                noticeIsError = false
                            }
                        }
                    },
                    onDelete = { if (selectedItems.isNotEmpty()) pendingBatchDelete = true },
                )
            }
            when {
                !loaded -> VaporText(
                    text = "正在读取资料…",
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                )
                items.isEmpty() -> VaultEmptyState(
                    onNote = {
                        editing = null
                        editingContent = ""
                        editorOpen = true
                    },
                    onFile = {
                        runCatching { filePicker.launch(arrayOf("*/*")) }
                            .onFailure {
                                notice = it.message ?: "无法打开文件选择器"
                                noticeIsError = true
                            }
                    },
                    onLink = { urlDialogOpen = true },
                )
                filteredItems.isEmpty() -> {
                    val typeLabel = activeType?.let { knowledgeItemTypeLabel(it) }
                    if (needle.isEmpty() && typeLabel != null) {
                        VaporEmptyState(
                            title = "还没有$typeLabel",
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    } else {
                        VaporEmptyState(
                            title = "没找到「$needle」相关的资料",
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    filteredItems.forEach { item ->
                        VaultItemRow(
                            item = item,
                            excerpt = excerpts[item.id],
                            selectionMode = selectionMode,
                            selected = item.id in selectedIds,
                            rangeAnchor = rangeMode && rangeStartId == item.id,
                            onClick = {
                                when {
                                    selectionMode && rangeMode -> handleRangeTap(item.id)
                                    selectionMode -> {
                                        selectedIds = if (item.id in selectedIds) {
                                            selectedIds - item.id
                                        } else {
                                            selectedIds + item.id
                                        }
                                    }
                                    else -> openPreview(item)
                                }
                            },
                            onMore = {
                                notice = null
                                actionItem = item
                            },
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                }
            }
        }
    }

    if (addSheetOpen) {
        VaultAddSheet(
            onDismiss = { addSheetOpen = false },
            onNote = {
                addSheetOpen = false
                editing = null
                editingContent = ""
                editorOpen = true
            },
            onFile = {
                addSheetOpen = false
                runCatching { filePicker.launch(arrayOf("*/*")) }
                    .onFailure {
                        notice = it.message ?: "无法打开文件选择器"
                        noticeIsError = true
                    }
            },
            onLink = {
                addSheetOpen = false
                urlDialogOpen = true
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
                        runCatching { repository.addUrl(repository.defaultBaseId(), clean) }
                            .onSuccess {
                                notice = "已添加链接，正在抓取网页"
                                noticeIsError = false
                            }
                            .onFailure {
                                notice = it.message ?: "添加链接失败"
                                noticeIsError = true
                            }
                    }
                }
            },
            onDismiss = { urlDialogOpen = false },
        )
    }
    if (editorOpen) {
        val target = editing
        VaultNoteEditorSheet(
            onDismiss = { editorOpen = false },
            heading = if (target == null) "写笔记" else "编辑笔记",
            initialTitle = target?.title.orEmpty(),
            initialContent = editingContent,
            confirmText = if (target == null) "保存" else "保存修改",
            onSave = { title, content ->
                editorOpen = false
                scope.launch {
                    val result = runCatching {
                        if (target == null) {
                            repository.addNote(repository.defaultBaseId(), title, content)
                        } else if (!repository.updateNote(target.id, title, content)) {
                            error("保存失败")
                        }
                    }
                    result.onSuccess {
                        notice = if (target == null) "已添加「${title.take(24)}」，正在整理" else "已保存修改，正在重新整理"
                        noticeIsError = false
                    }.onFailure {
                        notice = it.message ?: "保存失败"
                        noticeIsError = true
                    }
                }
            },
        )
    }
    if (retrievalOpen) {
        VaultRetrievalSheet(
            viewModel = viewModel,
            base = vaultBase,
            onDismiss = { retrievalOpen = false },
            onSaved = { message ->
                retrievalOpen = false
                notice = message
                noticeIsError = false
            },
        )
    }
    actionItem?.let { target ->
        val fresh = items.firstOrNull { it.id == target.id } ?: target
        VaultItemActionSheet(
            item = fresh,
            onDismiss = { actionItem = null },
            onRename = {
                actionItem = null
                renameTarget = fresh
            },
            onRefreshUrl = {
                actionItem = null
                scope.launch {
                    runCatching { repository.refreshUrlItem(fresh.id) }
                        .onSuccess {
                            notice = "已重新抓取「${fresh.title.take(24)}」"
                            noticeIsError = false
                        }
                        .onFailure {
                            notice = it.message ?: "刷新链接失败"
                            noticeIsError = true
                        }
                }
            },
            onReindex = {
                actionItem = null
                scope.launch {
                    runCatching { repository.reindexItem(fresh.id) }
                        .onSuccess {
                            notice = "已开始重新整理「${fresh.title.take(24)}」"
                            noticeIsError = false
                        }
                        .onFailure {
                            notice = it.message ?: "重新整理失败"
                            noticeIsError = true
                        }
                }
            },
            onDelete = {
                actionItem = null
                pendingDelete = fresh
            },
        )
    }
    previewTarget?.let { target ->
        VaultItemPreviewSheet(
            item = target,
            text = previewText,
            loading = previewLoading,
            editable = target.type == KnowledgeItemType.NOTE,
            charCount = charCounts[target.id],
            repository = repository,
            onDismiss = { previewItem = null },
            onEdit = {
                previewItem = null
                editingContent = previewText.orEmpty()
                editing = target
                editorOpen = true
            },
            onRename = {
                previewItem = null
                renameTarget = target
            },
            onReindex = {
                previewItem = null
                scope.launch {
                    runCatching { repository.reindexItem(target.id) }
                        .onSuccess {
                            notice = "已开始重新整理「${target.title.take(24)}」"
                            noticeIsError = false
                        }
                        .onFailure {
                            notice = it.message ?: "重新整理失败"
                            noticeIsError = true
                        }
                }
            },
            onDelete = {
                previewItem = null
                pendingDelete = target
            },
        )
    }
    renameTarget?.let { target ->
        VaporInputDialog(
            title = "重命名",
            initialValue = target.title,
            confirmText = "保存",
            placeholder = "名称",
            onConfirm = { value ->
                renameTarget = null
                val clean = value.trim().take(120)
                if (clean.isNotEmpty() && clean != target.title) {
                    scope.launch {
                        runCatching { repository.renameItem(target.id, clean) }
                            .onSuccess { ok ->
                                notice = if (ok) "已重命名为「${clean.take(24)}」" else "重命名失败"
                                noticeIsError = !ok
                            }
                            .onFailure {
                                notice = it.message ?: "重命名失败"
                                noticeIsError = true
                            }
                    }
                }
            },
            onDismiss = { renameTarget = null },
        )
    }
    pendingDelete?.let { target ->
        VaporConfirmDialog(
            title = "删除这份资料？",
            message = "将删除「${target.title}」，无法恢复。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                pendingDelete = null
                scope.launch {
                    runCatching { repository.deleteItem(target.id) }
                        .onSuccess {
                            notice = "已删除「${target.title.take(24)}」"
                            noticeIsError = false
                        }
                        .onFailure {
                            notice = it.message ?: "删除失败"
                            noticeIsError = true
                        }
                }
            },
            onDismiss = { pendingDelete = null },
        )
    }
    if (pendingBatchDelete) {
        val count = selectedItems.size
        VaporConfirmDialog(
            title = "删除所选的资料？",
            message = "将删除所选的 $count 条资料，无法恢复。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                pendingBatchDelete = false
                val ids = selectedItems.map { it.id }
                selectionMode = false
                selectedIds = emptySet()
                scope.launch {
                    ids.forEach { id -> runCatching { repository.deleteItem(id) } }
                    notice = "已删除所选的 ${ids.size} 条资料"
                    noticeIsError = false
                }
            },
            onDismiss = { pendingBatchDelete = false },
        )
    }
}

/** 类型筛选胶囊的固定顺序（全部 = null 单独排在最前）：笔记 / 文件 / 链接。 */
private val VaultTypeFilterChips: List<Pair<KnowledgeItemType, String>> = listOf(
    KnowledgeItemType.NOTE to "笔记",
    KnowledgeItemType.FILE to "文件",
    KnowledgeItemType.URL to "链接",
)

/** 批量管理工具条：全选 / 取消全选 + 批量重新索引 / 批量删除。 */
@Composable
private fun VaultSelectionBar(
    total: Int,
    selectedCount: Int,
    onToggleAll: () -> Unit,
    onReindex: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.SurfaceContainerHigh)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = "已选 $selectedCount / $total",
                modifier = Modifier.weight(1f),
                style = VaporType.BodySmall.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
            VaporTextButton(
                text = if (selectedCount == total && total > 0) "取消全选" else "全选",
                onClick = onToggleAll,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VaporButton(
                text = "重新整理",
                onClick = onReindex,
                enabled = selectedCount > 0,
                modifier = Modifier.weight(1f),
                style = VaporButtonStyle.Ghost,
            )
            VaporButton(
                text = "删除",
                onClick = onDelete,
                enabled = selectedCount > 0,
                modifier = Modifier.weight(1f),
                style = VaporButtonStyle.Danger,
            )
        }
    }
}

/** 空知识库：图标 + 说明 + 三个快捷入口（写笔记 / 导入文件 / 网页链接）。 */
@Composable
private fun VaultEmptyState(
    onNote: () -> Unit,
    onFile: () -> Unit,
    onLink: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(VaporCorners.Large)
                .background(VaporColors.PrimaryTint),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = VaporGhostIcons.FolderOpen,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = VaporColors.Primary,
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            VaporText(
                text = "还没有资料",
                style = VaporType.ItemHeadline,
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaultQuickAction(
                label = "写笔记",
                icon = Icons.Outlined.Note,
                onClick = onNote,
                modifier = Modifier.weight(1f),
            )
            VaultQuickAction(
                label = "导入文件",
                icon = Icons.Outlined.Description,
                onClick = onFile,
                modifier = Modifier.weight(1f),
            )
            VaultQuickAction(
                label = "网页链接",
                icon = VaporGhostIcons.Link,
                onClick = onLink,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 空态里的快捷入口：浅底小卡片 + 主题色图标 + 文案。 */
@Composable
private fun VaultQuickAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    Column(
        modifier = modifier
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = VaporColors.Primary,
        )
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

/**
 * 资料卡片：44dp 类型色图标块 + 标题（最多 2 行）+ 摘要（最多 2 行）+ 类型徽标 · 状态（仅异常）· 时间 + 更多。
 * 正常资料只显示「类型徽标 + 时间」；整理中 / 失败才多一枚状态胶囊，失败再加一行红字原因。
 * [onClick] / [onMore] 为 null 时只读展示（新建页「库」快捷面板复用）。
 */
@Composable
internal fun VaultItemRow(
    item: KnowledgeItemInfo,
    excerpt: String?,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: (() -> Unit)?,
    /** 连选起点：批量管理连选中被点作起点的那一条，标题旁标「起点」并高亮。 */
    rangeAnchor: Boolean = false,
    onMore: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val tone = vaultTypeTone(item.type)
    val failed = item.status == KnowledgeItemStatus.FAILED
    val statusText = vaultStatusText(item.status)
    VaporItem(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        twoLine = true,
        // 勾选用主色浅底；连选起点还没勾选时同样染主色浅底 + 标题旁「起点」徽标，明确标出「从这里开始」。
        backgroundColor = if (selected || rangeAnchor) VaporColors.PrimaryTint else VaporColors.Surface1,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        val itemColors = colors
        if (selectionMode) {
            Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                VaultCheckbox(checked = selected)
            }
        } else {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(VaporCorners.Soft)
                    .background(tone.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = vaultTypeIcon(item.type),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = tone,
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VaporText(
                    text = item.title,
                    modifier = Modifier.weight(1f),
                    style = VaporType.ItemHeadline,
                    color = itemColors.content,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    localize = false,
                )
                if (rangeAnchor) {
                    Box(
                        modifier = Modifier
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
            }
            if (!excerpt.isNullOrBlank()) {
                VaporText(
                    text = excerpt,
                    style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    localize = false,
                )
            }
            if (failed && !item.error.isNullOrBlank()) {
                VaporText(
                    text = "原因：${item.error.orEmpty().take(80)}",
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = VaporColors.Error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    localize = false,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VaultTypeBadge(item.type)
                if (statusText != null) VaultStatusBadge(item.status)
                Spacer(modifier = Modifier.weight(1f))
                val time = vaultRelativeTime(item.updatedAt)
                if (time.isNotEmpty()) {
                    VaporText(
                        text = time,
                        style = VaporType.Caption.copy(fontSize = 11.sp),
                        color = itemColors.supporting,
                        maxLines = 1,
                    )
                }
            }
        }
        if (!selectionMode && onMore != null) {
            VaporIconButton(
                icon = VaporIcons.More,
                contentDescription = "更多操作",
                onClick = onMore,
                tint = VaporColors.TextTertiary,
                buttonSize = 36.dp,
                iconSize = 18.dp,
            )
        }
    }
}

/** 类型小胶囊：笔记（琥珀）/ 文件（蓝）/ 链接（绿），用文字标出类型，不再只靠图标颜色区分。 */
@Composable
private fun VaultTypeBadge(type: KnowledgeItemType, modifier: Modifier = Modifier) {
    val tone = vaultTypeTone(type)
    Box(
        modifier = modifier
            .clip(VaporCorners.Pill)
            .background(tone.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = knowledgeItemTypeLabel(type),
            style = VaporType.Caption.copy(fontSize = 10.5.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold),
            color = tone,
            maxLines = 1,
        )
    }
}

/** 状态小胶囊：只在整理中 / 失败时出现（整理中灰、失败红）。 */
@Composable
private fun VaultStatusBadge(status: KnowledgeItemStatus, modifier: Modifier = Modifier) {
    val failed = status == KnowledgeItemStatus.FAILED
    val label = vaultStatusPillText(status) ?: return
    val tone = if (failed) VaporColors.Error else VaporColors.OnSurfaceVariant
    Box(
        modifier = modifier
            .clip(VaporCorners.Pill)
            .background(if (failed) VaporColors.Error.copy(alpha = 0.14f) else VaporColors.SurfaceContainerHigh)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 10.5.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold),
            color = tone,
            maxLines = 1,
        )
    }
}

@Composable
private fun VaultCheckbox(checked: Boolean) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(VaporCorners.Soft)
            .background(if (checked) VaporColors.Primary else Color.Transparent)
            .border(1.5.dp, if (checked) VaporColors.Primary else VaporColors.Outline, VaporCorners.Soft),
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

/** 召回测试命中的单个分块卡片：排名块、标题、相关度徽标、片段与来源（和闪记卡片同款外壳）。 */
@Composable
private fun VaultRecallHitCard(
    hit: KnowledgeHit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    VaporItem(
        modifier = modifier.fillMaxWidth(),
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
            VaporText(
                text = "#${hit.rank}",
                style = VaporType.ItemHeadline,
                color = VaporColors.Primary,
                maxLines = 1,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporText(
                    text = hit.title,
                    modifier = Modifier.weight(1f),
                    style = VaporType.ItemHeadline,
                    color = itemColors.content,
                    maxLines = 1,
                    localize = false,
                )
            }
            VaporText(
                text = hit.content.trim().take(280),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 4,
                localize = false,
            )
            VaporText(
                text = "第 ${hit.unitIndex + 1} 段 · 匹配度 ${String.format(Locale.US, "%.2f", hit.score)}" +
                    if (hit.vectorFallback != null) " · 语义检索暂不可用，仅按关键词匹配" else "",
                style = VaporType.Caption,
                color = itemColors.supporting,
                maxLines = 1,
            )
        }
        VaporChevron(color = itemColors.trailing)
    }
}

/** 添加知识的来源选择面板。 */
@Composable
private fun VaultAddSheet(
    onDismiss: () -> Unit,
    onNote: () -> Unit,
    onFile: () -> Unit,
    onLink: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporText("添加资料", style = VaporType.SheetTitle)
            VaultSheetOption(
                icon = Icons.Outlined.Note,
                title = "写笔记",
                tone = VaultNoteTone,
                onClick = onNote,
            )
            VaultSheetOption(
                icon = Icons.Outlined.Description,
                title = "导入文件",
                tone = VaultFileTone,
                onClick = onFile,
            )
            VaultSheetOption(
                icon = VaporGhostIcons.Link,
                title = "添加网页链接",
                tone = VaultLinkTone,
                onClick = onLink,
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

/** 编辑 / 新建笔记：标题 + 正文 + 字数统计 + 保存提示。 */
@Composable
private fun VaultNoteEditorSheet(
    onDismiss: () -> Unit,
    heading: String,
    initialTitle: String,
    initialContent: String,
    confirmText: String,
    onSave: (String, String) -> Unit,
) {
    var title by remember(initialTitle, initialContent) { mutableStateOf(initialTitle) }
    var content by remember(initialTitle, initialContent) { mutableStateOf(initialContent) }
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VaporText(
                    text = heading,
                    modifier = Modifier.weight(1f),
                    style = VaporType.SheetTitle,
                    maxLines = 1,
                )
                VaporText(
                    text = "${content.length} 字",
                    style = VaporType.Caption.copy(fontSize = 11.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            }
            VaporTextField(
                value = title,
                onValueChange = { title = it.take(120) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "标题（留空则取正文开头）",
                singleLine = true,
            )
            VaporTextField(
                value = content,
                onValueChange = { content = it.take(200_000) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "正文内容，支持 Markdown",
                singleLine = false,
                minLines = 8,
                maxLines = 14,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    style = VaporButtonStyle.Ghost,
                )
                VaporButton(
                    text = confirmText,
                    enabled = content.isNotBlank(),
                    onClick = { onSave(title.trim().ifEmpty { content.trim().take(30).replace('\n', ' ') }, content) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** 列表「⋯」操作面板：只留 重命名 / 刷新链接（仅链接）/ 重新整理 / 删除；看内容和编辑都在卡片详情里。 */
@Composable
private fun VaultItemActionSheet(
    item: KnowledgeItemInfo,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onRefreshUrl: () -> Unit,
    onReindex: () -> Unit,
    onDelete: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporText(
                text = item.title,
                style = VaporType.SheetTitle,
                maxLines = 2,
                localize = false,
            )
            VaporText(
                text = buildString {
                    append(knowledgeItemTypeLabel(item.type))
                    vaultStatusText(item.status)?.let { append(" · ").append(it) }
                },
                style = VaporType.Caption,
                color = if (item.status == KnowledgeItemStatus.FAILED) VaporColors.Error else VaporColors.OnSurfaceVariant,
                maxLines = 2,
                localize = false,
            )
            VaultSheetOption(
                icon = VaporGhostIcons.Edit,
                title = "重命名",
                onClick = onRename,
            )
            if (item.type == KnowledgeItemType.URL) {
                VaultSheetOption(
                    icon = VaporGhostIcons.Refresh,
                    title = "刷新链接",
                    enabled = !item.status.isActive && item.status != KnowledgeItemStatus.DELETING,
                    onClick = onRefreshUrl,
                )
            }
            VaultSheetOption(
                icon = VaporGhostIcons.Refresh,
                title = if (item.status.isActive) "正在整理…" else "重新整理",
                enabled = !item.status.isActive && item.status != KnowledgeItemStatus.DELETING,
                onClick = onReindex,
            )
            VaultSheetOption(
                icon = VaporIcons.Trash,
                title = "删除",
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

/**
 * 资料详情（点卡片打开）：类型徽标 + 状态胶囊（仅异常）+ 来源（网页链接可点）+ 字数 / 更新时间 / 分段数；
 * 正文默认直接铺全文原文（不再只预览前 6000 字），可切「分段（N）」看每一段的全文；
 * 底部常显 编辑（仅笔记）/ 重命名 / 重新整理 / 删除。
 */
@Composable
private fun VaultItemPreviewSheet(
    item: KnowledgeItemInfo,
    text: String?,
    loading: Boolean,
    editable: Boolean,
    charCount: Int?,
    repository: KnowledgeRepository,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onReindex: () -> Unit,
    onDelete: () -> Unit,
) {
    var tab by remember(item.id) { mutableStateOf(0) }
    var chunks by remember(item.id) { mutableStateOf<List<KnowledgeChunkEntity>?>(null) }
    var docText by remember(item.id) { mutableStateOf<String?>(null) }
    val uriHandler = LocalUriHandler.current
    val sourceInteraction = rememberVaporInteractionSource()
    LaunchedEffect(item.id, item.chunkCount) {
        chunks = runCatching { repository.listChunks(item.id) }.getOrDefault(emptyList())
        docText = runCatching { repository.documentText(item.id) }.getOrNull()
    }
    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(
            title = item.title,
            subtitle = vaultStatusText(item.status),
            action = {
                VaporIconButton(
                    icon = VaporIcons.Close,
                    contentDescription = "关闭",
                    onClick = onDismiss,
                    tint = VaporColors.OnSurfaceVariant,
                )
            },
        )
        Column(
            // fill = false：内容短时按原高显示，内容长时最多撑满弹层剩余高度，底部操作条始终露在外面。
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VaultTypeBadge(item.type)
                if (vaultStatusPillText(item.status) != null) VaultStatusBadge(item.status)
            }
            // 笔记没有「来源」概念（source 只是类型占位），文件和链接才显示来源。
            if (item.type != KnowledgeItemType.NOTE && item.source.isNotBlank() && item.source != item.title) {
                val clickableSource = item.type == KnowledgeItemType.URL &&
                    (item.source.startsWith("http://") || item.source.startsWith("https://"))
                if (clickableSource) {
                    VaporText(
                        text = item.source,
                        modifier = Modifier
                            .clip(VaporCorners.Soft)
                            .vaporClickable(sourceInteraction) {
                                runCatching { uriHandler.openUri(item.source) }
                            }
                            .padding(vertical = 2.dp),
                        style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                        color = VaporColors.Primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        localize = false,
                    )
                } else {
                    VaporText(
                        text = "来源：${item.source}",
                        style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        localize = false,
                    )
                }
            }
            val metaParts = buildList {
                val chars = charCount ?: text?.length
                if (chars != null && chars > 0) add("$chars 字")
                vaultShortTime(item.updatedAt).takeIf { it.isNotEmpty() }?.let { add("更新 $it") }
                if (item.chunkCount > 0) add("${item.chunkCount} 段")
            }
            if (metaParts.isNotEmpty()) {
                VaporText(
                    text = metaParts.joinToString(" · "),
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                    localize = false,
                )
            }
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(VaporColors.Hairline))
            if (item.chunkCount > 0 || item.status == KnowledgeItemStatus.COMPLETED) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporChip(text = "原文", selected = tab == 0, small = true, onClick = { tab = 0 })
                    VaporChip(
                        text = "分段（${item.chunkCount}）",
                        selected = tab == 1,
                        small = true,
                        onClick = { tab = 1 },
                    )
                }
            }
            if (tab == 1) {
                // 分段视图：按索引时的切分列出每段的位置与全文（不再只截 220 字）。
                val loadedChunks = chunks
                val source = docText ?: text
                when {
                    loadedChunks == null -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VaporLogoLoading(size = 18.dp, tint = VaporColors.OnSurfaceVariant)
                        VaporText("正在读取分段…", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                    }
                    loadedChunks.isEmpty() -> VaporText(
                        text = "还没有分段",
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurfaceVariant,
                    )
                    else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        loadedChunks.forEach { chunk ->
                            val snippet = source?.let { s ->
                                if (chunk.charStart >= 0 && chunk.charEnd <= s.length && chunk.charStart < chunk.charEnd) {
                                    s.substring(chunk.charStart, chunk.charEnd).trim()
                                } else {
                                    ""
                                }
                            }.orEmpty()
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(VaporCorners.Soft)
                                    .background(VaporColors.ComposerSurface)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                VaporText(
                                    text = "第 ${chunk.unitIndex + 1} 段 · 字符 ${chunk.charStart}–${chunk.charEnd}" +
                                        if (!chunk.embeddingHash.isNullOrBlank()) " · 已做语义索引" else " · 仅关键词",
                                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                                    color = VaporColors.TextTertiary,
                                    maxLines = 1,
                                )
                                VaporText(
                                    text = snippet.ifEmpty { "（原文位置已变化，无法截取片段）" },
                                    modifier = Modifier.padding(top = 2.dp),
                                    style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 20.sp),
                                    color = VaporColors.OnSurface,
                                    localize = false,
                                )
                            }
                        }
                    }
                }
            } else {
                when {
                    loading -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VaporLogoLoading(size = 18.dp, tint = VaporColors.OnSurfaceVariant)
                        VaporText("正在读取内容…", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                    }
                    text == null -> VaporText(
                        text = "暂时读不到内容",
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurfaceVariant,
                    )
                    text.isEmpty() -> VaporText(
                        text = "这份资料的正文是空的。",
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurfaceVariant,
                    )
                    else -> VaporText(
                        text = text,
                        style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 20.sp),
                        color = VaporColors.OnSurface,
                        localize = false,
                    )
                }
            }
            if (item.status == KnowledgeItemStatus.FAILED && !item.error.isNullOrBlank()) {
                VaporText(
                    text = "失败原因：${item.error.orEmpty().take(160)}",
                    style = VaporType.Caption,
                    color = VaporColors.Error,
                    localize = false,
                )
            }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(VaporColors.Hairline))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (editable) VaporTextButton(text = "编辑", onClick = onEdit)
            VaporTextButton(text = "重命名", onClick = onRename)
            VaporTextButton(
                text = "重新整理",
                enabled = !item.status.isActive && item.status != KnowledgeItemStatus.DELETING,
                onClick = onReindex,
            )
            Spacer(modifier = Modifier.weight(1f))
            VaporTextButton(text = "删除", onClick = onDelete, isDanger = true)
        }
    }
}

/**
 * 回答引用详情（聊天页点「参考资料」里的某一条弹出）：展示命中的引用片段，并可切换查看条目原文。
 * 只读，不做编辑 / 删除；条目后续被改名或删除时仍能看消息里保存的片段快照。
 */
@Composable
internal fun KnowledgeRefSheet(
    ref: KnowledgeRef,
    repository: KnowledgeRepository,
    onDismiss: () -> Unit,
) {
    var tab by remember(ref.itemId, ref.chunkId) { mutableStateOf(0) }
    var item by remember(ref.itemId) { mutableStateOf<KnowledgeItemInfo?>(null) }
    var itemText by remember(ref.itemId) { mutableStateOf<String?>(null) }
    var baseName by remember(ref.baseId) { mutableStateOf("") }
    var loading by remember(ref.itemId) { mutableStateOf(true) }
    LaunchedEffect(ref.itemId, ref.baseId) {
        loading = true
        item = runCatching { repository.itemInfo(ref.itemId) }.getOrNull()
        itemText = runCatching { repository.itemText(ref.itemId) }.getOrNull()
        baseName = runCatching {
            repository.listAllBases().firstOrNull { it.id == ref.baseId }?.name.orEmpty()
        }.getOrDefault("")
        loading = false
    }
    val title = item?.title?.takeIf { it.isNotBlank() } ?: ref.title.ifBlank { "知识库引用" }
    val subtitle = buildString {
        append(baseName.ifBlank { "知识库" })
        append(" · 相关度 ")
        append(String.format(Locale.US, "%.2f", ref.score))
        item?.let { info ->
            append(" · ").append(knowledgeItemTypeLabel(info.type)).append(" · 共 ").append(info.chunkCount).append(" 段")
        }
    }
    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(
            title = title,
            subtitle = subtitle,
            action = {
                VaporIconButton(
                    icon = VaporIcons.Close,
                    contentDescription = "关闭",
                    onClick = onDismiss,
                    tint = VaporColors.OnSurfaceVariant,
                )
            },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (ref.source.isNotBlank() && ref.source != title) {
                VaporText(
                    text = "来源：${ref.source}",
                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                    localize = false,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VaporChip(text = "引用片段", selected = tab == 0, small = true, onClick = { tab = 0 })
                VaporChip(text = "条目原文", selected = tab == 1, small = true, onClick = { tab = 1 })
            }
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(VaporColors.Hairline))
            if (tab == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.ComposerSurface)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    VaporText(
                        text = ref.content.trim().ifEmpty { "（未保存片段内容）" },
                        style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 20.sp),
                        color = VaporColors.OnSurface,
                        localize = false,
                    )
                }
            } else {
                when {
                    loading -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VaporLogoLoading(size = 18.dp, tint = VaporColors.OnSurfaceVariant)
                        VaporText("正在读取原文…", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                    }
                    itemText.isNullOrBlank() -> VaporText(
                        text = "原文暂时读不到",
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurfaceVariant,
                    )
                    else -> {
                        val text = itemText.orEmpty()
                        val previewLimit = 6000
                        val shown = if (text.length > previewLimit) {
                            text.take(previewLimit) + "\n\n…（仅预览前 $previewLimit 字，全文共 ${text.length} 字）"
                        } else {
                            text
                        }
                        VaporText(
                            text = shown,
                            style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 20.sp),
                            color = VaporColors.OnSurface,
                            localize = false,
                        )
                    }
                }
            }
        }
    }
}

/** 弹层里的操作选项行：图标 + 标题 + 说明。 */
@Composable
private fun VaultSheetOption(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    subtitle: String? = null,
    tone: Color = VaultAccent,
    danger: Boolean = false,
    enabled: Boolean = true,
) {
    val interaction = rememberVaporInteractionSource()
    val tint = if (danger) VaporColors.Error else tone
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1)
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .vaporPressOverlay(interaction, enabled = enabled, color = VaporColors.StateOverlayHover)
            .vaporClickable(interaction, enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(VaporCorners.Soft)
                .background(tint.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = tint,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            VaporText(
                text = title,
                style = VaporType.BodySmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                color = if (danger) VaporColors.Error else VaporColors.OnSurface,
                maxLines = 1,
            )
            if (!subtitle.isNullOrBlank()) {
                VaporText(
                    text = subtitle,
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 2,
                )
            }
        }
    }
}

/**
 * 知识库检索设置：嵌入模型（可空 = 仅关键词）、每轮自动召回开关、召回数量与最低相关度、重新索引全部条目。
 * 嵌入模型写进当前选中库的 embedding 字段；模型/维度变化时仓库会整库重建（重新向量化全部条目）。
 */
@Composable
private fun VaultRetrievalSheet(
    viewModel: ChatViewModel,
    base: KnowledgeBaseInfo?,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val repository = viewModel.knowledgeRepository
    val knowledgeSettings = viewModel.settings.knowledge
    val scope = rememberCoroutineScope()
    var providerId by remember(base?.id) { mutableStateOf(base?.embeddingProviderId) }
    var modelId by remember(base?.id) { mutableStateOf(base?.embeddingModelId) }
    var dimensions by remember(base?.id) {
        mutableStateOf(base?.embeddingDimensions?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var autoInject by remember { mutableStateOf(knowledgeSettings.autoInject) }
    var topK by remember { mutableStateOf(knowledgeSettings.defaultTopK.coerceIn(1, 20)) }
    var minScore by remember { mutableStateOf(knowledgeSettings.minScore.coerceIn(0.10f, 0.60f)) }
    var busy by remember { mutableStateOf(false) }
    var probing by remember { mutableStateOf(false) }
    var rebuilding by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    val providers = viewModel.settings.providers
    val modelChoices = remember(providers) {
        providers.filter { it.enabled }.flatMap { provider ->
            provider.enabledModels.map { model -> provider to model }
        }
    }
    val embeddingSelected = providerId != null && modelId != null

    VaporSheet(onDismissRequest = { if (!busy && !probing && !rebuilding) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText("知识库设置", style = VaporType.PageTitle)
            VaporText(
                text = if (embeddingSelected) "语义 + 关键词查找" else "关键词查找",
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
            VaporText(
                text = "语义模型（可选）",
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
            VaporChip(
                text = "不用（只按关键词找）",
                selected = !embeddingSelected,
                onClick = {
                    notice = null
                    providerId = null
                    modelId = null
                    dimensions = ""
                },
            )
            if (modelChoices.isEmpty()) {
                VaporText(
                    text = "还没有可用的模型",
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    modelChoices.forEach { (provider, model) ->
                        val selected = providerId == provider.id && modelId == model.modelId
                        VaporChip(
                            text = "${provider.name} · ${model.title}",
                            selected = selected,
                            onClick = {
                                notice = null
                                if (selected) {
                                    providerId = null
                                    modelId = null
                                    dimensions = ""
                                } else {
                                    providerId = provider.id
                                    modelId = model.modelId
                                    dimensions = ""
                                }
                            },
                        )
                    }
                }
            }
            if (embeddingSelected) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporTextButton(
                        text = if (probing) "探测中…" else "探测维度",
                        enabled = !busy && !probing && !rebuilding,
                        onClick = {
                            val pid = providerId ?: return@VaporTextButton
                            val mid = modelId ?: return@VaporTextButton
                            scope.launch {
                                probing = true
                                notice = null
                                repository.probeEmbedding(pid, mid)
                                    .onSuccess {
                                        dimensions = it.toString()
                                        notice = "探测成功：$it 维"
                                    }
                                    .onFailure { notice = it.message ?: "探测失败" }
                                probing = false
                            }
                        },
                    )
                    if (dimensions.isNotBlank()) {
                        VaporText(
                            text = dimensions,
                            style = VaporType.Caption,
                            color = VaporColors.OnSurfaceVariant,
                        )
                    }
                }
            }
            SettingsSliderBlock(
                title = "每次最多参考几条",
                valueText = topK.toString(),
                value = topK.toFloat(),
                valueRange = 1f..20f,
                onValueChange = { topK = it.roundToInt().coerceIn(1, 20) },
            )
            SettingsSliderBlock(
                title = "多相关才参考（越高越严格）",
                valueText = "%.2f".format(minScore),
                value = minScore,
                valueRange = 0.10f..0.60f,
                onValueChange = { minScore = (it * 100f).roundToInt().coerceIn(10, 60) / 100f },
            )
            VaporSwitchRow(
                title = "对话时自动参考",
                checked = autoInject,
                onCheckedChange = { autoInject = it },
            )
            VaporText(
                text = "整理",
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
            VaultSheetOption(
                icon = VaporGhostIcons.Refresh,
                title = if (rebuilding) "正在提交…" else "重新整理全部资料",
                enabled = !busy && !probing && !rebuilding && base != null,
                onClick = {
                    val id = base?.id
                    if (id != null) {
                        scope.launch {
                            rebuilding = true
                            notice = null
                            val targets = runCatching { repository.listItems(id) }
                                .getOrDefault(emptyList())
                                .filter { !it.status.isActive && it.status != KnowledgeItemStatus.DELETING }
                            targets.forEach { target -> runCatching { repository.reindexItem(target.id) } }
                            rebuilding = false
                            notice = if (targets.isEmpty()) "没有需要整理的资料" else "已开始重新整理 ${targets.size} 条资料"
                        }
                    }
                },
            )
            notice?.let { message ->
                VaporText(
                    text = message,
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporButton(
                    text = "取消",
                    onClick = onDismiss,
                    enabled = !busy && !probing && !rebuilding,
                    modifier = Modifier.weight(1f),
                    style = VaporButtonStyle.Ghost,
                )
                VaporButton(
                    text = if (busy) "保存中…" else "保存并应用",
                    enabled = !busy && !probing && !rebuilding,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val pid = providerId
                        val mid = modelId
                        scope.launch {
                            busy = true
                            notice = null
                            val result = runCatching {
                                var resolvedDims: Int? = null
                                if (pid != null && mid != null) {
                                    resolvedDims = dimensions.toIntOrNull()?.takeIf { it > 0 }
                                    if (resolvedDims == null) {
                                        notice = "正在探测向量维度…"
                                        resolvedDims = repository.probeEmbedding(pid, mid).getOrThrow()
                                        dimensions = resolvedDims.toString()
                                    }
                                }
                                viewModel.updateSettings(
                                    viewModel.settings.copy(
                                        knowledge = viewModel.settings.knowledge.copy(
                                            autoInject = autoInject,
                                            defaultTopK = topK,
                                            minScore = minScore,
                                        ),
                                    ),
                                )
                                repository.updateBaseEmbedding(base?.id ?: repository.defaultBaseId(), pid, mid, resolvedDims)
                            }
                            result.onSuccess { rebuilt ->
                                busy = false
                                onSaved(if (rebuilt) "已保存，正在重新整理资料" else "已保存")
                            }.onFailure {
                                busy = false
                                notice = it.message ?: "保存失败"
                            }
                        }
                    },
                )
            }
        }
    }
}

private fun vaultTypeIcon(type: KnowledgeItemType): ImageVector = when (type) {
    KnowledgeItemType.NOTE -> Icons.Outlined.Note
    KnowledgeItemType.URL -> VaporGhostIcons.Link
    KnowledgeItemType.DIRECTORY -> VaporGhostIcons.Folder
    else -> Icons.Outlined.Description
}

/** 条目图标底色 / 图标色：笔记暖色、文件蓝色、链接绿色，列表里一眼分出类型。 */
private fun vaultTypeTone(type: KnowledgeItemType): Color = when (type) {
    KnowledgeItemType.NOTE -> VaultNoteTone
    KnowledgeItemType.URL -> VaultLinkTone
    else -> VaultFileTone
}

private fun vaultShortTime(millis: Long): String =
    if (millis <= 0L) "" else SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))

/** 卡片上的时间：今天 / 昨天带时刻，今年内省略年份，跨年显示完整日期。 */
private fun vaultRelativeTime(millis: Long): String {
    if (millis <= 0L) return ""
    val now = Calendar.getInstance()
    val target = Calendar.getInstance().apply { timeInMillis = millis }
    val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    val sameYear = now.get(Calendar.YEAR) == target.get(Calendar.YEAR)
    return when {
        sameYear && now.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR) ->
            "今天 " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
        yesterday.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
            yesterday.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR) ->
            "昨天 " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
        sameYear -> SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
        else -> SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(millis))
    }
}

/** 非就绪状态的完整说明（操作面板 / 详情头部用）；已就绪返回 null。 */
private fun vaultStatusText(status: KnowledgeItemStatus): String? = when (status) {
    KnowledgeItemStatus.PREPARING -> "准备中…"
    KnowledgeItemStatus.PROCESSING -> "整理中…"
    KnowledgeItemStatus.READING -> "读取中…"
    KnowledgeItemStatus.EMBEDDING -> "整理中…"
    KnowledgeItemStatus.FAILED -> "处理失败"
    KnowledgeItemStatus.DELETING -> "删除中…"
    else -> null
}

/** 状态胶囊上的短标签（只在整理中 / 失败等非就绪状态出现）；已就绪返回 null。 */
private fun vaultStatusPillText(status: KnowledgeItemStatus): String? = when (status) {
    KnowledgeItemStatus.PREPARING -> "准备中"
    KnowledgeItemStatus.PROCESSING, KnowledgeItemStatus.EMBEDDING -> "整理中"
    KnowledgeItemStatus.READING -> "读取中"
    KnowledgeItemStatus.FAILED -> "失败"
    KnowledgeItemStatus.DELETING -> "删除中"
    else -> null
}
