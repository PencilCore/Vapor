// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporLogoToyPresets
import studio.unl.vapor.ui.components.VaporSlider
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporSwitchRow
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporToyController
import studio.unl.vapor.ui.components.VaporPetOverlay
import studio.unl.vapor.ui.components.VaporToyLogo
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType

/** 缓动曲线预设，数值与 design/logo-studio.html 的 EASE_PRESETS 一致。 */
private val ToyEaseOptions: List<Pair<String, List<Float>>> = listOf(
    "平滑" to listOf(0.37f, 0f, 0.63f, 1f),
    "线性" to listOf(0f, 0f, 1f, 1f),
    "标准" to listOf(0.42f, 0f, 0.58f, 1f),
    "快启慢停" to listOf(0.16f, 1f, 0.30f, 1f),
    "慢启快停" to listOf(0.70f, 0f, 0.84f, 0f),
)

/**
 * 「我的 Vapor」：设置 → 关于 → 我的 Vapor（原「摸摸 Vapor」）。
 *
 * 上半屏是与 Vapor 互动的舞台（拖云朵旋转、拖眼睛跟随、戳一下 Q 弹眨眼、双击开心转圈、双指捏合改大小），
 * 云朵右上角常驻一只自动佩戴的 DeepSeek 小鲸鱼头饰（宠物）；下面是动作预设 chip 与参数面板
 * （宠物 / 云朵 / 眼睛 / 呼吸 / 形状 + 高级折叠），改完实时生效并记住。
 *
 * 性能：本页有持续逐帧重绘的 Logo，所以顶栏不挂实时模糊（topBarBlur = false），
 * 滑条 / 捏合只改本页草稿状态并做 160ms 防抖落盘，避免每帧都触发整棵设置树重组与写 SharedPreferences。
 */
@Composable
fun VaporToyScreen(
    settings: LogoToySettings,
    onChange: (LogoToySettings) -> Unit,
    haptic: HapticFeedbackSettings,
    onBack: () -> Unit,
) {
    // 本页草稿：进入页面时从存档拷贝一份，之后拖动 / 捏合只改这份本地状态，动画立即跟手。
    var cfg by remember { mutableStateOf(settings.clamped()) }
    val preset = remember(cfg) { cfg.toPreset() }
    val controller = remember { VaporToyController() }
    val hapticFeedback = LocalHapticFeedback.current
    var advanced by remember { mutableStateOf(false) }

    // 落盘防抖：连续拖动时 160ms 内的多次改动合并成一次上报；离开页面时把还没落盘的值补交。
    val latestOnChange by rememberUpdatedState(onChange)
    var pendingSave by remember { mutableStateOf<LogoToySettings?>(null) }
    LaunchedEffect(pendingSave) {
        val pending = pendingSave ?: return@LaunchedEffect
        delay(160)
        pendingSave = null
        latestOnChange(pending)
    }
    DisposableEffect(Unit) {
        onDispose { pendingSave?.let { latestOnChange(it) } }
    }

    fun update(next: LogoToySettings) {
        val normalized = next.clamped()
        if (normalized == cfg) return
        cfg = normalized
        pendingSave = normalized
    }

    // 外部改了存档（例如模型通过 Vapor 自身控制调设置）时同步到本页草稿；本页还有改动没落盘时不覆盖。
    LaunchedEffect(settings) {
        val external = settings.clamped()
        if (pendingSave == null && external != cfg) cfg = external
    }

    fun feedback() {
        if (haptic.enabled) hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    // 手势里要读最新的参数与回调，但 pointerInput 不随每次参数变化重启（避免拖动中途丢事件）。
    val latestCfg by rememberUpdatedState(cfg)
    val latestFeedback by rememberUpdatedState(::feedback)
    val lastPokeAt = remember { LongArray(1) }

    val gestureModifier = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val w = size.width.toFloat()
            val h = size.height.toFloat()
            if (w <= 0f || h <= 0f) return@awaitEachGesture
            val cx = w / 2f
            val cy = h / 2f
            // 云朵按自身外接圆取景放大（半径约 0.485 × 边长、圆心居中）；宠物头饰是独立固定叠层，不影响云朵大小与位置。
            val side = min(w, h)
            val cloudRadius = (side * 0.485f * latestCfg.scale)
                .coerceAtLeast(side * 0.12f)
            val onCloud = (down.position - Offset(cx, cy)).getDistance() <= cloudRadius

            var mode = 0 // 0 未定 / 1 转云朵 / 2 拖眼睛 / 3 捏合
            var totalDx = 0f
            var totalDy = 0f
            var pinchBaseSpan = 1f
            var pinchBaseScale = 1f
            var tapCandidate = true
            val velocity = VelocityTracker()
            velocity.addPosition(down.uptimeMillis, down.position)
            val slop = viewConfiguration.touchSlop

            while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) break

                if (pressed.size >= 2) {
                    if (mode != 3) {
                        if (mode == 1) controller.holdSpin(false)
                        controller.look(null)
                        mode = 3
                        tapCandidate = false
                        pinchBaseSpan = (pressed[0].position - pressed[1].position).getDistance().coerceAtLeast(1f)
                        pinchBaseScale = latestCfg.scale
                    }
                    val span = (pressed[0].position - pressed[1].position).getDistance()
                    val target = (pinchBaseScale * span / pinchBaseSpan).coerceIn(0.2f, 1.25f)
                    val rounded = (target * 100f).roundToInt() / 100f
                    if (rounded != latestCfg.scale) {
                        update(latestCfg.copy(scale = rounded))
                    }
                    pressed.forEach { it.consume() }
                    continue
                }

                val change = pressed[0]
                val delta = change.positionChange()
                if (mode == 0) {
                    totalDx += delta.x
                    totalDy += delta.y
                    if (abs(totalDx) > slop || abs(totalDy) > slop) {
                        // 纵向为主：不接管，交还给外层列表滚动，也不算点击。
                        if (abs(totalDy) > abs(totalDx) * 1.15f) {
                            tapCandidate = false
                            break
                        }
                        tapCandidate = false
                        if (onCloud) {
                            mode = 1
                            controller.holdSpin(true)
                            controller.dragSpin(totalDx / w * 260f)
                            velocity.addPosition(change.uptimeMillis, change.position)
                        } else {
                            mode = 2
                            controller.look((change.position.x - cx) / (w * 0.40f))
                        }
                        change.consume()
                    }
                } else if (mode == 1) {
                    controller.dragSpin(delta.x / w * 260f)
                    velocity.addPosition(change.uptimeMillis, change.position)
                    change.consume()
                } else if (mode == 2) {
                    controller.look((change.position.x - cx) / (w * 0.40f))
                    change.consume()
                }
            }

            when (mode) {
                1 -> {
                    controller.holdSpin(false)
                    val vx = velocity.calculateVelocity().x
                    controller.flingSpin(vx / w * 260f)
                }
                2 -> controller.look(null)
                3 -> Unit
                else -> if (tapCandidate) {
                    if (onCloud) {
                        val now = android.os.SystemClock.uptimeMillis()
                        val isDoubleTap = now - lastPokeAt[0] in 0..340
                        lastPokeAt[0] = if (isDoubleTap) 0L else now
                        if (isDoubleTap) {
                            // 双击：开心地转一大圈（惯性衰减后自然停下）
                            controller.poke()
                            controller.flingSpin(1200f)
                        } else {
                            controller.poke()
                        }
                        latestFeedback()
                    } else {
                        controller.blink()
                    }
                }
            }
        }
    }

    VaporLazyPage(
        title = "我的 Vapor",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        // 舞台里的 Logo 逐帧重绘：顶栏不挂 RenderEffect 模糊，改用实色顶栏底，避免整屏 6 趟模糊拖帧。
        topBarBlur = false,
    ) {
        item(key = "toy-stage") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .aspectRatio(1f)
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
                    .then(gestureModifier),
                contentAlignment = Alignment.Center,
            ) {
                VaporToyLogo(
                    preset = preset,
                    controller = controller,
                    modifier = Modifier.fillMaxSize(),
                )
                if (cfg.petWhale) {
                    VaporPetOverlay(
                        brandKey = "DEEPSEEK",
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                VaporText(
                    text = preset.label,
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 12.dp, top = 12.dp)
                        .clip(VaporCorners.Pill)
                        .background(VaporColors.SurfaceContainer)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        item(key = "toy-presets") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporLogoToyPresets.forEach { p ->
                    VaporChip(
                        text = p.label,
                        selected = cfg.presetId == p.id,
                        onClick = {
                            if (cfg.presetId != p.id) {
                                update(cfg.withPreset(p))
                                feedback()
                            }
                        },
                    )
                }
            }
        }

        item(key = "group-toy-pet") {
            VaporGroupTitle(title = "宠物", ghost = VaporGhostIcons.Bot)
        }
        item(key = "toy-pet-whale") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
                    .clickable {
                        update(cfg.copy(petWhale = !cfg.petWhale))
                        feedback()
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    VaporText(
                        text = "鲸鱼头饰",
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurface,
                    )
                }
                VaporSwitch(
                    checked = cfg.petWhale,
                    onCheckedChange = {
                        update(cfg.copy(petWhale = it))
                        feedback()
                    },
                )
            }
        }

        item(key = "group-toy-cloud") {
            VaporGroupTitle(title = "云朵", ghost = VaporGhostIcons.Cloud)
        }
        item(key = "toy-spin-speed") {
            val bpm = 60f / cfg.cloudSpinPeriod
            ToySliderBlock(
                title = "自转速度",
                value = bpm.coerceIn(1f, 150f),
                range = 1f..150f,
                format = { "${fmt1(it)} BPM" },
                onChange = { nextBpm ->
                    update(cfg.copy(cloudSpinPeriod = 60f / nextBpm.coerceIn(1f, 150f)))
                },
            )
        }
        item(key = "toy-spin-dir") {
            ToyChoiceRow(
                title = "自转方向",
                options = listOf("顺时针", "逆时针"),
                selectedIndex = if (cfg.cloudSpinDir >= 0f) 0 else 1,
                onSelect = { idx -> update(cfg.copy(cloudSpinDir = if (idx == 0) 1f else -1f)) },
            )
        }
        item(key = "toy-cloud-size") {
            ToySliderBlock(
                title = "云朵大小",
                value = cfg.scale,
                range = 0.2f..1.25f,
                format = { "${(it * 100f).roundToInt()}%" },
                onChange = { update(cfg.copy(scale = it)) },
            )
        }

        item(key = "group-toy-eye") {
            VaporGroupTitle(title = "眼睛", ghost = VaporGhostIcons.Sparkle)
        }
        item(key = "toy-rot-auto") {
            VaporSwitchRow(
                title = "眼睛自动游走",
                checked = cfg.rotAuto,
                onCheckedChange = { update(cfg.copy(rotAuto = it)) },
            )
        }
        item(key = "toy-rot-period") {
            ToySliderBlock(
                title = "往返周期",
                value = cfg.rotPeriod,
                range = 0.3f..30f,
                format = { "${fmt1(it)} s" },
                onChange = { update(cfg.copy(rotPeriod = it)) },
            )
        }
        item(key = "toy-rot-amp") {
            ToySliderBlock(
                title = "轨道幅度",
                value = cfg.rotAmp,
                range = 0f..2f,
                format = { "${(it * 100f).roundToInt()}%" },
                onChange = { update(cfg.copy(rotAmp = it)) },
            )
        }

        item(key = "group-toy-shape") {
            VaporGroupTitle(title = "呼吸与形状", ghost = VaporGhostIcons.Widgets)
        }
        item(key = "toy-breathe") {
            VaporSwitchRow(
                title = "呼吸缩放",
                checked = cfg.breathe,
                onCheckedChange = { update(cfg.copy(breathe = it)) },
            )
        }
        item(key = "toy-breathe-amp") {
            ToySliderBlock(
                title = "呼吸幅度",
                value = cfg.breatheAmp,
                range = 0f..0.9f,
                format = { "${(it * 100f).roundToInt()}%" },
                onChange = { update(cfg.copy(breatheAmp = it)) },
                enabled = cfg.breathe,
            )
        }
        item(key = "toy-breathe-rate") {
            ToySliderBlock(
                title = "呼吸节奏",
                value = cfg.breatheRate,
                range = 1f..300f,
                format = { "${it.roundToInt()} 次/分" },
                onChange = { update(cfg.copy(breatheRate = it)) },
                enabled = cfg.breathe,
            )
        }
        item(key = "toy-inner") {
            ToySliderBlock(
                title = "内半径",
                value = cfg.innerRatio,
                range = 0f..1f,
                format = { v ->
                    "${(v * 100f).roundToInt()}%" + when {
                        v >= 0.97f -> " · 正圆"
                        v <= 0.2f -> " · 六瓣花"
                        else -> ""
                    }
                },
                onChange = { update(cfg.copy(innerRatio = it)) },
            )
        }

        item(key = "toy-advanced-toggle") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
                    .clickable { advanced = !advanced }
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaporText(
                    text = "高级参数",
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurface,
                    modifier = Modifier.weight(1f),
                )
                VaporText(
                    text = if (advanced) "收起" else "展开",
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }

        if (advanced) {
            item(key = "toy-advanced-eyeshink") {
                VaporSwitchRow(
                    title = "眨眼收缩",
                    checked = cfg.eyeShrink,
                    onCheckedChange = { update(cfg.copy(eyeShrink = it)) },
                )
            }
            item(key = "toy-advanced-eyeshink-amp") {
                ToySliderBlock(
                    title = "眨眼幅度",
                    value = cfg.eyeShrinkAmp,
                    range = 0f..0.9f,
                    format = { "${(it * 100f).roundToInt()}%" },
                    onChange = { update(cfg.copy(eyeShrinkAmp = it)) },
                    enabled = cfg.eyeShrink,
                )
            }
            item(key = "toy-advanced-eyeshink-rate") {
                ToySliderBlock(
                    title = "眨眼节奏",
                    value = cfg.eyeShrinkRate,
                    range = 1f..300f,
                    format = { "${it.roundToInt()} 次/分" },
                    onChange = { update(cfg.copy(eyeShrinkRate = it)) },
                    enabled = cfg.eyeShrink,
                )
            }
            item(key = "toy-advanced-tilt") {
                ToySliderBlock(
                    title = "轨道倾角",
                    value = cfg.orbitTilt,
                    range = 0f..90f,
                    format = { "${it.roundToInt()}°" },
                    onChange = { update(cfg.copy(orbitTilt = it)) },
                )
            }
            item(key = "toy-advanced-bend") {
                ToySliderBlock(
                    title = "轨道弯曲",
                    value = cfg.orbitBend,
                    range = 0f..150f,
                    format = { it.roundToInt().toString() },
                    onChange = { update(cfg.copy(orbitBend = it)) },
                )
            }
            item(key = "toy-advanced-inneranim") {
                VaporSwitchRow(
                    title = "内半径动画",
                    checked = cfg.innerAnim,
                    onCheckedChange = { update(cfg.copy(innerAnim = it)) },
                )
            }
            item(key = "toy-advanced-inneramp") {
                ToySliderBlock(
                    title = "内半径动画幅度",
                    value = cfg.innerAmp,
                    range = 0f..0.5f,
                    format = { "±${(it * 100f).roundToInt()}%" },
                    onChange = { update(cfg.copy(innerAmp = it)) },
                    enabled = cfg.innerAnim,
                )
            }
            item(key = "toy-advanced-innerrate") {
                ToySliderBlock(
                    title = "内半径动画节奏",
                    value = cfg.innerRate,
                    range = 1f..240f,
                    format = { "${it.roundToInt()} 次/分" },
                    onChange = { update(cfg.copy(innerRate = it)) },
                    enabled = cfg.innerAnim,
                )
            }
            item(key = "toy-advanced-ease") {
                ToyEaseRow(
                    selected = cfg.ease,
                    onSelect = { update(cfg.copy(ease = it)) },
                )
            }
        }

        item(key = "toy-actions") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VaporButton(
                    text = "重置标准",
                    onClick = {
                        update(LogoToySettings())
                        feedback()
                    },
                    modifier = Modifier.weight(1f),
                    style = VaporButtonStyle.Ghost,
                )
                VaporButton(
                    text = "随机玩一下",
                    onClick = {
                        update(randomToySettings(cfg))
                        feedback()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ToySliderBlock(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    onChange: (Float) -> Unit,
    enabled: Boolean = true,
) {
    val shown = if (value.isFinite()) value.coerceIn(range.start, range.endInclusive) else range.start
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = title,
                style = VaporType.BodySmall,
                color = if (enabled) VaporColors.OnSurface else VaporColors.OnSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            VaporText(
                text = format(shown),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
        }
        VaporSlider(
            value = shown,
            onValueChange = { if (enabled) onChange(it) },
            valueRange = range,
            enabled = enabled,
        )
    }
}

@Composable
private fun ToyChoiceRow(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        VaporText(text = title, style = VaporType.BodySmall, color = VaporColors.OnSurface)
        Row(
            modifier = Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEachIndexed { index, label ->
                VaporChip(
                    text = label,
                    selected = selectedIndex == index,
                    small = true,
                    onClick = { onSelect(index) },
                )
            }
        }
    }
}

@Composable
private fun ToyEaseRow(
    selected: List<Float>,
    onSelect: (List<Float>) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        VaporText(text = "缓动曲线", style = VaporType.BodySmall, color = VaporColors.OnSurface)
        Row(
            modifier = Modifier
                .padding(top = 8.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ToyEaseOptions.forEach { (label, v) ->
                val isSelected = selected.size == 4 && (0..3).all { abs(selected[it] - v[it]) < 0.01f }
                VaporChip(
                    text = label,
                    selected = isSelected,
                    small = true,
                    onClick = { onSelect(v) },
                )
            }
        }
    }
}

/** 在合法范围内随机一套参数（视觉上仍保证眼睛不越出云朵：轨道幅度由渲染器自动夹到安全上限）。 */
private fun randomToySettings(current: LogoToySettings): LogoToySettings {
    val rnd = Random(System.nanoTime())
    fun r(lo: Float, hi: Float): Float = ((lo + rnd.nextFloat() * (hi - lo)) * 100f).roundToInt() / 100f
    val ease = ToyEaseOptions[rnd.nextInt(ToyEaseOptions.size)].second
    return current.copy(
        cloudSpin = true,
        cloudSpinPeriod = r(3f, 18f),
        cloudSpinDir = if (rnd.nextBoolean()) 1f else -1f,
        rotAuto = true,
        rotPeriod = r(2f, 6f),
        rotAmp = r(0.8f, 1.2f),
        orbitTilt = r(8f, 30f),
        orbitBend = r(30f, 120f),
        ballPeriod = r(2f, 10f),
        eyeGain = r(0.8f, 1.2f),
        eyeShrink = true,
        eyeShrinkAmp = r(0.04f, 0.2f),
        eyeShrinkRate = r(8f, 22f),
        scale = r(0.8f, 1.1f),
        breathe = true,
        breatheAmp = r(0.04f, 0.16f),
        breatheRate = r(8f, 24f),
        innerRatio = r(0.66f, 0.94f),
        innerAnim = rnd.nextBoolean(),
        innerAmp = r(0.02f, 0.1f),
        innerRate = r(6f, 20f),
        ease = ease,
    ).clamped()
}

private fun fmt1(value: Float): String = ((value * 10f).roundToInt() / 10f).toString()