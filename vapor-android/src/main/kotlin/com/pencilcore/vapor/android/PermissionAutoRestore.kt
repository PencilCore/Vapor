// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 重装后自动恢复权限的结果，用于界面刷新与日志。 */
data class PermissionRestoreReport(
    val rootState: RootState,
    val rootPrompted: Boolean = false,
    val accessibilityRestored: Boolean = false,
)

/** 把系统里的 enabled_accessibility_services 拆成非空条目；"null" 视为空。 */
internal fun accessibilityServiceEntries(raw: String?): List<String> =
    raw.orEmpty()
        .split(':')
        .map(String::trim)
        .filter { it.isNotEmpty() && it != "null" }

/**
 * 系统无障碍服务列表里的一条组件是否就是指定服务。
 * 兼容 `pkg/.Class`、`pkg/Class`、`pkg/pkg.Class` 等写法与首尾空白。
 */
internal fun accessibilityServiceEntryMatches(entry: String?, packageName: String, className: String): Boolean {
    val raw = entry?.trim().orEmpty()
    if (raw.isEmpty()) return false
    val slash = raw.indexOf('/')
    if (slash <= 0 || slash >= raw.length - 1) return false
    val pkg = raw.substring(0, slash).trim()
    if (pkg != packageName) return false
    val declared = raw.substring(slash + 1).trim()
    val resolved = when {
        declared.startsWith(".") -> pkg + declared
        declared.contains('.') -> declared
        else -> pkg + "." + declared
    }
    return resolved == className
}

/**
 * 仅凭系统设置判断无障碍服务是否开启：
 * 总开关 accessibility_enabled=1 且 enabled_accessibility_services 列表里包含该组件。
 */
internal fun accessibilityEnabledInSettings(
    rawServices: String?,
    accessibilityEnabled: Boolean,
    packageName: String,
    className: String,
): Boolean {
    if (!accessibilityEnabled) return false
    return accessibilityServiceEntries(rawServices).any {
        accessibilityServiceEntryMatches(it, packageName, className)
    }
}

/** Vapor 无障碍服务在系统设置里的完整组件名（包名/类名）。 */
internal fun vaporAccessibilityComponent(context: Context): String =
    ComponentName(context, VaporAccessibilityService::class.java).flattenToString()

/** 只追加、不删除其他无障碍服务；已经存在时保持原顺序不变。 */
internal fun mergeAccessibilityService(current: String?, component: String): String {
    val entries = accessibilityServiceEntries(current)
    if (entries.any { it.equals(component, ignoreCase = true) }) return entries.joinToString(":")
    return (entries + component).joinToString(":")
}

/** 通过 su 写回系统设置：把 Vapor 无障碍服务加回列表并打开总开关。 */
object AccessibilityRestore {
    /**
     * 需要 Root 授权。只改 enabled_accessibility_services 与 accessibility_enabled 两项，
     * 其他已开启的无障碍服务原样保留。
     */
    suspend fun restoreViaRoot(context: Context): Boolean = withContext(Dispatchers.IO) {
        val component = vaporAccessibilityComponent(context.applicationContext)
        val quoted = "'" + component.replace("'", "'\\''") + "'"
        val d = "$"
        // 通过 sh 读取-合并-写回，避免覆盖用户在重装期间开启的其他服务。
        val script = listOf(
            "C=$quoted",
            "cur=" + d + "(/system/bin/settings get secure enabled_accessibility_services 2>/dev/null)",
            "if [ -z \"$d" + "cur\" ] || [ \"$d" + "cur\" = \"null\" ]; then new=\"$d" + "C\"; " +
                "else case \":$d" + "cur:\" in *\":$d" + "C:\"*) new=\"$d" + "cur\";; *) new=\"$d" + "cur:$d" + "C\";; esac; fi",
            "if [ \"$d" + "new\" != \"$d" + "cur\" ]; then /system/bin/settings put secure enabled_accessibility_services \"$d" + "new\" >/dev/null; fi",
            "/system/bin/settings put secure accessibility_enabled 1 >/dev/null",
            "/system/bin/settings get secure enabled_accessibility_services",
        ).joinToString("; ")
        val result = RootAccess.run(script, timeoutSeconds = 10L)
        !result.timedOut && result.error == null && result.output.contains(component)
    }
}

/**
 * 重装 / 覆盖安装后的权限自动恢复：
 * 1. Root 已授权（覆盖安装保留）→ 静默复核，若失败回写未授权；
 * 2. 全新安装且检测到 su → 自动发起一次 Root 申请（Magisk/KernelSU 弹窗点允许即可）；
 * 3. Root 可用但无障碍被系统清掉 → 用 Root 把 Vapor 无障碍服务重新写回系统设置。
 */
object PermissionAutoRestore {
    private const val PREFS = "vapor_permission_guard"
    private const val KEY_AUTO_ROOT_REQUESTED = "auto_root_requested"

    suspend fun ensureRestored(context: Context, allowAutoRootRequest: Boolean = true): PermissionRestoreReport =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            RootAccess.bind(app)
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            var rootState = RootAccess.cachedState()
            var prompted = false

            val autoRequest = allowAutoRootRequest &&
                rootState == RootState.UNKNOWN &&
                RootAccess.isSuPresent() &&
                !prefs.getBoolean(KEY_AUTO_ROOT_REQUESTED, false)
            val shouldProbe = rootState == RootState.GRANTED || autoRequest
            if (autoRequest) {
                // 先记下已尝试，哪怕授权弹窗期间进程被杀也不会每次启动都弹。
                prefs.edit().putBoolean(KEY_AUTO_ROOT_REQUESTED, true).apply()
                prompted = true
            }
            if (shouldProbe) rootState = RootAccess.check()

            val restored = if (rootState == RootState.GRANTED && !VaporAccessibilityService.isEnabled(app)) {
                restoreAccessibilityWithRoot(app)
            } else {
                false
            }
            PermissionRestoreReport(rootState = rootState, rootPrompted = prompted, accessibilityRestored = restored)
        }

    /** 已经拿到 Root 时，把被重装清掉的无障碍服务直接写回系统设置。 */
    suspend fun restoreAccessibilityWithRoot(context: Context): Boolean {
        val app = context.applicationContext
        if (VaporAccessibilityService.isEnabled(app)) return false
        if (RootAccess.cachedState() != RootState.GRANTED) return false
        val ok = AccessibilityRestore.restoreViaRoot(app)
        if (ok) {
            // 给系统一点时间把新列表同步给 AccessibilityManager。
            repeat(6) {
                if (VaporAccessibilityService.isEnabled(app)) return true
                kotlinx.coroutines.delay(150L)
            }
        }
        return ok
    }
}