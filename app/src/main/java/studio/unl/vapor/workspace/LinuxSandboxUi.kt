// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.TerminalSettings
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.workspace.linux.LinuxInstallStage
import studio.unl.vapor.workspace.linux.LinuxMirrorOption
import studio.unl.vapor.workspace.linux.LinuxSandboxController
import studio.unl.vapor.workspace.linux.LinuxSandboxPhase
import studio.unl.vapor.workspace.linux.LinuxSandboxSpec
import studio.unl.vapor.workspace.linux.LinuxSandboxState

private object LinuxUi {
    val Bg: Color get() = VaporColors.WorkspacePageBackground
    val Chrome: Color get() = VaporColors.WorkspaceChrome
    val Card: Color get() = VaporColors.WorkspaceCard
    val CardSelected: Color get() = VaporColors.WorkspaceCardSelected
    val Border: Color get() = VaporColors.BorderSubtle
    val BorderSelected: Color get() = VaporColors.Primary.copy(alpha = 0.55f)
    val LogBg: Color get() = VaporColors.WorkspaceLogBackground
    val Dim: Color get() = VaporColors.OnSurfaceVariant
    val Faint: Color get() = VaporColors.WorkspaceFaint
    val Text: Color get() = VaporColors.WorkspaceText
    val Green: Color get() = VaporColors.Success
    val Amber: Color get() = VaporColors.Warning
    val Red: Color get() = VaporColors.Error
    val BarTrack: Color get() = VaporColors.WorkspaceBarTrack
    val Chip: Color get() = VaporColors.WorkspaceChipAlt
    val AmberText: Color get() = VaporColors.WorkspaceHighlightText
    val RedText: Color get() = VaporColors.WorkspaceDangerText
}

/**
 * 工作台「Linux 沙盒」页签：只做终端入口。
 * - 已就绪：直接显示 Ubuntu 终端的 xterm 视图（与 Android 终端共用同一套 PTY 管线）；
 * - 未就绪：只给一句状态和一个「前往设置」入口，镜像测速/下载/安装/自检全部在设置页完成。
 */
@Composable
internal fun LinuxSandboxBody(
    sessions: WorkspaceSessions,
    showOperator: Boolean = true,
    expandProgress: (() -> Float)? = null,
    onOpenSettings: () -> Unit = {},
    typography: TerminalSettings = TerminalSettings(),
    onTypographyChange: (TerminalSettings) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by sessions.linuxSandbox.state.collectAsState()
    if (state.phase == LinuxSandboxPhase.READY) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(LinuxUi.Bg),
        ) {
            AndroidTerminalBody(
                session = sessions.linuxTerminal,
                showOperator = showOperator,
                expandProgress = expandProgress,
                typography = typography,
                onTypographyChange = onTypographyChange,
                commandLog = sessions.linuxTerminalCommandLog,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }
    } else {
        LinuxTerminalGate(
            state = state,
            showOperator = showOperator,
            onOpenSettings = onOpenSettings,
            modifier = modifier,
        )
    }
}

/** 未就绪时的终端占位：只说当前状态和去哪里配置，不放任何安装控件。 */
@Composable
private fun LinuxTerminalGate(
    state: LinuxSandboxState,
    showOperator: Boolean,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pct = (state.stageProgress * 100f).toInt().coerceIn(0, 100)
    val status = when {
        state.resetting -> "正在重置 Linux 沙盒…"
        state.running && state.stage == LinuxInstallStage.DOWNLOAD -> "正在下载 Ubuntu 镜像 $pct%"
        state.running && state.stage == LinuxInstallStage.EXTRACT -> "正在解压 rootfs $pct%"
        state.running -> "正在${state.stage?.label ?: "配置 Linux 环境"}…"
        state.paused -> "镜像下载已暂停 $pct% · 可断点续传"
        state.baseReady -> "基础镜像已就绪 · 待安装常用环境"
        state.hasPartialDownload -> "已缓存 ${LinuxSandboxController.formatBytes(state.downloadedBytes)} · 可断点续传"
        else -> "Linux 沙盒尚未安装"
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LinuxUi.Bg)
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(VaporCorners.Soft)
                .background(LinuxUi.Chip),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Terminal,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = LinuxUi.Text,
            )
        }
        Spacer(Modifier.height(14.dp))
        VaporText(
            text = "Linux 沙盒",
            style = VaporType.GroupTitle.copy(fontSize = 16.sp, lineHeight = 20.sp),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
        Spacer(Modifier.height(4.dp))
        VaporText(
            text = status,
            style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
            color = LinuxUi.Dim,
            textAlign = TextAlign.Center,
        )
        if (showOperator) {
            Spacer(Modifier.height(18.dp))
            val interaction = rememberVaporInteractionSource()
            Row(
                modifier = Modifier
                    .height(38.dp)
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.Primary)
                    .vaporPressOverlay(interaction)
                    .vaporClickable(interaction) { onOpenSettings() }
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                VaporText(
                    text = if (state.running) "查看安装进度" else "前往设置",
                    style = VaporType.TextButton.copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold),
                    color = VaporColors.OnPrimary,
                    maxLines = 1,
                )
                VaporIcon(
                    imageVector = VaporIcons.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = VaporColors.OnPrimary,
                )
            }
        }
    }
}

/**
 * 设置 → Linux 工具环境：
 * 镜像源测速/选择、断点续传下载、安装阶段与日志、环境自检、重新检查与重装全部集中在这里。
 */
@Composable
fun LinuxSandboxSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val controller = remember(context) { LinuxSandboxController.get(context) }
    val state by controller.state.collectAsState()
    var confirmReset by remember { mutableStateOf(false) }

    LaunchedEffect(state.phase) {
        if (state.phase != LinuxSandboxPhase.READY && !state.probing &&
            state.mirrors.all { it.latencyMs == null && it.error == null }
        ) {
            controller.probeMirrors()
        }
    }

    val layoutDirection = LocalLayoutDirection.current
    val basePadding = vaporSettingsContentPadding()
    // 顶栏下沿还有一段渐隐模糊带，首个卡片再往下让 12dp，避免标题行落在虚化区里。
    val pagePadding = PaddingValues(
        start = basePadding.calculateStartPadding(layoutDirection),
        top = basePadding.calculateTopPadding() + 12.dp,
        end = basePadding.calculateEndPadding(layoutDirection),
        bottom = basePadding.calculateBottomPadding(),
    )

    Box(modifier = Modifier.fillMaxSize()) {
        VaporLazyPage(
            title = "Linux 工具环境",
            onBack = onBack,
            largeTitle = false,
            contentPadding = pagePadding,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "linux-hero") {
                LinuxHeader(state = state, onProbe = { controller.probeMirrors() })
            }
            val errorMessage = state.error
            if (state.phase == LinuxSandboxPhase.READY) {
                if (errorMessage != null) {
                    item(key = "linux-error") { LinuxErrorCard(errorMessage) }
                }
                item(key = "linux-ready") { LinuxReadyCard(state) }
                item(key = "linux-checks") { LinuxChecksCard(state) }
            } else {
                if (!state.running && !state.paused && !state.baseReady && errorMessage == null) {
                }
                if (state.paused || state.hasPartialDownload) {
                    item(key = "linux-resume") { LinuxResumeNotice(state) }
                }
                if (errorMessage != null) {
                    item(key = "linux-error") { LinuxErrorCard(errorMessage) }
                }
                item(key = "linux-mirrors") {
                    LinuxMirrorSection(state = state, onSelect = { controller.selectMirror(it) })
                }
                if (state.running || state.paused || state.baseReady || state.error != null || state.completedStages.isNotEmpty()) {
                    item(key = "linux-stages") { LinuxStagesCard(state) }
                }
            }
            // 给底部固定操作条留出滚动余量，保证最后一项能完整滚到操作条上方。
            item(key = "linux-bottom-space") {
                Box(Modifier.fillMaxWidth().height(92.dp))
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            if (state.phase == LinuxSandboxPhase.READY) {
                LinuxReadyActionBar(
                    state = state,
                    onRecheck = { controller.recheck() },
                    onReinstall = { confirmReset = true },
                )
            } else {
                LinuxActionBar(controller = controller, state = state, showOperator = true)
            }
        }
    }

    if (confirmReset) {
        VaporConfirmDialog(
            title = "重装 Linux 沙盒",
            message = "将清空 Ubuntu 环境和 Linux 终端，需要重新安装。",
            confirmText = "重装",
            danger = true,
            onConfirm = {
                confirmReset = false
                controller.reinstall()
            },
            onDismiss = { confirmReset = false },
        )
    }
}

@Composable
private fun LinuxReadyCard(state: LinuxSandboxState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(LinuxUi.Card)
            .border(1.dp, LinuxUi.Border, VaporCorners.Soft)
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(LinuxUi.Green))
            VaporText(
                text = "环境已就绪",
                style = VaporType.Caption.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = LinuxUi.Text,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            if (state.sandboxSizeBytes > 0L) {
                VaporText(
                    text = "占用 ${LinuxSandboxController.formatBytes(state.sandboxSizeBytes)}",
                    style = VaporType.Caption.copy(fontSize = 10.5.sp),
                    color = LinuxUi.Faint,
                    maxLines = 1,
                )
            }
        }
        if (state.infoLine.isNotBlank()) {
            VaporText(
                text = state.infoLine,
                style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                color = LinuxUi.Dim,
            )
        }
    }
}

@Composable
private fun LinuxChecksCard(state: LinuxSandboxState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(LinuxUi.Card)
            .border(1.dp, LinuxUi.Border, VaporCorners.Soft)
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        VaporText(
            text = "环境检查",
            style = VaporType.Caption.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            color = LinuxUi.Text,
        )
        state.checks.forEach { item ->
            Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporIcon(
                        imageVector = if (item.ok) Icons.Outlined.Check else Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = if (item.ok) LinuxUi.Green else LinuxUi.Red,
                    )
                    VaporText(
                        text = item.name,
                        style = VaporType.Caption.copy(fontSize = 12.sp),
                        color = LinuxUi.Dim,
                        modifier = Modifier.weight(0.42f),
                        maxLines = 1,
                    )
                    VaporText(
                        text = item.value,
                        style = VaporType.MonoSmall.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                        color = LinuxUi.Text,
                        modifier = Modifier.weight(0.58f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
    }
}

@Composable
private fun LinuxReadyActionBar(
    state: LinuxSandboxState,
    onRecheck: () -> Unit,
    onReinstall: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(LinuxUi.Chrome)
            .navigationBarsPadding(),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(VaporColors.Hairline))
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LinuxOutlineButton(
                text = if (state.checking) "检查中…" else "重新检查",
                icon = Icons.Outlined.Refresh,
                enabled = !state.checking && !state.resetting,
                modifier = Modifier.weight(1f),
                onClick = onRecheck,
            )
            LinuxOutlineButton(
                text = "重装",
                icon = null,
                enabled = !state.checking && !state.resetting,
                danger = true,
                modifier = Modifier.weight(1f),
                onClick = onReinstall,
            )
        }
    }
}

@Composable
private fun LinuxOutlineButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .height(44.dp)
            .clip(VaporCorners.Soft)
            .background(LinuxUi.Chip)
            .border(
                1.dp,
                if (danger) LinuxUi.Red.copy(alpha = 0.35f) else LinuxUi.Border,
                VaporCorners.Soft,
            )
            .vaporPressOverlay(interaction, enabled = enabled)
            .vaporClickable(interaction, enabled = enabled) { onClick() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = if (enabled) LinuxUi.Text else LinuxUi.Faint,
            )
            Box(Modifier.width(6.dp))
        }
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
            color = when {
                !enabled -> LinuxUi.Faint
                danger -> LinuxUi.RedText
                else -> LinuxUi.Text
            },
            maxLines = 1,
        )
    }
}

@Composable
private fun LinuxHeader(state: LinuxSandboxState, onProbe: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(VaporCorners.Soft)
                .background(LinuxUi.Chip),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Terminal,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = LinuxUi.Text,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            VaporText(
                text = "Linux 沙盒",
                style = VaporType.GroupTitle.copy(fontSize = 15.sp, lineHeight = 19.sp),
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
        }
        if (!state.ready) {
            val interaction = rememberVaporInteractionSource()
            val probeEnabled = !state.probing && !state.running && !state.resetting
            Row(
                modifier = Modifier
                    .clip(VaporCorners.Soft)
                    .background(LinuxUi.Chip)
                    .vaporPressOverlay(interaction, enabled = probeEnabled)
                    .vaporClickable(interaction, enabled = probeEnabled) { onProbe() }
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                VaporIcon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = if (probeEnabled) LinuxUi.Text else LinuxUi.Faint,
                )
                VaporText(
                    text = if (state.probing) "测速中" else "测速",
                    style = VaporType.Caption.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                    color = if (probeEnabled) LinuxUi.Text else LinuxUi.Faint,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun LinuxResumeNotice(state: LinuxSandboxState) {
    val partial = state.downloadedBytes.coerceAtMost(state.totalBytes)
    val text = if (state.paused) {
        "已暂停 · 已缓存 ${LinuxSandboxController.formatBytes(partial)} / ${LinuxSandboxController.formatBytes(state.totalBytes)}"
    } else {
        "发现未完成的下载 · 已缓存 ${LinuxSandboxController.formatBytes(partial)}，可续传"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(LinuxUi.Amber.copy(alpha = 0.10f))
            .border(1.dp, LinuxUi.Amber.copy(alpha = 0.28f), VaporCorners.Soft)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        VaporIcon(
            imageVector = Icons.Outlined.Info,
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = LinuxUi.Amber,
        )
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
            color = LinuxUi.AmberText,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun LinuxErrorCard(message: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(LinuxUi.Red.copy(alpha = 0.10f))
            .border(1.dp, LinuxUi.Red.copy(alpha = 0.30f), VaporCorners.Soft)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        VaporIcon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            modifier = Modifier.size(14.dp).padding(top = 1.dp),
            tint = LinuxUi.Red,
        )
        VaporText(
            text = message,
            style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
            color = LinuxUi.RedText,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun LinuxMirrorSection(state: LinuxSandboxState, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporText(
                text = "镜像源",
                style = VaporType.Caption.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                color = LinuxUi.Text,
                modifier = Modifier.weight(1f),
            )
            VaporText(
                text = when {
                    state.probing -> "正在并行测速…"
                    state.mirrors.any { it.latencyMs != null } -> "按延迟从低到高"
                    else -> "点击测速获取延迟"
                },
                style = VaporType.Caption.copy(fontSize = 10.5.sp),
                color = LinuxUi.Faint,
            )
        }
        state.mirrors.forEach { option ->
            LinuxMirrorRow(
                option = option,
                selected = option.mirror.id == state.selectedMirrorId,
                enabled = !state.running && !state.resetting,
                onClick = { onSelect(option.mirror.id) },
            )
        }
    }
}

@Composable
private fun LinuxMirrorRow(
    option: LinuxMirrorOption,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val latency = option.latencyMs
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(if (selected) LinuxUi.CardSelected else LinuxUi.Card)
            .border(
                width = 1.dp,
                color = if (selected) LinuxUi.BorderSelected else LinuxUi.Border,
                shape = VaporCorners.Soft,
            )
            .vaporPressOverlay(interaction, enabled = enabled)
            .vaporClickable(interaction, enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Box(
            modifier = Modifier
                .size(15.dp)
                .clip(CircleShape)
                .border(1.2.dp, if (selected) VaporColors.Primary else LinuxUi.Faint, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(VaporColors.Primary))
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            VaporText(
                text = option.mirror.name,
                style = VaporType.Caption.copy(
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = if (enabled) LinuxUi.Text else LinuxUi.Dim,
                maxLines = 1,
            )
            VaporText(
                text = option.mirror.host,
                style = VaporType.MonoSmall.copy(fontSize = 9.5.sp, lineHeight = 13.sp),
                color = LinuxUi.Faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        when {
            option.probing -> VaporText(
                text = "测速中…",
                style = VaporType.Caption.copy(fontSize = 10.5.sp),
                color = LinuxUi.Dim,
                maxLines = 1,
            )
            latency != null -> {
                val color = when {
                    latency <= 150L -> LinuxUi.Green
                    latency <= 400L -> LinuxUi.Amber
                    else -> LinuxUi.Red
                }
                VaporText(
                    text = "${latency} ms",
                    style = VaporType.MonoSmall.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
                    color = color,
                    maxLines = 1,
                )
            }
            option.error != null -> VaporText(
                text = "不可用",
                style = VaporType.Caption.copy(fontSize = 10.5.sp),
                color = LinuxUi.Red,
                maxLines = 1,
            )
            else -> VaporText(
                text = "--",
                style = VaporType.Caption.copy(fontSize = 10.5.sp),
                color = LinuxUi.Faint,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LinuxStagesCard(state: LinuxSandboxState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(LinuxUi.Card)
            .border(1.dp, LinuxUi.Border, VaporCorners.Soft)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val stages = listOf(
            LinuxInstallStage.DOWNLOAD,
            LinuxInstallStage.EXTRACT,
            LinuxInstallStage.CONFIGURE,
            LinuxInstallStage.TOOLS,
            LinuxInstallStage.CHECK,
        )
        stages.forEach { stage ->
            val done = state.completedStages.contains(stage)
            val active = state.stage == stage && (state.running || (state.paused && stage == LinuxInstallStage.DOWNLOAD))
            LinuxStageRow(stage = stage, done = done, active = active, state = state)
        }
        if ((state.running || state.paused) && state.logLines.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 7.dp)
                    .height(62.dp)
                    .clip(VaporCorners.Soft)
                    .background(LinuxUi.LogBg)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxHeight(),
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    state.logLines.takeLast(4).forEach { line ->
                        VaporText(
                            text = line,
                            style = VaporType.MonoSmall.copy(fontSize = 9.5.sp, lineHeight = 12.5.sp),
                            color = LinuxUi.Dim,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinuxStageRow(
    stage: LinuxInstallStage,
    done: Boolean,
    active: Boolean,
    state: LinuxSandboxState,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (done) {
                Box(
                    modifier = Modifier.size(14.dp).clip(CircleShape).background(LinuxUi.Green.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    VaporIcon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = null,
                        modifier = Modifier.size(10.dp),
                        tint = LinuxUi.Green,
                    )
                }
            } else if (active) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, VaporColors.Primary, CircleShape),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .border(1.dp, LinuxUi.Faint, CircleShape),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                VaporText(
                    text = stage.label,
                    style = VaporType.Caption.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = when {
                        done -> LinuxUi.Dim
                        active -> LinuxUi.Text
                        else -> LinuxUi.Faint
                    },
                    maxLines = 1,
                )
                if (active) {
                    VaporText(
                        text = stage.detail,
                        style = VaporType.Caption.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                        color = LinuxUi.Dim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val trailing = when {
                active && stage == LinuxInstallStage.DOWNLOAD -> {
                    val pct = (state.stageProgress * 100f).toInt().coerceIn(0, 100)
                    "${pct}%"
                }
                active && stage == LinuxInstallStage.EXTRACT -> {
                    val pct = (state.stageProgress * 100f).toInt().coerceIn(0, 99)
                    "$pct%"
                }
                active -> "进行中"
                else -> null
            }
            if (trailing != null) {
                VaporText(
                    text = trailing,
                    style = VaporType.MonoSmall.copy(fontSize = 10.5.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
                    color = if (state.paused) LinuxUi.Amber else LinuxUi.Text,
                    maxLines = 1,
                )
            }
        }
        if (active && (stage == LinuxInstallStage.DOWNLOAD || stage == LinuxInstallStage.EXTRACT)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 22.dp, end = 2.dp)
                    .height(4.dp)
                    .clip(VaporCorners.Tiny)
                    .background(LinuxUi.BarTrack),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(state.stageProgress.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .background(if (state.paused) LinuxUi.Amber else VaporColors.Primary),
                )
            }
            if (stage == LinuxInstallStage.DOWNLOAD) {
                val resume = if (state.resumedFrom > 0L) " · 断点续传自 ${LinuxSandboxController.formatBytes(state.resumedFrom)}" else ""
                val speed = LinuxSandboxController.formatSpeed(state.speedBytesPerSec).let { if (it.isBlank()) "" else " · $it" }
                val line = if (state.paused) {
                    "已暂停 · ${LinuxSandboxController.formatBytes(state.downloadedBytes)} / ${LinuxSandboxController.formatBytes(state.totalBytes)}"
                } else {
                    "${LinuxSandboxController.formatBytes(state.downloadedBytes)} / ${LinuxSandboxController.formatBytes(state.totalBytes)}$speed$resume"
                }
                VaporText(
                    text = line,
                    style = VaporType.Caption.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                    color = LinuxUi.Dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 22.dp, top = 1.dp),
                )
            }
        }
    }
}

@Composable
private fun LinuxActionBar(
    controller: LinuxSandboxController,
    state: LinuxSandboxState,
    showOperator: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(LinuxUi.Chrome)
            .then(if (showOperator) Modifier.navigationBarsPadding() else Modifier),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(VaporColors.Hairline))
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when {
                state.resetting -> LinuxPrimaryButton("正在重置…", null, enabled = false) {}
                state.running && state.stage == LinuxInstallStage.DOWNLOAD -> {
                    LinuxPrimaryButton("暂停下载", Icons.Outlined.Pause, enabled = true) { controller.pauseInstall() }
                }
                state.running -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(VaporCorners.Soft)
                            .background(LinuxUi.CardSelected)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        VaporText(
                            text = "正在${state.stage?.label ?: "安装"}…",
                            style = VaporType.Caption.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                            color = LinuxUi.Text,
                            maxLines = 1,
                        )
                    }
                }
                state.paused -> LinuxPrimaryButton("继续下载（断点续传）", Icons.Outlined.PlayArrow) { controller.startInstall() }
                state.baseReady -> LinuxPrimaryButton("继续安装常用环境", Icons.Outlined.PlayArrow) { controller.startInstall() }
                state.hasPartialDownload -> LinuxPrimaryButton("继续下载并安装 · 断点续传", Icons.Outlined.PlayArrow) { controller.startInstall() }
                else -> LinuxPrimaryButton("下载并安装 Ubuntu 24.04", Icons.Outlined.Download) { controller.startInstall() }
            }
        }
    }
}

@Composable
private fun LinuxPrimaryButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(VaporCorners.Soft)
            .background(if (enabled) VaporColors.Primary else VaporColors.SurfaceContainerHighest)
            .vaporPressOverlay(interaction, enabled = enabled)
            .vaporClickable(interaction, enabled = enabled) { onClick() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp).padding(end = 0.dp),
                tint = if (enabled) VaporColors.OnPrimary else LinuxUi.Faint,
            )
            Box(Modifier.width(7.dp))
        }
        VaporText(
            text = text,
            style = VaporType.TextButton.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold),
            color = if (enabled) VaporColors.OnPrimary else LinuxUi.Faint,
            maxLines = 1,
        )
    }
}
