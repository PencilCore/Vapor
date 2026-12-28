// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp as lerpFloat
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.ScrollState
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

/**
 * 嵌入分页（embedded = true）时，由外层合并页额外让出的顶部高度，例如「记忆与知识」页固定在其上的分段切换条。
 * VaporLazyPage / VaporScrollPage 会把这段高度叠加到嵌入内容的上边距里；非合并页默认 0.dp。
 */
val LocalEmbeddedTopExtra = staticCompositionLocalOf { 0.dp }

/**
 * 主界面三个分页只有「当前页」的返回键处理生效。
 * HorizontalPager 会预组合相邻分页（beyondViewportPageCount = 1），如果相邻分页的 BackHandler 一直启用，
 * 它会排在当前页回调之后、把系统返回键抢走（例如在「自动化」里打开经验卡详情后按返回，结果跳回会话页、详情退不掉）。
 */
val LocalHomeTabActive = compositionLocalOf { true }

/**
 * 二级页统一深色玻璃底：在壁纸上盖一层带渐变的 #111 磨砂（顶部更实、中部略透、底部回实），
 * 与主界面 / 侧边栏 / 聊天页的深底 + 玻璃卡片语言一致，壁纸只留下柔和氛围。
 */
fun Modifier.vaporGlassPageBackground(): Modifier = this.background(
    Brush.verticalGradient(
        0f to VaporColors.SurfaceOpaque.copy(alpha = 0.94f),
        0.35f to VaporColors.SurfaceOpaque.copy(alpha = 0.86f),
        0.70f to VaporColors.SurfaceOpaque.copy(alpha = 0.88f),
        1f to VaporColors.SurfaceOpaque.copy(alpha = 0.94f),
    ),
)

/** VaporUI icon button: 48dp hit target, 12dp press shape, state overlay, no ripple. */
@Composable
fun VaporIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = VaporColors.IconAccent,
    buttonSize: Dp = VaporSize.IconButtonSize,
    iconSize: Dp = VaporSize.IconSize,
) {
    val interactionSource = rememberVaporInteractionSource()
    Box(
        modifier = modifier
            .size(buttonSize)
            .clip(VaporCorners.Soft)
            .then(Modifier.vaporPressOverlay(interactionSource, enabled))
            .vaporClickable(interactionSource, enabled, onClick),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(iconSize),
            tint = if (enabled) tint else tint.copy(alpha = 0.38f),
        )
    }
}

/** 顶栏返回按钮（48×48）。 */
@Composable
fun VaporBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    VaporIconButton(
        icon = VaporIcons.Back,
        contentDescription = null,
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * 顶部半透明渐隐遮罩（类似底部）：屏幕顶端起近实底（不透明度 [VaporColors.TopBarScrimTop]），
 * 线性渐隐到顶栏底部 [VaporColors.TopBarScrimBottom]（浅色两者都更高，顶栏更实），
 * 再往下 [fadeOut] 归零。不做实色块，也不做真实模糊。
 * [barBottom] 为屏幕顶端到顶栏底部的距离（状态栏 + 顶栏）。
 */
@Composable
fun VaporTopScrim(
    barBottom: Dp,
    modifier: Modifier = Modifier,
    fadeOut: Dp = 12.dp,
    /** 强制实色（即使全局开启了模糊）：给不需要实时模糊的页面（如带动画的「我的 Vapor」）当顶栏底。 */
    solid: Boolean = false,
) {
    val total = barBottom + fadeOut
    val totalValue = total.value.coerceAtLeast(0.001f)
    val barBottomStop = (barBottom.value / totalValue).coerceIn(0f, 1f)
    val blurEnabled = VaporEffects.blurEnabled && !solid
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(if (blurEnabled) total else barBottom)
            .background(
                if (blurEnabled) {
                    Brush.verticalGradient(
                        0f to VaporColors.SurfaceOpaque.copy(alpha = VaporColors.TopBarScrimTop),
                        barBottomStop to VaporColors.SurfaceOpaque.copy(alpha = VaporColors.TopBarScrimBottom),
                        1f to Color.Transparent,
                    )
                } else {
                    SolidColor(VaporColors.SurfaceOpaque)
                }
            ),
    )
}

/**
 * 浅色模式二级页（非嵌入、实时模糊）的顶栏背景：在顶部模糊之上再叠一层与对话页顶栏背底同强度的
 * 底色渐变（顶端 [VaporColors.TopBarScrimTop] → 栏底 [VaporColors.TopBarScrimBottom] → 12dp 渐隐到透明）。
 * 浅色画布亮，滚过的深色正文 / 高亮控件从标题背后透出来很扎眼，需要这层遮罩；深色保持只模糊不叠底。
 */
@Composable
fun VaporLightTopScrim(barBottom: Dp, modifier: Modifier = Modifier) {
    if (!VaporColors.isLight) return
    val total = barBottom + 12.dp
    val barBottomStop = (barBottom.value / total.value.coerceAtLeast(0.001f)).coerceIn(0f, 0.999f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(total)
            .background(
                Brush.verticalGradient(
                    0f to VaporColors.SurfaceOpaque.copy(alpha = VaporColors.TopBarScrimTop),
                    barBottomStop to VaporColors.SurfaceOpaque.copy(alpha = VaporColors.TopBarScrimBottom),
                    1f to Color.Transparent,
                ),
            ),
    )
}

/**
 * 首页 56dp 顶栏：标题与副标题彻底左对齐、右侧操作。
 * 底色透明，栏区域的实底与下沿渐隐由 [VaporTopScrim] 提供（类似底部渐隐遮罩）。
 *
 * 传入 [onBack] 时左上角显示返回键（对话页用它退回会话列表主界面）。
 */
@Composable
fun VaporBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    scrolled: Boolean = false,
    onBack: (() -> Unit)? = null,
    /** 自定义左侧前导（主界面用它放 Vapor logo）；传了 [onBack] 时返回键优先。 */
    leading: (@Composable () -> Unit)? = null,
    /** 自定义标题内容（带切换动画的标题）；提供时替代默认的 [title] 文本。 */
    titleContent: (@Composable () -> Unit)? = null,
    /** 加在标题文字上的绘制修饰（例如主界面进入对话时隐藏原位标题、交给标题飞行层绘制）。 */
    titleModifier: Modifier = Modifier,
    /** 标题文字在 VaporBar 自身坐标系里的边界（屏幕稳定后与根容器坐标一致），用于共享标题元素飞行落点。 */
    onTitleBounds: ((Rect) -> Unit)? = null,
    /** 副标题可点（主界面点模型名直接弹模型选择器）：可点时在文字后带一个小下拉箭头。 */
    onSubtitleClick: (() -> Unit)? = null,
    /** 自定义副标题内容（带进出场动画的副标题）；提供时替代默认的 [subtitle] 文本。 */
    subtitleContent: (@Composable () -> Unit)? = null,
    /**
     * 居中浮在顶栏上的内容（人格选择器）：横向严格居中、垂直居中，自身无底色，直接浮在背景上。
     * 标题列的可排宽度按它实测宽度动态让位：标题/副标题在触及居中内容之前就被裁掉，不与它重叠；
     * 右侧操作区宽度变化（会话页图标更多）时同样自适应。
     */
    centerContent: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val coordsRef = remember { arrayOfNulls<LayoutCoordinates>(2) }
    val reportTitleBounds: () -> Unit = {
        val callback = onTitleBounds
        val bar = coordsRef[0]
        val titleCoords = coordsRef[1]
        if (callback != null && bar != null && titleCoords != null && bar.isAttached && titleCoords.isAttached) {
            callback(bar.localBoundingBoxOf(titleCoords, clipBounds = false))
        }
    }
    val hasLeading = onBack != null || leading != null
    // 状态栏算作顶栏的一部分：遮罩从屏幕最顶端铺起，滚动到顶栏下的正文不会从状态栏区域漏出。
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onTitleBounds != null) {
                    Modifier.onGloballyPositioned {
                        coordsRef[0] = it
                        reportTitleBounds()
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val barWidthPx = constraints.maxWidth
            val barPadDp = if (hasLeading) 6.dp else 8.dp
            var actionsWidthPx by remember { mutableIntStateOf(0) }
            var centerWidthPx by remember { mutableIntStateOf(0) }
            val density = LocalDensity.current
            // 标题列右侧留白：让标题列右沿停在「居中内容左沿 - 8dp」处。
            // 列宽 = 栏宽 - 左右内边距 - 前导 - 右侧操作；allowedTitle = 栏宽/2 - 居中宽/2 - gap - (内边距 + 前导 + 2dp)；
            // 化简得 endPad = 栏宽/2 - 内边距 - 操作宽 + 居中宽/2 + gap。
            val titleReserveEnd: Dp = if (centerContent != null) {
                val gapPx = with(density) { 8.dp.toPx() }
                val padPx = with(density) { barPadDp.toPx() }
                val px = barWidthPx / 2f - padPx - actionsWidthPx + centerWidthPx / 2f + gapPx
                with(density) { px.coerceAtLeast(0f).toDp() }
            } else {
                8.dp
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(VaporSize.BarHeight)
                    .padding(horizontal = barPadDp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    VaporBackButton(onClick = onBack)
                } else if (leading != null) {
                    leading()
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        // 外层 Row 已有 6dp（有前导时：返回键 48dp / 自定义前导 + 2dp），这里再给 2dp → 标题从 56dp 起排；
                        // 右侧最后一个 48dp 图标按钮自带 12dp 内边距，加上外层 8dp 后图标视觉右沿同样距屏幕 20dp。
                        .padding(
                            start = if (hasLeading) 2.dp else 12.dp,
                            end = titleReserveEnd,
                        ),
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (titleContent != null) {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                            titleContent()
                        }
                    } else {
                        VaporText(
                            text = title,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(titleModifier)
                                .then(
                                    if (onTitleBounds != null) {
                                        Modifier.onGloballyPositioned {
                                            coordsRef[1] = it
                                            reportTitleBounds()
                                        }
                                    } else {
                                        Modifier
                                    },
                                ),
                            style = VaporType.BarTitle,
                            maxLines = 1,
                            textAlign = TextAlign.Start,
                        )
                    }
                    if (subtitleContent != null) {
                        subtitleContent()
                    } else if (subtitle != null) {
                        if (onSubtitleClick != null) {
                            val subtitleInteraction = rememberVaporInteractionSource()
                            Row(
                                modifier = Modifier
                                    .clip(VaporCorners.Soft)
                                    .then(Modifier.vaporPressOverlay(subtitleInteraction))
                                    .vaporClickable(subtitleInteraction, onClick = onSubtitleClick)
                                    .padding(end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(1.dp),
                            ) {
                                VaporText(
                                    text = subtitle,
                                    modifier = Modifier.weight(1f, fill = false),
                                    style = VaporType.BarSubtitle,
                                    color = VaporColors.OnSurfaceVariant,
                                    maxLines = 1,
                                    textAlign = TextAlign.Start,
                                )
                                VaporIcon(
                                    imageVector = Icons.Outlined.KeyboardArrowDown,
                                    contentDescription = VaporI18n.localize("切换模型"),
                                    modifier = Modifier.size(14.dp),
                                    tint = VaporColors.OnSurfaceVariant,
                                )
                            }
                        } else {
                            VaporText(
                                text = subtitle,
                                modifier = Modifier.fillMaxWidth(),
                                style = VaporType.BarSubtitle,
                                color = VaporColors.OnSurfaceVariant,
                                maxLines = 1,
                                textAlign = TextAlign.Start,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.onSizeChanged { actionsWidthPx = it.width },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    content = actions,
                )
            }
                if (centerContent != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .onSizeChanged { centerWidthPx = it.width },
                        contentAlignment = Alignment.Center,
                    ) {
                        centerContent()
                    }
                }
            }
        }
        // 顶栏下沿由 VaporTopScrim 渐隐到透明，不再叠实底色。
    }
}

/** 二级页 64dp 顶栏：返回 + 24sp 标题 + 操作。底色透明，由 [VaporTopScrim] 提供实底与下沿渐隐。 */
@Composable
fun VaporSubBar(
    title: String,
    modifier: Modifier = Modifier,
    scrolled: Boolean = false,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(VaporSize.SubBarHeight)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            VaporBackButton(onClick = onBack)
        }
        VaporText(
            text = title,
            modifier = Modifier
                .weight(1f)
                .padding(start = if (onBack == null) 10.dp else 2.dp),
            style = VaporType.PageTitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            content = actions,
        )
    }
}

/**
 * 设置页大标题栏：展开 112dp（34sp 标题贴底），滚动后收成 64dp（24sp 标题居中）。
 *
 * 收起不再是「两套布局硬切」：高度、字号、标题行位置共用同一条缓动曲线 [collapse] 连续插值，
 * 标题始终是一个文本节点，从「左下 16dp、底对齐」平滑滑到「返回键右侧 56dp、栏内垂直居中」；
 * 返回键固定左上（8dp → 6dp），操作按钮与标题同一行、垂直中心同步上移，所以收起全程不跳位。
 */
@Composable
fun VaporLargeAppBar(
    title: String,
    collapsed: Boolean,
    modifier: Modifier = Modifier,
    scrolled: Boolean = false,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val collapse by animateFloatAsState(
        targetValue = if (collapsed) 1f else 0f,
        animationSpec = tween(durationMillis = VaporMotion.DurationPage, easing = VaporMotion.EmphDecelerate),
        label = "vaporLargeBarCollapse",
    )
    val barHeight = lerp(VaporSize.LargeBarHeight, VaporSize.LargeBarCollapsedHeight, collapse)
    val titleSizeSp = lerpFloat(34f, 24f, collapse)
    val titleLineSp = lerpFloat(42f, 30f, collapse)
    // 展开态：标题与 48dp 操作按钮位于底部一行（行底距栏底 6dp，行高 48dp）→ 行中心 y = 112 - 6 - 24 = 82dp；
    // 收起态：行中心 = 64 / 2 = 32dp。两者之间连续插值，整行随栏高一起移动。
    val rowCenterY = lerp(VaporSize.LargeBarHeight - 30.dp, VaporSize.LargeBarCollapsedHeight / 2, collapse)
    // 横向：展开贴内容边线，与聊天页标题 / 正文 / 输入框同一条 20dp 对齐线；收起时越过 48dp 返回键（6dp 边距 + 48dp + 2dp 间距 = 56dp）。
    val titleStart = if (onBack != null) lerp(VaporSize.ChatPadding, 56.dp, collapse) else VaporSize.ChatPadding
    val rowEnd = lerp(8.dp, 6.dp, collapse)
    val backStart = lerp(8.dp, 6.dp, collapse)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight)
            .clipToBounds(),
    ) {
        if (onBack != null) {
            VaporBackButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = backStart, top = 8.dp),
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .graphicsLayer {
                    translationY = (rowCenterY - barHeight / 2).toPx()
                }
                .fillMaxWidth()
                .padding(start = titleStart, end = rowEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporText(
                text = title,
                modifier = Modifier.weight(1f),
                style = VaporType.LargeHeadline.copy(fontSize = titleSizeSp.sp, lineHeight = titleLineSp.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                content = actions,
            )
        }
    }
}

/** 把列表 / 滚动容器在窗口中的位置与高度同步给子级幽灵图标视差。 */
private fun Modifier.vaporParallaxViewport(state: VaporParallaxState): Modifier = onGloballyPositioned { coordinates ->
    val top = coordinates.positionInWindow().y
    val height = coordinates.size.height.toFloat()
    if (state.viewportTop != top || state.viewportHeight != height) {
        state.viewportTop = top
        state.viewportHeight = height
    }
}

/**
 * 设置页统一内容边距：横向与聊天页一致（[VaporSize.ChatPadding]），
 * 纵向沿用大标题页 / 二级页顶栏留白与页面底部留白。
 */
fun vaporSettingsContentPadding(largeTitle: Boolean = false): PaddingValues = PaddingValues(
    start = VaporSize.ChatPadding,
    end = VaporSize.ChatPadding,
    top = if (largeTitle) VaporSize.LargeBarHeight else VaporSize.SubBarHeight + VaporSize.SubBarContentInset,
    bottom = VaporSize.PageBottomPadding,
)

/**
 * 懒加载列表页脚手架：顶栏悬浮在列表之上，列表顶部留白与顶栏等高，滚动后顶栏换底色（大标题栏同时收起）。
 * 内容边距对齐原型 `.sp-scroll`（48px 顶部内边距叠在 64px 收起的顶栏下 = 112px）与 `.scroll.under64`（64+8=72px，底部 40px）。
 */
@Composable
fun VaporLazyPage(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    largeTitle: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(
        start = VaporSize.ContentPadding,
        end = VaporSize.ContentPadding,
        top = if (largeTitle) VaporSize.LargeBarHeight else VaporSize.SubBarHeight + VaporSize.SubBarContentInset,
        bottom = VaporSize.PageBottomPadding,
    ),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    /** 嵌入主界面分页：不画自己的实色背景和顶栏、也不叠状态栏内边距，由外层固定顶栏 + 壁纸模糊承载，观感与主界面一致。 */
    embedded: Boolean = false,
    embeddedBottomPadding: Dp = 0.dp,
    /** 嵌入模式下底部是否为首页 Dock 预留空间；设置页内嵌 Tab 时传 false，避免底部多出一大块空白。 */
    embeddedReserveDock: Boolean = true,
    /**
     * 顶栏是否挂实时模糊（vaporEdgeBlur）。默认 true；页面里有持续逐帧重绘的动画（如「我的 Vapor」的 Logo）时传 false，
     * 改用实色顶栏底：否则整块列表图层挂着 RenderEffect，每帧重绘都会触发整屏 6 趟模糊着色器，帧率被明显拖垮。
     */
    topBarBlur: Boolean = true,
    /**
     * 覆盖页面底色：传非空时铺这块不透明实色，并跳过顶部实时模糊，改用同色实底渐变带承托顶栏。
     * 用于需要与所在环境同色底的二级页（如 Linux 文件页与终端同底色），避免壁纸 / 半透明画布混入。
     */
    backgroundColor: Color? = null,
    /** 主界面分页：右下角显示「到顶部」悬浮按钮（列表滚离顶部后淡入，点按平滑滚回顶部）。 */
    showToTop: Boolean = false,
    /** 主界面分页：左下角「从这里选择到…」悬浮按钮的状态宿主（null = 不显示）；页面内容在 SideEffect 里写入当前状态。 */
    rangeSelectHost: VaporRangeSelectHost? = null,
    content: LazyListScope.() -> Unit,
) {
    val scrolled by remember(listState, largeTitle) {
        derivedStateOf {
            val threshold = if (largeTitle) {
                VaporSize.LargeBarCollapseThreshold
            } else {
                VaporSize.BarScrollThreshold
            }
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > threshold
        }
    }
    val collapse by animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        animationSpec = tween(durationMillis = VaporMotion.DurationPage, easing = VaporMotion.EmphDecelerate),
        label = "lazyPageBarCollapse",
    )
    val barHeight = if (largeTitle) {
        lerp(VaporSize.LargeBarHeight, VaporSize.LargeBarCollapsedHeight, collapse)
    } else {
        VaporSize.SubBarHeight
    }
    val parallaxState = remember(listState) {
        VaporParallaxState().apply {
            scrollSignal = {
                listState.firstVisibleItemIndex.toLong() * 1_000_000L +
                    listState.firstVisibleItemScrollOffset.toLong()
            }
        }
    }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val statusBarHeightDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    // 顶栏底边到屏幕顶的距离（含状态栏）：顶部模糊在这条线以上保持满强度，再向下渐隐一段。
    val barBottomDp = statusBarHeightDp + barHeight
    // 列表顶部留白在原有栏高之上再让出状态栏高度：正文可以滚进状态栏区域，由同一条顶部模糊带一起虚化。
    val navigationBarHeightDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
    val dockReserveDp = if (embeddedReserveDock) 96.dp else 0.dp
    val cornerScope = rememberCoroutineScope()
    val insetPadding = if (embedded) {
        PaddingValues(
            start = contentPadding.calculateStartPadding(layoutDirection),
            top = statusBarHeightDp + VaporSize.BarHeight + 12.dp + LocalEmbeddedTopExtra.current,
            end = contentPadding.calculateEndPadding(layoutDirection),
            bottom = navigationBarHeightDp + dockReserveDp + 16.dp + embeddedBottomPadding,
        )
    } else {
        PaddingValues(
            start = contentPadding.calculateStartPadding(layoutDirection),
            top = contentPadding.calculateTopPadding() + statusBarHeightDp,
            end = contentPadding.calculateEndPadding(layoutDirection),
            bottom = contentPadding.calculateBottomPadding(),
        )
    }
    // 嵌入分页的顶部模糊与对话页 / 二级页走同一条曲线（状态栏 + 56dp 顶栏 + 12dp 渐隐），不再随收起改变。
    val solidBackground = backgroundColor
    Box(
        modifier = modifier
            .fillMaxSize()
            .then(if (embedded) Modifier else Modifier.background(solidBackground ?: VaporColors.Surface)),
    ) {
        CompositionLocalProvider(LocalVaporParallaxState provides parallaxState) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    // 顶部真实模糊：嵌入分页与二级页统一走同一条曲线（状态栏 + 顶栏 + 12dp 渐隐）。
                    .then(
                        if (embedded) {
                            // 嵌入分页与对话页 / 二级页同一条顶部模糊曲线：从屏幕顶端满强度起，
                            // smoothstep 一路化开到栏底以下 12dp 归零，不再单独把整条顶栏铺成满强度实心区。
                            Modifier.vaporEdgeBlur(
                                topExtent = statusBarHeightDp + VaporSize.BarHeight + 12.dp,
                                bottomExtent = navigationBarHeightDp + dockReserveDp + 24.dp + embeddedBottomPadding,
                                topRadius = VaporSize.EdgeBlurRadius,
                                bottomRadius = VaporSize.EdgeBlurRadius,
                                topMaxAlpha = 0f,
                                bottomMaxAlpha = 0f,
                            )
                        } else if (solidBackground != null) {
                            // 实色页面：背景本身已经是整块不透明色，不需要再对纯色做模糊。
                            Modifier
                        } else if (topBarBlur) {
                            // 非嵌入页（设置等二级页）与聊天页同一套顶部模糊：
                            // 从屏幕顶端满强度起，一条 smoothstep 曲线一路化开到栏底以下 12dp 归零；
                            // 不铺满强度实心区、不叠深色磨砂底，观感与对话页一致。
                            Modifier.vaporEdgeBlur(
                                topExtent = barBottomDp + 12.dp,
                                topRadius = VaporSize.EdgeBlurRadius,
                                topMaxAlpha = 0f,
                            )
                        } else {
                            // 页面自带持续动画：不挂 RenderEffect（否则每帧重绘都要整屏重跑模糊），改用下方实色顶栏底。
                            Modifier
                        },
                    )
                    .vaporParallaxViewport(parallaxState),
                contentPadding = insetPadding,
                verticalArrangement = verticalArrangement,
                content = content,
            )
            if (!embedded && solidBackground != null) {
                // 实色页面（如 Linux 文件页）：顶栏铺同色实底并在栏底以下 12dp 渐隐到透明，滚动正文不会压在标题下面。
                val fade = 12.dp
                val total = barBottomDp + fade
                val solidStop = (barBottomDp.value / total.value.coerceAtLeast(0.001f)).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .height(total)
                        .background(
                            Brush.verticalGradient(
                                0f to solidBackground,
                                solidStop to solidBackground,
                                1f to Color.Transparent,
                            ),
                        ),
                )
            } else {
                // 浅色模式：顶栏在模糊之上再叠一层与对话页同强度的背景遮罩（深色保持只模糊不叠底）。
                if (!embedded && topBarBlur && VaporEffects.blurEnabled) {
                    VaporLightTopScrim(barBottom = barBottomDp, modifier = Modifier.align(Alignment.TopStart))
                }
                // 关闭实时模糊（或该页不挂模糊）时退化成实色顶栏底，避免滚动正文直接压在标题下面。
                if (!embedded && (!VaporEffects.blurEnabled || !topBarBlur)) {
                    VaporTopScrim(
                        barBottom = barBottomDp,
                        modifier = Modifier.align(Alignment.TopStart),
                        solid = !topBarBlur,
                    )
                }
            }
            if (embedded) {
                // 嵌入主界面时不画自己的顶栏，标题由主界面固定顶栏承载。
            } else if (largeTitle) {
                VaporLargeAppBar(
                    title = title,
                    collapsed = scrolled,
                    modifier = Modifier.align(Alignment.TopStart).padding(top = statusBarHeightDp),
                    onBack = onBack,
                    actions = actions,
                )
            } else {
                VaporSubBar(
                    title = title,
                    modifier = Modifier.align(Alignment.TopStart).padding(top = statusBarHeightDp),
                    scrolled = scrolled,
                    onBack = onBack,
                    actions = actions,
                )
            }
        }
        if (showToTop || rangeSelectHost != null) {
            // 底部两角悬浮按钮：嵌在主界面分页里时落在底栏上方的留白带里（与列表底部留白不重叠）；
            // 独立页面 / 双栏右栏没有底栏，直接贴系统导航栏上方。
            val cornerBottomInset = if (embedded) {
                navigationBarHeightDp + (if (embeddedReserveDock) 72.dp else 12.dp)
            } else {
                navigationBarHeightDp + 12.dp
            }
            VaporCornerActions(
                toTopVisible = showToTop && scrolled,
                onToTop = {
                    cornerScope.launch { listState.animateScrollToItem(0) }
                },
                bottomInset = cornerBottomInset,
                rangeSelect = rangeSelectHost?.state,
            )
        }
    }
}

/** 普通滚动 Column 版本的页面脚手架。 */
@Composable
fun VaporScrollPage(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    largeTitle: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    scrollState: ScrollState = rememberScrollState(),
    contentPadding: PaddingValues = PaddingValues(
        start = VaporSize.ContentPadding,
        end = VaporSize.ContentPadding,
        top = if (largeTitle) VaporSize.LargeBarHeight else VaporSize.SubBarHeight + VaporSize.SubBarContentInset,
        bottom = VaporSize.PageBottomPadding,
    ),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    /** 嵌入主界面分页：透明背景、无自带顶栏，只模糊外层固定顶栏。 */
    embedded: Boolean = false,
    embeddedBottomPadding: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrolled by remember(scrollState, largeTitle) {
        derivedStateOf {
            val threshold = if (largeTitle) {
                VaporSize.LargeBarCollapseThreshold
            } else {
                VaporSize.BarScrollThreshold
            }
            scrollState.value > threshold
        }
    }
    val collapse by animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        animationSpec = tween(durationMillis = VaporMotion.DurationPage, easing = VaporMotion.EmphDecelerate),
        label = "scrollPageBarCollapse",
    )
    val barHeight = if (largeTitle) {
        lerp(VaporSize.LargeBarHeight, VaporSize.LargeBarCollapsedHeight, collapse)
    } else {
        VaporSize.SubBarHeight
    }
    val parallaxState = remember(scrollState) {
        VaporParallaxState().apply {
            scrollSignal = { scrollState.value.toLong() }
        }
    }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val statusBarHeightDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    val navigationBarHeightDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
    val dockReserveDp = 96.dp
    val barBottomDp = statusBarHeightDp + barHeight
    val insetPadding = if (embedded) {
        PaddingValues(
            start = contentPadding.calculateStartPadding(layoutDirection),
            top = statusBarHeightDp + VaporSize.BarHeight + 12.dp + LocalEmbeddedTopExtra.current,
            end = contentPadding.calculateEndPadding(layoutDirection),
            bottom = navigationBarHeightDp + dockReserveDp + 16.dp + embeddedBottomPadding,
        )
    } else {
        PaddingValues(
            start = contentPadding.calculateStartPadding(layoutDirection),
            top = contentPadding.calculateTopPadding() + statusBarHeightDp,
            end = contentPadding.calculateEndPadding(layoutDirection),
            bottom = contentPadding.calculateBottomPadding(),
        )
    }
    // 同 VaporLazyPage：嵌入分页与对话页 / 二级页共用同一条顶部模糊曲线，不再随收起改变。
    Box(
        modifier = modifier
            .fillMaxSize()
            .then(if (embedded) Modifier else Modifier.background(VaporColors.Surface)),
    ) {
        CompositionLocalProvider(LocalVaporParallaxState provides parallaxState) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // 顶部真实模糊：嵌入分页与二级页统一走同一条曲线（状态栏 + 顶栏 + 12dp 渐隐）。
                    .then(
                        if (embedded) {
                            // 同 VaporLazyPage 嵌入分页：与对话页一致的顶部模糊曲线（无实心区）。
                            Modifier.vaporEdgeBlur(
                                topExtent = statusBarHeightDp + VaporSize.BarHeight + 12.dp,
                                bottomExtent = navigationBarHeightDp + dockReserveDp + 24.dp + embeddedBottomPadding,
                                topRadius = VaporSize.EdgeBlurRadius,
                                bottomRadius = VaporSize.EdgeBlurRadius,
                                topMaxAlpha = 0f,
                                bottomMaxAlpha = 0f,
                            )
                        } else {
                            // 同 VaporLazyPage 非嵌入页：与聊天页一致的顶部模糊曲线（无实心区、无深色底）。
                            Modifier.vaporEdgeBlur(
                                topExtent = barBottomDp + 12.dp,
                                topRadius = VaporSize.EdgeBlurRadius,
                                topMaxAlpha = 0f,
                            )
                        },
                    )
                    .vaporParallaxViewport(parallaxState)
                    .verticalScroll(scrollState)
                    .padding(insetPadding),
                verticalArrangement = verticalArrangement,
                content = content,
            )
            // 浅色模式：顶栏在模糊之上再叠一层与对话页同强度的背景遮罩（深色保持只模糊不叠底）。
            if (!embedded && VaporEffects.blurEnabled) {
                VaporLightTopScrim(barBottom = barBottomDp, modifier = Modifier.align(Alignment.TopStart))
            }
            // 关闭实时模糊时退化成实色顶栏底，避免滚动正文直接压在标题下面。
            if (!embedded && !VaporEffects.blurEnabled) {
                VaporTopScrim(
                    barBottom = barBottomDp,
                    modifier = Modifier.align(Alignment.TopStart),
                )
            }
            if (embedded) {
                // 嵌入主界面时不画自己的顶栏，标题由主界面固定顶栏承载。
            } else if (largeTitle) {
                VaporLargeAppBar(
                    title = title,
                    collapsed = scrolled,
                    modifier = Modifier.align(Alignment.TopStart).padding(top = statusBarHeightDp),
                    onBack = onBack,
                    actions = actions,
                )
            } else {
                VaporSubBar(
                    title = title,
                    modifier = Modifier.align(Alignment.TopStart).padding(top = statusBarHeightDp),
                    scrolled = scrolled,
                    onBack = onBack,
                    actions = actions,
                )
            }
        }
    }
}

/** 页面底部留白。 */
@Composable
fun VaporPageBottomSpacer(modifier: Modifier = Modifier) {
    Spacer(modifier = modifier.height(24.dp))
}
