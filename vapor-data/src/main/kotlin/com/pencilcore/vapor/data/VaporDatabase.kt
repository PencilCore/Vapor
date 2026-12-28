// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** 数据库结构版本：新增迁移后 +1，并同步 [VaporDatabase.migrations] 与伴生对象里的 [VaporDatabase.DB_VERSION]。 */
internal const val VAPOR_DB_VERSION = 26

@Database(
    entities = [
        ConversationEntity::class,
        FolderEntity::class,
        ProjectEntity::class,
        MessageEntity::class,
        RunEntity::class,
        RunCheckpointEntity::class,
        MemoryEntity::class,
        FlashCaptureEntity::class,
        KnowledgeBaseEntity::class,
        KnowledgeItemEntity::class,
        KnowledgeDocumentEntity::class,
        KnowledgeChunkEntity::class,
        KnowledgeEmbeddingEntity::class,
        KnowledgeTermEntity::class,
        KbTagEntity::class,
        KbEntryEntity::class,
        UsageRecordEntity::class,
        ExperienceEntity::class,
    ],
    version = VAPOR_DB_VERSION,
    exportSchema = true,
)
abstract class VaporDatabase : RoomDatabase() {
    abstract fun dao(): VaporDao

    abstract fun knowledgeDao(): KnowledgeDao

    companion object {
        const val NAME = "vapor.db"

        /** 当前数据库结构版本（给备份 manifest、迁移测试等外部代码读取）。 */
        const val DB_VERSION = VAPOR_DB_VERSION

        /**
         * 按版本升序排列的全部迁移清单；[create] 与 [VaporDatabaseMigrationTest] 共用这一份，
         * 避免新增迁移时只改了 addMigrations 却漏进测试 / 留出断档。
         */
        fun migrations(): List<Migration> = listOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
        )

        /** v2：conversation 表新增 folderId 列及索引，用于会话文件夹分组。 */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `conversation` ADD COLUMN `folderId` TEXT")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_conversation_folderId` ON `conversation` (`folderId`)",
                )
                // 列序/类型/非空约束需与 Room 依据 FolderEntity 生成的建表语句一致，否则迁移后校验失败。
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `folder` (" +
                        "`id` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
            }
        }

        /** v3：新增 folder 表（会话文件夹分组）；会话仍通过 conversation.folderId 关联，删除文件夹不删会话。 */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `folder` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
            }
        }

        /** v4：新增 memory 表（记忆库条目：三指上滑闪记的截图路径、读屏文本与来源信息）。 */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `memory` (" +
                        "`id` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`text` TEXT NOT NULL, " +
                        "`imagePath` TEXT, " +
                        "`sourcePackage` TEXT, " +
                        "`sourceApp` TEXT, " +
                        "`sourceTitle` TEXT, " +
                        "`source` TEXT NOT NULL, " +
                        "`pinned` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_createdAt` ON `memory` (`createdAt`)")
            }
        }

        /** v5：conversation 表新增 activeLeafId（会话树当前停留的叶子节点，消息的 parentId 存在 payloadJson 里）。 */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `conversation` ADD COLUMN `activeLeafId` INTEGER")
            }
        }

        /** v6：知识库（base / item / document / chunk / embedding / term）与 conversation.knowledgeBaseIds。 */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `knowledge_base` (" +
                        "`id` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`description` TEXT NOT NULL, " +
                        "`embeddingProviderId` TEXT, " +
                        "`embeddingModelId` TEXT, " +
                        "`embeddingDimensions` INTEGER, " +
                        "`rerankProviderId` TEXT, " +
                        "`rerankModelId` TEXT, " +
                        "`chunkSize` INTEGER NOT NULL, " +
                        "`chunkOverlap` INTEGER NOT NULL, " +
                        "`chunkStrategy` TEXT NOT NULL, " +
                        "`chunkSeparator` TEXT NOT NULL, " +
                        "`threshold` REAL, " +
                        "`documentCount` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `knowledge_item` (" +
                        "`id` TEXT NOT NULL, " +
                        "`baseId` TEXT NOT NULL, " +
                        "`parentId` TEXT, " +
                        "`type` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`source` TEXT NOT NULL, " +
                        "`relativePath` TEXT, " +
                        "`status` TEXT NOT NULL, " +
                        "`error` TEXT, " +
                        "`chunkCount` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`), " +
                        "FOREIGN KEY(`baseId`) REFERENCES `knowledge_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_item_baseId_status` ON `knowledge_item` (`baseId`, `status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_item_baseId_parentId` ON `knowledge_item` (`baseId`, `parentId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_item_baseId` ON `knowledge_item` (`baseId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `knowledge_document` (" +
                        "`itemId` TEXT NOT NULL, " +
                        "`baseId` TEXT NOT NULL, " +
                        "`text` TEXT NOT NULL, " +
                        "`contentHash` TEXT NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`itemId`), " +
                        "FOREIGN KEY(`itemId`) REFERENCES `knowledge_item`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_document_baseId` ON `knowledge_document` (`baseId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `knowledge_chunk` (" +
                        "`id` TEXT NOT NULL, " +
                        "`baseId` TEXT NOT NULL, " +
                        "`itemId` TEXT NOT NULL, " +
                        "`unitIndex` INTEGER NOT NULL, " +
                        "`charStart` INTEGER NOT NULL, " +
                        "`charEnd` INTEGER NOT NULL, " +
                        "`tokenCount` INTEGER NOT NULL, " +
                        "`embeddingHash` TEXT, " +
                        "PRIMARY KEY(`id`), " +
                        "FOREIGN KEY(`itemId`) REFERENCES `knowledge_item`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_chunk_itemId_unitIndex` ON `knowledge_chunk` (`itemId`, `unitIndex`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_chunk_baseId` ON `knowledge_chunk` (`baseId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_chunk_embeddingHash` ON `knowledge_chunk` (`embeddingHash`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `knowledge_embedding` (" +
                        "`id` TEXT NOT NULL, " +
                        "`modelId` TEXT NOT NULL, " +
                        "`dimensions` INTEGER NOT NULL, " +
                        "`vector` BLOB NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `knowledge_term` (" +
                        "`chunkId` TEXT NOT NULL, " +
                        "`term` TEXT NOT NULL, " +
                        "`baseId` TEXT NOT NULL, " +
                        "`tf` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`chunkId`, `term`), " +
                        "FOREIGN KEY(`chunkId`) REFERENCES `knowledge_chunk`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_knowledge_term_baseId_term` ON `knowledge_term` (`baseId`, `term`)")
                db.execSQL("ALTER TABLE `conversation` ADD COLUMN `knowledgeBaseIds` TEXT")
            }
        }

        /** v7：memory 表新增 AI 分析结果（分类 / 摘要 / 详情 / 标签 / 分析时间）与知识库条目 id。 */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `aiCategory` TEXT")
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `aiSummary` TEXT")
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `aiDetails` TEXT")
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `aiTags` TEXT")
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `analyzedAt` INTEGER")
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `knowledgeItemId` TEXT")
            }
        }

        /** v8：新增 usage_record 表（模型用量流水），用于「总用量」累计统计；独立于会话与转录，压缩/删除不丢。 */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `usage_record` (" +
                        "`id` TEXT NOT NULL, " +
                        "`conversationId` TEXT NOT NULL, " +
                        "`model` TEXT NOT NULL, " +
                        "`input` INTEGER NOT NULL, " +
                        "`output` INTEGER NOT NULL, " +
                        "`cacheRead` INTEGER NOT NULL, " +
                        "`cacheWrite` INTEGER NOT NULL, " +
                        "`reasoning` INTEGER NOT NULL, " +
                        "`durationMs` INTEGER NOT NULL, " +
                        "`timestamp` INTEGER NOT NULL, " +
                        "`isSubagent` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_usage_record_conversationId` ON `usage_record` (`conversationId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_usage_record_timestamp` ON `usage_record` (`timestamp`)")
            }
        }

        /** v9：conversation 表新增 personaId（会话绑定的人格 id；null 表示未使用人格）。 */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `conversation` ADD COLUMN `personaId` TEXT")
            }
        }

        /** v10：conversation 表新增 tags 列（会话标签，逗号分隔）。 */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `conversation` ADD COLUMN `tags` TEXT")
            }
        }

        /** v11：memory 表新增通用结构化结果 aiFields（单条字段 JSON）与 aiItems（多条明细 JSON）。 */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `aiFields` TEXT")
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `aiItems` TEXT")
            }
        }

        /** v12：知识库按标签分类——kb_tag（标签模板）与 kb_entry（标签下的结构化记录，可关联闪记 noteId）。 */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `kb_tag` (" +
                        "`id` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`description` TEXT NOT NULL, " +
                        "`fieldsJson` TEXT NOT NULL, " +
                        "`autoAnalyze` INTEGER NOT NULL, " +
                        "`builtin` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `kb_entry` (" +
                        "`id` TEXT NOT NULL, " +
                        "`tagId` TEXT NOT NULL, " +
                        "`fieldsJson` TEXT NOT NULL, " +
                        "`noteId` TEXT, " +
                        "`noteTitle` TEXT, " +
                        "`rawText` TEXT, " +
                        "`auto` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_kb_entry_tagId` ON `kb_entry` (`tagId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_kb_entry_noteId` ON `kb_entry` (`noteId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_kb_entry_createdAt` ON `kb_entry` (`createdAt`)")
            }
        }

        /** v13：新增 experience 表（自动化 · 经验库：可复用操作经验卡，含触发、步骤、坑、验证、置信度与复用反馈）。 */
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `experience` (" +
                        "`id` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`trigger` TEXT NOT NULL, " +
                        "`keywords` TEXT NOT NULL, " +
                        "`stepsJson` TEXT NOT NULL, " +
                        "`preconditions` TEXT, " +
                        "`pitfallsJson` TEXT NOT NULL, " +
                        "`verification` TEXT, " +
                        "`sourceConversationId` TEXT, " +
                        "`sourceTitle` TEXT, " +
                        "`kind` TEXT NOT NULL, " +
                        "`confidence` REAL NOT NULL, " +
                        "`hitCount` INTEGER NOT NULL, " +
                        "`lastUsedAt` INTEGER, " +
                        "`status` TEXT NOT NULL, " +
                        "`auto` INTEGER NOT NULL, " +
                        "`lastFeedback` TEXT, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_experience_updatedAt` ON `experience` (`updatedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_experience_status` ON `experience` (`status`)")
            }
        }

        /** v14：conversation 表新增 chatOnly 列（会话对话模式：1 = 聊天模式，不向模型下发工具）。 */
        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `conversation` ADD COLUMN `chatOnly` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v15：experience 表新增 failCount（连续失败次数，成功后清零）与 lastFailedAt（最近一次失败反馈时间），用于错误经验卡自动降权/停止召回。 */
        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `experience` ADD COLUMN `failCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `experience` ADD COLUMN `lastFailedAt` INTEGER")
            }
        }

        /** v16：experience 表新增 appHints（针对的 App 应用名/包名 JSON 数组），用于「当前虚拟屏/前台应用」状态触发加权。 */
        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `experience` ADD COLUMN `appHints` TEXT")
            }
        }

        /** v17：memory 表新增长期记忆元数据（kind / confidence / lastUsedAt / hitCount / auto），支撑常驻画像与自动召回。 */
        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `kind` TEXT NOT NULL DEFAULT 'note'")
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `confidence` REAL NOT NULL DEFAULT 1.0")
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `lastUsedAt` INTEGER")
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `hitCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `auto` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v18：kb_tag 新增 templateVersion（内置标签模板定义版本），让以后升级内置模板时能区分「用户改过」与「原样内置」。 */
        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `kb_tag` ADD COLUMN `templateVersion` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v19：memory 表新增 trashedAt（回收站标记；null = 正常列表，非空 = 进入回收站，可恢复或彻底删除）。 */
        private val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `trashedAt` INTEGER")
            }
        }

        /**
         * v20：闪记与记忆库隔离——新增 flash_capture 表（闪记只属于知识库）；
         * 把 memory 表里历史上落库的闪记（source 不是 note 的行）原样搬到 flash_capture，再从 memory 删除。
         */
        private val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `flash_capture` (" +
                        "`id` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`text` TEXT NOT NULL, " +
                        "`imagePath` TEXT, " +
                        "`sourcePackage` TEXT, " +
                        "`sourceApp` TEXT, " +
                        "`sourceTitle` TEXT, " +
                        "`source` TEXT NOT NULL, " +
                        "`aiCategory` TEXT, " +
                        "`aiSummary` TEXT, " +
                        "`aiDetails` TEXT, " +
                        "`aiTags` TEXT, " +
                        "`aiFields` TEXT, " +
                        "`aiItems` TEXT, " +
                        "`analyzedAt` INTEGER, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_flash_capture_createdAt` ON `flash_capture` (`createdAt`)")
                db.execSQL(
                    "INSERT OR REPLACE INTO `flash_capture` (" +
                        "`id`, `createdAt`, `title`, `text`, `imagePath`, `sourcePackage`, `sourceApp`, `sourceTitle`, `source`, " +
                        "`aiCategory`, `aiSummary`, `aiDetails`, `aiTags`, `aiFields`, `aiItems`, `analyzedAt`) " +
                        "SELECT `id`, `createdAt`, `title`, `text`, `imagePath`, `sourcePackage`, `sourceApp`, `sourceTitle`, `source`, " +
                        "`aiCategory`, `aiSummary`, `aiDetails`, `aiTags`, `aiFields`, `aiItems`, `analyzedAt` " +
                        "FROM `memory` WHERE `source` <> 'note'",
                )
                db.execSQL("DELETE FROM `memory` WHERE `source` <> 'note'")
            }
        }

        /** v21：conversation 表新增 trashedAt / archivedAt（会话回收站与归档）。 */
        private val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `conversation` ADD COLUMN `trashedAt` INTEGER")
                db.execSQL("ALTER TABLE `conversation` ADD COLUMN `archivedAt` INTEGER")
            }
        }

        /** v22：闪记回收站——flash_capture 表新增 trashedAt（进入回收站时间）与 trashedKbEntries（随闪记移走的知识库记录条数）。 */
        private val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `flash_capture` ADD COLUMN `trashedAt` INTEGER")
                db.execSQL("ALTER TABLE `flash_capture` ADD COLUMN `trashedKbEntries` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v23：conversation 表新增 icon（自动总结标题时一起生成的单个 emoji 图标）。 */
        private val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `conversation` ADD COLUMN `icon` TEXT")
            }
        }

        /** v24：新增 project 表；conversation 新增 projectId 及索引（项目容器，删项目只解绑会话）。 */
        private val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `project` (" +
                        "`id` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, " +
                        "`description` TEXT NOT NULL, `instructions` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
                db.execSQL("ALTER TABLE `conversation` ADD COLUMN `projectId` TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_conversation_projectId` ON `conversation` (`projectId`)")
            }
        }

        /**
         * v25：conversation 表去掉 icon 列（连同各会话已存的图标数据一起清掉）。
         * minSdk 26 对应的 SQLite 不支持 DROP COLUMN，按官方重建表流程：建新表 → 拷贝数据 → 删旧表 → 改名 → 补索引。
         * Room 只在 onOpen 里执行 `PRAGMA foreign_keys = ON`，迁移事务期间外键约束处于关闭状态，
         * 因此 DROP TABLE `conversation` 不会触发 message 表的 ON DELETE CASCADE 误删消息。
         */
        private val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE `conversation_new` (" +
                        "`id` TEXT NOT NULL, `title` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "`pinned` INTEGER NOT NULL, `folderId` TEXT, `projectId` TEXT, `activeLeafId` INTEGER, " +
                        "`knowledgeBaseIds` TEXT, `personaId` TEXT, `tags` TEXT, `chatOnly` INTEGER NOT NULL DEFAULT 0, " +
                        "`trashedAt` INTEGER, `archivedAt` INTEGER, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "INSERT INTO `conversation_new` (" +
                        "`id`, `title`, `createdAt`, `updatedAt`, `pinned`, `folderId`, `projectId`, `activeLeafId`, " +
                        "`knowledgeBaseIds`, `personaId`, `tags`, `chatOnly`, `trashedAt`, `archivedAt`) " +
                        "SELECT `id`, `title`, `createdAt`, `updatedAt`, `pinned`, `folderId`, `projectId`, `activeLeafId`, " +
                        "`knowledgeBaseIds`, `personaId`, `tags`, `chatOnly`, `trashedAt`, `archivedAt` FROM `conversation`",
                )
                db.execSQL("DROP TABLE `conversation`")
                db.execSQL("ALTER TABLE `conversation_new` RENAME TO `conversation`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_conversation_folderId` ON `conversation` (`folderId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_conversation_projectId` ON `conversation` (`projectId`)")
            }
        }

        /** v26：memory 表新增 personaId（所属人格 id，空串 = 默认人格）；已有记忆默认归入默认人格。 */
        private val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `memory` ADD COLUMN `personaId` TEXT NOT NULL DEFAULT ''")
            }
        }

        @Volatile
        private var instance: VaporDatabase? = null

        /** 进程内单例：界面（ChatViewModel）、记忆库与无障碍服务共用同一个数据库实例，避免多实例 WAL 竞争。 */
        fun create(context: Context): VaporDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    VaporDatabase::class.java,
                    NAME,
                ).addMigrations(*migrations().toTypedArray()).build().also { instance = it }
            }
    }
}