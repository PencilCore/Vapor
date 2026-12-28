// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import studio.unl.vapor.annotationInkRegion
import studio.unl.vapor.tint
import studio.unl.vapor.rememberAnnotationHalo
import studio.unl.vapor.rememberAnnotationInkState
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporPressScale
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.work.FoldChevron
import studio.unl.vapor.work.FoldExit
import studio.unl.vapor.work.LocalChatFoldSync
import studio.unl.vapor.work.RailRowHeight
import studio.unl.vapor.work.ShimmerCaption
import studio.unl.vapor.work.StepPhase
import studio.unl.vapor.work.TimelineNode
import studio.unl.vapor.work.UnfoldEnter
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporSize

/**
 * 消息流里的系统通知行：模型重试 / 运行失败 / 中断 / 停止 / 空结果。
 * - 失败与中断：收起时显示两行错误预览，点整行像工具详情一样向下展开完整错误码与原文，
 *   右侧小箭头随展开旋转；长按整行弹出复制菜单。
 * - Bottom-left actions: Continue and Retry use VaporUI buttons (primary fill / outline secondary), plus compact copy icon.
 * - 停止 / 长度截断 / 空结果：同样给「重试」与复制；只要还有半截输出可接，也给「继续」。
 * - 重试中：标题带扫光。
 */
@Composable
internal fun ChatNoticeRow(
    notice: ChatNotice,
    idle: Boolean,
    isLatestTurn: Boolean,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val syncFold = LocalChatFoldSync.current
    val copied = rememberCopiedFlag()
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    var expanded by remember(notice.kind, notice.detail, notice.failureCode) { mutableStateOf(false) }
    val busy = notice.kind == NoticeKind.ModelRetry && notice.retrying
    val phase = when {
        busy -> StepPhase.Busy
        notice.kind == NoticeKind.RuntimeFailed ||
            notice.kind == NoticeKind.Interrupted ||
            notice.kind == NoticeKind.OutputAnomaly -> StepPhase.Error
        else -> StepPhase.Complete
    }
    val glyph: ImageVector = when (notice.kind) {
        NoticeKind.ModelRetry -> ChatGlyphs.Retry
        NoticeKind.RuntimeFailed -> ChatGlyphs.Error
        NoticeKind.Interrupted -> ChatGlyphs.Warning
        NoticeKind.Truncated -> ChatGlyphs.Info
        NoticeKind.Incomplete -> ChatGlyphs.Info
        NoticeKind.Stopped -> ChatGlyphs.Stopped
        NoticeKind.EmptyResult -> ChatGlyphs.Info
        NoticeKind.OutputAnomaly -> ChatGlyphs.Warning
    }
    // 通知标题 / 说明 / 左侧节点图标同样直接画在页面底色上：跟着实时壁纸亮度换墨色，
    // 避免「已停止生成」这类中性提示的固定灰字在亮底上发灰看不清。
    val inkState = rememberAnnotationInkState()
    val ink = inkState.ink
    val halo = rememberAnnotationHalo(ink, LocalDensity.current)
    val neutralTitle = ink.tint(VaporColors.OnSurface, baseAlpha = 0.86f)
    val titleColor: Color = when (notice.kind) {
        NoticeKind.RuntimeFailed -> VaporColors.Error
        NoticeKind.Interrupted -> VaporColors.Warning
        NoticeKind.Truncated -> VaporColors.Warning
        NoticeKind.Incomplete -> VaporColors.Warning
        NoticeKind.OutputAnomaly -> VaporColors.Warning
        NoticeKind.Stopped, NoticeKind.EmptyResult, NoticeKind.ModelRetry -> neutralTitle
    }
    val titleStyle = VaporType.BodySmall.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium, shadow = halo)
    val expandable = notice.hasDetail
    val caption = notice.caption?.takeIf { !expanded }
    val actions = remember(notice) {
        listOf(
            ChatMenuAction(label = "复制", icon = ChatGlyphs.Copy) {
                context.copyToClipboard(notice.toCopyText())
            },
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .chatPress(
                onTap = if (expandable) {
                    {
                        val next = !expanded
                        if (next) syncFold()
                        expanded = next
                    }
                } else {
                    null
                },
                onLongPress = { point ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    menuAt = point
                },
            ),
    ) {
        TimelineNode(
            icon = glyph,
            phase = phase,
            terminal = true,
            upperLink = false,
        ) {
            Column(modifier = Modifier.fillMaxWidth().annotationInkRegion(inkState)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = RailRowHeight),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ShimmerCaption(
                        text = notice.title,
                        live = busy,
                        style = titleStyle,
                        tint = titleColor,
                        sheenTint = ink.tint(VaporColors.OnSurface, baseAlpha = 1f),
                        modifier = Modifier.weight(1f),
                    )
                    if (expandable) {
                        FoldChevron(
                            open = expanded,
                            contentDescription = VaporI18n.localize(if (expanded) "收起错误详情" else "展开错误详情"),
                            modifier = Modifier.padding(start = 6.dp, end = 4.dp),
                            tint = ink.tint(VaporColors.OnSurface, baseAlpha = 0.66f, muted = true),
                        )
                    }
                }
                if (caption != null) {
                    VaporText(
                        text = caption,
                        modifier = Modifier.padding(top = 1.dp, end = 8.dp),
                        style = VaporType.BodySmall.copy(fontSize = 13.sp).chatLeading(),
                        color = if (notice.kind == NoticeKind.RuntimeFailed) {
                            VaporColors.Error.copy(alpha = 0.82f)
                        } else {
                            ink.tint(VaporColors.OnSurface, baseAlpha = 0.78f, muted = true)
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                AnimatedVisibility(
                    visible = expanded,
                    enter = UnfoldEnter,
                    exit = FoldExit,
                ) {
                    NoticeDetailPanel(
                        notice = notice,
                        modifier = Modifier.padding(top = 4.dp, end = 8.dp, bottom = 2.dp),
                    )
                }
                Row(
                    modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (notice.canContinue && isLatestTurn) {
                        NoticeActionButton(
                            text = "继续",
                            icon = ChatGlyphs.Continue,
                            primary = true,
                            enabled = idle,
                            onClick = onContinue,
                        )
                    }
                    if (notice.canRetry) {
                        NoticeActionButton(
                            text = "重试",
                            icon = ChatGlyphs.Retry,
                            primary = !(notice.canContinue && isLatestTurn),
                            enabled = idle,
                            onClick = onRetry,
                            outline = ink.tint(VaporColors.OnSurface, baseAlpha = 0.30f),
                        )
                    }
                    // 复制沿用手势条同款轻量图标操作，把主次层级留给「继续 / 重试」。
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChatIconAction(
                            icon = if (copied.show) ChatGlyphs.Copied else ChatGlyphs.Copy,
                            contentDescription = VaporI18n.localize(if (copied.show) "已复制" else "复制"),
                            tint = if (copied.show) ink.tint(VaporColors.Success) else ink.tint(VaporColors.IconAccent, baseAlpha = 0.86f),
                            buttonSize = 36.dp,
                            iconSize = 16.dp,
                            onClick = { if (context.copyToClipboard(notice.toCopyText())) copied.trigger() },
                        )
                        AnimatedVisibility(
                            visible = copied.show,
                            enter = androidx.compose.animation.fadeIn(),
                            exit = androidx.compose.animation.fadeOut(),
                        ) {
                            VaporText(
                                text = "已复制",
                                modifier = Modifier.padding(start = 2.dp),
                                style = VaporType.Caption,
                                color = VaporColors.Success,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        menuAt?.let { point ->
            ChatActionMenu(
                pressPoint = point,
                actions = actions,
                onDismiss = { menuAt = null },
            )
        }
    }
}

/**
 * 展开在通知行下方的错误详情面板：错误码 + 完整错误原文，右上角带复制按钮。
 * 外观沿用工具详情的实底色块，不遮挡对话内容。
 */
@Composable
private fun NoticeDetailPanel(
    notice: ChatNotice,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val copied = rememberCopiedFlag()
    val interrupted = notice.kind == NoticeKind.Interrupted || notice.kind == NoticeKind.OutputAnomaly
    val accent = if (interrupted) VaporColors.Warning else VaporColors.Error
    val code = notice.failureCode?.takeIf { it.isNotBlank() }
    val rawDetail = notice.detail?.trim().orEmpty()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.ComposerSurface.copy(alpha = 0.92f))
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporText(
                text = if (code != null) "错误码" else "详细信息",
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                modifier = Modifier.weight(1f),
            )
            ChatIconAction(
                icon = if (copied.show) ChatGlyphs.Copied else ChatGlyphs.Copy,
                contentDescription = VaporI18n.localize(if (copied.show) "已复制" else "复制错误详情"),
                tint = if (copied.show) VaporColors.Success else VaporColors.IconAccent.copy(alpha = 0.8f),
                buttonSize = 32.dp,
                iconSize = 14.dp,
                onClick = { if (context.copyToClipboard(notice.toCopyText())) copied.trigger() },
            )
        }
        Column(modifier = Modifier.padding(end = 10.dp)) {
            if (code != null) {
                VaporText(
                    text = code,
                    modifier = Modifier.padding(top = 2.dp),
                    style = VaporType.Code.copy(fontSize = 13.sp).chatLeading(),
                    color = accent,
                )
            }
            VaporText(
                text = rawDetail.ifEmpty { "没有返回更多错误信息。" },
                modifier = Modifier.padding(top = if (code != null) 6.dp else 4.dp),
                style = VaporType.BodySmall.copy(fontSize = 13.sp).chatLeading(),
                color = VaporColors.OnSurfaceVariant,
            )
        }
    }
}

/** VaporUI notice action button: 40dp high, 12dp corners, primary fill or outline secondary. */
@Composable
private fun NoticeActionButton(
    text: String,
    icon: ImageVector,
    primary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    outline: Color = VaporColors.Outline,
) {
    val interaction = rememberVaporInteractionSource()
    val content = if (primary) VaporColors.OnPrimary else VaporColors.OnSurface
    val overlay = if (primary) VaporColors.OnPrimary.copy(alpha = 0.14f) else VaporColors.StateOverlayPress
    Row(
        modifier = Modifier
            .height(VaporSize.TextButtonHeight)
            .alpha(if (enabled) 1f else 0.42f)
            .then(Modifier.vaporPressScale(interaction, enabled))
            .clip(VaporCorners.Soft)
            .background(if (primary) VaporColors.Primary else Color.Transparent)
            .then(if (primary) Modifier else Modifier.border(1.dp, outline, VaporCorners.Soft))
            .vaporPressOverlay(interaction, enabled, color = overlay)
            .vaporClickable(interaction, enabled, onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = content,
        )
        VaporText(
            text = text,
            style = VaporType.Chip.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.sp,
            ),
            color = content,
            maxLines = 1,
        )
    }
}