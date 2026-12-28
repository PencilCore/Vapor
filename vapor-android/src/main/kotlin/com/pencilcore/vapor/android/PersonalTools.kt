// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.app.AlarmManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.location.Geocoder
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
import android.provider.MediaStore
import android.provider.Telephony
import android.telephony.SmsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 个人数据类工具（13 个）：定位、日历、联系人、通知（读/清/回复）、通话记录、相册、短信、日历写入、联系人写入、发短信、闹钟列表。全部敏感、需运行时/特殊权限。 */
internal class PersonalTools(private val env: ToolEnv) {
    private val context = env.context
    private val gate = env.gate

    fun all(): List<DeviceTool> = listOf(
        getLocation(),
        listCalendarEvents(),
        searchContacts(),
        listNotifications(),
        dismissNotifications(),
        notifyReply(),
        listCallLogs(),
        listPhotos(),
        listSms(),
        calendarWrite(),
        contactsWrite(),
        smsSend(),
        alarmList(),
    )

    private fun timeText(millis: Long): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))

    private fun <T> Cursor.mapUpTo(limit: Int, transform: (Cursor) -> T?): List<T> {
        val out = ArrayList<T>()
        use { cursor ->
            while (cursor.moveToNext() && out.size < limit) {
                transform(cursor)?.let { out += it }
            }
        }
        return out
    }

    private fun getLocation(): DeviceTool = env.tool(
        name = "get_location",
        label = "当前位置",
        description = "Get the device's last known location (latitude, longitude, accuracy, address if available). Requires location permission.",
        parameters = toolSchema(),
        capability = DeviceCapability.LOCATION,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { _ ->
        val status = gate.status(DeviceCapability.LOCATION)
        if (!status.available) return@tool errorResult(status.detail)
        withContext(Dispatchers.IO) {
            runCatching {
                val manager = context.getSystemService(LocationManager::class.java)
                    ?: return@runCatching errorResult("定位服务不可用")
                val providers = listOf(
                    LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER,
                )
                val best = providers.mapNotNull { provider ->
                    runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
                }.maxByOrNull { it.time }
                if (best == null) {
                    return@runCatching errorResult("没有可用的最近定位记录：请确认已开启定位（GPS/网络定位）并稍后重试")
                }
                val address = runCatching {
                    @Suppress("DEPRECATION")
                    Geocoder(context, Locale.getDefault()).getFromLocation(best.latitude, best.longitude, 1)
                        ?.firstOrNull()
                        ?.getAddressLine(0)
                }.getOrNull()
                val ageMinutes = ((System.currentTimeMillis() - best.time) / 60_000).coerceAtLeast(0)
                okResult(
                    buildString {
                        appendLine("纬度：${"%.6f".format(Locale.ROOT, best.latitude)}")
                        appendLine("经度：${"%.6f".format(Locale.ROOT, best.longitude)}")
                        appendLine("精度：约 ${"%.0f".format(Locale.ROOT, best.accuracy)} 米")
                        appendLine("来源：${best.provider}，定位时间：${timeText(best.time)}（约 $ageMinutes 分钟前）")
                        append("地址：${address ?: "无法解析（可能无网络或没有地址数据）"}")
                    },
                )
            }.getOrElse { errorResult("获取定位失败：${it.message ?: "权限不足"}") }
        }
    }

    private fun listCalendarEvents(): DeviceTool = env.tool(
        name = "list_calendar_events",
        label = "日历事件",
        description = "List calendar events in the next N days (default 7) with title, start/end time and location. Requires calendar permission.",
        parameters = toolSchema {
            put("days", intParam("How many days ahead to look, default 7, max 90."))
            put("limit", intParam("Max events to return, default 20, max 50."))
        },
        capability = DeviceCapability.CALENDAR,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.CALENDAR)
        if (!status.available) return@tool errorResult(status.detail)
        val days = (params.intArg("days") ?: 7).coerceIn(1, 90)
        val limit = (params.intArg("limit") ?: 20).coerceIn(1, 50)
        withContext(Dispatchers.IO) {
            runCatching {
                val now = System.currentTimeMillis()
                val end = now + days * 86_400_000L
                val uri = CalendarContract.Events.CONTENT_URI
                val projection = arrayOf(
                    CalendarContract.Events.TITLE,
                    CalendarContract.Events.DTSTART,
                    CalendarContract.Events.DTEND,
                    CalendarContract.Events.EVENT_LOCATION,
                    CalendarContract.Events.ALL_DAY,
                )
                val selection = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
                val cursor = context.contentResolver.query(
                    uri, projection, selection, arrayOf(now.toString(), end.toString()),
                    "${CalendarContract.Events.DTSTART} ASC",
                ) ?: return@runCatching errorResult("无法读取日历数据库")
                val events = cursor.mapUpTo(limit) { c ->
                    val title = c.getString(0) ?: "（无标题）"
                    val start = c.getLong(1)
                    val finish = if (c.isNull(2)) 0L else c.getLong(2)
                    val location = c.getString(3).orEmpty()
                    val allDay = c.getInt(4) == 1
                    buildString {
                        append("- $title | ${timeText(start)}")
                        if (finish > 0) append(" ~ ${timeText(finish)}")
                        if (allDay) append("（全天）")
                        if (location.isNotEmpty()) append(" @ $location")
                    }
                }
                if (events.isEmpty()) {
                    okResult("未来 $days 天内没有日历事件")
                } else {
                    okResult("未来 $days 天共有 ${events.size} 个日历事件：\n${events.joinToString("\n")}")
                }
            }.getOrElse { errorResult("读取日历失败：${it.message ?: "缺少日历权限"}") }
        }
    }

    private fun searchContacts(): DeviceTool = env.tool(
        name = "search_contacts",
        label = "搜索联系人",
        description = "Search contacts by name or phone number; returns display name and phone numbers. Requires contacts permission.",
        parameters = toolSchema {
            put("query", stringParam("Name or phone number keyword; empty lists recent/first contacts."))
            put("limit", intParam("Max contacts to return, default 10, max 30."))
        },
        capability = DeviceCapability.CONTACTS,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.CONTACTS)
        if (!status.available) return@tool errorResult(status.detail)
        val query = params.stringArg("query")?.trim().orEmpty()
        val limit = (params.intArg("limit") ?: 10).coerceIn(1, 30)
        withContext(Dispatchers.IO) {
            runCatching {
                val uri: Uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                )
                val selection = if (query.isEmpty()) null else
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
                val args = if (query.isEmpty()) null else arrayOf("%$query%", "%$query%")
                val cursor = context.contentResolver.query(
                    uri, projection, selection, args,
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC",
                ) ?: return@runCatching errorResult("无法读取联系人数据库")
                val rows = cursor.mapUpTo(limit) { c ->
                    val name = c.getString(0) ?: "（无姓名）"
                    val number = c.getString(1).orEmpty()
                    val typeLabel = ContactsContract.CommonDataKinds.Phone.getTypeLabel(context.resources, c.getInt(2), null).toString()
                    "- $name | $number（$typeLabel）"
                }
                if (rows.isEmpty()) {
                    okResult(if (query.isEmpty()) "通讯录为空" else "没有找到匹配「$query」的联系人")
                } else {
                    okResult("找到 ${rows.size} 条联系人记录：\n${rows.joinToString("\n")}")
                }
            }.getOrElse { errorResult("搜索联系人失败：${it.message ?: "缺少通讯录权限"}") }
        }
    }

    private fun listNotifications(): DeviceTool = env.tool(
        name = "list_notifications",
        label = "读取通知",
        description = "List notifications currently in the notification shade (app, title, text, time). Requires notification listener access.",
        parameters = toolSchema(),
        capability = DeviceCapability.NOTIFICATIONS,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { _ ->
        if (!VaporNotificationListenerService.isEnabled(context)) {
            return@tool errorResult("通知读取未开启：请到权限中心点「通知使用权」前往系统设置开启 Vapor 通知读取")
        }
        val list = withContext(Dispatchers.IO) { VaporNotificationListenerService.currentNotifications() }
        when {
            list == null -> errorResult("通知监听服务已开启但尚未连接，请尝试关闭再重新开启一次通知使用权")
            list.isEmpty() -> okResult("当前通知栏没有通知")
            else -> okResult(
                buildString {
                    appendLine("当前通知栏共 ${list.size} 条通知：")
                    list.forEach { item ->
                        appendLine("- [${item.appLabel}] ${item.title.ifEmpty { "（无标题）" }}：${DeviceLogic.truncate(item.text, 200)}（${timeText(item.time)}）")
                    }
                }.trimEnd(),
            )
        }
    }

    private fun listCallLogs(): DeviceTool = env.tool(
        name = "list_call_logs",
        label = "通话记录",
        description = "List recent call log entries (number, name, incoming/outgoing/missed, time, duration). Requires call log permission.",
        parameters = toolSchema {
            put("limit", intParam("Max entries to return, default 20, max 50."))
        },
        capability = DeviceCapability.CALL_LOG,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.CALL_LOG)
        if (!status.available) return@tool errorResult(status.detail)
        val limit = (params.intArg("limit") ?: 20).coerceIn(1, 50)
        withContext(Dispatchers.IO) {
            runCatching {
                val projection = arrayOf(
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE,
                    CallLog.Calls.DURATION,
                )
                val cursor = context.contentResolver.query(
                    CallLog.Calls.CONTENT_URI, projection, null, null,
                    "${CallLog.Calls.DATE} DESC",
                ) ?: return@runCatching errorResult("无法读取通话记录数据库")
                val rows = cursor.mapUpTo(limit) { c ->
                    val number = c.getString(0) ?: "未知号码"
                    val name = c.getString(1)
                    val type = when (c.getInt(2)) {
                        CallLog.Calls.INCOMING_TYPE -> "来电"
                        CallLog.Calls.OUTGOING_TYPE -> "去电"
                        CallLog.Calls.MISSED_TYPE -> "未接"
                        CallLog.Calls.REJECTED_TYPE -> "拒接"
                        CallLog.Calls.BLOCKED_TYPE -> "拦截"
                        else -> "其他"
                    }
                    val duration = c.getLong(4)
                    val who = if (name.isNullOrBlank()) number else "$name（$number）"
                    "- $who | $type | ${timeText(c.getLong(3))} | 时长 ${DeviceLogic.formatDuration(duration)}"
                }
                if (rows.isEmpty()) okResult("没有通话记录") else okResult("最近 ${rows.size} 条通话记录：\n${rows.joinToString("\n")}")
            }.getOrElse { errorResult("读取通话记录失败：${it.message ?: "缺少通话记录权限"}") }
        }
    }

    private fun listPhotos(): DeviceTool = env.tool(
        name = "list_photos",
        label = "相册列表",
        description = "List recent photos from the media library with file name, captured time, size and content URI. Requires photo/media permission.",
        parameters = toolSchema {
            put("limit", intParam("Max photos to return, default 20, max 50."))
        },
        capability = DeviceCapability.MEDIA_LIBRARY,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.MEDIA_LIBRARY)
        if (!status.available) return@tool errorResult(status.detail)
        val limit = (params.intArg("limit") ?: 20).coerceIn(1, 50)
        withContext(Dispatchers.IO) {
            runCatching {
                val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val projection = arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.DATE_TAKEN,
                    MediaStore.Images.Media.SIZE,
                )
                val cursor = context.contentResolver.query(
                    uri, projection, null, null,
                    "${MediaStore.Images.Media.DATE_ADDED} DESC",
                ) ?: return@runCatching errorResult("无法读取媒体库")
                val rows = cursor.mapUpTo(limit) { c ->
                    val id = c.getLong(0)
                    val name = c.getString(1) ?: "未命名图片"
                    val taken = c.getLong(2).takeIf { it > 0 } ?: 0L
                    val size = c.getLong(3)
                    val contentUri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                    buildString {
                        append("- $name")
                        if (taken > 0) append(" | ${timeText(taken)}")
                        if (size > 0) append(" | ${DeviceLogic.formatBytes(size)}")
                        append(" | $contentUri")
                    }
                }
                if (rows.isEmpty()) okResult("相册中没有图片") else okResult("最近 ${rows.size} 张图片：\n${rows.joinToString("\n")}")
            }.getOrElse { errorResult("读取相册失败：${it.message ?: "缺少媒体权限"}") }
        }
    }

    private fun listSms(): DeviceTool = env.tool(
        name = "list_sms",
        label = "读取短信",
        description = "List recent SMS messages (sender/address, body preview, time, read state). Requires SMS permission.",
        parameters = toolSchema {
            put("limit", intParam("Max messages to return, default 10, max 30."))
            put("address", stringParam("Optional filter by sender phone number."))
        },
        capability = DeviceCapability.SMS,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.SMS)
        if (!status.available) return@tool errorResult(status.detail)
        val limit = (params.intArg("limit") ?: 10).coerceIn(1, 30)
        val address = params.stringArg("address")?.trim().orEmpty()
        withContext(Dispatchers.IO) {
            runCatching {
                val uri = Telephony.Sms.CONTENT_URI
                val projection = arrayOf(
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.TYPE,
                )
                val selection = if (address.isEmpty()) null else "${Telephony.Sms.ADDRESS} = ?"
                val args = if (address.isEmpty()) null else arrayOf(address)
                val cursor = context.contentResolver.query(uri, projection, selection, args, "${Telephony.Sms.DATE} DESC")
                    ?: return@runCatching errorResult("无法读取短信数据库")
                val rows = cursor.mapUpTo(limit) { c ->
                    val sender = c.getString(0) ?: "未知号码"
                    val body = DeviceLogic.truncate(c.getString(1).orEmpty().replace("\n", " "), 200)
                    val type = when (c.getInt(3)) {
                        Telephony.Sms.MESSAGE_TYPE_INBOX -> "收"
                        Telephony.Sms.MESSAGE_TYPE_SENT -> "发"
                        Telephony.Sms.MESSAGE_TYPE_DRAFT -> "草稿"
                        else -> "其他"
                    }
                    "- [$type] $sender（${timeText(c.getLong(2))}）：$body"
                }
                if (rows.isEmpty()) {
                    okResult(if (address.isEmpty()) "没有短信" else "没有来自 $address 的短信")
                } else {
                    okResult("最近 ${rows.size} 条短信：\n${rows.joinToString("\n")}")
                }
            }.getOrElse { errorResult("读取短信失败：${it.message ?: "缺少短信权限"}") }
        }
    }

    // ---------- 清除通知（按应用 / 关键词 / 全部） ----------

    private fun dismissNotifications(): DeviceTool = env.tool(
        name = "dismiss_notifications",
        label = "清除通知",
        description = "Dismiss notifications in the shade: by app (app name/package), by keyword in title/text (contains), or all=true to clear everything clearable. " +
            "At least one of app / contains / all is required (empty call is rejected). Ongoing/foreground notifications are skipped and reported. " +
            "Requires notification listener access.",
        parameters = toolSchema {
            put("app", stringParam("Optional app name or package to clear, e.g. com.example.chat"))
            put("contains", stringParam("Optional keyword matched against notification title or text"))
            put("all", boolParam("true = clear all clearable notifications (ignores app/contains). Default false."))
        },
        capability = DeviceCapability.NOTIFICATIONS,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        if (!VaporNotificationListenerService.isEnabled(context)) {
            return@tool errorResult("通知读取未开启：请到权限中心点「通知使用权」前往系统设置开启 Vapor 通知读取（也可用无障碍组合：global_action(notifications) → 读屏 → click_text(\"清除\")）")
        }
        val app = params.stringArg("app")
        val contains = params.stringArg("contains")
        val all = params.boolArg("all") == true
        val list = VaporNotificationListenerService.currentNotifications()
            ?: return@tool errorResult("通知监听服务已开启但尚未连接，请尝试关闭再重新开启一次通知使用权")
        when (val plan = DeviceLogic.planDismiss(list, app, contains, all)) {
            is DeviceLogic.DismissPlan.Invalid -> return@tool errorResult(plan.message)
            is DeviceLogic.DismissPlan.Ready -> {
                if (plan.targets.isEmpty()) {
                    val ongoingNote = if (plan.skippedOngoing.isNotEmpty()) "；其中 ${plan.skippedOngoing.size} 条是常驻通知（不可清除）" else ""
                    return@tool okResult("没有符合条件的可清除通知（当前通知栏共 ${list.size} 条，符合条件 0 条可清$ongoingNote）")
                }
                val keys = plan.targets.map { it.key }.filter { it.isNotBlank() }
                if (keys.isEmpty()) return@tool errorResult("这些通知缺少系统 key，无法按条清除")
                VaporNotificationListenerService.dismiss(keys)
                    ?: return@tool errorResult("通知监听服务已断开，请重新开关一次通知使用权")
                kotlinx.coroutines.delay(300)
                val remainingKeys = VaporNotificationListenerService.currentNotifications()?.map { it.key }?.toSet().orEmpty()
                val cleared = plan.targets.filter { it.key !in remainingKeys }
                val stuck = plan.targets.filter { it.key in remainingKeys }
                val byApp = cleared.groupingBy { it.appLabel }.eachCount()
                val text = buildString {
                    appendLine("已清除 ${cleared.size} 条通知（共匹配 ${plan.targets.size} 条）")
                    if (byApp.isNotEmpty()) appendLine("按应用：" + byApp.entries.joinToString("、") { "${it.key} ${it.value} 条" })
                    if (plan.skippedOngoing.isNotEmpty()) appendLine("跳过 ${plan.skippedOngoing.size} 条常驻通知（前台服务类，系统不允许清除）：" + plan.skippedOngoing.joinToString("、") { "[${it.appLabel}] ${it.title.ifEmpty { "（无标题）" }}" })
                    if (stuck.isNotEmpty()) append("仍有 ${stuck.size} 条未能清除（可能被应用重新发出或被系统保护）：" + stuck.joinToString("、") { "[${it.appLabel}] ${it.title.ifEmpty { "（无标题）" }}" })
                }.trimEnd()
                if (cleared.isEmpty()) errorResult(text) else okResult(text)
            }
        }
    }

    // ---------- 通过通知直接回复（RemoteInput） ----------

    private fun notifyReply(): DeviceTool = env.tool(
        name = "notify_reply",
        label = "通知快捷回复",
        description = "Reply directly to a notification that supports quick reply (RemoteInput), e.g. a chat/SMS message notification. " +
            "Provide the app name and the reply text. Requires notification listener access.",
        parameters = toolSchema(required = listOf("app", "text")) {
            put("app", stringParam("App name or package the notification is from, e.g. com.example.chat"))
            put("text", stringParam("Reply text to send"))
        },
        capability = DeviceCapability.NOTIFICATIONS,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        if (!VaporNotificationListenerService.isEnabled(context)) {
            return@tool errorResult("通知读取未开启：请到权限中心点「通知使用权」前往系统设置开启 Vapor 通知读取")
        }
        val app = params.stringArg("app")?.trim().orEmpty()
        val text = params.stringArg("text")?.trim().orEmpty()
        if (app.isEmpty()) return@tool errorResult("缺少 app 参数（通知来自哪个应用）")
        if (text.isEmpty()) return@tool errorResult("缺少 text 参数（要回复的内容）")
        val result = VaporNotificationListenerService.reply(app, text)
            ?: return@tool errorResult("通知监听服务已开启但尚未连接，请尝试重新开关一次通知使用权")
        if (result.startsWith("已通过")) okResult(result) else errorResult(result)
    }

    // ---------- 时间解析（日历/提醒共用） ----------

    private fun parseTimeMillis(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { return if (it > 0) it else null }
        val patterns = listOf("yyyy-MM-dd HH:mm", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd HH:mm:ss", "yyyy/MM/dd HH:mm", "MM-dd HH:mm")
        for (p in patterns) {
            runCatching {
                val sdf = SimpleDateFormat(p, Locale.getDefault()).apply {
                    isLenient = false
                    timeZone = TimeZone.getDefault()
                }
                val date = sdf.parse(text) ?: return@runCatching null
                if (p == "MM-dd HH:mm") {
                    val cal = Calendar.getInstance().apply {
                        time = date
                        set(Calendar.YEAR, Calendar.getInstance().get(Calendar.YEAR))
                    }
                    cal.timeInMillis
                } else {
                    date.time
                }
            }.getOrNull()?.let { return it }
        }
        return null
    }

    // ---------- 日历写入（新建 / 修改 / 删除） ----------

    private fun calendarWrite(): DeviceTool = env.tool(
        name = "calendar_write",
        label = "写日历",
        description = "Create, update or delete a calendar event. Times accept epoch millis or 'yyyy-MM-dd HH:mm' (local time zone). " +
            "For create: title + begin required (end defaults to begin + 1h, optional location/description/calendar_id). " +
            "For update: id + any fields to change. For delete: id. Requires WRITE_CALENDAR permission.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("create | update | delete"))
            put("id", stringParam("Event _ID (required for update / delete; returned by list_calendar_events or create)"))
            put("title", stringParam("Event title"))
            put("begin", stringParam("Start time: epoch millis or 'yyyy-MM-dd HH:mm'"))
            put("end", stringParam("End time: epoch millis or 'yyyy-MM-dd HH:mm' (default begin + 1 hour)"))
            put("location", stringParam("Optional location"))
            put("description", stringParam("Optional description"))
            put("calendar_id", stringParam("Optional local calendar _ID; default uses the primary visible calendar"))
        },
        capability = DeviceCapability.CALENDAR_WRITE,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.CALENDAR_WRITE)
        if (!status.available) return@tool errorResult(status.detail)
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        val resolver = context.contentResolver
        withContext(Dispatchers.IO) {
            runCatching {
                when (action) {
                    "create", "add" -> {
                        val title = params.stringArg("title")?.trim().orEmpty()
                        if (title.isEmpty()) return@runCatching errorResult("缺少 title 参数")
                        val begin = parseTimeMillis(params.stringArg("begin"))
                            ?: return@runCatching errorResult("begin 时间无法解析：请传 epoch 毫秒或 'yyyy-MM-dd HH:mm'")
                        val endRaw = params.stringArg("end")?.trim().orEmpty()
                        val end = if (endRaw.isEmpty()) begin + 3_600_000L else parseTimeMillis(endRaw)
                            ?: return@runCatching errorResult("end 时间无法解析：请传 epoch 毫秒或 'yyyy-MM-dd HH:mm'")
                        if (end <= begin) return@runCatching errorResult("end 必须晚于 begin")
                        val calendarId = params.stringArg("calendar_id")?.trim()?.toLongOrNull() ?: queryDefaultCalendarId(resolver)
                            ?: return@runCatching errorResult("没有找到可写的本地日历（请先在系统日历里添加一个账户/本地日历）")
                        val values = ContentValues().apply {
                            put(CalendarContract.Events.CALENDAR_ID, calendarId)
                            put(CalendarContract.Events.TITLE, title)
                            put(CalendarContract.Events.DTSTART, begin)
                            put(CalendarContract.Events.DTEND, end)
                            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                            params.stringArg("location")?.trim()?.takeIf { it.isNotEmpty() }?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
                            params.stringArg("description")?.trim()?.takeIf { it.isNotEmpty() }?.let { put(CalendarContract.Events.DESCRIPTION, it) }
                        }
                        val uri = resolver.insert(CalendarContract.Events.CONTENT_URI, values)
                            ?: return@runCatching errorResult("写入日历失败：系统未返回新事件")
                        val id = uri.lastPathSegment.orEmpty()
                        okResult("已创建日程「$title」（id=$id，${timeText(begin)} ~ ${timeText(end)}${params.stringArg("location")?.takeIf { it.isNotBlank() }?.let { "，地点：$it" } ?: ""}）")
                    }
                    "update", "edit" -> {
                        val id = params.stringArg("id")?.trim()?.toLongOrNull()
                            ?: return@runCatching errorResult("update 需要数字 id 参数")
                        val values = ContentValues()
                        params.stringArg("title")?.trim()?.takeIf { it.isNotEmpty() }?.let { values.put(CalendarContract.Events.TITLE, it) }
                        params.stringArg("begin")?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                            val begin = parseTimeMillis(raw) ?: return@runCatching errorResult("begin 时间无法解析")
                            values.put(CalendarContract.Events.DTSTART, begin)
                        }
                        params.stringArg("end")?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                            val end = parseTimeMillis(raw) ?: return@runCatching errorResult("end 时间无法解析")
                            values.put(CalendarContract.Events.DTEND, end)
                        }
                        params.stringArg("location")?.let { values.put(CalendarContract.Events.EVENT_LOCATION, it.trim()) }
                        params.stringArg("description")?.let { values.put(CalendarContract.Events.DESCRIPTION, it.trim()) }
                        if (values.size() == 0) return@runCatching errorResult("没有要修改的字段（title/begin/end/location/description 至少给一个）")
                        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
                        val rows = resolver.update(uri, values, null, null)
                        if (rows > 0) okResult("已更新日程 id=$id（$rows 行）") else errorResult("未找到日程 id=$id，或没有修改权限")
                    }
                    "delete", "remove" -> {
                        val id = params.stringArg("id")?.trim()?.toLongOrNull()
                            ?: return@runCatching errorResult("delete 需要数字 id 参数")
                        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
                        val rows = resolver.delete(uri, null, null)
                        if (rows > 0) okResult("已删除日程 id=$id") else errorResult("未找到日程 id=$id（可能已删除）")
                    }
                    else -> errorResult("不支持的 action：$action（可用 create / update / delete）")
                }
            }.getOrElse { errorResult("写日历失败：${it.message ?: "缺少日历写入权限"}") }
        }
    }

    private fun queryDefaultCalendarId(resolver: android.content.ContentResolver): Long? = runCatching {
        val projection = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY, CalendarContract.Calendars.VISIBLE)
        resolver.query(CalendarContract.Calendars.CONTENT_URI, projection, "${CalendarContract.Calendars.VISIBLE} = 1", null, "${CalendarContract.Calendars.IS_PRIMARY} DESC")
            ?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else null
            }
    }.getOrNull()

    // ---------- 联系人写入 ----------

    private fun contactsWrite(): DeviceTool = env.tool(
        name = "contacts_write",
        label = "写联系人",
        description = "Create or delete a contact. action=create requires name (optional phone, email); action=delete requires id (raw contact id). Requires WRITE_CONTACTS.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("create | delete"))
            put("name", stringParam("Contact display name (create)"))
            put("phone", stringParam("Optional phone number (create)"))
            put("email", stringParam("Optional email address (create)"))
            put("id", stringParam("Raw contact _ID (delete)"))
        },
        capability = DeviceCapability.CONTACTS_WRITE,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.CONTACTS_WRITE)
        if (!status.available) return@tool errorResult(status.detail)
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        val resolver = context.contentResolver
        withContext(Dispatchers.IO) {
            runCatching {
                when (action) {
                    "create", "add" -> {
                        val name = params.stringArg("name")?.trim().orEmpty()
                        if (name.isEmpty()) return@runCatching errorResult("缺少 name 参数（联系人姓名）")
                        val phone = params.stringArg("phone")?.trim().orEmpty()
                        val email = params.stringArg("email")?.trim().orEmpty()
                        val rawUri = resolver.insert(
                            ContactsContract.RawContacts.CONTENT_URI,
                            ContentValues().apply {
                                put(ContactsContract.RawContacts.ACCOUNT_TYPE, null as String?)
                                put(ContactsContract.RawContacts.ACCOUNT_NAME, null as String?)
                            },
                        ) ?: return@runCatching errorResult("新建联系人失败：系统未返回 raw contact")
                        val rawId = rawUri.lastPathSegment?.toLongOrNull()
                            ?: return@runCatching errorResult("新建联系人失败：无法解析 raw contact id")
                        val nameValues = ContentValues().apply {
                            put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                            put(ContactsContract.Data.MIMETYPE, CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                            put(CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                        }
                        resolver.insert(ContactsContract.Data.CONTENT_URI, nameValues)
                        if (phone.isNotEmpty()) {
                            resolver.insert(
                                ContactsContract.Data.CONTENT_URI,
                                ContentValues().apply {
                                    put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                                    put(ContactsContract.Data.MIMETYPE, CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                                    put(CommonDataKinds.Phone.NUMBER, phone)
                                    put(CommonDataKinds.Phone.TYPE, CommonDataKinds.Phone.TYPE_MOBILE)
                                },
                            )
                        }
                        if (email.isNotEmpty()) {
                            resolver.insert(
                                ContactsContract.Data.CONTENT_URI,
                                ContentValues().apply {
                                    put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                                    put(ContactsContract.Data.MIMETYPE, CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                                    put(CommonDataKinds.Email.ADDRESS, email)
                                    put(CommonDataKinds.Email.TYPE, CommonDataKinds.Email.TYPE_HOME)
                                },
                            )
                        }
                        okResult("已新建联系人「$name」（id=$rawId${if (phone.isNotEmpty()) "，电话 $phone" else ""}${if (email.isNotEmpty()) "，邮箱 $email" else ""}）")
                    }
                    "delete", "remove" -> {
                        val id = params.stringArg("id")?.trim()?.toLongOrNull()
                            ?: return@runCatching errorResult("delete 需要数字 id 参数（raw contact id）")
                        val rows = resolver.delete(ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, id), null, null)
                        if (rows > 0) okResult("已删除联系人记录 id=$id") else errorResult("未找到联系人记录 id=$id")
                    }
                    else -> errorResult("不支持的 action：$action（可用 create / delete）")
                }
            }.getOrElse { errorResult("写联系人失败：${it.message ?: "缺少通讯录写入权限"}") }
        }
    }

    // ---------- 直接发送短信 ----------

    private fun smsSend(): DeviceTool = env.tool(
        name = "sms_send",
        label = "发送短信",
        description = "Send an SMS directly via SmsManager (does not open the SMS app). Requires SEND_SMS permission.",
        parameters = toolSchema(required = listOf("number", "body")) {
            put("number", stringParam("Recipient phone number"))
            put("body", stringParam("SMS text"))
        },
        capability = DeviceCapability.SMS_SEND,
        group = "personal",
        sensitive = true,
        grantable = true,
    ) { params ->
        val status = gate.status(DeviceCapability.SMS_SEND)
        if (!status.available) return@tool errorResult(status.detail)
        val number = params.stringArg("number")?.trim().orEmpty()
        val body = params.stringArg("body")?.trim().orEmpty()
        if (number.isEmpty()) return@tool errorResult("缺少 number 参数（收件人号码）")
        if (body.isEmpty()) return@tool errorResult("缺少 body 参数（短信内容）")
        val outcome = runCatching {
            val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            } ?: return@runCatching "SmsManager 不可用（设备可能不支持短信）"
            val parts = sms.divideMessage(body)
            if (parts.size <= 1) {
                sms.sendTextMessage(number, null, body, null, null)
            } else {
                sms.sendMultipartTextMessage(number, null, parts, null, null)
            }
            "已发送短信给 $number（${parts.size} 条分片）：$body"
        }
        outcome.fold(
            onSuccess = { okResult(it) },
            onFailure = { errorResult("发送短信失败：${it.message ?: "缺少发送短信权限或设备无短信能力"}") },
        )
    }

    // ---------- 闹钟 / 提醒列表 ----------

    private fun alarmList(): DeviceTool = env.tool(
        name = "alarm_list",
        label = "闹钟与提醒",
        description = "List the system's next alarm (AlarmManager.getNextAlarmClock) and all pending Vapor reminders. " +
            "System alarm apps do not expose a public API to list all alarms, so only the next alarm is shown.",
        parameters = toolSchema(),
        capability = DeviceCapability.INTENTS,
        group = "personal",
        sensitive = false,
    ) { _ ->
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val next = runCatching { am?.nextAlarmClock }.getOrNull()
        val reminders = ReminderStore(context).all()
        val formatter = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        okResult(
            buildString {
                appendLine("系统下一个闹钟：" + (next?.let { "今天/最近 ${formatter.format(Date(it.triggerTime))}" } ?: "未设置（或系统不支持读取）"))
                appendLine("Vapor 提醒（${reminders.size} 条）：")
                if (reminders.isEmpty()) {
                    append("  无")
                } else {
                    reminders.sortedBy { it.triggerAtMs }.forEach { r ->
                        appendLine("  - #${r.id} ${formatter.format(Date(r.triggerAtMs))} ${r.label.ifBlank { "（无标签）" }}")
                    }
                }
                append("\n注：系统闹钟 App 没有公开的「列出全部/取消已有闹钟」接口；要取消或查看全部，可用 open_app 打开时钟应用或告诉我用虚拟屏/无障碍去操作。")
            },
        )
    }
}