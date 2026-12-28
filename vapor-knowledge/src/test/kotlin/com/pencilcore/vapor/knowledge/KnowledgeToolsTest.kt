// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.knowledge

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ConversationScope
import com.pencilcore.vapor.core.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 知识库工具层单测：注册元数据、会话 scope 隔离、参数校验与结果格式。 */
class KnowledgeToolsTest {

    private class FakeStore : KnowledgeStore {
        val bases = LinkedHashMap<String, KnowledgeBaseInfo>()
        val items = LinkedHashMap<String, KnowledgeItemInfo>()
        val docs = HashMap<String, String>()
        val hits = ArrayList<KnowledgeHit>()
        val searches = ArrayList<Triple<List<String>, String, Int>>()
        val notes = ArrayList<Triple<String, String, String>>()
        val urls = ArrayList<Pair<String, String>>()
        val deleted = ArrayList<String>()
        val reindexed = ArrayList<String>()
        private var seq = 0

        override suspend fun listBases(scope: Set<String>?): List<KnowledgeBaseInfo> =
            bases.values.filter { scope == null || it.id in scope }

        override suspend fun listItems(baseId: String): List<KnowledgeItemInfo> =
            items.values.filter { it.baseId == baseId }

        override suspend fun itemInfo(itemId: String): KnowledgeItemInfo? = items[itemId]

        override suspend fun search(baseIds: List<String>, query: String, topK: Int): List<KnowledgeHit> {
            searches += Triple(baseIds, query, topK)
            return hits.filter { it.baseId in baseIds }
        }

        override suspend fun readDocument(itemId: String, offset: Int, limit: Int): DocumentSlice? {
            val doc = docs[itemId] ?: return null
            val info = items[itemId] ?: return null
            val start = offset.coerceIn(0, doc.length)
            val end = (start + limit).coerceAtMost(doc.length)
            return DocumentSlice(
                baseId = info.baseId,
                itemId = itemId,
                title = info.title,
                text = doc.substring(start, end),
                offset = start,
                totalChars = doc.length,
            )
        }

        override suspend fun grepDocument(itemId: String, pattern: String, maxMatches: Int): List<GrepMatch> {
            val doc = docs[itemId] ?: return emptyList()
            val regex = Regex(pattern)
            val out = ArrayList<GrepMatch>()
            var lineStart = 0
            doc.split('\n').forEachIndexed { index, line ->
                val match = regex.find(line)
                if (match != null && out.size < maxMatches) {
                    out += GrepMatch(index + 1, lineStart + match.range.first, line)
                }
                lineStart += line.length + 1
            }
            return out
        }

        override suspend fun addNote(baseId: String, title: String, content: String): String {
            notes += Triple(baseId, title, content)
            seq += 1
            return "n_$seq"
        }

        override suspend fun addUrl(baseId: String, url: String): String {
            urls += baseId to url
            seq += 1
            return "u_$seq"
        }

        override suspend fun deleteItem(itemId: String) {
            deleted += itemId
            items.remove(itemId)
        }

        override suspend fun reindexItem(itemId: String) {
            reindexed += itemId
        }
    }

    private fun base(
        id: String,
        name: String = "知识库-$id",
        embeddingModel: String? = null,
        description: String = "",
    ) = KnowledgeBaseInfo(
        id = id,
        name = name,
        description = description,
        embeddingProviderId = if (embeddingModel != null) "p1" else null,
        embeddingModelId = embeddingModel,
        embeddingDimensions = if (embeddingModel != null) 3 else null,
        itemCount = 1,
        completedCount = 1,
        documentCount = 5,
    )

    private fun item(
        id: String,
        baseId: String = "b1",
        title: String = "资料-$id",
        status: KnowledgeItemStatus = KnowledgeItemStatus.COMPLETED,
        chunkCount: Int = 2,
        error: String? = null,
    ) = KnowledgeItemInfo(
        id = id,
        baseId = baseId,
        title = title,
        type = KnowledgeItemType.NOTE,
        source = "note",
        status = status,
        error = error,
        chunkCount = chunkCount,
    )

    private fun KnowledgeTools.tool(name: String): AgentTool = all().first { it.tool.name == name }.tool

    private suspend fun AgentTool.run(params: JsonObject = JsonObject(emptyMap())): AgentToolResult<*> =
        execute("call-1", params, null, null)

    private fun AgentToolResult<*>.text(): String = (content.first() as TextContent).text

    private fun json(vararg pairs: Pair<String, Any>): JsonObject = buildJsonObject {
        for ((key, value) in pairs) {
            when (value) {
                is String -> put(key, value)
                is Int -> put(key, value)
                is List<*> -> put(key, kotlinx.serialization.json.JsonArray(value.map { kotlinx.serialization.json.JsonPrimitive(it.toString()) }))
                else -> error("unsupported")
            }
        }
    }

    @Test
    fun allRegistersFourToolsWithExpectedSensitivityAndSchemas() {
        val tools = KnowledgeTools(FakeStore()) { emptySet() }
        assertEquals("knowledge", KnowledgeTools.TOOL_GROUP)
        val entries = tools.all()
        assertEquals(listOf("kb_list", "kb_search", "kb_read", "kb_manage"), entries.map { it.tool.name })
        assertEquals(listOf(false, false, false, true), entries.map { it.sensitive })
        assertEquals(setOf("kb_list", "kb_search", "kb_read", "kb_manage"), entries.map { it.tool.name }.toSet())

        fun required(name: String): List<String> =
            ((entries.first { it.tool.name == name }.tool.parameters["required"] as? kotlinx.serialization.json.JsonArray)
                ?: kotlinx.serialization.json.JsonArray(emptyList()))
                .map { it.jsonPrimitive.content }
        assertEquals(emptyList<String>(), required("kb_list"))
        assertEquals(listOf("query"), required("kb_search"))
        assertEquals(listOf("item_id"), required("kb_read"))
        assertEquals(listOf("action"), required("kb_manage"))
    }

    @Test
    fun scopeComesFromConversationContextAndNeverLeaksAcrossConversations() = runBlocking {
        val store = FakeStore().apply {
            bases["b1"] = base("b1", name = "会话一资料", embeddingModel = "emb-1")
            bases["b2"] = base("b2", name = "会话二资料")
        }
        val tools = KnowledgeTools(store) { conv ->
            when (conv) {
                "c1" -> setOf("b1")
                "c2" -> setOf("b2")
                else -> emptySet()
            }
        }
        val list = tools.tool("kb_list")

        assertEquals(KnowledgeTools.MSG_NO_SCOPE, list.run().text())
        assertTrue(list.run().isError)

        val c1 = withContext(ConversationScope("c1")) { list.run().text() }
        assertTrue(c1.contains("会话一资料"))
        assertFalse(c1.contains("会话二资料"))
        assertTrue(c1.contains("向量+关键词"))

        val c2 = withContext(ConversationScope("c2")) { list.run().text() }
        assertTrue(c2.contains("会话二资料"))
        assertFalse(c2.contains("会话一资料"))
        assertTrue(c2.contains("关键词"))

        // 每个会话的 scope 独立，切回来仍然只看到自己的库。
        val c1Again = withContext(ConversationScope("c1")) { list.run().text() }
        assertEquals(c1, c1Again)
    }

    @Test
    fun kbListWithBaseIdListsItemsStatusChunksAndErrors() = runBlocking {
        val store = FakeStore().apply {
            bases["b1"] = base("b1", name = "课程")
            items["i1"] = item("i1", status = KnowledgeItemStatus.COMPLETED, title = "课堂笔记", chunkCount = 4)
            items["i2"] = item("i2", status = KnowledgeItemStatus.FAILED, title = "失败文件", error = "解析超时")
        }
        val list = KnowledgeTools(store) { setOf("b1") }.tool("kb_list")
        val result = withContext(ConversationScope("c1")) { list.run(json("base_id" to "b1")) }
        assertFalse(result.isError)
        val text = result.text()
        assertTrue(text.contains("知识库「课程」共 2 条资料"))
        assertTrue(text.contains("[note] 课堂笔记 · 已完成 · 4 chunks · id=i1"))
        assertTrue(text.contains("失败文件 · 失败 · 2 chunks · id=i2 · 错误：解析超时"))
        assertTrue(text.contains("[note]"))
    }

    @Test
    fun kbListRejectsBaseOutsideScopeAndHandlesEmptyOrMissingBases() = runBlocking {
        val store = FakeStore().apply {
            bases["b1"] = base("b1")
            bases["b2"] = base("b2")
        }
        val tools = KnowledgeTools(store) { setOf("b1", "missing") }
        withContext(ConversationScope("c1")) {
            val outside = tools.tool("kb_list").run(json("base_id" to "b2"))
            assertTrue(outside.isError)
            assertTrue(outside.text().contains("不存在或不可用"))

            val missing = tools.tool("kb_list").run(json("base_id" to "missing"))
            assertTrue(missing.isError)
            assertTrue(missing.text().contains("找不到知识库 missing"))

            val empty = tools.tool("kb_list").run(json("base_id" to "b1"))
            assertFalse(empty.isError)
            assertTrue(empty.text().contains("还没有资料"))
        }
    }

    @Test
    fun kbSearchValidatesScopeQueryAndRequestedBaseIds() = runBlocking {
        val store = FakeStore().apply {
            bases["b1"] = base("b1", name = "库一")
            bases["b2"] = base("b2", name = "库二")
            items["i1"] = item("i1", title = "笔记")
            hits += KnowledgeHit(
                baseId = "b1",
                baseName = "库一",
                itemId = "i1",
                chunkId = "c1",
                title = "笔记",
                source = "raw/note.md",
                content = "知识库检索片段正文",
                score = 1.23456,
                rank = 1,
            )
        }
        val tools = KnowledgeTools(store) { conv -> if (conv == "c1") setOf("b1") else emptySet() }
        val search = tools.tool("kb_search")

        val noScope = search.run(json("query" to "检索"))
        assertTrue(noScope.isError)
        assertEquals(KnowledgeTools.MSG_NO_SCOPE, noScope.text())

        withContext(ConversationScope("c1")) {
            val emptyQuery = search.run(json("query" to "   "))
            assertTrue(emptyQuery.isError)
            assertTrue(emptyQuery.text().contains("需要 query"))

            val outside = search.run(json("query" to "检索", "base_ids" to listOf("b1", "b2")))
            assertTrue(outside.isError)
            assertTrue(outside.text().contains("b2"))

            val ok = search.run(json("query" to "检索", "top_k" to 7))
            assertFalse(ok.isError)
            assertTrue(ok.text().contains("[kb:b1:i1:c1]《笔记》"))
            assertTrue(ok.text().contains("来源：raw/note.md"))
            assertTrue(ok.text().contains("知识库检索片段正文"))
            assertEquals(listOf("b1"), store.searches.last().first)
            assertEquals(7, store.searches.last().third)

            // top_k 超出 1..20 时回落 0（由仓库用知识库自己的 topK）。
            search.run(json("query" to "检索", "top_k" to 99))
            assertEquals(0, store.searches.last().third)

            // 显式 base_ids 必须是 scope 子集。
            search.run(json("query" to "检索", "base_ids" to listOf("b1")))
            assertEquals(listOf("b1"), store.searches.last().first)
        }
    }

    @Test
    fun kbSearchWithoutHitsReturnsHelpfulMessage() = runBlocking {
        val store = FakeStore().apply { bases["b1"] = base("b1") }
        val search = KnowledgeTools(store) { setOf("b1") }.tool("kb_search")
        val result = withContext(ConversationScope("c1")) { search.run(json("query" to "不存在的词")) }
        assertFalse(result.isError)
        assertTrue(result.text().contains("没有找到"))
        assertTrue(result.text().contains("kb_list"))
    }

    @Test
    fun kbSearchReportsRetrievalModeRelevanceAndFallback() = runBlocking {
        val store = FakeStore().apply {
            bases["b1"] = base("b1", name = "库一", embeddingModel = "text-embedding-3-small")
            items["i1"] = item("i1", title = "笔记")
            hits += KnowledgeHit(
                baseId = "b1",
                baseName = "库一",
                itemId = "i1",
                chunkId = "c1",
                title = "笔记",
                source = "note",
                content = "混合检索片段",
                score = 0.7321,
                scoreKind = ScoreKind.RELEVANCE,
                rank = 1,
                retrievalMode = KnowledgeRetrievalMode.HYBRID,
                vectorFallback = "嵌入服务超时",
            )
        }
        val tools = KnowledgeTools(store) { setOf("b1") }
        val result = withContext(ConversationScope("c1")) { tools.tool("kb_search").run(json("query" to "检索")) }
        assertFalse(result.isError)
        assertTrue(result.text().contains("（向量+关键词）"))
        assertTrue(result.text().contains("相关度 0.732"))
        assertTrue(result.text().contains("已回退关键词检索"))
    }

    @Test
    fun kbReadSupportsOffsetLimitClampingAndValidation() = runBlocking {
        val doc = (0 until 500).joinToString("") { ('a' + (it % 26)).toString() }
        val store = FakeStore().apply {
            bases["b1"] = base("b1")
            bases["b2"] = base("b2")
            items["i1"] = item("i1", title = "长文")
            items["i2"] = item("i2", baseId = "b2", title = "别库资料")
            items["i3"] = item("i3", title = "索引中", status = KnowledgeItemStatus.EMBEDDING)
            items["i4"] = item("i4", title = "没有正文")
            docs["i1"] = doc
        }
        val read = KnowledgeTools(store) { setOf("b1") }.tool("kb_read")
        withContext(ConversationScope("c1")) {
            val missingArg = read.run()
            assertTrue(missingArg.isError)
            assertTrue(missingArg.text().contains("需要 item_id"))

            val missingItem = read.run(json("item_id" to "nope"))
            assertTrue(missingItem.isError)
            assertTrue(missingItem.text().contains("找不到资料"))

            val outside = read.run(json("item_id" to "i2"))
            assertTrue(outside.isError)
            assertTrue(outside.text().contains("不在当前知识库中"))

            val notReady = read.run(json("item_id" to "i3"))
            assertTrue(notReady.isError)
            assertTrue(notReady.text().contains("尚未完成索引"))

            val noDoc = read.run(json("item_id" to "i4"))
            assertTrue(noDoc.isError)
            assertTrue(noDoc.text().contains("没有可读正文"))

            val slice = read.run(json("item_id" to "i1", "offset" to 100, "limit" to 50))
            assertFalse(slice.isError)
            // limit 下限 200
            assertTrue(slice.text().contains("字符 100..300 / 共 500"))
            assertTrue(slice.text().contains(doc.substring(100, 300)))
            assertTrue(slice.text().contains("offset 设为 300"))

            val negative = read.run(json("item_id" to "i1", "offset" to -20, "limit" to 200))
            assertTrue(negative.text().contains("字符 0..200 / 共 500"))

            val huge = read.run(json("item_id" to "i1", "offset" to 480, "limit" to 99999))
            assertTrue(huge.text().contains("字符 480..500 / 共 500"))
            assertFalse(huge.text().contains("还有更多内容"))
            assertTrue(huge.text().contains(doc.substring(480)))
        }
    }

    @Test
    fun kbReadGrepReturnsLineNumbersAndRejectsInvalidRegex() = runBlocking {
        val store = FakeStore().apply {
            bases["b1"] = base("b1")
            items["i1"] = item("i1", title = "水果笔记")
            docs["i1"] = "alpha\nBeta apple\nnothing\napple pie"
        }
        val read = KnowledgeTools(store) { setOf("b1") }.tool("kb_read")
        withContext(ConversationScope("c1")) {
            val matched = read.run(json("item_id" to "i1", "grep" to "apple"))
            assertFalse(matched.isError)
            assertTrue(matched.text().contains("匹配 /apple/ 共 2 处"))
            assertTrue(matched.text().contains("第 2 行 @11: Beta apple"))
            assertTrue(matched.text().contains("第 4 行 @25: apple pie"))

            val none = read.run(json("item_id" to "i1", "grep" to "banana"))
            assertFalse(none.isError)
            assertTrue(none.text().contains("没有匹配 /banana/"))

            val invalid = read.run(json("item_id" to "i1", "grep" to "["))
            assertTrue(invalid.isError)
            assertTrue(invalid.text().contains("grep 正则无效"))
        }
    }

    @Test
    fun kbManageAddNoteValidatesAndDefaultsTitleFromFirstNonBlankLine() = runBlocking {
        val store = FakeStore().apply {
            bases["b1"] = base("b1", name = "库一")
            bases["b2"] = base("b2", name = "库二")
        }
        val manage = KnowledgeTools(store) { setOf("b1") }.tool("kb_manage")
        withContext(ConversationScope("c1")) {
            val badBase = manage.run(json("action" to "add_note", "base_id" to "b2", "content" to "正文"))
            assertTrue(badBase.isError)
            assertTrue(badBase.text().contains("不存在或不可用"))

            val blank = manage.run(json("action" to "add_note", "base_id" to "b1", "content" to "   "))
            assertTrue(blank.isError)
            assertTrue(blank.text().contains("需要非空的 content"))

            val tooLong = manage.run(
                json("action" to "add_note", "base_id" to "b1", "content" to "a".repeat(1_000_001)),
            )
            assertTrue(tooLong.isError)
            assertTrue(tooLong.text().contains("正文过长"))

            val defaultTitle = manage.run(
                json("action" to "add_note", "base_id" to "b1", "content" to "\n  第一行标题  \n正文内容"),
            )
            assertFalse(defaultTitle.isError)
            assertTrue(defaultTitle.text().contains("item_id=n_1"))
            assertEquals("第一行标题", store.notes.last().second)
            assertEquals("\n  第一行标题  \n正文内容", store.notes.last().third)

            val explicit = manage.run(
                json("action" to "add_note", "base_id" to "b1", "title" to "自定义标题", "content" to "正文"),
            )
            assertFalse(explicit.isError)
            assertEquals(Triple("b1", "自定义标题", "正文"), store.notes.last())
            assertNotEquals(store.notes[0].hashCode(), 0)
        }
    }

    @Test
    fun kbManageAddNoteImportsWholeFileWithFilePathAndDefaultsTitleFromFileName() = runBlocking {
        val store = FakeStore().apply { bases["b1"] = base("b1", name = "库一") }
        val reader = KnowledgeFileReader { path ->
            when (path) {
                "notes/角色图鉴.md" -> "# 角色图鉴\n第 1 个角色……\n第 133 个角色"
                "empty.md" -> "   "
                else -> null
            }
        }
        val manage = KnowledgeTools(store, fileReader = reader) { setOf("b1") }.tool("kb_manage")
        withContext(ConversationScope("c1")) {
            val imported = manage.run(json("action" to "add_note", "file_path" to "notes/角色图鉴.md"))
            assertFalse(imported.isError)
            assertEquals("b1", store.notes.last().first)
            assertEquals("角色图鉴", store.notes.last().second)
            assertTrue(store.notes.last().third.contains("第 133 个角色"))

            val explicit = manage.run(
                json("action" to "add_note", "title" to "自定义", "file_path" to "notes/角色图鉴.md"),
            )
            assertFalse(explicit.isError)
            assertEquals("自定义", store.notes.last().second)

            val missing = manage.run(json("action" to "add_note", "file_path" to "no/such.md"))
            assertTrue(missing.isError)
            assertTrue(missing.text().contains("找不到或无法读取笔记文件"))

            val blank = manage.run(json("action" to "add_note", "file_path" to "empty.md"))
            assertTrue(blank.isError)
            assertTrue(blank.text().contains("需要非空的 content"))

            val both = manage.run(json("action" to "add_note", "content" to "正文", "file_path" to "notes/角色图鉴.md"))
            assertTrue(both.isError)
            assertTrue(both.text().contains("只能传一个"))

            val throwing = KnowledgeTools(
                store,
                fileReader = KnowledgeFileReader { throw KnowledgeFileReadException("笔记文件过大（5000 KB，上限 4 MB）。") },
            ) { setOf("b1") }.tool("kb_manage")
            val tooBig = throwing.run(json("action" to "add_note", "file_path" to "big.md"))
            assertTrue(tooBig.isError)
            assertTrue(tooBig.text().contains("笔记文件过大"))
        }
    }

    @Test
    fun kbManageWithoutBaseIdUsesTheOnlyKnowledgeBase() = runBlocking {
        val store = FakeStore().apply {
            bases["b1"] = base("b1", name = "库一")
        }
        val manage = KnowledgeTools(store) { setOf("b1") }.tool("kb_manage")
        withContext(ConversationScope("c1")) {
            val note = manage.run(json("action" to "add_note", "content" to "随手记一条"))
            assertFalse(note.isError)
            assertEquals("b1", store.notes.last().first)

            val url = manage.run(json("action" to "add_url", "url" to "https://example.com/a"))
            assertFalse(url.isError)
            assertEquals(listOf("b1" to "https://example.com/a"), store.urls)
        }
    }

    @Test
    fun kbManageAddUrlValidatesSchemeAndBaseScope() = runBlocking {
        val store = FakeStore().apply {
            bases["b1"] = base("b1")
            bases["b2"] = base("b2")
        }
        val manage = KnowledgeTools(store) { setOf("b1") }.tool("kb_manage")
        withContext(ConversationScope("c1")) {
            val badBase = manage.run(json("action" to "add_url", "base_id" to "b2", "url" to "https://example.com"))
            assertTrue(badBase.isError)
            assertTrue(badBase.text().contains("不存在或不可用"))

            val empty = manage.run(json("action" to "add_url", "base_id" to "b1"))
            assertTrue(empty.isError)
            assertTrue(empty.text().contains("需要 url"))

            val badScheme = manage.run(json("action" to "add_url", "base_id" to "b1", "url" to "ftp://example.com/x"))
            assertTrue(badScheme.isError)
            assertTrue(badScheme.text().contains("只支持 http/https"))

            val ok = manage.run(json("action" to "add_url", "base_id" to "b1", "url" to "https://example.com/a"))
            assertFalse(ok.isError)
            assertTrue(ok.text().contains("item_id=u_1"))
            assertEquals(listOf("b1" to "https://example.com/a"), store.urls)
        }
    }

    @Test
    fun kbManageDeleteAndReindexCheckItemScope() = runBlocking {
        val store = FakeStore().apply {
            bases["b1"] = base("b1")
            bases["b2"] = base("b2")
            items["i1"] = item("i1", title = "库一资料")
            items["i2"] = item("i2", baseId = "b2", title = "库二资料")
        }
        val manage = KnowledgeTools(store) { setOf("b1") }.tool("kb_manage")
        withContext(ConversationScope("c1")) {
            val missingId = manage.run(json("action" to "delete_item"))
            assertTrue(missingId.isError)
            assertTrue(missingId.text().contains("需要 item_id"))

            val unknown = manage.run(json("action" to "delete_item", "item_id" to "ghost"))
            assertTrue(unknown.isError)
            assertTrue(unknown.text().contains("找不到资料"))

            val outside = manage.run(json("action" to "delete_item", "item_id" to "i2"))
            assertTrue(outside.isError)
            assertTrue(outside.text().contains("不在当前知识库中"))

            val delete = manage.run(json("action" to "delete_item", "item_id" to "i1"))
            assertFalse(delete.isError)
            assertTrue(delete.text().contains("已删除资料「库一资料」"))
            assertEquals(listOf("i1"), store.deleted)

            store.items["i3"] = item("i3", title = "重索引资料")
            val reindex = manage.run(json("action" to "reindex_item", "item_id" to "i3"))
            assertFalse(reindex.isError)
            assertTrue(reindex.text().contains("已开始重新索引"))
            assertEquals(listOf("i3"), store.reindexed)
        }
    }

    @Test
    fun kbManageRejectsUnknownAction() = runBlocking {
        val store = FakeStore().apply { bases["b1"] = base("b1") }
        val manage = KnowledgeTools(store) { setOf("b1") }.tool("kb_manage")
        val result = withContext(ConversationScope("c1")) { manage.run(json("action" to "rename")) }
        assertTrue(result.isError)
        assertTrue(result.text().contains("未知 action"))
    }
}