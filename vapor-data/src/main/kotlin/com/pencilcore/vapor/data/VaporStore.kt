// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import com.pencilcore.vapor.core.AgentMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * 会话数据的读写门面。对上层暴露纯数据记录，不依赖 Android 或 UI 类型；
 * 所有方法都是挂起函数，调用方需切到 IO 调度器执行。
 */
class VaporStore(
    private val dao: VaporDao,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private companion object {
        /** 单次读取的转录字符数（非 ASCII 最多约 4 字节/字符，远低于 CursorWindow 2MB 上限）。 */
        const val CHECKPOINT_CHUNK_CHARS = 120_000

        /** 历史消息条数超过该阈值时，载荷解码切到 Default 线程池并行做，缩短冷启动列表等待。 */
        const val PARALLEL_DECODE_THRESHOLD = 64
        const val PARALLEL_DECODE_CHUNK = 32

        /** 消息 payload 开头的 id 字段（payloadJson 以 `{"id":<数字>,` 开头）。 */
        val MESSAGE_ID_PREFIX = Regex("""^\{"id":(\d+),""")
    }

    /** 解码失败的原始消息行（原 ordinal + 原 payload）；保存时原样写回，不参与 replaceConversation 的删除。 */
    private data class PreservedMessageRow(val ordinal: Int, val payloadJson: String)

    /** conversationId → 读不出来的原始消息行，由最近一次 [loadConversations] 填充。 */
    private val preservedMessages = java.util.concurrent.ConcurrentHashMap<String, List<PreservedMessageRow>>()

    suspend fun loadConversations(): List<ConversationRecord> {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val conversations = dao.conversations()
        val t1 = android.os.SystemClock.elapsedRealtime()
        val rows = dao.allMessages()
        val t2 = android.os.SystemClock.elapsedRealtime()
        // 消息载荷解码是纯 CPU 工作：条数多时按小块丢到 Default 线程池并行解码，多核设备上比单线程快数倍。
        val decodedRows: List<Pair<MessageEntity, MessageRecord?>> = if (rows.size < PARALLEL_DECODE_THRESHOLD) {
            rows.map { row -> row to MessagePayloadCodec.decode(json, row.payloadJson) }
        } else {
            coroutineScope {
                rows.chunked(PARALLEL_DECODE_CHUNK).map { chunk ->
                    async(Dispatchers.Default) {
                        chunk.map { row -> row to MessagePayloadCodec.decode(json, row.payloadJson) }
                    }
                }.awaitAll().flatten()
            }
        }
        val t2b = android.os.SystemClock.elapsedRealtime()
        val grouped = HashMap<String, ArrayList<Pair<MessageEntity, MessageRecord?>>>(conversations.size)
        for (pair in decodedRows) grouped.getOrPut(pair.first.conversationId) { ArrayList() }.add(pair)
        preservedMessages.clear()
        val out = conversations.map { entity ->
            val items = ArrayList<MessageRecord>()
            val preserved = ArrayList<PreservedMessageRow>()
            for ((row, decoded) in grouped[entity.id].orEmpty()) {
                if (decoded != null) {
                    items.add(decoded)
                } else {
                    // 升级后结构对不上 / 数据损坏：不静默丢弃，保留原行，保存时原样写回。
                    preserved.add(PreservedMessageRow(row.ordinal, row.payloadJson))
                }
            }
            if (preserved.isNotEmpty()) preservedMessages[entity.id] = preserved
            ConversationRecord(
                id = entity.id,
                title = entity.title,
                items = items,
                createdAt = entity.createdAt,
                updatedAt = entity.updatedAt,
                pinned = entity.pinned,
                folderId = entity.folderId,
                projectId = entity.projectId,
                activeLeafId = entity.activeLeafId,
                knowledgeBaseIds = entity.knowledgeBaseIds
                    ?.split(',')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty(),
                personaId = entity.personaId,
                tags = ConversationTags.parse(entity.tags),
                chatOnly = entity.chatOnly,
                trashedAt = entity.trashedAt,
                archivedAt = entity.archivedAt,
            )
        }
        val t3 = android.os.SystemClock.elapsedRealtime()
        android.util.Log.i(
            "VaporPerf",
            "  loadConversations: 会话行 ${t1 - t0}ms, allMessages ${t2 - t1}ms, 解码 ${t2b - t2}ms(并行), 组装 ${t3 - t2b}ms",
        )
        return out
    }

    /**
     * 首屏会话摘要：只读 conversation 表 + 每个会话的消息条数 + 最近两条消息的开头一小段原文，
     * 不读消息正文也不做 JSON 解码（大库里全量读正文 + 解码是首屏卡顿的主要来源）。
     * 消息正文由 [loadConversationMessages] 在打开具体会话时再懒加载。
     */
    suspend fun loadConversationSummaries(): List<ConversationSummary> {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val conversations = dao.conversations()
        val t1 = android.os.SystemClock.elapsedRealtime()
        val counts = dao.messageCounts().associate { it.conversationId to it.msgCount }
        val recentByConv = dao.recentMessageRows().groupBy { it.conversationId }
        val t2 = android.os.SystemClock.elapsedRealtime()
        val out = conversations.map { entity ->
            val rows = recentByConv[entity.id].orEmpty().sortedBy { it.ordinal }
            var previewRaw = ""
            var lastItemId = 0L
            // 从最后一条往前找可展示的正文（最后一条可能是工具结果 / 空文本的占位消息）。
            for (row in rows.asReversed()) {
                val parsed = parseMessagePrefix(row.payloadJson)
                if (parsed.id > lastItemId) lastItemId = parsed.id
                if (previewRaw.isEmpty() && parsed.role != "tool" && parsed.role != "notice" && parsed.text.isNotBlank()) {
                    previewRaw = parsed.text
                }
            }
            ConversationSummary(
                record = entity.toRecord(emptyList()),
                messageCount = counts[entity.id] ?: 0,
                previewRaw = previewRaw,
                lastItemId = lastItemId,
            )
        }
        val t3 = android.os.SystemClock.elapsedRealtime()
        android.util.Log.i(
            "VaporPerf",
            "  loadConversationSummaries: 会话行 ${t1 - t0}ms, 计数+最近消息 ${t2 - t1}ms, 组装 ${t3 - t2}ms",
        )
        return out
    }

    /** 懒加载某个会话的全部消息。解码失败的行仍按原 ordinal 保留，保存时原样写回。 */
    suspend fun loadConversationMessages(conversationId: String): List<MessageRecord> {
        val rows = dao.messages(conversationId)
        val items = ArrayList<MessageRecord>(rows.size)
        val preserved = ArrayList<PreservedMessageRow>()
        for (row in rows) {
            val decoded = MessagePayloadCodec.decode(json, row.payloadJson)
            if (decoded != null) {
                items.add(decoded)
            } else {
                preserved.add(PreservedMessageRow(row.ordinal, row.payloadJson))
            }
        }
        if (preserved.isEmpty()) preservedMessages.remove(conversationId) else preservedMessages[conversationId] = preserved
        return items
    }

    /**
     * 只更新会话行（标题 / 置顶 / 文件夹 / 标签等元信息），不碰 message 表。
     * 懒加载会话还没读入消息时必须用它落库，不能用 [saveConversation]（会用空 items 清掉历史消息）。
     */
    suspend fun saveConversationMeta(record: ConversationRecord) {
        dao.upsertConversation(record.toEntity())
    }

    /** 原文里仍带「待完成 / 运行中」标记的会话 id（粗筛，调用方需加载全文确认）。 */
    suspend fun conversationIdsWithActiveMarkers(): Set<String> =
        dao.conversationIdsWithActiveMarkers().toSet()

    /** 引用过附件 / 生成图的消息原始 payload（孤儿文件清理的保守兜底）。 */
    suspend fun attachmentPayloads(): List<String> = dao.attachmentPayloads()

    /** 全文关键词命中的会话 id：数据库原文粗筛 + 解码核对 text 字段。 */
    suspend fun findConversationIdsByText(query: String, maxRows: Int = 800, maxHits: Int = 80): Set<String> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptySet()
        val hits = LinkedHashSet<String>()
        for (row in dao.rowsContainingText(needle, maxRows)) {
            val record = MessagePayloadCodec.decode(json, row.payloadJson) ?: continue
            if (record.text.contains(needle, ignoreCase = true)) {
                hits += row.conversationId
                if (hits.size >= maxHits) break
            }
        }
        return hits
    }

    /**
     * 在未懒加载的会话里按关键词找消息（原文粗筛 + 解码核对 text），按会话 + ordinal 顺序返回。
     * [conversationId] 非空时只在该会话内找；[roleFilter] 为 null 或 "all" 时不限角色。
     */
    suspend fun findMessagesByText(
        query: String,
        conversationId: String? = null,
        roleFilter: String? = null,
        limit: Int = 20,
        maxRows: Int = 800,
    ): List<TextMessageHit> {
        val needle = query.trim()
        if (needle.isEmpty() || limit <= 0) return emptyList()
        val role = roleFilter?.takeIf { it.isNotEmpty() && it != "all" }
        val out = ArrayList<TextMessageHit>()
        for (row in dao.rowsContainingText(needle, maxRows)) {
            if (conversationId != null && row.conversationId != conversationId) continue
            val record = MessagePayloadCodec.decode(json, row.payloadJson) ?: continue
            if (role != null && record.role != role) continue
            if (!record.text.contains(needle, ignoreCase = true)) continue
            out.add(TextMessageHit(row.conversationId, row.ordinal, record))
            if (out.size >= limit) break
        }
        return out
    }

    /** 最近一次 [loadConversations] 保留的、解码失败消息的原始 payload。
     * 供孤儿文件清理做保守引用判断（读不出来的消息里可能仍引用着附件 / 生成图，不能当孤儿删掉）。
     */
    fun preservedPayloads(): List<String> = preservedMessages.values.flatten().map { it.payloadJson }

    suspend fun saveConversation(record: ConversationRecord) {
        val entity = record.toEntity()
        val rows = buildMessageRows(record.id, record.items, preservedMessages[record.id].orEmpty())
        dao.replaceConversation(entity, rows)
    }

    private fun ConversationRecord.toEntity(): ConversationEntity = ConversationEntity(
        id = id,
        title = title,
        createdAt = createdAt,
        updatedAt = updatedAt,
        pinned = pinned,
        folderId = folderId,
        projectId = projectId,
        activeLeafId = activeLeafId,
        knowledgeBaseIds = knowledgeBaseIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")
            .ifEmpty { null },
        personaId = personaId?.trim()?.ifEmpty { null },
        tags = ConversationTags.encode(tags),
        chatOnly = chatOnly,
        trashedAt = trashedAt,
        archivedAt = archivedAt,
    )

    private fun ConversationEntity.toRecord(items: List<MessageRecord>): ConversationRecord = ConversationRecord(
        id = id,
        title = title,
        items = items,
        createdAt = createdAt,
        updatedAt = updatedAt,
        pinned = pinned,
        folderId = folderId,
        projectId = projectId,
        activeLeafId = activeLeafId,
        knowledgeBaseIds = knowledgeBaseIds
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty(),
        personaId = personaId,
        tags = ConversationTags.parse(tags),
        chatOnly = chatOnly,
        trashedAt = trashedAt,
        archivedAt = archivedAt,
    )

    /**
     * 解析消息 payload 开头的前缀（[loadConversationSummaries] 只读了前 1KB，不是完整 JSON）：
     * 取 id、role 与 text 字段的开头部分，够列表预览用；截断处停下，不要求完整 JSON。
     */
    private fun parseMessagePrefix(prefix: String): MessagePrefix {
        val id = MESSAGE_ID_PREFIX.find(prefix)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        val roleKey = "\"role\":\""
        val roleStart = prefix.indexOf(roleKey).let { if (it < 0) -1 else it + roleKey.length }
        val role = if (roleStart < 0) {
            ""
        } else {
            val end = prefix.indexOf('"', roleStart).let { if (it < 0) prefix.length else it }
            prefix.substring(roleStart, end)
        }
        val textKey = "\"text\":\""
        val textStart = prefix.indexOf(textKey).let { if (it < 0) -1 else it + textKey.length }
        val text = if (textStart < 0) "" else decodeJsonStringPrefix(prefix, textStart)
        return MessagePrefix(id, role, text)
    }

    /** 从 JSON 字符串值的起始位置解码前缀：遇到未转义的结束引号或前缀截断处停下。 */
    private fun decodeJsonStringPrefix(raw: String, start: Int): String {
        val sb = StringBuilder()
        var i = start
        while (i < raw.length) {
            val c = raw[i]
            if (c == '"') break
            if (c == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'u' -> {
                        val hex = raw.substring(i + 2, (i + 6).coerceAtMost(raw.length))
                        val code = hex.toIntOrNull(16)
                        if (hex.length == 4 && code != null) {
                            sb.append(code.toChar())
                            i += 6
                            continue
                        }
                        sb.append('u')
                    }
                    else -> sb.append(next)
                }
                i += 2
                continue
            }
            sb.append(c)
            i += 1
        }
        return sb.toString()
    }

    private data class MessagePrefix(val id: Long, val role: String, val text: String)

    /**
     * 把界面消息与读不出来的保留行合并成最终落库行：
     * 保留行回到它原来的 ordinal 位置附近，其余消息按相对顺序依次填入空位。
     */
    private fun buildMessageRows(
        conversationId: String,
        items: List<MessageRecord>,
        preserved: List<PreservedMessageRow>,
    ): List<MessageEntity> {
        if (preserved.isEmpty()) {
            return items.mapIndexed { index, item ->
                MessageEntity(
                    conversationId = conversationId,
                    ordinal = index,
                    payloadJson = json.encodeToString(MessageRecord.serializer(), item),
                )
            }
        }
        val kept = preserved.sortedBy { it.ordinal }
        val rows = ArrayList<MessageEntity>(items.size + kept.size)
        var itemIndex = 0
        var keptIndex = 0
        var ordinal = 0
        while (itemIndex < items.size && keptIndex < kept.size) {
            if (kept[keptIndex].ordinal <= ordinal) {
                val row = kept[keptIndex++]
                rows.add(MessageEntity(conversationId = conversationId, ordinal = ordinal, payloadJson = row.payloadJson))
            } else {
                val item = items[itemIndex++]
                rows.add(
                    MessageEntity(
                        conversationId = conversationId,
                        ordinal = ordinal,
                        payloadJson = json.encodeToString(MessageRecord.serializer(), item),
                    ),
                )
            }
            ordinal++
        }
        while (itemIndex < items.size) {
            val item = items[itemIndex++]
            rows.add(
                MessageEntity(
                    conversationId = conversationId,
                    ordinal = ordinal++,
                    payloadJson = json.encodeToString(MessageRecord.serializer(), item),
                ),
            )
        }
        while (keptIndex < kept.size) {
            val row = kept[keptIndex++]
            rows.add(MessageEntity(conversationId = conversationId, ordinal = ordinal++, payloadJson = row.payloadJson))
        }
        return rows
    }

    suspend fun deleteConversation(conversationId: String) {
        preservedMessages.remove(conversationId)
        dao.removeConversation(conversationId)
    }

    /** 清空全部聊天数据：检查点、运行记录、会话（含消息）与文件夹，连同内存里保留的原始消息行。 */
    suspend fun clearAllConversations() {
        preservedMessages.clear()
        dao.clearAllConversations()
    }

    // ---- 记忆库 ----

    suspend fun loadMemories(): List<MemoryRecord> = dao.memories().map { it.toRecord() }

    suspend fun loadTrashedMemories(): List<MemoryRecord> = dao.trashedMemories().map { it.toRecord() }

    suspend fun findMemory(id: String): MemoryRecord? = dao.memory(id)?.toRecord()

    suspend fun saveMemory(record: MemoryRecord) {
        dao.upsertMemory(
            MemoryEntity(
                id = record.id,
                createdAt = record.createdAt,
                title = record.title,
                text = record.text,
                imagePath = record.imagePath,
                sourcePackage = record.sourcePackage,
                sourceApp = record.sourceApp,
                sourceTitle = record.sourceTitle,
                source = record.source,
                kind = record.kind,
                confidence = record.confidence,
                lastUsedAt = record.lastUsedAt,
                hitCount = record.hitCount,
                auto = record.auto,
                pinned = record.pinned,
                aiCategory = record.aiCategory,
                aiSummary = record.aiSummary,
                aiDetails = record.aiDetails,
                aiTags = record.aiTags,
                aiFields = record.aiFields,
                aiItems = record.aiItems,
                analyzedAt = record.analyzedAt,
                knowledgeItemId = record.knowledgeItemId,
                personaId = record.personaId,
                trashedAt = record.trashedAt,
            ),
        )
    }

    /** 把记忆移入回收站（保留行与截图，可恢复）。 */
    suspend fun markMemoryTrashed(id: String, trashedAt: Long) {
        dao.markMemoryTrashed(id, trashedAt)
    }

    /** 从回收站恢复（清空 trashedAt，回到正常列表）。 */
    suspend fun restoreMemory(id: String) {
        dao.markMemoryTrashed(id, null)
    }

    suspend fun deleteMemory(id: String) {
        dao.deleteMemory(id)
    }

    suspend fun deleteAllMemories() {
        dao.deleteAllMemories()
    }

    // ---- 闪记（只属于知识库，与记忆库隔离） ----

    suspend fun loadFlashCaptures(): List<FlashRecord> = dao.flashCaptures().map { it.toRecord() }

    suspend fun loadTrashedFlashCaptures(): List<FlashRecord> = dao.trashedFlashCaptures().map { it.toRecord() }

    suspend fun findFlashCapture(id: String): FlashRecord? = dao.flashCapture(id)?.toRecord()

    suspend fun saveFlashCapture(record: FlashRecord) {
        dao.upsertFlashCapture(
            FlashCaptureEntity(
                id = record.id,
                createdAt = record.createdAt,
                title = record.title,
                text = record.text,
                imagePath = record.imagePath,
                sourcePackage = record.sourcePackage,
                sourceApp = record.sourceApp,
                sourceTitle = record.sourceTitle,
                source = record.source,
                aiCategory = record.aiCategory,
                aiSummary = record.aiSummary,
                aiDetails = record.aiDetails,
                aiTags = record.aiTags,
                aiFields = record.aiFields,
                aiItems = record.aiItems,
                analyzedAt = record.analyzedAt,
                trashedAt = record.trashedAt,
                trashedKbEntries = record.trashedKbEntries,
            ),
        )
    }

    suspend fun deleteFlashCapture(id: String) {
        dao.deleteFlashCapture(id)
    }

    suspend fun deleteAllFlashCaptures() {
        dao.deleteAllFlashCaptures()
    }

    private fun FlashCaptureEntity.toRecord() = FlashRecord(
        id = id,
        createdAt = createdAt,
        title = title,
        text = text,
        imagePath = imagePath,
        sourcePackage = sourcePackage,
        sourceApp = sourceApp,
        sourceTitle = sourceTitle,
        source = source,
        aiCategory = aiCategory,
        aiSummary = aiSummary,
        aiDetails = aiDetails,
        aiTags = aiTags,
        aiFields = aiFields,
        aiItems = aiItems,
        analyzedAt = analyzedAt,
        trashedAt = trashedAt,
        trashedKbEntries = trashedKbEntries,
    )

    /**
     * 按关键词搜索记忆库：标题、正文、来源应用、来源页面标题任一包含即命中；
     * query 为空时返回最近的 [limit] 条。结果按置顶优先、时间倒序。
     */
    suspend fun searchMemories(query: String, limit: Int = 20): List<MemoryRecord> {
        val needle = query.trim().lowercase()
        val all = loadMemories()
        val matched = if (needle.isEmpty()) {
            all
        } else {
            all.filter { record ->
                record.title.lowercase().contains(needle) ||
                    record.text.lowercase().contains(needle) ||
                    record.sourceApp.orEmpty().lowercase().contains(needle) ||
                    record.sourceTitle.orEmpty().lowercase().contains(needle) ||
                    record.aiCategory.orEmpty().lowercase().contains(needle) ||
                    record.aiSummary.orEmpty().lowercase().contains(needle) ||
                    record.aiDetails.orEmpty().lowercase().contains(needle) ||
                    record.aiTags.orEmpty().lowercase().contains(needle)
            }
        }
        return matched.take(limit.coerceAtLeast(1))
    }

    private fun MemoryEntity.toRecord() = MemoryRecord(
        id = id,
        createdAt = createdAt,
        title = title,
        text = text,
        imagePath = imagePath,
        sourcePackage = sourcePackage,
        sourceApp = sourceApp,
        sourceTitle = sourceTitle,
        source = source,
        kind = kind,
        confidence = confidence,
        lastUsedAt = lastUsedAt,
        hitCount = hitCount,
        auto = auto,
        pinned = pinned,
        aiCategory = aiCategory,
        aiSummary = aiSummary,
        aiDetails = aiDetails,
        aiTags = aiTags,
        aiFields = aiFields,
        aiItems = aiItems,
        analyzedAt = analyzedAt,
        knowledgeItemId = knowledgeItemId,
        personaId = personaId,
        trashedAt = trashedAt,
    )

    // ---- 自动化 · 经验库 ----

    suspend fun loadExperiences(): List<ExperienceRecord> =
        dao.experiences().map { it.toRecord() }

    suspend fun findExperience(id: String): ExperienceRecord? =
        dao.experience(id)?.toRecord()

    suspend fun saveExperience(record: ExperienceRecord) {
        dao.upsertExperience(record.toEntity())
    }

    suspend fun deleteExperience(id: String) {
        dao.deleteExperience(id)
    }

    suspend fun clearExperiences() {
        dao.deleteAllExperiences()
    }

    private fun ExperienceEntity.toRecord(): ExperienceRecord = ExperienceRecord(
        id = id,
        createdAt = createdAt,
        updatedAt = updatedAt,
        title = title,
        trigger = trigger,
        keywords = decodeStringList(keywords),
        appHints = appHints?.let { decodeStringList(it) }.orEmpty(),
        steps = decodeStringList(stepsJson),
        preconditions = preconditions,
        pitfalls = decodeStringList(pitfallsJson),
        verification = verification,
        sourceConversationId = sourceConversationId,
        sourceTitle = sourceTitle,
        kind = kind,
        confidence = confidence,
        hitCount = hitCount,
        lastUsedAt = lastUsedAt,
        status = status,
        auto = auto,
        lastFeedback = lastFeedback,
        failCount = failCount,
        lastFailedAt = lastFailedAt,
    )

    private fun ExperienceRecord.toEntity(): ExperienceEntity = ExperienceEntity(
        id = id,
        createdAt = createdAt,
        updatedAt = updatedAt,
        title = title,
        trigger = trigger,
        keywords = keywords.joinToString(","),
        appHints = encodeStringList(appHints),
        stepsJson = encodeStringList(steps),
        preconditions = preconditions,
        pitfallsJson = encodeStringList(pitfalls),
        verification = verification,
        sourceConversationId = sourceConversationId,
        sourceTitle = sourceTitle,
        kind = kind,
        confidence = confidence,
        hitCount = hitCount,
        lastUsedAt = lastUsedAt,
        status = status,
        auto = auto,
        lastFeedback = lastFeedback,
        failCount = failCount,
        lastFailedAt = lastFailedAt,
    )

    private fun encodeStringList(list: List<String>): String =
        json.encodeToString(ListSerializer(String.serializer()), list)

    private fun decodeStringList(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(String.serializer()), raw) }
            .getOrElse { raw.split(',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() } }
    }

    // ---- 会话文件夹 ----

    suspend fun loadFolders(): List<FolderRecord> =
        dao.folders().map { it.toRecord() }

    suspend fun saveFolder(record: FolderRecord) {
        dao.upsertFolder(record.toEntity())
    }

    suspend fun renameFolder(folderId: String, name: String, updatedAt: Long = System.currentTimeMillis()) {
        dao.renameFolder(folderId, name, updatedAt)
    }

    /** 把会话移动到指定文件夹；folderId 为 null 表示移回根目录。 */
    suspend fun moveConversationToFolder(conversationId: String, folderId: String?) {
        dao.updateConversationFolder(conversationId, folderId)
    }

    /**
     * 删除文件夹：其下会话全部移回根目录（保留会话与消息），再删除文件夹行。
     * @return 被移回根目录的会话数量。
     */
    suspend fun deleteFolder(folderId: String): Int {
        val moved = dao.conversationsInFolder(folderId).size
        dao.removeFolder(folderId)
        return moved
    }

    private fun FolderEntity.toRecord() = FolderRecord(
        id = id,
        name = name,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    private fun FolderRecord.toEntity() = FolderEntity(
        id = id,
        name = name,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    // ---- 项目 ----

    suspend fun loadProjects(): List<ProjectRecord> =
        dao.projects().map { it.toRecord() }

    suspend fun saveProject(record: ProjectRecord) {
        dao.upsertProject(record.toEntity())
    }

    /** 把会话移动到指定项目；projectId 为 null 表示移出项目。 */
    suspend fun moveConversationToProject(conversationId: String, projectId: String?) {
        dao.updateConversationProject(conversationId, projectId)
    }

    /**
     * 删除项目：其下会话全部解除项目归属（保留会话与消息），再删除项目行。
     * @return 被移出项目的会话数量。
     */
    suspend fun deleteProject(projectId: String): Int {
        val count = dao.conversationsInProject(projectId).size
        dao.removeProject(projectId)
        return count
    }

    private fun ProjectEntity.toRecord() = ProjectRecord(
        id = id,
        name = name,
        icon = icon,
        description = description,
        instructions = instructions,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    private fun ProjectRecord.toEntity() = ProjectEntity(
        id = id,
        name = name,
        icon = icon,
        description = description,
        instructions = instructions,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    /** 读取全部会话的模型转录，供启动时按需挂到 Agent 上。 */
    suspend fun loadTranscripts(): Map<String, List<AgentMessage>> {
        val result = LinkedHashMap<String, List<AgentMessage>>()
        var readMs = 0L
        var decodeMs = 0L
        var readChars = 0L
        val t0 = android.os.SystemClock.elapsedRealtime()
        for (meta in dao.checkpointSizes()) {
            val r0 = android.os.SystemClock.elapsedRealtime()
            val json = readCheckpointJson(meta.conversationId, meta.charCount) ?: continue
            val r1 = android.os.SystemClock.elapsedRealtime()
            result[meta.conversationId] = TranscriptCodec.decode(json)
            val r2 = android.os.SystemClock.elapsedRealtime()
            readMs += r1 - r0
            decodeMs += r2 - r1
            readChars += json.length
        }
        android.util.Log.i(
            "VaporPerf",
            "  loadTranscripts: ${result.size} 条 / ${readChars} 字符, 读取 ${readMs}ms, 解码 ${decodeMs}ms, 总计 ${android.os.SystemClock.elapsedRealtime() - t0}ms",
        )
        return result
    }

    /** 检查点大小元信息（会话 id + 转录字符数）：后台按需补读转录时先取这个，轻量、不读正文。 */
    suspend fun loadCheckpointSizes(): List<CheckpointSize> = dao.checkpointSizes()

    /** 按字符数分块读回单个会话的转录 JSON（不直接 SELECT 整列，避免超出 CursorWindow）。 */
    suspend fun readCheckpoint(conversationId: String, charCount: Int): String? =
        readCheckpointJson(conversationId, charCount)

    /**
     * 分块读取单条转录：直接 SELECT 整列时，长会话的转录 JSON 单行可能超过 Android CursorWindow
     * （约 2MB）而抛 SQLiteBlobTooBigException 导致启动闪退；改成分段 substr 拼回。
     */
    private suspend fun readCheckpointJson(conversationId: String, charCount: Int): String? {
        if (charCount <= 0) return ""
        val builder = StringBuilder(charCount)
        var offset = 1
        while (offset <= charCount) {
            val piece = dao.checkpointChunk(conversationId, offset, CHECKPOINT_CHUNK_CHARS) ?: return null
            if (piece.isEmpty()) break
            builder.append(piece)
            offset += CHECKPOINT_CHUNK_CHARS
        }
        return builder.toString()
    }

    suspend fun saveCheckpoint(
        conversationId: String,
        runId: String?,
        messages: List<AgentMessage>,
        updatedAt: Long = System.currentTimeMillis(),
    ) {
        val body = messages.filterNot { it is com.pencilcore.vapor.core.SystemMessage }
        dao.upsertCheckpoint(
            RunCheckpointEntity(
                conversationId = conversationId,
                runId = runId,
                transcriptJson = TranscriptCodec.encode(body),
                updatedAt = updatedAt,
            ),
        )
    }

    // ---- 用量流水（总用量） ----

    suspend fun loadUsageRecords(): List<UsageRecord> = dao.usageRecords().map { it.toRecord() }

    suspend fun saveUsageRecords(records: List<UsageRecord>) {
        if (records.isEmpty()) return
        dao.insertUsageRecords(records.map { it.toEntity() })
    }

    suspend fun clearUsageRecords() {
        dao.deleteAllUsageRecords()
    }

    private fun UsageRecordEntity.toRecord() = UsageRecord(
        id = id,
        conversationId = conversationId,
        model = model,
        input = input,
        output = output,
        cacheRead = cacheRead,
        cacheWrite = cacheWrite,
        reasoning = reasoning,
        durationMs = durationMs,
        timestamp = timestamp,
        isSubagent = isSubagent,
    )

    private fun UsageRecord.toEntity() = UsageRecordEntity(
        id = id,
        conversationId = conversationId,
        model = model,
        input = input,
        output = output,
        cacheRead = cacheRead,
        cacheWrite = cacheWrite,
        reasoning = reasoning,
        durationMs = durationMs,
        timestamp = timestamp,
        isSubagent = isSubagent,
    )

    suspend fun startRun(conversationId: String, runId: String, startedAt: Long) {
        dao.insertRun(
            RunEntity(
                id = runId,
                conversationId = conversationId,
                status = RunStatus.RUNNING.name,
                startedAt = startedAt,
                endedAt = null,
            ),
        )
    }

    suspend fun finishRun(runId: String, status: RunStatus, endedAt: Long) {
        dao.finishRun(runId, status.name, endedAt)
    }

    /** 把上次进程留下的 RUNNING 运行改为 INTERRUPTED，并返回这些运行记录。 */
    suspend fun interruptOrphanRuns(now: Long = System.currentTimeMillis()): List<RunRecord> =
        dao.markOrphanRunsInterrupted(now).map { entity ->
            RunRecord(
                id = entity.id,
                conversationId = entity.conversationId,
                status = RunStatus.INTERRUPTED,
                startedAt = entity.startedAt,
                endedAt = now,
            )
        }
}