// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class Reminder(
    val id: Int,
    val label: String,
    val triggerAtMs: Long,
    val createdAtMs: Long,
    val notificationId: Int,
)

/**
 * 待触发提醒的轻量持久化（SharedPreferences + JSON）。用 org.json 手工读写，
 * 该模块未启用 kotlinx.serialization 编译器插件，不依赖 @Serializable。
 */
internal class ReminderStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun all(): List<Reminder> = runCatching {
        val raw = prefs.getString(KEY_REMINDERS, null) ?: return emptyList()
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            Reminder(
                id = o.optInt("id"),
                label = o.optString("label"),
                triggerAtMs = o.optLong("triggerAtMs"),
                createdAtMs = o.optLong("createdAtMs"),
                notificationId = o.optInt("notificationId"),
            )
        }
    }.getOrDefault(emptyList()).sortedBy { it.triggerAtMs }

    fun add(reminder: Reminder) {
        val list = all().filterNot { it.id == reminder.id } + reminder
        save(list)
    }

    fun remove(id: Int): Reminder? {
        val list = all()
        val removed = list.firstOrNull { it.id == id }
        if (removed != null) save(list.filterNot { it.id == id })
        return removed
    }

    fun clear(): List<Reminder> {
        val old = all()
        save(emptyList())
        return old
    }

    fun nextId(): Int = (all().maxOfOrNull { it.id } ?: 0) + 1

    private fun save(list: List<Reminder>) {
        val array = JSONArray()
        list.forEach { r ->
            array.put(JSONObject().apply {
                put("id", r.id)
                put("label", r.label)
                put("triggerAtMs", r.triggerAtMs)
                put("createdAtMs", r.createdAtMs)
                put("notificationId", r.notificationId)
            })
        }
        prefs.edit().putString(KEY_REMINDERS, array.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "vapor_reminders"
        private const val KEY_REMINDERS = "reminders_json"
    }
}