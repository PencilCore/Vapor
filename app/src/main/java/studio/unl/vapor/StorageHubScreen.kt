// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import studio.unl.vapor.knowledge.KnowledgeRepository
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporPageHost
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.voice.VoiceController

/** 存储管理里的二级页面；枚举顺序决定进场方向（序号增大从右侧滑入，返回反向）。 */
private enum class StorageHubPage { Root, Resources, Backup, ClearData }

/**
 * 设置 → 存储与关于 → 存储管理：把偏「维护类」的本地数据入口聚合到一页
 * （资源管理 / 备份与恢复 / 清空数据），设置首页从 3 条压成 1 条。
 * 三个子页各自的标题栏返回键 / 系统返回都回到本页，本页再返回设置首页。
 */
@Composable
internal fun StorageHubScreen(
    voice: VoiceController,
    viewModel: ChatViewModel,
    knowledgeRepository: KnowledgeRepository,
    onBack: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(StorageHubPage.Root) }
    val backToRoot = { page = StorageHubPage.Root }
    BackHandler {
        if (page == StorageHubPage.Root) onBack() else page = StorageHubPage.Root
    }
    VaporPageHost(
        targetState = page,
        label = "storageHubPage",
        forward = { initial, target -> target.ordinal >= initial.ordinal },
    ) { current ->
        when (current) {
            StorageHubPage.Root -> StorageHubRootPage(
                onBack = onBack,
                open = { page = it },
            )
            StorageHubPage.Resources -> ResourceSettingsScreen(voice = voice, onBack = backToRoot)
            StorageHubPage.Backup -> BackupRestoreScreen(onBack = backToRoot)
            StorageHubPage.ClearData -> ClearDataScreen(
                viewModel = viewModel,
                knowledgeRepository = knowledgeRepository,
                onBack = backToRoot,
            )
        }
    }
}

@Composable
private fun StorageHubRootPage(
    onBack: () -> Unit,
    open: (StorageHubPage) -> Unit,
) {
    VaporLazyPage(
        title = "存储管理",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-storage") {
            VaporGroupTitle(title = "存储", ghost = VaporGhostIcons.FolderOpen)
        }
        item(key = "row-resources") {
            SettingsCard {
                SettingsLinkRow(
                    title = "资源管理",
                    leadingIcon = Icons.Outlined.FolderOpen,
                    onClick = { open(StorageHubPage.Resources) },
                )
            }
        }
        item(key = "row-backup") {
            SettingsCard {
                SettingsLinkRow(
                    title = "备份与恢复",
                    leadingIcon = Icons.Outlined.Refresh,
                    onClick = { open(StorageHubPage.Backup) },
                )
            }
        }
        item(key = "row-clear-data") {
            SettingsCard {
                SettingsLinkRow(
                    title = "清空数据",
                    subtitle = "聊天数据、用量统计、记忆、知识库等",
                    leadingIcon = Icons.Outlined.Delete,
                    onClick = { open(StorageHubPage.ClearData) },
                )
            }
        }
    }
}