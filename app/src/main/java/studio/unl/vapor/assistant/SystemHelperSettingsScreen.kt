// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.assistant

import studio.unl.vapor.i18n.VaporI18n
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.SettingsCard
import studio.unl.vapor.SettingsLinkRow
import studio.unl.vapor.SettingsRowDivider
import studio.unl.vapor.SettingsSwitchRow
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporLogo
import studio.unl.vapor.ui.components.VaporLogoState
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.resources.ResourceStatus
import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.formatBytes
import studio.unl.vapor.wake.WakeStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * 设置 → 系统小帮手：把 Vapor 设为系统默认助理（替代 Google 助理等），并了解唤起方式。
 * 页面沿用「联网搜索」页的卡片语言：VaporLazyPage 顶栏 + VaporGroupTitle 分组 + Surface1 圆角描边卡片。
 *
 * - 顶部卡片：Vapor Logo 动画 + 当前是否已是默认助理；
 * - 「设为默认助理」走 RoleManager 的系统确认弹窗（Android 10+），旧版本跳系统「语音输入与助手」设置页；
 * - 「预览小帮手」直接打开唤起界面；
 * - 「唤起时自动聆听」控制是否一打开就开始离线语音识别（存档在本机 SharedPreferences）；
 * - 「优先前台操作」（默认开启）控制小帮手会话是否优先在真实主屏上操作，虚拟屏只作回退；
 * - 「语音唤醒」离线唤醒词开关：说「嘿 Vapor / 小V」直接呼出小帮手，开关内置完整授权流程
 *   （麦克风 + 通知 → 电池优化白名单 → 下载唤醒模型 → 启动前台服务）。
 */
@Composable
fun SystemHelperSettingsScreen(viewModel: ChatViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    // 与「Vapor 自身控制」工具共用 ViewModel 的同一份状态：模型改了 autoListen 本页也会立即刷新。
    val settings = viewModel.systemHelperSettings
    var isDefault by remember { mutableStateOf(SystemHelperRole.isDefaultAssistant(context)) }
    val canRequestRole = remember { SystemHelperRole.canRequestRole(context) }
    var notice by remember { mutableStateOf<String?>(null) }

    // 语音唤醒模型（KWS）的下载 / 校验状态：唤醒卡片展示下载进度用
    val wakeModelStatuses by viewModel.voice.models.status.collectAsState()
    val wakeModelStatus = wakeModelStatuses[VoiceModels.KWS_ID]
        ?: viewModel.voice.models.statusOf(VoiceModels.WAKE)

    // 语音唤醒开关流程：① 运行时权限（麦克风 + 通知）→ ② 电池优化白名单弹窗 → ③ 下载模型并启动前台服务
    val wakePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        // 只申请了列表里缺的权限：每一项都允许才算通过
        viewModel.onWakePermissionResult(result.isNotEmpty() && result.values.all { it })
    }
    val wakeBatteryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { viewModel.onWakeBatteryDialogReturned() }
    LaunchedEffect(viewModel.wakeBatteryRequest) {
        if (viewModel.wakeBatteryRequest <= 0 || !viewModel.wakeAwaitingBattery) return@LaunchedEffect
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            android.net.Uri.parse("package:${context.packageName}"),
        )
        val launchedDirect = runCatching { wakeBatteryLauncher.launch(direct) }.isSuccess
        if (!launchedDirect) {
            // 个别 ROM 没有直接弹窗：退到电池优化列表页，用户手动把 Vapor 设为「不优化」
            val launchedList = runCatching {
                wakeBatteryLauncher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }.isSuccess
            if (!launchedList) viewModel.onWakeBatteryDialogReturned()
        }
    }
    // 本页停留期间每秒刷新语音唤醒状态（权限 / 电池优化 / 服务 / 是否正在聆听）。
    LaunchedEffect(Unit) {
        while (isActive) {
            viewModel.refreshWakeStatus()
            delay(1_000L)
        }
    }

    // 从系统角色确认弹窗 / 系统设置页返回时刷新状态。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowDefault = SystemHelperRole.isDefaultAssistant(context)
                isDefault = nowDefault
                // 用户在系统「数字助理应用」里选好 Vapor 返回后，之前提示「未设置」的 notice 就不再需要了。
                if (nowDefault) notice = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun openSystemDefaultApps() {
        runCatching { context.startActivity(SystemHelperRole.createDefaultAppsIntent()) }
            .onFailure { runCatching { context.startActivity(SystemHelperRole.createAppDetailsIntent(context)) } }
    }

    /** 系统的「数字助理应用」列表（Google 助理同款系统设置入口），在这里把默认助理选成 Vapor。 */
    fun openAssistantSettings() {
        runCatching { context.startActivity(SystemHelperRole.createLegacySettingsIntent()) }
            .onFailure { openSystemDefaultApps() }
    }

    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        isDefault = SystemHelperRole.isDefaultAssistant(context)
        if (isDefault) {
            notice = null
        } else {
            // 系统没有授予角色：要么用户点了取消，要么这台设备的 ASSISTANT 角色不支持弹窗申请
            // （原生 Android 的 RequestRoleActivity 会直接返回「Role is not requestable」）。
            // 统一回退到系统的「数字助理应用」页，让用户在那里手动选 Vapor。
            notice = "请在系统页里点「默认数字助理应用」并选择 Vapor，返回后自动生效"
            openAssistantSettings()
        }
    }

    fun requestDefaultRole() {
        val request = SystemHelperRole.createRequestIntent(context)
        if (request != null) {
            runCatching { roleLauncher.launch(request) }.onFailure {
                notice = "打不开系统确认弹窗，请在系统「数字助理应用」里把助理改成 Vapor"
                openAssistantSettings()
            }
            return
        }
        if (isDefault) return
        // 没有 RoleManager 角色机制（Android 8–9）：跳系统「语音输入与助手」设置页手动选择。
        runCatching { context.startActivity(SystemHelperRole.createLegacySettingsIntent()) }.onFailure {
            notice = "这台设备打不开系统设置，请到系统设置里手动把默认助理改成 Vapor"
        }
    }

    VaporLazyPage(
        title = "系统小帮手",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "hero") {
            SettingsCard(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 20.dp, end = 20.dp, top = 20.dp, bottom = 18.dp,
                ),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    VaporLogo(
                        modifier = Modifier.size(110.dp),
                        state = if (isDefault) VaporLogoState.Soft else VaporLogoState.Afk,
                        // 与主程序 Logo 同色：浅色跟随强调色、深色墨白。
                        tint = VaporColors.LogoAccent,
                        contentDescription = VaporI18n.localize("Vapor 小帮手"),
                    )
                    Spacer(Modifier.height(10.dp))
                    VaporText(
                        text = if (isDefault) "Vapor 是默认助理" else "让 Vapor 接管系统助理",
                        style = VaporType.GroupTitle.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold),
                        color = VaporColors.OnSurface,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        if (notice != null) {
            item(key = "notice") {
                VaporText(
                    text = notice!!,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
                    style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                    color = VaporColors.Warning,
                )
            }
        }

        item(key = "group-role") { VaporGroupTitle(title = "默认助理", ghost = VaporGhostIcons.Assistant) }
        item(key = "card-role") {
            SettingsCard {
                if (isDefault) {
                    SettingsLinkRow(title = "默认助理", value = "Vapor", showChevron = false)
                    SettingsRowDivider()
                } else {
                    SettingsLinkRow(
                        title = if (canRequestRole) "设为默认助理" else "去系统设置选择 Vapor",
                        onClick = { requestDefaultRole() },
                    )
                    SettingsRowDivider()
                }
                SettingsLinkRow(
                    title = "预览小帮手",
                    onClick = {
                        runCatching { context.startActivity(Intent(context, SystemHelperActivity::class.java)) }
                            .onFailure { notice = "打不开小帮手预览：${it.message ?: "未知错误"}" }
                    },
                )
                SettingsRowDivider()
                SettingsLinkRow(
                    title = "系统默认应用设置",
                    onClick = { openSystemDefaultApps() },
                )
            }
        }

        item(key = "group-options") { VaporGroupTitle(title = "唤起方式", ghost = VaporGhostIcons.Sparkle) }
        item(key = "card-options") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "唤起时自动聆听",
                    checked = settings.autoListen,
                    onCheckedChange = { next -> viewModel.applySystemHelperAutoListen(next) },
                )
            }
        }

        item(key = "group-operate") { VaporGroupTitle(title = "操作方式", ghost = VaporGhostIcons.Sparkle) }
        item(key = "card-operate") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "优先前台操作",
                    subtitle = "直接在真实主屏上操作，过程可见",
                    checked = settings.preferForeground,
                    onCheckedChange = { next -> viewModel.applySystemHelperPreferForeground(next) },
                )
            }
        }

        item(key = "group-wake") { VaporGroupTitle(title = "语音唤醒", ghost = VaporGhostIcons.Mic) }
        item(key = "card-wake") {
            WakeCard(
                viewModel = viewModel,
                modelStatus = wakeModelStatus,
                onRequestPermissions = { permissionsToAsk -> wakePermissionLauncher.launch(permissionsToAsk.toTypedArray()) },
                onOpenAppSettings = {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                },
            )
        }
    }
}

/**
 * 设置 → 系统小帮手「语音唤醒」卡片：
 * 开关点击后按顺序补齐：麦克风权限 → 通知权限 → 电池优化白名单 → 下载唤醒模型 → 启动前台服务；
 * 任一步被拒就回弹关闭并给出原因（带「去设置」）。下方五个状态点 + 一句状态实时反映是否就绪。
 */
@Composable
private fun WakeCard(
    viewModel: ChatViewModel,
    modelStatus: ResourceStatus,
    onRequestPermissions: (List<String>) -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    viewModel.wakeRevision
    val status: WakeStatus = viewModel.wakeStatus()
    val checked = status.enabled && status.serviceRunning && status.micGranted && status.notificationsGranted
    val dots = listOf(
        "麦克风" to status.micGranted,
        "通知" to status.notificationsGranted,
        "电池优化" to status.batteryUnrestricted,
        "唤醒模型" to status.modelReady,
        "服务" to status.serviceRunning,
    )
    SettingsCard {
        SettingsSwitchRow(
            title = "语音唤醒",
            checked = checked,
            onCheckedChange = { want ->
                if (!want) {
                    viewModel.onWakeSwitch(false)
                } else {
                    val missing = viewModel.wakeMissingPermissions()
                    viewModel.onWakeSwitch(true)
                    if (missing.isNotEmpty()) onRequestPermissions(missing)
                }
            },
        )
        SettingsRowDivider()
        SettingsSwitchRow(
            title = "仅充电时监听",
            checked = viewModel.wakeChargeOnly,
            onCheckedChange = { next -> viewModel.onWakeChargeOnlyChange(next) },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                dots.forEach { (label, ok) -> WakeDot(label = label, ok = ok) }
            }
            val line = wakeSummaryLine(status, modelStatus)
            if (line != null) {
                VaporText(
                    text = line,
                    modifier = Modifier.padding(top = 6.dp),
                    style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                    color = VaporColors.TextTertiary,
                )
            }
            val notice = viewModel.wakeNotice
            if (notice != null) {
                Row(modifier = Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    VaporText(
                        text = notice,
                        modifier = Modifier.weight(1f),
                        style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                        color = VaporColors.Error,
                    )
                    VaporTextButton(text = "去设置", onClick = onOpenAppSettings)
                }
            }
        }
    }
}

/** 单个状态点：亮 = 绿，未就绪 = 橙并标出是哪一项。 */
@Composable
private fun WakeDot(label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(VaporCorners.Soft)
                .background(if (ok) VaporColors.Success else VaporColors.Warning),
        )
        Spacer(Modifier.width(4.dp))
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 15.sp),
            color = if (ok) VaporColors.OnSurfaceVariant else VaporColors.Warning,
        )
    }
}

/** 开关行下方的一句状态：优先展示模型下载进度 / 失败原因 / 监听状态。 */
private fun wakeSummaryLine(status: WakeStatus, modelStatus: ResourceStatus): String? {
    if (status.enabled || modelStatus is ResourceStatus.Downloading ||
        modelStatus == ResourceStatus.Installing || modelStatus is ResourceStatus.Failed
    ) {
        when (modelStatus) {
            is ResourceStatus.Downloading ->
                return "正在下载唤醒模型 ${(modelStatus.progress * 100).toInt()}%（${formatBytes(modelStatus.downloadedBytes)} / ${formatBytes(modelStatus.totalBytes)}），下完自动开始监听…"
            ResourceStatus.Installing -> return "正在校验安装唤醒模型…"
            is ResourceStatus.Failed -> return "唤醒模型下载失败：${modelStatus.message}（可在「设置 → 资源管理」里重试）"
            else -> Unit
        }
    }
    status.lastError?.takeIf { it.isNotBlank() }?.let { return it }
    if (!status.enabled) {
        return if (status.serviceRunning) "已关闭，服务正在退出" else null
    }
    return when {
        !status.modelReady -> "等待唤醒模型就绪…"
        status.chargeOnly && !status.charging -> "仅充电时监听：当前未充电，已暂停监听，插上电源后自动恢复"
        status.active && status.listening -> "正在聆听：说「嘿 Vapor」或「小V」呼出小帮手"
        status.active && !status.batteryUnrestricted -> "已开启；建议按开关流程关闭电池优化，否则系统可能回收唤醒服务"
        status.active -> "已开启 · 当前暂停监听"
        status.serviceRunning -> "服务已启动，等待就绪…"
        else -> "正在启动语音唤醒服务…"
    }
}