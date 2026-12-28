// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.automation.ExperienceBank
import studio.unl.vapor.automation.LearnBank
import studio.unl.vapor.knowledge.KnowledgeRepository
import studio.unl.vapor.knowledge.KnowledgeVault
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.memory.FlashMemoryLinkStore
import studio.unl.vapor.memory.MemoryBank
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/** 清空页里的每一项可清空数据：标题、说明与二次确认文案。 */
private enum class ClearDataTarget(
    val title: String,
    val description: String,
    val confirmTitle: String,
    val confirmMessage: String,
    val doneLabel: String,
) {
    CHATS(
        title = "聊天数据",
        description = "全部会话、消息与附件图片",
        confirmTitle = "清空聊天数据？",
        confirmMessage = "将永久删除全部会话（含归档与回收站）、消息、文件夹与附件图片，不可恢复。",
        doneLabel = "聊天数据",
    ),
    USAGE(
        title = "用量统计",
        description = "模型调用流水与费用估算",
        confirmTitle = "清空用量统计？",
        confirmMessage = "将清空全部用量流水，不可恢复；之后新产生的用量照常统计。",
        doneLabel = "用量统计",
    ),
    MEMORIES(
        title = "记忆",
        description = "memory.md 的全部内容",
        confirmTitle = "清空记忆？",
        confirmMessage = "将清空 memory.md 的全部内容（恢复成默认空白模板），不可恢复。",
        doneLabel = "记忆",
    ),
    KNOWLEDGE(
        title = "知识库",
        description = "全部知识库、资料与标签记录",
        confirmTitle = "清空知识库？",
        confirmMessage = "将永久删除全部知识库、资料、原文与标签记录（保留标签模板），不可恢复。",
        doneLabel = "知识库",
    ),
    FLASH(
        title = "闪记",
        description = "全部闪记、截图与关联记录",
        confirmTitle = "清空闪记？",
        confirmMessage = "将永久删除全部闪记（含回收站）、截图与关联的知识库记录，不可恢复。",
        doneLabel = "闪记",
    ),
    EXPERIENCE(
        title = "自动化经验",
        description = "全部经验卡",
        confirmTitle = "清空自动化经验？",
        confirmMessage = "将永久删除全部自动化经验卡，不可恢复。",
        doneLabel = "自动化经验",
    ),
    LEARN(
        title = "学习记录",
        description = "全部录制的学习记录",
        confirmTitle = "清空学习记录？",
        confirmMessage = "将永久删除全部学习记录，不可恢复。",
        doneLabel = "学习记录",
    ),
    ALL(
        title = "清空全部数据",
        description = "清空以上全部内容，保留设置、模型与密钥",
        confirmTitle = "清空全部数据？",
        confirmMessage = "将永久删除以上全部内容（聊天数据、用量统计、记忆、知识库、闪记、自动化经验与学习记录），" +
            "设置、模型与密钥保留。此操作不可恢复。",
        doneLabel = "全部数据",
    ),
}

/**
 * 设置 → 存储与关于 → 清空数据：
 * 逐项清空聊天数据、用量统计、记忆、知识库、闪记、自动化经验与学习记录，或一键清空全部（保留设置 / 模型 / 密钥）。
 * 每项都先弹二次确认、明确标注不可恢复；清空后立即刷新对应页面的数据与这里的计数。
 */
@Composable
fun ClearDataScreen(
    viewModel: ChatViewModel,
    knowledgeRepository: KnowledgeRepository,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ClearDataTarget?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    // 需要挂起查询的计数：用量流水、知识库（库 / 资料 / 标签记录）。
    var usageCount by remember { mutableIntStateOf(0) }
    var kbBaseCount by remember { mutableIntStateOf(0) }
    var kbItemCount by remember { mutableIntStateOf(0) }
    var kbEntryCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshTick) {
        usageCount = viewModel.usageRecordCount()
        val bases = withContext(Dispatchers.IO) {
            runCatching { knowledgeRepository.listAllBases() }.getOrDefault(emptyList())
        }
        kbBaseCount = bases.size
        kbItemCount = bases.sumOf { it.itemCount }
        kbEntryCount = withContext(Dispatchers.IO) {
            runCatching { KnowledgeVault.get(context).entries().size }.getOrDefault(0)
        }
    }

    val chatCount = viewModel.conversations.size + viewModel.archivedConversations.size + viewModel.trashedConversations.size
    val memoryCount = MemoryBank.charCount()
    val flashCount = FlashBank.flashes.size + FlashBank.trashedFlashes.size
    val experienceCount = ExperienceBank.experiences.size
    val learnCount = LearnBank.sessions.size

    fun countLabel(target: ClearDataTarget): String? = when (target) {
        ClearDataTarget.CHATS -> "$chatCount 个会话"
        ClearDataTarget.USAGE -> "$usageCount 条记录"
        ClearDataTarget.MEMORIES -> if (MemoryBank.hasEntries()) "$memoryCount 字" else "空"
        ClearDataTarget.KNOWLEDGE -> "$kbBaseCount 库 · ${kbItemCount + kbEntryCount} 条"
        ClearDataTarget.FLASH -> "$flashCount 条"
        ClearDataTarget.EXPERIENCE -> "$experienceCount 张"
        ClearDataTarget.LEARN -> "$learnCount 条"
        ClearDataTarget.ALL -> null
    }

    fun iconOf(target: ClearDataTarget): ImageVector = when (target) {
        ClearDataTarget.CHATS -> Icons.Outlined.ChatBubbleOutline
        ClearDataTarget.USAGE -> Icons.Outlined.History
        ClearDataTarget.MEMORIES -> Icons.Outlined.Bookmarks
        ClearDataTarget.KNOWLEDGE -> Icons.Outlined.MenuBook
        ClearDataTarget.FLASH -> Icons.Outlined.FlashlightOn
        ClearDataTarget.EXPERIENCE -> Icons.Outlined.AutoAwesome
        ClearDataTarget.LEARN -> Icons.Outlined.Psychology
        ClearDataTarget.ALL -> Icons.Outlined.Delete
    }

    fun runClear(target: ClearDataTarget) {
        if (busy) return
        scope.launch {
            busy = true
            notice = null
            failure = null
            val result = runCatching {
                when (target) {
                    ClearDataTarget.CHATS -> viewModel.clearAllChatData()
                    ClearDataTarget.USAGE -> viewModel.clearUsageStats()
                    ClearDataTarget.MEMORIES -> {
                        val cleared = MemoryBank.clear()
                        FlashMemoryLinkStore.clearAll(context)
                        cleared
                    }
                    ClearDataTarget.KNOWLEDGE -> {
                        val bases = withContext(Dispatchers.IO) { knowledgeRepository.clearAllBases() }
                        val entries = KnowledgeVault.get(context).clearAllEntries()
                        bases + entries
                    }
                    ClearDataTarget.FLASH -> FlashBank.clearAll()
                    ClearDataTarget.EXPERIENCE -> ExperienceBank.clearAll()
                    ClearDataTarget.LEARN -> LearnBank.clearAll()
                    ClearDataTarget.ALL -> {
                        var total = viewModel.clearAllChatData()
                        total += viewModel.clearUsageStats()
                        total += MemoryBank.clear()
                        FlashMemoryLinkStore.clearAll(context)
                        total += FlashBank.clearAll()
                        total += ExperienceBank.clearAll()
                        total += LearnBank.clearAll()
                        total += withContext(Dispatchers.IO) { knowledgeRepository.clearAllBases() }
                        total += KnowledgeVault.get(context).clearAllEntries()
                        total
                    }
                }
            }
            result.onSuccess { count ->
                notice = if (count > 0) "已清空${target.doneLabel}" else "没有可清空的数据"
                refreshTick++
            }.onFailure { error ->
                failure = "清空失败：${error.message ?: "未知错误"}"
                refreshTick++
            }
            busy = false
        }
    }

    VaporLazyPage(
        title = "清空数据",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "clear-hint") {
            VaporText(
                text = "清空后不可恢复，请按需逐项清理；设置、模型与密钥不会被清空。",
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
        }
        if (busy) {
            item(key = "clear-busy") {
                VaporText(
                    text = "正在清空，请稍候…",
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
        notice?.let { message ->
            item(key = "clear-notice") {
                VaporText(
                    text = message,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
                    style = VaporType.Caption,
                    color = VaporColors.Primary,
                )
            }
        }
        failure?.let { message ->
            item(key = "clear-error") {
                VaporText(
                    text = message,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
                    style = VaporType.Caption,
                    color = VaporColors.Error,
                )
            }
        }

        item(key = "clear-group-chat") {
            VaporGroupTitle(title = "聊天与统计", ghost = VaporGhostIcons.Info)
        }
        item(key = "clear-row-chats") {
            SettingsCard {
                SettingsLinkRow(
                    title = ClearDataTarget.CHATS.title,
                    subtitle = ClearDataTarget.CHATS.description,
                    value = countLabel(ClearDataTarget.CHATS),
                    leadingIcon = iconOf(ClearDataTarget.CHATS),
                    enabled = !busy,
                    onClick = { pending = ClearDataTarget.CHATS },
                )
            }
        }
        item(key = "clear-row-usage") {
            SettingsCard {
                SettingsLinkRow(
                    title = ClearDataTarget.USAGE.title,
                    subtitle = ClearDataTarget.USAGE.description,
                    value = countLabel(ClearDataTarget.USAGE),
                    leadingIcon = iconOf(ClearDataTarget.USAGE),
                    enabled = !busy,
                    onClick = { pending = ClearDataTarget.USAGE },
                )
            }
        }

        item(key = "clear-group-knowledge") {
            VaporGroupTitle(title = "记忆与知识", ghost = VaporGhostIcons.Info)
        }
        item(key = "clear-row-memories") {
            SettingsCard {
                SettingsLinkRow(
                    title = ClearDataTarget.MEMORIES.title,
                    subtitle = ClearDataTarget.MEMORIES.description,
                    value = countLabel(ClearDataTarget.MEMORIES),
                    leadingIcon = iconOf(ClearDataTarget.MEMORIES),
                    enabled = !busy,
                    onClick = { pending = ClearDataTarget.MEMORIES },
                )
            }
        }
        item(key = "clear-row-knowledge") {
            SettingsCard {
                SettingsLinkRow(
                    title = ClearDataTarget.KNOWLEDGE.title,
                    subtitle = ClearDataTarget.KNOWLEDGE.description,
                    value = countLabel(ClearDataTarget.KNOWLEDGE),
                    leadingIcon = iconOf(ClearDataTarget.KNOWLEDGE),
                    enabled = !busy,
                    onClick = { pending = ClearDataTarget.KNOWLEDGE },
                )
            }
        }
        item(key = "clear-row-flash") {
            SettingsCard {
                SettingsLinkRow(
                    title = ClearDataTarget.FLASH.title,
                    subtitle = ClearDataTarget.FLASH.description,
                    value = countLabel(ClearDataTarget.FLASH),
                    leadingIcon = iconOf(ClearDataTarget.FLASH),
                    enabled = !busy,
                    onClick = { pending = ClearDataTarget.FLASH },
                )
            }
        }

        item(key = "clear-group-automation") {
            VaporGroupTitle(title = "自动化", ghost = VaporGhostIcons.Info)
        }
        item(key = "clear-row-experience") {
            SettingsCard {
                SettingsLinkRow(
                    title = ClearDataTarget.EXPERIENCE.title,
                    subtitle = ClearDataTarget.EXPERIENCE.description,
                    value = countLabel(ClearDataTarget.EXPERIENCE),
                    leadingIcon = iconOf(ClearDataTarget.EXPERIENCE),
                    enabled = !busy,
                    onClick = { pending = ClearDataTarget.EXPERIENCE },
                )
            }
        }
        item(key = "clear-row-learn") {
            SettingsCard {
                SettingsLinkRow(
                    title = ClearDataTarget.LEARN.title,
                    subtitle = ClearDataTarget.LEARN.description,
                    value = countLabel(ClearDataTarget.LEARN),
                    leadingIcon = iconOf(ClearDataTarget.LEARN),
                    enabled = !busy,
                    onClick = { pending = ClearDataTarget.LEARN },
                )
            }
        }

        item(key = "clear-group-all") {
            VaporGroupTitle(title = "全部", ghost = VaporGhostIcons.Warning)
        }
        item(key = "clear-row-all") {
            SettingsCard {
                SettingsLinkRow(
                    title = ClearDataTarget.ALL.title,
                    subtitle = ClearDataTarget.ALL.description,
                    leadingIcon = iconOf(ClearDataTarget.ALL),
                    titleColor = VaporColors.Error,
                    enabled = !busy,
                    onClick = { pending = ClearDataTarget.ALL },
                )
            }
        }
    }

    pending?.let { target ->
        VaporConfirmDialog(
            title = target.confirmTitle,
            message = target.confirmMessage,
            confirmText = if (target == ClearDataTarget.ALL) "全部清空" else "清空",
            danger = true,
            onConfirm = {
                pending = null
                runClear(target)
            },
            onDismiss = { pending = null },
        )
    }
}