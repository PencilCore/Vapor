// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.project

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.Conversation
import studio.unl.vapor.displayMessageCount
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporCard
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporListItem
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 项目管理全屏页（从「菜单与筛选 → 项目 → 管理项目…」进入）：
 * - 列表页：只列项目（图标 + 名称 + 一行「N 个会话 · M 个文件」），右上角 ＋ 新建；
 * - 详情页：会话 / 文件 / 设置；设置页只有「编辑项目」「删除项目」两行，编辑内容都在编辑弹层里改。
 * 删除项目时默认只删除项目条目并解绑会话，项目文件夹与文件保留（需在确认弹层里显式打开开关才删除）。
 */
@Composable
fun ProjectManagerScreen(
    viewModel: ChatViewModel,
    initialProjectId: String? = null,
    onBack: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onStartProjectConversation: (String) -> Unit,
) {
    var selectedId by remember(initialProjectId) {
        mutableStateOf(initialProjectId?.takeIf { id -> viewModel.projects.any { it.id == id } })
    }
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Project?>(null) }
    var deleting by remember { mutableStateOf<Project?>(null) }
    val selected = selectedId?.let { id -> viewModel.projects.firstOrNull { it.id == id } }
    val backFromDetail = selected != null && initialProjectId == null
    val handleBack: () -> Unit = {
        if (backFromDetail) selectedId = null else onBack()
    }
    BackHandler(onBack = handleBack)

    if (selected == null) {
        ProjectListPage(
            viewModel = viewModel,
            onBack = onBack,
            onCreate = { creating = true },
            onOpen = { project -> selectedId = project.id },
        )
    } else {
        ProjectDetailPage(
            viewModel = viewModel,
            project = selected,
            onBack = handleBack,
            onEdit = { editing = selected },
            onDelete = { deleting = selected },
            onOpenConversation = onOpenConversation,
            onStartProjectConversation = { onStartProjectConversation(selected.id) },
        )
    }

    if (creating) {
        ProjectEditorSheet(
            project = null,
            onSave = { name, icon, description, instructions ->
                val created = viewModel.createProject(name, icon, description, instructions)
                creating = false
                if (created != null && initialProjectId == null) selectedId = created.id
            },
            onDismiss = { creating = false },
        )
    }

    editing?.let { target ->
        ProjectEditorSheet(
            project = target,
            onSave = { name, icon, description, instructions ->
                viewModel.updateProject(target.id, name, icon, description, instructions)
                editing = null
            },
            onDismiss = { editing = null },
        )
    }

    deleting?.let { target ->
        val fileCount = viewModel.projectFiles[target.id]?.size ?: 0
        DeleteProjectDialog(
            project = target,
            fileCount = fileCount,
            onConfirm = { deleteFiles ->
                viewModel.deleteProject(target.id, deleteFiles)
                deleting = null
                if (selectedId == target.id) selectedId = null
            },
            onDismiss = { deleting = null },
        )
    }
}

/**
 * 独立的新建项目弹层：主界面「菜单与筛选 → 项目 → 新建项目」与「移动到项目… → 新建项目…」直接弹出，
 * 不再先把项目管理全屏页拉到后面（取消后留在原页面）。保存成功返回创建好的项目，取消 / 点遮罩返回 null。
 */
@Composable
fun ProjectCreateSheet(
    viewModel: ChatViewModel,
    onCreated: (Project) -> Unit,
    onDismiss: () -> Unit,
) {
    ProjectEditorSheet(
        project = null,
        onSave = { name, icon, description, instructions ->
            val created = viewModel.createProject(name, icon, description, instructions)
            if (created != null) onCreated(created) else onDismiss()
        },
        onDismiss = onDismiss,
    )
}

@Composable
private fun ProjectListPage(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    onCreate: () -> Unit,
    onOpen: (Project) -> Unit,
) {
    val projects = viewModel.projects
    VaporLazyPage(
        title = "项目",
        onBack = onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        actions = {
            VaporIconButton(
                icon = Icons.Outlined.Add,
                contentDescription = "新建项目",
                onClick = onCreate,
            )
        },
    ) {
        if (projects.isEmpty()) {
            item(key = "project-empty") {
                VaporEmptyState(
                    title = "还没有项目",
                    subtitle = "项目拥有独立文件夹和项目指令，项目内对话共享这些资料。",
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        } else {
            items(projects.size, key = { index -> "project-${projects[index].id}" }) { index ->
                val project = projects[index]
                val count = viewModel.conversations.count { it.projectId == project.id }
                val files = viewModel.projectFiles[project.id].orEmpty()
                VaporCard(
                    modifier = Modifier.clickable { onOpen(project) },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        VaporText(
                            text = project.icon,
                            style = VaporType.PageTitle.copy(fontSize = 24.sp, lineHeight = 30.sp),
                            maxLines = 1,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            VaporText(
                                text = project.name,
                                style = VaporType.BodySmall.copy(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
                                color = VaporColors.OnSurface,
                                maxLines = 1,
                            )
                            VaporText(
                                text = "$count 个会话 · ${files.size} 个文件",
                                modifier = Modifier.padding(top = 2.dp),
                                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                                color = VaporColors.OnSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectDetailPage(
    viewModel: ChatViewModel,
    project: Project,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onStartProjectConversation: () -> Unit,
) {
    var section by rememberSaveable(project.id) { mutableIntStateOf(0) }
    var fileToDelete by remember { mutableStateOf<ProjectFile?>(null) }
    val context = LocalContext.current
    val projectConversations = remember(viewModel.conversations, project.id) {
        viewModel.conversations
            .filter { it.projectId == project.id }
            .sortedByDescending { it.updatedAt }
    }
    val files = viewModel.projectFiles[project.id].orEmpty()
    val importing = viewModel.projectImportingId == project.id
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importProjectFiles(project.id, uris) { result ->
                val message = when {
                    result == null -> "导入失败"
                    result.failed == 0 -> "已导入 ${result.imported} 个文件"
                    result.imported == 0 -> "导入失败：${result.errors.firstOrNull() ?: "无法读取所选文件"}"
                    else -> "已导入 ${result.imported} 个，失败 ${result.failed} 个"
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    // 进入文件页 / 切换项目时重新扫描磁盘，拿到终端或模型在项目文件夹里新建 / 删除后的最新清单。
    LaunchedEffect(project.id, section) {
        if (section == 1) viewModel.refreshProjectFiles(project.id)
    }

    fileToDelete?.let { target ->
        VaporConfirmDialog(
            title = "删除文件？",
            message = "「${target.relativePath}」将从项目文件夹中删除，无法恢复。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                fileToDelete = null
                viewModel.deleteProjectFile(project.id, target.id)
            },
            onDismiss = { fileToDelete = null },
        )
    }

    VaporLazyPage(
        title = "${project.icon} ${project.name}",
        onBack = onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        actions = {
            VaporIconButton(
                icon = Icons.Outlined.Edit,
                contentDescription = "编辑项目",
                onClick = onEdit,
            )
        },
    ) {
        item(key = "project-detail-tabs") {
            VaporSegmentedTabs(
                tabs = listOf("会话", "文件", "设置"),
                selectedIndex = section,
                onSelect = { section = it },
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }

        when (section) {
            0 -> {
                item(key = "project-new-chat") {
                    VaporButton(
                        text = "新对话",
                        onClick = onStartProjectConversation,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                if (projectConversations.isEmpty()) {
                    item(key = "project-conv-empty") {
                        VaporEmptyState(
                            title = "这个项目还没有对话",
                            subtitle = "点上方按钮新建对话；新对话会自动归属到这个项目，并共享项目指令与项目文件夹。",
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    }
                } else {
                    items(projectConversations.size, key = { index -> "project-conv-${projectConversations[index].id}" }) { index ->
                        val conv = projectConversations[index]
                        ProjectConversationCard(
                            conversation = conv,
                            onClick = { onOpenConversation(conv.id) },
                        )
                    }
                }
            }

            1 -> {
                item(key = "project-folder-info") {
                    VaporCard {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                VaporIcon(
                                    imageVector = Icons.Outlined.FolderOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = VaporColors.OnSurfaceVariant,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    VaporText(
                                        text = "项目文件夹",
                                        style = VaporType.BodySmall.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
                                        color = VaporColors.OnSurface,
                                    )
                                    VaporText(
                                        text = "files/projects/${project.id}/",
                                        style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                                        color = VaporColors.OnSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            VaporText(
                                text = "终端、Linux 沙盒与模型共用此文件夹。",
                                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                                color = VaporColors.OnSurfaceVariant,
                            )
                        }
                    }
                }
                item(key = "project-file-actions") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VaporButton(
                            text = if (importing) "导入中…" else "导入文件",
                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                            enabled = !importing,
                            modifier = Modifier.weight(1f),
                        )
                        VaporTextButton(
                            text = "刷新",
                            onClick = { viewModel.refreshProjectFiles(project.id) },
                        )
                    }
                }
                if (files.isEmpty()) {
                    item(key = "project-files-empty") {
                        VaporEmptyState(
                            title = "项目文件夹是空的",
                            subtitle = "点「导入文件」把资料放进项目，或在终端 / 对话里让模型直接生成到项目文件夹。",
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                } else {
                    items(files.size, key = { index -> "project-file-${files[index].id}" }) { index ->
                        val file = files[index]
                        ProjectFileCard(
                            file = file,
                            onOpen = { openProjectFile(context, file) },
                            onDelete = { fileToDelete = file },
                        )
                    }
                }
            }

            else -> {
                item(key = "project-settings") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        VaporListItem(
                            headline = "编辑项目",
                            onClick = onEdit,
                            leading = { colors ->
                                VaporIcon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = colors.icon,
                                )
                            },
                        )
                        VaporListItem(
                            headline = "删除项目",
                            onClick = onDelete,
                            headlineColor = VaporColors.Error,
                            leading = {
                                VaporIcon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = VaporColors.Error,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectConversationCard(
    conversation: Conversation,
    onClick: () -> Unit,
) {
    val timeLabel = remember(conversation.updatedAt) {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(conversation.updatedAt))
    }
    VaporCard(modifier = Modifier.clickable(onClick = onClick)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(
                text = "💬",
                style = VaporType.PageTitle.copy(fontSize = 20.sp, lineHeight = 24.sp),
                maxLines = 1,
            )
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = conversation.title.ifBlank { "新对话" },
                    style = VaporType.BodySmall.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                VaporText(
                    text = "${conversation.displayMessageCount()} 条消息 · $timeLabel",
                    modifier = Modifier.padding(top = 2.dp),
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ProjectFileCard(
    file: ProjectFile,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    VaporCard(modifier = Modifier.clickable(onClick = onOpen)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(
                text = if (file.isImage) "🖼️" else "📄",
                style = VaporType.PageTitle.copy(fontSize = 20.sp, lineHeight = 24.sp),
                maxLines = 1,
            )
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = file.name,
                    style = VaporType.BodySmall.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                VaporText(
                    text = "${formatFileSize(file.sizeBytes)} · ${file.relativePath}",
                    modifier = Modifier.padding(top = 2.dp),
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            VaporTextButton(
                text = "删除",
                onClick = onDelete,
                isDanger = true,
            )
        }
    }
}

@Composable
private fun ProjectEditorSheet(
    project: Project?,
    onSave: (name: String, icon: String, description: String, instructions: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var icon by remember(project?.id) { mutableStateOf(project?.icon ?: "📁") }
    var name by remember(project?.id) { mutableStateOf(project?.name.orEmpty()) }
    var description by remember(project?.id) { mutableStateOf(project?.description.orEmpty()) }
    var instructions by remember(project?.id) { mutableStateOf(project?.instructions.orEmpty()) }
    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(title = if (project == null) "新建项目" else "编辑项目")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaporTextField(
                    value = icon,
                    onValueChange = { value -> icon = value.take(4) },
                    modifier = Modifier.widthIn(max = 84.dp),
                    placeholder = "📁",
                    singleLine = true,
                )
                VaporTextField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    modifier = Modifier.weight(1f),
                    placeholder = "项目名称",
                    singleLine = true,
                )
            }
            VaporTextField(
                value = description,
                onValueChange = { description = it.take(200) },
                placeholder = "一句话说明（可选）",
                singleLine = true,
            )
            VaporText(
                text = "项目指令",
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                color = VaporColors.OnSurfaceVariant,
            )
            VaporTextField(
                value = instructions,
                onValueChange = { instructions = it.take(4000) },
                placeholder = "写给这个项目里所有对话的长期要求，例如：背景资料、输出格式、工作规范…",
                singleLine = false,
                minLines = 4,
                maxLines = 8,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporButton(
                text = "取消",
                onClick = onDismiss,
                style = VaporButtonStyle.Ghost,
                modifier = Modifier.weight(1f),
            )
            VaporButton(
                text = "保存",
                onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) onSave(trimmed, icon.ifBlank { "📁" }, description, instructions)
                },
                enabled = name.isNotBlank(),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DeleteProjectDialog(
    project: Project,
    fileCount: Int,
    onConfirm: (deleteFiles: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var deleteFiles by remember { mutableStateOf(false) }
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporText(text = "删除项目？", style = VaporType.SheetTitle, maxLines = 2)
            VaporText(
                text = "「${project.name}」将被删除，项目内会话会保留并移出项目。",
                style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp),
                color = VaporColors.OnSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    VaporText(
                        text = "同时删除项目文件夹",
                        style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
                        color = VaporColors.OnSurface,
                    )
                    VaporText(
                        text = if (fileCount > 0) "文件夹里的 $fileCount 个文件将无法恢复" else "当前文件夹为空",
                        style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = VaporColors.TextTertiary,
                    )
                }
                VaporSwitch(
                    checked = deleteFiles,
                    onCheckedChange = { deleteFiles = it },
                    enabled = fileCount > 0,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporButton(
                text = "取消",
                onClick = onDismiss,
                style = VaporButtonStyle.Ghost,
                modifier = Modifier.weight(1f),
            )
            VaporButton(
                text = "删除项目",
                onClick = { onConfirm(deleteFiles && fileCount > 0) },
                style = VaporButtonStyle.Danger,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun openProjectFile(context: Context, file: ProjectFile) {
    val target = File(file.localPath)
    if (!target.isFile) {
        Toast.makeText(context, "文件已不存在，请刷新文件列表", Toast.LENGTH_SHORT).show()
        return
    }
    val opened = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, file.mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }.isSuccess
    if (!opened) {
        Toast.makeText(context, "没有找到可以打开这个文件的应用", Toast.LENGTH_SHORT).show()
    }
}

private fun formatFileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}