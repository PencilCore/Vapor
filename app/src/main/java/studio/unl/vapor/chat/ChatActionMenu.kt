// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import kotlinx.coroutines.withTimeoutOrNull
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

/** 长按菜单里的一项操作。 */
@Immutable
internal data class ChatMenuAction(
    val label: String,
    val icon: ImageVector,
    /** 可选的第二行说明：把操作的结果 / 影响直接写清楚，不需要用户猜。 */
    val description: String? = null,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * 长按菜单的外观：
 * - [Popover]：通用弹层（通知行 / 工具详情），实底 PopoverSurface + OutlineVariant 描边；
 * - [Bubble]：专为用户消息气泡做的同款皮肤——与气泡同一套 SurfaceContainerHighest 底、
 *   Hairline 细描边、8dp 圆角与 Bubble 字阶，浮在消息旁时和发出的气泡像同一套东西。
 */
internal enum class ChatMenuStyle { Popover, Bubble }

/** 长按手势：只在长按成立时回调按下点（相对当前节点），普通点按与滑动不受影响。 */
internal fun Modifier.chatLongPress(
    enabled: Boolean = true,
    onLongPress: (Offset) -> Unit,
): Modifier = chatPress(enabled = enabled, onLongPress = onLongPress)

/**
 * 点按 / 长按双手势：长按回调按下点，点按可选。适合“整行可点开详情，又可长按复制”的条目，
 * 内部的按钮等子节点仍优先拿到点击。
 *
 * 不消费按下事件、移动超过 touchSlop 立即放手：列表（LazyColumn）的拖动 / 惯性滚动始终保持
 * 优先，缓慢滑动或按住再滑都不会被长按菜单打断。
 */
internal fun Modifier.chatPress(
    enabled: Boolean = true,
    onTap: (() -> Unit)? = null,
    onLongPress: ((Offset) -> Unit)? = null,
): Modifier = if (!enabled || (onTap == null && onLongPress == null)) {
    this
} else {
    composed {
        val tap by rememberUpdatedState(onTap)
        val hold by rememberUpdatedState(onLongPress)
        pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.isConsumed) return@awaitEachGesture
                val origin = down.position
                val slop = viewConfiguration.touchSlop
                var upChange: PointerInputChange? = null
                // true=正常抬起（点按），false=已交给滚动或被消费，null=超时（长按）。
                val settledBeforeTimeout = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || change.isConsumed) return@withTimeoutOrNull false
                        if (!change.pressed) {
                            upChange = change
                            return@withTimeoutOrNull true
                        }
                        if ((change.position - origin).getDistance() > slop) return@withTimeoutOrNull false
                    }
                    @Suppress("UNREACHABLE_CODE")
                    false
                }
                when (settledBeforeTimeout) {
                    true -> if (upChange?.isConsumed == false) tap?.invoke()
                    null -> hold?.invoke(origin)
                    else -> Unit
                }
            }
        }
    }
}

/**
 * 贴在按下位置附近的玻璃操作菜单：优先出现在手指下方，底部空间不够时翻到上方；
 * 水平方向默认以按下点为中心并夹在屏幕安全边距内；[alignRightToComposer] 为 true 时
 * 改为右对齐——菜单右沿固定贴在窗口右缘向内 [VaporSize.ChatBarPadding] 处，与聊天输入框卡片右沿对齐。
 *
 * [style] 为 [ChatMenuStyle.Bubble] 时整套换成用户气泡的同款外观（底 / 描边 / 圆角 / 字阶 / 按压圆角），
 * 并在破坏性操作前加一条分组细线；[ChatMenuStyle.Popover] 保持原样供通知行、工具详情使用。
 */
@Composable
internal fun ChatActionMenu(
    pressPoint: Offset,
    actions: List<ChatMenuAction>,
    onDismiss: () -> Unit,
    style: ChatMenuStyle = ChatMenuStyle.Popover,
    alignRightToComposer: Boolean = false,
) {
    if (actions.isEmpty()) return
    val density = LocalDensity.current
    val gapPx = with(density) { MenuAnchorGap.roundToPx() }
    val edgePx = with(density) { MenuScreenEdge.roundToPx() }
    // 长按气泡菜单：右沿与下方聊天输入框卡片右沿对齐（卡片左右各内缩 ChatBarPadding）。
    val rightInsetPx = if (alignRightToComposer) with(density) { VaporSize.ChatBarPadding.roundToPx() } else null
    val positionProvider = remember(pressPoint, gapPx, edgePx, rightInsetPx) {
        PressAnchoredMenuPosition(pressPoint, gapPx, edgePx, rightInsetPx)
    }
    val bubble = style == ChatMenuStyle.Bubble
    // 带说明文字的菜单项要更宽一点（仍右对齐输入框卡片右沿），中文一行说明能完整放下。
    val menuWidth = if (bubble) {
        if (actions.any { it.description != null }) BubbleMenuDescriptionWidth else BubbleMenuWidth
    } else {
        PopoverMenuWidth
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(
            focusable = true,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        val reveal = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            reveal.animateTo(1f, tween(VaporMotion.DurationControl, easing = VaporMotion.Standard))
        }
        val shape = VaporCorners.Soft
        Column(
            modifier = Modifier
                .width(menuWidth)
                .graphicsLayer {
                    alpha = reveal.value
                    val scale = 0.94f + 0.06f * reveal.value
                    scaleX = scale
                    scaleY = scale
                }
                // 气泡款：底 / 描边 / 圆角 / 字阶与气泡同源；外圈 4dp 内边距让圆角按压高亮缩进一圈。
                .clip(shape)
                .background(if (bubble) VaporColors.SurfaceContainerHighest else VaporColors.PopoverSurface)
                .border(1.dp, if (bubble) VaporColors.Hairline else VaporColors.OutlineVariant, shape)
                .padding(vertical = 4.dp, horizontal = if (bubble) 4.dp else 0.dp),
        ) {
            actions.forEachIndexed { index, action ->
                if (bubble && action.destructive && index > 0) {
                    MenuDivider()
                }
                MenuRow(
                    action = action,
                    bubble = bubble,
                    onClick = {
                        onDismiss()
                        action.onClick()
                    },
                )
            }
        }
    }
}

/** 气泡款菜单里的分组细线：和气泡描边同色，左右缩进与文字对齐。 */
@Composable
private fun MenuDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .height(1.dp)
            .background(VaporColors.Hairline),
    )
}

@Composable
private fun MenuRow(action: ChatMenuAction, bubble: Boolean, onClick: () -> Unit) {
    val interaction = rememberVaporInteractionSource()
    val ink = if (action.destructive) VaporColors.Error else VaporColors.OnSurface
    // 气泡款里图标压一档成次要色，文字保持气泡正文的 OnSurface，主次更像气泡里的一行内容。
    val iconInk = when {
        action.destructive -> VaporColors.Error
        bubble -> VaporColors.OnSurfaceVariant
        else -> ink
    }
    val labelStyle = if (bubble) VaporType.Bubble.chatLeading() else VaporType.BodySmall.copy(fontSize = 15.sp)
    val hasDescription = action.description != null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .then(if (bubble) Modifier.clip(VaporCorners.Soft) else Modifier)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(
                horizontal = if (bubble) 12.dp else 16.dp,
                vertical = if (hasDescription) 8.dp else 0.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (bubble) 10.dp else 12.dp),
    ) {
        VaporIcon(
            imageVector = action.icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = iconInk,
        )
        if (!hasDescription) {
            VaporText(
                text = action.label,
                // 气泡款直接用气泡正文的 Bubble 字阶和行距节奏，和发出的消息一字同源。
                style = labelStyle,
                color = ink,
                maxLines = 1,
            )
        } else {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                VaporText(
                    text = action.label,
                    style = labelStyle,
                    color = ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                VaporText(
                    text = action.description.orEmpty(),
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val PopoverMenuWidth = 208.dp
private val BubbleMenuWidth = 184.dp
/** 带第二行说明的菜单项宽度：中文说明一行放下，同时保持右沿与输入框卡片对齐。 */
private val BubbleMenuDescriptionWidth = 224.dp
private val MenuAnchorGap = 6.dp
private val MenuScreenEdge = 12.dp

/** 把菜单锚定到“长按点在窗口里的位置”。[anchorBounds] 是承载按压监听的布局在窗口中的矩形。 */
internal class PressAnchoredMenuPosition(
    private val pressPoint: Offset,
    private val gap: Int,
    private val edge: Int,
    /** 非空时忽略按压点横坐标：菜单右沿固定贴在窗口右缘向内缩进 [rightInset] 处。 */
    private val rightInset: Int? = null,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = placeChatMenu(
        pressX = anchorBounds.left + pressPoint.x.roundToInt(),
        pressY = anchorBounds.top + pressPoint.y.roundToInt(),
        menuWidth = popupContentSize.width,
        menuHeight = popupContentSize.height,
        windowWidth = windowSize.width,
        windowHeight = windowSize.height,
        gap = gap,
        edge = edge,
        rightInset = rightInset,
    )
}

/**
 * 纯几何计算：给定按压点、菜单尺寸与窗口尺寸，求出菜单左上角坐标。
 * - 垂直：默认贴按压点下方；下方越界则翻到上方；上下都放不下时贴底。
 * - 水平：默认以按压点居中，夹在 [edge] 安全边距与窗口右缘之间；
 *   [rightInset] 非空时改为右对齐：菜单右沿贴在窗口右缘向内 [rightInset] 处（仍保证不越过 [edge]）。
 */
internal fun placeChatMenu(
    pressX: Int,
    pressY: Int,
    menuWidth: Int,
    menuHeight: Int,
    windowWidth: Int,
    windowHeight: Int,
    gap: Int,
    edge: Int,
    rightInset: Int? = null,
): IntOffset {
    val maxLeft = (windowWidth - menuWidth - edge).coerceAtLeast(edge)
    val left = if (rightInset != null) {
        (windowWidth - rightInset - menuWidth).coerceIn(edge, maxLeft)
    } else {
        (pressX - menuWidth / 2).coerceIn(edge, maxLeft)
    }
    val below = pressY + gap
    val above = pressY - gap - menuHeight
    val maxTop = (windowHeight - menuHeight - edge).coerceAtLeast(edge)
    val top = when {
        below <= maxTop -> below
        above >= edge -> above
        else -> maxTop
    }
    return IntOffset(left, top)
}