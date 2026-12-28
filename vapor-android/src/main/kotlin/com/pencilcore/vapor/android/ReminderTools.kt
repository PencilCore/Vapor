// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.Manifest
import android.content.pm.PackageManager
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Vapor 自有定时提醒工具（不依赖系统时钟 App）：
 * - set：倒计时（seconds/duration）或定点时刻（at=HH:mm / yyyy-MM-dd HH:mm）；
 * - list：查看待触发提醒；
 * - cancel：按 id 取消或 all=true 全部取消。
 * 到点由 AlarmManager 发高优先级通知，点击打开 Vapor；重启后自动重新调度。
 */
internal class ReminderTools(private val env: ToolEnv) {
    private val context = env.context

    fun all(): List<DeviceTool> = listOf(reminder())

    private fun reminder(): DeviceTool = env.tool(
        name = "reminder",
        label = "定时提醒",
        description = "Set/list/cancel Vapor's own timer reminders that fire a notification even when the system clock app cannot handle timers. " +
            "action=set: use seconds (or duration like \"10m\", \"90s\", \"1h30m\", \"10:00\") for a countdown, or at=\"HH:mm\" (today, rolls to tomorrow if passed) / \"yyyy-MM-dd HH:mm\" for a clock time; optional label. " +
            "action=list: show pending reminders; action=cancel: pass id or all=true. " +
            "Reminders are owned by Vapor (do not depend on the system Clock app), fire a notification (notification permission required), support countdowns and clock times, survive restarts, and can be listed or cancelled.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("set | list | cancel: set creates a reminder, list shows pending reminders, cancel cancels one."))
            put("seconds", intParam("Countdown seconds (set), e.g. 180 for 3 minutes; use either this or duration/at."))
            put("minutes", numberParam("Countdown minutes (set, optional), e.g. 3."))
            put("duration", stringParam("Countdown duration (set, optional), e.g. \"10m\", \"90s\", \"1h30m\", \"10:00\"."))
            put("at", stringParam("Trigger time (set, optional): HH:mm (today, or tomorrow if already passed), or yyyy-MM-dd HH:mm."))
            put("label", stringParam("Reminder text (set, optional), default \"提醒\"."))
            put("id", intParam("Reminder id to cancel (cancel); ids come from list."))
            put("all", boolParam("Whether to cancel all pending reminders (cancel)."))
        },
        capability = DeviceCapability.POST_NOTIFICATION,
        group = "actions",
        exposure = ToolExposure.DIRECT,
        grantable = true,
    ) { params ->
        when (params.stringArg("action")?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
            "set" -> setReminder(params)
            "list" -> listReminders()
            "cancel" -> cancelReminder(params)
            else -> errorResult("不支持的 action：${params.stringArg("action")}（可用 set / list / cancel）")
        }
    }

    private fun setReminder(params: JsonElement): AgentToolResult<Any?> {
        val now = System.currentTimeMillis()
        val delaySeconds = DeviceLogic.parseTimerSeconds(
            duration = params.stringArg("duration"),
            minutes = params.doubleArg("minutes"),
            seconds = params.doubleArg("seconds"),
        )
        val triggerAt = when {
            delaySeconds != null -> now + delaySeconds * 1000L
            else -> ReminderLogic.parseAt(params.stringArg("at"), now)
        } ?: return errorResult(
            "缺少有效时间：请传 seconds/duration（如 180 或 \"10m\"）或 at（HH:mm / yyyy-MM-dd HH:mm）；" +
                "注意 at 必须是未来时刻，HH:mm 已过会自动顺延到明天。",
        )
        if (triggerAt <= now + 1000L) return errorResult("提醒时间太近或已过去，请至少设置 1 秒之后")
        if (triggerAt - now > ReminderLogic.MAX_DELAY_MS) return errorResult("提醒最远支持 30 天内")

        val label = params.stringArg("label")?.trim()?.take(100)?.ifEmpty { "提醒" } ?: "提醒"
        val store = ReminderStore(context)
        val id = store.nextId()
        val reminder = Reminder(
            id = id,
            label = label,
            triggerAtMs = triggerAt,
            createdAtMs = now,
            notificationId = 3000 + id,
        )
        store.add(reminder)
        val exact = ReminderScheduler.schedule(context, reminder)
        val notificationOk = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val text = buildString {
            appendLine("已创建提醒 #$id：「$label」")
            appendLine("触发时间：${ReminderLogic.formatDateTime(triggerAt)}（${ReminderLogic.formatRemaining(triggerAt, now)}后）")
            appendLine("调度方式：${if (exact) "精确闹钟（到点准时）" else "非精确闹钟（系统可能有少量漂移）"}")
            if (!notificationOk) {
                appendLine("注意：通知权限未授予，到点可能看不到通知；可在权限中心授予「发送通知」，或用 open_settings(section=notification) 打开系统通知设置。")
            }
            append("取消方式：reminder(action=\"cancel\", id=$id)，或 reminder(action=\"cancel\", all=true)。")
        }
        return okResult(text)
    }

    private fun listReminders(): AgentToolResult<Any?> {
        val reminders = ReminderStore(context).all()
        if (reminders.isEmpty()) return okResult("当前没有待触发的提醒。")
        val now = System.currentTimeMillis()
        return okResult(buildString {
            appendLine("共 ${reminders.size} 条待触发提醒：")
            reminders.forEach { r ->
                appendLine(
                    "#${r.id}「${r.label}」→ ${ReminderLogic.formatDateTime(r.triggerAtMs)}" +
                        "（${ReminderLogic.formatRemaining(r.triggerAtMs, now)}后）",
                )
            }
            append("取消：reminder(action=\"cancel\", id=<编号>) 或 all=true。")
        })
    }

    private fun cancelReminder(params: JsonElement): AgentToolResult<Any?> {
        val store = ReminderStore(context)
        if (params.boolArg("all") == true) {
            val removed = store.clear()
            removed.forEach { ReminderScheduler.cancel(context, it.id, it.label) }
            return okResult(
                if (removed.isEmpty()) "当前没有待触发的提醒" else "已取消全部 ${removed.size} 条提醒",
            )
        }
        val id = params.intArg("id") ?: return errorResult("cancel 需要 id（来自 list）或 all=true")
        val removed = store.remove(id)
            ?: return errorResult("没有找到编号 #$id 的待触发提醒（可先 reminder(action=\"list\") 查看）")
        ReminderScheduler.cancel(context, id, removed.label)
        return okResult("已取消提醒 #$id「${removed.label}」")
    }
}
