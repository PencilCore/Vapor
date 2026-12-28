// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import studio.unl.vapor.i18n.VaporI18n
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.Backspace
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.android.InputFieldSnapshot
import com.pencilcore.vapor.android.display.PresentedDisplay
import com.pencilcore.vapor.android.display.VirtualDisplayHealth
import com.pencilcore.vapor.android.display.VirtualDisplayInfo
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import studio.unl.vapor.AppearanceSettings
import studio.unl.vapor.VaporPageBackdrop
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.overlay.AgentRunControl
import studio.unl.vapor.overlay.RunPhase

/** 没有会话信息时占位卡片用的竖屏比例（与手机虚拟屏一致）。 */
private const val VirtualScreenPlaceholderAspect = 9f / 19.5f

/** 槽位网格里的一格：有实时画面的虚拟屏，或已移交主屏（没有画面，可收回虚拟屏）的应用卡片。 */
private sealed interface VirtualBoardSlot {
    val aspect: Float
    data class Live(val session: VirtualDisplayInfo) : VirtualBoardSlot {
        override val aspect: Float get() = session.width.toFloat() / session.height.coerceAtLeast(1).toFloat()
    }
    data class Presented(val item: PresentedDisplay) : VirtualBoardSlot {
        override val aspect: Float get() = VirtualScreenPlaceholderAspect
    }
}

/** 虚拟屏浮层卡片底色：深色沿用深灰玻璃；浅色用干净的柔白玻璃，与浅色主题的白卡片保持一致。 */
private val VirtualOverlaySurface: Color
    get() = VaporColors.OverlayGlassSurface
private val VirtualOverlayStrong: Color
    get() = VaporColors.OverlayGlassSurfaceStrong
private val VirtualOverlayChip: Color
    get() = VaporColors.OverlayGlassChip
private val VirtualOverlayBorder: Color
    get() = VaporColors.BorderSubtle

/** 外部 MCP 客户端发起的虚拟屏会话：ownerConversationId 是 MCP 桥接层生成的合成作用域（"mcp:<client>"），没有对应的 Vapor 对话可跳转。 */
internal fun isExternalMcpOwner(ownerConversationId: String?): Boolean =
    ownerConversationId?.startsWith("mcp:") == true

/** 外部 MCP 会话的客户端标识（"mcp:" 后面那段，通常是来源 IP 或 UA 摘要）；不是外部 MCP 会话时返回 null。 */
internal fun externalMcpClientLabel(ownerConversationId: String?): String? {
    if (!isExternalMcpOwner(ownerConversationId)) return null
    return ownerConversationId!!.removePrefix("mcp:").trim().ifBlank { "外部客户端" }
}

/** 「外部 MCP」小徽标：虚拟屏槽位 / 已移交主屏卡片上标出这是外部 MCP 客户端发起的会话。 */
@Composable
private fun ExternalMcpBadge(modifier: Modifier = Modifier, fontSize: Float = 9f) {
    Box(
        modifier = modifier
            .clip(VaporCorners.Small)
            .background(VaporColors.Primary)
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        VaporText(
            text = "外部 MCP",
            style = VaporType.Caption.copy(
                fontSize = fontSize.sp,
                lineHeight = (fontSize + 3f).sp,
                fontWeight = FontWeight.Bold,
            ),
            color = VaporColors.OnPrimary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 预览态右侧文字按钮列宽度（接管态改用 48dp 图标操作条，与软件内全屏接管一致）。 */
internal val VirtualActionColumnWidth = 96.dp

/**
 * 虚拟屏页主体：
 * - 顶部：只显示当前打开的虚拟屏，按数量自适应排布——1 块占一整行（一行一块），2/3/4 块每行最多两块
 *   （4 块即两行两列；3 块为第一行两块、第二行一块居中），每块按屏幕比例在分到的格子里等比放大并居中；
 *   没有打开的虚拟屏时显示一个同比例的占位槽位。点未选中的槽位切换选中，点已选中的槽位进入二级界面；
 * - 底部：一套统一控制区，只作用于当前选中的虚拟屏：重启 / 关闭 / 移交主屏 / 接管·交回；
 * - 已移交主屏的应用同样作为槽位网格里的一格（排在有画面的虚拟屏之后，同一套行列与尺寸），
 *   点格内的「收回虚拟屏」即可把主屏任务移回新的虚拟屏。
 */
@Composable
internal fun VirtualScreenBoard(
    sessions: List<VirtualDisplayInfo>,
    presented: List<PresentedDisplay>,
    recallingPackage: String?,
    runState: AgentRunControl.State,
    presenting: Boolean,
    onSlotBounds: (String, Rect) -> Unit,
    onExpand: (VirtualDisplayInfo) -> Unit,
    onTakeover: (VirtualDisplayInfo) -> Unit,
    onResume: () -> Unit,
    onPresent: (VirtualDisplayInfo) -> Unit,
    onRecallPresented: (PresentedDisplay) -> Unit,
    onClosePresented: (PresentedDisplay) -> Unit = {},
    healthById: Map<String, VirtualDisplayHealth> = emptyMap(),
    restartingId: String? = null,
    onRestart: (VirtualDisplayInfo) -> Unit = {},
    /** 当前对话页正在看的会话 id：与虚拟屏所属会话不一致时在底部控制栏显示「跳转」。 */
    currentConversationId: String = "",
    onOpenConversation: (String) -> Unit = {},
    showPresent: Boolean = true,
    showConversationJump: Boolean = true,
    /** 虚拟屏页当前是否可见：不可见时槽位画布不订阅预览帧，避免切到其它页后仍在后台持续取帧。 */
    live: Boolean = true,
    /** 当前放大 / 主屏接管中的会话 id：有聚焦时只让这一块保持实时预览，其余槽位停帧。 */
    focusedSessionId: String? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val manager = remember { VirtualDisplayManager.get(context) }
    val scope = rememberCoroutineScope()
    // 底部控制栏「关闭」：先弹确认，确认后释放当前选中的虚拟屏（会话消失、槽位自动收起）。
    var pendingClose by remember { mutableStateOf<VirtualDisplayInfo?>(null) }
    var closingId by remember { mutableStateOf<String?>(null) }
    // 当前正在切换横竖屏的会话 id：切方向 = 把虚拟屏宽高互换（不重启应用），旧界面树与坐标同时作废。
    var rotatingId by remember { mutableStateOf<String?>(null) }
    fun performRotate(session: VirtualDisplayInfo) {
        if (rotatingId != null) return
        rotatingId = session.id
        scope.launch {
            runCatching { manager.setOrientation(session.id) }
                .onFailure { t ->
                    Toast.makeText(
                        context,
                        VaporI18n.localize("切换横竖屏失败：${t.message ?: "未知错误"}"),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            rotatingId = null
        }
    }
    fun performClose(session: VirtualDisplayInfo) {
        if (closingId != null) return
        closingId = session.id
        pendingClose = null
        scope.launch {
            runCatching { manager.close(session.id) }
                .onFailure { t ->
                    Toast.makeText(
                        context,
                        VaporI18n.localize("关闭失败：${t.message ?: "未知错误"}"),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            closingId = null
        }
    }
    // 当前选中的虚拟屏：底部统一控制键都作用于它；默认选第一块，选中的屏消失后回退到第一块。
    var selectedId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sessions) {
        if (selectedId == null || sessions.none { it.id == selectedId }) {
            selectedId = sessions.firstOrNull()?.id
        }
    }
    val selectedSession = sessions.firstOrNull { it.id == selectedId } ?: sessions.firstOrNull()

    Column(modifier = modifier) {
        // 顶部槽位区：按当前打开的虚拟屏数量自适应（1 块 = 一行一块；多块 = 每行两块，4 块即两行两列），
        // 整块区域占满剩余高度，每块屏在分到的格子里按比例等比放大并居中。
        // 已移交主屏的卡片也是网格里的一格（排在虚拟屏之后），不再单独占一行。
        val boardSlots: List<VirtualBoardSlot> = sessions.map { VirtualBoardSlot.Live(it) } +
            presented.map { VirtualBoardSlot.Presented(it) }
        BoxWithConstraints(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            if (boardSlots.isEmpty()) {
                // 给下方的提示文字留出高度，占位卡按剩余空间等比缩放。
                val cardH = (maxHeight - 48.dp).coerceAtLeast(1.dp)
                val w = minOf(maxWidth, cardH * VirtualScreenPlaceholderAspect)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    VirtualEmptySlotCard(
                        modifier = Modifier
                            .width(w)
                            .height(w / VirtualScreenPlaceholderAspect),
                    )
                    VaporText(
                        text = "虚拟屏槽位空闲 · Agent 打开后台应用后会显示在这里",
                        style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                        color = VaporColors.TextTertiary,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                val rowGap = 12.dp
                val colGap = 12.dp
                val rows = boardSlots.chunked(2)
                val singleColumn = boardSlots.size == 1
                val cellW = (if (singleColumn) maxWidth else (maxWidth - colGap) / 2).coerceAtLeast(1.dp)
                val cellH = ((maxHeight - rowGap * (rows.size - 1)) / rows.size).coerceAtLeast(1.dp)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(rowGap),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    rows.forEach { rowSlots ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(colGap, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            rowSlots.forEach { slot ->
                                // 整个网格共用同一套格子尺寸与比例换算，已移交主屏的卡片和虚拟屏槽位等宽等高。
                                val aspect = slot.aspect.coerceIn(0.25f, 4f)
                                val w = minOf(cellW, cellH * aspect)
                                val cardModifier = Modifier
                                    .width(w)
                                    .height(w / aspect)
                                when (slot) {
                                    is VirtualBoardSlot.Live -> {
                                        val session = slot.session
                                        key(session.id) {
                                            VirtualBoardSlotCard(
                                                session = session,
                                                selected = session.id == selectedSession?.id,
                                                runState = runState,
                                                live = live && (focusedSessionId == null || focusedSessionId == session.id),
                                                health = healthById[session.id],
                                                onBounds = { rect -> onSlotBounds(session.id, rect) },
                                                onClick = {
                                                    if (session.id == selectedSession?.id) {
                                                        onExpand(session)
                                                    } else {
                                                        selectedId = session.id
                                                    }
                                                },
                                                modifier = cardModifier,
                                            )
                                        }
                                    }
                                    is VirtualBoardSlot.Presented -> {
                                        val item = slot.item
                                        val ownerConv = item.ownerConversationId?.takeIf { it.isNotBlank() }
                                        // 外部 MCP 会话没有可跳转的对话：不显示「跳转到该会话」，改用徽标标出来源。
                                        val mcpClient = externalMcpClientLabel(item.ownerConversationId)
                                        key("presented-${item.packageName}") {
                                            PresentedSlotCard(
                                                item = item,
                                                recalling = recallingPackage == item.packageName,
                                                fromOtherConversation = showConversationJump && mcpClient == null && ownerConv != null && ownerConv != currentConversationId,
                                                fromMcp = mcpClient != null,
                                                onJumpToConversation = { ownerConv?.let(onOpenConversation) },
                                                onClickRecall = { onRecallPresented(item) },
                                                onClickClose = {
                                                    // 仅移除「已移交主屏」卡片记录，主屏应用保持运行，不做 force-stop。
                                                    runCatching { manager.dismissPresented(item.packageName) }
                                                        .onFailure { t ->
                                                            Toast.makeText(
                                                                context,
                                                                VaporI18n.localize("关闭卡片失败：${t.message ?: "未知错误"}"),
                                                                Toast.LENGTH_SHORT,
                                                            ).show()
                                                        }
                                                    onClosePresented(item)
                                                },
                                                modifier = cardModifier,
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
        // 底部：统一的控制区（5 个控制键），只作用于当前选中的虚拟屏。
        if (selectedSession != null) {
            Spacer(Modifier.height(12.dp))
            val ownerConv = selectedSession.ownerConversationId?.takeIf { it.isNotBlank() }
            val mcpClient = externalMcpClientLabel(selectedSession.ownerConversationId)
            val fromOtherConversation = showConversationJump && mcpClient == null && ownerConv != null && ownerConv != currentConversationId
            VirtualBoardControlBar(
                session = selectedSession,
                runState = runState,
                health = healthById[selectedSession.id],
                presenting = presenting,
                restarting = restartingId == selectedSession.id,
                closing = closingId == selectedSession.id,
                rotating = rotatingId == selectedSession.id,
                onRotate = { performRotate(selectedSession) },
                mcpClient = mcpClient,
                fromOtherConversation = fromOtherConversation,
                onJumpToConversation = { ownerConv?.let(onOpenConversation) },
                onRestart = { onRestart(selectedSession) },
                onClose = { if (closingId == null) pendingClose = selectedSession },
                onTogglePause = { AgentRunControl.togglePause() },
                onPresent = { onPresent(selectedSession) },
                onTakeover = { onTakeover(selectedSession) },
                onResume = onResume,
            )
        }
        val closeTarget = pendingClose
        if (closeTarget != null) {
            CloseVirtualScreenDialog(
                session = closeTarget,
                onConfirm = { performClose(closeTarget) },
                onDismiss = { pendingClose = null },
            )
        }
    }
}

/** 顶部槽位里的一块虚拟屏：只显示实时画面 + 小图标/状态点，控制键统一放到底部控制区。 */
@Composable
private fun VirtualBoardSlotCard(
    session: VirtualDisplayInfo,
    selected: Boolean,
    runState: AgentRunControl.State,
    live: Boolean,
    health: VirtualDisplayHealth?,
    onBounds: (Rect) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 只认「这块屏」的接管：多屏时接管 A 屏不应让 B 屏也变成可触控。
    val takeover = runState.takeover && (runState.takeoverId == null || runState.takeoverId == session.id)
    // 已接管的选中屏直接接收触控；其余情况整个槽位都是「选中 / 进入二级界面」的点击区。
    val canvasInteractive = takeover && selected
    val shape = VaporCorners.Soft
    val interaction = rememberVaporInteractionSource()
    val offline = health != null && (!health.hostAlive || health.appOffline)
    val hasWarning = virtualHealthWarning(health) != null
    Box(
        modifier = modifier
            .onGloballyPositioned { onBounds(it.boundsInRoot()) }
            .clip(shape)
            .background(VirtualOverlaySurface, shape)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) VaporColors.Primary else VaporColors.GlassBorder,
                shape = shape,
            )
            .then(
                if (canvasInteractive) {
                    Modifier
                } else {
                    Modifier.vaporPressOverlay(interaction).vaporClickable(interaction, onClick = onClick)
                },
            ),
    ) {
        FitCanvas(
            session = session,
            modifier = Modifier.fillMaxSize().padding(2.dp),
            shape = VaporCorners.Soft,
            interactive = canvasInteractive,
            live = live,
        )
        // 左上角：小号应用图标（窄槽位只放图标，应用名与状态文字放在底部控制栏）。
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(4.dp)
                .clip(CircleShape)
                .background(VirtualOverlayStrong, CircleShape)
                .padding(3.dp),
        ) {
            AppIcon(
                packageName = session.packageName,
                size = 14.dp,
                userId = session.userId,
            )
        }
        // 右上角状态圆点：掉线标红，健康异常标黄。
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(7.dp)
                .clip(CircleShape)
                .background(
                    when {
                        offline -> VaporColors.Error
                        hasWarning -> VaporColors.Warning
                        else -> phaseColor(runState.phase)
                    },
                ),
        )
        // 左下角：外部 MCP 会话徽标（和对话里发起的虚拟屏区分）。
        if (isExternalMcpOwner(session.ownerConversationId)) {
            ExternalMcpBadge(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp),
            )
        }
    }
}

/** 空槽位占位：没有打开的虚拟屏时显示的一张与虚拟屏同比例的占位卡片。 */
@Composable
private fun VirtualEmptySlotCard(modifier: Modifier = Modifier) {
    val shape = VaporCorners.Soft
    Box(
        modifier = modifier
            .clip(shape)
            .background(VaporColors.GlassSurfaceSoft, shape)
            .border(1.dp, VaporColors.GlassBorder, shape),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            VaporIcon(
                imageVector = VaporGhostIcons.Screen,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = VaporColors.TextTertiary,
            )
            Spacer(Modifier.height(6.dp))
            VaporText(
                text = "空闲",
                style = VaporType.Caption.copy(fontSize = 10.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

/** 底部「关闭虚拟屏」的二次确认：关闭会结束该屏里运行的应用并释放虚拟屏。 */
@Composable
private fun CloseVirtualScreenDialog(
    session: VirtualDisplayInfo,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val visual = rememberAppVisual(session.packageName, session.userId)
    VaporConfirmDialog(
        title = "关闭虚拟屏？",
        message = "将结束「${visual.label}」在虚拟屏中的运行并释放这块虚拟屏，应用内未保存的进度会丢失。",
        confirmText = "关闭虚拟屏",
        dismissText = "取消",
        danger = true,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/**
 * 虚拟屏页底部统一控制区：半透明毛玻璃面板，应用信息 + 5 个控制键（重启 / 关闭 / 暂停·继续 / 移交主屏 / 接管·交回）。
 * 只作用于顶部当前选中的那一个虚拟屏槽位；所有虚拟屏共用这一套控制键，不再每块屏各挂一条。
 */
@Composable
private fun VirtualBoardControlBar(
    session: VirtualDisplayInfo,
    runState: AgentRunControl.State,
    health: VirtualDisplayHealth?,
    presenting: Boolean,
    restarting: Boolean,
    closing: Boolean,
    /** 正在切换横竖屏（resize 进行中）。 */
    rotating: Boolean = false,
    onRotate: () -> Unit = {},
    /** 外部 MCP 会话的客户端标识；非外部 MCP 会话为 null。 */
    mcpClient: String?,
    fromOtherConversation: Boolean,
    onJumpToConversation: () -> Unit,
    onRestart: () -> Unit,
    onClose: () -> Unit,
    onTogglePause: () -> Unit,
    onPresent: () -> Unit,
    onTakeover: () -> Unit,
    onResume: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visual = rememberAppVisual(session.packageName, session.userId)
    // 只认「这块屏」处于接管中：多屏时其它屏的接管状态不影响这一条的「接管 / 交回」。
    val takeover = runState.takeover && (runState.takeoverId == null || runState.takeoverId == session.id)
    val phase = runState.phase
    val manualPaused = runState.manualPaused
    // 暂停键：运行中可暂停；手动暂停中可继续；接管暂停（已暂停）或本轮已结束时不响应。
    val pauseEnabled = phase == RunPhase.RUNNING || manualPaused
    val pauseLabel = when {
        manualPaused -> "继续"
        takeover -> "已暂停"
        else -> "暂停"
    }
    val healthWarning = virtualHealthWarning(health)
    // 掉线（应用崩溃/退出，或后台服务断开）时状态行直接标红「已掉线」，不再沿用 Agent 阶段文案。
    val offline = health != null && (!health.hostAlive || health.appOffline)
    val statusLabel = when {
        offline -> "已掉线"
        takeover -> "用户接管中"
        else -> stagePhaseLabel(runState)
    }
    val statusColor = if (offline) VaporColors.Error else phaseColor(phase)
    val shape = VaporCorners.Bottom
    val busy = restarting || closing || presenting || rotating
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(VirtualOverlaySurface, shape)
            .border(1.dp, VaporColors.GlassBorder, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        // 应用信息：图标 + 应用名 + 运行状态。
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppIcon(
                packageName = session.packageName,
                size = 20.dp,
                userId = session.userId,
            )
            VaporText(
                text = visual.label,
                style = VaporType.BodySmall.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // 横竖屏切换：点一下把这块虚拟屏宽高互换（不重启应用，页面状态保留）。
            OrientationTogglePill(
                landscape = session.isLandscape,
                rotating = rotating,
                enabled = !busy,
                onClick = onRotate,
            )
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(statusColor),
            )
            VaporText(
                text = statusLabel,
                style = VaporType.Caption.copy(fontSize = 11.5.sp),
                color = statusColor,
                maxLines = 1,
            )
        }
        if (mcpClient != null) {
            // 外部 MCP 会话：专门一行说明来源（没有对话可跳转，所以不显示「跳转到该会话」）。
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(VaporCorners.Small)
                        .background(VaporColors.Primary.copy(alpha = 0.16f))
                        .border(1.dp, VaporColors.Primary.copy(alpha = 0.42f), VaporCorners.Small)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    VaporText(
                        text = "外部 MCP 会话",
                        style = VaporType.Caption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
                        color = VaporColors.Primary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                VaporText(
                    text = if (mcpClient == "外部客户端") "由电脑端 MCP 客户端发起" else "来自 $mcpClient",
                    style = VaporType.Caption.copy(fontSize = 11.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (fromOtherConversation) {
            Spacer(Modifier.height(8.dp))
            ConversationJumpButton(onClick = onJumpToConversation)
        }
        if (healthWarning != null) {
            Spacer(Modifier.height(6.dp))
            VaporText(
                text = healthWarning,
                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                color = VaporColors.Warning,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(10.dp))
        // 统一控制键：5 个按钮一排放在最下面，全部作用于当前选中的虚拟屏。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StageActionButton(
                label = if (restarting) "重启中…" else "重启",
                primary = false,
                enabled = !busy,
                onClick = onRestart,
                compact = true,
                modifier = Modifier.weight(1f),
            )
            StageActionButton(
                label = if (closing) "关闭中…" else "关闭",
                primary = false,
                danger = true,
                enabled = !busy,
                onClick = onClose,
                compact = true,
                modifier = Modifier.weight(1f),
            )
            StageActionButton(
                label = pauseLabel,
                primary = false,
                enabled = pauseEnabled,
                active = manualPaused,
                onClick = onTogglePause,
                compact = true,
                modifier = Modifier.weight(1f),
            )
            StageActionButton(
                label = if (presenting) "移交中…" else "移交主屏",
                primary = false,
                enabled = !busy,
                onClick = onPresent,
                compact = true,
                modifier = Modifier.weight(1f),
            )
            StageActionButton(
                label = if (takeover) "交回" else "接管",
                primary = true,
                enabled = true,
                onClick = if (takeover) onResume else onTakeover,
                compact = true,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 底部控制栏的横竖屏切换小按钮：显示目标方向（转横屏 / 转竖屏），切换中显示进度。 */
@Composable
private fun OrientationTogglePill(
    landscape: Boolean,
    rotating: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = RoundedCornerShape(50)
    val label = when {
        rotating -> VaporI18n.localize("切换中…")
        landscape -> VaporI18n.localize("转竖屏")
        else -> VaporI18n.localize("转横屏")
    }
    val contentDescription = VaporI18n.localize(if (landscape) "切换为竖屏" else "切换为横屏")
    val tint = if (enabled || rotating) VaporColors.Primary else VaporColors.TextTertiary
    Row(
        modifier = Modifier
            .clip(shape)
            .background(VaporColors.GlassSurfaceSoft, shape)
            .border(1.dp, VaporColors.GlassBorder, shape)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, enabled = enabled, onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (rotating) {
            CircularProgressIndicator(
                modifier = Modifier.size(10.dp),
                strokeWidth = 1.4.dp,
                color = VaporColors.Primary,
            )
        } else {
            VaporIcon(
                imageVector = Icons.Outlined.ScreenRotation,
                contentDescription = contentDescription,
                modifier = Modifier.size(12.dp),
                tint = tint,
            )
        }
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
            color = tint,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 已移交主屏的应用卡片：虚拟屏已释放，但主屏任务还在，可随时收回虚拟屏。 */
@Composable
private fun PresentedSlotCard(
    item: PresentedDisplay,
    recalling: Boolean,
    onClickRecall: () -> Unit,
    modifier: Modifier = Modifier,
    fromOtherConversation: Boolean = false,
    fromMcp: Boolean = false,
    onJumpToConversation: () -> Unit = {},
    onClickClose: () -> Unit = {},
) {
    val shape = VaporCorners.Soft
    val visual = rememberAppVisual(item.packageName, item.userId)
    BoxWithConstraints(
        modifier = modifier
            .clip(shape)
            .background(VaporColors.GlassSurfaceSoft, shape)
            .border(1.dp, VaporColors.GlassBorder, shape),
    ) {
        // 卡片现在和虚拟屏槽位同格同尺寸（四块时每格只有 ~80dp 宽）：以 150×214dp 为基准等比缩放，
        // 图标、文字、按钮跟着格子一起缩，窄槽位里也不会溢出或截断。
        val scale = minOf(maxWidth / 150.dp, maxHeight / 214.dp).coerceIn(0.42f, 1.15f)
        if (fromMcp) {
            ExternalMcpBadge(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding((6.dp * scale).coerceAtLeast(3.dp)),
                fontSize = (9f * scale).coerceAtLeast(7f),
            )
        }
        // 右上角关闭：仅移除「已移交主屏」卡片记录，主屏应用继续运行。
        val closeInteraction = rememberVaporInteractionSource()
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding((6.dp * scale).coerceAtLeast(3.dp))
                .size((28.dp * scale).coerceAtLeast(20.dp))
                .clip(CircleShape)
                .background(VirtualOverlayStrong, CircleShape)
                .border(1.dp, VaporColors.GlassBorder, CircleShape)
                .vaporPressOverlay(closeInteraction)
                .vaporClickable(closeInteraction, onClick = onClickClose),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Close,
                contentDescription = VaporI18n.localize("关闭卡片"),
                modifier = Modifier.size((15.dp * scale).coerceAtLeast(11.dp)),
                tint = VaporColors.OnSurface,
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center)
                .padding(
                    horizontal = (12.dp * scale).coerceAtLeast(5.dp),
                    vertical = (14.dp * scale).coerceAtLeast(8.dp),
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size((58.dp * scale).coerceAtLeast(32.dp))
                    .clip(shape)
                    .background(VirtualOverlayChip, shape)
                    .border(1.dp, VirtualOverlayBorder, shape),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(
                    packageName = item.packageName,
                    size = (46.dp * scale).coerceAtLeast(25.dp),
                    userId = item.userId,
                )
            }
            Spacer(Modifier.height((10.dp * scale).coerceAtLeast(5.dp)))
            VaporText(
                text = visual.label,
                style = VaporType.BodySmall.copy(
                    fontSize = (13.5f * scale).coerceAtLeast(10.5f).sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height((3.dp * scale).coerceAtLeast(1.dp)))
            VaporText(
                text = "已移交主屏",
                style = VaporType.Caption.copy(fontSize = (11f * scale).coerceAtLeast(9.5f).sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.height((12.dp * scale).coerceAtLeast(6.dp)))
            if (fromOtherConversation) {
                ConversationJumpButton(
                    onClick = onJumpToConversation,
                    modifier = Modifier.fillMaxWidth(),
                    scale = scale,
                )
                Spacer(Modifier.height((8.dp * scale).coerceAtLeast(4.dp)))
            }
            PresentedRecallButton(
                recalling = recalling,
                onClick = onClickRecall,
                modifier = Modifier.fillMaxWidth(),
                scale = scale,
            )
        }
    }
}

/** 已移交主屏卡片里的「收回虚拟屏」按钮：柔和的强调色玻璃底，替代大块实心按钮，文字不截断。 */
@Composable
private fun PresentedRecallButton(
    recalling: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    val enabled = !recalling
    Box(
        modifier = modifier
            .height((36.dp * scale).coerceAtLeast(26.dp))
            .clip(shape)
            .background(VaporColors.Primary.copy(alpha = if (enabled) 0.16f else 0.08f), shape)
            .border(1.dp, VaporColors.Primary.copy(alpha = if (enabled) 0.38f else 0.16f), shape)
            .then(
                if (enabled) {
                    Modifier.vaporPressOverlay(interaction).vaporClickable(interaction, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = if (scale < 1f) 2.dp else 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = if (recalling) "收回中…" else "收回虚拟屏",
            style = VaporType.Caption.copy(
                fontSize = (12.5f * scale).coerceAtLeast(9.5f).sp,
                lineHeight = (16f * scale).coerceAtLeast(12f).sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = VaporColors.Primary.copy(alpha = if (enabled) 1f else 0.6f),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 「跳转到该会话」按钮：虚拟屏任务不属于当前会话时显示。 */
@Composable
private fun ConversationJumpButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    Box(
        modifier = modifier
            .height((32.dp * scale).coerceAtLeast(24.dp))
            .clip(shape)
            .background(VaporColors.Primary, shape)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = if (scale < 1f) 2.dp else 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = "跳转到该会话",
            style = VaporType.Caption.copy(
                fontSize = (11.5f * scale).coerceAtLeast(9.5f).sp,
                lineHeight = (15f * scale).coerceAtLeast(12f).sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = VaporColors.OnPrimary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 虚拟屏预览 / 接管界面在页面背景（壁纸或纯色底）之上再叠的压暗透明度：让画面更突出，整体比普通页面更黑一点。 */
internal const val VirtualStageBackdropDim = 0.58f

/**
 * 虚拟屏预览 / 接管界面的整屏背景：跟随外观设置（壁纸 / 纯色底，含壁纸模糊设置），上面再压暗一层。
 * 独立窗口（VirtualTakeoverActivity）自己铺这一层；软件内的二级界面底下本来就铺着页面背景，直接叠同款压暗即可。
 */
@Composable
internal fun VirtualStageBackdrop(appearance: AppearanceSettings, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize()) {
        VaporPageBackdrop(appearance = appearance, modifier = Modifier.matchParentSize())
        // 与其它页面一致：壁纸之上再叠页面底色（随外观设置的「底色透明度」变化）。
        Box(Modifier.matchParentSize().background(VaporColors.Surface))
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = VirtualStageBackdropDim)))
    }
}

/**
 * 展开 / 收起进度驱动的布局与渐隐（只读进度于测量 / 绘制阶段，避免逐帧重组整块界面）：
 * p=0 时收成 0 宽并从右缘滑出、同时渐隐，p=1 时回到完整尺寸与不透明。
 * 用于虚拟屏两侧 / 底部的操作控件：展开时随进度流畅让开、收起时流畅收回，不和画布抢空间也不硬切。
 */
private fun Modifier.progressRevealWidth(progress: (() -> Float)?): Modifier {
    val read: () -> Float = progress ?: return this
    return this
        .clipToBounds()
        .layout { measurable, constraints ->
            val p = read().coerceIn(0f, 1f)
            val placeable = measurable.measure(constraints)
            val w = (placeable.width * p).roundToInt().coerceIn(0, placeable.width)
            layout(w, placeable.height) {
                // 右缘锚定、左侧随进度裁开：控件从右侧渐进露出，收起时反向滑出。
                placeable.place(w - placeable.width, 0)
            }
        }
        .graphicsLayer { alpha = read().coerceIn(0f, 1f) }
}

/** 同 [progressRevealWidth]，作用在高度上：底部控件随进度从下缘向上展开 / 收起并渐隐。 */
private fun Modifier.progressRevealHeight(progress: (() -> Float)?): Modifier {
    val read: () -> Float = progress ?: return this
    return this
        .clipToBounds()
        .layout { measurable, constraints ->
            val p = read().coerceIn(0f, 1f)
            val placeable = measurable.measure(constraints)
            val h = (placeable.height * p).roundToInt().coerceIn(0, placeable.height)
            layout(placeable.width, h) {
                placeable.place(0, h - placeable.height)
            }
        }
        .graphicsLayer { alpha = read().coerceIn(0f, 1f) }
}

/** 按进度缩放内边距：p=0 时四边内边距为 0（虚拟屏贴满槽位矩形、无缝衔接），p=1 时为完整内边距。 */
private fun Modifier.progressPadding(
    progress: (() -> Float)?,
    start: Dp,
    top: Dp,
    end: Dp,
    bottom: Dp,
): Modifier {
    val read: () -> Float = progress ?: return this.padding(start = start, top = top, end = end, bottom = bottom)
    return this.layout { measurable, constraints ->
        val p = read().coerceIn(0f, 1f)
        val l = (start.toPx() * p).roundToInt()
        val t = (top.toPx() * p).roundToInt()
        val r = (end.toPx() * p).roundToInt()
        val b = (bottom.toPx() * p).roundToInt()
        val placeable = measurable.measure(
            Constraints(
                maxWidth = (constraints.maxWidth - l - r).coerceAtLeast(0),
                maxHeight = (constraints.maxHeight - t - b).coerceAtLeast(0),
            ),
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(l, t)
        }
    }
}

/**
 * 把宿主抓到的输入框快照压成会话标识（包名 + viewId + 范围）：键盘开着又点中另一个输入框时据此重启输入会话。
 * 没抓到输入框时返回 null，输入法仍可直接拉起，只是不切换会话。
 */
internal fun capturedFieldKey(cap: InputFieldSnapshot?): String? {
    if (cap == null) return null
    return "${cap.packageName}|${cap.viewId}|${cap.boundsLeft},${cap.boundsTop},${cap.boundsRight},${cap.boundsBottom}"
}

/**
 * 虚拟屏接管界面（槽位放大后的二级界面，以及悬浮胶囊直接调出的 VirtualTakeoverActivity 共用）：
 * - 背景：宿主铺整屏页面背景（跟随外观设置的壁纸或纯色底）并压暗一层，
 *   把虚拟屏页下面的槽位小窗整片盖住，接管画面浮在上面；
 * - 只保留五个操作：输入 / 追加 / 暂停·继续（右侧中间竖条）、退出接管（虚拟屏外右侧顶部）、交回（底部居中）；点「追加」会自动暂停 Agent；
 * - 接管中点击虚拟屏里的输入框（对话框）会直接聚焦根容器的 Compose 文本输入节点、拉起系统输入法：
 *   输入法的候选上屏 / 退格 / 回车经 InputConnection 直接作用于这个输入框（不再展开底部输入栏）；
 *   右侧「输入」按钮同样直接开关系统输入法；
 * - 单击虚拟屏外的空白区域直接退出接管；
 * - 接管中画布直接接收触控，交回 Agent 后自动变为只读预览；
 * - 任何尺寸变化（槽位展开 / 收起、键盘弹出 / 收起、警告出现、转屏）虚拟屏都平滑缩放，不会硬跳。
 */
@Composable
internal fun VirtualScreenStage(
    session: VirtualDisplayInfo,
    runState: AgentRunControl.State,
    presenting: Boolean,
    onBack: () -> Unit,
    onTakeover: () -> Unit,
    restarting: Boolean = false,
    health: VirtualDisplayHealth? = null,
    onRestart: () -> Unit = {},
    live: Boolean = true,
    /** 点「返回会话」时调用：直接结束接管并回到对话页；为空时不显示该按钮。 */
    onReturnToConversation: (() -> Unit)? = null,
    /** 槽位放大展开 / 收起的进度（0~1）：驱动周围控件随进度渐显 / 渐隐并让虚拟屏与槽位矩形无缝衔接；为空表示已完全展开。 */
    expandProgress: (() -> Float)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val manager = remember { VirtualDisplayManager.get(context) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val takeover = runState.takeover && (runState.takeoverId == null || runState.takeoverId == session.id)
    val ime = rememberVirtualImeInput(session.id, manager)
    var supplementOpen by remember { mutableStateOf(false) }
    // 横竖屏切换中：resize 很快，但期间禁用按钮避免连点。
    var rotating by remember { mutableStateOf(false) }
    val blankInteraction = remember { MutableInteractionSource() }
    val keyboardVisible = WindowInsets.isImeVisible
    // 键盘被系统收起（返回键 / 输入法自己收起）时同步输入态；点输入框 / 按「输入」按钮时由 ime.show 重新拉起。
    LaunchedEffect(keyboardVisible) {
        if (!keyboardVisible) ime.onImeHiddenByWindow()
    }
    // 交回 Agent / 退出接管（takeover 变 false）时收起系统输入法。
    LaunchedEffect(takeover) {
        if (!takeover) ime.hide()
    }

    // 接管中在虚拟屏里点中输入框：直接聚焦根容器的文本输入节点拉起系统输入法，候选上屏 / 退格 / 回车马上作用于该输入框；
    // 点到输入框以外的区域则收起输入法（和手机应用里点空白处收起键盘一致）。
    LaunchedEffect(session.id, takeover, ime) {
        if (!takeover) return@LaunchedEffect
        manager.userInputCaptures.collect { capturedId ->
            if (capturedId != session.id) return@collect
            if (supplementOpen) {
                supplementOpen = false
                focusManager.clearFocus()
            }
            ime.show(capturedFieldKey(manager.capturedInput(session.id)))
        }
    }
    LaunchedEffect(session.id, takeover, ime) {
        if (!takeover) return@LaunchedEffect
        manager.userNonInputTaps.collect { tappedId ->
            if (tappedId == session.id) ime.hide()
        }
    }

    fun closeSupplement() {
        if (!supplementOpen) return
        supplementOpen = false
        focusManager.clearFocus()
        keyboard?.hide()
    }
    fun closeText() {
        ime.hide()
    }
    fun exitTakeover() {
        // 展开 / 收起动画途中吞掉空白区与退出键的点击：避免刚展开就被误触打断、或收起时重复触发。
        val expandP = expandProgress?.invoke()
        if (expandP != null && expandP.coerceIn(0f, 1f) < 0.999f) return
        closeText()
        closeSupplement()
        onBack()
    }
    fun rotateDisplay() {
        if (rotating) return
        rotating = true
        scope.launch {
            runCatching { manager.setOrientation(session.id) }
                .onFailure { t ->
                    Toast.makeText(
                        context,
                        VaporI18n.localize("切换横竖屏失败：${t.message ?: "未知错误"}"),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            rotating = false
        }
    }
    // 输入补充指令 / 系统输入法打开时，系统返回先收起对应输入态，而不是直接退出接管。
    BackHandler(enabled = supplementOpen || ime.active) {
        if (ime.active) closeText() else closeSupplement()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .clickable(interactionSource = blankInteraction, indication = null) { exitTakeover() }
            .virtualImeInput(ime),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .progressPadding(expandProgress, start = 12.dp, top = 10.dp, end = 10.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BoxWithConstraints(
                    modifier = Modifier.weight(1f).fillMaxHeight().clipToBounds(),
                ) {
                    val targetAspect = (session.width.toFloat() / session.height.coerceAtLeast(1).toFloat())
                        .coerceIn(0.25f, 4f)
                    // 转屏 / 宽高变化时用动画过渡宽高比：虚拟屏平滑缩放，不硬跳。
                    val aspect by animateFloatAsState(
                        targetValue = targetAspect,
                        animationSpec = tween(durationMillis = 280, easing = VaporMotion.Expand),
                        label = "virtualStageAspect",
                    )
                    // 展开 / 收起进度：周围控件随进度渐显并让出空间；进度 0 时虚拟屏铺满整个矩形，与槽位无缝衔接。
                    val reveal = (expandProgress?.invoke() ?: 1f).coerceIn(0f, 1f)
                    // 右侧固定留出 54dp 按钮列 + 8dp 间距：横屏画面很宽时不会把退出/返回/旋转按钮挤出屏幕；随进度打开。
                    val w = minOf(maxWidth - 62.dp * reveal, maxHeight * aspect).coerceAtLeast(1.dp)
                    val h = w / aspect
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(w)
                            .height(h),
                    ) {
                        FitCanvas(
                            session = session,
                            modifier = Modifier.fillMaxSize(),
                            shape = VaporCorners.Soft,
                            interactive = takeover,
                            live = live,
                        )
                    }
                    // 退出接管 / 返回会话：放到虚拟屏外面右侧顶部（与右侧操作条同一列，不遮住画面）。
                    // 随展开进度渐显并从右缘滑入：收起时同步淡出，不挤在缩小的画面里。
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(x = w + 8.dp * reveal, y = ((maxHeight - h) / 2).coerceAtLeast(0.dp))
                            .graphicsLayer { alpha = reveal },
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TakeoverExitButton(onClick = { exitTakeover() })
                        if (onReturnToConversation != null) {
                            TakeoverReturnButton(
                                onClick = {
                                    closeText()
                                    closeSupplement()
                                    onReturnToConversation()
                                },
                            )
                        }
                        TakeoverRotateButton(
                            landscape = session.isLandscape,
                            enabled = !restarting && !rotating,
                            rotating = rotating,
                            onClick = { rotateDisplay() },
                        )
                    }
                }
                // 右侧中间竖条：「输入」「追加」「暂停 / 继续」。展开进度打开其宽度并从右侧渐显。
                TakeoverSideRail(
                    textOpen = ime.active,
                    supplementOpen = supplementOpen,
                    onToggleText = {
                        if (ime.active) {
                            closeText()
                        } else {
                            closeSupplement()
                            ime.show()
                        }
                    },
                    onToggleSupplement = {
                        if (supplementOpen) {
                            closeSupplement()
                        } else {
                            closeText()
                            supplementOpen = true
                            // 点「追加」先暂停 Agent：输入补充指令期间不自动操作虚拟屏，提交后由 supplement() 恢复。
                            AgentRunControl.pause()
                        }
                    },
                    pauseLabel = when {
                        runState.manualPaused -> "继续"
                        takeover -> "已暂停"
                        else -> "暂停"
                    },
                    pauseActive = runState.manualPaused,
                    pauseEnabled = runState.phase == RunPhase.RUNNING || runState.manualPaused,
                    onTogglePause = { AgentRunControl.togglePause() },
                    modifier = Modifier.progressRevealWidth(expandProgress).padding(start = 8.dp),
                )
            }

            // 下方：输入 / 追加面板 + 交回按钮。展开进度打开其高度并从底部向上渐显，虚拟屏随之平滑缩放。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .progressRevealHeight(expandProgress)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AnimatedVisibility(
                    visible = supplementOpen,
                    enter = expandVertically(tween(160)) + fadeIn(tween(140)),
                    exit = shrinkVertically(tween(140)) + fadeOut(tween(100)),
                ) {
                    SlotSupplementBar(
                        onSubmit = { text ->
                            AgentRunControl.supplement(text)
                            closeSupplement()
                        },
                    )
                }
                // 警告出现 / 消失同样展开收起高度（并渐显渐隐）：虚拟屏尺寸跟着平滑缩放，不突然跳一下。
                val warning = virtualHealthWarning(health)
                var lastWarning by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(warning) { if (warning != null) lastWarning = warning }
                AnimatedVisibility(
                    visible = warning != null,
                    enter = expandVertically(tween(180)) + fadeIn(tween(140)),
                    exit = shrinkVertically(tween(150)) + fadeOut(tween(100)),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(6.dp))
                        VaporText(
                            text = warning ?: lastWarning.orEmpty(),
                            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = VaporColors.Warning,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .background(VirtualOverlaySurface, VaporCorners.Soft)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                        if (takeover) {
                            // 接管中遇到异常：在警告下方给出明确的「重启」入口。
                            Spacer(Modifier.height(6.dp))
                            StageActionButton(
                                label = if (restarting) "重启中…" else "重启",
                                primary = false,
                                enabled = !restarting,
                                onClick = onRestart,
                                compact = true,
                            )
                        }
                    }
                }
                if (takeover) {
                    Spacer(Modifier.height(10.dp))
                    TakeoverHandBackButton(
                        enabled = true,
                        onClick = {
                            closeText()
                            closeSupplement()
                            AgentRunControl.resume()
                        },
                    )
                } else {
                    // 只读预览：底部并排「重启」与主操作「接管」。
                    Spacer(Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StageActionButton(
                            label = if (restarting) "重启中…" else "重启",
                            primary = false,
                            enabled = !restarting,
                            onClick = onRestart,
                            modifier = Modifier.width(96.dp),
                        )
                        TakeoverHandBackButton(
                            enabled = true,
                            label = "接管",
                            onClick = {
                                closeText()
                                closeSupplement()
                                onTakeover()
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Top-right Exit control: same column, height and 12dp corner style as the Input / Append buttons. */
@Composable
internal fun TakeoverExitButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TakeoverCornerButton(
        icon = Icons.AutoMirrored.Outlined.ExitToApp,
        label = "退出接管",
        contentDescription = VaporI18n.localize("退出接管"),
        onClick = onClick,
        modifier = modifier,
    )
}

/** 虚拟屏外右侧顶部的「返回会话」按钮：一点退出接管并滑回对话页。 */
@Composable
internal fun TakeoverReturnButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TakeoverCornerButton(
        icon = VaporGhostIcons.Chat,
        label = "返回会话",
        contentDescription = VaporI18n.localize("返回会话"),
        onClick = onClick,
        modifier = modifier,
    )
}

/** 虚拟屏外右侧顶部的「转横屏 / 转竖屏」按钮：原地切换虚拟屏方向，不重启应用。 */
@Composable
internal fun TakeoverRotateButton(
    landscape: Boolean,
    enabled: Boolean,
    rotating: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = when {
        rotating -> VaporI18n.localize("切换中…")
        landscape -> VaporI18n.localize("转竖屏")
        else -> VaporI18n.localize("转横屏")
    }
    TakeoverCornerButton(
        icon = Icons.Outlined.ScreenRotation,
        label = label,
        contentDescription = VaporI18n.localize(if (landscape) "切换为竖屏" else "切换为横屏"),
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
    )
}

@Composable
private fun TakeoverCornerButton(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = rememberVaporInteractionSource()
    Column(
        modifier = modifier
            .width(54.dp)
            .height(54.dp)
            .clip(VaporCorners.Soft)
            .background(VirtualOverlaySurface, VaporCorners.Soft)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Soft)
            .then(
                if (enabled) {
                    Modifier.vaporPressOverlay(interaction).vaporClickable(interaction, onClick = onClick)
                } else {
                    Modifier
                },
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(18.dp),
            tint = if (enabled) VaporColors.OnSurface else VaporColors.TextTertiary,
        )
        Spacer(Modifier.height(2.dp))
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
            color = if (enabled) VaporColors.OnSurface else VaporColors.TextTertiary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 虚拟屏页顶栏的「返回会话」按钮：停在虚拟屏页时显示，一点滑回当前对话页。 */
@Composable
internal fun ReturnToConversationChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    Row(
        modifier = modifier
            .height(32.dp)
            .clip(shape)
            .background(VaporColors.Primary.copy(alpha = 0.16f), shape)
            .border(1.dp, VaporColors.Primary.copy(alpha = 0.38f), shape)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        VaporIcon(
            imageVector = VaporGhostIcons.Chat,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = VaporColors.Primary,
        )
        VaporText(
            text = "返回会话",
            style = VaporType.Caption.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            color = VaporColors.Primary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 右侧中间的长条操作栏：只保留「输入」「追加」「暂停 / 继续」三个按钮。 */
@Composable
internal fun TakeoverSideRail(
    textOpen: Boolean,
    supplementOpen: Boolean,
    onToggleText: () -> Unit,
    onToggleSupplement: () -> Unit,
    pauseLabel: String = "暂停",
    pauseActive: Boolean = false,
    pauseEnabled: Boolean = false,
    onTogglePause: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(54.dp)
            .clip(VaporCorners.Soft)
            .background(VirtualOverlaySurface, VaporCorners.Soft)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Soft)
            .padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        TakeoverRailButton(
            icon = Icons.Outlined.Keyboard,
            label = "输入",
            active = textOpen,
            onClick = onToggleText,
        )
        TakeoverRailButton(
            icon = Icons.Outlined.AddComment,
            label = "追加",
            active = supplementOpen,
            onClick = onToggleSupplement,
        )
        TakeoverRailButton(
            icon = if (pauseActive) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
            label = pauseLabel,
            active = pauseActive,
            enabled = pauseEnabled,
            onClick = onTogglePause,
        )
    }
}

@Composable
private fun TakeoverRailButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Column(
        modifier = Modifier
            .width(48.dp)
            .height(54.dp)
            .clip(VaporCorners.Soft)
            .background(if (active && enabled) VaporColors.Primary.copy(alpha = 0.22f) else Color.Transparent)
            .then(
                if (enabled) {
                    Modifier.vaporPressOverlay(interaction).vaporClickable(interaction, onClick = onClick)
                } else {
                    Modifier
                },
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = label,
            modifier = Modifier.size(19.dp),
            tint = when {
                !enabled -> VaporColors.TextTertiary
                active -> VaporColors.Primary
                else -> VaporColors.OnSurface
            },
        )
        Spacer(Modifier.height(3.dp))
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
            color = when {
                !enabled -> VaporColors.TextTertiary
                active -> VaporColors.Primary
                else -> VaporColors.OnSurfaceVariant
            },
            maxLines = 1,
        )
    }
}

/** 底部居中的主操作按钮：接管模式显示「交回」，只读预览模式显示「接管」。 */
@Composable
internal fun TakeoverHandBackButton(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "交回",
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .widthIn(min = 156.dp)
            .height(44.dp)
            .clip(VaporCorners.Soft)
            .background(
                if (enabled) VaporColors.Primary else VaporColors.SurfaceContainerHighest,
                VaporCorners.Soft,
            )
            .border(1.dp, if (enabled) Color.Transparent else VaporColors.GlassBorder, VaporCorners.Soft)
            .then(
                if (enabled) {
                    Modifier.vaporPressOverlay(interaction).vaporClickable(interaction, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        VaporText(
            text = label,
            style = VaporType.BodySmall.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold),
            color = if (enabled) VaporColors.OnPrimary else VaporColors.TextTertiary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun TakeoverStatusPill(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(VaporCorners.Soft)
            .background(VirtualOverlaySurface, VaporCorners.Soft)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Soft)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontSize = 12.sp),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** 把健康检测结果压成一句可见提示；一切正常时返回 null。 */
internal fun virtualHealthWarning(health: VirtualDisplayHealth?): String? {
    if (health == null) return null
    return when {
        health.movedToMain -> "应用已切到主屏前台 · 点「收回」拿回虚拟屏"
        !health.hostAlive -> "后台服务已退出 · 点「重启」恢复（也会自动重启）"
        health.appOffline -> "应用已掉线（崩溃或进程退出）· 点「重启」恢复（也会自动重启）"
        health.frameMissing -> "未收到画面 · 点「重启」恢复（也会自动重启）"
        health.accessibilityBlind -> "界面树看不到窗口 · 点「重启」修复（也会自动重启）"
        else -> null
    }
}

/** 图标化操作按钮（底部控制栏用）：只显示图标，含义由 contentDescription 提供；加载中改为转圈反馈。 */
@Composable
internal fun StageIconActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    danger: Boolean = false,
    active: Boolean = false,
    enabled: Boolean = true,
    loading: Boolean = false,
    height: Dp = 40.dp,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    val container = when {
        !enabled -> VaporColors.OverlayControlSurfaceDisabled
        danger -> VaporColors.Error.copy(alpha = 0.14f)
        active -> VaporColors.Primary.copy(alpha = 0.18f)
        primary -> VaporColors.Primary
        else -> VaporColors.OverlayControlSurface
    }
    val outline = when {
        !enabled -> VaporColors.OverlayControlOutlineDisabled
        danger -> VaporColors.Error.copy(alpha = 0.38f)
        active -> VaporColors.Primary.copy(alpha = 0.55f)
        primary -> Color.Transparent
        else -> VaporColors.OverlayControlOutline
    }
    val content = when {
        !enabled -> VaporColors.TextTertiary
        danger -> VaporColors.Error
        active -> VaporColors.Primary
        primary -> VaporColors.OnPrimary
        else -> VaporColors.OnSurface
    }
    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(container, shape)
            .border(1.dp, outline, shape)
            .then(
                if (enabled) {
                    Modifier.vaporPressOverlay(interaction).vaporClickable(interaction, onClick = onClick)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                color = VaporColors.OnSurfaceVariant,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp),
            )
        } else {
            VaporIcon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(20.dp),
                tint = content,
            )
        }
    }
}

@Composable
internal fun StageActionButton(
    label: String,
    primary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    active: Boolean = false,
    compact: Boolean = false,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    val container = when {
        !enabled -> VaporColors.OverlayControlSurfaceDisabled
        danger -> VaporColors.Error.copy(alpha = 0.14f)
        active -> VaporColors.Primary.copy(alpha = 0.18f)
        primary -> VaporColors.Primary
        else -> VaporColors.OverlayControlSurface
    }
    val outline = when {
        !enabled -> VaporColors.OverlayControlOutlineDisabled
        danger -> VaporColors.Error.copy(alpha = 0.38f)
        active -> VaporColors.Primary.copy(alpha = 0.55f)
        primary -> Color.Transparent
        else -> VaporColors.OverlayControlOutline
    }
    val content = when {
        !enabled -> VaporColors.TextTertiary
        danger -> VaporColors.Error
        active -> VaporColors.Primary
        primary -> VaporColors.OnPrimary
        else -> VaporColors.OnSurface
    }
    Row(
        modifier = modifier
            .height(if (compact) 34.dp else 40.dp)
            .clip(shape)
            .background(container, shape)
            .border(1.dp, outline, shape)
            .then(
                if (enabled) {
                    Modifier.vaporPressOverlay(interaction).vaporClickable(interaction, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = if (compact) 2.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        VaporText(
            text = label,
            style = VaporType.BodySmall.copy(
                fontSize = if (compact) 12.sp else 13.5.sp,
                fontWeight = if (primary) FontWeight.Bold else FontWeight.Medium,
            ),
            color = content,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SlotIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = VaporColors.OnSurface,
    container: Color = VaporColors.SurfaceContainerHigh,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = modifier
            .size(42.dp)
            .clip(VaporCorners.Soft)
            .background(container)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(20.dp),
            tint = tint,
        )
    }
}

@Composable
internal fun SlotSupplementBar(onSubmit: (String) -> Unit) {
    SlotPromptBar(
        placeholder = "追加指令并交回 Agent…",
        sendDescription = "发送补充指令",
        onSubmit = onSubmit,
    )
}

@Composable
internal fun SlotPromptBar(
    placeholder: String,
    sendDescription: String,
    onSubmit: (String) -> Unit,
    onDelete: (() -> Unit)? = null,
    onClear: (() -> Unit)? = null,
    deleteEnabled: Boolean = true,
) {
    var text by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(140)
        runCatching { focusRequester.requestFocus() }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .height(44.dp)
            .clip(VaporCorners.Soft)
            .background(VirtualOverlayStrong)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Soft)
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            textStyle = TextStyle(color = VaporColors.OnSurface, fontSize = 13.sp),
            cursorBrush = SolidColor(VaporColors.Primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = {
                if (text.isNotBlank()) {
                    onSubmit(text.trim())
                    text = ""
                }
            }),
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) {
                        VaporText(
                            text = placeholder,
                            style = VaporType.BodySmall.copy(fontSize = 13.sp),
                            color = VaporColors.Placeholder,
                            maxLines = 1,
                        )
                    }
                    inner()
                }
            },
        )
        if (onDelete != null) {
            SlotPromptActionChip(label = "退格", enabled = deleteEnabled, onClick = onDelete)
        }
        if (onClear != null) {
            SlotPromptActionChip(label = "清空", enabled = deleteEnabled, onClick = onClear)
        }
        Box(
            modifier = Modifier
                .padding(start = 4.dp)
                .size(32.dp)
                .clip(VaporCorners.Soft)
                .background(if (text.isBlank()) VaporColors.SurfaceContainerHighest else VaporColors.Primary)
                .clickable(enabled = text.isNotBlank()) {
                    onSubmit(text.trim())
                    text = ""
                },
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Send,
                contentDescription = sendDescription,
                modifier = Modifier.size(16.dp),
                tint = if (text.isBlank()) VaporColors.OnSurfaceVariant else VaporColors.OnPrimary,
            )
        }
    }
}

/** 输入栏里的文字小按钮（退格 / 清空）：操作的是虚拟屏里已捕获的输入框；还没捕获到输入框时置灰不可点。 */
@Composable
private fun SlotPromptActionChip(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .padding(start = 4.dp)
            .width(38.dp)
            .height(30.dp)
            .clip(VaporCorners.Soft)
            .background(if (enabled) VaporColors.SurfaceContainerHighest else VaporColors.SurfaceContainerHighest.copy(alpha = 0.45f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 11.sp),
            color = if (enabled) VaporColors.OnSurface else VaporColors.TextTertiary,
            maxLines = 1,
        )
    }
}