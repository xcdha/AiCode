package com.bysqh.guru.feature.agent.presentation

import com.bysqh.guru.feature.plugin.domain.session.ExternalAttachmentContext
import com.bysqh.guru.feature.plugin.domain.session.ExternalMessageBlock
import com.bysqh.guru.feature.plugin.domain.session.ExternalSessionMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalSessionUiMapperTest {

    private fun message(block: ExternalMessageBlock.Attachment) = ExternalSessionMessage(
        id = "m1",
        role = "user",
        blocks = listOf(ExternalMessageBlock.Text("hello"), block)
    )

    @Test
    fun attachmentWithoutReadSupportFallsBackToText() {
        val result = ExternalSessionUiMapper.toUiMessages(
            message(ExternalMessageBlock.Attachment(name = "note.txt", size = 4, id = "a1"))
        ).single()

        assertTrue(result.attachments.isEmpty())
        assertTrue(result.content.contains("[附件：note.txt]"))
    }

    @Test
    fun attachmentWithoutIdentityFallsBackToTextEvenWhenSourceSupportsRead() {
        val context = ExternalAttachmentContext(
            sourceKey = "demo:harness",
            pluginId = "demo",
            sessionId = "demo:harness|s1",
            selectionToken = "token",
            readSupported = true
        )
        val result = ExternalSessionUiMapper.toUiMessages(
            message(ExternalMessageBlock.Attachment(name = "note.txt", size = 4)),
            context
        ).single()

        assertTrue(result.attachments.isEmpty())
        assertTrue(result.content.contains("[附件：note.txt]"))
    }

    @Test
    fun attachmentWithIdentityMapsToNativeCard() {
        val context = ExternalAttachmentContext(
            sourceKey = "demo:harness",
            pluginId = "demo",
            sessionId = "demo:harness|s1",
            selectionToken = "token",
            readSupported = true
        )
        val result = ExternalSessionUiMapper.toUiMessages(
            message(
                ExternalMessageBlock.Attachment(
                    name = "note.txt",
                    mimeType = "text/plain",
                    size = 4,
                    id = "a1"
                )
            ),
            context
        ).single()

        assertEquals("hello", result.content)
        val attachment = result.attachments.single()
        assertEquals("note.txt", attachment.fileName)
        assertEquals(4L, attachment.sizeBytes)
        assertEquals("demo:harness", attachment.externalSourceKey)
        assertEquals("demo", attachment.externalPluginId)
        assertEquals("demo:harness|s1", attachment.externalSessionId)
        assertEquals("m1", attachment.externalMessageId)
        assertEquals("a1", attachment.externalAttachmentId)
        assertEquals("token", attachment.externalSelectionToken)
        assertTrue(attachment.hasExternalSource)
        assertNull(attachment.localPath.takeIf { it.isNotBlank() })
    }

    @Test
    fun missingTimestampHasStableProjectionAcrossSnapshotAndWatch() {
        val raw = ExternalSessionMessage(
            id = "m1", role = "assistant", blocks = listOf(ExternalMessageBlock.Text("hello"))
        )
        val first = ExternalSessionUiMapper.toUiMessages(raw)
        val second = ExternalSessionUiMapper.toUiMessages(raw)
        assertEquals(0L, first.single().timestamp)
        assertEquals(first, second)
        assertEquals(123L, ExternalSessionUiMapper.toUiMessages(raw.copy(timestamp = 123L)).single().timestamp)
    }

    @Test
    fun repeatedToolIdsInDifferentHistoryMessagesHaveDistinctUiKeys() {
        val tool = ExternalMessageBlock.Tool(id = "tc1", name = "Bash", result = "ok")
        val messages = listOf(
            ExternalSessionMessage(id = "m1", role = "assistant", blocks = listOf(tool, tool)),
            ExternalSessionMessage(id = "m2", role = "assistant", blocks = listOf(tool))
        )
        val projected = ExternalSessionUiMapper.toUiMessages(messages)
        assertEquals(3, projected.size)
        assertEquals(3, projected.map { it.id }.toSet().size)
        assertEquals(projected, ExternalSessionUiMapper.toUiMessages(messages))
    }
}