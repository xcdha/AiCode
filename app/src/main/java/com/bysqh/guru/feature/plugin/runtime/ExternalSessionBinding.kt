package com.bysqh.guru.feature.plugin.runtime

import com.bysqh.guru.feature.plugin.domain.session.ExternalSessionSummary

/** A stable history/turn binding; display-only summary updates do not replace its identity. */
object ExternalSessionSummaryBinding {
    fun matches(request: ExternalSessionSummary, current: ExternalSessionSummary?): Boolean =
        current != null &&
            current.id == request.id &&
            current.sourceKey == request.sourceKey &&
            current.sessionId == request.sessionId &&
            current.pluginId == request.pluginId &&
            current.pluginVersion == request.pluginVersion &&
            current.backendId == request.backendId &&
            current.workspaceId == request.workspaceId &&
            current.workflowId == request.workflowId &&
            current.providerId == request.providerId &&
            current.model == request.model

    /** History responses may omit routing metadata, but may never redirect the selected session. */
    fun acceptsResponse(request: ExternalSessionSummary, response: ExternalSessionSummary): Boolean =
        matches(request, response.copy(
            backendId = response.backendId ?: request.backendId,
            workspaceId = response.workspaceId ?: request.workspaceId,
            workflowId = response.workflowId ?: request.workflowId,
            providerId = response.providerId ?: request.providerId,
            model = response.model ?: request.model,
            pluginVersion = response.pluginVersion.ifBlank { request.pluginVersion }
        ))
}
