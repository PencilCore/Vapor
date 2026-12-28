// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import java.util.Base64
import java.util.zip.CRC32
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 角色扮演（酒馆卡）相关：世界书条目、用户人设、宏替换、世界书匹配、SillyTavern 角色卡解析与导出。
 * 只依赖 kotlinx.serialization 与 JDK 标准库，不碰 Android API。
 */

/** 世界书（Lorebook）条目：与 SillyTavern character_book 字段一一对应（常用子集）。 */
@Serializable
data class LoreEntry(
    val id: String = "",
    /** 条目备注名（列表里显示，不写进提示词）。 */
    val name: String = "",
    /** 主关键词：消息里出现任意一个即触发（constant 时忽略）。 */
    val keys: List<String> = emptyList(),
    /** 次关键词：配合 [secondaryLogic] 做二次过滤。 */
    val secondaryKeys: List<String> = emptyList(),
    /** and_any（任一命中）/ and_all（全部命中）/ not_all（非全部命中）/ not_any（全不命中）。 */
    val secondaryLogic: String = "and_any",
    val content: String = "",
    /** 常驻：不等关键词，每轮必注入。 */
    val constant: Boolean = false,
    val enabled: Boolean = true,
    val caseSensitive: Boolean = false,
    /** 插入顺序，小的先插。 */
    val order: Int = 100,
    /** before_char（角色设定前）/ after_char（角色设定后）/ at_depth（按深度插到对话末尾附近）。 */
    val position: String = POS_BEFORE_CHAR,
    /** position == at_depth 时的深度：0 紧贴最新一条用户消息之前。 */
    val depth: Int = 4,
    /** at_depth 时的角色：system / user / assistant。 */
    val role: String = "system",
    /** 触发概率 1–100：不足 100 时按「轮次种子 + 条目 id」确定性掷骰，同一轮重算不抖。 */
    val probability: Int = 100,
    /** 全词匹配：拉丁单词需整词命中（前后不是字母 / 数字 / 下划线）；CJK 关键词不受影响。 */
    val matchWholeWord: Boolean = false,
    /** 互斥分组：同组条目同轮只取排序最靠前的一条（空串 = 不分组）。 */
    val group: String = "",
    /** 本条目单独扫描最近多少条消息（0 = 使用人格的全局扫描深度）。 */
    val scanDepth: Int = 0,
) {
    companion object {
        const val POS_BEFORE_CHAR = "before_char"
        const val POS_AFTER_CHAR = "after_char"
        const val POS_AT_DEPTH = "at_depth"
        /** 正则关键词字面量：`/pattern/flags`（flags 支持 i / m / s）。 */
        val REGEX_KEY = Regex("^/(.*)/([a-zA-Z]*)$", RegexOption.DOT_MATCHES_ALL)
    }
}

/** 用户侧人设（{{user}}）：名字 + 一段自我描述，注入提示词，供角色卡与 {{user}} 宏使用；头像仅界面展示、不进提示词。 */
@Serializable
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
data class UserPersona(
    val name: String = "",
    val description: String = "",
    /** 头像：emoji 或 1–2 个字符；空串时回退为名字首字。 */
    val avatar: String = "",
    /** 头像图片路径（设置里选图裁剪后保存到应用私有目录）；非空时优先于 [avatar]。 */
    val avatarImage: String = "",
    /** 结构版本（见 VAPOR_USER_PERSONA_SCHEMA_VERSION）。旧存档没有此字段按 v0 读；保存时总是写出。 */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
    val schemaVersion: Int = VAPOR_USER_PERSONA_SCHEMA_VERSION,
) {
    val displayName: String get() = name.trim().ifEmpty { DEFAULT_NAME }

    companion object {
        const val DEFAULT_NAME = "用户"
    }
}

/**
 * 宏替换上下文：角色名、用户名、会话内变量。setvar/addvar 会写回 [vars]。
 * [deterministic] 为 true 时 `{{random}}` / `{{pick}}` / `{{roll}}` 按上下文与宏表达式哈希取稳定结果，
 * 用于进系统提示词的人格段——否则每次重算提示词都换一个值，既会抖动预览也会让前缀缓存失效。
 * 每轮动态附注（世界书 / 作者注释）仍用 false，保留真正的随机。
 */
class MacroContext(
    val charName: String,
    val userName: String,
    val vars: MutableMap<String, String> = mutableMapOf(),
    val now: Long = System.currentTimeMillis(),
    val deterministic: Boolean = false,
)

/** 酒馆宏：{{char}} / {{user}} / {{random}} / {{pick}} / {{roll}} / {{getvar}} / {{setvar}} / {{addvar}} 等。 */
object RoleplayMacros {
    private val MACRO = Regex("\\{\\{(.*?)\\}\\}", RegexOption.DOT_MATCHES_ALL)

    fun expand(text: String, ctx: MacroContext): String {
        if (!text.contains("{{")) return text
        var current = text
        repeat(4) {
            val next = MACRO.replace(current) { m -> eval(m.groupValues[1].trim(), ctx) }
            if (next == current) return next
            current = next
        }
        return current
    }

    private fun eval(expr: String, ctx: MacroContext): String {
        if (expr.isEmpty()) return ""
        if (expr.startsWith("//")) return ""
        val lower = expr.lowercase()
        if (lower == "char" || lower == "charname") return ctx.charName
        if (lower == "user") return ctx.userName
        if (lower == "newline") return "\n"
        if (lower == "trim") return ""
        if (lower == "time") return java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(ctx.now))
        if (lower == "date") return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(ctx.now))
        if (lower == "isodate") return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(ctx.now))
        if (lower == "isotime") return java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(ctx.now))
        // {{random:a,b,c}} / {{pick:a,b,c}}：随机挑一个（支持 :: 与 , 两种分隔）；确定性上下文按哈希稳定选取。
        if (lower.startsWith("random:") || lower.startsWith("pick:")) {
            val body = expr.substringAfter(':')
            val options = if (body.contains("::")) body.split("::") else body.split(",")
            val clean = options.map { it.trim() }.filter { it.isNotEmpty() }
            if (clean.isEmpty()) return ""
            return if (ctx.deterministic) {
                clean[(stableHash(ctx, expr) % clean.size).let { if (it < 0) it + clean.size else it }]
            } else {
                clean.random()
            }
        }
        if (lower.startsWith("roll:")) {
            return roll(expr.substringAfter(':').trim(), ctx, expr)
        }
        // 变量：{{setvar::name::value}} / {{getvar::name}} / {{addvar::name::n}}（global 版映射到同一会话变量表）。
        val parts = expr.split("::")
        if (parts.size >= 2) {
            val op = parts[0].trim().lowercase().removePrefix("global")
            val key = parts[1].trim()
            val value = if (parts.size >= 3) parts.drop(2).joinToString("::").trim() else ""
            when (op) {
                "setvar" -> {
                    ctx.vars[key] = expand(value, ctx)
                    return ""
                }
                "addvar" -> {
                    val cur = ctx.vars[key]?.toDoubleOrNull() ?: 0.0
                    val add = expand(value, ctx).toDoubleOrNull() ?: 0.0
                    val sum = cur + add
                    ctx.vars[key] = if (sum == sum.toLong().toDouble()) sum.toLong().toString() else sum.toString()
                    return ""
                }
                "getvar" -> return ctx.vars[key].orEmpty()
            }
        }
        return ""
    }

    private fun stableHash(ctx: MacroContext, expr: String): Int {
        val crc = CRC32()
        crc.update((ctx.charName + "\u0000" + ctx.userName + "\u0000" + expr).toByteArray(Charsets.UTF_8))
        return (crc.value and 0x7FFFFFFFL).toInt()
    }

    private fun roll(spec: String, ctx: MacroContext, expr: String): String {
        val dice = Regex("^(\\d*)d(\\d+)$", RegexOption.IGNORE_CASE).find(spec)
        if (dice != null) {
            val count = dice.groupValues[1].toIntOrNull()?.coerceIn(1, 100) ?: 1
            val sides = dice.groupValues[2].toIntOrNull()?.coerceIn(2, 100000) ?: 6
            if (ctx.deterministic) {
                val rnd = java.util.Random(stableHash(ctx, expr).toLong())
                return (1..count).sumOf { 1 + rnd.nextInt(sides) }.toString()
            }
            return (1..count).sumOf { (1..sides).random() }.toString()
        }
        val sides = spec.toIntOrNull()?.coerceIn(2, 100000) ?: return "0"
        if (ctx.deterministic) {
            val rnd = java.util.Random(stableHash(ctx, expr).toLong())
            return (1 + rnd.nextInt(sides)).toString()
        }
        return (1..sides).random().toString()
    }
}

/** 世界书匹配：按最近消息文本触发关键词条目，支持常驻、次关键词逻辑、正则、全词、概率、互斥分组、递归触发与字符预算。 */
object WorldInfoEngine {
    data class Result(
        val before: List<LoreEntry>,
        val after: List<LoreEntry>,
        val atDepth: List<LoreEntry>,
        val totalChars: Int,
        /** 通过匹配与概率掷骰、进入分组择优的总条数（含稍后被预算裁掉的）。 */
        val triggeredCount: Int = 0,
    ) {
        val isEmpty: Boolean get() = before.isEmpty() && after.isEmpty() && atDepth.isEmpty()
    }

    /**
     * 兼容入口：扫描文本已合并为一段（条目级 [LoreEntry.scanDepth] 不生效，按整段匹配）。
     * [seed] 用于概率掷骰：同轮重复计算（重试 / 预览）结果一致。
     */
    fun activate(entries: List<LoreEntry>, scanText: String, budgetChars: Int, seed: Int = 0): Result =
        activateSegments(entries, listOf(scanText), budgetChars, seed)

    /**
     * [segments] 为按时间顺序排列（旧 → 新）的扫描片段（最近消息 + 本轮输入）。
     * 条目配置了 `scanDepth > 0` 时只扫描最后 N 段；全局扫描深度由调用方先裁好 segments。
     */
    fun activateSegments(entries: List<LoreEntry>, segments: List<String>, budgetChars: Int, seed: Int = 0): Result {
        val usable = entries.filter { it.enabled && it.content.isNotBlank() }
        if (usable.isEmpty()) return Result(emptyList(), emptyList(), emptyList(), 0)
        val fullBase = segments.joinToString("\n")
        val active = LinkedHashMap<String, LoreEntry>()
        val recursionExtra = StringBuilder()
        // 递归扫描：新激活条目的正文并入扫描文本，最多 3 轮，避免互相触发的死循环。
        repeat(3) {
            var added = false
            usable.forEach { entry ->
                if (entry.id in active) return@forEach
                val base = if (entry.scanDepth > 0) {
                    segments.takeLast(entry.scanDepth.coerceIn(1, 50)).joinToString("\n")
                } else {
                    fullBase
                }
                val text = if (recursionExtra.isEmpty()) base else base + "\n" + recursionExtra
                if (matches(entry, text) && passesProbability(entry, seed)) {
                    active[entry.id] = entry
                    if (recursionExtra.isNotEmpty()) recursionExtra.append('\n')
                    recursionExtra.append(entry.content)
                    added = true
                }
            }
            if (!added) return@repeat
        }
        // 互斥分组：同组只保留排序最靠前（order 小，其次 id 小）的一条。
        val afterGroups = active.values.filter { entry ->
            val group = entry.group.trim()
            if (group.isEmpty()) {
                true
            } else {
                active.values
                    .filter { it.group.trim() == group }
                    .minWithOrNull(compareBy({ it.order }, { it.id }))?.id == entry.id
            }
        }
        // 预算裁剪：按插入顺序（order 小在前，同序按原列表顺序）累加，超预算的跳过。
        val budget = budgetChars.coerceAtLeast(200)
        val chosen = ArrayList<LoreEntry>()
        var used = 0
        afterGroups.sortedWith(compareBy({ it.order }, { it.id })).forEach { entry ->
            val len = entry.content.length
            if (used + len <= budget) {
                chosen += entry
                used += len
            }
        }
        val before = chosen.filter { it.position == LoreEntry.POS_BEFORE_CHAR }
        val after = chosen.filter { it.position == LoreEntry.POS_AFTER_CHAR }
        val atDepth = chosen.filter { it.position == LoreEntry.POS_AT_DEPTH }.sortedByDescending { it.depth }
        return Result(before, after, atDepth, used, afterGroups.size)
    }

    fun matches(entry: LoreEntry, text: String): Boolean {
        if (!entry.constant) {
            if (entry.keys.isEmpty() || entry.keys.none { matchesKey(entry, it, text) }) return false
        }
        if (entry.secondaryKeys.isEmpty()) return true
        val hits = entry.secondaryKeys.count { matchesKey(entry, it, text) }
        return when (entry.secondaryLogic) {
            "and_all" -> hits == entry.secondaryKeys.size
            "not_all" -> hits < entry.secondaryKeys.size
            "not_any" -> hits == 0
            else -> hits > 0
        }
    }

    /** 单个关键词 / 正则的命中判断；`/pattern/flags` 按正则解释，编译失败视为不命中。 */
    private fun matchesKey(entry: LoreEntry, rawKey: String, text: String): Boolean {
        val key = rawKey.trim()
        if (key.isEmpty()) return false
        val regexMatch = LoreEntry.REGEX_KEY.matchEntire(key)
        if (regexMatch != null) {
            val pattern = regexMatch.groupValues[1]
            val flags = regexMatch.groupValues[2]
            val options = buildSet {
                if ('i' in flags || !entry.caseSensitive) add(RegexOption.IGNORE_CASE)
                if ('m' in flags) add(RegexOption.MULTILINE)
                if ('s' in flags) add(RegexOption.DOT_MATCHES_ALL)
            }
            val regex = runCatching { Regex(pattern, options) }.getOrNull() ?: return false
            return regex.containsMatchIn(text)
        }
        if (entry.matchWholeWord) return containsWholeWord(text, key, ignoreCase = !entry.caseSensitive)
        return if (entry.caseSensitive) text.contains(key) else text.contains(key, ignoreCase = true)
    }

    /** 整词匹配：关键词前后都不能紧邻字母 / 数字 / 下划线（对 CJK 与符号等同普通子串）。 */
    private fun containsWholeWord(text: String, word: String, ignoreCase: Boolean): Boolean {
        var from = 0
        while (true) {
            val idx = text.indexOf(word, from, ignoreCase)
            if (idx < 0) return false
            if (!isWordChar(text.getOrNull(idx - 1)) && !isWordChar(text.getOrNull(idx + word.length))) return true
            from = idx + 1
        }
    }

    private fun isWordChar(c: Char?): Boolean = c != null && (c.isLetterOrDigit() || c == '_')

    /** 概率掷骰：`crc32(seed + 条目 id) % 100 < probability`，同轮稳定、不同轮独立。 */
    private fun passesProbability(entry: LoreEntry, seed: Int): Boolean {
        val probability = entry.probability.coerceIn(1, 100)
        if (probability >= 100) return true
        val crc = CRC32()
        crc.update(seed.toString().toByteArray(Charsets.UTF_8))
        crc.update('\u0000'.code)
        crc.update(entry.id.toByteArray(Charsets.UTF_8))
        return (crc.value % 100L).toInt() < probability
    }
}

/** SillyTavern 角色卡（PNG tEXt/iTXt 的 chara / ccv3 块，V1 / V2 / V3 JSON）解析与导出。 */
object CharacterCard {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 解析结果：直接对应 Persona 的各个字段（头像图片另存）。 */
    data class Parsed(
        val name: String = "",
        val description: String = "",
        val personality: String = "",
        val scenario: String = "",
        val firstMes: String = "",
        val alternateGreetings: List<String> = emptyList(),
        val examples: String = "",
        val systemPrompt: String = "",
        val postHistoryInstructions: String = "",
        val creator: String = "",
        val characterVersion: String = "",
        val tags: List<String> = emptyList(),
        val creatorNotes: String = "",
        val lorebook: List<LoreEntry> = emptyList(),
        val spec: String = "",
    ) {
        val isRoleplayCard: Boolean
            get() = firstMes.isNotBlank() || alternateGreetings.any { it.isNotBlank() } ||
                scenario.isNotBlank() || personality.isNotBlank() || lorebook.isNotEmpty() ||
                postHistoryInstructions.isNotBlank()
    }

    fun parseBytes(bytes: ByteArray, fileName: String): Parsed? {
        val isPng = bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()
        val text = if (isPng) extractPngCard(bytes) else String(bytes, Charsets.UTF_8)
        return text?.let(::parseJson)
    }

    fun parseJson(raw: String): Parsed? {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val spec = root.str("spec").orEmpty()
        val data = (root["data"] as? JsonObject) ?: root
        val name = data.str("name")?.trim().orEmpty()
        if (name.isEmpty() && data.str("description").isNullOrBlank()) return null
        val book = (data["character_book"] as? JsonObject)
        val entries = book?.get("entries")?.let(::parseEntries).orEmpty()
        val tags = (data["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        return Parsed(
            name = name,
            description = data.str("description").orEmpty(),
            personality = data.str("personality").orEmpty(),
            scenario = data.str("scenario").orEmpty(),
            firstMes = data.str("first_mes").orEmpty(),
            alternateGreetings = (data["alternate_greetings"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty(),
            examples = data.str("mes_example").orEmpty(),
            systemPrompt = data.str("system_prompt").orEmpty(),
            postHistoryInstructions = data.str("post_history_instructions").orEmpty(),
            creator = data.str("creator").orEmpty(),
            characterVersion = data.str("character_version").orEmpty(),
            tags = tags,
            creatorNotes = data.str("creator_notes").orEmpty(),
            lorebook = entries,
            spec = spec,
        )
    }

    private fun parseEntries(array: JsonElement): List<LoreEntry> {
        val items = when (array) {
            is JsonArray -> array.toList()
            is JsonObject -> array.values.toList()
            else -> emptyList()
        }
        return items.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val ext = obj["extensions"] as? JsonObject
            val keys = obj.stringList("keys").ifEmpty { obj.stringList("key") }
            val secondary = obj.stringList("secondary_keys").ifEmpty { obj.stringList("keysecondary") }
            val rawPos = obj.str("position")
            val extPos = ext?.get("position")?.intValue()
            val position = when {
                rawPos == LoreEntry.POS_AT_DEPTH || rawPos == "at_depth" -> LoreEntry.POS_AT_DEPTH
                rawPos == LoreEntry.POS_BEFORE_CHAR -> LoreEntry.POS_BEFORE_CHAR
                rawPos == LoreEntry.POS_AFTER_CHAR -> LoreEntry.POS_AFTER_CHAR
                extPos == 4 -> LoreEntry.POS_AT_DEPTH
                extPos == 2 || extPos == 3 -> LoreEntry.POS_AT_DEPTH
                extPos == 1 -> LoreEntry.POS_AFTER_CHAR
                else -> LoreEntry.POS_BEFORE_CHAR
            }
            val depth = ext?.get("depth")?.intValue() ?: obj["depth"]?.intValue() ?: 4
            val roleInt = ext?.get("role")?.intValue()
            val role = when (roleInt) {
                1 -> "user"
                2 -> "assistant"
                else -> obj.str("role") ?: "system"
            }
            val logic = when (ext?.get("selectiveLogic")?.intValue() ?: obj["selectiveLogic"]?.intValue()) {
                0 -> "and_any"
                1 -> "not_all"
                2 -> "not_any"
                3 -> "and_all"
                else -> "and_any"
            }
            LoreEntry(
                id = obj.str("id")?.takeIf { it.isNotBlank() } ?: "lore-${index + 1}",
                name = obj.str("comment").orEmpty().ifBlank { obj.str("name").orEmpty() },
                keys = keys,
                secondaryKeys = secondary,
                secondaryLogic = logic,
                content = obj.str("content").orEmpty(),
                constant = obj.bool("constant") ?: false,
                enabled = obj.bool("enabled") ?: true,
                caseSensitive = obj.bool("case_sensitive") ?: (obj.bool("caseSensitive") ?: false),
                order = obj.int("insertion_order") ?: (obj.int("order") ?: 100),
                position = position,
                depth = depth.coerceIn(0, 99),
                role = role,
                probability = obj.int("probability")?.takeIf { it in 1..100 } ?: 100,
                matchWholeWord = ext?.bool("match_whole_words") ?: (obj.bool("match_whole_word") ?: false),
                group = (ext?.str("group") ?: obj.str("group")).orEmpty().trim().take(40),
                scanDepth = (ext?.get("scan_depth")?.intValue() ?: obj["scanDepth"]?.intValue() ?: 0).coerceIn(0, 50),
            )
        }.filter { it.content.isNotBlank() || it.keys.isNotEmpty() }
    }

    /** 导出为 V2 角色卡 JSON（数据在 data 节点下，兼容 SillyTavern 导入）。 */
    fun buildV2Json(persona: Persona): String {
        val data = buildJsonObject {
            put("name", persona.name)
            put("description", listOf(persona.description, persona.prompt).filter { it.isNotBlank() }.joinToString("\n\n"))
            put("personality", persona.personality)
            put("scenario", persona.scenario)
            put("first_mes", persona.firstMes)
            put("mes_example", persona.examples)
            put("creator_notes", "")
            put("system_prompt", persona.systemPrompt)
            put("post_history_instructions", persona.postHistoryInstructions)
            put("alternate_greetings", buildJsonArray { persona.alternateGreetings.forEach { add(JsonPrimitive(it)) } })
            put("tags", buildJsonArray { persona.tags.forEach { add(JsonPrimitive(it)) } })
            put("creator", persona.creator)
            put("character_version", persona.characterVersion)
            put("extensions", buildJsonObject {})
            put(
                "character_book",
                buildJsonObject {
                    put("name", persona.name)
                    put(
                        "entries",
                        buildJsonArray {
                            persona.lorebook.forEachIndexed { index, entry ->
                                add(
                                    buildJsonObject {
                                        put("id", index)
                                        put("keys", buildJsonArray { entry.keys.forEach { add(JsonPrimitive(it)) } })
                                        put("secondary_keys", buildJsonArray { entry.secondaryKeys.forEach { add(JsonPrimitive(it)) } })
                                        put("comment", entry.name)
                                        put("content", entry.content)
                                        put("constant", entry.constant)
                                        put("selective", entry.secondaryKeys.isNotEmpty())
                                        put("insertion_order", entry.order)
                                        put("enabled", entry.enabled)
                                        put("position", if (entry.position == LoreEntry.POS_AFTER_CHAR) "after_char" else "before_char")
                                        put("case_sensitive", entry.caseSensitive)
                                        put(
                                            "extensions",
                                            buildJsonObject {
                                                put("position", if (entry.position == LoreEntry.POS_AT_DEPTH) 4 else if (entry.position == LoreEntry.POS_AFTER_CHAR) 1 else 0)
                                                put("depth", entry.depth)
                                                put("role", when (entry.role) { "user" -> 1; "assistant" -> 2; else -> 0 })
                                                put("selectiveLogic", when (entry.secondaryLogic) { "not_all" -> 1; "not_any" -> 2; "and_all" -> 3; else -> 0 })
                                                put("probability", entry.probability)
                                                put("match_whole_words", entry.matchWholeWord)
                                                put("group", entry.group)
                                                put("scan_depth", entry.scanDepth)
                                            },
                                        )
                                    },
                                )
                            }
                        },
                    )
                },
            )
        }
        val root = buildJsonObject {
            put("spec", "chara_card_v2")
            put("spec_version", "2.0")
            put("data", data)
        }
        return root.toString()
    }

    /** 从 PNG 的 tEXt / iTXt 块里读出 chara（或 ccv3）角色卡文本。 */
    fun extractPngCard(bytes: ByteArray): String? {
        if (bytes.size < 8 || !bytes.copyOfRange(0, 8).contentEquals(PNG_SIG)) return null
        var pos = 8
        var fallback: String? = null
        while (pos + 12 <= bytes.size) {
            val len = readIntBE(bytes, pos)
            if (len < 0 || pos + 12 + len > bytes.size) break
            val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
            val start = pos + 8
            if (type == "tEXt" || type == "iTXt") {
                val data = bytes.copyOfRange(start, start + len)
                val zero = indexOfZero(data, 0)
                if (zero > 0) {
                    val keyword = String(data, 0, zero, Charsets.ISO_8859_1)
                    val rawText = if (type == "tEXt") {
                        String(data, zero + 1, data.size - zero - 1, Charsets.ISO_8859_1)
                    } else {
                        // iTXt: keyword\0 compressionFlag(1) compressionMethod(1) lang\0 translated\0 text
                        var i = zero + 3
                        val langEnd = indexOfZero(data, i).takeIf { it >= 0 } ?: continue
                        i = langEnd + 1
                        val transEnd = indexOfZero(data, i).takeIf { it >= 0 } ?: continue
                        i = transEnd + 1
                        String(data, i, data.size - i, Charsets.UTF_8)
                    }
                    if (keyword == "chara" || keyword == "ccv3") {
                        val decoded = runCatching {
                            String(Base64.getMimeDecoder().decode(rawText.trim()), Charsets.UTF_8)
                        }.getOrNull() ?: continue
                        // ccv3 优先；chara 先记下，没有 ccv3 时用它。
                        if (keyword == "ccv3") return decoded
                        if (fallback == null) fallback = decoded
                    }
                }
            }
            pos += 12 + len
        }
        return fallback
    }

    /** 把角色卡 JSON 作为 chara tEXt 块写进 PNG（先清掉旧的角色卡块，再插在 IHDR 之后）。 */
    fun embedInPng(png: ByteArray, cardJson: String): ByteArray {
        if (png.size < 33 || !png.copyOfRange(0, 8).contentEquals(PNG_SIG)) return png
        val out = java.io.ByteArrayOutputStream()
        out.write(PNG_SIG)
        // 第一块必须是 IHDR：原样写入。
        val ihdrLen = readIntBE(png, 8)
        val ihdrEnd = (8 + 12 + ihdrLen).coerceAtMost(png.size)
        out.write(png, 8, ihdrEnd - 8)
        // 新 chara 块紧跟 IHDR。
        val encoded = Base64.getEncoder().encodeToString(cardJson.toByteArray(Charsets.UTF_8))
        val payload = ("chara" + "\u0000" + encoded).toByteArray(Charsets.ISO_8859_1)
        val chunk = ByteArray(12 + payload.size)
        writeIntBE(chunk, 0, payload.size)
        "tEXt".toByteArray(Charsets.US_ASCII).copyInto(chunk, 4)
        payload.copyInto(chunk, 8)
        val crc = CRC32().apply { update(chunk, 4, 4 + payload.size) }
        writeIntBE(chunk, 8 + payload.size, crc.value.toInt())
        out.write(chunk)
        // 其余块原样拷贝，跳过旧的 chara / ccv3 文本块，避免重复。
        var pos = ihdrEnd
        while (pos + 12 <= png.size) {
            val len = readIntBE(png, pos)
            if (len < 0 || pos + 12 + len > png.size) break
            val type = String(png, pos + 4, 4, Charsets.US_ASCII)
            var skip = false
            if (type == "tEXt" || type == "iTXt") {
                val data = png.copyOfRange(pos + 8, pos + 8 + len)
                val zero = indexOfZero(data, 0)
                if (zero > 0) {
                    val keyword = String(data, 0, zero, Charsets.ISO_8859_1)
                    if (keyword == "chara" || keyword == "ccv3") skip = true
                }
            }
            if (!skip) out.write(png, pos, 12 + len)
            pos += 12 + len
        }
        return out.toByteArray()
    }

    private val PNG_SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private fun indexOfZero(bytes: ByteArray, from: Int): Int {
        var i = from.coerceAtLeast(0)
        while (i < bytes.size) {
            if (bytes[i] == 0.toByte()) return i
            i++
        }
        return -1
    }

    private fun readIntBE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun writeIntBE(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.int(key: String): Int? = this[key]?.intValue()
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonElement.intValue(): Int? = (this as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toInt() }
    private fun JsonObject.stringList(key: String): List<String> =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }?.filter { it.isNotEmpty() }.orEmpty()
}