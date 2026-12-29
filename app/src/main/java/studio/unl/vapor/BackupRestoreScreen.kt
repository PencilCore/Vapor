// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/**
 * 设置 → 存储与关于 → 备份与恢复：
 * - 导出全量备份（数据库 / 设置 / 人格 / 知识库 / 记忆 / 附件 / 技能 / 学习记录）到 下载/Vapor/[*].zip；
 * - 选择备份 zip 恢复：先暂存 + 校验，确认后覆盖数据并自动重启应用。
 * 隐私保险箱（API Key 等）不进入备份，恢复时也保留本机现有文件。
 */
@Composable
fun BackupRestoreScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var lastAppliedAt by remember { mutableStateOf(VaporBackup.lastRestoreAppliedAt(context)) }
    var confirmStage by remember { mutableStateOf<BackupStageResult.Ready?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            status = null
            error = null
            when (val result = VaporBackup.stageRestore(context, uri)) {
                is BackupStageResult.Ready -> confirmStage = result
                is BackupStageResult.Failed -> error = result.message
            }
            busy = false
        }
    }

    fun exportBackup() {
        if (busy) return
        scope.launch {
            busy = true
            status = null
            error = null
            VaporBackup.exportBackup(context)
                .onSuccess { result ->
                    val skippedNote = if (result.skipped.isEmpty()) "" else {
                        val shown = result.skipped.take(3).joinToString("、")
                        val more = if (result.skipped.size > 3) " 等" else ""
                        "\n已跳过 ${result.skipped.size} 个无法读取的文件：$shown$more"
                    }
                    status = "已导出 ${result.fileName}（${formatBackupBytes(result.bytes)}）\n保存位置：${result.locationLabel}$skippedNote"
                }
                .onFailure { failure ->
                    error = "导出失败：${failure.message ?: "未知错误"}"
                }
            busy = false
        }
    }

    VaporLazyPage(
        title = "备份与恢复",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-backup-export") {
            VaporGroupTitle(title = "全量备份", ghost = VaporGhostIcons.Info)
        }
        item(key = "row-backup-export") {
            SettingsCard {
                SettingsLinkRow(
                    title = "导出备份",
                    leadingIcon = Icons.Outlined.FolderOpen,
                    enabled = !busy,
                    onClick = { exportBackup() },
                )
            }
        }
        if (busy) {
            item(key = "backup-busy") {
                VaporText(
                    text = "正在处理，请稍候…",
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
        status?.let { message ->
            item(key = "backup-status") {
                VaporText(
                    text = message,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
                    style = VaporType.Caption,
                    color = VaporColors.Primary,
                )
            }
        }
        error?.let { message ->
            item(key = "backup-error") {
                VaporText(
                    text = message,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
                    style = VaporType.Caption,
                    color = VaporColors.Error,
                )
            }
        }

        item(key = "group-backup-restore") {
            VaporGroupTitle(title = "从备份恢复", ghost = VaporGhostIcons.Info)
        }
        item(key = "row-backup-restore") {
            SettingsCard {
                SettingsLinkRow(
                    title = "选择备份文件恢复",
                    leadingIcon = Icons.Outlined.Refresh,
                    enabled = !busy,
                    onClick = {
                        picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    },
                )
            }
        }
        lastAppliedAt?.let { timestamp ->
            item(key = "backup-last-applied") {
                VaporText(
                    text = "上次从备份恢复：" + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp)),
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                )
            }
        }
    }

    confirmStage?.let { stage ->
        val created = if (stage.manifest.createdAt > 0L) {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(stage.manifest.createdAt))
        } else {
            "未知时间"
        }
        VaporConfirmDialog(
            title = "从备份恢复？",
            message = "备份时间：$created，版本：${stage.manifest.appVersion.ifBlank { "未知" }}，" +
                "数据库 v${stage.manifest.dbVersion}，共 ${stage.fileCount} 个文件。\n" +
                "恢复会用这份备份覆盖当前的数据库、设置与附件，当前数据将被替换且不可撤销；完成后应用会自动重启。",
            confirmText = "恢复并重启",
            danger = true,
            onConfirm = {
                confirmStage = null
                if (VaporBackup.commitStagedRestore(context)) {
                    VaporBackup.restartApp(context)
                } else {
                    VaporBackup.discardStagedRestore(context)
                    error = "恢复准备失败，请重新选择备份文件"
                }
            },
            onDismiss = {
                confirmStage = null
                VaporBackup.discardStagedRestore(context)
            },
        )
    }
}

private fun formatBackupBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}