// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import studio.unl.vapor.ui.components.InlineNoticeTone
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporInlineNotice
import studio.unl.vapor.ui.components.VaporLoadingIndicator
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporLogo
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.components.VaporLogoState
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporPressScale
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.resources.ResourceRow
import studio.unl.vapor.resources.ResourceStatus

/**
 * 「离线语音模型」底部弹层：三个模型各自独立显示下载状态、进度、体积与操作，
 * 用户自行决定下载哪个；从输入框 / 朗读入口进来时会高亮缺失的模型并给出说明。
 */
@Composable
fun VoiceModelSheet(
    voice: VoiceController,
    highlightModelId: String?,
    onDismiss: () -> Unit,
) {
    val statuses by voice.models.status.collectAsState()
    val usedBytes = VoiceModels.ALL.sumOf { spec ->
        if (statuses[spec.id] == ResourceStatus.Ready) dirSize(voice.models.dirOf(spec)) else 0L
    }
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 14.dp),
        ) {
            VaporSheetHeader(
                title = "离线语音模型",
                subtitle = if (usedBytes > 0) "已占用 ${formatBytes(usedBytes)}" else null,
            )

            val highlight = highlightModelId?.let { VoiceModels.byId(it) }
            if (highlight != null && statuses[highlight.id] != ResourceStatus.Ready) {
                val status = statuses[highlight.id] ?: ResourceStatus.NotDownloaded
                val text = when (status) {
                    is ResourceStatus.Downloading -> "「${highlight.title}」正在下载（${(status.progress * 100).toInt()}%），完成后就能用。"
                    ResourceStatus.Installing -> "「${highlight.title}」正在校验安装，稍等一下。"
                    is ResourceStatus.Failed -> "「${highlight.title}」上次下载失败：${status.message}。请点「重试」。"
                    else -> "「${highlight.title}」还没下载（${highlight.sizeLabel}）。点下面的「下载」，完成后就能用。"
                }
                VaporInlineNotice(
                    text = text,
                    modifier = Modifier
                        .padding(horizontal = 14.dp)
                        .padding(bottom = 8.dp),
                    tone = if (status is ResourceStatus.Failed) InlineNoticeTone.Error else InlineNoticeTone.Warning,
                    dismissLabel = null,
                    onDismiss = null,
                )
            }

            Column(
                modifier = Modifier.padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                VoiceModels.ALL.forEach { spec ->
                    VoiceModelRow(
                        spec = spec,
                        status = statuses[spec.id] ?: voice.models.statusOf(spec),
                        highlighted = highlightModelId == spec.id && statuses[spec.id] != ResourceStatus.Ready,
                        onDownload = { voice.downloadModel(spec) },
                        onDelete = { voice.deleteModel(spec) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun VoiceModelRow(
    spec: VoiceModelSpec,
    status: ResourceStatus,
    highlighted: Boolean,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    ResourceRow(
        spec = spec.toResourceSpec(),
        status = status,
        onDownload = onDownload,
        onDelete = onDelete,
        highlighted = highlighted,
    )
}

/** 输入框上方的语音反馈条：与通用内联提示共用组件，按严重级别着色（故障红 / 前置条件橙 / 中性提醒灰）。 */
@Composable
fun VoiceFeedbackBanner(
    feedback: VoiceFeedback,
    onAction: (modelId: String) -> Unit,
    onDismiss: () -> Unit,
    horizontalPadding: Dp = VaporSize.ChatPadding,
) {
    val action = feedback.actionLabel
    val modelId = feedback.actionModelId
    val tone = when (feedback.severity) {
        VoiceFeedbackSeverity.Info -> InlineNoticeTone.Info
        VoiceFeedbackSeverity.Warning -> InlineNoticeTone.Warning
        VoiceFeedbackSeverity.Error -> InlineNoticeTone.Error
    }
    VaporInlineNotice(
        text = feedback.message,
        modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 4.dp),
        tone = tone,
        actionLabel = action?.takeIf { modelId != null },
        onAction = if (action != null && modelId != null) {
            {
                onDismiss()
                onAction(modelId)
            }
        } else {
            null
        },
        onDismiss = onDismiss,
    )
}

/** 输入框里的录音 / 识别状态卡片：录音时显示实时声波、计时与「取消 / 完成」，识别中显示加载条。 */
@Composable
fun VoiceCaptureStrip(
    voice: VoiceController,
    onStop: () -> Unit,
    onCancel: () -> Unit,
) {
    val active = voice.recording || voice.transcribing || voice.correcting
    if (!active) return
    val recording = voice.recording
    val accent = if (recording) VaporColors.Error else VaporColors.Primary
    val container by androidx.compose.animation.animateColorAsState(
        targetValue = if (recording) VaporColors.Error.copy(alpha = 0.10f) else VaporColors.StateOverlayHover,
        animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "voiceStripContainer",
    )
    val borderColor by androidx.compose.animation.animateColorAsState(
        targetValue = if (recording) VaporColors.Error.copy(alpha = 0.36f) else VaporColors.BorderStrong,
        animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "voiceStripBorder",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .background(container)
            .border(1.dp, borderColor)
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (recording) {
            VoiceWaveform(
                level = voice.level,
                modifier = Modifier.size(width = 26.dp, height = 22.dp),
            )
            val seconds = voice.elapsedMs / 1000
            val clock = "%d:%02d".format(seconds / 60, seconds % 60)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    VaporText(
                        text = "正在聆听",
                        style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                    VaporText(
                        text = clock,
                        style = VaporType.BodySmall.copy(
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = accent,
                        maxLines = 1,
                    )
                }
                VaporText(
                    text = buildString {
                        if (voice.streaming) append("边说边出字 · ")
                        append(
                            when {
                                voice.holdToTalk -> "按住说话 · 松手发送"
                                voice.autoStopOnSilence -> "说完自动结束"
                                else -> "说完再点一下麦克风"
                            },
                        )
                    },
                    style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 14.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StripTextAction(
                text = "取消",
                color = VaporColors.OnSurfaceVariant,
                onClick = onCancel,
            )
            StripTextAction(
                text = "完成",
                color = VaporColors.OnPrimary,
                background = VaporColors.Primary,
                onClick = onStop,
            )
        } else {
            VaporLoadingIndicator(
                modifier = Modifier.padding(horizontal = 2.dp),
                size = 20.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                VaporText(
                    text = when {
                        voice.transcribing && voice.streaming -> "正在收尾…"
                        voice.transcribing -> "正在识别…"
                        else -> "正在校正识别结果…"
                    },
                    style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                )
                VaporText(
                    text = "马上出字，请稍候",
                    style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 14.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.size(6.dp))
        }
    }
}

/** Compact text action inside the recording card: pill shape, press overlay, primary fill for Done. */
@Composable
private fun StripTextAction(
    text: String,
    color: Color,
    onClick: () -> Unit,
    background: Color = Color.Transparent,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(VaporCorners.Pill)
            .background(background)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold),
            color = color,
            maxLines = 1,
        )
    }
}

/** 随实时音量起伏的五根方柱声波；没声音时也保留轻微的呼吸起伏。 */
@Composable
private fun VoiceWaveform(
    level: Float,
    modifier: Modifier = Modifier,
) {
    // 相位与音量都只在绘制阶段读取，每帧只刷新图层的 scaleY：不重组、不逐帧改布局，录音时几乎零额外开销。
    val transition = rememberInfiniteTransition(label = "voiceWave")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "voiceWavePhase",
    )
    val weights = remember { floatArrayOf(0.55f, 0.85f, 1f, 0.78f, 0.5f) }
    Row(
        modifier = modifier.semantics { contentDescription = VaporI18n.localize("正在录音") },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        weights.forEachIndexed { index, weight ->
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(VoiceBarMaxHeight)
                    .graphicsLayer {
                        val wave = 0.55f + 0.45f * kotlin.math.sin(phase.value + index * 1.05f)
                        val energy = 0.22f + 0.78f * level.coerceIn(0f, 1f) * weight
                        scaleY = (energy * wave).coerceIn(0.14f, 1f)
                    }
                    .clip(VaporCorners.Pill)
                    .background(VaporColors.Error),
            )
        }
    }
}

/** 声波柱的最大高度：固定尺寸 + 图层 scaleY 模拟 0..1 的高度起伏。 */
private val VoiceBarMaxHeight = 22.dp

/** 按住说话时手指上滑超过这个距离，松手即取消本次语音输入。 */
private val VoiceSwipeCancelDistance = 64.dp

/**
 * 录音中的流光渐变背景：用主题色混合白色的流动光泽（不再用多彩色带），
 * 亮度 / 高光随实时音量 [level] 变化；[cancelArmed] 时换成错误红混合白色的警示流。
 */
private fun DrawScope.drawVoiceIridescentBar(phase: Float, level: Float, cancelArmed: Boolean) {
    val w = size.width.coerceAtLeast(1f)
    val h = size.height.coerceAtLeast(1f)
    val base = if (cancelArmed) VaporColors.Error else VaporColors.Primary
    val strength = if (cancelArmed) 0.78f else (0.72f + 0.23f * level).coerceIn(0f, 0.95f)
    val colors = listOf(
        base.copy(alpha = 0.30f * strength),
        base.copy(alpha = 0.72f * strength),
        Color.White.copy(alpha = 0.95f * strength),
        base.copy(alpha = 0.66f * strength),
        base.copy(alpha = 0.30f * strength),
    )
    val brush = Brush.horizontalGradient(
        colors = colors,
        startX = 0f,
        endX = w,
    )
    // 两段同款渐变并排、整体随相位平移，循环衔接无缝。
    val shift = -phase * w
    clipRect(left = 0f, top = 0f, right = w, bottom = h) {
        translate(left = shift) {
            drawRect(brush = brush, topLeft = Offset(0f, 0f), size = Size(w, h))
            drawRect(brush = brush, topLeft = Offset(w, 0f), size = Size(w, h))
        }
    }
    // 随音量变亮的中部白色高光，声音越大光晕越宽越亮。
    val glowAlpha = if (cancelArmed) 0.08f else (0.10f + 0.45f * level).coerceIn(0f, 0.58f)
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(Color.White.copy(alpha = glowAlpha), Color.Transparent),
            center = Offset(w * 0.5f, h * 0.5f),
            radius = h * (1.15f + level * 1.7f),
        ),
        size = size,
    )
    if (cancelArmed) drawRect(color = VaporColors.VoiceCancelScrim, size = size)
}

/**
 * 输入框底部的语音长条：整条都是语音热区，用点击 / 长按两种手势区分，不再是一个小方按钮。
 * - 点击：开始「点按聆听」，说完自动结束或再点一下结束；文字只回填输入框，不自动发送。
 * - 长按：过长按阈值后开始「按住说话」，松手立即结束并自动定稿发送；按住期间手指上滑进入取消态，
 *   此时松手直接取消本次录音（不回填、不发送）。
 * 录音中整条变成流光溢彩的渐变（颜色流动速度与亮度随音量变化），按钮里只保留一枚 mic 图标；
 * 聆听 / 取消 / 识别等文字提示交给输入框外独立的悬浮层 [VoiceListeningOverlay]，输入框高度始终不变。
 */
@Composable
fun ComposerVoiceBar(
    recording: Boolean,
    transcribing: Boolean,
    correcting: Boolean,
    holdToTalk: Boolean,
    elapsedMs: Long,
    level: Float,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongPressStart: () -> Unit,
    onLongPressEnd: () -> Unit,
    modifier: Modifier = Modifier,
    cancelArmed: Boolean = false,
    onCancelArmedChange: (Boolean) -> Unit = {},
    onLongPressCancel: () -> Unit = onLongPressEnd,
    compact: Boolean = false,
) {
    val currentClick by rememberUpdatedState(onClick)
    val currentStart by rememberUpdatedState(onLongPressStart)
    val currentEnd by rememberUpdatedState(onLongPressEnd)
    val currentCancel by rememberUpdatedState(onLongPressCancel)
    val currentArmedChange by rememberUpdatedState(onCancelArmedChange)
    val currentEnabled by rememberUpdatedState(enabled)
    val pressed = remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val container by androidx.compose.animation.animateColorAsState(
        targetValue = when {
            transcribing || correcting -> VaporColors.Primary.copy(alpha = 0.10f)
            pressed.value -> VaporColors.StateOverlayPress
            else -> VaporColors.StateOverlayHover
        },
        animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "voiceBarContainer",
    )
    val borderColor by androidx.compose.animation.animateColorAsState(
        targetValue = when {
            transcribing || correcting -> VaporColors.Primary.copy(alpha = 0.30f)
            else -> VaporColors.BorderSubtle
        },
        animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "voiceBarBorder",
    )
    // 音量平滑：避免实时电平抖动导致渐变闪烁。
    val smoothLevel by animateFloatAsState(
        targetValue = if (recording) level.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 110, easing = LinearEasing),
        label = "voiceBarLevel",
    )
    // 流光相位：录音中持续推进，音量越大流速越快（没声音时也缓慢流动）。
    val flowPhase = remember { mutableFloatStateOf(0f) }
    val liveLevel by rememberUpdatedState(smoothLevel)
    LaunchedEffect(recording) {
        if (!recording) {
            flowPhase.floatValue = 0f
            return@LaunchedEffect
        }
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceAtMost(0.05f)
                    flowPhase.floatValue = (flowPhase.floatValue + dt * (0.28f + liveLevel * 1.15f)) % 1f
                }
                lastNanos = now
            }
        }
    }
    // 空闲态不再显示「点击开始聆听 · 长按按住说话」的操作提示文案，只保留 mic 图标。
    val label = when {
        transcribing && !correcting -> "正在识别…"
        correcting -> "正在校正识别结果…"
        else -> ""
    }
    val description = when {
        cancelArmed -> "上滑取消：松开手指取消本次语音输入"
        recording && holdToTalk -> "正在聆听，松开发送，上滑取消"
        recording -> "正在聆听，再次点击结束"
        transcribing -> "正在识别"
        correcting -> "正在校正识别结果"
        else -> "语音输入"
    }
    Box(
        modifier = modifier
            .then(if (compact) Modifier.size(36.dp) else Modifier.heightIn(min = 38.dp))
            .clip(VaporCorners.Soft)
            .then(
                if (recording) {
                    Modifier.drawBehind {
                        drawVoiceIridescentBar(
                            phase = flowPhase.floatValue,
                            level = smoothLevel,
                            cancelArmed = cancelArmed,
                        )
                    }
                } else {
                    Modifier.background(container).border(1.dp, borderColor, VaporCorners.Soft)
                },
            )
            .pointerInput(Unit) {
                val cancelDistancePx = VoiceSwipeCancelDistance.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture
                    down.consume()
                    pressed.value = true
                    try {
                        val longPress = awaitLongPressOrCancellation(down.id)
                        if (longPress != null) {
                            longPress.consume()
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentStart()
                            var armed = false
                            var liftedNormally = false
                            try {
                                // 按住期间跟踪手指位移：上移越过阈值进入取消态，滑回阈值内恢复发送。
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        liftedNormally = true
                                        change.consume()
                                        break
                                    }
                                    val nextArmed = (change.position.y - down.position.y) < -cancelDistancePx
                                    if (nextArmed != armed) {
                                        armed = nextArmed
                                        currentArmedChange(armed)
                                        if (armed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                    change.consume()
                                }
                            } finally {
                                if (armed) currentArmedChange(false)
                                // 正常抬手：在取消态则取消，否则定稿发送；手势被系统打断也按取消处理。
                                if (armed || !liftedNormally) currentCancel() else currentEnd()
                            }
                        } else {
                            currentClick()
                        }
                    } finally {
                        pressed.value = false
                    }
                }
            }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        when {
            recording -> {
                // 按钮里只显示一枚随音量微微呼吸的 mic；状态文字与 Logo 动画在悬浮层里，不挤占输入框。
                val micScale = if (cancelArmed) 0.9f else 1f + smoothLevel * 0.18f
                Box(
                    modifier = Modifier.graphicsLayer {
                        scaleX = micScale
                        scaleY = micScale
                        alpha = if (cancelArmed) 0.55f else 1f
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    VaporIcon(
                        imageVector = Icons.Outlined.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(19.dp),
                        tint = if (cancelArmed) Color.White else VaporColors.OnPrimary,
                    )
                }
            }
            transcribing || correcting -> {
                VaporLoadingIndicator(
                    modifier = Modifier.padding(horizontal = 1.dp),
                    size = 16.dp,
                )
                if (!compact) {
                    Spacer(Modifier.size(8.dp))
                    VaporText(
                        text = label,
                        style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                        color = VaporColors.Primary,
                        maxLines = 1,
                    )
                }
            }
            else -> {
                VaporIcon(
                    imageVector = Icons.Outlined.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                    tint = VaporColors.OnSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 输入框底栏的麦克风按钮：与附件按钮同尺寸；录音中变成实底红块 + 白色停止方块。
 * [holdToTalk] 为 true 时是「按住说话」：按下立即开始、松手立即结束（默认手势，聊天输入框自动发送）；
 * 为 false 时是点一下切换（小帮手模式）。
 */
@Composable
fun ComposerVoiceButton(
    recording: Boolean,
    transcribing: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    holdToTalk: Boolean = false,
    onPressStart: (() -> Unit)? = null,
    onPressEnd: (() -> Unit)? = null,
) {
    val interaction = rememberVaporInteractionSource()
    val background by androidx.compose.animation.animateColorAsState(
        targetValue = if (recording) VaporColors.Error else Color.Transparent,
        animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Standard),
        label = "voiceButtonBackground",
    )
    val tint = when {
        recording -> Color.White
        else -> VaporColors.OnSurfaceVariant
    }
    val currentStart by rememberUpdatedState(onPressStart)
    val currentEnd by rememberUpdatedState(onPressEnd)
    val currentClick by rememberUpdatedState(onClick)
    val holdEnabled = holdToTalk && onPressStart != null && onPressEnd != null
    val gestureModifier = if (holdEnabled) {
        Modifier.pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                // 按住即说：不等长按阈值，按下马上开始录音，松手/手势结束立刻收尾。
                currentStart?.invoke()
                try {
                    waitForUpOrCancellation()
                } finally {
                    currentEnd?.invoke()
                }
            }
        }
    } else {
        Modifier.vaporClickable(interaction, enabled, onClick)
    }
    Box(
        modifier = Modifier
            .then(
                if (holdEnabled) Modifier.size(width = 56.dp, height = 34.dp)
                else Modifier.size(34.dp),
            )
            .background(background)
            .then(Modifier.vaporPressOverlay(interaction, enabled))
            .then(gestureModifier)
            .semantics {
                contentDescription = when {
                    recording -> "松开结束并发送"
                    holdEnabled -> "按住说话，松手发送"
                    else -> "语音输入"
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = if (recording) Icons.Outlined.Stop else Icons.Outlined.Mic,
            contentDescription = null,
            modifier = Modifier.size(if (recording) 18.dp else 19.dp),
            tint = if (enabled) tint.copy(alpha = if (transcribing) 0.45f else 1f) else tint.copy(alpha = 0.38f),
        )
    }
}

/**
 * 语音输入期间的悬浮 Logo + 提示：独立浮在输入框之外（不参与输入框布局，输入框不会变高），
 * 由调用方用对齐 / 偏移贴在输入框上方。
 * - Logo 随实时音量缩放呼吸，并有随音量明暗变化的流光光晕（聆听 Searching，识别/校正 Loading）；
 * - 下方文字提示当前状态：按住说话时显示「松开发送 · 上滑取消」，上滑进入取消态切换为「松开取消」；
 * - 进出用缩放 + 轻微上移（不淡入淡出，云朵永不半透明），不抢焦点、不拦截触摸。
 */
@Composable
fun VoiceListeningOverlay(
    voice: VoiceController,
    cancelArmed: Boolean,
    modifier: Modifier = Modifier,
) {
    val active = voice.recording || voice.transcribing || voice.correcting
    AnimatedVisibility(
        visible = active,
        modifier = modifier,
        // 进出只做缩放 + 轻微上移，不做淡入淡出：里面是云朵 Logo，云朵永远不半透明。
        enter = scaleIn(tween(VaporMotion.DurationSymbol, easing = VaporMotion.EmphDecelerate), initialScale = 0.72f) +
            slideInVertically(tween(VaporMotion.DurationSymbol, easing = VaporMotion.EmphDecelerate)) { it / 5 },
        exit = scaleOut(tween(VaporMotion.DurationControl, easing = VaporMotion.EmphAccelerate), targetScale = 0.82f) +
            slideOutVertically(tween(VaporMotion.DurationControl, easing = VaporMotion.EmphAccelerate)) { it / 5 },
    ) {
        val recording = voice.recording
        val level = if (recording) voice.level.coerceIn(0f, 1f) else 0f
        val smoothLevel by animateFloatAsState(
            targetValue = level,
            animationSpec = tween(durationMillis = 90, easing = LinearEasing),
            label = "voiceOverlayLevel",
        )
        // 退出动画期间状态已清零：记住最近一次有效状态，避免淡出时文案闪成「正在校正」。
        val mode = when {
            voice.recording -> 1
            voice.transcribing && voice.streaming -> 2
            voice.transcribing -> 3
            voice.correcting -> 4
            else -> 0
        }
        val lastMode = remember { mutableIntStateOf(if (mode == 0) 1 else mode) }
        androidx.compose.runtime.SideEffect { if (mode != 0) lastMode.intValue = mode }
        val shownMode = if (mode != 0) mode else lastMode.intValue
        val shownRecording = shownMode == 1
        val tint = if (cancelArmed) VaporColors.Error else VaporColors.Primary
        val liveScale = if (cancelArmed) 0.92f else 1f + smoothLevel * 0.18f
        val seconds = voice.elapsedMs / 1000
        val clock = "%d:%02d".format(seconds / 60, seconds % 60)
        val shape = VaporCorners.Large
        Column(
            modifier = Modifier
                .clip(shape)
                .background(VaporColors.SurfaceContainerHighest.copy(alpha = 0.94f))
                .border(
                    width = 1.dp,
                    color = if (cancelArmed) VaporColors.Error.copy(alpha = 0.48f) else VaporColors.BorderStrong,
                    shape = shape,
                )
                .padding(horizontal = 18.dp, vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .graphicsLayer {
                        scaleX = liveScale
                        scaleY = liveScale
                    },
                contentAlignment = Alignment.Center,
            ) {
                // 随音量明暗变化的彩色光晕。
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val energy = if (shownRecording) 0.28f + 0.72f * smoothLevel else 0.4f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.minDimension * 0.62f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                tint.copy(alpha = (0.42f * energy).coerceIn(0f, 0.60f)),
                                Color.White.copy(alpha = (0.18f * energy).coerceIn(0f, 0.30f)),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = radius,
                        ),
                        radius = radius,
                        center = center,
                    )
                }
                VaporLogo(
                    modifier = Modifier.size(42.dp),
                    state = if (shownRecording) VaporLogoState.Searching else VaporLogoState.Loading,
                    playing = true,
                    tint = tint,
                    contentDescription = when (shownMode) {
                        1 -> "正在聆听"
                        2, 3 -> "正在识别"
                        else -> "正在校正识别结果"
                    },
                )
            }
            Spacer(Modifier.height(5.dp))
            VaporText(
                text = when {
                    cancelArmed -> "松开取消"
                    shownMode == 1 -> "正在聆听 $clock"
                    shownMode == 2 -> "正在收尾…"
                    shownMode == 3 -> "正在识别…"
                    else -> "正在校正识别结果…"
                },
                style = VaporType.Caption.copy(
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = if (cancelArmed) VaporColors.Error else VaporColors.OnSurface,
                maxLines = 1,
            )
            Spacer(Modifier.height(1.dp))
            VaporText(
                text = when {
                    cancelArmed -> "松手取消本次语音，不会发送"
                    shownMode == 1 && voice.holdToTalk -> "松开发送 · 上滑取消"
                    shownMode == 1 -> "再点一次结束 · 文字只回填不发送"
                    else -> "马上出字，请稍候"
                },
                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

internal fun dirSize(dir: java.io.File): Long {
    if (!dir.exists()) return 0L
    var total = 0L
    dir.walkTopDown().forEach { file -> if (file.isFile) total += file.length() }
    return total
}