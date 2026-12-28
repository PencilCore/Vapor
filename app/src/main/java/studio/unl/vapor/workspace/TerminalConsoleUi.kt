// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import studio.unl.vapor.i18n.VaporI18n
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.KeyboardHide
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import studio.unl.vapor.TerminalSettings
import studio.unl.vapor.TerminalSettingsSheet
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporTerminalPalette
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.workspace.terminal.TerminalCommandLog
import studio.unl.vapor.workspace.terminal.TerminalCommandRecord
import studio.unl.vapor.workspace.terminal.TerminalOutputListener
import studio.unl.vapor.workspace.terminal.TerminalSession
import studio.unl.vapor.ui.theme.VaporCorners

// 终端面板配色：随当前深浅模式与强调色方案切换（浅色白底浅灰栏、深色近黑控制台）。
private val ConsoleBackground: Color get() = VaporColors.TerminalBackground
private val ConsoleChrome: Color get() = VaporColors.TerminalChrome
private val ConsoleChipBg: Color get() = VaporColors.TerminalChip

// 文字 / 分隔线 / 状态色全部走 Terminal* 语义 token：浅色主题下压在白底上是深墨色，深色主题下仍是原来的浅墨色。
private val ConsoleInk: Color get() = VaporColors.TerminalText
private val ConsoleMuted: Color get() = VaporColors.TerminalTextMuted
private val ConsoleFaint: Color get() = VaporColors.TerminalTextFaint
private val ConsoleHairline: Color get() = VaporColors.TerminalHairline
private val ConsolePressed: Color get() = VaporColors.TerminalChipPressed
private val ConsoleRunning: Color get() = VaporColors.TerminalRunning
private val ConsoleSuccess: Color get() = VaporColors.TerminalSuccess
private val ConsoleError: Color get() = VaporColors.TerminalError
private val ConsoleWarning: Color get() = VaporColors.TerminalWarning

private const val TERMINAL_PAGE_URL = "file:///android_asset/terminal/terminal.html"

/** 单次推给 WebView 的原始字节上限（base64 后约 43KB），避免 evaluateJavascript 参数过大。 */
private const val OUTPUT_CHUNK_BYTES = 32 * 1024

/** 输出合批间隔：读线程可能一次只读到几字节，主线程按帧合并后再推给 xterm。 */
private const val OUTPUT_FLUSH_DELAY_MS = 16L

/** 页面握手后再等一小段时间，让首次 fit / 字号下发的重排落定，再按最终网格尺寸 spawn shell。 */
private const val SPAWN_SIZE_SETTLE_MS = 220L

// ───────────────────────────── WebView 终端控制器 ─────────────────────────────

/**
 * 终端页面（assets/terminal/terminal.html，基于 xterm.js）与 [TerminalSession] 之间的桥：
 * - Kotlin → JS：PTY 输出字节（base64）经 evaluateJavascript 交给 xterm.write，按帧合批、分块发送；
 * - JS → Kotlin：xterm.onData 的输入字节、onResize 的网格尺寸，通过 [TerminalJsBridge] 回调。
 *
 * 页面首次就绪时先发送 [TerminalSession.transcriptSnapshot]，再用累计偏移去重补齐 attach 之后
 * 产生的实时输出，保证回放与实时流既不遗漏也不重复。
 */
@SuppressLint("SetJavaScriptEnabled")
internal class TerminalWebController(
    private val context: Context,
    private val session: TerminalSession,
    initialTypography: TerminalSettings = TerminalSettings(),
    drivesSize: Boolean = false,
    initialTheme: VaporTerminalPalette = VaporColors.TerminalPalette,
) {
    /**
     * 是否由本视图决定 PTY 的窗口尺寸（列×行）。只有前台终端（全屏 / 独立页）为 true。
     * 小窗预览与全屏终端会同时挂在同一个会话上、且列宽不同：如果两边都把 xterm 的网格尺寸
     * 同步给 PTY，列宽就会来回翻转，每次 SIGWINCH 都让 mksh 重画出一行空的 `$` 提示符。
     */
    @Volatile
    var drivesSize: Boolean = drivesSize

    private val main = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var pageReady = false
    private var writtenOffset = 0L
    private val pending = ArrayDeque<Pair<ByteArray, Long>>()
    private val pendingLock = Any()
    private val flushScheduled = AtomicBoolean(false)

    /** 页面完成握手（xterm 已完成首次 fit 并上报网格尺寸）后完成，用于推迟起 shell 的时机。 */
    private val readyForSpawn = CompletableDeferred<Unit>()

    /** 终端排版（xterm 字号 sp / 行高倍数）：设置页或终端键盘条右下角改动后实时下发。 */
    private var fontSize: Float = initialTypography.normalized().fontSize
    private var lineHeight: Float = initialTypography.normalized().lineHeight

    /** 终端配色（随深浅模式与强调色切换）：页面启动时同步给 xterm，之后外观变化再实时下发。 */
    @Volatile
    private var theme: VaporTerminalPalette = initialTheme

    private val outputListener = TerminalOutputListener { bytes, endOffset ->
        synchronized(pendingLock) { pending.addLast(bytes to endOffset) }
        scheduleFlush()
    }

    fun attach(view: WebView) {
        // 同一个 controller 可能因 AndroidView 重建而换绑到新 WebView：新页面是空白的，
        // 必须把页面握手与已写偏移重置，否则 onReady 会被当成重复握手忽略、输出也全被当作已发送跳过。
        pageReady = false
        writtenOffset = 0L
        synchronized(pendingLock) { pending.clear() }
        webView = view
        configure(view)
        session.addOutputListener(outputListener)
        view.loadUrl(TERMINAL_PAGE_URL)
    }

    fun detach() {
        session.removeOutputListener(outputListener)
        synchronized(pendingLock) { pending.clear() }
        webView?.let { view ->
            runCatching {
                view.stopLoading()
                view.removeJavascriptInterface("VaporTerminalBridge")
                view.destroy()
            }
        }
        webView = null
        pageReady = false
    }

    private fun configure(view: WebView) {
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = true
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = true
            domStorageEnabled = false
            textZoom = 100
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
        }
        // 与当前主题的终端底色保持一致（浅色白底 / 深色近黑），避免页面加载完成前出现异色底闪烁。
        view.setBackgroundColor(theme.background.toArgb())
        // 终端页本身可获焦点：点按终端后由 xterm 文本域接收输入；进入页面不自动抓焦点、不自动弹键盘。
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        view.overScrollMode = View.OVER_SCROLL_NEVER
        view.addJavascriptInterface(TerminalJsBridge(this), "VaporTerminalBridge")
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                // 页面脚本末尾的 onReady 在 WebView 刚创建 / 桥对象还没挂好时可能静默丢失，
                // 页面加载完成后再从原生侧主动握手一次；handleReady 自带幂等保护。
                view?.evaluateJavascript("window.vaporTerm&&vaporTerm.ready&&vaporTerm.ready()", null)
            }
        }
        view.webChromeClient = WebChromeClient()
    }

    // JS 桥线程入口（不要在这几个方法里直接碰 WebView）

    fun handleReady() {
        main.post {
            if (pageReady || webView == null) return@post
            pageReady = true
            // 先把当前配色与字号 / 行高推给 xterm，再回放历史输出，首帧就是设置后的外观。
            pushTheme()
            pushTypography()
            val (snapshot, endOffset) = session.transcriptSnapshot()
            writtenOffset = endOffset
            writeBytes(snapshot)
            scheduleFlush()
            readyForSpawn.complete(Unit)
        }
    }

    /**
     * 等 xterm 页面完成握手、字号下发与首次 fit 落定后再返回，让调用方用真实网格尺寸拉起 shell。
     * 若先按默认 80×24 spawn、首次 fit 再 resize，mksh 会因为 SIGWINCH 多画一行空的 `$` 提示符。
     * 页面异常加载不出来时按超时兜底，不阻塞重连遮罩的逻辑。
     */
    suspend fun awaitReadyForSpawn(timeoutMs: Long = 1500L) {
        val ready = withTimeoutOrNull(timeoutMs) { readyForSpawn.await() }
        if (ready != null) delay(SPAWN_SIZE_SETTLE_MS)
    }

    /** 应用字号 / 行高设置：页面已就绪时立即下发（xterm 重排并重新 fit），否则等 handleReady 时一起推。 */
    fun applyTypography(settings: TerminalSettings) {
        val normalized = settings.normalized()
        if (normalized.fontSize == fontSize && normalized.lineHeight == lineHeight) return
        fontSize = normalized.fontSize
        lineHeight = normalized.lineHeight
        pushTypography()
    }

    /** 应用终端配色（深浅模式 / 强调色切换时由 Compose 侧调用）：更新 WebView 底色并实时下发 xterm 主题。 */
    fun applyTheme(next: VaporTerminalPalette) {
        if (next == theme) return
        theme = next
        webView?.setBackgroundColor(theme.background.toArgb())
        pushTheme()
    }

    /** 供终端页面启动时同步读取的初始主题 JSON：xterm 构造前就拿到当前配色，避免先闪一下内置深色主题。 */
    fun themeJson(): String = theme.toXtermThemeJson()

    private fun pushTheme() {
        if (!pageReady) return
        runScript("window.vaporTerm&&vaporTerm.setTheme&&vaporTerm.setTheme(${theme.toXtermThemeJson()})")
    }

    private fun pushTypography() {
        if (!pageReady) return
        // 注意：Kotlin 的 Float 字面量不能带 `f` 后缀，否则这段 JS 会直接 SyntaxError（Invalid or unexpected token），字号设置永远不生效。
        runScript("window.vaporTerm&&vaporTerm.setFontSize&&vaporTerm.setFontSize(${fontSize},${lineHeight})")
    }

    fun handleInput(base64: String) {
        val bytes = runCatching { Base64.decode(base64, Base64.DEFAULT) }.getOrNull() ?: return
        session.sendBytes(bytes)
    }

    fun handleResize(cols: Int, rows: Int) {
        if (!drivesSize) return
        session.resize(cols, rows)
    }

    // 主线程：合批发送

    private fun scheduleFlush() {
        if (flushScheduled.compareAndSet(false, true)) {
            main.postDelayed({
                flushScheduled.set(false)
                flush()
            }, OUTPUT_FLUSH_DELAY_MS)
        }
    }

    private fun flush() {
        if (!pageReady || webView == null) return
        val batch: List<Pair<ByteArray, Long>>
        synchronized(pendingLock) {
            if (pending.isEmpty()) return
            batch = pending.toList()
            pending.clear()
        }
        val merged = ByteArrayOutputStream()
        for ((bytes, endOffset) in batch) {
            val start = endOffset - bytes.size
            val skip = (writtenOffset - start).coerceIn(0L, bytes.size.toLong()).toInt()
            if (skip < bytes.size) merged.write(bytes, skip, bytes.size - skip)
            if (endOffset > writtenOffset) writtenOffset = endOffset
        }
        val data = merged.toByteArray()
        if (data.isNotEmpty()) writeBytes(data)
    }

    private fun writeBytes(data: ByteArray) {
        val view = webView ?: return
        var offset = 0
        while (offset < data.size) {
            val length = minOf(OUTPUT_CHUNK_BYTES, data.size - offset)
            val piece = if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length)
            val encoded = Base64.encodeToString(piece, Base64.NO_WRAP)
            view.evaluateJavascript("window.vaporTerm&&vaporTerm.writeBase64('$encoded')", null)
            offset += length
        }
    }

    // 界面操作

    fun runScript(script: String) {
        webView?.evaluateJavascript(script, null)
    }

    fun sendKey(name: String, ctrl: Boolean, alt: Boolean) {
        runScript("window.vaporTerm&&vaporTerm.key('$name',${if (ctrl) "true" else "false"},${if (alt) "true" else "false"})")
    }

    fun sendSymbol(symbol: String, ctrl: Boolean, alt: Boolean) {
        val quoted = runCatching { org.json.JSONObject.quote(symbol) }.getOrDefault("\"\"")
        runScript("window.vaporTerm&&vaporTerm.text($quoted,${if (ctrl) "true" else "false"},${if (alt) "true" else "false"})")
    }

    fun paste(text: String) {
        val encoded = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        runScript("window.vaporTerm&&vaporTerm.pasteBase64('$encoded')")
    }

    fun copyAll(onCopied: (String) -> Unit) {
        val view = webView ?: return onCopied("")
        view.evaluateJavascript("window.vaporTerm?vaporTerm.getText():''") { raw ->
            onCopied(decodeJsString(raw))
        }
    }

    /**
     * 键盘键手动呼出软键盘：把焦点交给 WebView 里的 xterm 文本域并弹出输入法。
     * 进入终端页面时不再自动调用；动画前、中、后各抓一次焦点，避免 WebView 刚布局完丢焦点。
     */
    fun showKeyboard() {
        val view = webView ?: return
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        fun grab() {
            if (webView !== view) return
            if (!view.hasFocus()) view.requestFocus()
            runScript("window.vaporTerm&&vaporTerm.focus()")
            imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }
        grab()
        main.postDelayed({ grab() }, 80)
        main.postDelayed({ grab() }, 380)
    }

    fun hideKeyboard() {
        val view = webView ?: return
        runScript("window.vaporTerm&&vaporTerm.blur()")
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
        view.clearFocus()
    }

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrEmpty() || raw == "null") return ""
        return runCatching { JSONArray("[$raw]").optString(0, "") }.getOrDefault("")
    }
}

/** JS 桥对象：必须 public，@JavascriptInterface 方法才可被 WebView 反射调用。 */
internal class TerminalJsBridge internal constructor(private val controller: TerminalWebController) {
    @JavascriptInterface
    fun onReady() {
        controller.handleReady()
    }

    @JavascriptInterface
    fun onData(base64: String) {
        controller.handleInput(base64)
    }

    @JavascriptInterface
    fun onResize(cols: Int, rows: Int) {
        controller.handleResize(cols, rows)
    }

    /** 页面脚本构造 xterm 前同步读取当前主题（浅色 / 深色 + 强调色），首帧就按配色方案渲染。 */
    @JavascriptInterface
    fun getTheme(): String = controller.themeJson()
}

// ───────────────────────────── 终端面板 ─────────────────────────────

/**
 * Android 终端：xterm.js 页面（WebView）负责 VT 解析、颜色与回滚渲染，Compose 只保留
 * 底部快捷键键条和失败 / 结束后的重连遮罩。xterm.js 自带软键盘输入（隐藏 textarea），
 * 键条通过页面内的 vaporTerm.key/text 把缺失的功能键编码成终端序列。
 */
@Composable
internal fun AndroidTerminalBody(
    session: TerminalSession,
    showOperator: Boolean = true,
    expandProgress: (() -> Float)? = null,
    typography: TerminalSettings = TerminalSettings(),
    onTypographyChange: (TerminalSettings) -> Unit = {},
    commandLog: TerminalCommandLog? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val terminalTheme = VaporColors.TerminalPalette
    val controller = remember(session) {
        TerminalWebController(
            context,
            session,
            typography,
            drivesSize = showOperator,
            initialTheme = terminalTheme,
        )
    }
    // 全屏与预览是两个独立的组合实例：只有前台终端能改 PTY 尺寸，预览只管显示（否则两边列宽来回抢，mksh 会刷出一堆空 `$` 行）。
    SideEffect { controller.drivesSize = showOperator }
    // 设置页 / 终端键盘条右下角改了字号、行高：实时下发给 xterm。
    LaunchedEffect(typography) { controller.applyTypography(typography) }
    // 深浅模式 / 强调色切换：终端配色实时跟随当前配色方案（xterm 主题 + 外围键条 / 命令面板）。
    LaunchedEffect(terminalTheme) { controller.applyTheme(terminalTheme) }
    // 终端设置弹层（右下角齿轮打开：字体大小 / 行高）。
    var settingsOpen by remember { mutableStateOf(false) }
    DisposableEffect(controller) {
        onDispose { controller.detach() }
    }
    val modifierKeys = remember { TerminalModifiers() }
    val keyboardVisible = WindowInsets.isImeVisible
    val diagBody = remember(session) { intArrayOf(0) }
    diagBody[0]++
    Log.d("VDIAG", "ATBody#${System.identityHashCode(session)} recompose=${diagBody[0]} showOp=$showOperator started=${session.started} running=${session.running} starting=${session.starting} ime=$keyboardVisible")

    // 只有前台终端（全屏 / 独立页）才拉起交互 shell：先等 xterm 完成首帧布局并把真实网格尺寸报上来，
    // 再按这个尺寸 spawn，避免先用默认 80×24 启动、首次 fit 立刻 SIGWINCH 让 mksh 多画一行空提示符。
    if (showOperator) {
        LaunchedEffect(session, controller) {
            controller.awaitReadyForSpawn()
            session.start()
        }
    }
    // 进入终端页面不自动弹键盘：由用户点按终端或键盘键手动呼出。

    val commandRecords = commandLog?.records.orEmpty()
    val hasCommands = commandRecords.isNotEmpty()
    // 没有后台命令时收成一条窄栏，把高度让给终端；一旦有命令（或之前就有记录）自动展开。
    var commandsExpanded by remember { mutableStateOf(hasCommands) }
    LaunchedEffect(hasCommands) { commandsExpanded = hasCommands }

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(2f),
        ) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).also { view -> controller.attach(view) }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .onGloballyPositioned { Log.d("VDIAG", "webPos bounds=${it.boundsInRoot()} size=${it.size}") },
            )
            if (!showOperator && !session.started && !session.hasHistory && session.failMessage == null) {
                // 预览不主动拉起 shell：没有任何历史画面时给一句提示，避免小窗只是一片没说明的空白。
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    VaporIcon(
                        imageVector = Icons.Outlined.Terminal,
                        contentDescription = null,
                        tint = ConsoleFaint,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.height(4.dp))
                    VaporText(
                        text = VaporI18n.localize("点按进入终端"),
                        style = VaporType.Caption,
                        color = ConsoleMuted,
                        maxLines = 1,
                    )
                }
            }
            if (!showOperator) {
                // 小窗预览模式：不接收输入，拦截触摸避免误触弹出软键盘。
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .pointerInput(Unit) { detectTapGestures { } },
                )
            }
            val message = session.failMessage
            // 「已结束」只在 shell 真的退出后显示：start / reconnect 刚发出、进程还没拉起来的那一小段
            // （starting）running 也是 false，但会话并没有结束，不能弹结束遮罩。
            if (message != null || (session.started && !session.running && !session.starting)) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ConsoleBackground.copy(alpha = 0.94f)),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    VaporText(
                        text = message ?: "终端会话已结束",
                        style = VaporType.BodySmall,
                        color = ConsoleMuted,
                        maxLines = 3,
                    )
                    Spacer(Modifier.height(12.dp))
                    val reconnectInteraction = rememberVaporInteractionSource()
                    Box(
                        modifier = Modifier
                            .height(34.dp)
                            .clip(VaporCorners.Soft)
                            .background(ConsoleChipBg)
                            .vaporPressOverlay(reconnectInteraction)
                            .vaporClickable(reconnectInteraction) { session.reconnect() }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        VaporText(
                            text = "重新连接",
                            style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                            color = ConsoleInk,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        TerminalCommandPanel(
            log = commandLog,
            expanded = commandsExpanded,
            onToggle = { commandsExpanded = !commandsExpanded },
            modifier = Modifier
                .fillMaxWidth()
                .then(if (commandsExpanded) Modifier.weight(1f) else Modifier),
        )
        if (showOperator) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val p = (expandProgress?.invoke() ?: 1f).coerceIn(0f, 1f)
                        val placeable = measurable.measure(constraints)
                        val h = (placeable.height * p).roundToInt()
                        layout(placeable.width, h) {
                            placeable.place(0, h - placeable.height)
                        }
                    }
                    .graphicsLayer {
                        alpha = (expandProgress?.invoke() ?: 1f).coerceIn(0f, 1f)
                    },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(ConsoleHairline),
                )
                TerminalKeyBar(
                    modifiers = modifierKeys,
                    keyboardVisible = keyboardVisible,
                    onSpecial = { id ->
                        val (ctrl, alt) = modifierKeys.take()
                        controller.sendKey(id, ctrl, alt)
                    },
                    onSymbol = { symbol ->
                        val (ctrl, alt) = modifierKeys.take()
                        controller.sendSymbol(symbol, ctrl, alt)
                    },
                    onInterrupt = {
                        modifierKeys.take()
                        session.interrupt()
                    },
                    onClear = { session.clear() },
                    onCopy = { controller.copyAll { text -> runCatching { context.copyToClipboard(text) } } },
                    onPaste = {
                        val text = readClipboardText(context)
                        if (text.isNotEmpty()) controller.paste(text)
                    },
                    onToggleKeyboard = { if (keyboardVisible) controller.hideKeyboard() else controller.showKeyboard() },
                    onOpenSettings = {
                        // 打开设置弹层前先收起软键盘，避免键盘盖住面板。
                        if (keyboardVisible) controller.hideKeyboard()
                        settingsOpen = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ConsoleChrome)
                        .navigationBarsPadding(),
                )
            }
        }
    }
    if (settingsOpen) {
        TerminalSettingsSheet(
            settings = typography,
            onChange = onTypographyChange,
            onDismissRequest = { settingsOpen = false },
        )
    }
}

// ───────────────────────────── 后台命令列表 ─────────────────────────────

@Composable
private fun TerminalCommandPanel(
    log: TerminalCommandLog?,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val records = log?.records.orEmpty()
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = records.firstOrNull { it.id == selectedId }
    val hasRecords = records.isNotEmpty()
    val running = records.count { it.status == "running" }
    val headerInteraction = rememberVaporInteractionSource()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds()
            .background(ConsoleChrome),
    ) {
        // 与终端画布之间的分隔线：让「这下面是一块独立面板」一眼可见。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(ConsoleHairline),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .vaporClickable(headerInteraction, onClick = onToggle)
                .padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Terminal,
                contentDescription = null,
                tint = if (hasRecords) ConsoleInk else ConsoleMuted,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(6.dp))
            VaporText(
                text = VaporI18n.localize("后台命令"),
                style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                color = ConsoleInk,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            when {
                running > 0 -> VaporText(
                    text = "$running ${VaporI18n.localize("运行中")}",
                    style = VaporType.Caption,
                    color = ConsoleRunning,
                    maxLines = 1,
                )
                hasRecords -> VaporText(
                    text = "共 ${records.size} 条",
                    style = VaporType.Caption,
                    color = ConsoleMuted,
                    maxLines = 1,
                )
                !expanded -> VaporText(
                    text = VaporI18n.localize("暂无"),
                    style = VaporType.Caption,
                    color = ConsoleMuted,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(4.dp))
            val chevronRotation by animateFloatAsState(
                targetValue = if (expanded) 0f else 180f,
                label = "commandChevron",
            )
            VaporIcon(
                imageVector = Icons.Outlined.KeyboardArrowUp,
                contentDescription = VaporI18n.localize(if (expanded) "收起后台命令" else "展开后台命令"),
                tint = ConsoleMuted,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(chevronRotation),
            )
        }
        if (expanded) {
            when {
                !hasRecords -> CommandEmptyState(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
                selected != null -> CommandDetail(
                    record = selected,
                    onBack = { selectedId = null },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
                else -> LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    items(records, key = { it.id }) { record ->
                        CommandRow(record = record, onClick = { selectedId = record.id })
                    }
                }
            }
        }
    }
}

/** 展开但没有后台命令时的空状态：用一句话说明这块面板是干什么的。 */
@Composable
private fun CommandEmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        VaporIcon(
            imageVector = Icons.Outlined.Terminal,
            contentDescription = null,
            tint = ConsoleFaint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.height(6.dp))
        VaporText(
            text = VaporI18n.localize("暂无后台命令"),
            style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
            color = ConsoleMuted,
            maxLines = 1,
        )
    }
}

@Composable
private fun CommandRow(record: TerminalCommandRecord, onClick: () -> Unit) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(status = record.status)
        Spacer(Modifier.width(8.dp))
        VaporText(
            text = record.command,
            style = VaporType.Code.copy(fontSize = 12.sp, lineHeight = 15.sp),
            color = ConsoleInk,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.weight(1f),
            localize = false,
        )
        Spacer(Modifier.width(8.dp))
        StatusLabel(record)
    }
}

@Composable
private fun CommandDetail(
    record: TerminalCommandRecord,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .padding(horizontal = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val backInteraction = rememberVaporInteractionSource()
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(VaporCorners.Soft)
                    .vaporClickable(backInteraction, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = null,
                    tint = ConsoleMuted,
                    modifier = Modifier.size(16.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            VaporText(
                text = record.command,
                style = VaporType.Code.copy(fontSize = 12.sp, lineHeight = 15.sp),
                color = ConsoleInk,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.weight(1f),
                localize = false,
            )
            Spacer(Modifier.width(8.dp))
            StatusLabel(record)
        }
        val meta = commandMeta(record)
        if (meta.isNotEmpty()) {
            VaporText(
                text = meta,
                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                color = ConsoleFaint,
                maxLines = 1,
                modifier = Modifier.padding(start = 36.dp, top = 2.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        val scroll = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(scroll),
        ) {
            VaporText(
                text = detailOutput(record),
                style = VaporType.Code.copy(fontSize = 11.sp, lineHeight = 15.sp),
                color = ConsoleInk.copy(alpha = 0.86f),
                localize = false,
            )
        }
    }
}

@Composable
private fun StatusDot(status: String) {
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(VaporCorners.Soft)
            .background(statusColor(status)),
    )
}

@Composable
private fun StatusLabel(record: TerminalCommandRecord) {
    VaporText(
        text = statusLabel(record.status, record.exitCode),
        style = VaporType.Caption,
        color = statusColor(record.status),
        maxLines = 1,
    )
}

private fun statusColor(status: String): Color = when (status) {
    "running" -> ConsoleRunning
    "exited" -> ConsoleSuccess
    "failed", "error" -> ConsoleError
    "timed_out", "cancelled" -> ConsoleWarning
    else -> ConsoleMuted
}

private fun statusLabel(status: String, exitCode: Int?): String = when (status) {
    "running" -> "运行中"
    "exited" -> exitCode?.let { "已退出 ($it)" } ?: "已退出"
    "failed" -> exitCode?.let { "失败 ($it)" } ?: "失败"
    "timed_out" -> "已超时"
    "cancelled" -> "已取消"
    "error" -> "出错"
    else -> status
}

/** 详情页标题下的补充信息：耗时（有结束时间才算）。 */
private fun commandMeta(record: TerminalCommandRecord): String {
    val end = record.finishedAt ?: return ""
    if (record.startedAt <= 0L) return ""
    val ms = (end - record.startedAt).coerceAtLeast(0L)
    return "用时 ${formatDuration(ms)}"
}

private fun formatDuration(ms: Long): String {
    if (ms < 1000L) return "${ms}ms"
    val tenths = (ms / 100.0).roundToInt()
    if (tenths < 600) return "${tenths / 10}.${tenths % 10}s"
    return "${tenths / 600}m${(tenths % 600) / 10}s"
}

private fun detailOutput(record: TerminalCommandRecord): String = buildString {
    if (record.stdout.isNotEmpty()) append(record.stdout.trimEnd())
    if (record.stderr.isNotEmpty()) {
        if (isNotEmpty()) append("\n")
        append("[stderr]\n").append(record.stderr.trimEnd())
    }
    if (record.message.isNotBlank()) {
        if (isNotEmpty()) append("\n")
        append("note: ").append(record.message)
    }
    if (isEmpty()) append("(no output)")
}

// ───────────────────────────── 快捷键键条 ─────────────────────────────

private enum class StickyState { OFF, ONCE, LOCKED }

/** 键条上的 Ctrl/Alt：轻点只作用于下一次按键，长按锁定直到再次轻点。 */
@Stable
private class TerminalModifiers {
    var ctrl by mutableStateOf(StickyState.OFF)
        private set
    var alt by mutableStateOf(StickyState.OFF)
        private set

    fun toggleCtrl() {
        ctrl = if (ctrl == StickyState.OFF) StickyState.ONCE else StickyState.OFF
    }

    fun toggleAlt() {
        alt = if (alt == StickyState.OFF) StickyState.ONCE else StickyState.OFF
    }

    fun lockCtrl() {
        ctrl = StickyState.LOCKED
    }

    fun lockAlt() {
        alt = StickyState.LOCKED
    }

    /** 取本次按键的修饰并消耗一次性状态；锁定的修饰保留到再次轻点。 */
    fun take(): Pair<Boolean, Boolean> {
        val c = ctrl != StickyState.OFF
        val a = alt != StickyState.OFF
        if (ctrl == StickyState.ONCE) ctrl = StickyState.OFF
        if (alt == StickyState.ONCE) alt = StickyState.OFF
        return c to a
    }
}

private sealed interface TerminalBarKey {
    data class Special(
        val id: String,
        val label: String? = null,
        val icon: ImageVector? = null,
        val iconRotation: Float = 0f,
        val repeatable: Boolean = false,
    ) : TerminalBarKey

    data class Symbol(val text: String) : TerminalBarKey
    data object Ctrl : TerminalBarKey
    data object Alt : TerminalBarKey
    data object Interrupt : TerminalBarKey
    data object Paste : TerminalBarKey
    data object Copy : TerminalBarKey
    data object Clear : TerminalBarKey
}

/** 常用键在前，首屏覆盖 TUI 导航所需的 Ctrl、Esc、Tab、方向键与中断。 */
private val TERMINAL_BAR_KEYS: List<TerminalBarKey> = listOf(
    TerminalBarKey.Interrupt,
    TerminalBarKey.Special("esc", label = "Esc"),
    TerminalBarKey.Special("tab", label = "Tab"),
    TerminalBarKey.Ctrl,
    TerminalBarKey.Alt,
    TerminalBarKey.Special("left", icon = Icons.Outlined.KeyboardArrowUp, iconRotation = -90f, repeatable = true),
    TerminalBarKey.Special("up", icon = Icons.Outlined.KeyboardArrowUp, repeatable = true),
    TerminalBarKey.Special("down", icon = Icons.Outlined.KeyboardArrowUp, iconRotation = 180f, repeatable = true),
    TerminalBarKey.Special("right", icon = Icons.Outlined.KeyboardArrowUp, iconRotation = 90f, repeatable = true),
    TerminalBarKey.Special("home", label = "Home"),
    TerminalBarKey.Special("end", label = "End"),
    TerminalBarKey.Special("pgup", label = "PgUp", repeatable = true),
    TerminalBarKey.Special("pgdn", label = "PgDn", repeatable = true),
    TerminalBarKey.Symbol("/"),
    TerminalBarKey.Symbol("|"),
    TerminalBarKey.Symbol("-"),
    TerminalBarKey.Symbol("~"),
    TerminalBarKey.Paste,
    TerminalBarKey.Copy,
    TerminalBarKey.Clear,
)

private val KEY_HEIGHT = 30.dp
private val KEY_MIN_WIDTH = 38.dp
private const val REPEAT_DELAY_MS = 380L
private const val REPEAT_INTERVAL_MS = 55L

@Composable
private fun TerminalKeyBar(
    modifiers: TerminalModifiers,
    keyboardVisible: Boolean,
    onSpecial: (String) -> Unit,
    onSymbol: (String) -> Unit,
    onInterrupt: () -> Unit,
    onClear: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onOpenSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TERMINAL_BAR_KEYS.forEach { key ->
                when (key) {
                    is TerminalBarKey.Special -> KeyCap(
                        label = key.label,
                        icon = key.icon,
                        iconRotation = key.iconRotation,
                        contentDescription = key.id,
                        repeatable = key.repeatable,
                        onPress = { onSpecial(key.id) },
                    )
                    is TerminalBarKey.Symbol -> KeyCap(
                        label = key.text,
                        monospace = true,
                        contentDescription = key.text,
                        onPress = { onSymbol(key.text) },
                    )
                    TerminalBarKey.Ctrl -> KeyCap(
                        label = "Ctrl",
                        sticky = modifiers.ctrl,
                        contentDescription = "Ctrl",
                        onPress = modifiers::toggleCtrl,
                        onLongPress = modifiers::lockCtrl,
                    )
                    TerminalBarKey.Alt -> KeyCap(
                        label = "Alt",
                        sticky = modifiers.alt,
                        contentDescription = "Alt",
                        onPress = modifiers::toggleAlt,
                        onLongPress = modifiers::lockAlt,
                    )
                    TerminalBarKey.Interrupt -> KeyCap(
                        label = "^C",
                        monospace = true,
                        contentDescription = VaporI18n.localize("中断"),
                        onPress = onInterrupt,
                    )
                    TerminalBarKey.Paste -> KeyCap(
                        icon = Icons.Outlined.ContentPaste,
                        contentDescription = VaporI18n.localize("粘贴"),
                        onPress = onPaste,
                    )
                    TerminalBarKey.Copy -> KeyCap(
                        label = "复制",
                        contentDescription = VaporI18n.localize("复制"),
                        onPress = onCopy,
                    )
                    TerminalBarKey.Clear -> KeyCap(
                        label = "清屏",
                        contentDescription = VaporI18n.localize("清屏"),
                        onPress = onClear,
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .padding(horizontal = 2.dp)
                .size(width = 1.dp, height = 20.dp)
                .background(ConsoleHairline),
        )
        KeyCap(
            icon = if (keyboardVisible) Icons.Outlined.KeyboardHide else Icons.Outlined.Keyboard,
            contentDescription = VaporI18n.localize(if (keyboardVisible) "收起键盘" else "显示键盘"),
            subtle = true,
            onPress = onToggleKeyboard,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp),
        )
        // 终端设置：键盘条最右侧（右下角），打开字号 / 行高面板。
        KeyCap(
            icon = Icons.Outlined.Settings,
            contentDescription = VaporI18n.localize("终端设置"),
            subtle = true,
            onPress = onOpenSettings,
            modifier = Modifier.padding(end = 8.dp),
        )
    }
}

@Composable
private fun KeyCap(
    contentDescription: String,
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    icon: ImageVector? = null,
    iconRotation: Float = 0f,
    monospace: Boolean = false,
    sticky: StickyState = StickyState.OFF,
    subtle: Boolean = false,
    repeatable: Boolean = false,
    onLongPress: (() -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentOnPress by rememberUpdatedState(onPress)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    var pressed by remember { mutableStateOf(false) }

    val idle = if (subtle) Color.Transparent else ConsoleChipBg
    val background by animateColorAsState(
        targetValue = when {
            sticky == StickyState.LOCKED -> VaporColors.Primary
            sticky == StickyState.ONCE -> VaporColors.PrimaryTint
            pressed -> ConsolePressed
            else -> idle
        },
        label = "keyBackground",
    )
    val content = when (sticky) {
        StickyState.LOCKED -> VaporColors.OnPrimary
        StickyState.ONCE -> VaporColors.Primary
        StickyState.OFF -> if (subtle) VaporColors.Primary else ConsoleMuted
    }

    Box(
        modifier = modifier
            .height(KEY_HEIGHT)
            .widthIn(min = KEY_MIN_WIDTH)
            .clip(VaporCorners.Soft)
            .background(background)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .pointerInput(repeatable, onLongPress != null) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                        // 可连发键按下即发送，长按后按固定节奏重复；其余键在抬起时才触发，以便区分长按。
                        val repeater = if (repeatable) {
                            currentOnPress()
                            scope.launch {
                                delay(REPEAT_DELAY_MS)
                                while (true) {
                                    currentOnPress()
                                    delay(REPEAT_INTERVAL_MS)
                                }
                            }
                        } else {
                            null
                        }
                        tryAwaitRelease()
                        repeater?.cancel()
                        pressed = false
                    },
                    onTap = { if (!repeatable) currentOnPress() },
                    onLongPress = currentOnLongPress?.let { longPress ->
                        {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            longPress()
                        }
                    },
                )
            }
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            icon != null -> VaporIcon(
                imageVector = icon,
                contentDescription = null,
                tint = content,
                modifier = Modifier
                    .size(17.dp)
                    .rotate(iconRotation),
            )
            label != null -> VaporText(
                text = label,
                style = if (monospace) {
                    VaporType.Code.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium)
                } else {
                    VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium)
                },
                color = content,
                maxLines = 1,
            )
        }
    }
}

private fun readClipboardText(context: Context): String {
    val cm = runCatching { context.getSystemService(ClipboardManager::class.java) }.getOrNull() ?: return ""
    return runCatching {
        val clip = cm.primaryClip ?: return@runCatching ""
        if (clip.itemCount <= 0) return@runCatching ""
        clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
    }.getOrDefault("")
}
