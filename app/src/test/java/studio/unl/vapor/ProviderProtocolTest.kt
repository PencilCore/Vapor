// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自定义服务商协议选项与三协议模型目录解析的单元测试。 */
class ProviderProtocolTest {

    @Test
    fun protocolOptionsCoverAnthropicGeminiAndOpenAi() {
        assertEquals(listOf("anthropic", "gemini", "openai"), ProviderProtocols.options.map { it.type })
        assertEquals("Anthropic 协议", ProviderProtocols.title("anthropic"))
        assertEquals("Gemini 协议", ProviderProtocols.title("gemini"))
        assertEquals("OpenAI 兼容", ProviderProtocols.title("openai"))
        assertEquals("Anthropic 协议", ProviderProtocols.title("anthropic-messages"))
        assertEquals("Gemini 协议", ProviderProtocols.title("google-generative-ai"))
        // 未知协议按 OpenAI 兼容处理
        assertEquals("OpenAI 兼容", ProviderProtocols.title("unknown"))
    }

    @Test
    fun switchingProtocolReplacesOnlyDefaultBaseUrl() {
        val anthropic = ProviderProtocols.of("anthropic")
        val gemini = ProviderProtocols.of("gemini")
        assertEquals("https://api.anthropic.com/v1", ProviderProtocols.switchBaseUrl("", anthropic))
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta",
            ProviderProtocols.switchBaseUrl("https://api.anthropic.com/v1/", gemini),
        )
        assertEquals(
            "https://my.gateway.example/v1",
            ProviderProtocols.switchBaseUrl("https://my.gateway.example/v1", anthropic),
        )
    }

    @Test
    fun geminiCatalogKeepsOnlyChatModelsAndStripsPrefix() {
        val body = """
            {
              "models": [
                {
                  "name": "models/gemini-2.5-pro",
                  "displayName": "Gemini 2.5 Pro",
                  "inputTokenLimit": 1048576,
                  "outputTokenLimit": 65536,
                  "supportedGenerationMethods": ["generateContent", "streamGenerateContent", "countTokens"]
                },
                {
                  "name": "models/text-embedding-004",
                  "displayName": "Text Embedding",
                  "supportedGenerationMethods": ["embedContent"]
                },
                {
                  "name": "models/gemini-2.5-flash",
                  "displayName": "Gemini 2.5 Flash",
                  "supportedGenerationMethods": ["streamGenerateContent"]
                }
              ]
            }
        """.trimIndent()
        val models = ModelCatalogFetcher.parseModels(body, "gemini")
        assertEquals(listOf("gemini-2.5-pro", "gemini-2.5-flash"), models.map { it.modelId })
        assertEquals("Gemini 2.5 Pro", models.first().displayName)
        assertEquals(1048576, models.first().contextLength)
        assertEquals(65536, models.first().maxOutputTokens)
    }

    @Test
    fun anthropicCatalogReadsDisplayNameAndLimits() {
        val body = """
            {
              "data": [
                {
                  "id": "claude-sonnet-4-5",
                  "display_name": "Claude Sonnet 4.5",
                  "max_input_tokens": 200000
                }
              ],
              "has_more": false
            }
        """.trimIndent()
        val models = ModelCatalogFetcher.parseModels(body, "anthropic")
        assertEquals(1, models.size)
        val model = models.single()
        assertEquals("claude-sonnet-4-5", model.modelId)
        assertEquals("Claude Sonnet 4.5", model.displayName)
        assertTrue(model.contextLength > 0)
        assertTrue(model.enabled)
    }
}