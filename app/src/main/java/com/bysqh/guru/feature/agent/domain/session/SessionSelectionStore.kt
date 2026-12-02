package com.bysqh.guru.feature.agent.domain.session

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.bysqh.guru.core.datastore.preferencesCorruptionHandler
import com.bysqh.guru.feature.workspace.domain.model.WorkspaceRef
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.sessionSelectionDataStore by preferencesDataStore(
    name = "session_selection",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * 记住上次所在的会话与工作区：Activity 被系统回收后重建时优先回到原会话，
 * 而不是按启动偏好跳去新会话。
 */
@Singleton
class SessionSelectionStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val SESSION_ID_KEY = stringPreferencesKey("last_session_id")
        val WORKSPACE_KEY = stringPreferencesKey("last_workspace")
        val BACKEND_INSTANCE_KEY = stringPreferencesKey("last_backend_instance")
        val WORKSPACE_ID_KEY = stringPreferencesKey("last_workspace_id")
    }

    data class Selection(val sessionId: String?, val workspacePath: String?, val workspaceRef: WorkspaceRef?)

    val selection: Flow<Selection> = context.sessionSelectionDataStore.data.map { prefs ->
        Selection(
            sessionId = prefs[SESSION_ID_KEY],
            workspacePath = prefs[WORKSPACE_KEY],
            workspaceRef = prefs[BACKEND_INSTANCE_KEY]?.let { backend ->
                prefs[WORKSPACE_ID_KEY]?.let { workspace -> WorkspaceRef(backend, workspace) }
            }
        )
    }

    suspend fun load(): Selection = selection.first()

    suspend fun save(sessionId: String, workspace: String, workspaceRef: WorkspaceRef? = null) {
        if (sessionId.isBlank() || workspace.isBlank()) return
        context.sessionSelectionDataStore.edit { prefs ->
            prefs[SESSION_ID_KEY] = sessionId
            prefs[WORKSPACE_KEY] = workspace
            if (workspaceRef == null) {
                prefs.remove(BACKEND_INSTANCE_KEY)
                prefs.remove(WORKSPACE_ID_KEY)
            } else {
                prefs[BACKEND_INSTANCE_KEY] = workspaceRef.backendInstanceId
                prefs[WORKSPACE_ID_KEY] = workspaceRef.workspaceId
            }
        }
    }
}
