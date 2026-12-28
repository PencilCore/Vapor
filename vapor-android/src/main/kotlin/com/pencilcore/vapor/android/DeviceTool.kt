// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.ToolExecutionMode
import com.pencilcore.vapor.orchestrator.ToolExposure

/** 权限分级：从普通权限到无障碍、Shizuku、Root，能力越强授权成本越高。 */
enum class PermissionTier(val label: String, val summary: String) {
    NORMAL("普通", "安装时授予或运行时弹窗，无需额外设置"),
    ACCESSIBILITY("无障碍", "需在系统设置中手动开启 Vapor 无障碍服务"),
    SHIZUKU("Shizuku", "通过 Shizuku（无线调试或 Root 启动）授权，免 Root 获得 ADB 级能力"),
    ROOT("Root", "设备需已 Root，并在 su 弹窗中允许授权"),
}

/** vapor-android 能提供的设备能力分组。 */
enum class DeviceCapability(val label: String) {
    BATTERY("电池状态"),
    NETWORK("网络状态"),
    STORAGE("存储状态"),
    CLIPBOARD("剪贴板读写"),
    APPS("应用列表"),
    LAUNCH("打开应用 / 链接"),
    SHELL("本机只读命令"),
    ACCESSIBILITY_SCREEN("无障碍读屏"),
    ROOT_SHELL("Root 命令"),
    SYSTEM_INFO("系统信息"),
    AUDIO("声音与音量"),
    MICROPHONE("麦克风录音"),
    TORCH("手电筒"),
    WRITE_SETTINGS("修改系统设置"),
    SYSTEM_SETTINGS("系统设置项读写"),
    INTENTS("系统操作 / 跳转"),
    POST_NOTIFICATION("发送通知"),
    LOCATION("定位"),
    CALENDAR("日历读取"),
    CONTACTS("联系人读取"),
    CALL_LOG("通话记录读取"),
    SMS("短信读取"),
    MEDIA_LIBRARY("相册读取"),
    NOTIFICATIONS("通知读取"),
    ACCESSIBILITY_ACTIONS("无障碍动作"),
    BUILTIN_BROWSER("内置浏览器"),
    BUILTIN_TERMINAL("内置终端"),
    VIRTUAL_DISPLAY("后台虚拟屏"),
    SHELL_PRIVILEGED("Shell 特权命令"),
    MEDIA_SESSION("媒体播放控制"),
    USAGE_STATS("使用情况访问"),
    CALENDAR_WRITE("日历写入"),
    CONTACTS_WRITE("联系人写入"),
    SMS_SEND("发送短信"),
    CALL_PHONE("直接拨号"),
    DND("勿扰模式"),
}

data class CapabilityStatus(
    val capability: DeviceCapability,
    val available: Boolean,
    val detail: String,
    val tier: PermissionTier = PermissionTier.NORMAL,
)

/** 一条可注册到编排层的设备工具：工具本体 + 所需能力 + 注册元数据。 */
data class DeviceTool(
    val tool: AgentTool,
    val capability: DeviceCapability,
    val group: String,
    val exposure: ToolExposure = ToolExposure.DIRECT,
    val sensitive: Boolean = false,
    val tier: PermissionTier = PermissionTier.NORMAL,
    /** 可授权能力（运行时权限 / 特殊权限 / 无障碍 / Root）：当前不可用也始终注册，执行时再校验并给出引导。 */
    val grantable: Boolean = false,
    /** 工具级执行模式覆盖（如浏览器工具必须按批次顺序串行执行）。 */
    val executionMode: ToolExecutionMode? = null,
)