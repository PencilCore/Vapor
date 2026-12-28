// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.knowledge.KnowledgeItemInfo
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.memory.MemoryBank
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/**
 * 「库」快捷面板（新建对话页快捷按钮 / 对话页下拉里的「库」入口）：
 * 两段胶囊「记忆｜知识库」与「库」页同款，不显示闪记（闪记设置统一在「库 → 闪记」页）：
 * - 记忆：记忆总开关（[studio.unl.vapor.SettingsStore] memory.enabled）+ memory.md 预览（只读，完整编辑在「库 → 记忆」页）；
 * - 知识库：知识库总开关 + 资料列表（只读卡片，首次切到该页签才读取；与「库 → 知识库」页同口径，列出所有库的资料）。
 */
@Composable
internal fun VaultQuickPanel(
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var knowledgeVisited by remember { mutableStateOf(tab == 1) }
    val scrollState = rememberScrollState()
    LaunchedEffect(tab) {
        if (tab == 1) knowledgeVisited = true
        // 切换页签后回到顶部，不沿用上一个页签的滚动位置。
        scrollState.scrollTo(0)
    }
    Column(modifier = modifier) {
        VaporPillTabs(
            labels = listOf("记忆", "知识库"),
            selectedIndex = tab,
            onSelect = { tab = it },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(top = 8.dp)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (tab) {
                0 -> MemoryQuickContent(viewModel)
                else -> if (knowledgeVisited) KnowledgeQuickContent(viewModel)
            }
        }
    }
}

/** 库面板 · 记忆页签：记忆总开关 + memory.md 预览（只读，完整编辑在「库 → 记忆」页）。 */
@Composable
private fun MemoryQuickContent(viewModel: ChatViewModel) {
    // 订阅状态版本号（后台线程更新 memory.md 时触发重组）。
    @Suppress("UNUSED_VARIABLE")
    val tick = MemoryBank.statusTick
    val memory = viewModel.settings.memory
    val charCount = MemoryBank.charCount()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ModeToggleRow(
            title = VaporI18n.localize("记忆"),
            checked = memory.enabled,
            onCheckedChange = { viewModel.applyMemoryEnabled(it) },
        )
        ModeHintText(
            VaporI18n.localize(
                if (!memory.enabled) {
                    "已关闭：memory.md 不拼进对话，也不提供记忆工具；文件内容保留"
                } else {
                    "已开启：每次对话把整份 memory.md 拼进上下文（$charCount 字）"
                },
            ),
        )
        VaporGroupTitle(
            title = VaporI18n.localize("memory.md"),
            ghost = VaporGhostIcons.History,
            aside = VaporI18n.localize("$charCount 字"),
            modifier = Modifier.padding(top = 4.dp),
        )
        if (!MemoryBank.hasEntries()) {
            VaporEmptyState(
                title = VaporI18n.localize("memory.md 还没有内容"),
                subtitle = VaporI18n.localize("在「库 → 记忆」里编辑，或对话里说「记住……」"),
                modifier = Modifier.padding(vertical = 12.dp),
            )
        } else {
            val preview = MemoryBank.content.trim().let { text ->
                if (text.length > 600) text.take(600).trimEnd() + "\n…（在「库 → 记忆」查看全文）" else text
            }
            VaporText(
                text = preview,
                style = VaporType.BodySmall.copy(lineHeight = 18.sp),
                color = VaporColors.OnSurface,
            )
        }
    }
}

/** 库面板 · 知识库页签：知识库总开关 + 资料列表（只读，完整管理在「库 → 知识库」页）。 */
@Composable
private fun KnowledgeQuickContent(viewModel: ChatViewModel) {
    val repository = viewModel.knowledgeRepository
    val revision by repository.revision.collectAsState()
    var items by remember { mutableStateOf<List<KnowledgeItemInfo>>(emptyList()) }
    var excerpts by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(revision) {
        // 与「库 → 知识库」页同一口径：简化机制不再切库；遗留多库（课程 / 记忆库等）的资料一并列出，
        // 与对话召回 / kb_* 工具（knowledgeScopeFor 返回全部知识库）一致，不再只显示最早创建的那个库。
        val bases = runCatching { repository.listAllBases() }.getOrDefault(emptyList())
        val records = runCatching { bases.flatMap { repository.listItems(it.id) } }
            .getOrDefault(emptyList())
            .sortedByDescending { it.updatedAt }
        items = records
        excerpts = records.associate { item ->
            item.id to (runCatching { repository.itemExcerpt(item.id) }.getOrNull()?.excerpt.orEmpty())
        }
        loaded = true
    }
    val enabled = viewModel.settings.knowledge.enabled
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ModeToggleRow(
            title = VaporI18n.localize("知识库"),
            checked = enabled,
            onCheckedChange = { viewModel.applyKnowledgeEnabled(it) },
        )
        ModeHintText(
            VaporI18n.localize(
                when {
                    !enabled -> "已关闭：不参与对话召回，也不提供知识工具；数据仍保留"
                    items.isNotEmpty() -> "已开启：对话时会按提问自动参考这里的资料"
                    else -> "已开启：还没有资料，去「库 → 知识库」添加"
                },
            ),
        )
        VaporGroupTitle(
            title = VaporI18n.localize("资料"),
            ghost = Icons.Outlined.Description,
            aside = VaporI18n.localize("${items.size} 条"),
            modifier = Modifier.padding(top = 4.dp),
        )
        when {
            !loaded -> VaporText(
                text = VaporI18n.localize("正在读取资料…"),
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
            items.isEmpty() -> VaporEmptyState(
                title = VaporI18n.localize("还没有资料"),
                subtitle = VaporI18n.localize("在「库 → 知识库」里点右上角 ＋ 添加资料"),
                modifier = Modifier.padding(vertical = 12.dp),
            )
            else -> items.forEach { item ->
                VaultItemRow(
                    item = item,
                    excerpt = excerpts[item.id],
                    selectionMode = false,
                    selected = false,
                    onClick = null,
                    onMore = null,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
        }
    }
}