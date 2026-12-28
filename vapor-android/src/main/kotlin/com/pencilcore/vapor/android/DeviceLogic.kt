// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import java.util.Locale
import kotlin.math.round

/** 不依赖 Android 的纯逻辑，便于 JVM 单测。 */
object DeviceLogic {
    val shellWhitelist: Set<String> = setOf("date", "uptime", "getprop", "df", "uname", "id")

    /** 定时器时长上限：99:59:59（与系统时钟应用的定时器上限一致）。 */
    const val MAX_TIMER_SECONDS: Long = 359_999L

    private val timerToken = Regex(
        """([0-9]+(?:\.[0-9]+)?|[零一二两三四五六七八九十]+)(hours|hour|hrs|hr|h|minutes|minute|mins|min|m|seconds|second|secs|sec|s)""",
    )

    /**
     * 解析定时器时长并换算为秒。minutes / seconds 任给一个时直接相加；
     * 否则解析 duration 文本：纯数字（按秒）、"10m"、"90s"、"1h30m"、"10分钟"、"1小时30分"、
     * "十分钟"、"半小时"、"mm:ss" / "hh:mm:ss"。非法、为 0 或超出 [MAX_TIMER_SECONDS] 返回 null。
     */
    fun parseTimerSeconds(duration: String?, minutes: Double?, seconds: Double?): Long? {
        var total: Double? = null
        if (minutes != null) {
            if (minutes.isNaN() || minutes.isInfinite() || minutes < 0) return null
            total = minutes * 60
        }
        if (seconds != null) {
            if (seconds.isNaN() || seconds.isInfinite() || seconds < 0) return null
            total = (total ?: 0.0) + seconds
        }
        val value = total ?: parseDurationText(duration)?.toDouble() ?: return null
        return round(value).toLong().takeIf { it in 1..MAX_TIMER_SECONDS }
    }

    /** 解析时长文本为秒数；无法识别返回 null（上限由 [parseTimerSeconds] 校验）。 */
    fun parseDurationText(raw: String?): Long? {
        val text = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (text.isEmpty()) return null
        val base = text.replace(Regex("\\s+"), "").replace("个", "")
        when (base) {
            "半小时" -> return 1_800
            "半分钟", "半秒钟" -> return 30
        }
        // mm:ss 或 hh:mm:ss
        val colon = Regex("""^(\d{1,3}):(\d{1,2})(?::(\d{1,2}))?$""").matchEntire(base)
        if (colon != null) {
            val first = colon.groupValues[1].toLongOrNull() ?: return null
            val second = colon.groupValues[2].toLongOrNull() ?: return null
            val third = colon.groupValues[3].takeIf { it.isNotEmpty() }?.toLongOrNull()
            return if (third == null) {
                if (second !in 0..59) null else first * 60 + second
            } else {
                if (second !in 0..59 || third !in 0..59) null else first * 3600 + second * 60 + third
            }
        }
        // 纯数字：按秒
        if (Regex("""^[0-9]+(?:\.[0-9]+)?$""").matches(base)) {
            val value = base.toDoubleOrNull() ?: return null
            return if (value > 0) round(value).toLong() else null
        }
        parseChineseNumber(base)?.let { return it.takeIf { v -> v > 0 } }
        // 带单位的时长：统一单位后缀后逐段累加，要求整串被完整匹配
        val normalized = base
            .replace("小时", "h").replace("钟头", "h").replace("时", "h")
            .replace("分钟", "m").replace("分", "m")
            .replace("秒钟", "s").replace("秒", "s")
        var index = 0
        var total = 0.0
        for (match in timerToken.findAll(normalized)) {
            if (match.range.first != index) return null
            val amount = match.groupValues[1].let { token ->
                if (token.first().isDigit()) token.toDoubleOrNull() else parseChineseNumber(token)?.toDouble()
            } ?: return null
            val multiplier = when {
                match.groupValues[2].startsWith("h") -> 3600.0
                match.groupValues[2].startsWith("m") -> 60.0
                else -> 1.0
            }
            total += amount * multiplier
            index = match.range.last + 1
        }
        if (index == 0 || index != normalized.length) return null
        return round(total).toLong().takeIf { it > 0 }
    }

    /** 解析 0–99 的简单中文数字（十、十五、二十、二十五、两…）；无法识别返回 null。 */
    private fun parseChineseNumber(text: String): Long? {
        if (text.isEmpty()) return null
        val digits = mapOf(
            '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        var result = 0L
        var current = 0L
        var seen = false
        for (ch in text) {
            when {
                ch in digits -> {
                    current = digits.getValue(ch).toLong()
                    seen = true
                }
                ch == '十' -> {
                    result += (if (current == 0L) 1L else current) * 10
                    current = 0
                    seen = true
                }
                else -> return null
            }
        }
        if (!seen) return null
        return result + current
    }

    private val shellMetacharacters = Regex("""[;&|`$><\\\n\r]""")
    private val shellToken = Regex("""^[A-Za-z0-9._:/=+-]+$""")

    /** 校验只读 shell 命令；合法返回 null，否则返回给模型的错误说明。 */
    fun validateShellCommand(command: String): String? {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return "命令不能为空"
        if (shellMetacharacters.containsMatchIn(trimmed)) {
            return "命令包含不允许的字符：只支持白名单内的单条只读命令，不支持管道、重定向或串联"
        }
        val tokens = trimmed.split(Regex("\\s+"))
        val head = tokens.first()
        if (head !in shellWhitelist) {
            return "命令 \"$head\" 不在白名单中。允许：${shellWhitelist.sorted().joinToString(", ")}"
        }
        if (tokens.any { !shellToken.matches(it) }) return "参数包含不允许的字符"
        if (tokens.drop(1).any { it.contains("..") }) return "参数不能包含 .."
        return null
    }

    /** 只允许 http / https 且带主机名的链接。 */
    fun isWebUrl(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty()) return false
        val uri = runCatching { java.net.URI(text) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    fun truncate(text: String, maxChars: Int): String =
        if (text.length <= maxChars) text else text.take(maxChars) + "\n…（已截断，原文共 ${text.length} 字符）"

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = "B"
        for (next in units) {
            if (value < 1024) break
            value /= 1024
            unit = next
        }
        return String.format(Locale.ROOT, "%.2f %s", value, unit)
    }

    /** 秒数转「x天x小时x分」；不足一分钟显示秒。 */
    fun formatDuration(seconds: Long): String {
        if (seconds < 0) return "0 秒"
        if (seconds < 60) return "$seconds 秒"
        val days = seconds / 86_400
        val hours = (seconds % 86_400) / 3600
        val minutes = (seconds % 3600) / 60
        return buildString {
            if (days > 0) append("${days} 天 ")
            if (hours > 0 || days > 0) append("${hours} 小时 ")
            if (minutes > 0 || hours > 0 || days > 0) append("${minutes} 分")
        }.trim()
    }

    /** 字节/秒的速率展示。 */
    fun formatSpeed(bytesPerSecond: Double): String {
        if (bytesPerSecond.isNaN() || bytesPerSecond < 0) return "0 B/s"
        return formatBytes(bytesPerSecond.toLong()) + "/s"
    }

    /** 把 0xAARRGGBB 转成 #RRGGBB（忽略透明度）。 */
    fun colorToHex(color: Int): String = String.format(Locale.ROOT, "#%06X", color and 0xFFFFFF)

    /**
     * 把 shell/命令输出里的 ANSI 转义序列（颜色、光标控制）剥掉，保留纯文本。
     */
    fun stripAnsi(text: String): String =
        text.replace(Regex("""\u001B\[[0-?]*[ -/]*[@-~]"""), "")
            .replace(Regex("""\u001B\][^\u0007]*(\u0007|\u001B\\)"""), "")

    /** 解析 `dumpsys` 风格「key=value」行，返回 key -> value 列表（保留顺序）。 */
    fun parseKeyValues(text: String, separator: Char = '='): List<Pair<String, String>> =
        text.lineSequence()
            .mapNotNull { line ->
                val index = line.indexOf(separator)
                if (index <= 0) return@mapNotNull null
                val key = line.substring(0, index).trim()
                val value = line.substring(index + 1).trim()
                if (key.isEmpty() || value.isEmpty()) null else key to value
            }
            .toList()

    /** 根据 cron/日期字符串解析失败返回 null。 */
    fun parseHourMinute(text: String): Pair<Int, Int>? {
        val match = Regex("""^(\d{1,2})[:：](\d{2})$""").find(text.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour to minute
    }

    /** 归一化应用搜索词：小写、去音调/空白/常见分隔符，便于应用名、拼音、包名互相匹配。 */
    fun normalizeAppTerm(text: String): String {
        val decomposed = java.text.Normalizer.normalize(text.trim().lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
        return buildString(decomposed.length) {
            for (ch in decomposed) {
                when {
                    Character.getType(ch) == Character.NON_SPACING_MARK.toInt() -> Unit
                    ch.isWhitespace() || ch == '-' || ch == '_' || ch == '.' || ch == '·' || ch == '•' -> Unit
                    else -> append(ch)
                }
            }
        }
    }

    /**
     * 按关键词搜索并排序可启动应用（入参为 packageName to label），分数越小越靠前：
     * 0 应用名/别名/包名完全一致；1 应用名或别名前缀；2 包名或包名末段前缀；3 应用名或别名包含；4 包名包含。
     * [extraTerms] 是每个包额外的搜索词（全拼、拼音首字母等），与 label 同等对待。
     * 同一档内按应用名字母序、再按包名排序。关键词为空或只有空白时返回空列表——
     * `list_apps` 只做关键词搜索，不提供无参全量列举（要列全部已安装应用请用 list_packages）。
     */
    fun rankApps(
        apps: List<Pair<String, String>>,
        query: String,
        extraTerms: Map<String, List<String>> = emptyMap(),
    ): List<Pair<String, String>> {
        val needle = normalizeAppTerm(query)
        if (needle.isEmpty()) return emptyList()
        return apps.mapNotNull { app ->
            val (pkg, label) = app
            val lowerLabel = normalizeAppTerm(label)
            val lowerPkg = normalizeAppTerm(pkg)
            val lastSegment = normalizeAppTerm(pkg.substringAfterLast('.'))
            val terms = extraTerms[pkg].orEmpty().map { normalizeAppTerm(it) }.filter { it.isNotEmpty() }
            val score = when {
                lowerLabel == needle || lowerPkg == needle || terms.any { it == needle } -> 0
                lowerLabel.startsWith(needle) || terms.any { it.startsWith(needle) } -> 1
                lowerPkg.startsWith(needle) || lastSegment.startsWith(needle) -> 2
                lowerLabel.contains(needle) || terms.any { it.contains(needle) } -> 3
                lowerPkg.contains(needle) -> 4
                else -> return@mapNotNull null
            }
            Triple(score, label.lowercase(Locale.ROOT), app)
        }.sortedWith(
            compareBy<Triple<Int, String, Pair<String, String>>> { it.first }
                .thenBy { it.second }
                .thenBy { it.third.first },
        ).map { it.third }
    }

    // ---------- 通知清除筛选：纯逻辑，供 dismiss_notifications 工具与单测共用 ----------

    /** 清除通知的筛选计划：要么参数不合法，要么给出要清除的与要跳过的（常驻通知）。 */
    sealed class DismissPlan {
        data class Invalid(val message: String) : DismissPlan()
        data class Ready(
            val targets: List<VaporNotification>,
            val skippedOngoing: List<VaporNotification>,
        ) : DismissPlan()
    }

    /**
     * 按 app（应用名/包名模糊匹配）与 contains（标题或正文关键词）筛选要清除的通知。
     * - all=true 时忽略前两个条件，清全部可清除通知；
     * - 三者都没给（或全空）返回 Invalid，不允许空参清空；
     * - 常驻通知（ongoing）一律跳过并单独列出。
     */
    fun planDismiss(
        items: List<VaporNotification>,
        app: String?,
        contains: String?,
        all: Boolean,
    ): DismissPlan {
        val appQuery = app?.trim().orEmpty()
        val keyword = contains?.trim().orEmpty()
        if (!all && appQuery.isEmpty() && keyword.isEmpty()) {
            return DismissPlan.Invalid("需要指定清除范围：app（按应用）/ contains（按关键词）/ all=true（清空全部）至少给一个")
        }
        val matched = items.filter { item ->
            if (all) return@filter true
            val appOk = appQuery.isEmpty() ||
                item.appLabel.contains(appQuery, ignoreCase = true) ||
                item.packageName.contains(appQuery, ignoreCase = true)
            val textOk = keyword.isEmpty() ||
                item.title.contains(keyword, ignoreCase = true) ||
                item.text.contains(keyword, ignoreCase = true)
            appOk && textOk
        }
        return DismissPlan.Ready(
            targets = matched.filter { !it.ongoing },
            skippedOngoing = matched.filter { it.ongoing },
        )
    }

    // ---------- Shell 参数处理 ----------

    private val safeShellArg = Regex("""^[A-Za-z0-9_./:=@%+,-]+$""")

    /** 把任意参数包成单引号 shell 参数；安全字符直接返回。 */
    fun shellQuote(raw: String): String =
        if (raw.isNotEmpty() && safeShellArg.matches(raw)) raw else "'" + raw.replace("'", "'\\''") + "'"

    private val packageNamePattern = Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$""")
    private val permissionPattern = Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$""")

    fun isValidPackageName(raw: String): Boolean = packageNamePattern.matches(raw.trim())

    fun isValidPermissionName(raw: String): Boolean = permissionPattern.matches(raw.trim())

    // ---------- dumpsys 解析 ----------

    private val resumedPattern = Regex("""(?:mResumedActivity|topResumedActivity|ResumedActivity)[^\n]*?([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)/([A-Za-z0-9_.$]+)""")

    /** 从 `dumpsys activity activities` 输出里解析当前前台 Activity（pkg/Activity）；解析不到返回 null。 */
    fun parseForegroundActivity(dumpsys: String): Pair<String, String>? {
        val match = resumedPattern.find(dumpsys) ?: return null
        return match.groupValues[1] to match.groupValues[2]
    }

    /** 把 0-255 的 settings 亮度或百分比等整数解析稳妥：非法返回 null。 */
    fun parseIntInRange(raw: String?, min: Int, max: Int): Int? {
        val n = raw?.trim()?.toIntOrNull() ?: return null
        return n.takeIf { it in min..max }
    }
}