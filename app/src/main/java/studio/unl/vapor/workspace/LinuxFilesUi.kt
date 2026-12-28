// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import studio.unl.vapor.i18n.VaporI18n
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.inputmethod.InputMethodManager
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporInputDialog
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.workspace.linux.LINUX_PREVIEW_MAX_BYTES
import studio.unl.vapor.workspace.linux.LinuxDirState
import studio.unl.vapor.workspace.linux.LinuxFileEntry
import studio.unl.vapor.workspace.linux.LinuxFileOpResult
import studio.unl.vapor.workspace.linux.LinuxRootfs
import studio.unl.vapor.workspace.linux.LinuxTextPreview
import studio.unl.vapor.workspace.linux.isSymlink
import studio.unl.vapor.workspace.linux.sanitizeLinuxFileName
import studio.unl.vapor.workspace.linux.uniqueLinuxChild

private const val INVALID_LINUX_NAME_HINT = "名称不能包含 / 或 \\，也不能是 . 或 .."
private const val SHARE_KEEP_COUNT = 6
private const val IMAGE_PREVIEW_MAX_BYTES = 12L * 1024 * 1024
private const val IMAGE_PREVIEW_MAX_DIMEN = 1280
private const val TEXT_PREVIEW_MAX_HEIGHT_DP = 280

/** 文件管理页默认落点：沙盒里的工作目录。退出时记住最后浏览的目录，下次从这里继续。 */
internal const val LINUX_FILES_DEFAULT_PATH = "/root/workspace"

/**
 * Linux 沙盒文件管理页：从 Linux 终端右上角的文件夹入口进入。
 *
 * [rootDir] 传整个沙盒 rootfs，可见范围是访客视角的 `/`（不是只限 `/root`），默认落在 [initialPath]，
 * 可一路向上浏览 /etc、/usr、/tmp 等全部目录。路径栏的每一级都能点击跳转；进入软链目录时沿用逻辑路径
 * （如 /bin），由 [LinuxRootfs] 负责把访客路径安全地映射回 rootfs 内的真实文件。
 * 支持导入手机文件、新建文件夹、重命名、分享（文件夹自动压缩为 zip）、删除、刷新与点击预览（文本 / 图片）。
 * 背景铺终端同底色；系统返回键与左上角返回键都直接回到上一页（终端），内部跳转只用路径栏的向上按钮与面包屑。
 */
@Composable
internal fun LinuxFilesScreen(
    rootDir: File,
    initialPath: String = LINUX_FILES_DEFAULT_PATH,
    /** 当前会话的 `/root/workspace` 宿主机目录（项目文件夹，或普通会话共用的 Linux 沙盒工作区）；null 时退回 rootfs 自带目录。 */
    workspaceDir: File? = null,
    /** 关闭页面时把当前所在目录一并带出，宿主据此记住上次位置；系统返回键 / 左上角返回键都直接回到上一页并走这里。 */
    onClose: (lastPath: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val rootfs = remember(rootDir, workspaceDir) {
        LinuxRootfs(
            rootDir,
            mounts = workspaceDir?.let { mapOf(LINUX_FILES_DEFAULT_PATH to it) } ?: emptyMap(),
        )
    }
    val startPath = remember(rootfs, initialPath) { rootfs.nearestExistingDirectory(initialPath) }
    var currentPath by remember(rootfs) { mutableStateOf(startPath) }
    var dirState by remember(rootfs) { mutableStateOf<LinuxDirState>(LinuxDirState.Loading) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var actionTarget by remember { mutableStateOf<LinuxFileEntry?>(null) }
    var renameTarget by remember { mutableStateOf<LinuxFileEntry?>(null) }
    var deleteTarget by remember { mutableStateOf<LinuxFileEntry?>(null) }
    var showCreateFolder by remember { mutableStateOf(false) }
    var previewTarget by remember { mutableStateOf<LinuxFileEntry?>(null) }
    var previewState by remember { mutableStateOf<LinuxFilePreviewState>(LinuxFilePreviewState.Loading) }
    var previewSeq by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    val shareEntry: (LinuxFileEntry) -> Unit = { target ->
        scope.launch {
            val shared = withContext(Dispatchers.IO) {
                runCatching { buildLinuxShareTarget(context, rootfs, target) }.getOrNull()
            }
            if (shared == null) {
                Toast.makeText(context, VaporI18n.localize("分享失败"), Toast.LENGTH_SHORT).show()
            } else {
                startLinuxShare(context, shared.first, shared.second, "分享 ${target.name}")
            }
        }
    }

    val openPreview: (LinuxFileEntry) -> Unit = { entry ->
        val seq = ++previewSeq
        previewTarget = entry
        previewState = LinuxFilePreviewState.Loading
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { loadLinuxFilePreview(rootfs, entry) }
            if (previewSeq == seq) previewState = loaded
        }
    }

    // 从终端进来时终端 WebView 往往还握着焦点、输入法也还留在屏幕上：进页先收掉。
    // 否则键盘会盖住文件列表，第一次按返回还会被输入法吃掉（看起来像退不出去）。
    LaunchedEffect(Unit) {
        focusManager.clearFocus(force = true)
        val rootView = view.rootView
        rootView.findFocus()?.clearFocus()
        keyboard?.hide()
        (rootView.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(rootView.windowToken, 0)
    }

    // 系统返回键与左上角返回键都直接回到上一页（终端），不在文件页内部逐级后退；
    // 上一级目录 / 根路径用路径栏的向上按钮和面包屑跳转。
    BackHandler { onClose(currentPath) }

    LaunchedEffect(rootfs, currentPath, refreshTick) {
        dirState = LinuxDirState.Loading
        dirState = withContext(Dispatchers.IO) { rootfs.readDirectory(currentPath) }
    }

    // 切换目录后回到列表顶部，否则新目录会沿用上一个目录的滚动位置。
    LaunchedEffect(currentPath) { listState.scrollToItem(0) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val destPath = currentPath
            scope.launch {
                val (ok, failed) = withContext(Dispatchers.IO) {
                    var succeeded = 0
                    var failures = 0
                    for (uri in uris) {
                        if (importIntoRootfs(context, rootfs, uri, destPath) != null) succeeded++ else failures++
                    }
                    succeeded to failures
                }
                val message = when {
                    ok == 0 -> "导入失败（$failed 个文件）"
                    failed == 0 -> "已导入 $ok 个文件"
                    else -> "已导入 $ok 个，${failed} 个失败"
                }
                Toast.makeText(context, VaporI18n.localize(message), Toast.LENGTH_SHORT).show()
                refreshTick++
            }
        }
    }

    VaporLazyPage(
        title = "Linux 文件",
        onBack = { onClose(currentPath) },
        modifier = modifier,
        backgroundColor = VaporColors.TerminalBackground,
        actions = {
            VaporIconButton(
                icon = Icons.Outlined.Refresh,
                contentDescription = VaporI18n.localize("刷新"),
                onClick = { refreshTick++ },
                buttonSize = 40.dp,
                iconSize = 19.dp,
            )
            VaporIconButton(
                icon = Icons.Outlined.FileUpload,
                contentDescription = VaporI18n.localize("导入手机文件"),
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                buttonSize = 40.dp,
                iconSize = 19.dp,
            )
            VaporIconButton(
                icon = Icons.Outlined.CreateNewFolder,
                contentDescription = VaporI18n.localize("新建文件夹"),
                onClick = { showCreateFolder = true },
                buttonSize = 40.dp,
                iconSize = 19.dp,
            )
        },
        listState = listState,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "linux-files-path") {
            LinuxFilesPathBar(
                path = currentPath,
                parentPath = rootfs.parentOf(currentPath),
                count = (dirState as? LinuxDirState.Ready)?.entries?.size,
                onNavigate = { currentPath = rootfs.normalize(it) },
            )
        }
        when (val state = dirState) {
            LinuxDirState.Loading -> item(key = "linux-files-loading") {
                LinuxFilesLoadingHint()
            }
            is LinuxDirState.Failed -> item(key = "linux-files-error") {
                LinuxFilesStateHint(
                    icon = Icons.Outlined.ErrorOutline,
                    title = "无法读取这个目录",
                    detail = state.reason,
                    actionLabel = "重试",
                    onAction = { refreshTick++ },
                )
            }
            is LinuxDirState.Ready -> {
                if (state.entries.isEmpty()) {
                    item(key = "linux-files-empty") {
                        LinuxFilesStateHint(
                            icon = Icons.Outlined.Folder,
                            title = "这里还没有文件",
                        )
                    }
                } else {
                    items(state.entries, key = { it.guestPath }) { entry ->
                        LinuxFileRow(
                            entry = entry,
                            onOpenFolder = { currentPath = entry.guestPath },
                            onOpenFile = { openPreview(entry) },
                            onMore = { actionTarget = entry },
                        )
                    }
                }
            }
        }
        item(key = "linux-files-bottom-space") { Spacer(Modifier.height(12.dp)) }
    }

    actionTarget?.let { target ->
        val subtitle = when {
            target.isBrokenSymlink -> "失效的软链接"
            target.isDirectory && target.isSymlink -> "文件夹 · 软链接"
            target.isDirectory -> "文件夹"
            target.isSymlink -> "软链接 · ${formatFileSize(target.sizeBytes)}"
            else -> formatFileSize(target.sizeBytes)
        }
        VaporSheet(onDismissRequest = { actionTarget = null }) {
            VaporSheetHeader(title = target.name, subtitle = subtitle)
            if (!target.isDirectory && !target.isBrokenSymlink) {
                LinuxFileActionRow(icon = Icons.Outlined.Visibility, label = "预览") {
                    actionTarget = null
                    openPreview(target)
                }
            }
            if (!target.isBrokenSymlink) {
                LinuxFileActionRow(
                    icon = Icons.Outlined.Share,
                    label = if (target.isDirectory) "分享（压缩为 zip）" else "分享",
                ) {
                    actionTarget = null
                    shareEntry(target)
                }
            }
            LinuxFileActionRow(icon = Icons.Outlined.Edit, label = "重命名") {
                actionTarget = null
                renameTarget = target
            }
            LinuxFileActionRow(icon = Icons.Outlined.DeleteOutline, label = "删除", danger = true) {
                actionTarget = null
                deleteTarget = target
            }
            Spacer(Modifier.height(10.dp))
        }
    }

    renameTarget?.let { target ->
        VaporInputDialog(
            title = "重命名",
            initialValue = target.name,
            confirmText = "确定",
            dismissText = "取消",
            onDismiss = { renameTarget = null },
            onConfirm = { value ->
                val newName = value.trim()
                renameTarget = null
                if (newName.isNotEmpty() && newName != target.name) {
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { rootfs.rename(target.guestPath, newName) }
                        val message = when (result) {
                            LinuxFileOpResult.Ok -> "已重命名"
                            LinuxFileOpResult.Exists -> "已存在同名文件或文件夹"
                            LinuxFileOpResult.InvalidName -> INVALID_LINUX_NAME_HINT
                            LinuxFileOpResult.Failed -> "重命名失败"
                        }
                        Toast.makeText(context, VaporI18n.localize(message), Toast.LENGTH_SHORT).show()
                        if (result == LinuxFileOpResult.Ok) refreshTick++
                    }
                }
            },
        )
    }

    if (showCreateFolder) {
        VaporInputDialog(
            title = "新建文件夹",
            initialValue = "",
            confirmText = "创建",
            dismissText = "取消",
            placeholder = "文件夹名称",
            onDismiss = { showCreateFolder = false },
            onConfirm = { value ->
                val name = value.trim()
                showCreateFolder = false
                if (name.isNotEmpty()) {
                    val parentPath = currentPath
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { rootfs.createDirectory(parentPath, name) }
                        val message = when (result) {
                            LinuxFileOpResult.Ok -> "已创建文件夹"
                            LinuxFileOpResult.Exists -> "已存在同名文件或文件夹"
                            LinuxFileOpResult.InvalidName -> INVALID_LINUX_NAME_HINT
                            LinuxFileOpResult.Failed -> "创建失败"
                        }
                        Toast.makeText(context, VaporI18n.localize(message), Toast.LENGTH_SHORT).show()
                        if (result == LinuxFileOpResult.Ok) refreshTick++
                    }
                }
            },
        )
    }

    deleteTarget?.let { target ->
        val link = target.isSymlink
        val dir = target.isDirectory
        VaporConfirmDialog(
            title = when {
                link -> "删除软链接"
                dir -> "删除文件夹"
                else -> "删除文件"
            },
            message = when {
                link -> "将删除软链接「${target.name}」，它指向的内容不会受影响。"
                dir -> "将删除文件夹「${target.name}」及其中的全部内容，删除后无法恢复。"
                else -> "将删除「${target.name}」，删除后无法恢复。"
            },
            confirmText = "删除",
            dismissText = "取消",
            danger = true,
            onDismiss = { deleteTarget = null },
            onConfirm = {
                deleteTarget = null
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { rootfs.delete(target.guestPath) }
                    Toast.makeText(context, VaporI18n.localize(if (ok) "已删除" else "删除失败"), Toast.LENGTH_SHORT).show()
                    refreshTick++
                }
            },
        )
    }

    // 文件预览：点文件行或操作里的「预览」打开；文本截断显示前 64 KB，图片按比例降采样展示。
    previewTarget?.let { target ->
        VaporSheet(
            onDismissRequest = {
                previewTarget = null
                previewState = LinuxFilePreviewState.Loading
            },
        ) {
            val subtitle = buildString {
                append(formatFileSize(target.sizeBytes))
                if (target.lastModifiedMs > 0L) append(" · ").append(formatFileTime(target.lastModifiedMs))
            }
            VaporSheetHeader(
                title = target.name,
                subtitle = subtitle,
                action = {
                    VaporIconButton(
                        icon = Icons.Outlined.Share,
                        contentDescription = VaporI18n.localize("分享"),
                        onClick = {
                            previewTarget = null
                            previewState = LinuxFilePreviewState.Loading
                            shareEntry(target)
                        },
                        buttonSize = 40.dp,
                        iconSize = 18.dp,
                    )
                },
            )
            LinuxFilePreviewBody(target = target, state = previewState)
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** 路径栏：向上按钮 + 可点击的面包屑 + 当前目录项数；长路径自动滚到最右端，当前目录始终可见。 */
@Composable
private fun LinuxFilesPathBar(
    path: String,
    parentPath: String?,
    count: Int?,
    onNavigate: (String) -> Unit,
) {
    val crumbs = remember(path) { linuxBreadcrumbs(path) }
    val scroll = rememberScrollState()
    LaunchedEffect(path) {
        withFrameNanos { }
        scroll.animateScrollTo(scroll.maxValue)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.WorkspaceCard)
            .border(1.dp, VaporColors.BorderSubtle, VaporCorners.Soft)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporIconButton(
            icon = Icons.Outlined.ArrowUpward,
            contentDescription = VaporI18n.localize("上一级目录"),
            onClick = { parentPath?.let(onNavigate) },
            enabled = parentPath != null,
            buttonSize = 36.dp,
            iconSize = 18.dp,
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(scroll)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            crumbs.forEachIndexed { index, (label, target) ->
                if (index > 1) {
                    VaporText(
                        text = "/",
                        style = VaporType.Caption.copy(
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = VaporColors.WorkspaceFaint,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                LinuxPathCrumb(
                    label = label,
                    target = target,
                    isCurrent = index == crumbs.lastIndex,
                    onNavigate = onNavigate,
                )
            }
        }
        if (count != null) {
            VaporText(
                text = "$count 项",
                style = VaporType.Caption.copy(fontSize = 11.sp),
                color = VaporColors.WorkspaceFaint,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LinuxPathCrumb(
    label: String,
    target: String,
    isCurrent: Boolean,
    onNavigate: (String) -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val clickModifier = if (isCurrent) Modifier else Modifier.vaporClickable(interaction) { onNavigate(target) }
    VaporText(
        text = label,
        modifier = Modifier
            .clip(VaporCorners.Soft)
            .then(clickModifier)
            .padding(horizontal = 3.dp, vertical = 3.dp),
        style = VaporType.Caption.copy(
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
        ),
        color = if (isCurrent) VaporColors.WorkspaceText else VaporColors.OnSurfaceVariant,
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
private fun LinuxFileRow(
    entry: LinuxFileEntry,
    onOpenFolder: () -> Unit,
    onOpenFile: () -> Unit,
    onMore: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val subtitle = remember(entry) {
        when {
            entry.isBrokenSymlink -> "失效的软链接"
            entry.isDirectory -> if (entry.isSymlink) "文件夹 · 软链接" else "文件夹"
            else -> buildString {
                append(formatFileSize(entry.sizeBytes))
                if (entry.lastModifiedMs > 0L) append(" · ").append(formatFileTime(entry.lastModifiedMs))
                if (entry.isSymlink) append(" · 软链接")
            }
        }
    }
    val icon = when {
        entry.isDirectory -> Icons.Outlined.Folder
        entry.isBrokenSymlink -> Icons.Outlined.LinkOff
        entry.isSymlink -> Icons.Outlined.Link
        else -> linuxFileIcon(entry.name)
    }
    val iconTint = when {
        entry.isDirectory -> VaporColors.Primary
        entry.isBrokenSymlink -> VaporColors.WorkspaceFaint
        else -> VaporColors.OnSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.WorkspaceCard)
            .border(1.dp, VaporColors.BorderSubtle, VaporCorners.Soft)
            .vaporClickable(interaction) {
                when {
                    entry.isDirectory -> onOpenFolder()
                    // 失效软链没有可预览的目标，点一下直接给重命名 / 删除入口。
                    entry.isBrokenSymlink -> onMore()
                    else -> onOpenFile()
                }
            }
            .padding(start = 10.dp, top = 7.dp, bottom = 7.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(VaporCorners.Soft)
                .background(VaporColors.WorkspaceChipAlt),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = iconTint,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            VaporText(
                text = entry.name,
                style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium),
                color = VaporColors.WorkspaceText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            VaporText(
                text = subtitle,
                style = VaporType.Caption.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                color = VaporColors.WorkspaceFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        VaporIconButton(
            icon = Icons.Outlined.MoreVert,
            contentDescription = VaporI18n.localize("更多操作"),
            onClick = onMore,
            buttonSize = 40.dp,
            iconSize = 18.dp,
            tint = VaporColors.OnSurfaceVariant,
        )
    }
}

@Composable
private fun LinuxFilesLoadingHint() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 56.dp, bottom = 36.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            color = VaporColors.WorkspaceFaint,
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.width(10.dp))
        VaporText(
            text = "正在读取…",
            style = VaporType.Caption.copy(fontSize = 12.5.sp),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun LinuxFilesStateHint(
    icon: ImageVector,
    title: String,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 56.dp, bottom = 36.dp, start = 24.dp, end = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(VaporCorners.Soft)
                .background(VaporColors.WorkspaceChipAlt),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = VaporColors.OnSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        VaporText(
            text = title,
            style = VaporType.BodySmall.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
            color = VaporColors.WorkspaceText,
            maxLines = 1,
        )
        if (!detail.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            VaporText(
                text = detail,
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 2,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(12.dp))
            val interaction = rememberVaporInteractionSource()
            Box(
                modifier = Modifier
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.WorkspaceChipAlt)
                    .vaporPressOverlay(interaction)
                    .vaporClickable(interaction, onClick = onAction)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                VaporText(
                    text = actionLabel,
                    style = VaporType.Caption.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                    color = VaporColors.WorkspaceText,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun LinuxFileActionRow(
    icon: ImageVector,
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val tint = if (danger) VaporColors.Error else VaporColors.WorkspaceText
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(19.dp),
            tint = tint,
        )
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 14.sp),
            color = tint,
            maxLines = 1,
        )
    }
}

// ───────────────────────────── 文件预览 ─────────────────────────────

private sealed interface LinuxFilePreviewState {
    data object Loading : LinuxFilePreviewState
    data class Text(val text: String, val truncated: Boolean) : LinuxFilePreviewState
    data class Image(val bitmap: Bitmap) : LinuxFilePreviewState
    data class Message(val title: String, val detail: String? = null, val error: Boolean = false) : LinuxFilePreviewState
}

@Composable
private fun LinuxFilePreviewBody(target: LinuxFileEntry, state: LinuxFilePreviewState) {
    when (state) {
        LinuxFilePreviewState.Loading -> Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = VaporColors.WorkspaceFaint,
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(10.dp))
            VaporText(
                text = "正在读取…",
                style = VaporType.Caption.copy(fontSize = 12.5.sp),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
        is LinuxFilePreviewState.Text -> Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 80.dp, max = TEXT_PREVIEW_MAX_HEIGHT_DP.dp)
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.WorkspaceLogBackground)
                    .border(1.dp, VaporColors.BorderSubtle, VaporCorners.Soft)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                if (state.text.isEmpty()) {
                    VaporText(
                        text = "文件为空",
                        style = VaporType.Caption.copy(fontSize = 12.5.sp),
                        color = VaporColors.WorkspaceFaint,
                        maxLines = 1,
                    )
                } else {
                    // 自动折行 + 仅纵向滚动：超长单行（压缩后的 JSON / 日志）也不会撑出超宽文本布局。
                    VaporText(
                        text = state.text,
                        style = VaporType.MonoSmall.copy(fontSize = 11.5.sp, lineHeight = 16.5.sp),
                        color = VaporColors.WorkspaceText,
                    )
                }
            }
            if (state.truncated) {
                Spacer(Modifier.height(8.dp))
                VaporText(
                    text = "文件较大，仅显示前 ${formatFileSize(LINUX_PREVIEW_MAX_BYTES.toLong())}，完整内容可分享到其他应用查看",
                    style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
        is LinuxFilePreviewState.Image -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(VaporCorners.Soft)
                .background(VaporColors.WorkspaceLogBackground)
                .border(1.dp, VaporColors.BorderSubtle, VaporCorners.Soft),
            contentAlignment = Alignment.Center,
        ) {
            val imageBitmap = remember(state.bitmap) { state.bitmap.asImageBitmap() }
            // 全限定调用：本文件同时用到 Icons.Outlined.Image 图标，避免与 foundation.Image 同名冲突。
            androidx.compose.foundation.Image(
                bitmap = imageBitmap,
                contentDescription = target.name,
                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).padding(4.dp),
                contentScale = ContentScale.Fit,
            )
        }
        is LinuxFilePreviewState.Message -> Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.size(46.dp).clip(VaporCorners.Soft).background(VaporColors.WorkspaceChipAlt),
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = if (state.error) Icons.Outlined.ErrorOutline else Icons.Outlined.InsertDriveFile,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = VaporColors.OnSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            VaporText(
                text = state.title,
                style = VaporType.BodySmall.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                color = VaporColors.WorkspaceText,
                maxLines = 2,
                textAlign = TextAlign.Center,
            )
            if (!state.detail.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                VaporText(
                    text = state.detail,
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 3,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** 在 IO 线程把文件内容读成可渲染的预览状态：图片走 BitmapFactory 降采样，其余按 UTF-8 文本尝试。 */
private fun loadLinuxFilePreview(rootfs: LinuxRootfs, entry: LinuxFileEntry): LinuxFilePreviewState {
    val file = rootfs.resolve(entry.guestPath)
        ?: return LinuxFilePreviewState.Message(title = "无法预览", detail = "文件不存在或无法访问", error = true)
    if (!file.isFile) {
        return LinuxFilePreviewState.Message(title = "无法预览", detail = "这不是文件", error = true)
    }
    if (isLinuxImageFile(entry.name)) {
        if (runCatching { file.length() }.getOrDefault(0L) > IMAGE_PREVIEW_MAX_BYTES) {
            return LinuxFilePreviewState.Message(title = "无法预览", detail = "图片过大，无法预览", error = true)
        }
        val bitmap = decodeLinuxImagePreview(file)
            ?: return LinuxFilePreviewState.Message(title = "无法预览", detail = "无法解析图片", error = true)
        return LinuxFilePreviewState.Image(bitmap)
    }
    return when (val preview = rootfs.readTextPreview(entry.guestPath, LINUX_PREVIEW_MAX_BYTES)) {
        is LinuxTextPreview.Text -> LinuxFilePreviewState.Text(preview.text, preview.truncated)
        LinuxTextPreview.Binary -> LinuxFilePreviewState.Message(
            title = "暂不支持预览这种文件",
            detail = "可以分享到其他应用打开",
        )
        is LinuxTextPreview.Failed -> LinuxFilePreviewState.Message(
            title = "无法预览",
            detail = preview.reason,
            error = true,
        )
    }
}

private fun isLinuxImageFile(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT) in
        setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

/** 按屏幕展示上限做 2 的幂次降采样，避免大图直接整张解码把内存撑爆；只读文件头拿尺寸。 */
private fun decodeLinuxImagePreview(file: File): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { BitmapFactory.decodeFile(file.path, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > IMAGE_PREVIEW_MAX_DIMEN) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return runCatching { BitmapFactory.decodeFile(file.path, options) }.getOrNull()
}

// ───────────────────────────── 路径与格式 ─────────────────────────────

/** 把 `/root/workspace` 拆成 根（`/`）→ `root` → `workspace`；路径本身始终是规范化过的。 */
private fun linuxBreadcrumbs(path: String): List<Pair<String, String>> {
    val crumbs = mutableListOf("/" to "/")
    if (path == "/") return crumbs
    val prefix = StringBuilder()
    for (segment in path.split('/')) {
        if (segment.isEmpty()) continue
        prefix.append('/').append(segment)
        crumbs += segment to prefix.toString()
    }
    return crumbs
}

private fun linuxFileIcon(name: String): ImageVector {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return when (ext) {
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "heic" -> Icons.Outlined.Image
        "sh", "bash", "zsh" -> Icons.Outlined.Terminal
        "txt", "md", "markdown", "log", "csv", "tsv" -> Icons.Outlined.Description
        "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp", "rs", "go",
        "json", "xml", "yaml", "yml", "toml", "ini", "properties", "gradle", "html", "css", "scss", "sql",
        -> Icons.Outlined.Code
        "zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "deb", "apk", "jar" -> Icons.Outlined.Archive
        else -> Icons.Outlined.InsertDriveFile
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}

private fun formatFileTime(timeMs: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timeMs))

// ───────────────────────────── 文件操作 ─────────────────────────────

/** 把选中的手机文件导入到 [destGuestPath]；先写临时文件再改名，失败不会留下半截文件。 */
private fun importIntoRootfs(context: Context, rootfs: LinuxRootfs, uri: Uri, destGuestPath: String): File? {
    val resolver = context.contentResolver
    val displayName = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    }.getOrNull()
    val target = rootfs.allocateFile(destGuestPath, displayName ?: "imported_${System.currentTimeMillis()}") ?: return null
    val temp = File(target.parentFile, ".${target.name}.vapor-importing")
    return runCatching {
        val input = resolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选文件")
        input.use { source ->
            temp.outputStream().use { sink -> source.copyTo(sink) }
        }
        if (!temp.renameTo(target)) throw IllegalStateException("无法写入目标目录")
        target
    }.getOrElse {
        temp.delete()
        null
    }
}

/**
 * 为分享准备一个可交给 FileProvider 的目标：文件直接返回自身；文件夹先压缩到 cache/exports/linux-share。
 * 返回 (content uri, mime type)。
 */
private fun buildLinuxShareTarget(context: Context, rootfs: LinuxRootfs, entry: LinuxFileEntry): Pair<Uri, String>? {
    val target = rootfs.resolve(entry.guestPath) ?: return null
    val authority = "${context.packageName}.fileprovider"
    if (target.isDirectory) {
        val shareDir = File(context.cacheDir, "exports/linux-share").apply { mkdirs() }
        // 只保留最近若干份压缩包，避免反复分享把缓存目录堆满。
        shareDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(SHARE_KEEP_COUNT)?.forEach {
            runCatching { it.delete() }
        }
        val zipName = sanitizeLinuxFileName(entry.name).let { if (it.endsWith(".zip")) it else "$it.zip" }
        val zipFile = uniqueLinuxChild(shareDir, zipName)
        return runCatching {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                addZipDirectory(zos, target, entry.name)
            }
            FileProvider.getUriForFile(context.applicationContext, authority, zipFile) to "application/zip"
        }.getOrElse {
            runCatching { zipFile.delete() }
            null
        }
    }
    if (!target.isFile) return null
    val uri = FileProvider.getUriForFile(context.applicationContext, authority, target)
    val ext = target.extension.lowercase(Locale.ROOT)
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    return uri to mime
}

private fun addZipDirectory(zos: ZipOutputStream, dir: File, prefix: String) {
    val children = dir.listFiles()?.sortedBy { it.name } ?: return
    for (child in children) {
        // 跳过软链：既避免链接成环，也避免把 rootfs 之外的目标打进压缩包。
        if (isSymlink(child)) continue
        val entryName = "$prefix/${child.name}"
        if (child.isDirectory) {
            zos.putNextEntry(ZipEntry("$entryName/"))
            zos.closeEntry()
            addZipDirectory(zos, child, entryName)
        } else if (child.isFile) {
            runCatching {
                zos.putNextEntry(ZipEntry(entryName))
                child.inputStream().use { input -> input.copyTo(zos) }
                zos.closeEntry()
            }.onFailure {
                runCatching { zos.closeEntry() }
            }
        }
    }
}

private fun startLinuxShare(context: Context, uri: Uri, mimeType: String, chooserTitle: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(chooser) }.onFailure {
        Toast.makeText(context, VaporI18n.localize("没有可用于分享的应用"), Toast.LENGTH_SHORT).show()
    }
}