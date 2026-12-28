// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType

/**
 * 主界面各分页与多选页通用的底部两角悬浮按钮：
 * - 右下角「到顶部」：列表滚离顶部后淡入，点按平滑滚回顶部；
 * - 左下角「从这里选择到…」（只在多选 / 批量管理状态出现）：它只是连选状态的开关，不替用户决定起点或终点。
 *   点一下打开连选（按钮变主色「取消连选」），再点一下或按返回关闭；打开后由用户自己在列表里先点一行作为起点
 *   （行内标「起点」），再点另一行作为终点，两行之间（含两端，向上向下都行）整段加入已选，随后自动关闭连选。
 */
@Immutable
data class VaporRangeSelectState(
    /** true = 连选已打开（按钮显示主色「取消连选」）；false = 显示「从这里选择到…」。 */
    val active: Boolean,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    /** 连选打开时浮在按钮上方的提示（还没点起点 / 已点起点含标题）；不显示传 null。 */
    val hint: String? = null,
)

/**
 * 页面内容与页面脚手架（[VaporLazyPage]）共用的连选按钮宿主：
 * 页面内容在 SideEffect 里把当前连选状态写进来，脚手架据此绘制左下角按钮。
 */
@Stable
class VaporRangeSelectHost {
    var state by mutableStateOf<VaporRangeSelectState?>(null)
}

/** 连选区间（含两端）：把起点 / 终点下标归一成升序区间；越界或空列表返回 null。 */
internal fun rangeSelectionIndices(count: Int, anchorIndex: Int, endIndex: Int): IntRange? {
    if (count <= 0 || anchorIndex !in 0 until count || endIndex !in 0 until count) return null
    return minOf(anchorIndex, endIndex)..maxOf(anchorIndex, endIndex)
}

/**
 * 连选打开期间用户点一行时的状态推进：还没起点就把这一行当起点（返回 (起点, null)）；
 * 已有起点就把这一行当终点（返回 (起点, 终点)），由调用方据此选中整段并关闭连选。
 */
internal fun rangePickTap(startId: String?, tappedId: String): Pair<String?, String?> =
    if (startId == null) tappedId to null else startId to tappedId

@Composable
fun BoxScope.VaporCornerActions(
    toTopVisible: Boolean,
    onToTop: () -> Unit,
    bottomInset: Dp,
    rangeSelect: VaporRangeSelectState?,
) {
    if (rangeSelect != null) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 16.dp, bottom = bottomInset),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AnimatedVisibility(
                visible = rangeSelect.active && !rangeSelect.hint.isNullOrBlank(),
                enter = fadeIn(tween(VaporMotion.DurationControl)),
                exit = fadeOut(tween(VaporMotion.DurationControl)),
            ) {
                VaporText(
                    text = rangeSelect.hint.orEmpty(),
                    modifier = Modifier
                        .widthIn(max = 250.dp)
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.ComposerSurface.copy(alpha = 0.94f))
                        .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 2,
                )
            }
            VaporRangeSelectPill(state = rangeSelect)
        }
    }
    AnimatedVisibility(
        visible = toTopVisible,
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 16.dp, bottom = bottomInset),
        enter = fadeIn(tween(VaporMotion.DurationSymbol)) + scaleIn(
            animationSpec = tween(VaporMotion.DurationSymbol),
            initialScale = 0.86f,
        ),
        exit = fadeOut(tween(VaporMotion.DurationControl)) + scaleOut(
            animationSpec = tween(VaporMotion.DurationControl),
            targetScale = 0.86f,
        ),
    ) {
        VaporToTopPill(onClick = onToTop)
    }
}

/** 右下角「到顶部」：玻璃胶囊 + 向上箭头，和底栏同一套玻璃语言。 */
@Composable
private fun VaporToTopPill(onClick: () -> Unit) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Pill
    Row(
        modifier = Modifier
            .height(38.dp)
            .clip(shape)
            .background(VaporColors.ComposerSurface.copy(alpha = 0.94f))
            .border(1.dp, VaporColors.ComposerBorder, shape)
            .then(Modifier.vaporPressOverlay(interaction))
            .vaporClickable(interaction, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = VaporI18n.localize("到顶部")
                role = Role.Button
            }
            .padding(start = 11.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        VaporIcon(
            imageVector = Icons.Outlined.ArrowUpward,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = VaporColors.OnSurface,
        )
        VaporText(
            text = "到顶部",
            style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

/** 左下角「从这里选择到…」/「取消连选」：连选关闭时是普通态玻璃胶囊，打开后整颗换成主色强调态（再点即关闭）。 */
@Composable
private fun VaporRangeSelectPill(state: VaporRangeSelectState) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Pill
    val container by animateColorAsState(
        targetValue = if (state.active) VaporColors.Primary else VaporColors.ComposerSurface.copy(alpha = 0.94f),
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "rangeSelectContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (state.active) VaporColors.OnPrimary else VaporColors.OnSurface,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "rangeSelectContent",
    )
    val borderColor by animateColorAsState(
        targetValue = if (state.active) VaporColors.Primary else VaporColors.ComposerBorder,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "rangeSelectBorder",
    )
    val label = if (state.active) "取消连选" else "从这里选择到…"
    Row(
        modifier = Modifier
            .height(38.dp)
            .alpha(if (state.enabled) 1f else 0.5f)
            .clip(shape)
            .background(container)
            .border(1.dp, borderColor, shape)
            .then(
                Modifier.vaporPressOverlay(
                    interaction,
                    enabled = state.enabled,
                    color = if (state.active) {
                        VaporColors.OnPrimary.copy(alpha = 0.18f)
                    } else {
                        VaporColors.StateOverlayPress
                    },
                ),
            )
            .vaporClickable(interaction, enabled = state.enabled, onClick = state.onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = VaporI18n.localize(label)
                role = Role.Button
            }
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (state.active) {
            VaporIcon(
                imageVector = VaporIcons.Check,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = contentColor,
            )
        }
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
            color = contentColor,
            maxLines = 1,
        )
    }
}