// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import java.util.Locale
import kotlin.math.abs

/**
 * 模型价格与费用计算（纯函数，便于单测）。
 *
 * 口径（与用量页、聊天框上下文面板、工具输出共用）：
 * - 单价一律是「每百万 tokens」，币种按模型保存（[ModelPrice.currency]），不改写已存的价格；
 * - 展示时按 [DisplayCurrency] 的展示币种换算：USD ↔ CNY 用 [convert]（只影响展示，见 [convertTotals]）；
 * - `input` 是总输入，**含**缓存命中与缓存写入两个子集：非缓存输入 = `input - cacheRead - cacheWrite`（下限 0），按输入价计；
 *   （与 Provider 解析层和聊天框「新输入」的算法统一，之前这里只扣 cacheRead、UI 扣两个，口径相反）
 * - 缓存命中按缓存读价、缓存写入按缓存写价；这两个价没填时回退输入价；
 * - 输出按输出价。
 */

/** 价格来源标记。 */
object PriceSources {
    const val MANUAL = "manual"
    const val API = "api"
    const val AI = "ai"
    const val CATALOG = "catalog"

    fun label(source: String): String = when (source) {
        MANUAL -> "手填"
        API -> "接口"
        AI -> "AI 查价"
        CATALOG -> "公共目录"
        else -> "未定价"
    }
}

/** 一个模型的价格快照（每百万 tokens）。 */
data class ModelPrice(
    val input: Double = 0.0,
    val output: Double = 0.0,
    val cacheRead: Double = 0.0,
    val cacheWrite: Double = 0.0,
    val currency: String = ModelPricing.DEFAULT_CURRENCY,
    val source: String = "",
) {
    /** 只要填了输入价或输出价就算已定价（缓存价可回退）。 */
    val isPriced: Boolean get() = input > 0.0 || output > 0.0

    val effectiveCacheRead: Double get() = if (cacheRead > 0.0) cacheRead else input
    val effectiveCacheWrite: Double get() = if (cacheWrite > 0.0) cacheWrite else input
}

/** 费用计算用到的最小 token 口径（用量页按模型行、上下文面板按模型行共用）。 */
data class TokenUsage(
    val input: Long = 0L,
    val output: Long = 0L,
    val cacheRead: Long = 0L,
    val cacheWrite: Long = 0L,
) {
    val total: Long get() = input + output
}

object ModelPricing {
    const val DEFAULT_CURRENCY = "USD"

    /** 小于该值的原始数字按「每 token」解析（0.00005 / token = $50 / 百万）。 */
    private const val PER_TOKEN_THRESHOLD = 0.00005

    private const val MILLION = 1_000_000.0

    /** 用量流水里的非模型行（子 Agent / 工具消耗由流水的固定命名识别，历史数据没有记录它们用的模型）：没有独立单价，不参与定价提醒。 */
    fun isLedgerPseudoModel(model: String): Boolean {
        val name = model.trim()
        return name == "子 Agent" || name.startsWith("工具 ")
    }

    /** 一次调用的费用；价格未定价时返回 null（调用方据此显示「未定价」）。 */
    fun cost(usage: TokenUsage, price: ModelPrice?): Double? {
        if (price == null || !price.isPriced) return null
        val cacheRead = usage.cacheRead.coerceAtLeast(0L)
        val cacheWrite = usage.cacheWrite.coerceAtLeast(0L)
        val fresh = (usage.input - cacheRead - cacheWrite).coerceAtLeast(0L)
        val total = fresh / MILLION * price.input +
            cacheRead / MILLION * price.effectiveCacheRead +
            cacheWrite / MILLION * price.effectiveCacheWrite +
            usage.output.coerceAtLeast(0L) / MILLION * price.output
        return if (total.isFinite()) total else null
    }

    /** 费用展示支持换算的币种（展示币种与模型价格币种都在这个范围内才换算）。 */
    val SUPPORTED_CURRENCIES: List<String> = listOf("CNY", "USD")

    /** 单价摘要，如「输入 $3/M · 输出 $15/M」；未填的项不显示。传 [displayCurrency] 时把单价换算到展示币种。 */
    fun unitSummary(price: ModelPrice?, displayCurrency: String? = null, usdToCny: Double = 1.0): String {
        if (price == null || !price.isPriced) return "未定价"
        val target = displayCurrency?.let { normalizeCurrency(it) }?.takeIf { it.isNotEmpty() }
        val source = normalizeCurrency(price.currency)
        val converted = target != null && target != source &&
            target in SUPPORTED_CURRENCIES && source in SUPPORTED_CURRENCIES
        val symbol = currencySymbol(if (converted) target!! else price.currency)
        fun unit(value: Double): String =
            if (converted) trimConvertedUnit(convert(value, price.currency, target!!, usdToCny)) else trimNumber(value)
        val parts = buildList {
            if (price.input > 0.0) add("输入 $symbol${unit(price.input)}/M")
            if (price.output > 0.0) add("输出 $symbol${unit(price.output)}/M")
            if (price.cacheRead > 0.0) add("缓存读 $symbol${unit(price.cacheRead)}/M")
            if (price.cacheWrite > 0.0) add("缓存写 $symbol${unit(price.cacheWrite)}/M")
        }
        return parts.joinToString(" · ")
    }

    /** 规范化币种代码：CNY / RMB / ¥ → CNY，USD / $ → USD；其余原样大写。 */
    fun normalizeCurrency(currency: String): String = when (currency.trim().uppercase()) {
        "CNY", "RMB", "¥" -> "CNY"
        "USD", "$" -> "USD"
        else -> currency.trim().uppercase()
    }

    /**
     * 金额换算：USD ↔ CNY 用汇率 [usdToCny]（1 USD 折合多少 CNY）。
     * 同币种原样返回；不支持的币种或无效汇率不换算（原样返回），避免展示层悄悄算错。
     */
    fun convert(amount: Double, from: String, to: String, usdToCny: Double): Double {
        val source = normalizeCurrency(from)
        val target = normalizeCurrency(to)
        if (source == target) return amount
        if (!usdToCny.isFinite() || usdToCny <= 0.0) return amount
        return when {
            source == "USD" && target == "CNY" -> amount * usdToCny
            source == "CNY" && target == "USD" -> amount / usdToCny
            else -> amount
        }
    }

    /** 把按币种分组的金额换算并合并成 [to] 币种的一个总数；没有金额时返回 null。 */
    fun convertTotals(byCurrency: Map<String, Double>, to: String, usdToCny: Double): Double? {
        if (byCurrency.isEmpty()) return null
        return byCurrency.entries.sumOf { (currency, amount) -> convert(amount, currency, to, usdToCny) }
    }

    /** 按币种分组的金额里是否有币种与展示币种 [to] 不同（需要换算说明时用）。 */
    fun needsConversion(byCurrency: Map<String, Double>, to: String): Boolean {
        val target = normalizeCurrency(to)
        return byCurrency.keys.any { normalizeCurrency(it) != target }
    }

    /** 换算后的单价：最多留 2 位小数（如 3 × 6.71 = 20.13），很小的值多留几位避免显示成 0。 */
    private fun trimConvertedUnit(value: Double): String {
        if (value <= 0.0) return "0"
        val text = when {
            value >= 1.0 -> String.format(Locale.US, "%.2f", value)
            value >= 0.01 -> String.format(Locale.US, "%.3f", value)
            else -> String.format(Locale.US, "%.4f", value)
        }
        return text.trimEnd('0').trimEnd('.').ifEmpty { "0" }
    }

    fun currencySymbol(currency: String): String = when (currency.uppercase()) {
        "CNY", "RMB", "¥" -> "¥"
        "USD", "$" -> "$"
        else -> "${currency.uppercase()} "
    }

    /** 费用文案：金额越大小数位越少；极小值给出下界提示，避免显示成 0。 */
    fun formatCost(amount: Double, currency: String = DEFAULT_CURRENCY): String {
        val symbol = currencySymbol(currency)
        val value = abs(amount)
        val text = when {
            value <= 0.0 -> "0"
            value < 0.0001 -> "<0.0001"
            value < 0.01 -> String.format(Locale.US, "%.4f", value)
            value < 1.0 -> String.format(Locale.US, "%.3f", value)
            value < 100.0 -> String.format(Locale.US, "%.2f", value)
            else -> String.format(Locale.US, "%.0f", value)
        }
        return if (amount < 0.0) "-$symbol$text" else "$symbol$text"
    }

    /**
     * 把接口或用户填写的价格解析成「每百万 tokens」。
     * [perToken] 为 true 时按每 token 解析（OpenRouter 的 `pricing.*`）；否则按每百万解析，
     * 但数值小到不可能是每百万单价时（<= [PER_TOKEN_THRESHOLD]）自动按每 token 处理。
     */
    fun parsePricePerMillion(raw: String?, perToken: Boolean = false): Double? {
        val text = raw?.trim()
            ?.removePrefix("$")
            ?.removePrefix("¥")
            ?.replace(",", "")
            ?.trim()
            ?: return null
        if (text.isEmpty()) return null
        val value = text.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value <= 0.0) return null
        return if (perToken || value <= PER_TOKEN_THRESHOLD) value * MILLION else value
    }

    /** 从用户输入里解析价格（模型编辑页）：接受 "3"、"3.5"、"$3"、"0.000003"(每 token)。 */
    fun parseUserPrice(raw: String): Double? = parsePricePerMillion(raw, perToken = false)

    /** 展示单价时去掉多余小数：3.0 → "3"，3.5 → "3.5"，0.15 → "0.15"。 */
    fun trimNumber(value: Double): String {
        if (value <= 0.0) return "0"
        val text = if (value >= 100.0) {
            String.format(Locale.US, "%.0f", value)
        } else {
            String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
        }
        return text.ifEmpty { "0" }
    }

    /** 在所有服务商里按模型 id 找价格：先精确匹配（忽略大小写与首尾空白），再退到包含匹配。 */
    fun priceFor(providers: List<ProviderProfile>, modelId: String): ModelPrice? {
        val id = modelId.trim()
        if (id.isEmpty()) return null
        val all = providers.flatMap { it.models }
        val exact = all.filter { it.modelId.trim().equals(id, ignoreCase = true) }
        val candidates = exact.ifEmpty {
            all.filter {
                it.modelId.contains(id, ignoreCase = true) || id.contains(it.modelId, ignoreCase = true)
            }
        }
        if (candidates.isEmpty()) return null
        val priced = candidates.firstOrNull { it.price.isPriced }
        return (priced ?: candidates.first()).price
    }

    fun priceFor(settings: VaporSettings, modelId: String): ModelPrice? =
        priceFor(settings.providers, modelId)
}
