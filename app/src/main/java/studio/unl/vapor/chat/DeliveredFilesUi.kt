// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType

/**
 * 助手消息里的「产出交付」区（deliver_files 的结果）：
 * - 图片：按交付顺序铺满正文宽度预览，点击进入已有大图查看（可保存到相册）；
 * - 文件：文件卡片（图标 + 文件名 + 「扩展名 · 大小」），点开底部弹层选「用其他应用打开 / 分享」。
 * 显示顺序与模型交付顺序一致。
 */
@Composable
internal fun DeliveredFilesSection(
    files: List<DeliveredFile>,
    onPreviewImage: (String) -> Unit,
    onOpenFile: (DeliveredFile) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        files.forEach { file ->
            if (file.isImage) {
                VaporPhoto(
                    ref = file.localPath,
                    contentDescription = file.name,
                    modifier = Modifier.fillMaxWidth(),
                    corner = 14.dp,
                    fitWidth = true,
                    maxHeight = 420.dp,
                    onClick = { onPreviewImage(file.localPath) },
                )
            } else {
                DeliveredFileCard(file = file, onClick = { onOpenFile(file) })
            }
        }
    }
}

@Composable
private fun DeliveredFileCard(
    file: DeliveredFile,
    onClick: () -> Unit,
) {
    val shape = VaporCorners.Soft
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(VaporColors.ComposerSurface)
            .border(1.dp, VaporColors.ComposerBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(VaporColors.SurfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = ChatGlyphs.File,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = VaporColors.Primary,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            VaporText(
                text = file.name,
                style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
                color = VaporColors.OnSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            VaporText(
                text = file.subtitle,
                modifier = Modifier.padding(top = 2.dp),
                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
                localize = false,
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = VaporColors.TextTertiary,
        )
    }
}

/** 点开文件卡片后的操作弹层：用其他应用打开 / 分享（都走 FileProvider 授权给目标应用）。 */
@Composable
internal fun DeliveredFileSheet(
    file: DeliveredFile,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(title = file.name, subtitle = file.subtitle)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporButton(
                text = "用其他应用打开",
                onClick = {
                    openDeliveredFile(context, file)
                    onDismiss()
                },
                style = VaporButtonStyle.Primary,
            )
            VaporButton(
                text = "分享",
                onClick = {
                    shareDeliveredFile(context, file)
                    onDismiss()
                },
                style = VaporButtonStyle.Ghost,
            )
        }
    }
}

/** 用系统里能处理该类型的应用打开交付文件；文件已失效或被清理时提示，不抛异常。 */
internal fun openDeliveredFile(context: Context, file: DeliveredFile): Boolean {
    val target = File(file.localPath)
    if (!target.isFile) {
        Toast.makeText(context, VaporI18n.localize("文件已失效或被清理"), Toast.LENGTH_SHORT).show()
        return false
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
        Toast.makeText(context, VaporI18n.localize("没有找到可以打开这个文件的应用"), Toast.LENGTH_SHORT).show()
    }
    return opened
}

/** 把交付文件通过系统分享面板发出去（ACTION_SEND + FileProvider 只读授权）。 */
internal fun shareDeliveredFile(context: Context, file: DeliveredFile): Boolean {
    val target = File(file.localPath)
    if (!target.isFile) {
        Toast.makeText(context, VaporI18n.localize("文件已失效或被清理"), Toast.LENGTH_SHORT).show()
        return false
    }
    val shared = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = file.mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, null))
    }.isSuccess
    if (!shared) {
        Toast.makeText(context, VaporI18n.localize("没有找到可以分享文件的应用"), Toast.LENGTH_SHORT).show()
    }
    return shared
}