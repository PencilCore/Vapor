// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import studio.unl.vapor.i18n.VaporI18n
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import studio.unl.vapor.annotationInkRegion
import studio.unl.vapor.ThinkingDisplay
import studio.unl.vapor.chat.ChatImageViewerDialog
import studio.unl.vapor.chat.VaporPhoto
import studio.unl.vapor.plateColor
import studio.unl.vapor.rememberAnnotationHalo
import studio.unl.vapor.rememberAnnotationInkState
import studio.unl.vapor.tint
import studio.unl.vapor.ui.components.VaporEffects
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporLogo
import studio.unl.vapor.ui.components.VaporLogoState
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** 吸顶摘要行下沿的渐隐带高度（页面顶部模糊带与抠底退路共用）。 */
internal val StickyBackdropFade = 48.dp

/** 吸顶摘要行身后的模糊半径（高斯 sigma）；比页面边缘模糊更强，让摘要行背后的正文彻底化开。 */
internal val StickyBackdropRadius = 22.dp

/**
 * 一条回答的工作过程时间线：
 * - 思考块与工具调用各自独立成行，按发生顺序交错排列；
 * - 整体展开状态由设置「思考过程」四档决定（[LocalThinkingDisplay]：全折叠 / 思考时显示 / 仅显示阶段文本 / 全显示）；
 *   「仅显示阶段文本」自动展开时只渲染阶段正文、隐藏思考块与工具调用；用户仍可点「展开思考过程」或摘要行手动展开完整时间线；
 * - 顶部摘要行保留简短的进度 / 统计摘要，可整体收起。
 */
/** 工作过程时间线里的阶段正文：归属到这一轮首次发起的工具调用，渲染在该调用之前，随流程顺序交错出现。 */
data class WorkStageNote(
    val callIds: List<String>,
    val text: String,
)

@Composable
fun AgentWorkProcess(
    id: String,
    thinking: String,
    thinkingStreaming: Boolean,
    thinkingSeconds: Int?,
    tools: List<ToolStep>,
    active: Boolean,
    /** 本轮真实墙钟耗时（毫秒）；旧消息为 null 时回退工具耗时之和。 */
    elapsedMs: Long? = null,
    answering: Boolean = false,
    /**
     * 本轮已经确认的回答正文（最后一轮有正文、不带工具调用、且不在流式正文阶段）：
     * 「思考时显示」和「仅显示阶段文本」档位据此收起工作过程；尚未定性的流式正文不算回答，见 [tail]。
     */
    answerBodyVisible: Boolean = false,
    /** 模型中途输出的阶段正文：按所属工具调用插入时间线，随流程顺序输出，位于竖线右侧。 */
    stageNotes: List<WorkStageNote> = emptyList(),
    /** 接在时间线末尾的流式内容（尚未定性的正文）：随工作过程一起展开 / 收起，阶段正文不会露在过程区之外。 */
    tail: (@Composable () -> Unit)? = null,
    /** 外部受控的展开状态；为 null 时使用内部记忆状态。 */
    openState: Boolean? = null,
    onOpenChange: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val toolBusy = thinkingStreaming || tools.any { it.status == ToolStatus.Running }
    val entries = remember(thinking, thinkingStreaming, thinkingSeconds, tools) {
        assembleEntries(
            thought = thinking,
            thoughtStreaming = thinkingStreaming,
            thoughtSeconds = thinkingSeconds,
            calls = tools,
            thoughtKey = "$id-thought",
        )
    }
    // 展开状态四档（设置 → 显示与文字 → 思考过程）：全折叠 / 思考时显示（思考期间和未定性的流式正文期间展开，确认最终回答后立刻收起）/ 仅显示阶段文本（只看阶段正文，隐藏思考块与工具调用）/ 全显示。
    val thinkingDisplay = LocalThinkingDisplay.current
    val stageOnly = thinkingDisplay == ThinkingDisplay.STAGE_ONLY
    // 本轮时间线里是否已经出现过思考块（思考挂到工具步骤的 leadThinking 上时也计入）。
    val hasThought = entries.any { it is WorkEntry.Thought }
    val hasTools = entries.any { it is WorkEntry.Call }
    // 是否有阶段文本可看：已经定性的阶段正文，或正在流式输出、尚未定性的正文（tail）。
    val hasTail = tail != null
    val hasStageText = remember(stageNotes, hasTail) { hasTail || stageNotes.any { it.text.isNotBlank() } }
    // 展开区是否有内容可看：「仅显示阶段文本」档位下即使没有阶段文本，也允许手动展开看思考过程 / 工具调用。
    val hasExpandableContent = hasThought || hasTools || hasStageText
    val expandable = !stageOnly || hasExpandableContent
    // 用户手动展开 / 收起后的状态：-1 = 跟随档位默认；0 = 手动收起；1 = 手动展开。
    // 只有切换档位才清掉手动状态；思考 ↔ 工具 / 回答之间的阶段切换不覆盖用户的手动选择。
    var manualOpen by rememberSaveable(id, thinkingDisplay) { mutableIntStateOf(-1) }
    val open = openState ?: workProcessOpen(
        display = thinkingDisplay,
        manualOpen = manualOpen,
        thinkingStreaming = thinkingStreaming,
        hasThought = hasThought,
        active = active,
        answerBodyVisible = answerBodyVisible,
        hasStageText = hasStageText,
        hasTools = hasTools,
    )
    // 「仅显示阶段文本」自动展开时正文只渲染阶段文本；手动展开（manualOpen == 1）后渲染完整时间线（含思考过程与工具调用）。
    val stageOnlyStageView = stageOnly && manualOpen != 1
    // 自动收起不做列表锚定：以前把展开区每帧缩掉的高度补给列表顶部留白，收起到一半滚到顶后
    // 这份留白会一直留在 contentPadding 里，把整条消息顶到屏幕下半屏（顶部空出一大片），
    // 且逐帧改 padding 会让整屏每帧重排掉帧。收起时正文自然跟着上移一段即可。
    val applyOpen: (Boolean) -> Unit = { value ->
        manualOpen = if (value) 1 else 0
        onOpenChange?.invoke(value)
    }
    val requestExpand = LocalChatFoldSync.current
    val sticky = LocalChatStickyState.current
    val metrics = remember { StickyHeaderMetrics() }
    val bodyCoords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    // 展开区完整内容高度（px）：只用来换算展开 / 收起动画时长，不受动画中裁剪高度影响。
    val bodyHeightPx = remember { intArrayOf(0) }
    val screenHeightPx = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    var foldDurationMs by remember { mutableIntStateOf(260) }
    // 展开进度：1 = 完全展开，0 = 收起。高度动画自己做（见下方 FoldBody），不用 AnimatedVisibility：
    // 后者的退出起点取上一帧量过的旧高度——「确认最终回答」那一帧流式正文（tail）刚好移出过程区，
    // 退出起点会把整段回答的高度也算进去，正文先被顶下去一截再滑回来，过程区多出来的高度也变成空白。
    // 新开始的实时轮次（pending，含点「重试 / 重新生成」后的新气泡）从 0 开始，挂上后自动播展开动画；
    // 历史消息或已结束的轮次直接以最终状态起始，翻看历史时不会反复播动画。
    val foldProgress = remember(id) { Animatable(if (open && !active) 1f else 0f) }
    val foldVisible by remember(foldProgress) { derivedStateOf { foldProgress.value > 0f } }
    val scope = rememberCoroutineScope()
    var alignScrollJob by remember { mutableStateOf<Job?>(null) }
    // 展开 / 收起统一走高度 + 内容淡入淡出的缓动动画：展开先快后缓、收起先慢后快，避免硬裁切感。
    // 自动收起（确认最终回答后「思考时显示 / 仅显示阶段文本」档位收起）时，再把每帧缩掉的高度同步补进列表滚动：
    // 展开区底边（下面的回答正文）停在屏幕原位不动，只看到思考过程在正文上方收起来，不再带着底部往上抽一下；
    // 手动收起、用户正在翻看历史（未贴底跟随）时不补偿，避免和吸顶对齐 / 阅读位置打架。
    LaunchedEffect(open) {
        // 等一帧再取高度：内容刚挂上 / tail 刚移出时 bodyHeightPx 还是上一帧的值。
        withFrameNanos { }
        val fullSpan = bodyHeightPx[0]
        val duration = foldDurationFor(fullSpan, screenHeightPx, opening = open)
        foldDurationMs = duration
        val anchor = sticky?.takeIf { !open && manualOpen == -1 && fullSpan > 0 }
        if (anchor == null) {
            foldProgress.animateTo(
                targetValue = if (open) 1f else 0f,
                animationSpec = tween(
                    durationMillis = duration,
                    easing = if (open) VaporMotion.EmphDecelerate else VaporMotion.Expand,
                ),
            )
        } else {
            // 手动逐帧推进（不用 animateTo）：进度变化与列表补偿滚动落在同一帧，底边一帧都不漂。
            val from = foldProgress.value
            if (from > 0f) {
                val easing = VaporMotion.Expand
                val span = fullSpan.toFloat()
                var startNanos = -1L
                var last = from
                // 通知聊天页：自动收起动画进行中，尾部贴底露出操作条的滚动先让位，
                // 免得一边按帧往回补、一边贴底往前拉，收尾时整屏猛地向上抽一下。
                sticky?.autoFoldsInProgress = (sticky?.autoFoldsInProgress ?: 0) + 1
                try {
                    while (true) {
                        val now = withFrameNanos { it }
                        if (startNanos < 0L) startNanos = now
                        // withFrameNanos 给的是纳秒，duration 是毫秒：统一成毫秒再算进度，
                        // 否则 t 一两帧就到 1，自动收起会直接跳没（手动点击走 animateTo 才有动画）。
                        val elapsedMs = (now - startNanos) / 1_000_000f
                        val t = (elapsedMs / duration).coerceIn(0f, 1f)
                        val next = from * (1f - easing.transform(t))
                        foldProgress.snapTo(next)
                        val delta = (next - last) * span
                        last = next
                        if (delta != 0f) anchor.scrollByRaw(delta)
                        if (t >= 1f) {
                            foldProgress.snapTo(0f)
                            break
                        }
                    }
                } finally {
                    sticky?.autoFoldsInProgress = ((sticky?.autoFoldsInProgress ?: 1) - 1).coerceAtLeast(0)
                }
            }
        }
    }
    // 吸顶摘要行身后的渐变模糊带由聊天页一级的固定图层绘制（位置/半径恒定，不随滚动重建 RenderEffect）；
    // 模糊不可用时退回「抠底 + 下沿渐隐」。
    val blurBackdrop = VaporEffects.blurEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val backdropFadePx = with(LocalDensity.current) { StickyBackdropFade.toPx() }
    // 是否允许吸顶：只有整块工作过程超过一屏时才吸顶；短内容完全跟随正文流正常滚动，不做任何吸附。
    // 按「展开后的完整高度」判定（正文高度在动画中保持完整），折叠 / 展开途中跨过一屏阈值时资格不翻转，
    // 避免吸顶摘要行动画播到一半被突然撤掉或瞬移。
    val stickyEligible by remember(sticky, metrics, screenHeightPx) {
        derivedStateOf {
            val state = sticky ?: return@derivedStateOf false
            state.scrollSignal()
            state.layoutTick.intValue
            val block = metrics.coords?.takeIf { it.isAttached } ?: return@derivedStateOf false
            val fullHeightPx = metrics.headerHeightPx.roundToInt() + bodyHeightPx[0]
            maxOf(block.size.height, fullHeightPx) >= screenHeightPx
        }
    }
    // 摘要行是否已经吸在顶部（阈值切换时才触发重组）。
    val pinned by remember(sticky, metrics, stickyEligible) {
        derivedStateOf {
            if (!stickyEligible) return@derivedStateOf false
            val state = sticky ?: return@derivedStateOf false
            state.scrollSignal()
            state.layoutTick.intValue
            val block = metrics.coords?.takeIf { it.isAttached } ?: return@derivedStateOf false
            val top = block.positionInRoot().y
            val bottom = top + block.size.height
            top < state.pinTopPx - 0.5f && bottom > 0.5f && metrics.translation(state.pinTopPx) > 0.5f
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .onGloballyPositioned { coords ->
                metrics.coords = coords
                sticky?.let { state -> state.layoutTick.intValue = state.layoutTick.intValue + 1 }
            },
    ) {
        val toggleHeader: () -> Unit = {
            val target = !open
            if (target) requestExpand()
            // 摘要行正吸顶时，块的真实顶部在钳位线上方：折叠/展开的同时把列表回滚相同距离，
            // 用相同的缓动动画规格同步进行，让块顶部回到钳位线，摘要行全程稳定吸在顶部不漂移。
            val state = sticky
            val pinOffset = if (state != null && stickyEligible) metrics.translation(state.pinTopPx) else 0f
            if (state != null && pinOffset > 0.5f) {
                foldDurationMs = foldDurationFor(bodyHeightPx[0], screenHeightPx, opening = target)
                alignScrollJob?.cancel()
                val spec: AnimationSpec<Float> = tween(foldDurationMs, easing = VaporMotion.Standard)
                alignScrollJob = scope.launch {
                    runCatching { state.animateScrollBy(-pinOffset, spec) }
                }
            }
            applyOpen(target)
        }
        // 吸顶时把摘要行发布到聊天页顶层单独绘制：页面图层负责恒定位置的模糊带，摘要行自身保持清晰。
        SideEffect {
            if (pinned && sticky != null) {
                sticky.pinnedHeader = PinnedWorkHeader(metrics, metrics) {
                    WorkHeader(
                        thinking = thinking,
                        thinkingStreaming = thinkingStreaming,
                        tools = tools,
                        elapsedMs = elapsedMs,
                        working = active || toolBusy || answering,
                        answering = answering,
                        open = open,
                        onToggle = toggleHeader,
                        expandable = expandable,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                sticky.bandEndPx = sticky.pinTopPx + metrics.headerHeightPx
            }
        }
        DisposableEffect(pinned, sticky, metrics) {
            onDispose {
                val state = sticky
                if (state?.pinnedHeader?.owner === metrics) {
                    state.pinnedHeader = null
                    state.bandEndPx = 0f
                }
            }
        }
        // 摘要行外层：吸顶时整层随列表平移；摘要行自身的文字在顶层单独绘制，这里吸顶时隐藏。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .zIndex(1f)
                .graphicsLayer {
                    if (sticky != null) {
                        // 订阅列表滚动与布局变化：只在绘制阶段刷新，不触发重组或布局。
                        sticky.scrollSignal()
                        sticky.layoutTick.intValue
                        // 短于一块屏的工作过程不吸顶：不施加钳位位移，摘要行随整块内容正常滚走。
                        translationY = if (stickyEligible) metrics.translation(sticky.pinTopPx) else 0f
                    }
                    alpha = if (pinned) 0f else 1f
                }
                .onGloballyPositioned { metrics.setHeaderHeight(it.size.height.toFloat()) },
        ) {
            WorkHeader(
                thinking = thinking,
                thinkingStreaming = thinkingStreaming,
                tools = tools,
                elapsedMs = elapsedMs,
                working = active || toolBusy || answering,
                answering = answering,
                open = open,
                onToggle = toggleHeader,
                expandable = expandable,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (open || foldVisible) {
            FoldBody(progress = { foldProgress.value }) {
            Column(
                modifier = Modifier
                    .padding(bottom = 6.dp)
                    .onGloballyPositioned {
                        bodyCoords[0] = it
                        bodyHeightPx[0] = it.size.height
                        sticky?.let { state -> state.layoutTick.intValue = state.layoutTick.intValue + 1 }
                    }
                    .then(
                        if (blurBackdrop) {
                            // 摘要行吸顶时的渐变模糊由聊天页固定图层统一完成（不在此处挂 RenderEffect，避免随滚动重建闪烁）。
                            Modifier
                        } else {
                            // 模糊不可用时的退路：摘要行吸顶时把它身后的正文抠掉，露出页面背景；下沿做渐变淡出。
                            Modifier
                                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                .drawWithContent {
                                    drawContent()
                                    val state = sticky ?: return@drawWithContent
                                    state.scrollSignal()
                                    state.layoutTick.intValue
                                    val hiddenBottom = stickyHiddenBottom(metrics, state, bodyCoords[0], stickyEligible)
                                    if (hiddenBottom <= 0f) return@drawWithContent
                                    val fade = StickyBackdropFade.toPx()
                                    val end = (hiddenBottom + fade).coerceAtMost(size.height)
                                    if (end <= 0f) return@drawWithContent
                                    drawRect(
                                        brush = Brush.verticalGradient(
                                            colors = listOf(Color.Transparent, Color.Black),
                                            startY = hiddenBottom,
                                            endY = hiddenBottom + fade,
                                        ),
                                        topLeft = Offset(0f, 0f),
                                        size = Size(size.width, end),
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                        },
                    ),
            ) {
                val timelineItems = remember(entries, stageNotes) { buildTimeline(entries, stageNotes) }
                // 「仅显示阶段文本」自动展开视图只保留阶段文本；手动展开后显示完整时间线（思考块 + 工具调用 + 阶段文本）。
                val visibleItems = remember(timelineItems, stageOnlyStageView) {
                    visibleTimeline(timelineItems, stageOnlyStageView)
                }
                // 仅显示阶段文本且未手动展开：思考 / 工具被隐藏时，在正文开头给一个展开入口，点开看完整思考过程。
                if (stageOnlyStageView && (hasThought || hasTools)) {
                    ExpandThinkingRow(
                        onClick = {
                            manualOpen = 1
                            onOpenChange?.invoke(true)
                            requestExpand()
                        },
                    )
                }
                var thoughtOrdinal = 0
                visibleItems.forEach { item ->
                    when (item) {
                        is TimelineItem.Stage -> {
                            val stageKey = "stage-${item.note.callIds.firstOrNull() ?: item.note.text}"
                            key(stageKey) {
                                // 新出现的阶段正文跟着本轮一起淡入上移；历史消息不播。
                                val entrance = rememberWorkEntrance("node-$stageKey", animated = active)
                                StageNoteBlock(item.note.text, modifier = Modifier.workEntrance(entrance))
                            }
                        }
                        is TimelineItem.Node -> key(item.entry.stableKey) {
                            val isThought = item.entry is WorkEntry.Thought
                            val continued = isThought && thoughtOrdinal > 0
                            if (isThought) thoughtOrdinal++
                            EntryNode(
                                entry = item.entry,
                                terminal = item.terminal,
                                continuedThought = continued,
                                animateEntrance = active,
                            )
                        }
                    }
                }
                // 尚未定性的流式正文：放在工作过程展开区末尾，随展开 / 收起一起显隐。
                tail?.invoke()
            }
            }
        }
    }
}

/**
 * 工作过程展开区的高度容器：把完整内容按 [progress]（1 = 完全展开，0 = 收起）裁成对应高度并裁剪绘制。
 * 直接在布局阶段读进度，只触发重新测量 / 重绘、不重组；内容始终按完整高度测量，
 * 内部 onGloballyPositioned 量到的也是完整高度，折叠途中不会跳变。
 * 正文层额外随进度淡入淡出并轻微上下位移（只作用于正文内容，摘要行与云朵 Logo 不参与渐隐），消除高度硬裁切的生硬感。
 */
@Composable
private fun FoldBody(
    progress: () -> Float,
    content: @Composable () -> Unit,
) {
    Layout(
        content = {
            Box(
                modifier = Modifier.graphicsLayer {
                    val p = progress().coerceIn(0f, 1f)
                    // smoothstep：展开前段就基本显形，收起末段快速淡出，与高度曲线配合更柔和。
                    val eased = p * p * (3f - 2f * p)
                    alpha = eased
                    translationY = -(1f - p) * 6.dp.toPx()
                },
            ) {
                content()
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .clipToBounds(),
    ) { measurables, constraints ->
        val placeable = measurables.first().measure(constraints)
        val height = (placeable.height * progress().coerceIn(0f, 1f)).roundToInt()
        layout(placeable.width, height) {
            placeable.placeRelative(0, 0)
        }
    }
}

/**
 * 工作过程展开 / 收起动画时长（ms）：按内容完整高度温和增长（约一屏展开 340ms / 收起 470ms）。
 * 展开限制在 220–460ms；收起放慢到 300–560ms，缓起缓停收得从容，不显得一把抽走。
 */
private fun foldDurationFor(bodyHeightPx: Int, screenHeightPx: Float, opening: Boolean = true): Int {
    if (bodyHeightPx <= 0) return if (opening) 240 else 300
    val screens = (bodyHeightPx / screenHeightPx.coerceAtLeast(1f)).coerceAtMost(2f)
    val base = if (opening) 230f else 320f
    val extra = if (opening) 110f else 150f
    return (base + extra * screens).roundToInt()
        .coerceIn(if (opening) 220 else 300, if (opening) 460 else 560)
}

/** 「仅显示阶段文本」自动展开时的入口行：点开后展开完整时间线（思考过程与工具调用）。 */
@Composable
private fun ExpandThinkingRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(top = 2.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(modifier = Modifier.width(RailSlotWidth + RailTextGap))
        VaporText(
            text = "展开思考过程",
            style = VaporType.Caption.copy(fontSize = 12.5.sp),
            color = VaporColors.Primary,
            maxLines = 1,
        )
        FoldChevron(
            open = true,
            contentDescription = null,
            modifier = Modifier.padding(start = 2.dp),
            tint = VaporColors.Primary,
        )
    }
}

/**
 * 工作过程（思考过程 + 工具调用）在未手动切换时的展开状态：
 * - 全折叠：始终收起；
 * - 全显示：始终展开；
 * - 思考时显示：思考流式输出时立即展开；思考结束后的工具调用 / 等待阶段保持展开；
 *   模型还在流式写的文字（尚未定性，可能是阶段正文）留在工作过程里，不算回答、不收起；
 *   确认这一轮是最终回答（写完且不带工具调用，[answerBodyVisible] 为 true）后立刻收起并保持收起，
 *   直到下一轮思考开始。
 * - 仅显示阶段文本：流式期间（[active] 且尚未确认最终回答）有阶段文本（[hasStageText]）时才自动展开；
 *   自动展开区只渲染阶段文本，思考块与工具调用都隐藏；确认是最终回答后立刻收起；
 *   没有阶段文本时保持收起，但若还有思考过程 / 工具调用（[hasThought] / [hasTools]），摘要行仍可点击手动展开完整时间线；
 *   自动展开期间点「展开思考过程」也可手动展开看完整思考过程与工具调用。
 * 手动展开 / 收起（[manualOpen] 为 1 / 0）始终优先，直到切换档位才回到默认；
 * 但「仅显示阶段文本」确实没有任何内容可看时，手动展开也保持收起。
 */
internal fun workProcessOpen(
    display: ThinkingDisplay,
    manualOpen: Int,
    thinkingStreaming: Boolean,
    hasThought: Boolean,
    active: Boolean,
    answerBodyVisible: Boolean,
    hasStageText: Boolean = false,
    hasTools: Boolean = false,
): Boolean = when (manualOpen) {
    0 -> false
    1 -> display != ThinkingDisplay.STAGE_ONLY || hasThought || hasTools || hasStageText
    else -> when (display) {
        ThinkingDisplay.COLLAPSED -> false
        ThinkingDisplay.EXPANDED -> true
        ThinkingDisplay.WHILE_THINKING ->
            !answerBodyVisible && (thinkingStreaming || (hasThought && active))
        ThinkingDisplay.STAGE_ONLY ->
            hasStageText && active && !answerBodyVisible
    }
}

/** 时间线混合条目：普通节点（思考 / 工具调用）或插在对应工具调用前的阶段正文。 */
internal sealed interface TimelineItem {
    data class Node(val entry: WorkEntry, val terminal: Boolean) : TimelineItem
    data class Stage(val note: WorkStageNote) : TimelineItem
}

/**
 * 按显示档位筛选时间线：`stageOnly = true`（「仅显示阶段文本」自动展开视图）只保留阶段正文，
 * 隐藏思考块与工具调用；手动展开（`stageOnly = false`）与其他档位原样返回完整时间线。
 */
internal fun visibleTimeline(items: List<TimelineItem>, stageOnly: Boolean): List<TimelineItem> =
    if (stageOnly) items.filterIsInstance<TimelineItem.Stage>() else items

internal fun buildTimeline(entries: List<WorkEntry>, stageNotes: List<WorkStageNote>): List<TimelineItem> {
    val noteByFirstCall = HashMap<String, Int>()
    stageNotes.forEachIndexed { index, note ->
        note.callIds.firstOrNull()?.let { callId -> noteByFirstCall.putIfAbsent(callId, index) }
    }
    val used = HashSet<Int>()
    val out = ArrayList<TimelineItem>(entries.size + stageNotes.size)
    entries.forEachIndexed { index, entry ->
        if (entry is WorkEntry.Call) {
            val noteIndex = noteByFirstCall[entry.step.callId]
            if (noteIndex != null && used.add(noteIndex)) {
                out += TimelineItem.Stage(stageNotes[noteIndex])
            }
        }
        out += TimelineItem.Node(entry, index == entries.lastIndex)
    }
    // 没匹配到工具步骤的阶段正文（理论上不会出现）仍按顺序补在末尾，避免丢失。
    stageNotes.forEachIndexed { index, note ->
        if (index !in used && note.text.isNotBlank()) out += TimelineItem.Stage(note)
    }
    return out
}

/** 阶段正文块身后的底板圆角（只在实时墨色需要压平背景时才画出来）。 */
private val StageNotePlateShape = VaporCorners.Soft

/** 阶段正文折叠时的最大行数：注释降到两行以内，完整内容点开再看。 */
private const val STAGE_NOTE_COLLAPSED_LINES = 2

/**
 * 过程区里的阶段正文块：位于时间线竖线右侧同列，竖线段用强调色。
 * 视觉上比最终回答弱一档（14sp 常规字重、次级色），默认最多两行、超出省略，点按展开 / 收起全文。
 */
@Composable
private fun StageNoteBlock(text: String, modifier: Modifier = Modifier) {
    // 阶段注释直接压在半透明页面底色上：实时采样文字正后方的背景，亮 / 花背景上自动加底板、柔光或转深墨。
    val inkState = rememberAnnotationInkState()
    val ink = inkState.ink
    val halo = rememberAnnotationHalo(ink, LocalDensity.current)
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var overflowing by remember(text) { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 5.dp, bottom = 9.dp)
            .drawBehind {
                val axis = RailSlotWidth.toPx() / 2f
                drawLine(
                    color = VaporColors.Primary.copy(alpha = 0.85f),
                    start = Offset(axis, 0f),
                    end = Offset(axis, size.height),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            },
    ) {
        // 外层比旧版少留 6dp，内层用底板内边距补回：铺不铺底板，文字落点都不变。
        var textModifier = Modifier
            .fillMaxWidth()
            .padding(start = RailSlotWidth + 2.dp)
            .annotationInkRegion(inkState)
            .then(
                if (overflowing || expanded) {
                    Modifier.clickable { expanded = !expanded }
                } else {
                    Modifier
                },
            )
        if (ink.plateAlpha > 0f) {
            textModifier = textModifier
                .clip(StageNotePlateShape)
                .background(ink.plateColor())
        }
        VaporText(
            text = text,
            modifier = textModifier.padding(horizontal = 6.dp, vertical = 3.dp),
            style = VaporType.BodySmall.copy(
                fontSize = 14.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.Normal,
                shadow = halo,
            ),
            color = ink.tint(VaporColors.OnSurface, baseAlpha = 0.94f),
            maxLines = if (expanded) Int.MAX_VALUE else STAGE_NOTE_COLLAPSED_LINES,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layout -> if (!expanded) overflowing = layout.hasVisualOverflow },
            // 阶段正文是模型输出，不走界面词典本地化。
            localize = false,
        )
    }
}

@Composable
private fun WorkHeader(
    thinking: String,
    thinkingStreaming: Boolean,
    tools: List<ToolStep>,
    elapsedMs: Long?,
    working: Boolean,
    answering: Boolean,
    open: Boolean,
    onToggle: () -> Unit,
    /** 展开区是否有内容可看；false 时不显示箭头、点摘要行也不响应（仅显示阶段文本且既无阶段文本也无思考 / 工具调用时）。 */
    expandable: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val currentCall = tools.lastOrNull { it.status == ToolStatus.Running }
    // 阶段状态检测：只读已有的流式信号（思考流 / 工具步骤 / 正文流），不追加提示词、不调用模型。
    val stage = detectWorkStage(
        pending = working,
        thinkingStreaming = thinkingStreaming,
        runningTool = currentCall,
        answering = answering,
        tools = tools,
    )
    // 摘要行保持简短：运行中显示阶段文案（固定短句 / 工具名·关键参数）；结束后显示「耗时」在最前，再接工具统计。
    // 流式输出时 WorkHeader 会随每帧重组，摘要必须按真正依赖的信号缓存，避免每帧重复计算。
    val summary = if (stage != WorkStage.Done) {
        // 工具阶段只依赖当前工具步骤（leadThinking 在该步创建后固定），且不再从思考里摘句子；其余阶段是常量。
        remember(stage, currentCall) {
            clipStageText(workStageLine(stage, currentCall) ?: "处理中…")
        }
    } else {
        remember(thinking, tools, elapsedMs) {
            val tally = WorkTally(
                thoughtBlocks = countThoughtBlocks(thinking, tools),
                toolCalls = tools.size,
                toolFailures = tools.count { it.status == ToolStatus.Failed },
            )
            // 耗时取本轮真实墙钟耗时（含模型思考 / 等待 / 工具执行）；旧消息没有记录时才退回工具耗时之和。
            val totalDuration = workHeaderElapsedMs(elapsedMs, tools)
            val parts = ArrayList<String>(2)
            formatToolDuration(totalDuration)?.let { parts += "耗时 $it" }
            tally.describe().takeIf { it.isNotBlank() }?.let { parts += it }
            parts.joinToString(" · ").ifBlank { "已完成" }
        }
    }
    val logoState = when {
        stage == WorkStage.Done -> VaporLogoState.Afk
        currentCall != null -> VaporLogoState.Searching
        stage == WorkStage.Answering -> VaporLogoState.Bubble
        thinking.isNotBlank() -> VaporLogoState.Thinking
        else -> VaporLogoState.Afk // 等待模型回复 / 处理中：使用悠闲的待机动画
    }
    // 摘要行也是直接压在页面底色上的注释文字：随实时背景调整墨色 / 柔光。
    val inkState = rememberAnnotationInkState()
    val ink = inkState.ink
    val halo = rememberAnnotationHalo(ink, LocalDensity.current)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = RailRowHeight)
            .clickable(enabled = expandable, onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.width(RailSlotWidth),
            contentAlignment = Alignment.Center,
        ) {
            VaporLogo(
                modifier = Modifier.size(18.dp),
                state = logoState,
                // 浅色模式左侧小 Logo 始终走强调色；深色保持原样（运行中强调色、完成后墨白）。
                tint = if (working || VaporColors.isLight) VaporColors.Primary else ink.tint(VaporColors.OnSurface, baseAlpha = 0.84f),
                contentDescription = null,
            )
        }
        Spacer(modifier = Modifier.width(RailTextGap))
        ShimmerCaption(
            text = summary,
            live = working,
            style = VaporType.BodySmall.copy(fontSize = 13.5.sp, shadow = halo),
            tint = ink.tint(VaporColors.OnSurface, baseAlpha = 0.96f),
            maxLines = 1,
            liveAlpha = 0.92f,
            sheenTint = ink.tint(VaporColors.OnSurface, baseAlpha = 1f),
            modifier = Modifier.weight(1f, fill = false).annotationInkRegion(inkState),
        )
        if (expandable) {
            FoldChevron(
                open = open,
                contentDescription = VaporI18n.localize(if (open) "收起工作过程" else "展开工作过程"),
                modifier = Modifier.padding(start = 4.dp, end = 4.dp),
                tint = ink.tint(VaporColors.OnSurface, baseAlpha = 0.66f, muted = true),
            )
        }
    }
}

/** 已发送请求、还没收到模型首个输出（思考 / 工具 / 正文）时的等待行，显示已等待秒数。 */
@Composable
fun AgentRunWaitingRow(modifier: Modifier = Modifier) {
    val origin = remember { SystemClock.elapsedRealtime() }
    val elapsed by produceState(0, origin) {
        while (true) {
            value = ((SystemClock.elapsedRealtime() - origin) / 1_000L).toInt()
            delay(1_000L)
        }
    }
    val label = if (elapsed >= 1) "等待模型回复 · ${elapsed} 秒" else "等待模型回复…"
    val inkState = rememberAnnotationInkState()
    val ink = inkState.ink
    val halo = rememberAnnotationHalo(ink, LocalDensity.current)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .heightIn(min = RailRowHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.width(RailSlotWidth),
            contentAlignment = Alignment.Center,
        ) {
            // 等待模型回复时沿用 Vapor Logo 的悠闲状态（AFK 待机动画），与工作过程摘要行的小 Logo 一致。
            VaporLogo(
                modifier = Modifier.size(NodeOrbSize),
                state = VaporLogoState.Afk,
                tint = VaporColors.Primary,
                contentDescription = null,
            )
        }
        Spacer(modifier = Modifier.width(RailTextGap))
        ShimmerCaption(
            text = label,
            live = true,
            style = VaporType.BodySmall.copy(fontSize = 13.5.sp, shadow = halo),
            tint = ink.tint(VaporColors.OnSurface, baseAlpha = 0.94f),
            sheenTint = ink.tint(VaporColors.OnSurface, baseAlpha = 1f),
            modifier = Modifier.weight(1f, fill = false).annotationInkRegion(inkState),
        )
    }
}

@Composable
private fun EntryNode(
    entry: WorkEntry,
    terminal: Boolean,
    continuedThought: Boolean = false,
    /** 本轮仍在进行：新出现的节点播一次入场淡入上移；历史消息 / 已完成的轮次直接落定。 */
    animateEntrance: Boolean = false,
) {
    when (entry) {
        is WorkEntry.Thought -> {
            val entrance = rememberWorkEntrance("node-${entry.stableKey}", animated = animateEntrance)
            TimelineNode(
                logo = true,
                phase = if (entry.live) StepPhase.Busy else StepPhase.Complete,
                terminal = terminal,
                modifier = Modifier.workEntrance(entrance),
            ) {
                ThoughtRow(
                    entryKey = entry.stableKey,
                    text = entry.content,
                    streaming = entry.live,
                    seconds = entry.seconds,
                    continued = continuedThought,
                )
            }
        }

        is WorkEntry.Call -> {
            // 工具步骤自带真实创建时间：已经过去超过动画时长的旧步骤（正在运行的旧会话重新打开）不再补播。
            val entrance = rememberWorkEntrance(
                key = "node-${entry.stableKey}",
                animated = animateEntrance,
                createdAt = entry.step.startedAt,
            )
            ToolCallNode(
                step = entry.step,
                terminal = terminal,
                modifier = Modifier.workEntrance(entrance),
            )
        }
    }
}

/** 工具调用：独立一行，点击展开参数与结果详情。 */
@Composable
private fun ToolCallNode(
    step: ToolStep,
    terminal: Boolean,
    modifier: Modifier = Modifier,
) {
    val live = step.status == ToolStatus.Running
    var opened by rememberSaveable(step.callId) { mutableStateOf(false) }
    var previewRef by remember(step.callId) { mutableStateOf<String?>(null) }
    val syncFold = LocalChatFoldSync.current
    val seconds = rememberStepElapsed(step.callId, live)
    val failed = step.status == ToolStatus.Failed
    val verdict = remember(step.status, step.resultSummary) { toolVerdict(step) }
    val duration = formatToolDuration(step.durationMs)
    val hasDetail = !step.command.isNullOrBlank() || !step.resultSummary.isNullOrBlank()
    // 工具调用的标题 / 结果 / 耗时同属注释文字：跟随实时背景调整墨色与柔光。
    val inkState = rememberAnnotationInkState()
    val ink = inkState.ink
    val halo = rememberAnnotationHalo(ink, LocalDensity.current)
    val toggler = if (hasDetail) {
        Modifier.clickable {
            val target = !opened
            if (target) syncFold()
            opened = target
        }
    } else {
        Modifier
    }

    TimelineNode(
        icon = toolVisual(step.toolName),
        phase = step.status.displayPhase,
        terminal = terminal,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = RailRowHeight)
                    .then(toggler)
                    .annotationInkRegion(inkState)
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    ShimmerCaption(
                        text = toolStepHeadline(step),
                        live = live,
                        style = VaporType.BodySmall.copy(fontSize = 13.5.sp, shadow = halo),
                        tint = if (live) {
                            ink.tint(VaporColors.OnSurface, baseAlpha = 1f)
                        } else {
                            ink.tint(VaporColors.OnSurface, baseAlpha = 0.86f, muted = true)
                        },
                        sheenTint = ink.tint(VaporColors.OnSurface, baseAlpha = 1f),
                    )
                    // 结果评语（成功 / 失败摘要）出来时平滑展开淡入，避免调用结束时行高硬跳一下。
                    AnimatedVisibility(
                        visible = !verdict.isNullOrBlank(),
                        enter = fadeIn(tween(durationMillis = 180, easing = VaporMotion.Standard)) +
                            expandVertically(
                                animationSpec = tween(durationMillis = 220, easing = VaporMotion.Standard),
                                expandFrom = Alignment.Top,
                            ),
                        exit = fadeOut(tween(durationMillis = 120)) +
                            shrinkVertically(
                                animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
                                shrinkTowards = Alignment.Top,
                            ),
                    ) {
                        VaporText(
                            text = verdict.orEmpty(),
                            style = VaporType.Caption.copy(shadow = halo),
                            color = if (failed) {
                                ink.tint(VaporColors.Error, baseAlpha = 1f)
                            } else {
                                ink.tint(VaporColors.OnSurface, baseAlpha = 0.78f, muted = true)
                            },
                            maxLines = 1,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                }
                val trailing = when {
                    live && seconds != null && seconds >= 1 -> "$seconds 秒"
                    !live -> duration
                    else -> null
                }
                if (trailing != null) {
                    VaporText(
                        text = trailing,
                        style = VaporType.Caption.copy(shadow = halo),
                        color = if (failed) {
                            ink.tint(VaporColors.Error, baseAlpha = 1f)
                        } else {
                            ink.tint(VaporColors.OnSurface, baseAlpha = 0.78f, muted = true)
                        },
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                if (hasDetail) {
                    FoldChevron(
                        open = opened,
                        contentDescription = VaporI18n.localize(if (opened) "收起工具详情" else "展开工具详情"),
                        modifier = Modifier.padding(start = 6.dp, end = 4.dp),
                        tint = ink.tint(VaporColors.OnSurface, baseAlpha = 0.66f, muted = true),
                    )
                }
            }
            // 工具产出的截图 / 图片紧跟对应工具节点进入消息流，不再统一堆到整条回复底部。
            if (step.images.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    step.images.forEach { path ->
                        VaporPhoto(
                            ref = path,
                            contentDescription = VaporI18n.localize("截图"),
                            modifier = Modifier.fillMaxWidth(0.5f),
                            corner = 12.dp,
                            fitWidth = true,
                            maxHeight = 160.dp,
                            onClick = { previewRef = path },
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = opened,
                enter = UnfoldEnter,
                exit = FoldExit,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CallDetail(step = step)
                }
            }
        }
    }
    previewRef?.let { ref ->
        ChatImageViewerDialog(ref = ref, onDismiss = { previewRef = null })
    }
}

/** 运行中每秒刷新步骤已用秒数。 */
@Composable
private fun rememberStepElapsed(callId: String, live: Boolean): Int? {
    if (!live) return null
    val origin = rememberSaveable(callId) { SystemClock.elapsedRealtime() }
    val elapsed by produceState(
        initialValue = ((SystemClock.elapsedRealtime() - origin) / 1_000L).toInt(),
        callId,
        origin,
    ) {
        while (true) {
            value = ((SystemClock.elapsedRealtime() - origin) / 1_000L).toInt()
            delay(1_000L)
        }
    }
    return elapsed
}

/** 吸顶摘要行下沿在正文图层坐标系里的位置（px）；未吸顶或不允许吸顶时为 0。 */
private fun stickyHiddenBottom(
    metrics: StickyHeaderMetrics,
    state: ChatStickyState,
    body: LayoutCoordinates?,
    eligible: Boolean,
): Float {
    if (!eligible) return 0f
    val block = metrics.coords?.takeIf { it.isAttached } ?: return 0f
    val target = body?.takeIf { it.isAttached } ?: return 0f
    val pinOffset = metrics.translation(state.pinTopPx)
    if (pinOffset <= 0.5f) return 0f
    val headerBottom = block.positionInRoot().y + pinOffset + metrics.headerHeightPx
    return headerBottom - target.positionInRoot().y
}

/** 工作过程顶部摘要行的吸顶度量：整块布局坐标实时查询，摘要行高度在布局回调里写入状态（供模糊层定高）。 */
internal class StickyHeaderMetrics {
    var coords: LayoutCoordinates? = null
    var headerHeightPx: Float by mutableFloatStateOf(0f)
        private set

    fun setHeaderHeight(heightPx: Float) {
        if (heightPx != headerHeightPx) headerHeightPx = heightPx
    }

    /**
     * 摘要行要向下偏移的距离（px）：
     * - 整块还没滚到钳位线时不偏；
     * - 摘要行越过钳位线后钳在线上不动；
     * - 整块底边也越过钳位线后，摘要行被底边顶出去，随内容一起滚走。
     */
    fun translation(pinTopPx: Float): Float {
        val block = coords?.takeIf { it.isAttached } ?: return 0f
        val top = block.positionInRoot().y
        val bottom = top + block.size.height
        val desired = pinTopPx - top
        val limit = bottom - top - headerHeightPx
        return desired.coerceIn(0f, limit.coerceAtLeast(0f))
    }
}
/** 吸顶摘要行顶层：跟随列表块位置绘制，脱离页面模糊层以保证文字清晰。 */
@Composable
internal fun PinnedHeaderOverlay(
    stickyState: ChatStickyState,
    /** 三页翻页进度：1 = 对话页居中；0（虚拟屏页）/2（工作台）时摘要行随对话页一起滑走（不做渐隐：里面的云朵永不半透明）。 */
    chatPageProgress: () -> Float,
) {
    val slot = stickyState.pinnedHeader ?: return
    var overlayTop by remember { mutableFloatStateOf(0f) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayTop = it.positionInRoot().y }
            .graphicsLayer {
                stickyState.scrollSignal()
                stickyState.layoutTick.intValue
                val block = slot.metrics.coords
                translationY = if (block != null && block.isAttached) {
                    block.positionInRoot().y + slot.metrics.translation(stickyState.pinTopPx) - overlayTop
                } else {
                    -10000f
                }
                val p = chatPageProgress()
                // 与对话页同一条位移轨迹：翻去工作台向左滑走，翻回主界面向右滑走。
                // 只跟着滑走、不做透明度渐隐：摘要行里有云朵 Logo，云朵永远不半透明。
                translationX = (1f - p) * size.width
                alpha = 1f
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = VaporSize.ChatContentPadding),
        ) {
            slot.content()
        }
    }
}