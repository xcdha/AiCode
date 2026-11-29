package com.bysqh.guru.feature.agent.data.local.dao

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.bysqh.guru.feature.agent.data.local.database.AgentDatabase
import com.bysqh.guru.feature.agent.data.local.entity.AgentMessageEntity
import com.bysqh.guru.feature.agent.data.local.entity.ChatSessionEntity
import com.bysqh.guru.feature.agent.domain.model.id
import com.bysqh.guru.feature.agent.domain.session.MessagePersistenceUseCase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 上下文起点只影响回放，不删历史；回退点、压缩标记与起点的组合按预期过滤。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class ContextStartAtHistoryTest {

    private lateinit var db: AgentDatabase
    private lateinit var dao: AgentMessageDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AgentDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.agentMessageDao()
        runBlocking {
            db.chatSessionDao().upsert(
                ChatSessionEntity(id = SESSION, title = "t", createdAt = 0L, updatedAt = 0L)
            )
        }
    }

    @After
    fun tearDown() = db.close()

    private fun message(id: String, timestamp: Long, role: String = "USER", excluded: Boolean = false) =
        AgentMessageEntity(
            id = id,
            sessionId = SESSION,
            role = role,
            content = id,
            timestamp = timestamp,
            isContextExcluded = excluded
        )

    @Test
    fun contextStartAtHidesEarlierMessagesButKeepsThemStored() = runTest {
        dao.insertAll(
            listOf(
                message("user-1", 100),
                message("assistant-1", 101, role = "ASSISTANT"),
                message("user-2", 200),
                message("assistant-2", 201, role = "ASSISTANT")
            )
        )
        db.chatSessionDao().updateContextStartAt(SESSION, 200L)

        val ids = MessagePersistenceUseCase(dao, db.chatSessionDao(), db)
            .buildHistory(SESSION, "pending")
            .map { it.id }
        assertEquals(listOf("user-2", "assistant-2"), ids)

        // 起点只影响回放，数据库里仍是四条
        assertEquals(4, dao.getMessagesBySessionOnce(SESSION).size)
    }

    @Test
    fun zeroContextStartAtKeepsFullHistory() = runTest {
        dao.insertAll(listOf(message("user-1", 100), message("user-2", 200)))

        val ids = MessagePersistenceUseCase(dao, db.chatSessionDao(), db)
            .buildHistory(SESSION, "pending")
            .map { it.id }
        assertEquals(listOf("user-1", "user-2"), ids)
    }

    @Test
    fun contextStartAtInvalidatesCachedHistoryWithoutDeletingMessages() = runTest {
        dao.insertAll(
            listOf(
                message("user-1", 100),
                message("assistant-1", 101, role = "ASSISTANT"),
                message("user-2", 200),
                message("assistant-2", 201, role = "ASSISTANT")
            )
        )
        val persistence = MessagePersistenceUseCase(dao, db.chatSessionDao(), db)
        assertEquals(4, persistence.buildHistory(SESSION, "pending").size)

        db.chatSessionDao().updateContextStartAt(SESSION, 200L)

        val ids = persistence.buildHistory(SESSION, "pending").map { it.id }
        assertEquals(listOf("user-2", "assistant-2"), ids)
        assertEquals(4, dao.getMessagesBySessionOnce(SESSION).size)
    }

    @Test
    fun contextStartAtIsAfterMonotonicSessionTimestampAndKeepsNextMessage() = runTest {
        val futureTimestamp = System.currentTimeMillis() + 10_000L
        dao.insert(message("old-future", futureTimestamp))
        val persistence = MessagePersistenceUseCase(dao, db.chatSessionDao(), db)

        val contextStartAt = persistence.nextContextStartAt(SESSION)
        assertTrue(contextStartAt > futureTimestamp)
        db.chatSessionDao().updateContextStartAt(SESSION, contextStartAt)

        val nextTimestamp = persistence.nextTimestamp()
        assertTrue(nextTimestamp >= contextStartAt)
        dao.insert(message("new", nextTimestamp))
        val ids = persistence.buildHistory(SESSION, "pending").map { it.id }
        assertEquals(listOf("new"), ids)
    }

    @Test
    fun contextStartAtCombinesWithContextExcluded() = runTest {
        dao.insertAll(
            listOf(
                message("user-1", 100),
                message("user-2", 200),
                message("user-3", 300, excluded = true),
                message("user-4", 400)
            )
        )
        db.chatSessionDao().updateContextStartAt(SESSION, 200L)

        val ids = MessagePersistenceUseCase(dao, db.chatSessionDao(), db)
            .buildHistory(SESSION, "pending")
            .map { it.id }
        assertEquals(listOf("user-2", "user-4"), ids)
        assertTrue(ids.none { it == "user-3" })
    }

    @Test
    fun entityConversionsPreserveContextStartAt() {
        val entity = ChatSessionEntity(id = SESSION, title = "t", createdAt = 1L, updatedAt = 2L, contextStartAt = 123L)
        assertEquals(123L, entity.toDomain().contextStartAt)

        val restored = ChatSessionEntity.fromDomain(entity.toDomain())
        assertEquals(123L, restored.contextStartAt)
    }

    private companion object {
        const val SESSION = "session-context-start"
    }
}