// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.terminal

import com.pencilcore.vapor.android.TerminalDriver
import com.pencilcore.vapor.android.TerminalExecOutcome
import com.pencilcore.vapor.android.TerminalSessionInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * `terminal` 工具的终端驱动（app 层实现 [TerminalDriver]）：在会话专属的终端工作目录
 * （`filesDir/terminal/<safeKey>`）里以 app 用户身份运行 `/system/bin/sh`。与界面上的交互式 PTY 终端相互独立：
 * 这里服务的是 AI 工具调用，不需要屏幕缓冲，只关心命令输出、退出码与工作目录。
 *
 * - 一次性执行（无 session_id）：每次 `setsid sh -c <command>` 起一个独立进程组，互不影响；
 *   超时按进程组整组终止，stdin 立即关闭（读 stdin 的命令直接得到 EOF，不会挂住）。
 * - 持久会话（session_id）：一个常驻的非交互 `sh` 进程，命令经 [SessionStatusProtocol.commandLine]
 *   以单行 eval 形式写入 stdin，shell 执行完自己打印带随机 marker 的状态行（退出码 + PWD）；
 *   `cd`、`export`、shell 变量在会话内持续生效。超时 / 会话被关时整组终止；shell 意外退出会从列表移除。
 *
 * 输出按字节读取（UTF-8 解码），单次返回最多 [MAX_OUTPUT_CHARS] 字符，超出截断并标记 truncated。
 */
internal class TerminalExecEngine(
    private val workDirProvider: () -> File,
    private val shellPath: String = "/system/bin/sh",
    private val setsidPath: String = "/system/bin/setsid",
    private val commandLog: TerminalCommandLog? = null,
    private val echoSink: ((String) -> Unit)? = null,
) : TerminalDriver, AutoCloseable {

    private val closed = AtomicBoolean(false)
    private val sessions = LinkedHashMap<String, PersistentSession>()
    /** 正在执行的一次性命令：进程 → 进程组号（由外层 sh 记录），close() 时整组终止。 */
    private val activeOneShots: MutableMap<Process, Long> = Collections.synchronizedMap(HashMap())

    override val available: Boolean get() = !closed.get()

    // ───────────────────────────── 生命周期 ─────────────────────────────

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val snapshot = synchronized(sessions) {
            sessions.values.toList().also { sessions.clear() }
        }
        snapshot.forEach { runCatching { terminateSession(it) } }
        val oneShots = synchronized(activeOneShots) { activeOneShots.entries.map { it.key to it.value } }
        oneShots.forEach { (process, pid) -> runCatching { killTree(process, pid) } }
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
        if (trimmed.isEmpty()) return@withContext TerminalExecOutcome(status = "error", message = "command 不能为空")
        // 终端工具不走 ShellRunner，这里单独补上同一份硬性黑名单（批量删除用户存储 / 系统破坏类命令一律拒绝）。
        com.pencilcore.vapor.android.ShellPolicy.screen(trimmed)?.let { reason ->
            return@withContext TerminalExecOutcome(status = "error", message = reason)
        }
        if (closed.get()) return@withContext TerminalExecOutcome(status = "error", message = "终端已关闭")
        val timeout = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        val session = sessionId?.trim()?.takeIf { it.isNotEmpty() }?.let { id ->
            synchronized(sessions) { sessions[id] }
                ?: return@withContext TerminalExecOutcome(
                    status = "error",
                    sessionId = id,
                    message = "未找到 terminal session：$id（可能已超时关闭或被清理，请重新 open）",
                )
        }
        val job = coroutineContext[Job]
        val isActive = { job?.isActive != false }
        val recordId = commandLog?.start(trimmed, sessionId)
        echoSink?.invoke(echoCommandLine(trimmed))
        val outcome = if (session != null) {
            execInSession(session, trimmed, timeout, mergeStderr, isActive)
        } else {
            val root = ensureRootDir()
            val dir = resolveDir(root, cwd)
            if (dir == null) {
                val error = TerminalExecOutcome(status = "error", message = invalidCwdMessage(root, cwd))
                if (recordId != null) commandLog.finish(recordId, error)
                echoSink?.invoke(formatEchoOutcome(error))
                return@withContext error
            }
            execOnce(trimmed, root, dir, timeout, mergeStderr, isActive)
        }
        if (recordId != null) commandLog.finish(recordId, outcome)
        echoSink?.invoke(formatEchoOutcome(outcome))
        outcome
    }

    private fun execOnce(
        command: String,
        root: File,
        cwd: File,
        timeoutMs: Long,
        mergeStderr: Boolean,
        isActive: () -> Boolean,
    ): TerminalExecOutcome {
        val launched = try {
            launchShell(root = root, dir = cwd, command = command, mergeStderr = mergeStderr)
        } catch (e: Exception) {
            return TerminalExecOutcome(
                status = "error",
                cwd = cwd.absolutePath,
                message = "启动 shell 失败：${e.message ?: e.javaClass.simpleName}",
            )
        }
        val process = launched.first
        val pid = launched.second
        activeOneShots[process] = pid
        try {
            // 一次性执行的命令不接收交互输入：读 stdin 的命令直接拿到 EOF。
            runCatching { process.outputStream.close() }
            val stdout = ByteArrayOutputCollector()
            val stderr = ByteArrayOutputCollector()
            val outThread = thread(name = "vapor-term-out", isDaemon = true) {
                stdout.readFrom(process.inputStream, MAX_CAPTURE_BYTES)
            }
            val errThread = if (mergeStderr) null else thread(name = "vapor-term-err", isDaemon = true) {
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
                killTree(process, pid)
                runCatching { process.waitFor(300, TimeUnit.MILLISECONDS) }
            }
            // 给读线程一点时间读空管道；后台孙进程占着管道时不无限等，直接关流解阻塞。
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
                "cancelled" -> if (closed.get()) "终端已关闭，命令被终止" else "命令已取消，进程组已终止"
                "timed_out" -> "命令执行超时（$timeoutMs ms），已终止整个进程组"
                else -> ""
            }
            return TerminalExecOutcome(
                status = status,
                exitCode = exitCode,
                cwd = cwd.absolutePath,
                stdout = truncateOutput(rawOut),
                stderr = truncateOutput(rawErr),
                truncated = rawOut.length > MAX_OUTPUT_CHARS || rawErr.length > MAX_OUTPUT_CHARS,
                message = message,
            )
        } finally {
            activeOneShots.remove(process)
            if (!process.isAlive) runCatching { process.destroy() }
        }
    }

    // ───────────────────────────── 持久会话 ─────────────────────────────

    override suspend fun openSession(cwd: String?): TerminalExecOutcome = withContext(Dispatchers.IO) {
        if (closed.get()) return@withContext TerminalExecOutcome(status = "error", message = "终端已关闭")
        val root = ensureRootDir()
        val dir = resolveDir(root, cwd)
            ?: return@withContext TerminalExecOutcome(status = "error", message = invalidCwdMessage(root, cwd))
        val launched = try {
            launchShell(root = root, dir = dir, command = null, mergeStderr = false)
        } catch (e: Exception) {
            return@withContext TerminalExecOutcome(
                status = "error",
                cwd = dir.absolutePath,
                message = "启动 shell 会话失败：${e.message ?: e.javaClass.simpleName}",
            )
        }
        val process = launched.first
        val id = "term_" + UUID.randomUUID().toString().replace("-", "").take(8)
        val now = System.currentTimeMillis()
        val session = PersistentSession(id = id, process = process, pid = launched.second, cwd = dir.absolutePath, createdAt = now)
        session.stdoutThread = thread(name = "vapor-term-session-out-$id", isDaemon = true) {
            pump(process.inputStream, session.stdout)
        }
        session.stderrThread = thread(name = "vapor-term-session-err-$id", isDaemon = true) {
            pump(process.errorStream, session.stderr)
        }
        synchronized(sessions) {
            if (closed.get()) {
                terminateSession(session)
                return@withContext TerminalExecOutcome(status = "error", message = "终端已关闭")
            }
            sessions[id] = session
        }
        val job = coroutineContext[Job]
        val isActive = { job?.isActive != false }
        // 用一条 cd 命令让 shell 自己刷新 PWD（进程环境里的 PWD 可能继承自 app 进程），同时确认会话可正常往返。
        val setup = runSessionCommand(
            session = session,
            command = "cd ${shellQuote(dir.absolutePath)} && export TERM=dumb NO_COLOR=1 COLORTERM= HOME=${shellQuote(root.absolutePath)}",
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
                cwd = dir.absolutePath,
                message = "终端会话初始化失败：$detail",
            )
        }
        session.cwd = setup.cwd ?: dir.absolutePath
        session.lastActiveAt = System.currentTimeMillis()
        TerminalExecOutcome(
            status = "exited",
            exitCode = 0,
            cwd = session.cwd,
            sessionId = id,
            message = "已创建持久会话：后续 exec 传 session_id=$id 可在其中执行（保留 cwd 与 export 的环境变量）；用完请 action=close 关闭",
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
        mergeStderr: Boolean,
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
        val rawOut: String
        val rawErr: String
        if (mergeStderr && result.stderr.isNotBlank()) {
            rawOut = result.stdout + "\n[stderr]\n" + result.stderr
            rawErr = ""
        } else {
            rawOut = result.stdout
            rawErr = result.stderr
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
            stdout = truncateOutput(rawOut),
            stderr = truncateOutput(rawErr),
            truncated = rawOut.length > MAX_OUTPUT_CHARS || rawErr.length > MAX_OUTPUT_CHARS,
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

    /** 在常驻 shell 里执行一条命令：写入 `eval '<cmd>'; … printf '\n<marker>:%s:%s\n'` 后轮询 stdout 里的状态行。 */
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
        killTree(session.process, session.pid)
        runCatching { session.process.waitFor(200, TimeUnit.MILLISECONDS) }
        runCatching { session.stdoutThread?.join(400) }
        runCatching { session.stderrThread?.join(400) }
        runCatching { session.process.inputStream.close() }
        runCatching { session.process.errorStream.close() }
    }

    /**
     * 启动一个位于独立会话 / 进程组的 shell（`setsid`）。Android 的 [Process] 拿不到子进程 pid，
     * 所以先让外层 sh 把自己的 `$$` 写进临时 pid 文件再 `exec setsid sh …`（exec 不换 pid）：
     * 这个 pid 就是新会话首进程的 pid，也就是进程组号，[killTree] 用 `kill -9 -- -pid` 一次带走整组子孙进程。
     */
    private fun launchShell(root: File, dir: File, command: String?, mergeStderr: Boolean): Pair<Process, Long> {
        val tmpDir = File(root, ".vapor-tmp").apply { mkdirs() }
        val pidFile = File(tmpDir, "pid-" + UUID.randomUUID().toString().replace("-", "").take(8))
        pidFile.delete()
        val pidStamp = "echo \$\$ > ${shellQuote(pidFile.absolutePath)}; "
        // 关键：setsid 在调用进程已是进程组长时会 fork 出真正的新会话首进程，外层进程随即退出（或 -w 等待）。
        // 因此由新会话里的 sh 自己把 $$ 写进 pid 文件（= 会话首进程 pid = 进程组号），并加 -w 让 Java 持有的
        // 外层进程一直存活到会话结束——否则 process.isAlive 立刻变 false，持久会话会被误判成「已退出」。
        val inner = if (command != null) {
            pidStamp + "exec ${shellQuote(shellPath)} -c \"\$VAPOR_COMMAND\""
        } else {
            pidStamp + "exec ${shellQuote(shellPath)}"
        }
        val script = "exec ${shellQuote(setsidPath)} -w ${shellQuote(shellPath)} -c ${shellQuote(inner)}"
        val builder = ProcessBuilder(shellPath, "-c", script)
        builder.directory(dir)
        builder.environment().apply {
            put("HOME", root.absolutePath)
            put("PWD", dir.absolutePath)
            put("TERM", "dumb")
            put("NO_COLOR", "1")
            if (command != null) put("VAPOR_COMMAND", command)
        }
        if (command != null) builder.redirectErrorStream(mergeStderr)
        val process = builder.start()
        var pid = -1L
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500)
        while (System.nanoTime() < deadline) {
            val parsed = runCatching { pidFile.readText().trim().toLongOrNull() }.getOrNull()
            if (parsed != null && parsed > 0) {
                pid = parsed
                break
            }
            try {
                Thread.sleep(10)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        runCatching { pidFile.delete() }
        return process to pid
    }

    /** 终止进程及其整个进程组：shell 由 setsid 启动，进程组号即 [pid]，负号 pid 一次带走所有子孙进程。 */
    private fun killTree(process: Process, pid: Long = -1L) {
        runCatching { process.destroy() }
        if (pid > 0) {
            runCatching {
                val killer = ProcessBuilder(shellPath, "-c", "kill -9 -- -$pid 2>/dev/null").start()
                runCatching { killer.outputStream.close() }
                killer.waitFor(500, TimeUnit.MILLISECONDS)
                runCatching { killer.destroyForcibly() }
            }
        }
        runCatching { process.destroyForcibly() }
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

    // ───────────────────────────── 目录与文本工具 ─────────────────────────────

    private fun ensureRootDir(): File {
        val dir = runCatching { workDirProvider().canonicalFile }.getOrElse { workDirProvider().absoluteFile }
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * 解析工作目录：null/空白 → 终端工作目录本身；相对路径基于终端工作目录（不存在则在目录内自动创建，
     * 不允许用 `..` 逃出工作目录）；绝对路径必须已是存在的目录。
     */
    private fun resolveDir(root: File, cwd: String?): File? {
        if (cwd.isNullOrBlank()) return root
        val raw = File(cwd.trim())
        val candidate = if (raw.isAbsolute) raw else File(root, cwd.trim())
        val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        if (raw.isAbsolute) {
            return canonical.takeIf { it.isDirectory }
        }
        val rootPath = root.path
        val inside = canonical.path == rootPath || canonical.path.startsWith(rootPath + File.separator)
        if (!inside) return null
        if (canonical.isDirectory) return canonical
        if (canonical.exists()) return null
        return if (canonical.mkdirs() || canonical.isDirectory) canonical else null
    }

    private fun invalidCwdMessage(root: File, cwd: String?): String {
        val text = cwd?.trim().orEmpty()
        val raw = File(text)
        val inShared = text == "/sdcard" || text.startsWith("/sdcard/") ||
            text.startsWith("/storage/") || text.startsWith("/mnt/") || text.startsWith("/data/media")
        return when {
            text.isEmpty() -> "工作目录不可用：$cwd"
            inShared ->
                "工作目录不可用：$text。terminal 以普通应用身份运行，没有「所有文件访问」权限时访问不了 /sdcard；" +
                    "可在 系统设置 → 应用 → Vapor → 权限 里开启「所有文件/管理所有文件」后重试；" +
                    "否则请改用 shell 工具读写 /sdcard，或省略 cwd 使用终端工作目录 $root。"
            raw.isAbsolute ->
                "工作目录不可用：$text（绝对路径必须已存在且是目录，terminal 不会自动创建绝对路径）。" +
                    "请先执行 mkdir -p \"$text\" 再打开，或改用相对路径 / 省略 cwd 使用终端工作目录 $root。"
            File(root, text).let { it.exists() && !it.isDirectory } ->
                "工作目录不可用：$text 是文件，不是目录（相对路径需位于终端工作目录 $root 内）。"
            else ->
                "工作目录不可用：$text（相对路径不能越出终端工作目录 $root；工作目录内不存在的子目录会自动创建）。"
        }
    }

    private fun truncateOutput(text: String): String =
        if (text.length <= MAX_OUTPUT_CHARS) text else text.take(MAX_OUTPUT_CHARS) + "\n...[truncated]"

    /** Render the command line echoed into the interactive PTY transcript before the command runs. */
    private fun echoCommandLine(command: String): String {
        val singleLine = command.replace("\r", " ").replace("\n", " ")
        return "$ $singleLine\r\n"
    }

    /** Render the captured stdout / stderr / status block echoed into the PTY transcript after the command finishes. */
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
        val pid: Long,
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

    /**
     * 有界滚动字节缓冲：只保留最近 [capacity] 字节（最早的数据被丢弃），同时记录累计写入字节数 [position]，
     * 读取方用起始位置快照后续增量；缓冲满了以后位置仍然单调递增，增量读取会自动从现存最旧字节开始。
     */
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

        /** 返回从绝对位置 [absoluteOffset] 起的全部现存字节；该位置已被丢弃时从现存最旧字节开始。 */
        fun readFrom(absoluteOffset: Long): ByteArray = synchronized(lock) {
            val oldest = written - (end - start)
            val from = maxOf(absoluteOffset, oldest)
            if (from >= written) return ByteArray(0)
            val skip = (from - oldest).toInt()
            buf.copyOfRange(start + skip, end)
        }
    }

    private companion object {
        const val MIN_TIMEOUT_MS = 1_000L
        const val MAX_TIMEOUT_MS = 180_000L
        const val SESSION_SETUP_TIMEOUT_MS = 5_000L
        const val POLL_INTERVAL_MS = 25L
        const val READER_JOIN_MS = 600L
        const val MAX_OUTPUT_CHARS = 16_000
        const val MAX_CAPTURE_BYTES = 256 * 1024
    }
}