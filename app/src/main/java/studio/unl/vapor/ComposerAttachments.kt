// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.chat.ChatAttachment
import studio.unl.vapor.chat.ChatGlyphs
import studio.unl.vapor.chat.VaporPhoto
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporPressScale
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType

/**
 * 输入框底栏的附件入口：与模型胶囊 / 知识库按钮同款的 36dp 圆角小方块，内为回形针图标；
 * 展开时底色 / 描边 / 图标颜色走标准缓动。
 */
@Composable
fun ComposerAttachButton(
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = rememberVaporInteractionSource()
    val background by animateColorAsState(
        targetValue = if (expanded) VaporColors.PrimaryTint else VaporColors.StateOverlayHover,
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.Standard),
        label = "composerAttachBackground",
    )
    val borderColor by animateColorAsState(
        targetValue = if (expanded) VaporColors.Primary.copy(alpha = 0.55f) else VaporColors.BorderSubtle,
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.Standard),
        label = "composerAttachBorder",
    )
    val iconColor by animateColorAsState(
        targetValue = if (expanded) VaporColors.Primary else VaporColors.OnSurfaceVariant,
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.Standard),
        label = "composerAttachIcon",
    )
    Box(
        modifier = modifier
            .size(36.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .vaporPressScale(interactionSource, enabled)
            .clip(VaporCorners.Soft)
            .background(background)
            .border(1.dp, borderColor, VaporCorners.Soft)
            .vaporClickable(interactionSource, enabled, onClick)
            .semantics { contentDescription = VaporI18n.localize("添加图片或文件") },
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = ChatGlyphs.Attach,
            contentDescription = null,
            modifier = Modifier.size(19.dp),
            tint = iconColor,
        )
    }
}

/** 输入框上方的附件来源选择：拍照、相册图片或系统文档选择器。 */
@Composable
fun ComposerAttachPopup(
    anchorLeftPx: Int,
    anchorTopPx: Int,
    anchorWidthPx: Int,
    onPickImages: () -> Unit,
    onPickFiles: () -> Unit,
    onTakePhoto: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    var entered by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    LaunchedEffect(closing) {
        if (closing) {
            delay(150)
            onDismissRequest()
        }
    }
    val shown = entered && !closing
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(if (shown) 150 else 110),
        label = "attachPopupAlpha",
    )
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (shown) 240 else 150,
            easing = if (shown) VaporMotion.EmphDecelerate else VaporMotion.EmphAccelerate,
        ),
        label = "attachPopupProgress",
    )
    val density = LocalDensity.current
    // 与模型弹层同一套规则：按输入框卡片实测宽度 / 左右沿对齐，底部紧贴卡片顶边
    // （宽度按 px 定宽，见 composerPopupWidthPx 的说明）。
    val positionProvider = remember(anchorLeftPx, anchorTopPx, anchorWidthPx, density) {
        InputPopupPositionProvider(
            anchorLeftPx = anchorLeftPx,
            anchorWidthPx = anchorWidthPx,
            inputContainerTopPx = anchorTopPx,
            popupMarginPx = with(density) { ComposerPopupVerticalGap.roundToPx() },
        )
    }
    val requestClose = { if (!closing) closing = true }

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = { requestClose() },
        properties = PopupProperties(focusable = true),
    ) {
        Column(
            modifier = Modifier
                .composerPopupWidthPx(anchorWidthPx)
                .graphicsLayer {
                    this.alpha = alpha
                    val s = 0.97f + 0.03f * progress
                    scaleX = s
                    scaleY = s
                    translationY = (1f - progress) * 8.dp.toPx()
                    transformOrigin = TransformOrigin(0f, 1f)
                }
                .clip(VaporCorners.Soft)
                .background(VaporColors.PopoverSurface)
                .border(1.dp, VaporColors.BorderSubtle, VaporCorners.Soft)
                .padding(vertical = 6.dp),
        ) {
            AttachOptionRow(
                icon = ChatGlyphs.Image,
                title = "图片",
                onClick = {
                    requestClose()
                    onPickImages()
                },
            )
            AttachOptionRow(
                icon = Icons.Outlined.PhotoCamera,
                title = "拍照",
                onClick = {
                    requestClose()
                    onTakePhoto()
                },
            )
            AttachOptionRow(
                icon = ChatGlyphs.File,
                title = "文件",
                onClick = {
                    requestClose()
                    onPickFiles()
                },
            )
        }
    }
}

@Composable
private fun AttachOptionRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = VaporColors.OnSurface,
        )
        VaporText(
            text = title,
            modifier = Modifier.weight(1f),
            style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

/**
 * 输入框里的待发送附件条：图片显示 54dp 缩略图，文件显示图标 + 文件名 + 字数的小卡，
 * 右上角 × 移除；正在解析附件时在最右侧显示进度与提示文案。
 */
@Composable
fun PendingAttachmentStrip(
    attachments: List<ChatAttachment>,
    busyText: String?,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (attachments.isEmpty() && busyText == null) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        attachments.forEach { attachment ->
            PendingAttachmentChip(attachment = attachment, onRemove = { onRemove(attachment.id) })
        }
        if (busyText != null) {
            Row(
                modifier = Modifier.padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 1.8.dp,
                    color = VaporColors.OnSurfaceVariant,
                )
                VaporText(
                    text = busyText,
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PendingAttachmentChip(attachment: ChatAttachment, onRemove: () -> Unit) {
    val chipShape = VaporCorners.Soft
    Box(modifier = Modifier.height(54.dp)) {
        if (attachment.isImage) {
            VaporPhoto(
                ref = attachment.localPath,
                contentDescription = attachment.name,
                modifier = Modifier.size(54.dp),
                corner = 10.dp,
                fitWidth = false,
                contentScale = ContentScale.Crop,
            )
        } else {
            Row(
                modifier = Modifier
                    .height(54.dp)
                    .widthIn(max = 200.dp)
                    .clip(chipShape)
                    .background(VaporColors.SurfaceContainerHigh)
                    .border(1.dp, VaporColors.Hairline, chipShape)
                    .padding(start = 10.dp, end = 26.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporIcon(
                    imageVector = ChatGlyphs.File,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = VaporColors.OnSurfaceVariant,
                )
                Column(modifier = Modifier.widthIn(max = 148.dp)) {
                    VaporText(
                        text = attachment.name,
                        style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 18.sp),
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    VaporText(
                        text = "文件 · ${attachment.summary}",
                        style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
        val interaction = rememberVaporInteractionSource()
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(20.dp)
                .background(VaporColors.SurfaceContainerHighest, VaporCorners.Soft)
                .border(1.dp, VaporColors.Hairline, VaporCorners.Soft)
                .vaporPressOverlay(interaction)
                .vaporClickable(interaction, onClick = onRemove)
                .semantics { contentDescription = VaporI18n.localize("移除附件") },
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = ChatGlyphs.Close,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = VaporColors.OnSurfaceVariant,
            )
        }
    }
}