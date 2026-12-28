// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.overlay

import studio.unl.vapor.i18n.VaporI18n
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pencilcore.vapor.android.ForegroundOverlayBus
import com.pencilcore.vapor.android.VirtualDisplayOverlayBus
import com.pencilcore.vapor.android.display.VirtualDisplayInfo
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType

/** 悬浮胶囊的强调色：与悬浮云朵 Logo 同一支强调色（跟随主题强调色，浅色模式用解析后的深色强调色），只用来点出当前正在做的事。 */
private val OverlayAccent: Color
    get() = VaporColors.Primary

/** Edge-attached capsule: square edge on the screen side, 24dp rounding on the free side. */
private fun capsuleShape(isLeft: Boolean): RoundedCornerShape =
    if (isLeft) {
        VaporCorners.CapsuleEnd as RoundedCornerShape
    } else {
        VaporCorners.CapsuleStart as RoundedCornerShape
    }

/** 胶囊的宽度（悬浮窗与主界面预览共用同一尺寸）：336dp 在五枚圆钮之外还给阶段文案留出一行小字的空间。 */
internal val CapsuleWidth = 336.dp

/** 胶囊的状态与阶段演示内容。 */
internal data class CapsuleUi(
    val isLeft: Boolean = true,
    val active: Boolean = true,
    val paused: Boolean = false,
    val takeover: Boolean = false,
    /** 阶段演示：当前阶段的一行小字（如「正在打开设置」），点它展开步骤。 */
    val stageText: String = "",
    /** 阶段演示：已走过的步骤，展开后逐条出现。 */
    val steps: List<String> = emptyList(),
    /** 模型当前真实的思考流（展开后以实时滚动文本显示，不是占位假文案）。 */
    val thought: String = "",
)

/**
 * 点按悬浮球后从屏幕同侧边缘滑出的「胶囊」（前台操作 / 虚拟屏共用）。
 *
 * 形态：贴边、与球同高的小窗口（由 ForegroundBallController 控制宽度与位置），
 * 窗口只占胶囊这么大、不覆盖全屏、没有遮罩，胶囊外的触摸照常落回下面的应用。
 * Solid surface plus 1dp hairline; square on the attached screen edge, 24dp rounding on the free side.
 * 内容（简单 M3）：
 * - 左：Vapor 云朵 Logo；
 * - 中：一行阶段小字 + 小箭头，点它展开 / 收起步骤列表（分割线 + 圆点步骤行），展开只往下长、顶部不动；
 * - 右：暂停/继续、追加（仅前台模式）、回到会话（回到发起本任务的对话页）、隐藏（收起胶囊并把悬浮球藏起来）、停止 小圆按钮（不再有叉叉：点胶囊外面即收起）；
 * - 前台模式的「追加」：点按先暂停 Agent，在主行下方展开一行补充指令输入栏，发送后交回 Agent 恢复运行；
 * - 整条胶囊都可以按住拖动，松手按位置 / 甩动速度吸附回左缘或右缘。
 */
@Composable
internal fun OverlayCapsule(
    ui: CapsuleUi,
    open: Boolean,
    modifier: Modifier = Modifier,
    /** 虚拟屏会话：非空时展开区里（步骤左/右侧）显示虚拟屏实时画面；点画面进入只读预览，不会立即接管。 */
    virtualSession: VirtualDisplayInfo? = null,
    onTogglePause: () -> Unit = {},
    onReturnToConversation: () -> Unit = {},
    onOpenPreview: (() -> Unit)? = null,
    /** 隐藏：收起胶囊并把悬浮球藏起来（本轮屏幕操作期间不再显示，任务照常运行）；为 null 时不显示该按钮。 */
    onHide: (() -> Unit)? = null,
    onStop: () -> Unit = {},
    /** 前台模式的「追加」：输入栏是否展开、切换按钮、提交补充指令；onToggleSupplement 为 null 时不显示该入口。 */
    supplementOpen: Boolean = false,
    onToggleSupplement: (() -> Unit)? = null,
    onSubmitSupplement: ((String) -> Unit)? = null,
    onDragStart: (() -> Unit)? = null,
    onDrag: ((dx: Float, dy: Float) -> Unit)? = null,
    onDragEnd: ((velocityX: Float) -> Unit)? = null,
) {
    val attention = ui.paused || ui.takeover
    val accent = if (attention) VaporColors.Warning else OverlayAccent
    val stage = ui.stageText.trim().ifBlank { if (ui.paused) "已暂停" else "正在处理…" }
    val shownSteps = remember(ui.steps) { ui.steps.filter { it.isNotBlank() }.takeLast(5) }
    val hasSteps = shownSteps.isNotEmpty()
    val hasThought = ui.thought.isNotBlank()
    // 虚拟屏模式下即使还没有动作步骤，也能展开看虚拟屏画面；有真实思考流时也能展开看实时思考。
    val canExpand = hasSteps || hasThought || virtualSession != null
    val shape = remember(ui.isLeft) { capsuleShape(ui.isLeft) }
    // 虚拟屏模式（胶囊里有虚拟屏画面）默认直接展开过程 + 画面；前台模式仍默认收起，点阶段行再展开。
    // 以 virtualSession != null 为 key：前台模式中途拿到虚拟屏会话时也会自动展开；用户手动收起后保持收起。
    var expanded by remember(virtualSession != null) { mutableStateOf(virtualSession != null) }
    val chevronAngle by animateFloatAsState(
        targetValue = if (expanded && canExpand) 180f else 0f,
        animationSpec = tween(140, easing = VaporMotion.Standard),
        label = "stageChevron",
    )
    val dragEnabled = onDragStart != null && onDrag != null && onDragEnd != null
    val dragStartCb by rememberUpdatedState(onDragStart)
    val dragCb by rememberUpdatedState(onDrag)
    val dragEndCb by rememberUpdatedState(onDragEnd)

    Column(
        modifier = modifier
            // 不做 animateContentSize 高度动画：展开高度固定、一次到位，避免逐帧 relayout 导致的慢和卡。
            // 内容也不再做自己的淡入 / 缩放：呼出和收起只保留窗口滑入 / 滑出这一条动画，避免多层动画叠在一起。
            .clip(shape)
            .background(VaporColors.OverlayCapsuleSurface)
            .border(1.dp, VaporColors.OverlayCapsuleBorder, shape)
            // 整条胶囊可按住拖动：越过触摸阈值才接管（按钮点击、阶段行点击不受影响），拖动后丢弃点击。
            // 位移直接按手指上一帧增量回调，1:1 跟手无滞后；松手用最近 100ms 采样算横向甩动速度。
            .pointerInput(dragEnabled) {
                if (!dragEnabled) return@pointerInput
                val samples = ArrayDeque<Pair<Long, Float>>()
                var movedX = 0f
                var movedY = 0f
                var lastMoveAt = 0L
                fun velocityX(): Float {
                    if (lastMoveAt > 0L && SystemClock.uptimeMillis() - lastMoveAt > 90L) return 0f
                    val first = samples.firstOrNull() ?: return 0f
                    val last = samples.lastOrNull() ?: return 0f
                    val span = (last.first - first.first).toFloat()
                    return if (span >= 16f) (last.second - first.second) * 1000f / span else 0f
                }
                detectDragGestures(
                    onDragStart = {
                        samples.clear()
                        movedX = 0f
                        movedY = 0f
                        lastMoveAt = 0L
                        dragStartCb?.invoke()
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        movedX += dragAmount.x
                        movedY += dragAmount.y
                        val t = change.uptimeMillis
                        lastMoveAt = t
                        samples.add(t to movedX)
                        while (samples.size > 2 && t - samples.first().first > 100L) {
                            samples.removeFirst()
                        }
                        // 控制器按「起手位置 + 累计位移」定位（不是增量），这里传从起手到现在的总位移。
                        dragCb?.invoke(movedX, movedY)
                    },
                    onDragEnd = {
                        val vx = velocityX()
                        samples.clear()
                        dragEndCb?.invoke(vx)
                    },
                    onDragCancel = {
                        samples.clear()
                        dragEndCb?.invoke(0f)
                    },
                )
            }
            // 胶囊自身吞掉所有触摸：点在内边距 / 图标间隙上不会穿透到下面的应用。
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {},
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(start = 8.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FloatingVaporLogo(
                sideIsLeft = ui.isLeft,
                modifier = Modifier.size(24.dp),
                contentDescription = "Vapor",
            )
            Spacer(Modifier.width(6.dp))
            // ── 阶段演示：一行阶段小字，点它展开 / 收起步骤 ──
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(VaporCorners.Soft)
                    .clickable(
                        enabled = canExpand,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { expanded = !expanded }
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Spacer(Modifier.width(6.dp))
                VaporText(
                    text = stage,
                    modifier = Modifier.weight(1f),
                    style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium),
                    color = if (attention) VaporColors.Warning else VaporColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (canExpand) {
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = VaporI18n.localize(if (expanded) "收起步骤" else "展开步骤"),
                        tint = VaporColors.OnSurfaceVariant,
                        modifier = Modifier
                            .size(16.dp)
                            .graphicsLayer { rotationZ = chevronAngle },
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            // ── 操作：暂停/继续 · 追加（仅前台） · 回到会话 · 隐藏 · 停止（叉叉已去掉：点胶囊外面收起） ──
            // 回到会话：收起胶囊并把这条任务所属的会话页带到前台，不暂停 / 不结束 Agent。
            CapsuleRoundButton(
                icon = if (ui.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                label = if (ui.paused) "继续" else "暂停",
                tint = if (ui.paused) accent else VaporColors.OnSurface,
                enabled = ui.active,
                onClick = onTogglePause,
            )
            if (onToggleSupplement != null) {
                Spacer(Modifier.width(3.dp))
                // 追加：仅前台操作时显示（虚拟屏有接管页自己的「追加」）；展开中按钮高亮。
                CapsuleRoundButton(
                    icon = Icons.Outlined.AddComment,
                    label = "追加",
                    tint = if (supplementOpen) accent else VaporColors.OnSurface,
                    background = if (supplementOpen) accent.copy(alpha = 0.16f) else VaporColors.StateOverlayHover,
                    border = if (supplementOpen) accent.copy(alpha = 0.42f) else VaporColors.BorderStrong,
                    onClick = onToggleSupplement,
                )
            }
            Spacer(Modifier.width(3.dp))
            CapsuleRoundButton(
                icon = VaporGhostIcons.Chat,
                label = "回到会话",
                onClick = onReturnToConversation,
            )
            if (onHide != null) {
                Spacer(Modifier.width(3.dp))
                // 隐藏：收起胶囊并把悬浮球藏到屏幕外，本轮屏幕操作期间不再显示（不暂停 / 不停止 Agent）。
                CapsuleRoundButton(
                    icon = Icons.Outlined.VisibilityOff,
                    label = "隐藏",
                    onClick = onHide,
                )
            }
            Spacer(Modifier.width(3.dp))
            CapsuleRoundButton(
                icon = Icons.Rounded.Stop,
                label = "停止",
                tint = VaporColors.Error,
                background = VaporColors.Error.copy(alpha = 0.14f),
                border = VaporColors.Error.copy(alpha = 0.22f),
                enabled = ui.active || open,
                onClick = onStop,
            )
        }

        // ── 追加：展开一行补充指令输入栏（展开只向下长高、顶部不动；窗口由控制器临时挪到屏幕顶部让开键盘） ──
        if (onToggleSupplement != null && onSubmitSupplement != null) {
            AnimatedVisibility(
                visible = supplementOpen,
                enter = fadeIn(tween(80)),
                exit = fadeOut(tween(60)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(thickness = 1.dp, color = VaporColors.OverlayCapsuleBorder)
                    CapsuleSupplementBar(onSubmit = onSubmitSupplement)
                }
            }
        }

        // ── 展开区：固定 3 倍胶囊主行高度（3 × 56dp = 168dp），点阶段文字快速展开/收起、不做逐帧高度动画 ──
        // 前台模式：仅步骤列表；虚拟屏模式：步骤在左/右，虚拟屏实时画面在另一侧，点画面只进入只读预览（不立即接管）。
        AnimatedVisibility(
            visible = expanded && canExpand,
            enter = fadeIn(tween(80)),
            exit = fadeOut(tween(60)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(thickness = 1.dp, color = VaporColors.OverlayCapsuleBorder)
                if (virtualSession != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(CapsuleExpandedHeight)
                            .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (ui.isLeft) {
                            CapsuleProcessColumn(
                                thought = ui.thought,
                                steps = shownSteps,
                                accent = accent,
                                paused = ui.paused,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )
                            Spacer(Modifier.width(8.dp))
                            CapsuleVirtualPreview(
                                session = virtualSession,
                                onClick = onOpenPreview ?: onReturnToConversation,
                                modifier = Modifier
                                    .width(CapsuleVirtualPreviewWidth)
                                    .fillMaxHeight(),
                            )
                        } else {
                            CapsuleVirtualPreview(
                                session = virtualSession,
                                onClick = onOpenPreview ?: onReturnToConversation,
                                modifier = Modifier
                                    .width(CapsuleVirtualPreviewWidth)
                                    .fillMaxHeight(),
                            )
                            Spacer(Modifier.width(8.dp))
                            CapsuleProcessColumn(
                                thought = ui.thought,
                                steps = shownSteps,
                                accent = accent,
                                paused = ui.paused,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )
                        }
                    }
                } else {
                    CapsuleProcessColumn(
                        thought = ui.thought,
                        steps = shownSteps,
                        accent = accent,
                        paused = ui.paused,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(CapsuleExpandedHeight),
                    )
                }
            }
        }
    }
}

/** 胶囊里的「追加」输入栏：单行输入补充指令，点发送或键盘发送键提交并交回 Agent。 */
@Composable
private fun CapsuleSupplementBar(onSubmit: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // 窗口在点「追加」时才切到可获焦：等它拿到窗口焦点、输入框挂进胶囊后再请求焦点并弹出软键盘。
    LaunchedEffect(Unit) {
        delay(180)
        runCatching { focusRequester.requestFocus() }
        runCatching { keyboard?.show() }
    }
    fun submit() {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        text = ""
        onSubmit(trimmed)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(38.dp)
                .clip(VaporCorners.Soft)
                .background(VaporColors.StateOverlayHover)
                .border(1.dp, VaporColors.OverlayCapsuleBorder, VaporCorners.Soft)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                textStyle = TextStyle(color = VaporColors.OnSurface, fontSize = 13.sp),
                cursorBrush = SolidColor(VaporColors.Primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) {
                            VaporText(
                                text = "追加指令并交回 Agent…",
                                style = VaporType.BodySmall.copy(fontSize = 13.sp),
                                color = VaporColors.Placeholder,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
            )
        }
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (text.isBlank()) VaporColors.StateOverlayHover else VaporColors.Primary)
                .border(1.dp, if (text.isBlank()) VaporColors.BorderStrong else Color.Transparent, CircleShape)
                .clickable(
                    enabled = text.isNotBlank(),
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { submit() },
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Send,
                contentDescription = "发送补充指令",
                modifier = Modifier.size(16.dp),
                tint = if (text.isBlank()) VaporColors.OnSurfaceVariant else VaporColors.OnPrimary,
            )
        }
    }
}

/** 展开区高度：3 倍胶囊主行（3 × 56dp）。 */
private val CapsuleExpandedHeight = 168.dp

/** 展开区里虚拟屏实时画面的宽度（与 168dp 高一起，够放一块竖向手机画面）。 */
private val CapsuleVirtualPreviewWidth = 104.dp

/** 展开区里的真实过程列：真实执行步骤（最近的屏幕动作）+ 模型当前真实的思考流（实时滚动）。 */
@Composable
private fun CapsuleProcessColumn(
    thought: String,
    steps: List<String>,
    accent: Color,
    paused: Boolean,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    // 思考流只取尾部一小段（最后约 360 字），流式更新时开销小又不丢当前内容。
    val thoughtTail = remember(thought) {
        val trimmed = thought.trim()
        if (trimmed.length <= 360) trimmed else trimmed.takeLast(360)
    }
    // 内容更新（新动作 / 思考流增长）时滚到底，看到的是当前真实进度。
    LaunchedEffect(steps.size, thought) {
        scroll.scrollTo(Int.MAX_VALUE)
    }
    Column(
        modifier = modifier
            .verticalScroll(scroll)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (steps.isEmpty() && thoughtTail.isEmpty()) {
            VaporText(
                text = if (paused) "已暂停" else "正在思考…",
                style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp),
                color = VaporColors.OnSurface.copy(alpha = 0.90f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        steps.forEachIndexed { index, step ->
            val last = index == steps.lastIndex && thoughtTail.isEmpty()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(if (last) 5.dp else 4.dp)
                        .clip(CircleShape)
                        .background(if (last) accent else VaporColors.OnSurface.copy(alpha = 0.22f)),
                )
                Spacer(Modifier.width(9.dp))
                VaporText(
                    text = step,
                    modifier = Modifier.weight(1f),
                    style = VaporType.BodySmall.copy(
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        fontWeight = if (last) FontWeight.Medium else FontWeight.Normal,
                    ),
                    color = if (last) VaporColors.OnSurface else VaporColors.OnSurface.copy(alpha = 0.86f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (thoughtTail.isNotEmpty()) {
            VaporText(
                text = thoughtTail,
                modifier = Modifier.fillMaxWidth(),
                style = VaporType.BodySmall.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                color = VaporColors.OnSurface.copy(alpha = 0.92f),
            )
        }
    }
}

/** 胶囊里的虚拟屏实时画面：直接取 AgentDisplay.frames 的当前帧，按原比例居中显示；点一下临时接管（外面打开虚拟屏）。 */
@Composable
private fun CapsuleVirtualPreview(
    session: VirtualDisplayInfo,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val manager = remember(context) { VirtualDisplayManager.get(context.applicationContext) }
    val display = remember(session.id, session.displayId) {
        runCatching { manager.displayFor(session.id) }.getOrNull()
    }
    val frameFlow = remember(display) { display?.frames }
    val emptyFlow = remember { MutableStateFlow<Bitmap?>(null) }
    val frame by (frameFlow ?: emptyFlow).collectAsState()
    val imageBitmap = remember(frame) { frame?.let { runCatching { it.asImageBitmap() }.getOrNull() } }
    Box(
        modifier = modifier
            .clip(VaporCorners.Soft)
            .background(VaporColors.VirtualCaptureBackdrop)
            .clickable(
                enabled = onClick != null,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick?.invoke() },
        contentAlignment = Alignment.Center,
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = VaporI18n.localize("虚拟屏实时画面，点按临时接管"),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else {
            VaporText(
                text = "等待画面…",
                style = VaporType.BodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = VaporColors.OnSurfaceVariant,
            )
        }
    }
}

/** 悬浮球胶囊的实时数据入口：状态取 [AgentRunControl] 与前台/虚拟屏总线，操作落到 [ForegroundBallController]。 */
@Composable
internal fun OverlayTaskPanelContent(controller: ForegroundBallController) {
    val runState by AgentRunControl.state.collectAsState(initial = AgentRunControl.state.value)
    val fg by ForegroundOverlayBus.state.collectAsState(initial = ForegroundOverlayBus.state.value)
    val virt by VirtualDisplayOverlayBus.state.collectAsState(initial = VirtualDisplayOverlayBus.state.value)
    val mode by controller.mode.collectAsState(initial = controller.mode.value)
    val closing by controller.panelClosing.collectAsState(initial = false)
    val supplementOpen by controller.supplementOpen.collectAsState(initial = controller.supplementOpen.value)
    val dockedLeft by controller.dockedLeftFlow.collectAsState(initial = controller.dockedLeft)
    val isVirtual = when (mode) {
        OverlayBallMode.VIRTUAL -> true
        OverlayBallMode.FOREGROUND -> false
        null -> virt.active || virt.sessionId != null
    }
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val paused = runState.phase == RunPhase.PAUSED
    val rawStage = runState.stage.trim()
    val actionNote = if (isVirtual) virt.actionNote else fg.actionNote
    // 单行阶段文案直接用真实的阶段输出（思考阶段是模型当前思考流最后一句，工具阶段是真实工具/动作摘要）；
    // 不再把「正在思考…」折叠成占位假文案。流式思考时原始文案每个 token 都在变，直接绑定会一直闪，
    // 所以按固定节奏采样（约 650ms 一次）；暂停 / 接管状态切换立即生效。
    val immediateStage = paused || runState.takeover
    val liveStage = when {
        immediateStage -> "已暂停"
        rawStage.isNotBlank() -> rawStage
        actionNote.isNotBlank() -> actionNote.trim()
        else -> "正在处理…"
    }
    val stageText = rememberStableStage(liveStage, immediateStage)
    val context = LocalContext.current
    val displayManager = remember(context) { VirtualDisplayManager.get(context.applicationContext) }
    val sessions by displayManager.sessionsFlow.collectAsState()
    // 虚拟屏模式下取当前会话：胶囊里直接嵌实时画面（会话关闭 / 前台模式时为空，不显示预览）。
    val virtualSession = remember(isVirtual, sessions, virt.sessionId) {
        if (!isVirtual) {
            null
        } else {
            sessions.firstOrNull { it.id == virt.sessionId }
                ?: virt.sessionId?.let { id -> runCatching { displayManager.info(id) }.getOrNull() }
        }
    }
    OverlayCapsule(
        ui = CapsuleUi(
            isLeft = dockedLeft,
            active = runState.active,
            paused = paused,
            takeover = runState.takeover,
            stageText = stageText,
            steps = runState.steps,
            thought = runState.thought,
        ),
        virtualSession = virtualSession,
        open = entered && !closing,
        onTogglePause = { controller.togglePause() },
        // 回到会话：虚拟屏模式用这块屏的 ownerConversationId，前台模式由控制器取受监督运行所属会话。
        onReturnToConversation = { controller.returnToConversation(virtualSession?.ownerConversationId) },
        onOpenPreview = { controller.returnToVapor(autoTakeover = false) },
        // 隐藏：收起胶囊并把悬浮球藏起来，任务照常在后台跑。
        onHide = { controller.hideBall() },
        onStop = { controller.stopTask() },
        // 追加只在前台操作模式显示；虚拟屏接管界面有自己的「追加」入口。
        supplementOpen = supplementOpen,
        onToggleSupplement = if (!isVirtual) ({ controller.toggleSupplementInput() }) else null,
        onSubmitSupplement = if (!isVirtual) ({ text -> controller.submitSupplement(text) }) else null,
        onDragStart = { controller.beginPanelDrag() },
        onDrag = { dx, dy -> controller.dragPanelBy(dx, dy) },
        onDragEnd = { vx -> controller.endPanelDrag(vx) },
    )
}

/** 把高频变化的阶段文案稳定成低频采样（约 650ms 一次），避免胶囊主行文字一直闪；[immediate] 为真时直接显示。 */
@Composable
private fun rememberStableStage(candidate: String, immediate: Boolean, intervalMs: Long = 650L): String {
    var shown by remember { mutableStateOf(candidate) }
    val latest by rememberUpdatedState(candidate)
    LaunchedEffect(immediate, intervalMs) {
        if (immediate) {
            shown = latest
            return@LaunchedEffect
        }
        while (isActive) {
            val next = latest
            if (next != shown) shown = next
            delay(intervalMs)
        }
    }
    return if (immediate) candidate else shown
}

/** 预览弹窗里演示用的阶段脚本：阶段小字 + 对应走过的步骤。 */
private val PreviewStages = listOf(
    "正在打开设置" to "打开系统设置",
    "正在查找蓝牙开关" to "在设置里找到「蓝牙」",
    "正在打开蓝牙" to "点击蓝牙开关",
    "正在确认结果" to "确认蓝牙已开启",
)

/**
 * 主界面「胶囊预览」的系统悬浮胶囊内容：与真实任务胶囊共用同一个 [OverlayCapsule] 和拖拽 / 吸附逻辑，
 * 但运行在真正的 TYPE_ACCESSIBILITY_OVERLAY 浮层窗口里（由 ForegroundBallController.showPanel(preview = true) 承载），
 * 不在 Vapor 界面树里。阶段小字自动推进、步骤逐步累积；点阶段文字展开 / 收起；点胶囊外面 / 停止 / 接管则滑回边缘关闭。
 */
@Composable
internal fun CapsulePreviewOverlayContent(controller: ForegroundBallController) {
    val closing by controller.panelClosing.collectAsState(initial = false)
    val dockedLeft by controller.dockedLeftFlow.collectAsState(initial = controller.dockedLeft)
    var paused by remember { mutableStateOf(false) }
    var stageIndex by remember { mutableIntStateOf(0) }
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    LaunchedEffect(paused, closing) {
        if (paused || closing) return@LaunchedEffect
        while (isActive) {
            delay(1500L)
            stageIndex = (stageIndex + 1) % PreviewStages.size
        }
    }
    val steps = remember(stageIndex) { PreviewStages.take(stageIndex + 1).map { it.second } }
    OverlayCapsule(
        ui = CapsuleUi(
            isLeft = dockedLeft,
            active = !closing,
            paused = paused,
            stageText = when {
                closing -> "已结束预览"
                paused -> "已暂停"
                else -> PreviewStages[stageIndex].first
            },
            steps = steps,
        ),
        open = entered && !closing,
        onTogglePause = { paused = !paused },
        onReturnToConversation = { controller.closePreviewPanel() },
        onOpenPreview = { controller.closePreviewPanel() },
        onHide = { controller.hideBall() },
        onStop = { controller.closePreviewPanel() },
        onDragStart = { controller.beginPanelDrag() },
        onDrag = { dx, dy -> controller.dragPanelBy(dx, dy) },
        onDragEnd = { vx -> controller.endPanelDrag(vx) },
    )
}

@Composable
private fun CapsuleRoundButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
    iconSize: Dp = 16.dp,
    tint: Color = VaporColors.OnSurface,
    background: Color = VaporColors.StateOverlayHover,
    border: Color = VaporColors.BorderStrong,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(if (enabled) background else background.copy(alpha = background.alpha * 0.5f))
            .border(1.dp, border, CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) tint else tint.copy(alpha = 0.35f),
            modifier = Modifier.size(iconSize),
        )
    }
}
