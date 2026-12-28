// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.chat.LocalChatLeadingRatio
import studio.unl.vapor.chat.chatLeading
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/** 界面缩放常用档位（倍率）：tap 即跳转，滑杆可继续细调。 */
private val UiScalePresets = listOf(
    "偏小" to 0.85f,
    "标准" to 1.00f,
    "偏大" to 1.15f,
    "特大" to 1.25f,
)

/** 字体大小常用档位（倍率）。 */
private val FontScalePresets = listOf(
    "偏小" to 0.90f,
    "标准" to 1.00f,
    "偏大" to 1.15f,
    "特大" to 1.35f,
)

/** 聊天正文行距常用档位（sp）：点一下就能跳到常见取值，滑杆可继续细调。 */
private val ChatLeadingPresets = listOf(
    "偏紧" to 28f,
    "标准" to 29f,
    "宽松" to 30f,
    "舒展" to 32f,
)

/** 设置首页入口的摘要：只保留两个百分比，如「100% · 100%」。 */
internal fun displayScaleSummary(settings: AppearanceSettings): String =
    "${formatScalePercent(settings.uiScale)} · ${formatScalePercent(settings.fontScale)}"

/**
 * 设置 → 交互 → 显示与文字：原「界面与字体」与「聊天行距」两页合并为一页，少一个设置条目。
 * - 界面缩放：一根滑杆调界面整体缩放（dp）；
 * - 字体大小：一根滑杆调字体大小（仅文字）；
 * - 聊天行距：一根滑杆调聊天正文行高（16sp 基准），通过 [LocalChatLeadingRatio] 套到所有聊天文字上
 *   （用户气泡、助手正文、思考、通知、命令输出、工具详情），各字号按同一比例缩放；
 * - 思考过程：分档滑块选工作过程的默认展开方式（全折叠 / 思考时显示 / 仅显示阶段文本 / 全显示），点选即保存。
 * 前三根滑杆都只改草稿值、松手才提交，避免缩放后的整页在拖动过程中来回跳；顶部预览卡片按草稿实时换算字号与行高。
 */
@Composable
fun DisplayTextSettingsScreen(
    settings: AppearanceSettings,
    onChange: (AppearanceSettings) -> Unit,
    onBack: () -> Unit,
) {
    var uiDraft by remember(settings.uiScale) { mutableFloatStateOf(settings.uiScale) }
    var fontDraft by remember(settings.fontScale) { mutableFloatStateOf(settings.fontScale) }
    var leadingDraft by remember(settings.chatLineHeight) { mutableFloatStateOf(settings.chatLineHeight) }
    val uiPresetIndex = UiScalePresets.indexOfFirst { it.second == uiDraft }
    val fontPresetIndex = FontScalePresets.indexOfFirst { it.second == fontDraft }
    val leadingPresetIndex = ChatLeadingPresets.indexOfFirst { it.second == leadingDraft }
    // 预览卡片本身已经活在「已提交」的缩放下，这里按草稿与已提交的比值二次换算，
    // 让预览在任何缩放组合下都准确反映草稿对应的实际字号。
    val committed = (settings.uiScale * settings.fontScale).takeIf { it > 0f } ?: 1f
    val previewRatio = (uiDraft * fontDraft) / committed
    val leadingRatio = leadingDraft / CHAT_BASE_FONT_SP
    val previewStyle = VaporType.ChatAnswer.copy(fontSize = (CHAT_BASE_FONT_SP * previewRatio).sp)

    fun commitUi(value: Float) {
        val normalized = normalizeUiScale(value)
        uiDraft = normalized
        if (normalized != settings.uiScale) onChange(settings.copy(uiScale = normalized))
    }

    fun commitFont(value: Float) {
        val normalized = normalizeFontScale(value)
        fontDraft = normalized
        if (normalized != settings.fontScale) onChange(settings.copy(fontScale = normalized))
    }

    fun commitLeading(value: Float) {
        val normalized = normalizeChatLineHeight(value)
        leadingDraft = normalized
        if (normalized != settings.chatLineHeight) onChange(settings.copy(chatLineHeight = normalized))
    }

    VaporLazyPage(
        title = "显示与文字",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-preview") {
            VaporGroupTitle(
                title = "实时预览",
                aside = "${formatScalePercent(uiDraft)} · ${formatScalePercent(fontDraft)}",
                ghost = VaporGhostIcons.Screen,
            )
        }
        item(key = "preview") {
            SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)) {
                CompositionLocalProvider(LocalChatLeadingRatio provides leadingRatio) {
                    VaporText(
                        text = "生活就像一场旅行，不在乎目的地，而在乎沿途的风景以及看风景的心情。",
                        style = previewStyle.chatLeading(),
                        color = VaporColors.OnSurface,
                    )
                }
            }
        }
        item(key = "group-ui-scale") {
            VaporGroupTitle(
                title = "界面缩放",
                aside = formatScalePercent(uiDraft),
                ghost = VaporGhostIcons.Tune,
            )
        }
        item(key = "ui-scale-tabs") {
            SettingsCard {
                SettingsSegmentBlock(
                    title = "常用档位",
                    tabs = UiScalePresets.map { it.first },
                    selectedIndex = uiPresetIndex,
                    onSelect = { index -> commitUi(UiScalePresets[index].second) },
                )
                SettingsRowDivider()
                SettingsSliderBlock(
                    title = "界面缩放",
                    valueText = formatScalePercent(uiDraft),
                    value = uiDraft,
                    valueRange = MIN_UI_SCALE..MAX_UI_SCALE,
                    onValueChange = { uiDraft = normalizeUiScale(it) },
                    onValueChangeFinished = { commitUi(uiDraft) },
                    minLabel = formatScalePercent(MIN_UI_SCALE),
                    maxLabel = formatScalePercent(MAX_UI_SCALE),
                )
            }
        }
        item(key = "group-font-scale") {
            VaporGroupTitle(
                title = "字体大小",
                aside = formatScalePercent(fontDraft),
                ghost = VaporGhostIcons.Tune,
            )
        }
        item(key = "font-scale-tabs") {
            SettingsCard {
                SettingsSegmentBlock(
                    title = "常用档位",
                    tabs = FontScalePresets.map { it.first },
                    selectedIndex = fontPresetIndex,
                    onSelect = { index -> commitFont(FontScalePresets[index].second) },
                )
                SettingsRowDivider()
                SettingsSliderBlock(
                    title = "字体大小",
                    valueText = formatScalePercent(fontDraft),
                    value = fontDraft,
                    valueRange = MIN_FONT_SCALE..MAX_FONT_SCALE,
                    onValueChange = { fontDraft = normalizeFontScale(it) },
                    onValueChangeFinished = { commitFont(fontDraft) },
                    minLabel = formatScalePercent(MIN_FONT_SCALE),
                    maxLabel = formatScalePercent(MAX_FONT_SCALE),
                )
            }
        }
        item(key = "group-chat-leading") {
            VaporGroupTitle(
                title = "聊天行距",
                aside = "${chatLineHeightLabel(leadingDraft)} · ${formatChatLineHeight(leadingDraft)}",
                ghost = VaporGhostIcons.Tune,
            )
        }
        item(key = "leading-tabs") {
            SettingsCard {
                SettingsSegmentBlock(
                    title = "常用档位",
                    tabs = ChatLeadingPresets.map { it.first },
                    selectedIndex = leadingPresetIndex,
                    onSelect = { index -> commitLeading(ChatLeadingPresets[index].second) },
                )
                SettingsRowDivider()
                SettingsSliderBlock(
                    title = "正文行高",
                    valueText = formatChatLineHeight(leadingDraft),
                    value = leadingDraft,
                    valueRange = MIN_CHAT_LINE_HEIGHT_SP..MAX_CHAT_LINE_HEIGHT_SP,
                    onValueChange = { leadingDraft = normalizeChatLineHeight(it) },
                    onValueChangeFinished = { commitLeading(leadingDraft) },
                    minLabel = formatChatLineHeight(MIN_CHAT_LINE_HEIGHT_SP),
                    maxLabel = formatChatLineHeight(MAX_CHAT_LINE_HEIGHT_SP),
                )
            }
        }
        val thinkingMode = settings.thinkingMode
        item(key = "group-thinking-display") {
            VaporGroupTitle(
                title = "思考过程",
                aside = thinkingMode.label,
                ghost = VaporGhostIcons.Sparkle,
            )
        }
        item(key = "thinking-display") {
            SettingsCard {
                SettingsStepSliderBlock(
                    title = "默认展开方式",
                    valueText = thinkingMode.label,
                    labels = ThinkingDisplay.entries.map { it.label },
                    selectedIndex = thinkingMode.ordinal,
                    onSelect = { index ->
                        val mode = ThinkingDisplay.entries[index]
                        if (mode != thinkingMode) onChange(settings.copy(thinkingDisplay = mode.persistedValue))
                    },
                )
            }
        }
        item(key = "group-chat-avatars") {
            VaporGroupTitle(
                title = "聊天头像",
                aside = if (settings.chatShowAvatars) "已开启" else null,
                ghost = VaporGhostIcons.Group,
            )
        }
        item(key = "chat-avatars") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "在聊天中显示头像",
                    subtitle = "仅在聊天页：对方消息上方显示人格头像，你的消息右侧显示你的头像（左右分列）",
                    checked = settings.chatShowAvatars,
                    onCheckedChange = { enabled ->
                        if (enabled != settings.chatShowAvatars) onChange(settings.copy(chatShowAvatars = enabled))
                    },
                )
            }
        }
        if (settings.uiScale != DEFAULT_UI_SCALE ||
            settings.fontScale != DEFAULT_FONT_SCALE ||
            settings.chatLineHeight != DEFAULT_CHAT_LINE_HEIGHT_SP ||
            settings.thinkingMode != ThinkingDisplay.EXPANDED ||
            settings.chatShowAvatars
        ) {
            item(key = "reset") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "恢复默认",
                        showChevron = false,
                        onClick = {
                            uiDraft = DEFAULT_UI_SCALE
                            fontDraft = DEFAULT_FONT_SCALE
                            leadingDraft = DEFAULT_CHAT_LINE_HEIGHT_SP
                            onChange(
                                settings.copy(
                                    uiScale = DEFAULT_UI_SCALE,
                                    fontScale = DEFAULT_FONT_SCALE,
                                    chatLineHeight = DEFAULT_CHAT_LINE_HEIGHT_SP,
                                    thinkingDisplay = ThinkingDisplay.EXPANDED.persistedValue,
                                    chatShowAvatars = false,
                                ),
                            )
                        },
                    )
                }
            }
        }
    }
}