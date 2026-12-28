// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.PI
import kotlin.math.abs
import studio.unl.vapor.ui.theme.VaporColors
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Vapor 动态 Logo 的状态：每个状态对应 design/logo-studio.html 里用户保存的一套动画预设。
 *
 * - [Afk] 待机 / 悠闲：慢速云朵自转（23.7s）、眼球停在原位不跟随、几乎不眨眼、极轻微呼吸；等待模型回复或类似等待操作时也用它。
 * - [Thinking] 思考：云朵 8.7s/圈、眼睛沿深 U 轨道快速往返（2.4s）、不眨眼。
 * - [Searching] 搜索：云朵 2.9s/圈高速旋转、小而快的呼吸与内径脉动、强烈缓动。
 * - [Soft] 轻柔呼吸：柔和呼吸（±16%）、慢速眼球游走（备用预设，当前等待状态改用悠闲的 Afk）。
 * - [Bubble] 气泡呼吸：回答流式输出时的气泡式轻快浮动。
 * - [Speaking] 朗读：云朵 6.4s/圈舒缓流转、眼睛沿轨道柔和往返、轻快呼吸，用于语音朗读 / 实时播报时。
 * - [Loading] 加载转圈：只让外圈云朵匀速转圈（1.6s/圈），眼睛保持正立不动、不眨眼、不呼吸；列表 / 页面还没加载出来时用它占位。
 */
enum class VaporLogoState(private val preset: VaporLogoPreset) {
    Afk(PresetAfk),
    Thinking(PresetThinking),
    Searching(PresetSearch),
    Soft(PresetSoft),
    Bubble(PresetBubble),
    Speaking(PresetSpeaking),
    Loading(PresetLoading);

    internal val config: VaporLogoPreset get() = preset
}

/** 一套 studio 动画预设（完整参数与浏览器 localStorage `vapor-logo-studio:v6` 中保存的一致）。 */
internal data class VaporLogoPreset(
    val id: String,
    val label: String,
    val cloudSpin: Boolean,
    val cloudSpinPeriod: Float,
    val cloudSpinDir: Float,
    val rotAuto: Boolean,
    val rotPeriod: Float,
    val rotAmp: Float,
    val orbitTilt: Float,
    val orbitBend: Float,
    val ballAuto: Boolean,
    val ballPeriod: Float,
    val eyeGain: Float,
    val eyeShrink: Boolean,
    val eyeShrinkAmp: Float,
    val eyeShrinkRate: Float,
    val scale: Float,
    val breathe: Boolean,
    val breatheAmp: Float,
    val breatheRate: Float,
    val innerRatio: Float,
    val innerAnim: Boolean,
    val innerAmp: Float,
    val innerRate: Float,
    val ease: FloatArray,
)

// ---- 浏览器 logo-studio 中保存的 5 个预设 ----

private val PresetSoft = VaporLogoPreset(
    id = "soft", label = "轻柔呼吸",
    cloudSpin = true, cloudSpinPeriod = 12f, cloudSpinDir = 1f,
    rotAuto = true, rotPeriod = 5.2f, rotAmp = 0.8f, orbitTilt = 22f, orbitBend = 40f,
    ballAuto = true, ballPeriod = 5.2f,
    eyeGain = 1f, eyeShrink = true, eyeShrinkAmp = 0.18f, eyeShrinkRate = 10f,
    scale = 1f, breathe = true, breatheAmp = 0.16f, breatheRate = 10f,
    innerRatio = 0.8f, innerAnim = true, innerAmp = 0.06f, innerRate = 8f,
    ease = floatArrayOf(0.37f, 0f, 0.63f, 1f),
)

private val PresetBubble = VaporLogoPreset(
    id = "bubble", label = "气泡呼吸",
    cloudSpin = true, cloudSpinPeriod = 12f, cloudSpinDir = 1f,
    rotAuto = true, rotPeriod = 4.2f, rotAmp = 1.16f,
    orbitTilt = 13.226644f, orbitBend = 121.794685f,
    ballAuto = true, ballPeriod = 5f,
    eyeGain = 1f, eyeShrink = true, eyeShrinkAmp = 0.04f, eyeShrinkRate = 12f,
    scale = 1f, breathe = true, breatheAmp = 0.05f, breatheRate = 12f,
    innerRatio = 0.8f, innerAnim = true, innerAmp = 0f, innerRate = 12f,
    ease = floatArrayOf(0.37f, 0f, 0.63f, 1f),
)

private val PresetThinking = VaporLogoPreset(
    id = "p_mxqamgj0392", label = "思考",
    cloudSpin = true, cloudSpinPeriod = 8.7f, cloudSpinDir = 1f,
    rotAuto = true, rotPeriod = 2.4f, rotAmp = 1.0546875f,
    orbitTilt = 10.445954f, orbitBend = 132.4605f,
    ballAuto = true, ballPeriod = 11.6f,
    eyeGain = 1f, eyeShrink = false, eyeShrinkAmp = 0.06f, eyeShrinkRate = 5f,
    scale = 1f, breathe = true, breatheAmp = 0.05f, breatheRate = 63f,
    innerRatio = 0.8f, innerAnim = true, innerAmp = 0.04f, innerRate = 90f,
    ease = floatArrayOf(0.37f, 0f, 0.63f, 1f),
)

/** 朗读（ Speaking ）：像在说话一样舒缓起伏——云朵匀速慢转、眼睛沿轨道柔和往返、轻快呼吸 + 内径微脉动。 */
private val PresetSpeaking = VaporLogoPreset(
    id = "speaking", label = "朗读",
    cloudSpin = true, cloudSpinPeriod = 6.4f, cloudSpinDir = 1f,
    rotAuto = true, rotPeriod = 3.1f, rotAmp = 0.94f,
    orbitTilt = 12f, orbitBend = 86f,
    ballAuto = true, ballPeriod = 3.8f,
    eyeGain = 0.85f, eyeShrink = true, eyeShrinkAmp = 0.06f, eyeShrinkRate = 22f,
    scale = 1f, breathe = true, breatheAmp = 0.085f, breatheRate = 38f,
    innerRatio = 0.8f, innerAnim = true, innerAmp = 0.07f, innerRate = 46f,
    ease = floatArrayOf(0.42f, 0f, 0.58f, 1f),
)

private val PresetAfk = VaporLogoPreset(
    id = "p_mxqauijd625", label = "AFK",
    cloudSpin = true, cloudSpinPeriod = 23.7f, cloudSpinDir = 1f,
    rotAuto = false, rotPeriod = 5.5f, rotAmp = 1.0546875f,
    orbitTilt = 10.445954f, orbitBend = 72.15625f,
    ballAuto = true, ballPeriod = 2.4f,
    eyeGain = 0.25f, eyeShrink = false, eyeShrinkAmp = 0f, eyeShrinkRate = 1f,
    scale = 1f, breathe = true, breatheAmp = 0.03f, breatheRate = 53f,
    innerRatio = 0.8f, innerAnim = true, innerAmp = 0f, innerRate = 78f,
    ease = floatArrayOf(0.42f, 0f, 0.58f, 1f),
)

private val PresetSearch = VaporLogoPreset(
    id = "p_mxqb0m2t38", label = "搜索",
    cloudSpin = true, cloudSpinPeriod = 2.9f, cloudSpinDir = 1f,
    rotAuto = true, rotPeriod = 2.4f, rotAmp = 0.98382445f,
    orbitTilt = 10.445954f, orbitBend = 57.869247f,
    ballAuto = true, ballPeriod = 11.6f,
    eyeGain = 1f, eyeShrink = true, eyeShrinkAmp = 0.08f, eyeShrinkRate = 1f,
    scale = 1f, breathe = true, breatheAmp = 0.05f, breatheRate = 63f,
    innerRatio = 0.8f, innerAnim = true, innerAmp = 0.09f, innerRate = 90f,
    ease = floatArrayOf(0.54174113f, 0f, 0.050092094f, 1f),
)

/** 加载转圈（新建动画）：只有外圈云朵匀速旋转，眼睛正立不动，不做轨道运动 / 眨眼 / 呼吸。 */
private val PresetLoading = VaporLogoPreset(
    id = "loading", label = "加载转圈",
    cloudSpin = true, cloudSpinPeriod = 1.6f, cloudSpinDir = 1f,
    rotAuto = false, rotPeriod = 5.2f, rotAmp = 0f,
    orbitTilt = 22f, orbitBend = 40f,
    ballAuto = false, ballPeriod = 5.2f,
    eyeGain = 0f, eyeShrink = false, eyeShrinkAmp = 0f, eyeShrinkRate = 1f,
    scale = 1f, breathe = false, breatheAmp = 0f, breatheRate = 1f,
    innerRatio = 0.8f, innerAnim = false, innerAmp = 0f, innerRate = 1f,
    ease = floatArrayOf(0.37f, 0f, 0.63f, 1f),
)

/** 网页版 logo-studio 的默认状态（DEFAULTS）：标准 6 气泡云。 */
internal val PresetStandard = VaporLogoPreset(
    id = "standard", label = "标准",
    cloudSpin = true, cloudSpinPeriod = 12f, cloudSpinDir = 1f,
    rotAuto = true, rotPeriod = 3.6f, rotAmp = 1f,
    orbitTilt = 22f, orbitBend = 48f,
    ballAuto = true, ballPeriod = 3.6f,
    eyeGain = 1f, eyeShrink = true, eyeShrinkAmp = 0.10f, eyeShrinkRate = 14f,
    scale = 1f, breathe = true, breatheAmp = 0.10f, breatheRate = 14f,
    innerRatio = 0.80f, innerAnim = false, innerAmp = 0.08f, innerRate = 10f,
    ease = floatArrayOf(0.37f, 0f, 0.63f, 1f),
)

/** 小玩具里可选的动画预设：标准 + 聊天页在用的 5 套 studio 预设 + 新建的加载转圈。 */
internal val VaporLogoToyPresets: List<VaporLogoPreset> = listOf(
    PresetStandard,
    PresetAfk,
    PresetThinking,
    PresetSearch,
    PresetBubble,
    PresetSoft,
    PresetSpeaking,
    PresetLoading,
)

/** 按 id 取玩具预设；找不到时回落到标准预设。 */
internal fun vaporLogoToyPreset(id: String): VaporLogoPreset =
    VaporLogoToyPresets.firstOrNull { it.id == id } ?: PresetStandard

/**
 * Vapor 动态 Logo：6 气泡云 + 沿倾斜 U 型轨道游走的双眼（透明底、无底板，眼睛是真正的镂空）。
 * 画面按云朵外接圆裁边放大，给定尺寸即云朵视觉直径。
 *
 * @param state 目标动画预设；切换时所有数值参数（周期、幅度、倾角、缓动曲线、开关权重）在约 650ms 内平滑插值，
 *              相位持续累加，不会出现位置跳变。
 * @param playing 为 false 时暂停帧循环（例如抽屉收起时面板仍在组合树里），恢复时从原相位接着跑。
 * @param tint 云朵颜色（眼睛保持镂空）。
 * @param gaze 眼球在 1000×1000 视口坐标系里的额外位移（px 为视口单位，负 y 为向上看）。
 *             默认零位移，不影响既有调用方的动画。
 * @param cloudSpinDeg 非 null 时覆盖云朵自身的旋转角（度），用于外部驱动「仅外圈旋转」。
 * @param eyeCounterRotateDeg 眼球绕两眼连线中点的反向补偿角（度）；以 lambda 形式在绘制阶段读取，避免逐帧重组。
 * @param cloudSpinDegProvider 外部驱动的云朵旋转角（度）提供者；以 lambda 形式只在绘制阶段读取，逐帧变化只触发重绘、不重组，
 *                             优先级高于 [cloudSpinDeg]。悬浮球这类持续慢转的 Logo 走它，避免每帧重组整棵 Composable。
 * @param showEyes 是否绘制双眼镂空；false 时只画完整云朵（悬浮球贴边半藏时用，避免边缘露出一只眼睛）。
 */
@Composable
fun VaporLogo(
    modifier: Modifier = Modifier,
    state: VaporLogoState = VaporLogoState.Afk,
    playing: Boolean = true,
    // 主色跟随主题：浅色模式统一用强调色（新建页/加载页等），深色保持原来的墨白观感。
    tint: Color = VaporColors.LogoAccent,
    contentDescription: String? = "Vapor",
    gaze: Offset = Offset.Zero,
    cloudSpinDeg: Float? = null,
    eyeCounterRotateDeg: () -> Float = { 0f },
    cloudSpinDegProvider: (() -> Float)? = null,
    showEyes: Boolean = true,
) {
    val motion = remember { VaporLogoMotion(state.config) }
    val latestState by rememberUpdatedState(state)

    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        // 累积节拍器：60Hz 屏上稳定跑满 60fps（不再因 16.6ms 临界抖动隔帧丢步），省电档每帧重新读取并限 30fps。
        val pacer = VaporFramePacer(if (VaporEffects.powerSave) 30 else 60)
        while (true) {
            withFrameNanos { now ->
                pacer.maxFps = if (VaporEffects.powerSave) 30 else 60
                var remaining = pacer.onFrame(now)
                // step 的 dt 上限 50ms：低帧率下单帧跨度更大时切成多段补齐，保证动画速度不随帧率变慢。
                while (remaining > 0f) {
                    val slice = remaining.coerceAtMost(0.05f)
                    motion.step(slice, latestState.config)
                    remaining -= slice
                }
            }
        }
    }

    val description = contentDescription
    Canvas(
        modifier = modifier
            // 透明底 Logo：眼睛用 BlendMode.Clear 真正挖空，必须走离屏缓冲，否则会把底下的页面一起擦掉。
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .then(
                if (description != null) {
                    Modifier.semantics { this.contentDescription = description }
                } else {
                    Modifier
                },
            ),
    ) {
        // 暂停播放时不跑帧循环，只画一张静止的标准姿态：避免每个已完成的条目都占着一个 30fps 重绘。
        if (!playing) motion.snapToRest()
        // 外部驱动的旋转角只在绘制阶段读取（lambda 里的 State 读取只登记到绘制阶段）：每帧变化只触发重绘，不重组。
        val spinOverride = cloudSpinDegProvider?.invoke() ?: cloudSpinDeg
        drawVaporLogo(motion, tint, gaze, spinOverride, eyeCounterRotateDeg(), showEyes)
    }
}

private const val CX = 500f
private const val CY = 503.3f
private const val CLOUD_R = 386f
// 云朵外接圆半径 = CLOUD_R，画面按它裁边放大（留 3% 边距防止呼吸到最大时贴边裁切）。
private const val FIT_RATIO = 0.97f
private const val BASE_ANGLE = 22.18f
private const val ORBIT_A = 114f
private const val EYE_SWAP = 0.05f
private const val EYE1_CX = 515.44f
private const val EYE1_CY = 536.58f
private const val EYE2_CX = 725.96f
private const val EYE2_CY = 467.26f
// 两只眼睛长轴相对水平线的倾角（度）：Eye1Path / Eye2Path 烘焙的是同一倾斜矩阵（斜率 163.289 / 54.046）。
private const val EYE_TILT_DEG = 71.686f
// 眼球局部坐标系：x 为水平宽度，y 为竖直方向；烘焙后的路径相对局部坐标系整体旋转了 (71.686° - 90°)。
private const val EYE_LOCAL_ROT_DEG = EYE_TILT_DEG - 90f
private const val TAU = (PI * 2.0).toFloat()
private const val SQRT3 = 1.7320508f
private const val TRANSITION_SECONDS = 0.65f

// 两只眼睛的路径（已烘焙 design/logo.svg 的倾斜矩阵，坐标在 1000×1000 视口内）。
private val Eye1Path: Path by lazy {
    Path().apply {
        moveTo(520.837f, 444.206f)
        lineTo(574.883f, 607.495f)
        cubicTo(580.805f, 625.387f, 571.087f, 644.72f, 553.196f, 650.642f)
        cubicTo(535.304f, 656.564f, 515.971f, 646.846f, 510.049f, 628.954f)
        lineTo(456.003f, 465.665f)
        cubicTo(450.081f, 447.773f, 459.799f, 428.44f, 477.69f, 422.518f)
        cubicTo(495.581f, 416.596f, 514.915f, 426.314f, 520.837f, 444.206f)
        close()
    }
}
private val Eye2Path: Path by lazy {
    Path().apply {
        moveTo(729.97f, 382.476f)
        lineTo(779.757f, 532.896f)
        cubicTo(785.038f, 548.85f, 776.372f, 566.091f, 760.418f, 571.371f)
        cubicTo(744.464f, 576.652f, 727.224f, 567.986f, 721.943f, 552.031f)
        lineTo(672.157f, 401.612f)
        cubicTo(666.876f, 385.657f, 675.542f, 368.418f, 691.496f, 363.138f)
        cubicTo(707.45f, 357.857f, 724.69f, 366.522f, 729.97f, 382.476f)
        close()
    }
}

// 眼球轮廓 16 点采样（对应 studio 的 CAP_POINTS），用于实时估算 U 型轨道的安全幅度上限。
private val CapEye1 = floatArrayOf(
    520.84f, 444.21f, 532.48f, 479.40f, 544.13f, 514.59f, 555.78f, 549.78f,
    567.43f, 584.97f, 576.54f, 620.43f, 561.34f, 646.68f, 533.82f, 651.26f,
    510.05f, 628.95f, 498.40f, 593.76f, 486.75f, 558.57f, 475.10f, 523.38f,
    463.46f, 488.19f, 454.34f, 452.73f, 469.54f, 426.48f, 497.06f, 421.90f,
)
private val CapEye2 = floatArrayOf(
    729.97f, 382.48f, 740.62f, 414.65f, 751.27f, 446.82f, 761.91f, 478.99f,
    772.56f, 511.16f, 781.28f, 543.55f, 768.08f, 567.58f, 743.56f, 572.02f,
    721.94f, 552.03f, 711.30f, 519.86f, 700.65f, 487.69f, 690.00f, 455.52f,
    679.35f, 423.35f, 670.63f, 390.96f, 683.84f, 366.93f, 708.35f, 362.48f,
)

private class CloudGeom(val d: Float, val r: Float, val core: Float)

private fun geom(kRaw: Float): CloudGeom {
    val k = kRaw.coerceIn(0f, 1f)
    val d = CLOUD_R * (1f - k * k) / (2f - SQRT3 * k)
    val r = CLOUD_R - d
    val innerCross = d * cos((PI / 6.0)).toFloat() - sqrt((r * r - d * d / 4f).coerceAtLeast(0f))
    val core = if (innerCross > 0f) innerCross + 2f else 0f
    return CloudGeom(d, r, core)
}

/** 当前生效的动画参数（全部 Float，便于在切换状态时逐项插值；布尔开关用 0..1 权重表示）。 */
internal class LiveParams {
    var cloudSpinOn = 1f
    var cloudSpinPeriod = 12f
    var cloudSpinDir = 1f
    var rotOn = 1f
    var rotPeriod = 3.6f
    var rotAmp = 1f
    var orbitTilt = 22f
    var orbitBend = 48f
    var ballOn = 1f
    var ballPeriod = 3.6f
    var eyeGain = 1f
    var eyeShrinkOn = 1f
    var eyeShrinkAmp = 0.1f
    var eyeShrinkRate = 14f
    var scale = 1f
    var breatheOn = 1f
    var breatheAmp = 0.1f
    var breatheRate = 14f
    var innerRatio = 0.8f
    var innerAnimOn = 1f
    var innerAmp = 0f
    var innerRate = 8f
    var e0 = 0.37f
    var e1 = 0f
    var e2 = 0.63f
    var e3 = 1f

    fun set(p: VaporLogoPreset) {
        cloudSpinOn = if (p.cloudSpin) 1f else 0f
        cloudSpinPeriod = p.cloudSpinPeriod
        cloudSpinDir = p.cloudSpinDir
        rotOn = if (p.rotAuto) 1f else 0f
        rotPeriod = p.rotPeriod
        rotAmp = p.rotAmp
        orbitTilt = p.orbitTilt
        orbitBend = p.orbitBend
        ballOn = if (p.ballAuto) 1f else 0f
        ballPeriod = p.ballPeriod
        eyeGain = p.eyeGain
        eyeShrinkOn = if (p.eyeShrink) 1f else 0f
        eyeShrinkAmp = p.eyeShrinkAmp
        eyeShrinkRate = p.eyeShrinkRate
        scale = p.scale
        breatheOn = if (p.breathe) 1f else 0f
        breatheAmp = p.breatheAmp
        breatheRate = p.breatheRate
        innerRatio = p.innerRatio
        innerAnimOn = if (p.innerAnim) 1f else 0f
        innerAmp = p.innerAmp
        innerRate = p.innerRate
        e0 = p.ease[0]
        e1 = p.ease[1]
        e2 = p.ease[2]
        e3 = p.ease[3]
    }

    /** 把另一份参数原样拷贝过来（状态切换时记录起点）。 */
    fun assign(o: LiveParams) {
        cloudSpinOn = o.cloudSpinOn
        cloudSpinPeriod = o.cloudSpinPeriod
        cloudSpinDir = o.cloudSpinDir
        rotOn = o.rotOn
        rotPeriod = o.rotPeriod
        rotAmp = o.rotAmp
        orbitTilt = o.orbitTilt
        orbitBend = o.orbitBend
        ballOn = o.ballOn
        ballPeriod = o.ballPeriod
        eyeGain = o.eyeGain
        eyeShrinkOn = o.eyeShrinkOn
        eyeShrinkAmp = o.eyeShrinkAmp
        eyeShrinkRate = o.eyeShrinkRate
        scale = o.scale
        breatheOn = o.breatheOn
        breatheAmp = o.breatheAmp
        breatheRate = o.breatheRate
        innerRatio = o.innerRatio
        innerAnimOn = o.innerAnimOn
        innerAmp = o.innerAmp
        innerRate = o.innerRate
        e0 = o.e0
        e1 = o.e1
        e2 = o.e2
        e3 = o.e3
    }

    fun lerp(a: LiveParams, b: LiveParams, t: Float) {
        cloudSpinOn = mix(a.cloudSpinOn, b.cloudSpinOn, t)
        cloudSpinPeriod = mix(a.cloudSpinPeriod, b.cloudSpinPeriod, t)
        cloudSpinDir = mix(a.cloudSpinDir, b.cloudSpinDir, t)
        rotOn = mix(a.rotOn, b.rotOn, t)
        rotPeriod = mix(a.rotPeriod, b.rotPeriod, t)
        rotAmp = mix(a.rotAmp, b.rotAmp, t)
        orbitTilt = mix(a.orbitTilt, b.orbitTilt, t)
        orbitBend = mix(a.orbitBend, b.orbitBend, t)
        ballOn = mix(a.ballOn, b.ballOn, t)
        ballPeriod = mix(a.ballPeriod, b.ballPeriod, t)
        eyeGain = mix(a.eyeGain, b.eyeGain, t)
        eyeShrinkOn = mix(a.eyeShrinkOn, b.eyeShrinkOn, t)
        eyeShrinkAmp = mix(a.eyeShrinkAmp, b.eyeShrinkAmp, t)
        eyeShrinkRate = mix(a.eyeShrinkRate, b.eyeShrinkRate, t)
        scale = mix(a.scale, b.scale, t)
        breatheOn = mix(a.breatheOn, b.breatheOn, t)
        breatheAmp = mix(a.breatheAmp, b.breatheAmp, t)
        breatheRate = mix(a.breatheRate, b.breatheRate, t)
        innerRatio = mix(a.innerRatio, b.innerRatio, t)
        innerAnimOn = mix(a.innerAnimOn, b.innerAnimOn, t)
        innerAmp = mix(a.innerAmp, b.innerAmp, t)
        innerRate = mix(a.innerRate, b.innerRate, t)
        e0 = mix(a.e0, b.e0, t)
        e1 = mix(a.e1, b.e1, t)
        e2 = mix(a.e2, b.e2, t)
        e3 = mix(a.e3, b.e3, t)
    }

    private fun mix(x: Float, y: Float, t: Float): Float = x + (y - x) * t
}

/**
 * 动画相位容器：字段都是 snapshot state，只在 Canvas 绘制阶段读取，
 * 每帧写入只会让绘制失效而不会触发重组。
 */
internal class VaporLogoMotion(initial: VaporLogoPreset) {
    val cur = LiveParams().apply { set(initial) }
    private val from = LiveParams().apply { set(initial) }
    private val to = LiveParams().apply { set(initial) }
    private var currentId = initial.id
    private var transition = 1f
    private var transitionSeconds = TRANSITION_SECONDS

    var spinPhase by mutableFloatStateOf(0f)
    var rotPhase by mutableFloatStateOf(0f)
    var ballPhase by mutableFloatStateOf((PI / 2.0).toFloat()) // 与 studio 一致：圆球从正中出发
    var breathPhase by mutableFloatStateOf(0f)
    var eyePhase by mutableFloatStateOf(0f)
    var innerPhase by mutableFloatStateOf((PI / 2.0).toFloat())
    var look by mutableFloatStateOf(0f)
    private var lookVelocity = 0f
    private var resting = false

    // ---- 玩具交互层：只有「摸摸 Vapor」会写入；聊天页的 VaporLogo 保持中性值，行为完全不变 ----

    /** 拖云朵 / 松手惯性叠加的旋转角（度）。 */
    var spinExtraDeg by mutableFloatStateOf(0f)
    private var spinVelocity = 0f

    /** 手指按住云朵时暂停自动自转，松手后恢复。 */
    var spinHeld = false

    /** 拖眼睛时眼睛看向的手指位置（-1.08..1.08）；null 表示回到圆球自动跟随。 */
    var lookOverride by mutableStateOf<Float?>(null)

    /** 戳一下的压扁冲量（阻尼弹簧回到 0，允许略微过冲成「弹高」）；只由戳一下触发，随机眨眼不压扁云朵。 */
    var squash by mutableFloatStateOf(0f)
    private var squashVelocity = 0f

    /** 眨眼（戳一下 / 随机眨眼）的当前闭合量 0..1；由 [blinkClock] 按 [blinkStyle] 的包络驱动。 */
    var blinkAmount by mutableFloatStateOf(0f)
    private var blinkClock = BLINK_SECONDS
    private var blinkStyle = BlinkStyle.Smooth

    /** 戳一下 / 随机眨眼的左右轻晃（度，阻尼弹簧回到 0）。 */
    var wobbleDeg by mutableFloatStateOf(0f)
    private var wobbleVelocity = 0f
    private var wobbleSign = 1f

    /** 随机眨眼节拍：每 6–15 秒慢眨一次 + 轻微歪头（不改云朵大小），可能隔 0.42s 连眨两次。 */
    private val bouncyBlink = VaporBouncyBlinkScheduler()

    /** 按住云朵：暂停自动自转并清掉惯性。 */
    fun toyHoldSpin(held: Boolean) {
        spinHeld = held
        if (held) spinVelocity = 0f
    }

    /** 跟手旋转：正的 dx 让云朵顺时针跟手转。 */
    fun toyDragSpin(deltaDeg: Float) {
        if (deltaDeg.isFinite()) spinExtraDeg = wrapDeg(spinExtraDeg + deltaDeg)
    }

    /** 松手惯性（度/秒），按指数摩擦衰减。 */
    fun toyFlingSpin(velocityDegPerSec: Float) {
        if (velocityDegPerSec.isFinite()) spinVelocity = velocityDegPerSec.coerceIn(-2160f, 2160f)
    }

    /** 戳一下：Q 弹压扁 + 眨一下眼 + 左右轻晃。 */
    fun toyPoke() {
        squash = (squash + 0.85f).coerceAtMost(1.3f)
        squashVelocity = 0f
        triggerBlink()
        wobbleSign = -wobbleSign
        wobbleVelocity += 46f * wobbleSign
    }

    /** 只眨一下眼。 */
    fun toyBlink() {
        triggerBlink()
    }

    /** 开始一次眨眼；[style] 决定时长与包络（随机连眨时第一下快、第二下缓出，默认原 0.30s 慢眨）。 */
    private fun triggerBlink(style: BlinkStyle = BlinkStyle.Smooth) {
        blinkClock = 0f
        blinkStyle = style
    }

    /**
     * 玩具页滑条实时改参：同一个预设 id 下只更新目标值，并走一段短过渡（约 140ms），
     * 不走预设切换的 650ms 长插值，拖滑条才跟手。
     */
    fun toyRetarget(target: VaporLogoPreset) {
        if (target.id != currentId) return
        from.assign(cur)
        to.set(target)
        transition = 0f
        transitionSeconds = 0.14f
    }

    /**
     * 暂停播放时把姿态归位成静止的标准姿态（AFK 预设、0 相位），而不是停在动画中途的姿势；
     * 之后恢复播放时会从静止姿态平滑过渡回目标状态。已静止时直接返回，不重复写状态。
     */
    fun snapToRest() {
        if (resting) return
        resting = true
        currentId = PresetAfk.id
        from.set(PresetAfk)
        to.set(PresetAfk)
        cur.set(PresetAfk)
        transition = 1f
        transitionSeconds = TRANSITION_SECONDS
        spinPhase = 0f
        rotPhase = 0f
        ballPhase = (PI / 2.0).toFloat()
        breathPhase = 0f
        eyePhase = 0f
        innerPhase = 0f
        look = 0f
        lookVelocity = 0f
        spinExtraDeg = 0f
        spinVelocity = 0f
        spinHeld = false
        lookOverride = null
        squash = 0f
        squashVelocity = 0f
        blinkClock = BLINK_SECONDS
        blinkStyle = BlinkStyle.Smooth
        blinkAmount = 0f
        wobbleDeg = 0f
        wobbleVelocity = 0f
        bouncyBlink.reset()
    }

    fun step(dt: Float, target: VaporLogoPreset) {
        resting = false
        if (target.id != currentId) {
            currentId = target.id
            from.assign(cur)
            to.set(target)
            transition = 0f
            transitionSeconds = TRANSITION_SECONDS
        }
        val clamped = dt.coerceIn(0f, 0.05f)
        if (clamped <= 0f) return
        if (transition < 1f) {
            transition = (transition + clamped / transitionSeconds).coerceAtMost(1f)
            // smootherstep：起止都无速度突变
            val x = transition
            val u = x * x * x * (x * (x * 6f - 15f) + 10f)
            cur.lerp(from, to, u)
        }
        val p = cur
        if (!spinHeld) {
            spinPhase = wrap(spinPhase + TAU / p.cloudSpinPeriod.coerceAtLeast(0.1f) * p.cloudSpinDir * p.cloudSpinOn.coerceIn(0f, 1f) * clamped)
        }
        rotPhase = wrap(rotPhase + TAU / p.rotPeriod.coerceAtLeast(0.1f) * clamped)
        ballPhase = wrap(ballPhase + TAU / p.ballPeriod.coerceAtLeast(0.1f) * p.ballOn.coerceIn(0f, 1f) * clamped)
        breathPhase = wrap(breathPhase + p.breatheRate / 60f * TAU * p.breatheOn.coerceIn(0f, 1f) * clamped)
        eyePhase = wrap(eyePhase + p.eyeShrinkRate / 60f * TAU * p.eyeShrinkOn.coerceIn(0f, 1f) * clamped)
        innerPhase = wrap(innerPhase + p.innerRate / 60f * TAU * p.innerAnimOn.coerceIn(0f, 1f) * clamped)

        // 眼球跟随下方跑道圆球：弹簧积分与 studio tick() 相同。拖眼睛时改用手指位置作为目标。
        val ballX = CX - ORBIT_A + 2f * ORBIT_A * wave(p, ballPhase)
        val rotOn = p.rotOn.coerceIn(0f, 1f)
        val override = lookOverride
        val want = if (override != null) {
            override.coerceIn(-1.08f, 1.08f)
        } else {
            ((ballX - CX) / ORBIT_A).coerceIn(-1f, 1f) * p.eyeGain * rotOn
        }
        val acc = 170f * (want - look) - 23f * lookVelocity
        lookVelocity += acc * clamped
        look = (look + lookVelocity * clamped).coerceIn(-1.08f, 1.08f)

        // ---- 玩具交互层积分（中性值时零开销）----
        if (!spinHeld && spinVelocity != 0f) {
            spinExtraDeg = wrapDeg(spinExtraDeg + spinVelocity * clamped)
            spinVelocity *= kotlin.math.exp(-2.6f * clamped)
            if (abs(spinVelocity) < 4f) spinVelocity = 0f
        }
        if (squash != 0f || squashVelocity != 0f) {
            squashVelocity += (-360f * squash - 16f * squashVelocity) * clamped
            squash += squashVelocity * clamped
            if (abs(squash) < 0.002f && abs(squashVelocity) < 0.02f) {
                squash = 0f
                squashVelocity = 0f
            }
        }
        if (wobbleDeg != 0f || wobbleVelocity != 0f) {
            wobbleVelocity += (-300f * wobbleDeg - 13f * wobbleVelocity) * clamped
            wobbleDeg += wobbleVelocity * clamped
            if (abs(wobbleDeg) < 0.01f && abs(wobbleVelocity) < 0.1f) {
                wobbleDeg = 0f
                wobbleVelocity = 0f
            }
        }
        val blinkDur = blinkStyle.durationSeconds
        if (blinkClock < blinkDur) {
            blinkClock = (blinkClock + clamped).coerceAtMost(blinkDur)
            blinkAmount = if (blinkClock >= blinkDur) 0f else blinkStyle.envelope(blinkClock / blinkDur)
        }
        // 随机眨眼：每 6–15 秒一次（单独慢眨，或连眨两下：第一下快、第二下缓出）+ 轻微歪头（不动云朵大小）。
        for (style in bouncyBlink.advance(clamped)) bouncyBlinkPulse(style)
    }

    /** 一次随机眨眼：按 [style] 眨眼 + 轻微左右晃；不写 [squash]，云朵大小保持原样。 */
    private fun bouncyBlinkPulse(style: BlinkStyle) {
        triggerBlink(style)
        wobbleSign = -wobbleSign
        wobbleVelocity += 26f * wobbleSign
    }

    internal companion object {
        /** 一次完整慢眨的时长（秒）：闭合一半、睁开一半，避免原来 0.125s 一闪而过看不清。 */
        const val BLINK_SECONDS = 0.30f
    }
}

/** 把角度差收拢到 [-180, 180)，避免长时间拖动 / 惯性累积成大数（三角函数下视觉等价）。 */
private fun wrapDeg(deg: Float): Float {
    var v = deg % 360f
    if (v >= 180f) v -= 360f
    if (v < -180f) v += 360f
    return v
}

private fun wrap(phase: Float): Float {
    var v = phase % TAU
    if (v < 0f) v += TAU
    return v
}

private fun rad(deg: Float): Float = deg * (PI / 180.0).toFloat()

private fun bezCoord(t: Float, a: Float, b: Float): Float {
    val mt = 1f - t
    return 3f * mt * mt * t * a + 3f * mt * t * t * b + t * t * t
}

/** 在 [0,1] 上的三次贝塞尔缓动（控制点来自当前预设插值后的 ease）。 */
private fun ease(p: LiveParams, x: Float): Float {
    val target = x.coerceIn(0f, 1f)
    var lo = 0f
    var hi = 1f
    var t = target
    repeat(20) {
        t = (lo + hi) / 2f
        if (bezCoord(t, p.e0, p.e2) < target) lo = t else hi = t
    }
    return bezCoord(t, p.e1, p.e3).coerceIn(0f, 1f)
}

/** 缓入缓出的 0→1→0 波形。 */
private fun wave(p: LiveParams, phase: Float): Float {
    var u = phase / TAU
    u -= floor(u)
    return if (u < 0.5f) ease(p, u * 2f) else ease(p, 2f * (1f - u))
}

// 轨道安全上限缓存（key = kKey|tiltKey|bendKey），与 studio 一致。
private val orbitCapCache = HashMap<Int, Float>()

/**
 * U 型轨道最大安全幅度倍数：对整条轨道取样（含眼球轮廓采样点），保证任何一帧都不越出云朵。
 * 逐行移植自 studio 的 orbitMaxScale()。
 */
private fun orbitMaxScale(kRaw: Float, tiltRaw: Float, bendRaw: Float): Float {
    val kKey = (kRaw.coerceIn(0f, 1f) * 100f).roundToInt()
    val tiltKey = tiltRaw.coerceIn(0f, 90f).roundToInt()
    val bendKey = bendRaw.coerceIn(0f, 200f).roundToInt()
    val key = (kKey shl 20) or (tiltKey shl 10) or bendKey
    orbitCapCache[key]?.let { return it }

    val g0 = geom(kKey / 100f)
    val circles = FloatArray(21)
    var circleCount = 0
    if (g0.core > 0f) {
        circles[0] = CX; circles[1] = CY; circles[2] = g0.core
        circleCount = 1
    }
    for (i in 0 until 6) {
        val a = rad(-90f + BASE_ANGLE + i * 60f)
        circles[circleCount * 3] = CX + g0.d * cos(a)
        circles[circleCount * 3 + 1] = CY + g0.d * sin(a)
        circles[circleCount * 3 + 2] = g0.r
        circleCount++
    }
    val th = rad(tiltKey.toFloat())
    val vx = cos(th)
    val vy = sin(th)
    val ux = -sin(th)
    val uy = cos(th)
    val margin = 0.2f

    fun fits(g: Float): Boolean {
        val a = ORBIT_A * g
        val b = bendKey * g
        for (si in 0..10) {
            val s = si / 10f
            val lateral = a * (cos(PI.toFloat() * s) - 1f)
            val drop = b * sin(PI.toFloat() * s)
            val osx = lateral * vx + drop * ux
            val osy = lateral * vy + drop * uy
            val scLeft = 1f - EYE_SWAP * s
            val scRight = 1f + EYE_SWAP * s
            for (e in 0..1) {
                val c = if (e == 0) EYE1_CX else EYE2_CX
                val cy = if (e == 0) EYE1_CY else EYE2_CY
                val sc = if (e == 0) scLeft else scRight
                val pts = if (e == 0) CapEye1 else CapEye2
                var pi = 0
                while (pi < pts.size) {
                    val ex = c + (pts[pi] - c) * sc + osx
                    val ey = cy + (pts[pi + 1] - cy) * sc + osy
                    var inside = false
                    for (ci in 0 until circleCount) {
                        val ddx = ex - circles[ci * 3]
                        val ddy = ey - circles[ci * 3 + 1]
                        val rr = circles[ci * 3 + 2] - margin
                        if (ddx * ddx + ddy * ddy <= rr * rr) {
                            inside = true
                            break
                        }
                    }
                    if (!inside) return false
                    pi += 2
                }
            }
        }
        return true
    }

    var res = 0f
    if (fits(0f)) {
        val hiLimit = 2.5f
        if (fits(hiLimit)) {
            res = hiLimit
        } else {
            var lo = 0f
            var hi = hiLimit
            repeat(8) {
                val mid = (lo + hi) / 2f
                if (fits(mid)) lo = mid else hi = mid
            }
            res = lo
        }
    }
    if (orbitCapCache.size > 1500) orbitCapCache.clear()
    orbitCapCache[key] = res
    return res
}

internal fun DrawScope.drawVaporLogo(
    motion: VaporLogoMotion,
    tint: Color,
    gaze: Offset = Offset.Zero,
    cloudSpinDeg: Float? = null,
    eyeCounterRotateDeg: Float = 0f,
    showEyes: Boolean = true,
) {
    // 无底板：只画云朵，眼睛用 Clear 挖成真透明，透出页面底色 / 壁纸。
    // 云朵永远不半透明：忽略 tint 带的 alpha（注释墨色 / 弱化态只影响色相，云朵本体一律实心）。
    val cloudInk = tint.copy(alpha = 1f)
    val p = motion.cur
    val side = min(size.width, size.height)
    // 画面按云朵外接圆裁边放大（留 3% 边距）；宠物头饰是独立叠层（VaporPetOverlay），不影响云朵大小。
    val viewScale = side * FIT_RATIO / (2f * CLOUD_R)

    // 当前内半径：innerRatio ± innerAmp 的缓动波动（innerAnim 权重平滑归零时波动也归零）
    val innerWave = wave(p, motion.innerPhase)
    val k = (p.innerRatio + p.innerAmp * p.innerAnimOn.coerceIn(0f, 1f) * (2f * innerWave - 1f)).coerceIn(0f, 1f)
    val g0 = geom(k)

    // 云朵呼吸缩放（scale × (1 - breatheAmp × 呼吸波)）；玩具层再叠加戳一下的压扁 / 回弹（随机眨眼不参与缩放）
    val breath = if (p.breatheOn > 0f) p.breatheOn.coerceIn(0f, 1f) * wave(p, motion.breathPhase) else 0f
    val toySquash = (1f - 0.085f * motion.squash).coerceIn(0.86f, 1.16f)
    val groupScale = p.scale * (1f - p.breatheAmp * breath) * toySquash
    val cloudSpin = cloudSpinDeg
        ?: (motion.spinPhase * 180f / PI.toFloat() + motion.spinExtraDeg + motion.wobbleDeg)
    val rotDeg = BASE_ANGLE + cloudSpin

    // 眼睛轨道：s 为旋转进度 0→1→0，沿倾斜 U 型曲线移动；AFK（rotAuto=false）时 s 平滑归 0。
    val rotProgress = (wave(p, motion.rotPhase) * p.rotOn.coerceIn(0f, 1f)).coerceIn(0f, 1f)
    val s = rotProgress
    val cap = orbitMaxScale(k, p.orbitTilt, p.orbitBend)
    val g = min(p.rotAmp.coerceAtLeast(0f), cap)
    val a = ORBIT_A * g
    val b = p.orbitBend * g
    val tilt = rad(p.orbitTilt)
    val vx = cos(tilt)
    val vy = sin(tilt)
    val ux = -sin(tilt)
    val uy = cos(tilt)
    val lateral = a * (cos(PI.toFloat() * s) - 1f)
    val drop = b * sin(PI.toFloat() * s)
    val osx = lateral * vx + drop * ux
    val osy = lateral * vy + drop * uy

    // 眼球收缩 + 左右大小随旋转进度互换（±5%），这两项是等比缩放。
    val eyeShrinkWave = if (p.eyeShrinkOn > 0f) p.eyeShrinkOn.coerceIn(0f, 1f) * wave(p, motion.eyePhase) else 0f
    val eyeScale = 1f - p.eyeShrinkAmp * eyeShrinkWave
    val leftScale = eyeScale * (1f - EYE_SWAP * s)
    val rightScale = eyeScale * (1f + EYE_SWAP * s)
    // 眨眼只压眼球自身局部 y 轴（竖直方向）：满闭压到 20%，眼球宽度（局部 x）不变（不做整只眼睛的等比缩放）。
    val blinkAxisScale = 1f - 0.8f * motion.blinkAmount.coerceIn(0f, 1f)
    val eyeDx1 = osx + motion.look * 24f + gaze.x
    val eyeDx2 = osx + motion.look * 18f + gaze.x
    val eyeDy = osy + gaze.y

    withTransform({
        translate(size.width / 2f, size.height / 2f)
        scale(viewScale, viewScale, pivot = Offset.Zero)
        translate(-CX, -CY)
        scale(groupScale, groupScale, pivot = Offset(CX, CY))
    }) {
        // 6 个气泡圆 + 中心补白 = 云朵（始终实心，不用半透明 tint）
        for (i in 0 until 6) {
            val ang = rad(-90f + rotDeg + i * 60f)
            drawCircle(
                color = cloudInk,
                radius = g0.r,
                center = Offset(CX + g0.d * cos(ang), CY + g0.d * sin(ang)),
            )
        }
        if (g0.core > 0f) {
            drawCircle(color = cloudInk, radius = g0.core, center = Offset(CX, CY))
        }

        if (showEyes) {
            // 外部整层旋转时反向补偿眼球：眼睛留在原地保持正立，只有外圈云朵在转。
            val eyePivot = Offset(
                (EYE1_CX + EYE2_CX) / 2f + gaze.x,
                (EYE1_CY + EYE2_CY) / 2f + gaze.y,
            )
            withTransform({ rotate(eyeCounterRotateDeg, eyePivot) }) {
                // 每只眼睛先转回自身局部坐标系（x 为水平宽度、y 为竖直），只沿眼球局部 y 轴按 blinkAxisScale 压扁，再转回去：
                // 眨眼是眼球局部 y 轴（竖直）缩到 20%，不是全局轴，也不是整只眼睛的等比缩放。
                withTransform({
                    translate(eyeDx1, eyeDy)
                    rotate(EYE_LOCAL_ROT_DEG, Offset(EYE1_CX, EYE1_CY))
                    scale(leftScale, leftScale * blinkAxisScale, pivot = Offset(EYE1_CX, EYE1_CY))
                    rotate(-EYE_LOCAL_ROT_DEG, Offset(EYE1_CX, EYE1_CY))
                }) {
                    drawPath(Eye1Path, Color.Black, blendMode = BlendMode.Clear)
                }
                withTransform({
                    translate(eyeDx2, eyeDy)
                    rotate(EYE_LOCAL_ROT_DEG, Offset(EYE2_CX, EYE2_CY))
                    scale(rightScale, rightScale * blinkAxisScale, pivot = Offset(EYE2_CX, EYE2_CY))
                    rotate(-EYE_LOCAL_ROT_DEG, Offset(EYE2_CX, EYE2_CY))
                }) {
                    drawPath(Eye2Path, Color.Black, blendMode = BlendMode.Clear)
                }
            }
        }
    }
}