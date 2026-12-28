// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import studio.unl.vapor.ui.components.GlassBackdropRequest
import studio.unl.vapor.ui.components.LocalVaporSheetController
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporSolidIcons
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporPressScale
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.automation.ExperienceBank
import studio.unl.vapor.work.toolDisplayName

/** 绿色开关强调色：开关打开后的轨道、图标与文字共用同一支绿色。 */
private val OptionLeafGreen: Color
    get() = VaporColors.LeafGreen
private val OptionLeafGreenTrack: Color
    get() = VaporColors.LeafGreenTrack

private val ChatOptionLabelStyle = VaporType.BodySmall.copy(
    fontSize = 14.sp,
    lineHeight = 18.sp,
    fontWeight = FontWeight.Medium,
)

private val ChatOptionStatusStyle = VaporType.Caption.copy(
    fontSize = 12.sp,
    lineHeight = 16.sp,
)
private val ChatOptionQuickLabelStyle = VaporType.BodySmall.copy(
    fontSize = 13.sp,
    lineHeight = 18.sp,
    fontWeight = FontWeight.Medium,
)

// 面板宽 288dp：一行放得下「图标底砖 + 名称 + 状态摘要 + 箭头」，右沿对齐聊天输入框（窗口右缘内缩 ChatBarPadding）。
private val ChatOptionPanelWidth = 288.dp
/** 面板顶部「设置」快捷按钮高度与图标尺寸。 */
private val ChatOptionQuickButtonHeight = 36.dp
private val ChatOptionQuickIconSize = 15.dp
/** 顶部「设置」按钮左右内边距：单独靠右摆放，不再左右撑满整行。 */
private val ChatOptionQuickButtonPadding = 18.dp
/** 能力入口行高（28dp 图标底砖 + 上下各 7dp 呼吸）。 */
private val ChatOptionCapabilityRowHeight = 42.dp
/** 能力入口左侧图标底砖与实心图标尺寸：比旧版 34dp 底砖更轻，把空间让给名称和状态摘要。 */
private val ChatOptionLeadTileSize = 28.dp
private val ChatOptionLeadIconSize = 16.dp
/** 状态摘要单行最大宽度：像「已开启 · 倾向虚拟屏」这样的长状态也不会挤掉左侧名称。 */
private val ChatOptionStatusMaxWidth = 118.dp
private val ChatOptionChevronSize = 14.dp
/** 底部「对话模式」行高（与 34dp 胶囊垂直居中）。 */
private val ChatOptionModeRowHeight = 40.dp
/** 底部弹层等旧控件复用的图标底砖边长与图标尺寸。 */
private val ChatOptionTileSize = 34.dp
private val ChatOptionIconSize = 20.dp
private val IntroOptionButtonSize = 44.dp
/** 新对话页正中央「人格」按钮：比两侧快捷按钮略大一点，图标同步放大。 */
private val IntroCenterButtonSize = 54.dp
private val IntroCenterIconSize = 28.dp
/** 新对话页快捷按钮上方的 任务 / 聊天 切换胶囊：容器高、内边距、单段宽度与到按钮行的间距。 */
private val IntroModeCapsuleHeight = 34.dp
private val IntroModeCapsuleInset = 2.dp
private val IntroModeCapsuleSegmentWidth = 64.dp
private val IntroModeCapsuleGap = 8.dp
private val IntroModeCapsuleLabelStyle = VaporType.BodySmall.copy(
    fontSize = 13.sp,
    lineHeight = 16.sp,
    fontWeight = FontWeight.SemiBold,
)

/**
 * 右上角多选项入口（三条横线图标，菜单展开时旋转 180° 并染主题色）：
 * - 正式对话页：折叠成按钮，点开后下拉显示；
 * 面板自上而下：顶部靠右的「设置」快捷按钮 → 「对话能力」分组（网络搜索 / 屏幕（聊天模式下隐藏）/ 人格 /
 * 工具能力 / 经验库（聊天模式下隐藏）/ 库，每行右侧带状态摘要）→ 推测三个问题（仅对话页）→
 * 跟随朗读（仅对话页）→ 底部「对话模式」行（任务 / 聊天 双段胶囊，可直接切换当前会话的对话模式）。
 * [openAbove] 为 true 时面板改在按钮正上方展开（入口位于页面下方时用）；
 * [alignRightToComposer] 为 true 时下拉面板右沿与聊天输入框卡片右沿对齐（而不是与按钮右沿对齐）。
 */
@Composable
internal fun ChatOptionsMenu(
    viewModel: ChatViewModel,
    onOpenSettings: () -> Unit,
    forNextConversation: Boolean = false,
    initiallyOpen: Boolean = false,
    openAbove: Boolean = false,
    alignRightToComposer: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember(initiallyOpen, forNextConversation) { mutableStateOf(initiallyOpen) }
    var personaMenuOpen by remember { mutableStateOf(false) }
    var searchMenuOpen by remember { mutableStateOf(false) }
    var screenMenuOpen by remember { mutableStateOf(false) }
    var toolsPage by remember { mutableStateOf<ToolsQuickPage?>(null) }
    val triggerTint by animateColorAsState(
        targetValue = if (menuOpen) VaporColors.Primary else VaporColors.IconAccent,
        animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
        label = "chatOptionsTriggerTint",
    )
    val triggerRotation by animateFloatAsState(
        targetValue = if (menuOpen) 180f else 0f,
        animationSpec = tween(durationMillis = 260, easing = VaporMotion.Standard),
        label = "chatOptionsTriggerRotation",
    )
    Box(modifier = modifier) {
        VaporIconButton(
            icon = VaporSolidIcons.Menu,
            contentDescription = VaporI18n.localize("人格、对话模式与设置"),
            onClick = { menuOpen = !menuOpen },
            modifier = Modifier.graphicsLayer { rotationZ = triggerRotation },
            tint = triggerTint,
        )
        // 顶栏下沿（状态栏 + 56dp 顶栏）：面板顶部固定落在顶栏之下，不再压住标题栏。
        val density = LocalDensity.current
        val topBarBottomPx = WindowInsets.statusBars.getTop(density) +
            with(density) { VaporSize.BarHeight.roundToPx() }
        ChatOptionsDropdown(
            visible = menuOpen,
            viewModel = viewModel,
            forNextConversation = forNextConversation,
            modal = !initiallyOpen,
            openAbove = openAbove,
            alignRightToComposer = alignRightToComposer,
            minTopPx = topBarBottomPx,
            onDismiss = { menuOpen = false },
            onPersonaClick = {
                // 新对话页的浮动面板保持展开，人格菜单直接叠在它上方；正式对话页先收起下拉再弹人格列表。
                if (!initiallyOpen) menuOpen = false
                personaMenuOpen = true
            },
            onWebSearchClick = {
                menuOpen = false
                searchMenuOpen = true
            },
            onScreenClick = {
                menuOpen = false
                screenMenuOpen = true
            },
            onToolsClick = { page ->
                menuOpen = false
                toolsPage = page
            },
            onOpenSettings = {
                menuOpen = false
                onOpenSettings()
            },
        )
        // 人格列表独立于多选下拉弹出（不嵌套 Popup），右对齐到多选按钮下方（openAbove 时在按钮上方展开）。
        // 新对话页的浮动面板在人格菜单收起后自动恢复展开；正式对话页保持收起。
        PersonaMenuHost(
            viewModel = viewModel,
            forNextConversation = forNextConversation,
            visible = personaMenuOpen,
            onDismiss = {
                personaMenuOpen = false
                if (initiallyOpen) menuOpen = true
            },
            alignRight = !openAbove,
            openAbove = openAbove,
        )
        // 对话页右上角菜单里的 网络搜索 / 屏幕 / 工具能力 / 经验库 / 库 入口：收起下拉后弹出与新建对话页一致的底部二级菜单。
        WebSearchQuickMenu(
            viewModel = viewModel,
            visible = searchMenuOpen,
            onDismiss = { searchMenuOpen = false },
            onOpenSettings = onOpenSettings,
        )
        ScreenQuickMenu(
            viewModel = viewModel,
            visible = screenMenuOpen,
            onDismiss = { screenMenuOpen = false },
            onOpenSettings = onOpenSettings,
        )
        ToolsQuickMenu(
            viewModel = viewModel,
            page = toolsPage,
            onDismiss = { toolsPage = null },
        )
    }
}

/**
 * 新对话页（主页面）的快捷按钮，居中浮在 Vapor Logo 正上方：
 * 网络搜索 / 屏幕（仅任务模式）/ 人格（放大突出）/ 工具能力 / 经验库（仅任务模式）/ 库——
 * 原「工具」入口拆成三枚独立按钮并入这一排，点击直接打开对应二级窗口的底部弹层。
 * 按钮行正上方还有一枚 任务 / 聊天 模式切换胶囊，点一下直接换模式；
 * 只在任务模式出现的按钮（屏幕 / 经验库）随模式切换用折叠 + 缩放 + 淡入淡出动画进出，其余按钮平滑让位。
 * 按钮同一热区、同一图标大小与按下反馈；设置齿轮不在这里，放在页面顶栏右上角；
 * 首屏退场时整块按 [exitProgress] 晚一步淡出并轻轻上移。
 */
@Composable
internal fun IntroOptionsMenu(
    viewModel: ChatViewModel,
    onOpenSettings: () -> Unit,
    /** 首屏退场进度读取器（0→1）；非过渡期间传 null。进度在绘制 / 图层阶段读取，不触发重组。 */
    exitProgress: (() -> Float)? = null,
    modifier: Modifier = Modifier,
) {
    var personaMenuOpen by remember { mutableStateOf(false) }
    var searchMenuOpen by remember { mutableStateOf(false) }
    var screenMenuOpen by remember { mutableStateOf(false) }
    var toolsPage by remember { mutableStateOf<ToolsQuickPage?>(null) }
    val activePersona = viewModel.findPersonaById(viewModel.pendingPersonaId)
    val chatOnly = viewModel.activeChatOnly
    Box(
        modifier = modifier.graphicsLayer {
            val fade = introExitFade(exitProgress)
            alpha = fade
            translationY = -(1f - fade) * 10.dp.toPx()
        },
    ) {
        Row(
            modifier = Modifier.height(IntroCenterButtonSize),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IntroOptionButton(
                icon = VaporSolidIcons.Globe,
                contentDescription = VaporI18n.localize("网络搜索"),
                onClick = { searchMenuOpen = true },
            )
            // 屏幕倾向只对任务模式的屏幕工具生效：聊天模式没有屏幕工具，按钮带折叠动画整个收起。
            IntroCollapsibleOption(
                visible = !chatOnly,
                expandFrom = Alignment.End,
                shrinkTo = Alignment.End,
            ) {
                IntroOptionButton(
                    icon = VaporSolidIcons.Screen,
                    contentDescription = VaporI18n.localize("屏幕"),
                    onClick = { screenMenuOpen = true },
                )
            }
            Spacer(Modifier.width(6.dp))
            IntroOptionButton(
                icon = VaporSolidIcons.Persona,
                contentDescription = VaporI18n.localize("人格：${activePersona?.name ?: PersonaStore.DEFAULT_NAME}"),
                tint = if (activePersona != null) VaporColors.Primary else VaporColors.OnSurface,
                onClick = { personaMenuOpen = true },
                buttonSize = IntroCenterButtonSize,
                iconSize = IntroCenterIconSize,
            )
            // 「工具」拆成三枚独立按钮并进这一排：工具能力 / 经验库（仅任务模式）/ 知识库 常驻。
            Spacer(Modifier.width(6.dp))
            IntroOptionButton(
                icon = VaporSolidIcons.Tools,
                contentDescription = VaporI18n.localize("工具能力"),
                onClick = { toolsPage = ToolsQuickPage.TOOLS },
            )
            IntroCollapsibleOption(
                visible = !chatOnly,
                expandFrom = Alignment.Start,
                shrinkTo = Alignment.Start,
            ) {
                IntroOptionButton(
                    icon = VaporSolidIcons.Experience,
                    contentDescription = VaporI18n.localize("经验库"),
                    onClick = { toolsPage = ToolsQuickPage.EXPERIENCE },
                )
            }
            Spacer(Modifier.width(6.dp))
            IntroOptionButton(
                icon = VaporSolidIcons.Knowledge,
                contentDescription = VaporI18n.localize("库"),
                onClick = { toolsPage = ToolsQuickPage.VAULT },
            )
        }
        // 任务 / 聊天切换胶囊：浮在按钮行正上方，用负偏移绘制不占布局高度，Logo 与输入框位置保持不变。
        ChatModeCapsule(
            chatOnly = chatOnly,
            onChatOnlyChange = { chatOnlyMode -> viewModel.applyChatMode(chatOnlyMode) },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = -(IntroModeCapsuleHeight + IntroModeCapsuleGap)),
        )
        PersonaMenuHost(
            viewModel = viewModel,
            forNextConversation = true,
            visible = personaMenuOpen,
            onDismiss = { personaMenuOpen = false },
            alignRight = false,
            openAbove = true,
            centered = true,
            asBottomSheet = true,
        )
        WebSearchQuickMenu(
            viewModel = viewModel,
            visible = searchMenuOpen,
            onDismiss = { searchMenuOpen = false },
            onOpenSettings = onOpenSettings,
        )
        ScreenQuickMenu(
            viewModel = viewModel,
            visible = screenMenuOpen,
            onDismiss = { screenMenuOpen = false },
            onOpenSettings = onOpenSettings,
        )
        ToolsQuickMenu(
            viewModel = viewModel,
            page = toolsPage,
            onDismiss = { toolsPage = null },
        )
    }
}

/**
 * 新对话页快捷按钮里的「按模式出现 / 隐藏」槽位（屏幕 / 经验库）：
 * 切换任务 ↔ 聊天时内容沿 [expandFrom] / [shrinkTo] 展开或折叠（宽度动画带动整排按钮平滑让位），
 * 同时叠淡入淡出与轻微缩放；折叠到 0 时连自身 6dp 间隔一起收掉，不留空位。
 */
@Composable
private fun RowScope.IntroCollapsibleOption(
    visible: Boolean,
    expandFrom: Alignment.Horizontal,
    shrinkTo: Alignment.Horizontal,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(
            animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        ) + scaleIn(
            initialScale = 0.6f,
            animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
        ) + expandHorizontally(
            animationSpec = tween(durationMillis = VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
            expandFrom = expandFrom,
            clip = true,
        ),
        exit = fadeOut(
            animationSpec = tween(durationMillis = VaporMotion.DurationTabFadeOut, easing = VaporMotion.Standard),
        ) + scaleOut(
            targetScale = 0.6f,
            animationSpec = tween(durationMillis = VaporMotion.DurationTabFadeOut, easing = VaporMotion.Standard),
        ) + shrinkHorizontally(
            animationSpec = tween(durationMillis = VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
            shrinkTowards = shrinkTo,
            clip = true,
        ),
        label = "introCollapsibleOption",
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(6.dp))
            content()
        }
    }
}

/** 新对话页快捷按钮的统一外形：44dp 热区 + 22dp 实心图标 + 同一按下缩放与语义描述；中间「人格」按钮可单独传更大尺寸。 */
@Composable
private fun IntroOptionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = VaporColors.Primary,
    buttonSize: Dp = IntroOptionButtonSize,
    iconSize: Dp = 22.dp,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .size(buttonSize)
            .clip(VaporCorners.Soft)
            .vaporPressScale(interaction)
            .semantics { this.contentDescription = contentDescription }
            .vaporClickable(interaction, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(iconSize),
            tint = tint,
        )
    }
}

/**
 * 任务 / 聊天 模式切换胶囊（新建对话页快捷按钮上方、对话页右上角菜单底部共用）：
 * 两段等宽，选中态由一块实心药丸在轨道内左右滑动表示（任务 = 完整智能体，聊天 = 轻量提示词 + 可选的聊天模式工具子集）。
 * 视觉与输入框同款：玻璃底 + 细描边 + 全圆角；选中文字用底色反色，未选中用次要文字色。
 */
@Composable
private fun ChatModeCapsule(
    chatOnly: Boolean,
    onChatOnlyChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedIndex = if (chatOnly) 1 else 0
    val slide by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = tween(durationMillis = VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
        label = "introModeCapsuleSlide",
    )
    val labels = listOf(VaporI18n.localize("任务"), VaporI18n.localize("聊天"))
    Box(
        modifier = modifier
            .height(IntroModeCapsuleHeight)
            .clip(VaporCorners.Pill)
            .background(VaporColors.ComposerSurface.copy(alpha = 0.92f))
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Pill)
            .drawBehind {
                val insetPx = IntroModeCapsuleInset.toPx()
                val segmentPx = IntroModeCapsuleSegmentWidth.toPx()
                val thumbHeight = size.height - insetPx * 2f
                drawRoundRect(
                    color = VaporColors.SelectionFill,
                    topLeft = Offset(insetPx + segmentPx * slide, insetPx),
                    size = Size(segmentPx, thumbHeight),
                    cornerRadius = CornerRadius(thumbHeight / 2f, thumbHeight / 2f),
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier.height(IntroModeCapsuleHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val interaction = rememberVaporInteractionSource()
                val labelColor by animateColorAsState(
                    targetValue = if (selected) VaporColors.OnSelectionFill else VaporColors.OnSurfaceVariant,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                    label = "introModeCapsuleLabel$index",
                )
                Box(
                    modifier = Modifier
                        .width(IntroModeCapsuleSegmentWidth)
                        .height(IntroModeCapsuleHeight)
                        .clip(VaporCorners.Pill)
                        .then(
                            Modifier.vaporPressOverlay(
                                interactionSource = interaction,
                                color = if (selected) VaporColors.OnSelectionFill.copy(alpha = 0.08f) else VaporColors.StateOverlayPress,
                            ),
                        )
                        .selectable(
                            selected = selected,
                            interactionSource = interaction,
                            indication = null,
                            role = Role.RadioButton,
                            onClick = { if (!selected) onChatOnlyChange(index == 1) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    VaporText(
                        text = label,
                        style = IntroModeCapsuleLabelStyle,
                        color = labelColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/** 首屏退场时浮在 Logo 上方的入口（多选项按钮 / 面板）的淡出系数：0→1 的退场进度里，前 40% 保持不动，后 60% 线性淡出。 */
private fun introExitFade(exitProgress: (() -> Float)?): Float {
    val e = exitProgress?.invoke() ?: return 1f
    return 1f - ((e - 0.4f) / 0.6f).coerceIn(0f, 1f)
}

/**
 * 点击切换的对话模式图标按钮（不是滑条）：
 * 标准 = 星芒（点按切到聊天模式）；聊天模式 = 绿叶 + 绿色浅底（点按切回标准）。
 * 两个图标用透明度与轻微缩放交叉切换，没有滑块位移。
 */
@Composable
internal fun ChatModeToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    buttonSize: Dp = ChatOptionTileSize,
    description: String? = null,
) {
    val interaction = rememberVaporInteractionSource()
    val tint by animateColorAsState(
        targetValue = if (checked) OptionLeafGreen else VaporColors.OnSurface,
        animationSpec = tween(durationMillis = 200, easing = VaporMotion.Standard),
        label = "chatModeToggleTint",
    )
    val background by animateColorAsState(
        targetValue = if (checked) OptionLeafGreenTrack else Color.Transparent,
        animationSpec = tween(durationMillis = 200, easing = VaporMotion.Standard),
        label = "chatModeToggleBackground",
    )
    val leafAlpha by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
        label = "chatModeLeafAlpha",
    )
    val sparkleAlpha by animateFloatAsState(
        targetValue = if (checked) 0f else 1f,
        animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
        label = "chatModeSparkleAlpha",
    )
    val leafScale by animateFloatAsState(
        targetValue = if (checked) 1f else 0.68f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow),
        label = "chatModeLeafScale",
    )
    val sparkleScale by animateFloatAsState(
        targetValue = if (checked) 0.68f else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow),
        label = "chatModeSparkleScale",
    )
    Box(
        modifier = modifier
            .size(buttonSize)
            .clip(VaporCorners.Soft)
            .background(background)
            .then(Modifier.vaporPressScale(interaction))
            .semantics {
                contentDescription = description ?: VaporI18n.localize("对话模式：${if (checked) "聊天模式" else "标准"}")
            }
            .toggleable(
                value = checked,
                interactionSource = interaction,
                indication = null,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (sparkleAlpha > 0.01f) {
            VaporIcon(
                imageVector = VaporGhostIcons.Sparkle,
                contentDescription = null,
                modifier = Modifier
                    .size(ChatOptionIconSize)
                    .graphicsLayer {
                        alpha = sparkleAlpha
                        scaleX = sparkleScale
                        scaleY = sparkleScale
                    },
                tint = tint,
            )
        }
        if (leafAlpha > 0.01f) {
            LeafGlyph(
                color = OptionLeafGreen,
                modifier = Modifier
                    .size(ChatOptionIconSize)
                    .graphicsLayer {
                        alpha = leafAlpha
                        scaleX = leafScale
                        scaleY = leafScale
                    },
            )
        }
    }
}

/** 手绘绿叶：一片尖头叶子 + 一道斜向叶脉，小尺寸下也能一眼认出是叶子。 */
@Composable
private fun LeafGlyph(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val leaf = Path().apply {
            moveTo(w * 0.14f, h * 0.86f)
            cubicTo(w * 0.14f, h * 0.48f, w * 0.42f, h * 0.16f, w * 0.88f, h * 0.12f)
            cubicTo(w * 0.90f, h * 0.56f, w * 0.62f, h * 0.88f, w * 0.14f, h * 0.86f)
            close()
        }
        drawPath(path = leaf, color = color)
        // 叶脉用深绿细线：浅绿底上也能看清叶子的朝向。
        drawLine(
            color = VaporColors.LeafVein,
            start = Offset(w * 0.22f, h * 0.80f),
            end = Offset(w * 0.62f, h * 0.38f),
            strokeWidth = (w * 0.10f).coerceAtLeast(1.dp.toPx()),
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun ChatOptionsDropdown(
    visible: Boolean,
    viewModel: ChatViewModel,
    forNextConversation: Boolean,
    modal: Boolean,
    onDismiss: () -> Unit,
    onPersonaClick: () -> Unit,
    onWebSearchClick: () -> Unit,
    onScreenClick: () -> Unit,
    onToolsClick: (ToolsQuickPage) -> Unit,
    onOpenSettings: () -> Unit,
    openAbove: Boolean = false,
    alignRightToComposer: Boolean = false,
    minTopPx: Int = 0,
    /** 首屏退场进度读取器（0→1）；非首屏调用传 null。 */
    exitProgress: (() -> Float)? = null,
) {
    // 关闭时先播完收起动画再卸载 Popup；打开时从当前进度弹入，快速连点也不会跳变。
    var mounted by remember { mutableStateOf(visible) }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(visible) {
        if (visible) {
            mounted = true
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.76f, stiffness = Spring.StiffnessMediumLow),
            )
        } else if (mounted) {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 150, easing = VaporMotion.Standard),
            )
            mounted = false
        }
    }
    if (!mounted) return
    GlassBackdropRequest()
    val density = LocalDensity.current
    val slidePx = with(density) { 10.dp.toPx() }
    val positionProvider = remember(density, openAbove, alignRightToComposer, minTopPx) {
        ChatOptionsMenuPositionProvider(
            gapPx = with(density) { 6.dp.roundToPx() },
            marginPx = with(density) { 6.dp.roundToPx() },
            openAbove = openAbove,
            // 对话页：面板右沿与聊天输入框卡片右沿对齐（输入框卡片左右各内缩 ChatBarPadding）。
            rightInsetPx = if (alignRightToComposer) {
                with(density) { VaporSize.ChatBarPadding.roundToPx() }
            } else {
                null
            },
            minTopPx = minTopPx,
        )
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = if (modal) onDismiss else null,
        properties = PopupProperties(
            focusable = modal,
            dismissOnClickOutside = modal,
            dismissOnBackPress = modal,
        ),
    ) {
        ChatOptionsPanelContent(
            viewModel = viewModel,
            forNextConversation = forNextConversation,
            onPersonaClick = onPersonaClick,
            onWebSearchClick = onWebSearchClick,
            onScreenClick = onScreenClick,
            onToolsClick = onToolsClick,
            onOpenSettings = onOpenSettings,
            modifier = Modifier.graphicsLayer {
                val p = progress.value
                val fade = introExitFade(exitProgress)
                alpha = p.coerceIn(0f, 1f) * fade
                val s = 0.88f + 0.12f * p
                scaleX = s
                scaleY = s
                translationY = (if (openAbove) (1f - p) * slidePx else -(1f - p) * slidePx) -
                    (1f - fade) * 14.dp.toPx()
                transformOrigin = if (openAbove) TransformOrigin(0.5f, 1f) else TransformOrigin(0.5f, 0f)
            },
        )
    }
}

/**
 * 对话页多选项面板：顶部靠右的「设置」快捷按钮 → 「对话能力」分组（网络搜索 / 屏幕 / 人格 / 工具能力 / 经验库 / 库）
 * → 临时会话（仅临时会话显示）→ 推测三个问题 → 底部「对话模式」胶囊。
 *
 * 降低认知负担的三处做法：
 * 1. 同类入口收进带小标题的分组，各组之间用细线隔开，不再是一条 9 行的等权长列表；
 * 2. 每行左侧 28dp 图标底砖 + 名称，右侧直接给出当前状态摘要（已开启 · 自动 / 默认人格 / 记忆已开启…），
 *    不点开二级菜单也能一眼看清现在是什么状态；开启态的图标底砖与图标染成主题色；
 * 3. 「设置」跳转入口收成顶部靠右的一枚轻按钮，把竖向空间让给真正高频的开关；会话树入口已移除。
 * 聊天模式没有屏幕工具与经验库：与新建页一致，下拉里的这两个入口一并隐藏。
 */
@Composable
private fun ChatOptionsPanelContent(
    viewModel: ChatViewModel,
    forNextConversation: Boolean,
    onPersonaClick: () -> Unit,
    onWebSearchClick: () -> Unit,
    onScreenClick: () -> Unit,
    onToolsClick: (ToolsQuickPage) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activePersona = if (forNextConversation) {
        viewModel.findPersonaById(viewModel.pendingPersonaId)
    } else {
        viewModel.activePersona
    }
    val chatOnly = viewModel.activeChatOnly
    val toolsEnabled = viewModel.activeToolsEnabled
    val webEnabled = viewModel.activeWebEnabled
    val memoryEnabled = viewModel.settings.memory.enabled
    val knowledgeEnabled = viewModel.settings.knowledge.enabled
    val automationEnabled = viewModel.settings.automation.enabled
    val revision = viewModel.orchestrationRevision
    val hasDisplayTool = remember(revision) { viewModel.toolInfos().any { it.name == "display" } }
    val displayEnabled = viewModel.isToolEnabled("display")
    // 状态摘要：与二级菜单副标题同源——开启时带上当前倾向，关闭时只写「已关闭」。
    val webStatus = if (webEnabled) {
        VaporI18n.localize("已开启 · ${VaporI18n.localize(viewModel.activeNetworkTendency.label)}")
    } else {
        VaporI18n.localize("已关闭")
    }
    val screenActive = toolsEnabled && (!hasDisplayTool || displayEnabled)
    val screenStatus = when {
        !toolsEnabled -> VaporI18n.localize("工具能力未开启")
        hasDisplayTool && !displayEnabled -> VaporI18n.localize("虚拟屏已关闭")
        else -> VaporI18n.localize("已开启 · ${VaporI18n.localize(viewModel.activeScreenTendency.label)}")
    }
    val personaName = activePersona?.name ?: PersonaStore.DEFAULT_NAME
    val toolsStatus = VaporI18n.localize(if (toolsEnabled) "已开启" else "已关闭")
    val experienceActive = toolsEnabled && automationEnabled
    val experienceStatus = VaporI18n.localize(if (experienceActive) "已开启" else "已关闭")
    val vaultActive = memoryEnabled || knowledgeEnabled
    val vaultStatus = VaporI18n.localize(
        when {
            memoryEnabled && knowledgeEnabled -> "记忆与知识库已开启"
            memoryEnabled -> "记忆已开启"
            knowledgeEnabled -> "知识库已开启"
            else -> "均已关闭"
        },
    )

    // Popover 是 WrapContent 的独立窗口：阴影画到面板外会被窗口边界硬切，半透明玻璃底又会透出下层文字，
    // 所以这里和 VaporDropdownMenu 一样用不透明实底 + 1dp 细描边，不挂 elevation 阴影。
    Column(
        modifier = modifier
            .width(ChatOptionPanelWidth)
            .clip(VaporCorners.Soft)
            .background(VaporColors.PopoverSurface)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Soft)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        // 顶部快捷条：只保留靠右的「设置」轻按钮（不再提供会话树入口）。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            ChatOptionQuickButton(
                icon = VaporSolidIcons.Settings,
                label = VaporI18n.localize("设置"),
                onClick = onOpenSettings,
            )
        }
        ChatOptionSectionLabel(
            text = VaporI18n.localize("对话能力"),
            modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 2.dp),
        )
        // 网络搜索 / 屏幕 / 人格 / 工具能力 / 经验库 / 库：与新建对话页快捷按钮同序，点开同款底部二级菜单。
        ChatOptionCapabilityRow(
            icon = VaporSolidIcons.Globe,
            label = VaporI18n.localize("网络搜索"),
            status = webStatus,
            active = webEnabled,
            onClick = onWebSearchClick,
        )
        // 聊天模式没有屏幕工具：与新建页一致，下拉里的「屏幕」入口一并隐藏。
        if (!chatOnly) {
            ChatOptionCapabilityRow(
                icon = VaporSolidIcons.Screen,
                label = VaporI18n.localize("屏幕"),
                status = screenStatus,
                active = screenActive,
                onClick = onScreenClick,
            )
        }
        // 人格：复用下拉里已有的人格入口（不新增第二个「人格」）。
        ChatOptionCapabilityRow(
            icon = VaporSolidIcons.Persona,
            label = VaporI18n.localize("人格"),
            status = personaName,
            active = activePersona != null,
            onClick = onPersonaClick,
        )
        // 「工具」拆成三枚独立入口：工具能力 / 经验库 / 库（聊天模式隐藏经验库，与新建页快捷按钮一一对应）。
        ChatOptionCapabilityRow(
            icon = VaporSolidIcons.Tools,
            label = VaporI18n.localize("工具能力"),
            status = toolsStatus,
            active = toolsEnabled,
            onClick = { onToolsClick(ToolsQuickPage.TOOLS) },
        )
        if (!chatOnly) {
            ChatOptionCapabilityRow(
                icon = VaporSolidIcons.Experience,
                label = VaporI18n.localize("经验库"),
                status = experienceStatus,
                active = experienceActive,
                onClick = { onToolsClick(ToolsQuickPage.EXPERIENCE) },
            )
        }
        ChatOptionCapabilityRow(
            icon = VaporSolidIcons.Knowledge,
            label = VaporI18n.localize("库"),
            status = vaultStatus,
            active = vaultActive,
            onClick = { onToolsClick(ToolsQuickPage.VAULT) },
        )
        if (!forNextConversation) {
            // 临时会话：仅当前会话是临时会话时出现；关掉开关即关闭临时会话模式，本会话转为普通会话并保留。
            if (viewModel.currentConversationEphemeral) {
                ChatOptionDivider()
                ChatOptionEphemeralRow(
                    checked = true,
                    onCheckedChange = { checked -> if (!checked) viewModel.closeEphemeralSession() },
                )
            }
            // 推测三个问题（全局）：开启后每轮回复结束给出 3 个可点击的追问，跟在最后一条回答后面。
            ChatOptionDivider()
            ChatOptionSuggestQuestionsRow(
                checked = viewModel.settings.suggestThreeQuestions,
                onCheckedChange = { viewModel.setSuggestThreeQuestionsEnabled(it) },
            )
            // 跟随朗读（全局）：朗读时聊天页高亮当前句并自动滚动到正在读的位置。
            ChatOptionDivider()
            ChatOptionFollowReadingRow(
                checked = viewModel.settings.voice.followReading,
                onCheckedChange = { enabled ->
                    viewModel.updateVoiceSettings(viewModel.settings.voice.copy(followReading = enabled))
                },
            )
        }
        // 对话模式可在会话内随时切换：双段胶囊，点另一段立即切换（系统提示词 / 工具表与对应模式开关随模式同步）。
        ChatOptionDivider()
        ChatOptionModeRow(
            chatOnly = chatOnly,
            onChatOnlyChange = { viewModel.applyChatMode(it) },
        )
    }
}

/** 面板顶部轻快捷按钮：轻底色 + 图标 + 文字居中，整块可点；宽度随内容收紧（靠右摆放时不撑满一行）。 */
@Composable
private fun ChatOptionQuickButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .height(ChatOptionQuickButtonHeight)
            .clip(VaporCorners.Soft)
            .background(VaporColors.StateOverlayHover)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = ChatOptionQuickButtonPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(ChatOptionQuickIconSize),
            tint = VaporColors.OnSurface,
        )
        VaporText(
            text = label,
            modifier = Modifier.padding(start = 6.dp),
            style = ChatOptionQuickLabelStyle,
            color = VaporColors.OnSurface,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 分组小标题（如「对话能力」）：比正文小一号的弱色文字，只做结构提示，不抢视线。 */
@Composable
private fun ChatOptionSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    VaporText(
        text = text,
        modifier = modifier,
        style = ChatOptionStatusStyle.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp),
        color = VaporColors.OnSurfaceVariant,
        maxLines = 1,
        softWrap = false,
    )
}

/**
 * 能力入口行：左侧 28dp 图标底砖 + 名称，右侧当前状态摘要 + 箭头，整行可点。
 * [active] 只影响图标底砖：开启 = 主题色浅底 + 主题色图标；关闭 / 中性 = 中性浅底 + 次要图标色。
 */
@Composable
private fun ChatOptionCapabilityRow(
    icon: ImageVector,
    label: String,
    status: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ChatOptionCapabilityRowHeight)
            .clip(VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatOptionLeadTile(
            icon = icon,
            tint = if (active) VaporColors.Primary else VaporColors.OnSurfaceVariant,
            background = if (active) VaporColors.PrimaryTint else VaporColors.StateOverlayHover,
        )
        VaporText(
            text = label,
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp),
            style = ChatOptionLabelStyle,
            color = VaporColors.OnSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        VaporText(
            text = status,
            modifier = Modifier
                .padding(start = 8.dp)
                .widthIn(max = ChatOptionStatusMaxWidth),
            style = ChatOptionStatusStyle,
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
        )
        VaporIcon(
            imageVector = VaporIcons.ChevronRight,
            contentDescription = null,
            modifier = Modifier
                .padding(start = 2.dp)
                .size(ChatOptionChevronSize),
            tint = VaporColors.TextTertiary,
        )
    }
}

/** 行首图标底砖：28dp 圆角方块 + 16dp 实心图标（能力入口共用同一形状与尺寸）。 */
@Composable
private fun ChatOptionLeadTile(
    icon: ImageVector,
    tint: Color,
    background: Color,
) {
    Box(
        modifier = Modifier
            .size(ChatOptionLeadTileSize)
            .clip(VaporCorners.Small)
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(ChatOptionLeadIconSize),
            tint = tint,
        )
    }
}

/** 面板里的分组细线：左右各缩进 2dp，上下留 6dp 呼吸。 */
@Composable
private fun ChatOptionDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 6.dp)
            .height(1.dp)
            .background(VaporColors.Hairline),
    )
}

/**
 * 「推测三个问题」行：左侧灯泡底砖（开启时绿色浅底 + 绿色图标）+ 标题 / 说明，右侧标准开关。
 * 全局持久开关：开启后每轮回复正常结束，用轻量模型推测 3 个可点击的追问显示在回复下方。
 */
@Composable
private fun ChatOptionSuggestQuestionsRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val tileBackground by animateColorAsState(
        targetValue = if (checked) VaporColors.SuccessContainer else VaporColors.StateOverlayHover,
        animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
        label = "chatOptionSuggestQuestionsTileBackground",
    )
    val tileTint by animateColorAsState(
        targetValue = if (checked) VaporColors.Success else VaporColors.OnSurfaceVariant,
        animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
        label = "chatOptionSuggestQuestionsTileTint",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = { onCheckedChange(!checked) })
            .padding(start = 6.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatOptionLeadTile(
            icon = VaporGhostIcons.Sparkle,
            tint = tileTint,
            background = tileBackground,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 8.dp),
        ) {
            VaporText(
                text = VaporI18n.localize("推测三个问题"),
                style = ChatOptionLabelStyle,
                color = VaporColors.OnSurface,
                maxLines = 1,
                softWrap = false,
            )
            VaporText(
                text = VaporI18n.localize("回复后给出 3 个追问"),
                modifier = Modifier.padding(top = 1.dp),
                style = ChatOptionStatusStyle,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        VaporSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            contentDescription = VaporI18n.localize("推测三个问题：${if (checked) "已开启" else "已关闭"}"),
        )
    }
}

/**
 * 「跟随朗读」行：左侧麦克风底砖（开启时绿色浅底 + 绿色图标）+ 标题 / 说明，右侧标准开关。
 * 全局持久开关：朗读回复时聊天页高亮当前正在朗读的句子并自动滚到那一段。
 */
@Composable
private fun ChatOptionFollowReadingRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val tileBackground by animateColorAsState(
        targetValue = if (checked) VaporColors.SuccessContainer else VaporColors.StateOverlayHover,
        animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
        label = "chatOptionFollowReadingTileBackground",
    )
    val tileTint by animateColorAsState(
        targetValue = if (checked) VaporColors.Success else VaporColors.OnSurfaceVariant,
        animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
        label = "chatOptionFollowReadingTileTint",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = { onCheckedChange(!checked) })
            .padding(start = 6.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatOptionLeadTile(
            icon = VaporGhostIcons.Mic,
            tint = tileTint,
            background = tileBackground,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 8.dp),
        ) {
            VaporText(
                text = VaporI18n.localize("跟随朗读"),
                style = ChatOptionLabelStyle,
                color = VaporColors.OnSurface,
                maxLines = 1,
                softWrap = false,
            )
            VaporText(
                text = VaporI18n.localize("朗读时高亮并滚到当前句"),
                modifier = Modifier.padding(top = 1.dp),
                style = ChatOptionStatusStyle,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        VaporSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            contentDescription = VaporI18n.localize("跟随朗读：${if (checked) "已开启" else "已关闭"}"),
        )
    }
}

/**
 * 临时会话行：左侧沙漏底砖（开启时绿色浅底 + 绿色沙漏）+ 标题 / 说明，右侧标准开关。
 * 只在当前会话是临时会话时出现；整行与开关都可点，关闭后关闭临时会话模式，本会话转为普通会话并保留。
 */
@Composable
private fun ChatOptionEphemeralRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val tileBackground by animateColorAsState(
        targetValue = if (checked) VaporColors.SuccessContainer else VaporColors.StateOverlayHover,
        animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
        label = "chatOptionEphemeralTileBackground",
    )
    val tileTint by animateColorAsState(
        targetValue = if (checked) VaporColors.Success else VaporColors.OnSurfaceVariant,
        animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
        label = "chatOptionEphemeralTileTint",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = { onCheckedChange(!checked) })
            .padding(start = 6.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatOptionLeadTile(
            icon = VaporSolidIcons.Ephemeral,
            tint = tileTint,
            background = tileBackground,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 8.dp),
        ) {
            VaporText(
                text = VaporI18n.localize("临时会话"),
                style = ChatOptionLabelStyle,
                color = VaporColors.OnSurface,
                maxLines = 1,
                softWrap = false,
            )
            VaporText(
                text = VaporI18n.localize("离开即弃，关闭后转为普通会话"),
                modifier = Modifier.padding(top = 1.dp),
                style = ChatOptionStatusStyle,
                color = VaporColors.TextTertiary,
                maxLines = 1,
                softWrap = false,
            )
        }
        VaporSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            contentDescription = VaporI18n.localize("临时会话：已开启，关闭后本会话将保留为普通会话"),
        )
    }
}

/** 面板底部「对话模式」行：左侧标题 + 右侧任务 / 聊天双段胶囊（与新建对话页同款 [ChatModeCapsule]）。 */
@Composable
private fun ChatOptionModeRow(
    chatOnly: Boolean,
    onChatOnlyChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ChatOptionModeRowHeight)
            .padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporText(
            text = VaporI18n.localize("对话模式"),
            modifier = Modifier.weight(1f),
            style = ChatOptionLabelStyle,
            color = VaporColors.OnSurface,
            maxLines = 1,
            softWrap = false,
        )
        ChatModeCapsule(
            chatOnly = chatOnly,
            onChatOnlyChange = onChatOnlyChange,
        )
    }
}

/**
 * 新对话页快捷菜单的底部弹层外壳：与「选择模型」同一套 VaporSheet（底部上滑、标题栏、遮罩）。
 * - [subtitle]：标题下方的一行状态摘要（如「已开启 · 自动 · 必应」）；
 * - [footer]：沉底的操作行（如「更多」），内容偏少时贴在面板底部，不会紧跟在内容后面浮在一片空白上方。
 * 内容偏少时面板仍保持 [QuickMenuPanelHeight] 的最低高度，与知识库等二级菜单一致。
 */
@Composable
private fun QuickMenuSheet(
    visible: Boolean,
    title: String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!visible) return
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
        ) {
            VaporSheetHeader(
                title = title,
                subtitle = subtitle,
                modifier = Modifier.padding(top = 2.dp),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = QuickMenuPanelHeight)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content,
                )
                if (footer != null) {
                    Box(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        footer()
                    }
                }
            }
        }
    }
}

/**
 * 网络搜索菜单：网络搜索总开关（一枚，同时控制联网搜索与内置浏览器）+ 联网倾向二维开关（倾向 / 仅 × 联网搜索 / 内置浏览器，外加自动）+ 搜索引擎；
 * 独立于「工具能力」开关，联网关闭时倾向与引擎置灰。
 * 标题下方摘要当前状态；联网倾向下方一句话说明当前倾向的含义。
 */
@Composable
internal fun WebSearchQuickMenu(
    viewModel: ChatViewModel,
    visible: Boolean,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val webEnabled = viewModel.activeWebEnabled
    val tendency = viewModel.activeNetworkTendency
    val engine = viewModel.settings.browser.activeSearchEngine
    val subtitle = if (webEnabled) {
        // 倾向标签先各自本地化，再套「已开启 · {} · {}」模板，避免占位符里留下中文标签。
        VaporI18n.localize("已开启 · ${VaporI18n.localize(tendency.label)} · ${engine.label}")
    } else {
        VaporI18n.localize("已关闭")
    }
    QuickMenuSheet(
        visible = visible,
        title = VaporI18n.localize("网络搜索"),
        subtitle = subtitle,
        onDismiss = onDismiss,
        footer = {
            val sheet = LocalVaporSheetController.current
            ModeMoreRow(onClick = {
                val action = {
                    viewModel.requestSettingsSection(22)
                    onDismiss()
                    onOpenSettings()
                }
                if (sheet != null) sheet.dismissThen(action) else action()
            })
        },
    ) {
        ModeToggleRow(
            title = VaporI18n.localize("网络搜索"),
            checked = webEnabled,
            onCheckedChange = { viewModel.applyWebEnabled(it) },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModeSectionLabel(VaporI18n.localize("联网倾向"), modifier = Modifier.weight(1f))
            QuickMenuChip(
                label = VaporI18n.localize(NetworkTendency.AUTO.label),
                selected = tendency == NetworkTendency.AUTO,
                enabled = webEnabled,
                onClick = { viewModel.applyNetworkTendency(NetworkTendency.AUTO) },
            )
        }
        TendencyTwoAxisSwitch(
            rowLabels = listOf("倾向", "仅"),
            columnLabels = listOf("联网搜索", "内置浏览器"),
            selectedRow = tendency.matrixRow,
            selectedColumn = tendency.matrixColumn,
            enabled = webEnabled,
            onSelect = { row, column ->
                viewModel.applyNetworkTendency(NetworkTendency.MATRIX[row][column])
            },
        )
        if (webEnabled) {
            ModeHintText(VaporI18n.localize(networkTendencyHint(tendency)))
        }
        ModeSectionLabel(VaporI18n.localize("搜索引擎"))
        SearchEngineChips(
            selected = engine,
            enabled = webEnabled,
            onSelect = { next ->
                viewModel.updateSettings(
                    viewModel.settings.copy(
                        browser = viewModel.settings.browser.copy(searchEngine = next.persisted),
                    ),
                )
            },
        )
    }
}

/** 联网倾向当前选项的一句话说明：让不熟悉二维开关的用户直接看懂它会让模型怎么做。 */
private fun networkTendencyHint(tendency: NetworkTendency): String = when (tendency) {
    NetworkTendency.BROWSER -> "优先用内置浏览器搜索、打开并阅读网页"
    NetworkTendency.BROWSER_ONLY -> "只用内置浏览器，不调用联网搜索"
    NetworkTendency.AUTO -> "由模型按需选择：查资料用联网搜索，需要交互时用浏览器"
    NetworkTendency.WEB_SEARCH -> "优先用联网搜索，需要点击、登录或看完整网页时再用浏览器"
    NetworkTendency.WEB_SEARCH_ONLY -> "只用联网搜索，不调用内置浏览器"
}

/** 屏幕倾向当前选项的一句话说明。 */
private fun screenTendencyHint(tendency: ScreenTendency): String = when (tendency) {
    ScreenTendency.VIRTUAL -> "在后台虚拟屏里操作，不打断当前屏幕"
    ScreenTendency.VIRTUAL_ONLY -> "只在后台虚拟屏里操作，不使用真实主屏"
    ScreenTendency.AUTO -> "由模型按需选择，默认使用后台虚拟屏"
    ScreenTendency.FOREGROUND -> "直接在真实主屏上操作，过程可见"
    ScreenTendency.FOREGROUND_ONLY -> "只在真实主屏上操作，不使用虚拟屏"
}

/**
 * 屏幕菜单：虚拟屏能力开关（与工具能力里「后台虚拟屏」同一个开关）+ 屏幕倾向二维开关（倾向 / 仅 × 虚拟屏 / 前台，外加自动）；
 * 聊天模式或工具能力关闭时整组置灰并说明原因；虚拟屏能力关闭时倾向不可选并提示只能前台操作。
 */
@Composable
internal fun ScreenQuickMenu(
    viewModel: ChatViewModel,
    visible: Boolean,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val toolsEnabled = viewModel.activeToolsEnabled
    val enabled = !viewModel.activeChatOnly && toolsEnabled
    val revision = viewModel.orchestrationRevision
    val hasDisplayTool = remember(revision) { viewModel.toolInfos().any { it.name == "display" } }
    val displayEnabled = viewModel.isToolEnabled("display")
    val prefEnabled = enabled && (!hasDisplayTool || displayEnabled)
    val tendency = viewModel.activeScreenTendency
    val subtitle = when {
        !toolsEnabled -> VaporI18n.localize("工具能力未开启")
        hasDisplayTool && !displayEnabled -> VaporI18n.localize("虚拟屏已关闭")
        else -> VaporI18n.localize("已开启 · ${VaporI18n.localize(tendency.label)}")
    }
    QuickMenuSheet(
        visible = visible,
        title = VaporI18n.localize("屏幕"),
        subtitle = subtitle,
        onDismiss = onDismiss,
        footer = {
            val sheet = LocalVaporSheetController.current
            ModeMoreRow(onClick = {
                val action = {
                    viewModel.requestSettingsSection(19)
                    onDismiss()
                    onOpenSettings()
                }
                if (sheet != null) sheet.dismissThen(action) else action()
            })
        },
    ) {
        if (hasDisplayTool) {
            ModeToggleRow(
                title = VaporI18n.localize("虚拟屏能力"),
                checked = displayEnabled,
                enabled = enabled,
                onCheckedChange = { viewModel.applyVirtualDisplayEnabled(it) },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModeSectionLabel(VaporI18n.localize("屏幕倾向"), modifier = Modifier.weight(1f))
            QuickMenuChip(
                label = VaporI18n.localize(ScreenTendency.AUTO.label),
                selected = tendency == ScreenTendency.AUTO,
                enabled = prefEnabled,
                onClick = { viewModel.applyScreenTendency(ScreenTendency.AUTO) },
            )
        }
        TendencyTwoAxisSwitch(
            rowLabels = listOf("倾向", "仅"),
            columnLabels = listOf("虚拟屏", "前台"),
            selectedRow = tendency.matrixRow,
            selectedColumn = tendency.matrixColumn,
            enabled = prefEnabled,
            onSelect = { row, column ->
                viewModel.applyScreenTendency(ScreenTendency.MATRIX[row][column])
            },
        )
        when {
            prefEnabled -> ModeHintText(VaporI18n.localize(screenTendencyHint(tendency)))
            enabled && hasDisplayTool && !displayEnabled ->
                ModeHintText(
                    VaporI18n.localize(
                        if (tendency == ScreenTendency.VIRTUAL_ONLY) {
                            "已关闭虚拟屏能力：当前为仅虚拟屏倾向，模型不会改在前台操作；请开启虚拟屏能力或切换倾向"
                        } else {
                            "已关闭虚拟屏能力：模型只能在前台操作主屏"
                        },
                    ),
                )
            !toolsEnabled -> ModeHintText(VaporI18n.localize("先开启「工具能力」后才能使用屏幕操作"))
        }
    }
}

/**
 * 二级菜单面板的统一高度：工具能力 / 知识库 / 经验库三个窗口用这个内容高度，
 * 网络搜索 / 屏幕 / 人格等快捷二级菜单用同一数值作为最低高度（小帮手自己的弹层不在此列）。
 */
internal val QuickMenuPanelHeight = 360.dp

/** 工具菜单的三个二级页面：由新建对话页快捷按钮 / 对话页下拉的独立入口直接打开到对应窗口。 */
internal enum class ToolsQuickPage(val title: String) {
    TOOLS("工具能力"),
    VAULT("库"),
    EXPERIENCE("经验库"),
}

/**
 * 工具菜单的二级窗口弹层（[page] 为 null 时不显示）：工具能力 / 库 / 经验库各自一个独立入口，
 * 不再经过根页中转；三个窗口共用同一内容高度。
 * - 工具能力：总开关 + 可搜索的工具列表（浏览器与网络搜索不在这里重复显示，由「网络搜索」菜单管）；
 *   任务模式切全局工具开关，聊天模式切「聊天模式工具」清单；
 * - 库：两段胶囊（记忆｜知识库，不含闪记）；记忆页签带记忆总开关与 memory.md 预览，
 *   知识库页签带知识库总开关与当前知识库的只读条目列表（完整管理仍在「库 → 知识库」页）；
 * - 经验库：只在任务模式启动，带总开关。
 */
@Composable
internal fun ToolsQuickMenu(
    viewModel: ChatViewModel,
    page: ToolsQuickPage?,
    onDismiss: () -> Unit,
) {
    if (page == null) return
    var toolQuery by remember { mutableStateOf("") }
    VaporSheet(onDismissRequest = onDismiss) {
        val toolsEnabled = viewModel.activeToolsEnabled
        val chatOnly = viewModel.activeChatOnly
        val revision = viewModel.orchestrationRevision
        val chatModeTools = viewModel.settings.chatModeTools
        val automationEnabled = viewModel.settings.automation.enabled
        val memoryEnabled = viewModel.settings.memory.enabled
        val knowledgeEnabled = viewModel.settings.knowledge.enabled
        // 标题下方的状态摘要（原始中文，由 VaporText 按当前界面语言本地化）。
        val subtitle: String? = remember(page, toolsEnabled, chatOnly, revision, chatModeTools, automationEnabled, memoryEnabled, knowledgeEnabled) {
            when (page) {
                ToolsQuickPage.TOOLS -> when {
                    !toolsEnabled -> "已关闭"
                    else -> {
                        val all = viewModel.toolInfos().filter { it.group != GROUP_WEB && it.group != GROUP_BROWSER }
                        if (chatOnly) {
                            val chosen = all.count { it.enabled && it.name in chatModeTools }
                            "已开启 · 已选择 $chosen 项"
                        } else {
                            "已开启 · 已启用 ${all.count { it.enabled }} / ${all.size}"
                        }
                    }
                }
                ToolsQuickPage.EXPERIENCE -> when {
                    chatOnly -> "仅任务模式可用"
                    !toolsEnabled || !automationEnabled -> "已关闭"
                    else -> "已开启"
                }
                ToolsQuickPage.VAULT -> "记忆${if (memoryEnabled) "已开启" else "已关闭"} · 知识库${if (knowledgeEnabled) "已开启" else "已关闭"}"
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
        ) {
            VaporSheetHeader(
                title = VaporI18n.localize(page.title),
                subtitle = subtitle,
                modifier = Modifier.padding(top = 2.dp),
            )
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                when (page) {
                    ToolsQuickPage.TOOLS -> ToolsCapabilityPanel(
                        viewModel = viewModel,
                        toolsEnabled = toolsEnabled,
                        chatOnly = chatOnly,
                        query = toolQuery,
                        onQueryChange = { toolQuery = it },
                        modifier = Modifier.fillMaxWidth().height(QuickMenuPanelHeight),
                    )
                    ToolsQuickPage.VAULT -> VaultQuickPanel(
                        viewModel = viewModel,
                        modifier = Modifier.fillMaxWidth().height(QuickMenuPanelHeight),
                    )
                    ToolsQuickPage.EXPERIENCE -> ExperienceQuickPanel(
                        viewModel = viewModel,
                        toolsEnabled = toolsEnabled,
                        chatOnly = chatOnly,
                        modifier = Modifier.fillMaxWidth().height(QuickMenuPanelHeight),
                    )
                }
            }
        }
    }
}

/** 工具能力窗口：总开关 + 可搜索的工具列表。浏览器与网络搜索不显示在这个列表里。 */
@Composable
private fun ToolsCapabilityPanel(
    viewModel: ChatViewModel,
    toolsEnabled: Boolean,
    chatOnly: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val revision = viewModel.orchestrationRevision
    val settings = viewModel.settings
    // 浏览器 / 网络搜索由「网络搜索」菜单单独管理，不在这里显示。
    val allTools = remember(revision) {
        viewModel.toolInfos().filter { it.group != GROUP_WEB && it.group != GROUP_BROWSER }
    }
    val chatSelected = settings.chatModeTools.toSet()
    // 聊天模式只列已启用工具（聊天模式工具清单里可勾选的那批）；任务模式列全部工具。
    val candidates = remember(revision, chatOnly, settings.chatModeTools) {
        if (chatOnly) allTools.filter { it.enabled } else allTools
    }
    val matched = remember(candidates, query) {
        filterOrchestrationTools(candidates, query, ToolFilter.All)
            .sortedWith(compareBy({ toolGroupRank(it.group) }, { toolDisplayName(it.name) }))
    }
    Column(modifier = modifier) {
        ModeToggleRow(
            title = VaporI18n.localize("工具能力"),
            checked = toolsEnabled,
            onCheckedChange = { viewModel.applyToolsEnabled(it) },
        )
        if (chatOnly) {
            ModeHintText(VaporI18n.localize("聊天模式只下发下方开启的工具"))
        }
        VaporSearchField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            placeholder = VaporI18n.localize("搜索工具"),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(top = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (matched.isEmpty()) {
                VaporText(
                    text = VaporI18n.localize("没有匹配的工具"),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                    textAlign = TextAlign.Center,
                )
            } else {
                // 按分组排版：每组一行小标题（组名 + 数量），分组顺序与「设置 → 能力 → 工具」页一致。
                matched.groupBy { it.group }.forEach { (group, tools) ->
                    ModeSectionLabel(
                        text = toolGroupLabel(group),
                        modifier = Modifier.padding(top = 4.dp),
                        trailing = tools.size.toString(),
                    )
                    tools.forEach { tool ->
                        val checked = if (chatOnly) tool.name in chatSelected else tool.enabled
                        QuickToolRow(
                            tool = tool,
                            checked = checked,
                            onCheckedChange = { on ->
                                if (chatOnly) viewModel.toggleChatModeTool(tool.name, on)
                                else viewModel.setToolEnabled(tool.name, on)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickToolRow(
    tool: OrchestrationToolInfo,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.SurfaceContainerLow)
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            VaporText(
                text = toolDisplayName(tool.name),
                style = ChatOptionLabelStyle,
                color = if (checked) VaporColors.OnSurface else VaporColors.OnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            VaporText(
                text = tool.description.ifBlank { tool.name },
                modifier = Modifier.padding(top = 1.dp),
                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        VaporSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            contentDescription = toolDisplayName(tool.name),
        )
    }
}

/** 经验库窗口：仅在任务模式启动，带总开关；聊天模式下开关置灰并说明。用户勾选一条或多条经验卡注入，不再自动召回。 */
@Composable
private fun ExperienceQuickPanel(
    viewModel: ChatViewModel,
    toolsEnabled: Boolean,
    chatOnly: Boolean,
    modifier: Modifier = Modifier,
) {
    val automation = viewModel.settings.automation
    val experiences = ExperienceBank.experiences
    val switchEnabled = !chatOnly && toolsEnabled
    val injectEnabled = switchEnabled && automation.enabled
    val injectedIds = automation.injectIds
    val injectedCount = experiences.count { it.id in injectedIds && it.status != "archived" }
    val atLimit = injectedCount >= AutomationSettings.MAX_INJECT_CARDS
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ModeToggleRow(
            title = VaporI18n.localize("经验库"),
            checked = automation.enabled,
            enabled = switchEnabled,
            onCheckedChange = { viewModel.applyAutomationEnabled(it) },
        )
        when {
            chatOnly -> ModeHintText(VaporI18n.localize("经验库仅在任务模式启动；当前是聊天模式，不参与注入也不提供经验工具"))
            !toolsEnabled -> ModeHintText(VaporI18n.localize("先开启「工具能力」后再打开经验库"))
            !automation.enabled -> ModeHintText(VaporI18n.localize("先打开上方的「经验库」开关后再勾选注入"))
            else -> ModeHintText(VaporI18n.localize("在下面勾选一条或多条经验卡，每轮任务会注入给模型参考"))
        }
        if (injectEnabled && atLimit) {
            ModeHintText(VaporI18n.localize("最多同时注入 ${AutomationSettings.MAX_INJECT_CARDS} 条，取消勾选后可换其他经验"))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporText(
                text = VaporI18n.localize("已有 ${experiences.size} 条经验"),
                modifier = Modifier.weight(1f),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
            if (injectEnabled) {
                VaporText(
                    text = VaporI18n.localize("已选择 $injectedCount 项"),
                    style = VaporType.Caption,
                    color = if (injectedCount > 0) VaporColors.Primary else VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (experiences.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                experiences.sortedByDescending { it.updatedAt }.forEach { record ->
                    val injected = record.id in injectedIds
                    val rowEnabled = injectEnabled && record.status != "archived" && (injected || !atLimit)
                    val interaction = rememberVaporInteractionSource()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(VaporCorners.Soft)
                            .background(VaporColors.SurfaceContainerLow)
                            .vaporClickable(interaction, enabled = rowEnabled) {
                                viewModel.setExperienceInjected(record.id, !injected)
                            }
                            .padding(start = 12.dp, end = 6.dp, top = 3.dp, bottom = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VaporText(
                            text = record.title,
                            modifier = Modifier.weight(1f),
                            style = ChatOptionLabelStyle,
                            color = if (rowEnabled) VaporColors.OnSurface else VaporColors.OnSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        VaporSwitch(
                            checked = injected,
                            onCheckedChange = { on -> viewModel.setExperienceInjected(record.id, on) },
                            enabled = rowEnabled,
                            contentDescription = record.title,
                        )
                    }
                }
            }
        } else {
            // 空态：没有经验卡时不再留一大片空白，说明经验卡会从哪里来。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                VaporEmptyState(
                    title = VaporI18n.localize("还没有经验卡"),
                    subtitle = VaporI18n.localize("完成任务后会自动提炼经验卡并保存在这里"),
                )
            }
        }
    }
}

/** 搜索引擎单选 chips（必应 / 百度 / Google / DuckDuckGo），流式排布不挤行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchEngineChips(
    selected: BrowserSearchEngine,
    onSelect: (BrowserSearchEngine) -> Unit,
    enabled: Boolean = true,
) {
    ChipRow {
        BrowserSearchEngine.entries.forEach { engine ->
            QuickMenuChip(
                label = engine.label,
                selected = engine == selected,
                enabled = enabled,
                onClick = { onSelect(engine) },
            )
        }
    }
}

/** 快捷菜单里的单选 chips 容器：流式排布，放不下自动换行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

/** 快捷菜单里的紧凑开关行：不再套设置页的大卡片，整块菜单更轻、更短；[enabled] 为 false 时置灰且不可点。 */
@Composable
internal fun ModeToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(VaporCorners.Soft)
            .background(VaporColors.SurfaceContainerLow)
            .vaporPressOverlay(interaction, enabled = enabled, color = VaporColors.StateOverlayHover)
            .vaporClickable(interaction, enabled = enabled) { onCheckedChange(!checked) }
            .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporText(
            text = title,
            modifier = Modifier.weight(1f),
            style = ChatOptionLabelStyle,
            color = VaporColors.OnSurface.copy(alpha = if (enabled) 1f else 0.42f),
            maxLines = 1,
        )
        VaporSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            contentDescription = title,
        )
    }
}

/** 快捷菜单里的一行小字说明（不新增控件）。 */
@Composable
internal fun ModeHintText(text: String, modifier: Modifier = Modifier) {
    VaporText(
        text = text,
        modifier = modifier.padding(horizontal = 4.dp),
        style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
        color = VaporColors.OnSurfaceVariant,
    )
}

@Composable
internal fun ModeSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
) {
    val style = VaporType.Caption.copy(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.6.sp,
    )
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaporText(
            text = text,
            style = style,
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
        if (trailing != null) {
            VaporText(
                text = trailing,
                style = style.copy(letterSpacing = 0.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun QuickMenuChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    VaporChip(
        text = label,
        selected = selected,
        small = true,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
    )
}

/**
 * 二维倾向开关：行是强度（倾向 / 仅），列是目标入口（如 联网搜索 / 内置浏览器、虚拟屏 / 前台）。
 * 2×2 矩阵，四格单选：选中格高亮；「自动」不在矩阵里，由分组标题旁的自动 chip 表示（此时四格全部未选中）。
 */
@Composable
private fun TendencyTwoAxisSwitch(
    rowLabels: List<String>,
    columnLabels: List<String>,
    selectedRow: Int?,
    selectedColumn: Int?,
    enabled: Boolean,
    onSelect: (row: Int, column: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        rowLabels.forEachIndexed { row, rowLabel ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporText(
                    text = rowLabel,
                    modifier = Modifier.width(TendencyAxisLabelWidth),
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
                columnLabels.forEachIndexed { column, columnLabel ->
                    TendencyAxisCell(
                        label = columnLabel,
                        selected = selectedRow == row && selectedColumn == column,
                        enabled = enabled,
                        onClick = { onSelect(row, column) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** 二维倾向开关的一格：胶囊单选格，选中用语义前景反白。 */
@Composable
private fun TendencyAxisCell(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = modifier
            .height(VaporSize.ChipSmallHeight)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(VaporCorners.Pill)
            .background(if (selected) VaporColors.SelectionFill else VaporColors.SurfaceContainer)
            .vaporPressOverlay(interaction, enabled)
            .vaporClickable(interaction, enabled, onClick),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = label,
            style = VaporType.Chip.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
            color = if (selected) VaporColors.OnSelectionFill else VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** 二维倾向开关左侧行标题（倾向 / 仅）的固定列宽。 */
private val TendencyAxisLabelWidth = 30.dp

@Composable
private fun ModeMoreRow(onClick: () -> Unit) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaporText(
            text = VaporI18n.localize("更多"),
            style = ChatOptionLabelStyle,
            color = VaporColors.Primary,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        VaporIcon(
            imageVector = VaporIcons.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = VaporColors.Primary,
        )
    }
}

/**
 * 下拉菜单定位：默认展开在顶栏正下方（顶部至少落在顶栏下沿 [minTopPx]，不再压住顶栏），
 * 右边缘与按钮 / 对话输入框右沿对齐，并夹在屏幕左右边距内；
 * openAbove 时居中在按钮正上方展开。
 * [rightInsetPx] 非空时（对话页下拉），面板右边缘改为对齐到「窗口右缘内缩 rightInsetPx」——
 * 也就是聊天输入框卡片的右沿，与输入框右侧对齐。
 */
private class ChatOptionsMenuPositionProvider(
    private val gapPx: Int,
    private val marginPx: Int,
    private val openAbove: Boolean = false,
    private val rightInsetPx: Int? = null,
    /** 顶栏下沿的窗口 y 坐标（px）：面板顶部不得高于这里，贴到顶栏正下方。 */
    private val minTopPx: Int = 0,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
        val x = if (openAbove) {
            (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(marginPx, maxX)
        } else {
            val rightEdge = rightInsetPx?.let { windowSize.width - it } ?: anchorBounds.right
            (rightEdge - popupContentSize.width).coerceIn(marginPx, maxX)
        }
        val y = if (openAbove) {
            (anchorBounds.top - popupContentSize.height - gapPx).coerceAtLeast(marginPx)
        } else {
            // 面板底部有「切换模式」区：屏幕不够高时整体上移，至少保证底部不超出窗口。
            val maxY = (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
            (anchorBounds.bottom + gapPx).coerceAtLeast(minTopPx).coerceAtMost(maxY)
        }
        return IntOffset(x, y)
    }
}

