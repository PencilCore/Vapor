// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import android.content.Context
import android.os.SystemClock
import com.pencilcore.vapor.android.DisplayEditableField
import com.pencilcore.vapor.android.DisplayTreeDump
import com.pencilcore.vapor.android.RootAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 虚拟屏链路里带稳定错误码的异常（code 见 [DisplayErrors]）。 */
class DisplayException(val code: String, message: String, val attempted: Boolean = false) : Exception(message)

/**
 * 与特权 helper（[com.pencilcore.vapor.android.display.host.DisplayHostMain]）的通信客户端：
 * - 读写 JSON 行，按 req 匹配响应；每条指令带独立的超时/预算（per-op deadline），不再所有 op 共用 12 秒；
 * - 两条传输通道（见 [HostTransport]），在启动入口一次性选定、运行中不切换：**root（su）优先**，
 *   只有 root 不可用（无 su / 未授权 / 超时）时才改走 Shizuku UserService（免 root / 免常驻 ADB）；
 * - 除 release/task_location 外，host 掉线会自动重新拉起；release 在 host 已死时直接认定已释放，绝不为了 release 再拉一次 su；
 * - create 遇到 host 刚好在空闲退出边界挂掉（HOST_DEAD）会自动重启 helper 重试一次；
 *   create 遇到标志位/权限类失败（CREATE_FAILED / DISPLAY_FLAGS_MISSING）会按 trusted → untrusted → minimal 逐级降级重试；
 * - 所有显示相关指令都带 owner（会话归属标识），由 helper 强校验；
 * - 所有等待都是真挂起（不阻塞调用线程），起进程 / 写管道统一走 Dispatchers.IO —— 工具链跑在主线程上也不会卡 UI。
 */
class DisplayHostClient private constructor(private val appContext: Context) {

    private val app = appContext.applicationContext
    private val lock = Any()
    private val pending = ConcurrentHashMap<Int, CompletableFuture<JSONObject>>()
    private val reqSeq = AtomicInteger(1)
    @Volatile private var transport: HostTransport? = null
    @Volatile private var startedAtMs: Long = 0L
    private val lastAliveAtMs = AtomicLong(0L)

    val isAlive: Boolean
        get() {
            val t = transport ?: return false
            val alive = t.isAlive
            if (!alive && pending.isNotEmpty()) {
                failAllPending("HOST_DEAD", DisplayErrors.message("HOST_DEAD", t.detail.takeIf { it.isNotBlank() }))
            }
            return alive
        }

    /**
     * 启动 helper（若未运行）。返回 null 表示成功，否则为两条通道各自的失败原因。
     * 起进程 / 读首行 / 等 helper 就绪 / 绑定 Shizuku 都是阻塞 I/O，放到 IO 线程执行，避免落到主线程上。
     */
    suspend fun ensureStarted(): String? = withContext(Dispatchers.IO) {
        try {
            synchronized(lock) {
                if (isAlive && transport != null) null else startLocked()
            }
        } catch (t: Throwable) {
            t.message ?: t.javaClass.simpleName
        }
    }

    /**
     * 通道在入口处一次性选定，运行中不切换：root（su）可用就只用 root；
     * 只有 root 启动失败（无 su / 未授权 / 超时）时才尝试 Shizuku UserService。
     */
    private fun startLocked(): String? {
        teardownLocked()
        val rootErr = startRootLocked()
        if (rootErr == null) return null
        runCatching { teardownLocked() }
        val shizuku = ShizukuHostTransport(app, ::handleLine, ::handleTransportDead)
        val shizukuErr = runCatching { shizuku.start() }.getOrElse { t ->
            t.message ?: t.javaClass.simpleName
        }
        if (shizukuErr == null) {
            installTransport(shizuku)
            return null
        }
        runCatching { shizuku.close() }
        return "root 通道（su）：$rootErr；Shizuku 通道：$shizukuErr"
    }

    private fun startRootLocked(): String? {
        val apkPath = app.applicationInfo.sourceDir ?: return "无法获取 APK 路径"
        val pkg = app.packageName
        val userId = android.os.Process.myUid() / 100000
        val su = RootAccess.suCandidates().firstOrNull() ?: "su"
        val root = ProcessTransport(apkPath, pkg, userId, su, ::handleLine, ::handleTransportDead)
        val err = runCatching { root.start() }.getOrElse { t -> t.message ?: t.javaClass.simpleName }
        if (err != null) {
            runCatching { root.close() }
            return err
        }
        installTransport(root)
        return null
    }

    private fun installTransport(t: HostTransport) {
        transport = t
        startedAtMs = SystemClock.uptimeMillis()
        lastAliveAtMs.set(startedAtMs)
    }

    /** 传输层收到的每一行（`VAPOR_VD_RESULT:{...}` 或裸 JSON）：按 req 完成等待中的 future。可能来自任意线程。 */
    private fun handleLine(line: String) {
        lastAliveAtMs.set(SystemClock.uptimeMillis())
        val payload = if (line.startsWith(HostProtocol.RESULT_PREFIX)) line.substring(HostProtocol.RESULT_PREFIX.length) else line.trim()
        val json = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val id = json.optInt("req", -1)
        pending.remove(id)?.complete(json)
    }

    /**
     * 通道意外断开。可能从 Shizuku 的主线程回调进来（而 startLocked 正持锁等主线程派发 onServiceConnected），
     * 所以清理放到独立线程里做：回调线程只负责触发，绝不在这里抢 lock，避免死锁。
     */
    private fun handleTransportDead(t: HostTransport) {
        thread(name = "vapor-vd-dead", isDaemon = true) {
            synchronized(lock) {
                if (transport !== t) return@thread
                transport = null
                runCatching { t.close() }
            }
            failAllPending("HOST_DEAD", DisplayErrors.message("HOST_DEAD", t.detail.takeIf { it.isNotBlank() }))
        }
    }

    private fun failAllPending(code: String, message: String) {
        val ids = pending.keys.toList()
        ids.forEach { id ->
            pending.remove(id)?.completeExceptionally(DisplayException(code, message))
        }
    }

    private fun teardownLocked() {
        val t = transport
        transport = null
        if (t != null) runCatching { t.close() }
    }

    /**
     * 发一条指令并等回包（不校验 ok）：
     * [timeoutMs] 是客户端等待上限（超过后按「可能已执行」报错），[budgetMs] 传给 helper 作为该指令的处理预算。
     * [startIfDead]=false 时 host 不在直接抛 HOST_DEAD（release/task_location 用，避免为了收尾反而重新拉起 su）。
     */
    private suspend fun requestRaw(
        op: String,
        timeoutMs: Long,
        budgetMs: Long = (timeoutMs - 1500L).coerceAtLeast(500L),
        startIfDead: Boolean = true,
        owner: String? = null,
        payload: JSONObject.() -> Unit,
    ): JSONObject {
        if (!isAlive) {
            if (!startIfDead) throw DisplayException("HOST_DEAD", DisplayErrors.message("HOST_DEAD"))
            ensureStarted()?.let { err -> throw DisplayException("HOST_UNAVAILABLE", "无法启动虚拟屏后台服务：$err") }
        }
        val id = reqSeq.getAndIncrement()
        // 只有入队+写出这一段持锁；等待回包不持锁，避免阻塞实时触控流的发送与 host 重连。
        // 起进程（startLocked）/ 写管道都是阻塞 I/O，统一放到 IO 线程，绝不在主线程上同步执行。
        val future: CompletableFuture<JSONObject> = withContext(Dispatchers.IO) {
            synchronized(lock) {
                if (!isAlive || transport == null) {
                    if (!startIfDead) throw DisplayException("HOST_DEAD", DisplayErrors.message("HOST_DEAD"))
                    val err = startLocked()
                    if (err != null) throw DisplayException("HOST_UNAVAILABLE", "无法启动虚拟屏后台服务：$err")
                }
                val tr = transport ?: throw DisplayException("HOST_DEAD", DisplayErrors.message("HOST_DEAD"))
                val req = JSONObject().apply {
                    put("req", id)
                    put("op", op)
                    put("budgetMs", budgetMs.coerceIn(100L, 60_000L))
                    if (owner != null) put("owner", owner)
                    payload()
                }
                val f = CompletableFuture<JSONObject>()
                pending[id] = f
                val sent = tr.writeLine(req.toString())
                if (!sent) {
                    pending.remove(id)
                    throw DisplayException("HOST_DEAD", DisplayErrors.message("HOST_DEAD"))
                }
                f
            }
        }
        val waitMs = timeoutMs + 2_500L
        try {
            // 关键：挂起等回包，不再用 future.get 阻塞调用线程。
            // 之前 Agent 工具在 Dispatchers.Main 上执行，uiTree 一次最长阻塞 12.5s，直接把主线程卡死触发
            // Input dispatching timed out（ANR）。这里用 suspendCancellableCoroutine + withTimeout：
            // 等待期间不占用任何线程，主线程可正常响应输入；取消 / 超时会清理 pending 里的等待项。
            return withTimeout(waitMs) {
                suspendCancellableCoroutine<JSONObject> { cont ->
                    future.whenComplete { json, err ->
                        if (!cont.isActive) return@whenComplete
                        if (err != null) cont.resumeWithException(err) else cont.resume(json)
                    }
                    cont.invokeOnCancellation { pending.remove(id) }
                }
            }
        } catch (t: TimeoutCancellationException) {
            pending.remove(id)
            throw DisplayException(
                "HOST_TIMEOUT",
                DisplayErrors.message("HOST_TIMEOUT", "$op 等待超过 ${waitMs / 1000} 秒"),
            )
        } catch (e: CancellationException) {
            // 外层协程被取消（用户停止等）：按协程约定继续向上抛 CancellationException。
            pending.remove(id)
            throw e
        } catch (t: Throwable) {
            pending.remove(id)
            val cause = (t as? CompletionException)?.cause ?: t
            if (cause is DisplayException) throw cause
            throw DisplayException("HOST_DEAD", DisplayErrors.message("HOST_DEAD", cause.message))
        }
    }

    /** 发指令并校验 ok；失败抛带中文指引的 [DisplayException]。 */
    private suspend fun request(
        op: String,
        timeoutMs: Long,
        budgetMs: Long = (timeoutMs - 1500L).coerceAtLeast(500L),
        startIfDead: Boolean = true,
        owner: String? = null,
        payload: JSONObject.() -> Unit,
    ): JSONObject {
        val json = requestRaw(op, timeoutMs, budgetMs, startIfDead, owner, payload)
        if (json.optBoolean("ok", false)) return json
        throw fault(json)
    }

    private fun fault(json: JSONObject): DisplayException {
        val code = json.optString("code").ifBlank { "HOST_ERROR" }
        val raw = json.optString("message").takeIf { it.isNotBlank() }
        val message = DisplayErrors.message(code, raw, fg = json.optString("fg").takeIf { it.isNotBlank() }, pkg = json.optString("package").takeIf { it.isNotBlank() })
        return DisplayException(code, message, attempted = json.optBoolean("attempted", false))
    }

    // ---------- 生命周期 ----------

    /**
     * 建屏。标志位策略逐级降级重试（[DisplayFlags.createAttempts]）：
     * trusted（完整）→ untrusted（不请求可信屏/独立焦点）→ minimal（连 PUBLIC 也不请求），
     * 兼容非 root（Shizuku shell uid）缺 ADD_TRUSTED_DISPLAY 等权限的情况；任何不可降级的错误立即抛出。
     */
    suspend fun createDisplay(owner: String, width: Int, height: Int, dpi: Int, refreshRateHz: Float = 0f): JSONObject {
        var lastFault: DisplayException? = null
        var restarted = false
        for (attempt in DisplayFlags.createAttempts()) {
            val payload: JSONObject.() -> Unit = {
                put("width", width); put("height", height); put("dpi", dpi)
                put("refreshRate", refreshRateHz.toDouble())
                put("trusted", attempt.trusted)
                put("public", attempt.public)
            }
            try {
                return request("create", timeoutMs = 15_000L, budgetMs = 13_000L, owner = owner, payload = payload)
            } catch (e: DisplayException) {
                // 空闲退出边界上 helper 恰好退出：重启后按当前标志策略重试一次（仅对明确没建出来的 HOST_DEAD 重试，避免重复建屏）。
                if (e.code == "HOST_DEAD" && !restarted) {
                    restarted = true
                    ensureStarted()?.let { err -> throw DisplayException("HOST_UNAVAILABLE", "无法启动虚拟屏后台服务：$err") }
                    try {
                        return request("create", timeoutMs = 15_000L, budgetMs = 13_000L, owner = owner, payload = payload)
                    } catch (retry: DisplayException) {
                        if (!isCreateFlagFault(retry)) throw retry
                        lastFault = retry
                        continue
                    }
                }
                if (!isCreateFlagFault(e)) throw e
                lastFault = e
            }
        }
        throw lastFault ?: DisplayException("CREATE_FAILED", "无法创建虚拟屏")
    }

    /** 标志位 / 权限类建屏失败：降级 trusted → untrusted → minimal 重试可能成功。 */
    private fun isCreateFlagFault(e: DisplayException): Boolean =
        e.code == "CREATE_FAILED" || e.code == "DISPLAY_FLAGS_MISSING"

    suspend fun resizeDisplay(displayId: Int, owner: String, width: Int, height: Int, dpi: Int): Boolean {
        val json = requestRaw("resize", timeoutMs = 8_000L, owner = owner) {
            put("displayId", displayId); put("width", width); put("height", height); put("dpi", dpi)
        }
        if (json.optBoolean("ok", false)) return true
        val code = json.optString("code")
        if (code in DisplayErrors.GUARD_CODES) throw fault(json)
        return false
    }

    data class ReleaseReceipt(val ok: Boolean, val alreadyReleased: Boolean, val hostGone: Boolean)

    /** 释放虚拟屏。host 已退出时直接返回成功收据（hostGone=true），不重新拉 su；其他失败返回 ok=false 由调用方保留会话重试。 */
    suspend fun releaseDisplay(displayId: Int, owner: String): ReleaseReceipt {
        if (!isAlive) return ReleaseReceipt(ok = true, alreadyReleased = true, hostGone = true)
        return try {
            val json = requestRaw("release", timeoutMs = 8_000L, budgetMs = 6_500L, startIfDead = false, owner = owner) {
                put("displayId", displayId)
            }
            if (json.optBoolean("ok", false)) {
                ReleaseReceipt(true, json.optBoolean("alreadyReleased", false), hostGone = false)
            } else {
                val code = json.optString("code")
                if (code == "NO_SUCH_DISPLAY") ReleaseReceipt(true, alreadyReleased = true, hostGone = false)
                else ReleaseReceipt(false, false, hostGone = false)
            }
        } catch (e: DisplayException) {
            if (e.code == "HOST_DEAD") ReleaseReceipt(true, alreadyReleased = true, hostGone = true)
            else ReleaseReceipt(false, false, hostGone = false)
        }
    }

    /** 启动应用到虚拟屏；返回 helper 原始回包（ok=false 时由调用方按 code 报错）。 */
    suspend fun startApp(displayId: Int, owner: String, packageName: String, userId: Int): JSONObject =
        requestRaw("launch", timeoutMs = 17_000L, budgetMs = 15_000L, owner = owner) {
            put("displayId", displayId); put("package", packageName)
            if (userId != -2) put("user_id", userId)
        }

    // ---------- 画面 ----------

    data class CaptureReply(
        val ok: Boolean,
        val code: String = "",
        val message: String = "",
        val jpegBase64: String = "",
        val bytes: Int = 0,
        val width: Int = 0,
        val height: Int = 0,
        val srcWidth: Int = 0,
        val srcHeight: Int = 0,
        val fresh: Boolean = false,
        val unchanged: Boolean = false,
        val digest: String = "",
        val seq: Long = 0,
        val ageMs: Long = -1,
        val nonce: String = "",
    )

    /** 取帧（helper 内 ImageReader）。不抛 ok=false（NO_FRAME/BLACK_FRAME 由调用方按场景处理），校验类错误直接抛。 */
    suspend fun capture(
        displayId: Int,
        owner: String,
        maxLongSide: Int,
        quality: Int,
        waitMs: Long,
        freshOnly: Boolean,
        ifDigest: String = "",
        observe: Boolean = false,
    ): CaptureReply {
        val json = requestRaw(
            "capture",
            timeoutMs = waitMs + 7_000L,
            budgetMs = waitMs + 5_500L,
            owner = owner,
        ) {
            put("displayId", displayId)
            put("maxLongSide", maxLongSide)
            put("quality", quality)
            put("waitMs", waitMs)
            put("freshOnly", freshOnly)
            put("ifDigest", ifDigest)
            put("observe", observe)
        }
        if (!json.optBoolean("ok", false)) {
            val code = json.optString("code")
            val err = fault(json)
            if (code in DisplayErrors.GUARD_CODES || code == "HOST_TIMEOUT" || code == "HOST_DEAD") throw err
            return CaptureReply(ok = false, code = code, message = err.message.orEmpty())
        }
        return CaptureReply(
            ok = true,
            jpegBase64 = json.optString("jpeg"),
            bytes = json.optInt("bytes"),
            width = json.optInt("width"),
            height = json.optInt("height"),
            srcWidth = json.optInt("srcWidth"),
            srcHeight = json.optInt("srcHeight"),
            fresh = json.optBoolean("fresh"),
            unchanged = json.optBoolean("unchanged"),
            digest = json.optString("digest"),
            seq = json.optLong("seq"),
            ageMs = json.optLong("ageMs", -1L),
            nonce = json.optString("nonce"),
        )
    }

    data class FrameInfo(val digest: String, val fresh: Boolean, val ageMs: Long)

    suspend fun frameInfo(displayId: Int, owner: String, waitMs: Long = 150L): FrameInfo? {
        val json = requestRaw("frame_info", timeoutMs = 5_000L, owner = owner) {
            put("displayId", displayId); put("waitMs", waitMs)
        }
        if (!json.optBoolean("ok", false)) {
            val code = json.optString("code")
            if (code in DisplayErrors.GUARD_CODES) throw fault(json)
            return null
        }
        return FrameInfo(json.optString("digest"), json.optBoolean("fresh"), json.optLong("ageMs", -1L))
    }

    // ---------- 界面树 ----------

    data class TreeReply(
        val windowCount: Int,
        val text: String,
        val availableDisplayIds: List<Int>,
        val editableFields: List<DisplayEditableField>,
        val activePackage: String,
        val activeTitle: String,
        val windowSignature: String,
        val nonce: String,
    ) {
        fun toDump(): DisplayTreeDump = DisplayTreeDump(
            windowCount = windowCount,
            text = text,
            availableDisplayIds = availableDisplayIds,
            editableFields = editableFields,
            activePackage = activePackage,
            activeTitle = activeTitle,
            windowSignature = windowSignature,
        )
    }

    suspend fun uiTree(displayId: Int, owner: String, packageName: String?, observe: Boolean = true): TreeReply {
        val json = request("ui", timeoutMs = 10_000L, budgetMs = 8_000L, owner = owner) {
            put("displayId", displayId)
            if (!packageName.isNullOrBlank()) put("package", packageName)
            put("observe", observe)
        }
        return toTreeReply(json)
    }

    private fun toTreeReply(json: JSONObject): TreeReply {
        val fields = ArrayList<DisplayEditableField>()
        json.optJSONArray("editableFields")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                fields += DisplayEditableField(
                    label = o.optString("label"),
                    hint = o.optString("hint"),
                    viewId = if (o.isNull("viewId")) null else o.optString("viewId").takeIf { it.isNotBlank() },
                    focused = o.optBoolean("focused"),
                    boundsLeft = o.optInt("boundsLeft"),
                    boundsTop = o.optInt("boundsTop"),
                    boundsRight = o.optInt("boundsRight"),
                    boundsBottom = o.optInt("boundsBottom"),
                )
            }
        }
        val ids = ArrayList<Int>()
        json.optJSONArray("availableDisplayIds")?.let { arr -> for (i in 0 until arr.length()) ids += arr.optInt(i) }
        return TreeReply(
            windowCount = json.optInt("windowCount"),
            text = json.optString("text"),
            availableDisplayIds = ids,
            editableFields = fields,
            activePackage = json.optString("activePackage"),
            activeTitle = json.optString("activeTitle"),
            windowSignature = json.optString("windowSignature"),
            nonce = json.optString("nonce"),
        )
    }

    data class InputFieldReply(
        val packageName: String?,
        val text: String,
        val hint: String,
        val viewId: String?,
        val focused: Boolean,
        val boundsLeft: Int,
        val boundsTop: Int,
        val boundsRight: Int,
        val boundsBottom: Int,
    )

    suspend fun captureInputField(displayId: Int, owner: String, tapX: Float? = null, tapY: Float? = null, packageName: String? = null): InputFieldReply? {
        val json = request("capture_input_field", timeoutMs = 9_000L, budgetMs = 7_000L, owner = owner) {
            put("displayId", displayId)
            if (tapX != null && tapY != null) { put("tapX", tapX.toDouble()); put("tapY", tapY.toDouble()) }
            if (!packageName.isNullOrBlank()) put("package", packageName)
        }
        val o = json.optJSONObject("field") ?: return null
        return InputFieldReply(
            packageName = if (o.isNull("packageName")) null else o.optString("packageName").takeIf { it.isNotBlank() },
            text = o.optString("text"),
            hint = o.optString("hint"),
            viewId = if (o.isNull("viewId")) null else o.optString("viewId").takeIf { it.isNotBlank() },
            focused = o.optBoolean("focused"),
            boundsLeft = o.optInt("boundsLeft"),
            boundsTop = o.optInt("boundsTop"),
            boundsRight = o.optInt("boundsRight"),
            boundsBottom = o.optInt("boundsBottom"),
        )
    }

    data class SetTextReply(val applied: Boolean, val readBack: String?)

    suspend fun setText(displayId: Int, owner: String, text: String, packageName: String?, strict: Boolean): SetTextReply {
        val json = request("set_text", timeoutMs = 9_000L, budgetMs = 7_000L, owner = owner) {
            put("displayId", displayId); put("text", text)
            if (!packageName.isNullOrBlank()) put("package", packageName)
            put("strict", strict)
        }
        return SetTextReply(json.optBoolean("applied"), json.optString("readBack").takeIf { !json.isNull("readBack") })
    }

    suspend fun clearText(displayId: Int, owner: String, packageName: String?, strict: Boolean): Boolean {
        val json = request("clear_text", timeoutMs = 9_000L, budgetMs = 7_000L, owner = owner) {
            put("displayId", displayId)
            if (!packageName.isNullOrBlank()) put("package", packageName)
            put("strict", strict)
        }
        return json.optBoolean("applied")
    }

    data class PasteReply(val found: Boolean, val clicked: Boolean, val x: Int, val y: Int)

    suspend fun clickPaste(displayId: Int, owner: String, packageName: String?, strict: Boolean): PasteReply {
        val json = request("click_paste", timeoutMs = 9_000L, budgetMs = 7_000L, owner = owner) {
            put("displayId", displayId)
            if (!packageName.isNullOrBlank()) put("package", packageName)
            put("strict", strict)
        }
        return PasteReply(json.optBoolean("found"), json.optBoolean("clicked"), json.optInt("x"), json.optInt("y"))
    }

    /** 虚拟屏界面树窗口数（健康检测用，不取整棵树）。失败返回 null。 */
    suspend fun windowCount(displayId: Int, owner: String): Int? {
        val json = try {
            requestRaw("window_count", timeoutMs = 6_000L, budgetMs = 4_500L, owner = owner) {
                put("displayId", displayId)
            }
        } catch (_: DisplayException) {
            return null
        } catch (_: Throwable) {
            return null
        }
        if (!json.optBoolean("ok", false)) return null
        return json.optInt("count")
    }

    // ---------- 输入（失败按 code 分类：守卫类抛异常，注入失败返回 false） ----------

    private fun isGuardFault(json: JSONObject): Boolean = json.optString("code") in DisplayErrors.GUARD_CODES

    suspend fun tap(
        displayId: Int, owner: String, x: Float, y: Float, durationMs: Long,
        packageName: String?, nonce: String?, strict: Boolean,
        taps: Int = 1, intervalMs: Long = 90L,
    ): Boolean {
        val timeout = durationMs * taps + intervalMs * (taps - 1) + 5_500L
        val json = requestRaw("tap", timeoutMs = timeout, budgetMs = durationMs * taps + intervalMs * (taps - 1) + 3_000L, owner = owner) {
            put("displayId", displayId); put("x", x.toDouble()); put("y", y.toDouble()); put("durationMs", durationMs)
            if (taps > 1) { put("taps", taps); put("intervalMs", intervalMs) }
            if (!packageName.isNullOrBlank()) put("package", packageName)
            if (!nonce.isNullOrBlank()) put("nonce", nonce)
            put("strict", strict)
                    }
        if (json.optBoolean("ok", false)) return true
        if (isGuardFault(json)) throw fault(json)
        return false
    }

    suspend fun swipe(
        displayId: Int, owner: String, x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long,
        packageName: String?, nonce: String?, strict: Boolean,
    ): Boolean {
        val timeout = durationMs + 6_000L
        val json = requestRaw("swipe", timeoutMs = timeout, budgetMs = durationMs + 3_500L, owner = owner) {
            put("displayId", displayId); put("x1", x1.toDouble()); put("y1", y1.toDouble())
            put("x2", x2.toDouble()); put("y2", y2.toDouble()); put("durationMs", durationMs)
            if (!packageName.isNullOrBlank()) put("package", packageName)
            if (!nonce.isNullOrBlank()) put("nonce", nonce)
            put("strict", strict)
                    }
        if (json.optBoolean("ok", false)) return true
        if (isGuardFault(json)) throw fault(json)
        return false
    }

    suspend fun key(displayId: Int, owner: String, keyCode: Int, packageName: String?, strict: Boolean): Boolean {
        val json = requestRaw("key", timeoutMs = 6_000L, budgetMs = 4_000L, owner = owner) {
            put("displayId", displayId); put("keyCode", keyCode)
            if (!packageName.isNullOrBlank()) put("package", packageName)
            put("strict", strict)
        }
        if (json.optBoolean("ok", false)) return true
        if (isGuardFault(json)) throw fault(json)
        return false
    }

    /** 文本注入通道（keys/clipboard）。通道层失败（不支持/写不进）返回 null；守卫类错误抛异常。 */
    suspend fun text(displayId: Int, owner: String, text: String, mode: String, packageName: String?, strict: Boolean): String? {
        val json = requestRaw("text", timeoutMs = 16_000L, budgetMs = 13_000L, owner = owner) {
            put("displayId", displayId); put("text", text); put("mode", mode)
            if (!packageName.isNullOrBlank()) put("package", packageName)
            put("strict", strict)
        }
        if (json.optBoolean("ok", false)) return json.optString("via").ifBlank { "text" }
        if (isGuardFault(json)) throw fault(json)
        return null
    }

    suspend fun setClipboard(text: String, owner: String): Boolean {
        val json = requestRaw("set_clipboard", timeoutMs = 5_000L, budgetMs = 3_000L, owner = owner) {
            put("text", text)
        }
        return json.optBoolean("ok", false)
    }

    /** 归还文本注入时临时借用的剪贴板（host 侧没有快照时为空操作，返回 ok）。 */
    suspend fun restoreClipboard(owner: String): Boolean {
        val json = requestRaw("restore_clipboard", timeoutMs = 5_000L, budgetMs = 3_000L, owner = owner) { }
        return json.optBoolean("ok", false)
    }

    /**
     * 删除输入框文字。[atCursor] 为 true 时（接管界面输入法桥接）不先 MOVE_END、直接在当前光标处退格，
     * [forward] 为 true 时改用 KEYCODE_FORWARD_DEL 向后删；默认 false 保持「移到末尾再退格」的 Agent 语义。
     */
    suspend fun deleteText(
        displayId: Int,
        owner: String,
        count: Int,
        all: Boolean,
        packageName: String?,
        strict: Boolean,
        atCursor: Boolean = false,
        forward: Boolean = false,
    ): Boolean {
        val json = requestRaw("delete_text", timeoutMs = 12_000L, budgetMs = 9_000L, owner = owner) {
            put("displayId", displayId); put("count", count); put("all", all)
            if (!packageName.isNullOrBlank()) put("package", packageName)
            put("strict", strict)
                        if (atCursor) put("atCursor", true)
            if (forward) put("forward", true)
        }
        if (json.optBoolean("ok", false)) return true
        if (isGuardFault(json)) throw fault(json)
        return false
    }

    // ---------- 任务迁移 / 查询 ----------

    suspend fun moveToMain(displayId: Int, owner: String, packageName: String): JSONObject =
        requestRaw("move_to_main", timeoutMs = 8_000L, budgetMs = 6_000L, owner = owner) {
            put("displayId", displayId); put("package", packageName)
        }

    suspend fun moveToDisplay(fromDisplayId: Int, toDisplayId: Int, owner: String, packageName: String): JSONObject =
        requestRaw("move_to_display", timeoutMs = 8_000L, budgetMs = 6_000L, owner = owner) {
            put("fromDisplayId", fromDisplayId); put("displayId", toDisplayId); put("package", packageName)
        }

    /** 查询任务位置；host 不在或查询失败返回 null（startIfDead=false：不为了查询重新拉 su）。 */
    suspend fun taskLocation(displayId: Int, owner: String, packageName: String): JSONObject? {
        if (!isAlive) return null
        return try {
            val json = requestRaw("task_location", timeoutMs = 6_000L, budgetMs = 4_000L, startIfDead = false, owner = owner) {
                put("displayId", displayId); put("package", packageName)
            }
            if (json.optBoolean("ok", false)) json else null
        } catch (_: DisplayException) {
            null
        }
    }

    suspend fun wake(displayId: Int, owner: String) {
        runCatching { requestRaw("wake", timeoutMs = 5_000L, budgetMs = 3_000L, owner = owner) { put("displayId", displayId) } }
    }

    /** 实时触控流：单向发送，不等回包（回包也不打印，保持通道干净）。返回是否已交给通道发送。 */
    fun postTouch(displayId: Int, owner: String, phase: String, x: Float, y: Float): Boolean {
        if (!isAlive) return false
        val t = transport ?: return false
        val req = JSONObject().apply {
            put("op", "touch")
            put("displayId", displayId)
            put("owner", owner)
            put("phase", phase)
            put("x", x.toDouble())
            put("y", y.toDouble())
        }
        // 不抢 lock（避免 helper 重连/慢请求时阻塞 UI 线程的触控转发）；通道内部自行保证顺序。
        return runCatching { t.writeTouch(req.toString()) }.getOrDefault(false)
    }

    /** 主动关闭 helper 进程 / 解绑 Shizuku 服务（释放全部虚拟屏）。 */
    fun stop() {
        synchronized(lock) { teardownLocked() }
        failAllPending("HOST_DEAD", DisplayErrors.message("HOST_DEAD"))
    }

    companion object {
        @Volatile
        private var instance: DisplayHostClient? = null

        fun get(context: Context): DisplayHostClient {
            instance?.let { return it }
            synchronized(this) {
                instance?.let { return it }
                return DisplayHostClient(context.applicationContext).also { instance = it }
            }
        }
    }
}