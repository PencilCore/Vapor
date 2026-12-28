// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.draw.clip
import androidx.compose.ui.window.PopupProperties
import com.pencilcore.vapor.orchestrator.PromptTemplate
import kotlinx.coroutines.delay
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporPressScale
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporMono
import studio.unl.vapor.ui.theme.VaporCorners

/**
 * 一条斜杠命令，分两类（对应 Pi 的命令模型）：
 * - [BuiltIn]：由宿主本地执行的内置命令，不进模型上下文（如 /name、/compact）。
 * - [Template]：Pi 风格的提示词模板（Markdown），发送时展开成提示词交给 agent。
 */
sealed interface SlashCommand {
    val name: String
    val description: String
    val argumentHint: String?

    data class BuiltIn(
        override val name: String,
        override val description: String,
        override val argumentHint: String? = null,
    ) : SlashCommand

    data class Template(val template: PromptTemplate) : SlashCommand {
        override val name: String get() = template.name
        override val description: String get() = template.description
        override val argumentHint: String? get() = template.argumentHint
    }
}

/**
 * 命令表：与 Pi 一致，内置命令由 harness 处理，提示词模板（随包 [BuiltinPromptTemplates]）
 * 以文件名注册为命令，在进入 agent 之前展开。只列出 Vapor 里真正可用的命令。
 */
object SlashCommands {
    /**
     * 只保留「界面上没有等价入口」的命令：模型 / 思考强度 / 新建 / 历史 / 复制 / 设置都有专门控件，
     * 不再占用斜杠面板。会话信息并入上下文球面板，其余操作交给对应页面。
     */
    val builtIns: List<SlashCommand.BuiltIn> = listOf(
        SlashCommand.BuiltIn("name", "设置或查看当前会话名", "[name]"),
        SlashCommand.BuiltIn("compact", "压缩当前上下文", "[instructions]"),
        SlashCommand.BuiltIn("goal", "查看或设置持续目标", "[<目标>|pause|resume|clear]"),
    )

    /** 展示顺序：提示词模板在前（plan 置顶），然后是内置命令。 */
    val all: List<SlashCommand> =
        BuiltinPromptTemplates.all().map { SlashCommand.Template(it) } + builtIns

    data class Invocation(val command: SlashCommand, val args: String)

    /** 把发出去的文本解析成命令调用；不是已知命令时返回 null（按普通消息处理）。 */
    fun parse(input: String): Invocation? {
        if (!input.startsWith("/")) return null
        val body = input.drop(1)
        if (body.isEmpty()) return null
        val separator = body.indexOfFirst { it.isWhitespace() }
        val name = if (separator < 0) body else body.substring(0, separator)
        val args = if (separator < 0) "" else body.substring(separator).trim()
        val command = all.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
        return Invocation(command, args)
    }

    /** 按已输入的前缀过滤命令；query 为空时返回全部。 */
    fun matching(query: String): List<SlashCommand> {
        val prefix = query.trimStart('/').trim()
        if (prefix.isEmpty()) return all
        return all.filter { it.name.startsWith(prefix, ignoreCase = true) }
    }

    /** 输入框文本若是正在输入的斜杠命令（"/" 开头且尚未出现空白），返回 "/" 之后的部分。 */
    fun queryOf(text: String): String? {
        if (!text.startsWith("/")) return null
        val body = text.drop(1)
        if (body.any { it.isWhitespace() }) return null
        return body
    }

    /** 命令用法，如 "/plan <任务>"；面板与帮助文案共用。 */
    fun usage(command: SlashCommand): String =
        "/${command.name}" + (command.argumentHint?.let { " $it" } ?: "")

    /** 技能直接调用的解析结果：/技能名 [附加要求]。 */
    data class SkillInvocation(val name: String, val args: String)

    /**
     * 斜杠面板「技能」分区：只保留启用中的技能。
     * query 为空时列出全部；否则先按名称前缀匹配，没有前缀命中再放宽到名称 / 描述包含，
     * 这样 "/usage" 能精准命中，"/定价" 也能找到 usage-cost。
     */
    fun matchingSkills(skills: List<OrchestrationSkillInfo>, query: String): List<OrchestrationSkillInfo> {
        val enabled = skills.filter { it.enabled }
        val prefix = query.trimStart('/').trim()
        if (prefix.isEmpty()) return enabled
        val byName = enabled.filter { it.name.startsWith(prefix, ignoreCase = true) }
        if (byName.isNotEmpty()) return byName
        return enabled.filter {
            it.name.contains(prefix, ignoreCase = true) || it.description.contains(prefix, ignoreCase = true)
        }
    }

    /**
     * 把发出去的文本解析成技能调用：/技能名 [附加要求]，名称忽略大小写且必须是启用中的技能。
     * 不是技能调用时返回 null（交给 [parse] 或按普通消息处理）。
     */
    fun parseSkill(input: String, skillNames: List<String>): SkillInvocation? {
        if (!input.startsWith("/")) return null
        val body = input.drop(1)
        if (body.isEmpty()) return null
        val separator = body.indexOfFirst { it.isWhitespace() }
        val name = if (separator < 0) body else body.substring(0, separator)
        val args = if (separator < 0) "" else body.substring(separator).trim()
        val match = skillNames.firstOrNull { it.equals(name, ignoreCase = true) } ?: return null
        return SkillInvocation(match, args)
    }

    /** 技能用法，如 "/usage-cost 看看这个月的花费"。 */
    fun usageOf(skill: OrchestrationSkillInfo): String = "/${skill.name} [附加要求]"
}

// ── 令牌（与模型弹层保持同一套弹层表面与描边）────────────────────────────────

private val SlashPanelMaxListHeight = 336.dp
private val SlashPanelEdge: Color get() = VaporColors.BorderSubtle
private val SlashRowPressed: Color get() = VaporColors.StateOverlayHover
private const val SlashRowHeight = 46

// ── 输入条上的斜杠按钮 ────────────────────────────────────────────────────────

/**
 * Composer slash trigger: 12dp corners, same height and surface language as the model pill;
 * background, border and glyph animate over 240ms when expanded.
 */
@Composable
fun ComposerSlashButton(
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = rememberVaporInteractionSource()
    val background by androidx.compose.animation.animateColorAsState(
        targetValue = if (expanded) VaporColors.PrimaryTint else VaporColors.StateOverlayHover,
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.Standard),
        label = "composerSlashBackground",
    )
    val borderColor by androidx.compose.animation.animateColorAsState(
        targetValue = if (expanded) VaporColors.Primary.copy(alpha = 0.55f) else VaporColors.BorderSubtle,
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.Standard),
        label = "composerSlashBorder",
    )
    val labelColor by androidx.compose.animation.animateColorAsState(
        targetValue = if (expanded) VaporColors.Primary else VaporColors.OnSurfaceVariant,
        animationSpec = tween(VaporMotion.DurationSymbol, easing = VaporMotion.Standard),
        label = "composerSlashLabel",
    )
    Box(
        modifier = modifier
            .size(36.dp)
            .vaporPressScale(interactionSource)
            .clip(VaporCorners.Soft)
            .background(background)
            .border(1.dp, borderColor, VaporCorners.Soft)
            .vaporClickable(interactionSource, onClick = onClick)
            .semantics { contentDescription = VaporI18n.localize("斜杠命令") },
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = "/",
            style = TextStyle(
                fontFamily = VaporMono,
                fontSize = 17.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = labelColor,
            maxLines = 1,
        )
    }
}

// ── 命令弹层 ──────────────────────────────────────────────────────────────────

/**
 * 输入框上方的斜杠命令面板（版式与 ComposerModelPopup 一致）：
 * Anchored above the composer like ComposerModelPopup: solid surface with a 12dp corner border.
 * [focusable] true dismisses on outside tap (button-launched); false keeps composer focus (typed "/").
 */
@Composable
fun ComposerSlashPopup(
    anchorLeftPx: Int,
    anchorTopPx: Int,
    anchorWidthPx: Int,
    query: String,
    focusable: Boolean = true,
    onSelect: (SlashCommand) -> Unit,
    onDismissRequest: () -> Unit,
    skills: List<OrchestrationSkillInfo> = emptyList(),
    selectedSkills: List<String> = emptyList(),
    onToggleSkill: (String) -> Unit = {},
    /** 新建页首屏「/」按钮打开的弹层：固定高度 [ComposerIntroPopupHeight]，并独立悬浮在屏幕垂直中央（手打 "/" 补全面板保持原样）。 */
    floatCentered: Boolean = false,
) {
    val commands = remember(query) { SlashCommands.matching(query) }
    val visibleSkills = remember(query, skills) { SlashCommands.matchingSkills(skills, query) }
    var entered by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    LaunchedEffect(closing) {
        if (closing) {
            delay(160)
            onDismissRequest()
        }
    }
    val shown = entered && !closing
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(if (shown) 150 else 110, easing = LinearEasing),
        label = "slashPanelAlpha",
    )
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (shown) 260 else 160,
            easing = if (shown) VaporMotion.EmphDecelerate else VaporMotion.EmphAccelerate,
        ),
        label = "slashPanelProgress",
    )
    val density = LocalDensity.current
    // 与模型弹层同一套规则：按输入框卡片实测宽度 / 左右沿对齐；普通模式底部紧贴卡片顶边，
    // floatCentered 时垂直中心对齐屏幕中心（宽度按 px 定宽，见 composerPopupWidthPx 的说明）。
    val positionProvider = remember(anchorLeftPx, anchorTopPx, anchorWidthPx, density, floatCentered) {
        InputPopupPositionProvider(
            anchorLeftPx = anchorLeftPx,
            anchorWidthPx = anchorWidthPx,
            inputContainerTopPx = anchorTopPx,
            popupMarginPx = with(density) { ComposerPopupVerticalGap.roundToPx() },
            centerVertical = floatCentered,
        )
    }
    val requestClose = { if (!closing) closing = true }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = { requestClose() },
        properties = PopupProperties(focusable = focusable),
    ) {
        Column(
            modifier = Modifier
                .composerPopupWidthPx(anchorWidthPx)
                .then(if (floatCentered) Modifier.height(ComposerIntroPopupHeight) else Modifier)
                .graphicsLayer {
                    this.alpha = alpha
                    val s = 0.98f + 0.02f * progress
                    scaleX = s
                    scaleY = s
                    translationY = (1f - progress) * 10.dp.toPx()
                    transformOrigin = if (floatCentered) TransformOrigin(0.5f, 0.5f) else TransformOrigin(0f, 1f)
                }
                .clip(VaporCorners.Soft)
                .background(VaporColors.PopoverSurface)
                .border(1.dp, SlashPanelEdge, VaporCorners.Soft)
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporText(
                    text = "命令",
                    style = VaporType.Caption.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp,
                    ),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.weight(1f))
                VaporText(
                    text = if (visibleSkills.isEmpty()) {
                        commands.size.toString()
                    } else {
                        "${commands.size} 命令 · ${visibleSkills.size} 技能"
                    },
                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            }

            if (commands.isEmpty() && visibleSkills.isEmpty()) {
                VaporText(
                    text = "没有匹配的命令或技能",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                    style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (floatCentered) Modifier.weight(1f) else Modifier.heightIn(max = SlashPanelMaxListHeight))
                        .verticalScroll(rememberScrollState()),
                ) {
                    commands.forEachIndexed { index, command ->
                        SlashCommandRow(
                            command = command,
                            index = index,
                            closing = closing,
                            onClick = { onSelect(command) },
                        )
                    }
                    if (visibleSkills.isNotEmpty()) {
                        if (commands.isNotEmpty()) Spacer(modifier = Modifier.height(6.dp))
                        VaporText(
                            text = "技能",
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
                            style = VaporType.Caption.copy(
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.6.sp,
                            ),
                            color = VaporColors.OnSurfaceVariant,
                            maxLines = 1,
                        )
                        visibleSkills.forEachIndexed { index, skill ->
                            SlashSkillRow(
                                skill = skill,
                                selected = skill.name in selectedSkills,
                                index = commands.size + index,
                                closing = closing,
                                onClick = { onToggleSkill(skill.name) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlashSkillRow(
    skill: OrchestrationSkillInfo,
    selected: Boolean,
    index: Int,
    closing: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = rememberVaporInteractionSource()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val delayMillis = minOf(index, 6) * 22L
        if (delayMillis > 0) delay(delayMillis)
        shown = true
    }
    val enter by animateFloatAsState(
        targetValue = if (shown && !closing) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (closing) 100 else 220,
            easing = VaporMotion.EmphDecelerate,
        ),
        label = "slashSkillRowEnter",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = enter
                translationY = (1f - enter) * 6.dp.toPx()
            }
            .height(SlashRowHeight.dp)
            .then(Modifier.vaporPressOverlay(interactionSource, color = SlashRowPressed))
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(horizontal = 8.dp)
            .semantics { contentDescription = VaporI18n.localize("技能 ${SlashCommands.usageOf(skill)}") },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .background(if (selected) VaporColors.PrimaryTint else VaporColors.StateOverlayHover),
            contentAlignment = Alignment.Center,
        ) {
            VaporText(
                text = if (selected) "✓" else "/",
                style = TextStyle(
                    fontFamily = VaporMono,
                    fontSize = 15.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = if (selected) VaporColors.Primary else VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
        VaporText(
            text = skill.name,
            modifier = Modifier.weight(1f),
            style = VaporType.BodySmall.copy(
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

/**
 * 输入框上方的已选技能条：每个技能一个可移除的胶囊，发送后自动清空。
 * 没有任何选中时不占位。
 */
@Composable
fun ComposerSkillChips(
    skills: List<String>,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (skills.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaporText(
            text = "技能",
            style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold),
            color = VaporColors.TextTertiary,
            maxLines = 1,
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            skills.forEach { name ->
                val interactionSource = rememberVaporInteractionSource()
                Row(
                    modifier = Modifier
                        .vaporPressOverlay(interactionSource, color = SlashRowPressed)
                        .vaporClickable(interactionSource, onClick = { onRemove(name) })
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.PrimaryTint)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .semantics { contentDescription = VaporI18n.localize("移除技能 $name") },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    VaporText(
                        text = name,
                        style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
                        color = VaporColors.Primary,
                        maxLines = 1,
                    )
                    VaporText(
                        text = "×",
                        style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold),
                        color = VaporColors.Primary,
                        maxLines = 1,
                    )
                }
            }
        }
        val clearInteraction = rememberVaporInteractionSource()
        VaporText(
            text = "清空",
            modifier = Modifier
                .vaporPressOverlay(clearInteraction)
                .vaporClickable(clearInteraction, onClick = onClear)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun SlashCommandRow(
    command: SlashCommand,
    index: Int,
    closing: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = rememberVaporInteractionSource()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val delayMillis = minOf(index, 6) * 22L
        if (delayMillis > 0) delay(delayMillis)
        shown = true
    }
    val enter by animateFloatAsState(
        targetValue = if (shown && !closing) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (closing) 100 else 220,
            easing = VaporMotion.EmphDecelerate,
        ),
        label = "slashCommandRowEnter",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = enter
                translationY = (1f - enter) * 6.dp.toPx()
            }
            .height(SlashRowHeight.dp)
            .then(Modifier.vaporPressOverlay(interactionSource, color = SlashRowPressed))
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(horizontal = 8.dp)
            .semantics { contentDescription = VaporI18n.localize("命令 ${SlashCommands.usage(command)}：${command.description}") },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .background(
                    if (command is SlashCommand.Template) VaporColors.PrimaryTint else VaporColors.StateOverlayHover,
                ),
            contentAlignment = Alignment.Center,
        ) {
            VaporText(
                text = "/",
                style = TextStyle(
                    fontFamily = VaporMono,
                    fontSize = 15.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = if (command is SlashCommand.Template) VaporColors.Primary else VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VaporText(
                    text = command.name,
                    style = VaporType.BodySmall.copy(
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                )
                val hint = command.argumentHint
                if (!hint.isNullOrBlank()) {
                    VaporText(
                        text = hint,
                        style = TextStyle(
                            fontFamily = VaporMono,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        ),
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}