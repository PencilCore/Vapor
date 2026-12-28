// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPricingTest {

    private fun provider(id: String, vararg models: ProviderModel) = ProviderProfile(
        id = id,
        name = id,
        baseUrl = "https://example.invalid/v1",
        models = models.toList(),
    )

    private val usd = ModelPrice(input = 3.0, output = 15.0, cacheRead = 0.3, cacheWrite = 3.75, currency = "USD")
    private val cny = ModelPrice(input = 2.0, output = 8.0, currency = "CNY")

    @Test
    fun costCountsFreshInputCacheAndOutputSeparately() {
        // 总输入 100 万（含缓存命中 50 万、缓存写入 10 万）→ 非缓存 40 万按输入价、50 万按缓存读价、10 万按缓存写价；输出 100 万。
        val usage = TokenUsage(input = 1_000_000, output = 1_000_000, cacheRead = 500_000, cacheWrite = 100_000)
        val cost = ModelPricing.cost(usage, usd)!!
        // 0.4*3 + 0.5*0.3 + 0.1*3.75 + 1*15 = 1.2 + 0.15 + 0.375 + 15
        assertEquals(16.725, cost, 1e-9)
    }

    @Test
    fun costFallsBackToInputPriceWhenCachePricesAreMissing() {
        val price = ModelPrice(input = 2.0, output = 4.0)
        val usage = TokenUsage(input = 1_000_000, output = 0, cacheRead = 400_000, cacheWrite = 100_000)
        // 非缓存 0.5M*2 + 缓存读 0.4M*2 + 缓存写 0.1M*2 = 2.0
        assertEquals(2.0, ModelPricing.cost(usage, price)!!, 1e-9)
    }

    @Test
    fun costTreatsCacheReadLargerThanInputAsZeroFreshInput() {
        val usage = TokenUsage(input = 100_000, output = 0, cacheRead = 500_000)
        // 非缓存输入下限 0；缓存读 0.5M * 0.3 = 0.15
        assertEquals(0.15, ModelPricing.cost(usage, usd)!!, 1e-9)
    }

    @Test
    fun unpricedModelsHaveNoCost() {
        assertNull(ModelPricing.cost(TokenUsage(input = 1_000, output = 1_000), null))
        assertNull(ModelPricing.cost(TokenUsage(input = 1_000, output = 1_000), ModelPrice()))
        assertFalse(ModelPrice().isPriced)
        assertFalse(ModelPrice(input = 0.0, output = 0.0, cacheRead = 1.0).isPriced)
        assertTrue(ModelPrice(input = 1.0).isPriced)
        assertTrue(ModelPrice(output = 1.0).isPriced)
    }

    @Test
    fun parsesPerMillionAndPerTokenPrices() {
        assertEquals(3.0, ModelPricing.parsePricePerMillion("3")!!, 1e-9)
        assertEquals(3.5, ModelPricing.parsePricePerMillion("$3.5")!!, 1e-9)
        assertEquals(2.0, ModelPricing.parsePricePerMillion("¥2")!!, 1e-9)
        assertEquals(3000.0, ModelPricing.parsePricePerMillion("3,000")!!, 1e-9)
        // 小到不可能是每百万单价 → 按每 token 解析（0.000003 / token = $3 / 百万）
        assertEquals(3.0, ModelPricing.parsePricePerMillion("0.000003")!!, 1e-9)
        // 明确按每 token：0.0000025 * 1e6 = 2.5
        assertEquals(2.5, ModelPricing.parsePricePerMillion("0.0000025", perToken = true)!!, 1e-9)
        assertEquals(3_000_000.0, ModelPricing.parsePricePerMillion("3", perToken = true)!!, 1e-9)

        assertNull(ModelPricing.parsePricePerMillion(null))
        assertNull(ModelPricing.parsePricePerMillion(""))
        assertNull(ModelPricing.parsePricePerMillion("  "))
        assertNull(ModelPricing.parsePricePerMillion("abc"))
        assertNull(ModelPricing.parsePricePerMillion("0"))
        assertNull(ModelPricing.parsePricePerMillion("-1"))
    }

    @Test
    fun parseUserPriceAcceptsWhatPeopleTypeInTheEditDialog() {
        assertEquals(3.0, ModelPricing.parseUserPrice("3")!!, 1e-9)
        assertEquals(15.0, ModelPricing.parseUserPrice(" 15 ")!!, 1e-9)
        assertEquals(0.25, ModelPricing.parseUserPrice("0.25")!!, 1e-9)
        assertEquals(3.0, ModelPricing.parseUserPrice("0.000003")!!, 1e-9)
        assertNull(ModelPricing.parseUserPrice(""))
    }

    @Test
    fun unitSummaryListsOnlyFilledPrices() {
        assertEquals(
            "输入 $3/M · 输出 $15/M · 缓存读 $0.3/M · 缓存写 $3.75/M",
            ModelPricing.unitSummary(usd),
        )
        assertEquals("输入 ¥2/M · 输出 ¥8/M", ModelPricing.unitSummary(cny))
        assertEquals("未定价", ModelPricing.unitSummary(null))
        assertEquals("未定价", ModelPricing.unitSummary(ModelPrice()))
    }

    @Test
    fun formatCostScalesDecimalsAndShowsCurrency() {
        assertEquals("$0", ModelPricing.formatCost(0.0))
        assertEquals("$<0.0001", ModelPricing.formatCost(0.00001))
        assertEquals("$0.0050", ModelPricing.formatCost(0.005))
        assertEquals("$0.500", ModelPricing.formatCost(0.5))
        assertEquals("$12.30", ModelPricing.formatCost(12.3))
        assertEquals("$123", ModelPricing.formatCost(123.4))
        assertEquals("¥12.30", ModelPricing.formatCost(12.3, "CNY"))
        assertEquals("-$1.50", ModelPricing.formatCost(-1.5))
    }

    @Test
    fun trimNumberDropsTrailingZeros() {
        assertEquals("3", ModelPricing.trimNumber(3.0))
        assertEquals("3.5", ModelPricing.trimNumber(3.5))
        assertEquals("0.15", ModelPricing.trimNumber(0.15))
        assertEquals("0", ModelPricing.trimNumber(0.0))
        assertEquals("123456", ModelPricing.trimNumber(123456.0))
    }

    @Test
    fun priceForPrefersExactMatchThenPricedMatchThenContains() {
        val providers = listOf(
            provider(
                "p1",
                ProviderModel(modelId = "deepseek-v3", inputPrice = 3.0, outputPrice = 15.0, priceCurrency = "USD", priceSource = PriceSources.MANUAL),
                ProviderModel(modelId = "deepseek-v3-cn", inputPrice = 2.0, outputPrice = 6.0, priceCurrency = "CNY"),
                ProviderModel(modelId = "GLM-4.6"),
                ProviderModel(modelId = "glm-4.6-air", inputPrice = 1.0, outputPrice = 2.0),
            ),
        )

        // 精确匹配（忽略大小写与首尾空白）
        val deepseek = ModelPricing.priceFor(providers, " deepseek-v3 ")!!
        assertEquals(3.0, deepseek.input, 1e-9)
        assertEquals("USD", deepseek.currency)
        assertEquals(PriceSources.MANUAL, deepseek.source)

        // 精确匹配到了但没定价：不退回别的模型，返回未定价快照
        val glm = ModelPricing.priceFor(providers, "glm-4.6")!!
        assertFalse(glm.isPriced)

        // 没有精确匹配：退到包含匹配（"deepseek-v3-special" 含 "deepseek-v3"），取到已定价的单价
        val variant = ModelPricing.priceFor(providers, "deepseek-v3-special")!!
        assertEquals(3.0, variant.input, 1e-9)
        assertEquals("USD", variant.currency)

        // 包含匹配到的模型没定价：返回未定价快照而不是 null
        val unpricedVariant = ModelPricing.priceFor(providers, "glm-4.6-flash")!!
        assertFalse(unpricedVariant.isPriced)

        assertNull(ModelPricing.priceFor(providers, ""))
        assertNull(ModelPricing.priceFor(providers, "qwen-max"))
    }

    @Test
    fun providerModelExposesPriceSnapshot() {
        val model = ProviderModel(
            modelId = "m",
            inputPrice = 3.0,
            outputPrice = 15.0,
            cacheReadPrice = 0.3,
            cacheWritePrice = 3.75,
            priceCurrency = "CNY",
            priceSource = PriceSources.API,
        )
        val price = model.price
        assertEquals(3.0, price.input, 1e-9)
        assertEquals(15.0, price.output, 1e-9)
        assertEquals(0.3, price.cacheRead, 1e-9)
        assertEquals(3.75, price.cacheWrite, 1e-9)
        assertEquals("CNY", price.currency)
        assertEquals(PriceSources.API, price.source)
        assertTrue(price.isPriced)
    }
}