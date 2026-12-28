// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings

/**
 * 能力判定：在执行前先确认设备上对应能力是否真的可用（服务是否存在、权限是否已授予、
 * 是否能解析到可处理的应用）。编排层按判定结果决定工具是否注册；权限中心展示判定结果。
 */
class CapabilityGate(private val context: Context) {
    fun status(capability: DeviceCapability): CapabilityStatus = when (capability) {
        DeviceCapability.BATTERY -> {
            val ok = runCatching { context.getSystemService(BatteryManager::class.java) != null }.getOrDefault(false)
            result(capability, ok, if (ok) "可读取电池与充电状态" else "设备没有电池管理服务")
        }
        DeviceCapability.NETWORK -> {
            val granted = has(Manifest.permission.ACCESS_NETWORK_STATE)
            result(
                capability,
                granted,
                if (granted) "可读取当前网络类型与互联网连通性" else "缺少 ACCESS_NETWORK_STATE 权限",
            )
        }
        DeviceCapability.STORAGE -> {
            val ok = runCatching {
                StatFs(Environment.getDataDirectory().path).availableBytes
                true
            }.getOrDefault(false)
            result(capability, ok, if (ok) "可读取内部存储容量" else "无法访问存储统计信息")
        }
        DeviceCapability.CLIPBOARD -> {
            val ok = runCatching { context.getSystemService(Context.CLIPBOARD_SERVICE) != null }.getOrDefault(false)
            result(capability, ok, if (ok) "可读写剪贴板文本" else "剪贴板服务不可用")
        }
        DeviceCapability.APPS -> {
            val ok = runCatching { context.packageManager != null }.getOrDefault(false)
            result(capability, ok, if (ok) "可读取已安装应用列表" else "包管理服务不可用")
        }
        DeviceCapability.LAUNCH -> {
            val canOpenWeb = resolve(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")))
            result(capability, canOpenWeb, if (canOpenWeb) "可调起浏览器打开链接与启动应用" else "没有能处理网页链接的浏览器")
        }
        DeviceCapability.SHELL -> {
            // 只做文件存在性检查，避免在调用线程上启动进程；真正执行失败时工具会返回错误。
            val ok = runCatching { java.io.File("/system/bin/sh").exists() }.getOrDefault(false)
            result(capability, ok, if (ok) "可执行白名单内的只读 shell 命令" else "当前系统没有 /system/bin/sh")
        }
        DeviceCapability.ACCESSIBILITY_SCREEN -> accessibilityStatus(capability)
        DeviceCapability.ROOT_SHELL -> rootStatus(capability)
        DeviceCapability.SYSTEM_INFO -> result(capability, true, "可读取内存、CPU、屏幕、Wi-Fi、传感器、温度等系统信息")
        DeviceCapability.AUDIO -> result(
            capability,
            runCatching { context.getSystemService(Context.AUDIO_SERVICE) != null }.getOrDefault(false),
            "可读取/调节媒体音量与响铃/振动状态，并可语音播报文本",
        )
        DeviceCapability.MICROPHONE -> runtimeStatus(
            capability,
            listOf(Manifest.permission.RECORD_AUDIO),
            "可使用麦克风进行语音输入与录音",
            "麦克风权限未授予：请在权限中心授予",
        )
        DeviceCapability.TORCH -> {
            val ok = runCatching {
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)
            }.getOrDefault(false)
            result(capability, ok, if (ok) "可通过闪光灯控制手电筒" else "设备没有相机闪光灯")
        }
        DeviceCapability.WRITE_SETTINGS -> {
            val ok = runCatching { Settings.System.canWrite(context) }.getOrDefault(false)
            CapabilityStatus(
                capability,
                ok,
                if (ok) "已允许修改系统设置，可调节屏幕亮度" else "需要「修改系统设置」权限：请在权限中心授予",
                PermissionTier.NORMAL,
            )
        }
        DeviceCapability.SYSTEM_SETTINGS -> systemSettingsStatus(capability)
        DeviceCapability.INTENTS -> result(capability, true, "可调用系统分享、拨号、短信、邮件、地图、日历、闹钟、定时器等界面")
        DeviceCapability.POST_NOTIFICATION -> notificationGranted()
            .let { (ok, detail) -> CapabilityStatus(capability, ok, detail, PermissionTier.NORMAL) }
        DeviceCapability.LOCATION -> runtimeStatus(
            capability,
            listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            "可读取定位位置与地址",
            "定位权限未授予：请在权限中心授予",
        )
        DeviceCapability.CALENDAR -> runtimeStatus(
            capability,
            listOf(Manifest.permission.READ_CALENDAR),
            "可读取日历事件",
            "日历权限未授予：请在权限中心授予",
        )
        DeviceCapability.CONTACTS -> runtimeStatus(
            capability,
            listOf(Manifest.permission.READ_CONTACTS),
            "可按姓名或号码搜索联系人",
            "通讯录权限未授予：请在权限中心授予",
        )
        DeviceCapability.CALL_LOG -> runtimeStatus(
            capability,
            listOf(Manifest.permission.READ_CALL_LOG),
            "可读取通话记录",
            "通话记录权限未授予：请在权限中心授予",
        )
        DeviceCapability.SMS -> runtimeStatus(
            capability,
            listOf(Manifest.permission.READ_SMS),
            "可读取短信",
            "短信权限未授予：请在权限中心授予",
        )
        DeviceCapability.MEDIA_LIBRARY -> {
            val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_IMAGES
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            runtimeStatus(
                capability,
                listOf(permission),
                "可读取相册图片列表",
                "相册权限未授予：请在权限中心授予",
            )
        }
        DeviceCapability.NOTIFICATIONS -> {
            val enabled = VaporNotificationListenerService.isEnabled(context)
            CapabilityStatus(
                capability,
                enabled,
                if (enabled) "通知监听服务已开启，可读取并清除当前通知栏通知" else "未开启通知读取：请在权限中心前往「通知使用权」开启",
                PermissionTier.NORMAL,
            )
        }
        DeviceCapability.ACCESSIBILITY_ACTIONS -> {
            val enabled = VaporAccessibilityService.isEnabled(context)
            val connected = VaporAccessibilityService.isConnected()
            CapabilityStatus(
                capability,
                enabled,
                when {
                    !enabled -> "无障碍服务未开启：请到系统设置 → 无障碍 → Vapor 屏幕读取 中开启"
                    !connected -> "无障碍服务已开启但尚未连接，可尝试重新开关一次服务"
                    else -> if (LowSdkPolicy.supportsScreenCapture) {
                        "无障碍动作可用：点击、滑动、文本输入、全局动作、截屏"
                    } else {
                        "无障碍动作可用：点击、滑动、文本输入、全局动作（截屏需要 Android 11 及以上）"
                    }
                },
                PermissionTier.ACCESSIBILITY,
            )
        }
        DeviceCapability.BUILTIN_BROWSER -> {
            val ok = BuiltinBrowser.driver?.available == true
            result(
                capability,
                ok,
                if (ok) "可驱动工作台内置浏览器：搜索、打开网页、点击、输入、滚动、读取正文" else "内置浏览器尚未就绪",
            )
        }
        DeviceCapability.BUILTIN_TERMINAL -> {
            val ok = BuiltinTerminal.driver?.available == true
            result(
                capability,
                ok,
                if (ok) "可在会话终端工作目录执行 shell 命令：一次性执行 / 持久会话（exec / open / close / list）" else "内置终端尚未就绪",
            )
        }
        DeviceCapability.VIRTUAL_DISPLAY -> {
            if (!LowSdkPolicy.supportsVirtualDisplay) {
                // 低版本 Android（API < 34）没有后台虚拟屏：直接标为不可用，手机操作改走 foreground 主屏。
                CapabilityStatus(
                    capability,
                    false,
                    "当前系统 Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）不支持后台虚拟屏，需要 Android 14（API 34）及以上；手机操作会自动改用 foreground 主屏",
                    PermissionTier.ROOT,
                )
            } else {
                val granted = RootAccess.cachedState() == RootState.GRANTED
                CapabilityStatus(
                    capability,
                    granted,
                    if (granted) {
                        val manager = com.pencilcore.vapor.android.display.VirtualDisplayManager.get(context)
                        val seats = manager.seatMax()
                        val reason = manager.seatReason()
                        "可在后台虚拟屏打开并操作真实应用（座位上限 $seats${reason?.let { "：$it" } ?: ""}）"
                    } else {
                        "需要 Root 授权：授权后可在后台虚拟屏打开并操作应用"
                    },
                    PermissionTier.ROOT,
                )
            }
        }
        DeviceCapability.SHELL_PRIVILEGED -> {
            val status = ShizukuGateway.status(context)
            val root = RootAccess.cachedState() == RootState.GRANTED
            val available = status is ShizukuGateway.Status.Ready || root
            CapabilityStatus(
                capability,
                available,
                if (available) {
                    "已具备 Shizuku 或 Root 身份：可执行 am / pm / cmd / svc / settings / dumpsys 等系统级命令（每次调用仍需确认）"
                } else {
                    "${ShellRunnerGuidance.forShizuku(status)}；或在权限中心检测 Root。可用身份：${ShellRunner.privilegedStatusText(context)}"
                },
                PermissionTier.ROOT,
            )
        }
        DeviceCapability.MEDIA_SESSION -> {
            val enabled = VaporNotificationListenerService.isEnabled(context)
            CapabilityStatus(
                capability,
                enabled,
                if (enabled) "通知监听服务已开启，可控制当前媒体播放（播放/暂停/切歌）" else "未开启通知读取：请到权限中心开启「通知使用权」，媒体控制需要它",
                PermissionTier.NORMAL,
            )
        }
        DeviceCapability.USAGE_STATS -> {
            val ok = runCatching {
                val appOps = context.getSystemService(android.app.AppOpsManager::class.java)
                appOps != null && appOps.unsafeCheckOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    context.packageName,
                ) == android.app.AppOpsManager.MODE_ALLOWED
            }.getOrDefault(false)
            CapabilityStatus(
                capability,
                ok,
                if (ok) "已授予使用情况访问权限：可查看各应用使用时长与流量统计" else "未授予「使用情况访问」权限：请到 系统设置 → 应用 → 特殊应用权限 → 使用情况访问 中允许 Vapor",
                PermissionTier.NORMAL,
            )
        }
        DeviceCapability.CALENDAR_WRITE -> runtimeStatus(
            capability,
            listOf(Manifest.permission.WRITE_CALENDAR),
            "可新建、修改、删除日历日程",
            "日历写入权限未授予：请在权限中心授予",
        )
        DeviceCapability.CONTACTS_WRITE -> runtimeStatus(
            capability,
            listOf(Manifest.permission.WRITE_CONTACTS),
            "可新建联系人",
            "通讯录写入权限未授予：请在权限中心授予",
        )
        DeviceCapability.SMS_SEND -> runtimeStatus(
            capability,
            listOf(Manifest.permission.SEND_SMS),
            "可直接发送短信（无需打开短信 App）",
            "发送短信权限未授予：请在权限中心授予",
        )
        DeviceCapability.CALL_PHONE -> runtimeStatus(
            capability,
            listOf(Manifest.permission.CALL_PHONE),
            "可直接拨打电话",
            "拨打电话权限未授予：请在权限中心授予",
        )
        DeviceCapability.DND -> {
            val ok = runCatching {
                context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
            }.getOrDefault(false)
            CapabilityStatus(
                capability,
                ok,
                if (ok) "已授予勿扰权限：可开关勿扰模式与切换优先级/仅闹钟" else "未授予「勿扰模式访问」权限：请到 系统设置 → 通知 → 勿扰模式访问 中允许 Vapor",
                PermissionTier.NORMAL,
            )
        }
    }

    fun isAvailable(capability: DeviceCapability): Boolean = status(capability).available

    fun all(): List<CapabilityStatus> = DeviceCapability.entries.map(::status)

    fun has(permission: String): Boolean =
        runCatching { context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    fun anyGranted(permissions: List<String>): Boolean = permissions.any(::has)

    private fun accessibilityStatus(capability: DeviceCapability): CapabilityStatus {
        val enabled = VaporAccessibilityService.isEnabled(context)
        val connected = VaporAccessibilityService.isConnected()
        return CapabilityStatus(
            capability = capability,
            available = enabled,
            detail = when {
                !enabled -> "无障碍服务未开启：请到系统设置 → 无障碍 → Vapor 屏幕读取 中开启"
                !connected -> "无障碍服务已开启但尚未连接，可尝试重新开关一次服务"
                else -> if (LowSdkPolicy.isLegacy) {
                    "无障碍服务已连接，可读取当前屏幕文本与控件（Android 10 及以下走兼容读屏，不支持截屏）"
                } else {
                    "无障碍服务已连接，可读取当前屏幕文本与控件"
                }
            },
            tier = PermissionTier.ACCESSIBILITY,
        )
    }

    private fun rootStatus(capability: DeviceCapability): CapabilityStatus = when (RootAccess.cachedState()) {
        RootState.GRANTED -> CapabilityStatus(capability, true, "已获得 Root 授权（uid=0）", PermissionTier.ROOT)
        RootState.DENIED -> CapabilityStatus(capability, false, "su 存在但未获得授权（或在弹窗中被拒绝）", PermissionTier.ROOT)
        RootState.TIMEOUT -> CapabilityStatus(capability, false, "等待 Root 授权超时：请重新检测并在弹窗中点允许", PermissionTier.ROOT)
        RootState.UNAVAILABLE -> CapabilityStatus(capability, false, "设备未 Root，或系统里没有 su", PermissionTier.ROOT)
        RootState.UNKNOWN -> CapabilityStatus(capability, false, "尚未检测，请到权限中心点「检测 Root」", PermissionTier.ROOT)
    }

    private fun systemSettingsStatus(capability: DeviceCapability): CapabilityStatus {
        val secureGranted = runCatching {
            context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (secureGranted) {
            return CapabilityStatus(capability, true, "已授予 WRITE_SECURE_SETTINGS，可直接读写白名单内的系统设置项（如省电模式）", PermissionTier.NORMAL)
        }
        val root = rootStatus(capability)
        if (root.available) {
            return CapabilityStatus(capability, true, "已获得 Root 授权：可通过 su 读写白名单内的系统设置项（如省电模式）", PermissionTier.ROOT)
        }
        val shizuku = ShizukuGateway.status(context)
        if (shizuku is ShizukuGateway.Status.Ready) {
            return CapabilityStatus(capability, true, "已获得 Shizuku 授权（ADB 级）：可通过 settings 读写白名单内的系统设置项", PermissionTier.ROOT)
        }
        return CapabilityStatus(
            capability,
            false,
            "${root.detail}；也可用 adb 执行 pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS，或在系统设置页手动开关",
            PermissionTier.ROOT,
        )
    }

    private fun notificationGranted(): Pair<Boolean, String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true to "可发送通知（当前系统无需通知权限）"
        val enabled = runCatching {
            context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
        }.getOrDefault(false)
        return if (enabled) {
            true to "可发送通知"
        } else {
            false to "通知权限未开启：请在权限中心授予通知权限"
        }
    }

    private fun runtimeStatus(
        capability: DeviceCapability,
        permissions: List<String>,
        okDetail: String,
        missingDetail: String,
    ): CapabilityStatus {
        val granted = anyGranted(permissions)
        return CapabilityStatus(capability, granted, if (granted) okDetail else missingDetail, PermissionTier.NORMAL)
    }

    private fun resolve(intent: Intent): Boolean = runCatching {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.packageManager.resolveActivity(intent, 0) != null
    }.getOrDefault(false)

    private fun result(capability: DeviceCapability, available: Boolean, detail: String) =
        CapabilityStatus(capability, available, detail, PermissionTier.NORMAL)
}