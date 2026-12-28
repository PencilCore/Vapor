// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.openai

import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.ThinkingLevel
import java.net.URI
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 思考参数协议：不同服务商的「思考强度」控制字段互不相同，这里按来源做适配
 * （适配范围与档位规则对齐 UNL 的 ProviderReasoning / ReasoningCapabilityResolver）：
 * - OPENAI / XAI / CUSTOM：`reasoning_effort: minimal|low|medium|high|xhigh|max`，OFF 发 `none`；
 * - OPENROUTER：`reasoning: { effort: ... }`；
 * - DEEPSEEK：`thinking: { type }` 开关 + `reasoning_effort`（low/high/max）；
 * - BAILIAN（百炼）：qwen3.7 用 `enable_thinking` + `thinking_budget`；qwen3.8 / deepseek / kimi-k3 用 `reasoning_effort`；
 *   kimi-k2.5 / k2.6 只支持 `thinking` 开关；
 * - SILICONFLOW：`enable_thinking` + `thinking_budget`；
 * - MOONSHOT：kimi-k3 用 `reasoning_effort`；k2.5 / k2.6 用 `thinking` 开关；
 * - MIMO：`thinking` 开关；MINIMAX：固定默认思考，无强度字段。
 */
enum class ReasoningSource {
    OPENAI,
    XAI,
    BAILIAN,
    SILICONFLOW,
    DEEPSEEK,
    MOONSHOT,
    MIMO,
    MINIMAX,
    OPENROUTER,
    CUSTOM,
}

/**
 * 当前模型的思考档位能力。
 *
 * - [supported]：模型真正支持的分档（不含 OFF / DEFAULT）；
 * - [canDisable]：是否允许关闭思考；
 * - [mandatory]：是否强制思考（不允许 OFF）；
 * - [maxBudgetTokens]：预算型服务商（百炼 qwen3.7 等）允许的最大 `thinking_budget`。
 *
 * [selectable] 是滑条上实际应显示的档位：允许关闭时包含 OFF，始终包含 DEFAULT（交给服务商默认 / 只支持开关的模型用它表示「开」），
 * 再按强度从小到大附上模型支持的分档。
 */
data class ThinkingCapabilities(
    val supported: List<ThinkingLevel> = emptyList(),
    val canDisable: Boolean = false,
    val mandatory: Boolean = false,
    val maxBudgetTokens: Int? = null,
) {
    val selectable: List<ThinkingLevel>
        get() = buildList {
            if (canDisable && !mandatory) add(ThinkingLevel.OFF)
            add(ThinkingLevel.DEFAULT)
            supported
                .asSequence()
                .filter { it != ThinkingLevel.OFF && it != ThinkingLevel.DEFAULT }
                .distinct()
                .sortedBy { it.ordinal }
                .forEach(::add)
        }

    /** 把任意档位归一到模型真正支持的档位：不支持时取不超过它的最高可用档，再不行退回 DEFAULT。 */
    fun normalize(requested: ThinkingLevel?): ThinkingLevel {
        val options = selectable
        if (options.isEmpty()) return ThinkingLevel.DEFAULT
        if (requested != null && requested in options) return requested
        if (requested == null || requested == ThinkingLevel.OFF || requested == ThinkingLevel.DEFAULT) {
            return if (ThinkingLevel.DEFAULT in options) ThinkingLevel.DEFAULT else options.first()
        }
        val lower = options.filter {
            it != ThinkingLevel.OFF && it != ThinkingLevel.DEFAULT && it.ordinal <= requested.ordinal
        }
        return lower.maxByOrNull { it.ordinal }
            ?: (if (ThinkingLevel.DEFAULT in options) ThinkingLevel.DEFAULT else options.first())
    }
}

private val LOW = ThinkingLevel.LOW
private val MEDIUM = ThinkingLevel.MEDIUM
private val HIGH = ThinkingLevel.HIGH
private val XHIGH = ThinkingLevel.XHIGH
private val MAX = ThinkingLevel.MAX

private val LOW_TO_MAX = listOf(LOW, MEDIUM, HIGH, XHIGH, MAX)
private val LOW_TO_XHIGH = listOf(LOW, MEDIUM, HIGH, XHIGH)

private fun capabilities(
    supported: List<ThinkingLevel>,
    canDisable: Boolean = false,
    mandatory: Boolean = false,
    maxBudgetTokens: Int? = null,
): ThinkingCapabilities = ThinkingCapabilities(
    supported = supported,
    canDisable = canDisable,
    mandatory = mandatory,
    maxBudgetTokens = maxBudgetTokens,
)

/** 可调档位但未收录的模型（含自定义服务商）：低 / 中 / 高，允许关闭。 */
private fun adjustableFallback(): ThinkingCapabilities = capabilities(listOf(LOW, MEDIUM, HIGH), canDisable = true)

/** 服务商品牌 key（ProviderBrand 的规范 key）→ 思考协议来源；未知品牌再按 baseUrl 主机名兜底。 */
fun resolveReasoningSource(brand: String?, baseUrl: String? = null): ReasoningSource {
    when (brand?.trim()?.uppercase()) {
        "OPENAI", "OPENAI_GENERIC", "OPENAI_RESPONSES", "OPENAI_RESPONSES_GENERIC", "OPENAI_CODEX", "OPENAI_LOCAL" ->
            return ReasoningSource.OPENAI
        "XAI" -> return ReasoningSource.XAI
        "ALIYUN" -> return ReasoningSource.BAILIAN
        "SILICONFLOW" -> return ReasoningSource.SILICONFLOW
        "DEEPSEEK" -> return ReasoningSource.DEEPSEEK
        "MOONSHOT" -> return ReasoningSource.MOONSHOT
        "MIMO" -> return ReasoningSource.MIMO
        "MINIMAX" -> return ReasoningSource.MINIMAX
        "OPENROUTER" -> return ReasoningSource.OPENROUTER
    }
    return sourceFromBaseUrl(baseUrl)
}

private fun sourceFromBaseUrl(baseUrl: String?): ReasoningSource {
    val host = runCatching { URI(baseUrl.orEmpty().trim()).host }.getOrNull().orEmpty().lowercase()
    return when {
        host == "api.openai.com" -> ReasoningSource.OPENAI
        host == "api.x.ai" || host == "cli-chat-proxy.grok.com" -> ReasoningSource.XAI
        host == "api.deepseek.com" -> ReasoningSource.DEEPSEEK
        host == "dashscope.aliyuncs.com" || host.endsWith(".maas.aliyuncs.com") -> ReasoningSource.BAILIAN
        host == "api.moonshot.cn" || host == "api.moonshot.ai" -> ReasoningSource.MOONSHOT
        host == "api.xiaomimimo.com" -> ReasoningSource.MIMO
        host.contains("minimax") -> ReasoningSource.MINIMAX
        host == "api.siliconflow.cn" || host.endsWith(".siliconflow.cn") -> ReasoningSource.SILICONFLOW
        host == "openrouter.ai" || host.endsWith(".openrouter.ai") -> ReasoningSource.OPENROUTER
        else -> ReasoningSource.CUSTOM
    }
}

/** 模型对应的思考能力；非推理模型返回 null（不发任何思考字段、界面隐藏滑条）。 */
fun thinkingCapabilities(model: Model): ThinkingCapabilities? {
    if (!model.reasoning) return null
    return thinkingCapabilities(resolveReasoningSource(model.brand, model.baseUrl), model.id)
}

/** 按来源 + 模型 id 解析可用档位：先查已收录型号，再按系列族兜底，再按模型 id 跨来源识别，最后落到可调回退。 */
fun thinkingCapabilities(source: ReasoningSource, modelId: String): ThinkingCapabilities {
    val model = modelId.trim().lowercase()
    return catalogCapabilities(source, model)
        ?: familyCapabilities(source, model)
        ?: modelIdCapabilities(model)
        ?: adjustableFallback()
}

private fun catalogCapabilities(source: ReasoningSource, model: String): ThinkingCapabilities? = when (source) {
    ReasoningSource.OPENAI -> when (model) {
        "gpt-6-astra" -> capabilities(LOW_TO_MAX, mandatory = true)
        "gpt-6.1-sol" -> capabilities(LOW_TO_MAX, mandatory = true)
        "gpt-6-sol", "gpt-6-luna" -> capabilities(LOW_TO_MAX, canDisable = true)
        "gpt-5.6", "gpt-5.6-sol", "gpt-5.6-terra", "gpt-5.6-luna" -> capabilities(LOW_TO_MAX, canDisable = true)
        "gpt-5.5" -> capabilities(LOW_TO_XHIGH, canDisable = true)
        else -> null
    }
    ReasoningSource.BAILIAN -> when {
        model.startsWith("qwen3.8-") -> capabilities(listOf(LOW, MEDIUM, XHIGH), canDisable = true)
        model.startsWith("qwen3.7-") -> capabilities(LOW_TO_MAX, canDisable = true, maxBudgetTokens = 262_144)
        model == "deepseek-v4.1-flash" -> capabilities(listOf(LOW, HIGH, MAX), canDisable = true)
        model == "kimi-k3" -> capabilities(listOf(LOW, HIGH, MAX), mandatory = true)
        model.startsWith("kimi-k2.7-code") -> capabilities(emptyList(), mandatory = true)
        model.startsWith("kimi-k2.6") -> capabilities(emptyList(), canDisable = true)
        else -> null
    }
    ReasoningSource.DEEPSEEK -> when {
        model == "deepseek-flash" -> capabilities(listOf(LOW, HIGH, MAX), canDisable = true)
        model.startsWith("deepseek-v4-flash") -> capabilities(listOf(LOW, HIGH, MAX), canDisable = true)
        model.startsWith("deepseek-v4-pro") -> capabilities(listOf(LOW, HIGH, MAX), canDisable = true)
        else -> null
    }
    ReasoningSource.MOONSHOT -> when {
        model.startsWith("kimi-k3") -> capabilities(listOf(LOW, HIGH, MAX), mandatory = true)
        model.startsWith("kimi-k2.7-code") -> capabilities(emptyList(), mandatory = true)
        model.startsWith("kimi-k2.6") || model.startsWith("kimi-k2.5") -> capabilities(emptyList(), canDisable = true)
        else -> null
    }
    ReasoningSource.MIMO -> when {
        model.startsWith("mimo-v2.5") || model.startsWith("mimo-v2.6") -> capabilities(emptyList(), canDisable = true)
        else -> null
    }
    ReasoningSource.MINIMAX -> capabilities(emptyList(), mandatory = true)
    else -> null
}

private fun familyCapabilities(source: ReasoningSource, model: String): ThinkingCapabilities? {
    if (source != ReasoningSource.BAILIAN) return null
    return when {
        "deepseek" in model -> capabilities(listOf(HIGH, MAX), canDisable = true)
        model.startsWith("kimi-k3") -> capabilities(listOf(MAX), mandatory = true)
        model.startsWith("kimi-k2.7-code") -> capabilities(emptyList(), mandatory = true)
        model.startsWith("kimi-k2.6") -> capabilities(emptyList(), canDisable = true)
        else -> null
    }
}

/**
 * 跨来源按模型 id 识别档位：自定义网关 / OpenRouter 等转发的往往是同一批模型，
 * 档位能力应跟模型走，而不是因为服务商未单独收录就退成通用三档（导致滑条档位与模型不匹配）。
 * 只匹配已收录的型号族；请求字段仍按 [ReasoningSource] 发送。
 */
private fun modelIdCapabilities(model: String): ThinkingCapabilities? = when {
    model == "gpt-6-astra" || model == "gpt-6.1-sol" -> capabilities(LOW_TO_MAX, mandatory = true)
    model == "gpt-6-sol" || model == "gpt-6-luna" || model.startsWith("gpt-5.6") -> capabilities(LOW_TO_MAX, canDisable = true)
    model == "gpt-5.5" -> capabilities(LOW_TO_XHIGH, canDisable = true)
    model.startsWith("qwen3.8-") -> capabilities(listOf(LOW, MEDIUM, XHIGH), canDisable = true)
    model.startsWith("qwen3.7-") -> capabilities(LOW_TO_MAX, canDisable = true, maxBudgetTokens = 262_144)
    model == "deepseek-v4.1-flash" || model == "deepseek-flash" || model.startsWith("deepseek-v4-flash") ->
        capabilities(listOf(LOW, HIGH, MAX), canDisable = true)
    model.startsWith("deepseek-v4-pro") -> capabilities(listOf(LOW, HIGH, MAX), canDisable = true)
    model.startsWith("kimi-k3") -> capabilities(listOf(LOW, HIGH, MAX), mandatory = true)
    model.startsWith("kimi-k2.7-code") -> capabilities(emptyList(), mandatory = true)
    model.startsWith("kimi-k2.6") || model.startsWith("kimi-k2.5") -> capabilities(emptyList(), canDisable = true)
    model.startsWith("mimo-v2.5") || model.startsWith("mimo-v2.6") -> capabilities(emptyList(), canDisable = true)
    else -> null
}

/**
 * 按服务商把思考档位写进 Chat Completions 请求体（在 `buildRequestBody` 的 builder 上直接 `put`）。
 *
 * 行为约定（对齐 UNL）：
 * - `level == null`：调用方没指定，保持旧行为不发任何思考字段；
 * - 非推理模型（能力为 null）：不发；
 * - 档位先按模型能力归一，避免向不支持该档的模型发送会被拒的值；
 * - DEFAULT：交给服务商默认（目前只有 kimi-k2.6 需要显式发 `thinking.enabled + keep: all`）；
 * - OFF：按服务商字段显式关闭（`none` / `thinking.disabled` / `enable_thinking: false`）。
 */
internal fun JsonObjectBuilder.applyReasoningFields(
    model: Model,
    level: ThinkingLevel?,
    maxTokens: Long? = null,
) {
    if (level == null) return
    val caps = thinkingCapabilities(model) ?: return
    val effort = caps.normalize(level)
    val source = resolveReasoningSource(model.brand, model.baseUrl)
    val modelId = model.id.trim().lowercase()
    if (effort == ThinkingLevel.DEFAULT) {
        applyProviderDefault(source, modelId)
        return
    }
    when (source) {
        ReasoningSource.BAILIAN -> applyBailian(modelId, effort, caps, maxTokens)
        ReasoningSource.SILICONFLOW -> applySiliconFlow(effort, caps, maxTokens)
        ReasoningSource.DEEPSEEK -> applyDeepSeek(effort)
        ReasoningSource.MOONSHOT -> applyMoonshot(modelId, effort)
        ReasoningSource.MIMO -> applyThinkingToggle(effort)
        ReasoningSource.MINIMAX -> Unit
        ReasoningSource.OPENROUTER -> applyOpenRouter(effort)
        ReasoningSource.OPENAI, ReasoningSource.XAI, ReasoningSource.CUSTOM -> applyNamedReasoningEffort(effort)
    }
}

private fun effortWire(level: ThinkingLevel): String = if (level == ThinkingLevel.OFF) "none" else level.wire

private fun JsonObjectBuilder.applyNamedReasoningEffort(effort: ThinkingLevel) {
    put("reasoning_effort", effortWire(effort))
}

private fun JsonObjectBuilder.applyOpenRouter(effort: ThinkingLevel) {
    put(
        "reasoning",
        buildJsonObject { put("effort", effortWire(effort)) },
    )
}

private fun JsonObjectBuilder.applyThinkingToggle(effort: ThinkingLevel, keepAll: Boolean = false) {
    val enabled = effort != ThinkingLevel.OFF
    put(
        "thinking",
        buildJsonObject {
            put("type", if (enabled) "enabled" else "disabled")
            if (enabled && keepAll) put("keep", "all")
        },
    )
}

private fun JsonObjectBuilder.applyProviderDefault(source: ReasoningSource, modelId: String) {
    if ((source == ReasoningSource.MOONSHOT || source == ReasoningSource.BAILIAN) && modelId.startsWith("kimi-k2.6")) {
        applyThinkingToggle(ThinkingLevel.DEFAULT, keepAll = true)
    }
}

private fun JsonObjectBuilder.applyBailian(
    modelId: String,
    effort: ThinkingLevel,
    caps: ThinkingCapabilities,
    maxTokens: Long?,
) {
    when {
        modelId.startsWith("qwen3.7-") -> applyQwenBudget(effort, caps, maxTokens)
        modelId.startsWith("qwen3.8-") -> applyNamedReasoningEffort(effort)
        "deepseek" in modelId || modelId.startsWith("kimi-k3") -> applyNamedReasoningEffort(effort)
        modelId.startsWith("kimi-k2.6") || modelId.startsWith("kimi-k2.5") ->
            applyThinkingToggle(effort, keepAll = modelId.startsWith("kimi-k2.6"))
        else -> applyNamedReasoningEffort(effort)
    }
}

/** 百炼 qwen3.7：`enable_thinking` + `thinking_budget`（OFF 只发 enable_thinking=false）。 */
private fun JsonObjectBuilder.applyQwenBudget(
    effort: ThinkingLevel,
    caps: ThinkingCapabilities,
    maxTokens: Long?,
) {
    if (effort == ThinkingLevel.OFF) {
        put("enable_thinking", false)
        return
    }
    val requestedBudget = when (effort) {
        LOW -> 4_096
        MEDIUM -> 16_384
        HIGH -> 32_768
        XHIGH -> 65_536
        MAX -> caps.maxBudgetTokens ?: 65_536
        else -> return
    }
    put("enable_thinking", true)
    put("thinking_budget", clampBudget(requestedBudget, maxTokens))
}

/** 硅基流动：`enable_thinking` + `thinking_budget`。 */
private fun JsonObjectBuilder.applySiliconFlow(
    effort: ThinkingLevel,
    caps: ThinkingCapabilities,
    maxTokens: Long?,
) {
    if (effort == ThinkingLevel.OFF) {
        put("enable_thinking", false)
        return
    }
    val budget = when (effort) {
        ThinkingLevel.MINIMAL -> 128
        LOW -> 1_024
        MEDIUM -> 4_096
        HIGH -> 8_192
        XHIGH -> 16_384
        MAX -> 32_768
        else -> return
    }.coerceAtMost(caps.maxBudgetTokens ?: 32_768)
    if (caps.canDisable) put("enable_thinking", true)
    put("thinking_budget", clampBudget(budget, maxTokens))
}

/** 思考预算不能顶满整个输出上限：给最终回答预留 max(2048, 上限/8) 的 token。 */
private fun clampBudget(requested: Int, maxTokens: Long?): Int {
    if (maxTokens == null || maxTokens <= 0) return requested
    val reserve = maxOf(2_048L, maxTokens / 8)
    val limit = (maxTokens - reserve).coerceAtLeast(1L)
    if (limit > Int.MAX_VALUE) return requested
    return requested.coerceAtMost(limit.toInt())
}

private fun JsonObjectBuilder.applyDeepSeek(effort: ThinkingLevel) {
    applyThinkingToggle(effort)
    if (effort == ThinkingLevel.OFF) return
    val providerEffort = when (effort) {
        LOW -> "low"
        MEDIUM, HIGH -> "high"
        XHIGH, MAX -> "max"
        else -> return
    }
    put("reasoning_effort", providerEffort)
}

private fun JsonObjectBuilder.applyMoonshot(modelId: String, effort: ThinkingLevel) {
    when {
        modelId.startsWith("kimi-k3") -> applyNamedReasoningEffort(effort)
        modelId.startsWith("kimi-k2.7-code") -> Unit
        modelId.startsWith("kimi-k2.6") || modelId.startsWith("kimi-k2.5") ->
            applyThinkingToggle(effort, keepAll = modelId.startsWith("kimi-k2.6"))
        else -> applyNamedReasoningEffort(effort)
    }
}