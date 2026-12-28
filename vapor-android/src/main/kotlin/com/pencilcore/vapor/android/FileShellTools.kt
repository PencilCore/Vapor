// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 文件与录屏类工具（4 个，Shizuku/Root）：列目录、按文件名搜索、读取文本文件、录屏。
 * 以 Shizuku shell(uid 2000) 身份访问共享存储（/sdcard 下有较宽读权限）。
 */
internal class FileShellTools(private val env: ToolEnv) {
    private val context = env.context
    private val gate = env.gate

    fun all(): List<DeviceTool> = listOf(
        fileList(),
        fileSearch(),
        fileRead(),
        screenRecord(),
    )

    private fun capabilityError(): String = gate.status(DeviceCapability.SHELL_PRIVILEGED).detail

    private fun checkPath(raw: String?): String? {
        val path = raw?.trim().orEmpty()
        if (path.isEmpty()) return null
        if (!path.startsWith("/")) return "路径必须是绝对路径（例如 /sdcard/Download）"
        if (path.contains("..")) return "路径不能包含 .."
        return null
    }

    private fun fileList(): DeviceTool = env.tool(
        name = "file_list",
        label = "列目录",
        description = "List files and folders in a directory on the device (ls -la via Shizuku/Root), e.g. /sdcard/Download or /sdcard/Pictures.",
        parameters = toolSchema {
            put("path", stringParam("Absolute directory path, default /sdcard"))
            put("limit", intParam("Max entries to return, default 50, max 200"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "shell",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val path = params.stringArg("path")?.trim()?.ifEmpty { "/sdcard" } ?: "/sdcard"
        checkPath(path)?.let { return@tool errorResult(it) }
        val limit = (params.intArg("limit") ?: 50).coerceIn(1, 200)
        val outcome = ShellRunner.exec(context, "ls -la ${DeviceLogic.shellQuote(path)} 2>&1 | head -n $limit", timeoutMs = 12_000L)
        outcome.error?.let { return@tool errorResult(it) }
        val text = outcome.text
        if (text.contains("No such file or directory") || text.contains("Permission denied") || text.contains("Not a directory")) {
            return@tool errorResult("读取目录失败：${DeviceLogic.truncate(text, 500)}")
        }
        if (text.isEmpty()) return@tool errorResult("目录为空或不可访问：$path")
        okResult("$path（最多 $limit 项）：\n${DeviceLogic.truncate(text, 4000)}")
    }

    private fun fileSearch(): DeviceTool = env.tool(
        name = "file_search",
        label = "搜索文件",
        description = "Search files by name keyword recursively under a directory (find -iname via Shizuku/Root), e.g. name=report under /sdcard.",
        parameters = toolSchema(required = listOf("name")) {
            put("name", stringParam("File name keyword or pattern, e.g. pdf, photo, report"))
            put("path", stringParam("Absolute directory to search, default /sdcard"))
            put("limit", intParam("Max results, default 30, max 100"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "shell",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val name = params.stringArg("name")?.trim().orEmpty()
        if (name.isEmpty()) return@tool errorResult("缺少 name 参数（文件名关键词）")
        val path = params.stringArg("path")?.trim()?.ifEmpty { "/sdcard" } ?: "/sdcard"
        checkPath(path)?.let { return@tool errorResult(it) }
        val limit = (params.intArg("limit") ?: 30).coerceIn(1, 100)
        val pattern = if (name.contains('*') || name.contains('?')) name else "*$name*"
        val cmd = "find ${DeviceLogic.shellQuote(path)} -iname ${DeviceLogic.shellQuote(pattern)} -type f 2>/dev/null | head -n $limit"
        val outcome = ShellRunner.exec(context, cmd, timeoutMs = 25_000L)
        outcome.error?.let { return@tool errorResult(it) }
        if (outcome.timedOut) return@tool errorResult("搜索超时（范围太大），请缩小 path 或换个更具体的关键词")
        val text = outcome.text
        if (text.isEmpty()) return@tool okResult("在 $path 下没有找到文件名包含「$name」的文件")
        okResult("在 $path 下找到（最多 $limit 条）：\n${DeviceLogic.truncate(text, 4000)}")
    }

    private fun fileRead(): DeviceTool = env.tool(
        name = "file_read",
        label = "读取文本文件",
        description = "Read the first N lines of a text file on the device (head via Shizuku/Root), e.g. /sdcard/notes.txt.",
        parameters = toolSchema(required = listOf("path")) {
            put("path", stringParam("Absolute file path, e.g. /sdcard/Download/notes.txt"))
            put("lines", intParam("How many lines to read, default 50, max 500"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "shell",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val path = params.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty()) return@tool errorResult("缺少 path 参数")
        checkPath(path)?.let { return@tool errorResult(it) }
        val lines = (params.intArg("lines") ?: 50).coerceIn(1, 500)
        val outcome = ShellRunner.exec(context, "head -n $lines ${DeviceLogic.shellQuote(path)} 2>&1", timeoutMs = 12_000L)
        outcome.error?.let { return@tool errorResult(it) }
        val text = outcome.text
        if (text.contains("No such file") || text.contains("Permission denied") || text.contains("Is a directory")) {
            return@tool errorResult("读取失败：${DeviceLogic.truncate(text, 400)}")
        }
        okResult("$path（前 $lines 行）：\n${DeviceLogic.truncate(text.ifEmpty { "（空文件）" }, 4000)}")
    }

    private fun screenRecord(): DeviceTool = env.tool(
        name = "screen_record",
        label = "录屏",
        description = "Record the screen for N seconds and save an MP4 to /sdcard/Download (screenrecord via Shizuku/Root; max 60 s).",
        parameters = toolSchema {
            put("duration", intParam("Seconds to record, 2..60, default 10"))
        },
        capability = DeviceCapability.SHELL_PRIVILEGED,
        group = "system",
        sensitive = true,
        tier = PermissionTier.ROOT,
        grantable = true,
    ) { params ->
        if (!gate.isAvailable(DeviceCapability.SHELL_PRIVILEGED)) return@tool errorResult(capabilityError())
        val seconds = (params.intArg("duration") ?: 10).coerceIn(2, 60)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val path = "/sdcard/Download/vapor_record_$stamp.mp4"
        val outcome = ShellRunner.exec(context, "screenrecord --time-limit $seconds ${DeviceLogic.shellQuote(path)} 2>&1", timeoutMs = seconds * 1000L + 10_000L)
        outcome.error?.let { return@tool errorResult(it) }
        if (outcome.timedOut) return@tool errorResult("录屏超时（${seconds}s + 10s 余量）：${DeviceLogic.truncate(outcome.text, 400)}")
        // screenrecord 正常结束时可能无输出；用 ls 确认文件存在与大小
        val check = ShellRunner.exec(context, "ls -la ${DeviceLogic.shellQuote(path)} 2>&1", timeoutMs = 8_000L)
        val listed = check.text
        if (outcome.exitCode == 0 && !listed.contains("No such file") && listed.isNotBlank()) {
            okResult("录屏完成（${seconds} 秒）：$path\n$listed")
        } else {
            errorResult("录屏失败（退出码 ${outcome.exitCode}）：${DeviceLogic.truncate(outcome.text.ifEmpty { listed.ifEmpty { "无输出" } }, 500)}")
        }
    }
}