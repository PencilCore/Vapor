// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider

import com.pencilcore.vapor.core.Model
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ProviderRegistryTest {

    @Test
    fun normalizesTypeAliases() {
        assertEquals(ProviderApi.ANTHROPIC, ProviderApi.normalize("anthropic"))
        assertEquals(ProviderApi.ANTHROPIC, ProviderApi.normalize("Anthropic-Messages"))
        assertEquals(ProviderApi.GEMINI, ProviderApi.normalize("gemini"))
        assertEquals(ProviderApi.GEMINI, ProviderApi.normalize("google-generative-ai"))
        assertEquals(ProviderApi.OPENAI, ProviderApi.normalize("openai"))
        assertEquals(ProviderApi.OPENAI, ProviderApi.normalize(null))
        assertEquals(ProviderApi.OPENAI, ProviderApi.normalize("something-else"))
    }

    @Test
    fun modelApiMapsToDistinctWireNames() {
        assertEquals("anthropic-messages", ProviderApi.modelApi("anthropic"))
        assertEquals("gemini-generative-ai", ProviderApi.modelApi("gemini"))
        assertEquals("openai-completions", ProviderApi.modelApi("openai"))
    }

    @Test
    fun resolvesProviderByModelApi() {
        val registry = ProviderRegistry()
        assertSame(registry.anthropic, registry.resolve(Model(api = "anthropic-messages", provider = "anthropic")))
        assertSame(registry.gemini, registry.resolve(Model(api = "gemini-generative-ai", provider = "gemini")))
        assertSame(registry.openai, registry.resolve(Model(api = "openai-completions", provider = "openai")))
    }

    @Test
    fun fallsBackToProviderNameWhenApiUnknown() {
        val registry = ProviderRegistry()
        assertSame(registry.anthropic, registry.resolve(Model(api = "unknown", provider = "anthropic")))
        assertSame(registry.gemini, registry.resolve(Model(api = "unknown", provider = "gemini")))
        assertSame(registry.openai, registry.resolve(Model(api = "unknown", provider = "unknown")))
    }
}