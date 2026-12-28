// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporUI
import studio.unl.vapor.ui.theme.VaporCorners

/** VaporUI pill switch: 52×30 track, 24dp thumb, 22dp travel; colors 90ms / travel 140ms. */
@Composable
fun VaporSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
) {
    val interactionSource = rememberVaporInteractionSource()
    val accentIsLight = VaporColors.Primary.luminance() > 0.5f
    val trackColor by animateColorAsState(
        targetValue = if (checked) VaporColors.Primary else VaporColors.SurfaceContainerHighest,
        animationSpec = tween(durationMillis = VaporMotion.DurationPress, easing = LinearEasing),
        label = "vaporSwitchTrack",
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) {
            if (accentIsLight || VaporColors.isLight) VaporColors.OnPrimary else VaporColors.OnSurface
        } else {
            VaporColors.OnSurfaceVariant
        },
        animationSpec = tween(durationMillis = VaporMotion.DurationPress, easing = LinearEasing),
        label = "vaporSwitchThumb",
    )
    val thumbTravelPx = with(LocalDensity.current) { VaporSize.SwitchThumbTravel.toPx() }
    // 滑块位移走图层的 translationX（绘制阶段读取），不再逐帧 offset 改布局。
    val thumbOffset by animateFloatAsState(
        targetValue = if (checked) thumbTravelPx else 0f,
        animationSpec = tween(durationMillis = VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "vaporSwitchThumbOffset",
    )
    val checkAlpha by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = tween(durationMillis = 90, delayMillis = 50, easing = LinearEasing),
        label = "vaporSwitchCheckAlpha",
    )
    val checkScale by animateFloatAsState(
        targetValue = if (checked) 1f else 0.4f,
        animationSpec = tween(durationMillis = 160, delayMillis = 50, easing = VaporMotion.Decelerate),
        label = "vaporSwitchCheckScale",
    )
    Box(
        modifier = modifier
            .size(width = VaporSize.SwitchWidth, height = VaporSize.SwitchHeight)
            .alpha(if (enabled) 1f else 0.42f)
            .toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(VaporCorners.Pill)
                .background(trackColor),
        )
        Box(
            modifier = Modifier
                .offset(x = VaporSize.SwitchThumbInset, y = VaporSize.SwitchThumbInset)
                .size(VaporSize.SwitchThumbSize)
                .graphicsLayer { translationX = thumbOffset }
                .clip(VaporCorners.Pill)
                .background(thumbColor),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = VaporIcons.Check,
                contentDescription = null,
                modifier = Modifier
                    .size(12.dp)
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

enum class VaporButtonStyle { Primary, Ghost, Danger }

/** VaporUI primary / ghost / danger button: 48dp high, 12dp corners, subtle press scale. */
@Composable
fun VaporButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: VaporButtonStyle = VaporButtonStyle.Primary,
) {
    val interactionSource = rememberVaporInteractionSource()
    val background = when (style) {
        VaporButtonStyle.Primary -> VaporColors.Primary
        VaporButtonStyle.Ghost, VaporButtonStyle.Danger -> Color.Transparent
    }
    val contentColor = when (style) {
        VaporButtonStyle.Primary -> VaporColors.OnPrimary
        VaporButtonStyle.Ghost -> VaporColors.OnSurface
        VaporButtonStyle.Danger -> VaporColors.Error
    }
    val overlayColor = when (style) {
        VaporButtonStyle.Primary -> VaporColors.OnPrimary.copy(alpha = 0.14f)
        VaporButtonStyle.Ghost, VaporButtonStyle.Danger -> VaporColors.StateOverlayPress
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(VaporSize.ButtonHeight)
            .alpha(if (enabled) 1f else 0.42f)
            .then(Modifier.vaporPressScale(interactionSource, enabled))
            .clip(VaporCorners.Soft)
            .background(background)
            .then(
                if (style == VaporButtonStyle.Ghost) {
                    Modifier.border(1.dp, VaporColors.Outline, VaporCorners.Soft)
                } else {
                    Modifier
                },
            )
            .then(Modifier.vaporPressOverlay(interactionSource, enabled, color = overlayColor))
            .vaporClickable(interactionSource, enabled, onClick),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(text = text, style = VaporType.Button, color = contentColor)
    }
}

/** 40dp 文字按钮，按压叠加白色 12%。 */
@Composable
fun VaporTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isDanger: Boolean = false,
    /** 自定义文字颜色（如压在黑色背景上的识屏结果页）；为空时按 isDanger 走错误色 / 强调色。 */
    contentColor: Color? = null,
) {
    val interactionSource = rememberVaporInteractionSource()
    Box(
        modifier = modifier
            .height(VaporSize.TextButtonHeight)
            .alpha(if (enabled) 1f else 0.42f)
            .then(Modifier.vaporPressOverlay(interactionSource, enabled))
            .vaporClickable(interactionSource, enabled, onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.TextButton,
            color = contentColor ?: if (isDanger) VaporColors.Error else VaporColors.Primary,
            maxLines = 1,
        )
    }
}

/** VaporUI pill chip: selected uses the semantic foreground, unselected uses container surface. */
@Composable
fun VaporChip(
    text: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    accent: Boolean = false,
    icon: ImageVector? = null,
    small: Boolean = false,
    enabled: Boolean = true,
) {
    val interactionSource = rememberVaporInteractionSource()
    val background = when {
        selected -> VaporColors.SelectionFill
        else -> VaporColors.SurfaceContainer
    }
    val contentColor = when {
        selected -> VaporColors.OnSelectionFill
        accent -> VaporColors.Primary
        else -> VaporColors.OnSurfaceVariant
    }
    val textStyle = VaporType.Chip.copy(
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
    )
    Row(
        modifier = modifier
            .height(if (small) VaporSize.ChipSmallHeight else VaporSize.ChipHeight)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(VaporCorners.Pill)
            .background(background)
            .then(
                if (onClick != null) {
                    Modifier
                        .vaporPressOverlay(interactionSource, enabled)
                        .vaporClickable(interactionSource, enabled, onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = if (small) 9.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = contentColor,
            )
        }
        VaporText(
            text = text,
            style = textStyle,
            color = contentColor,
            maxLines = 1,
        )
    }
}

/** 分段页签选中高亮块的像素范围（相对页签容器左上角）。 */
private data class VaporTabPillBounds(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

/**
 * 分段标签：`seg` 44dp 等宽，`small` 30dp 带 2dp 内边距与底色。
 * 选中高亮块按页签实际宽度定位，切换时用短促缓动滑到新选中项，文字颜色同步渐变。
 */
@Composable
fun VaporSegmentedTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    small: Boolean = false,
    equalWidth: Boolean = true,
) {
    val height = if (small) VaporSize.SegmentedSmallHeight else VaporSize.SegmentedHeight
    val containerColor = if (small) VaporColors.ComposerSurface else VaporColors.SurfaceContainer
    val inset = if (small) 2.dp else 0.dp
    val gap = 2.dp
    val textStyle = if (small) {
        VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
    } else {
        VaporType.Chip.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold)
    }
    val activeIndex = if (selectedIndex in tabs.indices) selectedIndex else -1
    val density = LocalDensity.current
    val insetPx = with(density) { inset.toPx() }
    val gapPx = with(density) { gap.toPx() }
    val heightPx = with(density) { height.toPx() }
    // 每个页签的实测宽度：等宽由 weight 平分，非等宽按文字宽度；左边界按「内边距 + 前面各项宽度 + 间距」累加。
    val itemWidths = remember { mutableStateMapOf<Int, Int>() }
    var activeBounds: VaporTabPillBounds? = null
    run {
        var left = insetPx
        var previousMeasured = true
        tabs.forEachIndexed { index, _ ->
            val width = itemWidths[index]
            if (index == activeIndex) {
                activeBounds = if (previousMeasured && width != null) {
                    VaporTabPillBounds(left = left, top = insetPx, width = width.toFloat(), height = heightPx)
                } else {
                    null
                }
            }
            if (width == null) previousMeasured = false else left += width + gapPx
        }
    }
    // 高亮块位置动画：首帧直接吸附到选中项，之后切换时在页签之间平滑滑动（快速连点从当前位置继续）。
    val pillLeft = remember { Animatable(0f) }
    val pillWidth = remember { Animatable(0f) }
    var pillSettled by remember { mutableStateOf(false) }
    LaunchedEffect(activeIndex, activeBounds) {
        val bounds = activeBounds ?: return@LaunchedEffect
        if (!pillSettled) {
            pillLeft.snapTo(bounds.left)
            pillWidth.snapTo(bounds.width)
            pillSettled = true
        } else {
            coroutineScope {
                launch {
                    pillLeft.animateTo(
                        targetValue = bounds.left,
                        animationSpec = tween(durationMillis = VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
                    )
                }
                launch {
                    pillWidth.animateTo(
                        targetValue = bounds.width,
                        animationSpec = tween(durationMillis = VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
                    )
                }
            }
        }
    }
    Box(
        modifier = modifier
            .then(if (equalWidth) Modifier.fillMaxWidth() else Modifier)
            .clip(VaporCorners.Pill)
            .background(containerColor)
            .drawBehind {
                val bounds = activeBounds ?: return@drawBehind
                val left = if (pillSettled) pillLeft.value else bounds.left
                val width = if (pillSettled) pillWidth.value else bounds.width
                if (width <= 0f) return@drawBehind
                val radius = bounds.height / 2f
                drawRoundRect(
                    color = VaporColors.SelectionFill,
                    topLeft = Offset(left, bounds.top),
                    size = Size(width, bounds.height),
                    cornerRadius = CornerRadius(radius, radius),
                )
            }
            .padding(inset),
    ) {
        Row(
            modifier = Modifier.then(if (equalWidth) Modifier.fillMaxWidth() else Modifier),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            tabs.forEachIndexed { index, title ->
                val selected = index == activeIndex
                val interactionSource = rememberVaporInteractionSource()
                val textColor by animateColorAsState(
                    targetValue = if (selected) VaporColors.OnSelectionFill else VaporColors.OnSurfaceVariant,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                    label = "vaporSegmentedTabText",
                )
                Box(
                    modifier = Modifier
                        .onSizeChanged { itemWidths[index] = it.width }
                        .height(height)
                        .then(if (equalWidth) Modifier.weight(1f) else Modifier)
                        .clip(VaporCorners.Pill)
                        .then(
                            Modifier.vaporPressOverlay(
                                interactionSource = interactionSource,
                                color = if (selected) VaporColors.OnSelectionFill.copy(alpha = 0.08f) else VaporColors.StateOverlayPress,
                            ),
                        )
                        .vaporClickable(interactionSource, onClick = { onSelect(index) })
                        .padding(horizontal = if (equalWidth) 0.dp else 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    VaporText(
                        text = title,
                        style = textStyle,
                        color = textColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** VaporUI pill slider: 6dp track, 20dp circular thumb, token-driven colors, tap and drag. */
@Composable
fun VaporSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val thumbDiameterPx = with(LocalDensity.current) { VaporUI.Slider.ThumbSize.toPx() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(VaporUI.Slider.MinHeight)
            .alpha(if (enabled) 1f else 0.42f)
            .pointerInput(enabled, valueRange) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val width = size.width.toFloat().takeIf { it > 0f } ?: return@awaitEachGesture
                    val travel = (width - thumbDiameterPx).coerceAtLeast(1f)
                    fun update(x: Float) {
                        val f = ((x - thumbDiameterPx / 2f) / travel).coerceIn(0f, 1f)
                        currentOnValueChange(valueRange.start + f * span)
                    }
                    update(down.position.x)
                    down.consume()
                    drag(down.id) { change ->
                        update(change.position.x)
                        change.consume()
                    }
                    currentOnValueChangeFinished?.invoke()
                }
            }
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange)
                setProgress { target ->
                    currentOnValueChange(target.coerceIn(valueRange.start, valueRange.endInclusive))
                    true
                }
            }
            .drawBehind {
                val centerY = size.height / 2f
                val trackHeight = VaporUI.Slider.TrackHeight.toPx()
                val trackRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f)
                val thumbRadius = thumbDiameterPx / 2f
                val trackStart = thumbRadius
                val trackEnd = (size.width - thumbRadius).coerceAtLeast(trackStart + 1f)
                val trackSpan = trackEnd - trackStart
                val thumbX = trackStart + trackSpan * fraction
                drawRoundRect(
                    color = VaporColors.SurfaceContainerHighest,
                    topLeft = Offset(trackStart, centerY - trackHeight / 2f),
                    size = Size(trackSpan, trackHeight),
                    cornerRadius = trackRadius,
                )
                drawRoundRect(
                    color = VaporColors.Primary,
                    topLeft = Offset(trackStart, centerY - trackHeight / 2f),
                    size = Size((thumbX - trackStart).coerceAtLeast(0f), trackHeight),
                    cornerRadius = trackRadius,
                )
                drawCircle(
                    // 浅色模式拇指圆盘走强调色（与开关 / 分段页签同一套控件强调语言），中心点留白做对比；深色保持白盘 + 强调色圆点。
                    color = if (VaporColors.isLight) VaporColors.Primary else VaporColors.OnSurface,
                    radius = thumbRadius,
                    center = Offset(thumbX, centerY),
                )
                drawCircle(
                    color = if (VaporColors.isLight) VaporColors.OnPrimary else VaporColors.Primary,
                    radius = thumbRadius * 0.34f,
                    center = Offset(thumbX, centerY),
                )
            },
    )
}

/**
 * VaporUI 分档滑块：与 [VaporSlider] 同一条胶囊轨道 + 20dp 圆形拇指，但只停靠在 [stopCount] 个等距档位上。
 * 拖动时拇指跟手、靠近档位立即吸附并回馈触感；松手后弹回最近档位。
 * [labels] 非空时在轨道下方按档位位置排一行标签（首档左对齐、末档右对齐、中间居中），点标签也能直接跳档。
 */
@Composable
fun VaporStepSlider(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    stopCount: Int,
    modifier: Modifier = Modifier,
    labels: List<String> = emptyList(),
    enabled: Boolean = true,
    contentDescription: String? = null,
) {
    val sliderDescription = contentDescription
    val maxIndex = (stopCount - 1).coerceAtLeast(1)
    val maxIndexF = maxIndex.toFloat()
    val selected = selectedIndex.coerceIn(0, maxIndex)
    val latestOnSelect = rememberUpdatedState(onSelect)
    val latestSelected = rememberUpdatedState(selected)
    val haptics = LocalHapticFeedback.current
    val thumbDiameterPx = with(LocalDensity.current) { VaporUI.Slider.ThumbSize.toPx() }
    val position = remember(stopCount) { Animatable(selected.toFloat()) }
    val dragValue = remember(stopCount) { mutableFloatStateOf(selected.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // 外部档位变化（点标签 / 无障碍 / 设置被别处改写）时，把拇指平滑送回目标档位。
    LaunchedEffect(selected, stopCount) {
        if (!dragging) {
            dragValue.floatValue = selected.toFloat()
            if (position.value != selected.toFloat()) {
                position.animateTo(
                    targetValue = selected.toFloat(),
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
                )
            }
        }
    }

    val commit: (Int) -> Unit = remember {
        { index: Int ->
            val target = index.coerceIn(0, maxIndex)
            if (target != latestSelected.value) latestOnSelect.value(target)
        }
    }

    // 手势闭包只创建一次、不随重组更换实例：自己跟踪指针直到抬起，位置变化时按 x 落档。
    val sliderGesture = remember(maxIndex) {
        Modifier.pointerInput(maxIndex) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                val inset = thumbDiameterPx / 2f
                val usable = (size.width.toFloat() - inset * 2f).coerceAtLeast(1f)
                fun fractionAt(x: Float): Float = ((x - inset) / usable).coerceIn(0f, 1f)
                fun indexAt(x: Float): Int = (fractionAt(x) * maxIndex).roundToInt().coerceIn(0, maxIndex)

                dragging = true
                dragValue.floatValue = fractionAt(down.position.x) * maxIndex
                var completed = false
                try {
                    var last = indexAt(down.position.x)
                    if (last != latestSelected.value) {
                        commit(last)
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        dragValue.floatValue = fractionAt(change.position.x) * maxIndex
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        val index = indexAt(change.position.x)
                        if (index != last) {
                            last = index
                            commit(index)
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        change.consume()
                    }
                    val target = dragValue.floatValue.roundToInt().coerceIn(0, maxIndex)
                    commit(target)
                    completed = true
                    scope.launch {
                        position.snapTo(dragValue.floatValue)
                        dragging = false
                        position.animateTo(
                            targetValue = target.toFloat(),
                            animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
                        )
                    }
                } finally {
                    // 手势被系统打断时也要复位，否则滑块会停在两档之间。
                    if (!completed) dragging = false
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.42f),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(VaporUI.Slider.MinHeight)
                .then(if (enabled) sliderGesture else Modifier)
                .semantics {
                    if (sliderDescription != null) this.contentDescription = sliderDescription
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = selected.toFloat(),
                        range = 0f..maxIndexF,
                        steps = (maxIndex - 1).coerceAtLeast(0),
                    )
                    setProgress { targetValue ->
                        if (enabled) commit(targetValue.roundToInt())
                        true
                    }
                }
                .drawBehind {
                    val centerY = size.height / 2f
                    val trackHeight = VaporUI.Slider.TrackHeight.toPx()
                    val trackRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f)
                    val thumbRadius = thumbDiameterPx / 2f
                    val trackStart = thumbRadius
                    val trackEnd = (size.width - thumbRadius).coerceAtLeast(trackStart + 1f)
                    val trackSpan = trackEnd - trackStart
                    val current = if (dragging) dragValue.floatValue else position.value
                    val fraction = (current / maxIndexF).coerceIn(0f, 1f)
                    val thumbX = trackStart + trackSpan * fraction
                    drawRoundRect(
                        color = VaporColors.SurfaceContainerHighest,
                        topLeft = Offset(trackStart, centerY - trackHeight / 2f),
                        size = Size(trackSpan, trackHeight),
                        cornerRadius = trackRadius,
                    )
                    drawRoundRect(
                        color = VaporColors.Primary,
                        topLeft = Offset(trackStart, centerY - trackHeight / 2f),
                        size = Size((thumbX - trackStart).coerceAtLeast(0f), trackHeight),
                        cornerRadius = trackRadius,
                    )
                    // 档位刻度：轨道里的小竖条，已越过的走 OnPrimary、未越过的走 OnSurfaceVariant。
                    val tickWidth = 1.5.dp.toPx()
                    val tickHeight = trackHeight * 0.5f
                    for (i in 0..maxIndex) {
                        val tickX = trackStart + trackSpan * (i / maxIndexF)
                        val reached = tickX <= thumbX + 0.5f
                        drawRoundRect(
                            color = if (reached) {
                                VaporColors.OnPrimary.copy(alpha = 0.9f)
                            } else {
                                VaporColors.OnSurfaceVariant.copy(alpha = 0.55f)
                            },
                            topLeft = Offset(tickX - tickWidth / 2f, centerY - tickHeight / 2f),
                            size = Size(tickWidth, tickHeight),
                            cornerRadius = CornerRadius(tickWidth / 2f, tickWidth / 2f),
                        )
                    }
                    drawCircle(
                        // 拇指配色与 VaporSlider 一致：浅色模式走强调色盘 + 留白圆点；深色模式白盘 + 强调色圆点。
                        color = if (VaporColors.isLight) VaporColors.Primary else VaporColors.OnSurface,
                        radius = thumbRadius,
                        center = Offset(thumbX, centerY),
                    )
                    drawCircle(
                        color = if (VaporColors.isLight) VaporColors.OnPrimary else VaporColors.Primary,
                        radius = thumbRadius * 0.34f,
                        center = Offset(thumbX, centerY),
                    )
                },
        )
        if (labels.isNotEmpty()) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            ) {
                val labelWidth = maxWidth / labels.size
                val lastIndex = labels.lastIndex
                labels.forEachIndexed { i, label ->
                    val active = i == selected
                    val color by animateColorAsState(
                        targetValue = if (active) VaporColors.OnSurface else VaporColors.TextTertiary,
                        animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Standard),
                        label = "stepLabelColor$i",
                    )
                    val x = when (i) {
                        0 -> 0.dp
                        lastIndex -> (maxWidth - labelWidth).coerceAtLeast(0.dp)
                        else -> maxWidth * (i.toFloat() / lastIndex.coerceAtLeast(1)) - labelWidth / 2
                    }
                    val alignment = when (i) {
                        0 -> Alignment.CenterStart
                        lastIndex -> Alignment.CenterEnd
                        else -> Alignment.Center
                    }
                    val labelInteraction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .offset(x = x)
                            .width(labelWidth)
                            .then(
                                if (enabled) {
                                    Modifier.clickable(
                                        interactionSource = labelInteraction,
                                        indication = null,
                                    ) { commit(i) }
                                } else {
                                    Modifier
                                },
                            ),
                        contentAlignment = alignment,
                    ) {
                        VaporText(
                            text = label,
                            style = VaporType.Caption.copy(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = color,
                            // 档位多、标签长（如「仅显示阶段文本」）时允许折成两行，避免被窄列截断。
                            maxLines = 2,
                            softWrap = true,
                            textAlign = when (alignment) {
                                Alignment.CenterStart -> TextAlign.Start
                                Alignment.CenterEnd -> TextAlign.End
                                else -> TextAlign.Center
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 标准开关行：标题 + 52×28 开关，点击整行切换。 */
@Composable
fun VaporSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    VaporItem(
        modifier = modifier,
        onClick = if (enabled) ({ onCheckedChange(!checked) }) else null,
        enabled = enabled,
    ) {
        val itemColors = colors
        val metaModifier = Modifier.weight(1f)
        if (icon != null) {
            VaporLeadIcon(icon = icon, tint = VaporColors.IconAccent)
        }
        Column(modifier = metaModifier) {
            VaporText(
                text = title,
                style = VaporType.ItemHeadline,
                color = itemColors.content,
                maxLines = 2,
            )
        }
        VaporSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

/** VaporUI input: 48dp minimum height, 12dp corners, 1dp semantic border that turns primary on focus. */
@Composable
fun VaporTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    textStyle: TextStyle = VaporType.BodySmall.copy(color = VaporColors.OnSurface),
    placeholderStyle: TextStyle = VaporType.BodySmall.copy(color = VaporColors.Placeholder),
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    leadingIcon: ImageVector? = null,
    containerColor: Color = VaporColors.ComposerSurface,
    showBorder: Boolean = true,
    idleBorderColor: Color = VaporColors.Outline,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation =
        androidx.compose.ui.text.input.VisualTransformation.None,
) {
    var focused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = when {
            focused -> VaporColors.Primary
            showBorder -> idleBorderColor
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "vaporTextFieldBorder",
    )
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused },
        enabled = enabled,
        textStyle = textStyle,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        cursorBrush = SolidColor(VaporColors.Primary),
        visualTransformation = visualTransformation,
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(VaporCorners.Soft)
                    .background(containerColor)
                    .border(VaporUI.Input.BorderWidth, borderColor, VaporCorners.Soft)
                    .heightIn(min = VaporUI.Input.MinHeight)
                    .padding(horizontal = VaporUI.Input.PaddingHorizontal, vertical = VaporUI.Input.PaddingVertical),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (leadingIcon != null) {
                    VaporIcon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = VaporColors.OnSurfaceVariant,
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        VaporText(
                            text = placeholder,
                            style = placeholderStyle,
                            color = if (placeholderStyle.color != Color.Unspecified) placeholderStyle.color else VaporColors.Placeholder,
                            maxLines = maxLines,
                        )
                    }
                    innerTextField()
                }
            }
        },
    )
}

/** 42dp 搜索框：容器高底、无描边、20dp 前导图标。 */
@Composable
fun VaporSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    leadingIcon: ImageVector = VaporIcons.Search,
) {
    VaporTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        placeholder = placeholder,
        singleLine = true,
        textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp, color = VaporColors.OnSurface),
        placeholderStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp, color = VaporColors.Placeholder),
        leadingIcon = leadingIcon,
        containerColor = VaporColors.ComposerSurface,
        showBorder = false,
    )
}

/** VaporUI suggestion card: 12dp corners, container surface, press overlay + scale (no color inversion). */
@Composable
fun VaporSuggestTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = rememberVaporInteractionSource()
    val pressed by interactionSource.collectIsPressedAsState()
    val background by animateColorAsState(
        targetValue = if (pressed) VaporColors.SurfaceContainerHighest else VaporColors.Surface1,
        animationSpec = tween(durationMillis = VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "vaporSuggestBackground",
    )
    Column(
        modifier = modifier
            .heightIn(min = 96.dp)
            .then(Modifier.vaporPressScale(interactionSource))
            .clip(VaporCorners.Soft)
            .background(background)
            .then(Modifier.vaporPressOverlay(interactionSource))
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = VaporColors.OnSurfaceVariant,
        )
        Column(modifier = Modifier.padding(top = 10.dp)) {
            VaporText(
                text = title,
                style = VaporType.BodySmall.copy(
                    fontSize = 14.5.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.sp,
                ),
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
            VaporText(
                text = subtitle,
                modifier = Modifier.padding(top = 4.dp),
                style = VaporType.Caption.copy(letterSpacing = 0.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

/** VaporUI tool card: 12dp corners, neutral container, primary-tinted icon well, press overlay + scale. */
@Composable
fun VaporToolTile(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    val interactionSource = rememberVaporInteractionSource()
    val pressed by interactionSource.collectIsPressedAsState()
    val background by animateColorAsState(
        targetValue = if (pressed) VaporColors.SurfaceContainerHighest else VaporColors.Surface1,
        animationSpec = tween(durationMillis = VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "vaporToolTileBackground",
    )
    Column(
        modifier = modifier
            .heightIn(min = 88.dp)
            .then(Modifier.vaporPressScale(interactionSource))
            .clip(VaporCorners.Soft)
            .background(background)
            .then(Modifier.vaporPressOverlay(interactionSource))
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(VaporCorners.Soft)
                .background(VaporColors.PrimaryTint),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = VaporColors.Primary,
            )
        }
        Column(modifier = Modifier.padding(top = 10.dp)) {
            VaporText(
                text = title,
                style = VaporType.Body.copy(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
            if (subtitle != null) {
                VaporText(
                    text = subtitle,
                    modifier = Modifier.padding(top = 1.dp),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 2,
                )
            }
        }
    }
}

/** 空状态占位：标题 + 副标题 + 可选操作。 */
@Composable
fun VaporEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        VaporText(text = title, style = VaporType.ItemHeadline, textAlign = TextAlign.Center)
        if (subtitle != null) {
            VaporText(
                text = subtitle,
                modifier = Modifier.padding(top = 6.dp),
                style = VaporType.ItemSupporting,
                color = VaporColors.OnSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) {
            Box(modifier = Modifier.padding(top = 16.dp)) { action() }
        }
    }
}

/** 40dp 方块头像 / 徽标；默认主色底 + 深色字。 */
@Composable
fun VaporAvatarSquare(
    text: String,
    modifier: Modifier = Modifier,
    size: Dp = VaporSize.AvatarSize,
    background: Color = VaporColors.Primary,
    contentColor: Color = VaporColors.OnPrimary,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(VaporCorners.Soft)
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.Body.copy(
                fontSize = (size.value * 0.4f).sp,
                lineHeight = (size.value * 0.48f).sp,
                fontWeight = FontWeight.Bold,
            ),
            color = contentColor,
            maxLines = 1,
        )
    }
}

/** Vapor 加载指示：三段主色方块往返渐隐，带不确定进度语义。 */
@Composable
fun VaporLoadingIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    val transition = rememberInfiniteTransition(label = "vaporLoading")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 480, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "vaporLoadingPhase",
    )
    val gap = size * 0.12f
    val barHeight = size * 0.42f
    Row(
        modifier = modifier
            .size(width = size, height = barHeight)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate },
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { index ->
            val alpha = when (index) {
                1 -> 0.35f + 0.65f * phase
                else -> 1f - 0.65f * phase
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(VaporCorners.Pill)
                    .background(VaporColors.Primary.copy(alpha = alpha)),
            )
        }
    }
}
