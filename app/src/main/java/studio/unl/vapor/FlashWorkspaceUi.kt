// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import studio.unl.vapor.knowledge.KbEntry
import studio.unl.vapor.knowledge.KnowledgeVault
import studio.unl.vapor.knowledge.TagTemplate
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.memory.FlashMemoryLinkStore
import studio.unl.vapor.ui.components.LocalHomeTabActive
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporPageHost
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

// 枚举顺序即页面层级：LIST → DETAIL / SETTINGS / TAG_EDIT → TAG（新建后进记录页）/ FIELD_EDIT（详情 → 编辑字段），
// VaporPageHost 按 ordinal 判断前进 / 返回方向。
private enum class FlashRoute { LIST, DETAIL, SETTINGS, TAG_EDIT, TAG, FIELD_EDIT }

/**
 * 「库 · 闪记」页签：「记录」与「闪记」合并后的独立分页（「库」的另一个页签是记忆）。
 *
 * - 懒加载：本页签内容只在用户切到「闪记」后才组合，记录、标签模板与已记入状态也在此时才读取，
 *   停留在记忆时不加载闪记相关的数据；
 * - 根页是合并列表（记录区 + 闪记列表 + 搜索 + 设置），子页是闪记详情、闪记设置、记录条目与新建记录，
 *   之间走 [VaporPageHost] 转场；
 * - 三指上滑捕获的闪记自动入库后，自动打开它的闪记详情；
 *   通过小帮手「闪记」添加的闪记不打开详情，直接进入列表的「待整理」页签（清搜索、回到顶部）。
 */
@Composable
internal fun FlashWorkspaceScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
) {
    var route by remember { mutableStateOf(FlashRoute.LIST) }
    var selectedFlashId by remember { mutableStateOf<String?>(null) }
    var selectedTagId by remember { mutableStateOf<String?>(null) }
    // 无搜索时的页签：0 = 记录，1 = 待整理，2 = 已归档。默认停在「待整理」：
    // 新捕获 / 手动添加的闪记都先落在这里，进「闪记」页就能直接看到，不会先看到「记录」以为闪记没存上。
    var flashTab by rememberSaveable { mutableIntStateOf(1) }
    // 搜索词提到这一层：小帮手添加闪记后落到「待整理」时要顺手清掉搜索，新闪记才不会被搜索条件藏起来。
    var query by rememberSaveable { mutableStateOf("") }
    // 每次 +1 让闪记列表回到顶部：小帮手新增 / 手动添加图片后，新闪记就在列表最上面。
    var listTopTick by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val tagStore = remember { KnowledgeVault.get(context) }

    // 进入闪记页签时顺带扫一次时间条件：保存满 N 天的闪记自动移入回收站（0 = 关闭时什么都不做）。
    LaunchedEffect(Unit) {
        runCatching { FlashBank.sweepAutoTrashNow() }
        FlashMemoryLinkStore.install(context)
    }

    // 三指上滑捕获的闪记自动入库后，自动打开它的详情；消费一次后清空，不重复跳转。
    val pendingFlashId = FlashBank.pendingOpenFlashId
    LaunchedEffect(pendingFlashId) {
        if (pendingFlashId != null) {
            // 看完刚捕获的闪记详情返回时落回「待整理」，新闪记就在列表里。
            flashTab = 1
            selectedFlashId = pendingFlashId
            route = FlashRoute.DETAIL
            FlashBank.consumePendingOpenFlash(pendingFlashId)
        }
    }

    // 通过小帮手「闪记」添加的闪记：不打开详情，直接进入闪记页的「待整理」列表（清搜索、切回待整理、回到顶部）；
    // 消费一次后清空，不重复跳转。（点底部「闪记已保存 · 点击查看」提示时走 requestOpenFlash，改为打开详情。）
    val pendingRevealFlashId = FlashBank.pendingRevealFlashId
    LaunchedEffect(pendingRevealFlashId) {
        if (pendingRevealFlashId != null) {
            query = ""
            flashTab = 1
            selectedFlashId = null
            route = FlashRoute.LIST
            listTopTick += 1
            FlashBank.consumePendingRevealFlash(pendingRevealFlashId)
        }
    }

    VaporPageHost(
        targetState = route,
        label = "flashRoute",
        modifier = Modifier.fillMaxSize(),
        forward = { initial, target -> target.ordinal > initial.ordinal },
    ) { current ->
        when (current) {
            FlashRoute.LIST -> FlashListPage(
                flashTab = flashTab,
                onFlashTabChange = { flashTab = it },
                query = query,
                onQueryChange = { query = it },
                listTopTick = listTopTick,
                onScrollToTop = { listTopTick += 1 },
                onBack = onBack,
                onOpenFlash = { id ->
                    selectedFlashId = id
                    route = FlashRoute.DETAIL
                },
                onOpenTag = { id ->
                    selectedTagId = id
                    route = FlashRoute.TAG
                },
                onCreateTag = { route = FlashRoute.TAG_EDIT },
                onOpenSettings = { route = FlashRoute.SETTINGS },
            )
            FlashRoute.DETAIL -> FlashDetailPage(
                viewModel = viewModel,
                flashId = selectedFlashId.orEmpty(),
                embedded = true,
                onBack = {
                    selectedFlashId = null
                    route = FlashRoute.LIST
                },
                onEditFields = {
                    if (selectedFlashId != null) route = FlashRoute.FIELD_EDIT
                },
            )
            FlashRoute.FIELD_EDIT -> {
                val record = selectedFlashId?.let { id -> FlashBank.flashes.firstOrNull { it.id == id } }
                if (record != null) {
                    FlashFieldEditorPage(
                        record = record,
                        onBack = { route = FlashRoute.DETAIL },
                    )
                } else {
                    LaunchedEffect(Unit) { route = FlashRoute.DETAIL }
                }
            }
            FlashRoute.SETTINGS -> FlashSettingsPage(
                viewModel = viewModel,
                embedded = true,
                onBack = { route = FlashRoute.LIST },
            )
            FlashRoute.TAG -> KnowledgeTagEntriesPage(
                store = tagStore,
                tagId = selectedTagId.orEmpty(),
                embedded = true,
                onBack = { route = FlashRoute.LIST },
                onDeleted = { route = FlashRoute.LIST },
            )
            FlashRoute.TAG_EDIT -> KnowledgeTagEditorPage(
                store = tagStore,
                embedded = true,
                onBack = { route = FlashRoute.LIST },
                onCreated = { tag ->
                    selectedTagId = tag.id
                    route = FlashRoute.TAG
                },
            )
        }
    }
}

/** 闪记页签根页：搜索行（右侧添加图片 / ＋新建记录 / ⚙闪记设置）+「记录 / 待整理 / 已归档」三个左右切换的页签。 */
@Composable
private fun FlashListPage(
    flashTab: Int,
    onFlashTabChange: (Int) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    listTopTick: Int,
    onScrollToTop: () -> Unit,
    onBack: () -> Unit,
    onOpenFlash: (String) -> Unit,
    onOpenTag: (String) -> Unit,
    onCreateTag: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tagStore = remember { KnowledgeVault.get(context) }
    val tagRevision by tagStore.revision.collectAsState()
    var tags by remember { mutableStateOf<List<TagTemplate>>(emptyList()) }
    var tagEntries by remember { mutableStateOf<List<KbEntry>>(emptyList()) }
    val listState = rememberLazyListState()
    var uploading by remember { mutableStateOf(false) }
    var uploadError by remember { mutableStateOf<String?>(null) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        uploading = true
        uploadError = null
        scope.launch {
            val result = runCatching { FlashBank.importImage(context, uri) }
                .getOrElse { Result.failure(it) }
            uploading = false
            result.onSuccess {
                // 手动添加的闪记落在「待整理」：清掉搜索并切过去，新增后立刻能在列表里看到。
                uploadError = null
                onQueryChange("")
                onFlashTabChange(1)
                onScrollToTop()
            }.onFailure { uploadError = "上传失败：${it.message ?: "未知错误"}" }
        }
    }

    // 闪记列表、分析状态与标签模板对齐（statusTick 变化时重组）。
    @Suppress("UNUSED_VARIABLE")
    val flashTick = FlashBank.statusTick
    @Suppress("UNUSED_VARIABLE")
    val linkTick = FlashMemoryLinkStore.revision
    val flashes = FlashBank.flashes
    val analyzingIds = FlashBank.analyzingIds
    // 已归档 = 已经点过「记到 memory.md」的闪记（归档标记见 FlashMemoryLinkStore）；清空记忆时标记一起清掉，回到「待整理」。
    val archivedIds = remember(flashes, linkTick) {
        val appContext = context.applicationContext
        flashes.filter { FlashMemoryLinkStore.isSaved(appContext, it.id) }
            .mapTo(mutableSetOf()) { it.id }
    }

    // 进入闪记页签后才读取标签模板与已记入记录（懒加载）。
    LaunchedEffect(tagRevision) {
        tags = runCatching { tagStore.listTags() }.getOrDefault(emptyList())
        tagEntries = runCatching { tagStore.entries() }.getOrDefault(emptyList())
    }

    val needle = query.trim()
    val tagTemplates = remember(tags) { tags.associateBy { it.name } }
    // 每条闪记已记入的条目数（用来显示「已记入 N 条 / 未记入」）。
    val kbEntryCounts = remember(tagEntries) {
        tagEntries.mapNotNull { entry -> entry.noteId?.let { it to entry } }
            .groupingBy { it.first }
            .eachCount()
    }
    val filteredTags = if (needle.isEmpty()) tags else tags.filter {
        it.name.contains(needle, ignoreCase = true) || it.description.contains(needle, ignoreCase = true)
    }
    val filteredFlashes = if (needle.isEmpty()) flashes else flashes.filter { record ->
        record.title.contains(needle, ignoreCase = true) ||
            record.text.contains(needle, ignoreCase = true) ||
            record.aiSummary.orEmpty().contains(needle, ignoreCase = true) ||
            record.aiCategory.orEmpty().contains(needle, ignoreCase = true) ||
            record.sourceApp.orEmpty().contains(needle, ignoreCase = true)
    }
    val pendingFlashes = flashes.filter { it.id !in archivedIds }
    val archivedFlashes = flashes.filter { it.id in archivedIds }

    // 小帮手新增闪记 / 手动添加图片后让列表回到顶部，新闪记就在最上面。
    LaunchedEffect(listTopTick) {
        if (listTopTick > 0) listState.scrollToItem(0)
    }

    BackHandler(enabled = LocalHomeTabActive.current) { onBack() }

    VaporLazyPage(
        title = "闪记",
        onBack = onBack,
        listState = listState,
        contentPadding = PaddingValues(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        embedded = true,
        showToTop = true,
    ) {
        item(key = "flash-search") {
            VaultSearchRow(
                query = query,
                onQueryChange = onQueryChange,
                placeholder = "搜索记录和闪记",
            ) {
                // 手动添加闪记图片：列表非空时也一直可用（空态里的「手动上传」用同一套 imagePicker）。
                VaporIconButton(
                    icon = Icons.Outlined.AddPhotoAlternate,
                    contentDescription = "添加闪记图片",
                    enabled = !uploading,
                    onClick = { imagePicker.launch("image/*") },
                )
                VaporIconButton(
                    icon = VaporIcons.Add,
                    contentDescription = "新建记录",
                    onClick = onCreateTag,
                )
                VaporIconButton(
                    icon = VaporIcons.Settings,
                    contentDescription = "闪记设置",
                    onClick = onOpenSettings,
                )
            }
        }
        if (uploading || uploadError != null) {
            item(key = "flash-upload-status") {
                VaporText(
                    text = if (uploading) "正在保存图片…" else uploadError.orEmpty(),
                    modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 4.dp),
                    style = VaporType.Caption.copy(lineHeight = 18.sp),
                    color = if (uploading) VaporColors.TextTertiary else VaporColors.Error,
                )
            }
        }
        if (needle.isNotEmpty()) {
            // 搜索时仍按整页搜：上方是按类型聚合的记录，下方是全部匹配的闪记。
            item(key = "tag-group") {
                VaporGroupTitle(
                    title = "记录",
                    aside = if (filteredTags.isEmpty()) null else "${filteredTags.size} 个",
                    ghost = VaporIcons.Tag,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (filteredTags.isEmpty()) {
                item(key = "tag-empty") {
                    VaporText(
                        text = "没有匹配「$needle」的记录",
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
            item(key = "flash-group") {
                VaporGroupTitle(
                    title = "搜索结果",
                    aside = "${filteredFlashes.size} / ${flashes.size} 条",
                    ghost = VaporGhostIcons.Bolt,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (filteredFlashes.isEmpty()) {
                item(key = "flash-empty") {
                    VaporEmptyState(
                        title = "没有匹配「$needle」的闪记",
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            } else {
                items(filteredFlashes.size, key = { index -> filteredFlashes[index].id }) { index ->
                    val flash = filteredFlashes[index]
                    FlashCard(
                        record = flash,
                        template = flash.aiCategory?.takeIf { it.isNotBlank() }?.let { tagTemplates[it] },
                        entryCount = kbEntryCounts[flash.id] ?: 0,
                        analyzing = flash.id in analyzingIds,
                        onClick = { onOpenFlash(flash.id) },
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
            }
        } else {
            item(key = "flash-tabs") {
                VaporSegmentedTabs(
                    tabs = listOf("记录", "待整理", "已归档"),
                    selectedIndex = flashTab,
                    onSelect = onFlashTabChange,
                    modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                )
            }
            when (flashTab) {
                0 -> {
                    if (tags.isEmpty()) {
                        item(key = "tag-empty") {
                            VaporText(
                                text = "还没有记录",
                                modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 8.dp),
                                style = VaporType.Caption.copy(lineHeight = 18.sp),
                                color = VaporColors.TextTertiary,
                            )
                        }
                    } else {
                        tags.forEach { tag ->
                            item(key = "tag-card-" + tag.id) {
                                val entries = tagEntries.filter { it.tagId == tag.id }
                                KnowledgeTagSummaryCard(tag = tag, entries = entries, onClick = { onOpenTag(tag.id) })
                            }
                        }
                    }
                }
                1 -> {
                    if (flashes.isEmpty()) {
                        item(key = "flash-empty") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    VaporText(
                                        text = "还没有闪记",
                                        style = VaporType.ItemHeadline,
                                        color = VaporColors.OnSurface,
                                    )
                                    val error = uploadError
                                    if (error != null) {
                                        VaporText(
                                            text = error,
                                            modifier = Modifier.padding(top = 6.dp),
                                            style = VaporType.ItemSupporting,
                                            color = VaporColors.Error,
                                        )
                                    }
                                }
                                VaporButton(
                                    text = if (uploading) "上传中…" else "手动上传",
                                    onClick = { imagePicker.launch("image/*") },
                                    enabled = !uploading,
                                    style = VaporButtonStyle.Ghost,
                                    modifier = Modifier.width(92.dp),
                                )
                            }
                        }
                    } else if (pendingFlashes.isEmpty()) {
                        item(key = "flash-pending-empty") {
                            VaporText(
                                text = "都整理完了，没有待整理的闪记",
                                modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 8.dp),
                                style = VaporType.Caption.copy(lineHeight = 18.sp),
                                color = VaporColors.TextTertiary,
                            )
                        }
                    } else {
                        items(pendingFlashes.size, key = { index -> pendingFlashes[index].id }) { index ->
                            val flash = pendingFlashes[index]
                            FlashCard(
                                record = flash,
                                template = flash.aiCategory?.takeIf { it.isNotBlank() }?.let { tagTemplates[it] },
                                entryCount = kbEntryCounts[flash.id] ?: 0,
                                analyzing = flash.id in analyzingIds,
                                onClick = { onOpenFlash(flash.id) },
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                    }
                }
                else -> {
                    if (archivedFlashes.isEmpty()) {
                        item(key = "flash-archived-empty") {
                            VaporText(
                                text = "还没有归档的闪记",
                                modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 8.dp),
                                style = VaporType.Caption.copy(lineHeight = 18.sp),
                                color = VaporColors.TextTertiary,
                            )
                        }
                    } else {
                        items(archivedFlashes.size, key = { index -> archivedFlashes[index].id }) { index ->
                            val flash = archivedFlashes[index]
                            FlashCard(
                                record = flash,
                                template = flash.aiCategory?.takeIf { it.isNotBlank() }?.let { tagTemplates[it] },
                                entryCount = kbEntryCounts[flash.id] ?: 0,
                                analyzing = flash.id in analyzingIds,
                                onClick = { onOpenFlash(flash.id) },
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}