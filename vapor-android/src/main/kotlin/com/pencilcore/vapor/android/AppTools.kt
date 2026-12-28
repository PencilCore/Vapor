// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 应用信息类工具（4 个）：应用详情、已安装包列表、应用权限、应用信息页。 */
internal class AppTools(private val env: ToolEnv) {
    private val context = env.context

    fun all(): List<DeviceTool> = listOf(
        appInfo(),
        listPackages(),
        appPermissions(),
        openAppSettings(),
    )

    private fun appInfo(): DeviceTool = env.tool(
        name = "get_app_info",
        label = "应用详情",
        description = "Get details of an installed app by package name: label, version, install/update time, target SDK, whether it is a system app.",
        parameters = toolSchema(required = listOf("package")) {
            put("package", stringParam("Package name, e.g. com.tencent.mm."))
        },
        capability = DeviceCapability.APPS,
        group = "apps",
    ) { params ->
        val pkg = params.stringArg("package")?.trim().orEmpty()
        if (pkg.isEmpty()) return@tool errorResult("缺少 package 参数")
        runCatching {
            val pm = context.packageManager
            val info = pm.getPackageInfo(pkg, 0)
            val appInfo = info.applicationInfo
            val label = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrDefault(pkg) } ?: pkg
            val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            val version = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                info.longVersionCode.toString()
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toString()
            }
            okResult(
                buildString {
                    appendLine("应用名：$label")
                    appendLine("包名：$pkg")
                    appendLine("版本：${info.versionName ?: "未知"}（versionCode $version）")
                    appendLine("首次安装：${formatter.format(Date(info.firstInstallTime))}")
                    appendLine("最近更新：${formatter.format(Date(info.lastUpdateTime))}")
                    appendLine("目标 SDK：${info.applicationInfo?.targetSdkVersion ?: info.applicationInfo?.minSdkVersion}")
                    appendLine("系统应用：${if ((info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0) "是" else "否"}")
                    append("安装来源：${if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) runCatching { pm.getInstallSourceInfo(pkg).installingPackageName }.getOrNull() ?: "未知" else "未知"}")
                },
            )
        }.getOrElse { errorResult("未找到应用 $pkg（或无法读取其信息）：${it.message}") }
    }

    private fun listPackages(): DeviceTool = env.tool(
        name = "list_packages",
        label = "包列表",
        description = "List all installed packages (including system apps) with optional keyword filter; returns package name and app label.",
        parameters = toolSchema {
            put("query", stringParam("Optional keyword to filter by package name or app label."))
            put("include_system", boolParam("Whether to include system apps; default false."))
            put("limit", intParam("Max items to return, default 80, max 200."))
        },
        capability = DeviceCapability.APPS,
        group = "apps",
    ) { params ->
        val query = params.stringArg("query")?.trim().orEmpty()
        val includeSystem = params.boolArg("include_system") ?: false
        val limit = (params.intArg("limit") ?: 80).coerceIn(1, 200)
        val rows = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val packages = runCatching { pm.getInstalledPackages(0) }.getOrDefault(emptyList())
            packages.asSequence()
                .filter { info ->
                    val app = info.applicationInfo ?: return@filter false
                    includeSystem || (app.flags and ApplicationInfo.FLAG_SYSTEM == 0)
                }
                .map { info ->
                    val app = info.applicationInfo
                    val label = if (app != null) {
                        runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(info.packageName)
                    } else {
                        info.packageName
                    }
                    "$label | ${info.packageName}"
                }
                .filter { query.isBlank() || it.contains(query, ignoreCase = true) }
                .sorted()
                .toList()
        }
        if (rows.isEmpty()) return@tool okResult(if (query.isBlank()) "没有找到已安装应用" else "没有匹配 \"$query\" 的已安装应用")
        val shown = rows.take(limit)
        okResult(
            buildString {
                appendLine("共 ${rows.size} 个已安装应用${if (includeSystem) "（含系统应用）" else "（不含系统应用）"}${if (query.isNotBlank()) "，筛选：$query" else ""}，显示 ${shown.size} 个：")
                append(shown.joinToString("\n"))
                if (rows.size > shown.size) append("\n…（其余 ${rows.size - shown.size} 个已省略，可用 query 缩小范围）")
            },
        )
    }

    private fun appPermissions(): DeviceTool = env.tool(
        name = "get_app_permissions",
        label = "应用权限",
        description = "List permissions requested and granted for an installed app by package name.",
        parameters = toolSchema(required = listOf("package")) {
            put("package", stringParam("Package name, e.g. com.tencent.mm."))
        },
        capability = DeviceCapability.APPS,
        group = "apps",
    ) { params ->
        val pkg = params.stringArg("package")?.trim().orEmpty()
        if (pkg.isEmpty()) return@tool errorResult("缺少 package 参数")
        runCatching {
            val info: PackageInfo = context.packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
            val requested = info.requestedPermissions.orEmpty()
            val flags = info.requestedPermissionsFlags ?: IntArray(0)
            if (requested.isEmpty()) return@runCatching okResult("$pkg 没有声明任何权限")
            val granted = ArrayList<String>()
            val denied = ArrayList<String>()
            requested.forEachIndexed { index, permission ->
                val flag = flags.getOrNull(index) ?: 0
                if (flag and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0) granted += permission else denied += permission
            }
            okResult(
                buildString {
                    appendLine("$pkg 共申请 ${requested.size} 项权限：已授予 ${granted.size} 项")
                    appendLine("【已授予】")
                    if (granted.isEmpty()) appendLine("（无）") else granted.forEach { appendLine("- ${shortPermission(it)}") }
                    appendLine("【未授予】")
                    if (denied.isEmpty()) append("（无）") else denied.forEach { appendLine("- ${shortPermission(it)}") }
                },
            )
        }.getOrElse { errorResult("未找到应用 $pkg（或无法读取权限）：${it.message}") }
    }

    private fun shortPermission(permission: String): String = permission.substringAfterLast('.')

    private fun openAppSettings(): DeviceTool = env.tool(
        name = "open_app_settings",
        label = "应用设置页",
        description = "Open the system app details/settings page for a package name (to manage its permissions, battery, storage).",
        parameters = toolSchema(required = listOf("package")) {
            put("package", stringParam("Package name, e.g. com.tencent.mm."))
        },
        capability = DeviceCapability.INTENTS,
        group = "apps",
        sensitive = true,
    ) { params ->
        val pkg = params.stringArg("package")?.trim().orEmpty()
        if (pkg.isEmpty()) return@tool errorResult("缺少 package 参数（包名）")
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (ok) {
            InputTarget.noteMain()
            okResult("已打开 $pkg 的应用设置页")
        } else errorResult("无法打开 $pkg 的应用设置页：应用可能未安装或在当前用户下不可用")
    }
}