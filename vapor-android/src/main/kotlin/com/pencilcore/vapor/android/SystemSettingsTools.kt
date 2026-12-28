// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.coroutines.delay
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * 通用电源状态与系统设置工具（2 个）：
 * - get_device_state：一次读出电量、充电、省电模式、亮度、息屏时间、旋转、飞行模式等状态；
 * - system_settings：按白名单通用读写系统设置项（namespace + key），写入走 WRITE_SECURE_SETTINGS 或 Root。
 */
internal class SystemSettingsTools(private val env: ToolEnv) {
    private val context = env.context

    fun all(): List<DeviceTool> = listOf(deviceState(), systemSettings())

    // ---- 设备电源 / 显示状态（只读） ----

    private fun deviceState(): DeviceTool = env.tool(
        name = "get_device_state",
        label = "设备状态",
        description = "Read power and display state in one call: battery level, charging, battery saver (power saving) mode, brightness, screen timeout, auto-rotate, airplane mode, ringer mode, location.",
        parameters = objectSchema(),
        capability = DeviceCapability.SYSTEM_INFO,
        group = "device",
        exposure = ToolExposure.DIRECT,
    ) { _ ->
        runCatching {
            val power = context.getSystemService(PowerManager::class.java)
            val (percent, charging) = readBattery()
            val brightness = systemInt(Settings.System.SCREEN_BRIGHTNESS)
            val brightnessMode = systemInt(Settings.System.SCREEN_BRIGHTNESS_MODE)
            val timeout = systemInt(Settings.System.SCREEN_OFF_TIMEOUT)
            val autoRotate = systemInt(Settings.System.ACCELEROMETER_ROTATION)
            val airplane = globalInt(Settings.Global.AIRPLANE_MODE_ON)
            val ringer = runCatching { context.getSystemService(AudioManager::class.java)?.ringerMode }.getOrNull()
            val location = readLocationEnabled()
            val lines = listOf(
                "电量：$percent",
                "充电状态：$charging",
                "省电模式：${if (power?.isPowerSaveMode == true) "已开启" else "已关闭"}",
                "屏幕亮度：${brightness?.let { "$it / 255" } ?: "未知"}（${brightnessModeLabel(brightnessMode)}）",
                "息屏时间：${timeout?.let { formatTimeout(it) } ?: "未知"}",
                "自动旋转屏幕：${boolLabel(autoRotate)}",
                "飞行模式：${boolLabel(airplane)}",
                "铃声模式：${ringerLabel(ringer)}",
                "定位开关：${location?.let { if (it) "已开启" else "已关闭" } ?: "未知"}",
            )
            okResult(lines.joinToString("\n"))
        }.getOrElse { errorResult("读取设备状态失败：${it.message ?: "系统服务不可用"}") }
    }

    private fun readBattery(): Pair<String, String> {
        val intent = runCatching {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(null, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(null, filter)
            }
        }.getOrNull()
        val manager = context.getSystemService(BatteryManager::class.java)
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = when {
            level >= 0 && scale > 0 -> level * 100 / scale
            else -> manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } ?: -1
        }
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            manager?.isCharging == true
        val state = when {
            plugged != 0 -> "充电中（${pluggedLabel(plugged)}）"
            charging -> "充电中"
            status == BatteryManager.BATTERY_STATUS_DISCHARGING -> "未充电（放电中）"
            else -> "未知"
        }
        return (if (percent >= 0) "$percent%" else "未知") to state
    }

    private fun readLocationEnabled(): Boolean? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            context.getSystemService(LocationManager::class.java)?.isLocationEnabled
        } else {
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, 0) != 0
        }
    }.getOrNull()

    private fun systemInt(key: String): Int? = runCatching {
        Settings.System.getInt(context.contentResolver, key)
    }.getOrNull()

    private fun globalInt(key: String): Int? = runCatching {
        Settings.Global.getInt(context.contentResolver, key)
    }.getOrNull()

    // ---- 通用系统设置读写（白名单） ----

    private fun systemSettings(): DeviceTool = env.tool(
        name = "system_settings",
        label = "系统设置",
        description = buildString {
            append("Read or write whitelisted Android system settings (action=list/get/set). Supported keys: ")
            append(SystemSettingsLogic.specs.joinToString("; ") { "${it.id}=${it.label}(${it.type.name})" })
            append(". Example: action=set, key=low_power, value=1 turns Battery Saver on; value=0 turns it off. ")
            append("set requires Root or WRITE_SECURE_SETTINGS (adb shell pm grant <pkg> android.permission.WRITE_SECURE_SETTINGS); fails with the real error otherwise.")
        },
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("list | get | set: list shows all supported settings and current values, get reads one, set writes one."))
            put("key", stringParam("Setting id (e.g. low_power, screen_off_timeout) or \"namespace:key\" (e.g. global:low_power). Required for get/set."))
            put("value", stringParam("Value to write: for booleans pass 0/1 or on/off; for integers pass an integer (see setting description for range). Required for set."))
        },
        capability = DeviceCapability.SYSTEM_SETTINGS,
        group = "system",
        exposure = ToolExposure.DIRECT,
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase(Locale.ROOT).orEmpty().ifEmpty { "get" }
        when (action) {
            "list" -> okResult(listText())
            "get" -> readAction(params.stringArg("key"))
            "set" -> writeAction(params.stringArg("key"), params.stringArg("value"))
            else -> errorResult("不支持的 action：$action（可用 list / get / set）")
        }
    }

    private suspend fun listText(): String = buildString {
        appendLine("支持的系统设置项（共 ${SystemSettingsLogic.specs.size} 项）：")
        SystemSettingsLogic.specs.forEach { spec ->
            val raw = readSetting(spec)
            appendLine("- ${spec.id}（${spec.label}）[${spec.namespace}/${spec.key}] = ${SystemSettingsLogic.displayValue(spec, raw)} — ${spec.description}")
        }
        append("写入方式：" + writeModeLabel())
    }

    private suspend fun readAction(key: String?): AgentToolResult<Any?> {
        val spec = SystemSettingsLogic.find(key.orEmpty()) ?: return errorResult(unknownKeyMessage(key))
        val raw = readSetting(spec)
        val text = buildString {
            appendLine("${spec.id}（${spec.label}）[${spec.namespace}/${spec.key}] = ${raw ?: "未知"}")
            append("当前值：${SystemSettingsLogic.displayValue(spec, raw)}")
            if (spec.id == "low_power") append("；PowerManager 实际状态：${if (isPowerSaveMode()) "已开启" else "已关闭"}")
        }
        return okResult(text)
    }

    private suspend fun writeAction(key: String?, rawValue: String?): AgentToolResult<Any?> {
        val spec = SystemSettingsLogic.find(key.orEmpty()) ?: return errorResult(unknownKeyMessage(key))
        val normalized = SystemSettingsLogic.normalize(spec, rawValue.orEmpty())
            .getOrElse { return errorResult(it.message ?: "value 参数不合法") }
        val method: String
        if (hasSecureWritePermission()) {
            val failure = runCatching { writeDirect(spec, normalized) }.exceptionOrNull()
            if (failure != null) return errorResult("写入 ${spec.namespace}/${spec.key} 失败：${failure.message ?: "权限不足"}")
            method = "WRITE_SECURE_SETTINGS"
        } else {
            if (!ShellRunner.privilegedAvailable(context)) {
                return errorResult(
                    "写入系统设置需要 Root 或 Shizuku 授权，或用 adb 授予 WRITE_SECURE_SETTINGS" +
                        "（adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS）。" +
                        "当前：${ShellRunner.privilegedStatusText(context)}。也可改用 open_settings 打开系统设置页手动操作",
                )
            }
            val outcome = ShellRunner.exec(context, SystemSettingsLogic.putCommand(spec, normalized), preferred = null, timeoutMs = 10_000L)
            val output = outcome.text
            when {
                outcome.error != null -> return errorResult(outcome.error)
                outcome.timedOut -> return errorResult("写入超时：${spec.namespace}/${spec.key}")
                outcome.exitCode != 0 -> return errorResult("写入失败（退出码 ${outcome.exitCode}）：${output.ifEmpty { "settings put 出错" }}")
            }
            method = "${outcome.tier?.label ?: "特权"}（settings put）"
        }
        // 等系统把新值同步给 PowerManager 等观察者后再回读校验
        delay(350)
        val stored = readSetting(spec)
        val actualPowerSave = if (spec.id == "low_power") isPowerSaveMode() else null
        val storedMatches = stored?.trim() == normalized
        val powerSaveMismatch = actualPowerSave != null && actualPowerSave != (normalized == "1")
        val text = buildString {
            appendLine("已写入 ${spec.namespace}/${spec.key} = ${SystemSettingsLogic.displayValue(spec, normalized)}（方式：$method）")
            appendLine("回读 settings 值：${stored ?: "未知"}")
            if (actualPowerSave != null) {
                append("实际省电模式：${if (actualPowerSave) "已开启" else "已关闭"}")
                if (powerSaveMismatch) {
                    append("（未生效：若设备正在充电，系统可能自动退出省电模式；拔掉电源重试，或用 open_settings section=battery 手动开启）")
                }
            }
        }
        return if (storedMatches && !powerSaveMismatch) {
            okResult(text.trimEnd())
        } else {
            errorResult(text.trimEnd())
        }
    }

    private suspend fun readSetting(spec: SettingSpec): String? {
        val direct = runCatching {
            when (spec.namespace) {
                "global" -> Settings.Global.getString(context.contentResolver, spec.key)
                "system" -> Settings.System.getString(context.contentResolver, spec.key)
                else -> Settings.Secure.getString(context.contentResolver, spec.key)
            }
        }.getOrNull()
        if (!direct.isNullOrBlank()) return direct.trim()
        // 回退：仅在已确认有 Shizuku 或 Root 时用特权 shell 读取，避免读操作触发授权弹窗
        if (ShellRunner.privilegedAvailable(context)) {
            val outcome = ShellRunner.exec(context, SystemSettingsLogic.getCommand(spec), preferred = null, timeoutMs = 6_000L)
            if (!outcome.timedOut && outcome.error == null && outcome.exitCode == 0) {
                val output = outcome.text
                if (output.isNotEmpty() && output != "null") return output
            }
        }
        return null
    }

    private fun writeDirect(spec: SettingSpec, value: String) {
        val resolver = context.contentResolver
        val intValue = value.toIntOrNull()
        val written = when (spec.namespace) {
            "global" -> if (intValue != null) Settings.Global.putInt(resolver, spec.key, intValue) else Settings.Global.putString(resolver, spec.key, value)
            "system" -> if (intValue != null) Settings.System.putInt(resolver, spec.key, intValue) else Settings.System.putString(resolver, spec.key, value)
            else -> if (intValue != null) Settings.Secure.putInt(resolver, spec.key, intValue) else Settings.Secure.putString(resolver, spec.key, value)
        }
        if (!written) throw IllegalStateException("系统拒绝了写入")
    }

    private fun hasSecureWritePermission(): Boolean = runCatching {
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** 返回 null 表示已获得 Root；否则返回给模型看的错误说明。 */
    private suspend fun ensureRoot(): String? {
        val state = if (RootAccess.cachedState() == RootState.GRANTED) RootState.GRANTED else RootAccess.check()
        return when (state) {
            RootState.GRANTED -> null
            RootState.TIMEOUT -> "等待 Root 授权超时：请在 su 弹窗中允许 Vapor，然后重试"
            RootState.DENIED -> "未获得 Root 授权：请在 su 弹窗中允许 Vapor，或到权限中心重新检测"
            else -> "写入系统设置需要 Root 授权，或用 adb 授予 WRITE_SECURE_SETTINGS（adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS）。没有 Root 时可改用 open_settings(section=battery) 打开系统设置页手动操作"
        }
    }

    private fun isPowerSaveMode(): Boolean = runCatching {
        context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    }.getOrDefault(false)

    private fun writeModeLabel(): String = when {
        hasSecureWritePermission() -> "已授予 WRITE_SECURE_SETTINGS，可直接写入"
        RootAccess.cachedState() == RootState.GRANTED -> "已获得 Root 授权，可通过 su 写入"
        ShizukuGateway.status(context) is ShizukuGateway.Status.Ready -> "已获得 Shizuku 授权，可通过 Shizuku 写入"
        else -> "未授权（需要 Root / Shizuku，或 adb 授予 WRITE_SECURE_SETTINGS）"
    }

    private fun unknownKeyMessage(key: String?): String {
        val shown = key?.trim().orEmpty().ifEmpty { "（空）" }
        return "不支持的设置项：$shown。可用：" + SystemSettingsLogic.specs.joinToString(", ") { it.id }
    }

    private fun pluggedLabel(plugged: Int): String = when {
        plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "交流电源"
        plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "USB"
        plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "无线充电"
        else -> "未知电源"
    }

    private fun brightnessModeLabel(mode: Int?): String = when (mode) {
        1 -> "自动亮度"
        0 -> "手动亮度"
        else -> "亮度模式未知"
    }

    private fun boolLabel(value: Int?): String = when (value) {
        1 -> "已开启"
        0 -> "已关闭"
        else -> "未知"
    }

    private fun ringerLabel(mode: Int?): String = when (mode) {
        AudioManager.RINGER_MODE_SILENT -> "静音"
        AudioManager.RINGER_MODE_VIBRATE -> "振动"
        AudioManager.RINGER_MODE_NORMAL -> "响铃"
        else -> "未知"
    }

    private fun formatTimeout(ms: Int): String {
        val seconds = ms / 1000
        val readable = if (seconds >= 60) "${seconds / 60} 分 ${seconds % 60} 秒" else "$seconds 秒"
        return "$ms 毫秒（$readable）"
    }
}