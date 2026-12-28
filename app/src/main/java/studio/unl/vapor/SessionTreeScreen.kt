// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.chat.pathTo
import studio.unl.vapor.chat.resolvedLeafId
import studio.unl.vapor.chat.subtreeIds
import studio.unl.vapor.chat.treePreview
import studio.unl.vapor.chat.visibleItems
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

/** 树的一行：节点 + 缩进深度 + 是否在当前分支路径上。 */
private data class TreeRow(
    val item: ChatItem,
    val depth: Int,
    val hasChildren: Boolean,
    val hiddenChildren: Int,
)

/**
 * 会话树全屏页：把同一会话的所有分支按缩进树展示，点节点弹出底部操作面板。
 * 当前分支的路径用主色高亮；其他分支压暗；有多个子节点的节点显示「＋N 分支」折叠标签。
 */
@Composable
fun SessionTreeScreen(
    conversation: Conversation,
    busy: Boolean,
    onDismiss: () -> Unit,
    onJump: (Long) -> Unit,
    onFork: (Long) -> Unit,
    onNewChat: (Long) -> Unit,
) {
    val context = LocalContext.current
    val items = conversation.items
    val activeLeaf = conversation.resolvedLeafId()
    val activePathIds = remember(conversation) { conversation.pathTo(activeLeaf ?: -1L).map { it.id }.toSet() }
    val activePath = remember(conversation) { conversation.visibleItems() }
    var selectedId by remember(conversation.id) { mutableStateOf<Long?>(null) }
    var collapsed by remember(conversation.id) { mutableStateOf(setOf<Long>()) }
    var toast by remember { mutableStateOf<String?>(null) }

    val childrenByParent = remember(items) {
        val byId = items.associateBy { it.id }
        items.groupBy { item -> item.parentId?.takeIf { it in byId } }.let { map ->
            map.mapValues { (_, list) -> list.sortedBy { it.id } }
        }
    }
    val roots = remember(items) {
        val byId = items.associateBy { it.id }
        items.filter { it.parentId == null || it.parentId !in byId }.sortedBy { it.id }
    }
    val rows = remember(items, collapsed, activeLeaf) {
        val out = ArrayList<TreeRow>()
        fun walk(node: ChatItem, depth: Int) {
            val children = childrenByParent[node.id].orEmpty()
            val isCollapsed = node.id in collapsed
            out.add(
                TreeRow(
                    item = node,
                    depth = depth,
                    hasChildren = children.isNotEmpty(),
                    hiddenChildren = if (isCollapsed) children.sumOf { subtreeIds(items, it.id).size } else 0,
                ),
            )
            if (!isCollapsed) children.forEach { walk(it, depth + 1) }
        }
        roots.forEach { walk(it, 0) }
        out
    }

    val selected = selectedId?.let { id -> items.firstOrNull { it.id == id } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VaporColors.SurfaceOpaque.copy(alpha = 0.98f))
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 头部：标题 + 当前分支统计 + 关闭
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = VaporSize.ChatPadding, end = 8.dp, top = 10.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    VaporText(text = "会话树", style = VaporType.PageTitle, maxLines = 1)
                    Spacer(Modifier.height(2.dp))
                    VaporText(
                        text = "当前分支 ${activePath.size} 个节点 · 全部 ${items.size} 个节点",
                        style = VaporType.Caption,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                    )
                }
                VaporIconButton(
                    icon = VaporIcons.Close,
                    contentDescription = VaporI18n.localize("关闭会话树"),
                    onClick = onDismiss,
                )
            }
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(VaporColors.OutlineVariant))

            if (rows.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    VaporText(
                        text = "这个会话还没有消息",
                        style = VaporType.Body,
                        color = VaporColors.OnSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 140.dp),
                ) {
                    items(rows, key = { it.item.id }) { row ->
                        TreeRowView(
                            row = row,
                            onActivePath = row.item.id in activePathIds,
                            isActiveLeaf = row.item.id == activeLeaf,
                            selected = selectedId == row.item.id,
                            dimmed = activePathIds.isNotEmpty() && row.item.id !in activePathIds,
                            onClick = {
                                selectedId = if (selectedId == row.item.id) null else row.item.id
                                toast = null
                            },
                            onToggleCollapse = {
                                collapsed = if (row.item.id in collapsed) collapsed - row.item.id else collapsed + row.item.id
                            },
                        )
                    }
                }
            }
        }

        // 轻量提示（复制成功 / 忙碌提示），自动在下次操作时替换
        toast?.let { message ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 74.dp)
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.SurfaceContainerHighest)
                    .border(1.dp, VaporColors.OutlineVariant, VaporCorners.Soft)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                VaporText(text = message, style = VaporType.BodySmall, color = VaporColors.OnSurface, maxLines = 1)
            }
        }

        // 底部操作面板
        AnimatedVisibility(
            visible = selected != null,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(VaporMotion.DurationPage, easing = VaporMotion.Decelerate)) { it / 2 } +
                fadeIn(tween(VaporMotion.DurationPageFade)),
            exit = slideOutVertically(tween(VaporMotion.DurationPage, easing = VaporMotion.Accelerate)) { it / 2 } +
                fadeOut(tween(VaporMotion.DurationPageFade)),
        ) {
            val node = selected ?: return@AnimatedVisibility
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.SurfaceContainer)
                    .border(1.dp, VaporColors.OutlineVariant, VaporCorners.Soft)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VaporText(
                    text = node.treePreview(),
                    style = VaporType.ItemHeadline,
                    color = VaporColors.OnSurface,
                    maxLines = 2,
                )
                VaporText(
                    text = buildString {
                        append(if (node.role == "user") "你的消息" else if (node.role == "assistant") "助手回复" else if (node.role == "notice") "系统通知" else "命令输出")
                        append(" · 节点 #")
                        append(node.id)
                        if (node.tools.isNotEmpty()) append(" · 工具 ×${node.tools.size}")
                    },
                    style = VaporType.Caption.copy(fontFamily = FontFamily.Monospace),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
                // 把「开启新会话」的结果写清楚：复制到这条消息为止的对话，原会话不受影响。
                VaporText(
                    text = "开启新会话会复制到这条消息为止的对话，原会话保留。",
                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 2,
                )
                // 「用这条消息开新对话」不复制上下文：正文带进新建页输入框，待选设置临时沿用本会话。
                VaporText(
                    text = "「用这条消息开新对话」只把这条消息带入新建页输入框，并临时沿用本会话设置。",
                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 2,
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TreeActionButton(
                        text = if (node.id == activeLeaf) "已在当前分支" else "跳到这里继续",
                        primary = true,
                        enabled = !busy && node.id != activeLeaf,
                        modifier = Modifier.weight(1.4f),
                        onClick = { onJump(node.id); onDismiss() },
                    )
                    TreeActionButton(
                        text = "开启新会话",
                        primary = false,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onFork(node.id)
                            onDismiss()
                        },
                    )
                }
                TreeActionButton(
                    text = "用这条消息开新对话",
                    primary = false,
                    enabled = !busy && node.text.ifBlank { node.prompt.orEmpty() }.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        onNewChat(node.id)
                        onDismiss()
                    },
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TreeActionButton(
                        text = "复制这条内容",
                        primary = false,
                        enabled = node.text.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val copied = context.copyToClipboard(node.text.ifBlank { node.prompt.orEmpty() })
                            toast = if (copied) "已复制" else "复制失败"
                        },
                    )
                    if (childrenByParent[node.id].orEmpty().isNotEmpty()) {
                        TreeActionButton(
                            text = if (node.id in collapsed) "展开后续" else "收起后续",
                            primary = false,
                            enabled = true,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                collapsed = if (node.id in collapsed) collapsed - node.id else collapsed + node.id
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TreeRowView(
    row: TreeRow,
    onActivePath: Boolean,
    isActiveLeaf: Boolean,
    selected: Boolean,
    dimmed: Boolean,
    onClick: () -> Unit,
    onToggleCollapse: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val alpha by animateFloatAsState(
        targetValue = if (dimmed) 0.42f else 1f,
        animationSpec = tween(VaporMotion.DurationPageFade, easing = VaporMotion.Standard),
        label = "treeRowAlpha",
    )
    val accent = if (onActivePath) VaporColors.Primary else VaporColors.Outline
    val textColor = (if (onActivePath) VaporColors.OnSurface else VaporColors.OnSurfaceVariant).copy(alpha = alpha)
    val dotColor = accent.copy(alpha = alpha)
    val railColor = (if (onActivePath) VaporColors.Primary.copy(alpha = 0.75f) else VaporColors.OutlineVariant).copy(alpha = alpha)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .background(
                when {
                    selected -> VaporColors.SurfaceContainerHigh
                    isActiveLeaf -> VaporColors.Primary.copy(alpha = 0.10f)
                    else -> Color.Transparent
                },
            )
            .then(Modifier.vaporPressOverlay(interaction))
            .vaporClickable(interaction, onClick = onClick)
            .padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左侧轨道：按深度画竖线 + 节点圆点
        TreeRail(depth = row.depth, dotColor = dotColor, railColor = railColor, hasChildren = row.hasChildren, isActiveLeaf = isActiveLeaf)
        // 节点类型小方块：用户 / 助手 / 其他
        Box(
            modifier = Modifier
                .size(26.dp)
                .background(
                    when {
                        onActivePath -> VaporColors.Primary.copy(alpha = 0.18f * alpha)
                        else -> VaporColors.SurfaceContainerHighest.copy(alpha = alpha)
                    },
                )
                .border(1.dp, accent.copy(alpha = 0.6f * alpha)),
            contentAlignment = Alignment.Center,
        ) {
            VaporText(
                text = when (row.item.role) {
                    "user" -> "我"
                    "assistant" -> "答"
                    "notice" -> "!"
                    else -> "/"
                },
                style = VaporType.Caption.copy(fontSize = 11.sp),
                color = textColor,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            VaporText(
                text = row.item.treePreview(),
                style = VaporType.BodySmall.copy(fontSize = 14.sp),
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            VaporText(
                text = "#${row.item.id}" + if (row.item.tools.isNotEmpty()) " · 工具 ×${row.item.tools.size}" else "",
                style = VaporType.Caption.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                color = VaporColors.TextTertiary.copy(alpha = alpha),
                maxLines = 1,
            )
        }
        if (row.hasChildren) {
            val chipInteraction = rememberVaporInteractionSource()
            Box(
                modifier = Modifier
                    .height(28.dp)
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.SurfaceContainerHighest.copy(alpha = alpha))
                    .border(1.dp, VaporColors.OutlineVariant.copy(alpha = alpha), VaporCorners.Soft)
                    .then(Modifier.vaporPressOverlay(chipInteraction))
                    .vaporClickable(chipInteraction, onClick = onToggleCollapse)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                VaporText(
                    text = if (row.hiddenChildren > 0) "＋${row.hiddenChildren}" else "－",
                    style = VaporType.Caption,
                    color = textColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TreeRail(depth: Int, dotColor: Color, railColor: Color, hasChildren: Boolean, isActiveLeaf: Boolean) {
    val column = 18.dp
    val width: Dp = column * (depth + 1) + 10.dp
    Canvas(modifier = Modifier.width(width).height(54.dp)) {
        val colW = column.toPx()
        val h = size.height
        val cy = h / 2f
        // 每一级祖先列都画整条竖线，表示主干一直贯通
        for (level in 0..depth) {
            val x = level * colW + colW / 2f
            if (level < depth) {
                drawLine(railColor, Offset(x, 0f), Offset(x, h), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            } else {
                // 当前层：上半段一定画（连接父级或作为根），下半段只有存在子节点才延伸
                drawLine(railColor, Offset(x, 0f), Offset(x, if (hasChildren) h else cy), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
        }
        val cx = depth * colW + colW / 2f
        if (depth > 0) {
            drawLine(railColor, Offset(cx - colW, cy), Offset(cx, cy), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        }
        if (isActiveLeaf) {
            drawCircle(dotColor.copy(alpha = 0.22f), radius = 9.dp.toPx(), center = Offset(cx, cy))
            drawCircle(dotColor, radius = 4.5.dp.toPx(), center = Offset(cx, cy))
        } else {
            drawCircle(Color.Transparent, radius = 4.5.dp.toPx(), center = Offset(cx, cy))
            drawCircle(dotColor, radius = 4.5.dp.toPx(), center = Offset(cx, cy), style = Stroke(width = 1.8.dp.toPx()))
        }
    }
}

@Composable
private fun TreeActionButton(
    text: String,
    primary: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val bg = if (primary) VaporColors.Primary else VaporColors.SurfaceContainerHighest
    val fg = if (primary) VaporColors.OnPrimary else VaporColors.OnSurface
    Box(
        modifier = modifier
            .height(44.dp)
            .background(if (enabled) bg else bg.copy(alpha = 0.35f))
            .then(if (primary) Modifier else Modifier.border(1.dp, VaporColors.OutlineVariant))
            .then(Modifier.vaporPressOverlay(interaction, enabled))
            .vaporClickable(interaction, enabled, onClick),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.Button.copy(fontSize = 14.sp),
            color = if (enabled) fg else fg.copy(alpha = 0.45f),
            maxLines = 1,
        )
    }
}