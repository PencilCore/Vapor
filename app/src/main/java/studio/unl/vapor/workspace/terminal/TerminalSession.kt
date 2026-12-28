// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.terminal

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** 终端输出订阅者：每次 PTY 输出追加到回放记录后回调，[endOffset] 为累计写入字节数（不含因上限被裁掉的部分）。 */
internal fun interface TerminalOutputListener {
    fun onOutput(bytes: ByteArray, endOffset: Long)
}

/**
 * 本机终端会话：用随包原生组件 libvapor_pty.so 拉起 `/system/bin/sh`，
 * PTY 输出字节流交给 WebView 里的 xterm.js 做 VT 解析与渲染（见 assets/terminal/terminal.html），
 * 用户在 xterm 里的按键输入经桥接回调写回 stdin，窗口尺寸变化发尺寸帧（SIGWINCH）。
 *
 * 会话切走时 [releaseShell] 结束进程并保存原始输出回放；切回 / 应用重启后重放恢复画面。
 */
internal class TerminalSession(
    workDir: File,
    transcriptFile: File? = null,
    private val nativeLibraryDir: File? = null,
    private val shell: TerminalShell = AndroidShell(),
) : Closeable {
    var running by mutableStateOf(false)
        private set
    var started by mutableStateOf(false)
        private set
    var failMessage by mutableStateOf<String?>(null)
        private set

    /**
     * 正在拉起 / 重启 shell（[start] / [reconnect] 之后、进程真正登记为 [process] 之前）。
     * 这段时间 [running] 还是 false，但会话并没有结束：界面不能把它当成「终端会话已结束」。
     */
    var starting by mutableStateOf(false)
        private set

    private var workDir: File = workDir
    private var transcriptFile: File? = transcriptFile

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stdin: OutputStream? = null

    private val startLock = Any()
    private val inputLock = Any()
    private var cols = DEFAULT_COLS
    private var rows = DEFAULT_ROWS

    /** 每次拉起 shell 递增；旧读线程据此判断自己是否已过期。 */
    @Volatile
    private var shellSerial = 0

    /** 是否已经拉起过 shell（纯字段 + 锁，避免重复拉起多份 shell）。 */
    private var booted = false

    /**
     * 是否被前台终端主动拉起过（小窗预览不拉起 shell，只有用户真正打开终端才置位）。
     * 退到后台被回收后，只有用户开过的会话才在 [resumeIfStarted] 里自动重建。
     */
    @Volatile
    private var everStarted = false

    /** 最近一段原始 PTY 输出（有界），用于应用重启 / 会话切回后重放恢复画面。 */
    private val transcriptLock = Any()
    private val transcript = ByteArrayOutputStream()
    private var totalBytes = 0L
    private var transcriptVersion = 0L
    private var savedTranscriptVersion = -1L

    private val listeners = CopyOnWriteArrayList<TerminalOutputListener>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inputDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val main = Handler(Looper.getMainLooper())

    init {
        loadTranscript()
    }

    // ───────────── 持久化：原始输出回放 ─────────────

    private fun loadTranscript() {
        val file = transcriptFile ?: return
        runCatching {
            if (!file.isFile) return
            val bytes = file.readBytes()
            if (bytes.isEmpty()) return
            val tail = if (bytes.size > MAX_TRANSCRIPT_BYTES) {
                bytes.copyOfRange(bytes.size - MAX_TRANSCRIPT_BYTES, bytes.size)
            } else {
                bytes
            }
            synchronized(transcriptLock) {
                transcript.write(tail)
                totalBytes = tail.size.toLong()
                transcriptVersion++
                savedTranscriptVersion = transcriptVersion
            }
        }
    }

    /** 追加到回放记录并返回该批数据结束时的绝对偏移；超出上限时丢弃最旧字节。 */
    private fun appendTranscript(bytes: ByteArray, length: Int): Long {
        synchronized(transcriptLock) {
            transcript.write(bytes, 0, length)
            totalBytes += length
            if (transcript.size() > MAX_TRANSCRIPT_BYTES) {
                val data = transcript.toByteArray()
                transcript.reset()
                transcript.write(data, data.size - MAX_TRANSCRIPT_BYTES, MAX_TRANSCRIPT_BYTES)
            }
            transcriptVersion++
            return totalBytes
        }
    }

    private fun saveTranscript(force: Boolean = false) {
        val file = transcriptFile ?: return
        val data: ByteArray
        synchronized(transcriptLock) {
            if (!force && transcriptVersion == savedTranscriptVersion) return
            data = transcript.toByteArray()
            savedTranscriptVersion = transcriptVersion
        }
        runCatching {
            file.parentFile?.mkdirs()
            file.writeBytes(data)
        }
    }

    /** 当前保留的原始输出回放，以及它在总字节流里的结束偏移（attach 时用来对齐实时输出）。 */
    fun transcriptSnapshot(): Pair<ByteArray, Long> = synchronized(transcriptLock) {
        transcript.toByteArray() to totalBytes
    }

    /** 回放记录里是否已有内容（小窗预览据此决定要不要显示空状态提示）。 */
    val hasHistory: Boolean
        get() = synchronized(transcriptLock) { transcript.size() > 0 }

    /**
     * Append an externally rendered block (e.g. a model-run command echo) to the PTY transcript and
     * forward it to attached listeners, so it renders in the terminal page like native PTY output.
     */
    fun appendEcho(text: String) {
        // 外部回显（模型执行的命令输出）来自非 PTY 管道，行尾通常只有裸 \n；
        // 裸 LF 在终端里只换行不回列，下一行会接着上一行的结束列画，出现阶梯状右移 /
        // 贴右折行的错乱。这里统一补成 CRLF，保证始终从第 0 列起、按终端列宽折行渲染。
        val bytes = normalizeTerminalLineEndings(text).toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return
        val end = appendTranscript(bytes, bytes.size)
        deliver(bytes, bytes.size, end)
    }

    // ───────────── 输出订阅 ─────────────

    fun addOutputListener(listener: TerminalOutputListener) {
        listeners.addIfAbsent(listener)
    }

    fun removeOutputListener(listener: TerminalOutputListener) {
        listeners.remove(listener)
    }

    private fun deliver(bytes: ByteArray, length: Int, endOffset: Long) {
        if (length <= 0 || listeners.isEmpty()) return
        val payload = bytes.copyOf(length)
        for (listener in listeners) {
            runCatching { listener.onOutput(payload, endOffset) }
        }
    }

    // ───────────── 生命周期 ─────────────

    fun start() {
        val launch: Boolean
        synchronized(startLock) {
            launch = !booted
            if (launch) {
                booted = true
                everStarted = true
            }
        }
        if (!launch) return
        main.post {
            started = true
            starting = true
        }
        scope.launch { spawnShell() }
    }

    /** 回到前台 / 切回会话时恢复：只有用户打开过终端的会话才重建 shell，未打开过的交给终端页就绪后再拉起。 */
    fun resumeIfStarted() {
        if (everStarted) start()
    }

    /**
     * 释放 shell 进程（会话切走 / 退到后台时调用）：结束进程并保存回放。
     * 不销毁 scope，同一个 TerminalSession 可以反复拉起。
     */
    fun releaseShell() {
        saveTranscript(force = true)
        val token: Int
        synchronized(startLock) {
            runCatching { stdin?.close() }
            runCatching { process?.destroy() }
            stdin = null
            process = null
            token = ++shellSerial
            booted = false
        }
        main.post {
            // 已经又拉起了新 shell（token 过期）时，不能再用这次释放的结果去覆盖新状态。
            if (shellSerial == token) {
                running = false
                started = false
                starting = false
            }
        }
    }

    /** 草稿会话转正：结束 shell、把工作目录整体搬到新位置，下次 start() 在新目录重建 shell。 */
    fun relocate(newDir: File, newTranscript: File?) {
        releaseShell()
        runCatching {
            if (workDir.absolutePath != newDir.absolutePath) {
                newDir.parentFile?.mkdirs()
                if (newDir.exists()) newDir.deleteRecursively()
                if (workDir.exists()) {
                    workDir.renameTo(newDir)
                } else {
                    newDir.mkdirs()
                }
            }
        }
        workDir = newDir
        transcriptFile = newTranscript
        // 没被前台终端拉起过的会话不要在这里抢跑：否则会以默认 80×24 早产一个 shell，打开终端时再 resize 就让 mksh 吐出废弃提示符。
        if (everStarted) start()
    }

    /**
     * 项目会话草稿转正：只迁移终端回放存档（transcript），绝不移动 / 清空工作目录本身
     * ——项目会话的 workDir 是项目文件夹，不属于草稿会话目录。
     */
    fun rekeyTranscript(newDir: File, newTranscript: File?) {
        releaseShell()
        runCatching { saveTranscript(force = true) }
        runCatching {
            val old = transcriptFile
            if (newTranscript != null && old != null && old.absolutePath != newTranscript.absolutePath) {
                newDir.mkdirs()
                if (newTranscript.exists()) newTranscript.delete()
                if (old.isFile) {
                    if (!old.renameTo(newTranscript)) {
                        old.copyTo(newTranscript, overwrite = true)
                        old.delete()
                    }
                }
            }
        }
        transcriptFile = newTranscript
        if (everStarted) start()
    }

    override fun close() {
        saveTranscript(force = true)
        synchronized(startLock) {
            runCatching { stdin?.close() }
            runCatching { process?.destroy() }
            stdin = null
            process = null
            // 自增序号：旧读线程收尾时不再把已关闭的会话改成「已结束」。
            shellSerial++
            booted = false
        }
        main.post {
            running = false
            started = false
            starting = false
        }
        listeners.clear()
        scope.cancel()
    }

    // ───────────── PTY 进程 ─────────────

    private fun ptyExecutable(): File? {
        val dir = nativeLibraryDir ?: return null
        val file = File(dir, PTY_EXECUTABLE)
        return file.takeIf { it.isFile && it.canExecute() }
    }

    private fun spawnShell() {
        // 这次拉起的代号：期间会话若被释放 / 重启（shellSerial 变了），过期的失败结果不能覆盖新状态。
        val token = synchronized(startLock) { shellSerial }
        val exe = ptyExecutable()
        if (exe == null) {
            failWith("PTY 组件不可用（$PTY_EXECUTABLE 缺失或不可执行）", token)
            return
        }
        val (c, r) = synchronized(startLock) {
            cols.coerceIn(2, 1000) to rows.coerceIn(2, 1000)
        }
        val p: Process = try {
            workDir.mkdirs()
            shell.prepare()
            val spec = shell.spec(workDir, nativeLibraryDir)
            ProcessBuilder(listOf(exe.absolutePath, r.toString(), c.toString(), "--") + spec.args)
                .directory(spec.cwd)
                .redirectErrorStream(true)
                .apply {
                    environment().apply {
                        putAll(spec.env)
                    }
                }
                .start()
        } catch (e: Exception) {
            failWith("无法启动终端：${e.message ?: e.javaClass.simpleName}", token)
            return
        }
        val serial: Int
        synchronized(startLock) {
            runCatching { stdin?.close() }
            runCatching { process?.let { if (it !== p) it.destroy() } }
            serial = ++shellSerial
            process = p
            stdin = p.outputStream
        }
        val hasHistory = synchronized(transcriptLock) { transcript.size() > 0 }
        if (hasHistory) {
            // 恢复的历史画面之后另起一行，新 shell 的提示符不会叠在旧内容上。
            // 就绪横幅只在第一次拉起 shell（回放记录为空）时打一条；重连 / 切回重拉 / 应用重启都不再重复打印。
            val breakBytes = RESTART_BREAK
            val end = appendTranscript(breakBytes, breakBytes.size)
            deliver(breakBytes, breakBytes.size, end)
        } else {
            // 首次启动横幅：打一行「● Vapor Terminal  <shell 管线> · PTY 就绪 · 列×行」。
            // 在启动读线程之前写入回放并推给 xterm：顺序固定是横幅 → shell 提示符，画面立刻有内容，
            // 同时也验证了输出通道（横幅 → 回放记录 → WebView → xterm 渲染）是通的。
            val banner = welcomeBanner(c, r)
            val bannerEnd = appendTranscript(banner, banner.size)
            deliver(banner, banner.size, bannerEnd)
        }
        main.post {
            if (shellSerial == serial) {
                failMessage = null
                started = true
                running = true
                starting = false
            }
        }
        thread(name = "vapor-pty-reader-$serial", isDaemon = true) {
            readLoop(p, serial)
        }
    }

    /** 终端启动默认横幅：Vapor 绿点 + 当前 shell 管线（终端自己的实现路径）+ 网格尺寸，一行结束。 */
    private fun welcomeBanner(cols: Int, rows: Int): ByteArray {
        val line = buildString {
            append("\u001b[38;2;61;220;132m● Vapor Terminal\u001b[0m")
            append(" \u001b[38;2;142;142;142m")
            append(shell.welcomeLine.ifBlank { "PTY 会话" })
            append(" · PTY 就绪 · ")
            append(cols).append("×").append(rows)
            append("\u001b[0m\r\n")
        }
        return line.toByteArray(Charsets.UTF_8)
    }

    private fun failWith(message: String, token: Int) {
        main.post {
            if (shellSerial != token) return@post
            started = true
            running = false
            starting = false
            failMessage = message
        }
    }

    private fun readLoop(p: Process, serial: Int) {
        val chunk = ByteArray(8192)
        try {
            p.inputStream.use { input ->
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    if (n == 0) continue
                    val end = appendTranscript(chunk, n)
                    deliver(chunk, n, end)
                }
            }
        } catch (_: Exception) {
        }
        saveTranscript()
        main.post {
            if (shellSerial == serial) {
                running = false
                started = true
                starting = false
            }
        }
    }

    // ───────────── 输入 / 尺寸 / 操作 ─────────────

    private fun enqueueFrames(frames: ByteArray) {
        if (frames.isEmpty()) return
        scope.launch(inputDispatcher) {
            synchronized(inputLock) {
                val out = stdin
                if (out == null || process?.isAlive != true) return@launch
                runCatching {
                    out.write(frames)
                    out.flush()
                }
            }
        }
    }

    /** 把 xterm 产生的输入字节写回 PTY（用户按键、粘贴、IME 上屏都会走这里）。 */
    fun sendBytes(payload: ByteArray) {
        if (payload.isEmpty()) return
        enqueueFrames(PtyWire.data(payload))
    }

    /** 界面网格尺寸变化：记录新尺寸并给 PTY 发窗口尺寸帧（SIGWINCH）。 */
    fun resize(newCols: Int, newRows: Int) {
        val c = newCols.coerceIn(2, 1000)
        val r = newRows.coerceIn(2, 1000)
        val changed = synchronized(startLock) {
            if (c == cols && r == rows) {
                false
            } else {
                cols = c
                rows = r
                true
            }
        }
        if (!changed) return
        if (process?.isAlive == true) enqueueFrames(PtyWire.resize(r, c))
    }

    /** 中断当前前台进程：向 PTY 写入 Ctrl+C；shell 已退出则原地重新拉起。 */
    fun interrupt() {
        if (process?.isAlive == true) {
            sendBytes(byteArrayOf(3))
        } else {
            reconnect()
        }
    }

    /** 清屏：shell 在跑时执行 clear，否则直接向终端发清屏序列（并记入回放）。 */
    fun clear() {
        if (process?.isAlive == true) {
            sendBytes("clear\r".toByteArray())
        } else {
            val bytes = CLEAR_SCREEN
            val end = appendTranscript(bytes, bytes.size)
            deliver(bytes, bytes.size, end)
        }
    }

    /** 进程退出 / 失联后重连：收掉旧进程，按当前尺寸重新拉起 shell。 */
    fun reconnect() {
        synchronized(startLock) {
            runCatching { stdin?.close() }
            runCatching { process?.destroy() }
            stdin = null
            process = null
            shellSerial++
            booted = true
        }
        main.post {
            running = false
            started = true
            starting = true
            failMessage = null
        }
        scope.launch { spawnShell() }
    }

    private companion object {
        const val PTY_EXECUTABLE = "libvapor_pty.so"
        const val DEFAULT_COLS = 80
        const val DEFAULT_ROWS = 24
        const val MAX_TRANSCRIPT_BYTES = 256 * 1024
        val RESTART_BREAK = "\r\n".toByteArray()
        val CLEAR_SCREEN = "\u001b[2J\u001b[H".toByteArray()
    }
}

/**
 * 把文本里的裸 LF（前面没有 CR 的 `\n`）补成 `\r\n`，已有的 `\r\n` 原样保留。
 * 非 PTY 管道捕获的命令输出全是 `\n` 行尾，直接写进 xterm 会让光标只下移不回列，
 * 后续行接着上一行结束列继续画，表现为整屏阶梯状错位；统一成 CRLF 后每行都从第 0 列开始。
 */
internal fun normalizeTerminalLineEndings(text: String): String {
    if (!text.contains('\n')) return text
    val out = StringBuilder(text.length + 16)
    for (i in text.indices) {
        val c = text[i]
        if (c == '\n' && (i == 0 || text[i - 1] != '\r')) out.append('\r')
        out.append(c)
    }
    return out.toString()
}