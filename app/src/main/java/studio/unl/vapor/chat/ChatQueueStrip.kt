// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

private val QueueActionSize = 28.dp
private val QueueExpandedMaxHeight = 148.dp

/**
 * 悬浮在输入栏正上方的排队消息条。
 *
 * - 标题显示「排队中 / 排队中 · N / 插话中」，多条时可点标题展开管理全部条目；
 * - 点任意条目正文即可撤回输入框继续修改；
 * - 每条右侧提供「立即插话发送」（运行中打断当前轮次优先发出 / 空闲时直接发出）与「移除」。
 * - 失败停止后保留的队列以「待发送」显示，点发送图标即可直接发出。
 */
@Composable
internal fun ChatQueueStrip(
    queued: List<QueuedMessage>,
    running: Boolean,
    onSteer: (Long) -> Unit,
    onRecall: (Long) -> Unit,
    onRemove: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (queued.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    val hasMultiple = queued.size > 1
    LaunchedEffect(hasMultiple) {
        if (!hasMultiple) expanded = false
    }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(VaporMotion.DurationControl),
        label = "queueChevron",
    )
    val first = queued.first()
    val expandInteraction = rememberVaporInteractionSource()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.ComposerSurface.copy(alpha = 0.92f))
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .then(
                        if (hasMultiple) {
                            Modifier.vaporClickable(expandInteraction) { expanded = !expanded }
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 2.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(VaporColors.Primary),
                )
                Spacer(Modifier.width(6.dp))
                VaporText(
                    text = when {
                        !running -> if (hasMultiple) "待发送 · ${queued.size}" else "待发送"
                        first.immediateInterrupt -> "插话中"
                        hasMultiple -> "排队中 · ${queued.size}"
                        else -> "排队中"
                    },
                    style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
                    color = VaporColors.Primary,
                    maxLines = 1,
                )
                if (hasMultiple) {
                    Spacer(Modifier.width(2.dp))
                    VaporIcon(
                        imageVector = Icons.Outlined.ExpandMore,
                        contentDescription = VaporI18n.localize(if (expanded) "收起排队消息" else "展开排队消息"),
                        modifier = Modifier
                            .size(14.dp)
                            .rotate(chevronRotation),
                        tint = VaporColors.Primary,
                    )
                }
            }

            if (!expanded) {
                Spacer(Modifier.width(8.dp))
                QueuePreviewText(
                    item = first,
                    onClick = { onRecall(first.id) },
                    modifier = Modifier.weight(1f),
                )
                QueueItemActions(
                    item = first,
                    running = running,
                    onSteer = { onSteer(first.id) },
                    onRemove = { onRemove(first.id) },
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
        }

        AnimatedVisibility(
            visible = expanded && hasMultiple,
            enter = expandVertically(animationSpec = tween(durationMillis = 180)) + fadeIn(animationSpec = tween(durationMillis = 150)),
            exit = shrinkVertically(animationSpec = tween(durationMillis = 150)) + fadeOut(animationSpec = tween(durationMillis = 110)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = QueueExpandedMaxHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 3.dp),
            ) {
                queued.forEachIndexed { index, item ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp)
                            .height(0.5.dp)
                            .background(VaporColors.OutlineVariant),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VaporText(
                            text = "${index + 1}",
                            style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
                            color = VaporColors.OnSurfaceVariant,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(8.dp))
                        QueuePreviewText(
                            item = item,
                            onClick = { onRecall(item.id) },
                            modifier = Modifier.weight(1f),
                        )
                        QueueItemActions(
                            item = item,
                            running = running,
                            onSteer = { onSteer(item.id) },
                            onRemove = { onRemove(item.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QueuePreviewText(
    item: QueuedMessage,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val singleLine = ChatQueueReducer.previewText(item)
    val attachmentCount = item.attachments.size
    val hasBody = singleLine.isNotEmpty() && item.text.isNotBlank()
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        VaporText(
            text = singleLine,
            style = VaporType.BodySmall.copy(fontSize = 13.sp),
            color = VaporColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (hasBody && attachmentCount > 0) {
            Spacer(Modifier.width(4.dp))
            VaporText(
                text = "+$attachmentCount",
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun QueueItemActions(
    item: QueuedMessage,
    running: Boolean,
    onSteer: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (!item.immediateInterrupt) {
            VaporIconButton(
                icon = if (running) Icons.Outlined.Bolt else Icons.Outlined.ArrowUpward,
                contentDescription = VaporI18n.localize(if (running) "立即插话发送" else "立即发送"),
                onClick = onSteer,
                buttonSize = QueueActionSize,
                iconSize = 15.dp,
                tint = VaporColors.Primary,
            )
        }
        VaporIconButton(
            icon = Icons.Outlined.Close,
            contentDescription = VaporI18n.localize("移除排队消息"),
            onClick = onRemove,
            buttonSize = QueueActionSize,
            iconSize = 14.dp,
            tint = VaporColors.OnSurfaceVariant,
        )
    }
}