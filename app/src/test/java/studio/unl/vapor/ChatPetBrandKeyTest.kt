// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatPetBrandKeyTest {
    private fun provider(brand: String = "", name: String = "自定义", baseUrl: String = "https://example.com/v1") =
        ProviderProfile(id = "p", name = name, baseUrl = baseUrl, brand = brand)

    private fun model(id: String) = ProviderModel(modelId = id)

    @Test
    fun deepSeekModelGetsWhaleBrandKeyEvenViaGateway() {
        // 聚合网关下的 deepseek 模型：按模型本身认出 DeepSeek → 戴鲸鱼，而不是网关图标。
        val gateway = provider(name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1")
        assertEquals("DEEPSEEK", vaporPetBrandKey(gateway, model("deepseek/deepseek-chat")))
        assertEquals("DEEPSEEK", vaporPetBrandKey(provider(brand = "DEEPSEEK"), model("deepseek-reasoner")))
        assertEquals("DEEPSEEK", vaporPetBrandKey(provider(name = "深度求索", baseUrl = "https://api.deepseek.com/v1"), model("custom-name")))
    }

    @Test
    fun otherModelsFallBackToTheirBrandOrProvider() {
        assertEquals("OPENAI", vaporPetBrandKey(provider(brand = "OPENAI"), model("gpt-4o")))
        assertEquals("ANTHROPIC", vaporPetBrandKey(provider(brand = "ANTHROPIC"), model("claude-sonnet-4")))
        assertEquals("ALIYUN", vaporPetBrandKey(provider(name = "阿里云百炼"), model("qwen-max")))
        // 模型名看不出品牌时回退到服务商品牌。
        assertEquals("DEEPSEEK", vaporPetBrandKey(provider(brand = "DEEPSEEK"), model("my-private-finetune")))
    }

    @Test
    fun noProviderOrUnknownModelWearsNoPet() {
        assertNull(vaporPetBrandKey(null, null))
        assertNull(vaporPetBrandKey(null, model("deepseek-chat")))
        assertNull(vaporPetBrandKey(provider(), null))
        assertNull(vaporPetBrandKey(provider(), model("totally-unknown-model")))
    }
}