// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** 系统信息类工具（9 个）：内存、CPU、屏幕、Wi-Fi、开机时长、传感器、温度、图形、流量。 */
internal class SystemTools(private val env: ToolEnv) {
    private val context = env.context
    private val gate = env.gate

    fun all(): List<DeviceTool> = listOf(
        memoryStatus(),
        cpuInfo(),
        screenInfo(),
        wifiInfo(),
        uptime(),
        sensors(),
        thermalStatus(),
        graphicsInfo(),
        networkTraffic(),
    )

    private fun memoryStatus(): DeviceTool = env.tool(
        name = "get_memory_status",
        label = "内存状态",
        description = "Read device RAM total, used, free and low-memory status; use together with battery and storage status.",
        parameters = toolSchema(),
        capability = DeviceCapability.SYSTEM_INFO,
        group = "system",
        exposure = ToolExposure.DIRECT,
    ) { _ ->
        runCatching {
            val manager = context.getSystemService(ActivityManager::class.java)
                ?: return@runCatching errorResult("设备没有 ActivityManager")
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            val used = info.totalMem - info.availMem
            okResult(
                buildString {
                    appendLine("内存总量：${DeviceLogic.formatBytes(info.totalMem)}")
                    appendLine("已使用：${DeviceLogic.formatBytes(used)}（${(used * 100 / info.totalMem.coerceAtLeast(1))}%）")
                    appendLine("可用：${DeviceLogic.formatBytes(info.availMem)}")
                    append("低内存状态：${if (info.lowMemory) "是（系统处于低内存）" else "否"}")
                },
            )
        }.getOrElse { errorResult("读取内存失败：${it.message}") }
    }

    private fun cpuInfo(): DeviceTool = env.tool(
        name = "get_cpu_info",
        label = "CPU 信息",
        description = "Read CPU architecture, core count, hardware model, current frequency of each core and supported ABIs.",
        parameters = toolSchema(),
        capability = DeviceCapability.SYSTEM_INFO,
        group = "system",
    ) { _ ->
        runCatching {
            val cores = Runtime.getRuntime().availableProcessors()
            val hardware = runCatching {
                File("/proc/cpuinfo").readLines()
                    .firstOrNull { it.startsWith("Hardware") || it.startsWith("model name") }
                    ?.substringAfter(':')?.trim()
            }.getOrNull() ?: Build.HARDWARE
            val freqs = (0 until cores).mapNotNull { index ->
                val path = "/sys/devices/system/cpu/cpu$index/cpufreq/scaling_cur_freq"
                val kHz = runCatching { File(path).readText().trim().toLong() }.getOrNull()
                kHz?.let { String.format(Locale.ROOT, "cpu%d: %.2f GHz", index, it / 1_000_000.0) }
            }
            okResult(
                buildString {
                    appendLine("型号：${Build.MANUFACTURER} ${Build.MODEL}（硬件 ${Build.HARDWARE}，${hardware}）")
                    appendLine("架构：${Os.uname().machine}，核心数：$cores")
                    appendLine("系统 ABI：${Build.SUPPORTED_ABIS.joinToString(", ")}")
                    if (freqs.isNotEmpty()) {
                        appendLine("当前频率：")
                        freqs.forEach { appendLine("  $it") }
                    }
                    append("CPU 温度：${readCpuTemperature() ?: "未公开该节点（需要 Root 或无权限）"}")
                },
            )
        }.getOrElse { errorResult("读取 CPU 信息失败：${it.message}") }
    }

    private fun readCpuTemperature(): String? {
        val zones = File("/sys/class/thermal").listFiles()
            ?.filter { it.name.startsWith("thermal_zone") }
            ?: return null
        for (zone in zones) {
            val type = runCatching { File(zone, "type").readText().trim() }.getOrNull() ?: continue
            if (!type.contains("cpu", ignoreCase = true) && !type.contains("soc", ignoreCase = true) && !type.contains("tsens", ignoreCase = true)) continue
            val temp = runCatching { File(zone, "temp").readText().trim().toLong() }.getOrNull() ?: continue
            val celsius = if (temp > 1000) temp / 1000.0 else temp.toDouble()
            if (celsius > 0 && celsius < 150) return String.format(Locale.ROOT, "%s：%.1f°C", type, celsius)
        }
        return null
    }

    private fun screenInfo(): DeviceTool = env.tool(
        name = "get_screen_info",
        label = "屏幕信息",
        description = "Read screen resolution, density, refresh rate, rotation and current brightness.",
        parameters = toolSchema(),
        capability = DeviceCapability.SYSTEM_INFO,
        group = "system",
    ) { _ ->
        runCatching {
            val metrics = context.resources.displayMetrics
            val display = context.getSystemService(android.hardware.display.DisplayManager::class.java)
                ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val real = android.util.DisplayMetrics().also { dm ->
                if (display != null) display.getRealMetrics(dm) else dm.setTo(metrics)
            }
            val refresh = display?.mode?.refreshRate
            @Suppress("DEPRECATION")
            val rotation = display?.rotation ?: 0
            val rotationLabel = when (rotation) {
                android.view.Surface.ROTATION_0 -> "0°（竖屏）"
                android.view.Surface.ROTATION_90 -> "90°"
                android.view.Surface.ROTATION_180 -> "180°"
                android.view.Surface.ROTATION_270 -> "270°"
                else -> rotation.toString()
            }
            val brightness = runCatching {
                Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 0)
            }.getOrDefault(0)
            okResult(
                buildString {
                    appendLine("分辨率：${real.widthPixels} × ${real.heightPixels} px（整屏物理分辨率）")
                    appendLine("像素密度：${metrics.densityDpi} dpi（缩放 ${metrics.density}）")
                    appendLine("刷新率：${refresh?.let { String.format(Locale.ROOT, "%.1f Hz", it) } ?: "未知"}")
                    appendLine("屏幕旋转：$rotationLabel")
                    append("当前亮度：$brightness / 255")
                },
            )
        }.getOrElse { errorResult("读取屏幕信息失败：${it.message}") }
    }

    private fun wifiInfo(): DeviceTool = env.tool(
        name = "get_wifi_info",
        label = "Wi-Fi 信息",
        description = "Read current Wi-Fi connection info: SSID, RSSI, link speed, frequency, IP; reading the SSID requires location permission.",
        parameters = toolSchema(),
        capability = DeviceCapability.SYSTEM_INFO,
        group = "system",
    ) { _ ->
        runCatching {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
                ?: return@runCatching errorResult("设备没有 Wi-Fi 模块")
            @Suppress("DEPRECATION")
            val info = wifi.connectionInfo
            if (info == null || info.networkId == -1) {
                // Android 10+ 未授予定位权限时 connectionInfo 会被脱敏成 networkId=-1，不能据此断言未连接；
                // 改用 ConnectivityManager + LinkProperties 回退判断当前活动网络是否 Wi-Fi 并读出 IP。
                val cm = context.getSystemService(ConnectivityManager::class.java)
                val network = cm?.activeNetwork
                val caps = if (network != null) cm?.getNetworkCapabilities(network) else null
                val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                if (!onWifi) return@runCatching okResult("当前未连接 Wi-Fi（networkId=-1）")
                // LinkProperties 可能先列出 VPN/隧道地址，优先取 wlan* 网卡上的非回环 IPv4
                val ip = runCatching {
                    java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                        .filter { it.isUp && !it.isLoopback && it.name.startsWith("wlan") }
                        .flatMap { it.inetAddresses.toList() }
                        .firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress }
                        ?.hostAddress
                }.getOrNull()
                    ?: cm?.getLinkProperties(network)?.linkAddresses
                        ?.firstOrNull { it.address is java.net.Inet4Address }?.address?.hostAddress
                return@runCatching okResult(
                    buildString {
                        appendLine("SSID：无法读取（需要定位权限才能看到 Wi-Fi 名称，请在权限中心授予定位权限）")
                        appendLine("信号强度：无法读取（需要定位权限）")
                        appendLine("IP 地址：${ip ?: "未知"}")
                        append("是否开启 Wi-Fi：${if (wifi.isWifiEnabled) "是" else "否"}（已连接 Wi-Fi，networkId 被系统脱敏）")
                    },
                )
            }
            val ssidRaw = @Suppress("DEPRECATION") info.ssid
            val ssid = when {
                ssidRaw.isNullOrBlank() -> "未知"
                ssidRaw == "<unknown ssid>" -> "无法读取（需要定位权限才能看到 SSID）"
                else -> ssidRaw.trim('"')
            }
            okResult(
                buildString {
                    appendLine("SSID：$ssid")
                    appendLine("信号强度：${info.rssi} dBm（${wifiSignalLabel(info.rssi)}）")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        appendLine("链接速率：${info.linkSpeed} Mbps（当前频段 ${info.frequency} MHz）")
                    } else {
                        @Suppress("DEPRECATION")
                        appendLine("链接速率：${info.linkSpeed} Mbps（${info.frequency} MHz）")
                    }
                    @Suppress("DEPRECATION")
                    appendLine("IP 地址：${if (info.ipAddress == 0) "未知" else intToIp(info.ipAddress)}")
                    append("是否开启 Wi-Fi：${if (wifi.isWifiEnabled) "是" else "否"}")
                },
            )
        }.getOrElse { errorResult("读取 Wi-Fi 信息失败：${it.message}") }
    }

    private fun wifiSignalLabel(rssi: Int): String = when {
        rssi >= -50 -> "极好"
        rssi >= -65 -> "良好"
        rssi >= -75 -> "一般"
        rssi >= -85 -> "较弱"
        else -> "很差"
    }

    private fun intToIp(ip: Int): String =
        listOf(ip and 0xff, ip shr 8 and 0xff, ip shr 16 and 0xff, ip shr 24 and 0xff).joinToString(".")

    private fun uptime(): DeviceTool = env.tool(
        name = "get_uptime",
        label = "开机时长",
        description = "Read device uptime since boot, deep-sleep time estimate and current time.",
        parameters = toolSchema(),
        capability = DeviceCapability.SYSTEM_INFO,
        group = "system",
    ) { _ ->
        runCatching {
            val elapsed = SystemClock.elapsedRealtime() / 1000
            val awake = SystemClock.uptimeMillis() / 1000
            okResult(
                buildString {
                    appendLine("开机时长：${DeviceLogic.formatDuration(elapsed)}（约 ${elapsed / 3600} 小时）")
                    appendLine("CPU 运行时长：${DeviceLogic.formatDuration(awake)}")
                    append("当前时间：${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())}")
                },
            )
        }.getOrElse { errorResult("读取开机时长失败：${it.message}") }
    }

    private fun sensors(): DeviceTool = env.tool(
        name = "list_sensors",
        label = "传感器列表",
        description = "List device sensors: name, type, vendor and power.",
        parameters = toolSchema(),
        capability = DeviceCapability.SYSTEM_INFO,
        group = "system",
    ) { _ ->
        runCatching {
            val manager = context.getSystemService(SensorManager::class.java)
                ?: return@runCatching errorResult("设备没有传感器管理服务")
            val list = manager.getSensorList(Sensor.TYPE_ALL)
            if (list.isEmpty()) return@runCatching okResult("设备没有可用的传感器")
            okResult(
                buildString {
                    appendLine("共 ${list.size} 个传感器：")
                    list.take(40).forEach { sensor ->
                        appendLine("- ${sensor.name}（${sensor.vendor}，类型 ${sensor.type}，功耗 ${sensor.power} mA）")
                    }
                    if (list.size > 40) append("…（其余 ${list.size - 40} 个已省略）")
                },
            )
        }.getOrElse { errorResult("读取传感器失败：${it.message}") }
    }

    private fun thermalStatus(): DeviceTool = env.tool(
        name = "get_thermal_status",
        label = "温度状态",
        description = "Read device thermal throttling level and battery temperature.",
        parameters = toolSchema(),
        capability = DeviceCapability.SYSTEM_INFO,
        group = "system",
    ) { _ ->
        runCatching {
            val power = context.getSystemService(PowerManager::class.java)
            val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { power?.currentThermalStatus }.getOrNull()
            } else null
            val statusLabel = when (status) {
                PowerManager.THERMAL_STATUS_NONE -> "正常"
                PowerManager.THERMAL_STATUS_LIGHT -> "轻微发热"
                PowerManager.THERMAL_STATUS_MODERATE -> "中度发热"
                PowerManager.THERMAL_STATUS_SEVERE -> "严重过热"
                PowerManager.THERMAL_STATUS_CRITICAL -> "临界过热"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "紧急过热"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "即将关机"
                null -> "当前系统不提供过热等级（Android 10+）"
                else -> status.toString()
            }
            val batteryTemp = runCatching {
                val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            }.getOrNull()?.takeIf { it != Int.MIN_VALUE }
            okResult(
                buildString {
                    appendLine("过热保护等级：$statusLabel")
                    append(
                        "电池温度：" + if (batteryTemp != null) {
                            String.format(Locale.ROOT, "%.1f °C", batteryTemp / 10.0)
                        } else {
                            "未知"
                        },
                    )
                },
            )
        }.getOrElse { errorResult("读取温度状态失败：${it.message}") }
    }

    private fun graphicsInfo(): DeviceTool = env.tool(
        name = "get_graphics_info",
        label = "图形信息",
        description = "Read system version, GPU/OpenGL ES version and Vulkan support.",
        parameters = toolSchema(),
        capability = DeviceCapability.SYSTEM_INFO,
        group = "system",
    ) { _ ->
        runCatching {
            val activity = context.getSystemService(ActivityManager::class.java)
            val configuration = activity?.deviceConfigurationInfo
            val gles = configuration?.let { String.format(Locale.ROOT, "%d.%d", it.reqGlEsVersion shr 16, it.reqGlEsVersion and 0xffff) }
                ?: "未知"
            val vulkan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val level = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)
                if (level) "支持" else "不支持或未声明"
            } else {
                "不支持"
            }
            okResult(
                buildString {
                    appendLine("Android 版本：${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
                    appendLine("OpenGL ES：$gles")
                    appendLine("Vulkan：$vulkan")
                    append("屏幕尺寸等级：${configuration?.glEsVersion?.let { "GL ES 声明 $it" } ?: "未知"}")
                },
            )
        }.getOrElse { errorResult("读取图形信息失败：${it.message}") }
    }

    private fun networkTraffic(): DeviceTool = env.tool(
        name = "get_network_traffic",
        label = "流量统计",
        description = "Read cumulative mobile data and total network traffic since boot.",
        parameters = toolSchema(),
        capability = DeviceCapability.SYSTEM_INFO,
        group = "system",
    ) { _ ->
        runCatching {
            val totalRx = TrafficStats.getTotalRxBytes().takeIf { it >= 0 } ?: 0
            val totalTx = TrafficStats.getTotalTxBytes().takeIf { it >= 0 } ?: 0
            val mobileRx = TrafficStats.getMobileRxBytes().takeIf { it >= 0 } ?: 0
            val mobileTx = TrafficStats.getMobileTxBytes().takeIf { it >= 0 } ?: 0
            okResult(
                buildString {
                    appendLine("统计起止：自本次开机以来")
                    appendLine("总流量：下载 ${DeviceLogic.formatBytes(totalRx)}，上传 ${DeviceLogic.formatBytes(totalTx)}")
                    append("移动数据：下载 ${DeviceLogic.formatBytes(mobileRx)}，上传 ${DeviceLogic.formatBytes(mobileTx)}")
                },
            )
        }.getOrElse { errorResult("读取流量统计失败：${it.message}") }
    }
}