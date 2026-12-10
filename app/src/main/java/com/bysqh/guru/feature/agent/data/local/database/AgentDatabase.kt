package com.bysqh.guru.feature.agent.data.local.database

import androidx.room.Database
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.RoomDatabase
import com.bysqh.guru.feature.agent.data.local.dao.AgentMessageDao
import com.bysqh.guru.feature.agent.data.local.dao.ChatSessionDao
import com.bysqh.guru.feature.agent.data.local.dao.CheckpointDao
import com.bysqh.guru.feature.agent.data.local.dao.LlmCallRecordDao
import com.bysqh.guru.feature.agent.data.local.dao.TodoItemDao
import com.bysqh.guru.feature.agent.data.local.entity.AgentMessageEntity
import com.bysqh.guru.feature.agent.data.local.entity.ChatSessionEntity
import com.bysqh.guru.feature.agent.data.local.entity.CheckpointEntity
import com.bysqh.guru.feature.agent.data.local.entity.CheckpointFileSnapshotEntity
import com.bysqh.guru.feature.agent.data.local.entity.LlmCallRecordEntity
import com.bysqh.guru.feature.agent.data.local.entity.TodoItemEntity
import com.bysqh.guru.feature.backup.data.local.dao.BackupTargetDao
import com.bysqh.guru.feature.backup.data.local.entity.BackupTargetEntity
import com.bysqh.guru.feature.settings.data.local.dao.AIProviderDao
import com.bysqh.guru.feature.settings.data.local.entity.AIProviderEntity
import com.bysqh.guru.feature.workspace.data.local.dao.RemoteConnectionDao
import com.bysqh.guru.feature.workspace.data.local.entity.RemoteConnectionEntity
import com.bysqh.guru.feature.workspace.data.local.entity.RemoteMountEntity

@Database(
    entities = [AgentMessageEntity::class, ChatSessionEntity::class, AIProviderEntity::class, RemoteConnectionEntity::class, RemoteMountEntity::class, TodoItemEntity::class, CheckpointEntity::class, CheckpointFileSnapshotEntity::class, LlmCallRecordEntity::class, BackupTargetEntity::class],
    version = AgentDatabase.SCHEMA_VERSION,
    exportSchema = true
)
abstract class AgentDatabase : RoomDatabase() {
    abstract fun agentMessageDao(): AgentMessageDao
    abstract fun chatSessionDao(): ChatSessionDao
    abstract fun aiProviderDao(): AIProviderDao
    abstract fun remoteConnectionDao(): RemoteConnectionDao
    abstract fun todoItemDao(): TodoItemDao
    abstract fun checkpointDao(): CheckpointDao
    abstract fun llmCallRecordDao(): LlmCallRecordDao
    abstract fun backupTargetDao(): BackupTargetDao

    companion object {
        const val SCHEMA_VERSION = 72

        /**
         * 70 → 71：补两列。
         *
         * 70 在两条产品线上加过不同的列——上游加 `llm_call_records.tokensEstimated`，
         * 本机这条线加过 `chat_sessions.contextStartAt`；两边的 user_version 都是 70，
         * 所以升级时不能假设「70 就是某个确定状态」。这里逐列判断再补，缺哪列补哪列。
         */
        val MIGRATION_70_71 = object : Migration(70, 71) {
            override fun migrate(db: SupportSQLiteDatabase) {
                if (!hasColumn(db, "chat_sessions", "contextStartAt")) {
                    db.execSQL(
                        "ALTER TABLE `chat_sessions` ADD COLUMN `contextStartAt` INTEGER NOT NULL DEFAULT 0"
                    )
                }
                if (!hasColumn(db, "llm_call_records", "tokensEstimated")) {
                    db.execSQL(
                        "ALTER TABLE `llm_call_records` ADD COLUMN `tokensEstimated` INTEGER NOT NULL DEFAULT 0"
                    )
                }
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS migration_history (" +
                        "version INTEGER PRIMARY KEY, script_name TEXT, executed_at INTEGER)"
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO migration_history (version, script_name, executed_at) VALUES (?, ?, ?)",
                    arrayOf<Any>(71, "71_add_llm_call_tokens_estimated.sql", System.currentTimeMillis())
                )
            }
        }

        /**
         * 71 → 72：修复 Room schema identity 并统一 contextStartAt 列定义。
         *
         * 已发布的 1.14.0-dev.208 在部分旧库上把 user_version 升到了 71，
         * 但 room_master_table 仍保存 identityHash=f50801df32bd43a2019a19807ea34eb2。
         * 该 hash 对应的 chat_sessions.contextStartAt 没有 SQLite DEFAULT；当前 schema
         * 增补了 DEFAULT 0。这里重建 chat_sessions 时保留每行数据、列及索引，再由 Room
         * 在迁移后写入当前 identityHash=2a90c768bc325092836e845edea3717c。
         */
        val MIGRATION_71_72 = object : Migration(71, 72) {
            override fun migrate(db: SupportSQLiteDatabase) {
                if (!hasColumn(db, "chat_sessions", "contextStartAt")) {
                    db.execSQL(
                        "ALTER TABLE `chat_sessions` ADD COLUMN `contextStartAt` INTEGER NOT NULL DEFAULT 0"
                    )
                }
                if (!hasColumn(db, "llm_call_records", "tokensEstimated")) {
                    db.execSQL(
                        "ALTER TABLE `llm_call_records` ADD COLUMN `tokensEstimated` INTEGER NOT NULL DEFAULT 0"
                    )
                }
                normalizeChatSessionsDefault(db)
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS migration_history (" +
                        "version INTEGER PRIMARY KEY, script_name TEXT, executed_at INTEGER)"
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO migration_history (version, script_name, executed_at) VALUES (?, ?, ?)",
                    arrayOf<Any>(72, "72_room_identity_compatibility.sql", System.currentTimeMillis())
                )
            }
        }

        /** 1.14.0-dev.208 的 f508 identity 对应 contextStartAt 没有数据库 DEFAULT。 */
        private fun normalizeChatSessionsDefault(db: SupportSQLiteDatabase) {
            if (columnDefault(db, "chat_sessions", "contextStartAt") == "0") return

            db.execSQL("DROP INDEX IF EXISTS `index_chat_sessions_workspacePath`")
            db.execSQL("DROP INDEX IF EXISTS `index_chat_sessions_backendInstanceId_workspaceId`")
            db.execSQL("ALTER TABLE `chat_sessions` RENAME TO `chat_sessions_legacy_71`")
            db.execSQL(
                "CREATE TABLE `chat_sessions` (" +
                    "`id` TEXT NOT NULL, `title` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                    "`updatedAt` INTEGER NOT NULL, `workspacePath` TEXT NOT NULL, `mode` TEXT NOT NULL, " +
                    "`modeBeforePlan` TEXT, `goal` TEXT, `goalStatus` TEXT, `goalTurnCount` INTEGER NOT NULL, " +
                    "`goalStartInputTokens` INTEGER NOT NULL, `goalStartOutputTokens` INTEGER NOT NULL, " +
                    "`reasoningEffort` TEXT NOT NULL, `fastMode` INTEGER NOT NULL DEFAULT 0, " +
                    "`providerId` TEXT, `model` TEXT, `totalInputTokens` INTEGER NOT NULL, " +
                    "`totalOutputTokens` INTEGER NOT NULL, `lastInputTokens` INTEGER NOT NULL, " +
                    "`isPinned` INTEGER NOT NULL, `parentId` TEXT, `subagentType` TEXT, " +
                    "`workflowId` TEXT, `workflowState` TEXT, `backendInstanceId` TEXT, " +
                    "`workspaceId` TEXT, `contextStartAt` INTEGER NOT NULL DEFAULT 0, " +
                    "PRIMARY KEY(`id`))"
            )
            db.execSQL(
                "INSERT INTO `chat_sessions` (" +
                    "`id`,`title`,`createdAt`,`updatedAt`,`workspacePath`,`mode`,`modeBeforePlan`," +
                    "`goal`,`goalStatus`,`goalTurnCount`,`goalStartInputTokens`,`goalStartOutputTokens`," +
                    "`reasoningEffort`,`fastMode`,`providerId`,`model`,`totalInputTokens`,`totalOutputTokens`," +
                    "`lastInputTokens`,`isPinned`,`parentId`,`subagentType`,`workflowId`,`workflowState`," +
                    "`backendInstanceId`,`workspaceId`,`contextStartAt`) " +
                    "SELECT `id`,`title`,`createdAt`,`updatedAt`,`workspacePath`,`mode`,`modeBeforePlan`," +
                    "`goal`,`goalStatus`,`goalTurnCount`,`goalStartInputTokens`,`goalStartOutputTokens`," +
                    "`reasoningEffort`,`fastMode`,`providerId`,`model`,`totalInputTokens`,`totalOutputTokens`," +
                    "`lastInputTokens`,`isPinned`,`parentId`,`subagentType`,`workflowId`,`workflowState`," +
                    "`backendInstanceId`,`workspaceId`,`contextStartAt` " +
                    "FROM `chat_sessions_legacy_71`"
            )
            db.execSQL("DROP TABLE `chat_sessions_legacy_71`")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_chat_sessions_workspacePath` " +
                    "ON `chat_sessions` (`workspacePath`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_chat_sessions_backendInstanceId_workspaceId` " +
                    "ON `chat_sessions` (`backendInstanceId`, `workspaceId`)"
            )
        }

        private fun columnDefault(db: SupportSQLiteDatabase, table: String, column: String): String? =
            db.query("PRAGMA table_info(`$table`)").use { c ->
                val nameIdx = c.getColumnIndex("name")
                val defaultIdx = c.getColumnIndex("dflt_value")
                while (c.moveToNext()) {
                    if (nameIdx >= 0 && c.getString(nameIdx) == column) {
                        return if (defaultIdx >= 0 && !c.isNull(defaultIdx)) c.getString(defaultIdx) else null
                    }
                }
                null
            }

        private fun hasColumn(db: SupportSQLiteDatabase, table: String, column: String): Boolean =
            db.query("PRAGMA table_info(`$table`)").use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    if (nameIdx >= 0 && c.getString(nameIdx) == column) return true
                }
                false
            }

        /** 数据库文件名（落在 `databases/` 下，另有 Room 默认 WAL 模式产生的 `-wal`/`-shm`）。 */
        const val DATABASE_NAME = "guru_agent_db"
    }
}
