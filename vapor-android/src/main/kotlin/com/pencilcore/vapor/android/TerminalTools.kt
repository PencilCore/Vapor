// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ToolExecutionMode
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement

/** 终端一次命令执行的结果；由 [TerminalTools] 格式化为模型可读文本。 */
data class TerminalExecOutcome(
    /** exited（正常结束）/ failed（非零退出码）/ timed_out / error（未执行或参数错误）。 */
    val status: String,
    val exitCode: Int? = null,
    val cwd: String? = null,
    val sessionId: String? = null,
    val stdout: String = "",
    val stderr: String = "",
    val truncated: Boolean = false,
    val message: String = "",
    /** 实际执行环境：android（/system/bin/sh，应用身份）/ linux（Ubuntu 沙盒，proot）。 */
    val env: String? = null,
)

/** 一个持久终端会话的概要信息。 */
data class TerminalSessionInfo(
    val id: String,
    val cwd: String,
    val createdAt: Long,
    val lastActiveAt: Long,
)

/**
 * 终端驱动接口：由 app 层的工作台终端工作区实现，[TerminalTools] 的 `terminal` 工具经由它执行命令。
 * 命令在会话专属的工作目录（应用私有 files/terminal 下）以 app 用户身份运行 /system/bin/sh。
 */
interface TerminalDriver {
    val available: Boolean

    /** 执行命令：sessionId 为 null 时一次性执行，否则在该持久会话中执行（保留 cwd 与环境变量）。 */
    suspend fun exec(
        command: String,
        sessionId: String? = null,
        cwd: String? = null,
        timeoutMs: Long = 30_000L,
        mergeStderr: Boolean = false,
    ): TerminalExecOutcome

    /** 新建一个持久会话（可选工作目录），返回带 session_id 的结果。 */
    suspend fun openSession(cwd: String? = null): TerminalExecOutcome

    /** 关闭并终止一个持久会话。 */
    suspend fun closeSession(sessionId: String): Boolean

    /** 列出当前存活的持久会话。 */
    suspend fun listSessions(): List<TerminalSessionInfo>
}

/**
 * 全局注册点：ChatViewModel 创建时把工作台终端驱动注册进来，销毁时清空。
 * 与 [BuiltinBrowser] 一致：按会话解析驱动（[driverResolver]），取不到时退回 [driver]。
 */
object BuiltinTerminal {
    const val ENV_ANDROID = "android"
    const val ENV_LINUX = "linux"

    @Volatile
    var driver: TerminalDriver? = null

    /** 按会话 id 解析该会话专属的终端驱动；未设置时退回 [driver]。 */
    @Volatile
    var driverResolver: ((String) -> TerminalDriver?)? = null

    /** Linux 沙盒（Ubuntu proot）终端驱动；未安装 / 未就绪时为 null。 */
    @Volatile
    var linuxDriver: TerminalDriver? = null

    /** 按会话 id 解析 Linux 沙盒终端驱动；未设置时退回 [linuxDriver]。 */
    @Volatile
    var linuxDriverResolver: ((String) -> TerminalDriver?)? = null

    /** 当前协程所属会话的驱动；不在任何会话上下文里（或解析不到）时用默认驱动。 */
    internal suspend fun resolve(env: String = ENV_ANDROID): TerminalDriver? {
        val sessionId = kotlin.coroutines.coroutineContext[com.pencilcore.vapor.core.ConversationScope]?.conversationId
        if (env == ENV_LINUX) {
            val bound = sessionId?.let { linuxDriverResolver?.invoke(it) }
            return (bound ?: linuxDriver)?.takeIf { it.available }
        }
        val bound = sessionId?.let { driverResolver?.invoke(it) }
        return (bound ?: driver)?.takeIf { it.available }
    }
}

/**
 * 内置终端工具：AI 在会话专属的终端工作目录执行 shell 命令。
 * 支持一次性执行与持久会话（保留 cwd / export 的环境变量），带超时与输出截断。
 */
internal class TerminalTools(private val env: ToolEnv) {
    fun all(): List<DeviceTool> = listOf(terminalTool())

    private fun terminalTool(): DeviceTool = env.tool(
        name = "terminal",
        label = "终端",
        description = "Run shell commands in one of two clearly separated environments (choose with env; every result starts with an env: line showing which one actually ran). " +
            "env=android (default): Android /system/bin/sh in the session's private terminal working directory, running as the app user (uid u0_aXXX, NOT root). Use it for pipes, redirects, scripts, grep/find/sed/awk instead of run_command. It cannot read /sdcard without All-files access; for real root on Android use root_command (su), never terminal. " +
            "env=linux: Ubuntu Linux sandbox via proot (bash, apt, python3, node, git). Inside it id/whoami show uid=0 root, but that is a mapped FAKE root confined to the sandbox rootfs — it cannot read Android /data, /system or other apps; do not treat it as device root. Its filesystem is the sandbox's own (/, /root, /root/workspace, /home, /usr, /tmp), not Android paths like /sdcard or /data/data; Android paths do not exist there. Use env=linux for Linux tools/apt/pip/npm or when the task targets the Linux sandbox; use env=android for Android device files and system commands. Switching env does not change cwd/sessions: android sessions (term_…) and linux sessions (linux_…) are separate and a session_id only works in its own env. " +
            "action=exec (default): run command; without session_id each call is a fresh one-shot shell (no state kept), with session_id it runs in a persistent session (keeps cwd and exported environment variables); " +
            "action=open starts a persistent session (optional cwd) → session_id; action=close closes a session; action=list lists sessions. " +
            "Returns env, status, exit_code, cwd, stdout, stderr; long output is truncated. timeout_ms default 30000, max 180000; do not run interactive or stdin-waiting programs like vim/top. " +
            "android cwd: relative paths resolve inside the terminal working directory (/data/data/studio.unl.vapor/files/terminal/...) and missing relative dirs are created; absolute cwd must already exist; /sdcard needs All-files access (otherwise use the shell tool for /sdcard or omit cwd). " +
            "linux cwd: relative paths resolve inside /root/workspace and missing relative dirs are created; absolute cwd is a path inside the sandbox rootfs and must already exist. " +
            "IMPORTANT for /sdcard renames (env=android): shared storage is case-insensitive (FUSE), so a case-only rename such as mv Report.TXT Report.txt exits 0 but leaves the name unchanged; rename in two steps (mv Report.TXT tmp && mv tmp Report.txt).",
        parameters = toolSchema {
            put("env", stringParam("android (default) = Android /system/bin/sh as the app user (no root); linux = Ubuntu sandbox via proot (uid 0 inside is a mapped sandbox root, not device root)."))
            put("action", stringParam("exec (default) | open | close | list"))
            put("command", stringParam("exec: shell command to run"))
            put("session_id", stringParam("exec / close: persistent session id"))
            put("cwd", stringParam("Working directory for one-shot exec / open; android: relative resolves against the terminal working dir, absolute must exist; linux: relative resolves against /root/workspace, absolute is inside the sandbox rootfs; ignored for exec with session_id (cd inside the session instead)"))
            put("timeout_ms", intParam("Timeout in milliseconds (1000..180000, default 30000)"))
            put("merge_stderr", boolParam("Merge stderr into stdout, default false"))
        },
        capability = DeviceCapability.BUILTIN_TERMINAL,
        group = "shell",
        exposure = ToolExposure.DIRECT,
        sensitive = true,
        executionMode = ToolExecutionMode.SEQUENTIAL,
    ) { params ->
        handleTerminalToolCall(
            resolve = { BuiltinTerminal.resolve(BuiltinTerminal.ENV_ANDROID) },
            params = params,
            resolveLinux = { BuiltinTerminal.resolve(BuiltinTerminal.ENV_LINUX) },
        )
    }
}

/** `terminal` 工具的参数处理与结果格式化（与 [ToolEnv] 无关，便于单测）。 */
internal suspend fun handleTerminalToolCall(
    resolve: suspend () -> TerminalDriver?,
    params: JsonElement?,
    resolveLinux: (suspend () -> TerminalDriver?)? = null,
): AgentToolResult<Any?> {
    val envRaw = params.stringArg("env")?.trim()?.lowercase().orEmpty()
    val env = when (envRaw) {
        "", "android", "sh", "system", "android-sh", "android_sh" -> BuiltinTerminal.ENV_ANDROID
        "linux", "linux-sandbox", "linux_sandbox", "sandbox", "ubuntu", "proot" -> BuiltinTerminal.ENV_LINUX
        else -> return errorResult("env 仅支持 android / linux：$envRaw")
    }
    val driver = if (env == BuiltinTerminal.ENV_LINUX) {
        resolveLinux?.invoke()
            ?: return errorResult("Linux 沙盒尚未就绪：请先在 设置 → Linux 沙盒 完成安装并等待就绪，或改用 env=android")
    } else {
        resolve() ?: return errorResult("内置终端尚未就绪")
    }
    return when (val action = params.stringArg("action")?.trim()?.lowercase().orEmpty().ifEmpty { "exec" }) {
        "exec" -> {
            val command = params.stringArg("command")?.trim().orEmpty()
            if (command.isEmpty()) return errorResult("command 不能为空")
            val sessionId = params.stringArg("session_id")?.trim()?.takeIf { it.isNotEmpty() }
            val cwd = params.stringArg("cwd")?.trim()?.takeIf { it.isNotEmpty() }
            val timeout = (params.longArg("timeout_ms") ?: 30_000L).coerceIn(1_000L, 180_000L)
            val mergeStderr = params.boolArg("merge_stderr") ?: false
            runTerminal(env) { driver.exec(command, sessionId, cwd, timeout, mergeStderr) }
        }
        "open" -> {
            val cwd = params.stringArg("cwd")?.trim()?.takeIf { it.isNotEmpty() }
            runTerminal(env) { driver.openSession(cwd) }
        }
        "close" -> {
            val sessionId = params.stringArg("session_id")?.trim().orEmpty()
            if (sessionId.isEmpty()) return errorResult("关闭会话需要 session_id")
            try {
                val closed = driver.closeSession(sessionId)
                if (closed) {
                    okResult(envHeader(env) + "status: closed\nsession_id: $sessionId")
                } else {
                    errorResult("未找到 terminal session：$sessionId")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorResult("关闭终端会话失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
        "list" -> {
            try {
                val list = driver.listSessions()
                val text = buildString {
                    append("sessions: ").append(list.size)
                    list.forEach { info ->
                        append("\n- ").append(info.id)
                        append("  cwd=").append(info.cwd)
                        append("  created_at=").append(info.createdAt)
                        append("  last_active_at=").append(info.lastActiveAt)
                    }
                }
                okResult(envHeader(env) + text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorResult("列出终端会话失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
        else -> errorResult("action 仅支持 exec / open / close / list：$action")
    }
}

/** 非 exec 结果（closed / list）的 env 行：android 保持原有格式不变，linux 明确标出环境。 */
private fun envHeader(env: String): String =
    if (env == BuiltinTerminal.ENV_LINUX) "env: $env\n" else ""

private suspend fun runTerminal(env: String, block: suspend () -> TerminalExecOutcome): AgentToolResult<Any?> = try {
    val outcome = block()
    okResult(formatOutcome(if (outcome.env.isNullOrBlank()) outcome.copy(env = env) else outcome))
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    errorResult("终端操作失败：${e.message ?: e.javaClass.simpleName}")
}

private fun formatOutcome(outcome: TerminalExecOutcome): String = buildString {
    outcome.env?.takeIf { it.isNotBlank() }?.let { append("env: ").append(it).append('\n') }
    append("status: ").append(outcome.status).append('\n')
    if (outcome.exitCode != null) append("exit_code: ").append(outcome.exitCode).append('\n')
    outcome.sessionId?.takeIf { it.isNotBlank() }?.let { append("session_id: ").append(it).append('\n') }
    outcome.cwd?.takeIf { it.isNotBlank() }?.let { append("cwd: ").append(it).append('\n') }
    if (outcome.truncated) append("output_truncated: true\n")
    append("stdout:\n").append(outcome.stdout.ifEmpty { "(空)" })
    if (outcome.stderr.isNotEmpty()) {
        append("\nstderr:\n").append(outcome.stderr)
    }
    if (outcome.message.isNotBlank()) {
        append("\nnote: ").append(outcome.message)
    }
}