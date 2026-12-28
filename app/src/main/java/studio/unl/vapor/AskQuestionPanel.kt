// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/**
 * ask_question 的作答状态：1–4 个问题逐个推进，选项选择与自定义回答都记在同一个状态里；
 * 自定义回答由底部主输入框提交，点进会话后上滑面板只负责展示问题与选项列表。
 */
@Stable
internal class AskQuestionDraftState(pending: PendingAskQuestion) {
    val pendingId: Long = pending.id
    val questions: List<AskQuestionItem> = pending.questions
    var index by mutableIntStateOf(0)
        private set
    val selections = mutableStateListOf<Set<String>>().apply {
        repeat(questions.size) { add(emptySet()) }
    }
    private val answers = mutableStateListOf<AskAnswer?>().apply {
        repeat(questions.size) { add(null) }
    }

    val currentQuestion: AskQuestionItem?
        get() = questions.getOrNull(index)
    val currentSelected: Set<String>
        get() = selections.getOrNull(index).orEmpty()
    val isLast: Boolean
        get() = index == questions.lastIndex
    val canGoBack: Boolean
        get() = index > 0

    fun toggleOption(label: String) {
        val q = currentQuestion ?: return
        val current = selections.getOrNull(index).orEmpty()
        selections[index] = if (q.multiSelect) {
            if (label in current) current - label else current + label
        } else {
            setOf(label)
        }
    }

    /** 提交当前问题已勾选的选项；最后一题完成时回调全部答案，否则前进到下一题。 */
    fun submitSelected(onComplete: (List<AskAnswer>) -> Unit) {
        val q = currentQuestion ?: return
        val selected = currentSelected.toList()
        if (selected.isEmpty()) return
        answers[index] = AskAnswer(question = q.question, header = q.header, selected = selected)
        if (isLast) onComplete(finalAnswers()) else index += 1
    }

    /** 把主输入框里输入的自定义答案记为当前问题的回答；最后一题完成时回调全部答案。 */
    fun submitCustom(customText: String, onComplete: (List<AskAnswer>) -> Unit) {
        val q = currentQuestion ?: return
        val custom = customText.trim()
        if (custom.isEmpty()) return
        answers[index] = AskAnswer(question = q.question, header = q.header, selected = emptyList(), custom = custom)
        if (isLast) onComplete(finalAnswers()) else index += 1
    }

    fun goBack() {
        if (index <= 0) return
        index -= 1
        answers[index]?.let { answered ->
            selections[index] = answered.selected.toSet()
        }
    }

    private fun finalAnswers(): List<AskAnswer> = questions.mapIndexed { i, q ->
        answers[i] ?: AskAnswer(question = q.question, header = q.header, selected = selections[i].toList())
    }
}

/**
 * 贴在聊天输入框上方的答题面板：像一张从底部上滑出来的列表卡，
 * 展示当前问题与选项；选择题在面板里点选提交，自定义答案直接在下方主输入框输入后发送。
 */
@Composable
internal fun AskQuestionPanel(
    state: AskQuestionDraftState,
    fromConversationTitle: String?,
    onSelectOption: (String) -> Unit,
    onSubmitSelected: () -> Unit,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val question = state.currentQuestion ?: return
    val selected = state.currentSelected
    val shape = VaporCorners.Soft
    val scrollState = rememberScrollState()
    LaunchedEffect(state.index) { scrollState.scrollTo(0) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 8.dp)
            .clip(shape)
            .background(VaporColors.GlassSurfaceStrong)
            .border(1.dp, VaporColors.GlassBorder, shape)
            .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 12.dp),
    ) {
        // 把手、标签、题干和选项一起放进可收缩的滚动区：空间够时最多 324dp
        // （约等于原来的 268dp 选项区 + 头部）；被键盘 / 小屏压缩时这一块先收缩滚动，
        // 底部的「跳过 / 提交」行不参与滚动，始终保留完整高度。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 324.dp)
                .verticalScroll(scrollState),
        ) {
            // 顶部小把手：暗示这是一张可以从底部上滑出来的面板。
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.GlassBorder),
            )
            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.Primary.copy(alpha = 0.16f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    VaporText(
                        text = question.header.ifBlank { "Vapor 提问" },
                        style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
                        color = VaporColors.Primary,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (state.questions.size > 1) {
                    VaporText(
                        text = "${state.index + 1} / ${state.questions.size}",
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                }
            }
            if (!fromConversationTitle.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                VaporText(
                    text = "来自后台会话「$fromConversationTitle」",
                    style = VaporType.Caption,
                    color = VaporColors.Primary,
                )
            }
            Spacer(Modifier.height(8.dp))

            VaporText(
                text = question.question,
                style = VaporType.ItemHeadline.copy(fontSize = 16.sp, lineHeight = 23.sp),
                color = VaporColors.OnSurface,
            )
            if (question.multiSelect) {
                Spacer(Modifier.height(3.dp))
                VaporText(
                    text = "可多选",
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                )
            }
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                question.options.forEach { option ->
                    AskOptionRow(
                        label = option.label,
                        description = option.description,
                        selected = option.label in selected,
                        multiSelect = question.multiSelect,
                        onClick = { onSelectOption(option.label) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporTextButton(
                text = "跳过",
                onClick = onSkip,
            )
            Spacer(Modifier.weight(1f))
            if (state.canGoBack) {
                VaporTextButton(
                    text = "上一题",
                    onClick = onBack,
                )
            }
            if (question.options.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                VaporButton(
                    text = if (state.isLast) "提交" else "下一题",
                    onClick = onSubmitSelected,
                    enabled = selected.isNotEmpty(),
                    modifier = Modifier.width(104.dp),
                )
            }
        }
    }
}

@Composable
private fun AskOptionRow(
    label: String,
    description: String,
    selected: Boolean,
    multiSelect: Boolean,
    onClick: () -> Unit,
) {
    val shape = VaporCorners.Soft
    // 单选 / 多选都走小档圆角（VaporCorners 只有 Soft / Bottom 两档，不要在这里另造形状）。
    val indicatorShape = VaporCorners.Soft
    val borderColor = if (selected) VaporColors.Primary.copy(alpha = 0.85f) else VaporColors.GlassBorder
    val background = if (selected) VaporColors.Primary.copy(alpha = 0.16f) else VaporColors.GlassSurfaceSoft
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .clickable(role = if (multiSelect) Role.Checkbox else Role.RadioButton, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            VaporText(
                text = label,
                style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                color = VaporColors.OnSurface,
                maxLines = 2,
            )
            if (description.isNotBlank()) {
                Spacer(Modifier.height(1.dp))
                VaporText(
                    text = description,
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 2,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(19.dp)
                .clip(indicatorShape)
                .background(if (selected) VaporColors.Primary else Color.Transparent)
                .border(
                    width = 1.5.dp,
                    color = if (selected) VaporColors.Primary else VaporColors.OutlineVariant,
                    shape = indicatorShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                if (multiSelect) {
                    VaporText(
                        text = "✓",
                        style = VaporType.Caption,
                        color = VaporColors.OnPrimary,
                        maxLines = 1,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(VaporCorners.Soft)
                            .background(VaporColors.OnPrimary),
                    )
                }
            }
        }
    }
}

/** 完整答题面板（标签行 + 题干 + 至少能看到一行选项 + 底部按钮）所需的最小高度。 */
internal val AskPanelFullMinHeight = 148.dp

/**
 * 底部输入区里答题面板能拿到的高度上限。
 * - [available]：底部区域可用高度（键盘弹起时就是键盘上方剩下的高度）；
 * - [inputBlock]：提示条 + 输入框的实测高度（永远完整保留，不参与压缩）；
 * - [topReserve]：正常情况下给常驻顶栏让出的高度；
 * - [minGap]：空间紧张时最少留出的顶部间隙（让面板贴着顶栏下沿，必要时允许叠到顶栏区域上沿）。
 * 返回 null 表示剩余空间不足 [AskPanelFullMinHeight]，调用方应改用 [AskQuestionCompactStrip]：
 * 以前这里用 weight(fill = false) 抢空间，键盘一弹（横屏 / 分屏 / 小窗尤其明显）面板会被挤成 0 高度，
 * 用户看到的就是「点输入框去填写，答题面板直接跳掉了」。
 */
internal fun askPanelMaxHeight(available: Dp, inputBlock: Dp, topReserve: Dp, minGap: Dp): Dp? {
    val room = available - inputBlock
    return when {
        room - topReserve >= AskPanelFullMinHeight -> room - topReserve
        room - minGap >= AskPanelFullMinHeight -> room - minGap
        else -> null
    }
}

/**
 * 答题面板的紧凑条：键盘弹起 / 横屏 / 分屏把高度压到放不下完整面板时，
 * 在输入框上方保留一行「题号 + 题干」，点一下收起键盘并展开完整面板作答。
 */
@Composable
internal fun AskQuestionCompactStrip(
    state: AskQuestionDraftState,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val question = state.currentQuestion ?: return
    val shape = VaporCorners.Soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 8.dp)
            .clip(shape)
            .background(VaporColors.GlassSurfaceStrong)
            .border(1.dp, VaporColors.GlassBorder, shape)
            .clickable(role = Role.Button, onClick = onExpand)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .clip(shape)
                .background(VaporColors.Primary.copy(alpha = 0.16f))
                .padding(horizontal = 8.dp, vertical = 2.dp),
        ) {
            VaporText(
                text = if (state.questions.size > 1) "${state.index + 1}/${state.questions.size}" else question.header.ifBlank { "提问" },
                style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
                color = VaporColors.Primary,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(8.dp))
        VaporText(
            text = question.question,
            style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
            color = VaporColors.OnSurface,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        VaporText(
            text = "展开作答",
            style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
            color = VaporColors.Primary,
            maxLines = 1,
        )
    }
}