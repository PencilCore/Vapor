// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.Json
import studio.unl.vapor.chat.ChatActionMenu
import studio.unl.vapor.chat.ChatGlyphs
import studio.unl.vapor.chat.ChatIconAction
import studio.unl.vapor.chat.ChatMenuAction
import studio.unl.vapor.chat.chatLeading
import studio.unl.vapor.chat.chatPress
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.chat.rememberCopiedFlag
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

private const val OutputLineCap = 12

/** 工具详情：按工具类型展示参数（命令式 / 链接 / 键值两列）与输出（终端等宽 / 键值列表 / JSON）。 */
@Composable
internal fun CallDetail(step: ToolStep) {
    val spec = specOf(step.toolName)
    val entries = remember(step.command) { parseArgumentEntries(step.command) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 8.dp, end = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            spec.argStyle == ToolArgStyle.Command -> {
                val command = entries.firstOrNull { it.first == "command" }?.second ?: step.command
                if (!command.isNullOrBlank()) {
                    CopyableDetailBox(
                        caption = "命令",
                        content = command,
                        mono = true,
                        collapsible = false,
                    )
                }
            }
            entries.isNotEmpty() -> {
                val url = entries.firstOrNull { it.first == "url" || it.first == "uri" }?.second
                if (spec.argStyle == ToolArgStyle.Url && !url.isNullOrBlank()) {
                    CopyableDetailBox(
                        caption = "链接",
                        content = url,
                        mono = false,
                        collapsible = false,
                    )
                } else {
                    KeyValueDetailBox(
                        caption = "参数",
                        entries = entries,
                        copyText = step.command ?: entries.joinToString("\n") { "${it.first}：${it.second}" },
                    )
                }
            }
            !step.command.isNullOrBlank() -> {
                CopyableDetailBox(
                    caption = "参数",
                    content = step.command,
                    mono = true,
                    collapsible = false,
                )
            }
        }
        val payload = step.resultSummary?.takeIf(String::isNotBlank)
        if (payload != null) {
            val failed = step.status == ToolStatus.Failed
            val prettyJson = if (!failed && spec.resultStyle != ToolResultStyle.Terminal) prettyJsonOrNull(payload) else null
            CopyableDetailBox(
                caption = if (failed) "错误输出" else "输出",
                content = prettyJson ?: payload,
                mono = !failed && (spec.resultStyle == ToolResultStyle.Terminal || prettyJson != null),
                collapsible = true,
            )
        }
    }
}

private val PrettyJson = Json { prettyPrint = true }

private fun prettyJsonOrNull(raw: String): String? {
    val text = raw.trim()
    if (!(text.startsWith("{") && text.endsWith("}")) && !(text.startsWith("[") && text.endsWith("]"))) return null
    return runCatching {
        val element = Json.parseToJsonElement(text)
        PrettyJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), element)
    }.getOrNull()?.takeIf { it != text }
}

/** 参数的两列键值卡片：左列字段名，右列值，可整段复制。 */
@Composable
private fun KeyValueDetailBox(
    caption: String,
    entries: List<Pair<String, String>>,
    copyText: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val copied = rememberCopiedFlag()
    val frame = Modifier
        .fillMaxWidth()
        .clip(VaporCorners.Soft)
        .background(VaporColors.ComposerSurface.copy(alpha = 0.92f))
        .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)

    Column(modifier = modifier.then(frame)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporText(
                text = caption,
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            ChatIconAction(
                icon = if (copied.show) ChatGlyphs.Copied else ChatGlyphs.Copy,
                contentDescription = VaporI18n.localize(if (copied.show) "已复制" else "复制$caption"),
                tint = if (copied.show) VaporColors.Success else VaporColors.OnSurfaceVariant.copy(alpha = 0.8f),
                buttonSize = 32.dp,
                iconSize = 14.dp,
                onClick = { if (context.copyToClipboard(copyText)) copied.trigger() },
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .height(0.5.dp)
                .background(VaporColors.OutlineVariant),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            entries.forEach { (key, value) ->
                Row(verticalAlignment = Alignment.Top) {
                    VaporText(
                        text = key,
                        style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = VaporColors.TextTertiary,
                        modifier = Modifier.width(76.dp),
                    )
                    VaporText(
                        text = value.ifBlank { "（空）" },
                        style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 18.sp).chatLeading(),
                        color = VaporColors.OnSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/**
 * 工具调用参数 / 输出的文本块：
 * - 标题栏右侧有复制按钮（带短暂对勾反馈）；
 * - 长按正文弹出玻璃菜单可整段复制；
 * - [collapsible] 为 true 时超过 [OutputLineCap] 行的输出默认折叠，点正文或标题可展开 / 收起。
 */
@Composable
private fun CopyableDetailBox(
    caption: String,
    content: String,
    mono: Boolean,
    collapsible: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val copied = rememberCopiedFlag()
    var menuAt by remember(content) { mutableStateOf<Offset?>(null) }
    var expanded by remember(content) { mutableStateOf(false) }
    val actions = remember(content) {
        listOf(
            ChatMenuAction(label = "复制", icon = ChatGlyphs.Copy) {
                context.copyToClipboard(content)
            },
        )
    }
    val lineCount = remember(content) { content.count { it == '\n' } + 1 }
    val foldable = collapsible && lineCount > OutputLineCap
    val frame = Modifier
        .fillMaxWidth()
        .background(if (mono) VaporColors.Surface else VaporColors.SurfaceContainer)
        .then(if (mono) Modifier.border(1.dp, VaporColors.OutlineVariant) else Modifier)

    Column(modifier = modifier.then(frame)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (foldable) Modifier.clickable { expanded = !expanded } else Modifier)
                .padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporText(
                text = if (foldable) "$caption · ${if (expanded) "收起" else "展开"}" else caption,
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            ChatIconAction(
                icon = if (copied.show) ChatGlyphs.Copied else ChatGlyphs.Copy,
                contentDescription = VaporI18n.localize(if (copied.show) "已复制" else "复制$caption"),
                tint = if (copied.show) VaporColors.Success else VaporColors.OnSurfaceVariant.copy(alpha = 0.8f),
                buttonSize = 32.dp,
                iconSize = 14.dp,
                onClick = { if (context.copyToClipboard(content)) copied.trigger() },
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .height(0.5.dp)
                .background(VaporColors.OutlineVariant),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .chatPress(
                    onTap = if (foldable) ({ expanded = !expanded }) else null,
                    onLongPress = { point ->
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuAt = point
                    },
                ),
        ) {
            if (mono) {
                VaporText(
                    text = content,
                    style = VaporType.Code.chatLeading(),
                    color = VaporColors.OnSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            } else {
                VaporText(
                    text = content,
                    style = VaporType.Caption.chatLeading(),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = if (expanded || !foldable) Int.MAX_VALUE else OutputLineCap,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
            menuAt?.let { point ->
                ChatActionMenu(
                    pressPoint = point,
                    actions = actions,
                    onDismiss = { menuAt = null },
                )
            }
        }
    }
}