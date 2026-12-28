// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import android.os.SystemClock
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ThinkingDisplay
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import kotlin.math.roundToInt

internal val RailRowHeight: Dp = 30.dp
internal val RailSlotWidth: Dp = 18.dp
internal val RailTextGap: Dp = 8.dp
internal val NodeOrbSize: Dp = 18.dp
internal val NodeGlyphSize: Dp = 13.5.dp

/** 展开工作过程或工具详情时通知宿主把当前回答滚到合适位置。 */
internal val LocalChatFoldSync = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * 思考过程默认展开方式（设置 → 显示与文字 → 思考过程）。
 * 聊天消息里的工作过程按它决定默认展开 / 收起；未提供时保持旧行为：全显示。
 */
internal val LocalThinkingDisplay = androidx.compose.runtime.compositionLocalOf { ThinkingDisplay.EXPANDED }

/**
 * 聊天列表吸顶参数：钳位线（顶栏下沿再留一段上边距）在根布局中的纵坐标（px）、列表滚动信号与布局变化计数。
 * 工作过程顶部摘要行吸顶时只在绘制阶段读取，不触发重组或布局；滚动信号绑定 LazyColumn 首项偏移，
 * 每帧滚动都会刷新摘要行位置。不在聊天列表中时为 null。
 */
internal class ChatStickyState {
    var pinTopPx by mutableFloatStateOf(0f)
    var scrollSignal: () -> Long = { 0L }
    /** 按给定动画规格滚动列表 delta 像素（负值把内容往下拉）；不在列表中时为 no-op。 */
    var animateScrollBy: suspend (deltaPx: Float, spec: AnimationSpec<Float>) -> Unit = { _, _ -> }
    /** 同步滚列表 delta 像素（负值向会话开头滚、内容整体下移），返回实际消费的像素；不在列表中时为 no-op 返回 0。 */
    var scrollByRaw: (deltaPx: Float) -> Float = { 0f }
    val layoutTick = mutableIntStateOf(0)
    /**
     * 正在自动收起（回答收尾时把展开的工作过程收起来）的数量。
     * 收起期间由工作过程自己按帧把缩掉的高度补进滚动、让正文停在屏幕原位；
     * 聊天页的「尾部贴底露出操作条」要避开这段动画，不然一边往回补、一边往前贴，收尾会猛地向上抽一下。
     */
    var autoFoldsInProgress by mutableIntStateOf(0)
    /** 当前吸顶摘要行：由聊天页顶层单独绘制在模糊层之上，保证文字清晰、且页面模糊带位置恒定不随滚动重建。 */
    var pinnedHeader by mutableStateOf<PinnedWorkHeader?>(null)
    /** 页面顶部模糊带的下边界（px，应用根坐标）：0 表示没有摘要行吸顶。 */
    var bandEndPx by mutableFloatStateOf(0f)
}

/** 吸顶摘要行插槽：携带定位度量和用于在页面顶层重绘的摘要行内容。 */
internal class PinnedWorkHeader(
    val owner: Any,
    val metrics: StickyHeaderMetrics,
    val content: @Composable () -> Unit,
)

internal val LocalChatStickyState = compositionLocalOf<ChatStickyState?> { null }

/**
 * 思考正文 / 工具详情这类内嵌折叠区的展开 / 收起：高度变化的同时带一层柔和淡入淡出（只作用于正文内容，
 * 摘要行 / 云朵 Logo 不参与渐隐）；展开先快后缓，收起略短更利落。
 */
internal val UnfoldEnter: EnterTransition =
    fadeIn(animationSpec = tween(durationMillis = 180, easing = VaporMotion.Decelerate)) +
        expandVertically(
            animationSpec = tween(durationMillis = 250, easing = VaporMotion.Decelerate),
            expandFrom = Alignment.Top,
        )

internal val FoldExit: ExitTransition =
    fadeOut(animationSpec = tween(durationMillis = 130, easing = VaporMotion.Standard)) +
        shrinkVertically(
            animationSpec = tween(durationMillis = 200, easing = VaporMotion.Standard),
            shrinkTowards = Alignment.Top,
        )

// ---------------------------------------------------------------- 过程节点入场（淡入上移）

/** 过程节点（工具调用 / 思考块 / 阶段正文）入场动画时长：短促利落，一次到位。 */
private const val WorkPopDurationMillis = 200

/** 入场起始位移：从下方 6dp 平滑上移到位。 */
private val WorkPopRise = 6.dp

/** 节点入场只允许同一个 key 播一次：列表滚动回收后再回来不重播。 */
private object WorkEntranceRegistry {
    private val firstSeen = object : LinkedHashMap<String, Long>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean = size > 256
    }

    @Synchronized
    fun seenAt(key: String, now: Long): Long = firstSeen.getOrPut(key) { now }
}

/**
 * 过程节点的入场进度（State 0→1 线性时间）：新出现的工具调用 / 思考块 / 阶段正文淡入上移出现。
 * - 只在 [animated]（本轮仍在进行）时播放；历史消息、已完成消息直接返回 null，不挂任何图层。
 * - [createdAt] 传入节点真实创建时间（墙钟 ms）：已经过去超过动画时长的不再补播，正在运行的旧会话重新打开时不会整屏闪动。
 * - 同一个 [key] 只播一次；中途被滚动回收再出现时按已过去的时长接着播 / 直接落定。
 * 返回值只应在绘制阶段读取（见 [workEntrance]），逐帧只刷新图层属性，不重组也不改布局。
 */
@Composable
internal fun rememberWorkEntrance(
    key: String,
    animated: Boolean,
    createdAt: Long? = null,
): State<Float>? {
    if (!animated) return null
    if (createdAt != null && System.currentTimeMillis() - createdAt >= WorkPopDurationMillis) return null
    val firstSeen = remember(key) { WorkEntranceRegistry.seenAt(key, SystemClock.elapsedRealtime()) }
    val elapsed = SystemClock.elapsedRealtime() - firstSeen
    if (elapsed >= WorkPopDurationMillis) return null
    val progress = remember(key) { Animatable(elapsed.toFloat() / WorkPopDurationMillis) }
    LaunchedEffect(key) {
        val remaining = ((1f - progress.value) * WorkPopDurationMillis).roundToInt().coerceAtLeast(1)
        progress.animateTo(1f, tween(durationMillis = remaining, easing = LinearEasing))
    }
    return remember(progress) { progress.asState() }
}

/** 入场曲线：先快后缓收束（ease-out cubic），到位即停，不回弹不过冲。 */
private fun popEase(t: Float): Float {
    val u = 1f - t.coerceIn(0f, 1f)
    return 1f - u * u * u
}

/**
 * 把入场进度画成「淡入 + 平滑上移」：透明度和位移共用同一条先快后缓的曲线，200ms 收住；不缩放、不回弹。
 * [progress] 为 null（历史节点 / 已播完）时不挂图层，零开销。
 */
@Composable
internal fun Modifier.workEntrance(progress: State<Float>?): Modifier {
    if (progress == null) return this
    val risePx = with(LocalDensity.current) { WorkPopRise.toPx() }
    return this.graphicsLayer {
        val ease = popEase(progress.value)
        alpha = ease
        translationY = risePx * (1f - ease)
    }
}

/** 节点呼吸：只暴露 State 给 graphicsLayer 读取，避免逐帧重组。 */
@Composable
internal fun rememberOrbPulse(active: Boolean): State<Float>? {
    if (!active) return null
    val clock = rememberInfiniteTransition(label = "rail_orb_clock")
    return clock.animateFloat(
        initialValue = 0.58f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(780, easing = VaporMotion.Standard),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "rail_orb_alpha",
    )
}

/**
 * 流光节奏：一次自左向右的扫过 + 一段静默停顿，循环播放。
 * 扫过段用 [VaporMotion.Standard] 缓动，收尾自然减速；停顿留出呼吸感，避免亮带来回硬切。
 */
private const val SheenSweepMillis = 1_900
private const val SheenHoldMillis = 1_200

/** 一轮流光的完整周期（扫过 + 停顿）：多个运行项接力时按它均分相位。 */
internal const val SheenCycleMillis = SheenSweepMillis + SheenHoldMillis

/**
 * 流光相位：0→1 为一次自左向右的扫过，到达 1 后保持到周期结束（静默停顿）。
 * [offsetMillis] 让同一屏里多道流光错开相位（例如主界面多个正在执行的会话一条一条接力扫过）。
 */
@Composable
private fun rememberSheenPhase(offsetMillis: Int = 0): State<Float> =
    androidx.compose.runtime.key(offsetMillis) {
        val clock = rememberInfiniteTransition(label = "sheen_clock")
        clock.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = keyframes {
                    durationMillis = SheenCycleMillis
                    0f at 0
                    1f at SheenSweepMillis using VaporMotion.Standard
                    1f at SheenCycleMillis
                },
                repeatMode = RepeatMode.Restart,
                initialStartOffset = androidx.compose.animation.core.StartOffset(offsetMillis),
            ),
            label = "sheen_phase",
        )
    }

private fun smoothStep01(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * 在已经画好的内容上叠一道柔光：光带自左向右划过，前锋亮、尾迹长而淡；
 * 入场轻轻淡入，扫到右缘时随渐隐划出（整体透明度包络收束），随后进入停顿。
 * 必须配合离屏合成使用：SrcAtop 只在内容已经画出的像素上染色（文字被照亮，空白处不出现色带）。
 */
internal fun DrawScope.drawSheenBand(phase: Float, tint: Color) {
    if (phase <= 0f || phase >= 1f) return
    val width = size.width
    if (width <= 0f) return
    val band = maxOf(width * 0.42f, 88.dp.toPx())
    val start = -band + (width + band) * phase
    // 包络：前 16% 淡入，最后 36% 边向右扫出边渐隐（划出），中段保持稳定亮度。
    val envelope = smoothStep01(phase / 0.16f) * smoothStep01((1f - phase) / 0.36f)
    if (envelope <= 0.004f) return
    drawRect(
        brush = Brush.horizontalGradient(
            colorStops = arrayOf(
                0.00f to Color.Transparent,
                0.44f to tint.copy(alpha = 0.08f),
                0.74f to tint.copy(alpha = 0.34f),
                0.90f to tint.copy(alpha = 0.52f),
                1.00f to Color.Transparent,
            ),
            startX = start,
            endX = start + band,
        ),
        alpha = envelope,
        blendMode = BlendMode.SrcAtop,
    )
}

/**
 * 给任意内容加流光：仅 [live] 时创建动画；离屏合成后用 SrcAtop 把亮带只染在已绘制的内容上。
 * 相位 State 在绘制阶段才读取，不触发逐帧重组。
 */
@Composable
internal fun Modifier.streamSheen(
    live: Boolean,
    tint: Color = VaporColors.OnSurface,
    phaseOffsetMillis: Int = 0,
): Modifier {
    if (!live) return this
    val phase = rememberSheenPhase(phaseOffsetMillis)
    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawSheenBand(phase.value, tint)
        }
}

/** 进行中的文案加一道向右扫出的流光；未激活时直接画普通文字，不创建动画。 */
@Composable
internal fun ShimmerCaption(
    text: String,
    live: Boolean,
    style: TextStyle,
    tint: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    liveAlpha: Float = 0.78f,
    phaseOffsetMillis: Int = 0,
    /** 流光染色：[tint] 在亮背景上转深墨时同步换色，避免白光扫在黑字上发灰。 */
    sheenTint: Color = VaporColors.OnSurface,
    /** 超出宽度时的处理方式：默认省略号；跑马灯调用方传 Clip 并配 softWrap = false 显示完整标题。 */
    overflow: TextOverflow = TextOverflow.Ellipsis,
    softWrap: Boolean = true,
) {
    if (!live) {
        VaporText(
            text = text,
            modifier = modifier,
            style = style,
            color = tint,
            maxLines = maxLines,
            overflow = overflow,
            softWrap = softWrap,
        )
        return
    }
    val phase = rememberSheenPhase(phaseOffsetMillis)
    // 流式期间文字底色略压暗，流光扫过时提亮回接近原色：是「被照亮」的层次，不是生硬的反白闪烁。
    val base = tint.copy(alpha = tint.alpha * liveAlpha)
    val sheen = Modifier
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawSheenBand(phase.value, sheenTint)
        }
    VaporText(
        text = text,
        modifier = modifier.then(sheen),
        style = style,
        color = base,
        maxLines = maxLines,
        overflow = overflow,
        softWrap = softWrap,
    )
}

@Composable
internal fun FoldChevron(
    open: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    /** 展开箭头也是直接画在页面底色上的注释图标：调用点可传实时墨色，避免亮壁纸上固定灰看不清。 */
    tint: Color = VaporColors.TextTertiary,
) {
    val angle by animateFloatAsState(
        targetValue = if (open) 90f else 0f,
        animationSpec = tween(durationMillis = 200, easing = VaporMotion.Standard),
        label = "fold_chevron_angle",
    )
    VaporIcon(
        imageVector = VaporIcons.ChevronRight,
        contentDescription = contentDescription,
        modifier = modifier
            .size(13.dp)
            .graphicsLayer { rotationZ = angle },
        tint = tint,
    )
}