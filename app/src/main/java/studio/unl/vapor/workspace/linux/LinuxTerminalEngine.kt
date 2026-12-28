// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.linux

import com.pencilcore.vapor.android.ShellPolicy
import com.pencilcore.vapor.android.TerminalDriver
import com.pencilcore.vapor.android.TerminalExecOutcome
import com.pencilcore.vapor.android.TerminalSessionInfo
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import studio.unl.vapor.workspace.terminal.ByteArrayOutputCollector
import studio.unl.vapor.workspace.terminal.SessionStatusProtocol
import studio.unl.vapor.workspace.terminal.TerminalCommandLog
import studio.unl.vapor.workspace.terminal.shellQuote

/**
 * `terminal` 工具 env=linux 的驱动：在 Linux 沙盒（Ubuntu rootfs + proot）里以 guest 身份执行命令，
 * 与 Android 终端（[studio.unl.vapor.workspace.terminal.TerminalExecEngine]）完全分开：
 * - 工作目录是 guest 路径（默认 /root/workspace），不是 Android 路径；
 * - 每条结果都带 env="linux"，模型能据此确认自己落在沙盒而不是 Android 终端；
 * - 沙盒内 uid=0 只是 proot 的 UID 映射（假 root），碰不到 Android 的 /data、/system。
 *
 * 一次性执行（无 session_id）：`proot … /bin/bash -c <command>` 独立进程，超时 destroy（proot 带 --kill-on-exit 会带走 tracee）。
 * 持久会话（session_id）：`proot … /bin/bash` 常驻非交互 shell，经 [SessionStatusProtocol] 在 stdin 上往返命令、
 * 退出码与当前 PWD；cd / export 在会话内保留。会话 id 以 linux_ 开头，与 Android 的 term_ 会话互不通用。
 */
internal class LinuxTerminalEngine(
    private val rootfsProvider: () -> File,
    private val nativeLibraryDir: File,
    private val prootTmpDir: File,
    private val prepare: () -> Unit,
    private val isReady: () -> Boolean = { true },
    private val commandLog: TerminalCommandLog? = null,
    private val echoSink: ((String) -> Unit)? = null,
    /** 项目会话：返回项目文件夹，bind 到 /root/workspace 并把该目录作为默认工作目录（每个项目单独一个沙盒工作区）；null 时用 rootfs 默认目录。 */
    private val projectDirProvider: () -> File? = { null },
    /** 普通会话：全局共用的沙盒工作区目录，bind 到 /root/workspace；所有普通会话看到同一份文件。 */
    private val sessionWorkspaceProvider: () -> File? = { null },
) : TerminalDriver, AutoCloseable {

    private val closed = AtomicBoolean(false)
    private val sessions = LinkedHashMap<String, PersistentSession>()
    private val activeOneShots: MutableSet<Process> = Collections.synchronizedSet(HashSet<Process>())

    override val available: Boolean get() = !closed.get() && isReady()

    // ───────────────────────────── 生命周期 ─────────────────────────────

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val snapshot = synchronized(sessions) {
            sessions.values.toList().also { sessions.clear() }
        }
        snapshot.forEach { runCatching { terminateSession(it) } }
        val oneShots = synchronized(activeOneShots) { activeOneShots.toList() }
        oneShots.forEach { runCatching { killProcess(it) } }
        activeOneShots.clear()
    }

    // ───────────────────────────── exec ─────────────────────────────

    override suspend fun exec(
        command: String,
        sessionId: String?,
        cwd: String?,
        timeoutMs: Long,
        mergeStderr: Boolean,
    ): TerminalExecOutcome = withContext(Dispatchers.IO) {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return@withContext errorOutcome("command 不能为空")
        ShellPolicy.screen(trimmed)?.let { reason -> return@withContext errorOutcome(reason) }
        if (closed.get()) return@withContext errorOutcome("终端已关闭")
        if (!isReady()) return@withContext errorOutcome("Linux 沙盒尚未就绪（可能正在重装或被删除），请重新安装后再试")
        val timeout = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        val session = sessionId?.trim()?.takeIf { it.isNotEmpty() }?.let { id ->
            synchronized(sessions) { sessions[id] }
                ?: return@withContext TerminalExecOutcome(
                    status = "error",
                    sessionId = id,
                    env = ENV_LINUX,
                    message = "未找到 Linux 终端会话：$id（可能已超时关闭或被清理，请重新 open；Android 会话 term_… 不能用于 env=linux）",
                )
        }
        val job = coroutineContext[Job]
        val isActive = { job?.isActive != false }
        val recordId = commandLog?.start(trimmed, sessionId)
        echoSink?.invoke(echoCommandLine(trimmed))
        val outcome = if (session != null) {
            execInSession(session, trimmed, timeout, isActive)
        } else {
            val dir = resolveDir(cwd)
                ?: return@withContext errorOutcome(invalidCwdMessage(cwd)).also { err ->
                    if (recordId != null) commandLog?.finish(recordId, err)
                    echoSink?.invoke(formatEchoOutcome(err))
                }
            execOnce(trimmed, dir, timeout, mergeStderr, isActive)
        }
        if (recordId != null) commandLog.finish(recordId, outcome)
        echoSink?.invoke(formatEchoOutcome(outcome))
        outcome
    }

    private fun execOnce(
        command: String,
        dir: GuestDir,
        timeoutMs: Long,
        mergeStderr: Boolean,
        isActive: () -> Boolean,
    ): TerminalExecOutcome {
        val process = try {
            startProcess(command = command, guestCwd = dir.guest)
        } catch (e: Exception) {
            return TerminalExecOutcome(
                status = "error",
                cwd = dir.guest,
                env = ENV_LINUX,
                message = "启动 Linux 沙盒失败：${e.message ?: e.javaClass.simpleName}",
            )
        }
        activeOneShots += process
        try {
            runCatching { process.outputStream.close() }
            val stdout = ByteArrayOutputCollector()
            val stderr = ByteArrayOutputCollector()
            val outThread = thread(name = "vapor-linux-out", isDaemon = true) {
                stdout.readFrom(process.inputStream, MAX_CAPTURE_BYTES)
            }
            val errThread = if (mergeStderr) null else thread(name = "vapor-linux-err", isDaemon = true) {
                stderr.readFrom(process.errorStream, MAX_CAPTURE_BYTES)
            }
            var finished = false
            var cancelled = false
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (true) {
                if (process.waitFor(POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)) {
                    finished = true
                    break
                }
                if (closed.get() || !isActive()) {
                    cancelled = true
                    break
                }
                if (System.nanoTime() >= deadline) break
            }
            if (!finished) {
                killProcess(process)
                runCatching { process.waitFor(300, TimeUnit.MILLISECONDS) }
            }
            outThread.join(READER_JOIN_MS)
            errThread?.join(READER_JOIN_MS)
            if (outThread.isAlive || errThread?.isAlive == true) {
                runCatching { process.inputStream.close() }
                if (!mergeStderr) runCatching { process.errorStream.close() }
                outThread.join(200)
                errThread?.join(200)
            }
            val rawOut = stdout.text()
            val rawErr = if (mergeStderr) "" else stderr.text()
            val exitCode = if (finished) runCatching { process.exitValue() }.getOrNull() else null
            val status = when {
                cancelled -> "cancelled"
                !finished -> "timed_out"
                exitCode == 0 -> "exited"
                else -> "failed"
            }
            val message = when (status) {
                "cancelled" -> if (closed.get()) "终端已关闭，命令被终止" else "命令已取消，进程已终止"
                "timed_out" -> "命令执行超时（$timeoutMs ms），已终止"
                else -> ""
            }
            return TerminalExecOutcome(
                status = status,
                exitCode = exitCode,
                cwd = dir.guest,
                stdout = truncateOutput(rawOut),
                stderr = truncateOutput(rawErr),
                truncated = rawOut.length > MAX_OUTPUT_CHARS || rawErr.length > MAX_OUTPUT_CHARS,
                message = message,
                env = ENV_LINUX,
            )
        } finally {
            activeOneShots -= process
            if (!process.isAlive) runCatching { process.destroy() }
        }
    }

    // ───────────────────────────── 持久会话 ─────────────────────────────

    override suspend fun openSession(cwd: String?): TerminalExecOutcome = withContext(Dispatchers.IO) {
        if (closed.get()) return@withContext errorOutcome("终端已关闭")
        if (!isReady()) return@withContext errorOutcome("Linux 沙盒尚未就绪（可能正在重装或被删除），请重新安装后再试")
        val dir = resolveDir(cwd) ?: return@withContext errorOutcome(invalidCwdMessage(cwd))
        val process = try {
            startProcess(command = null, guestCwd = dir.guest)
        } catch (e: Exception) {
            return@withContext TerminalExecOutcome(
                status = "error",
                cwd = dir.guest,
                env = ENV_LINUX,
                message = "启动 Linux 沙盒会话失败：${e.message ?: e.javaClass.simpleName}",
            )
        }
        val id = "linux_" + UUID.randomUUID().toString().replace("-", "").take(8)
        val now = System.currentTimeMillis()
        val session = PersistentSession(id = id, process = process, cwd = dir.guest, createdAt = now)
        session.stdoutThread = thread(name = "vapor-linux-session-out-$id", isDaemon = true) {
            pump(process.inputStream, session.stdout)
        }
        session.stderrThread = thread(name = "vapor-linux-session-err-$id", isDaemon = true) {
            pump(process.errorStream, session.stderr)
        }
        synchronized(sessions) {
            if (closed.get()) {
                terminateSession(session)
                return@withContext errorOutcome("终端已关闭")
            }
            sessions[id] = session
        }
        val job = coroutineContext[Job]
        val isActive = { job?.isActive != false }
        val setup = runSessionCommand(
            session = session,
            command = "cd ${shellQuote(dir.guest)} && export TERM=dumb NO_COLOR=1 COLORTERM= HOME=/root",
            timeoutMs = SESSION_SETUP_TIMEOUT_MS,
            isActive = isActive,
        )
        if (setup.timedOut || setup.cancelled || session.closed || !process.isAlive || setup.exitCode != 0) {
            synchronized(sessions) { sessions.remove(id) }
            terminateSession(session)
            val launchErr = session.stderr.readFrom(0).decodeToString().trim()
            val detail = setup.stderr.ifBlank { launchErr }.ifBlank { "exit=${setup.exitCode}" }
            return@withContext TerminalExecOutcome(
                status = "error",
                cwd = dir.guest,
                env = ENV_LINUX,
                message = "Linux 终端会话初始化失败：$detail",
            )
        }
        session.cwd = setup.cwd ?: dir.guest
        session.lastActiveAt = System.currentTimeMillis()
        TerminalExecOutcome(
            status = "exited",
            exitCode = 0,
            cwd = session.cwd,
            sessionId = id,
            env = ENV_LINUX,
            message = "已创建 Linux 沙盒持久会话：后续 env=linux 的 exec 传 session_id=$id 可在其中执行（保留 cwd 与 export 的环境变量）；用完请 action=close 关闭",
        )
    }

    override suspend fun closeSession(sessionId: String): Boolean = withContext(Dispatchers.IO) {
        val id = sessionId.trim()
        val session = synchronized(sessions) { sessions.remove(id) } ?: return@withContext false
        terminateSession(session)
        true
    }

    override suspend fun listSessions(): List<TerminalSessionInfo> = withContext(Dispatchers.IO) {
        val snapshot: List<PersistentSession>
        synchronized(sessions) {
            val dead = sessions.values.filter { it.closed || !it.process.isAlive }
            dead.forEach { sessions.remove(it.id) }
            snapshot = sessions.values.toList()
        }
        snapshot.map { TerminalSessionInfo(id = it.id, cwd = it.cwd, createdAt = it.createdAt, lastActiveAt = it.lastActiveAt) }
    }

    private fun execInSession(
        session: PersistentSession,
        command: String,
        timeoutMs: Long,
        isActive: () -> Boolean,
    ): TerminalExecOutcome {
        val result = runSessionCommand(session, command, timeoutMs, isActive)
        session.lastActiveAt = System.currentTimeMillis()

        if (result.timedOut) {
            synchronized(sessions) { sessions.remove(session.id) }
            terminateSession(session)
            val rawOut = result.stdout
            val rawErr = result.stderr
            return TerminalExecOutcome(
                status = "timed_out",
                exitCode = null,
                cwd = session.cwd,
                sessionId = session.id,
                env = ENV_LINUX,
                stdout = truncateOutput(rawOut),
                stderr = truncateOutput(rawErr),
                truncated = rawOut.length > MAX_OUTPUT_CHARS || rawErr.length > MAX_OUTPUT_CHARS,
                message = "命令执行超时（$timeoutMs ms），已终止并关闭该会话（session_id=${session.id}）；需要继续请重新 open",
            )
        }
        if (result.cancelled) {
            val rawOut = result.stdout
            val rawErr = result.stderr
            return TerminalExecOutcome(
                status = "cancelled",
                exitCode = null,
                cwd = session.cwd,
                sessionId = session.id,
                env = ENV_LINUX,
                stdout = truncateOutput(rawOut),
                stderr = truncateOutput(rawErr),
                truncated = rawOut.length > MAX_OUTPUT_CHARS || rawErr.length > MAX_OUTPUT_CHARS,
                message = result.stderr.ifBlank { "命令已取消" },
            )
        }

        val alive = !session.closed && session.process.isAlive
        if (result.cwd != null) session.cwd = result.cwd
        if (!alive) {
            synchronized(sessions) { sessions.remove(session.id) }
            terminateSession(session)
        }
        val exitCode = if (result.exitCode < 0) null else result.exitCode
        val status = when {
            !alive -> "failed"
            result.exitCode == 0 -> "exited"
            else -> "failed"
        }
        val message = when {
            !alive -> "会话 shell 已退出（例如命令调用了 exit），该 session 已移除；需要继续请重新 open"
            result.exitCode < 0 -> "未取得退出码：${result.stderr.ifBlank { "会话已关闭" }}"
            else -> ""
        }
        return TerminalExecOutcome(
            status = status,
            exitCode = exitCode,
            cwd = session.cwd,
            sessionId = session.id,
            env = ENV_LINUX,
            stdout = truncateOutput(result.stdout),
            stderr = truncateOutput(result.stderr),
            truncated = result.stdout.length > MAX_OUTPUT_CHARS || result.stderr.length > MAX_OUTPUT_CHARS,
            message = message,
        )
    }

    private data class SessionCommandResult(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val cwd: String?,
        val timedOut: Boolean = false,
        val cancelled: Boolean = false,
    )

    /** 在常驻 bash 里执行一条命令：写入 `eval '<cmd>'; … printf '\n<marker>:%s:%s\n'` 后轮询 stdout 里的状态行。 */
    private fun runSessionCommand(
        session: PersistentSession,
        command: String,
        timeoutMs: Long,
        isActive: () -> Boolean,
    ): SessionCommandResult {
        synchronized(session.lock) {
            if (session.closed || !session.process.isAlive) {
                return SessionCommandResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "terminal session 已关闭",
                    cwd = session.cwd,
                )
            }
            val marker = SessionStatusProtocol.newMarker()
            val outStart = session.stdout.position()
            val errStart = session.stderr.position()
            val line = SessionStatusProtocol.commandLine(marker, command) + "\n"
            try {
                session.process.outputStream.write(line.toByteArray(Charsets.UTF_8))
                session.process.outputStream.flush()
            } catch (e: IOException) {
                session.closed = true
                return SessionCommandResult(
                    exitCode = -1,
                    stdout = session.stdout.readFrom(outStart).decodeToString().trimEnd(),
                    stderr = e.message ?: e.javaClass.simpleName,
                    cwd = session.cwd,
                )
            }

            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            var lastSeenPosition = -1L
            while (true) {
                val position = session.stdout.position()
                if (position != lastSeenPosition) {
                    lastSeenPosition = position
                    val delta = session.stdout.readFrom(outStart).decodeToString()
                    val statusLine = delta.lineSequence().firstOrNull { SessionStatusProtocol.isStatusLine(it, marker) }
                    if (statusLine != null) {
                        val status = SessionStatusProtocol.parseStatusLine(statusLine, marker)
                        val cleaned = delta.lineSequence()
                            .filterNot { SessionStatusProtocol.isStatusLine(it, marker) }
                            .joinToString("\n")
                            .trimEnd()
                        val errText = session.stderr.readFrom(errStart).decodeToString().trimEnd()
                        return SessionCommandResult(
                            exitCode = status?.exitCode ?: -1,
                            stdout = cleaned,
                            stderr = errText,
                            cwd = status?.cwd ?: session.cwd,
                        )
                    }
                }
                if (session.closed || !session.process.isAlive) {
                    return SessionCommandResult(
                        exitCode = -1,
                        stdout = session.stdout.readFrom(outStart).decodeToString().trimEnd(),
                        stderr = session.stderr.readFrom(errStart).decodeToString().ifBlank { "terminal session 已退出" }.trimEnd(),
                        cwd = session.cwd,
                    )
                }
                if (!isActive()) {
                    return SessionCommandResult(
                        exitCode = -2,
                        stdout = session.stdout.readFrom(outStart).decodeToString().trimEnd(),
                        stderr = "命令已取消",
                        cwd = session.cwd,
                        cancelled = true,
                    )
                }
                if (System.nanoTime() >= deadline) {
                    return SessionCommandResult(
                        exitCode = -2,
                        stdout = session.stdout.readFrom(outStart).decodeToString().trimEnd(),
                        stderr = session.stderr.readFrom(errStart).decodeToString().ifBlank { "命令执行超时" }.trimEnd(),
                        cwd = session.cwd,
                        timedOut = true,
                    )
                }
                try {
                    Thread.sleep(POLL_INTERVAL_MS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return SessionCommandResult(
                        exitCode = -2,
                        stdout = session.stdout.readFrom(outStart).decodeToString().trimEnd(),
                        stderr = "命令被中断",
                        cwd = session.cwd,
                        cancelled = true,
                    )
                }
            }
        }
    }

    private fun terminateSession(session: PersistentSession) {
        session.closed = true
        runCatching { session.process.outputStream.close() }
        killProcess(session.process)
        runCatching { session.process.waitFor(200, TimeUnit.MILLISECONDS) }
        runCatching { session.stdoutThread?.join(400) }
        runCatching { session.stderrThread?.join(400) }
        runCatching { session.process.inputStream.close() }
        runCatching { session.process.errorStream.close() }
    }

    /** 结束 proot 进程：先 SIGTERM，让 proot 按 --kill-on-exit 带走 guest 子进程；不退再强杀。 */
    private fun killProcess(process: Process) {
        runCatching { process.destroy() }
        val stopped = runCatching { process.waitFor(400, TimeUnit.MILLISECONDS) }.getOrDefault(true)
        if (!stopped) runCatching { process.destroyForcibly() }
    }

    // ───────────────────────────── 启动 proot ─────────────────────────────

    /** 启动 proot 里的 /bin/bash（command=null 为常驻非交互 shell，否则执行单条命令）。 */
    private fun startProcess(command: String?, guestCwd: String): Process {
        prepare()
        val rootfs = rootfsProvider()
        val l2sDir = File(rootfs, LinuxSandboxPaths.L2S_DIR).apply { mkdirs() }
        prootTmpDir.mkdirs()
        val guestCommand = if (command != null) listOf("/bin/bash", "-c", command) else listOf("/bin/bash")
        val workspace = currentWorkspaceDir()
        if (workspace != null) runCatching { File(rootfs, LinuxSandboxPaths.WORK_DIR).mkdirs() }
        val args = LinuxProot.args(
            rootfs = rootfs,
            nativeLibraryDir = nativeLibraryDir,
            cwd = guestCwd,
            guestCommand = guestCommand,
            term = "dumb",
            // /root/workspace 挂到当前会话的沙盒工作区（项目会话是项目文件夹，普通会话是全局共用工作区），HOME 也放进去。
            extraBinds = if (workspace != null) listOf(workspace.canonicalPath to "/root/workspace") else emptyList(),
            guestEnv = if (workspace != null) listOf("HOME=/root/workspace") else emptyList(),
        )
        val builder = ProcessBuilder(args)
        builder.directory(File("/"))
        builder.environment().putAll(LinuxProot.environment(nativeLibraryDir, prootTmpDir, l2sDir))
        return builder.start()
    }

    // ───────────────────────────── 目录与文本工具 ─────────────────────────────

    private data class GuestDir(val guest: String, val host: File)

    /**
     * 解析沙盒内的 guest 工作目录：
     * - null/空白 → /root/workspace；
     * - 相对路径 → 基于 /root/workspace，不存在则在 rootfs 内自动创建；
     * - 绝对路径 → 必须在 rootfs 内已存在。`..` 在根处截断，不会逃出 rootfs。
     */
    private fun resolveDir(cwd: String?): GuestDir? {
        val rootfs = rootfsProvider().absoluteFile
        if (!rootfs.isDirectory) return null
        val raw = cwd?.trim().orEmpty()
        val isAbsolute = raw.startsWith("/")
        val guest = if (raw.isEmpty()) {
            DEFAULT_CWD
        } else if (isAbsolute) {
            canonicalGuest(raw) ?: return null
        } else {
            canonicalGuest("$DEFAULT_CWD/$raw") ?: return null
        }
        val workDir = "/" + LinuxSandboxPaths.WORK_DIR
        // /root/workspace 及其中子路径落在宿主机的工作区目录（proot 把沙盒工作区 bind 到了该挂载点）：
        // 项目会话是项目文件夹，普通会话是全局共用的沙盒工作区。
        val workspace = currentWorkspaceDir()
        if (workspace != null && (guest == workDir || guest.startsWith("$workDir/"))) {
            val rel = guest.removePrefix(workDir).trimStart('/')
            val host = if (rel.isEmpty()) workspace else File(workspace, rel)
            val rootPath = workspace.path
            val inside = host.path == rootPath || host.path.startsWith(rootPath + File.separator)
            if (!inside) return null
            if (host.isDirectory) return GuestDir(guest, host)
            if (host.exists() || raw.isEmpty() || isAbsolute) return null
            return if (host.mkdirs() || host.isDirectory) GuestDir(guest, host) else null
        }
        // 不做 canonicalFile：rootfs 里的符号链接（/bin → usr/bin、/var/run → /run）按宿主绝对路径解析会跑出 rootfs。
        // guest 路径已折叠 . 与 ..，按字符串拼出的 host 路径必然在 rootfs 内。
        val host = if (guest == "/") rootfs else File(rootfs, guest.trimStart('/'))
        val rootPath = rootfs.path
        val inside = host.path == rootPath || host.path.startsWith(rootPath + File.separator)
        if (!inside) return null
        if (host.isDirectory) return GuestDir(guest, host)
        if (host.exists() || raw.isEmpty() || isAbsolute) return null
        return if (host.mkdirs() || host.isDirectory) GuestDir(guest, host) else null
    }

    /** 当前会话的 Linux 工作区目录（canonical，保证存在）：项目会话 = 项目文件夹，普通会话 = 全局共用的沙盒工作区。 */
    private fun currentWorkspaceDir(): File? {
        val candidates = listOf(
            { projectDirProvider() },
            { sessionWorkspaceProvider() },
        )
        for (provider in candidates) {
            val dir = runCatching { provider() }.getOrNull() ?: continue
            val ready = runCatching {
                if (!dir.exists()) dir.mkdirs()
                dir.takeIf { it.isDirectory }?.canonicalFile
            }.getOrNull() ?: continue
            return ready
        }
        return null
    }

    /** 归一化 guest 绝对路径（折叠 . 与 ..，根处不越界）；非法路径返回 null。 */
    private fun canonicalGuest(path: String): String? {
        if (!path.startsWith("/")) return null
        val parts = ArrayList<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts += segment
            }
        }
        return "/" + parts.joinToString("/")
    }

    private fun invalidCwdMessage(cwd: String?): String {
        val text = cwd?.trim().orEmpty()
        return when {
            text.isEmpty() -> "工作目录不可用：Linux 沙盒 rootfs 未就绪"
            text.startsWith("/") ->
                "工作目录不可用：$text（env=linux 的 cwd 是沙盒内路径，必须在 rootfs 内已存在且是目录；" +
                    "Android 路径如 /sdcard、/data 在沙盒里不存在。可省略 cwd 使用 $DEFAULT_CWD，或先 mkdir -p）。"
            else ->
                "工作目录不可用：$text（相对路径基于 $DEFAULT_CWD，在沙盒内不存在且无法自动创建；请检查是否包含非法字符）。"
        }
    }

    private fun errorOutcome(message: String): TerminalExecOutcome =
        TerminalExecOutcome(status = "error", env = ENV_LINUX, message = message)

    private fun truncateOutput(text: String): String =
        if (text.length <= MAX_OUTPUT_CHARS) text else text.take(MAX_OUTPUT_CHARS) + "\n...[truncated]"

    private fun echoCommandLine(command: String): String {
        val singleLine = command.replace("\r", " ").replace("\n", " ")
        return "$ singleLine\r\n"
    }

    private fun formatEchoOutcome(outcome: TerminalExecOutcome): String = buildString {
        append("status: ").append(outcome.status)
        outcome.exitCode?.let { append(" (code ").append(it).append(")") }
        append("\r\n")
        if (outcome.stdout.isNotEmpty()) append(outcome.stdout.trimEnd()).append("\r\n")
        if (outcome.stderr.isNotEmpty()) {
            append("[stderr]\r\n").append(outcome.stderr.trimEnd()).append("\r\n")
        }
        if (outcome.message.isNotBlank()) append("note: ").append(outcome.message).append("\r\n")
    }

    private class PersistentSession(
        val id: String,
        val process: Process,
        @Volatile var cwd: String,
        val createdAt: Long,
    ) {
        val lock = Any()
        val stdout = RollingBuffer(MAX_CAPTURE_BYTES)
        val stderr = RollingBuffer(MAX_CAPTURE_BYTES)

        @Volatile
        var closed: Boolean = false

        @Volatile
        var lastActiveAt: Long = createdAt

        @Volatile
        var stdoutThread: Thread? = null

        @Volatile
        var stderrThread: Thread? = null
    }

    /** 有界滚动字节缓冲：只保留最近 [capacity] 字节，位置单调递增，供增量读取。 */
    private class RollingBuffer(private val capacity: Int) {
        private val lock = Any()
        private var buf = ByteArray(minOf(capacity, 16 * 1024).coerceAtLeast(1024))
        private var start = 0
        private var end = 0
        private var written = 0L

        fun append(src: ByteArray, count: Int) {
            if (count <= 0) return
            synchronized(lock) {
                if (count >= capacity) {
                    if (buf.size < capacity) buf = ByteArray(capacity)
                    System.arraycopy(src, count - capacity, buf, 0, capacity)
                    start = 0
                    end = capacity
                    written += count
                    return
                }
                var valid = end - start
                val projected = valid + count
                if (projected > capacity) {
                    val drop = projected - capacity
                    start += drop
                    valid -= drop
                }
                if (start > 0) {
                    System.arraycopy(buf, start, buf, 0, valid)
                    start = 0
                    end = valid
                }
                if (end + count > buf.size) {
                    var newSize = buf.size
                    while (newSize < end + count) newSize = minOf(newSize * 2, capacity)
                    buf = buf.copyOf(maxOf(newSize, end + count))
                }
                System.arraycopy(src, 0, buf, end, count)
                end += count
                written += count
            }
        }

        fun position(): Long = synchronized(lock) { written }

        fun readFrom(absoluteOffset: Long): ByteArray = synchronized(lock) {
            val oldest = written - (end - start)
            val from = maxOf(absoluteOffset, oldest)
            if (from >= written) return ByteArray(0)
            val skip = (from - oldest).toInt()
            buf.copyOfRange(start + skip, end)
        }
    }

    private fun pump(input: InputStream, buffer: RollingBuffer) {
        val chunk = ByteArray(8192)
        try {
            input.use { stream ->
                while (true) {
                    val read = stream.read(chunk)
                    if (read < 0) break
                    if (read > 0) buffer.append(chunk, read)
                }
            }
        } catch (_: IOException) {
            // 进程退出 / 流被关闭。
        }
    }

    private companion object {
        const val ENV_LINUX = "linux"
        const val DEFAULT_CWD = "/" + LinuxSandboxPaths.WORK_DIR
        const val MIN_TIMEOUT_MS = 1_000L
        const val MAX_TIMEOUT_MS = 180_000L
        const val SESSION_SETUP_TIMEOUT_MS = 15_000L
        const val POLL_INTERVAL_MS = 25L
        const val READER_JOIN_MS = 600L
        const val MAX_OUTPUT_CHARS = 16_000
        const val MAX_CAPTURE_BYTES = 256 * 1024
    }
}