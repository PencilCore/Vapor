// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.ComponentName
import java.io.File
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Shell 执行身份：普通应用 / Shizuku（ADB shell uid 2000）/ Root（uid 0）。 */
enum class ShellTier(val label: String) {
    APP("应用"),
    SHIZUKU("Shizuku"),
    ROOT("Root"),
}

/** 一次 shell 执行的结果；[error] 非空表示没跑起来（未授权 / 绑定失败等）。 */
data class ShellOutcome(
    val stdout: String = "",
    val exitCode: Int = -1,
    val tier: ShellTier? = null,
    val timedOut: Boolean = false,
    val error: String? = null,
) {
    val ok: Boolean get() = error == null && !timedOut && exitCode == 0
    val text: String get() = DeviceLogic.stripAnsi(stdout).trim()
}

/**
 * 命令条目列表（白名单 / 黑名单共用）的规范化与匹配规则。
 *
 * - 命令文本先去首尾空白、把连续空白折叠成一个空格；
 * - 条目与命令完全一致才算命中；条目以 `*` 结尾时按前缀匹配（如 `pm uninstall *`）；
 * - 白名单匹配整条命令（不能拆段，否则 `rm -rf /sdcard/DCIM; reboot` 会被拆段误放行）；
 * - 黑名单额外按 `;` `&&` `||` `|` 和换行拆成子命令逐段匹配，防止 `ls; pm clear x` 这类拼接绕过。
 */
object CommandMatcher {
    const val MAX_ENTRIES = 50

    /** 规范化命令 / 条目文本：去首尾空白，连续空白折叠为一个空格。 */
    fun normalize(text: String): String = text.trim().replace(Regex("""\s+"""), " ")

    /** 清洗条目列表：规范化、去空、去重、限制条数。 */
    fun normalizeEntries(entries: List<String>): List<String> =
        entries.map { normalize(it) }.filter { it.isNotEmpty() }.distinct().take(MAX_ENTRIES)

    /** 命令是否命中条目列表（整条完全一致，或结尾 `*` 的条目按前缀匹配）。 */
    fun matches(command: String, entries: List<String>): Boolean {
        val cmd = normalize(command)
        if (cmd.isEmpty()) return false
        return entries.any { raw ->
            val entry = normalize(raw)
            when {
                entry.isEmpty() -> false
                entry.endsWith("*") -> cmd.startsWith(entry.dropLast(1))
                else -> cmd == entry
            }
        }
    }

    /** 把复合命令按 `;` `&&` `||` `|` 换行拆成子命令片段并规范化。 */
    fun segments(command: String): List<String> =
        command.split(Regex("""&&|\|\||[;|\n\r]""")).map { normalize(it) }.filter { it.isNotEmpty() }

    /** 黑名单匹配：整条命令或任意一个子命令片段命中即算命中。 */
    fun matchesAnySegment(command: String, entries: List<String>): Boolean {
        val cleaned = normalizeEntries(entries)
        if (cleaned.isEmpty()) return false
        if (matches(command, cleaned)) return true
        return segments(command).any { seg -> matches(seg, cleaned) }
    }
}

/**
 * 用户自定义的命令白名单（设置 → 隐私 → 工具权限 → 命令白名单 手动维护）。
 *
 * 命中白名单的完整命令可以**绕过以上所有限制**：跳过 [ShellPolicy] 的命令硬拦截（包括删除用户存储 / 系统破坏类）、
 * 当前审批模式的命令黑名单，以及工具调用前的确认弹窗。
 *
 * 白名单只能由用户在设置页手动增删（不暴露给模型可写的设置键），请只添加自己完全信任的命令。
 */
object CommandWhitelist {
    const val MAX_ENTRIES = CommandMatcher.MAX_ENTRIES

    /** 规范化命令 / 条目文本：去首尾空白，连续空白折叠为一个空格。 */
    fun normalize(text: String): String = CommandMatcher.normalize(text)

    /** 清洗条目列表：规范化、去空、去重、限制条数。 */
    fun normalizeEntries(entries: List<String>): List<String> = CommandMatcher.normalizeEntries(entries)

    /** 命令是否命中白名单。 */
    fun matches(command: String, entries: List<String>): Boolean = CommandMatcher.matches(command, entries)
}

/**
 * 一次命令的参数校验/黑名单（纯逻辑，供工具与单测共用）。
 *
 * 这是**硬性拦截**：在 [ShellRunner.exec]、`root_command`、`terminal` 三个执行入口都会先过一遍，
 * 不受「审批模式」影响，模型无法通过换写法或调用不同工具绕过。
 * 拦截分两层：
 * 1. 用户手动维护的命令白名单（[CommandWhitelist]）：命中的完整命令直接放行；
 * 2. 当前审批模式模板的命令黑名单（[blacklistProvider]，如「无需确认」默认拦截 pm uninstall / pm clear 等）：
 *    命中即拒绝执行；
 * 3. 内置的不可逆破坏类硬拦截（删除用户存储 / 格式化 / 重启 / 混淆执行等）始终生效。
 */
object ShellPolicy {
    /**
     * 命令白名单提供者：由 app 层注入（读取用户设置里的 toolApproval.commandWhitelist）。
     * 必须在每次筛查时实时读取，设置页改完立即生效；默认空名单。
     */
    @Volatile
    var whitelistProvider: () -> List<String> = { emptyList() }

    /**
     * 命令黑名单提供者：由 app 层注入（读取当前启用审批模式模板的 commandBlacklist）。
     * 每次筛查实时读取；默认空名单（单元测试等未注入场景保持原有行为）。
     */
    @Volatile
    var blacklistProvider: () -> List<String> = { emptyList() }

    /** Vapor 自己的私有 files 目录（终端工作区等）：允许清理，避免误伤正常的相对/临时文件清理。 */
    private val ownAppFiles = Regex("""/data/(?:data|user/0|user_de/0)/studio\.unl\.vapor/files\b""")

    /** 永远拒绝的自毁类命令：不管哪种身份、不管是否嵌在 sh -c / $() / 反引号 / 多行脚本里。 */
    private val destructive = listOf(
        Regex("""\brm\s+(?:-\S+\s+)+(?:["']?(?:/|/\*|/\.)(?=$|[\s"';|&)\x60])|["']?/(?:system|vendor|data|sdcard|storage|mnt|boot|proc|dev|etc|product|odm|persist|metadata|root)\b|["']?(?:~|\${'$'}HOME|\$\{HOME\})(?=$|[\s"';|&)\x60]))""", RegexOption.IGNORE_CASE),
        Regex("""\bmkfs(?:\.\w+)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdd\b[^;&|\n]*\bof=/dev/""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:reboot|poweroff|shutdown|halt)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:wipe|fastboot)\s""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:factory_reset|master_clear|wipe[_-]?data)\b|--wipe\b|\brecovery\b.*\bwipe\b""", RegexOption.IGNORE_CASE),
    )

    /** 用户外部存储 / 媒体目录：照片、视频、音乐、下载、文档都在这里。 */
    private val userStorage = Regex(
        """(?:^|[\s"'=:(])(?:/sdcard|/storage|/mnt/sdcard|/mnt/media_rw|/mnt/shell|/data/media|/DCIM|/Pictures|/Movies|/Music|/Downloads?)(?:/|\b)""",
        RegexOption.IGNORE_CASE,
    )

    /** 删除 / 清空类动作（含被 sh -c、$()、反引号包裹、find -delete、xargs rm 等写法）。 */
    private val deleteVerb = Regex(
        """\brm\b|\bfind\b[^;&|\n]*(?:-delete\b|-exec\s+rm\b)|\bxargs\b[^;&|\n]*\brm\b|\bshred\b|\bcontent\s+delete\b""",
        RegexOption.IGNORE_CASE,
    )

    /** 通过 content provider 直接删媒体库 / 系统数据库。 */
    private val contentDelete = Regex("""\bcontent\s+delete\b""", RegexOption.IGNORE_CASE)

    private const val INTERP = """(?:(?:/system/bin/|/bin/|/vendor/bin/)?(?:sh|bash|mksh|dash|zsh)|(?:busybox|toybox)\s+sh)"""

    /** 解码还原类工具：把危险命令编码后再解码执行，是绕过关键词审查的典型手法，非白名单一律拒绝。 */
    private val decodeTools = listOf(
        Regex("""\bbase64\b[^;&|\n]*(?:-d\b|-D\b|--decode\b)""", RegexOption.IGNORE_CASE),
        Regex("""\bxxd\b[^;&|\n]*-r\b""", RegexOption.IGNORE_CASE),
        Regex("""\buudecode\b""", RegexOption.IGNORE_CASE),
        Regex("""\bopenssl\b[^;&|\n]*base64\b""", RegexOption.IGNORE_CASE),
    )

    /** 动态执行类：管道喂给 shell、eval / source、进程替换，等价于执行一段无法静态审查的拼接脚本。 */
    private val dynamicExec = listOf(
        Regex("""\|\s*$INTERP\b""", RegexOption.IGNORE_CASE),
        Regex("""(?:^|[;&|]\s*)(?:eval|source)\s""", RegexOption.IGNORE_CASE),
        Regex("""(?:^|[;&|]\s*)\.\s+\S+"""),
        Regex("""(?:^|[;&|]\s*|\$\()$INTERP\b[^;&|\n]*<\(""", RegexOption.IGNORE_CASE),
    )

    /** 通过重定向 / tee 写 *.sh 脚本文件：目标是公共可写目录（/data/local/tmp 等）仍硬拦；写入用户存储或应用私有目录允许，内容继续由其它规则审查。 */
    private val scriptWrite = Regex("""(?:>>?|\btee\b(?:\s+-a)?)\s*["']?([^\s"';|&]+\.(?:sh|bash))\b""", RegexOption.IGNORE_CASE)

    /** 允许写脚本的位置前缀：用户存储（/sdcard、/storage、/mnt/...）与应用自己的私有目录。 */
    private val scriptWriteAllowedDir = Regex("""^(?:/sdcard|/storage|/mnt/sdcard|/mnt/media_rw|/mnt/shell|/data/media|/data/data/studio\.unl\.vapor|/data/user/0/studio\.unl\.vapor|/data/user_de/0/studio\.unl\.vapor)(?:/|$)""")

    /** 不可信的公共可写目录：脚本写到这些地方一律拦截（其它 app 也能改内容，无法审查）。 */
    private val untrustedScriptDir = Regex("""^(?:/data/local/tmp|/data/adb|/system|/vendor|/odm)(?:/|$)""")

    /** 先 cd 到公共可写/系统目录再写相对路径脚本，同样拦截。 */
    private val untrustedScriptCd = Regex("""(?:^|[;&|]\s*)cd\s+["']?(?:/data/local/tmp|/data/adb|/system|/vendor|/odm)(?:/|\s|$|["'])""")

    /**
     * 写脚本文件的静态判定：只在「脚本目标是公共可写/系统目录」或「绝对路径不在用户存储/应用私有目录」时违规。
     * 只检查写目标本身（不再扫整条命令），所以 shebang `#!/system/bin/sh`、/sdcard 目标都不会误报。
     */
    private fun scriptWriteViolation(text: String): Boolean {
        val targets = scriptWrite.findAll(text).map { it.groupValues[1] }.toList()
        if (targets.isEmpty()) return false
        if (untrustedScriptCd.containsMatchIn(text)) return true
        return targets.any { t ->
            untrustedScriptDir.containsMatchIn(t) ||
                (t.startsWith("/") && !t.startsWith("~/") && !scriptWriteAllowedDir.containsMatchIn(t))
        }
    }

    /** 解释器执行脚本：sh [opts] <path> / busybox sh <path> 等。 */
    private val interpScriptExec = Regex(
        """(?:^|[;&|(]\s*|\$\()(?:(?:/system/bin/|/bin/|/vendor/bin/)?(?:sh|bash|mksh|dash|zsh)|(?:busybox|toybox)\s+sh)\s+((?:-\S+\s+)*)([^\s;|&]+)""",
        RegexOption.IGNORE_CASE,
    )

    /** 直接执行脚本文件：./x.sh 或 /path/x.sh。 */
    private val directScriptExec = Regex("""(?:^|[;&|]\s*)(["']?(?:\.{1,2}/|/)[^\s;|&"']+\.(?:sh|bash))""", RegexOption.IGNORE_CASE)

    /** 命令里的 cd 前缀，用于解析相对路径脚本。 */
    private val cdPrefix = Regex("""(?:^|[;&|]\s*)cd\s+["']?([^\s;|&"']+)["']?""")

    /** 解析相对路径脚本时可以尝试的终端工作目录（由 app 层注入，如 files/terminal/<会话>）。 */
    @Volatile
    var scriptSearchRoots: () -> List<String> = { emptyList() }

    private const val MAX_SCRIPT_AUDIT_CHARS = 64 * 1024

    private val escapeBuild = Regex("""\b(?:echo|printf)\b[^;&|\n]*(?:\\x[0-9a-fA-F]{2}|\\[0-7]{3})""", RegexOption.IGNORE_CASE)
    private val ansiCQuote = Regex("""\${'$'}'[^']*(?:\\x[0-9a-fA-F]{2}|\\[0-7]{1,3})""")

    /** 解码 / 脚本拼接 / 混淆执行类写法统一 fail-closed：审查不了内容就不执行。 */
    private fun obfuscationError(raw: String): String? {
        if (decodeTools.any { it.containsMatchIn(raw) }) {
            return "拒绝执行：检测到 base64 / xxd / openssl 等解码还原命令，可能被用来绕过安全审查，已被硬性拦截。如确需执行，请在设置页把完整命令加入白名单。"
        }
        if (dynamicExec.any { it.containsMatchIn(raw) }) {
            return "拒绝执行：检测到把内容管道喂给 shell，或使用 eval / source 等动态执行写法，已被硬性拦截（防止编码、拼接的命令绕过审查）。如确需执行，请在设置页把完整命令加入白名单。"
        }
        if (scriptWriteViolation(raw)) {
            return "拒绝执行：脚本只能写到 /sdcard 用户存储、终端工作目录或应用私有目录；/data/local/tmp 等公共可写目录被硬性拦截。如确需执行，请在设置页把完整命令加入白名单。"
        }
        val hasRedirect = raw.contains(">") || raw.contains("|") || raw.contains("\$(") || raw.contains("\u0060")
        if (hasRedirect && escapeBuild.containsMatchIn(raw)) {
            return "拒绝执行：检测到用转义字符拼接 / 写入命令的混淆写法，已被硬性拦截。如确需执行，请在设置页把完整命令加入白名单。"
        }
        if (ansiCQuote.containsMatchIn(raw) && (userStorage.containsMatchIn(raw) || deleteVerb.containsMatchIn(raw) || hasRedirect)) {
            return "拒绝执行：检测到用 ANSI-C 转义拼接命令的混淆写法，已被硬性拦截。如确需执行，请在设置页把完整命令加入白名单。"
        }
        return null
    }

    /** 提取命令中将被 sh/bash 解释执行的脚本路径。 */
    private fun scriptExecPaths(command: String): List<String> {
        val out = LinkedHashSet<String>()
        interpScriptExec.findAll(command).forEach { m ->
            val opts = m.groupValues[1]
            // sh -c "…" 是内联命令，命令本身已经被 screen 审查过，不当脚本文件处理。
            if (Regex("""(?:^|\s)-c(?:\s|$)""").containsMatchIn(" $opts ")) return@forEach
            val token = m.groupValues[2].trim('"', '\'')
            if (token.isNotEmpty() && !token.startsWith("-")) out += token
        }
        directScriptExec.findAll(command).forEach { m ->
            out += m.groupValues[1].trim('"', '\'')
        }
        return out.toList()
    }

    /** 把脚本路径解析为文件：绝对路径直接用；相对路径依次在 baseDir、命令里的 cd 目录、终端工作目录里找。 */
    private fun resolveScriptFile(path: String, command: String, baseDir: File?): File? {
        val p = path.trim('"', '\'')
        if (p.startsWith("/")) return File(p)
        val cdDir = cdPrefix.findAll(command).lastOrNull()?.groupValues?.get(1)?.trim('"', '\'')
        val bases = ArrayList<File>()
        if (baseDir != null) bases += baseDir
        if (!cdDir.isNullOrBlank()) {
            if (cdDir.startsWith("/")) bases += File(cdDir) else scriptSearchRoots().forEach { bases += File(it, cdDir) }
        }
        scriptSearchRoots().forEach { bases += File(it) }
        bases.firstOrNull { File(it, p).isFile }?.let { return File(it, p) }
        return bases.firstOrNull()?.let { File(it, p) }
    }

    /**
     * 脚本执行前的内容审查：只有读得到内容、且内容通过同一套静态规则的脚本才放行。
     * 读不到 / 不存在 / 嵌套超过 2 层一律 fail-closed（并说明该怎么改）。
     */
    private fun auditScriptExecutions(command: String, baseDir: File? = null, depth: Int = 0): String? {
        if (depth > 2) return "拒绝执行：脚本嵌套调用超过 2 层，无法审查。"
        val paths = scriptExecPaths(command)
        if (paths.isEmpty()) return null
        for (path in paths) {
            val file = resolveScriptFile(path, command, baseDir)
            if (file == null || !file.isFile) {
                return "拒绝执行：无法定位脚本文件「$path」做内容审查。请用已存在脚本的完整路径（例如 sh /sdcard/Download/xxx.sh），或先在当前目录创建好脚本再执行。"
            }
            if (!file.canRead()) {
                return "拒绝执行：脚本「${file.path}」读不到内容，无法审查（terminal 运行在应用沙箱内，若脚本在 /sdcard 需在系统设置给 Vapor 开启「所有文件访问」，或把脚本放到终端工作目录）。"
            }
            if (file.length() > MAX_SCRIPT_AUDIT_CHARS) return "拒绝执行：脚本「${file.path}」超过 64KB，无法审查。"
            val body = runCatching { file.readText() }.getOrNull()
                ?: return "拒绝执行：读取脚本「${file.path}」失败，无法审查。"
            screenScriptBody(body, file, depth)?.let { return it }
        }
        return null
    }

    /** 对脚本正文应用与直接命令相同的静态审查（白名单不对脚本内容生效；黑名单仍按子命令匹配）。 */
    private fun screenScriptBody(body: String, file: File, depth: Int): String? {
        val label = file.path
        if (CommandMatcher.matchesAnySegment(body, blacklistProvider())) {
            return "拒绝执行：脚本「$label」包含当前审批模式命令黑名单里的命令。"
        }
        val cleaned = body.lines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
        if (decodeTools.any { it.containsMatchIn(cleaned) }) {
            return "拒绝执行：脚本「$label」内容包含 base64 / xxd / openssl 解码等写法，已被硬性拦截。"
        }
        if (dynamicExec.any { it.containsMatchIn(cleaned) }) {
            return "拒绝执行：脚本「$label」内容包含管道喂 shell / eval / source 等动态执行写法，已被硬性拦截。"
        }
        if (userStorage.containsMatchIn(cleaned) && deleteVerb.containsMatchIn(cleaned)) {
            return "拒绝执行：脚本「$label」内容同时包含用户存储路径（/sdcard 等）和删除类命令，已被硬性拦截；若只是清理脚本自己的输出目录，请改用相对路径、把临时文件写到终端工作目录，或换一个不含删除的写法。"
        }
        if (destructive.any { it.containsMatchIn(cleaned) }) {
            return "拒绝执行：脚本「$label」内容包含不可逆的系统级破坏操作，已被硬性拦截。"
        }
        if (contentDelete.containsMatchIn(cleaned)) {
            return "拒绝执行：脚本「$label」内容包含 content delete 删除媒体库/系统数据，已被硬性拦截。"
        }
        if (commandScriptWritesToUntrusted(cleaned)) {
            return "拒绝执行：脚本「$label」内容会往 /data/local/tmp 等公共可写目录写脚本，已被硬性拦截。"
        }
        return auditScriptExecutions(cleaned, file.parentFile, depth + 1)
    }

    private fun commandScriptWritesToUntrusted(body: String): Boolean = scriptWriteViolation(body)

    /** 合法返回 null；命中白名单直接放行，命中黑名单返回给模型看的拒绝原因。 */
    fun screen(command: String): String? {
        val text = command.trim()
        if (text.isEmpty()) return "命令不能为空"
        // 用户在设置页手动维护的命令白名单：命中的完整命令绕过黑名单与下面所有硬拦截规则。
        if (CommandWhitelist.matches(text, whitelistProvider())) return null
        // 当前审批模式模板的命令黑名单（无需确认模式默认带一份）：命中即拒绝，按子命令逐段匹配。
        if (CommandMatcher.matchesAnySegment(text, blacklistProvider())) {
            return "拒绝执行：该命令命中当前审批模式的命令黑名单（按整条命令与子命令逐段匹配）。" +
                "如确需执行，请到 设置 → 隐私 → 工具调用审批 修改当前模板的黑名单，或把完整命令加入命令白名单。"
        }
        // 解码 / 管道喂 shell / 写脚本到公共目录 / 转义拼接：先于关键词规则拦截。
        obfuscationError(text)?.let { return it }
        // 执行脚本文件：读取脚本内容再过一遍同一套静态审查（放行合法的用户脚本，如备份脚本）。
        auditScriptExecutions(text)?.let { return it }
        // 把 Vapor 自己的私有 files 目录替换成占位符，避免正常的终端目录清理被 /data 规则误伤。
        val simplified = ownAppFiles.replace(text, "<appfiles>")
        // 用户存储（照片 / 视频 / 文档等）：只要命令里同时出现存储路径和删除类动作就整体拒绝，
        // 防止 rm -rf /sdcard/DCIM、rm /sdcard/DCIM/Camera/*.jpg、find /sdcard -delete、
        // cd /sdcard/Download && rm ...、sh -c "rm -rf /sdcard/DCIM" 这类写法。
        // 先于 destructive 判断：/sdcard 命中的是这条规则，不能误报成系统级破坏（清空存储 / 格式化类）。
        if (userStorage.containsMatchIn(simplified) && deleteVerb.containsMatchIn(simplified)) {
            return "拒绝执行：涉及删除或清空用户存储（照片、视频、文档等）的命令被硬性拦截，任何确认模式（包括「无需确认」）下都不会执行。如只是清理自己写入的临时文件：请把临时文件改写到终端工作目录或应用私有目录；已写到 /sdcard 的文件请让用户在文件管理里手动删除。"
        }
        destructive.firstOrNull { it.containsMatchIn(simplified) }?.let {
            return "拒绝执行：该命令属于不可逆的系统级破坏操作（清空存储 / 格式化 / 重启 / 刷机类）。如确有需要请在电脑上用 adb 或手动操作。"
        }
        if (contentDelete.containsMatchIn(simplified)) {
            return "拒绝执行：通过 content delete 删除媒体库或系统数据属于不可逆操作，已被硬性拦截。"
        }
        return null
    }
}

/**
 * 分级 Shell 执行底座：APP -> SHIZUKU -> ROOT。
 * - APP：`/system/bin/sh -c`，app uid；
 * - SHIZUKU：经 [ShellUserService]（Shizuku UserService，shell uid 2000）执行，免 Root；
 * - ROOT：经 [RootAccess] 的 su 执行。
 * auto 模式优先 Shizuku，其次已授权的 Root；两者都没有时返回带引导的 error。
 */
object ShellRunner {

    suspend fun exec(
        context: Context,
        command: String,
        preferred: ShellTier? = null,
        timeoutMs: Long = 15_000L,
    ): ShellOutcome = withContext(Dispatchers.IO) {
        ShellPolicy.screen(command)?.let { return@withContext ShellOutcome(error = it) }
        val timeout = timeoutMs.coerceIn(500L, 120_000L)
        when (preferred) {
            ShellTier.APP -> execLocal(command, timeout)
            ShellTier.ROOT -> {
                if (RootAccess.cachedState() != RootState.GRANTED) RootAccess.check()
                val rootError = rootUnavailableError()
                if (rootError == null) execRoot(command, timeout) else ShellOutcome(error = rootError, tier = ShellTier.ROOT)
            }
            ShellTier.SHIZUKU -> {
                val out = execShizuku(context, command, timeout)
                if (out.error == null) out else ShellOutcome(error = out.error, tier = ShellTier.SHIZUKU)
            }
            null -> {
                // auto：Shizuku 优先（免 Root），其次 Root
                val shizuku = ShizukuShell.get(context)
                if (shizuku.available) {
                    val out = execShizuku(context, command, timeout)
                    if (out.error == null) return@withContext out
                }
                if (RootAccess.cachedState() == RootState.GRANTED || RootAccess.check() == RootState.GRANTED) {
                    return@withContext execRoot(command, timeout)
                }
                ShellOutcome(
                    error = "需要 Shizuku 或 Root 才能执行该命令：${ShizukuGateway.describe(ShizukuGateway.status(context))}；" +
                        "也可在权限中心检测 Root。普通应用身份请用 terminal 工具。",
                )
            }
        }
    }

    /** 当前可用的最高执行身份 / 描述（权限中心与工具错误提示复用）。 */
    fun privilegedAvailable(context: Context): Boolean =
        ShizukuGateway.status(context) is ShizukuGateway.Status.Ready || RootAccess.cachedState() == RootState.GRANTED

    fun privilegedStatusText(context: Context): String {
        val shizuku = ShizukuGateway.status(context)
        val root = RootAccess.cachedState() == RootState.GRANTED
        val text = when {
            shizuku is ShizukuGateway.Status.Ready && root -> "可用（Shizuku：${ShizukuGateway.describe(shizuku)}；Root 已授权）"
            shizuku is ShizukuGateway.Status.Ready -> "可用（${ShizukuGateway.describe(shizuku)}）"
            root -> "可用（Root 已授权）"
            else -> "不可用：${ShizukuGateway.describe(shizuku)}；Root ${if (RootAccess.cachedState() == RootState.UNKNOWN) "尚未检测" else "未授权"}"
        }
        return VaporAndroidText.localize(text)
    }

    fun appTierAvailable(): Boolean = runCatching { java.io.File("/system/bin/sh").exists() }.getOrDefault(false)

    private fun rootUnavailableError(): String? {
        val state = RootAccess.cachedState()
        if (state == RootState.GRANTED) return null
        return when (state) {
            RootState.DENIED -> "未获得 Root 授权：请在 su 弹窗中允许 Vapor，或到权限中心重新检测"
            RootState.TIMEOUT -> "等待 Root 授权超时：请在 su 弹窗中允许 Vapor，然后重试"
            RootState.UNKNOWN -> "尚未检测 Root：请先到权限中心点「检测 Root」，或改用 Shizuku"
            else -> "设备未 Root 或系统里没有 su，无法以 Root 执行；可安装 Shizuku 以 ADB 身份执行"
        }
    }

    private suspend fun execShizuku(context: Context, command: String, timeoutMs: Long): ShellOutcome =
        withContext(Dispatchers.IO) {
            val shell = ShizukuShell.get(context)
            shell.exec(command, timeoutMs)
        }

    private suspend fun execRoot(command: String, timeoutMs: Long): ShellOutcome =
        withContext(Dispatchers.IO) {
            val outcome = RootAccess.run(command, timeoutSeconds = ((timeoutMs + 999) / 1000).coerceAtLeast(1))
            ShellOutcome(
                stdout = outcome.output,
                exitCode = outcome.exitCode,
                tier = ShellTier.ROOT,
                timedOut = outcome.timedOut,
                error = outcome.error,
            )
        }

    private fun execLocal(command: String, timeoutMs: Long): ShellOutcome {
        if (!appTierAvailable()) return ShellOutcome(error = "当前系统没有 /system/bin/sh", tier = ShellTier.APP)
        return runCatching {
            val process = ProcessBuilder("/system/bin/sh", "-c", command).redirectErrorStream(true).start()
            val out = StringBuilder()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = r.read(buf)
                            if (n < 0) break
                            synchronized(out) { out.append(buf, 0, n) }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                reader.join(300)
                ShellOutcome(stdout = synchronized(out) { out.toString() }, exitCode = -1, tier = ShellTier.APP, timedOut = true)
            } else {
                reader.join(500)
                ShellOutcome(stdout = synchronized(out) { out.toString() }, exitCode = process.exitValue(), tier = ShellTier.APP)
            }
        }.getOrElse { ShellOutcome(error = "执行失败：${it.message ?: it.javaClass.simpleName}", tier = ShellTier.APP) }
    }
}

/**
 * Shizuku Shell 客户端：按需绑定 [ShellUserService]（一次性，daemon=false），同步 Binder 事务执行命令。
 * 未运行 / 未授权时 [available] 为 false，[exec] 返回带引导的 error，不抛异常。
 */
internal class ShizukuShell private constructor(private val appContext: Context) {

    private val lock = Any()

    @Volatile
    private var binder: IBinder? = null

    @Volatile
    private var connection: ServiceConnection? = null

    private val args: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(appContext.packageName, ShellUserService::class.java.name))
            .daemon(false)
            .tag(SERVICE_TAG)
            .version(SERVICE_VERSION)
            .processNameSuffix(PROCESS_SUFFIX)
    }

    private val deathRecipient = IBinder.DeathRecipient {
        synchronized(lock) { binder = null }
    }

    val available: Boolean
        get() = ShizukuGateway.status(appContext) is ShizukuGateway.Status.Ready

    fun exec(command: String, timeoutMs: Long): ShellOutcome {
        val status = ShizukuGateway.status(appContext)
        if (status !is ShizukuGateway.Status.Ready) {
            return ShellOutcome(error = ShellRunnerGuidance.forShizuku(status), tier = ShellTier.SHIZUKU)
        }
        val service = ensureService() ?: return ShellOutcome(
            error = "连接 Shizuku Shell 服务失败：${lastDetail.ifBlank { "超时或 Shizuku 已断开" }}",
            tier = ShellTier.SHIZUKU,
        )
        return synchronized(lock) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(ShellUserService.DESCRIPTOR)
                data.writeString(command)
                data.writeLong(timeoutMs)
                // Binder 调用是同步的：等待 UserService 里的进程结束（最长 timeoutMs + 余量）
                val serverTimeout = timeoutMs + 8_000L
                service.transact(ShellUserService.TX_EXEC, data, reply, 0)
                reply.readException()
                val payload = reply.readString().orEmpty()
                val json = JSONObject(payload)
                if (!json.optBoolean("ok", false)) {
                    ShellOutcome(error = "Shell 服务执行失败：${json.optString("error").ifBlank { "未知错误" }}", tier = ShellTier.SHIZUKU)
                } else {
                    ShellOutcome(
                        stdout = json.optString("out"),
                        exitCode = json.optInt("exit", -1),
                        tier = ShellTier.SHIZUKU,
                        timedOut = json.optBoolean("timedOut", false),
                    )
                }
            } catch (t: Throwable) {
                synchronized(lock) { binder = null }
                ShellOutcome(error = "Shizuku Shell 通道异常（已重置连接，可重试）：${t.message ?: t.javaClass.simpleName}", tier = ShellTier.SHIZUKU)
            } finally {
                reply.recycle()
                data.recycle()
            }
        }
    }

    @Volatile
    private var lastDetail: String = ""

    private fun ensureService(): IBinder? {
        binder?.let { b ->
            if (runCatching { b.pingBinder() }.getOrDefault(false)) return b
            synchronized(lock) { binder = null }
        }
        synchronized(lock) {
            binder?.let { b -> if (runCatching { b.pingBinder() }.getOrDefault(false)) return b }
            val latch = CountDownLatch(1)
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service != null && runCatching { service.pingBinder() }.getOrDefault(false)) {
                        binder = service
                        runCatching { service.linkToDeath(deathRecipient, 0) }
                    }
                    latch.countDown()
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    latch.countDown()
                    synchronized(lock) { binder = null }
                }
            }
            connection = conn
            val bound = runCatching { Shizuku.bindUserService(args, conn) }
            if (bound.isFailure) {
                connection = null
                lastDetail = "绑定失败：${bound.exceptionOrNull()?.message ?: "Shizuku 不可用"}"
                return null
            }
            val connected = runCatching { latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            val b = binder
            if (!connected || b == null) {
                runCatching { Shizuku.unbindUserService(args, conn, false) }
                connection = null
                lastDetail = if (connected) "未返回有效服务" else "连接超时（${BIND_TIMEOUT_MS / 1000} 秒）"
                return null
            }
            return b
        }
    }

    companion object {
        private const val SERVICE_TAG = "vapor-shell"
        private const val SERVICE_VERSION = 1
        private const val PROCESS_SUFFIX = ":vapor_shell"
        private const val BIND_TIMEOUT_MS = 5_000L

        @Volatile
        private var instance: ShizukuShell? = null

        fun get(context: Context): ShizukuShell {
            val app = context.applicationContext
            instance?.let { if (it.appContext === app) return it }
            return synchronized(this) {
                val existing = instance
                if (existing != null && existing.appContext === app) existing
                else ShizukuShell(app).also { instance = it }
            }
        }
    }
}

/** Shizuku 状态 → 给模型/用户看的引导文案（完整版）。 */
internal object ShellRunnerGuidance {
    fun forShizuku(status: ShizukuGateway.Status): String = when (status) {
        is ShizukuGateway.Status.Ready -> "Shizuku 已授权"
        ShizukuGateway.Status.NoPermission ->
            "Shizuku 正在运行但 Vapor 尚未获得授权：请到权限中心「Shizuku」一行点「去授权」，在 Shizuku 弹窗中点允许"
        is ShizukuGateway.Status.NotRunning ->
            if (status.installed) {
                "Shizuku 已安装但服务未运行：请先打开 Shizuku App，通过无线调试或 Root 启动服务后再试"
            } else {
                "未检测到 Shizuku：可安装 Shizuku（或启用 Sui）并以 ADB/无线调试启动服务；有 Root 时也可直接在权限中心检测 Root"
            }
    }
}