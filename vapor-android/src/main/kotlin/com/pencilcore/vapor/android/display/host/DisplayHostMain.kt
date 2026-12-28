// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display.host

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.hardware.input.InputManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import com.pencilcore.vapor.android.display.DisplayFlags
import com.pencilcore.vapor.android.display.HumanizedInput
import com.pencilcore.vapor.android.display.isSelfVirtualDisplayPackage
import org.json.JSONArray
import org.json.JSONObject
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * 特权虚拟屏宿主，由 Vapor 以 root 身份通过 app_process 启动：
 *
 *   su -c "CLASSPATH=<base.apk> app_process /system/bin \
 *          com.pencilcore.vapor.android.display.host.DisplayHostMain <pkg> <userId>"
 *
 * 启动后切到 system uid(1000)。所有指令（含实时触控流）由 stdin 读入后进同一个 FIFO 队列，由单个 worker 线程
 * 串行处理：注入、取帧、界面树读取与释放不再并发争抢；只有 awaker / drainer 两个轻量定时线程做保活与排空。
 *
 * 协议（JSON 行）：请求带 req / op / owner / budgetMs；响应为 `VAPOR_VD_RESULT:{...}`，带 ok/code/message/attempted。
 * - 画面：ImageReader 由 helper 自建并挂到 VirtualDisplay，App 只通过 capture/frame_info 拉取；
 * - 界面树：helper 内用 UiAutomation（getWindowsOnAllDisplays）读取目标虚拟屏，不依赖 App 的无障碍服务；
 * - 校验：owner 归属、前台包名校验、坐标观察凭据 nonce、按键黑名单、每指令 deadline；虚拟屏自带 ALWAYS_UNLOCKED，锁屏时读写与操作全部放行。
 *
 * 免 root 通道（Shizuku）：同一套运行时由 [DisplayHostService]（Shizuku UserService，shell uid 2000）复用，
 * 传输层从 stdin/stdout 换成 Binder 事务（[submitServiceLine]），JSON 行协议、校验与上层语义完全一致。
 */
object DisplayHostMain {
    private const val TAG = "VaporDisplayHost"
    private const val READY_LINE = "VAPOR_VD_READY"
    private const val RESULT_PREFIX = "VAPOR_VD_RESULT:"
    private const val AWAKE_PERIOD_MS = 4_000L
    /**
     * 保活窗口：一块虚拟屏距上次操作（取帧/读屏/触控）超过这么久，就停止定时 poke PowerManager.userActivity，
     * 让屏幕超时与系统休眠按用户设定生效；下一次有请求进来时由 requireHolder / handleTouch 立刻补一次唤醒。
     */
    private const val AWAKE_KEEP_MS = 45_000L
    /** 虚拟屏自己的显示组休眠后（空闲超时/主屏锁屏不影响它，但它自己会到点休眠）被显式唤醒时，最多等它亮起这么久。 */
    private const val AWAKE_TURN_ON_WAIT_MS = 400L
    /**
     * 绑定到虚拟屏显示组的亮屏唤醒锁超时：比保活窗口略长。只要 AWAKE_KEEP_MS 内有操作，
     * 每 4 秒一次的 ensureAwake 会重新 acquire 刷新超时；空闲超时后自动释放，让该显示组照常休眠。
     */
    private const val AWAKE_WAKE_LOCK_TIMEOUT_MS = AWAKE_KEEP_MS + AWAKE_PERIOD_MS * 2
    /** 最后一块虚拟屏释放后，空闲这么久就自动退出 helper 进程（留足时间给连续 open/recall，避免退出竞态）。 */
    private const val IDLE_EXIT_MS = 30_000L
    /** 未指定刷新率时的默认值：30Hz 省电档。 */
    private const val DEFAULT_REFRESH_RATE_HZ = 30f
    private const val USER_ACTIVITY_EVENT_TOUCH = 2
    private const val INJECT_MODE_ASYNC = 0
    private const val INJECT_MODE_WAIT_FOR_FINISH = 2
    private const val WAKE_REASON_APPLICATION = 2
    private const val DEFAULT_BUDGET_MS = 8_000L
    /** 坐标观察凭据（nonce）的有效期：3 分钟。模型看完整棵界面树再决定动作的思考时间常常超过 30 秒，太短会逼它反复重新读屏。 */
    private const val OBS_NONCE_TTL_MS = 180_000L
    private const val RELEASE_DRAIN_TIMEOUT_MS = 1_000L
    private const val LAUNCH_CONFIRM_TIMEOUT_MS = 4_000L
    private const val DRAIN_IDLE_MS = 2_000L
    /**
     * 主屏散落任务回收轮询间隔：有虚拟屏会话时才轮询，把托管应用在 display 0 上新开出来的任务
     * （典型：虚拟屏里的聊天应用打开小程序，AppBrand 任务被系统默认放到主屏）在出现后尽快搬回虚拟屏。
     */
    private const val STRAY_RECLAIM_INTERVAL_MS = 100L
    /** 没有任何虚拟屏时的轮询间隔（只做一次空 Map 判断，开销可忽略）。 */
    private const val STRAY_RECLAIM_IDLE_MS = 500L
    /** 同一个任务搬迁失败后的冷却时间，避免每个 tick 都重复打 binder。 */
    private const val STRAY_RECLAIM_RETRY_MS = 1_000L
    private const val OP_SHUTDOWN = "__shutdown__"
    private const val OP_IDLE_CHECK = "__idle_check__"
    /** Shizuku 的 ADB 后端（shell 身份）uid。 */
    private const val SHELL_UID = 2000
    /** shell uid 建屏时 Context.getPackageName() 必须是它，否则 DisplayManagerService 校验 callingUid 失败。 */
    private const val SHELL_PACKAGE = "com.android.shell"
    /** Shizuku UserService 模式下一次同步请求最多等 helper 多久（大于单条指令 60 秒预算上限）。 */
    private const val SERVICE_REPLY_TIMEOUT_MS = 70_000L

    /** 只允许传到虚拟屏的按键（黑名单外）：电源、音量、相机、休眠等会改变整机状态，一律拒绝。 */
    private val FORBIDDEN_KEYS = setOf(
        KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_CAMERA,
        KeyEvent.KEYCODE_SLEEP,
    )

    /** 包名格式：至少两段（如 com.example.app），拒绝空白/通配/路径字符。 */
    private val PACKAGE_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /** 指令级失败：code 走稳定错误码，attempted 标记是否已经向虚拟屏注入过动作（客户端据此提示「可能已执行」）。 */
    private class HostFault(
        val code: String,
        val detail: String? = null,
        val extra: JSONObject? = null,
        val attempted: Boolean = false,
    ) : Exception(code)

    private class Ctx(
        val req: JSONObject,
        val base: JSONObject,
        val owner: String,
        val deadline: Long,
    ) {
        fun remaining(): Long = deadline - SystemClock.uptimeMillis()
    }

    /** 一笔正在进行中的流式触控（按下 → 移动… → 抬起/取消），按 displayId 记录。只在 touch 线程读写，release 时跨线程移除。 */
    private class TouchState(
        val downTime: Long,
        @Volatile var lastX: Float,
        @Volatile var lastY: Float,
    )

    /** 只在 worker 线程写、其它线程读，用并发 Map。 */
    private val displays = ConcurrentHashMap<Int, HostDisplay>()
    /** 已成功释放的虚拟屏 → 原 owner：release 幂等重试时返回收据而不是 NO_SUCH_DISPLAY。 */
    private val releasedOwners = java.util.Collections.synchronizedMap(object : LinkedHashMap<Int, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?): Boolean = size > 16
    })
    private val touchStates = ConcurrentHashMap<Int, TouchState>()
    /** 队列元素：stdio 模式只带 req（处理完打印回包）；Shizuku UserService 模式带 reply，处理完直接完成 future。 */
    private class WorkItem(val req: JSONObject, val reply: java.util.concurrent.CompletableFuture<JSONObject>? = null)
    /** 命令请求队列：建屏 / 读屏 / 截图 / 输入等，按 FIFO 单线程处理。 */
    private val queue = LinkedBlockingQueue<WorkItem>()
    /**
     * 预览取帧专用队列：UI 实时预览每 33ms 拉一帧，单独一个线程处理，
     * 不和命令队列（读界面树 / 健康检查 / 模型截图）以及触控流互相堵队。
     */
    private val previewQueue = LinkedBlockingQueue<WorkItem>()
    /**
     * 实时触控流专用队列：拖动时每 16ms 一条 move，独立线程按序注入，
     * 不再排在预览 JPEG 编码 / 读屏等慢指令后面（之前单 FIFO 队列下拖拽越拖越滞后）。
     */
    private val touchQueue = LinkedBlockingQueue<JSONObject>()
    private val bootLock = Any()
    @Volatile
    private var booted = false
    @Volatile
    private var worker: Thread? = null
    @Volatile
    private var previewWorker: Thread? = null
    @Volatile
    private var touchWorker: Thread? = null
    @Volatile
    private var reclaimThread: Thread? = null
    /** 任务栈监听器发出的唤醒信号：主屏任务有变化就立刻扫一次，不必等轮询间隔。 */
    private val reclaimSignal = java.util.concurrent.Semaphore(0)
    /** 同一 (taskId, displayId) 最近一次尝试搬迁的时间（uptimeMillis）。 */
    private val strayReclaimAttempts = ConcurrentHashMap<String, Long>()
    @Volatile
    private var serviceCtx: Context? = null
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "vapor-vd-awake").apply { isDaemon = true }
    }
    private val drainer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "vapor-vd-drain").apply { isDaemon = true }
    }
    private val outLock = Any()
    private val idleLock = Any()
    private var idleScheduled = false
    private var idleFuture: ScheduledFuture<*>? = null
    private val nonceRandom = java.security.SecureRandom()

    @Volatile
    private var systemCtx: Context? = null

    @Volatile
    private var treeAccess: HostTreeAccess? = null

    @Volatile
    private var atmCache: Any? = null

    @Volatile
    private var packageNameForLog = "vapor"

    /** 模型输入文字临时借用系统剪贴板时，用户原剪贴板的快照（借用前保存，restore_clipboard 归还）。 */
    private var clipboardBackup: android.content.ClipData? = null
    /** 最近一次由本 helper 写进剪贴板的模型文字；用来判断剪贴板是否仍被我们占用，避免覆盖用户新复制的内容。 */
    private var clipboardInjectedText: String? = null
    private val clipboardLock = Any()

    /** Shizuku UserService 路径：把 Shizuku 传入的 Context 交给运行时（stdio 路径不需要）。 */
    @JvmStatic
    fun attachServiceContext(context: Context?) {
        serviceCtx = context
    }

    /** 一次性初始化（幂等）：隐藏 API 豁免 / 降权 / 系统 Context / 无障碍通道 / 定时器 / worker 线程。 */
    private fun doBoot(pkg: String, hostContext: Context?): String? {
        if (booted) return null
        return try {
            packageNameForLog = pkg.ifBlank { "vapor" }
            exemptHiddenApis()
            if (android.os.Looper.getMainLooper() == null) android.os.Looper.prepareMainLooper()
            if (Process.myUid() == Process.ROOT_UID) {
                runCatching { Os.setuid(Process.SYSTEM_UID) }
            }
            val base = hostContext ?: resolveSystemContext()
            systemCtx = resolvePrivilegedContext(base)
            treeAccess = systemCtx?.let { runCatching { HostTreeAccess(it) }.getOrNull() }
            startReaderDrain()
            if (worker == null) {
                worker = Thread({ workerLoop() }, "vapor-vd-worker").apply { isDaemon = true; start() }
            }
            if (previewWorker == null) {
                previewWorker = Thread({ previewWorkerLoop() }, "vapor-vd-preview").apply { isDaemon = true; start() }
            }
            if (touchWorker == null) {
                touchWorker = Thread({ touchLoop() }, "vapor-vd-touch").apply { isDaemon = true; start() }
            }
            if (reclaimThread == null) {
                reclaimThread = Thread({ reclaimLoop() }, "vapor-vd-reclaim").apply { isDaemon = true; start() }
            }
            activityTaskManager()?.let { registerReclaimListener(it) }
            booted = true
            null
        } catch (t: Throwable) {
            val cause = unwrap(t)
            val detail = cause.javaClass.simpleName + ": " + (cause.message ?: "")
            if (ctxError == null) ctxError = detail
            detail
        }
    }

    /**
     * 建屏/读屏用的 Context：
     * - root 通道（su 起进程后已降到 system uid 1000）：系统 Context 的包名 "android" 与调用 uid 匹配，保持原样；
     * - Shizuku 的 ADB 后端（shell uid 2000）：DisplayManagerService 会校验 callingUid 与包名一致，
     *   必须让 Context.getPackageName() 返回 "com.android.shell"（只包一层 ContextWrapper，其余能力仍走原 Context）。
     */
    private fun resolvePrivilegedContext(base: Context?): Context? {
        if (base == null) return null
        if (Process.myUid() != SHELL_UID) return base
        return object : android.content.ContextWrapper(base) {
            override fun getPackageName(): String = SHELL_PACKAGE
        }
    }

    /**
     * Shizuku UserService 路径：处理一条 JSON 行并同步返回结果行（与 stdio 模式的输出格式完全一致）。
     * touch / shutdown 这类单向指令只入队、返回空串。
     */
    @JvmStatic
    fun submitServiceLine(line: String): String {
        if (line.isBlank()) return ""
        if (line.length > 2_000_000) return ""
        val parsed = runCatching { JSONObject(line) }.getOrNull()
            ?: return RESULT_PREFIX + JSONObject().put("ok", false).put("code", "BAD_JSON").toString()
        ensureServiceBooted()?.let { err ->
            return RESULT_PREFIX + JSONObject().put("req", parsed.optInt("req", -1)).put("ok", false)
                .put("code", "HOST_FATAL").put("message", err).toString()
        }
        val op = parsed.optString("op")
        if (op == "touch") {
            // 实时触控流走独立队列（独立线程按序注入），不排在建屏/读屏/预览取帧后面。
            touchQueue.put(parsed)
            return ""
        }
        if (op == OP_SHUTDOWN) {
            queue.put(WorkItem(parsed))
            return ""
        }
        val future = java.util.concurrent.CompletableFuture<JSONObject>()
        val item = WorkItem(parsed, future)
        if (isPreviewCapture(parsed)) previewQueue.put(item) else queue.put(item)
        val response = try {
            future.get(SERVICE_REPLY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            JSONObject().put("req", parsed.optInt("req", -1)).put("ok", false)
                .put("code", "HOST_TIMEOUT").put("message", "helper 处理超时")
        }
        return RESULT_PREFIX + response.toString()
    }

    private fun ensureServiceBooted(): String? {
        if (booted) return null
        synchronized(bootLock) {
            if (booted) return null
            val ctx = serviceCtx
            return doBoot(ctx?.packageName ?: "vapor", ctx)
        }
    }

    @JvmStatic
    fun requestServiceShutdown() {
        queue.put(WorkItem(JSONObject().put("op", OP_SHUTDOWN)))
    }

    /** Shizuku 销毁 UserService 时调用：释放全部虚拟屏后退出进程。 */
    @JvmStatic
    fun destroyService() {
        runCatching { releaseAll() }
        exitProcess(0)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val bootErr = synchronized(bootLock) {
                if (booted) null else doBoot(args.getOrNull(0) ?: "vapor", null)
            }
            if (bootErr != null) {
                printLine(RESULT_PREFIX + JSONObject().put("ok", false).put("code", "HOST_FATAL").put("message", bootErr).toString())
                return
            }
            printLine(READY_LINE)

            // 读入与处理解耦：触控流 / 预览取帧各走各的专用队列，其余命令进 FIFO 队列由 worker 串行处理；
            // EOF 时投递 shutdown 标记让 worker 收尾后退出。
            val input = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
            while (true) {
                val line = input.readLine() ?: break
                if (line.isBlank()) continue
                if (line.length > 2_000_000) continue
                val parsed = runCatching { JSONObject(line) }.getOrNull()
                if (parsed == null) {
                    printLine(RESULT_PREFIX + JSONObject().put("ok", false).put("code", "BAD_JSON").toString())
                    continue
                }
                val op = parsed.optString("op")
                when {
                    op == "touch" -> touchQueue.put(parsed)
                    isPreviewCapture(parsed) -> previewQueue.put(WorkItem(parsed))
                    else -> queue.put(WorkItem(parsed))
                }
            }
            queue.put(WorkItem(JSONObject().put("op", OP_SHUTDOWN)))
            worker?.join(4_000L)
        } catch (t: Throwable) {
            printLine(RESULT_PREFIX + JSONObject().put("ok", false).put("code", "HOST_FATAL").put("message", t.message ?: t.javaClass.simpleName))
        } finally {
            runCatching { releaseAll() }
            exitProcess(0)
        }
    }

    /** 预览轮询取帧（freshOnly=true 且不带 observe）走专用线程；模型截图/建屏等仍走命令 worker。 */
    private fun isPreviewCapture(req: JSONObject): Boolean =
        req.optString("op") == "capture" && req.optBoolean("freshOnly", false) && !req.optBoolean("observe", false)

    /** 处理一条命令并回包（stdio 模式直接打印；Shizuku 模式完成 future）。可在任意 worker 线程调用。 */
    private fun handleWorkItem(item: WorkItem) {
        val req = item.req
        val response = runCatching { handleLine(req) }.getOrElse { t ->
            val cause = unwrap(t)
            JSONObject().put("req", req.optInt("req", -1)).put("ok", false)
                .put("code", "HANDLER_ERROR").put("message", cause.message ?: cause.javaClass.simpleName)
        }
        val reply = item.reply
        if (reply != null) reply.complete(response) else printLine(RESULT_PREFIX + response.toString())
        scheduleIdleExitIfEmpty()
    }

    private fun workerLoop() {
        while (true) {
            val item = queue.take()
            val req = item.req
            val op = req.optString("op")
            when (op) {
                OP_SHUTDOWN -> {
                    releaseAll()
                    runCatching { item.reply?.complete(JSONObject().put("ok", true)) }
                    exitProcess(0)
                }
                OP_IDLE_CHECK -> {
                    if (displays.isEmpty()) {
                        releaseAll()
                        exitProcess(0)
                    } else {
                        synchronized(idleLock) {
                            idleScheduled = false
                            idleFuture = null
                        }
                    }
                }
                // 兜底分流：正常入队点已直接进专用队列，这里防止还有遗漏的入队路径落进命令队列。
                "touch" -> touchQueue.put(req)
                else -> if (isPreviewCapture(req)) previewQueue.put(item) else handleWorkItem(item)
            }
        }
    }

    /** 预览取帧线程：只处理 UI 实时预览的 freshOnly capture，不阻塞命令与触控。 */
    private fun previewWorkerLoop() {
        while (true) {
            val item = previewQueue.take()
            handleWorkItem(item)
        }
    }

    /** 实时触控线程：按 FIFO 顺序注入触摸事件，不和取帧/读屏抢同一个队列。 */
    private fun touchLoop() {
        while (true) {
            val req = touchQueue.take()
            runCatching { handleTouch(req) }
        }
    }

    private fun printLine(line: String) {
        synchronized(outLock) {
            println(line)
            System.out.flush()
        }
    }

    private fun exemptHiddenApis() {
        runCatching {
            HiddenApiBypass.addHiddenApiExemptions("Landroid/", "Lcom/android/")
        }
    }

    @Volatile
    private var ctxError: String? = null

    private fun resolveSystemContext(): Context? = try {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("systemMain").invoke(null)
        val ctx = at.getMethod("getSystemContext").invoke(thread) as? Context
        if (ctx == null) ctxError = "getSystemContext returned null (thread=$thread)"
        ctx
    } catch (t: Throwable) {
        val cause = unwrap(t)
        ctxError = cause.javaClass.name + ": " + (cause.message ?: "")
        null
    }

    // ---------- 协议分发 ----------

    private fun handleLine(request: JSONObject): JSONObject {
        val reqId = request.optInt("req", -1)
        val op = request.optString("op")
        val base = JSONObject().put("req", reqId)
        val owner = request.optString("owner").trim()
        val budgetMs = request.optLong("budgetMs", DEFAULT_BUDGET_MS)
        val ctx = Ctx(request, base, owner, SystemClock.uptimeMillis() + budgetMs.coerceIn(100L, 60_000L))
        return try {
            dispatch(ctx, op)
        } catch (f: HostFault) {
            val out = base.put("ok", false).put("code", f.code)
            f.detail?.takeIf { it.isNotBlank() }?.let { out.put("message", it) }
            if (f.attempted) out.put("attempted", true)
            f.extra?.let { extra -> extra.keys().forEach { k -> out.put(k, extra.opt(k)) } }
            out
        }
    }

    private fun dispatch(ctx: Ctx, op: String): JSONObject = when (op) {
        "ping" -> ctx.base.put("ok", true).put("uid", Process.myUid()).put("sdk", Build.VERSION.SDK_INT).put("displays", idsJson())
        "list" -> ctx.base.put("ok", true).put("displays", idsJson())
        "create" -> handleCreate(ctx)
        "resize" -> handleResize(ctx)
        "release" -> handleRelease(ctx)
        "launch" -> handleLaunch(ctx)
        "tap" -> handleTap(ctx)
        "swipe" -> handleSwipe(ctx)
        "key" -> handleKey(ctx)
        "text" -> handleText(ctx)
        "set_clipboard" -> handleSetClipboard(ctx)
        "restore_clipboard" -> handleRestoreClipboard(ctx)
        "delete_text" -> handleDeleteText(ctx)
        "wake" -> handleWake(ctx)
        "move_to_main" -> handleMoveToMain(ctx)
        "move_to_display" -> handleMoveToDisplay(ctx)
        "task_location" -> handleTaskLocation(ctx)
        "capture" -> handleCapture(ctx)
        "frame_info" -> handleFrameInfo(ctx)
        "ui" -> handleUi(ctx)
        "capture_input_field" -> handleCaptureInputField(ctx)
        "set_text" -> handleSetText(ctx, clear = false)
        "clear_text" -> handleSetText(ctx, clear = true)
        "click_paste" -> handleClickPaste(ctx)
        "window_count" -> handleWindowCount(ctx)
        else -> ctx.base.put("ok", false).put("code", "UNKNOWN_OP")
    }

    private fun idsJson(): JSONArray {
        val arr = JSONArray()
        displays.keys.sorted().forEach { arr.put(it) }
        return arr
    }

    private fun requireHolder(ctx: Ctx): HostDisplay {
        val displayId = ctx.req.optInt("displayId", -1)
        val holder = displays[displayId]
            ?: throw HostFault("NO_SUCH_DISPLAY", "虚拟屏 $displayId 不存在或已释放")
        if (ctx.owner.isEmpty() || holder.owner != ctx.owner) {
            throw HostFault("OWNER_MISMATCH", "虚拟屏 $displayId 不属于当前会话（owner 校验失败）")
        }
        // 有操作进来：刷新「正在使用」时间，并在上次保活已过期时立刻补一次唤醒（空闲休眠后第一次请求也能正常出帧）。
        val now = SystemClock.uptimeMillis()
        holder.noteUsed(now)
        ensureAwake(holder, now)
        return holder
    }

    private fun newNonce(): String =
        java.lang.Long.toHexString(nonceRandom.nextLong()) + java.lang.Long.toHexString(nonceRandom.nextLong())

    // ---------- 生命周期 ----------

    private fun handleCreate(ctx: Ctx): JSONObject {
        val req = ctx.req
        val base = ctx.base
        val sdk = Build.VERSION.SDK_INT
        if (sdk < DisplayFlags.MIN_SDK) {
            throw HostFault("UNSUPPORTED_SDK", "后台虚拟屏需要 Android 14（API 34）及以上系统（当前 API $sdk）")
        }
        if (ctx.owner.isEmpty()) throw HostFault("BAD_ARGS", "缺少 owner（会话归属标识）")
        val ctxSys = systemCtx ?: throw HostFault("NO_CONTEXT", ctxError ?: "system context is null")
        val width = req.optInt("width").coerceIn(320, 4096)
        val height = req.optInt("height").coerceIn(320, 4096)
        val dpi = req.optInt("dpi").coerceIn(120, 960)
        val refreshRate = req.optDouble("refreshRate", 0.0).toFloat()
        val trusted = req.optBoolean("trusted", true)
        // public=false 为最小权限兜底（非 root 通道缺少 ADD_TRUSTED_DISPLAY 等权限时的最后一级降级）
        val wantPublic = req.optBoolean("public", true)

        val resolution = DisplayFlags.build(sdk, trusted, wantPublic)
        if (resolution.unresolved.isNotEmpty()) {
            throw HostFault(
                "DISPLAY_UNSUPPORTED",
                "系统缺少后台虚拟屏必需标志位：${resolution.unresolved.joinToString(",")}（系统版本 API $sdk）",
            )
        }
        val reader = HostDisplay.newReader(width, height)
        val vd = try {
            createVirtualDisplay(reader.surface, width, height, dpi, resolution.flags, refreshRate)
        } catch (t: Throwable) {
            runCatching { reader.close() }
            val cause = unwrap(t)
            throw HostFault("CREATE_FAILED", "${cause.javaClass.simpleName}: ${cause.message ?: ""}".trim())
        }
        if (vd == null) {
            runCatching { reader.close() }
            throw HostFault("CREATE_FAILED", "系统未返回 VirtualDisplay")
        }
        val displayId = vd.display?.displayId ?: Display.INVALID_DISPLAY
        if (displayId <= 0) {
            runCatching { vd.release() }
            runCatching { reader.close() }
            throw HostFault("CREATE_FAILED", "虚拟屏 displayId 无效（$displayId）")
        }
        val displayFlags = runCatching { vd.display.flags }.getOrDefault(0)
        val missing = DisplayFlags.missingDisplayFlags(displayFlags, sdk, trusted)
        if (missing.isNotEmpty()) {
            runCatching { vd.release() }
            runCatching { reader.close() }
            throw HostFault(
                "DISPLAY_FLAGS_MISSING",
                "系统未授予虚拟屏必需标志：${missing.joinToString(",")}（flags=0x${Integer.toHexString(displayFlags)}）",
            )
        }

        // 建屏后处理：全屏窗口模式 + 隐藏输入法（失败不致命，回报在结果里）
        val windowingOk = setFullscreenWindowingMode(displayId)
        val imeOk = applyDisplayImePolicyHide(displayId)

        val holder = HostDisplay(displayId, ctx.owner, vd, reader, width, height, dpi)
        holder.displayWakeLock = createDisplayScopedWakeLock(displayId)
        displays[displayId] = holder
        cancelIdleExit()
        startAwake(holder)
        return base.put("ok", true)
            .put("displayId", displayId)
            .put("owner", holder.owner)
            .put("flags", "0x" + Integer.toHexString(displayFlags))
            .put("windowingOk", windowingOk)
            .put("imeOk", imeOk)
    }

    private fun handleResize(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val width = ctx.req.optInt("width").coerceIn(320, 4096)
        val height = ctx.req.optInt("height").coerceIn(320, 4096)
        val dpi = ctx.req.optInt("dpi").coerceIn(120, 960)
        if (!holder.switchReader(width, height, dpi)) {
            throw HostFault("RESIZE_FAILED", "VirtualDisplay.resize 失败（系统拒绝新尺寸）")
        }
        // 换尺寸后旧界面树的观察凭据作废（与 app 侧 AgentDisplay.resize 清 obsNonce 对齐）。
        holder.clearNonce()
        return ctx.base.put("ok", true).put("width", width).put("height", height)
    }

    /**
     * 释放虚拟屏并给出可核对的收据：
     * 1. 先把该屏上的根任务（含子任务）逐个 removeTask 清空（最多等 [RELEASE_DRAIN_TIMEOUT_MS]）；
     *    任务没清空就返回 RELEASE_PENDING 并保留句柄，绝不带着残留任务去 release（否则系统会把任务挪回主屏）；
     * 2. vd.release() 抛异常 → RELEASE_FAILED，保留句柄可重试；
     * 3. 成功后关闭 ImageReader、清触控状态、取消保活；记录 releasedOwners 让重复 release 返回幂等收据。
     */
    private fun handleRelease(ctx: Ctx): JSONObject {
        val displayId = ctx.req.optInt("displayId", -1)
        val holder = displays[displayId]
        if (holder == null) {
            val owner = synchronized(releasedOwners) { releasedOwners[displayId] }
            if (owner != null && owner == ctx.owner) {
                return ctx.base.put("ok", true).put("released", true).put("alreadyReleased", true).put("taskScopeEmpty", true)
            }
            throw HostFault("NO_SUCH_DISPLAY", "虚拟屏 $displayId 不存在或已释放")
        }
        if (ctx.owner.isEmpty() || holder.owner != ctx.owner) {
            throw HostFault("OWNER_MISMATCH", "虚拟屏 $displayId 不属于当前会话（owner 校验失败）")
        }
        // 释放期间暂停散落任务回收，避免把应用任务又拉回即将关闭的屏。
        holder.reclaimPaused = true
        touchStates.remove(displayId)?.let { st ->
            runCatching { injectTouch(displayId, MotionEvent.ACTION_CANCEL, st.lastX, st.lastY, st.downTime) }
        }
        val drained = drainDisplayTasks(displayId)
        if (drained == false) {
            holder.reclaimPaused = false
            throw HostFault("RELEASE_PENDING", "虚拟屏 $displayId 上仍有任务未清空，暂未释放（稍后可重试 close）")
        }
        try {
            holder.virtualDisplay.release()
        } catch (t: Throwable) {
            holder.reclaimPaused = false
            val cause = unwrap(t)
            throw HostFault("RELEASE_FAILED", "释放虚拟屏失败：${cause.message ?: cause.javaClass.simpleName}")
        }
        runCatching { holder.awakeTask?.cancel(false) }
        holder.awakeTask = null
        releaseDisplayWakeLock(holder)
        displays.remove(displayId, holder)
        holder.closeReader()
        holder.clearNonce()
        synchronized(releasedOwners) { releasedOwners[displayId] = holder.owner }
        scheduleIdleExitIfEmpty()
        return ctx.base.put("ok", true).put("released", true).put("alreadyReleased", false).put("taskScopeEmpty", true)
    }

    /** 清空指定虚拟屏上的根任务；true=已清空，false=超时仍有残留，null=任务查询不可用（不阻塞 release）。 */
    private fun drainDisplayTasks(displayId: Int): Boolean? {
        val atm = activityTaskManager() ?: return null
        val deadline = SystemClock.uptimeMillis() + RELEASE_DRAIN_TIMEOUT_MS
        val attempted = HashSet<Int>()
        while (true) {
            val tasks = tasksOnDisplay(atm, displayId) ?: return null
            if (tasks.isEmpty()) return true
            for (item in tasks) {
                val rootId = fieldValue(item, "taskId") as? Int ?: continue
                val childIds = fieldValue(item, "childTaskIds") as? IntArray
                val ids = ArrayList<Int>()
                childIds?.forEach { if (it >= 0) ids += it }
                if (rootId >= 0) ids += rootId
                for (tid in ids) {
                    if (attempted.add(tid)) removeDisplayTask(atm, tid)
                }
            }
            val remaining = deadline - SystemClock.uptimeMillis()
            if (remaining <= 0) return false
            runCatching { Thread.sleep(minOf(50L, remaining)) }
        }
    }

    private fun removeDisplayTask(atm: Any, taskId: Int): Boolean = runCatching {
        val m = atm.javaClass.methods.firstOrNull {
            it.name == "removeTask" && it.parameterCount == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
        } ?: return@runCatching false
        m.invoke(atm, taskId) == true
    }.getOrDefault(false)

    private fun handleLaunch(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val pkg = ctx.req.optString("package").trim()
        if (pkg.isEmpty()) throw HostFault("EMPTY_PACKAGE", "缺少 package 参数")
        if (!PACKAGE_REGEX.matches(pkg)) throw HostFault("BAD_ARGS", "非法包名：$pkg")
        if (isSelfVirtualDisplayPackage(pkg, packageNameForLog)) {
            throw HostFault("SELF_NOT_ALLOWED", "虚拟屏不能调用自己：禁止启动 Vapor（$packageNameForLog）")
        }
        // 记录本屏托管的应用：之后该应用在 display 0 上新起的任务（如聊天应用内的小程序）会被回收线程拉回本屏。
        holder.hostedPackage = pkg
        holder.reclaimPaused = false
        val userId = ctx.req.optInt("user_id", -2)
        val ctxSys = systemCtx ?: throw HostFault("NO_CONTEXT", ctxError ?: "system context is null")
        val launch = runCatching { ctxSys.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
        val component = launch?.component?.flattenToShortString()
        val args = mutableListOf(
            "/system/bin/am", "start",
            "--user", if (userId == -2) "current" else userId.toString(),
            "--display", holder.displayId.toString(),
        )
        if (!component.isNullOrBlank()) {
            args += listOf("-n", component)
        } else {
            args += listOf("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", pkg)
        }
        val (code, out) = execArgs(args, ctx.remaining().coerceIn(1_000L, 8_000L))
        // am start 在 Activity 不存在 / 用户受限时也可能返回 0，只在输出里打印 Error；明确识别为启动失败。
        val failed = out.contains("Error:") || out.contains("Error type") || out.contains("Exception") || out.contains("does not exist")
        if (code != 0 || failed) {
            return ctx.base.put("ok", false).put("code", "LAUNCH_FAILED").put("attempted", false)
                .put("exitCode", code).put("output", out.take(500))
        }
        // 启动后确认应用真的落到这块虚拟屏上：轮询该屏任务，超时未出现则如实报 LAUNCH_UNCONFIRMED（不假装成功）。
        val atm = activityTaskManager()
        val confirmBudget = minOf(LAUNCH_CONFIRM_TIMEOUT_MS, maxOf(500L, ctx.remaining() - 300L))
        val confirmDeadline = SystemClock.uptimeMillis() + confirmBudget
        var confirmed = false
        while (atm != null) {
            val tasks = tasksOnDisplay(atm, holder.displayId).orEmpty()
            if (tasks.any { taskMatchesPackage(it, pkg) }) {
                confirmed = true
                break
            }
            if (SystemClock.uptimeMillis() >= confirmDeadline) break
            runCatching { Thread.sleep(100L) }
        }
        if (!confirmed) {
            val onMain = runCatching {
                tasksOnDisplay(atm ?: return@runCatching null, Display.DEFAULT_DISPLAY).orEmpty().any { taskMatchesPackage(it, pkg) }
            }.getOrNull()
            return ctx.base.put("ok", false).put("code", "LAUNCH_UNCONFIRMED").put("attempted", true)
                .put("exitCode", code).put("onMain", onMain ?: JSONObject.NULL)
        }
        val shown = runCatching { foregroundPackageOnDisplay(holder.displayId) }.getOrNull()
        return ctx.base.put("ok", true).put("attempted", true).put("exitCode", code).put("shownPackage", shown ?: "")
    }

    private fun handleWake(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val woke = wakeDisplayGroup(holder.displayId)
        val poked = pokeUserActivity(holder.displayId)
        return ctx.base.put("ok", woke || poked).put("woke", woke).put("poked", poked)
    }

    // ---------- 画面 / 界面树（helper 内完成，不再依赖 App 进程） ----------

    private fun handleCapture(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        // 读取类操作：手机锁屏时也放行（虚拟屏带 ALWAYS_UNLOCKED，锁屏后仍解锁且继续出帧）。
        val maxLongSide = ctx.req.optInt("maxLongSide", 1024).let { if (it <= 0) 0 else it.coerceIn(128, 4096) }
        val quality = ctx.req.optInt("quality", 80).coerceIn(40, 95)
        val freshOnly = ctx.req.optBoolean("freshOnly", false)
        val ifDigest = ctx.req.optString("ifDigest")
        val observe = ctx.req.optBoolean("observe", false)
        val defaultWait = if (freshOnly) 0L else 1_500L
        val budget = ctx.remaining() - 300L
        val waitMs = ctx.req.optLong("waitMs", defaultWait).coerceIn(0L, minOf(9_000L, maxOf(0L, budget)))
        return when (val grab = holder.capture(maxLongSide, quality, waitMs, freshOnly, ifDigest)) {
            is HostDisplay.Grab.Ok -> {
                val r = grab.reply
                val out = ctx.base.put("ok", true)
                    .put("jpeg", r.jpegBase64)
                    .put("bytes", r.bytes)
                    .put("width", r.width).put("height", r.height)
                    .put("srcWidth", r.srcWidth).put("srcHeight", r.srcHeight)
                    .put("fresh", r.fresh).put("unchanged", r.unchanged)
                    .put("digest", r.digest).put("seq", r.seq).put("ageMs", r.ageMs)
                if (observe && !freshOnly) {
                    val nonce = newNonce()
                    holder.mintNonce(nonce, SystemClock.uptimeMillis())
                    out.put("nonce", nonce)
                }
                out
            }
            HostDisplay.Grab.NoFrame -> {
                val err = holder.lastAcquireError.takeIf { it.isNotBlank() }?.let { "（取帧异常：$it）" }.orEmpty()
                ctx.base.put("ok", false).put("code", "NO_FRAME")
                    .put("message", "虚拟屏还没有收到任何有效画面（应用可能仍在启动、未在该虚拟屏上渲染，或画面持续全黑）$err")
            }
            HostDisplay.Grab.BlackFrame -> ctx.base.put("ok", false).put("code", "BLACK_FRAME")
                .put("message", "画面全黑（可能正在加载、熄屏或受保护内容），不能当作有效画面")
            HostDisplay.Grab.DecodeFailed -> ctx.base.put("ok", false).put("code", "FRAME_DECODE_FAILED")
                .put("message", "画面缓冲解码失败")
        }
    }

    private fun handleFrameInfo(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val waitMs = ctx.req.optLong("waitMs", 150L).coerceIn(0L, minOf(1_500L, maxOf(0L, ctx.remaining() - 100L)))
        val (digest, fresh) = holder.probeDigest(waitMs)
        val now = SystemClock.uptimeMillis()
        return ctx.base.put("ok", true)
            .put("digest", digest)
            .put("fresh", fresh)
            .put("seq", holder.frameSeq)
            .put("ageMs", if (holder.lastFrameAtMs > 0) now - holder.lastFrameAtMs else -1L)
    }

    private fun treeFor(ctx: Ctx, holder: HostDisplay, targetPackage: String?, block: (android.app.UiAutomation) -> JSONObject): JSONObject {
        val access = treeAccess ?: throw HostFault("TREE_UNAVAILABLE", "界面树服务未初始化（system context 不可用）")
        // 加速模式下读屏请求更密集：刚释放的 UiAutomation 可能还没被系统完全回收，注册会瞬时失败。
        // 遇到 TREE_UNAVAILABLE 短等 45ms 重试一次，避免一次抖动就让模型进入反复重试/乱点的循环。
        var last: HostTreeAccess.Failure? = null
        for (attempt in 1..2) {
            try {
                return access.read(holder.virtualDisplay.display, targetPackage) { automation ->
                    HostTreeAccess.clearCache(automation)
                    block(automation)
                }
            } catch (f: HostTreeAccess.Failure) {
                last = f
                if (f.code != "TREE_UNAVAILABLE" || attempt == 2) break
                try {
                    Thread.sleep(45L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        val failure = last ?: HostTreeAccess.Failure("TREE_UNAVAILABLE", "界面树读取失败")
        throw HostFault(failure.code, failure.detail)
    }

    private fun handleUi(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val targetPkg = ctx.req.optString("package").trim().takeIf { PACKAGE_REGEX.matches(it) }
        val dump = treeFor(ctx, holder, targetPkg) { automation ->
            HostTree.dump(automation, holder.displayId).applyTo(JSONObject())
        }
        val out = ctx.base.put("ok", true)
        out.put("windowCount", dump.optInt("windowCount"))
        out.put("text", dump.optString("text"))
        out.put("availableDisplayIds", dump.optJSONArray("availableDisplayIds") ?: JSONArray())
        out.put("editableFields", dump.optJSONArray("editableFields") ?: JSONArray())
        out.put("activePackage", dump.optString("activePackage"))
        out.put("activeTitle", dump.optString("activeTitle"))
        out.put("windowSignature", dump.optString("windowSignature"))
        if (ctx.req.optBoolean("observe", true)) {
            val nonce = newNonce()
            holder.mintNonce(nonce, SystemClock.uptimeMillis())
            out.put("nonce", nonce)
        }
        return out
    }

    private fun handleCaptureInputField(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val tapX = if (ctx.req.has("tapX") && !ctx.req.isNull("tapX")) ctx.req.optDouble("tapX").toFloat() else null
        val tapY = if (ctx.req.has("tapY") && !ctx.req.isNull("tapY")) ctx.req.optDouble("tapY").toFloat() else null
        val targetPkg = ctx.req.optString("package").trim().takeIf { PACKAGE_REGEX.matches(it) }
        val field = treeFor(ctx, holder, targetPkg) { automation ->
            JSONObject().put("field", HostTree.captureInputField(automation, holder.displayId, tapX, tapY)?.toJson() ?: JSONObject.NULL)
        }.opt("field")
        return ctx.base.put("ok", true).put("field", field ?: JSONObject.NULL)
    }

    private fun handleSetText(ctx: Ctx, clear: Boolean): JSONObject {
        val holder = requireHolder(ctx)
        val text = if (clear) "" else ctx.req.optString("text")
        val strict = ctx.req.optBoolean("strict", false)
        if (strict) guardInput(ctx, holder, strict = true, coordinate = false)
        val targetPkg = ctx.req.optString("package").trim().takeIf { PACKAGE_REGEX.matches(it) }
        val result = treeFor(ctx, holder, targetPkg) { automation ->
            val r = HostTree.setText(automation, holder.displayId, text)
            JSONObject().put("applied", r.applied).put("readBack", r.readBack ?: JSONObject.NULL)
        }
        holder.clearNonce()
        return ctx.base.put("ok", true)
            .put("applied", result.optBoolean("applied", false))
            .put("readBack", result.opt("readBack") ?: JSONObject.NULL)
    }

    private fun handleClickPaste(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val strict = ctx.req.optBoolean("strict", false)
        if (strict) guardInput(ctx, holder, strict = true, coordinate = false)
        val targetPkg = ctx.req.optString("package").trim().takeIf { PACKAGE_REGEX.matches(it) }
        val hit = treeFor(ctx, holder, targetPkg) { automation ->
            val h = HostTree.clickPaste(automation, holder.displayId)
            JSONObject().put("found", h.found).put("clicked", h.clicked).put("x", h.x).put("y", h.y)
        }
        holder.clearNonce()
        return ctx.base.put("ok", true)
            .put("found", hit.optBoolean("found", false))
            .put("clicked", hit.optBoolean("clicked", false))
            .put("x", hit.optInt("x", 0))
            .put("y", hit.optInt("y", 0))
    }

    private fun handleWindowCount(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val (count, available) = treeFor(ctx, holder, null) { automation ->
            val pair = HostTree.windowCount(automation, holder.displayId)
            val ids = JSONArray()
            pair.second.forEach { ids.put(it) }
            JSONObject().put("count", pair.first).put("available", ids)
        }.let { it.optInt("count") to it.optJSONArray("available") }
        return ctx.base.put("ok", true).put("count", count).put("available", available ?: JSONArray())
    }

    // ---------- 输入注入（直连 InputManager，不再每次起 /system/bin/input 子进程） ----------

    @Volatile
    private var injectMethod: Method? = null

    @Volatile
    private var injectMethodResolved = false

    private val setDisplayIdMethod: Method? by lazy {
        runCatching { InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }.getOrNull()
    }

    private fun injectMethod(): Method? {
        if (!injectMethodResolved) {
            injectMethod = runCatching {
                val im = systemCtx?.getSystemService(Context.INPUT_SERVICE) as? InputManager ?: return@runCatching null
                im.javaClass.methods.firstOrNull {
                    it.name == "injectInputEvent" && it.parameterCount == 2 &&
                        it.parameterTypes[0] == InputEvent::class.java &&
                        it.parameterTypes[1] == Int::class.javaPrimitiveType
                }
            }.getOrNull()
            injectMethodResolved = true
        }
        return injectMethod
    }

    /** 往指定屏注入一条事件：只允许投递到本宿主创建且仍然存活的虚拟屏。 */
    private fun injectToDisplay(displayId: Int, event: InputEvent, mode: Int): Boolean {
        // 防泄漏：只允许投递到本宿主创建且仍然存活的虚拟屏（主屏 display=0 永远不允许）。
        if (displayId == Display.DEFAULT_DISPLAY || displayId <= 0 || !displays.containsKey(displayId)) return false
        val im = runCatching { systemCtx?.getSystemService(Context.INPUT_SERVICE) as? InputManager }.getOrNull() ?: return false
        val method = injectMethod() ?: return false
        return try {
            val setDisplay = setDisplayIdMethod ?: return false
            setDisplay.invoke(event, displayId)
            method.invoke(im, event, mode) as? Boolean ?: false
        } catch (_: Throwable) {
            false
        }
    }

    private fun injectTouch(displayId: Int, action: Int, x: Float, y: Float, downTime: Long): Boolean {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(downTime, now, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        val mode = if (action == MotionEvent.ACTION_MOVE) INJECT_MODE_ASYNC else INJECT_MODE_WAIT_FOR_FINISH
        val ok = injectToDisplay(displayId, event, mode)
        runCatching { event.recycle() }
        return ok
    }

    private fun injectKey(displayId: Int, keyCode: Int, metaState: Int, action: Int, eventTime: Long = SystemClock.uptimeMillis()): Boolean {
        val now = SystemClock.uptimeMillis()
        val event = KeyEvent(now, eventTime, action, keyCode, 0, metaState)
        return injectToDisplay(displayId, event, INJECT_MODE_WAIT_FOR_FINISH)
    }

    private fun injectKeyToDisplay(displayId: Int, keyCode: Int): Boolean {
        val downTime = SystemClock.uptimeMillis()
        if (!injectKey(displayId, keyCode, 0, KeyEvent.ACTION_DOWN, downTime)) return false
        return injectKey(displayId, keyCode, 0, KeyEvent.ACTION_UP, downTime)
    }

    /** 兜底：老路子 /system/bin/input（直连注入失败时用，部分 ROM 只认这种）。 */
    private fun shellInput(displayId: Int, vararg args: String): Pair<Int, String> {
        val cmd = ArrayList<String>(listOf("/system/bin/input", "-d", displayId.toString()))
        cmd.addAll(args)
        return execArgs(cmd, 8_000L)
    }

    /**
     * 严格输入前的统一校验（Vapor 独立实现）。
     *
     * 思路参考 dsh-Go（AGPL-3.0）的 requireShown 与坐标观察新鲜度校验：动作只允许落在模型刚看到的前台应用上，
     * 坐标动作必须持有最近一次观察签发的凭据。上游为 AGPL-3.0，本方法为清洁室重写，未复制其实现：
     * - 虚拟屏自带 ALWAYS_UNLOCKED，锁屏也放行，不做锁屏拦截；
     * - strict=true 时要求请求里的 package 与虚拟屏当前前台应用一致；
     * - 坐标类动作还要求携带未过期、未消费的观察凭据 nonce（读屏/截图后签发、一次消费、30 秒过期）。
     */
    private fun guardInput(ctx: Ctx, holder: HostDisplay, strict: Boolean, coordinate: Boolean) {
        if (!strict) return
        val expectedPackage = requireValidPackage(ctx)
        val observedPackage = foregroundPackageOnDisplay(holder.displayId)
            ?: throw HostFault("FOREGROUND_UNKNOWN", "无法读取虚拟屏当前前台应用（系统任务查询不可用）")
        if (observedPackage != expectedPackage) {
            val shown = observedPackage.ifEmpty { "（空/桌面）" }
            throw HostFault(
                "FOREGROUND_CHANGED",
                "虚拟屏当前前台应用是 $shown，不是目标 $expectedPackage；请先重新观察界面再操作",
                extra = JSONObject().put("fg", observedPackage),
            )
        }
        if (coordinate) requireFreshObservationNonce(ctx, holder)
    }

    /** 严格模式参数校验：package 必须存在且形如合法应用包名。 */
    private fun requireValidPackage(ctx: Ctx): String {
        val pkg = ctx.req.optString("package").trim()
        if (pkg.isEmpty() || !PACKAGE_REGEX.matches(pkg)) {
            throw HostFault("BAD_ARGS", "严格模式缺少合法的 package 参数")
        }
        return pkg
    }

    /** 坐标类动作的观察凭据校验：nonce 必须由最近一次读屏/截图签发，且未使用、未过期。 */
    private fun requireFreshObservationNonce(ctx: Ctx, holder: HostDisplay) {
        val nonce = ctx.req.optString("nonce").trim()
        val valid = holder.matchesNonce(nonce, SystemClock.uptimeMillis(), OBS_NONCE_TTL_MS)
        if (!valid) {
            throw HostFault("STALE_SNAPSHOT", "坐标动作缺少有效的界面观察凭据（或已过期/已使用）：请先重新观察界面再按新坐标操作")
        }
    }

    /** 实时触控流：用户在画布/全屏接管上按下、移动、抬起（按包名与 owner 校验，不需要 nonce）。 */
    private fun handleTouch(request: JSONObject): JSONObject {
        val displayId = request.optInt("displayId", -1)
        val holder = displays[displayId] ?: return JSONObject().put("ok", false).put("code", "NO_SUCH_DISPLAY")
        val owner = request.optString("owner").trim()
        if (owner.isEmpty() || holder.owner != owner) return JSONObject().put("ok", false).put("code", "OWNER_MISMATCH")
        // 虚拟屏自带 ALWAYS_UNLOCKED：主屏锁屏时实时触控流照常注入，不再按锁屏拦截。
        // 用户正在屏上触摸：刷新「正在使用」时间并补一次唤醒（触摸流不走 requireHolder）。
        SystemClock.uptimeMillis().let { now ->
            holder.noteUsed(now)
            ensureAwake(holder, now)
        }
        val phase = request.optString("phase")
        val x = request.optDouble("x", 0.0).toFloat().coerceIn(0f, holder.width.toFloat())
        val y = request.optDouble("y", 0.0).toFloat().coerceIn(0f, holder.height.toFloat())
        val now = SystemClock.uptimeMillis()
        // 用户在屏上操作即视为旧观察失效：清掉观察凭据，Agent 下次坐标动作前必须重新截图/读屏。
        holder.clearNonce()
        return when (phase) {
            "down" -> {
                touchStates.remove(displayId)?.let { old ->
                    runCatching { injectTouch(displayId, MotionEvent.ACTION_CANCEL, old.lastX, old.lastY, old.downTime) }
                }
                val ok = injectTouch(displayId, MotionEvent.ACTION_DOWN, x, y, now)
                if (ok) touchStates[displayId] = TouchState(now, x, y)
                JSONObject().put("ok", ok).put("via", "inputmanager")
            }
            "move" -> {
                val st = touchStates[displayId] ?: return JSONObject().put("ok", false).put("code", "NO_DOWN")
                val ok = injectTouch(displayId, MotionEvent.ACTION_MOVE, x, y, st.downTime)
                st.lastX = x
                st.lastY = y
                JSONObject().put("ok", ok)
            }
            "up" -> {
                val st = touchStates.remove(displayId) ?: return JSONObject().put("ok", false).put("code", "NO_DOWN")
                JSONObject().put("ok", injectTouch(displayId, MotionEvent.ACTION_UP, x, y, st.downTime))
            }
            "cancel" -> {
                val st = touchStates.remove(displayId) ?: return JSONObject().put("ok", true)
                JSONObject().put("ok", runCatching { injectTouch(displayId, MotionEvent.ACTION_CANCEL, st.lastX, st.lastY, st.downTime) }.getOrDefault(false))
            }
            else -> JSONObject().put("ok", false).put("code", "BAD_PHASE")
        }
    }

    private fun requireCoordinateInBounds(x: Float, y: Float, holder: HostDisplay) {
        if (x.isNaN() || y.isNaN() || x.isInfinite() || y.isInfinite()) throw HostFault("BAD_ARGS", "非法的坐标")
        if (x < -2f || y < -2f || x > holder.width + 2f || y > holder.height + 2f) {
            throw HostFault("OUT_OF_BOUNDS", "坐标 (${x.toInt()},${y.toInt()}) 超出虚拟屏范围 ${holder.width}x${holder.height}")
        }
    }

    private fun handleTap(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val req = ctx.req
        val x = req.optDouble("x", Double.NaN).toFloat()
        val y = req.optDouble("y", Double.NaN).toFloat()
        requireCoordinateInBounds(x, y, holder)
        val strict = req.optBoolean("strict", true)
        guardInput(ctx, holder, strict, coordinate = true)
        val duration = req.optLong("durationMs", 60L).coerceIn(20L, 5_000L)
        // taps=2 表示同一位置的快速双击：两次 DOWN/UP 在本指令内连着发，间隔 intervalMs，
        // 不经过调度器/二次请求，保证第二下落指落在第一下抬指后的系统双击窗口（300ms）内。
        val taps = req.optInt("taps", 1).coerceIn(1, 3)
        val intervalMs = req.optLong("intervalMs", 90L).coerceIn(30L, 140L)
        if (ctx.remaining() < duration * taps + intervalMs * (taps - 1) + 150L) {
            throw HostFault("DEADLINE", "剩余时间不足以完成点击（未注入任何事件）", attempted = false)
        }
        holder.clearNonce()
        val base = ctx.base.put("attempted", false)
        val targetDisplayId = holder.displayId
        val firstDownTime = SystemClock.uptimeMillis()
        if (!injectTouch(targetDisplayId, MotionEvent.ACTION_DOWN, x, y, firstDownTime)) {
            val (code, out) = if (duration > 120L) {
                shellInput(targetDisplayId, "swipe", x.toInt().toString(), y.toInt().toString(), x.toInt().toString(), y.toInt().toString(), duration.toString())
            } else {
                shellInput(targetDisplayId, "tap", x.toInt().toString(), y.toInt().toString())
            }
            return base.put("ok", code == 0).put("via", "shell").put("exitCode", code).put("output", out.take(300)).put("attempted", code == 0)
        }
        base.put("attempted", true)
        // 长按也在本指令内 inline 完成 DOWN → 等待 → UP，不再用调度器延迟发 UP（避免与 release/其它输入乱序）。
        // 双击（taps=2）第二下沿用同样的 DOWN → 等待 → UP，并重新取 downTime，保证同一手势内 DOWN/UP 的 downTime 一致。
        var done = 0
        var allOk = true
        var downTime = firstDownTime
        while (done < taps) {
            if (done > 0) {
                downTime = SystemClock.uptimeMillis()
                if (!injectTouch(targetDisplayId, MotionEvent.ACTION_DOWN, x, y, downTime)) {
                    allOk = false
                    break
                }
            }
            if (duration > 40L) {
                val until = downTime + duration
                while (true) {
                    val left = until - SystemClock.uptimeMillis()
                    if (left <= 0) break
                    runCatching { Thread.sleep(minOf(left, 40L)) }
                }
            }
            val upOk = injectTouch(targetDisplayId, MotionEvent.ACTION_UP, x, y, downTime)
            done += 1
            if (!upOk) {
                allOk = false
                break
            }
            if (done < taps) runCatching { Thread.sleep(intervalMs) }
        }
        return base.put("ok", allOk && done == taps).put("via", "inputmanager").put("taps", done)
    }

    private fun handleSwipe(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val req = ctx.req
        val x1 = req.optDouble("x1", Double.NaN).toFloat()
        val y1 = req.optDouble("y1", Double.NaN).toFloat()
        val x2 = req.optDouble("x2", Double.NaN).toFloat()
        val y2 = req.optDouble("y2", Double.NaN).toFloat()
        requireCoordinateInBounds(x1, y1, holder)
        requireCoordinateInBounds(x2, y2, holder)
        val strict = req.optBoolean("strict", true)
        guardInput(ctx, holder, strict, coordinate = true)
        val duration = req.optLong("durationMs", 300L).coerceIn(80L, 5_000L)
        if (ctx.remaining() < duration + 200L) {
            throw HostFault("DEADLINE", "剩余时间不足以完成滑动（未注入任何事件）", attempted = false)
        }
        holder.clearNonce()
        val base = ctx.base.put("attempted", false)
        val downTime = SystemClock.uptimeMillis()
        val targetDisplayId = holder.displayId
        if (!injectTouch(targetDisplayId, MotionEvent.ACTION_DOWN, x1, y1, downTime)) {
            val (code, out) = shellInput(targetDisplayId, "swipe", x1.toInt().toString(), y1.toInt().toString(), x2.toInt().toString(), y2.toInt().toString(), duration.toString())
            return base.put("ok", code == 0).put("via", "shell").put("exitCode", code).put("output", out.take(300)).put("attempted", code == 0)
        }
        base.put("attempted", true)
        // 单指拟人化：按下后短暂停留，再按运动规划移动到终点；起点/终点严格保持调用方坐标，不改变滚动方向和距离。
        // planSwipe 约 50% 概率把一次滑动拆成「快滑 + 快停」：匀加速冲到终点前急停，再在终点原地停住一小段才抬手；
        // 其余仍走常规缓入缓出。两种模式都带随机采样节奏和轻微弧度。
        val random = kotlin.random.Random(System.nanoTime())
        val holdMs = if (duration >= 180L) 18L + random.nextInt(38).toLong() else 0L
        val moveDuration = (duration - holdMs).coerceAtLeast(40L)
        val dx = x2 - x1
        val dy = y2 - y1
        val length = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        val normalX = if (length > 1f) -dy / length else 0f
        val normalY = if (length > 1f) dx / length else 0f
        // 轻微横向漂移 1.2–4.0px，既不像尺子画的直线，也不会偏离滚动语义。
        val jitterAmp = 1.2f + random.nextFloat() * 2.8f
        val wobbleCycles = 0.8f + random.nextFloat() * 1.4f
        val wobblePhase = random.nextFloat() * 6.2831853f
        val motion = HumanizedInput.planSwipe(moveDuration, length, random)
        if (holdMs > 0L) runCatching { Thread.sleep(holdMs) }
        var lastX = x1
        var lastY = y1
        var interrupted = false
        val moveStart = SystemClock.uptimeMillis()
        for (sample in motion.samples) {
            val targetTime = moveStart + (moveDuration * sample.timeFrac).toLong()
            while (true) {
                val left = targetTime - SystemClock.uptimeMillis()
                if (left <= 0L) break
                if (ctx.remaining() <= 0L) {
                    interrupted = true
                    break
                }
                runCatching { Thread.sleep(minOf(left, 8L)) }
            }
            if (interrupted) break
            val eased = sample.progress
            // 弧线包络随进度收束：起点、终点和快停停顿段都严格落回直线（停顿段零位移、零抖动）。
            val envelope = kotlin.math.sin(Math.PI.toFloat() * eased)
            val wobble = kotlin.math.sin(sample.timeFrac * wobbleCycles * 6.2831853f + wobblePhase) * envelope * jitterAmp
            val px = x1 + dx * eased + normalX * wobble
            val py = y1 + dy * eased + normalY * wobble
            injectTouch(targetDisplayId, MotionEvent.ACTION_MOVE, px, py, downTime)
            lastX = px
            lastY = py
        }
        if (interrupted) {
            // 超时也要把手指抬起来，不能让目标应用卡在按下态。
            injectTouch(targetDisplayId, MotionEvent.ACTION_CANCEL, lastX, lastY, downTime)
            throw HostFault("DEADLINE", "滑动超出限定时间，已提前取消手势（已注入部分移动事件）", attempted = true)
        }
        // 手指离开前保留极短收尾停顿，再以最终落点抬起。
        val tailWait = 8L + random.nextInt(14).toLong()
        if (ctx.remaining() > tailWait) runCatching { Thread.sleep(tailWait) }
        injectTouch(targetDisplayId, MotionEvent.ACTION_UP, x2, y2, downTime)
        return base.put("ok", true).put("via", "inputmanager")
    }

    private fun handleKey(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val keyCode = ctx.req.optInt("keyCode", -1)
        if (keyCode < 0) throw HostFault("BAD_KEY", "缺少合法 keyCode")
        if (keyCode in FORBIDDEN_KEYS) {
            throw HostFault("KEY_NOT_ALLOWED", "出于安全考虑，虚拟屏禁止发送电源/音量/相机/休眠等系统按键（keyCode=$keyCode）")
        }
        val strict = ctx.req.optBoolean("strict", true)
        guardInput(ctx, holder, strict, coordinate = false)
        if (ctx.remaining() < 200L) throw HostFault("DEADLINE", "剩余时间不足以发送按键（未注入任何事件）", attempted = false)
        holder.clearNonce()
        val meta = ctx.req.optInt("meta", 0)
        val base = ctx.base.put("attempted", false)
        if (injectKey(holder.displayId, keyCode, meta, KeyEvent.ACTION_DOWN) && injectKey(holder.displayId, keyCode, meta, KeyEvent.ACTION_UP)) {
            return base.put("ok", true).put("via", "inputmanager").put("attempted", true)
        }
        val (code, out) = shellInput(holder.displayId, "keyevent", keyCode.toString())
        return base.put("ok", code == 0).put("via", "shell").put("exitCode", code).put("output", out.take(300)).put("attempted", code == 0)
    }

    /**
     * 写系统剪贴板并回读校验确实写进去了（回读不一致说明剪贴板被拒写/被清空）。
     * 写入前快照用户原剪贴板（同一轮借用只快照第一次，后续通道重复写入不会把模型文字当成用户内容）；
     * 标记 IS_SENSITIVE 让系统不显示剪贴板内容预览。用完由 [restoreClipboard] 归还。
     */
    private fun writeClipboard(text: String): Boolean {
        val ctx = systemCtx ?: return false
        val cm = runCatching { ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager }.getOrNull() ?: return false
        val written = runCatching {
            val clip = android.content.ClipData.newPlainText("vapor", text)
            if (Build.VERSION.SDK_INT >= 33) {
                runCatching {
                    clip.description.extras = android.os.PersistableBundle().apply {
                        putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                }
            }
            synchronized(clipboardLock) {
                if (clipboardBackup == null && clipboardInjectedText == null) {
                    val current = runCatching { cm.primaryClip }.getOrNull()
                    if (current != null && current.itemCount > 0) {
                        val currentText = runCatching { current.getItemAt(0)?.coerceToText(ctx)?.toString() }.getOrNull()
                        if (currentText != text) clipboardBackup = current
                    }
                }
                cm.setPrimaryClip(clip)
                clipboardInjectedText = text
            }
            true
        }.getOrDefault(false)
        if (!written) return false
        val echoed = runCatching { cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() }.getOrNull()
        // Android 10+ 后台包读剪贴板会被系统隐去（返回 null），不能把「读不到」当成「没写进去」；
        // 真实是否上屏由调用方回读界面树确认。只有明确读到不同内容才判定写入失败。
        return echoed == null || echoed == text
    }

    /**
     * 归还临时借用的剪贴板：没有任何深拷贝/转换，原样写回借用前的 ClipData。
     * 若借用期间剪贴板已被用户或其它应用改写成别的内容（当前文字 != 我们注入的文字），不覆盖、直接丢弃快照。
     * 返回 false 仅表示还原写入失败或没有系统 Context；没有快照可归还时返回 true。
     */
    private fun restoreClipboard(): Boolean {
        val ctx = systemCtx ?: return false
        val cm = runCatching { ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager }.getOrNull() ?: return false
        synchronized(clipboardLock) {
            val backup = clipboardBackup
            val injected = clipboardInjectedText
            clipboardBackup = null
            clipboardInjectedText = null
            if (backup == null) return true
            val current = runCatching { cm.primaryClip }.getOrNull()
            val currentText = current?.let { c -> runCatching { c.getItemAt(0)?.coerceToText(ctx)?.toString() }.getOrNull() }
            if (injected != null && currentText != injected) return true
            return runCatching { cm.setPrimaryClip(backup); true }.getOrDefault(false)
        }
    }

    /** 含中文 / emoji 等按键映射不了的文字：写系统剪贴板后向虚拟屏注入粘贴键。 */
    private fun pasteViaClipboard(displayId: Int, text: String): Boolean {
        if (!writeClipboard(text)) return false
        return injectKey(displayId, KeyEvent.KEYCODE_PASTE, 0, KeyEvent.ACTION_DOWN) &&
            injectKey(displayId, KeyEvent.KEYCODE_PASTE, 0, KeyEvent.ACTION_UP)
    }

    /** 单独写系统剪贴板（供 App 侧「界面粘贴按钮」等兜底通道：先写剪贴板，再点界面上的粘贴按钮）。 */
    private fun handleSetClipboard(ctx: Ctx): JSONObject {
        val text = ctx.req.optString("text")
        if (text.isEmpty()) return ctx.base.put("ok", false).put("code", "EMPTY_TEXT")
        return ctx.base.put("ok", writeClipboard(text))
    }

    /** 归还文本注入时临时借用的剪贴板（App 侧在一轮文本注入结束后调用）。 */
    private fun handleRestoreClipboard(ctx: Ctx): JSONObject = ctx.base.put("ok", restoreClipboard())

    /**
     * 文本注入（[mode] 选择通道；是否真的写进输入框由调用方回读界面树确认，这里只负责把事件发出去）：
     * - mode=keys：KeyCharacterMap 把可映射字符转按键事件直连注入（纯 ASCII 毫秒级）；
     * - mode=clipboard：写剪贴板 + 向虚拟屏注入粘贴键（KEYCODE_PASTE）；
     * - mode 省略 / auto：先 keys，再 clipboard。
     * 逐字注入循环中每个事件前检查 deadline：超时立即停止并如实回报 attempted=true。
     */
    private fun handleText(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val req = ctx.req
        val text = req.optString("text")
        if (text.isEmpty()) throw HostFault("EMPTY_TEXT", "缺少 text 参数")
        val strict = req.optBoolean("strict", true)
        guardInput(ctx, holder, strict, coordinate = false)
        if (ctx.remaining() < 200L) throw HostFault("DEADLINE", "剩余时间不足以输入文本（未注入任何事件）", attempted = false)
        holder.clearNonce()
        val mode = req.optString("mode").ifBlank { "auto" }
        val base = ctx.base.put("attempted", false)
        // 1) 按键事件：KeyCharacterMap 转按键直连注入。
        if (mode == "auto" || mode == "keys") {
            val events = runCatching {
                KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
            }.getOrNull()
            if (events != null && events.isNotEmpty() && events.size <= 800) {
                var ok = true
                var injectedAny = false
                for (e in events) {
                    if (ctx.remaining() <= 0) {
                        throw HostFault("DEADLINE", "逐字注入超出限定时间，已停止（已注入部分字符）", attempted = injectedAny)
                    }
                    if (!injectKey(holder.displayId, e.keyCode, e.metaState, e.action)) {
                        ok = false
                        break
                    }
                    injectedAny = true
                }
                if (ok) return base.put("ok", true).put("via", "keys").put("attempted", true)
            }
            if (mode == "keys") return base.put("attempted", false).put("ok", false).put("code", "KEYS_UNSUPPORTED")
        }
        // 2) 剪贴板 + 粘贴键。
        if (mode == "auto" || mode == "clipboard") {
            if (ctx.remaining() <= 0) throw HostFault("DEADLINE", "剩余时间不足以走剪贴板粘贴", attempted = false)
            if (pasteViaClipboard(holder.displayId, text)) return base.put("ok", true).put("via", "clipboard").put("attempted", true)
            if (mode == "clipboard") return base.put("attempted", false).put("ok", false).put("code", "CLIPBOARD_FAILED")
        }
        return base.put("attempted", false).put("ok", false).put("code", "TEXT_FAILED")
    }

    /**
     * 删除虚拟屏当前输入框文字：默认先移到末尾再连续退格 count 个字符（all=true 时多删几个兜底）。
     * atCursor=true（接管界面输入法桥接）：不动光标，直接在当前光标处退格 count 个字符；
     * forward=true 时改用 KEYCODE_FORWARD_DEL 向后删。
     */
    private fun handleDeleteText(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val req = ctx.req
        val count = req.optInt("count", 1).coerceIn(1, 300)
        val all = req.optBoolean("all", false)
        val strict = req.optBoolean("strict", true)
        val atCursor = req.optBoolean("atCursor", false)
        val forward = req.optBoolean("forward", false)
        guardInput(ctx, holder, strict, coordinate = false)
        if (ctx.remaining() < 200L) throw HostFault("DEADLINE", "剩余时间不足以删除文字（未注入任何事件）", attempted = false)
        holder.clearNonce()
        var injectedAny = false
        if (!atCursor) {
            // 退格只作用于光标左侧：写入 / 粘贴后或用户点过输入框时，光标可能不在末尾，
            // 直接发 KEYCODE_DEL 会删错位置甚至看不到变化；先 MOVE_END 再删，保证始终从末尾退格。
            injectKeyToDisplay(holder.displayId, KeyEvent.KEYCODE_MOVE_END)
            injectedAny = true
            runCatching { Thread.sleep(20L) }
        }
        val deleteKey = if (forward) KeyEvent.KEYCODE_FORWARD_DEL else KeyEvent.KEYCODE_DEL
        var ok = true
        for (i in 0 until count) {
            if (ctx.remaining() <= 0) {
                throw HostFault("DEADLINE", "删除文字超出限定时间，已停止（已退格部分字符）", attempted = injectedAny)
            }
            if (!injectKeyToDisplay(holder.displayId, deleteKey)) {
                ok = false
                break
            }
            injectedAny = true
            if (i + 1 < count) runCatching { Thread.sleep(12L) }
        }
        return ctx.base.put("ok", ok).put("count", count).put("all", all).put("via", "inputmanager").put("attempted", injectedAny)
    }

    // ---------- 任务归属查询 / 迁移 ----------

    private fun handleMoveToMain(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val pkg = ctx.req.optString("package").trim()
        if (pkg.isEmpty() || !PACKAGE_REGEX.matches(pkg)) throw HostFault("BAD_ARGS", "缺少或非法 package 参数（不允许空包名搬移任意任务）")
        // 这是用户主动「移交主屏」：暂停回收并在成功后清空托管包名，否则任务会被回收线程立刻搬回虚拟屏。
        holder.reclaimPaused = true
        val result = moveTask(holder.displayId, Display.DEFAULT_DISPLAY, pkg)
        if (result.first) {
            holder.hostedPackage = ""
        } else {
            holder.reclaimPaused = false
        }
        return ctx.base.put("ok", result.first).put("taskId", result.second).put("code", result.third).put("attempted", result.first)
    }

    /** 把主屏上的应用任务移到指定虚拟屏（只允许主屏 → 本会话自己的虚拟屏，且必须指定合法包名）。 */
    private fun handleMoveToDisplay(ctx: Ctx): JSONObject {
        val holder = requireHolder(ctx)
        val from = ctx.req.optInt("fromDisplayId", Display.DEFAULT_DISPLAY)
        if (from != Display.DEFAULT_DISPLAY) throw HostFault("BAD_ARGS", "只允许把主屏（displayId=0）的应用任务移入虚拟屏")
        val pkg = ctx.req.optString("package").trim()
        if (pkg.isEmpty() || !PACKAGE_REGEX.matches(pkg)) throw HostFault("BAD_ARGS", "缺少或非法 package 参数（不允许空包名搬移任意任务）")
        if (isSelfVirtualDisplayPackage(pkg, packageNameForLog)) throw HostFault("SELF_NOT_ALLOWED", "虚拟屏不能调用自己")
        // 收回期间暂停回收线程，由本次显式搬迁完成后再接管后续散落任务。
        holder.reclaimPaused = true
        val result = moveTask(Display.DEFAULT_DISPLAY, holder.displayId, pkg)
        if (result.first) holder.hostedPackage = pkg
        holder.reclaimPaused = false
        return ctx.base.put("ok", result.first).put("taskId", result.second).put("code", result.third).put("attempted", result.first)
    }

    /** 查询某应用任务当前所在显示：虚拟屏上是否还在、主屏上是否出现、是否真的在主屏前台（聚焦的根任务）。 */
    private fun handleTaskLocation(ctx: Ctx): JSONObject {
        val displayId = ctx.req.optInt("displayId", -1)
        val pkg = ctx.req.optString("package").trim()
        if (displayId <= 0 || !PACKAGE_REGEX.matches(pkg)) throw HostFault("BAD_ARGS", "缺少 displayId 或合法 package")
        // 该屏仍由 helper 托管时校验 owner（只读查询也按归属隔离）。
        displays[displayId]?.let { holder ->
            if (ctx.owner.isEmpty() || holder.owner != ctx.owner) throw HostFault("OWNER_MISMATCH", "虚拟屏 $displayId 不属于当前会话")
        }
        val atm = activityTaskManager() ?: throw HostFault("ATM_UNAVAILABLE", "系统任务查询不可用")
        val virtualTasks = tasksOnDisplay(atm, displayId).orEmpty()
        val mainTasks = tasksOnDisplay(atm, Display.DEFAULT_DISPLAY).orEmpty()
        val virtualMatch = virtualTasks.firstOrNull { taskMatchesPackage(it, pkg) }
        val mainMatch = mainTasks.firstOrNull { taskMatchesPackage(it, pkg) }
        ctx.base.put("ok", true).put("onVirtual", virtualMatch != null).put("onMain", mainMatch != null)
        virtualMatch?.let { fieldValue(it, "taskId") }?.let { ctx.base.put("virtualTaskId", it) }
        mainMatch?.let { fieldValue(it, "taskId") }?.let { ctx.base.put("mainTaskId", it) }
        val focused = focusedRootTaskOnMain(atm)
        val focusedMatch = focused != null && taskMatchesPackage(focused, pkg)
        ctx.base.put("mainForeground", focusedMatch)
        focused?.let { fieldValue(it, "taskId") }?.let { ctx.base.put("focusedTaskId", it) }
        return ctx.base
    }

    /** 主屏（display 0）当前聚焦的根任务；隐藏接口不可用或聚焦在其他屏时返回 null。 */
    private fun focusedRootTaskOnMain(atm: Any): Any? {
        val info = runCatching {
            val m = atm.javaClass.methods.firstOrNull {
                it.name == "getFocusedRootTaskInfo" && it.parameterCount == 0
            } ?: return@runCatching null
            m.invoke(atm)
        }.getOrNull() ?: return null
        val d = fieldValue(info, "displayId")
        if (d is Int && d != Display.DEFAULT_DISPLAY) return null
        return info
    }

    private fun activityTaskManager(): Any? {
        atmCache?.let { return it }
        val atm = runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "activity_task") as? android.os.IBinder
                ?: return@runCatching null
            Class.forName("android.app.IActivityTaskManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        }.getOrNull() ?: return null
        atmCache = atm
        return atm
    }

    /** 指定显示器上的根任务列表；null 表示系统任务查询接口不可用（区别于「该屏没有任务」的空列表）。 */
    private fun tasksOnDisplay(atm: Any, displayId: Int): List<Any>? {
        val candidates = ArrayList<Any>()
        var queried = false
        runCatching {
            val listMethod = atm.javaClass.methods.firstOrNull {
                it.name == "getAllRootTaskInfosOnDisplay" && it.parameterCount == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            } ?: return@runCatching
            val list = listMethod.invoke(atm, displayId) as? List<*> ?: return@runCatching
            queried = true
            candidates.addAll(list.filterNotNull())
        }
        if (queried) return candidates
        runCatching {
            val getTasks = atm.javaClass.methods.firstOrNull {
                it.name == "getTasks" && it.parameterCount == 4
            } ?: return@runCatching
            val list = getTasks.invoke(atm, 80, false, false, displayId) as? List<*> ?: return@runCatching
            queried = true
            candidates.addAll(list.filterNotNull().filter { item ->
                val d = fieldValue(item, "displayId")
                d == null || d == displayId
            })
        }
        return if (queried) candidates else null
    }

    /**
     * 把 ComponentName / "ComponentInfo{pkg/cls}" / "pkg/.Cls" / 纯包名统一解析成包名（不合法返回 null）。
     * 注意 task 信息里的 topActivity.toString() 形如 "ComponentInfo{com.foo/com.foo.Main}"，
     * 直接 substringBefore('/') 会得到 "ComponentInfo{com.foo"，导致前台包名永远对不上。
     */
    private fun componentPackageOf(raw: Any?): String? {
        val s = raw?.toString()?.trim().orEmpty()
        if (s.isEmpty()) return null
        var v = s
        if (v.startsWith("ComponentInfo{")) v = v.substring("ComponentInfo{".length)
        v = v.trimEnd('}')
        val pkg = v.substringBefore('/').trim()
        return pkg.takeIf { it.isNotEmpty() && PACKAGE_REGEX.matches(it) }
    }

    /** 指定虚拟屏当前前台应用包名：null=任务查询不可用，""=该屏当前没有任务。 */
    private fun foregroundPackageOnDisplay(displayId: Int): String? {
        val atm = activityTaskManager() ?: return null
        val tasks = tasksOnDisplay(atm, displayId) ?: return null
        if (tasks.isEmpty()) return ""
        val focused = tasks.firstOrNull { (fieldValue(it, "isFocused") as? Boolean) == true }
        val task = focused ?: tasks.lastOrNull()!!
        componentPackageOf(fieldValue(task, "topActivity"))?.let { return it }
        componentPackageOf(fieldValue(task, "baseActivity"))?.let { return it }
        return null
    }

    /**
     * 任务是否属于 [pkg]：按包名边界精确匹配（taskPackageNames 整项相等、ComponentName 的斜杠前部分相等），
     * 不用 substring 包含——否则 com.foo 会命中 com.foo.bar 等无关任务。
     */
    private fun taskMatchesPackage(item: Any, pkg: String): Boolean {
        val names = mutableListOf<String>()
        (fieldValue(item, "taskPackageNames") as? Array<*>)?.forEach { it?.let { s -> names += s.toString() } }
        listOf("baseActivity", "realActivity", "origActivity", "topActivity").forEach { name ->
            componentPackageOf(fieldValue(item, name))?.let { names += it }
        }
        fieldValue(item, "affinity")?.let { names += it.toString() }
        if (names.any { it == pkg || it.startsWith("$pkg:") }) return true
        val baseIntent = fieldValue(item, "baseIntent")?.toString().orEmpty()
        return Regex("(?:cmp=|pkg=)" + Regex.escape(pkg) + "(?=[/\\s}:,])").containsMatchIn(baseIntent)
    }

    // ---------- 主屏散落任务回收 ----------

    /**
     * 后台回收循环：有虚拟屏会话时每 [STRAY_RECLAIM_INTERVAL_MS] 扫一次主屏根任务。
     * 虚拟屏里打开的应用自己另起任务时（典型：聊天应用打开小程序会启动独立任务），
     * 系统在没有调用方 Activity 的情况下会把新任务默认放到主屏；这里把它搬回所属虚拟屏并置顶。
     */
    private fun reclaimLoop() {
        while (true) {
            val sleep = if (displays.isEmpty()) STRAY_RECLAIM_IDLE_MS else STRAY_RECLAIM_INTERVAL_MS
            try {
                reclaimSignal.tryAcquire(sleep, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                return
            }
            while (reclaimSignal.tryAcquire()) {
                // 清空攒下的唤醒信号，避免事件密集时连续空转。
            }
            if (displays.isEmpty()) continue
            runCatching { reclaimStrayMainTasks() }
        }
    }

    /**
     * 注册任务栈监听（失败不影响功能，轮询仍兜底）：主屏新任务创建/移到前台/换屏时立刻唤醒回收循环，
     * 把「弹到主屏」的时间压到最短。
     */
    private fun registerReclaimListener(atm: Any) = runCatching {
        val iface = Class.forName("android.app.ITaskStackListener")
        // 系统回调是 oneway 事务：只要收到任意事务就说明任务栈有变化，直接唤醒回收循环，无需解析参数。
        val binder = object : android.os.Binder() {
            override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
                reclaimSignal.release()
                return true
            }
        }
        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            HostDisplay::class.java.classLoader,
            arrayOf(iface),
        ) { _, method, _ ->
            when (method.name) {
                "asBinder" -> binder
                "onTaskCreated", "onTaskMovedToFront", "onTaskStackChanged",
                "onTaskDisplayChanged", "onTaskFocusChanged" -> {
                    reclaimSignal.release()
                    null
                }
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        }
        val register = atm.javaClass.methods.firstOrNull {
            it.name == "registerTaskStackListener" && it.parameterCount == 1
        } ?: return@runCatching
        register.invoke(atm, proxy)
    }

    /**
     * 把主屏上属于某块虚拟屏托管应用、且该应用仍然活在自己虚拟屏上的根任务搬回虚拟屏：
     * - 只认「托管包名 + 虚拟屏上仍有该包任务」的组合：应用在虚拟屏存活期间在别处冒出的任务一律收回；
     * - 虚拟屏上本来就没有该应用任务（如已离线/被用户在主屏手动打开）时不抢；
     * - 搬迁后若目标屏聚焦的不是这个任务（部分 ROM 只搬不置顶），调用 setFocusedTask 把它提到本屏最前。
     */
    private fun reclaimStrayMainTasks() {
        val guarded = displays.values.filter { it.hostedPackage.isNotEmpty() && !it.reclaimPaused }
        if (guarded.isEmpty()) return
        val atm = activityTaskManager() ?: return
        val mainTasks = tasksOnDisplay(atm, Display.DEFAULT_DISPLAY) ?: return
        if (mainTasks.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        if (strayReclaimAttempts.size > 32) strayReclaimAttempts.clear()
        for (item in mainTasks) {
            val taskId = fieldValue(item, "taskId") as? Int ?: continue
            if (taskId <= 0) continue
            for (holder in guarded) {
                val pkg = holder.hostedPackage
                if (pkg.isEmpty() || !taskMatchesPackage(item, pkg)) continue
                // 虚拟屏上仍有该应用的任务才回收：应用活着才会衍生子任务，避免抢用户在主屏手动打开的应用。
                val onVirtual = tasksOnDisplay(atm, holder.displayId).orEmpty()
                if (onVirtual.none { taskMatchesPackage(it, pkg) }) continue
                val key = "$taskId->${holder.displayId}"
                val last = strayReclaimAttempts[key]
                if (last != null && now - last < STRAY_RECLAIM_RETRY_MS) continue
                // 进抢占前再看一眼暂停标记，避免和「移交主屏 / 释放虚拟屏」并发抢同一个任务。
                if (holder.reclaimPaused || holder.hostedPackage != pkg) continue
                strayReclaimAttempts[key] = now
                val moved = moveTaskById(atm, taskId, holder.displayId)
                if (moved) {
                    val focusedId = tasksOnDisplay(atm, holder.displayId).orEmpty()
                        .firstOrNull { (fieldValue(it, "isFocused") as? Boolean) == true }
                        ?.let { fieldValue(it, "taskId") as? Int }
                    if (focusedId != taskId) {
                        runCatching {
                            atm.javaClass.methods.firstOrNull {
                                it.name == "setFocusedTask" && it.parameterCount == 1 &&
                                    it.parameterTypes[0] == Int::class.javaPrimitiveType
                            }?.invoke(atm, taskId)
                        }
                    }
                    holder.noteUsed()
                }
                break
            }
        }
    }

    /** 把单个根任务移到指定显示器；方法不存在或调用失败返回 false。 */
    private fun moveTaskById(atm: Any, taskId: Int, targetDisplayId: Int): Boolean = runCatching {
        val move = atm.javaClass.methods.firstOrNull {
            it.name == "moveRootTaskToDisplay" && it.parameterCount == 2 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType
        } ?: return@runCatching false
        move.invoke(atm, taskId, targetDisplayId)
        true
    }.getOrDefault(false)

    // ---------- VirtualDisplay ----------

    /** 虚拟屏显示名尽量与主屏默认名一致，避免在界面上暴露明显的自动化名称；拿不到时退回中性默认名。 */
    private fun virtualDisplayName(): String {
        val dm = systemCtx?.getSystemService(DisplayManager::class.java)
        val mainName = runCatching { dm?.getDisplay(Display.DEFAULT_DISPLAY)?.name?.toString() }.getOrNull()?.trim()
        return mainName?.takeIf { it.isNotEmpty() } ?: DisplayFlags.VIRTUAL_DISPLAY_NAME
    }

    private fun createVirtualDisplay(surface: android.view.Surface, width: Int, height: Int, dpi: Int, flags: Int, refreshRateHz: Float): VirtualDisplay? {
        val builder = VirtualDisplayConfig.Builder(virtualDisplayName(), width, height, dpi)
            .setSurface(surface)
            .setFlags(flags)
        if (Build.VERSION.SDK_INT >= 34) {
            // 省电档默认 30Hz：只有 App 开启「虚拟屏高性能模式」时才传入 60Hz。
            val rate = (if (refreshRateHz > 0f) refreshRateHz else DEFAULT_REFRESH_RATE_HZ).coerceIn(15f, 120f)
            builder.setRequestedRefreshRate(rate)
        }
        val config = builder.build()
        val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val dmg = dmgClass.getMethod("getInstance").invoke(null)
        val createMethod = dmgClass.methods.firstOrNull {
            it.name == "createVirtualDisplay" && it.parameterCount >= 3 &&
                it.parameterTypes[0] == Context::class.java &&
                it.parameterTypes[2] == VirtualDisplayConfig::class.java
        }
        if (createMethod != null) {
            val args = arrayOfNulls<Any?>(createMethod.parameterCount)
            args[0] = systemCtx
            args[1] = null // MediaProjection
            args[2] = config
            return createMethod.invoke(dmg, *args) as? VirtualDisplay
        }
        val dm = systemCtx?.getSystemService(DisplayManager::class.java) ?: return null
        return dm.createVirtualDisplay(config)
    }

    // ---------- WindowManager / 锁屏 / IME ----------

    private fun windowManager(): Any? = runCatching {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, Context.WINDOW_SERVICE as String)
        val stub = Class.forName("android.view.IWindowManager\$Stub")
        stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
    }.getOrNull()

    private fun setFullscreenWindowingMode(displayId: Int): Boolean {
        val wm = windowManager()
        if (wm != null) {
            runCatching {
                val m = wm.javaClass.methods.firstOrNull {
                    it.name == "setWindowingMode" && it.parameterCount == 2 &&
                        it.parameterTypes[0] == Int::class.javaPrimitiveType && it.parameterTypes[1] == Int::class.javaPrimitiveType
                } ?: return@runCatching
                m.invoke(wm, displayId, 1)
                return true
            }
        }
        val (code, _) = execArgs(listOf("/system/bin/wm", "set-display-windowing-mode", "-d", displayId.toString(), "1"), 5_000L)
        return code == 0
    }

    private fun applyDisplayImePolicyHide(displayId: Int): Boolean {
        val wm = windowManager() ?: return false
        repeat(3) { attempt ->
            if (attempt > 0) Thread.sleep(20L)
            val ok = runCatching {
                val set = wm.javaClass.methods.firstOrNull { it.name == "setDisplayImePolicy" && it.parameterCount == 2 } ?: return@runCatching false
                set.invoke(wm, displayId, DisplayFlags.IME_POLICY_HIDE)
                val get = wm.javaClass.methods.firstOrNull { it.name == "getDisplayImePolicy" && it.parameterCount == 1 }
                if (get != null) (get.invoke(wm, displayId) as? Int) == DisplayFlags.IME_POLICY_HIDE else true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    // ---------- Power / awake ----------

    private fun powerManager(): Any? = runCatching {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "power")
        val stub = Class.forName("android.os.IPowerManager\$Stub")
        stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
    }.getOrNull()

    private fun userActivityMethod(power: Any): Method? = power.javaClass.methods.firstOrNull {
        it.name == "userActivity" && it.parameterTypes.contentEquals(
            arrayOf<Class<*>>(Int::class.javaPrimitiveType!!, java.lang.Long.TYPE, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!),
        )
    }

    private fun pokeUserActivity(displayId: Int): Boolean = try {
        val power = powerManager() ?: return false
        val method = userActivityMethod(power) ?: return false
        method.invoke(power, displayId, SystemClock.uptimeMillis(), USER_ACTIVITY_EVENT_TOUCH, 0)
        true
    } catch (_: Throwable) {
        false
    }

    private fun wakeDisplayGroup(displayId: Int): Boolean = try {
        val power = powerManager() ?: return false
        val method = power.javaClass.methods.firstOrNull {
            it.name == "wakeUpWithDisplayId" && it.parameterTypes.contentEquals(
                arrayOf<Class<*>>(java.lang.Long.TYPE, Int::class.javaPrimitiveType!!, String::class.java, String::class.java, Int::class.javaPrimitiveType!!),
            )
        } ?: return false
        method.invoke(power, SystemClock.uptimeMillis(), WAKE_REASON_APPLICATION, "vapor:wake", packageNameForLog, displayId)
        true
    } catch (_: Throwable) {
        false
    }

    /** 这块虚拟屏当前是否亮着（STATE_ON）；读不到时按「没亮」处理。 */
    private fun isDisplayOn(holder: HostDisplay): Boolean =
        runCatching { holder.virtualDisplay.display?.state == Display.STATE_ON }.getOrDefault(false)

    /** 这块屏是否在独立显示组里（OWN_DISPLAY_GROUP）：只有独立组的屏能单独唤醒，不会把主屏一起点亮。 */
    private fun hasOwnDisplayGroup(holder: HostDisplay): Boolean {
        val bit = DisplayFlags.resolveDisplayFlag("OWN_DISPLAY_GROUP") ?: return false
        val flags = runCatching { holder.virtualDisplay.display?.flags }.getOrNull() ?: return false
        return flags and bit != 0
    }

    /**
     * 建一把只作用于这块虚拟屏所在显示组的屏幕唤醒锁（Android 16+ 隐藏 API）：
     * 持有期间该显示组保持亮屏并持续合成画面，主屏锁屏/息屏不受影响；旧系统或反射失败时返回 null 走旧唤醒逻辑。
     */
    @Suppress("DEPRECATION")
    private fun createDisplayScopedWakeLock(displayId: Int): android.os.PowerManager.WakeLock? = runCatching {
        val ctx = systemCtx ?: resolveSystemContext() ?: return@runCatching null
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return@runCatching null
        val newWakeLock = pm.javaClass.methods.firstOrNull {
            it.name == "newWakeLock" && it.parameterTypes.contentEquals(
                arrayOf<Class<*>>(Int::class.javaPrimitiveType!!, String::class.java, Int::class.javaPrimitiveType!!),
            )
        } ?: return@runCatching null
        val levelAndFlags = android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP
        (newWakeLock.invoke(pm, levelAndFlags, "vapor:virtual-display:$displayId", displayId) as? android.os.PowerManager.WakeLock)?.apply {
            setReferenceCounted(false)
        }
    }.getOrNull()

    private fun releaseDisplayWakeLock(holder: HostDisplay) {
        val lock = holder.displayWakeLock
        holder.displayWakeLock = null
        runCatching { if (lock != null && lock.isHeld) lock.release() }
    }

    private fun waitDisplayOn(holder: HostDisplay) {
        val deadline = SystemClock.uptimeMillis() + AWAKE_TURN_ON_WAIT_MS
        while (!isDisplayOn(holder) && SystemClock.uptimeMillis() < deadline) {
            Thread.sleep(20L)
        }
    }

    private fun ensureAwake(holder: HostDisplay, now: Long = SystemClock.uptimeMillis()) {
        val last = holder.lastAwakePokeAtMs
        if (last != 0L && now - last < AWAKE_PERIOD_MS) return
        holder.lastAwakePokeAtMs = now
        runCatching {
            // 优先持有绑定到本虚拟屏显示组的亮屏唤醒锁：
            // - 每次 acquire 刷新超时，保活窗口内该显示组不会因空闲超时自己休眠，渲染线程持续出帧；
            // - 带 ACQUIRE_CAUSES_WAKEUP，已休眠时由 PowerManagerService 直接唤醒该显示组，
            //   不像 userActivity 在显示组 ASLEEP/DOZING 时会被忽略；
            // - 锁只作用于该虚拟屏的显示组，不会点亮锁屏中的默认主屏。
            val scoped = holder.displayWakeLock
            val scopedHeld = scoped != null && runCatching {
                scoped.acquire(AWAKE_WAKE_LOCK_TIMEOUT_MS)
                true
            }.getOrDefault(false)
            if (scopedHeld) {
                pokeUserActivity(holder.displayId)
                if (!isDisplayOn(holder)) {
                    // 个别 ROM 未放行 ACQUIRE_CAUSES_WAKEUP 时 acquire 只保活不点亮，再按 displayId 兜底唤醒该组。
                    if (hasOwnDisplayGroup(holder)) {
                        wakeDisplayGroup(holder.displayId)
                        waitDisplayOn(holder)
                    }
                }
                return@runCatching
            }
            if (!isDisplayOn(holder)) {
                // 独立显示组：主屏锁屏/息屏不会把这块屏带走，但该组空闲超时后自己会休眠；
                // 休眠时系统会忽略 userActivity（poke 不生效），必须先按 displayId 显式唤醒这一组
                // （wakeUpWithDisplayId 只作用于这块虚拟屏所在的显示组，不点亮主屏）。
                // 共组降级屏（非可信/最小权限兜底）不单独唤醒，避免把锁屏中的主屏点亮。
                if (!hasOwnDisplayGroup(holder)) return@runCatching
                wakeDisplayGroup(holder.displayId)
                waitDisplayOn(holder)
            }
            if (!pokeUserActivity(holder.displayId)) wakeDisplayGroup(holder.displayId)
        }
    }

    private fun startAwake(holder: HostDisplay) {
        holder.awakeTask = scheduler.scheduleWithFixedDelay({
            val now = SystemClock.uptimeMillis()
            // 省电：只有最近 AWAKE_KEEP_MS 内有操作/预览的虚拟屏才定时保活；
            // 会话空闲后停止 poke，设备按系统策略自动息屏/休眠（之前每 4 秒 poke 一次会让整机一直睡不着）。
            if (now - holder.lastUsedAtMs <= AWAKE_KEEP_MS) ensureAwake(holder, now)
        }, 0L, AWAKE_PERIOD_MS, TimeUnit.MILLISECONDS)
    }

    /** 防堆积：超过 [DRAIN_IDLE_MS] 没人取帧就排空 ImageReader 的旧缓冲，避免取到很久以前的陈旧帧。 */
    private fun startReaderDrain() {
        drainer.scheduleWithFixedDelay({
            val now = SystemClock.uptimeMillis()
            displays.values.forEach { holder ->
                // 省电：会话空闲超过保活窗口后只丢弃旧缓冲、不整帧解码算摘要；重新有操作后自动恢复完整排空。
                val decode = now - holder.lastUsedAtMs <= AWAKE_KEEP_MS
                runCatching { holder.drainIfIdle(now, DRAIN_IDLE_MS, decode = decode) }
            }
        }, 500L, 500L, TimeUnit.MILLISECONDS)
    }

    private fun cancelIdleExit() {
        synchronized(idleLock) {
            idleScheduled = false
            idleFuture?.cancel(false)
            idleFuture = null
        }
    }

    /** 没有虚拟屏时安排空闲退出检查（检查本身投递到 worker 队列串行判断，避免与 create 竞态）。 */
    private fun scheduleIdleExitIfEmpty() {
        synchronized(idleLock) {
            if (displays.isNotEmpty() || idleScheduled) return
            idleScheduled = true
            idleFuture = scheduler.schedule({
                runCatching { queue.put(WorkItem(JSONObject().put("op", OP_IDLE_CHECK))) }
            }, IDLE_EXIT_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun releaseAll() {
        displays.keys.toList().forEach { id ->
            val holder = displays.remove(id) ?: return@forEach
            runCatching { holder.awakeTask?.cancel(false) }
            releaseDisplayWakeLock(holder)
            runCatching { holder.virtualDisplay.release() }
            runCatching { holder.closeReader() }
        }
        touchStates.clear()
        runCatching { scheduler.shutdownNow() }
        runCatching { drainer.shutdownNow() }
    }

    // ---------- Task move ----------

    private fun moveTask(sourceDisplayId: Int, targetDisplayId: Int, pkg: String): Triple<Boolean, Int, String> {
        if (sourceDisplayId < 0 || targetDisplayId < 0) return Triple(false, -1, "INVALID_DISPLAY_ID")
        val atm = activityTaskManager() ?: return Triple(false, -1, "ATM_UNAVAILABLE")
        var queryError = ""
        val candidates = ArrayList<Any>()
        runCatching {
            val listMethod = atm.javaClass.methods.firstOrNull {
                it.name == "getAllRootTaskInfosOnDisplay" && it.parameterCount == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            } ?: return@runCatching
            val list = listMethod.invoke(atm, sourceDisplayId) as? List<*> ?: return@runCatching
            candidates.addAll(list.filterNotNull())
        }.onFailure { queryError = "rootTasks:" + unwrap(it).javaClass.simpleName + ":" + (unwrap(it).message ?: "") }

        if (candidates.isEmpty()) {
            runCatching {
                val getTasks = atm.javaClass.methods.firstOrNull {
                    it.name == "getTasks" && it.parameterCount == 4
                }
                if (getTasks != null) {
                    val list = getTasks.invoke(atm, 80, false, false, sourceDisplayId) as? List<*> ?: return@runCatching
                    candidates.addAll(list.filterNotNull().filter { item ->
                        val d = fieldValue(item, "displayId")
                        d == null || d == sourceDisplayId
                    })
                }
            }.onFailure { queryError += ";getTasks:" + unwrap(it).javaClass.simpleName }
        }

        // 只按包名精确匹配：包名为空或找不到匹配任务时一律拒绝，绝不退而搬移任意任务（否则会把 Vapor 自己或桌面移走）。
        var taskId = -1
        for (item in candidates) {
            val id = (fieldValue(item, "taskId") as? Int) ?: continue
            if (taskMatchesPackage(item, pkg)) {
                taskId = id
                break
            }
        }
        if (taskId <= 0) {
            return Triple(false, -1, "TASK_NOT_FOUND:" + candidates.size + (if (queryError.isNotBlank()) "($queryError)" else ""))
        }

        return try {
            val move = atm.javaClass.methods.firstOrNull {
                it.name == "moveRootTaskToDisplay" && it.parameterCount == 2 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType && it.parameterTypes[1] == Int::class.javaPrimitiveType
            } ?: return Triple(false, taskId, "MOVE_METHOD_NOT_FOUND")
            move.invoke(atm, taskId, targetDisplayId)
            Triple(true, taskId, "OK")
        } catch (t: Throwable) {
            Triple(false, taskId, "MOVE_FAILED:" + unwrap(t).javaClass.simpleName + ":" + (unwrap(t).message ?: ""))
        }
    }

    /** 沿类继承链取字段值（兼容不同 Android 版本里字段声明位置变化）。 */
    private fun fieldValue(obj: Any, name: String): Any? {
        var c: Class<*>? = obj.javaClass
        while (c != null) {
            try {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                return f.get(obj)
            } catch (_: Throwable) {
                c = c.superclass
            }
        }
        return null
    }

    // ---------- shell ----------

    private fun execArgs(args: List<String>, timeoutMs: Long): Pair<Int, String> {
        return try {
            val process = ProcessBuilder(args).redirectErrorStream(true).start()
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                -1 to "TIMEOUT"
            } else {
                val out = process.inputStream.bufferedReader().use { it.readText() }
                process.exitValue() to out.trim()
            }
        } catch (t: Throwable) {
            -1 to (t.message ?: t.javaClass.simpleName)
        }
    }

    private fun unwrap(t: Throwable): Throwable =
        if (t is InvocationTargetException && t.cause != null) t.cause!! else t
}