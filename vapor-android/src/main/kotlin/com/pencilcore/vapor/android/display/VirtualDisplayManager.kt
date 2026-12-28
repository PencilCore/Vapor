// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import com.pencilcore.vapor.android.DisplayEditableField
import com.pencilcore.vapor.android.DisplayTreeDump
import com.pencilcore.vapor.android.InputFieldSnapshot
import com.pencilcore.vapor.android.InputTarget
import com.pencilcore.vapor.android.LowSdkPolicy
import com.pencilcore.vapor.android.RootAccess
import com.pencilcore.vapor.android.ScreenOperationPrompts
import com.pencilcore.vapor.android.VaporAccessibilityService
import com.pencilcore.vapor.core.ConversationRunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** 虚拟屏禁止打开 Vapor 自己：避免 Vapor 在虚拟屏里递归运行、自我调用。 */
internal fun isSelfVirtualDisplayPackage(pkg: String?, ownPackage: String): Boolean =
    pkg?.trim() == ownPackage.trim()

data class VirtualDisplayTouchEffect(
    val sequence: Long,
    /** 产生这条触控动画的虚拟屏会话 id：多屏共用同一条事件流时，只有这块屏的画布负责绘制。 */
    val sessionId: String,
    val swipe: Boolean,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val longPress: Boolean,
    val durationMs: Int,
)

data class VirtualDisplayInfo(
    val id: String,
    val displayId: Int,
    val width: Int,
    val height: Int,
    val packageName: String,
    val userId: Int,
    val createdAt: Long,
    /** 发起这块虚拟屏任务的会话 id；用于虚拟屏页判断是否属于当前会话，不属于时显示跳转按钮。 */
    val ownerConversationId: String? = null,
    /** 当前方向（由宽高判定；宽 > 高即横屏）。 */
    val orientation: VirtualDisplayOrientation = VirtualDisplayOrientation.of(width, height),
) {
    val isLandscape: Boolean get() = orientation == VirtualDisplayOrientation.LANDSCAPE
}

/** 已通过「移交主屏」交还给用户的应用记录：虚拟屏已释放，可随时再「收回虚拟屏」。 */
data class PresentedDisplay(
    val packageName: String,
    val userId: Int,
    val presentedAt: Long,
    /** 原先发起该虚拟屏任务的会话 id（用于显示「跳转到该会话」）。 */
    val ownerConversationId: String? = null,
    /** 释放前的虚拟屏会话 id：模型仍拿着旧 display_id 调用时可据此自动收回。 */
    val sessionId: String? = null,
    /** 释放前的虚拟屏 displayId（与 [sessionId] 二选一匹配）。 */
    val displayId: Int? = null,
    /** 移交前虚拟屏的方向：收回时沿用（旧记录没有该字段则为 null）。 */
    val orientation: VirtualDisplayOrientation? = null,
)

/** 虚拟屏页顶部提示：检测到应用被切到主屏前台、虚拟屏已自动释放等状态变化。 */
data class VirtualDisplayNotice(
    val id: Long,
    val message: String,
    val packageName: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

/** 虚拟屏健康检测结果：后台服务是否存活、是否已出画面、无障碍服务能否看到该虚拟屏窗口、应用任务是否还在虚拟屏上。 */
data class VirtualDisplayHealth(
    val hostAlive: Boolean,
    val hasFrame: Boolean,
    val ageMs: Long,
    val accessibilityEnabled: Boolean,
    val accessibilityConnected: Boolean,
    val accessibilityWindowCount: Int?,
    /** true=虚拟屏上还有该应用任务；false=虚拟屏上已没有；null=宿主查询不可用（不据此判断）。 */
    val taskOnVirtual: Boolean? = null,
    /** true=主屏上检测到该应用任务（可能只是残留的后台旧任务）。 */
    val taskOnMain: Boolean? = null,
    /** true=主屏当前聚焦的根任务正是该应用（即真在主屏前台）；null=宿主查询不可用。 */
    val taskMainForeground: Boolean? = null,
    /** true=应用任务已确认从虚拟屏掉线（持续 [OFFLINE_CONFIRM_MS] 不在虚拟屏、也不在主屏前台）：崩溃 / 被强停 / 被系统清理。 */
    val appOffline: Boolean = false,
    /** true=空壳屏：窗口还在，但最近一次读屏/截图只有窗口行、没有任何内容节点（应用没在这块虚拟屏上渲染界面）。 */
    val shellScreen: Boolean = false,
    /** true=同一应用自动重启后仍无有效画面已到熔断阈值：已停止自动重启，应改用 foreground 兜底。 */
    val restartExhausted: Boolean = false,
    /** 距最近一次「重新出画面」（建屏或切换横竖屏改尺寸）的时长；[frameMissing] 以它为宽限基准，避免改尺寸后瞬间误报。 */
    val frameAgeMs: Long = ageMs,
) {
    /** 应用任务已离开虚拟屏、且主屏前台正是该应用：才判定被切到主屏前台。 */
    val movedToMain: Boolean get() = taskOnVirtual == false && taskMainForeground == true

    /** 应用任务已不在虚拟屏上、也不在主屏前台（掉线候选：可能刚启动还没建出任务，需结合时长/连续命中确认）。 */
    val taskGone: Boolean get() = hostAlive && taskOnVirtual == false && taskMainForeground != true

    /** 当前形状下迟迟没有收到第一帧（10 秒宽限，冷启动应用可能较慢）。 */
    val frameMissing: Boolean get() = hostAlive && !hasFrame && frameAgeMs >= NO_FRAME_GRACE_MS

    /**
     * helper 界面树看不到这块虚拟屏上的任何窗口，而且也没拿到有效画面：
     * - 正常应用窗口列表为空且一直没有画面 → 确实读不到/没渲染；
     * - 非可信/免 root 降级通道上窗口列表本来就为空，但画面正常（hasFrame=true）→ 视觉/截图仍可用，不能判失明去自动重启。
     * 虚拟屏读屏不再依赖 Vapor 自己的无障碍服务，[accessibilityEnabled]/[accessibilityConnected] 只反映主屏工具用的
     * 无障碍服务状态，不再参与虚拟屏是否「失明」的判断。
     */
    val accessibilityBlind: Boolean
        get() = hostAlive && taskOnVirtual != false && accessibilityWindowCount == 0 && !hasFrame

    val abnormal: Boolean get() = !hostAlive || frameMissing || shellScreen || appOffline || accessibilityBlind || movedToMain

    companion object {
        const val NO_FRAME_GRACE_MS = 10_000L
        /** 掉线候选需持续这么久才确认，避免冷启动 / 短暂任务切换时误报「已掉线」。 */
        const val OFFLINE_CONFIRM_MS = 4_000L
    }
}

/**
 * 后台虚拟屏会话池：负责座位限制、同包互斥、打开/操作/截图/移交/关闭。
 * 这是 Agent 工具 display 真正调用的产品入口。
 */
class VirtualDisplayManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val host: DisplayHostClient get() = DisplayHostClient.get(appContext)
    private val lock = Any()
    private val sessions = LinkedHashMap<String, Session>()
    /** 正在重启的虚拟屏 id：防止连点重复关闭/重建。 */
    private val restarting = HashSet<String>()
    /** 正在切换横竖屏的虚拟屏 id：防止连点重复 resize（由 [lock] 保护）。 */
    private val orientationChanging = HashSet<String>()
    /** 自动重启：连续异常次数 / 上次尝试时间 / 连续失败次数（按会话 id，由 [lock] 保护）。 */
    private val autoRestartStrikes = HashMap<String, Int>()
    private val autoRestartLastAttempt = HashMap<String, Long>()
    private val autoRestartFailures = HashMap<String, Int>()
    /**
     * 「自动重启无效」计数（按包名，由 [lock] 保护）：因空壳/无画面自动重启后仍然没有有效画面就 +1，
     * 达到 [AUTO_RESTART_INEFFECTIVE_LIMIT] 后熔断不再自动重启（避免无限重启循环），改提示模型走 foreground 兜底。
     * 读到正常界面 / 用户手动重启 / 关闭会话后清零。
     */
    private val autoRestartIneffective = HashMap<String, Int>()
    /** 已发过「自动重启熔断」通知的包名（由 [lock] 保护）：同一轮只通知一次，避免每个 tick 都刷同一条消息。 */
    private val restartExhaustedNotified = HashSet<String>()
    /** 卡住自动重启失败后的冷却截止时间（按旧会话 id）：冷却期内不再对同一会话反复尝试重启（由 [lock] 保护）。 */
    private val stuckRestartCooldownUntil = HashMap<String, Long>()
    /** 自动重启时旧屏已释放但重新打开应用失败，等待稍后自动重试（由 [lock] 保护）。 */
    private class PendingReopen(
        val packageName: String,
        val userId: Int,
        val ownerConversationId: String?,
        val reason: String,
        val orientation: VirtualDisplayOrientation = VirtualDisplayOrientation.PORTRAIT,
        var attempts: Int = 0,
        var nextAtMs: Long = 0L,
    )
    private val pendingReopens = ArrayList<PendingReopen>()
    /** 「应用可能已切到主屏前台」的连续命中次数：连续 [MOVED_CONFIRM_STRIKES] 次才自动释放，防止一次查询抖动误杀虚拟屏。 */
    private val movedStrikes = HashMap<String, Int>()

    /** 每块虚拟屏最近一次观察快照（ui / screenshot / 动作后记录），供动作后本地对比；由 [lock] 保护。 */
    private val watchStates = HashMap<String, WatchState>()

    private class WatchState {
        var last: DisplaySnapshot? = null

        /** 最近一次读到的原始界面树（动作后/主动 ui 共用），加速模式下供紧随其后的重复 ui 直接复用。 */
        var lastUiDump: DisplayTreeDump? = null
        var lastUiNonce: String = ""
        var lastUiAt: Long = 0L

        /** 模型最近一次实际看到的界面树摘要（全量树，或全量树之上叠加的增量）；0 表示还没给模型看过。 */
        var lastShownTreeDigest: Long = 0L
        /**
         * 模型上下文里是否有一棵完整、可作为增量基线的界面树：
         * 界面树动作/全量树回传后为 true；截图（只回精简树）后为 false；裁剪/压缩作废后为 false（见 [forceFullTree]）。
         */
        var treeBaselineValid: Boolean = false
        /** 上下文刚被裁剪/压缩，旧界面树可能已被截短或摘要掉：下一次动作后强制回传全量界面树（用完即清）。 */
        var forceFullTree: Boolean = false
        /** 连续「动作后界面未变化」的观察次数，达到阈值时在提示里提醒模型可能卡住/加载中。 */
        var unchangedStreak: Int = 0
        /** 连续「重复读屏」次数（界面树与上次展示完全相同）：界面变化或执行过动作后清零。 */
        var duplicateUiReads: Int = 0
        /** 最近一次「界面无变化」的动作签名，以及它被重复请求的次数（用于拦截原地重复点击/滑动）。 */
        var lastNoChangeActionKey: String = ""
        var lastNoChangeActionRepeats: Int = 0

        /** 记录一次界面树观察，作为 [VirtualDisplayManager.dumpUi] 的短时缓存。 */
        fun rememberUi(dump: DisplayTreeDump, nonce: String) {
            lastUiDump = dump
            lastUiNonce = nonce
            lastUiAt = SystemClock.elapsedRealtime()
        }

        fun forgetUi() {
            lastUiDump = null
            lastUiNonce = ""
            lastUiAt = 0L
        }
    }

    private fun watchOf(id: String): WatchState = watchStates.getOrPut(id) { WatchState() }

    private val _sessions = MutableStateFlow<List<VirtualDisplayInfo>>(emptyList())
    /** 当前所有虚拟屏会话（按打开顺序）；浮层据此显示悬浮球与会话切换。 */
    val sessionsFlow: StateFlow<List<VirtualDisplayInfo>> = _sessions.asStateFlow()

    private val presented = LinkedHashMap<String, PresentedDisplay>()
    private val presentedPrefs = appContext.getSharedPreferences(PREFS_PRESENTED, Context.MODE_PRIVATE)
    /** 按应用记住的虚拟屏方向（用户在界面或模型显式切换 / 指定后写入；没有记录时跟随主屏当前形状）。 */
    private val orientationPrefs = appContext.getSharedPreferences(PREFS_ORIENTATION, Context.MODE_PRIVATE)
    /** 虚拟屏槽位名 vd-<seq> 的自增序号（落盘，跨进程重启也不复用以前发过的名字）。 */
    private val sessionIdPrefs = appContext.getSharedPreferences(PREFS_SESSION_IDS, Context.MODE_PRIVATE)
    private val sessionIdSeq = AtomicLong(
        sessionIdPrefs.getLong(KEY_SESSION_ID_SEQ, FIRST_SESSION_SEQ - 1).coerceAtLeast(FIRST_SESSION_SEQ - 1),
    )

    /** 读取某应用记住的虚拟屏方向；没有记录返回 null。 */
    fun rememberedOrientation(packageName: String): VirtualDisplayOrientation? =
        runCatching { VirtualDisplayOrientation.parse(orientationPrefs.getString(packageName, null)) }.getOrNull()

    private fun rememberOrientation(packageName: String, orientation: VirtualDisplayOrientation) {
        runCatching { orientationPrefs.edit().putString(packageName, orientation.wire).apply() }
    }
    /** 会话 id → 自动操作暂停到的时间（仅在检测到风险控制提示后写入约 30 秒，随后自动恢复；对所有应用生效）。 */
    private val riskHaltUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun riskHaltMessage(id: String): String? {
        val until = riskHaltUntil[id] ?: return null
        val left = until - SystemClock.uptimeMillis()
        if (left <= 0) {
            riskHaltUntil.remove(id)
            return null
        }
        val sec = ((left + 999) / 1000).coerceAtLeast(1)
        return "当前界面刚出现风险控制提示，已暂停对该应用的自动操作约 ${sec} 秒。请用户手动查看并按应用提示处理；不要重试、不要尝试绕过。"
    }

    /**
     * 所有应用的 Agent 动作前：
     * - 若刚检测到风险控制提示且还在冷却期，直接拒绝继续自动操作（交还用户）；
     * - 正常情况加入拟人化随机间隔（多数 0.65–1.6 秒，少量 3–5 秒阅读停顿），避免机械连点；
     *   加速模式下换成 120–360ms 的快速随机间隔（[AppGuard.nextFastPacingDelayMs]），每步省下约 1 秒；
     * - 用户手动操作不受影响。
     */
    private suspend fun paceAgentAction(s: Session, byUser: Boolean) {
        if (byUser) return
        riskHaltMessage(s.id)?.let { throw DisplayException("RISK_CONTROL_HALT", it) }
        destructiveBlockMessage(s.id)?.let { throw DisplayException("APP_GUARD_BLOCKED", it) }
        delay(if (speedModeEnabled()) AppGuard.nextFastPacingDelayMs() else AppGuard.nextPacingDelayMs())
    }

    /**
     * 应用端硬拦截：当前界面快照命中批量删除 / 清空照片、视频、文件等高危页时，
     * 无论哪种确认模式（包括全部放行）都拒绝 Agent 的任何输入；用户手动操作（byUser=true）不受影响。
     */
    private fun destructiveBlockMessage(id: String): String? {
        val text = synchronized(lock) {
            watchStates[id]?.last?.treeText ?: watchStates[id]?.lastUiDump?.text
        }.orEmpty()
        val verdict = AppGuard.inspectDestructive(text) ?: return null
        return AppGuard.notice(verdict)
    }
    private val _presented = MutableStateFlow<List<PresentedDisplay>>(emptyList())
    /** 已移交主屏、可「收回虚拟屏」的应用记录（按移交顺序）。 */
    val presentedFlow: StateFlow<List<PresentedDisplay>> = _presented.asStateFlow()

    private val _mainUse = MutableStateFlow<String?>(null)
    /**
     * 正在软件内「主屏全屏接管」的虚拟屏会话 id（null = 没有）——把虚拟屏实时画面铺满 Vapor 给用户看/操作，
     * 应用仍留在虚拟屏上跑（presentToUser）。注意：虚拟屏页底部「移交主屏」已改走 [handOverToMain]，
     * 是真实把应用移出虚拟屏并放到主屏前台，不再进入这一层。
     */
    val mainUseFlow: StateFlow<String?> = _mainUse.asStateFlow()

    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 每块虚拟屏最近自动抓取到的输入框（点击输入框触发；输入/删除后刷新）。 */
    private val _inputFields = MutableStateFlow<Map<String, InputFieldSnapshot?>>(emptyMap())
    val inputFieldsFlow: StateFlow<Map<String, InputFieldSnapshot?>> = _inputFields.asStateFlow()

    private val _userInputCaptures = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /**
     * 用户在虚拟屏画布上点中一个输入框（落点命中可编辑节点并成功抓取）后发出对应会话 id：
     * 接管界面据此聚焦文本输入节点、拉起系统输入法（输入 / 退格 / 回车都作用于这个刚点中的输入框）。
     */
    val userInputCaptures: SharedFlow<String> = _userInputCaptures.asSharedFlow()

    private val _userNonInputTaps = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /**
     * 用户在虚拟屏画布上点击了输入框以外的区域（两次抓取都没命中落点所在的输入框）后发出对应会话 id：
     * 接管界面据此收起系统输入法，和手机应用里点空白处收起键盘的体验一致。
     */
    val userNonInputTaps: SharedFlow<String> = _userNonInputTaps.asSharedFlow()

    private val _notice = MutableStateFlow<VirtualDisplayNotice?>(null)
    /** 虚拟屏页顶部状态提示（如：检测到应用已切到主屏前台）。 */
    val noticeFlow: StateFlow<VirtualDisplayNotice?> = _notice.asStateFlow()
    private val noticeSeq = AtomicLong(0L)

    /** 一条等待注入模型的虚拟屏状态通知；[ownerConversationId] 为空表示通用通知（任何会话都可消费）。 */
    private data class ModelNotice(val ownerConversationId: String?, val text: String)

    /** 等待注入下一轮模型请求的系统状态变化（虚拟屏被切到主屏 / 自动重启等），按归属会话隔离，避免被别的会话抢走。 */
    private val pendingModelNotices = ArrayDeque<ModelNotice>()

    init {
        // 已移交主屏的记录落盘：即使 Vapor 进程被回收，回来仍能「收回虚拟屏」。
        runCatching {
            val arr = JSONArray(presentedPrefs.getString(KEY_PRESENTED, "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val pkg = o.optString("packageName")
                if (pkg.isNotBlank() && !isSelfVirtualDisplayPackage(pkg, appContext.packageName)) {
                    presented[pkg] = PresentedDisplay(
                        packageName = pkg,
                        userId = o.optInt("userId", -2),
                        presentedAt = o.optLong("presentedAt", 0L),
                        ownerConversationId = o.optString("ownerConversationId").takeIf { it.isNotBlank() },
                        sessionId = o.optString("sessionId").takeIf { it.isNotBlank() },
                        displayId = o.optInt("displayId", -1).takeIf { it >= 0 },
                        orientation = VirtualDisplayOrientation.parse(o.optString("orientation")),
                    )
                }
            }
            // 已移交记录里可能存着旧版按 displayId 发的 vd-xx：把序号底数抬到它们之上，新槽位名不复用这些旧名。
            presented.values.forEach { item ->
                val used = item.sessionId?.removePrefix("vd-")?.toLongOrNull() ?: return@forEach
                if (used > sessionIdSeq.get()) sessionIdSeq.set(used)
            }
        }
        _presented.value = presented.values.toList()
        // 自动恢复守护：不依赖虚拟屏页是否可见；helper 退出 / 长时间无画面 / 界面树看不到窗口时自动重启，并通知模型使用新 display_id。
        // 低版本 Android（API < 34）没有后台虚拟屏：不启动守护协程，避免常驻空转。
        if (LowSdkPolicy.supportsVirtualDisplay) {
            coroutineScope.launch { autoRestartWatchdog() }
        }
    }

    private fun publishPresented() {
        val snapshot = synchronized(lock) { presented.values.toList() }
        _presented.value = snapshot
        runCatching {
            val arr = JSONArray()
            snapshot.forEach { item ->
                arr.put(
                    JSONObject()
                        .put("packageName", item.packageName)
                        .put("userId", item.userId)
                        .put("presentedAt", item.presentedAt)
                        .put("ownerConversationId", item.ownerConversationId ?: "")
                        .put("sessionId", item.sessionId ?: "")
                        .put("displayId", item.displayId ?: -1)
                        .put("orientation", item.orientation?.wire ?: ""),
                )
            }
            presentedPrefs.edit().putString(KEY_PRESENTED, arr.toString()).apply()
        }
    }

    private val _touchEffects = MutableSharedFlow<VirtualDisplayTouchEffect>(extraBufferCapacity = 32)
    /** 用户/Agent 在虚拟屏上触控的视觉反馈事件。 */
    val touchEffects = _touchEffects.asSharedFlow()
    private val effectSeq = AtomicLong(0L)

    private fun publishSessions() {
        _sessions.value = synchronized(lock) { sessions.values.map { it.toInfo() } }
    }

    fun displayFor(id: String?): AgentDisplay? = findSession(id)?.display

    fun setInteractive(
        id: String?,
        enabled: Boolean,
        highPerformance: Boolean = false,
        nativeFullResolution: Boolean = false,
        lowPower: Boolean = false,
    ) {
        findSession(id)?.display?.setInteractive(enabled, highPerformance, nativeFullResolution, lowPower)
    }

    private fun emitEffect(
        sessionId: String,
        swipe: Boolean,
        sx: Float, sy: Float, ex: Float, ey: Float,
        longPress: Boolean,
        durationMs: Int,
    ) {
        _touchEffects.tryEmit(
            VirtualDisplayTouchEffect(
                sequence = effectSeq.incrementAndGet(),
                sessionId = sessionId,
                swipe = swipe,
                startX = sx.coerceIn(0f, 1f),
                startY = sy.coerceIn(0f, 1f),
                endX = ex.coerceIn(0f, 1f),
                endY = ey.coerceIn(0f, 1f),
                longPress = longPress,
                durationMs = durationMs,
            ),
        )
    }

    data class Session(
        val id: String,
        val display: AgentDisplay,
        val packageName: String,
        val userId: Int,
        val createdAt: Long,
        /** 当前归属会话；原任务空闲时新任务可直接抢占改写到新会话。 */
        @Volatile
        var ownerConversationId: String? = null,
        /** 槽位已满时被收回（关闭）用来腾出槽位的原应用包名；正常建屏为 null。 */
        val reclaimedFromPackage: String? = null,
        /** 是否由主屏上的原任务整体迁入（true = 任务栈/页面状态保留；false = 新建或重新拉起）。 */
        val restoredFromMain: Boolean = false,
    ) {
        /** 这块虚拟屏上的应用根任务 id（查询到后记录）：用来确认主屏前台的 task 正是从这块屏过去的那一个。 */
        @Volatile
        var taskId: Int? = null

        /** 首次观察到「应用任务不在虚拟屏、也不在主屏前台」的时刻（毫秒）；任务回来时清零。由 [lock] 保护。 */
        var taskMissingSinceMs: Long = 0L

        /**
         * 最近一次读屏/截图看到的界面是不是「空壳」（有窗口但界面树正文没有任何内容节点）。
         * null=还没观察过；true=空壳屏（应用没在虚拟屏上渲染）；false=读到过正常内容。由 [lock] 保护。
         */
        @Volatile
        var lastObservedShell: Boolean? = null

        fun toInfo(): VirtualDisplayInfo = VirtualDisplayInfo(
            id = id,
            displayId = display.displayId,
            width = display.width,
            height = display.height,
            packageName = packageName,
            userId = userId,
            createdAt = createdAt,
            ownerConversationId = ownerConversationId,
        )
    }

    data class Screenshot(
        val info: VirtualDisplayInfo,
        val jpegBase64: String,
        val byteCount: Int,
        /** 实际抓到的图片尺寸（默认源屏原分辨率；调用方传 maxLongSide>0 时按该上限缩放）。 */
        val imageWidth: Int = info.width,
        val imageHeight: Int = info.height,
        /** 这张图是不是刚产生的新帧；false=静止/无新帧，返回的是最近一次缓存的画面（[ageMs] 毫秒前）。 */
        val fresh: Boolean = true,
        val ageMs: Long = 0L,
        /** 与这张画面同一次读取的完整界面树（调用方负责精简，见 [DisplayVisionPolicy.compactTreeForVision]）；空串=该页没有可读节点。 */
        val treeText: String = "",
        /** 同一次读取时的窗口数；0 表示界面树为空/没有可读窗口。 */
        val windowCount: Int = 0,
    )

    private fun lowRamDevice(): Boolean = runCatching {
        (appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice
    }.getOrDefault(false)

    /** 用户设置里配置的虚拟屏上限（2–4，默认 2）。 */
    private fun configuredSeats(): Int = runCatching {
        VirtualDisplaySettings.maxSeats()
    }.getOrDefault(DEFAULT_SEATS)

    fun seatMax(): Int =
        PhoneSeatsPolicy.detect(Build.VERSION.SDK_INT, lowRamDevice(), configuredSeats()).max

    fun seatReason(): String? =
        PhoneSeatsPolicy.detect(Build.VERSION.SDK_INT, lowRamDevice(), configuredSeats()).reason

    fun list(): List<VirtualDisplayInfo> = synchronized(lock) { sessions.values.map { it.toInfo() } }

    /**
     * 槽位已满且每一块虚拟屏都有会话在实时使用（原所属会话仍在运行，没有空闲屏可收回）时，返回给模型的阻塞错误。
     * 不再弹界面提示：有空闲虚拟屏时 [openApp] / [recallToDisplay] 会自动收回槽位。
     * 调用方必须持有 [lock]。
     */
    private fun seatFullError(action: String): DisplayException {
        val max = seatMax()
        val reason = seatReason()?.let { "（$it）" } ?: ""
        val occupants = synchronized(lock) { sessions.values.toList() }
        val names = occupants.joinToString("、") { "${it.packageName}（${it.id}）" }
        val message = "虚拟屏槽位已满：${occupants.size}/$max$reason，所有槽位都有会话正在使用：$names。" +
            "$action 已阻塞（NO_FREE_SEAT），不要重复尝试；请告知用户等待当前任务结束，" +
            "或在虚拟屏页选择关闭一个虚拟屏后再继续。"
        return DisplayException("NO_FREE_SEAT", message)
    }

    /** 这块虚拟屏是否有会话正在实时使用它：所属会话仍在运行（没有归属会话视为空闲，可被收回）。 */
    private fun isSessionActivelyUsed(session: Session): Boolean {
        val owner = session.ownerConversationId?.takeIf { it.isNotBlank() } ?: return false
        return ConversationRunState.isRunning(owner)
    }

    /**
     * 槽位已满时，找一块没有会话在实时使用的空闲虚拟屏，释放它并移除会话，腾出槽位给新打开/收回的应用使用。
     * 优先收回最早打开的那块；每块屏释放不持锁执行，避免阻塞其它会话。
     * 返回被收回的会话；没有空闲屏（全都在运行）或释放失败时返回 null。
     */
    private suspend fun reclaimIdleSeat(): Session? {
        val tried = HashSet<String>()
        while (true) {
            val victim = synchronized(lock) {
                if (sessions.size < seatMax()) return@synchronized null
                sessions.values.firstOrNull { session ->
                    session.id !in tried && session.id !in restarting && !isSessionActivelyUsed(session)
                }?.also { tried += it.id }
            } ?: return null
            val released = runCatching { victim.display.release() }.getOrDefault(false)
            if (!released) continue
            activeTouches.remove(victim.id)
            clearInputField(victim.id)
            val removed = synchronized(lock) {
                if (sessions[victim.id] !== victim) return@synchronized false
                sessions.remove(victim.id)
                watchStates.remove(victim.id)
                movedStrikes.remove(victim.id)
                autoRestartStrikes.remove(victim.id)
                autoRestartLastAttempt.remove(victim.id)
                autoRestartFailures.remove(victim.id)
                autoRestartIneffective.remove(victim.packageName)
                restartExhaustedNotified.remove(victim.packageName)
                stuckRestartCooldownUntil.remove(victim.id)
                if (_mainUse.value == victim.id) _mainUse.value = null
                true
            }
            if (InputTarget.isCurrent(victim.id)) InputTarget.noteMain()
            if (removed) {
                publishSessions()
                return victim
            }
        }
    }

    private fun findSession(id: String?): Session? = synchronized(lock) {
        if (!id.isNullOrBlank()) {
            val key = id.trim()
            // 只认完整槽位名（vd-xx）、省略 vd- 前缀的槽位序号或纯系统 displayId；旧名不会被新屏复用，过期的 vd-xx 不会误命中别的屏。
            sessions[key] ?: sessions.values.firstOrNull {
                it.id == key || it.id == "vd-$key" || it.display.displayId.toString() == key
            }
        } else {
            // 未指定 display_id 时优先最近操作的那块屏：返回等动作会自动落到当前正在操作的虚拟屏上。
            InputTarget.lastDisplayId()?.let { sessions[it] } ?: sessions.values.lastOrNull()
        }
    }

    /** 最近一次被操作的虚拟屏；没有操作记录时退回最后打开的一块。 */
    fun current(): VirtualDisplayInfo? = findSession(null)?.toInfo()

    /** 按 display_id（或省略时按当前虚拟屏）取虚拟屏信息，不存在返回 null。 */
    fun info(id: String? = null): VirtualDisplayInfo? = findSession(id)?.toInfo()

    // ---------- 读屏图坐标系（模型空间）：给模型的坐标统一为「最近一次附图的那张读屏图的像素坐标」 ----------

    /** 当前给模型看的坐标范围宽高 = 最近一张读屏图的像素尺寸（还没有附图时就是源屏像素）。 */
    fun modelCoordSize(id: String? = null): Pair<Int, Int> {
        val session = findSession(id) ?: return 0 to 0
        return session.display.modelImageWidth to session.display.modelImageHeight
    }

    /** 当前模型坐标空间（读屏图像素尺寸）；没有有效屏返回 null。 */
    fun modelSpaceDims(id: String? = null): Pair<Int, Int>? {
        val session = findSession(id) ?: return null
        return if (session.display.modelSpaceActive) {
            session.display.modelImageWidth to session.display.modelImageHeight
        } else {
            null
        }
    }

    /** 把源屏坐标空间的界面树文本换算成给模型看的读屏图坐标（模型空间）。 */
    fun treeForModel(id: String?, rawTreeText: String): String =
        findSession(id)?.display?.treeForModel(rawTreeText) ?: rawTreeText

    /** 记录这次给模型的读屏图尺寸（成为新的模型坐标空间）；非正数 = 没附图 → 回到源屏像素 1:1。 */
    fun updateModelSpace(id: String?, imageWidth: Int, imageHeight: Int) {
        findSession(id)?.display?.setModelSpace(imageWidth, imageHeight)
    }

    /** 给模型看的输入框摘要：中心与范围换算成读屏图坐标（模型空间），与界面树处于同一坐标系。 */
    fun inputSummaryForModel(id: String?, snapshot: InputFieldSnapshot): String {
        val session = findSession(id) ?: return snapshot.summary()
        val d = session.display
        if (d.width <= 0 || d.height <= 0) return snapshot.summary()
        val modelW = d.modelImageWidth
        val modelH = d.modelImageHeight
        val scaled = snapshot.copy(
            boundsLeft = DisplayVisionPolicy.sourceToModelX(snapshot.boundsLeft, d.width, modelW),
            boundsTop = DisplayVisionPolicy.sourceToModelY(snapshot.boundsTop, d.height, modelH),
            boundsRight = DisplayVisionPolicy.sourceToModelX(snapshot.boundsRight, d.width, modelW),
            boundsBottom = DisplayVisionPolicy.sourceToModelY(snapshot.boundsBottom, d.height, modelH),
        )
        return scaled.summary()
    }

    /** 给模型看的可编辑输入框摘要：坐标统一换算成读屏图坐标（模型空间）。 */
    fun editableSummaryForModel(id: String?, fields: List<DisplayEditableField>, actionName: String = "display"): String {
        val session = findSession(id) ?: return VaporAccessibilityService.formatEditableSummary(fields, actionName)
        val d = session.display
        if (d.width <= 0 || d.height <= 0 || fields.isEmpty()) return VaporAccessibilityService.formatEditableSummary(fields, actionName)
        val modelW = d.modelImageWidth
        val modelH = d.modelImageHeight
        val scaled = fields.map {
            it.copy(
                boundsLeft = DisplayVisionPolicy.sourceToModelX(it.boundsLeft, d.width, modelW),
                boundsTop = DisplayVisionPolicy.sourceToModelY(it.boundsTop, d.height, modelH),
                boundsRight = DisplayVisionPolicy.sourceToModelX(it.boundsRight, d.width, modelW),
                boundsBottom = DisplayVisionPolicy.sourceToModelY(it.boundsBottom, d.height, modelH),
            )
        }
        return VaporAccessibilityService.formatEditableSummary(scaled, actionName)
    }

    /** 虚拟屏后台 helper 是否存活（检测机制用）。 */
    fun hostAlive(): Boolean = host.isAlive

    /** 检测指定虚拟屏的健康状态：helper 存活、是否已出画面、helper 界面树能否看到该虚拟屏窗口、应用任务是否还在虚拟屏上。 */
    suspend fun health(id: String? = null): VirtualDisplayHealth? {
        val session = findSession(id) ?: return null
        val alive = host.isAlive
        var hasFrame = alive && session.display.hasFrame()
        val enabled = VaporAccessibilityService.isEnabled(appContext)
        val connected = VaporAccessibilityService.isConnected()
        // 虚拟屏读屏走 helper 内的 UiAutomation，窗口数也从 helper 取（不再依赖 Vapor 无障碍服务是否连接）。
        val windowCount = if (alive) host.windowCount(session.display.displayId, session.display.owner) else null
        // 空树（读屏窗口列表为空）或上次观察到只有窗口行、且尚未记账过画面时，轻量探一次帧：
        // 非可信降级屏/静止页面可能从未被截图过，但画面其实是好的，不能一把当成无画面/空壳。
        if (alive && !hasFrame && (windowCount == 0 || session.lastObservedShell == true)) {
            runCatching { session.display.probeFrame(150L) }
            hasFrame = session.display.hasFrame()
        }
        val loc = if (alive) runCatching { host.taskLocation(session.display.displayId, session.display.owner, session.packageName) }.getOrNull() else null
        val locOk = loc?.optBoolean("ok", false) == true
        val now = System.currentTimeMillis()
        val ageMs = (now - session.createdAt).coerceAtLeast(0L)
        // 切换横竖屏会重置画面（改尺寸后旧帧作废）：以最近一次重置时刻为基准，给新画面同样的冷启动宽限。
        val frameAgeMs = (now - maxOf(session.createdAt, session.display.frameResetAtMs)).coerceAtLeast(0L)
        var taskGone = false
        var appOffline = false
        if (locOk && loc != null) {
            noteVirtualTask(session, loc)
            // 连续确认才算「被切到主屏前台」并自动释放；确认后本会话已不存在，返回 null。
            if (evaluateMovedToMain(session, loc) != null) return null
            // 掉线检测：应用任务既不在虚拟屏、也不在主屏前台（崩溃 / 被强行停止 / 被系统清理）。
            // 冷启动有 10 秒宽限，且「任务缺失」需连续持续 OFFLINE_CONFIRM_MS 才确认，避免启动或短暂切换时误报。
            taskGone = !loc.optBoolean("onVirtual", false) && !loc.optBoolean("mainForeground", false)
            val missingSince = synchronized(lock) {
                if (taskGone) {
                    if (session.taskMissingSinceMs == 0L) session.taskMissingSinceMs = now
                    session.taskMissingSinceMs
                } else {
                    session.taskMissingSinceMs = 0L
                    0L
                }
            }
            appOffline = taskGone && ageMs >= VirtualDisplayHealth.NO_FRAME_GRACE_MS &&
                missingSince > 0L && now - missingSince >= VirtualDisplayHealth.OFFLINE_CONFIRM_MS
        } else {
            // 宿主查询不可用（或服务已掉线）：清零计时，绝不凭缺失数据判定掉线。
            synchronized(lock) { session.taskMissingSinceMs = 0L }
        }
        return VirtualDisplayHealth(
            hostAlive = alive,
            hasFrame = hasFrame,
            ageMs = ageMs,
            accessibilityEnabled = enabled,
            accessibilityConnected = connected,
            accessibilityWindowCount = windowCount,
            taskOnVirtual = if (locOk) loc?.optBoolean("onVirtual", false) else null,
            taskOnMain = if (locOk) loc?.optBoolean("onMain", false) else null,
            taskMainForeground = if (locOk) loc?.optBoolean("mainForeground", false) else null,
            appOffline = appOffline,
            // 空壳但已出过有效画面：界面树读不到节点、画面却是好的（视觉模型可照图操作），不算异常，别让人去重启。
            shellScreen = session.lastObservedShell == true && !hasFrame,
            restartExhausted = synchronized(lock) { autoRestartBreakerTripped(autoRestartIneffective[session.packageName] ?: 0) },
            frameAgeMs = frameAgeMs,
        )
    }

    /** 轻量探测这条虚拟屏当前是否已有有效画面（非黑帧）；工具层据此区分「树空但画面正常」和真空壳屏。 */
    suspend fun hasValidFrame(id: String? = null): Boolean {
        val session = findSession(id) ?: return false
        if (!host.isAlive) return false
        return runCatching { session.display.probeFrame(250L) }.getOrDefault(false)
    }

    fun dismissNotice(id: Long? = null) {
        val current = _notice.value ?: return
        if (id == null || current.id == id) _notice.value = null
    }

    /**
     * 取走等待告知模型的虚拟屏状态变化（在下一轮模型请求前注入系统消息）。
     * [conversationId] 非空时只取归属该会话的通知（以及无归属的通用通知），其余留给它们自己的会话；
     * 之前是不分会话一整队取空，任何会话 / 后台任务一次请求就会把别的会话的通知抢走并用错上下文。
     */
    fun consumeModelNotices(conversationId: String? = null): List<String> = synchronized(lock) {
        if (pendingModelNotices.isEmpty()) return emptyList()
        if (conversationId.isNullOrBlank()) {
            return pendingModelNotices.map { it.text }.also { pendingModelNotices.clear() }
        }
        val mine = pendingModelNotices.filter { it.ownerConversationId == null || it.ownerConversationId == conversationId }
        if (mine.isEmpty()) return emptyList()
        pendingModelNotices.removeAll { it.ownerConversationId == null || it.ownerConversationId == conversationId }
        mine.map { it.text }
    }

    /** 取指定虚拟屏最近抓取到的输入框；不传 id 时按当前操作目标取。 */
    fun capturedInput(id: String? = null): InputFieldSnapshot? {
        val session = findSession(id) ?: return null
        return _inputFields.value[session.id]
    }

    /**
     * 自动抓取输入框：点击输入框后调用；[tapX]/[tapY] 为虚拟屏像素坐标，用于匹配点击落点所在的输入框。
     * 由 helper 在虚拟屏上读界面树抓取（不再依赖 Vapor 自己的无障碍服务）；失败时静默沿用已有抓取结果。
     */
    suspend fun captureInputFieldNow(id: String? = null, tapX: Float? = null, tapY: Float? = null): InputFieldSnapshot? {
        val session = findSession(id) ?: return null
        if (!host.isAlive) return _inputFields.value[session.id]
        val reply = runCatching {
            host.captureInputField(session.display.displayId, session.display.owner, tapX, tapY, session.packageName)
        }.getOrNull()
        val snap = reply?.let {
            InputFieldSnapshot(
                displayId = session.display.displayId,
                packageName = it.packageName,
                text = it.text,
                hint = it.hint,
                viewId = it.viewId,
                focused = it.focused,
                boundsLeft = it.boundsLeft,
                boundsTop = it.boundsTop,
                boundsRight = it.boundsRight,
                boundsBottom = it.boundsBottom,
            )
        }
        synchronized(lock) {
            val next = _inputFields.value.toMutableMap()
            if (snap == null) next.remove(session.id) else next[session.id] = snap
            _inputFields.value = next
        }
        return snap
    }

    /** 工具入口版抓输入框：入参是给模型用的读屏图像素坐标（与最近一次附图同尺寸），换算回源屏像素后再匹配输入框。 */
    suspend fun captureInputFieldForModel(id: String? = null, modelX: Float? = null, modelY: Float? = null): InputFieldSnapshot? {
        val session = findSession(id) ?: return null
        val tapX = modelX?.let { session.display.modelToSourceX(it) }
        val tapY = modelY?.let { session.display.modelToSourceY(it) }
        return captureInputFieldNow(session.id, tapX, tapY)
    }

    private fun clearInputField(sessionId: String) {
        synchronized(lock) {
            if (sessionId !in _inputFields.value) return
            _inputFields.value = _inputFields.value.toMutableMap().also { it.remove(sessionId) }
        }
    }

    // ---------- 会话归属（跨会话隔离）/ 界面树读取 ----------

    /**
     * 工具入口的会话归属校验：调用方来自某个会话（[conversationId] 非空）时，只允许操作该会话自己打开的虚拟屏；
     * 界面上的用户点击/管理操作不传 conversationId，不做此校验。目标虚拟屏不存在时交给后续 requireSession 报错。
     *
     * 跨会话时不再一律拒绝：若原所属会话（旧任务）已空闲（没有正在运行的 Agent 轮次），新任务直接抢占 owner
     * 并继续操作；只有旧任务仍在运行才抛 OWNER_MISMATCH。
     */
    fun checkOwner(id: String?, conversationId: String?) {
        if (conversationId.isNullOrBlank()) return
        val session = findSession(id) ?: return
        val owner = session.ownerConversationId ?: return
        if (owner != conversationId && !claimSessionOwnerIfIdle(session, conversationId)) {
            throw DisplayException(
                "OWNER_MISMATCH",
                "虚拟屏 ${session.id}（${session.packageName}）属于仍在运行的会话，当前会话不能操作它；" +
                    "等原任务结束后会自动转交给当前会话，或可用 display(action=\"list\") 查看当前虚拟屏。",
            )
        }
    }

    /**
     * 原会话已空闲时，把虚拟屏归属直接转给 [conversationId]（直接抢 owner）。
     * 返回 true = 归属已属于当前会话（原本就是，或抢占成功）；false = 原会话仍在运行，保持原归属。
     */
    private fun claimSessionOwnerIfIdle(session: Session, conversationId: String): Boolean {
        val owner = session.ownerConversationId ?: return true
        if (owner == conversationId) return true
        if (ConversationRunState.isRunning(owner)) return false
        synchronized(lock) {
            // 拿锁后再确认一次：检查期间原会话可能刚开始新一轮运行。
            if (ConversationRunState.isRunning(owner)) return false
            session.ownerConversationId = conversationId
        }
        publishSessions()
        return true
    }

    /** 已移交主屏记录所属的会话 id（recall 时做归属校验用）。 */
    fun presentedOwner(packageName: String?): String? = synchronized(lock) {
        val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: presented.values.lastOrNull()?.packageName
        presented[pkg]?.ownerConversationId
    }

    /**
     * 仅移除「已移交主屏」卡片记录（界面 X 按钮用）：不停止主屏上的应用，也不搬任务。
     * 返回是否确实移除了一条记录；移除后持久化同步更新。
     */
    fun dismissPresented(packageName: String): Boolean {
        val pkg = packageName.trim()
        if (pkg.isBlank()) return false
        val removed = synchronized(lock) { presented.remove(pkg) != null }
        if (removed) publishPresented()
        return removed
    }

    /**
     * [resolveSessionForAction] 的结果：现役会话 [session]；[recalled] = true 表示这次确实把此前移交主屏的应用
     * 收回了虚拟屏（新开了会话），false 表示命中的本来就是活着的虚拟屏会话、什么都没收回。
     */
    data class SessionResolution(val session: Session, val recalled: Boolean)

    /**
     * 工具动作入口的会话解析：
     * - 指定 [id]（槽位名 vd-xx / 纯 displayId / 包名）时按 id 找活会话 / 已移交记录；
     * - 未指定 [id] 但给了 [preferPackage]（动作参数里的 package）时，只匹配该包名的活会话，或收回该应用自己的
     *   主屏记录/主屏任务，绝不拿「最近移交的另一个应用」顶替（否则会在错误的应用上执行动作）；
     * - 都未指定时保持旧行为：取最近操作的虚拟屏，或最近一条已移交记录。
     * 找不到活会话但命中「已移交主屏」记录（或主屏上仍有该应用任务）时，自动 [recallToDisplay] 把主屏任务收回新虚拟屏
     * 并返回新会话（recalled=true）。没有可收回记录/主屏任务时返回 null（调用方按 NO_DISPLAY 报错）。
     * 跨会话归属与显式 recall 一致：记录属于其它会话时，若原会话已空闲就直接抢 owner 收回；
     * 原会话仍在运行才抛 OWNER_MISMATCH，避免本会话偷偷收回别人正在用的应用。
     */
    suspend fun resolveSessionForAction(
        id: String?,
        conversationId: String?,
        preferPackage: String? = null,
    ): SessionResolution? {
        val want = id?.trim()?.takeIf { it.isNotEmpty() }
        val pkg = preferPackage?.trim()?.takeIf { it.isNotEmpty() }
        if (want != null) {
            findSession(want)?.let { return SessionResolution(it, recalled = false) }
            val byId = synchronized(lock) {
                presented.values.firstOrNull { rec ->
                    rec.packageName == want || rec.sessionId == want || rec.displayId?.toString() == want
                }
            }
            if (byId != null) {
                checkPresentedOwner(byId, conversationId)
                return SessionResolution(recallToDisplay(byId.packageName, conversationId), recalled = true)
            }
            // 指定的旧 display_id 找不到时，如果调用方同时给了 package 提示，继续按包名兜底；没给就按旧语义返回 null。
            if (pkg == null) return null
        }
        if (pkg != null) {
            // 只认这个包名：现役虚拟屏 → 已移交记录 → 尝试把主屏上同包名的任务迁入新虚拟屏（保留页面状态）。
            val live = synchronized(lock) { sessions.values.firstOrNull { it.packageName == pkg } }
            if (live != null) return SessionResolution(live, recalled = false)
            val rec = synchronized(lock) { presented[pkg] }
            if (rec != null) {
                checkPresentedOwner(rec, conversationId)
                return SessionResolution(recallToDisplay(pkg, conversationId), recalled = true)
            }
            return try {
                SessionResolution(recallToDisplay(pkg, conversationId), recalled = true)
            } catch (t: DisplayException) {
                // 该包名既不在主屏也没有移交记录：返回 null，由调用方提示 open_app；绝不退到别的应用。
                if (t.code == "NO_PRESENTED_APP") null else throw t
            }
        }
        // 未指定任何目标：旧行为（最近操作的虚拟屏 / 最近一条已移交记录）。
        findSession(null)?.let { return SessionResolution(it, recalled = false) }
        val record = synchronized(lock) { presented.values.lastOrNull() } ?: return null
        checkPresentedOwner(record, conversationId)
        return SessionResolution(recallToDisplay(record.packageName, conversationId), recalled = true)
    }

    /** 已移交主屏记录属于其它会话时：原会话仍在运行才拒绝（空闲时由 recallToDisplay 自动抢 owner）。 */
    private fun checkPresentedOwner(record: PresentedDisplay, conversationId: String?) {
        if (!conversationId.isNullOrBlank() && record.ownerConversationId != null &&
            record.ownerConversationId != conversationId &&
            ConversationRunState.isRunning(record.ownerConversationId)
        ) {
            throw DisplayException(
                "OWNER_MISMATCH",
                "已移交主屏的 ${record.packageName} 属于仍在运行的会话，当前会话不能收回；" +
                    "等原任务结束后会自动转交给当前会话，或用 display(action=\"open_app\", package=\"${record.packageName}\") 重新打开。",
            )
        }
    }

    data class UiTreeResult(val info: VirtualDisplayInfo, val dump: DisplayTreeDump, val nonce: String)

    /**
     * 读取虚拟屏界面树（helper 内 UiAutomation，不依赖 Vapor 自己的无障碍服务）：
     * 同时给这次观察签发坐标凭据 nonce（写入 display.obsNonce），之后的 tap/swipe 必须带上它。
     */
    suspend fun dumpUi(id: String?): UiTreeResult {
        var session = requireSession(id)
        if (!host.isAlive) {
            // helper 意外退出：不直接丢弃会话，先自动重启恢复并继续读屏，模型无需凭旧画面猜。
            session = recoverSessionAfterHostCrash(session)
        }
        session.display.markAgentActive()
        handleMovedToMain(session.id)?.let { moved -> throw DisplayException("APP_MOVED_TO_MAIN", moved) }
        // 加速模式：动作结果里刚附带过最新的界面树（含已签发的坐标凭据）时，模型紧接着再调 display(ui)
        // 直接复用这份观察——不再重新连一次 helper 的 UiAutomation，省掉一次 0.3~0.6s 的读屏往返。
        if (speedModeEnabled()) {
            val cached = synchronized(lock) {
                val state = watchStates[session.id] ?: return@synchronized null
                val dump = state.lastUiDump
                val fresh = SystemClock.elapsedRealtime() - state.lastUiAt <= UI_CACHE_FRESH_MS
                if (dump != null && fresh && state.lastUiNonce.isNotEmpty() && state.lastUiNonce == session.display.obsNonce) {
                    dump
                } else {
                    null
                }
            }
            if (cached != null) {
                InputTarget.noteDisplay(session.id)
                return UiTreeResult(session.toInfo(), cached, session.display.obsNonce)
            }
        }
        val displayId = session.display.displayId
        val owner = session.display.owner
        var reply = host.uiTree(displayId, owner, session.packageName, observe = true)
        // 冷启动首屏还没画出来时，窗口列表可能暂时为空，或只有窗口壳没有节点：先按会话宽限窗口等应用真正出首屏，
        // 避免把启动中误判成空壳屏（加速模式把上限减半）。若树只有窗口行但画面已有效（部分聊天应用/游戏/自绘页），立刻停止等待。
        val fastMode = speedModeEnabled()
        val nowMs = System.currentTimeMillis()
        val renderBaselineAt = maxOf(session.createdAt, session.display.frameResetAtMs)
        if (needsFirstRenderWait(reply.windowCount, reply.text, nowMs - renderBaselineAt)) {
            val waitCap = if (fastMode) FIRST_RENDER_WAIT_MS / 2 else FIRST_RENDER_WAIT_MS
            val waitUntil = renderBaselineAt + waitCap
            val shellNow = reply.windowCount > 0 && isEmptyShellTree(reply.windowCount, reply.text)
            val visualOk = shellNow && runCatching { session.display.probeFrame(80L) }.getOrDefault(false)
            if (!visualOk) {
                while (System.currentTimeMillis() < waitUntil) {
                    delay(300L)
                    val next = runCatching {
                        host.uiTree(displayId, owner, session.packageName, observe = true)
                    }.getOrNull() ?: break
                    reply = next
                    if (reply.windowCount > 0 && !isEmptyShellTree(reply.windowCount, reply.text)) break
                    if (reply.windowCount > 0 && isEmptyShellTree(reply.windowCount, reply.text) &&
                        runCatching { session.display.probeFrame(80L) }.getOrDefault(false)
                    ) break
                }
            }
        }
        // 进入新页面（尤其 WebView）首读可能只有窗口外壳/加载骨架，或页面自上次观察后已切换（可能读到半成品树）：
        // 短轮询等页面稳定（连续两次一致且无加载标记），省掉模型再调一次 ui。
        // 加速模式最多等 4 次 × 100ms（常规 8 × 150ms）。
        val lastObservedTreeDigest = synchronized(lock) { watchStates[session.id]?.last?.treeDigest ?: 0L }
        val changedSinceLastObservation = lastObservedTreeDigest != 0L && fnv1a64(reply.text) != lastObservedTreeDigest
        if (UiTreeStability.looksUnsettled(reply.toDump()) || changedSinceLastObservation) {
            var previous = reply.toDump()
            val maxPolls = if (fastMode) 4 else UiTreeStability.MAX_POLLS
            val pollMs = if (fastMode) 100L else UiTreeStability.POLL_INTERVAL_MS
            for (i in 0 until maxPolls) {
                delay(pollMs)
                val next = runCatching {
                    host.uiTree(displayId, owner, session.packageName, observe = true)
                }.getOrNull() ?: break
                reply = next
                val nextDump = next.toDump()
                if (UiTreeStability.isStablePair(previous, nextDump)) break
                previous = nextDump
            }
        }
        InputTarget.noteDisplay(session.id)
        val dump = reply.toDump()
        noteObservedTree(session, dump.windowCount, dump.text)
        // 文本模型 + 自绘/无节点界面（只有窗口行）：不签发坐标凭据，从源头挡住盲点（tap/swipe 入口还会再拦一次）。
        val noContentNodes = dump.windowCount > 0 && treeBodyLines(dump.text).isEmpty()
        val grantNonce = reply.nonce.isNotEmpty() &&
            (com.pencilcore.vapor.core.VisionCapability.currentModelSeesImages || !noContentNodes)
        if (grantNonce) session.display.obsNonce = reply.nonce
        if (reply.windowCount > 0 && dump.text.isNotBlank()) {
            synchronized(lock) { watchOf(session.id).rememberUi(dump, if (grantNonce) reply.nonce else "") }
        }
        return UiTreeResult(session.toInfo(), dump, if (grantNonce) reply.nonce else "")
    }

    /** 把已被切到主屏的应用会话自动转成「已移交主屏」记录：释放旧虚拟屏，并同时通知界面与模型。 */
    private suspend fun evictMovedToMain(session: Session): String {
        var removed = false
        synchronized(lock) {
            if (sessions.containsKey(session.id)) {
                sessions.remove(session.id)
                autoRestartStrikes.remove(session.id)
                autoRestartLastAttempt.remove(session.id)
                autoRestartFailures.remove(session.id)
                autoRestartIneffective.remove(session.packageName)
                restartExhaustedNotified.remove(session.packageName)
                if (_mainUse.value == session.id) _mainUse.value = null
                presented[session.packageName] = PresentedDisplay(
                    session.packageName,
                    session.userId,
                    System.currentTimeMillis(),
                    ownerConversationId = session.ownerConversationId,
                    sessionId = session.id,
                    displayId = session.display.displayId,
                    orientation = VirtualDisplayOrientation.of(session.display.width, session.display.height),
                )
                queueModelNotice(
                    "检测到 ${session.packageName} 已被切到主屏前台（虚拟屏 ${session.id} 已自动释放，虚拟屏上的画面已失效）。" +
                        "如需继续在虚拟屏操作，请先调用 display(action=\"recall\", package=\"${session.packageName}\") 把它收回虚拟屏；不要继续对旧虚拟屏画面操作。",
                    ownerConversationId = session.ownerConversationId,
                )
                removed = true
            }
        }
        if (!removed) {
            return "应用 ${session.packageName} 已不在虚拟屏 ${session.id} 上（已在主屏前台或虚拟屏已释放）"
        }
        activeTouches.remove(session.id)
        clearInputField(session.id)
        if (InputTarget.isCurrent(session.id)) InputTarget.noteMain()
        publishSessions()
        publishPresented()
        runCatching { session.display.release() }
        val message = "检测到 ${session.packageName} 已被切到主屏前台，虚拟屏 ${session.id} 已自动释放。" +
            "可点下方「收回虚拟屏」，或让模型用 display(action=\"recall\", package=\"${session.packageName}\") 拿回虚拟屏。"
        _notice.value = VirtualDisplayNotice(noticeSeq.incrementAndGet(), message, session.packageName)
        return message
    }

    /** 记录查询到的虚拟屏任务 id（只在拿到有效 id 时覆盖）。 */
    private fun noteVirtualTask(session: Session, loc: JSONObject) {
        val id = loc.optInt("virtualTaskId", -1)
        if (id > 0) session.taskId = id
    }

    /**
     * 是否满足「应用已切到主屏前台」的候选条件：
     * 虚拟屏上已没有该应用任务 + 主屏上存在 + 主屏当前聚焦的根任务就是该应用 + 主屏上那个任务的 taskId 与虚拟屏上记录的一致。
     * 只是主屏还残留旧任务、或主屏前台是别的应用，都不算。
     */
    private fun isMovedCandidate(session: Session, loc: JSONObject): Boolean {
        if (loc.optBoolean("onVirtual", false)) return false
        if (!loc.optBoolean("onMain", false)) return false
        if (!loc.optBoolean("mainForeground", false)) return false
        val expected = session.taskId
        val mainTaskId = loc.optInt("mainTaskId", -1)
        if (expected != null && expected > 0 && mainTaskId > 0 && mainTaskId != expected) return false
        return true
    }

    /** 连续 [MOVED_CONFIRM_STRIKES] 次命中候选才真正释放（单次命中只记一次 strike）；确认释放时返回提示文本。 */
    private suspend fun evaluateMovedToMain(session: Session, loc: JSONObject): String? {
        if (!isMovedCandidate(session, loc)) {
            synchronized(lock) { movedStrikes.remove(session.id) }
            return null
        }
        val strikes = synchronized(lock) {
            val next = (movedStrikes[session.id] ?: 0) + 1
            movedStrikes[session.id] = next
            next
        }
        if (strikes < MOVED_CONFIRM_STRIKES) return null
        synchronized(lock) { movedStrikes.remove(session.id) }
        return evictMovedToMain(session)
    }

    /**
     * 检测指定虚拟屏上的应用是否被用户/系统切到了主屏前台：
     * 是则自动释放该虚拟屏、记为「已移交主屏」可收回，并提示界面与模型；返回提示文本，否则返回 null。
     */
    suspend fun handleMovedToMain(id: String? = null): String? {
        val session = findSession(id) ?: return null
        if (!host.isAlive) return null
        val loc = runCatching { host.taskLocation(session.display.displayId, session.display.owner, session.packageName) }.getOrNull() ?: return null
        if (!loc.optBoolean("ok", false)) return null
        noteVirtualTask(session, loc)
        return evaluateMovedToMain(session, loc)
    }

    /** 扫一遍所有虚拟屏，把已切到主屏前台的会话转为已移交记录；返回产生的提示文本列表。 */
    suspend fun detectExternalMoves(): List<String> {
        val out = ArrayList<String>()
        list().forEach { info ->
            runCatching { handleMovedToMain(info.id) }.getOrNull()?.let { out += it }
        }
        return out
    }

    /** 向模型排一条系统通知（下一轮请求前注入；最多保留 8 条）。[ownerConversationId] 为通知所属会话（空 = 通用通知）。 */
    private fun queueModelNotice(text: String, ownerConversationId: String? = null) {
        synchronized(lock) {
            pendingModelNotices.addLast(ModelNotice(ownerConversationId?.takeIf { it.isNotBlank() }, text))
            while (pendingModelNotices.size > 8) pendingModelNotices.removeFirst()
        }
    }

    // ---------- 自动重启：守护循环 + 宿主崩溃自动恢复 ----------

    private suspend fun autoRestartWatchdog() {
        while (coroutineScope.isActive) {
            // 省电：没有任何虚拟屏会话、也没有待重开的会话时挂起等待（不再每 4 秒空转）；
            // 一旦新建会话（_sessions 变化）立刻恢复守护。
            val hasWork = synchronized(lock) { sessions.isNotEmpty() || pendingReopens.isNotEmpty() }
            if (!hasWork) _sessions.first { it.isNotEmpty() }
            delay(AUTO_RESTART_INTERVAL_MS)
            runCatching { autoRestartTick() }
        }
    }

    private suspend fun autoRestartTick() {
        val snapshot = list()
        if (snapshot.isNotEmpty()) {
            snapshot.forEach { info ->
                val h = runCatching { health(info.id) }.getOrNull() ?: return@forEach
                evaluateAutoRestart(info, h)
            }
        } else {
            synchronized(lock) { autoRestartStrikes.clear() }
        }
        processPendingReopens()
    }

    /**
     * 判定一块虚拟屏是否需要自动重启：
     * - helper 退出：立即触发（释放/重建时会自动拉起 helper）；
     * - 长时间收不到画面：先主动探测一次（避免只是没人截过图的误判），连续 [AUTO_RESTART_STRIKES] 次确实无帧才重启；
     * - 空壳屏：有窗口但界面树正文没有任何内容节点（应用没在虚拟屏上渲染）。每次都重新读一次界面树复核
     *   （可能只是刚打开的加载空档），避免凭旧结论误重启；
     * - 界面树看不到窗口：可能只是刚启动/页面切换，同样连续多次才重启。
     *
     * 兜底熔断：因无画面/空壳屏自动重启后仍然没有有效画面，达到 [AUTO_RESTART_INEFFECTIVE_LIMIT] 次就不再自动重启
     * （避免无限重启循环），改为给模型发一条「改用 foreground」的熔断通知。
     */
    private suspend fun evaluateAutoRestart(info: VirtualDisplayInfo, health: VirtualDisplayHealth) {
        if (health.movedToMain) {
            clearAutoRestartState(info.id)
            return
        }
        val session = findSession(info.id)
        val noFrame = if (health.frameMissing) {
            val probed = if (session != null) runCatching { session.display.probeFrame(250L) }.getOrNull() else null
            probed != true
        } else {
            false
        }
        // 空壳屏复核：重新读一次界面树（observe=false，不签发坐标凭据），确认不是页面加载中的短暂空档。
        var shell = false
        if (session != null && (health.shellScreen || session.lastObservedShell == true)) {
            val reply = runCatching {
                host.uiTree(session.display.displayId, session.display.owner, session.packageName, observe = false)
            }.getOrNull()
            if (reply == null) {
                shell = session.lastObservedShell == true
            } else {
                shell = isEmptyShellTree(reply.windowCount, reply.text)
                noteObservedTree(session, reply.windowCount, reply.text)
            }
        }
        // 空壳但画面有效 ≠ 异常：有些应用（如部分聊天应用）不向无障碍暴露节点，界面树永远只有窗口行，但画面完全正常、
        // 视觉模型能照着图操作。这种绝不能自动重启——重启会换掉 display_id、作废坐标凭据，把正在进行的任务打断。
        // 只有「空壳且探不到有效画面」（应用真的没在这块屏上渲染）才继续按空壳异常处理。
        if (shell && session != null) {
            val validFrame = runCatching { session.display.probeFrame(250L) }.getOrNull() == true
            if (!shellScreenNeedsRestart(shell, validFrame)) {
                shell = false
                synchronized(lock) {
                    autoRestartStrikes.remove(info.id)
                    autoRestartIneffective.remove(session.packageName)
                    restartExhaustedNotified.remove(session.packageName)
                }
            }
        }
        val reason: String? = when {
            !health.hostAlive -> "后台服务已退出"
            health.appOffline -> "应用已掉线（进程退出或崩溃）"
            noFrame -> if (shell) "长时间没有画面（空壳屏：界面树只有窗口行，没有任何内容节点）" else "长时间没有画面"
            shell -> "空壳屏（有窗口但界面树只有窗口行，没有任何内容节点）"
            health.accessibilityBlind -> if (health.ageMs >= AUTO_RESTART_BLIND_GRACE_MS) "界面树看不到窗口" else null
            else -> null
        }
        if (reason == null) {
            // 只清连续计数；「重启无效」计数的清零交给 noteObservedTree（只有真读到正常界面才说明渲染恢复了，
            // 不能凭 hasFrame 判断——黑帧的摘要也会让 hasFrame 为 true）。
            synchronized(lock) { autoRestartStrikes.remove(info.id) }
            return
        }
        val blankReason = noFrame || shell
        // 兜底熔断：同一应用因空壳/无画面自动重启后仍然没有有效画面，到上限就停止自动重启，提示模型改走 foreground。
        if (blankReason) {
            val ineffective = synchronized(lock) { autoRestartIneffective[info.packageName] ?: 0 }
            if (autoRestartBreakerTripped(ineffective)) {
                synchronized(lock) { autoRestartStrikes.remove(info.id) }
                val firstNotice = synchronized(lock) { restartExhaustedNotified.add(info.packageName) }
                if (firstNotice) {
                    queueModelNotice(formatAutoRestartExhaustedNotice(info.packageName, info.id, ineffective), ownerConversationId = info.ownerConversationId)
                    _notice.value = VirtualDisplayNotice(
                        id = noticeSeq.incrementAndGet(),
                        message = "虚拟屏 ${info.packageName} 重启 $ineffective 次仍无有效画面，已停止自动重启（请改用 foreground）",
                        packageName = info.packageName,
                    )
                }
                return
            }
        }
        val need = if (!health.hostAlive) 1 else AUTO_RESTART_STRIKES
        val strikes = synchronized(lock) {
            val n = (autoRestartStrikes[info.id] ?: 0) + 1
            autoRestartStrikes[info.id] = n
            n
        }
        if (strikes < need) return
        synchronized(lock) { autoRestartStrikes.remove(info.id) }
        autoRestartSession(info, reason, countIneffective = blankReason)
    }

    /**
     * 记录一次读屏/截图观察到的界面形态：空壳屏（有窗口但正文没有内容节点）标记到会话；
     * 读到正常内容说明应用能在这块虚拟屏上渲染，清零「自动重启无效」熔断计数。
     */
    private fun noteObservedTree(session: Session, windowCount: Int, treeText: String) {
        if (windowCount <= 0) return
        val shell = treeBodyLines(treeText).isEmpty()
        synchronized(lock) {
            session.lastObservedShell = shell
            if (!shell) {
                autoRestartIneffective.remove(session.packageName)
                restartExhaustedNotified.remove(session.packageName)
            }
        }
    }

    /** 模型手动 restart 成功后调用：清掉该应用的「自动重启无效」熔断计数，之后若又异常可重新自动重启。 */
    fun noteManualRestart(packageName: String) {
        if (packageName.isBlank()) return
        synchronized(lock) {
            autoRestartIneffective.remove(packageName)
            restartExhaustedNotified.remove(packageName)
        }
    }

    private fun clearAutoRestartState(id: String) {
        synchronized(lock) {
            autoRestartStrikes.remove(id)
            autoRestartLastAttempt.remove(id)
            autoRestartFailures.remove(id)
        }
    }

    private suspend fun autoRestartSession(info: VirtualDisplayInfo, reason: String, countIneffective: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (info.id in restarting) return
            val failures = (autoRestartFailures[info.id] ?: 0).coerceAtMost(3)
            val cooldown = AUTO_RESTART_COOLDOWN_MS shl failures
            val last = autoRestartLastAttempt[info.id] ?: 0L
            if (now - last < cooldown) return
            autoRestartLastAttempt[info.id] = now
        }
        try {
            val fresh = restart(info.id)
            synchronized(lock) {
                autoRestartStrikes.remove(info.id)
                autoRestartLastAttempt.remove(info.id)
                autoRestartFailures.remove(info.id)
                pendingReopens.removeAll { it.packageName == info.packageName }
                // 重启只代表重新建了屏：若之后仍无有效画面（空壳/黑屏），这次重启记作「重启无效」，累计到上限就熔断。
                if (countIneffective) {
                    autoRestartIneffective[info.packageName] = (autoRestartIneffective[info.packageName] ?: 0) + 1
                }
            }
            queueModelNotice(
                "虚拟屏 ${info.packageName} ${reason}，已自动重启恢复：旧 display_id=${info.id} 已失效，新 display_id=${fresh.id}（displayId=${fresh.display.displayId}）。" +
                    "请用新 display_id 重新调用 display(action=\"ui\") 或 screenshot 观察最新界面，不要沿用旧画面坐标或猜测点击位置。",
                ownerConversationId = info.ownerConversationId ?: fresh.ownerConversationId,
            )
            _notice.value = VirtualDisplayNotice(
                id = noticeSeq.incrementAndGet(),
                message = "虚拟屏 ${info.packageName} ${reason}，已自动重启恢复",
                packageName = info.packageName,
            )
        } catch (t: Throwable) {
            val stillExists = findSession(info.id) != null
            val fails = synchronized(lock) {
                val f = (autoRestartFailures[info.id] ?: 0) + 1
                autoRestartFailures[info.id] = f
                f
            }
            // 旧屏已释放但重新打开失败：转入后台自动重试队列，稍后按退避时间重新打开应用。
            if (!stillExists) queuePendingReopen(info, reason)
            queueModelNotice(
                "虚拟屏 ${info.packageName}（${info.id}）${reason}，自动重启失败：${t.message ?: t.javaClass.simpleName}。" +
                    "请不要猜测界面或盲点坐标；可稍后调用 display(action=\"restart\", display_id=\"${info.id}\")，若仍失败请如实告知用户。",
                ownerConversationId = info.ownerConversationId,
            )
            if (fails == 1) {
                _notice.value = VirtualDisplayNotice(
                    id = noticeSeq.incrementAndGet(),
                    message = "虚拟屏 ${info.packageName} 自动重启失败：${t.message ?: "未知错误"}，稍后会自动重试",
                    packageName = info.packageName,
                )
            }
        }
    }

    private fun queuePendingReopen(info: VirtualDisplayInfo, reason: String) {
        synchronized(lock) {
            val samePkgRunning = sessions.values.any {
                it.packageName == info.packageName && (info.userId < 0 || it.userId == info.userId)
            }
            if (samePkgRunning || pendingReopens.any { it.packageName == info.packageName }) return
            pendingReopens.add(
                PendingReopen(
                    packageName = info.packageName,
                    userId = info.userId,
                    ownerConversationId = info.ownerConversationId,
                    reason = reason,
                    orientation = info.orientation,
                    attempts = 0,
                    nextAtMs = SystemClock.elapsedRealtime() + AUTO_RESTART_RETRY_MS,
                ),
            )
        }
    }

    private suspend fun processPendingReopens() {
        val now = SystemClock.elapsedRealtime()
        var picked: PendingReopen? = null
        synchronized(lock) {
            if (pendingReopens.isEmpty()) return
            pendingReopens.removeAll { pending -> sessions.values.any { it.packageName == pending.packageName } }
            if (pendingReopens.isEmpty() || sessions.size >= seatMax()) return
            val idx = pendingReopens.indexOfFirst { now >= it.nextAtMs }
            if (idx < 0) return
            picked = pendingReopens.removeAt(idx)
        }
        val p = picked ?: return
        try {
            val fresh = openApp(p.packageName, p.userId, p.ownerConversationId, orientation = p.orientation, rememberOrientation = false)
            queueModelNotice(
                "虚拟屏 ${p.packageName}（此前${p.reason}）已自动重启恢复：新 display_id=${fresh.id}（displayId=${fresh.display.displayId}）。" +
                    "请重新调用 display(action=\"ui\") 或 screenshot 观察界面，不要沿用旧画面坐标。",
                ownerConversationId = p.ownerConversationId ?: fresh.ownerConversationId,
            )
            _notice.value = VirtualDisplayNotice(
                id = noticeSeq.incrementAndGet(),
                message = "虚拟屏 ${p.packageName} 已自动重启恢复",
                packageName = p.packageName,
            )
        } catch (t: Throwable) {
            val attempts = p.attempts + 1
            if (attempts < AUTO_RESTART_MAX_ATTEMPTS) {
                p.attempts = attempts
                p.nextAtMs = SystemClock.elapsedRealtime() + AUTO_RESTART_RETRY_MS * (1L shl attempts)
                synchronized(lock) {
                    if (pendingReopens.none { it.packageName == p.packageName }) pendingReopens.add(p)
                }
            } else {
                queueModelNotice(
                    "虚拟屏 ${p.packageName} 自动重启失败（已重试 $attempts 次）：${t.message ?: t.javaClass.simpleName}。" +
                        "请勿盲猜界面；可调用 display(action=\"open_app\", package=\"${p.packageName}\") 重试，或如实告知用户需手动重新打开。",
                    ownerConversationId = p.ownerConversationId,
                )
                _notice.value = VirtualDisplayNotice(
                    id = noticeSeq.incrementAndGet(),
                    message = "虚拟屏 ${p.packageName} 自动重启失败：${t.message ?: "未知错误"}",
                    packageName = p.packageName,
                )
            }
        }
    }

    /** 工具动作遇到 helper 意外退出时：就地自动重启该虚拟屏并返回新会话；失败则抛出带指引的 HOST_DEAD。 */
    private suspend fun recoverSessionAfterHostCrash(session: Session): Session {
        val fresh = runCatching { restart(session.id) }.getOrElse { t ->
            throw DisplayException(
                "HOST_DEAD",
                "虚拟屏后台服务已退出，自动重启失败：${t.message ?: t.javaClass.simpleName}。" +
                    "可调用 display(action=\"restart\", display_id=\"${session.id}\") 重试，或如实告知用户；不要猜测界面或盲点坐标。",
            )
        }
        queueModelNotice(
            "虚拟屏 ${session.packageName} 的后台服务已退出，已自动重启恢复：旧 display_id=${session.id} 已失效，新 display_id=${fresh.id}（displayId=${fresh.display.displayId}）。" +
                "请使用新 display_id 重新观察界面，不要沿用旧画面坐标。",
            ownerConversationId = session.ownerConversationId ?: fresh.ownerConversationId,
        )
        _notice.value = VirtualDisplayNotice(
            id = noticeSeq.incrementAndGet(),
            message = "虚拟屏 ${session.packageName} 后台服务已退出，已自动重启恢复",
            packageName = session.packageName,
        )
        return fresh
    }

    /**
     * 重启虚拟屏：关闭当前会话并释放旧虚拟屏，再用同一应用与用户重新建屏启动；
     * helper 已退出时 [openApp] 会自动重新拉起。重启期间该会话的旧 id 会被移除，调用方需使用返回的新会话 id。
     */
    suspend fun restart(id: String? = null): Session {
        val session = requireSession(id)
        synchronized(lock) {
            if (!restarting.add(session.id)) {
                throw DisplayException("RESTART_IN_PROGRESS", "虚拟屏 ${session.id} 正在重启，请稍候")
            }
        }
        try {
            val pkg = session.packageName
            val userId = session.userId
            val ownerConversationId = session.ownerConversationId
            // 重启沿用当前方向（横屏里重启仍是横屏）；不把它写回「按应用记住的方向」，默认方向继续跟随主屏。
            val orientation = VirtualDisplayOrientation.of(session.display.width, session.display.height)
            // 先确认旧虚拟屏真的释放成功（任务已清空、系统已确认），再摘会话；否则保留会话并把释放状态如实抛出。
            activeTouches.remove(session.id)
            val released = runCatching { session.display.release() }.getOrDefault(false)
            if (!released) {
                throw DisplayException("RELEASE_PENDING", "旧虚拟屏 ${session.id} 释放未确认完成（应用任务未清空或系统未确认），未重启；请稍后重试。")
            }
            clearInputField(session.id)
            synchronized(lock) {
                sessions.remove(session.id)
                watchStates.remove(session.id)
                movedStrikes.remove(session.id)
                if (_mainUse.value == session.id) _mainUse.value = null
            }
            if (InputTarget.isCurrent(session.id)) InputTarget.noteMain()
            publishSessions()
            delay(180L)
            val fresh = openApp(pkg, userId, ownerConversationId, orientation = orientation, rememberOrientation = false)
            synchronized(lock) {
                autoRestartStrikes.remove(session.id)
                autoRestartLastAttempt.remove(session.id)
                autoRestartFailures.remove(session.id)
                stuckRestartCooldownUntil.remove(session.id)
                pendingReopens.removeAll { it.packageName == pkg }
            }
            return fresh
        } finally {
            synchronized(lock) { restarting.remove(session.id) }
        }
    }

    /**
     * 分配一个全新的虚拟屏槽位名（vd-<seq>），绝不复用已经发出去的旧名。
     * 系统回收虚拟屏后会复用 displayId，不能再拿 vd-<displayId> 当会话 id：否则新屏会占用旧屏的名字，
     * 模型手里过期的 display_id 也会误命中新屏。序号单调递增并落盘，跨进程重启也不回退。
     * 调用方必须持有 [lock]。
     */
    private fun nextSessionIdLocked(): String {
        val seq = sessionIdSeq.incrementAndGet()
        sessionIdPrefs.edit().putLong(KEY_SESSION_ID_SEQ, seq).commit()
        return "vd-$seq"
    }

    private fun requireSession(id: String?): Session =
        findSession(id) ?: throw DisplayException(
            "NO_DISPLAY",
            if (synchronized(lock) { sessions.isEmpty() }) "当前没有打开的后台虚拟屏，先用 display(action=\"open_app\") 打开一个应用"
            else "找不到指定的虚拟屏：$id，可用 display(action=\"list\") 查看",
        )

    suspend fun openApp(
        packageName: String,
        userId: Int = -2,
        /** 发起本次虚拟屏任务的会话 id（取自工具协程上下文 ConversationScope）。 */
        ownerConversationId: String? = null,
        /** 期望方向：null = 用该应用记住的方向，没有记录则跟随主屏当前形状（显式指定会覆盖记录）。 */
        orientation: VirtualDisplayOrientation? = null,
        /** 是否把本次 [orientation] 记为这个应用的首选方向（重启 / 后台重开沿用旧方向时不改写记录）。 */
        rememberOrientation: Boolean = orientation != null,
    ): Session {
        // 思路参考 dsh-Go（AGPL-3.0）BackgroundPolicy.MIN_SDK 的结论：Android 14 以下没有可信虚拟屏的独立焦点/防焦点抢占能力，
        // 输入可能漏到主屏，直接拒绝建屏（Vapor 独立实现）。
        if (Build.VERSION.SDK_INT < PhoneSeatsPolicy.MIN_SDK) {
            throw DisplayException("UNSUPPORTED_SDK", DisplayErrors.message("UNSUPPORTED_SDK"))
        }
        val pkg = packageName.trim()
        if (pkg.isEmpty()) throw DisplayException("EMPTY_PACKAGE", "缺少 package 参数")
        if (isSelfVirtualDisplayPackage(pkg, appContext.packageName)) {
            throw DisplayException(
                "SELF_NOT_ALLOWED",
                "虚拟屏不能调用自己：禁止把 Vapor（${appContext.packageName}）放进虚拟屏，避免递归运行与死循环。要调整 Vapor 请优先用 vapor_* 工具；要让用户看到 Vapor 请用 foreground(action=\"open_app\", package=\"${appContext.packageName}\") 把它拉到主屏前台。",
            )
        }
        val pm = appContext.packageManager
        if (userId < 0 && runCatching { pm.getApplicationInfo(pkg, 0) }.isFailure) {
            throw DisplayException("APP_NOT_INSTALLED", "设备上没有安装应用：$pkg")
        }

        var takenOver: Session? = null
        var needsSeat = false
        synchronized(lock) {
            val same = sessions.values.firstOrNull { it.packageName == pkg && (userId < 0 || it.userId == userId) }
            if (same != null) {
                val sameOwner = same.ownerConversationId
                val caller = ownerConversationId?.takeIf { it.isNotBlank() }
                // 原任务已空闲：新任务直接抢占 owner 并复用这块虚拟屏，而不是报 APP_ALREADY_ON_VIRTUAL_DISPLAY。
                val canSteal = sameOwner != null && caller != null && sameOwner != caller &&
                    !ConversationRunState.isRunning(sameOwner)
                if (canSteal) {
                    same.ownerConversationId = caller
                    takenOver = same
                } else {
                    val reason = if (sameOwner != null && caller != null && sameOwner != caller) "属于仍在运行的其它会话" else ""
                    throw DisplayException(
                        "APP_ALREADY_ON_VIRTUAL_DISPLAY",
                        "$pkg 已经在虚拟屏 ${same.id} 上运行${if (reason.isNotEmpty()) "（$reason）" else ""}；同一个应用不能同时开在两块屏上，请直接操作它（切换横竖屏用 display(action=\"rotate\")），或先 display(action=\"close\")",
                    )
                }
            } else {
                needsSeat = sessions.size >= seatMax()
            }
        }
        // 槽位已满：只要存在没有会话在实时使用的虚拟屏，就直接收回它的槽位给本次打开用（不再弹「虚拟屏已满」提示）。
        var reclaimedFrom: String? = null
        if (needsSeat) {
            val evicted = reclaimIdleSeat()
            reclaimedFrom = evicted?.packageName
            if (evicted == null && synchronized(lock) { sessions.size >= seatMax() }) {
                throw seatFullError("打开 $pkg")
            }
        }
        takenOver?.let { existing ->
            // 接管的是已在运行的虚拟屏：沿用原屏与应用状态，不重新建屏启动。
            InputTarget.noteDisplay(existing.id)
            if (_notice.value?.packageName == pkg) _notice.value = null
            publishSessions()
            return existing
        }

        val startErr = host.ensureStarted()
        if (startErr != null) throw DisplayException("HOST_UNAVAILABLE", "无法启动虚拟屏后台服务：$startErr")

        val metrics = displayMetrics()
        val targetOrientation = orientation ?: rememberedOrientation(pkg)
        val (openW, openH) = VirtualDisplayOrientation.orient(metrics.first, metrics.second, targetOrientation)
        val display = AgentDisplay.create(host, openW, openH, metrics.third, preferredRefreshRate())
        val launch = try {
            host.startApp(display.displayId, display.owner, pkg, userId)
        } catch (e: DisplayException) {
            runCatching { display.release() }
            throw e
        }
        if (!launch.optBoolean("ok", false)) {
            val code = launch.optString("code")
            val detail = launch.optString("output").trim().take(160).ifBlank { launch.optString("message").trim().take(160) }
            runCatching { display.release() }
            if (code in DisplayErrors.GUARD_CODES) {
                throw DisplayException(code, DisplayErrors.message(code, launch.optString("message").takeIf { it.isNotBlank() }))
            }
            if (code == "LAUNCH_UNCONFIRMED") {
                val onMain = launch.optBoolean("onMain", false)
                throw DisplayException(
                    "LAUNCH_UNCONFIRMED",
                    "已在虚拟屏上发起启动 $pkg，但确认超时：虚拟屏上没有出现该应用" +
                        (if (onMain) "（它跑到了主屏前台）" else "（可能启动失败，或应用没有可显示的主界面）") +
                        "。已释放这块虚拟屏；可先 display(action=\"list\") 确认状态后重试。",
                )
            }
            throw DisplayException(
                "LAUNCH_FAILED",
                "已在后台建屏，但启动 $pkg 失败（应用未安装到该用户，或没有桌面入口）" + if (detail.isNotBlank()) "：$detail" else "",
            )
        }
        val session = synchronized(lock) {
            val id = nextSessionIdLocked()
            watchStates.remove(id)
            Session(
                id,
                display,
                pkg,
                userId,
                System.currentTimeMillis(),
                ownerConversationId = ownerConversationId?.takeIf { it.isNotBlank() },
                reclaimedFromPackage = reclaimedFrom,
            ).also {
                sessions[id] = it
                presented.remove(pkg)
            }
        }
        // 刚在后台虚拟屏打开应用：之后的操作目标默认就是这块屏。
        InputTarget.noteDisplay(session.id)
        if (rememberOrientation && orientation != null) rememberOrientation(pkg, orientation)
        if (_notice.value?.packageName == pkg) _notice.value = null
        publishSessions()
        publishPresented()
        return session
    }

    /**
     * 切换虚拟屏方向（横屏 ↔ 竖屏），不重启应用：
     * 把虚拟屏宽高互换（长边 / 短边不变）并重建取帧 reader，应用按新尺寸重新布局，任务与页面状态保留。
     * 旧界面树 / 坐标凭据 / 输入框抓取结果随尺寸变化一并作废，调用方需重新观察界面。
     * [orientation] 为 null 时在当前方向的反方向之间切换；显式指定目标方向时同步记为这个应用的首选方向。
     */
    suspend fun setOrientation(id: String? = null, orientation: VirtualDisplayOrientation? = null): Session {
        var session = requireSession(id)
        if (!host.isAlive) {
            // helper 退出过：先自动重启恢复会话，再切方向（重启本身沿用当前方向）。
            session = recoverSessionAfterHostCrash(session)
        }
        handleMovedToMain(session.id)?.let { moved -> throw DisplayException("APP_MOVED_TO_MAIN", moved) }
        synchronized(lock) {
            if (session.id in orientationChanging) {
                throw DisplayException("ORIENTATION_IN_PROGRESS", "虚拟屏 ${session.id} 正在切换横竖屏，请稍候")
            }
            if (session.id in restarting) {
                throw DisplayException("RESTART_IN_PROGRESS", "虚拟屏 ${session.id} 正在重启，请稍候再切换横竖屏")
            }
            orientationChanging.add(session.id)
        }
        try {
            val d = session.display
            val current = VirtualDisplayOrientation.of(d.width, d.height)
            val target = orientation ?: current.flipped()
            val (newW, newH) = VirtualDisplayOrientation.orient(d.width, d.height, target)
            if (d.width == newW && d.height == newH) {
                // 已经是目标方向（或正方形屏幕无法再换）：只记住选择，不折腾应用。
                rememberOrientation(session.packageName, target)
                return session
            }
            // 旋转/换尺寸前先取消进行中的触控，避免虚拟屏里的应用停在按下态。
            runCatching { cancelTouch(session.id) }
            val ok = runCatching { d.resize(newW, newH, d.dpi) }.getOrDefault(false)
            if (!ok) {
                throw DisplayException(
                    "ROTATE_FAILED",
                    "切换${target.labelZh}失败：系统拒绝把虚拟屏调整为 ${newW}x${newH}（或虚拟屏已释放）；请稍后重试或重启虚拟屏。",
                )
            }
            activeTouches.remove(session.id)
            clearInputField(session.id)
            synchronized(lock) {
                // 界面树坐标与比较基线都基于旧尺寸，换方向后整份作废，让下一次 ui/动作重新签发。
                watchStates.remove(session.id)
                session.lastObservedShell = null
            }
            rememberOrientation(session.packageName, target)
            publishSessions()
            return session
        } finally {
            synchronized(lock) { orientationChanging.remove(session.id) }
        }
    }

    /**
     * 收回虚拟屏：
     * - 正在主屏全屏接管的会话：直接退出全屏接管，应用和虚拟屏原样保留（不重启）；
     * - 之前「移交主屏」后主屏上还有任务的：新建一块虚拟屏，优先把主屏上该应用的任务整体移过来（保留页面状态）；
     *   主屏任务已不存在时，直接在虚拟屏上重新拉起该应用（restoredFromMain=false）。
     * - 显式指定 package 但 presented 无记录（用户手动在主屏打开过该应用 / 记录已丢失 / 虚拟屏被自动释放）：
     *   不再直接 NO_PRESENTED_APP，同样尝试把主屏上该应用的任务迁入新虚拟屏；主屏也没任务时才报错。
     */
    suspend fun recallToDisplay(
        packageName: String? = null,
        /** 发起收回操作的会话 id；未指定时沿用原来移交记录里的所属会话。 */
        ownerConversationId: String? = null,
        /** 期望方向：null = 沿用移交前的方向（记录中有），否则用该应用记住的方向 / 跟随主屏。 */
        orientation: VirtualDisplayOrientation? = null,
    ): Session {
        val want = packageName?.trim()?.takeIf { it.isNotEmpty() }
        // 主屏全屏接管中：收回 = 退出全屏接管，应用一直在这块虚拟屏上，什么都不用搬。
        synchronized(lock) {
            val useSession = _mainUse.value?.let { sessions[it] }
            if (useSession != null && (want == null || useSession.packageName == want)) {
                _mainUse.value = null
                return useSession
            }
        }
        if (Build.VERSION.SDK_INT < PhoneSeatsPolicy.MIN_SDK) {
            throw DisplayException("UNSUPPORTED_SDK", DisplayErrors.message("UNSUPPORTED_SDK"))
        }
        val (pkg, record, needsSeat) = synchronized(lock) {
            val target = packageName?.trim()?.takeIf { it.isNotEmpty() }
                ?: presented.values.lastOrNull()?.packageName
                ?: throw DisplayException("NO_PRESENTED_APP", "没有已移交主屏的应用可以收回")
            if (isSelfVirtualDisplayPackage(target, appContext.packageName)) {
                throw DisplayException(
                    "SELF_NOT_ALLOWED",
                    "虚拟屏不能调用自己：禁止把 Vapor（${appContext.packageName}）收回到虚拟屏；要调整 Vapor 请优先用 vapor_* 工具，要让用户看到 Vapor 请用 foreground(action=\"open_app\", package=\"${appContext.packageName}\") 把它拉到主屏前台。",
                )
            }
            val same = sessions.values.firstOrNull { it.packageName == target }
            if (same != null) {
                throw DisplayException(
                    "APP_ALREADY_ON_VIRTUAL_DISPLAY",
                    "$target 已经在虚拟屏 ${same.id} 上运行，无需收回",
                )
            }
            // 显式指定 package 时允许没有 presented 记录：用户可能手动在真实主屏打开过它（或记录丢失），
            // 主屏上仍有该应用任务栈时照样能整体迁入（保页面状态）；是否真的能迁由后面的 moveToDisplay 结果决定。
            val rec = presented[target]
            Triple(target, rec, sessions.size >= seatMax())
        }
        // 槽位已满：有空闲虚拟屏（没有会话在实时使用）就直接收回它的槽位给本次收回用。
        var reclaimedFrom: String? = null
        if (needsSeat) {
            val evicted = reclaimIdleSeat()
            reclaimedFrom = evicted?.packageName
            if (evicted == null && synchronized(lock) { sessions.size >= seatMax() }) {
                throw seatFullError("收回 $pkg")
            }
        }

        val startErr = host.ensureStarted()
        if (startErr != null) throw DisplayException("HOST_UNAVAILABLE", "无法启动虚拟屏后台服务：$startErr")

        val metrics = displayMetrics()
        val targetOrientation = orientation ?: record?.orientation ?: rememberedOrientation(pkg)
        val (recallW, recallH) = VirtualDisplayOrientation.orient(metrics.first, metrics.second, targetOrientation)
        val display = AgentDisplay.create(host, recallW, recallH, metrics.third, preferredRefreshRate())
        val move = runCatching { host.moveToDisplay(0, display.displayId, display.owner, pkg) }.getOrNull()
        val movedFromMain = move != null && move.optBoolean("ok", false)
        if (!movedFromMain) {
            if (record == null) {
                // 没有移交记录，主屏上也找不到该应用任务：释放刚建的屏，按旧语义报 NO_PRESENTED_APP 让模型 open_app。
                runCatching { display.release() }
                val detail = move?.optString("code").orEmpty()
                throw DisplayException(
                    "NO_PRESENTED_APP",
                    "主屏上没有找到 $pkg 的任务，也没有已移交记录" + (if (detail.isNotBlank()) "（$detail）" else "") +
                        "；可先用 display(action=\"open_app\", package=\"$pkg\") 重新打开",
                )
            }
            val launch = runCatching { host.startApp(display.displayId, display.owner, pkg, record.userId) }.getOrNull()
            if (launch == null || !launch.optBoolean("ok", false)) {
                val detail = move?.optString("code").orEmpty().ifBlank { launch?.optString("code").orEmpty() }
                runCatching { display.release() }
                throw DisplayException(
                    "RECALL_FAILED",
                    "收回 $pkg 到虚拟屏失败（主屏任务不存在且重新启动也失败）" + if (detail.isNotBlank()) "：$detail" else "",
                )
            }
        }
        val session = synchronized(lock) {
            val id = nextSessionIdLocked()
            Session(
                id,
                display,
                pkg,
                record?.userId ?: -2,
                System.currentTimeMillis(),
                ownerConversationId = ownerConversationId?.takeIf { it.isNotBlank() } ?: record?.ownerConversationId,
                reclaimedFromPackage = reclaimedFrom,
                restoredFromMain = movedFromMain,
            ).also {
                sessions[id] = it
                presented.remove(pkg)
            }
        }
        if (orientation != null) rememberOrientation(pkg, orientation)
        InputTarget.noteDisplay(session.id)
        _notice.value = null
        publishSessions()
        publishPresented()
        return session
    }

    /**
     * 虚拟屏刷新率：默认 30Hz 省电档；只有开启「虚拟屏高性能模式」才请求 60Hz。
     * 读取 App 设置（SettingsStore 存在 vapor_settings / settings_json 里的 virtualDisplayHighPerf，默认关）。
     */
    private fun preferredRefreshRate(): Float {
        val high = runCatching { VirtualDisplaySettings.highPerf() }.getOrDefault(false)
        return if (high) 60f else 30f
    }

    private fun displayMetrics(): Triple<Int, Int, Int> {
        // 取默认显示器的真实物理尺寸/密度（DisplayManager），不用本应用窗口的 WindowMetrics：
        // Vapor 自己处在 OPPO/ColorOS 小窗、分屏或自由窗口时，窗口度量（含 maximumWindowMetrics）也可能只是
        // 窗口可用区域，会把虚拟屏按小窗尺寸建小；物理屏尺寸与 Vapor 怎么显示无关。
        val fallback = appContext.resources.displayMetrics
        val dm = appContext.getSystemService(DisplayManager::class.java)
        val display = runCatching { dm?.getDisplay(Display.DEFAULT_DISPLAY) }.getOrNull()
        val real = DisplayMetrics()
        val hasReal = display != null && runCatching { display.getRealMetrics(real) }.isSuccess &&
            real.widthPixels > 0 && real.heightPixels > 0
        val width = (if (hasReal) real.widthPixels else fallback.widthPixels).coerceIn(320, 4096)
        val height = (if (hasReal) real.heightPixels else fallback.heightPixels).coerceIn(320, 4096)
        val dpi = (if (hasReal) real.densityDpi else fallback.densityDpi).coerceIn(120, 960)
        return Triple(width, height, dpi)
    }

    private suspend fun withSession(id: String?, block: suspend (Session) -> Unit) {
        var session = requireSession(id)
        if (!host.isAlive) {
            // helper 退出时就地自动重启并继续本次动作，避免会话被直接判死、模型只能盲猜。
            session = recoverSessionAfterHostCrash(session)
        }
        handleMovedToMain(session.id)?.let { moved ->
            throw DisplayException("APP_MOVED_TO_MAIN", moved)
        }
        block(session)
    }

    /**
     * 文本模型 + 自绘/无节点界面：坐标动作直接拒绝（VISION_REQUIRED）。
     * 这类界面没有节点、文本模型又看不到画面，任何 tap/swipe 都是盲猜；放行只会空点、累积无变化计数甚至触发自动重启。
     * 用户手动点画布（byUser）不受限制。
     */
    private fun requireVisionForShell(s: Session, byUser: Boolean) {
        if (byUser) return
        if (com.pencilcore.vapor.core.VisionCapability.currentModelSeesImages) return
        if (s.lastObservedShell == true) {
            throw DisplayException("VISION_REQUIRED", formatVisionRequiredNotice(s.packageName, s.id))
        }
    }

    suspend fun tap(
        id: String?,
        x: Float,
        y: Float,
        durationMs: Long = 60L,
        byUser: Boolean = false,
        taps: Int = 1,
        intervalMs: Long = 90L,
    ): Boolean {
        var ok = false
        withSession(id) { s ->
            s.display.markAgentActive()
            requireVisionForShell(s, byUser)
            paceAgentAction(s, byUser)
            val w = s.display.width.coerceAtLeast(1).toFloat()
            val h = s.display.height.coerceAtLeast(1).toFloat()
            // 模型传入的是读屏图像素坐标（与最近一次附图同尺寸）：先按读屏图↔源屏比例换算回源屏像素，再做范围校验 / 抖动 / 注入；
            // 用户手动点画布（byUser=true）传的就是源屏像素，不换算。
            val rawX = if (byUser) x else s.display.modelToSourceX(x)
            val rawY = if (byUser) y else s.display.modelToSourceY(y)
            val cx = rawX.coerceIn(0f, w)
            val cy = rawY.coerceIn(0f, h)
            // 全应用保护：加速模式的极短点击也至少保持 60ms，并按拟人化时长抖动（普通点击 55–125ms，长按保持原值）。
            val tapDuration = if (!byUser) HumanizedInput.tapDurationMs(durationMs) else durationMs
            // Agent 的坐标动作走严格校验：必须带界面观察签发的 nonce（helper 侧一次性消费、30 秒过期）并核对前台包名；
            // 用户手动点按只校验 owner / 锁屏。Agent 落点加 ≤1px 的随机微偏移，避免每次精准落在同一像素，同时不影响命中。
            val tapPoint = if (!byUser) HumanizedInput.jitterPoint(cx, cy, w, h) else null
            val tapX = tapPoint?.x ?: cx
            val tapY = tapPoint?.y ?: cy
            val strict = !byUser
            val tapCount = taps.coerceIn(1, 3)
            val tapGap = intervalMs.coerceIn(40L, 140L)
            ok = host.tap(
                s.display.displayId, s.display.owner, tapX, tapY, tapDuration, s.packageName, s.display.obsNonce, strict,
                taps = tapCount, intervalMs = tapGap,
            )
            if (ok) {
                // 任何一次成功的坐标动作都会让旧观察失效（helper 已清 nonce，这里同步清本地副本）。
                s.display.obsNonce = ""
                // 只有 Agent 的工具操作才更新「当前操作目标」；用户在画布上手动点按不该改变 Agent 后续返回/默认落点。
                if (!byUser) InputTarget.noteDisplay(s.id)
                emitEffect(s.id, false, tapX / w, tapY / h, tapX / w, tapY / h, tapDuration > 350L, tapDuration.toInt())
                // 点击后自动抓取输入框：点击位置落在可编辑控件上就记录该输入框（界面显示 + 模型可用）；双击不抓取。
                if (tapCount == 1 && tapDuration <= 350L) {
                    // 加速模式：点击后等待输入框焦点的停顿减半（参考 DeskDive Fast 节奏），不改变点击语义。
                    delay(if (!byUser && speedModeEnabled()) 35L else 90L)
                    var cap = runCatching { captureInputFieldNow(s.id, tapX, tapY) }.getOrNull()
                    if (cap == null) {
                        // 部分页面（Compose / WebView 输入框、弹出动画）焦点就绪稍慢：再等一拍按焦点重抓一次。
                        delay(110L)
                        cap = runCatching { captureInputFieldNow(s.id) }.getOrNull()
                    }
                    if (cap != null && !cap.focused) {
                        // 节点偶尔滞后报告焦点：稍后再读一次，但不重复点击、不影响已抓到的输入框。
                        delay(80L)
                        runCatching { captureInputFieldNow(s.id) }
                    }
                }
            }
        }
        return ok
    }

    suspend fun swipe(
        id: String?,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 300L,
        byUser: Boolean = false,
    ): Boolean {
        var ok = false
        withSession(id) { s ->
            s.display.markAgentActive()
            requireVisionForShell(s, byUser)
            paceAgentAction(s, byUser)
            val w = s.display.width.coerceAtLeast(1).toFloat()
            val h = s.display.height.coerceAtLeast(1).toFloat()
            // 模型传入的是读屏图像素坐标（与最近一次附图同尺寸）：换算回源屏像素后再注入（用户手动滑画布 byUser=true 已是源屏像素，不换算）。
            val sx1 = if (byUser) x1 else s.display.modelToSourceX(x1)
            val sy1 = if (byUser) y1 else s.display.modelToSourceY(y1)
            val sx2 = if (byUser) x2 else s.display.modelToSourceX(x2)
            val sy2 = if (byUser) y2 else s.display.modelToSourceY(y2)
            // 全应用保护：Agent 滑动时长做 ±12% 拟人化抖动（普通滑动约 264–372ms，长滑只上浮不缩短）。
            val swipeDuration = if (!byUser) HumanizedInput.swipeDurationMs(durationMs) else durationMs
            ok = host.swipe(s.display.displayId, s.display.owner, sx1, sy1, sx2, sy2, swipeDuration, s.packageName, s.display.obsNonce, strict = !byUser)
            if (ok) {
                s.display.obsNonce = ""
                if (!byUser) InputTarget.noteDisplay(s.id)
                emitEffect(s.id, true, sx1 / w, sy1 / h, sx2 / w, sy2 / h, false, swipeDuration.toInt())
            }
        }
        return ok
    }

    /** 浮层画布用：归一化坐标 [0,1] 点按（长按传 longPress=true）。 */
    suspend fun tapNormalized(
        id: String?,
        nx: Float,
        ny: Float,
        longPress: Boolean = false,
        byUser: Boolean = false,
    ): Boolean {
        val session = requireSession(id)
        return if (byUser) {
            val x = (nx.coerceIn(0f, 1f) * (session.display.width - 1).coerceAtLeast(1)).roundToInt().toFloat()
            val y = (ny.coerceIn(0f, 1f) * (session.display.height - 1).coerceAtLeast(1)).roundToInt().toFloat()
            tap(session.id, x, y, if (longPress) 650L else 60L, byUser = true)
        } else {
            // 模型/工具侧坐标是读屏图像素：把 [0,1] 换算到当前读屏图坐标范围，避免先换成源屏像素又被当成模型坐标二次换算。
            val maxX = (session.display.modelImageWidth - 1).coerceAtLeast(1).toFloat()
            val maxY = (session.display.modelImageHeight - 1).coerceAtLeast(1).toFloat()
            tap(
                session.id,
                nx.coerceIn(0f, 1f) * maxX,
                ny.coerceIn(0f, 1f) * maxY,
                if (longPress) 650L else 60L,
                byUser = false,
            )
        }
    }

    /** 浮层画布用：归一化坐标 [0,1] 滑动。 */
    suspend fun swipeNormalized(
        id: String?,
        sx: Float,
        sy: Float,
        ex: Float,
        ey: Float,
        durationMs: Int,
        byUser: Boolean = false,
    ): Boolean {
        val session = requireSession(id)
        val ms = durationMs.coerceIn(160, 900).toLong()
        if (byUser) {
            val w = (session.display.width - 1).coerceAtLeast(1).toFloat()
            val h = (session.display.height - 1).coerceAtLeast(1).toFloat()
            return swipe(
                session.id,
                (sx.coerceIn(0f, 1f) * w).roundToInt().toFloat(),
                (sy.coerceIn(0f, 1f) * h).roundToInt().toFloat(),
                (ex.coerceIn(0f, 1f) * w).roundToInt().toFloat(),
                (ey.coerceIn(0f, 1f) * h).roundToInt().toFloat(),
                ms,
                byUser = true,
            )
        }
        // 非用户路径（调试/脚本）：按当前读屏图坐标范围换算成模型坐标再走统一入口。
        val mw = (session.display.modelImageWidth - 1).coerceAtLeast(1).toFloat()
        val mh = (session.display.modelImageHeight - 1).coerceAtLeast(1).toFloat()
        return swipe(
            session.id,
            sx.coerceIn(0f, 1f) * mw,
            sy.coerceIn(0f, 1f) * mh,
            ex.coerceIn(0f, 1f) * mw,
            ey.coerceIn(0f, 1f) * mh,
            ms,
            byUser = false,
        )
    }

    /** 一笔正在进行中的实时触控（按下 → 移动… → 抬起/取消）。 */
    private class ActiveTouch(
        val downTime: Long,
        val startX: Float,
        val startY: Float,
        var lastX: Float,
        var lastY: Float,
    )

    private val activeTouches = java.util.concurrent.ConcurrentHashMap<String, ActiveTouch>()

    /** 用户接管后的实时触控：按下即注入 ACTION_DOWN，应用能即时响应按下态；长按由应用自己判定。 */
    fun touchDown(id: String?, nx: Float, ny: Float, byUser: Boolean = true): Boolean {
        val s = findSession(id) ?: return false
        // 用户开始操作：进入热区窗口，解除静态降频（否则停一会儿再点，第一帧要等最多 0.5 秒才刷新）。
        s.display.markAgentActive()
        val w = s.display.width.coerceAtLeast(1).toFloat()
        val h = s.display.height.coerceAtLeast(1).toFloat()
        s.display.obsNonce = ""
        val ok = host.postTouch(s.display.displayId, s.display.owner, "down", nx.coerceIn(0f, 1f) * (w - 1f), ny.coerceIn(0f, 1f) * (h - 1f))
        if (ok) {
            activeTouches[s.id] = ActiveTouch(SystemClock.uptimeMillis(), nx, ny, nx, ny)
            // 按下立即给水波反馈（以前要等抬手才出现）。
            emitEffect(s.id, false, nx, ny, nx, ny, false, 0)
        }
        return ok
    }

    /** 实时触控流：移动（按指尖位置持续注入 ACTION_MOVE，拖动 / 列表滚动跟手）。 */
    fun touchMove(id: String?, nx: Float, ny: Float): Boolean {
        val s = findSession(id) ?: return false
        val st = activeTouches[s.id] ?: return false
        s.display.markAgentActive()
        val w = (s.display.width - 1).coerceAtLeast(1).toFloat()
        val h = (s.display.height - 1).coerceAtLeast(1).toFloat()
        st.lastX = nx
        st.lastY = ny
        return host.postTouch(s.display.displayId, s.display.owner, "move", nx.coerceIn(0f, 1f) * w, ny.coerceIn(0f, 1f) * h)
    }

    /** 实时触控流：抬起。位移超过阈值判定为滑动，补一条流光尾迹；否则就是一次普通点击。 */
    fun touchUp(id: String?, nx: Float, ny: Float, byUser: Boolean = true): Boolean {
        val s = findSession(id) ?: return false
        val st = activeTouches.remove(s.id) ?: return false
        // 抬手后的惯性滚动 / 过渡动画也要保持高帧率预览，别立刻退回静态降频。
        s.display.markAgentActive()
        val w = (s.display.width - 1).coerceAtLeast(1).toFloat()
        val h = (s.display.height - 1).coerceAtLeast(1).toFloat()
        val ok = host.postTouch(s.display.displayId, s.display.owner, "up", nx.coerceIn(0f, 1f) * w, ny.coerceIn(0f, 1f) * h)
        if (ok) {
            if (!byUser) InputTarget.noteDisplay(s.id)
            val dx = (nx - st.startX) * w
            val dy = (ny - st.startY) * h
            if (kotlin.math.sqrt(dx * dx + dy * dy) > 12f) {
                val elapsed = (SystemClock.uptimeMillis() - st.downTime).toInt().coerceIn(120, 900)
                emitEffect(s.id, true, st.startX, st.startY, nx, ny, false, elapsed)
            } else {
                // 用户在虚拟屏画布上点击输入框后，自动抓取点击落点所在的输入框；
                // 落点命中输入框（快照范围包含点击坐标）就通知接管界面直接拉起系统输入法；
                // 没命中（点的是空白 / 按钮 / 其它控件）则通知收起输入法。
                val px = nx.coerceIn(0f, 1f) * w
                val py = ny.coerceIn(0f, 1f) * h
                fun hitField(cap: InputFieldSnapshot?): Boolean = cap != null &&
                    px >= cap.boundsLeft && px <= cap.boundsRight && py >= cap.boundsTop && py <= cap.boundsBottom
                coroutineScope.launch {
                    // 抬起事件先入 helper 的队列、由虚拟屏里的应用异步处理：等一拍再抓，没命中再等一拍按焦点补抓。
                    // 注意 captureInputField 在落点没压中任何输入框时会回退成「当前聚焦的输入框」，
                    // 所以必须再看落点是否落在抓到的快照范围内，不能只凭抓到快照就认为是点中了输入框。
                    delay(90L)
                    var cap = runCatching { captureInputFieldNow(s.id, px, py) }.getOrNull()
                    var hit = hitField(cap)
                    if (!hit) {
                        // Compose / WebView 输入框、弹出动画的焦点就绪稍慢：再等一拍按焦点重抓。
                        delay(110L)
                        cap = runCatching { captureInputFieldNow(s.id) }.getOrNull()
                        hit = hitField(cap)
                    }
                    if (hit) _userInputCaptures.tryEmit(s.id) else _userNonInputTaps.tryEmit(s.id)
                }
            }
        }
        return ok
    }

    /** 触控被中断（画布退出交互 / 手势被取消）：补发 ACTION_CANCEL，避免虚拟屏应用卡在按下态。 */
    fun cancelTouch(id: String?) {
        val s = findSession(id) ?: return
        val st = activeTouches.remove(s.id) ?: return
        s.display.markAgentActive()
        runCatching { host.postTouch(s.display.displayId, s.display.owner, "cancel", st.lastX, st.lastY) }
    }

    suspend fun key(id: String?, keyCode: Int, byUser: Boolean = false): Boolean {
        var ok = false
        withSession(id) { s ->
            s.display.markAgentActive()
            paceAgentAction(s, byUser)
            ok = host.key(s.display.displayId, s.display.owner, keyCode, s.packageName, strict = !byUser)
            if (ok) {
                s.display.obsNonce = ""
                InputTarget.noteDisplay(s.id)
                if (keyCode == android.view.KeyEvent.KEYCODE_DEL || keyCode == android.view.KeyEvent.KEYCODE_FORWARD_DEL) {
                    delay(60L)
                    runCatching { captureInputFieldNow(s.id) }
                }
            }
        }
        return ok
    }

    /** 输入文本（返回是否成功写入）；界面画布与工具侧共用，内部走 [inputText] 的回读验证 + 兜底链路。 */
    suspend fun text(id: String?, text: String, byUser: Boolean = false): Boolean = inputText(id, text, byUser).ok

    /**
     * 向虚拟屏当前聚焦输入框输入文本：注入后由 helper 回读虚拟屏界面树核对文字是否真的进了输入框。
     * 自定义控件 / Compose 输入框常把注入的按键、粘贴事件静默丢弃（无障碍节点仍显示「可编辑、已聚焦」），
     * 所以不能只信注入指令返回成功；回读发现没写进去（输入框文字与注入前相同）时按顺序换通道兜底：
     * 按键事件 → 无障碍 ACTION_SET_TEXT → 剪贴板借用+粘贴键 → 界面自带的「粘贴」按钮。
     * 剪贴板通道会先快照用户原剪贴板，本轮注入结束后由 host 的 restore_clipboard 归还。
     * Agent 调用（byUser=false）每个通道都带前台包名校验；命中锁屏/前台变化/观察过期等守卫错误直接抛出，不静默兜底。
     */
    suspend fun inputText(id: String?, text: String, byUser: Boolean = false): TextInputOutcome {
        var result = TextInputOutcome(ok = false, verification = TextVerification.UNKNOWN)
        withSession(id) { s ->
            s.display.markAgentActive()
            paceAgentAction(s, byUser)
            val displayId = s.display.displayId
            val owner = s.display.owner
            val pkg = s.packageName
            val strict = !byUser
            // 注入前回读基线：焦点输入框当前文字（读不到=null，verify 视为 UNKNOWN 只信注入结果）。
            val before: String? = runCatching { host.captureInputField(displayId, owner, packageName = pkg)?.text }.getOrNull()
            val attempted = ArrayList<TextInputChannel>()

            suspend fun readBack(): String? =
                runCatching { host.captureInputField(displayId, owner, packageName = pkg)?.text }.getOrNull()

            // 注入后轮询回读，直到确认写入或次数用尽。
            suspend fun verifyAfter(): TextVerification {
                var v = TextVerification.UNKNOWN
                repeat(TEXT_VERIFY_ATTEMPTS) { attempt ->
                    delay(if (attempt == 0) TEXT_VERIFY_FIRST_WAIT_MS else TEXT_VERIFY_POLL_MS)
                    v = TextInputFlow.verify(before, readBack(), text)
                    if (v.landed) return v
                }
                return v
            }

            // 各通道只负责「把注入发出去」；是否真的写进去了统一靠后面的回读确认。
            suspend fun tryChannel(channel: TextInputChannel): Boolean = when (channel) {
                TextInputChannel.KEY_EVENTS -> host.text(displayId, owner, text, mode = "keys", packageName = pkg, strict = strict) != null
                TextInputChannel.CLIPBOARD -> host.text(displayId, owner, text, mode = "clipboard", packageName = pkg, strict = strict) != null
                TextInputChannel.PASTE_BUTTON -> {
                    if (!host.setClipboard(text, owner)) false else {
                        val hit = host.clickPaste(displayId, owner, pkg, strict)
                        // 粘贴按钮的坐标来自 helper 刚读到的同一棵树，点击按用户点击处理（不再要求 fresh nonce）。
                        hit.found && (hit.clicked || host.tap(displayId, owner, hit.x.toFloat(), hit.y.toFloat(), 60L, pkg, null, strict = false))
                    }
                }
                TextInputChannel.SET_TEXT -> {
                    // ACTION_SET_TEXT 是整段替换：在原文字后面追加，保持和「输入文字」一致的追加语义。
                    val current = readBack() ?: before
                    val next = if (current == null) text else current + text
                    host.setText(displayId, owner, next, pkg, strict).applied
                }
            }

            var via: TextInputChannel? = null
            var verification = TextVerification.UNKNOWN
            // 剪贴板通道会临时借用系统剪贴板（host 侧写入前快照原内容）；只要碰过就在收尾时归还。
            var borrowedClipboard = false
            try {
                for (channel in listOf(TextInputChannel.KEY_EVENTS) + TextInputFlow.FALLBACK_CHANNELS) {
                    attempted += channel
                    if (channel == TextInputChannel.CLIPBOARD || channel == TextInputChannel.PASTE_BUTTON) borrowedClipboard = true
                    val injected = try {
                        tryChannel(channel)
                    } catch (e: DisplayException) {
                        // 锁屏 / 前台应用变了 / owner 不符等前置校验失败：不是通道问题，直接上报。
                        if (e.code in DisplayErrors.GUARD_CODES) throw e
                        false
                    } catch (_: Throwable) {
                        false
                    }
                    if (!injected) continue
                    via = channel
                    verification = verifyAfter()
                    if (verification.landed) break
                    // 无法回读验证（没抓到输入框 / 界面树不可用）时不知道有没有写进去，不再盲试其它通道。
                    if (verification == TextVerification.UNKNOWN) break
                }
            } finally {
                if (borrowedClipboard) runCatching { host.restoreClipboard(owner) }
            }

            val ok = verification.landed || (verification == TextVerification.UNKNOWN && via != null)
            if (ok) InputTarget.noteDisplay(s.id)
            s.display.obsNonce = ""
            runCatching { captureInputFieldNow(s.id) }
            result = TextInputOutcome(ok = ok, verification = verification, via = via, attempted = attempted.toList())
        }
        return result
    }

    /**
     * 删除虚拟屏当前输入框里的文字：和输入一样做回读验证 + 多通道兜底。
     * clear_all=true 的通道顺序：无障碍写入清空（ACTION_SET_TEXT ""）→ 按键退格（MOVE_END 后按抓取到的长度删）；
     * 否则：按键退格 [count] 个字符 → 无障碍写入（按抓取到的原文裁剪后整段写回）。
     * 每次通道之后轮询回读输入框文字，精确变成预期结果才算 DELETED；文字没变说明注入被静默丢弃，换下一条通道。
     * 完成后刷新抓取到的输入框内容。
     */
    suspend fun deleteText(id: String?, count: Int = 1, clearAll: Boolean = false, byUser: Boolean = false): TextDeleteOutcome {
        var result = TextDeleteOutcome(ok = false, verification = TextDeleteVerification.UNKNOWN)
        withSession(id) { s ->
            s.display.markAgentActive()
            paceAgentAction(s, byUser)
            val displayId = s.display.displayId
            val owner = s.display.owner
            val pkg = s.packageName
            val strict = !byUser
            val n = count.coerceIn(1, 300)

            suspend fun readBack(): String? =
                runCatching { host.captureInputField(displayId, owner, packageName = pkg)?.text }.getOrNull()

            // 删除前基线（实时回读优先，退回快照只用于无障碍写回裁剪，不当作回读验证结果）。
            val liveBefore: String? = readBack()
            val before: String? = liveBefore ?: capturedInput(s.id)?.text
            val attempted = ArrayList<TextDeleteChannel>()
            // 实时回读确认输入框已经是空的：没有可删的文字，直接按「已删空」成功返回，空按退格不误报失败。
            if (liveBefore != null && liveBefore.isEmpty()) {
                result = TextDeleteOutcome(ok = true, verification = TextDeleteVerification.DELETED)
                return@withSession
            }

            suspend fun verifyAfter(): TextDeleteVerification {
                var v = TextDeleteVerification.UNKNOWN
                repeat(TEXT_VERIFY_ATTEMPTS) { attempt ->
                    delay(if (attempt == 0) TEXT_VERIFY_FIRST_WAIT_MS else TEXT_VERIFY_POLL_MS)
                    v = TextInputFlow.verifyDelete(before, readBack(), n, clearAll)
                    if (v.landed) return v
                }
                return v
            }

            suspend fun tryChannel(channel: TextDeleteChannel): Boolean = when (channel) {
                TextDeleteChannel.KEY_EVENTS -> {
                    val delCount = if (clearAll) {
                        // 抓到了原文就按 code point 长度删（多删 2 个兜底）；抓不到时按常见输入长度试。
                        if (before != null) (before.codePointCount(0, before.length) + 2).coerceIn(1, 300) else 64
                    } else {
                        n
                    }
                    host.deleteText(displayId, owner, delCount, all = clearAll, packageName = pkg, strict = strict)
                }
                TextDeleteChannel.SET_TEXT -> {
                    if (clearAll) {
                        host.clearText(displayId, owner, pkg, strict)
                    } else {
                        // 抓不到原文就无法算出裁剪后的文字，跳过该通道交给按键退格。
                        val current = readBack() ?: before
                        if (current == null) false
                        else host.setText(displayId, owner, TextInputFlow.expectedAfterDelete(current, n, all = false), pkg, strict).applied
                    }
                }
            }

            val channels = if (clearAll) {
                listOf(TextDeleteChannel.SET_TEXT, TextDeleteChannel.KEY_EVENTS)
            } else {
                listOf(TextDeleteChannel.KEY_EVENTS, TextDeleteChannel.SET_TEXT)
            }
            var via: TextDeleteChannel? = null
            var verification = TextDeleteVerification.UNKNOWN
            for (channel in channels) {
                attempted += channel
                val injected = try {
                    tryChannel(channel)
                } catch (e: DisplayException) {
                    if (e.code in DisplayErrors.GUARD_CODES) throw e
                    false
                } catch (_: Throwable) {
                    false
                }
                if (!injected) continue
                via = channel
                verification = verifyAfter()
                if (verification.landed) break
                // 回读不到输入框文字时不知道有没有删掉，不再盲试其它通道。
                if (verification == TextDeleteVerification.UNKNOWN) break
            }

            val ok = verification.landed || (verification == TextDeleteVerification.UNKNOWN && via != null)
            if (ok) {
                s.display.obsNonce = ""
                InputTarget.noteDisplay(s.id)
                delay(100L)
                runCatching { captureInputFieldNow(s.id) }
            }
            result = TextDeleteOutcome(ok = ok, verification = verification, via = via, attempted = attempted.toList())
        }
        return result
    }

    /**
     * 接管界面输入法桥接用的退格：直接在虚拟屏输入框的当前光标处退格 [count] 个字符
     * （forward=true 时改用 KEYCODE_FORWARD_DEL 向后删）。
     * 和 [deleteText] 不同：不先 MOVE_END、也不把整段文字裁剪后写回——用户可能把光标点在文字中间，
     * 必须删光标前 / 后的字符并保住光标位置；只走按键事件，单次最多 300 个字符（更多的由调用方分批），
     * 返回按键是否注入成功。
     */
    suspend fun deleteAtCursor(id: String?, count: Int = 1, forward: Boolean = false, byUser: Boolean = true): Boolean {
        if (count <= 0) return true
        var ok = false
        withSession(id) { s ->
            s.display.markAgentActive()
            paceAgentAction(s, byUser)
            ok = host.deleteText(
                s.display.displayId,
                s.display.owner,
                count.coerceIn(1, 300),
                all = false,
                packageName = s.packageName,
                strict = !byUser,
                atCursor = true,
                forward = forward,
            )
            if (ok) {
                s.display.obsNonce = ""
                InputTarget.noteDisplay(s.id)
                // 异步回读一次输入框快照（不挡下一批退格 / 输入），模型侧看到的仍是输入框最新内容。
                coroutineScope.launch {
                    delay(60L)
                    runCatching { captureInputFieldNow(s.id) }
                }
            }
        }
        return ok
    }

    /**
     * 加速模式 · 执行期屏幕变化感知的轻量画面探测：只向 helper 要一次当前画面摘要（`host.frameInfo`），
     * 不做界面树 dump、不签发坐标凭据、不改模型坐标空间。没有可用画面 / helper 不可用时返回 null。
     */
    suspend fun peekFrameDigest(id: String? = null, waitMs: Long = 120L): Long? {
        val session = findSession(id) ?: return null
        if (!host.isAlive) return null
        return runCatching { session.display.currentFrameDigest(waitMs) }.getOrNull()
    }

    /**
     * 截图：由 helper 内的 ImageReader 取帧（没有新帧时回退最近缓存并标 fresh=false），按 [maxLongSide] 缩放并压 JPEG
     * （默认 0 = 不缩放，与屏幕分辨率 1:1）。截到的这张图就是当前读屏图坐标空间（屏幕像素 1:1），
     * 本方法同步把它的像素尺寸记为该屏的模型坐标空间。
     * 取帧同时给这次观察签发坐标凭据 nonce（写入 display.obsNonce）；并尽量记录一份观察快照
     * （helper 界面树摘要 + 画面缩略哈希），供动作后本地对比。从未出过帧抛 NO_FRAME、只有黑帧抛 BLACK_FRAME。
     */
    suspend fun screenshot(
        id: String?,
        maxLongSide: Int = DEFAULT_SCREENSHOT_MAX_SIDE,
        jpegQuality: Int = DEFAULT_SCREENSHOT_QUALITY,
    ): Screenshot {
        var session = requireSession(id)
        session.display.markAgentActive()
        if (!host.isAlive) {
            session = recoverSessionAfterHostCrash(session)
            session.display.markAgentActive()
        }
        handleMovedToMain(session.id)?.let { moved ->
            throw DisplayException("APP_MOVED_TO_MAIN", moved)
        }
        // 冷启动的应用（如首次拉起浏览器）可能几秒后才出第一帧：还没有帧时把等待预算拉长到 FIRST_FRAME_WAIT_MS。
        val waitMs = if (session.display.hasFrame()) 1_200L else FIRST_FRAME_WAIT_MS
        val captured = try {
            session.display.captureJpeg(maxLongSide, jpegQuality, waitMs)
        } catch (e: DisplayException) {
            if (e.code == "NO_FRAME") {
                val acquireDetail = e.message?.takeIf { it.contains("取帧异常") }?.let { "；$it" }.orEmpty()
                throw DisplayException("NO_FRAME", "虚拟屏 ${session.id} 还没有收到有效画面（应用可能仍在启动、未在虚拟屏上渲染，或画面持续全黑）$acquireDetail，可稍等重试 display(action=\"screenshot\")")
            }
            throw e
        }
        // 读屏图与屏幕分辨率 1:1（不缩放）：记录截到的图的像素尺寸为当前模型坐标空间（= 屏幕像素）。
        val spaceBefore = session.display.modelImageWidth to session.display.modelImageHeight
        session.display.setModelSpace(captured.imageWidth, captured.imageHeight)
        val spaceChanged = session.display.modelImageWidth != spaceBefore.first || session.display.modelImageHeight != spaceBefore.second
        // 截图同时尽量记录一次界面树快照（helper 内 UiAutomation 读取，不签发新 nonce）：动作后本地对比可同时用界面树 + 画面两种信号。
        val dump = runCatching {
            host.uiTree(session.display.displayId, session.display.owner, session.packageName, observe = false)
        }.getOrNull()?.takeIf { it.windowCount > 0 && it.text.isNotBlank() }?.toDump()
        if (dump != null) noteObservedTree(session, dump.windowCount, dump.text)
        val snapshot = if (dump != null) {
            snapshotFromDump(dump, source = "screenshot", editableText = editableSignature(dump.editableFields), pixelDigest = captured.pixelDigest)
        } else {
            DisplaySnapshot(
                source = "screenshot",
                packageName = session.packageName,
                windowSignature = "",
                windowCount = 0,
                treeDigest = 0L,
                treeText = "",
                editableText = "",
                pixelDigest = captured.pixelDigest,
            )
        }
        InputTarget.noteDisplay(session.id)
        synchronized(lock) {
            val state = watchOf(session.id)
            state.last = snapshot
            // 截图回给模型的是精简界面树（不是全量树），不能当增量基线：下一次动作后先回一棵全量树，再恢复增量。
            state.treeBaselineValid = false
            if (spaceChanged) {
                // 截图尺寸变了 = 模型坐标空间换了：上一棵树里的坐标已对不上当前读屏图，重复读屏去重判定作废，下次 ui 允许重新下发。
                state.lastShownTreeDigest = 0L
                state.duplicateUiReads = 0
            }
        }
        return Screenshot(
            info = session.toInfo(),
            jpegBase64 = captured.jpegBase64,
            byteCount = captured.byteCount,
            imageWidth = captured.imageWidth,
            imageHeight = captured.imageHeight,
            fresh = captured.fresh,
            ageMs = captured.ageMs,
            treeText = dump?.text.orEmpty(),
            windowCount = dump?.windowCount ?: 0,
        )
    }

    /** 记录一次 ui 观察（模型刚看过界面树），作为后续动作后本地对比的基线（画面摘要由 helper 按需算一次）。 */
    suspend fun recordUiObservation(id: String?, dump: DisplayTreeDump) {
        val session = findSession(id) ?: return
        if (dump.windowCount <= 0 || dump.text.isBlank()) return
        noteObservedTree(session, dump.windowCount, dump.text)
        val pixel = runCatching { session.display.currentFrameDigest() }.getOrNull() ?: 0L
        val snapshot = snapshotFromDump(dump, source = "ui", editableText = editableSignature(dump.editableFields), pixelDigest = pixel)
        synchronized(lock) {
            val state = watchOf(session.id)
            state.last = snapshot
            // 走 ui 动作的模型拿到的是完整界面树：这就是后续增量树的基线（也解除裁剪/压缩留下的强制全量标记）。
            state.treeBaselineValid = true
            state.forceFullTree = false
        }
    }

    /** 界面树去重：当前读到的界面树摘要是否与模型上次看到的完全相同。 */
    suspend fun isSameAsLastShownTree(id: String?, digest: Long): Boolean {
        if (digest == 0L) return false
        val session = findSession(id) ?: return false
        return synchronized(lock) { watchStates[session.id]?.lastShownTreeDigest == digest }
    }

    /** 记录模型本次实际看到的界面树摘要（全量树，或全量树 + 增量后的结果）；之后同摘要的 ui 不再重复下发。 */
    suspend fun noteTreeShown(id: String?, digest: Long) {
        if (digest == 0L) return
        val session = findSession(id) ?: return
        synchronized(lock) {
            val state = watchOf(session.id)
            if (state.lastShownTreeDigest != 0L && state.lastShownTreeDigest != digest) {
                // 换了一屏：上一屏里「重复读屏 / 重复无变化动作」的计数不再适用。
                state.duplicateUiReads = 0
                state.lastNoChangeActionKey = ""
                state.lastNoChangeActionRepeats = 0
            }
            state.lastShownTreeDigest = digest
        }
    }

    /**
     * 上下文被裁剪/压缩后作废界面树增量基线：早先回传的完整界面树可能已被截成 240 字或被摘要掉，
     * 模型手里不再有「上一棵树」。标记该会话（含其名下所有虚拟屏）后，下一次动作后强制回传全量界面树，
     * 回传后自动恢复增量。
     */
    fun invalidateTreeBaseline(ownerConversationId: String) {
        if (ownerConversationId.isBlank()) return
        synchronized(lock) {
            for (session in sessions.values) {
                if (session.ownerConversationId == ownerConversationId) {
                    val state = watchOf(session.id)
                    state.treeBaselineValid = false
                    state.forceFullTree = true
                }
            }
        }
    }

    /** 记录一次「与上次展示完全相同」的重复读屏，返回自界面/动作变化以来连续重复读屏的次数。 */
    suspend fun noteDuplicateUiRead(id: String?): Int {
        val session = findSession(id) ?: return 0
        return synchronized(lock) {
            val state = watchOf(session.id)
            state.duplicateUiReads += 1
            state.duplicateUiReads
        }
    }

    /**
     * 相同签名的无变化动作此前已经失败过的次数：>=1 时应当直接拦截，不再重复执行。
     * 例如同一界面状态下同一坐标的 tap 已经点了没反应，再点一次结果不会不同。
     */
    suspend fun repeatedNoOpActionCount(id: String?, actionKey: String): Int {
        if (actionKey.isEmpty()) return 0
        val session = findSession(id) ?: return 0
        return synchronized(lock) {
            val state = watchStates[session.id] ?: return@synchronized 0
            if (state.lastNoChangeActionKey == actionKey) state.lastNoChangeActionRepeats else 0
        }
    }

    /** 当前会话连续「动作后界面未变化」的次数（供 ui 精简回包附带卡住提醒）。 */
    suspend fun unchangedStreakOf(id: String?): Int {
        val session = findSession(id) ?: return 0
        return synchronized(lock) { watchStates[session.id]?.unchangedStreak ?: 0 }
    }

    /**
     * 动作后本地检查（借鉴 DeskDive 的 observation + OS 验证）：
     * 与上一次观察快照对比，判断 tap/swipe/text/delete/key 有没有产生可见变化，并生成给模型看的一句中文结论；
     * 加速模式下按「模型是否还握着全量界面树基线」决定回传增量树还是全量树（裁剪/压缩/换坐标系/截图后回全量）；
     * 视觉模型（识图模型）每次动作后都同时回传界面树与动作后画面（永远一起下发）；文本模型只回传界面树。
     */
    /**
     * 动作后的本地检查。@param attachImage 是否给视觉模型抓一张动作后读屏图：单步动作 / 多步合一的最后一步为 true，
     * 多步合一的中间步骤传 false——中间帧模型看不到（只回传最后一步的树与图），白白抓图只会拖慢每一步并浪费边带。
     */
    suspend fun afterAction(id: String?, actionKey: String? = null, trackStuck: Boolean = true, attachImage: Boolean = true): ActionCheckResult {
        val session = findSession(id) ?: return ActionCheckResult(null, "无法定位虚拟屏会话，未做本地变化检查")
        session.display.markAgentActive()
        if (!host.isAlive) return ActionCheckResult(null, "虚拟屏后台服务已退出，未做本地变化检查")
        val before = synchronized(lock) { watchStates[session.id]?.last }
        val actionStartedAt = SystemClock.uptimeMillis()
        // 模型坐标空间 = 最近一张读屏图的像素尺寸（现在读屏图与屏幕 1:1，即屏幕像素；屏幕旋转/尺寸变化会交换宽高），
        // 坐标空间一变旧树里的坐标就指向别的位置，上一棵给模型看的树不能继续当增量基线，必须回退全量树。
        val sizeBefore = session.display.width to session.display.height
        val modelSizeBefore = session.display.modelImageWidth to session.display.modelImageHeight
        // 自绘/无节点界面（部分聊天应用/游戏/WebView 外壳）没有界面树可对比，只能靠画面变化判断；转场动画常 250–400ms，
        // 比有节点的界面多等几拍，避免在动画中途误判「没变化」触发重置。
        val shellBefore = before != null && before.windowCount > 0 && treeBodyLines(before.treeText).isEmpty()
        val pollAttempts = if (shellBefore) SHELL_AFTER_ACTION_ATTEMPTS else AFTER_ACTION_ATTEMPTS
        val pollMs = if (shellBefore) SHELL_AFTER_ACTION_POLL_MS else AFTER_ACTION_POLL_MS
        var captured = captureSnapshot(session, source = "ui")
        var after: DisplaySnapshot = captured.snapshot
        var attempts = 1
        while (before != null && !after.changedFrom(before) && attempts < pollAttempts) {
            delay(pollMs)
            captured = captureSnapshot(session, source = "ui")
            after = captured.snapshot
            attempts++
        }
        // 动作后稳定观察：看到第一次变化还不够——WebView/列表/网络页常先换标题栏再换正文（半成品树），
        // 或停在「處理中/加载中」骨架。变化后继续等到：连续两次观察的结构一致、无加载中标记，且距动作开始至少过了
        // 一个短暂静置窗口；页面还在切换/超时就原样返回并标 settled=false，让模型先别点。
        var settled = true
        if (before != null && after.changedFrom(before)) {
            val settledPair = awaitSettled(session, captured, actionStartedAt)
            captured = settledPair.first
            after = captured.snapshot
            settled = settledPair.second
        }
        val outcome = evaluateAction(before, after)
        val pageSwitched = outcome.pageSwitched || (before != null && (
            (before.packageName.isNotEmpty() && after.packageName.isNotEmpty() && before.packageName != after.packageName) ||
                before.windowSignature != after.windowSignature ||
                after.windowCount > before.windowCount
            ))
        // 自绘/无节点/节点极少的界面：没有可点坐标，操作基本靠看图估位置。
        val selfDrawn = DisplayVisionPolicy.treeNeedsVision(after.windowCount, after.treeText)
        val guardVerdict = AppGuard.inspect(after.treeText)
        if (guardVerdict?.risk == AppGuard.Risk.RISK_CONTROL) {
            // 只在真的看到风险控制提示时冷却：30 秒内该会话的后续自动动作会被拒绝并提示交还用户。
            riskHaltUntil[session.id] = SystemClock.uptimeMillis() + AppGuard.RISK_HALT_MS
        }
        var stored = after.copy(source = before?.source ?: after.source)
        var attachJpeg: String? = null
        var attachBytes = 0
        // 视觉模型（识图模型）永远「界面树 + 截图」一起下发：动作后抓一张读屏画面（屏幕原分辨率 1:1、不缩放，不去重限频），
        // 与下方界面树一起回给模型；文本模型看不到图，只回界面树；多步合一的中间步骤（attachImage=false）不抓图。
        val visionCapable = com.pencilcore.vapor.core.VisionCapability.currentModelSeesImages
        if (visionCapable && attachImage) {
            val capturedJpeg = runCatching {
                session.display.captureJpeg(DEFAULT_SCREENSHOT_MAX_SIDE, DEFAULT_SCREENSHOT_QUALITY, waitMs = 700L)
            }.getOrNull()
            if (capturedJpeg != null) {
                attachJpeg = capturedJpeg.jpegBase64
                attachBytes = capturedJpeg.byteCount
                stored = stored.copy(pixelDigest = capturedJpeg.pixelDigest)
                // 这张图就是接下来给模型看的读屏图：界面树按它的像素尺寸换算坐标（tap/swipe 入参再自动换算回源屏）。
                session.display.setModelSpace(capturedJpeg.imageWidth, capturedJpeg.imageHeight)
            }
        } else if (!visionCapable) {
            // 文本模型看不到图：坐标回到源屏像素 1:1（同一会话从视觉模型切到文本模型时不沿用旧读屏图空间）。
            session.display.clearModelSpace()
        }
        var unchangedStreak = 0
        // 滑动/滚动是「继续往下翻」的常规动作：长列表需要连续多次下滑（参数相同也正常），
        // 滑到页底或一次滑不动时界面没变化不代表卡住 —— 不计入卡住/重复动作计数，不触发自动重置/重启，也不拦后续滑动。
        val scrollGesture = actionKey?.startsWith("swipe:") == true
        synchronized(lock) {
            val state = watchOf(session.id)
            state.last = stored
            // 只要执行过动作，就视为离开了上一次的观察停顿，重复读屏计数清零。
            state.duplicateUiReads = 0
            if (outcome.changed == true) {
                state.unchangedStreak = 0
                state.lastNoChangeActionKey = ""
                state.lastNoChangeActionRepeats = 0
            } else if (outcome.changed == false && trackStuck) {
                if (scrollGesture) {
                    state.lastNoChangeActionKey = ""
                    state.lastNoChangeActionRepeats = 0
                } else {
                    state.unchangedStreak += 1
                    if (!actionKey.isNullOrBlank()) {
                        // 记录「这个动作在同样的界面状态下没有产生变化」：下一次相同签名再来，直接拦截。
                        if (state.lastNoChangeActionKey == actionKey) {
                            state.lastNoChangeActionRepeats += 1
                        } else {
                            state.lastNoChangeActionKey = actionKey
                            state.lastNoChangeActionRepeats = 1
                        }
                    }
                }
            }
            unchangedStreak = state.unchangedStreak
            val dump = captured.dump
            if (dump != null && dump.windowCount > 0 && dump.text.isNotBlank() && captured.nonce.isNotEmpty()) {
                state.rememberUi(dump, captured.nonce)
            } else {
                state.forgetUi()
            }
        }
        // 卡住自动恢复（仅针对模型动作，用户手动操作不计数也不触发）：
        // 连续 2 次动作后界面都没变化 → 只重置观察状态（清缓存、重读一屏、重发完整界面树/画面、重签坐标）。
        // 普通无变化不再升级到自动重启：重启会杀掉应用并丢失当前页面；只有空壳屏/无有效帧走独立的重启守护。
        // 刚出现风险控制提示时不重置（必须先交还用户，避免把风控页面弄丢）。
        val riskControl = guardVerdict?.risk == AppGuard.Risk.RISK_CONTROL
        if (trackStuck && !riskControl && outcome.changed == false && !scrollGesture) {
            when (stuckEscalationFor(unchangedStreak)) {
                StuckEscalation.RESET, StuckEscalation.RESTART -> {
                    // 文本模型 + 自绘界面：重置重读也没用（看不到画面），直接给切视觉模型的提示，不重置。
                    if (!(selfDrawn && !visionCapable)) return resetStuckView(session, unchangedStreak, outcome.summary)
                }
                StuckEscalation.NONE -> Unit
            }
        }
        // 动作后界面树内联回传（界面树流程的核心省步手段）：
        // 视觉模型每次动作后都附上最新界面树与动作后画面一起下发（不管界面有没有变化）；
        // 文本模型保持原样：只要不是「明确没变化」，就把动作后的最新界面树附在结果里（已含上面 captureSnapshot 新签发的坐标凭据）。
        // 模型不必再单独调一次 display(action="ui") 确认，每步省一整次模型请求往返。
        val attachTree = (outcome.changed != false || visionCapable) && after.treeText.isNotBlank()
        var usedDelta = false
        val treeBlock = if (attachTree) {
            // 动作后界面树增量（借鉴 DeskDive 差分/帧合并）：只要模型手里有上一屏的全量树且没被裁剪/压缩作废，
            // 就只回传新增/变化的行，未变化节点沿用旧坐标——不论是否加速模式都生效（省 token 且不丢信息）；
            // 变化过大或没有基线时自动回退全量树。
            // 增量前提：模型手里确实有上一屏的全量树（treeBaselineValid），且之后没被裁剪/压缩作废（forceFullTree）、
            // 屏幕尺寸与读屏图坐标空间（最近附图的像素尺寸）都没变。截图换了尺寸/空间后（模型只有精简树或换空间）先回退全量树，回传后自动恢复增量。
            val displayW = session.display.width
            val displayH = session.display.height
            val modelW = session.display.modelImageWidth
            val modelH = session.display.modelImageHeight
            val spaceChanged = displayW != sizeBefore.first || displayH != sizeBefore.second ||
                modelW != modelSizeBefore.first || modelH != modelSizeBefore.second
            val baselineReady = synchronized(lock) {
                watchStates[session.id]?.let { it.treeBaselineValid && !it.forceFullTree } ?: false
            }
            // 页面切换（换应用/换窗口/新弹窗、经历加载或 settle 超时）时禁用增量：旧树行不能和新页面行混在一起。
            val delta = if (baselineReady && !spaceChanged && !pageSwitched && settled) {
                val beforeTree = before?.treeText
                if (!beforeTree.isNullOrBlank() && before?.treeDigest != after.treeDigest) {
                    runCatching {
                        formatPostActionTreeDelta(
                            displayId = session.id,
                            packageName = session.packageName,
                            width = modelW,
                            height = modelH,
                            windowCount = after.windowCount,
                            beforeTreeText = session.display.treeForModel(beforeTree),
                            afterTreeText = session.display.treeForModel(after.treeText),
                        )
                    }.getOrNull()
                } else {
                    null
                }
            } else {
                null
            }
            usedDelta = delta != null
            (delta ?: formatPostActionTree(
                displayId = session.id,
                packageName = session.packageName,
                width = modelW,
                height = modelH,
                windowCount = after.windowCount,
                treeText = session.display.treeForModel(after.treeText),
            )).takeIf { it.isNotEmpty() }
        } else {
            null
        }
        if (treeBlock != null) {
            // 模型这次实际看到了动作后的界面（全量树，或上次全量树 + 增量），记下摘要供后续 ui 去重。
            noteTreeShown(session.id, after.treeDigest)
            synchronized(lock) {
                val state = watchOf(session.id)
                // 不管这次回的是全量树还是增量，模型都已经掌握当前整屏 → 可作为下一步增量的基线；
                // 裁剪/压缩留下的「强制全量」标记也随之解除。
                state.treeBaselineValid = true
                state.forceFullTree = false
            }
        }
        val unchangedHint = if (selfDrawn && !visionCapable) {
            formatVisionRequiredNotice(session.packageName, session.id)
        } else {
            val base = formatUnchangedActionHint(unchangedStreak, imageAttached = attachJpeg != null)
            if (selfDrawn && unchangedStreak >= STUCK_RESTART_STREAK) {
                base + "\n该应用是自绘/无节点界面：自动重启会杀掉应用并丢掉页面，因此不会自动重启；请重新核对画面位置后再操作，不要重复相同点击。"
            } else {
                base
            }
        }
        val hint = if (guardVerdict?.risk == AppGuard.Risk.RISK_CONTROL) {
            "检测到风险控制提示：立即停止该应用的自动操作并交还用户处理，不要重试、不要尝试绕过。"
        } else when {
            !settled ->
                "页面仍在加载/切换：这次界面树可能不完整（先不要按过渡画面点击）。可稍等片刻或再看一次 ui/screenshot，等界面稳定后再操作。"
            outcome.visualOnly ->
                "界面树没有变化但画面已变化：可能是自绘控件、选中态或页面动画。请看附图确认动作是否生效，不要只凭界面树判断（也不要原样重复同一点击）。"
            treeBlock != null -> when {
                usedDelta ->
                    "直接看下方增量界面树决定下一步即可（未列出的行沿用上次坐标），不要再调 display(action=\"ui\") 确认。"
                // 视觉模型（识图模型）动作后界面没变化：界面树与画面仍照常一起下发，提示沿用上次坐标并结合画面判断。
                false == outcome.changed -> unchangedHint
                else ->
                    "直接看下方界面树决定下一步即可，不要再调 display(action=\"ui\") 确认。"
            }
            outcome.changed == true ->
                "如目标已达成，直接简短回复收尾，不要再为同一动作单独调 ui/screenshot 确认。"
            false == outcome.changed -> unchangedHint
            else ->
                "如需确认效果可调用 display(action=\"ui\") 看最新界面树（仅在确实需要时看一次，不要连续重复观察）。"
        }
        val imageNote = if (attachJpeg != null) {
            ScreenOperationPrompts.VISION_ATTACH_NOTE
        } else if (before?.source == "screenshot" && !speedModeEnabled()) {
            "需要看新画面可再调用 screenshot（会同时附带精简界面树）；若界面树变化已足够判断，可直接下一步。"
        } else ""
        val text = buildString {
            if (guardVerdict != null) append("⚠️ ").append(AppGuard.notice(guardVerdict)).append("\n")
            append("[自动检查] ").append(outcome.summary).append("。").append(hint)
            if (imageNote.isNotEmpty()) append("\n").append(imageNote)
        }
        return ActionCheckResult(
            changed = outcome.changed,
            text = text,
            attachJpegBase64 = attachJpeg,
            attachBytes = attachBytes,
            attachUiTree = treeBlock,
            riskControl = guardVerdict?.risk == AppGuard.Risk.RISK_CONTROL,
            rawTreeText = after.treeText,
            settled = settled,
            pageSwitched = pageSwitched,
            visualOnly = outcome.visualOnly,
        )
    }

    /**
     * 卡住自动重置（连续 [STUCK_RESET_STREAK] 次动作后界面未变化）：
     * 清掉该会话的观察缓存 / 读屏去重 / 重复动作拦截记录，重新读取一屏并签发新坐标凭据，
     * 把完整界面树（视觉模型再附一张当前画面）重新交给模型；保留 unchangedStreak，下一次仍无变化就升级为自动重启。
     */
    private suspend fun resetStuckView(session: Session, streak: Int, summary: String): ActionCheckResult {
        val previousSource = synchronized(lock) { watchStates[session.id]?.last?.source } ?: "ui"
        synchronized(lock) {
            val state = watchOf(session.id)
            state.forgetUi()
            state.duplicateUiReads = 0
            state.lastNoChangeActionKey = ""
            state.lastNoChangeActionRepeats = 0
            state.lastShownTreeDigest = 0L
            state.unchangedStreak = streak
            state.treeBaselineValid = false
            state.forceFullTree = false
        }
        // 重新读一屏：新界面树 + 新坐标凭据 + 画面摘要（captureSnapshot 内走 helper 的 observe=true）。
        val captured = captureSnapshot(session, source = previousSource)
        val dump = captured.dump?.takeIf { it.windowCount > 0 && it.text.isNotBlank() }
        val selfDrawn = dump?.let { DisplayVisionPolicy.treeNeedsVision(it.windowCount, it.text) } ?: false
        synchronized(lock) {
            val state = watchOf(session.id)
            state.last = captured.snapshot
            if (dump != null && captured.nonce.isNotEmpty()) state.rememberUi(dump, captured.nonce) else state.forgetUi()
        }
        // 视觉模型：重置后重看一帧当前画面（识图模型永远界面树 + 截图一起下发）。
        // 先抓图（并记录读屏图坐标空间），再拼界面树块，保证附带的树与图处于同一坐标系。
        var attachJpeg: String? = null
        var attachBytes = 0
        if (com.pencilcore.vapor.core.VisionCapability.currentModelSeesImages) {
            val shot = runCatching {
                session.display.captureJpeg(DEFAULT_SCREENSHOT_MAX_SIDE, DEFAULT_SCREENSHOT_QUALITY, waitMs = 700L)
            }.getOrNull()
            if (shot != null) {
                attachJpeg = shot.jpegBase64
                attachBytes = shot.byteCount
                session.display.setModelSpace(shot.imageWidth, shot.imageHeight)
            }
        } else {
            // 文本模型看不到图：坐标回到源屏像素 1:1。
            session.display.clearModelSpace()
        }
        val treeBlock = if (dump != null) {
            formatPostActionTree(
                displayId = session.id,
                packageName = session.packageName,
                width = session.display.modelImageWidth,
                height = session.display.modelImageHeight,
                windowCount = dump.windowCount,
                treeText = session.display.treeForModel(dump.text),
                title = "[重置后界面树] 虚拟屏观察状态已自动重置：以下是重新读取的完整界面树（旧界面树与旧坐标作废，以本树坐标为准，可据此直接操作）：",
            ).takeIf { it.isNotEmpty() }
        } else {
            null
        }
        if (dump != null) {
            noteTreeShown(session.id, fnv1a64(dump.text))
            if (treeBlock != null) {
                synchronized(lock) {
                    val state = watchOf(session.id)
                    // 重置后回传的是全量树：重新建立增量基线。
                    state.treeBaselineValid = true
                    state.forceFullTree = false
                }
            }
        }
        val text = "[自动检查] $summary。\n" + formatStuckResetNotice(
            displayId = session.id,
            packageName = session.packageName,
            streak = streak,
            treeAttached = treeBlock != null,
            imageAttached = attachJpeg != null,
        )
        return ActionCheckResult(
            changed = false,
            text = text,
            attachJpegBase64 = attachJpeg,
            attachBytes = attachBytes,
            attachUiTree = treeBlock,
            rawTreeText = dump?.text.orEmpty(),
        )
    }

    /**
     * 卡住自动重启（连续 [STUCK_RESTART_STREAK] 次动作后界面未变化）：
     * 关闭旧虚拟屏并用同一应用重新建屏启动，返回新 display_id + 重启后的界面树（视觉模型附当前画面）。
     * 失败时给出可执行指引，把该会话计数清零并进入冷却，避免每次动作都卡在重启上。
     */
    private suspend fun restartStuckSession(session: Session, streak: Int, summary: String): ActionCheckResult {
        val oldId = session.id
        val pkg = session.packageName
        val coolingLeft = synchronized(lock) {
            (stuckRestartCooldownUntil[oldId] ?: 0L) - SystemClock.elapsedRealtime()
        }
        if (coolingLeft > 0L) {
            val sec = ((coolingLeft + 999) / 1000).coerceAtLeast(1)
            return ActionCheckResult(
                changed = false,
                text = "[自动检查] $summary。\n⚠️ [卡住自动重启冷却中] 虚拟屏连续 $streak 次动作后界面仍无变化；自动重启刚失败过，约 ${sec} 秒后再试。" +
                    "不要沿用旧坐标盲点：可稍后调用 display(action=\"restart\", display_id=\"$oldId\") 重试，或如实告知用户卡在哪里。",
            )
        }
        val fresh = try {
            restart(oldId)
        } catch (t: Throwable) {
            val msg = t.message ?: t.javaClass.simpleName
            synchronized(lock) {
                watchStates[oldId]?.let {
                    it.unchangedStreak = 0
                    it.lastNoChangeActionKey = ""
                    it.lastNoChangeActionRepeats = 0
                }
                stuckRestartCooldownUntil[oldId] = SystemClock.elapsedRealtime() + STUCK_RESTART_COOLDOWN_MS
            }
            // 旧屏已释放但重新打开失败：交给后台重试队列，稍后自动重新打开应用。
            if (findSession(oldId) == null) queuePendingReopen(session.toInfo(), "连续无变化卡住")
            return ActionCheckResult(
                changed = false,
                text = "[自动检查] $summary。\n" + formatStuckRestartFailedNotice(oldId, pkg, streak, msg),
            )
        }
        val ui = runCatching { dumpUi(fresh.id) }.getOrNull()
        val dump = ui?.dump?.takeIf { it.windowCount > 0 && it.text.isNotBlank() }
        var attachJpeg: String? = null
        var attachBytes = 0
        // 先抓图：视觉补图会记录新屏的读屏图坐标空间，下面拼界面树时按同一坐标系缩放。
        if (com.pencilcore.vapor.core.VisionCapability.currentModelSeesImages) {
            val shot = runCatching { autoVisionShot(fresh.id) }.getOrNull()
            if (shot != null) {
                attachJpeg = shot.jpegBase64
                attachBytes = shot.byteCount
            }
        }
        val treeBlock = if (dump != null) {
            runCatching { recordUiObservation(fresh.id, dump) }
            runCatching { noteTreeShown(fresh.id, fnv1a64(dump.text)) }
            formatPostActionTree(
                displayId = fresh.id,
                packageName = fresh.packageName,
                width = fresh.display.modelImageWidth,
                height = fresh.display.modelImageHeight,
                windowCount = dump.windowCount,
                treeText = fresh.display.treeForModel(dump.text),
                title = "[重启后界面树] 虚拟屏已自动重启，以下是当前界面树（与 display(action=\"ui\") 同格式，可据此直接操作）：",
            ).takeIf { it.isNotEmpty() }
        } else {
            null
        }
        runCatching {
            _notice.value = VirtualDisplayNotice(
                id = noticeSeq.incrementAndGet(),
                message = "虚拟屏 $pkg 连续无响应，已自动重启",
                packageName = pkg,
            )
        }
        val text = "[自动检查] $summary。\n" + formatStuckRestartNotice(
            oldDisplayId = oldId,
            newDisplayId = fresh.id,
            newDisplayIdNum = fresh.display.displayId,
            packageName = pkg,
            streak = streak,
            treeAttached = treeBlock != null,
            imageAttached = attachJpeg != null,
        )
        return ActionCheckResult(
            changed = false,
            text = text,
            attachJpegBase64 = attachJpeg,
            attachBytes = attachBytes,
            attachUiTree = treeBlock,
            rawTreeText = dump?.text.orEmpty(),
            replacedDisplayId = fresh.id,
        )
    }

    /**
     * 模型重复执行「同一界面状态下已确认无变化」的同一动作被拦截时调用：
     * 这次被拦下的尝试同样算一次「连续不过」（不重复执行动作本身），达到阈值只做非破坏性的观察重置（清缓存、重读、重发全量树），
     * 不自动重启虚拟屏（避免杀掉应用、丢失当前页面）。
     * 返回非 null 表示已触发自动恢复，调用方应把该结果（含新界面树 / 新坐标凭据）交给模型。
     */
    suspend fun noteBlockedNoOpAction(id: String?): ActionCheckResult? {
        val session = findSession(id) ?: return null
        if (!host.isAlive) return null
        session.display.markAgentActive()
        val streak: Int
        synchronized(lock) {
            val state = watchOf(session.id)
            state.unchangedStreak += 1
            streak = state.unchangedStreak
        }
        val summary = "重复动作被拦截，界面仍没有任何变化"
        return when (stuckEscalationFor(streak)) {
            StuckEscalation.RESET, StuckEscalation.RESTART -> resetStuckView(session, streak, summary)
            StuckEscalation.NONE -> null
        }
    }

    /**
     * 视觉模型（识图模型）的读屏图：识图模型每次看屏（display(action="ui") / open_app 首屏 / restart / rotate 等）
     * 都附带一张读屏图（与屏幕同分辨率、不缩放（[DisplayVisionPolicy.VISION_IMAGE_MAX_SIDE] = 0），并记录为模型坐标空间 = 屏幕像素），
     * 与界面树永远一起下发——不看界面树是否充足，也不再去重限频。
     * - 非视觉模型 → 返回 null（看不到图，只给界面树）；
     * 取帧失败（NO_FRAME / BLACK_FRAME 等）返回 null，不抛异常、不打断主流程。
     */
    suspend fun autoVisionShot(id: String?): AgentDisplay.CapturedJpeg? {
        val session = findSession(id) ?: return null
        if (!com.pencilcore.vapor.core.VisionCapability.currentModelSeesImages) {
            // 文本模型看不到图：坐标空间回到源屏像素 1:1（同一会话从视觉模型切到文本模型时不沿用旧读屏图空间）。
            session.display.clearModelSpace()
            return null
        }
        session.display.markAgentActive()
        val shot = runCatching {
            session.display.captureJpeg(DEFAULT_SCREENSHOT_MAX_SIDE, DEFAULT_SCREENSHOT_QUALITY, waitMs = 900L)
        }.getOrNull() ?: return null
        // 这张图就是给模型的读屏图：记录它的像素尺寸为模型坐标空间，界面树与 tap/swipe 入参都按它换算。
        session.display.setModelSpace(shot.imageWidth, shot.imageHeight)
        return shot
    }

    /**
     * 观察快照采集：从 helper 读界面树（同时给这次观察签发新的坐标凭据 nonce，动作后的再次操作因此无需额外读屏）；
     * 并用 helper 的画面摘要判断画面有没有变化。界面树不可用时退回纯画面快照。
     */
    private data class CapturedSnapshot(
        val snapshot: DisplaySnapshot,
        val dump: DisplayTreeDump? = null,
        val nonce: String = "",
    )

    private fun sameObservation(a: DisplaySnapshot, b: DisplaySnapshot): Boolean =
        a.packageName == b.packageName &&
            a.windowSignature == b.windowSignature &&
            a.windowCount == b.windowCount &&
            a.treeDigest == b.treeDigest &&
            a.editableText == b.editableText

    /**
     * 变化后等待界面收敛：要求连续两次观察结构一致且没有加载中/进度节点，并至少等到一个短暂静置窗口；
     * 页面在等待期间再次变化会重新计数；预算用完后返回最新一次观察并标 settled=false。
     * 稳定状态下（已完整渲染的普通页面）只在动作开始后 [SETTLE_MIN_WAIT_MS] 左右返回，不额外拖慢无变化动作（本函数只在检测到变化后调用）。
     */
    private suspend fun awaitSettled(
        session: Session,
        initial: CapturedSnapshot,
        startedAt: Long,
    ): Pair<CapturedSnapshot, Boolean> {
        val fast = speedModeEnabled()
        val minWait = if (fast) SETTLE_FAST_MIN_WAIT_MS else SETTLE_MIN_WAIT_MS
        val maxWait = if (fast) SETTLE_FAST_MAX_WAIT_MS else SETTLE_MAX_WAIT_MS
        val pollMs = if (fast) SETTLE_FAST_POLL_MS else SETTLE_POLL_MS
        val deadline = startedAt + maxWait
        val minUntil = startedAt + minWait
        var prev = initial
        var prevCalm = UiTreeStability.isCalm(initial.dump)
        var stablePairs = 0
        while (SystemClock.uptimeMillis() < deadline) {
            val remaining = deadline - SystemClock.uptimeMillis()
            if (remaining <= 0L) break
            delay(minOf(pollMs, remaining))
            val next = captureSnapshot(session, "ui")
            val nextCalm = UiTreeStability.isCalm(next.dump)
            val same = sameObservation(prev.snapshot, next.snapshot)
            if (same && prevCalm && nextCalm) {
                stablePairs++
                prev = next
                prevCalm = nextCalm
                if (stablePairs >= 1 && SystemClock.uptimeMillis() >= minUntil) return next to true
            } else {
                stablePairs = 0
                prev = next
                prevCalm = nextCalm
            }
        }
        return prev to false
    }

    private suspend fun captureSnapshot(session: Session, source: String): CapturedSnapshot {
        val displayId = session.display.displayId
        val owner = session.display.owner
        val reply = runCatching {
            host.uiTree(displayId, owner, session.packageName, observe = true)
        }.getOrNull()
        if (reply != null && reply.nonce.isNotEmpty()) session.display.obsNonce = reply.nonce
        if (reply != null) noteObservedTree(session, reply.windowCount, reply.text)
        val pixel = runCatching { session.display.currentFrameDigest() }.getOrNull() ?: 0L
        if (reply != null && reply.windowCount > 0 && reply.text.isNotBlank()) {
            val dump = reply.toDump()
            return CapturedSnapshot(
                snapshot = snapshotFromDump(dump, source = source, editableText = editableSignature(dump.editableFields), pixelDigest = pixel),
                dump = dump,
                nonce = reply.nonce,
            )
        }
        return CapturedSnapshot(
            DisplaySnapshot(
                source = source,
                packageName = session.packageName,
                windowSignature = "",
                windowCount = reply?.windowCount ?: 0,
                treeDigest = 0L,
                treeText = "",
                editableText = "",
                pixelDigest = pixel,
            ),
        )
    }

    /** 预取/保温：模型思考期间让所有会话的后台预览帧率保持在 30fps 热区，工具调用到达时帧是新鲜的。 */
    fun keepWarm() {
        val all = synchronized(lock) { sessions.values.toList() }
        all.forEach { runCatching { it.display.markAgentActive() } }
    }

    /** 加速模式是否开启（工具层据此采用更快的默认动作节奏，参考 DeskDive ActionPacing.Fast）。 */
    fun speedModeActive(): Boolean = speedModeEnabled()

    /** 读取设置里的「加速模式」开关（经 VaporApplication 安装的 [VirtualDisplaySettings.speedMode]，默认关）。 */
    private fun speedModeEnabled(): Boolean = runCatching {
        VirtualDisplaySettings.speedMode()
    }.getOrDefault(false)

    /**
     * 软件内全屏接管（旧版「移交主屏」的展示方式）：把虚拟屏里的应用全屏铺到 Vapor 里给用户看/用。
     *
     * 注意：这不是真实移交主屏——任务不搬、应用仍留在虚拟屏上跑，只是把这块虚拟屏的实时画面放大到主屏并转发触控/按键/文字。
     * 虚拟屏页底部的「移交主屏」按钮已改为 [handOverToMain]（把应用移出虚拟屏并放到真实主屏前台），本方法只留给调试自检用。
     * 不把任务搬到主屏的历史原因：虚拟屏与主屏的 Configuration 在 colorMode 与 touchscreen 上必然不同，跨屏迁移时系统会对
     * 未声明这两个 configChanges 的 Activity 强制销毁重建，页面和状态直接丢。
     */
    suspend fun presentToUser(id: String?, packageName: String? = null): String {
        val session = requireSession(id)
        if (!host.isAlive) {
            throw DisplayException("HOST_DEAD", "虚拟屏后台服务已退出，会话已失效，请重新 display(action=\"open_app\")")
        }
        val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: session.packageName
        synchronized(lock) {
            _mainUse.value = session.id
            _notice.value = null
        }
        return "已把 $pkg 的全屏虚拟屏画面铺到 Vapor（虚拟屏 ${session.id} 仍在后台运行应用，任务没有搬动、未重启，页面状态保留）；" +
            "这只是把虚拟屏画面放大给用户看/操作，不是把应用拉到系统真实前台。" +
            "主屏上可直接触控操作，点右侧悬浮把手里的「退出」回到虚拟屏页（应用仍在原虚拟屏上）；也可以调用 display(action=\"recall\", package=\"$pkg\") 结束全屏接管。"
    }

    /** 退出主屏全屏接管：只清接管标记，应用和虚拟屏原样保留（不重启）。返回是否确实处于接管中。 */
    fun exitMainUse(): Boolean {
        val cur = synchronized(lock) { _mainUse.value?.also { _mainUse.value = null } } ?: return false
        return cur.isNotBlank()
    }

    /** 供前台工具判断某应用当前是否在虚拟屏运行；返回会话 id 或 null。 */
    fun sessionIdForPackage(packageName: String): String? = synchronized(lock) {
        sessions.values.firstOrNull { it.packageName == packageName }?.id
    }

    /**
     * 用户点虚拟屏页底部「移交主屏」：把应用从虚拟屏里交出去，放到真实主屏前台。
     *
     * 1. 优先把虚拟屏上的任务整体移到主屏（moveRootTaskToDisplay），任务栈和页面状态尽量保留；
     * 2. 任务迁移不可用（helper 不可用 / 虚拟屏上找不到该应用任务）时，释放这块虚拟屏（连带清掉屏上任务），再在主屏重新拉起；
     * 3. 部分 ROM 的 moveRootTaskToDisplay 只搬不置顶：迁移后再把应用提到主屏最前（root am start，退回应用内 startActivity）。
     * 成功后虚拟屏会话被移除，并记入「已移交主屏」（回到虚拟屏页可点「收回虚拟屏」拿回来）。
     */
    suspend fun handOverToMain(id: String?): String {
        val session = requireSession(id)
        val pkg = session.packageName
        // 1) 先试整体迁移任务：任务、返回栈、页面状态都跟着到主屏。
        val moved = if (host.isAlive) {
            runCatching { host.moveToMain(session.display.displayId, session.display.owner, pkg) }
                .getOrNull()?.optBoolean("ok", false) == true
        } else {
            false
        }
        if (moved) {
            markHandedOver(session)
            runCatching { session.display.release() }
            val front = bringToMainForeground(pkg)
            return if (front) "已把 $pkg 移交到主屏前台" else "已把 $pkg 移到主屏，但没确认到它在前台；请在最近任务里切过去"
        }
        // 2) 迁移不可用：先释放虚拟屏（清掉屏上的任务，避免同一应用在虚拟屏和主屏各留一份），再在主屏重新拉起。
        val closed = runCatching { close(session.id) }.isSuccess
        if (closed) {
            recordPresented(session)
        } else {
            // helper 还活着 = 虚拟屏上的任务没清空：不能带着残留任务硬移交，会话原样保留让用户重试。
            if (host.isAlive) {
                throw DisplayException("HANDOVER_FAILED", "移交 $pkg 失败：虚拟屏 ${session.id} 上的任务没能清空，请稍后重试")
            }
            // helper 已退出：虚拟屏随进程一起没了，清掉失效会话记录继续。
            markHandedOver(session)
        }
        val front = bringToMainForeground(pkg)
        return if (front) "已把 $pkg 移交到主屏前台（已在主屏重新拉起）"
        else "已释放虚拟屏并在主屏拉起 $pkg，但没确认到它在前台；请在最近任务里切过去"
    }

    /** 交接完成后的收尾：移出虚拟屏会话表，并写入「已移交主屏」记录（界面卡片 / recall 用）。 */
    private fun markHandedOver(session: Session) {
        activeTouches.remove(session.id)
        clearInputField(session.id)
        synchronized(lock) {
            sessions.remove(session.id)
            watchStates.remove(session.id)
            movedStrikes.remove(session.id)
            autoRestartStrikes.remove(session.id)
            autoRestartLastAttempt.remove(session.id)
            autoRestartFailures.remove(session.id)
            autoRestartIneffective.remove(session.packageName)
            restartExhaustedNotified.remove(session.packageName)
            pendingReopens.removeAll { it.packageName == session.packageName }
            if (_mainUse.value == session.id) _mainUse.value = null
            presented[session.packageName] = PresentedDisplay(
                session.packageName,
                session.userId,
                System.currentTimeMillis(),
                ownerConversationId = session.ownerConversationId,
                sessionId = session.id,
                displayId = session.display.displayId,
                orientation = VirtualDisplayOrientation.of(session.display.width, session.display.height),
            )
        }
        if (InputTarget.isCurrent(session.id)) InputTarget.noteMain()
        publishSessions()
        publishPresented()
    }

    /** 虚拟屏已由 [close] 释放、应用将移到主屏后：只补写「已移交主屏」记录（可「收回虚拟屏」）。 */
    private fun recordPresented(session: Session) {
        synchronized(lock) {
            presented[session.packageName] = PresentedDisplay(
                session.packageName,
                session.userId,
                System.currentTimeMillis(),
                ownerConversationId = session.ownerConversationId,
                sessionId = session.id,
                displayId = session.display.displayId,
                orientation = VirtualDisplayOrientation.of(session.display.width, session.display.height),
            )
        }
        publishPresented()
    }

    /** root 兜底：把应用的启动入口提到主屏（display 0）最前，不清理、不重建原任务。 */
    private suspend fun rootAmStartMain(component: String): Boolean {
        val result = runCatching {
            RootAccess.run("/system/bin/am start --user current --display 0 -n $component")
        }.getOrNull() ?: return false
        return !result.timedOut && result.exitCode == 0 &&
            !result.output.contains("Error:") && !result.output.contains("Exception")
    }

    private suspend fun mainForegroundNow(): String? =
        runCatching { VaporAccessibilityService.foregroundPackage() }.getOrNull()?.takeIf { it.isNotBlank() }

    private suspend fun awaitMainForeground(pkg: String, timeoutMs: Long): String? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            val fg = mainForegroundNow()
            if (fg == pkg || SystemClock.uptimeMillis() >= deadline) return fg
            delay(100L)
        }
    }

    /**
     * 把刚移交到主屏的应用提到主屏最前（真实前台）：
     * 先 root `am start --display 0`（只置顶，不重置原任务栈），不行再用 Vapor 自己的 startActivity 拉起
     * （此时 Vapor 还在前台，系统允许）；无障碍连着时以真实前台包名确认，没连着时有一条拉起成功就按已拉起处理。
     */
    private suspend fun bringToMainForeground(pkg: String): Boolean {
        val connected = VaporAccessibilityService.isConnected()
        if (connected && mainForegroundNow() == pkg) return true
        val launch = runCatching { appContext.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
        val component = launch?.component?.flattenToString()
        var requested = false
        if (!component.isNullOrBlank() && rootAmStartMain(component)) {
            requested = true
            if (!connected || awaitMainForeground(pkg, 1200L) == pkg) return true
        }
        if (launch != null) {
            val started = runCatching {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appContext.startActivity(launch)
                true
            }.getOrDefault(false)
            if (started) {
                requested = true
                if (!connected || awaitMainForeground(pkg, 1200L) == pkg) return true
            }
        }
        if (!requested) return false
        return !connected || awaitMainForeground(pkg, 600L) == pkg
    }

    /**
     * 前台工具专用（仅用户明确指派真实前台时调用）：
     * 把正在后台虚拟屏运行的 [packageName] 通过系统任务迁移真实移到主屏前台，并释放虚拟屏。
     * 没有会话、宿主不可用或迁移失败时返回 null，由调用方回退到主屏重新启动该应用。
     */
    suspend fun moveSessionToMainForeground(packageName: String): String? {
        val session = synchronized(lock) { sessions.values.firstOrNull { it.packageName == packageName } } ?: return null
        if (!host.isAlive) return null
        val moved = runCatching { host.moveToMain(session.display.displayId, session.display.owner, packageName) }.getOrNull() ?: return null
        if (!moved.optBoolean("ok", false)) return null
        markHandedOver(session)
        runCatching { session.display.release() }
        return "已把 $packageName 从后台虚拟屏 ${session.id} 真实移到主屏前台（虚拟屏已释放）"
    }

    /**
     * 一轮运行结束后的虚拟屏自动收尾（设置 → 虚拟屏 →「自动交回给用户」/「释放以省电」）：
     * - [autoHandBack] 为 true：把该会话名下的虚拟屏应用逐个 [handOverToMain] 交回给用户 —— 任务整体移到真实主屏前台，
     *   虚拟屏随之释放（等同用户手动点「移交主屏」）；
     * - 没有交回（未开启自动交回，或交回失败）且 [releaseToSavePower] 为 true：直接 [close] 释放这块虚拟屏省电。
     * 只处理归属 [ownerConversationId] 的虚拟屏；用户正在接管的（[takeoverId]）和主屏全屏展示中的那块不动。
     * 返回每一步的处理结果摘要（日志 / 提示用）。
     */
    suspend fun onRunFinished(
        ownerConversationId: String?,
        autoHandBack: Boolean,
        releaseToSavePower: Boolean,
        takeoverId: String? = null,
    ): List<String> {
        if (!autoHandBack && !releaseToSavePower) return emptyList()
        val owner = ownerConversationId?.takeIf { it.isNotBlank() }
        val targets = synchronized(lock) {
            val mainUse = _mainUse.value
            sessions.values
                .filter { session ->
                    if (owner != null) session.ownerConversationId == owner
                    else session.ownerConversationId.isNullOrBlank()
                }
                .filter { session -> session.id != mainUse && session.id != takeoverId }
                .map { it.id }
        }
        if (targets.isEmpty()) return emptyList()
        val results = ArrayList<String>(targets.size)
        for (id in targets) {
            if (autoHandBack) {
                val handed = runCatching { handOverToMain(id) }.getOrNull()
                if (handed != null) {
                    results += handed
                    continue
                }
            }
            if (releaseToSavePower) {
                runCatching { close(id) }
                    .onSuccess { results += it }
                    .onFailure { results += "自动释放虚拟屏 $id 失败：${it.message ?: it.javaClass.simpleName}" }
            }
        }
        return results
    }

    suspend fun close(id: String?): String {
        val session = requireSession(id)
        activeTouches.remove(session.id)
        // 释放走收据：helper 会先清空该屏任务再 release；未确认完成时保留会话与提示，绝不假装已关闭。
        val released = runCatching { session.display.release() }.getOrDefault(false)
        if (!released) {
            throw DisplayException(
                "RELEASE_PENDING",
                "关闭虚拟屏 ${session.id} 未确认完成：屏幕上的应用任务还没清空或系统尚未确认释放；会话已保留，请稍后重试 display(action=\"close\")。",
            )
        }
        clearInputField(session.id)
        synchronized(lock) {
            sessions.remove(session.id)
            watchStates.remove(session.id)
            movedStrikes.remove(session.id)
            autoRestartStrikes.remove(session.id)
            autoRestartLastAttempt.remove(session.id)
            autoRestartFailures.remove(session.id)
            autoRestartIneffective.remove(session.packageName)
            restartExhaustedNotified.remove(session.packageName)
            pendingReopens.removeAll { it.packageName == session.packageName }
            if (_mainUse.value == session.id) _mainUse.value = null
        }
        if (InputTarget.isCurrent(session.id)) InputTarget.noteMain()
        publishSessions()
        return "已关闭后台虚拟屏 ${session.id}（${session.packageName}）"
    }

    suspend fun releaseAll() {
        val all = synchronized(lock) {
            val snapshot = sessions.values.toList()
            sessions.clear()
            watchStates.clear()
            movedStrikes.clear()
            autoRestartStrikes.clear()
            autoRestartLastAttempt.clear()
            autoRestartFailures.clear()
            autoRestartIneffective.clear()
            restartExhaustedNotified.clear()
            pendingReopens.clear()
            _mainUse.value = null
            snapshot
        }
        if (InputTarget.lastIsDisplay()) InputTarget.noteMain()
        activeTouches.clear()
        synchronized(lock) { _inputFields.value = emptyMap() }
        publishSessions()
        all.forEach { runCatching { it.display.release() } }
    }

    companion object {
        private const val DEFAULT_SEATS = PhoneSeatsPolicy.DEFAULT_MAX
        private const val PREFS_PRESENTED = "vapor_virtual_display_presented"
        private const val KEY_PRESENTED = "items"
        /** 虚拟屏槽位名序号：旧版用系统 displayId 生成 vd-小号，从 1000 起避开历史里发过的旧名。 */
        private const val PREFS_SESSION_IDS = "vapor_virtual_display_session_ids"
        private const val KEY_SESSION_ID_SEQ = "seq"
        private const val FIRST_SESSION_SEQ = 1000L
        /** 按应用记住的虚拟屏方向（key = 包名，value = portrait / landscape）。 */
        private const val PREFS_ORIENTATION = "vapor_virtual_display_orientation"

        /** 自动重启守护：检查周期、连续异常命中次数、重启失败冷却与后台重试参数。 */
        private const val AUTO_RESTART_INTERVAL_MS = 4_000L
        private const val AUTO_RESTART_STRIKES = 3
        private const val AUTO_RESTART_COOLDOWN_MS = 15_000L
        private const val AUTO_RESTART_RETRY_MS = 3_000L
        private const val AUTO_RESTART_MAX_ATTEMPTS = 4

        /** 新建虚拟屏后给应用留的启动/切页宽限：期间界面树暂时看不到窗口不触发自动重启。 */
        private const val AUTO_RESTART_BLIND_GRACE_MS = 15_000L

        /** 卡住自动重启失败后的冷却：冷却期内不再对同一会话反复尝试自动重启。 */
        private const val STUCK_RESTART_COOLDOWN_MS = 15_000L

        /** display(action="screenshot") 等待第一帧的最长时间：冷启动的 App 可能在几秒后才往虚拟屏出第一帧。 */
        private const val FIRST_FRAME_WAIT_MS = 6_000L

        /**
         * 读屏图缩放上限（px）：0 = 不缩放（= VISION_IMAGE_MAX_SIDE）。屏幕缩放必须和屏幕一致：
         * 给模型的读屏图一律按屏幕原始分辨率 1:1 截取（1080x2376 的屏幕就是 1080x2376），界面树与入参坐标就是屏幕像素。
         */
        const val DEFAULT_SCREENSHOT_MAX_SIDE = DisplayVisionPolicy.VISION_IMAGE_MAX_SIDE

        /** 截图默认 JPEG 质量：95（全分辨率下文字边缘清晰）。 */
        const val DEFAULT_SCREENSHOT_QUALITY = DisplayVisionPolicy.VISION_IMAGE_QUALITY

        /** 动作后本地检查：最多再等几次、每次间隔多久看界面有没有变化（先等到变化出现，再交给 settle 等收敛）。 */
        private const val AFTER_ACTION_ATTEMPTS = 4
        private const val AFTER_ACTION_POLL_MS = 60L

        /** 自绘/无节点界面只能靠画面判断变化，且转场动画常 250–400ms：多等几拍（总等待约 440ms+等帧）。 */
        private const val SHELL_AFTER_ACTION_ATTEMPTS = 5
        private const val SHELL_AFTER_ACTION_POLL_MS = 110L

        /** 变化后等页面收敛：至少静置一小段（防 header 先换、正文后换的半成品树），再要求连续两次观察一致且无加载中标记。 */
        private const val SETTLE_MIN_WAIT_MS = 240L
        private const val SETTLE_FAST_MIN_WAIT_MS = 140L
        private const val SETTLE_MAX_WAIT_MS = 1_000L
        private const val SETTLE_FAST_MAX_WAIT_MS = 480L
        private const val SETTLE_POLL_MS = 90L
        private const val SETTLE_FAST_POLL_MS = 60L

        /** 加速模式下复用「刚附带的界面树」的最长时间：超过后模型再调 ui 就重新读一份真实的。 */
        private const val UI_CACHE_FRESH_MS = 2_500L

        /** 文本注入后的回读验证：最多回读几次、首次等待与轮询间隔（毫秒）。 */
        private const val TEXT_VERIFY_ATTEMPTS = 3
        private const val TEXT_VERIFY_FIRST_WAIT_MS = 90L
        private const val TEXT_VERIFY_POLL_MS = 60L

        /** 「应用已切到主屏前台」需要连续命中几次才自动释放虚拟屏。 */
        private const val MOVED_CONFIRM_STRIKES = 2

        @Volatile
        private var instance: VirtualDisplayManager? = null

        fun get(context: Context): VirtualDisplayManager =
            instance ?: synchronized(this) {
                instance ?: VirtualDisplayManager(context).also { instance = it }
            }
    }
}