// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import studio.unl.vapor.i18n.VaporI18n
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets as ComposeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.outlined.Backspace
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.android.display.VirtualDisplayInfo
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import kotlinx.coroutines.launch
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.overlay.AgentRunControl
import studio.unl.vapor.overlay.RunPhase

/**
 * 软件内全屏接管层（presentToUser 的展示层；虚拟屏页底部「移交主屏」已改为真实移交到主屏，不走这里）：
 * - 背景不再是实色盖板：宿主把底层虚拟屏页做真实模糊，本层只铺半透明压暗，进入时淡入 + 轻微缩放；
 * - 只保留四个操作：退出接管（虚拟屏外右侧顶部）、输入 / 追加（右侧中间竖条）、交回（底部居中）；
 * - 接管中点中虚拟屏里的输入框会直接聚焦根容器的 Compose 文本输入节点、拉起系统输入法：
 *   输入法的候选上屏 / 退格 / 回车经 InputConnection 直接作用于这个输入框（不再展开底部输入栏）；
 *   点到输入框以外的区域则收起输入法；右侧「输入」按钮同样直接开关系统输入法；
 * - 单击画面外的空白区域直接退出接管；
 * - 画布直接接收触控并把文字 / 按键注入这块虚拟屏。
 */
@Composable
internal fun MainUseScreen(
    session: VirtualDisplayInfo,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    live: Boolean = true,
    /** 点「返回会话」时调用：直接结束接管并回到对话页；为空时不显示该按钮。 */
    onReturnToConversation: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val manager = remember { VirtualDisplayManager.get(context) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val runState by AgentRunControl.state.collectAsState()
    // 只认「这块屏」的接管：多屏 / 别的会话接管中时，本页仍按未接管处理（只读 + 可点「接管」）。
    val takeover = runState.takeover && (runState.takeoverId == null || runState.takeoverId == session.id)
    val ime = rememberVirtualImeInput(session.id, manager)
    var supplementOpen by remember(session.id) { mutableStateOf(false) }
    // 横竖屏切换中：resize 很快，但期间禁用按钮避免连点。
    var rotating by remember(session.id) { mutableStateOf(false) }
    val keyboardVisible = ComposeWindowInsets.isImeVisible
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
    val blankInteraction = remember { MutableInteractionSource() }
    val enter = remember { Animatable(0f) }
    LaunchedEffect(session.id) {
        enter.animateTo(1f, tween(VaporMotion.DurationEnter, easing = VaporMotion.Standard))
    }

    fun closeText() {
        ime.hide()
    }
    fun closeSupplement() {
        if (!supplementOpen) return
        supplementOpen = false
        focusManager.clearFocus()
        keyboard?.hide()
    }
    fun exitMainUse() {
        closeText()
        closeSupplement()
        onExit()
    }
    fun forwardKey(keyCode: Int) {
        scope.launch { runCatching { manager.key(session.id, keyCode, byUser = true) } }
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

    // 接管期间隐藏系统栏（状态栏 / 手势条），沉浸式全屏；退出接管立即恢复。
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        val controller = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window?.insetsController else null
        controller?.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsets.Type.systemBars())
        onDispose { controller?.show(WindowInsets.Type.systemBars()) }
    }

    BackHandler {
        when {
            ime.active -> closeText()
            supplementOpen -> closeSupplement()
            else -> forwardKey(KeyEvent.KEYCODE_BACK)
        }
    }

    val density = LocalDensity.current
    // 额头挖孔：画面整体让到挖孔下方（FitCanvas 等比缩放，不遮住应用自己的标题栏）。
    val cutoutTopDp = with(density) { ComposeWindowInsets.displayCutout.getTop(density).toDp() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .background(VaporColors.VirtualStageScrim)
            .graphicsLayer { alpha = enter.value.coerceIn(0f, 1f) }
            .clickable(interactionSource = blankInteraction, indication = null) { exitMainUse() }
            .virtualImeInput(ime),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = enter.value.coerceIn(0f, 1f)
                    val s = 0.955f + 0.045f * p
                    scaleX = s
                    scaleY = s
                    translationY = (1f - p) * 18.dp.toPx()
                }
                .padding(top = cutoutTopDp + 8.dp, bottom = 10.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BoxWithConstraints(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                ) {
                    val targetAspect = (session.width.toFloat() / session.height.coerceAtLeast(1).toFloat())
                        .coerceIn(0.25f, 4f)
                    // 转屏 / 宽高变化时用动画过渡宽高比：虚拟屏平滑缩放，不硬跳。
                    val aspect by animateFloatAsState(
                        targetValue = targetAspect,
                        animationSpec = tween(durationMillis = 280, easing = VaporMotion.Expand),
                        label = "mainUseAspect",
                    )
                    // 右侧固定留出 54dp 按钮列 + 8dp 间距：横屏画面很宽时不会把退出/返回/旋转按钮挤出屏幕。
                    val w = minOf(maxWidth - 62.dp, maxHeight * aspect).coerceAtLeast(1.dp)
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
                            bordered = true,
                            live = live,
                        )
                    }
                    // 退出接管 / 返回会话：放到虚拟屏外面右侧顶部（与右侧操作条同一列，不遮住画面）。
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(x = w + 8.dp, y = ((maxHeight - h) / 2).coerceAtLeast(0.dp)),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TakeoverExitButton(onClick = { exitMainUse() })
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
                            enabled = !rotating,
                            rotating = rotating,
                            onClick = { rotateDisplay() },
                        )
                    }
                }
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
                    modifier = Modifier.padding(start = 8.dp),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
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
                if (takeover) {
                    Spacer(Modifier.height(8.dp))
                    TakeoverHandBackButton(
                        enabled = true,
                        onClick = {
                            closeText()
                            closeSupplement()
                            AgentRunControl.resume()
                        },
                    )
                } else {
                    // 交回 Agent 后是只读预览：补上「接管」入口，想再次接管时不用退出重进。
                    Spacer(Modifier.height(8.dp))
                    TakeoverStatusPill(text = "已交回 Agent · 只读预览")
                    Spacer(Modifier.height(8.dp))
                    TakeoverHandBackButton(
                        enabled = true,
                        label = "接管",
                        onClick = {
                            closeText()
                            closeSupplement()
                            AgentRunControl.beginTakeover(session.id, session.ownerConversationId)
                        },
                    )
                }
            }
        }
    }
}

/** 右侧操作条里的纯图标按钮：40dp 命中区，按下有 Vapor 按压反馈，激活时用主色轻底 + 主色图标。 */
@Composable
internal fun DisplayRailButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = VaporColors.OnSurface,
    active: Boolean = false,
    enabled: Boolean = true,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(VaporCorners.Soft)
            .background(if (active && enabled) VaporColors.Primary.copy(alpha = 0.18f) else Color.Transparent)
            .then(
                if (enabled) {
                    Modifier.vaporPressOverlay(interaction).vaporClickable(interaction, onClick = onClick)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(19.dp),
            tint = when {
                !enabled -> VaporColors.TextTertiary
                active -> VaporColors.Primary
                else -> tint
            },
        )
    }
}

@Composable
internal fun DisplayRailDivider() {
    Box(
        modifier = Modifier
            .width(18.dp)
            .height(1.dp)
            .background(VaporColors.BorderStrong),
    )
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}