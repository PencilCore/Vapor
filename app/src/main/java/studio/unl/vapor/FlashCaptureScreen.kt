// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Notes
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.data.FlashRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import studio.unl.vapor.chat.ChatImageViewerDialog
import studio.unl.vapor.chat.VaporPhoto
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.knowledge.KbEntry
import studio.unl.vapor.knowledge.KnowledgeVault
import studio.unl.vapor.knowledge.TagField
import studio.unl.vapor.knowledge.TagFormat
import studio.unl.vapor.knowledge.TagTemplate
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.memory.FlashMemoryLinkStore
import studio.unl.vapor.memory.FlashStatus
import studio.unl.vapor.memory.MAX_TRASH_RETENTION_DAYS
import studio.unl.vapor.memory.MemoryBank
import studio.unl.vapor.memory.memorySnippet
import studio.unl.vapor.memory.memoryStructuredItems
import studio.unl.vapor.ui.components.LocalHomeTabActive
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporCard
import studio.unl.vapor.ui.components.VaporChevron
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporItem
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporScrollPage
import studio.unl.vapor.ui.components.VaporSwitchRow
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType

private fun flashTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))

/** 闪记结构化字段摘要（按所属标签模板渲染）：记账 → ¥25 · 餐饮 · 麦当劳 · 徐汇；多条时每条独占一行，避免在词中间折行。 */
internal fun flashHeadline(record: FlashRecord, template: TagTemplate?): String? {
    val items = memoryStructuredItems(record)
    if (items.isEmpty()) return null
    val lines = items.take(2).map { item ->
        TagFormat.headline(template, item, maxFields = 4).ifBlank {
            item.entries.take(3).joinToString(" ") { "${it.key}=${it.value}" }
        }
    }.toMutableList()
    if (items.size > 2) lines[lines.lastIndex] = lines.last() + " 等 ${items.size} 条"
    return lines.joinToString("\n")
}

/** 卡片底部只留最必要的时间与来源应用，记录状态由右上角徽标表达，避免元信息堆文字。 */
private fun flashMetaLine(record: FlashRecord): String = buildList {
    add(flashTime(record.createdAt))
    record.sourceApp?.takeIf { it.isNotBlank() }?.let { add(it) }
}.joinToString(" · ")

/** 闪记页签列表里的闪记卡片：缩略图（无图时主色图标块）+ 标题 + 记录状态徽标 + 结构化摘要 / 摘要 + 元信息。 */
@Composable
internal fun FlashCard(
    record: FlashRecord,
    template: TagTemplate?,
    entryCount: Int,
    analyzing: Boolean,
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
        val imagePath = record.imagePath
        if (imagePath != null) {
            VaporPhoto(
                ref = imagePath,
                contentDescription = record.title,
                modifier = Modifier.size(56.dp),
                corner = 8.dp,
                fitWidth = false,
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.PrimaryTint),
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = Icons.Outlined.Notes,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = VaporColors.Primary,
                )
            }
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
                )
                FlashKbStateBadge(entryCount)
            }
            val structuredHeadline = flashHeadline(record, template)
            if (structuredHeadline != null) {
                VaporText(
                    text = structuredHeadline,
                    style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                    color = itemColors.content,
                    maxLines = 3,
                )
            }
            val summary = record.aiSummary?.takeIf { it.isNotBlank() }
            val line = when {
                analyzing -> "AI 分析中…"
                summary != null -> summary
                else -> memorySnippet(record.text, 64)
            }
            if (line.isNotBlank()) {
                VaporText(
                    text = line,
                    style = VaporType.Caption,
                    color = if (analyzing) VaporColors.Primary else VaporColors.OnSurfaceVariant,
                    maxLines = if (summary != null && structuredHeadline == null) 3 else 2,
                )
            }
            VaporText(
                text = flashMetaLine(record),
                style = VaporType.Caption,
                color = itemColors.supporting,
                maxLines = 1,
            )
        }
        VaporChevron(color = itemColors.trailing)
    }
}

/** 闪记是否已记入记录的轻量徽标：已记入显示条数，未记入用弱底色提示。 */
@Composable
private fun FlashKbStateBadge(entryCount: Int) {
    val recorded = entryCount > 0
    Box(
        modifier = Modifier
            .clip(VaporCorners.Pill)
            .background(if (recorded) VaporColors.PrimaryTint else VaporColors.SurfaceContainer)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        VaporText(
            text = if (recorded) "已记入 $entryCount 条" else "未记入",
            style = VaporType.Caption,
            color = if (recorded) VaporColors.Primary else VaporColors.TextTertiary,
            maxLines = 1,
        )
    }
}

/** 闪记详情（「库 · 闪记」页签路由）：查看已自动存入的闪记（截图、AI 分析、结构化字段、原文与记录操作）。 */
@Composable
internal fun FlashDetailPage(
    viewModel: ChatViewModel,
    flashId: String,
    embedded: Boolean = false,
    onBack: () -> Unit,
    /** 结构化信息卡片上的「编辑 / 手动填写」入口。 */
    onEditFields: () -> Unit = {},
) {
    val flashes = FlashBank.flashes
    // 订阅状态版本号：分析完成 / 列表更新时触发重组。
    @Suppress("UNUSED_VARIABLE")
    val tick = FlashBank.statusTick
    val analyzingIds = FlashBank.analyzingIds
    val context = LocalContext.current
    val tagStore = remember { KnowledgeVault.get(context) }
    val tagRevision by tagStore.revision.collectAsState()
    var tags by remember { mutableStateOf<List<TagTemplate>>(emptyList()) }
    var kbEntries by remember { mutableStateOf<List<KbEntry>>(emptyList()) }
    LaunchedEffect(tagRevision) {
        tags = runCatching { tagStore.listTags() }.getOrDefault(emptyList())
        kbEntries = runCatching { tagStore.entries() }.getOrDefault(emptyList())
    }
    // 正在看的闪记可能被「分析完成后自动移入回收站」移走：回收站里的也认，详情页不会突然跳回列表。
    val record = flashes.firstOrNull { it.id == flashId }
        ?: FlashBank.trashedFlashes.firstOrNull { it.id == flashId }
    // 详情退场动画期间记录可能已被删除，用上一张记录兜底避免瞬间空白。
    var lastRecord by remember { mutableStateOf<FlashRecord?>(null) }
    LaunchedEffect(record) { if (record != null) lastRecord = record }
    val shownRecord = record ?: lastRecord

    BackHandler(enabled = LocalHomeTabActive.current) { onBack() }

    if (shownRecord == null) {
        LaunchedEffect(flashId) { onBack() }
        return
    }
    FlashRecordDetail(
        viewModel = viewModel,
        record = shownRecord,
        tagTemplates = tags.associateBy { it.name },
        recordedEntries = kbEntries.filter { it.noteId == shownRecord.id },
        analyzing = shownRecord.id in analyzingIds,
        embedded = embedded,
        onBack = onBack,
        onEditFields = onEditFields,
    )
}

/** 已存入的闪记详情：截图、AI 分析结果、结构化字段、原文与记录操作。 */
@Composable
private fun FlashRecordDetail(
    viewModel: ChatViewModel,
    record: FlashRecord,
    tagTemplates: Map<String, TagTemplate>,
    recordedEntries: List<KbEntry>,
    analyzing: Boolean,
    embedded: Boolean = false,
    onBack: () -> Unit,
    onEditFields: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showViewer by remember { mutableStateOf(false) }
    var confirmTrash by remember { mutableStateOf(false) }
    var aiBusy by remember { mutableStateOf(false) }
    var aiMessage by remember { mutableStateOf<String?>(null) }
    val imagePath = record.imagePath
    val template = record.aiCategory?.takeIf { it.isNotBlank() }?.let { tagTemplates[it] }
    val linkTick = FlashMemoryLinkStore.revision
    val savedToMemory = remember(linkTick, record.id) { FlashMemoryLinkStore.isSaved(context, record.id) }
    var savingMemory by remember { mutableStateOf(false) }

    if (showViewer && imagePath != null) {
        ChatImageViewerDialog(ref = imagePath, onDismiss = { showViewer = false })
    }
    if (confirmTrash) {
        val kbCount = recordedEntries.size
        VaporConfirmDialog(
            title = "移入回收站？",
            message = if (kbCount > 0) {
                "「${record.title}」和它关联的 $kbCount 条记录会一起移入回收站，可随时恢复。"
            } else {
                "「${record.title}」将移入回收站，可在回收站恢复。"
            },
            confirmText = "移入回收站",
            danger = true,
            onConfirm = {
                confirmTrash = false
                scope.launch {
                    FlashBank.trashFlash(record.id)
                    onBack()
                }
            },
            onDismiss = { confirmTrash = false },
        )
    }

    VaporScrollPage(
        title = "闪记详情",
        onBack = if (embedded) null else onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        embedded = embedded,
    ) {
        if (embedded) {
            KnowledgeEmbeddedBar(title = "闪记详情", onBack = onBack)
        }
        if (imagePath != null) {
            VaporPhoto(
                ref = imagePath,
                contentDescription = record.title,
                modifier = Modifier.fillMaxWidth(),
                corner = 12.dp,
                fitWidth = true,
                maxHeight = 460.dp,
                onClick = { showViewer = true },
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SelectionContainer {
                VaporText(
                    text = record.title,
                    style = VaporType.Body.copy(fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurface,
                )
            }
            VaporText(
                text = buildList {
                    add(memoryFullTime(record.createdAt))
                    add(
                        when (record.source) {
                            "gesture" -> "三指上滑闪记"
                            "manual" -> "手动上传"
                            else -> "闪记"
                        },
                    )
                }.joinToString(" · "),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
            // 闪记捕获时当前运行的程序（前台应用）：应用名 + 包名。
            val runningApp = listOfNotNull(
                record.sourceApp?.takeIf { it.isNotBlank() },
                record.sourcePackage?.takeIf { it.isNotBlank() && it != record.sourceApp },
            ).joinToString(" · ")
            if (runningApp.isNotEmpty()) {
                VaporText(text = "运行程序：$runningApp", style = VaporType.Caption, color = VaporColors.TextTertiary)
            }
            record.sourceTitle?.takeIf { it.isNotBlank() && it != record.title }?.let { title ->
                VaporText(text = "页面：$title", style = VaporType.Caption, color = VaporColors.TextTertiary)
            }
        }

        VaporCard(modifier = Modifier.padding(top = 2.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    VaporText(
                        text = "AI 分析",
                        modifier = Modifier.weight(1f),
                        style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                        color = VaporColors.OnSurfaceVariant,
                    )
                    val stateText = when {
                        analyzing || aiBusy -> "分析中…"
                        record.analyzedAt != null -> record.aiCategory?.takeIf { it.isNotBlank() } ?: "未匹配记录"
                        else -> "未分析"
                    }
                    VaporText(
                        text = stateText,
                        style = VaporType.Caption,
                        color = if (analyzing || aiBusy) VaporColors.Primary else VaporColors.TextTertiary,
                    )
                }
                val summary = record.aiSummary?.takeIf { it.isNotBlank() }
                val details = record.aiDetails?.takeIf { it.isNotBlank() && it != summary }
                if (summary != null) {
                    SelectionContainer {
                        VaporText(
                            text = summary,
                            style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                            color = VaporColors.OnSurface,
                        )
                    }
                    if (details != null) {
                        SelectionContainer {
                            VaporText(
                                text = details,
                                style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 20.sp),
                                color = VaporColors.OnSurfaceVariant,
                            )
                        }
                    }
                    val meta = buildList {
                        record.analyzedAt?.let { add("更新于 ${memoryFullTime(it)}") }
                        record.tagList.takeIf { it.isNotEmpty() }?.let { add("关键词：${it.joinToString(" · ")}") }
                        if (recordedEntries.isNotEmpty()) {
                            add("已记入「${record.aiCategory?.takeIf { it.isNotBlank() } ?: "记录"}」· ${recordedEntries.size} 条")
                        } else if (!analyzing && !aiBusy && !record.aiCategory.isNullOrBlank()) {
                            add("已匹配记录「${record.aiCategory}」，还没归档")
                        }
                    }
                    if (meta.isNotEmpty()) {
                        VaporText(text = meta.joinToString("\n"), style = VaporType.Caption, color = VaporColors.TextTertiary)
                    }
                } else if (analyzing || aiBusy) {
                    VaporText(
                        text = "正在分析并记入记录…",
                        style = VaporType.Caption.copy(lineHeight = 17.sp),
                        color = VaporColors.OnSurfaceVariant,
                    )
                } else if (record.text.isBlank()) {
                    VaporText(
                        text = if (imagePath != null) {
                            "没有读屏文字"
                        } else {
                            "没有可读文字"
                        },
                        style = VaporType.Caption.copy(lineHeight = 17.sp),
                        color = VaporColors.OnSurfaceVariant,
                    )
                }
                aiMessage?.let { message ->
                    VaporText(text = message, style = VaporType.Caption, color = VaporColors.Primary)
                }
            }
        }

        FlashStructuredCard(record, template, onEdit = onEditFields)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VaporButton(
                text = when {
                    analyzing || aiBusy -> "分析中…"
                    record.analyzedAt != null -> "重新分析"
                    else -> "AI 分析"
                },
                onClick = {
                    aiBusy = true
                    aiMessage = null
                    scope.launch {
                        val result = FlashBank.analyzeNow(record.id)
                        aiBusy = false
                        aiMessage = if (result == null) {
                            "分析失败：请检查模型配置；只有截图时需视觉模型或已下载本地 OCR 模型"
                        } else {
                            val tag = result.aiCategory?.takeIf { it.isNotBlank() }
                            "已分析：${if (tag != null) "记录「$tag」" else "未匹配到记录"} · ${result.aiSummary.orEmpty().take(46)}" +
                                if (result.trashed) " · 已自动移入回收站" else ""
                        }
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = (record.text.isNotBlank() || imagePath != null) && !analyzing && !aiBusy,
                style = VaporButtonStyle.Ghost,
            )
            VaporButton(
                text = if (recordedEntries.isNotEmpty()) "更新记录" else "记入记录",
                onClick = {
                    aiBusy = true
                    aiMessage = null
                    scope.launch {
                        val result = FlashBank.writeToKnowledge(record.id)
                        aiBusy = false
                        aiMessage = result.fold(
                            onSuccess = { count -> "已记入「${record.aiCategory.orEmpty()}」：$count 条" },
                            onFailure = { "记入记录失败：${it.message ?: "未知错误"}" },
                        )
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = !analyzing && !aiBusy,
                style = VaporButtonStyle.Primary,
            )
        }

        // 闪记可以顺手追加一行到 memory.md（完整编辑在「库 → 记忆」）；闪记本身仍归知识库 / 闪记。
        VaporButton(
            text = when {
                savedToMemory -> "已追加到 memory.md"
                savingMemory -> "正在写入 memory.md…"
                else -> "记到 memory.md"
            },
            onClick = {
                savingMemory = true
                aiMessage = null
                scope.launch {
                    val result = runCatching { MemoryBank.appendFromFlash(record) }
                    savingMemory = false
                    result.onSuccess { error ->
                        if (error == null) {
                            FlashMemoryLinkStore.markSaved(context, record.id)
                            aiMessage = "已追加到 memory.md（可在「库 → 记忆」查看或编辑）"
                        } else {
                            aiMessage = "写入 memory.md 失败：$error"
                        }
                    }.onFailure { error ->
                        aiMessage = "写入 memory.md 失败：${error.message ?: "未知错误"}"
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !savedToMemory && !savingMemory &&
                (record.text.isNotBlank() || imagePath != null || record.analyzedAt != null),
            style = VaporButtonStyle.Ghost,
        )

        VaporCard(modifier = Modifier.padding(top = 2.dp)) {
            Column {
                VaporText(
                    text = "读屏文字",
                    style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                if (record.text.isBlank()) {
                    VaporText(
                        text = if (imagePath != null) "没有读屏文字" else "没有可读文字",
                        style = VaporType.BodySmall,
                        color = VaporColors.TextTertiary,
                    )
                } else {
                    SelectionContainer {
                        VaporText(
                            text = record.text,
                            style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 22.sp),
                            color = VaporColors.OnSurface,
                        )
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VaporButton(
                text = "复制文字",
                onClick = { context.copyToClipboard(record.text) },
                modifier = Modifier.weight(1f),
                enabled = record.text.isNotBlank(),
                style = VaporButtonStyle.Ghost,
            )
            VaporButton(
                text = "发给 AI",
                onClick = {
                    val body = buildString {
                        append("看看这条闪记")
                        append("（${memoryFullTime(record.createdAt)}")
                        record.sourceApp?.let { append(" · $it") }
                        append("）：\n")
                        val summary = record.aiSummary?.takeIf { it.isNotBlank() }
                        val tagName = record.aiCategory?.takeIf { it.isNotBlank() }
                        val items = memoryStructuredItems(record)
                        if (tagName != null) append("记录：$tagName\n")
                        if (summary != null) append("AI 摘要：$summary\n")
                        if (items.isNotEmpty()) {
                            val tpl = tagName?.let { tagTemplates[it] }
                            append("结构化字段：\n")
                            items.forEach { item -> append("· ").append(TagFormat.headline(tpl, item, maxFields = 12)).append("\n") }
                        }
                        if ((summary != null || items.isNotEmpty()) && record.text.isNotBlank()) append("原文：\n")
                        if (record.text.isNotBlank()) append(record.text)
                    }
                    onBack()
                    // 有截图时把闪记截图作为图片附件一起发出去（闪记「添加闪记图片」）；没有截图就只发文字。
                    viewModel.sendFlashMessage(body, imagePath, record.title)
                },
                modifier = Modifier.weight(1f),
                enabled = record.text.isNotBlank() || imagePath != null,
                style = VaporButtonStyle.Primary,
            )
        }
        if (record.trashed) {
            VaporText(
                text = "已在回收站 · 可在「库 → 回收站」恢复",
                modifier = Modifier.fillMaxWidth(),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
        } else {
            VaporButton(
                text = "移入回收站",
                onClick = { confirmTrash = true },
                modifier = Modifier.fillMaxWidth(),
                style = VaporButtonStyle.Danger,
            )
        }
        Box(modifier = Modifier.height(16.dp))
    }
}

/**
 * 闪记详情页的结构化信息卡片：按所属标签模板渲染 fields / items 为键值行。
 * 模板字段按模板顺序全部列出（还没填的标「未填写」），右上角「编辑 / 手动填写」进字段编辑页。
 */
@Composable
private fun FlashStructuredCard(
    record: FlashRecord,
    template: TagTemplate?,
    onEdit: () -> Unit,
) {
    val items = memoryStructuredItems(record)
    val title = template?.name ?: record.aiCategory?.takeIf { it.isNotBlank() }
    VaporCard(modifier = Modifier.padding(top = 2.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VaporText(
                    text = if (title != null) "结构化信息 · $title" else "结构化信息",
                    modifier = Modifier.weight(1f),
                    style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurfaceVariant,
                )
                VaporTextButton(
                    text = if (items.isEmpty()) "手动填写" else "编辑",
                    onClick = onEdit,
                )
            }
            if (items.isEmpty()) {
                if (template != null) {
                    // 模板已匹配但 AI 没填出字段：也把模板字段列出来（未填写），一眼知道能补什么。
                    FlashStructuredRows(emptyMap(), template)
                } else {
                    VaporText(
                        text = "还没有结构化字段",
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                    )
                }
            } else {
                items.forEachIndexed { index, item ->
                    if (index > 0) Spacer(Modifier.height(2.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (items.size > 1) {
                            VaporText(
                                text = "第 ${index + 1} 条",
                                style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                                color = VaporColors.Primary,
                            )
                        }
                        FlashStructuredRows(item, template)
                    }
                }
            }
        }
    }
}

@Composable
private fun FlashStructuredRows(fields: Map<String, String>, template: TagTemplate?) {
    // 模板字段按模板顺序全部列出；模板之外的字段跟在后面，避免丢数据。
    val orderedKeys = buildList {
        template?.fields?.forEach { add(it.key) }
        fields.keys.filter { key -> template?.field(key) == null }.forEach { add(it) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        orderedKeys.forEach { key ->
            val raw = fields[key].orEmpty()
            val field: TagField? = template?.field(key)
            Row(verticalAlignment = Alignment.Top) {
                VaporText(
                    text = field?.label ?: key,
                    modifier = Modifier.width(74.dp),
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
                if (raw.isNotBlank()) {
                    SelectionContainer(modifier = Modifier.weight(1f)) {
                        VaporText(
                            text = TagFormat.fieldValue(field, raw),
                            style = VaporType.BodySmall,
                            color = VaporColors.OnSurface,
                        )
                    }
                } else {
                    VaporText(
                        text = "未填写",
                        modifier = Modifier.weight(1f),
                        style = VaporType.BodySmall,
                        color = VaporColors.TextTertiary,
                    )
                }
            }
        }
    }
}

/** 闪记设置（「库 · 闪记」页签路由）：三指上滑闪记开关、接管 ColorOS、监听状态、AI 分析与自动记入记录。 */
@Composable
internal fun FlashSettingsPage(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    embedded: Boolean = false,
) {
    val captureEnabled = FlashBank.captureEnabled
    val takeover = FlashBank.takeoverColorOS
    val autoAnalyze = FlashBank.autoAnalyzeEnabled
    val autoKnowledge = FlashBank.autoKnowledgeEnabled
    val autoTrashAfterAnalyze = FlashBank.autoTrashAfterAnalyze
    val autoTrashDays = FlashBank.autoTrashDays
    val context = LocalContext.current

    // 监听器 / Root / 无障碍连接状态不是 Compose state，页面停留期间每秒刷新一次版本号。
    LaunchedEffect(Unit) {
        while (true) {
            FlashBank.refreshStatus()
            delay(1000L)
        }
    }
    val status = FlashBank.status()

    BackHandler(enabled = LocalHomeTabActive.current) { onBack() }

    VaporLazyPage(
        title = "闪记设置",
        onBack = if (embedded) null else onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        embedded = embedded,
    ) {
        if (embedded) {
            item(key = "flash-settings-bar") { KnowledgeEmbeddedBar(title = "闪记设置", onBack = onBack) }
        }

        item(key = "group-capture") {
            VaporGroupTitle(
                title = "闪记采集",
                ghost = VaporGhostIcons.Sparkle,
                aside = if (captureEnabled) "已开启" else "已关闭",
            )
        }
        item(key = "row-capture") {
            VaporSwitchRow(
                title = "三指上滑闪记",
                checked = captureEnabled,
                icon = Icons.Outlined.Bookmarks,
                onCheckedChange = { FlashBank.updateCaptureEnabled(it) },
            )
        }
        item(key = "row-takeover") {
            VaporSwitchRow(
                title = "接管三指上滑（关闭 ColorOS 小布记忆）",
                checked = takeover,
                enabled = captureEnabled,
                icon = VaporGhostIcons.Sparkle,
                onCheckedChange = { FlashBank.updateTakeoverColorOS(it) },
            )
        }
        item(key = "status") {
            FlashStatusCard(
                status = status,
                rootChecking = viewModel.rootChecking,
                onCheckRoot = {
                    viewModel.checkRoot()
                    FlashBank.refreshStatus()
                },
                onOpenAccessibility = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            )
        }

        item(key = "group-ai") {
            VaporGroupTitle(
                title = "AI 处理",
                ghost = VaporGhostIcons.Sparkle,
                aside = if (autoAnalyze) "已开启" else "已关闭",
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        item(key = "row-auto-analyze") {
            VaporSwitchRow(
                title = "自动分析闪记",
                checked = autoAnalyze,
                icon = VaporGhostIcons.Sparkle,
                onCheckedChange = { FlashBank.updateAutoAnalyzeEnabled(it) },
            )
        }
        item(key = "row-auto-knowledge") {
            VaporSwitchRow(
                title = "闪记命中后自动归档到记录",
                checked = autoKnowledge,
                enabled = autoAnalyze,
                icon = Icons.Outlined.Bookmarks,
                onCheckedChange = { FlashBank.updateAutoKnowledgeEnabled(it) },
            )
        }

        // 自动移入回收站：条件触发（AI 分析完成后）+ 时间条件（保存满 N 天）；移入后可在回收站恢复。
        item(key = "group-auto-trash") {
            VaporGroupTitle(
                title = "自动移入回收站",
                ghost = VaporIcons.Trash,
                aside = when {
                    autoTrashAfterAnalyze && autoTrashDays > 0 -> "分析后 · $autoTrashDays 天后"
                    autoTrashAfterAnalyze -> "分析完成后"
                    autoTrashDays > 0 -> "$autoTrashDays 天后"
                    else -> "已关闭"
                },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        item(key = "row-auto-trash-after-analyze") {
            VaporSwitchRow(
                title = "AI 分析完成后自动移入回收站",
                checked = autoTrashAfterAnalyze,
                icon = VaporIcons.Trash,
                onCheckedChange = { FlashBank.updateAutoTrashAfterAnalyze(it) },
            )
        }
        item(key = "row-auto-trash-days") {
            SettingsSliderBlock(
                title = "保存满 N 天后自动移入回收站",
                valueText = if (autoTrashDays <= 0) "关闭" else "$autoTrashDays 天",
                value = autoTrashDays.toFloat(),
                valueRange = 0f..MAX_TRASH_RETENTION_DAYS.toFloat(),
                onValueChange = { raw ->
                    val next = raw.roundToInt().coerceIn(0, MAX_TRASH_RETENTION_DAYS)
                    if (next != FlashBank.autoTrashDays) FlashBank.updateAutoTrashDays(next)
                },
                minLabel = "关闭",
                maxLabel = "365 天",
            )
        }
    }
}

/** 监听状态卡：Root / 无障碍 / 触摸屏监听 / 小布接管 的实时状态与两个修复入口。 */
@Composable
private fun FlashStatusCard(
    status: FlashStatus,
    rootChecking: Boolean,
    onCheckRoot: () -> Unit,
    onOpenAccessibility: () -> Unit,
) {
    val rootOk = status.rootGranted
    val a11yOk = status.accessibilityConnected
    val listening = status.captureEnabled && rootOk && status.snifferRunning
    val headline = when {
        !status.captureEnabled -> "闪记已关闭"
        !rootOk -> "等待 Root 授权"
        !a11yOk -> "等待无障碍服务"
        listening -> "正在监听三指上滑"
        else -> "正在启动监听…"
    }
    val detail = when {
        !status.captureEnabled -> ""
        else -> buildString {
            append("Root：").append(if (rootOk) "已授权" else "未授权")
            append(" · 无障碍服务：").append(if (a11yOk) "已连接" else if (status.accessibilityEnabled) "已开启未连接" else "未开启")
            append(" · 触摸屏监听：").append(if (status.snifferRunning) "运行中" else "未运行")
            append(" · 小布记忆：").append(if (status.colorOSFlagApplied) "已关闭（Vapor 接管）" else "未接管")
            if (status.lastCaptureAt > 0L) append("\n最近闪记：${memoryFullTime(status.lastCaptureAt)}")
            status.snifferError?.takeIf { status.captureEnabled && rootOk && !status.snifferRunning }?.let { error ->
                append("\n").append(error)
            }
        }
    }

    VaporCard(modifier = Modifier.padding(bottom = 4.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(
                            when {
                                listening -> VaporColors.Success
                                status.captureEnabled -> VaporColors.Warning
                                else -> VaporColors.TextTertiary
                            },
                        ),
                )
                VaporText(
                    text = headline,
                    modifier = Modifier.padding(start = 8.dp),
                    style = VaporType.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurface,
                )
            }
            VaporText(text = detail, style = VaporType.Caption.copy(lineHeight = 17.sp), color = VaporColors.OnSurfaceVariant)
            if (status.captureEnabled && (!rootOk || !a11yOk)) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!rootOk) {
                        VaporButton(
                            text = if (rootChecking) "正在检测 Root…" else "检测 Root 授权",
                            onClick = onCheckRoot,
                            modifier = Modifier.weight(1f),
                            enabled = !rootChecking,
                            style = VaporButtonStyle.Primary,
                        )
                    }
                    if (!a11yOk) {
                        VaporButton(
                            text = "打开无障碍设置",
                            onClick = onOpenAccessibility,
                            modifier = Modifier.weight(1f),
                            style = VaporButtonStyle.Ghost,
                        )
                    }
                }
            }
        }
    }
}