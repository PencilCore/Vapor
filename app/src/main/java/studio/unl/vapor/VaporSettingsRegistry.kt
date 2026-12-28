// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.orchestrator.ToolExposure
import com.pencilcore.vapor.web.WebPreferIds
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.i18n.VaporLanguage
import studio.unl.vapor.work.specOf

/** 统一的 Vapor 设置写入工具：一个工具 + 一张设置注册表，替代原来按设置域拆开的多个 vapor_set_* 工具。 */
internal const val VAPOR_UPDATE_SETTINGS_TOOL = "vapor_update_settings"

/**
 * 设置键检索工具：按关键词查设置键、类型、允许值与范围。
 * [VAPOR_UPDATE_SETTINGS_TOOL] 的 schema 只保留 `changes: {键 → 值}` 自由对象，不再把 208 个设置键的
 * 说明 / 枚举 / 范围全部塞进参数（约 3.8 万字符、9.7k tokens）；模型改设置前先用本工具查准确键名与取值。
 */
internal const val VAPOR_SEARCH_SETTINGS_TOOL = "vapor_search_settings"

/**
 * [VAPOR_UPDATE_SETTINGS_TOOL] 可写 Vapor 的全部设置项：注册表里没有“仅用户可改”的黑名单，
 * 工具审批 / 隐私脱敏 / MCP 安全等域和普通设置一样可被模型修改
 * （工具本身是敏感工具，写入前弹窗让用户确认全部键值）。
 */

internal enum class SettingValueType(val jsonType: String) {
    BOOLEAN("boolean"),
    INTEGER("integer"),
    NUMBER("number"),
    STRING("string"),
    STRING_LIST("array"),
    NUMBER_LIST("array"),
    OBJECT_ARRAY("array"),
}

/** 设置项的展示 / schema 元数据（发给模型的 changes.properties 由这些条目生成）。 */
internal data class SettingSchemaEntry(
    val key: String,
    val description: String,
    val type: SettingValueType,
    val enumValues: List<String>? = null,
    val min: Double? = null,
    val max: Double? = null,
)

/** 可直接逐项应用的设置项：元数据 + 写入逻辑（抛 [SettingException] 表示值非法）。 */
internal data class SettingSpec(
    val key: String,
    val description: String,
    val type: SettingValueType,
    val enumValues: List<String>? = null,
    val min: Double? = null,
    val max: Double? = null,
    val apply: (ChatViewModel, JsonElement) -> String,
)

/** 单个设置键的应用结果；message 在成功时是新值说明，失败时是原因。 */
internal data class SettingApplyOutcome(
    val key: String,
    val ok: Boolean,
    val message: String,
)

internal class SettingException(message: String) : Exception(message)

internal fun onOffLabel(value: Boolean): String = if (value) "开启" else "关闭"

// ---- 值解析（internal：供 VaporSettingsRegistryExtra.kt 的扩展设置项复用） ----

internal fun parseBoolValue(key: String, element: JsonElement): Boolean {
    val primitive = element as? JsonPrimitive ?: throw SettingException("$key 需要 true / false")
    primitive.booleanOrNull?.let { return it }
    return when (primitive.contentOrNull?.trim()?.lowercase()) {
        "true", "1", "yes", "on", "开", "开启", "打开" -> true
        "false", "0", "no", "off", "关", "关闭", "停用" -> false
        else -> throw SettingException("$key 需要 true / false，收到：${primitive.contentOrNull}")
    }
}

internal fun parseNumValue(key: String, element: JsonElement): Double {
    val primitive = element as? JsonPrimitive ?: throw SettingException("$key 需要一个数字")
    val number = primitive.contentOrNull?.trim()?.toDoubleOrNull()
        ?: throw SettingException("$key 需要一个数字，收到：${primitive.contentOrNull}")
    if (!number.isFinite()) throw SettingException("$key 需要一个有效数字")
    return number
}

internal fun parseIntValue(key: String, element: JsonElement): Int {
    val number = parseNumValue(key, element)
    val rounded = number.roundToInt()
    if (number != rounded.toDouble()) throw SettingException("$key 需要整数，收到：$number")
    return rounded
}

internal fun parseStrValue(key: String, element: JsonElement): String {
    val primitive = element as? JsonPrimitive ?: throw SettingException("$key 需要一个字符串")
    return primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw SettingException("$key 不能为空")
}

internal fun parseStrListValue(key: String, element: JsonElement): List<String> = when (element) {
    is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
    is JsonPrimitive -> listOfNotNull(element.contentOrNull?.trim()?.takeIf(String::isNotEmpty))
    else -> throw SettingException("$key 需要字符串数组")
}

// ---- 通用设置项（逐项应用） ----

internal fun approvalSummary(viewModel: ChatViewModel, approval: ToolApprovalSettings): String {
    val tools = viewModel.toolInfos()
    val template = approval.normalized().activeTemplate()
    val exemptCount = template.autoApprovedTools.count { name -> tools.any { it.name == name && it.sensitive } }
    val modeText = if (template.confirmSensitive) {
        "敏感工具弹窗；已单独豁免 $exemptCount 个敏感工具"
    } else {
        "所有工具直接执行、不弹窗"
    }
    val blackText = if (template.commandBlacklist.isNotEmpty()) "；命令黑名单 ${template.commandBlacklist.size} 条" else ""
    return "${template.name}（$modeText$blackText）"
}

private fun applyModel(viewModel: ChatViewModel, query: String): String {
    val (provider, model) = viewModel.resolveModel(query)
        ?: throw SettingException("找不到可用模型：$query。可先调用 vapor_list_models 查看可用模型 id。")
    viewModel.applySelfSettings { it.selectModel(provider.id, model.modelId) }
    return "${provider.name} / ${model.title}（${provider.id}/${model.modelId}）"
}

private fun resolveSensitiveTools(viewModel: ChatViewModel, names: List<String>): List<String> {
    if (names.isEmpty()) throw SettingException("需要至少一个敏感工具名")
    val tools = viewModel.toolInfos()
    return names.map { name ->
        val match = tools.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: throw SettingException("找不到工具：$name。可调用 vapor_list_tools 查看。")
        if (!match.sensitive) throw SettingException("工具 ${match.name} 不是敏感工具，调用前本来就不需要确认。")
        match.name
    }.distinct()
}

internal fun boolSpec(key: String, description: String, apply: (ChatViewModel, Boolean) -> String): SettingSpec =
    SettingSpec(key, description, SettingValueType.BOOLEAN, apply = { vm, element -> apply(vm, parseBoolValue(key, element)) })

internal fun intSpec(
    key: String,
    description: String,
    min: Double?,
    max: Double?,
    apply: (ChatViewModel, Int) -> String,
): SettingSpec = SettingSpec(key, description, SettingValueType.INTEGER, min = min, max = max, apply = { vm, element ->
    apply(vm, parseIntValue(key, element))
})

internal fun strSpec(
    key: String,
    description: String,
    enumValues: List<String>? = null,
    apply: (ChatViewModel, String) -> String,
): SettingSpec = SettingSpec(key, description, SettingValueType.STRING, enumValues = enumValues, apply = { vm, element ->
    apply(vm, parseStrValue(key, element))
})

internal fun numSpec(
    key: String,
    description: String,
    min: Double?,
    max: Double?,
    apply: (ChatViewModel, Double) -> String,
): SettingSpec = SettingSpec(key, description, SettingValueType.NUMBER, min = min, max = max, apply = { vm, element ->
    apply(vm, parseNumValue(key, element))
})

internal fun strListSpec(key: String, description: String, apply: (ChatViewModel, List<String>) -> String): SettingSpec =
    SettingSpec(key, description, SettingValueType.STRING_LIST, apply = { vm, element ->
        apply(vm, parseStrListValue(key, element))
    })

/** 通知（设置 → 交互 → 通知）：单独一个列表拼到 [VAPOR_SETTING_SPECS] 后面，避免主列表的静态初始化块继续膨胀。 */
private val NOTIFICATION_SETTING_SPECS: List<SettingSpec> = listOf(
    boolSpec(
        "notification.enabled",
        "Notifications master switch: off stops task-finished and permission-request alerts (the ongoing notification of a running task is required by the foreground service and stays)",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(notification = it.notification.copy(enabled = enabled)) }
        "通知已${onOffLabel(enabled)}"
    },
    boolSpec(
        "notification.taskFinished",
        "Notification: alert when a background task finishes or fails (tap opens that conversation)",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(notification = it.notification.copy(taskFinished = enabled)) }
        "任务完成提醒已${onOffLabel(enabled)}"
    },
    boolSpec(
        "notification.permissionRequests",
        "Notification: alert when the agent needs the user — ask_question prompts, sensitive tool approvals, temporary redaction-off requests, external MCP confirmations",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(notification = it.notification.copy(permissionRequests = enabled)) }
        "权限请求提醒已${onOffLabel(enabled)}"
    },
)

/** 不分组、可独立应用的设置项。外观（appearance.*）与触感（haptic.*）走整组应用，不在这里。 */
internal val VAPOR_SETTING_SPECS: List<SettingSpec> = listOf(
    // ---- 界面语言 ----
    strSpec(
        "language",
        "Interface language: system (follow the system language), zh (Simplified Chinese), en (English)",
        listOf("system", "zh", "en"),
    ) { _, raw ->
        val lang = when (raw.trim().lowercase()) {
            "system", "auto", "follow", "跟随系统" -> VaporLanguage.SYSTEM
            "zh", "zh-cn", "zh_cn", "zh-hans", "chinese", "中文", "简体中文" -> VaporLanguage.ZH
            "en", "en-us", "en_us", "english", "英文" -> VaporLanguage.EN
            else -> throw SettingException("未知语言：$raw。可用：system / zh / en")
        }
        VaporI18n.selectLanguage(lang)
        "界面语言已设为：${lang.optionLabel()}"
    },

    // ---- 费用展示币种 ----
    strSpec(
        "displayCurrency",
        "Currency for showing estimated usage costs (usage page / context panel / usage tools): auto (follow interface language: Chinese → CNY, others → USD), CNY, USD. " +
            "A manual choice overrides the language default until set back to auto.",
        listOf("auto", "CNY", "USD"),
    ) { _, raw ->
        val code = when (raw.trim().lowercase()) {
            "auto", "language", "follow", "跟随语言" -> DisplayCurrency.AUTO
            "cny", "rmb", "¥", "人民币", "元" -> DisplayCurrency.CNY
            "usd", "\$", "美元", "美金" -> DisplayCurrency.USD
            else -> throw SettingException("未知币种：$raw。可用：auto / CNY / USD")
        }
        DisplayCurrency.select(code)
        val label = when (code) {
            DisplayCurrency.CNY -> "人民币 (CNY)"
            DisplayCurrency.USD -> "美元 (USD)"
            else -> "跟随语言（当前 ${DisplayCurrency.active}）"
        }
        "显示币种已设为：$label"
    },

    // ---- 模型与思考 ----
    strSpec("model", "Switch the active model: model id, display name, fuzzy fragment or provider/model", apply = ::applyModel),
    strSpec(
        "thinkingLevel",
        "Thinking level: off / default / minimal / low / medium / high / xhigh / max (normalized to the model's capability)",
        listOf("off", "default", "minimal", "low", "medium", "high", "xhigh", "max"),
    ) { vm, raw ->
        val level = parseSelfThinking(raw)
            ?: throw SettingException("未知思考强度：$raw。可用：off / default / minimal / low / medium / high / xhigh / max")
        vm.applySelfSettings { it.copy(thinkingLevel = level.name) }
        val option = EffortOption.fromWire(level.name)
        "${option.label}（${level.name.lowercase()}）"
    },
    boolSpec("speedMode", "Speed mode: fewer round trips and lower latency (local shortcuts, delta UI tree, lower thinking when speedLowThinking is on)") { vm, enabled ->
        vm.applySelfSettings { it.copy(speedMode = enabled) }
        "加速模式已${onOffLabel(enabled)}"
    },
    boolSpec("speedLowThinking", "Speed mode: cap the thinking level at low (default on; off keeps the configured level)") { vm, enabled ->
        vm.applySelfSettings { it.copy(speedLowThinking = enabled) }
        "加速时降低思考已${onOffLabel(enabled)}"
    },
    intSpec(
        "modelRetryMaxAttempts",
        "Model request auto-retry: max attempts per request including the first try (1–30; 1 disables automatic retry; default 3). Every request failure is retried (any HTTP status, network error or mid-stream interruption; only a user abort is excluded). Applies to chat, subagents, compaction summary and backup-model light tasks.",
        1.0,
        30.0,
    ) { vm, attempts ->
        val applied = vm.applySelfSettings {
            it.copy(
                modelRetryMaxAttempts = attempts.coerceIn(
                    VaporSettings.MIN_MODEL_RETRY_ATTEMPTS,
                    VaporSettings.MAX_MODEL_RETRY_ATTEMPTS,
                ),
            )
        }
        "模型请求最多尝试次数：${applied.modelRetryMaxAttempts} 次"
    },
    intSpec(
        "modelRetryBaseDelayMs",
        "Model request auto-retry: wait duration in milliseconds before every retry (1000–60000, default 1000, i.e. 1 second–1 minute); each retry waits the same duration (no per-attempt increase or error-type multiplier), and a longer server Retry-After is honored up to 60 seconds",
        1000.0,
        60_000.0,
    ) { vm, ms ->
        val applied = vm.applySelfSettings {
            it.copy(
                modelRetryBaseDelayMs = ms.coerceIn(
                    VaporSettings.MIN_MODEL_RETRY_BASE_DELAY_MS,
                    VaporSettings.MAX_MODEL_RETRY_BASE_DELAY_MS,
                ),
            )
        }
        "重试时长：${applied.modelRetryBaseDelayMs / 1000} 秒"
    },
    strSpec(
        "smallModel.model",
        "Backup model (formerly small model) used for light summary/analysis tasks — AI analysis of quick notes, experience card extraction, learning step summary and auto title summary: model id, display name, fuzzy fragment or provider/model; pass none to clear (fall back to the active model)",
    ) { vm, query ->
        if (query.lowercase() in setOf("none", "off", "clear", "无", "清除")) {
            vm.applySelfSettings { it.copy(smallModel = it.smallModel.copy(providerId = "", modelId = "")) }
            "替补模型已清除（使用当前模型）"
        } else {
            val (provider, model) = vm.resolveModel(query)
                ?: throw SettingException("找不到可用模型：$query。可先调用 vapor_list_models 查看可用模型 id。")
            vm.applySelfSettings {
                it.copy(smallModel = it.smallModel.copy(providerId = provider.id, modelId = model.modelId))
            }
            "替补模型：${provider.name} / ${model.title}（${provider.id}/${model.modelId}）"
        }
    },
    boolSpec("smallModel.autoTitle", "Backup model: auto-summarize a short conversation title after the first reply (default off)") { vm, enabled ->
        vm.applySelfSettings { it.copy(smallModel = it.smallModel.copy(autoTitle = enabled)) }
        "自动总结标题已${onOffLabel(enabled)}"
    },
    boolSpec("smallModel.memoryAnalysis", "Backup model: hand AI analysis of quick notes to the backup model (default on; off runs it on the active chat model)") { vm, enabled ->
        vm.applySelfSettings { it.copy(smallModel = it.smallModel.copy(memoryAnalysis = enabled)) }
        if (enabled) "闪记 AI 分析已交给替补模型" else "闪记 AI 分析已改用当前对话模型"
    },
    boolSpec("smallModel.experienceExtract", "Backup model: hand experience card extraction to the backup model (default on; off runs it on the active chat model)") { vm, enabled ->
        vm.applySelfSettings { it.copy(smallModel = it.smallModel.copy(experienceExtract = enabled)) }
        if (enabled) "经验卡提炼已交给替补模型" else "经验卡提炼已改用当前对话模型"
    },
    boolSpec("smallModel.learnSummary", "Backup model: hand recording step summary to the backup model (default on; off runs it on the active chat model)") { vm, enabled ->
        vm.applySelfSettings { it.copy(smallModel = it.smallModel.copy(learnSummary = enabled)) }
        if (enabled) "学习步骤总结已交给替补模型" else "学习步骤总结已改用当前对话模型"
    },

    // ---- 工具审批 ----
    strSpec(
        "toolApproval.mode",
        "Active approval template: ask (confirm as needed, default) / auto (no confirmation; root commands are allowed directly and the template's command blacklist still blocks matching commands) / full (everything allowed directly: no confirmation, no blacklist) / or any template id or name (switch to that template)",
        listOf("ask", "auto", "full"),
    ) { vm, raw ->
        val approval = vm.settings.toolApproval.normalized()
        val cleaned = raw.trim()
        val mode = parseSelfApprovalMode(raw)
            ?: approval.templates.firstOrNull {
                it.id.equals(cleaned, ignoreCase = true) || it.name.equals(cleaned, ignoreCase = true)
            }?.id
            ?: throw SettingException(
                "未知确认方式：$raw。可用：ask（按需确认）/ auto（无需确认）/ full（全部放行），或模板名：" +
                    approval.templates.joinToString("、") { "${it.name}(${it.id})" },
            )
        val applied = vm.applySelfSettings { s ->
            val current = s.toolApproval.normalized()
            s.copy(toolApproval = current.copy(mode = mode))
        }.toolApproval
        approvalSummary(vm, applied)
    },
    strListSpec(
        "toolApproval.exemptTools",
        "Sensitive tool names to exempt from the confirmation dialog (they run directly; applies to the active template)",
    ) { vm, names ->
        val resolved = resolveSensitiveTools(vm, names)
        val applied = vm.applySelfSettings { s ->
            s.copy(toolApproval = s.toolApproval.withActiveTemplate { t -> t.copy(autoApprovedTools = t.autoApprovedTools + resolved) })
        }.toolApproval
        "已豁免确认：${resolved.joinToString("、")}（${approvalSummary(vm, applied)}）"
    },
    strListSpec(
        "toolApproval.requireTools",
        "Sensitive tool names to restore the confirmation dialog for (undo an exemption; applies to the active template)",
    ) { vm, names ->
        val resolved = resolveSensitiveTools(vm, names)
        val applied = vm.applySelfSettings { s ->
            s.copy(toolApproval = s.toolApproval.withActiveTemplate { t -> t.copy(autoApprovedTools = t.autoApprovedTools - resolved.toSet()) })
        }.toolApproval
        "已恢复确认：${resolved.joinToString("、")}（${approvalSummary(vm, applied)}）"
    },
    boolSpec("toolApproval.clearExemptions", "true clears every per-tool approval exemption of the active template") { vm, clear ->
        if (!clear) {
            "未清除（值为 false）"
        } else {
            val applied = vm.applySelfSettings { s ->
                s.copy(toolApproval = s.toolApproval.withActiveTemplate { t -> t.copy(autoApprovedTools = emptySet()) })
            }.toolApproval
            "已清除全部工具豁免（${approvalSummary(vm, applied)}）"
        }
    },

    // ---- 编排 / 联网功能开关 ----
    boolSpec("features.subagent", "Enable/disable subagents") { vm, enabled ->
        vm.setSubagentEnabled(enabled)
        "子 Agent 已${onOffLabel(enabled)}"
    },
    boolSpec("features.toolSearch", "Enable/disable tool search (tool_search, deferred tools must be searched before use)") { vm, enabled ->
        vm.setToolSearchEnabled(enabled)
        "工具搜索已${onOffLabel(enabled)}"
    },
    intSpec("features.maxSubagentTurns", "Max turns for subagents (1–20)", 1.0, 20.0) { vm, turns ->
        vm.setMaxSubagentTurns(turns)
        "子 Agent 最大轮数：${vm.maxSubagentTurns()}"
    },
    boolSpec("features.webSearch", "Enable/disable web search (web_search / web_fetch)") { vm, enabled ->
        vm.applySelfSettings { s -> s.copy(webSearch = s.webSearch.copy(enabled = enabled).clamped()) }
        "联网搜索已${onOffLabel(enabled)}"
    },
    // ---- 上下文压缩（编排页 → 上下文压缩） ----
    boolSpec("compaction.autoCompact", "Enable/disable automatic context compaction (older messages are summarized automatically); manual /compact still works when off") { vm, enabled ->
        vm.setAutoCompactEnabled(enabled)
        "自动压缩已${onOffLabel(enabled)}"
    },
    intSpec(
        "compaction.thresholdTokens",
        "Custom auto-compaction token threshold, 0 = follow model context window automatically, otherwise 2000–220000",
        0.0,
        220_000.0,
    ) { vm, tokens ->
        vm.setCompactionThresholdTokens(tokens)
        "压缩阈值：${vm.maxContextTokens()} tokens（${if (vm.compactionThresholdSetting() == 0) "跟随模型窗口" else "自定义"}）"
    },
    intSpec(
        "compaction.keepRecentMessages",
        "How many recent messages are kept verbatim when compacting (4–24)",
        4.0,
        24.0,
    ) { vm, count ->
        vm.setKeepRecentMessages(count)
        "保留最近 ${vm.keepRecentMessages()} 条消息"
    },
    strSpec(
        "features.webSearchPrefer",
        "Preferred online lookup when web search is on: web_search (search engine) / browser (built-in browser)",
        listOf("web_search", "browser"),
    ) { vm, raw ->
        val prefer = WebPreferIds.parse(raw)
            ?: throw SettingException("未知联网方式：$raw。可用：web_search / browser")
        vm.applySelfSettings { s -> s.copy(webSearch = s.webSearch.copy(prefer = prefer).clamped()) }
        "联网方式：${WebPreferIds.label(prefer)}"
    },
    strListSpec(
        "chatModeTools",
        "Tools available in chat mode when its tools switch is on (array of exact non-network tool names, e.g. [\"get_time\"]). " +
            "Network tools (web_search / web_fetch / browser) are independent of this list and the chat tools switch; they follow the network switch. " +
            "Only tools that are also enabled in the tool list are sent; task mode ignores this list and uses all enabled tools",
    ) { vm, names ->
        val known = vm.toolInfos().filter { it.group != GROUP_WEB && it.group != GROUP_BROWSER }.map { it.name }.toSet()
        val unknown = names.map { it.trim() }.firstOrNull { it.isNotEmpty() && it !in known }
        if (unknown != null) {
            throw SettingException("找不到工具：$unknown（联网工具 web_search / web_fetch / browser 由联网总开关控制，不能加入聊天模式工具清单）。可调用 vapor_list_tools 查看。")
        }
        val applied = vm.setChatModeTools(names)
        "聊天模式工具：${if (applied.isEmpty()) "无" else applied.joinToString("、")}"
    },

    // ---- 隐私 / 知识库 / 自动化 / 工具检索 / 虚拟屏 ----
    boolSpec("knowledge.enabled", "Knowledge base master switch") { vm, enabled ->
        vm.applySelfSettings { it.copy(knowledge = it.knowledge.copy(enabled = enabled).clamped()) }
        "知识库已${onOffLabel(enabled)}"
    },
    boolSpec("memory.enabled", "Memory master switch: assemble memory.md into each conversation and expose memory_read / memory_write; the file is kept when off") { vm, enabled ->
        vm.applySelfSettings { it.copy(memory = it.memory.copy(enabled = enabled).clamped()) }
        "记忆已${onOffLabel(enabled)}"
    },
    boolSpec("automation.enabled", "Automation / experience bank master switch") { vm, enabled ->
        vm.applySelfSettings { it.copy(automation = it.automation.copy(enabled = enabled).clamped()) }
        "自动化（经验库）已${onOffLabel(enabled)}"
    },
    boolSpec("toolRetrieval.enabled", "Tool retrieval (vector / keyword recall of the most relevant tools each turn)") { vm, enabled ->
        vm.applySelfSettings { it.copy(toolRetrieval = it.toolRetrieval.copy(enabled = enabled).clamped()) }
        "工具检索已${onOffLabel(enabled)}"
    },
    boolSpec("virtualDisplayHighPerf", "Virtual display live preview high-performance mode (60fps + native resolution; costs battery)") { vm, enabled ->
        vm.applySelfSettings { it.copy(virtualDisplayHighPerf = enabled) }
        "虚拟屏高性能模式已${onOffLabel(enabled)}"
    },
    intSpec("virtualDisplayMaxCount", "Max background virtual displays kept at once (2–4)", 2.0, 4.0) { vm, count ->
        val applied = vm.applySelfSettings { it.copy(virtualDisplayMaxCount = count) }
        "虚拟屏数量上限：${applied.virtualDisplayMaxCount}"
    },
    boolSpec("virtualDisplayAutoHandBack", "Virtual display: after a run finishes, automatically hand the app on that conversation's virtual display back to the user on the main screen (moves the task to the real foreground and releases the virtual display)") { vm, enabled ->
        vm.applySelfSettings { it.copy(virtualDisplayAutoHandBack = enabled) }
        "虚拟屏自动交回给用户已${onOffLabel(enabled)}"
    },
    boolSpec("virtualDisplayReleaseToSavePower", "Virtual display: after a run finishes, automatically release that conversation's virtual display to save battery (close it when it was not handed back)") { vm, enabled ->
        vm.applySelfSettings { it.copy(virtualDisplayReleaseToSavePower = enabled) }
        "虚拟屏释放以省电已${onOffLabel(enabled)}"
    },
    intSpec(
        "virtualDisplayReleaseDelaySec",
        "Virtual display: seconds to wait after a run finishes before auto-hand-back / releasing the virtual display " +
            "(0 = immediately; 0–300 in 5-second steps, then 600 / 1200 / 2400 / 3600; -1 = never release)",
        -1.0,
        3600.0,
    ) { vm, seconds ->
        val applied = vm.applySelfSettings {
            it.copy(virtualDisplayReleaseDelaySec = VirtualDisplayReleaseDelay.normalize(seconds))
        }
        val delay = applied.virtualDisplayReleaseDelaySec
        if (delay == VirtualDisplayReleaseDelay.NEVER) {
            "虚拟屏结束后延迟释放：不释放"
        } else {
            "虚拟屏结束后延迟释放：$delay 秒"
        }
    },

    // ---- 省电策略（设置 → 性能 → 省电策略） ----
    strSpec(
        "powerSave.mode",
        "Power-saving policy: off (app policy off; system Battery Saver still degrades as before) / smart (auto enter on system power saver or low battery) / ultra (strongest saving until charging)",
        listOf("off", "smart", "ultra"),
    ) { vm, raw ->
        val mode = when (raw.trim().lowercase()) {
            "off", "none", "关闭", "关" -> PowerSaveSettings.MODE_OFF
            "smart", "auto", "智能" -> PowerSaveSettings.MODE_SMART
            "ultra", "max", "extreme", "极致", "极致省电" -> PowerSaveSettings.MODE_ULTRA
            else -> throw SettingException("未知省电档位：$raw。可用：off / smart / ultra")
        }
        vm.applySelfSettings { it.copy(powerSave = it.powerSave.copy(mode = mode).normalized()) }
        "省电策略：${PowerSaveSettings(mode = mode).modeLabel}"
    },
    boolSpec("powerSave.followSystem", "Power-saving smart mode: follow system Battery Saver") { vm, enabled ->
        vm.applySelfSettings { it.copy(powerSave = it.powerSave.copy(followSystem = enabled).normalized()) }
        "跟随系统省电模式已${onOffLabel(enabled)}"
    },
    intSpec(
        "powerSave.batteryThreshold",
        "Power-saving smart mode: enter when battery percent ≤ threshold (0 disables; otherwise clamped to 5–50)",
        0.0,
        50.0,
    ) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(powerSave = it.powerSave.copy(batteryThreshold = value).normalized()) }
        val threshold = applied.powerSave.batteryThreshold
        if (threshold <= 0) "低电量自动省电已关闭" else "电量 ≤ ${threshold}% 自动进入省电"
    },
    boolSpec("powerSave.exitWhenCharging", "Power-saving: exit automatically while charging") { vm, enabled ->
        vm.applySelfSettings { it.copy(powerSave = it.powerSave.copy(exitWhenCharging = enabled).normalized()) }
        "插电自动退出省电已${onOffLabel(enabled)}"
    },
    boolSpec(
        "powerSave.keepScreenOnForeground",
        "Power-saving: keep the real (foreground) screen on while the agent is operating the foreground screen, so screen timeout doesn't interrupt a foreground task (default on; independent of the power-saving level)",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(powerSave = it.powerSave.copy(keepScreenOnForeground = enabled).normalized()) }
        "前台屏时恒亮屏已${onOffLabel(enabled)}"
    },

    // ---- 工作台浏览器 / 终端（设置 → 能力与性能 → 网络能力 / 终端，与浏览器、终端右下角的设置面板同一份） ----
    boolSpec(
        "browser.enabled",
        "Built-in browser tool master switch: off stops sending or running the `browser` tool for the model (the workbench browser UI itself stays usable)",
    ) { vm, enabled ->
        val applied = vm.applySelfSettings { it.copy(browser = it.browser.copy(enabled = enabled)) }
        "内置浏览器已${onOffLabel(applied.browser.enabled)}"
    },
    strSpec(
        "browser.userAgent",
        "Built-in browser User-Agent preset: default (system WebView UA) / android (mobile Chrome UA) / desktop (desktop Chrome UA) / iphone (Safari iOS UA) / custom (use browser.customUserAgent)",
        listOf("default", "android", "desktop", "iphone", "custom"),
    ) { vm, raw ->
        val mode = when (raw.trim().lowercase()) {
            "default", "system", "默认", "系统", "系统默认" -> BrowserSettings.UA_DEFAULT
            "android", "mobile", "phone", "手机", "安卓" -> BrowserSettings.UA_ANDROID
            "desktop", "pc", "桌面", "桌面版" -> BrowserSettings.UA_DESKTOP
            "iphone", "ios", "safari" -> BrowserSettings.UA_IPHONE
            "custom", "自定义" -> BrowserSettings.UA_CUSTOM
            else -> throw SettingException("未知 UA 预设：$raw。可用：default / android / desktop / iphone / custom")
        }
        val applied = vm.applySelfSettings { it.copy(browser = it.browser.copy(userAgentMode = mode).normalized()) }
        "浏览器 UA：${applied.browser.userAgentLabel}"
    },
    strSpec(
        "browser.searchEngine",
        "Built-in browser preferred search engine: bing / baidu / google / duckduckgo",
        listOf("bing", "baidu", "google", "duckduckgo"),
    ) { vm, raw ->
        val engine = BrowserSearchEngine.fromPersisted(raw)
        val applied = vm.applySelfSettings { it.copy(browser = it.browser.copy(searchEngine = engine.persisted).normalized()) }
        "浏览器搜索引擎：${applied.browser.activeSearchEngine.label}"
    },
    SettingSpec(
        "browser.customUserAgent",
        "Built-in browser custom User-Agent string (only used when browser.userAgent = custom; an empty string falls back to the system default UA)",
        SettingValueType.STRING,
    ) { vm, element ->
        val raw = (element as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val cleaned = raw.filter { it >= ' ' && it != '\u007f' }.take(BrowserSettings.MAX_UA_LENGTH)
        val applied = vm.applySelfSettings { it.copy(browser = it.browser.copy(customUserAgent = cleaned).normalized()) }
        if (applied.browser.customUserAgent.isEmpty()) "自定义 UA 已清空（回退系统默认）" else "自定义 UA 已保存"
    },
    intSpec(
        "browser.defaultSize",
        "Built-in browser default size (WebView textZoom percent, 50–200; 100 = standard)",
        50.0,
        200.0,
    ) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(browser = it.browser.copy(defaultSize = value).normalized()) }
        "浏览器默认大小：${applied.browser.defaultSize}%"
    },
    boolSpec(
        "browser.defaultDesktopSite",
        "Built-in browser default view: true = request desktop sites by default (desktop UA for pages that hide content in mobile view), false = mobile sites",
    ) { vm, enabled ->
        val applied = vm.applySelfSettings { it.copy(browser = it.browser.copy(defaultDesktopSite = enabled).normalized()) }
        "浏览器默认访问方式：${if (applied.browser.defaultDesktopSite) "电脑版" else "手机版"}"
    },
    numSpec(
        "terminal.fontSize",
        "Built-in terminal (Android terminal / Linux sandbox) font size in sp, 9–22 (0.5 step)",
        9.0,
        22.0,
    ) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(terminal = it.terminal.copy(fontSize = value.toFloat()).normalized()) }
        "终端字号：${applied.terminal.fontSizeLabel} sp"
    },
    numSpec(
        "terminal.lineHeight",
        "Built-in terminal line height multiplier, 1.0–1.6 (0.02 step; default 1.16)",
        1.0,
        1.6,
    ) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(terminal = it.terminal.copy(lineHeight = value.toFloat()).normalized()) }
        "终端行高：${applied.terminal.lineHeightLabel}"
    },
) + NOTIFICATION_SETTING_SPECS

// ---- 外观（appearance.*，整组一次应用） ----

internal val APPEARANCE_SETTING_ENTRIES: List<SettingSchemaEntry> = listOf(
    SettingSchemaEntry(
        "appearance.theme",
        "Theme mode: dark / light / system",
        SettingValueType.STRING,
        enumValues = listOf("dark", "light", "system"),
    ),
    SettingSchemaEntry(
        "appearance.accentColor",
        "Accent color: white / blue / teal / green / yellow / orange / red / pink / purple, auto (follow the background automatically), or #RRGGBB hex for a custom accent",
        SettingValueType.STRING,
    ),
    SettingSchemaEntry(
        "appearance.accentCustom",
        "Custom accent color as hex (#RRGGBB) — also switches appearance.accentColor to custom",
        SettingValueType.STRING,
    ),
    SettingSchemaEntry(
        "appearance.iconFollowsAccent",
        "Whether the home-screen app icon follows the accent color: true switches the icon with the theme color, false keeps the default blue icon",
        SettingValueType.BOOLEAN,
    ),
    SettingSchemaEntry(
        "appearance.chatLineHeight",
        "Chat body line height in sp, range 24–36 (0.5sp step)",
        SettingValueType.NUMBER,
        min = 24.0,
        max = 36.0,
    ),
    SettingSchemaEntry(
        "appearance.uiScale",
        "Global interface scale 0.8–1.3 (0.05 step; 1.0 = standard, and 100% now renders at the previous 105% baseline). Scales every interface element including text",
        SettingValueType.NUMBER,
        min = MIN_UI_SCALE.toDouble(),
        max = MAX_UI_SCALE.toDouble(),
    ),
    SettingSchemaEntry(
        "appearance.fontScale",
        "Font size scale 0.85–1.4 (0.05 step; 1.0 = standard). Scales text only, not buttons or spacing",
        SettingValueType.NUMBER,
        min = MIN_FONT_SCALE.toDouble(),
        max = MAX_FONT_SCALE.toDouble(),
    ),
    SettingSchemaEntry(
        "appearance.thinkingDisplay",
        "How the thinking / work process is expanded by default in chat: " +
            "collapsed (全折叠，始终收起，点摘要行才展开) / " +
            "while_thinking (思考时显示，思考时自动展开，工具调用 / 等待阶段保持展开；模型还在流式写的文字先留在工作过程里，确认是最终回答后立刻收起) / " +
            "stage_only (仅显示阶段文本，流式期间有阶段文本时自动展开，自动展开区只显示阶段文本、隐藏思考块与工具调用；可手动展开查看完整思考过程与工具调用；确认最终回答后立刻收起) / " +
            "expanded (全显示，始终展开)",
        SettingValueType.STRING,
        enumValues = listOf("collapsed", "while_thinking", "stage_only", "expanded"),
    ),
    SettingSchemaEntry(
        "appearance.chatShowAvatars",
        "Whether chat messages show sender avatars in the chat page only (Bubble-style: persona avatar above assistant messages, user avatar on the right of user messages)",
        SettingValueType.BOOLEAN,
    ),
    SettingSchemaEntry(
        "appearance.wallpaperBlur",
        "Dark-mode wallpaper blur 0–100% (fixed mode); in range mode, when min/max are not given, sets both",
        SettingValueType.NUMBER,
        min = 0.0,
        max = 100.0,
    ),
    SettingSchemaEntry(
        "appearance.wallpaperBlurMode",
        "Dark-mode wallpaper blur mode: fixed (same blur on every page) / range (minimum on the main screen, maximum on the chat page)",
        SettingValueType.STRING,
        enumValues = listOf("fixed", "range"),
    ),
    SettingSchemaEntry(
        "appearance.wallpaperBlurMin",
        "Dark-mode range blur: minimum blur on the main screen (conversation list), 0–100%",
        SettingValueType.NUMBER,
        min = 0.0,
        max = 100.0,
    ),
    SettingSchemaEntry(
        "appearance.wallpaperBlurMax",
        "Dark-mode range blur: maximum blur on the chat page, 0–100%",
        SettingValueType.NUMBER,
        min = 0.0,
        max = 100.0,
    ),
    SettingSchemaEntry(
        "appearance.wallpaperTransparency",
        "Dark-mode page backdrop transparency 0–100% (0 = opaque, 100 = fully transparent)",
        SettingValueType.NUMBER,
        min = 0.0,
        max = 100.0,
    ),
    SettingSchemaEntry(
        "appearance.gradientWallpaper",
        "Dark-mode animated gradient wallpaper preset: " +
            GradientWallpaper.entries.joinToString(" / ") { "${it.id}(${it.label})" } +
            " / custom (colors from appearance.gradientColors) / none (turn the animated gradient off)",
        SettingValueType.STRING,
        enumValues = GradientWallpaper.entries.map { it.id } + listOf(CUSTOM_GRADIENT_ID, "none"),
    ),
    SettingSchemaEntry(
        "appearance.gradientColors",
        "Dark-mode custom gradient colors: 1–4 hex colors, comma separated or string array, e.g. #2DE2E6,#4A7DFF,#8B5CF6 (switches to custom automatically)",
        SettingValueType.STRING_LIST,
    ),
    SettingSchemaEntry(
        "appearance.gradientSpeed",
        "Dark-mode animated gradient flow speed multiplier, 0.25–3 (1 default)",
        SettingValueType.NUMBER,
        min = 0.25,
        max = 3.0,
    ),
    SettingSchemaEntry(
        "appearance.clearWallpaper",
        "true clears the dark-mode wallpaper (image, solid color and animated gradient); the light-mode background is untouched",
        SettingValueType.BOOLEAN,
    ),
    SettingSchemaEntry(
        "appearance.solidBackgroundColor",
        "Dark-mode solid color background as a hex color, e.g. #0B1B30 or #F5F5F3; none turns the solid background off. Does not switch light/dark theme tokens",
        SettingValueType.STRING,
    ),
    SettingSchemaEntry(
        "appearance.lightWallpaperBlur",
        "Light-mode wallpaper blur 0–100% (fixed mode); in range mode, when min/max are not given, sets both",
        SettingValueType.NUMBER,
        min = 0.0,
        max = 100.0,
    ),
    SettingSchemaEntry(
        "appearance.lightWallpaperBlurMode",
        "Light-mode wallpaper blur mode: fixed / range (minimum on the main screen, maximum on the chat page)",
        SettingValueType.STRING,
        enumValues = listOf("fixed", "range"),
    ),
    SettingSchemaEntry(
        "appearance.lightWallpaperBlurMin",
        "Light-mode range blur: minimum blur on the main screen, 0–100%",
        SettingValueType.NUMBER,
        min = 0.0,
        max = 100.0,
    ),
    SettingSchemaEntry(
        "appearance.lightWallpaperBlurMax",
        "Light-mode range blur: maximum blur on the chat page, 0–100%",
        SettingValueType.NUMBER,
        min = 0.0,
        max = 100.0,
    ),
    SettingSchemaEntry(
        "appearance.lightWallpaperTransparency",
        "Light-mode page backdrop transparency 0–100% (0 = opaque, 100 = fully transparent)",
        SettingValueType.NUMBER,
        min = 0.0,
        max = 100.0,
    ),
    SettingSchemaEntry(
        "appearance.lightGradientWallpaper",
        "Light-mode animated gradient wallpaper preset: " +
            GradientWallpaper.entries.joinToString(" / ") { "${it.id}(${it.label})" } +
            " / custom (colors from appearance.lightGradientColors) / none",
        SettingValueType.STRING,
        enumValues = GradientWallpaper.entries.map { it.id } + listOf(CUSTOM_GRADIENT_ID, "none"),
    ),
    SettingSchemaEntry(
        "appearance.lightGradientColors",
        "Light-mode custom gradient colors: 1–4 hex colors, comma separated or string array (switches to custom automatically)",
        SettingValueType.STRING_LIST,
    ),
    SettingSchemaEntry(
        "appearance.lightGradientSpeed",
        "Light-mode animated gradient flow speed multiplier, 0.25–3 (1 default)",
        SettingValueType.NUMBER,
        min = 0.25,
        max = 3.0,
    ),
    SettingSchemaEntry(
        "appearance.lightClearWallpaper",
        "true clears the light-mode wallpaper (image, solid color and animated gradient); the dark-mode background is untouched",
        SettingValueType.BOOLEAN,
    ),
    SettingSchemaEntry(
        "appearance.lightSolidBackgroundColor",
        "Light-mode solid color background as a hex color; none turns it off. Does not switch light/dark theme tokens",
        SettingValueType.STRING,
    ),
    SettingSchemaEntry(
        "appearance.disableBlur",
        "Disable all background blur effects (saves GPU work; default false)",
        SettingValueType.BOOLEAN,
    ),
    SettingSchemaEntry(
        "appearance.disableBlurInPowerSave",
        "Also disable background blur while power saving is active (default true)",
        SettingValueType.BOOLEAN,
    ),
)

private val APPEARANCE_KEYS: Set<String> = APPEARANCE_SETTING_ENTRIES.map { it.key }.toSet()

private fun buildAppearance(viewModel: ChatViewModel, patch: Map<String, JsonElement>): AppearanceSettings {
    patch.keys.firstOrNull { it !in APPEARANCE_KEYS }?.let { throw SettingException(unknownKeyMessage(it)) }
    val current = viewModel.appearance
    val nextThemeMode: ThemeMode? = patch["appearance.theme"]?.let { element ->
        val raw = parseStrValue("appearance.theme", element).lowercase()
        when (raw) {
            "dark", "深色", "暗色", "night", "黑" -> ThemeMode.DARK
            "light", "浅色", "亮色", "day", "白" -> ThemeMode.LIGHT
            "system", "auto", "system_dark", "跟随系统", "系统", "自动" -> ThemeMode.SYSTEM
            else -> throw SettingException("未知主题模式：$raw。可用：dark（深色）/ light（浅色）/ system（跟随系统）")
        }
    }
    var nextAccentColor: String? = null
    var nextAccentCustom: String? = null
    patch["appearance.accentColor"]?.let { element ->
        val accentRaw = parseStrValue("appearance.accentColor", element)
        val customHex = normalizeGradientHex(accentRaw)
        when {
            accentRaw.equals("auto", ignoreCase = true) || accentRaw == "自动" -> nextAccentColor = ACCENT_AUTO
            accentRaw.startsWith("#") || customHex != null -> {
                if (customHex == null) throw SettingException("无法解析强调色：$accentRaw，请使用 #RRGGBB 或 #RGB 格式")
                nextAccentColor = ACCENT_CUSTOM
                nextAccentCustom = customHex
            }
            else -> {
                val parsed = parseSelfAccent(accentRaw) ?: throw SettingException(
                    "未知强调色：$accentRaw。可用：auto / white / blue / teal / green / yellow / orange / red / pink / purple，或 #RRGGBB",
                )
                nextAccentColor = parsed.persistedValue
            }
        }
    }
    val lineRaw = patch["appearance.chatLineHeight"]?.let { parseNumValue("appearance.chatLineHeight", it) }
    val iconFollowsRaw = patch["appearance.iconFollowsAccent"]?.let {
        parseBoolValue("appearance.iconFollowsAccent", it)
    }
    val disableBlurRaw = patch["appearance.disableBlur"]?.let { parseBoolValue("appearance.disableBlur", it) }
    val disableBlurInPowerSaveRaw = patch["appearance.disableBlurInPowerSave"]?.let {
        parseBoolValue("appearance.disableBlurInPowerSave", it)
    }
    val chatShowAvatarsRaw = patch["appearance.chatShowAvatars"]?.let {
        parseBoolValue("appearance.chatShowAvatars", it)
    }
    patch["appearance.accentCustom"]?.let { element ->
        val raw = parseStrValue("appearance.accentCustom", element)
        val hex = normalizeGradientHex(raw)
            ?: throw SettingException("无法解析自定义强调色：$raw，请使用 #RRGGBB 或 #RGB 格式")
        if (nextAccentColor == null) {
            nextAccentColor = ACCENT_CUSTOM
            nextAccentCustom = hex
        } else if (nextAccentColor == ACCENT_CUSTOM) {
            nextAccentCustom = hex
        }
    }
    val uiScaleRaw = patch["appearance.uiScale"]?.let { parseNumValue("appearance.uiScale", it) }
    val fontScaleRaw = patch["appearance.fontScale"]?.let { parseNumValue("appearance.fontScale", it) }
    val thinkingDisplayRaw: ThinkingDisplay? = patch["appearance.thinkingDisplay"]?.let { element ->
        val raw = parseStrValue("appearance.thinkingDisplay", element).lowercase()
        when (raw) {
            "collapsed", "collapse", "all_collapsed", "fold", "fold_all", "全折叠" -> ThinkingDisplay.COLLAPSED
            "while_thinking", "whilethinking", "thinking", "stream", "auto", "思考时显示", "思考时" -> ThinkingDisplay.WHILE_THINKING
            "stage_only", "stageonly", "stage", "only_stage", "仅显示阶段文本", "阶段文本" -> ThinkingDisplay.STAGE_ONLY
            "expanded", "expand", "all", "always", "全显示", "展开" -> ThinkingDisplay.EXPANDED
            else -> throw SettingException(
                "未知思考过程展开方式：$raw。可用：collapsed（全折叠）/ while_thinking（思考时显示）/ stage_only（仅显示阶段文本）/ expanded（全显示）",
            )
        }
    }
    val normalizedCurrent = current.normalized()
    val nextDarkBackground = parseAppearanceBackground(patch, normalizedCurrent.background(isLight = false), isLight = false)
    val nextLightBackground = parseAppearanceBackground(patch, normalizedCurrent.background(isLight = true), isLight = true)
    return normalizedCurrent.copy(
        themeMode = nextThemeMode?.persistedValue ?: current.themeMode,
        accentColor = nextAccentColor ?: current.accentColor,
        accentCustom = nextAccentCustom ?: current.accentCustom,
        iconFollowsAccent = iconFollowsRaw ?: current.iconFollowsAccent,
        disableBlur = disableBlurRaw ?: current.disableBlur,
        disableBlurInPowerSave = disableBlurInPowerSaveRaw ?: current.disableBlurInPowerSave,
        chatLineHeight = lineRaw?.let { normalizeChatLineHeight(it.toFloat()) } ?: current.chatLineHeight,
        uiScale = uiScaleRaw?.let { normalizeUiScale(it.toFloat()) } ?: current.uiScale,
        fontScale = fontScaleRaw?.let { normalizeFontScale(it.toFloat()) } ?: current.fontScale,
        thinkingDisplay = thinkingDisplayRaw?.persistedValue ?: current.thinkingDisplay,
        chatShowAvatars = chatShowAvatarsRaw ?: current.chatShowAvatars,
    )
        .withBackground(isLight = false, background = nextDarkBackground)
        .withBackground(isLight = true, background = nextLightBackground)
        .normalized()
}

private fun appearanceBackgroundKey(isLight: Boolean, field: String): String =
    if (isLight) {
        "appearance.light${field.replaceFirstChar { it.uppercase() }}"
    } else {
        "appearance.$field"
    }

/** 解析单套（深色或浅色）背景补丁；未出现的键沿用该套当前值，另一套完全不受影响。 */
private fun parseAppearanceBackground(
    patch: Map<String, JsonElement>,
    current: AppearanceBackground,
    isLight: Boolean,
): AppearanceBackground {
    val blurKey = appearanceBackgroundKey(isLight, "wallpaperBlur")
    val blurModeKey = appearanceBackgroundKey(isLight, "wallpaperBlurMode")
    val blurMinKey = appearanceBackgroundKey(isLight, "wallpaperBlurMin")
    val blurMaxKey = appearanceBackgroundKey(isLight, "wallpaperBlurMax")
    val transparencyKey = appearanceBackgroundKey(isLight, "wallpaperTransparency")
    val gradientKey = appearanceBackgroundKey(isLight, "gradientWallpaper")
    val colorsKey = appearanceBackgroundKey(isLight, "gradientColors")
    val speedKey = appearanceBackgroundKey(isLight, "gradientSpeed")
    val clearKey = appearanceBackgroundKey(isLight, "clearWallpaper")
    val solidKey = appearanceBackgroundKey(isLight, "solidBackgroundColor")

    val blurRaw = patch[blurKey]?.let { parseNumValue(blurKey, it) }
    val blurMode: WallpaperBlurMode? = patch[blurModeKey]?.let { element ->
        val raw = parseStrValue(blurModeKey, element).lowercase()
        when (raw) {
            "fixed", "fix", "固定", "固定模糊", "same", "一样", "相同", "一致" -> WallpaperBlurMode.FIXED
            "range", "minmax", "min-max", "min_max", "min/max", "最小最大", "最小–最大", "最小-最大", "最大最小" -> WallpaperBlurMode.RANGE
            else -> throw SettingException("未知壁纸模糊模式：$raw。可用：fixed（固定）/ range（最小–最大）")
        }
    }
    val blurMinRaw = patch[blurMinKey]?.let { parseNumValue(blurMinKey, it) }
    val blurMaxRaw = patch[blurMaxKey]?.let { parseNumValue(blurMaxKey, it) }
    val transparencyRaw = patch[transparencyKey]?.let { parseNumValue(transparencyKey, it) }
    var clearGradient = false
    val gradient: GradientWallpaper? = patch[gradientKey]?.let { element ->
        val raw = parseStrValue(gradientKey, element)
        if (raw.lowercase() in setOf("none", "off", "无", "关闭")) {
            clearGradient = true
            null
        } else {
            GradientWallpaper.fromInput(raw) ?: throw SettingException(
                "未知动态渐变预设：$raw。可用：" +
                    GradientWallpaper.entries.joinToString(" / ") { "${it.id}(${it.label})" } + " / none",
            )
        }
    }
    val clear = patch[clearKey]?.let { parseBoolValue(clearKey, it) } == true
    val customColors: List<String>? = patch[colorsKey]?.let { element ->
        val text = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }.joinToString(",")
            is JsonPrimitive -> element.contentOrNull.orEmpty()
            else -> throw SettingException("$colorsKey 需要 1–4 个十六进制颜色（逗号分隔或字符串数组）")
        }
        val parts = text.split(',', '，', ';', '；', ' ', '\n', '\t').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) throw SettingException("$colorsKey 为空，请提供 1–4 个十六进制颜色，例如 #2DE2E6,#4A7DFF")
        val bad = parts.firstOrNull { normalizeGradientHex(it) == null || parseGradientHexOrNull(it) == null }
        if (bad != null) throw SettingException("无法解析颜色：$bad，请使用 #RRGGBB 或 #RGB 格式")
        if (parts.size > MAX_GRADIENT_COLORS) {
            throw SettingException("自定义渐变最多 ${MAX_GRADIENT_COLORS} 种颜色，当前给了 ${parts.size} 种")
        }
        parts.mapNotNull(::normalizeGradientHex)
    }
    val speedRaw = patch[speedKey]?.let { parseNumValue(speedKey, it) }
    // 纯色背景：十六进制颜色开启纯色背景（会清掉图片 / 动态渐变），none / off 关闭。
    var clearSolid = false
    val solidHex: String? = patch[solidKey]?.let { element ->
        val raw = parseStrValue(solidKey, element).trim()
        if (raw.lowercase() in setOf("none", "off", "无", "关闭")) {
            clearSolid = true
            null
        } else {
            normalizeGradientHex(raw) ?: throw SettingException("无法解析纯色背景：$raw，请使用 #RRGGBB 或 #RGB 格式")
        }
    }

    val nextBlurValue = blurRaw?.let { normalizeSelfPercent(it) } ?: current.wallpaperBlur
    val nextBlurMode = blurMode ?: current.blurMode
    var nextBlurMin = blurMinRaw?.let { normalizeSelfPercent(it) } ?: current.wallpaperBlurMin
    var nextBlurMax = blurMaxRaw?.let { normalizeSelfPercent(it) } ?: current.wallpaperBlurMax
    if (blurRaw != null && blurMinRaw == null && blurMaxRaw == null && nextBlurMode == WallpaperBlurMode.RANGE) {
        // 最小–最大模式下只传了旧的 wallpaper_blur：同时作为最小 / 最大模糊，保证改动看得见。
        nextBlurMin = nextBlurValue
        nextBlurMax = nextBlurValue
    }
    if (blurMode == WallpaperBlurMode.RANGE && current.blurMode == WallpaperBlurMode.FIXED &&
        blurMinRaw == null && blurMaxRaw == null
    ) {
        // 从固定切到最小–最大：以当前模糊值为起点（两者先一致），之后再各自调整。
        nextBlurMin = nextBlurValue
        nextBlurMax = nextBlurValue
    }
    return current.copy(
        wallpaperBlur = nextBlurValue,
        wallpaperBlurMode = nextBlurMode.persistedValue,
        wallpaperBlurMin = nextBlurMin,
        wallpaperBlurMax = nextBlurMax,
        wallpaperTransparency = transparencyRaw?.let { normalizeSelfPercent(it) } ?: current.wallpaperTransparency,
        wallpaperPath = if (clear || solidHex != null) null else current.wallpaperPath,
        gradientWallpaper = when {
            clear || clearGradient || solidHex != null -> null
            customColors != null -> CUSTOM_GRADIENT_ID
            gradient != null -> gradient.id
            else -> current.gradientWallpaper
        },
        gradientColors = customColors ?: current.gradientColors,
        gradientSpeed = speedRaw?.let { normalizeGradientSpeed(it.toFloat()) } ?: current.gradientSpeed,
        solidBackgroundColor = when {
            clear || clearSolid -> null
            solidHex != null -> solidHex
            gradient != null || customColors != null -> null
            else -> current.solidBackgroundColor
        },
    )
}

private val APPEARANCE_BACKGROUND_FIELDS = setOf(
    "wallpaperBlur",
    "wallpaperBlurMode",
    "wallpaperBlurMin",
    "wallpaperBlurMax",
    "wallpaperTransparency",
    "gradientWallpaper",
    "gradientColors",
    "gradientSpeed",
    "clearWallpaper",
    "solidBackgroundColor",
)

private fun describeAppearanceBackgroundValue(
    field: String,
    background: AppearanceBackground,
    isLight: Boolean,
): String {
    val label = if (isLight) "浅色" else "深色"
    return when (field) {
        "wallpaperBlur" -> "${label}模糊 ${(normalizeUnitFraction(background.wallpaperBlur) * 100).roundToInt()}%"
        "wallpaperBlurMode" -> background.blurMode.label
        "wallpaperBlurMin" -> "${(normalizeUnitFraction(background.wallpaperBlurMin) * 100).roundToInt()}%"
        "wallpaperBlurMax" -> "${(normalizeUnitFraction(background.wallpaperBlurMax) * 100).roundToInt()}%"
        "wallpaperTransparency" -> "${label}底色透明度 ${(normalizeUnitFraction(background.wallpaperTransparency) * 100).roundToInt()}%"
        "gradientWallpaper" -> if (background.hasGradientWallpaper) background.gradientLabel else "关闭"
        "gradientColors" -> background.customGradientColors.joinToString("/").ifEmpty { "（无）" }
        "gradientSpeed" -> "${background.gradientSpeed}×"
        "clearWallpaper" -> if (background.hasWallpaper) "未清除（值为 false 时保持当前${label}壁纸）" else "已清除${label}壁纸"
        "solidBackgroundColor" -> if (background.hasSolidBackground) {
            "${label}纯色背景 ${background.solidColorHex}（${background.solidBackgroundLabel}）"
        } else {
            "关闭"
        }
        else -> "已更新"
    }
}

private fun describeAppearanceValue(key: String, next: AppearanceSettings): String {
    if (key.startsWith("appearance.light")) {
        val field = key.removePrefix("appearance.light").replaceFirstChar { it.lowercase() }
        if (field in APPEARANCE_BACKGROUND_FIELDS) {
            return describeAppearanceBackgroundValue(field, next.background(isLight = true), isLight = true)
        }
    }
    val baseField = key.removePrefix("appearance.")
    if (baseField in APPEARANCE_BACKGROUND_FIELDS) {
        return describeAppearanceBackgroundValue(baseField, next.background(isLight = false), isLight = false)
    }
    return when (key) {
        "appearance.theme" -> next.themeLabel
        "appearance.accentColor" -> next.accentLabel
        "appearance.accentCustom" -> "自定义强调色 ${next.customAccentHex}"
        "appearance.iconFollowsAccent" -> if (next.iconFollowsAccent) "跟随主题色" else "固定默认图标"
        "appearance.disableBlur" -> onOffLabel(next.disableBlur)
        "appearance.disableBlurInPowerSave" -> onOffLabel(next.disableBlurInPowerSave)
        "appearance.chatLineHeight" -> formatChatLineHeight(next.chatLineHeight)
        "appearance.uiScale" -> "界面缩放 ${formatScalePercent(next.uiScale)}"
        "appearance.fontScale" -> "字体大小 ${formatScalePercent(next.fontScale)}"
        "appearance.thinkingDisplay" -> "思考过程 ${next.thinkingDisplayLabel}"
        "appearance.chatShowAvatars" -> onOffLabel(next.chatShowAvatars)
        else -> "已更新"
    }
}

private fun applyAppearanceGroup(viewModel: ChatViewModel, patch: Map<String, JsonElement>): List<SettingApplyOutcome> =
    try {
        val next = buildAppearance(viewModel, patch)
        viewModel.updateAppearance(next)
        patch.keys.map { key -> SettingApplyOutcome(key, true, describeAppearanceValue(key, next)) }
    } catch (e: SettingException) {
        patch.keys.map { key -> SettingApplyOutcome(key, false, e.message ?: "外观修改失败") }
    }

// ---- 触感（haptic.*，整组一次应用） ----

internal val HAPTIC_SETTING_ENTRIES: List<SettingSchemaEntry> = listOf(
    SettingSchemaEntry("haptic.enabled", "Haptic feedback master switch", SettingValueType.BOOLEAN),
    SettingSchemaEntry("haptic.outputPulse", "Output pulse haptic", SettingValueType.BOOLEAN),
    SettingSchemaEntry(
        "haptic.beat",
        "Haptic beat per character: char (per character) / soft (gentle) / punctuation (punctuation only)",
        SettingValueType.STRING,
        enumValues = listOf("char", "soft", "punctuation"),
    ),
    SettingSchemaEntry(
        "haptic.strength",
        "Haptic strength: light / medium / strong",
        SettingValueType.STRING,
        enumValues = listOf("light", "medium", "strong"),
    ),
    SettingSchemaEntry("haptic.accent", "Accent haptic", SettingValueType.BOOLEAN),
    SettingSchemaEntry("haptic.finishCue", "Finish cue haptic", SettingValueType.BOOLEAN),
    SettingSchemaEntry(
        "haptic.motor",
        "Motor type: linear (LRA) / eccentric (ERM)",
        SettingValueType.STRING,
        enumValues = listOf("linear", "eccentric"),
    ),
)

private val HAPTIC_KEYS: Set<String> = HAPTIC_SETTING_ENTRIES.map { it.key }.toSet()

private fun buildHaptic(viewModel: ChatViewModel, patch: Map<String, JsonElement>): HapticFeedbackSettings {
    patch.keys.firstOrNull { it !in HAPTIC_KEYS }?.let { throw SettingException(unknownKeyMessage(it)) }
    val current = viewModel.haptic
    val enabled = patch["haptic.enabled"]?.let { parseBoolValue("haptic.enabled", it) }
    val outputPulse = patch["haptic.outputPulse"]?.let { parseBoolValue("haptic.outputPulse", it) }
    val beat = patch["haptic.beat"]?.let { element ->
        val raw = parseStrValue("haptic.beat", element)
        parseSelfHapticBeat(raw) ?: throw SettingException("未知节拍：$raw。可用：char / soft / punctuation")
    }
    val strength = patch["haptic.strength"]?.let { element ->
        val raw = parseStrValue("haptic.strength", element)
        parseSelfHapticStrength(raw) ?: throw SettingException("未知力度：$raw。可用：light / medium / strong")
    }
    val accent = patch["haptic.accent"]?.let { parseBoolValue("haptic.accent", it) }
    val finishCue = patch["haptic.finishCue"]?.let { parseBoolValue("haptic.finishCue", it) }
    val motor = patch["haptic.motor"]?.let { element ->
        val raw = parseStrValue("haptic.motor", element)
        parseSelfHapticMotor(raw) ?: throw SettingException("未知马达类型：$raw。可用：linear / eccentric")
    }
    return current.copy(
        enabled = enabled ?: current.enabled,
        outputPulse = outputPulse ?: current.outputPulse,
        beat = beat ?: current.beat,
        strength = strength ?: current.strength,
        accent = accent ?: current.accent,
        finishCue = finishCue ?: current.finishCue,
        motor = motor ?: current.motor,
    )
}

private fun describeHapticValue(key: String, next: HapticFeedbackSettings): String = when (key) {
    "haptic.enabled" -> onOffLabel(next.enabled)
    "haptic.outputPulse" -> onOffLabel(next.outputPulse)
    "haptic.beat" -> next.beat.label
    "haptic.strength" -> next.strength.label
    "haptic.accent" -> onOffLabel(next.accent)
    "haptic.finishCue" -> onOffLabel(next.finishCue)
    "haptic.motor" -> next.motor.label
    else -> "已更新"
}

private fun applyHapticGroup(viewModel: ChatViewModel, patch: Map<String, JsonElement>): List<SettingApplyOutcome> =
    try {
        val next = buildHaptic(viewModel, patch)
        viewModel.updateHaptic(next)
        patch.keys.map { key -> SettingApplyOutcome(key, true, describeHapticValue(key, next)) }
    } catch (e: SettingException) {
        patch.keys.map { key -> SettingApplyOutcome(key, false, e.message ?: "触感修改失败") }
    }

// ---- 工具开关（动态键 tools.tool.<name> / tools.group.<group>） ----

private fun applyToolSwitch(viewModel: ChatViewModel, key: String, value: JsonElement): String {
    val enabled = parseBoolValue(key, value)
    val tools = viewModel.toolInfos()
    return when {
        key.startsWith("tools.tool.") -> {
            val raw = key.removePrefix("tools.tool.").trim()
            if (raw.isEmpty()) throw SettingException("缺少工具名：$key 应为 tools.tool.<工具名>")
            val match = tools.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                ?: throw SettingException("找不到工具：$raw。可调用 vapor_list_tools 查看。")
            viewModel.setToolEnabled(match.name, enabled)
            "工具 ${match.name}（${specOf(match.name).title}）已${onOffLabel(enabled)}"
        }
        key.startsWith("tools.group.") -> {
            val raw = key.removePrefix("tools.group.").trim()
            if (raw.isEmpty()) throw SettingException("缺少分组：$key 应为 tools.group.<分组 id 或名称>")
            val matchedGroup = tools.map { it.group }.distinct().firstOrNull {
                it.equals(raw, ignoreCase = true) || toolGroupLabel(it).equals(raw, ignoreCase = true)
            } ?: throw SettingException(
                "未知工具分组：$raw。可用分组：" + tools.map { "${toolGroupLabel(it.group)}(${it.group})" }.distinct().joinToString("、"),
            )
            val count = tools.count { it.group == matchedGroup }
            viewModel.setToolGroupEnabled(matchedGroup, enabled)
            "分组「${toolGroupLabel(matchedGroup)}」下 $count 个工具已${onOffLabel(enabled)}"
        }
        else -> throw SettingException(unknownKeyMessage(key))
    }
}

// ---- 注册表 → schema / 应用入口 ----

/** 动态工具开关键（不在静态注册表里，按前缀匹配）。 */
internal val DYNAMIC_TOOL_SWITCH_ENTRIES: List<SettingSchemaEntry> = listOf(
    SettingSchemaEntry(
        "tools.tool.<name>",
        "Dynamic key: enable/disable one tool by exact tool name (boolean). Example: tools.tool.web_search = false",
        SettingValueType.BOOLEAN,
    ),
    SettingSchemaEntry(
        "tools.group.<group>",
        "Dynamic key: enable/disable a whole tool group by group id or label (boolean). Example: tools.group.vapor = false",
        SettingValueType.BOOLEAN,
    ),
)

internal fun vaporSettingSchemaEntries(): List<SettingSchemaEntry> =
    VAPOR_SETTING_SPECS.map { SettingSchemaEntry(it.key, it.description, it.type, it.enumValues, it.min, it.max) } +
        VAPOR_EXTRA_SETTING_ENTRIES +
        APPEARANCE_SETTING_ENTRIES +
        HAPTIC_SETTING_ENTRIES +
        DYNAMIC_TOOL_SWITCH_ENTRIES

private fun unknownKeyMessage(key: String): String =
    "未知设置项：$key。可先用 vapor_search_settings(query) 查找可用键与允许值。"

internal fun applySettingChanges(viewModel: ChatViewModel, changes: JsonObject): List<SettingApplyOutcome> {
    val byKey = LinkedHashMap<String, SettingApplyOutcome>()
    val appearancePatch = LinkedHashMap<String, JsonElement>()
    val hapticPatch = LinkedHashMap<String, JsonElement>()
    val others = ArrayList<Pair<String, JsonElement>>()
    changes.forEach { (key, value) ->
        when {
            key.startsWith("appearance.") -> appearancePatch[key] = value
            key.startsWith("haptic.") -> hapticPatch[key] = value
            else -> others += key to value
        }
    }
    others.forEach { (key, value) ->
        val outcome = try {
            val message = if (key.startsWith("tools.")) {
                applyToolSwitch(viewModel, key, value)
            } else {
                val spec = VAPOR_SETTING_SPECS.firstOrNull { it.key == key }
                    ?: VAPOR_EXTRA_SETTING_SPECS.firstOrNull { it.key == key }
                    ?: throw SettingException(unknownKeyMessage(key))
                spec.apply(viewModel, value)
            }
            SettingApplyOutcome(key, true, message)
        } catch (e: SettingException) {
            SettingApplyOutcome(key, false, e.message ?: "修改失败")
        } catch (e: Exception) {
            SettingApplyOutcome(key, false, "修改失败：${e.message ?: e::class.simpleName}")
        }
        byKey[key] = outcome
    }
    if (appearancePatch.isNotEmpty()) {
        applyAppearanceGroup(viewModel, appearancePatch).forEach { byKey[it.key] = it }
    }
    if (hapticPatch.isNotEmpty()) {
        applyHapticGroup(viewModel, hapticPatch).forEach { byKey[it.key] = it }
    }
    return changes.keys.mapNotNull { byKey[it] }
}

private fun okResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = false)

private fun errorResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = true, terminate = false)

/** 搜索结果显示用的类型 / 取值摘要：类型 + 范围或允许值（枚举）。 */
private fun describeSettingType(entry: SettingSchemaEntry): String {
    val typeText = when (entry.type) {
        SettingValueType.BOOLEAN -> "boolean"
        SettingValueType.INTEGER -> "integer"
        SettingValueType.NUMBER -> "number"
        SettingValueType.STRING -> "string"
        SettingValueType.STRING_LIST -> "string[]"
        SettingValueType.NUMBER_LIST -> "number[]"
        SettingValueType.OBJECT_ARRAY -> "object[]"
    }
    fun numText(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
    val range = if (entry.type == SettingValueType.INTEGER || entry.type == SettingValueType.NUMBER) {
        val min = entry.min
        val max = entry.max
        when {
            min != null && max != null -> "${numText(min)}–${numText(max)}"
            min != null -> "≥ ${numText(min)}"
            max != null -> "≤ ${numText(max)}"
            else -> null
        }
    } else {
        null
    }
    val allowed = entry.enumValues?.takeIf { it.isNotEmpty() }?.joinToString(" | ")?.let { "one of: $it" }
    return listOfNotNull(typeText, range, allowed).joinToString("; ")
}

/**
 * 中文口语词 → 英文检索词：设置键名和描述都是英文，用户用中文提需求时把常见说法翻成描述 / 键名里会出现的词，
 * 免得模型用「主题」「加速」搜不到白跑一轮。只做检索扩展（单个英文词，和查询里的其他词仍按 AND 匹配），不改键名。
 */
private val SETTING_SEARCH_ZH_ALIASES: Map<String, String> = mapOf(
    "主题" to "theme", "深色" to "dark", "浅色" to "light", "暗色" to "dark", "夜间" to "dark",
    "强调色" to "accent", "配色" to "accent", "字体" to "font", "字号" to "font", "缩放" to "scale", "行高" to "lineheight",
    "壁纸" to "wallpaper", "背景" to "background", "模糊" to "blur", "透明度" to "transparency",
    "触感" to "haptic", "震动" to "haptic", "马达" to "motor", "反馈" to "haptic",
    "思考" to "thinking", "推理" to "thinking", "思考强度" to "effort", "深度思考" to "thinking",
    "加速" to "speed", "省电" to "powersave", "高性能" to "performance", "性能" to "performance",
    "审批" to "approval", "确认" to "approval", "敏感" to "sensitive", "豁免" to "exempt", "模板" to "template", "白名单" to "whitelist", "黑名单" to "blacklist",
    "去敏" to "redact", "脱敏" to "redact", "隐私" to "privacy",
    "联网" to "websearch", "搜索" to "websearch", "浏览器" to "browser", "终端" to "terminal",
    "语音" to "voice", "朗读" to "read", "音色" to "speaker", "语速" to "speed", "热词" to "hotwords",
    "模型" to "model", "重试" to "retry", "上下文" to "compaction", "压缩" to "compaction",
    "记忆" to "memory", "知识库" to "knowledge", "人格" to "persona", "画像" to "profile", "经验库" to "automation",
    "虚拟屏" to "virtualdisplay", "前台" to "foreground", "悬浮球" to "floatingball",
    "工具" to "tools", "分组" to "group",
    "小帮手" to "helper", "唤醒" to "wake", "闪记" to "flash", "通知" to "notification", "自动化" to "automation",
    "服务器" to "mcp", "端口" to "port", "令牌" to "token", "镜像" to "mirror", "语言" to "language",
    "宠物" to "logotoy", "小玩具" to "logotoy", "动效" to "logotoy", "重命名" to "rename",
)

/**
 * 设置键检索（vapor_search_settings）：按关键词查 [vaporSettingSchemaEntries] 里的键，
 * 每条结果给 key、类型（范围 / 允许值）与描述。写入工具 [VAPOR_UPDATE_SETTINGS_TOOL] 的 schema 只有自由 changes 对象，
 * 模型靠本工具拿到准确键名和合法取值，不再每轮背上 208 个键的完整说明。
 */
internal fun vaporSearchSettingsEntry(): VaporSelfToolEntry =
    VaporSelfToolEntry(
        tool = AgentTool(
            name = VAPOR_SEARCH_SETTINGS_TOOL,
            description = "Search Vapor's settings keys by keyword: returns each matching key with its type, allowed values or range, and what it does. " +
                "Call this before vapor_update_settings when you don't know the exact key or valid value (that tool's schema no longer lists every key). " +
                "Keywords may be English or Chinese (e.g. \"theme\" / \"主题\", \"speed mode\" / \"加速\"). " +
                "Also matches the dynamic keys tools.tool.<name> and tools.group.<group>.",
            label = "搜索 Vapor 设置项",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put(
                        "query",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Keywords matched against setting key, description and allowed values, e.g. \"theme\", \"speed mode\", \"thinking level\", or Chinese like 主题 / 加速")
                        },
                    )
                    put(
                        "limit",
                        buildJsonObject {
                            put("type", "integer")
                            put("description", "Max matches to return, default 12, max 50")
                        },
                    )
                })
                put("required", buildJsonArray { add(JsonPrimitive("query")) })
            },
        ) { _, params, _, _ ->
            val obj = params as? JsonObject
            val rawQuery = (obj?.get("query") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (rawQuery.isEmpty()) return@AgentTool errorResult("需要 query：要搜索的设置关键词，如 theme / speed mode / approval，或中文 主题 / 加速。")
            val limit = (((obj?.get("limit") as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull())?.toInt() ?: 12).coerceIn(1, 50)
            val entries = vaporSettingSchemaEntries()
            val rawTokens = rawQuery.lowercase().split(Regex("[^a-z0-9\\u4e00-\\u9fff]+")).filter { it.isNotEmpty() }
            // 中文片段先按别名表翻成英文检索词（未收录的中文词原样保留，搜不到会提示换更短/英文关键词）。
            val tokens = rawTokens.flatMap { token ->
                if (token.any { it.code >= 0x4E00 }) {
                    val expanded = SETTING_SEARCH_ZH_ALIASES.entries
                        .filter { token.contains(it.key) }
                        .map { it.value }
                    expanded.ifEmpty { listOf(token) }
                } else {
                    listOf(token)
                }
            }.distinct()
            if (tokens.isEmpty()) return@AgentTool errorResult("query 里没有可用的关键词：$rawQuery")
            val scored = entries.mapNotNull { entry ->
                val key = entry.key.lowercase()
                val desc = entry.description.lowercase()
                val enums = entry.enumValues?.joinToString(" ") { it.lowercase() }.orEmpty()
                val haystack = "$key $desc $enums"
                val compactKey = key.replace("_", "").replace("-", "").replace(".", "")
                // 关键词全部命中才留下；支持直接贴 key 片段（忽略大小写 / 下划线 / 点号）。
                val matchesAll = tokens.all { token ->
                    haystack.contains(token) || compactKey.contains(token.replace("_", "").replace("-", "").replace(".", ""))
                }
                if (!matchesAll) return@mapNotNull null
                var score = 0
                tokens.forEach { token ->
                    if (key.contains(token)) score += 4
                    if (key.substringAfterLast('.').contains(token)) score += 3
                    if (desc.contains(token)) score += 1
                }
                entry to score
            }.sortedWith(compareByDescending<Pair<SettingSchemaEntry, Int>> { it.second }.thenBy { it.first.key })
            if (scored.isEmpty()) {
                return@AgentTool okResult("没有匹配「$rawQuery」的设置键。换一个更短的关键词再搜（中英文均可，如 主题 / theme / speed），或先用 vapor_get_state 看当前设置值。")
            }
            val shown = scored.take(limit)
            okResult(buildString {
                appendLine(
                    "匹配 ${scored.size}/${entries.size} 个设置键" +
                        (if (scored.size > shown.size) "，显示前 ${shown.size} 个（缩小关键词可查更多）" else "") + "：",
                )
                shown.forEach { (entry, _) ->
                    append("- ").append(entry.key).append(" (").append(describeSettingType(entry)).append(") — ")
                    append(entry.description.replace(Regex("\\s+"), " ").trim())
                    appendLine()
                }
            }.trimEnd())
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

/**
 * 统一的 Vapor 设置写入工具（vapor_update_settings，group = vapor）。
 *
 * 原来按设置域拆成 vapor_set_model / vapor_set_thinking / vapor_set_tool_approval / vapor_set_tool_enabled /
 * vapor_set_feature / vapor_set_appearance / vapor_set_haptic 七个工具；现在合并为一个：
 * 模型只输出「键 → 新值」的结构化 changes，校验与写入都在 App 侧完成，新增设置项只需要往注册表加一条。
 * schema 里只有自由 object（additionalProperties = true），不再逐个列出 208 个设置键（约 3.8 万字符 / 9.7k tokens）；
 * 键名、类型、允许值与范围改由 [VAPOR_SEARCH_SETTINGS_TOOL] 按关键词查询（全部设置项都可写，没有只读安全域）。
 * 敏感工具：每次写入都弹窗确认，确认框里能看到模型要改的全部键值。
 */
internal fun vaporUpdateSettingsEntry(viewModel: ChatViewModel): VaporSelfToolEntry =
    VaporSelfToolEntry(
        tool = AgentTool(
            name = VAPOR_UPDATE_SETTINGS_TOOL,
            description = "Change ANY of Vapor's own settings in one call — settings, orchestration, memory/knowledge, voice, MCP (including MCP security), browser, terminal, tool approval, privacy/redaction, appearance, haptics and My Vapor pages. " +
                "Pass changes as a flat object of setting key → new value; include ONLY the keys you want to change (one or several are applied together). " +
                "Setting keys are not listed in this schema: call vapor_search_settings(query) first when you don't know the exact key or valid value " +
                "(it returns each key's type, allowed values or range and description); call vapor_get_state first when unsure of current values. " +
                "Dynamic keys \"tools.tool.<tool name>\" and \"tools.group.<group id or label>\" (boolean) switch tools or groups on or off. " +
                "Unknown keys return an error naming the problem, so search and retry. Everything takes effect immediately. " +
                "For adding/removing providers or models use vapor_manage_provider; for model prices use vapor_set_model_price; for personas use vapor_manage_persona.",
            label = "修改 Vapor 设置",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put(
                        "changes",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "description",
                                "Setting key → new value, e.g. {\"appearance.theme\":\"dark\"}. Only include the keys to change. " +
                                    "Keys, allowed values and ranges: call vapor_search_settings(query). " +
                                    "Dynamic keys tools.tool.<name> / tools.group.<group> accept a boolean.",
                            )
                            // 自由对象：键名由 vapor_search_settings 按需查，App 侧校验未知键。
                            put("additionalProperties", true)
                        },
                    )
                })
                put("required", buildJsonArray { add(JsonPrimitive("changes")) })
            },
        ) { _, params, _, _ ->
            val changes = (params as? JsonObject)?.get("changes") as? JsonObject
                ?: return@AgentTool errorResult("缺少 changes 参数（设置键 → 新值 的对象）。可先用 vapor_search_settings(query) 查找可用键。")
            if (changes.isEmpty()) {
                return@AgentTool errorResult("changes 为空，没有可修改的设置。可先用 vapor_search_settings(query) 查找可用键。")
            }
            val outcomes = applySettingChanges(viewModel, changes)
            val okLines = outcomes.filter { it.ok }
            val failLines = outcomes.filter { !it.ok }
            val text = buildString {
                if (okLines.isNotEmpty()) {
                    appendLine("已修改 ${okLines.size} 项设置：")
                    okLines.forEach { appendLine("- ${it.key} → ${it.message}") }
                }
                if (failLines.isNotEmpty()) {
                    if (okLines.isNotEmpty()) appendLine()
                    appendLine("未修改 ${failLines.size} 项：")
                    failLines.forEach { appendLine("- ${it.key}：${it.message}") }
                    if (okLines.isNotEmpty()) appendLine("未修改的键可按提示修正后重试。")
                }
            }.trimEnd()
            if (okLines.isEmpty()) errorResult(text) else okResult(text)
        },
        exposure = ToolExposure.DIRECT,
        sensitive = true,
    )