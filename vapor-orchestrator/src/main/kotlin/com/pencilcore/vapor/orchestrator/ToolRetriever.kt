// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.AgentAbortException
import java.security.MessageDigest
import kotlin.math.exp
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 工具描述的嵌入函数：输入一批文本，返回与之一一对应的向量。
 * 放在编排层作为函数接口，避免 vapor-orchestrator 直接依赖 vapor-provider；
 * 应用层复用知识库的嵌入配置与 OpenAiEmbeddingClient 实现它。
 */
fun interface ToolEmbedder {
    suspend fun embed(texts: List<String>): List<FloatArray>
}

/** 带缓存命名空间的嵌入器句柄：cacheKey 变化（模型/服务商/维度）时旧向量不会被误用。 */
data class ResolvedToolEmbedder(
    val cacheKey: String,
    val embedder: ToolEmbedder,
)

enum class ToolRetrievalMode(val label: String) {
    /** 向量余弦 + 关键词分数混合。 */
    HYBRID("向量 + 关键词"),

    /** 未配置嵌入模型、嵌入调用失败或没有候选时的关键词回退。 */
    KEYWORD("关键词"),
}

data class ToolRetrievalHit(
    val name: String,
    val score: Double,
    val vectorScore: Double?,
    val keywordScore: Double,
    /** 关键词命中的最高层级（KeywordTier）：同分时层级高的优先。 */
    val keywordTier: Int = KeywordTier.NONE,
)

data class ToolRetrievalResult(
    val query: String,
    val hits: List<ToolRetrievalHit>,
    val mode: ToolRetrievalMode,
    /** 本次参与索引的已启用工具数量。 */
    val indexedTools: Int,
    /** 参与 top-k 竞争的候选工具数量（检索模式下排除常驻入口）。 */
    val candidateTools: Int,
    val error: String? = null,
    /** 本轮无命中时沿用的上一轮自动召回工具名。 */
    val carriedOver: List<String> = emptyList(),
)

/**
 * 工具检索（Tool Retrieval / RAG over tool descriptions）。
 *
 * 把所有已启用工具的描述（名称、分组、中文别名关键词、说明）拼成文档并做嵌入，
 * 用户提问时只嵌入 query，再用余弦相似度 + 关键词分数做混合排序，取 top-k。
 * 索引向量按「模型命名空间 + 工具名 + 文档 SHA-256」缓存在内存里：
 * - 工具描述 / 关键词 / 开关变化时只重算变化的工具；
 * - 同一 query 重复出现时直接复用 query 向量；
 * - 嵌入服务不可用或未配置时自动退回关键词打分，不会阻塞对话。
 */
class ToolRetriever(
    private val batchSize: Int = 16,
    private val maxVectorEntries: Int = 2048,
    private val maxQueryCache: Int = 32,
) {
    private val mutex = Mutex()
    private val vectorCache = LinkedHashMap<String, FloatArray>()
    private val queryCache = LinkedHashMap<String, FloatArray>()

    /**
     * 检索与 query 最相关的工具。
     *
     * @param registrations 参与建索引的全部工具（内部过滤 enabled）
     * @param candidates 允许出现在结果里的工具名；null 表示全部已启用工具
     * @param embedder 为 null 时直接走关键词回退
     */
    suspend fun retrieve(
        query: String,
        registrations: List<ToolRegistration>,
        candidates: Set<String>? = null,
        embedder: ResolvedToolEmbedder? = null,
        topK: Int = DEFAULT_TOP_K,
        minScore: Float = DEFAULT_MIN_SCORE,
        signal: AbortSignal? = null,
    ): ToolRetrievalResult = mutex.withLock {
        val enabled = registrations.filter { it.enabled }
        val pool = if (candidates == null) enabled else enabled.filter { it.tool.name in candidates }
        val cleanQuery = query.trim().take(MAX_QUERY_CHARS)
        if (pool.isEmpty()) {
            return@withLock ToolRetrievalResult(
                query = cleanQuery,
                hits = emptyList(),
                mode = if (embedder != null) ToolRetrievalMode.HYBRID else ToolRetrievalMode.KEYWORD,
                indexedTools = enabled.size,
                candidateTools = 0,
            )
        }
        if (cleanQuery.isEmpty()) {
            return@withLock ToolRetrievalResult(
                query = cleanQuery,
                hits = emptyList(),
                mode = if (embedder != null) ToolRetrievalMode.HYBRID else ToolRetrievalMode.KEYWORD,
                indexedTools = enabled.size,
                candidateTools = pool.size,
            )
        }

        var mode = ToolRetrievalMode.KEYWORD
        var error: String? = null
        var queryVector: FloatArray? = null
        var toolVectors: Map<String, FloatArray> = emptyMap()
        if (embedder != null) {
            try {
                toolVectors = ensureVectors(enabled, embedder, signal)
                queryVector = embedQuery(embedder, cleanQuery, signal)
                mode = ToolRetrievalMode.HYBRID
            } catch (e: Throwable) {
                if (e is CancellationException || e is AgentAbortException || signal?.isAborted == true) throw e
                error = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                mode = ToolRetrievalMode.KEYWORD
                queryVector = null
                toolVectors = emptyMap()
            }
        }

        val scored = pool.map { reg ->
            val keywordMatch = toolKeywordMatch(reg, cleanQuery)
            val keyword = 1.0 - exp(-keywordMatch.raw / 3.0)
            val vector = queryVector?.let { qv ->
                val docVector = toolVectors[reg.tool.name] ?: return@let null
                if (docVector.size != qv.size) null else cosine(qv, docVector)
            }
            val score = if (vector != null) {
                vector.coerceIn(0.0, 1.0) * VECTOR_WEIGHT + keyword * KEYWORD_WEIGHT
            } else {
                keyword
            }
            ToolRetrievalHit(
                name = reg.tool.name,
                score = score,
                vectorScore = vector,
                keywordScore = keyword,
                keywordTier = keywordMatch.tier,
            )
        }
        val hits = scored
            .filter { it.score >= minScore && it.score > 0.0 }
            .sortedWith(
                compareByDescending<ToolRetrievalHit> { it.score }
                    .thenByDescending { it.keywordTier }
                    .thenByDescending { it.keywordScore }
                    .thenBy { it.name },
            )
            .take(topK.coerceIn(1, MAX_TOP_K))

        ToolRetrievalResult(
            query = cleanQuery,
            hits = hits,
            mode = mode,
            indexedTools = enabled.size,
            candidateTools = pool.size,
            error = error,
        )
    }

    /**
     * 预建 / 刷新工具向量索引（启动预热用）。失败返回 false 并保留已成功的部分向量；
     * 真正检索时会再重试缺失项并回退关键词，不影响消息发送。
     */
    suspend fun warmUp(
        registrations: List<ToolRegistration>,
        embedder: ResolvedToolEmbedder,
        signal: AbortSignal? = null,
    ): Boolean = mutex.withLock {
        val enabled = registrations.filter { it.enabled }
        if (enabled.isEmpty()) return@withLock true
        try {
            ensureVectors(enabled, embedder, signal)
            true
        } catch (e: Throwable) {
            if (e is CancellationException || e is AgentAbortException || signal?.isAborted == true) throw e
            false
        }
    }

    /** 当前缓存中的文档向量条数（测试与诊断用）。 */
    suspend fun cachedVectorCount(): Int = mutex.withLock { vectorCache.size }

    private suspend fun ensureVectors(
        registrations: List<ToolRegistration>,
        embedder: ResolvedToolEmbedder,
        signal: AbortSignal?,
    ): Map<String, FloatArray> {
        val docs = registrations.associate { reg -> reg.tool.name to toolDocument(reg) }
        val keys = docs.mapValues { (name, doc) -> vectorCacheKey(embedder.cacheKey, name, doc) }
        val vectors = HashMap<String, FloatArray>()
        val missing = ArrayList<Pair<String, String>>()
        for ((name, doc) in docs) {
            val cached = vectorCache[keys.getValue(name)]
            if (cached != null) vectors[name] = cached else missing += name to doc
        }
        if (missing.isEmpty()) return vectors

        var expectedDim = vectors.values.firstOrNull()?.size
        var index = 0
        while (index < missing.size) {
            signal?.throwIfAborted()
            val end = minOf(index + batchSize.coerceAtLeast(1), missing.size)
            val batch = missing.subList(index, end)
            val raw = embedder.embedder.embed(batch.map { it.second })
            if (raw.size != batch.size) {
                throw IllegalStateException("嵌入响应条数不匹配：期望 ${batch.size} 条，实际 ${raw.size} 条")
            }
            val normalized = raw.map { normalize(it) }
            for ((offset, nameAndDoc) in batch.withIndex()) {
                val vec = normalized[offset]
                if (vec.isEmpty()) throw IllegalStateException("嵌入服务返回了空向量")
                if (expectedDim == null) expectedDim = vec.size
                if (vec.size != expectedDim) {
                    throw IllegalStateException("嵌入维度不一致：期望 $expectedDim 维，实际 ${vec.size} 维")
                }
                vectorCache[keys.getValue(nameAndDoc.first)] = vec
                vectors[nameAndDoc.first] = vec
            }
            index = end
        }
        trimVectorCache()
        return vectors
    }

    private suspend fun embedQuery(
        embedder: ResolvedToolEmbedder,
        query: String,
        signal: AbortSignal?,
    ): FloatArray {
        val cacheKey = "${embedder.cacheKey}\u0000$query"
        queryCache[cacheKey]?.let { return it }
        signal?.throwIfAborted()
        val raw = embedder.embedder.embed(listOf(query)).firstOrNull()
            ?: throw IllegalStateException("嵌入服务返回了空结果")
        if (raw.isEmpty()) throw IllegalStateException("嵌入服务返回了空向量")
        val normalized = normalize(raw)
        queryCache[cacheKey] = normalized
        while (queryCache.size > maxQueryCache.coerceAtLeast(1)) {
            val eldest = queryCache.entries.iterator()
            if (!eldest.hasNext()) break
            eldest.next()
            eldest.remove()
        }
        return normalized
    }

    private fun trimVectorCache() {
        while (vectorCache.size > maxVectorEntries.coerceAtLeast(1)) {
            val eldest = vectorCache.entries.iterator()
            if (!eldest.hasNext()) break
            eldest.next()
            eldest.remove()
        }
    }

    companion object {
        const val DEFAULT_TOP_K = 5
        const val DEFAULT_MIN_SCORE = 0.28f
        const val MAX_TOP_K = 20
        const val VECTOR_WEIGHT = 0.72
        const val KEYWORD_WEIGHT = 0.28
        private const val MAX_QUERY_CHARS = 2000

        /** 把一条工具注册信息渲染成用于嵌入的说明文档（纯 JVM，便于测试）。 */
        fun toolDocument(reg: ToolRegistration): String = buildString {
            append("Tool: ").append(reg.tool.name).append('\n')
            val label = reg.tool.label?.trim().orEmpty()
            if (label.isNotEmpty() && !label.equals(reg.tool.name, ignoreCase = true)) {
                append("Name: ").append(label).append('\n')
            }
            append("Group: ").append(reg.group).append('\n')
            val keywords = reg.keywords.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (keywords.isNotEmpty()) {
                append("Keywords: ").append(keywords.joinToString(", ")).append('\n')
            }
            append("Description: ").append(reg.tool.description.trim())
        }

        private fun vectorCacheKey(modelKey: String, name: String, doc: String): String =
            "$modelKey\u0000$name\u0000${sha256Hex(doc)}"

        private fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        /** L2 归一化（返回新数组）；零向量原样拷贝。 */
        fun normalize(vector: FloatArray): FloatArray {
            var sum = 0.0
            for (v in vector) sum += v.toDouble() * v.toDouble()
            val norm = sqrt(sum)
            if (norm <= 1e-12) return vector.copyOf()
            return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
        }

        /** 已归一化向量的余弦相似度（点积）；维度不一致返回负无穷。 */
        fun cosine(a: FloatArray, b: FloatArray): Double {
            if (a.size != b.size) return Double.NEGATIVE_INFINITY
            var dot = 0.0
            for (i in a.indices) dot += a[i].toDouble() * b[i].toDouble()
            return dot
        }
    }
}