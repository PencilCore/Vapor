// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.coroutines.delay

/**
 * 运行暂停闸门（按会话隔离）：虚拟屏被用户接管 / Agent 手动暂停时，只暂停「这块虚拟屏所属会话」的那次运行，
 * 其它会话的后台任务照常跑，互不影响。多个暂停来源各自持有独立的 reason，互不覆盖：
 * 手动暂停时进入接管不会丢掉手动暂停，退出接管也只在没有其他 reason 时才恢复运行。
 *
 * scope 取 [ConversationScope] 里的会话 id；没有会话归属的运行（子代理 / 调试 / 旧调用）使用 [DEFAULT_SCOPE]。
 *
 * AgentLoop 在每轮模型请求前和每个工具执行前调用 [awaitIfPaused]；
 * 暂停期间仍响应 AbortSignal（用户点停止可立刻退出）。
 *
 * [pauseEpoch] 在某个会话的暂停状态变化（加/去 reason）时递增：AgentLoop 用它判断「一次模型请求
 * 到执行它给出的工具调用之间是否发生过暂停」——发生过就说明这批调用是暂停前生成的旧计划，
 * 期间画面/状态可能已被用户改动，放行后不能再照旧执行。
 */
object RunPauseGate {
    /** 没有会话归属（协程上下文里没有 ConversationScope）的运行使用的默认作用域。 */
    const val DEFAULT_SCOPE = ""
    const val REASON_MANUAL = "manual"
    const val REASON_TAKEOVER = "takeover"

    private val lock = Any()
    private val reasonsByScope = HashMap<String, LinkedHashSet<String>>()
    private val epochsByScope = HashMap<String, Long>()

    /** 任意会话是否处于暂停（兼容旧断言；判断某个会话请用 [isPausedFor]）。 */
    val isPaused: Boolean
        get() = synchronized(lock) { reasonsByScope.values.any { it.isNotEmpty() } }

    /** 指定会话是否处于暂停。 */
    fun isPausedFor(scope: String = DEFAULT_SCOPE): Boolean = synchronized(lock) {
        reasonsByScope[scope]?.isNotEmpty() == true
    }

    fun pause(scope: String = DEFAULT_SCOPE, reason: String = REASON_MANUAL) {
        synchronized(lock) {
            val set = reasonsByScope.getOrPut(scope) { LinkedHashSet() }
            if (set.add(reason)) epochsByScope[scope] = (epochsByScope[scope] ?: 0L) + 1L
        }
    }

    fun resume(scope: String = DEFAULT_SCOPE, reason: String = REASON_MANUAL) {
        synchronized(lock) {
            val set = reasonsByScope[scope] ?: return
            if (set.remove(reason)) {
                epochsByScope[scope] = (epochsByScope[scope] ?: 0L) + 1L
                if (set.isEmpty()) reasonsByScope.remove(scope)
            }
        }
    }

    /** 清空某个会话的全部暂停来源（只影响这个会话）。 */
    fun clearScope(scope: String = DEFAULT_SCOPE) {
        synchronized(lock) {
            val set = reasonsByScope[scope] ?: return
            if (set.isNotEmpty()) {
                epochsByScope[scope] = (epochsByScope[scope] ?: 0L) + 1L
                reasonsByScope.remove(scope)
            }
        }
    }

    /** 强制放行所有会话（仅用于解绑 / 重置等兜底场景）。 */
    fun resumeAll() {
        synchronized(lock) {
            if (reasonsByScope.isEmpty()) return
            reasonsByScope.keys.forEach { scope ->
                epochsByScope[scope] = (epochsByScope[scope] ?: 0L) + 1L
            }
            reasonsByScope.clear()
        }
    }

    /** 指定会话的暂停纪元：该会话的暂停来源每变化一次（开始 / 放行）递增。 */
    fun pauseEpoch(scope: String = DEFAULT_SCOPE): Long = synchronized(lock) {
        epochsByScope[scope] ?: 0L
    }

    /**
     * 等待指定会话放行；返回是否真的等待过（true = 调用时处于暂停，至少等过一次放行）。
     * 返回 true 的调用方应把暂停前就定好的操作视为过期，不要继续执行。
     */
    suspend fun awaitIfPaused(scope: String = DEFAULT_SCOPE, signal: AbortSignal? = null): Boolean {
        var waited = false
        while (isPausedFor(scope)) {
            waited = true
            signal?.throwIfAborted()
            delay(50L)
        }
        signal?.throwIfAborted()
        return waited
    }

    /**
     * 等这个会话的暂停状态稳定下来：先等放行，再要求连续 [quietMs] 内既没有暂停、也没有新的暂停/放行事件（epoch 不变）。
     * 用于模型请求期间暂停状态反复变化（接管-交还抖动）会把每一轮工具计划都判成旧计划的场景：稳定后再发下一次请求，
     * 免得「重新观察 → 又被作废」无限空转直到熔断。最多等 [maxWaitMs]，超时返回 false 由调用方照常继续，不会永久卡死。
     */
    suspend fun awaitStable(
        scope: String = DEFAULT_SCOPE,
        signal: AbortSignal? = null,
        quietMs: Long = 320L,
        maxWaitMs: Long = 3_000L,
    ): Boolean {
        val startedAt = System.nanoTime()
        fun elapsedMs(): Long = (System.nanoTime() - startedAt) / 1_000_000L
        while (true) {
            signal?.throwIfAborted()
            if (elapsedMs() >= maxWaitMs) return false
            if (isPausedFor(scope)) {
                delay(50L)
                continue
            }
            val epoch = pauseEpoch(scope)
            var stable = true
            var waited = 0L
            while (waited < quietMs) {
                delay(50L)
                waited += 50L
                signal?.throwIfAborted()
                if (elapsedMs() >= maxWaitMs) return false
                if (isPausedFor(scope) || pauseEpoch(scope) != epoch) {
                    stable = false
                    break
                }
            }
            if (stable) return true
        }
    }
}