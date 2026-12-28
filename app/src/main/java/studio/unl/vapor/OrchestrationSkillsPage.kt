// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.android.PermissionTier
import com.pencilcore.vapor.orchestrator.ContextCompactor
import com.pencilcore.vapor.orchestrator.Skill
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporPageHost
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSlider
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.work.specOf
import studio.unl.vapor.work.toolDisplayName
import studio.unl.vapor.work.toolCategoryLabel as workToolGroupLabel
import studio.unl.vapor.workspace.LinuxSandboxSettingsScreen

private data class SkillDraft(
    val originalName: String,
    val name: String,
    val description: String,
    val body: String,
    val allowedTools: String,
)

@Composable
internal fun SkillsPage(viewModel: ChatViewModel, onBack: () -> Unit) {
    // 订阅版本号：导入 / 保存 / 删除 / 启停后本页才会重组。
    val revision = viewModel.skillsRevision
    val skills = remember(revision) { viewModel.skillInfos() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<SkillDraft?>(null) }
    var deleting by remember { mutableStateOf<OrchestrationSkillInfo?>(null) }
    var urlDialog by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    // 选文件导入：md（SKILL.md 文本）与 zip（技能包，可带 scripts / references）都按字节读，统一走 installSkillBytes。
    val importer = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16384)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    buf.write(chunk, 0, n)
                    if (buf.size() > 12 * 1024 * 1024) break
                }
                buf.toByteArray()
            }
        }.getOrNull() ?: ByteArray(0)
        val fallback = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')?.ifBlank { null }
            ?: "imported-skill"
        message = when {
            bytes.isEmpty() -> "导入失败：读不到文件内容"
            bytes.size > 12 * 1024 * 1024 -> "导入失败：文件超过 12MB"
            else -> skillInstallMessage(viewModel.installSkillBytes(bytes, fallbackName = fallback))
        }
    }
    fun installFromUrl(raw: String) {
        val url = raw.trim()
        if (url.isEmpty() || installing) return
        installing = true
        message = "正在下载安装…"
        scope.launch {
            val result = viewModel.installSkillFromUrl(url)
            installing = false
            message = skillInstallMessage(result)
            if (result.ok) urlDialog = false
        }
    }

    VaporLazyPage(
        title = "技能",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "skills-actions") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    VaporTextButton(
                        text = "导入 md/zip",
                        enabled = !installing,
                        onClick = {
                            importer.launch(arrayOf("text/markdown", "text/plain", "application/zip", "application/octet-stream", "*/*"))
                        },
                    )
                    VaporTextButton(
                        text = "从链接安装",
                        enabled = !installing,
                        onClick = { urlDialog = true },
                    )
                    VaporTextButton(
                        text = "从剪贴板",
                        enabled = !installing,
                        onClick = {
                            val clip = runCatching {
                                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                                cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                            }.getOrNull().orEmpty().trim()
                            when {
                                clip.isEmpty() -> message = "剪贴板是空的：先复制技能链接或 SKILL.md 文本"
                                SkillImport.looksLikeUrl(clip) -> installFromUrl(clip)
                                else -> message = skillInstallMessage(viewModel.installSkillBytes(clip.toByteArray(Charsets.UTF_8)))
                            }
                        },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporTextButton(
                        text = "新建",
                        enabled = !installing,
                        onClick = {
                            draft = SkillDraft("", "", "", "", "")
                        },
                    )
                    Spacer(Modifier.weight(1f))
                    VaporText(
                        text = "${skills.count { it.enabled }}/${skills.size} 已启用",
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
        message?.let { text ->
            item(key = "skills-message") {
                VaporText(
                    text = text,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
        if (skills.isEmpty()) {
            item(key = "skills-empty") {
                VaporEmptyState(
                    title = "还没有安装技能",
                    subtitle = "点上方按钮添加技能",
                )
            }
        } else {
            item(key = "skills-group") {
                VaporGroupTitle(title = "已安装技能", aside = "${skills.size} 个", ghost = VaporGhostIcons.FolderOpen)
            }
            item(key = "skills-card") {
                SettingsCard {
                    Column {
                        skills.forEachIndexed { index, skill ->
                            SkillBlock(
                                skill = skill,
                                onToggle = { enabled -> viewModel.setSkillEnabled(skill.name, enabled) },
                                onEdit = {
                                    draft = SkillDraft(
                                        originalName = skill.name,
                                        name = skill.name,
                                        description = skill.description,
                                        body = "",
                                        allowedTools = skill.allowedTools.orEmpty().joinToString(", "),
                                    )
                                },
                                onCopy = {
                                    val saved = viewModel.copyBuiltinAsUser(skill.name)
                                    message = if (saved == null) "复制失败" else "已复制为自定义技能 $saved"
                                },
                                onDelete = { deleting = skill },
                            )
                            if (index != skills.lastIndex) SettingsRowDivider()
                        }
                    }
                }
            }
        }
    }

    draft?.let { current ->
        SkillEditorDialog(
            draft = current,
            onDismiss = { draft = null },
            onSave = { name, description, body, allowed ->
                val mergedBody = body.ifBlank {
                    // 编辑已有技能时没重填正文：保留磁盘 / 内置里的原文。
                    val existing = viewModel.skillInfos().firstOrNull { it.name == current.originalName }
                    if (existing == null) "" else viewModel.skillBody(existing.name).orEmpty()
                }
                val saved = viewModel.saveUserSkill(name, description, mergedBody, allowed)
                message = when {
                    saved == null && viewModel.skillInfos().any { it.name == name.trim().lowercase() && it.source == "builtin" } ->
                        "名称与内置技能冲突，换一个名字"
                    saved == null -> "保存失败：名称只能包含字母、数字、- 与 _"
                    else -> "已保存技能 $saved"
                }
                draft = null
            },
        )
    }

    deleting?.let { target ->
        SkillDeleteDialog(
            name = target.name,
            onDismiss = { deleting = null },
            onConfirm = {
                val ok = viewModel.deleteUserSkill(target.name)
                message = if (ok) "已删除技能 ${target.name}" else "删除失败"
                deleting = null
            },
        )
    }

    if (urlDialog) {
        SkillUrlDialog(
            installing = installing,
            onDismiss = { if (!installing) urlDialog = false },
            onConfirm = { raw -> installFromUrl(raw) },
        )
    }
}

/** 安装结果 → 一句可读的提示。 */
private fun skillInstallMessage(result: SkillInstallResult): String = when {
    !result.ok -> "安装失败：${result.error ?: "未知错误"}"
    result.overwritten -> "已覆盖安装技能 ${result.name}" + (if (result.files > 0) "（附带 ${result.files} 个文件）" else "")
    else -> "已安装技能 ${result.name}" + (if (result.files > 0) "（附带 ${result.files} 个文件）" else "")
}

/** 从链接安装技能的弹层：粘贴 GitHub 仓库 / 文件页、raw SKILL.md 或 .zip 链接。 */
@Composable
private fun SkillUrlDialog(
    installing: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(VaporCorners.Soft)
                .background(VaporColors.PopoverSurface)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(text = "从链接安装技能", style = VaporType.PageTitle, color = VaporColors.OnSurface)
            VaporTextField(
                value = url,
                onValueChange = { url = it },
                placeholder = "https://github.com/owner/repo 或 SKILL.md / .zip 链接",
                enabled = !installing,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaporTextButton(text = "取消", enabled = !installing, onClick = onDismiss)
                Spacer(Modifier.width(6.dp))
                VaporButton(
                    text = if (installing) "安装中…" else "安装",
                    onClick = { onConfirm(url) },
                    enabled = url.isNotBlank() && !installing,
                )
            }
        }
    }
}

@Composable
private fun SkillBlock(
    skill: OrchestrationSkillInfo,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val allowed = skill.allowedTools.orEmpty()
    val isUser = skill.source == Skill.SOURCE_USER
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(
                text = skill.name,
                modifier = Modifier.weight(1f),
                style = OrchestrationRowTitle,
                color = if (skill.enabled) VaporColors.OnSurface else VaporColors.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            VaporText(
                text = if (isUser) "自定义" else "内置",
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
            VaporSwitch(
                checked = skill.enabled,
                onCheckedChange = onToggle,
            )
        }
        if (skill.description.isNotBlank()) {
            VaporText(
                text = skill.description,
                modifier = Modifier.padding(top = 4.dp),
                style = OrchestrationBody,
                color = VaporColors.OnSurfaceVariant,
            )
        }
        Row(
            modifier = Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            VaporText(text = "正文 ${skill.bodyLength} 字", style = VaporType.Caption, color = VaporColors.TextTertiary)
            VaporText(
                text = if (allowed.isEmpty()) "未限定工具" else "允许 ${allowed.size} 个工具",
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
            VaporText(
                text = if (skill.enabled) "已索引" else "已停用",
                style = VaporType.Caption,
                color = if (skill.enabled) VaporColors.OnSurfaceVariant else VaporColors.TextTertiary,
            )
        }
        if (allowed.isNotEmpty()) {
            VaporText(
                text = allowed.joinToString("、"),
                modifier = Modifier.padding(top = 4.dp),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
        }
        if (skill.files.isNotEmpty()) {
            VaporText(
                text = "附带文件 ${skill.files.size} 个：" + skill.files.joinToString("、"),
                modifier = Modifier.padding(top = 4.dp),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
        }
        Row(
            modifier = Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (isUser) {
                VaporTextButton(text = "编辑", onClick = onEdit)
                VaporTextButton(text = "删除", onClick = onDelete, isDanger = true)
            } else {
                VaporTextButton(text = "复制为自定义", onClick = onCopy)
            }
        }
    }
}

@Composable
private fun SkillEditorDialog(
    draft: SkillDraft,
    onDismiss: () -> Unit,
    onSave: (name: String, description: String, body: String, allowedTools: List<String>) -> Unit,
) {
    var name by remember(draft) { mutableStateOf(draft.name) }
    var description by remember(draft) { mutableStateOf(draft.description) }
    var body by remember(draft) { mutableStateOf(draft.body) }
    var allowed by remember(draft) { mutableStateOf(draft.allowedTools) }
    val editing = draft.originalName.isNotBlank()
    val canSave = name.isNotBlank() && (editing || body.isNotBlank())
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(VaporCorners.Soft)
                .background(VaporColors.PopoverSurface)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(
                text = if (editing) "编辑技能" else "新建技能",
                style = VaporType.PageTitle,
                color = VaporColors.OnSurface,
            )
            VaporTextField(
                value = name,
                onValueChange = { value -> name = value.filter { it.isLetterOrDigit() || it == '-' || it == '_' } },
                placeholder = "名称（字母 / 数字 / - / _）",
                enabled = !editing,
                modifier = Modifier.fillMaxWidth(),
            )
            VaporTextField(
                value = description,
                onValueChange = { description = it },
                placeholder = "一句话描述（模型据此决定是否加载）",
                modifier = Modifier.fillMaxWidth(),
            )
            VaporTextField(
                value = body,
                onValueChange = { body = it },
                placeholder = if (editing) "留空表示保留原正文" else "技能正文（Markdown）",
                singleLine = false,
                minLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            VaporTextField(
                value = allowed,
                onValueChange = { allowed = it },
                placeholder = "允许的工具，逗号分隔（可留空）",
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaporTextButton(text = "取消", onClick = onDismiss)
                Spacer(Modifier.width(6.dp))
                VaporButton(
                    text = "保存",
                    onClick = {
                        onSave(
                            name,
                            description,
                            body,
                            allowed.split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() },
                        )
                    },
                    enabled = canSave,
                )
            }
        }
    }
}

@Composable
private fun SkillDeleteDialog(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(VaporCorners.Soft)
                .background(VaporColors.PopoverSurface)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(text = "删除技能", style = VaporType.PageTitle, color = VaporColors.OnSurface)
            VaporText(
                text = "将删除本机的「$name」及其 SKILL.md，无法恢复。",
                style = VaporType.BodySmall,
                color = VaporColors.OnSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaporTextButton(text = "取消", onClick = onDismiss)
                Spacer(Modifier.width(6.dp))
                VaporButton(text = "删除", onClick = onConfirm)
            }
        }
    }
}
