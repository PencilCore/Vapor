// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import com.pencilcore.vapor.android.ShizukuGateway
import com.pencilcore.vapor.android.display.host.DisplayHostService
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 虚拟屏 helper 的文本行协议常量（stdio 与 Shizuku Binder 两条通道共用）。 */
internal object HostProtocol {
    const val READY_LINE = "VAPOR_VD_READY"
    const val RESULT_PREFIX = "VAPOR_VD_RESULT:"
    /** 启动 / 连接 / 握手的总超时。 */
    const val START_TIMEOUT_MS = 10_000L
}

/**
 * 虚拟屏 helper 的传输通道抽象：上层 [DisplayHostClient] 只依赖「写 JSON 行 + 收到 JSON 行回调」，
 * 不关心底层是 root su 子进程管道还是 Shizuku UserService 的 Binder 事务。
 *
 * 约定：
 * - [start] 同步完成启动/连接与握手（READY），返回 null 表示就绪，否则为中文失败原因；只在 IO 线程调用；
 * - [onLine] 可能来自任意线程（管道读线程 / Shizuku 回调线程），内容与 helper 的 stdout 行一致；
 * - [onDead] 在通道意外断开时回调（[close] 主动关闭不应触发），回调线程可能是主线程，禁止在其中抢会长持的锁。
 */
internal interface HostTransport {
    /** 通道名（用于日志与错误提示）："root" / "shizuku"。 */
    val label: String
    val isAlive: Boolean
    /** 通道自带的诊断信息（helper stderr 尾部、连接失败原因等）。 */
    val detail: String get() = ""
    fun start(): String?
    fun writeLine(line: String): Boolean
    /** 单向实时触控流：默认与普通请求共用管道，Shizuku 通道可走独立 oneway 事务。 */
    fun writeTouch(line: String): Boolean = writeLine(line)
    fun close()
}

/**
 * root 通道：`su -c "CLASSPATH=<apk> app_process /system/bin ...DisplayHostMain <pkg> <userId>"` + stdio 管道。
 * 逻辑与原 [DisplayHostClient.startLocked] 完全一致，只是从客户端里抽出来独立成类。
 */
internal class ProcessTransport(
    private val apkPath: String,
    private val pkg: String,
    private val userId: Int,
    private val suBinary: String,
    private val onLine: (String) -> Unit,
    private val onDead: (HostTransport) -> Unit,
) : HostTransport {
    override val label: String = "root"

    @Volatile
    private var process: Process? = null

    @Volatile
    private var writer: PrintWriter? = null

    @Volatile
    private var stderrTail: String = ""

    override val detail: String
        get() = stderrTail

    override val isAlive: Boolean
        get() = runCatching { process?.isAlive == true }.getOrDefault(false)

    override fun start(): String? {
        close()
        val cmd = "CLASSPATH='$apkPath' app_process /system/bin com.pencilcore.vapor.android.display.host.DisplayHostMain $pkg $userId"
        val p: Process = try {
            ProcessBuilder(suBinary, "-c", cmd).redirectErrorStream(false).start()
        } catch (t: Throwable) {
            return "无法执行 su（$suBinary）：${t.message ?: t.javaClass.simpleName}"
        }
        val reader = try {
            BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))
        } catch (t: Throwable) {
            runCatching { p.destroy() }
            return "无法读取 helper 输出：${t.message}"
        }
        val errReader = runCatching { BufferedReader(InputStreamReader(p.errorStream, Charsets.UTF_8)) }.getOrNull()
        writer = PrintWriter(p.outputStream.bufferedWriter(Charsets.UTF_8), false)
        process = p
        var tail = ""
        var lastErr = ""
        val errTail = StringBuilder()
        errReader?.let { er ->
            thread(name = "vapor-vd-stderr", isDaemon = true) {
                try {
                    val buf = CharArray(512)
                    while (true) {
                        val n = er.read(buf)
                        if (n < 0) break
                        if (errTail.length < 2000) errTail.append(buf, 0, n)
                    }
                } catch (_: Throwable) {
                }
                lastErr = errTail.toString()
                stderrTail = lastErr
            }
        }
        val started = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - started < HostProtocol.START_TIMEOUT_MS) {
            val line = runCatching { reader.readLine() }.getOrNull()
            if (line == null) {
                runCatching { p.waitFor(200, TimeUnit.MILLISECONDS) }
                break
            }
            tail = (tail + "\n" + line).takeLast(400)
            if (line.trim() == HostProtocol.READY_LINE) break
        }
        if (!tail.contains(HostProtocol.READY_LINE)) {
            val errText = if (lastErr.isNotBlank()) lastErr else stderrTail
            val message = buildString {
                append(tail.trim().take(300))
                if (errText.isNotBlank()) append(" | ").append(errText.trim().take(300))
                if (isEmpty()) append("helper 未在 ${HostProtocol.START_TIMEOUT_MS / 1000} 秒内就绪")
            }
            val dead = process
            close()
            if (dead != null) runCatching { dead.destroy() }
            stderrTail = message
            return message
        }
        thread(name = "vapor-vd-reader", isDaemon = true) {
            try {
                while (true) {
                    val line = reader.readLine() ?: break
                    onLine(line)
                }
            } catch (_: Throwable) {
            }
            if (process === p) {
                process = null
                onDead(this)
            }
        }
        return null
    }

    override fun writeLine(line: String): Boolean {
        val w = writer ?: return false
        if (!isAlive) return false
        return runCatching {
            w.println(line)
            w.flush()
            true
        }.getOrDefault(false)
    }

    override fun close() {
        val p = process
        process = null
        writer?.close()
        writer = null
        if (p != null) runCatching { p.destroy() }
    }
}

/**
 * Shizuku 通道：把 [DisplayHostService] 作为 Shizuku UserService 绑定到独立进程（shell uid 2000 或 root uid 0）。
 * - 连接由 Shizuku 回调（主线程派发），所以 [start] 只在 IO 线程调用并带超时等待，绝不占用主线程；
 * - 普通请求走同步 Binder 事务（[DisplayHostService.TX_REQUEST]），由单线程 executor 串行发出以保持 FIFO 顺序，
 *   结果再通过 [onLine] 回送给 [DisplayHostClient] 的既有 req 匹配逻辑（超时语义不变）；
 * - 实时触控流走 oneway 事务（[DisplayHostService.TX_TOUCH]），单独一个线程发出：不与同步请求共用 executor，
 *   避免上一笔取帧请求还在等回包时触控被压在后面；
 * - 服务进程退出 / Shizuku 服务断开时通过 death recipient 与 onServiceDisconnected 回调 [onDead]。
 */
internal class ShizukuHostTransport(
    private val appContext: Context,
    private val onLine: (String) -> Unit,
    private val onDead: (HostTransport) -> Unit,
) : HostTransport {
    override val label: String = "shizuku"

    private val args: Shizuku.UserServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(appContext.packageName, DisplayHostService::class.java.name),
    )
        .daemon(false)
        .tag(SERVICE_TAG)
        .version(SERVICE_VERSION)
        .processNameSuffix(SERVICE_PROCESS_SUFFIX)

    @Volatile
    private var service: IBinder? = null

    @Volatile
    private var dead = true

    @Volatile
    private var lastDetail: String = ""

    @Volatile
    private var connection: ServiceConnection? = null

    @Volatile
    private var executor: ExecutorService? = null

    /** 实时触控流专用的单线程 executor：不与同步请求（等回包）共用，避免触控排在在途的取帧请求后面。 */
    @Volatile
    private var touchExecutor: ExecutorService? = null

    private val deathRecipient = IBinder.DeathRecipient { markDead() }

    override val detail: String
        get() = lastDetail

    // 死亡由 linkToDeath / onServiceDisconnected 主动标记，这里不再每次做 binder ping（触控流会高频调用 isAlive）。
    override val isAlive: Boolean
        get() = !dead && service != null

    override fun start(): String? {
        closeInternal()
        dead = false
        lastDetail = ""
        val status = ShizukuGateway.status(appContext)
        if (status !is ShizukuGateway.Status.Ready) {
            lastDetail = ShizukuGateway.describe(status)
            return lastDetail
        }
        val latch = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && runCatching { binder.pingBinder() }.getOrDefault(false)) {
                    service = binder
                    runCatching { binder.linkToDeath(deathRecipient, 0) }
                }
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                latch.countDown()
                markDead()
            }
        }
        connection = conn
        val bound = runCatching { Shizuku.bindUserService(args, conn) }
        if (bound.isFailure) {
            connection = null
            lastDetail = "绑定 Shizuku 虚拟屏服务失败：${bound.exceptionOrNull()?.message ?: "Shizuku 不可用"}"
            dead = true
            return lastDetail
        }
        val connected = try {
            latch.await(HostProtocol.START_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }
        if (!connected || service == null) {
            cleanupBind()
            lastDetail = if (connected) {
                "Shizuku 虚拟屏服务连接失败（未返回有效服务）"
            } else {
                "连接 Shizuku 虚拟屏服务超时（${HostProtocol.START_TIMEOUT_MS / 1000} 秒）"
            }
            dead = true
            return lastDetail
        }
        executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "vapor-vd-shizuku").apply { isDaemon = true }
        }
        touchExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "vapor-vd-shizuku-touch").apply { isDaemon = true }
        }
        // 握手：第一条 ping 触发 UserService 进程里的一次性 boot（系统 Context / 无障碍通道 / worker 线程）。
        val reply = runCatching {
            transactRequest(JSONObject().put("req", 0).put("op", "ping").toString())
        }.getOrNull()
        val json = reply?.let { line ->
            val payload = if (line.startsWith(HostProtocol.RESULT_PREFIX)) line.substring(HostProtocol.RESULT_PREFIX.length) else line.trim()
            runCatching { JSONObject(payload) }.getOrNull()
        }
        if (json == null || !json.optBoolean("ok", false)) {
            val why = json?.optString("message")?.takeIf { it.isNotBlank() }
                ?: reply?.take(240).orEmpty().ifBlank { "无响应" }
            cleanupBind()
            lastDetail = "Shizuku 虚拟屏服务初始化失败：$why"
            dead = true
            return lastDetail
        }
        return null
    }

    override fun writeLine(line: String): Boolean {
        val ex = executor ?: return false
        if (!isAlive) return false
        return runCatching {
            ex.execute {
                val reply = transactRequest(line)
                if (reply != null) {
                    onLine(reply)
                } else {
                    markDead()
                }
            }
            true
        }.getOrDefault(false)
    }

    override fun writeTouch(line: String): Boolean {
        // 触控走独立线程：同步请求在等 helper 回包时会占住主 executor，触控排后面会明显滞后。
        val ex = touchExecutor ?: return false
        if (!isAlive) return false
        return runCatching {
            ex.execute {
                val b = service ?: return@execute
                runCatching { transactTouch(b, line) }
            }
            true
        }.getOrDefault(false)
    }

    override fun close() {
        closeInternal()
        dead = true
    }

    private fun closeInternal() {
        val ex = executor
        executor = null
        runCatching { ex?.shutdownNow() }
        val tex = touchExecutor
        touchExecutor = null
        runCatching { tex?.shutdownNow() }
        cleanupBind()
    }

    private fun cleanupBind() {
        service?.let { b -> runCatching { b.unlinkToDeath(deathRecipient, 0) } }
        service = null
        val conn = connection
        connection = null
        if (conn != null) runCatching { Shizuku.unbindUserService(args, conn, false) }
    }

    private fun markDead() {
        if (dead) return
        dead = true
        service = null
        onDead(this)
    }

    /** 同步 Binder 事务：返回结果行（`VAPOR_VD_RESULT:{...}`），失败返回 null。 */
    private fun transactRequest(line: String): String? {
        val b = service ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DisplayHostService.DESCRIPTOR)
            data.writeString(line)
            if (!b.transact(DisplayHostService.TX_REQUEST, data, reply, 0)) return null
            reply.readException()
            reply.readString()
        } catch (_: Throwable) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** 单向触控事务：不等回包。 */
    private fun transactTouch(b: IBinder, line: String) {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(DisplayHostService.DESCRIPTOR)
            data.writeString(line)
            b.transact(DisplayHostService.TX_TOUCH, data, null, IBinder.FLAG_ONEWAY)
        } finally {
            data.recycle()
        }
    }

    companion object {
        /** R8 混淆后类名不稳定：Shizuku 用 tag 判定是否为同一个 UserService，必须固定。 */
        const val SERVICE_TAG = "vapor-display-host"
        const val SERVICE_VERSION = 1
        const val SERVICE_PROCESS_SUFFIX = "vdhost"
    }
}