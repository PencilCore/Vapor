// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.CurrencyExchange
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.ui.graphics.vector.ImageVector
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 设置搜索索引条目：设置首页每个可搜索入口一条。
 *
 * 搜索**永远以英文为基准**（[english] + [keywords] 里的英文同义词与相关子项名），
 * 与当前界面语言无关：中文界面可以输入 haptic / dark / 备份 命中，英文 / 日文 / 韩文 / 西文界面
 * 同样能用英文关键词命中。中文原文 [title] 与当前语言译文只作为额外的补充匹配面。
 */
internal data class SettingsSearchEntry(
    /** 搜索命中后的去向；同时它的 camelCase 名字也参与匹配（如 ContextCompaction → compaction）。 */
    val target: SettingsSearchTarget,
    /** 中文原文标题：必须与设置首页对应行的标题一致，渲染时由 VaporText 自动查词典本地化。 */
    val title: String,
    /** 规范英文名：与英文界面标题一致，是搜索的主匹配面。 */
    val english: String,
    /** 所在分组的中文原文（展示为「分组 · 英文名」，也参与低权重匹配）。 */
    val group: String,
    /** 额外检索词：英文同义词、拼写变体、相关子项英文名，可混入中文口语别名。 */
    val keywords: List<String>,
    val icon: ImageVector,
)

/** 设置首页可搜索入口对应的跳转目标。 */
internal enum class SettingsSearchTarget {
    Providers,
    SmallModel,
    Usage,
    ModelRetry,
    Persona,
    Prompt,
    Tools,
    Skills,
    ContextCompaction,
    Subagent,
    Capabilities,
    LinuxSandbox,
    Mcp,
    NetworkCapability,
    Terminal,
    VirtualScreen,
    Privacy,
    Permissions,
    Appearance,
    DisplayText,
    Haptics,
    Notifications,
    FloatingBall,
    Language,
    DisplayCurrency,
    Voice,
    LogoToy,
    SystemHelper,
    Performance,
    Storage,
    ProgramLog,
    Version,
}

/** 一次搜索命中的条目与得分（得分越高排越前）。 */
internal data class SettingsSearchHit(
    val entry: SettingsSearchEntry,
    val score: Int,
)

private const val GROUP_MODEL = "模型"
private const val GROUP_CAPABILITIES = "能力"
private const val GROUP_SECURITY = "安全"
private const val GROUP_INTERACTION = "交互"
private const val GROUP_STORAGE_ABOUT = "存储与关于"

/**
 * 设置首页的搜索索引（顺序与设置首页从上到下的顺序一致，用作同分时的稳定排序）。
 * 关键字尽量覆盖子页里的高频设置项：例如搜 dark / 深色 → 外观与主题，搜 font / 字体 → 显示与文字。
 */
internal fun settingsSearchEntries(includeVirtualScreen: Boolean = true): List<SettingsSearchEntry> {
    val entries = listOf(
        SettingsSearchEntry(
            target = SettingsSearchTarget.Providers,
            title = "提供商",
            english = "Providers",
            group = GROUP_MODEL,
            keywords = listOf(
                "provider", "providers", "model", "model service", "api", "api key", "api keys", "base url", "endpoint",
                "openai", "anthropic", "gemini", "ollama", "custom provider", "protocol", "models", "token",
                "服务商", "接口", "模型", "密钥",
            ),
            icon = Icons.Outlined.SmartToy,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.SmallModel,
            title = "替补模型",
            english = "Backup model",
            group = GROUP_MODEL,
            keywords = listOf(
                "small model", "backup model", "substitute model", "fallback model", "title", "auto title",
                "summary", "flash note analysis", "experience extraction", "learning summary",
                "小模型", "摘要", "标题", "总结", "提炼",
            ),
            icon = Icons.Outlined.AutoAwesome,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Usage,
            title = "用量统计",
            english = "Usage stats",
            group = GROUP_MODEL,
            keywords = listOf(
                "usage", "stats", "statistics", "token", "tokens", "cost", "price", "pricing", "billing",
                "spend", "quota", "费用", "花费", "账单", "用量", "统计",
            ),
            icon = Icons.Outlined.History,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.ModelRetry,
            title = "模型重试",
            english = "Model retry",
            group = GROUP_MODEL,
            keywords = listOf(
                "retry", "retries", "attempts", "max attempts", "retry delay", "retry duration", "delay",
                "重试", "尝试次数", "重试时长", "重试等待", "自动重试", "模型请求最多尝试次数", "重试策略",
            ),
            icon = Icons.Outlined.Refresh,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Persona,
            title = "人格",
            english = "Persona",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "persona", "personas", "character", "characters", "roleplay", "avatar", "default persona",
                "user persona", "memory isolation", "character card", "角色", "人设", "头像", "角色卡",
                "预设人格", "默认人格",
            ),
            icon = Icons.Outlined.Person,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Prompt,
            title = "提示词",
            english = "Prompt",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "prompt", "prompts", "system prompt", "instruction", "instructions", "preset", "preview",
                "系统提示词", "指令", "预设", "提示词分段",
            ),
            icon = Icons.Outlined.Description,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Tools,
            title = "工具",
            english = "Tools",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "tool", "tools", "enabled tools", "tool list", "on demand", "deferred", "tool group", "exposure",
                "工具清单", "常用", "按需", "工具分组", "开关",
            ),
            icon = Icons.Outlined.Handyman,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Skills,
            title = "技能",
            english = "Skills",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "skill", "skills", "installed skills", "builtin skills", "plugin", "plugins", "import skill",
                "技能库", "内置技能", "插件", "导入技能",
            ),
            icon = Icons.Outlined.FolderOpen,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.ContextCompaction,
            title = "上下文压缩",
            english = "Context compaction",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "context", "compaction", "compact", "compress", "compression", "threshold", "auto compact",
                "keep recent turns", "summary", "context window", "压缩", "上下文", "阈值", "自动压缩",
                "保留轮次",
            ),
            icon = Icons.Outlined.Compress,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Subagent,
            title = "子 Agent",
            english = "Sub-agent",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "subagent", "sub agent", "sub-agent", "delegate", "delegation", "parallel", "child agent",
                "子代理", "子任务", "并行",
            ),
            icon = Icons.Outlined.SmartToy,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Capabilities,
            title = "设备能力",
            english = "Device capabilities",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "capability", "capabilities", "device", "device capability", "gate", "root", "shizuku",
                "accessibility", "设备", "能力", "能力状态",
            ),
            icon = Icons.Outlined.Memory,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.LinuxSandbox,
            title = "Linux 工具环境",
            english = "Linux tools",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "linux", "sandbox", "linux sandbox", "shell", "alpine", "proot", "environment", "command",
                "工具环境", "沙盒", "命令行环境",
            ),
            icon = Icons.Outlined.Terminal,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Mcp,
            title = "MCP",
            english = "MCP",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "mcp", "model context protocol", "external tools", "mcp server", "mcp client", "server", "port",
                "lan", "access token", "security level", "外部工具", "服务器", "端口", "令牌", "局域网",
            ),
            icon = Icons.Outlined.AccountTree,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.NetworkCapability,
            title = "网络能力",
            english = "Network",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "network", "web search", "websearch", "search engine", "browser", "builtin browser", "internet",
                "timeout", "results", "联网搜索", "联网", "浏览器", "搜索", "搜索引擎",
            ),
            icon = Icons.Outlined.Language,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Terminal,
            title = "终端",
            english = "Terminal",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "terminal", "shell", "console", "command line", "terminal font", "terminal font size",
                "terminal line height", "colors", "cursor", "命令行", "终端字体", "终端字号", "终端行高", "配色",
            ),
            icon = Icons.Outlined.Code,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.VirtualScreen,
            title = "虚拟屏",
            english = "Virtual screen",
            group = GROUP_CAPABILITIES,
            keywords = listOf(
                "virtual display", "virtual screen", "vdisplay", "vd", "display", "max count", "high performance",
                "release delay", "background", "虚拟屏幕", "高性能", "数量", "释放延迟",
            ),
            icon = Icons.Outlined.Smartphone,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Privacy,
            title = "隐私",
            english = "Privacy",
            group = GROUP_SECURITY,
            keywords = listOf(
                "privacy", "tool approval",
                "approval", "sensitive", "审批", "工具审批", "敏感", "隐私", "明文", "http", "mcp",
            ),
            icon = Icons.Outlined.VerifiedUser,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Permissions,
            title = "权限",
            english = "Permissions",
            group = GROUP_SECURITY,
            keywords = listOf(
                "permission", "permissions", "accessibility", "overlay", "notification access", "battery optimization",
                "ignore battery", "root", "shizuku", "storage", "microphone", "camera", "contacts", "sms",
                "授权", "无障碍", "悬浮窗", "电池优化", "权限管理",
            ),
            icon = Icons.Outlined.Lock,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Appearance,
            title = "外观与主题",
            english = "Appearance and theme",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "appearance", "theme", "dark", "light", "dark mode", "light mode", "system theme", "accent",
                "accent color", "color", "colors", "background", "wallpaper", "blur", "transparency", "icon",
                "主题模式", "主题色", "深色", "深色模式", "浅色", "浅色模式", "暗色", "夜间", "强调色", "配色",
                "背景", "壁纸", "模糊", "透明度", "颜色", "自定义强调色", "桌面图标",
            ),
            icon = Icons.Outlined.Palette,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.DisplayText,
            title = "显示与文字",
            english = "Display & text",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "display", "text", "font", "font size", "scale", "ui scale", "display scale", "line spacing",
                "line height", "thinking", "thought", "expand", "avatar", "chat avatar", "界面缩放", "字体",
                "字体大小", "字号", "缩放", "行距", "行高", "聊天行距", "思考过程", "头像", "聊天头像",
            ),
            icon = Icons.Outlined.FormatSize,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Haptics,
            title = "触感反馈",
            english = "Haptics",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "haptic", "haptics", "vibration", "vibrate", "motor", "feedback", "strength", "pulse",
                "触感", "触感反馈", "震动", "振感", "马达", "力度", "跟字",
            ),
            icon = Icons.Outlined.Vibration,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Notifications,
            title = "通知",
            english = "Notifications",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "notification", "notifications", "alert", "alerts", "task complete", "reminder", "permission request",
                "提醒", "任务完成", "权限请求", "通知栏",
            ),
            icon = Icons.Outlined.Notifications,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.FloatingBall,
            title = "悬浮球",
            english = "Floating ball",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "floating ball", "floating button", "float", "bubble", "overlay button", "assistant ball",
                "悬浮窗", "悬浮按钮", "气泡", "球",
            ),
            icon = Icons.Outlined.TouchApp,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Language,
            title = "语言",
            english = "Language",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "language", "locale", "chinese", "english", "japanese", "korean", "spanish", "traditional chinese",
                "简体中文", "繁体中文", "英文", "日文", "日本語", "한국어",
            ),
            icon = Icons.Outlined.Translate,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.DisplayCurrency,
            title = "显示币种",
            english = "Display currency",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "currency", "cny", "rmb", "usd", "dollar", "yuan", "exchange rate", "币种", "人民币", "美元", "汇率",
            ),
            icon = Icons.Outlined.CurrencyExchange,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Voice,
            title = "语音",
            english = "Voice",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "voice", "speech", "tts", "text to speech", "asr", "speech recognition", "voice input",
                "voice output", "read aloud", "auto read", "speaker", "voice model", "kokoro", "online voice",
                "offline voice", "朗读", "语音合成", "语音识别", "语音输入", "音色", "声音", "语速", "热词",
            ),
            icon = Icons.Outlined.Mic,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.LogoToy,
            title = "我的 Vapor",
            english = "My Vapor",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "logo", "logotoy", "toy", "pet", "cloud", "mascot", "animation", "eyes", "blink", "breathing",
                "rotation", "云朵", "宠物", "小玩具", "动效", "动画", "眼睛", "自转", "眨眼",
            ),
            icon = Icons.Outlined.AutoAwesome,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.SystemHelper,
            title = "系统小帮手",
            english = "System Helper",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "system helper", "assistant", "system assistant", "default assistant", "wake word", "voice wake",
                "listen", "小帮手", "系统助理", "默认助理", "唤醒", "语音唤醒",
            ),
            icon = Icons.Outlined.SupportAgent,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Performance,
            title = "性能与省电",
            english = "Performance & power",
            group = GROUP_INTERACTION,
            keywords = listOf(
                "performance", "power", "power save", "powersave", "battery", "speed", "speed mode", "boost",
                "low battery", "charge", "keep screen on", "screen on", "stay awake", "foreground screen",
                "省电", "省电策略", "加速", "加速模式", "电量", "性能", "电池", "恒亮", "亮屏", "常亮", "前台屏",
            ),
            icon = Icons.Outlined.BatteryFull,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Storage,
            title = "存储管理",
            english = "Storage management",
            group = GROUP_STORAGE_ABOUT,
            keywords = listOf(
                "storage", "resources", "resource management", "backup", "restore", "export", "import",
                "clear data", "reset", "delete data", "model files", "资源管理", "备份", "备份与恢复", "恢复",
                "清空数据", "清空", "清理", "导出", "导入", "模型文件",
            ),
            icon = Icons.Outlined.FolderOpen,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.ProgramLog,
            title = "程序日志",
            english = "Program log",
            group = GROUP_STORAGE_ABOUT,
            keywords = listOf(
                "log", "logs", "program log", "debug", "debug log", "diagnostics", "logcat", "copy logs",
                "日志", "调试", "诊断",
            ),
            icon = Icons.Outlined.BugReport,
        ),
        SettingsSearchEntry(
            target = SettingsSearchTarget.Version,
            title = "版本",
            english = "Version",
            group = GROUP_STORAGE_ABOUT,
            keywords = listOf("version", "about", "build", "build number", "about page", "关于", "版本号"),
            icon = Icons.Outlined.Info,
        ),
    )
    return if (includeVirtualScreen) entries else entries.filterNot { it.target == SettingsSearchTarget.VirtualScreen }
}

/**
 * 设置搜索匹配器（纯逻辑，可单测）：
 *
 * - **英文为基准**：每条索引的 [SettingsSearchEntry.english]、目标类名与英文关键字始终参与匹配，和界面语言无关；
 *   中文原文、当前语言译文、中文别名只作为额外的补充匹配面；
 * - **模糊搜索**：除大小写不敏感的子串 / 前缀匹配外，还支持
 *   1) Damerau-Levenshtein 拼写容错（长度 4–5 允许 1 个编辑，≥6 允许 2 个，含相邻字符写反）；
 *   2) 有界子序列匹配（缩写、漏字母，如 vscreen / ntwrk），4 个字符以上才启用，跳字不超过词长的一半；
 *   3) 3 个字符以内只做子串 / 前缀匹配（mcp / tts / vd 这类缩写直接写进关键字的精确词命中）；中文词只做子串匹配；
 * - **多词 AND**：空格 / 标点分开的每个词都必须在同一条目的某个字段里命中，全部命中的整串短语额外加分；
 * - **排序**：按得分降序，同分按索引顺序（即设置首页从上到下的顺序）。
 */
internal object SettingsSearch {

    /** 各匹配面的权重：规范英文名最重，其次中文原文 / 当前语言标题、关键字、目标类名，分组名最轻。 */
    private const val WEIGHT_ENGLISH = 1.0
    private const val WEIGHT_TITLE = 0.85
    private const val WEIGHT_DISPLAY_TITLE = 0.80
    private const val WEIGHT_KEYWORD = 0.78
    private const val WEIGHT_TARGET_NAME = 0.72
    private const val WEIGHT_GROUP = 0.35
    private const val PHRASE_BONUS = 12.0

    private val TOKEN_SPLIT = Regex("[^\\p{L}\\p{N}]+")

    fun search(
        query: String,
        entries: List<SettingsSearchEntry>,
        displayTitle: (SettingsSearchEntry) -> String = { it.title },
        displayGroup: (SettingsSearchEntry) -> String = { it.group },
    ): List<SettingsSearchHit> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return emptyList()
        val phrase = normalize(query)
        val phraseCompact = compact(phrase)
        val scored = entries.mapIndexedNotNull { index, entry ->
            val fields = fieldsOf(entry, displayTitle(entry), displayGroup(entry))
            var total = 0.0
            for (token in tokens) {
                var best = 0.0
                for (field in fields) {
                    if (field.text.isEmpty()) continue
                    val raw = scoreToken(token, field)
                    if (raw > 0) best = maxOf(best, raw * field.weight)
                }
                if (best <= 0.0) return@mapIndexedNotNull null
                total += best
            }
            // 多词查询整串连续命中（如 "virtual display" / "深色模式"）时加分，让精确短语排更前。
            val phraseHit = tokens.size > 1 && fields.any { field ->
                field.text.contains(phrase) || (phraseCompact.length >= 3 && field.compact.contains(phraseCompact))
            }
            if (phraseHit) total += PHRASE_BONUS
            Ranked(entry, total.roundToInt(), index)
        }
        return scored
            .sortedWith(compareByDescending<Ranked> { it.score }.thenBy { it.index })
            .map { SettingsSearchHit(it.entry, it.score) }
    }

    private class Ranked(val entry: SettingsSearchEntry, val score: Int, val index: Int)

    private class Field(val text: String, val compact: String, val words: List<String>, val weight: Double)

    private fun fieldsOf(entry: SettingsSearchEntry, displayTitle: String, displayGroup: String): List<Field> = buildList {
        add(Field(normalize(entry.english), compact(entry.english), wordsOf(entry.english), WEIGHT_ENGLISH))
        add(Field(normalize(entry.title), compact(entry.title), wordsOf(entry.title), WEIGHT_TITLE))
        val localizedTitle = normalize(displayTitle)
        if (localizedTitle != normalize(entry.title) && localizedTitle != normalize(entry.english)) {
            add(Field(localizedTitle, compact(displayTitle), wordsOf(displayTitle), WEIGHT_DISPLAY_TITLE))
        }
        add(
            Field(
                normalize(entry.target.name),
                compact(entry.target.name),
                wordsOf(entry.target.name),
                WEIGHT_TARGET_NAME,
            ),
        )
        for (keyword in entry.keywords) {
            add(Field(normalize(keyword), compact(keyword), wordsOf(keyword), WEIGHT_KEYWORD))
        }
        add(Field(normalize(entry.group), compact(entry.group), wordsOf(entry.group), WEIGHT_GROUP))
        val localizedGroup = normalize(displayGroup)
        if (localizedGroup != normalize(entry.group)) {
            add(Field(localizedGroup, compact(displayGroup), wordsOf(displayGroup), WEIGHT_GROUP))
        }
    }

    private fun tokenize(query: String): List<String> =
        query.lowercase(Locale.ROOT).split(TOKEN_SPLIT).filter { it.isNotEmpty() }.distinct()

    private fun normalize(text: String): String =
        text.lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")

    private fun compact(text: String): String = buildString {
        for (ch in text) if (ch.isLetterOrDigit()) append(ch.lowercaseChar())
    }

    private fun wordsOf(text: String): List<String> =
        text.lowercase(Locale.ROOT).split(TOKEN_SPLIT).filter { it.isNotEmpty() }

    private fun isCjk(token: String): Boolean = token.any { ch -> ch.code in 0x4E00..0x9FFF }

    /**
     * 单个查询词对一个匹配面的得分（0 = 不匹配）：
     * 完全相等 100 > 字段前缀 92/90 > 词前缀 88/84 > 子串 70–80 > 拼写容错 36–62 > 有界子序列 30–48。
     */
    private fun scoreToken(token: String, field: Field): Int {
        val text = field.text
        if (text.isEmpty() || token.isEmpty()) return 0
        val ctoken = compact(token)
        if (text == token) return 100
        if (ctoken.isNotEmpty() && field.compact == ctoken) return 98
        if (text.startsWith(token)) return 92
        if (ctoken.isNotEmpty() && field.compact.startsWith(ctoken)) return 90
        var wordBest = 0
        for (word in field.words) {
            when {
                word == token -> return 88
                word.startsWith(token) -> wordBest = maxOf(wordBest, 84)
            }
        }
        if (wordBest > 0) return wordBest
        if (text.contains(token)) return 72 + tightnessBonus(token.length, text.length)
        if (ctoken.length >= 2 && field.compact.contains(ctoken)) {
            return 70 + tightnessBonus(ctoken.length, field.compact.length)
        }
        if (isCjk(token)) return 0
        if (token.length >= 4) {
            val maxDistance = if (token.length >= 6) 2 else 1
            var minDistance = Int.MAX_VALUE
            for (word in field.words) {
                if (word.length < 2 || abs(word.length - token.length) > maxDistance) continue
                val d = damerauLevenshtein(token, word)
                if (d < minDistance) minDistance = d
            }
            if (minDistance <= maxDistance) return (62 - minDistance * 12).coerceAtLeast(36)
        }
        // 子序列只对 4 个字符以上的查询词生效：3 个字符以内（如 mcp / tts）靠精确词命中即可，避免跨词误匹配。
        if (ctoken.length >= 4) return subsequenceScore(ctoken, field.compact)
        return 0
    }

    /** 命中词占字段的比例越高（字段越短）得分越高，0–8 分。 */
    private fun tightnessBonus(tokenLength: Int, fieldLength: Int): Int {
        if (fieldLength <= 0) return 0
        return ((tokenLength.toFloat() / fieldLength) * 10f).roundToInt().coerceIn(0, 8)
    }

    /** 有界子序列：token 的字符按顺序出现在字段里，允许少量跳字；返回 30–48，不匹配返回 0。 */
    private fun subsequenceScore(token: String, field: String): Int {
        if (token.length < 4 || field.length < token.length) return 0
        var bestSpan = Int.MAX_VALUE
        val lastStart = field.length - token.length
        for (start in 0..lastStart) {
            if (field[start] != token[0]) continue
            var ti = 1
            var pos = start + 1
            while (ti < token.length && pos < field.length) {
                if (field[pos] == token[ti]) ti++
                pos++
            }
            if (ti == token.length) {
                val span = pos - start
                if (span < bestSpan) bestSpan = span
            }
        }
        if (bestSpan == Int.MAX_VALUE) return 0
        val gap = bestSpan - token.length
        if (gap > maxOf(2, token.length / 2)) return 0
        val tightness = token.length.toFloat() / bestSpan
        return (30f + tightness * 18f).roundToInt().coerceIn(30, 48)
    }

    /** Optimal String Alignment 距离：支持插入 / 删除 / 替换 / 相邻字符互换（写反一个字母算 1 次编辑）。 */
    private fun damerauLevenshtein(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        if (n == 0) return m
        if (m == 0) return n
        var prevPrev = IntArray(m + 1)
        var prev = IntArray(m + 1) { it }
        var cur = IntArray(m + 1)
        for (i in 1..n) {
            cur[0] = i
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var value = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    value = minOf(value, prevPrev[j - 2] + 1)
                }
                cur[j] = value
            }
            val tmp = prevPrev
            prevPrev = prev
            prev = cur
            cur = tmp
        }
        return prev[m]
    }
}