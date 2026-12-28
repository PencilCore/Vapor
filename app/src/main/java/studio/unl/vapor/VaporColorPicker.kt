// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.opaqueRgb
import studio.unl.vapor.ui.theme.VaporCorners
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 自研色盘选色弹层（不依赖第三方库）：预设色块 + 可视化调色（实时预览 + 色相 / 饱和度 / 明度渐变滑杆）
 * + 十六进制输入，背景存在时还会多一页「背景取色」，可直接在背景预览上点按 / 拖动吸取颜色。
 */

/** 色盘「背景取色」页的取色来源。 */
sealed interface ColorPickerBackground {
    data class Gradient(val colors: List<Int>) : ColorPickerBackground
    data class Image(val path: String) : ColorPickerBackground
}

/**
 * 编辑动态渐变配色时的实时流光预览：在 [colors] 的基础上把第 [editingIndex] 个颜色
 * 替换成当前选中的颜色，按 [tails] 流速实时渲染，拖滑杆时也能马上看到渐变变化。
 */
data class ColorPickerGradientPreview(
    val colors: List<Int>,
    val editingIndex: Int,
    val tails: Int,
)

private enum class PickerTab(val label: String) {
    PRESETS("预设"),
    WHEEL("色盘"),
    EYEDROPPER("背景取色"),
}

/** 预设色板：8 列 × 6 行，共 48 色（鲜艳 / 浅色 / 中调 / 深色 / 粉紫 / 中性）。 */
val COLOR_PICKER_PRESETS: List<Int> = listOf(
    0xFF3B30, 0xFF6B22, 0xFF9500, 0xFFCC00, 0x34C759, 0x00C7BE, 0x007AFF, 0x5856D6,
    0xFF8A80, 0xFFB74D, 0xFFE082, 0xFFF59D, 0xA5D6A7, 0x80DEEA, 0x90CAF9, 0xB39DDB,
    0xE53935, 0xFB8C00, 0xFDD835, 0x7CB342, 0x00897B, 0x1E88E5, 0x3949AB, 0x8E24AA,
    0xB71C1C, 0xE65100, 0xF9A825, 0x33691E, 0x004D40, 0x0D47A1, 0x1A237E, 0x4A148C,
    0xFF2D55, 0xFF5C9A, 0xE84393, 0xC2185B, 0xFF4081, 0xF48FB1, 0xCE93D8, 0x7C4DFF,
    0xFFFFFF, 0xF5F5F5, 0xBDBDBD, 0x8E8E8E, 0x616161, 0x424242, 0x1A1A1A, 0x000000,
)

/** 色盘内部状态：保留独立色相，拖到纯黑 / 纯白时色相不会跳回 0。 */
private data class HsvSelection(val hue: Float, val saturation: Float, val value: Float) {
    fun toArgb(): Int = hsvToArgb(hue, saturation, value) and 0xFFFFFF

    companion object {
        fun fromRgb(rgb: Int): HsvSelection {
            val hsv = argbToHsv(0xFF000000.toInt() or (rgb and 0xFFFFFF))
            return HsvSelection(hsv[0], hsv[1], hsv[2])
        }
    }
}

/** 通用选色弹层：预设 / 色盘 / 背景取色三页 + 底部色块预览与十六进制输入。 */
@Composable
fun VaporColorPickerSheet(
    title: String,
    initialHex: String,
    canRemove: Boolean,
    background: ColorPickerBackground?,
    onApply: (String) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
    /** 编辑动态渐变配色时传入：顶部显示实时流光预览（当前选中色即时参与渲染）。 */
    gradientPreview: ColorPickerGradientPreview? = null,
    /**
     * 实时生效回调：非空时，颜色一有变化就立即回调（预设 / 拖滑杆 / 吸色 / 输入 HEX 均触发），
     * 底部不再出现「取消 / 完成」，只保留「收起」，点弹层外或收起即结束，不需要保存。
     */
    onColorChange: ((String) -> Unit)? = null,
    /** 内部调色状态的身份键：实时生效时 initialHex 会跟随外部回写变化，不能拿它重置色相。 */
    resetKey: Any? = initialHex,
) {
    val initialRgb = parseGradientHexOrNull(initialHex) ?: 0xFFFFFF
    var selection by remember(resetKey) { mutableStateOf(HsvSelection.fromRgb(initialRgb)) }
    var hexInput by remember(resetKey) {
        mutableStateOf(String.format(Locale.US, "%06X", initialRgb and 0xFFFFFF))
    }
    val currentRgb = selection.toArgb()
    fun emitLive(rgb: Int) {
        onColorChange?.invoke(formatGradientHex(rgb and 0xFFFFFF))
    }
    fun applyRgb(rgb: Int) {
        val masked = rgb and 0xFFFFFF
        selection = HsvSelection.fromRgb(masked)
        hexInput = String.format(Locale.US, "%06X", masked)
        emitLive(masked)
    }
    fun applySelection(next: HsvSelection) {
        selection = next
        hexInput = String.format(Locale.US, "%06X", next.toArgb())
        emitLive(next.toArgb())
    }
    val tabs = remember(background) {
        buildList {
            add(PickerTab.PRESETS)
            add(PickerTab.WHEEL)
            if (background != null) add(PickerTab.EYEDROPPER)
        }
    }
    var tabIndex by remember { mutableIntStateOf(0) }
    val activeTab = tabs[tabIndex.coerceIn(0, tabs.lastIndex)]

    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            VaporText(text = title, style = VaporType.SheetTitle, maxLines = 1)
            if (gradientPreview != null) {
                Spacer(Modifier.height(8.dp))
                val previewColors = remember(gradientPreview, currentRgb) {
                    gradientPreview.colors.mapIndexed { index, color ->
                        if (index == gradientPreview.editingIndex) currentRgb else (color and 0xFFFFFF)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(68.dp)
                        .clip(VaporCorners.Soft)
                        .border(1.dp, VaporColors.OutlineVariant, VaporCorners.Soft)
                        .background(VaporColors.SurfaceOpaque),
                ) {
                    TwallpaperFlowBoard(
                        colors = previewColors,
                        tails = gradientPreview.tails,
                        modifier = Modifier.fillMaxSize(),
                    )
                    VaporText(
                        text = "实时生效 · 可左右拖动",
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(7.dp)
                            .background(Color.Black.copy(alpha = 0.36f), VaporCorners.Soft)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        style = VaporType.Caption.copy(fontSize = 10.sp, lineHeight = 13.sp),
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            VaporSegmentedTabs(
                tabs = tabs.map { it.label },
                selectedIndex = tabIndex.coerceIn(0, tabs.lastIndex),
                onSelect = { tabIndex = it },
                small = true,
            )
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 236.dp),
                contentAlignment = Alignment.Center,
            ) {
                // 页签内容切换：短促交叉淡化，避免预设 / 色盘 / 背景取色三块内容生硬跳变。
                Crossfade(
                    targetState = activeTab,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabFade, easing = VaporMotion.Standard),
                    label = "colorPickerTabContent",
                ) { tab ->
                    when (tab) {
                        PickerTab.PRESETS -> PresetGrid(
                            selectedRgb = currentRgb,
                            onSelect = ::applyRgb,
                        )
                        PickerTab.WHEEL -> ColorTuner(
                            hue = selection.hue,
                            saturation = selection.saturation,
                            value = selection.value,
                            // 灰 / 白 / 黑状态下拖色相或饱和度会自动提到可见范围，避免「拖了颜色没变化」。
                            onHueChange = { newHue ->
                                applySelection(
                                    selection.copy(
                                        hue = newHue,
                                        saturation = if (selection.saturation < 0.10f) {
                                            maxOf(selection.saturation, 0.72f)
                                        } else {
                                            selection.saturation
                                        },
                                        value = if (selection.value < 0.12f) {
                                            maxOf(selection.value, 0.92f)
                                        } else {
                                            selection.value
                                        },
                                    ),
                                )
                            },
                            onSaturationChange = { newSaturation ->
                                applySelection(
                                    selection.copy(
                                        saturation = newSaturation,
                                        value = if (selection.value < 0.04f && newSaturation > 0.04f) {
                                            0.88f
                                        } else {
                                            selection.value
                                        },
                                    ),
                                )
                            },
                            onValueChange = { newValue ->
                                applySelection(selection.copy(value = newValue))
                            },
                        )
                        PickerTab.EYEDROPPER -> if (background != null) {
                            EyedropperPane(
                                background = background,
                                pickedRgb = currentRgb,
                                onPick = ::applyRgb,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .border(1.dp, VaporColors.Outline)
                        .background(opaqueRgb(currentRgb)),
                )
                Spacer(Modifier.width(8.dp))
                VaporText(text = "#", style = VaporType.BodySmall, color = VaporColors.OnSurfaceVariant)
                Spacer(Modifier.width(4.dp))
                VaporTextField(
                    value = hexInput,
                    onValueChange = { raw ->
                        val cleaned = raw
                            .filter { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
                            .uppercase(Locale.US)
                            .take(6)
                        hexInput = cleaned
                        if (cleaned.length == 6) {
                            cleaned.toIntOrNull(16)?.let {
                                selection = HsvSelection.fromRgb(it and 0xFFFFFF)
                                emitLive(it)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    placeholder = "RRGGBB",
                    singleLine = true,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canRemove) {
                VaporTextButton(text = "删除该颜色", onClick = onRemove, isDanger = true)
            }
            Spacer(Modifier.weight(1f))
            if (onColorChange != null) {
                // 实时生效模式：没有保存步骤，收起即结束（颜色已经应用到渐变上）。
                VaporTextButton(text = "收起", onClick = onDismiss)
            } else {
                VaporTextButton(text = "取消", onClick = onDismiss)
                VaporTextButton(
                    text = "完成",
                    onClick = { onApply(formatGradientHex(currentRgb)) },
                    enabled = hexInput.length == 6,
                )
            }
        }
    }
}

@Composable
private fun PresetGrid(
    selectedRgb: Int,
    onSelect: (Int) -> Unit,
) {
    val rows = remember { COLOR_PICKER_PRESETS.chunked(8) }
    Column(modifier = Modifier.fillMaxWidth()) {
        rows.forEach { rowColors ->
            Row(modifier = Modifier.fillMaxWidth()) {
                rowColors.forEach { rgb ->
                    val selected = (rgb and 0xFFFFFF) == (selectedRgb and 0xFFFFFF)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .padding(2.dp)
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) VaporColors.SelectionFill else VaporColors.Hairline,
                            )
                            .padding(if (selected) 2.dp else 0.dp)
                            .background(opaqueRgb(rgb and 0xFFFFFF))
                            .clickable { onSelect(rgb) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            val light = opaqueRgb(rgb and 0xFFFFFF).luminance() > 0.5f
                            VaporIcon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = VaporI18n.localize("已选择"),
                                modifier = Modifier.size(16.dp),
                                tint = if (light) VaporColors.InverseOnSurface else Color.White,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 可视化调色区：
 * 1. 顶部大色块实时预览当前颜色，并直接标出 HEX 与 RGB；
 * 2. 下方三条滑杆各自铺满「拖动后会得到什么」的真实渐变：
 *    色相 = 整圈彩虹，饱和度 = 灰 → 当前色相，明度 = 黑 → 当前色相最亮；
 * 3. 每个滑块的圆钮中心显示当前结果色，按住时略微放大，拖动即时更新预览。
 * 自绘渐变轨道 + 手势命中检测，不引入第三方组件。
 */
@Composable
private fun ColorTuner(
    hue: Float,
    saturation: Float,
    value: Float,
    onHueChange: (Float) -> Unit,
    onSaturationChange: (Float) -> Unit,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentRgb = hsvToArgb(hue, saturation, value) and 0xFFFFFF
    val currentColor = opaqueRgb(currentRgb)
    val onLight = currentColor.luminance() > 0.46f
    val previewInk = if (onLight) VaporColors.AnnotationInk else VaporColors.OnMedia
    val red = (currentRgb ushr 16) and 0xFF
    val green = (currentRgb ushr 8) and 0xFF
    val blue = currentRgb and 0xFF
    val safeHue = ((hue % 360f) + 360f) % 360f
    val safeSaturation = saturation.coerceIn(0f, 1f)
    val safeValue = value.coerceIn(0f, 1f)
    val pureHue = Color(hsvToArgb(safeHue, 1f, 1f))

    Column(modifier = modifier.fillMaxWidth()) {
        // 实时预览：整块填满当前颜色，文字按底色明暗自动切换黑 / 白。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .clip(VaporCorners.Soft)
                .background(currentColor)
                .border(1.dp, VaporColors.MediaBorder, VaporCorners.Soft),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    VaporText(
                        text = "当前颜色",
                        style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp),
                        color = previewInk.copy(alpha = 0.68f),
                        maxLines = 1,
                    )
                    VaporText(
                        text = "#" + String.format(Locale.US, "%06X", currentRgb),
                        style = VaporType.Code.copy(fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold),
                        color = previewInk,
                        maxLines = 1,
                    )
                }
                VaporText(
                    text = "R $red  G $green  B $blue",
                    style = VaporType.Code.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = previewInk.copy(alpha = 0.78f),
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        // 色相：整圈彩虹，0° 红在左端；360° 端点保持在滑杆最右侧（显示回绕为 0°）。
        GradientSlider(
            label = "色相",
            valueText = "${formatHueDegrees(safeHue)}°",
            fraction = hue.coerceIn(0f, 360f) / 360f,
            brush = Brush.horizontalGradient(
                colorStops = arrayOf(
                    0f to Color(hsvToArgb(0f, 1f, 1f)),
                    1f / 6f to Color(hsvToArgb(60f, 1f, 1f)),
                    2f / 6f to Color(hsvToArgb(120f, 1f, 1f)),
                    3f / 6f to Color(hsvToArgb(180f, 1f, 1f)),
                    4f / 6f to Color(hsvToArgb(240f, 1f, 1f)),
                    5f / 6f to Color(hsvToArgb(300f, 1f, 1f)),
                    1f to Color(hsvToArgb(360f, 1f, 1f)),
                ),
            ),
            thumbCenterColor = pureHue,
            onFractionChange = { fraction -> onHueChange(fraction * 360f) },
        )
        Spacer(Modifier.height(8.dp))

        // 饱和度：左端是当前明度下的灰，右端是当前色相的纯色（明度保持不变）。
        GradientSlider(
            label = "饱和度",
            valueText = "${(safeSaturation * 100f).roundToInt()}%",
            fraction = safeSaturation,
            brush = Brush.horizontalGradient(
                colors = listOf(
                    Color(hsvToArgb(safeHue, 0f, safeValue)),
                    Color(hsvToArgb(safeHue, 1f, safeValue)),
                ),
            ),
            thumbCenterColor = currentColor,
            onFractionChange = onSaturationChange,
        )
        Spacer(Modifier.height(8.dp))

        // 明度：左端纯黑，右端是当前色相 / 饱和度下最亮的颜色。
        GradientSlider(
            label = "明度",
            valueText = "${(safeValue * 100f).roundToInt()}%",
            fraction = safeValue,
            brush = Brush.horizontalGradient(
                colors = listOf(
                    Color.Black,
                    Color(hsvToArgb(safeHue, safeSaturation, 1f)),
                ),
            ),
            thumbCenterColor = currentColor,
            onFractionChange = onValueChange,
        )
    }
}

/** 一条带渐变轨道的滑杆：轨道本身预览拖动结果，白色圆钮中心显示当前颜色。 */
@Composable
private fun GradientSlider(
    label: String,
    valueText: String,
    fraction: Float,
    brush: Brush,
    thumbCenterColor: Color,
    onFractionChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    val latestOnChange = rememberUpdatedState(onFractionChange)
    var pressed by remember { mutableStateOf(false) }
    val pressProgress by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(durationMillis = 120),
        label = "colorSliderPress",
    )
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporText(
                text = label,
                style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            VaporText(
                text = valueText,
                style = VaporType.Code.copy(fontSize = 13.sp, lineHeight = 16.sp),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(SLIDER_TOUCH_HEIGHT_DP.dp)
                .pointerInput(Unit) {
                    fun update(x: Float) {
                        val pad = SLIDER_THUMB_RADIUS_DP.dp.toPx()
                        val usable = size.width - pad * 2f
                        if (usable <= 0f) return
                        latestOnChange.value(((x - pad) / usable).coerceIn(0f, 1f))
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        update(down.position.x)
                        down.consume()
                        try {
                            drag(down.id) { change ->
                                update(change.position.x)
                                change.consume()
                            }
                        } finally {
                            pressed = false
                        }
                    }
                }
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f)
                    setProgress { target ->
                        latestOnChange.value(target.coerceIn(0f, 1f))
                        true
                    }
                }
                .drawBehind {
                    val pad = SLIDER_THUMB_RADIUS_DP.dp.toPx()
                    val trackHeight = SLIDER_TRACK_HEIGHT_DP.dp.toPx()
                    val centerY = size.height / 2f
                    val top = centerY - trackHeight / 2f
                    val corner = CornerRadius(trackHeight / 2f, trackHeight / 2f)
                    drawRoundRect(
                        brush = brush,
                        topLeft = Offset(0f, top),
                        size = Size(size.width, trackHeight),
                        cornerRadius = corner,
                    )
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.12f),
                        topLeft = Offset(0f, top),
                        size = Size(size.width, trackHeight),
                        cornerRadius = corner,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    val thumbRadius = (SLIDER_THUMB_RADIUS_DP + 2f * pressProgress).dp.toPx()
                    val thumbX = pad + clamped * (size.width - pad * 2f)
                    val center = Offset(thumbX, centerY)
                    // 深色外描边：白色圆钮在浅色轨道（白 / 亮黄）上也清晰可辨。
                    drawCircle(
                        color = Color.Black.copy(alpha = 0.45f),
                        radius = thumbRadius + 1.dp.toPx(),
                        center = center,
                    )
                    drawCircle(color = Color.White, radius = thumbRadius, center = center)
                    drawCircle(color = thumbCenterColor, radius = thumbRadius * 0.46f, center = center)
                    drawCircle(
                        color = Color.Black.copy(alpha = 0.20f),
                        radius = thumbRadius * 0.46f,
                        center = center,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                },
        )
    }
}

private const val SLIDER_THUMB_RADIUS_DP = 10.5f
private const val SLIDER_TRACK_HEIGHT_DP = 18f
private const val SLIDER_TOUCH_HEIGHT_DP = 32f

/** 色相角按 0–359° 显示（360° 回绕为 0°）。 */
private fun formatHueDegrees(hue: Float): Int {
    val normalized = ((hue % 360f) + 360f) % 360f
    return normalized.roundToInt() % 360
}

/** 背景取色页：显示当前背景（动态渐变静帧或壁纸图片），点按 / 拖动采样颜色。 */
@Composable
private fun EyedropperPane(
    background: ColorPickerBackground,
    pickedRgb: Int,
    onPick: (Int) -> Unit,
) {
    val context = LocalContext.current
    val gradientColors = (background as? ColorPickerBackground.Gradient)?.colors
    val frame = remember(gradientColors) { gradientColors?.let { renderTwallpaperFrame(it) } }
    val bitmapState = produceState<Bitmap?>(initialValue = null, key1 = background) {
        if (background is ColorPickerBackground.Image) {
            value = withContext(Dispatchers.IO) {
                runCatching { AppearanceWallpaperStore.decodeFile(background.path, 360) }.getOrNull()
            }
        }
    }
    val bitmap = bitmapState.value
    DisposableEffect(bitmap) {
        onDispose {
            if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
        }
    }
    val latestOnPick = rememberUpdatedState(onPick)
    var marker by remember { mutableStateOf<Offset?>(null) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(188.dp)
            .clip(VaporCorners.Soft)
            .border(1.dp, VaporColors.Outline, VaporCorners.Soft)
            .background(VaporColors.SurfaceOpaque),
    ) {
        if (gradientColors != null) {
            TwallpaperSwatch(colors = gradientColors, modifier = Modifier.fillMaxSize())
        } else if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(background, frame, bitmap) {
                    fun handle(pos: Offset) {
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        if (w <= 0f || h <= 0f) return
                        val nx = (pos.x / w).coerceIn(0f, 1f)
                        val ny = (pos.y / h).coerceIn(0f, 1f)
                        val sampled: Int = when {
                            frame != null -> sampleFrameAt(frame, nx, ny)
                            bitmap != null -> sampleCroppedBitmapAt(bitmap, nx, ny, w, h)
                            else -> return
                        }
                        marker = Offset(nx, ny)
                        latestOnPick.value(sampled)
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        handle(down.position)
                        down.consume()
                        drag(down.id) { change ->
                            handle(change.position)
                            change.consume()
                        }
                    }
                },
        )
        if (gradientColors == null && bitmap == null) {
            VaporText(
                text = "背景加载中…",
                modifier = Modifier.align(Alignment.Center),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
        }
        val m = marker
        if (m != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val c = Offset(m.x * size.width, m.y * size.height)
                drawCircle(
                    color = Color.Black.copy(alpha = 0.55f),
                    radius = 13.dp.toPx(),
                    center = c,
                    style = Stroke(width = 1.5.dp.toPx()),
                )
                drawCircle(
                    color = Color.White,
                    radius = 11.dp.toPx(),
                    center = c,
                    style = Stroke(width = 2.5.dp.toPx()),
                )
                drawCircle(
                    color = opaqueRgb(pickedRgb and 0xFFFFFF),
                    radius = 6.dp.toPx(),
                    center = c,
                )
            }
        }
    }
}