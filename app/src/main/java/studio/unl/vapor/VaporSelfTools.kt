// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.orchestrator.ToolExposure
import com.pencilcore.vapor.web.WebPreferIds
import com.pencilcore.vapor.web.WebProviderIds
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.memory.MemoryBank
import studio.unl.vapor.work.specOf

internal data class VaporSelfToolEntry(
    val tool: AgentTool,
    val exposure: ToolExposure = ToolExposure.DIRECT,
    val sensitive: Boolean = false,
)

private fun okResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = false)

private fun errorResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = true, terminate = false)

private fun strProp(description: String, enumValues: List<String>? = null): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
    if (enumValues != null) {
        put("enum", buildJsonArray { enumValues.forEach { add(JsonPrimitive(it)) } })
    }
}

private fun boolProp(description: String): JsonObject = buildJsonObject {
    put("type", "boolean")
    put("description", description)
}

private fun intProp(description: String): JsonObject = buildJsonObject {
    put("type", "integer")
    put("description", description)
}

private fun numProp(description: String): JsonObject = buildJsonObject {
    put("type", "number")
    put("description", description)
}

private fun schema(required: List<String> = emptyList(), block: JsonObjectBuilder.() -> Unit = {}): JsonObject =
    buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject(block))
        if (required.isNotEmpty()) {
            put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
        }
    }

private fun JsonElement?.str(name: String): String? =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonElement?.bool(name: String): Boolean? {
    val primitive = (this as? JsonObject)?.get(name) as? JsonPrimitive ?: return null
    primitive.booleanOrNull?.let { return it }
    return when (primitive.contentOrNull?.trim()?.lowercase()) {
        "true", "1", "yes", "on" -> true
        "false", "0", "no", "off" -> false
        else -> null
    }
}

private fun JsonElement?.num(name: String): Double? =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull()

private fun JsonElement?.int(name: String): Int? = num(name)?.toInt()

/** 读取字符串数组参数（也兼容单个字符串），用于批量操作的 ids。 */
private fun JsonElement?.strList(name: String): List<String> {
    val element = (this as? JsonObject)?.get(name) ?: return emptyList()
    return when (element) {
        is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
        is JsonPrimitive -> listOfNotNull(element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() })
        else -> emptyList()
    }
}

private fun onOff(value: Boolean): String = if (value) "开启" else "关闭"

/** 从 baseUrl 取出 host（小写）；解析不出来时返回空串。 */
private fun String?.hostLabel(): String =
    Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://([^/?#]+)").find(this.orEmpty())?.groupValues?.getOrNull(1)?.lowercase().orEmpty()

/**
 * Vapor 控制自身的工具组（group = "vapor"）。
 *
 * 读操作不敏感；写操作标记为敏感，默认沿用全局「按需确认」弹窗，
 * 切到「无需确认」或逐工具豁免后直接执行。所有修改与设置页共用同一份 ViewModel 状态，界面即时刷新。
 */
internal class VaporSelfTools(private val viewModel: ChatViewModel) {

    fun all(): List<VaporSelfToolEntry> = listOf(
        getState(),
        getUsage(),
        getPrices(),
        setModelPrice(),
        listTools(),
        listModels(),
        vaporManageProviderEntry(viewModel),
        listConversations(),
        readConversation(),
        searchConversations(),
        // 模型不提供切换 Vapor 页面的能力：页面由用户操作 / 应用内入口切换。
        // 所有设置写入统一走 vapor_update_settings（键 → 值 的结构化 changes）；键名 / 允许值 / 范围先用 vapor_search_settings 按需查。
        vaporSearchSettingsEntry(),
        vaporUpdateSettingsEntry(viewModel),
        manageConversation(),
        managePersona(),
    ) + vaporSkillTools(viewModel)

    private fun getState(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_get_state",
            description = "Read Vapor's current state: current page, current conversation, model and thinking level, tool approval mode, " +
                "enabled tool count, orchestration switches, web search, appearance, haptics, voice, knowledge, memory, MCP, flash and My Vapor settings, context usage. Call it before changing settings to confirm the current state.",
            label = "Vapor 状态",
            parameters = schema(),
        ) { _, _, _, _ ->
            DisplayCurrency.refreshRateIfStale()
            okResult(buildStateText())
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

    private fun getUsage(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_get_usage",
            description = "Show Vapor's total usage: cumulative consumption of all model calls recorded on this device (total tokens, input, output, cache hit / write, reasoning, " +
                "subagent usage, request count, model time), with rankings by model and by conversation. Data comes from the persisted local usage ledger; " +
                "usage already spent is still counted after context compaction, branch switching or conversation deletion. Pass id to look at one conversation (pass \"current\" for the current one); " +
                "for current context usage use vapor_get_state. It only covers Vapor itself; to compare with another app's usage, " +
                "do not ask the user for screenshots or numbers — open that app yourself with list_apps + display and read it.",
            label = "查看总用量",
            parameters = schema {
                put("id", strProp("Optional: only usage for one conversation; pass \"current\" for the current conversation; omit for all conversations combined"))
                put("limit", intProp("Max rows in the conversation ranking, default 10, range 0–50 (0 = totals only)"))
            },
        ) { _, params, _, _ ->
            val idRaw = params.str("id")?.trim()
            val convId = when {
                idRaw.isNullOrEmpty() -> null
                idRaw.isCurrentConversationKey() -> {
                    val current = viewModel.currentConversationId
                    if (current.isEmpty()) {
                        return@AgentTool errorResult("当前没有进行中的会话；可省略 id 查看全部会话总用量，或传入具体会话 id。")
                    }
                    current
                }
                else -> idRaw
            }
            if (convId != null && viewModel.conversations.none { it.id == convId }) {
                return@AgentTool errorResult("找不到会话：$convId。可省略 id 查看全部会话，或先用 vapor_list_conversations 查看会话 id。")
            }
            val limit = (params.int("limit") ?: 10).coerceIn(0, 50)
            val summary = viewModel.totalUsageSummary(convId).withPrices(viewModel.settings.providers)
            val scopeTitle = convId?.let { id ->
                "会话：${viewModel.conversations.firstOrNull { it.id == id }?.title ?: id}"
            }
            DisplayCurrency.refreshRateIfStale()
            okResult(
                formatTotalUsage(
                    summary,
                    scopeTitle,
                    limit,
                    displayCurrency = DisplayCurrency.active,
                    usdToCny = DisplayCurrency.usdToCny,
                    rateFetched = DisplayCurrency.rateUpdatedAt > 0L,
                ),
            )
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

    /** 列出每个模型已配置的价格与来源，以及还没定价的模型清单。 */
    private fun getPrices(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_get_prices",
            description = "List the per-million-token prices configured for Vapor's models (input / output / cache read / cache write, currency and " +
                "source: manual, api, catalog, ai) and which models have no price yet. Use it before estimating cost; " +
                "models without a price are excluded from the cost totals shown by vapor_get_usage.",
            label = "查看模型价格",
            parameters = schema(),
        ) { _, _, _, _ ->
            val settings = viewModel.settings
            if (settings.providers.isEmpty()) {
                return@AgentTool okResult("还没有配置任何服务商与模型。")
            }
            val lines = ArrayList<String>()
            lines += "模型价格（每百万 tokens）"
            val unpriced = ArrayList<String>()
            settings.providers.forEach { provider ->
                val host = provider.baseUrl.hostLabel()
                lines += "- 服务商「${provider.name}」（id=${provider.id}${if (host.isEmpty()) "" else "，地址 $host"}）"
                lines += "  查价来源：${ProviderPricing.describe(provider, provider.models.firstOrNull()?.modelId)}"
                if (provider.models.isEmpty()) {
                    lines += "  - （没有模型）"
                }
                provider.models.forEach { model ->
                    val price = model.price
                    if (price.isPriced) {
                        val symbol = ModelPricing.currencySymbol(price.currency)
                        val parts = buildList {
                            if (price.input > 0.0) add("输入 $symbol${ModelPricing.trimNumber(price.input)}")
                            if (price.output > 0.0) add("输出 $symbol${ModelPricing.trimNumber(price.output)}")
                            if (price.cacheRead > 0.0) add("缓存读 $symbol${ModelPricing.trimNumber(price.cacheRead)}")
                            if (price.cacheWrite > 0.0) add("缓存写 $symbol${ModelPricing.trimNumber(price.cacheWrite)}")
                        }
                        lines += "  - ${model.modelId}：${parts.joinToString(" · ")}（${price.currency}，来源：${PriceSources.label(price.source)}）"
                    } else {
                        unpriced += model.modelId
                        val guide = ProviderPricing.guide(provider, model.modelId)
                        val url = guide.providerPricingUrl ?: guide.modelVendorUrl
                        val relation = ProviderPricing.relationLabel(guide.relation)
                        lines += "  - ${model.modelId}：未定价（$relation${if (url == null) "" else "，按此查价：$url"}）"
                    }
                }
            }
            lines += ""
            lines += if (unpriced.isEmpty()) {
                "所有模型都已定价。"
            } else {
                "未定价模型（${unpriced.size} 个）：${unpriced.joinToString("、")}"
            }
            lines += "查价口径：以模型在当前服务商处的实际标价为准——原厂官方 API 用该厂商官方定价页；" +
                "聚合 / 中转站（OpenRouter、硅基流动、自建网关等）用该站自己的标价，并可用模型原厂官方定价页核对；" +
                "页面地址打不开或没有该模型时，用 web_search 搜索「服务商名 + 完整模型 id + 价格 / pricing」确认，注明来源与币种。"
            lines += "写回价格用 vapor_set_model_price（会弹窗让用户确认）；也可以让用户在「设置 → 模型 → 提供商 → 编辑模型」里填写或点「抓取价格」。"
            okResult(lines.joinToString("\n"))
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

    /** 写某个模型的价格（每百万 tokens）。敏感操作：默认弹窗确认。 */
    private fun setModelPrice(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_set_model_price",
            description = "Write the per-million-token price of one model in Vapor's settings (input / output / cache read / cache write, currency USD or CNY). " +
                "Only pass prices you actually verified; the source defaults to ai, so the UI shows where the number came from. " +
                "Omit a field to keep the current value; pass 0 to clear it. This is a sensitive write: the user confirms it.",
            label = "写入模型价格",
            parameters = schema(required = listOf("model")) {
                put("model", strProp("Model id to price"))
                put("provider", strProp("Optional provider id or name when several providers have the same model id"))
                put("input", numProp("Input price per million tokens"))
                put("output", numProp("Output price per million tokens"))
                put("cache_read", numProp("Cache read price per million tokens (0 = same as input)"))
                put("cache_write", numProp("Cache write price per million tokens (0 = same as input)"))
                put("currency", strProp("Currency: USD or CNY", listOf("USD", "CNY")))
                put("source", strProp("Where the price came from: ai (default), api, catalog or manual"))
            },
        ) { _, params, _, _ ->
            val modelId = params.str("model")
                ?: return@AgentTool errorResult("需要 model（模型 id）。")
            val providerHint = params.str("provider")
            val input = params.num("input")
            val output = params.num("output")
            val cacheRead = params.num("cache_read")
            val cacheWrite = params.num("cache_write")
            if (input == null && output == null && cacheRead == null && cacheWrite == null) {
                return@AgentTool errorResult("至少要给一个价格（input / output / cache_read / cache_write）。")
            }
            val invalid = listOfNotNull(input, output, cacheRead, cacheWrite).any { !it.isFinite() || it < 0.0 }
            if (invalid) return@AgentTool errorResult("价格必须是非负数（每百万 tokens）。")
            val currency = (params.str("currency") ?: ModelPricing.DEFAULT_CURRENCY).uppercase()
            if (currency != "USD" && currency != "CNY") {
                return@AgentTool errorResult("currency 只支持 USD 或 CNY。")
            }
            val source = when ((params.str("source") ?: PriceSources.AI).lowercase()) {
                PriceSources.MANUAL -> PriceSources.MANUAL
                PriceSources.API -> PriceSources.API
                PriceSources.CATALOG -> PriceSources.CATALOG
                else -> PriceSources.AI
            }
            val settings = viewModel.settings
            val targets = settings.providers.filter { provider ->
                val matchesProvider = providerHint.isNullOrEmpty() ||
                    provider.id.equals(providerHint, ignoreCase = true) ||
                    provider.name.equals(providerHint, ignoreCase = true)
                matchesProvider && provider.models.any { it.modelId.equals(modelId, ignoreCase = true) }
            }
            if (targets.isEmpty()) {
                return@AgentTool errorResult(
                    "找不到模型：$modelId${if (providerHint.isNullOrEmpty()) "" else "（服务商：$providerHint）"}。" +
                        "先用 vapor_manage_provider(action=list) 或 vapor_list_models 确认模型 id。",
                )
            }
            var updated = 0
            viewModel.applySelfSettings { current ->
                current.copy(
                    providers = current.providers.map { provider ->
                        if (provider.id !in targets.map { it.id }) return@map provider
                        provider.copy(
                            models = provider.models.map { model ->
                                if (!model.modelId.equals(modelId, ignoreCase = true)) return@map model
                                updated++
                                val nextInput = input ?: model.inputPrice
                                val nextOutput = output ?: model.outputPrice
                                model.copy(
                                    inputPrice = nextInput,
                                    outputPrice = nextOutput,
                                    cacheReadPrice = cacheRead ?: model.cacheReadPrice,
                                    cacheWritePrice = cacheWrite ?: model.cacheWritePrice,
                                    priceCurrency = currency,
                                    priceSource = if (nextInput > 0.0 || nextOutput > 0.0) source else "",
                                )
                            },
                        )
                    },
                )
            }
            okResult(
                "已更新 $updated 处「$modelId」的价格（${currency}，来源：${PriceSources.label(source)}）。" +
                    "用量统计页与聊天框上下文面板会立即按新价格重算。",
            )
        },
        exposure = ToolExposure.DIRECT,
        sensitive = true,
    )

    private fun buildStateText(): String {
        val settings = viewModel.settings
        val provider = settings.activeProvider
        val model = settings.activeModel
        val tools = viewModel.toolInfos()
        val enabledCount = tools.count { it.enabled }
        val vaporCount = tools.count { it.group == VAPOR_TOOL_GROUP && it.enabled }
        val approval = settings.toolApproval.normalized()
        val activeTemplate = approval.activeTemplate()
        val exemptCount = activeTemplate.autoApprovedTools.count { name -> tools.any { it.name == name && it.sensitive } }
        val conv = viewModel.conversations.firstOrNull { it.id == viewModel.currentConversationId }
        val appearance = viewModel.appearance
        val haptic = viewModel.haptic
        val stats = viewModel.contextStats
        return buildString {
            appendLine("页面：${selfPageLabel(viewModel.activePage)}（${viewModel.activePage}）")
            appendLine(
                if (conv == null) {
                    "对话：无当前会话（${viewModel.conversations.size} 个历史会话）"
                } else {
                    val msgCount = conv.displayMessageCount()
                    "对话：${conv.title} · $msgCount 条消息 · id=${conv.id} · ${if (viewModel.isRunning) "正在运行" else "空闲"}"
                },
            )
            appendLine("模型：${provider?.name ?: "未配置"} / ${model?.title ?: "未选择"}（${model?.modelId ?: "-"}）")
            val thinkingEffective = effectiveEffortLevel(settings)
            val thinkingNote = if (thinkingEffective.name != settings.thinkingLevel) " · 当前实际生效 $thinkingEffective（已按模型能力归一，设置值 ${settings.thinkingLevel}）" else ""
            appendLine("思考强度：${EffortOption.fromWire(thinkingEffective.name).label}（${thinkingEffective.name}）$thinkingNote")
            appendLine("工具：已启用 $enabledCount/${tools.size}；vapor 控制工具启用 $vaporCount/${tools.count { it.group == VAPOR_TOOL_GROUP }}")
            val blackCount = activeTemplate.commandBlacklist.size
            appendLine(
                "工具审批：" + if (activeTemplate.confirmSensitive) {
                    "${activeTemplate.name}（敏感工具弹窗，已单独豁免 $exemptCount 个）"
                } else {
                    "${activeTemplate.name}（所有工具直接执行、不弹窗）"
                } + if (blackCount > 0) "；命令黑名单 $blackCount 条" else "",
            )
            appendLine(
                "能力开关：子 Agent ${onOff(viewModel.isSubagentEnabled())}（最多 ${viewModel.maxSubagentTurns()} 轮）" +
                    " · 工具搜索 ${onOff(viewModel.isToolSearchEnabled())}",
            )
            appendLine(
                "联网与浏览器：搜索 ${onOff(settings.webSearch.enabled)}（${WebProviderIds.label(settings.webSearch.provider)}" +
                    " · ${WebPreferIds.label(settings.webSearch.prefer)}） · 内置浏览器 ${onOff(settings.browser.enabled)}",
            )
            appendLine(
                "外观：主题 ${appearance.themeLabel} · 强调色 ${appearance.accentLabel}（${appearance.accentColor}）" +
                    " · 聊天行高 ${formatChatLineHeight(appearance.chatLineHeight)}" +
                    " · 界面缩放 ${appearance.uiScale} / 字体 ${appearance.fontScale}" +
                    " · 思考过程 ${appearance.thinkingDisplayLabel}" +
                    " · 聊天头像 ${onOff(appearance.chatShowAvatars)}" +
                    " · 禁用模糊 ${onOff(appearance.disableBlur)}（省电禁用 ${onOff(appearance.disableBlurInPowerSave)}）" +
                    " · 图标跟随强调色 ${onOff(appearance.iconFollowsAccent)}" +
                    " · 深色背景 " + appearance.backgroundSummary(isLight = false) +
                    " · 浅色背景 " + appearance.backgroundSummary(isLight = true),
            )
            appendLine(
                "触感：${onOff(haptic.enabled)} · 节拍 ${haptic.beat.label} · 力度 ${haptic.strength.label}" +
                    " · 马达 ${haptic.motor.label} · 输出脉冲 ${onOff(haptic.outputPulse)}" +
                    " · 强调触感 ${onOff(haptic.accent)} · 结束提示 ${onOff(haptic.finishCue)}",
            )
            appendLine(
                "交互与性能：悬浮球 ${onOff(settings.floatingBallEnabled)}" +
                    " · 联网倾向 ${settings.activeNetworkTendency.label}" +
                    " · 前台倾向 ${settings.activeScreenTendency.label}" +
                    " · 加速模式 ${onOff(settings.speedMode)}（加速降思考 ${onOff(settings.speedLowThinking)}）" +
                    " · 重试 ${settings.modelRetryMaxAttempts} 次 / 重试时长 ${settings.modelRetryBaseDelayMs / 1000} 秒" +
                    " · Linux 镜像 ${viewModel.currentLinuxMirrorId()}",
            )
            appendLine(
                "工具审批补充：白名单 ${approval.commandWhitelist.size} 条 · 模板 " +
                    approval.templates.ifEmpty { listOf(activeTemplate) }
                        .joinToString("、") { "${it.name}(${it.id})${if (it.id == activeTemplate.id) "←当前" else ""}" },
            )
            appendLine(
                "隐私：明文 HTTP 远程端点 ${onOff(settings.privacy.allowInsecureHttp)}",
            )
            appendLine(
                "知识库：${onOff(settings.knowledge.enabled)}（总开关打开时全部可用知识库参与每轮自动召回 ${onOff(settings.knowledge.autoInject)} 并注入" +
                    " · 注入预算 ${settings.knowledge.maxInjectChars} 字 · 默认条数 ${settings.knowledge.defaultTopK}" +
                    " · 最低相关度 ${"%.2f".format(settings.knowledge.minScore)}；配置嵌入模型后走 向量 0.72 + 关键词 0.28 混合检索，失败回退关键词）" +
                    " · 记忆：${onOff(settings.memory.enabled)}（memory.md：${MemoryBank.charCount()} 字，" +
                    "每轮拼装上限 ${settings.memory.maxChars} 字" +
                    " · 回收站 " + (settings.memory.trashRetentionDays.takeIf { it > 0 }?.let { "$it 天" } ?: "永不自动删除") + "）",
            )
            appendLine(
                "工具检索：${onOff(settings.toolRetrieval.enabled)}（topK ${settings.toolRetrieval.topK} · 阈值 ${settings.toolRetrieval.minScore}）" +
                    " · 经验库：${onOff(settings.automation.enabled)}（提炼提示 ${onOff(settings.automation.promptExtract)}" +
                    " 阈值 ${settings.automation.promptThreshold} 步 · 手动注入 ${settings.automation.injectIds.size} 条）" +
                    " · 上下文压缩：自动 ${onOff(settings.compaction.autoCompact)}（阈值 ${settings.compaction.thresholdTokens}" +
                    " · 保留最近 ${settings.compaction.keepRecentMessages} 条）",
            )
            appendLine(
                "联网搜索细节：${onOff(settings.webSearch.enabled)} · 后端 ${WebProviderIds.label(settings.webSearch.provider)}" +
                    " · ${WebPreferIds.label(settings.webSearch.prefer)} · API Key ${if (settings.webSearch.apiKey.isNotEmpty()) "已填" else "未填"}" +
                    " · 地址 ${settings.webSearch.baseUrl.ifBlank { "默认" }} · 单次 ${settings.webSearch.maxResults} 条" +
                    " · 超时 ${settings.webSearch.timeoutSec}s · 抓取上限 ${settings.webSearch.fetchMaxChars} 字",
            )
            val mcpServersText = if (settings.mcp.servers.isEmpty()) "" else
                "：" + settings.mcp.servers.joinToString("、") { "${it.name}(${it.id})${if (it.enabled) "" else "停用"}" }
            appendLine(
                "MCP：Client ${onOff(settings.mcp.enabled)}（${settings.mcp.servers.size} 个外部服务$mcpServersText）" +
                    " · 内置 Server 外部访问 ${settings.mcp.security.accessLevel}（端口 ${settings.mcp.port}" +
                    " · ${if (settings.mcp.allowLan) "允许局域网" else "仅本机"} · 排除工具 ${settings.mcp.security.excludedTools.size} 个）",
            )
            appendLine(
                "语音：自动朗读 ${onOff(settings.voice.autoReadReplies)} · 合成 ${settings.voice.ttsMode} / ${settings.voice.ttsModelId}" +
                    " / 音色 ${settings.voice.ttsSpeakerId} / 语速 ${settings.voice.ttsSpeed}× · 输入 ${settings.voice.asrMode} / ${settings.voice.asrModelId}" +
                    " · 热词 ${settings.voice.hotwords.size} 个" +
                    " · 远端 TTS ${onOff(settings.voice.remoteTts.enabled)}（${settings.voice.remoteTts.baseUrl.ifBlank { "未配置" }}）" +
                    " · ZONOS3 温度 ${settings.voice.zonos3.temperature} / topP ${settings.voice.zonos3.topP} / topK ${settings.voice.zonos3.topK}" +
                    " · 在线 TTS ${settings.voice.onlineTts.baseUrl.ifBlank { "未配置" }}（模型 ${settings.voice.onlineTts.model.ifBlank { "默认" }}" +
                    " · Key ${if (settings.voice.onlineTts.apiKey.isNotEmpty()) "已填" else "未填"}）" +
                    " · 在线 ASR ${settings.voice.onlineAsr.baseUrl.ifBlank { "未配置" }}（模型 ${settings.voice.onlineAsr.model.ifBlank { "默认" }}）",
            )
            appendLine(
                "语音唤醒：${onOff(viewModel.wakeEnabled)}（仅充电 ${onOff(viewModel.wakeChargeOnly)}）" +
                    " · 系统小帮手自动聆听 ${onOff(viewModel.systemHelperSettings.autoListen)}" +
                    " · 小帮手优先前台操作 ${onOff(viewModel.systemHelperSettings.preferForeground)}" +
                    " · 闪记：采集 ${onOff(FlashBank.captureEnabled)} / 接管 ColorOS ${onOff(FlashBank.takeoverColorOS)}" +
                    " / 自动分析 ${onOff(FlashBank.autoAnalyzeEnabled)} / 自动记入记录 ${onOff(FlashBank.autoKnowledgeEnabled)}",
            )
            appendLine(
                "我的 Vapor：预设 ${viewModel.logoToy.presetId} · 鲸鱼 ${onOff(viewModel.logoToy.petWhale)}" +
                    " · 云旋转 ${onOff(viewModel.logoToy.cloudSpin)} / 自转 ${onOff(viewModel.logoToy.rotAuto)}" +
                    " / 球动 ${onOff(viewModel.logoToy.ballAuto)} · 呼吸 ${onOff(viewModel.logoToy.breathe)}" +
                    " · 内部动效 ${onOff(viewModel.logoToy.innerAnim)} · 缩放 ${viewModel.logoToy.scale}",
            )
            appendLine("上下文：约 ${stats.contextTokens} tokens（自动压缩阈值 ${viewModel.maxContextTokens()}）")
            // 会话累计费用：与聊天框上下文面板同源（按各模型自己的单价估算，按展示币种换算显示）。
            if (stats.hasUsage) {
                val cost = stats.costWith(settings.providers)
                val displayCurrency = DisplayCurrency.active
                val total = if (cost.hasCost) {
                    ModelPricing.formatCost(cost.totalIn(displayCurrency, DisplayCurrency.usdToCny) ?: 0.0, displayCurrency)
                } else {
                    "未定价"
                }
                appendLine("会话累计：输入 ${stats.totalInput} / 输出 ${stats.totalOutput} tokens · 预估费用 $total")
                if (cost.unpricedModels.isNotEmpty()) {
                    appendLine("未定价模型（未计入费用）：${cost.unpricedModels.joinToString("、")}")
                }
            }
        }
    }

    private fun listTools(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_list_tools",
            description = "List Vapor's registered tools with their group, enabled state, deferred loading and sensitive flags; filter by group / enabled / query.",
            label = "列出 Vapor 工具",
            parameters = schema {
                put("group", strProp("Group id or label, e.g. vapor / device / web"))
                put("enabled", boolProp("Only list enabled or disabled tools"))
                put("query", strProp("Filter by tool name, label or description keyword"))
                put("limit", intProp("Max rows to return, default 80, max 200"))
            },
        ) { _, params, _, _ ->
            val all = viewModel.toolInfos()
            val groupRaw = params.str("group")
            val group = if (groupRaw != null) {
                val key = groupRaw.trim().lowercase()
                all.map { it.group }.distinct().firstOrNull {
                    it.equals(key, ignoreCase = true) || toolGroupLabel(it).equals(groupRaw, ignoreCase = true) || toolGroupLabel(it) == groupRaw
                } ?: return@AgentTool errorResult(
                    "未知分组：$groupRaw。可用分组：${all.map { "${toolGroupLabel(it.group)}(${it.group})" }.distinct().joinToString("、")}",
                )
            } else {
                null
            }
            val enabledFilter = params.bool("enabled")
            val query = params.str("query")?.lowercase()
            val limit = (params.int("limit") ?: 80).coerceIn(1, 200)
            val filtered = all.filter { tool ->
                (group == null || tool.group == group) &&
                    (enabledFilter == null || tool.enabled == enabledFilter) &&
                    (query == null || run {
                        val spec = specOf(tool.name)
                        tool.name.lowercase().contains(query) ||
                            tool.description.lowercase().contains(query) ||
                            tool.group.lowercase().contains(query) ||
                            toolGroupLabel(tool.group).lowercase().contains(query) ||
                            spec.title.lowercase().contains(query) ||
                            spec.keywords.any { it.lowercase().contains(query) }
                    })
            }
            if (filtered.isEmpty()) return@AgentTool okResult("没有匹配的工具。")
            val shown = filtered.take(limit)
            okResult(buildString {
                appendLine("共匹配 ${filtered.size} 个工具${if (filtered.size > shown.size) "，显示前 ${shown.size} 个" else ""}：")
                shown.forEach { tool ->
                    val flags = buildList {
                        add(if (tool.enabled) "启用" else "停用")
                        add(if (tool.deferred) "延迟" else "直接")
                        if (tool.sensitive) add("敏感")
                    }.joinToString("/")
                    append("- ${tool.name} · ${specOf(tool.name).title} · ${toolGroupLabel(tool.group)} · $flags")
                    if (tool.description.isNotBlank()) {
                        append(" — ").append(tool.description.lineSequence().first().take(70))
                    }
                    appendLine()
                }
            }.trimEnd())
        },
        exposure = ToolExposure.DEFERRED,
        sensitive = false,
    )

    private fun listModels(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_list_models",
            description = "List enabled providers and available models from Vapor settings, marking the currently selected model and thinking level.",
            label = "列出可用模型",
            parameters = schema(),
        ) { _, _, _, _ ->
            val settings = viewModel.settings
            val groups = settings.enabledGroups
            if (groups.isEmpty()) {
                if (settings.providers.isEmpty()) {
                    return@AgentTool okResult("还没有可用的模型服务商，可用 vapor_manage_provider（action=add，带 name、base_url、api_key）直接添加。")
                }
                val providers = settings.providers.joinToString("、") { p ->
                    "${p.name}（${p.id}，已启用 ${p.enabledModels.size}/${p.models.size}）"
                }
                return@AgentTool okResult(
                    "还没有启用的模型。已配置的服务商：$providers。" +
                        "可用 vapor_manage_provider(action=enable_models) 启用模型，或让用户在设置 → 提供商 → 模型页点「全选」或逐个打开开关。",
                )
            }
            val activeProvider = settings.activeProvider
            val activeModel = settings.activeModel
            okResult(buildString {
                appendLine(
                    "当前：${activeProvider?.name ?: "-"} / ${activeModel?.title ?: "-"}" +
                        "（${activeModel?.modelId ?: "-"}） · 思考强度 ${EffortOption.fromWire(effectiveEffortLevel(settings).name).label}",
                )
                appendLine("可用模型：")
                groups.forEach { (provider, models) ->
                    val keyState = if (provider.apiKey.isNotBlank()) "已配置 Key" else "未配置 Key"
                    appendLine("- ${provider.name}（${provider.id}，$keyState）")
                    models.forEach { model ->
                        val current = provider.id == activeProvider?.id && model.modelId == activeModel?.modelId
                        val ctx = if (model.contextLength > 0) " · 上下文 ${model.contextLength}" else ""
                        appendLine("  ${if (current) "●" else "○"} ${model.modelId} · ${model.title}$ctx")
                    }
                }
            }.trimEnd())
        },
        exposure = ToolExposure.DEFERRED,
        sensitive = false,
    )

    private fun listConversations(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_list_conversations",
            description = "List Vapor's local conversations (id, title, message count, pinned, current, folder, tags, last active time, last message preview). " +
                "Returns up to 100 by default (max 200); unless preview=false it attaches a 60-character preview of each conversation's last message to help classify by content. " +
                "This only has summaries; use vapor_read_conversation for message text and vapor_search_conversations to find history by keyword.",
            label = "列出会话",
            parameters = schema {
                put("limit", intProp("Max rows to return, default 100, max 200"))
                put("preview", boolProp("Whether to attach a preview of each conversation's last message, default true"))
                put("scope", strProp("Which list to read: active (default, main list) / archived / trash"))
            },
        ) { _, params, _, _ ->
            val limit = (params.int("limit") ?: 100).coerceIn(1, 200)
            val withPreview = params.bool("preview") != false
            val scope = params.str("scope")?.trim()?.lowercase().orEmpty()
            val source = when (scope) {
                "archived", "archive", "归档" -> viewModel.archivedConversations
                "trash", "trashed", "recycle", "回收站" -> viewModel.trashedConversations
                else -> viewModel.conversations
            }
            val scopeLabel = when (scope) {
                "archived", "archive", "归档" -> "已归档"
                "trash", "trashed", "recycle", "回收站" -> "回收站"
                else -> "活跃"
            }
            if (source.isEmpty()) return@AgentTool okResult("当前没有${scopeLabel}会话。")
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            val folderNames = viewModel.folders.associate { it.id to it.name }
            val shown = source.take(limit)
            okResult(buildString {
                appendLine("${scopeLabel}会话共 ${source.size} 个${if (source.size > shown.size) "，显示前 ${shown.size} 个（可传 limit 调大）" else ""}：")
                if (viewModel.folders.isNotEmpty()) {
                    appendLine("文件夹：" + viewModel.folders.joinToString("；") { "${it.name}(id=${it.id})" })
                }
                shown.forEach { conv ->
                    val current = conv.id == viewModel.currentConversationId
                    val msgCount = conv.displayMessageCount()
                    append("- ${if (current) "[当前] " else ""}id=${conv.id} · ${conv.title} · $msgCount 条消息")
                    if (conv.pinned) append(" · 已置顶")
                    append(" · 文件夹=").append(conv.folderId?.let { folderNames[it] } ?: "根目录")
                    append(" · 标签=").append(conv.tags.joinToString("、").ifEmpty { "无" })
                    append(" · ").append(fmt.format(Date(conv.updatedAt)))
                    if (withPreview) {
                        // 已加载会话取最后一条消息，未加载会话用数据库摘要里的预览。
                        val snippet = conv.displayPreview()
                        if (snippet.isNotEmpty()) append(" · 最近：").append(snippet)
                    }
                    appendLine()
                }
            }.trimEnd())
        },
        exposure = ToolExposure.DEFERRED,
        sensitive = false,
    )

    private fun readConversation(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_read_conversation",
            description = "Read the transcript text of a Vapor conversation (full user and assistant text, tool call summaries, system notices). " +
                "Without id it reads the current conversation: even if the model context has been compacted into a summary, you can look back at what the user said and what you output before this turn. " +
                "Returns the most recent limit messages by default (in time order; bracketed numbers are original positions in the conversation); use offset to page further back. " +
                "Use role to see only user or assistant messages (conversation history / chat log).",
            label = "读取会话消息",
            parameters = schema {
                put("id", strProp("Conversation id; omit or pass \"current\" for the current conversation"))
                put("limit", intProp("How many recent messages to return, default 40, max 200"))
                put("offset", intProp("How many messages to skip from the newest (page back to earlier messages), default 0"))
                put("role", strProp("Only a kind of message: all (default) / user / assistant"))
                put("include_thinking", boolProp("Whether to include the assistant's thinking process, default false"))
                put("include_tools", boolProp("Whether to include tool call summaries, default true"))
                put("max_chars", intProp("Max characters per message, default 4000, range 200–20000"))
            },
        ) { _, params, _, _ ->
            val idRaw = params.str("id")?.trim()
            val convId = if (idRaw.isNullOrEmpty() || idRaw.isCurrentConversationKey()) {
                viewModel.currentConversationId
            } else {
                idRaw
            }
            if (convId.isEmpty()) {
                return@AgentTool errorResult("当前没有进行中的会话；请传 id 指定要读取的会话（可先用 vapor_list_conversations 查看会话 id）。")
            }
            // 摘要态会话先懒加载消息正文再分页读取。
            val conv = viewModel.awaitConversationLoaded(convId)
                ?: return@AgentTool errorResult("找不到会话：$convId。可先用 vapor_list_conversations 查看会话 id。")
            val roleRaw = params.str("role")
            val role = normalizeHistoryRole(roleRaw)
                ?: return@AgentTool errorResult("未知 role：$roleRaw。可用：all / user / assistant")
            val limit = (params.int("limit") ?: 40).coerceIn(1, 200)
            val offset = (params.int("offset") ?: 0).coerceAtLeast(0)
            val includeThinking = params.bool("include_thinking") == true
            val includeTools = params.bool("include_tools") != false
            val maxChars = (params.int("max_chars") ?: 4000).coerceIn(200, 20000)
            val page = selectConversationLogPage(conv.items, role, limit, offset)
            okResult(formatConversationLog(conv, page, includeThinking, includeTools, maxChars))
        },
        exposure = ToolExposure.DEFERRED,
        sensitive = false,
    )

    private fun searchConversations(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_search_conversations",
            description = "Search all of Vapor's conversation history by keyword (matches conversation titles and message text, case-insensitive), " +
                "returning matching conversation ids, message index, role and context snippet. Use it to locate relevant conversations and messages, " +
                "then vapor_read_conversation to read the full content. Searches all conversations by default; pass id to search only the current or a specific conversation (search conversation history).",
            label = "搜索历史会话",
            parameters = schema(required = listOf("query")) {
                put("query", strProp("Keyword to search (case-insensitive, matches conversation titles and message text)"))
                put("id", strProp("Search scope: omit to search all conversations; pass \"current\" for the current conversation only; or a specific conversation id"))
                put("role", strProp("Only a kind of message: all (default) / user / assistant"))
                put("limit", intProp("Max matches to return, default 20, max 100"))
            },
        ) { _, params, _, _ ->
            val query = params.str("query")?.trim().orEmpty()
            if (query.isEmpty()) return@AgentTool errorResult("缺少 query 参数")
            val idRaw = params.str("id")?.trim()
            val convId = when {
                idRaw.isNullOrEmpty() -> null
                idRaw.isCurrentConversationKey() -> viewModel.currentConversationId
                else -> idRaw
            }
            val source = if (convId != null) {
                if (convId.isEmpty()) return@AgentTool errorResult("当前没有进行中的会话；可先用 vapor_list_conversations 查看会话 id。")
                // 指定单个会话时先确保它已懒加载全文；全量搜索由 viewModel.searchConversationHistory 兼顾未加载会话。
                val conv = viewModel.awaitConversationLoaded(convId)
                    ?: return@AgentTool errorResult("找不到会话：$convId。可先用 vapor_list_conversations 查看会话 id。")
                listOf(conv)
            } else {
                viewModel.conversations
            }
            if (source.isEmpty()) return@AgentTool okResult("当前没有历史会话。")
            val roleRaw = params.str("role")
            val role = normalizeHistoryRole(roleRaw)
                ?: return@AgentTool errorResult("未知 role：$roleRaw。可用：all / user / assistant")
            val limit = (params.int("limit") ?: 20).coerceIn(1, 100)
            val hits = if (convId != null) {
                searchConversationHistory(source, query, role, limit)
            } else {
                viewModel.searchConversationHistory(query, role, limit)
            }
            if (hits.isEmpty()) return@AgentTool okResult("没有找到包含「$query」的会话标题或消息。")
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            val times = source.associate { it.id to fmt.format(Date(it.updatedAt)) }
            okResult(buildString {
                appendLine("找到 ${hits.size} 条匹配「$query」的记录（最多显示 $limit 条）：")
                hits.forEach { hit ->
                    val time = times[hit.conversationId]?.let { " · $it" }.orEmpty()
                    if (hit.itemIndex < 0) {
                        append("- 标题命中 · ${hit.conversationTitle} · id=${hit.conversationId}$time")
                    } else {
                        append(
                            "- ${hit.conversationTitle} · id=${hit.conversationId} · 第 ${hit.itemIndex + 1} 条 · " +
                                "${historyRoleLabel(hit.role)}：${hit.snippet}$time",
                        )
                    }
                    appendLine()
                }
                append("可对命中的会话调用 vapor_read_conversation(id=会话 id, offset=...) 读取完整消息（默认从最新一条开始往前翻）。")
            }.trimEnd())
        },
        exposure = ToolExposure.DEFERRED,
        sensitive = false,
    )

    private fun String.isCurrentConversationKey(): Boolean =
        equals("current", ignoreCase = true) || this == "当前" || this == "当前会话"

    private fun manageConversation(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_manage_conversation",
            description = "Manage Vapor conversations, conversation folders and tags. action: rename (needs title), pin, unpin, " +
                "archive (hides the conversation from the main list; still accessible from the archived list in conversation management), unarchive (puts an archived conversation back), " +
                "restore (restores a conversation from the recycle bin), delete (moves the conversation into the recycle bin, recoverable), " +
                "folder_list, folder_create (needs folder_name), " +
                "folder_rename (needs folder_id and folder_name new name), " +
                "folder_delete (conversations inside move back to the root; conversations are not deleted), " +
                "move_to_folder (target via folder_id or folder_name; omit both or folder_id=root to move back to the root); " +
                "tags: tag_list, tag_add (needs tag), tag_remove (needs tag), " +
                "tag_set replaces the conversation's tags (needs tags, string array or comma separated; empty clears), " +
                "tag_rename (tag old name + new_name), tag_delete (needs tag; removes it from all conversations). " +
                "Conversation actions without id operate on the current conversation; move_to_folder / pin / unpin / delete / tag_add / tag_remove / tag_set " +
                "accept an ids array to batch several conversations at once — do not call one by one when organizing, archiving or tagging by content. " +
                "Use vapor_list_conversations first to see conversation ids, folders and existing tags.",
            label = "管理 Vapor 会话",
            parameters = schema(required = listOf("action")) {
                put(
                    "action",
                    strProp(
                        "Action: rename / pin / unpin / archive / unarchive / restore / delete / folder_list / folder_create / folder_rename / folder_delete / move_to_folder / " +
                            "tag_list / tag_add / tag_remove / tag_set / tag_rename / tag_delete",
                        listOf(
                            "rename", "pin", "unpin", "archive", "unarchive", "restore", "delete",
                            "folder_list", "folder_create", "folder_rename", "folder_delete", "move_to_folder",
                            "tag_list", "tag_add", "tag_remove", "tag_set", "tag_rename", "tag_delete",
                        ),
                    ),
                )
                put("id", strProp("Conversation id; omit to use the current conversation (rename / pin / unpin / delete / move_to_folder / tag_add / tag_remove / tag_set)"))
                put(
                    "ids",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "Conversation id list for batch operations (move_to_folder / pin / unpin / delete / tag_add / tag_remove / tag_set); handles several conversations in one call; merged with id when both given")
                        put("items", buildJsonObject { put("type", "string") })
                    },
                )
                put("title", strProp("New title for rename"))
                put("folder_id", strProp("Folder id (target for folder_rename / folder_delete / move_to_folder; move_to_folder root or omitted means the root)"))
                put("folder_name", strProp("Folder name (name for folder_create; new name for folder_rename; also selects the target folder by name)"))
                put("name", strProp("Alias for folder_name"))
                put("tag", strProp("Tag name (tag to add/remove for tag_add / tag_remove; old tag name for tag_rename; tag to delete for tag_delete)"))
                put("new_name", strProp("New tag name for tag_rename"))
                put(
                    "tags",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "Full tag list for tag_set (string array or comma-separated string; empty clears)")
                        put("items", buildJsonObject { put("type", "string") })
                    },
                )
            },
        ) { _, params, _, _ ->
            val action = params.str("action")?.trim()?.lowercase() ?: return@AgentTool errorResult("缺少 action 参数")
            val folderIdRaw = params.str("folder_id")
            val folderName = (params.str("folder_name") ?: params.str("name"))?.trim()
            val folders = viewModel.folders
            fun isRootKey(): Boolean {
                val key = folderIdRaw ?: return true
                return key.equals("root", ignoreCase = true) ||
                    key.equals("none", ignoreCase = true) ||
                    key == "根目录"
            }
            fun resolveFolder(): ConversationFolder? {
                if (!folderIdRaw.isNullOrBlank() && !isRootKey()) {
                    folders.firstOrNull { it.id == folderIdRaw }?.let { return it }
                }
                val name = folderName.orEmpty()
                if (name.isEmpty()) return null
                return folders.firstOrNull { it.name.equals(name, ignoreCase = true) }
                    ?: folders.firstOrNull { it.name.contains(name, ignoreCase = true) }
            }
            fun targetIds(): List<String> {
                val explicit = (params.strList("ids") + listOfNotNull(params.str("id"))).distinct()
                return explicit.ifEmpty { listOfNotNull(viewModel.currentConversationId.takeIf { it.isNotEmpty() }) }
            }

            when (action) {
                "folder_list", "list_folders", "文件夹列表" -> {
                    if (folders.isEmpty()) return@AgentTool okResult("当前没有会话文件夹。可用 action=folder_create 新建。")
                    okResult(buildString {
                        appendLine("共 ${folders.size} 个文件夹：")
                        folders.forEach { folder ->
                            val count = viewModel.conversations.count { it.folderId == folder.id }
                            appendLine("- id=${folder.id} · ${folder.name} · $count 个会话")
                        }
                    }.trimEnd())
                }
                "folder_create", "create_folder", "新建文件夹" -> {
                    if (folderName.isNullOrEmpty()) return@AgentTool errorResult("folder_create 需要 folder_name 参数")
                    val created = viewModel.createFolder(folderName) ?: return@AgentTool errorResult("文件夹名不能为空")
                    okResult("已创建文件夹：${created.name}（id=${created.id}）")
                }
                "folder_rename", "rename_folder", "重命名文件夹" -> {
                    val target = folders.firstOrNull { it.id == folderIdRaw }
                        ?: return@AgentTool errorResult("folder_rename 需要有效的 folder_id。可先用 action=folder_list 查看文件夹 id。")
                    val newName = folderName?.takeIf { it.isNotEmpty() }
                        ?: return@AgentTool errorResult("folder_rename 需要 folder_name 作为新名称")
                    val oldName = target.name
                    viewModel.renameFolder(target.id, newName)
                    okResult("已将文件夹「$oldName」重命名为：$newName")
                }
                "folder_delete", "delete_folder", "删除文件夹" -> {
                    val target = resolveFolder()
                        ?: return@AgentTool errorResult("找不到文件夹：${folderIdRaw ?: folderName ?: "(未指定)"}。可用 action=folder_list 查看。")
                    val count = viewModel.conversations.count { it.folderId == target.id }
                    viewModel.deleteFolder(target.id)
                    okResult("已删除文件夹「${target.name}」；其中的 $count 个会话已移回根目录（会话与消息保留）。")
                }
                "move_to_folder", "move", "移动到文件夹" -> {
                    val ids = targetIds()
                    if (ids.isEmpty()) return@AgentTool errorResult("当前没有会话或找不到指定会话，请先指定 id 或 ids")
                    val toRoot = isRootKey() && folderName.isNullOrEmpty()
                    val target = if (toRoot) {
                        null
                    } else {
                        resolveFolder() ?: return@AgentTool errorResult(
                            "找不到目标文件夹：${folderIdRaw ?: folderName}。可用 action=folder_list 查看，或先 folder_create。",
                        )
                    }
                    var moved = 0
                    val movedTitles = mutableListOf<String>()
                    val missing = mutableListOf<String>()
                    ids.forEach { id ->
                        val conv = viewModel.conversations.firstOrNull { it.id == id }
                        if (conv == null) {
                            missing += id
                        } else {
                            viewModel.moveConversationToFolder(conv.id, target?.id)
                            moved++
                            movedTitles += conv.title
                        }
                    }
                    okResult(buildString {
                        if (moved > 0) {
                            if (toRoot) append("已将 $moved 个会话移回根目录") else append("已将 $moved 个会话移动到文件夹「${target?.name}」")
                            if (moved == 1) append("：${movedTitles.single()}") else append("：${movedTitles.take(15).joinToString("、")}${if (moved > 15) " 等" else ""}")
                        }
                        if (missing.isNotEmpty()) {
                            if (moved > 0) append("；")
                            append("找不到 ${missing.size} 个会话 id：${missing.take(10).joinToString("、")}")
                        }
                    })
                }
                "rename", "重命名" -> {
                    val id = params.str("id") ?: viewModel.currentConversationId
                    if (id.isEmpty()) return@AgentTool errorResult("当前没有会话，请先指定 id")
                    val conv = viewModel.conversations.firstOrNull { it.id == id }
                        ?: return@AgentTool errorResult("找不到会话：$id。可调用 vapor_list_conversations 查看。")
                    val title = params.str("title")?.trim()
                        ?: return@AgentTool errorResult("rename 需要 title 参数")
                    if (title.isEmpty()) return@AgentTool errorResult("title 不能为空")
                    viewModel.renameConversation(conv.id, title)
                    okResult("已将会话重命名为：$title")
                }
                "archive", "归档" -> {
                    val ids = targetIds()
                    if (ids.isEmpty()) return@AgentTool errorResult("当前没有会话或找不到指定会话，请先指定 id 或 ids")
                    val found = ids.mapNotNull { id -> viewModel.conversations.firstOrNull { it.id == id }?.let { id to it } }
                    val missing = ids.filter { id -> found.none { it.first == id } }
                    viewModel.archiveConversations(found.map { it.first })
                    val titles = found.map { it.second.title }
                    okResult(buildString {
                        if (titles.isNotEmpty()) {
                            append("已归档 ${titles.size} 个会话")
                            if (titles.size == 1) append("：${titles.single()}") else append("：${titles.take(15).joinToString("、")}${if (titles.size > 15) " 等" else ""}")
                        }
                        if (missing.isNotEmpty()) {
                            if (titles.isNotEmpty()) append("；")
                            append("找不到 ${missing.size} 个会话 id：${missing.take(10).joinToString("、")}")
                        }
                    })
                }
                "unarchive", "取消归档" -> {
                    val ids = targetIds()
                    if (ids.isEmpty()) return@AgentTool errorResult("当前没有会话或找不到指定会话，请先指定 id 或 ids")
                    val found = ids.mapNotNull { id -> viewModel.archivedConversations.firstOrNull { it.id == id }?.let { id to it } }
                    val missing = ids.filter { id -> found.none { it.first == id } }
                    viewModel.unarchiveConversations(found.map { it.first })
                    val titles = found.map { it.second.title }
                    okResult(buildString {
                        if (titles.isNotEmpty()) {
                            append("已取消归档 ${titles.size} 个会话")
                            if (titles.size == 1) append("：${titles.single()}") else append("：${titles.take(15).joinToString("、")}${if (titles.size > 15) " 等" else ""}")
                        }
                        if (missing.isNotEmpty()) {
                            if (titles.isNotEmpty()) append("；")
                            append("归档里找不到 ${missing.size} 个会话 id：${missing.take(10).joinToString("、")}")
                        }
                    })
                }
                "restore", "restore_trash", "恢复" -> {
                    val ids = targetIds()
                    if (ids.isEmpty()) return@AgentTool errorResult("当前没有会话或找不到指定会话，请先指定 id 或 ids")
                    val found = ids.mapNotNull { id -> viewModel.trashedConversations.firstOrNull { it.id == id }?.let { id to it } }
                    val missing = ids.filter { id -> found.none { it.first == id } }
                    found.forEach { (id, _) -> viewModel.restoreConversation(id) }
                    val titles = found.map { it.second.title }
                    okResult(buildString {
                        if (titles.isNotEmpty()) {
                            append("已从回收站恢复 ${titles.size} 个会话")
                            if (titles.size == 1) append("：${titles.single()}") else append("：${titles.take(15).joinToString("、")}${if (titles.size > 15) " 等" else ""}")
                        }
                        if (missing.isNotEmpty()) {
                            if (titles.isNotEmpty()) append("；")
                            append("回收站里找不到 ${missing.size} 个会话 id：${missing.take(10).joinToString("、")}")
                        }
                    })
                }
                "pin", "置顶", "unpin", "取消置顶", "delete", "删除" -> {
                    val ids = targetIds()
                    if (ids.isEmpty()) return@AgentTool errorResult("当前没有会话，请先指定 id 或 ids")
                    val found = ids.mapNotNull { id -> viewModel.conversations.firstOrNull { it.id == id }?.let { id to it } }
                    val missing = ids.filter { id -> found.none { it.first == id } }
                    val doneTitles = found.map { it.second.title }
                    when (action) {
                        "pin", "置顶" -> found.forEach { (_, conv) -> if (!conv.pinned) viewModel.togglePinConversation(conv.id) }
                        "unpin", "取消置顶" -> found.forEach { (_, conv) -> if (conv.pinned) viewModel.togglePinConversation(conv.id) }
                        else -> found.forEach { (_, conv) -> viewModel.deleteConversation(conv.id) }
                    }
                    val verb = when (action) {
                        "pin", "置顶" -> "已置顶"
                        "unpin", "取消置顶" -> "已取消置顶"
                        else -> "已移入回收站（可在会话管理 → 回收站恢复）"
                    }
                    okResult(buildString {
                        if (doneTitles.isNotEmpty()) {
                            append("$verb ${doneTitles.size} 个会话")
                            if (doneTitles.size == 1) append("：${doneTitles.single()}") else append("：${doneTitles.take(15).joinToString("、")}${if (doneTitles.size > 15) " 等" else ""}")
                        }
                        if (missing.isNotEmpty()) {
                            if (doneTitles.isNotEmpty()) append("；")
                            append("找不到 ${missing.size} 个会话 id：${missing.take(10).joinToString("、")}")
                        }
                    })
                }
                "tag_list", "list_tags", "标签列表" -> {
                    val tags = viewModel.conversations.flatMap { it.tags }.distinct()
                        .sortedWith(String.CASE_INSENSITIVE_ORDER)
                    if (tags.isEmpty()) return@AgentTool okResult("当前没有会话标签。可用 action=tag_add 给会话添加标签。")
                    okResult(buildString {
                        appendLine("共 ${tags.size} 个标签：")
                        tags.forEach { tag ->
                            val count = viewModel.conversations.count { tag in it.tags }
                            appendLine("- $tag · $count 个会话")
                        }
                    }.trimEnd())
                }
                "tag_add", "add_tag", "添加标签" -> {
                    val tag = com.pencilcore.vapor.data.ConversationTags.normalizeName(params.str("tag").orEmpty())
                        ?: return@AgentTool errorResult("tag_add 需要 tag 参数（标签名不能为空）")
                    val ids = targetIds()
                    if (ids.isEmpty()) return@AgentTool errorResult("当前没有会话，请先指定 id 或 ids")
                    val found = ids.mapNotNull { id -> viewModel.conversations.firstOrNull { it.id == id } }
                    val missing = ids.filter { id -> found.none { it.id == id } }
                    viewModel.addTagToConversations(found.map { it.id }, tag)
                    okResult(buildString {
                        if (found.isNotEmpty()) {
                            append("已为 ${found.size} 个会话添加标签「$tag」")
                            if (found.size == 1) append("：${found.single().title}") else append("：${found.take(15).joinToString("、")}${if (found.size > 15) " 等" else ""}")
                        }
                        if (missing.isNotEmpty()) {
                            if (found.isNotEmpty()) append("；")
                            append("找不到 ${missing.size} 个会话 id：${missing.take(10).joinToString("、")}")
                        }
                    })
                }
                "tag_remove", "remove_tag", "移除标签", "tag_delete_from_conversation" -> {
                    val tag = com.pencilcore.vapor.data.ConversationTags.normalizeName(params.str("tag").orEmpty())
                        ?: return@AgentTool errorResult("tag_remove 需要 tag 参数")
                    val ids = targetIds()
                    if (ids.isEmpty()) return@AgentTool errorResult("当前没有会话，请先指定 id 或 ids")
                    val found = ids.mapNotNull { id -> viewModel.conversations.firstOrNull { it.id == id } }
                        .filter { tag in it.tags }
                    val missing = ids.filter { id -> viewModel.conversations.none { it.id == id } }
                    viewModel.removeTagFromConversations(found.map { it.id }, tag)
                    okResult(buildString {
                        if (found.isNotEmpty()) append("已从 ${found.size} 个会话移除标签「$tag」")
                        if (missing.isNotEmpty()) {
                            if (found.isNotEmpty()) append("；")
                            append("找不到 ${missing.size} 个会话 id：${missing.take(10).joinToString("、")}")
                        }
                    }.ifEmpty { "这些会话本来就没有标签「$tag」" })
                }
                "tag_set", "set_tags", "设置标签" -> {
                    val tagsProvided = (params as? JsonObject)?.containsKey("tags") == true || !params.str("tag").isNullOrBlank()
                    if (!tagsProvided) {
                        return@AgentTool errorResult("tag_set 需要 tags 参数（字符串数组或逗号分隔；传空数组或空字符串表示清空）")
                    }
                    val tags = com.pencilcore.vapor.data.ConversationTags.normalize(
                        params.strList("tags").flatMap { it.split(',', '，') } +
                            listOfNotNull(params.str("tag")?.takeIf { it.isNotBlank() }),
                    )
                    val ids = targetIds()
                    if (ids.isEmpty()) return@AgentTool errorResult("当前没有会话，请先指定 id 或 ids")
                    val found = ids.mapNotNull { id -> viewModel.conversations.firstOrNull { it.id == id } }
                    val missing = ids.filter { id -> found.none { it.id == id } }
                    found.forEach { conv -> viewModel.setConversationTags(conv.id, tags) }
                    okResult(buildString {
                        if (found.isNotEmpty()) {
                            if (tags.isEmpty()) {
                                append("已清空 ${found.size} 个会话的标签")
                            } else {
                                append("已把 ${found.size} 个会话的标签设为：${tags.joinToString("、")}")
                            }
                        }
                        if (missing.isNotEmpty()) {
                            if (found.isNotEmpty()) append("；")
                            append("找不到 ${missing.size} 个会话 id：${missing.take(10).joinToString("、")}")
                        }
                    })
                }
                "tag_rename", "rename_tag", "重命名标签" -> {
                    val oldName = com.pencilcore.vapor.data.ConversationTags.normalizeName(params.str("tag").orEmpty())
                        ?: return@AgentTool errorResult("tag_rename 需要 tag 参数作为旧标签名")
                    val newName = com.pencilcore.vapor.data.ConversationTags.normalizeName(
                        params.str("new_name") ?: params.str("tag_name") ?: params.str("name").orEmpty(),
                    ) ?: return@AgentTool errorResult("tag_rename 需要 new_name 参数作为新标签名")
                    if (viewModel.conversations.none { oldName in it.tags }) {
                        return@AgentTool errorResult("找不到标签：$oldName。可用 action=tag_list 查看现有标签。")
                    }
                    viewModel.renameConversationTag(oldName, newName)
                    okResult("已将标签「$oldName」重命名为：$newName")
                }
                "tag_delete", "delete_tag", "删除标签" -> {
                    val tag = com.pencilcore.vapor.data.ConversationTags.normalizeName(params.str("tag").orEmpty())
                        ?: return@AgentTool errorResult("tag_delete 需要 tag 参数")
                    val count = viewModel.conversations.count { tag in it.tags }
                    if (count == 0) return@AgentTool errorResult("找不到标签：$tag。可用 action=tag_list 查看现有标签。")
                    viewModel.deleteConversationTag(tag)
                    okResult("已删除标签「$tag」（从 $count 个会话上移除，会话与消息保留）。")
                }
                else -> errorResult(
                    "未知操作：$action。可用：rename / pin / unpin / archive / unarchive / restore / delete / folder_list / folder_create / folder_rename / folder_delete / move_to_folder / " +
                        "tag_list / tag_add / tag_remove / tag_set / tag_rename / tag_delete",
                )
            }
        },
        exposure = ToolExposure.DEFERRED,
        sensitive = true,
    )

    /**
     * 人格 / 酒馆角色卡管理：查看、创建、修改、删除人格，以及选用人格。
     * 与「设置 → 交互 → 人格」页共用同一份 ViewModel 数据，写入后立即落盘并刷新界面。
     * update 只覆盖本次传入的字段，未传字段保持原值；传空字符串 / 空数组可清空对应字段。
     */
    private fun managePersona(): VaporSelfToolEntry = VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_manage_persona",
            description = "Manage Vapor personas (custom assistants and SillyTavern-style character cards): list, get, create, " +
                "update (edit), delete, select (bind to the current conversation, or remember as the persona for the next new conversation). " +
                "Built-in preset personas are also selectable directly (ids like preset:tutor) but are read-only: customize them with " +
                "preset_override (per-preset override prompt) or global_override (one override prompt for every persona). " +
                "A persona has: name, description, avatar (emoji), category, tags, prompt (main persona instructions), examples, pinned, " +
                "personality, scenario (character card fields), first_mes (opening message), " +
                "alternate_greetings (string array), system_prompt, post_history_instructions, author_note, author_note_depth, " +
                "lorebook (array of world-info entries: name, keys, secondary_keys, secondary_logic, content, constant, enabled, " +
                "case_sensitive, order, position, depth, role, probability, match_whole_word, group, scan_depth), lore_scan_depth, lore_budget_chars. " +
                "Entry keys accept /regex/flags syntax; probability is rolled deterministically per turn; entries in the same group keep only the first by order. " +
                "For update, only the fields you pass are changed; pass an empty string or empty array to clear a field. " +
                "Use action=list or get first to see existing ids. When the user asks to create / write / modify / delete a persona or character card, do it with this tool instead of telling them to do it by hand.",
            label = "管理 Vapor 人格",
            parameters = schema(required = listOf("action")) {
                put(
                    "action",
                    strProp(
                        "Action: list / get / create / update / delete / select / preset_list / preset_override / global_override",
                        listOf("list", "get", "create", "update", "delete", "select", "preset_list", "preset_override", "global_override"),
                    ),
                )
                put("id", strProp("Persona id (or exact/partial name) to get / update / delete / select; preset ids look like preset:tutor"))
                put("preset_id", strProp("Preset id (e.g. tutor, buddy) for preset_override; also accepts the preset persona id preset:tutor"))
                put("override_prompt", strProp("Override prompt to append after the preset's built-in prompt (wins on conflict); empty string clears the override"))
                put("global_override", strProp("Global override prompt applied to every persona and the default persona (wins on conflict); empty string turns it off"))
                put("name", strProp("Persona name: required for create; new name for update; also accepted as the target lookup when id is omitted"))
                put("new_name", strProp("New name when updating a persona located by name"))
                put("description", strProp("Short one-line description"))
                put("avatar", strProp("Avatar emoji or 1-2 characters"))
                put("category", strProp("Category, e.g. roleplay / assistant / study / work / life; empty means assistant"))
                put(
                    "tags",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "Style tags (max 4), string array or comma-separated string; empty clears")
                        put("items", buildJsonObject { put("type", "string") })
                    },
                )
                put("prompt", strProp("Main persona instructions / character description written into the prompt"))
                put("examples", strProp("Example dialogue text"))
                put("pinned", boolProp("Pin this persona to the front of lists"))
                put("personality", strProp("Character card: character personality"))
                put("scenario", strProp("Character card: scenario / setting"))
                put("first_mes", strProp("Character card: opening message sent automatically when a new chat starts"))
                put(
                    "alternate_greetings",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "Character card: alternate opening messages (swipeable greeting branches)")
                        put("items", buildJsonObject { put("type", "string") })
                    },
                )
                put("system_prompt", strProp("Character card: character system prompt prepended to the persona"))
                put("post_history_instructions", strProp("Character card: instructions appended near the end of each user turn"))
                put("author_note", strProp("Character card: author's note injected every turn"))
                put("author_note_depth", intProp("Character card: author's note insertion depth (0 = right before latest message)"))
                put("lore_scan_depth", intProp("Character card: how many recent messages the lorebook scans (1-50)"))
                put("lore_budget_chars", intProp("Character card: max characters of lorebook content injected per turn (200-100000)"))
                put(
                    "lorebook",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "Character card: full world-info entry list (replaces the existing lorebook)")
                        put("items", buildJsonObject {
                            put("type", "object")
                            put("properties", buildJsonObject {
                                put("id", strProp("Entry id (optional)"))
                                put("name", strProp("Entry note name"))
                                put("keys", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                                put("secondary_keys", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                                put("secondary_logic", strProp("and_any / and_all / not_all / not_any"))
                                put("content", strProp("Text injected when triggered"))
                                put("constant", boolProp("Always inject regardless of keywords"))
                                put("enabled", boolProp("Default true"))
                                put("case_sensitive", boolProp("Default false"))
                                put("order", intProp("Insertion order, smaller first, default 100"))
                                put("position", strProp("before_char / after_char / at_depth"))
                                put("depth", intProp("Depth when position is at_depth, default 4"))
                                put("role", strProp("Role when at_depth: system / user / assistant"))
                                put("probability", intProp("Trigger probability 1-100, default 100"))
                                put("match_whole_word", boolProp("Whole-word match for Latin keywords, default false"))
                                put("group", strProp("Exclusive group: only the first-by-order entry in the same group fires per turn; empty = none"))
                                put("scan_depth", intProp("Per-entry scan depth in recent messages (0 = use persona lore_scan_depth, max 50)"))
                            })
                        })
                    },
                )
                put("select", boolProp("For create/update: bind the saved persona right away (select action does the same)"))
            },
        ) { _, params, _, _ ->
            val action = params.str("action")?.trim()?.lowercase() ?: return@AgentTool errorResult("缺少 action 参数")
            val obj = params as? JsonObject
            fun has(key: String): Boolean = obj?.containsKey(key) == true
            fun rawStr(key: String): String? = (obj?.get(key) as? JsonPrimitive)?.contentOrNull

            fun findPersona(key: String?): Persona? {
                val k = key?.trim().orEmpty()
                if (k.isEmpty()) return null
                val all = viewModel.allPersonas
                return all.firstOrNull { it.id == k }
                    ?: all.firstOrNull { it.name.equals(k, ignoreCase = true) }
                    ?: all.firstOrNull { it.name.contains(k, ignoreCase = true) }
            }
            fun presetReadOnlyError(persona: Persona): String? {
                if (!PersonaStore.isPresetPersona(persona.id)) return null
                val presetId = PersonaStore.presetIdOf(persona.id).orEmpty()
                return "「${persona.name}」是内置预设人格（只读），不能修改或删除。可用 action=preset_override、preset_id=$presetId 写覆盖提示词（空字符串清除），或用 action=create 新建自定义人格。"
            }
            val targetKey = params.str("id") ?: params.str("persona_id") ?: params.str("persona")
            val target = findPersona(targetKey ?: params.str("name"))

            fun formatLore(entry: LoreEntry): String {
                val keys = if (entry.constant) "常驻" else entry.keys.joinToString("/").ifEmpty { "(无关键词)" }
                return "- ${entry.name.ifBlank { entry.id }} · $keys · ${entry.position} · ${entry.content.length} 字" +
                    (if (entry.group.isNotBlank()) " · 组:${entry.group}" else "") +
                    (if (entry.probability < 100) " · 概率${entry.probability}%" else "") +
                    (if (entry.matchWholeWord) " · 全词" else "")
            }
            fun describe(persona: Persona): String = buildString {
                appendLine("id=${persona.id} · ${persona.name}${if (persona.pinned) " · 置顶" else ""}")
                appendLine("分类：${PersonaStore.categoryOf(persona)} · 头像：${persona.avatarImage.ifBlank { persona.avatar.ifBlank { "(首字)" } }}")
                if (persona.description.isNotBlank()) appendLine("简介：${persona.description}")
                if (persona.tags.isNotEmpty()) appendLine("标签：${persona.tags.joinToString("、")}")
                if (persona.prompt.isNotBlank()) appendLine("设定：${persona.prompt}")
                if (persona.examples.isNotBlank()) appendLine("示例：${persona.examples}")
                if (persona.personality.isNotBlank()) appendLine("性格：${persona.personality}")
                if (persona.scenario.isNotBlank()) appendLine("场景：${persona.scenario}")
                if (persona.firstMes.isNotBlank()) appendLine("开场白：${persona.firstMes}")
                if (persona.alternateGreetings.isNotEmpty()) appendLine("备选开场白：${persona.alternateGreetings.size} 个")
                if (persona.systemPrompt.isNotBlank()) appendLine("角色系统提示词：${persona.systemPrompt}")
                if (persona.postHistoryInstructions.isNotBlank()) appendLine("后置指令：${persona.postHistoryInstructions}")
                if (persona.authorNote.isNotBlank()) appendLine("作者注释（深度 ${persona.authorNoteDepth}）：${persona.authorNote}")
                appendLine("世界书：${persona.lorebook.size} 条（扫描深度 ${persona.loreScanDepth}，预算 ${persona.loreBudgetChars} 字）")
                persona.lorebook.forEach { appendLine("  ${formatLore(it)}") }
            }.trimEnd()

            fun parseLoreElement(element: JsonElement?): List<LoreEntry> {
                val arr = element as? JsonArray ?: return emptyList()
                return arr.mapIndexedNotNull { index, el ->
                    val o = el as? JsonObject ?: return@mapIndexedNotNull null
                    fun s(k: String): String? = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()
                    fun b(k: String, default: Boolean): Boolean = (o[k] as? JsonPrimitive)?.booleanOrNull ?: default
                    fun i(k: String, default: Int): Int = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull() ?: default
                    fun list(k: String): List<String> {
                        return when (val v = o[k]) {
                            is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                            is JsonPrimitive -> v.contentOrNull.orEmpty().split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
                            else -> emptyList()
                        }
                    }
                    val content = s("content").orEmpty()
                    val keys = list("keys")
                    if (content.isEmpty() && keys.isEmpty()) return@mapIndexedNotNull null
                    LoreEntry(
                        id = s("id")?.takeIf { it.isNotEmpty() } ?: "lore-${index + 1}",
                        name = s("name") ?: s("comment") ?: "",
                        keys = keys,
                        secondaryKeys = list("secondary_keys").ifEmpty { list("secondaryKeys") },
                        secondaryLogic = s("secondary_logic") ?: s("secondaryLogic") ?: "and_any",
                        content = content,
                        constant = b("constant", false),
                        enabled = b("enabled", true),
                        caseSensitive = b("case_sensitive", false) || b("caseSensitive", false),
                        order = i("order", 100),
                        position = s("position") ?: s("position_type") ?: LoreEntry.POS_BEFORE_CHAR,
                        depth = i("depth", 4),
                        role = s("role") ?: "system",
                        probability = i("probability", 100),
                        matchWholeWord = b("match_whole_word", false) || b("matchWholeWord", false),
                        group = s("group").orEmpty(),
                        scanDepth = i("scan_depth", 0).coerceIn(0, 50),
                    )
                }
            }

            fun applyFields(base: Persona): Persona {
                var next = base
                if (has("description")) next = next.copy(description = rawStr("description").orEmpty())
                if (has("avatar")) next = next.copy(avatar = rawStr("avatar").orEmpty())
                if (has("category")) next = next.copy(category = rawStr("category").orEmpty())
                if (has("tags")) {
                    val tags = params.strList("tags").flatMap { it.split(',', '，') }
                    next = next.copy(tags = tags)
                }
                if (has("prompt")) next = next.copy(prompt = rawStr("prompt").orEmpty())
                if (has("examples")) next = next.copy(examples = rawStr("examples").orEmpty())
                params.bool("pinned")?.let { next = next.copy(pinned = it) }
                if (has("personality")) next = next.copy(personality = rawStr("personality").orEmpty())
                if (has("scenario")) next = next.copy(scenario = rawStr("scenario").orEmpty())
                if (has("first_mes")) next = next.copy(firstMes = rawStr("first_mes").orEmpty())
                if (has("alternate_greetings")) next = next.copy(alternateGreetings = params.strList("alternate_greetings"))
                if (has("system_prompt")) next = next.copy(systemPrompt = rawStr("system_prompt").orEmpty())
                if (has("post_history_instructions")) next = next.copy(postHistoryInstructions = rawStr("post_history_instructions").orEmpty())
                if (has("author_note")) next = next.copy(authorNote = rawStr("author_note").orEmpty())
                params.int("author_note_depth")?.let { next = next.copy(authorNoteDepth = it) }
                params.int("lore_scan_depth")?.let { next = next.copy(loreScanDepth = it) }
                params.int("lore_budget_chars")?.let { next = next.copy(loreBudgetChars = it) }
                if (has("lorebook")) next = next.copy(lorebook = parseLoreElement(obj?.get("lorebook")))
                return next
            }

            when (action) {
                "list", "列表", "list_personas", "查看列表" -> {
                    val all = viewModel.personas
                    val presets = viewModel.presetPersonas
                    val globalOverride = viewModel.personaOverrides.globalPrompt
                    return@AgentTool okResult(buildString {
                        if (all.isEmpty()) {
                            appendLine("当前没有自定义人格（只有内置的「默认人格」与 ${presets.size} 个预设人格）。可用 action=create 新建。")
                        } else {
                            appendLine("共 ${all.size} 个自定义人格（另有内置「默认人格」与 ${presets.size} 个预设人格）：")
                            all.forEach { p ->
                                val count = viewModel.conversations.count { it.personaId == p.id }
                                val pending = if (viewModel.defaultNewChatPersonaId == p.id) " · 新对话默认" else ""
                                appendLine("- id=${p.id} · ${p.name} · 分类:${PersonaStore.categoryOf(p)} · $count 个会话$pending")
                            }
                        }
                        appendLine("预设人格（只读，可直接 select；id 形如 preset:tutor）：")
                        presets.forEach { p ->
                            val override = viewModel.personaOverrides.presetPrompts[PersonaStore.presetIdOf(p.id).orEmpty()].orEmpty()
                            val count = viewModel.conversations.count { it.personaId == p.id }
                            val pending = if (viewModel.defaultNewChatPersonaId == p.id) " · 新对话默认" else ""
                            val mark = if (override.isNotBlank()) " · 已设覆盖(${override.length}字)" else ""
                            appendLine("- id=${p.id} · ${p.name} · ${p.description}$mark · $count 个会话$pending")
                        }
                        appendLine(if (globalOverride.isBlank()) "全局覆盖：未设置" else "全局覆盖（${globalOverride.length} 字）：$globalOverride")
                    }.trimEnd())
                }
                "get", "查看", "读取", "读取人格", "查看人格" -> {
                    val p = target ?: return@AgentTool errorResult("找不到人格：${targetKey ?: params.str("name") ?: "(未指定)"}。可用 action=list 查看。")
                    val presetId = PersonaStore.presetIdOf(p.id)
                    val extra = if (presetId != null) {
                        val override = viewModel.personaOverrides.presetPrompts[presetId].orEmpty()
                        val global = viewModel.personaOverrides.globalPrompt
                        buildString {
                            append("\n（内置预设人格，只读；preset_id=").append(presetId).append("）")
                            append("\n覆盖提示词：").append(if (override.isBlank()) "(未设置)" else override)
                            append("\n全局覆盖：").append(if (global.isBlank()) "(未设置)" else global)
                        }
                    } else ""
                    okResult(describe(p) + extra)
                }
                "create", "新建", "创建", "添加", "new" -> {
                    val rawName = params.str("name")?.trim().orEmpty()
                    if (rawName.isEmpty()) return@AgentTool errorResult("create 需要 name 参数")
                    val id = viewModel.newPersonaId()
                    val uniqueName = PersonaStore.uniqueName(rawName, viewModel.allPersonas)
                    val base = Persona(id = id, name = uniqueName)
                    val filled = applyFields(base)
                    val saved = viewModel.savePersona(filled)
                    if (params.bool("select") == true) viewModel.applyPersonaSelection(saved.id)
                    okResult("已创建人格：${saved.name}（id=${saved.id}）\n" + describe(saved))
                }
                "update", "编辑", "修改", "更新", "edit" -> {
                    val existing = target ?: return@AgentTool errorResult("找不到人格：${targetKey ?: params.str("name") ?: "(未指定)"}。可用 action=list 查看。")
                    presetReadOnlyError(existing)?.let { return@AgentTool errorResult(it) }
                    var next = existing
                    val newName = params.str("new_name") ?: if (targetKey != null) params.str("name") else null
                    if (newName != null) {
                        val cleaned = newName.trim()
                        if (cleaned.isEmpty()) return@AgentTool errorResult("人格名称不能为空")
                        val conflict = viewModel.allPersonas.any { it.id != existing.id && it.name == cleaned }
                        if (conflict) return@AgentTool errorResult("已存在同名人格：$cleaned，请换一个名字（或改用 new_name）")
                        next = next.copy(name = cleaned)
                    }
                    next = applyFields(next)
                    val saved = viewModel.savePersona(next)
                    if (params.bool("select") == true) viewModel.applyPersonaSelection(saved.id)
                    okResult("已更新人格：${saved.name}（id=${saved.id}）\n" + describe(saved))
                }
                "delete", "删除", "移除" -> {
                    val existing = target ?: return@AgentTool errorResult("找不到人格：${targetKey ?: params.str("name") ?: "(未指定)"}。可用 action=list 查看。")
                    presetReadOnlyError(existing)?.let { return@AgentTool errorResult(it) }
                    val bound = viewModel.conversations.count { it.personaId == existing.id }
                    viewModel.deletePersona(existing.id)
                    okResult("已删除人格：${existing.name}（id=${existing.id}）${if (bound > 0) "；$bound 个绑定它的会话已回落到默认人格" else ""}")
                }
                "select", "选用", "选择", "切换", "绑定", "use" -> {
                    val existing = target ?: return@AgentTool errorResult("找不到人格：${targetKey ?: params.str("name") ?: "(未指定)"}。可用 action=list 查看。")
                    viewModel.applyPersonaSelection(existing.id)
                    val where = if (viewModel.currentConversationId.isEmpty()) "新对话首屏（下一个新对话沿用）" else "当前会话"
                    okResult("已为$where 选用人格：${existing.name}")
                }
                "preset_list", "预设列表", "list_presets" -> {
                    val overrides = viewModel.personaOverrides
                    okResult(buildString {
                        appendLine("内置预设人格（可直接 select，id 形如 preset:tutor；只读，可用 action=preset_override 写覆盖提示词）：")
                        viewModel.presetPersonas.forEach { p ->
                            val presetId = PersonaStore.presetIdOf(p.id).orEmpty()
                            val override = overrides.presetPrompts[presetId].orEmpty()
                            val count = viewModel.conversations.count { it.personaId == p.id }
                            val pending = if (viewModel.defaultNewChatPersonaId == p.id) " · 新对话默认" else ""
                            appendLine(
                                "- preset_id=$presetId · id=${p.id} · ${p.name} · ${p.description} · $count 个会话$pending" +
                                    if (override.isNotBlank()) " · 覆盖提示词(${override.length}字)：$override" else "",
                            )
                        }
                        appendLine(if (overrides.globalPrompt.isBlank()) "全局覆盖：未设置" else "全局覆盖（${overrides.globalPrompt.length} 字）：${overrides.globalPrompt}")
                    }.trimEnd())
                }
                "preset_override", "预设覆盖", "override_preset" -> {
                    val rawPreset = (params.str("preset_id") ?: params.str("preset") ?: params.str("id")).orEmpty().trim()
                    val presetId = PersonaStore.presetIdOf(rawPreset) ?: rawPreset
                    val preset = PersonaStore.presetById(presetId)
                        ?: return@AgentTool errorResult("找不到预设人格：${rawPreset.ifEmpty { "(未指定)" }}。可用 action=preset_list 查看 preset_id。")
                    val jObj = params as? JsonObject
                    val key = listOf("override_prompt", "override", "prompt").firstOrNull { jObj?.containsKey(it) == true }
                        ?: return@AgentTool errorResult("preset_override 需要 override_prompt 参数（覆盖提示词文本，冲突时优先于预设原文；传空字符串表示清除覆盖）")
                    val overridden = params.str(key).orEmpty().trim()
                    val old = viewModel.personaOverrides.presetPrompts[preset.id].orEmpty()
                    viewModel.savePresetOverride(preset.id, overridden)
                    okResult(
                        when {
                            overridden.isEmpty() && old.isNotBlank() -> "已清除预设人格「${preset.name}」的覆盖提示词，恢复预设原文"
                            overridden.isEmpty() -> "预设人格「${preset.name}」原本就没有覆盖提示词"
                            old == overridden -> "预设人格「${preset.name}」的覆盖提示词未改动"
                            else -> "已为预设人格「${preset.name}」保存覆盖提示词（${overridden.length} 字）：追加在预设原文之后，冲突时优先；下一轮对话生效。"
                        },
                    )
                }
                "global_override", "全局覆盖" -> {
                    val jObj = params as? JsonObject
                    val key = listOf("global_override", "override_prompt", "override", "prompt").firstOrNull { jObj?.containsKey(it) == true }
                        ?: return@AgentTool errorResult("global_override 需要 global_override 参数（对所有人生效的覆盖提示词；传空字符串表示关闭）")
                    val text = params.str(key).orEmpty().trim()
                    val old = viewModel.personaOverrides.globalPrompt
                    viewModel.saveGlobalOverride(text)
                    okResult(
                        when {
                            text.isEmpty() && old.isNotBlank() -> "已关闭全局覆盖提示词"
                            text.isEmpty() -> "全局覆盖原本就未开启"
                            old == text -> "全局覆盖提示词未改动"
                            else -> "已保存全局覆盖提示词（${text.length} 字）：对所有会话、所有人格（含默认人格）生效，冲突时优先级最高；下一轮对话生效。"
                        },
                    )
                }
                else -> errorResult("未知操作：$action。可用：list / get / create / update / delete / select / preset_list / preset_override / global_override")
            }
        },
        exposure = ToolExposure.DEFERRED,
        sensitive = true,
    )
}