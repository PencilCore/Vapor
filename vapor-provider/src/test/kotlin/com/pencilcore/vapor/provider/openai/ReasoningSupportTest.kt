// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.openai

import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.UserMessage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningSupportTest {

    private fun model(
        id: String = "test-model",
        brand: String = "",
        baseUrl: String = "https://example.test/v1",
        reasoning: Boolean = true,
        maxTokens: Long = 0,
    ) = Model(
        id = id,
        name = id,
        provider = "openai",
        baseUrl = baseUrl,
        reasoning = reasoning,
        brand = brand,
        maxTokens = maxTokens,
    )

    private fun body(model: Model, level: ThinkingLevel?): JsonObject = buildRequestBody(
        model,
        TranscriptContext(listOf(UserMessage.ofText("hi"))),
        StreamOptions(apiKey = "k", reasoning = level),
    )

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    @Test
    fun fallbackCapabilitiesAndNormalize() {
        val caps = thinkingCapabilities(ReasoningSource.CUSTOM, "some-custom-model")
        assertEquals(
            listOf(ThinkingLevel.OFF, ThinkingLevel.DEFAULT, ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH),
            caps.selectable,
        )
        assertEquals(ThinkingLevel.DEFAULT, caps.normalize(ThinkingLevel.MINIMAL))
        assertEquals(ThinkingLevel.DEFAULT, caps.normalize(null))
        assertEquals(ThinkingLevel.HIGH, caps.normalize(ThinkingLevel.HIGH))
        assertEquals(ThinkingLevel.HIGH, caps.normalize(ThinkingLevel.MAX))
        assertEquals(ThinkingLevel.OFF, caps.normalize(ThinkingLevel.OFF))
    }

    @Test
    fun customModelSendsRealEffortValuesAndExplicitOff() {
        val m = model()
        assertEquals("low", body(m, ThinkingLevel.LOW).str("reasoning_effort"))
        assertEquals("medium", body(m, ThinkingLevel.MEDIUM).str("reasoning_effort"))
        assertEquals("high", body(m, ThinkingLevel.HIGH).str("reasoning_effort"))
        // 未收录模型没有 xhigh/max 档：归一到 high，不再假装支持高档位
        assertEquals("high", body(m, ThinkingLevel.XHIGH).str("reasoning_effort"))
        // 默认档：不发送强度参数
        assertNull(body(m, ThinkingLevel.DEFAULT)["reasoning_effort"])
        // 关闭：显式 none，而不是省略参数让模型走默认
        assertEquals("none", body(m, ThinkingLevel.OFF).str("reasoning_effort"))
        // 未指定（null）：保持旧行为，不发任何思考字段
        assertNull(body(m, null)["reasoning_effort"])
    }

    @Test
    fun nonReasoningModelNeverSendsReasoningFields() {
        val m = model(reasoning = false)
        assertNull(thinkingCapabilities(m))
        val b = body(m, ThinkingLevel.HIGH)
        assertNull(b["reasoning_effort"])
        assertNull(b["thinking"])
        assertNull(b["enable_thinking"])
    }

    @Test
    fun openAiCatalogTrimsTiersAndSendsXhighAndMax() {
        val sol = model(id = "gpt-6.1-sol", brand = "OPENAI", baseUrl = "https://api.openai.com/v1")
        val caps = thinkingCapabilities(sol)!!
        // 强制思考（无 OFF），默认档 + 低到最高
        assertTrue(ThinkingLevel.OFF !in caps.selectable)
        assertEquals(
            listOf(
                ThinkingLevel.DEFAULT,
                ThinkingLevel.LOW,
                ThinkingLevel.MEDIUM,
                ThinkingLevel.HIGH,
                ThinkingLevel.XHIGH,
                ThinkingLevel.MAX,
            ),
            caps.selectable,
        )
        assertEquals("xhigh", body(sol, ThinkingLevel.XHIGH).str("reasoning_effort"))
        assertEquals("max", body(sol, ThinkingLevel.MAX).str("reasoning_effort"))
        assertNull(body(sol, ThinkingLevel.DEFAULT)["reasoning_effort"])
        // 不支持关闭的模型选了 OFF 也不会下发禁用参数
        assertNull(body(sol, ThinkingLevel.OFF)["reasoning_effort"])

        val gpt55 = model(id = "gpt-5.5", brand = "OPENAI")
        assertEquals(
            listOf(
                ThinkingLevel.OFF,
                ThinkingLevel.DEFAULT,
                ThinkingLevel.LOW,
                ThinkingLevel.MEDIUM,
                ThinkingLevel.HIGH,
                ThinkingLevel.XHIGH,
            ),
            thinkingCapabilities(gpt55)!!.selectable,
        )
        assertEquals("xhigh", body(gpt55, ThinkingLevel.MAX).str("reasoning_effort"))
        assertEquals("none", body(gpt55, ThinkingLevel.OFF).str("reasoning_effort"))
    }

    @Test
    fun deepSeekUsesThinkingToggleAndReasoningEffort() {
        val m = model(id = "deepseek-v4-flash", brand = "DEEPSEEK", baseUrl = "https://api.deepseek.com/v1")
        assertEquals(
            listOf(
                ThinkingLevel.OFF,
                ThinkingLevel.DEFAULT,
                ThinkingLevel.LOW,
                ThinkingLevel.HIGH,
                ThinkingLevel.MAX,
            ),
            thinkingCapabilities(m)!!.selectable,
        )

        val low = body(m, ThinkingLevel.LOW)
        assertEquals("low", low.str("reasoning_effort"))
        assertEquals("enabled", low["thinking"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull)

        val max = body(m, ThinkingLevel.MAX)
        assertEquals("max", max.str("reasoning_effort"))
        assertEquals("enabled", max["thinking"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull)

        // 中档不支持 → 归一到低
        assertEquals("low", body(m, ThinkingLevel.MEDIUM).str("reasoning_effort"))

        val off = body(m, ThinkingLevel.OFF)
        assertEquals("disabled", off["thinking"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull)
        assertNull(off["reasoning_effort"])

        // 默认档：不额外下发任何思考字段
        val default = body(m, ThinkingLevel.DEFAULT)
        assertNull(default["thinking"])
        assertNull(default["reasoning_effort"])
    }

    @Test
    fun deepSeekFlashAndV4ProBothExposeLowHighMax() {
        val expected = listOf(
            ThinkingLevel.OFF,
            ThinkingLevel.DEFAULT,
            ThinkingLevel.LOW,
            ThinkingLevel.HIGH,
            ThinkingLevel.MAX,
        )
        val flash = model(id = "deepseek-flash", brand = "DEEPSEEK", baseUrl = "https://api.deepseek.com/v1")
        assertEquals(expected, thinkingCapabilities(flash)!!.selectable)
        val pro = model(id = "deepseek-v4-pro", brand = "DEEPSEEK", baseUrl = "https://api.deepseek.com/v1")
        assertEquals(expected, thinkingCapabilities(pro)!!.selectable)
        assertEquals("low", body(pro, ThinkingLevel.LOW).str("reasoning_effort"))
    }

    @Test
    fun bailianQwen37UsesEnableThinkingAndBudget() {
        val m = model(id = "qwen3.7-plus", brand = "ALIYUN", baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1")
        val caps = thinkingCapabilities(m)!!
        assertEquals(7, caps.selectable.size)

        val high = body(m, ThinkingLevel.HIGH)
        assertEquals("true", high.str("enable_thinking"))
        assertEquals("32768", high.str("thinking_budget"))

        val max = body(m, ThinkingLevel.MAX)
        assertEquals("262144", max.str("thinking_budget"))

        // 输出上限较小时预算要给最终回答留余量
        val small = body(m.copy(maxTokens = 8192), ThinkingLevel.MAX)
        assertEquals("6144", small.str("thinking_budget"))

        val off = body(m, ThinkingLevel.OFF)
        assertEquals("false", off.str("enable_thinking"))
        assertNull(off["thinking_budget"])
    }

    @Test
    fun bailianQwen38UsesNamedEffortWithoutBudget() {
        val m = model(id = "qwen3.8-plus", brand = "ALIYUN")
        assertEquals(
            listOf(
                ThinkingLevel.OFF,
                ThinkingLevel.DEFAULT,
                ThinkingLevel.LOW,
                ThinkingLevel.MEDIUM,
                ThinkingLevel.XHIGH,
            ),
            thinkingCapabilities(m)!!.selectable,
        )
        val xhigh = body(m, ThinkingLevel.XHIGH)
        assertEquals("xhigh", xhigh.str("reasoning_effort"))
        assertNull(xhigh["thinking_budget"])
        assertNull(xhigh["enable_thinking"])
        // 不支持 HIGH 档 → 归一到中
        assertEquals("medium", body(m, ThinkingLevel.HIGH).str("reasoning_effort"))
        assertEquals("none", body(m, ThinkingLevel.OFF).str("reasoning_effort"))
    }

    @Test
    fun openRouterUsesNestedReasoningEffort() {
        val m = model(brand = "OPENROUTER", baseUrl = "https://openrouter.ai/api/v1")
        val high = body(m, ThinkingLevel.HIGH)
        assertEquals("high", high["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.contentOrNull)
        assertNull(high["reasoning_effort"])
        val off = body(m, ThinkingLevel.OFF)
        assertEquals("none", off["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun moonshotKimiK26IsToggleOnly() {
        val m = model(id = "kimi-k2.6", brand = "MOONSHOT", baseUrl = "https://api.moonshot.cn/v1")
        assertEquals(listOf(ThinkingLevel.OFF, ThinkingLevel.DEFAULT), thinkingCapabilities(m)!!.selectable)

        val off = body(m, ThinkingLevel.OFF)
        assertEquals("disabled", off["thinking"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull)

        // 默认档 = 开启思考（keep: all）
        val on = body(m, ThinkingLevel.DEFAULT)
        assertEquals("enabled", on["thinking"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull)
        assertEquals("all", on["thinking"]?.jsonObject?.get("keep")?.jsonPrimitive?.contentOrNull)

        // 其它档位不支持 → 归一到默认档（开启思考）
        val high = body(m, ThinkingLevel.HIGH)
        assertEquals("enabled", high["thinking"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun gatewayForwardedModelKeepsItsOwnTiers() {
        // 自定义网关 / OpenRouter 转发已收录模型时，档位跟模型走，不退成通用三档。
        assertEquals(
            listOf(
                ThinkingLevel.DEFAULT,
                ThinkingLevel.LOW,
                ThinkingLevel.MEDIUM,
                ThinkingLevel.HIGH,
                ThinkingLevel.XHIGH,
                ThinkingLevel.MAX,
            ),
            thinkingCapabilities(ReasoningSource.CUSTOM, "gpt-6.1-sol").selectable,
        )
        assertEquals(
            listOf(
                ThinkingLevel.OFF,
                ThinkingLevel.DEFAULT,
                ThinkingLevel.LOW,
                ThinkingLevel.MEDIUM,
                ThinkingLevel.XHIGH,
            ),
            thinkingCapabilities(ReasoningSource.OPENROUTER, "Qwen3.8-Plus").selectable,
        )
        // 未收录模型仍走通用可调档位。
        assertEquals(
            listOf(
                ThinkingLevel.OFF,
                ThinkingLevel.DEFAULT,
                ThinkingLevel.LOW,
                ThinkingLevel.MEDIUM,
                ThinkingLevel.HIGH,
            ),
            thinkingCapabilities(ReasoningSource.CUSTOM, "custom-reasoning-preview").selectable,
        )
    }

    @Test
    fun brandFallsBackToBaseUrlHost() {
        assertEquals(ReasoningSource.OPENAI, resolveReasoningSource(null, "https://api.openai.com/v1"))
        assertEquals(ReasoningSource.DEEPSEEK, resolveReasoningSource("", "https://api.deepseek.com"))
        assertEquals(ReasoningSource.BAILIAN, resolveReasoningSource(null, "https://dashscope.aliyuncs.com/compatible-mode/v1"))
        assertEquals(ReasoningSource.OPENROUTER, resolveReasoningSource(null, "https://openrouter.ai/api/v1"))
        assertEquals(ReasoningSource.CUSTOM, resolveReasoningSource("ZHIPU", "https://open.bigmodel.cn/api/paas/v4"))
    }
}