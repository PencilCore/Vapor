// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pencilcore.vapor.android.CommandMatcher
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.work.toolDisplayName

/** 模板一句话摘要：确认策略 + 豁免 / 黑名单条数。 */
internal fun approvalTemplateSummary(template: ApprovalTemplate): String {
    val base = if (template.confirmSensitive) {
        val exempt = template.autoApprovedTools.size
        if (exempt > 0) "敏感工具需确认（$exempt 个豁免）" else "敏感工具需确认"
    } else {
        "所有工具直接执行、不弹窗"
    }
    val black = if (template.commandBlacklist.isNotEmpty()) " · 黑名单 ${template.commandBlacklist.size} 条" else ""
    return base + black
}

/**
 * 工具权限设置：
 * - 审批模式是一组用户可编辑的模板：内置「按需确认 / 无需确认 / 全部放行」三个默认模板，
 *   可改名、改配置、恢复默认、复制新建、删除自定义模板；
 * - 每个模板决定两件事：敏感工具调用前是否弹窗确认（confirmSensitive + 逐工具豁免），
 *   以及该模板启用时生效的命令黑名单（命中即拒绝执行；内置「无需确认」默认带一份，
 *   root 命令可免弹窗直接执行，但黑名单命令仍会被拦）；
 * - 命令白名单全局生效：命中的完整命令绕过命令黑名单、内置硬拦截与确认弹窗。
 */
@Composable
fun ToolApprovalSettingsScreen(
    approval: ToolApprovalSettings,
    tools: List<OrchestrationToolInfo>,
    enabled: Boolean,
    onChange: (ToolApprovalSettings) -> Unit,
    onBack: () -> Unit,
    embedded: Boolean = false,
) {
    val normalized = approval.normalized()
    val active = normalized.activeTemplate()
    val whitelist = normalized.commandWhitelist
    val blacklist = active.commandBlacklist
    var whitelistInput by remember { mutableStateOf("") }
    var blacklistInput by remember { mutableStateOf("") }
    var nameDraft by remember(active.id) { mutableStateOf(active.name) }
    var pendingActivate by remember { mutableStateOf<String?>(null) }
    var pendingReset by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf(false) }

    fun updateActive(transform: (ApprovalTemplate) -> ApprovalTemplate) {
        onChange(normalized.withActiveTemplate(transform))
    }
    fun addBlacklistEntry() {
        val entry = CommandMatcher.normalize(blacklistInput)
        if (entry.isEmpty() || entry in blacklist || blacklist.size >= CommandMatcher.MAX_ENTRIES) return
        updateActive { it.copy(commandBlacklist = blacklist + entry) }
        blacklistInput = ""
    }
    fun addWhitelistEntry() {
        val entry = CommandMatcher.normalize(whitelistInput)
        if (entry.isEmpty() || entry in whitelist || whitelist.size >= CommandMatcher.MAX_ENTRIES) return
        onChange(normalized.copy(commandWhitelist = whitelist + entry))
        whitelistInput = ""
    }

    val sensitiveTools = remember(tools) { tools.filter { it.sensitive } }
    val grouped = remember(sensitiveTools) { groupOrchestrationTools(sensitiveTools) }
    val confirmCount = sensitiveTools.count { shouldConfirmApproval(normalized, it.name, sensitive = true) }
    val defaultForActive = remember(active.id) { defaultApprovalTemplates().firstOrNull { it.id == active.id } }
    val canReset = defaultForActive != null && active != defaultForActive
    val canAddTemplate = normalized.templates.size < ApprovalTemplate.MAX_TEMPLATES

    VaporLazyPage(
        title = "工具权限",
        onBack = onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        embedded = embedded,
        embeddedReserveDock = false,
    ) {
        item(key = "group-modes") { VaporGroupTitle(title = "审批模式", ghost = VaporGhostIcons.Shield) }
        item(key = "card-modes") {
            SettingsCard {
                normalized.templates.forEachIndexed { index, template ->
                    if (index > 0) SettingsRowDivider()
                    val isActive = template.id == active.id
                    SettingsLinkRow(
                        title = template.name,
                        subtitle = approvalTemplateSummary(template),
                        value = if (isActive) "使用中" else null,
                        titleColor = if (isActive) VaporColors.Primary else VaporColors.OnSurface,
                        showChevron = false,
                        enabled = enabled && !isActive,
                        onClick = {
                            // 切到仍需弹窗确认的模板直接生效；切到免确认模板先二次确认（防误触放行 root）。
                            if (template.confirmSensitive) {
                                onChange(normalized.copy(mode = template.id))
                            } else {
                                pendingActivate = template.id
                            }
                        },
                    )
                }
                SettingsRowDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    VaporTextButton(
                        text = "新建模板",
                        onClick = {
                            normalized.withNewTemplate(active, name = "${active.name} 副本")?.let { (next, _) -> onChange(next) }
                        },
                        enabled = enabled && canAddTemplate,
                    )
                }
            }
        }

        item(key = "group-active") {
            VaporGroupTitle(
                title = "当前模板",
                aside = active.name,
                ghost = VaporGhostIcons.Tune,
            )
        }
        item(key = "card-active") {
            SettingsCard {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporTextField(
                        value = nameDraft,
                        onValueChange = { if (it.length <= ApprovalTemplate.MAX_NAME_LEN) nameDraft = it },
                        modifier = Modifier.weight(1f),
                        placeholder = "模板名称",
                        singleLine = true,
                        enabled = enabled,
                    )
                    VaporTextButton(
                        text = "重命名",
                        onClick = {
                            val clean = nameDraft.trim().take(ApprovalTemplate.MAX_NAME_LEN)
                            if (clean.isNotEmpty() && clean != active.name) updateActive { it.copy(name = clean) }
                        },
                        enabled = enabled && nameDraft.trim().isNotEmpty() && nameDraft.trim() != active.name,
                    )
                }
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "敏感工具调用前确认",
                    checked = active.confirmSensitive,
                    enabled = enabled,
                    onCheckedChange = { checked -> updateActive { it.copy(confirmSensitive = checked) } },
                )
                SettingsRowDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (active.builtin) {
                        VaporTextButton(
                            text = "恢复默认",
                            onClick = { pendingReset = true },
                            enabled = enabled && canReset,
                        )
                    } else {
                        VaporTextButton(
                            text = "删除模板",
                            onClick = { pendingDelete = true },
                            enabled = enabled,
                            isDanger = true,
                        )
                    }
                }
            }
        }

        item(key = "group-tools") {
            VaporGroupTitle(
                title = "敏感工具确认",
                aside = if (active.confirmSensitive) "$confirmCount/${sensitiveTools.size}" else "全部放行",
                ghost = VaporGhostIcons.Handyman,
            )
        }
        grouped.forEachIndexed { groupIndex, (group, items) ->
            item(key = "card-approval-$group") {
                SettingsCard(modifier = if (groupIndex == 0) Modifier else Modifier.padding(top = 10.dp)) {
                    val needCount = items.count { shouldConfirmApproval(normalized, it.name, sensitive = true) }
                    SettingsSubLabel(
                        text = toolGroupLabel(group),
                        aside = if (active.confirmSensitive) "$needCount/${items.size}" else "全部放行",
                    )
                    items.forEachIndexed { index, tool ->
                        if (index > 0) SettingsRowDivider()
                        val needsConfirm = shouldConfirmApproval(normalized, tool.name, sensitive = true)
                        SettingsSwitchRow(
                            title = toolDisplayName(tool.name),
                            checked = needsConfirm,
                            enabled = enabled && active.confirmSensitive,
                            onCheckedChange = { checked ->
                                if (!active.confirmSensitive) return@SettingsSwitchRow
                                updateActive { t ->
                                    t.copy(
                                        autoApprovedTools = if (checked) t.autoApprovedTools - tool.name else t.autoApprovedTools + tool.name,
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
        if (sensitiveTools.isEmpty()) {
            item(key = "approval-empty") {
                SettingsFootnote("当前没有敏感工具。")
            }
        }

        item(key = "group-blacklist") {
            VaporGroupTitle(
                title = "命令黑名单",
                aside = "${blacklist.size}/${CommandMatcher.MAX_ENTRIES}",
                ghost = VaporGhostIcons.Tune,
            )
        }
        item(key = "card-blacklist-input") {
            SettingsCard {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporTextField(
                        value = blacklistInput,
                        onValueChange = { blacklistInput = it },
                        modifier = Modifier.weight(1f),
                        placeholder = "输入要拦截的命令",
                        singleLine = true,
                        enabled = enabled,
                    )
                    VaporTextButton(
                        text = "添加",
                        onClick = { addBlacklistEntry() },
                        enabled = enabled && CommandMatcher.normalize(blacklistInput).isNotEmpty() && blacklist.size < CommandMatcher.MAX_ENTRIES,
                    )
                }
            }
        }
        item(key = "card-blacklist-list") {
            SettingsCard {
                if (blacklist.isEmpty()) {
                    VaporText(
                        text = "当前模板没有黑名单命令",
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                    )
                } else {
                    Column {
                        blacklist.forEachIndexed { index, entry ->
                            if (index > 0) SettingsRowDivider()
                            SettingsLinkRow(
                                title = entry,
                                value = "移除",
                                showChevron = false,
                                enabled = enabled,
                                onClick = { updateActive { it.copy(commandBlacklist = blacklist - entry) } },
                            )
                        }
                    }
                }
            }
        }

        item(key = "group-whitelist") {
            VaporGroupTitle(
                title = "命令白名单",
                aside = "${whitelist.size}/${CommandMatcher.MAX_ENTRIES}",
                ghost = VaporGhostIcons.Tune,
            )
        }
        item(key = "card-whitelist-input") {
            SettingsCard {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporTextField(
                        value = whitelistInput,
                        onValueChange = { whitelistInput = it },
                        modifier = Modifier.weight(1f),
                        placeholder = "输入命令",
                        singleLine = true,
                        enabled = enabled,
                    )
                    VaporTextButton(
                        text = "添加",
                        onClick = { addWhitelistEntry() },
                        enabled = enabled && CommandMatcher.normalize(whitelistInput).isNotEmpty() && whitelist.size < CommandMatcher.MAX_ENTRIES,
                    )
                }
            }
        }
        item(key = "card-whitelist-list") {
            SettingsCard {
                if (whitelist.isEmpty()) {
                    VaporText(
                        text = "还没有白名单命令",
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                    )
                } else {
                    Column {
                        whitelist.forEachIndexed { index, entry ->
                            if (index > 0) SettingsRowDivider()
                            SettingsLinkRow(
                                title = entry,
                                value = "移除",
                                showChevron = false,
                                enabled = enabled,
                                onClick = { onChange(normalized.copy(commandWhitelist = whitelist - entry)) },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingActivate?.let { targetId ->
        val target = normalized.templates.firstOrNull { it.id == targetId }
        if (target == null) {
            pendingActivate = null
        } else {
            VaporConfirmDialog(
                title = "切换为「${target.name}」？",
                message = "切换后所有敏感工具（含 shell / root_command）直接执行、不再弹窗确认；该模板的命令黑名单与内置硬拦截仍会生效。",
                confirmText = "切换",
                danger = true,
                onConfirm = {
                    pendingActivate = null
                    onChange(normalized.copy(mode = target.id))
                },
                onDismiss = { pendingActivate = null },
            )
        }
    }

    if (pendingReset) {
        val def = defaultForActive
        if (def == null) {
            pendingReset = false
        } else {
            VaporConfirmDialog(
                title = "恢复默认模板？",
                message = "将「${active.name}」的名称、工具确认设置与命令黑名单恢复为默认内容。",
                confirmText = "恢复默认",
                danger = true,
                onConfirm = {
                    pendingReset = false
                    updateActive { def }
                    nameDraft = def.name
                },
                onDismiss = { pendingReset = false },
            )
        }
    }

    if (pendingDelete) {
        VaporConfirmDialog(
            title = "删除模板「${active.name}」？",
            message = "删除后不可恢复；如果它是当前模板，将自动切回「按需确认」。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                pendingDelete = false
                val rest = normalized.templates.filterNot { it.id == active.id }
                val nextMode = if (normalized.mode == active.id) ToolApprovalSettings.MODE_ASK else normalized.mode
                onChange(normalized.copy(templates = rest, mode = nextMode).normalized())
            },
            onDismiss = { pendingDelete = false },
        )
    }
}