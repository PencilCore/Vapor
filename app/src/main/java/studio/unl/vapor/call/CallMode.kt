// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.call

import android.app.Application
import android.graphics.Color as AndroidColor
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pencilcore.vapor.android.VaporAccessibilityService
import com.pencilcore.vapor.android.display.VirtualDisplaySettings
import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.Agent
import com.pencilcore.vapor.core.AgentEvent
import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.TextContent
import studio.unl.vapor.voice.BargeInDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.overlay.ForegroundBallHost
import studio.unl.vapor.overlay.OverlayLifecycleOwner
import studio.unl.vapor.ui.theme.VaporTheme

/**
 * 实时语音操控模式（悬浮胶囊式，独立模式，不是会话）：
 * - 新建页右上角电话按钮进入；不换页、不盖住当前画面，也不新建/写入任何聊天会话或气泡。
 *   底部平时缩成「小声波 + 一行字幕」小条（除这一小块外全部穿透），点一下才展开成完整胶囊
 *   （状态/计时 + 标注 / 静音 / 打断 / 退出），点其他任意位置又缩回去；人在 Vapor 里由进程内 Dock
 *   （[CallModeDockHost]）绘制，切到别的 App 时由同款 TYPE_ACCESSIBILITY_OVERLAY 系统悬浮窗胶囊接管；
 * - 直接读屏点击（进入即默认开启标注）：说「17 / 17 号 / 点 17 号」→ 立刻重抓界面树后按编号点；
 *   说「点击地图应用 / 点设置」→ 立刻重抓界面树按 alt/contentDescription、text 关键词匹配后点；
 * - 其余的话走独立实时 Agent：只为这个模式创建的 Agent，只下发前台屏幕工具（foreground），
 *   模型实时思考（思考流直接显示在小条/转写条上）→ 调 foreground(action="ui") 读当前屏 →
 *   直接点/滑/输 → 看动作后界面树继续 → 一句短话通过 TTS 播报（半双工：思考/播报期间不收音）；
 * - 麦克风由 CallForegroundService 顶着（普通 foreground 服务），切到别的 App 后仍全实时监听；
 *   模式进行中把前台屏幕工具的动作节奏压到最短档，退出即恢复。
 */
object CallMode {
    /** 语音模式调参：VAD 阈值 0.38（0.5/0.6 对轻声和远场漏检明显，实测小声经常不触发）。 */
    private const val VOICE_VAD_THRESHOLD = 0.38f
    /**
     * 说完后连续静音多久自动收尾：300ms 会把句中停顿截断成半句（「这个商品现在的」），
     * 定稿又只拿到前半句，听起来就是识别不准/没反应。650ms 又拖尾太慢，折中到 500ms：
     * 够等尾音，句尾空等少 150ms。
     */
    private const val VOICE_AUTO_STOP_SILENCE_MS = 500L
    /** 主循环空转节拍：越短越灵敏（原来 120ms/100ms）。 */
    private const val LOOP_TICK_MS = 60L
    /** L2 屏幕线：随下一句交给模型的界面树最多带多少字（太长会拖慢首轮 prefill，不够模型可再调 ui）。 */
    private const val PREFETCH_TREE_MAX_CHARS = 4500
    /** L2 预取快照有效期：超过就让模型按需自己 ui 重抓，避免拿旧页面坐标。 */
    private const val PREFETCH_TREE_TTL_MS = 3500L

    var active by mutableStateOf(false)
        private set
    /** 用户当前这句的实时字幕（录音中逐字刷新，定稿后短暂保留）。 */
    var caption by mutableStateOf("")
        private set
    /** 实时语音 Agent 正在思考 / 调工具。 */
    var agentRunning by mutableStateOf(false)
        private set
    /** 模型的实时思考流（reasoning 的尾巴，思考中逐字刷新）。 */
    var thought by mutableStateOf("")
        private set
    /** 当前下发 / 执行完的前台屏幕工具行（如「下发前台工具：点击文字「设置」」）。 */
    var toolLine by mutableStateOf("")
        private set
    /** 最近一次回复的正文（最终口头答复 / 播报字幕）。 */
    var assistantLine by mutableStateOf("")
        private set
    /** 指令反馈 / 状态提示（如「已点 3 号」）。 */
    var hint by mutableStateOf("")
        private set
    var muted by mutableStateOf(false)
        private set
    var labelsOn by mutableStateOf(false)
        private set
    var clickableLabels by mutableStateOf(false)
        private set
    var startedAt by mutableStateOf(0L)
        private set
    /** 底部小条是否已展开成完整胶囊；false = 小声波 + 一行字幕的小条（其余区域穿透）。 */
    var capsuleExpanded by mutableStateOf(false)
        private set

    private var app: Application? = null
    private var vm: ChatViewModel? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loopJob: Job? = null
    private var capture = ""

    // ---- 播报期间「开口打断」（barge-in）状态 ----
    // TTS 启动占位：speak() 的 speaking 状态是异步挂的（postMain），主线程一忙 runLoop 会抢在它之前开新一轮监听、录到 TTS 回声。
    // ttsGuard=true 表示「刚提交了播报，先别收音」；看到 speaking=true → ttsSawSpeaking=true；speaking 变回 false 才算播完。
    @Volatile
    private var ttsGuard = false

    @Volatile
    private var ttsSawSpeaking = false

    @Volatile
    private var ttsGuardAt = 0L

    /** 开口打断检测器是否已为该次播报启动。 */
    @Volatile
    private var bargeInArmed = false

    /** 本次播报是否被用户开口打断（用于播报结束后不再记「自然结束」）。 */
    @Volatile
    private var bargeInTriggered = false
    /** 本次打断检测是在哪个阶段启动的：「播报」= 掐掉 TTS；「思考」= 打断模型思考 / 前台工具执行。 */
    @Volatile
    private var bargeInMode = "播报"

    /** 本轮实时 Agent 的编号：打断时 +1，旧的 runVoiceAgent 回来发现编号变了就不再播报 / 不再动界面。 */
    @Volatile
    private var agentRound = 0L

    private var loggedFirstCaption = false
    private var agentStartedAt = 0L
    private var agentFirstThoughtLogged = false
    private var agentFirstTextLogged = false
    private var agentToolStartedAt = 0L
    private var lastRoundEndAt = 0L

    /** 这个模式专属的独立 Agent（不是会话，不进 conversations / agents，退出即丢弃）。 */
    private var voiceAgent: Agent? = null

    /** L2 屏幕线：静音尾预取的界面树，下一轮随用户话一起交给模型，省掉首轮 ui 往返。 */
    @Volatile
    private var prefetchedTree: String? = null

    @Volatile
    private var prefetchedTreeAt = 0L
    @Volatile
    private var prefetching = false
    @Volatile
    private var prefetchJob: Job? = null

    private var capsuleView: ComposeView? = null
    private var capsuleOwner: OverlayLifecycleOwner? = null
    private var capsuleParams: WindowManager.LayoutParams? = null
    private var capsuleAttached = false
    private var observerInstalled = false

    fun install(app: Application) {
        if (this.app != null) return
        this.app = app
        AccessibilityLabelOverlay.install(app)
        // 标注刷新耗时 → 时间线日志（TREE 行）：只记有变化或明显偏慢的刷新，避免 350ms 一次刷屏。
        AccessibilityLabelOverlay.onRefreshTiming = { costMs, count, pkg, changed ->
            if (active && (changed || costMs > 120L)) {
                CallModeLog.log("TREE", "界面树快照 ${costMs}ms：${count} 个可标节点 @${pkg.ifBlank { "?" }}${if (changed) "（有变化）" else "（未变）"}")
            }
        }
        // 界面树慢在哪：取根（windows / window.root 跨进程）vs 遍历映射（节点属性逐个 binder 读），记明细。
        VaporAccessibilityService.overlayCaptureDebug = { line -> if (active) CallModeLog.log("TREE", line) }
        // 模式进行中：前台屏幕工具的动作节奏压到最短档（与加速模式同款），退出自动恢复。
        VirtualDisplaySettings.voiceControlFastPacing = { active }
        if (!observerInstalled) {
            observerInstalled = true
            scope.launch {
                ForegroundBallHost.vaporUiForegroundFlow.collect { foreground ->
                    // 离开 Vapor 交给系统胶囊时从小条开始，别一出来就展开挡住别的 App。
                    if (!foreground) capsuleExpanded = false
                    syncCapsule()
                }
            }
            scope.launch {
                snapshotFlow { capsuleExpanded }.collect { applyCapsuleWindowMode() }
            }
        }
    }

    fun expand() {
        if (active && !capsuleExpanded) capsuleExpanded = true
    }

    fun collapse() {
        if (capsuleExpanded) capsuleExpanded = false
    }

    fun toggleExpanded() {
        capsuleExpanded = !capsuleExpanded
    }

    fun start(viewModel: ChatViewModel) {
        if (active) return
        vm = viewModel
        CallCapsuleHolder.viewModel = viewModel
        capture = ""
        caption = ""
        hint = ""
        assistantLine = ""
        thought = ""
        toolLine = ""
        agentRunning = false
        agentRound++
        voiceAgent?.abort()
        voiceAgent = null
        ttsGuard = false
        ttsSawSpeaking = false
        bargeInArmed = false
        bargeInTriggered = false
        bargeInMode = "播报"
        BargeInDetector.stop()
        muted = false
        capsuleExpanded = false
        // 进入即进入“直接读屏点击”状态：默认打开无障碍标注（只看模式），切到别的 App 就能看到编号点。
        labelsOn = true
        clickableLabels = false
        startedAt = System.currentTimeMillis()
        // 时间线日志：清空并写头（模型 / 调参 / 开关），之后每一项都带「进入模式后的相对毫秒」。
        val activeProvider = viewModel.settings.activeProvider
        val activeModel = viewModel.settings.activeModel
        CallModeLog.reset(
            "模型=${activeProvider?.name ?: "-"} / ${activeModel?.title ?: "未配置"}（${activeModel?.modelId ?: "-"}）；" +
                "VAD 阈值=$VOICE_VAD_THRESHOLD（默认 0.6）；静音收尾=${VOICE_AUTO_STOP_SILENCE_MS}ms（默认 1800ms）；" +
                "标注=开（只看）；前台工具节奏=最快速档（语音模式跳过读屏截图附图）；主循环节拍=${LOOP_TICK_MS}ms；" +
                "流式字幕 + 整句定稿（不做按句覆盖/模糊纠错）",
        )
        // 标注要即时刷新：语音模式只靠轻量读树（窗口事件 + 350ms 轮询，映射在后台线程），
        // **不**再持完整无障碍订阅（holdRich）：完整订阅会订阅 WINDOW_CONTENT_CHANGED 等高频事件、
        // 节点树暴涨，内容类富界面应用会把主线程堵 3~5 秒，字幕/界面树/工具全被拖慢。
        // 语音识别各阶段（VAD 首检、静音收尾、转写定稿等）进同一条时间线。
        viewModel.voice.trace = { line -> if (active) CallModeLog.log("ASR", line) }
        // L1：VoiceController 在静音确认窗口里触发 onSilenceTail（预定稿也同时启动）；
        // 这里接住回调，并发启动 L2 屏幕线预取当前界面树，定稿后随用户话一起交给模型。
        viewModel.voice.onSilenceTail = {
            if (active) {
                prefetchJob = scope.launch { prefetchScreenForNextUtterance() }
            }
        }
        lastRoundEndAt = 0L
        // 预热流式识别引擎 + 整句定稿引擎：避免第一句开口才冷加载 2 秒。
        runCatching { viewModel.voice.prewarmListening() }
        AccessibilityLabelOverlay.applyClickable(false)
        AccessibilityLabelOverlay.applyVerbose(false)
        AccessibilityLabelOverlay.show()
        AccessibilityLabelOverlay.snapshot.value = AccessibilityLabelOverlay.OverlaySnapshot()
        active = true
        syncCapsule()
        startCallService()
        loopJob?.cancel()
        loopJob = scope.launch { runLoop(viewModel) }
    }

    fun end() {
        if (!active) return
        active = false
        CallModeLog.log("MODE", "退出实时语音操控模式（共运行 ${CallModeLog.elapsedMs()}ms）")
        loopJob?.cancel()
        loopJob = null
        agentRound++
        voiceAgent?.abort()
        voiceAgent = null
        agentRunning = false
        val v = vm
        if (v != null) {
            v.voice.trace = null
            v.voice.onSilenceTail = null
            runCatching { v.voice.cancelListening() }
            runCatching { v.voice.stopSpeaking() }
        }
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchedTree = null
        prefetchedTreeAt = 0L
        prefetching = false
        CallCapsuleHolder.viewModel = null
        caption = ""
        hint = ""
        assistantLine = ""
        thought = ""
        toolLine = ""
        muted = false
        capsuleExpanded = false
        labelsOn = false
        clickableLabels = false
        AccessibilityLabelOverlay.hide()
        AccessibilityLabelOverlay.applyClickable(false)
        AccessibilityLabelOverlay.applyVerbose(false)
        AccessibilityLabelOverlay.snapshot.value = AccessibilityLabelOverlay.OverlaySnapshot()
        detachCapsule()
        stopCallService()
        stopBargeIn()
        VaporAccessibilityService.overlayCaptureDebug = null
        AccessibilityLabelOverlay.setPollingPaused(false)
    }

    /**
     * 导出本次模式的时间线日志：写一份到「下载/Vapor/Vapor-voice-control-时间戳.log」，
     * 并在 cache 留一份、调起系统分享面板（可选发给别人 / 另一个对话）。
     */
    fun exportLog() {
        val ctx = app ?: return
        val wasActive = active
        scope.launch {
            if (wasActive) CallModeLog.log("MODE", "用户点了「导出日志」")
            val result = withContext(Dispatchers.IO) { runCatching { CallModeLog.export(ctx) }.getOrNull() }
            if (result == null) {
                hint = "日志导出失败（没写到下载目录）"
                return@launch
            }
            val (location, file) = result
            hint = "日志已导出：$location"
            val shared = CallModeLog.share(ctx, file)
            if (!shared) hint = "日志已导出：$location（调不起分享面板，可去下载目录取）"
        }
    }

    private fun startCallService() {
        val ctx = app ?: return
        CallForegroundService.stoppingForCall = false
        runCatching {
            val intent = android.content.Intent(ctx, CallForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(intent) else ctx.startService(intent)
        }
    }

    private fun stopCallService() {
        val ctx = app ?: return
        CallForegroundService.stoppingForCall = true
        runCatching { ctx.stopService(android.content.Intent(ctx, CallForegroundService::class.java)) }
    }

    fun toggleMute() {
        if (!active) return
        val v = vm ?: return
        muted = !muted
        if (muted) {
            ttsGuard = false
            ttsSawSpeaking = false
            bargeInArmed = false
            BargeInDetector.stop()
            voiceAgent?.abort()
            runCatching { v.voice.cancelListening() }
            runCatching { v.voice.stopSpeaking() }
            caption = ""
            thought = ""
            toolLine = ""
            hint = "已静音"
        } else {
            hint = "已取消静音"
        }
    }

    /** 中间主按钮：播报/思考中 = 打断；录音中 = 立刻收尾定稿；空闲 = 无操作。 */
    fun primaryAction() {
        if (!active) return
        val v = vm ?: return
        val voice = v.voice
        when {
            voice.speaking || voice.liveSpeaking || agentRunning -> interrupt()
            voice.recording -> runCatching { voice.stopListening() }
            voice.transcribing || voice.correcting -> Unit
            else -> hint = "正在听…"
        }
    }

    /** 打断当前播报 / 当前实时思考轮，立刻回到监听。 */
    fun interrupt() {
        if (!active) return
        val v = vm ?: return
        ttsGuard = false
        ttsSawSpeaking = false
        bargeInArmed = false
        agentRound++
        BargeInDetector.stop()
        runCatching { voiceAgent?.abort() }
        runCatching { v.voice.stopSpeaking() }
        agentRunning = false
        caption = ""
        thought = ""
        toolLine = ""
        assistantLine = ""
        hint = "已打断"
    }

    fun setLabels(on: Boolean) {
        if (!active) {
            labelsOn = false
            AccessibilityLabelOverlay.hide()
            return
        }
        labelsOn = on
        if (on) {
            AccessibilityLabelOverlay.show()
            hint = "标注已开：切到其他 App 时显示无障碍标注"
        } else {
            AccessibilityLabelOverlay.hide()
            AccessibilityLabelOverlay.applyClickable(false)
            clickableLabels = false
            hint = "标注已关"
        }
    }

    fun toggleLabels() = setLabels(!labelsOn)

    fun applyClickableLabels(value: Boolean) {
        clickableLabels = value
        AccessibilityLabelOverlay.applyClickable(value)
        hint = if (value) "标注：可点模式（点标注牌直接点控件）" else "标注：只看模式（触摸穿透）"
    }

    fun toggleClickableLabels() = applyClickableLabels(!clickableLabels)

    /** 标注详情条的「让模型点」：作为一句语音指令走同一条去处（编号 / 关键词 / 实时 Agent）。 */
    fun sendCommandText(text: String) {
        val t = text.trim()
        if (t.isEmpty() || !active) return
        AccessibilityLabelOverlay.dismissSelected()
        submitUtterance(t)
    }

    fun submitUtterance(raw: String) {
        val text = raw.trim().trimEnd('。', '.', '！', '!', '？', '?', '，', ',')
        if (text.isEmpty()) return
        scope.launch { handleUtterance(text) }
    }

    /**
     * 一句话的完整去处：
     * 1) 编号 / 关键词点按 → 立刻重抓界面树（读屏）后直接注入无障碍点击；
     * 2) 标注开关等本地命令 → 本地消化；
     * 3) 其余 → 这个模式专属的独立实时 Agent（只挂前台屏幕工具，不写会话）。
     */
    private suspend fun handleUtterance(text: String) {
        val routeAt = System.currentTimeMillis()
        val num = parseTapNumberCommand(text)
        if (num != null) {
            caption = text
            CallModeLog.log("CMD", "路由：编号点击 $num")
            tapFreshNumber(num)
            caption = ""
            return
        }
        if (handleLocalCommand(text)) {
            CallModeLog.log("CMD", "路由：本地命令，耗时 ${System.currentTimeMillis() - routeAt}ms")
            caption = ""
            return
        }
        val target = parseTapKeywordCommand(text)
        if (target != null) {
            caption = text
            CallModeLog.log("CMD", "路由：关键词点击「$target」")
            if (tapFreshKeyword(target)) {
                caption = ""
                return
            }
            CallModeLog.log("CMD", "关键词「$target」未命中，放行给实时 Agent（耗时 ${System.currentTimeMillis() - routeAt}ms）")
        } else {
            CallModeLog.log("CMD", "路由：交给实时 Agent")
        }
        val v = vm ?: return
        runVoiceAgent(v, text)
    }

    /** 「17 / 17 号 / 点 17 号」：先重抓当前界面树，再按编号直接点。 */
    private suspend fun tapFreshNumber(number: Int): Boolean {
        if (!VaporAccessibilityService.isConnected()) {
            hint = "无障碍服务未连接，没法读屏点击"
            CallModeLog.log("TAP", "按编号 $number 失败：无障碍服务未连接")
            return false
        }
        val treeAt = System.currentTimeMillis()
        AccessibilityLabelOverlay.refreshNow()
        val treeMs = System.currentTimeMillis() - treeAt
        val item = AccessibilityLabelOverlay.findNodeByNumber(number)
        val count = AccessibilityLabelOverlay.snapshot.value.nodes.size
        CallModeLog.log("TAP", "按编号 $number：重抓界面树 ${treeMs}ms，共 $count 个标注，命中=${item?.title?.take(12) ?: "无"}")
        if (item == null) {
            hint = if (count > 0) "没找到 $number 号（当前 $count 个标注）" else "没读到可点的节点（读屏为空）"
            return false
        }
        val tapAt = System.currentTimeMillis()
        AccessibilityLabelOverlay.tapNode(item) { result ->
            hint = if (result.contains("失败")) result else "已点 #${item.number} ${item.title.take(12)}"
            CallModeLog.log("TAP", "点击 #${item.number}「${item.title.take(12)}」结果=$result（注入耗时 ${System.currentTimeMillis() - tapAt}ms，指令→结果 ${System.currentTimeMillis() - treeAt}ms）")
        }
        return true
    }

    /** 「点击地图应用 / 点设置」：先重抓当前界面树，再按 alt / text 关键词匹配并直接点。 */
    private suspend fun tapFreshKeyword(keyword: String): Boolean {
        if (!VaporAccessibilityService.isConnected()) {
            hint = "无障碍服务未连接，没法读屏点击"
            CallModeLog.log("TAP", "关键词「$keyword」失败：无障碍服务未连接")
            return false
        }
        val treeAt = System.currentTimeMillis()
        AccessibilityLabelOverlay.refreshNow()
        val treeMs = System.currentTimeMillis() - treeAt
        val item = AccessibilityLabelOverlay.findNodeByKeyword(keyword)
        val count = AccessibilityLabelOverlay.snapshot.value.nodes.size
        CallModeLog.log("TAP", "按关键词「$keyword」：重抓界面树 ${treeMs}ms，共 $count 个标注，命中=${item?.title?.take(12) ?: "无"}")
        if (item == null) {
            hint = "没找到「${keyword.take(12)}」"
            return false
        }
        val tapAt = System.currentTimeMillis()
        AccessibilityLabelOverlay.tapNode(item) { result ->
            hint = if (result.contains("失败")) result else "已点 #${item.number} ${item.title.take(12)}"
            CallModeLog.log("TAP", "点击 #${item.number}「${item.title.take(12)}」结果=$result（注入耗时 ${System.currentTimeMillis() - tapAt}ms，指令→结果 ${System.currentTimeMillis() - treeAt}ms）")
        }
        return true
    }

    /** 标注开关等本地命令；返回 true 表示这句话已被本地消化，不进模型。 */
    private fun handleLocalCommand(text: String): Boolean {
        when (text) {
            "打开标注", "开启标注", "显示标注", "打开无障碍标注", "开启无障碍标注" -> {
                setLabels(true); return true
            }
            "关闭标注", "关掉标注", "隐藏标注", "关闭无障碍标注" -> {
                setLabels(false); return true
            }
            "可点模式", "打开可点", "允许点击", "标注可点" -> {
                applyClickableLabels(true); return true
            }
            "只看模式", "只看不点", "关闭可点", "标注只看" -> {
                applyClickableLabels(false); return true
            }
            "标注详细", "详细标注", "标注更多" -> {
                AccessibilityLabelOverlay.applyVerbose(true); hint = "标注：详细（含文字节点）"; return true
            }
            "标注精简", "精简标注" -> {
                AccessibilityLabelOverlay.applyVerbose(false); hint = "标注：仅可交互节点"; return true
            }
            "刷新标注", "读屏", "刷新屏幕" -> {
                scope.launch {
                    AccessibilityLabelOverlay.refreshNow()
                    hint = "已读屏：${AccessibilityLabelOverlay.snapshot.value.nodes.size} 个标注"
                }
                return true
            }
        }
        return false
    }

    /**
     * L2 屏幕线：在静音确认窗口里预取一次当前主屏界面树，下一句随用户消息一起交给模型。
     * 只调用 foreground(ui) 读屏，不执行任何动作；失败或过期就退回由模型自己调 ui。
     */
    private suspend fun prefetchScreenForNextUtterance() {
        if (!active || prefetching) return
        prefetching = true
        try {
            val v = vm ?: return
            val tool = v.voiceControlForegroundTool() ?: return
            val at = System.currentTimeMillis()
            prefetchedTree = null
            prefetchedTreeAt = 0L
            val result = runCatching {
                tool.execute("prefetch-voice-${System.nanoTime()}", buildJsonObject { put("action", "ui") }, null, null)
            }.getOrNull()
            if (result == null) {
                CallModeLog.log("TREE", "L2 预取界面树失败（异常），回退由模型自己 ui")
                return
            }
            val text = result.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }.trim()
            if (!result.isError && text.isNotEmpty()) {
                prefetchedTree = text.take(PREFETCH_TREE_MAX_CHARS)
                prefetchedTreeAt = System.currentTimeMillis()
                CallModeLog.log(
                    "TREE",
                    "L2 预取界面树 ${prefetchedTreeAt - at}ms（原文 ${text.length} 字，随下一句带给模型 ${prefetchedTree?.length ?: 0} 字）",
                )
            } else {
                CallModeLog.log("TREE", "L2 预取界面树失败（${System.currentTimeMillis() - at}ms）：${firstLine(result).take(40)}")
            }
        } finally {
            prefetching = false
        }
    }

    /** 取预取的界面树；预取还在跑时最多再等 [maxWaitMs]，不为了快照把整轮拖死。 */
    private suspend fun awaitPrefetchedTree(maxWaitMs: Long = 450L): String? {
        prefetchedTree?.takeIf { System.currentTimeMillis() - prefetchedTreeAt <= PREFETCH_TREE_TTL_MS }?.let { return it }
        val job = prefetchJob
        if (job != null && job.isActive) {
            withTimeoutOrNull(maxWaitMs) { job.join() }
            return prefetchedTree?.takeIf { System.currentTimeMillis() - prefetchedTreeAt <= PREFETCH_TREE_TTL_MS }
        }
        return null
    }

    // ---- 实时语音 Agent（独立模式：只挂 foreground 工具，实时思考，不进会话） ----

    private suspend fun ensureVoiceAgent(v: ChatViewModel, tool: AgentTool): Agent {
        voiceAgent?.let { return it }
        val created = v.createVoiceControlAgent(VOICE_CONTROL_SYSTEM_PROMPT, listOf(tool))
        // 已被打断 / 中止的那一轮，信号是 aborted：它后续迟到的事件（思考流、工具回执）一律丢掉，不能回流到界面或新一轮。
        created.subscribe { event, signal -> if (!signal.isAborted) onVoiceAgentEvent(event) }
        voiceAgent = created
        return created
    }

    /**
     * 一句话交给独立实时 Agent：模型实时思考（reasoning 流写进 thought）、
     * 自己下发前台屏幕工具（foreground：ui / click_text / tap / swipe / text / back / open_app…），
     * 工具结果（含动作后界面树）自动回流给模型继续，最后一句短话 TTS 播报。
     */
    private suspend fun runVoiceAgent(v: ChatViewModel, text: String) {
        if (!v.voiceControlModelReady()) {
            hint = "没配置模型 / API Key，没法实时思考"
            return
        }
        val tool = v.voiceControlForegroundTool()
        if (tool == null) {
            hint = "前台屏幕工具不可用"
            return
        }
        caption = ""
        hint = ""
        thought = ""
        toolLine = ""
        assistantLine = ""
        AccessibilityLabelOverlay.dismissSelected()
        val agent = ensureVoiceAgent(v, tool)
        // 上一轮被打断后可能还在收尾：先中止并等它彻底空闲，否则 prompt 会抛 "Agent is already processing"。
        if (agent.signal != null) {
            CallModeLog.log("AGENT", "上一轮还在收尾，先中止再提交新指令")
            runCatching { agent.abort() }
            runCatching { withTimeoutOrNull(600) { agent.waitForIdle() } }
        }
        val round = ++agentRound
        agentStartedAt = System.currentTimeMillis()
        agentFirstThoughtLogged = false
        agentFirstTextLogged = false
        agentToolStartedAt = 0L
        CallModeLog.log("AGENT", "提交实时 Agent：$text")
        val prefetched = awaitPrefetchedTree()
        CallModeLog.log(
            "AGENT",
            if (prefetched != null) "使用 L2 预取界面树（${prefetched.length} 字）随用户话交给模型" else "无可用预取界面树，模型可自行 ui",
        )
        agentRunning = true
        var failure: Throwable? = null
        try {
            agent.prompt(buildVoiceControlUserMessage(text, prefetched))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failure = e
        } finally {
            // 只有最新一轮才有权把「思考中」状态关掉：旧轮被中止后迟到的 finally 不能把新一轮的思考状态抹掉。
            if (round == agentRound) agentRunning = false
        }
        val agentMs = System.currentTimeMillis() - agentStartedAt
        CallModeLog.log("AGENT", "本轮 prompt 结束 总耗时 ${agentMs}ms，正文=「${assistantLine.trim().take(60)}」，失败=${failure?.message ?: "-"}")
        // 这一轮已经被打断（用户开口 / 点了打断 / 退出模式）：结果作废，绝不接着播报或改界面。
        if (round != agentRound) {
            CallModeLog.log("AGENT", "本轮已被打断，丢弃结果不播报")
            return
        }
        if (!active || muted) return
        val reply = assistantLine.trim()
        if (reply.isNotEmpty()) {
            // 电话模式不播报 TTS：把合成/播放占用的 CPU 和音频通道省下来，只把正文显示在胶囊字幕上，
            // 主循环下一拍直接回到监听（半双工，无需播报占位与播报打断检测）。
            thought = ""
            toolLine = ""
            assistantLine = reply
            hint = "已执行"
            ttsGuard = false
            ttsSawSpeaking = false
            bargeInTriggered = false
            CallModeLog.log("TTS", "电话模式不播报，仅显示正文（距提交 ${System.currentTimeMillis() - agentStartedAt}ms）：${reply.take(60)}")
            return
        }
        val last = agent.state.messages.filterIsInstance<AssistantMessage>().lastOrNull()
        val err = failure?.message?.takeIf { it.isNotBlank() }
            ?: last?.takeIf { it.stopReason == StopReason.ERROR || it.stopReason == StopReason.ABORTED }?.errorMessage?.takeIf { it.isNotBlank() }
            ?: agent.state.errorMessage?.takeIf { it.isNotBlank() }
        hint = when {
            err == null -> hint.ifBlank { "已执行" }
            err.contains("abort", ignoreCase = true) -> "已打断"
            else -> "语音操控出错：${err.take(60)}"
        }
    }

    private suspend fun onVoiceAgentEvent(event: AgentEvent) {
        when (event) {
            is AgentEvent.MessageUpdate -> {
                val partial = event.message as? AssistantMessage ?: return
                val reasoning = partial.reasoningContent.trim()
                if (reasoning.isNotEmpty()) {
                    thought = reasoning.takeLast(200).trimStart()
                    if (!agentFirstThoughtLogged) {
                        agentFirstThoughtLogged = true
                        CallModeLog.log("AGENT", "模型首字思考 延迟 ${System.currentTimeMillis() - agentStartedAt}ms")
                    }
                    if (event.assistantMessageEvent is AssistantMessageEvent.ThinkingDelta || event.assistantMessageEvent is AssistantMessageEvent.ThinkingStart) {
                        // 新一轮思考开始：上一条工具回执让位给实时思考流。
                        if (toolLine.startsWith("前台工具")) toolLine = ""
                    }
                }
                val answer = partial.textContent.trim()
                if (answer.isNotEmpty() && partial.toolCalls.isEmpty()) {
                    assistantLine = answer
                    if (!agentFirstTextLogged) {
                        agentFirstTextLogged = true
                        CallModeLog.log("AGENT", "模型首段正文 延迟 ${System.currentTimeMillis() - agentStartedAt}ms：${answer.take(40)}")
                    }
                }
                val ended = event.assistantMessageEvent as? AssistantMessageEvent.ToolCallEnd
                if (ended != null) {
                    val desc = describeForegroundArgs(ended.toolCall.arguments)
                    if (desc.isNotEmpty()) {
                        toolLine = "下发前台工具：$desc"
                        CallModeLog.log("AGENT", "模型决定下发前台工具：$desc（距提交 ${System.currentTimeMillis() - agentStartedAt}ms）")
                    }
                }
            }
            is AgentEvent.MessageEnd -> {
                val message = event.message
                if (message is AssistantMessage) {
                    val answer = message.textContent.trim()
                    if (answer.isNotEmpty()) assistantLine = answer
                }
            }
            is AgentEvent.ToolExecutionStart -> {
                agentToolStartedAt = System.currentTimeMillis()
                val desc = describeForegroundArgs(event.args)
                if (desc.isNotEmpty()) toolLine = "下发前台工具：$desc"
                CallModeLog.log("TOOL", "开始执行：${desc.ifEmpty { event.toolName }}")
            }
            is AgentEvent.ToolExecutionEnd -> {
                val first = firstLine(event.result)
                toolLine = when {
                    event.isError -> "前台工具失败：${first.take(40).ifBlank { "未知错误" }}"
                    first.isBlank() -> "前台工具完成"
                    else -> "前台工具完成：${first.take(40)}"
                }
                val took = event.durationMs ?: (System.currentTimeMillis() - agentToolStartedAt)
                CallModeLog.log("TOOL", "执行结束 耗时 ${took}ms ${if (event.isError) "失败" else "成功"}：${first.take(50)}")
                // 每个前台动作结束（页面刚切换/输入框刚聚焦）立刻补刷一次标注层，胶囊下的编号不等下一轮轮询。
                if (active && AccessibilityLabelOverlay.enabled) {
                    scope.launch {
                        delay(120L)
                        runCatching { AccessibilityLabelOverlay.refreshNow() }
                    }
                }
            }
            else -> Unit
        }
    }

    private fun firstLine(result: AgentToolResult<*>?): String {
        val text = result?.content?.filterIsInstance<TextContent>()?.joinToString("\n") { it.text }.orEmpty()
        return text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
    }

    private fun describeForegroundArgs(raw: JsonElement?): String {
        val obj = raw as? JsonObject ?: return ""
        fun str(key: String): String = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val action = str("action")
        if (action.isEmpty()) return ""
        return when (action) {
            "ui" -> "读屏（ui）"
            "status" -> "状态（status）"
            "screenshot" -> "看画面（screenshot）"
            "open_app" -> "打开应用「" + str("package").ifBlank { str("target").ifBlank { str("app") } } + "」"
            "click_text" -> "点击文字「${str("text")}」"
            "tap" -> "点击 (${str("x")}, ${str("y")})"
            "double_tap" -> "双击 (${str("x")}, ${str("y")})"
            "long_press" -> "长按 (${str("x")}, ${str("y")})"
            "swipe" -> if (str("edge").isNotEmpty()) {
                "从 ${str("edge")} 边缘滑动"
            } else {
                "滑动 (${str("x1")},${str("y1")})→(${str("x2")},${str("y2")})"
            }
            "text" -> "输入「${str("text").take(20)}」"
            "clear" -> "清空输入框"
            "back", "key" -> "返回"
            "home" -> "回桌面"
            "recents" -> "最近任务"
            "notifications" -> "下拉通知栏"
            "quick_settings" -> "控制中心"
            else -> action
        }
    }

    /**
     * 启动「开口打断检测」：
     * - [mode] = 「播报」：TTS 响起时开着 AEC 一路监听，用户一开口就掐掉播报、回到监听；
     * - [mode] = 「思考」：模型实时思考 / 下发前台工具期间同样监听，用户一开口就 abort 本轮（丢弃思考与工具、不播报），
     *   立刻回到监听——不会再出现「我打断他了，他还在思考」。
     * 命中后的公共动作：中止 Agent 当前轮（agentRound++ 让旧轮回来也不播报）、清空本轮界面状态、回到监听。
     */
    private fun ensureBargeIn(v: ChatViewModel, mode: String) {
        if (bargeInArmed || BargeInDetector.running) return
        bargeInArmed = true
        bargeInTriggered = false
        bargeInMode = mode
        val thinking = mode == "思考"
        BargeInDetector.start(
            label = mode,
            // 思考/调工具时没有 TTS 回声，阈值略高于播报；但 0.115 会把轻声/离手机稍远的说话漏掉，
            // 用户体感就是「我说话它没反应」。降到 0.075（仍由底噪×2.2 自适应兜底），播报时用 0.065。
            minRms = if (thinking) 0.075f else 0.065f,
            requiredStreak = 3,
            onEvent = { line ->
                scope.launch { if (active) CallModeLog.log("BARGE", line) }
            },
            onBargeIn = { peak ->
                scope.launch {
                    if (!active) return@launch
                    val wasThinking = bargeInMode == "思考"
                    bargeInArmed = false
                    bargeInTriggered = true
                    agentRound++
                    ttsGuard = false
                    ttsSawSpeaking = false
                    CallModeLog.log(
                        "BARGE",
                        if (wasThinking) {
                            "用户开口 → 打断模型思考/工具执行并作废本轮，回到监听（peak=${"%.2f".format(peak)}）"
                        } else {
                            "用户开口 → 立即停止播报并回到监听（peak=${"%.2f".format(peak)}）"
                        },
                    )
                    runCatching { voiceAgent?.abort() }
                    runCatching { v.voice.stopSpeaking() }
                    agentRunning = false
                    thought = ""
                    toolLine = ""
                    assistantLine = ""
                    caption = ""
                    hint = if (wasThinking) "已打断思考，请说" else "已打断，请说"
                }
            },
        )
    }

    private fun stopBargeIn() {
        if (bargeInArmed || BargeInDetector.running) {
            bargeInArmed = false
            BargeInDetector.stop()
        }
    }

    private suspend fun runLoop(v: ChatViewModel) {
        val voice = v.voice
        while (scope.isActive && active) {
            syncCapsule()
            // 仅在录音/转写/整句校正这几百毫秒的音频关键窗口暂停标注层自动读树，把主线程和 binder 让给首条字幕；
            // 模型思考/执行工具期间不再整段暂停（否则 30 秒工具链里胶囊下的编号一动不动），
            // 窗口事件和显式 refreshNow（工具结束/点 15 号/点设置）也会即时补刷。
            AccessibilityLabelOverlay.setPollingPaused(voice.recording || voice.transcribing || voice.correcting)
            if (muted) {
                delay(LOOP_TICK_MS)
                continue
            }
            // 正在听 / 转写 / 校正：等这一轮识别收尾
            if (voice.recording || voice.transcribing || voice.correcting) {
                delay(LOOP_TICK_MS)
                continue
            }
            // 半双工：模型实时思考 / 下发前台工具期间不收音，但同样开「开口打断检测」：
            // 用户一开口就 abort 本轮、丢弃思考与工具、不播报，主循环下一拍回到监听。
            if (agentRunning) {
                ensureBargeIn(v, "思考")
                delay(LOOP_TICK_MS)
                continue
            }
            // 播报中 / 刚提交播报（TTS 状态还没挂上）：不开新一轮收音避免录到回声，
            // 但开「开口打断检测」——用户一开口就掐掉播报，这就是可以中途打断的半双工。
            val speakingNow = voice.speaking || voice.liveSpeaking
            if (speakingNow || ttsGuard) {
                if (speakingNow) {
                    if (!ttsSawSpeaking) {
                        ttsSawSpeaking = true
                        CallModeLog.log("TTS", "播报已起声（收到 speaking 状态）")
                    }
                    ensureBargeIn(v, "播报")
                } else if (!ttsSawSpeaking && System.currentTimeMillis() - ttsGuardAt > 1500L) {
                    // 1.5s 了 TTS 都没真正开始（合成失败 / 无语音），释放占位，别一直不收音
                    ttsGuard = false
                    CallModeLog.log("TTS", "提交 1.5s 仍未起声，放弃播报占位")
                }
                if (!speakingNow && ttsSawSpeaking) {
                    // 播报结束（自然念完，或已被打断/手动停止）
                    val interrupted = bargeInTriggered
                    ttsGuard = false
                    ttsSawSpeaking = false
                    bargeInTriggered = false
                    stopBargeIn()
                    if (!interrupted) CallModeLog.log("TTS", "播报自然结束")
                }
                delay(LOOP_TICK_MS)
                continue
            }
            // 上一轮可能还在释放打断检测的 AudioRecord：等它释放干净再开录音器，避免两个录音抢麦
            if (bargeInArmed || BargeInDetector.running) {
                BargeInDetector.stopAndWait()
                bargeInArmed = false
            }
            // 空闲：起一轮监听（VAD 说完自动停；语音模式用更低的 VAD 阈值 + 更短的静音收尾）
            capture = ""
            loggedFirstCaption = false
            prefetchedTree = null
            prefetchedTreeAt = 0L
            val roundAt = System.currentTimeMillis()
            CallModeLog.log("ASR", "请求开始新一轮监听（上次监听结束→本轮 空闲等待 ${if (lastRoundEndAt > 0L) roundAt - lastRoundEndAt else 0L}ms）")
            val settings = v.settings.voice
            runCatching {
                voice.startListening(
                    silenceAutoStop = true,
                    voiceSettings = settings,
                    hotwords = settings.hotwords,
                    vadThreshold = VOICE_VAD_THRESHOLD,
                    autoStopSilenceMs = VOICE_AUTO_STOP_SILENCE_MS,
                    // 流式 Paraformer 只负责边说边出字幕；截断后整段录音交给 FireRedASR2-CTC（未安装则用设置里的整句模型）
                    // 定稿，以整句结果为准。不做按句槽位覆盖、不做拼音/字形模糊纠错。
                    finalMerge = false,
                    wholeUtteranceFinal = true,
                    onUpdate = { text ->
                        if (!loggedFirstCaption && text.isNotBlank()) {
                            loggedFirstCaption = true
                            CallModeLog.log("ASR", "首条中间字幕 延迟 ${System.currentTimeMillis() - roundAt}ms：$text")
                        }
                        capture = text
                        caption = text
                        if (text.isNotBlank() && hint.isNotBlank()) hint = ""
                    },
                )
            }
            val startReturnedAt = System.currentTimeMillis()
            CallModeLog.log("ASR", "startListening 调用返回 ${startReturnedAt - roundAt}ms（等待录音器起振）")
            // 等录音真的起来，或读出失败提示
            var waited = 0
            while (active && !muted && !voice.recording && !voice.transcribing && !voice.correcting && waited < 600) {
                delay(30)
                waited += 30
            }
            if (!active) break
            if (muted) continue
            if (!voice.recording && !voice.transcribing && !voice.correcting) {
                hint = voice.feedback?.message?.takeIf { it.isNotBlank() }
                    ?: "语音未就绪：请检查麦克风权限 / 语音模型"
                CallModeLog.log("ERR", "监听未起振（${System.currentTimeMillis() - roundAt}ms）：${voice.feedback?.message ?: "无反馈"}")
                delay(1500)
                continue
            }
            CallModeLog.log("ASR", "录音器已起振（录音状态挂起 起振等待 ${System.currentTimeMillis() - roundAt}ms）")
            // 录音 → 转写 → 整句校正，直到这一轮彻底收尾
            while (active && (voice.recording || voice.transcribing || voice.correcting)) {
                delay(40)
            }
            if (!active) break
            if (muted) {
                capture = ""
                caption = ""
                continue
            }
            val roundCost = System.currentTimeMillis() - roundAt
            delay(40)
            val finalText = capture.trim()
            capture = ""
            lastRoundEndAt = System.currentTimeMillis()
            CallModeLog.log("ASR", "本轮识别收尾 总耗时 ${roundCost}ms，定稿=「$finalText」")
            if (finalText.isNotEmpty()) {
                submitUtterance(finalText)
                // 给 agentRunning / TTS 一点时间挂上状态，避免同一句被立刻二次收音
                delay(180)
            } else {
                caption = ""
            }
        }
    }

    // ---- 切到别的 App 时继续显示的系统级底部语音胶囊（复用悬浮球底子） ----

    private fun syncCapsule() {
        val app = app ?: return
        val shouldShow = active && !ForegroundBallHost.vaporUiForegroundFlow.value && VaporAccessibilityService.isConnected()
        if (shouldShow) ensureCapsule(app) else detachCapsule()
    }

    private fun ensureCapsule(app: Application) {
        if (capsuleAttached && capsuleView?.isAttachedToWindow == true) return
        if (capsuleView != null) detachCapsule()
        val owner = OverlayLifecycleOwner()
        val view = ComposeView(app).apply {
            setBackgroundColor(AndroidColor.TRANSPARENT)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent { VaporTheme { CallCapsuleOverlayContent() } }
        }
        owner.attach()
        val density = app.resources.displayMetrics.density
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (14f * density).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (!VaporAccessibilityService.addOverlayView(view, params)) {
            runCatching { view.disposeComposition() }
            runCatching { owner.dispose() }
            return
        }
        capsuleView = view
        capsuleOwner = owner
        capsuleParams = params
        capsuleAttached = true
        applyCapsuleWindowMode()
    }

    /**
     * 系统胶囊窗口尺寸跟着展开状态走：
     * - 收起：WRAP_CONTENT 小条贴底，窗口只覆盖那一小块，其他位置触摸穿透给底层 App；
     * - 展开：铺满全屏（透明）接住“点其他任意位置”，点一下空白就缩回去。
     */
    private fun applyCapsuleWindowMode() {
        val app = app ?: return
        val view = capsuleView ?: return
        val params = capsuleParams ?: return
        if (capsuleView?.isAttachedToWindow != true) return
        val density = app.resources.displayMetrics.density
        val expanded = capsuleExpanded
        val nextWidth = if (expanded) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT
        val nextHeight = if (expanded) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT
        val nextGravity = if (expanded) Gravity.TOP or Gravity.START else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        val nextY = if (expanded) 0 else (14f * density).toInt()
        if (params.width == nextWidth && params.height == nextHeight && params.gravity == nextGravity && params.x == 0 && params.y == nextY) return
        params.width = nextWidth
        params.height = nextHeight
        params.gravity = nextGravity
        params.x = 0
        params.y = nextY
        runCatching { VaporAccessibilityService.updateOverlayView(view, params) }
    }

    private fun detachCapsule() {
        val view = capsuleView ?: return
        runCatching { VaporAccessibilityService.removeOverlayView(view) }
        runCatching { view.disposeComposition() }
        runCatching { capsuleOwner?.dispose() }
        capsuleView = null
        capsuleOwner = null
        capsuleParams = null
        capsuleAttached = false
    }
}

/**
 * 编号点击指令：「17」「17 号」「第 17 个」「点 17」「点击 17 号」「点第 3 个」→ 17；
 * 不是编号命令返回 null。
 */
internal fun parseTapNumberCommand(text: String): Int? {
    val m = Regex("^(?:(?:点击|点一下|点|按|按下)\\s*)?(?:第\\s*)?(\\d{1,3})\\s*(?:号|个)?$").matchEntire(text.trim()) ?: return null
    return m.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
}

/** 「点设置 / 点击地图应用 / 按 发送」→ 关键词；编号命令和普通「点外卖」不在此处理。 */
internal fun parseTapKeywordCommand(text: String): String? {
    val m = Regex("^(?:点击|点一下|点|按|按下)\\s*(?:一下)?\\s*(.+)$").matchEntire(text.trim()) ?: return null
    val key = m.groupValues[1].trim().trimEnd('。', '.', '！', '!', '？', '?')
    if (key.isEmpty()) return null
    if (key.all { it.isDigit() }) return null
    // 「点外卖 / 点歌」这类常见说法只作为弱候选：仅在界面树里命中关键词时才拦截，未命中会放行给模型。
    return key
}