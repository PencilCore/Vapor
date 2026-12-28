// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.Manifest
import android.content.Context
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 权限中心里一项可管理的能力 / 权限对应的操作。 */
enum class ManagedAction {
    NONE,
    REQUEST_PERMISSIONS,
    OPEN_ACCESSIBILITY_SETTINGS,
    OPEN_NOTIFICATION_LISTENER_SETTINGS,
    OPEN_WRITE_SETTINGS,
    CHECK_ROOT,
    RESTART_ACCESSIBILITY,
    /** Shizuku：未授权时申请授权，其余情况重新检测状态。 */
    CHECK_SHIZUKU,
}

data class ManagedPermission(
    val id: String,
    val label: String,
    val tier: PermissionTier,
    /** true 已获得；false 未获得或不可用；null 尚未检测。 */
    val granted: Boolean?,
    val statusText: String,
    val detail: String,
    val action: ManagedAction = ManagedAction.NONE,
    val actionLabel: String? = null,
    /** 需要向系统申请的运行时权限列表（ManagedAction.REQUEST_PERMISSIONS 时使用）。 */
    val permissions: List<String> = emptyList(),
    /** 解锁后能做什么：一句人话说明（权限卡片标题下方的一句话）。 */
    val unlockSummary: String = "",
    /** 这项权限解锁的具体能力（权限卡片里的可视化标签；未解锁时以锁定态展示）。 */
    val unlocks: List<String> = emptyList(),
)

/**
 * 权限中心数据源：把普通权限、无障碍、Shizuku、Root 四级的能力与权限状态汇总成一份清单，
 * 供一个页面统一查看与发起授权。每项额外带上「解锁后能做什么」的一句话说明与能力标签，
 * 让权限页不只列权限名，还能一眼看懂它能换来什么能力。
 */
class PermissionCenter(
    private val context: Context,
    private val gate: CapabilityGate,
) {
    fun snapshot(
        rootState: RootState,
        accessibilityHealth: AccessibilityHealth? = null,
        shizukuStatus: ShizukuGateway.Status = ShizukuGateway.status(context),
    ): List<ManagedPermission> = buildList {
        addAll(normalItems())
        add(systemSettingsItem())
        add(accessibilityItem(accessibilityHealth))
        add(rootItem(rootState))
        add(shizukuItem(shizukuStatus))
    }

    private fun normalItems(): List<ManagedPermission> = listOf(
        normal(
            id = "battery",
            label = "电池状态",
            capability = DeviceCapability.BATTERY,
            requirement = "系统服务，无需额外权限",
            unlockSummary = "查看电量、充电状态和电池温度",
            unlocks = listOf("电量", "充电状态", "电池温度"),
        ),
        normal(
            id = "network",
            label = "网络状态",
            capability = DeviceCapability.NETWORK,
            requirement = "ACCESS_NETWORK_STATE（安装时授予）",
            unlockSummary = "查看当前网络类型、信号和联网状态",
            unlocks = listOf("网络类型", "联网诊断"),
        ),
        normal(
            id = "storage",
            label = "存储状态",
            capability = DeviceCapability.STORAGE,
            requirement = "系统统计信息，无需额外权限",
            unlockSummary = "查看内部存储的剩余空间和总容量",
            unlocks = listOf("剩余空间", "总容量"),
        ),
        normal(
            id = "clipboard",
            label = "剪贴板读写",
            capability = DeviceCapability.CLIPBOARD,
            requirement = "应用在前台即可读写",
            unlockSummary = "读取或写入剪贴板里的文字",
            unlocks = listOf("读剪贴板", "写剪贴板"),
        ),
        normal(
            id = "apps",
            label = "应用列表",
            capability = DeviceCapability.APPS,
            requirement = "QUERY_ALL_PACKAGES（安装时授予）",
            unlockSummary = "列出已安装应用，查看应用信息和权限",
            unlocks = listOf("应用列表", "应用信息", "权限查看"),
        ),
        normal(
            id = "launch",
            label = "打开应用 / 链接",
            capability = DeviceCapability.LAUNCH,
            requirement = "调起浏览器或已安装应用，无需额外权限",
            unlockSummary = "直接打开应用，或把链接交给浏览器打开",
            unlocks = listOf("打开应用", "打开链接"),
        ),
        normal(
            id = "shell",
            label = "本机只读命令",
            capability = DeviceCapability.SHELL,
            requirement = "白名单只读命令，无需 Root",
            unlockSummary = "在本机执行白名单内的只读命令",
            unlocks = listOf("只读命令"),
        ),
        normal(
            id = "system_info",
            label = "系统信息",
            capability = DeviceCapability.SYSTEM_INFO,
            requirement = "内存、CPU、屏幕、Wi‑Fi、传感器、温度、图形与流量信息，无需额外权限",
            unlockSummary = "读取内存、CPU、屏幕、Wi-Fi、传感器等状态",
            unlocks = listOf("内存 / CPU", "屏幕", "Wi-Fi 状态", "传感器", "温度", "流量"),
        ),
        normal(
            id = "audio",
            label = "声音与振动",
            capability = DeviceCapability.AUDIO,
            requirement = "MODIFY_AUDIO_SETTINGS / VIBRATE（安装时授予）",
            unlockSummary = "查看和调节音量，控制振动与响铃",
            unlocks = listOf("音量调节", "振动", "响铃模式"),
        ),
        normal(
            id = "torch",
            label = "手电筒",
            capability = DeviceCapability.TORCH,
            requirement = "通过相机闪光灯控制，无需额外权限",
            unlockSummary = "打开或关闭相机闪光灯",
            unlocks = listOf("手电筒"),
        ),
        normal(
            id = "intents",
            label = "系统操作 / 跳转",
            capability = DeviceCapability.INTENTS,
            requirement = "打开设置、分享、拨号盘、短信、邮件、日历、闹钟、定时器、地图界面，均需经你确认",
            unlockSummary = "调起分享、拨号、短信、邮件、地图、闹钟等系统界面",
            unlocks = listOf("分享", "拨号盘", "短信 / 邮件", "地图", "闹钟 / 定时器"),
        ),
        writeSettingsItem(),
        postNotificationItem(),
        runtimeItem(
            id = "microphone",
            label = "麦克风",
            capability = DeviceCapability.MICROPHONE,
            permissions = listOf(Manifest.permission.RECORD_AUDIO),
            requirement = "用于语音输入、语音识别与录音",
            unlockSummary = "对着手机说话就能输入，还能语音唤醒",
            unlocks = listOf("语音输入", "语音唤醒", "录音"),
        ),
        runtimeItem(
            id = "location",
            label = "定位",
            capability = DeviceCapability.LOCATION,
            permissions = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            requirement = "读取设备最近一次定位与地址",
            unlockSummary = "读取设备当前位置和地址",
            unlocks = listOf("当前位置", "地址"),
        ),
        runtimeItem(
            id = "calendar",
            label = "日历读取",
            capability = DeviceCapability.CALENDAR,
            permissions = listOf(Manifest.permission.READ_CALENDAR),
            requirement = "读取未来几天的日历事件",
            unlockSummary = "读取未来几天的日程安排",
            unlocks = listOf("查看日程"),
        ),
        runtimeItem(
            id = "calendar_write",
            label = "日历写入",
            capability = DeviceCapability.CALENDAR_WRITE,
            permissions = listOf(Manifest.permission.WRITE_CALENDAR),
            requirement = "新建 / 修改 / 删除日历日程（calendar_write）",
            unlockSummary = "新建、修改或删除日历日程",
            unlocks = listOf("新建日程", "修改日程", "删除日程"),
        ),
        runtimeItem(
            id = "contacts",
            label = "通讯录读取",
            capability = DeviceCapability.CONTACTS,
            permissions = listOf(Manifest.permission.READ_CONTACTS),
            requirement = "按姓名或号码搜索联系人",
            unlockSummary = "按姓名或号码查找联系人",
            unlocks = listOf("搜索联系人"),
        ),
        runtimeItem(
            id = "contacts_write",
            label = "通讯录写入",
            capability = DeviceCapability.CONTACTS_WRITE,
            permissions = listOf(Manifest.permission.WRITE_CONTACTS),
            requirement = "新建 / 删除联系人（contacts_write）",
            unlockSummary = "在通讯录里新建或删除联系人",
            unlocks = listOf("新建联系人", "删除联系人"),
        ),
        runtimeItem(
            id = "call_log",
            label = "通话记录读取",
            capability = DeviceCapability.CALL_LOG,
            permissions = listOf(Manifest.permission.READ_CALL_LOG),
            requirement = "读取最近通话记录",
            unlockSummary = "查看最近的通话记录",
            unlocks = listOf("最近通话"),
        ),
        runtimeItem(
            id = "sms",
            label = "短信读取",
            capability = DeviceCapability.SMS,
            permissions = listOf(Manifest.permission.READ_SMS),
            requirement = "读取最近短信",
            unlockSummary = "读取手机里的最近短信",
            unlocks = listOf("读取短信"),
        ),
        runtimeItem(
            id = "sms_send",
            label = "发送短信",
            capability = DeviceCapability.SMS_SEND,
            permissions = listOf(Manifest.permission.SEND_SMS),
            requirement = "直接发送短信（sms_send）",
            unlockSummary = "不打开短信应用也能直接发短信",
            unlocks = listOf("发送短信"),
        ),
        runtimeItem(
            id = "call_phone",
            label = "直接拨号",
            capability = DeviceCapability.CALL_PHONE,
            permissions = listOf(Manifest.permission.CALL_PHONE),
            requirement = "直接拨打电话（dial_direct）",
            unlockSummary = "不经过拨号盘直接拨出电话",
            unlocks = listOf("直接拨号"),
        ),
        runtimeItem(
            id = "media_library",
            label = "相册读取",
            capability = DeviceCapability.MEDIA_LIBRARY,
            permissions = listOf(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Manifest.permission.READ_MEDIA_IMAGES
                } else {
                    Manifest.permission.READ_EXTERNAL_STORAGE
                },
            ),
            requirement = "读取媒体库最近图片列表（list_photos / wallpaper_set）",
            unlockSummary = "读取相册里的图片，用来选图或设置壁纸",
            unlocks = listOf("读取相册", "设置壁纸"),
        ),
        usageStatsItem(),
        dndItem(),
        shellPrivilegedItem(),
        notificationListenerItem(),
    )

    private fun normal(
        id: String,
        label: String,
        capability: DeviceCapability,
        requirement: String,
        unlockSummary: String,
        unlocks: List<String>,
    ): ManagedPermission {
        val status = gate.status(capability)
        return ManagedPermission(
            id = id,
            label = label,
            tier = PermissionTier.NORMAL,
            granted = status.available,
            statusText = if (status.available) "可用" else "不可用",
            detail = "${VaporAndroidText.localize(status.detail)} · ${VaporAndroidText.localize(requirement)}",
            unlockSummary = unlockSummary,
            unlocks = unlocks,
        )
    }

    private fun runtimeItem(
        id: String,
        label: String,
        capability: DeviceCapability,
        permissions: List<String>,
        requirement: String,
        unlockSummary: String,
        unlocks: List<String>,
    ): ManagedPermission {
        val status = gate.status(capability)
        val granted = status.available
        return ManagedPermission(
            id = id,
            label = label,
            tier = PermissionTier.NORMAL,
            granted = granted,
            statusText = if (granted) "已授予" else "未授予",
            detail = "${VaporAndroidText.localize(requirement)} · ${VaporAndroidText.localize(status.detail)}",
            action = if (granted) ManagedAction.NONE else ManagedAction.REQUEST_PERMISSIONS,
            actionLabel = if (granted) null else "去授予",
            permissions = if (granted) emptyList() else permissions,
            unlockSummary = unlockSummary,
            unlocks = unlocks,
        )
    }

    private fun writeSettingsItem(): ManagedPermission {
        val status = gate.status(DeviceCapability.WRITE_SETTINGS)
        return ManagedPermission(
            id = "write_settings",
            label = "修改系统设置",
            tier = PermissionTier.NORMAL,
            granted = status.available,
            statusText = if (status.available) "已允许" else "未允许",
            detail = "用于调节屏幕亮度（set_brightness）：需要在系统「修改系统设置」页手动允许",
            action = if (status.available) ManagedAction.NONE else ManagedAction.OPEN_WRITE_SETTINGS,
            actionLabel = if (status.available) null else "去开启",
            unlockSummary = "允许 Vapor 调节屏幕亮度",
            unlocks = listOf("屏幕亮度"),
        )
    }

    private fun systemSettingsItem(): ManagedPermission {
        val status = gate.status(DeviceCapability.SYSTEM_SETTINGS)
        return ManagedPermission(
            id = "system_settings",
            label = "系统设置项读写",
            tier = PermissionTier.ROOT,
            granted = status.available,
            statusText = if (status.available) "可用" else "未授权",
            detail = "用于 system_settings 工具读写白名单内的系统设置项（如省电模式 low_power）：${VaporAndroidText.localize(status.detail)}",
            action = if (status.available) ManagedAction.NONE else ManagedAction.CHECK_ROOT,
            actionLabel = if (status.available) null else "检测 Root",
            unlockSummary = "修改省电模式等白名单内的系统设置项",
            unlocks = listOf("省电模式", "系统设置项"),
        )
    }

    private fun postNotificationItem(): ManagedPermission {
        val status = gate.status(DeviceCapability.POST_NOTIFICATION)
        val needsRuntime = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val canRequest = !status.available && needsRuntime && gate.has(Manifest.permission.POST_NOTIFICATIONS).not()
        return ManagedPermission(
            id = "post_notification",
            label = "发送通知",
            tier = PermissionTier.NORMAL,
            granted = status.available,
            statusText = if (status.available) "已允许" else if (needsRuntime && !gate.has(Manifest.permission.POST_NOTIFICATIONS)) "未授予" else "已关闭",
            detail = "用于发送本地通知（post_notification）以及显示前台运行通知；${VaporAndroidText.localize(status.detail)}",
            action = if (status.available) {
                ManagedAction.NONE
            } else if (canRequest) {
                ManagedAction.REQUEST_PERMISSIONS
            } else {
                ManagedAction.NONE
            },
            actionLabel = if (canRequest) "去授予" else null,
            permissions = if (canRequest) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList(),
            unlockSummary = "发送本地通知，并显示后台运行状态",
            unlocks = listOf("本地通知", "运行状态通知"),
        )
    }

    private fun notificationListenerItem(): ManagedPermission {
        val enabled = VaporNotificationListenerService.isEnabled(context)
        return ManagedPermission(
            id = "notification_listener",
            label = "通知使用权",
            tier = PermissionTier.NORMAL,
            granted = enabled,
            statusText = if (enabled) "已开启" else "未开启",
            detail = "用于读取通知（list_notifications）、清除通知（dismiss_notifications）、通知快捷回复（notify_reply）与媒体控制（media_control）：需在系统「通知使用权」中手动开启 Vapor",
            action = if (enabled) ManagedAction.NONE else ManagedAction.OPEN_NOTIFICATION_LISTENER_SETTINGS,
            actionLabel = if (enabled) null else "去开启",
            unlockSummary = "读取通知栏，清除通知、快捷回复与控制媒体",
            unlocks = listOf("读取通知", "清除通知", "快捷回复", "媒体控制"),
        )
    }

    private fun usageStatsItem(): ManagedPermission {
        val status = gate.status(DeviceCapability.USAGE_STATS)
        return ManagedPermission(
            id = "usage_stats",
            label = "使用情况访问",
            tier = PermissionTier.NORMAL,
            granted = status.available,
            statusText = if (status.available) "已授予" else "未授予",
            detail = "用于查看各应用使用时长（app_usage_stats）与流量消耗（app_data_usage）：请在 系统设置 → 应用 → 特殊应用权限 → 使用情况访问 中允许 Vapor",
            action = ManagedAction.NONE,
            actionLabel = null,
            unlockSummary = "查看各应用的使用时长和流量消耗",
            unlocks = listOf("使用时长", "流量消耗"),
        )
    }

    private fun dndItem(): ManagedPermission {
        val status = gate.status(DeviceCapability.DND)
        return ManagedPermission(
            id = "dnd",
            label = "勿扰模式访问",
            tier = PermissionTier.NORMAL,
            granted = status.available,
            statusText = if (status.available) "已授予" else "未授予",
            detail = "用于开关勿扰模式与切换优先级/仅闹钟（dnd_mode），以及修改响铃模式（ringer_mode）：请在 系统设置 → 通知 → 勿扰模式访问 中允许 Vapor",
            action = ManagedAction.NONE,
            actionLabel = null,
            unlockSummary = "开关勿扰模式，切换铃声与振动状态",
            unlocks = listOf("勿扰模式", "响铃模式"),
        )
    }

    private fun shellPrivilegedItem(): ManagedPermission {
        val status = gate.status(DeviceCapability.SHELL_PRIVILEGED)
        val shizuku = ShizukuGateway.status(context)
        val ready = status.available
        return ManagedPermission(
            id = "shell_privileged",
            label = "Shell 特权命令（Shizuku / Root）",
            tier = PermissionTier.ROOT,
            granted = ready,
            statusText = if (ready) "可用" else "不可用",
            detail = "用于 shell 及一批系统级工具（Wi-Fi/蓝牙/移动数据开关、强行停止、卸载、权限授予、文件、录屏、appops 等）：${VaporAndroidText.localize(ShellRunner.privilegedStatusText(context))}",
            action = if (ready) ManagedAction.NONE else ManagedAction.CHECK_SHIZUKU,
            actionLabel = if (ready) null else if (shizuku is ShizukuGateway.Status.NoPermission) "去授权" else "检测 Shizuku",
            unlockSummary = "用系统级身份执行 ADB 级命令，管理系统开关与应用",
            unlocks = listOf("Wi-Fi / 蓝牙开关", "强行停止", "卸载应用", "录屏", "应用权限"),
        )
    }

    private fun accessibilityItem(health: AccessibilityHealth?): ManagedPermission {
        val enabled = health?.enabled ?: VaporAccessibilityService.isEnabled(context)
        val connected = health?.connected ?: VaporAccessibilityService.isConnected()
        val detection = health?.let { h ->
            val displays = h.visibleDisplayIds.joinToString(",").ifBlank { VaporAndroidText.localize("无") }
            when {
                // 旧逻辑只看 connected：服务没开启时也会显示「系统显示已开启」，与徽标「未开启」自相矛盾。
                !h.enabled -> VaporAndroidText.localize("检测：系统无障碍设置里尚未开启 Vapor 服务")
                !h.connected -> VaporAndroidText.localize("检测：系统显示已开启，但服务进程尚未连接")
                else -> VaporAndroidText.localize("检测：已连接，可见显示器 $displays（共 ${h.windowCount} 个窗口）")
            }
        }
        val detailText = when {
            enabled && connected -> "可读屏，并可执行点击、滑动、输入文本、全局动作与截屏；每次调用仍需你确认。点「重启服务」会断开重连一次"
            enabled -> "系统显示已开启但服务尚未连接：点「重启服务」通过 Root 自动断开重连；恢复不了可再点一次或去系统设置手动关开"
            else -> "在 系统设置 → 无障碍 → 已下载的服务 → Vapor 屏幕读取 中开启；Root 已授权时会自动写回"
        }
        return ManagedPermission(
            id = "accessibility",
            label = "无障碍服务",
            tier = PermissionTier.ACCESSIBILITY,
            granted = enabled && connected,
            statusText = when {
                enabled && connected -> "已开启"
                enabled -> "已开启 · 未连接"
                else -> "未开启"
            },
            detail = listOfNotNull(VaporAndroidText.localize(detailText), detection).joinToString("\n"),
            action = if (enabled) ManagedAction.RESTART_ACCESSIBILITY else ManagedAction.OPEN_ACCESSIBILITY_SETTINGS,
            actionLabel = if (enabled) "重启服务" else "去开启",
            unlockSummary = "让 Vapor「看见」屏幕，并替你点按、滑动和输入",
            unlocks = listOf("读屏", "点击 / 滑动", "文本输入", "全局动作", "截屏"),
        )
    }

    private fun rootItem(rootState: RootState): ManagedPermission {
        val base = when (rootState) {
            RootState.GRANTED -> ManagedPermission(
                id = "root",
                label = "Root 授权",
                tier = PermissionTier.ROOT,
                granted = true,
                statusText = "已授权",
                detail = VaporAndroidText.localize("已获得 uid=0（${RootAccess.suBinary() ?: "su"}），可执行 Root 命令；每次调用仍需逐次审批。重装后打开 Vapor 会自动复核并恢复无障碍服务"),
                action = ManagedAction.CHECK_ROOT,
                actionLabel = "重新检测",
            )
            RootState.DENIED -> ManagedPermission(
                id = "root",
                label = "Root 授权",
                tier = PermissionTier.ROOT,
                granted = false,
                statusText = "未授权",
                detail = "su 存在但未获得授权：请确认已在 Root 管理器中允许 Vapor，再重新检测",
                action = ManagedAction.CHECK_ROOT,
                actionLabel = "重新检测",
            )
            RootState.TIMEOUT -> ManagedPermission(
                id = "root",
                label = "Root 授权",
                tier = PermissionTier.ROOT,
                granted = null,
                statusText = "授权超时",
                detail = "已调用 su，但在等待时间内没有收到授权结果：请重新检测，并在弹出的 Root 授权窗口中点「允许」",
                action = ManagedAction.CHECK_ROOT,
                actionLabel = "重新检测",
            )
            RootState.UNAVAILABLE -> ManagedPermission(
                id = "root",
                label = "Root 授权",
                tier = PermissionTier.ROOT,
                granted = false,
                statusText = "不可用",
                detail = "在常见路径（/system/bin/su、/system/xbin/su、/sbin/su、/debug_ramdisk/su、/data/adb/ksu/bin/su、/data/adb/ap/bin/su 等）以及 PATH 中都没有找到可执行的 su：设备未 Root，或 Root 管理器未安装",
                action = ManagedAction.CHECK_ROOT,
                actionLabel = "重新检测",
            )
            RootState.UNKNOWN -> ManagedPermission(
                id = "root",
                label = "Root 授权",
                tier = PermissionTier.ROOT,
                granted = null,
                statusText = "未检测",
                detail = "点击检测：应用会调用 su，已 Root 设备会弹出授权请求",
                action = ManagedAction.CHECK_ROOT,
                actionLabel = "检测 Root",
            )
        }
        val checkedAt = RootAccess.cachedCheckedAt()
        val timeText = if (checkedAt <= 0) {
            "尚未验证"
        } else {
            "上次验证：${SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(checkedAt))}"
        }
        return base.copy(
            detail = VaporAndroidText.localize(base.detail) + "\n" +
                VaporAndroidText.localize(timeText) + VaporAndroidText.localize("（已持久化保存，重启应用不会丢失）"),
            unlockSummary = "获得最高权限：执行 Root 命令并启用后台虚拟屏",
            unlocks = listOf("Root 命令", "后台虚拟屏", "自动恢复无障碍"),
        )
    }

    /**
     * Shizuku：与 Root 同级的独立授权项（虚拟屏的免 root 备用通道）。
     * 未授权时点按会弹出 Shizuku 授权弹窗；其余状态点按只是重新检测（例如用户刚在 Shizuku 里启动服务）。
     */
    private fun shizukuItem(status: ShizukuGateway.Status): ManagedPermission = when (status) {
        is ShizukuGateway.Status.Ready -> ManagedPermission(
            id = "shizuku",
            label = "Shizuku 授权",
            tier = PermissionTier.SHIZUKU,
            granted = true,
            statusText = if (status.uid == 0) "已授权 · root" else "已授权 · ADB",
            detail = VaporAndroidText.localize("Shizuku 正在运行（uid=${status.uid}，${if (status.uid == 0) "以 root 启动" else "以 ADB/shell 启动"}）且已授权 Vapor。") +
                VaporAndroidText.localize("虚拟屏通道按「root 优先」选择：su 可用时走 root，su 不可用时才会改走 Shizuku。"),
            action = ManagedAction.CHECK_SHIZUKU,
            actionLabel = "重新检测",
            unlockSummary = "免 Root 获得 ADB 级能力，并作为虚拟屏的备用通道",
            unlocks = listOf("ADB 级特权", "虚拟屏备用通道"),
        )
        ShizukuGateway.Status.NoPermission -> ManagedPermission(
            id = "shizuku",
            label = "Shizuku 授权",
            tier = PermissionTier.SHIZUKU,
            granted = false,
            statusText = "未授权",
            detail = "Shizuku 服务正在运行，但 Vapor 还没有获得授权：点「去授权」，在 Shizuku 弹窗里点「允许」。授权后当 root 不可用时，虚拟屏会自动改走 Shizuku 通道。",
            action = ManagedAction.CHECK_SHIZUKU,
            actionLabel = "去授权",
            unlockSummary = "免 Root 获得 ADB 级能力，并作为虚拟屏的备用通道",
            unlocks = listOf("ADB 级特权", "虚拟屏备用通道"),
        )
        is ShizukuGateway.Status.NotRunning -> if (status.installed) ManagedPermission(
            id = "shizuku",
            label = "Shizuku 授权",
            tier = PermissionTier.SHIZUKU,
            granted = false,
            statusText = "未运行",
            detail = "已安装 Shizuku，但服务没有启动：先打开 Shizuku，通过「无线调试」或 Root 启动服务，再回来点「重新检测」。",
            action = ManagedAction.CHECK_SHIZUKU,
            actionLabel = "重新检测",
            unlockSummary = "免 Root 获得 ADB 级能力，并作为虚拟屏的备用通道",
            unlocks = listOf("ADB 级特权", "虚拟屏备用通道"),
        ) else ManagedPermission(
            id = "shizuku",
            label = "Shizuku 授权",
            tier = PermissionTier.SHIZUKU,
            granted = false,
            statusText = "未安装 / 未运行",
            detail = "未检测到 Shizuku：没有 root 时，安装 Shizuku（或启用 Sui 模块）并启动服务、授权 Vapor 后，虚拟屏即可免 root 运行；有 root 时自动优先走 root，无需安装。",
            action = ManagedAction.CHECK_SHIZUKU,
            actionLabel = "重新检测",
            unlockSummary = "免 Root 获得 ADB 级能力，并作为虚拟屏的备用通道",
            unlocks = listOf("ADB 级特权", "虚拟屏备用通道"),
        )
    }
}