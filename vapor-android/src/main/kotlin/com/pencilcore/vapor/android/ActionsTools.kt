// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import com.pencilcore.vapor.core.AgentToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** 系统操作类工具（10 个）：打开设置、分享、拨号、短信、邮件、日历、闹钟、定时器、地图、通知。 */
internal class ActionsTools(private val env: ToolEnv) {
    private val context = env.context

    fun all(): List<DeviceTool> = listOf(
        openSettings(),
        shareText(),
        dialNumber(),
        composeSms(),
        sendEmail(),
        createCalendarEvent(),
        setAlarm(),
        setTimer(),
        openMap(),
        postNotification(),
    )

    private fun launch(intent: Intent): String? {
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            // 这些系统界面都开在主屏上：之后返回等动作默认落回主屏。
            InputTarget.noteMain()
            null
        } catch (error: ActivityNotFoundException) {
            "没有可以处理该操作的应用"
        } catch (error: SecurityException) {
            "系统拒绝了该操作：${error.message ?: "权限不足"}"
        } catch (error: Exception) {
            "启动失败：${error.message}"
        }
    }

    // _settings(section): 打开系统设置指定页面
    private fun openSettings(): DeviceTool = env.tool(
        name = "open_settings",
        label = "打开设置",
        description = "Open a system settings page by section keyword: wifi, bluetooth, location, display, sound, battery, storage, apps, accessibility, notification, data, airplane, hotspot, nfc, privacy, security, home.",
        parameters = toolSchema {
            put("section", stringParam("Settings section: wifi/bluetooth/location/display/sound/battery/storage/apps/accessibility/notification/data/airplane/hotspot/nfc/privacy/security/home."))
        },
        capability = DeviceCapability.INTENTS,
        group = "actions",
        sensitive = true,
    ) { params ->
        val section = params.stringArg("section")?.trim()?.lowercase(Locale.ROOT).orEmpty().ifEmpty { "home" }
        val action = when (section) {
            "wifi", "wlan" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth", "bt" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "location", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "display", "screen" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "audio" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "apps", "app" -> Settings.ACTION_APPLICATION_SETTINGS
            "accessibility", "a11y" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "notification", "notifications" -> Settings.ACTION_APP_NOTIFICATION_SETTINGS
            "notification_access", "notification_listener" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
            "data", "mobile_data" -> Settings.ACTION_DATA_ROAMING_SETTINGS
            "airplane", "flight" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "hotspot", "tethering" -> Settings.ACTION_WIRELESS_SETTINGS
            "nfc" -> Settings.ACTION_NFC_SETTINGS
            "privacy" -> Settings.ACTION_PRIVACY_SETTINGS
            "security" -> Settings.ACTION_SECURITY_SETTINGS
            "home", "settings" -> Settings.ACTION_SETTINGS
            else -> null
        }
        if (action == null) {
            return@tool errorResult("不支持的 settings 分类：$section。可用：wifi/bluetooth/location/display/sound/battery/storage/apps/accessibility/notification/data/airplane/hotspot/nfc/privacy/security/home")
        }
        val intent = Intent(action).apply {
            if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        }
        val error = launch(intent)
        if (error == null) okResult("已打开系统设置（$section）") else errorResult(error)
    }

    private fun shareText(): DeviceTool = env.tool(
        name = "share_text",
        label = "分享文本",
        description = "Share plain text via the system share sheet (choose target app).",
        parameters = toolSchema(required = listOf("text")) {
            put("text", stringParam("Text to share."))
            put("title", stringParam("Optional chooser title."))
        },
        capability = DeviceCapability.INTENTS,
        group = "actions",
        sensitive = true,
    ) { params ->
        val text = params.stringArg("text").orEmpty()
        if (text.isEmpty()) return@tool errorResult("缺少 text 参数")
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, params.stringArg("title") ?: "分享文本")
        val error = launch(chooser)
        if (error == null) okResult("已调起分享面板（${text.length} 字）") else errorResult(error)
    }

    private fun dialNumber(): DeviceTool = env.tool(
        name = "dial_number",
        label = "拨号",
        description = "Open the dialer with a phone number pre-filled (does not auto-call).",
        parameters = toolSchema(required = listOf("number")) {
            put("number", stringParam("Phone number to dial."))
        },
        capability = DeviceCapability.INTENTS,
        group = "actions",
        sensitive = true,
    ) { params ->
        val number = params.stringArg("number")?.trim().orEmpty()
        if (number.isEmpty()) return@tool errorResult("缺少 number 参数")
        if (!number.matches(Regex("^[0-9+*#(),.\\- ]{2,32}$"))) return@tool errorResult("号码格式不合法：$number")
        val error = launch(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
        if (error == null) okResult("已打开拨号盘，号码：$number") else errorResult(error)
    }

    private fun composeSms(): DeviceTool = env.tool(
        name = "compose_sms",
        label = "写短信",
        description = "Open the SMS compose screen with recipient and body pre-filled (does not auto-send).",
        parameters = toolSchema(required = listOf("number")) {
            put("number", stringParam("Recipient phone number."))
            put("body", stringParam("Optional SMS body."))
        },
        capability = DeviceCapability.INTENTS,
        group = "actions",
        sensitive = true,
    ) { params ->
        val number = params.stringArg("number")?.trim().orEmpty()
        if (number.isEmpty()) return@tool errorResult("缺少 number 参数")
        if (!number.matches(Regex("^[0-9+*#(),.\\- ]{2,32}$"))) return@tool errorResult("号码格式不合法：$number")
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
            params.stringArg("body")?.let { putExtra("sms_body", it) }
        }
        val error = launch(intent)
        if (error == null) okResult("已打开发送短信界面：$number") else errorResult(error)
    }

    private fun sendEmail(): DeviceTool = env.tool(
        name = "send_email",
        label = "写邮件",
        description = "Open the email compose screen with recipient, subject and body pre-filled (does not auto-send).",
        parameters = toolSchema(required = listOf("to")) {
            put("to", stringParam("Recipient email address."))
            put("subject", stringParam("Optional subject."))
            put("body", stringParam("Optional body text."))
        },
        capability = DeviceCapability.INTENTS,
        group = "actions",
        sensitive = true,
    ) { params ->
        val to = params.stringArg("to")?.trim().orEmpty()
        if (to.isEmpty()) return@tool errorResult("缺少 to 参数")
        if (!to.contains('@') || to.any { it.isWhitespace() }) return@tool errorResult("邮箱格式不合法：$to")
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
            params.stringArg("subject")?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
            params.stringArg("body")?.let { putExtra(Intent.EXTRA_TEXT, it) }
        }
        val error = launch(intent)
        if (error == null) okResult("已打开邮件撰写界面：$to") else errorResult(error)
    }

    private fun createCalendarEvent(): DeviceTool = env.tool(
        name = "create_calendar_event",
        label = "新建日程",
        description = "Open the calendar event editor with title, start/end time, optional location and notes pre-filled (user saves manually). Times accept epoch millis or \"yyyy-MM-dd HH:mm\".",
        parameters = toolSchema(required = listOf("title")) {
            put("title", stringParam("Event title."))
            put("begin", stringParam("Start time: epoch millis or yyyy-MM-dd HH:mm."))
            put("end", stringParam("End time: epoch millis or yyyy-MM-dd HH:mm."))
            put("location", stringParam("Optional location."))
            put("notes", stringParam("Optional notes/description."))
        },
        capability = DeviceCapability.INTENTS,
        group = "actions",
        sensitive = true,
    ) { params ->
        val title = params.stringArg("title")?.trim().orEmpty()
        if (title.isEmpty()) return@tool errorResult("缺少 title 参数")
        val start = parseTime(params.stringArg("begin")) ?: System.currentTimeMillis()
        val end = parseTime(params.stringArg("end")) ?: (start + 3_600_000L)
        if (end <= start) return@tool errorResult("结束时间必须晚于开始时间")
        val intent = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI).apply {
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            params.stringArg("location")?.takeIf { it.isNotBlank() }?.let { putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
            params.stringArg("notes")?.takeIf { it.isNotBlank() }?.let { putExtra(CalendarContract.Events.DESCRIPTION, it) }
        }
        val error = launch(intent)
        if (error == null) {
            val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            okResult("已打开新建日程界面：「$title」 ${formatter.format(java.util.Date(start))} ~ ${formatter.format(java.util.Date(end))}")
        } else {
            errorResult(error)
        }
    }

    private fun parseTime(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { return it }
        val normalized = text.replace("T", " ").replace("/", "-")
        val pattern = if (normalized.length <= 10) "yyyy-MM-dd" else "yyyy-MM-dd HH:mm"
        return runCatching { SimpleDateFormat(pattern, Locale.getDefault()).parse(normalized)?.time }.getOrNull()
    }

    private fun setAlarm(): DeviceTool = env.tool(
        name = "set_alarm",
        label = "设置闹钟",
        description = "Open the clock app to set an alarm at the given hour and minute with an optional label. " +
            "If the user later asks to turn off or cancel the alarm, do NOT call set_alarm again: the system Clock app has no reliable cancel intent, so open the clock app (open_app) and let the user turn it off.",
        parameters = toolSchema(required = listOf("hour", "minute")) {
            put("hour", intParam("Hour of day 0-23."))
            put("minute", intParam("Minute 0-59."))
            put("label", stringParam("Optional alarm label."))
            put("skip_ui", boolParam("Skip clock app confirmation UI if supported, default false."))
        },
        capability = DeviceCapability.INTENTS,
        group = "actions",
        sensitive = true,
    ) { params ->
        val hour = params.intArg("hour") ?: return@tool errorResult("缺少 hour 参数（0-23）")
        val minute = params.intArg("minute") ?: return@tool errorResult("缺少 minute 参数（0-59）")
        if (hour !in 0..23 || minute !in 0..59) return@tool errorResult("时间不合法：$hour:$minute（hour 0-23，minute 0-59）")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            params.stringArg("label")?.takeIf { it.isNotBlank() }?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            if (params.boolArg("skip_ui") == true) putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            // 同 set_timer：绕过“已有任务只提到前台、不交付 Intent”的问题。
            addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        val error = launch(intent)
        if (error == null) {
            okResult("已打开时钟应用设置闹钟：${"%02d:%02d".format(Locale.ROOT, hour, minute)}（如需取消，请在时钟应用里关闭该闹钟）")
        } else {
            errorResult(error)
        }
    }

    private fun setTimer(): DeviceTool = env.tool(
        name = "set_timer",
        label = "定时器",
        description = "Manage the system Clock app's countdown timer (timers are owned by the system Clock app, NOT by Vapor). " +
            "action=set: start a countdown in the system Clock app; pass duration (\"10m\", \"90s\", \"1h30m\", \"10:00\") or minutes / seconds and an optional label. " +
            "action=cancel: stop the running system Clock timer(s). " +
            "Use set for countdown requests such as \"timer for ten minutes\", \"5-minute countdown\", \"remind me in 30 minutes\"; use set_alarm only for an alarm at a specific clock time. " +
            "IMPORTANT: when the user asks to close/cancel/stop/turn off a timer or countdown, call set_timer(action=\"cancel\"). Never call action=set again to \"replace\" a timer and never reply that a timer cannot be cancelled. " +
            "If cancel fails, explain the real reason and what the user can do, and never pretend the timer was cancelled.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("set | cancel: set starts a system Clock countdown; cancel stops the running timer in the system Clock app (use cancel for close/cancel/stop/turn off)."))
            put("duration", stringParam("Countdown length (set), e.g. \"10m\", \"90s\", \"1h30m\", \"10:00\" or \"mm:ss\"; a bare number means seconds."))
            put("minutes", numberParam("Countdown minutes (set), e.g. 3."))
            put("seconds", numberParam("Countdown seconds (set), e.g. 180."))
            put("label", stringParam("Optional timer label (set)."))
            put("skip_ui", boolParam("Start the timer immediately without clock app confirmation when supported, default true."))
        },
        capability = DeviceCapability.INTENTS,
        group = "actions",
        sensitive = true,
    ) { params ->
        val explicit = params.stringArg("action")?.trim()?.lowercase(Locale.ROOT)?.ifEmpty { null }
        val action = explicit ?: "set"
        when (action) {
            "set" -> setSystemTimer(params)
            "cancel", "stop", "dismiss", "off", "delete", "remove", "close" -> cancelSystemTimer()
            else -> errorResult("不支持的 action：${params.stringArg("action")}（可用 set / cancel）")
        }
    }

    private fun setSystemTimer(params: JsonElement): AgentToolResult<Any?> {
        val totalSeconds = DeviceLogic.parseTimerSeconds(
            duration = params.stringArg("duration"),
            minutes = params.doubleArg("minutes"),
            seconds = params.doubleArg("seconds"),
        ) ?: return errorResult(
            "时长不合法或未提供：请传 duration（如 \"10m\"、\"90s\"、\"1h30m\"、\"10分钟\"）或 minutes / seconds，范围 1 秒 ~ 99:59:59；如果要关闭已有定时器请用 action=\"cancel\"",
        )
        val label = params.stringArg("label")?.trim()?.take(100).orEmpty()
        val skipUi = params.boolArg("skip_ui") ?: true
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, totalSeconds.toInt())
            if (label.isNotEmpty()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            if (skipUi) putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            // 时钟 App 已有后台任务时，只有任务栈匹配才会交付 Intent；加 MULTIPLE_TASK 避免“只打开时钟却未设定时器”。
            addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        val canHandle = runCatching { context.packageManager.resolveActivity(intent, 0) != null }.getOrDefault(false)
        if (!canHandle) {
            return errorResult("系统时钟应用不支持定时器（没有应用响应 SET_TIMER）：可以改用 set_alarm 设置具体时刻的闹钟")
        }
        val error = launch(intent)
        if (error != null) return errorResult(error)
        val ringAt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            .format(java.util.Date(System.currentTimeMillis() + totalSeconds * 1000))
        val name = if (label.isNotEmpty()) "「$label」" else ""
        return okResult("已在系统时钟设置定时器${name}：${DeviceLogic.formatDuration(totalSeconds)}（约 $ringAt 响铃）")
    }

    /**
     * 关闭系统时钟里的定时器，不接管定时器生命周期。
     * OnePlus/ColorOS 时钟把计时计划放在 alarm 数据库里，通知接收器不导出且没有公开取消 API；
     * 有 Root 时读取系统时钟数据库拿到真实 schedule id，再让时钟自己的 TimerNotificationReceiver 停止它。
     * 没有 Root 时打开时钟定时器页，让用户手动停止（不会谎称已关闭）。
     */
    private suspend fun cancelSystemTimer(): AgentToolResult<Any?> {
        val onePlusClock = "com.oneplus.deskclock"
        val installed = runCatching { context.packageManager.getPackageInfo(onePlusClock, 0) }.isSuccess
        if (installed) {
            val stopped = cancelOnePlusTimers()
            if (stopped != null) return stopped
        }
        val error = launch(Intent(AlarmClock.ACTION_SHOW_TIMERS).apply { addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK) })
        return errorResult(
            if (error == null) {
                "无法自动关闭系统时钟定时器（需要 Root 授权或系统不支持自动取消）。已打开时钟的定时器页面，请在那里点停止。"
            } else {
                "无法自动关闭系统时钟定时器（需要 Root 授权或系统不支持自动取消），且打开时钟定时器页面失败：$error"
            },
        )
    }

    private suspend fun cancelOnePlusTimers(): AgentToolResult<Any?>? {
        val state = if (RootAccess.cachedState() == RootState.GRANTED) RootState.GRANTED else RootAccess.check(timeoutSeconds = 8L)
        if (state != RootState.GRANTED) return null
        // App 与系统时钟的 SELinux 域/类别不同，Root 不能直接往 App 私有目录写文件；
        // 用 root 的 base64 输出读时钟数据库，解码写入 App 自己创建的临时文件再查 timer_schedule。
        val probe = File(context.cacheDir, "timer_probe_${System.nanoTime()}.db")
        val copied = try {
            withContext(Dispatchers.IO) {
                val result = RootAccess.run(
                    "base64 /data/user_de/0/com.oneplus.deskclock/databases/alarms.db",
                    timeoutSeconds = 10L,
                )
                if (result.timedOut || result.exitCode != 0 || result.output.isBlank()) {
                    false
                } else {
                    val bytes = android.util.Base64.decode(result.output.trim(), android.util.Base64.DEFAULT)
                    probe.writeBytes(bytes)
                    bytes.isNotEmpty()
                }
            }
        } catch (_: Throwable) {
            false
        }
        if (!copied) {
            runCatching { probe.delete() }
            return null
        }
        val ids = try {
            readOnePlusTimerIds(probe)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { probe.delete() }
        }
        if (ids == null) return null
        if (ids.isEmpty()) return okResult("系统时钟里当前没有运行中的定时器。")
        val stopped = ArrayList<Long>()
        val failed = ArrayList<Long>()
        for (id in ids) {
            val result = RootAccess.run(
                "am broadcast -n com.oneplus.deskclock/com.oplus.alarmclock.timer.TimerNotificationReceiver " +
                    "-a com.oplus.alarmclock.Timer.STOP_TIMER --es timerIndex $id",
                timeoutSeconds = 8L,
            )
            val ok = !result.timedOut && result.exitCode == 0 &&
                !result.output.contains("Error", ignoreCase = true) &&
                !result.output.contains("Exception", ignoreCase = true)
            if (ok) stopped += id else failed += id
        }
        return when {
            stopped.isEmpty() -> errorResult("找到 ${ids.size} 个系统定时器，但时钟应用拒绝停止：${failed.joinToString("、") { "#$it" }}")
            failed.isEmpty() -> okResult("已关闭系统时钟里的${if (stopped.size == 1) "定时器" else " ${stopped.size} 个定时器"}。")
            else -> okResult("已关闭 ${stopped.size} 个系统定时器；另有 ${failed.size} 个未能关闭：${failed.joinToString("、") { "#$it" }}")
        }
    }

    private suspend fun readOnePlusTimerIds(dbFile: File): List<Long>? = withContext(Dispatchers.IO) {
        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val hasTable = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name='timer_schedule'",
                null,
            ).use { it.moveToFirst() }
            if (!hasTable) return@withContext emptyList()
            val ids = ArrayList<Long>()
            db.rawQuery("SELECT _id FROM timer_schedule ORDER BY _id", null).use { cursor ->
                while (cursor.moveToNext()) ids += cursor.getLong(0)
            }
            ids
        } finally {
            db.close()
        }
    }

    private fun openMap(): DeviceTool = env.tool(
        name = "open_map",
        label = "打开地图",
        description = "Open a map location by coordinates and optional label, or by search query.",
        parameters = toolSchema {
            put("latitude", numberParam("Latitude, e.g. 31.2304."))
            put("longitude", numberParam("Longitude, e.g. 121.4737."))
            put("label", stringParam("Optional place label shown on map."))
            put("query", stringParam("Place name or address to search when coordinates are not given."))
        },
        capability = DeviceCapability.INTENTS,
        group = "actions",
        sensitive = true,
    ) { params ->
        val lat = params.doubleArg("latitude")
        val lng = params.doubleArg("longitude")
        val label = params.stringArg("label")?.trim().orEmpty()
        val query = params.stringArg("query")?.trim().orEmpty()
        if ((lat == null) != (lng == null)) return@tool errorResult("latitude 与 longitude 需要同时提供")
        if (lat != null && lng != null && (lat !in -90.0..90.0 || lng !in -180.0..180.0)) {
            return@tool errorResult("坐标超出范围：latitude -90~90，longitude -180~180")
        }
        val uri = when {
            lat != null && lng != null -> {
                val q = if (label.isNotEmpty()) Uri.encode("$lat,$lng($label)") else "$lat,$lng"
                Uri.parse("geo:$lat,$lng?q=$q")
            }
            query.isNotEmpty() -> Uri.parse("geo:0,0?q=${Uri.encode(query)}")
            else -> return@tool errorResult("需要提供 latitude+longitude 或 query 之一")
        }
        val error = launch(Intent(Intent.ACTION_VIEW, uri))
        if (error == null) okResult("已打开地图：${label.ifEmpty { query.ifEmpty { "$lat,$lng" } }}") else errorResult(error)
    }

    private fun postNotification(): DeviceTool = env.tool(
        name = "post_notification",
        label = "发送通知",
        description = "Post a local notification to the notification shade with a title and text.",
        parameters = toolSchema(required = listOf("title", "text")) {
            put("title", stringParam("Notification title."))
            put("text", stringParam("Notification body text."))
        },
        capability = DeviceCapability.POST_NOTIFICATION,
        group = "actions",
        grantable = true,
    ) { params ->
        val title = params.stringArg("title")?.trim().orEmpty()
        val text = params.stringArg("text")?.trim().orEmpty()
        if (title.isEmpty() || text.isEmpty()) return@tool errorResult("需要同时提供 title 和 text 参数")
        val status = env.gate.status(DeviceCapability.POST_NOTIFICATION)
        if (!status.available) return@tool errorResult(status.detail)
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
                ?: return@runCatching errorResult("通知服务不可用")
            val channelId = "vapor_agent"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(channelId, VaporAndroidText.localize("Vapor 通知"), NotificationManager.IMPORTANCE_DEFAULT)
                manager.createNotificationChannel(channel)
            }
            val iconRes = context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, channelId)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }
            val notification = builder
                .setSmallIcon(iconRes)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            manager.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), notification)
            okResult("已发送通知：「$title」")
        }.getOrElse { errorResult("发送通知失败：${it.message}") }
    }
}