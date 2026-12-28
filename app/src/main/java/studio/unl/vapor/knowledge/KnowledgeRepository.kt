// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.knowledge

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.pencilcore.vapor.data.ChunkVectorRow
import com.pencilcore.vapor.data.KnowledgeBaseEntity
import com.pencilcore.vapor.data.KnowledgeChunkEntity
import com.pencilcore.vapor.data.KnowledgeDao
import com.pencilcore.vapor.data.KnowledgeDocumentEntity
import com.pencilcore.vapor.data.KnowledgeEmbeddingEntity
import com.pencilcore.vapor.data.KnowledgeItemEntity
import com.pencilcore.vapor.data.KnowledgeTermEntity
import com.pencilcore.vapor.knowledge.Bm25
import com.pencilcore.vapor.knowledge.ChunkStrategy
import com.pencilcore.vapor.knowledge.DocumentSlice
import com.pencilcore.vapor.knowledge.GrepMatch
import com.pencilcore.vapor.knowledge.KnowledgeBaseInfo
import com.pencilcore.vapor.knowledge.KnowledgeChunker
import com.pencilcore.vapor.knowledge.KnowledgeHit
import com.pencilcore.vapor.knowledge.KnowledgeItemInfo
import com.pencilcore.vapor.knowledge.KnowledgeItemStatus
import com.pencilcore.vapor.knowledge.KnowledgeItemType
import com.pencilcore.vapor.knowledge.KnowledgeRetrievalMode
import com.pencilcore.vapor.knowledge.KnowledgeScorer
import com.pencilcore.vapor.knowledge.KnowledgeStore
import com.pencilcore.vapor.knowledge.KnowledgeTokenizer
import com.pencilcore.vapor.knowledge.ScoreKind
import com.pencilcore.vapor.knowledge.SplitOptions
import com.pencilcore.vapor.provider.openai.EmbeddingException
import com.pencilcore.vapor.provider.openai.OpenAiEmbeddingClient
import com.pencilcore.vapor.web.HtmlExtractor
import com.pencilcore.vapor.web.WebPageFetcher
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import studio.unl.vapor.VaporSettings
import studio.unl.vapor.chat.AttachmentTextRules

/** 知识条目摘要（列表预览 / 字数统计用）：[excerpt] 为压平空白后的开头片段，[totalChars] 为全文总字数。 */
data class KnowledgeItemExcerpt(val excerpt: String, val totalChars: Int)

/** 工具检索复用的嵌入模型配置：来自第一个配置了嵌入模型且服务商可用的知识库。 */
data class ToolEmbeddingConfig(
    val providerId: String,
    val providerName: String,
    val modelId: String,
    val dimensions: Int,
)

/**
 * 知识库应用层仓库：Room 权威数据 + raw/ 原文副本 + 异步索引 + BM25/hybrid 检索。
 * 实现 [KnowledgeStore] 供 Agent 工具调用；UI 额外使用 createBase / importFile / 召回测试等方法。
 */
class KnowledgeRepository(
    context: Context,
    private val dao: KnowledgeDao,
    private val settingsProvider: () -> VaporSettings,
    private val fetcher: WebPageFetcher = WebPageFetcher(),
) : KnowledgeStore {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val revisionState = MutableStateFlow(0L)
    val revision: StateFlow<Long> = revisionState

    private val baseMutexes = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private val itemJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val httpClient = OpenAiEmbeddingClient.defaultEmbeddingHttpClient()
    private val rawRoot: File get() = File(appContext.filesDir, "knowledge")
    @Volatile
    private var recovered = false

    // 检索热路径缓存：查询向量 LRU（同一问题重复召回 / kb_search 不再重复请求嵌入接口）；
    // 分块向量解码结果快照，按 (baseId, revision) 失效。
    private val queryVectorCache = object : LinkedHashMap<String, FloatArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean = size > MAX_QUERY_VECTOR_CACHE
    }
    private val vectorCacheLock = Any()
    @Volatile
    private var vectorSnapshot: VectorSnapshot? = null

    private data class VectorSnapshot(val baseId: String, val revision: Long, val vectors: Map<String, FloatArray>)

    init {
        scope.launch { runCatching { recoverInterrupted() } }
    }

    // ====================== 查询 / UI 辅助 ======================

    override suspend fun listBases(scope: Set<String>?): List<KnowledgeBaseInfo> {
        val bases = dao.bases().filter { scope == null || it.id in scope }
        return bases.map { base ->
            val items = dao.items(base.id).filter { it.status != KnowledgeItemStatus.DELETING.wire }
            base.toInfo(items)
        }
    }

    suspend fun listAllBases(): List<KnowledgeBaseInfo> = listBases(null)

    /**
     * 简化知识库机制：不再让用户建多个库、逐个配嵌入/分块参数。
     * 全局只沿用最早创建的默认库（没有时自动创建一个名为「知识库」的库），笔记都记到它名下。
     */
    suspend fun defaultBaseId(): String = withContext(Dispatchers.IO) {
        dao.bases().minByOrNull { it.createdAt }?.id ?: createBase("知识库")
    }

    /** 当前在知识库页选中的库信息（最早创建的库兜底）；还没创建过任何库时返回 null，不主动建库。 */
    suspend fun vaultBase(): KnowledgeBaseInfo? = withContext(Dispatchers.IO) {
        val base = dao.bases().minByOrNull { it.createdAt } ?: return@withContext null
        base.toInfo(dao.items(base.id).filter { it.status != KnowledgeItemStatus.DELETING.wire })
    }

    // ====================== 多知识库：当前库选择 ======================

    /** 知识库页当前选中的库 id（纯 UI 状态，单独存 prefs，不算设置项；为空 / 已删除时自动回退最早创建的库）。 */
    fun activeBaseId(): String? = appContext
        .getSharedPreferences(KNOWLEDGE_UI_PREFS, Context.MODE_PRIVATE)
        .getString(KEY_ACTIVE_BASE_ID, null)

    fun setActiveBaseId(baseId: String?) {
        appContext.getSharedPreferences(KNOWLEDGE_UI_PREFS, Context.MODE_PRIVATE)
            .edit()
            .apply {
                if (baseId.isNullOrBlank()) remove(KEY_ACTIVE_BASE_ID) else putString(KEY_ACTIVE_BASE_ID, baseId)
            }
            .apply()
    }

    /** 当前库（选中的库；不存在时回退最早创建的库；没有库时返回 null）。 */
    suspend fun activeBase(): KnowledgeBaseInfo? = withContext(Dispatchers.IO) {
        val bases = dao.bases().sortedBy { it.createdAt }
        val picked = bases.firstOrNull { it.id == activeBaseId() } ?: bases.firstOrNull() ?: return@withContext null
        picked.toInfo(dao.items(picked.id).filter { it.status != KnowledgeItemStatus.DELETING.wire })
    }

    /** 写入操作使用的当前库 id：选中库不存在时回退最早库，一个库都没有时自动创建「知识库」。 */
    suspend fun activeBaseIdOrCreate(): String = withContext(Dispatchers.IO) {
        val bases = dao.bases().sortedBy { it.createdAt }
        bases.firstOrNull { it.id == activeBaseId() }?.id ?: bases.firstOrNull()?.id ?: createBase("知识库")
    }

    /** 重命名知识库（保留原有嵌入 / 分块 / 检索配置）。 */
    suspend fun renameBase(baseId: String, name: String): Boolean = withContext(Dispatchers.IO) {
        val clean = name.trim().take(80)
        if (clean.isEmpty()) return@withContext false
        val existing = dao.base(baseId) ?: return@withContext false
        dao.upsertBase(existing.copy(name = clean, updatedAt = System.currentTimeMillis()))
        bump()
        true
    }

    /** 更新指定库的嵌入配置（空三项 = 仅关键词检索）；配置变化会触发整库重建。 */
    suspend fun updateBaseEmbedding(baseId: String, providerId: String?, modelId: String?, dimensions: Int?): Boolean =
        withContext(Dispatchers.IO) {
            val existing = dao.base(baseId) ?: throw IllegalArgumentException("知识库不存在")
            updateBase(
                baseId,
                BaseConfigInput(
                    name = existing.name,
                    description = existing.description,
                    embeddingProviderId = providerId,
                    embeddingModelId = modelId,
                    embeddingDimensions = dimensions,
                    chunkSize = existing.chunkSize,
                    chunkOverlap = existing.chunkOverlap,
                    strategy = ChunkStrategy.fromWire(existing.chunkStrategy),
                    separator = existing.chunkSeparator,
                    threshold = existing.threshold,
                    documentCount = existing.documentCount,
                ),
            )
        }

    /** 读取条目原文：笔记以 raw/ 原文为准（编辑后立即生效），其余条目用索引完成后的正文，未建好索引时回退到 raw/ 原文副本。 */
    suspend fun itemText(itemId: String): String? = withContext(Dispatchers.IO) {
        val item = dao.item(itemId) ?: return@withContext null
        val fromRaw = if (KnowledgeItemType.fromWire(item.type) == KnowledgeItemType.NOTE) {
            val relative = item.relativePath?.takeIf { it.isNotBlank() }
            if (relative != null) {
                runCatching {
                    val file = rawFile(item.baseId, relative)
                    if (file.exists()) file.readText(Charsets.UTF_8) else null
                }.getOrNull()?.takeIf { it.isNotEmpty() }
            } else null
        } else null
        fromRaw ?: dao.document(itemId)?.text?.takeIf { it.isNotEmpty() }
    }

    override suspend fun listItems(baseId: String): List<KnowledgeItemInfo> =
        dao.items(baseId)
            .filter { it.status != KnowledgeItemStatus.DELETING.wire }
            .map { it.toInfo() }

    override suspend fun itemInfo(itemId: String): KnowledgeItemInfo? =
        dao.item(itemId)?.takeIf { it.status != KnowledgeItemStatus.DELETING.wire }?.toInfo()

    suspend fun itemEntity(itemId: String): KnowledgeItemEntity? = dao.item(itemId)

    suspend fun baseEntity(baseId: String): KnowledgeBaseEntity? = dao.base(baseId)

    suspend fun listChunks(itemId: String): List<KnowledgeChunkEntity> = dao.chunks(itemId)

    suspend fun documentText(itemId: String): String? = dao.document(itemId)?.text

    fun revisionSnapshot(): Long = revisionState.value

    private fun bump() {
        revisionState.value = revisionState.value + 1
    }

    // ====================== 知识库配置 ======================

    suspend fun createBase(
        name: String,
        description: String = "",
        embeddingProviderId: String? = null,
        embeddingModelId: String? = null,
        embeddingDimensions: Int? = null,
        chunkSize: Int = 1024,
        chunkOverlap: Int = 200,
        strategy: ChunkStrategy = ChunkStrategy.STRUCTURED,
        separator: String = "\\n\\n",
        threshold: Double? = null,
        documentCount: Int = 5,
    ): String = withContext(Dispatchers.IO) {
        val cleanName = name.trim().ifEmpty { throw IllegalArgumentException("知识库名称不能为空") }
        val config = normalizeConfig(
            embeddingProviderId, embeddingModelId, embeddingDimensions,
            chunkSize, chunkOverlap, strategy, separator, threshold, documentCount,
        )
        val id = "kb_" + UUID.randomUUID().toString().replace("-", "").take(20)
        val now = System.currentTimeMillis()
        dao.upsertBase(
            KnowledgeBaseEntity(
                id = id,
                name = cleanName.take(80),
                description = description.trim().take(300),
                embeddingProviderId = config.embeddingProviderId,
                embeddingModelId = config.embeddingModelId,
                embeddingDimensions = config.embeddingDimensions,
                rerankProviderId = null,
                rerankModelId = null,
                chunkSize = config.chunkSize,
                chunkOverlap = config.chunkOverlap,
                chunkStrategy = config.strategy.wire,
                chunkSeparator = config.separator,
                threshold = config.threshold,
                documentCount = config.documentCount,
                createdAt = now,
                updatedAt = now,
            ),
        )
        bump()
        id
    }

    data class BaseConfigInput(
        val name: String,
        val description: String = "",
        val embeddingProviderId: String? = null,
        val embeddingModelId: String? = null,
        val embeddingDimensions: Int? = null,
        val chunkSize: Int = 1024,
        val chunkOverlap: Int = 200,
        val strategy: ChunkStrategy = ChunkStrategy.STRUCTURED,
        val separator: String = "\\n\\n",
        val threshold: Double? = null,
        val documentCount: Int = 5,
    )

    /**
     * 更新知识库配置。分块参数或嵌入模型发生变化时立即重建该库派生索引（清空 chunks/terms/embedding 后重新入队）。
     * @return 是否触发了重建
     */
    suspend fun updateBase(baseId: String, input: BaseConfigInput): Boolean = withContext(Dispatchers.IO) {
        val existing = dao.base(baseId) ?: throw IllegalArgumentException("知识库不存在")
        val cleanName = input.name.trim().ifEmpty { throw IllegalArgumentException("知识库名称不能为空") }
        val config = normalizeConfig(
            input.embeddingProviderId, input.embeddingModelId, input.embeddingDimensions,
            input.chunkSize, input.chunkOverlap, input.strategy, input.separator, input.threshold, input.documentCount,
        )
        val derivedChanged = existing.embeddingProviderId != config.embeddingProviderId ||
            existing.embeddingModelId != config.embeddingModelId ||
            existing.embeddingDimensions != config.embeddingDimensions ||
            existing.chunkSize != config.chunkSize ||
            existing.chunkOverlap != config.chunkOverlap ||
            existing.chunkStrategy != config.strategy.wire ||
            existing.chunkSeparator != config.separator
        dao.upsertBase(
            existing.copy(
                name = cleanName.take(80),
                description = input.description.trim().take(300),
                embeddingProviderId = config.embeddingProviderId,
                embeddingModelId = config.embeddingModelId,
                embeddingDimensions = config.embeddingDimensions,
                chunkSize = config.chunkSize,
                chunkOverlap = config.chunkOverlap,
                chunkStrategy = config.strategy.wire,
                chunkSeparator = config.separator,
                threshold = config.threshold,
                documentCount = config.documentCount,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        bump()
        if (derivedChanged && dao.items(baseId).isNotEmpty()) {
            rebuildBase(baseId)
            true
        } else {
            false
        }
    }

    /**
     * 简化知识库的检索配置入口：只改默认库的嵌入模型（三项全空 = 仅关键词检索）。
     * 复用 updateBase：嵌入配置变化会触发整库重建（清空旧索引并按新模型重新向量化）。
     * @return 是否触发了重建
     */
    suspend fun updateVaultEmbedding(providerId: String?, modelId: String?, dimensions: Int?): Boolean {
        val baseId = defaultBaseId()
        return withContext(Dispatchers.IO) {
            val existing = dao.base(baseId) ?: throw IllegalArgumentException("知识库不存在")
            updateBase(
                baseId,
                BaseConfigInput(
                    name = existing.name,
                    description = existing.description,
                    embeddingProviderId = providerId,
                    embeddingModelId = modelId,
                    embeddingDimensions = dimensions,
                    chunkSize = existing.chunkSize,
                    chunkOverlap = existing.chunkOverlap,
                    strategy = ChunkStrategy.fromWire(existing.chunkStrategy),
                    separator = existing.chunkSeparator,
                    threshold = existing.threshold,
                    documentCount = existing.documentCount,
                ),
            )
        }
    }

    suspend fun deleteBase(baseId: String) = withContext(Dispatchers.IO) {
        val base = dao.base(baseId) ?: return@withContext
        dao.items(baseId).forEach { item ->
            itemJobs.remove(item.id)?.cancel()
        }
        dao.deleteBase(baseId)
        runCatching { File(rawRoot, baseId).deleteRecursively() }
        dao.deleteOrphanEmbeddings()
        bump()
    }

    /** 清空全部知识库：知识库、资料、索引、原文文件与无主向量一并删除，返回删除的知识库数量。 */
    suspend fun clearAllBases(): Int = withContext(Dispatchers.IO) {
        val bases = dao.bases()
        if (bases.isEmpty()) return@withContext 0
        bases.forEach { base ->
            dao.items(base.id).forEach { item -> itemJobs.remove(item.id)?.cancel() }
        }
        dao.clearAllBases()
        runCatching { rawRoot.deleteRecursively() }
        bump()
        bases.size
    }

    private data class NormalizedConfig(
        val embeddingProviderId: String?,
        val embeddingModelId: String?,
        val embeddingDimensions: Int?,
        val chunkSize: Int,
        val chunkOverlap: Int,
        val strategy: ChunkStrategy,
        val separator: String,
        val threshold: Double?,
        val documentCount: Int,
    )

    private fun normalizeConfig(
        providerId: String?, modelId: String?, dimensions: Int?,
        chunkSize: Int, chunkOverlap: Int, strategy: ChunkStrategy, separator: String,
        threshold: Double?, documentCount: Int,
    ): NormalizedConfig {
        val cleanProvider = providerId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanModel = modelId?.trim()?.takeIf { it.isNotEmpty() }
        val hasAny = cleanProvider != null || cleanModel != null || dimensions != null
        val hasAll = cleanProvider != null && cleanModel != null && dimensions != null && dimensions > 0
        if (hasAny && !hasAll) throw IllegalArgumentException("嵌入服务商、模型与维度必须同时配置（或全部留空只用关键词检索）")
        val size = chunkSize.coerceIn(128, 8192)
        val overlap = chunkOverlap.coerceIn(0, size - 1)
        val sep = separator.ifBlank { "\\n\\n" }.take(16)
        val count = documentCount.coerceIn(1, 20)
        val cleanThreshold = threshold?.coerceIn(0.0, 1.0)
        return NormalizedConfig(cleanProvider, cleanModel, if (hasAll) dimensions else null, size, overlap, strategy, sep, cleanThreshold, count)
    }

    /** 探测嵌入模型维度（创建/编辑知识库时调用）。 */
    suspend fun probeEmbedding(providerId: String, modelId: String): Result<Int> = runCatching {
        val client = embeddingClient(providerId)
        client.probeDimensions(modelId)
    }

    // ====================== 添加资料 ======================

    override suspend fun addNote(baseId: String, title: String, content: String): String = withContext(Dispatchers.IO) {
        val base = dao.base(baseId) ?: throw IllegalArgumentException("知识库不存在")
        val text = content.trim()
        if (text.isEmpty()) throw IllegalArgumentException("笔记内容不能为空")
        if (text.length > MAX_TEXT_CHARS) throw IllegalArgumentException("笔记正文过长（上限 $MAX_TEXT_CHARS 字符）")
        val cleanTitle = title.trim().ifEmpty { "笔记" }.take(120)
        val relativePath = uniqueRawName(base.id, "note-${sanitizeFileName(cleanTitle)}.md")
        writeRawFile(base.id, relativePath, text.toByteArray(Charsets.UTF_8))
        val now = System.currentTimeMillis()
        val id = newItemId()
        dao.upsertItem(
            KnowledgeItemEntity(
                id = id,
                baseId = base.id,
                type = KnowledgeItemType.NOTE.wire,
                title = cleanTitle,
                source = "笔记",
                relativePath = relativePath,
                status = KnowledgeItemStatus.PROCESSING.wire,
                createdAt = now,
                updatedAt = now,
            ),
        )
        bump()
        enqueueIndex(id)
        id
    }

    /** 原地更新一篇笔记（保留条目 id 与创建时间），并重新入队索引；条目不存在或不是笔记时返回 false。 */
    suspend fun updateNote(itemId: String, title: String, content: String): Boolean = withContext(Dispatchers.IO) {
        val item = dao.item(itemId) ?: return@withContext false
        if (item.type != KnowledgeItemType.NOTE.wire) return@withContext false
        val text = content.trim()
        if (text.isEmpty() || text.length > MAX_TEXT_CHARS) return@withContext false
        val cleanTitle = title.trim().ifEmpty { "笔记" }.take(120)
        val relativePath = item.relativePath?.takeIf { it.isNotBlank() }
            ?: uniqueRawName(item.baseId, "note-${sanitizeFileName(cleanTitle)}.md")
        runCatching { writeRawFile(item.baseId, relativePath, text.toByteArray(Charsets.UTF_8)) }
            .getOrElse { return@withContext false }
        dao.upsertItem(
            item.copy(
                title = cleanTitle,
                relativePath = relativePath,
                status = KnowledgeItemStatus.PROCESSING.wire,
                error = null,
                chunkCount = 0,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        bump()
        enqueueIndex(itemId)
        true
    }

    /**
     * 列表摘要：笔记以 raw/ 原文为准（编辑后即时反映），其余条目用索引后的正文；文件 / 链接未索引时返回 null。
     * 压平空白后取前 [maxChars] 字，避免把整篇原文带进界面状态。
     */
    suspend fun itemExcerpt(itemId: String, maxChars: Int = 180): KnowledgeItemExcerpt? = withContext(Dispatchers.IO) {
        val item = dao.item(itemId) ?: return@withContext null
        val fromRaw = if (KnowledgeItemType.fromWire(item.type) == KnowledgeItemType.NOTE) {
            val relative = item.relativePath?.takeIf { it.isNotBlank() }
            if (relative != null) {
                runCatching {
                    val file = rawFile(item.baseId, relative)
                    if (file.isFile) file.readText(Charsets.UTF_8) else null
                }.getOrNull()?.takeIf { it.isNotEmpty() }
            } else null
        } else null
        val full = fromRaw ?: dao.document(itemId)?.text?.takeIf { it.isNotEmpty() } ?: return@withContext null
        val clean = full.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return@withContext null
        KnowledgeItemExcerpt(excerpt = clean.take(maxChars), totalChars = clean.length)
    }

    /** 重命名任意条目（文件 / 链接也能改标题）；已完成的条目会重新入队索引，让新标题进入分块嵌入。 */
    suspend fun renameItem(itemId: String, title: String): Boolean = withContext(Dispatchers.IO) {
        val item = dao.item(itemId) ?: return@withContext false
        val clean = title.trim().take(120)
        if (clean.isEmpty()) return@withContext false
        if (clean == item.title) return@withContext true
        dao.renameItem(itemId, clean, System.currentTimeMillis())
        bump()
        if (KnowledgeItemStatus.fromWire(item.status) == KnowledgeItemStatus.COMPLETED) {
            runCatching { reindexItem(itemId) }
        }
        true
    }

    override suspend fun addUrl(baseId: String, url: String): String = withContext(Dispatchers.IO) {
        val base = dao.base(baseId) ?: throw IllegalArgumentException("知识库不存在")
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            throw IllegalArgumentException("只支持 http/https 链接")
        }
        val now = System.currentTimeMillis()
        val id = newItemId()
        dao.upsertItem(
            KnowledgeItemEntity(
                id = id,
                baseId = base.id,
                type = KnowledgeItemType.URL.wire,
                title = cleanUrl.take(160),
                source = cleanUrl,
                relativePath = null,
                status = KnowledgeItemStatus.PREPARING.wire,
                createdAt = now,
                updatedAt = now,
            ),
        )
        bump()
        enqueueIndex(id)
        id
    }

    /** 通过 SAF Uri 导入文件：复制进 raw/ 后异步入队解析。 */
    suspend fun importFile(baseId: String, uri: Uri): String = withContext(Dispatchers.IO) {
        val base = dao.base(baseId) ?: throw IllegalArgumentException("知识库不存在")
        val resolver = appContext.contentResolver
        var displayName = ""
        var sizeBytes = -1L
        var mimeType: String? = null
        runCatching { resolver.getType(uri) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { mimeType = it }
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                }
            }
        }
        if (displayName.isBlank()) {
            val rawSegment = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
            displayName = runCatching { java.net.URLDecoder.decode(rawSegment, "UTF-8") }.getOrDefault(rawSegment).ifBlank { "file" }
        }
        if (sizeBytes > MAX_FILE_BYTES) throw IllegalArgumentException("文件过大（上限 ${MAX_FILE_BYTES / 1024 / 1024}MB）")
        val bytes = try {
            resolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_FILE_BYTES) throw IllegalArgumentException("文件过大（上限 ${MAX_FILE_BYTES / 1024 / 1024}MB）")
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (e: SecurityException) {
            throw IllegalArgumentException("无法读取所选文件（没有读取权限），请换一个文件管理器重试", e)
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException("读取文件失败：${e.message ?: "文件可能已被移动或删除"}", e)
        } ?: throw IllegalArgumentException("无法读取所选文件")
        val cleanTitle = normalizeImportedName(displayName, mimeType)
        val relativePath = uniqueRawName(base.id, sanitizeFileName(cleanTitle))
        writeRawFile(base.id, relativePath, bytes)
        val now = System.currentTimeMillis()
        val id = newItemId()
        dao.upsertItem(
            KnowledgeItemEntity(
                id = id,
                baseId = base.id,
                type = KnowledgeItemType.FILE.wire,
                title = cleanTitle,
                source = cleanTitle,
                relativePath = relativePath,
                status = KnowledgeItemStatus.PROCESSING.wire,
                createdAt = now,
                updatedAt = now,
            ),
        )
        bump()
        enqueueIndex(id)
        id
    }

    /** 导入文件名：去掉路径分隔符与控制字符，扩展名缺失时按 MIME 补上；过长时截断主名而不是把 ".pdf" 截掉。 */
    private fun normalizeImportedName(displayName: String, mimeType: String?): String {
        val cleaned = displayName.trim()
            .replace(Regex("[\\\\/\\u0000-\\u001f]"), "_")
            .trim('.')
            .ifEmpty { "file" }
        val ext = AttachmentTextRules.extensionOf(cleaned)
        val named = if (ext.isEmpty()) {
            val guessed = extensionForMime(mimeType)
            if (guessed != null) "$cleaned.$guessed" else cleaned
        } else {
            cleaned
        }
        return truncateKeepExtension(named, 160)
    }

    private fun truncateKeepExtension(name: String, max: Int): String {
        if (name.length <= max) return name
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || name.length - dot > 12) return name.take(max)
        val keep = (max - (name.length - dot)).coerceAtLeast(1)
        return name.substring(0, keep) + name.substring(dot)
    }

    private fun extensionForMime(mimeType: String?): String? {
        val mime = mimeType?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        return when (mime) {
            "application/pdf" -> "pdf"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            "text/markdown", "text/x-markdown" -> "md"
            "text/html" -> "html"
            "text/plain" -> "txt"
            "text/csv" -> "csv"
            "application/json" -> "json"
            else -> null
        }
    }

    override suspend fun deleteItem(itemId: String) = withContext(Dispatchers.IO) {
        val item = dao.item(itemId) ?: return@withContext
        dao.updateItemStatus(itemId, KnowledgeItemStatus.DELETING.wire, null, System.currentTimeMillis())
        bump()
        itemJobs.remove(itemId)?.cancel()
        scope.launch { cleanupDeletedItem(itemId) }
        Unit
    }

    override suspend fun reindexItem(itemId: String) = withContext(Dispatchers.IO) {
        val item = dao.item(itemId) ?: throw IllegalArgumentException("资料不存在")
        val status = KnowledgeItemStatus.fromWire(item.status)
        if (status.isActive || status == KnowledgeItemStatus.DELETING) {
            throw IllegalStateException("正在处理中的资料不能重新索引")
        }
        val now = System.currentTimeMillis()
        dao.upsertItem(item.copy(status = KnowledgeItemStatus.PROCESSING.wire, error = null, chunkCount = 0, updatedAt = now))
        bump()
        enqueueIndex(itemId)
        Unit
    }

    /**
     * 刷新网页链接资料：重新联网抓取并覆盖 raw/ 快照、更新标题，随后重新索引。
     * 抓取失败时不破坏旧索引：恢复刷新前的状态并把失败原因抛给界面提示。
     */
    suspend fun refreshUrlItem(itemId: String): String = withContext(Dispatchers.IO) {
        val item = dao.item(itemId) ?: throw IllegalArgumentException("资料不存在")
        if (KnowledgeItemType.fromWire(item.type) != KnowledgeItemType.URL) {
            throw IllegalArgumentException("只有网页链接支持刷新")
        }
        val status = KnowledgeItemStatus.fromWire(item.status)
        if (status.isActive || status == KnowledgeItemStatus.DELETING) {
            throw IllegalStateException("正在处理中的资料不能刷新")
        }
        val base = dao.base(item.baseId) ?: throw IllegalStateException("知识库不存在")
        updateItemStatus(item, KnowledgeItemStatus.PREPARING, null)
        bump()
        try {
            val page = fetcher.fetch(item.source, maxChars = MAX_TEXT_CHARS, timeoutSec = 30)
            val relativePath = item.relativePath?.takeIf { it.isNotBlank() }
                ?: uniqueRawName(base.id, "url-${sanitizeFileName(page.title.ifBlank { "link" })}.md")
            writeRawFile(base.id, relativePath, urlSnapshot(page).toByteArray(Charsets.UTF_8))
            val now = System.currentTimeMillis()
            dao.upsertItem(
                item.copy(
                    title = page.title.trim().takeIf { it.isNotBlank() }?.take(160) ?: item.title,
                    relativePath = relativePath,
                    status = KnowledgeItemStatus.PROCESSING.wire,
                    error = null,
                    chunkCount = 0,
                    updatedAt = now,
                ),
            )
            bump()
            enqueueIndex(itemId)
            page.title.trim()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = (e.message ?: e.javaClass.simpleName).take(400)
            // 刷新失败保留旧快照与旧索引：状态回到刷新前（仍是已完成时旧分块可继续召回）。
            dao.updateItemStatus(itemId, item.status, item.error, System.currentTimeMillis())
            bump()
            throw IllegalStateException(message)
        }
    }

    private suspend fun rebuildBase(baseId: String) = withContext(Dispatchers.IO) {
        val base = dao.base(baseId) ?: return@withContext
        vlog("rebuild base=${base.id} name=${base.name}")
        val mutex = mutexFor(baseId)
        val toReindex = mutex.withLock {
            dao.items(base.id).forEach { itemJobs.remove(it.id)?.cancel() }
            dao.deleteTermsByBase(baseId)
            dao.deleteChunksByBase(baseId)
            dao.deleteOrphanEmbeddings()
            val items = dao.items(baseId).filter { it.status != KnowledgeItemStatus.DELETING.wire }
            val now = System.currentTimeMillis()
            items.map { item ->
                dao.upsertItem(item.copy(status = KnowledgeItemStatus.PROCESSING.wire, error = null, chunkCount = 0, updatedAt = now))
                item.id
            }
        }
        bump()
        toReindex.forEach { enqueueIndex(it) }
    }

    // ====================== 索引器 ======================

    private fun mutexFor(baseId: String): Mutex = baseMutexes.computeIfAbsent(baseId) { Mutex() }

    private fun enqueueIndex(itemId: String) {
        val existing = itemJobs[itemId]
        if (existing?.isActive == true) return
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            runIndexJob(itemId)
        }
        itemJobs[itemId] = job
        job.invokeOnCompletion {
            if (itemJobs[itemId] === job) itemJobs.remove(itemId)
        }
        job.start()
    }

    private suspend fun runIndexJob(itemId: String) {
        val initial = dao.item(itemId) ?: return
        val mutex = mutexFor(initial.baseId)
        mutex.withLock {
            val item = dao.item(itemId) ?: return
            if (item.status == KnowledgeItemStatus.DELETING.wire) return
            try {
                indexLocked(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = (e.message ?: e.javaClass.simpleName).take(400)
                dao.updateItemStatus(itemId, KnowledgeItemStatus.FAILED.wire, message, System.currentTimeMillis())
                vlog("index failed item=$itemId: $message")
            }
            bump()
        }
    }

    private suspend fun indexLocked(initial: KnowledgeItemEntity) {
        val base = dao.base(initial.baseId) ?: throw IllegalStateException("知识库不存在")
        var item = initial
        val type = KnowledgeItemType.fromWire(item.type)

        // 1) 确保 raw/ 快照存在（链接资料首次抓取）
        var relativePath = item.relativePath
        if (relativePath.isNullOrBlank()) {
            if (type == KnowledgeItemType.URL) {
                updateItemStatus(item, KnowledgeItemStatus.PREPARING, null)
                val page = fetcher.fetch(item.source, maxChars = MAX_TEXT_CHARS, timeoutSec = 30)
                val snapshot = urlSnapshot(page)
                val name = uniqueRawName(base.id, "url-${sanitizeFileName(page.title.ifBlank { "link" })}.md")
                writeRawFile(base.id, name, snapshot.toByteArray(Charsets.UTF_8))
                relativePath = name
                item = item.copy(
                    title = page.title.trim().takeIf { it.isNotBlank() }?.take(160) ?: item.title,
                    relativePath = name,
                    updatedAt = System.currentTimeMillis(),
                )
                dao.upsertItem(item)
            } else {
                throw IllegalStateException("资料原文快照丢失，请删除后重新添加")
            }
        }

        // 2) 读取原文并规范化
        updateItemStatus(item, KnowledgeItemStatus.READING, null)
        val rawText = readRawText(base, item, relativePath)
        val text = normalizeExtractedText(rawText)
        if (text.isBlank()) throw IllegalStateException("未提取到可索引文本")
        if (text.length > MAX_TEXT_CHARS) throw IllegalStateException("正文超过上限（$MAX_TEXT_CHARS 字符）")

        // 3) 分块
        val options = SplitOptions(
            chunkSize = base.chunkSize,
            chunkOverlap = base.chunkOverlap,
            separator = base.chunkSeparator,
            strategy = ChunkStrategy.fromWire(base.chunkStrategy),
        )
        val chunked = KnowledgeChunker.chunkDocuments(listOf(text), options)
        if (chunked.chunks.isEmpty()) throw IllegalStateException("未提取到可索引文本")
        val contentHash = sha256Hex(text)
        val now = System.currentTimeMillis()

        // 4) 嵌入（可选）：先算好再落库，失败时不覆盖旧索引
        val usesEmbedding = base.usesEmbedding()
        val embeddingModelId = base.embeddingModelId?.trim().orEmpty()
        val dimensions = base.embeddingDimensions ?: 0
        val chunkTexts = chunked.chunks.map { spec -> chunked.contentText.substring(spec.charStart, spec.charEnd) }
        // 嵌入文本带上资料标题（类似工具检索把工具名 / 关键词一起嵌入）：标题里的信息也能进入语义召回。
        val embeddingTexts = if (usesEmbedding) chunkTexts.map { chunkText -> embeddingText(item.title, chunkText) } else emptyList()
        val embeddingHashes = if (usesEmbedding) {
            embeddingTexts.map { text -> embeddingId(embeddingModelId, text) }
        } else {
            emptyList()
        }

        val vectorEntities = ArrayList<KnowledgeEmbeddingEntity>()
        if (usesEmbedding) {
            updateItemStatus(item, KnowledgeItemStatus.EMBEDDING, null)
            val client = embeddingClient(base.embeddingProviderId)
            val uniqueTexts = LinkedHashMap<String, String>()
            embeddingTexts.forEachIndexed { index, text ->
                val hash = embeddingHashes[index]
                if (!uniqueTexts.containsKey(hash)) uniqueTexts[hash] = text
            }
            val entries = uniqueTexts.entries.toList()
            // 复用已有向量：embeddingId 只由「嵌入模型 + 标题 + 分块正文」决定，内容没变的分块（重新索引、
            // 中断后重跑、同库多条目共用文本）直接复用库里的向量，只对缺失 / 内容变化的分块请求嵌入接口。
            val reusable = HashMap<String, KnowledgeEmbeddingEntity>()
            entries.map { it.key }.chunked(EMBEDDING_LOOKUP_BATCH).forEach { ids ->
                runCatching { dao.embeddingsByIds(ids) }.getOrDefault(emptyList()).forEach { row ->
                    if (row.modelId == embeddingModelId && row.dimensions == dimensions) reusable[row.id] = row
                }
            }
            val missing = ArrayList<Map.Entry<String, String>>()
            for (entry in entries) {
                if (!reusable.containsKey(entry.key)) missing += entry
            }
            val reusedCount = entries.size - missing.size
            if (reusedCount > 0) vlog("reuse embeddings base=${base.id}: $reusedCount/${entries.size} (model=$embeddingModelId)")
            var cursor = 0
            while (cursor < missing.size) {
                val batch = missing.subList(cursor, minOf(cursor + EMBED_BATCH_SIZE, missing.size))
                val vectors = client.embed(embeddingModelId, batch.map { it.value })
                if (vectors.size != batch.size) throw EmbeddingException("嵌入响应条数不匹配")
                vectors.forEachIndexed { i, vector ->
                    if (vector.size != dimensions) {
                        throw EmbeddingException("嵌入维度不匹配：知识库配置为 $dimensions 维，服务返回 ${vector.size} 维，请检查嵌入模型或重建知识库")
                    }
                    val normalized = OpenAiEmbeddingClient.normalize(vector)
                    vectorEntities += KnowledgeEmbeddingEntity(
                        id = batch[i].key,
                        modelId = embeddingModelId,
                        dimensions = dimensions,
                        vector = OpenAiEmbeddingClient.encodeVector(normalized),
                    )
                }
                cursor += EMBED_BATCH_SIZE
            }
        }

        // 5) 写入派生索引（正文 + chunks + terms + embeddings）
        dao.upsertDocument(
            KnowledgeDocumentEntity(
                itemId = item.id,
                baseId = base.id,
                text = chunked.contentText,
                contentHash = contentHash,
                updatedAt = now,
            ),
        )
        dao.deleteTermsByItem(item.id)
        dao.deleteChunks(item.id)
        val chunkEntities = chunked.chunks.mapIndexed { index, spec ->
            KnowledgeChunkEntity(
                id = chunkId(item.id, contentHash, spec),
                baseId = base.id,
                itemId = item.id,
                unitIndex = spec.unitIndex,
                charStart = spec.charStart,
                charEnd = spec.charEnd,
                tokenCount = spec.tokenCount,
                embeddingHash = if (usesEmbedding) embeddingHashes[index] else null,
            )
        }
        dao.insertChunks(chunkEntities)
        chunkEntities.forEach { chunk ->
            val body = chunked.contentText.substring(chunk.charStart, chunk.charEnd)
            val freqs = KnowledgeTokenizer.termFrequencies(body)
            if (freqs.isNotEmpty()) {
                dao.insertTerms(
                    freqs.map { (term, tf) ->
                        KnowledgeTermEntity(chunkId = chunk.id, term = term, baseId = base.id, tf = tf)
                    },
                )
            }
        }
        if (vectorEntities.isNotEmpty()) {
            dao.upsertEmbeddings(vectorEntities)
        }
        dao.deleteOrphanEmbeddings()
        dao.completeItem(item.id, KnowledgeItemStatus.COMPLETED.wire, null, chunkEntities.size, System.currentTimeMillis())
    }

    private suspend fun updateItemStatus(item: KnowledgeItemEntity, status: KnowledgeItemStatus, error: String?) {
        dao.updateItemStatus(item.id, status.wire, error, System.currentTimeMillis())
    }

    /** 网页正文快照：标题 + 来源链接 + 抽取正文（写入 raw/ 后由索引器按 Markdown 文本切块）。 */
    private fun urlSnapshot(page: WebPageFetcher.FetchedPage): String = buildString {
        if (page.title.isNotBlank()) append("# ").append(page.title.trim()).append("\n\n")
        append("来源：").append(page.url).append("\n\n")
        append(page.text.trim())
    }

    private suspend fun readRawText(base: KnowledgeBaseEntity, item: KnowledgeItemEntity, relativePath: String): String {
        val file = rawFile(base.id, relativePath)
        if (!file.isFile) throw IllegalStateException("找不到资料原文快照")
        val type = KnowledgeItemType.fromWire(item.type)
        if (type == KnowledgeItemType.NOTE || type == KnowledgeItemType.URL) {
            return file.readText(Charsets.UTF_8)
        }
        val bytes = file.readBytes()
        return when (detectFileKind(item.title, bytes)) {
            FileKind.HTML -> {
                val html = AttachmentTextRules.decodeText(bytes) ?: throw IllegalStateException("无法解码 HTML 文件")
                HtmlExtractor.extract(html).text
            }
            FileKind.DOCX -> AttachmentTextRules.extractDocxText(bytes)
                ?: throw IllegalStateException("无法解析 DOCX 文件（文件可能已损坏，或不是真正的 Word 文档）")
            FileKind.XLSX -> AttachmentTextRules.extractXlsxText(bytes)?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("未能从 XLSX 读取工作表文本（文件可能为空或已损坏）")
            FileKind.PPTX -> AttachmentTextRules.extractPptxText(bytes)?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("未能从 PPTX 读取幻灯片文本（文件可能为空或已损坏）")
            FileKind.PDF -> {
                // PDF 复用聊天附件的现成提取器（纯 JVM，无额外依赖）；只支持带文本层的版本。
                val text = AttachmentTextRules.extractPdfText(bytes)
                if (text.isNullOrBlank()) {
                    throw IllegalStateException("PDF 未提取到文本层：可能是扫描版 / 纯图片 PDF（暂不支持 OCR），可先转成图片或复制文字后再导入")
                }
                text
            }
            FileKind.TEXT -> AttachmentTextRules.decodeText(bytes)
                ?: throw IllegalStateException("文件不是可解码的文本（可能是二进制文件）")
            FileKind.UNKNOWN -> {
                val ext = AttachmentTextRules.extensionOf(item.title)
                throw IllegalStateException("暂不支持该文件类型（.${ext.ifEmpty { "?" }}）；目前支持文本类、Markdown、代码、HTML、DOCX、XLSX、PPTX 与 PDF（文本层）")
            }
        }
    }

    private enum class FileKind { TEXT, HTML, DOCX, XLSX, PPTX, PDF, UNKNOWN }

    /**
     * 判断导入文件的真实类型：先看扩展名，扩展名缺失 / 不认识时再看内容头。
     * SAF 返回的文件名可能没有后缀，或只拿得到 application/octet-stream，只看扩展名会误判成「不是可解码的文本」。
     */
    private fun detectFileKind(title: String, bytes: ByteArray): FileKind {
        val ext = AttachmentTextRules.extensionOf(title)
        val byExtension = when {
            ext == "html" || ext == "htm" || ext == "xhtml" -> FileKind.HTML
            ext == "docx" -> FileKind.DOCX
            ext == "xlsx" -> FileKind.XLSX
            ext == "pptx" -> FileKind.PPTX
            ext == "pdf" -> FileKind.PDF
            ext.isNotEmpty() && AttachmentTextRules.isTextLike(title, "") -> FileKind.TEXT
            else -> null
        }
        if (byExtension != null) return byExtension
        // 扩展名缺失或不认识：看文件头（%PDF- / zip 里的 OOXML 结构 / HTML / 可解码文本）。
        if (bytes.startsWithAscii("%PDF-")) return FileKind.PDF
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() && bytes[2] == 3.toByte() && bytes[3] == 4.toByte()) {
            val entries = zipEntryNames(bytes)
            if ("word/document.xml" in entries) return FileKind.DOCX
            if ("xl/workbook.xml" in entries) return FileKind.XLSX
            if ("ppt/presentation.xml" in entries) return FileKind.PPTX
            return FileKind.UNKNOWN
        }
        val decoded = AttachmentTextRules.decodeText(bytes)
        val head = decoded?.trimStart()?.take(512)?.lowercase().orEmpty()
        if (head.startsWith("<!doctype html") || head.startsWith("<html") || head.contains("<html")) return FileKind.HTML
        if (decoded != null && (ext.isEmpty() || AttachmentTextRules.isTextLike(title, ""))) return FileKind.TEXT
        return FileKind.UNKNOWN
    }

    private fun ByteArray.startsWithAscii(prefix: String): Boolean {
        if (size < prefix.length) return false
        for (i in prefix.indices) {
            if (this[i] != prefix[i].code.toByte()) return false
        }
        return true
    }

    private fun zipEntryNames(bytes: ByteArray): Set<String> = runCatching {
        val names = HashSet<String>()
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                names += entry.name
                if (names.size > 64) break
                entry = zip.nextEntry
            }
        }
        names
    }.getOrDefault(emptySet())

    private fun normalizeExtractedText(raw: String): String = raw
        .removePrefix("\uFEFF")
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace(Regex("\n{4,}"), "\n\n\n")
        .trim()

    private suspend fun cleanupDeletedItem(itemId: String) {
        val item = dao.item(itemId) ?: return
        val mutex = mutexFor(item.baseId)
        mutex.withLock {
            val current = dao.item(itemId) ?: return
            if (current.status != KnowledgeItemStatus.DELETING.wire) return
            runCatching { dao.deleteTermsByItem(itemId) }
            runCatching { dao.deleteChunks(itemId) }
            runCatching { dao.deleteDocument(itemId) }
            current.relativePath?.let { rel -> runCatching { rawFile(current.baseId, rel).delete() } }
            runCatching { dao.deleteItemRow(itemId) }
            runCatching { dao.deleteOrphanEmbeddings() }
        }
        bump()
    }

    /** 冷启动恢复：把上次中断在处理中的条目置为 failed，并继续清理 deleting 残留。 */
    suspend fun recoverInterrupted() {
        if (recovered) return
        recovered = true
        val now = System.currentTimeMillis()
        dao.activeItems().forEach { item ->
            dao.updateItemStatus(item.id, KnowledgeItemStatus.FAILED.wire, ERROR_INTERRUPTED, now)
        }
        dao.deletingItems().forEach { item -> cleanupDeletedItem(item.id) }
        bump()
    }

    // ====================== 检索 ======================

    override suspend fun search(baseIds: List<String>, query: String, topK: Int): List<KnowledgeHit> {
        val cleanQuery = query.trim().take(MAX_QUERY_CHARS)
        if (cleanQuery.isEmpty() || baseIds.isEmpty()) return emptyList()
        val bases = baseIds.distinct().mapNotNull { dao.base(it) }
        if (bases.isEmpty()) return emptyList()
        val knowledgeSettings = settingsProvider().knowledge.clamped()
        val limit = if (topK in 1..20) topK else knowledgeSettings.defaultTopK
        val minScore = knowledgeSettings.minScore.toDouble()
        val allHits = ArrayList<KnowledgeHit>()
        for (base in bases) {
            allHits += searchSingleBase(base, cleanQuery, limit, minScore)
        }
        if (allHits.isEmpty()) return emptyList()
        // 各库分数都是同一套 [0,1] 混合相关度，可直接按相关度合并，不再做跨库 RRF。
        return allHits
            .sortedWith(compareByDescending<KnowledgeHit> { it.score }.thenBy { it.chunkId })
            .take(limit)
            .mapIndexed { index, hit -> hit.copy(rank = index + 1) }
    }

    private suspend fun searchSingleBase(
        base: KnowledgeBaseEntity,
        query: String,
        topK: Int,
        minScore: Double,
    ): List<KnowledgeHit> {
        val completedItems = dao.items(base.id).filter { it.status == KnowledgeItemStatus.COMPLETED.wire }
        if (completedItems.isEmpty()) return emptyList()
        val itemById = completedItems.associateBy { it.id }
        val allChunks = dao.chunksByBase(base.id).filter { it.itemId in itemById }
        if (allChunks.isEmpty()) return emptyList()
        val chunkById = allChunks.associateBy { it.id }

        val queryTerms = KnowledgeScorer.meaningfulTerms(KnowledgeTokenizer.queryTerms(query))
        val singleNeedle = KnowledgeTokenizer.singleCjkNeedle(query)
        if (queryTerms.isEmpty() && singleNeedle == null && !base.usesEmbedding()) return emptyList()

        // ---- 关键词路：BM25 原始分（+ 标题命中加分）→ 饱和成 [0,1] ----
        val keywordRaw = HashMap<String, Double>()
        if (queryTerms.isNotEmpty()) {
            val postings = dao.postings(base.id, queryTerms).filter { it.chunkId in chunkById }
            val postingsByTerm = postings.groupBy { it.term }.mapValues { (_, list) ->
                list.map { Bm25.Posting(it.chunkId, it.tf) }
            }
            val dfByTerm = postings.groupBy { it.term }.mapValues { (_, list) -> list.map { it.chunkId }.distinct().size }
            val lengths = chunkById.mapValues { it.value.tokenCount }
            val avg = lengths.values.average().takeIf { it.isFinite() && it > 0 } ?: 1.0
            keywordRaw.putAll(
                Bm25.score(
                    queryTerms = queryTerms,
                    docCount = allChunks.size,
                    docLengths = lengths,
                    postingsByTerm = postingsByTerm,
                    dfByTerm = dfByTerm,
                    avgDocLength = avg,
                ),
            )
        } else if (singleNeedle != null) {
            // 单个 CJK 字的 LIKE 回退：直接在已完成资料的全文里找出现位置
            val docs = dao.documents(base.id).filter { it.itemId in itemById }.associateBy { it.itemId }
            val chunksByItem = allChunks.groupBy { it.itemId }
            for ((itemId, doc) in docs) {
                val haystack = doc.text.lowercase(Locale.ROOT)
                var from = 0
                while (true) {
                    val pos = haystack.indexOf(singleNeedle, from)
                    if (pos < 0) break
                    val owner = chunksByItem[itemId]?.firstOrNull { pos in it.charStart until it.charEnd }
                    if (owner != null) keywordRaw[owner.id] = (keywordRaw[owner.id] ?: 0.0) + 1.0
                    from = pos + singleNeedle.length
                }
            }
        }
        // 标题命中只给正文也有关键词证据的片段加分，避免整篇无关片段靠标题分一起冒出来。
        val titleBonusByItem = HashMap<String, Double>()
        if (queryTerms.isNotEmpty()) {
            for ((itemId, item) in itemById) {
                val bonus = KnowledgeScorer.titleBonus(item.title, queryTerms)
                if (bonus > 0.0) titleBonusByItem[itemId] = bonus
            }
        }
        val keywordScores = HashMap<String, Double>(keywordRaw.size)
        for ((chunkId, raw) in keywordRaw) {
            if (raw <= 0.0) continue
            val chunk = chunkById[chunkId] ?: continue
            val withTitle = raw + (titleBonusByItem[chunk.itemId] ?: 0.0)
            keywordScores[chunkId] = KnowledgeScorer.keywordScore(withTitle)
        }

        // ---- 向量路：查询向量带缓存；嵌入失败不阻断检索，降级为纯关键词 ----
        var vectorScores: Map<String, Double> = emptyMap()
        var vectorFallback: String? = null
        var vectorReady = false
        if (base.usesEmbedding()) {
            try {
                val dimensions = base.embeddingDimensions ?: 0
                val queryVector = queryVector(base, query)
                if (queryVector.size != dimensions) {
                    throw EmbeddingException("嵌入维度不匹配：知识库配置为 $dimensions 维，服务返回 ${queryVector.size} 维，请检查嵌入模型")
                }
                val rows = dao.chunkVectors(base.id).filter { it.chunkId in chunkById }
                val chunkVectors = decodedChunkVectors(base.id, rows)
                val scored = HashMap<String, Double>(chunkVectors.size)
                for ((chunkId, vector) in chunkVectors) {
                    if (vector.size != queryVector.size) continue
                    scored[chunkId] = KnowledgeScorer.vectorScore(OpenAiEmbeddingClient.cosine(queryVector, vector))
                }
                vectorScores = scored
                vectorReady = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vectorFallback = (e.message ?: e.javaClass.simpleName).take(120)
                vlog("vector recall failed base=${base.id}, fallback to keyword: ${e.message}")
            }
        }

        // ---- 加权融合 + 阈值过滤：相关度 = 0.72 向量 + 0.28 关键词（无向量分时只取关键词分）----
        val candidateIds = LinkedHashSet<String>(keywordScores.keys)
        for (chunkId in vectorScores.keys) {
            if (chunkId in chunkById) candidateIds += chunkId
        }
        val scoredChunks = ArrayList<Pair<String, Double>>(candidateIds.size)
        for (chunkId in candidateIds) {
            val keyword = keywordScores[chunkId] ?: 0.0
            val vector = if (vectorReady) vectorScores[chunkId] ?: 0.0 else null
            val relevance = KnowledgeScorer.hybridScore(vector, keyword)
            if (relevance <= 0.0 || relevance < minScore) continue
            scoredChunks += chunkId to relevance
        }
        scoredChunks.sortWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })

        val docs = HashMap<String, KnowledgeDocumentEntity?>()
        val chunksPerItem = HashMap<String, Int>()
        val results = ArrayList<KnowledgeHit>()
        for ((chunkId, relevance) in scoredChunks) {
            if (results.size >= topK) break
            val chunk = chunkById[chunkId] ?: continue
            val item = itemById[chunk.itemId] ?: continue
            if ((chunksPerItem[item.id] ?: 0) >= MAX_CHUNKS_PER_ITEM) continue
            val doc = docs.getOrPut(item.id) { dao.document(item.id) } ?: continue
            val start = chunk.charStart.coerceIn(0, doc.text.length)
            val end = chunk.charEnd.coerceIn(start, doc.text.length)
            val body = doc.text.substring(start, end)
            if (body.isBlank()) continue
            chunksPerItem[item.id] = (chunksPerItem[item.id] ?: 0) + 1
            results += KnowledgeHit(
                baseId = base.id,
                baseName = base.name,
                itemId = item.id,
                chunkId = chunk.id,
                unitIndex = chunk.unitIndex,
                title = item.title,
                source = item.source,
                content = body,
                score = relevance,
                scoreKind = ScoreKind.RELEVANCE,
                rank = results.size + 1,
                retrievalMode = if (vectorReady) KnowledgeRetrievalMode.HYBRID else KnowledgeRetrievalMode.KEYWORD,
                vectorFallback = vectorFallback,
            )
        }
        return results
    }

    /** 取查询向量（命中 LRU 缓存则不请求嵌入接口）；返回已 L2 归一化的向量。 */
    private suspend fun queryVector(base: KnowledgeBaseEntity, query: String): FloatArray {
        val modelId = base.embeddingModelId?.trim().orEmpty()
        val cacheKey = "${base.embeddingProviderId}|$modelId|${base.embeddingDimensions}|$query"
        synchronized(queryVectorCache) { queryVectorCache[cacheKey] }?.let { return it }
        val client = embeddingClient(base.embeddingProviderId)
        val raw = client.embed(modelId, listOf(query)).firstOrNull()
            ?: throw EmbeddingException("嵌入服务返回了空结果")
        val normalized = OpenAiEmbeddingClient.normalize(raw)
        synchronized(queryVectorCache) { queryVectorCache[cacheKey] = normalized }
        return normalized
    }

    /** 分块向量解码缓存：同一次索引快照内重复召回不再逐个解码。 */
    private fun decodedChunkVectors(baseId: String, rows: List<ChunkVectorRow>): Map<String, FloatArray> {
        val revision = revisionSnapshot()
        synchronized(vectorCacheLock) {
            val cached = vectorSnapshot
            if (cached != null && cached.baseId == baseId && cached.revision == revision) return cached.vectors
        }
        val decoded = HashMap<String, FloatArray>(rows.size)
        for (row in rows) {
            val vector = OpenAiEmbeddingClient.decodeVector(row.vector)
            if (vector.isNotEmpty() && vector.size == row.dimensions) decoded[row.chunkId] = vector
        }
        synchronized(vectorCacheLock) { vectorSnapshot = VectorSnapshot(baseId, revision, decoded) }
        return decoded
    }

    override suspend fun readDocument(itemId: String, offset: Int, limit: Int): DocumentSlice? {
        val item = dao.item(itemId) ?: return null
        if (item.status != KnowledgeItemStatus.COMPLETED.wire) return null
        val doc = dao.document(itemId) ?: return null
        val start = offset.coerceIn(0, doc.text.length)
        val end = (start + limit.coerceIn(1, 12000)).coerceAtMost(doc.text.length)
        return DocumentSlice(
            baseId = item.baseId,
            itemId = item.id,
            title = item.title,
            text = doc.text.substring(start, end),
            offset = start,
            totalChars = doc.text.length,
        )
    }

    override suspend fun grepDocument(itemId: String, pattern: String, maxMatches: Int): List<GrepMatch> {
        val item = dao.item(itemId) ?: return emptyList()
        if (item.status != KnowledgeItemStatus.COMPLETED.wire) return emptyList()
        val doc = dao.document(itemId) ?: return emptyList()
        val regex = try {
            Regex(pattern)
        } catch (e: Exception) {
            throw IllegalArgumentException("正则表达式语法错误：${e.message ?: ""}")
        }
        val matches = ArrayList<GrepMatch>()
        var lineStart = 0
        var lineNumber = 1
        for (line in doc.text.lineSequence()) {
            if (matches.size >= maxMatches) break
            if (regex.containsMatchIn(line)) {
                matches += GrepMatch(line = lineNumber, charStart = lineStart, text = line.trim().take(500))
            }
            lineStart += line.length + 1
            lineNumber += 1
        }
        return matches
    }

    // ====================== 嵌入客户端 ======================

    private fun embeddingClient(providerId: String?): OpenAiEmbeddingClient {
        val provider = settingsProvider().providers.firstOrNull { it.id == providerId }
            ?: throw EmbeddingException("找不到嵌入服务商，请在知识库设置里重新选择服务商")
        if (provider.baseUrl.isBlank()) throw EmbeddingException("嵌入服务商的 Base URL 为空，请先在设置里补全")
        return OpenAiEmbeddingClient(
            baseUrl = provider.baseUrl,
            apiKey = provider.apiKey,
            customHeaders = provider.customHeaders,
            client = httpClient,
        )
    }

    // ====================== 工具检索复用的嵌入配置 ======================

    /**
     * 工具检索（Tool Retrieval）复用的嵌入模型：取第一个配置了嵌入模型（向量维度 > 0）
     * 且对应服务商仍存在、Base URL 非空的知识库。都没有时返回 null，工具检索走关键词回退。
     */
    suspend fun toolEmbeddingConfig(): ToolEmbeddingConfig? {
        val bases = runCatching { listAllBases() }.getOrDefault(emptyList())
        for (base in bases) {
            val providerId = base.embeddingProviderId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val modelId = base.embeddingModelId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val dimensions = base.embeddingDimensions ?: 0
            if (dimensions <= 0) continue
            val provider = settingsProvider().providers.firstOrNull { it.id == providerId } ?: continue
            if (provider.baseUrl.isBlank()) continue
            return ToolEmbeddingConfig(
                providerId = providerId,
                providerName = provider.name,
                modelId = modelId,
                dimensions = dimensions,
            )
        }
        return null
    }

    /** 用工具检索复用的知识库嵌入配置批量嵌入，并校验返回维度。 */
    suspend fun embedForToolRetrieval(config: ToolEmbeddingConfig, texts: List<String>): List<FloatArray> {
        val client = embeddingClient(config.providerId)
        val vectors = client.embed(config.modelId, texts)
        val mismatch = vectors.firstOrNull { it.size != config.dimensions }
        if (mismatch != null) {
            throw EmbeddingException(
                "嵌入维度不匹配：工具检索复用的知识库配置为 ${config.dimensions} 维，服务返回 ${mismatch.size} 维，请检查嵌入模型",
            )
        }
        return vectors
    }

    // ====================== 文件工具 ======================

    private fun rawDir(baseId: String): File = File(rawRoot, "$baseId/raw")

    private fun rawFile(baseId: String, relativePath: String): File {
        val dir = rawDir(baseId)
        val file = File(dir, relativePath)
        val canonicalDir = dir.canonicalFile
        val canonicalFile = file.canonicalFile
        require(canonicalFile.path.startsWith(canonicalDir.path + File.separator)) { "非法资料路径" }
        return canonicalFile
    }

    private fun writeRawFile(baseId: String, relativePath: String, bytes: ByteArray) {
        val dir = rawDir(baseId)
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("无法创建知识库存储目录")
        val file = rawFile(baseId, relativePath)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }

    private fun uniqueRawName(baseId: String, name: String): String {
        val dir = rawDir(baseId)
        val baseName = sanitizeFileName(name).take(120).ifEmpty { "file" }
        if (!File(dir, baseName).exists()) return baseName
        val dot = baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val ext = if (dot > 0) baseName.substring(dot) else ""
        var index = 1
        while (true) {
            val candidate = "${stem}_$index$ext"
            if (!File(dir, candidate).exists()) return candidate
            index += 1
        }
    }

    private fun sanitizeFileName(raw: String): String = raw
        .replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_")
        .trim()
        .trim('.')
        .take(120)

    private fun newItemId(): String = "ki_" + UUID.randomUUID().toString().replace("-", "").take(20)

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun embeddingId(modelId: String, text: String): String = sha256Hex("$modelId\n$text").take(40)

    /** 分块嵌入文本带上资料标题，标题里的关键词也能进入语义表示（与工具检索把名称 / 关键词一起嵌入同思路）。 */
    private fun embeddingText(title: String, chunkText: String): String {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return chunkText
        return "$cleanTitle\n$chunkText"
    }

    private fun chunkId(itemId: String, contentHash: String, spec: KnowledgeChunker.ChunkSpec): String =
        sha256Hex("$itemId|$contentHash|${spec.unitIndex}|${spec.charStart}|${spec.charEnd}").take(32)

    private fun vlog(message: String) {
        runCatching { android.util.Log.d("VaporKnowledge", message) }
    }

    companion object {
        const val ERROR_INTERRUPTED = "indexing_interrupted"
        const val MAX_FILE_BYTES = 20L * 1024 * 1024
        const val MAX_TEXT_CHARS = 1_000_000
        private const val EMBED_BATCH_SIZE = 16
        /** 复用已有向量时按 id 批量查询的每批数量（避免 SQLite 绑定变量过多）。 */
        private const val EMBEDDING_LOOKUP_BATCH = 300
        /** 查询向量 LRU 容量。 */
        private const val MAX_QUERY_VECTOR_CACHE = 32
        /** 检索词最大字符数（超长粘贴内容截断后再算关键词与向量）。 */
        private const val MAX_QUERY_CHARS = 2000
        /** 同一资料最多返回的片段数：避免一篇长文的重叠分块占满召回结果。 */
        private const val MAX_CHUNKS_PER_ITEM = 2
        const val MSG_INTERRUPTED = "上次索引被中断，请点击重新索引"
        /** 知识库页 UI 状态（当前选中的库）单独存，不进设置项。 */
        private const val KNOWLEDGE_UI_PREFS = "vapor_knowledge_ui"
        private const val KEY_ACTIVE_BASE_ID = "active_base_id"
    }
}

private fun KnowledgeBaseEntity.usesEmbedding(): Boolean =
    !embeddingModelId.isNullOrBlank() && (embeddingDimensions ?: 0) > 0

private fun KnowledgeBaseInfo.usesEmbedding(): Boolean =
    !embeddingModelId.isNullOrBlank() && (embeddingDimensions ?: 0) > 0

private fun KnowledgeBaseEntity.toInfo(items: List<KnowledgeItemEntity>): KnowledgeBaseInfo {
    val completed = items.count { it.status == KnowledgeItemStatus.COMPLETED.wire }
    val failed = items.count { it.status == KnowledgeItemStatus.FAILED.wire }
    val active = items.count { KnowledgeItemStatus.fromWire(it.status).isActive || it.status == KnowledgeItemStatus.PREPARING.wire }
    return KnowledgeBaseInfo(
        id = id,
        name = name,
        description = description,
        embeddingProviderId = embeddingProviderId,
        embeddingModelId = embeddingModelId,
        embeddingDimensions = embeddingDimensions,
        rerankProviderId = rerankProviderId,
        rerankModelId = rerankModelId,
        chunkSize = chunkSize,
        chunkOverlap = chunkOverlap,
        chunkStrategy = ChunkStrategy.fromWire(chunkStrategy),
        chunkSeparator = chunkSeparator,
        threshold = threshold,
        documentCount = documentCount,
        itemCount = items.size,
        completedCount = completed,
        failedCount = failed,
        activeCount = active,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
}

private fun KnowledgeItemEntity.toInfo(): KnowledgeItemInfo = KnowledgeItemInfo(
    id = id,
    baseId = baseId,
    title = title,
    type = KnowledgeItemType.fromWire(type),
    source = source,
    status = KnowledgeItemStatus.fromWire(status),
    error = error,
    chunkCount = chunkCount,
    relativePath = relativePath,
    createdAt = createdAt,
    updatedAt = updatedAt,
)