// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.knowledge

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 轻量 token 估算（不引入模型 tokenizer）：
 * CJK 字符按 1 token/字；其余连续非空白字符按 4 字符 ≈ 1 token。
 * 分块时先用估算值换算「每 token 字符数」，再按字符窗口切（常见换算思路，估算器与实现为独立编写）。
 */
object TokenEstimator {
    fun estimate(text: String): Int {
        if (text.isEmpty()) return 0
        var tokens = 0.0
        var latin = 0
        fun flushLatin() {
            if (latin > 0) {
                tokens += ceil(latin / 4.0)
                latin = 0
            }
        }
        for (ch in text) {
            when {
                KnowledgeTokenizer.isCjk(ch) -> {
                    flushLatin()
                    tokens += 1.0
                }
                ch.isWhitespace() -> flushLatin()
                else -> latin += 1
            }
        }
        flushLatin()
        return max(1, ceil(tokens).toInt())
    }
}

/** 中文 bigram + 拉丁/数字整词的分词器；用于 BM25 倒排索引与查询。 */
object KnowledgeTokenizer {
    private val cjkRegex = Regex("[\\u3400-\\u4dbf\\u4e00-\\u9fff\\uf900-\\ufaff\\u3040-\\u30ff\\uac00-\\ud7af]")

    fun isCjk(ch: Char): Boolean =
        ch.code in 0x3400..0x4DBF || ch.code in 0x4E00..0x9FFF ||
            ch.code in 0xF900..0xFAFF || ch.code in 0x3040..0x30FF || ch.code in 0xAC00..0xD7AF

    fun hasCjk(text: String): Boolean = text.any { isCjk(it) }

    /**
     * 归一化（NFKC + 小写）后切词：
     * - 连续 CJK（含假名/韩文）字符：长度 ≥ 2 输出相邻 bigram，长度 1 输出该字本身；
     * - 连续字母/数字：输出整词；
     * - 其他符号作为分隔。
     */
    fun tokenize(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val out = ArrayList<String>()
        val cjk = StringBuilder()
        val word = StringBuilder()

        fun flushCjk() {
            if (cjk.isEmpty()) return
            if (cjk.length == 1) {
                out += cjk.toString()
            } else {
                for (i in 0 until cjk.length - 1) {
                    out += cjk.substring(i, i + 2)
                }
            }
            cjk.setLength(0)
        }

        fun flushWord() {
            if (word.isNotEmpty()) {
                out += word.toString()
                word.setLength(0)
            }
        }

        for (ch in normalized) {
            when {
                isCjk(ch) -> {
                    flushWord()
                    cjk.append(ch)
                }
                ch.isLetterOrDigit() || ch == '_' -> {
                    flushCjk()
                    word.append(ch)
                }
                else -> {
                    flushCjk()
                    flushWord()
                }
            }
        }
        flushCjk()
        flushWord()
        return out
    }

    /** 文档侧词频统计（同一 term 只保留一次）。 */
    fun termFrequencies(text: String): Map<String, Int> {
        val tokens = tokenize(text)
        if (tokens.isEmpty()) return emptyMap()
        val map = HashMap<String, Int>(tokens.size)
        for (token in tokens) {
            map[token] = (map[token] ?: 0) + 1
        }
        return map
    }

    /** 查询分词去重，保持出现顺序。 */
    fun queryTerms(query: String): List<String> = tokenize(query).distinct()

    /** 单字中文查询时给 LIKE 回退使用的字面量；否则返回 null。 */
    fun singleCjkNeedle(query: String): String? {
        val normalized = Normalizer.normalize(query.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        if (normalized.length == 1 && isCjk(normalized[0])) return normalized
        return null
    }

    fun matchesCjk(ch: Char): Boolean = cjkRegex.matches(ch.toString())
}

/** BM25 打分（k1=1.2, b=0.75），与具体存储解耦，便于纯 JVM 单测。 */
object Bm25 {
    const val K1 = 1.2
    const val B = 0.75

    fun idf(docCount: Int, df: Int): Double {
        val n = max(1, docCount)
        val d = df.coerceIn(0, n)
        return ln(1.0 + (n - d + 0.5) / (d + 0.5))
    }

    fun tfNorm(tf: Int, docLength: Int, avgDocLength: Double): Double {
        if (tf <= 0) return 0.0
        val avg = max(1.0, avgDocLength)
        val dl = max(0, docLength).toDouble()
        return tf * (K1 + 1.0) / (tf + K1 * (1.0 - B + B * dl / avg))
    }

    data class Posting(val chunkId: String, val tf: Int)

    /**
     * 对单个库的倒排数据计算查询得分，返回 chunkId → score（仅包含至少命中一个查询词的 chunk）。
     */
    fun score(
        queryTerms: List<String>,
        docCount: Int,
        docLengths: Map<String, Int>,
        postingsByTerm: Map<String, List<Posting>>,
        dfByTerm: Map<String, Int>,
        avgDocLength: Double,
    ): Map<String, Double> {
        if (queryTerms.isEmpty() || docCount <= 0) return emptyMap()
        val scores = HashMap<String, Double>()
        for (term in queryTerms) {
            val postings = postingsByTerm[term] ?: continue
            val idf = idf(docCount, dfByTerm[term] ?: postings.size)
            for (posting in postings) {
                val dl = docLengths[posting.chunkId] ?: 0
                val contribution = idf * tfNorm(posting.tf, dl, avgDocLength)
                scores[posting.chunkId] = (scores[posting.chunkId] ?: 0.0) + contribution
            }
        }
        return scores
    }
}

/** Reciprocal Rank Fusion：rank 从 1 开始，权重默认向量 alpha / BM25 (1-alpha)。 */
object Rrf {
    const val K = 60

    fun fuse(
        lists: List<List<String>>,
        weights: List<Double>,
        topK: Int,
        k: Int = K,
    ): List<Pair<String, Double>> {
        if (lists.isEmpty() || topK <= 0) return emptyList()
        val scores = LinkedHashMap<String, Double>()
        lists.forEachIndexed { listIndex, ids ->
            val weight = weights.getOrElse(listIndex) { 1.0 }
            if (weight <= 0.0) return@forEachIndexed
            ids.forEachIndexed { rankIndex, id ->
                val contribution = weight / (k + rankIndex + 1)
                scores[id] = (scores[id] ?: 0.0) + contribution
            }
        }
        return scores.entries
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(topK)
            .map { it.key to it.value }
    }

    /** 混合检索：向量路与 BM25 路按 alpha 加权融合。 */
    fun fuseHybrid(
        vectorIds: List<String>,
        bm25Ids: List<String>,
        alpha: Double = 0.5,
        topK: Int,
        k: Int = K,
    ): List<Pair<String, Double>> = fuse(
        lists = listOf(vectorIds, bm25Ids),
        weights = listOf(alpha, 1.0 - alpha),
        topK = topK,
        k = k,
    )
}

/**
 * 知识库混合检索打分：与工具检索（ToolRetriever）同一套思路，把「向量余弦 0.72 + 关键词 0.28」
 * 压到 [0,1] 的统一相关度，方便用同一个阈值过滤噪声。
 * - 关键词路：BM25 原始分（可叠加标题命中加分）经 `1 - exp(-raw / 3)` 饱和到 [0,1]；
 * - 向量路：余弦相似度裁剪到 [0,1]；
 * - 没有向量分（未配置嵌入或嵌入调用失败回退）时只返回关键词分。
 */
object KnowledgeScorer {
    const val VECTOR_WEIGHT = 0.72
    const val KEYWORD_WEIGHT = 0.28
    const val DEFAULT_MIN_SCORE = 0.28
    const val TITLE_MATCH_BONUS = 1.5
    const val MAX_TITLE_BONUS = 4.5
    private const val KEYWORD_SATURATION = 3.0

    /** 只起填充作用的双字窗口，不参与标题命中加分，避免「怎么 / 一下 / 什么」蹭到标题。 */
    private val FILLER_BIGRAMS = setOf(
        "帮我", "帮忙", "一下", "怎么", "什么", "这个", "那个", "可以", "能不", "不能",
        "请问", "麻烦", "给我", "我想", "想要", "需要", "一个", "我的", "你的", "我们",
        "你们", "他们", "然后", "但是", "如果", "就是", "不是", "有没", "没有", "你能",
        "能否", "一些", "现在", "刚才",
    )

    fun keywordScore(raw: Double): Double =
        if (!raw.isFinite() || raw <= 0.0) 0.0 else 1.0 - exp(-raw / KEYWORD_SATURATION)

    fun vectorScore(cosine: Double): Double =
        if (!cosine.isFinite()) 0.0 else cosine.coerceIn(0.0, 1.0)

    /** vectorScore 为 null 表示本次没有向量分（未配置嵌入或嵌入调用失败，已回退关键词检索）。 */
    fun hybridScore(vectorScore: Double?, keywordScore: Double): Double {
        val keyword = keywordScore.coerceIn(0.0, 1.0)
        if (vectorScore == null) return keyword
        val vector = vectorScore.coerceIn(0.0, 1.0)
        return (vector * VECTOR_WEIGHT + keyword * KEYWORD_WEIGHT).coerceIn(0.0, 1.0)
    }

    /** 过滤只起填充作用的双字窗口（“怎么 / 一下 / 什么”），避免查询里的口水词蹭到 BM25 与标题加分。 */
    fun meaningfulTerms(queryTerms: List<String>): List<String> =
        queryTerms.filter { it.isNotEmpty() && it !in FILLER_BIGRAMS }

    /** 标题命中加分：查询词（去重、去填充词）在归一化标题里出现的个数 × 1.5，封顶 4.5。 */
    fun titleBonus(title: String, queryTerms: List<String>): Double {
        if (title.isBlank() || queryTerms.isEmpty()) return 0.0
        val normalized = Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        var hits = 0
        for (term in meaningfulTerms(queryTerms)) {
            if (normalized.contains(term)) hits += 1
        }
        return min(hits * TITLE_MATCH_BONUS, MAX_TITLE_BONUS)
    }
}