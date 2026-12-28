// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pencilcore.vapor.core.privacy.SensitiveFilter
import com.pencilcore.vapor.core.privacy.SensitiveHit
import com.pencilcore.vapor.data.ExperienceRecord
import com.pencilcore.vapor.data.VaporDatabase
import com.pencilcore.vapor.data.VaporStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import studio.unl.vapor.VaporSettings
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/** 一次提炼尝试的结果。 */
sealed interface ExperienceExtractOutcome {
    data class Saved(val record: ExperienceRecord, val merged: Boolean) : ExperienceExtractOutcome
    data object Skipped : ExperienceExtractOutcome
    data object NotUseful : ExperienceExtractOutcome
    data object Failed : ExperienceExtractOutcome
    data class SensitiveBlocked(val label: String) : ExperienceExtractOutcome

    val message: String
        get() = when (this) {
            is Saved -> if (merged) "已更新经验卡「${record.title}」" else "已沉淀经验卡「${record.title}」"
            Skipped -> "已跳过"
            NotUseful -> "这次任务没有提炼出可复用的操作经验"
            Failed -> "提炼失败：当前没有可用模型或模型输出无法解析"
            is SensitiveBlocked -> "内容里有${label}等敏感信息，已拦截未保存"
        }
}

/**
 * 自动化 · 经验库（程序性记忆）：
 * 记录 → 提炼 → 存储 → 用户手动勾选注入 → 复用 → 反馈修正。
 *
 * - 任务成功完成且工具步骤达到阈值时，不自动调用模型：由界面弹出统一提示，用户确认后才 [extractManually] 提炼经验卡（触发/前置/步骤/坑/验证）；
 * - 相似经验卡自动合并修订，不会无限堆积；
 * - 不再自动召回：只把用户在经验库列表 / 详情或对话页「经验库」面板里手动勾选的经验卡（settings.automation.injectIds）
 *   经 [injectableRecords] + [buildInjectBlock] 作为临时提示注入（见 ChatViewModel 的 contextAugmenter）；
 * - 模型用 experience_feedback 反馈是否奏效：[feedback] 提升/降低置信度，低分转「待复核」；
 * - 经验只保存在本机 Room 的 experience 表，独立于会话：删会话不丢经验。
 */
object ExperienceBank {
    private const val TAG = "VaporExperience"
    private const val MERGE_THRESHOLD = 0.50f
    /** experience_search 工具检索的最低相关度：只过滤明显无关的噪声。 */
    private const val SEARCH_MIN_SCORE = 0.12f
    /** 手动注入块预算：与 ChatViewModel.MAX_EXPERIENCE_CONTEXT_CHARS 对齐，保证用户勾选的卡连同步骤都能放进本轮附注。 */
    private const val INJECT_BUDGET_CHARS = 10_000

    private lateinit var store: VaporStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // 延迟到首次真正往主线程投递时才创建：纯函数（如 shouldPromptExtraction）在 JVM 单测里访问本对象时
    // 不会因为 Looper.getMainLooper() 的空实现而初始化失败。
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val inflight = ConcurrentHashMap.newKeySet<String>()

    /** 界面观察的经验列表（updatedAt 倒序）。 */
    var experiences by mutableStateOf<List<ExperienceRecord>>(emptyList())
        private set

    /** 是否有经验提炼正在进行（自动或手动）。 */
    var extracting by mutableStateOf(false)
        private set

    /** 非 Compose 线程读取的快照。 */
    @Volatile
    private var snapshot: List<ExperienceRecord> = emptyList()

    fun install(application: Application) {
        store = VaporStore(VaporDatabase.create(application).dao())
        scope.launch { reload() }
    }

    suspend fun reload() {
        val loaded = runCatching { store.loadExperiences() }.getOrElse { error ->
            Log.w(TAG, "load experiences failed: ${error.message}")
            emptyList()
        }
        publish(loaded)
    }

    /** 当前内存快照（不触发 IO）。 */
    fun current(): List<ExperienceRecord> = snapshot

    fun find(id: String): ExperienceRecord? = snapshot.firstOrNull { it.id == id }

    private suspend fun publish(list: List<ExperienceRecord>) {
        snapshot = list
        mainHandler.post { experiences = list }
    }

    private fun updateExtracting(value: Boolean) {
        mainHandler.post { extracting = value }
    }

    private fun upsertLocal(record: ExperienceRecord) {
        val next = (snapshot.filterNot { it.id == record.id } + record)
            .sortedByDescending { it.updatedAt }
        snapshot = next
        mainHandler.post { experiences = next }
    }

    // ---- 提炼 ----

    /**
     * 是否需要弹出「是否提炼为经验卡」的提示（纯本地判断，不调用模型）：
     * 仅当总开关与提示提炼开启、且本次成功任务的工具步骤数达到用户设置的阈值（至少 12 步）。
     */
    fun shouldPromptExtraction(settings: VaporSettings, toolSteps: Int): Boolean {
        val auto = settings.automation.clamped()
        return auto.enabled && auto.promptExtract && toolSteps >= auto.promptThreshold
    }

    /** 用户确认提炼 / 「自动化」板块手动提炼：此时才真正调用一次模型。 */
    suspend fun extractManually(
        settings: VaporSettings,
        conversationId: String,
        conversationTitle: String,
        turn: ExperienceTurnInput,
    ): ExperienceExtractOutcome {
        if (turn.toolLines.isEmpty()) return ExperienceExtractOutcome.NotUseful
        return extract(settings, conversationId, conversationTitle, turn, autoSave = false, manual = true)
    }

    private suspend fun extract(
        settings: VaporSettings,
        conversationId: String,
        conversationTitle: String,
        turn: ExperienceTurnInput,
        autoSave: Boolean,
        manual: Boolean,
    ): ExperienceExtractOutcome {
        val key = "$conversationId|${turn.hashCode()}"
        if (!inflight.add(key)) return ExperienceExtractOutcome.Skipped
        updateExtracting(true)
        try {
            val digest = ExperienceText.buildDigest(turn)
            return when (val result = ExperienceAnalyzer.analyze(settings, digest)) {
                is ExperienceExtraction.Draft -> {
                    // App 线索 = 模型从记录里认出的 App 名/包名 + 工具参数里直接扫到的包名（如 display open_app package=com.xxx）。
                    val draft = result.copy(
                        appHints = ExperienceText.normalizeAppHints(
                            result.appHints + ExperienceText.extractAppHints(turn.toolLines),
                        ),
                    )
                    val saved = saveDraft(
                        draft = draft,
                        sourceConversationId = conversationId.takeIf { it.isNotBlank() },
                        sourceTitle = conversationTitle.takeIf { it.isNotBlank() },
                        auto = !manual && autoSave,
                        explicit = manual,
                    )
                    if (saved == null) {
                        val label = draftSensitiveHit(result)?.label ?: "敏感信息"
                        Log.w(TAG, "extracted experience blocked")
                        ExperienceExtractOutcome.SensitiveBlocked(label)
                    } else {
                        val (record, merged) = saved
                        Log.i(TAG, "extracted experience ${record.id} (merged=$merged, auto=${!manual})")
                        ExperienceExtractOutcome.Saved(record, merged)
                    }
                }
                ExperienceExtraction.NotUseful -> ExperienceExtractOutcome.NotUseful
                ExperienceExtraction.Invalid -> ExperienceExtractOutcome.Failed
            }
        } catch (error: Throwable) {
            Log.w(TAG, "extract failed: ${error.message}")
            return ExperienceExtractOutcome.Failed
        } finally {
            inflight.remove(key)
            updateExtracting(inflight.isNotEmpty())
        }
    }

    /** 模型通过 experience_save 工具主动保存一条经验（手动来源，置信度更高）。 */
    suspend fun saveManual(
        title: String,
        trigger: String,
        steps: List<String>,
        pitfalls: List<String> = emptyList(),
        verification: String? = null,
        keywords: List<String> = emptyList(),
        appHints: List<String> = emptyList(),
        preconditions: String? = null,
        sourceConversationId: String? = null,
        sourceTitle: String? = null,
        explicit: Boolean = false,
    ): Pair<ExperienceRecord, Boolean>? {
        val draft = ExperienceExtraction.Draft(
            title = title.trim().take(30),
            trigger = trigger.trim().take(240),
            keywords = ExperienceText.normalizeKeywords(keywords),
            appHints = ExperienceText.normalizeAppHints(appHints),
            preconditions = preconditions?.trim()?.takeIf { it.isNotEmpty() }?.take(240),
            steps = ExperienceText.normalizeSteps(steps).filterNot { ExperienceText.isProtocolConflictAdvice(it) }.take(8),
            pitfalls = ExperienceText.normalizeSteps(pitfalls).filterNot { ExperienceText.isProtocolConflictAdvice(it) }.map { it.take(140) }.take(6),
            verification = verification?.trim()?.takeIf { it.isNotEmpty() }?.take(240),
            confidence = 0.80f,
        )
        return saveDraft(
            draft = draft,
            sourceConversationId = sourceConversationId?.takeIf { it.isNotBlank() },
            sourceTitle = sourceTitle?.takeIf { it.isNotBlank() },
            auto = false,
            explicit = explicit,
        )
    }

    private fun draftSensitiveHit(draft: ExperienceExtraction.Draft): SensitiveHit? {
        val parts = ArrayList<String?>()
        parts += draft.title
        parts += draft.trigger
        parts += draft.preconditions
        parts += draft.verification
        parts += draft.keywords
        parts += draft.steps
        parts += draft.pitfalls
        return SensitiveFilter.hitAny(parts)
    }

    private suspend fun saveDraft(
        draft: ExperienceExtraction.Draft,
        sourceConversationId: String?,
        sourceTitle: String?,
        auto: Boolean,
        explicit: Boolean,
    ): Pair<ExperienceRecord, Boolean>? {
        if (!explicit) {
            val hit = draftSensitiveHit(draft)
            if (hit != null) {
                Log.w(TAG, "experience draft blocked: ${hit.code}")
                return null
            }
        }
        val now = System.currentTimeMillis()
        val candidate = ExperienceRecord(
            id = newId(now),
            createdAt = now,
            updatedAt = now,
            title = draft.title,
            trigger = draft.trigger,
            keywords = draft.keywords,
            appHints = ExperienceText.normalizeAppHints(draft.appHints),
            steps = draft.steps,
            preconditions = draft.preconditions,
            pitfalls = draft.pitfalls,
            verification = draft.verification,
            sourceConversationId = sourceConversationId,
            sourceTitle = sourceTitle,
            confidence = draft.confidence.coerceIn(0.3f, 0.95f),
            status = "active",
            auto = auto,
        )
        val best = snapshot
            .filter { it.status != "archived" }
            .map { it to ExperienceText.similarity(it, candidate) }
            .filter { it.second >= MERGE_THRESHOLD }
            .maxByOrNull { it.second }
        val record: ExperienceRecord
        val merged: Boolean
        if (best != null) {
            val old = best.first
            record = old.copy(
                updatedAt = now,
                title = candidate.title.ifBlank { old.title },
                trigger = candidate.trigger.ifBlank { old.trigger },
                keywords = (old.keywords + candidate.keywords).distinct().take(8),
                appHints = ExperienceText.normalizeAppHints(old.appHints + candidate.appHints),
                steps = candidate.steps.ifEmpty { old.steps },
                preconditions = candidate.preconditions ?: old.preconditions,
                pitfalls = (old.pitfalls + candidate.pitfalls).distinct().take(8),
                verification = candidate.verification ?: old.verification,
                sourceConversationId = sourceConversationId ?: old.sourceConversationId,
                sourceTitle = sourceTitle ?: old.sourceTitle,
                confidence = max(old.confidence, candidate.confidence).let { (it + 0.04f).coerceAtMost(0.95f) },
                status = "active",
                auto = old.auto && auto,
                // 新提炼/修订的步骤覆盖了旧内容：旧卡的连续失败记录不再沿用。
                failCount = 0,
                lastFailedAt = null,
            )
            merged = true
        } else {
            record = candidate
            merged = false
        }
        store.saveExperience(record)
        upsertLocal(record)
        return record to merged
    }

    private fun newId(now: Long): String = "exp-$now-${(1000..9999).random()}"

    // ---- 检索 / 手动注入 ----

    /** 工具用：按关键词/任务描述搜索经验卡；query 为空时返回最近的经验。结果带分数明细，便于调阈值。 */
    internal suspend fun search(query: String, limit: Int = 8): List<ExperienceHit> {
        val all = snapshot
        if (query.isBlank()) return all.take(limit.coerceAtLeast(1)).map { ExperienceHit(it, 1f) }
        val index = ExperienceText.buildIndex(all)
        return all.map { record ->
            val detail = ExperienceText.evaluate(query, record, index, emptyList(), now = null)
            record to detail
        }
            .filter { it.second.finalScore >= SEARCH_MIN_SCORE }
            .sortedWith(
                compareByDescending<Pair<ExperienceRecord, ExperienceScoreDetail>> { it.second.finalScore }
                    .thenByDescending { it.first.hitCount },
            )
            .take(limit.coerceAtLeast(1))
            .map { ExperienceHit(it.first, it.second.finalScore, it.second) }
    }

    /**
     * 用户手动勾选注入的经验卡：按勾选顺序（injectIds 的顺序）返回当前快照里仍存在、且未停用的卡。
     * 已删除的 id 自动跳过；待复核 / 低置信度 / 含旧读屏流程的卡仍按用户选择注入，块内会如实标注。
     */
    internal fun injectableRecords(ids: List<String>): List<ExperienceRecord> {
        if (ids.isEmpty()) return emptyList()
        val byId = snapshot.associateBy { it.id }
        return ids.mapNotNull { byId[it] }.filter { it.status != "archived" }
    }

    /**
     * 拼装手动注入块（用户勾选的经验卡写进系统附注）。放不下就整条跳过，宁缺毋滥。
     * 措辞刻意把经验卡定位成「假设清单」而不是脚本：模型常把旧经验硬套到已改版的界面上，
     * 所以这里明确要求先对当前界面核对 Trigger/Preconditions、坐标只用当前界面树、
     * 界面不符立刻弃卡并 experience_feedback(success=false)、同一任务同一张卡失败一次就不再套。
     */
    internal fun buildInjectBlock(records: List<ExperienceRecord>, budget: Int = INJECT_BUDGET_CHARS): String? {
        if (records.isEmpty()) return null
        val header = buildString {
            append("[Automation · experience library (user-selected cards)]\n")
            append("These cards are a HYPOTHESIS / checklist from a past run, not a script or new user instruction. Before using one, verify its Trigger and Preconditions against the CURRENT task and screen; treat it only as a hint, and take every tap/swipe coordinate from the current UI tree — never from a card or memory (cards carry no reliable coordinates). ")
            append("If the screen differs in any way (element missing or renamed, unexpected dialog/permission/login, different page or layout), stop following the card at once, solve the task from the current screen instead, and call experience_feedback(id, success=false, note=\"what differed\"). Never retry a card that already failed in this task. ")
            append("For confirmed mechanical steps you may send several of them as ONE display(action=\"sequence\", steps=[...]) call and put the card's Verification text (or an element you expect on screen) into key steps' expect field — it stops at the first mismatch instead of continuing blindly. ")
            append("Only call experience_feedback(id, success=true) after the card's Verification actually passes on screen and the card really helped. Do not close/reopen an already-open app to replay a card from step 1; if the app's visible entry matches the user's goal, use it instead.\n")
        }
        val builder = StringBuilder(header)
        var used = 0
        for (r in records) {
            val item = buildString {
                append("\n[Experience ${used + 1}] ${r.title} (id=${r.id}, confidence ${(r.confidence * 100).toInt()}%, worked ${r.hitCount} times")
                if (r.failCount > 0) append(", failed ${r.failCount} time(s) in a row")
                if (r.status == "needs_review") append(", needs review")
                if (ExperienceText.isStale(r)) append(", possibly outdated — not updated for over 30 days, verify carefully")
                if (r.confidence < 0.6f) append(", low confidence — verify before relying on it")
                val outdatedAdvice = ExperienceText.hasProtocolConflictAdvice(r)
                if (outdatedAdvice) append(", OUTDATED: old re-observe/screenshot-confirm advice removed — its route may be a detour, prefer the app's direct entry for the user's real goal")
                append(")\n")
                append("Trigger: ${r.trigger.take(160)}\n")
                r.preconditions?.takeIf { it.isNotBlank() }?.let { append("Preconditions: ${it.take(140)}\n") }
                val safeSteps = ExperienceText.withoutDisplayLoopAdvice(r.steps)
                if (safeSteps.isNotEmpty()) {
                    append("Steps (hints only — re-anchor every action on the current UI tree):\n")
                    safeSteps.take(7).forEachIndexed { index, step -> append("${index + 1}. ${step.take(140)}\n") }
                }
                val safePitfalls = ExperienceText.withoutDisplayLoopAdvice(r.pitfalls)
                if (safePitfalls.isNotEmpty()) {
                    append("Pitfalls:\n")
                    safePitfalls.take(4).forEach { append("- ${it.take(120)}\n") }
                }
                r.verification?.takeIf { it.isNotBlank() }?.let { append("Verification: ${it.take(140)}\n") }
            }
            if (used > 0 && builder.length + item.length > budget) break
            builder.append(item)
            used += 1
        }
        return if (used == 0) null else builder.toString().trimEnd()
    }

    // ---- 反馈与维护 ----

    /** 反馈经验卡是否奏效：success 提高置信度与复用次数、清零连续失败并转有效；失败降低置信度、累计连续失败，低于 0.42 或连续失败 2 次转待复核。 */
    suspend fun feedback(id: String, success: Boolean, note: String? = null): ExperienceRecord? {
        val current = snapshot.firstOrNull { it.id == id } ?: store.findExperience(id) ?: return null
        val now = System.currentTimeMillis()
        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
        val next = if (success) {
            current.copy(
                updatedAt = now,
                confidence = (current.confidence + 0.08f).coerceAtMost(1f),
                hitCount = current.hitCount + 1,
                lastUsedAt = now,
                lastFeedback = cleanNote,
                failCount = 0,
                status = if (current.status == "archived") "archived" else "active",
            )
        } else {
            val lowered = (current.confidence - 0.18f).coerceAtLeast(0f)
            val failStreak = current.failCount + 1
            current.copy(
                updatedAt = now,
                confidence = lowered,
                lastUsedAt = now,
                lastFailedAt = now,
                failCount = failStreak,
                lastFeedback = cleanNote,
                status = when {
                    current.status == "archived" -> "archived"
                    lowered < 0.42f || failStreak >= ExperienceText.MAX_RECALL_FAIL_STREAK -> "needs_review"
                    else -> current.status
                },
            )
        }
        store.saveExperience(next)
        upsertLocal(next)
        return next
    }

    /** 用户手动切换状态：active / needs_review / archived。手动恢复 active 时清零连续失败。 */
    suspend fun setStatus(id: String, status: String): ExperienceRecord? {
        val current = snapshot.firstOrNull { it.id == id } ?: return null
        val next = current.copy(
            updatedAt = System.currentTimeMillis(),
            status = status,
            failCount = if (status == "active") 0 else current.failCount,
        )
        store.saveExperience(next)
        upsertLocal(next)
        return next
    }

    /**
     * 用户在「自动化 · 经验库」详情页手动编辑经验卡内容。
     * 只改内容字段（标题 / 触发 / 前置 / 步骤 / 坑 / 验证 / 关键词），保留来源、置信度与复用统计；
     * 文本按与保存经验卡相同的规则归一（去坐标、去编号、限长），清零连续失败，待复核的卡改完恢复有效，
     * 已停用的卡保持停用。标题、触发条件或步骤为空时不保存，返回 null。
     */
    suspend fun updateContent(
        id: String,
        title: String,
        trigger: String,
        steps: List<String>,
        pitfalls: List<String> = emptyList(),
        verification: String? = null,
        keywords: List<String> = emptyList(),
        preconditions: String? = null,
    ): ExperienceRecord? {
        val current = snapshot.firstOrNull { it.id == id } ?: store.findExperience(id) ?: return null
        val cleanTitle = title.trim().take(30)
        val cleanTrigger = trigger.trim().take(240)
        val cleanSteps = ExperienceText.normalizeSteps(steps).take(8)
        if (cleanTitle.isEmpty() || cleanTrigger.isEmpty() || cleanSteps.isEmpty()) return null
        val next = current.copy(
            updatedAt = System.currentTimeMillis(),
            title = cleanTitle,
            trigger = cleanTrigger,
            keywords = ExperienceText.normalizeKeywords(keywords),
            steps = cleanSteps,
            preconditions = preconditions?.trim()?.takeIf { it.isNotEmpty() }?.take(240),
            pitfalls = ExperienceText.normalizeSteps(pitfalls).map { it.take(140) }.take(6),
            verification = verification?.trim()?.takeIf { it.isNotEmpty() }?.take(240),
            failCount = 0,
            status = if (current.status == "needs_review") "active" else current.status,
        )
        store.saveExperience(next)
        upsertLocal(next)
        return next
    }

    suspend fun delete(id: String) {
        runCatching { store.deleteExperience(id) }
        val next = snapshot.filterNot { it.id == id }
        snapshot = next
        mainHandler.post { experiences = next }
    }

    /** 清空经验库：删除全部经验卡，返回删除张数。 */
    suspend fun clearAll(): Int {
        val count = snapshot.size
        runCatching { store.clearExperiences() }
        snapshot = emptyList()
        mainHandler.post { experiences = emptyList() }
        return count
    }
}