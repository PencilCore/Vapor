// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pencilcore.vapor.android.VaporAccessibilityService
import com.pencilcore.vapor.android.learn.LearnRecorder
import com.pencilcore.vapor.android.learn.LearnedSession
import com.pencilcore.vapor.android.learn.LearnedStep
import com.pencilcore.vapor.core.privacy.SensitiveFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import studio.unl.vapor.VaporSettings
import java.io.File

/** 一次「总结为步骤」的结果。 */
sealed interface LearnSummarizeOutcome {
    data class Saved(val session: LearnSession) : LearnSummarizeOutcome
    data class Failed(val message: String) : LearnSummarizeOutcome
}

/**
 * 自动化 · 学习：学习记录的保存、介绍编辑、总结为步骤（并自动存入经验库供用户勾选注入）。
 *
 * - 录制引擎（无障碍服务侧）结束后发布 [LearnRecorder.finished]，本对象把步骤转存到
 *   `filesDir/learn/sessions.json`（最多保留 30 条，独立于会话与数据库）；
 * - 总结：把「录制步骤 + 每步界面树 + 用户介绍」交给 [LearnAnalyzer] 用当前模型总结成清晰步骤；
 *   成功后自动调用 [ExperienceBank.saveManual] 存成经验卡（sourceTitle=学习 · 标题），
 *   下次遇到类似任务时由用户在经验库勾选注入；
 * - [pendingOpenId]：刚结束录制 / 点结束提示后置位，主界面据此自动跳到「自动化 · 学习」并打开该记录。
 */
object LearnBank {
    private const val TAG = "VaporLearn"
    private const val MAX_SESSIONS = 30
    private const val MAX_INTRO_CHARS = 600
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val writeLock = Any()
    private val serializer = ListSerializer(LearnSession.serializer())

    private lateinit var appContext: Application
    private var loaded = false

    /** 界面观察的学习记录列表（createdAt 倒序）。 */
    var sessions by mutableStateOf<List<LearnSession>>(emptyList())
        private set

    /** 正在总结的学习记录 id（没有则为 null）。 */
    var summarizingId by mutableStateOf<String?>(null)
        private set

    /** 待打开的学习记录 id：结束录制后自动跳到该记录的详情页。 */
    var pendingOpenId by mutableStateOf<String?>(null)
        private set

    /** 每结束一次录制自增：主界面据此回到主列表并翻到「自动化」分页（学习详情由 [pendingOpenId] 打开）。 */
    var jumpToAutomationTick by mutableIntStateOf(0)
        private set

    /** 非 Compose 线程读取的快照。 */
    @Volatile
    private var snapshot: List<LearnSession> = emptyList()

    private val sessionsFile: File
        get() = File(appContext.filesDir, "learn/sessions.json")

    fun install(application: Application) {
        appContext = application.applicationContext as Application
        scope.launch { load() }
        scope.launch {
            LearnRecorder.finished.collect { finished ->
                if (finished != null) onRecorderFinished(finished)
            }
        }
    }

    fun current(): List<LearnSession> = snapshot

    fun find(id: String): LearnSession? = snapshot.firstOrNull { it.id == id }

    fun consumePendingOpen() {
        mainHandler.post { pendingOpenId = null }
    }

    /** 从界面主动请求打开某条学习记录（例如从列表点进去后恢复状态用）。 */
    fun requestOpen(id: String) {
        mainHandler.post { pendingOpenId = id }
    }

    // ---- 录制结束 → 保存 ----

    private suspend fun onRecorderFinished(finished: LearnedSession) {
        // 先清空 finished，避免进程重启后 StateFlow 重放同一条导致重复保存。
        LearnRecorder.clearFinished()
        val steps = finished.steps.map { it.toRecord() }
        if (steps.isEmpty()) {
            Log.i(TAG, "recording finished with no steps (id=${finished.id})")
            return
        }
        val record = LearnSession(
            id = finished.id,
            createdAt = finished.createdAt,
            durationMs = finished.durationMs,
            steps = steps,
        )
        synchronized(writeLock) {
            val next = (listOf(record) + snapshot.filterNot { it.id == record.id })
                .sortedByDescending { it.createdAt }
                .take(MAX_SESSIONS)
            publishLocked(next)
            persistLocked(next)
        }
        mainHandler.post {
            pendingOpenId = record.id
            jumpToAutomationTick++
        }
        VaporAccessibilityService.showLearnFinishedNotice("已结束录制 · 点击补充介绍并总结")
    }

    // ---- 界面操作 ----

    /** 保存用户对这次学习的介绍（最多 600 字）。只更新内存状态，文件写入交给后台线程。 */
    fun updateIntro(id: String, intro: String) {
        val cleaned = intro.take(MAX_INTRO_CHARS)
        synchronized(writeLock) {
            val existing = snapshot.firstOrNull { it.id == id } ?: return
            if (existing.intro == cleaned) return
            publishLocked(snapshot.map { if (it.id == id) it.copy(intro = cleaned) else it })
        }
        schedulePersist()
    }

    fun delete(id: String) {
        synchronized(writeLock) {
            publishLocked(snapshot.filterNot { it.id == id })
        }
        schedulePersist()
        mainHandler.post { if (pendingOpenId == id) pendingOpenId = null }
    }

    /** 删除某条学习记录里的一步（0 起下标）；删除后剩余步骤重新连续编号，不留下空洞序号。 */
    fun deleteStep(sessionId: String, stepIndex: Int) {
        synchronized(writeLock) {
            val existing = snapshot.firstOrNull { it.id == sessionId } ?: return
            if (stepIndex !in existing.steps.indices) return
            val nextSteps = existing.steps.filterIndexed { index, _ -> index != stepIndex }.renumber()
            publishLocked(snapshot.map { if (it.id == sessionId) it.copy(steps = nextSteps) else it })
        }
        schedulePersist()
    }

    /**
     * 在指定下标前插入一步手动补充步骤（[beforeIndex] 为 0 到步数之间的闭区间；等于步数即追加到末尾）。
     * 新步骤带占位描述，时间沿用相邻步骤；插入后全部步骤重新连续编号，后续步骤的引用随序号平移、不被破坏。
     */
    fun insertStep(sessionId: String, beforeIndex: Int) {
        synchronized(writeLock) {
            val existing = snapshot.firstOrNull { it.id == sessionId } ?: return
            val at = beforeIndex.coerceIn(0, existing.steps.size)
            val anchorAtMs = existing.steps.getOrNull(at - 1)?.atMs ?: existing.steps.lastOrNull()?.atMs ?: 0L
            val placeholder = LearnStepRecord(
                index = at + 1,
                atMs = anchorAtMs,
                action = "manual",
                actionLabel = "备注",
                detail = "手动补充步骤",
                tree = "",
                treeReuse = false,
            )
            val nextSteps = existing.steps.toMutableList().apply { add(at, placeholder) }.renumber()
            publishLocked(snapshot.map { if (it.id == sessionId) it.copy(steps = nextSteps) else it })
        }
        schedulePersist()
    }

    /** 改写某一步的描述文字（手动补充步骤用）；不触碰界面树与坐标。 */
    fun updateStepDetail(sessionId: String, stepIndex: Int, detail: String) {
        val cleaned = detail.take(120)
        synchronized(writeLock) {
            val existing = snapshot.firstOrNull { it.id == sessionId } ?: return
            if (stepIndex !in existing.steps.indices) return
            val current = existing.steps[stepIndex]
            if (current.detail == cleaned) return
            val nextSteps = existing.steps.mapIndexed { index, step ->
                if (index == stepIndex) step.copy(detail = cleaned) else step
            }
            publishLocked(snapshot.map { if (it.id == sessionId) it.copy(steps = nextSteps) else it })
        }
        schedulePersist()
    }

    /**
     * 手动修改某一步的应用名 / 页面标题 / 描述（修正录制时捕获错的应用名等）。
     * 应用名改动会同步到同一应用（同 packageName）的其他步骤，改一次整条记录一起修正；
     * 不清空界面树与坐标，也不影响已总结的步骤（需要时可重新总结）。
     */
    fun updateStepInfo(sessionId: String, stepIndex: Int, appName: String, pageTitle: String, detail: String) {
        val cleanApp = cleanStepLine(appName).take(30)
        val cleanPage = cleanStepLine(pageTitle).take(40)
        val cleanDetail = cleanStepLine(detail).take(160)
        synchronized(writeLock) {
            val existing = snapshot.firstOrNull { it.id == sessionId } ?: return
            if (stepIndex !in existing.steps.indices) return
            val current = existing.steps[stepIndex]
            val appChanged = cleanApp != current.appName
            val nextSteps = existing.steps.mapIndexed { index, step ->
                when {
                    index == stepIndex -> step.copy(appName = cleanApp, pageTitle = cleanPage, detail = cleanDetail)
                    appChanged && cleanApp.isNotEmpty() && current.packageName.isNotBlank() &&
                        step.packageName == current.packageName -> step.copy(appName = cleanApp)
                    else -> step
                }
            }
            if (nextSteps == existing.steps) return
            publishLocked(snapshot.map { if (it.id == sessionId) it.copy(steps = nextSteps) else it })
        }
        schedulePersist()
    }

    /**
     * 手动修改「总结出的步骤」（标题 / 目标 / 每一步 / 注意事项 / 关键词）。
     * 标题或步骤为空时返回 null；已存入经验卡的学习记录会把同一份修改同步回经验卡内容，
     * 避免注入给模型的还是旧版本（例如应用名写错的版本）。
     */
    suspend fun updateSummary(
        sessionId: String,
        title: String,
        goal: String,
        steps: List<LearnSummaryStep>,
        notes: List<String> = emptyList(),
        keywords: List<String> = emptyList(),
    ): LearnSession? {
        val cleanTitle = title.trim().take(30)
        val cleanGoal = goal.trim().take(240)
        val cleanSteps = steps.mapNotNull { step ->
            val text = step.text.trim().take(200)
            if (text.isEmpty()) {
                null
            } else {
                step.copy(
                    app = cleanStepLine(step.app).take(30),
                    action = cleanStepLine(step.action).take(20),
                    target = cleanStepLine(step.target).take(60),
                    text = text,
                )
            }
        }.take(12)
        if (cleanTitle.isEmpty() || cleanSteps.isEmpty()) return null
        val cleanNotes = notes.map { it.trim().take(140) }.filter { it.isNotEmpty() }.distinct().take(6)
        val cleanKeywords = keywords.map { it.trim().trim('#').take(16) }.filter { it.isNotEmpty() }.distinct().take(8)
        val existing = find(sessionId) ?: return null
        val summary = LearnSummary(
            title = cleanTitle,
            goal = cleanGoal,
            steps = cleanSteps,
            notes = cleanNotes,
            keywords = cleanKeywords,
            summarizedAt = existing.summary?.summarizedAt ?: System.currentTimeMillis(),
        )
        val updated = existing.copy(summary = summary)
        withContext(Dispatchers.IO) {
            synchronized(writeLock) {
                val next = snapshot.map { if (it.id == sessionId) updated else it }
                publishLocked(next)
                persistLocked(next)
            }
        }
        val experienceId = updated.experienceId
        if (!experienceId.isNullOrBlank()) {
            runCatching {
                val linked = ExperienceBank.find(experienceId)
                val oldVerification = linked?.verification.orEmpty()
                val verification = if (oldVerification.isBlank() || oldVerification.startsWith("完成后确认：")) {
                    cleanGoal.takeIf { it.isNotEmpty() }?.let { "完成后确认：$it" }
                } else {
                    oldVerification
                }
                ExperienceBank.updateContent(
                    id = experienceId,
                    title = cleanTitle,
                    trigger = cleanGoal.ifBlank { "用户要做「$cleanTitle」这件事时" },
                    steps = cleanSteps.map { it.text },
                    pitfalls = cleanNotes,
                    verification = verification,
                    keywords = cleanKeywords,
                    preconditions = linked?.preconditions,
                )
            }.onFailure { Log.w(TAG, "sync summary to experience failed: ${it.message}") }
        }
        return updated
    }

    /** 把当前快照异步写盘（写最新的 snapshot，早先排队的写入不会用旧数据覆盖新数据）。 */
    private fun schedulePersist() {
        scope.launch {
            synchronized(writeLock) { persistLocked(snapshot) }
        }
    }

    /**
     * 用当前模型把这次录制总结成清晰步骤并存入经验库。
     * 可在主线程直接调用（内部切到 IO；状态更新回主线程）。
     */
    suspend fun summarize(settings: VaporSettings, id: String): LearnSummarizeOutcome {
        val session = find(id) ?: return LearnSummarizeOutcome.Failed("学习记录不存在")
        if (session.steps.isEmpty()) return LearnSummarizeOutcome.Failed("这次没有录到步骤，回去重录一次吧")
        if (summarizingId != null) return LearnSummarizeOutcome.Failed("正在总结另一条学习记录，请稍候")
        mainHandler.post { summarizingId = id }
        try {
            val digest = LearnText.buildDigest(session)
            val result = withContext(Dispatchers.IO) { LearnAnalyzer.analyze(settings, digest) }
            return when (result) {
                is LearnExtraction.Draft -> {
                    val summary = LearnSummary(
                        title = result.title.take(30),
                        goal = result.goal.ifBlank { session.intro.trim().take(120) },
                        steps = result.steps,
                        notes = result.notes,
                        keywords = result.keywords,
                        summarizedAt = System.currentTimeMillis(),
                    )
                    val sensitive = SensitiveFilter.hitAny(
                        buildList {
                            add(summary.title)
                            add(summary.goal)
                            addAll(summary.notes)
                            addAll(summary.keywords)
                            summary.steps.forEach { add(it.text) }
                        },
                    )
                    if (sensitive != null) {
                        Log.w(TAG, "learn summary blocked: ${sensitive.code}")
                        return LearnSummarizeOutcome.Failed("总结结果里出现了密码/验证码/证件/卡号/API Key 等敏感信息，已拦截未保存")
                    }
                    val experienceId = withContext(Dispatchers.IO) { saveToExperience(summary) }
                    val latest = find(id) ?: session
                    val updated = latest.copy(
                        status = "summarized",
                        summary = summary,
                        experienceId = experienceId ?: latest.experienceId,
                    )
                    withContext(Dispatchers.IO) {
                        synchronized(writeLock) {
                            val next = snapshot.map { if (it.id == id) updated else it }
                            publishLocked(next)
                            persistLocked(next)
                        }
                    }
                    LearnSummarizeOutcome.Saved(updated)
                }
                LearnExtraction.Invalid -> LearnSummarizeOutcome.Failed("总结失败：当前没有可用模型，或模型输出无法解析")
            }
        } catch (error: Throwable) {
            Log.w(TAG, "summarize failed: ${error.message}")
            return LearnSummarizeOutcome.Failed("总结失败：${error.message ?: "未知错误"}")
        } finally {
            mainHandler.post { if (summarizingId == id) summarizingId = null }
        }
    }

    /** 总结结果同时存入经验库（自动化 · 经验卡），返回经验卡 id；失败不影响总结结果。 */
    private suspend fun saveToExperience(summary: LearnSummary): String? {
        val lines = summary.steps.map { it.text.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        return runCatching {
            val saved = ExperienceBank.saveManual(
                title = summary.title.take(30),
                trigger = summary.goal.take(240).ifBlank { "用户要做「${summary.title}」这件事时" },
                steps = lines,
                pitfalls = summary.notes,
                verification = summary.goal.trim().takeIf { it.isNotEmpty() }?.let { "完成后确认：$it" },
                keywords = summary.keywords,
                sourceTitle = "学习 · ${summary.title}",
            ) ?: return@runCatching null
            saved.first.id
        }.onFailure { Log.w(TAG, "save experience failed: ${it.message}") }.getOrNull()
    }

    // ---- 持久化 ----

    /** 清空全部学习记录（内存与 sessions.json），返回删除条数。 */
    suspend fun clearAll(): Int = withContext(Dispatchers.IO) {
        val count: Int
        synchronized(writeLock) {
            count = snapshot.size
            publishLocked(emptyList())
            runCatching { sessionsFile.delete() }
        }
        mainHandler.post { pendingOpenId = null }
        count
    }

    private suspend fun load() {
        val stored = runCatching {
            val file = sessionsFile
            if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyList()
        }.getOrElse { error ->
            Log.w(TAG, "load learn sessions failed: ${error.message}")
            emptyList()
        }
        synchronized(writeLock) {
            val merged = (snapshot + stored)
                .distinctBy { it.id }
                .sortedByDescending { it.createdAt }
                .take(MAX_SESSIONS)
            publishLocked(merged)
            loaded = true
            if (stored.isNotEmpty() || merged.isNotEmpty()) persistLocked(merged)
        }
    }

    private fun publishLocked(list: List<LearnSession>) {
        snapshot = list
        mainHandler.post { sessions = list }
    }

    private fun persistLocked(list: List<LearnSession>) {
        if (!::appContext.isInitialized || !loaded) return
        runCatching {
            val file = sessionsFile
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "sessions.json.tmp")
            tmp.writeText(json.encodeToString(serializer, list))
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "persist learn sessions failed: ${it.message}") }
    }
}

/** 录制引擎的步骤 → 可持久化的学习步骤记录。 */
internal fun LearnedStep.toRecord(): LearnStepRecord = LearnStepRecord(
    index = index,
    atMs = atMs,
    action = action,
    actionLabel = actionLabel,
    packageName = packageName,
    appName = appName,
    pageTitle = pageTitle,
    target = target,
    detail = detail,
    viewId = viewId,
    className = className,
    left = left,
    top = top,
    right = right,
    bottom = bottom,
    tree = tree,
    treeReuse = treeReuse,
)

/** 步骤列表按当前顺序从 1 重新连续编号。 */
internal fun List<LearnStepRecord>.renumber(): List<LearnStepRecord> =
    mapIndexed { index, step -> step.copy(index = index + 1) }

/** 手动编辑的步骤文字压成单行并去首尾空白，避免输入换行把步骤列表撑乱。 */
private fun cleanStepLine(raw: String): String = raw.replace(Regex("\\s+"), " ").trim()