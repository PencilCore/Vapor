// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMono
import studio.unl.vapor.ui.theme.VaporType

// ───────────────────────────── 浏览器 / 终端设置（面板与设置页共用同一套内容） ─────────────────────────────
//
// 入口有三处，共用这份 UI 与同一个 VaporSettings.browser / .terminal：
// 1. 全屏浏览器右下角「更多」菜单 → 浏览器设置（底部弹层）；
// 2. 全屏终端键盘条右下角齿轮 → 终端设置（底部弹层）；
// 3. 设置 → 能力与性能 → 网络能力（与联网搜索合并为同一页）/ 终端（独立设置页）。

/** 默认大小的常用档位（百分比，文案随语言实时取）。 */
private fun browserSizePresets(): List<Pair<String, Int>> = listOf(
    VaporI18n.t("偏小", "Smaller") to 85,
    VaporI18n.t("标准", "Standard") to 100,
    VaporI18n.t("偏大", "Larger") to 115,
    VaporI18n.t("特大", "Extra large") to 135,
)

/** 终端字号的常用档位（sp）。 */
private fun terminalFontPresets(): List<Pair<String, Float>> = listOf(
    VaporI18n.t("小", "Small") to 11f,
    VaporI18n.t("标准", "Standard") to 12.5f,
    VaporI18n.t("大", "Large") to 15f,
    VaporI18n.t("特大", "Extra large") to 18f,
)

/** UA 预设的紧凑页签标题（与 BrowserSettings.UA_MODES 一一对应）。 */
private fun browserUaTabs(): List<String> = listOf(
        VaporI18n.t("默认", "Default"),
        VaporI18n.t("手机", "Phone"),
        VaporI18n.t("桌面", "Desktop"),
        "iPhone",
        VaporI18n.t("自定义", "Custom"),
    )

/** 浏览器设置内容：User-Agent（预设 + 自定义）+ 默认大小（常用档位 + 滑杆）。 */
@Composable
internal fun BrowserSettingsBlocks(
    settings: BrowserSettings,
    onChange: (BrowserSettings) -> Unit,
    modifier: Modifier = Modifier,
    /** 卡片组之前的附加内容（「网络能力」页用来放「启用内置浏览器」总开关卡片）。 */
    header: (@Composable () -> Unit)? = null,
) {
    val current = settings.normalized()
    val uaIndex = BrowserSettings.UA_MODES.indexOf(current.userAgentMode).coerceAtLeast(0)
    val focusManager = LocalFocusManager.current
    // 自定义 UA 先存草稿：点「应用」/ 键盘完成 / 关闭面板才提交，避免边打字边触发已打开网页反复重载。
    var uaDraft by remember(current.customUserAgent) { mutableStateOf(current.customUserAgent) }
    // 默认大小滑杆拖动时只改草稿值，松手才提交（和聊天行距同一套交互）。
    var sizeDraft by remember(current.defaultSize) { mutableFloatStateOf(current.defaultSize.toFloat()) }
    val draftDirty = uaDraft.trim() != current.customUserAgent
    val latestCurrent by rememberUpdatedState(current)
    val latestOnChange by rememberUpdatedState(onChange)
    val latestDraft by rememberUpdatedState(uaDraft)
    val sizePresets = browserSizePresets()

    fun commitCustomUa() {
        val cleaned = latestDraft.trim().take(BrowserSettings.MAX_UA_LENGTH)
        if (cleaned != latestCurrent.customUserAgent) {
            latestOnChange(latestCurrent.copy(customUserAgent = cleaned))
        }
    }

    // 面板关闭时把还没点「应用」的自定义 UA 草稿一并落盘，避免输入白费。
    DisposableEffect(Unit) {
        onDispose {
            if (latestDraft.trim() != latestCurrent.customUserAgent && latestCurrent.userAgentMode == BrowserSettings.UA_CUSTOM) {
                latestOnChange(latestCurrent.copy(customUserAgent = latestDraft.trim().take(BrowserSettings.MAX_UA_LENGTH)))
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        header?.invoke()
        // 偏好搜索引擎：地址栏 / 起始页搜索与智能体 browser(action=search) 共用。
        SettingsCard {
            SettingsSegmentBlock(
                title = VaporI18n.t("搜索引擎", "Search engine"),
                tabs = BrowserSearchEngine.entries.map { it.label },
                selectedIndex = BrowserSearchEngine.entries.indexOf(current.activeSearchEngine).coerceAtLeast(0),
                onSelect = { index ->
                    val engine = BrowserSearchEngine.entries.getOrNull(index) ?: return@SettingsSegmentBlock
                    if (engine.persisted == latestCurrent.searchEngine) return@SettingsSegmentBlock
                    latestOnChange(latestCurrent.copy(searchEngine = engine.persisted))
                },
            )
        }
        // 默认访问方式：电脑版会强制桌面 UA，适合手机版看不到全内容的网站；网页菜单里还能按标签临时切换。
        SettingsCard {
            SettingsSegmentBlock(
                title = VaporI18n.t("默认访问方式", "Default view"),
                tabs = listOf(VaporI18n.t("手机版", "Mobile"), VaporI18n.t("电脑版", "Desktop")),
                selectedIndex = if (current.defaultDesktopSite) 1 else 0,
                onSelect = { index ->
                    val desktop = index == 1
                    if (desktop == latestCurrent.defaultDesktopSite) return@SettingsSegmentBlock
                    latestOnChange(latestCurrent.copy(defaultDesktopSite = desktop))
                },
            )
        }
        SettingsCard {
            SettingsSegmentBlock(
                title = "User-Agent",
                tabs = browserUaTabs(),
                selectedIndex = uaIndex,
                onSelect = { index ->
                    val mode = BrowserSettings.UA_MODES.getOrNull(index) ?: return@SettingsSegmentBlock
                    if (mode == latestCurrent.userAgentMode) return@SettingsSegmentBlock
                    // 切走自定义前先收好草稿，下次选回自定义不用重敲。
                    val draft = latestDraft.trim().take(BrowserSettings.MAX_UA_LENGTH)
                    latestOnChange(
                        latestCurrent.copy(
                            userAgentMode = mode,
                            customUserAgent = if (draftDirty) draft else latestCurrent.customUserAgent,
                        ),
                    )
                },
            )
            }
        if (current.userAgentMode == BrowserSettings.UA_CUSTOM) {
            SettingsCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporText(
                        text = "自定义 UA",
                        style = SettingsTitleStyle,
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                    VaporTextField(
                        value = uaDraft,
                        onValueChange = { uaDraft = it.take(BrowserSettings.MAX_UA_LENGTH) },
                        placeholder = "粘贴或输入 User-Agent，留空回退系统默认",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                commitCustomUa()
                                focusManager.clearFocus()
                            },
                        ),
                        containerColor = VaporColors.ComposerSurface,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Spacer(modifier = Modifier.weight(1f))
                        VaporTextButton(
                            text = VaporI18n.t("应用", "Apply"),
                            enabled = draftDirty,
                            onClick = {
                                commitCustomUa()
                                focusManager.clearFocus()
                            },
                        )
                    }
                }
            }
        }
        SettingsCard {
            SettingsSegmentBlock(
                title = "常用档位",
                tabs = sizePresets.map { it.first },
                selectedIndex = sizePresets.indexOfFirst { it.second == current.defaultSize },
                onSelect = { index ->
                    val size = sizePresets.getOrNull(index)?.second ?: return@SettingsSegmentBlock
                    sizeDraft = size.toFloat()
                    if (size != latestCurrent.defaultSize) latestOnChange(latestCurrent.copy(defaultSize = size))
                },
            )
        }
        SettingsCard {
            SettingsSliderBlock(
                title = "默认大小",
                valueText = "${sizeDraft.roundToInt()}%",
                value = sizeDraft,
                valueRange = BrowserSettings.MIN_SIZE.toFloat()..BrowserSettings.MAX_SIZE.toFloat(),
                onValueChange = { sizeDraft = it.roundToInt().toFloat() },
                onValueChangeFinished = {
                    val next = sizeDraft.roundToInt().coerceIn(BrowserSettings.MIN_SIZE, BrowserSettings.MAX_SIZE)
                    if (next != latestCurrent.defaultSize) latestOnChange(latestCurrent.copy(defaultSize = next))
                },
                minLabel = "${BrowserSettings.MIN_SIZE}%",
                maxLabel = "${BrowserSettings.MAX_SIZE}%",
            )
        }
        }
}

/** 终端设置内容：终端预览 + 字体大小 + 行高（对 Android 终端和 Linux 沙盒同时生效）。 */
@Composable
internal fun TerminalSettingsBlocks(
    settings: TerminalSettings,
    onChange: (TerminalSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = settings.normalized()
    var fontDraft by remember(current.fontSize) { mutableFloatStateOf(current.fontSize) }
    var lineDraft by remember(current.lineHeight) { mutableFloatStateOf(current.lineHeight) }
    val latestCurrent by rememberUpdatedState(current)
    val latestOnChange by rememberUpdatedState(onChange)
    val fontPresets = terminalFontPresets()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 实时预览：终端底色 / 文字跟随当前配色方案（浅色白底墨字、深色近黑），字号 / 行高拖动时立即变化。
        SettingsCard(contentPadding = PaddingValues(0.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VaporColors.TerminalBackground)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                VaporText(
                    text = "user@android:/ $ echo \"Hello, Vapor\"\nHello, Vapor\nuser@android:/ $",
                    style = TextStyle(
                        fontFamily = VaporMono,
                        fontSize = fontDraft.sp,
                        lineHeight = (fontDraft * lineDraft).sp,
                        color = VaporColors.TerminalText,
                    ),
                    maxLines = 4,
                )
            }
        }
        SettingsCard {
            SettingsSegmentBlock(
                title = "常用字号",
                tabs = fontPresets.map { it.first },
                selectedIndex = fontPresets.indexOfFirst { it.second == current.fontSize },
                onSelect = { index ->
                    val size = fontPresets.getOrNull(index)?.second ?: return@SettingsSegmentBlock
                    fontDraft = size
                    if (size != latestCurrent.fontSize) latestOnChange(latestCurrent.copy(fontSize = size))
                },
            )
        }
        SettingsCard {
            SettingsSliderBlock(
                title = "字体大小",
                valueText = "${formatTerminalNumber(fontDraft)} sp",
                value = fontDraft,
                valueRange = TerminalSettings.MIN_FONT_SIZE..TerminalSettings.MAX_FONT_SIZE,
                onValueChange = { fontDraft = ((it * 2f).roundToInt() / 2f).coerceIn(TerminalSettings.MIN_FONT_SIZE, TerminalSettings.MAX_FONT_SIZE) },
                onValueChangeFinished = {
                    if (fontDraft != latestCurrent.fontSize) latestOnChange(latestCurrent.copy(fontSize = fontDraft))
                },
                minLabel = "${TerminalSettings.MIN_FONT_SIZE.toInt()} sp",
                maxLabel = "${TerminalSettings.MAX_FONT_SIZE.toInt()} sp",
            )
        }
        SettingsCard {
            SettingsSliderBlock(
                title = "行高",
                valueText = String.format(Locale.US, "%.2f", lineDraft),
                value = lineDraft,
                valueRange = TerminalSettings.MIN_LINE_HEIGHT..TerminalSettings.MAX_LINE_HEIGHT,
                onValueChange = { lineDraft = ((it * 100f).roundToInt() / 100f).coerceIn(TerminalSettings.MIN_LINE_HEIGHT, TerminalSettings.MAX_LINE_HEIGHT) },
                onValueChangeFinished = {
                    if (lineDraft != latestCurrent.lineHeight) latestOnChange(latestCurrent.copy(lineHeight = lineDraft))
                },
                minLabel = String.format(Locale.US, "%.2f", TerminalSettings.MIN_LINE_HEIGHT),
                maxLabel = String.format(Locale.US, "%.2f", TerminalSettings.MAX_LINE_HEIGHT),
            )
        }
        }
}

// ───────────────────────────── 底部弹层（浏览器 / 终端右下角入口） ─────────────────────────────

@Composable
internal fun BrowserSettingsSheet(
    settings: BrowserSettings,
    onChange: (BrowserSettings) -> Unit,
    onDismissRequest: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismissRequest) {
        VaporSheetHeader(title = "浏览器设置")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 18.dp),
        ) {
            BrowserSettingsBlocks(settings = settings, onChange = onChange)
        }
    }
}

@Composable
internal fun TerminalSettingsSheet(
    settings: TerminalSettings,
    onChange: (TerminalSettings) -> Unit,
    onDismissRequest: () -> Unit,
) {
    VaporSheet(onDismissRequest = onDismissRequest) {
        VaporSheetHeader(title = "终端设置")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 18.dp),
        ) {
            TerminalSettingsBlocks(settings = settings, onChange = onChange)
        }
    }
}

// ───────────────────────────── 设置 → 能力与性能 → 网络能力 / 终端（独立设置页） ─────────────────────────────

@Composable
fun TerminalSettingsScreen(
    settings: TerminalSettings,
    onChange: (TerminalSettings) -> Unit,
    onBack: () -> Unit,
) {
    VaporLazyPage(
        title = "终端",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "terminal-settings") {
            TerminalSettingsBlocks(settings = settings, onChange = onChange)
        }
    }
}