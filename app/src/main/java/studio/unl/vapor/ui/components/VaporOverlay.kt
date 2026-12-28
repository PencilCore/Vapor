// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporUI
import studio.unl.vapor.ui.theme.VaporCorners

/**
 * 底部弹层的收起控制器：弹层里的按钮（确认 / 取消 / 选项）通过 [dismissThen] 先播完收起动画，
 * 再执行各自的业务回调，避免「点按钮瞬间消失、点遮罩才下滑」的不一致。
 */
class VaporSheetController internal constructor(
    private val dismissAnimated: (() -> Unit) -> Unit,
) {
    /** 播放收起动画，结束后执行 [action]（通常是业务回调 + 收起弹层的状态更新）。 */
    fun dismissThen(action: () -> Unit) = dismissAnimated(action)
}

/** 由 [VaporSheet] 在内容上方提供；不在弹层内时为 null，调用方回退到直接回调。 */
val LocalVaporSheetController = staticCompositionLocalOf<VaporSheetController?> { null }

/**
 * VaporUI bottom sheet: 24dp top corners, sheet surface, 1dp hairline, 320ms slide-in and 200ms slide-out,
 * max 78% of screen height. The exit animation finishes before [onDismissRequest] fires.
 */
@Composable
fun VaporSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 进场 / 退场共用同一条 0..1 进度：遮罩透明度、面板位移都在绘制阶段读取，逐帧不重组。
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val latestDismiss by rememberUpdatedState(onDismissRequest)
    var exiting by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = VaporMotion.DurationSheet, easing = VaporMotion.EmphDecelerate),
        )
    }
    val dismissAnimated: (() -> Unit) -> Unit = { action ->
        if (!exiting) {
            exiting = true
            scope.launch {
                progress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = VaporMotion.DurationDismiss, easing = VaporMotion.EmphAccelerate),
                )
                action()
            }
        }
    }
    val dismiss: () -> Unit = { dismissAnimated { latestDismiss() } }
    val controller = remember { VaporSheetController(dismissAnimated) }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * VaporSize.SheetMaxHeightFraction).dp
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        CompositionLocalProvider(LocalVaporSheetController provides controller) {
            Box(modifier = Modifier.fillMaxSize().imePadding()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) }
                        .background(VaporColors.Scrim)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = dismiss,
                        ),
                )
                Column(
                    modifier = modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .heightIn(max = maxHeight)
                        .graphicsLayer { translationY = (1f - progress.value.coerceIn(0f, 1f)) * size.height }
                        .clip(VaporCorners.Sheet)
                        .background(VaporColors.SheetSurface)
                        .drawBehind {
                            drawLine(
                                color = VaporColors.GlassBorder,
                                start = Offset(0f, 0f),
                                end = Offset(size.width, 0f),
                                strokeWidth = 1.dp.toPx(),
                            )
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 16.dp, bottom = 10.dp)
                            .align(Alignment.CenterHorizontally)
                            .size(width = VaporUI.Sheet.HandleWidth, height = VaporUI.Sheet.HandleHeight)
                            .clip(VaporCorners.Pill)
                            .background(VaporColors.Outline),
                    )
                    Column(content = content)
                }
            }
        }
    }
}

/** 弹层标题行：24sp 标题 + 可选右侧 40dp 操作按钮。 */
@Composable
fun VaporSheetHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            VaporText(text = title, style = VaporType.SheetTitle, maxLines = 1)
            if (subtitle != null) {
                VaporText(
                    text = subtitle,
                    modifier = Modifier.padding(top = 2.dp),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (action != null) {
            action()
        }
    }
}

/** VaporUI confirmation sheet: slides in using the shared 24dp top-corner sheet surface. */
@Composable
fun VaporConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissText: String? = null,
    danger: Boolean = false,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        val sheet = LocalVaporSheetController.current
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            VaporText(
                text = title,
                style = VaporType.SheetTitle,
                maxLines = 2,
            )
            if (message.isNotEmpty()) {
                VaporText(
                    text = message,
                    modifier = Modifier.padding(top = 2.dp),
                    style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp),
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (dismissText != null) {
                VaporTextButton(text = dismissText, onClick = {
                    if (sheet != null) sheet.dismissThen(onDismiss) else onDismiss()
                })
            }
            VaporTextButton(text = confirmText, onClick = {
                if (sheet != null) sheet.dismissThen(onConfirm) else onConfirm()
            }, isDanger = danger)
        }
    }
}

/** VaporUI single-line input sheet built on the shared rounded bottom sheet. */
@Composable
fun VaporInputDialog(
    title: String,
    initialValue: String,
    confirmText: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    dismissText: String? = null,
    placeholder: String = "",
    message: String? = null,
) {
    var value by remember { mutableStateOf(initialValue) }
    VaporSheet(onDismissRequest = onDismiss) {
        val sheet = LocalVaporSheetController.current
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            VaporText(
                text = title,
                style = VaporType.SheetTitle,
                maxLines = 2,
            )
            VaporTextField(
                value = value,
                onValueChange = { value = it },
                modifier = Modifier.padding(top = 10.dp),
                placeholder = placeholder,
                singleLine = true,
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )
            if (message != null) {
                VaporText(
                    text = message,
                    modifier = Modifier.padding(top = 6.dp),
                    style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp),
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            if (dismissText != null) {
                VaporTextButton(text = dismissText, onClick = {
                    if (sheet != null) sheet.dismissThen(onDismiss) else onDismiss()
                })
            }
            VaporTextButton(text = confirmText, onClick = {
                val confirmed = value
                if (sheet != null) sheet.dismissThen { onConfirm(confirmed) } else onConfirm(confirmed)
            })
        }
    }
}

/**
 * 圆角矩形毛玻璃下拉/溢出菜单（Popup：淡入 + 弹性缩放；收起时淡出并略微缩回，不再是瞬间消失）。
 * 退场动画播放完才把 Popup 移出组合，期间背景模糊保持生效，最后与菜单一起收起。
 *
 * 定位锚点 = 包裹它的父布局（把触发按钮和本菜单放进同一个 Box，菜单就贴在按钮正下方）。
 * 水平方向右边缘对齐锚点右边缘（右侧「更多」按钮点开时菜单留在右侧，不再跑到屏幕左边），
 * 下方空间不够时自动翻到按钮上方，并始终夹在屏幕边距内；超长菜单可在面板内上下滚动。
 */
@Composable
fun VaporDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    /** 额外像素偏移：在自动右对齐 / 贴下方的结果上再挪一点（一般不用传）。 */
    offset: IntOffset = IntOffset.Zero,
    content: @Composable ColumnScope.() -> Unit,
) {
    // MutableTransitionState 让菜单在收起动画播放期间仍留在组合里；currentState / targetState 都为 false 时才真正离场。
    val visibleState = remember { MutableTransitionState(false) }
    visibleState.targetState = expanded
    if (!visibleState.currentState && !visibleState.targetState) return
    GlassBackdropRequest()
    val shape = VaporCorners.Floating
    val density = LocalDensity.current
    val gapPx = with(density) { 6.dp.roundToPx() }
    val marginPx = with(density) { 10.dp.roundToPx() }
    val positionProvider = remember(gapPx, marginPx, offset) {
        DropdownAnchorPositionProvider(gapPx = gapPx, marginPx = marginPx, extraOffset = offset)
    }
    // 菜单最多占屏幕高度的 62%，条目多时在面板内滚动，保证底部条目始终够得着。
    val maxMenuHeight = (LocalConfiguration.current.screenHeightDp * 0.62f).dp
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(
            visibleState = visibleState,
            enter = fadeIn(tween(VaporMotion.DurationControl, easing = LinearEasing)) +
                scaleIn(
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                    initialScale = 0.92f,
                    // 以右上角为缩放原点：菜单在「更多」按钮正下方右对齐，从锚点处展开。
                    transformOrigin = TransformOrigin(1f, 0f),
                ),
            exit = fadeOut(tween(VaporMotion.DurationDismiss, easing = VaporMotion.Accelerate)) +
                scaleOut(
                    animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Accelerate),
                    targetScale = 0.94f,
                    transformOrigin = TransformOrigin(1f, 0f),
                ),
        ) {
            Column(
                modifier = modifier
                    .width(232.dp)
                    .heightIn(max = maxMenuHeight)
                    .clip(shape)
                    .background(VaporColors.PopoverSurface)
                    .border(1.dp, VaporColors.ComposerBorder, shape)
                    .padding(vertical = 4.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    content = content,
                )
            }
        }
    }
}

/** 下拉菜单定位：右边缘对齐锚点（触发按钮所在父布局）右边缘，默认贴在锚点下方；下方放不下时翻到上方，最后兜底夹在边距内。 */
internal class DropdownAnchorPositionProvider(
    private val gapPx: Int,
    private val marginPx: Int,
    private val extraOffset: IntOffset = IntOffset.Zero,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
        val x = (anchorBounds.right - popupContentSize.width + extraOffset.x).coerceIn(marginPx, maxX)
        val maxY = (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
        val below = anchorBounds.bottom + gapPx + extraOffset.y
        val above = anchorBounds.top - gapPx - popupContentSize.height + extraOffset.y
        val y = when {
            below <= maxY -> below
            above >= marginPx -> above
            else -> maxY
        }
        return IntOffset(x, y)
    }
}

/**
 * 菜单项：44dp 高、15sp Medium 正文（比原来的 14sp Regular 更清楚），可选左侧图标帮助一眼分辨；
 * 选中项左侧 2dp 主色条横向展开 + 主色 14% 底 + 右侧勾选；[dividerBefore] 在项顶画一条细分隔线用于分组。
 */
@Composable
fun VaporMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    isDanger: Boolean = false,
    dividerBefore: Boolean = false,
) {
    val interactionSource = rememberVaporInteractionSource()
    val barScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(200, easing = VaporMotion.EmphDecelerate),
        label = "vaporMenuItemBar",
    )
    val checkAlpha by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(VaporMotion.DurationControl, easing = LinearEasing),
        label = "vaporMenuItemCheckAlpha",
    )
    val checkScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0.55f,
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.EmphDecelerate),
        label = "vaporMenuItemCheckScale",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.42f }
            .background(if (selected) VaporColors.PrimaryTint else Color.Transparent)
            .drawBehind {
                if (dividerBefore) {
                    val inset = 14.dp.toPx()
                    drawLine(
                        color = VaporColors.OutlineVariant,
                        start = Offset(inset, 0f),
                        end = Offset(size.width - inset, 0f),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
                if (barScale > 0f) {
                    drawRect(
                        color = VaporColors.Primary,
                        topLeft = Offset(0f, 0f),
                        size = androidx.compose.ui.geometry.Size(2.dp.toPx() * barScale, size.height),
                    )
                }
            }
            .then(Modifier.vaporPressOverlay(interactionSource, enabled, color = VaporColors.StateOverlayHover))
            .vaporClickable(interactionSource, enabled, onClick)
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (icon != null) {
            VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = if (isDanger) VaporColors.Error else VaporColors.OnSurfaceVariant,
            )
        }
        VaporText(
            text = text,
            modifier = Modifier.weight(1f),
            style = VaporType.BodySmall.copy(
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            ),
            color = when {
                isDanger -> VaporColors.Error
                selected -> VaporColors.Primary
                else -> VaporColors.OnSurface
            },
            maxLines = 1,
        )
        if (checkAlpha > 0f) {
            VaporIcon(
                imageVector = VaporIcons.Check,
                contentDescription = null,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(16.dp)
                    .graphicsLayer {
                        alpha = checkAlpha
                        scaleX = checkScale
                        scaleY = checkScale
                    },
                tint = VaporColors.Primary,
            )
        }
    }
}

/** 底部选项表：标题 + 选项行（大号文本行 + 右侧勾选，对应原型 `.preset-row`）。 */
@Composable
fun VaporOptionSheet(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    VaporSheet(onDismissRequest = onDismissRequest, modifier = modifier) {
        val sheet = LocalVaporSheetController.current
        VaporText(
            text = title,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
            style = VaporType.SheetTitle,
            maxLines = 1,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp),
        ) {
            options.forEachIndexed { index, option ->
                val interactionSource = rememberVaporInteractionSource()
                val selected = index == selectedIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(Modifier.vaporPressOverlay(interactionSource, color = VaporColors.StateOverlayHover))
                        .vaporClickable(interactionSource, onClick = {
                            val applySelection = {
                                onSelect(index)
                                onDismissRequest()
                            }
                            if (sheet != null) sheet.dismissThen(applySelection) else applySelection()
                        })
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    VaporText(
                        text = option,
                        modifier = Modifier.weight(1f),
                        style = VaporType.BodySmall.copy(
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = VaporColors.OnSurface,
                        maxLines = 2,
                    )
                    if (selected) {
                        VaporIcon(
                            imageVector = VaporIcons.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = VaporColors.Primary,
                        )
                    }
                }
            }
        }
    }
}
