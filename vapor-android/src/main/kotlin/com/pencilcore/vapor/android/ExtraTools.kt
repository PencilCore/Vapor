// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.app.WallpaperManager
import android.app.usage.NetworkStatsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 其余系统级工具（6 个）：应用使用时长、流量统计、电池详情、直接拨号、设置壁纸、设置铃声。
 */
internal class ExtraTools(private val env: ToolEnv) {
    private val context = env.context
    private val gate = env.gate

    fun all(): List<DeviceTool> = listOf(
        appUsageStats(),
        appDataUsage(),
        batteryDetail(),
        dialDirect(),
        wallpaperSet(),
        ringtoneSet(),
    )

    private fun labelOf(pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun appUsageStats(): DeviceTool = env.tool(
        name = "app_usage_stats",
        label = "应用使用时长",
        description = "Show screen-time ranking per app for the last N days (UsageStatsManager): foreground time and launch count. Requires usage access.",
        parameters = toolSchema {
            put("days", intParam("How many days to look back, default 1 (today), max 7."))
            put("limit", intParam("Max apps to list, default 15, max 30."))
        },
        capability = DeviceCapability.USAGE_STATS,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.USAGE_STATS)
        if (!status.available) return@tool errorResult(status.detail)
        val days = (params.intArg("days") ?: 1).coerceIn(1, 7)
        val limit = (params.intArg("limit") ?: 15).coerceIn(1, 30)
        withContext(Dispatchers.IO) {
            runCatching {
                val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                    ?: return@runCatching errorResult("使用情况服务不可用")
                val end = System.currentTimeMillis()
                val start = end - days * 86_400_000L
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end).orEmpty()
                // UsageStats.appLaunchCount 不是公开 SDK 字段（编译期不可用）；
                // 启动次数改用 UsageEvents 的前台切换事件统计（MOVE_TO_FOREGROUND 在 API 29+ 即 ACTIVITY_RESUMED）。
                val launchCounts = HashMap<String, Int>()
                runCatching {
                    val events = usm.queryEvents(start, end)
                    if (events != null) {
                        val event = android.app.usage.UsageEvents.Event()
                        while (events.hasNextEvent()) {
                            events.getNextEvent(event)
                            @Suppress("DEPRECATION")
                            if (event.eventType == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND) {
                                val pkg = event.packageName ?: continue
                                launchCounts[pkg] = (launchCounts[pkg] ?: 0) + 1
                            }
                        }
                    }
                }
                val aggregated = LinkedHashMap<String, Pair<Long, Int>>()
                for (s in stats) {
                    if (s.totalTimeInForeground <= 0) continue
                    val prev = aggregated[s.packageName]
                    aggregated[s.packageName] = ((prev?.first ?: 0L) + s.totalTimeInForeground) to ((prev?.second ?: 0) + (launchCounts[s.packageName] ?: 0))
                }
                if (aggregated.isEmpty()) {
                    return@runCatching okResult("近 $days 天没有可用的使用记录（可能未授予使用情况访问权限，或系统尚未生成数据）")
                }
                val sorted = aggregated.entries.sortedByDescending { it.value.first }.take(limit)
                val totalMs = aggregated.values.sumOf { it.first }
                val text = buildString {
                    appendLine("近 $days 天各应用前台使用时长（合计 ${DeviceLogic.formatDuration(totalMs / 1000)}）：")
                    sorted.forEach { (pkg, value) ->
                        val secs = value.first / 1000
                        appendLine("- ${labelOf(pkg)}（$pkg）：${DeviceLogic.formatDuration(secs)}，启动 ${value.second} 次")
                    }
                }.trimEnd()
                okResult(text)
            }.getOrElse { errorResult("读取使用时长失败：${it.message ?: "缺少使用情况访问权限"}") }
        }
    }

    private fun appDataUsage(): DeviceTool = env.tool(
        name = "app_data_usage",
        label = "流量统计",
        description = "Show total mobile and Wi-Fi data usage (rx+tx bytes) for the last N days via NetworkStatsManager. Requires usage access (mobile needs phone state/operator support).",
        parameters = toolSchema {
            put("days", intParam("Days to look back, default 1, max 7."))
        },
        capability = DeviceCapability.USAGE_STATS,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.USAGE_STATS)
        if (!status.available) return@tool errorResult(status.detail)
        val days = (params.intArg("days") ?: 1).coerceIn(1, 7)
        withContext(Dispatchers.IO) {
            val nsm = context.getSystemService(Context.NETWORK_STATS_SERVICE) as? NetworkStatsManager
                ?: return@withContext errorResult("流量统计服务不可用")
            val end = System.currentTimeMillis()
            val start = end - days * 86_400_000L
            fun sum(type: Int, subscriberId: String?): Long {
                val bucket = nsm.querySummary(type, subscriberId, start, end) ?: return 0L
                var total = 0L
                runCatching {
                    val stats = android.app.usage.NetworkStats.Bucket()
                    while (bucket.hasNextBucket()) {
                        bucket.getNextBucket(stats)
                        total += stats.rxBytes + stats.txBytes
                    }
                }
                runCatching { bucket.close() }
                return total
            }
            val wifi = runCatching { sum(ConnectivityManager.TYPE_WIFI, null) }.getOrElse { -1L }
            val mobile = runCatching { sum(ConnectivityManager.TYPE_MOBILE, null) }.getOrElse { -1L }
            okResult(
                buildString {
                    appendLine("近 $days 天流量统计：")
                    appendLine("- Wi-Fi：${if (wifi < 0) "读取失败" else DeviceLogic.formatBytes(wifi)}")
                    appendLine("- 移动数据：${if (mobile < 0) "读取失败（部分机型需要电话状态权限或运营商支持）" else DeviceLogic.formatBytes(mobile)}")
                    append("说明：按整机统计（所有应用合计），数据来自系统 NetworkStats。")
                },
            )
        }
    }

    private fun batteryDetail(): DeviceTool = env.tool(
        name = "battery_detail",
        label = "电池详情",
        description = "Read detailed battery info: level, status, health, temperature, voltage, technology, charge counter and current.",
        parameters = toolSchema(),
        capability = DeviceCapability.BATTERY,
        group = "device",
        sensitive = false,
    ) { _ ->
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val tempC = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.let { it / 10.0 }
        val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }
        val health = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1) ?: -1
        val healthLabel = when (health) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "良好"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "过热"
            BatteryManager.BATTERY_HEALTH_DEAD -> "已损坏"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "电压过高"
            BatteryManager.BATTERY_HEALTH_COLD -> "温度过低"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "未知故障"
            else -> "未知"
        }
        val tech = intent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY).orEmpty().ifEmpty { "未知" }
        val chargeCounter = runCatching { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) }.getOrNull()
        val currentNow = runCatching { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }.getOrNull()
        val cycle = if (Build.VERSION.SDK_INT >= 34) intent?.getIntExtra("android.os.extra.CYCLE_COUNT", -1)?.takeIf { it >= 0 } else null
        okResult(
            buildString {
                appendLine("电量：${if (percent >= 0) "$percent%" else "未知"}")
                appendLine("健康状态：$healthLabel")
                appendLine("电池温度：${tempC?.let { "%.1f °C".format(Locale.ROOT, it) } ?: "未知"}")
                appendLine("电压：${voltageMv?.let { "$it mV" } ?: "未知"}")
                appendLine("电池技术：$tech")
                if (chargeCounter != null && chargeCounter > 0) appendLine("剩余电荷量：${chargeCounter / 1000} mAh（估算）")
                if (currentNow != null && currentNow != 0) appendLine("当前电流：${"%.0f".format(Locale.ROOT, currentNow / 1000.0)} mA（负值=放电，因机型而异）")
                if (cycle != null) appendLine("循环次数：$cycle 次")
                append("充电状态：" + when (intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
                    BatteryManager.BATTERY_STATUS_CHARGING -> "充电中"
                    BatteryManager.BATTERY_STATUS_DISCHARGING -> "放电中"
                    BatteryManager.BATTERY_STATUS_FULL -> "已充满"
                    BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "已插电未充电"
                    else -> "未知"
                })
            },
        )
    }

    private fun dialDirect(): DeviceTool = env.tool(
        name = "dial_direct",
        label = "直接拨号",
        description = "Place a phone call directly to a number (ACTION_CALL). Requires CALL_PHONE permission.",
        parameters = toolSchema(required = listOf("number")) {
            put("number", stringParam("Phone number to call, e.g. 10086 or +8613800000000"))
        },
        capability = DeviceCapability.CALL_PHONE,
        group = "actions",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.CALL_PHONE)
        if (!status.available) return@tool errorResult(status.detail)
        val number = params.stringArg("number")?.trim().orEmpty()
        if (number.isEmpty()) return@tool errorResult("缺少 number 参数")
        if (!Regex("^[+0-9*#, ]{2,30}$").matches(number)) return@tool errorResult("号码格式不合法：$number")
        runCatching {
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(number))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.fold(
            onSuccess = { okResult("已拨打 $number（系统正在呼出；如未接通可检查信号/通话权限）") },
            onFailure = { errorResult("拨号失败：${it.message ?: "没有拨打电话权限或没有可处理通话的应用"}") },
        )
    }

    private fun wallpaperSet(): DeviceTool = env.tool(
        name = "wallpaper_set",
        label = "设置壁纸",
        description = "Set the wallpaper from an image file path on the device (file must be readable by Vapor, e.g. under app storage or with photo permission).",
        parameters = toolSchema(required = listOf("path")) {
            put("path", stringParam("Absolute path to an image file on the device"))
            put("target", stringParam("home (default) | lock | both"))
        },
        capability = DeviceCapability.MEDIA_LIBRARY,
        group = "media",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.MEDIA_LIBRARY)
        if (!status.available) return@tool errorResult(status.detail)
        val path = params.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty() || !path.startsWith("/")) return@tool errorResult("path 需要是设备上的绝对路径")
        val target = params.stringArg("target")?.trim()?.lowercase().orEmpty().ifEmpty { "home" }
        val flags = when (target) {
            "home" -> WallpaperManager.FLAG_SYSTEM
            "lock" -> WallpaperManager.FLAG_LOCK
            "both" -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
            else -> return@tool errorResult("不支持的 target：$target（可用 home / lock / both）")
        }
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(path)
                if (!file.exists() || !file.isFile) return@runCatching errorResult("文件不存在或不可读：$path（可先把图片放到应用可读目录，或授予相册权限）")
                val bitmap = BitmapFactory.decodeFile(path) ?: return@runCatching errorResult("无法解码图片：$path（不是有效的图片文件）")
                WallpaperManager.getInstance(context).setBitmap(bitmap, null, true, flags)
                bitmap.recycle()
                okResult("已设置壁纸（目标：$target）：$path")
            }.getOrElse { errorResult("设置壁纸失败：${it.message ?: "没有设置壁纸权限或文件不可读"}") }
        }
    }

    private fun ringtoneSet(): DeviceTool = env.tool(
        name = "ringtone_set",
        label = "设置铃声",
        description = "Set the default ringtone / notification sound / alarm sound from an audio file path. Requires modify-system-settings permission.",
        parameters = toolSchema(required = listOf("path")) {
            put("path", stringParam("Absolute path to an audio file on the device"))
            put("type", stringParam("ringtone (default) | notification | alarm"))
        },
        capability = DeviceCapability.WRITE_SETTINGS,
        group = "media",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.WRITE_SETTINGS)
        if (!status.available) return@tool errorResult("${status.detail}；设置铃声需要「修改系统设置」权限，请到权限中心开启")
        val path = params.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty() || !path.startsWith("/")) return@tool errorResult("path 需要是设备上的绝对路径")
        val type = params.stringArg("type")?.trim()?.lowercase().orEmpty().ifEmpty { "ringtone" }
        val setting = when (type) {
            "ringtone", "ring" -> RingtoneManager.TYPE_RINGTONE
            "notification", "notify" -> RingtoneManager.TYPE_NOTIFICATION
            "alarm" -> RingtoneManager.TYPE_ALARM
            else -> return@tool errorResult("不支持的 type：$type（可用 ringtone / notification / alarm）")
        }
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(path)
                if (!file.exists() || !file.isFile) return@runCatching errorResult("文件不存在或不可读：$path")
                val uri = Uri.fromFile(file)
                RingtoneManager.setActualDefaultRingtoneUri(context, setting, uri)
                val actual = runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, setting) }.getOrNull()
                if (actual?.toString() == uri.toString()) {
                    okResult("已设置${when (type) { "notification" -> "通知音"; "alarm" -> "闹钟铃声"; else -> "来电铃声" }}：$path")
                } else {
                    errorResult("设置铃声未生效：回读当前默认铃声为 ${actual ?: "空"}，不是 $path（系统可能拒绝该文件或需要重新授予「修改系统设置」权限）")
                }
            }.getOrElse { errorResult("设置铃声失败：${it.message ?: "系统拒绝（文件不可读或权限不足）"}") }
        }
    }
}