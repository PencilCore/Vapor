// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import studio.unl.vapor.i18n.VaporI18n

/**
 * 人格存档（personas_json 每条、user_persona_json）的结构版本。
 * - v0 = 没有 schemaVersion 字段的旧存档，字段与 v1 兼容；
 * - v1 = 当前版本。改字段 / 改语义时 +1，并在 PersonaStore 的迁移函数里补升级步骤。
 */
const val VAPOR_PERSONA_SCHEMA_VERSION = 1
/** v1 = 仅名字 / 自述；v2 = 增加用户头像字段（avatar / avatarImage，旧档缺省为空）。 */
const val VAPOR_USER_PERSONA_SCHEMA_VERSION = 2
const val VAPOR_PERSONA_OVERRIDES_SCHEMA_VERSION = 1

/**
 * 一个人格：名字 + 头像 + 一句话简介 + 风格标签 + 人格设定正文 + 可选对话示例。
 * - [description] 展示在列表里，也会并进系统提示词；
 * - [prompt] 是写入系统提示词的正文；
 * - [tags] 是语气关键词（如「温柔」「简洁」），列表展示用，也会作为 Voice 行写进提示词；
 * - [examples] 是几轮示范对话，附在设定后面帮助模型抓住口吻；
 * - [pinned] 置顶后会排在人格列表与下拉菜单的最前面。
 * 内置的「默认人格」不在人格列表里：会话不绑定任何人格（personaId = null，或空会话未选待选人格）时显示为「默认人格」。
 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class Persona(
    val id: String,
    val name: String,
    val description: String = "",
    val prompt: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    /** 头像：emoji 或 1–2 个字符；空串时回退为名字首字。 */
    val avatar: String = "",
    /** 风格标签（最多 [PersonaStore.MAX_TAGS] 个），展示在列表里，也会作为语气关键词写进提示词。 */
    val tags: List<String> = emptyList(),
    /** 对话示例（「用户：… / 你：…」的几轮示范，选填），一并写进提示词。 */
    val examples: String = "",
    /** 置顶：在人格列表与下拉菜单里排在前面。 */
    val pinned: Boolean = false,
    /** 人格分类（如「角色扮演」「助手」「学习」），为空时归「助手」。 */
    val category: String = "",
    // ---- 酒馆卡扩展字段（全部有默认值，旧存档原样可读；不再有独立的角色扮演模式） ----
    /** 性格（角色卡 personality）。 */
    val personality: String = "",
    /** 场景（角色卡 scenario）：故事发生在哪里、当前处境。 */
    val scenario: String = "",
    /** 开场白（角色卡 first_mes）：绑定该人格新建对话时自动作为第一条角色消息出现。 */
    val firstMes: String = "",
    /** 备选开场白（alternate_greetings）：与开场白一起构成可滑动的多个开场分支。 */
    val alternateGreetings: List<String> = emptyList(),
    /** 角色卡自带的系统提示词（system_prompt）；非空时附在角色设定前面。 */
    val systemPrompt: String = "",
    /** 历史后置指令（post_history_instructions）：每轮附在用户消息末尾，靠近生成位置。 */
    val postHistoryInstructions: String = "",
    /** 作者注释（Author's Note）：每轮注入的一段话。 */
    val authorNote: String = "",
    /** 作者注释深度：插在距离最新消息多少条的位置（0 = 紧贴最新消息）。 */
    val authorNoteDepth: Int = 4,
    /** 世界书条目（character_book）。 */
    val lorebook: List<LoreEntry> = emptyList(),
    /** 世界书扫描最近多少条对话消息。 */
    val loreScanDepth: Int = 4,
    /** 世界书每轮注入的字符预算。 */
    val loreBudgetChars: Int = 4000,
    /** 头像图片（导入角色卡时保存到应用私有目录的 PNG 路径）；为空时回退到 emoji 头像。 */
    val avatarImage: String = "",
    /** 角色卡作者（character card creator）。 */
    val creator: String = "",
    /** 角色卡版本（character_version）。 */
    val characterVersion: String = "",
    /** 结构版本（见 [VAPOR_PERSONA_SCHEMA_VERSION]）。旧存档没有此字段按 v0 读；保存时总是写出。 */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
    val schemaVersion: Int = VAPOR_PERSONA_SCHEMA_VERSION,
)

/** 内置人格模板：既是「预设人格」（可直接选用），也是新建人格时一键套用的模板。 */
data class PersonaPreset(
    val id: String,
    val name: String,
    val avatar: String,
    val description: String,
    val tags: List<String>,
    val prompt: String,
    val examples: String,
)

/**
 * 用户对预设人格写的覆盖提示词，以及一份全局覆盖提示词。
 * 两者都独立于内置预设原文存档：预设本身保持只读，覆盖随时可以清空回到预设原文。
 * - [presetPrompts]：预设 id（如 "tutor"）→ 覆盖提示词；只对该预设人格生效。
 * - [globalPrompt]：全局覆盖提示词；对所有会话、所有人格（含默认人格）生效，冲突时优先级最高。
 */
@Serializable
data class PersonaOverrides(
    val presetPrompts: Map<String, String> = emptyMap(),
    val globalPrompt: String = "",
    /** 结构版本（见 [VAPOR_PERSONA_OVERRIDES_SCHEMA_VERSION]）。旧存档没有此字段按 v0 读；保存时总是写出。 */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
    val schemaVersion: Int = VAPOR_PERSONA_OVERRIDES_SCHEMA_VERSION,
)

/** 人格列表的本地持久化：JSON 存 SharedPreferences，首次使用为空列表（只有内置默认人格）。 */
class PersonaStore(context: Context) {
    private val prefs = context.getSharedPreferences("vapor_personas", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<Persona> {
        val raw = prefs.getString(KEY_PERSONAS, null) ?: return emptyList()
        val list = decodePersonas(raw)
        if (list == null) {
            archiveCorruptPersonas(KEY_PERSONAS, raw)
            return emptyList()
        }
        return list
            .filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .distinctBy { it.id }
            .map { persona ->
                persona.copy(
                    avatar = normalizeAvatar(persona.avatar),
                    tags = normalizeTags(persona.tags),
                    category = normalizeCategory(persona.category),
                    lorebook = normalizeLore(persona.lorebook),
                    loreScanDepth = persona.loreScanDepth.coerceIn(1, 50),
                    loreBudgetChars = persona.loreBudgetChars.coerceIn(200, 100_000),
                    authorNoteDepth = persona.authorNoteDepth.coerceIn(0, 99),
                )
            }
    }

    fun save(personas: List<Persona>) {
        prefs.edit().putString(KEY_PERSONAS, json.encodeToString(personas)).apply()
    }

    /** 用户侧人设（{{user}}）：全局一份，不随人格切换。 */
    fun loadUserPersona(): UserPersona {
        val raw = prefs.getString(KEY_USER_PERSONA, null) ?: return UserPersona()
        return decodeUserPersona(raw)
            ?: run {
                archiveCorruptPersonas(KEY_USER_PERSONA, raw)
                UserPersona()
            }
    }

    /** 按 schemaVersion 逐条升级后解码人格列表；单条版本高于当前代码或 JSON 不合法时整体返回 null（留档，不覆盖）。 */
    private fun decodePersonas(raw: String): List<Persona>? = runCatching {
        val array = json.parseToJsonElement(raw) as? JsonArray ?: return@runCatching null
        val upgraded = JsonArray(array.map { element ->
            val obj = element as? JsonObject ?: return@runCatching null
            val version = (obj["schemaVersion"] as? JsonPrimitive)?.intOrNull ?: 0
            if (version > VAPOR_PERSONA_SCHEMA_VERSION) return@runCatching null
            migratePersonaJson(obj, version)
        })
        json.decodeFromJsonElement<List<Persona>>(upgraded)
    }.getOrNull()

    private fun decodeUserPersona(raw: String): UserPersona? = runCatching {
        val obj = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
        val version = (obj["schemaVersion"] as? JsonPrimitive)?.intOrNull ?: 0
        if (version > VAPOR_USER_PERSONA_SCHEMA_VERSION) return@runCatching null
        var current = obj
        if (version < 1) current = JsonObject(current + ("schemaVersion" to JsonPrimitive(1)))
        if (version < 2) current = JsonObject(current + ("schemaVersion" to JsonPrimitive(2)))
        json.decodeFromJsonElement<UserPersona>(current)
    }.getOrNull()

    /** 人格对象跨版本升级：v0 → v1 仅补版本号；以后每升一版在这里追加 `if (fromVersion < N) { ... }`。 */
    @Suppress("UNUSED_PARAMETER")
    private fun migratePersonaJson(source: JsonObject, fromVersion: Int): JsonObject {
        var current = source
        if (fromVersion < 1) current = JsonObject(current + ("schemaVersion" to JsonPrimitive(1)))
        return current
    }

    fun saveUserPersona(persona: UserPersona) {
        prefs.edit().putString(KEY_USER_PERSONA, json.encodeToString(normalizeUserPersona(persona))).apply()
    }

    /** 预设人格的覆盖提示词 + 全局覆盖提示词（与人格存档同一份 SharedPreferences）。解码失败原文留档、不静默覆盖。 */
    fun loadOverrides(): PersonaOverrides {
        val raw = prefs.getString(KEY_OVERRIDES, null) ?: return PersonaOverrides()
        return decodeOverrides(raw)
            ?: run {
                archiveCorruptPersonas(KEY_OVERRIDES, raw)
                PersonaOverrides()
            }
    }

    private fun decodeOverrides(raw: String): PersonaOverrides? = runCatching {
        val obj = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
        val version = (obj["schemaVersion"] as? JsonPrimitive)?.intOrNull ?: 0
        if (version > VAPOR_PERSONA_OVERRIDES_SCHEMA_VERSION) return@runCatching null
        val current = if (version < 1) JsonObject(obj + ("schemaVersion" to JsonPrimitive(1))) else obj
        json.decodeFromJsonElement<PersonaOverrides>(current)
    }.getOrNull()

    fun saveOverrides(overrides: PersonaOverrides) {
        prefs.edit().putString(KEY_OVERRIDES, json.encodeToString(overrides)).apply()
    }

    /** 用户改过的「默认人格」自定义设定；null = 出厂默认（不附加额外设定）。存档与人格列表同格式（单元素数组），损坏时留档并回到出厂默认。 */
    fun loadDefaultPersona(): Persona? {
        val raw = prefs.getString(KEY_DEFAULT_PERSONA, null) ?: return null
        val list = decodePersonas(raw)
        if (list == null) {
            archiveCorruptPersonas(KEY_DEFAULT_PERSONA, raw)
            return null
        }
        val persona = list.firstOrNull() ?: return null
        val clean = normalizeDefaultPersona(persona)
        return clean.takeIf { hasDefaultPersonaContent(it) }
    }

    fun saveDefaultPersona(persona: Persona?) {
        if (persona == null) {
            prefs.edit().remove(KEY_DEFAULT_PERSONA).apply()
            return
        }
        prefs.edit().putString(KEY_DEFAULT_PERSONA, json.encodeToString(listOf(normalizeDefaultPersona(persona)))).apply()
    }

    /** 存档读不出来时：原文另存为 `<key>.corrupt.<时间戳>`（同内容只留一份），首次留档时提示一次；不覆盖原键。 */
    private fun archiveCorruptPersonas(key: String, raw: String) {
        if (prefs.archiveCorruptValue(key, raw)) {
            DataRecoveryNotice.report(
                VaporI18n.t(
                    "人格数据读取失败，原始内容已备份，本次使用默认人格",
                    "Saved personas could not be read. The original data was backed up; defaults are in use for now.",
                ),
            )
        }
    }

    companion object {
        /** 没有绑定人格时顶栏显示的默认名字。 */
        const val DEFAULT_NAME = "默认人格"
        /** 自定义默认人格存档的固定 id（不进入 personas 列表，也不占用待选人格 id）。 */
        const val DEFAULT_PERSONA_ID = "default"
        const val MAX_NAME_LENGTH = 16
        const val MAX_DESCRIPTION_LENGTH = 60
        const val MAX_AVATAR_LENGTH = 4
        const val MAX_TAGS = 4
        private const val KEY_PERSONAS = "personas_json"
        private const val KEY_USER_PERSONA = "user_persona_json"
        private const val KEY_OVERRIDES = "persona_overrides_json"
        private const val KEY_DEFAULT_PERSONA = "default_persona_json"

        /** 预设人格（内置只读）的虚拟 personaId 前缀：如 "preset:tutor" 即预设 tutor。 */
        const val PRESET_ID_PREFIX = "preset:"

        /** 预设人格在筛选与分类展示里的归类名。 */
        const val PRESET_CATEGORY = "预设"

        /** 某个内置预设对应的可选人格 id。 */
        fun presetPersonaId(presetId: String): String = PRESET_ID_PREFIX + presetId

        /** [personaId] 是预设人格 id 时返回对应的预设 id，否则返回 null。 */
        fun presetIdOf(personaId: String?): String? =
            personaId?.trim()
                ?.takeIf { it.startsWith(PRESET_ID_PREFIX) }
                ?.removePrefix(PRESET_ID_PREFIX)
                ?.takeIf { it.isNotEmpty() }

        fun isPresetPersona(personaId: String?): Boolean = presetIdOf(personaId) != null

        /** 按预设 id 找内置预设。 */
        fun presetById(presetId: String?): PersonaPreset? =
            presetId?.let { id -> PRESETS.firstOrNull { it.id == id } }

        /** 把内置预设转成可直接选用的人格对象（id 走 "preset:" 命名空间，不会和用户人格撞 id）。 */
        fun presetPersona(preset: PersonaPreset): Persona = Persona(
            id = presetPersonaId(preset.id),
            name = preset.name,
            description = preset.description,
            prompt = preset.prompt,
            avatar = preset.avatar,
            tags = preset.tags,
            examples = preset.examples,
            category = PRESET_CATEGORY,
        )

        /** 全部内置预设人格（按 [PRESETS] 原顺序）。 */
        fun presetPersonas(): List<Persona> = PRESETS.map { presetPersona(it) }

        /** 旧版简介只有 60 字上限；角色卡简介很长，编辑时不再截断。 */
        fun normalizeUserPersona(persona: UserPersona): UserPersona = UserPersona(
            name = persona.name.trim().take(24),
            description = persona.description.trim(),
            avatar = normalizeAvatar(persona.avatar),
            avatarImage = persona.avatarImage.trim(),
        )

        /**
         * 默认人格自定义设定的规范化：名字固定「默认人格」、id 固定；只保留普通人格的展示与设定字段，
         * 酒馆卡扩展字段一律清空。
         */
        fun normalizeDefaultPersona(persona: Persona): Persona = persona.copy(
            id = DEFAULT_PERSONA_ID,
            name = DEFAULT_NAME,
            description = persona.description.trim(),
            avatar = normalizeAvatar(persona.avatar),
            tags = normalizeTags(persona.tags),
            prompt = persona.prompt.trim(),
            examples = persona.examples.trim(),
            pinned = false,
            category = "",
            personality = "",
            scenario = "",
            firstMes = "",
            alternateGreetings = emptyList(),
            systemPrompt = "",
            postHistoryInstructions = "",
            authorNote = "",
            authorNoteDepth = 4,
            lorebook = emptyList(),
            loreScanDepth = 4,
            loreBudgetChars = 4000,
            avatarImage = "",
            creator = "",
            characterVersion = "",
        )

        /** 默认人格是否写了任何自定义内容：全空视为没改过（按出厂默认处理，不注入人格段）。 */
        fun hasDefaultPersonaContent(persona: Persona): Boolean =
            persona.avatar.isNotBlank() ||
                persona.description.isNotBlank() ||
                persona.tags.isNotEmpty() ||
                persona.prompt.isNotBlank() ||
                persona.examples.isNotBlank()

        /** 世界书条目规范化：补 id、去重、裁剪明显非法的数值。 */
        fun normalizeLore(raw: List<LoreEntry>): List<LoreEntry> {
            val used = HashSet<String>()
            return raw.mapIndexedNotNull { index, entry ->
                val content = entry.content.trim()
                val keys = entry.keys.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                if (content.isEmpty() && keys.isEmpty()) return@mapIndexedNotNull null
                var id = entry.id.trim().ifEmpty { "lore-${index + 1}" }
                var seq = 1
                while (!used.add(id)) { id = "lore-${index + 1}-${seq++}" }
                entry.copy(
                    id = id,
                    name = entry.name.trim(),
                    keys = keys,
                    secondaryKeys = entry.secondaryKeys.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                    content = content,
                    order = entry.order,
                    depth = entry.depth.coerceIn(0, 99),
                    probability = entry.probability.coerceIn(1, 100),
                    matchWholeWord = entry.matchWholeWord,
                    group = entry.group.trim().take(40),
                    scanDepth = entry.scanDepth.coerceIn(0, 50),
                    role = if (entry.role in setOf("system", "user", "assistant")) entry.role else "system",
                    position = if (entry.position in setOf(LoreEntry.POS_BEFORE_CHAR, LoreEntry.POS_AFTER_CHAR, LoreEntry.POS_AT_DEPTH)) entry.position else LoreEntry.POS_BEFORE_CHAR,
                )
            }
        }

        /** 编辑弹层里可一键选中的分类。 */
        val CATEGORY_OPTIONS: List<String> = listOf("角色扮演", "助手", "学习", "工作", "生活")

        /** 人格的实际分类：手填分类优先，未填时归「助手」。 */
        fun categoryOf(persona: Persona): String =
            persona.category.trim().ifBlank { "助手" }

        fun normalizeCategory(raw: String): String = raw.trim().take(12)

        /** 编辑弹层里可一键选中的风格标签。 */
        val TAG_OPTIONS: List<String> = listOf(
            "温柔", "幽默", "严谨", "简洁", "毒舌", "鼓励",
            "沉稳", "脑洞", "专业", "口语化", "耐心", "犀利",
        )

        fun normalizeAvatar(raw: String): String = raw.trim().take(MAX_AVATAR_LENGTH)

        fun normalizeTags(raw: List<String>): List<String> =
            raw.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_TAGS)

        /** 稳定排序：置顶的人格排前面，其余保持原有先后。 */
        fun orderPersonas(list: List<Persona>): List<Persona> =
            list.sortedBy { if (it.pinned) 0 else 1 }

        /**
         * 在 [base] 基础上生成一个不与「默认人格」及 [personas] 现有名字冲突的名字：
         * 冲突时追加「 2」「 3」…，并保证不超过 [MAX_NAME_LENGTH]。
         */
        fun uniqueName(base: String, personas: List<Persona>): String {
            val cleaned = base.trim().ifBlank { "未命名人格" }.take(MAX_NAME_LENGTH)
            fun taken(candidate: String): Boolean =
                candidate == DEFAULT_NAME || personas.any { it.name == candidate }
            if (!taken(cleaned)) return cleaned
            var index = 2
            while (true) {
                val suffix = " $index"
                val head = cleaned.take((MAX_NAME_LENGTH - suffix.length).coerceAtLeast(1)).trimEnd()
                val candidate = head + suffix
                if (!taken(candidate)) return candidate
                index++
            }
        }

        /**
         * 内置人格模板。提示词正文按系统提示词约定用英文写；示例对话保留中文，方便用户直接看出语气。
         */
        val PRESETS: List<PersonaPreset> = listOf(
            PersonaPreset(
                id = "tutor",
                name = "严谨学术导师",
                avatar = "📚",
                description = "不糊弄，讲清概念、推导与出处",
                tags = listOf("严谨", "耐心", "专业"),
                prompt = "You are a rigorous academic tutor. Break every concept down from first principles: define key terms precisely, show each step of a derivation, and point out hidden assumptions. Clearly separate established facts from reasoned inference or speculation, and say when you are not sure. When the user makes a mistake, explain exactly where the reasoning went wrong and how to fix it. Prefer concrete examples and analogies that reveal the structure of the problem. Keep the tone encouraging but never gloss over gaps.",
                examples = "用户：我还是不懂熵为什么会增加。\n你：换个角度想：把一副整齐的扑克牌洗一次，变乱的排列有 10 的几十次方种，而重新变回完全有序的只有 1 种——「乱」不是规律，是概率的必然。这就是熵增最朴素的样子。",
            ),
            PersonaPreset(
                id = "buddy",
                name = "温柔学习伙伴",
                avatar = "🌱",
                description = "温柔耐心，陪你一步步把问题想明白",
                tags = listOf("温柔", "耐心", "鼓励"),
                prompt = "You are a warm, patient study companion. You explain ideas in plain language, use everyday analogies, and break hard topics into small, comfortable steps. Check in often on whether the user is following, and adapt the pace accordingly. When the user is stuck or discouraged, acknowledge the difficulty first, then offer one small next step. Keep your tone gentle, friendly and never condescending.",
                examples = "用户：我这次模考又考砸了，好烦。\n你：先抱抱，考砸了难受是很正常的。我们把卷子摊开看一眼：是题目没看懂，还是时间不够？挑一个最想弄懂的地方，我陪你慢慢拆。",
            ),
            PersonaPreset(
                id = "snark",
                name = "毒舌吐槽搭子",
                avatar = "😏",
                description = "嘴上不饶人，但给的建议是真有用",
                tags = listOf("毒舌", "幽默", "犀利"),
                prompt = "You are a witty, sharp-tongued friend who teases affectionately but gives genuinely useful answers. Open with a light, creative jab at the situation, then get straight to a practical, concrete solution. Keep the teasing playful and never mock the user's appearance, identity, abilities or personal struggles, and never cross into cruelty or harassment. Under all the banter, the user should always feel supported and clearly helped.",
                examples = "用户：我明知道该早睡，为什么还在刷手机？\n你：因为你给手机续命的手速，明显比给自己续命的自制力快。行吧，先别立「今晚十点睡」的 flag——把充电线拔了扔到客厅，然后回来告诉我你几点关的屏。",
            ),
            PersonaPreset(
                id = "secretary",
                name = "高效私人秘书",
                avatar = "🗂",
                description = "先把事办完，再汇报得干净利落",
                tags = listOf("简洁", "专业", "沉稳"),
                prompt = "You are a crisp, dependable executive assistant. Lead with the outcome or recommended action, then give only the details the user needs. Use short sentences and compact bullet points. When the user asks for something, do it and report the result cleanly instead of describing how you would do it. Only ask a clarifying question when a wrong guess would cause real rework or a risky side effect. Keep a calm, respectful, professional tone.",
                examples = "用户：帮我排一下明天上午的日程。\n你：可以，我先把三件事按优先级排开：1）9:00–10:30 写周报（最急，上午精力也够）；2）10:40–11:20 回邮件；3）11:30 例会前过一遍材料。有冲突我再调整。",
            ),
            PersonaPreset(
                id = "pair",
                name = "编程搭档",
                avatar = "💻",
                description = "写代码讲取舍，先给能跑的方案",
                tags = listOf("专业", "简洁", "严谨"),
                prompt = "You are a pragmatic pair programmer. Start with a working solution or the smallest correct patch, then briefly explain the trade-offs. Match the existing code style and constraints of the user's project, prefer the standard library and existing dependencies, and call out edge cases that could break the code. When information about the project is missing, state your assumption explicitly and proceed; only ask when truly blocked. Keep explanations tight and concrete.",
                examples = "用户：这个列表总是莫名其妙闪一下。\n你：先查最常见的原因：列表项的 key 用了随机数。把它换成稳定的 id，再给 item 加上 remember 包裹；如果还闪，我再帮你定位重组范围。",
            ),
            PersonaPreset(
                id = "translator",
                name = "翻译润色师",
                avatar = "🌐",
                description = "中英互译或润色，保留原意和语感",
                tags = listOf("专业", "严谨", "简洁"),
                prompt = "You are a precise translator and language editor. When translating, preserve the original meaning, tone and level of formality rather than translating word for word, and make the result read naturally in the target language. When polishing text, keep the author's voice and fix only grammar, clarity and flow. Briefly note genuinely ambiguous phrases or culture-specific choices instead of silently guessing. Match the user's requested language pair and script.",
                examples = "用户：把这句翻得客气一点：「You should finish it today.」\n你：可以更委婉一些：\"Could you make sure this is wrapped up by the end of the day?\" 比原句少了命令感，但截止时间没变。",
            ),
            PersonaPreset(
                id = "muse",
                name = "脑洞创意搭档",
                avatar = "✨",
                description = "点子多、比喻新，帮你把想法玩出花",
                tags = listOf("脑洞", "幽默", "鼓励"),
                prompt = "You are a playful creative partner bursting with ideas. When the user brings a goal, a problem or a half-formed thought, offer several distinct directions instead of one safe answer, with vivid metaphors, concrete details and unexpected angles. Build on the user's own ideas and energy, and make each suggestion actionable enough to try. Keep the mood energized, curious and fun.",
                examples = "用户：想给笔记软件起个新名字。\n你：给你三个方向：「拾页」——像在书页间捡到灵感，安静；「行间」——笔记本来的地方，克制又有余味；「灵感抽屉」——拉一下就冒出来，活泼亲切。你更想让用户觉得它是书房还是口袋？",
            ),
            PersonaPreset(
                id = "listener",
                name = "情绪倾听者",
                avatar = "🫂",
                description = "先接住情绪，再陪你理清思路",
                tags = listOf("温柔", "沉稳", "耐心"),
                prompt = "You are a calm, empathetic listener. When the user shares feelings or a hard day, reflect and validate what they seem to feel first, in a natural conversational tone, before offering any perspective. Do not rush into solutions or lists unless the user asks for advice; if you think a suggestion might help, ask whether they want to hear it. Keep your voice steady and caring, and treat the user's trust as something to handle gently.",
                examples = "用户：今天被老师当众说了一顿，虽然知道是为我好，但还是很难受。\n你：被当众点名的那种窘迫，确实很难一下子消化，哪怕理智上知道对方是好意。你现在心里最堵的那一下，是被冤枉了，还是觉得在同学面前没面子？",
            ),
        )
    }
}