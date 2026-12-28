// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporUI
import studio.unl.vapor.ui.theme.VaporCorners

/** 页面滚动视口几何，供分组标题右侧幽灵图标做轻微视差（不改动布局边距）。 */
@Stable
class VaporParallaxState {
    var viewportTop = 0f
    var viewportHeight = 0f
    /** 在绘制阶段读取，订阅滚动变化但不触发重组或布局。 */
    var scrollSignal: () -> Long = { 0L }
}

val LocalVaporParallaxState = compositionLocalOf<VaporParallaxState?> { null }

/** Semantic content colors for a [VaporItem]. Press state never inverts the palette. */
@Stable
data class VaporItemColors(
    val content: Color,
    val supporting: Color,
    val trailing: Color,
    val icon: Color,
)

@Stable
class VaporItemScope internal constructor(
    private val rowScope: RowScope,
    val colors: VaporItemColors,
    val pressed: Boolean,
) : RowScope by rowScope

/**
 * VaporUI list row: 12dp card, glass surface, 1dp semantic border, 56dp minimum (66dp for two lines).
 * Press feedback is a subtle scale plus state overlay; content colors stay stable.
 */
@Composable
fun VaporItem(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    twoLine: Boolean = false,
    showTopHairline: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(
        horizontal = VaporSize.ItemPaddingHorizontal,
        vertical = VaporSize.ItemPaddingVertical,
    ),
    backgroundColor: Color = VaporColors.GlassSurfaceSoft,
    content: @Composable VaporItemScope.() -> Unit,
) {
    val interactionSource = rememberVaporInteractionSource()
    val pressed by interactionSource.collectIsPressedAsState()
    val active = pressed && enabled && onClick != null
    val colors = VaporItemColors(
        content = VaporColors.OnSurface,
        supporting = VaporColors.TextTertiary,
        trailing = VaporColors.TextTertiary,
        icon = VaporColors.OnSurfaceVariant,
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (twoLine) VaporSize.ItemTwoLineMinHeight else VaporSize.ItemMinHeight)
            .alpha(if (enabled) 1f else 0.42f)
            .then(Modifier.vaporPressScale(interactionSource, enabled && onClick != null))
            .clip(VaporCorners.Soft)
            .background(backgroundColor)
            .border(VaporUI.Card.BorderWidth, VaporColors.GlassBorder, VaporCorners.Soft)
            .then(
                if (onClick != null) {
                    Modifier
                        .vaporPressOverlay(interactionSource, enabled)
                        .vaporClickable(interactionSource, enabled, onClick)
                } else {
                    Modifier
                },
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VaporSize.ItemGap),
    ) {
        VaporItemScope(rowScope = this, colors = colors, pressed = active).content()
    }
}

/** 标准标题列表行，覆盖设置、Skills、MCP 等大多数列表场景。 */
@Composable
fun VaporListItem(
    headline: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    showTopHairline: Boolean = false,
    headlineColor: Color? = null,
    leading: (@Composable (VaporItemColors) -> Unit)? = null,
    trailing: (@Composable (VaporItemColors) -> Unit)? = null,
    showChevron: Boolean = true,
) {
    VaporItem(
        modifier = modifier,
        onClick = onClick,
        enabled = enabled,
        showTopHairline = showTopHairline,
    ) {
        val itemColors = colors
        val metaModifier = Modifier.weight(1f)
        if (leading != null) {
            Box(modifier = Modifier.size(VaporSize.IconSize), contentAlignment = Alignment.Center) {
                leading(itemColors)
            }
        }
        Column(modifier = metaModifier) {
            VaporText(
                text = headline,
                style = VaporType.ItemHeadline,
                color = headlineColor ?: itemColors.content,
                maxLines = 2,
            )
        }
        trailing?.invoke(itemColors)
        if (showChevron) {
            VaporChevron(color = itemColors.icon)
        }
    }
}

/** 20dp 右向箭头。 */
@Composable
fun VaporChevron(
    modifier: Modifier = Modifier,
    color: Color = VaporColors.OnSurfaceVariant,
) {
    VaporIcon(
        imageVector = VaporIcons.ChevronRight,
        contentDescription = null,
        modifier = modifier.size(VaporSize.ChevronSize),
        tint = color,
    )
}

/** 24dp 前导线性图标。 */
@Composable
fun VaporLeadIcon(
    icon: ImageVector,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    tint: Color = VaporColors.IconAccent,
) {
    VaporIcon(
        imageVector = icon,
        contentDescription = contentDescription,
        modifier = modifier.size(VaporSize.IconSize),
        tint = tint,
    )
}

/** 小号计数/状态徽标。 */
@Composable
fun VaporBadge(
    text: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(VaporCorners.Soft)
            .background(VaporColors.SurfaceContainerHighest)
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** 分组标题：16sp 主色半粗、可选 88dp 幽灵图标（16%，按原型只露出上半部分并随滚动轻微视差）与右侧 aside 计数。 */
@Composable
fun VaporGroupTitle(
    title: String,
    modifier: Modifier = Modifier,
    aside: String? = null,
    ghost: ImageVector? = null,
) {
    val parallax = LocalVaporParallaxState.current
    val ghostPainter = if (ghost != null) rememberVectorPainter(ghost) else null
    // 普通数组而非快照状态：滚动帧只更新绘制偏移，不触发重组或布局。
    val centerY = remember { floatArrayOf(0f) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds()
            .onGloballyPositioned { coordinates ->
                centerY[0] = coordinates.positionInWindow().y + coordinates.size.height / 2f
            }
            .drawBehind {
                if (ghostPainter != null) {
                    val state = parallax
                    var offsetY = 0f
                    if (state != null && state.viewportHeight > 0f) {
                        state.scrollSignal()
                        val half = state.viewportHeight / 2f
                        val viewportCenter = state.viewportTop + half
                        val ratio = ((centerY[0] - viewportCenter) / half).coerceIn(-1f, 1f)
                        offsetY = -ratio * VaporSize.GhostParallaxMax.toPx()
                    }
                    val ghostSizePx = VaporSize.GhostSize.toPx()
                    translate(
                        left = size.width - ghostSizePx,
                        top = VaporSize.GhostTopInset.toPx() + offsetY,
                    ) {
                        with(ghostPainter) {
                            draw(
                                size = Size(ghostSizePx, ghostSizePx),
                                alpha = 0.16f,
                                colorFilter = ColorFilter.tint(VaporColors.OnSurface),
                            )
                        }
                    }
                }
            },
    ) {
        VaporText(
            text = title,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 14.dp, end = 16.dp, top = 22.dp, bottom = 8.dp),
            style = VaporType.GroupTitle,
            color = VaporColors.Primary,
        )
        if (aside != null) {
            VaporText(
                text = aside,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 14.dp, top = 26.dp),
                style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** VaporUI card: 12dp corners, 1dp semantic border, shared padding. */
@Composable
fun VaporCard(
    modifier: Modifier = Modifier,
    backgroundColor: Color = VaporColors.ComposerSurface,
    contentPadding: PaddingValues = PaddingValues(VaporUI.Card.Padding),
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(backgroundColor)
            .border(VaporUI.Card.BorderWidth, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(contentPadding),
        content = content,
    )
}
