// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors

/** 系统通知是否被关闭（系统总开关被关，或 Android 13+ 未授予通知权限）。 */
private fun systemNotificationsBlocked(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return false
    if (!manager.areNotificationsEnabled()) return true
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
}

/**
 * 通知设置（设置 → 交互 → 通知）：
 * - 允许通知：总开关，关闭后不再发任务完成与权限请求提醒（运行任务时的前台服务常驻通知不受影响）；
 * - 任务完成提醒：后台任务结束 / 失败时提醒，点击回到对应会话；
 * - 权限请求提醒：ask_question 提问、敏感工具调用确认、临时关闭去敏申请、外部 MCP 敏感页确认；
 * - 系统通知被关闭时顶部给一条「去开启」入口（Android 13+ 先申请通知权限，否则跳到系统通知设置）。
 */
@Composable
fun NotificationSettingsScreen(
    settings: NotificationSettings,
    onChange: (NotificationSettings) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var systemBlocked by remember { mutableStateOf(systemNotificationsBlocked(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    // 从系统设置页返回时重新检查系统通知开关。
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) systemBlocked = systemNotificationsBlocked(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { systemBlocked = systemNotificationsBlocked(context) }

    fun openSystemNotifications() {
        val permissionMissing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (permissionMissing) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        }
    }

    VaporLazyPage(
        title = "通知",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (systemBlocked) {
            item(key = "row-system-blocked") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "系统通知未开启",
                        subtitle = "点击去开启",
                        titleColor = VaporColors.Warning,
                        leadingIcon = Icons.Outlined.NotificationsActive,
                        onClick = { openSystemNotifications() },
                    )
                }
            }
        }

        item(key = "group-notification") {
            VaporGroupTitle(
                title = "提醒",
                aside = if (settings.enabled) "已开启" else "已关闭",
                ghost = VaporGhostIcons.Info,
            )
        }
        item(key = "card-notification") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "允许通知",
                    leadingIcon = Icons.Outlined.Notifications,
                    checked = settings.enabled,
                    onCheckedChange = { onChange(settings.copy(enabled = it)) },
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "任务完成提醒",
                    leadingIcon = Icons.Outlined.TaskAlt,
                    checked = settings.taskFinished,
                    enabled = settings.enabled,
                    onCheckedChange = { onChange(settings.copy(taskFinished = it)) },
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "权限请求提醒",
                    leadingIcon = Icons.Outlined.PanTool,
                    checked = settings.permissionRequests,
                    enabled = settings.enabled,
                    onCheckedChange = { onChange(settings.copy(permissionRequests = it)) },
                )
            }
        }
    }
}