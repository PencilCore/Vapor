// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 无障碍服务的一次健康检测结果：是否开启、是否已连接、能看到哪些显示器上的窗口。 */
data class AccessibilityHealth(
    val enabled: Boolean,
    val connected: Boolean,
    val visibleDisplayIds: List<Int> = emptyList(),
    val windowCount: Int = 0,
    val checkedAt: Long = System.currentTimeMillis(),
) {
    val healthy: Boolean get() = enabled && connected

    /** 是否与上一次检测结果一致（忽略 checkedAt）：界面按它判断要不要刷新，避免每次轮询都触发重组。 */
    fun sameStateAs(other: AccessibilityHealth?): Boolean =
        other != null &&
            enabled == other.enabled &&
            connected == other.connected &&
            visibleDisplayIds == other.visibleDisplayIds &&
            windowCount == other.windowCount
}

/** 无障碍服务重启结果，附带重启后的最新健康检测。 */
data class AccessibilityRestartResult(
    val ok: Boolean,
    val message: String,
    val health: AccessibilityHealth? = null,
)

/** 从系统无障碍服务列表里去掉指定组件（大小写不敏感），保留其他服务与顺序。 */
internal fun removeAccessibilityService(current: String?, component: String): String =
    accessibilityServiceEntries(current)
        .filterNot { it.equals(component, ignoreCase = true) }
        .joinToString(":")

/** 单引号安全转义，供 su 里的 /system/bin/settings 使用。 */
internal fun shellSingleQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

/**
 * 无障碍服务检测与重启：
 * - [probe] 实时检测开关状态、连接状态以及无障碍服务能看到的显示器列表；
 * - [restart] 通过 Root 把 Vapor 从 enabled_accessibility_services 里摘掉再写回，
 *   让系统重新拉起服务并重新枚举窗口（等价于手动去设置里关开一次）；
 * - [ensureDisplayVisible] 供 display_ui 等读屏工具兜底：发现服务没连接或看不到目标虚拟屏时自动重启一次并等待恢复。
 */
object AccessibilityDiagnostics {
    private val restartMutex = Mutex()

    @Volatile
    private var lastRestartAt: Long = 0L

    @Volatile
    private var lastAutoRestartAt: Long = 0L

    private const val AUTO_RESTART_COOLDOWN_MS = 20_000L

    suspend fun probe(context: Context): AccessibilityHealth {
        val app = context.applicationContext
        val enabled = runCatching { VaporAccessibilityService.isEnabled(app) }.getOrDefault(false)
        val connected = VaporAccessibilityService.isConnected()
        // 已连接就说明服务确实是开启的：系统设置 / AccessibilityManager 偶尔会短暂不一致，不能被误报成未开启。
        if (!connected) return AccessibilityHealth(enabled = enabled, connected = false)
        val summary = runCatching { VaporAccessibilityService.windowSummary() }.getOrNull()
        val stillConnected = VaporAccessibilityService.isConnected()
        return AccessibilityHealth(
            enabled = enabled || stillConnected,
            connected = stillConnected,
            visibleDisplayIds = if (stillConnected) summary?.displayIds.orEmpty() else emptyList(),
            windowCount = if (stillConnected) summary?.windowCount ?: 0 else 0,
        )
    }

    /**
     * 重启 Vapor 无障碍服务。需要 Root（cachedState 为 GRANTED）。
     * 成功条件：写回后系统重新连接服务；[displayId] 不为 null 时还要求能看到该显示器上的窗口。
     */
    suspend fun restart(context: Context, displayId: Int? = null, timeoutMs: Long = 6_000L): AccessibilityRestartResult {
        val app = context.applicationContext
        restartMutex.withLock {
            if (RootAccess.cachedState() != RootState.GRANTED) {
                return AccessibilityRestartResult(false, "重启无障碍服务需要 Root 授权：请先在权限中心检测并允许 Root")
            }
            val component = vaporAccessibilityComponent(app)
            val read = RootAccess.run("/system/bin/settings get secure enabled_accessibility_services 2>/dev/null", timeoutSeconds = 8L)
            if (read.timedOut || read.error != null) {
                return AccessibilityRestartResult(false, "读取无障碍服务列表失败：${read.error ?: "超时"}")
            }
            val current = read.output.trim().lineSequence().lastOrNull { it.isNotBlank() }.orEmpty().trim()
            val without = removeAccessibilityService(current, component)
            val restored = mergeAccessibilityService(current, component)
            val q = shellSingleQuote(component)
            val removeCmd = if (without.isBlank()) {
                "/system/bin/settings delete secure enabled_accessibility_services >/dev/null 2>&1"
            } else {
                "/system/bin/settings put secure enabled_accessibility_services ${shellSingleQuote(without)} >/dev/null"
            }
            val script = listOf(
                "/system/bin/settings put secure accessibility_enabled 0 >/dev/null",
                removeCmd,
                "sleep 0.5",
                "/system/bin/settings put secure enabled_accessibility_services ${shellSingleQuote(restored)} >/dev/null",
                "/system/bin/settings put secure accessibility_enabled 1 >/dev/null",
                "/system/bin/settings get secure enabled_accessibility_services",
                "echo RESTART_OK:$q",
            ).joinToString("; ")
            val run = RootAccess.run(script, timeoutSeconds = 12L)
            if (run.timedOut || run.error != null) {
                return AccessibilityRestartResult(false, "重启无障碍服务失败：${run.error ?: "超时"}")
            }
            if (!run.output.contains("RESTART_OK:$component")) {
                return AccessibilityRestartResult(false, "重启无障碍服务失败：系统未接受新的无障碍服务列表")
            }
            lastRestartAt = System.currentTimeMillis()
            var health: AccessibilityHealth? = null
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                delay(180L)
                health = probe(app)
                if (health.healthy) {
                    if (displayId == null) {
                        return AccessibilityRestartResult(true, "无障碍服务已重启并重新连接", health)
                    }
                    // 省电：探活读屏树前临时升到完整订阅（调用方不在前台工具链上）。
                    VaporAccessibilityService.holdRich("a11y-diag")
                    val dump = try {
                        VaporAccessibilityService.dumpDisplayTree(displayId)
                    } finally {
                        VaporAccessibilityService.releaseRich("a11y-diag")
                    }
                    if (dump != null && (dump.windowCount > 0 || dump.availableDisplayIds.contains(displayId))) {
                        return AccessibilityRestartResult(true, "无障碍服务已重启并重新连接", health)
                    }
                }
            }
            return AccessibilityRestartResult(
                false,
                "已写入系统设置，但无障碍服务在 ${timeoutMs / 1000} 秒内未恢复连接；可再点一次重启，或到系统设置中手动关开",
                health,
            )
        }
    }

    /** 前台工具的无障碍自愈冷却（毫秒）：避免同一轮任务里多次调用反复重启服务。 */
    private const val AUTO_HEAL_COOLDOWN_MS = 8_000L

    @Volatile
    private var lastAutoHealAt: Long = 0L

    /**
     * 前台工具的无障碍掉线自愈（foreground 等工具在 `isConnected() == false` 时调用）。
     *
     * 系统在 Vapor 被强停 / 崩溃 / 部分 ROM 切应用后，会把 Vapor 从 enabled_accessibility_services 里摘掉
     * （或 accessibility_enabled=0、或把服务标成 crashed），这时 `isConnected()` 为 false。
     * 有 Root 授权时用 [restart] 把系统设置写回并等待服务重新连接；没有 Root 时返回 false，
     * 由调用方返回提示让用户手动开关（不要让模型自己进系统设置的无障碍页去点开关，容易把服务关掉）。
     *
     * @return 是否已恢复连接
     */
    suspend fun autoHeal(context: Context): Boolean {
        val app = context.applicationContext
        if (VaporAccessibilityService.isConnected()) return true
        RootAccess.bind(app)
        val now = System.currentTimeMillis()
        if (now - lastAutoHealAt < AUTO_HEAL_COOLDOWN_MS) return VaporAccessibilityService.isConnected()
        lastAutoHealAt = now
        if (RootAccess.cachedState() != RootState.GRANTED) return false
        val result = runCatching { restart(app, displayId = null, timeoutMs = 7_000L) }.getOrNull()
        return result?.ok == true || VaporAccessibilityService.isConnected()
    }

    /**
     * display_ui 的自动兜底：服务未连接或看不到目标虚拟屏时自动重启一次并等待窗口出现。
     * 带 20 秒冷却，避免 ROM 本身不暴露虚拟屏窗口时每次工具调用都重启。
     * @return 是否执行了自动重启（不代表恢复成功，调用方仍需重新 dump 判断）
     */
    suspend fun ensureDisplayVisible(context: Context, displayId: Int): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastAutoRestartAt < AUTO_RESTART_COOLDOWN_MS) return false
        if (RootAccess.cachedState() != RootState.GRANTED) return false
        lastAutoRestartAt = now
        restart(context, displayId = displayId, timeoutMs = 5_000L)
        return true
    }

    /** 指定显示器上的无障碍窗口数；服务未连接返回 null。 */
    suspend fun windowCountOnDisplay(displayId: Int): Int? = VaporAccessibilityService.windowCountOn(displayId)

    /** 当前是否处于自动重启冷却中（供界面提示用）。 */
    fun inAutoRestartCooldown(): Boolean = System.currentTimeMillis() - lastAutoRestartAt < AUTO_RESTART_COOLDOWN_MS

    /** 最近一次手动重启的时间；0 表示本次进程内尚未重启过。 */
    fun lastRestartAt(): Long = lastRestartAt
}