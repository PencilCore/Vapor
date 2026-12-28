// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import com.pencilcore.vapor.orchestrator.Skill
import java.io.File

/**
 * 用户技能的本机存储：每个技能一个 `files/skills/<name>/SKILL.md`（front matter + 正文），
 * 技能的「禁用」状态单独记在 SharedPreferences 里（内置技能正文不可改，用户技能禁用也不改文件）。
 */
internal class SkillStore(context: Context) {
    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "skills")
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 读出全部用户技能；目录不存在或文件损坏时跳过，不影响内置技能。禁用状态从偏好里还原。 */
    fun userSkills(): List<Skill> {
        val disabled = disabledNames()
        val dirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        return dirs.mapNotNull { dir ->
            val file = File(dir, FILE_NAME)
            if (!file.isFile) return@mapNotNull null
            val text = runCatching { file.readText() }.getOrNull() ?: return@mapNotNull null
            if (text.isBlank()) return@mapNotNull null
            Skill.parseMarkdown(text, fallbackName = dir.name, source = Skill.SOURCE_USER)
                ?.let { it.copy(enabled = it.name !in disabled) }
        }.sortedBy { it.name }
    }

    /** 覆盖写入一个用户技能（内置技能不能写进来，调用方保证只对 user 源调用）。 */
    fun save(skill: Skill): Boolean {
        val name = sanitize(skill.name) ?: return false
        val dir = File(root, name)
        return runCatching {
            dir.mkdirs()
            File(dir, FILE_NAME).writeText(toMarkdown(skill.copy(name = name)))
            true
        }.getOrDefault(false)
    }

    /** 删除一个用户技能目录；不存在时返回 false。 */
    fun delete(name: String): Boolean {
        val dir = File(root, sanitize(name) ?: return false)
        if (!dir.isDirectory) return false
        return runCatching { dir.deleteRecursively() }.getOrDefault(false)
    }

    /**
     * 把技能包里的附带资源（scripts / references 等）写到 `files/skills/<name>/` 下；
     * 路径做穿越防护（不允许绝对路径与 `..`），返回成功写入的文件数。
     */
    fun saveResourceFiles(name: String, files: Map<String, ByteArray>): Int {
        val cleanName = sanitize(name) ?: return 0
        val dir = File(root, cleanName)
        val base = runCatching { dir.canonicalPath }.getOrNull() ?: return 0
        var written = 0
        for ((rel, data) in files) {
            val path = rel.replace('\\', '/').trim().trimStart('/')
            if (path.isEmpty() || path.split('/').any { it == ".." || it == "." || it.isEmpty() }) continue
            val target = File(dir, path)
            val canonical = runCatching { target.canonicalPath }.getOrNull() ?: continue
            if (!canonical.startsWith(base + File.separator)) continue
            val ok = runCatching {
                target.parentFile?.mkdirs()
                target.writeBytes(data)
                true
            }.getOrDefault(false)
            if (ok) written++
        }
        return written
    }

    /** 清掉技能目录里除 SKILL.md 外的所有附带资源（覆盖安装新包之前调用）。 */
    fun clearResourceFiles(name: String) {
        val dir = File(root, sanitize(name) ?: return)
        if (!dir.isDirectory) return
        runCatching {
            dir.listFiles()?.forEach { child ->
                if (child.isDirectory || child.name != FILE_NAME) child.deleteRecursively()
            }
        }
    }

    /** 技能目录里除 SKILL.md 外的附带资源（相对路径），用于界面提示。 */
    fun resourceFiles(name: String): List<String> {
        val dir = File(root, sanitize(name) ?: return emptyList())
        val base = runCatching { dir.canonicalPath }.getOrNull() ?: return emptyList()
        return runCatching {
            dir.walkTopDown()
                .filter { it.isFile && it.name != FILE_NAME }
                .map { it.canonicalPath.removePrefix(base + File.separator).replace('\\', '/') }
                .sorted()
                .toList()
        }.getOrDefault(emptyList())
    }

    /** 被禁用的技能名（内置与用户技能共用一份名单）。 */
    fun disabledNames(): Set<String> =
        prefs.getStringSet(KEY_DISABLED, emptySet()).orEmpty().toSet()

    fun disabledBuiltins(): Set<String> = disabledNames()

    /** 记录某个技能（内置或用户）的启用 / 禁用；用户技能不重写 SKILL.md，只改这份名单。 */
    fun setSkillEnabled(name: String, enabled: Boolean) = setBuiltinEnabled(name, enabled)

    fun setBuiltinEnabled(name: String, enabled: Boolean) {
        val disabled = disabledNames().toMutableSet()
        if (enabled) disabled.remove(name) else disabled.add(name)
        prefs.edit().putStringSet(KEY_DISABLED, disabled).apply()
    }

    /** 技能名只允许小写字母、数字、下划线与连字符，避免目录穿越与重名歧义。 */
    fun sanitize(name: String): String? = sanitizeName(name)

    fun toMarkdown(skill: Skill): String = toMarkdownText(skill)

    companion object {
        private const val PREFS = "vapor_skills"
        private const val KEY_DISABLED = "disabled_builtins"
        private const val FILE_NAME = "SKILL.md"

        /** 技能名只允许小写字母、数字、下划线与连字符，最长 48 字符；清洗后为空返回 null。 */
        fun sanitizeName(name: String): String? {
            val cleaned = name.trim().lowercase()
                .replace(Regex("[^a-z0-9_-]+"), "-")
                .trim('-')
            return cleaned.take(48).takeIf { it.isNotEmpty() }
        }

        /** 把技能序列化成 SKILL.md：front matter（name / description / allowed-tools / keywords）+ 正文。 */
        fun toMarkdownText(skill: Skill): String = buildString {
            appendLine("---")
            appendLine("name: ${skill.name}")
            appendLine("description: ${skill.description.replace('\n', ' ').trim()}")
            skill.allowedTools?.takeIf { it.isNotEmpty() }?.let { appendLine("allowed-tools: ${it.joinToString(", ")}") }
            skill.keywords.takeIf { it.isNotEmpty() }?.let { words ->
                appendLine("keywords: ${words.joinToString(", ") { it.replace('\n', ' ').trim() }}")
            }
            appendLine("---")
            appendLine()
            append(skill.body.trim())
            appendLine()
        }
    }
}