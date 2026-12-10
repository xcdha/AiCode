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
         * 71 → 72：修复 Room schema identity 迁移。
         *
         * 已发布的 1.14.0-dev.208 在部分旧库上把 user_version 升到了 71，
         * 但 room_master_table 仍保存 identityHash=f50801df32bd43a2019a19807ea34eb2。
         * 当前 Entity 对应的 identityHash 为 2a90c768bc325092836e845edea3717c。
         * 以显式 71→72 迁移让 Room 在该迁移结束后写入当前 hash，不改表结构和业务数据。
         */
        val MIGRATION_71_72 = object : Migration(71, 72) {
            override fun migrate(db: SupportSQLiteDatabase) {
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
