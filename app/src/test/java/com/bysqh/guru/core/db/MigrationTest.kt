package com.bysqh.guru.core.db

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bysqh.guru.feature.agent.data.local.database.AgentDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Room 官方迁移测试（Robolectric，JVM 上跑真实的 Android SQLite）。
 *
 * 本容器（Android 宿主上的 PRoot）JVM 加载不了 Robolectric 的 conscrypt native 库
 * （UnsatisfiedLinkError，java.library.path 指向 /data/app、/system 等 Android 路径），
 * 故用 [guardEnvironment] 在非标准 Linux 环境跳过——跳过不算失败；
 * CI（ubuntu x86_64）与普通开发机上真实执行。
 *
 * 历史版本（8~49）的 schema json 当年未导出，[MigrationTestHelper] 只能覆盖
 * 「当前版本及以后」的路径；历史路径的连续/无重复由 [MigrationFilesParseTest] 与
 * scripts/check_migrations.py 双向兜底。
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val dbName = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AgentDatabase::class.java
    )

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    /** Use the same compatibility edges as production; they replace their corresponding SQL assets. */
    private fun migrations() = MigrationLoader.loadMigrations(
        context,
        arrayOf(AgentDatabase.MIGRATION_70_71, AgentDatabase.MIGRATION_71_72)
    )

    /** Rebuild the released dev.208 table shape: contextStartAt existed without a SQL DEFAULT. */
    private fun recreateChatSessionsWithoutContextDefault(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `chat_sessions` RENAME TO `chat_sessions_with_new_default`")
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
                "`workspaceId` TEXT, `contextStartAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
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
                "FROM `chat_sessions_with_new_default`"
        )
        db.execSQL("DROP TABLE `chat_sessions_with_new_default`")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_chat_sessions_workspacePath` " +
                "ON `chat_sessions` (`workspacePath`)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_chat_sessions_backendInstanceId_workspaceId` " +
                "ON `chat_sessions` (`backendInstanceId`, `workspaceId`)"
        )
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun guardEnvironment() {
            val androidContainer = File("/system").exists() ||
                System.getProperty("java.library.path")?.contains("/data/app") == true
            assumeTrue("Robolectric 仅支持标准 Linux/CI 环境（当前为 Android PRoot 容器，会 UnsatisfiedLinkError）", !androidContainer)
        }
    }

    @Test
    fun migrate_released_71_identity_f508_to_72_accepts_existing_database() {
        helper.createDatabase(dbName, 71).use { db ->
            recreateChatSessionsWithoutContextDefault(db)
            val legacyDefault = db.query("PRAGMA table_info(`chat_sessions`)").use { cursor ->
                var value: String? = null
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == "contextStartAt") {
                        value = if (cursor.isNull(4)) null else cursor.getString(4)
                    }
                }
                value
            }
            assertEquals(null, legacyDefault)
            db.execSQL(
                "UPDATE `room_master_table` SET `identity_hash`='f50801df32bd43a2019a19807ea34eb2' WHERE `id`=42"
            )
            db.execSQL(
                "CREATE TABLE `migration_history` (version INTEGER PRIMARY KEY, script_name TEXT, executed_at INTEGER)"
            )
            db.execSQL(
                "INSERT INTO `migration_history` (version, script_name, executed_at) VALUES (71, '71_add_llm_call_tokens_estimated.sql', 0)"
            )
            assertEquals(71, db.version)
            db.query("SELECT `identity_hash` FROM `room_master_table` WHERE `id`=42").use {
                assertTrue(it.moveToFirst())
                assertEquals("f50801df32bd43a2019a19807ea34eb2", it.getString(0))
            }
            db.execSQL(
                "INSERT INTO `chat_sessions` " +
                    "(`id`,`title`,`createdAt`,`updatedAt`,`workspacePath`,`mode`,`goalTurnCount`," +
                    "`goalStartInputTokens`,`goalStartOutputTokens`,`reasoningEffort`,`fastMode`," +
                    "`totalInputTokens`,`totalOutputTokens`,`lastInputTokens`,`isPinned`,`contextStartAt`) " +
                    "VALUES ('identity-compat','Identity compatibility',1,2,'/workspace','DEFAULT',0,0,0,'',0,0,0,0,0,987654321)"
            )
            db.execSQL(
                "INSERT INTO `llm_call_records` " +
                    "(`kind`,`inputTokens`,`outputTokens`,`cachedInputTokens`,`cacheCreationTokens`," +
                    "`status`,`retryCount`,`createdAt`,`tokensEstimated`) VALUES ('chat',7,9,0,0,'success',0,3,1)"
            )
        }

        val db = Room.databaseBuilder(context, AgentDatabase::class.java, dbName)
            .addMigrations(*migrations())
            .build()
        val sqlite = db.openHelper.writableDatabase
        assertEquals(72, sqlite.version)
        sqlite.query("SELECT `contextStartAt` FROM `chat_sessions` WHERE `id`='identity-compat'").use {
            assertTrue(it.moveToFirst())
            assertEquals(987654321L, it.getLong(0))
        }
        sqlite.query("SELECT `tokensEstimated` FROM `llm_call_records`").use {
            assertTrue(it.moveToFirst())
            assertEquals(1L, it.getLong(0))
        }
        sqlite.query("SELECT `identity_hash` FROM `room_master_table` WHERE `id`=42").use {
            assertTrue(it.moveToFirst())
            assertEquals("2a90c768bc325092836e845edea3717c", it.getString(0))
        }
        sqlite.query("SELECT `script_name` FROM `migration_history` WHERE `version`=72").use {
            assertTrue(it.moveToFirst())
            assertEquals("72_room_identity_compatibility.sql", it.getString(0))
        }
        db.close()
    }

    @Test
    fun open_current_schema_passes_identity_check() {
        helper.createDatabase(dbName, AgentDatabase.SCHEMA_VERSION).close()

        val db = Room.databaseBuilder(context, AgentDatabase::class.java, dbName)
            .addMigrations(*migrations())
            .build()
        // 打开即触发 Room 的 identity/schema 校验，entity 与迁移产物不符会抛异常
        db.openHelper.writableDatabase
        db.close()
    }

    /**
     * 非正常降级会留下「user_version 落后于 migration_history」的库：旧版的
     * fallbackToDestructiveMigration 只 DROP Room 实体表再按旧 schema 重建（migration_history
     * 不在实体表之列因而保留），并把 user_version 置回旧值。升级时 Room 会把整条迁移链重放，
     * 历史表写入必须幂等，否则抛 SQLiteConstraintException:
     * UNIQUE constraint failed: migration_history.version。
     */
    @Test
    fun replaying_migrations_with_prerecorded_history_rows() {
        helper.createDatabase(dbName, 50).apply {
            execSQL(
                "CREATE TABLE IF NOT EXISTS migration_history (" +
                        "version INTEGER PRIMARY KEY, script_name TEXT, executed_at INTEGER)"
            )
            for (version in 51..AgentDatabase.SCHEMA_VERSION) {
                execSQL(
                    "INSERT INTO migration_history (version, script_name, executed_at) " +
                            "VALUES ($version, 'prerecorded', 0)"
                )
            }
        }.close()

        val db = Room.databaseBuilder(context, AgentDatabase::class.java, dbName)
            .addMigrations(*migrations())
            .build()
        val columns = mutableSetOf<String>()
        db.openHelper.writableDatabase
            .query("PRAGMA table_info(`ai_providers`)")
            .use { cursor -> while (cursor.moveToNext()) columns += cursor.getString(1) }
        db.close()

        assertTrue(
            "重放迁移应补回 53/54 加入的两列，实际列：$columns",
            columns.containsAll(listOf("scriptParams", "customHeaders"))
        )
    }

    /**
     * 未来新增迁移（51+）时把 @AutoMigration/新迁移加进来后在此补升级用例：
     * createDatabase(50) → 跑迁移数组 → 断言新列/新表及数据库版本正确。
     */
    @Test
    fun migrate_guru_70_to_72_preserves_context_and_adds_estimated_tokens() {
        helper.createDatabase(dbName, 70).use { db ->
            db.execSQL(
                "CREATE TABLE `migration_history` (version INTEGER PRIMARY KEY, script_name TEXT, executed_at INTEGER)"
            )
            db.execSQL(
                "INSERT INTO `migration_history` (version, script_name, executed_at) VALUES (70, '70_add_session_context_start_at.sql', 0)"
            )
            db.execSQL(
                "INSERT INTO `chat_sessions` " +
                    "(`id`,`title`,`createdAt`,`updatedAt`,`workspacePath`,`mode`,`goalTurnCount`," +
                    "`goalStartInputTokens`,`goalStartOutputTokens`,`reasoningEffort`,`fastMode`," +
                    "`totalInputTokens`,`totalOutputTokens`,`lastInputTokens`,`isPinned`,`contextStartAt`) " +
                    "VALUES ('session-guru','Guru 70',1,2,'/workspace','DEFAULT',0,0,0,'',0,0,0,0,0,1234)"
            )
            db.execSQL(
                "INSERT INTO `llm_call_records` " +
                    "(`kind`,`inputTokens`,`outputTokens`,`cachedInputTokens`,`cacheCreationTokens`," +
                    "`status`,`retryCount`,`createdAt`) VALUES ('chat',10,20,0,0,'success',0,3)"
            )
        }
        val db = Room.databaseBuilder(context, AgentDatabase::class.java, dbName)
            .addMigrations(*migrations())
            .build()
        val sqlite = db.openHelper.writableDatabase
        sqlite.query("SELECT `contextStartAt` FROM `chat_sessions` WHERE `id`='session-guru'").use {
            assertTrue(it.moveToFirst())
            assertEquals(1234L, it.getLong(0))
        }
        sqlite.query("SELECT `tokensEstimated` FROM `llm_call_records`").use {
            assertTrue(it.moveToFirst())
            assertEquals(0L, it.getLong(0))
        }
        assertEquals(72, sqlite.version)
        sqlite.query("SELECT `script_name` FROM `migration_history` WHERE `version`=70").use {
            assertTrue(it.moveToFirst())
            assertEquals("70_add_session_context_start_at.sql", it.getString(0))
        }
        sqlite.query("SELECT `script_name` FROM `migration_history` WHERE `version`=71").use {
            assertTrue(it.moveToFirst())
            assertEquals("71_add_llm_call_tokens_estimated.sql", it.getString(0))
        }
        sqlite.query("SELECT `script_name` FROM `migration_history` WHERE `version`=72").use {
            assertTrue(it.moveToFirst())
            assertEquals("72_room_identity_compatibility.sql", it.getString(0))
        }
        db.close()
    }

    @Test
    fun migrate_upstream_70_to_72_preserves_estimated_tokens_and_adds_context() {
        helper.createDatabase(dbName, 69).use { db ->
            db.execSQL("ALTER TABLE `llm_call_records` ADD COLUMN `tokensEstimated` INTEGER NOT NULL DEFAULT 0")
            db.execSQL(
                "CREATE TABLE `migration_history` (version INTEGER PRIMARY KEY, script_name TEXT, executed_at INTEGER)"
            )
            db.execSQL(
                "INSERT INTO `migration_history` (version, script_name, executed_at) VALUES (70, '70_add_llm_call_tokens_estimated.sql', 0)"
            )
            db.execSQL(
                "INSERT INTO `chat_sessions` " +
                    "(`id`,`title`,`createdAt`,`updatedAt`,`workspacePath`,`mode`,`goalTurnCount`," +
                    "`goalStartInputTokens`,`goalStartOutputTokens`,`reasoningEffort`,`fastMode`," +
                    "`totalInputTokens`,`totalOutputTokens`,`lastInputTokens`,`isPinned`) " +
                    "VALUES ('session-upstream','Upstream 70',1,2,'/workspace','DEFAULT',0,0,0,'',0,0,0,0,0)"
            )
            db.execSQL(
                "INSERT INTO `llm_call_records` " +
                    "(`kind`,`inputTokens`,`outputTokens`,`cachedInputTokens`,`cacheCreationTokens`," +
                    "`status`,`retryCount`,`createdAt`,`tokensEstimated`) VALUES ('chat',10,20,0,0,'success',0,3,1)"
            )
            db.execSQL("PRAGMA user_version=70")
        }
        val db = Room.databaseBuilder(context, AgentDatabase::class.java, dbName)
            .addMigrations(*migrations())
            .build()
        val sqlite = db.openHelper.writableDatabase
        sqlite.query("SELECT `contextStartAt` FROM `chat_sessions` WHERE `id`='session-upstream'").use {
            assertTrue(it.moveToFirst())
            assertEquals(0L, it.getLong(0))
        }
        sqlite.query("SELECT `tokensEstimated` FROM `llm_call_records`").use {
            assertTrue(it.moveToFirst())
            assertEquals(1L, it.getLong(0))
        }
        sqlite.query("SELECT `script_name` FROM `migration_history` WHERE `version`=70").use {
            assertTrue(it.moveToFirst())
            assertEquals("70_add_llm_call_tokens_estimated.sql", it.getString(0))
        }
        sqlite.query("SELECT `script_name` FROM `migration_history` WHERE `version`=71").use {
            assertTrue(it.moveToFirst())
            assertEquals("71_add_llm_call_tokens_estimated.sql", it.getString(0))
        }
        sqlite.query("SELECT `script_name` FROM `migration_history` WHERE `version`=72").use {
            assertTrue(it.moveToFirst())
            assertEquals("72_room_identity_compatibility.sql", it.getString(0))
        }
        assertEquals(72, sqlite.version)
        db.close()
    }

    @Test
    fun migrate_66_to_67_addsFastModeDefaultingOff() {
        helper.createDatabase(dbName, 66).close()

        val db = Room.databaseBuilder(context, AgentDatabase::class.java, dbName)
            .addMigrations(*migrations())
            .build()
        var fastModeDefault: String? = null
        db.openHelper.writableDatabase
            .query("PRAGMA table_info(`chat_sessions`)")
            .use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == "fastMode") fastModeDefault = cursor.getString(4)
                }
            }
        db.close()

        assertEquals("迁移 67 应新增默认关闭的 fastMode 列", "0", fastModeDefault)
    }

    @Test
    fun migrate_58_to_59_adds_backup_targets() {
        helper.createDatabase(dbName, 58).close()

        val db = Room.databaseBuilder(context, AgentDatabase::class.java, dbName)
            .addMigrations(*migrations())
            .build()
        val tables = mutableSetOf<String>()
        db.openHelper.writableDatabase
            .query("SELECT name FROM sqlite_master WHERE type='table'")
            .use { cursor -> while (cursor.moveToNext()) tables += cursor.getString(0) }
        db.close()

        assertTrue(
            "迁移 59 应新增 backup_targets 表，实际表：$tables",
            tables.contains("backup_targets")
        )
    }
}