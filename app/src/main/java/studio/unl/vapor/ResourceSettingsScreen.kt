// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import studio.unl.vapor.resources.ResourceCatalog
import studio.unl.vapor.resources.ResourceGroup
import studio.unl.vapor.resources.ResourceRow
import studio.unl.vapor.resources.ResourceSpec
import studio.unl.vapor.resources.ResourceStatus
import studio.unl.vapor.resources.ResourceSummaryCard
import studio.unl.vapor.resources.dirSize
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.voice.VoiceController
import studio.unl.vapor.voice.VoiceModels

/**
 * 设置 → 资源管理：统一管理本机所有「按需下载」的模型资源——
 * 文字识别（PP-OCRv5，图片 / 截图脱敏用）与离线语音（流式 / 整句识别、Kokoro / VITS / ZONOS3 合成、唤醒词），
 * 以后新增模型只需在 [ResourceCatalog] 注册即可自动出现在这里。
 * 每个资源展示说明、用途、体积、下载进度/失败原因与下载/取消/重试/删除操作，顶部汇总已下载数量与总占用。
 */
@Composable
fun ResourceSettingsScreen(
    voice: VoiceController,
    onBack: () -> Unit,
) {
    val resources = voice.resources
    val statuses by resources.status.collectAsState()
    val all = ResourceCatalog.ALL
    val readySpecs = all.filter { statuses[it.id] == ResourceStatus.Ready }
    val usedBytes = readySpecs.sumOf { dirSize(resources.dirOf(it)) }

    // 语音模型交给 VoiceController（下载/删除时同步释放已加载的识别或合成引擎）；
    // 其余资源（当前是 OCR 文字识别）直接用统一的 ResourceManager 下载 / 删除。
    val download: (ResourceSpec) -> Unit = { spec ->
        val model = VoiceModels.byId(spec.id)
        if (model != null) voice.downloadModel(model) else resources.download(spec)
    }
    val remove: (ResourceSpec) -> Unit = { spec ->
        val model = VoiceModels.byId(spec.id)
        if (model != null) voice.deleteModel(model) else resources.delete(spec)
    }

    VaporLazyPage(
        title = "资源管理",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "summary") {
            ResourceSummaryCard(
                readyCount = readySpecs.size,
                totalCount = all.size,
                usedBytes = usedBytes,
            )
        }

        ResourceGroup.entries.forEach { group ->
            val specs = all.filter { it.group == group }
            if (specs.isEmpty()) return@forEach
            item(key = "group-${group.name}") {
                VaporGroupTitle(title = groupTitle(group), ghost = groupIcon(group))
            }
            specs.forEach { spec ->
                item(key = "res-${spec.id}") {
                    ResourceRow(
                        spec = spec,
                        status = statuses[spec.id] ?: resources.statusOf(spec),
                        onDownload = { download(spec) },
                        onDelete = { remove(spec) },
                    )
                }
            }
        }
    }
}

private fun groupTitle(group: ResourceGroup): String = when (group) {
    ResourceGroup.OCR -> "文字识别 · 图片脱敏"
    ResourceGroup.VOICE -> "离线语音 · 识别与合成"
}

private fun groupIcon(group: ResourceGroup): ImageVector = when (group) {
    ResourceGroup.OCR -> VaporGhostIcons.Screen
    ResourceGroup.VOICE -> VaporGhostIcons.Mic
}