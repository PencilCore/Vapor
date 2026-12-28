// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/** 聊天正文基准字号（sp）：行距设置按「正文行高 sp ÷ 该字号」换算成统一比例，套到所有聊天文字上。 */
const val CHAT_BASE_FONT_SP = 16f

/** 默认聊天正文行高（sp）：29sp ≈ 1.81 倍，介于紧凑与宽松之间。 */
const val DEFAULT_CHAT_LINE_HEIGHT_SP = 29f

/** 聊天正文行高可调范围（sp），滑杆按 0.5sp 步进。 */
const val MIN_CHAT_LINE_HEIGHT_SP = 24f
const val MAX_CHAT_LINE_HEIGHT_SP = 36f

/** 行高归一到 0.5sp 步进并夹在可调范围内；非法值回落到默认值。 */
fun normalizeChatLineHeight(value: Float): Float =
    if (!value.isFinite()) {
        DEFAULT_CHAT_LINE_HEIGHT_SP
    } else {
        ((value * 2f).roundToInt() / 2f).coerceIn(MIN_CHAT_LINE_HEIGHT_SP, MAX_CHAT_LINE_HEIGHT_SP)
    }

/** 行高档位文案：只用于设置项摘要与预览，实际行高以滑杆数值为准。 */
fun chatLineHeightLabel(value: Float): String = when {
    value <= 27.5f -> "紧凑"
    value <= 28.5f -> "偏紧"
    value <= 29.5f -> "标准"
    value <= 31.0f -> "宽松"
    else -> "舒展"
}

/** 29.0 → "29sp"，28.5 → "28.5sp"。 */
fun formatChatLineHeight(value: Float): String =
    (if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()) + "sp"

/** 界面缩放：整体缩放 dp（所有界面元素与文字一起缩放）；1f = 标准（100%）。 */
const val DEFAULT_UI_SCALE = 1f
const val MIN_UI_SCALE = 0.8f
const val MAX_UI_SCALE = 1.3f

/** 界面缩放的显示基准：设置里的 100% 实际按 0.9975 倍密度渲染，即上一版 105% 的观感作为新的 100% 基准（0.95 × 1.05）。 */
const val UI_SCALE_BASELINE = 0.9975f

/** 上一版（v1）的密度基准：那一版的 100% 按 0.95 倍渲染（即最初 95% 的观感）。 */
private const val UI_SCALE_BASELINE_V1 = 0.95f

/** 本次换基准的比例：上一版的 105% 档 = 本版 100%。 */
const val UI_SCALE_REBASE_V1_TO_V2 = 1.05f

/** 字体大小：只缩放文字（sp），不影响按钮与间距；1f = 标准。 */
const val DEFAULT_FONT_SCALE = 1f
const val MIN_FONT_SCALE = 0.85f
const val MAX_FONT_SCALE = 1.4f

/** 缩放滑杆步进：5%（0.05 倍）。 */
const val DISPLAY_SCALE_STEP = 0.05f

/** 归一到 0.05 步进并夹在可调范围内；非法值回落到默认值。 */
private fun normalizeScale(value: Float, min: Float, max: Float, default: Float): Float {
    if (!value.isFinite()) return default
    // 按「总步数」取整再除回去，避免 0.05 累加的浮点误差让档位与预设值对不上。
    val steps = (1f / DISPLAY_SCALE_STEP).roundToInt().coerceAtLeast(1)
    return ((value * steps).roundToInt() / steps.toFloat()).coerceIn(min, max)
}

fun normalizeUiScale(value: Float): Float = normalizeScale(value, MIN_UI_SCALE, MAX_UI_SCALE, DEFAULT_UI_SCALE)

/** 设置值（100% = 1.0）换算为实际叠加到系统密度上的倍率：本版 100% = 上一版 105%。 */
fun effectiveUiScale(uiScale: Float): Float = normalizeUiScale(uiScale) * UI_SCALE_BASELINE

/** 上一版（v1）存档的界面缩放换算到本版基准：上一版 105% → 本版 100%，其余档位按比例对齐到 5% 步进。 */
fun rebaseUiScaleFromV1(previous: Float): Float =
    normalizeUiScale(normalizeUiScale(previous) / UI_SCALE_REBASE_V1_TO_V2)

/** 最初版（界面缩放直接按存档倍率渲染）的存档换算到本版基准：先 95% → v1 100%，再 105% → 本版 100%。 */
fun rebaseUiScaleFromV0(legacy: Float): Float =
    rebaseUiScaleFromV1(normalizeUiScale(normalizeUiScale(legacy) / UI_SCALE_BASELINE_V1))

fun normalizeFontScale(value: Float): Float = normalizeScale(value, MIN_FONT_SCALE, MAX_FONT_SCALE, DEFAULT_FONT_SCALE)

/** 1.0 → "100%"，1.15 → "115%"。 */
fun formatScalePercent(value: Float): String = "${(value * 100f).roundToInt()}%"

/** 壁纸模糊上限（dp）：滑杆 0–100% 线性映射到这个半径。 */
const val MAX_WALLPAPER_BLUR_DP = 36f

/** 壁纸模糊模式：固定（所有页面同一个模糊）/ 最小最大（主界面用最小模糊，聊天页用最大模糊）。 */
enum class WallpaperBlurMode(val persistedValue: String, val label: String) {
    FIXED("fixed", "固定"),
    RANGE("range", "最小–最大");

    companion object {
        fun fromPersistedValue(value: String?): WallpaperBlurMode =
            entries.firstOrNull { it.persistedValue == value } ?: FIXED
    }
}

/** 最小–最大模式里「最大模糊」的默认值（0–100%）：主界面 0%、聊天页 50%。 */
const val DEFAULT_WALLPAPER_BLUR_MAX = 0.5f

/** 壁纸开启后页面底色的最低不透明度：0% 可完全透出壁纸（透明度 0–100% 对应底色不透明度 100%–0%）。 */
const val MIN_WALLPAPER_SURFACE_ALPHA = 0f

/** 配色方案版本：2 起改为深灰画布 + 蓝色默认主色，旧版持久化的强调色升级时重置为默认蓝色。 */
const val CURRENT_PALETTE_VERSION = 2

/** 深浅模式独立背景版本：1 起深色 / 浅色各存一套背景，旧存档首次加载时把原共享背景同时复制给两套。 */
const val CURRENT_BACKGROUND_SPLIT_VERSION = 1

/** 选择壁纸时的默认透明度：让新图一上手就能看见，而不是被纯色底挡住。 */
const val DEFAULT_WALLPAPER_TRANSPARENCY = 0.35f

/** 动态渐变流速倍率：1× 走 twallpaper 默认节奏（30fps 下 90 步换一次相位，约 3 秒）。 */
const val DEFAULT_GRADIENT_SPEED = 1f
const val MIN_GRADIENT_SPEED = 0.25f
const val MAX_GRADIENT_SPEED = 3f

/** 自定义渐变最多 4 种颜色（与 twallpaper 的 colors 上限一致）。 */
const val MAX_GRADIENT_COLORS = 4

/** 单相位步数下限/上限：保证 3× 时仍有可感知的过渡、0.25× 时一圈不超过 6 分钟。 */
private const val MIN_GRADIENT_TAILS = 15
private const val MAX_GRADIENT_TAILS = 360

fun normalizeGradientSpeed(value: Float): Float =
    if (!value.isFinite()) DEFAULT_GRADIENT_SPEED else value.coerceIn(MIN_GRADIENT_SPEED, MAX_GRADIENT_SPEED)

/** accentColor 取该值表示自定义强调色（颜色值存于 [AppearanceSettings.accentCustom]）。 */
const val ACCENT_CUSTOM = "custom"

/** accentColor 取该值表示自动强调色：始终跟随当前背景（动态渐变或壁纸图片）实时取色。 */
const val ACCENT_AUTO = "auto"

/** 自定义强调色的初始值（首次点「自定义」时色盘打开的颜色）：取 Logo 蓝（design/VAPOR.svg 的 rgb(0,176,255)）。 */
const val DEFAULT_CUSTOM_ACCENT = "#00B0FF"

/** 强调色来源：预设色板 / 自定义色盘取色 / 自动跟随背景。 */
enum class AccentMode { PRESET, CUSTOM, AUTO }

/** 明暗主题模式：固定深色 / 固定浅色 / 跟随系统深浅色。 */
enum class ThemeMode(val persistedValue: String, val label: String) {
    DARK("dark", "深色"),
    LIGHT("light", "浅色"),
    SYSTEM("system", "跟随系统");

    companion object {
        fun fromPersistedValue(value: String?): ThemeMode =
            entries.firstOrNull { it.persistedValue == value } ?: DARK
    }
}

/**
 * 思考过程（聊天里的工作过程）默认展开方式：
 * - [COLLAPSED] 全折叠：始终收起，点一下摘要行才展开；
 * - [WHILE_THINKING] 思考时显示：思考时自动展开，工具调用 / 等待阶段保持展开；
 *   模型还在流式写的文字尚未定性（可能是阶段正文），先留在工作过程里，确认是最终回答后立刻收起；
 * - [STAGE_ONLY] 仅显示阶段文本：流式期间只在有阶段文本可看时自动展开，自动展开区只显示模型中途输出的阶段正文，
 *   思考块与工具调用全部隐藏；确认是最终回答后立刻收起；没有阶段文本时不自动展开，但仍可手动展开查看思考过程 / 工具调用；
 * - [EXPANDED] 全显示：始终展开（默认，与旧版行为一致）。
 * 任一档位下用户手动展开 / 收起后，以手动选择为准，直到切换档位。
 */
enum class ThinkingDisplay(val persistedValue: String, val label: String) {
    COLLAPSED("collapsed", "全折叠"),
    WHILE_THINKING("while_thinking", "思考时显示"),
    STAGE_ONLY("stage_only", "仅显示阶段文本"),
    EXPANDED("expanded", "全显示");

    companion object {
        fun fromPersistedValue(value: String?): ThinkingDisplay =
            entries.firstOrNull { it.persistedValue == value } ?: EXPANDED
    }
}

/**
 * 主题强调色：深色模式直接使用预设色，浅色模式会压暗到浅底可读的墨色（见 [themeAccentFor]）。
 * 彩色预设按莫兰迪配色（低饱和、灰调柔和）取值：青 #6E9C97、绿 #85A283、黄 #C9B071、橙 #C99470、
 * 红 #B5736B、粉 #C7959B、紫 #9C8BA8；蓝色预设（也是默认主色）只取 Logo 蓝 #00B0FF
 * （design/VAPOR.svg 的 rgb(0,176,255)）。
 */
enum class AccentColor(val persistedValue: String, val argb: Long, val label: String) {
    WHITE("white", 0xFFFCFCFC, "白色"),
    BLUE("blue", 0xFF00B0FF, "蓝色"),
    TEAL("teal", 0xFF6E9C97, "青色"),
    GREEN("green", 0xFF85A283, "绿色"),
    YELLOW("yellow", 0xFFC9B071, "黄色"),
    ORANGE("orange", 0xFFC99470, "橙色"),
    RED("red", 0xFFB5736B, "红色"),
    PINK("pink", 0xFFC7959B, "粉色"),
    PURPLE("purple", 0xFF9C8BA8, "紫色");

    val color: Color get() = Color(argb)

    /** 浅色强调色（如默认白色）上的前景要用深色，保证对比度。 */
    val isLight: Boolean get() = color.luminance() > 0.5f

    companion object {
        fun fromPersistedValue(value: String?): AccentColor =
            entries.firstOrNull { it.persistedValue == value } ?: BLUE
    }
}

/** 预设强调色在界面上的显示名：浅色模式下「白色」呈现为默认蓝，改叫「默认」。 */
fun accentLabelFor(preset: AccentColor, isLight: Boolean): String =
    if (isLight && preset == AccentColor.WHITE) "默认" else preset.label

/** 纯色背景预设：持久化存颜色本身（"#RRGGBB"），名称只用于设置页展示。 */
enum class SolidBackground(val hex: String, val label: String) {
    INK("#111111", "墨黑"),
    GRAPHITE("#1C1C1E", "石墨"),
    MIDNIGHT("#0B1B30", "午夜蓝"),
    PINE("#0F2420", "松林"),
    PLUM("#1C1530", "暗紫"),
    COCOA("#2A211A", "暖褐"),
    MIST("#F5F5F3", "雾白"),
    WHITE("#FFFFFF", "纯白"),
    CLOUD("#EAF2FB", "云蓝"),
    MINT("#E8F5EE", "薄荷"),
    BLUSH("#FBEEF2", "樱粉"),
    CREAM("#FBF3E3", "奶油");

    companion object {
        /** 设置页纯色预设的排布：每行 3 个。 */
        val rows: List<List<SolidBackground>> = entries.toList().chunked(3)

        fun fromHex(hex: String?): SolidBackground? {
            if (hex == null) return null
            val normalized = normalizeGradientHex(hex) ?: return null
            return entries.firstOrNull { it.hex == normalized }
        }
    }
}

/** 纯色背景的颜色（0xRRGGBB）；hex 非法时回落到中灰，保证渲染不崩。 */
fun solidBackgroundColorOf(hex: String): Color = Color(0xFF000000L or parseHexRgb(hex).toLong())

fun normalizeUnitFraction(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

/**
 * 某一套深浅模式下的完整背景配置（图片 / 动态渐变 / 纯色、模糊与底色透明度）。
 * [AppearanceSettings] 分别保存深色与浅色两套（见 [AppearanceSettings.background]）；
 * 同结构的 [PersonaBackground] 会把两套一起序列化成人格专属背景（见 PersonaBackgrounds.kt）。
 */
@Serializable
data class AppearanceBackground(
    val wallpaperPath: String? = null,
    val gradientWallpaper: String? = null,
    val gradientColors: List<String> = emptyList(),
    val gradientSpeed: Float = DEFAULT_GRADIENT_SPEED,
    val solidBackgroundColor: String? = null,
    val wallpaperBlur: Float = 0f,
    val wallpaperBlurMode: String = WallpaperBlurMode.FIXED.persistedValue,
    val wallpaperBlurMin: Float = 0f,
    val wallpaperBlurMax: Float = DEFAULT_WALLPAPER_BLUR_MAX,
    val wallpaperTransparency: Float = 0f,
) {
    /** 规范化后的纯色背景颜色（"#RRGGBB"）；未启用纯色背景时为 null。 */
    val solidColorHex: String?
        get() = solidBackgroundColor?.let(::normalizeGradientHex)

    /** 纯色背景颜色（0xRRGGBB）；未启用纯色背景时为 null。 */
    val solidColorArgb: Int?
        get() = solidColorHex?.let(::parseGradientHexOrNull)

    val hasSolidBackground: Boolean
        get() = solidColorArgb != null

    /** 设置页/工具摘要里显示的纯色背景名称：命中预设显示预设名，否则「自定义」。 */
    val solidBackgroundLabel: String
        get() = solidBackgroundColor?.let { SolidBackground.fromHex(it)?.label } ?: if (hasSolidBackground) "自定义" else ""

    val gradient: GradientWallpaper? get() = GradientWallpaper.fromId(gradientWallpaper)

    val isCustomGradient: Boolean
        get() = gradientWallpaper?.trim()?.lowercase() == CUSTOM_GRADIENT_ID

    /** 规范化后的自定义配色（"#RRGGBB"，1–4 个，非法项已剔除）。 */
    val customGradientColors: List<String>
        get() = gradientColors.mapNotNull(::normalizeGradientHex).take(MAX_GRADIENT_COLORS)

    /** 当前生效的动态渐变配色（0xRRGGBB 列表）：预设配色或自定义配色；没选渐变时为 null。 */
    val gradientPalette: List<Int>?
        get() {
            val preset = gradient
            if (preset != null) return preset.rgbColors
            if (!isCustomGradient) return null
            return customGradientColors.mapNotNull(::parseGradientHexOrNull).takeIf { it.isNotEmpty() }
        }

    val hasGradientWallpaper: Boolean get() = gradientPalette != null

    /** 设置页/工具摘要里显示的渐变名称。 */
    val gradientLabel: String
        get() = gradient?.label ?: if (hasGradientWallpaper) "自定义" else ""

    /** 当前流速下每个相位需要的帧数：倍率越高步数越少（默认 1× = 90 步）。 */
    fun gradientTails(): Int =
        (TwallpaperRenderer.DEFAULT_TAILS / normalizeGradientSpeed(gradientSpeed))
            .roundToInt()
            .coerceIn(MIN_GRADIENT_TAILS, MAX_GRADIENT_TAILS)

    val hasImageWallpaper: Boolean get() = !wallpaperPath.isNullOrBlank()

    /** 是否设置了任意背景（图片 / 动态渐变 / 纯色）。 */
    val hasWallpaper: Boolean
        get() = hasImageWallpaper || hasGradientWallpaper || hasSolidBackground

    val blurMode: WallpaperBlurMode
        get() = WallpaperBlurMode.fromPersistedValue(wallpaperBlurMode)

    /** 是否为「最小–最大」模糊模式（主界面用最小模糊、聊天页用最大模糊）。 */
    val isRangeWallpaperBlur: Boolean
        get() = blurMode == WallpaperBlurMode.RANGE

    /** 固定模式下的壁纸模糊半径（dp）。 */
    fun wallpaperBlurDp(): Float = normalizeUnitFraction(wallpaperBlur) * MAX_WALLPAPER_BLUR_DP

    /**
     * 指定页面实际使用的壁纸模糊半径（dp）：
     * 固定模式下所有页面都是同一个 [wallpaperBlur]；最小–最大模式下主界面（会话列表）取最小、聊天页面取最大。
     */
    fun wallpaperBlurDp(onMainScreen: Boolean): Float = when (blurMode) {
        WallpaperBlurMode.FIXED -> wallpaperBlurDp()
        WallpaperBlurMode.RANGE ->
            normalizeUnitFraction(if (onMainScreen) wallpaperBlurMin else wallpaperBlurMax) * MAX_WALLPAPER_BLUR_DP
    }

    /** 设置摘要 / 工具输出用的模糊描述：固定 → "模糊 X%"；最小–最大 → "主界面 X% / 聊天页 Y%"。 */
    fun wallpaperBlurSummary(): String = when (blurMode) {
        WallpaperBlurMode.FIXED -> "模糊 ${(normalizeUnitFraction(wallpaperBlur) * 100).roundToInt()}%"
        WallpaperBlurMode.RANGE ->
            "最小–最大模糊（主界面 ${(normalizeUnitFraction(wallpaperBlurMin) * 100).roundToInt()}% / " +
                "聊天页 ${(normalizeUnitFraction(wallpaperBlurMax) * 100).roundToInt()}%）"
    }

    /**
     * 页面底色不透明度：无图片 / 渐变背景时为 1；有壁纸时随透明度线性降到
     * [MIN_WALLPAPER_SURFACE_ALPHA]（0% 表示可完全透出壁纸）。
     */
    fun surfaceAlpha(): Float =
        if (!hasImageWallpaper && !hasGradientWallpaper) {
            // 无背景或纯色背景：画布不透明，纯色底就是最终页面底色。
            1f
        } else {
            1f - (1f - MIN_WALLPAPER_SURFACE_ALPHA) * normalizeUnitFraction(wallpaperTransparency)
        }

    fun normalized(): AppearanceBackground {
        val normalizedColors = gradientColors.mapNotNull(::normalizeGradientHex).take(MAX_GRADIENT_COLORS)
        val rawGradientId = gradientWallpaper?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val normalizedGradientId = when {
            rawGradientId == CUSTOM_GRADIENT_ID && normalizedColors.isNotEmpty() -> CUSTOM_GRADIENT_ID
            else -> GradientWallpaper.fromId(rawGradientId)?.id
        }
        val blurMinRaw = normalizeUnitFraction(wallpaperBlurMin)
        val blurMaxRaw = normalizeUnitFraction(wallpaperBlurMax)
        return copy(
            wallpaperPath = wallpaperPath?.trim()?.takeIf { it.isNotBlank() },
            gradientWallpaper = normalizedGradientId,
            gradientColors = normalizedColors,
            gradientSpeed = normalizeGradientSpeed(gradientSpeed),
            solidBackgroundColor = solidBackgroundColor?.let(::normalizeGradientHex),
            wallpaperBlur = normalizeUnitFraction(wallpaperBlur),
            wallpaperBlurMode = WallpaperBlurMode.fromPersistedValue(wallpaperBlurMode).persistedValue,
            wallpaperBlurMin = minOf(blurMinRaw, blurMaxRaw),
            wallpaperBlurMax = maxOf(blurMinRaw, blurMaxRaw),
            wallpaperTransparency = normalizeUnitFraction(wallpaperTransparency),
        )
    }
}

/** 外观设置：深色 / 浅色 / 跟随系统三种主题模式，可换强调色；深色与浅色分别保存独立背景配置。 */
@Serializable
data class AppearanceSettings(
    /** 主题模式，见 [ThemeMode]；默认深色，兼容旧版存档。 */
    val themeMode: String = ThemeMode.DARK.persistedValue,
    /** 强调色，见 [AccentColor]；默认蓝色。 */
    val accentColor: String = AccentColor.BLUE.persistedValue,
    /** 自定义强调色（"#RRGGBB"），accentColor == [ACCENT_CUSTOM] 时生效。 */
    val accentCustom: String = DEFAULT_CUSTOM_ACCENT,
    /** 已套用的配色方案版本，见 [CURRENT_PALETTE_VERSION]；0 表示旧版存档（缺少该字段）。 */
    val paletteVersion: Int = 0,
    /** 深色模式：已导入到应用私有目录的壁纸路径；为空表示没有静态壁纸。 */
    val wallpaperPath: String? = null,
    /** 深色模式：动态渐变壁纸：预设 id（见 [GradientWallpaper]）或 [CUSTOM_GRADIENT_ID]；非空时优先于静态图片显示。 */
    val gradientWallpaper: String? = null,
    /** 深色模式：自定义动态渐变配色（最多 [MAX_GRADIENT_COLORS] 个 "#RRGGBB"），gradientWallpaper 为 custom 时生效。 */
    val gradientColors: List<String> = emptyList(),
    /** 深色模式：动态渐变流速倍率，0.25×–3×，见 [gradientTails]。 */
    val gradientSpeed: Float = DEFAULT_GRADIENT_SPEED,
    /** 深色模式：纯色背景颜色（"#RRGGBB"）；非空表示当前背景为纯色，优先级在图片 / 渐变之后（三者互斥，设置页切换时会清掉其它项）。 */
    val solidBackgroundColor: String? = null,
    /** 深色模式：壁纸模糊 0–100%，见 [wallpaperBlurDp]；固定模式使用。 */
    val wallpaperBlur: Float = 0f,
    /** 深色模式：壁纸模糊模式，见 [WallpaperBlurMode]；默认固定（与旧版单滑杆一致）。 */
    val wallpaperBlurMode: String = WallpaperBlurMode.FIXED.persistedValue,
    /** 深色模式：最小–最大模式里主界面（会话列表）使用的模糊 0–100%。 */
    val wallpaperBlurMin: Float = 0f,
    /** 深色模式：最小–最大模式里聊天页面使用的模糊 0–100%。 */
    val wallpaperBlurMax: Float = DEFAULT_WALLPAPER_BLUR_MAX,
    /** 深色模式：页面底色透明度 0–100%，见 [AppearanceBackground.surfaceAlpha]。 */
    val wallpaperTransparency: Float = 0f,
    /** 浅色模式：已导入到应用私有目录的壁纸路径；为空表示没有静态壁纸。 */
    val lightWallpaperPath: String? = null,
    /** 浅色模式：动态渐变壁纸预设 id 或 [CUSTOM_GRADIENT_ID]。 */
    val lightGradientWallpaper: String? = null,
    /** 浅色模式：自定义动态渐变配色（最多 4 个 "#RRGGBB"）。 */
    val lightGradientColors: List<String> = emptyList(),
    /** 浅色模式：动态渐变流速倍率，0.25×–3×。 */
    val lightGradientSpeed: Float = DEFAULT_GRADIENT_SPEED,
    /** 浅色模式：纯色背景颜色（"#RRGGBB"）；与其它背景互斥。 */
    val lightSolidBackgroundColor: String? = null,
    /** 浅色模式：壁纸模糊 0–100%，固定模式使用。 */
    val lightWallpaperBlur: Float = 0f,
    /** 浅色模式：壁纸模糊模式，见 [WallpaperBlurMode]。 */
    val lightWallpaperBlurMode: String = WallpaperBlurMode.FIXED.persistedValue,
    /** 浅色模式：最小–最大模式里主界面使用的模糊 0–100%。 */
    val lightWallpaperBlurMin: Float = 0f,
    /** 浅色模式：最小–最大模式里聊天页面使用的模糊 0–100%。 */
    val lightWallpaperBlurMax: Float = DEFAULT_WALLPAPER_BLUR_MAX,
    /** 浅色模式：页面底色透明度 0–100%，见 [AppearanceBackground.surfaceAlpha]。 */
    val lightWallpaperTransparency: Float = 0f,
    /** 独立背景版本，见 [CURRENT_BACKGROUND_SPLIT_VERSION]；0 表示旧版共享背景存档（缺少浅色字段）。 */
    val backgroundSplitVersion: Int = 0,
    /** 聊天正文行高（sp），见 [CHAT_BASE_FONT_SP]；所有聊天文字按同一比例缩放行高。 */
    val chatLineHeight: Float = DEFAULT_CHAT_LINE_HEIGHT_SP,
    /** 界面缩放（整体缩放所有界面元素与文字），0.80–1.30，见 [normalizeUiScale]；100% 对应上一版 105% 的观感。 */
    val uiScale: Float = DEFAULT_UI_SCALE,
    /** 字体大小缩放（只缩放文字），0.85–1.40，见 [normalizeFontScale]。 */
    val fontScale: Float = DEFAULT_FONT_SCALE,
    /** 思考过程默认展开方式，见 [ThinkingDisplay]；默认全显示。 */
    val thinkingDisplay: String = ThinkingDisplay.EXPANDED.persistedValue,
    /** 聊天页消息头像（气泡式）：开启后仅在对话页的消息旁显示发送者头像（对方左侧人格头像、自己右侧用户头像）。 */
    val chatShowAvatars: Boolean = false,
    /** 桌面图标是否跟随主题色：开启时图标底色随强调色切换；关闭时固定为默认蓝色图标。 */
    val iconFollowsAccent: Boolean = true,
    /** 手动禁用全部实时模糊（边缘渐变模糊、毛玻璃弹层背景），省电；壁纸模糊为预渲染图片不受影响。 */
    val disableBlur: Boolean = false,
    /** 系统进入省电模式时自动禁用全部实时模糊。 */
    val disableBlurInPowerSave: Boolean = true,
) {
    /** 规范化后的主题模式。 */
    val theme: ThemeMode
        get() = ThemeMode.fromPersistedValue(themeMode)

    /** 主题模式文案（设置摘要 / 工具输出）。 */
    val themeLabel: String
        get() = theme.label

    /** 规范化后的思考过程展开方式。 */
    val thinkingMode: ThinkingDisplay
        get() = ThinkingDisplay.fromPersistedValue(thinkingDisplay)

    /** 思考过程展开方式文案（设置摘要 / 工具输出）。 */
    val thinkingDisplayLabel: String
        get() = thinkingMode.label

    /** 当前是否应用浅色调色板；跟随系统时由调用方传入系统是否处于深色。 */
    fun isLightTheme(systemInDark: Boolean): Boolean = when (theme) {
        ThemeMode.DARK -> false
        ThemeMode.LIGHT -> true
        ThemeMode.SYSTEM -> !systemInDark
    }

    /** 当前生效的明暗令牌：只由主题模式与系统深浅决定，纯色背景不影响深浅模式。 */
    fun effectiveLight(systemInDark: Boolean): Boolean = isLightTheme(systemInDark)

    /** 预设强调色（自动 / 自定义模式下回落到默认蓝色，仅用于兼容旧读取点）。 */
    val accent: AccentColor
        get() = if (accentMode == AccentMode.PRESET) AccentColor.fromPersistedValue(accentColor) else AccentColor.BLUE

    val accentMode: AccentMode
        get() = when (accentColor) {
            ACCENT_AUTO -> AccentMode.AUTO
            ACCENT_CUSTOM -> AccentMode.CUSTOM
            else -> AccentMode.PRESET
        }

    /** 规范化后的自定义强调色（"#RRGGBB"）。 */
    val customAccentHex: String
        get() = normalizeGradientHex(accentCustom) ?: DEFAULT_CUSTOM_ACCENT

    /** 自定义强调色的 Compose 颜色。 */
    val customAccentColor: Color
        get() = studio.unl.vapor.ui.theme.opaqueRgb(parseHexRgb(customAccentHex))

    /** 设置项摘要 / 工具输出里显示的强调色名称。 */
    val accentLabel: String
        get() = accentLabel(isLight = false)

    /** 按当前明暗模式取强调色名称：浅色模式下白色预设实际呈现为默认蓝，显示为「默认」。 */
    fun accentLabel(isLight: Boolean): String = when (accentMode) {
        AccentMode.AUTO -> "自动"
        AccentMode.CUSTOM -> "自定义 ${customAccentHex}"
        AccentMode.PRESET -> accentLabelFor(accent, isLight)
    }

    /** 统一行距比例：以 16sp 正文为基准换算，套到任意字号的聊天文字上。 */
    val chatLeadingRatio: Float get() = chatLineHeight / CHAT_BASE_FONT_SP

    /** 深色模式的完整背景配置。 */
    val darkBackground: AppearanceBackground
        get() = AppearanceBackground(
            wallpaperPath = wallpaperPath,
            gradientWallpaper = gradientWallpaper,
            gradientColors = gradientColors,
            gradientSpeed = gradientSpeed,
            solidBackgroundColor = solidBackgroundColor,
            wallpaperBlur = wallpaperBlur,
            wallpaperBlurMode = wallpaperBlurMode,
            wallpaperBlurMin = wallpaperBlurMin,
            wallpaperBlurMax = wallpaperBlurMax,
            wallpaperTransparency = wallpaperTransparency,
        )

    /** 浅色模式的完整背景配置。 */
    val lightBackground: AppearanceBackground
        get() = AppearanceBackground(
            wallpaperPath = lightWallpaperPath,
            gradientWallpaper = lightGradientWallpaper,
            gradientColors = lightGradientColors,
            gradientSpeed = lightGradientSpeed,
            solidBackgroundColor = lightSolidBackgroundColor,
            wallpaperBlur = lightWallpaperBlur,
            wallpaperBlurMode = lightWallpaperBlurMode,
            wallpaperBlurMin = lightWallpaperBlurMin,
            wallpaperBlurMax = lightWallpaperBlurMax,
            wallpaperTransparency = lightWallpaperTransparency,
        )

    /** 按当前生效的深浅模式取对应背景配置。 */
    fun background(isLight: Boolean): AppearanceBackground = if (isLight) lightBackground else darkBackground

    /** 只替换指定深浅模式的背景配置，另一套保持不变。 */
    fun withBackground(isLight: Boolean, background: AppearanceBackground): AppearanceSettings =
        if (isLight) {
            copy(
                lightWallpaperPath = background.wallpaperPath,
                lightGradientWallpaper = background.gradientWallpaper,
                lightGradientColors = background.gradientColors,
                lightGradientSpeed = background.gradientSpeed,
                lightSolidBackgroundColor = background.solidBackgroundColor,
                lightWallpaperBlur = background.wallpaperBlur,
                lightWallpaperBlurMode = background.wallpaperBlurMode,
                lightWallpaperBlurMin = background.wallpaperBlurMin,
                lightWallpaperBlurMax = background.wallpaperBlurMax,
                lightWallpaperTransparency = background.wallpaperTransparency,
            )
        } else {
            copy(
                wallpaperPath = background.wallpaperPath,
                gradientWallpaper = background.gradientWallpaper,
                gradientColors = background.gradientColors,
                gradientSpeed = background.gradientSpeed,
                solidBackgroundColor = background.solidBackgroundColor,
                wallpaperBlur = background.wallpaperBlur,
                wallpaperBlurMode = background.wallpaperBlurMode,
                wallpaperBlurMin = background.wallpaperBlurMin,
                wallpaperBlurMax = background.wallpaperBlurMax,
                wallpaperTransparency = background.wallpaperTransparency,
            )
        }

    /** 设置页分区标题旁显示的背景摘要。 */
    fun backgroundLabel(isLight: Boolean): String {
        val background = background(isLight)
        return when {
            background.hasGradientWallpaper -> background.gradientLabel.ifEmpty { "动态渐变" }
            background.hasImageWallpaper -> "图片"
            background.hasSolidBackground -> background.solidBackgroundLabel
            else -> if (isLight) "雾白" else "深灰"
        }
    }

    /** 设置工具摘要里显示的一套背景描述。 */
    fun backgroundSummary(isLight: Boolean): String {
        val background = background(isLight)
        return when {
            background.hasGradientWallpaper ->
                "动态渐变（${background.gradientLabel.ifEmpty { background.gradientWallpaper.orEmpty() }}" +
                    (if (background.isCustomGradient) " ${background.customGradientColors.joinToString("/")}" else "") +
                    "，流速 ${background.gradientSpeed}×，底色透明度 ${(background.wallpaperTransparency * 100).roundToInt()}%）"
            background.hasSolidBackground ->
                "纯色（${background.solidColorHex}，${background.solidBackgroundLabel}）"
            background.hasWallpaper ->
                "已设置（${background.wallpaperBlurSummary()}，底色透明度 ${(background.wallpaperTransparency * 100).roundToInt()}%）"
            else -> "未设置"
        }
    }

    fun normalized(): AppearanceSettings {
        val migrated = if (paletteVersion < CURRENT_PALETTE_VERSION) {
            copy(
                accentColor = AccentColor.BLUE.persistedValue,
                paletteVersion = CURRENT_PALETTE_VERSION,
            )
        } else {
            this
        }
        val normalizedAccentColor = when (migrated.accentColor) {
            ACCENT_AUTO -> ACCENT_AUTO
            ACCENT_CUSTOM -> ACCENT_CUSTOM
            else -> migrated.accent.persistedValue
        }
        // 旧版共享背景首次升级：把当前背景复制给浅色，之后两套即可分别修改；已分套的存档不再覆盖。
        val seeded = if (migrated.backgroundSplitVersion < CURRENT_BACKGROUND_SPLIT_VERSION) {
            migrated.copy(
                lightWallpaperPath = migrated.wallpaperPath,
                lightGradientWallpaper = migrated.gradientWallpaper,
                lightGradientColors = migrated.gradientColors,
                lightGradientSpeed = migrated.gradientSpeed,
                lightSolidBackgroundColor = migrated.solidBackgroundColor,
                lightWallpaperBlur = migrated.wallpaperBlur,
                lightWallpaperBlurMode = migrated.wallpaperBlurMode,
                lightWallpaperBlurMin = migrated.wallpaperBlurMin,
                lightWallpaperBlurMax = migrated.wallpaperBlurMax,
                lightWallpaperTransparency = migrated.wallpaperTransparency,
                backgroundSplitVersion = CURRENT_BACKGROUND_SPLIT_VERSION,
            )
        } else {
            migrated
        }
        return seeded.copy(
            themeMode = ThemeMode.fromPersistedValue(seeded.themeMode).persistedValue,
            accentColor = normalizedAccentColor,
            accentCustom = seeded.customAccentHex,
            paletteVersion = CURRENT_PALETTE_VERSION,
            backgroundSplitVersion = CURRENT_BACKGROUND_SPLIT_VERSION,
            chatLineHeight = normalizeChatLineHeight(seeded.chatLineHeight),
            uiScale = normalizeUiScale(seeded.uiScale),
            fontScale = normalizeFontScale(seeded.fontScale),
            thinkingDisplay = ThinkingDisplay.fromPersistedValue(seeded.thinkingDisplay).persistedValue,
        )
            .withBackground(isLight = false, background = seeded.darkBackground.normalized())
            .withBackground(isLight = true, background = seeded.lightBackground.normalized())
    }
}

class AppearanceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("vapor_appearance", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): AppearanceSettings {
        val raw = prefs.getString(KEY, null) ?: return AppearanceSettings()
        val loaded = runCatching { json.decodeFromString<AppearanceSettings>(raw) }.getOrNull()
            ?.normalized() ?: return AppearanceSettings()
        // 基准迁移：逐版换算存档值，保留升级前的实际观感。
        // 无基准版（v0）→ v1：旧 95% = v1 100%；v1 → v2：v1 105% = 本版 100%。
        val savedVersion = prefs.getInt(KEY_UI_SCALE_BASELINE, 0)
        if (savedVersion >= UI_SCALE_BASELINE_VERSION) return loaded
        var scale = loaded.uiScale
        if (savedVersion < 1) scale = rebaseUiScaleFromV0(scale)
        if (savedVersion < 2) scale = rebaseUiScaleFromV1(scale)
        val migrated = loaded.copy(uiScale = scale).normalized()
        save(migrated)
        return migrated
    }

    fun save(settings: AppearanceSettings) {
        prefs.edit()
            .putString(KEY, json.encodeToString(settings.normalized()))
            .putInt(KEY_UI_SCALE_BASELINE, UI_SCALE_BASELINE_VERSION)
            .apply()
    }

    private companion object {
        const val KEY = "appearance_json"
        const val KEY_UI_SCALE_BASELINE = "ui_scale_baseline"
        const val UI_SCALE_BASELINE_VERSION = 2
    }
}