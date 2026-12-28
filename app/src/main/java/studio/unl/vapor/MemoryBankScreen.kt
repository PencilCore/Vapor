// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import studio.unl.vapor.memory.FlashMemoryLinkStore
import studio.unl.vapor.memory.MemoryBank
import studio.unl.vapor.ui.components.LocalHomeTabActive
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporCard
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSwitchRow
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

internal fun memoryFullTime(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(millis))

/**
 * 记忆页（「库 → 记忆」）：**记忆就是一份 memory.md**。
 *
 * - 一份用户可见、可直接编辑的 Markdown 文件（[MemoryBank]），每次对话整份原样拼进上下文——不用检索、不会漏；
 * - 模型在你说「记住……」或提到长期有效的偏好 / 事实时用 `memory_write` 更新它，规则写在提示词与工具说明里；
 * - 本页不再有列表 / 类型 / 置顶 / 人格筛选 / 回收站：顶部总开关 + memory.md 全文卡片 + 编辑 / 清空 + 拼装字数上限。
 */
@Composable
fun MemoryBankScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    /** 嵌入主界面分页时不画自己的背景和顶栏。 */
    embedded: Boolean = false,
) {
    @Suppress("UNUSED_VARIABLE")
    val tick = MemoryBank.statusTick
    val content = MemoryBank.content
    val memoryPrefs = viewModel.settings.memory
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    BackHandler(enabled = LocalHomeTabActive.current) { onBack() }

    if (showClearConfirm) {
        VaporConfirmDialog(
            title = "清空记忆？",
            message = "memory.md 会恢复成默认模板：里面写下的记忆全部清掉，闪记的「已归档」标记也会一起清除。此操作不可撤销。",
            confirmText = "清空",
            danger = true,
            onConfirm = {
                showClearConfirm = false
                scope.launch {
                    runCatching { MemoryBank.clear() }
                    runCatching { FlashMemoryLinkStore.clearAll(context) }
                }
            },
            onDismiss = { showClearConfirm = false },
        )
    }

    VaporLazyPage(
        title = "记忆",
        onBack = if (embedded) null else onBack,
        largeTitle = !embedded,
        contentPadding = if (embedded) PaddingValues(horizontal = 20.dp) else vaporSettingsContentPadding(largeTitle = true),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        embedded = embedded,
        showToTop = true,
    ) {
        item(key = "memory-switch") {
            VaporSwitchRow(
                title = "启用记忆（每轮拼进 memory.md）",
                checked = memoryPrefs.enabled,
                icon = VaporGhostIcons.History,
                onCheckedChange = { on -> viewModel.applyMemoryEnabled(on) },
            )
        }
        item(key = "memory-doc-head") {
            VaporGroupTitle(
                title = "memory.md",
                aside = "${MemoryBank.charCount()} / ${MemoryBank.MAX_CHARS} 字",
                ghost = VaporGhostIcons.History,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        item(key = "memory-doc") {
            VaporCard(modifier = Modifier.padding(bottom = 8.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (MemoryBank.hasEntries()) {
                        SelectionContainer {
                            VaporText(
                                text = content.trim(),
                                style = VaporType.BodySmall.copy(fontFamily = FontFamily.Monospace, lineHeight = 20.sp),
                                color = VaporColors.OnSurface,
                            )
                        }
                    } else {
                        VaporText(
                            text = "还没有内容",
                            style = VaporType.BodySmall,
                            color = VaporColors.OnSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VaporButton(
                            text = "编辑",
                            onClick = { editing = true },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            style = VaporButtonStyle.Ghost,
                        )
                        if (MemoryBank.hasEntries()) {
                            VaporButton(
                                text = "清空",
                                onClick = { showClearConfirm = true },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                style = VaporButtonStyle.Danger,
                            )
                        }
                    }
                }
            }
        }

        item(key = "memory-max-chars") {
            val maxChars = memoryPrefs.maxChars.coerceIn(300, 8000)
            SettingsSliderBlock(
                title = "每轮拼进对话的字数上限",
                valueText = "$maxChars 字",
                value = maxChars.toFloat(),
                valueRange = 300f..8000f,
                enabled = memoryPrefs.enabled,
                onValueChange = { raw ->
                    val next = ((raw / 100f).roundToInt() * 100).coerceIn(300, 8000)
                    if (next != viewModel.settings.memory.maxChars) {
                        viewModel.updateSettings(viewModel.settings.copy(memory = viewModel.settings.memory.copy(maxChars = next)))
                    }
                },
                minLabel = "300 字",
                maxLabel = "8000 字",
            )
        }
    }

    if (editing) {
        MemoryDocEditorSheet(
            initial = content,
            onDismiss = { editing = false },
        )
    }
}

/** 编辑 memory.md 的全屏底部弹层：多行 Markdown 文本框 + 字数计数 + 保存。 */
@Composable
private fun MemoryDocEditorSheet(
    initial: String,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    VaporSheet(onDismissRequest = { if (!saving) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VaporText(
                    text = "编辑 memory.md",
                    modifier = Modifier.weight(1f),
                    style = VaporType.SheetTitle,
                    maxLines = 1,
                )
                VaporText(
                    text = "${text.length} / ${MemoryBank.MAX_CHARS} 字",
                    style = VaporType.Caption.copy(fontSize = 11.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            }
            VaporTextField(
                value = text,
                onValueChange = { raw ->
                    text = raw.take(MemoryBank.MAX_CHARS + 500)
                    error = null
                },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "用 Markdown 写：标题分段，列表写条目",
                singleLine = false,
                minLines = 10,
                maxLines = 16,
            )
            error?.let { message ->
                VaporText(
                    text = message,
                    style = VaporType.Caption,
                    color = VaporColors.Error,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporButton(
                    text = "取消",
                    onClick = onDismiss,
                    enabled = !saving,
                    modifier = Modifier.weight(1f),
                    style = VaporButtonStyle.Ghost,
                )
                VaporButton(
                    text = "保存",
                    enabled = !saving,
                    onClick = {
                        if (!saving) {
                            saving = true
                            scope.launch {
                                val result = MemoryBank.save(text)
                                saving = false
                                if (result == null) onDismiss() else error = result
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}