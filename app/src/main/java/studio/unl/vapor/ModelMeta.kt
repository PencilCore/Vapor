// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlin.math.abs
import kotlin.math.roundToInt

/** 模型能力标签：模型编辑里勾选，模型选择器里展示并用于筛选（标签化展示与筛选）。 */
object ModelCapabilities {
    const val REASONING = "reasoning"
    const val VISION = "vision"
    const val TOOLS = "tools"
    const val WEB = "web"

    data class Option(val id: String, val label: String)

    val options: List<Option> = listOf(
        Option(REASONING, "推理"),
        Option(VISION, "视觉"),
        Option(TOOLS, "工具"),
        Option(WEB, "联网"),
    )

    fun label(id: String): String = options.firstOrNull { it.id == id }?.label ?: id

    /** 把外部数据（接口返回 / 手写）的能力值规整成已知 id；认不出的丢弃。 */
    fun normalize(raw: Collection<String>): List<String> {
        val result = mutableListOf<String>()
        for (value in raw) {
            val text = value.trim()
            if (text.isEmpty()) continue
            val lower = text.lowercase().replace('-', '_')
            val matched = options.firstOrNull {
                it.id == lower ||
                    it.label == text ||
                    (it.id == REASONING && (lower == "thinking" || lower == "reason")) ||
                    (it.id == VISION && (lower == "image" || lower == "multimodal" || lower == "vision_language")) ||
                    (it.id == TOOLS && (lower == "tool" || lower == "tool_call" || lower == "tool_use" || lower == "function_call" || lower == "function_calling")) ||
                    (it.id == WEB && (lower == "web_search" || lower == "search"))
            }?.id
            if (matched != null && matched !in result) result.add(matched)
        }
        return result
    }
}

/**
 * 模型元数据：上下文长度、最大输出的格式化与常见模型族的预填值。
 * 预填只用于接口没有返回 / 用户没填时的省事默认，具体数值以模型编辑里填写的为准。
 */
object ModelDefaults {
    private val contextRules: List<Pair<String, Int>> = listOf(
        "gpt-3.5" to 16_384,
        "gpt-4.1" to 1_000_000,
        "gpt-4o" to 128_000,
        "gpt-4-turbo" to 128_000,
        "gpt-4.5" to 128_000,
        "gpt-5" to 400_000,
        "o1-" to 200_000,
        "o3" to 200_000,
        "o4-" to 200_000,
        "claude" to 200_000,
        "gemini-1.5-pro" to 2_000_000,
        "gemini" to 1_048_576,
        "deepseek" to 128_000,
        "kimi" to 256_000,
        "moonshot" to 128_000,
        "glm" to 128_000,
        "qwen" to 128_000,
        "doubao" to 256_000,
        "llama" to 128_000,
    )

    private val outputRules: List<Pair<String, Int>> = listOf(
        "gpt-4o" to 16_384,
        "gpt-4.1" to 32_768,
        "gpt-5" to 128_000,
        "claude" to 64_000,
        "gemini" to 65_536,
        "deepseek" to 8_192,
        "qwen" to 16_384,
        "glm" to 16_384,
    )

    fun guessContextLength(modelId: String): Int = lookup(contextRules, modelId)

    fun guessMaxOutputTokens(modelId: String): Int = lookup(outputRules, modelId)

    private fun lookup(rules: List<Pair<String, Int>>, modelId: String): Int {
        val id = modelId.lowercase()
        return rules.firstOrNull { id.contains(it.first) }?.second ?: 0
    }

    /** 128000 → "128K"，1048576 → "1M"，200000 → "200K"，0 → ""。 */
    fun formatCompact(tokens: Int): String {
        if (tokens <= 0) return ""
        if (tokens < 1_000) return tokens.toString()
        if (tokens >= 1_000_000) {
            val millions = tokens / 1_000_000.0
            return "${trimDecimal(millions)}M"
        }
        val thousands = tokens / 1_000.0
        return "${trimDecimal(thousands)}K"
    }

    private fun trimDecimal(value: Double): String {
        val rounded = (value * 100.0).roundToInt() / 100.0
        return if (abs(rounded - rounded.toInt()) < 0.005) rounded.toInt().toString() else rounded.toString()
    }

    /** 从用户输入的 "128K" / "1M" / "128000" 里解析 tokens；非法或空返回 0。 */
    fun parseTokenCount(input: String): Int {
        val text = input.trim().lowercase()
        if (text.isEmpty()) return 0
        val multiplier = when {
            text.endsWith("k") -> 1_000.0
            text.endsWith("m") -> 1_000_000.0
            else -> 1.0
        }
        val number = text.trimEnd('k', 'm').trim().toDoubleOrNull() ?: return 0
        if (number <= 0) return 0
        return (number * multiplier).roundToInt().coerceAtLeast(0)
    }
}

/** 生效的上下文长度：优先用模型上保存的值（接口返回或用户编辑），为空时按模型名预填猜测；仍未知为 0。 */
fun effectiveContextLength(model: ProviderModel?): Int {
    if (model == null) return 0
    return if (model.contextLength > 0) model.contextLength else ModelDefaults.guessContextLength(model.modelId)
}

/** 生效的最大输出 tokens：0 表示不限制。 */
fun effectiveMaxOutputTokens(model: ProviderModel?): Int {
    if (model == null) return 0
    return if (model.maxOutputTokens > 0) model.maxOutputTokens else ModelDefaults.guessMaxOutputTokens(model.modelId)
}