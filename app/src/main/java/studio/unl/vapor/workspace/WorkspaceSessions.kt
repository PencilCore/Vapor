// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import studio.unl.vapor.BrowserSettings
import studio.unl.vapor.delivery.sanitizeDeliveredName
import studio.unl.vapor.ui.theme.VaporColors
import kotlin.math.abs
import kotlin.math.roundToInt
import com.pencilcore.vapor.android.BrowserDriver
import com.pencilcore.vapor.android.BrowserScreenshot
import com.pencilcore.vapor.android.TerminalDriver
import com.pencilcore.vapor.android.TerminalExecOutcome
import com.pencilcore.vapor.android.TerminalSessionInfo
import studio.unl.vapor.workspace.linux.LinuxInstallStage
import studio.unl.vapor.workspace.linux.LinuxSandboxController
import studio.unl.vapor.workspace.linux.LinuxSandboxPhase
import studio.unl.vapor.workspace.linux.LinuxSandboxSpec
import studio.unl.vapor.workspace.linux.LinuxTerminalEngine
import studio.unl.vapor.workspace.terminal.ProotLinuxShell
import studio.unl.vapor.workspace.terminal.TerminalCommandLog
import studio.unl.vapor.workspace.terminal.TerminalExecEngine
import studio.unl.vapor.workspace.terminal.TerminalSession
import com.pencilcore.vapor.bridge.CdpException
import com.pencilcore.vapor.bridge.ObservationDelta
import com.pencilcore.vapor.bridge.ObservedElement
import com.pencilcore.vapor.bridge.PagePolicy
import com.pencilcore.vapor.bridge.RefStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.OutputStreamWriter
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import com.pencilcore.vapor.web.WebUrlNormalizer
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 工作台会话仓库：按对话（conversationId）隔离各自的浏览器与终端 —— 每个会话一套独立标签页、独立 shell、独立回显历史；
 * 同一时刻只让当前会话保留重型资源（WebView / shell），切走时释放、保留标签列表与终端回显快照，切回再按需重建。
 * 挂在 ChatViewModel 上；AI 的 browser_* 工具通过 [driver] 路由到当前会话的浏览器。
 */
class WorkspaceSessionStore(private val context: Context) : Closeable {
    private val lock = Any()
    private val map = LinkedHashMap<String, WorkspaceSessions>()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 项目文件夹解析：会话 key（含草稿 key ""）→ 宿主机项目目录；非项目会话返回 null。由 ChatViewModel 注入。 */
    @Volatile
    var projectDirResolver: ((String) -> File?)? = null

    /** 当前活跃会话 key；AI 浏览器驱动与 [select] 都以它为准。 */
    @Volatile
    private var activeKey: String = DRAFT_KEY

    /** 正在后台跑 AI 任务的会话 key：切走 / 退后台时也不回收它们的 WebView 与 shell，避免打断正在进行的浏览器操作。 */
    private val pinnedKeys = HashSet<String>()

    private var evictorScheduled = false

    /** 浏览器设置（UA / 默认大小）：新会话新建 BrowserSession 时沿用，改动实时同步到所有已创建的会话实例。 */
    @Volatile
    private var browserSettings: BrowserSettings = BrowserSettings()

    /** 设置页 / 浏览器右下角改了 UA 或默认大小：记为新会话默认值，并立即应用到已打开的浏览器。 */
    fun updateBrowserSettings(settings: BrowserSettings) {
        val normalized = settings.normalized()
        browserSettings = normalized
        val snapshot = synchronized(lock) { map.values.toList() }
        if (snapshot.isEmpty()) return
        mainHandler.post { snapshot.forEach { runCatching { it.applyBrowserSettings(normalized) } } }
    }

    /** 空闲标签回收：超过 15 分钟没用的非当前标签释放 WebView（保留标签与地址）。 */
    private val idleEvictor = object : Runnable {
        override fun run() {
            var hasSessions = false
            runCatching {
                val snapshot = synchronized(lock) { map.values.toList() }
                hasSessions = snapshot.isNotEmpty()
                snapshot.forEach { runCatching { it.evictIdle() } }
            }
            // 只在确实还有工作台会话时继续定时检查：没有会话时不挂常驻定时器（省电）。
            synchronized(lock) {
                evictorScheduled = hasSessions
                if (hasSessions) mainHandler.postDelayed(this, IDLE_CHECK_INTERVAL_MS)
            }
        }
    }

    /** 有会话时才挂上空闲回收定时器（每个检查周期 60 秒）。 */
    private fun scheduleIdleEvictor() {
        synchronized(lock) {
            if (evictorScheduled) return
            evictorScheduled = true
            mainHandler.postDelayed(idleEvictor, IDLE_CHECK_INTERVAL_MS)
        }
    }

    private fun keyOf(convId: String): String = convId.trim().ifEmpty { DRAFT_KEY }

    /** 取某个对话的工作台会话（没有就创建）；超过上限时先淘汰最久没用的非活跃会话。 */
    fun forConversation(convId: String): WorkspaceSessions {
        val key = keyOf(convId)
        synchronized(lock) {
            map[key]?.let { return it }
            while (map.size >= MAX_SESSIONS) {
                val victim = map.keys.firstOrNull { it != activeKey && it !in pinnedKeys } ?: break
                val removed = map.remove(victim) ?: break
                mainHandler.post { runCatching { removed.close() } }
            }
            val created = WorkspaceSessions(context, key, projectDir = projectDirResolver?.invoke(key))
            created.applyBrowserSettings(browserSettings)
            map[key] = created
            scheduleIdleEvictor()
            return created
        }
    }

    /** 会话所属项目变化（移入项目 / 移出项目 / 删除项目）：只重建该会话的终端工作目录，浏览器保持不变。 */
    fun refreshProjectDir(convId: String) {
        val key = keyOf(convId)
        val session = synchronized(lock) { map[key] } ?: return
        runCatching { session.updateProjectDir(projectDirResolver?.invoke(key)) }
    }

    /**
     * 切换当前会话：只改路由目标，不动任何会话自己的浏览器 / 终端现场。
     * 切走不会回收原会话的 WebView / shell（在跑的命令、页面表单与登录态、终端 cwd 都保留），
     * 各会话互不影响，切回来还是原样；只有退后台 / 系统内存吃紧才统一回收。
     */
    fun select(convId: String) {
        val key = keyOf(convId)
        synchronized(lock) {
            if (activeKey == key) return
            activeKey = key
            // 切到的会话若之前在后台被挂起过 WebView，这里复位（界面按需重建）。
            map[key]?.webViewsSuspended = false
        }
    }

    /**
     * 标记某个会话是否有正在执行的 AI 轮次：仅用于退后台 / 内存回收时保护运行中的会话，
     * 轮次结束不回收它在工作台留下的现场（用户切回来仍然保持原状）。
     */
    fun setRunning(convId: String, running: Boolean) {
        val key = keyOf(convId)
        synchronized(lock) {
            if (running) pinnedKeys.add(key) else pinnedKeys.remove(key)
        }
    }

    /** 草稿会话在首条消息发出、拿到正式 id 时迁移过去（浏览器存档与终端工作目录跟着走）。 */
    fun rename(oldConvId: String, newConvId: String) {
        val oldKey = keyOf(oldConvId)
        val newKey = keyOf(newConvId)
        if (oldKey == newKey) return
        val moved = synchronized(lock) {
            val session = map.remove(oldKey) ?: return@synchronized null
            map[newKey] = session
            if (activeKey == oldKey) activeKey = newKey
            session
        }
        moved?.rekey(newKey)
    }

    /** 删除会话：销毁它的浏览器与终端，清掉该会话的标签存档与终端目录。 */
    fun remove(convId: String) {
        val key = keyOf(convId)
        val session = synchronized(lock) {
            pinnedKeys.remove(key)
            val removed = map.remove(key)
            if (activeKey == key) activeKey = DRAFT_KEY
            removed
        }
        mainHandler.post {
            runCatching { session?.close() }
            runCatching {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .remove(WorkspaceSessions.prefsKeyFor(key)).apply()
            }
            runCatching { File(context.filesDir, "terminal/${WorkspaceSessions.safeDirName(key)}").deleteRecursively() }
        }
    }

    /** 回到前台：只恢复当前会话已有的实例，不替没打开过的会话创建新实例。 */
    fun restoreActive() {
        val current = synchronized(lock) { map[activeKey] }
        current?.restoreActive()
    }

    /** 外部 CDP 桥用：只取当前活跃会话里已经存在的浏览器实例，不为没打开过的会话新建。 */
    fun activeBrowserOrNull(): BrowserSession? {
        val current = synchronized(lock) { map[activeKey] } ?: return null
        return current.existingBrowser
    }

    /** 外部 CDP 桥用：当前活跃会话 key + 已存在的浏览器实例（page id 需要带会话 key 区分不同会话）。 */
    fun activeBrowserEntryOrNull(): Pair<String, BrowserSession>? {
        val (key, browser) = synchronized(lock) {
            val k = activeKey
            k to map[k]?.existingBrowser
        }
        return browser?.let { key to it }
    }

    /** 取指定会话已存在的浏览器实例（仅当它就是当前活跃会话且不为空；外部 CDP 路由校验用，避免拿到别的会话）。 */
    fun activeExistingBrowserFor(convKey: String): BrowserSession? =
        synchronized(lock) { if (keyOf(convKey) == activeKey) map[activeKey]?.existingBrowser else null }

    /** 退到后台 / 系统内存吃紧：释放非当前会话的全部重型资源；当前会话只留当前标签 WebView（aggressive 时连它也放）。 */
    fun trimMemory(aggressive: Boolean = false) {
        val snapshot: List<Pair<String, WorkspaceSessions>>
        val currentKey: String
        val pinned: Set<String>
        synchronized(lock) {
            snapshot = map.map { it.key to it.value }
            currentKey = activeKey
            pinned = pinnedKeys.toSet()
        }
        snapshot.forEach { (key, session) ->
            runCatching {
                when {
                    // 运行中的后台会话：不回收，AI 可能正在驱动它的浏览器 / 终端。
                    key in pinned && key != currentKey -> Unit
                    key != currentKey -> session.releaseHeavy()
                    else -> session.trimInBackground(aggressive)
                }
            }
        }
    }

    /** 路由到「当前活跃会话」的浏览器驱动（界面预览 / 能力判定用；一轮运行开始时改用 [driverFor] 绑定具体会话）。 */
    val driver: BrowserDriver = object : BrowserDriver {
        private val current: BrowserSession get() = forConversation(activeKey).browser
        override val available: Boolean get() = current.available
        override suspend fun search(query: String, newTab: Boolean, tabId: Long?, dedicatedTab: Boolean): String =
            current.search(query, newTab, tabId, dedicatedTab)
        override suspend fun open(target: String, newTab: Boolean, tabId: Long?, dedicatedTab: Boolean): String =
            current.open(target, newTab, tabId, dedicatedTab)
        override suspend fun read(tabId: Long?): String = current.read(tabId)
        override suspend fun click(target: String, index: Int?, selector: String?, tabId: Long?): String =
            current.click(target, index, selector, tabId)
        override suspend fun type(text: String, into: String?, submit: Boolean, index: Int?, tabId: Long?): String =
            current.type(text, into, submit, index, tabId)
        override suspend fun scroll(direction: String, tabId: Long?): String = current.scroll(direction, tabId)
        override suspend fun back(tabId: Long?): String = current.back(tabId)
        override suspend fun screenshot(tabId: Long?): BrowserScreenshot = current.screenshot(tabId)
        override suspend fun snapshot(delta: Boolean, tabId: Long?): String = current.snapshot(delta, tabId)
        override suspend fun swipe(direction: String, distance: Float?, durationMs: Int?, tabId: Long?): String =
            current.swipe(direction, distance, durationMs, tabId)
        override suspend fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Int?, tabId: Long?): String =
            current.drag(fromX, fromY, toX, toY, durationMs, tabId)
        override suspend fun longPress(target: String?, index: Int?, selector: String?, x: Float?, y: Float?, tabId: Long?): String =
            current.longPress(target, index, selector, x, y, tabId)
        override suspend fun tap(x: Float, y: Float, tabId: Long?): String = current.tap(x, y, tabId)
        override suspend fun tabs(): String = current.tabs()
    }

    /**
     * 绑定到指定对话的浏览器驱动：一轮运行开始时由 ChatViewModel 绑定到发起该轮的会话，
     * 即使用户中途切到别的对话，AI 的 browser_* 操作也不会落到别人的浏览器上；子 Agent 继承同一驱动。
     */
    fun driverFor(convId: String): BrowserDriver {
        val key = keyOf(convId)
        return object : BrowserDriver {
            private val current: BrowserSession get() = forConversation(key).browser
            override val available: Boolean get() = current.available
            override suspend fun search(query: String, newTab: Boolean, tabId: Long?, dedicatedTab: Boolean): String =
                current.search(query, newTab, tabId, dedicatedTab)
            override suspend fun open(target: String, newTab: Boolean, tabId: Long?, dedicatedTab: Boolean): String =
                current.open(target, newTab, tabId, dedicatedTab)
            override suspend fun read(tabId: Long?): String = current.read(tabId)
            override suspend fun click(target: String, index: Int?, selector: String?, tabId: Long?): String =
                current.click(target, index, selector, tabId)
            override suspend fun type(text: String, into: String?, submit: Boolean, index: Int?, tabId: Long?): String =
                current.type(text, into, submit, index, tabId)
            override suspend fun scroll(direction: String, tabId: Long?): String = current.scroll(direction, tabId)
            override suspend fun back(tabId: Long?): String = current.back(tabId)
            override suspend fun screenshot(tabId: Long?): BrowserScreenshot = current.screenshot(tabId)
            override suspend fun snapshot(delta: Boolean, tabId: Long?): String = current.snapshot(delta, tabId)
            override suspend fun swipe(direction: String, distance: Float?, durationMs: Int?, tabId: Long?): String =
                current.swipe(direction, distance, durationMs, tabId)
            override suspend fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Int?, tabId: Long?): String =
                current.drag(fromX, fromY, toX, toY, durationMs, tabId)
            override suspend fun longPress(target: String?, index: Int?, selector: String?, x: Float?, y: Float?, tabId: Long?): String =
                current.longPress(target, index, selector, x, y, tabId)
            override suspend fun tap(x: Float, y: Float, tabId: Long?): String = current.tap(x, y, tabId)
            override suspend fun tabs(): String = current.tabs()
        }
    }

    /**
     * 路由到「当前活跃会话」的终端驱动（能力判定 / 未绑定会话时兜底）。
     * 真正的实现在 [WorkspaceSessions.terminalEngine]，工作目录是当前会话的 `filesDir/terminal/<safeKey>`。
     */
    val terminalDriver: TerminalDriver = object : TerminalDriver {
        private val current: TerminalExecEngine get() = forConversation(activeKey).terminalEngine
        override val available: Boolean get() = current.available
        override suspend fun exec(
            command: String,
            sessionId: String?,
            cwd: String?,
            timeoutMs: Long,
            mergeStderr: Boolean,
        ): TerminalExecOutcome = current.exec(command, sessionId, cwd, timeoutMs, mergeStderr)

        override suspend fun openSession(cwd: String?): TerminalExecOutcome = current.openSession(cwd)
        override suspend fun closeSession(sessionId: String): Boolean = current.closeSession(sessionId)
        override suspend fun listSessions(): List<TerminalSessionInfo> = current.listSessions()
    }

    /**
     * 绑定到指定对话的终端驱动：一轮运行开始时由 ChatViewModel 绑定到发起该轮的会话，
     * 即使用户中途切到别的对话，AI 的 terminal 调用也只会落在该会话自己的终端工作目录里；子 Agent 继承同一驱动。
     */
    fun terminalDriverFor(convId: String): TerminalDriver {
        val key = keyOf(convId)
        return object : TerminalDriver {
            private val current: TerminalExecEngine get() = forConversation(key).terminalEngine
            override val available: Boolean get() = current.available
            override suspend fun exec(
                command: String,
                sessionId: String?,
                cwd: String?,
                timeoutMs: Long,
                mergeStderr: Boolean,
            ): TerminalExecOutcome = current.exec(command, sessionId, cwd, timeoutMs, mergeStderr)

            override suspend fun openSession(cwd: String?): TerminalExecOutcome = current.openSession(cwd)
            override suspend fun closeSession(sessionId: String): Boolean = current.closeSession(sessionId)
            override suspend fun listSessions(): List<TerminalSessionInfo> = current.listSessions()
        }
    }

    /** 路由到「当前活跃会话」的 Linux 沙盒终端驱动；沙盒未就绪时为 null。 */
    val linuxTerminalDriver: TerminalDriver? get() = forConversation(activeKey).linuxTerminalEngine

    /** 绑定到指定对话的 Linux 沙盒终端驱动；沙盒未就绪时为 null（AI 调 env=linux 时得到明确提示）。 */
    fun linuxTerminalDriverFor(convId: String): TerminalDriver? = forConversation(keyOf(convId)).linuxTerminalEngine

    override fun close() {
        mainHandler.removeCallbacks(idleEvictor)
        synchronized(lock) { evictorScheduled = false }
        val all = synchronized(lock) {
            pinnedKeys.clear()
            map.values.toList().also { map.clear() }
        }
        all.forEach { runCatching { it.close() } }
    }

    companion object {
        const val DRAFT_KEY = "__draft__"
        private const val MAX_SESSIONS = 12
        private const val PREFS_NAME = "vapor_workspace"
        private const val IDLE_CHECK_INTERVAL_MS = 60_000L
    }
}

/**
 * 单个对话的工作台会话宿主：浏览器 WebView（多标签 + 持久化 + AI 实时驱动）与终端（Android 终端 / Linux 沙盒预留）。
 * 由 [WorkspaceSessionStore] 按对话 id 创建；界面与 AI 共用该会话自己的浏览器实例。
 */
class WorkspaceSessions(
    private val context: Context,
    internal val convKey: String = WorkspaceSessionStore.DRAFT_KEY,
    projectDir: File? = null,
) : Closeable {
    /** 项目会话的工作目录（项目独立文件夹）；null 表示普通会话，使用 files/terminal/<safeKey>。 */
    @Volatile
    private var projectDir: File? = projectDir?.also { runCatching { it.mkdirs() } }

    /** 终端实际工作目录：项目会话固定在项目文件夹，普通会话为会话自己的终端目录。 */
    private fun workingDir(): File = projectDir?.let { dir ->
        runCatching { if (!dir.exists()) dir.mkdirs(); if (dir.isDirectory) dir else null }.getOrNull()
    } ?: File(context.filesDir, "terminal/$safeKey")

    /** 给工具解析相对路径用：与终端一致的工作目录（deliver_files 找不到绝对路径时按这里找相对路径）。 */
    fun workingDirectory(): File = workingDir()

    /**
     * Linux 沙盒里的 /root/workspace 对应的宿主机目录：
     * - 项目会话：项目文件夹（每个项目单独一个沙盒工作区，同一项目的会话共享项目目录）；
     * - 普通会话：全局共用的 [sharedLinuxWorkspaceDirectory]，所有普通会话共用同一套沙盒文件，互不隔离。
     */
    fun linuxWorkspaceDirectory(): File = projectDir?.let { dir ->
        runCatching { if (!dir.exists()) dir.mkdirs(); if (dir.isDirectory) dir else null }.getOrNull()
    } ?: sharedLinuxWorkspaceDirectory(context)

    /** 会话切换所属项目后：丢弃旧的终端 / Linux 终端 / AI 执行引擎，下次访问按新工作目录重建。 */
    fun updateProjectDir(newDir: File?) {
        val normalized = newDir?.also { runCatching { it.mkdirs() } }
        synchronized(this) {
            runCatching { terminalRef?.close() }
            runCatching { linuxTerminalRef?.close() }
            runCatching { terminalEngineRef?.close() }
            runCatching { linuxTerminalEngineRef?.close() }
            terminalRef = null
            linuxTerminalRef = null
            terminalEngineRef = null
            linuxTerminalEngineRef = null
            projectDir = normalized
        }
    }

    @Volatile
    private var terminalRef: TerminalSession? = null
    @Volatile
    private var linuxTerminalRef: TerminalSession? = null
    @Volatile
    private var browserRef: BrowserSession? = null
    @Volatile
    private var safeKey: String = safeDirName(convKey)

    /**
     * 退到后台被回收了工作台 WebView（浏览器标签 + 终端 xterm）后置 true：
     * 工作台界面把终端 WebView 节点移出组合（onDispose 里 destroy），回前台 [restoreActive] 时复位并按需重建。
     */
    var webViewsSuspended by mutableStateOf(false)
        internal set

    /** 浏览器设置（UA / 默认大小）：本会话新建 BrowserSession 时带上，改动时同步给已创建的实例。 */
    @Volatile
    private var browserSettings: BrowserSettings = BrowserSettings()

    /** 应用新的浏览器设置：只更新已创建的实例，不触发浏览器创建。 */
    fun applyBrowserSettings(settings: BrowserSettings) {
        val normalized = settings.normalized()
        browserSettings = normalized
        browserRef?.applySettings(normalized)
    }

    /** 终端页签：Android 本机终端 / Linux 沙盒（proot Ubuntu）。 */
    var terminalKind by mutableStateOf(TerminalKind.Android)

    /** 全局共享的 Linux 沙盒 rootfs；各会话的 /root/workspace 通过 bind 挂到共用沙盒工作区（项目会话挂项目目录，单独一套）。 */
    val linuxSandbox: LinuxSandboxController = LinuxSandboxController.get(context)

    internal val terminal: TerminalSession
        get() {
            terminalRef?.let { return it }
            synchronized(this) {
                terminalRef?.let { return it }
                val dir = File(context.filesDir, "terminal/$safeKey")
                val created = TerminalSession(
                    workDir = workingDir(),
                    transcriptFile = File(dir, "transcript.bin"),
                    nativeLibraryDir = File(context.applicationInfo.nativeLibraryDir),
                )
                terminalRef = created
                // 交互 shell 由前台终端页在 xterm 完成首帧布局后拉起（见 AndroidTerminalBody / awaitReadyForSpawn），
                // 这里只创建会话对象；小窗预览、AI 回显都不应该用默认 80×24 提前 spawn。
                return created
            }
        }

    /** 工作台「Linux 沙盒」页签的终端：同一个 PTY/xterm 管线，shell 换成 proot 里的 Ubuntu bash。 */
    internal val linuxTerminal: TerminalSession
        get() {
            linuxTerminalRef?.let { return it }
            synchronized(this) {
                linuxTerminalRef?.let { return it }
                val dir = File(context.filesDir, "terminal/$safeKey")
                val sandbox = linuxSandbox
                val nativeDir = File(context.applicationInfo.nativeLibraryDir)
                val created = TerminalSession(
                    workDir = dir,
                    transcriptFile = File(dir, "linux-transcript.bin"),
                    nativeLibraryDir = nativeDir,
                    shell = ProotLinuxShell(
                        rootfs = sandbox.rootfsDir(),
                        tmpDir = sandbox.prootTmpDir(),
                        l2sDir = File(sandbox.rootfsDir(), "root/.l2s"),
                        onPrepare = { sandbox.prepareForLaunch() },
                        workspaceDir = { linuxWorkspaceDirectory() },
                    ),
                )
                linuxTerminalRef = created
                sandbox.registerShellReleaser { runCatching { linuxTerminalRef?.releaseShell() } }
                return created
            }
        }
    val browser: BrowserSession
        get() {
            browserRef?.let { return it }
            synchronized(this) {
                browserRef?.let { return it }
                val created = BrowserSession(context, convKey, browserSettings)
                browserRef = created
                created.ensureStarted()
                return created
            }
        }

    @Volatile
    private var terminalEngineRef: TerminalExecEngine? = null

    @Volatile
    private var linuxTerminalEngineRef: LinuxTerminalEngine? = null

    /** Terminal-tool command log shown on the workspace terminal page (running / finished + captured output). */
    internal val terminalCommandLog = TerminalCommandLog()

    /** Linux 沙盒页签的命令日志：和 Android 终端的日志分开，避免两个环境混在一起。 */
    internal val linuxTerminalCommandLog = TerminalCommandLog()

    /** AI `terminal` 工具用的执行引擎：工作目录跟随当前 [safeKey]，草稿会话转正（rekey）后自动换到正式目录。 */
    internal val terminalEngine: TerminalExecEngine
        get() {
            terminalEngineRef?.let { return it }
            synchronized(this) {
                terminalEngineRef?.let { return it }
                val created = TerminalExecEngine(
                    workDirProvider = { workingDir() },
                    commandLog = terminalCommandLog,
                    echoSink = { text -> terminal.appendEcho(text) },
                )
                // 让 ShellPolicy 在审查「sh <相对路径脚本>」时也能在终端工作目录里找到脚本内容（按内容放行合法脚本）。
                com.pencilcore.vapor.android.ShellPolicy.scriptSearchRoots = {
                    runCatching {
                        val base = File(context.filesDir, "terminal")
                        val out = ArrayList<String>()
                        if (base.isDirectory) out += base.absolutePath
                        base.listFiles()?.filter { it.isDirectory }?.forEach { out += it.absolutePath }
                        out
                    }.getOrDefault(emptyList())
                }
                terminalEngineRef = created
                return created
            }
        }

    /**
     * AI `terminal` 工具 env=linux 用的执行引擎：在 Linux 沙盒（Ubuntu rootfs + proot）里运行命令，
     * 工作目录是沙盒内 /root/workspace，和 Android 终端的 terminalEngine 完全独立。
     * 沙盒未安装 / 未就绪时返回 null，模型会收到「Linux 沙盒尚未就绪」的提示而不是落到 Android 终端。
     */
    internal val linuxTerminalEngine: LinuxTerminalEngine?
        get() {
            linuxTerminalEngineRef?.let { if (it.available) return it }
            synchronized(this) {
                linuxTerminalEngineRef?.let { if (it.available) return it }
                val sandbox = linuxSandbox
                if (sandbox.state.value.phase != LinuxSandboxPhase.READY) return null
                val nativeDir = File(context.applicationInfo.nativeLibraryDir)
                val created = LinuxTerminalEngine(
                    rootfsProvider = { sandbox.rootfsDir() },
                    nativeLibraryDir = nativeDir,
                    prootTmpDir = sandbox.prootTmpDir(),
                    prepare = { sandbox.prepareForLaunch() },
                    isReady = { sandbox.state.value.phase == LinuxSandboxPhase.READY },
                    commandLog = linuxTerminalCommandLog,
                    echoSink = { text -> linuxTerminalRef?.appendEcho(text) },
                    projectDirProvider = { projectDir },
                    sessionWorkspaceProvider = { linuxWorkspaceDirectory() },
                )
                // 重装 / 删除 rootfs 前先让本会话的 Linux AI 终端进程退出，避免旧 proot 仍持有已删除的 rootfs。
                sandbox.registerShellReleaser { runCatching { created.close() } }
                linuxTerminalEngineRef = created
                return created
            }
        }

    /** 已创建的浏览器实例（没有返回 null，不触发创建）；外部 CDP 桥查询页面列表用。 */
    val existingBrowser: BrowserSession?
        get() = browserRef

    fun selectTerminalKind(kind: TerminalKind) {
        terminalKind = kind
    }

    /** 工作台卡片 / 全屏顶栏的终端一句话状态。 */
    fun terminalSummary(): String = when (terminalKind) {
        TerminalKind.Linux -> {
            val sandbox = linuxSandbox.state.value
            when {
                sandbox.phase == LinuxSandboxPhase.READY -> {
                    val running = linuxTerminalRef?.running == true
                    val suffix = if (running) "运行中" else "已就绪"
                    "Linux 沙盒 · ${LinuxSandboxSpec.DISTRO_LABEL} · $suffix"
                }
                sandbox.running -> {
                    val stage = sandbox.stage
                    if (stage == LinuxInstallStage.DOWNLOAD) {
                        "Linux 沙盒 · 下载中 ${(sandbox.stageProgress * 100).toInt().coerceIn(0, 100)}%"
                    } else {
                        "Linux 沙盒 · ${stage?.label ?: "安装中"}"
                    }
                }
                sandbox.paused -> "Linux 沙盒 · 已暂停 ${(sandbox.stageProgress * 100).toInt().coerceIn(0, 100)}% · 可断点续传"
                sandbox.resetting -> "Linux 沙盒 · 正在重置…"
                sandbox.baseReady -> "Linux 沙盒 · 待安装常用环境"
                sandbox.hasPartialDownload -> "Linux 沙盒 · 已缓存 ${LinuxSandboxController.formatBytes(sandbox.downloadedBytes)} · 可续传"
                else -> "Linux 沙盒 · 未安装"
            }
        }
        TerminalKind.Android -> {
            val session = terminal
            when {
                session.running -> "Android 终端 · /system/bin/sh · 运行中"
                session.starting -> "Android 终端 · /system/bin/sh · 启动中"
                session.started -> "Android 终端 · /system/bin/sh · 已结束"
                else -> "Android 终端 · /system/bin/sh"
            }
        }
    }

    /** 退后台 / 内存吃紧时回收全部 WebView 并结束 shell；标签列表与终端回显保留，需要时按需重建。 */
    fun releaseHeavy() {
        runCatching { browserRef?.persistState() }
        runCatching { browserRef?.releaseAllWebViews() }
        runCatching { terminalRef?.releaseShell() }
        runCatching { linuxTerminalRef?.releaseShell() }
    }

    /** 退到后台：当前会话只回收后台标签的 WebView；内存吃紧（aggressive）时连当前标签一起放掉。 */
    fun trimInBackground(aggressive: Boolean) {
        runCatching { browserRef?.let { if (aggressive) it.releaseAllWebViews() else it.trimMemory() } }
        runCatching { browserRef?.persistState() }
        if (aggressive) {
            // 终端 xterm 也是 WebView：挂起标志让界面把节点移出组合并销毁 WebView，顺带结束 shell；回前台按需重建。
            webViewsSuspended = true
            runCatching { terminalRef?.releaseShell() }
            runCatching { linuxTerminalRef?.releaseShell() }
        }
    }

    /** 回到前台：当前会话的浏览器 / 终端若在后台被回收过，这里原地恢复（不新建未用过的实例）。 */
    fun restoreActive() {
        if (webViewsSuspended) webViewsSuspended = false
        runCatching { browserRef?.ensureActiveWebView() }
        runCatching { terminalRef?.resumeIfStarted() }
        runCatching { if (linuxSandbox.state.value.ready) linuxTerminalRef?.resumeIfStarted() }
    }

    /** 空闲回收：释放超过空闲时限的非当前标签 WebView（标签与地址保留，切回时按 URL 重载）。 */
    fun evictIdle() {
        runCatching { browserRef?.evictIdleTabs() }
    }

    /** 草稿会话转正：浏览器标签存档换到正式会话的 key，Android 终端目录搬迁到正式会话目录（Linux 工作区共用，不搬）。 */
    fun rekey(newKey: String) {
        val oldSafe = safeKey
        val newSafe = safeDirName(newKey)
        runCatching { browserRef?.rekey(newKey) }
        if (newSafe == oldSafe) return
        val oldDir = File(context.filesDir, "terminal/$oldSafe")
        val newDir = File(context.filesDir, "terminal/$newSafe")
        val terminal = terminalRef
        if (terminal != null) {
            if (projectDir != null) {
                // 项目会话：workDir 是项目文件夹，只迁移终端回放存档，绝不搬动 / 删除项目目录。
                runCatching { terminal.rekeyTranscript(newDir, File(newDir, "transcript.bin")) }
            } else {
                runCatching { terminal.relocate(newDir, File(newDir, "transcript.bin")) }
            }
        }
        // AI 的持久 Linux 会话绑着旧的会话目录：直接丢弃，下次调用按当前工作区重建。
        runCatching { linuxTerminalEngineRef?.close() }
        linuxTerminalEngineRef = null
        // 先改 safeKey 再恢复 Linux 交互终端，保证重新拉起的 proot 绑定的是当前工作区。
        safeKey = newSafe
        val linuxTerminal = linuxTerminalRef
        if (linuxTerminal != null) {
            runCatching { linuxTerminal.rekeyTranscript(newDir, File(newDir, "linux-transcript.bin")) }
        }
        // 搬空后的旧会话目录清掉（残留的空目录不算现场）。
        runCatching {
            if (oldDir.isDirectory && oldDir.list()?.isEmpty() == true) oldDir.delete()
        }
    }

    override fun close() {
        runCatching { terminalRef?.close() }
        runCatching { linuxTerminalRef?.close() }
        runCatching { browserRef?.close() }
        runCatching { terminalEngineRef?.close() }
        runCatching { linuxTerminalEngineRef?.close() }
        terminalRef = null
        linuxTerminalRef = null
        browserRef = null
        terminalEngineRef = null
        linuxTerminalEngineRef = null
    }

    companion object {
        /** 会话 key → 可做目录名的安全字符串。 */
        internal fun safeDirName(key: String): String = key.replace(Regex("[^A-Za-z0-9_.-]"), "_")

        /** 每个会话各自的浏览器标签存档 key。 */
        internal fun prefsKeyFor(key: String): String = "browser_tabs_v2_$key"

        /** 全部普通会话共用的 Linux 沙盒工作区（宿主机目录；项目会话改用各自的项目文件夹）。 */
        internal const val SHARED_LINUX_WORKSPACE_DIR = "linux/workspace"

        internal fun sharedLinuxWorkspaceDirectory(context: Context): File =
            File(context.filesDir, SHARED_LINUX_WORKSPACE_DIR).also { runCatching { it.mkdirs() } }
    }
}

// ───────────────────────────── 终端 ─────────────────────────────

/** 终端类型：Android 终端（本机 /system/bin/sh）与 Linux 沙盒（proot Ubuntu）。 */
enum class TerminalKind(val label: String) {
    Android("Android 终端"),
    Linux("Linux 沙盒"),
}


// ───────────────────────────── 浏览器 ─────────────────────────────

/** 真实页面地址：排除起始页 / 内联数据页，只有它们才进入标签导航历史。 */
internal fun isRealBrowserUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    return !url.startsWith("about:") && !url.startsWith("data:")
}

/**
 * 恢复标签历史时，把存档里的「当前地址 / 当前索引」与真实历史重新对齐：
 * - 当前地址就在历史里：以它的下标为准（旧存档下标漂移也能纠正）；
 * - 当前地址还没写进历史（比如加载途中被杀进程）：保留当前下标之前的历史并追加当前地址，前进分支丢弃；
 * - 历史为空：只留当前地址。
 */
internal fun reconcileTabHistory(
    savedHistory: List<String>,
    savedIndex: Int,
    savedUrl: String,
): Pair<List<String>, Int> {
    if (savedUrl.isBlank()) return emptyList<String>() to -1
    val real = savedHistory.filter { isRealBrowserUrl(it) }
    if (real.isEmpty()) return listOf(savedUrl) to 0
    val existing = real.indexOf(savedUrl)
    if (existing >= 0) return real to existing
    val keep = (savedIndex + 1).coerceIn(0, real.size)
    val rebuilt = real.take(keep).toMutableList()
    rebuilt.add(savedUrl)
    return rebuilt to rebuilt.lastIndex
}

/** 判定「页面仍处于用户缩放状态」的容差：缩放倍率偏离 1 超过 2% 才算缩放。 */
internal const val ZOOM_SCALE_EPSILON = 0.02f

/**
 * 计算把用户双指缩放过的页面复位到默认比例时传给 [WebView.zoomBy] 的相对倍率（会被 WebView 钳制到缩放上下限）。
 * [relativeZoom] 是当前缩放倍率（1 = 默认比例，>1 放大、<1 缩小）；返回 null 表示已在默认比例（容差内）或倍率无效，无需复位。
 */
internal fun browserZoomResetFactor(relativeZoom: Float, epsilon: Float = ZOOM_SCALE_EPSILON): Float? {
    if (!relativeZoom.isFinite() || relativeZoom <= 0f) return null
    if (abs(relativeZoom - 1f) <= epsilon) return null
    return (1f / relativeZoom).coerceIn(0.01f, 100f)
}

/**
 * 读页面失败的两种状态，给模型的提示必须分开：
 * - 页面尚未就绪：视图 / 加载 / 脚本还没准备好，稍后重试有意义；
 * - 无法读取内容：页面已经加载完，但读不出内容（加载失败、空白页、Canvas 页面等），再等也一样。
 */
internal enum class PageReadFailure {
    /** 标签没有可用的 WebView：还没创建或已被回收。 */
    NO_VIEW,

    /** WebView 还没完成布局（宽或高为 0）。 */
    NOT_LAID_OUT,

    /** 标签还没开始加载（被回收 / 恢复出来，等待重载），或还没收到任何加载进度。 */
    NOT_STARTED,

    /** 页面还在加载中。 */
    LOADING,

    /** 页面脚本超时无响应（渲染进程卡死 / 崩溃），已自动重建标签仍未恢复。 */
    UNRESPONSIVE,

    /** 页面加载失败（网络错误等）。 */
    LOAD_FAILED,

    /** 页面已加载，但脚本没有返回可读取的内容（空白页、纯图片 / Canvas 页面、内嵌查看器等）。 */
    NO_CONTENT,
}

/**
 * 按标签当前状态判断读页面失败属于哪一种。入参取自 [BrowserTab] 上的现成状态，抽成纯函数方便单测。
 * 顺序：先判页面有没有准备好（没有视图 → 没布局 → 没开始加载 → 脚本无响应 → 还在加载 → 加载失败 → 没有进度），
 * 最后才归到「页面已就绪但读不出内容」。
 */
internal fun classifyPageReadFailure(
    hasView: Boolean,
    viewWidth: Int,
    viewHeight: Int,
    needsLoad: Boolean,
    wedged: Boolean,
    loading: Boolean,
    progress: Int,
    loadError: String?,
): PageReadFailure = when {
    !hasView -> PageReadFailure.NO_VIEW
    viewWidth <= 0 || viewHeight <= 0 -> PageReadFailure.NOT_LAID_OUT
    needsLoad -> PageReadFailure.NOT_STARTED
    wedged -> PageReadFailure.UNRESPONSIVE
    loading -> PageReadFailure.LOADING
    !loadError.isNullOrBlank() -> PageReadFailure.LOAD_FAILED
    progress <= 0 -> PageReadFailure.NOT_STARTED
    else -> PageReadFailure.NO_CONTENT
}

/**
 * 读页面失败时给模型的一句话提示：保留「页面尚未就绪」/「无法读取内容」两个大类，后面带具体原因。
 * 只有页面尚未就绪才提示「请稍后重试」；无法读取内容的页面等多久都一样，不能让模型空转重试。
 */
internal fun pageReadFailureNotice(
    failure: PageReadFailure,
    progress: Int = 0,
    loadError: String? = null,
): String = when (failure) {
    PageReadFailure.NO_VIEW -> "页面尚未就绪：标签页还没有可用的页面视图（可能刚创建或已被回收），请稍后重试"
    PageReadFailure.NOT_LAID_OUT -> "页面尚未就绪：页面视图还没有尺寸（未完成布局），请稍后重试"
    PageReadFailure.NOT_STARTED -> "页面尚未就绪：标签页还没有开始加载，请稍后重试"
    PageReadFailure.LOADING -> "页面尚未就绪：页面还在加载中（进度约 ${progress.coerceIn(0, 100)}%），请稍后重试"
    PageReadFailure.UNRESPONSIVE -> "页面尚未就绪：页面脚本无响应（渲染进程可能卡死或崩溃），已自动重建标签仍未恢复"
    PageReadFailure.LOAD_FAILED ->
        "无法读取内容：页面加载失败（${loadError?.trim().orEmpty().ifBlank { "未知错误" }.take(80)}）"
    PageReadFailure.NO_CONTENT ->
        "无法读取内容：页面已加载，但脚本没有返回可读取的内容（可能是空白页、纯图片 / Canvas 页面或内嵌查看器）"
}

/**
 * 动作之后是否出现了新的导航：从空闲变为加载中、文档代次变化（整页导航 / SPA 路由），或等待器已完成。
 * 动作前就在 loading 的旧加载不算「新开始」；同一份旧加载的收尾也由代次是否变化来区分。
 */
internal fun navigationWaitStarted(
    genBefore: Int,
    genNow: Int,
    wasLoading: Boolean,
    loadingNow: Boolean,
    waiterCompleted: Boolean,
): Boolean = (!wasLoading && loadingNow) || genNow != genBefore || waiterCompleted

/** 导航等待结果：只有文档代次真的变了才算这次动作触发了跳转；代次变了且已完成加载返回 true。 */
internal fun navigationWaitOutcome(
    genBefore: Int,
    genNow: Int,
    loadingNow: Boolean,
    finished: Boolean,
): Boolean {
    if (genNow == genBefore) return false
    return if (!loadingNow) true else finished
}

/** WebView 的 DownloadListener 回调：内置浏览器不会保存下载，只记下触发的下载给 click 结果提示模型。 */
internal data class BrowserDownloadSignal(
    val url: String,
    val mimeType: String,
    val contentDisposition: String,
    val contentLength: Long,
    val at: Long,
)

/**
 * 从 Content-Disposition / 下载地址猜文件名：优先 filename*（UTF-8''…）与 filename，其次 URL 路径最后一段。
 * 结果经交付文件名清洗（去掉分隔符与控制字符），不会返回空串。
 */
internal fun guessDownloadFileName(downloadUrl: String, contentDisposition: String): String {
    val cd = contentDisposition.trim()
    val star = Regex("""filename\*\s*=\s*(?:UTF-8'')?['"]?([^;'"]+)""", RegexOption.IGNORE_CASE)
        .find(cd)?.groupValues?.getOrNull(1)
    val plain = Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
        .find(cd)?.groupValues?.getOrNull(1)
    val decoded = (star ?: plain)?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
        runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }
    val fromUrlRaw = downloadUrl.substringBefore('#').substringBefore('?').trimEnd('/').substringAfterLast('/')
    val fromUrl = fromUrlRaw.takeIf { it.isNotBlank() }?.let { raw ->
        runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
    } ?: "download.bin"
    return sanitizeDeliveredName(decoded ?: fromUrl)
}

/** 浏览器里的一个标签页：各自持有独立 WebView 与导航状态（多标签）。 */
class BrowserTab internal constructor(internal val owner: BrowserSession, val id: Long) {
    /** 自己维护的导航历史：WebView 被回收 / 应用重启 / 渲染进程重建后依然能后退、前进。 */
    internal val history = mutableListOf<String>()
    internal var historyIndex: Int = -1

    /** 最近一次点击触发的下载请求（WebView 默认直接丢弃，不会保存文件）。 */
    @Volatile internal var lastDownload: BrowserDownloadSignal? = null
    /**
     * 当前挂着的 WebView（Compose 状态：创建 / 回收时通知界面重新挂载）。
     * 后台标签超过存活上限或会话切走时会被回收成 null，保留 url / title，再次用到时按 URL 重建。
     */
    internal var webViewRef by mutableStateOf<WebView?>(null)

    /** 这个标签页自己的页面桥：每页串行队列 + 页面代次 + 最近观察（参照常见的 page-scoped bridge 设计）。 */
    internal val bridge: PageBridge by lazy(LazyThreadSafetyMode.NONE) { PageBridge(owner, this) }

    /** 最近一次为智能体截图 / 快照时的 WebView 像素尺寸与逻辑视口，用于检测窗口尺寸变化导致的页面重排。 */
    @Volatile internal var observedViewportPxW: Int = 0
    @Volatile internal var observedViewportPxH: Int = 0
    @Volatile internal var observedViewportLabel: String = ""

    /** 最近一次使用时间：WebView 回收按它做 LRU。 */
    internal var lastUsedAt: Long = 0L

    /** 是否由智能体打开：标签数到达上限时优先清理这类标签，尽量保住用户手动开的标签。 */
    internal var createdByAi: Boolean = false

    internal val webView: WebView
        get() = peekWebView() ?: owner.createWebView(this).also {
            webViewRef = it
            lastUsedAt = SystemClock.uptimeMillis()
        }

    /** 不触发创建：界面宿主只挂已经存在的 WebView，避免后台标签被界面重新建出来。 */
    fun peekWebView(): WebView? = webViewRef

    /** 回收这个标签的 WebView（只放内存，不丢标签）：停在真实页面的下次切回来按 [url] 重新载入。 */
    internal fun releaseWebView() {
        val view = webViewRef ?: return
        webViewRef = null
        // 文档代次 +1：旧的观察编号与 iframe 全局编号全部失效，重建后必须重新 browser(action=\"snapshot\")。
        bridge.invalidate()
        waiter?.complete(false)
        waiter = null
        wedged = false
        framePeers.clear()
        runCatching { view.stopLoading() }
        runCatching { (view.parent as? ViewGroup)?.removeView(view) }
        // 先卸掉页面再销毁，避免销毁时仍在解码 / 执行脚本。
        runCatching { view.loadUrl("about:blank") }
        runCatching { view.destroy() }
        mainFrameLoading = false
        loading = false
        progress = 0
        canGoBack = historyIndex > 0
        canGoForward = historyIndex in 0 until history.size - 1
        if (!startPage && url.isNotBlank()) needsLoad = true
    }

    var title by mutableStateOf("新标签页")
        internal set
    var url by mutableStateOf("")
        internal set
    var loading by mutableStateOf(false)
        internal set

    /**
     * 主文档是否真的在加载：onPageStarted 置 true，onPageFinished / 加载失败 / 重建时置 false。
     * onProgressChanged 可能晚于 onPageFinished 到达，不能只凭进度回调把 [loading] 重新置回 true，
     * 否则后续点击会把残留的 loading 误当成「有导航正在开始」，白等满 16 秒加载超时。
     */
    internal var mainFrameLoading: Boolean = false
    var progress by mutableIntStateOf(0)
        internal set
    var canGoBack by mutableStateOf(false)
        internal set
    var canGoForward by mutableStateOf(false)
        internal set
    var loadError by mutableStateOf<String?>(null)
        internal set

    /** 主文档最近一次收到的 HTTP 错误状态码（404 / 500 等）；0 表示没有错误。 */
    @Volatile internal var httpStatus: Int = 0

    /** 渲染进程崩溃 / 脚本超时被判定为无响应：下次操作前需要重建 WebView 并按 URL 重载。 */
    internal var wedged by mutableStateOf(false)

    /** 该标签最近一次被自动重建的原因（如渲染进程崩溃），界面顶部提示条可读取。 */
    var rebuildNotice by mutableStateOf<String?>(null)
        internal set

    /** 是否还停在内置起始页（此时地址栏显示占位文案而不是 about:blank）。 */
    internal var startPage by mutableStateOf(true)

    /** 是否以电脑版访问（按标签切换，默认取浏览器设置里的「默认访问方式」）：开启后该标签用桌面 UA 并重载页面。 */
    internal var desktopSite by mutableStateOf(owner.browserSettings.defaultDesktopSite)

    /** 从磁盘恢复出来但还没真正载入过（或 WebView 被回收过）的标签：首次切到它时再 loadUrl。 */
    internal var needsLoad by mutableStateOf(false)

    /** 导航等待器：onPageFinished / 加载失败时完成。 */
    internal var waiter: CompletableDeferred<Boolean>? = null

    /** [armWaiter] 时的页面代次与 loading 状态：用来判断动作之后是否真的开始了新的导航，而不是旧加载的残留。 */
    internal var waiterGen: Int = 0
    internal var waiterWasLoading: Boolean = false

    /** 注入到每个子帧（含跨域 iframe）的应答脚本注册表：fid → 回信通道与自身/子 iframe 几何信息。 */
    internal val framePeers = ConcurrentHashMap<String, FramePeer>()

    /** 地址栏里显示的地址。 */
    val addressText: String get() = if (startPage) "" else url

    /** 标签条上的标题：非起始页在真实标题到达前先用域名兜底，恢复出来的多标签不会全显示「新标签页」。 */
    val tabTitle: String
        get() {
            if (startPage) return "新标签页"
            val known = title.trim()
            if (known.isNotEmpty() && known != "新标签页" && known != "about:blank") return known
            val host = runCatching { Uri.parse(url).host }.getOrNull()
            return host?.takeIf { it.isNotBlank() } ?: url.takeIf { it.isNotBlank() }?.take(28) ?: "新标签页"
        }

    internal fun restoreState(
        savedUrl: String,
        savedTitle: String,
        savedHistory: List<String> = emptyList(),
        savedIndex: Int = -1,
    ) {
        val (restoredHistory, restoredIndex) = reconcileTabHistory(savedHistory, savedIndex, savedUrl)
        history.clear()
        history.addAll(restoredHistory)
        historyIndex = restoredIndex
        if (savedUrl.isBlank()) {
            startPage = true
            needsLoad = false
            title = "新标签页"
            url = ""
            canGoBack = false
            canGoForward = false
        } else {
            startPage = false
            title = savedTitle.ifBlank { "新标签页" }
            url = savedUrl
            needsLoad = true
            canGoBack = historyIndex > 0
            canGoForward = historyIndex in 0 until history.size - 1
        }
    }
}

/** 子帧桥的一个对等体：跨域 iframe 内注入脚本的随机 fid、回信代理，以及它上报的自身尺寸与直接子 iframe 列表。 */
internal class FramePeer(
    val fid: String,
    var proxy: JavaScriptReplyProxy,
    var origin: String = "",
    var url: String = "",
    var innerW: Int = 0,
    var innerH: Int = 0,
    var children: JSONArray? = null,
    var updatedAt: Long = 0L,
    /** 连续多少次广播没有应答：旧文档里的 iframe 对等体永远不会再回话，连续失联后剔除。 */
    var missCount: Int = 0,
)

/**
 * 内置浏览器（参照常见浏览器面板）：多标签页 + 标签条、后退/前进/刷新工具栏、地址栏与加载进度条；
 * 标签页会写入 SharedPreferences，应用重启后按上次的标签与当前页恢复；
 * 同时实现 [BrowserDriver]，让 AI 通过 browser_* 工具实时驱动同一个 WebView 搜索、点击、输入、读取。
 */
@SuppressLint("SetJavaScriptEnabled")
class BrowserSession(
    private val context: Context,
    initialConversationKey: String = WorkspaceSessionStore.DRAFT_KEY,
    initialSettings: BrowserSettings = BrowserSettings(),
) : Closeable, BrowserDriver {
    /** 所在会话 key（草稿转正时由 [rekey] 更新）：CDP page id 带上它，不同会话的同号标签不会撞车。 */
    @Volatile
    internal var conversationKey: String = initialConversationKey
        private set

    val tabs = mutableStateListOf<BrowserTab>()
    var activeTabId by mutableLongStateOf(0L)
        private set
    var started by mutableStateOf(false)
        private set

    /** 浏览器设置（UA 预设 / 自定义 UA / 默认大小）：改动立即写入所有已创建的 WebView。 */
    var browserSettings by mutableStateOf(initialSettings.normalized())
        private set

    /** 系统 WebView 默认 UA：UA 预设为「默认」（或自定义留空）时用它。 */
    private val systemUserAgent: String by lazy {
        runCatching { WebSettings.getDefaultUserAgent(context) }.getOrDefault("")
    }

    /**
     * 应用新的浏览器设置：
     * - 默认大小（textZoom）与 UA 立即写到每个已存在的 WebView；
     * - 「默认访问方式」变化时所有标签同步切换（清掉按标签临时切过的状态）；
     * - UA 变了，已打开的页面要重新请求才生效，自动重载（AI 正在驱动页面时不打断它）。
     */
    fun applySettings(next: BrowserSettings) {
        val normalized = next.normalized()
        if (normalized == browserSettings) return
        val previous = browserSettings
        val previousUas = tabs.associate { it.id to previous.effectiveUserAgent(systemUserAgent, it.desktopSite) }
        browserSettings = normalized
        if (normalized.defaultDesktopSite != previous.defaultDesktopSite) {
            tabs.forEach { tab -> tab.desktopSite = normalized.defaultDesktopSite }
        }
        var uaChanged = false
        tabs.forEach { tab ->
            val nextUa = normalized.effectiveUserAgent(systemUserAgent, tab.desktopSite)
            if (previousUas[tab.id] != nextUa) uaChanged = true
            tab.peekWebView()?.let { applySettingsToWebView(tab, it) }
        }
        if (uaChanged) reloadForSettingsChange()
        persistState()
    }

    private fun applySettingsToWebView(tab: BrowserTab, view: WebView) {
        runCatching {
            val ua = browserSettings.effectiveUserAgent(systemUserAgent, tab.desktopSite)
            view.settings.apply {
                if (ua.isNotBlank() && userAgentString != ua) userAgentString = ua
                if (textZoom != browserSettings.defaultSize) textZoom = browserSettings.defaultSize
            }
            applyUserAgentHints(view, desktop = isDesktopUa(ua))
        }
    }

    /**
     * UA Client Hints（Sec-CH-UA-Mobile / Sec-CH-UA-Platform 与 navigator.userAgentData）：
     * 只改 userAgentString 时它们仍是手机的 `?1` / Android，按 Client Hints 判断设备类型的站点照样返回手机版。
     * 电脑版访问时覆盖成桌面 Windows 元数据；退回手机版时恢复 Android 手机元数据。系统 WebView 不支持时跳过。
     */
    private fun applyUserAgentHints(view: WebView, desktop: Boolean) {
        if (!uaMetadataSupported) return
        runCatching {
            val formFactors = uaFormFactorsSupported
            WebSettingsCompat.setUserAgentMetadata(
                view.settings,
                if (desktop) desktopUaMetadata(formFactors) else mobileUaMetadata(formFactors),
            )
        }
    }

    /** 切换某个标签的「电脑版访问」：更新 UA / Client Hints 并重新请求当前页面（起始页不用重载，下次打开的网页生效）。 */
    fun setDesktopSite(tab: BrowserTab, desktop: Boolean) {
        if (tab.desktopSite == desktop) return
        tab.desktopSite = desktop
        tab.peekWebView()?.let { applySettingsToWebView(tab, it) }
        reloadAfterUserAgentChange(tab)
        persistState()
    }

    /**
     * UA 变化后重新请求当前页（起始页跳过）。先清 HTTP 缓存再 reload：有些站点不按 Vary: User-Agent
     * 区分缓存，单靠 reload 可能直接拿回缓存里的手机版 HTML。[interruptAi] 为 false 时 AI 驱动网页期间不打断。
     */
    private fun reloadAfterUserAgentChange(tab: BrowserTab, interruptAi: Boolean = true) {
        val view = tab.peekWebView() ?: return
        if (tab.startPage || tab.url.isBlank()) return
        if (!interruptAi && aiRunning > 0) return
        runCatching {
            view.clearCache(true)
            view.reload()
        }
    }

    /** UA 变化后重载已加载的页面（起始页跳过）；AI 驱动网页期间不打断。 */
    private fun reloadForSettingsChange() {
        tabs.forEach { tab -> reloadAfterUserAgentChange(tab, interruptAi = false) }
    }

    /** 正在被智能体驱动的标签页 → 当前动作（如「正在搜索「xxx」」）。独立并发批里可以同时有多个标签页。 */
    private val aiTabStatus = mutableStateMapOf<Long, String>()

    /** 智能体操控状态：null 表示空闲；单个动作时是当前动作，多个标签页并发时是「正在并行处理 N 个标签页」。 */
    val aiStatus: String?
        get() = when (aiTabStatus.size) {
            0 -> null
            1 -> aiTabStatus.values.first()
            else -> "正在并行处理 ${aiTabStatus.size} 个标签页"
        }

    /** 智能体正在操作的标签页 id 集合；标签条据此给这些标签加流光。 */
    val aiBusyTabIds: Set<Long> get() = aiTabStatus.keys

    /** 智能体最近一次驱动的标签页 id（0 表示空闲）。 */
    var aiTabId by mutableLongStateOf(0L)
        private set

    /** 智能体最近一次完成的动作，空闲时用于回顾。 */
    var aiLastAction by mutableStateOf("")
        private set

    /** 面板提示条（页面无响应已重建 / 渲染进程崩溃已恢复等）：显示在浏览器内容区顶部，点一下或几秒后消失。 */
    var notice by mutableStateOf<String?>(null)
        private set

    /** 宿主重绑计数器：全屏面板关闭后递增，通知工作台小窗里的 AndroidView 把 WebView 重新挂回来（避免黑屏）。 */
    var hostEpoch by mutableIntStateOf(0)
        private set

    fun requestHostRebind() {
        hostEpoch++
    }

    fun dismissNotice() {
        notice = null
    }

    private var nextTabId = 1L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 本会话的标签存档 key（按对话隔离）。 */
    @Volatile
    private var prefsKey: String = WorkspaceSessions.prefsKeyFor(initialConversationKey)

    /**
     * 会话结构锁：只保护「新建 / 切换标签」这类会改动会话结构的短操作；
     * 页面内动作按标签各自排队（[PageBridge.queue]），不同标签之间不再互相阻塞。
     */
    private val navMutex = Mutex()

    /** 当前正在执行的智能体 / CDP 页面动作计数（多个标签可能同时在被驱动）。 */
    private var aiRunning = 0

    /** 当前系统 WebView 是否支持多 Frame 注入桥（addDocumentStartJavaScript + addWebMessageListener）。 */
    private val frameBridgeSupported: Boolean by lazy {
        runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        }.getOrDefault(false)
    }

    /** 当前系统 WebView 是否支持覆盖 UA Client Hints 元数据（WebSettingsCompat.setUserAgentMetadata）。 */
    private val uaMetadataSupported: Boolean by lazy {
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA) }.getOrDefault(false)
    }

    /** 当前系统 WebView 是否支持在 UA 元数据里带 Form-Factors（较新的 WebView 才有）。 */
    private val uaFormFactorsSupported: Boolean by lazy {
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA_FORM_FACTORS) }.getOrDefault(false)
    }

    /** 子帧命令的待回信表：rid → 等待结果的 deferred（由 onPostMessage 回调完成）。 */
    private val framePending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()

    val activeTab: BrowserTab?
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()

    override val available: Boolean get() = true

    fun ensureStarted() {
        if (started) return
        started = true
        if (tabs.isEmpty()) restoreSavedTabs()
        if (tabs.isEmpty()) {
            val tab = BrowserTab(this, nextTabId++)
            tabs.add(tab)
            activeTabId = tab.id
            showStartPage(tab)
        } else {
            val tab = activeTab ?: tabs.first()
            activeTabId = tab.id
            tab.lastUsedAt = SystemClock.uptimeMillis()
            if (tab.needsLoad && tab.url.isNotBlank()) loadInTab(tab, tab.url)
        }
        trimLiveWebViews()
    }

    /** 从本会话的 SharedPreferences 存档恢复标签页（只恢复地址与标题，内容在切到该标签时再载入）。 */
    private fun restoreSavedTabs() {
        val key = prefsKey
        val raw = prefs.getString(key, null) ?: run {
            // 旧版全局存档迁移：首次给某个会话用一次，之后各会话各自独立。
            val legacy = prefs.getString(LEGACY_KEY_TABS, null) ?: return
            prefs.edit().putString(key, legacy).remove(LEGACY_KEY_TABS).apply()
            legacy
        }
        runCatching {
            val root = JSONObject(raw)
            val arr = root.optJSONArray("tabs") ?: return
            val savedActive = root.optInt("active", 0)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val tab = BrowserTab(this, nextTabId++)
                val histArr = o.optJSONArray("history")
                val hist = ArrayList<String>()
                if (histArr != null) {
                    for (j in 0 until histArr.length()) {
                        val u = histArr.optString(j)
                        if (u.isNotBlank()) hist.add(u)
                    }
                }
                tab.restoreState(o.optString("url").trim(), o.optString("title"), hist, o.optInt("hindex", -1))
                tab.createdByAi = o.optBoolean("ai", false)
                tab.desktopSite = o.optBoolean("desktop", tab.desktopSite)
                tabs.add(tab)
            }
            if (tabs.isNotEmpty()) {
                activeTabId = (tabs.getOrNull(savedActive) ?: tabs.first()).id
            }
        }
    }

    /** 把当前标签列表与当前标签页落盘（按会话存档）：应用被杀 / 重启后仍能恢复。 */
    fun persistState() {
        runCatching {
            val arr = JSONArray()
            var activeIndex = 0
            tabs.forEachIndexed { index, tab ->
                if (tab.id == activeTabId) activeIndex = index
                val o = JSONObject()
                o.put("url", if (tab.startPage) "" else tab.url)
                o.put("title", if (tab.startPage) "" else tab.title)
                if (tab.createdByAi) o.put("ai", true)
                o.put("desktop", tab.desktopSite)
                if (!tab.startPage && tab.history.isNotEmpty()) {
                    val hist = JSONArray()
                    tab.history.forEach { hist.put(it) }
                    o.put("history", hist)
                    o.put("hindex", tab.historyIndex)
                }
                arr.put(o)
            }
            val root = JSONObject()
            root.put("tabs", arr)
            root.put("active", activeIndex)
            prefs.edit().putString(prefsKey, root.toString()).apply()
        }
    }

    /** 草稿会话转正：把标签存档从草稿 key 迁到正式会话 key。 */
    fun rekey(newConversationKey: String) {
        val next = WorkspaceSessions.prefsKeyFor(newConversationKey)
        val old = prefsKey
        if (next == old) return
        conversationKey = newConversationKey
        prefsKey = next
        runCatching { prefs.edit().remove(old).apply() }
        persistState()
    }

    /** 新建标签页并切过去；[url] 为空时停在起始页。超过标签上限时先关掉最久没用的非当前标签。 */
    fun newTab(url: String? = null): BrowserTab {
        ensureStarted()
        enforceTabLimit()
        val tab = BrowserTab(this, nextTabId++)
        tab.lastUsedAt = SystemClock.uptimeMillis()
        tabs.add(tab)
        activeTabId = tab.id
        if (url.isNullOrBlank()) {
            showStartPage(tab)
            persistState()
            trimLiveWebViews()
        } else {
            loadInTab(tab, normalizeInput(url))
        }
        return tab
    }

    fun selectTab(id: Long) {
        val tab = tabs.firstOrNull { it.id == id } ?: return
        activateTab(tab)
        persistState()
    }

    /** 切到某个标签：被回收过 WebView 的按保存的 URL 重载，起始页标签没有 WebView 的补一个。 */
    private fun activateTab(tab: BrowserTab) {
        activeTabId = tab.id
        tab.lastUsedAt = SystemClock.uptimeMillis()
        when {
            tab.needsLoad && tab.url.isNotBlank() -> loadInTab(tab, tab.url)
            tab.peekWebView() == null ->
                showStartPage(tab)
        }
        trimLiveWebViews()
    }

    /** 界面切回本会话 / 进入浏览器面板时调用：保证当前标签有 WebView（被回收过的按 URL 重建）。 */
    fun ensureActiveWebView() {
        ensureStarted()
        val tab = activeTab ?: return
        activateTab(tab)
    }

    /** 关闭标签页；关掉最后一个时留下一个全新的起始页标签。 */
    fun closeTab(id: Long) {
        val index = tabs.indexOfFirst { it.id == id }
        if (index < 0) return
        val tab = tabs[index]
        tabs.removeAt(index)
        runCatching { tab.releaseWebView() }
        if (tabs.isEmpty()) {
            val fresh = BrowserTab(this, nextTabId++)
            fresh.lastUsedAt = SystemClock.uptimeMillis()
            tabs.add(fresh)
            activeTabId = fresh.id
            showStartPage(fresh)
        } else if (activeTabId == id) {
            val next = tabs[(index - 1).coerceAtLeast(0)]
            activateTab(next)
        }
        trimLiveWebViews()
        persistState()
    }

    /** 标签是否正被智能体使用（正在驱动，或刚 loadInTab 还在等加载完成）：标签上限淘汰与 WebView 回收都不能动它。 */
    private fun isAiBusy(tab: BrowserTab): Boolean = tab.id in aiTabStatus || tab.waiter != null

    /** 标签超过上限时关掉最久没用且不是当前标签的标签：优先清理智能体开的标签，尽量保住用户手动开的标签；正在被智能体使用的标签不淘汰。 */
    private fun enforceTabLimit() {
        while (tabs.size >= MAX_TABS) {
            val victim = tabs
                .filter { it.id != activeTabId && !isAiBusy(it) }
                .minWithOrNull(
                    compareBy<BrowserTab> { if (it.createdByAi) 0 else 1 }
                        .thenBy { it.lastUsedAt },
                ) ?: break
            val index = tabs.indexOfFirst { it.id == victim.id }
            if (index < 0) break
            tabs.removeAt(index)
            runCatching { victim.releaseWebView() }
        }
    }

    /**
     * 存活 WebView 数量限制：超过 [MAX_LIVE_WEBVIEWS] 时回收最久没用的非当前标签的 WebView，
     * 只留地址和标题，切回该标签时再按 URL 重载 —— 标签可以留着，内存不会一直涨。
     * 智能体正在并发驱动的标签不回收（回收会打断加载），等这批动作结束后由 [driveTab] 再统一清理。
     */
    fun trimLiveWebViews() {
        val live = tabs.count { it.peekWebView() != null }
        if (live <= MAX_LIVE_WEBVIEWS) return
        var excess = live - MAX_LIVE_WEBVIEWS
        val candidates = tabs
            .filter { it.id != activeTabId && it.peekWebView() != null && !isAiBusy(it) }
            .sortedBy { it.lastUsedAt }
        for (tab in candidates) {
            if (excess <= 0) break
            tab.releaseWebView()
            excess--
        }
        persistState()
    }

    /** 退到后台：保留当前标签与最近用过的标签（总数不超过 [MAX_LIVE_WEBVIEWS]），更久未用的才回收。 */
    fun trimMemory() {
        trimLiveWebViews()
        persistState()
    }

    /** 会话切走 / 内存吃紧：全部标签的 WebView 回收（标签列表与地址保留，切回后按需重建）。 */
    fun releaseAllWebViews() {
        val current = activeTabId
        tabs.forEach { if (it.peekWebView() != null) it.releaseWebView() }
        runCatching { tabs.firstOrNull { it.id == current }?.let { if (it.startPage) it.needsLoad = false } }
    }

    /** 地址栏 / 起始页 / 智能体共用的入口：补全 scheme 或按偏好的搜索引擎搜索。 */
    fun normalizeInput(raw: String): String {
        val q = WebUrlNormalizer.normalize(raw)
        return when {
            q.startsWith("http://", true) || q.startsWith("https://", true) -> q
            !q.contains(' ') && (q.contains('.') || q.equals("localhost", true)) -> "https://$q"
            else -> browserSettings.searchUrl(q)
        }
    }

    fun load(input: String) {
        ensureStarted()
        val tab = activeTab ?: return
        val q = input.trim()
        if (q.isEmpty()) return
        loadInTab(tab, normalizeInput(q))
    }

    private fun loadInTab(tab: BrowserTab, url: String) {
        tab.startPage = false
        tab.needsLoad = false
        tab.loadError = null
        tab.httpStatus = 0
        tab.url = url
        tab.lastUsedAt = SystemClock.uptimeMillis()
        activeTabId = tab.id
        armWaiter(tab)
        tab.webView.loadUrl(url)
        persistState()
        trimLiveWebViews()
    }

    fun reloadOrStop() {
        val tab = activeTab ?: return
        when {
            tab.needsLoad && tab.url.isNotBlank() -> loadInTab(tab, tab.url)
            tab.loading -> runCatching { tab.webView.stopLoading() }
            else -> tab.webView.reload()
        }
    }

    fun goBack() {
        val tab = activeTab ?: return
        if (!tab.needsLoad && tab.peekWebView()?.canGoBack() == true) {
            tab.webView.goBack()
            return
        }
        // WebView 历史丢失（应用重启 / 标签被回收重建 / 渲染进程重建）时回退到自维护历史。
        val prev = tab.history.getOrNull(tab.historyIndex - 1) ?: return
        loadInTab(tab, prev)
    }

    fun goForward() {
        val tab = activeTab ?: return
        if (!tab.needsLoad && tab.peekWebView()?.canGoForward() == true) {
            tab.webView.goForward()
            return
        }
        val next = tab.history.getOrNull(tab.historyIndex + 1) ?: return
        loadInTab(tab, next)
    }

    /** 同步自维护导航历史：前进、后退、新跳转都按当前索引归位，并落盘持久化。 */
    private fun recordHistory(tab: BrowserTab, url: String) {
        if (!isRealUrl(url)) return
        val list = tab.history
        val idx = tab.historyIndex
        when {
            idx in list.indices && list[idx] == url -> {}
            idx > 0 && list.getOrNull(idx - 1) == url -> tab.historyIndex = idx - 1
            idx >= 0 && list.getOrNull(idx + 1) == url -> tab.historyIndex = idx + 1
            else -> {
                while (list.size > idx + 1) list.removeAt(list.size - 1)
                if (list.lastOrNull() != url) list.add(url)
                while (list.size > 80) list.removeAt(0)
                tab.historyIndex = list.size - 1
            }
        }
        tab.canGoBack = tab.historyIndex > 0
        tab.canGoForward = tab.historyIndex in 0 until list.size - 1
        persistState()
    }

    /** 当前配色指纹（明暗 + 强调色）：起始页跟随它重绘。 */
    private var startPageTheme = ""

    /** 载入默认起始页（按当前 Vapor 配色生成），并记住载入时的配色指纹。 */
    private fun showStartPage(tab: BrowserTab) {
        startPageTheme = startPageThemeKey()
        tab.webView.loadDataWithBaseURL(null, startPageHtml(), "text/html", "utf-8", null)
    }

    /** 外观切换（明暗 / 强调色）后，把停在起始页的标签按新风格重绘；不在起始页的标签不动。 */
    fun refreshStartPageTheme() {
        val key = startPageThemeKey()
        if (key == startPageTheme) return
        startPageTheme = key
        tabs.forEach { tab ->
            if (tab.startPage) {
                runCatching { tab.webView.loadDataWithBaseURL(null, startPageHtml(), "text/html", "utf-8", null) }
            }
        }
    }

    /** 回到内置起始页：停掉当前加载，把当前标签恢复成「新标签页」。 */
    fun goHome() {
        ensureStarted()
        val tab = activeTab ?: return
        runCatching { tab.webView.stopLoading() }
        tab.waiter?.complete(false)
        tab.waiter = null
        tab.startPage = true
        tab.needsLoad = false
        tab.loadError = null
        tab.mainFrameLoading = false
        tab.loading = false
        tab.progress = 0
        tab.url = ""
        tab.title = "新标签页"
        tab.history.clear()
        tab.historyIndex = -1
        tab.canGoBack = false
        tab.canGoForward = false
        showStartPage(tab)
        persistState()
    }

    /** 顶栏 / 卡片用的实时状态一句话。 */
    fun statusLine(): String {
        val ai = aiStatus
        if (ai != null) return "智能体使用中 · $ai"
        if (!started) return "尚未载入"
        val tab = activeTab ?: return "起始页 · 输入网址开始浏览"
        if (tab.startPage || tab.url.isBlank()) return "起始页 · 输入网址开始浏览"
        val host = runCatching { Uri.parse(tab.url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: tab.url
        return when {
            tab.loading -> "载入中 ${tab.progress}% · $host"
            tab.needsLoad -> "${tab.tabTitle} · $host"
            else -> "${tab.title.ifBlank { host }} · $host"
        }
    }

    internal fun createWebView(tab: BrowserTab): WebView = WebView(context).apply {
        // 与工作台页面底色一致：深色近黑、浅色纯白，起始页在浅色模式下也不会先闪一下深色底。
        setBackgroundColor(if (VaporColors.isLight) 0xFFFFFFFF.toInt() else 0xFF1A1A1A.toInt())
        // 只认当前挂在标签上的这个 WebView 实例：被回收 / 重建的旧视图在 destroy 前可能还会补发
        // about:blank 的 onPageFinished / onReceivedTitle / onProgressChanged，不能让它覆盖新视图的标签状态。
        val isStaleView: (WebView?) -> Boolean = { v -> v != null && v !== tab.peekWebView() }
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            // 双指缩放只服务用户查看：打开 WebView 内置缩放（含双指捏合），但不显示屏幕上那对缩放按钮。
            // 智能体驱动前会把缩放复位到页面默认比例（resetZoomForAgent），模型始终按未缩放的布局视口观察与操作。
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // 浏览器设置：UA 预设（含自定义与电脑版访问）与默认大小（文字缩放百分比），新标签创建时同步当前值。
            browserSettings.effectiveUserAgent(systemUserAgent, tab.desktopSite)
                .takeIf { it.isNotBlank() }
                ?.let { userAgentString = it }
            textZoom = browserSettings.defaultSize
        }
        // 电脑版访问的标签：UA Client Hints 元数据一并覆盖成桌面（手机版新 WebView 本身就是默认的 Android 手机元数据）。
        if (isDesktopUa(browserSettings.effectiveUserAgent(systemUserAgent, tab.desktopSite))) {
            applyUserAgentHints(this, desktop = true)
        }
        // 多 Frame 注入桥：文档开始时向每个子帧（包括跨域 iframe）注入应答脚本，并开放一条原生 ↔ 子帧的消息通道。
        // 必须在 loadUrl 之前注册；旧版 WebView 不支持时静默降级为仅主文档操作。
        if (frameBridgeSupported) {
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(this, FRAME_AGENT_JS, setOf("*"))
                WebViewCompat.addWebMessageListener(
                    this,
                    FRAME_BRIDGE_NAME,
                    setOf("*"),
                    WebViewCompat.WebMessageListener { view, message, sourceOrigin, isMainFrame, replyProxy ->
                        if (!isMainFrame && message.type == WebMessageCompat.TYPE_STRING) {
                            val data = message.data
                            if (!data.isNullOrBlank()) handleFrameMessage(view, data, sourceOrigin, replyProxy)
                        }
                    },
                )
                // 主文档路由钩子：SPA 的 pushState / replaceState / popstate 不会触发 onPageStarted，
                // 由它把新路由报给原生以递增页面代次（旧编号 / 旧 iframe 编号随之失效）。
                WebViewCompat.addDocumentStartJavaScript(this, MAIN_ROUTE_JS, setOf("*"))
                WebViewCompat.addWebMessageListener(
                    this,
                    FRAME_ROUTE_BRIDGE_NAME,
                    setOf("*"),
                    WebViewCompat.WebMessageListener { view, message, _, isMainFrame, _ ->
                        if (isMainFrame && message.type == WebMessageCompat.TYPE_STRING) {
                            val data = message.data
                            if (!data.isNullOrBlank()) handleRouteMessage(view, data)
                        }
                    },
                )
                // 桌面视口钩子：电脑版 UA 下把页面自带的手机视口声明（width=device-width）改写成桌面宽度，
                // 否则响应式网站按手机宽度的视口排版，切了 UA 看起来还是手机版。
                WebViewCompat.addDocumentStartJavaScript(this, DESKTOP_VIEWPORT_JS, setOf("*"))
            }
        }
        // 下载链接：WebView 默认丢弃 onDownloadStart（不保存文件也不提示），这里只记录下来，
        // 由 browser click 的结果明确告诉模型「触发了下载但内置浏览器不保存」并给出可行做法。
        setDownloadListener { url, _, contentDisposition, mimetype, contentLength ->
            if (!url.isNullOrBlank()) {
                tab.lastDownload = BrowserDownloadSignal(
                    url = url,
                    mimeType = mimetype.orEmpty(),
                    contentDisposition = contentDisposition.orEmpty(),
                    contentLength = contentLength,
                    at = SystemClock.uptimeMillis(),
                )
            }
        }
        // 网页里的滑动 / 双指缩放归 WebView 自己处理：手指按下（含第二根手指落下）即声明本次手势不交给外层拦截。
        // Compose 互操作层会在 Main pass 先把指针事件消费掉，外层的工作台翻页 / 会话抽屉手势
        // 因此不会响应网页内的左右滑动（否则在浏览器里滑动会唤出侧边栏）。
        setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE ->
                    v.parent?.requestDisallowInterceptTouchEvent(true)
            }
            false // 不消费事件本身，点击、滚动、长按选字、双指缩放仍由 WebView 照常处理
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                if (isStaleView(view)) return true
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase()
                // http/https/about/data 就在面板里打开。
                if (PagePolicy.isAllowedPageScheme(scheme)) return false
                // 智能体（AI 工具 / 外部 CDP）驱动期间：非页面白名单 scheme 一律拦下，不唤起外部 App，只记录被拦的 scheme。
                if (tab.bridge.agentDriving && !PagePolicy.allowAgentExternalScheme(scheme)) {
                    tab.bridge.blockedExternalScheme = uri.toString().take(200)
                    return true
                }
                // 用户手动点击：其余 scheme 交给系统，不在 WebView 里硬加载。
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (isStaleView(view)) return
                // 新的主文档开始加载：页面代次 +1，旧的观察编号、iframe 映射与旧子帧对等体立即失效。
                tab.bridge.bumpDocument()
                tab.framePeers.clear()
                tab.httpStatus = 0
                if (isRealUrl(url)) {
                    tab.startPage = false
                    tab.needsLoad = false
                    tab.url = url!!
                }
                tab.mainFrameLoading = true
                tab.loading = true
                tab.progress = 0
                emitCdp(tab, "Page.frameStartedLoading", buildJsonObject { put("frameId", frameIdOf(tab)) })
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (isStaleView(view)) return
                val real = isRealUrl(url)
                if (real) {
                    tab.startPage = false
                    tab.needsLoad = false
                    tab.url = url!!
                    recordHistory(tab, url)
                    val t = view?.title?.trim().orEmpty()
                    if (t.isNotEmpty() && t != "about:blank" && !t.startsWith("data:")) tab.title = t
                    emitCdp(
                        tab,
                        "Page.frameNavigated",
                        buildJsonObject {
                            put(
                                "frame",
                                buildJsonObject {
                                    put("id", frameIdOf(tab))
                                    put("loaderId", loaderIdOf(tab))
                                    put("url", tab.url.ifBlank { "about:blank" })
                                    put("mimeType", "text/html")
                                },
                            )
                        },
                    )
                    emitCdp(tab, "Page.loadEventFired", buildJsonObject { put("timestamp", System.currentTimeMillis() / 1000.0) })
                } else if (tab.startPage) {
                    // 起始页用 loadDataWithBaseURL 载入，不要沿用 WebView 为 about:blank 维护的导航能力。
                    tab.canGoBack = false
                    tab.canGoForward = false
                    tab.url = ""
                }
                tab.mainFrameLoading = false
                tab.loading = false
                tab.progress = if (tab.startPage) 0 else 100
                tab.waiter?.complete(true)
                tab.waiter = null
                persistState()
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                if (isStaleView(view)) return
                if (isRealUrl(url)) {
                    val prev = tab.url
                    tab.startPage = false
                    tab.needsLoad = false
                    tab.url = url!!
                    recordHistory(tab, url)
                    tab.canGoBack = tab.historyIndex > 0 || view?.canGoBack() == true
                    tab.canGoForward = tab.historyIndex < tab.history.size - 1 || view?.canGoForward() == true
                    // SPA 路由切换（history.pushState / replaceState / popstate）不会触发 onPageStarted：
                    // 这里补一次文档代次递增并清空旧子帧对等体，让之前的观察编号 / iframe 编号立即失效。
                    if (!isReload && !tab.loading && prev.isNotBlank() && routeKey(prev) != routeKey(url!!)) {
                        tab.bridge.bumpDocument()
                        tab.framePeers.clear()
                    }
                }
            }

            /** 主文档 HTTP 错误（404 / 500 等）：记下状态码，open/click 的结果里会提示模型不要继续猜地址。 */
            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                if (isStaleView(view)) return
                if (request?.isForMainFrame == true) {
                    tab.httpStatus = errorResponse?.statusCode ?: 0
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (isStaleView(view)) return
                if (request?.isForMainFrame == true) {
                    tab.loadError = error?.description?.toString() ?: "加载失败"
                    tab.mainFrameLoading = false
                    tab.loading = false
                    tab.waiter?.complete(false)
                    tab.waiter = null
                }
            }

            /**
             * 渲染进程崩溃 / 被系统回收：旧 WebView 已经不可用，返回 true 表示宿主自己处理。
             * 丢掉旧视图，若该标签停在真实页面就自动重建并重新载入，同时给界面与模型留一条重建提示。
             */
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                if (view != null && view !== tab.peekWebView()) return true
                tab.wedged = false
                tab.webViewRef = null
                tab.bridge.invalidate()
                tab.framePeers.clear()
                tab.waiter?.complete(false)
                tab.waiter = null
                tab.mainFrameLoading = false
                tab.loading = false
                tab.progress = 0
                tab.canGoBack = false
                tab.canGoForward = false
                runCatching { (view?.parent as? ViewGroup)?.removeView(view) }
                runCatching { view?.stopLoading() }
                runCatching { view?.loadUrl("about:blank") }
                runCatching { view?.destroy() }
                val hasPage = !tab.startPage && tab.url.isNotBlank()
                tab.needsLoad = hasPage
                val msg = "页面渲染进程崩溃，已自动重建${if (hasPage) "并重新载入" else ""}"
                tab.rebuildNotice = msg
                notice = msg
                if (hasPage) {
                    mainHandler.post {
                        if (tabs.contains(tab) && activeTabId == tab.id) {
                            runCatching { loadInTab(tab, tab.url) }
                        }
                    }
                }
                return true
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (isStaleView(view)) return
                tab.progress = newProgress.coerceIn(0, 100)
                // 只认主文档真正在加载时的进度：onPageFinished 之后迟到的进度回调不能把 loading 重新点亮。
                tab.loading = tab.mainFrameLoading && newProgress in 1..99
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (isStaleView(view)) return
                val t = title?.trim().orEmpty()
                // 起始页用 loadDataWithBaseURL 载入，WebView 会回传 "about:blank"，不能当成标签标题。
                if (t.isNotEmpty() && t != "about:blank" && !t.startsWith("data:")) {
                    tab.title = t
                    persistState()
                }
            }
        }
    }

    private fun isRealUrl(url: String?): Boolean = isRealBrowserUrl(url)

    override fun close() {
        persistState()
        tabs.forEach { tab -> runCatching { tab.releaseWebView() } }
        tabs.clear()
    }

    // ───────────── AI 驱动（BrowserDriver 实现） ─────────────

    /**
     * 智能体要打开 / 搜索页面时选用的标签：
     * - 默认复用当前标签（保持观察编号、登录态与历史连续）；
     * - newTab=true 时新开标签；dedicated=true（独立并发批：模型同一轮并发搜索多个关键词）时强制占一个独立新标签，
     *   让每次搜索各开各的标签、并行加载、结果互不覆盖；
     * - 当前还是空白起始页时，无论 newTab / dedicated 都直接接管它，不浪费一个空白标签。
     */
    private fun tabForAiNavigation(newTab: Boolean, dedicated: Boolean = false): BrowserTab {
        ensureStarted()
        val current = activeTab
        val blankStart = current != null && current.startPage && !current.needsLoad && current.url.isBlank()
        if (current != null && (blankStart || (!newTab && !dedicated))) {
            aiTabId = current.id
            return current
        }
        enforceTabLimit()
        val tab = BrowserTab(this, nextTabId++)
        tab.startPage = false
        tab.createdByAi = true
        tab.lastUsedAt = SystemClock.uptimeMillis()
        tabs.add(tab)
        activeTabId = tab.id
        aiTabId = tab.id
        return tab
    }

    /** 解析智能体要操作的标签：不传 tab 用当前标签；传了就切到该标签（界面跟随），被回收过的先等它重新载入；找不到返回 null。 */
    private suspend fun resolveAiTab(tabId: Long?): BrowserTab? {
        ensureStarted()
        if (tabId == null) return activeTab
        val tab = tabs.firstOrNull { it.id == tabId } ?: return null
        if (activeTabId != tab.id) {
            val reloaded = tab.needsLoad && tab.url.isNotBlank()
            activateTab(tab)
            if (reloaded) {
                awaitWaiter(tab, 15_000)
                delay(250)
            }
        }
        return tab
    }

    private fun missingTabMessage(tabId: Long): String =
        "找不到标签 #$tabId（可能已关闭）。可用 browser(action=\"tabs\") 查看打开的标签页，再用 tab=编号 指定目标。"

    /** 目标标签不可用时的提示：显式传了不存在的 tab 报「找不到标签」；没有可用标签页时沿用原有文案。 */
    private fun tabUnavailableMessage(tabId: Long?, fallback: String): String =
        if (tabId != null) missingTabMessage(tabId) else fallback

    override suspend fun search(query: String, newTab: Boolean, tabId: Long?, dedicatedTab: Boolean): String = withContext(Dispatchers.Main) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext "搜索词为空"
        // 选标签 + 启动加载都在 navMutex 内完成：并发搜索时后一条会看到前一条已经把（原）空白起始页切成加载中，于是各自新开标签。
        val tab = navMutex.withLock {
            val target = if (tabId != null) tabs.firstOrNull { it.id == tabId } else tabForAiNavigation(newTab, dedicatedTab)
            if (target != null) loadInTab(target, browserSettings.searchUrl(q))
            target
        }
        if (tab == null) return@withContext tabUnavailableMessage(tabId, "内置浏览器没有可用标签页")
        tab.bridge.queue.withLock {
            runAiTab(tab, "正在搜索「${q.take(30)}」") {
                val loaded = awaitWaiter(tab, 20_000)
                delay(500)
                aiLastAction = "搜索「${q.take(40)}」"
                val head = if (loaded) "搜索：$q" else "搜索：$q（页面加载超时，以下为当前已加载内容）"
                // 搜索结果页已经列出结果摘要，不再附带整页正文（搜索页正文基本是重复的结果与页脚，纯耗上下文）。
                readPageText(tab, head, omitBodyWhenResults = true)
            }
        }
    }

    override suspend fun open(target: String, newTab: Boolean, tabId: Long?, dedicatedTab: Boolean): String = withContext(Dispatchers.Main) {
        val raw = WebUrlNormalizer.normalize(target)
        if (raw.isEmpty()) return@withContext "网址为空"
        // PagePolicy：显式带非 http(s) 协议（javascript:/file:/intent:/content:/data: 等）的输入一律拒绝，不建标签、不交给系统。
        val rawScheme = PagePolicy.schemeOf(raw)
        if (rawScheme != null && rawScheme !in PagePolicy.AGENT_NAV_SCHEMES &&
            (rawScheme in PagePolicy.DENIED_SCHEMES || raw.substringAfter(':', "").startsWith("//"))
        ) {
            return@withContext "拒绝打开「${raw.take(80)}」：智能体只能打开 http/https 页面，已拒绝 $rawScheme: 链接"
        }
        val url = normalizeInput(raw)
        val verdict = PagePolicy.checkAgentNavigate(url)
        if (!verdict.allowed) return@withContext "拒绝打开「${raw.take(80)}」：${verdict.reason}"
        val tab = navMutex.withLock {
            val target = if (tabId != null) tabs.firstOrNull { it.id == tabId } else tabForAiNavigation(newTab, dedicatedTab)
            if (target != null) loadInTab(target, url)
            target
        }
        if (tab == null) return@withContext tabUnavailableMessage(tabId, "内置浏览器没有可用标签页")
        tab.bridge.queue.withLock {
            runAiTab(tab, "正在打开「${raw.take(30)}」") {
                val loaded = awaitWaiter(tab, 20_000)
                awaitFramesReady(tab, 1_500)
                delay(400)
                aiLastAction = "打开 ${raw.take(60)}"
                val head = if (loaded) "打开：$raw" else "打开：$raw（页面加载超时，以下为当前已加载内容）"
                readPageWithIssue(tab, head)
            }
        }
    }

    override suspend fun read(tabId: Long?): String = withActivePage("正在读取页面", tabId) { tab ->
        readPageText(tab, "当前页面")
    }

    /** 列出当前打开的标签页：编号、标题、网址与状态；后续动作可传 tab=<编号> 指定目标（不传则作用于当前标签）。 */
    override suspend fun tabs(): String = withContext(Dispatchers.Main) {
        ensureStarted()
        if (tabs.isEmpty()) return@withContext "没有可用标签页"
        val active = activeTab
        buildString {
            append("标签页（共 ").append(tabs.size).append(" 个")
            if (active != null) append("，当前 #").append(active.id)
            append("）：\n")
            for (t in tabs) {
                append("- #").append(t.id)
                if (t.id == active?.id) append("（当前）")
                if (t.id in aiTabStatus) append("（智能体正在操作）")
                append(' ').append(t.tabTitle.take(60))
                if (!t.startPage && t.url.isNotBlank()) append(" — ").append(t.url.take(160))
                append('\n')
            }
            append("其它动作可加 tab=<编号> 指定标签；不传 tab 时作用于当前标签。")
        }.trimEnd()
    }

    override suspend fun click(target: String, index: Int?, selector: String?, tabId: Long?): String = withContext(Dispatchers.Main) {
        val t = target.trim()
        val sel = selector?.trim()?.takeIf { it.isNotEmpty() }
        if (t.isEmpty() && index == null && sel == null) return@withContext "点击目标为空"
        val status = when {
            sel != null -> "正在点击元素「${sel.take(24)}」"
            index != null -> "正在点击元素 #$index"
            else -> "正在点击「${t.take(24)}」"
        }
        ensureStarted()
        val tab = resolveAiTab(tabId) ?: return@withContext tabUnavailableMessage(tabId, "内置浏览器没有可用标签页")
        tab.bridge.queue.withLock {
            runAiTab(tab, status) {
                prepareTab(tab)
                // 观察引用校验（快照引用语义）：编号必须属于当前文档最近一次观察，导航 / 重载后旧编号一律拒绝。
                if (index != null && sel == null) {
                    val check = tab.bridge.observations.checkRef(tab.id, tab.bridge.generation, index, tab.url)
                    if (check.status != RefStatus.VALID) return@runAiTab check.message
                    // browser(action=\"snapshot\") 标注的 iframe 子帧元素编号：直接路由到对应子帧点击。
                    val mapped = tab.bridge.frameTargets[index]
                    if (mapped != null) {
                        return@runAiTab clickFrameByIndex(tab, mapped, index) + blockedSchemeNote(tab)
                    }
                }
                val beforeRoute = routeKey(tab.url)
                tab.lastDownload = null
                val waiter = armWaiter(tab)
                val obj = evaluateJson(tab, buildClickScript(t, index, sel))
                if (obj != null && obj.optBoolean("ok", false)) {
                    val label = obj.optString("label").take(60).ifBlank { sel ?: "#$index" }
                    aiLastAction = "点击「${label.take(40)}」"
                    val navigated = awaitPossibleNavigation(tab, waiter)
                    // SPA 路由切换（pushState）不会触发整页加载，awaitPossibleNavigation 会判为「未跳转」；
                    // 这里再看一眼地址是否已变，变了就按跳转处理并读新页面内容。
                    val routeChanged = routeKey(tab.url) != beforeRoute
                    val download = tab.lastDownload
                    if (download != null) {
                        aiLastAction = "点击「${label.take(40)}」→ 下载链接"
                        "已点击「$label」：触发了文件下载链接，但内置浏览器不会保存下载的文件。\n" +
                            formatDownloadNote(download) + blockedSchemeNote(tab)
                    } else if (navigated || routeChanged) {
                        delay(350)
                        readPageWithIssue(tab, "已点击「$label」并跳转") + blockedSchemeNote(tab)
                    } else {
                        delay(250)
                        // 不再把整页正文重发一遍（搜索结果页 / 长页一次就能吃掉几千字上下文）：
                        // 只告诉模型没跳转，需要看页面变化时自己调 read / snapshot。
                        "已点击「$label」，页面未发生跳转（页面内容可能已被脚本更新，需要时用 browser(action=\"read\") 或 " +
                            "browser(action=\"snapshot\") 查看；不要重复点击同一元素）。" + blockedSchemeNote(tab)
                    }
                } else {
                    if (tab.waiter === waiter) tab.waiter = null
                    // 主文档没有：跨域 iframe 内的元素主文档选择器看不到，继续在子帧里查找并点击。
                    if (tab.framePeers.isEmpty()) awaitFramesReady(tab, 700)
                    val frameHit = clickInSubFrames(tab, t, sel, index)
                    if (frameHit != null) {
                        frameHit + blockedSchemeNote(tab)
                    } else {
                        val reason = obj?.optString("reason").orEmpty()
                        when {
                            reason == "selector" -> "未找到匹配 CSS 选择器「$sel」的元素（主文档和 iframe 内都没有）。可先用 browser(action=\"snapshot\") 查看页面结构。"
                            reason == "index" -> "未找到编号为 #$index 的元素（页面可能已变化）。请重新调用 browser(action=\"snapshot\") 获取最新编号。"
                            reason == "text" -> {
                                // 兜底：页面上确实有这段文字、只是不是标准可点击元素时，给出它的小元素坐标，让模型直接 tap。
                                val hints = obj?.optJSONArray("hints")
                                val hintText = StringBuilder()
                                if (hints != null) {
                                    for (hi in 0 until hints.length()) {
                                        val hobj = hints.optJSONObject(hi) ?: continue
                                        hintText.append("\n- <").append(hobj.optString("tag")).append(">「")
                                            .append(hobj.optString("label").take(30)).append("」→ 可试 browser(action=\"tap\", x=")
                                            .append(hobj.optDouble("nx", 0.5)).append(", y=").append(hobj.optDouble("ny", 0.5)).append(")")
                                    }
                                }
                                val base = "未找到文字包含「$t」的可点击链接或按钮（主文档和 iframe 内都没有）。"
                                val tips = if (hintText.isNotEmpty()) {
                                    "\n页面上有可见元素包含该文字（坐标为视口比例，按当前视口计算）：$hintText"
                                } else {
                                    "\n可先用 browser(action=\"snapshot\") 查看页面上的可交互元素，再用文字、index 或 selector 点击；" +
                                        "如果目标在无法读取的跨域组件里，可用 browser(action=\"screenshot\") 定位后调用 browser(action=\"tap\", x, y)。"
                                }
                                base + tips
                            }
                            else -> "点击失败：页面尚未就绪或元素不可点击。"
                        }
                    }
                }
            }
        }
    }

    override suspend fun screenshot(tabId: Long?): BrowserScreenshot = withActivePageShot("正在截图当前页面", tabId) shot@{ tab ->
        delay(140)
        val info = evaluateJson(tab, PAGE_INFO_SCRIPT)
        recordObservedViewport(tab, info)
        val sb = StringBuilder()
        sb.append("截图：内置浏览器当前视口（标签 #").append(tab.id).append("）\n")
        if (info != null) {
            sb.append("页面：").append(info.optString("title").ifBlank { "（无标题）" }).append('\n')
            val url = info.optString("url")
            if (url.isNotBlank() && url != "about:blank") sb.append("网址：").append(url).append('\n')
            sb.append("滚动位置：y=").append(info.optInt("sy"))
                .append(" / 页面总高 ").append(info.optInt("ph"))
                .append("，视口 ").append(info.optInt("vw")).append('x').append(info.optInt("vh")).append('\n')
        }
        val err = tab.loadError
        if (!err.isNullOrBlank()) sb.append("加载错误：").append(err).append('\n')
        val bitmap = captureViewportBitmap(tab)
        if (bitmap == null) {
            return@shot BrowserScreenshot(sb.toString().trimEnd() + "\n（截图失败：页面尚未就绪或没有可截图的画面，可改用 browser(action=\"read\") / browser(action=\"snapshot\")）")
        }
        val w = bitmap.width
        val h = bitmap.height
        val bytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, SHOT_JPEG_QUALITY, out)
            out.toByteArray()
        }
        bitmap.recycle()
        aiLastAction = "截图当前页面"
        val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        sb.append("截图尺寸：${w}x${h}（约 ${bytes.size / 1024}KB）")
        BrowserScreenshot(text = sb.toString().trimEnd(), imageBase64 = base64, mimeType = "image/jpeg")
    }

    override suspend fun snapshot(delta: Boolean, tabId: Long?): String = withContext(Dispatchers.Main) {
        ensureStarted()
        val tab = resolveAiTab(tabId) ?: return@withContext tabUnavailableMessage(tabId, "页面结构读取失败（没有可用标签页）。")
        tab.bridge.queue.withLock {
            runAiTab(tab, "正在读取页面结构") {
                prepareTab(tab)
                awaitFramesReady(tab, 900)
                val obj = evaluateJson(tab, SNAPSHOT_SCRIPT)
                    ?: return@runAiTab "页面结构读取失败（页面尚未就绪或没有可读取的内容）。"
                recordObservedViewport(tab, obj)
                val observed = ArrayList<ObservedElement>()
                val lineByRef = LinkedHashMap<Int, String>()
                val mainRefs = ArrayList<Int>()
                fun fmt(ref: Int, tagLabel: String, label: String, hint: String): String = buildString {
                    append('[').append(ref).append("] ").append(tagLabel)
                    if (label.isNotBlank()) append(" \"").append(label).append('"')
                    if (hint.isNotBlank()) append(" (").append(hint.take(120)).append(')')
                }
                val elements = obj.optJSONArray("elements")
                var nextIndex = 0
                if (elements != null) {
                    for (i in 0 until elements.length()) {
                        val e = elements.optJSONObject(i) ?: continue
                        val idx = e.optInt("i")
                        if (idx >= nextIndex) nextIndex = idx + 1
                        val tag = e.optString("tag")
                        val label = e.optString("label").take(80)
                        val hint = e.optString("hint")
                        observed.add(ObservedElement(idx, "$tag|$label|${hint.take(120)}"))
                        mainRefs.add(idx)
                        lineByRef[idx] = fmt(idx, tag, label, hint)
                    }
                }
                // 子帧（iframe，含跨域）内容：编号在旧观察基础上尽量复用（同 fid + 局部编号 → 同全局编号）。
                val prevTargets = tab.bridge.frameTargets
                val newTargets = HashMap<Int, FrameTargetRef>()
                val frameSections = ArrayList<Pair<String, List<Int>>>()
                if (frameBridgeSupported && tab.framePeers.isNotEmpty()) {
                    val prevMax = prevTargets.keys.maxOrNull() ?: -1
                    var nextFrameIndex = maxOf(nextIndex, prevMax + 1)
                    val results = broadcastFrames(tab, JSONObject().put("cmd", "snapshot"), 450)
                    for ((peer, res) in results) {
                        val els = res.optJSONArray("elements") ?: continue
                        if (els.length() == 0) continue
                        val refs = ArrayList<Int>()
                        for (k in 0 until els.length()) {
                            val e = els.optJSONObject(k) ?: continue
                            val local = e.optInt("i")
                            val key = FrameTargetRef(peer.fid, local)
                            val reused = prevTargets.entries.firstOrNull { it.value == key }?.key
                            val g = reused ?: nextFrameIndex++
                            newTargets[g] = key
                            val tag = e.optString("tag")
                            val label = e.optString("label").take(80)
                            val hint = e.optString("hint").take(120)
                            observed.add(ObservedElement(g, "iframe·$tag|$label|$hint"))
                            lineByRef[g] = fmt(g, "iframe·$tag", label, hint)
                            refs.add(g)
                        }
                        frameSections.add(frameDisplayName(peer) to refs)
                    }
                }
                val diff: ObservationDelta = tab.bridge.observations.record(
                    pageId = tab.id,
                    generation = tab.bridge.generation,
                    url = tab.url.ifBlank { obj.optString("url") },
                    title = obj.optString("title").ifBlank { tab.title },
                    elements = observed,
                    forceFull = !delta,
                )
                tab.bridge.frameTargets = newTargets
                val obs = diff.observation
                val sb = StringBuilder()
                sb.append("页面结构（观察 #").append(obs.id).append(" · 页面代次 ").append(obs.generation)
                if (delta && diff.isDelta) sb.append(" · 增量，较上次观察") else if (delta) sb.append(" · 无可用上次观察，返回全量")
                sb.append(" · 标签 #").append(tab.id).append("）\n")
                sb.append("页面：").append(obj.optString("title").ifBlank { "（无标题）" }).append('\n')
                val url = obj.optString("url")
                if (url.isNotBlank() && url != "about:blank") sb.append("网址：").append(url).append('\n')
                sb.append("滚动位置：y=").append(obj.optInt("sy"))
                    .append(" / 页面总高 ").append(obj.optInt("ph"))
                    .append("，视口 ").append(obj.optInt("vw")).append('x').append(obj.optInt("vh")).append('\n')
                if (obj.optInt("vw") in 1..339 || obj.optInt("vh") in 1..419) {
                    sb.append("⚠ 视口偏小（").append(obj.optInt("vw")).append('x').append(obj.optInt("vh"))
                        .append("），页面可能按窄屏折叠菜单；以下坐标与元素都基于该视口。\n")
                }
                if (delta && diff.isDelta) {
                    if (diff.added.isEmpty() && diff.changed.isEmpty() && diff.removed.isEmpty()) {
                        sb.append("较上次观察无变化，元素编号保持不变。\n")
                    } else {
                        if (diff.added.isNotEmpty()) {
                            sb.append("新增元素：\n")
                            diff.added.sorted().forEach { ref -> lineByRef[ref]?.let { sb.append(it).append('\n') } }
                        }
                        if (diff.changed.isNotEmpty()) {
                            sb.append("变化元素：\n")
                            diff.changed.sorted().forEach { ref -> lineByRef[ref]?.let { sb.append(it).append('\n') } }
                        }
                        if (diff.removed.isNotEmpty()) {
                            sb.append("消失的元素：").append(diff.removed.sorted().joinToString(" ") { "#$it" }).append('\n')
                        }
                        sb.append("未列出的编号保持不变；所有编号仅在当前文档（代次 ${obs.generation}）内有效。\n")
                    }
                } else {
                    if (mainRefs.isEmpty() && frameSections.isEmpty()) {
                        sb.append("可交互元素：未找到可见的链接 / 按钮 / 输入框。\n")
                    } else {
                        if (mainRefs.isNotEmpty()) {
                            sb.append("可交互元素（用 browser(action=\"click\") 的 index 点击对应编号）：\n")
                            mainRefs.forEach { ref -> lineByRef[ref]?.let { sb.append(it).append('\n') } }
                            val trunc = obj.optInt("truncated", 0)
                            if (trunc > 0) {
                                sb.append("（可交互元素较多，仅列出前 ").append(mainRefs.size).append(" 个，另有 ").append(trunc)
                                    .append(" 个未列出；可滚动页面后重新 snapshot）\n")
                            }
                        }
                        for ((name, refs) in frameSections) {
                            sb.append("iframe 内可交互元素（").append(name).append("；用 browser(action=\"click\") / browser(action=\"type\") 的 index 操作）：\n")
                            refs.forEach { ref -> lineByRef[ref]?.let { sb.append(it).append('\n') } }
                        }
                        sb.append("提示：同一文档内编号保持稳定（新元素往后编号）；导航、重载或标签重建后旧编号失效，需重新 browser(action=\"snapshot\")。\n")
                    }
                    // 内嵌框架一览：跨域 iframe 的位置与中心坐标（可直接 browser(action="tap")）。
                    val iframes = obj.optJSONArray("iframes")
                    if (iframes != null && iframes.length() > 0) {
                        sb.append("内嵌框架（iframe）：\n")
                        for (i in 0 until iframes.length()) {
                            val f = iframes.optJSONObject(i) ?: continue
                            val title = f.optString("title")
                            val src = f.optString("src")
                            val same = f.optBoolean("same", false)
                            sb.append("- iframe#").append(i).append(' ')
                            if (title.isNotBlank()) sb.append("「").append(title.take(40)).append("」 ")
                            sb.append(f.optInt("w")).append('x').append(f.optInt("h"))
                                .append(" @(").append(f.optInt("x")).append(',').append(f.optInt("y")).append(")")
                                .append(" 中心坐标(").append("%.3f".format(f.optDouble("cx", 0.0)))
                                .append(", ").append("%.3f".format(f.optDouble("cy", 0.0))).append(')')
                                .append(if (same) " · 同源" else " · 跨域")
                            if (src.isNotBlank()) sb.append(" · ").append(src)
                            sb.append('\n')
                        }
                        sb.append("提示：跨域 iframe 内的输入框和按钮可用 snapshot 给出的 index（或 browser(action=\"type\") 的 into 关键词）直接操作；若仍有元素未列出，可用 browser(action=\"screenshot\") 查看画面后用 browser(action=\"tap\", x, y) 按其视口坐标点击。\n")
                    }
                    val headings = obj.optJSONArray("headings")
                    if (headings != null && headings.length() > 0) {
                        sb.append("标题大纲：\n")
                        for (i in 0 until headings.length()) {
                            val textLine = headings.optString(i)
                            if (textLine.isNotBlank()) sb.append("- ").append(textLine.take(100)).append('\n')
                        }
                    }
                }
                aiLastAction = "读取页面结构"
                sb.toString().trimEnd()
            }
        }
    }

    override suspend fun type(text: String, into: String?, submit: Boolean, index: Int?, tabId: Long?): String {
        if (text.isEmpty()) return "输入文本为空"
        return withActivePage("正在输入「${text.take(24)}」", tabId) { tab ->
            // browser(action=\"snapshot\") 标注的 iframe 子帧元素编号：直接路由到对应子帧输入。
            if (index != null) {
                val check = tab.bridge.observations.checkRef(tab.id, tab.bridge.generation, index, tab.url)
                if (check.status != RefStatus.VALID) return@withActivePage check.message
                val mapped = tab.bridge.frameTargets[index]
                if (mapped != null) {
                    return@withActivePage typeFrameByIndex(tab, mapped, index, text, submit)
                }
            }
            val waiter = if (submit) armWaiter(tab) else null
            val obj = evaluateJson(tab, buildTypeScript(text, into, submit, index))
            if (obj != null && obj.optBoolean("ok", false)) {
                val label = obj.optString("label")
                aiLastAction = "输入「${text.take(30)}」"
                if (submit && waiter != null) {
                    val navigated = awaitPossibleNavigation(tab, waiter)
                    if (navigated) {
                        delay(350)
                        return@withActivePage readPageText(tab, "已输入「${text.take(40)}」并提交") + blockedSchemeNote(tab)
                    }
                }
                return@withActivePage "已向输入框「${label.ifBlank { "默认" }}」输入文本${if (submit) "并尝试提交" else ""}。"
            }
            if (waiter != null && tab.waiter === waiter) tab.waiter = null
            // 主文档没有可输入的输入框：跨域 iframe 内的输入框主文档脚本看不到，继续向子帧广播输入命令。
            // 指定了编号时不能乱输到别的框里：只接受主文档或该编号所属子帧的命中。
            if (index == null) {
                if (tab.framePeers.isEmpty()) awaitFramesReady(tab, 1_000)
                val frameHit = typeInSubFrames(tab, text, into, submit)
                if (frameHit != null) return@withActivePage frameHit
            }
            when (obj?.optString("reason")) {
                "index" -> "未找到编号为 #$index 的可输入输入框（页面可能已变化）。请重新调用 browser(action=\"snapshot\") 获取最新编号。"
                else -> "页面上没有找到可输入的输入框（主文档和 iframe 内都没有）。若它是自定义输入区 / 编辑器，先 browser(action=\"click\") 点一下再 type；否则用 browser(action=\"snapshot\") 查看页面结构，或把卡住的位置告诉用户。"
            }
        }
    }

    override suspend fun scroll(direction: String, tabId: Long?): String = withActivePage("正在滚动页面", tabId) { tab ->
        val dir = direction.trim().lowercase()
        val delta = when (dir) {
            "up" -> "-Math.round(window.innerHeight * 0.8)"
            else -> "Math.round(window.innerHeight * 0.8)"
        }
        val action = when (dir) {
            "top" -> "window.scrollTo(0, 0);"
            "bottom" -> "window.scrollTo(0, document.documentElement.scrollHeight);"
            else -> "window.scrollBy(0, $delta);"
        }
        val obj = evaluateJson(
            tab,
            "(function(){ $action return JSON.stringify({ y: Math.round(window.scrollY), h: document.documentElement.scrollHeight, vh: window.innerHeight }); })()",
        )
        if (obj == null) return@withActivePage "无法滚动页面（页面尚未就绪）。"
        val y = obj.optInt("y")
        val h = obj.optInt("h")
        val vh = obj.optInt("vh")
        aiLastAction = "滚动页面 · ${dir}"
        val atBottom = y + vh >= h - 4
        "已滚动到 y=$y（页面总高 $h，视口 $vh${if (atBottom) "，已到底部" else ""}）。"
    }

    override suspend fun back(tabId: Long?): String = withActivePage("正在后退", tabId) { tab ->
        val canWebViewBack = !tab.wedged && !tab.needsLoad && tab.peekWebView()?.canGoBack() == true
        if (canWebViewBack) {
            val waiter = armWaiter(tab)
            tab.webView.goBack()
            val navigated = awaitPossibleNavigation(tab, waiter)
            if (navigated) delay(300)
        } else {
            // 含 WebView 被回收 / 应用重启后的恢复：用持久化的自维护历史后退。
            val prev = tab.history.getOrNull(tab.historyIndex - 1) ?: return@withActivePage "已经是第一个页面，无法后退。"
            loadInTab(tab, prev)
            awaitWaiter(tab, 15_000)
            delay(300)
        }
        aiLastAction = "后退"
        readPageWithIssue(tab, "已后退")
    }

    // ───────────── 模拟触摸手势：滑动 / 拖拽 / 长按 ─────────────

    private suspend fun dispatchTouch(view: android.webkit.WebView, action: Int, x: Float, y: Float, downTime: Long) {
        val now = SystemClock.uptimeMillis()
        val ev = MotionEvent.obtain(downTime, now, action, x, y, 0)
        runCatching { view.dispatchTouchEvent(ev) }
        ev.recycle()
    }

    /** 沿坐标路径模拟一次真实触摸：按下 → 多帧移动 → 抬起。 */
    private suspend fun simulateGesture(view: android.webkit.WebView, x0: Float, y0: Float, x1: Float, y1: Float, durationMs: Int, holdBeforeUpMs: Long = 0) {
        val downTime = SystemClock.uptimeMillis()
        dispatchTouch(view, MotionEvent.ACTION_DOWN, x0, y0, downTime)
        val steps = (durationMs / 16).coerceIn(4, 90)
        for (i in 1..steps) {
            delay((durationMs / steps).coerceAtLeast(8).toLong())
            val t = i.toFloat() / steps
            val x = x0 + (x1 - x0) * t
            val y = y0 + (y1 - y0) * t
            dispatchTouch(view, MotionEvent.ACTION_MOVE, x, y, downTime)
        }
        if (holdBeforeUpMs > 0) delay(holdBeforeUpMs)
        delay(16)
        dispatchTouch(view, MotionEvent.ACTION_UP, x1, y1, downTime)
    }

    override suspend fun swipe(direction: String, distance: Float?, durationMs: Int?, tabId: Long?): String = withActivePage("正在滑动页面", tabId) { tab ->
        val view = tab.peekWebView() ?: tab.webView
        val w = view.width.takeIf { it > 0 } ?: return@withActivePage "页面尚未就绪，无法滑动。"
        val h = view.height.takeIf { it > 0 } ?: return@withActivePage "页面尚未就绪，无法滑动。"
        val dir = direction.trim().lowercase()
        if (dir !in setOf("up", "down", "left", "right")) return@withActivePage "direction 只能是 up / down / left / right"
        val frac = (distance ?: 0.55f).coerceIn(0.1f, 0.95f)
        val cx = w / 2f
        val cy = h / 2f
        // 手指方向：up 表示手指向上滑（页面往下滚）。
        val (x1, y1) = when (dir) {
            "up" -> cx to cy - h * frac / 2f
            "down" -> cx to cy + h * frac / 2f
            "left" -> cx - w * frac / 2f to cy
            else -> cx + w * frac / 2f to cy
        }
        val (x0, y0) = when (dir) {
            "up" -> cx to cy + h * frac / 2f
            "down" -> cx to cy - h * frac / 2f
            "left" -> cx + w * frac / 2f to cy
            else -> cx - w * frac / 2f to cy
        }
        simulateGesture(view, x0, y0, x1, y1, (durationMs ?: 320).coerceIn(80, 2000))
        delay(220)
        val info = evaluateJson(tab, PAGE_INFO_SCRIPT)
        aiLastAction = "滑动页面 · $dir"
        if (info == null) "已滑动页面（$dir），页面位置读取失败。"
        else "已滑动页面（手指向 $dir），当前 y=${info.optInt("sy")} / 页面总高 ${info.optInt("ph")}，视口 ${info.optInt("vw")}x${info.optInt("vh")}。"
    }

    override suspend fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Int?, tabId: Long?): String = withActivePage("正在拖拽", tabId) { tab ->
        val view = tab.peekWebView() ?: tab.webView
        val w = view.width.takeIf { it > 0 } ?: return@withActivePage "页面尚未就绪，无法拖拽。"
        val h = view.height.takeIf { it > 0 } ?: return@withActivePage "页面尚未就绪，无法拖拽。"
        staleViewportMessage(tab, view)?.let { return@withActivePage it }
        val x0 = fromX.coerceIn(0f, 1f) * w
        val y0 = fromY.coerceIn(0f, 1f) * h
        val x1 = toX.coerceIn(0f, 1f) * w
        val y1 = toY.coerceIn(0f, 1f) * h
        simulateGesture(view, x0, y0, x1, y1, (durationMs ?: 600).coerceIn(120, 3000))
        delay(180)
        aiLastAction = "拖拽 (${"%.2f".format(fromX)},${"%.2f".format(fromY)}) → (${"%.2f".format(toX)},${"%.2f".format(toY)})"
        "已从 (${"%.2f".format(fromX)}, ${"%.2f".format(fromY)}) 拖拽到 (${"%.2f".format(toX)}, ${"%.2f".format(toY)})（坐标为视口比例）。"
    }

    override suspend fun longPress(target: String?, index: Int?, selector: String?, x: Float?, y: Float?, tabId: Long?): String = withActivePage("正在长按", tabId) { tab ->
        val view = tab.peekWebView() ?: tab.webView
        val w = view.width.takeIf { it > 0 } ?: return@withActivePage "页面尚未就绪，无法长按。"
        val h = view.height.takeIf { it > 0 } ?: return@withActivePage "页面尚未就绪，无法长按。"
        var px: Float
        var py: Float
        var label = ""
        val sel = selector?.trim()?.takeIf { it.isNotEmpty() }
        val txt = target?.trim().orEmpty()
        if (sel != null || index != null || txt.isNotEmpty()) {
            if (index != null && sel == null) {
                val check = tab.bridge.observations.checkRef(tab.id, tab.bridge.generation, index, tab.url)
                if (check.status != RefStatus.VALID) return@withActivePage check.message
            }
            val obj = evaluateJson(tab, buildLocateCenterScript(txt, index, sel))
            if (obj == null || !obj.optBoolean("ok", false)) {
                return@withActivePage "未找到要长按的元素${if (sel != null) "「$sel」" else if (index != null) " #$index" else "「$txt」"}。"
            }
            label = obj.optString("label").take(50)
            val rx = obj.optDouble("nx", 0.5).toFloat().coerceIn(0.02f, 0.98f)
            val ry = obj.optDouble("ny", 0.5).toFloat().coerceIn(0.02f, 0.98f)
            px = rx * w
            py = ry * h
        } else {
            staleViewportMessage(tab, view)?.let { return@withActivePage it }
            px = (x ?: 0.5f).coerceIn(0f, 1f) * w
            py = (y ?: 0.5f).coerceIn(0f, 1f) * h
        }
        val downTime = SystemClock.uptimeMillis()
        dispatchTouch(view, MotionEvent.ACTION_DOWN, px, py, downTime)
        delay(850)
        dispatchTouch(view, MotionEvent.ACTION_UP, px, py, downTime)
        delay(220)
        aiLastAction = "长按${if (label.isNotBlank()) "「${label.take(24)}」" else "页面 (${"%.2f".format(px / w)}, ${"%.2f".format(py / h)})"}"
        "已长按${if (label.isNotBlank()) "「$label」" else "视口坐标 (${"%.2f".format(px / w)}, ${"%.2f".format(py / h)})"}。"
    }

    override suspend fun tap(x: Float, y: Float, tabId: Long?): String = withActivePage("正在点击坐标 (${"%.2f".format(x)}, ${"%.2f".format(y)})", tabId) { tab ->
        val view = tab.peekWebView() ?: tab.webView
        val w = view.width.takeIf { it > 0 } ?: return@withActivePage "页面尚未就绪，无法点击。"
        val h = view.height.takeIf { it > 0 } ?: return@withActivePage "页面尚未就绪，无法点击。"
        staleViewportMessage(tab, view)?.let { return@withActivePage it }
        val px = x.coerceIn(0f, 1f) * w
        val py = y.coerceIn(0f, 1f) * h
        val downTime = SystemClock.uptimeMillis()
        dispatchTouch(view, MotionEvent.ACTION_DOWN, px, py, downTime)
        delay(70)
        dispatchTouch(view, MotionEvent.ACTION_UP, px, py, downTime)
        delay(320)
        aiLastAction = "点击坐标 (${"%.2f".format(x)}, ${"%.2f".format(y)})"
        val info = evaluateJson(tab, PAGE_INFO_SCRIPT)
        val base = if (info == null) "已点击视口坐标 (${"%.2f".format(x)}, ${"%.2f".format(y)})。"
        else "已点击视口坐标 (${"%.2f".format(x)}, ${"%.2f".format(y)})（页面位置 y=${info.optInt("sy")} / 总高 ${info.optInt("ph")}）。"
        base + blockedSchemeNote(tab)
    }

    // ───────────── 外部 CDP 桥（page-scoped，参照常见 CDP bridge 设计） ─────────────

    private fun emitCdp(tab: BrowserTab, method: String, params: JsonObject) {
        CdpEventReporter.sink?.invoke(conversationKey, tab.id, method, params)
    }

    private fun frameIdOf(tab: BrowserTab): String = "vapor-frame-${tab.id}"

    private fun loaderIdOf(tab: BrowserTab): String = "vapor-loader-${tab.id}-${tab.bridge.generation}"

    private var cdpTouchDownTime = 0L
    private var cdpTouchActive = false

    /**
     * 把一条页面级 CDP 方法分发到指定标签的 WebView 上（[BrowserCdpHost] 把它包成外部 WebSocket 协议）。
     * 命令走该标签自己的 [PageBridge.queue]，与 AI 工具在同一页上排队、不同页互不阻塞。
     */
    internal suspend fun cdpDispatch(tab: BrowserTab, method: String, params: JsonObject): JsonObject = withContext(Dispatchers.Main) {
        tab.bridge.queue.withLock {
            driveTab(tab, "外部 CDP · $method") {
                prepareTab(tab)
                when (method) {
                    "Page.enable", "Page.disable", "Runtime.enable", "Runtime.disable",
                    "Network.enable", "Network.disable", "Log.enable", "Log.disable",
                    "DOM.enable", "CSS.enable", "Page.setLifecycleEventsEnabled",
                    "Emulation.setFocusEmulationEnabled", "Emulation.setDeviceMetricsOverride",
                    -> buildJsonObject {}
                    "Page.navigate" -> {
                        val url = params["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (url.isEmpty()) throw CdpException(-32602, "Page.navigate: url is required")
                        val verdict = PagePolicy.checkAgentNavigate(url)
                        if (!verdict.allowed) throw CdpException(-32000, verdict.reason)
                        loadInTab(tab, url)
                        buildJsonObject {
                            put("frameId", frameIdOf(tab))
                            put("loaderId", loaderIdOf(tab))
                        }
                    }
                    "Page.reload" -> {
                        val u = tab.url.trim()
                        if (u.isNotEmpty() && !tab.startPage) loadInTab(tab, u) else runCatching { tab.peekWebView()?.reload() }
                        buildJsonObject {}
                    }
                    "Page.getNavigationHistory" -> {
                        val entries = tab.history.mapIndexed { i, u ->
                            buildJsonObject {
                                put("id", i)
                                put("url", u)
                                put("title", if (i == tab.historyIndex) tab.title else "")
                                put("transitionType", "typed")
                            }
                        }
                        buildJsonObject {
                            put("currentIndex", tab.historyIndex.coerceAtLeast(0))
                            put("entries", JsonArray(entries))
                        }
                    }
                    "Page.getFrameTree" -> buildJsonObject {
                        put(
                            "frameTree",
                            buildJsonObject {
                                put(
                                    "frame",
                                    buildJsonObject {
                                        put("id", frameIdOf(tab))
                                        put("loaderId", loaderIdOf(tab))
                                        put("url", tab.url.ifBlank { "about:blank" })
                                        put("domainAndRegistry", "")
                                        put("mimeType", "text/html")
                                        put("securityOrigin", "")
                                        put("secureContext", tab.url.startsWith("https:", ignoreCase = true))
                                    },
                                )
                            },
                        )
                    }
                    "Page.getLayoutMetrics" -> {
                        val info = evaluateJson(tab, PAGE_INFO_SCRIPT)
                        val view = tab.peekWebView()
                        val vw = info?.optInt("vw", 0)?.takeIf { it > 0 } ?: view?.width ?: 0
                        val vh = info?.optInt("vh", 0)?.takeIf { it > 0 } ?: view?.height ?: 0
                        val pw = info?.optInt("pw", vw) ?: vw
                        val ph = info?.optInt("ph", vh) ?: vh
                        buildJsonObject {
                            put(
                                "cssLayoutViewport",
                                buildJsonObject {
                                    put("pageX", 0)
                                    put("pageY", info?.optInt("sy", 0) ?: 0)
                                    put("clientWidth", vw)
                                    put("clientHeight", vh)
                                },
                            )
                            put(
                                "cssVisualViewport",
                                buildJsonObject {
                                    put("pageX", 0)
                                    put("pageY", 0)
                                    put("clientWidth", vw)
                                    put("clientHeight", vh)
                                    put("scale", 1)
                                },
                            )
                            put(
                                "cssContentSize",
                                buildJsonObject {
                                    put("width", pw)
                                    put("height", ph)
                                },
                            )
                        }
                    }
                    "Page.captureScreenshot" -> {
                        delay(80)
                        val bitmap = captureViewportBitmap(tab) ?: throw CdpException(-32000, "Page.captureScreenshot: page not ready")
                        val format = params["format"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: "jpeg"
                        val quality = params["quality"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 100) ?: SHOT_JPEG_QUALITY
                        val bytes = ByteArrayOutputStream().use { out ->
                            if (format == "png") bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                            else bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                            out.toByteArray()
                        }
                        bitmap.recycle()
                        buildJsonObject { put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)) }
                    }
                    "Page.bringToFront" -> {
                        activateTab(tab)
                        buildJsonObject {}
                    }
                    "Runtime.evaluate" -> cdpEvaluate(tab, params)
                    "Input.dispatchTouchEvent" -> {
                        cdpTouch(tab, params)
                        buildJsonObject {}
                    }
                    "Input.dispatchMouseEvent" -> {
                        cdpMouse(tab, params)
                        buildJsonObject {}
                    }
                    "Input.insertText" -> {
                        cdpInsertText(tab, params)
                        buildJsonObject {}
                    }
                    else -> throw CdpException(-32601, "Method not implemented by Vapor CDP bridge: $method")
                }
            }
        }
    }

    private suspend fun cdpEvaluate(tab: BrowserTab, params: JsonObject): JsonObject {
        val expression = params["expression"]?.jsonPrimitive?.contentOrNull
            ?: throw CdpException(-32602, "Runtime.evaluate: expression is required")
        val returnByValue = params["returnByValue"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
        val quoted = JSONObject.quote(expression)
        val script = """(function(){ try {
            var v = (0, eval)($quoted);
            if (v === undefined) return JSON.stringify({ok:true, t:'undefined'});
            if (v === null) return JSON.stringify({ok:true, t:'object', subtype:'null', v:null});
            var tp = typeof v;
            if (tp === 'object' || tp === 'function') {
                var d = ''; try { d = JSON.stringify(v); } catch(e) { d = String(v); }
                return JSON.stringify({ok:true, t:'object', subtype:'', d:(d||'').slice(0, 8000)});
            }
            return JSON.stringify({ok:true, t:tp, v:v});
        } catch(e) { return JSON.stringify({ok:false, error:(e && e.message) || String(e)}); } })()"""
        val obj = evaluateJson(tab, script) ?: throw CdpException(-32000, "Runtime.evaluate: page not ready")
        if (!obj.optBoolean("ok", false)) {
            throw CdpException(-32000, obj.optString("error").ifBlank { "Runtime.evaluate failed" })
        }
        val t = obj.optString("t", "undefined")
        val ro = JSONObject()
        ro.put("type", t)
        when (t) {
            "undefined" -> {}
            "object" -> {
                if (obj.optString("subtype") == "null") {
                    ro.put("subtype", "null")
                    ro.put("value", JSONObject.NULL)
                } else if (returnByValue) {
                    val d = obj.optString("d")
                    val parsed = runCatching { JSONTokener(d).nextValue() }.getOrNull() ?: d
                    ro.put("value", parsed)
                } else {
                    ro.put("description", obj.optString("d").take(2000))
                }
            }
            "string", "number", "boolean" -> ro.put("value", obj.opt("v"))
            else -> ro.put("description", obj.optString("v"))
        }
        val remote = Json.parseToJsonElement(ro.toString()).jsonObject
        return buildJsonObject { put("result", remote) }
    }

    private suspend fun cdpTouch(tab: BrowserTab, params: JsonObject) {
        val view = tab.peekWebView() ?: throw CdpException(-32000, "Input.dispatchTouchEvent: page not ready")
        val type = params["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val points = (params["touchPoints"] as? JsonArray) ?: JsonArray(emptyList())
        val first = points.firstOrNull() as? JsonObject
        val density = context.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        val x = ((first?.get("x")?.jsonPrimitive?.doubleOrNull ?: 0.0).toFloat()) * density
        val y = ((first?.get("y")?.jsonPrimitive?.doubleOrNull ?: 0.0).toFloat()) * density
        val action = when (type) {
            "touchStart" -> MotionEvent.ACTION_DOWN
            "touchMove" -> MotionEvent.ACTION_MOVE
            "touchEnd", "touchCancel" -> MotionEvent.ACTION_UP
            else -> throw CdpException(-32602, "Input.dispatchTouchEvent: unknown type $type")
        }
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                cdpTouchDownTime = SystemClock.uptimeMillis()
                cdpTouchActive = true
            }
            MotionEvent.ACTION_MOVE -> if (!cdpTouchActive) return
            MotionEvent.ACTION_UP -> {
                if (!cdpTouchActive) return
                cdpTouchActive = false
            }
        }
        dispatchTouch(view, action, x, y, cdpTouchDownTime)
    }

    private suspend fun cdpMouse(tab: BrowserTab, params: JsonObject) {
        val view = tab.peekWebView() ?: throw CdpException(-32000, "Input.dispatchMouseEvent: page not ready")
        val type = params["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val density = context.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        val x = ((params["x"]?.jsonPrimitive?.doubleOrNull ?: 0.0).toFloat()) * density
        val y = ((params["y"]?.jsonPrimitive?.doubleOrNull ?: 0.0).toFloat()) * density
        when (type) {
            "mousePressed" -> {
                cdpTouchDownTime = SystemClock.uptimeMillis()
                cdpTouchActive = true
                dispatchTouch(view, MotionEvent.ACTION_DOWN, x, y, cdpTouchDownTime)
            }
            "mouseMoved" -> if (cdpTouchActive) dispatchTouch(view, MotionEvent.ACTION_MOVE, x, y, cdpTouchDownTime)
            "mouseReleased" -> if (cdpTouchActive) {
                dispatchTouch(view, MotionEvent.ACTION_UP, x, y, cdpTouchDownTime)
                cdpTouchActive = false
            }
        }
    }

    private suspend fun cdpInsertText(tab: BrowserTab, params: JsonObject) {
        val text = params["text"]?.jsonPrimitive?.contentOrNull
            ?: throw CdpException(-32602, "Input.insertText: text is required")
        val q = JSONObject.quote(text)
        val script = """(function(t){
            try {
                var el = document.activeElement;
                if (!el) return JSON.stringify({ok:false, error:'no focused element'});
                if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') {
                    var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                    var d = Object.getOwnPropertyDescriptor(proto, 'value');
                    if (d && d.set) d.set.call(el, t); else el.value = t;
                } else if (el.isContentEditable) {
                    el.textContent = (el.textContent || '') + t;
                } else { return JSON.stringify({ok:false, error:'focused element is not editable'}); }
                el.dispatchEvent(new Event('input', {bubbles:true}));
                return JSON.stringify({ok:true});
            } catch(e) { return JSON.stringify({ok:false, error:(e&&e.message)||String(e)}); }
        })($q)"""
        val obj = evaluateJson(tab, script) ?: throw CdpException(-32000, "Input.insertText: page not ready")
        if (!obj.optBoolean("ok", false)) {
            throw CdpException(-32000, obj.optString("error").ifBlank { "Input.insertText failed" })
        }
    }

    // ───────────── 多 Frame 注入桥：跨域 iframe 内的元素查询与点击 ─────────────

    /** 收到子帧注入脚本的消息：ready 注册 / result 回填。WebMessageListener 回调运行在 UI 线程。 */
    private fun handleFrameMessage(view: WebView, raw: String, sourceOrigin: Uri, reply: JavaScriptReplyProxy) {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val tab = tabs.firstOrNull { it.peekWebView() === view } ?: return
        val fid = obj.optString("fid")
        when (obj.optString("t")) {
            "ready" -> {
                if (fid.isBlank()) return
                val peer = tab.framePeers[fid] ?: FramePeer(fid, reply).also { tab.framePeers[fid] = it }
                peer.proxy = reply
                peer.origin = sourceOrigin.toString()
                applyFrameInfo(peer, obj.optJSONObject("info"))
            }
            "bye" -> if (fid.isNotBlank()) tab.framePeers.remove(fid)
            "result" -> {
                if (fid.isNotBlank()) {
                    val peer = tab.framePeers[fid]
                    if (peer != null) {
                        peer.proxy = reply
                        applyFrameInfo(peer, obj.optJSONObject("info"))
                    }
                }
                val rid = obj.optString("rid")
                if (rid.isNotBlank()) framePending[rid]?.complete(obj)
            }
        }
    }

    /** 路由比较键：忽略 #fragment，保留 path 与 query，用来区分「真路由切换」和「页内锚点变化」。 */
    private fun routeKey(u: String): String = u.trim().substringBefore('#')

    /**
     * 主文档路由钩子的消息：SPA 的 pushState / replaceState / popstate 不会触发 onPageStarted，
     * 这里发现 path/query 变化就补一次代次递增 + 清掉旧子帧对等体，并把地址同步到标签与历史。
     */
    private fun handleRouteMessage(view: WebView, raw: String) {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (obj.optString("t") != "route") return
        val url = obj.optString("url")
        if (!isRealUrl(url)) return
        val tab = tabs.firstOrNull { it.peekWebView() === view } ?: return
        // 整页导航由 onPageStarted 递增代次，避免同一次导航加两遍。
        if (tab.loading) return
        val prevKey = routeKey(tab.url)
        val newKey = routeKey(url)
        if (prevKey.isNotEmpty() && prevKey == newKey) {
            // 仅锚点变化：不换代次，只同步地址。
            if (url != tab.url) {
                tab.url = url
                recordHistory(tab, url)
                persistState()
            }
            return
        }
        tab.startPage = false
        tab.needsLoad = false
        tab.url = url
        tab.bridge.bumpDocument()
        tab.framePeers.clear()
        recordHistory(tab, url)
        tab.canGoBack = tab.historyIndex > 0 || view.canGoBack()
        tab.canGoForward = tab.historyIndex < tab.history.size - 1 || view.canGoForward()
        persistState()
    }

    private fun applyFrameInfo(peer: FramePeer, info: JSONObject?) {
        if (info == null) return
        val u = info.optString("url")
        if (u.isNotBlank()) peer.url = u
        val w = info.optInt("vw", 0)
        val h = info.optInt("vh", 0)
        if (w > 0) peer.innerW = w
        if (h > 0) peer.innerH = h
        info.optJSONArray("children")?.let { peer.children = it }
        peer.updatedAt = SystemClock.uptimeMillis()
    }

    /** 向指定子帧发一条命令并等待它的结果（超时返回 null）。 */
    private suspend fun requestFrame(peer: FramePeer, payload: JSONObject, timeoutMs: Long): JSONObject? {
        val rid = "r" + UUID.randomUUID().toString().take(12)
        val deferred = CompletableDeferred<JSONObject>()
        framePending[rid] = deferred
        val cmd = JSONObject(payload.toString()).put("rid", rid)
        val sent = runCatching { peer.proxy.postMessage(cmd.toString()) }.isSuccess
        if (!sent) {
            framePending.remove(rid)
            return null
        }
        val res = withTimeoutOrNull(timeoutMs) { deferred.await() }
        framePending.remove(rid)
        return res
    }

    /** 向当前标签的全部子帧广播命令，收集 [timeoutMs] 内回信的结果。 */
    private suspend fun broadcastFrames(tab: BrowserTab, payload: JSONObject, timeoutMs: Long): List<Pair<FramePeer, JSONObject>> {
        val peers = tab.framePeers.values.toList()
        if (peers.isEmpty()) return emptyList()
        val reqs = ArrayList<Triple<FramePeer, String, CompletableDeferred<JSONObject>>>()
        for (peer in peers) {
            val rid = "r" + UUID.randomUUID().toString().take(12)
            val deferred = CompletableDeferred<JSONObject>()
            framePending[rid] = deferred
            val cmd = JSONObject(payload.toString()).put("rid", rid)
            val sent = runCatching { peer.proxy.postMessage(cmd.toString()) }.isSuccess
            if (sent) reqs.add(Triple(peer, rid, deferred)) else framePending.remove(rid)
        }
        val out = ArrayList<Pair<FramePeer, JSONObject>>()
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (reqs.isNotEmpty()) {
            val it = reqs.iterator()
            while (it.hasNext()) {
                val (peer, rid, deferred) = it.next()
                if (deferred.isCompleted) {
                    val v = runCatching { deferred.await() }.getOrNull()
                    if (v != null) out.add(peer to v)
                    framePending.remove(rid)
                    it.remove()
                }
            }
            if (reqs.isEmpty()) break
            if (SystemClock.uptimeMillis() >= deadline) break
            delay(25)
        }
        reqs.forEach { framePending.remove(it.second) }
        // 存活判定：本轮有回信的 peer 清零失联计数；发送成功但超时没回信的累计失联，连续两轮剔除。
        // 旧的 iframe 文档被替换后其 peer 永远不会再应答，及时剔除才不会拖慢后续每轮广播。
        val answered = out.map { it.first.fid }.toSet()
        for ((peer, _, _) in reqs) {
            if (peer.fid !in answered) {
                peer.missCount++
                if (peer.missCount >= 2) tab.framePeers.remove(peer.fid, peer)
            }
        }
        for ((peer, _) in out) peer.missCount = 0
        return out
    }

    /** iframe 是异步加载的：短等一下子帧脚本注册上来（页面本身没有 iframe 时立即返回）。 */
    private suspend fun awaitFramesReady(tab: BrowserTab, timeoutMs: Long) {
        if (!frameBridgeSupported) return
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (tab.framePeers.values.any { it.innerW > 0 && it.innerH > 0 }) {
                delay(120)
                return
            }
            val n = evaluateJson(tab, FRAME_COUNT_SCRIPT)?.optInt("n", 0) ?: 0
            if (n == 0) return
            delay(160)
        }
    }

    private fun urlKey(u: String): String = u.trim().substringBefore('#')

    /** 子帧在快照里的显示名：host + path（过长截断）。 */
    private fun frameDisplayName(peer: FramePeer): String {
        val u = peer.url.ifBlank { peer.origin }
        return runCatching {
            val uri = Uri.parse(u)
            val host = uri.host.orEmpty()
            if (host.isBlank()) u.take(60) else host + (uri.path ?: "").take(40)
        }.getOrDefault(u.take(60))
    }

    /** 在某一级文档的 iframe 元素列表里，按 URL 找到与目标子帧对应的那个 iframe 元素。 */
    private fun matchChildIframe(children: JSONArray?, childUrl: String): JSONObject? {
        if (children == null || children.length() == 0) return null
        val target = urlKey(childUrl)
        if (target.isEmpty()) return null
        val tUri = runCatching { Uri.parse(target) }.getOrNull()
        var best: JSONObject? = null
        var bestScore = 0
        for (i in 0 until children.length()) {
            val c = children.optJSONObject(i) ?: continue
            if (c.optDouble("w", 0.0) < 2 || c.optDouble("h", 0.0) < 2) continue
            val src = urlKey(c.optString("src"))
            if (src.isEmpty()) continue
            var score = 0
            if (src == target) score = 100
            else {
                val sUri = runCatching { Uri.parse(src) }.getOrNull()
                if (sUri != null && tUri != null && sUri.host == tUri.host && sUri.path == tUri.path) score = 80
                else if (src.startsWith(target) || target.startsWith(src)) score = 60
                else if (sUri != null && tUri != null && !sUri.host.isNullOrBlank() && sUri.host == tUri.host) score = 20
            }
            if (score > bestScore) {
                bestScore = score
                best = c
            }
        }
        return if (bestScore >= 20) best else null
    }

    /**
     * 把子帧内的归一化坐标（0..1，相对子帧视口）换算成顶层主文档视口的归一化坐标：
     * 逐级 x_parent = iframe.x + x_child * iframe.w，再除以父级视口宽高；支持 iframe 嵌套（最多 6 层）。
     */
    private suspend fun topViewportPoint(tab: BrowserTab, fid: String, nx: Float, ny: Float): Pair<Float, Float>? {
        val childUrl0 = tab.framePeers[fid]?.url.orEmpty()
        if (childUrl0.isBlank()) return null
        val mainInfo = evaluateJson(tab, FRAME_INFO_SCRIPT) ?: return null
        var nxCur = nx.toDouble()
        var nyCur = ny.toDouble()
        var childUrl = childUrl0
        var guard = 0
        while (guard++ < 6) {
            val mainVw = mainInfo.optDouble("vw", 0.0)
            val mainVh = mainInfo.optDouble("vh", 0.0)
            val inMain = matchChildIframe(mainInfo.optJSONArray("children"), childUrl)
            if (inMain != null && mainVw > 0 && mainVh > 0) {
                val x = (inMain.optDouble("x") + nxCur * inMain.optDouble("w")) / mainVw
                val y = (inMain.optDouble("y") + nyCur * inMain.optDouble("h")) / mainVh
                return x.toFloat().coerceIn(0f, 1f) to y.toFloat().coerceIn(0f, 1f)
            }
            var parent: FramePeer? = null
            var rect: JSONObject? = null
            for (p in tab.framePeers.values) {
                if (p.fid == fid) continue
                val c = matchChildIframe(p.children, childUrl) ?: continue
                parent = p
                rect = c
                break
            }
            val pp = parent ?: return null
            val r = rect ?: return null
            if (pp.innerW <= 0 || pp.innerH <= 0) return null
            nxCur = (r.optDouble("x") + nxCur * r.optDouble("w")) / pp.innerW
            nyCur = (r.optDouble("y") + nyCur * r.optDouble("h")) / pp.innerH
            childUrl = pp.url
            if (childUrl.isBlank()) return null
        }
        return null
    }

    /** 对子帧里的命中结果执行点击：优先按换算后的顶层坐标发真实触摸，失败时退回子帧内脚本 click。 */
    private suspend fun performFrameHit(tab: BrowserTab, peer: FramePeer, res: JSONObject, cmd: JSONObject, fallbackLabel: String): String {
        val label = res.optString("label").take(60).ifBlank { fallbackLabel }
        val nx = res.optDouble("nx", Double.NaN)
        val ny = res.optDouble("ny", Double.NaN)
        val waiter = armWaiter(tab)
        var tapped = false
        if (!nx.isNaN() && !ny.isNaN()) {
            val pt = runCatching { topViewportPoint(tab, peer.fid, nx.toFloat(), ny.toFloat()) }.getOrNull()
            val view = tab.peekWebView()
            if (pt != null && view != null && view.width > 0 && view.height > 0) {
                val px = pt.first * view.width
                val py = pt.second * view.height
                val downTime = SystemClock.uptimeMillis()
                dispatchTouch(view, MotionEvent.ACTION_DOWN, px, py, downTime)
                delay(70)
                dispatchTouch(view, MotionEvent.ACTION_UP, px, py, downTime)
                tapped = true
            }
        }
        var viaScript = false
        if (!tapped) {
            val retry = JSONObject(cmd.toString()).put("synth", true)
            retry.remove("rid")
            val res2 = requestFrame(peer, retry, 500)
            viaScript = res2?.optBoolean("synth") == true
        }
        if (!tapped && !viaScript) {
            if (tab.waiter === waiter) tab.waiter = null
            return "在 iframe 内找到了「${label.ifBlank { "目标元素" }}」，但无法把它的位置换算到屏幕坐标，脚本点击也未生效；请用 browser(action=\"screenshot\") 查看后用 browser(action=\"tap\", x, y) 点击。"
        }
        aiLastAction = "点击「${label.take(40)}」"
        val navigated = awaitPossibleNavigation(tab, waiter)
        if (navigated) {
            delay(350)
            return readPageWithIssue(tab, "已点击「${label.ifBlank { "iframe 元素" }}」并跳转")
        }
        delay(320)
        val mode = if (tapped) "真实触摸" else "脚本点击"
        return "已点击 iframe 内元素「${label.ifBlank { "未命名" }}」（$mode）。\n" + readPageWithIssue(tab, "当前页面")
    }

    /** 点击 browser(action=\"snapshot\") 标注的 iframe 子帧元素（全局编号 → 对应 frame 的局部编号）。 */
    private suspend fun clickFrameByIndex(tab: BrowserTab, target: FrameTargetRef, idx: Int): String {
        val peer = tab.framePeers[target.fid]
            ?: return "未找到编号 #$idx 所在的 iframe（页面可能已刷新）。请重新调用 browser(action=\"snapshot\")。"
        val cmd = JSONObject().put("cmd", "click").put("idx", target.localIndex)
        val res = requestFrame(peer, cmd, 800)
            ?: return "iframe 内元素 #$idx 没有响应（框架可能已卸载）。请重新调用 browser(action=\"snapshot\")。"
        if (!res.optBoolean("ok", false)) {
            return "未找到编号为 #$idx 的 iframe 元素（页面可能已变化）。请重新调用 browser(action=\"snapshot\") 获取最新编号。"
        }
        return performFrameHit(tab, peer, res, cmd, "#$idx")
    }

    /** 主文档没找到目标时，向所有子帧广播点击命令；命中第一个返回真实触摸点击结果，否则返回 null。 */
    private suspend fun clickInSubFrames(tab: BrowserTab, text: String, selector: String?, index: Int?): String? {
        if (tab.framePeers.isEmpty()) return null
        if (selector == null && text.isBlank() && index != null) return null
        val payload = JSONObject().put("cmd", "click")
        if (selector != null) payload.put("selector", selector)
        if (text.isNotBlank()) payload.put("text", text)
        val results = broadcastFrames(tab, payload, 750)
        val hit = results.firstOrNull { it.second.optBoolean("ok", false) } ?: return null
        val (peer, res) = hit
        val cmd = JSONObject().put("cmd", "click")
        if (selector != null) cmd.put("selector", selector)
        if (text.isNotBlank()) cmd.put("text", text)
        return performFrameHit(tab, peer, res, cmd, text.ifBlank { selector ?: "iframe 元素" })
    }

    /** 输入 browser(action=\"snapshot\") 标注的 iframe 子帧输入框（全局编号 → 对应 frame 的局部编号）。 */
    private suspend fun typeFrameByIndex(tab: BrowserTab, target: FrameTargetRef, idx: Int, text: String, submit: Boolean): String {
        val peer = tab.framePeers[target.fid]
            ?: return "未找到编号 #$idx 所在的 iframe（页面可能已刷新）。请重新调用 browser(action=\"snapshot\")。"
        val cmd = JSONObject().put("cmd", "type").put("idx", target.localIndex).put("text", text).put("submit", submit)
        val waiter = if (submit) armWaiter(tab) else null
        val res = requestFrame(peer, cmd, 900)
        if (res == null) {
            if (waiter != null && tab.waiter === waiter) tab.waiter = null
            return "iframe 内元素 #$idx 没有响应（框架可能已卸载）。请重新调用 browser(action=\"snapshot\")。"
        }
        if (!res.optBoolean("ok", false)) {
            if (waiter != null && tab.waiter === waiter) tab.waiter = null
            return when (res.optString("reason")) {
                "index" -> "编号 #$idx 的 iframe 元素已失效（页面可能已变化）。请重新调用 browser(action=\"snapshot\") 获取最新编号。"
                else -> "编号 #$idx 不是可输入的输入框（或已禁用）。请重新调用 browser(action=\"snapshot\") 查看最新编号。"
            }
        }
        return finishFrameType(tab, res, text, submit, waiter, "#$idx")
    }

    /** 主文档没找到输入框时，向所有子帧广播输入命令；命中第一个可输入的输入框并返回结果文案。 */
    private suspend fun typeInSubFrames(tab: BrowserTab, text: String, into: String?, submit: Boolean): String? {
        if (!frameBridgeSupported || tab.framePeers.isEmpty()) return null
        val payload = JSONObject().put("cmd", "type").put("text", text).put("submit", submit)
        if (!into.isNullOrBlank()) payload.put("into", into)
        val waiter = if (submit) armWaiter(tab) else null
        val results = broadcastFrames(tab, payload, 900)
        val hit = results.firstOrNull { it.second.optBoolean("ok", false) }
        if (hit == null) {
            if (waiter != null && tab.waiter === waiter) tab.waiter = null
            return null
        }
        return finishFrameType(tab, hit.second, text, submit, waiter, "iframe 输入框")
    }

    private suspend fun finishFrameType(
        tab: BrowserTab,
        res: JSONObject,
        text: String,
        submit: Boolean,
        waiter: CompletableDeferred<Boolean>?,
        fallback: String,
    ): String {
        val label = res.optString("label").take(60).ifBlank { fallback }
        aiLastAction = "输入「${text.take(30)}」"
        if (submit && waiter != null) {
            val navigated = awaitPossibleNavigation(tab, waiter)
            if (navigated) {
                delay(350)
                return readPageText(tab, "已输入「${text.take(40)}」并提交") + blockedSchemeNote(tab)
            }
        }
        return "已向 iframe 内的输入框「${label.ifBlank { "默认" }}」输入文本${if (submit) "并尝试提交" else ""}。"
    }

    /** 在视口归一化坐标（0..1）处拾取页面元素并生成交给模型的描述（用户点选元素发消息用）。 */
    suspend fun pickElementAtNormalized(nx: Float, ny: Float): String? = withContext(Dispatchers.Main) {
        val tab = activeTab ?: return@withContext null
        val view = tab.peekWebView() ?: return@withContext null.also { notice = "页面尚未就绪，无法选取元素" }
        if (view.width <= 0 || view.height <= 0) return@withContext null.also { notice = "页面尚未就绪，无法选取元素" }
        val obj = evaluateJson(tab, buildPickElementScript(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f)))
            ?: return@withContext null.also { notice = "元素读取失败，请稍后再试" }
        val tag = obj.optString("tag")
        if (tag.isBlank()) return@withContext null.also { notice = "这里没有可选取的页面元素，请点文字或控件" }
        val sb = StringBuilder()
        sb.append("我选中了内置浏览器页面里的一个元素，请结合它来回答/操作：\n")
        sb.append("页面：").append(obj.optString("title").ifBlank { "（无标题）" }).append('\n')
        val pageUrl = obj.optString("url")
        if (pageUrl.isNotBlank() && pageUrl != "about:blank") sb.append("网址：").append(pageUrl).append('\n')
        sb.append("元素：<").append(tag).append(">")
        val label = obj.optString("label").replace(Regex("\\s+"), " ").trim()
        if (label.isNotBlank()) sb.append("「").append(label.take(120)).append("」")
        sb.append('\n')
        val selector = obj.optString("selector")
        if (selector.isNotBlank()) sb.append("选择器：").append(selector).append('\n')
        val href = obj.optString("href")
        if (href.isNotBlank()) sb.append("链接：").append(href).append('\n')
        val html = obj.optString("html")
        if (html.isNotBlank()) sb.append("HTML：").append(html.replace(Regex("\\s+"), " ").take(1600)).append('\n')
        val rect = obj.optString("rect")
        if (rect.isNotBlank()) sb.append("位置：").append(rect)
        sb.toString().trimEnd()
    }

    /** 把指定标签准备到可操作状态（必要时重建 WebView / 重新载入）；调用方必须已持有该标签的 [PageBridge.queue]。 */
    private suspend fun prepareTab(tab: BrowserTab) {
        ensureStarted()
        aiTabId = tab.id
        if (tab.wedged) {
            recoverWedgedTab(tab)
            return
        }
        if (tab.needsLoad && tab.url.isNotBlank()) {
            loadInTab(tab, tab.url)
            awaitWaiter(tab, 20_000)
            delay(250)
        } else if (tab.peekWebView() == null) {
            activateTab(tab)
            delay(150)
        }
        // 用户双指缩放只影响肉眼查看：智能体接手前先复位到默认比例，截图 / 快照 / 视口比例坐标都按未缩放的布局视口计算。
        resetZoomForAgent(tab)
    }

    /**
     * 把用户双指缩放过的页面复位到默认比例，保证模型侧始终在未缩放的布局视口里观察与操作。
     * 缩放倍率取 `innerWidth / visualViewport.width`：前者是布局视口宽（双指缩放不变），后者是当前可视宽（放大后变小），
     * 二者之比在默认比例下恒为 1——电脑版页面初始即适配宽度、视口冻结 / 旋转 / 分屏改了 WebView 尺寸时同样成立，
     * 不会把「适配宽度的缩放」误当成用户缩放。缩放会让截图只露出一角、视口比例坐标与屏幕位置对不上，
     * 所以每次智能体驱动（browser_* 工具 / 外部 CDP）前都复位；[WebView.zoomBy] 按相对当前比例生效，乘 1 / 倍率 即回到默认比例。
     */
    private suspend fun resetZoomForAgent(tab: BrowserTab) {
        val view = tab.peekWebView() ?: return
        val zoom = measureRelativeZoom(tab) ?: return
        val factor = browserZoomResetFactor(zoom) ?: return
        runCatching { view.zoomBy(factor) }
        // zoomBy 在渲染线程异步生效：等可视视口回到布局视口（最多 600ms）再继续后面的观察 / 点击。
        withTimeoutOrNull(600) {
            while (true) {
                val now = measureRelativeZoom(tab) ?: break
                if (browserZoomResetFactor(now) == null) break
                delay(30)
            }
        }
    }

    /** 读页面当前的相对缩放倍率（1 = 默认比例）；页面没有 visualViewport 或读不到时返回 null（不复位）。 */
    private suspend fun measureRelativeZoom(tab: BrowserTab): Float? {
        val raw = evaluateRaw(tab, ZOOM_MEASURE_JS)?.trim() ?: return null
        val zoom = raw.toFloatOrNull() ?: return null
        return zoom.takeIf { it.isFinite() && it > 0f }
    }

    /** 在目标标签（不传 tabId 时是当前标签）的页面队列里执行一个返回文本的 AI 动作。 */
    private suspend fun withActivePage(status: String, tabId: Long? = null, block: suspend (BrowserTab) -> String): String = withContext(Dispatchers.Main) {
        ensureStarted()
        val tab = resolveAiTab(tabId) ?: return@withContext tabUnavailableMessage(tabId, "内置浏览器没有可用标签页")
        tab.bridge.queue.withLock {
            runAiTab(tab, status) {
                prepareTab(tab)
                block(tab)
            }
        }
    }

    /** 在目标标签（不传 tabId 时是当前标签）的页面队列里执行一个截图动作。 */
    private suspend fun withActivePageShot(status: String, tabId: Long? = null, block: suspend (BrowserTab) -> BrowserScreenshot): BrowserScreenshot = withContext(Dispatchers.Main) {
        ensureStarted()
        val tab = resolveAiTab(tabId) ?: return@withContext BrowserScreenshot(tabUnavailableMessage(tabId, "浏览器截图失败：没有可用标签页"))
        tab.bridge.queue.withLock {
            runAiShotTab(tab, status) {
                prepareTab(tab)
                block(tab)
            }
        }
    }

    /** 记录模型本次观察所基于的视口尺寸（截图/快照共用）。 */
    private fun recordObservedViewport(tab: BrowserTab, info: JSONObject?) {
        val view = tab.peekWebView() ?: return
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return
        val vw = info?.optInt("vw", 0)?.takeIf { it > 0 } ?: w
        val vh = info?.optInt("vh", 0)?.takeIf { it > 0 } ?: h
        tab.observedViewportPxW = w
        tab.observedViewportPxH = h
        tab.observedViewportLabel = "${vw}x${vh}"
    }

    /**
     * 视口尺寸变了（窗口大小 / 分屏 / 旋转等）就说明页面可能已重排，之前截图里的比例坐标和快照坐标不再可靠。
     * 返回给模型的提示文本；未变化返回 null。
     */
    private fun staleViewportMessage(tab: BrowserTab, view: android.webkit.WebView): String? {
        val ow = tab.observedViewportPxW
        val oh = tab.observedViewportPxH
        if (ow <= 0 || oh <= 0) return null
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0 || (w == ow && h == oh)) return null
        val label = tab.observedViewportLabel.ifBlank { "${ow}x${oh}" }
        return "视口尺寸已变化（上次观察时为 $label，窗口大小现在不同了），页面可能已重新排版，之前截图 / 快照里的坐标已失效。" +
            "请重新调用 browser(action=\"screenshot\") 或 browser(action=\"snapshot\") 获取最新画面后再操作。"
    }

    /**
     * 页面级串行驱动：设置 UI 状态条 + 开启 agentDriving（拦截唤起外部 App 的 scheme），异常原样抛出。
     * 独立并发批里多个标签会同时被驱动：按标签记录各自的状态（标签条据此给每个忙碌标签加流光），
     * 最后一个动作结束时才清掉最近驱动标签并统一回收多余 WebView。
     */
    private suspend fun <T> driveTab(tab: BrowserTab, status: String, block: suspend () -> T): T {
        aiTabStatus[tab.id] = status
        aiTabId = tab.id
        aiRunning++
        tab.bridge.agentDriving = true
        return try {
            block()
        } finally {
            tab.bridge.agentDriving = false
            aiTabStatus.remove(tab.id)
            aiRunning = (aiRunning - 1).coerceAtLeast(0)
            if (aiRunning == 0) {
                aiTabId = 0L
                // 加载期间忙碌的标签受保护没被回收，现在空闲了再按存活上限统一清理一次。
                trimLiveWebViews()
            }
        }
    }

    private suspend fun runAiTab(tab: BrowserTab, status: String, block: suspend () -> String): String =
        try {
            driveTab(tab, status, block)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "浏览器操作失败：${e.message ?: e.javaClass.simpleName}"
        }

    private suspend fun runAiShotTab(tab: BrowserTab, status: String, block: suspend () -> BrowserScreenshot): BrowserScreenshot =
        try {
            driveTab(tab, status, block)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            BrowserScreenshot("浏览器截图失败：${e.message ?: e.javaClass.simpleName}")
        }

    /** click 触发了下载链接时的提示：文件名 / 大小 / 直链，并说明内置浏览器不会保存文件、怎么才能拿到。 */
    private fun formatDownloadNote(download: BrowserDownloadSignal): String {
        val name = guessDownloadFileName(download.url, download.contentDisposition)
        val size = if (download.contentLength > 0) "，约 ${(download.contentLength + 1023) / 1024} KB" else ""
        val mime = download.mimeType.takeIf { it.isNotBlank() && it != "application/octet-stream" }?.let { "（$it）" } ?: ""
        val url = download.url.take(300)
        return buildString {
            append("下载文件：").append(name).append(size).append(mime).append('\n')
            append("下载地址：").append(url).append('\n')
            append("下一步：用 shell 下载这个地址（例如 curl -L -o \"").append(name).append("\" \"").append(url).append("\"，并先 cd 到终端工作目录），")
            append("保存到终端工作目录或项目文件夹后再 deliver_files；也可以把下载地址告诉用户让用户自行下载。不要重复点击同一个下载链接。")
        }
    }

    /** 取出并消费被 PagePolicy 拦下的外部 scheme 跳转，拼成给模型看的提示（没有则为空串）。 */
    private fun blockedSchemeNote(tab: BrowserTab): String {
        val blocked = tab.bridge.consumeBlockedScheme() ?: return ""
        return "\n（已拦截智能体操作触发的非页面协议跳转：${blocked.take(120)}；智能体不能唤起外部 App）"
    }

    private fun armWaiter(tab: BrowserTab): CompletableDeferred<Boolean> {
        val deferred = CompletableDeferred<Boolean>()
        tab.waiter?.complete(false)
        tab.waiter = deferred
        // 记下动作前的代次与 loading：之后只认「新开始的」导航，不把旧加载 / 残留 loading 当成跳转。
        tab.waiterGen = tab.bridge.generation
        tab.waiterWasLoading = tab.loading
        return deferred
    }

    private suspend fun awaitWaiter(tab: BrowserTab, timeoutMs: Long): Boolean {
        val waiter = tab.waiter ?: return true
        val ok = withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
        if (tab.waiter === waiter) tab.waiter = null
        return ok
    }

    /**
     * 点击 / 输入 / 后退后：先等一小会儿看是否开始了新的导航，开始了就把新页面等加载完。
     * 只认动作之后新发生的加载（或文档代次变化）：动作前的 loading 残留不算，避免没触发跳转的点击白等 16 秒；
     * SPA 路由切换只换代次、不触发 onPageFinished，也不用等加载结束。
     */
    private suspend fun awaitPossibleNavigation(tab: BrowserTab, waiter: CompletableDeferred<Boolean>): Boolean {
        val genBefore = tab.waiterGen
        val wasLoading = tab.waiterWasLoading
        val started = withTimeoutOrNull(NAV_START_WAIT_MS) {
            while (!navigationWaitStarted(genBefore, tab.bridge.generation, wasLoading, tab.loading, waiter.isCompleted)) {
                delay(40)
            }
            true
        } != null
        if (!started || tab.bridge.generation == genBefore) {
            // 没等到新导航，或等到的只是动作前那次旧加载收尾：都不算这次动作触发了跳转。
            if (tab.waiter === waiter) tab.waiter = null
            return false
        }
        if (!tab.loading) {
            // SPA 路由切换（只换代次、不进入加载）不会触发 onPageFinished，直接按已跳转处理。
            if (tab.waiter === waiter) tab.waiter = null
            return true
        }
        val finished = withTimeoutOrNull(NAV_FINISH_WAIT_MS) { waiter.await() } ?: false
        if (tab.waiter === waiter) tab.waiter = null
        return navigationWaitOutcome(genBefore, tab.bridge.generation, tab.loading, finished)
    }

    /**
     * 执行一段 JS 并等待回调。[JS_TIMEOUT_MS] 内没有回调说明渲染进程卡死 / 崩溃（evaluateJavascript 永远不会回调），
     * 此时把标签标记为 wedged，由 [evaluateJson] / [ensureActiveTab] 触发重建并按 URL 重新载入。
     */
    private suspend fun evaluateRaw(tab: BrowserTab, script: String): String? {
        if (tab.wedged) return null
        var completed = false
        val result = withTimeoutOrNull(JS_TIMEOUT_MS) {
            suspendCancellableCoroutine<String?> { cont ->
                val view = tab.peekWebView()
                if (view == null) {
                    completed = true
                    if (cont.isActive) cont.resume(null)
                    return@suspendCancellableCoroutine
                }
                runCatching {
                    view.evaluateJavascript(script) { value ->
                        completed = true
                        if (cont.isActive) cont.resume(value)
                    }
                }.onFailure {
                    completed = true
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
        if (!completed) {
            tab.wedged = true
            tab.waiter?.complete(false)
            tab.waiter = null
            tab.mainFrameLoading = false
            tab.loading = false
            tab.progress = 0
            notice = "页面无响应，正在自动重建标签"
        }
        return result
    }

    private suspend fun evaluateJson(tab: BrowserTab, script: String): JSONObject? {
        val raw = evaluateRaw(tab, script)
        if (tab.wedged) {
            // JS 超时：重建 WebView、重新载入原 URL，再重试一次同一段脚本。
            recoverWedgedTab(tab)
            return decodeJsJson(evaluateRaw(tab, script))
        }
        return decodeJsJson(raw)
    }

    /** 无响应标签恢复：销毁卡死的 WebView，按原 URL 重建并等待加载完。 */
    private suspend fun recoverWedgedTab(tab: BrowserTab) {
        val target = if (tab.startPage) null else tab.url.takeIf { it.isNotBlank() }
        tab.wedged = false
        runCatching { tab.releaseWebView() }
        val msg = "页面无响应，已自动重建标签${if (target != null) "并重新载入" else ""}"
        tab.rebuildNotice = msg
        notice = msg
        if (target != null && tabs.contains(tab)) {
            loadInTab(tab, target)
            awaitWaiter(tab, 15_000)
            delay(250)
        } else if (tabs.contains(tab)) {
            runCatching { showStartPage(tab) }
        }
    }

    /** 截取当前 WebView 视口为位图（按滚动偏移平移，避免截图从滚动掉的位置开始；过宽时等比缩到上限）。 */
    private fun captureViewportBitmap(tab: BrowserTab): Bitmap? = runCatching {
        val view = tab.peekWebView() ?: return null
        val w = view.width.takeIf { it > 0 } ?: view.measuredWidth
        val h = view.height.takeIf { it > 0 } ?: view.measuredHeight
        if (w <= 0 || h <= 0) return null
        val scale = if (w > MAX_SHOT_WIDTH) MAX_SHOT_WIDTH.toFloat() / w else 1f
        val bw = (w * scale).toInt().coerceAtLeast(1)
        val bh = (h * scale).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        val ox = view.scrollX.toFloat()
        val oy = view.scrollY.toFloat()
        if (ox != 0f || oy != 0f) canvas.translate(-ox, -oy)
        view.draw(canvas)
        bitmap
    }.getOrNull()

    /** 空闲回收：超过 [IDLE_TIMEOUT_MS] 没被使用的非当前标签释放 WebView，只留标签与地址（切回时按 URL 重载）。 */
    fun evictIdleTabs() {
        if (tabs.isEmpty()) return
        val cutoff = SystemClock.uptimeMillis() - IDLE_TIMEOUT_MS
        var evicted = false
        tabs.forEach { tab ->
            if (tab.id != activeTabId && tab.peekWebView() != null && tab.lastUsedAt in 1 until cutoff) {
                tab.releaseWebView()
                evicted = true
            }
        }
        if (evicted) {
            notice = "后台标签闲置过久，已释放内存（切回时重新载入）"
            persistState()
        }
    }

    private fun decodeJsJson(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            val first = JSONTokener(raw).nextValue()
            val text = when (first) {
                is String -> first
                is JSONObject -> first.toString()
                else -> return null
            }
            JSONObject(text)
        }.getOrNull()
    }

    private suspend fun readPageText(tab: BrowserTab, heading: String, omitBodyWhenResults: Boolean = false): String {
        val obj = evaluateJson(tab, READ_PAGE_SCRIPT)
        if (obj == null) {
            // 读不到页面时先把状态分清：页面尚未就绪（可重试）还是无法读取内容（重试没用）。
            val view = tab.peekWebView()
            val failure = classifyPageReadFailure(
                hasView = view != null,
                viewWidth = view?.width ?: 0,
                viewHeight = view?.height ?: 0,
                needsLoad = tab.needsLoad,
                wedged = tab.wedged,
                loading = tab.loading,
                progress = tab.progress,
                loadError = tab.loadError,
            )
            return "$heading\n（${pageReadFailureNotice(failure, tab.progress, tab.loadError)}）"
        }
        val sb = StringBuilder()
        val rebuild = tab.rebuildNotice
        if (!rebuild.isNullOrBlank()) {
            // 告诉模型标签刚被重建：之前的元素引用失效，按当前页面重新判断。
            sb.append("注意：").append(rebuild).append("，请以本次返回的页面内容为准。\n")
            tab.rebuildNotice = null
        }
        sb.append(heading).append('\n')
        sb.append("标签：#").append(tab.id).append('\n')
        val title = obj.optString("title")
        val url = obj.optString("url")
        sb.append("页面：").append(title.ifBlank { "（无标题）" }).append('\n')
        if (url.isNotBlank() && url != "about:blank") sb.append("网址：").append(url).append('\n')
        val err = tab.loadError
        if (!err.isNullOrBlank()) sb.append("加载错误：").append(err).append('\n')
        val results = obj.optJSONArray("results")
        val hasResults = results != null && results.length() > 0
        if (results != null && results.length() > 0) {
            sb.append("结果列表：\n")
            for (i in 0 until minOf(results.length(), 12)) {
                val r = results.optJSONObject(i) ?: continue
                sb.append(i + 1).append(". ").append(r.optString("title").take(140)).append('\n')
                val u = r.optString("url")
                if (u.isNotBlank()) sb.append("   ").append(u.take(240)).append('\n')
                val sn = r.optString("snippet")
                if (sn.isNotBlank()) sb.append("   ").append(sn.take(240)).append('\n')
            }
        }
        val text = obj.optString("text")
        if (text.isNotBlank()) {
            if (hasResults && omitBodyWhenResults) {
                // 搜索结果摘要（含标题 / 链接 / 摘要）已在上面给出，整页正文不再重复回传。
                sb.append("（搜索结果页正文已省略；需要看某个结果页时直接 open 它的网址。）")
            } else {
                sb.append(if (hasResults) "页面正文（节选）：\n" else "正文：\n")
                // 页面正文里可能有 API Key / 令牌 / 手机号 / 邮箱：输出给模型（及留在对话记录里）之前先脱敏。
                sb.append(redactSensitive(text).take(5000))
            }
            sb.append('\n')
        } else if (!hasResults && err.isNullOrBlank()) {
            // 页面已经读出来了，只是正文是空的：属于「无法读取内容」，不是「页面尚未就绪」，重试也没用。
            sb.append("（页面已加载，但没有可读取的正文文字：可能是空白页、纯图片 / Canvas 页面或内嵌查看器）")
        }
        return sb.toString().trimEnd()
    }

    /**
     * 输出给模型前的敏感信息脱敏：API Key（sk-… / AKIA…）、Bearer 令牌、长随机串（疑似密钥）、
     * 邮箱与手机号打码。页面原文只留在 WebView 里，不进模型上下文与对话记录。
     */
    private fun redactSensitive(raw: String): String {
        if (raw.isEmpty()) return raw
        var s = raw
        s = RX_BEARER.replace(s) { it.groupValues[1] + " ••••" }
        s = RX_SK.replace(s, "sk-••••")
        s = RX_AKIA.replace(s, "AKIA••••")
        s = RX_LONG_TOKEN.replace(s, "••••(疑似密钥已隐藏)")
        s = RX_EMAIL.replace(s) { it.groupValues[1].take(1) + "***@" + it.groupValues[2] }
        s = RX_PHONE.replace(s, "1••••••••••")
        return s
    }

    /** 识别主文档加载问题：HTTP >= 400 或 SPA 软 404（路由错误仍返回 200）。没有异常返回 null。 */
    private suspend fun pageLoadIssue(tab: BrowserTab): String? {
        val status = tab.httpStatus
        if (status >= 400) return "HTTP $status"
        val probe = evaluateJson(tab, SOFT404_PROBE_SCRIPT) ?: return null
        val hit = probe.optString("hit")
        return if (hit.isNotBlank()) "疑似 404（页面出现「${hit.take(20)}」）" else null
    }

    /** 读正文，并在页面明显打不开时把警告放在最前面：别让模型继续猜 URL、对着错误页空转。 */
    private suspend fun readPageWithIssue(tab: BrowserTab, heading: String): String {
        val body = readPageText(tab, heading)
        val issue = pageLoadIssue(tab) ?: return body
        return "【页面异常：$issue。不要继续猜地址，请根据当前页面里的真实链接操作，或把现状告诉用户】\n$body"
    }

    private fun buildClickScript(target: String, index: Int?, selector: String?): String {
        val quotedText = JSONObject.quote(target)
        val quotedSelector = if (selector.isNullOrBlank()) "null" else JSONObject.quote(selector)
        val indexJs = index?.toString() ?: "null"
        return "(function(){\n" + INTERACTIVE_COLLECT_JS + """
  function normText(v){ return ((v == null ? '' : v) + '').replace(/\s+/g, ' ').trim(); }
  function label(e){
    var s = normText(e.innerText) || normText(e.value) || normText(e.getAttribute && e.getAttribute('aria-label')) || normText(e.getAttribute && e.getAttribute('title')) || normText(e.getAttribute && e.getAttribute('placeholder'));
    if (!s && e.getAttribute && e.getAttribute('aria-labelledby')) {
      var ids = (e.getAttribute('aria-labelledby') || '').split(/\s+/);
      for (var k = 0; k < ids.length; k++) {
        var n = document.getElementById(ids[k]);
        if (n) { s = normText(n.innerText || n.textContent); if (s) break; }
      }
    }
    return s.slice(0, 160);
  }
  var t = normText($quotedText).toLowerCase();
  var sel = $quotedSelector;
  var idx = $indexJs;
  function vis(e){ var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; }
  var best = null;
  var reason = '';
  if (sel) {
    try { best = document.querySelector(sel); } catch (err) { best = null; }
    if (!best) reason = 'selector';
  }
  if (!best && idx !== null) {
    try { best = document.querySelector('[data-vapor-idx="' + idx + '"]'); } catch (err2) { best = null; }
    if (!best) reason = 'index';
  }
  if (!best && t) {
    // 与 snapshot 用同一套候选集：标准控件 + ARIA 角色 + cursor:pointer 的可点击小控件。
    var els = __vaporCollect();
    var exact = null, prefix = null, contains = null;
    for (var i = 0; i < els.length; i++) {
      var e = els[i];
      if (!vis(e)) continue;
      var s = label(e).toLowerCase();
      if (!s) continue;
      if (s === t) { exact = e; break; }
      if (!prefix && s.indexOf(t) === 0) prefix = e;
      if (!contains && s.indexOf(t) >= 0) contains = e;
    }
    best = exact || prefix || contains;
    if (!best) reason = 'text';
  }
  if (!best) {
    // 找不到可点击元素时做兜底：从全页可见元素里挑文案包含目标的，按面积从小到大给出视口比例坐标，供 tap 直接点。
    var hints = [];
    if (t) {
      try {
        var vw0 = window.innerWidth || 1, vh0 = window.innerHeight || 1;
        var all = document.querySelectorAll('body *');
        var cands = [];
        for (var a = 0; a < all.length && cands.length < 60; a++) {
          var n2 = all[a];
          if (n2.children && n2.children.length > 6) continue;
          var rn = n2.getBoundingClientRect();
          if (rn.width <= 1 || rn.height <= 1) continue;
          var sn = ((n2.textContent || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
          if (!sn || sn.length > 160 || sn.indexOf(t) < 0) continue;
          cands.push({ el: n2, tag: (n2.tagName || '').toLowerCase(), label: ((n2.innerText || n2.textContent || '') + '').replace(/\s+/g, ' ').trim().slice(0, 40), nx: Math.round(((rn.left + rn.width / 2) / vw0) * 1000) / 1000, ny: Math.round(((rn.top + rn.height / 2) / vh0) * 1000) / 1000, area: rn.width * rn.height });
        }
        cands.sort(function(x, y){ return x.area - y.area; });
        for (var c = 0; c < cands.length && hints.length < 5; c++) {
          var h = cands[c];
          var dup = false;
          for (var k2 = 0; k2 < hints.length; k2++) {
            if (hints[k2].nx === h.nx && hints[k2].ny === h.ny) { dup = true; break; }
          }
          if (!dup) hints.push({ tag: h.tag, label: h.label, nx: h.nx, ny: h.ny });
        }
      } catch (eh) {}
    }
    return JSON.stringify({ ok: false, reason: reason || 'none', hints: hints });
  }
  try { best.scrollIntoView({ block: 'center', inline: 'center' }); } catch (err3) {}
  var lbl = label(best).slice(0, 80);
  var href = best.href || '';
  try { best.click(); } catch (err4) { return JSON.stringify({ ok: false, reason: 'click' }); }
  return JSON.stringify({ ok: true, label: lbl, href: href.slice(0, 200) });
})()"""
    }

    private fun buildTypeScript(text: String, into: String?, submit: Boolean, index: Int?): String {
        val qText = JSONObject.quote(text)
        val qInto = if (into.isNullOrBlank()) "null" else JSONObject.quote(into)
        val qSubmit = submit.toString()
        val qIndex = index?.toString() ?: "null"
        return """(function(text, into, submit, idx){
  function editable(x) {
    if (!x) return false;
    var tg = (x.tagName || '').toUpperCase();
    if (tg === 'INPUT' || tg === 'TEXTAREA') return true;
    if (x.isContentEditable === true) return true;
    var role = (x.getAttribute && x.getAttribute('role')) || '';
    return role === 'textbox' || role === 'searchbox';
  }
  function usable(x) {
    if (!editable(x)) return false;
    if (x.disabled || x.readOnly) return false;
    var tg = (x.tagName || '').toUpperCase();
    if (tg === 'INPUT') {
      var tp = (x.getAttribute('type') || 'text').toLowerCase();
      if (tp === 'hidden' || tp === 'submit' || tp === 'button' || tp === 'checkbox' || tp === 'radio' || tp === 'file' || tp === 'image' || tp === 'reset') return false;
    }
    var r = x.getBoundingClientRect();
    if (r.width <= 1 || r.height <= 1) return false;
    var st = window.getComputedStyle ? window.getComputedStyle(x) : null;
    if (st && (st.display === 'none' || st.visibility === 'hidden')) return false;
    return true;
  }
  function meta(x) {
    return ((x.getAttribute && (x.getAttribute('placeholder') || '')) + ' ' +
      (x.getAttribute && (x.getAttribute('aria-label') || '')) + ' ' +
      (x.name || '') + ' ' + (x.id || '') + ' ' +
      (x.getAttribute && (x.getAttribute('role') || '')) + ' ' +
      (x.getAttribute && (x.getAttribute('type') || ''))).toLowerCase();
  }
  function hittable(x) {
    try {
      var rb = x.getBoundingClientRect();
      var cx = rb.left + rb.width / 2, cy = rb.top + rb.height / 2;
      if (cx < 0 || cy < 0 || cx > (window.innerWidth || 1) || cy > (window.innerHeight || 1)) return false;
      var hit = document.elementFromPoint(cx, cy);
      return !!hit && (hit === x || x.contains(hit) || hit.contains(x));
    } catch (e) { return false; }
  }
  var el = null;
  if (idx !== null) {
    var pinned = null;
    try { pinned = document.querySelector('[data-vapor-idx="' + idx + '"]'); } catch (err0) {}
    if (!usable(pinned)) return JSON.stringify({ ok: false, reason: 'index' });
    el = pinned;
  }
  // 候选输入框：原生 input / textarea，以及 contenteditable / role=textbox 的自定义输入框（如 div 模拟的编辑器）。
  var cands = [];
  try {
    cands = Array.prototype.slice.call(document.querySelectorAll('input,textarea,[contenteditable],[role=textbox],[role=searchbox]')).filter(usable);
  } catch (errC) { cands = []; }
  if (!el && into) {
    var t = into.toLowerCase();
    for (var i = 0; i < cands.length; i++) {
      if (meta(cands[i]).indexOf(t) >= 0) { el = cands[i]; break; }
    }
  }
  if (!el) {
    var a = document.activeElement;
    if (usable(a)) el = a;
    else if (a && a.isContentEditable) {
      var host = a.closest ? a.closest('[contenteditable],[role=textbox]') : null;
      if (usable(host)) el = host;
    }
  }
  if (!el) {
    // 搜索框 / 常见文本输入优先
    for (var s = 0; s < cands.length; s++) {
      var cs = cands[s], tgs = (cs.tagName || '').toUpperCase();
      var tps = tgs === 'INPUT' ? (cs.getAttribute('type') || 'text').toLowerCase() : '';
      if (tps === 'search') { el = cs; break; }
      if (tgs === 'INPUT' && (cs.name === 'q' || cs.name === 'wd' || cs.id === 'q' || cs.id === 'search')) { el = cs; break; }
      if (tgs === 'TEXTAREA' && cs.name === 'q') { el = cs; break; }
    }
  }
  if (!el) {
    for (var h = 0; h < cands.length; h++) {
      if (hittable(cands[h])) { el = cands[h]; break; }
    }
  }
  if (!el) {
    for (var m = 0; m < cands.length; m++) {
      var cm = cands[m], tgm = (cm.tagName || '').toUpperCase();
      if (tgm === 'INPUT') {
        var tpm = (cm.getAttribute('type') || 'text').toLowerCase();
        if (tpm === 'text' || tpm === 'search' || tpm === 'email' || tpm === 'url' || tpm === 'tel' || tpm === 'password' || tpm === 'number') { el = cm; break; }
      } else { el = cm; break; }
    }
  }
  if (!el) return JSON.stringify({ ok: false });
  try { el.scrollIntoView({ block: 'center', inline: 'center' }); } catch (err1) {}
  try { el.focus(); } catch (err2) {}
  var tg0 = (el.tagName || '').toUpperCase();
  if (tg0 === 'INPUT' || tg0 === 'TEXTAREA') {
    var proto = tg0 === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
    if (desc && desc.set) desc.set.call(el, text); else el.value = text;
    try {
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
    } catch (err3) {}
  } else {
    // contenteditable / role=textbox：先全选原有内容，再用 execCommand 插入，像真实打字一样触发 beforeinput / input；
    // 页面拦截或 execCommand 不可用时，退回直接写 DOM 并补发 input 事件。
    try {
      var range = document.createRange();
      range.selectNodeContents(el);
      var sel = window.getSelection();
      sel.removeAllRanges();
      sel.addRange(range);
    } catch (err4) {}
    try { document.execCommand('insertText', false, text); } catch (err5) {}
    var cur = ((el.innerText != null ? el.innerText : el.textContent) || '').replace(/\u200b/g, '');
    if (text && cur.indexOf(text) < 0) {
      el.textContent = text;
      try {
        var ie = null;
        try { ie = new InputEvent('input', { bubbles: true, inputType: 'insertText', data: text }); } catch (err6) {}
        el.dispatchEvent(ie || new Event('input', { bubbles: true }));
      } catch (err7) {}
    }
    try { el.dispatchEvent(new Event('change', { bubbles: true })); } catch (err8) {}
  }
  if (submit) {
    var done = false;
    var form = el.form || (el.closest ? el.closest('form') : null);
    if (form) {
      var btn = form.querySelector('button[type=submit], input[type=submit], button:not([type])');
      if (btn) { try { btn.click(); done = true; } catch (err9) {} }
      if (!done && form.requestSubmit) { try { form.requestSubmit(); done = true; } catch (err10) {} }
    }
    if (!done) {
      try { el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (err11) {}
      try { el.dispatchEvent(new KeyboardEvent('keypress', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (err12) {}
      try { el.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (err13) {}
    }
  }
  var label = (el.getAttribute && (el.getAttribute('placeholder') || el.getAttribute('aria-label'))) || el.name || el.id || (el.isContentEditable ? '可编辑输入区' : (el.getAttribute && el.getAttribute('role')) || '');
  return JSON.stringify({ ok: true, label: (label + '').slice(0, 60) });
})($qText, $qInto, $qSubmit, $qIndex)"""
    }

    private fun buildLocateCenterScript(target: String, index: Int?, selector: String?): String {
        val quotedText = JSONObject.quote(target)
        val quotedSelector = if (selector.isNullOrBlank()) "null" else JSONObject.quote(selector)
        val indexJs = index?.toString() ?: "null"
        return "(function(){\n" + INTERACTIVE_COLLECT_JS + """
  function normText(v){ return ((v == null ? '' : v) + '').replace(/\s+/g, ' ').trim(); }
  function label(e){ return normText(e.innerText) || normText(e.value) || normText(e.getAttribute && e.getAttribute('aria-label')) || normText(e.getAttribute && e.getAttribute('title')); }
  var t = normText($quotedText).toLowerCase();
  var sel = $quotedSelector;
  var idx = $indexJs;
  var best = null;
  if (sel) { try { best = document.querySelector(sel); } catch (err) { best = null; } }
  if (!best && idx !== null) { try { best = document.querySelector('[data-vapor-idx="' + idx + '"]'); } catch (err2) { best = null; } }
  if (!best && t) {
    var els = __vaporCollect();
    var exact = null, prefix = null, contains = null;
    for (var i = 0; i < els.length; i++) {
      var s = label(els[i]).toLowerCase();
      if (!s) continue;
      if (s === t) { exact = els[i]; break; }
      if (!prefix && s.indexOf(t) === 0) prefix = els[i];
      if (!contains && s.indexOf(t) >= 0) contains = els[i];
    }
    best = exact || prefix || contains;
  }
  if (!best) return JSON.stringify({ ok: false });
  try { best.scrollIntoView({ block: 'center', inline: 'center' }); } catch (err3) {}
  var r = best.getBoundingClientRect();
  var vw = window.innerWidth || 1, vh = window.innerHeight || 1;
  return JSON.stringify({ ok: true, nx: (r.left + r.width / 2) / vw, ny: (r.top + r.height / 2) / vh, label: label(best).slice(0, 80) });
})()"""
    }

    /** 按视口比例坐标拾取元素：向上找最近的可交互祖先，输出标签、文字、选择器、链接与精简 HTML。 */
    private fun buildPickElementScript(nx: Float, ny: Float): String {
        val nxJs = "%.5f".format(nx)
        val nyJs = "%.5f".format(ny)
        return """(function(){
  // 双指缩放后可见区域是 visualViewport（宽高变小、带偏移）：按它把屏幕比例坐标换算成布局视口坐标，点哪拾取哪。
  var vv = window.visualViewport;
  var vw = (vv && vv.width) || window.innerWidth || 1;
  var vh = (vv && vv.height) || window.innerHeight || 1;
  var ox = (vv && vv.offsetLeft) || 0;
  var oy = (vv && vv.offsetTop) || 0;
  var el = document.elementFromPoint(ox + $nxJs * vw, oy + $nyJs * vh);
  if (!el) return JSON.stringify({ ok: false });
  function inter(e) {
    var n = e;
    for (var i = 0; i < 5 && n && n.nodeType === 1; i++) {
      var tag = (n.tagName || '').toLowerCase();
      if (tag === 'a' || tag === 'button' || tag === 'input' || tag === 'textarea' || tag === 'select' || tag === 'summary' ||
          n.getAttribute('role') === 'button' || n.getAttribute('onclick') || n.isContentEditable) return n;
      n = n.parentElement;
    }
    return e;
  }
  var target = inter(el);
  function esc(v){ return String(v || '').replace(/[^a-zA-Z0-9_-]/g, function(c){ return '\\' + c; }); }
  function selOf(e) {
    if (!e) return '';
    if (e.id) return '#' + esc(e.id);
    var parts = [];
    var n = e;
    for (var i = 0; i < 4 && n && n.nodeType === 1 && n.tagName !== 'BODY'; i++) {
      var tag = (n.tagName || '').toLowerCase();
      var s = tag;
      if (n.id) { s = '#' + esc(n.id); parts.unshift(s); break; }
      var cls = (n.className && typeof n.className === 'string') ? n.className.split(/\s+/).filter(Boolean).slice(0, 2) : [];
      for (var c = 0; c < cls.length; c++) s += '.' + esc(cls[c]);
      var p = n.parentElement;
      if (p) {
        var sibs = Array.prototype.filter.call(p.children, function(ch){ return ch.tagName === n.tagName; });
        if (sibs.length > 1) s += ':nth-of-type(' + (sibs.indexOf(n) + 1) + ')';
      }
      parts.unshift(s);
      n = n.parentElement;
    }
    return parts.join(' > ');
  }
  var label = ((target.innerText || target.value || target.getAttribute('aria-label') || target.getAttribute('title') || target.getAttribute('placeholder') || target.getAttribute('alt') || '') + '');
  var r = target.getBoundingClientRect();
  return JSON.stringify({
    ok: true,
    title: document.title || '',
    url: location.href || '',
    tag: (target.tagName || '').toLowerCase(),
    label: label.slice(0, 200),
    selector: selOf(target),
    href: target.href ? (target.href + '') : '',
    html: target.outerHTML ? (target.outerHTML + '').slice(0, 1600) : '',
    rect: 'x=' + Math.round(r.left) + ', y=' + Math.round(r.top) + ', ' + Math.round(r.width) + 'x' + Math.round(r.height)
  });
})()"""
    }

    private companion object {
        const val PREFS_NAME = "vapor_workspace"
        const val LEGACY_KEY_TABS = "browser_tabs_v1"

        /** 同时存活的 WebView 上限：当前标签 + 最近用过的 3 个，其余标签回收成「只存地址」。 */
        const val MAX_LIVE_WEBVIEWS = 4

        /** 单个会话最多保留的标签数：超出时关掉最久没用的非当前标签。 */
        const val MAX_TABS = 8

        /** 单次 JS 调用超时：超过没回调视为渲染进程卡死，触发重建标签而不是永久挂起。 */
        const val JS_TIMEOUT_MS = 8_000L

        /** 动作后等待「新导航开始」的窗口：超过就按未跳转处理。 */
        const val NAV_START_WAIT_MS = 1_300L

        /** 确认开始导航后，等待主文档加载完成（onPageFinished / 出错）的上限。 */
        const val NAV_FINISH_WAIT_MS = 16_000L

        /** 截图最长边像素上限：等比缩小后以 JPEG 返回，控制视觉模型的 token 与内存占用。 */
        const val MAX_SHOT_WIDTH = 900

        /** 截图 JPEG 质量。 */
        const val SHOT_JPEG_QUALITY = 72

        /**
         * 读页面相对默认缩放的倍率 = innerWidth / visualViewport.width：默认比例下为 1，用户双指放大后 > 1、缩小后 < 1。
         * 读不到（极旧 WebView 没有 visualViewport）或异常时返回 1（当作未缩放，不复位）。
         */
        const val ZOOM_MEASURE_JS = """(function(){try{var vv=window.visualViewport;var w=window.innerWidth||0;if(!vv||!(vv.width>0)||!(w>0))return 1;return w/vv.width;}catch(e){return 1;}})()"""

        /** 非当前标签空闲超过 15 分钟就释放 WebView（与 Minis 的标签池空闲回收一致）。 */
        const val IDLE_TIMEOUT_MS = 15 * 60_000L

        // 正文脱敏用的正则（顺序有意义：先处理明确的密钥前缀，再处理通用的长随机串）。
        val RX_BEARER = Regex("""(?i)\b(bearer)\s+[A-Za-z0-9._\-]{12,}""")
        val RX_SK = Regex("""\bsk-[A-Za-z0-9_\-]{12,}""")
        val RX_AKIA = Regex("""\bAKIA[0-9A-Z]{12,}\b""")
        val RX_LONG_TOKEN = Regex("""\b(?=[A-Za-z0-9_\-]{24,}\b)(?=[A-Za-z0-9_\-]*\d)(?=[A-Za-z0-9_\-]*[A-Za-z])[A-Za-z0-9_\-]{24,}\b""")
        val RX_PHONE = Regex("""\b1[3-9]\d{9}\b""")
        val RX_EMAIL = Regex("""([A-Za-z0-9._%+\-]+)@([A-Za-z0-9.\-]+\.[A-Za-z]{2,})""")

        /** 页面元数据：标题 / 网址 / 滚动位置 / 页面尺寸与视口尺寸。 */
        const val PAGE_INFO_SCRIPT = """(function(){
  var d = document.documentElement || {};
  return JSON.stringify({
    title: document.title || '',
    url: location.href || '',
    sx: Math.round(window.scrollX || 0),
    sy: Math.round(window.scrollY || 0),
    pw: Math.round(d.scrollWidth || 0),
    ph: Math.round(d.scrollHeight || 0),
    vw: Math.round(window.innerWidth || 0),
    vh: Math.round(window.innerHeight || 0)
  });
})()"""

        /**
         * 统一的「可交互元素」选择器 + 启发式收集器，主文档快照 / 点击 / 长按 / 子帧脚本共用同一套规则：
         * 标准控件与 ARIA 角色之外，再把 cursor:pointer 且文案短的小控件（Vue / Element 常见的 div、li 菜单项）收进来，
         * 避免「read 正文能看到文字，click(text) 却说找不到可点击元素」。
         */
        const val INTERACTIVE_COLLECT_JS = """var __vaporCollect = (function(){
  var SEL = 'a,button,[role=button],[role=link],[role=menuitem],[role=tab],[role=checkbox],[role=radio],[role=switch],[role=option],input,textarea,select,summary,[onclick],[contenteditable=true],[tabindex]:not([tabindex="-1"]),label';
  return function(){
    var base = [];
    try { base = Array.prototype.slice.call(document.querySelectorAll(SEL)); } catch (e) { base = []; }
    var out = base.slice();
    var seen = new Set(base);
    var extra = [];
    try {
      var all = document.querySelectorAll('div,li,span,a,p,td,dd,dt,h1,h2,h3,h4,svg,i,em,strong');
      for (var j = 0; j < all.length && extra.length < 80; j++) {
        var n = all[j];
        if (seen.has(n)) continue;
        if (n.children && n.children.length > 4) continue;
        var tc = (n.textContent || '').replace(/\s+/g, ' ').trim();
        if (!tc || tc.length > 80) continue;
        if (n.querySelector && n.querySelector(SEL)) continue;
        var cs = null;
        try { cs = window.getComputedStyle ? window.getComputedStyle(n) : null; } catch (e2) {}
        if (!cs || cs.cursor !== 'pointer') continue;
        if (cs.visibility === 'hidden' || cs.display === 'none' || cs.pointerEvents === 'none') continue;
        var r = n.getBoundingClientRect();
        if (r.width <= 1 || r.height <= 1) continue;
        seen.add(n);
        extra.push(n);
      }
    } catch (e3) {}
    return out.concat(extra);
  };
})();"""

        /** 页面结构：给可见可交互元素打上 data-vapor-idx 编号，供 browser(action=\"click\")(index=N) 使用，并附标题大纲。 */
        const val SNAPSHOT_SCRIPT = "(function(){\n" + INTERACTIVE_COLLECT_JS + """
  function vis(e){ var r = e.getBoundingClientRect(); return r.width > 1 && r.height > 1 && r.bottom > -2000 && r.top < (window.innerHeight || 800) + 4000; }
  function txt(el){ return el && el.innerText ? (el.innerText + '').replace(/\s+/g, ' ').trim() : ''; }
  var d = document.documentElement || {};
  var out = {
    title: document.title || '',
    url: location.href || '',
    sx: Math.round(window.scrollX || 0),
    sy: Math.round(window.scrollY || 0),
    pw: Math.round(d.scrollWidth || 0),
    ph: Math.round(d.scrollHeight || 0),
    vw: Math.round(window.innerWidth || 0),
    vh: Math.round(window.innerHeight || 0),
    elements: [],
    truncated: 0,
    headings: [],
    iframes: []
  };
  try {
    var nodes = __vaporCollect();
    var vh0 = window.innerHeight || 800;
    var picked = [];
    for (var p = 0; p < nodes.length; p++) {
      var n = nodes[p];
      if (!vis(n)) continue;
      var ntag = (n.tagName || '').toLowerCase();
      if (ntag === 'input' && (n.type === 'hidden')) continue;
      var rr = n.getBoundingClientRect();
      // 优先级：视口内 > 视口外；标准控件（a/button/input…）> 启发式 pointer 控件。
      var score = 0;
      if (rr.bottom > 0 && rr.top < vh0) score += 2;
      if (ntag === 'a' || ntag === 'button' || ntag === 'input' || ntag === 'textarea' || ntag === 'select' || ntag === 'summary') score += 1;
      picked.push({ e: n, s: score, o: p });
    }
    picked.sort(function(x, y){ return (y.s - x.s) || (x.o - y.o); });
    // 上限 60：视口内与标准控件优先入列；列表页一次列 120 个元素会把快照撑到几千字，模型仍可用滚动/selector 找后面的元素。
    var LIMIT = 60;
    if (picked.length > LIMIT) { out.truncated = picked.length - LIMIT; picked.length = LIMIT; }
    // 稳定元素编号（快照引用语义）：已在页面上打了 data-vapor-idx 的节点沿用旧编号，新元素往后排。
    var used = {};
    var refs = [];
    for (var q = 0; q < picked.length; q++) {
      var old = parseInt(picked[q].e.getAttribute('data-vapor-idx'), 10);
      if (!isNaN(old) && old >= 0 && !used[old]) { used[old] = 1; refs.push(old); }
      else refs.push(-1);
    }
    var next = Number(window.__vaporRefNext) || 0;
    for (var key in used) { var kv = parseInt(key, 10); if (kv + 1 > next) next = kv + 1; }
    for (var i = 0; i < picked.length; i++) {
      var e = picked[i].e;
      var idx = refs[i];
      if (idx < 0) idx = next++;
      var tag = (e.tagName || '').toLowerCase();
      var label = ((e.innerText || e.value || e.getAttribute('aria-label') || e.getAttribute('title') || e.getAttribute('alt') || e.getAttribute('placeholder') || '') + '').replace(/\s+/g, ' ').trim();
      var hint = '';
      var role = e.getAttribute('role') || '';
      if (tag === 'input' || tag === 'textarea' || tag === 'select') {
        var ph = e.getAttribute('placeholder') || '';
        hint = 'type=' + (e.getAttribute('type') || tag) + (ph ? ', placeholder="' + ph.slice(0, 60) + '"' : '') + (e.name ? ', name=' + e.name : '') + (e.id ? ', id=' + e.id : '');
        if (e.checked) hint += ', checked';
        if (e.disabled) hint += ', disabled';
      } else if (e.href) {
        hint = (e.href + '').slice(0, 140);
      } else if (role) {
        hint = 'role=' + role;
        if (e.getAttribute('aria-checked')) hint += ', checked=' + e.getAttribute('aria-checked');
        if (e.getAttribute('aria-expanded')) hint += ', expanded=' + e.getAttribute('aria-expanded');
        var al0 = e.getAttribute('aria-label');
        if (al0) hint += ', aria-label="' + (al0 + '').slice(0, 40) + '"';
      } else if (e.getAttribute('aria-label')) {
        hint = 'aria-label="' + (e.getAttribute('aria-label') + '').slice(0, 60) + '"';
      }
      if (e.isContentEditable && hint.indexOf('contenteditable') < 0) hint += (hint ? ', ' : '') + 'contenteditable';
      if (e.disabled && hint.indexOf('disabled') < 0) hint += (hint ? ', ' : '') + 'disabled';
      if (picked[i].s < 2) hint = (hint ? hint + ', ' : '') + '在视口外(需滚动)';
      e.setAttribute('data-vapor-idx', String(idx));
      out.elements.push({ i: idx, tag: tag, label: label.slice(0, 100), hint: hint.slice(0, 160) });
    }
    window.__vaporRefNext = next;
  } catch (err) {}
  try {
    var hs = document.querySelectorAll('h1,h2,h3');
    for (var j = 0; j < hs.length && out.headings.length < 12; j++) {
      var t = txt(hs[j]);
      if (t) out.headings.push(t.slice(0, 100));
    }
  } catch (err2) {}
  try {
    var ifs = document.querySelectorAll('iframe,frame');
    for (var k = 0; k < ifs.length && out.iframes.length < 10; k++) {
      var f = ifs[k];
      var fr = f.getBoundingClientRect();
      if (fr.width < 8 || fr.height < 8) continue;
      var same = false;
      try { same = !!f.contentDocument; } catch (errs) {}
      out.iframes.push({
        i: out.iframes.length,
        src: (f.src || f.getAttribute('src') || ''),
        title: (f.getAttribute('title') || f.name || '').slice(0, 60),
        x: Math.round(fr.left), y: Math.round(fr.top),
        w: Math.round(fr.width), h: Math.round(fr.height),
        cx: Math.round(((fr.left + fr.width / 2) / (window.innerWidth || 1)) * 1000) / 1000,
        cy: Math.round(((fr.top + fr.height / 2) / (window.innerHeight || 1)) * 1000) / 1000,
        same: same
      });
    }
  } catch (err3) {}
  return JSON.stringify(out);
})()"""

        /** 多 Frame 桥：由 WebMessageListener 注入到所有帧（含跨域 iframe）的全局对象名。 */
        const val FRAME_BRIDGE_NAME = "__vaporFrameBridge"

        /** 统计主文档里 iframe 数量：没有 iframe 时不必等子帧注册。 */
        const val FRAME_COUNT_SCRIPT = """(function(){
  var n = 0;
  try { n = document.querySelectorAll('iframe,frame').length; } catch (e) {}
  return JSON.stringify({ n: n });
})()"""

        /** 主文档几何信息：视口尺寸 + 直接子 iframe 的矩形（供子帧坐标逐级换算到顶层视口）。 */
        const val FRAME_INFO_SCRIPT = """(function(){
  var kids = [];
  try {
    var fs = document.querySelectorAll('iframe,frame');
    for (var i = 0; i < fs.length && kids.length < 12; i++) {
      var f = fs[i]; var r = f.getBoundingClientRect();
      kids.push({ src: f.src || f.getAttribute('src') || '', name: f.name || '', id: f.id || '', x: r.left, y: r.top, w: r.width, h: r.height });
    }
  } catch (e) {}
  return JSON.stringify({ url: location.href, vw: window.innerWidth || 0, vh: window.innerHeight || 0, children: kids });
})()"""

        /**
         * 子帧应答脚本（文档开始时注入每个帧，主帧直接返回，只服务 iframe）：
         * 注册 window.__vaporFrameBridge.onmessage，处理 snapshot / click / type 三类命令，
         * 回传元素列表、命中元素的视口归一化坐标，或完成输入后的输入框标签，并附带自身与直接子 iframe 的几何信息。
         */
        const val FRAME_AGENT_JS = INTERACTIVE_COLLECT_JS + "\n" + """(function(){
  try { if (window.top === window) return; } catch (e) { return; }
  if (window.__vaporFrameAgent) return;
  var WAIT = 0;
  function boot() {
    var B = window.__vaporFrameBridge;
    if (!B) { if (WAIT++ < 40) setTimeout(boot, 50); return; }
    window.__vaporFrameAgent = true;
    var FID = 'f' + Math.random().toString(36).slice(2, 10);
  var SEL = 'a,button,[role=button],[role=checkbox],[role=radio],[role=switch],[role=link],[role=tab],[role=menuitem],[role=option],input,textarea,select,summary,[onclick],[contenteditable=true],[tabindex]:not([tabindex="-1"]),label';
  function txt(v){ return (v == null ? '' : (v + '')).replace(/\s+/g, ' ').trim(); }
  function labelOf(e) {
    var s = txt(e.innerText) || txt(e.value) || txt(e.getAttribute && e.getAttribute('aria-label')) || txt(e.getAttribute && e.getAttribute('title'));
    if (!s && e.getAttribute && e.getAttribute('aria-labelledby')) {
      var ids = (e.getAttribute('aria-labelledby') || '').split(/\s+/);
      for (var i = 0; i < ids.length; i++) {
        var n = document.getElementById(ids[i]);
        if (n) { s = txt(n.innerText || n.textContent); if (s) break; }
      }
    }
    if (!s) {
      var p = e.parentElement;
      for (var d = 0; p && d < 3 && !s; d++, p = p.parentElement) {
        var t = txt(p.innerText);
        if (t && t.length <= 90) s = t;
      }
    }
    return s.slice(0, 100);
  }
  function info() {
    var kids = [];
    try {
      var fs = document.querySelectorAll('iframe,frame');
      for (var i = 0; i < fs.length && kids.length < 12; i++) {
        var f = fs[i]; var r = f.getBoundingClientRect();
        kids.push({ src: f.src || f.getAttribute('src') || '', name: f.name || '', id: f.id || '', x: r.left, y: r.top, w: r.width, h: r.height });
      }
    } catch (e) {}
    return { url: location.href, vw: window.innerWidth || 0, vh: window.innerHeight || 0, children: kids };
  }
  function send(msg) { try { msg.fid = FID; B.postMessage(JSON.stringify(msg)); } catch (e) {} }
  function handle(cmd) {
    var res = { t: 'result', rid: cmd.rid || '', ok: false };
    try {
      if (cmd.cmd === 'snapshot') {
        var out = [];
        var nodes = (window.__vaporCollect ? window.__vaporCollect() : document.querySelectorAll(SEL));
        var count = 0;
        for (var i = 0; i < nodes.length && count < 60; i++) {
          var e = nodes[i];
          var r = e.getBoundingClientRect();
          if (r.width <= 1 || r.height <= 1) continue;
          var tag = (e.tagName || '').toLowerCase();
          if (tag === 'input' && (e.type === 'hidden')) continue;
          var hint = '';
          if (tag === 'input' || tag === 'textarea' || tag === 'select') {
            var phf = e.getAttribute('placeholder') || '';
            hint = 'type=' + (e.getAttribute('type') || tag) + (phf ? ', placeholder="' + phf.slice(0, 60) + '"' : '') + (e.name ? ', name=' + e.name : '') + (e.id ? ', id=' + e.id : '');
          } else if (e.getAttribute && e.getAttribute('role')) {
            hint = 'role=' + e.getAttribute('role') + (e.id ? ', id=' + e.id : '');
          }
          e.setAttribute('data-vapor-fidx', String(count));
          out.push({
            i: count, tag: tag, label: labelOf(e), hint: hint.slice(0, 120),
            nx: (r.left + r.width / 2) / (window.innerWidth || 1),
            ny: (r.top + r.height / 2) / (window.innerHeight || 1)
          });
          count++;
        }
        res.ok = true;
        res.elements = out;
      } else if (cmd.cmd === 'click') {
        var el = null;
        if (cmd.idx !== null && cmd.idx !== undefined) {
          try { el = document.querySelector('[data-vapor-fidx="' + cmd.idx + '"]'); } catch (e1) {}
        }
        if (!el && cmd.selector) {
          try { el = document.querySelector(cmd.selector); } catch (e2) {}
        }
        if (!el && cmd.text) {
          var t = txt(cmd.text).toLowerCase();
          var els = (window.__vaporCollect ? window.__vaporCollect() : document.querySelectorAll(SEL));
          var exact = null, prefix = null, contains = null;
          for (var j = 0; j < els.length; j++) {
            var s = labelOf(els[j]).toLowerCase();
            if (!s) continue;
            if (s === t) { exact = els[j]; break; }
            if (!prefix && s.indexOf(t) === 0) prefix = els[j];
            if (!contains && s.indexOf(t) >= 0) contains = els[j];
          }
          el = exact || prefix || contains;
        }
        if (!el) {
          res.reason = (cmd.idx !== null && cmd.idx !== undefined) ? 'index' : (cmd.selector ? 'selector' : 'text');
        } else {
          try { el.scrollIntoView({ block: 'center', inline: 'center' }); } catch (e3) {}
          var r2 = el.getBoundingClientRect();
          res.ok = true;
          res.label = labelOf(el);
          res.nx = (r2.left + r2.width / 2) / (window.innerWidth || 1);
          res.ny = (r2.top + r2.height / 2) / (window.innerHeight || 1);
          if (cmd.synth) { try { el.click(); res.synth = true; } catch (e4) {} }
        }
      } else if (cmd.cmd === 'type') {
        var inp = null;
        var editable = function(x) {
          if (!x) return false;
          var tg0 = (x.tagName || '');
          return tg0 === 'INPUT' || tg0 === 'TEXTAREA' || x.isContentEditable === true;
        };
        var usable = function(x) {
          if (!editable(x)) return false;
          if (x.disabled || x.readOnly) return false;
          var tg1 = (x.tagName || '');
          if (tg1 === 'INPUT') {
            var tp = (x.getAttribute('type') || 'text').toLowerCase();
            if (tp === 'hidden' || tp === 'submit' || tp === 'button' || tp === 'checkbox' || tp === 'radio' || tp === 'file' || tp === 'image' || tp === 'reset') return false;
          }
          var rr = x.getBoundingClientRect();
          if (rr.width <= 1 || rr.height <= 1) return false;
          var st = window.getComputedStyle ? window.getComputedStyle(x) : null;
          if (st && (st.display === 'none' || st.visibility === 'hidden')) return false;
          return true;
        };
        var hittable = function(x) {
          try {
            var rb = x.getBoundingClientRect();
            var cx = rb.left + rb.width / 2, cy = rb.top + rb.height / 2;
            if (cx < 0 || cy < 0 || cx > (window.innerWidth || 1) || cy > (window.innerHeight || 1)) return false;
            var hit = document.elementFromPoint(cx, cy);
            return !!hit && (hit === x || x.contains(hit) || hit.contains(x));
          } catch (e9) { return false; }
        };
        if (cmd.idx !== null && cmd.idx !== undefined) {
          var pinned2 = null;
          try { pinned2 = document.querySelector('[data-vapor-fidx="' + cmd.idx + '"]'); } catch (e10) {}
          if (usable(pinned2)) inp = pinned2; else res.reason = 'index';
        }
        if (!inp && !res.reason && cmd.into) {
          var kw = (cmd.into + '').toLowerCase();
          var cands = document.querySelectorAll('input,textarea,[contenteditable=true]');
          for (var a1 = 0; a1 < cands.length; a1++) {
            var c1 = cands[a1];
            if (!usable(c1)) continue;
            var meta = ((c1.getAttribute('placeholder') || '') + ' ' + (c1.getAttribute('aria-label') || '') + ' ' + (c1.name || '') + ' ' + (c1.id || '')).toLowerCase();
            if (meta.indexOf(kw) >= 0) { inp = c1; break; }
          }
        }
        if (!inp && !res.reason) {
          var act = document.activeElement;
          if (usable(act)) inp = act;
        }
        if (!inp && !res.reason) {
          var all = document.querySelectorAll('input,textarea,[contenteditable=true]');
          var firstUsable = null;
          for (var a2 = 0; a2 < all.length; a2++) {
            if (!usable(all[a2])) continue;
            if (!firstUsable) firstUsable = all[a2];
            if (hittable(all[a2])) { inp = all[a2]; break; }
          }
          if (!inp) inp = firstUsable;
        }
        if (!inp) {
          if (!res.reason) res.reason = 'input';
        } else {
          try { inp.scrollIntoView({ block: 'center' }); } catch (e11) {}
          try { inp.focus(); } catch (e12) {}
          var tg2 = (inp.tagName || '');
          var lbl2 = (inp.getAttribute('placeholder') || inp.getAttribute('aria-label') || inp.name || inp.id || '');
          if (tg2 === 'INPUT' || tg2 === 'TEXTAREA') {
            var proto2 = tg2 === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
            var desc2 = Object.getOwnPropertyDescriptor(proto2, 'value');
            if (desc2 && desc2.set) desc2.set.call(inp, cmd.text); else inp.value = cmd.text;
            try {
              var ie2 = null;
              try { ie2 = new InputEvent('input', { bubbles: true, inputType: 'insertText', data: cmd.text }); } catch (e17a) {}
              inp.dispatchEvent(ie2 || new Event('input', { bubbles: true }));
              inp.dispatchEvent(new Event('change', { bubbles: true }));
            } catch (e13) {}
          } else {
            // contenteditable / role=textbox：全选后 execCommand 插入（触发真实 beforeinput / input），失败再直接写 DOM。
            try {
              var range2 = document.createRange();
              range2.selectNodeContents(inp);
              var sel2 = window.getSelection();
              sel2.removeAllRanges();
              sel2.addRange(range2);
            } catch (e19) {}
            try { document.execCommand('insertText', false, cmd.text); } catch (e20) {}
            var cur2 = ((inp.innerText != null ? inp.innerText : inp.textContent) || '').replace(/\u200b/g, '');
            try {
              if (cmd.text && cur2.indexOf(cmd.text) < 0) {
                inp.textContent = cmd.text;
                var ie2b = null;
                try { ie2b = new InputEvent('input', { bubbles: true, inputType: 'insertText', data: cmd.text }); } catch (e21) {}
                inp.dispatchEvent(ie2b || new Event('input', { bubbles: true }));
              }
              inp.dispatchEvent(new Event('change', { bubbles: true }));
            } catch (e22) {}
          }
          if (cmd.submit) {
            var done3 = false;
            var form3 = inp.form || (inp.closest ? inp.closest('form') : null);
            if (form3) {
              var btn3 = form3.querySelector('button[type=submit], input[type=submit], button:not([type])');
              if (btn3) { try { btn3.click(); done3 = true; } catch (e14) {} }
              if (!done3 && form3.requestSubmit) { try { form3.requestSubmit(); done3 = true; } catch (e15) {} }
            }
            if (!done3) {
              try { inp.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (e16) {}
              try { inp.dispatchEvent(new KeyboardEvent('keypress', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (e17) {}
              try { inp.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch (e18) {}
            }
          }
          res.ok = true;
          res.label = (lbl2 + '').slice(0, 60);
        }
      }
    } catch (e5) { res.error = (e5 && e5.message) || 'error'; }
    res.info = info();
    return res;
  }
  try {
    B.onmessage = function (ev) {
      var cmd;
      try { cmd = JSON.parse(ev.data); } catch (e) { return; }
      if (!cmd || typeof cmd.cmd !== 'string') return;
      send(handle(cmd));
    };
  } catch (e6) {}
  send({ t: 'ready', info: info() });
  try {
    window.addEventListener('pagehide', function(){ send({ t: 'bye' }); });
    window.addEventListener('unload', function(){ send({ t: 'bye' }); });
  } catch (e8) {}
  }
  boot();
})()"""

        /** 主文档路由桥的全局对象名：由 MAIN_ROUTE_JS 在主帧里向原生回报 SPA 路由变化。 */
        const val FRAME_ROUTE_BRIDGE_NAME = "__vaporRouteBridge"

        /**
         * 主文档路由钩子：包装 history.pushState / replaceState，监听 popstate / hashchange，
         * 路由一变就通过 [FRAME_ROUTE_BRIDGE_NAME] 告诉原生（SPA 路由不会触发 onPageStarted）。
         */
        const val MAIN_ROUTE_JS = """(function(){
  try { if (window.top !== window) return; } catch (e) { return; }
  if (window.__vaporRouteHook) return;
  window.__vaporRouteHook = true;
  function notify(){
    try {
      var B = window.__vaporRouteBridge;
      if (B) B.postMessage(JSON.stringify({ t: 'route', url: location.href }));
    } catch (e) {}
  }
  function wrap(name){
    try {
      var orig = history[name];
      if (typeof orig !== 'function') return;
      history[name] = function(){
        var r = orig.apply(this, arguments);
        setTimeout(notify, 0);
        return r;
      };
    } catch (e) {}
  }
  wrap('pushState');
  wrap('replaceState');
  window.addEventListener('popstate', function(){ setTimeout(notify, 0); });
  window.addEventListener('hashchange', function(){ setTimeout(notify, 0); });
})()"""

        /** UA 中的桌面系统标记 / 手机标记：判定规则与 [DESKTOP_VIEWPORT_JS] 一致（桌面 UA 才覆盖 Client Hints 与桌面视口）。 */
        val DESKTOP_UA_MARK = Regex("Windows NT|Macintosh|X11|CrOS", RegexOption.IGNORE_CASE)
        val MOBILE_UA_MARK = Regex("Mobile|Android|iPhone|iPad|iPod", RegexOption.IGNORE_CASE)

        /** 这个 UA 是不是桌面浏览器（如电脑版访问的桌面 Chrome、UA 预设「桌面版」）。 */
        fun isDesktopUa(ua: String): Boolean =
            ua.isNotBlank() && DESKTOP_UA_MARK.containsMatchIn(ua) && !MOBILE_UA_MARK.containsMatchIn(ua)

        /** 电脑版访问时的 UA Client Hints 元数据：桌面 Windows，让按 Sec-CH-UA-Mobile / Sec-CH-UA-Platform 判断设备类型的站点返回电脑版页面。 */
        fun desktopUaMetadata(formFactors: Boolean): UserAgentMetadata {
            val builder = UserAgentMetadata.Builder()
                .setMobile(false)
                .setPlatform("Windows")
                .setPlatformVersion("10.0.0")
                .setArchitecture("x86")
                .setBitness(64)
                .setModel("")
                .setWow64(false)
            // 只有系统 WebView 支持 Form-Factors 特性时才能调用 setFormFactors（否则会抛 UnsupportedOperationException）。
            if (formFactors) builder.setFormFactors(listOf(UserAgentMetadata.FORM_FACTOR_DESKTOP))
            return builder.build()
        }

        /** 手机版的 UA Client Hints 元数据：把电脑版访问留下的桌面覆盖恢复成当前设备的 Android 手机元数据。 */
        fun mobileUaMetadata(formFactors: Boolean): UserAgentMetadata {
            val builder = UserAgentMetadata.Builder()
                .setMobile(true)
                .setPlatform("Android")
                .setPlatformVersion(Build.VERSION.RELEASE ?: "")
                .setModel(Build.MODEL ?: "")
            if (formFactors) builder.setFormFactors(listOf(UserAgentMetadata.FORM_FACTOR_MOBILE))
            return builder.build()
        }

        /**
         * 桌面视口钩子（仅电脑版访问生效）：桌面 UA（Windows / macOS / Linux / CrOS，且不含 Mobile / Android / iPhone 等手机标记）下，
         * 把页面自带的 viewport 声明（常见的 width=device-width, initial-scale=1）改写成固定桌面宽度 1280px。
         * WebView 开了 useWideViewPort + loadWithOverviewMode，会把 1280px 的桌面排版整体缩放到屏宽；
         * 不改写的话响应式断点仍按手机宽度命中，网站即使返回了电脑版 HTML 也排版成手机版。
         * 没有 viewport 声明的页面不动（WebView 本身按 980px 的宽视口排版）；子帧不处理（iframe 不看 viewport 声明）。
         * 内置起始页的 viewport 自带 data-vapor-keep 豁免标记（见 [START_PAGE_TEMPLATE]），跳过改写：
         * 起始页只是一块按 CSS 像素平铺的图案，电脑版访问时也按手机版视口排版，不跟着缩成 1280px 桌面宽的小图案。
         */
        const val DESKTOP_VIEWPORT_JS = """(function(){
  try { if (window.top !== window) return; } catch (e) { return; }
  try {
    if (window.__vaporDesktopViewport) return;
    var ua = navigator.userAgent || '';
    if (/Mobile|Android|iPhone|iPad|iPod/i.test(ua)) return;
    if (!/Windows NT|Macintosh|X11|CrOS/i.test(ua)) return;
    window.__vaporDesktopViewport = true;
    var META = 'width=1280';
    function apply(){
      var metas;
      try { metas = document.querySelectorAll('meta[name="viewport" i]'); } catch (e) { return; }
      for (var i = 0; i < metas.length; i++) {
        if (metas[i].hasAttribute('data-vapor-keep')) continue;
        if (metas[i].getAttribute('content') !== META) metas[i].setAttribute('content', META);
      }
    }
    apply();
    try {
      var mo = new MutationObserver(function(records){
        for (var i = 0; i < records.length; i++) {
          var r = records[i];
          if (r.type === 'attributes') {
            var t = r.target;
            if (t && t.tagName === 'META' && ((t.getAttribute('name') || '') + '').toLowerCase() === 'viewport') { apply(); return; }
          } else if (r.type === 'childList') {
            for (var j = 0; j < r.addedNodes.length; j++) {
              var n = r.addedNodes[j];
              if (!n || n.nodeType !== 1) continue;
              if (n.tagName === 'META' || n.tagName === 'HEAD') { apply(); return; }
              if (n.childElementCount > 0) {
                try { if (n.querySelector('meta[name="viewport" i]')) { apply(); return; } } catch (e2) {}
              }
            }
          }
        }
      });
      mo.observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['content', 'name'] });
    } catch (e3) {}
    try { document.addEventListener('DOMContentLoaded', apply); } catch (e4) {}
    try { window.addEventListener('load', apply); } catch (e5) {}
  } catch (e) {}
})()"""

        /** 软 404 探测：SPA 对不存在的路由通常仍返回 HTTP 200 + 「页面走丢了」之类的占位文案。 */
        const val SOFT404_PROBE_SCRIPT = """(function(){
  try {
    var t = ((document.title || '') + ' ' + (document.body ? (document.body.innerText || '').slice(0, 1500) : '')).replace(/\s+/g, ' ');
    var kws = ['走丢了', '页面不存在', '页面未找到', '页面找不到', '找不到页面', '页面走失', '404 Not Found', '404 not found', 'This page could not be found', 'Page Not Found'];
    for (var i = 0; i < kws.length; i++) { if (t.indexOf(kws[i]) >= 0) return JSON.stringify({ hit: kws[i] }); }
    return JSON.stringify({ hit: '' });
  } catch (e) { return JSON.stringify({ hit: '' }); }
})()"""

        /** 读取当前页面：优先抽取必应 / 百度结果列表（标题、链接、摘要），同时带正文节选。 */
        const val READ_PAGE_SCRIPT = """(function(){
  var out = { title: document.title || '', url: location.href || '', results: [], text: '' };
  function txt(el){ return el && el.innerText ? (el.innerText + '').replace(/\s+/g, ' ').trim() : ''; }
  try {
    var items = document.querySelectorAll('#b_results li.b_algo, #b_results > li.b_algo');
    for (var i = 0; i < items.length && out.results.length < 12; i++) {
      var li = items[i];
      var a = li.querySelector('h2 a') || li.querySelector('a');
      if (!a) continue;
      var sn = li.querySelector('.b_caption p') || li.querySelector('.b_caption') || li.querySelector('p');
      out.results.push({ title: txt(a).slice(0, 140), url: (a.href || '').slice(0, 300), snippet: txt(sn).slice(0, 240) });
    }
    if (out.results.length === 0) {
      var bd = document.querySelectorAll('#content_left .result, #content_left .c-container');
      for (var j = 0; j < bd.length && out.results.length < 12; j++) {
        var el = bd[j];
        var a2 = el.querySelector('h3 a') || el.querySelector('a');
        if (!a2) continue;
        out.results.push({ title: txt(a2).slice(0, 140), url: (a2.href || '').slice(0, 300), snippet: txt(el).slice(0, 240) });
      }
    }
  } catch (e) {}
  try {
    var b = document.body;
    out.text = b ? (b.innerText || '').replace(/\n{3,}/g, '\n\n').trim().slice(0, 6000) : '';
  } catch (e2) {}
  return JSON.stringify(out);
})()"""

        /** 起始页配色指纹：明暗模式 + 强调色（含浅色装饰用的原始强调色）。外观变化时据此重绘默认页。 */
        fun startPageThemeKey(): String =
            "${VaporColors.isLight}|${VaporColors.Primary.toArgb()}|${VaporColors.PatternAccent.toArgb()}"

        /**
         * 浏览器默认起始页（新标签页 / 回到起始页）：整页是一块随外观变化的背景板。
         * 深色近黑 / 浅色纯白画布（与工作台浏览器底色 BrowserPageBg 一致）上，以淡化强调色的 Vapor 云朵 Logo
         * 错位平铺成重复图案并缓缓上移；四周再用底色做一层柔和的径向收边，中心留白、边缘沉下去。
         * 浅色模式直接取未压暗的强调色原色 [VaporColors.PatternAccent] 当图案色（并略提高不透明度），
         * 让图案在白底上呈现所选主题色而不是发灰；深色保持原来的淡化强调色。
         * 生成方式为「模板 + 占位符替换」而不是 Kotlin 字符串插值，避免 CSS/SVG 里的字符被误当模板表达式。
         */
        fun startPageHtml(): String {
            val light = VaporColors.isLight
            fun rgba(c: Color, alpha: Float): String =
                "rgba(${(c.red * 255f).roundToInt()},${(c.green * 255f).roundToInt()},${(c.blue * 255f).roundToInt()},$alpha)"
            val bg = VaporColors.WorkspacePageBackground
            // 图案水印：浅色用原始强调色（不压暗，淡彩可见、呈所选色相），深色沿用原来的淡化强调色。
            val patternInk = VaporColors.PatternAccent
            val logoInk = rgba(patternInk, if (light) 0.20f else 0.075f)
            // 图案瓦片：SVG 源码保持可读，拼好后整体转成 data URI 交给 CSS background-image（# < > " 需转义）。
            val tileSvg = START_PAGE_TILE_TEMPLATE
                .replace("__LOGO__", logoInk)
                .replace("__PATH__", VAPOR_LOGO_PATH)
                .replace(Regex("\\s+"), " ")
            val tileUri = "data:image/svg+xml;charset=utf-8," + tileSvg
                .replace("%", "%25")
                .replace("#", "%23")
                .replace("<", "%3C")
                .replace(">", "%3E")
                .replace("\"", "%22")
            return START_PAGE_TEMPLATE
                .replace("__BG__", if (light) "#FFFFFF" else "#1A1A1A")
                .replace("__BG0__", rgba(bg, 0f))
                .replace("__TILE__", tileUri)
        }

        /** Vapor 云朵 Logo 轮廓（与 res/drawable/vapor_logo.xml 同一份 pathData，evenOdd 镂空双眼）。 */
        const val VAPOR_LOGO_PATH = "M447.04,115.92 C495.52,46.17 593.82,16.86 680.85,52.35 C767.88,87.84 817.66,177.52 803.55,261.28 C888.52,268.44 963.42,338.71 976.35,431.48 C989.27,524.24 936.38,611.8 856.5,641.25 C893.01,718.16 869.6,817.75 795.5,875.02 C721.4,932.3 618.72,930.17 552.96,875.87 C504.48,945.62 406.18,974.93 319.15,939.44 C232.12,903.96 182.34,814.27 196.45,730.52 C111.47,723.35 36.58,653.08 23.65,560.32 C10.73,467.56 63.62,380 143.5,350.54 C106.99,273.63 130.4,174.05 204.5,116.77 C278.6,59.49 381.28,61.62 447.04,115.92 Z M786.5,345.67 C779.93,325.83 758.49,315.05 738.66,321.62 C718.82,328.18 708.04,349.62 714.61,369.46 L776.52,556.51 C783.09,576.35 804.52,587.13 824.36,580.56 C844.2,573.99 854.98,552.56 848.41,532.72 L786.5,345.67 Z M526.44,422.43 C519.07,400.18 495.03,388.1 472.78,395.46 C450.53,402.82 438.45,426.87 445.81,449.11 L513.02,652.17 C520.39,674.42 544.43,686.5 566.68,679.14 C588.92,671.77 601.01,647.73 593.64,625.48 L526.44,422.43 Z"

        /**
         * 起始页背景板的一块图案瓦片（216×196）：两枚 Logo 半行错位（左上逆时针 14°、右下顺时针 12°），
         * 重复平铺后形成斜向交错的云朵水印；整块向上滚过正好一个瓦片高度（196px）即可无缝衔接。
         */
        const val START_PAGE_TILE_TEMPLATE = """
<svg xmlns='http://www.w3.org/2000/svg' width='216' height='196' viewBox='0 0 216 196'>
  <g fill='__LOGO__' fill-rule='evenodd'>
    <path transform='translate(54 50) rotate(-14) scale(0.062) translate(-500 -514)' d='__PATH__'/>
    <path transform='translate(162 150) rotate(12) scale(0.062) translate(-500 -514)' d='__PATH__'/>
  </g>
</svg>
"""

        /**
         * 起始页背景板页面：底色 + 向上缓缓滚动的 Logo 图案瓦片 + 径向收边，页面本身不承载内容。
         * 瓦片平铺周期 196px 与 keyframes 位移一致，循环首尾无缝；系统开启「减少动态效果」时停在静帧。
         * viewport 带 data-vapor-keep：电脑版访问时桌面视口钩子（[DESKTOP_VIEWPORT_JS]）跳过改写，
         * 起始页在电脑版标签里也保持手机版视口，瓦片按原生尺寸平铺（被改写成 1280px 桌面宽会缩得很小）。
         */
        const val START_PAGE_TEMPLATE = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" data-vapor-keep>
<title>起始页</title>
<style>
  :root{--bg:__BG__;--bg0:__BG0__}
  *{box-sizing:border-box}
  html,body{margin:0;height:100%;overflow:hidden;background:var(--bg);-webkit-tap-highlight-color:transparent}
  .board{position:fixed;inset:0;overflow:hidden;background:var(--bg);pointer-events:none}
  .board .tile{position:absolute;left:0;top:0;width:100%;height:calc(100% + 196px);background-image:url("__TILE__");background-repeat:repeat;background-position:0 0;background-size:216px 196px;animation:rise 20s linear infinite;will-change:transform}
  .board .veil{position:absolute;inset:0;background:radial-gradient(ellipse 115% 92% at 50% 40%,var(--bg0) 38%,var(--bg) 100%)}
  @keyframes rise{from{transform:translate3d(0,0,0)}to{transform:translate3d(0,-196px,0)}}
  @media (prefers-reduced-motion:reduce){.board .tile{animation:none}}
</style>
</head>
<body>
<div class="board" aria-hidden="true"><div class="tile"></div><div class="veil"></div></div>
</body>
</html>
"""
    }
}
