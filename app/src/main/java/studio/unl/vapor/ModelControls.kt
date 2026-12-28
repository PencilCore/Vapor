// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.window.PopupProperties
import com.pencilcore.vapor.core.ThinkingLevel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLoadingIndicator
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporPressScale
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import kotlin.math.abs
import kotlin.math.roundToInt
import studio.unl.vapor.ui.theme.VaporCorners

/** 思考强度档位：一一对应 ThinkingLevel；可显示的档位由模型能力裁剪（见 ThinkingUi.kt）。 */
enum class EffortOption(val level: ThinkingLevel, val label: String, val desc: String) {
    OFF(ThinkingLevel.OFF, "关", "不启用思考，直接回答"),
    DEFAULT(ThinkingLevel.DEFAULT, "默认", "交给服务商默认策略，不发送强度参数"),
    MINIMAL(ThinkingLevel.MINIMAL, "极低", "最轻量的推理，近乎即时响应"),
    LOW(ThinkingLevel.LOW, "低", "快速响应，推理更轻量"),
    MEDIUM(ThinkingLevel.MEDIUM, "中", "兼顾速度与推理深度"),
    HIGH(ThinkingLevel.HIGH, "高", "更深入的推理，适合复杂问题"),
    XHIGH(ThinkingLevel.XHIGH, "极高", "面向复杂问题的更高推理深度"),
    MAX(ThinkingLevel.MAX, "最高", "最高推理深度，更慢且消耗更多 token");

    companion object {
        fun fromWire(value: String?): EffortOption =
            entries.firstOrNull { it.level.name.equals(value, ignoreCase = true) } ?: OFF
    }
}

/**
 * 输入区上方弹层（模型 / 命令 / 附件 / 上下文）的外边界规则：
 * 所有页面（含新对话首屏）都用输入框卡片在窗口里的实测矩形（左 / 上 / 宽，单位 px）定位，
 * 左右两条竖边都与卡片对齐、底部紧贴卡片顶边。
 */
internal val ComposerPopupVerticalGap = 0.dp

/**
 * 新建页底部按钮点开的模型 / 命令弹层使用的固定高度：
 * 弹层不做任何位移、不挤压输入框与其它元素，而是作为独立浮层直接悬浮在屏幕垂直中央；
 * 附件菜单和上下文用量菜单不参与（保持贴输入框上方、按内容自适应高度）。
 */
internal val ComposerIntroPopupHeight = 440.dp

/**
 * 弹层宽度 = 输入框卡片的实测像素宽（[anchorWidthPx]，窗口 px）。
 *
 * 不能先换算成 dp 再交给 Popup 布局：Popup 是独立窗口，Compose 在弹层里按系统密度重新提供
 * density（不继承 VaporDisplayScale 的界面缩放，界面缩放 100% 时约是 1 倍），同一个 dp 值在弹层里
 * 会按系统密度渲染，而输入框卡片已经被界面缩放折算过，弹层的 dp 往往比卡片实际显示得更大。
 * 这里直接按 px 定宽，与密度无关，
 * 模型 / 命令 / 附件 / 上下文四个弹层左右两条竖边都能和卡片严丝合缝。
 */
internal fun Modifier.composerPopupWidthPx(anchorWidthPx: Int): Modifier = layout { measurable, constraints ->
    val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth else anchorWidthPx
    val width = anchorWidthPx.coerceIn(constraints.minWidth, maxW)
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(width, placeable.height) { placeable.place(0, 0) }
}

private val ComposerPanelMaxListHeight = 300.dp
private val ComposerModelRowHeight = 40.dp
private val ComposerModelSectionLabelHeight = 20.dp
private val ComposerModelSectionDividerHeight = 11.dp
private val ComposerPanelEdge: Color get() = VaporColors.BorderSubtle
private val ComposerPanelDivider: Color get() = VaporColors.Hairline
private val ComposerRowPressed: Color get() = VaporColors.StateOverlayHover

// 模型选择列表右侧的品牌水印：仿设置页分组标题的幽灵图标（低透明度，下沉一半由卡片底边裁掉半截）。
private val ModelRowWatermarkSize = 56.dp
private const val ModelRowWatermarkAlpha = 0.16f
private val ModelRowWatermarkEndInset = 6.dp
private val ModelRowWatermarkReserve = 62.dp
private val ModelRowWatermarkDrop = 28.dp

// 思考强度滑条：胶囊轨道 + 圆角竖条滑块，刻度在轨道内，档位标签和说明在轨道下方；不设小标题。
private val EffortTrackHeight = 16.dp
private val EffortThumbSize = 34.dp

/** 滑块宽度：圆角竖条造型，加宽后更好按住拖动；彩色填充能露到当前档位刻度正下方。 */
private val EffortThumbWidth = 12.dp
private val EffortTrackRest: Color
    get() = VaporColors.EffortTrack
private val EffortBlueBright: Color
    get() = VaporColors.EffortBlueBright
private val EffortBlueDeep: Color
    get() = VaporColors.EffortBlueDeep
private val EffortVioletBright: Color
    get() = VaporColors.EffortVioletBright
private val EffortVioletDeep: Color
    get() = VaporColors.EffortVioletDeep

private val ModelPopupWidth = 248.dp
private const val SelectionConfirmMs = 140L

/**
 * 轨道里向右漂移的粒子。x 是起始位置（0..1），speed 只取 1 或 2：
 * 这样 [0,1) 相位回卷时位移正好是整数圈，循环无缝，不会出现跳帧。
 */
private data class EffortParticle(
    val x: Float,
    val y: Float,
    val radius: Float,
    val alpha: Float,
    val speed: Float,
)

private val EffortParticles: List<EffortParticle> = buildList {
    // 两层粒子：密集细尘打底，少量亮屑高速掠过；全部用固定序列生成，保证每次启动一致。
    var seed = 0x5EED2026
    fun next(): Float {
        seed = seed * 1103515245 + 12345
        return ((seed ushr 8) and 0xFFFF).toFloat() / 0xFFFF.toFloat()
    }
    repeat(46) { index ->
        val spark = index % 5 == 0
        add(
            EffortParticle(
                x = (index / 46f + next() * 0.02f) % 1f,
                y = (next() - 0.5f) * if (spark) 0.62f else 0.5f,
                radius = if (spark) 0.9f + next() * 0.7f else 0.45f + next() * 0.6f,
                alpha = if (spark) 0.55f + next() * 0.35f else 0.18f + next() * 0.42f,
                speed = when {
                    spark -> 2f
                    index % 3 == 0 -> 2f
                    else -> 1f
                },
            ),
        )
    }
}

// ── 品牌标记 ────────────────────────────────────────────────────────────────

@Composable
internal fun ModelBrandMark(
    providerName: String?,
    size: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    providerBaseUrl: String? = null,
    providerBrand: String? = null,
    modelId: String? = null,
) {
    val logoKey = ProviderBrand.resolveIconKey(
        brand = providerBrand,
        providerName = providerName,
        baseUrl = providerBaseUrl,
        modelId = modelId,
    )
    val letter = providerName?.trim()?.firstOrNull()?.uppercaseChar()?.toString()
    Box(
        modifier = modifier
            .size(size)
            .clip(VaporCorners.Soft)
            .then(
                if (logoKey == null) {
                    Modifier.background(if (letter != null) VaporColors.StateOverlayPress else VaporColors.SurfaceContainerHighest)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (logoKey != null) {
            ProviderLogo(logoKey = logoKey, size = size)
        } else if (letter != null) {
            VaporText(
                text = letter,
                style = VaporType.Caption.copy(
                    fontSize = (size.value * 0.44f).sp,
                    lineHeight = (size.value * 0.5f).sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
        } else {
            VaporIcon(
                imageVector = Icons.Outlined.Dns,
                contentDescription = null,
                modifier = Modifier.size(size * 0.56f),
                tint = VaporColors.Primary,
            )
        }
    }
}

/** 兼容旧调用（ProviderScreens 用 Int 尺寸）。 */
@Composable
fun ModelBrandMark(
    providerName: String,
    baseUrl: String,
    modifier: Modifier = Modifier,
    size: Int = 14,
    brand: String = "",
) {
    ModelBrandMark(
        providerName = providerName,
        size = size.dp,
        modifier = modifier,
        providerBaseUrl = baseUrl,
        providerBrand = brand,
    )
}

// ── 输入框胶囊 ───────────────────────────────────────────────────────────────

@Composable
fun ComposerModelPill(
    modelName: String,
    providerName: String,
    effortLabel: String,
    effortIsTop: Boolean,
    expanded: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** 当前模型支持思考时显示思考档位；非推理模型改为显示模型名。 */
    showEffort: Boolean = true,
    providerBaseUrl: String? = null,
    providerBrand: String? = null,
    modelId: String? = null,
) {
    val pillLabel = if (showEffort) effortLabel else modelName
    val interactionSource = rememberVaporInteractionSource()
    val background by animateColorAsState(
        targetValue = if (expanded) VaporColors.PrimaryTint else VaporColors.StateOverlayHover,
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.Standard),
        label = "composerPillBackground",
    )
    val borderColor by animateColorAsState(
        targetValue = if (expanded) VaporColors.Primary.copy(alpha = 0.55f) else VaporColors.BorderSubtle,
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.Standard),
        label = "composerPillBorder",
    )
    val labelColor by animateColorAsState(
        targetValue = when {
            showEffort && effortIsTop -> EffortVioletBright
            expanded -> VaporColors.Primary
            else -> VaporColors.OnSurfaceVariant
        },
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.Standard),
        label = "composerPillLabel",
    )
    Row(
        modifier = modifier
            .height(36.dp)
            .widthIn(min = 36.dp, max = 128.dp)
            .then(
                if (enabled) Modifier.vaporPressScale(interactionSource) else Modifier,
            )
            .clip(VaporCorners.Soft)
            .background(background)
            .border(1.dp, borderColor, VaporCorners.Soft)
            .then(
                if (enabled) Modifier.vaporClickable(interactionSource, onClick = onClick) else Modifier,
            )
            .padding(horizontal = 9.dp)
            .semantics {
                contentDescription = if (showEffort) {
                    VaporI18n.localize("模型：$modelName，思考强度：${VaporI18n.localize(effortLabel)}")
                } else {
                    VaporI18n.localize("模型：$modelName")
                }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ModelBrandMark(
            providerName = providerName,
            size = 17.dp,
            providerBaseUrl = providerBaseUrl,
            providerBrand = providerBrand,
            modelId = modelId ?: modelName,
        )
        VaporText(
            text = pillLabel,
            style = VaporType.Caption.copy(
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = labelColor,
            maxLines = 1,
        )
    }
}

// ── 弹层定位 ────────────────────────────────────────────────────────────────

internal class InputPopupPositionProvider(
    private val anchorLeftPx: Int,
    private val anchorWidthPx: Int,
    private val inputContainerTopPx: Int,
    private val popupMarginPx: Int,
    private val alignEnd: Boolean = false,
    /** true 时忽略 [inputContainerTopPx]，弹层自身垂直中心对齐屏幕（窗口）垂直中心，浮在所有元素之上。 */
    private val centerVertical: Boolean = false,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        // 直接按输入框卡片在窗口里的实测左沿 / 宽度定位，不再假设卡片一定等于「窗口宽 − 固定留白」，
        // 这样小帮手面板、圆角 / 挖孔屏或分屏下弹层也能和聊天框严丝合缝对齐。
        val requestedX = if (alignEnd) {
            anchorLeftPx + anchorWidthPx - popupContentSize.width
        } else {
            anchorLeftPx
        }
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val requestedY = if (centerVertical) {
            (windowSize.height - popupContentSize.height) / 2
        } else {
            inputContainerTopPx - popupContentSize.height - popupMarginPx
        }
        val maxY = windowSize.height - popupContentSize.height - popupMarginPx
        val minY = popupMarginPx.coerceAtMost(maxY.coerceAtLeast(0))
        return IntOffset(
            x = requestedX.coerceIn(0, maxX),
            y = requestedY.coerceIn(minY, maxY.coerceAtLeast(minY)),
        )
    }
}

// ── 快捷弹层 ────────────────────────────────────────────────────────────────

@Composable
fun ComposerModelPopup(
    anchorLeftPx: Int,
    anchorTopPx: Int,
    anchorWidthPx: Int,
    settings: VaporSettings,
    onSelectModel: (providerId: String, modelId: String) -> Unit,
    onOpenAllModels: () -> Unit,
    onSelectEffort: (EffortOption) -> Unit,
    onDismissRequest: () -> Unit,
    onTogglePin: ((providerId: String, modelId: String) -> Unit)? = null,
    /**
     * 新建页首屏的独立浮层模式：固定高度 [ComposerIntroPopupHeight]（列表吃掉剩余高度），
     * 弹层自身直接悬浮在屏幕垂直中央，不挤压 / 不移动输入框与其它元素（对话页内仍贴输入框上方按内容自适应）。
     */
    floatCentered: Boolean = false,
) {
    var entered by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    LaunchedEffect(closing) {
        if (closing) {
            delay(160)
            onDismissRequest()
        }
    }
    val shown = entered && !closing
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(if (shown) 150 else 110, easing = LinearEasing),
        label = "composerPanelAlpha",
    )
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (shown) 260 else 160,
            easing = if (shown) VaporMotion.EmphDecelerate else VaporMotion.EmphAccelerate,
        ),
        label = "composerPanelProgress",
    )
    val density = LocalDensity.current
    // 与输入框卡片同宽、左右沿对齐；普通模式底部紧贴卡片顶边，floatCentered 时垂直中心对齐屏幕中心。
    // 宽度按 px 定宽，见 composerPopupWidthPx 的说明。
    val positionProvider = remember(anchorLeftPx, anchorTopPx, anchorWidthPx, density, floatCentered) {
        InputPopupPositionProvider(
            anchorLeftPx = anchorLeftPx,
            anchorWidthPx = anchorWidthPx,
            inputContainerTopPx = anchorTopPx,
            popupMarginPx = with(density) { ComposerPopupVerticalGap.roundToPx() },
            centerVertical = floatCentered,
        )
    }
    val requestClose = { if (!closing) closing = true }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = { requestClose() },
        properties = PopupProperties(focusable = true),
    ) {
        val currentProvider = settings.activeProvider
        val currentModel = settings.activeModel
        val effortOptions = remember(settings.providers, settings.selectedProviderId, settings.selectedModelId) {
            effortOptionsFor(currentProvider, currentModel)
        }
        val shownEffort = EffortOption.fromWire(effectiveEffortLevel(settings).name)

        Column(
            modifier = Modifier
                .composerPopupWidthPx(anchorWidthPx)
                .then(if (floatCentered) Modifier.height(ComposerIntroPopupHeight) else Modifier)
                .graphicsLayer {
                    this.alpha = alpha
                    val s = 0.98f + 0.02f * progress
                    scaleX = s
                    scaleY = s
                    translationY = (1f - progress) * 10.dp.toPx()
                    transformOrigin = if (floatCentered) TransformOrigin(0.5f, 0.5f) else TransformOrigin(0f, 1f)
                }
                .clip(VaporCorners.Soft)
                .background(VaporColors.PopoverSurface)
                .border(1.dp, ComposerPanelEdge, VaporCorners.Soft)
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 8.dp),
        ) {
            PopupStagger(index = 0, closing = closing) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporText(
                        text = "模型",
                        style = VaporType.Caption.copy(
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp,
                        ),
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    val moreInteraction = rememberVaporInteractionSource()
                    Box(
                        modifier = Modifier
                            .vaporClickable(moreInteraction, onClick = onOpenAllModels)
                            .padding(horizontal = 2.dp),
                    ) {
                        VaporText(
                            text = "全部模型",
                            style = VaporType.Caption,
                            color = VaporColors.Primary,
                            maxLines = 1,
                        )
                    }
                }
            }

            val entries = remember(settings.providers, settings.recentModels, settings.pinnedModels, settings.selectedProviderId, settings.selectedModelId) {
                settings.enabledGroups.flatMap { (provider, models) ->
                    models.map { model -> provider to model }
                }
            }
            val pinnedEntries = remember(settings.providers, settings.pinnedModels, settings.selectedProviderId, settings.selectedModelId) {
                settings.pinnedModelEntries()
            }
            val pinnedKeys = remember(pinnedEntries) {
                pinnedEntries.map { (provider, model) -> provider.id to model.modelId }.toSet()
            }
            val recentEntries = remember(settings.providers, settings.recentModels, settings.pinnedModels, pinnedKeys, settings.selectedProviderId, settings.selectedModelId) {
                settings.recentModelEntries().filterNot { (provider, model) -> (provider.id to model.modelId) in pinnedKeys }
            }
            val recentKeys = remember(recentEntries) {
                recentEntries.map { (provider, model) -> provider.id to model.modelId }.toSet()
            }
            // 最近使用顺序即使用频率：recentModels 越靠前越常用；置顶固定最上方，其次最近使用，其余按频率排。
            val recentRank = remember(settings.recentModels) {
                settings.recentModels.mapIndexed { index, ref -> (ref.providerId to ref.modelId) to index }.toMap()
            }
            val restEntries = remember(entries, recentKeys, pinnedKeys, recentRank) {
                entries.filterNot { (provider, model) ->
                    val key = provider.id to model.modelId
                    key in pinnedKeys || key in recentKeys
                }.sortedBy { (provider, model) -> recentRank[provider.id to model.modelId] ?: Int.MAX_VALUE }
            }
            // 固定高度时列表槽位吃掉标题与思考强度控制之间的全部剩余高度（内容少不塌、内容多内部滚动）；
            // 否则保持原来的自适应高度（最多 [ComposerPanelMaxListHeight]）。
            Box(
                modifier = if (floatCentered) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxWidth(),
            ) {
                if (entries.isEmpty()) {
                    VaporEmptyState(title = "未找到匹配的模型")
                } else {
                    ComposerModelPopupList(
                        pinnedEntries = pinnedEntries,
                        recentEntries = recentEntries,
                        entries = restEntries,
                        selectedProviderId = currentProvider?.id,
                        selectedModelId = currentModel?.modelId,
                        closing = closing,
                        onModelSelected = { providerId, modelId -> onSelectModel(providerId, modelId) },
                        onTogglePin = onTogglePin,
                        fillHeight = floatCentered,
                    )
                }
            }

            // 非推理模型整块隐藏（没有可调档位）；其余只显示模型真正支持的档位。
            if (effortOptions.isNotEmpty()) {
                PopupStagger(index = 0, closing = closing, delayMillis = 110) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp, bottom = 8.dp)
                            .height(1.dp)
                            .background(ComposerPanelDivider),
                    )
                }
                PopupStagger(index = 0, closing = closing, delayMillis = 150) {
                    Column {
                        ComposerEffortControl(
                            options = effortOptions,
                            effort = shownEffort,
                            onEffortChange = onSelectEffort,
                            enabled = true,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PopupStagger(
    index: Int,
    closing: Boolean,
    delayMillis: Long = minOf(index, 6) * 22L,
    content: @Composable () -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (delayMillis > 0) delay(delayMillis)
        shown = true
    }
    val p by animateFloatAsState(
        targetValue = if (shown && !closing) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (closing) 100 else 220,
            easing = VaporMotion.EmphDecelerate,
        ),
        label = "composerPopupStagger",
    )
    Box(
        modifier = Modifier.graphicsLayer {
            alpha = p
            translationY = (1f - p) * 6.dp.toPx()
        },
    ) {
        content()
    }
}

@Composable
private fun ComposerModelPopupList(
    entries: List<Pair<ProviderProfile, ProviderModel>>,
    selectedProviderId: String?,
    selectedModelId: String?,
    closing: Boolean,
    onModelSelected: (String, String) -> Unit,
    pinnedEntries: List<Pair<ProviderProfile, ProviderModel>> = emptyList(),
    recentEntries: List<Pair<ProviderProfile, ProviderModel>> = emptyList(),
    onTogglePin: ((String, String) -> Unit)? = null,
    /** 撑满父容器给定的高度（新建页固定高度弹层的列表槽位）；false 时按内容自适应、最多 [ComposerPanelMaxListHeight]。 */
    fillHeight: Boolean = false,
) {
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val hasPinned = pinnedEntries.isNotEmpty()
    val hasRecent = recentEntries.isNotEmpty()
    val hasRest = entries.isNotEmpty()
    LaunchedEffect(Unit) {
        val rowPx = with(density) { ComposerModelRowHeight.toPx() }
        val labelPx = with(density) { ComposerModelSectionLabelHeight.toPx() }
        val dividerPx = with(density) { ComposerModelSectionDividerHeight.toPx() }
        val viewportPx = with(density) { ComposerPanelMaxListHeight.toPx() }
        fun indexOf(list: List<Pair<ProviderProfile, ProviderModel>>) =
            list.indexOfFirst { (p, m) -> p.id == selectedProviderId && m.modelId == selectedModelId }
        var cursorPx = 0f
        var offsetPx = -1f
        if (hasPinned) {
            val index = indexOf(pinnedEntries)
            if (index >= 0) offsetPx = cursorPx + labelPx + index * rowPx
            cursorPx += labelPx + pinnedEntries.size * rowPx
            if (hasRecent || hasRest) cursorPx += dividerPx
        }
        if (hasRecent) {
            if (offsetPx < 0f) {
                val index = indexOf(recentEntries)
                if (index >= 0) offsetPx = cursorPx + labelPx + index * rowPx
            }
            cursorPx += labelPx + recentEntries.size * rowPx
            if (hasRest) cursorPx += dividerPx
        }
        if (offsetPx < 0f && hasRest) {
            val index = indexOf(entries)
            if (index >= 0) {
                if (hasPinned || hasRecent) cursorPx += labelPx
                offsetPx = cursorPx + index * rowPx
            }
        }
        val target = ((offsetPx.coerceAtLeast(0f)) - viewportPx / 2f + rowPx / 2f).coerceAtLeast(0f)
        scrollState.scrollTo(target.roundToInt())
    }
    val fadeTop = scrollState.value > 2
    val fadeBottom = scrollState.maxValue > 2 && scrollState.maxValue - scrollState.value > 2
    val pinnedKeys = remember(pinnedEntries) {
        pinnedEntries.map { (p, m) -> p.id to m.modelId }.toSet()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (fillHeight) Modifier.fillMaxHeight() else Modifier.heightIn(max = ComposerPanelMaxListHeight))
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                if (fadeTop || fadeBottom) {
                    val fade = 22.dp.toPx()
                    val h = size.height.coerceAtLeast(1f)
                    val brush = Brush.verticalGradient(
                        0f to if (fadeTop) Color.Transparent else Color.Black,
                        (fade / h).coerceAtMost(0.5f) to Color.Black,
                        (1f - fade / h).coerceAtLeast(0.5f) to Color.Black,
                        1f to if (fadeBottom) Color.Transparent else Color.Black,
                    )
                    drawRect(brush = brush, blendMode = BlendMode.DstIn)
                }
            }
            .verticalScroll(scrollState),
    ) {
        var staggerIndex = 0
        if (hasPinned) {
            ComposerModelSectionLabel("置顶")
            pinnedEntries.forEach { (provider, model) ->
                PopupStagger(index = staggerIndex++, closing = closing) {
                    ComposerModelRow(
                        providerName = provider.name,
                        providerBaseUrl = provider.baseUrl,
                        providerBrand = provider.brand,
                        model = model,
                        selected = provider.id == selectedProviderId && model.modelId == selectedModelId,
                        pinned = true,
                        onTogglePin = onTogglePin?.let { toggle -> { toggle(provider.id, model.modelId) } },
                        onClick = { onModelSelected(provider.id, model.modelId) },
                    )
                }
            }
            if (hasRecent || hasRest) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp)
                        .height(1.dp)
                        .background(ComposerPanelDivider),
                )
            }
        }
        if (hasRecent) {
            ComposerModelSectionLabel("最近使用")
            recentEntries.forEach { (provider, model) ->
                PopupStagger(index = staggerIndex++, closing = closing) {
                    ComposerModelRow(
                        providerName = provider.name,
                        providerBaseUrl = provider.baseUrl,
                        providerBrand = provider.brand,
                        model = model,
                        selected = provider.id == selectedProviderId && model.modelId == selectedModelId,
                        pinned = false,
                        onTogglePin = onTogglePin?.let { toggle -> { toggle(provider.id, model.modelId) } },
                        onClick = { onModelSelected(provider.id, model.modelId) },
                    )
                }
            }
            if (hasRest) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp)
                        .height(1.dp)
                        .background(ComposerPanelDivider),
                )
                ComposerModelSectionLabel("其他模型")
            }
        }
        entries.forEach { (provider, model) ->
            PopupStagger(index = staggerIndex++, closing = closing) {
                ComposerModelRow(
                    providerName = provider.name,
                    providerBaseUrl = provider.baseUrl,
                    providerBrand = provider.brand,
                    model = model,
                    selected = provider.id == selectedProviderId && model.modelId == selectedModelId,
                    pinned = (provider.id to model.modelId) in pinnedKeys,
                    onTogglePin = onTogglePin?.let { toggle -> { toggle(provider.id, model.modelId) } },
                    onClick = { onModelSelected(provider.id, model.modelId) },
                )
            }
        }
    }
}

/** 弹层里「最近使用」「其他模型」的分组小标题。 */
@Composable
private fun ComposerModelSectionLabel(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(ComposerModelSectionLabelHeight)
            .padding(start = 8.dp, end = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        VaporText(
            text = text,
            style = VaporType.Caption.copy(
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
            ),
            color = VaporColors.TextTertiary,
            maxLines = 1,
        )
    }
}

@Composable
private fun ComposerModelRow(
    providerName: String,
    model: ProviderModel,
    selected: Boolean,
    onClick: () -> Unit,
    providerBaseUrl: String? = null,
    providerBrand: String? = null,
    pinned: Boolean = false,
    onTogglePin: (() -> Unit)? = null,
) {
    val interactionSource = rememberVaporInteractionSource()
    val checkAlpha by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(VaporMotion.DurationControl, easing = LinearEasing),
        label = "composerModelCheckAlpha",
    )
    val checkScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0.55f,
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.EmphDecelerate),
        label = "composerModelCheckScale",
    )
    val background by animateColorAsState(
        targetValue = if (selected) VaporColors.PrimaryTint else Color.Transparent,
        animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "composerModelRowBg",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ComposerModelRowHeight)
            .clip(VaporCorners.Soft)
            .background(background)
            .then(Modifier.vaporPressOverlay(interactionSource, color = ComposerRowPressed))
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        ModelBrandMark(
            providerName = providerName,
            size = 18.dp,
            providerBaseUrl = providerBaseUrl,
            providerBrand = providerBrand,
            modelId = model.modelId,
        )
        VaporText(
            text = model.title,
            modifier = Modifier.weight(1f),
            style = VaporType.BodySmall.copy(
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            ),
            color = if (selected) VaporColors.Primary else VaporColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // 一级菜单混排各服务商的模型：行右侧带一行小字标明所属分组（服务商），补足二级界面左栏的分组信息。
        VaporText(
            text = providerName.trim().ifBlank { "未命名服务商" },
            modifier = Modifier.widthIn(max = 84.dp),
            style = VaporType.Caption.copy(
                fontSize = 11.sp,
                lineHeight = 14.sp,
            ),
            color = VaporColors.TextTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (checkAlpha > 0f) {
            VaporIcon(
                imageVector = VaporIcons.Check,
                contentDescription = VaporI18n.localize("当前模型"),
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer {
                        alpha = checkAlpha
                        scaleX = checkScale
                        scaleY = checkScale
                    },
                tint = VaporColors.Primary,
            )
        }
        if (onTogglePin != null) {
            ModelPinButton(
                pinned = pinned,
                onToggle = onTogglePin,
                buttonSize = 28.dp,
                iconSize = 15.dp,
            )
        }
    }
}

// ── 思考强度分档滑条 ─────────────────────────────────────────────────────────

@Composable
private fun ComposerEffortControl(
    options: List<EffortOption>,
    effort: EffortOption,
    onEffortChange: (EffortOption) -> Unit,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    val maxIndex = (options.size - 1).coerceAtLeast(0)
    val maxIndexF = maxIndex.toFloat().coerceAtLeast(1f)
    val selectedIndex = remember(options, effort) {
        val direct = options.indexOf(effort)
        val resolved = if (direct >= 0) {
            direct
        } else {
            options.indices.minByOrNull { index -> abs(options[index].ordinal - effort.ordinal) } ?: 0
        }
        resolved.coerceIn(0, maxIndex)
    }
    val shownEffort = options[selectedIndex]
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val insetPx = with(density) { EffortThumbWidth.toPx() / 2f }

    val position = remember(options.size) { Animatable(selectedIndex.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    val dragValue = remember(options.size) { mutableFloatStateOf(selectedIndex.toFloat()) }
    val scope = rememberCoroutineScope()
    val flow = rememberInfiniteTransition(label = "effortFlow").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "effortFlowPhase",
    )

    LaunchedEffect(selectedIndex, options.size) {
        if (!dragging) {
            dragValue.floatValue = selectedIndex.toFloat()
            if (position.value != selectedIndex.toFloat()) {
                position.animateTo(
                    targetValue = selectedIndex.toFloat(),
                    animationSpec = spring(
                        dampingRatio = 0.82f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }
        }
    }

    val violet by animateFloatAsState(
        targetValue = if (selectedIndex == maxIndex) 1f else 0f,
        animationSpec = tween(220, easing = VaporMotion.Standard),
        label = "effortViolet",
    )
    val thumbScale by animateFloatAsState(
        targetValue = if (dragging) 1.08f else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow),
        label = "effortThumbScale",
    )

    // 手势闭包只创建一次，始终通过 rememberUpdatedState 读取最新的档位与回调；
    // 否则重组合后旧闭包仍拿首次的 effort 做去重，会出现「先跳到第二档就停住」的问题。
    val latestEffort = rememberUpdatedState(effort)
    val latestOnEffortChange = rememberUpdatedState(onEffortChange)
    val latestSelectedIndex = rememberUpdatedState(selectedIndex)
    val commit: (Int) -> Unit = remember(options) {
        { index ->
            val target = options[index.coerceIn(0, maxIndex)]
            if (target != latestEffort.value) latestOnEffortChange.value(target)
        }
    }

    // 滑条手势：进入时 remember 一次、不随重组更换实例，避免重组合打断进行中的拖动；
    // 自己跟踪指针直到抬起，每次位置变化都直接按 x 落档。
    val sliderGesture = remember(maxIndex) {
        Modifier.pointerInput(maxIndex) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                val inset = EffortThumbWidth.toPx() / 2f
                val usable = (size.width.toFloat() - inset * 2f).coerceAtLeast(1f)
                fun fractionAt(x: Float): Float = ((x - inset) / usable).coerceIn(0f, 1f)
                fun indexAt(x: Float): Int = (fractionAt(x) * maxIndex).roundToInt().coerceIn(0, maxIndex)

                dragging = true
                dragValue.floatValue = fractionAt(down.position.x) * maxIndex
                var completed = false
                try {
                    var last = indexAt(down.position.x)
                    if (last != latestSelectedIndex.value) {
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
                    // 手势被系统/重组打断时也要复位，否则滑块会停在两档之间。
                    if (!completed) dragging = false
                }
            }
        }
    }

    // 不设小标题：直接以轨道开头，当前档位由下方加粗的档位标签体现。
    Column(modifier = Modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
                .then(if (enabled) sliderGesture else Modifier)
                .semantics {
                    contentDescription = VaporI18n.localize("思考强度：${VaporI18n.localize(shownEffort.label)}")
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = selectedIndex.toFloat(),
                        range = 0f..maxIndexF,
                        steps = (maxIndex - 1).coerceAtLeast(0),
                    )
                    setProgress { targetValue ->
                        if (enabled) commit(targetValue.roundToInt())
                        true
                    }
                },
        ) {
            val current = if (dragging) dragValue.floatValue else position.value
            val trackH = EffortTrackHeight.toPx()
            val trackRadius = CornerRadius(trackH / 2f, trackH / 2f)
            val cy = size.height / 2f
            val startX = insetPx
            val endX = (size.width - insetPx).coerceAtLeast(startX + 1f)
            val span = endX - startX
            val fraction = (current / maxIndexF).coerceIn(0f, 1f)
            val thumbX = startX + span * fraction
            // 胶囊轨道：两端半圆，和 VaporUI 的滑轨 / 分段控件保持同一种圆角语言。
            drawRoundRect(
                color = EffortTrackRest,
                topLeft = Offset(startX, cy - trackH / 2f),
                size = Size(span, trackH),
                cornerRadius = trackRadius,
            )

            if (fraction > 0.002f) {
                val fillWidth = (span * fraction).coerceAtLeast(trackH)
                val fillEnd = startX + fillWidth
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            lerp(EffortBlueBright, EffortVioletBright, violet),
                            lerp(EffortBlueDeep, EffortVioletDeep, violet),
                        ),
                        startX = startX,
                        endX = fillEnd.coerceAtLeast(startX + trackH * 2.4f),
                    ),
                    topLeft = Offset(startX, cy - trackH / 2f),
                    size = Size(fillWidth, trackH),
                    cornerRadius = trackRadius,
                )
            }

                if (fraction > 0.002f) {
                val phase = flow.value
                val brightness = 0.28f + 0.72f * violet
                clipRect(
                    left = startX,
                    top = 0f,
                    right = startX + span * fraction,
                    bottom = size.height,
                ) {
                    EffortParticles.forEach { particle ->
                        val travel = (particle.x + phase * particle.speed) % 1f
                        drawCircle(
                            color = Color.White.copy(alpha = particle.alpha * brightness),
                            radius = particle.radius.dp.toPx(),
                            center = Offset(
                                x = startX + span * travel,
                                y = cy + particle.y * trackH,
                            ),
                        )
                    }
                }
            }

            val activeIndex = current.roundToInt().coerceIn(0, maxIndex)
            for (i in 0..maxIndex) {
                val x = startX + span * (i / maxIndexF)
                val passed = i / maxIndexF <= fraction + 0.001f
                // 刻度做成轨道内的细竖条，不再是轨道上方的圆点。
                val tickWidth = if (i == activeIndex) 2.4.dp.toPx() else 1.6.dp.toPx()
                val tickHeight = trackH * if (i == activeIndex) 0.74f else 0.5f
                drawRect(
                    color = VaporColors.OnMedia.copy(alpha = if (passed) 0.94f else 0.30f),
                    topLeft = Offset(x - tickWidth / 2f, cy - tickHeight / 2f),
                    size = Size(tickWidth, tickHeight),
                )
            }

            if (violet > 0.01f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            EffortVioletDeep.copy(alpha = 0.36f * violet),
                            Color.Transparent,
                        ),
                        center = Offset(thumbX, cy),
                        radius = 32.dp.toPx(),
                    ),
                    radius = 32.dp.toPx(),
                    center = Offset(thumbX, cy),
                )
            }

            val thumbW = EffortThumbWidth.toPx()
            val thumbH = EffortThumbSize.toPx() * thumbScale
            val thumbRadius = CornerRadius(thumbW / 2f, thumbW / 2f)
            // 圆角竖条滑块：只带一层下投影把它从轨道上托起来。
            drawRoundRect(
                color = Color.Black.copy(alpha = 0.50f),
                topLeft = Offset(thumbX - thumbW / 2f, cy - thumbH / 2f + 1.5.dp.toPx()),
                size = Size(thumbW, thumbH),
                cornerRadius = thumbRadius,
            )
            drawRoundRect(
                color = VaporColors.OnMedia,
                topLeft = Offset(thumbX - thumbW / 2f, cy - thumbH / 2f),
                size = Size(thumbW, thumbH),
                cornerRadius = thumbRadius,
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
        ) {
            val labelWidth = if (maxIndex >= 7) 34.dp else 44.dp
            val trackInset = EffortThumbWidth / 2
            val trackSpan = (maxWidth - EffortThumbWidth).coerceAtLeast(0.dp)
            for (i in 0..maxIndex) {
                val option = options[i]
                val active = i == selectedIndex
                val color by animateColorAsState(
                    targetValue = when {
                        active && i == maxIndex -> EffortVioletBright
                        active -> VaporColors.OnSurface
                        else -> VaporColors.TextTertiary
                    },
                    animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Standard),
                    label = "effortTickColor$i",
                )
                val centerX = trackInset + trackSpan * (i / maxIndexF)
                val x = centerX - labelWidth / 2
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
                    contentAlignment = Alignment.Center,
                ) {
                    VaporText(
                        text = option.label,
                        style = VaporType.Caption.copy(
                            fontSize = if (maxIndex >= 7) 10.sp else 11.sp,
                            lineHeight = 14.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        ),
                        color = color,
                        maxLines = 1,
                    )
                }
            }
        }

        // 轨道下方保留当前档位说明，拖动时跟着档位切换。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp)
                .height(16.dp),
        ) {
            AnimatedContent(
                targetState = shownEffort,
                transitionSpec = {
                    (fadeIn(tween(180, easing = VaporMotion.Decelerate)) +
                        slideInVertically(tween(190, easing = VaporMotion.Decelerate)) { it / 2 }) togetherWith
                        (fadeOut(tween(100, easing = VaporMotion.Accelerate)) +
                            slideOutVertically(tween(110, easing = VaporMotion.Accelerate)) { -it / 2 })
                },
                label = "effortDescription",
            ) { value ->
                VaporText(
                    text = VaporI18n.localize(value.desc),
                    style = VaporType.Caption.copy(
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                    ),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ── 模型页面统一组件（服务商页 / 选择模型弹层共用） ──────────────────────────

/** 模型行尾的置顶开关：已置顶为主色淡底 + 主色图标，未置顶为灰色图标，点击即切换。 */
@Composable
internal fun ModelPinButton(
    pinned: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    buttonSize: Dp = 32.dp,
    iconSize: Dp = 16.dp,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = modifier
            .size(buttonSize)
            .clip(VaporCorners.Soft)
            .background(if (pinned) VaporColors.PrimaryTint else Color.Transparent)
            .then(Modifier.vaporPressOverlay(interaction, color = VaporColors.StateOverlayHover))
            .vaporClickable(interaction, onClick = onToggle)
            .semantics { contentDescription = VaporI18n.localize(if (pinned) "取消置顶" else "置顶模型") },
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = Icons.Outlined.PushPin,
            contentDescription = null,
            modifier = Modifier.size(iconSize),
            tint = if (pinned) VaporColors.Primary else VaporColors.TextTertiary,
        )
    }
}

/**
 * 服务商 / 模型页统一的品牌徽标：主色 12% 浅底圆角块 + 品牌图标，尺寸与底色对齐设置页的
 * SettingsIconBadge；匹配不到品牌图标时依次回退首字母、DNS 图标。
 */
@Composable
internal fun ModelBrandBadge(
    providerName: String?,
    modifier: Modifier = Modifier,
    size: Dp = 34.dp,
    providerBaseUrl: String? = null,
    providerBrand: String? = null,
    modelId: String? = null,
    dimmed: Boolean = false,
) {
    val logoKey = ProviderBrand.resolveIconKey(
        brand = providerBrand,
        providerName = providerName,
        baseUrl = providerBaseUrl,
        modelId = modelId,
    )
    val letter = providerName?.trim()?.firstOrNull()?.uppercaseChar()?.toString()
    val tint = VaporColors.Primary
    Box(
        modifier = modifier
            .size(size)
            .clip(VaporCorners.Soft)
            .background(tint.copy(alpha = if (dimmed) 0.06f else 0.12f))
            .then(if (dimmed) Modifier.alpha(0.55f) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        when {
            logoKey != null -> ProviderLogo(logoKey = logoKey, size = size * 0.56f, tint = tint)
            letter != null -> VaporText(
                text = letter,
                style = VaporType.Caption.copy(
                    fontSize = (size.value * 0.44f).sp,
                    lineHeight = (size.value * 0.5f).sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = tint,
                maxLines = 1,
            )
            else -> VaporIcon(
                imageVector = Icons.Outlined.Dns,
                contentDescription = null,
                modifier = Modifier.size(size * 0.56f),
                tint = tint,
            )
        }
    }
}

/** 弹层里可点选列表的卡片：比弹层底略亮一档 + 细描边 + 8dp 圆角，与主界面筛选面板的卡片一致。 */
@Composable
internal fun ModelPickCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.SurfaceContainerHigh)
            .border(1.dp, VaporColors.BorderSubtle, VaporCorners.Soft),
        content = content,
    )
}

/** 卡片内相邻两行之间的细分隔线（左右与行内边距对齐）。 */
@Composable
internal fun ModelPickDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .height(1.dp)
            .background(VaporColors.Hairline),
    )
}

/** 弹层内的分区标题：可选 15dp 图标 / 品牌标 + 13sp 标签 + 右侧计数，与主界面筛选面板的分区标题同一规格。 */
@Composable
internal fun ModelPickGroupLabel(
    text: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
    icon: ImageVector? = null,
    logoKey: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when {
            logoKey != null -> ProviderLogo(logoKey = logoKey, size = 15.dp)
            icon != null -> VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = VaporColors.OnSurfaceVariant,
            )
            else -> {}
        }
        VaporText(
            text = text,
            modifier = Modifier.weight(1f),
            style = VaporType.Caption.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (count != null) {
            VaporText(
                text = count.toString(),
                style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

/**
 * 模型选择行：对齐主界面筛选面板的文件夹行——
 * 选中态 = 主色淡底 + 主色半粗标题 + 头像角标勾；行高随内容自适应（带 meta 时两行）。
 * 服务商详情页的模型列表与「选择模型」弹层共用这一行。
 *
 * 弹层右栏在窄屏上只有约 200dp：勾收到品牌徽标角上、按钮 / 间距 / 徽标收紧，
 * 标题允许两行且字号与一级菜单对齐（14sp），meta 与能力图标用 FlowRow 放不下自动换行，
 * 不再把模型名和上下文长度截成省略号。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelPickRow(
    providerName: String,
    model: ProviderModel,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    providerBaseUrl: String? = null,
    providerBrand: String? = null,
    meta: String? = null,
    showCheck: Boolean = true,
    showCapabilityIcons: Boolean = true,
    dimmed: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val interaction = rememberVaporInteractionSource()
    val background by animateColorAsState(
        targetValue = if (selected) VaporColors.PrimaryTint else Color.Transparent,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "modelPickRowBg",
    )
    val accent by animateColorAsState(
        targetValue = when {
            selected -> VaporColors.Primary
            dimmed -> VaporColors.OnSurfaceVariant
            else -> VaporColors.OnSurface
        },
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "modelPickRowAccent",
    )
    val capabilityIcons = if (showCapabilityIcons) {
        ModelCapabilities.options.mapNotNull { option ->
            if (option.id !in model.capabilities) return@mapNotNull null
            capIcon(option.id)?.let { option to it }
        }
    } else {
        emptyList()
    }
    val hasMetaLine = !meta.isNullOrBlank() || capabilityIcons.isNotEmpty()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .background(background)
            .then(Modifier.vaporPressOverlay(interaction, color = VaporColors.StateOverlayHover))
            .vaporClickable(interaction, onClick = onClick)
            .padding(start = 10.dp, end = if (trailing != null) 0.dp else 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(modifier = Modifier.size(28.dp)) {
            ModelBrandBadge(
                providerName = providerName,
                size = 28.dp,
                providerBaseUrl = providerBaseUrl,
                providerBrand = providerBrand,
                modelId = model.modelId,
                dimmed = dimmed,
            )
            if (selected && showCheck) {
                // 勾不再单独占一列：缩小成主色圆形角标压在品牌徽标右下角，给模型名腾出整列宽度。
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 3.dp, y = 3.dp)
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(VaporColors.Primary),
                    contentAlignment = Alignment.Center,
                ) {
                    VaporIcon(
                        imageVector = VaporIcons.Check,
                        contentDescription = VaporI18n.localize("当前模型"),
                        modifier = Modifier.size(9.dp),
                        tint = VaporColors.OnPrimary,
                    )
                }
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            VaporText(
                text = model.title,
                style = VaporType.BodySmall.copy(
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = accent,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (hasMetaLine) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!meta.isNullOrBlank()) {
                        VaporText(
                            text = meta,
                            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                            color = VaporColors.TextTertiary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (capabilityIcons.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            capabilityIcons.forEach { (option, icon) ->
                                VaporIcon(
                                    imageVector = icon,
                                    contentDescription = option.label,
                                    modifier = Modifier.size(13.dp),
                                    tint = VaporColors.TextTertiary,
                                )
                            }
                        }
                    }
                }
            }
        }
        trailing?.invoke()
    }
}

// ── 选择模型弹层 ─────────────────────────────────────────────────────────────

// 左栏服务商列宽：按当前列表里最长的服务商名实测宽度自适应（夹在上下限内）——
// 短名字（如 oc）不白占右栏宽度，长名字（如 自定义服务商）尽量一行放下；超过上限时行内最多换两行。
private val ProviderColumnMinWidth = 112.dp
private val ProviderColumnMaxWidth = 136.dp
// 左栏列的固定占用：列表左右内边距 12+6 + 行左右内边距 6+6 + 徽标 24 + 间距 6 + 量字余量 4。
private val ProviderColumnChrome = 64.dp

private class ConfirmedSelection(
    private val onConfirm: (String, String) -> Unit,
    private val launch: (suspend () -> Unit) -> Unit,
) {
    var pendingProviderId by mutableStateOf<String?>(null)
        private set
    var pendingModelId by mutableStateOf<String?>(null)
        private set

    operator fun invoke(providerId: String, modelId: String) {
        if (pendingModelId != null) return
        pendingProviderId = providerId
        pendingModelId = modelId
        launch {
            delay(SelectionConfirmMs)
            onConfirm(providerId, modelId)
        }
    }
}

@Composable
private fun rememberConfirmedSelection(onConfirm: (String, String) -> Unit): ConfirmedSelection {
    val scope = rememberCoroutineScope()
    val currentOnConfirm by rememberUpdatedState(onConfirm)
    return remember { ConfirmedSelection({ p, m -> currentOnConfirm(p, m) }) { block -> scope.launch { block() } } }
}

@Composable
fun AgentModelSheet(
    settings: VaporSettings,
    onSelectModel: (providerId: String, modelId: String) -> Unit,
    onOpenProviders: () -> Unit,
    onDismiss: () -> Unit,
    /** 打开时预先选中的能力筛选（例如从「当前模型看不到图片」弹窗进来时预选「视觉」）。 */
    initialCapabilityFilter: Set<String> = emptySet(),
    onTogglePin: ((providerId: String, modelId: String) -> Unit)? = null,
    /** 服务商 / 模型仍在加载时显示加载态。 */
    loading: Boolean = false,
    /**
     * 选择器里视为「已选」的模型（决定高亮勾、副标题「当前」与左栏默认选中的服务商）：
     * null 沿用当前对话模型（聊天页等）；「替补模型」页传入已指定的替补模型，
     * 未指定时传空引用（两个 id 都为空串，此时不高亮任何模型）。
     */
    selected: RecentModelRef? = null,
) {
    VaporSheet(onDismissRequest = onDismiss) {
        ModelSheetContent(
            settings = settings,
            onModelSelected = onSelectModel,
            onOpenProviders = onOpenProviders,
            onDismiss = onDismiss,
            initialCapabilityFilter = initialCapabilityFilter,
            onTogglePin = onTogglePin,
            loading = loading,
            selected = selected,
        )
    }
}

/**
 * 选择模型弹层：双栏布局——左列模型服务商，右列当前服务商下的模型；
 * 顶部标题 / 副标题 / 服务商设置入口 + 搜索框 + 能力筛选；选中态、切换淡入、空态与加载态齐备。
 */
@Composable
private fun ModelSheetContent(
    settings: VaporSettings,
    onModelSelected: (providerId: String, modelId: String) -> Unit,
    onOpenProviders: () -> Unit,
    onDismiss: () -> Unit,
    initialCapabilityFilter: Set<String> = emptySet(),
    onTogglePin: ((providerId: String, modelId: String) -> Unit)? = null,
    loading: Boolean = false,
    selected: RecentModelRef? = null,
) {
    var query by remember { mutableStateOf("") }
    val allGroups = settings.enabledGroups
    var selectedProviderId by remember { mutableStateOf<String?>(null) }
    var capabilityFilter by remember { mutableStateOf(initialCapabilityFilter) }
    val filteredGroups = remember(settings.providers, settings.selectedProviderId, settings.selectedModelId, query, capabilityFilter) {
        val q = query.trim()
        allGroups.asSequence()
            .map { (provider, models) ->
                provider to models.filter { model ->
                    val matchesQuery = q.isEmpty() ||
                        model.modelId.contains(q, ignoreCase = true) ||
                        model.title.contains(q, ignoreCase = true) ||
                        provider.name.contains(q, ignoreCase = true) ||
                        model.capabilities.any { ModelCapabilities.label(it).contains(q, ignoreCase = true) }
                    val matchesCapabilities = capabilityFilter.all { it in model.capabilities }
                    matchesQuery && matchesCapabilities
                }
            }
            .filter { it.second.isNotEmpty() }
            .toList()
    }
    // 「已选」模型：默认是当前对话模型；显式传入（如「替补模型」页）时按传入的引用解析，
    // 未指定 / 已失效时两者都为 null —— 不高亮任何行，也不拿对话模型顶替。
    val currentProvider: ProviderProfile?
    val currentModel: ProviderModel?
    if (selected == null) {
        currentProvider = settings.activeProvider
        currentModel = settings.activeModel
    } else {
        val provider = settings.providers.firstOrNull { it.id == selected.providerId && it.enabled }
        val model = provider?.enabledModels?.firstOrNull { it.modelId == selected.modelId }
        currentProvider = provider?.takeIf { model != null }
        currentModel = model
    }
    val activeProviderId = selectedProviderId
        ?.takeIf { id -> filteredGroups.any { it.first.id == id } }
        ?: currentProvider?.id?.takeIf { id -> filteredGroups.any { it.first.id == id } }
        ?: filteredGroups.firstOrNull()?.first?.id
    val providerLogoKeys = remember(filteredGroups) {
        filteredGroups.associate { (provider, _) ->
            provider.id to ProviderBrand.resolveKey(
                brand = provider.brand,
                providerName = provider.name,
                baseUrl = provider.baseUrl,
            )
        }
    }
    val pinnedKeys = remember(settings.providers, settings.pinnedModels) {
        settings.pinnedModelEntries().map { (provider, model) -> provider.id to model.modelId }.toSet()
    }
    val select = rememberConfirmedSelection { providerId, modelId ->
        onModelSelected(providerId, modelId)
        onDismiss()
    }
    val pendingProviderId = select.pendingProviderId
    val pendingModelId = select.pendingModelId
    val hasFilter = query.isNotBlank() || capabilityFilter.isNotEmpty()
    val allModelCount = allGroups.sumOf { it.second.size }
    val filteredModelCount = filteredGroups.sumOf { it.second.size }
    val subtitle = when {
        loading && allGroups.isEmpty() -> "模型正在加载…"
        allGroups.isEmpty() -> "还没有可用的模型"
        hasFilter -> "共 $filteredModelCount 个可用模型"
        currentProvider != null && currentModel != null -> "当前：${currentModel.title} · ${currentProvider.name}"
        else -> "共 $allModelCount 个可用模型"
    }
    val density = LocalDensity.current
    // 左栏服务商列宽按最长名字实测：不让服务商名被截断，也不让短名字白占右栏（模型卡）的宽度。
    val textMeasurer = rememberTextMeasurer()
    val providerColumnWidth = remember(filteredGroups, density, textMeasurer, VaporI18n.localeTag) {
        val nameStyle = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        val longestNamePx = filteredGroups.maxOfOrNull { (provider, _) ->
            textMeasurer.measure(
                text = VaporI18n.localize(provider.name.ifBlank { "未命名服务商" }),
                style = nameStyle,
                softWrap = false,
                maxLines = 1,
            ).size.width
        } ?: 0
        (with(density) { longestNamePx.toDp() } + ProviderColumnChrome)
            .coerceIn(ProviderColumnMinWidth, ProviderColumnMaxWidth)
    }
    val sheetHeight = with(density) {
        LocalWindowInfo.current.containerSize.height.toDp()
    } * VaporSize.SheetMaxHeightFraction - 72.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(sheetHeight)
            .navigationBarsPadding(),
    ) {
        // 顶栏：标题 + 当前模型 / 筛选结果副标题 + 前往模型服务设置
        VaporSheetHeader(
            title = "选择模型",
            subtitle = subtitle,
            modifier = Modifier.padding(top = 2.dp),
            action = {
                val actionInteraction = rememberVaporInteractionSource()
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.StateOverlayHover)
                        .then(Modifier.vaporPressOverlay(actionInteraction))
                        .vaporClickable(actionInteraction) {
                            onDismiss()
                            onOpenProviders()
                        }
                        .semantics { contentDescription = VaporI18n.localize("前往服务商设置") },
                    contentAlignment = Alignment.Center,
                ) {
                    VaporIcon(
                        imageVector = VaporIcons.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = VaporColors.OnSurfaceVariant,
                    )
                }
            },
        )
        VaporSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = "搜索模型或服务商",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(10.dp))
        // 能力筛选：可多选（取交集），选中项带勾。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporChip(
                text = "不限能力",
                selected = capabilityFilter.isEmpty(),
                small = true,
                onClick = { capabilityFilter = emptySet() },
            )
            ModelCapabilities.options.forEach { option ->
                val selected = option.id in capabilityFilter
                VaporChip(
                    text = option.label,
                    selected = selected,
                    small = true,
                    icon = if (selected) VaporIcons.Check else null,
                    onClick = {
                        capabilityFilter = if (selected) capabilityFilter - option.id else capabilityFilter + option.id
                    },
                )
            }
        }

        when {
            loading -> Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                ModelSheetLoading()
            }
            // 没有结果时整块只显示一个空态，避免左右两列各弹一个空态。
            filteredGroups.isEmpty() -> Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                VaporEmptyState(
                    title = if (allGroups.isEmpty()) "还没有启用的模型" else "没有符合筛选条件的模型",
                    subtitle = when {
                        allGroups.isEmpty() -> "先去「模型服务」里添加服务商并启用模型"
                        hasFilter -> "换个关键词或筛选条件"
                        else -> null
                    },
                    action = if (hasFilter) {
                        {
                            VaporChip(
                                text = "清除全部筛选",
                                accent = true,
                                onClick = {
                                    query = ""
                                    capabilityFilter = emptySet()
                                },
                            )
                        }
                    } else {
                        null
                    },
                )
            }
            else -> Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                // 左列：模型服务商列表。选中项用主色淡底 + 左侧竖条（与弹层模型行同一种语言），不再占位放勾。
                LazyColumn(
                    modifier = Modifier.width(providerColumnWidth).fillMaxHeight(),
                    contentPadding = PaddingValues(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(filteredGroups, key = { it.first.id }) { group ->
                        ProviderPickerRow(
                            provider = group.first,
                            modelCount = group.second.size,
                            selected = group.first.id == activeProviderId,
                            logoKey = providerLogoKeys[group.first.id],
                            onClick = { selectedProviderId = group.first.id },
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(VaporColors.Hairline)
                        .padding(vertical = 4.dp),
                )
                // 右列：当前服务商下的模型；切换服务商时交叉淡入。
                // weight 放在 Crossfade 上：它才是 Row 的直接子节点，右列才能真正占满剩余宽度。
                Crossfade(
                    targetState = activeProviderId,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Standard),
                    label = "modelPaneSwitch",
                ) { providerId ->
                    val group = filteredGroups.firstOrNull { it.first.id == providerId }
                    val provider = group?.first
                    val models = group?.second.orEmpty()
                    val pinnedModels = remember(models, provider, pinnedKeys) {
                        provider?.let { p -> models.filter { (p.id to it.modelId) in pinnedKeys } }.orEmpty()
                    }
                    val otherModels = remember(models, provider, pinnedKeys) {
                        provider?.let { p -> models.filterNot { (p.id to it.modelId) in pinnedKeys } }.orEmpty()
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 6.dp, end = 14.dp, top = 4.dp, bottom = 24.dp),
                    ) {
                        if (provider == null) {
                            item("empty-models") {
                                VaporEmptyState(title = "没有符合筛选条件的模型")
                            }
                        } else {
                            // 置顶模型与弹层保持一致：单独分组排在最上面，其余模型紧随其后。
                            if (pinnedModels.isNotEmpty()) {
                                item(key = "pinned-label:${provider.id}") {
                                    ComposerModelSectionLabel("置顶")
                                }
                                item(key = "pinned-card:${provider.id}") {
                                    ModelPickCard {
                                        pinnedModels.forEachIndexed { index, model ->
                                            if (index > 0) ModelPickDivider()
                                            ModelSheetModelRow(
                                                provider = provider,
                                                model = model,
                                                selected = isSheetModelSelected(provider.id, model.modelId, pendingProviderId, pendingModelId, currentProvider?.id, currentModel?.modelId),
                                                pinned = true,
                                                onSelect = { select(provider.id, model.modelId) },
                                                onTogglePin = onTogglePin?.let { toggle -> { toggle(provider.id, model.modelId) } },
                                            )
                                        }
                                    }
                                }
                            }
                            if (otherModels.isNotEmpty()) {
                                if (pinnedModels.isNotEmpty()) {
                                    item(key = "all-label:${provider.id}") {
                                        ComposerModelSectionLabel("全部模型")
                                    }
                                }
                                item(key = "card:${provider.id}") {
                                    ModelPickCard {
                                        otherModels.forEachIndexed { index, model ->
                                            if (index > 0) ModelPickDivider()
                                            ModelSheetModelRow(
                                                provider = provider,
                                                model = model,
                                                selected = isSheetModelSelected(provider.id, model.modelId, pendingProviderId, pendingModelId, currentProvider?.id, currentModel?.modelId),
                                                pinned = false,
                                                onSelect = { select(provider.id, model.modelId) },
                                                onTogglePin = onTogglePin?.let { toggle -> { toggle(provider.id, model.modelId) } },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun isSheetModelSelected(
    providerId: String,
    modelId: String,
    pendingProviderId: String?,
    pendingModelId: String?,
    currentProviderId: String?,
    currentModelId: String?,
): Boolean = if (pendingModelId != null) {
    providerId == pendingProviderId && modelId == pendingModelId
} else {
    providerId == currentProviderId && modelId == currentModelId
}

/** 二级菜单（全部模型）里的一行模型：与弹层共用同一套数据，但用带元信息的两行卡片行样式。 */
@Composable
private fun ModelSheetModelRow(
    provider: ProviderProfile,
    model: ProviderModel,
    selected: Boolean,
    pinned: Boolean,
    onSelect: () -> Unit,
    onTogglePin: (() -> Unit)?,
) {
    val meta = buildList {
        if (model.title != model.modelId) add(model.modelId)
        if (model.contextLength > 0) add("${ModelDefaults.formatCompact(model.contextLength)} 上下文")
    }.joinToString(" · ")
    ModelPickRow(
        providerName = provider.name,
        model = model,
        selected = selected,
        onClick = onSelect,
        providerBaseUrl = provider.baseUrl,
        providerBrand = provider.brand,
        meta = meta,
        trailing = if (onTogglePin != null) {
            {
                ModelPinButton(
                    pinned = pinned,
                    onToggle = onTogglePin,
                    buttonSize = 28.dp,
                    iconSize = 15.dp,
                )
            }
        } else {
            null
        },
    )
}

@Composable
private fun ModelSheetLoading() {
    Box(
        modifier = Modifier.fillMaxWidth().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporLoadingIndicator()
    }
}

@Composable
private fun ProviderPickerRow(
    provider: ProviderProfile,
    modelCount: Int,
    selected: Boolean,
    logoKey: String?,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val background by animateColorAsState(
        targetValue = if (selected) VaporColors.PrimaryTint else Color.Transparent,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "providerRowBg",
    )
    val accent by animateColorAsState(
        targetValue = if (selected) VaporColors.Primary else VaporColors.OnSurface,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "providerRowAccent",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(VaporCorners.Soft)
            .background(background)
            .then(Modifier.vaporPressOverlay(interaction))
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ModelBrandBadge(
            providerName = provider.name,
            size = 24.dp,
            providerBaseUrl = provider.baseUrl,
            providerBrand = provider.brand,
        )
        Column(modifier = Modifier.weight(1f)) {
            VaporText(
                text = provider.name.ifBlank { "未命名服务商" },
                style = VaporType.BodySmall.copy(
                    fontSize = 14.sp,
                    lineHeight = 17.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = accent,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            VaporText(
                text = "$modelCount 个模型",
                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

private fun capIcon(id: String): ImageVector? = when (id) {
    ModelCapabilities.REASONING -> Icons.Outlined.Psychology
    ModelCapabilities.VISION -> Icons.Outlined.Image
    ModelCapabilities.TOOLS -> Icons.Outlined.Handyman
    ModelCapabilities.WEB -> Icons.Outlined.Language
    else -> null
}
