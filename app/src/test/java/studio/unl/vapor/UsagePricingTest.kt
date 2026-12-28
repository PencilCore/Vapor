// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.Usage
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.data.UsageRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用量页与聊天框上下文面板「把 token 换算成钱」的聚合口径测试。 */
class UsagePricingTest {

    private fun provider(id: String, vararg models: ProviderModel) = ProviderProfile(
        id = id,
        name = id,
        baseUrl = "https://example.invalid/v1",
        models = models.toList(),
    )

    private fun record(
        convId: String,
        model: String,
        input: Long,
        output: Long,
        cacheRead: Long = 0L,
        timestamp: Long = 1_000L,
    ) = UsageRecord(
        id = "$convId|$model|$timestamp",
        conversationId = convId,
        model = model,
        input = input,
        output = output,
        cacheRead = cacheRead,
        cacheWrite = 0L,
        reasoning = 0L,
        durationMs = 0L,
        timestamp = timestamp,
        isSubagent = false,
    )

    private val providers = listOf(
        provider(
            "openrouter",
            ProviderModel(modelId = "deepseek-v3", inputPrice = 10.0, outputPrice = 20.0, priceCurrency = "USD", priceSource = PriceSources.API),
            ProviderModel(modelId = "glm-4.6", inputPrice = 5.0, outputPrice = 10.0, priceCurrency = "CNY", priceSource = PriceSources.MANUAL),
        ),
    )

    @Test
    fun withPricesAddsPerModelCostAndCurrencyTotals() {
        val conversations = listOf(
            Conversation(id = "c1", title = "当前对话", items = emptyList(), updatedAt = 1_000L),
            Conversation(id = "c2", title = "旧对话", items = emptyList(), updatedAt = 2_000L),
        )
        val records = listOf(
            record("c1", "deepseek-v3", input = 1_000_000, output = 0, timestamp = 1_000L),
            record("c2", "glm-4.6", input = 2_000_000, output = 1_000_000, timestamp = 2_000L),
            record("c2", "mystery-model", input = 500_000, output = 500_000, timestamp = 3_000L),
        )

        val raw = summarizeUsage(records, conversations, currentConversationId = "c1")
        // 没套价格之前没有费用信息
        assertFalse(raw.hasCost)
        assertTrue(raw.costByCurrency.isEmpty())

        val summary = raw.withPrices(providers)
        assertTrue(summary.hasCost)
        assertEquals(2, summary.pricedModelCount)
        assertEquals(listOf("mystery-model"), summary.unpricedModels)

        val deepseek = summary.byModel.first { it.model == "deepseek-v3" }
        assertTrue(deepseek.priced)
        assertEquals(10.0, deepseek.cost!!, 1e-9)
        assertEquals("USD", deepseek.currency)

        val glm = summary.byModel.first { it.model == "glm-4.6" }
        assertEquals(20.0, glm.cost!!, 1e-9)
        assertEquals("CNY", glm.currency)

        val mystery = summary.byModel.first { it.model == "mystery-model" }
        assertFalse(mystery.priced)
        assertNull(mystery.cost)
        assertEquals("未定价", mystery.unitSummary)

        assertEquals(10.0, summary.costByCurrency["USD"]!!, 1e-9)
        assertEquals(20.0, summary.costByCurrency["CNY"]!!, 1e-9)
    }

    @Test
    fun formatTotalUsageShowsPerModelCostCurrencyTotalsAndUnpricedList() {
        val conversations = listOf(
            Conversation(id = "c1", title = "当前对话", items = emptyList(), updatedAt = 1_000L),
            Conversation(id = "c2", title = "旧对话", items = emptyList(), updatedAt = 2_000L),
        )
        val records = listOf(
            record("c1", "deepseek-v3", input = 1_000_000, output = 0, timestamp = 1_700_000_000_000L),
            record("c2", "glm-4.6", input = 2_000_000, output = 1_000_000, timestamp = 1_700_000_001_000L),
            record("c2", "mystery-model", input = 500_000, output = 500_000, timestamp = 1_700_000_002_000L),
        )
        val summary = summarizeUsage(records, conversations, currentConversationId = "c1").withPrices(providers)
        val text = formatTotalUsage(summary, scopeTitle = null, limit = 10)

        assertTrue(text.contains("- deepseek-v3：1,000,000（输入 1,000,000 / 输出 0） · 1 次 · 约 \$10.00（输入 \$10/M · 输出 \$20/M）"))
        assertTrue(text.contains("- glm-4.6：3,000,000（输入 2,000,000 / 输出 1,000,000） · 1 次 · 约 ¥20.00（输入 ¥5/M · 输出 ¥10/M）"))
        assertTrue(text.contains("- mystery-model：1,000,000（输入 500,000 / 输出 500,000） · 1 次 · 未定价"))
        assertTrue(text.contains("预估费用（按已定价模型的单价估算，不含未定价模型）"))
        assertTrue(text.contains("- 合计（USD）：\$10.00"))
        assertTrue(text.contains("- 合计（CNY）：¥20.00"))
        assertTrue(text.contains("- 未定价模型（未计入）：mystery-model"))
    }

    @Test
    fun withPricesWithNoPricesListsEveryModelAsUnpriced() {
        val conversations = listOf(Conversation(id = "c1", title = "当前对话", items = emptyList(), updatedAt = 1_000L))
        val records = listOf(record("c1", "deepseek-v3", input = 600_000, output = 100_000))
        val summary = summarizeUsage(records, conversations, "c1").withPrices(emptyList())

        assertFalse(summary.hasCost)
        assertEquals(0, summary.pricedModelCount)
        assertEquals(listOf("deepseek-v3"), summary.unpricedModels)
        val text = formatTotalUsage(summary, scopeTitle = null, limit = 10)
        assertTrue(text.contains("- 合计：还没有任何模型填写价格"))
        assertTrue(text.contains("- 未定价模型（未计入）：deepseek-v3"))
        assertTrue(text.contains("vapor_set_model_price"))
    }

    @Test
    fun pseudoRowsLikeSubagentAndToolsAreNotListedAsUnpricedModels() {
        val conversations = listOf(Conversation(id = "c1", title = "当前对话", items = emptyList(), updatedAt = 1_000L))
        val records = listOf(
            record("c1", "deepseek-v3", input = 1_000_000, output = 0, timestamp = 1_000L),
            record("c1", "子 Agent", input = 300_000, output = 100_000, timestamp = 2_000L),
            record("c1", "工具 web_search", input = 10_000, output = 0, timestamp = 3_000L),
        )
        val summary = summarizeUsage(records, conversations, "c1").withPrices(providers)

        assertEquals(1, summary.pricedModelCount)
        assertTrue(summary.unpricedModels.isEmpty())
        val sub = summary.byModel.first { it.model == "子 Agent" }
        assertFalse(sub.priced)
        assertFalse(sub.priceable)
        assertNull(sub.cost)
        assertEquals("子 Agent / 工具消耗 · 无独立单价", sub.unitSummary)

        val text = formatTotalUsage(summary, scopeTitle = null, limit = 10)
        assertTrue(text.contains("- 子 Agent：400,000（输入 300,000 / 输出 100,000） · 1 次 · 子 Agent / 工具消耗 · 无独立单价"))
        assertTrue(text.contains("- 工具 web_search：10,000（输入 10,000 / 输出 0） · 1 次 · 子 Agent / 工具消耗 · 无独立单价"))
        assertFalse(text.contains("未定价模型（未计入）"))
        assertFalse(text.contains("- 合计：还没有任何模型填写价格"))
    }

    @Test
    fun withPricesOnEmptyUsageIsANoOp() {
        val empty = summarizeUsage(emptyList(), emptyList(), "")
        val priced = empty.withPrices(providers)
        assertFalse(priced.hasCost)
        assertTrue(priced.unpricedModels.isEmpty())
        assertEquals(empty, priced)
    }

    private fun assistant(
        model: String,
        input: Long,
        output: Long,
        cacheRead: Long = 0L,
        cacheWrite: Long = 0L,
    ) = AssistantMessage(
        content = listOf(TextContent("ok")),
        model = model,
        responseModel = model,
        usage = Usage(input = input, output = output, cacheRead = cacheRead, cacheWrite = cacheWrite, totalTokens = input + output),
        stopReason = StopReason.STOP,
        durationMs = 500L,
    )

    @Test
    fun contextStatsSplitUsageByModelAndPriceEachModelSeparately() {
        val transcript = listOf(
            UserMessage.ofText("第一问"),
            assistant("gpt-a", input = 1_000_000, output = 500_000, cacheRead = 200_000),
            UserMessage.ofText("第二问"),
            assistant("glm-b", input = 100_000, output = 100_000),
        )
        val stats = computeContextStats(transcript)
        assertEquals(listOf("gpt-a", "glm-b"), stats.byModel.map { it.model })
        assertEquals(1, stats.byModel[0].requests)
        assertEquals(1_000_000L, stats.byModel[0].input)
        assertEquals(500_000L, stats.byModel[0].output)
        assertEquals(200_000L, stats.byModel[0].cacheRead)
        assertEquals("glm-b", stats.lastModel)

        val costProviders = listOf(
            provider(
                "p",
                ProviderModel(modelId = "gpt-a", inputPrice = 2.0, outputPrice = 8.0, priceCurrency = "USD"),
                ProviderModel(modelId = "glm-b", inputPrice = 1.0, outputPrice = 2.0, priceCurrency = "CNY"),
            ),
        )
        val cost = stats.costWith(costProviders)

        // gpt-a: 非缓存 0.8M*2 + 缓存读 0.2M*2（未填缓存价回退输入价）+ 输出 0.5M*8 = 1.6 + 0.4 + 4 = 6.0 USD
        // glm-b: 0.1M*1 + 0.1M*2 = 0.3 CNY
        assertEquals(6.0, cost.byCurrency["USD"]!!, 1e-9)
        assertEquals(0.3, cost.byCurrency["CNY"]!!, 1e-9)
        assertEquals(listOf("gpt-a", "glm-b"), cost.pricedModels)
        assertTrue(cost.unpricedModels.isEmpty())
        // 上次请求是 glm-b 的 0.1M 输入 + 0.1M 输出
        assertEquals(0.3, cost.lastRequestCost!!, 1e-9)
        assertEquals("CNY", cost.lastRequestCurrency)
        assertTrue(cost.hasCost)
    }

    @Test
    fun contextCostLeavesUnpricedModelsOutOfTotals() {
        val transcript = listOf(
            UserMessage.ofText("问"),
            assistant("gpt-a", input = 1_000_000, output = 0),
            assistant("mystery-x", input = 500_000, output = 500_000),
        )
        val stats = computeContextStats(transcript)
        val cost = stats.costWith(
            listOf(provider("p", ProviderModel(modelId = "gpt-a", inputPrice = 2.0, outputPrice = 8.0, priceCurrency = "USD"))),
        )

        assertEquals(2.0, cost.byCurrency["USD"]!!, 1e-9)
        assertEquals(1, cost.byCurrency.size)
        assertEquals(listOf("gpt-a"), cost.pricedModels)
        assertEquals(listOf("mystery-x"), cost.unpricedModels)
        // 上次请求的模型没定价：不显示上次请求费用
        assertNull(cost.lastRequestCost)
        assertEquals("USD", cost.lastRequestCurrency)
    }

    @Test
    fun contextCostIsEmptyWithoutModelUsage() {
        val stats = computeContextStats(listOf(UserMessage.ofText("你好")))
        val cost = stats.costWith(providers)
        assertFalse(cost.hasCost)
        assertTrue(cost.pricedModels.isEmpty())
        assertTrue(cost.unpricedModels.isEmpty())
        assertNull(cost.lastRequestCost)

        val empty = ContextStats()
        assertEquals(ContextCost(), empty.costWith(providers))
    }
}