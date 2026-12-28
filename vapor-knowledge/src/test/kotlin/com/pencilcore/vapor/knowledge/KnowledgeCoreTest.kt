// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纯 JVM 核心算法单测：token 估算、分词、BM25、RRF、分块与偏移不变量。 */
class KnowledgeCoreTest {

    // ---------- TokenEstimator ----------

    @Test
    fun tokenEstimatorCountsCjkPerCharAndLatinPerFourChars() {
        assertEquals(0, TokenEstimator.estimate(""))
        assertEquals(2, TokenEstimator.estimate("你好"))
        assertEquals(2, TokenEstimator.estimate("hello"))
        assertEquals(4, TokenEstimator.estimate("hello world"))
        assertEquals(3, TokenEstimator.estimate("中文abc"))
    }

    // ---------- Tokenizer ----------

    @Test
    fun tokenizerEmitsCjkBigramsAndLatinWords() {
        assertEquals(listOf("知识", "识库"), KnowledgeTokenizer.tokenize("知识库"))
        assertEquals(listOf("vapor", "知识", "识库", "v2"), KnowledgeTokenizer.tokenize("Vapor知识库v2"))
        assertEquals(listOf("中", "文"), KnowledgeTokenizer.tokenize("中 文"))
        assertTrue(KnowledgeTokenizer.tokenize("   ").isEmpty())
    }

    @Test
    fun tokenizerNormalizesFullWidthAndCase() {
        assertEquals(listOf("abc123"), KnowledgeTokenizer.tokenize("ＡＢＣ１２３"))
        assertEquals(listOf("hello"), KnowledgeTokenizer.tokenize("HELLO"))
    }

    @Test
    fun tokenizerFrequencyAndQueryDedup() {
        assertEquals(mapOf("a" to 2, "b" to 1), KnowledgeTokenizer.termFrequencies("a a b"))
        assertEquals(emptyMap<String, Int>(), KnowledgeTokenizer.termFrequencies(""))
        assertEquals(listOf("a", "b"), KnowledgeTokenizer.queryTerms("a b a"))
        assertEquals("中", KnowledgeTokenizer.singleCjkNeedle(" 中 "))
        assertNull(KnowledgeTokenizer.singleCjkNeedle("中文"))
        assertNull(KnowledgeTokenizer.singleCjkNeedle("a"))
        assertTrue(KnowledgeTokenizer.hasCjk("abc中"))
        assertFalse(KnowledgeTokenizer.hasCjk("abc"))
    }

    // ---------- BM25 ----------

    @Test
    fun bm25IdfDecreasesWithDocumentFrequency() {
        val rare = Bm25.idf(10, 1)
        val common = Bm25.idf(10, 5)
        val everywhere = Bm25.idf(10, 10)
        assertTrue(rare > common)
        assertTrue(common > 0.0)
        assertTrue(everywhere > 0.0)
        assertEquals(0.0, Bm25.tfNorm(0, 10, 10.0), 1e-12)
    }

    @Test
    fun bm25PrefersHigherTfAndShorterDocuments() {
        val postings = mapOf("apple" to listOf(Bm25.Posting("short", 1), Bm25.Posting("long", 1)))
        val scores = Bm25.score(
            queryTerms = listOf("apple"),
            docCount = 2,
            docLengths = mapOf("short" to 5, "long" to 50),
            postingsByTerm = postings,
            dfByTerm = mapOf("apple" to 2),
            avgDocLength = 27.5,
        )
        assertEquals(2, scores.size)
        assertTrue(scores.getValue("short") > scores.getValue("long"))

        val tfScores = Bm25.score(
            queryTerms = listOf("apple"),
            docCount = 2,
            docLengths = mapOf("one" to 10, "three" to 10),
            postingsByTerm = mapOf("apple" to listOf(Bm25.Posting("one", 1), Bm25.Posting("three", 3))),
            dfByTerm = mapOf("apple" to 2),
            avgDocLength = 10.0,
        )
        assertTrue(tfScores.getValue("three") > tfScores.getValue("one"))
    }

    @Test
    fun bm25SumsAcrossQueryTermsAndHandlesEmptyInputs() {
        val scores = Bm25.score(
            queryTerms = listOf("apple", "banana"),
            docCount = 2,
            docLengths = mapOf("d1" to 10, "d2" to 10),
            postingsByTerm = mapOf(
                "apple" to listOf(Bm25.Posting("d1", 1), Bm25.Posting("d2", 1)),
                "banana" to listOf(Bm25.Posting("d1", 1)),
            ),
            dfByTerm = mapOf("apple" to 2, "banana" to 1),
            avgDocLength = 10.0,
        )
        assertTrue(scores.containsKey("d1"))
        assertTrue(scores.containsKey("d2"))
        assertTrue(scores.getValue("d1") > scores.getValue("d2"))

        assertTrue(Bm25.score(emptyList(), 2, emptyMap(), emptyMap(), emptyMap(), 1.0).isEmpty())
        assertTrue(Bm25.score(listOf("x"), 0, emptyMap(), emptyMap(), emptyMap(), 1.0).isEmpty())
        assertTrue(Bm25.score(listOf("missing"), 2, emptyMap(), emptyMap(), emptyMap(), 1.0).isEmpty())
    }

    // ---------- RRF ----------

    @Test
    fun rrfFusesRanksWithInverseRankContribution() {
        val fused = Rrf.fuse(
            lists = listOf(listOf("a", "b"), listOf("b", "c")),
            weights = listOf(0.5, 0.5),
            topK = 3,
        )
        assertEquals(listOf("b", "a", "c"), fused.map { it.first })
        assertEquals(0.5 / 61 + 0.5 / 62, fused[0].second, 1e-12)
        assertEquals(0.5 / 62, fused[2].second, 1e-12)
    }

    @Test
    fun rrfRespectsTopKAndEmptyInputs() {
        assertTrue(Rrf.fuse(emptyList(), emptyList(), 5).isEmpty())
        assertTrue(Rrf.fuse(listOf(listOf("a")), listOf(1.0), 0).isEmpty())
        val fused = Rrf.fuse(listOf(listOf("a", "b", "c")), listOf(1.0), topK = 2)
        assertEquals(2, fused.size)
        assertEquals(listOf("a", "b"), fused.map { it.first })
    }

    @Test
    fun rrfHybridWeightsVectorAndKeywordRanks() {
        val fused = Rrf.fuseHybrid(
            vectorIds = listOf("v1", "v2"),
            bm25Ids = listOf("v2", "v3"),
            alpha = 0.7,
            topK = 3,
        )
        assertEquals(listOf("v2", "v1", "v3"), fused.map { it.first })
        assertEquals(0.7 / 62 + 0.3 / 61, fused[0].second, 1e-12)

        val bm25Heavy = Rrf.fuseHybrid(
            vectorIds = listOf("v1", "v2"),
            bm25Ids = listOf("v2", "v3"),
            alpha = 0.0,
            topK = 3,
        )
        assertEquals(listOf("v2", "v3"), bm25Heavy.map { it.first })
    }

    // ---------- Chunker ----------

    private fun assertOffsetsMatch(text: String, chunks: List<TextChunk>) {
        for (chunk in chunks) {
            assertTrue(chunk.start >= 0)
            assertTrue(chunk.end <= text.length)
            assertTrue(chunk.start < chunk.end)
            assertEquals(chunk.text, text.substring(chunk.start, chunk.end))
            assertTrue(chunk.tokenCount >= 1)
            assertFalse(chunk.text.isBlank())
        }
    }

    @Test
    fun separatorEscapeAndBlankHandling() {
        assertEquals("\n\n", Chunker.unescapeSeparator("\\n\\n"))
        assertEquals("\t", Chunker.unescapeSeparator("\\t"))
        assertEquals("\r", Chunker.unescapeSeparator("\\r"))
        assertEquals("\\", Chunker.unescapeSeparator("\\\\"))
        assertTrue(Chunker.split("   \n\t ", SplitOptions(10, 2)).isEmpty())
    }

    @Test
    fun smallTextStaysSingleChunkAndTrimsWhitespace() {
        val text = "  hello world  "
        val chunks = Chunker.split(text, SplitOptions(chunkSize = 100, chunkOverlap = 0))
        assertEquals(1, chunks.size)
        assertEquals("hello world", chunks[0].text)
        assertEquals(text.indexOf("hello"), chunks[0].start)
        assertEquals(text.indexOf("world") + "world".length, chunks[0].end)
    }

    @Test
    fun structuredChunkingPrefersHeadingBreakAndKeepsOffsetInvariant() {
        val prefix = "前".repeat(16)
        val text = prefix + "\n# 标题\n" + "后".repeat(30)
        val chunks = Chunker.split(
            text,
            SplitOptions(chunkSize = 20, chunkOverlap = 0, separator = "\\n\\n", strategy = ChunkStrategy.STRUCTURED),
        )
        assertTrue(chunks.size >= 2)
        assertEquals(prefix, chunks[0].text)
        assertEquals(0, chunks[0].start)
        assertEquals(16, chunks[0].end)
        assertOffsetsMatch(text, chunks)
    }

    @Test
    fun delimiterChunkingSplitsAtConfiguredSeparator() {
        val text = "甲甲甲；乙乙乙；丙丙丙"
        val chunks = Chunker.split(
            text,
            SplitOptions(chunkSize = 4, chunkOverlap = 0, separator = "；", strategy = ChunkStrategy.DELIMITER),
        )
        assertEquals(listOf("甲甲甲；", "乙乙乙；", "丙丙丙"), chunks.map { it.text })
        assertOffsetsMatch(text, chunks)
    }

    @Test
    fun chunksKeepOffsetsForLongMixedTextWithOverlap() {
        val text = buildString {
            append("# 第一章 概述\n\n")
            repeat(30) { append("Vapor 是一个运行在手机上的本地 Agent，支持知识库检索与工具调用。\n\n") }
            append("```kotlin\nval x = 1\n```\n\n")
            append("## 第二章 细节\n\n")
            repeat(30) { append("结构化分块会优先在标题与段落边界切断，同时保留重叠窗口。\n\n") }
        }
        val chunks = Chunker.split(
            text,
            SplitOptions(chunkSize = 40, chunkOverlap = 8, separator = "\\n\\n", strategy = ChunkStrategy.STRUCTURED),
        )
        assertTrue(chunks.size > 5)
        assertOffsetsMatch(text, chunks)
        assertTrue(chunks.zipWithNext().any { (a, b) -> b.start < a.end })
    }

    @Test
    fun overlapProducesRepeatedWindowWhenNoBreakpointExists() {
        val text = "一二三四五六七八九十".repeat(8)
        val noOverlap = Chunker.split(text, SplitOptions(chunkSize = 12, chunkOverlap = 0))
        val withOverlap = Chunker.split(text, SplitOptions(chunkSize = 12, chunkOverlap = 4))
        assertOffsetsMatch(text, noOverlap)
        assertOffsetsMatch(text, withOverlap)
        assertTrue(withOverlap.size >= 2)
        assertTrue(withOverlap[1].start < withOverlap[0].end)
        assertTrue(noOverlap[1].start >= noOverlap[0].end)
    }

    @Test
    fun overlapLargerThanChunkSizeDoesNotLoopForever() {
        val text = "abcdefghij".repeat(10)
        val chunks = Chunker.split(text, SplitOptions(chunkSize = 3, chunkOverlap = 99))
        assertTrue(chunks.isNotEmpty())
        assertTrue(chunks.size < 100)
        assertOffsetsMatch(text, chunks)
    }

    @Test
    fun surrogatePairIsNeverSplitAcrossChunks() {
        val text = "a".repeat(10) + "😀" + "b".repeat(10)
        val chunks = Chunker.split(text, SplitOptions(chunkSize = 3, chunkOverlap = 0))
        assertTrue(chunks.size >= 2)
        for (chunk in chunks) {
            if (chunk.end < text.length) {
                assertFalse(text[chunk.end - 1].isHighSurrogate() && text[chunk.end].isLowSurrogate())
            }
            assertOffsetsMatch(text, chunks)
        }
    }

    // ---------- KnowledgeChunker ----------

    @Test
    fun chunkDocumentsOffsetsPointIntoCombinedContent() {
        val docs = listOf("第一段内容", "第二段内容")
        val result = KnowledgeChunker.chunkDocuments(docs, SplitOptions(chunkSize = 100, chunkOverlap = 0))
        assertEquals("第一段内容\n\n第二段内容", result.contentText)
        assertEquals(2, result.chunks.size)
        assertEquals(0, result.chunks[0].unitIndex)
        assertEquals(1, result.chunks[1].unitIndex)
        for (spec in result.chunks) {
            val slice = result.contentText.substring(spec.charStart, spec.charEnd)
            assertTrue(slice.isNotBlank())
        }
        assertEquals("第一段内容", result.contentText.substring(result.chunks[0].charStart, result.chunks[0].charEnd))
        assertEquals("第二段内容", result.contentText.substring(result.chunks[1].charStart, result.chunks[1].charEnd))
    }

    @Test
    fun chunkDocumentsHandlesEmptyInputAndSkipsBlankChunks() {
        val empty = KnowledgeChunker.chunkDocuments(emptyList(), SplitOptions(100, 0))
        assertEquals("", empty.contentText)
        assertTrue(empty.chunks.isEmpty())

        val blank = KnowledgeChunker.chunkDocuments(listOf("   ", "有内容"), SplitOptions(100, 0))
        assertEquals(1, blank.chunks.size)
        assertEquals("有内容", blank.contentText.substring(blank.chunks[0].charStart, blank.chunks[0].charEnd))
    }

    @Test
    fun chunkDocumentsWithLongTextProducesMultipleSpecsAndUniqueUnitIndexes() {
        val docs = listOf("甲".repeat(120), "乙".repeat(80))
        val result = KnowledgeChunker.chunkDocuments(docs, SplitOptions(chunkSize = 20, chunkOverlap = 4))
        assertTrue(result.chunks.size > 4)
        assertEquals(result.chunks.indices.toList(), result.chunks.map { it.unitIndex })
        for (spec in result.chunks) {
            assertTrue(spec.charStart in 0 until result.contentText.length)
            assertTrue(spec.charEnd in (spec.charStart + 1)..result.contentText.length)
            assertTrue(result.contentText.substring(spec.charStart, spec.charEnd).isNotBlank())
            assertTrue(spec.tokenCount >= 1)
        }
    }

    @Test
    fun modelsExposeRetrievalModeLabelBasedOnEmbeddingConfig() {
        val keywordOnly = KnowledgeBaseInfo(id = "kb1", name = "纯关键词")
        assertEquals("关键词", keywordOnly.retrievalModeLabel)
        assertFalse(keywordOnly.usesEmbedding)

        val hybrid = KnowledgeBaseInfo(
            id = "kb2",
            name = "混合",
            embeddingProviderId = "p1",
            embeddingModelId = "text-embedding-3-small",
            embeddingDimensions = 1536,
        )
        assertTrue(hybrid.usesEmbedding)
        assertEquals("向量+关键词", hybrid.retrievalModeLabel)
    }

    // ---------- KnowledgeScorer ----------

    @Test
    fun keywordScoreSaturatesAndIgnoresNonPositiveInputs() {
        assertEquals(0.0, KnowledgeScorer.keywordScore(0.0), 1e-12)
        assertEquals(0.0, KnowledgeScorer.keywordScore(-2.0), 1e-12)
        assertEquals(0.0, KnowledgeScorer.keywordScore(Double.NaN), 1e-12)
        val one = KnowledgeScorer.keywordScore(1.0)
        val three = KnowledgeScorer.keywordScore(3.0)
        val nine = KnowledgeScorer.keywordScore(9.0)
        assertTrue(one > 0.0 && one < three && three < nine && nine < 1.0)
        assertEquals(1.0 - kotlin.math.exp(-1.0 / 3.0), one, 1e-12)
    }

    @Test
    fun vectorScoreClampsCosineAndHandlesNonFinite() {
        assertEquals(0.0, KnowledgeScorer.vectorScore(-0.4), 1e-12)
        assertEquals(0.0, KnowledgeScorer.vectorScore(Double.NEGATIVE_INFINITY), 1e-12)
        assertEquals(0.8, KnowledgeScorer.vectorScore(0.8), 1e-12)
        assertEquals(1.0, KnowledgeScorer.vectorScore(1.3), 1e-12)
    }

    @Test
    fun hybridScoreUsesToolRetrievalWeightsAndFallsBackToKeywordOnly() {
        assertEquals(0.72 * 0.8 + 0.28 * 0.5, KnowledgeScorer.hybridScore(0.8, 0.5), 1e-12)
        assertEquals(0.5, KnowledgeScorer.hybridScore(null, 0.5), 1e-12)
        // 纯向量命中（关键词 0）能过默认阈值；只有微弱关键词分时靠关键词贡献过不了混合阈值，但关键词回退模式可以。
        assertTrue(KnowledgeScorer.hybridScore(0.8, 0.0) >= KnowledgeScorer.DEFAULT_MIN_SCORE)
        assertTrue(KnowledgeScorer.hybridScore(null, 0.5) >= KnowledgeScorer.DEFAULT_MIN_SCORE)
        assertTrue(KnowledgeScorer.hybridScore(0.0, 0.2) < KnowledgeScorer.DEFAULT_MIN_SCORE)
    }

    @Test
    fun titleBonusCountsContentTermsAndSkipsFillerBigrams() {
        val bonus = KnowledgeScorer.titleBonus("Vapor 知识库检索设置", listOf("知识", "识库", "检索", "怎么", "一下"))
        assertEquals(4.5, bonus, 1e-12)
        assertEquals(1.5, KnowledgeScorer.titleBonus("报销流程", listOf("报销")), 1e-12)
        assertEquals(0.0, KnowledgeScorer.titleBonus("随便写写", listOf("怎么", "一下")), 1e-12)
        assertEquals(0.0, KnowledgeScorer.titleBonus("", listOf("报销")), 1e-12)
    }
}