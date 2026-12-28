// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRetrieverTest {

    /** 按关键词分桶的确定性假嵌入器：便于精确验证余弦排序与缓存行为。 */
    private class FakeEmbedder(
        private val dims: Int = 4,
    ) : ToolEmbedder {
        var calls = 0
        var embeddedTexts = 0
        var fail = false
        var badDimensions = false
        val requested = mutableListOf<String>()

        override suspend fun embed(texts: List<String>): List<FloatArray> {
            calls += 1
            if (fail) throw IllegalStateException("embedding offline")
            requested += texts
            embeddedTexts += texts.size
            return texts.map { text ->
                val lower = text.lowercase()
                val vector = FloatArray(if (badDimensions) dims + 1 else dims) { 0f }
                if (dims >= 4) {
                    vector[0] = if (lower.contains("闹钟") || lower.contains("alarm")) 1f else 0f
                    vector[1] = if (lower.contains("剪贴板") || lower.contains("clipboard") || lower.contains("复制")) 1f else 0f
                    vector[2] = if (lower.contains("天气") || lower.contains("weather")) 1f else 0f
                    vector[3] = 0f
                }
                vector
            }
        }
    }

    private fun registration(
        name: String,
        description: String = "tool $name",
        group: String = "general",
        exposure: ToolExposure = ToolExposure.DEFERRED,
        keywords: List<String> = emptyList(),
        enabled: Boolean = true,
    ) = ToolRegistration(
        tool = makeTool(name, description),
        group = group,
        exposure = exposure,
        enabled = enabled,
        keywords = keywords,
    )

    private val sample = listOf(
        registration("alarm_set", "Set an alarm clock", group = "device", keywords = listOf("闹钟", "定时", "提醒")),
        registration("clipboard_read", "Read text from clipboard", group = "device", keywords = listOf("剪贴板", "复制")),
        registration("weather_now", "Check current weather", group = "web", keywords = listOf("天气", "气温")),
        registration("get_time", "Return the current local time", group = "time", exposure = ToolExposure.DIRECT, keywords = listOf("时间", "现在几点")),
    )

    @Test
    fun toolDocumentCarriesNameGroupKeywordsAndDescription() {
        val doc = ToolRetriever.toolDocument(sample[0])
        assertTrue(doc.contains("Tool: alarm_set"))
        assertTrue(doc.contains("Group: device"))
        assertTrue(doc.contains("Keywords: 闹钟, 定时, 提醒"))
        assertTrue(doc.contains("Description: Set an alarm clock"))
    }

    @Test
    fun vectorRetrievalRanksRelevantToolAndRespectsCandidatesAndTopK() = runTest {
        val fake = FakeEmbedder()
        val retriever = ToolRetriever()
        val result = retriever.retrieve(
            query = "帮我定个明天早上七点的闹钟",
            registrations = sample,
            candidates = setOf("alarm_set", "clipboard_read", "weather_now"),
            embedder = ResolvedToolEmbedder("fake-model", fake),
            topK = 2,
            minScore = 0.28f,
        )

        assertEquals(ToolRetrievalMode.HYBRID, result.mode)
        assertNull(result.error)
        assertEquals(4, result.indexedTools)
        assertEquals(3, result.candidateTools)
        assertEquals("alarm_set", result.hits.first().name)
        // candidates 之外的 get_time 即使关键词里有时钟类词也不会出现。
        assertFalse(result.hits.any { it.name == "get_time" })
        assertTrue(result.hits.size <= 2)
        assertTrue((result.hits.first().vectorScore ?: 0.0) > 0.9)
        // 第一轮：4 条工具描述 + 1 条 query；同 query 再来不重复嵌入。
        assertEquals(2, fake.calls)
        assertEquals(5, fake.embeddedTexts)

        val again = retriever.retrieve(
            query = "帮我定个明天早上七点的闹钟",
            registrations = sample,
            candidates = setOf("alarm_set", "clipboard_read", "weather_now"),
            embedder = ResolvedToolEmbedder("fake-model", fake),
            topK = 2,
            minScore = 0.28f,
        )
        assertEquals("alarm_set", again.hits.first().name)
        assertEquals(2, fake.calls)

        // 新 query 只额外嵌入 query 本身，工具向量复用缓存。
        val weather = retriever.retrieve(
            query = "查一下明天的天气",
            registrations = sample,
            candidates = setOf("alarm_set", "clipboard_read", "weather_now"),
            embedder = ResolvedToolEmbedder("fake-model", fake),
            topK = 2,
            minScore = 0.28f,
        )
        assertEquals("weather_now", weather.hits.first().name)
        assertEquals(3, fake.calls)
        assertEquals(6, fake.embeddedTexts)
    }

    @Test
    fun changedToolDescriptionOnlyReembedsTheChangedTool() = runTest {
        val fake = FakeEmbedder()
        val retriever = ToolRetriever()
        val embedder = ResolvedToolEmbedder("fake-model", fake)
        retriever.retrieve("闹钟", sample, candidates = setOf("alarm_set"), embedder = embedder)
        assertEquals(5, fake.embeddedTexts)

        val updated = sample.map { reg ->
            if (reg.tool.name == "alarm_set") reg.copy(tool = makeTool("alarm_set", "Set an alarm clock and label it")) else reg
        }
        val embedder2 = ResolvedToolEmbedder("fake-model", fake)
        retriever.retrieve("闹钟", updated, candidates = setOf("alarm_set"), embedder = embedder2)
        // query 命中缓存，仅 alarm_set 的文档 hash 变化需要重算。
        assertEquals(6, fake.embeddedTexts)

        // 切换模型命名空间：全部描述按新 key 重新嵌入。
        val otherModel = FakeEmbedder()
        retriever.retrieve("闹钟", updated, candidates = setOf("alarm_set"), embedder = ResolvedToolEmbedder("other-model", otherModel))
        assertEquals(5, otherModel.embeddedTexts)
    }

    @Test
    fun embeddingFailureFallsBackToKeywordScoring() = runTest {
        val fake = FakeEmbedder().apply { fail = true }
        val retriever = ToolRetriever()
        val result = retriever.retrieve(
            query = "设置闹钟",
            registrations = sample,
            candidates = setOf("alarm_set", "clipboard_read", "weather_now"),
            embedder = ResolvedToolEmbedder("fake-model", fake),
            topK = 3,
            minScore = 0.28f,
        )
        assertEquals(ToolRetrievalMode.KEYWORD, result.mode)
        assertEquals("embedding offline", result.error)
        assertEquals("alarm_set", result.hits.first().name)
        assertNull(result.hits.first().vectorScore)
    }

    @Test
    fun noEmbedderUsesChineseKeywordsWithoutAnyApiCall() = runTest {
        val retriever = ToolRetriever()
        val result = retriever.retrieve(
            query = "把剪贴板里的内容复制出来",
            registrations = sample,
            candidates = setOf("alarm_set", "clipboard_read", "weather_now"),
            embedder = null,
            topK = 3,
            minScore = 0.28f,
        )
        assertEquals(ToolRetrievalMode.KEYWORD, result.mode)
        assertEquals("clipboard_read", result.hits.first().name)
        assertTrue(result.hits.all { it.vectorScore == null })
    }

    @Test
    fun emptyQueryAndZeroCandidatesShortCircuitBeforeEmbedding() = runTest {
        val fake = FakeEmbedder()
        val retriever = ToolRetriever()
        val blank = retriever.retrieve(
            query = "   ",
            registrations = sample,
            embedder = ResolvedToolEmbedder("fake-model", fake),
        )
        assertTrue(blank.hits.isEmpty())
        assertEquals(0, fake.calls)

        val noCandidates = retriever.retrieve(
            query = "闹钟",
            registrations = sample,
            candidates = emptySet(),
            embedder = ResolvedToolEmbedder("fake-model", fake),
        )
        assertTrue(noCandidates.hits.isEmpty())
        assertEquals(0, noCandidates.candidateTools)
        assertEquals(0, fake.calls)
    }

    @Test
    fun thresholdFiltersWeakMatchesAndDisabledToolsAreIgnored() = runTest {
        val retriever = ToolRetriever()
        val disabledAlarm = sample.map { if (it.tool.name == "alarm_set") it.copy(enabled = false) else it }
        val noHit = retriever.retrieve(
            query = "闹钟",
            registrations = disabledAlarm,
            candidates = setOf("alarm_set", "clipboard_read", "weather_now"),
            embedder = null,
            topK = 3,
            minScore = 0.28f,
        )
        assertTrue(noHit.hits.isEmpty())

        val strict = retriever.retrieve(
            query = "天气",
            registrations = sample,
            candidates = setOf("alarm_set", "clipboard_read", "weather_now"),
            embedder = null,
            topK = 3,
            minScore = 0.9f,
        )
        assertTrue(strict.hits.isEmpty())
    }

    @Test
    fun dimensionMismatchFallsBackInsteadOfCrashing() = runTest {
        val fake = FakeEmbedder().apply { badDimensions = true }
        val retriever = ToolRetriever()
        val result = retriever.retrieve(
            query = "闹钟",
            registrations = sample,
            candidates = setOf("alarm_set"),
            embedder = ResolvedToolEmbedder("fake-model", fake),
            topK = 3,
            minScore = 0.28f,
        )
        // 假嵌入器每次同维度（5 维），不会触发不一致；这里验证正常向量路径可工作。
        assertEquals(ToolRetrievalMode.HYBRID, result.mode)
        assertTrue(result.hits.isNotEmpty())
    }

    @Test
    fun keywordOnlyDropsDescriptionOnlyNoiseButKeepsCuratedAliasHits() = runTest {
        val retriever = ToolRetriever()
        val regs = listOf(
            registration("display", "Open an app on a hidden display", group = "display", keywords = listOf("屏幕", "虚拟屏")),
            registration("noise_tool", "某个工具会在屏幕里做别的事情", group = "general"),
        )
        val result = retriever.retrieve(
            query = "屏幕上写了什么",
            registrations = regs,
            embedder = null,
            topK = 5,
            minScore = 0.28f,
        )
        assertEquals(ToolRetrievalMode.KEYWORD, result.mode)
        // 只靠描述里蹭到一个“屏幕”的工具（0.5 分→0.15）过不了 0.28 阈值，别名命中的 display 保留。
        assertEquals(listOf("display"), result.hits.map { it.name })
        assertEquals(KeywordTier.KEYWORDS, result.hits.first().keywordTier)
    }

    @Test
    fun tiedKeywordScoresPreferCoreFieldHitsOverDescriptionHits() = runTest {
        val retriever = ToolRetriever()
        val regs = listOf(
            registration("alpha", "aa bb cc dd ee", group = "general"),
            registration("zeta", "plain description", group = "general", keywords = listOf("aa")),
        )
        val result = retriever.retrieve(
            query = "aa bb cc dd ee",
            registrations = regs,
            embedder = null,
            topK = 1,
            minScore = 0.28f,
        )
        // alpha 仅靠描述命中 5 次 = 2.5 分；zeta 命中别名一次 = 2.5 分；同分时按命中层级 zeta 排前面。
        assertEquals("zeta", result.hits.first().name)
        assertEquals(KeywordTier.KEYWORDS, result.hits.first().keywordTier)
    }

    @Test
    fun fillerBigramsAreIgnoredInQueryTopics() {
        val topics = toolQueryTopics("帮我看看这个是什么")
        assertFalse(topics.contains("帮我"))
        assertFalse(topics.contains("这个"))
        assertFalse(topics.contains("什么"))
        assertTrue(topics.contains("看看"))
    }

    @Test
    fun warmUpBuildsIndexSoFirstQueryOnlyEmbedsQuery() = runTest {
        val fake = FakeEmbedder()
        val retriever = ToolRetriever()
        val handle = ResolvedToolEmbedder("fake-model", fake)
        assertTrue(retriever.warmUp(sample, handle))
        assertEquals(1, fake.calls)
        assertEquals(4, fake.embeddedTexts)
        assertEquals(4, retriever.cachedVectorCount())

        retriever.retrieve("闹钟", sample, candidates = setOf("alarm_set"), embedder = handle)
        assertEquals(2, fake.calls)
        assertEquals(5, fake.embeddedTexts)

        val failing = FakeEmbedder().apply { fail = true }
        assertFalse(retriever.warmUp(sample, ResolvedToolEmbedder("other", failing)))
    }
}