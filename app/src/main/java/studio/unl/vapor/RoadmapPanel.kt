// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import studio.unl.vapor.chat.ChatGlyphs
import studio.unl.vapor.chat.NoticeKind
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType

/** 路线图节点的执行阶段：等待模型 / 已完成 / 失败中断。 */
internal enum class RoadmapPhase { Running, Done, Failed }

/** 助手节点里模型中途输出的一句阶段消息（说完这句后发起了工具调用）。 */
internal data class RoadmapStage(
    val key: String,
    val text: String,
)

/** 路线图时间线上的一条事件：用户提问、助手消息（阶段消息 + 主文本）或系统通知。 */
internal sealed interface RoadmapEvent {
    val id: String
    /** 对应聊天消息的 [ChatItem.id]，点按节点时据此定位原消息。 */
    val itemId: Long
    val phase: RoadmapPhase

    data class User(
        override val id: String,
        override val itemId: Long,
        val text: String,
    ) : RoadmapEvent {
        override val phase: RoadmapPhase = RoadmapPhase.Done
    }

    data class Assistant(
        override val id: String,
        override val itemId: Long,
        /** 阶段消息：模型中途输出、随后发起工具调用的正文，按发生顺序排列。 */
        val stages: List<RoadmapStage>,
        /** 主文本：本轮最终回复（不含思考过程与阶段消息）。 */
        val text: String,
        val running: Boolean,
    ) : RoadmapEvent {
        override val phase: RoadmapPhase = if (running) RoadmapPhase.Running else RoadmapPhase.Done
    }

    data class Notice(
        override val id: String,
        override val itemId: Long,
        val title: String,
        val detail: String?,
        val failed: Boolean,
    ) : RoadmapEvent {
        override val phase: RoadmapPhase = if (failed) RoadmapPhase.Failed else RoadmapPhase.Done
    }
}

/** 面板头部用的一行统计：节点总数、阶段消息条数、失败数与是否有节点在跑。 */
internal data class RoadmapSummary(
    val nodes: Int,
    val stages: Int,
    val failed: Int,
    val running: Boolean,
)

/**
 * 取助手消息里的阶段消息：落库轮次中带工具调用的那一轮正文（模型中途说给用户的话），
 * 思考过程与工具调用都不进路线图；旧消息没有 rounds 时没有阶段消息可取。
 */
internal fun roadmapStages(item: ChatItem): List<RoadmapStage> {
    if (item.rounds.isEmpty()) return emptyList()
    val out = ArrayList<RoadmapStage>()
    var lastText = ""
    item.rounds.forEachIndexed { index, round ->
        if (round.callIds.isEmpty()) return@forEachIndexed
        val text = round.text.trim()
        if (text.isEmpty() || text == lastText) return@forEachIndexed
        out += RoadmapStage(key = "stage-${item.id}-$index", text = text)
        lastText = text
    }
    return out
}

/**
 * 取助手消息的主文本：落库轮次中不带工具调用的正文（最终回复）；
 * 旧消息没有 rounds 时退回整段正文 [ChatItem.text]。
 */
internal fun roadmapMainText(item: ChatItem): String {
    if (item.rounds.isEmpty()) return item.text.trim()
    return item.rounds
        .filter { it.callIds.isEmpty() && it.text.isNotBlank() }
        .joinToString("\n\n") { it.text.trim() }
}

/** 把当前会话的消息流整理成路线图事件序列；命令类内部条目不进入路线。 */
internal fun roadmapEvents(items: List<ChatItem>): List<RoadmapEvent> = buildList {
    items.forEach { item ->
        when (item.role) {
            "user" -> add(RoadmapEvent.User("user-${item.id}", item.id, item.text.trim()))
            "assistant" -> add(
                RoadmapEvent.Assistant(
                    id = "assistant-${item.id}",
                    itemId = item.id,
                    stages = roadmapStages(item),
                    text = roadmapMainText(item),
                    running = item.pending || item.streamPhase != null,
                ),
            )
            "notice" -> {
                val notice = item.notice
                val failed = notice?.let {
                    it.kind == NoticeKind.RuntimeFailed ||
                        it.kind == NoticeKind.Interrupted ||
                        it.kind == NoticeKind.OutputAnomaly
                } ?: false
                add(
                    RoadmapEvent.Notice(
                        id = "notice-${item.id}",
                        itemId = item.id,
                        title = notice?.title ?: item.text.trim(),
                        detail = notice?.caption,
                        failed = failed,
                    ),
                )
            }
            else -> Unit
        }
    }
}

internal fun roadmapSummary(events: List<RoadmapEvent>): RoadmapSummary {
    var stages = 0
    var failed = 0
    var running = false
    events.forEach { event ->
        if (event.phase == RoadmapPhase.Running) running = true
        if (event.phase == RoadmapPhase.Failed) failed++
        if (event is RoadmapEvent.Assistant) stages += event.stages.size
    }
    return RoadmapSummary(nodes = events.size, stages = stages, failed = failed, running = running)
}

/**
 * 聊天页右上角路线图面板：左侧事件时间线回顾本轮会话过程，点按节点跳回原消息，右下角提供
 * 上一节点 / 下一节点快速定位；支持点遮罩或向右拖动关闭。
 * 槽位规则见 `docs/orchestration-layout.md`：路线图仅出现在聊天页右上角。
 */
@Composable
fun RoadmapPanel(
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
    onJumpToMessage: (Long) -> Unit = {},
) {
    val items = viewModel.items
    val events = remember(items) { roadmapEvents(items) }
    val summary = remember(events) { roadmapSummary(events) }
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val panelWidth = minOf(320.dp, (configuration.screenWidthDp - 48).dp.coerceAtLeast(240.dp))
    val dismissThresholdPx = with(density) { 88.dp.toPx() }
    val scope = rememberCoroutineScope()

    val listState = remember { LazyListState(firstVisibleItemIndex = events.lastIndex.coerceAtLeast(0)) }
    var seenCount by remember { mutableIntStateOf(events.size) }
    var followTail by remember { mutableStateOf(true) }
    val dragging by listState.interactionSource.collectIsDraggedAsState()

    val dragOffset = remember { Animatable(0f) }

    // 面板打开期间的新事件：用户没有往上翻看历史时，自动跟到最新节点。
    LaunchedEffect(events.size) {
        if (events.size > seenCount && events.isNotEmpty() && followTail) {
            listState.animateScrollToItem(events.lastIndex)
        }
        seenCount = events.size
    }
    // 手指拖动结束后按是否还能继续下滚来恢复 / 暂停自动跟随。
    LaunchedEffect(dragging) {
        if (!dragging) followTail = !listState.canScrollForward
    }

    val canPrev by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8 }
    }
    val canNext by remember { derivedStateOf { listState.canScrollForward } }

    val jumpTo: (Long) -> Unit = { itemId ->
        onJumpToMessage(itemId)
        onDismiss()
    }

    // 系统返回键先关掉路线图面板，而不是落到 ChatScreen 的「返回主界面」处理（面板留在主界面上方）。
    BackHandler(onBack = onDismiss)

    // 外层只负责拦截点击关闭面板，不再铺 Scrim 遮罩：面板左侧直接露出原页面，不留多余底色。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxHeight()
                .width(panelWidth)
                .graphicsLayer { translationX = dragOffset.value }
                .clip(VaporCorners.CapsuleStart)
                .background(VaporColors.PopoverSurface)
                .border(1.dp, VaporColors.BorderSubtle, VaporCorners.CapsuleStart)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val next = (dragOffset.value + dragAmount).coerceAtLeast(0f)
                            scope.launch { dragOffset.snapTo(next) }
                        },
                        onDragEnd = {
                            scope.launch {
                                if (dragOffset.value > dismissThresholdPx) {
                                    onDismiss()
                                } else {
                                    dragOffset.animateTo(0f, tween(VaporMotion.DurationDismiss, easing = VaporMotion.EmphDecelerate))
                                }
                            }
                        },
                        onDragCancel = {
                            scope.launch {
                                dragOffset.animateTo(0f, tween(VaporMotion.DurationDismiss, easing = VaporMotion.EmphDecelerate))
                            }
                        },
                    )
                },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars),
            ) {
                RoadmapHeader(summary = summary, onDismiss = onDismiss)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(VaporColors.Hairline),
                )

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (events.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            VaporEmptyState(
                                title = "还没有路线事件",
                                subtitle = "本轮对话的过程会显示在这里",
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 104.dp),
                        ) {
                            itemsIndexed(events, key = { _, event -> event.id }) { index, event ->
                                RoadmapEventRow(
                                    event = event,
                                    connectTop = index > 0,
                                    connectBottom = index < events.lastIndex,
                                    onJump = { jumpTo(event.itemId) },
                                )
                            }
                            item(key = "roadmap-hint") {
                                VaporText(
                                    text = "点按节点可定位到原消息",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    style = VaporType.Caption,
                                    color = VaporColors.TextTertiary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                )
                            }
                        }

                        RoadmapScrollDock(
                            canPrev = canPrev,
                            canNext = canNext,
                            onPrev = {
                                val index = listState.firstVisibleItemIndex
                                val target = if (index > 0 && listState.firstVisibleItemScrollOffset <= 8) index - 1 else index
                                if (target in events.indices) {
                                    followTail = false
                                    scope.launch { listState.animateScrollToItem(target) }
                                }
                            },
                            onNext = {
                                val index = listState.firstVisibleItemIndex
                                val target = (index + 1).coerceAtMost(events.lastIndex)
                                if (target > index) {
                                    scope.launch {
                                        listState.animateScrollToItem(target)
                                        if (target == events.lastIndex) followTail = true
                                    }
                                }
                            },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 12.dp, bottom = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RoadmapHeader(summary: RoadmapSummary, onDismiss: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    VaporText(
                        text = "路线图",
                        style = VaporType.PageTitle,
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                    if (summary.running) {
                        Spacer(Modifier.width(8.dp))
                        RoadmapStatusPill(
                            text = "进行中",
                            dotColor = VaporColors.Primary,
                            fgColor = VaporColors.Primary,
                            bgColor = VaporColors.PrimaryTint,
                        )
                    }
                }
                if (summary.nodes > 0) {
                    val subtitle = if (summary.stages > 0) {
                        "共 ${summary.nodes} 个节点 · ${summary.stages} 条阶段消息"
                    } else {
                        "共 ${summary.nodes} 个节点"
                    }
                    VaporText(
                        text = subtitle,
                        modifier = Modifier.padding(top = 2.dp),
                        style = VaporType.Caption,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            VaporIconButton(
                icon = VaporIcons.Close,
                contentDescription = "关闭路线图",
                onClick = onDismiss,
            )
        }
        if (summary.failed > 0) {
            Row(modifier = Modifier.padding(top = 6.dp)) {
                RoadmapStatusPill(
                    text = "${summary.failed} 次失败",
                    dotColor = VaporColors.Error,
                    fgColor = VaporColors.Error,
                    bgColor = VaporColors.Error.copy(alpha = 0.10f),
                )
            }
        }
    }
}

@Composable
private fun RoadmapStatusPill(text: String, dotColor: Color, fgColor: Color, bgColor: Color) {
    Row(
        modifier = Modifier
            .clip(VaporCorners.Pill)
            .background(bgColor)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(VaporCorners.Pill)
                .background(dotColor),
        )
        Spacer(Modifier.width(5.dp))
        VaporText(text = text, style = VaporType.Caption, color = fgColor, maxLines = 1)
    }
}

@Composable
private fun RoadmapEventRow(
    event: RoadmapEvent,
    connectTop: Boolean,
    connectBottom: Boolean,
    onJump: () -> Unit,
) {
    val appear = remember(event.id) { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = appear,
        enter = fadeIn(tween(VaporMotion.DurationDismiss)) +
            slideInHorizontally(tween(VaporMotion.DurationSymbol)) { it / 5 },
    ) {
        val running = event.phase == RoadmapPhase.Running
        val railColor = when (event.phase) {
            RoadmapPhase.Running -> VaporColors.Primary.copy(alpha = 0.55f)
            RoadmapPhase.Failed -> VaporColors.Error.copy(alpha = 0.35f)
            RoadmapPhase.Done -> VaporColors.OutlineVariant
        }
        val interaction = rememberVaporInteractionSource()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.Top,
        ) {
            // 左侧时间线轨道：上下连线画在徽标后面，行与行之间连续不断开。
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .fillMaxHeight(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val centerX = size.width / 2f
                    // 徽标距行顶 6dp、直径 28dp：圆心固定在 20dp 处，上下连线都以它为锚点。
                    val badgeCenterY = 20.dp.toPx()
                    val strokeWidth = 2.dp.toPx()
                    if (connectTop) {
                        drawLine(railColor, Offset(centerX, 0f), Offset(centerX, badgeCenterY), strokeWidth)
                    }
                    if (connectBottom) {
                        drawLine(railColor, Offset(centerX, badgeCenterY), Offset(centerX, size.height), strokeWidth)
                    }
                }
                Box(modifier = Modifier.padding(top = 6.dp)) {
                    RoadmapNodeBadge(event)
                }
            }
            Spacer(Modifier.width(4.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(top = 8.dp, bottom = 8.dp, end = 6.dp)
                    .clip(VaporCorners.Soft)
                    .then(
                        if (running) {
                            Modifier
                                .background(VaporColors.PrimaryTint.copy(alpha = 0.55f))
                                .border(1.dp, VaporColors.Primary.copy(alpha = 0.22f), VaporCorners.Soft)
                        } else {
                            Modifier
                        },
                    )
                    .vaporPressOverlay(interaction)
                    .vaporClickable(interaction, onClick = onJump)
                    .padding(
                        horizontal = if (running) 10.dp else 4.dp,
                        vertical = if (running) 8.dp else 2.dp,
                    ),
            ) {
                when (event) {
                    is RoadmapEvent.User -> RoadmapTextBlock(
                        label = "你",
                        text = event.text,
                        tint = VaporColors.OnSurface,
                        localizeText = false,
                    )
                    is RoadmapEvent.Assistant -> {
                        // 不展示思考过程与工具调用：只按发生顺序展示阶段消息和主文本。
                        event.stages.forEachIndexed { index, stage ->
                            RoadmapTextBlock(
                                label = "阶段消息",
                                text = stage.text,
                                tint = VaporColors.OnSurfaceVariant,
                                localizeText = false,
                                modifier = Modifier.padding(top = if (index > 0) 6.dp else 0.dp),
                            )
                        }
                        RoadmapTextBlock(
                            label = "回复",
                            text = event.text,
                            tint = VaporColors.OnSurface,
                            localizeText = false,
                            live = event.running,
                            placeholder = if (event.running) "正在生成回复…" else null,
                            modifier = Modifier.padding(top = if (event.stages.isNotEmpty()) 6.dp else 0.dp),
                        )
                    }
                    is RoadmapEvent.Notice -> RoadmapTextBlock(
                        label = "系统",
                        text = event.title,
                        tint = if (event.failed) VaporColors.Error else VaporColors.OnSurfaceVariant,
                        caption = event.detail,
                    )
                }
            }
        }
    }
}

@Composable
private fun RoadmapTextBlock(
    label: String,
    text: String,
    tint: Color,
    localizeText: Boolean = true,
    caption: String? = null,
    placeholder: String? = null,
    live: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = label,
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
            if (live) {
                Spacer(Modifier.width(6.dp))
                RoadmapPulseDot(VaporColors.Primary)
            }
        }
        if (text.isNotBlank()) {
            VaporText(
                text = text,
                modifier = Modifier.padding(top = 2.dp),
                style = VaporType.BodySmall,
                color = tint,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                localize = localizeText,
            )
        } else if (!placeholder.isNullOrBlank()) {
            VaporText(
                text = placeholder,
                modifier = Modifier.padding(top = 2.dp),
                style = VaporType.BodySmall,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
        if (!caption.isNullOrBlank()) {
            VaporText(
                text = caption,
                modifier = Modifier.padding(top = 2.dp),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                localize = false,
            )
        }
    }
}

@Composable
private fun RoadmapNodeBadge(event: RoadmapEvent) {
    val phase = event.phase
    val background by animateColorAsState(
        targetValue = when (phase) {
            RoadmapPhase.Running -> VaporColors.PrimaryTint
            RoadmapPhase.Done -> VaporColors.SurfaceContainerHighest
            RoadmapPhase.Failed -> VaporColors.Error.copy(alpha = 0.12f)
        },
        animationSpec = tween(220),
        label = "roadmapBadgeBg",
    )
    val foreground by animateColorAsState(
        targetValue = when (phase) {
            RoadmapPhase.Running -> VaporColors.Primary
            RoadmapPhase.Done -> VaporColors.OnSurfaceVariant
            RoadmapPhase.Failed -> VaporColors.Error
        },
        animationSpec = tween(220),
        label = "roadmapBadgeFg",
    )
    val icon: ImageVector = when (event) {
        is RoadmapEvent.User -> VaporIcons.Persona
        is RoadmapEvent.Assistant -> VaporGhostIcons.Sparkle
        is RoadmapEvent.Notice -> if (event.failed) VaporGhostIcons.Warning else VaporGhostIcons.Info
    }
    val scale = if (phase == RoadmapPhase.Running) {
        val pulse = rememberInfiniteTransition(label = "roadmapBadgePulse")
        val value by pulse.animateFloat(
            initialValue = 1f,
            targetValue = 1.06f,
            animationSpec = infiniteRepeatable(
                animation = tween(700, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "roadmapBadgeScale",
        )
        value
    } else {
        1f
    }
    Box(
        modifier = Modifier
            .size(28.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(VaporCorners.Pill)
            .background(background)
            .then(
                if (phase == RoadmapPhase.Running) {
                    Modifier.border(1.dp, VaporColors.Primary.copy(alpha = 0.45f), VaporCorners.Pill)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = foreground,
        )
    }
}

@Composable
private fun RoadmapScrollDock(
    canPrev: Boolean,
    canNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(VaporCorners.Large)
            .background(VaporColors.SurfaceContainerHigh)
            .border(1.dp, VaporColors.OutlineVariant, VaporCorners.Large)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        VaporIconButton(
            icon = ChatGlyphs.ArrowUp,
            contentDescription = "上一节点",
            onClick = onPrev,
            enabled = canPrev,
            buttonSize = 40.dp,
            iconSize = 20.dp,
        )
        Box(
            modifier = Modifier
                .width(20.dp)
                .height(1.dp)
                .background(VaporColors.OutlineVariant),
        )
        VaporIconButton(
            icon = ChatGlyphs.ArrowDown,
            contentDescription = "下一节点",
            onClick = onNext,
            enabled = canNext,
            buttonSize = 40.dp,
            iconSize = 20.dp,
        )
    }
}

/** 运行中节点的呼吸小圆点：慢速明暗往复，不改变布局尺寸。 */
@Composable
private fun RoadmapPulseDot(color: Color, size: Dp = 6.dp) {
    val pulse = rememberInfiniteTransition(label = "roadmapPulseDot")
    val alpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(650, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "roadmapPulseDotAlpha",
    )
    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer { this.alpha = alpha }
            .clip(VaporCorners.Pill)
            .background(color),
    )
}