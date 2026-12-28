// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.goal.Goal
import studio.unl.vapor.goal.GoalPauseReason
import studio.unl.vapor.goal.GoalStatus
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType

private val GoalExpandedMaxHeight = 200.dp

/** 目标状态对应的提示色。 */
@Composable
private fun goalStatusColor(status: String): Color = when (status) {
    GoalStatus.ACTIVE -> VaporColors.Primary
    GoalStatus.PAUSED -> VaporColors.Warning
    GoalStatus.BLOCKED -> VaporColors.Error
    GoalStatus.COMPLETE -> VaporColors.Success
    else -> VaporColors.OnSurfaceVariant
}

internal fun goalStatusLabel(status: String): String = when (status) {
    GoalStatus.ACTIVE -> "持续目标 · 进行中"
    GoalStatus.PAUSED -> "持续目标 · 已暂停"
    GoalStatus.BLOCKED -> "持续目标 · 已受阻"
    GoalStatus.COMPLETE -> "持续目标 · 已完成"
    else -> "持续目标"
}

/** 已暂停时的原因说明。 */
internal fun goalPauseDetail(goal: Goal): String = if (goal.status != GoalStatus.PAUSED) "" else when (goal.pauseReason) {
    GoalPauseReason.USER_STOP -> "已暂停：你点了停止"
    GoalPauseReason.BUDGET -> "已暂停：自动续跑次数已用尽，点「继续推进」重置次数"
    GoalPauseReason.USER_COMMAND -> "已暂停：你暂停了目标"
    else -> "已暂停"
}

/**
 * 持续目标（Goal）状态条：贴在输入框上方，会话里有目标时常驻。
 *
 * - 收起态：旗帜图标 + 「持续目标 · 进行中 / 已暂停 / 已受阻 / 已完成」+ 目标一句话，点一下展开；
 * - 展开态：完整目标、约束、当前进度、结果 / 受阻原因、自动续跑次数，以及暂停 / 继续推进 / 清除操作；
 * - active 时暂停只停自动续跑，不会打断正在跑的这一轮（要停当前轮次点输入框的停止按钮）。
 */
@Composable
internal fun GoalStrip(
    goal: Goal,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(goal.id) { mutableStateOf(false) }
    val statusColor = goalStatusColor(goal.status)
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(VaporMotion.DurationControl),
        label = "goalChevron",
    )
    val expandInteraction = rememberVaporInteractionSource()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.ComposerSurface.copy(alpha = 0.92f))
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft),
    ) {
        // 收起态主行：整行可点展开 / 收起。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .vaporClickable(expandInteraction) { expanded = !expanded }
                .padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Flag,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = statusColor,
            )
            Spacer(Modifier.width(6.dp))
            VaporText(
                text = goalStatusLabel(goal.status),
                style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
                color = statusColor,
                maxLines = 1,
            )
            Spacer(Modifier.width(8.dp))
            VaporText(
                text = goal.objective,
                style = VaporType.BodySmall.copy(fontSize = 13.sp),
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                localize = false,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(4.dp))
            VaporIcon(
                imageVector = Icons.Outlined.ExpandMore,
                contentDescription = VaporI18n.localize(if (expanded) "收起持续目标" else "展开持续目标"),
                modifier = Modifier
                    .size(16.dp)
                    .rotate(chevronRotation),
                tint = VaporColors.OnSurfaceVariant,
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = tween(durationMillis = 180)) + fadeIn(animationSpec = tween(durationMillis = 150)),
            exit = shrinkVertically(animationSpec = tween(durationMillis = 150)) + fadeOut(animationSpec = tween(durationMillis = 110)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = GoalExpandedMaxHeight)
                    .verticalScroll(rememberScrollState()),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .height(0.5.dp)
                        .background(VaporColors.OutlineVariant),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
                ) {
                    // 完整目标（展开后允许换行，不再截断）。
                    VaporText(
                        text = goal.objective,
                        style = VaporType.BodySmall.copy(fontSize = 13.sp),
                        color = VaporColors.OnSurface,
                        localize = false,
                    )
                    if (goal.constraints.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        GoalDetailLine(label = "约束", value = goal.constraints)
                    }
                    if (goal.progress.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        GoalDetailLine(label = "当前进度", value = goal.progress)
                    }
                    if (goal.outcome.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        GoalDetailLine(
                            label = if (goal.status == GoalStatus.COMPLETE) "完成结果" else "受阻原因",
                            value = goal.outcome,
                        )
                    }
                    val pauseDetail = goalPauseDetail(goal)
                    if (pauseDetail.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        VaporText(
                            text = pauseDetail,
                            style = VaporType.Caption,
                            color = statusColor,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    VaporText(
                        text = "自动续跑 ${goal.continuationTurns}/${goal.maxTurns}",
                        style = VaporType.Caption,
                        color = VaporColors.OnSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (goal.status) {
                            GoalStatus.ACTIVE -> {
                                GoalAction(text = "暂停目标", onClick = onPause, color = VaporColors.OnSurfaceVariant)
                            }
                            GoalStatus.PAUSED -> {
                                GoalAction(text = "继续推进", onClick = onResume, color = VaporColors.Primary)
                                Spacer(Modifier.width(4.dp))
                                GoalAction(text = "清除目标", onClick = onClear, color = VaporColors.OnSurfaceVariant)
                            }
                            else -> {
                                GoalAction(text = "清除目标", onClick = onClear, color = VaporColors.OnSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 展开态里的一行详情：固定中文标签（走词典）+ 原样显示的动态内容（目标 / 进度 / 结果由模型或用户写入，不走词典）。 */
@Composable
private fun GoalDetailLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
        Spacer(Modifier.width(8.dp))
        VaporText(
            text = value,
            style = VaporType.BodySmall.copy(fontSize = 13.sp),
            color = VaporColors.OnSurface,
            localize = false,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 展开态里的小文字操作按钮（与排队条同款紧凑样式，不用胶囊按钮占高度）。 */
@Composable
private fun GoalAction(text: String, onClick: () -> Unit, color: Color) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .clip(VaporCorners.Soft)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
            color = color,
            maxLines = 1,
        )
    }
}