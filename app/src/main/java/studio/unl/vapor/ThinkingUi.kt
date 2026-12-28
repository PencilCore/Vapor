// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.provider.openai.ThinkingCapabilities
import com.pencilcore.vapor.provider.openai.resolveReasoningSource
import com.pencilcore.vapor.provider.openai.thinkingCapabilities

/**
 * 当前激活模型对应的思考档位能力（与请求层共用同一套能力目录，保证「界面能选的」=「请求真正支持的」）。
 * 非推理模型（能力里勾掉了「推理」）返回 null → 界面隐藏思考强度滑条。
 */
internal fun thinkingCapabilitiesFor(provider: ProviderProfile?, model: ProviderModel?): ThinkingCapabilities? {
    if (model == null || !model.supportsReasoning) return null
    val brand = ProviderBrand.resolveKey(
        brand = provider?.brand,
        providerName = provider?.name,
        baseUrl = provider?.baseUrl,
        modelId = model.modelId,
    )
    return thinkingCapabilities(resolveReasoningSource(brand, provider?.baseUrl), model.modelId)
}

/** 界面显示 / 实际生效的档位：与请求层共用 [effectiveThinkingLevelFor]。 */
internal fun effectiveEffortLevel(settings: VaporSettings): ThinkingLevel = effectiveThinkingLevelFor(settings)

/**
 * 实际生效的思考档位（界面胶囊、模型面板与请求层共用同一份计算，避免显示和真实请求不一致）：
 * 1) 非推理模型没有思考能力，实际生效恒为 OFF（否则胶囊 / 状态会继续显示上一个模型的档位，与当前模型不匹配）；
 * 2) 取用户设置并按模型能力归一；
 * 3) 加速模式开启且「加速时降低思考」为真时，把高于 low 的档位压到 low。
 *    推理 token 占输出 token 的大头（约 2/3），这是真正能省掉大块等待的地方；OFF / minimal / low 原样保留。
 */
internal fun effectiveThinkingLevelFor(settings: VaporSettings): ThinkingLevel {
    val requested = ThinkingLevel.fromWire(settings.thinkingLevel) ?: ThinkingLevel.OFF
    val effective = if (settings.speedMode && settings.speedLowThinking) capThinkingForSpeed(requested) else requested
    val model = settings.activeModel
    val caps = thinkingCapabilitiesFor(settings.activeProvider, model)
    if (caps == null) return if (model != null) ThinkingLevel.OFF else effective
    return caps.normalize(effective)
}

/** 加速模式的思考上限：default / medium / high / xhigh / max 统一压到 low。 */
internal fun capThinkingForSpeed(level: ThinkingLevel): ThinkingLevel = when (level) {
    ThinkingLevel.OFF, ThinkingLevel.MINIMAL, ThinkingLevel.LOW -> level
    else -> ThinkingLevel.LOW
}

/** 当前模型在滑条上可选的档位，按强度升序；非推理模型返回空列表。 */
internal fun effortOptionsFor(provider: ProviderProfile?, model: ProviderModel?): List<EffortOption> =
    thinkingCapabilitiesFor(provider, model)
        ?.selectable
        ?.mapNotNull { level -> EffortOption.entries.firstOrNull { it.level == level } }
        .orEmpty()