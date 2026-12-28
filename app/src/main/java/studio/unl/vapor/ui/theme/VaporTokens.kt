// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.CANVAS_DARK_INK_LUMINANCE_THRESHOLD

/**
 * 可切换的外观调色板：强调色、页面底色不透明度与明暗模式。
 * 由 `AgentAppTheme` 在组合期同步，`VaporColors` 的令牌 getter 直接读它，因此换色 / 切深浅色即时生效。
 */
@Immutable
data class VaporPalette(
    /** 生效强调色：用于按钮、开关、选中态等控件；浅色模式下会压暗到浅底可读的墨色。 */
    val accent: Color = DefaultAccent,
    /** 原始强调色（浅色模式不压暗）：用于浏览器起始页图案等淡化装饰水印，保持所选强调色的色相。 */
    val patternAccent: Color = accent,
    /** 页面底色（[VaporColors.Surface]）的不透明度；1 表示底色不透明。 */
    val surfaceAlpha: Float = 1f,
    /** 是否使用浅色调色板；默认深色，兼容旧调用点。 */
    val isLight: Boolean = false,
    /** 纯色背景：非空时只替换页面底色画布 [VaporColors.SurfaceOpaque]，不改变 [isLight] 与深浅令牌。 */
    val canvas: Color? = null,
    /**
     * 页面画布实际背景的平均相对亮度（0 黑..1 白）：纯色取色本身，图片 / 渐变按底色不透明度与默认画布混合。
     * 浅色模式下低于 [CANVAS_DARK_INK_LUMINANCE_THRESHOLD] 时，直接画在画布上的正文改用亮墨（[VaporColors.CanvasBodyText]）。
     */
    val backdropLuminance: Float = 1f,
) {
    companion object {
        /** 默认主色：取 Logo 蓝（design/VAPOR.svg 的 rgb(0,176,255)），深色 / 浅色模式的初始调色板。 */
        val DefaultAccent = Color(0xFF00B0FF)
    }
}

/** 一套完整的明暗令牌表：同一组语义槽位分别给出深色 / 浅色取值。 */
private data class VaporTokens(
    val surfaceOpaque: Color,
    /** 顶栏背底渐变的屏幕顶端 / 栏底不透明度：浅色比深色更实，滚过的正文透出更少。 */
    val topBarScrimTop: Float,
    val topBarScrimBottom: Float,
    val surfaceContainerLow: Color,
    val surfaceContainer: Color,
    val surfaceContainerHigh: Color,
    val surfaceContainerHighest: Color,
    val surface1: Color,
    /** Markdown 表格斑马纹：浅色为极淡墨色叠层，深色为极淡白叠层，只比单元格底色深一档。 */
    val tableStripe: Color,
    val hairline: Color,
    val onSurface: Color,
    /** 正文墨色：浅色模式下只给正文（聊天回答、用户气泡、输入框正文）保留深灰墨色 #333333；深色模式与 onSurface 相同。 */
    val bodyText: Color,
    val onSurfaceVariant: Color,
    val textTertiary: Color,
    val outline: Color,
    val outlineVariant: Color,
    val onPrimary: Color,
    val inverseSurface: Color,
    val inverseOnSurface: Color,
    val error: Color,
    val warning: Color,
    val success: Color,
    val composerSurface: Color,
    val composerBorder: Color,
    val sheetSurface: Color,
    val popoverSurface: Color,
    val placeholder: Color,
    val codeText: Color,
    val overlayCapsuleBorder: Color,
    val stateOverlayHover: Color,
    val stateOverlayPress: Color,
    val borderSubtle: Color,
    val borderStrong: Color,
    val glassSurface: Color,
    val glassSurfaceStrong: Color,
    val glassSurfaceSoft: Color,
    val glassBorder: Color,
    val glassHighlight: Color,
    val glassScrim: Color,
)

private val DarkTokens = VaporTokens(
    surfaceOpaque = Color(0xFF111111),
    topBarScrimTop = 0.90f,
    topBarScrimBottom = 0.12f,
    surfaceContainerLow = Color(0xFF171717),
    surfaceContainer = Color(0xFF1A1A1A),
    surfaceContainerHigh = Color(0xFF202020),
    surfaceContainerHighest = Color(0xFF282828),
    surface1 = Color(0xFF202020),
    tableStripe = Color(0x0FFFFFFF),
    hairline = Color(0x12FFFFFF),
    onSurface = Color(0xFFFCFCFC),
    bodyText = Color(0xFFFCFCFC),
    onSurfaceVariant = Color(0xFF8E8E8E),
    textTertiary = Color(0xFF757575),
    outline = Color(0xFF6B6B6B),
    outlineVariant = Color(0xFF2D2D2D),
    onPrimary = Color(0xFF111111),
    inverseSurface = Color(0xFFFCFCFC),
    inverseOnSurface = Color(0xFF111111),
    error = Color(0xFFFF5A4D),
    warning = Color(0xFFFF9F0A),
    success = Color(0xFF3DDC84),
    composerSurface = Color(0xFF202020),
    composerBorder = Color(0x0FFFFFFF),
    sheetSurface = Color(0xFF1A1A1A),
    popoverSurface = Color(0xFF1E1E1E),
    placeholder = Color(0xFF8E8E8E),
    codeText = Color(0xFFD9ECFF),
    overlayCapsuleBorder = Color(0xFF2D2D2D),
    stateOverlayHover = Color(0x14FFFFFF),
    stateOverlayPress = Color(0x1FFFFFFF),
    borderSubtle = Color(0x1AFFFFFF),
    borderStrong = Color(0x26FFFFFF),
    glassSurface = Color(0xCC1A1A1A),
    glassSurfaceStrong = Color(0xEB1E1E1E),
    glassSurfaceSoft = Color(0xEB202020),
    glassBorder = Color(0x0FFFFFFF),
    glassHighlight = Color(0x16FFFFFF),
    glassScrim = Color(0x52000000),
)

/**
 * 浅色 Vapor 令牌：干净的中性暖白画布（#F5F5F3）+ 纯白卡片，自下而上用「画布 → 浅灰凹槽 → 白卡片」建立层级，
 * 而不是把深色的灰阶简单反相；标题与正文统一取深灰墨色 #333333（参考图正文配色：白底上正文与页面标题同为 #333333，
 * 不再用近黑 #070709），描边 / 按压态用低透明度墨色，状态色压暗保证浅底对比度。
 * 毛玻璃统一为柔白半透明，避免整页发灰发黄。
 * 文字与状态色的对比度按深色模式的实测值对齐（主文字 11.6:1、placeholder 5.8:1、codeText 15.7:1），
 * 状态色另取通过 protan / deutan / tritan 色盲区分度校验的一组。
 */
private val LightTokens = VaporTokens(
    surfaceOpaque = Color(0xFFF5F5F3),
    // 浅色画布亮，滚过的深色正文透出来比深色模式更扎眼：顶端几乎实底，栏底也留过半不透明度。
    topBarScrimTop = 0.98f,
    topBarScrimBottom = 0.55f,
    surfaceContainerLow = Color(0xFFEFEFEC),
    surfaceContainer = Color(0xFFF7F7F5),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFE7E7E4),
    surface1 = Color(0xFFFFFFFF),
    tableStripe = Color(0x0A000000),
    hairline = Color(0x1A000000),
    // 标题（OnSurface）与正文（BodyText）统一为截图正文的深灰 #333333：白底对比度 12.6:1、暖白画布 #F5F5F3 上 11.6:1。
    onSurface = Color(0xFF333333),
    bodyText = Color(0xFF333333),
    onSurfaceVariant = Color(0xFF55555D),
    textTertiary = Color(0xFF6E6E76),
    outline = Color(0xFF73737B),
    outlineVariant = Color(0xFFDBDAD6),
    onPrimary = Color(0xFFFFFFFF),
    inverseSurface = Color(0xFF070709),
    inverseOnSurface = Color(0xFFF7F7F5),
    error = Color(0xFF970000),
    warning = Color(0xFFA06216),
    success = Color(0xFF237F50),
    composerSurface = Color(0xFFFFFFFF),
    composerBorder = Color(0x16000000),
    sheetSurface = Color(0xFFFFFFFF),
    popoverSurface = Color(0xFFFFFFFF),
    placeholder = Color(0xFF5F6066),
    codeText = Color(0xFF051B3B),
    overlayCapsuleBorder = Color(0xFFDEDEDA),
    stateOverlayHover = Color(0x0A000000),
    stateOverlayPress = Color(0x14000000),
    borderSubtle = Color(0x1F000000),
    borderStrong = Color(0x26000000),
    glassSurface = Color(0xF2FFFFFF),
    glassSurfaceStrong = Color(0xFAFFFFFF),
    glassSurfaceSoft = Color(0xF2F0F0ED),
    glassBorder = Color(0x16000000),
    glassHighlight = Color(0x66FFFFFF),
    glassScrim = Color(0x26000000),
)

private fun tokensFor(isLight: Boolean): VaporTokens = if (isLight) LightTokens else DarkTokens

/**
 * 浅色模式的强调色只落在「语义强调槽位」——`Primary`（控件 / 选中块 / 分区标题）、`IconAccent`（功能图标）、
 * `LogoAccent`、`SelectionFill`（分段页签 / 筛选 chip 的实心选中块）——而不是把整张令牌表染成强调色：
 * 文字仍走中性的 `OnSurface` / `OnSurfaceVariant` / `TextTertiary`，正文走 `BodyText` 的深灰墨色（浅色 #333333）；
 * 描边 / 分割线 / 按压叠层保持中性黑透明，避免整屏蓝（或自定义色）压过内容。
 * 因此 `DarkTokens` / `LightTokens` 本身即最终取值，不再按强调色复制改写。
 */

/** 按调色板生成 Material3 ColorScheme：直接读对应令牌表，避免切换主题首帧读到旧全局色。 */
fun colorSchemeFor(palette: VaporPalette): ColorScheme {
    val t = tokensFor(palette.isLight)
    val alpha = palette.surfaceAlpha.coerceIn(0f, 1f)
    // 纯色背景时 Material 的 background 也用所选纯色，和 VaporColors.SurfaceOpaque 保持一致。
    val canvas = palette.canvas ?: t.surfaceOpaque
    val surface = if (alpha >= 1f) canvas else canvas.copy(alpha = alpha)
    return if (palette.isLight) {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = t.onPrimary,
            background = surface,
            onBackground = t.onSurface,
            surface = t.surfaceContainerHigh,
            onSurface = t.onSurface,
            surfaceVariant = t.surfaceContainerHighest,
            onSurfaceVariant = t.onSurfaceVariant,
            outline = t.outline,
            outlineVariant = t.outlineVariant,
        )
    } else {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = t.onPrimary,
            background = surface,
            onBackground = t.onSurface,
            surface = t.surfaceContainerHigh,
            onSurface = t.onSurface,
            surfaceVariant = t.surfaceContainerHighest,
            onSurfaceVariant = t.onSurfaceVariant,
            outline = t.outline,
            outlineVariant = t.outlineVariant,
        )
    }
}

/**
 * Vapor 设计令牌：颜色、动效、尺寸与字阶的唯一来源。
 * 页面与组件只从这里取值，不引入其它主题色或字号常量。
 */
object VaporColors {
    private var paletteState: VaporPalette by mutableStateOf(VaporPalette())

    /** 外观设置变更时由主题写入；值相同则跳过，避免无意义的全局重组。 */
    fun applyPalette(palette: VaporPalette) {
        if (paletteState != palette) paletteState = palette
    }

    /** 当前是否为浅色模式（读快照状态，Composable / 绘制作用域会随切换自动失效重算）。 */
    val isLight: Boolean
        get() = paletteState.isLight

    private val t: VaporTokens
        get() = tokensFor(paletteState.isLight)

    /** 始终不透明的页面底色：深色为近黑画布，浅色为柔和暖灰画布，不被壁纸透出；设置了纯色背景时替换为该纯色。 */
    val SurfaceOpaque: Color
        get() = paletteState.canvas ?: t.surfaceOpaque

    /** 页面底色：有壁纸时按设置带透明度，让壁纸从内容底下透出；深浅色用同一套透明度。 */
    val Surface: Color
        get() {
            val alpha = paletteState.surfaceAlpha.coerceIn(0f, 1f)
            return if (alpha >= 1f) SurfaceOpaque else SurfaceOpaque.copy(alpha = alpha)
        }

    /**
     * 顶栏背底（屏幕顶端近实、向栏底渐隐的遮罩）顶端 / 栏底的不透明度：
     * 深色 0.90 → 0.12；浅色 0.98 → 0.55，滚过的正文在浅色画布上透出更少、顶栏更实。
     * 浅色主界面例外：栏底收在 0.12（与深色同档）并同样 12dp 淡出，不在栏底硬切（见 ChatScreen 的 LightMainListScrimBottom）。
     */
    val TopBarScrimTop: Float
        get() = t.topBarScrimTop
    val TopBarScrimBottom: Float
        get() = t.topBarScrimBottom

    // 自下而上的中性层级：画布 → 圆形按钮/分组卡 → 聊天页卡片/输入卡/浮层 → 胶囊控件。
    val SurfaceContainerLow: Color
        get() = t.surfaceContainerLow
    val SurfaceContainer: Color
        get() = t.surfaceContainer
    val SurfaceContainerHigh: Color
        get() = t.surfaceContainerHigh
    val SurfaceContainerHighest: Color
        get() = t.surfaceContainerHighest
    /** 全应用统一的卡片底：与聊天页输入框 / 气泡同款「玻璃底 + 细描边 + 8dp 小圆角」。 */
    val Surface1: Color
        get() = t.surface1

    /** Markdown 表格斑马纹底色：极淡的叠层，比单元格底色只深一档，浅色模式下不会压过正文。 */
    val TableStripe: Color
        get() = t.tableStripe

    val Hairline: Color
        get() = t.hairline
    /** 内容主色 / 标题色：浅色模式下为深灰 #333333，与正文同一档墨色。 */
    val OnSurface: Color
        get() = t.onSurface
    /** 正文墨色：浅色模式下仅正文（聊天回答、用户气泡、输入框正文）保留深灰墨色 #333333；深色模式与 [OnSurface] 相同。 */
    val BodyText: Color
        get() = t.bodyText
    /**
     * 画布正文墨色：直接画在页面底色画布上的聊天回答正文（没有卡片底板，用户气泡 / 输入框有自己的白色卡片底板，仍用 [BodyText]）。
     * 深色模式与 [BodyText] 相同；浅色模式平时是 #333333 深墨，但当背景是深色纯色 / 深色渐变 / 透出较多的深色壁纸、
     * 画布平均亮度低于阈值时改用亮墨，避免深字压在深底上看不清。
     */
    val CanvasBodyText: Color
        get() = if (paletteState.isLight && paletteState.backdropLuminance < CANVAS_DARK_INK_LUMINANCE_THRESHOLD) {
            tokensFor(false).bodyText
        } else {
            t.bodyText
        }
    val OnSurfaceVariant: Color
        get() = t.onSurfaceVariant
    val TextTertiary: Color
        get() = t.textTertiary
    val Outline: Color
        get() = t.outline
    val OutlineVariant: Color
        get() = t.outlineVariant

    val Primary: Color
        get() = paletteState.accent

    /** 原始强调色（浅色模式不压暗）：浏览器起始页图案等淡化装饰水印用它取色，保证水印呈所选强调色。 */
    val PatternAccent: Color
        get() = paletteState.patternAccent

    /** Vapor Logo 主色：浅色模式统一跟随强调色（新建页大 Logo、加载占位、顶栏 Logo 等），深色保持原来的墨白观感。 */
    val LogoAccent: Color
        get() = if (paletteState.isLight) paletteState.accent else t.onSurface

    /** 功能图标色：浅色模式下顶栏 / 操作栏 / 工具等功能图标走强调色（强调色主要落在图标与控件上），深色保持墨白。 */
    val IconAccent: Color
        get() = if (paletteState.isLight) paletteState.accent else t.onSurface

    /** 实心选中块底色（分段页签、筛选 chip、模式胶囊）：浅色为强调色，深色保持墨白。 */
    val SelectionFill: Color
        get() = if (paletteState.isLight) paletteState.accent else t.onSurface

    /** 选中块上的内容色（文字 / 图标），与 [SelectionFill] 成对使用。 */
    val OnSelectionFill: Color
        get() = if (paletteState.isLight) t.onPrimary else t.inverseOnSurface

    val OnPrimary: Color
        get() = t.onPrimary
    val InverseSurface: Color
        get() = t.inverseSurface
    val InverseOnSurface: Color
        get() = t.inverseOnSurface

    val Error: Color
        get() = t.error
    val Warning: Color
        get() = t.warning
    val Success: Color
        get() = t.success

    // 复用的固定表面与文字色（输入卡、弹层、占位符、代码块）。
    val ComposerSurface: Color
        get() = t.composerSurface
    val ComposerBorder: Color
        get() = t.composerBorder

    /** 用户消息气泡底：浅色与聊天输入框同款纯白卡，深色维持抬升灰 [SurfaceContainerHighest]。 */
    val UserBubbleSurface: Color
        get() = if (paletteState.isLight) t.composerSurface else t.surfaceContainerHighest
    /** 用户消息气泡描边：浅色同输入框 [ComposerBorder]，深色维持 [Hairline]。 */
    val UserBubbleBorder: Color
        get() = if (paletteState.isLight) t.composerBorder else t.hairline

    /** 上翻历史时右下角 ↑/↓ 悬浮按钮底：浅色与聊天输入框同款纯白卡，深色维持抬升灰 [SurfaceContainerHighest]。 */
    val ChatJumpSurface: Color
        get() = if (paletteState.isLight) t.composerSurface else t.surfaceContainerHighest
    /** ↑/↓ 悬浮按钮描边：浅色同输入框 [ComposerBorder]，深色维持 [OutlineVariant]。 */
    val ChatJumpBorder: Color
        get() = if (paletteState.isLight) t.composerBorder else t.outlineVariant

    val SheetSurface: Color
        get() = t.sheetSurface
    val PopoverSurface: Color
        get() = t.popoverSurface
    val Placeholder: Color
        get() = t.placeholder
    val CodeText: Color
        get() = t.codeText
    val InsetFieldSurface: Color
        get() = ComposerSurface
    val InsetFieldBorder: Color
        get() = ComposerBorder
    val OverlayCapsuleSurface: Color
        get() = Surface1
    val OverlayCapsuleBorder: Color
        get() = t.overlayCapsuleBorder

    /** 悬停/按压叠加层：深色为白透明，浅色反转为黑透明。 */
    val StateOverlayHover: Color
        get() = t.stateOverlayHover
    val StateOverlayPress: Color
        get() = t.stateOverlayPress
    val PrimaryTint: Color
        get() = paletteState.accent.copy(alpha = 0.14f)

    /** 通用细描边 / 强描边：深色白透明、浅色黑透明，用于替换各组件里写死的白色描边。 */
    val BorderSubtle: Color
        get() = t.borderSubtle
    val BorderStrong: Color
        get() = t.borderStrong

    // 毛玻璃层：深色为深灰玻璃底 + 白细描边，浅色为柔和暖白玻璃底 + 黑细描边，配合 glassBackdrop 背后的真实模糊。
    val GlassSurface: Color
        get() = t.glassSurface
    val GlassSurfaceStrong: Color
        get() = t.glassSurfaceStrong
    val GlassSurfaceSoft: Color
        get() = t.glassSurfaceSoft
    val GlassBorder: Color
        get() = t.glassBorder
    val GlassHighlight: Color
        get() = t.glassHighlight
    val GlassScrim: Color
        get() = t.glassScrim

    // ── Media and overlay surfaces ─────────────────────────────────────────────

    /** Modal / sheet scrim. */
    val Scrim: Color
        get() = Color(0x73000000)

    /** Dismissible full-screen image scrim. */
    val MediaScrim: Color
        get() = Color(0xF5070709)

    /** Content that sits on top of media or a dark image scrim and must stay light in both themes. */
    val OnMedia: Color
        get() = Color(0xFFFCFCFC)
    val OnMediaMuted: Color
        get() = Color(0xDBFFFFFF)
    val MediaControlSurface: Color
        get() = Color(0x33FFFFFF)
    val MediaControlSurfaceStrong: Color
        get() = Color(0xE6FFFFFF)
    val MediaControlContent: Color
        get() = Color(0xFF101014)
    val MediaControlContentDisabled: Color
        get() = Color(0x88FFFFFF)
    val MediaBorder: Color
        get() = Color(0x24FFFFFF)

    /** Near-black ink used on bright live backdrops in dark mode. */
    val AnnotationInk: Color
        get() = Color(0xFF111111)

    // ── Floating overlays and virtual screen ───────────────────────────────────

    val VirtualStageBackdrop: Color
        get() = if (isLight) Color(0xFFEBEBE8) else Color(0xFF060606)
    val VirtualCaptureBackdrop: Color
        get() = Color(0xFF0C0C0C)
    val VirtualStageScrim: Color
        get() = Color(0x660C0C0C)
    val OverlayGlassSurface: Color
        get() = if (isLight) Color(0xF2FFFFFF) else Color(0x99161616)
    val OverlayGlassSurfaceStrong: Color
        get() = if (isLight) Color(0xFAFFFFFF) else Color(0xCC111111)
    val OverlayGlassChip: Color
        get() = if (isLight) Color(0x0D000000) else Color(0x12FFFFFF)
    val OverlayControlSurface: Color
        get() = if (isLight) Color(0x0D000000) else Color(0x14FFFFFF)
    val OverlayControlSurfaceDisabled: Color
        get() = if (isLight) Color(0x0A000000) else Color(0x0AFFFFFF)
    val OverlayControlOutline: Color
        get() = if (isLight) Color(0x24000000) else Color(0x1FFFFFFF)
    val OverlayControlOutlineDisabled: Color
        get() = if (isLight) Color(0x14000000) else Color(0x0FFFFFFF)

    // ── Workspace (browser, terminal, Linux sandbox) ───────────────────────────

    val WorkspacePageBackground: Color
        get() = if (isLight) Color(0xFFFFFFFF) else Color(0xFF1A1A1A)
    val WorkspaceChrome: Color
        get() = if (isLight) Color(0xFFF0F0ED) else Color(0xFF242424)
    val WorkspaceTabActive: Color
        get() = if (isLight) Color(0xFFFFFFFF) else Color(0xFF353535)
    val WorkspacePillSurface: Color
        get() = if (isLight) Color(0xFFFFFFFF) else Color(0xFF2C2C2C)
    val WorkspaceChip: Color
        get() = if (isLight) Color(0xFFE9E9E6) else Color(0xFF303030)
    val WorkspaceLogBackground: Color
        get() = if (isLight) Color(0xFFF0F0ED) else Color(0xFF141414)
    val WorkspaceBarTrack: Color
        get() = if (isLight) Color(0xFFE2E2DE) else Color(0xFF343434)
    val WorkspaceChipAlt: Color
        get() = if (isLight) Color(0xFFEBEBE8) else Color(0xFF2C2C2C)
    val WorkspaceCardSelected: Color
        get() = if (isLight) Color(0xFFE9E9E6) else Color(0xFF2A2A2A)
    val WorkspaceHighlightText: Color
        get() = if (isLight) Color(0xFF8A5300) else Color(0xFFE8C98F)
    val WorkspaceDangerText: Color
        get() = if (isLight) Color(0xFFB3261E) else Color(0xFFFFB4AC)
    val WorkspaceFaint: Color
        get() = if (isLight) Color(0xFF8E8E95) else Color(0xFF6E6E6E)
    val WorkspaceText: Color
        get() = if (isLight) Color(0xFF1C1C1F) else Color(0xFFE6E6E6)
    val WorkspaceCard: Color
        get() = if (isLight) Color(0xFFFFFFFF) else Color(0xFF202020)

    /**
     * 工作台预览卡片（浏览器 / 终端）外沿的淡描边：浅色模式下预览都是白底，叠在浅色画布 / 壁纸上
     * 边界不明显，用一圈低透明度墨线定界；深色模式预览与背景本已有层次，保持无边框（透明）。
     */
    val WorkspaceFrameBorder: Color
        get() = if (isLight) Color(0x1A000000) else Color.Transparent

    /**
     * 终端（xterm）整套配色方案：画布 / 正文 / 光标 / 选区 / ANSI 16 色。
     * 深色沿用近黑控制台；浅色切到白底可读的浅色 ANSI 配色；光标与选区取当前强调色，和整体配色方案统一。
     */
    val TerminalPalette: VaporTerminalPalette
        get() = terminalPaletteFor(paletteState.isLight, paletteState.accent)

    /**
     * 终端外围界面（键盘键条、后台命令面板、退出 / 重连遮罩）的语义色：
     * 随深浅模式切换——深色沿用近黑控制台与白墨；浅色改为白底 + 浅灰工具栏 + 深色墨字，与工作台保持一致。
     */
    val TerminalBackground: Color
        get() = TerminalPalette.background
    val TerminalChrome: Color
        get() = if (isLight) Color(0xFFF0F0ED) else Color(0xFF242424)
    val TerminalChip: Color
        get() = if (isLight) Color(0xFFE9E9E6) else Color(0xFF303030)
    val TerminalChipPressed: Color
        get() = if (isLight) Color(0xFFD9D9D5) else Color(0xFF3A3A3A)
    val TerminalText: Color
        get() = if (isLight) Color(0xFF1C1C1F) else Color(0xFFD8D8D8)
    val TerminalTextMuted: Color
        get() = if (isLight) Color(0xFF55555D) else Color(0xFF9C9C9C)
    val TerminalTextFaint: Color
        get() = if (isLight) Color(0xFF6E6E76) else Color(0xFF7C7C7C)
    val TerminalHairline: Color
        get() = if (isLight) Color(0x1F000000) else Color(0x1FFFFFFF)
    val TerminalRunning: Color
        get() = if (isLight) Color(0xFF006EB0) else Color(0xFF5AB0FF)
    val TerminalSuccess: Color
        get() = if (isLight) Color(0xFF237F50) else Color(0xFF3DDC84)
    val TerminalError: Color
        get() = if (isLight) Color(0xFF970000) else Color(0xFFFF6B5E)
    val TerminalWarning: Color
        get() = if (isLight) Color(0xFFA06216) else Color(0xFFFFB020)

    // ── Status containers ──────────────────────────────────────────────────────

    val SuccessContainer: Color
        get() = if (isLight) Color(0xFFE1EFE6) else Color(0xFF102219)
    val OnSuccessContainer: Color
        get() = if (isLight) Color(0xFF2F6B47) else Color(0xFF9CC7AE)
    val WarningContainer: Color
        get() = if (isLight) Color(0xFFF1E8D2) else Color(0xFF2A2412)
    val OnWarningContainer: Color
        get() = if (isLight) Color(0xFF7D5200) else Color(0xFFE8C877)

    // ── Decorative / domain palettes ───────────────────────────────────────────

    val LeafGreen: Color
        get() = Color(0xFF7BE495)
    val LeafGreenTrack: Color
        get() = Color(0x337BE495)
    val LeafVein: Color
        get() = Color(0xFF1D3324)

    val CategoryBlue: Color
        get() = if (isLight) Color(0xFF2563EB) else Color(0xFF3B82F6)
    val CategoryAmber: Color
        get() = if (isLight) Color(0xFFB45309) else Color(0xFFF5A524)
    val CategoryGreen: Color
        get() = if (isLight) Color(0xFF047857) else Color(0xFF34D399)
    val CategoryViolet: Color
        get() = if (isLight) Color(0xFF6D28D9) else Color(0xFFA78BFA)
    val CategoryPink: Color
        get() = if (isLight) Color(0xFFBE185D) else Color(0xFFF472B6)

    val EffortTrack: Color
        get() = if (isLight) Color(0xFFE2E2DE) else Color(0xFF2B2B2E)
    val EffortBlueBright: Color
        get() = if (isLight) Color(0xFF0077CC) else Color(0xFF61D2FF)
    val EffortBlueDeep: Color
        get() = if (isLight) Color(0xFF005F9E) else Color(0xFF0098FF)
    val EffortVioletBright: Color
        get() = if (isLight) Color(0xFF6B46E5) else Color(0xFFC1A8FF)
    val EffortVioletDeep: Color
        get() = if (isLight) Color(0xFF5A38CC) else Color(0xFF7B61FF)

    val TouchFlowFallback: Color
        get() = if (isLight) Color(0xFF0A74DA) else Color(0xFF3FA9FF)

    val VoiceWavePrimary: List<Color>
        get() = listOf(Color(0xFF7CC4FF), Color(0xFFB49CFF), Color(0xFFFF9CC8))
    val VoiceWaveSecondary: List<Color>
        get() = listOf(Color(0xFF8FF0FF), Color(0xFF8CB4FF), Color(0xFFD7A6FF))
    val VoiceWaveCore: List<Color>
        get() = listOf(Color(0xFFFFFFFF), Color(0xFFCFE4FF), Color(0xFFFFD9F0))
    val VoiceCancelScrim: Color
        get() = Color(0x22000000)

    // ── Accent preset adaptation ───────────────────────────────────────────────

    /** 浅色模式的默认强调色：「默认／白色」预设与自动取色的近白回落统一取 Logo 蓝 #00B0FF，与蓝色预设同色、不压暗。 */
    val LightDefaultAccent: Color
        get() = Color(0xFF00B0FF)

    /**
     * 预设强调色的浅色模式专用色：键为预设原始 ARGB，仅预设强调色查这张表（自定义取色不查，避免被换成预设色）。
     * 白色预设（浅色下显示为「默认」）与蓝色预设统一为 Logo 蓝 #00B0FF，不压暗；
     * 其余彩色预设（莫兰迪配色）按各自色相与饱和度只压明度，对暖白画布 #F5F5F3 的对比度约 4.6:1。
     */
    val LightAccentOverrides: Map<Long, Color> = mapOf(
        0xFFFCFCFC.toLong() to LightDefaultAccent,
        0xFF00B0FF to LightDefaultAccent,
        0xFF6E9C97 to Color(0xFF537572),
        0xFF85A283 to Color(0xFF60745E),
        0xFFC9B071 to Color(0xFF7D6E47),
        0xFFC99470 to Color(0xFF8D674E),
        0xFFB5736B to Color(0xFF98615A),
        0xFFC7959B to Color(0xFF89666B),
        0xFF9C8BA8 to Color(0xFF786A81),
    )
}

object VaporMotion {
    val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val Decelerate: Easing = CubicBezierEasing(0.05f, 0f, 0f, 1f)
    val Accelerate: Easing = CubicBezierEasing(0.3f, 0f, 1f, 1f)
    val EmphDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EmphAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    val Spring: Easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    /** 展开 / 收起类大块位移（全屏面板、虚拟屏槽位放大）共用的强调缓动。 */
    val Expand: Easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

    const val DurationPress = 90
    const val DurationState = 100
    const val DurationControl = 140
    const val DurationSymbol = 240
    const val DurationEnter = 300
    const val DurationPage = 320
    /** 页面转场（1/12 屏宽轻推 + 交叉淡化）：位移略长、淡化略短。 */
    const val DurationPageSlide = 260
    const val DurationPageFade = 190
    /** 底部弹层上滑进场时长（配合 [EmphDecelerate]）。 */
    const val DurationSheet = 320
    /** 弹层 / 浮层退场时长：比进场短，配合 [EmphAccelerate] 收得干脆。 */
    const val DurationDismiss = 200
    /** 分段页签选中高亮块在页签之间滑动的时长：短促利落。 */
    const val DurationTabSlide = 220
    /** 页签文字 / 图标 / 标签底色换色的时长。 */
    const val DurationTabTint = 180
    /** 页签内容切换：新内容淡入时长。 */
    const val DurationTabFade = 180
    /** 页签内容切换：旧内容淡出时长，比淡入更短，切换更干脆。 */
    const val DurationTabFadeOut = 120
}

object VaporSize {
    val BarHeight = 56.dp
    val SubBarHeight = 64.dp
    /** 主界面顶栏下沿 / 输入区上沿的渐变模糊带高度：正文滑进这一带时逐渐虚化并融进栏底色。 */
    val EdgeBlurExtent = 48.dp
    /** 渐变模糊带贴边处的最大模糊半径（高斯 sigma）。 */
    val EdgeBlurRadius = 14.dp
    val LargeBarHeight = 112.dp
    val LargeBarCollapsedHeight = 64.dp

    val ItemMinHeight = 56.dp
    val ItemTwoLineMinHeight = 66.dp
    val ItemPaddingHorizontal = 14.dp
    val ItemPaddingVertical = 8.dp
    val ItemGap = 12.dp
    val RowGap = 2.dp

    val IconButtonSize = VaporUI.IconButton.Size
    val IconSize = VaporUI.IconButton.IconSize
    val ChevronSize = 20.dp
    val AvatarSize = 40.dp

    val SwitchWidth = VaporUI.Switch.Width
    val SwitchHeight = VaporUI.Switch.Height
    val SwitchThumbSize = VaporUI.Switch.ThumbSize
    val SwitchThumbInset = VaporUI.Switch.ThumbInset
    val SwitchThumbTravel = VaporUI.Switch.ThumbTravel

    val ButtonHeight = VaporUI.Button.Height
    val TextButtonHeight = VaporUI.Button.TextHeight
    val ChipHeight = 32.dp
    val ChipSmallHeight = 30.dp
    val SegmentedHeight = 44.dp
    val SegmentedSmallHeight = 30.dp

    val DrawerWidth = 320.dp
    val ContentPadding = 8.dp
    /** 主界面统一的横向边距：顶栏标题、消息内容（含「思考一次」小 logo）、输入框内文字都对齐到这里。 */
    val ChatPadding = 20.dp
    /** 主界面聊天正文（消息列表与空态）的横向边距：比上下栏略大 4dp，正文更聚拢、更好读。 */
    val ChatContentPadding = 24.dp
    /** 主界面上下栏（顶栏标题与操作、底部输入卡片及提示条）的横向边距：保持 20dp。 */
    val ChatBarPadding = 20.dp
    val SubBarContentInset = 8.dp
    val PageBottomPadding = 40.dp
    val GhostSize = 88.dp
    val GhostTopInset = 4.dp
    val GhostParallaxMax = 8.dp
    const val LargeBarCollapseThreshold = 8
    const val BarScrollThreshold = 4
    const val SheetMaxHeightFraction = 0.78f

    /** 宽屏双栏布局：窗口宽（dp，已按界面缩放折算）达到该阈值时启用「左侧会话栏 + 右栏内容」。 */
    val TwoPaneMinWidth = 720.dp
    /** 双栏左侧会话栏宽度范围（按窗口宽度 32% 取，钳在这个区间）。 */
    val SidebarMinWidth = 280.dp
    val SidebarMaxWidth = 340.dp
    /** 侧栏头部（Logo + 模式切换 + 操作）高度。 */
    val SidebarBarHeight = 44.dp
}

internal val VaporSans = FontFamily.Default

internal val VaporMono = FontFamily.Monospace

/**
 * 应用内文案统一按简体中文（大陆字形）排版。
 * 系统语言为繁体或英文时，`FontFamily.Default` 会回退到 TC 字体，全角标点居中显示
 * （「处理 ， 只把」），且共用码位的字形也变成繁体写法；显式指定简体 locale 后，
 * 汉字走 SC 字体，标点恢复靠左紧凑，行内字距随之均匀。
 */
internal val VaporLocaleList = LocaleList("zh-Hans-CN")

private fun uiSans(
    size: TextUnit,
    leading: TextUnit,
    weight: FontWeight = FontWeight.Normal,
    tracking: TextUnit = 0.sp,
): TextStyle = TextStyle(
    fontFamily = VaporSans,
    fontSize = size,
    lineHeight = leading,
    fontWeight = weight,
    letterSpacing = tracking,
    localeList = VaporLocaleList,
)

object VaporType {
    val LargeHeadline = uiSans(34.sp, 42.sp, FontWeight.Bold)
    val PageTitle = uiSans(24.sp, 30.sp, FontWeight.Bold)
    val SheetTitle get() = PageTitle
    val BarTitle = uiSans(17.sp, 20.sp, FontWeight.Bold)
    val BarSubtitle = uiSans(12.sp, 14.sp, tracking = 0.2.sp)
    val GroupTitle = uiSans(16.sp, 22.sp, FontWeight.SemiBold, 0.2.sp)
    val ItemHeadline = uiSans(16.sp, 21.sp, FontWeight.Medium, (-0.1).sp)
    val ItemSupporting = uiSans(12.5.sp, 16.sp)
    val ItemTrail = uiSans(14.sp, 20.sp)
    val Body = uiSans(16.sp, 25.sp, tracking = 0.1.sp)
    /** 助手回答正文：与思考过程（13.5sp 常规灰字）拉开层级，字号回到基准 16sp、字重加一档 Medium、字距略松。 */
    val ChatAnswer = uiSans(16.sp, 29.sp, FontWeight.Medium, 0.2.sp)
    val Bubble = uiSans(16.sp, 27.sp, tracking = 0.1.sp)
    val BodySmall = uiSans(14.sp, 20.sp)
    val Caption = uiSans(12.sp, 16.sp)
    val Overline = uiSans(11.sp, 16.sp, FontWeight.Bold, 1.sp)
    val Button = uiSans(16.sp, 20.sp, FontWeight.Bold)
    val TextButton = uiSans(15.sp, 20.sp, FontWeight.Bold)
    val Chip = uiSans(12.sp, 16.sp, FontWeight.Medium, 0.2.sp)
    val Hello = uiSans(32.sp, 38.sp, FontWeight.Bold, (-0.6).sp)
    val HeroName = uiSans(30.sp, 36.sp, FontWeight.Bold, (-0.5).sp)
    val Code = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontFamily = VaporMono,
        letterSpacing = 0.sp,
        localeList = VaporLocaleList,
    )
    val MonoSmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 18.sp,
        fontFamily = VaporMono,
        letterSpacing = 0.sp,
        localeList = VaporLocaleList,
    )
    val ThinkSummary = uiSans(14.sp, 20.sp, FontWeight.Medium)
    val ThinkBody = uiSans(14.sp, 22.sp)
    val OverlayStatus = uiSans(13.sp, 17.sp, FontWeight.Bold, 0.2.sp)
    val OverlayThought = uiSans(11.sp, 15.sp)
    val BrowserAddress = uiSans(13.sp, 18.sp)
}

/** Build an opaque theme color from a runtime 24-bit RGB value (accent / color-picker state). */
fun opaqueRgb(rgb: Int): Color = Color(0xFF000000.toInt() or (rgb and 0xFFFFFF))
