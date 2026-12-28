// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderPricingTest {

    private fun provider(id: String = "p", name: String, baseUrl: String, brand: String = "") =
        ProviderProfile(id = id, name = name, baseUrl = baseUrl, brand = brand)

    @Test
    fun officialVendorUsesOwnPricingPage() {
        val deepseek = provider(name = "DeepSeek 官方", baseUrl = "https://api.deepseek.com/v1")
        val guide = ProviderPricing.guide(deepseek, "deepseek-chat")
        assertEquals(ProviderPricing.Relation.VENDOR, guide.relation)
        assertEquals("DEEPSEEK", guide.providerBrand)
        assertEquals("https://api-docs.deepseek.com/zh-cn/quick_start/pricing", guide.providerPricingUrl)
        assertEquals("https://api-docs.deepseek.com/zh-cn/quick_start/pricing", guide.modelVendorUrl)
    }

    @Test
    fun openRouterLinksToTheModelPage() {
        val router = provider(name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1")
        val guide = ProviderPricing.guide(router, "deepseek/deepseek-chat")
        assertEquals(ProviderPricing.Relation.PLATFORM, guide.relation)
        assertEquals("OPENROUTER", guide.providerBrand)
        assertEquals("https://openrouter.ai/deepseek/deepseek-chat", guide.providerPricingUrl)
        assertEquals("https://api-docs.deepseek.com/zh-cn/quick_start/pricing", guide.modelVendorUrl)
    }

    @Test
    fun siliconFlowIsPlatformWithOwnPricingPage() {
        val sf = provider(name = "硅基流动", baseUrl = "https://api.siliconflow.cn/v1")
        val guide = ProviderPricing.guide(sf, "Qwen/Qwen3-8B")
        assertEquals(ProviderPricing.Relation.PLATFORM, guide.relation)
        assertEquals("https://www.siliconflow.cn/pricing", guide.providerPricingUrl)
        assertEquals("ALIYUN", guide.modelVendor)
    }

    @Test
    fun unknownRelayFallsBackToModelVendorPage() {
        val relay = provider(name = "MyRelay", baseUrl = "https://relay.example.com/v1")
        val guide = ProviderPricing.guide(relay, "claude-sonnet-4-5")
        assertEquals(ProviderPricing.Relation.UNKNOWN, guide.relation)
        assertNull(guide.providerBrand)
        assertNull(guide.providerPricingUrl)
        assertEquals("ANTHROPIC", guide.modelVendor)
        assertEquals("https://docs.anthropic.com/en/docs/about-claude/pricing", guide.modelVendorUrl)
        val text = ProviderPricing.describe(relay, "claude-sonnet-4-5")
        assertTrue(text.contains("参考原厂定价页"))
        assertTrue(text.contains("docs.anthropic.com"))
    }

    @Test
    fun unknownRelayWithUnknownModelAsksForSearch() {
        val relay = provider(name = "某中转站", baseUrl = "https://relay.example.com/v1")
        val guide = ProviderPricing.guide(relay, "foo-1")
        assertNull(guide.providerPricingUrl)
        assertNull(guide.modelVendorUrl)
        val text = ProviderPricing.describe(relay, "foo-1")
        assertTrue(text.contains("联网搜索"))
        assertTrue(text.contains("未识别"))
    }

    @Test
    fun relayNamedLikeVendorIsNotTreatedAsOfficial() {
        // 名称里带 claude，但地址是第三方中转：不应被标成官方直连，也没有该站定价页，只给原厂参考页。
        val relay = provider(name = "Claude 镜像站", baseUrl = "https://mirror.example.com/v1")
        val guide = ProviderPricing.guide(relay, "claude-sonnet-4-5")
        assertEquals(ProviderPricing.Relation.UNKNOWN, guide.relation)
        assertNull(guide.providerPricingUrl)
        assertEquals("ANTHROPIC", guide.modelVendor)
        assertEquals("https://docs.anthropic.com/en/docs/about-claude/pricing", guide.modelVendorUrl)
    }

    @Test
    fun explicitBrandIsTrustedEvenWithProxyUrl() {
        val p = provider(name = "我的 OpenAI", baseUrl = "https://proxy.example.com/v1", brand = "OPENAI")
        val guide = ProviderPricing.guide(p, "gpt-5")
        assertEquals(ProviderPricing.Relation.VENDOR, guide.relation)
        assertEquals("https://platform.openai.com/docs/pricing", guide.providerPricingUrl)
    }

    @Test
    fun savedBrandWinsOverBaseUrl() {
        val p = provider(name = "自定义名称", baseUrl = "https://example.com/v1", brand = "ZHIPU")
        val guide = ProviderPricing.guide(p, "glm-4.6")
        assertEquals("ZHIPU", guide.providerBrand)
        assertEquals(ProviderPricing.Relation.VENDOR, guide.relation)
        assertEquals("https://docs.bigmodel.cn/cn/guide/start/pricing", guide.providerPricingUrl)
    }
}