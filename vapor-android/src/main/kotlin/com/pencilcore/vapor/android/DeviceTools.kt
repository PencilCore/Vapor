// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 第一批真实设备工具（11 个）。每个工具声明自己依赖的 [DeviceCapability]；
 * 可授权能力即使当前未开启也会注册，执行时给出引导。
 */
class DeviceTools(
    private val context: Context,
    private val gate: CapabilityGate = CapabilityGate(context),
) {
    private val env = ToolEnv(context, gate)

    /** 聊天模式专用的精简版内置浏览器工具（描述更短、结果截断）：由编排层在 chatOnly 时优先下发。 */
    val chatModeBrowserTool: DeviceTool by lazy { BrowserTools(env).chatModeTool() }

    fun all(): List<DeviceTool> = buildList {
        add(batteryStatus())
        add(networkStatus())
        add(storageStatus())
        add(clipboardRead())
        add(clipboardWrite())
        add(listApps())
        add(openApp())
        add(openUrl())
        add(runCommand())
        add(readScreen())
        add(rootCommand())
        addAll(SystemTools(env).all())
        addAll(SystemSettingsTools(env).all())
        addAll(AppTools(env).all())
        addAll(ActionsTools(env).all())
        addAll(ReminderTools(env).all())
        addAll(MediaTools(env).all())
        addAll(NetworkTools(env).all())
        addAll(PersonalTools(env).all())
        addAll(AccessibilityTools(env).all())
        addAll(ForegroundTools(env).all())
        addAll(ScreenshotTools(env).all())
        addAll(BrowserTools(env).all())
        addAll(TerminalTools(env).all())
        // 后台虚拟屏需要 Android 14（API 34）：更低版本不注册 display 工具（少 1 个工具，模型不会去调必然失败的能力），
        // 手机操作统一走 foreground 主屏。
        if (LowSdkPolicy.supportsVirtualDisplay) addAll(VirtualDisplayTools(env).all())
        addAll(PrivilegedTools(env).all())
        addAll(AppAdminTools(env).all())
        addAll(FileShellTools(env).all())
        addAll(ExtraTools(env).all())
    }

    // ---- 系统状态 ----

    private fun batteryStatus(): DeviceTool = env.tool(
        name = "get_battery_status",
        label = "电池状态",
        description = "Read the device battery level, charging state, temperature and voltage.",
        parameters = objectSchema(),
        capability = DeviceCapability.BATTERY,
        group = "device",
        exposure = ToolExposure.DIRECT,
    ) { _ ->
        if (!gate.isAvailable(DeviceCapability.BATTERY)) return@tool errorResult("电池管理服务不可用")
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val intent = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(null, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(null, filter)
            }
        }.getOrNull()
        val manager = context.getSystemService(BatteryManager::class.java)
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = when {
            level >= 0 && scale > 0 -> level * 100 / scale
            else -> manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } ?: -1
        }
        val statusValue = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val statusText = when (statusValue) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "充电中"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "放电中"
            BatteryManager.BATTERY_STATUS_FULL -> "已充满"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "未充电"
            else -> if (manager?.isCharging == true) "充电中" else "未知"
        }
        val temperature = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }
        val voltage = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }
        val lines = buildList {
            add("电量：${if (percent >= 0) "$percent%" else "未知"}")
            add("状态：$statusText")
            if (temperature != null) add(String.format(Locale.ROOT, "温度：%.1f ℃", temperature / 10.0))
            if (voltage != null) add("电压：${voltage} mV")
            add("充电方式：${chargeType(intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0)}")
        }
        okResult(lines.joinToString("\n"))
    }

    private fun chargeType(plugged: Int): String = when {
        plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "交流电源"
        plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "USB"
        plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "无线充电"
        else -> "未接入电源"
    }

    private fun networkStatus(): DeviceTool = env.tool(
        name = "get_network_status",
        label = "网络状态",
        description = "Read the current network connection type (Wi-Fi / cellular / Ethernet) and whether it has internet access.",
        parameters = objectSchema(),
        capability = DeviceCapability.NETWORK,
        group = "device",
        exposure = ToolExposure.DIRECT,
    ) { _ ->
        val status = gate.status(DeviceCapability.NETWORK)
        if (!status.available) return@tool errorResult(status.detail)
        val cm = context.getSystemService(ConnectivityManager::class.java)
            ?: return@tool errorResult("网络管理服务不可用")
        val network = cm.activeNetwork ?: return@tool okResult("当前没有可用网络连接")
        val caps = cm.getNetworkCapabilities(network) ?: return@tool okResult("当前没有可用网络连接")
        val transports = buildList {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("Wi-Fi")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("蜂窝网络")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("以太网")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("蓝牙共享")
        }.ifEmpty { listOf("其他") }
        val internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val link = cm.getLinkProperties(network)
        val lines = buildList {
            add("连接类型：${transports.joinToString(" + ")}${if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) "（底层为其他网络）" else ""}")
            add("可访问互联网：${if (internet) "是" else "否"}；已验证联网：${if (validated) "是" else "否"}")
            link?.interfaceName?.let { add("接口：$it") }
            val addresses = link?.linkAddresses?.mapNotNull { it.address?.hostAddress }?.filter { !it.contains(':') }.orEmpty()
            if (addresses.isNotEmpty()) add("本机 IPv4：${addresses.joinToString(", ")}")
            caps.linkDownstreamBandwidthKbps.takeIf { it > 0 }?.let { add("下行带宽估计：$it kbps") }
        }
        okResult(lines.joinToString("\n"))
    }

    private fun storageStatus(): DeviceTool = env.tool(
        name = "get_storage_status",
        label = "存储状态",
        description = "Read the internal storage capacity, used space and free space.",
        parameters = objectSchema(),
        capability = DeviceCapability.STORAGE,
        group = "device",
    ) { _ ->
        val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
            ?: return@tool errorResult("无法读取存储统计信息")
        val total = stat.totalBytes
        val available = stat.availableBytes
        val used = (total - available).coerceAtLeast(0)
        val percent = if (total > 0) used * 100 / total else 0
        okResult(
            buildString {
                appendLine("存储路径：${Environment.getDataDirectory().path}")
                appendLine("总容量：${DeviceLogic.formatBytes(total)}")
                appendLine("已使用：${DeviceLogic.formatBytes(used)}（$percent%）")
                append("可用空间：${DeviceLogic.formatBytes(available)}")
            },
        )
    }

    // ---- 剪贴板 ----

    private fun clipboardRead(): DeviceTool = env.tool(
        name = "clipboard_read",
        label = "读取剪贴板",
        description = "Read the current text content of the system clipboard. Requires user approval because the clipboard may contain private text.",
        parameters = objectSchema(),
        capability = DeviceCapability.CLIPBOARD,
        group = "device",
        sensitive = true,
    ) { _ ->
        val manager = context.getSystemService(ClipboardManager::class.java)
            ?: return@tool errorResult("剪贴板服务不可用")
        val clip = runCatching { manager.primaryClip }.getOrNull()
        if (clip == null || clip.itemCount == 0) return@tool okResult("剪贴板为空")
        val parts = (0 until clip.itemCount).mapNotNull { index ->
            runCatching { clip.getItemAt(index).coerceToText(context)?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        if (parts.isEmpty()) return@tool okResult("剪贴板里没有可读取的文本")
        okResult(DeviceLogic.truncate(parts.joinToString("\n"), 4000))
    }

    private fun clipboardWrite(): DeviceTool = env.tool(
        name = "clipboard_write",
        label = "写入剪贴板",
        description = "Copy the given text to the system clipboard.",
        parameters = toolSchema(required = listOf("text")) {
            put("text", stringParam("Text to copy to the clipboard."))
        },
        capability = DeviceCapability.CLIPBOARD,
        group = "device",
    ) { params ->
        val text = params.stringArg("text")
        if (text.isNullOrEmpty()) return@tool errorResult("缺少要写入剪贴板的 text 参数")
        val manager = context.getSystemService(ClipboardManager::class.java)
            ?: return@tool errorResult("剪贴板服务不可用")
        val ok = runCatching {
            manager.setPrimaryClip(ClipData.newPlainText("Vapor", text))
            true
        }.getOrDefault(false)
        if (ok) okResult("已写入剪贴板（${text.length} 字）") else errorResult("写入剪贴板失败")
    }

    // ---- 应用 ----

    private fun listApps(): DeviceTool = env.tool(
        name = "list_apps",
        label = "搜索应用",
        description = "Search launchable apps installed on the device by keyword. Matches app name, pinyin full/initials (exampleapp, ea) and package name, ranked by relevance. " +
            "ALWAYS pass query with the app name or keyword (e.g. query=\"ExampleApp\", \"exampleapp\", \"com.example.app\"); " +
            "never call without a keyword or list all apps just to check whether an app is installed. " +
            "To list every installed app only when the user explicitly asks for all apps, use list_packages. " +
            "Before opening a third-party app whose package name you do not know, search here and verify the app label and full package name: one publisher may have several apps " +
            "(for example main app, lite edition, companion app); never guess a package from a short name and pass the exact package from the result to open_app." +
            "",
        parameters = toolSchema(required = listOf("query")) {
            put("query", stringParam("App name, pinyin, initials or package keyword, e.g. ExampleApp / exampleapp / com.example.app."))
        },
        capability = DeviceCapability.APPS,
        group = "apps",
    ) { params ->
        val query = params.stringArg("query")?.trim().orEmpty()
        if (query.isEmpty()) {
            return@tool errorResult(
                "缺少 query 参数：请传入应用名或包名关键词（如 \"ExampleApp\"、\"com.example.app\"）直接搜索；" +
                    "不要无参调用 list_apps，只有用户明确要求列出全部应用时才用 list_packages。",
            )
        }
        val apps = withContext(Dispatchers.IO) {
            AppResolver.search(context, query)
                .map { (pkg, label) -> "$label | $pkg" }
        }
        if (apps.isEmpty()) {
            return@tool okResult("没有匹配 \"$query\" 的可启动应用。可以换应用名、拼音/首字母或包名关键词再搜（如 ExampleApp、exampleapp、com.example.app）。")
        }
        val shown = apps.take(MAX_APP_LIST)
        okResult(
            buildString {
                appendLine("共 ${apps.size} 个匹配 \"$query\" 的可启动应用，按相关度排序，显示前 ${shown.size} 个：")
                append(shown.joinToString("\n"))
            },
        )
    }

    private fun openApp(): DeviceTool = env.tool(
        name = "open_app",
        label = "打开应用",
        description = "Legacy entry: launch an app to the real main-screen foreground by full package name (or a uniquely matching app name). Leaves the current screen and may require approval. " +
            "If you do not know the full package name, search with list_apps(query=<app name>) and verify first (one brand may have several apps); ambiguous short names are rejected with candidates. " +
            "Follow the \"Phone operating rules\" in the system prompt: in virtual/auto screen tendency display is the usual way and foreground(action=\"open_app\") is only for when the user explicitly asks for the main screen or display is unavailable; when screen tendency is foreground, use foreground instead of this legacy tool.",
        parameters = toolSchema(required = listOf("target")) {
            put("target", stringParam("Full package name (verify with list_apps first, e.g. tv.danmaku.bili) or a uniquely matching app name."))
        },
        capability = DeviceCapability.LAUNCH,
        group = "apps",
        sensitive = true,
    ) { params ->
        val target = params.stringArg("target")?.trim().orEmpty()
        if (target.isEmpty()) return@tool errorResult("缺少 target 参数（应用完整包名或唯一匹配的应用名）")
        if (!gate.isAvailable(DeviceCapability.LAUNCH)) {
            return@tool errorResult(gate.status(DeviceCapability.LAUNCH).detail)
        }
        val (pkg, label) = when (val lookup = withContext(Dispatchers.IO) { AppResolver.lookup(context, target) }) {
            is AppResolver.Lookup.Found -> lookup.pkg to lookup.label
            is AppResolver.Lookup.Ambiguous -> return@tool errorResult(AppResolver.ambiguousMessage(target, lookup))
            AppResolver.Lookup.NotFound -> return@tool errorResult(
                "没有找到应用：$target。请先调用 list_apps(query=\"$target\") 搜索完整包名，不要直接猜包名；再用返回的完整包名调用 open_app。",
            )
        }
        val launch = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return@tool errorResult("应用 $label（$pkg）没有可启动的入口")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        var launched = runCatching {
            context.startActivity(launch)
            true
        }.getOrElse { false }
        if (launched) runCatching { ForegroundOverlayBus.activate(pkg, label, "打开应用") }
        val component = launch.component?.flattenToString()
        var rootNote = ""
        // 系统可能静默拦截后台启动（startActivity 不抛异常但应用没到前台）：确认不到前台就用 root am start 兜底。
        val canCheckFg = VaporAccessibilityService.isEnabled(context) && VaporAccessibilityService.isConnected()
        if (launched && canCheckFg) {
            var fg = runCatching { VaporAccessibilityService.foregroundPackage() }.getOrNull()
            val deadline = System.currentTimeMillis() + 700
            while (fg != pkg && System.currentTimeMillis() < deadline) {
                delay(100)
                fg = runCatching { VaporAccessibilityService.foregroundPackage() }.getOrNull()
            }
            if (fg != pkg && component != null) {
                val rootOk = runCatching {
                    val r = RootAccess.run("/system/bin/am start --user current --display 0 -n $component")
                    !r.timedOut && r.exitCode == 0 && !r.output.contains("Error:") && !r.output.contains("Exception")
                }.getOrDefault(false)
                if (rootOk) rootNote = "（通过 root am start 提到前台）"
            }
        } else if (!launched && component != null) {
            val rootOk = runCatching {
                val r = RootAccess.run("/system/bin/am start --user current --display 0 -n $component")
                !r.timedOut && r.exitCode == 0 && !r.output.contains("Error:") && !r.output.contains("Exception")
            }.getOrDefault(false)
            if (rootOk) {
                launched = true
                rootNote = "（通过 root am start 提到前台）"
            }
        }
        if (launched) {
            InputTarget.noteMain()
            // 传统 open_app 同样把应用真正拉到真实主屏前台：同步点亮 Vapor 悬浮球与屏幕边缘流光。
            runCatching { ForegroundOverlayBus.activate(pkg, label, "打开应用") }
            okResult("已打开：$label（$pkg）$rootNote")
        } else errorResult("启动 $label 失败（系统可能限制了后台启动）")
    }

    private fun openUrl(): DeviceTool = env.tool(
        name = "open_url",
        label = "打开链接",
        description = "Open an http/https URL in the device browser. Requires user approval because it leaves the current app.",
        parameters = toolSchema(required = listOf("url")) {
            put("url", stringParam("The http or https URL to open."))
        },
        capability = DeviceCapability.LAUNCH,
        group = "apps",
        sensitive = true,
    ) { params ->
        val url = params.stringArg("url")?.trim().orEmpty()
        if (!DeviceLogic.isWebUrl(url)) return@tool errorResult("只支持打开 http / https 链接，收到：$url")
        if (!gate.isAvailable(DeviceCapability.LAUNCH)) {
            return@tool errorResult(gate.status(DeviceCapability.LAUNCH).detail)
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            return@tool errorResult("没有可以打开该链接的应用")
        } catch (e: SecurityException) {
            return@tool errorResult("系统拒绝打开链接：${e.message ?: "权限不足"}")
        }
        InputTarget.noteMain()
        val browserPkg = runCatching { intent.resolveActivity(context.packageManager)?.packageName }.getOrNull()
        val browserLabel = browserPkg?.let { p ->
            runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString()
            }.getOrNull()
        }
        runCatching { ForegroundOverlayBus.activate(browserPkg, browserLabel, "打开链接") }
        okResult("已在浏览器打开：$url")
    }

    // ---- 只读命令 ----

    private fun runCommand(): DeviceTool = env.tool(
        name = "run_command",
        label = "执行命令",
        description = "Run a single read-only shell command from a fixed whitelist (${DeviceLogic.shellWhitelist.sorted().joinToString(", ")}). " +
            "No pipes, redirection or chaining. Requires user approval.",
        parameters = toolSchema(required = listOf("command")) {
            put("command", stringParam("Whitelisted command with optional simple arguments, e.g. getprop ro.product.model"))
        },
        capability = DeviceCapability.SHELL,
        group = "shell",
        sensitive = true,
    ) { params ->
        val command = params.stringArg("command")?.trim().orEmpty()
        val invalid = DeviceLogic.validateShellCommand(command)
        if (invalid != null) return@tool errorResult(invalid)
        if (!gate.isAvailable(DeviceCapability.SHELL)) {
            return@tool errorResult(gate.status(DeviceCapability.SHELL).detail)
        }
        val execution = withContext(Dispatchers.IO) { executeShell(command) }
        if (execution.timedOut) return@tool errorResult("命令执行超时（5 秒）：$command")
        val output = execution.output.trim()
        val summary = if (output.isEmpty()) {
            if (execution.exitCode == 0) "命令已执行，无输出" else "命令退出码 ${execution.exitCode}，无输出"
        } else {
            DeviceLogic.truncate(output, MAX_COMMAND_OUTPUT)
        }
        if (execution.exitCode != 0 && output.isEmpty()) errorResult(summary) else okResult(summary)
    }

    private data class ShellResult(val output: String, val exitCode: Int, val timedOut: Boolean)

    private fun executeShell(command: String): ShellResult {
        return runCatching {
            val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
            val finished = process.waitFor(5, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return@runCatching ShellResult("", -1, timedOut = true)
            }
            val output = process.inputStream.bufferedReader().use { reader ->
                DeviceLogic.truncate(reader.readText(), MAX_COMMAND_OUTPUT * 2)
            }
            ShellResult(output, process.exitValue(), timedOut = false)
        }.getOrElse { error ->
            ShellResult("执行失败：${error.message ?: error}", 1, timedOut = false)
        }
    }

    // ---- 无障碍读屏（无障碍级） ----

    private fun readScreen(): DeviceTool = env.tool(
        name = "read_screen",
        label = "屏幕读取",
        description = "Read the text and clickable items on the current screen through the enabled accessibility service. Returns screen text / UI tree (never an image) — this is what to use to look at or verify the screen instead of screenshot, especially for text-only models. Requires user approval.",
        parameters = objectSchema(),
        capability = DeviceCapability.ACCESSIBILITY_SCREEN,
        group = "accessibility",
        sensitive = true,
        tier = PermissionTier.ACCESSIBILITY,
        grantable = true,
    ) { _ ->
        if (!VaporAccessibilityService.isEnabled(context)) {
            return@tool errorResult("无障碍服务未开启：请到权限中心或 系统设置 → 无障碍 → Vapor 屏幕读取 中开启")
        }
        // 系统小帮手浮层显示时：浮层是 Vapor 自己的顶层 Activity，无障碍窗口列表里只剩它自己，
        // 底下用户原本的应用窗口已经拿不到；改读唤起小帮手那一刻抓到的原屏幕界面树快照，
        // 不再把浮层临时藏起来再读（藏/显一次会让小帮手页面在屏幕上闪一下）。
        // 省电：read_screen 不是前台工具链（不会激活前台总线），读屏前临时把无障碍订阅升到完整档。
        VaporAccessibilityService.holdRich("read_screen")
        val dump = try {
            val snapshot = if (OverlayOcclusion.isRegistered) OverlayOcclusion.underlyingTreeSnapshot() else null
            if (snapshot != null) {
                snapshot.text
            } else {
                withContext(Dispatchers.Main) { VaporAccessibilityService.currentDump() }
            }
        } finally {
            VaporAccessibilityService.releaseRich("read_screen")
        }
        when {
            dump == null -> errorResult("无障碍服务已开启但尚未连接，请到权限中心重新开关一次服务")
            dump.isBlank() -> okResult("当前窗口没有可读的文字或控件")
            else -> okResult(DeviceLogic.truncate(dump, MAX_SCREEN_OUTPUT))
        }
    }

    // ---- Root 命令（Root 级） ----

    private fun rootCommand(): DeviceTool = env.tool(
        name = "root_command",
        label = "Root 命令",
        description = "Run a shell command with root privileges via su. Requires Root authorization; whether a confirmation dialog appears depends on the active approval mode template (no-confirmation mode can run root commands directly). Destructive commands are rejected, and commands matching the active template's command blacklist are rejected unless the command matches the user's command whitelist (whitelisted commands skip both the blacklist and confirmation). On a non-rooted device it returns an error.",
        parameters = toolSchema(required = listOf("command")) {
            put("command", stringParam("Shell command to execute as root, e.g. id or getprop ro.build.type"))
        },
        capability = DeviceCapability.ROOT_SHELL,
        group = "root",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        val command = params.stringArg("command")?.trim().orEmpty()
        if (command.isEmpty()) return@tool errorResult("缺少 command 参数")
        // 与 shell 工具共用同一份硬性黑名单：Root 权限下更不能跳过（root_command 不经过 ShellRunner.exec）。
        ShellPolicy.screen(command)?.let { return@tool errorResult(it) }
        val state = if (RootAccess.cachedState() == RootState.GRANTED) RootState.GRANTED else RootAccess.check()
        when (state) {
            RootState.UNKNOWN, RootState.UNAVAILABLE -> return@tool errorResult("设备未 Root 或系统里没有 su，无法执行 Root 命令")
            RootState.TIMEOUT -> return@tool errorResult("等待 Root 授权超时：请在 su 弹窗中允许 Vapor，然后重试")
            RootState.DENIED -> return@tool errorResult("未获得 Root 授权：请在 su 弹窗中允许 Vapor，或到权限中心重新检测")
            RootState.GRANTED -> Unit
        }
        val outcome = RootAccess.run(command)
        val text = outputText(outcome)
        when {
            outcome.timedOut -> errorResult("Root 命令执行超时：$command")
            outcome.error != null -> errorResult("Root 命令启动失败：${outcome.error}")
            text.isEmpty() -> okResult("Root 命令已执行（退出码 ${outcome.exitCode}），无输出")
            else -> okResult(DeviceLogic.truncate(text, MAX_COMMAND_OUTPUT))
        }
    }

    private fun outputText(outcome: RootResult): String =
        DeviceLogic.stripAnsi(outcome.output).trim()

    private companion object {
        const val MAX_APP_LIST = 40
        const val MAX_COMMAND_OUTPUT = 4000
        const val MAX_SCREEN_OUTPUT = 6000
    }
}