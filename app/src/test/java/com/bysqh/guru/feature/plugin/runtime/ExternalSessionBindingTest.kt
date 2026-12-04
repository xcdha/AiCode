package com.bysqh.guru.feature.plugin.runtime

import com.bysqh.guru.feature.plugin.domain.session.ExternalSessionSummary
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalSessionBindingTest {
    private val session = ExternalSessionSummary(
        id = "demo:harness|s1",
        sessionId = "s1",
        sourceKey = "demo:harness",
        sourceTitle = "Harness",
        pluginId = "demo",
        pluginName = "Demo",
        pluginVersion = "1",
        title = "Task"
    )

    @Test
    fun matchesRejectsRemovedOrReboundSessionIncludingNullTransitions() {
        assertFalse(ExternalSessionSummaryBinding.matches(session, null))
        val bindings = listOf(
            session.copy(id = "demo:harness|s2"),
            session.copy(sessionId = "s2"),
            session.copy(sourceKey = "demo:other"),
            session.copy(pluginId = "other"),
            session.copy(pluginVersion = "2"),
            session.copy(backendId = "remote"),
            session.copy(workspaceId = "workspace"),
            session.copy(workflowId = "workflow"),
            session.copy(providerId = "provider"),
            session.copy(model = "model")
        )
        bindings.forEach { rebound ->
            assertFalse("binding changed: $rebound", ExternalSessionSummaryBinding.matches(session, rebound))
            assertFalse("binding cleared: $rebound", ExternalSessionSummaryBinding.matches(rebound, session))
        }
    }

    @Test
    fun matchesAllowsDisplayOnlySummaryUpdates() {
        assertTrue(ExternalSessionSummaryBinding.matches(session, session.copy(
            title = "Renamed", status = "running", running = true,
            updatedAt = 100L, isPinned = true, pluginName = "Localized"
        )))
    }

    @Test
    fun responseMayOmitRoutingButCannotRedirectHistory() {
        val bound = session.copy(
            backendId = "remote", workspaceId = "workspace", workflowId = "workflow",
            providerId = "provider", model = "model"
        )
        assertTrue(ExternalSessionSummaryBinding.acceptsResponse(bound, session.copy(title = "Refreshed")))
        assertFalse(ExternalSessionSummaryBinding.acceptsResponse(bound, session.copy(backendId = "elsewhere")))
        assertFalse(ExternalSessionSummaryBinding.acceptsResponse(bound, session.copy(workspaceId = "elsewhere")))
        assertFalse(ExternalSessionSummaryBinding.acceptsResponse(bound, session.copy(sessionId = "s2")))
        assertFalse(ExternalSessionSummaryBinding.acceptsResponse(session, session.copy(backendId = "remote")))
    }
}
