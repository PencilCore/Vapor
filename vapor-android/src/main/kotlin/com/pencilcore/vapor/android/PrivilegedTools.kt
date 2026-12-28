// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.delay

/**
 * 系统开关 / 连接类工具（11 个）：通用 shell、Wi‑Fi、蓝牙、移动数据、飞行模式、定位开关、GPS 模式、NFC、
 * 插电常亮、热点、无线调试。全部依赖 [ShellRunner]（Shizuku 或 Root），默认敏感、始终注册、执行时校验。
 */
internal class PrivilegedTools(private val env: ToolEnv) {
    private val context = env.context
    private val gate = env.gate

    fun all(): List<DeviceTool> = listOf(
        shellTool(),
        wifiControl(),
        bluetoothControl(),
        mobileDataControl(),
        airplaneMode(),
        locationSwitch(),
        gpsProviderToggle(),
        nfcControl(),
        stayAwake(),
        hotspotControl(),
        wirelessDebugControl(),
    )

    private fun privilegedOk(): Boolean = gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)

    private fun capabilityError(): String = gate.status(DeviceCapability.SHELL_PRIVILEGED).detail

    /** 通用特权 shell：模型可自行组合 am / pm / cmd / svc / settings / dumpsys 等命令。 */
    private fun shellTool(): DeviceTool = env.tool(
        name = "shell",
        label = "Shell 命令（Shizuku/Root）",
        description = "Run one shell command as Shizuku (ADB shell uid 2000) or Root (uid 0): am, pm, cmd, svc, settings, dumpsys, screencap, content, ls, find, etc. " +
            "Fallback only: prefer a dedicated tool or the target app's UI when one can do the job. " +
            "Working directory is / (the app process cwd); /root and /system are read-only — write temp files to the terminal working directory or /sdcard/Download. " +
            "Files created by root on /sdcard may be unreadable by the Vapor app process (chmod is a no-op on shared storage); for files to deliver, copy them to the terminal working directory or use deliver_files (it falls back to privileged copy). " +
            "/sdcard is case-insensitive (FUSE): a case-only rename like mv A.TXT A.txt exits 0 but changes nothing — use two steps (mv A.TXT tmp && mv tmp A.txt). " +
            "Requires Shizuku or Root. tier=auto (default: Shizuku first, then Root) | shizuku | root | app. " +
            "Destructive commands (rm -rf /, mkfs, dd to /dev, reboot, wipe) and commands deleting user storage (photos, videos, documents) are rejected, and commands matching the active approval mode's command blacklist are rejected too (the built-in no-confirmation template blocks pm uninstall / pm clear / pm disable / setenforce / remount by default; the user can edit it in settings). " +
            "Whether a confirmation dialog appears depends on the active approval mode template (no-confirmation mode can run root commands directly). Commands matching the user's command whitelist run directly and skip both the blacklist and confirmation.",
        parameters = toolSchema(required = listOf("command")) {
            put("command", stringParam("Shell command to run, e.g. pm list packages | grep tencent, or settings get global airplane_mode_on"))
            put("tier", stringParam("auto (default) | app | shizuku | root"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "shell",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val command = params.stringArg("command")?.trim().orEmpty()
        if (command.isEmpty()) return@tool errorResult("缺少 command 参数")
        val tierArg = params.stringArg("tier")?.trim()?.lowercase().orEmpty()
        val tier = when (tierArg) {
            "", "auto" -> null
            "app" -> ShellTier.APP
            "shizuku" -> ShellTier.SHIZUKU
            "root", "su" -> ShellTier.ROOT
            else -> return@tool errorResult("不支持的 tier：$tierArg（可用 auto / app / shizuku / root）")
        }
        // 与 root_command 保持一致：auto / root 模式下若还没确认过 Root，先真正探测并申请一次授权，
        // 避免 root_command 能执行、shell 却因为缓存状态还是 UNKNOWN 被挡在能力检查外。
        if (tier != ShellTier.SHIZUKU && tier != ShellTier.APP &&
            RootAccess.cachedState() != RootState.GRANTED &&
            ShizukuGateway.status(context) !is ShizukuGateway.Status.Ready
        ) {
            RootAccess.check()
        }
        if (tier != ShellTier.APP && !privilegedOk()) return@tool errorResult(capabilityError())
        val outcome = ShellRunner.exec(context, command, preferred = tier, timeoutMs = 20_000L)
        formatShellOutcome(outcome, successTitle = "命令已执行")
    }

    private fun formatShellOutcome(outcome: ShellOutcome, successTitle: String): com.pencilcore.vapor.core.AgentToolResult<Any?> {
        val tierLabel = outcome.tier?.label ?: "未知"
        outcome.error?.let { return errorResult(it) }
        if (outcome.timedOut) return errorResult("命令执行超时（身份：$tierLabel）。可缩短命令或改用后台方式重试")
        val out = DeviceLogic.truncate(outcome.text, 4000)
        return if (outcome.exitCode == 0) {
            okResult(if (out.isEmpty()) "$successTitle（身份：$tierLabel，退出码 0，无输出）" else "$successTitle（身份：$tierLabel）：\n$out")
        } else {
            errorResult("命令失败（身份：$tierLabel，退出码 ${outcome.exitCode}）：\n${out.ifEmpty { "无输出" }}")
        }
    }

    private fun wifiControl(): DeviceTool = env.tool(
        name = "wifi_control",
        label = "Wi-Fi 开关",
        description = "Get status, turn Wi-Fi on/off/toggle (via svc wifi, needs Shizuku/Root), or list the current connection and saved networks.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | on | off | toggle | list"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "network",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        fun current(): Boolean = runCatching { wm?.isWifiEnabled == true }.getOrDefault(false)
        when (action) {
            "get", "status" -> return@tool okResult("Wi-Fi：${if (current()) "已开启" else "已关闭"}")
            "list" -> {
                val info = runCatching { wm?.connectionInfo }.getOrNull()
                val ssid = info?.ssid?.trim('"').orEmpty().ifEmpty { "未知（可能需要定位权限）" }
                val saved = runCatching {
                    @Suppress("DEPRECATION")
                    wm?.configuredNetworks.orEmpty().map { c -> c.SSID?.trim('"').orEmpty() }.filter { it.isNotBlank() }.distinct()
                }.getOrDefault(emptyList())
                return@tool okResult(
                    buildString {
                        appendLine("Wi-Fi：${if (current()) "已开启" else "已关闭"}")
                        appendLine("当前连接：$ssid")
                        append("已保存网络（${saved.size}）：${if (saved.isEmpty()) "无（或系统不允许读取）" else saved.joinToString("、")}")
                    },
                )
            }
            "on", "off", "toggle" -> {
                if (!privilegedOk()) return@tool errorResult(capabilityError())
                val target = if (action == "toggle") !current() else action == "on"
                val outcome = ShellRunner.exec(context, "svc wifi ${if (target) "enable" else "disable"}", preferred = null, timeoutMs = 10_000L)
                outcome.error?.let { return@tool errorResult(it) }
                if (outcome.timedOut || outcome.exitCode != 0) {
                    return@tool errorResult("切换 Wi-Fi 失败（${outcome.tier?.label ?: "未知"}，退出码 ${outcome.exitCode}）：${outcome.text.ifEmpty { "无输出" }}")
                }
                delay(900)
                val ok = current() == target
                val text = "已发送 Wi-Fi ${if (target) "开启" else "关闭"}指令（身份：${outcome?.tier?.label}）；当前状态：${if (current()) "已开启" else "已关闭"}"
                if (ok) okResult(text) else errorResult("$text（可能被系统限制或需要等待生效；部分 ROM 禁止同名开关，可改用 open_settings section=wifi 手动切换）")
            }
            else -> errorResult("不支持的 action：$action（可用 get / on / off / toggle / list）")
        }
    }

    private fun bluetoothControl(): DeviceTool = env.tool(
        name = "bluetooth_control",
        label = "蓝牙开关",
        description = "Get status, turn Bluetooth on/off/toggle (cmd bluetooth_manager, needs Shizuku/Root), or list paired devices.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | on | off | toggle | list"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "network",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        val adapter = runCatching {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        }.getOrNull() ?: BluetoothAdapter.getDefaultAdapter()
        fun enabled(): Boolean = runCatching { adapter?.isEnabled == true }.getOrDefault(false)
        when (action) {
            "get", "status" -> return@tool okResult("蓝牙：${if (enabled()) "已开启" else "已关闭"}")
            "list" -> {
                val bonded = runCatching { adapter?.bondedDevices.orEmpty().map { "${it.name ?: "未命名"}（${it.address}）" } }
                    .getOrElse { emptyList() }
                val err = if (bonded.isEmpty()) "（读取失败或没有已配对设备：Android 12+ 需要「附近设备」权限）" else ""
                return@tool okResult("蓝牙：${if (enabled()) "已开启" else "已关闭"}\n已配对设备（${bonded.size}）：${if (bonded.isEmpty()) "无$err" else bonded.joinToString("；")}")
            }
            "on", "off", "toggle" -> {
                if (!privilegedOk()) return@tool errorResult(capabilityError())
                val target = if (action == "toggle") !enabled() else action == "on"
                val outcome = ShellRunner.exec(context, "cmd bluetooth_manager ${if (target) "enable" else "disable"}", preferred = null, timeoutMs = 10_000L)
                outcome.error?.let { return@tool errorResult(it) }
                if (outcome.timedOut || outcome.exitCode != 0) {
                    return@tool errorResult("切换蓝牙失败（退出码 ${outcome.exitCode}）：${outcome.text.ifEmpty { "无输出" }}")
                }
                delay(900)
                val text = "已发送蓝牙${if (target) "开启" else "关闭"}指令（身份：${outcome?.tier?.label}）；当前状态：${if (enabled()) "已开启" else "已关闭"}"
                if (enabled() == target) okResult(text) else errorResult("$text（未生效，可改用 open_settings 打开蓝牙设置页手动切换）")
            }
            else -> errorResult("不支持的 action：$action（可用 get / on / off / toggle / list）")
        }
    }

    private fun mobileDataControl(): DeviceTool = env.tool(
        name = "mobile_data_control",
        label = "移动数据开关",
        description = "Get status or turn mobile data on/off/toggle via svc data (needs Shizuku/Root).",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | on | off | toggle"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "network",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        suspend fun dataEnabled(): Boolean {
            val out = ShellRunner.exec(context, "settings get global mobile_data", preferred = null, timeoutMs = 6_000L)
            return out.text.trim() == "1"
        }
        when (action) {
            "get", "status" -> {
                if (!privilegedOk()) return@tool errorResult(capabilityError())
                return@tool okResult("移动数据：${if (dataEnabled()) "已开启" else "已关闭"}")
            }
            "on", "off", "toggle" -> {
                if (!privilegedOk()) return@tool errorResult(capabilityError())
                val target = if (action == "toggle") !dataEnabled() else action == "on"
                val outcome = ShellRunner.exec(context, "svc data ${if (target) "enable" else "disable"}", preferred = null, timeoutMs = 10_000L)
                outcome.error?.let { return@tool errorResult(it) }
                if (outcome.timedOut || outcome.exitCode != 0) {
                    return@tool errorResult("切换移动数据失败（退出码 ${outcome.exitCode}）：${outcome.text.ifEmpty { "无输出" }}")
                }
                delay(900)
                val now = dataEnabled()
                val text = "已发送移动数据${if (target) "开启" else "关闭"}指令（身份：${outcome?.tier?.label}）；当前状态：${if (now) "已开启" else "已关闭"}"
                if (now == target) okResult(text) else errorResult("$text（系统可能限制了设置，可打开系统设置页手动切换）")
            }
            else -> errorResult("不支持的 action：$action（可用 get / on / off / toggle）")
        }
    }

    private fun airplaneMode(): DeviceTool = env.tool(
        name = "airplane_mode",
        label = "飞行模式",
        description = "Get or turn airplane mode on/off (cmd connectivity airplane-mode; falls back to settings + broadcast). " +
            "Cloud models lose their network as soon as airplane mode turns on: to test an on→verify→off round trip, set hold_seconds (e.g. 5) — " +
            "the tool confirms on, turns it off automatically, waits for the network to come back and reports both states. " +
            "Omit hold_seconds only when the user wants airplane mode left on.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | on | off"))
            put("hold_seconds", numberParam("Optional 1-30, only for action=on. Round-trip mode: keep airplane mode on for N seconds, then turn it off automatically, wait for network to return and report both states. Use for on→verify→off requests."))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "network",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        fun current(): Boolean = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        }.getOrDefault(false)
        suspend fun switchTo(target: Boolean): Pair<com.pencilcore.vapor.android.ShellOutcome?, String?> {
            val flag = if (target) "1" else "0"
            val cmd = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                "cmd connectivity airplane-mode ${if (target) "enable" else "disable"}"
            } else null
            var outcome = cmd?.let { ShellRunner.exec(context, it, preferred = null, timeoutMs = 10_000L) }
            if (outcome == null || outcome.error != null || outcome.exitCode != 0) {
                val fallback = "settings put global airplane_mode_on $flag; am broadcast -a android.intent.action.AIRPLANE_MODE --ez state $target"
                outcome = ShellRunner.exec(context, fallback, preferred = null, timeoutMs = 10_000L)
            }
            outcome.error?.let { return outcome to it }
            if (outcome.timedOut || outcome.exitCode != 0) {
                return outcome to "切换飞行模式失败（退出码 ${outcome.exitCode}）：${outcome.text.ifEmpty { "无输出" }}"
            }
            return outcome to null
        }
        when (action) {
            "get", "status" -> return@tool okResult("飞行模式：${if (current()) "已开启" else "已关闭"}")
            "on", "off" -> {
                if (!privilegedOk()) return@tool errorResult(capabilityError())
                val target = action == "on"
                val holdSeconds = if (target) (params.intArg("hold_seconds") ?: 0).coerceIn(0, 30) else 0
                val (outcome, err) = switchTo(target)
                err?.let { return@tool errorResult(it) }
                delay(700)
                if (holdSeconds > 0) {
                    // 往返模式：确认开启 → 保持 → 自动关闭 → 等网络恢复，整个过程在本工具内完成，模型下一轮请求时网络已恢复
                    val onState = current()
                    delay(holdSeconds * 1000L)
                    val (_, offErr) = switchTo(false)
                    delay(700)
                    val offState = current()
                    val cm = context.getSystemService(ConnectivityManager::class.java)
                    fun online(): Boolean {
                        val n = cm?.activeNetwork ?: return false
                        val caps = cm.getNetworkCapabilities(n) ?: return false
                        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    }
                    var waited = 0
                    while (waited < 30_000 && !online()) {
                        delay(500)
                        waited += 500
                    }
                    val netUp = online()
                    if (netUp) delay(2500)
                    val text = "往返验证（hold_seconds=$holdSeconds，身份：${outcome?.tier?.label}）：" +
                        "开启后状态：${if (onState) "已开启" else "未生效"}；保持 ${holdSeconds} 秒后已自动关闭；" +
                        "关闭后状态：${if (offState) "仍开启" else "已关闭"}；网络已恢复：${if (netUp) "是" else "否（可能仍在重连）"}" +
                        (offErr?.let { "；关闭时出错：$it" } ?: "")
                    return@tool if (onState && !offState) okResult(text) else errorResult(text)
                }
                val text = "已发送飞行模式${if (target) "开启" else "关闭"}指令（身份：${outcome?.tier?.label}）；当前状态：${if (current()) "已开启" else "已关闭"}"
                if (current() == target) okResult(text) else errorResult("$text（未生效，可打开系统设置手动切换）")
            }
            else -> errorResult("不支持的 action：$action（可用 get / on / off）")
        }
    }

    private fun locationSwitch(): DeviceTool = env.tool(
        name = "location_switch",
        label = "定位总开关",
        description = "Get or turn the system location switch on/off (cmd location set-location-enabled or settings put secure location_mode).",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | on | off"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "system",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        fun mode(): Int = runCatching { Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, 0) }.getOrDefault(0)
        when (action) {
            "get", "status" -> return@tool okResult("定位总开关：${if (mode() != 0) "已开启" else "已关闭"}（LOCATION_MODE=${mode()}）")
            "on", "off" -> {
                if (!privilegedOk()) return@tool errorResult(capabilityError())
                val target = action == "on"
                val outcome = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    ShellRunner.exec(context, "cmd location set-location-enabled ${if (target) "true" else "false"}", preferred = null, timeoutMs = 10_000L)
                } else {
                    ShellRunner.exec(context, "settings put secure location_mode ${if (target) "3" else "0"}", preferred = null, timeoutMs = 10_000L)
                }
                outcome.error?.let { return@tool errorResult(it) }
                if (outcome.timedOut || outcome.exitCode != 0) {
                    val fb = ShellRunner.exec(context, "settings put secure location_mode ${if (target) "3" else "0"}", preferred = null, timeoutMs = 10_000L)
                    if (fb.error != null || fb.exitCode != 0) return@tool errorResult("切换定位失败：${outcome.text.ifEmpty { fb.text.ifEmpty { "无输出" } }}")
                }
                delay(500)
                val text = "已发送定位${if (target) "开启" else "关闭"}指令；当前状态：${if (mode() != 0) "已开启" else "已关闭"}"
                if ((mode() != 0) == target) okResult(text) else errorResult("$text（未生效，可打开系统设置手动切换）")
            }
            else -> errorResult("不支持的 action：$action（可用 get / on / off）")
        }
    }

    private fun gpsProviderToggle(): DeviceTool = env.tool(
        name = "gps_provider_toggle",
        label = "定位模式",
        description = "Read or set the location mode: off (0), sensors_only/GPS (1), battery_saving (2), high_accuracy (3). Writes secure location_mode (needs Shizuku/Root).",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | off | sensors | battery | high"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "system",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        fun mode(): Int = runCatching { Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, 0) }.getOrDefault(0)
        fun label(m: Int): String = when (m) {
            0 -> "关闭（0）"
            1 -> "仅设备/GPS（1）"
            2 -> "省电（2）"
            3 -> "高精度（3）"
            else -> "未知（$m）"
        }
        when (action) {
            "get", "status" -> return@tool okResult("当前定位模式：${label(mode())}")
            "off", "sensors", "battery", "high" -> {
                if (!privilegedOk()) return@tool errorResult(capabilityError())
                val value = when (action) {
                    "off" -> 0
                    "sensors" -> 1
                    "battery" -> 2
                    else -> 3
                }
                val outcome = ShellRunner.exec(context, "settings put secure location_mode $value", preferred = null, timeoutMs = 10_000L)
                outcome.error?.let { return@tool errorResult(it) }
                if (outcome.timedOut || outcome.exitCode != 0) return@tool errorResult("设置定位模式失败（退出码 ${outcome.exitCode}）：${outcome.text.ifEmpty { "无输出" }}")
                delay(500)
                val after = mode()
                if (after == value) okResult("已设置定位模式为 ${label(value)}；回读：${label(after)}")
                else errorResult("定位模式未生效：目标 ${label(value)}，回读 ${label(after)}（可能被系统位置服务策略覆盖）")
            }
            else -> errorResult("不支持的 action：$action（可用 get / off / sensors / battery / high）")
        }
    }

    private fun nfcControl(): DeviceTool = env.tool(
        name = "nfc_control",
        label = "NFC 开关",
        description = "Get status or turn NFC on/off via svc nfc (needs Shizuku/Root).",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | on | off"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "network",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        val adapter = runCatching { NfcAdapter.getDefaultAdapter(context) }.getOrNull()
        if (adapter == null && action != "off") return@tool errorResult("本机不支持 NFC（没有 NFC 适配器）")
        fun enabled(): Boolean = runCatching { NfcAdapter.getDefaultAdapter(context)?.isEnabled == true }.getOrDefault(false)
        when (action) {
            "get", "status" -> return@tool okResult("NFC：${if (enabled()) "已开启" else "已关闭"}")
            "on", "off" -> {
                if (!privilegedOk()) return@tool errorResult(capabilityError())
                val target = action == "on"
                val outcome = ShellRunner.exec(context, "svc nfc ${if (target) "enable" else "disable"}", preferred = null, timeoutMs = 10_000L)
                outcome.error?.let { return@tool errorResult(it) }
                if (outcome.timedOut || outcome.exitCode != 0) return@tool errorResult("切换 NFC 失败（退出码 ${outcome.exitCode}）：${outcome.text.ifEmpty { "无输出" }}")
                delay(700)
                val now = enabled()
                if (now == target) {
                    okResult("NFC 已${if (target) "开启" else "关闭"}（回读：${if (now) "已开启" else "已关闭"}）")
                } else {
                    errorResult("NFC 切换未生效：已发送${if (target) "开启" else "关闭"}指令，但当前仍为${if (now) "已开启" else "已关闭"}（部分 ROM 禁止通过 shell 切换 NFC，可到系统设置手动切换）")
                }
            }
            else -> errorResult("不支持的 action：$action（可用 get / on / off）")
        }
    }

    private fun stayAwake(): DeviceTool = env.tool(
        name = "stay_awake",
        label = "插电常亮",
        description = "Keep the screen on while plugged in: svc power stayon true/false (needs Shizuku/Root), or read current setting.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | on | off"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "system",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        fun current(): Int = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0) }.getOrDefault(0)
        when (action) {
            "get", "status" -> return@tool okResult("插电常亮：${if (current() != 0) "已开启（位掩码 ${current()}）" else "已关闭"}")
            "on", "off" -> {
                if (!privilegedOk()) return@tool errorResult(capabilityError())
                val outcome = ShellRunner.exec(context, "svc power stayon ${action == "on"}", preferred = null, timeoutMs = 10_000L)
                outcome.error?.let { return@tool errorResult(it) }
                if (outcome.timedOut || outcome.exitCode != 0) return@tool errorResult("设置插电常亮失败（退出码 ${outcome.exitCode}）：${outcome.text.ifEmpty { "无输出" }}")
                delay(500)
                val after = current()
                val wantOn = action == "on"
                if ((after != 0) == wantOn) okResult("已${if (wantOn) "开启" else "关闭"}插电常亮；回读位掩码：$after")
                else errorResult("插电常亮${if (wantOn) "开启" else "关闭"}未生效；回读位掩码：$after（可改用 system_settings key=stay_on_while_plugged_in 重试）")
            }
            else -> errorResult("不支持的 action：$action（可用 get / on / off）")
        }
    }

    private fun hotspotControl(): DeviceTool = env.tool(
        name = "hotspot_control",
        label = "个人热点",
        description = "Best-effort hotspot control via `cmd wifi start-softap` / `cmd wifi stop-softap` (needs Shizuku/Root; support varies by Android version and ROM). On failure it returns the real error and suggests using the system settings page.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("on | off"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "network",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        if (action != "on" && action != "off") return@tool errorResult("不支持的 action：$action（可用 on / off）")
        if (!privilegedOk()) return@tool errorResult(capabilityError())
        val cmd = if (action == "on") "cmd wifi start-softap" else "cmd wifi stop-softap"
        val outcome = ShellRunner.exec(context, cmd, preferred = null, timeoutMs = 12_000L)
        outcome.error?.let { return@tool errorResult(it) }
        val out = outcome.text
        if (outcome.exitCode == 0 && !outcome.timedOut) {
            okResult("已发送热点${if (action == "on") "开启" else "关闭"}指令（$cmd）。输出：${out.ifEmpty { "无" }}")
        } else {
            errorResult(
                "热点指令未能执行（$cmd，退出码 ${outcome.exitCode}）。不同 Android 版本/ROM 的热点命令不同：" +
                    "${out.ifEmpty { "无输出" }}。可改用 open_settings 打开热点设置页手动操作，或告诉我继续尝试 UI 自动化。",
            )
        }
    }

    private fun wirelessDebugControl(): DeviceTool = env.tool(
        name = "wireless_debug_control",
        label = "无线调试开关",
        description = "Read or toggle wireless debugging (adb_wifi_enabled) — handy to start Shizuku. Needs Shizuku/Root.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | on | off"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "system",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        fun current(): Int = runCatching { Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) }.getOrDefault(0)
        when (action) {
            "get", "status" -> return@tool okResult("无线调试：${if (current() == 1) "已开启" else "已关闭"}")
            "on", "off" -> {
                if (!privilegedOk()) return@tool errorResult(capabilityError())
                val outcome = ShellRunner.exec(context, "settings put global adb_wifi_enabled ${if (action == "on") 1 else 0}", preferred = null, timeoutMs = 10_000L)
                outcome.error?.let { return@tool errorResult(it) }
                if (outcome.timedOut || outcome.exitCode != 0) return@tool errorResult("切换无线调试失败（退出码 ${outcome.exitCode}）：${outcome.text.ifEmpty { "无输出" }}")
                delay(500)
                val text = "已${if (action == "on") "开启" else "关闭"}无线调试；回读：${if (current() == 1) "已开启" else "已关闭"}"
                if ((current() == 1) == (action == "on")) okResult(text) else errorResult("$text（可能需要进入 开发者选项 → 无线调试 确认）")
            }
            else -> errorResult("不支持的 action：$action（可用 get / on / off）")
        }
    }
}