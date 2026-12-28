// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.pm.PackageManager
import kotlinx.coroutines.delay

/**
 * 应用管理类工具（8 个，Shizuku/Root）：强行停止、清空数据、卸载、安装 APK、授予/撤销权限、
 * 当前前台应用 / 最近任务、appops、启用/禁用组件。全部敏感、始终注册、执行时校验特权身份。
 */
internal class AppAdminTools(private val env: ToolEnv) {
    private val context = env.context
    private val gate = env.gate

    fun all(): List<DeviceTool> = listOf(
        forceStopApp(),
        clearAppData(),
        uninstallApp(),
        installApk(),
        grantPermission(),
        foregroundApp(),
        appOps(),
        disableComponent(),
    )

    private sealed interface Resolved {
        data class Ok(val pkg: String, val label: String) : Resolved
        data class Err(val message: String) : Resolved
    }

    private fun labelOf(pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun resolvePackage(input: String?): Resolved {
        val raw = input?.trim().orEmpty()
        if (raw.isEmpty()) return Resolved.Err("缺少 package 参数（包名或应用名）")
        if (DeviceLogic.isValidPackageName(raw)) {
            val installed = runCatching { context.packageManager.getPackageInfo(raw, 0) }.isSuccess
            if (installed) return Resolved.Ok(raw, labelOf(raw))
        }
        return when (val lookup = AppResolver.lookup(context, raw)) {
            is AppResolver.Lookup.Found -> Resolved.Ok(lookup.pkg, lookup.label)
            is AppResolver.Lookup.Ambiguous -> Resolved.Err(AppResolver.ambiguousMessage(raw, lookup))
            AppResolver.Lookup.NotFound -> Resolved.Err("未找到应用：$raw。可先用 list_apps 搜索并拿到完整包名")
        }
    }

    private fun capabilityError(): String = gate.status(DeviceCapability.SHELL_PRIVILEGED).detail

    private fun resultOrError(outcome: ShellOutcome, success: String): com.pencilcore.vapor.core.AgentToolResult<Any?> {
        outcome.error?.let { return errorResult(it) }
        if (outcome.timedOut) return errorResult("命令执行超时（身份：${outcome.tier?.label ?: "未知"}）")
        val out = outcome.text
        return when {
            outcome.exitCode != 0 -> errorResult("$success 失败（退出码 ${outcome.exitCode}）：${out.ifEmpty { "无输出" }}")
            out.startsWith("Failure", ignoreCase = true) || out.contains("Exception", ignoreCase = true) ->
                errorResult("$success 失败：$out")
            else -> okResult(if (out.isEmpty()) success else "$success\n$out")
        }
    }

    private fun forceStopApp(): DeviceTool = env.tool(
        name = "force_stop_app",
        label = "强行停止应用",
        description = "Force-stop an app by package name or app name (am force-stop). Needs Shizuku/Root.",
        parameters = toolSchema(required = listOf("package")) {
            put("package", stringParam("Package name or app name, e.g. com.example.chat"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "apps",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val resolved = when (val r = resolvePackage(params.stringArg("package"))) {
            is Resolved.Err -> return@tool errorResult(r.message)
            is Resolved.Ok -> r
        }
        val outcome = ShellRunner.exec(context, "am force-stop ${DeviceLogic.shellQuote(resolved.pkg)}")
        resultOrError(outcome, "已强行停止「${resolved.label}」（${resolved.pkg}）")
    }

    private fun clearAppData(): DeviceTool = env.tool(
        name = "clear_app_data",
        label = "清空应用数据",
        description = "Clear ALL data of an app (pm clear: logs out, wipes settings and files). Needs Shizuku/Root; irreversible.",
        parameters = toolSchema(required = listOf("package")) {
            put("package", stringParam("Package name or app name"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "apps",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val resolved = when (val r = resolvePackage(params.stringArg("package"))) {
            is Resolved.Err -> return@tool errorResult(r.message)
            is Resolved.Ok -> r
        }
        if (resolved.pkg == context.packageName) return@tool errorResult("拒绝：不能清空 Vapor 自己的数据")
        val outcome = ShellRunner.exec(context, "pm clear ${DeviceLogic.shellQuote(resolved.pkg)}")
        resultOrError(outcome, "已清空「${resolved.label}」（${resolved.pkg}）的全部数据（登录态与设置都会丢失）")
    }

    private fun uninstallApp(): DeviceTool = env.tool(
        name = "uninstall_app",
        label = "卸载应用",
        description = "Uninstall an app for user 0 (pm uninstall --user 0). Needs Shizuku/Root; irreversible.",
        parameters = toolSchema(required = listOf("package")) {
            put("package", stringParam("Package name or app name"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "apps",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val resolved = when (val r = resolvePackage(params.stringArg("package"))) {
            is Resolved.Err -> return@tool errorResult(r.message)
            is Resolved.Ok -> r
        }
        if (resolved.pkg == context.packageName) return@tool errorResult("拒绝：不能卸载 Vapor 自己")
        val outcome = ShellRunner.exec(context, "pm uninstall --user 0 ${DeviceLogic.shellQuote(resolved.pkg)}")
        resultOrError(outcome, "已卸载「${resolved.label}」（${resolved.pkg}）")
    }

    private fun installApk(): DeviceTool = env.tool(
        name = "install_apk",
        label = "安装 APK",
        description = "Install an APK file from a path readable on the device (pm install -r <path>). Needs Shizuku/Root.",
        parameters = toolSchema(required = listOf("path")) {
            put("path", stringParam("Absolute path to the APK on the device, e.g. /sdcard/Download/app.apk"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "apps",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val path = params.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty() || !path.startsWith("/")) return@tool errorResult("path 需要是设备上的绝对路径（例如 /sdcard/Download/app.apk）")
        val outcome = ShellRunner.exec(context, "pm install -r ${DeviceLogic.shellQuote(path)}", timeoutMs = 60_000L)
        val text = outcome.text
        if (outcome.error != null) return@tool errorResult(outcome.error)
        if (outcome.exitCode == 0 && !outcome.timedOut && (text.contains("Success") || text.isEmpty())) {
            okResult("已安装：$path${if (text.isNotEmpty()) "\n$text" else ""}")
        } else {
            errorResult("安装失败（退出码 ${outcome.exitCode}）：${text.ifEmpty { "无输出（路径不存在、没有安装权限或 APK 不兼容）" }}")
        }
    }

    private fun grantPermission(): DeviceTool = env.tool(
        name = "grant_permission",
        label = "授予/撤销权限",
        description = "Grant or revoke a runtime permission for an app (pm grant / pm revoke). Needs Shizuku/Root.",
        parameters = toolSchema(required = listOf("package", "permission")) {
            put("package", stringParam("Package name or app name"))
            put("permission", stringParam("Full permission name, e.g. android.permission.CAMERA"))
            put("action", stringParam("grant (default) | revoke"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "apps",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val resolved = when (val r = resolvePackage(params.stringArg("package"))) {
            is Resolved.Err -> return@tool errorResult(r.message)
            is Resolved.Ok -> r
        }
        val permission = params.stringArg("permission")?.trim().orEmpty()
        if (!DeviceLogic.isValidPermissionName(permission)) return@tool errorResult("权限名不合法：$permission（应形如 android.permission.CAMERA）")
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty().ifEmpty { "grant" }
        val mode = when (action) {
            "grant", "allow" -> "grant"
            "revoke", "deny" -> "revoke"
            else -> return@tool errorResult("不支持的 action：$action（可用 grant / revoke）")
        }
        val outcome = ShellRunner.exec(context, "pm $mode ${DeviceLogic.shellQuote(resolved.pkg)} ${DeviceLogic.shellQuote(permission)}")
        resultOrError(outcome, "已${if (mode == "grant") "授予" else "撤销"}「${resolved.label}」的 $permission")
    }

    private fun foregroundApp(): DeviceTool = env.tool(
        name = "foreground_app",
        label = "前台应用",
        description = "Get the app currently in the foreground on the main screen (parsed from dumpsys activity activities) or recent tasks. Needs Shizuku/Root.",
        parameters = toolSchema {
            put("action", stringParam("get (default) | recent"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "apps",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty().ifEmpty { "get" }
        when (action) {
            "get", "current", "status" -> {
                val outcome = ShellRunner.exec(context, "dumpsys activity activities | grep -E 'ResumedActivity|topResumedActivity' | head -5", timeoutMs = 12_000L)
                outcome.error?.let { return@tool errorResult(it) }
                if (outcome.exitCode != 0 && outcome.text.isBlank()) return@tool errorResult("读取前台应用失败：${outcome.text.ifEmpty { "dumpsys 无输出（可能被系统限制）" }}")
                val parsed = DeviceLogic.parseForegroundActivity(outcome.text)
                    ?: return@tool errorResult("未解析到前台 Activity。原始输出：${DeviceLogic.truncate(outcome.text, 600)}")
                okResult("当前前台：${labelOf(parsed.first)}（${parsed.first}/${parsed.second}）")
            }
            "recent", "recents", "tasks" -> {
                val outcome = ShellRunner.exec(context, "dumpsys activity recents | grep -E 'Recent #|realActivity=' | head -40", timeoutMs = 12_000L)
                outcome.error?.let { return@tool errorResult(it) }
                if (outcome.exitCode != 0) return@tool errorResult("读取最近任务失败（退出码 ${outcome.exitCode}）：${outcome.text.ifEmpty { "无输出" }}")
                okResult(DeviceLogic.truncate(outcome.text.ifEmpty { "没有最近任务" }, 2500))
            }
            else -> errorResult("不支持的 action：$action（可用 get / recent）")
        }
    }

    private fun appOps(): DeviceTool = env.tool(
        name = "app_ops",
        label = "应用操作权限（appops）",
        description = "Get or set app-ops for an app (cmd appops get/set <pkg> <op> <mode>), e.g. deny background location, read clipboard. Needs Shizuku/Root.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | set"))
            put("package", stringParam("Package name or app name (required for get/set)"))
            put("op", stringParam("App-op name, e.g. COARSE_LOCATION, FINE_LOCATION, CAMERA, RECORD_AUDIO, GET_USAGE_STATS, READ_CLIPBOARD"))
            put("mode", stringParam("For set: allow | ignore | deny | default | foreground"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "apps",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        val resolved = when (val r = resolvePackage(params.stringArg("package"))) {
            is Resolved.Err -> return@tool errorResult(r.message)
            is Resolved.Ok -> r
        }
        val op = params.stringArg("op")?.trim().orEmpty().uppercase()
        if (op.isEmpty() || !Regex("^[A-Z0-9_.]+$").matches(op)) return@tool errorResult("op 不合法：${op.ifEmpty { "（空）" }}（例如 COARSE_LOCATION / CAMERA / RECORD_AUDIO）")
        when (action) {
            "get" -> {
                val outcome = ShellRunner.exec(context, "cmd appops get ${DeviceLogic.shellQuote(resolved.pkg)} ${DeviceLogic.shellQuote(op)}")
                resultOrError(outcome, "「${resolved.label}」的 $op")
            }
            "set" -> {
                val mode = params.stringArg("mode")?.trim()?.lowercase().orEmpty()
                if (mode !in setOf("allow", "ignore", "deny", "default", "foreground", "ask")) {
                    return@tool errorResult("mode 不合法：${mode.ifEmpty { "（空）" }}（可用 allow / ignore / deny / default / foreground）")
                }
                val outcome = ShellRunner.exec(context, "cmd appops set ${DeviceLogic.shellQuote(resolved.pkg)} ${DeviceLogic.shellQuote(op)} $mode")
                resultOrError(outcome, "已设置「${resolved.label}」的 $op 为 $mode")
            }
            else -> errorResult("不支持的 action：$action（可用 get / set）")
        }
    }

    private fun disableComponent(): DeviceTool = env.tool(
        name = "disable_component",
        label = "启用/禁用组件",
        description = "Enable or disable an app component (pm disable-user --user 0 <pkg>/<component> / pm enable). Needs Shizuku/Root.",
        parameters = toolSchema(required = listOf("package", "component")) {
            put("package", stringParam("Package name"))
            put("component", stringParam("Component class (full name or .RelativeName), e.g. .MainActivity"))
            put("action", stringParam("disable (default) | enable"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "apps",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val pkg = params.stringArg("package")?.trim().orEmpty()
        if (!DeviceLogic.isValidPackageName(pkg)) return@tool errorResult("package 需要是完整包名，例如 com.example.app")
        val raw = params.stringArg("component")?.trim().orEmpty()
        if (raw.isEmpty() || !Regex("^[A-Za-z0-9_.$]+$").matches(raw)) return@tool errorResult("component 不合法：${raw.ifEmpty { "（空）" }}")
        val component = if (raw.startsWith(".")) pkg + raw else raw
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty().ifEmpty { "disable" }
        val cmd = when (action) {
            "disable", "disable-user" -> "pm disable-user --user 0 ${DeviceLogic.shellQuote("$pkg/$component")}"
            "enable" -> "pm enable ${DeviceLogic.shellQuote("$pkg/$component")}"
            else -> return@tool errorResult("不支持的 action：$action（可用 disable / enable）")
        }
        val outcome = ShellRunner.exec(context, cmd)
        delay(150)
        resultOrError(outcome, "已${if (action == "enable") "启用" else "禁用"}组件 $pkg/$component")
    }
}