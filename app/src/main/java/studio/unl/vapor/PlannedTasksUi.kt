// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONArray
import org.json.JSONObject
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.LocalHomeTabActive
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporChevron
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporInlineNotice
import studio.unl.vapor.ui.components.InlineNoticeTone
import studio.unl.vapor.ui.components.VaporItem
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import android.view.ContextThemeWrapper
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

// ====================== 数据模型与本地存储 ======================

internal enum class PlannedRepeat(val label: String) {
    DAILY("每天"),
    WEEKDAYS("工作日"),
    WEEKLY("每周"),
    ONCE("仅一次"),
}

internal data class PlannedTask(
    val id: String,
    val title: String,
    val prompt: String,
    val repeat: PlannedRepeat,
    val hour: Int,
    val minute: Int,
    val weekdays: Set<Int> = emptySet(),
    val onceAt: Long? = null,
    val enabled: Boolean = true,
    val createdAt: Long = 0L,
)

internal data class PlannedTaskPreset(
    val title: String,
    val prompt: String,
    val repeat: PlannedRepeat,
    val hour: Int,
    val minute: Int,
    val weekdays: Set<Int> = emptySet(),
)

private val PlannedTaskPresets = listOf(
    PlannedTaskPreset(
        title = "每日早报",
        prompt = "汇总今天的重要资讯和待办，用三条要点告诉我最值得关注的事。",
        repeat = PlannedRepeat.DAILY,
        hour = 8,
        minute = 0,
    ),
    PlannedTaskPreset(
        title = "每周回顾",
        prompt = "回顾本周的对话和完成事项，整理下周需要继续跟进的重点。",
        repeat = PlannedRepeat.WEEKLY,
        hour = 21,
        minute = 0,
        weekdays = setOf(Calendar.SUNDAY),
    ),
    PlannedTaskPreset(
        title = "工作日提醒",
        prompt = "检查今天尚未完成的任务，提醒我在中午前处理最紧急的一项。",
        repeat = PlannedRepeat.WEEKDAYS,
        hour = 9,
        minute = 0,
    ),
)

/** 计划任务的轻量本地存储：界面新建 / 编辑 / 启停 / 删除都即时落盘，不依赖网络。 */
internal object PlannedTaskStore {
    private const val PREFS_NAME = "vapor_planned_tasks"
    private const val KEY_TASKS = "tasks"

    private var prefs: SharedPreferences? = null
    private var appContext: Context? = null
    private var loaded = false

    var tasks by mutableStateOf<List<PlannedTask>>(emptyList())
        private set

    fun ensure(context: Context) {
        if (loaded) return
        val app = context.applicationContext
        appContext = app
        val p = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        tasks = decode(p.getString(KEY_TASKS, null))
        loaded = true
        // 打开页面 / 进程启动时按当前任务重排一次闹钟：补齐异常退出、系统清理后可能缺失的闹钟。
        PlannedTaskScheduler.sync(app, tasks)
    }

    fun add(task: PlannedTask) {
        commit(tasks + task)
    }

    fun update(task: PlannedTask) {
        commit(tasks.map { if (it.id == task.id) task else it })
    }

    fun delete(id: String) {
        commit(tasks.filterNot { it.id == id })
    }

    fun setEnabled(id: String, enabled: Boolean) {
        commit(tasks.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    private fun commit(next: List<PlannedTask>) {
        tasks = next
        prefs?.edit()?.putString(KEY_TASKS, encode(next))?.apply()
        // 新增 / 编辑 / 启停 / 删除后立刻同步闹钟：该排的排上，该取消的取消。
        appContext?.let { ctx ->
            PlannedTaskScheduler.sync(ctx, next)
            PlannedTaskRunStore.prune(ctx, next.mapTo(HashSet()) { it.id })
        }
    }

    private fun encode(list: List<PlannedTask>): String {
        val array = JSONArray()
        list.forEach { task ->
            array.put(
                JSONObject()
                    .put("id", task.id)
                    .put("title", task.title)
                    .put("prompt", task.prompt)
                    .put("repeat", task.repeat.name)
                    .put("hour", task.hour)
                    .put("minute", task.minute)
                    .put("weekdays", JSONArray(task.weekdays.sorted()))
                    .put("onceAt", task.onceAt ?: JSONObject.NULL)
                    .put("enabled", task.enabled)
                    .put("createdAt", task.createdAt),
            )
        }
        return array.toString()
    }

    private fun decode(raw: String?): List<PlannedTask> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val repeat = PlannedRepeat.entries.firstOrNull { it.name == obj.optString("repeat") }
                        ?: PlannedRepeat.DAILY
                    val weekdays = mutableSetOf<Int>()
                    obj.optJSONArray("weekdays")?.let { days ->
                        for (j in 0 until days.length()) weekdays += days.optInt(j)
                    }
                    val onceAt = if (obj.isNull("onceAt")) null else obj.optLong("onceAt").takeIf { it > 0L }
                    add(
                        PlannedTask(
                            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                            title = obj.optString("title"),
                            prompt = obj.optString("prompt"),
                            repeat = repeat,
                            hour = obj.optInt("hour", 8).coerceIn(0, 23),
                            minute = obj.optInt("minute", 0).coerceIn(0, 59),
                            weekdays = weekdays,
                            onceAt = onceAt,
                            enabled = obj.optBoolean("enabled", true),
                            createdAt = obj.optLong("createdAt", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}

// ====================== 时间与文案工具 ======================

private val WeekdayOrder = listOf(
    Calendar.MONDAY,
    Calendar.TUESDAY,
    Calendar.WEDNESDAY,
    Calendar.THURSDAY,
    Calendar.FRIDAY,
    Calendar.SATURDAY,
    Calendar.SUNDAY,
)

private fun weekdayLabel(day: Int): String = when (day) {
    Calendar.MONDAY -> weekdayName("一", "Mon")
    Calendar.TUESDAY -> weekdayName("二", "Tue")
    Calendar.WEDNESDAY -> weekdayName("三", "Wed")
    Calendar.THURSDAY -> weekdayName("四", "Thu")
    Calendar.FRIDAY -> weekdayName("五", "Fri")
    Calendar.SATURDAY -> weekdayName("六", "Sat")
    else -> weekdayName("日", "Sun")
}

private fun weekdayName(zh: String, en: String): String = VaporI18n.t(zh, en)

/** 日期格式按界面语言选择：英文用 Locale.US 的英文月份缩写，中文保持「M月d日」。 */
private fun plannedDateFormat(enPattern: String, zhPattern: String): SimpleDateFormat =
    if (VaporI18n.isEnglish()) SimpleDateFormat(enPattern, Locale.US)
    else SimpleDateFormat(zhPattern, Locale.getDefault())

internal fun plannedTimeLabel(hour: Int, minute: Int): String = String.format(Locale.US, "%02d:%02d", hour, minute)

internal fun plannedNextRun(task: PlannedTask, now: Long = System.currentTimeMillis()): Long? {
    if (task.repeat == PlannedRepeat.ONCE) return task.onceAt?.takeIf { it > now }
    val cal = Calendar.getInstance()
    cal.timeInMillis = now
    for (offset in 0..8) {
        val candidate = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, offset)
            set(Calendar.HOUR_OF_DAY, task.hour)
            set(Calendar.MINUTE, task.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (candidate.timeInMillis <= now) continue
        val dayOk = when (task.repeat) {
            PlannedRepeat.DAILY -> true
            PlannedRepeat.WEEKDAYS -> candidate.get(Calendar.DAY_OF_WEEK) in Calendar.MONDAY..Calendar.FRIDAY
            PlannedRepeat.WEEKLY -> {
                val days = task.weekdays.ifEmpty { setOf(cal.get(Calendar.DAY_OF_WEEK)) }
                candidate.get(Calendar.DAY_OF_WEEK) in days
            }
            PlannedRepeat.ONCE -> false
        }
        if (dayOk) return candidate.timeInMillis
    }
    return null
}

internal fun plannedScheduleLabel(task: PlannedTask): String {
    val time = plannedTimeLabel(task.hour, task.minute)
    if (VaporI18n.isEnglish()) {
        return when (task.repeat) {
            PlannedRepeat.DAILY -> "Daily $time"
            PlannedRepeat.WEEKDAYS -> "Weekdays $time"
            PlannedRepeat.WEEKLY -> {
                val days = WeekdayOrder.filter { it in task.weekdays }
                if (days.isEmpty()) "Weekly $time" else "Weekly ${days.joinToString(", ") { weekdayLabel(it) }} $time"
            }
            PlannedRepeat.ONCE -> task.onceAt?.let { "${plannedDateFormat("MMM d", "M月d日").format(Date(it))} $time" } ?: time
        }
    }
    return when (task.repeat) {
        PlannedRepeat.DAILY -> "每天 $time"
        PlannedRepeat.WEEKDAYS -> "工作日 $time"
        PlannedRepeat.WEEKLY -> {
            val days = WeekdayOrder.filter { it in task.weekdays }
            if (days.isEmpty()) "每周 $time" else "每周${days.joinToString("、") { weekdayLabel(it) }} $time"
        }
        PlannedRepeat.ONCE -> task.onceAt?.let { "${SimpleDateFormat("M月d日", Locale.getDefault()).format(Date(it))} $time" } ?: time
    }
}

private fun plannedNextRunLabel(task: PlannedTask, now: Long = System.currentTimeMillis()): String {
    if (!task.enabled) return "已暂停"
    if (task.repeat == PlannedRepeat.ONCE && (task.onceAt ?: 0L) <= now) return "已结束"
    val next = plannedNextRun(task, now) ?: return "已结束"
    val today = Calendar.getInstance().apply { timeInMillis = now }
    val target = Calendar.getInstance().apply { timeInMillis = next }
    val dayDiff = daysBetween(today, target)
    val time = plannedTimeLabel(task.hour, task.minute)
    if (VaporI18n.isEnglish()) {
        val dayText = when {
            dayDiff == 0L -> "Today"
            dayDiff == 1L -> "Tomorrow"
            dayDiff == 2L -> "In 2 days"
            dayDiff in 3L..6L -> when (target.get(Calendar.DAY_OF_WEEK)) {
                Calendar.MONDAY -> "Mon"
                Calendar.TUESDAY -> "Tue"
                Calendar.WEDNESDAY -> "Wed"
                Calendar.THURSDAY -> "Thu"
                Calendar.FRIDAY -> "Fri"
                Calendar.SATURDAY -> "Sat"
                else -> "Sun"
            }
            else -> plannedDateFormat("MMM d", "M月d日").format(Date(next))
        }
        return "$dayText $time"
    }
    val dayText = when {
        dayDiff == 0L -> "今天"
        dayDiff == 1L -> "明天"
        dayDiff == 2L -> "后天"
        dayDiff in 3L..6L -> when (target.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> "周一"
            Calendar.TUESDAY -> "周二"
            Calendar.WEDNESDAY -> "周三"
            Calendar.THURSDAY -> "周四"
            Calendar.FRIDAY -> "周五"
            Calendar.SATURDAY -> "周六"
            else -> "周日"
        }
        else -> SimpleDateFormat("M月d日", Locale.getDefault()).format(Date(next))
    }
    return "$dayText $time"
}

private fun daysBetween(from: Calendar, to: Calendar): Long {
    val a = Calendar.getInstance().apply {
        timeInMillis = from.timeInMillis
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    val b = Calendar.getInstance().apply {
        timeInMillis = to.timeInMillis
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    return ((b.timeInMillis - a.timeInMillis) / 86_400_000L).coerceAtLeast(0L)
}

private fun startOfDay(millis: Long): Long = Calendar.getInstance().apply {
    timeInMillis = millis
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** 上次执行记录对应的展示时刻：运行中看开始时间，已结束看结束时间（旧数据缺失时退回开始时间）。 */
private fun plannedRunTime(run: PlannedTaskRun): Long =
    if (run.status == PlannedTaskRunStatus.RUNNING) run.startedAtMs
    else run.finishedAtMs.takeIf { it > 0L } ?: run.startedAtMs

private fun plannedRunStamp(run: PlannedTaskRun): String =
    plannedDateFormat("MMM d HH:mm", "M月d日 HH:mm").format(Date(plannedRunTime(run)))

/** 计划任务行上的「上次执行」摘要文案。 */
internal fun plannedRunLabel(run: PlannedTaskRun): String {
    val time = plannedRunStamp(run)
    if (VaporI18n.isEnglish()) {
        return when (run.status) {
            PlannedTaskRunStatus.RUNNING -> "Last run · Running (started $time)"
            PlannedTaskRunStatus.SUCCESS -> "Last run $time · Completed" +
                run.preview.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
            PlannedTaskRunStatus.FAILED -> "Last run $time · Failed" +
                run.error.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
        }
    }
    return when (run.status) {
        PlannedTaskRunStatus.RUNNING -> "上次执行 · 正在执行（$time 开始）"
        PlannedTaskRunStatus.SUCCESS -> "上次执行 $time · 已完成" +
            run.preview.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
        PlannedTaskRunStatus.FAILED -> "上次执行 $time · 失败" +
            run.error.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
    }
}

private fun plannedRunHeadline(run: PlannedTaskRun): String {
    val time = plannedRunStamp(run)
    if (VaporI18n.isEnglish()) {
        return when (run.status) {
            PlannedTaskRunStatus.RUNNING -> "Running · started $time"
            PlannedTaskRunStatus.SUCCESS -> "Completed · $time"
            PlannedTaskRunStatus.FAILED -> "Failed · $time"
        }
    }
    return when (run.status) {
        PlannedTaskRunStatus.RUNNING -> "正在执行 · $time 开始"
        PlannedTaskRunStatus.SUCCESS -> "已完成 · $time"
        PlannedTaskRunStatus.FAILED -> "执行失败 · $time"
    }
}

// ====================== 页面 ======================

@Composable
fun PlannedTasksPage(
    onBack: () -> Unit,
    embedded: Boolean = false,
    /** 打开某条计划任务的结果会话（到点执行时自动新建的那条对话）。 */
    onOpenConversation: (String) -> Unit = {},
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        PlannedTaskStore.ensure(context)
        PlannedTaskRunStore.ensure(context)
    }
    val tasks = PlannedTaskStore.tasks
    val runs = PlannedTaskRunStore.runs
    // 系统没给精确闹钟权限时只能走非精确闹钟（可能延迟几分钟、且系统不允许后台起保活服务），在页面顶部明确提示并提供直达开关。
    var exactAlarmAllowed by remember { mutableStateOf(PlannedTaskScheduler.canScheduleExact(context)) }
    // 没进「忽略电池优化」白名单时，息屏 Doze 会掐断后台网络，任务到点也跑不完，同样给出提示。
    var batteryUnrestricted by remember { mutableStateOf(PlannedTaskScheduler.isBatteryUnrestricted(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                exactAlarmAllowed = PlannedTaskScheduler.canScheduleExact(context)
                batteryUnrestricted = PlannedTaskScheduler.isBatteryUnrestricted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var editorSeed by remember { mutableStateOf<PlannedTask?>(null) }
    var deleteTarget by remember { mutableStateOf<PlannedTask?>(null) }

    fun blankTask(): PlannedTask = PlannedTask(
        id = "",
        title = "",
        prompt = "",
        repeat = PlannedRepeat.DAILY,
        hour = 8,
        minute = 0,
        enabled = true,
    )

    fun seedFromPreset(preset: PlannedTaskPreset): PlannedTask = blankTask().copy(
        title = preset.title,
        prompt = preset.prompt,
        repeat = preset.repeat,
        hour = preset.hour,
        minute = preset.minute,
        weekdays = preset.weekdays,
    )

    BackHandler(enabled = LocalHomeTabActive.current) {
        when {
            editorSeed != null -> editorSeed = null
            deleteTarget != null -> deleteTarget = null
            else -> onBack()
        }
    }

    val now = System.currentTimeMillis()
    var query by rememberSaveable { mutableStateOf("") }
    val needle = query.trim()
    fun PlannedTask.matchesSearch(q: String): Boolean =
        title.contains(q, ignoreCase = true) || prompt.contains(q, ignoreCase = true)
    val enabledTasks = tasks.filter { it.enabled }.sortedBy { plannedNextRun(it, now) ?: Long.MAX_VALUE }
    val pausedTasks = tasks.filterNot { it.enabled }
    val matchedTasks = if (needle.isEmpty()) {
        emptyList()
    } else {
        enabledTasks.filter { it.matchesSearch(needle) } + pausedTasks.filter { it.matchesSearch(needle) }
    }

    VaporLazyPage(
        title = "计划任务",
        onBack = if (embedded) null else onBack,
        largeTitle = !embedded,
        contentPadding = if (embedded) PaddingValues(horizontal = 20.dp) else vaporSettingsContentPadding(largeTitle = true),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        embedded = embedded,
        showToTop = true,
    ) {
        item(key = "tasks-search") {
            VaultSearchRow(
                query = query,
                onQueryChange = { query = it },
                placeholder = "搜索计划任务",
            ) {
                VaporIconButton(
                    icon = VaporIcons.Add,
                    contentDescription = "新建计划任务",
                    onClick = { editorSeed = blankTask() },
                )
            }
        }
        if (tasks.isEmpty()) {
            // 空态：第一个分组标题和「闪记」页签同高，下面直接是从模板开始的模板卡。
            item(key = "tasks-preset-title") {
                VaporGroupTitle(
                    title = "从模板开始",
                    aside = "${PlannedTaskPresets.size} 个",
                    ghost = Icons.Outlined.Schedule,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            item(key = "tasks-empty-hint") {
                VaporText(
                    text = "还没有计划任务。点右上角 ＋ 新建，或选一个模板开始：",
                    modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 8.dp),
                    style = VaporType.Caption.copy(lineHeight = 18.sp),
                    color = VaporColors.TextTertiary,
                )
            }
            items(PlannedTaskPresets.size, key = { index -> "preset-$index" }) { index ->
                val preset = PlannedTaskPresets[index]
                PlannedTaskPresetCard(preset = preset, onClick = { editorSeed = seedFromPreset(preset) })
            }
        } else {
            if (!exactAlarmAllowed) {
                item(key = "tasks-exact-alarm-warning") {
                    VaporInlineNotice(
                        text = "系统未允许 Vapor 使用精确闹钟，后台到点可能不会执行或延迟几分钟。",
                        tone = InlineNoticeTone.Warning,
                        actionLabel = "去开启",
                        onAction = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                                            .setData(Uri.parse("package:${context.packageName}"))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            }
                        },
                        dismissLabel = null,
                        modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                    )
                }
            }
            if (!batteryUnrestricted) {
                item(key = "tasks-battery-warning") {
                    VaporInlineNotice(
                        text = "Vapor 未加入电池优化白名单，锁屏或长时间在后台时系统可能暂停计划任务。",
                        tone = InlineNoticeTone.Warning,
                        actionLabel = "去设置",
                        onAction = { PlannedTaskScheduler.requestIgnoreBatteryOptimizations(context) },
                        dismissLabel = null,
                        modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                    )
                }
            }
            if (needle.isNotEmpty()) {
                item(key = "tasks-search-title") {
                    VaporGroupTitle(
                        title = "搜索结果",
                        aside = "${matchedTasks.size} / ${tasks.size} 个",
                        ghost = Icons.Outlined.Schedule,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (matchedTasks.isEmpty()) {
                    item(key = "tasks-no-match") {
                        VaporEmptyState(
                            title = "没有匹配「$needle」的计划任务",
                            subtitle = "换个关键词试试",
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                } else {
                    items(matchedTasks.size, key = { index -> "match-" + matchedTasks[index].id }) { index ->
                        val task = matchedTasks[index]
                        PlannedTaskRow(
                            task = task,
                            now = now,
                            run = runs[task.id],
                            onOpenConversation = onOpenConversation,
                            onToggle = { PlannedTaskStore.setEnabled(task.id, it) },
                            onClick = { editorSeed = task },
                        )
                    }
                }
            } else {
                if (enabledTasks.isNotEmpty()) {
                    item(key = "tasks-enabled-title") {
                        VaporGroupTitle(
                            title = "已启用",
                            aside = "${enabledTasks.size} 个",
                            ghost = Icons.Outlined.Schedule,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    items(enabledTasks.size, key = { index -> "enabled-" + enabledTasks[index].id }) { index ->
                        val task = enabledTasks[index]
                        PlannedTaskRow(
                            task = task,
                            now = now,
                            run = runs[task.id],
                            onOpenConversation = onOpenConversation,
                            onToggle = { PlannedTaskStore.setEnabled(task.id, it) },
                            onClick = { editorSeed = task },
                        )
                    }
                }
                if (pausedTasks.isNotEmpty()) {
                    item(key = "tasks-paused-title") {
                        VaporGroupTitle(
                            title = "已暂停",
                            aside = "${pausedTasks.size} 个",
                            ghost = VaporGhostIcons.History,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    items(pausedTasks.size, key = { index -> "paused-" + pausedTasks[index].id }) { index ->
                        val task = pausedTasks[index]
                        PlannedTaskRow(
                            task = task,
                            now = now,
                            run = runs[task.id],
                            onOpenConversation = onOpenConversation,
                            onToggle = { PlannedTaskStore.setEnabled(task.id, it) },
                            onClick = { editorSeed = task },
                        )
                    }
                }
            }
        }
    }

    editorSeed?.let { seed ->
        val editingRun = runs[seed.id]
        PlannedTaskEditorSheet(
            initial = seed,
            run = editingRun,
            onOpenRun = editingRun?.conversationId?.takeIf { it.isNotBlank() }?.let { convId ->
                {
                    editorSeed = null
                    onOpenConversation(convId)
                }
            },
            onDismiss = { editorSeed = null },
            onSave = { task ->
                if (seed.id.isBlank()) PlannedTaskStore.add(task) else PlannedTaskStore.update(task)
                editorSeed = null
            },
            onDelete = if (seed.id.isNotBlank()) {
                { deleteTarget = seed; editorSeed = null }
            } else {
                null
            },
        )
    }

    deleteTarget?.let { target ->
        studio.unl.vapor.ui.components.VaporConfirmDialog(
            title = "删除计划任务",
            message = "将删除「${target.title}」，无法恢复。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                PlannedTaskStore.delete(target.id)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null },
        )
    }
}

/** 计划任务状态/节奏胶囊：启用时显示日程节奏（主色），暂停/过期显示灰胶囊。 */
@Composable
private fun PlannedTaskStateBadge(task: PlannedTask, expiredOnce: Boolean) {
    val active = task.enabled && !expiredOnce
    Box(
        modifier = Modifier
            .clip(VaporCorners.Pill)
            .background(if (active) VaporColors.PrimaryTint else VaporColors.SurfaceContainer)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        VaporText(
            text = when {
                expiredOnce -> "已过期"
                !task.enabled -> "已暂停"
                else -> plannedScheduleLabel(task)
            },
            style = VaporType.Caption,
            color = if (active) VaporColors.Primary else VaporColors.TextTertiary,
            maxLines = 1,
        )
    }
}

/** 模板卡片：和闪记卡片同款——56dp 主色图标块 + 标题 + 节奏与内容摘要 + 箭头。 */
@Composable
private fun PlannedTaskPresetCard(preset: PlannedTaskPreset, onClick: () -> Unit) {
    VaporItem(
        modifier = Modifier.padding(bottom = 6.dp),
        onClick = onClick,
        twoLine = true,
        backgroundColor = VaporColors.Surface1,
    ) {
        val itemColors = colors
        Box(
            modifier = Modifier.size(56.dp).clip(VaporCorners.Soft).background(VaporColors.PrimaryTint),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Schedule,
                contentDescription = null,
                modifier = Modifier.size(26.dp),
                tint = VaporColors.Primary,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            VaporText(
                text = preset.title,
                style = VaporType.ItemHeadline,
                color = itemColors.content,
                maxLines = 1,
            )
            VaporText(
                text = "${preset.repeat.label} ${plannedTimeLabel(preset.hour, preset.minute)} · ${preset.prompt}",
                style = VaporType.Caption,
                color = itemColors.supporting,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        VaporChevron(color = itemColors.trailing)
    }
}

@Composable
private fun PlannedTaskRow(
    task: PlannedTask,
    now: Long,
    run: PlannedTaskRun?,
    onOpenConversation: (String) -> Unit,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val expiredOnce = task.repeat == PlannedRepeat.ONCE && (task.onceAt ?: 0L) <= now
    val active = task.enabled && !expiredOnce
    VaporItem(
        modifier = Modifier.padding(bottom = 6.dp),
        onClick = onClick,
        twoLine = true,
        backgroundColor = VaporColors.Surface1,
    ) {
        val itemColors = colors
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(VaporCorners.Soft)
                .background(if (active) VaporColors.PrimaryTint else VaporColors.SurfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.Schedule,
                contentDescription = null,
                modifier = Modifier.size(26.dp),
                tint = if (active) VaporColors.Primary else VaporColors.OnSurfaceVariant,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporText(
                    text = task.title,
                    modifier = Modifier.weight(1f),
                    style = VaporType.ItemHeadline,
                    color = if (active) itemColors.content else itemColors.content.copy(alpha = 0.62f),
                    maxLines = 1,
                )
                PlannedTaskStateBadge(task = task, expiredOnce = expiredOnce)
            }
            if (task.prompt.isNotBlank()) {
                VaporText(
                    text = task.prompt,
                    style = VaporType.Caption,
                    color = itemColors.supporting,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val meta = when {
                expiredOnce -> "计划 ${plannedScheduleLabel(task)} · 已结束"
                !task.enabled -> "计划 ${plannedScheduleLabel(task)}"
                else -> "下次执行 ${plannedNextRunLabel(task, now)}"
            }
            VaporText(
                text = meta,
                style = VaporType.Caption,
                color = if (expiredOnce) VaporColors.TextTertiary else itemColors.supporting,
                maxLines = 1,
            )
            if (run != null) {
                val runColor = when (run.status) {
                    PlannedTaskRunStatus.RUNNING -> VaporColors.Primary
                    PlannedTaskRunStatus.FAILED -> VaporColors.Error
                    PlannedTaskRunStatus.SUCCESS -> itemColors.supporting
                }
                val runClickable = run.conversationId.isNotBlank()
                VaporText(
                    text = plannedRunLabel(run),
                    modifier = if (runClickable) {
                        Modifier.vaporClickable(
                            rememberVaporInteractionSource(),
                            onClick = { onOpenConversation(run.conversationId) },
                        )
                    } else {
                        Modifier
                    },
                    style = VaporType.Caption,
                    color = runColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        VaporSwitch(
            checked = task.enabled,
            onCheckedChange = onToggle,
            enabled = !expiredOnce,
        )
    }
}

// ====================== 新建 / 编辑弹层 ======================

@Composable
private fun PlannedTaskEditorSheet(
    initial: PlannedTask,
    run: PlannedTaskRun?,
    onOpenRun: (() -> Unit)?,
    onDismiss: () -> Unit,
    onSave: (PlannedTask) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val context = LocalContext.current
    val editing = initial.id.isNotBlank()
    var title by remember(initial.id) { mutableStateOf(initial.title) }
    var prompt by remember(initial.id) { mutableStateOf(initial.prompt) }
    var repeat by remember(initial.id) { mutableStateOf(initial.repeat) }
    var hour by remember(initial.id) { mutableIntStateOf(initial.hour) }
    var minute by remember(initial.id) { mutableIntStateOf(initial.minute) }
    var weekdays by remember(initial.id) { mutableStateOf(initial.weekdays) }
    var onceDate by remember(initial.id) {
        mutableStateOf(startOfDay(initial.onceAt ?: System.currentTimeMillis()))
    }
    var error by remember(initial.id) { mutableStateOf<String?>(null) }

    val calendarNow = Calendar.getInstance()

    fun selectRepeat(next: PlannedRepeat) {
        repeat = next
        error = null
        when (next) {
            PlannedRepeat.WEEKLY -> if (weekdays.isEmpty()) {
                weekdays = setOf(Calendar.getInstance().get(Calendar.DAY_OF_WEEK))
            }
            PlannedRepeat.ONCE -> if ((initial.onceAt ?: 0L) <= 0L) {
                val todayCandidate = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, hour)
                    set(Calendar.MINUTE, minute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val base = if (todayCandidate.timeInMillis <= System.currentTimeMillis()) {
                    todayCandidate.timeInMillis + 86_400_000L
                } else {
                    todayCandidate.timeInMillis
                }
                onceDate = startOfDay(base)
            }
            else -> Unit
        }
    }

    // 原生时间/日期选择器跟随应用当前深浅主题（Activity 本体是固定深色框架主题）。
    fun dialogThemeContext(): ContextThemeWrapper = ContextThemeWrapper(
        context,
        if (VaporColors.isLight) android.R.style.Theme_Material_Light_Dialog_Alert
        else android.R.style.Theme_Material_Dialog_Alert,
    )

    fun pickTime() {
        TimePickerDialog(
            dialogThemeContext(),
            { _, h, m ->
                hour = h
                minute = m
            },
            hour,
            minute,
            true,
        ).show()
    }

    fun pickDate() {
        val cal = Calendar.getInstance().apply { timeInMillis = onceDate }
        DatePickerDialog(
            dialogThemeContext(),
            { _, y, m, d ->
                onceDate = Calendar.getInstance().apply {
                    set(y, m, d, 0, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH),
        ).show()
    }

    fun save() {
        val cleanTitle = title.trim()
        val cleanPrompt = prompt.trim()
        val onceAt = if (repeat == PlannedRepeat.ONCE) {
            Calendar.getInstance().apply {
                timeInMillis = onceDate
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        } else {
            null
        }
        error = when {
            cleanTitle.isEmpty() -> "请先填写任务名称"
            cleanPrompt.isEmpty() -> "请填写到点后要执行的内容"
            repeat == PlannedRepeat.WEEKLY && weekdays.isEmpty() -> "每周至少选择一天"
            onceAt != null && onceAt <= System.currentTimeMillis() -> "仅一次的时间需要晚于现在"
            else -> null
        }
        if (error != null) return
        val task = initial.copy(
            id = initial.id.ifBlank { UUID.randomUUID().toString() },
            title = cleanTitle.take(40),
            prompt = cleanPrompt.take(600),
            repeat = repeat,
            hour = hour,
            minute = minute,
            weekdays = if (repeat == PlannedRepeat.WEEKLY) weekdays else emptySet(),
            onceAt = onceAt,
            enabled = if (initial.id.isBlank()) true else initial.enabled,
            createdAt = initial.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
        )
        onSave(task)
    }

    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(
            title = if (editing) "编辑计划任务" else "新建计划任务",
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PlannedFieldLabel("名称")
            VaporTextField(
                value = title,
                onValueChange = { title = it.take(40); error = null },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "例如：每日早报",
                singleLine = true,
            )

            PlannedFieldLabel("任务内容", modifier = Modifier.padding(top = 4.dp))
            VaporTextField(
                value = prompt,
                onValueChange = { prompt = it.take(600); error = null },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "例如：汇总今天的日程，列出三件优先事项",
                singleLine = false,
                minLines = 3,
                maxLines = 5,
            )

            PlannedFieldLabel("重复", modifier = Modifier.padding(top = 4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PlannedRepeat.entries.forEach { option ->
                    VaporChip(
                        text = option.label,
                        selected = repeat == option,
                        onClick = { selectRepeat(option) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (repeat == PlannedRepeat.WEEKLY) {
                PlannedFieldLabel("选择星期", modifier = Modifier.padding(top = 2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WeekdayOrder.forEach { day ->
                        val selected = day in weekdays
                        VaporChip(
                            text = weekdayLabel(day),
                            selected = selected,
                            onClick = {
                                weekdays = if (selected) weekdays - day else weekdays + day
                                error = null
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            if (repeat == PlannedRepeat.ONCE) {
                PlannedFieldLabel("执行日期", modifier = Modifier.padding(top = 2.dp))
                PlannedPickerRow(
                    value = plannedDateFormat("MMM d, yyyy", "yyyy年M月d日").format(Date(onceDate)),
                    hint = when (daysBetween(calendarNow, Calendar.getInstance().apply { timeInMillis = onceDate })) {
                        0L -> "今天"
                        1L -> "明天"
                        2L -> "后天"
                        else -> ""
                    },
                    onClick = { pickDate() },
                )
            }

            PlannedFieldLabel("执行时间", modifier = Modifier.padding(top = 2.dp))
            PlannedPickerRow(
                value = plannedTimeLabel(hour, minute),
                hint = when (repeat) {
                    PlannedRepeat.DAILY -> "每天在这个时间执行"
                    PlannedRepeat.WEEKDAYS -> "周一至周五执行"
                    PlannedRepeat.WEEKLY -> "所选星期执行"
                    PlannedRepeat.ONCE -> "只执行一次"
                },
                onClick = { pickTime() },
            )

            if (run != null) {
                PlannedFieldLabel("上次执行", modifier = Modifier.padding(top = 4.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.GlassSurfaceSoft)
                        .border(1.dp, VaporColors.GlassBorder, VaporCorners.Soft)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    VaporText(
                        text = plannedRunHeadline(run),
                        style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                        color = when (run.status) {
                            PlannedTaskRunStatus.RUNNING -> VaporColors.Primary
                            PlannedTaskRunStatus.FAILED -> VaporColors.Error
                            PlannedTaskRunStatus.SUCCESS -> VaporColors.OnSurface
                        },
                    )
                    val detail = when (run.status) {
                        PlannedTaskRunStatus.RUNNING -> "正在后台执行，完成后结果显示在这里。"
                        PlannedTaskRunStatus.SUCCESS -> run.preview.ifBlank { "已完成，没有返回内容。" }
                        PlannedTaskRunStatus.FAILED -> run.error.ifBlank { "任务没有正常完成" }
                    }
                    VaporText(
                        text = detail,
                        style = VaporType.Caption,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (run.conversationId.isNotBlank() && onOpenRun != null) {
                        VaporTextButton(
                            text = "查看结果会话",
                            onClick = onOpenRun,
                            modifier = Modifier.align(Alignment.End),
                        )
                    }
                }
            }

            error?.let { message ->
                VaporText(
                    text = message,
                    modifier = Modifier.padding(top = 2.dp),
                    style = VaporType.Caption,
                    color = VaporColors.Error,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    style = VaporButtonStyle.Ghost,
                )
                VaporButton(
                    text = if (editing) "保存修改" else "创建任务",
                    onClick = { save() },
                    modifier = Modifier.weight(1f),
                )
            }
            if (onDelete != null) {
                VaporTextButton(
                    text = "删除这个任务",
                    onClick = onDelete,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 2.dp),
                    isDanger = true,
                )
            }
        }
    }
}

@Composable
private fun PlannedFieldLabel(text: String, modifier: Modifier = Modifier) {
    VaporText(
        text = text,
        modifier = modifier.padding(start = 2.dp),
        style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
        color = VaporColors.OnSurfaceVariant,
    )
}

@Composable
private fun PlannedPickerRow(
    value: String,
    hint: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.GlassSurfaceSoft)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Soft)
            .vaporClickable(rememberVaporInteractionSource(), onClick = onClick)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            VaporText(text = value, style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium), color = VaporColors.OnSurface)
            if (hint.isNotBlank()) {
                VaporText(text = hint, style = VaporType.Caption, color = VaporColors.TextTertiary)
            }
        }
        VaporTextButton(text = "修改", onClick = onClick)
    }
}