// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.goal

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 持续目标的状态取值（与 pi-goal 的 active / paused / blocked / complete 同一套语义）。 */
object GoalStatus {
    const val ACTIVE = "active"
    const val PAUSED = "paused"
    const val BLOCKED = "blocked"
    const val COMPLETE = "complete"
}

/** 暂停原因：用户点了停止、用户敲了 /goal pause、还是自动续跑用尽预算。 */
object GoalPauseReason {
    const val USER_STOP = "user_stop"
    const val USER_COMMAND = "user_command"
    const val BUDGET = "budget"
}

/**
 * 一个会话的「持续目标」（Goal，参考 pi-goal 的 durable goal 思路独立实现）。
 *
 * - 跨轮、跨上下文压缩、跨进程重启都保留：每轮作为动态附注拼进上下文，不依赖模型「记得」说过什么；
 * - 自动续跑：模型在目标 active 时停下（没调工具就收尾），Agent 循环会注入一条隐藏提醒让它接着推进，
 *   直到 [status] 变成 complete / blocked、用户暂停，或者自动续跑次数用尽 [maxTurns]；
 * - 状态只能通过 `update_goal` 工具或用户命令改变，模型不能悄悄「假装完成」——complete / blocked 必须带证据 / 原因。
 */
@Serializable
data class Goal(
    val id: String = "",
    val objective: String = "",
    val constraints: String = "",
    val status: String = GoalStatus.ACTIVE,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    /** 已经消耗的自动续跑次数（不含用户自己发消息开的轮次）。 */
    val continuationTurns: Int = 0,
    /** 自动续跑预算上限；用尽后自动暂停（pauseReason = budget），等用户 /goal resume 重置。 */
    val maxTurns: Int = DEFAULT_MAX_TURNS,
    /** 最近一条进度检查点（update_goal progress 写入，也用于续跑提醒里的「上次做到哪」）。 */
    val progress: String = "",
    /** 完成证据（complete）或受阻原因（blocked）。 */
    val outcome: String = "",
    /** 暂停原因，见 [GoalPauseReason]。 */
    val pauseReason: String = "",
) {
    val isActive: Boolean get() = status == GoalStatus.ACTIVE
    val turnsLeft: Int get() = (maxTurns - continuationTurns).coerceAtLeast(0)

    companion object {
        const val DEFAULT_MAX_TURNS = 20
        const val MAX_TURNS_CAP = 100
    }
}

/**
 * 持续目标的本地持久化：每个会话一份 JSON，存 SharedPreferences（`vapor_goals`）。
 * 不进 Room：goal 是会话级的小状态，不参与会话树 / 导出结构，删会话时顺手 [clear] 即可。
 */
class GoalStore(context: Context, private val clock: () -> Long = { System.currentTimeMillis() }) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    fun load(conversationId: String): Goal? {
        if (conversationId.isBlank()) return null
        synchronized(lock) {
            val raw = prefs.getString(KEY_PREFIX + conversationId, null) ?: return null
            return runCatching { json.decodeFromString<Goal>(raw) }.getOrNull()
        }
    }

    fun save(conversationId: String, goal: Goal) {
        if (conversationId.isBlank()) return
        synchronized(lock) {
            prefs.edit().putString(KEY_PREFIX + conversationId, json.encodeToString(goal)).apply()
        }
        notifyChanged(conversationId)
    }

    fun clear(conversationId: String) {
        if (conversationId.isBlank()) return
        synchronized(lock) { prefs.edit().remove(KEY_PREFIX + conversationId).apply() }
        notifyChanged(conversationId)
    }

    fun clearAll() {
        synchronized(lock) { prefs.edit().clear().apply() }
        notifyChanged("")
    }

    fun now(): Long = clock()

    /** 注册目标变更监听（参数是发生变更的会话 id，空串表示全量清空）；在保存 / 清除的调用线程上回调。 */
    fun addListener(listener: (String) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    private fun notifyChanged(conversationId: String) {
        listeners.forEach { listener -> runCatching { listener(conversationId) } }
    }

    companion object {
        const val PREFS_NAME = "vapor_goals"
        private const val KEY_PREFIX = "goal_"
    }

    /** 目标变更监听：模型工具 / 命令 / 界面按钮 / 删除会话改了目标后通知界面刷新。 */
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()
}