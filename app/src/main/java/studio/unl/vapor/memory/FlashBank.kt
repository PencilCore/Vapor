// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import android.Manifest
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pencilcore.vapor.android.RootAccess
import com.pencilcore.vapor.android.RootState
import com.pencilcore.vapor.android.ThreeFingerSwipeSniffer
import com.pencilcore.vapor.android.VaporAccessibilityService
import com.pencilcore.vapor.core.privacy.SensitiveFilter
import com.pencilcore.vapor.data.FlashRecord
import com.pencilcore.vapor.data.VaporDatabase
import com.pencilcore.vapor.data.VaporStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import studio.unl.vapor.SettingsStore
import studio.unl.vapor.assistant.ScreenOcrRecognizer
import studio.unl.vapor.knowledge.KbEntry
import studio.unl.vapor.knowledge.KnowledgeVault
import studio.unl.vapor.knowledge.fieldsArrayToJson
import studio.unl.vapor.knowledge.fieldsToJson

/** 闪记运行状态快照，给「库 · 闪记设置」页展示用。 */
data class FlashStatus(
    val captureEnabled: Boolean,
    val takeoverColorOS: Boolean,
    val rootGranted: Boolean,
    val accessibilityConnected: Boolean,
    val accessibilityEnabled: Boolean,
    val snifferRunning: Boolean,
    val snifferError: String?,
    val lastCaptureAt: Long,
    val colorOSFlagApplied: Boolean,
)

/**
 * Vapor 闪记（属于闪记 / 记录域）。记忆 / 闪记与记录两者边界：
 *
 * - **闪记（flash capture，本对象）**：三指上滑或小帮手按钮触发的一次性屏幕摘取（截图 + 读屏文本 + 来源）。
 *   捕获后自动写入独立的 `flash_capture` 表并进入闪记列表（**不自动进 memory.md**），再由当前模型按标签模板分析，
 *   命中标签时自动记入 `kb_entry`（noteId = 闪记 id）。闪记与记录都在「库 · 闪记」页签里
 *   （首次选中时才组合，懒加载）：根页上方是「记录」区，下方是闪记列表；详情 / 设置也在这个页签里。
 * - **记忆（[MemoryBank]）**：一份用户可见可编辑的 `memory.md`，每次对话整份拼进上下文；
 *   闪记详情可「记到 memory.md」追加一行（[FlashMemoryLinkStore] 记归档标记）。
 * - **记录（[KnowledgeVault] 的 kb_entry）**：按标签模板抽取的结构化记录 + 闪记原文（flash_capture）。
 *
 * - 触发：root 读取触摸屏原始事件（[ThreeFingerSwipeSniffer]）识别三指上滑，不依赖 ColorOS 的小布记忆；
 *   系统小帮手右上角的「闪记」按钮也走同一条抓取链路（[captureNow]，不需要 root）；
 * - 抓取：无障碍服务读屏文本 + 截屏（[VaporAccessibilityService.snapshotForMemory]）；
 * - 反馈：底部悬浮提示「闪记已保存 · 点击查看」，点一下打开刚捕获的闪记详情（[pendingOpenFlashId]）；
 *   三指上滑捕获后自动打开详情；小帮手按钮添加的闪记不自动开详情，直接进闪记页的「待整理」列表（[pendingRevealFlashId]）；
 * - 接管：默认把 ColorOS 的三指闪记开关（secure: three_finger_flash_memory_enable）关掉，
 *   这样三指上滑只会进 Vapor；关闭接管时恢复系统原来的值。
 *
 * 所有状态都是 Compose snapshot state，界面直接读；后台线程的更新统一切到主线程。
 */
object FlashBank {
    private const val TAG = "VaporFlash"
    private const val PREFS = "vapor_memory"
    private const val KEY_CAPTURE = "capture_enabled"
    private const val KEY_TAKEOVER = "takeover_coloros"
    private const val KEY_AUTO_ANALYZE = "auto_analyze"
    private const val KEY_AUTO_KNOWLEDGE = "auto_knowledge_v2"
    /** AI 分析完成后自动移入回收站（默认关）。 */
    private const val KEY_AUTO_TRASH_AFTER_ANALYZE = "auto_trash_after_analyze"
    /** 闪记保存满 N 天后自动移入回收站（0 = 永不；默认关）。 */
    private const val KEY_AUTO_TRASH_DAYS = "auto_trash_days"
    /** 旧版本的自动记入开关键（默认关）；只用于升级迁移，避免旧值/旧默认把新开关卡在关闭。 */
    private const val KEY_AUTO_KNOWLEDGE_LEGACY = "auto_knowledge"
    /** 一次性迁移修复标记：修过之后用户手动关闭会被尊重，不再反复纠正。 */
    private const val KEY_AUTO_KNOWLEDGE_REPAIRED = "auto_knowledge_v2_repaired"
    private const val KEY_COLOROS_ORIGINAL = "coloros_original_value"
    private const val KEY_COLOROS_SYSTEM_ORIGINAL = "coloros_system_original_value"
    private const val KEY_GLEANER_WAS_ENABLED = "gleaner_was_enabled"
    private const val COLOROS_KEY = "three_finger_flash_memory_enable"
    private const val COLOROS_SYSTEM_KEY = "flash_memory_switch_enable"
    /** ColorOS「智慧資料感知」：三指上滑闪记的真正触发者；关掉两个开关后它还会弹「一键闪记已停用」提示。 */
    private const val GLEANER_PKG = "com.oplus.gleanerservice"
    private const val GESTURE_DEBOUNCE_MS = 1200L
    private const val MAX_TEXT_CHARS = 20_000

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var app: Application
    private lateinit var prefs: SharedPreferences
    private lateinit var store: VaporStore

    @Volatile
    private var lastHandledAt = 0L

    @Volatile
    private var captureInFlight = false

    @Volatile
    private var colorOSFlagApplied = false

    /** 是否已安装（Application.onCreate 里调用 install）。 */
    var installed by mutableStateOf(false)
        private set

    /** 知识库里的全部闪记（按时间倒序，不含回收站）。 */
    var flashes by mutableStateOf<List<FlashRecord>>(emptyList())
        private set

    /** 回收站里的闪记（按进入回收站时间倒序）；可恢复或彻底删除。 */
    var trashedFlashes by mutableStateOf<List<FlashRecord>>(emptyList())
        private set

    /**
     * 刚捕获并自动入库的闪记 id（三指上滑）：闪记页自动打开一次它的详情后由 [consumePendingOpenFlash] 清空。
     * 点底部提示进入「库」时也靠它自动切到「闪记」页签并打开这条闪记。
     */
    var pendingOpenFlashId by mutableStateOf<String?>(null)
        private set

    /**
     * 刚由「小帮手」添加的闪记 id：不自动打开详情，闪记页直接落到「待整理」列表（清搜索、回到顶部）。
     * 闪记页消费一次后由 [consumePendingRevealFlash] 清空；点底部「点击查看」提示时走 [requestOpenFlash] 改为打开详情。
     */
    var pendingRevealFlashId by mutableStateOf<String?>(null)
        private set

    /** 三指上滑闪记开关（默认开）。 */
    var captureEnabled by mutableStateOf(true)
        private set

    /** 接管三指上滑：关掉 ColorOS 小布记忆的同款手势（默认开）。 */
    var takeoverColorOS by mutableStateOf(true)
        private set

    /** 自动分析开关（默认开）：每次闪记存入后，用当前模型按知识库标签模板打标签并抽取字段。 */
    var autoAnalyzeEnabled by mutableStateOf(true)
        private set

    /** 分析命中标签后自动记入知识库（默认开）：写入对应标签下的结构化记录，同一闪记重复分析原地更新。 */
    var autoKnowledgeEnabled by mutableStateOf(true)
        private set

    /** 条件触发：AI 分析完成后自动移入回收站（默认关）。 */
    var autoTrashAfterAnalyze by mutableStateOf(false)
        private set

    /** 时间条件：闪记保存满 N 天后自动移入回收站（默认 0 = 关闭，上限 [MAX_TRASH_RETENTION_DAYS]）。 */
    var autoTrashDays by mutableIntStateOf(0)
        private set

    /** 正在等待 / 进行 AI 分析的闪记 id 集合，界面用来显示「分析中…」。 */
    var analyzingIds by mutableStateOf<Set<String>>(emptySet())
        private set

    private val analysisMutex = Mutex()
    private val settingsStore by lazy { SettingsStore(app) }

    /**
     * 本次进程内手动编辑过字段的闪记 id：手动保存后，排队中 / 进行中的「自动」分析不再把 AI 结果盖回去；
     * 用户主动点「重新分析」（manual=true）时不受此集合限制。
     */
    private val manualEditedIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** 知识库标签仓库（与聊天工具、知识库页共用同一个进程单例）。 */
    private val vault get() = KnowledgeVault.get(app)

    /** 最近一次成功闪记的时间（0 = 还没有）。 */
    var lastCaptureAt by mutableLongStateOf(0L)
        private set

    /** 状态版本号：Root / 监听器 / 列表有变化时自增，驱动界面刷新。 */
    var statusTick by mutableIntStateOf(0)
        private set

    /** 最近一次闪记失败提示（一次性），界面展示后可清除。 */
    var notice by mutableStateOf<String?>(null)
        private set

    /** 由 Application.onCreate 调用一次：绑定存储、注册手势回调、按开关恢复监听。 */
    fun install(application: Application) {
        if (installed) return
        app = application
        prefs = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        store = VaporStore(VaporDatabase.create(application).dao())
        captureEnabled = prefs.getBoolean(KEY_CAPTURE, true)
        takeoverColorOS = prefs.getBoolean(KEY_TAKEOVER, true)
        autoAnalyzeEnabled = prefs.getBoolean(KEY_AUTO_ANALYZE, true)
        autoKnowledgeEnabled = loadAndRepairAutoKnowledge()
        autoTrashAfterAnalyze = prefs.getBoolean(KEY_AUTO_TRASH_AFTER_ANALYZE, false)
        autoTrashDays = clampTrashRetentionDays(prefs.getInt(KEY_AUTO_TRASH_DAYS, 0))
        RootAccess.bind(application)
        ThreeFingerSwipeSniffer.onSwipeUp = { onThreeFingerSwipeUp() }
        // 息屏停掉三指监听子进程、亮屏再拉起，避免常驻读取浪费电（见 ThreeFingerSwipeSniffer.setScreenOn）。
        ThreeFingerSwipeSniffer.setScreenOn(isScreenInteractive())
        registerScreenReceiver()
        installed = true
        Log.i(TAG, "installed capture=$captureEnabled takeover=$takeoverColorOS")
        scope.launch {
            publishFlashes(store.loadFlashCaptures())
            publishTrashed(store.loadTrashedFlashCaptures())
            // 预热知识库标签模板（首次自动内置「记账」），闪记分析与对话工具都要用。
            runCatching { vault.listTags() }.onFailure { Log.w(TAG, "prime tags failed: ${it.message}") }
            // 回收站自动删除：启动时按「回收站保留天数」清掉已过期的闪记（0 = 永不自动删除）。
            runCatching { purgeExpiredTrashNow() }
            // 自动移入回收站（时间条件）：启动时把保存满 N 天的闪记移入回收站（0 = 关闭）。
            runCatching { sweepAutoTrashNow() }
            // 过去「命中标签但没写进知识库」的闪记（旧开关残留为关）在这里一次性补记。
            backfillMissingKnowledge()
            ensureRunning()
        }
    }

    /** 外部（权限中心 / Root 检测完成）通知 Root 状态可能变化：必要时重新拉起监听与接管。 */
    fun onRootStateChanged() {
        if (!installed) return
        statusTick++
        scope.launch { ensureRunning() }
    }

    /** 强制刷新一次状态版本号（页面每秒调一次即可拿到监听器实时状态）。 */
    fun refreshStatus() {
        statusTick++
    }

    fun status(): FlashStatus = FlashStatus(
        captureEnabled = captureEnabled,
        takeoverColorOS = takeoverColorOS,
        rootGranted = RootAccess.cachedState() == RootState.GRANTED,
        accessibilityConnected = VaporAccessibilityService.isConnected(),
        accessibilityEnabled = VaporAccessibilityService.isEnabled(app),
        snifferRunning = ThreeFingerSwipeSniffer.running,
        snifferError = ThreeFingerSwipeSniffer.lastError,
        lastCaptureAt = lastCaptureAt,
        colorOSFlagApplied = colorOSFlagApplied,
    )

    // ---- 开关 ----

    /** 打开 / 关闭三指上滑闪记。 */
    fun updateCaptureEnabled(enabled: Boolean) {
        if (captureEnabled == enabled) return
        captureEnabled = enabled
        prefs.edit().putBoolean(KEY_CAPTURE, enabled).apply()
        statusTick++
        scope.launch {
            if (enabled) {
                ensureRunning()
            } else {
                ThreeFingerSwipeSniffer.stop()
                restoreColorOSFlag()
                bumpStatus()
            }
        }
    }

    /** 打开 / 关闭「接管三指上滑」（关闭 ColorOS 小布记忆的同款手势）。 */
    fun updateTakeoverColorOS(enabled: Boolean) {
        if (takeoverColorOS == enabled) return
        takeoverColorOS = enabled
        prefs.edit().putBoolean(KEY_TAKEOVER, enabled).apply()
        statusTick++
        scope.launch {
            if (!captureEnabled) return@launch
            if (enabled && RootAccess.cachedState() == RootState.GRANTED) {
                applyColorOSFlag()
            } else if (!enabled) {
                restoreColorOSFlag()
            }
            bumpStatus()
        }
    }

    /** 打开 / 关闭「自动分析」（用当前模型整理每条新闪记）。 */
    fun updateAutoAnalyzeEnabled(enabled: Boolean) {
        if (autoAnalyzeEnabled == enabled) return
        autoAnalyzeEnabled = enabled
        prefs.edit().putBoolean(KEY_AUTO_ANALYZE, enabled).apply()
        statusTick++
    }

    /** 打开 / 关闭「分析后自动写入知识库」。 */
    fun updateAutoKnowledgeEnabled(enabled: Boolean) {
        if (autoKnowledgeEnabled == enabled) return
        autoKnowledgeEnabled = enabled
        // 用户手动设置过就记下迁移已完成：之后关闭就是真关闭，启动时不再被一次性修复改回开。
        prefs.edit().putBoolean(KEY_AUTO_KNOWLEDGE, enabled).putBoolean(KEY_AUTO_KNOWLEDGE_REPAIRED, true).apply()
        statusTick++
    }

    /** 打开 / 关闭「AI 分析完成后自动移入回收站」（条件触发）。 */
    fun updateAutoTrashAfterAnalyze(enabled: Boolean) {
        if (autoTrashAfterAnalyze == enabled) return
        autoTrashAfterAnalyze = enabled
        prefs.edit().putBoolean(KEY_AUTO_TRASH_AFTER_ANALYZE, enabled).apply()
        statusTick++
    }

    /** 设置「闪记保存满 N 天后自动移入回收站」（时间条件；0 = 永不自动移入）。修改后立即扫描一次。 */
    fun updateAutoTrashDays(days: Int) {
        val next = clampTrashRetentionDays(days)
        if (autoTrashDays == next) return
        autoTrashDays = next
        prefs.edit().putInt(KEY_AUTO_TRASH_DAYS, next).apply()
        statusTick++
        if (next > 0) scope.launch { sweepAutoTrashNow() }
    }

    /**
     * 读取「命中标签后自动记入知识库」开关，并做一次性迁移修复。
     *
     * 旧版本用 `auto_knowledge`（默认关），新版本改成 `auto_knowledge_v2`（默认开）。线上出现过
     * 旧键=true、新键却残留 false 的机器：闪记明明命中「记账」并抽出了字段，却因为开关是关的
     * 永远不写进知识库，界面上还像是「开了自动分析」。这里在旧键为开时把新键纠正为开，
     * 并写标记只修一次；此后用户手动关闭仍然生效。
     */
    private fun loadAndRepairAutoKnowledge(): Boolean {
        val hasNew = prefs.contains(KEY_AUTO_KNOWLEDGE)
        val current = prefs.getBoolean(KEY_AUTO_KNOWLEDGE, true)
        val repaired = prefs.getBoolean(KEY_AUTO_KNOWLEDGE_REPAIRED, false)
        val resolved = resolveAutoKnowledgeFlag(
            hasNew = hasNew,
            current = current,
            legacy = prefs.getBoolean(KEY_AUTO_KNOWLEDGE_LEGACY, true),
            repaired = repaired,
        )
        if (!hasNew || resolved != current || !repaired) {
            prefs.edit()
                .putBoolean(KEY_AUTO_KNOWLEDGE, resolved)
                .putBoolean(KEY_AUTO_KNOWLEDGE_REPAIRED, true)
                .apply()
        }
        return resolved
    }

    /**
     * 把「已经命中标签、但名下还没有任何知识库记录」的闪记补记进去（只在自动记入开启时）。
     * 覆盖两种历史情况：自动记入开关被旧值卡在关闭；以及分析写库失败/被竞态清掉。
     */
    private suspend fun backfillMissingKnowledge() {
        if (!autoKnowledgeEnabled) return
        runCatching {
            val tags = vault.listTags().associateBy { it.name }
            val recordedNotes = vault.entries().mapNotNull { it.noteId }.toSet()
            val pending = store.loadFlashCaptures().filter { record ->
                record.analyzedAt != null &&
                    record.id !in recordedNotes &&
                    tags[record.aiCategory]?.autoAnalyze == true &&
                    memoryStructuredItems(record).isNotEmpty()
            }
            if (pending.isEmpty()) return@runCatching
            var ok = 0
            pending.forEach { record ->
                val tag = tags[record.aiCategory] ?: return@forEach
                val written = vault.replaceNoteEntries(
                    ref = tag.name,
                    items = memoryStructuredItems(record),
                    noteId = record.id,
                    noteTitle = record.title,
                    rawText = record.text,
                    auto = true,
                    at = record.createdAt,
                )
                if (written.isNotEmpty()) {
                    ok += 1
                    Log.i(TAG, "backfilled id=${record.id} tag=${tag.name} entries=${written.size}")
                } else {
                    Log.w(TAG, "backfill skipped id=${record.id} tag=${tag.name}: no recordable fields")
                }
            }
            if (ok > 0) {
                publishFlashes(store.loadFlashCaptures())
                bumpStatus()
            }
        }.onFailure { Log.w(TAG, "backfill knowledge failed: ${it.message}") }
    }

    fun dismissNotice() {
        notice = null
    }

    // ---- 闪记 / 存取 ----

    /** 三指上滑回调（在监听线程上）；三指闪记开关关闭时不响应。捕获后自动打开它的闪记详情。 */
    private fun onThreeFingerSwipeUp() {
        if (!captureEnabled) return
        startCapture(openDetail = true)
    }

    /**
     * 系统小帮手右上角「闪记」按钮：小帮手收起后由 SystemHelperActivity 调用，
     * 截取当前屏幕（读屏文本 + 截图）并自动存入闪记列表。不依赖 root / 三指监听，也不受三指闪记开关限制。
     * 小帮手添加的闪记不自动打开详情，直接进入闪记页的「待整理」列表（[pendingRevealFlashId]）。
     */
    fun captureNow() {
        if (!installed) return
        startCapture(openDetail = false)
    }

    /**
     * 节流后切到 IO 协程做截图、读屏（三指手势与系统小帮手闪记按钮共用）。
     * [openDetail] = true：捕获后打开闪记详情（三指上滑）；false：只落进「待整理」列表（小帮手）。
     */
    private fun startCapture(openDetail: Boolean) {
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (captureInFlight) return
            if (now - lastHandledAt < GESTURE_DEBOUNCE_MS) return
            lastHandledAt = now
            captureInFlight = true
        }
        scope.launch {
            try {
                captureCurrentScreen(openDetail)
            } catch (error: Throwable) {
                Log.w(TAG, "capture failed: ${error.message}", error)
                mainHandler.post { notice = "闪记失败：${error.message ?: "未知错误"}" }
            } finally {
                captureInFlight = false
            }
        }
    }

    /**
     * 抓取当前屏幕（读屏文本 + 截图）并自动存入闪记列表（flash_capture），随后排队按标签模板做 AI 分析。
     * [openDetail] = true 打开详情（[pendingOpenFlashId]）；false 直接进「待整理」列表（[pendingRevealFlashId]）。
     */
    private suspend fun captureCurrentScreen(openDetail: Boolean) {
        val createdAt = System.currentTimeMillis()
        val id = "flash-$createdAt-${(100..999).random()}"
        val dir = java.io.File(app.filesDir, "memories").apply { mkdirs() }
        val imageFile = java.io.File(dir, "$id.jpg")
        // 省电：无障碍平时是空闲精简订阅；三指闪记这一下临时升到完整档，拿全界面树后立刻归还。
        VaporAccessibilityService.holdRich("memory")
        val snapshot = try {
            VaporAccessibilityService.snapshotForMemory(imageFile)
        } finally {
            VaporAccessibilityService.releaseRich("memory")
        }
        val pkg = snapshot?.packageName
        val appLabel = resolveAppLabel(pkg)
        val cleanText = cleanAccessibilityDump(snapshot?.text.orEmpty()).take(MAX_TEXT_CHARS)
        val imagePath = imageFile.absolutePath.takeIf {
            snapshot?.screenshotSaved == true && imageFile.exists() && imageFile.length() > 0
        }
        if (cleanText.isBlank() && imagePath == null) {
            Log.w(TAG, "nothing captured: snapshot=$snapshot")
            mainHandler.post { notice = "这次没取到屏幕内容（需要开启 Vapor 无障碍服务）" }
            return
        }
        val windowTitle = snapshot?.windowTitle?.trim().orEmpty()
        val record = FlashRecord(
            id = id,
            createdAt = createdAt,
            title = deriveMemoryTitle(cleanText, windowTitle, appLabel, pkg),
            text = cleanText,
            imagePath = imagePath,
            sourcePackage = pkg,
            sourceApp = appLabel,
            sourceTitle = windowTitle.takeIf { it.isNotBlank() },
            source = "flash",
        )
        // 捕获即自动进入闪记：直接写入 flash_capture 表并刷新列表，不需要用户在详情页再点「存入闪记」。
        store.saveFlashCapture(record)
        publishFlashes(store.loadFlashCaptures())
        scheduleAnalysis(record.id)
        mainHandler.post {
            if (openDetail) {
                pendingRevealFlashId = null
                pendingOpenFlashId = record.id
            } else {
                // 小帮手添加的闪记直接进入「待整理」：不打开详情，只让闪记页切到待整理并清搜索。
                pendingOpenFlashId = null
                pendingRevealFlashId = record.id
            }
            lastCaptureAt = createdAt
        }
        Log.i(TAG, "captured flash id=$id app=$appLabel text=${cleanText.length} image=${imagePath != null}")
        VaporAccessibilityService.showMemorySavedNotice("闪记已保存 · 点击查看", record.id)
    }

    /** 闪记页打开刚捕获闪记的详情后调用：清空待打开标记，避免以后进入页签时再次自动跳转。 */
    fun consumePendingOpenFlash(id: String) {
        if (pendingOpenFlashId == id) pendingOpenFlashId = null
    }

    /** 闪记页已按小帮手新增的闪记切到「待整理」列表后调用：清空待揭示标记，避免以后进入页签时再次强制切换。 */
    fun consumePendingRevealFlash(id: String) {
        if (pendingRevealFlashId == id) pendingRevealFlashId = null
    }

    /**
     * 点「闪记已保存 · 点击查看」胶囊时调用：把这条闪记重新置为待打开（仍在闪记列表 / 回收站里才生效）。
     * 即使后台已经组合过的闪记页消费掉了上一次待打开标记，回到库页也能切到「闪记」页签并打开这条闪记的详情。
     */
    fun requestOpenFlash(id: String) {
        if (id.isBlank()) return
        if (flashes.any { it.id == id } || trashedFlashes.any { it.id == id }) {
            pendingRevealFlashId = null
            pendingOpenFlashId = id
        }
    }

    /**
     * 手动上传一张图片作为闪记（闪记页空态右侧的「手动上传」）：
     * 解码后压成 JPEG 存到 memories 目录，写入 flash_capture 表并刷新列表；来源记为 manual。
     */
    suspend fun importImage(context: Context, uri: Uri): Result<FlashRecord> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            var imageFile: java.io.File? = null
            try {
                if (!installed) error("闪记还没准备好")
                val now = System.currentTimeMillis()
                val id = "flash-$now-${(100..999).random()}"
                val dir = java.io.File(app.filesDir, "memories").apply { mkdirs() }
                val target = java.io.File(dir, "$id.jpg")
                imageFile = target
                val resolver = context.contentResolver

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("选中的不是图片")

                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
                val bitmap = resolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, BitmapFactory.Options().apply { inSampleSize = sample })
                } ?: error("读取图片失败")
                try {
                    java.io.FileOutputStream(target).use { out ->
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)) error("保存图片失败")
                    }
                } finally {
                    bitmap.recycle()
                }

                val displayName = queryDisplayName(resolver, uri)
                val title = displayName?.substringBeforeLast('.')?.trim()?.take(24)
                    ?.takeIf { it.isNotEmpty() } ?: "手动上传的图片"
                val record = FlashRecord(
                    id = id,
                    createdAt = now,
                    title = title,
                    text = "",
                    imagePath = target.absolutePath,
                    source = "manual",
                )
                store.saveFlashCapture(record)
                publishFlashes(store.loadFlashCaptures())
                scheduleAnalysis(record.id)
                Log.i(TAG, "imported manual flash id=$id bytes=${target.length()}")
                Result.success(record)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                imageFile?.delete()
                throw cancel
            } catch (error: Throwable) {
                imageFile?.delete()
                Log.w(TAG, "manual import failed: ${error.message}")
                Result.failure(error)
            }
        }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    /** 彻底删除一条闪记：删行、截图文件与该闪记在知识库标签下已记入的记录。 */
    suspend fun deleteFlash(id: String): Boolean = purgeFlash(id)

    /**
     * 把一条闪记移入回收站：连同它已记入知识库的记录一起移走（记录条数记在 trashedKbEntries），
     * 之后可在回收站恢复或彻底删除。
     */
    suspend fun trashFlash(id: String): Boolean {
        val record = store.findFlashCapture(id) ?: return false
        if (record.trashed) return true
        val entries = runCatching { vault.entriesByNote(id) }.getOrDefault(emptyList())
        if (entries.isNotEmpty()) {
            runCatching { vault.deleteEntriesByNote(id) }
                .onFailure { Log.w(TAG, "trash flash entries failed id=$id: ${it.message}") }
        }
        store.saveFlashCapture(
            record.copy(
                trashedAt = System.currentTimeMillis(),
                trashedKbEntries = entries.size,
            ),
        )
        publishFlashes(store.loadFlashCaptures())
        publishTrashed(store.loadTrashedFlashCaptures())
        Log.i(TAG, "trashed flash id=$id kbEntries=${entries.size}")
        return true
    }

    /** 从回收站恢复闪记：清空回收标记，并按移走时的条数把知识库记录重新记回去。 */
    suspend fun restoreFlash(id: String): Boolean {
        val record = store.findFlashCapture(id) ?: return false
        if (!record.trashed) return true
        store.saveFlashCapture(record.copy(trashedAt = null, trashedKbEntries = 0))
        if (record.trashedKbEntries > 0) {
            val tagName = record.aiCategory?.takeIf { it.isNotBlank() }
            val items = memoryStructuredItems(record)
            if (tagName != null && items.isNotEmpty()) {
                runCatching {
                    vault.replaceNoteEntries(
                        ref = tagName,
                        items = items,
                        noteId = record.id,
                        noteTitle = record.title,
                        rawText = record.text,
                        auto = true,
                        at = record.createdAt,
                        keepManual = false,
                    )
                }.onFailure { Log.w(TAG, "restore flash entries failed id=$id: ${it.message}") }
            }
        }
        publishFlashes(store.loadFlashCaptures())
        publishTrashed(store.loadTrashedFlashCaptures())
        Log.i(TAG, "restored flash id=$id kbEntries=${record.trashedKbEntries}")
        return true
    }

    /** 彻底删除回收站里的闪记：删行、截图与该闪记名下的知识库记录，不可恢复。 */
    suspend fun purgeFlash(id: String): Boolean {
        val record = store.findFlashCapture(id) ?: return false
        store.deleteFlashCapture(id)
        record.imagePath?.let { path -> runCatching { java.io.File(path).delete() } }
        runCatching { vault.deleteEntriesByNote(id) }
            .onFailure { Log.w(TAG, "purge flash entries failed id=$id: ${it.message}") }
        publishFlashes(store.loadFlashCaptures())
        publishTrashed(store.loadTrashedFlashCaptures())
        return true
    }

    /** 清空闪记回收站：彻底删除其中全部闪记与截图，返回删除条数。 */
    suspend fun purgeAllTrashed(): Int {
        val records = store.loadTrashedFlashCaptures()
        if (records.isEmpty()) return 0
        for (record in records) {
            store.deleteFlashCapture(record.id)
            record.imagePath?.let { path -> runCatching { java.io.File(path).delete() } }
            runCatching { vault.deleteEntriesByNote(record.id) }
                .onFailure { Log.w(TAG, "purge flash entries failed id=${record.id}: ${it.message}") }
        }
        publishFlashes(store.loadFlashCaptures())
        publishTrashed(store.loadTrashedFlashCaptures())
        Log.i(TAG, "purged all trashed flashes count=${records.size}")
        return records.size
    }

    /** 清空闪记：彻底删除全部闪记（含回收站）、截图与关联的知识库记录，返回删除条数。 */
    suspend fun clearAll(): Int {
        val records = store.loadFlashCaptures() + store.loadTrashedFlashCaptures()
        withContextMain {
            pendingOpenFlashId = null
            pendingRevealFlashId = null
        }
        if (records.isEmpty()) return 0
        store.deleteAllFlashCaptures()
        for (record in records) {
            record.imagePath?.let { path -> runCatching { java.io.File(path).delete() } }
            runCatching { vault.deleteEntriesByNote(record.id) }
                .onFailure { Log.w(TAG, "clear flash entries failed id=${record.id}: ${it.message}") }
        }
        publishFlashes(emptyList())
        publishTrashed(emptyList())
        Log.i(TAG, "cleared all flashes count=${records.size}")
        return records.size
    }

    /** 清理回收站里已超过保留期的闪记（按设置 memory.trashRetentionDays，默认 30 天；0 = 永不自动删除）。 */
    suspend fun purgeExpiredTrashNow(now: Long = System.currentTimeMillis()): Int {
        if (!installed) return 0
        val days = runCatching { settingsStore.load().memory.trashRetentionDays }
            .getOrDefault(DEFAULT_TRASH_RETENTION_DAYS)
        val expired = store.loadTrashedFlashCaptures().filter { isTrashExpired(it.trashedAt, now, days) }
        if (expired.isEmpty()) return 0
        for (record in expired) {
            store.deleteFlashCapture(record.id)
            record.imagePath?.let { path -> runCatching { java.io.File(path).delete() } }
            runCatching { vault.deleteEntriesByNote(record.id) }
                .onFailure { Log.w(TAG, "purge flash entries failed id=${record.id}: ${it.message}") }
        }
        publishFlashes(store.loadFlashCaptures())
        publishTrashed(store.loadTrashedFlashCaptures())
        Log.i(TAG, "purged ${expired.size} expired trashed flashes (retention=$days days)")
        return expired.size
    }

    /**
     * 自动移入回收站（时间条件）：保存满 [autoTrashDays] 天的闪记自动移入回收站（0 = 关闭不自作主张）。
     * 与手动「移入回收站」走同一条 [trashFlash] 链路：关联的知识库记录一起移走，可在回收站恢复。
     * 在启动、进入闪记页、修改天数时调用；返回本次移入的条数。
     */
    suspend fun sweepAutoTrashNow(now: Long = System.currentTimeMillis()): Int {
        if (!installed) return 0
        val days = autoTrashDays
        if (days <= 0) return 0
        val expired = store.loadFlashCaptures().filter { it.createdAt > 0L && now - it.createdAt >= days * TRASH_DAY_MS }
        if (expired.isEmpty()) return 0
        var count = 0
        for (record in expired) {
            if (runCatching { trashFlash(record.id) }.getOrDefault(false)) count += 1
        }
        if (count > 0) {
            val pending = pendingOpenFlashId
            if (pending != null && expired.any { it.id == pending }) {
                withContextMain { if (pendingOpenFlashId == pending) pendingOpenFlashId = null }
            }
            val pendingReveal = pendingRevealFlashId
            if (pendingReveal != null && expired.any { it.id == pendingReveal }) {
                withContextMain { if (pendingRevealFlashId == pendingReveal) pendingRevealFlashId = null }
            }
            bumpStatus()
            Log.i(TAG, "auto trashed $count flash(es) older than $days days")
        }
        return count
    }

    suspend fun find(id: String): FlashRecord? = store.findFlashCapture(id)

    suspend fun all(): List<FlashRecord> = store.loadFlashCaptures()

    private suspend fun publishFlashes(list: List<FlashRecord>) {
        withContextMain { flashes = list }
    }

    private suspend fun publishTrashed(list: List<FlashRecord>) {
        withContextMain { trashedFlashes = list }
    }

    private suspend fun bumpStatus() {
        withContextMain { statusTick++ }
    }

    private suspend fun withContextMain(block: () -> Unit) {
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) { block() }
    }

    // ---- AI 自动归类：按知识库标签模板抽取字段，并记入知识库对应标签 ----

    /** 新闪记保存后调用：自动分析开关打开时排队做 AI 分析（串行执行，避免并发抢模型）。 */
    private fun scheduleAnalysis(id: String) {
        if (!autoAnalyzeEnabled) return
        scope.launch {
            analysisMutex.withLock { analyzeLocked(id, manual = false) }
        }
    }

    /** 手动触发一次 AI 分析（不受自动分析开关限制），返回更新后的记录；失败或没有文字时返回 null。 */
    suspend fun analyzeNow(id: String): FlashRecord? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        analysisMutex.withLock { analyzeLocked(id, manual = true) }
    }

    private suspend fun analyzeLocked(id: String, manual: Boolean): FlashRecord? {
        var record = store.findFlashCapture(id) ?: return null
        if (!manual && id in manualEditedIds) {
            Log.i(TAG, "auto analysis skipped id=$id: fields edited manually")
            return null
        }
        val imagePath = record.imagePath?.takeIf { java.io.File(it).isFile }
        if (record.text.isBlank() && imagePath == null) {
            Log.i(TAG, "analysis skipped id=$id: no text")
            return null
        }
        if (!manual && !autoAnalyzeEnabled) return null
        setAnalyzing(id, true)
        try {
            val settings = runCatching { settingsStore.load() }.getOrNull() ?: return null
            val tags = runCatching { vault.listTags() }.getOrElse { emptyList() }
            // 没有读屏文字（例如手动上传的截图）时先用本地 OCR 从截图里提文字；OCR 模型未下载就跳过（视觉模型仍可直接看图）。
            var text = record.text
            if (text.isBlank() && imagePath != null) {
                val ocrText = ScreenOcrRecognizer.recognizeFile(app, imagePath)
                if (!ocrText.isNullOrBlank()) {
                    text = ocrText.take(MAX_TEXT_CHARS)
                    val withOcr = record.copy(text = text)
                    if (store.findFlashCapture(id) != null) {
                        store.saveFlashCapture(withOcr)
                        record = withOcr
                        publishFlashes(store.loadFlashCaptures())
                        Log.i(TAG, "ocr text extracted id=$id chars=${text.length}")
                    }
                } else {
                    Log.i(TAG, "ocr skipped id=$id: model not ready or no text recognized")
                }
            }
            val result = MemoryAnalyzer.analyze(
                settings = settings,
                tags = tags,
                title = record.title,
                text = text,
                appLabel = record.sourceApp,
                pageTitle = record.sourceTitle,
                imagePath = imagePath,
            ) ?: return null
            if (!manual) {
                val sensitive = SensitiveFilter.hitAny(
                    buildList {
                        add(result.summary)
                        addAll(result.keywords)
                        result.items.forEach { item -> addAll(item.values) }
                    },
                )
                if (sensitive != null) {
                    Log.w(TAG, "auto analysis blocked id=$id: ${sensitive.code}")
                    return null
                }
            }
            val template = result.tag?.let { name -> tags.firstOrNull { it.name == name } }
            val items = result.items
            val updated = record.copy(
                aiCategory = template?.name,
                aiSummary = result.summary,
                aiDetails = null,
                aiTags = result.keywords.joinToString(",").takeIf { it.isNotBlank() },
                aiFields = if (items.size == 1) fieldsToJson(items.first()) else null,
                aiItems = if (items.size > 1) fieldsArrayToJson(items) else null,
                analyzedAt = System.currentTimeMillis(),
            )
            // 分析期间这条闪记可能已被彻底删除 / 清空：不要再把它写回去。
            if (store.findFlashCapture(id) == null) return null
            store.saveFlashCapture(updated)
            if (manual) manualEditedIds.remove(id)
            publishFlashes(store.loadFlashCaptures())
            Log.i(
                TAG,
                "analyzed id=$id tag=${template?.name ?: "无"} items=${items.size} keywords=${result.keywords.size} " +
                    "summary=${result.summary.length}",
            )
            if (autoKnowledgeEnabled) {
                // 同一闪记重复分析：用最新结果整体替换它名下「自动记入」的记录；没有匹配标签、或该标签关了「自动记入」时清掉旧的自动记录。
                // 模型通过 kb_record 手动记下的记录（auto=false）不会被这里删掉。
                val autoRecord = template != null && template.autoAnalyze
                runCatching {
                    vault.replaceNoteEntries(
                        ref = if (autoRecord) template?.name else null,
                        items = if (autoRecord) items else emptyList(),
                        noteId = record.id,
                        noteTitle = record.title,
                        rawText = record.text,
                        auto = true,
                        at = record.createdAt,
                    )
                }.onSuccess { written ->
                    when {
                        written.isNotEmpty() -> Log.i(TAG, "recorded id=$id tag=${template?.name ?: "-"} entries=${written.size}")
                        template == null -> Log.i(TAG, "not recorded id=$id: analysis matched no tag")
                        !template.autoAnalyze -> Log.i(TAG, "not recorded id=$id: tag ${template.name} has auto-record off")
                        items.isEmpty() -> Log.w(TAG, "not recorded id=$id: tag ${template.name} matched but no fields extracted")
                        else -> Log.w(TAG, "not recorded id=$id: tag ${template.name} items=${items.size} but none passed required-field validation")
                    }
                }.onFailure { error ->
                    Log.w(TAG, "auto record entries failed id=$id: ${error.message}")
                }
            } else {
                Log.i(TAG, "not recorded id=$id: auto knowledge switch is off")
            }
            // 条件触发：AI 分析完成（已保存分析结果并走完自动记入）后自动移入回收站；可在回收站恢复。
            if (autoTrashAfterAnalyze) {
                val trashed = runCatching { trashFlash(id) }.getOrDefault(false)
                if (trashed) {
                    val pending = pendingOpenFlashId
                    if (pending == id) withContextMain { if (pendingOpenFlashId == id) pendingOpenFlashId = null }
                    if (pendingRevealFlashId == id) withContextMain { if (pendingRevealFlashId == id) pendingRevealFlashId = null }
                    Log.i(TAG, "auto trashed id=$id after analysis")
                }
            }
            return store.findFlashCapture(id) ?: updated
        } catch (error: Throwable) {
            Log.w(TAG, "analysis failed id=$id: ${error.message}")
            return null
        } finally {
            setAnalyzing(id, false)
        }
    }

    private suspend fun setAnalyzing(id: String, on: Boolean) {
        withContextMain {
            analyzingIds = if (on) analyzingIds + id else analyzingIds - id
        }
    }

    /**
     * 把一条闪记已分析出的标签与字段记入知识库（对应标签下的结构化记录）。
     * 同一闪记重复记入会原地替换，不会产生重复记录。返回写入的记录条数。
     */
    suspend fun writeToKnowledge(id: String): Result<Int> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            analysisMutex.withLock {
                val record = store.findFlashCapture(id)
                    ?: return@withLock Result.failure(IllegalStateException("找不到这条闪记"))
                val tagName = record.aiCategory?.takeIf { it.isNotBlank() }
                    ?: return@withLock Result.failure(IllegalStateException("这条闪记还没有匹配的标签，先点「重新分析」"))
                val items = memoryStructuredItems(record)
                if (items.isEmpty()) {
                    return@withLock Result.failure(IllegalStateException("这条闪记没有可记入的字段（可能缺少必填项）"))
                }
                runCatching {
                    val written = vault.replaceNoteEntries(
                        ref = tagName,
                        items = items,
                        noteId = record.id,
                        noteTitle = record.title,
                        rawText = record.text,
                        auto = false,
                        at = record.createdAt,
                    )
                    if (written.isEmpty()) {
                        throw IllegalStateException("记入失败：缺少必填字段，请检查「$tagName」的字段模板")
                    }
                    Log.i(TAG, "recorded flash=${record.id} tag=$tagName entries=${written.size}")
                    written.size
                }.onFailure { Log.w(TAG, "record knowledge failed id=$id: ${it.message}") }
            }
        }

    /**
     * 手动填写 / 修改一条闪记的结构化字段（不依赖 AI 分析结果）：
     * - [category] 记录类型（标签模板名称），[items] 为各条字段值（key → value，来自编辑页草稿）；
     * - 按模板归一化后写回 aiCategory / aiFields / aiItems，analyzedAt 记为本次整理时间；
     * - 已记入知识库的记录同步更新；还没记入但开着自动归档的，按新字段补记（auto=true）。
     * 返回更新后的闪记记录。
     */
    suspend fun updateStructuredFields(
        id: String,
        category: String?,
        items: List<Map<String, String>>,
    ): Result<FlashRecord> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        analysisMutex.withLock {
            val record = store.findFlashCapture(id)
                ?: return@withLock Result.failure(IllegalStateException("找不到这条闪记"))
            val tags = runCatching { vault.listTags() }.getOrDefault(emptyList())
            val cleanCategory = category?.trim()?.takeIf { it.isNotEmpty() }
            val template = cleanCategory?.let { name -> tags.firstOrNull { it.name == name } }
            val normalized = normalizeFlashFieldItems(template, items)
            if (normalized.isEmpty()) {
                return@withLock Result.failure(IllegalStateException("请至少填写一个字段"))
            }
            val updated = record.copy(
                aiCategory = template?.name ?: cleanCategory ?: record.aiCategory,
                aiFields = if (normalized.size == 1) fieldsToJson(normalized.first()) else null,
                aiItems = if (normalized.size > 1) fieldsArrayToJson(normalized) else null,
                analyzedAt = System.currentTimeMillis(),
            )
            store.saveFlashCapture(updated)
            manualEditedIds.add(id)
            // 已记入知识库的记录跟着字段一起更新；没记入过但开着自动归档的，按新字段补记。
            val existing = runCatching { vault.entriesByNote(id) }.getOrDefault(emptyList())
            val autoArchive = autoKnowledgeEnabled && template?.autoAnalyze == true
            if (template != null && (existing.isNotEmpty() || autoArchive)) {
                runCatching {
                    vault.replaceNoteEntries(
                        ref = template.name,
                        items = normalized,
                        noteId = updated.id,
                        noteTitle = updated.title,
                        rawText = updated.text,
                        auto = existing.firstOrNull()?.auto ?: true,
                        at = updated.createdAt,
                        keepManual = false,
                    )
                }.onFailure { Log.w(TAG, "sync entries after manual edit failed id=$id: ${it.message}") }
            }
            publishFlashes(store.loadFlashCaptures())
            bumpStatus()
            Log.i(TAG, "manual fields saved id=$id tag=${template?.name ?: "-"} items=${normalized.size}")
            Result.success(updated)
        }
    }

    /** 这条闪记在知识库标签下已记入的记录。 */
    suspend fun recordedEntries(noteId: String): List<KbEntry> =
        runCatching { vault.entriesByNote(noteId) }.getOrDefault(emptyList())

    // ---- 启动 / 接管 ColorOS 三指闪记 ----

    private suspend fun ensureRunning() {
        if (!captureEnabled) {
            ThreeFingerSwipeSniffer.stop()
            restoreColorOSFlag()
            bumpStatus()
            return
        }
        if (RootAccess.cachedState() != RootState.GRANTED) {
            // 已授权过的设备这里会立刻返回；全新安装时弹一次 Magisk/KernelSU 授权框。
            RootAccess.check(timeoutSeconds = 20L)
        }
        bumpStatus()
        val granted = RootAccess.cachedState() == RootState.GRANTED
        if (!granted) {
            ThreeFingerSwipeSniffer.stop()
            Log.w(TAG, "root not granted, sniffer not started (state=${RootAccess.cachedState()})")
            return
        }
        if (takeoverColorOS) applyColorOSFlag()
        ThreeFingerSwipeSniffer.setScreenOn(isScreenInteractive())
        ThreeFingerSwipeSniffer.start()
        bumpStatus()
    }

    /** 亮屏 / 息屏广播：只用来切换三指监听的启停（息屏不读触摸事件）。 */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> ThreeFingerSwipeSniffer.setScreenOn(true)
                Intent.ACTION_SCREEN_OFF -> ThreeFingerSwipeSniffer.setScreenOn(false)
            }
            scope.launch { bumpStatus() }
        }
    }

    private fun registerScreenReceiver() {
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                app.registerReceiver(screenReceiver, filter)
            }
        }.onFailure { Log.w(TAG, "screen receiver register failed: ${it.message}") }
    }

    private fun isScreenInteractive(): Boolean =
        runCatching { app.getSystemService(PowerManager::class.java)?.isInteractive ?: true }.getOrDefault(true)

    /**
     * 把 ColorOS 的三指上滑闪记关掉（记住原值，关闭接管时恢复）。
     * ColorOS 16 上小布记忆的「一键闪记」开关读取的是 system: flash_memory_switch_enable，
     * 同时 secure: three_finger_flash_memory_enable 也一起写，两个键都归零才不会再弹系统记忆仓。
     */
    private suspend fun applyColorOSFlag() {
        if (!prefs.contains(KEY_COLOROS_ORIGINAL)) {
            val original = readColorOSFlag()
            if (original == 0 || original == 1) {
                prefs.edit().putString(KEY_COLOROS_ORIGINAL, original.toString()).apply()
            }
        }
        if (!prefs.contains(KEY_COLOROS_SYSTEM_ORIGINAL)) {
            val original = readColorOSSystemFlag()
            if (original == 0 || original == 1) {
                prefs.edit().putString(KEY_COLOROS_SYSTEM_ORIGINAL, original.toString()).apply()
            }
        }
        val secureOk = writeColorOSFlag(0)
        val systemOk = writeColorOSSystemFlag(0)
        val gleanerOk = applyGleanerSuppression()
        colorOSFlagApplied = secureOk || systemOk || gleanerOk
        Log.i(TAG, "takeover ColorOS three-finger flash memory -> 0 secure=$secureOk system=$systemOk gleanerSuppressed=$gleanerOk")
    }

    /**
     * 停用 ColorOS 的智慧資料感知（gleanerservice）：它是三指闪记的触发端，
     * 只关开关时三指上滑仍会弹出「一鍵閃記功能已停用，是否啟用」底部提示 + 流体云反馈。
     * 停用后三指上滑只由 Vapor 的 root evdev 监听处理。首次停用前记住它原本是否启用，退出接管时恢复。
     */
    private suspend fun applyGleanerSuppression(): Boolean {
        if (!prefs.contains(KEY_GLEANER_WAS_ENABLED)) {
            val disabled = RootAccess.run("pm list packages -d", 6L).output.contains(GLEANER_PKG)
            prefs.edit().putBoolean(KEY_GLEANER_WAS_ENABLED, !disabled).apply()
        }
        val res = RootAccess.run("pm disable-user --user 0 $GLEANER_PKG", 8L)
        val ok = !res.timedOut && (res.exitCode == 0 || res.output.contains("disabled"))
        Log.i(TAG, "suppress ColorOS gleaner ok=$ok out=${res.output.trim().take(120)}")
        return ok
    }

    /** 恢复 ColorOS 智慧資料感知（仅当接管前它是启用状态）。 */
    private suspend fun restoreGleaner() {
        if (!prefs.getBoolean(KEY_GLEANER_WAS_ENABLED, true)) return
        val res = RootAccess.run("pm enable --user 0 $GLEANER_PKG", 8L)
        Log.i(TAG, "restore ColorOS gleaner ok=${!res.timedOut && res.exitCode == 0}")
    }

    /** 恢复 ColorOS 的三指上滑闪记设置（首次接管前的原值，默认 1 = 开启）。 */
    private suspend fun restoreColorOSFlag() {
        if (!colorOSFlagApplied &&
            !prefs.contains(KEY_COLOROS_ORIGINAL) &&
            !prefs.contains(KEY_COLOROS_SYSTEM_ORIGINAL)
        ) return
        val original = prefs.getString(KEY_COLOROS_ORIGINAL, "1")?.toIntOrNull() ?: 1
        val secureOk = writeColorOSFlag(original)
        val systemOriginal = prefs.getString(KEY_COLOROS_SYSTEM_ORIGINAL, "1")?.toIntOrNull() ?: 1
        val systemOk = writeColorOSSystemFlag(systemOriginal)
        restoreGleaner()
        colorOSFlagApplied = false
        Log.i(TAG, "restore ColorOS three-finger flash memory -> $original/$systemOriginal secure=$secureOk system=$systemOk")
    }

    private fun readColorOSFlag(): Int? = runCatching {
        Settings.Secure.getInt(app.contentResolver, COLOROS_KEY)
    }.getOrNull() ?: readFlagViaRoot("secure", COLOROS_KEY)

    private fun readColorOSSystemFlag(): Int? = runCatching {
        Settings.System.getInt(app.contentResolver, COLOROS_SYSTEM_KEY)
    }.getOrNull() ?: readFlagViaRoot("system", COLOROS_SYSTEM_KEY)

    private fun readFlagViaRoot(namespace: String, key: String): Int? = run {
        val res = kotlinx.coroutines.runBlocking { RootAccess.run("settings get $namespace $key", 6L) }
        res.output.trim().lineSequence().lastOrNull { it.trim().isNotEmpty() }?.trim()?.toIntOrNull()
    }

    private suspend fun writeColorOSFlag(value: Int): Boolean {
        val granted = app.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        if (granted && runCatching { Settings.Secure.putInt(app.contentResolver, COLOROS_KEY, value) }.getOrDefault(false)) {
            return true
        }
        val res = RootAccess.run("settings put secure $COLOROS_KEY $value", 6L)
        return !res.timedOut && res.exitCode == 0
    }

    private suspend fun writeColorOSSystemFlag(value: Int): Boolean {
        val granted = app.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        if (granted && runCatching { Settings.System.putInt(app.contentResolver, COLOROS_SYSTEM_KEY, value) }.getOrDefault(false)) {
            return true
        }
        val res = RootAccess.run("settings put system $COLOROS_SYSTEM_KEY $value", 6L)
        return !res.timedOut && res.exitCode == 0
    }

    private fun resolveAppLabel(pkg: String?): String? {
        if (pkg.isNullOrBlank()) return null
        return runCatching {
            val pm = app.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()
    }
}

/**
 * 「命中标签后自动记入知识库」开关的取值规则（纯函数，便于单测）：
 * - 还没做过一次性修复时：旧键 auto_knowledge（默认开）与当前值只要有一个是开，就按开处理——
 *   修复旧版本把新键残留成 false 的机器；
 * - 已修复过：完全尊重当前值（用户手动关闭不再被改回）。
 */
internal fun resolveAutoKnowledgeFlag(hasNew: Boolean, current: Boolean, legacy: Boolean, repaired: Boolean): Boolean {
    if (repaired) return current
    return if (!hasNew) legacy else current || legacy
}