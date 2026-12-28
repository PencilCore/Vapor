// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.resources

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.voice.formatBytes
import studio.unl.vapor.ui.theme.VaporCorners

/**
 * 通用模型资源行：标题、说明、用途、下载状态（体积 / 进度 / 失败原因）与操作按钮。
 * 语音模型弹层与 设置 →「资源管理」共用同一套展示。
 */
@Composable
fun ResourceRow(
    spec: ResourceSpec,
    status: ResourceStatus,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(if (highlighted) VaporColors.Warning.copy(alpha = 0.06f) else VaporColors.Surface1)
            .border(
                1.dp,
                if (highlighted) VaporColors.Warning.copy(alpha = 0.55f) else VaporColors.ComposerBorder,
                VaporCorners.Soft,
            )
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = spec.title,
                    style = VaporType.ItemHeadline,
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                val statusText: String
                val statusColor: Color
                when (status) {
                    ResourceStatus.NotDownloaded -> {
                        statusText = "${spec.sizeLabel} · 未下载"
                        statusColor = VaporColors.TextTertiary
                    }
                    is ResourceStatus.Downloading -> {
                        statusText = "下载中 ${(status.progress * 100).toInt()}% · ${formatBytes(status.downloadedBytes)} / ${formatBytes(status.totalBytes)}"
                        statusColor = VaporColors.Primary
                    }
                    ResourceStatus.Installing -> {
                        statusText = "下载完成，正在校验并安装…"
                        statusColor = VaporColors.Primary
                    }
                    ResourceStatus.Ready -> {
                        statusText = "已下载 · ${spec.sizeLabel}"
                        statusColor = VaporColors.Primary
                    }
                    is ResourceStatus.Failed -> {
                        statusText = "下载失败：${status.message}"
                        statusColor = VaporColors.Error
                    }
                }
                VaporText(
                    text = statusText,
                    style = VaporType.Caption,
                    color = statusColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.size(8.dp))
            when (status) {
                ResourceStatus.NotDownloaded -> VaporTextButton(text = "下载", onClick = onDownload)
                is ResourceStatus.Downloading -> VaporTextButton(text = "取消", onClick = onDelete)
                ResourceStatus.Installing -> VaporText(
                    text = "安装中",
                    modifier = Modifier.padding(horizontal = 12.dp),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
                ResourceStatus.Ready -> VaporTextButton(text = "删除", onClick = onDelete, isDanger = true)
                is ResourceStatus.Failed -> Column(horizontalAlignment = Alignment.End) {
                    VaporTextButton(text = "重试", onClick = onDownload)
                    VaporTextButton(text = "删除", onClick = onDelete, isDanger = true)
                }
            }
        }
        if (status is ResourceStatus.Downloading) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(VaporColors.SurfaceContainerHighest),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(status.progress.coerceIn(0f, 1f))
                        .height(3.dp)
                        .background(VaporColors.Primary),
                )
            }
        }
    }
}

/** 资源管理页顶部的总览卡片：已下载数量 / 总占用 / 总数。 */
@Composable
fun ResourceSummaryCard(
    readyCount: Int,
    totalCount: Int,
    usedBytes: Long,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        VaporText(
            text = if (readyCount > 0) "已下载 $readyCount / $totalCount 项 · 占用 ${formatBytes(usedBytes)}" else "尚未下载任何模型资源",
            style = VaporType.BodySmall,
            color = VaporColors.OnSurface,
        )
    }
}