// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

/**
 * 闪记 → 记忆的记忆归档标记（闪记是 memory.md 的草稿层）。
 *
 * - 记忆已经改成一份 `memory.md`（不再有逐条 id），这里只记录「哪条闪记已经存进了 memory.md」，
 *   用于闪记列表的「待整理 / 已归档」分组：已存的进「已归档」，其余是「待整理」；
 * - 存储走 SharedPreferences JSON，`schemaVersion = 2`；旧版 v1（links: flashId → memoryId 的映射，
 *   旧记忆已在升级时迁移进 memory.md）读取时一律视为已归档；
 * - [revision] 是 Compose snapshot 状态，标记变化时驱动闪记列表刷新。
 */
object FlashMemoryLinkStore {
    private const val PREFS = "vapor_flash_memory_links"
    private const val KEY = "links"
    private const val SCHEMA_VERSION = 2

    private var prefs: SharedPreferences? = null
    private var saved by mutableStateOf<Set<String>>(emptySet())

    /** 状态版本号：归档标记有变化时自增。 */
    var revision by mutableIntStateOf(0)
        private set

    fun install(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        saved = decode(p.getString(KEY, null))
    }

    /** 这条闪记是否已经存进 memory.md（已归档）。 */
    fun isSaved(context: Context, flashId: String): Boolean {
        install(context)
        return flashId in saved
    }

    /** 记下这条闪记已存进 memory.md（幂等）。 */
    fun markSaved(context: Context, flashId: String) {
        install(context)
        if (flashId in saved) return
        saved = saved + flashId
        persist()
    }

    /** 清掉全部已归档标记（记忆被清空时调用，闪记回到「待整理」）。 */
    fun clearAll(context: Context) {
        install(context)
        if (saved.isEmpty()) return
        saved = emptySet()
        persist()
    }

    private fun persist() {
        val arr = JSONObject()
        saved.forEach { flashId -> arr.put(flashId, true) }
        val root = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("saved", arr)
        prefs?.edit()?.putString(KEY, root.toString())?.apply()
        revision++
    }

    private fun decode(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return runCatching {
            val root = JSONObject(raw)
            val version = root.optInt("schemaVersion", 0)
            if (version <= 0 || version > SCHEMA_VERSION) return emptySet()
            if (version == 1) {
                // 旧版：links = { flashId: { memoryId } }；旧记忆已迁移进 memory.md，视为已归档。
                val obj = root.optJSONObject("links") ?: return emptySet()
                buildSet {
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val flashId = keys.next()
                        val memoryId = obj.optJSONObject(flashId)?.optString("memoryId").orEmpty()
                        if (flashId.isNotBlank() && memoryId.isNotBlank()) add(flashId)
                    }
                }
            } else {
                val obj = root.optJSONObject("saved") ?: return emptySet()
                buildSet {
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val flashId = keys.next()
                        if (flashId.isNotBlank() && obj.optBoolean(flashId, false)) add(flashId)
                    }
                }
            }
        }.getOrDefault(emptySet())
    }
}