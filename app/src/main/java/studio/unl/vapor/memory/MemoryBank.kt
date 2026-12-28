// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pencilcore.vapor.data.FlashRecord
import com.pencilcore.vapor.data.VaporDatabase
import com.pencilcore.vapor.data.VaporStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Vapor 的记忆：**一份用户可见、可编辑的 Markdown 文件 `memory.md`**（存在 `files/memories/memory.md`，随备份一起走）。
 *
 * - 每次对话把整份 memory.md 原样拼进本轮临时附注（[promptBlock] → [MemoryDoc.assemble]），不按关键词召回、不分画像 / 笔记；
 * - 模型用 `memory_read` / `memory_write` 读写它，用户在「库 → 记忆」里直接查看 / 编辑；
 * - 总开关 [studio.unl.vapor.SettingsStore.memory] 的 `enabled` 关闭后，不拼进对话、不下发记忆工具，memory.md 本身保留；
 * - 首次升级（文件还不存在）时，把旧版 Room `memory` 表里的条目与手写常驻指令一次性拼装成 memory.md（[MemoryDoc.migrate]），
 *   旧表不再写入也不再读取（数据保留在原地）。
 *
 * 供界面读取的是 Compose snapshot state（[content] / [statusTick]），后台写入统一切回主线程。
 */
object MemoryBank {
    private const val TAG = "VaporMemory"
    private const val LEGACY_PREFS = "vapor_settings"
    private const val LEGACY_SETTINGS_KEY = "settings_json"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var app: Application

    /** 是否已安装（Application.onCreate 里调用 install）。 */
    var installed by mutableStateOf(false)
        private set

    /** 当前 memory.md 全文（Compose 状态）。 */
    var content by mutableStateOf("")
        private set

    /** 状态版本号：memory.md 有变化时自增，驱动界面刷新。 */
    var statusTick by mutableIntStateOf(0)
        private set

    /** 由 Application.onCreate 调用一次：绑定存储并加载（或迁移出）memory.md。 */
    fun install(application: Application) {
        if (installed) return
        app = application
        installed = true
        scope.launch {
            runCatching { loadOrMigrate() }.onFailure { Log.w(TAG, "load memory.md failed", it) }
        }
    }

    private val file: File
        get() = File(app.filesDir, "memories/$FILE_NAME")

    private suspend fun loadOrMigrate() {
        val target = file
        if (target.exists()) {
            val text = runCatching { target.readText() }.getOrDefault(MemoryDoc.DEFAULT_TEMPLATE)
            publish(MemoryDoc.normalize(text))
            return
        }
        // 首次升级：旧「记忆库」条目 + 手写常驻指令 → 一份 memory.md（只做一次，之后以文件为准）。
        val migrated = runCatching {
            val legacy = VaporStore(VaporDatabase.create(app).dao()).loadMemories()
                .filter { !it.trashed && it.text.isNotBlank() }
            MemoryDoc.migrate(legacy, legacyInstructions())
        }.onFailure { Log.w(TAG, "legacy memory migration failed", it) }.getOrNull()
        val text = migrated ?: MemoryDoc.DEFAULT_TEMPLATE
        writeFile(text)
        publish(text)
        Log.i(TAG, "memory.md ready (${text.length} chars, migrated=${migrated != null})")
    }

    /** 旧版设置里手写的「常驻指令」：只用于一次性迁移，新设置里已没有这个字段。 */
    private fun legacyInstructions(): String = runCatching {
        val raw = app.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
            .getString(LEGACY_SETTINGS_KEY, null) ?: return ""
        org.json.JSONObject(raw).optJSONObject("memory")?.optString("instructions").orEmpty()
    }.getOrDefault("")

    private fun writeFile(text: String) {
        val target = file
        target.parentFile?.mkdirs()
        target.writeText(text)
    }

    private suspend fun publish(text: String) {
        withContext(Dispatchers.Main.immediate) {
            content = text
            statusTick++
        }
    }

    /** 是否有模板之外的实际内容（没有时不拼进对话）。 */
    fun hasEntries(): Boolean = MemoryDoc.hasEntries(content)

    /** 字符数（界面计数用，按 trim 后的长度）。 */
    fun charCount(): Int = content.trim().length

    /**
     * 保存新的 memory.md 全文（界面编辑保存与模型 memory_write 共用）。
     * 成功返回 null；失败返回给用户 / 模型看的错误提示（超长、写盘失败等）。
     */
    suspend fun save(raw: String): String? {
        if (!installed) return "记忆还没准备好，请稍后再试。"
        val clean = MemoryDoc.normalize(raw)
        if (clean.length > MemoryDoc.MAX_CHARS) {
            return "memory.md 超过 ${MemoryDoc.MAX_CHARS} 字上限（现在 ${clean.length} 字），请先精简合并再保存。"
        }
        return runCatching {
            withContext(Dispatchers.IO) {
                writeFile(clean)
                publish(clean)
            }
            null
        }.getOrElse { "保存 memory.md 失败：${it.message ?: "未知错误"}" }
    }

    /** 把一条内容追加到 memory.md 末尾（一条列表项）。成功返回 null，失败返回错误提示。 */
    suspend fun appendLine(line: String): String? {
        val clean = line.trim()
        if (clean.isEmpty()) return "追加内容为空"
        val base = content.trimEnd()
        val joined = if (base.isEmpty()) clean else "$base\n$clean"
        if (MemoryDoc.normalize(joined).length > MemoryDoc.MAX_CHARS) {
            return "memory.md 已满（${base.length} / ${MemoryDoc.MAX_CHARS} 字），请先在「库 → 记忆」里精简后再存。"
        }
        return save(joined)
    }

    /** 把一条闪记整理成 memory.md 末尾的一条记录（「存为记忆」）。成功返回 null，失败返回错误提示。 */
    suspend fun appendFromFlash(flash: FlashRecord): String? {
        val day = SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(System.currentTimeMillis()))
        val bullet = MemoryDoc.flashBullet(flash, day) ?: return "这条闪记没有可存的内容"
        return appendLine(bullet)
    }

    /** 清空记忆（恢复成默认模板）。返回 1 表示之前有内容，0 表示本来就是空的。 */
    suspend fun clear(): Int {
        val had = MemoryDoc.hasEntries(content)
        runCatching {
            withContext(Dispatchers.IO) {
                writeFile(MemoryDoc.DEFAULT_TEMPLATE)
                publish(MemoryDoc.DEFAULT_TEMPLATE)
            }
        }
        return if (had) 1 else 0
    }

    /**
     * 本轮要拼进上下文的 memory.md 附注（总开关打开时由 ChatViewModel 调用）；没有实际内容时返回 null。
     * [maxChars] 是拼装预算，超出截断。
     */
    fun promptBlock(maxChars: Int = DEFAULT_MAX_CHARS): String? =
        MemoryDoc.assemble(content, maxChars)

    const val FILE_NAME = "memory.md"
    const val MAX_CHARS = MemoryDoc.MAX_CHARS
    const val DEFAULT_MAX_CHARS = MemoryDoc.DEFAULT_MAX_CHARS
}