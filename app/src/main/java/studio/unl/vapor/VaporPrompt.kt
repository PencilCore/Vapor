// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

/** 全应用统一提示的语气：决定图标、强调色与默认分类标签。 */
enum class VaporPromptTone {
    Info,
    Success,
    Warning,
    Error,
    Automation,
}

/**
 * 统一提示模型：确认框、错误提示、自动化确认等都走同一个队列与同一个弹框。
 * 文案由调用方给出，按钮回调在弹框关闭后于主线程执行。
 */
data class VaporPrompt(
    val id: Long,
    val title: String,
    val message: String,
    val tone: VaporPromptTone = VaporPromptTone.Info,
    /** 顶部小分类标签；不传时按 [tone] 自动取「提示 / 已完成 / 注意 / 出错了 / 自动化」。 */
    val eyebrow: String? = null,
    /** 可选的强调信息条，例如「本次 14 步 · 提示阈值 12 步」。 */
    val badge: String? = null,
    val confirmText: String = "知道了",
    /** 为 null 表示只有一个确认按钮；非空时显示为次要按钮（取消 / 暂不提炼）。 */
    val dismissText: String? = null,
    val danger: Boolean = false,
    val onConfirm: (() -> Unit)? = null,
    val onDismiss: (() -> Unit)? = null,
)

private fun VaporPromptTone.accent(): Color = when (this) {
    VaporPromptTone.Info -> VaporColors.Primary
    VaporPromptTone.Success -> VaporColors.Success
    VaporPromptTone.Warning -> VaporColors.Warning
    VaporPromptTone.Error -> VaporColors.Error
    VaporPromptTone.Automation -> VaporColors.Primary
}

private fun VaporPromptTone.icon(): ImageVector = when (this) {
    VaporPromptTone.Info -> Icons.Outlined.Info
    VaporPromptTone.Success -> Icons.Outlined.CheckCircle
    VaporPromptTone.Warning -> Icons.Outlined.Warning
    VaporPromptTone.Error -> Icons.Outlined.ErrorOutline
    VaporPromptTone.Automation -> Icons.Outlined.AutoAwesome
}

private fun VaporPromptTone.defaultEyebrow(): String = when (this) {
    VaporPromptTone.Info -> "提示"
    VaporPromptTone.Success -> "已完成"
    VaporPromptTone.Warning -> "注意"
    VaporPromptTone.Error -> "出错了"
    VaporPromptTone.Automation -> "自动化 · 经验卡"
}

/**
 * 全应用唯一的提示弹框宿主：挂在根页面 / 聊天框里，读取 ChatViewModel 的提示队列。
 * 不再另开 Dialog 窗口，而是直接铺满宿主容器（主界面是整页、系统小帮手是底部聊天框），
 * 所以只盖住聊天框本身，不会占用 / 顶掉后面的页面背景。
 */
@Composable
fun VaporPromptHost(viewModel: ChatViewModel) {
    val prompt = viewModel.activePrompt ?: return
    VaporPromptDialog(
        prompt = prompt,
        onConfirm = { viewModel.confirmPrompt() },
        onDismiss = { viewModel.dismissPrompt() },
    )
}

/**
 * 统一提示框本体：直接叠在宿主容器（聊天框）上的一层弹窗。
 * - 卡片用不透明实底（SheetSurface），不再是半透明毛玻璃；
 * - 背景压一层黑幕，底下的聊天内容仍然透得出来；
 * - 宽度与聊天框 / 输入框一致（左右各留 20dp），不再居中缩成一张小卡片。
 */
@Composable
fun VaporPromptDialog(
    prompt: VaporPrompt,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val accent = prompt.tone.accent()
    val shape = VaporCorners.Soft
    // 进场：遮罩淡入 + 卡片轻轻放大上浮（emphDecelerate）；退场：加速淡出并缩回，播完再真正关闭提示。
    // 进度只在绘制阶段读取（graphicsLayer），动画期间不触发重组；按 prompt.id 重置，队列里下一条提示会重新进场。
    val progress = remember(prompt.id) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val latestConfirm by rememberUpdatedState(onConfirm)
    val latestDismiss by rememberUpdatedState(onDismiss)
    var closing by remember(prompt.id) { mutableStateOf(false) }
    LaunchedEffect(prompt.id) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = VaporMotion.DurationSymbol, easing = VaporMotion.EmphDecelerate),
        )
    }
    val closeThen: (() -> Unit) -> Unit = { action ->
        if (!closing) {
            closing = true
            scope.launch {
                progress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = VaporMotion.DurationControl, easing = VaporMotion.EmphAccelerate),
                )
                action()
            }
        }
    }
    // 不另开窗口：返回键只关闭当前提示，不退出页面。
    BackHandler(enabled = !closing) { closeThen { latestDismiss() } }
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        // 背景压暗一层黑幕：只是把底下的聊天内容「黑一下」，内容仍透得出来，不替换背景。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { closeThen { latestDismiss() } },
                ),
        )
        // 弹窗与聊天框同宽：和输入框同一套左右 20dp 边距，铺满宽度；底色为不透明实底。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = VaporSize.ChatBarPadding)
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    alpha = p
                    val s = 0.97f + 0.03f * p
                    scaleX = s
                    scaleY = s
                    translationY = (1f - p) * 8.dp.toPx()
                }
                .clip(shape)
                .background(VaporColors.SheetSurface)
                .border(1.dp, VaporColors.GlassBorder, shape)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                androidx.compose.foundation.Image(
                    imageVector = prompt.tone.icon(),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(accent),
                )
                VaporText(
                    text = prompt.title,
                    modifier = Modifier.weight(1f),
                    style = VaporType.BodySmall.copy(fontSize = 15.5.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurface,
                    maxLines = 2,
                )
            }
            if (prompt.message.isNotBlank()) {
                VaporText(
                    text = prompt.message,
                    style = VaporType.BodySmall.copy(fontSize = 13.5.sp, lineHeight = 20.sp),
                    color = VaporColors.OnSurfaceVariant,
                )
            }
            if (!prompt.badge.isNullOrBlank()) {
                VaporText(
                    text = prompt.badge,
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = accent,
                )
            }
            Row(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .align(Alignment.End),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (prompt.dismissText != null) {
                    VaporTextButton(
                        text = prompt.dismissText,
                        onClick = { closeThen { latestDismiss() } },
                    )
                }
                // 危险操作 / 普通确认都用文字按钮，确认项保留语气色（Primary / Error），视觉上更轻。
                PromptActionText(
                    text = prompt.confirmText,
                    onClick = { closeThen { latestConfirm() } },
                    color = if (prompt.danger) VaporColors.Error else accent,
                )
            }
        }
    }
}

@Composable
private fun PromptActionText(text: String, onClick: () -> Unit, color: Color) {
    val interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        modifier = Modifier
            .height(40.dp)
            .clip(VaporCorners.Soft)
            .then(
                Modifier.vaporPressOverlay(interactionSource, color = VaporColors.StateOverlayPress),
            )
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
            color = color,
            maxLines = 1,
        )
    }
}