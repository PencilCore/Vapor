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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Note
import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pencilcore.vapor.knowledge.ChunkStrategy
import com.pencilcore.vapor.knowledge.KnowledgeBaseInfo
import com.pencilcore.vapor.knowledge.KnowledgeHit
import com.pencilcore.vapor.knowledge.KnowledgeItemInfo
import com.pencilcore.vapor.knowledge.KnowledgeItemStatus
import com.pencilcore.vapor.knowledge.KnowledgeItemType
import com.pencilcore.vapor.knowledge.ScoreKind
import kotlinx.coroutines.launch
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.knowledge.KnowledgeRepository
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporCard
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporInputDialog
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporListItem
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSwitchRow
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporLogoLoadingState
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressScale
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import java.util.Locale

internal fun knowledgeItemStatusLabel(status: KnowledgeItemStatus): String = when (status) {
    KnowledgeItemStatus.PREPARING -> "准备中"
    KnowledgeItemStatus.PROCESSING -> "解析中"
    KnowledgeItemStatus.READING -> "读取中"
    KnowledgeItemStatus.EMBEDDING -> "向量化中"
    KnowledgeItemStatus.COMPLETED -> "已完成"
    KnowledgeItemStatus.FAILED -> "失败"
    KnowledgeItemStatus.DELETING -> "删除中"
}

internal fun knowledgeItemTypeLabel(type: KnowledgeItemType): String = when (type) {
    KnowledgeItemType.FILE -> "文件"
    KnowledgeItemType.NOTE -> "笔记"
    KnowledgeItemType.URL -> "链接"
    KnowledgeItemType.DIRECTORY -> "目录"
}

internal fun knowledgeStatusSummary(status: KnowledgeItemStatus, error: String?): String {
    val base = knowledgeItemStatusLabel(status)
    if (status == KnowledgeItemStatus.FAILED && !error.isNullOrBlank()) return "$base · ${error.take(80)}"
    return base
}

@Composable
internal fun KnowledgeGlobalSettingsPage(
    repository: KnowledgeRepository,
    settings: KnowledgeSettings,
    onChange: (KnowledgeSettings) -> Unit,
    onBack: () -> Unit,
    embedded: Boolean = false,
) {
    val clamped = settings.clamped()

    VaporLazyPage(
        title = "知识库设置",
        onBack = if (embedded) null else onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        embedded = embedded,
    ) {
        if (embedded) {
            item(key = "kb-embedded-bar") { KnowledgeEmbeddedBar(title = "知识库设置", onBack = onBack) }
        }
        item(key = "kb-switch-enabled") {
            VaporSwitchRow(
                title = "启用知识库",
                checked = clamped.enabled,
                icon = Icons.Outlined.Bookmarks,
                onCheckedChange = { onChange(clamped.copy(enabled = it)) },
            )
        }
        item(key = "kb-switch-auto") {
            VaporSwitchRow(
                title = "对话时自动参考资料",
                checked = clamped.autoInject,
                enabled = clamped.enabled,
                icon = Icons.Outlined.Search,
                onCheckedChange = { onChange(clamped.copy(autoInject = it)) },
            )
        }
        item(key = "kb-budget-title") {
            VaporGroupTitle(title = "参考方式", ghost = VaporGhostIcons.Tune, modifier = Modifier.padding(top = 8.dp))
        }
        item(key = "kb-budget-chars") {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                VaporText("每次最多塞进对话多少字", style = VaporType.ItemHeadline)
                VaporText(
                    "当前 ${clamped.maxInjectChars} 字（1000–30000）",
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    VaporChip(text = "-2000", onClick = {
                        onChange(clamped.copy(maxInjectChars = clamped.maxInjectChars - 2000).clamped())
                    })
                    VaporChip(text = "+2000", onClick = {
                        onChange(clamped.copy(maxInjectChars = clamped.maxInjectChars + 2000).clamped())
                    })
                    VaporChip(text = "恢复默认", onClick = {
                        onChange(clamped.copy(maxInjectChars = 12000).clamped())
                    })
                }
            }
        }
        item(key = "kb-budget-topk") {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                VaporText("默认最多参考几条", style = VaporType.ItemHeadline)
                VaporText(
                    "当前 ${clamped.defaultTopK}（1–20）",
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    VaporChip(text = "-1", onClick = {
                        onChange(clamped.copy(defaultTopK = clamped.defaultTopK - 1).clamped())
                    })
                    VaporChip(text = "+1", onClick = {
                        onChange(clamped.copy(defaultTopK = clamped.defaultTopK + 1).clamped())
                    })
                    VaporChip(text = "恢复默认", onClick = {
                        onChange(clamped.copy(defaultTopK = 5).clamped())
                    })
                }
            }
        }
    }
}

@Composable
internal fun KnowledgeEditPage(
    repository: KnowledgeRepository,
    baseId: String?,
    providers: List<ProviderProfile>,
    onBack: () -> Unit,
    onSaved: (String) -> Unit,
    embedded: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val editing = baseId != null
    var loaded by remember(baseId) { mutableStateOf(!editing) }
    var loadFailed by remember(baseId) { mutableStateOf(false) }

    var name by remember(baseId) { mutableStateOf("") }
    var description by remember(baseId) { mutableStateOf("") }
    var chunkSize by remember(baseId) { mutableStateOf("1024") }
    var chunkOverlap by remember(baseId) { mutableStateOf("200") }
    var documentCount by remember(baseId) { mutableStateOf("5") }
    var threshold by remember(baseId) { mutableStateOf("") }
    var separator by remember(baseId) { mutableStateOf("\\n\\n") }
    var strategy by remember(baseId) { mutableStateOf("structured") }
    var embeddingProviderId by remember(baseId) { mutableStateOf<String?>(null) }
    var embeddingModelId by remember(baseId) { mutableStateOf<String?>(null) }
    var embeddingDimensions by remember(baseId) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(baseId) {
        if (baseId == null) return@LaunchedEffect
        val base = runCatching { repository.listAllBases().firstOrNull { it.id == baseId } }.getOrNull()
        if (base == null) {
            loadFailed = true
            loaded = true
            return@LaunchedEffect
        }
        name = base.name
        description = base.description
        chunkSize = base.chunkSize.toString()
        chunkOverlap = base.chunkOverlap.toString()
        documentCount = base.documentCount.toString()
        threshold = base.threshold?.toString().orEmpty()
        separator = base.chunkSeparator
        strategy = base.chunkStrategy.wire
        embeddingProviderId = base.embeddingProviderId
        embeddingModelId = base.embeddingModelId
        embeddingDimensions = base.embeddingDimensions?.toString().orEmpty()
        loaded = true
    }

    val modelChoices = remember(providers) {
        providers.filter { it.enabled }.flatMap { provider ->
            provider.enabledModels.map { model -> provider to model }
        }
    }

    val editTitle = if (editing) "编辑知识库" else "新建知识库"
    VaporLazyPage(
        title = editTitle,
        onBack = if (embedded) null else onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        embedded = embedded,
    ) {
        if (embedded) {
            item(key = "edit-embedded-bar") { KnowledgeEmbeddedBar(title = editTitle, onBack = onBack) }
        }
        if (!loaded) {
            item(key = "edit-loading") {
                VaporLogoLoadingState(verticalPadding = 24.dp)
            }
        } else if (loadFailed) {
            item(key = "edit-missing") {
                VaporEmptyState("知识库不存在或已删除", modifier = Modifier.padding(vertical = 24.dp))
            }
        } else {
            item(key = "edit-basic-title") {
                VaporGroupTitle(title = "基本信息", ghost = VaporGhostIcons.Folder, modifier = Modifier.padding(top = 8.dp))
            }
            item(key = "edit-name") {
                KnowledgeField(label = "名称", value = name, onValueChange = { name = it.take(80) }, placeholder = "例如：课程资料")
            }
            item(key = "edit-desc") {
                KnowledgeField(
                    label = "描述（可选）",
                    value = description,
                    onValueChange = { description = it.take(300) },
                    placeholder = "这个知识库放什么内容",
                    singleLine = false,
                    minLines = 2,
                )
            }
            item(key = "edit-embed-title") {
                VaporGroupTitle(title = "语义模型（可选）", ghost = VaporGhostIcons.Tune)
            }
            item(key = "edit-embed-none") {
                VaporChip(
                    text = "不用（只按关键词找）",
                    selected = embeddingProviderId == null || embeddingModelId == null,
                    onClick = {
                        embeddingProviderId = null
                        embeddingModelId = null
                        embeddingDimensions = ""
                    },
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
            }
            if (modelChoices.isEmpty()) {
                item(key = "edit-embed-empty") {
                    VaporText(
                        text = "还没有可用的模型",
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                        modifier = Modifier.padding(horizontal = 14.dp),
                    )
                }
            } else {
                item(key = "edit-embed-models") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        modelChoices.forEach { (provider, model) ->
                            val selected = embeddingProviderId == provider.id && embeddingModelId == model.modelId
                            VaporChip(
                                text = "${provider.name} · ${model.title}",
                                selected = selected,
                                onClick = {
                                    if (selected) {
                                        embeddingProviderId = null
                                        embeddingModelId = null
                                        embeddingDimensions = ""
                                    } else {
                                        embeddingProviderId = provider.id
                                        embeddingModelId = model.modelId
                                        embeddingDimensions = ""
                                    }
                                },
                            )
                        }
                    }
                }
            }
            if (embeddingProviderId != null && embeddingModelId != null) {
                item(key = "edit-embed-dims") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        KnowledgeField(
                            label = "向量维度（一般留空，会自动探测）",
                            value = embeddingDimensions,
                            onValueChange = { embeddingDimensions = it.filter(Char::isDigit).take(6) },
                            placeholder = "例如 1536",
                        )
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VaporTextButton(
                                text = if (busy) "探测中…" else "探测维度",
                                enabled = !busy,
                                onClick = {
                                    val pid = embeddingProviderId ?: return@VaporTextButton
                                    val mid = embeddingModelId ?: return@VaporTextButton
                                    scope.launch {
                                        busy = true
                                        repository.probeEmbedding(pid, mid)
                                            .onSuccess {
                                                embeddingDimensions = it.toString()
                                                notice = "探测成功：$it 维"
                                            }
                                            .onFailure { notice = it.message ?: "探测失败" }
                                        busy = false
                                    }
                                },
                            )
                            if (notice != null) {
                                VaporText(notice.orEmpty(), style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                            }
                        }
                    }
                }
            }
            item(key = "edit-chunk-title") {
                VaporGroupTitle(title = "整理与参考方式", ghost = VaporGhostIcons.Tune)
            }
            item(key = "edit-strategy") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporChip(
                        text = "按段落 / 标题切分",
                        selected = strategy == ChunkStrategy.STRUCTURED.wire,
                        onClick = { strategy = ChunkStrategy.STRUCTURED.wire },
                    )
                    VaporChip(
                        text = "按分隔符切分",
                        selected = strategy == ChunkStrategy.DELIMITER.wire,
                        onClick = { strategy = ChunkStrategy.DELIMITER.wire },
                    )
                }
            }
            item(key = "edit-chunk-size") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    KnowledgeField(
                        label = "每段大概多少字",
                        value = chunkSize,
                        onValueChange = { chunkSize = it.filter(Char::isDigit).take(5) },
                        modifier = Modifier.weight(1f),
                    )
                    KnowledgeField(
                        label = "段与段重叠字数",
                        value = chunkOverlap,
                        onValueChange = { chunkOverlap = it.filter(Char::isDigit).take(5) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (strategy == ChunkStrategy.DELIMITER.wire) {
                item(key = "edit-separator") {
                    KnowledgeField(
                        label = "分隔符（支持 \\n、\\t 转义）",
                        value = separator,
                        onValueChange = { separator = it.take(16) },
                        placeholder = "\\n\\n",
                    )
                }
            }
            item(key = "edit-topk") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    KnowledgeField(
                        label = "最多参考几条（1–20）",
                        value = documentCount,
                        onValueChange = { documentCount = it.filter(Char::isDigit).take(2) },
                        modifier = Modifier.weight(1f),
                    )
                    KnowledgeField(
                        label = "多相关才参考（0–1，留空不限制）",
                        value = threshold,
                        onValueChange = { threshold = it.filter { ch -> ch.isDigit() || ch == '.' }.take(6) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            item(key = "edit-actions") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (notice != null) {
                        VaporText(notice.orEmpty(), style = VaporType.BodySmall, color = VaporColors.OnSurfaceVariant)
                    }
                    VaporButton(
                        text = if (busy) "保存中…" else if (editing) "保存并应用" else "创建知识库",
                        enabled = !busy && name.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val cs = chunkSize.toIntOrNull() ?: 1024
                            val overlap = chunkOverlap.toIntOrNull() ?: 200
                            val count = documentCount.toIntOrNull() ?: 5
                            val thresholdValue = threshold.trim().toDoubleOrNull()
                            val dims = embeddingDimensions.trim().toIntOrNull()
                            val strategyEnum = ChunkStrategy.entries.firstOrNull { it.wire == strategy } ?: ChunkStrategy.STRUCTURED
                            val input = KnowledgeRepository.BaseConfigInput(
                                name = name.trim(),
                                description = description.trim(),
                                embeddingProviderId = embeddingProviderId,
                                embeddingModelId = embeddingModelId,
                                embeddingDimensions = dims,
                                chunkSize = cs,
                                chunkOverlap = overlap,
                                strategy = strategyEnum,
                                separator = if (separator.isBlank()) "\\n\\n" else separator,
                                threshold = thresholdValue,
                                documentCount = count,
                            )
                            scope.launch {
                                busy = true
                                runCatching {
                                    if (baseId == null) {
                                        repository.createBase(
                                            name = input.name,
                                            description = input.description,
                                            embeddingProviderId = input.embeddingProviderId,
                                            embeddingModelId = input.embeddingModelId,
                                            embeddingDimensions = input.embeddingDimensions,
                                            chunkSize = input.chunkSize,
                                            chunkOverlap = input.chunkOverlap,
                                            strategy = input.strategy,
                                            separator = input.separator,
                                            threshold = input.threshold,
                                            documentCount = input.documentCount,
                                        )
                                    } else {
                                        repository.updateBase(baseId, input)
                                        baseId
                                    }
                                }.onSuccess { id ->
                                    onSaved(id)
                                }.onFailure {
                                    notice = it.message ?: "保存失败"
                                }
                                busy = false
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun KnowledgeField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    minLines: Int = 1,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        VaporText(label, style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
        VaporTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = placeholder,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = if (singleLine) 1 else 6,
        )
    }
}

/** 召回测试结果列表：用 forEach 放进 LazyListScope，避免额外反射式 items 重载。 */
private fun androidx.compose.foundation.lazy.LazyListScope.itemsIndexedKnowledgeHits(
    hits: List<KnowledgeHit>,
    itemContent: @Composable (KnowledgeHit) -> Unit,
) {
    items(hits.size) { index -> itemContent(hits[index]) }
}

@Composable
internal fun KnowledgeNoteEditorSheet(
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
    heading: String = "添加笔记",
    initialTitle: String = "",
    initialContent: String = "",
    confirmText: String = "保存",
) {
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    var content by remember(initialContent) { mutableStateOf(initialContent) }
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(heading, style = VaporType.PageTitle)
            VaporTextField(
                value = title,
                onValueChange = { title = it.take(100) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "标题",
                singleLine = true,
            )
            VaporTextField(
                value = content,
                onValueChange = { content = it.take(200_000) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "正文内容",
                singleLine = false,
                minLines = 5,
                maxLines = 10,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    style = studio.unl.vapor.ui.components.VaporButtonStyle.Ghost,
                )
                VaporButton(
                    text = confirmText,
                    enabled = content.isNotBlank(),
                    onClick = { onSave(title.trim().ifEmpty { content.trim().take(30) }, content) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** 输入区知识库选择器：多选，立即写入当前会话的 knowledgeBaseIds。 */
@Composable
fun KnowledgeBasePickerSheet(
    bases: List<KnowledgeBaseInfo>,
    selectedIds: List<String>,
    onToggle: (String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            VaporText("选择知识库", style = VaporType.PageTitle)
            if (bases.isEmpty()) {
                VaporEmptyState(
                    title = "还没有知识库",
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            } else {
                bases.forEach { base ->
                    val checked = base.id in selectedIds
                    VaporListItem(
                        headline = base.name,
                        onClick = { onToggle(base.id) },
                        trailing = { _ ->
                            VaporText(
                                text = if (checked) "已选" else "选择",
                                style = VaporType.Chip,
                                color = if (checked) VaporColors.Primary else VaporColors.OnSurfaceVariant,
                            )
                        },
                    )
                }
            }
            VaporButton(
                text = if (selectedIds.isEmpty()) "完成（不限定知识库）" else "完成（已选 ${selectedIds.size} 个）",
                onClick = onDismissRequest,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
    }
}

/** 输入框底栏的知识库入口：36dp 圆角小按钮，与模型胶囊 / 附件按钮同款圆角；已选知识库时高亮。 */
@Composable
fun ComposerKnowledgeButton(
    expanded: Boolean,
    selectedCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = rememberVaporInteractionSource()
    val highlighted = expanded || selectedCount > 0
    val background = if (highlighted) VaporColors.PrimaryTint else VaporColors.StateOverlayHover
    val borderColor = if (highlighted) VaporColors.Primary.copy(alpha = 0.55f) else VaporColors.BorderSubtle
    val iconColor = if (highlighted) VaporColors.Primary else VaporColors.OnSurfaceVariant
    Box(
        modifier = modifier
            .size(36.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .vaporPressScale(interactionSource, enabled)
            .clip(VaporCorners.Soft)
            .background(background)
            .border(1.dp, borderColor, VaporCorners.Soft)
            .vaporClickable(interactionSource, enabled, onClick)
            .semantics {
                contentDescription = VaporI18n.localize(if (selectedCount > 0) "选择知识库，已选 $selectedCount 个" else "选择知识库")
            },
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = Icons.Outlined.Bookmarks,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = iconColor,
        )
        if (selectedCount > 0) {
            VaporText(
                text = selectedCount.toString(),
                style = VaporType.Caption,
                color = VaporColors.Primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 1.dp, end = 3.dp),
            )
        }
    }
}