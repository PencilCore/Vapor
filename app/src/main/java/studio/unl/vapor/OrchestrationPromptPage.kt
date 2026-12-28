// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.android.PermissionTier
import com.pencilcore.vapor.orchestrator.ContextCompactor
import com.pencilcore.vapor.orchestrator.Skill
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporPageHost
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSlider
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.work.specOf
import studio.unl.vapor.work.toolDisplayName
import studio.unl.vapor.work.toolCategoryLabel as workToolGroupLabel
import studio.unl.vapor.workspace.LinuxSandboxSettingsScreen

@Composable
internal fun PromptPage(viewModel: ChatViewModel, onBack: () -> Unit) {
    val snapshot = viewModel.promptSnapshot()
    val sections = snapshot.sections
    val skipped = snapshot.skipped
    val preview = snapshot.preview
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var expandedIds by remember { mutableStateOf(emptySet<String>()) }
    val previewTokens = ContextCompactor.estimateTextTokens(preview)
    val promptChars = preview.length

    VaporLazyPage(
        title = "提示词",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        actions = {
            VaporTextButton(text = "复制", onClick = { context.copyToClipboard(preview) })
        },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "prompt-tabs") {
            SettingsCard {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                    VaporSegmentedTabs(
                        tabs = listOf("分段 ${sections.size}", "拼装预览"),
                        selectedIndex = tab,
                        onSelect = { tab = it },
                        small = true,
                    )
                }
            }
        }
        if (tab == 0) {
            if (sections.isEmpty()) {
                item(key = "prompt-empty") {
                    VaporEmptyState(title = "还没有提示词分段", subtitle = "当前模式没有拼装任何系统提示词分段")
                }
            } else {
                item(key = "prompt-group") {
                    VaporGroupTitle(
                        title = "提示词分段",
                        aside = "${sections.size} 段 · $promptChars 字符",
                        ghost = VaporGhostIcons.Sparkle,
                    )
                }
                item(key = "prompt-sections") {
                    SettingsCard {
                        Column {
                            sections.forEachIndexed { index, section ->
                                val expanded = section.id in expandedIds
                                PromptSectionBlock(
                                    index = index + 1,
                                    section = section,
                                    expanded = expanded,
                                    onToggle = {
                                        expandedIds = if (expanded) expandedIds - section.id else expandedIds + section.id
                                    },
                                )
                                if (index != sections.lastIndex) SettingsRowDivider()
                            }
                        }
                    }
                }
            }
            if (skipped.isNotEmpty()) {
                item(key = "prompt-skipped-group") {
                    VaporGroupTitle(
                        title = "未参与本次拼装",
                        aside = "${skipped.size} 段",
                        ghost = VaporGhostIcons.Sparkle,
                    )
                }
                item(key = "prompt-skipped-note") {
                    VaporText(
                        text = "「分段」只列当前会话实际拼进系统提示词的内容，与「拼装预览」逐段对应；下面这些已注册分段因为当前模式或工具开关没有参与，所以预览里看不到。",
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                    )
                }
                item(key = "prompt-skipped") {
                    SettingsCard {
                        Column {
                            skipped.forEachIndexed { index, section ->
                                SkippedPromptBlock(index = index + 1, section = section)
                                if (index != skipped.lastIndex) SettingsRowDivider()
                            }
                        }
                    }
                }
            }
        } else {
            item(key = "preview-group") {
                VaporGroupTitle(
                    title = "系统提示词",
                    aside = "${preview.length} 字符 · 约 $previewTokens tokens",
                    ghost = VaporGhostIcons.Sparkle,
                )
            }
            item(key = "preview") {
                SettingsCard {
                    VaporText(
                        text = preview.ifBlank { "（空）" },
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        style = VaporType.Code,
                        color = VaporColors.OnSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PromptSectionBlock(
    index: Int,
    section: OrchestrationPromptSection,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val content = section.content.trim()
    val long = content.length > PROMPT_SECTION_COLLAPSE_CHARS
    val title = promptSectionTitle(section)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = if (long) 4.dp else 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.SurfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                VaporText(
                    text = index.toString(),
                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold),
                    color = VaporColors.Primary,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = title,
                    style = OrchestrationRowTitle,
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                VaporText(
                    text = buildString {
                        if (title != section.id) append(section.id).append(" · ")
                        append("priority ").append(section.priority)
                        if (!section.title.isNullOrBlank()) append(" · ## ").append(section.title)
                        if (section.requiresTools.isNotEmpty()) {
                            append(" · 按需：").append(section.requiresTools.joinToString("/"))
                        }
                    },
                    style = VaporType.MonoSmall.copy(fontSize = 11.sp, lineHeight = 15.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            VaporText(
                text = "${content.length} 字",
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(8.dp))
        VaporText(
            text = content.ifBlank { "（空段，不参与拼装）" },
            style = OrchestrationBody,
            color = if (content.isBlank()) VaporColors.TextTertiary else VaporColors.OnSurfaceVariant,
            maxLines = if (expanded || !long) Int.MAX_VALUE else PROMPT_SECTION_COLLAPSED_LINES,
            overflow = TextOverflow.Ellipsis,
        )
        if (long) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                VaporTextButton(
                    text = if (expanded) "收起" else "展开全文",
                    onClick = onToggle,
                    modifier = Modifier.offset(x = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun SkippedPromptBlock(
    index: Int,
    section: OrchestrationSkippedSection,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.SurfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                VaporText(
                    text = index.toString(),
                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold),
                    color = VaporColors.TextTertiary,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = promptSectionTitle(section.id, section.title),
                    style = OrchestrationRowTitle,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                VaporText(
                    text = buildString {
                        append(section.id).append(" · priority ").append(section.priority)
                        if (!section.title.isNullOrBlank()) append(" · ## ").append(section.title)
                    },
                    style = VaporType.MonoSmall.copy(fontSize = 11.sp, lineHeight = 15.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            VaporText(
                text = "未参与",
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(4.dp))
        VaporText(
            text = "原因：${section.reason}",
            style = VaporType.Caption,
            color = VaporColors.TextTertiary,
        )
    }
}

private const val PROMPT_SECTION_COLLAPSE_CHARS = 200
private const val PROMPT_SECTION_COLLAPSED_LINES = 5
internal fun promptSectionTitle(section: OrchestrationPromptSection): String =
    promptSectionTitle(section.id, section.title)

internal fun promptSectionTitle(id: String, title: String?): String {
    val localized = when (id) {
        "identity" -> "身份设定"
        "principles" -> "行为原则"
        "style" -> "回复风格"
        "boundaries" -> "行为边界"
        "input_handling" -> "输入容错"
        "environment" -> "运行环境"
        "voice_policy" -> "朗读规则"
        "memory_policy" -> "记忆与用户画像"
        "vapor_policy" -> "手机操作规则"
        "web_policy" -> "联网规则"
        "skills" -> "技能索引"
        "tools_on_demand" -> "按需工具索引"
        "persona" -> "人格"
        "chat_only" -> "聊天模式"
        "tools_disabled" -> "工具开关说明"
        else -> null
    }
    return localized ?: title?.takeIf { it.isNotBlank() } ?: id
}
