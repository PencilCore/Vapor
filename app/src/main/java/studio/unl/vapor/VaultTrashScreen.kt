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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.memory.MAX_TRASH_RETENTION_DAYS
import studio.unl.vapor.memory.trashDaysLeft
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporCard
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/**
 * 「库」页顶栏回收站打开的全屏页：只收闪记回收站（记忆已改成一份 memory.md，没有逐条回收站；
 * 会话回收站在「会话管理」里）。可恢复 / 彻底删除 / 清空，超过保留期自动删除。
 */
@Composable
internal fun VaultTrashScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var confirmPurge by remember { mutableStateOf<String?>(null) }
    var confirmEmpty by remember { mutableStateOf(false) }
    var showRetention by remember { mutableStateOf(false) }
    val trashedFlashes = FlashBank.trashedFlashes
    val retentionDays = viewModel.settings.memory.trashRetentionDays
    val now = System.currentTimeMillis()

    // 再次打开回收站时也按当前保留天数清一次过期内容。
    LaunchedEffect(retentionDays) {
        runCatching { FlashBank.purgeExpiredTrashNow() }
    }

    BackHandler(onBack = onBack)

    confirmPurge?.let { id ->
        val flash = trashedFlashes.firstOrNull { it.id == id }
        VaporConfirmDialog(
            title = "彻底删除？",
            message = "「${flash?.title.orEmpty()}」将被彻底删除，无法恢复。",
            confirmText = "彻底删除",
            danger = true,
            onConfirm = {
                confirmPurge = null
                scope.launch { FlashBank.purgeFlash(id) }
            },
            onDismiss = { confirmPurge = null },
        )
    }
    if (confirmEmpty) {
        VaporConfirmDialog(
            title = "清空回收站？",
            message = "回收站里的 ${trashedFlashes.size} 条闪记将被彻底删除，无法恢复。",
            confirmText = "清空",
            danger = true,
            onConfirm = {
                confirmEmpty = false
                scope.launch { FlashBank.purgeAllTrashed() }
            },
            onDismiss = { confirmEmpty = false },
        )
    }

    VaporLazyPage(
        title = "回收站",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "trash-retention") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaporText(
                    text = if (retentionDays <= 0) "回收站内容不会自动删除" else "回收站内容 ${retentionDays} 天后自动删除",
                    modifier = Modifier.weight(1f),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
                VaporTextButton(text = "调整", onClick = { showRetention = true })
            }
        }
        if (trashedFlashes.isEmpty()) {
            item(key = "trash-empty") {
                VaporEmptyState(
                    title = "回收站是空的",
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        } else {
            item(key = "trash-group-flash") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VaporGroupTitle(
                        title = "闪记",
                        aside = "${trashedFlashes.size} 条",
                        ghost = VaporGhostIcons.Bolt,
                        modifier = Modifier.weight(1f),
                    )
                    VaporTextButton(
                        text = "清空",
                        onClick = { confirmEmpty = true },
                        isDanger = true,
                    )
                }
            }
            items(count = trashedFlashes.size, key = { index -> "flash-${trashedFlashes[index].id}" }) { index ->
                val flash = trashedFlashes[index]
                FlashTrashCard(
                    title = flash.title,
                    meta = buildList {
                        flash.trashedAt?.let { add(memoryFullTime(it)) }
                        if (flash.trashedKbEntries > 0) add("含 ${flash.trashedKbEntries} 条记录")
                        trashDaysLeft(flash.trashedAt, now, retentionDays)
                            .takeIf { it > 0 }
                            ?.let { add("$it 天后自动删除") }
                    }.joinToString(" · "),
                    onRestore = { scope.launch { FlashBank.restoreFlash(flash.id) } },
                    onPurge = { confirmPurge = flash.id },
                )
            }
        }
    }

    if (showRetention) {
        val days = retentionDays.coerceIn(0, MAX_TRASH_RETENTION_DAYS)
        VaporSheet(onDismissRequest = { showRetention = false }) {
            VaporSheetHeader(
                title = "回收站自动删除",
                subtitle = "会话回收站与闪记回收站共用；0 = 永不自动删除",
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SettingsSliderBlock(
                    title = "回收站内容保留",
                    valueText = if (days <= 0) "永不删除" else "$days 天",
                    value = days.toFloat(),
                    valueRange = 0f..MAX_TRASH_RETENTION_DAYS.toFloat(),
                    onValueChange = { raw ->
                        val next = raw.roundToInt().coerceIn(0, MAX_TRASH_RETENTION_DAYS)
                        if (next != viewModel.settings.memory.trashRetentionDays) {
                            viewModel.updateSettings(
                                viewModel.settings.copy(memory = viewModel.settings.memory.copy(trashRetentionDays = next)),
                            )
                        }
                    },
                    minLabel = "永不删除",
                    maxLabel = "365 天",
                )
                VaporButton(
                    text = "完成",
                    onClick = { showRetention = false },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(min = 48.dp),
                    style = VaporButtonStyle.Ghost,
                )
            }
        }
    }
}

/** 回收站里的闪记条目：显示移入时间、随闪记一起移走的记录条数与自动删除倒计时。 */
@Composable
private fun FlashTrashCard(
    title: String,
    meta: String,
    onRestore: () -> Unit,
    onPurge: () -> Unit,
) {
    VaporCard(modifier = Modifier.padding(bottom = 8.dp)) {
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
                    text = "恢复",
                    onClick = onRestore,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    style = VaporButtonStyle.Ghost,
                )
                VaporButton(
                    text = "彻底删除",
                    onClick = onPurge,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    style = VaporButtonStyle.Danger,
                )
            }
        }
    }
}