// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSlider
import studio.unl.vapor.ui.components.VaporSwitchRow
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.opaqueRgb
import java.util.Locale
import kotlin.math.roundToInt
import studio.unl.vapor.ui.theme.VaporCorners

/** 自定义配色点「＋」时依次尝试的候选色（跳过已用过的）。 */
private val CUSTOM_ADD_CANDIDATES = listOf("#FFFFFF", "#FF8A5B", "#4A7DFF", "#7BE0AD")

private fun hexColorOf(rgb: Int): String = String.format(Locale.US, "#%06X", rgb and 0xFFFFFF)

private fun formatGradientSpeed(speed: Float): String {
    val rounded = (speed * 100f).roundToInt() / 100f
    return if (rounded == rounded.toInt().toFloat()) "${rounded.toInt()}×" else "$rounded×"
}

private val GRADIENT_PRESET_ROWS: List<List<GradientWallpaper>> by lazy {
    GradientWallpaper.entries.toList().chunked(3)
}

/** 背景类型页签：无背景 / 图片 / 纯色 / 动态渐变。 */
private const val BG_TAB_NONE = 0
private const val BG_TAB_IMAGE = 1
private const val BG_TAB_SOLID = 2
private const val BG_TAB_GRADIENT = 3

/**
 * 外观与主题：重写后的外观设置页。
 * - 主题色：自动（从背景取色）+ 9 个预设 + 自定义（打开自研色盘：预设 / 色盘 / 背景取色）。
 * - 背景：实时预览 + 无背景 / 图片 / 纯色 / 渐变四页签；深色与浅色背景独立保存，纯色只换底色不切明暗令牌。
 *   背景分区顶部有「设置对象」：可切到某个人格，单独给它配一套深色 / 浅色背景（没有条目的人格跟随全局背景）。
 */
@Composable
fun AppearanceSettingsScreen(
    settings: AppearanceSettings,
    onChange: (AppearanceSettings) -> Unit,
    onBack: () -> Unit,
    /** 可选人格列表（自定义 + 预设）：传入后背景分区顶部出现「设置对象」，可按人格单独设置背景。 */
    personas: List<Persona> = emptyList(),
    /** 已经单独设置过专属背景的人格（personaId → 背景）；没有条目的人格跟随全局外观背景。 */
    personaBackgrounds: Map<String, PersonaBackground> = emptyMap(),
    /** 写入某人格的专属背景；background = null 表示清除并恢复跟随全局。 */
    onPersonaBackgroundChange: ((String, PersonaBackground?) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 按当前生效的深浅模式读写对应那一套背景；切换顶部主题模式即可分别调整。
    val editingLight = VaporColors.isLight
    // 背景作用对象：null = 全局外观背景；否则是某个「人格专属背景」。人格被删掉 / 列表刷新后自动回落到全局。
    var backgroundTargetId by remember { mutableStateOf<String?>(null) }
    val targetPersona = backgroundTargetId?.let { id -> personas.firstOrNull { it.id == id } }
    val targetPersonaName = targetPersona?.name.orEmpty()
    val personaBackground = targetPersona?.let { personaBackgrounds[it.id] }
    // 选中了人格但还没为它单独设置过背景：只展示「跟随全局」的说明和入口，不展示背景页签。
    val personaFollowsGlobal = targetPersona != null && personaBackground == null
    val background = when {
        targetPersona == null -> settings.background(editingLight)
        personaBackground != null -> personaBackground.background(editingLight)
        else -> AppearanceBackground()
    }
    // 把新背景写回当前编辑目标：全局 → 外观设置；人格 → 该人格的专属背景（另一深浅模式保持不变）。
    fun commitBackground(personaId: String?, next: AppearanceBackground) {
        val normalized = next.normalized()
        if (personaId == null) {
            onChange(settings.withBackground(editingLight, normalized).normalized())
        } else {
            val current = personaBackgrounds[personaId] ?: PersonaBackground()
            onPersonaBackgroundChange?.invoke(personaId, current.withMode(editingLight, normalized).normalized())
        }
    }
    // 换背景 / 清背景后清理旧壁纸文件：全局深浅两套 + 所有人格专属背景都没再引用它时才删除。
    fun releaseWallpaper(oldPath: String?, personaId: String?, next: AppearanceBackground) {
        if (oldPath.isNullOrBlank()) return
        val normalized = next.normalized()
        val nextSettings = if (personaId == null) {
            settings.withBackground(editingLight, normalized).normalized()
        } else {
            settings
        }
        val nextPersonaBackground = if (personaId == null) {
            null
        } else {
            (personaBackgrounds[personaId] ?: PersonaBackground()).withMode(editingLight, normalized).normalized()
        }
        val stillUsed = nextSettings.darkBackground.wallpaperPath == oldPath ||
            nextSettings.lightBackground.wallpaperPath == oldPath ||
            (nextPersonaBackground != null && (
                nextPersonaBackground.dark.wallpaperPath == oldPath ||
                    nextPersonaBackground.light.wallpaperPath == oldPath
                )) ||
            personaBackgrounds.any { (id, bg) ->
                id != personaId && (bg.dark.wallpaperPath == oldPath || bg.light.wallpaperPath == oldPath)
            }
        if (!stillUsed) scope.launch { AppearanceWallpaperStore.delete(context, oldPath) }
    }
    // 「恢复跟随全局」：清掉该人格的专属背景，并把不再被任何地方引用的旧壁纸文件删掉。
    fun clearPersonaBackground(personaId: String) {
        val old = personaBackgrounds[personaId]
        onPersonaBackgroundChange?.invoke(personaId, null)
        val oldPaths = listOfNotNull(old?.dark?.wallpaperPath, old?.light?.wallpaperPath).distinct()
        for (path in oldPaths) {
            val stillUsed = settings.darkBackground.wallpaperPath == path ||
                settings.lightBackground.wallpaperPath == path ||
                personaBackgrounds.any { (id, bg) ->
                    id != personaId && (bg.dark.wallpaperPath == path || bg.light.wallpaperPath == path)
                }
            if (!stillUsed) scope.launch { AppearanceWallpaperStore.delete(context, path) }
        }
    }
    val changeBackground: (AppearanceBackground) -> Unit = { next ->
        commitBackground(targetPersona?.id, next)
    }
    // 之前是否已经有「图片 / 渐变」背景：从纯色背景切回图片 / 渐变时要补上默认透明度，否则壁纸会被不透明画布盖住。
    val hadPhotoOrGradient = background.hasImageWallpaper || background.hasGradientWallpaper
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val targetId = targetPersona?.id
            val editingBackground = background
            val hadPhotoOrGradientBefore = hadPhotoOrGradient
            scope.launch {
                val oldPath = editingBackground.wallpaperPath
                val saved = AppearanceWallpaperStore.saveFromUri(context, uri) ?: return@launch
                val next = editingBackground.copy(
                    wallpaperPath = saved,
                    gradientWallpaper = null,
                    solidBackgroundColor = null,
                    wallpaperTransparency = if (!hadPhotoOrGradientBefore) {
                        DEFAULT_WALLPAPER_TRANSPARENCY
                    } else {
                        editingBackground.wallpaperTransparency
                    },
                )
                commitBackground(targetId, next)
                if (oldPath != null && oldPath != saved) releaseWallpaper(oldPath, targetId, next)
            }
        }
    }
    // 选择动态渐变会替换掉静态背景图：同步清掉旧文件，避免私有目录里留下无主图片。
    val selectGradient: (GradientWallpaper) -> Unit = { preset ->
        val oldPath = background.wallpaperPath
        val next = background.copy(
            gradientWallpaper = preset.id,
            wallpaperPath = null,
            solidBackgroundColor = null,
            wallpaperTransparency = if (!hadPhotoOrGradient) {
                DEFAULT_WALLPAPER_TRANSPARENCY
            } else {
                background.wallpaperTransparency
            },
        )
        changeBackground(next)
        releaseWallpaper(oldPath, targetPersona?.id, next)
    }
    // 选择纯色背景：清掉图片 / 渐变（同步删除旧图片文件），画布即所选纯色；纯色不改变深色 / 浅色模式。
    val selectSolid: (String) -> Unit = { hex ->
        val oldPath = background.wallpaperPath
        val next = background.copy(
            gradientWallpaper = null,
            wallpaperPath = null,
            solidBackgroundColor = hex,
        )
        changeBackground(next)
        releaseWallpaper(oldPath, targetPersona?.id, next)
    }
    val customColors = background.customGradientColors
    val customActive = background.isCustomGradient && background.hasGradientWallpaper
    var editingColorIndex by remember { mutableStateOf<Int?>(null) }
    // 流光板是否继续自动流动（暂停后仍可按住左右拖动逐帧查看）。
    var flowBoardPlaying by remember { mutableStateOf(true) }
    // 选择「自定义」：保留已有自定义配色；第一次点则以当前生效配色（预设/默认）为起点。
    val selectCustom: () -> Unit = {
        if (!customActive) {
            val oldPath = background.wallpaperPath
            val seed = customColors.ifEmpty {
                background.gradientPalette?.map(::hexColorOf)
                    ?: GradientWallpaper.DEFAULT.rgbColors.map(::hexColorOf)
            }
            val next = background.copy(
                gradientWallpaper = CUSTOM_GRADIENT_ID,
                gradientColors = seed.take(MAX_GRADIENT_COLORS),
                wallpaperPath = null,
                solidBackgroundColor = null,
                wallpaperTransparency = if (!hadPhotoOrGradient) {
                    DEFAULT_WALLPAPER_TRANSPARENCY
                } else {
                    background.wallpaperTransparency
                },
            )
            changeBackground(next)
            releaseWallpaper(oldPath, targetPersona?.id, next)
        }
    }
    val applyCustomColors: (List<String>) -> Unit = { next ->
        changeBackground(
            background.copy(
                gradientWallpaper = CUSTOM_GRADIENT_ID,
                gradientColors = next.take(MAX_GRADIENT_COLORS),
            ),
        )
    }
    val removeWallpaperNow: () -> Unit = {
        val oldPath = background.wallpaperPath
        val next = background.copy(wallpaperPath = null, gradientWallpaper = null, solidBackgroundColor = null)
        changeBackground(next)
        releaseWallpaper(oldPath, targetPersona?.id, next)
    }

    // 强调色解析：自动取色（渐变取主色 / 图片采样）与当前生效色。
    val autoAccentRgb = rememberAutoAccentRgb(settings, editingLight)
    // 最小–最大模糊模式下，预览跟随刚刚调过的那根滑杆：调最小 → 预览主界面；调最大 → 预览聊天页。
    var previewMainBlur by remember { mutableStateOf(false) }
    val resolvedAccentArgb = when (settings.accentMode) {
        AccentMode.AUTO -> autoAccentRgb
        AccentMode.CUSTOM -> parseHexRgb(settings.customAccentHex)
        AccentMode.PRESET -> (settings.accent.argb and 0xFFFFFFL).toInt()
    }
    var accentPickerOpen by remember { mutableStateOf(false) }
    var confirmRemoveWallpaper by remember { mutableStateOf(false) }
    // 纯色背景的自定义取色面板（实时生效：选色 / 吸色 / 输入 HEX 直接写入当前模式的 solidBackgroundColor）。
    var solidPickerOpen by remember { mutableStateOf(false) }
    val solidColorHex = background.solidColorHex
    val accentPickerBackground: ColorPickerBackground? = when {
        background.hasGradientWallpaper -> background.gradientPalette?.let { ColorPickerBackground.Gradient(it) }
        background.hasImageWallpaper -> background.wallpaperPath?.takeIf { it.isNotBlank() }
            ?.let { ColorPickerBackground.Image(it) }
        else -> null
    }
    val accentPickerInitialHex = when {
        settings.accentMode == AccentMode.CUSTOM -> settings.customAccentHex
        else -> formatGradientHex(resolvedAccentArgb)
    }

    val activeTab = when {
        background.hasGradientWallpaper -> BG_TAB_GRADIENT
        background.hasSolidBackground -> BG_TAB_SOLID
        background.hasImageWallpaper -> BG_TAB_IMAGE
        else -> BG_TAB_NONE
    }
    val backgroundAside = settings.backgroundLabel(editingLight)

    VaporLazyPage(
        title = "外观与主题",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-theme") {
            VaporGroupTitle(title = "主题模式", aside = settings.themeLabel, ghost = VaporGhostIcons.Screen)
        }
        item(key = "theme-card") {
            SettingsCard(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)) {
                VaporSegmentedTabs(
                    tabs = ThemeMode.entries.map { it.label },
                    selectedIndex = settings.theme.ordinal,
                    onSelect = { index ->
                        onChange(settings.copy(themeMode = ThemeMode.entries[index].persistedValue))
                    },
                )
                Spacer(Modifier.height(8.dp))
            }
        }
        item(key = "group-accent") {
            VaporGroupTitle(title = "主题色", aside = settings.accentLabel(VaporColors.isLight), ghost = VaporGhostIcons.Widgets)
        }
        item(key = "accent-card") {
            SettingsCard(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    AccentTile(
                        label = "自动",
                        color = themeAccentFor(opaqueRgb(autoAccentRgb), VaporColors.isLight, AccentMode.AUTO),
                        selected = settings.accentMode == AccentMode.AUTO,
                        icon = Icons.Outlined.AutoAwesome,
                        onClick = {
                            onChange(settings.copy(accentColor = ACCENT_AUTO).normalized())
                        },
                    )
                    listOf(AccentColor.WHITE, AccentColor.BLUE, AccentColor.TEAL, AccentColor.GREEN, AccentColor.YELLOW)
                        .forEach { preset ->
                            AccentTile(
                                label = accentLabelFor(preset, VaporColors.isLight),
                                color = themeAccentFor(preset.color, VaporColors.isLight, AccentMode.PRESET),
                                selected = settings.accentMode == AccentMode.PRESET && settings.accent == preset,
                                icon = null,
                                onClick = { onChange(settings.copy(accentColor = preset.persistedValue).normalized()) },
                            )
                        }
                }
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    listOf(AccentColor.ORANGE, AccentColor.RED, AccentColor.PINK, AccentColor.PURPLE)
                        .forEach { preset ->
                            AccentTile(
                                label = accentLabelFor(preset, VaporColors.isLight),
                                color = themeAccentFor(preset.color, VaporColors.isLight, AccentMode.PRESET),
                                selected = settings.accentMode == AccentMode.PRESET && settings.accent == preset,
                                icon = null,
                                onClick = { onChange(settings.copy(accentColor = preset.persistedValue).normalized()) },
                            )
                        }
                    AccentTile(
                        label = "自定义",
                        color = themeAccentFor(settings.customAccentColor, VaporColors.isLight, AccentMode.CUSTOM),
                        selected = settings.accentMode == AccentMode.CUSTOM,
                        icon = Icons.Outlined.Palette,
                        preferIconWhenSelected = false,
                        onClick = { accentPickerOpen = true },
                    )
                    Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.height(6.dp))
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "桌面图标跟随主题色",
                    leadingIcon = Icons.Outlined.Palette,
                    checked = settings.iconFollowsAccent,
                    onCheckedChange = {
                        onChange(settings.copy(iconFollowsAccent = it).normalized())
                    },
                )
            }
        }

        item(key = "group-wallpaper") {
            VaporGroupTitle(
                title = "背景",
                aside = if (targetPersona != null) {
                    "$targetPersonaName · ${if (editingLight) "浅色" else "深色"}"
                } else {
                    "${if (editingLight) "浅色" else "深色"} · $backgroundAside"
                },
                ghost = VaporGhostIcons.Screen,
            )
        }
        item(key = "background-card") {
            SettingsCard(contentPadding = PaddingValues(14.dp)) {
                // 设置对象：全局 + 各人格（预设人格也能单独设背景）；选中人格后，下面的预览与选项编辑的是该人格的专属背景。
                if (personas.isNotEmpty() && onPersonaBackgroundChange != null) {
                    VaporText(
                        text = "设置对象",
                        style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                        color = VaporColors.OnSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VaporChip(
                            text = "全局",
                            selected = targetPersona == null,
                            small = true,
                            onClick = { backgroundTargetId = null },
                        )
                        personas.forEach { persona ->
                            VaporChip(
                                text = if (personaBackgrounds.containsKey(persona.id)) "${persona.name} · 已设" else persona.name,
                                selected = targetPersona?.id == persona.id,
                                small = true,
                                onClick = { backgroundTargetId = persona.id },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                VaporText(
                    text = when {
                        targetPersona == null -> "深色与浅色背景独立保存；切换上方主题模式可分别调整。"
                        personaFollowsGlobal -> "「$targetPersonaName」当前跟随全局背景；单独设置后只在这个人格生效，深色与浅色同样独立保存。"
                        else -> "正在编辑「$targetPersonaName」的专属背景：只在这个人格生效，深色与浅色独立保存。"
                    },
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                )
                Spacer(Modifier.height(10.dp))
                // 实时预览：背景 + 页面底色不透明度叠加 + 强调色预览。
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(164.dp)
                        .clip(VaporCorners.Soft)
                        .border(1.dp, VaporColors.OutlineVariant, VaporCorners.Soft)
                        .background(VaporColors.SurfaceOpaque),
                ) {
                    if (background.hasSolidBackground) {
                        // 纯色背景预览：底色就是所选纯色（画布已被纯色覆写），文字 / 强调色沿用当前深浅模式令牌。
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            VaporText(
                                text = "预览 · 纯色背景",
                                style = VaporType.BodySmall,
                                color = VaporColors.OnSurface,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(themeAccentFor(opaqueRgb(resolvedAccentArgb), editingLight, settings.accentMode)),
                                )
                                Spacer(Modifier.width(6.dp))
                                VaporText(
                                    text = "强调色预览",
                                    style = VaporType.Caption,
                                    color = VaporColors.OnSurfaceVariant,
                                )
                            }
                        }
                    } else if (background.hasWallpaper) {
                        val previewColors = background.gradientPalette
                        if (previewColors != null) {
                            TwallpaperSwatch(colors = previewColors, modifier = Modifier.fillMaxSize())
                        } else {
                            WallpaperImage(
                                path = background.wallpaperPath.orEmpty(),
                                // 固定模式直接用唯一模糊值；最小–最大模式按预览当前选的是主界面还是聊天页取最小 / 最大模糊。
                                blurDp = background.wallpaperBlurDp(
                                    onMainScreen = background.isRangeWallpaperBlur && previewMainBlur,
                                ),
                                maxPx = 720,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    VaporColors.SurfaceOpaque.copy(
                                        alpha = background.surfaceAlpha(),
                                    ),
                                ),
                        )
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            VaporText(
                                text = when {
                                    !background.isRangeWallpaperBlur -> "预览 · 文字透出效果"
                                    previewMainBlur -> "预览 · 主界面（最小模糊）"
                                    else -> "预览 · 聊天页（最大模糊）"
                                },
                                style = VaporType.BodySmall,
                                color = VaporColors.OnSurface,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(themeAccentFor(opaqueRgb(resolvedAccentArgb), editingLight, settings.accentMode)),
                                )
                                Spacer(Modifier.width(6.dp))
                                VaporText(
                                    text = "强调色预览",
                                    style = VaporType.Caption,
                                    color = VaporColors.OnSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        VaporText(
                            text = if (personaFollowsGlobal) "未单独设置 · 跟随全局背景" else "未设置背景 · 当前为纯色底",
                            modifier = Modifier.align(Alignment.Center),
                            style = VaporType.BodySmall,
                            color = VaporColors.TextTertiary,
                        )
                    }
                }
                if (personaFollowsGlobal) {
                    // 还没给这个人物单独设过背景：只提供「单独设置」入口（从当前全局背景起步复制），再进入完整编辑。
                    WallpaperActionRow(
                        label = "为「$targetPersonaName」单独设置背景",
                        icon = Icons.Outlined.Add,
                        onClick = {
                            onPersonaBackgroundChange?.invoke(
                                targetPersona.id,
                                PersonaBackground(
                                    dark = settings.darkBackground.normalized(),
                                    light = settings.lightBackground.normalized(),
                                ),
                            )
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    VaporText(
                        text = "会先复制当前全局背景，之后可以单独调整。",
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                    )
                } else {
                Spacer(Modifier.height(12.dp))
                VaporSegmentedTabs(
                    tabs = listOf("无背景", "图片", "纯色", "渐变"),
                    selectedIndex = activeTab,
                    onSelect = { index ->
                        when (index) {
                            BG_TAB_NONE -> if (background.hasWallpaper) confirmRemoveWallpaper = true
                            BG_TAB_IMAGE -> if (!background.hasImageWallpaper) picker.launch("image/*")
                            // 首次切到纯色：先落到当前明暗令牌的默认画布色（浅色雾白 / 深色墨黑），再让人挑预设或自定义。
                            BG_TAB_SOLID -> if (!background.hasSolidBackground) {
                                selectSolid(if (editingLight) SolidBackground.MIST.hex else SolidBackground.INK.hex)
                            }
                            BG_TAB_GRADIENT -> if (!background.hasGradientWallpaper) selectGradient(GradientWallpaper.DEFAULT)
                        }
                    },
                )
                Spacer(Modifier.height(12.dp))

                // 背景页签内容切换：短促交叉淡化，切换「无背景 / 图片 / 渐变」时内容不硬切。
                Crossfade(
                    targetState = activeTab,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabFade, easing = VaporMotion.Standard),
                    label = "appearanceBackgroundTabContent",
                ) { activeBgTab ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        when (activeBgTab) {
                            BG_TAB_NONE -> {
                            }
                    BG_TAB_IMAGE -> {
                        WallpaperActionRow(
                            label = if (background.hasImageWallpaper) "更换背景图片" else "选择背景图片",
                            icon = Icons.Outlined.Image,
                            onClick = { picker.launch("image/*") },
                        )
                        if (background.hasImageWallpaper) {
                            Spacer(Modifier.height(8.dp))
                            VaporText(
                                text = "模糊模式",
                                style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                                color = VaporColors.OnSurface,
                            )
                            Spacer(Modifier.height(6.dp))
                            VaporSegmentedTabs(
                                tabs = listOf("固定", "最小–最大"),
                                selectedIndex = if (background.isRangeWallpaperBlur) 1 else 0,
                                small = true,
                                onSelect = { index ->
                                    when {
                                        index == 1 && !background.isRangeWallpaperBlur -> changeBackground(
                                            background.copy(
                                                wallpaperBlurMode = WallpaperBlurMode.RANGE.persistedValue,
                                                // 从当前固定模糊起步（两者先一样），再分别往小 / 大调。
                                                wallpaperBlurMin = background.wallpaperBlur,
                                                wallpaperBlurMax = background.wallpaperBlur,
                                            ),
                                        )
                                        index == 0 && background.isRangeWallpaperBlur -> changeBackground(
                                            background.copy(wallpaperBlurMode = WallpaperBlurMode.FIXED.persistedValue),
                                        )
                                    }
                                },
                            )
                            Spacer(Modifier.height(8.dp))
                            if (background.isRangeWallpaperBlur) {
                                PercentSliderBlock(
                                    title = "最小模糊 · 主界面",
                                    value = background.wallpaperBlurMin,
                                    valueRange = 0f..background.wallpaperBlurMax,
                                    onChange = {
                                        previewMainBlur = true
                                        changeBackground(background.copy(wallpaperBlurMin = it))
                                    },
                                )
                                Spacer(Modifier.height(8.dp))
                                PercentSliderBlock(
                                    title = "最大模糊 · 聊天页",
                                    value = background.wallpaperBlurMax,
                                    valueRange = background.wallpaperBlurMin..1f,
                                    onChange = {
                                        previewMainBlur = false
                                        changeBackground(background.copy(wallpaperBlurMax = it))
                                    },
                                )
                                Spacer(Modifier.height(8.dp))
                            } else {
                                PercentSliderBlock(
                                    title = "模糊",
                                    value = background.wallpaperBlur,
                                    onChange = { changeBackground(background.copy(wallpaperBlur = it)) },
                                )
                                Spacer(Modifier.height(8.dp))
                            }
                            Spacer(Modifier.height(8.dp))
                            PercentSliderBlock(
                                title = "透明度",
                                value = background.wallpaperTransparency,
                                onChange = { changeBackground(background.copy(wallpaperTransparency = it)) },
                            )
                            Spacer(Modifier.height(8.dp))
                        } else {
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                    BG_TAB_SOLID -> {
                        val customSolidActive = background.hasSolidBackground && SolidBackground.fromHex(solidColorHex) == null
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            VaporText(
                                text = "纯色背景",
                                style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                                color = VaporColors.OnSurface,
                                modifier = Modifier.weight(1f),
                            )
                            solidColorHex?.let { hex ->
                                VaporText(
                                    text = hex.uppercase(),
                                    style = VaporType.Caption.copy(fontFeatureSettings = "tnum"),
                                    color = VaporColors.TextTertiary,
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        SolidBackground.rows.forEachIndexed { rowIndex, rowPresets ->
                            if (rowIndex > 0) Spacer(Modifier.height(2.dp))
                            Row(modifier = Modifier.fillMaxWidth()) {
                                rowPresets.forEach { preset ->
                                    SolidSwatchTile(
                                        preset = preset,
                                        selected = solidColorHex == preset.hex,
                                        onSelect = { selectSolid(preset.hex) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(3 - rowPresets.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        // 自定义颜色：打开自研色盘（实时生效），选中时在色块外加描边 + 对勾。
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(VaporCorners.Soft)
                                .background(VaporColors.InsetFieldSurface)
                                .clickable { solidPickerOpen = true }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val customPreview = background.solidColorArgb?.let { Color(0xFF000000L or it.toLong()) }
                            Box(
                                modifier = Modifier
                                    .size(width = 64.dp, height = 36.dp)
                                    .border(
                                        width = if (customSolidActive) 2.dp else 1.dp,
                                        color = if (customSolidActive) VaporColors.OnSurface else VaporColors.Outline,
                                    )
                                    .padding(if (customSolidActive) 2.dp else 0.dp)
                                    .background(customPreview ?: VaporColors.SurfaceContainerLow),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                VaporText(
                                    text = "自定义颜色",
                                    style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = VaporColors.OnSurface,
                                )
                            }
                            if (customSolidActive) {
                                VaporIcon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = VaporI18n.localize("已选择"),
                                    modifier = Modifier.size(18.dp),
                                    tint = VaporColors.OnSurface,
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        VaporText(
                            text = "纯色只更换背景底色，不会切换深色 / 浅色模式或文字样式。",
                            style = VaporType.Caption,
                            color = VaporColors.TextTertiary,
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    BG_TAB_GRADIENT -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            VaporText(
                                text = "动态渐变",
                                style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                                color = VaporColors.OnSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        GRADIENT_PRESET_ROWS.forEachIndexed { rowIndex, rowPresets ->
                            if (rowIndex > 0) Spacer(Modifier.height(2.dp))
                            Row(modifier = Modifier.fillMaxWidth()) {
                                rowPresets.forEach { preset ->
                                    GradientSwatchTile(
                                        preset = preset,
                                        selected = background.gradient == preset,
                                        onSelect = { selectGradient(preset) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(3 - rowPresets.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        val customPreviewColors = (customColors.ifEmpty {
                            background.gradientPalette?.map(::hexColorOf)
                                ?: GradientWallpaper.DEFAULT.rgbColors.map(::hexColorOf)
                        }).mapNotNull(::parseGradientHexOrNull).ifEmpty { GradientWallpaper.DEFAULT.rgbColors }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(VaporCorners.Soft)
                                .background(VaporColors.InsetFieldSurface)
                                .clickable { selectCustom() }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(width = 64.dp, height = 36.dp)
                                    .border(
                                        width = if (customActive) 2.dp else 1.dp,
                                        color = if (customActive) VaporColors.OnSurface else VaporColors.Outline,
                                    )
                                    .padding(if (customActive) 2.dp else 0.dp),
                            ) {
                                TwallpaperSwatch(
                                    colors = customPreviewColors,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                VaporText(
                                    text = "自定义配色",
                                    style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = VaporColors.OnSurface,
                                )
                            }
                            if (customActive) {
                                VaporIcon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = VaporI18n.localize("已选择"),
                                    modifier = Modifier.size(18.dp),
                                    tint = VaporColors.OnSurface,
                                )
                            }
                        }
                        if (customActive) {
                            Spacer(Modifier.height(10.dp))
                            FlowBoard(
                                colors = customPreviewColors,
                                tails = background.gradientTails(),
                                colorsHex = customColors,
                                editingIndex = editingColorIndex,
                                playing = flowBoardPlaying && editingColorIndex == null,
                                onTogglePlaying = { flowBoardPlaying = !flowBoardPlaying },
                                onEditColor = { editingColorIndex = it },
                                onAddColor = {
                                    val added = customColors +
                                        (CUSTOM_ADD_CANDIDATES.firstOrNull { it !in customColors } ?: "#FFFFFF")
                                    applyCustomColors(added)
                                    editingColorIndex = added.lastIndex
                                },
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        GradientSpeedBlock(
                            value = background.gradientSpeed,
                            onChange = { changeBackground(background.copy(gradientSpeed = it)) },
                        )
                        Spacer(Modifier.height(8.dp))
                        PercentSliderBlock(
                            title = "透明度",
                            value = background.wallpaperTransparency,
                            onChange = { changeBackground(background.copy(wallpaperTransparency = it)) },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                        }
                    }
                }
                    // 人格专属背景：给一个明确的「恢复跟随全局」出口（清除后该人格重新跟随全局外观背景）。
                    if (targetPersona != null) {
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VaporText(
                                text = "仅对「${targetPersona.name}」生效",
                                style = VaporType.Caption,
                                color = VaporColors.TextTertiary,
                                modifier = Modifier.weight(1f),
                            )
                            VaporTextButton(
                                text = "恢复跟随全局",
                                onClick = { clearPersonaBackground(targetPersona.id) },
                            )
                        }
                    }
                }
            }
        }

        item(key = "group-blur-power") {
            VaporGroupTitle(title = "模糊与省电", ghost = VaporGhostIcons.Bolt)
        }
        item(key = "card-blur-power") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "禁用模糊",
                    leadingIcon = Icons.Outlined.Bolt,
                    checked = settings.disableBlur,
                    onCheckedChange = { onChange(settings.copy(disableBlur = it)) },
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "省电模式下自动禁用",
                    leadingIcon = Icons.Outlined.BatteryFull,
                    checked = settings.disableBlurInPowerSave,
                    enabled = !settings.disableBlur,
                    onCheckedChange = { onChange(settings.copy(disableBlurInPowerSave = it)) },
                )
            }
        }
    }

    if (accentPickerOpen) {
        VaporColorPickerSheet(
            title = "自定义强调色",
            initialHex = accentPickerInitialHex,
            canRemove = false,
            background = accentPickerBackground,
            onApply = { hex ->
                accentPickerOpen = false
                onChange(settings.copy(accentColor = ACCENT_CUSTOM, accentCustom = hex).normalized())
            },
            onRemove = {},
            onDismiss = { accentPickerOpen = false },
        )
    }
    val colorIndex = editingColorIndex
    if (colorIndex != null && colorIndex in customColors.indices) {
        VaporColorPickerSheet(
            title = "颜色 ${colorIndex + 1} · 实时生效",
            initialHex = customColors[colorIndex],
            canRemove = customColors.size > 1,
            background = null,
            gradientPreview = ColorPickerGradientPreview(
                colors = customColors.mapNotNull(::parseGradientHexOrNull)
                    .ifEmpty { GradientWallpaper.DEFAULT.rgbColors },
                editingIndex = colorIndex,
                tails = background.gradientTails(),
            ),
            resetKey = colorIndex,
            // 实时生效：选色 / 拖动滑杆 / 吸色 / 输入 HEX 的每一步都直接写入渐变配色，
            // 流光板、预览条和实际壁纸同步变化，不需要再点保存。
            onColorChange = { hex ->
                val current = background.customGradientColors
                if (colorIndex in current.indices && current[colorIndex] != hex) {
                    val next = current.toMutableList().also { it[colorIndex] = hex }
                    applyCustomColors(next)
                }
            },
            onApply = { hex ->
                val current = background.customGradientColors
                if (colorIndex in current.indices && current[colorIndex] != hex) {
                    val next = current.toMutableList().also { it[colorIndex] = hex }
                    applyCustomColors(next)
                }
                editingColorIndex = null
            },
            onRemove = {
                val next = background.customGradientColors.toMutableList().also {
                    if (colorIndex in it.indices) it.removeAt(colorIndex)
                }
                applyCustomColors(next)
                editingColorIndex = null
            },
            onDismiss = { editingColorIndex = null },
        )
    }
    // 纯色背景自定义颜色：实时生效，拖动色盘 / 吸色 / 输入 HEX 每一步都直接写入 solidBackgroundColor。
    if (solidPickerOpen) {
        VaporColorPickerSheet(
            title = "纯色背景 · 实时生效",
            initialHex = solidColorHex ?: if (editingLight) SolidBackground.MIST.hex else SolidBackground.INK.hex,
            canRemove = false,
            background = null,
            resetKey = "solid-bg-${if (editingLight) "light" else "dark"}",
            onColorChange = { hex ->
                if (background.solidColorHex != hex) {
                    changeBackground(
                        background.copy(
                            gradientWallpaper = null,
                            wallpaperPath = null,
                            solidBackgroundColor = hex,
                        ),
                    )
                }
            },
            onApply = { hex ->
                solidPickerOpen = false
                changeBackground(
                    background.copy(
                        gradientWallpaper = null,
                        wallpaperPath = null,
                        solidBackgroundColor = hex,
                    ),
                )
            },
            onRemove = {},
            onDismiss = { solidPickerOpen = false },
        )
    }
    if (confirmRemoveWallpaper) {
        VaporConfirmDialog(
            title = "移除背景？",
            message = if (background.hasImageWallpaper) {
                "移除后当前${if (editingLight) "浅色" else "深色"}模式的背景图片会被删除，另一套背景不受影响。"
            } else {
                "移除后当前${if (editingLight) "浅色" else "深色"}模式回到默认纯色底，另一套背景不受影响。"
            },
            confirmText = "移除",
            danger = true,
            onConfirm = {
                confirmRemoveWallpaper = false
                removeWallpaperNow()
            },
            onDismiss = { confirmRemoveWallpaper = false },
        )
    }
}

/** 单个强调色色块：自动 / 预设 / 自定义共用，选中时描边、内缩并显示对勾。 */
@Composable
private fun RowScope.AccentTile(
    label: String,
    color: Color,
    selected: Boolean,
    icon: ImageVector?,
    onClick: () -> Unit,
    preferIconWhenSelected: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val light = color.luminance() > 0.5f
    val iconTint = if (light) VaporColors.InverseOnSurface else Color.White
    Column(
        modifier = modifier
            .weight(1f)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .border(
                    width = if (selected) 2.dp else 0.dp,
                    color = if (selected) VaporColors.SelectionFill else Color.Transparent,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(if (selected) 32.dp else 36.dp)
                    .background(color),
                contentAlignment = Alignment.Center,
            ) {
                if (selected && preferIconWhenSelected) {
                    VaporIcon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = VaporI18n.localize("已选择"),
                        modifier = Modifier.size(18.dp),
                        tint = iconTint,
                    )
                } else if (icon != null) {
                    VaporIcon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = iconTint,
                    )
                }
            }
        }
        VaporText(
            text = label,
            modifier = Modifier.padding(top = 3.dp),
            style = VaporType.Caption.copy(fontSize = 11.sp),
            color = if (selected) VaporColors.SelectionFill else VaporColors.TextTertiary,
        )
    }
}

@Composable
private fun GradientSwatchTile(
    preset: GradientWallpaper,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clickable(onClick = onSelect)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .border(
                    width = if (selected) 2.dp else 0.dp,
                    color = if (selected) VaporColors.SelectionFill else Color.Transparent,
                )
                .padding(if (selected) 3.dp else 0.dp),
        ) {
            TwallpaperSwatch(
                colors = preset.rgbColors,
                modifier = Modifier.fillMaxSize(),
            )
        }
        VaporText(
            text = preset.label,
            modifier = Modifier.padding(top = 4.dp),
            style = VaporType.Caption.copy(fontSize = 11.sp),
            color = if (selected) VaporColors.SelectionFill else VaporColors.TextTertiary,
        )
    }
}

/** 纯色背景色块：与渐变预设同款排布，色块内填所选纯色。 */
@Composable
private fun SolidSwatchTile(
    preset: SolidBackground,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clickable(onClick = onSelect)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .border(
                    width = if (selected) 2.dp else 0.dp,
                    color = if (selected) VaporColors.SelectionFill else Color.Transparent,
                )
                .padding(if (selected) 3.dp else 0.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(solidBackgroundColorOf(preset.hex)),
            )
        }
        VaporText(
            text = preset.label,
            modifier = Modifier.padding(top = 4.dp),
            style = VaporType.Caption.copy(fontSize = 11.sp),
            color = if (selected) VaporColors.SelectionFill else VaporColors.TextTertiary,
        )
    }
}

/**
 * 流光板：自定义渐变的实时动态预览画布。
 * - 与真实壁纸同源（TwallpaperFlowBoard），按当前流速自动流动，颜色 / 流速变化立即生效；
 * - 按住板面左右拖动可亲手「拨动」流光；右上角按钮可暂停 / 继续；
 * - 底部色珠：点按编辑该颜色，＋ 追加颜色（最多 4 色），正在编辑的色珠有白色描边高亮。
 */
@Composable
private fun FlowBoard(
    colors: List<Int>,
    tails: Int,
    colorsHex: List<String>,
    editingIndex: Int?,
    playing: Boolean,
    onTogglePlaying: () -> Unit,
    onEditColor: (Int) -> Unit,
    onAddColor: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(212.dp)
            .clip(VaporCorners.Soft)
            .border(1.dp, VaporColors.OutlineVariant, VaporCorners.Soft)
            .background(VaporColors.SurfaceOpaque),
    ) {
        TwallpaperFlowBoard(
            colors = colors,
            tails = tails,
            playing = playing,
            modifier = Modifier.fillMaxSize(),
        )
        // 顶部 / 底部渐隐遮罩：保证标题与色珠在亮色流光上也清晰可读。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.46f), Color.Transparent),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.52f)),
                    ),
                ),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopStart)
                .padding(start = 12.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = "流光板",
                    style = VaporType.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                )
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.34f))
                    .clickable(onClick = onTogglePlaying)
                    .semantics {
                        contentDescription = VaporI18n.localize(if (playing) "暂停流光" else "继续流光")
                    },
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = Color.White,
                )
            }
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            colorsHex.forEachIndexed { index, hex ->
                val rgb = parseGradientHexOrNull(hex) ?: 0x808080
                val editing = editingIndex == index
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.30f))
                        .border(
                            width = if (editing) 2.dp else 1.5.dp,
                            color = if (editing) Color.White else Color.White.copy(alpha = 0.68f),
                            shape = CircleShape,
                        )
                        .clickable { onEditColor(index) }
                        .semantics { contentDescription = VaporI18n.localize("颜色 ${index + 1}，$hex") },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(opaqueRgb(rgb))
                            .border(1.dp, Color.Black.copy(alpha = 0.25f), CircleShape),
                    )
                }
            }
            if (colorsHex.size < MAX_GRADIENT_COLORS) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.30f))
                        .border(1.5.dp, Color.White.copy(alpha = 0.68f), CircleShape)
                        .clickable(onClick = onAddColor)
                        .semantics { contentDescription = VaporI18n.localize("添加颜色") },
                    contentAlignment = Alignment.Center,
                ) {
                    VaporIcon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = Color.White,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (colorsHex.size > 1) {
                VaporText(
                    text = "${colorsHex.size}/$MAX_GRADIENT_COLORS 色",
                    style = VaporType.Caption.copy(fontSize = 11.sp),
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                )
            }
        }
    }
}

/** 动态渐变流速滑杆：0.25×–3×，松手才落盘。 */
@Composable
private fun GradientSpeedBlock(
    value: Float,
    onChange: (Float) -> Unit,
) {
    var dragging by remember(value) { mutableFloatStateOf(normalizeGradientSpeed(value)) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.InsetFieldSurface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = "渐变流速",
                style = VaporType.BodySmall,
                color = VaporColors.OnSurface,
                modifier = Modifier.weight(1f),
            )
            VaporText(
                text = formatGradientSpeed(normalizeGradientSpeed(dragging)),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
        }
        VaporSlider(
            value = normalizeGradientSpeed(dragging),
            onValueChange = { dragging = normalizeGradientSpeed(it) },
            valueRange = MIN_GRADIENT_SPEED..MAX_GRADIENT_SPEED,
            onValueChangeFinished = { onChange(normalizeGradientSpeed(dragging)) },
        )
    }
}

@Composable
private fun PercentSliderBlock(
    title: String,
    value: Float,
    onChange: (Float) -> Unit,
    /** 滑杆可拖动的范围（仍按 0–100% 显示）；最小 / 最大模糊用它把两个值限制在合法区间内。 */
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
) {
    var dragging by remember(title, value) { mutableFloatStateOf(value) }
    val normalized = normalizeUnitFraction(if (dragging.isFinite()) dragging else value)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.InsetFieldSurface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(text = title, style = VaporType.BodySmall, color = VaporColors.OnSurface, modifier = Modifier.weight(1f))
            VaporText(text = "${(normalized * 100).toInt()}%", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
        }
        VaporSlider(
            value = normalized,
            onValueChange = { dragging = normalizeUnitFraction(it) },
            valueRange = valueRange,
            onValueChangeFinished = { onChange(normalizeUnitFraction(dragging)) },
        )
    }
}

@Composable
private fun WallpaperActionRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    tint: Color = VaporColors.Primary,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(VaporCorners.Soft)
            .background(VaporColors.InsetFieldSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporIcon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = tint)
        Spacer(Modifier.width(10.dp))
        VaporText(
            text = label,
            style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
            color = if (tint == VaporColors.Error) VaporColors.Error else VaporColors.OnSurface,
            modifier = Modifier.weight(1f),
        )
    }
}