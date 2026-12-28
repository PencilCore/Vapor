// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.knowledge.KbEntry
import studio.unl.vapor.knowledge.RecordFieldAssistant
import studio.unl.vapor.knowledge.TagField
import studio.unl.vapor.knowledge.TagFormat
import studio.unl.vapor.knowledge.TagKnowledgeStore
import studio.unl.vapor.knowledge.TagTemplate
import studio.unl.vapor.ui.components.LocalHomeTabActive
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
import studio.unl.vapor.ui.components.VaporItem
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporScrollPage
import studio.unl.vapor.ui.components.VaporSwitchRow
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporLogoLoadingState
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

/**
 * 记录（模板驱动的通用记录流程，kb_entry）界面部分：入口只在「库 → 闪记 → 记录」，知识库页只放资料、不显示记录。
 * - [KnowledgeTagSummaryCard]：闪记页「记录」分区的记录行卡片；
 * - [KnowledgeTagEntriesPage]：某个记录下的条目列表（按字段渲染、概览、删除、自动归档开关）；
 * - [KnowledgeTagEditorPage]：新建记录（名称 + 说明，字段由 AI 生成或直接选常用预设）。
 * 视觉沿用知识库列表页的卡片语言：Surface1 底 + ComposerBorder 细描边 + VaporCorners.Soft。
 */

/** 记录的时间：优先用模板里的日期时间字段，其次 createdAt。 */
internal fun tagEntryTime(template: TagTemplate?, entry: KbEntry): Long {
    val dateField = template?.fields?.firstOrNull { it.type == TagField.TYPE_DATETIME }
    val raw = dateField?.let { entry.fields[it.key] }
        ?: listOf("time", "date", "occurredAt", "startAt").asSequence().mapNotNull { entry.fields[it] }.firstOrNull()
    return TagFormat.parseDateMillis(raw) ?: entry.createdAt
}

/** 知识库首页的标签行：与记忆库条目的卡片样式一致（Surface1 底 + 细描边），图标 + 标签名 + 描述 + 「N 条记录 · 本月概览」。 */
@Composable
internal fun KnowledgeTagSummaryCard(tag: TagTemplate, entries: List<KbEntry>, onClick: () -> Unit) {
    val overview = remember(tag, entries) {
        runCatching { TagKnowledgeStore.overviewOf(tag, entries) }.getOrNull()
    }
    VaporItem(
        modifier = Modifier.padding(bottom = 6.dp),
        onClick = onClick,
        twoLine = true,
        backgroundColor = VaporColors.Surface1,
    ) {
        val itemColors = colors
        Box(
            modifier = Modifier.size(40.dp).clip(VaporCorners.Soft).background(VaporColors.PrimaryTint),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = VaporIcons.Tag,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = VaporColors.Primary,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            VaporText(text = tag.name, style = VaporType.ItemHeadline, color = itemColors.content, maxLines = 1)
            if (tag.description.isNotBlank()) {
                VaporText(text = tag.description, style = VaporType.Caption, color = itemColors.supporting, maxLines = 1)
            }
            val monthText = overview?.let { "${it.title} ${it.value} · ${it.detail}" }
            val stat = buildString {
                append("${entries.size} 条记录")
                if (monthText != null) append(" · $monthText")
                if (!tag.autoAnalyze) append(" · 自动归档已关")
            }
            VaporText(text = stat, style = VaporType.Caption, color = itemColors.supporting, maxLines = 1)
        }
        VaporChevron(color = itemColors.trailing)
    }
}

/** 某个标签下的全部记录：概览、自动记入开关、按模板渲染的记录卡片。 */
@Composable
internal fun KnowledgeTagEntriesPage(
    store: TagKnowledgeStore,
    tagId: String,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    embedded: Boolean = false,
) {
    val revision by store.revision.collectAsState()
    val scope = rememberCoroutineScope()
    var template by remember { mutableStateOf<TagTemplate?>(null) }
    var entries by remember { mutableStateOf<List<KbEntry>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<KbEntry?>(null) }
    var confirmTagDelete by remember { mutableStateOf(false) }

    LaunchedEffect(tagId, revision) {
        val current = runCatching { store.findTag(tagId) }.getOrNull()
            ?: runCatching { store.listTags().firstOrNull { it.id == tagId } }.getOrNull()
        template = current
        entries = if (current != null) runCatching { store.entriesByTag(current.id) }.getOrDefault(emptyList()) else emptyList()
        loaded = true
    }
    LaunchedEffect(loaded) {
        if (loaded && template == null) onDeleted()
    }
    BackHandler(enabled = LocalHomeTabActive.current) { onBack() }

    val tag = template
    if (tag == null) {
        VaporLazyPage(
            title = "记录",
            onBack = if (embedded) null else onBack,
            contentPadding = vaporSettingsContentPadding(),
            embedded = embedded,
        ) {
            if (embedded) item(key = "tag-bar") { KnowledgeEmbeddedBar(title = "记录", onBack = onBack) }
            if (!loaded) {
                item(key = "tag-loading") {
                    VaporLogoLoadingState(modifier = Modifier.padding(top = 32.dp), verticalPadding = 32.dp)
                }
            }
        }
        return
    }

    val overview = remember(tag, entries) { runCatching { TagKnowledgeStore.overviewOf(tag, entries) }.getOrNull() }

    VaporLazyPage(
        title = tag.name,
        onBack = if (embedded) null else onBack,
        actions = {
            if (!embedded) {
                VaporIconButton(
                    icon = Icons.Outlined.Delete,
                    contentDescription = VaporI18n.localize("删除记录"),
                    onClick = { confirmTagDelete = true },
                )
            }
        },
        contentPadding = vaporSettingsContentPadding(),
        embedded = embedded,
    ) {
        if (embedded) {
            item(key = "tag-bar") {
                KnowledgeEmbeddedBar(
                    title = tag.name,
                    onBack = onBack,
                    actions = {
                        VaporIconButton(
                            icon = Icons.Outlined.Delete,
                            contentDescription = VaporI18n.localize("删除记录"),
                            onClick = { confirmTagDelete = true },
                        )
                    },
                )
            }
        }
        if (overview != null) {
            item(key = "tag-overview") {
                VaporCard(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        VaporText(text = overview.title, style = VaporType.ItemSupporting, color = VaporColors.OnSurfaceVariant)
                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VaporText(text = overview.value, style = VaporType.PageTitle, color = VaporColors.OnSurface)
                            VaporText(
                                text = overview.detail,
                                style = VaporType.BodySmall,
                                color = VaporColors.OnSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                        overview.shares.take(5).forEach { (name, share) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                VaporText(
                                    text = name,
                                    style = VaporType.Caption,
                                    color = VaporColors.OnSurfaceVariant,
                                    maxLines = 1,
                                    modifier = Modifier.width(52.dp),
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(4.dp)
                                        .clip(VaporCorners.Soft)
                                        .background(VaporColors.SurfaceContainerHighest),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(share.toFloat().coerceIn(0f, 1f))
                                            .height(4.dp)
                                            .background(VaporColors.Primary),
                                    )
                                }
                                VaporText(
                                    text = "${(share * 100).roundToInt()}%",
                                    style = VaporType.Caption,
                                    color = VaporColors.TextTertiary,
                                    modifier = Modifier.width(36.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "tag-info") {
            VaporText(
                text = tag.description.ifBlank { "按字段记录「${tag.name}」" },
                style = VaporType.BodySmall,
                color = VaporColors.OnSurfaceVariant,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
            )
            VaporText(
                text = "字段：" + tag.fields.joinToString(" · ") { f ->
                    buildString {
                        append(f.label)
                        if (f.type == TagField.TYPE_NUMBER && f.unit.isNotBlank()) append("(${f.unit})")
                        if (f.required) append("*")
                    }
                },
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
            )
        }

        item(key = "tag-auto") {
            VaporSwitchRow(
                title = "闪记命中后自动归档",
                checked = tag.autoAnalyze,
                onCheckedChange = { checked ->
                    scope.launch {
                        runCatching { store.updateTag(tag.copy(autoAnalyze = checked)) }
                    }
                },
                icon = VaporGhostIcons.Bolt,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        item(key = "tag-entries-title") {
            VaporGroupTitle(
                title = "记录",
                aside = "${entries.size} 条",
                ghost = VaporGhostIcons.History,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        if (entries.isEmpty()) {
            item(key = "tag-entries-empty") {
                VaporEmptyState(
                    title = "还没有记录",
                )
            }
        } else {
            items(entries.size, key = { index -> entries[index].id }) { index ->
                TagEntryCard(
                    template = tag,
                    entry = entries[index],
                    onDelete = { pendingDelete = entries[index] },
                )
            }
        }
    }

    pendingDelete?.let { entry ->
        VaporConfirmDialog(
            title = "删除这条记录？",
            message = "删除这条记录，来源闪记不受影响。",
            confirmText = "删除",
            onConfirm = {
                pendingDelete = null
                scope.launch { runCatching { store.deleteEntry(entry.id) } }
            },
            onDismiss = { pendingDelete = null },
            danger = true,
        )
    }
    if (confirmTagDelete) {
        VaporConfirmDialog(
            title = "删除记录「${tag.name}」？",
            message = "下面的 ${entries.size} 条记录会一并删除，闪记原文保留。",
            confirmText = "删除记录",
            onConfirm = {
                confirmTagDelete = false
                scope.launch {
                    runCatching { store.deleteTag(tag.id) }
                    onDeleted()
                }
            },
            onDismiss = { confirmTagDelete = false },
            danger = true,
        )
    }
}

/** 单条记录卡片：时间 / 自动标记 / 删除按钮 + 按模板顺序渲染的字段行 + 来源闪记。 */
@Composable
private fun TagEntryCard(template: TagTemplate, entry: KbEntry, onDelete: () -> Unit) {
    VaporCard(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VaporText(
                    text = TagFormat.formatTime(tagEntryTime(template, entry)),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (entry.auto) {
                    VaporChip(text = "自动", small = true, modifier = Modifier.padding(end = 6.dp))
                } else {
                    VaporChip(text = "手动", small = true, modifier = Modifier.padding(end = 6.dp))
                }
                VaporIconButton(
                    icon = Icons.Outlined.Delete,
                    contentDescription = VaporI18n.localize("删除记录"),
                    onClick = onDelete,
                    buttonSize = 34.dp,
                    iconSize = 18.dp,
                    tint = VaporColors.TextTertiary,
                )
            }
            val ordered = template.fields.filter { !entry.fields[it.key].isNullOrBlank() }
            if (ordered.isEmpty()) {
                VaporText(
                    text = "（没有识别到字段）",
                    style = VaporType.BodySmall,
                    color = VaporColors.TextTertiary,
                )
            }
            ordered.forEach { field ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    VaporText(
                        text = field.label,
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.width(76.dp),
                    )
                    VaporText(
                        text = TagFormat.fieldValue(field, entry.fields[field.key].orEmpty()),
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            // 模板之外的额外字段（比如模板后来改了字段 key）：也展示出来，不丢数据
            entry.fields.filterKeys { key -> template.field(key) == null }.forEach { (key, value) ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    VaporText(
                        text = key,
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.width(76.dp),
                    )
                    VaporText(
                        text = value,
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            val source = when {
                !entry.noteTitle.isNullOrBlank() -> "来自闪记 · ${entry.noteTitle}"
                !entry.rawText.isNullOrBlank() -> "原文：${entry.rawText.take(48)}"
                else -> null
            }
            if (source != null) {
                VaporText(
                    text = source,
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

// ====================== 新建记录 ======================

/** 常用记录预设：点一下直接建好，不用填字段。 */
internal data class RecordPreset(val name: String, val fields: List<TagField>)

internal val recordPresets: List<RecordPreset> = listOf(
    RecordPreset(
        "待办",
        listOf(
            TagField(key = "content", label = "事项"),
            TagField(key = "due", label = "截止时间", type = TagField.TYPE_DATETIME),
            TagField(key = "done", label = "已完成", type = TagField.TYPE_BOOL),
        ),
    ),
    RecordPreset(
        "体重",
        listOf(
            TagField(key = "weight", label = "体重", type = TagField.TYPE_NUMBER, unit = "kg"),
            TagField(key = "date", label = "日期", type = TagField.TYPE_DATETIME),
        ),
    ),
    RecordPreset(
        "吃药",
        listOf(
            TagField(key = "medicine", label = "药名"),
            TagField(key = "dose", label = "剂量"),
            TagField(key = "time", label = "时间", type = TagField.TYPE_DATETIME),
        ),
    ),
    RecordPreset(
        "车牌",
        listOf(
            TagField(key = "plate", label = "车牌号"),
            TagField(key = "note", label = "备注"),
        ),
    ),
    RecordPreset(
        "快递",
        listOf(
            TagField(key = "item", label = "物品"),
            TagField(key = "company", label = "快递公司"),
            TagField(key = "code", label = "取件码"),
        ),
    ),
)

/** 字段草稿：界面上只让用户改中文名；key / 类型 / 单位来自预设或 AI，不暴露。 */
private data class FieldDraft(
    val label: String = "",
    val base: TagField? = null,
) {
    fun toTagField(): TagField? {
        val clean = label.trim()
        if (clean.isEmpty()) return null
        val source = base ?: TagField(key = "", label = clean)
        return source.copy(
            label = clean,
            // 必填由 AI 猜的也不露出，统一当可选，避免闪记少一个字段就记不进去。
            required = false,
        )
    }
}

/** 新建记录：名称是唯一必填项；字段由 AI 生成，也可以点常用预设一键建好。 */
@Composable
internal fun KnowledgeTagEditorPage(
    store: TagKnowledgeStore,
    onBack: () -> Unit,
    onCreated: (TagTemplate) -> Unit,
    embedded: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var drafts by remember { mutableStateOf<List<FieldDraft>>(emptyList()) }
    var generating by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var presetBusy by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = LocalHomeTabActive.current) { onBack() }

    suspend fun generateDrafts(): List<FieldDraft> {
        val settings = withContext(Dispatchers.IO) { SettingsStore(context).load() }
        val fields = withContext(Dispatchers.IO) {
            RecordFieldAssistant.generate(settings, name.trim(), description.trim())
        }
        return fields.map { FieldDraft(label = it.label, base = it) }
    }

    fun startGenerate() {
        if (generating || saving || name.isBlank()) return
        generating = true
        error = null
        scope.launch {
            val generated = generateDrafts()
            generating = false
            if (generated.isEmpty()) {
                error = "没能生成字段，请手动添加字段或稍后再试"
            } else {
                drafts = generated
            }
        }
    }

    fun save() {
        if (saving || generating || name.isBlank()) return
        saving = true
        error = null
        scope.launch {
            var rows = drafts
            if (rows.none { it.label.isNotBlank() }) {
                generating = true
                rows = generateDrafts()
                generating = false
                // 没配模型或生成失败时兜底给一个通用字段，照样能记。
                if (rows.isEmpty()) rows = listOf(FieldDraft("内容"))
                drafts = rows
            }
            val fields = rows.mapNotNull { it.toTagField() }
            if (fields.isEmpty()) {
                saving = false
                error = "至少保留一个字段名"
                return@launch
            }
            val result = runCatching {
                store.createTag(name.trim(), description.trim(), fields, autoAnalyze = true)
            }.getOrElse { Result.failure(it) }
            saving = false
            result.fold(
                onSuccess = { onCreated(it) },
                onFailure = { error = (it.message ?: "创建失败").replace("标签", "记录") },
            )
        }
    }

    fun createPreset(preset: RecordPreset) {
        if (presetBusy != null || saving || generating) return
        presetBusy = preset.name
        error = null
        scope.launch {
            val existing = runCatching { store.findTag(preset.name) }.getOrNull()
            if (existing != null) {
                presetBusy = null
                onCreated(existing)
                return@launch
            }
            val result = runCatching {
                store.createTag(preset.name, "", preset.fields, autoAnalyze = true)
            }.getOrElse { Result.failure(it) }
            presetBusy = null
            result.fold(
                onSuccess = { onCreated(it) },
                onFailure = { error = (it.message ?: "创建失败").replace("标签", "记录") },
            )
        }
    }

    val saveLabel = if (saving || generating) "保存中…" else "保存"

    VaporScrollPage(
        title = "新建记录",
        onBack = if (embedded) null else onBack,
        actions = {
            if (!embedded) {
                VaporTextButton(
                    text = saveLabel,
                    enabled = !saving && !generating && name.isNotBlank(),
                    onClick = { save() },
                )
            }
        },
        embedded = embedded,
    ) {
        if (embedded) {
            KnowledgeEmbeddedBar(
                title = "新建记录",
                onBack = onBack,
                actions = {
                    VaporTextButton(
                        text = saveLabel,
                        enabled = !saving && !generating && name.isNotBlank(),
                        onClick = { save() },
                    )
                },
            )
        }

        VaporGroupTitle(
            title = "常用记录",
            ghost = VaporGhostIcons.Bolt,
            modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            recordPresets.forEach { preset ->
                VaporChip(
                    text = preset.name,
                    selected = false,
                    onClick = { createPreset(preset) },
                    small = false,
                )
            }
        }

        VaporGroupTitle(
            title = "自己建一个",
            ghost = VaporGhostIcons.Edit,
            modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
        )
        VaporText(
            text = "名称",
            style = VaporType.Caption,
            color = VaporColors.OnSurfaceVariant,
            modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
        )
        VaporTextField(
            value = name,
            onValueChange = { name = it.take(16) },
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            placeholder = "如 体重、吃药、车牌",
        )
        VaporText(
            text = "说明（可选）",
            style = VaporType.Caption,
            color = VaporColors.OnSurfaceVariant,
            modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
        )
        VaporTextField(
            value = description,
            onValueChange = { description = it.take(60) },
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            placeholder = "如 记录每次称重的体重",
        )

        VaporGroupTitle(
            title = "字段",
            aside = if (drafts.isEmpty()) null else "${drafts.size} 个",
            ghost = VaporGhostIcons.Edit,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (drafts.isNotEmpty()) {
            drafts.forEachIndexed { index, draft ->
                FieldDraftRow(
                    draft = draft,
                    onChange = { updated ->
                        drafts = drafts.toMutableList().also { it[index] = updated }
                    },
                    onRemove = {
                        drafts = drafts.filterIndexed { i, _ -> i != index }
                    },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporButton(
                text = "添加字段",
                onClick = { drafts = drafts + FieldDraft() },
                style = VaporButtonStyle.Ghost,
                modifier = Modifier.weight(1f),
            )
            VaporButton(
                text = if (generating) "生成中…" else "AI 生成字段",
                onClick = { startGenerate() },
                enabled = !generating && !saving && name.isNotBlank(),
                style = VaporButtonStyle.Ghost,
                modifier = Modifier.weight(1f),
            )
        }
        error?.let {
            VaporText(
                text = it,
                style = VaporType.BodySmall,
                color = VaporColors.Error,
                modifier = Modifier.padding(start = 2.dp, top = 8.dp),
            )
        }
    }
}

@Composable
private fun FieldDraftRow(
    draft: FieldDraft,
    onChange: (FieldDraft) -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        VaporTextField(
            value = draft.label,
            onValueChange = { onChange(draft.copy(label = it.take(16))) },
            modifier = Modifier.weight(1f),
            placeholder = "字段名，如 金额",
        )
        VaporIconButton(
            icon = Icons.Outlined.Delete,
            contentDescription = VaporI18n.localize("删除"),
            onClick = onRemove,
            buttonSize = 34.dp,
            iconSize = 18.dp,
            tint = VaporColors.TextTertiary,
        )
    }
}
