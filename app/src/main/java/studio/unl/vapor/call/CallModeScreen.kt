// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.call

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType
import kotlin.math.abs
import kotlin.math.sin

/**
 * 悬浮胶囊式操控界面：不换页、不盖住当前画面，底部浮一条 Vapor 小条：
 * - 平时收起：[CollapsedBar] —— 小小声波 + 一行字幕；只占这一小块，其他区域全部触摸穿透；点它 → 展开；
 * - 展开：[CallFloatingPanel] —— 完整语音胶囊（状态/计时 + 标注 / 静音 / 打断 / 退出）+ 实时转写条；
 *   点其他任意位置 → 缩回收起态。
 * 人在 Vapor 里时由进程内 Dock（[CallModeDockHost]）绘制；切到别的 App 时由同款系统级悬浮窗
 * （[CallCapsuleOverlayContent]）接管，窗口在收起时 WRAP_CONTENT、展开时铺满全屏接“点外面收起”。
 */
@Composable
fun CallModeDockHost(viewModel: ChatViewModel) {
    if (!CallMode.active) return
    if (CallMode.capsuleExpanded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { CallMode.collapse() } },
            contentAlignment = Alignment.BottomCenter,
        ) {
            CallFloatingPanel(viewModel = viewModel, overlay = false)
        }
    } else {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            CollapsedBar(viewModel = viewModel, overlay = false)
        }
    }
}

/** 系统悬浮窗（TYPE_ACCESSIBILITY_OVERLAY）里的同款小条 / 展开胶囊。 */
@Composable
fun CallCapsuleOverlayContent() {
    if (CallMode.capsuleExpanded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { CallMode.collapse() } },
            contentAlignment = Alignment.BottomCenter,
        ) {
            CallFloatingPanel(viewModel = CallCapsuleHolder.viewModel, overlay = true)
        }
    } else {
        CollapsedBar(viewModel = CallCapsuleHolder.viewModel, overlay = true)
    }
}

private data class FloatingState(
    val active: Boolean,
    val recording: Boolean,
    val speaking: Boolean,
    val busy: Boolean,
    val status: String,
    val statusColor: Color,
    /** 实时字幕：用户正在说的这句（最优先）→ 正在播报的句子 → 实时思考 / 前台工具 → 最后一句回复。 */
    val liveLine: String,
    val isUserCaption: Boolean,
    val timer: String,
)

@Composable
private fun rememberFloatingState(viewModel: ChatViewModel?): FloatingState {
    val voice = viewModel?.voice
    val caption = CallMode.caption
    val muted = CallMode.muted
    val assistantLine = CallMode.assistantLine
    val thought = CallMode.thought
    val toolLine = CallMode.toolLine
    val recording = voice?.recording == true
    val transcribing = voice?.transcribing == true || voice?.correcting == true
    val speaking = voice?.speaking == true || voice?.liveSpeaking == true
    // 独立实时 Agent 在思考 / 下发前台屏幕工具；与聊天会话的运行状态无关。
    val busy = CallMode.agentRunning
    val status = when {
        muted -> "已静音"
        recording -> "正在聆听…"
        transcribing -> "识别中…"
        speaking -> "正在播报…"
        busy -> if (toolLine.isNotBlank()) "下发前台工具…" else "思考中…"
        else -> "准备聆听…"
    }
    val statusColor = when {
        muted -> VaporColors.TextTertiary
        recording -> VaporColors.Primary
        transcribing || speaking || busy -> VaporColors.Success
        else -> VaporColors.Primary
    }
    val liveLine: String
    val isUserCaption: Boolean
    when {
        caption.isNotBlank() -> {
            liveLine = caption
            isUserCaption = true
        }
        speaking -> {
            liveLine = voice?.speakingSentence?.takeIf { it.isNotBlank() }
                ?: voice?.speakingPreview?.takeIf { it.isNotBlank() }
                ?: assistantLine.takeIf { it.isNotBlank() }
                ?: "正在播报…"
            isUserCaption = false
        }
        busy -> {
            // 实时思考：正在下发前台工具就显示工具行，否则显示模型思考流尾巴。
            liveLine = toolLine.ifBlank {
                if (thought.isNotBlank()) "思考：${thought.takeLast(140)}" else "思考中…"
            }
            isUserCaption = false
        }
        assistantLine.isNotBlank() -> {
            liveLine = assistantLine
            isUserCaption = false
        }
        else -> {
            liveLine = ""
            isUserCaption = false
        }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    val elapsedSec = ((now - CallMode.startedAt) / 1000L).coerceAtLeast(0L)
    val timer = "%02d:%02d".format(elapsedSec / 60, elapsedSec % 60)
    return FloatingState(
        active = recording || transcribing || speaking || busy,
        recording = recording,
        speaking = speaking,
        busy = busy,
        status = status,
        statusColor = statusColor,
        liveLine = liveLine,
        isUserCaption = isUserCaption,
        timer = timer,
    )
}

/** 收起态：小小声波 + 一行字幕；只占这一小块，点它展开成胶囊。 */
@Composable
private fun CollapsedBar(viewModel: ChatViewModel?, overlay: Boolean) {
    val state = rememberFloatingState(viewModel)
    val muted = CallMode.muted
    val line = state.liveLine.ifBlank { CallMode.hint }.ifBlank { CallMode.assistantLine }.ifBlank { state.status }
    Row(
        modifier = Modifier
            .then(if (overlay) Modifier else Modifier.navigationBarsPadding())
            .padding(bottom = if (overlay) 0.dp else 10.dp)
            .background(VaporColors.GlassSurfaceStrong, VaporCorners.Pill)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Pill)
            .pointerInput(Unit) { detectTapGestures { CallMode.expand() } }
            .padding(start = 12.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MiniVoiceWave(
            active = state.active && !muted,
            tint = if (muted) VaporColors.TextTertiary else VaporColors.Primary,
        )
        VaporText(
            text = line,
            style = VaporType.Caption,
            color = if (state.isUserCaption) VaporColors.OnSurface else VaporColors.OnSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.widthIn(max = 156.dp),
            localize = false,
        )
    }
}

/** 小小的动态声波：4 根小竖条按相位起伏；无语音活动时静止成小点阵。 */
@Composable
private fun MiniVoiceWave(active: Boolean, tint: Color) {
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        while (true) {
            phase.floatValue = phase.floatValue + 0.22f
            delay(45)
        }
    }
    Canvas(modifier = Modifier.size(width = 30.dp, height = 18.dp)) {
        val bars = 4
        val barW = size.width / (bars * 2f - 1f)
        val p = phase.floatValue
        for (i in 0 until bars) {
            val amp = if (active) (0.32f + 0.68f * abs(sin(p + i * 1.15f))) else 0.28f
            val h = size.height * amp
            val x = i * barW * 2f
            drawRoundRect(
                color = tint,
                topLeft = Offset(x, (size.height - h) / 2f),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

/** 展开态：实时转写条 + 完整语音胶囊；点击其他任意位置由外层 scrim 收回去。 */
@Composable
private fun CallFloatingPanel(viewModel: ChatViewModel?, overlay: Boolean) {
    val state = rememberFloatingState(viewModel)
    val muted = CallMode.muted
    val labelsOn = CallMode.labelsOn
    val clickableLabels = CallMode.clickableLabels
    val hintLine = CallMode.hint.ifBlank {
        if (labelsOn) {
            if (clickableLabels) "标注 · 可点（点标注牌直接点控件）" else "标注 · 只看（触摸穿透）"
        } else ""
    }
    val showCard = state.liveLine.isNotBlank() || hintLine.isNotBlank()
    // 展开态卡片常显（里面放「导出日志」入口，没字幕时也能导出时间线日志）。

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (overlay) Modifier else Modifier.navigationBarsPadding())
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 实时转写 / 提示条（悬浮转写栏，贴在胶囊上方）
        AnimatedVisibility(
            visible = true,
            enter = fadeIn() + slideInVertically { it / 3 },
            exit = fadeOut() + slideOutVertically { it / 3 },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VaporColors.GlassSurfaceStrong, VaporCorners.Large)
                    .border(1.dp, VaporColors.GlassBorder, VaporCorners.Large)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                if (state.liveLine.isNotBlank()) {
                    VaporText(
                        text = state.liveLine,
                        style = VaporType.BodySmall,
                        color = if (state.isUserCaption) VaporColors.OnSurface else VaporColors.OnSurfaceVariant,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                        localize = false,
                    )
                }
                if (hintLine.isNotBlank()) {
                    if (state.liveLine.isNotBlank()) Spacer(Modifier.height(4.dp))
                    VaporText(
                        text = hintLine,
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                        localize = false,
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VaporText(
                        text = "直接说「点 3 号」「点设置」；其余话交给实时模型",
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                        localize = false,
                    )
                    ExportLogButton()
                }
            }
        }

        // 底部语音胶囊：状态点 + 状态/计时 + 标注 / 静音 / 主按钮（打断·结束录音）/ 退出
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .background(VaporColors.GlassSurfaceStrong, VaporCorners.Pill)
                .border(1.dp, VaporColors.GlassBorder, VaporCorners.Pill)
                .padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(state.statusColor, CircleShape),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = state.status,
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                )
                VaporText(
                    text = state.timer,
                    style = VaporType.Caption.copy(fontFeatureSettings = "tnum"),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                    localize = false,
                )
            }
            CapsuleToolButton(
                icon = VaporIcons.Tree,
                contentDescription = if (labelsOn) "关闭无障碍标注" else "打开无障碍标注",
                active = labelsOn,
                onClick = { CallMode.toggleLabels() },
            )
            CapsuleToolButton(
                icon = if (muted) Icons.Rounded.MicOff else VaporIcons.Mic,
                contentDescription = if (muted) "取消静音" else "静音",
                active = muted,
                activeTint = VaporColors.Error,
                onClick = { CallMode.toggleMute() },
            )
            val interrupting = state.speaking || state.busy
            CapsuleMainButton(
                icon = when {
                    interrupting -> Icons.Rounded.Stop
                    state.recording -> Icons.Rounded.GraphicEq
                    else -> VaporIcons.Mic
                },
                contentDescription = when {
                    interrupting -> "打断"
                    state.recording -> "结束这句话"
                    else -> "正在聆听"
                },
                background = when {
                    interrupting -> VaporColors.OnSurface
                    state.recording -> VaporColors.Primary
                    else -> VaporColors.Primary.copy(alpha = 0.35f)
                },
                tint = VaporColors.OnPrimary,
                size = 48.dp,
                onClick = { CallMode.primaryAction() },
            )
            CapsuleMainButton(
                icon = Icons.Rounded.CallEnd,
                contentDescription = "退出语音操控",
                background = VaporColors.Error,
                tint = Color.White,
                size = 48.dp,
                onClick = { CallMode.end() },
            )
        }
    }
}

/** 展开面板里的小胶囊按钮：导出本次实时语音操控的时间线日志（下载/Vapor/…log + 系统分享）。 */
@Composable
private fun ExportLogButton() {
    Row(
        modifier = Modifier
            .padding(start = 8.dp)
            .background(VaporColors.Primary.copy(alpha = 0.14f), VaporCorners.Pill)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Pill)
            .pointerInput(Unit) { detectTapGestures { CallMode.exportLog() } }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        VaporIcon(
            imageVector = VaporGhostIcons.Download,
            contentDescription = "导出日志",
            modifier = Modifier.size(13.dp),
            tint = VaporColors.Primary,
        )
        VaporText(
            text = "导出日志",
            style = VaporType.Caption,
            color = VaporColors.Primary,
            maxLines = 1,
            localize = false,
        )
    }
}

@Composable
private fun CapsuleToolButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
    activeTint: Color = VaporColors.Primary,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(if (active) activeTint.copy(alpha = 0.16f) else Color.Transparent)
            .pointerInput(Unit) { detectTapGestures { onClick() } },
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(22.dp),
            tint = if (active) activeTint else VaporColors.IconAccent,
        )
    }
}

@Composable
private fun CapsuleMainButton(
    icon: ImageVector,
    contentDescription: String,
    background: Color,
    tint: Color,
    size: Dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(background)
            .pointerInput(Unit) { detectTapGestures { onClick() } },
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(22.dp),
            tint = tint,
        )
    }
}

/** 系统胶囊悬浮窗的 Compose 内容拿不到 ChatViewModel 参数，这里在 start() 时放一份引用。 */
internal object CallCapsuleHolder {
    var viewModel: ChatViewModel? = null
}