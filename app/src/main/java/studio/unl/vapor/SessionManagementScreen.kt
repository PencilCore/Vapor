// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pencilcore.vapor.data.FlashRecord
import kotlinx.coroutines.launch
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.memory.trashDaysLeft
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporCard
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 会话管理全屏页：从主页面（会话分页）顶栏右上角进入。
 * - 回收站：统一收纳已删除的会话与闪记，可恢复或彻底删除 / 清空，超过保留期（默认 30 天，可调）自动删除；
 * - 归档：收纳从主列表归档的会话，可取消归档或删除；
 * - 工具：清理空会话、恢复全部归档、清空回收站等批量维护入口。
 */
@Composable
fun SessionManagementScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    var section by rememberSaveable { mutableIntStateOf(0) }
    var trashKind by rememberSaveable { mutableIntStateOf(0) }
    var confirmPurgeConv by remember { mutableStateOf<Conversation?>(null) }
    var confirmPurgeFlash by remember { mutableStateOf<FlashRecord?>(null) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var confirmCleanupEmpty by remember { mutableStateOf(false) }

    val active = viewModel.conversations
    val archived = viewModel.archivedConversations
    val trashed = viewModel.trashedConversations
    val trashedFlashes = FlashBank.trashedFlashes
    val retentionDays = viewModel.settings.memory.trashRetentionDays
    val now = System.currentTimeMillis()
    val emptyCount = active.count { it.displayMessageCount() == 0 }
    val trashTotal = trashed.size + trashedFlashes.size

    // 打开会话管理时按当前保留天数清一次过期内容（会话 / 闪记回收站共用）。
    LaunchedEffect(retentionDays) {
        runCatching { viewModel.purgeExpiredConversationTrash() }
        runCatching { FlashBank.purgeExpiredTrashNow() }
    }

    confirmPurgeConv?.let { target ->
        VaporConfirmDialog(
            title = "彻底删除会话？",
            message = "「${target.title}」及其消息与附件将被彻底删除，无法恢复。",
            confirmText = "彻底删除",
            danger = true,
            onConfirm = {
                confirmPurgeConv = null
                viewModel.purgeTrashedConversation(target.id)
            },
            onDismiss = { confirmPurgeConv = null },
        )
    }

    confirmPurgeFlash?.let { target ->
        VaporConfirmDialog(
            title = "彻底删除闪记？",
            message = "「${target.title}」将被彻底删除，无法恢复。",
            confirmText = "彻底删除",
            danger = true,
            onConfirm = {
                confirmPurgeFlash = null
                scope.launch { FlashBank.purgeFlash(target.id) }
            },
            onDismiss = { confirmPurgeFlash = null },
        )
    }

    if (confirmEmptyTrash) {
        VaporConfirmDialog(
            title = "清空回收站？",
            message = "回收站里的 $trashTotal 项内容（${trashed.size} 个会话、${trashedFlashes.size} 条闪记）将被彻底删除，无法恢复。",
            confirmText = "清空",
            danger = true,
            onConfirm = {
                confirmEmptyTrash = false
                viewModel.emptyConversationTrash()
                scope.launch { FlashBank.purgeAllTrashed() }
            },
            onDismiss = { confirmEmptyTrash = false },
        )
    }

    if (confirmCleanupEmpty) {
        VaporConfirmDialog(
            title = "清理空会话？",
            message = "$emptyCount 个没有消息的空会话将被移入回收站，可在回收站恢复。",
            confirmText = "清理",
            onConfirm = {
                confirmCleanupEmpty = false
                viewModel.cleanupEmptyConversations()
            },
            onDismiss = { confirmCleanupEmpty = false },
        )
    }

    VaporLazyPage(
        title = "会话管理",
        onBack = onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "session-manager-tabs") {
            VaporSegmentedTabs(
                tabs = listOf("回收站", "归档", "工具"),
                selectedIndex = section,
                onSelect = { section = it },
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }

        when (section) {
            0 -> {
                // ---------- 回收站（会话 + 闪记统一入口） ----------
                item(key = "trash-kind") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VaporChip(
                                text = "会话 ${trashed.size}",
                                selected = trashKind == 0,
                                onClick = { trashKind = 0 },
                            )
                            VaporChip(
                                text = "闪记 ${trashedFlashes.size}",
                                selected = trashKind == 1,
                                onClick = { trashKind = 1 },
                            )
                        }
                        VaporText(
                            text = if (retentionDays <= 0) {
                                "回收站内容不会自动删除（可在「库 → 闪记」的回收站里调整）"
                            } else {
                                "回收站内容 ${retentionDays} 天后自动删除（可在「库 → 闪记」的回收站里调整）"
                            },
                            style = VaporType.Caption,
                            color = VaporColors.OnSurfaceVariant,
                        )
                    }
                }
                when (trashKind) {
                    0 -> {
                        if (trashed.isEmpty()) {
                            item(key = "trash-conv-empty") {
                                VaporEmptyState(
                                    title = "会话回收站是空的",
                                    modifier = Modifier.padding(top = 12.dp),
                                )
                            }
                        } else {
                            item(key = "trash-conv-header") {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    VaporText(
                                        text = "会话回收站 · ${trashed.size} 个",
                                        modifier = Modifier.weight(1f),
                                        style = VaporType.GroupTitle,
                                        color = VaporColors.OnSurface,
                                    )
                                    VaporTextButton(
                                        text = "清空",
                                        onClick = { confirmEmptyTrash = true },
                                        isDanger = true,
                                    )
                                }
                            }
                            items(count = trashed.size, key = { index -> "trash-conv-${trashed[index].id}" }) { index ->
                                val conv = trashed[index]
                                SessionManagerCard(
                                    title = conv.title,
                                    meta = buildList {
                                        add("删除于 ${sessionManagerTime(conv.trashedAt)}")
                                        add("${conv.displayMessageCount()} 条消息")
                                        sessionTrashHint(conv.trashedAt, now, retentionDays)?.let { add(it) }
                                    }.joinToString(" · "),
                                    primaryText = "恢复",
                                    onPrimary = { viewModel.restoreConversation(conv.id) },
                                    dangerText = "彻底删除",
                                    onDanger = { confirmPurgeConv = conv },
                                )
                            }
                        }
                    }
                    else -> {
                        if (trashedFlashes.isEmpty()) {
                            item(key = "trash-flash-empty") {
                                VaporEmptyState(
                                    title = "闪记回收站是空的",
                                    modifier = Modifier.padding(top = 12.dp),
                                )
                            }
                        } else {
                            item(key = "trash-flash-header") {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    VaporText(
                                        text = "闪记回收站 · ${trashedFlashes.size} 条",
                                        modifier = Modifier.weight(1f),
                                        style = VaporType.GroupTitle,
                                        color = VaporColors.OnSurface,
                                    )
                                    VaporTextButton(
                                        text = "清空",
                                        onClick = { confirmEmptyTrash = true },
                                        isDanger = true,
                                    )
                                }
                            }
                            items(count = trashedFlashes.size, key = { index -> "trash-flash-${trashedFlashes[index].id}" }) { index ->
                                val flash = trashedFlashes[index]
                                SessionManagerCard(
                                    title = flash.title,
                                    meta = buildList {
                                        flash.trashedAt?.let { add(sessionManagerTime(it)) }
                                        if (flash.trashedKbEntries > 0) add("含 ${flash.trashedKbEntries} 条记录")
                                        sessionTrashHint(flash.trashedAt, now, retentionDays)?.let { add(it) }
                                    }.joinToString(" · "),
                                    primaryText = "恢复",
                                    onPrimary = { scope.launch { FlashBank.restoreFlash(flash.id) } },
                                    dangerText = "彻底删除",
                                    onDanger = { confirmPurgeFlash = flash },
                                )
                            }
                        }
                    }
                }
            }

            1 -> {
                // ---------- 归档 ----------
                if (archived.isEmpty()) {
                    item(key = "archive-empty") {
                        VaporEmptyState(
                            title = "没有归档的会话",
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                } else {
                    item(key = "archive-header") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VaporText(
                                text = "已归档 · ${archived.size} 个",
                                modifier = Modifier.weight(1f),
                                style = VaporType.GroupTitle,
                                color = VaporColors.OnSurface,
                            )
                            VaporTextButton(
                                text = "全部恢复",
                                onClick = { viewModel.unarchiveConversations(archived.map { it.id }) },
                            )
                        }
                    }
                    items(count = archived.size, key = { index -> "archive-${archived[index].id}" }) { index ->
                        val conv = archived[index]
                        SessionManagerCard(
                            title = conv.title,
                            meta = "归档于 ${sessionManagerTime(conv.archivedAt)} · ${conv.displayMessageCount()} 条消息",
                            primaryText = "取消归档",
                            onPrimary = { viewModel.unarchiveConversation(conv.id) },
                            dangerText = "删除",
                            onDanger = { viewModel.deleteConversation(conv.id) },
                        )
                    }
                }
            }

            else -> {
                // ---------- 工具 ----------
                item(key = "tools-overview") {
                    VaporCard {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            VaporText(text = "会话概览", style = VaporType.GroupTitle, color = VaporColors.OnSurface)
                            VaporText(
                                text = "活跃 ${active.size} 个 · 归档 ${archived.size} 个 · 回收站 ${trashed.size} 个会话 / ${trashedFlashes.size} 条闪记",
                                style = VaporType.Caption,
                                color = VaporColors.OnSurfaceVariant,
                            )
                        }
                    }
                }
                item(key = "tool-cleanup-empty") {
                    SessionManagerToolCard(
                        title = "清理空会话",
                        subtitle = if (emptyCount > 0) "有 $emptyCount 个没有消息的空会话，清理后移入回收站" else "当前没有空会话",
                        actionText = "清理",
                        enabled = emptyCount > 0,
                        onAction = { confirmCleanupEmpty = true },
                    )
                }
                item(key = "tool-unarchive-all") {
                    SessionManagerToolCard(
                        title = "恢复全部归档",
                        subtitle = if (archived.isNotEmpty()) "把归档的 ${archived.size} 个会话全部放回主列表" else "当前没有归档的会话",
                        actionText = "恢复",
                        enabled = archived.isNotEmpty(),
                        onAction = { viewModel.unarchiveConversations(archived.map { it.id }) },
                    )
                }
                item(key = "tool-empty-trash") {
                    SessionManagerToolCard(
                        title = "清空回收站",
                        subtitle = if (trashTotal > 0) "彻底删除回收站里的 ${trashed.size} 个会话和 ${trashedFlashes.size} 条闪记，不可恢复" else "回收站已经是空的",
                        actionText = "清空",
                        enabled = trashTotal > 0,
                        danger = true,
                        onAction = { confirmEmptyTrash = true },
                    )
                }
            }
        }
    }
}

@Composable
private fun SessionManagerCard(
    title: String,
    meta: String,
    primaryText: String,
    onPrimary: () -> Unit,
    dangerText: String,
    onDanger: () -> Unit,
) {
    VaporCard(modifier = Modifier.padding(bottom = 2.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VaporText(
                text = title,
                style = VaporType.ItemHeadline,
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
            VaporText(
                text = meta,
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 2,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VaporButton(
                    text = primaryText,
                    onClick = onPrimary,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    style = VaporButtonStyle.Ghost,
                )
                VaporButton(
                    text = dangerText,
                    onClick = onDanger,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    style = VaporButtonStyle.Danger,
                )
            }
        }
    }
}

@Composable
private fun SessionManagerToolCard(
    title: String,
    subtitle: String,
    actionText: String,
    enabled: Boolean,
    onAction: () -> Unit,
    danger: Boolean = false,
) {
    VaporCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                VaporText(
                    text = title,
                    style = VaporType.ItemHeadline,
                    color = if (enabled) VaporColors.OnSurface else VaporColors.OnSurfaceVariant,
                )
                VaporText(
                    text = subtitle,
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
            VaporTextButton(
                text = actionText,
                onClick = onAction,
                enabled = enabled,
                isDanger = danger,
            )
        }
    }
}

private fun sessionManagerTime(timestamp: Long?): String {
    if (timestamp == null || timestamp <= 0L) return "未知时间"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))
}

/** 回收站条目的「N 天后自动删除」提示；永不自动删除或已过期时返回 null。 */
private fun sessionTrashHint(trashedAt: Long?, now: Long, retentionDays: Int): String? {
    val left = trashDaysLeft(trashedAt, now, retentionDays)
    return if (left > 0) "$left 天后自动删除" else null
}