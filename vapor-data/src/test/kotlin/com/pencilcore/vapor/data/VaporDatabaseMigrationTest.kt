// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import androidx.sqlite.db.SupportSQLiteDatabase
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 数据库迁移的纯 JVM 单测（不需要真机 / Robolectric）：
 * 1. 迁移链路必须从 v1 连续覆盖到 [VaporDatabase.DB_VERSION]，不能断档；
 * 2. 按版本号依次「执行」全部手写迁移 SQL（用记录器解析 CREATE TABLE / ALTER TABLE ADD COLUMN / ALTER TABLE RENAME TO / DROP TABLE），
 *    最终每张表的列集合必须与 Room 实体类的字段完全一致 —— 给实体加了字段却忘了写迁移，这里会直接失败。
 *
 * 不解析索引 / 外键 / 默认值约束；这些仍由 Room 在真机打开数据库时的 TableInfo 校验兜底，导出在 schemas/ 的 JSON 可供核对。
 */
class VaporDatabaseMigrationTest {
    /** v1 初始建表列（引入 Room 迁移前就存在的四张表；之后新增的列都由 MIGRATION_x_y 补齐）。 */
    private val v1Baseline: Map<String, List<String>> = mapOf(
        "conversation" to listOf("id", "title", "createdAt", "updatedAt", "pinned"),
        "message" to listOf("rowId", "conversationId", "ordinal", "payloadJson"),
        "run" to listOf("id", "conversationId", "status", "startedAt", "endedAt"),
        "run_checkpoint" to listOf("conversationId", "runId", "transcriptJson", "updatedAt"),
    )

    /** 表名 → 实体类。Room 的 @Entity 注解是 BINARY retention，运行时反射读不到 tableName，所以在这里显式登记。 */
    private val entityTables: List<Pair<String, Class<*>>> = listOf(
        "conversation" to ConversationEntity::class.java,
        "folder" to FolderEntity::class.java,
        "project" to ProjectEntity::class.java,
        "message" to MessageEntity::class.java,
        "run" to RunEntity::class.java,
        "run_checkpoint" to RunCheckpointEntity::class.java,
        "memory" to MemoryEntity::class.java,
        "flash_capture" to FlashCaptureEntity::class.java,
        "knowledge_base" to KnowledgeBaseEntity::class.java,
        "knowledge_item" to KnowledgeItemEntity::class.java,
        "knowledge_document" to KnowledgeDocumentEntity::class.java,
        "knowledge_chunk" to KnowledgeChunkEntity::class.java,
        "knowledge_embedding" to KnowledgeEmbeddingEntity::class.java,
        "knowledge_term" to KnowledgeTermEntity::class.java,
        "kb_tag" to KbTagEntity::class.java,
        "kb_entry" to KbEntryEntity::class.java,
        "usage_record" to UsageRecordEntity::class.java,
        "experience" to ExperienceEntity::class.java,
    )

    @Test
    fun migrationChainCoversEveryVersionWithoutGaps() {
        var expectedStart = 1
        for (migration in VaporDatabase.migrations()) {
            assertEquals("迁移链路断档：期望从 v$expectedStart 开始", expectedStart, migration.startVersion)
            assertTrue("迁移必须是向上升级", migration.endVersion > migration.startVersion)
            expectedStart = migration.endVersion
        }
        assertEquals("迁移终点必须等于当前数据库版本", VaporDatabase.DB_VERSION, expectedStart)
    }

    @Test
    fun migrationChainProducesEveryColumnOfEveryEntity() {
        val tracker = SchemaTracker(v1Baseline)
        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "execSQL" -> {
                    tracker.applySql(args[0] as String)
                    null
                }
                "toString" -> "FakeSupportSQLiteDatabase"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> throw UnsupportedOperationException("迁移不应调用 SupportSQLiteDatabase.${method.name}()")
            }
        } as SupportSQLiteDatabase

        for (migration in VaporDatabase.migrations().sortedBy { it.startVersion }) {
            migration.migrate(fakeDb)
        }

        // 表集合一致
        assertEquals(
            "迁移后的表集合与实体清单不一致",
            entityTables.map { it.first }.toSet(),
            tracker.tables.keys.toSet(),
        )
        // 每张表的列集合与实体字段一致（漏写迁移 / 多写列都会失败）
        for ((table, entityClass) in entityTables) {
            val expected = entityColumns(entityClass)
            val actual = tracker.tables[table].orEmpty()
            assertEquals("表 `$table` 的列与 ${entityClass.simpleName} 不一致（是否漏了迁移 / 字段改名）", expected, actual)
        }
    }

    private fun entityColumns(entityClass: Class<*>): Set<String> =
        entityClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
            .map { it.name }
            .toSet()
}

/** 轻量 SQL 模式跟踪器：只关心「有哪些表、每张表有哪些列」。 */
private class SchemaTracker(baseline: Map<String, List<String>>) {
    val tables: MutableMap<String, MutableSet<String>> =
        baseline.mapValues { it.value.toMutableSet() }.toMutableMap()

    fun applySql(sql: String) {
        val trimmed = sql.trim()
        val upper = trimmed.uppercase(Locale.ROOT)
        when {
            upper.startsWith("CREATE TABLE") -> parseCreateTable(trimmed)
            upper.startsWith("ALTER TABLE") -> parseAlterTable(trimmed)
            upper.startsWith("DROP TABLE") -> parseDropTable(trimmed)
            // CREATE INDEX / 其他语句不影响列集合
        }
    }

    private fun parseCreateTable(sql: String) {
        val open = sql.indexOf('(')
        val close = sql.lastIndexOf(')')
        require(open > 0 && close > open) { "无法解析建表语句：$sql" }
        val table = Regex("""CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?[`"\[]?([\w]+)[`"\]]?""", RegexOption.IGNORE_CASE)
            .find(sql)?.groupValues?.get(1) ?: error("无法解析表名：$sql")
        // IF NOT EXISTS：表已存在时语句不产生改动
        if (sql.contains("IF NOT EXISTS", ignoreCase = true) && tables.containsKey(table)) return
        val columns = LinkedHashSet<String>()
        for (part in splitTopLevel(sql.substring(open + 1, close))) {
            val def = part.trim()
            if (def.isEmpty()) continue
            val head = def.uppercase(Locale.ROOT)
            if (head.startsWith("PRIMARY KEY") || head.startsWith("FOREIGN KEY") || head.startsWith("UNIQUE") ||
                head.startsWith("CHECK") || head.startsWith("CONSTRAINT")
            ) {
                continue
            }
            val column = def.substringBefore(' ').trim().trim('`', '"', '[', ']')
            if (column.isNotEmpty()) columns.add(column)
        }
        tables[table] = columns
    }

    private fun parseDropTable(sql: String) {
        val match = Regex(
            """DROP\s+TABLE\s+(?:IF\s+EXISTS\s+)?[`"\[]?([\w]+)[`"\]]?""",
            RegexOption.IGNORE_CASE,
        ).find(sql) ?: error("无法解析 DROP TABLE：$sql")
        tables.remove(match.groupValues[1])
    }

    private fun parseAlterTable(sql: String) {
        val rename = Regex(
            """ALTER\s+TABLE\s+[`"]?([\w]+)[`"]?\s+RENAME\s+TO\s+[`"]?([\w]+)[`"]?""",
            RegexOption.IGNORE_CASE,
        ).find(sql)
        if (rename != null) {
            val from = rename.groupValues[1]
            val to = rename.groupValues[2]
            val columns = tables.remove(from) ?: error("ALTER TABLE RENAME 指向不存在的表 `$from`")
            tables[to] = columns
            return
        }
        val match = Regex(
            """ALTER\s+TABLE\s+[`"]?([\w]+)[`"]?\s+ADD\s+(?:COLUMN\s+)?[`"]?([\w]+)[`"]?""",
            RegexOption.IGNORE_CASE,
        ).find(sql) ?: error("无法解析 ALTER TABLE：$sql")
        val table = match.groupValues[1]
        val column = match.groupValues[2]
        val columns = tables[table] ?: error("ALTER TABLE 指向不存在的表 `$table`")
        columns.add(column)
    }

    private fun splitTopLevel(body: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var depth = 0
        for (ch in body) {
            when (ch) {
                '(' -> {
                    depth++
                    current.append(ch)
                }
                ')' -> {
                    depth--
                    current.append(ch)
                }
                ',' -> if (depth == 0) {
                    out.add(current.toString())
                    current.setLength(0)
                } else {
                    current.append(ch)
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotBlank()) out.add(current.toString())
        return out
    }
}