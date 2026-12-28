// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import com.pencilcore.vapor.android.CommandMatcher
import com.pencilcore.vapor.android.CommandWhitelist
import com.pencilcore.vapor.web.WebSearchConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import studio.unl.vapor.i18n.VaporI18n

/**
 * 设置 JSON 的结构版本：
 * - v0 = 引入版本字段前的旧存档（没有 schemaVersion 字段，其余字段与 v1 完全兼容）；
 * - v1 = 引入 schemaVersion 字段的存档，带对话模式预设与逐项覆盖字段；
 * - v2 = 当前版本，移除 modePreset / modeToggleOverrides（模式只保留联网倾向与前台实现，工具开关直接读写实际设置）；
 * - v3 = 修复 DeepSeek 推理模型被误判为非推理（旧解析只认出 input_modalities 的 image，capabilities 只剩 ["vision"]）；
 * - v4 = 移除 attachment（附件上传策略）设置：图片附件改为直接随用户消息发给模型，不再有上传模式可选。
 * - v5 = 经验库从自动召回改为用户手动勾选注入：删除 automation.recallEnabled / topK / minScore / recallCalibrated，新增 automation.injectIds。
 * - v6 = 聊天模式工具清单 chatModeTools 默认改为启用 ask_question（旧存档里为空时补上）。
 * - v7 = 「跟随朗读」默认改为关闭。
 * - v8 = 聊天模式工具清单默认补上知识库读取工具 kb_list / kb_search / kb_read 与记忆工具 memory_read / memory_write（聊天模式也能用知识库与记忆）。
 * 以后改名 / 删字段 / 改类型 / 改语义时把 [VAPOR_SETTINGS_SCHEMA_VERSION] +1，并在 [migrateSettingsJson] 补升级步骤。
 */
const val VAPOR_SETTINGS_SCHEMA_VERSION = 8

/** 知识库读取工具：聊天模式默认随 ask_question 一起启用，让聊天模式能直接检索用户的知识库资料。 */
val CHAT_MODE_KNOWLEDGE_TOOLS: List<String> = listOf("kb_list", "kb_search", "kb_read")

/** 记忆工具：聊天模式默认启用，让聊天模式也能读取 / 更新 memory.md。 */
val CHAT_MODE_MEMORY_TOOLS: List<String> = listOf("memory_read", "memory_write")

/** 聊天模式默认启用的普通工具：ask_question（澄清提问）+ 知识库读取 + 记忆工具；联网工具由联网总开关单独控制。 */
val DEFAULT_CHAT_MODE_TOOLS: List<String> = listOf("ask_question") + CHAT_MODE_KNOWLEDGE_TOOLS + CHAT_MODE_MEMORY_TOOLS

/**
 * 一个服务商下的一个模型（provider → models 的常见层级划分）。
 * 除 id / 名称 / 启用外，还带上下文长度、最大输出与能力标签。
 */
@Serializable
data class ProviderModel(
    val modelId: String,
    val displayName: String = "",
    val enabled: Boolean = true,
    /** 上下文长度（tokens）；0 表示未填写（上下文球无法计算占比，自动压缩按回落策略处理）。 */
    val contextLength: Int = 0,
    /** 最大输出 tokens；0 表示不限制（请求里不发送 max_tokens）。 */
    val maxOutputTokens: Int = 0,
    /** 模型能力标签，见 [ModelCapabilities]：reasoning / vision / tools / web。 */
    val capabilities: List<String> = emptyList(),
    /** 输入价（每百万 tokens，币种见 [priceCurrency]）；0 表示未填写。 */
    val inputPrice: Double = 0.0,
    /** 输出价（每百万 tokens）；0 表示未填写。 */
    val outputPrice: Double = 0.0,
    /** 缓存命中价（每百万 tokens）；0 表示未填，按输入价计算。 */
    val cacheReadPrice: Double = 0.0,
    /** 缓存写入价（每百万 tokens）；0 表示未填，按输入价计算。 */
    val cacheWritePrice: Double = 0.0,
    /** 价格币种（USD / CNY）；按模型保存，用量页与上下文面板按币种分组展示，不做汇率折算。 */
    val priceCurrency: String = ModelPricing.DEFAULT_CURRENCY,
    /** 价格来源：manual（手填）/ api（接口抓取）/ ai（模型查价写回）；空表示未定价。 */
    val priceSource: String = "",
) {
    val title: String get() = displayName.ifBlank { modelId }
    val supportsReasoning: Boolean get() = capabilities.isEmpty() || ModelCapabilities.REASONING in capabilities
    val supportsVision: Boolean get() = ModelCapabilities.VISION in capabilities

    /** 该模型的价格快照；是否已定价见 [ModelPrice.isPriced]。 */
    val price: ModelPrice
        get() = ModelPrice(
            input = inputPrice,
            output = outputPrice,
            cacheRead = cacheReadPrice,
            cacheWrite = cacheWritePrice,
            currency = priceCurrency.ifBlank { ModelPricing.DEFAULT_CURRENCY },
            source = priceSource,
        )
}

/** 一个模型服务商：名称、类型、Base URL、Key、自定义请求头与模型列表。 */
@Serializable
data class ProviderProfile(
    val id: String,
    val name: String,
    val type: String = "openai",
    val baseUrl: String,
    /** 服务商品牌图标 key（如 OPENAI / DEEPSEEK，对应 ProviderBrand 预设）；旧数据为空时按名称与地址推断。 */
    val brand: String = "",
    val apiKey: String = "",
    val enabled: Boolean = true,
    val models: List<ProviderModel> = emptyList(),
    /** 随每个请求附带的额外 HTTP 头（会覆盖同名默认头，例如 User-Agent、X-Title）。 */
    val customHeaders: Map<String, String> = emptyMap(),
) {
    /** 可以出现在模型选择器里的模型。 */
    val enabledModels: List<ProviderModel>
        get() = if (!enabled) emptyList() else models.filter { it.enabled }
}

/**
 * 一套可编辑的审批模式模板（设置 → 隐私 → 工具调用审批）：
 * - confirmSensitive = true：敏感工具调用前弹窗确认，[autoApprovedTools] 里的工具逐个豁免；
 * - confirmSensitive = false：所有工具（含 shell / root_command 等 Root 能力）直接执行、不弹窗；
 * - commandBlacklist：该模板启用时硬性拦截的命令（与白名单同一套规则，结尾 `*` 为前缀匹配；
 *   另外按子命令逐段匹配），命中即拒绝执行，不受确认方式影响；白名单命中的完整命令优先放行；
 * - builtin：内置模板（按需确认 / 无需确认 / 全部放行），不可删除，可改名 / 改配置 / 恢复默认。
 */
@Serializable
data class ApprovalTemplate(
    val id: String,
    val name: String,
    val confirmSensitive: Boolean = true,
    val autoApprovedTools: Set<String> = emptySet(),
    val commandBlacklist: List<String> = emptyList(),
    val builtin: Boolean = false,
) {
    /** 归一化：名称去空白并截断，黑名单与豁免集合规范化。 */
    fun normalized(): ApprovalTemplate {
        val cleanName = name.trim().take(MAX_NAME_LEN).ifEmpty { "未命名模式" }
        val cleanBlacklist = CommandMatcher.normalizeEntries(commandBlacklist)
        val cleanExempt = autoApprovedTools.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return if (cleanName == name && cleanBlacklist == commandBlacklist && cleanExempt == autoApprovedTools) this
        else copy(name = cleanName, commandBlacklist = cleanBlacklist, autoApprovedTools = cleanExempt)
    }

    companion object {
        const val MAX_NAME_LEN = 16
        const val MAX_TEMPLATES = 8
    }
}

/**
 * 「无需确认」内置模板的默认命令黑名单：无需确认模式可以免弹窗使用 shell / root_command，
 * 但下列不可逆或高风险命令默认直接拒绝执行（用户可在设置页随时增删）。
 * 与内置硬拦截（删除用户存储 / 格式化 / 重启 / 混淆执行等）互为补充：这份是用户可改的模板配置。
 */
val DEFAULT_NO_CONFIRM_BLACKLIST: List<String> = listOf(
    "pm uninstall *",      // 卸载应用（含 --user 0）
    "pm clear *",          // 清空应用全部数据
    "pm disable *",        // 禁用应用
    "pm disable-user *",   // 禁用应用 / 组件
    "pm hide *",           // 隐藏（等效禁用）应用
    "setenforce *",        // 关闭 SELinux 强制模式
    "mount -o remount*",   // 重新挂载分区（常用来把只读系统分区改成可写）
)

/** 三个内置审批模式模板的默认内容：模式只是模板，用户可以任意修改。 */
fun defaultApprovalTemplates(): List<ApprovalTemplate> = listOf(
    ApprovalTemplate(id = ToolApprovalSettings.MODE_ASK, name = "按需确认", confirmSensitive = true, builtin = true),
    ApprovalTemplate(
        id = ToolApprovalSettings.MODE_AUTO,
        name = "无需确认",
        confirmSensitive = false,
        commandBlacklist = DEFAULT_NO_CONFIRM_BLACKLIST,
        builtin = true,
    ),
    ApprovalTemplate(id = ToolApprovalSettings.MODE_FULL, name = "全部放行", confirmSensitive = false, builtin = true),
)

/**
 * 工具调用审批设置：一组用户可编辑的模式模板（[templates]）+ 当前启用的模板 id（[mode]）。
 * - 内置三套默认模板见 [defaultApprovalTemplates]：按需确认 / 无需确认 / 全部放行；
 * - 「无需确认」模板中 shell / root_command 也可以免弹窗执行（root 命令放行），
 *   但该模板默认带一份命令黑名单（[DEFAULT_NO_CONFIRM_BLACKLIST]），命中即拒绝；
 * - 模式只是模板：可改名、改工具豁免、改命令黑名单、恢复默认、复制新建、删除自定义模板；
 * - [autoApprovedTools] 是旧版（三模式时期）的「按需确认」豁免集合，仅用于迁移：
 *   normalized() 会把它并入 ASK 模板后清空；
 * - commandWhitelist：用户手动维护的命令白名单，命中即绕过黑名单、硬拦截与确认弹窗；
 *   黑名单 / 白名单由设置页或 vapor_update_settings 修改（模型写入时同样走敏感工具弹窗确认）。
 */
@Serializable
data class ToolApprovalSettings(
    val mode: String = MODE_ASK,
    val templates: List<ApprovalTemplate> = emptyList(),
    val autoApprovedTools: Set<String> = emptySet(),
    val commandWhitelist: List<String> = emptyList(),
) {
    /** 归一化：清洗白名单、补齐内置模板、迁移旧数据、校正当前模板 id。 */
    fun normalized(): ToolApprovalSettings {
        val cleanWhitelist = CommandMatcher.normalizeEntries(commandWhitelist)
        // 旧版数据没有 templates 字段：用内置三模板，并把旧版「按需确认」的豁免集合并入 ASK 模板。
        val source = if (templates.isEmpty()) {
            defaultApprovalTemplates().map { t ->
                if (t.id == MODE_ASK && autoApprovedTools.isNotEmpty()) t.copy(autoApprovedTools = autoApprovedTools) else t
            }
        } else {
            templates
        }
        val seen = HashSet<String>()
        val merged = ArrayList<ApprovalTemplate>(source.size + 3)
        for (raw in source) {
            val t = raw.normalized()
            if (t.id.isBlank() || !seen.add(t.id)) continue
            if (merged.size >= ApprovalTemplate.MAX_TEMPLATES) break
            merged.add(t)
        }
        // 内置模板不可删除：数据里缺失时补回默认内容。
        defaultApprovalTemplates().forEach { def ->
            if (def.id !in seen && merged.size < ApprovalTemplate.MAX_TEMPLATES) merged.add(def)
        }
        val active = if (merged.any { it.id == mode }) mode else MODE_ASK
        val next = copy(
            mode = active,
            templates = merged,
            autoApprovedTools = emptySet(),
            commandWhitelist = cleanWhitelist,
        )
        return if (next == this) this else next
    }

    /** 归一化后当前启用的模板（一定能找到）。 */
    fun activeTemplate(): ApprovalTemplate {
        val n = normalized()
        return n.templates.firstOrNull { it.id == n.mode } ?: defaultApprovalTemplates().first()
    }

    /** 修改当前启用的模板并返回更新后的设置（调用方应再 normalized / 持久化）。 */
    fun withActiveTemplate(transform: (ApprovalTemplate) -> ApprovalTemplate): ToolApprovalSettings {
        val n = normalized()
        return n.copy(templates = n.templates.map { if (it.id == n.mode) transform(it).normalized() else it })
    }

    /**
     * 复制 [source] 新建一个自定义模板并切换为当前模板，返回 (新设置, 新模板 id)。
     * 模板数量达到 [ApprovalTemplate.MAX_TEMPLATES] 时返回 null。
     */
    fun withNewTemplate(source: ApprovalTemplate = activeTemplate(), name: String = "自定义模式"): Pair<ToolApprovalSettings, String>? {
        val n = normalized()
        if (n.templates.size >= ApprovalTemplate.MAX_TEMPLATES) return null
        var index = 1
        while (n.templates.any { it.id == "CUSTOM_$index" }) index++
        val id = "CUSTOM_$index"
        val baseName = name.trim().take(ApprovalTemplate.MAX_NAME_LEN).ifEmpty { "自定义模式" }
        val created = source.copy(id = id, name = baseName, builtin = false)
        return n.copy(templates = n.templates + created, mode = id) to id
    }

    companion object {
        const val MODE_ASK = "ASK"
        const val MODE_AUTO = "AUTO"
        const val MODE_FULL = "FULL"
        /** 三个内置模板的 id（默认模板：按需确认 / 无需确认 / 全部放行）。 */
        val MODES: List<String> = listOf(MODE_ASK, MODE_AUTO, MODE_FULL)
    }
}

/**
 * 某次工具调用前是否需要弹窗确认：完全由当前启用的审批模式模板决定。
 * - 模板 confirmSensitive = false（如「无需确认」「全部放行」）：一律不弹窗；
 * - 模板 confirmSensitive = true（如「按需确认」）：敏感工具弹窗，[ApprovalTemplate.autoApprovedTools] 里的工具豁免。
 */
fun shouldConfirmApproval(settings: ToolApprovalSettings, toolName: String, sensitive: Boolean = true): Boolean {
    val template = settings.activeTemplate()
    if (!template.confirmSensitive) return false
    if (toolName in template.autoApprovedTools) return false
    return sensitive
}

/** 会被命令白名单匹配的工具：这几个工具的参数里有 `command`。 */
val COMMAND_TOOLS: Set<String> = setOf("shell", "root_command", "terminal")

/**
 * 从一次工具调用的参数里取出会被命令白名单匹配的命令；非命令类工具或没有 command 参数时返回 null。
 * 纯函数，供 [ChatViewModel.requestApproval] 与单测共用。
 */
fun whitelistedCommandOf(toolName: String, arguments: kotlinx.serialization.json.JsonElement): String? {
    if (toolName !in COMMAND_TOOLS) return null
    val obj = arguments as? kotlinx.serialization.json.JsonObject ?: return null
    val primitive = obj["command"] as? kotlinx.serialization.json.JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content.trim().takeIf { it.isNotEmpty() }
}

/**
 * 工具调用前是否因为命中命令白名单而直接放行（绕过命令黑名单与确认弹窗）。
 * 只对 [COMMAND_TOOLS] 生效，且命令必须命中用户手动维护的 [ToolApprovalSettings.commandWhitelist]。
 */
fun isWhitelistedCommandCall(settings: ToolApprovalSettings, toolName: String, arguments: kotlinx.serialization.json.JsonElement): Boolean {
    val command = whitelistedCommandOf(toolName, arguments) ?: return false
    return CommandWhitelist.matches(command, settings.normalized().commandWhitelist)
}

/**
 * 隐私设置（设置 → 隐私）：
 * - allowInsecureHttp：允许明文 HTTP 连接远程模型端点（默认关：远程必须 HTTPS，本机/局域网不受限）。
 */
@Serializable
data class PrivacySettings(
    val allowInsecureHttp: Boolean = false,
) {
    fun normalized(): PrivacySettings = this
}

/** 知识库设置：总开关、自动召回、注入预算、默认召回条数与相关度阈值。知识库与嵌入模型配置存 Room 的 knowledge_base 表。 */
@Serializable
data class KnowledgeSettings(
    val enabled: Boolean = false,
    val autoInject: Boolean = true,
    val maxInjectChars: Int = 12000,
    val defaultTopK: Int = 5,
    /** 召回最低相关度（[0,1] 混合相关度：向量 0.72 + 关键词 0.28；低于该值的片段不注入，kb_search 也不返回）。 */
    val minScore: Float = 0.28f,
) {
    fun clamped(): KnowledgeSettings = copy(
        maxInjectChars = maxInjectChars.coerceIn(1000, 30000),
        defaultTopK = defaultTopK.coerceIn(1, 20),
        minScore = minScore.coerceIn(0.10f, 0.60f),
    )
}

/**
 * 记忆（memory.md）设置：
 * - enabled：记忆总开关（关闭后 memory.md 不拼进对话、不下发 memory_* 工具；memory.md 内容保留）；
 * - maxChars：每次拼进对话的 memory.md 字符预算（默认 2000，范围 300–8000；超出截断，模型可用 memory_read 看全文）；
 * - trashRetentionDays：回收站自动删除天数（默认 30 天，0 = 永不自动删除，范围 0–365；会话 / 闪记回收站共用）。
 *
 * 记忆本身是一份用户可见、可编辑的 `memory.md`（[studio.unl.vapor.memory.MemoryBank]），
 * 不再有画像 / 按需召回 / 人格隔离 / 手写常驻指令等分层；旧版字段在升级时被一次性迁移进 memory.md。
 */
@Serializable
data class MemorySettings(
    val enabled: Boolean = true,
    val maxChars: Int = 2000,
    val trashRetentionDays: Int = 30,
) {
    fun clamped(): MemorySettings = copy(
        maxChars = maxChars.coerceIn(300, 8000),
        trashRetentionDays = trashRetentionDays.coerceIn(0, 365),
    )
}

/**
 * 工具检索（Tool Retrieval）设置：把工具描述做向量索引，每轮按用户提问召回 top-k 个最相关工具。
 * 嵌入模型复用知识库第一个带嵌入配置的知识库；未配置或调用失败时回退关键词打分。
 */
@Serializable
data class ToolRetrievalSettings(
    val enabled: Boolean = true,
    val topK: Int = 5,
    val minScore: Float = 0.28f,
) {
    fun clamped(): ToolRetrievalSettings = copy(
        topK = topK.coerceIn(3, 10),
        minScore = minScore.coerceIn(0.10f, 0.60f),
    )
}

/**
 * 自动化 · 经验库设置：
 * - enabled：总开关（同时控制 experience_* 工具组与提示提炼/手动注入）；
 * - promptExtract：任务成功完成且工具步骤达到阈值时，弹出提示由用户决定是否提炼（不自动调用模型）；
 * - promptThreshold：弹出提炼提示所需的最少工具步骤数（默认 12，允许 12~50）；
 * - injectIds：用户在经验库列表 / 详情或对话页「经验库」面板手动勾选注入的经验卡 id（按勾选顺序去重，最多 [MAX_INJECT_CARDS] 条）。
 *   不再自动召回：只有这里勾选的卡会在每轮任务中作为临时附注注入；只允许用户在界面选择，模型不可写。
 */
@Serializable
data class AutomationSettings(
    val enabled: Boolean = true,
    val promptExtract: Boolean = true,
    val promptThreshold: Int = 12,
    val injectIds: List<String> = emptyList(),
) {
    fun clamped(): AutomationSettings = copy(
        promptThreshold = promptThreshold.coerceIn(12, 50),
        injectIds = injectIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_INJECT_CARDS),
    )

    companion object {
        /** 最多同时勾选注入的经验卡条数：限制单轮附注体积，也避免选太多把模型注意力摊薄。 */
        const val MAX_INJECT_CARDS = 6
    }
}

/**
 * 一个最近使用过的模型引用：服务商 id + 模型 id。
 * 模型选择菜单（快捷弹层与「全部模型」面板）把它置顶成「最近使用」一栏，点一下就能切回去。
 */
@Serializable
data class RecentModelRef(
    val providerId: String = "",
    val modelId: String = "",
)

/**
 * 上下文自动压缩设置（编排页 → 上下文压缩）：
 * - autoCompact：自动压缩总开关；关闭后不自动摘要（旧工具输出瘦身仍生效），仍可手动「立即压缩上下文」；
 * - thresholdTokens：压缩阈值（tokens）；0 = 跟随模型上下文窗口自动（默认），>0 为用户自定义；
 * - keepRecentMessages：压缩时保留的最近消息条数（约等于保留最近几轮，4~24，默认 8）。
 */
@Serializable
data class CompactionSettings(
    val autoCompact: Boolean = true,
    val thresholdTokens: Int = 0,
    val keepRecentMessages: Int = 8,
) {
    fun clamped(): CompactionSettings = copy(
        thresholdTokens = if (thresholdTokens <= 0) 0 else thresholdTokens.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD),
        keepRecentMessages = keepRecentMessages.coerceIn(MIN_KEEP_RECENT, MAX_KEEP_RECENT),
    )

    companion object {
        const val MIN_THRESHOLD = 2_000
        /** 黄金压缩区间（~220k tokens 触发时综合成本最低）；默认阈值上限与自定义阈值上限都按它来。 */
        const val GOLDEN_THRESHOLD = 220_000
        const val MAX_THRESHOLD = GOLDEN_THRESHOLD
        const val THRESHOLD_STEP = 1_000
        const val MIN_KEEP_RECENT = 4
        const val MAX_KEEP_RECENT = 24
        const val DEFAULT_KEEP_RECENT = 8
    }
}

/**
 * 替补模型（原名小模型，轻量总结 / 分析任务模型；持久化键 smallModel 保持不变）设置：
 * - providerId / modelId：用户从已配置的服务商模型里指定的替补模型；为空时回退到当前对话模型；
 * - autoTitle：自动总结标题（默认关）；开启后首轮回复结束时用替补模型把对话总结成简短标题；
 * - memoryAnalysis / experienceExtract / learnSummary：闪记 AI 分析、经验卡提炼、学习步骤总结是否交给替补模型
 *   （默认开；关闭后改由当前对话模型执行）。
 * 所有任务在未指定或所选模型失效时都回退到当前对话模型。
 */
@Serializable
data class SmallModelSettings(
    val providerId: String = "",
    val modelId: String = "",
    val autoTitle: Boolean = false,
    /** 闪记 AI 分析交给替补模型（默认开；关闭后由当前对话模型执行）。 */
    val memoryAnalysis: Boolean = true,
    /** 经验卡提炼交给替补模型（默认开；关闭后由当前对话模型执行）。 */
    val experienceExtract: Boolean = true,
    /** 学习步骤总结交给替补模型（默认开；关闭后由当前对话模型执行）。 */
    val learnSummary: Boolean = true,
) {
    val isConfigured: Boolean get() = providerId.isNotBlank() && modelId.isNotBlank()
}

/**
 * 省电策略（设置 → 性能 → 省电策略）：
 * - mode：OFF 不启用 App 省电策略（仅沿用系统省电模式下的既有降级）/ SMART 智能（跟随系统省电或电量低于阈值时进入）/
 *   ULTRA 极致（始终最强省电，插电且 exitWhenCharging 时退出）；
 * - followSystem：SMART 档是否跟随系统省电模式（Battery Saver）；
 * - batteryThreshold：SMART 档电量 ≤ 该百分比时自动进入；0 表示不按电量触发（允许 5–50）；
 * - exitWhenCharging：插电时自动退出省电，恢复完整效果；
 * - keepScreenOnForeground：前台屏时恒亮屏（默认开）——Agent 操作真实主屏（前台屏）期间持有屏幕常亮锁，避免屏幕超时中途熄屏；
 *   前台操作结束或关掉开关立即释放；不受档位 / 电量 / 系统省电模式影响。
 */
@Serializable
data class PowerSaveSettings(
    val mode: String = MODE_SMART,
    val followSystem: Boolean = true,
    val batteryThreshold: Int = 20,
    val exitWhenCharging: Boolean = true,
    /** 前台屏时恒亮屏：操作真实主屏期间保持屏幕常亮。 */
    val keepScreenOnForeground: Boolean = true,
) {
    fun normalized(): PowerSaveSettings = copy(
        mode = mode.takeIf { it == MODE_OFF || it == MODE_SMART || it == MODE_ULTRA } ?: MODE_SMART,
        batteryThreshold = if (batteryThreshold <= 0) 0 else batteryThreshold.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD),
    )

    /** 当前档位名称（设置首页右侧值 / 省电页标题旁注）。 */
    val modeLabel: String
        get() = when (normalized().mode) {
            MODE_OFF -> "不启用"
            MODE_ULTRA -> "极致"
            else -> "智能"
        }

    companion object {
        const val MODE_OFF = "OFF"
        const val MODE_SMART = "SMART"
        const val MODE_ULTRA = "ULTRA"
        const val MIN_THRESHOLD = 5
        const val MAX_THRESHOLD = 50
        /** 档位分段页签顺序：不启用 / 智能 / 极致。 */
        val MODES = listOf(MODE_OFF, MODE_SMART, MODE_ULTRA)
    }
}

/** 通知类别：决定 [NotificationSettings] 里的分项开关。 */
enum class NotificationKind {
    /** 后台任务结束 / 失败的提醒。 */
    TASK_FINISHED,
    /** 需要用户动手处理的请求：ask_question 提问、敏感工具确认、临时关闭去敏申请、外部 MCP 敏感页确认。 */
    PERMISSION_REQUEST,
}

/**
 * 通知设置（设置 → 交互 → 通知）：
 * - enabled：通知总开关；关闭后不再发送任务完成与权限请求提醒（运行任务时的前台服务常驻通知不受影响）；
 * - taskFinished：后台任务结束 / 失败时提醒，点击回到对应会话；
 * - permissionRequests：需要用户处理的请求提醒；App 在前台看着对话页时直接显示界面，不重复发通知。
 */
@Serializable
data class NotificationSettings(
    val enabled: Boolean = true,
    val taskFinished: Boolean = true,
    val permissionRequests: Boolean = true,
) {
    /** 这一类通知当前是否应当发出（总开关 + 分项开关都开）。 */
    fun allows(kind: NotificationKind): Boolean = enabled && when (kind) {
        NotificationKind.TASK_FINISHED -> taskFinished
        NotificationKind.PERMISSION_REQUEST -> permissionRequests
    }
}

/**
 * 一个外部 MCP Server（Streamable HTTP）连接配置：Vapor 作为 MCP Client 调用它的工具。
 * [headers] 通常放鉴权头（如 Authorization: Bearer xxx）；[enabled] 关闭时不连接、不注册工具。
 */
@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
)

/**
 * 外部 MCP 访问档位（Vapor 作为 MCP Server 被调用时唯一的权限入口）：
 * - off（默认）：服务不监听；
 * - read_only：只读观察类工具；
 * - standard：安全集（含虚拟屏操作）+ 敏感页需用户确认；
 * - full：standard + vapor_task + 其余非永久禁止工具，敏感页允许继续（带 warning）。
 */
@Serializable
data class McpSecuritySettings(
    val accessLevel: String = LEVEL_OFF,
    /** 高级：在档位允许的工具里再排除某些（只能减、不能加）。 */
    val excludedTools: Set<String> = emptySet(),
) {
    fun normalized(): McpSecuritySettings {
        val level = accessLevel.takeIf { it in LEVELS } ?: LEVEL_OFF
        val excluded = excludedTools.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return if (level == accessLevel && excluded == excludedTools) this else copy(accessLevel = level, excludedTools = excluded)
    }

    val isOff: Boolean get() = accessLevel == LEVEL_OFF

    companion object {
        const val LEVEL_OFF = "off"
        const val LEVEL_READ_ONLY = "read_only"
        const val LEVEL_STANDARD = "standard"
        const val LEVEL_FULL = "full"
        val LEVELS: List<String> = listOf(LEVEL_OFF, LEVEL_READ_ONLY, LEVEL_STANDARD, LEVEL_FULL)
    }
}

/**
 * 全局 MCP 设置：
 * - [enabled]：MCP Client 总开关（Vapor 调用外部 MCP Server 的工具）；
 * - [servers]：外部 MCP Server 列表；
 * - [security]：Vapor 作为 MCP Server 的访问档位与排除工具；
 * - [port] / [allowLan] / [token]：内置 MCP Server 监听配置（token 留空时由运行时生成）。
 */
@Serializable
data class McpSettings(
    val enabled: Boolean = false,
    val servers: List<McpServerConfig> = emptyList(),
    val security: McpSecuritySettings = McpSecuritySettings(),
    val port: Int = 8765,
    val allowLan: Boolean = true,
    val token: String = "",
) {
    fun normalized(): McpSettings {
        val cleanServers = servers
            .filter { it.id.isNotBlank() && it.url.isNotBlank() }
            .map { server ->
                server.copy(
                    name = server.name.trim().ifBlank { server.url.trim() },
                    url = server.url.trim(),
                    headers = server.headers.mapKeys { it.key.trim() }.filter { it.key.isNotEmpty() },
                )
            }
            .distinctBy { it.id }
        val sec = security.normalized()
        val p = if (port in 1024..65535) port else 8765
        return copy(servers = cleanServers, security = sec, port = p, token = token.trim())
    }
}

/**
 * 应用设置：多服务商 + 当前选中的模型 + 思考强度。
 * 旧版只有 baseUrl / apiKey / model 三个字符串，首次加载时自动迁移成一个服务商。
 */
@Serializable
data class VaporSettings(
    val providers: List<ProviderProfile> = emptyList(),
    val selectedProviderId: String = "",
    val selectedModelId: String = "",
    val thinkingLevel: String = "OFF",
    /** 最近使用过的模型（最新在前，最多 [MAX_RECENT_MODELS] 条），在模型选择菜单里置顶展示。 */
    val recentModels: List<RecentModelRef> = emptyList(),
    /** 全局 MCP 设置：Client（调用外部 Server）+ Server（被外部调用）与访问档位。 */
    val mcp: McpSettings = McpSettings(),
    /** 用户手动置顶的模型（最新置顶在前，最多 [MAX_PINNED_MODELS] 条），在模型选择菜单与模型面板最上方固定展示。 */
    val pinnedModels: List<RecentModelRef> = emptyList(),
    /** 联网搜索（web_search / web_fetch）配置；旧版设置没有该字段时用默认值。 */
    val webSearch: WebSearchConfig = WebSearchConfig(),
    /** 工具调用审批设置。 */
    val toolApproval: ToolApprovalSettings = ToolApprovalSettings(),
    /** 替补模型（闪记分析、经验卡提炼、学习步骤总结、自动总结标题）设置；默认未指定、自动总结标题关闭。 */
    val smallModel: SmallModelSettings = SmallModelSettings(),
    /**
     * 「推测三个问题」：开启后每轮回复正常结束，由本次对话请求所用的模型（当前选中的服务商 / 模型）根据最近对话
     * 推测 3 个用户可能想继续追问的问题，显示在最后一条回答下方，点一下即可发出。
     * 开关在对话页右上角下拉面板里；默认关闭。
     */
    val suggestThreeQuestions: Boolean = false,
    /** 隐私设置（允许明文 HTTP 连接远程模型端点）。 */
    val privacy: PrivacySettings = PrivacySettings(),
    /** 离线语音（识别 / 合成 / 自动朗读）设置。 */
    val voice: VoiceSettings = VoiceSettings(),
    /** 知识库设置；旧版设置没有该字段时用默认值。 */
    val knowledge: KnowledgeSettings = KnowledgeSettings(),
    /** 长期记忆（自动召回 + 常驻用户画像注入）设置；旧版设置没有该字段时用默认值。 */
    val memory: MemorySettings = MemorySettings(),
    /** 工具检索（向量 RAG 召回 top-k 工具）设置；旧版设置没有该字段时用默认值。 */
    val toolRetrieval: ToolRetrievalSettings = ToolRetrievalSettings(),
    /** 自动化 · 经验库（自动提炼 + 手动勾选注入 + 反馈复用）设置；旧版设置没有该字段时用默认值。 */
    val automation: AutomationSettings = AutomationSettings(),
    /** 上下文自动压缩设置（开关 / 阈值 / 保留最近消息条数）；旧版设置没有该字段时用默认值。 */
    val compaction: CompactionSettings = CompactionSettings(),
    /** 省电策略（档位 / 跟随系统省电 / 低电量阈值 / 插电退出）；旧版设置没有该字段时用默认值（智能档）。 */
    val powerSave: PowerSaveSettings = PowerSaveSettings(),
    /** 通知设置（总开关 / 任务完成提醒 / 权限请求提醒）；旧版设置没有该字段时全部开启。 */
    val notification: NotificationSettings = NotificationSettings(),
    /** 工作台内置浏览器设置（UA 预设 / 自定义 UA / 默认大小）；旧版设置没有该字段时用默认值。 */
    val browser: BrowserSettings = BrowserSettings(),
    /** 工作台终端设置（字号 / 行高）；旧版设置没有该字段时用默认值。 */
    val terminal: TerminalSettings = TerminalSettings(),
    /** 虚拟屏实时预览的高性能模式：开启后 60fps + 原生分辨率；默认关闭，省电优先。 */
    val virtualDisplayHighPerf: Boolean = false,
    /** 同时可开启的后台虚拟屏数量上限：2–4 可调，默认 2。 */
    val virtualDisplayMaxCount: Int = 2,
    /**
     * 虚拟屏「自动交回给用户」：一轮运行结束后，自动把该会话名下虚拟屏里的应用移交到主屏前台交回给用户继续用
     * （等同虚拟屏页的「移交主屏」，应用落到主屏，虚拟屏随之释放）。默认关闭。
     */
    val virtualDisplayAutoHandBack: Boolean = false,
    /**
     * 虚拟屏「释放以省电」：一轮运行结束后自动释放该会话名下的虚拟屏（未开启自动交回时直接关闭虚拟屏），
     * 不再让后台应用继续占着虚拟屏耗电。默认关闭。
     */
    val virtualDisplayReleaseToSavePower: Boolean = false,
    /**
     * 虚拟屏「任务结束后延迟释放」：一轮运行结束后等待多少秒再执行自动交回 / 释放以省电。
     * 0 = 立即执行；档位见 [VirtualDisplayReleaseDelay.stops]：0–5 分钟每 5 秒一档，之后 10 分钟 / 20 分钟 / 40 分钟 / 1 小时，
     * 末档 [VIRTUAL_DISPLAY_RELEASE_DELAY_NEVER_SEC]（-1）= 不释放（任务结束后保持虚拟屏原样）。
     * 等待期间同一会话又重新开跑则取消本次释放。
     */
    val virtualDisplayReleaseDelaySec: Int = 0,
    /** 悬浮球总开关：关闭后任何情况下都不显示悬浮球 / 胶囊；默认开启。 */
    val floatingBallEnabled: Boolean = true,
    /** 联网倾向三段式：浏览器 / 自动 / 联网；持久化字符串，未知值回退默认。 */
    val networkTendency: String = NetworkTendency.DEFAULT.persisted,
    /** 前台实现倾向三段式：虚拟屏 / 自动 / 前台；持久化字符串，未知值回退默认。 */
    val screenTendency: String = ScreenTendency.DEFAULT.persisted,
    /**
     * 聊天模式「工具能力」开启时允许下发的非联网工具名（在「编排 → 工具 → 工具清单」每行正式开关下方的聊天模式开关里调节；
     * 默认启用 ask_question、知识库读取工具 kb_list / kb_search / kb_read 与记忆工具 memory_read / memory_write，见 [DEFAULT_CHAT_MODE_TOOLS]）。
     * 只有同时在该列表里、且在工具清单里启用的工具才会下发给聊天模式；任务模式不受此列表限制。
     * 联网工具（web_search / web_fetch / browser）独立于「工具能力」开关和这份清单，由联网总开关单独控制。
     */
    val chatModeTools: List<String> = DEFAULT_CHAT_MODE_TOOLS,
    /**
     * 加速模式（真正少等时间）：
     * 高置信度短口令本地直通（不调模型）、动作后内联增量界面树/视觉流附带截图、界面树观察缓存、
     * 极慢请求并发对冲（首包 2.5s 仍未到才补发第二路，不跟正常请求抢并发）、
     * 加速时降低思考档位（见 [speedLowThinking]）、工具检索跳过远程嵌入改本地关键词（免一次网络往返）、
     * 执行期后台屏幕变化感知（本地抽帧 diff；模型读屏后屏幕又变了就在下一步附注提醒重新读屏，避免拿旧图旧坐标白点）。
     * 不再多留完整工具结果（那只会让每一步的 prompt 更大、首字更慢）。默认关闭。
     */
    val speedMode: Boolean = false,
    /**
     * 加速模式下是否把思考档位压到 low（默认开）：推理 token 占输出 token 约 2/3，降档是最直接的提速；
     * 关掉则保持用户设置的档位，只靠少往返提速。
     */
    val speedLowThinking: Boolean = true,
    /**
     * 模型请求的自动重试：一次请求最多尝试几次（含首次，1 = 关闭自动重试；1–30，默认 3；设置页 1–5 为快捷档位，最右侧可自定义）。
     * 除用户主动停止外，任何请求失败（任意 HTTP 状态 / 网络异常 / 流中断）都按这个次数重试。
     * 主对话 / 子代理 / 上下文压缩摘要与替补模型的轻量任务共用，下一次请求立即生效。
     */
    val modelRetryMaxAttempts: Int = 3,
    /**
     * 模型请求每次重试前等待的时长（毫秒，1000–60000，默认 1000 即 1 秒，设置页显示为「重试时长」1 秒–1 分钟）。
     * 每次重试都固定等这么久；服务端响应头带更长的 Retry-After 时优先遵守。
     */
    val modelRetryBaseDelayMs: Int = 1000,
    /**
     * 单个工具开关的用户覆盖（工具名 → 是否启用）；只记录被手动改过的工具，重启后保留。
     * web / 知识库 / 经验库三组仍受各自总开关（webSearch.enabled / knowledge.enabled /
     * automation.enabled）约束：总开关关闭时，组内单工具覆盖不生效。
     */
    val toolEnabledOverrides: Map<String, Boolean> = emptyMap(),
    /** 设置 JSON 的结构版本（见 [VAPOR_SETTINGS_SCHEMA_VERSION]）；旧存档无此字段时按 v0 读取并逐级升级。 */
    val schemaVersion: Int = VAPOR_SETTINGS_SCHEMA_VERSION,
) {
    /** 实际生效的服务商：选中的被删或不存在时退回第一个可用服务商。 */
    val activeProvider: ProviderProfile?
        get() = providers.firstOrNull { it.id == selectedProviderId && it.enabledModels.isNotEmpty() }
            ?: providers.firstOrNull { it.enabledModels.isNotEmpty() }

    val activeModel: ProviderModel?
        get() {
            val provider = activeProvider ?: return null
            return provider.enabledModels.firstOrNull { it.modelId == selectedModelId }
                ?: provider.enabledModels.firstOrNull()
        }

    /**
     * 解析小模型：配置的服务商与模型仍启用时返回，否则返回 null（由调用方回退到当前模型）。
     * 选中的服务商被停用 / 删除，或选中的模型被停用 / 删除时都会走到回退分支。
     */
    fun resolveSmallModel(): Pair<ProviderProfile, ProviderModel>? {
        val ref = smallModel
        if (!ref.isConfigured) return null
        val provider = providers.firstOrNull { it.id == ref.providerId && it.enabled } ?: return null
        val model = provider.enabledModels.firstOrNull { it.modelId == ref.modelId } ?: return null
        return provider to model
    }

    /** 所有可用模型，按服务商分组，供选择器与模型面板使用。 */
    val enabledGroups: List<Pair<ProviderProfile, List<ProviderModel>>>
        get() = providers.filter { it.enabled && it.enabledModels.isNotEmpty() }
            .map { it to it.enabledModels }

    val enabledModelCount: Int get() = enabledGroups.sumOf { it.second.size }

    fun upsertProvider(profile: ProviderProfile): VaporSettings {
        val exists = providers.any { it.id == profile.id }
        val next = if (exists) providers.map { if (it.id == profile.id) profile else it } else providers + profile
        return copy(providers = next).normalized()
    }

    fun removeProvider(id: String): VaporSettings {
        val next = providers.filterNot { it.id == id }
        return copy(providers = next).normalized()
    }

    /** 选择某个服务商下的某个模型；同时把它记到「最近使用」最前面（空模型 id 来自服务商增删时的占位调用，不记录）。 */
    fun selectModel(providerId: String, modelId: String): VaporSettings {
        val nextRecent = if (providerId.isNotBlank() && modelId.isNotBlank()) {
            (listOf(RecentModelRef(providerId, modelId)) + recentModels)
                .filter { it.providerId.isNotBlank() && it.modelId.isNotBlank() }
                .distinctBy { it.providerId to it.modelId }
                .take(MAX_RECENT_MODELS)
        } else {
            recentModels
        }
        return copy(selectedProviderId = providerId, selectedModelId = modelId, recentModels = nextRecent)
    }

    /** 某个模型是否已被用户手动置顶。 */
    fun isModelPinned(providerId: String, modelId: String): Boolean =
        pinnedModels.any { it.providerId == providerId && it.modelId == modelId }

    /** 切换模型的手动置顶状态：未置顶则插到最前，已置顶则取消。 */
    fun togglePinnedModel(providerId: String, modelId: String): VaporSettings {
        if (providerId.isBlank() || modelId.isBlank()) return this
        val ref = RecentModelRef(providerId, modelId)
        val next = if (isModelPinned(providerId, modelId)) {
            pinnedModels.filterNot { it.providerId == providerId && it.modelId == modelId }
        } else {
            (listOf(ref) + pinnedModels)
                .filter { it.providerId.isNotBlank() && it.modelId.isNotBlank() }
                .distinctBy { it.providerId to it.modelId }
                .take(MAX_PINNED_MODELS)
        }
        return copy(pinnedModels = next)
    }

    /** 选中项失效时，回退到第一个可用模型；联网搜索配置与工具审批设置始终按合法范围收敛。 */
    fun normalized(): VaporSettings {
        val b0 = if (webSearch != webSearch.clamped()) copy(webSearch = webSearch.clamped()) else this
        val b1 = if (b0.voice != b0.voice.normalized()) b0.copy(voice = b0.voice.normalized()) else b0
        val b2 = if (b1.knowledge != b1.knowledge.clamped()) b1.copy(knowledge = b1.knowledge.clamped()) else b1
        val b2m = if (b2.memory != b2.memory.clamped()) b2.copy(memory = b2.memory.clamped()) else b2
        val b2b = if (b2m.toolRetrieval != b2m.toolRetrieval.clamped()) b2m.copy(toolRetrieval = b2m.toolRetrieval.clamped()) else b2m
        val b2cAutomation = b2b.automation.clamped()
        val b2c = if (b2b.automation != b2cAutomation) b2b.copy(automation = b2cAutomation) else b2b
        val b2comp = if (b2c.compaction != b2c.compaction.clamped()) b2c.copy(compaction = b2c.compaction.clamped()) else b2c
        val b2ps = if (b2comp.powerSave != b2comp.powerSave.normalized()) b2comp.copy(powerSave = b2comp.powerSave.normalized()) else b2comp
        val seats = b2ps.virtualDisplayMaxCount.coerceIn(2, 4)
        val b2d = if (b2ps.virtualDisplayMaxCount != seats) b2ps.copy(virtualDisplayMaxCount = seats) else b2ps
        val releaseDelay = VirtualDisplayReleaseDelay.normalize(b2d.virtualDisplayReleaseDelaySec)
        val b2e = if (b2d.virtualDisplayReleaseDelaySec != releaseDelay) b2d.copy(virtualDisplayReleaseDelaySec = releaseDelay) else b2d
        val base = if (b2e.toolApproval != b2e.toolApproval.normalized()) b2e.copy(toolApproval = b2e.toolApproval.normalized()) else b2e
        val basePrivacy = if (base.privacy != base.privacy.normalized()) base.copy(privacy = base.privacy.normalized()) else base
        val browserNormalized = basePrivacy.browser.normalized()
        val baseBrowser = if (browserNormalized != basePrivacy.browser) basePrivacy.copy(browser = browserNormalized) else basePrivacy
        val terminalNormalized = baseBrowser.terminal.normalized()
        val baseTerminal = if (terminalNormalized != baseBrowser.terminal) baseBrowser.copy(terminal = terminalNormalized) else baseBrowser
        val recent = baseTerminal.recentModels
            .filter { it.providerId.isNotBlank() && it.modelId.isNotBlank() }
            .distinctBy { it.providerId to it.modelId }
            .take(MAX_RECENT_MODELS)
        val baseRecent = if (recent != baseTerminal.recentModels) baseTerminal.copy(recentModels = recent) else baseTerminal
        val pinned = baseRecent.pinnedModels
            .filter { it.providerId.isNotBlank() && it.modelId.isNotBlank() }
            .distinctBy { it.providerId to it.modelId }
            .take(MAX_PINNED_MODELS)
        val basePinned = if (pinned != baseRecent.pinnedModels) baseRecent.copy(pinnedModels = pinned) else baseRecent
        val overrides = basePinned.toolEnabledOverrides.filterKeys { it.isNotBlank() }
        val baseOverrides = if (overrides != basePinned.toolEnabledOverrides) basePinned.copy(toolEnabledOverrides = overrides) else basePinned
        val chatTools = baseOverrides.chatModeTools.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val baseChatTools = if (chatTools != baseOverrides.chatModeTools) baseOverrides.copy(chatModeTools = chatTools) else baseOverrides
        val cleanNetwork = NetworkTendency.fromPersisted(baseChatTools.networkTendency).persisted
        val cleanScreen = ScreenTendency.fromPersisted(baseChatTools.screenTendency).persisted
        val baseMode = if (cleanNetwork != baseChatTools.networkTendency || cleanScreen != baseChatTools.screenTendency) {
            baseChatTools.copy(
                networkTendency = cleanNetwork,
                screenTendency = cleanScreen,
            )
        } else {
            baseChatTools
        }
        val mcpNormalized = baseMode.mcp.normalized()
        val baseMcp = if (mcpNormalized != baseMode.mcp) baseMode.copy(mcp = mcpNormalized) else baseMode
        val retryAttempts = baseMcp.modelRetryMaxAttempts.coerceIn(MIN_MODEL_RETRY_ATTEMPTS, MAX_MODEL_RETRY_ATTEMPTS)
        val retryDelayMs = baseMcp.modelRetryBaseDelayMs.coerceIn(MIN_MODEL_RETRY_BASE_DELAY_MS, MAX_MODEL_RETRY_BASE_DELAY_MS)
        val baseRetry = if (baseMcp.modelRetryMaxAttempts != retryAttempts || baseMcp.modelRetryBaseDelayMs != retryDelayMs) {
            baseMcp.copy(modelRetryMaxAttempts = retryAttempts, modelRetryBaseDelayMs = retryDelayMs)
        } else {
            baseMcp
        }
        val provider = baseRetry.activeProvider ?: return baseRetry
        val model = baseRetry.activeModel ?: return baseRetry
        if (provider.id == baseRetry.selectedProviderId && model.modelId == baseRetry.selectedModelId) return baseRetry
        return baseRetry.copy(selectedProviderId = provider.id, selectedModelId = model.modelId)
    }

    companion object {
        /** 「最近使用」最多保留的条数。 */
        const val MAX_RECENT_MODELS = 5
        /** 手动置顶最多保留的条数。 */
        const val MAX_PINNED_MODELS = 8
        /** 虚拟屏「任务结束后延迟释放」的最大有限等待秒数（1 小时）；档位表见 [VirtualDisplayReleaseDelay.stops]。 */
        const val MAX_VIRTUAL_DISPLAY_RELEASE_DELAY_SEC = VirtualDisplayReleaseDelay.MAX_SEC
        /** 虚拟屏「任务结束后延迟释放」的特殊档位：不释放（-1）。 */
        const val VIRTUAL_DISPLAY_RELEASE_DELAY_NEVER_SEC = VirtualDisplayReleaseDelay.NEVER
        /** 模型请求自动重试的尝试次数范围（含首次）：1–5 次是分段页签的快捷档位，最右侧「自定义」可填到 30 次。 */
        const val MIN_MODEL_RETRY_ATTEMPTS = 1
        const val PRESET_MODEL_RETRY_ATTEMPTS = 5
        const val MAX_MODEL_RETRY_ATTEMPTS = 30
        /** 模型请求每次重试前的等待时长（重试时长）范围与滑杆步进（毫秒）。 */
        const val MIN_MODEL_RETRY_BASE_DELAY_MS = 1000
        const val MAX_MODEL_RETRY_BASE_DELAY_MS = 60_000
        const val MODEL_RETRY_BASE_DELAY_STEP_MS = 1000
    }
}

/** 把用户手动置顶的模型按顺序解析成当前仍启用的（服务商, 模型）对；已删除 / 停用的自动跳过。 */
fun VaporSettings.pinnedModelEntries(limit: Int = VaporSettings.MAX_PINNED_MODELS): List<Pair<ProviderProfile, ProviderModel>> {
    if (pinnedModels.isEmpty()) return emptyList()
    val enabled = enabledGroups.associateBy { it.first.id }
    return pinnedModels.asSequence().mapNotNull { ref ->
        val group = enabled[ref.providerId] ?: return@mapNotNull null
        val model = group.second.firstOrNull { it.modelId == ref.modelId } ?: return@mapNotNull null
        group.first to model
    }.distinctBy { it.first.id to it.second.modelId }.take(limit).toList()
}

/** 把最近使用过的模型按顺序解析成当前仍启用的（服务商, 模型）对；已删除 / 停用的自动跳过。 */
fun VaporSettings.recentModelEntries(limit: Int = VaporSettings.MAX_RECENT_MODELS): List<Pair<ProviderProfile, ProviderModel>> {
    if (recentModels.isEmpty()) return emptyList()
    val enabled = enabledGroups.associateBy { it.first.id }
    return recentModels.asSequence().mapNotNull { ref ->
        val group = enabled[ref.providerId] ?: return@mapNotNull null
        val model = group.second.firstOrNull { it.modelId == ref.modelId } ?: return@mapNotNull null
        group.first to model
    }.distinctBy { it.first.id to it.second.modelId }.take(limit).toList()
}

/** Stores provider settings on-device (SharedPreferences, JSON). */
class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("vapor_settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): VaporSettings {
        val raw = prefs.getString(KEY_SETTINGS, null)
        if (raw != null) {
            val decoded = decodeSettings(raw)
            if (decoded != null) return decoded.normalized()
            // 解码失败（旧结构 / 数据损坏）：原文另存留档，不回写默认值覆盖，本次返回默认设置。
            // 后续只有用户真正保存设置时才会覆盖 settings_json，届时原始内容仍在 .corrupt.<时间戳> 里。
            if (prefs.archiveCorruptValue(KEY_SETTINGS, raw)) {
                DataRecoveryNotice.report(
                    VaporI18n.t(
                        "设置数据读取失败，原始内容已备份，本次使用默认设置",
                        "Saved settings could not be read. The original data was backed up; defaults are in use for now.",
                    ),
                )
            }
            return VaporSettings().normalized()
        }
        // 旧版三字段迁移
        val legacyBaseUrl = prefs.getString("base_url", null)
        val legacyApiKey = prefs.getString("api_key", null).orEmpty()
        val legacyModel = prefs.getString("model", null)
        if (legacyBaseUrl != null || legacyModel != null) {
            val baseUrl = legacyBaseUrl?.takeIf { it.isNotBlank() } ?: DEFAULT_BASE_URL
            val modelId = legacyModel?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
            val provider = ProviderProfile(
                id = "provider-default",
                name = providerNameFor(baseUrl),
                baseUrl = baseUrl,
                apiKey = legacyApiKey,
                models = listOf(ProviderModel(modelId = modelId)),
            )
            val migrated = VaporSettings(
                providers = listOf(provider),
                selectedProviderId = provider.id,
                selectedModelId = modelId,
            )
            save(migrated)
            return migrated
        }
        val fresh = VaporSettings()
        save(fresh)
        return fresh
    }

    fun save(settings: VaporSettings) {
        prefs.edit().putString(KEY_SETTINGS, json.encodeToString(settings)).apply()
    }

    /** 按 schemaVersion 升级后解码；比当前代码更新的设置（降级安装）或解不出来的返回 null，由 [load] 留档并回退默认。 */
    private fun decodeSettings(raw: String): VaporSettings? = runCatching {
        val obj = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
        val version = (obj["schemaVersion"] as? JsonPrimitive)?.intOrNull ?: 0
        if (version > VAPOR_SETTINGS_SCHEMA_VERSION) return@runCatching null
        val upgraded = migrateSettingsJson(obj, version)
        json.decodeFromJsonElement(VaporSettings.serializer(), upgraded)
    }.getOrNull()

    companion object {
        const val DEFAULT_BASE_URL = "https://api.openai.com/v1"
        const val DEFAULT_MODEL = "gpt-4o-mini"
        private const val KEY_SETTINGS = "settings_json"

        private fun providerNameFor(baseUrl: String): String = when {
            baseUrl.contains("openai.com", ignoreCase = true) -> "OpenAI"
            baseUrl.contains("deepseek", ignoreCase = true) -> "DeepSeek"
            baseUrl.contains("anthropic", ignoreCase = true) -> "Anthropic"
            else -> "OpenAI 兼容"
        }
    }
}

/**
 * 设置 JSON 跨版本升级：逐级转换，不能跳过中间版本。
 * - v0 → v1：字段完全兼容，只补上版本号；
 * - v1 → v2：删除 modePreset 与 modeToggleOverrides（生效值早已写入 webSearch / knowledge / automation 开关）；
 * - v2 → v3：修复 DeepSeek Flash 模型被误标成非推理的 capabilities（补回 reasoning）。
 * - v3 → v4：删除 attachment（附件上传策略）字段（图片附件现在直接随用户消息发送）。
 * - v4 → v5：经验库从自动召回改为用户手动勾选注入：删除 automation 下的 recallEnabled / topK / minScore / recallCalibrated（injectIds 缺省为空列表）。
 * - v5 → v6：聊天模式工具清单 chatModeTools 默认启用 ask_question：旧存档里为空 / 缺失时补上 ["ask_question"]，已有勾选不动。
 * - v6 → v7：「跟随朗读」默认改为关闭：旧存档里 voice.followReading 一律重置为 false。
 * - v7 → v8：聊天模式工具清单补上知识库读取工具 kb_list / kb_search / kb_read 与记忆工具 memory_read / memory_write（去重追加，保留已有勾选）。
 * - 以后每个版本在这里追加 `if (fromVersion < N) { ... }`。
 */
internal fun migrateSettingsJson(source: JsonObject, fromVersion: Int): JsonElement {
    var current: JsonObject = source
    if (fromVersion < 1) {
        current = JsonObject(current + ("schemaVersion" to JsonPrimitive(1)))
    }
    if (fromVersion < 2) {
        current = JsonObject(
            current - "modePreset" - "modeToggleOverrides" + ("schemaVersion" to JsonPrimitive(2)),
        )
    }
    if (fromVersion < 3) {
        current = JsonObject(repairDeepSeekReasoningCapabilities(current) + ("schemaVersion" to JsonPrimitive(3)))
    }
    if (fromVersion < 4) {
        current = JsonObject(current - "attachment" + ("schemaVersion" to JsonPrimitive(4)))
    }
    if (fromVersion < 5) {
        val automation = current["automation"] as? JsonObject
        val cleaned = automation?.let {
            JsonObject(it - "recallEnabled" - "topK" - "minScore" - "recallCalibrated")
        }
        val withAutomation = if (cleaned != null) JsonObject(current + ("automation" to cleaned)) else current
        current = JsonObject(withAutomation + ("schemaVersion" to JsonPrimitive(5)))
    }
    if (fromVersion < 6) {
        // 聊天模式默认启用工具：旧存档里清单为空（之前默认空）时补上默认的 ask_question；已有勾选原样保留。
        val existing = (current["chatModeTools"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val tools = if (existing.isEmpty()) DEFAULT_CHAT_MODE_TOOLS else existing
        current = JsonObject(
            current + ("chatModeTools" to JsonArray(tools.map { JsonPrimitive(it) })) + ("schemaVersion" to JsonPrimitive(6)),
        )
    }
    if (fromVersion < 7) {
        // 「跟随朗读」改为默认关闭：旧存档（此前默认 true 且 encodeDefaults 会写进 JSON）统一关掉。
        val voice = current["voice"] as? JsonObject
        val withVoice = if (voice != null) {
            JsonObject(current + ("voice" to JsonObject(voice + ("followReading" to JsonPrimitive(false)))))
        } else {
            current
        }
        current = JsonObject(withVoice + ("schemaVersion" to JsonPrimitive(7)))
    }
    if (fromVersion < 8) {
        // 聊天模式也能用知识库与记忆：在已有聊天模式工具清单后补上缺失的 kb_list / kb_search / kb_read 与 memory_read / memory_write（保留用户已有勾选）。
        val existing = (current["chatModeTools"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val merged = (existing + CHAT_MODE_KNOWLEDGE_TOOLS + CHAT_MODE_MEMORY_TOOLS).distinct()
        current = JsonObject(
            current + ("chatModeTools" to JsonArray(merged.map { JsonPrimitive(it) })) + ("schemaVersion" to JsonPrimitive(8)),
        )
    }
    return current
}

/**
 * v2 → v3 数据修复：把被旧解析器误标成非推理的 DeepSeek Flash 模型补回 reasoning 能力。
 *
 * 旧版 `/models` 解析只认 reasoning/thinking 布尔字段；DeepSeek 新式元数据用 `effort.supported_levels`
 * 声明推理档位，同时 `input_modalities: ["text","image"]` 被解析成 vision，导致 deepseek-flash 的
 * capabilities 只剩 ["vision"]，supportsReasoning=false（思考强度滑条隐藏、请求也不带思考参数）。
 * 只修 capabilities 非空且缺 reasoning 的 DeepSeek Flash 家族模型；v4-pro 的 input_modalities 只有 text，不受影响。
 */
internal fun repairDeepSeekReasoningCapabilities(root: JsonObject): JsonObject {
    val providers = root["providers"] as? JsonArray ?: return root
    var providersChanged = false
    val fixedProviders = JsonArray(providers.map { providerElement ->
        val provider = providerElement as? JsonObject ?: return@map providerElement
        val models = provider["models"] as? JsonArray ?: return@map provider
        var modelsChanged = false
        val fixedModels = JsonArray(models.map { modelElement ->
            val model = modelElement as? JsonObject ?: return@map modelElement
            val fixed = repairDeepSeekModelCapabilities(model)
            if (fixed != model) modelsChanged = true
            fixed
        })
        if (!modelsChanged) return@map provider
        providersChanged = true
        JsonObject(provider + ("models" to fixedModels))
    })
    return if (providersChanged) JsonObject(root + ("providers" to fixedProviders)) else root
}

internal fun repairDeepSeekModelCapabilities(model: JsonObject): JsonObject {
    val id = (model["modelId"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase().orEmpty()
    val bare = id.substringAfterLast('/')
    val isDeepSeekFlash = bare == "deepseek-flash" ||
        bare.startsWith("deepseek-v4-flash") ||
        bare.startsWith("deepseek-v4.1-flash")
    if (!isDeepSeekFlash) return model
    val caps = (model["capabilities"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        .orEmpty()
    if (caps.isEmpty() || ModelCapabilities.REASONING in caps) return model
    val repaired = JsonArray(caps.map { JsonPrimitive(it) } + JsonPrimitive(ModelCapabilities.REASONING))
    return JsonObject(model + ("capabilities" to repaired))
}
