// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ConversationScope
import com.pencilcore.vapor.core.IndependentToolBatch
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ToolExecutionMode
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** 一帧浏览器截图：附带页面元数据的文本说明 + JPEG base64（截图失败时为 null）。 */
data class BrowserScreenshot(
    val text: String,
    val imageBase64: String? = null,
    val mimeType: String = "image/jpeg",
)

/**
 * 内置浏览器驱动接口：由 app 层的工作台浏览器实现，[BrowserTools] 经由它实时操控页面。
 * 每一次调用都会在用户可见的浏览器面板里真实导航 / 点击 / 输入，并等待页面加载完成。
 *
 * 多标签：搜索 / 打开默认复用当前标签（newTab=true 新开）；模型同一轮并发发出的多条搜索会由 AgentLoop
 * 标记为独立并发批（[com.pencilcore.vapor.core.IndependentToolBatch]），此时每次导航都传 dedicatedTab=true，
 * 各开一个独立新标签并行加载。其余动作传 tabId 指定目标标签（模型通过结果里的标签编号或 [tabs] 拿到），
 * 不传则作用于当前标签。
 */
interface BrowserDriver {
    /** 当前是否有可用的浏览器会话。 */
    val available: Boolean

    /**
     * 在内置浏览器里搜索：打开搜索结果页，等加载完返回结果列表与正文。
     * newTab=true 时新开标签，否则复用当前标签；dedicatedTab=true（独立并发批）时占用独立新标签；
     * tabId 指定在某个已有标签里搜索。
     */
    suspend fun search(query: String, newTab: Boolean = false, tabId: Long? = null, dedicatedTab: Boolean = false): String

    /** 打开网址（也接受搜索词，按地址栏同样的规则归一化）。newTab / dedicatedTab / tabId 语义同 [search]。 */
    suspend fun open(target: String, newTab: Boolean = false, tabId: Long? = null, dedicatedTab: Boolean = false): String

    /** 读取目标标签的页面：标题、网址、结果列表与可见正文。 */
    suspend fun read(tabId: Long? = null): String

    /** 点击元素：按可见文字 / snapshot 返回的编号 / CSS 选择器（优先级 selector > index > text）。 */
    suspend fun click(target: String = "", index: Int? = null, selector: String? = null, tabId: Long? = null): String

    /** 向输入框输入文本，可选择提交；index 为 snapshot 返回的输入框编号（含 iframe 内输入框）。 */
    suspend fun type(text: String, into: String?, submit: Boolean, index: Int? = null, tabId: Long? = null): String

    /** 滚动页面：down / up / top / bottom。 */
    suspend fun scroll(direction: String, tabId: Long? = null): String

    /** 后退一页。 */
    suspend fun back(tabId: Long? = null): String

    /** 截取目标标签的当前视口画面（图片 + 元数据），供视觉模型看图。 */
    suspend fun screenshot(tabId: Long? = null): BrowserScreenshot

    /** 页面结构快照：标题 / 网址 / 滚动信息 + 带编号的可交互元素列表 + 标题大纲。delta=true 只返回与上次观察的变化。 */
    suspend fun snapshot(delta: Boolean = false, tabId: Long? = null): String

    /** 模拟手指滑动：direction = up / down / left / right（手指方向），distance 为视口比例（默认 0.55）。 */
    suspend fun swipe(direction: String, distance: Float?, durationMs: Int?, tabId: Long? = null): String

    /** 模拟拖拽：起点 / 终点为视口比例坐标 0..1（用于滑块、拖放、滚动条）。 */
    suspend fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Int?, tabId: Long? = null): String

    /** 模拟长按：目标可用 text / index / selector，或视口比例坐标 x / y；用于长按菜单、拖放手柄等。 */
    suspend fun longPress(target: String?, index: Int?, selector: String?, x: Float?, y: Float?, tabId: Long? = null): String

    /** 按视口比例坐标 (0..1) 轻点：真实触摸事件，可命中跨域 iframe 内部区域（如验证码复选框）。 */
    suspend fun tap(x: Float, y: Float, tabId: Long? = null): String

    /** 列出当前打开的标签页：编号、标题、网址、当前标签 / 智能体是否正在驱动。 */
    suspend fun tabs(): String
}

/**
 * 全局注册点：ChatViewModel 创建时把工作台浏览器注册进来，销毁时清空。
 *
 * 多会话可同时在后台运行，所以驱动按「会话」路由：[driverResolver] 给出指定会话自己的浏览器驱动；
 * 工具调用处通过协程上下文里的 [com.pencilcore.vapor.core.ConversationScope] 拿到当前会话 id，
 * 取不到时才退回 [driver]（按界面当前活跃会话路由的默认驱动）。
 */
object BuiltinBrowser {
    @Volatile
    var driver: BrowserDriver? = null

    /** 按会话 id 解析该会话专属的浏览器驱动；未设置时退回 [driver]。 */
    @Volatile
    var driverResolver: ((String) -> BrowserDriver?)? = null

    /** 当前协程所属会话的驱动；不在任何会话上下文里（或解析不到）时用默认驱动。 */
    internal suspend fun resolve(): BrowserDriver? {
        val sessionId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId
        val bound = sessionId?.let { driverResolver?.invoke(it) }
        return (bound ?: driver)?.takeIf { it.available }
    }

    /** 每个会话一份调用守卫：连续失败计数、重复快照计数。用于给模型熔断提示，防止对着错误页无限重试。 */
    internal class CallGuard {
        var failStreak: Int = 0
        var lastFailAction: String = ""
        var lastSnapHash: Int = 0
        var sameSnapStreak: Int = 0
    }

    private val guards = ConcurrentHashMap<String, CallGuard>()

    internal suspend fun guard(): CallGuard {
        val sessionId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId ?: "default"
        return guards.getOrPut(sessionId) { CallGuard() }
    }

    /** 兼容旧调用：清掉某个会话（或不传时全部）的守卫状态。 */
    internal fun resetGuard(sessionId: String? = null) {
        if (sessionId == null) guards.clear() else guards.remove(sessionId)
    }
}

/**
 * 内置浏览器工具：AI 直接驱动工作台里的真实 WebView —— 搜索、打开网址、读取正文、读取页面结构、
 * 截图、点击（文字 / 编号 / 选择器）、输入并提交、滚动、滑动、拖拽、长按、坐标点击、后退；
 * 每一步的实时状态都会显示在浏览器面板上。
 *
 * 合并为单个 `browser(action=...)` 工具：
 * - 工具表里只占 1 个名额（以前是 13 个独立工具），工具检索不再被同类工具挤满 top-k，schema 与说明更省 token；
 * - 标记为 [ToolExecutionMode.SEQUENTIAL]：同一轮里模型发出的多条 browser 调用默认严格按顺序逐条执行，
 *   所以可以在一次回复里连续写多步操作，减少往返轮次；
 * - 例外：同一轮里的多条 search / open 声明为 [AgentTool.independentBatch]（互相独立），AgentLoop 会让它们并发执行；
 *   并发批里每次搜索 / 打开都各占一个独立新标签（结果文本带「标签 #编号」），其余动作可用 `tab` 参数指定目标标签。
 *
 * 结果语义：以前任何返回字符串都是 Success（包括「未找到元素」「拒绝打开」「404」），模型看不到失败就会
 * 一直猜 URL / 重复点。现在按文本前缀识别语义失败并返回 isError，连续失败或重复快照还会附熔断提示。
 */
internal class BrowserTools(private val env: ToolEnv) {
    fun all(): List<DeviceTool> = listOf(browserTool())

    /**
     * 聊天模式专用：与 [browserTool] 同一套执行逻辑，但描述 / 参数说明更短、返回文本截断，
     * 每轮只下发这一个工具，尽量少占 token。
     */
    fun chatModeTool(): DeviceTool {
        val base = browserTool()
        val lean = AgentTool(
            name = base.tool.name,
            description = CHAT_MODE_BROWSER_DESCRIPTION,
            parameters = chatModeBrowserSchema(),
            label = base.tool.label,
            executionMode = base.tool.executionMode,
            pauseStaleExempt = base.tool.pauseStaleExempt,
            independentBatch = base.tool.independentBatch,
        ) { toolCallId, params, signal, onUpdate ->
            val result = base.tool.execute(toolCallId, params, signal, onUpdate)
            trimForChatMode(result)
        }
        return base.copy(tool = lean)
    }

    /** 精简版 schema：只保留聊天模式联网常用动作的参数（类型与原版一致，说明压到最短）。 */
    private fun chatModeBrowserSchema(): JsonObject = toolSchema(required = listOf("action")) {
        put("action", stringParam("search|open|read|snapshot|click|type|scroll|back|tap|tabs"))
        put("tab", intParam("target tab id from tabs or search/open result; default current"))
        put("query", stringParam("search keywords"))
        put("url", stringParam("open URL"))
        put("text", stringParam("click: target text; type: text to enter"))
        put("index", intParam("element / input index from snapshot"))
        put("selector", stringParam("CSS selector"))
        put("into", stringParam("type: input hint"))
        put("submit", boolParam("type: submit after typing, default true"))
        put("delta", boolParam("snapshot: changes only"))
        put("direction", stringParam("scroll: down|up|top|bottom"))
        put("x", numberParam("tap: viewport X ratio 0..1"))
        put("y", numberParam("tap: viewport Y ratio 0..1"))
    }

    /** 返回文本超过上限时截断（截图等其它内容块保持不变），避免单次页面结果吃掉大量上下文。 */
    private fun trimForChatMode(result: AgentToolResult<*>): AgentToolResult<Any?> {
        val trimmed = result.content.map { block ->
            if (block is TextContent && block.text.length > CHAT_MODE_RESULT_MAX_CHARS) {
                TextContent(
                    block.text.take(CHAT_MODE_RESULT_MAX_CHARS).trimEnd() +
                        "\n…（结果已精简，仅保留前 ${CHAT_MODE_RESULT_MAX_CHARS} 字）",
                )
            } else {
                block
            }
        }
        return AgentToolResult(
            content = trimmed,
            details = result.details,
            structuredContent = result.structuredContent,
            usage = result.usage,
            isError = result.isError,
            terminate = result.terminate,
        )
    }

    private fun browserTool(): DeviceTool = env.tool(
        name = "browser",
        label = "内置浏览器",
        description = "Operate the built-in browser panel visible to the user in real time on the main screen (prefer it when a page needs clicking, login, JS rendering or the real page content). " +
            "For tasks that clearly belong to a specific installed app (messages, orders, food delivery, navigation, videos/music, etc.), use that app via display/foreground first; use the browser for general web pages, when the user asks for the web, or after the app route failed. " +
            "action=search(query,new_tab?) | open(url,new_tab?) | read | snapshot(delta?) | screenshot | click(text|index|selector) | tap(x,y) | " +
            "type(text,into?,index?,submit?) | scroll(direction) | swipe(direction,distance?,duration_ms?) | " +
            "drag(from_x,from_y,to_x,to_y,duration_ms?) | longpress(text|index|selector|x,y) | back | tabs. " +
            "Call read / snapshot first to see the real page content and numbered interactive elements (including iframes; numbers are invalidated by navigation, reload or route changes — snapshot again); x/y are always 0..1 viewport ratios; " +
            "open/search use the current tab (new_tab=true opens a new tab); several search/open calls in the same turn run in parallel, each in a new tab — results include the tab id, and any action accepts tab=<id> to target one (tabs lists all tabs); other multiple calls run in order; type works on input/textarea and on contenteditable / role=textbox editable areas (index from snapshot works for both; click a custom editor first if it needs focus); on isError follow the hint to correct it instead of retrying unchanged.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("search|open|read|snapshot|screenshot|click|tap|type|scroll|swipe|drag|longpress|back|tabs"))
            put("tab", intParam("target tab id (from tabs or a search/open result); default current tab"))
            put("query", stringParam("search: search keywords"))
            put("url", stringParam("open: URL (treated as a search when not a URL)"))
            put("new_tab", boolParam("search/open: open in a new tab, default false (navigate in the current tab)"))
            put("text", stringParam("click/longpress: visible text of the target element; type: text to enter"))
            put("index", intParam("click/longpress/type: element or input index from snapshot"))
            put("selector", stringParam("click/longpress: CSS selector of the target element"))
            put("x", numberParam("tap/longpress: viewport ratio X (0..1, left edge 0)"))
            put("y", numberParam("tap/longpress: viewport ratio Y (0..1, top edge 0)"))
            put("into", stringParam("type: target input placeholder/name/aria-label/role keyword (input, textarea, contenteditable or role=textbox)"))
            put("submit", boolParam("type: submit after typing, default true"))
            put("delta", boolParam("snapshot: return only changes, default false returns everything"))
            put("direction", stringParam("scroll: down|up|top|bottom (default down); swipe: up|down|left|right finger direction (default up)"))
            put("distance", numberParam("swipe: swipe distance as a viewport ratio 0.1–0.95, default 0.55"))
            put("duration_ms", intParam("swipe/drag: gesture duration ms"))
            put("from_x", numberParam("drag: start X ratio 0..1"))
            put("from_y", numberParam("drag: start Y ratio 0..1"))
            put("to_x", numberParam("drag: end X ratio 0..1"))
            put("to_y", numberParam("drag: end Y ratio 0..1"))
        },
        capability = DeviceCapability.BUILTIN_BROWSER,
        group = "browser",
        exposure = ToolExposure.DIRECT,
        executionMode = ToolExecutionMode.SEQUENTIAL,
        // 同一轮里并发发出的多条搜索 / 打开互相独立（各开一个标签并行加载），允许 AgentLoop 把这一批并发执行；
        // 显式带 tab 参数（指定在某个已有标签里操作）或其余动作（read / snapshot / click / type…）仍按声明顺序串行。
        independentBatch = { args ->
            isNavigationAction(normalizeAction(args.stringArg("action"))) && args.longArg("tab") == null
        },
    ) { params ->
        val action = normalizeAction(params.stringArg("action"))
        if (action.isEmpty()) {
            return@tool errorResult(
                "缺少 action 参数：search / open / read / snapshot / screenshot / click / tap / type / scroll / swipe / drag / longpress / back / tabs",
            )
        }
        val driver = driverOrNull() ?: return@tool errorResult("内置浏览器尚未就绪")
        val tab = params.longArg("tab")?.takeIf { it > 0 }
        // 独立并发批（模型同一轮并发搜索 / 打开）：每次导航都分配独立新标签，真正并行加载、互不覆盖。
        val dedicated = currentCoroutineContext()[IndependentToolBatch] != null
        when (action) {
            "search" -> {
                val query = params.stringArg("query")?.trim().orEmpty()
                if (query.isEmpty()) return@tool errorResult("action=search 需要 query")
                val newTab = params.boolArg("new_tab") ?: false
                runBrowser(action) { driver.search(query, newTab, tab, dedicated) }
            }
            "open" -> {
                val url = params.stringArg("url")?.trim().orEmpty()
                // 兼容模型把搜索词写进 query 再调 open：driver.open() 本就把非 URL 当搜索处理。
                val target = url.ifEmpty { params.stringArg("query")?.trim().orEmpty() }
                if (target.isEmpty()) return@tool errorResult("action=open 需要 url（或 query）")
                val newTab = params.boolArg("new_tab") ?: false
                runBrowser(action) { driver.open(target, newTab, tab, dedicated) }
            }
            "tabs" -> runBrowser(action) { driver.tabs() }
            "read" -> runBrowser(action) { driver.read(tab) }
            "snapshot" -> {
                val delta = params.boolArg("delta") ?: false
                runBrowser(action) { driver.snapshot(delta, tab) }
            }
            "screenshot" -> {
                val shot = runBrowserShot { driver.screenshot(tab) }
                // 截图失败（没有画面 / 页面未就绪）时不再伪装成成功：返回错误文本并让模型改用 read / snapshot。
                if (shot.imageBase64.isNullOrBlank()) {
                    errorResult(shot.text)
                } else {
                    okResultWithImage(shot.text, shot.imageBase64, shot.mimeType)
                }
            }
            "click" -> {
                val text = params.stringArg("text")?.trim().orEmpty()
                val index = params.intArg("index")
                val selector = params.stringArg("selector")?.trim()?.takeIf { it.isNotEmpty() }
                if (text.isEmpty() && index == null && selector == null) {
                    return@tool errorResult("action=click 需要 text、index 或 selector 之一")
                }
                runBrowser(action) { driver.click(target = text, index = index, selector = selector, tabId = tab) }
            }
            "tap" -> {
                val x = params.doubleArg("x")
                val y = params.doubleArg("y")
                if (x == null || y == null) return@tool errorResult("action=tap 需要 x、y（视口比例坐标 0..1）")
                runBrowser(action) { driver.tap(x.toFloat(), y.toFloat(), tab) }
            }
            "type" -> {
                val text = params.stringArg("text")?.trim().orEmpty()
                if (text.isEmpty()) return@tool errorResult("action=type 需要 text")
                val into = params.stringArg("into")?.trim()?.takeIf { it.isNotEmpty() }
                val submit = params.boolArg("submit") ?: true
                val index = params.intArg("index")
                runBrowser(action) { driver.type(text, into, submit, index, tab) }
            }
            "scroll" -> {
                val direction = params.stringArg("direction")?.trim()?.lowercase().orEmpty().ifEmpty { "down" }
                if (direction !in setOf("down", "up", "top", "bottom")) {
                    return@tool errorResult("action=scroll 的 direction 只能是 down / up / top / bottom")
                }
                runBrowser(action) { driver.scroll(direction, tab) }
            }
            "swipe" -> {
                val direction = params.stringArg("direction")?.trim()?.lowercase().orEmpty().ifEmpty { "up" }
                if (direction !in setOf("up", "down", "left", "right")) {
                    return@tool errorResult("action=swipe 的 direction 只能是 up / down / left / right")
                }
                val distance = params.doubleArg("distance")?.toFloat()
                val duration = params.intArg("duration_ms")
                runBrowser(action) { driver.swipe(direction, distance, duration, tab) }
            }
            "drag" -> {
                val fx = params.doubleArg("from_x")
                val fy = params.doubleArg("from_y")
                val tx = params.doubleArg("to_x")
                val ty = params.doubleArg("to_y")
                if (fx == null || fy == null || tx == null || ty == null) {
                    return@tool errorResult("action=drag 需要 from_x、from_y、to_x、to_y")
                }
                val duration = params.intArg("duration_ms")
                runBrowser(action) { driver.drag(fx.toFloat(), fy.toFloat(), tx.toFloat(), ty.toFloat(), duration, tab) }
            }
            "longpress" -> {
                val text = params.stringArg("text")?.trim().orEmpty()
                val index = params.intArg("index")
                val selector = params.stringArg("selector")?.trim()?.takeIf { it.isNotEmpty() }
                val x = params.doubleArg("x")?.toFloat()
                val y = params.doubleArg("y")?.toFloat()
                runBrowser(action) { driver.longPress(text, index, selector, x, y, tab) }
            }
            "back" -> runBrowser(action) { driver.back(tab) }
            else -> errorResult(
                "不支持的 action=\"$action\"：可用 search / open / read / snapshot / screenshot / click / tap / type / scroll / swipe / drag / longpress / back / tabs",
            )
        }
    }

    /** 兼容旧工具名与常见写法：browser_search → search，long_press → longpress。 */
    private fun normalizeAction(raw: String?): String {
        val cleaned = raw?.trim()?.lowercase().orEmpty()
            .removePrefix("browser_")
            .replace("_", "")
            .replace("-", "")
        return when (cleaned) {
            "search", "open", "read", "snapshot", "screenshot", "click", "tap", "type", "scroll", "swipe", "drag", "longpress", "back", "tabs" -> cleaned
            "snap", "tree" -> "snapshot"
            "input", "enter" -> "type"
            "goback" -> "back"
            else -> cleaned
        }
    }

    private fun isNavigationAction(action: String): Boolean = action == "search" || action == "open"

    private suspend fun driverOrNull(): BrowserDriver? = BuiltinBrowser.resolve()

    /**
     * 执行一次浏览器动作并给结果定性：
     * - 文本命中 [BROWSER_FAILURE_PREFIXES] → 语义失败，返回 errorResult（isError=true），让模型与上层都能看到失败；
     * - 连续失败达到 [FAIL_STREAK_LIMIT] 次，或连续 [SNAP_STREAK_LIMIT] 次快照内容完全一致 → 追加熔断提示；
     * - 其余返回 okResult。
     */
    private suspend fun runBrowser(action: String, block: suspend () -> String): AgentToolResult<Any?> {
        return try {
            val text = block()
            val guard = BuiltinBrowser.guard()
            // 独立并发批里多条调用在各自线程同时回到这里，守卫计数必须在锁内更新。
            synchronized(guard) {
                if (isBrowserFailureText(text)) {
                    guard.failStreak++
                    guard.lastFailAction = action
                    // 失败动作同样不清零 sameSnapStreak：页面没有变化这一事实不因动作失败而改变。
                    val suffix = if (guard.failStreak >= FAIL_STREAK_LIMIT) {
                        val n = guard.failStreak
                        guard.failStreak = 0
                        "\n\n【熔断提示】$action 已连续失败 $n 次。停止猜测地址、路由或重复同样的调用：先用 browser(action=\"snapshot\") " +
                            "看当前页面真实存在的可点击元素与链接；仍然推进不了，就如实把卡住的位置和页面现状告诉用户。"
                    } else {
                        ""
                    }
                    errorResult(text + suffix)
                } else {
                    var out = text
                    if (action == "snapshot") {
                        // 快照正文（去掉每次都变的「观察 #N」首行）做哈希，连续多次一模一样说明页面没有任何进展。
                        val body = text.substringAfter('\n', text)
                        val h = body.hashCode()
                        guard.sameSnapStreak = if (guard.sameSnapStreak > 0 && h == guard.lastSnapHash) {
                            guard.sameSnapStreak + 1
                        } else {
                            1
                        }
                        guard.lastSnapHash = h
                        if (guard.sameSnapStreak >= SNAP_STREAK_LIMIT) {
                            val n = guard.sameSnapStreak
                            out = text + "\n\n【提示】页面内容与上一次快照完全一致（已连续 $n 次）。" +
                                "如果之前的点击 / 跳转没有生效，请换一种方式（用 snapshot 里的真实 index 点击、滚动后重看，或直接向用户说明）；" +
                                "在页面恢复变化之前不要重复同样的操作组合。"
                        }
                    } else {
                        guard.failStreak = 0
                        // 不再清零 sameSnapStreak：快照之间夹着 type / click / tap 时，页面若毫无变化，
                        // 下一次 snapshot 仍应累计「同一份快照」的次数；否则「snapshot → 输入 → snapshot」的原地循环每步都会把计数清零。
                    }
                    okResult(out)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorResult("浏览器操作失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun runBrowserShot(block: suspend () -> BrowserScreenshot): BrowserScreenshot = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        BrowserScreenshot("浏览器截图失败：${e.message ?: e.javaClass.simpleName}")
    }

    private companion object {
        /** 聊天模式精简版 browser 的工具说明（比完整版短得多，省每轮随工具表下发的 token）。 */
        const val CHAT_MODE_BROWSER_DESCRIPTION =
            "Operate the built-in browser panel shown on the right. " +
                "action=search(query) | open(url) | read | snapshot(delta?) | click(text|index|selector) | " +
                "type(text,into?|index?,submit?) | scroll(direction) | back | tap(x,y) | tabs. " +
                "Call read or snapshot first to see the real page; index numbers come from snapshot; x/y are 0..1 viewport ratios. " +
                "Several search/open calls in one turn run in parallel in new tabs — pass tab=<id> (from tabs or results) to target one. " +
                "Results are trimmed to keep tokens low."

        /** 聊天模式单次浏览器结果保留的最大字符数（超出截断并附提示）。 */
        const val CHAT_MODE_RESULT_MAX_CHARS = 2800

        /** 连续语义失败达到该次数后追加熔断提示。 */
        const val FAIL_STREAK_LIMIT = 3

        /** 连续完全相同的快照达到该次数后追加提示。 */
        const val SNAP_STREAK_LIMIT = 3

        /** 语义失败文本前缀：这些返回不是异常，但代表动作没有达成。 */
        val BROWSER_FAILURE_PREFIXES = listOf(
            "未找到", "编号 #", "点击失败", "拒绝打开", "浏览器操作失败", "浏览器截图失败", "内置浏览器",
            "页面结构读取失败", "页面尚未就绪", "无法滚动页面", "已经是第一个页面",
            "点击目标为空", "网址为空", "搜索词为空", "输入文本为空", "页面上没有找到可输入的输入框",
            "iframe 内元素", "在 iframe 内找到了", "没有可用标签页", "找不到标签",
            // 观察引用失效 / 尚未观察（checkRef 的三种提示）
            "尚未观察当前页面", "页面已变更或重新加载", "页面路由已变化",
        )

        fun isBrowserFailureText(text: String): Boolean {
            val t = text.trimStart()
            return BROWSER_FAILURE_PREFIXES.any { t.startsWith(it) }
        }
    }
}