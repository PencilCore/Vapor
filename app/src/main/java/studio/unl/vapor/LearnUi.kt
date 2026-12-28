// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pencilcore.vapor.android.VaporAccessibilityService
import com.pencilcore.vapor.android.learn.LearnPhase
import com.pencilcore.vapor.android.learn.LearnRecorder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import studio.unl.vapor.automation.LearnBank
import studio.unl.vapor.automation.LearnSession
import studio.unl.vapor.automation.LearnStepRecord
import studio.unl.vapor.automation.LearnSummarizeOutcome
import studio.unl.vapor.automation.LearnSummary
import studio.unl.vapor.automation.LearnSummaryStep
import studio.unl.vapor.automation.LearnText
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporCard
import studio.unl.vapor.ui.components.VaporChevron
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporItem
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporScrollPage
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

/**
 * 自动化 · 学习（列表页）：
 * - 顶部「经验库｜学习」胶囊分段由外层 [AutomationScreen] 固定绘制（与「库」同款同高），本页只管内容；
 * - 主卡片说明流程并提供「准备录制」：点了只挂出屏幕顶部的胶囊（待开始），要手动点胶囊上的「开始」才真正开录，不会自动开始；
 * - 下方是学习记录列表：已总结 / 待总结 / 待补充介绍。
 */
@Composable
internal fun LearnHomePage(
    viewModel: ChatViewModel,
    onOpenSession: (String) -> Unit,
) {
    val context = LocalContext.current
    val sessions = LearnBank.sessions
    val recState by LearnRecorder.state.collectAsState()
    val connected by produceState(initialValue = VaporAccessibilityService.isConnected()) {
        while (true) {
            value = VaporAccessibilityService.isConnected()
            delay(1000L)
        }
    }
    val timeFormat = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    // 外层 [AutomationScreen] 已用固定的 EmbeddedPinnedPillTabs 画了「经验库｜学习」，本页按嵌入分页排版（让出 48dp 页签位）。
    VaporLazyPage(
        title = "自动化 · 学习",
        onBack = null,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        embedded = true,
        showToTop = true,
    ) {
        item(key = "learn-hero") {
            VaporCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VaporIcon(
                            imageVector = Icons.Outlined.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = VaporColors.Primary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        VaporText(
                            text = "从操作中学习",
                            modifier = Modifier.weight(1f),
                            style = VaporType.ItemHeadline,
                            color = VaporColors.OnSurface,
                        )
                        VaporText(
                            text = "${sessions.size} 条记录",
                            style = VaporType.Caption,
                            color = VaporColors.OnSurfaceVariant,
                        )
                    }
                    if (recState.active) {
                        val ready = recState.phase == LearnPhase.READY
                        val paused = recState.phase == LearnPhase.PAUSED
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            ready -> VaporColors.Primary
                                            paused -> VaporColors.Warning
                                            else -> VaporColors.Error
                                        },
                                    ),
                            )
                            VaporText(
                                text = when {
                                    ready -> "待开始 · 点胶囊上的「开始」"
                                    paused -> "已暂停 · 已记录 ${recState.stepCount} 步"
                                    else -> "正在录制中 · 已记录 ${recState.stepCount} 步"
                                },
                                modifier = Modifier.weight(1f),
                                style = VaporType.Caption,
                                color = VaporColors.OnSurfaceVariant,
                            )
                            if (ready) {
                                // 待开始阶段还没录任何东西：只提供取消，开始要由用户点胶囊上的「开始」。
                                VaporTextButton(text = "取消", isDanger = true, onClick = { LearnRecorder.stop() })
                            } else {
                                VaporTextButton(
                                    text = if (paused) "继续" else "暂停",
                                    onClick = {
                                        if (paused) LearnRecorder.resume() else LearnRecorder.pause()
                                    },
                                )
                                VaporTextButton(text = "结束", isDanger = true, onClick = { LearnRecorder.stop() })
                            }
                        }
                    } else {
                        VaporButton(
                            text = if (connected) "准备录制" else "去开启无障碍服务",
                            onClick = {
                                if (!connected) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                } else {
                                    // 只挂出胶囊进入「待开始」，不会自动开录；用户点胶囊上的「开始」才真正开始。
                                    LearnRecorder.arm(context)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            style = VaporButtonStyle.Primary,
                        )
                    }
                }
            }
        }

        item(key = "learn-group-list") {
            VaporGroupTitle(
                title = "学习记录",
                aside = if (sessions.isEmpty()) null else "${sessions.size} 条",
                ghost = VaporGhostIcons.Sparkle,
            )
        }
        if (sessions.isEmpty()) {
            item(key = "learn-empty") {
                VaporEmptyState(
                    title = "还没有学习记录",
                )
            }
        } else {
            items(sessions.size, key = { index -> sessions[index].id }) { index ->
                val session = sessions[index]
                LearnSessionCard(
                    session = session,
                    summarizing = LearnBank.summarizingId == session.id,
                    dateText = timeFormat.format(Date(session.createdAt)),
                    onClick = { onOpenSession(session.id) },
                )
            }
        }
    }
}

@Composable
private fun LearnSessionCard(
    session: LearnSession,
    summarizing: Boolean,
    dateText: String,
    onClick: () -> Unit,
) {
    VaporItem(
        modifier = Modifier.padding(bottom = 6.dp),
        onClick = onClick,
        twoLine = true,
        backgroundColor = VaporColors.Surface1,
    ) {
        val itemColors = colors
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(VaporCorners.Soft)
                .background(VaporColors.Primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = VaporColors.Primary,
            )
        }
        Column(
            modifier = Modifier.weight(1f).padding(start = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VaporText(
                    text = LearnText.shortTitle(session, fallback = "录制于 $dateText"),
                    modifier = Modifier.weight(1f, fill = false),
                    style = VaporType.ItemHeadline,
                    color = itemColors.content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LearnStatusPill(session = session, summarizing = summarizing)
            }
            VaporText(
                text = "${session.steps.size} 步 · 时长 ${LearnText.formatDuration(session.durationMs)} · $dateText",
                style = VaporType.Caption,
                color = itemColors.supporting,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val introText = session.intro.trim()
            if (introText.isNotBlank()) {
                VaporText(
                    text = introText,
                    style = VaporType.Caption,
                    color = itemColors.supporting,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        VaporChevron(color = itemColors.trailing)
    }
}

@Composable
private fun LearnStatusPill(session: LearnSession, summarizing: Boolean) {
    val (label, color) = when {
        summarizing -> "总结中" to VaporColors.Primary
        session.summarized -> "已总结" to VaporColors.Success
        session.intro.isBlank() -> "待补充介绍" to VaporColors.Warning
        else -> "待总结" to VaporColors.Warning
    }
    Box(
        modifier = Modifier
            .clip(VaporCorners.Soft)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium),
            color = color,
            maxLines = 1,
        )
    }
}

/**
 * 自动化 · 学习（详情页）：看录制的步骤与界面树 → 写你的介绍 → 总结为步骤 → 清晰展示总结结果。
 */
@Composable
internal fun LearnDetailPage(
    viewModel: ChatViewModel,
    sessionId: String,
    embedded: Boolean,
    onBack: () -> Unit,
) {
    val sessions = LearnBank.sessions
    val session = sessions.firstOrNull { it.id == sessionId }
    val scope = rememberCoroutineScope()
    val timeFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

    if (session == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    var intro by remember(sessionId) { mutableStateOf(session.intro) }
    var expandedStep by remember(sessionId) { mutableIntStateOf(-1) }
    var editingStep by remember(sessionId) { mutableIntStateOf(-1) }
    var notice by remember(sessionId) { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var editingSummary by remember(sessionId) { mutableStateOf(false) }
    val summarizing = LearnBank.summarizingId == sessionId
    val summary = session.summary

    // 输入停 450ms 就把介绍存下来（不用等点总结，退出再进也不会丢）。
    LaunchedEffect(intro) {
        if (intro != session.intro) {
            delay(450L)
            LearnBank.updateIntro(sessionId, intro)
        }
    }

    val runSummarize: () -> Unit = {
        if (!summarizing) {
            notice = null
            scope.launch {
                LearnBank.updateIntro(sessionId, intro)
                when (val outcome = LearnBank.summarize(viewModel.settings, sessionId)) {
                    is LearnSummarizeOutcome.Saved -> {
                        val saved = outcome.session.summary
                        notice = if (outcome.session.experienceId != null) {
                            "已总结为 ${saved?.steps?.size ?: 0} 步，并存入经验卡「${saved?.title.orEmpty()}」"
                        } else {
                            "已总结为 ${saved?.steps?.size ?: 0} 步"
                        }
                    }
                    is LearnSummarizeOutcome.Failed -> notice = outcome.message
                }
            }
        }
    }

    VaporScrollPage(
        title = "学习详情",
        onBack = if (embedded) null else onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        embedded = embedded,
    ) {
        if (embedded) {
            KnowledgeEmbeddedBar(title = "学习详情", onBack = onBack)
        }

        // ── 概览 ──
        VaporCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    VaporText(
                        text = LearnText.shortTitle(session, fallback = "录制于 ${timeFormat.format(Date(session.createdAt))}"),
                        modifier = Modifier.weight(1f),
                        style = VaporType.ItemHeadline.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                        color = VaporColors.OnSurface,
                    )
                    LearnStatusPill(session = session, summarizing = summarizing)
                }
                VaporText(
                    text = "录制于 ${timeFormat.format(Date(session.createdAt))} · 时长 ${LearnText.formatDuration(session.durationMs)} · ${session.steps.size} 步",
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }

        // ── 你的介绍 ──
        LearnSection(title = "你的介绍") {
            VaporTextField(
                value = intro,
                onValueChange = { intro = it.take(600) },
                placeholder = "说说这次要做的事和期望的结果，例如：把我手机里所有闹钟删掉",
                singleLine = false,
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // ── 录制的步骤（每一步带界面树）──
        LearnSection(title = "录制的步骤 · ${session.steps.size} 步") {
            if (session.steps.isEmpty()) {
                VaporText(
                    text = "这次没有录到步骤。",
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    session.steps.forEachIndexed { index, step ->
                        LearnStepRow(
                            step = step,
                            expanded = expandedStep == step.index,
                            editing = editingStep == index,
                            onToggleTree = {
                                expandedStep = if (expandedStep == step.index) -1 else step.index
                            },
                            onToggleEdit = {
                                editingStep = if (editingStep == index) -1 else index
                            },
                            onEditInfo = { appName, pageTitle, detail ->
                                LearnBank.updateStepInfo(sessionId, index, appName, pageTitle, detail)
                            },
                            onInsert = {
                                LearnBank.insertStep(sessionId, index)
                                editingStep = index
                            },
                            onDelete = {
                                if (editingStep == index) editingStep = -1
                                else if (editingStep > index) editingStep -= 1
                                LearnBank.deleteStep(sessionId, index)
                            },
                        )
                        if (index < session.steps.lastIndex) {
                            HorizontalDivider(thickness = 1.dp, color = VaporColors.Hairline)
                        }
                    }
                    VaporTextButton(
                        text = "+ 添加步骤",
                        onClick = {
                            val at = session.steps.size
                            LearnBank.insertStep(sessionId, at)
                            editingStep = at
                        },
                    )
                }
            }
        }

        // ── 总结为步骤 / 总结结果 ──
        if (summary == null) {
            VaporCard(contentPadding = PaddingValues(14.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    VaporText(
                        text = "总结为步骤",
                        style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
                        color = VaporColors.Primary,
                    )
                    VaporButton(
                        text = if (summarizing) "正在总结…" else "总结为步骤",
                        onClick = runSummarize,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !summarizing && session.steps.isNotEmpty(),
                    )
                    notice?.let { text ->
                        VaporText(text = text, style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                    }
                }
            }
        } else {
            LearnSummaryCard(
                summary = summary,
                notice = notice,
                summarizing = summarizing,
                onResummarize = runSummarize,
                onEdit = { editingSummary = true },
            )
        }

        // ── 删除 ──
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            VaporTextButton(text = "删除这条学习记录", onClick = { confirmDelete = true }, isDanger = true)
        }
        Spacer(modifier = Modifier.height(12.dp))
    }

    if (confirmDelete) {
        VaporConfirmDialog(
            title = "删除学习记录",
            message = "删除「${LearnText.shortTitle(session, fallback = "这次录制")}」的步骤和界面树记录（已存入的经验卡不受影响）。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                confirmDelete = false
                LearnBank.delete(sessionId)
            },
            onDismiss = { confirmDelete = false },
        )
    }

    if (editingSummary && summary != null) {
        LearnSummaryEditSheet(
            summary = summary,
            onDismiss = { editingSummary = false },
            onSave = { draft ->
                scope.launch {
                    val updated = LearnBank.updateSummary(
                        sessionId = sessionId,
                        title = draft.title,
                        goal = draft.goal,
                        steps = draft.steps,
                        notes = draft.notes,
                        keywords = draft.keywords,
                    )
                    if (updated != null && updated.summary != null) {
                        editingSummary = false
                        notice = if (updated.experienceId != null) {
                            "已保存修改，并同步更新经验卡「${updated.summary.title}」"
                        } else {
                            "已保存修改"
                        }
                    } else {
                        notice = "保存失败：标题和步骤不能为空"
                    }
                }
            },
        )
    }
}

@Composable
private fun LearnSection(title: String, content: @Composable () -> Unit) {
    VaporCard(contentPadding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VaporText(
                text = title,
                style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
                color = VaporColors.Primary,
            )
            content()
        }
    }
}

@Composable
private fun LearnStepRow(
    step: LearnStepRecord,
    expanded: Boolean,
    editing: Boolean,
    onToggleTree: () -> Unit,
    onToggleEdit: () -> Unit,
    onEditInfo: (appName: String, pageTitle: String, detail: String) -> Unit,
    onInsert: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(VaporColors.Primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                VaporText(
                    text = "${step.index}",
                    style = VaporType.Caption.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp),
                    color = VaporColors.Primary,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    VaporText(
                        text = step.detail.ifBlank { step.target.ifBlank { "操作" } },
                        modifier = Modifier.weight(1f),
                        style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                        color = VaporColors.OnSurface,
                    )
                    if (step.actionLabel.isNotBlank()) {
                        LearnTag(step.actionLabel)
                    }
                }
                VaporText(
                    text = learnStepMeta(step),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (editing) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        VaporTextField(
                            value = step.appName,
                            onValueChange = { onEditInfo(it, step.pageTitle, step.detail) },
                            placeholder = "应用名（捕获有误时在这里改，会同步同应用的其他步骤）",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        VaporTextField(
                            value = step.pageTitle,
                            onValueChange = { onEditInfo(step.appName, it, step.detail) },
                            placeholder = "页面标题（可选）",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        VaporTextField(
                            value = step.detail,
                            onValueChange = { onEditInfo(step.appName, step.pageTitle, it) },
                            placeholder = "补充这一步做了什么",
                            singleLine = false,
                            minLines = 2,
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (step.treeReuse || step.tree.isNotBlank()) {
                    VaporTextButton(
                        text = if (expanded) "收起界面树" else "查看界面树",
                        onClick = onToggleTree,
                    )
                }
                if (expanded) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(VaporCorners.Soft)
                            .background(VaporColors.SurfaceContainerLow)
                            .padding(8.dp),
                    ) {
                        VaporText(
                            text = if (step.treeReuse) "（与上一步的界面树相同）" else step.tree,
                            style = VaporType.Caption.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                            ),
                            color = VaporColors.OnSurfaceVariant,
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                VaporIconButton(
                    icon = VaporGhostIcons.Edit,
                    contentDescription = "编辑步骤",
                    buttonSize = 32.dp,
                    iconSize = 18.dp,
                    tint = VaporColors.OnSurfaceVariant,
                    onClick = onToggleEdit,
                )
                VaporIconButton(
                    icon = VaporIcons.Add,
                    contentDescription = "在下方插入步骤",
                    buttonSize = 32.dp,
                    iconSize = 18.dp,
                    tint = VaporColors.OnSurfaceVariant,
                    onClick = onInsert,
                )
                VaporIconButton(
                    icon = Icons.Outlined.Delete,
                    contentDescription = "删除步骤",
                    buttonSize = 32.dp,
                    iconSize = 18.dp,
                    tint = VaporColors.Error,
                    onClick = onDelete,
                )
            }
        }
    }
}

private fun learnStepMeta(step: LearnStepRecord): String {
    val parts = ArrayList<String>(5)
    val app = step.appName.ifBlank { step.packageName }
    if (app.isNotBlank()) parts += app
    if (step.pageTitle.isNotBlank()) parts += step.pageTitle
    parts += LearnText.formatDuration(step.atMs)
    if (!step.viewId.isNullOrBlank()) parts += "#${step.viewId}"
    return parts.joinToString(" · ")
}

@Composable
private fun LearnTag(text: String) {
    Box(
        modifier = Modifier
            .clip(VaporCorners.Soft)
            .background(VaporColors.SurfaceContainer)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun LearnSummaryCard(
    summary: LearnSummary,
    notice: String?,
    summarizing: Boolean,
    onResummarize: () -> Unit,
    onEdit: () -> Unit,
) {
    VaporCard(contentPadding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VaporText(
                    text = "总结出的步骤",
                    modifier = Modifier.weight(1f),
                    style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
                    color = VaporColors.Primary,
                )
                VaporTextButton(text = "编辑", onClick = onEdit)
                VaporText(
                    text = "${summary.steps.size} 步",
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
            VaporText(
                text = summary.title,
                style = VaporType.ItemHeadline.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                color = VaporColors.OnSurface,
            )
            if (summary.goal.isNotBlank()) {
                VaporText(
                    text = summary.goal,
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                summary.steps.forEachIndexed { index, step ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .padding(top = 1.dp)
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(VaporColors.Primary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            VaporText(
                                text = "${index + 1}",
                                style = VaporType.Caption.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp),
                                color = VaporColors.Primary,
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            if (step.app.isNotBlank() || step.action.isNotBlank()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (step.app.isNotBlank()) LearnTag(step.app)
                                    if (step.action.isNotBlank()) LearnTag(step.action)
                                }
                            }
                            VaporText(
                                text = step.text,
                                style = VaporType.BodySmall,
                                color = VaporColors.OnSurface,
                            )
                        }
                    }
                }
            }
            if (summary.notes.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    VaporText(
                        text = "注意事项",
                        style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                        color = VaporColors.Warning,
                    )
                    summary.notes.forEach { note ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            VaporText(text = "•", style = VaporType.BodySmall, color = VaporColors.Warning)
                            VaporText(
                                text = note,
                                modifier = Modifier.weight(1f),
                                style = VaporType.BodySmall,
                                color = VaporColors.OnSurface,
                            )
                        }
                    }
                }
            }
            if (summary.keywords.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    summary.keywords.forEach { keyword -> LearnTag("#$keyword") }
                }
            }
            notice?.let { text ->
                VaporText(text = text, style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
            }
            VaporButton(
                text = if (summarizing) "正在重新总结…" else "重新总结",
                onClick = onResummarize,
                modifier = Modifier.fillMaxWidth(),
                enabled = !summarizing,
                style = VaporButtonStyle.Ghost,
            )
        }
    }
}

private data class LearnSummaryEditDraft(
    val title: String,
    val goal: String,
    val steps: List<LearnSummaryStep>,
    val notes: List<String>,
    val keywords: List<String>,
)

/** 编辑「总结出的步骤」弹层：标题 / 目标 / 每一步（应用、动作、描述）/ 注意事项 / 关键词。 */
@Composable
private fun LearnSummaryEditSheet(
    summary: LearnSummary,
    onDismiss: () -> Unit,
    onSave: (LearnSummaryEditDraft) -> Unit,
) {
    var title by remember(summary) { mutableStateOf(summary.title) }
    var goal by remember(summary) { mutableStateOf(summary.goal) }
    var steps by remember(summary) {
        mutableStateOf(summary.steps.ifEmpty { listOf(LearnSummaryStep("", "", "", "")) })
    }
    var notesText by remember(summary) { mutableStateOf(summary.notes.joinToString("\n")) }
    var keywordsText by remember(summary) { mutableStateOf(summary.keywords.joinToString("，")) }
    var error by remember(summary) { mutableStateOf<String?>(null) }

    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(title = "编辑学习记录")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LearnFieldLabel("标题")
            VaporTextField(
                value = title,
                onValueChange = {
                    title = it.take(30)
                    error = null
                },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "学习记录标题",
                singleLine = true,
            )

            LearnFieldLabel("目标", modifier = Modifier.padding(top = 4.dp))
            VaporTextField(
                value = goal,
                onValueChange = { goal = it.take(240) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "这次要做成什么",
                singleLine = false,
                minLines = 2,
                maxLines = 4,
            )

            LearnFieldLabel("步骤（最多 12 步）", modifier = Modifier.padding(top = 4.dp))
            steps.forEachIndexed { index, step ->
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(VaporColors.Primary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            VaporText(
                                text = "${index + 1}",
                                style = VaporType.Caption.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp),
                                color = VaporColors.Primary,
                            )
                        }
                        VaporTextField(
                            value = step.app,
                            onValueChange = { value ->
                                steps = steps.toMutableList().also { it[index] = step.copy(app = value.take(30)) }
                                error = null
                            },
                            modifier = Modifier.weight(1f),
                            placeholder = "应用",
                            singleLine = true,
                        )
                        VaporTextField(
                            value = step.action,
                            onValueChange = { value ->
                                steps = steps.toMutableList().also { it[index] = step.copy(action = value.take(20)) }
                            },
                            modifier = Modifier.weight(1f),
                            placeholder = "动作",
                            singleLine = true,
                        )
                        VaporIconButton(
                            icon = Icons.Outlined.Delete,
                            contentDescription = "删除这一步",
                            buttonSize = 36.dp,
                            iconSize = 18.dp,
                            tint = VaporColors.OnSurfaceVariant,
                            onClick = {
                                steps = steps.toMutableList().also { it.removeAt(index) }
                                    .ifEmpty { listOf(LearnSummaryStep("", "", "", "")) }
                            },
                        )
                    }
                    VaporTextField(
                        value = step.text,
                        onValueChange = { value ->
                            steps = steps.toMutableList().also { it[index] = step.copy(text = value.take(200)) }
                            error = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "这一步要做什么",
                        singleLine = false,
                        minLines = 2,
                        maxLines = 4,
                    )
                }
            }
            VaporTextButton(
                text = "+ 添加步骤",
                onClick = {
                    if (steps.size < 12) steps = steps + LearnSummaryStep("", "", "", "")
                },
                enabled = steps.size < 12,
            )

            LearnFieldLabel("注意事项（每行一条，最多 6 条）", modifier = Modifier.padding(top = 4.dp))
            VaporTextField(
                value = notesText,
                onValueChange = { notesText = it.take(700) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "例如：遇到弹窗先点关闭",
                singleLine = false,
                minLines = 2,
                maxLines = 5,
            )

            LearnFieldLabel("关键词（逗号或空格分隔）", modifier = Modifier.padding(top = 4.dp))
            VaporTextField(
                value = keywordsText,
                onValueChange = { keywordsText = it.take(200) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "用于经验检索与匹配",
                singleLine = true,
            )

            error?.let { message ->
                VaporText(
                    text = message,
                    modifier = Modifier.padding(top = 2.dp),
                    style = VaporType.Caption,
                    color = VaporColors.Error,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    style = VaporButtonStyle.Ghost,
                )
                VaporButton(
                    text = "保存修改",
                    onClick = {
                        val cleanTitle = title.trim()
                        val cleanSteps = steps.map {
                            it.copy(app = it.app.trim(), action = it.action.trim(), text = it.text.trim())
                        }.filter { it.text.isNotEmpty() }
                        when {
                            cleanTitle.isEmpty() -> error = "标题不能为空"
                            cleanSteps.isEmpty() -> error = "至少填写一个步骤"
                            else -> {
                                error = null
                                onSave(
                                    LearnSummaryEditDraft(
                                        title = cleanTitle,
                                        goal = goal.trim(),
                                        steps = cleanSteps,
                                        notes = notesText.lines().map { it.trim() }
                                            .filter { it.isNotEmpty() }.distinct().take(6),
                                        keywords = parseLearnKeywordInput(keywordsText),
                                    ),
                                )
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun LearnFieldLabel(text: String, modifier: Modifier = Modifier) {
    VaporText(
        text = text,
        modifier = modifier.padding(start = 2.dp),
        style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
        color = VaporColors.OnSurfaceVariant,
    )
}

private fun parseLearnKeywordInput(raw: String): List<String> =
    raw.split(Regex("[，,、;；#\\s]+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .take(8)