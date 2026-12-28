// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** A markdown skill (SKILL.md style): short description for skill search, full body loaded on demand. */
data class Skill(
    val name: String,
    val description: String,
    val body: String,
    val allowedTools: List<String>? = null,
    /** builtin = 随包内置（只读，可禁用）；user = 用户导入 / 自建。 */
    val source: String = SOURCE_BUILTIN,
    /** 被禁用的技能不进技能检索，也不能被 load_skill 读取。 */
    val enabled: Boolean = true,
    /** 额外搜索关键词（别名 / 中文说法 / 同义词）：系统提示不放技能索引，靠这些词让 tool_search 命中。 */
    val keywords: List<String> = emptyList(),
) {
    companion object {
        const val SOURCE_BUILTIN = "builtin"
        const val SOURCE_USER = "user"

        /**
         * Parse a SKILL.md document with optional front matter:
         *
         * ```
         * ---
         * name: example
         * description: one-line summary
         * allowed-tools: get_time, tool_search
         * keywords: 示例, example
         * ---
         * # Body ...
         * ```
         */
        fun parseMarkdown(text: String, fallbackName: String = "skill", source: String = SOURCE_USER): Skill {
            val normalized = text.replace("\r\n", "\n")
            if (normalized.startsWith("---\n")) {
                val end = normalized.indexOf("\n---", 4)
                if (end > 0) {
                    val front = normalized.substring(4, end).lines()
                    val body = normalized.substring(end + 4).trimStart('\n', '-', ' ')
                    val fields = mutableMapOf<String, String>()
                    for (line in front) {
                        val idx = line.indexOf(':')
                        if (idx <= 0) continue
                        val key = line.substring(0, idx).trim().lowercase()
                        val value = line.substring(idx + 1).trim().trim('"', '\'')
                        fields[key] = value
                    }
                    val name = fields["name"]?.takeIf { it.isNotBlank() } ?: fallbackName
                    val description = fields["description"].orEmpty()
                    val allowed = fields["allowed-tools"]
                        ?.split(',', ' ')
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        ?.takeIf { it.isNotEmpty() }
                    val keywords = splitSkillKeywords(fields["keywords"]).orEmpty()
                    return Skill(
                        name = name,
                        description = description,
                        body = body.trim().ifBlank { normalized.trim() },
                        allowedTools = allowed,
                        source = source,
                        keywords = keywords,
                    )
                }
            }
            return Skill(fallbackName, "", normalized.trim(), source = source)
        }

        /** 把逗号 / 分号分隔的关键词串拆成列表（保留短语里的空格，例如 "usage cost"）。 */
        fun splitSkillKeywords(raw: String?): List<String>? = raw
            ?.split(',', '，', ';', '；', '\n')
            ?.map { it.trim().trim('"', '\'') }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() }
    }
}

class SkillCatalog(initial: List<Skill> = emptyList()) {
    private val lock = Any()
    private val skills = LinkedHashMap<String, Skill>()

    init {
        initial.forEach { register(it) }
    }

    fun register(skill: Skill) {
        synchronized(lock) { skills[skill.name] = skill }
    }

    fun unregister(name: String) {
        synchronized(lock) { skills.remove(name) }
    }

    fun get(name: String): Skill? = synchronized(lock) { skills[name] }

    fun all(): List<Skill> = synchronized(lock) { skills.values.toList() }

    /** 已启用的技能：只有它们参与技能检索并可被 load_skill 读取。 */
    fun enabled(): List<Skill> = synchronized(lock) { skills.values.filter { it.enabled } }

    /** 启用 / 禁用某个技能；技能不存在时返回 false。 */
    fun setEnabled(name: String, enabled: Boolean): Boolean = synchronized(lock) {
        val current = skills[name] ?: return false
        skills[name] = current.copy(enabled = enabled)
        true
    }

    /**
     * Full index lines: only injected into the system prompt when tool_search is disabled
     * (no other way to discover skills). With tool_search on, skills are found on demand via [search].
     */
    fun indexText(): String = enabled().joinToString("\n") { "- ${it.name}: ${it.description}" }

    /**
     * Keyword search over enabled skills (name / keywords / description), mirrors tool_search's
     * keyword pass. An empty or blank query returns an empty list — never the whole catalogue.
     */
    fun search(query: String, limit: Int = DEFAULT_SEARCH_RESULTS): List<Skill> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val terms = toolQueryTopics(clean)
        if (terms.isEmpty()) return emptyList()
        val lowerQuery = clean.lowercase()
        return enabled()
            .map { skill -> skill to skillKeywordScore(skill, terms, lowerQuery) }
            .filter { it.second > 0.0 }
            .sortedWith(
                compareByDescending<Pair<Skill, Double>> { it.second }
                    .thenBy { it.first.name },
            )
            .take(limit.coerceIn(1, MAX_SEARCH_RESULTS))
            .map { it.first }
    }

    /**
     * Hint block appended to tool_search results for the matching skills (name + one-line summary,
     * pointing at load_skill). Returns null when nothing matches.
     */
    fun searchHints(query: String, limit: Int = DEFAULT_SEARCH_RESULTS): String? {
        val hits = search(query, limit)
        if (hits.isEmpty()) return null
        return buildString {
            append("Matching skills (call load_skill with the name to load the full instructions):\n")
            hits.forEach { skill ->
                append("- ").append(skill.name)
                val summary = briefMeaningfulLine(skill.description)
                if (summary.isNotEmpty()) append(": ").append(summary)
                append('\n')
            }
        }.trimEnd()
    }

    /** Tool the model calls to load a skill body into the conversation. */
    fun createLoadTool(): AgentTool = AgentTool(
        name = "load_skill",
        description = "Load the full instructions of a skill by name. Skills are not listed in the prompt: " +
            "find a matching skill with tool_search (short keyword), then call this with its name.",
        label = "Load skill",
        parameters = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "name",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Skill name returned by tool_search")
                        },
                    )
                },
            )
            put("required", buildJsonArray { add(JsonPrimitive("name")) })
        },
    ) { _, params, _, _ ->
        val name = ((params as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val skill = get(name)
        if (skill == null) {
            AgentToolResult<Any?>(
                content = listOf(
                    TextContent("Unknown skill: $name. Available: ${enabled().joinToString(", ") { it.name }}"),
                ),
                isError = true,
            )
        } else if (!skill.enabled) {
            AgentToolResult<Any?>(
                content = listOf(
                    TextContent("Skill $name is disabled. Available: ${enabled().joinToString(", ") { it.name }}"),
                ),
                isError = true,
            )
        } else {
            AgentToolResult<Any?>(content = listOf(TextContent(skill.body)))
        }
    }

    companion object {
        const val DEFAULT_SEARCH_RESULTS = 3
        const val MAX_SEARCH_RESULTS = 10
    }
}

/** 分层权重与 toolKeywordMatch 同口径：名称 > keywords 别名 > 描述；中文别名再补一层按字覆盖。 */
private fun skillKeywordScore(skill: Skill, terms: List<String>, lowerQuery: String): Double {
    val name = skill.name.lowercase()
    val keywords = skill.keywords.map { it.lowercase() }.filter { it.isNotBlank() }
    val description = skill.description.lowercase()
    var score = 0.0
    for (term in terms) {
        score += when {
            name.contains(term) -> 3.0
            keywords.any { it.contains(term) || term.contains(it) } -> 2.5
            description.contains(term) -> 0.5
            else -> 0.0
        }
    }
    // 中文查询会被拆成二字窗口（「帮我记一笔账」拆不出「记账」），所以对中文别名再看字覆盖：
    // 至少三分之二的字出现在查询里就算命中（如别名「记账」命中「帮我记一笔账」，而「日报」不会误中）。
    for (kw in keywords) {
        val cjk = kw.filter { it.code > 0x2E80 }
        if (cjk.length < 2) continue
        val hit = cjk.count { lowerQuery.contains(it) }
        if (hit * 3 >= cjk.length * 2) score += 2.0
    }
    return score
}

/** SKILL.md description 常是一整句：取第一行，按句号截断并限长，用作 tool_search 结果里的一行简述。 */
internal fun briefMeaningfulLine(text: String): String {
    val raw = text.trim()
    if (raw.isEmpty()) return ""
    val line = raw.lineSequence().firstOrNull().orEmpty().trim()
    val cut = line.indexOfFirst { it == '。' || it == '.' || it == ';' || it == '；' }
    val first = if (cut in 12 until line.length) line.substring(0, cut + 1) else line
    return if (first.length > 140) first.take(139) + "…" else first
}