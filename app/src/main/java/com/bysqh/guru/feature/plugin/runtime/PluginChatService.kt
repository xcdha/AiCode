package com.bysqh.guru.feature.plugin.runtime

import android.content.Context
import com.bysqh.guru.R
import com.bysqh.guru.feature.agent.data.local.dao.AgentMessageDao
import com.bysqh.guru.feature.agent.data.local.dao.ChatSessionDao
import com.bysqh.guru.feature.agent.data.local.entity.AgentMessageEntity
import com.bysqh.guru.feature.agent.data.local.entity.ChatSessionEntity
import com.bysqh.guru.feature.agent.domain.model.AgentMode
import com.bysqh.guru.feature.agent.domain.model.ReasoningEffort
import com.bysqh.guru.feature.agent.domain.permission.PermissionChoice
import com.bysqh.guru.feature.agent.domain.session.AgentChatRequest
import com.bysqh.guru.feature.agent.domain.session.AgentChatRequestBus
import com.bysqh.guru.feature.agent.domain.session.AgentRunSnapshot
import com.bysqh.guru.feature.agent.domain.session.AgentRunStateStore
import com.bysqh.guru.feature.agent.domain.session.MessagePersistenceUseCase
import com.bysqh.guru.feature.agent.domain.session.SessionUseCase
import com.bysqh.guru.feature.agent.domain.tool.PendingToolPermission
import com.bysqh.guru.feature.agent.domain.tool.ToolCall
import com.bysqh.guru.feature.agent.domain.tool.ToolPermissionManager
import com.bysqh.guru.feature.agent.domain.tool.mode.PlanApprovalChoice
import com.bysqh.guru.feature.agent.domain.tool.mode.PlanApprovalManager
import com.bysqh.guru.feature.agent.domain.tool.mode.PlanApprovalRequest
import com.bysqh.guru.feature.agent.domain.tool.question.AskUserQuestionManager
import com.bysqh.guru.feature.agent.domain.tool.question.PendingUserQuestion
import com.bysqh.guru.feature.agent.domain.tool.question.SingleAnswer
import com.bysqh.guru.feature.agent.domain.tool.question.UserQuestionAnswer
import com.bysqh.guru.feature.agent.presentation.run.AgentRunManager
import com.bysqh.guru.feature.agent.presentation.AgentAttachment
import com.bysqh.guru.feature.plugin.domain.PluginHostException
import com.bysqh.guru.feature.plugin.domain.PluginHostPaths
import com.bysqh.guru.feature.plugin.domain.PluginManager
import com.bysqh.guru.feature.settings.data.repository.DefaultModelSettingsRepository
import com.bysqh.guru.feature.settings.data.repository.ModelReasoningEffortRepository
import com.bysqh.guru.feature.workspace.data.repository.WorkspaceRepository
import com.bysqh.guru.feature.workspace.domain.model.Workspace
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal fun ChatSessionEntity.belongsToPluginWorkspace(workspace: Workspace): Boolean =
    workspaceRef?.let { it == workspace.ref } ?: (workspacePath.trimEnd('/') == workspace.path.trimEnd('/'))

/**
 * 插件会话与消息能力。读取范围限定当前工作区；发送消息仍由聊天页 ViewModel 执行，
 * 因此与手动输入共享工具授权、PLAN/AUTO 模式、hooks、通知与队列语义，不会绕过宿主审批。
 *
 * `send` / `stop` / `open` 需要聊天页 ViewModel 存活（App 主界面存在时即满足）；
 * 只创建会话或读取列表、消息不依赖 UI。
 */
@Singleton
class PluginChatService @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val pluginManager: PluginManager,
    private val workspaceRepository: WorkspaceRepository,
    private val sessionUseCase: SessionUseCase,
    private val chatSessionDao: ChatSessionDao,
    private val agentMessageDao: AgentMessageDao,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val modelReasoningEffortRepository: ModelReasoningEffortRepository,
    private val requestBus: AgentChatRequestBus,
    private val runStateStore: AgentRunStateStore,
    private val toolPermissionManager: ToolPermissionManager,
    private val askUserQuestionManager: AskUserQuestionManager,
    private val planApprovalManager: PlanApprovalManager,
    private val agentRunManagerProvider: Provider<AgentRunManager>,
    private val pluginObservations: PluginObservationEvents
) {

    suspend fun listSessions(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val includeSubagents = optionalBoolean(params, "includeSubagents") ?: false
        val limit = optionalInt(params, "limit", DEFAULT_LIST_LIMIT, 1, MAX_LIST_LIMIT)
        val bound = if (includeSubagents) {
            chatSessionDao.getAllSessionsByWorkspaceRefOnce(workspace.instanceId, workspace.id)
        } else {
            chatSessionDao.getRootSessionsByWorkspaceRefOnce(workspace.instanceId, workspace.id)
        }
        val hasConflictingBinding = sessionUseCase.hasConflictingWorkspaceRef(workspace.path, workspace.ref)
        val legacy = if (hasConflictingBinding) emptyList() else if (includeSubagents) {
            chatSessionDao.getAllSessionsByWorkspaceOnce(workspace.path)
        } else {
            chatSessionDao.getRootSessionsByWorkspaceOnce(workspace.path)
        }
        val sessions = (bound + legacy.map { it.copy(backendInstanceId = workspace.instanceId, workspaceId = workspace.id) })
            .distinctBy { it.id }
            .sortedWith(compareByDescending<ChatSessionEntity> { it.isPinned }.thenByDescending { it.updatedAt })
            .take(limit)
        if (workspaceRepository.activeWorkspace()?.ref != workspace.ref) {
            throw PluginHostException("WORKSPACE_UNAVAILABLE", "workspace changed during the request")
        }
        return buildJsonObject {
            put("sessions", JsonArray(sessions.map { sessionJson(it) }))
        }
    }

    suspend fun createSession(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val title = optionalString(params, "title")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.also { if (it.length > MAX_TITLE_CHARS) throw paramInvalid("title too long") }
            ?: context.getString(R.string.chat_new_session_btn)
        val mode = parseMode(params["mode"])
        val providerId = defaultModelSettingsRepository.getDefaultProviderId().takeIf { it.isNotBlank() }
        val model = defaultModelSettingsRepository.getDefaultModel().takeIf { it.isNotBlank() }
        val effort = if (providerId != null && model != null) {
            modelReasoningEffortRepository.get(providerId, model) ?: ReasoningEffort.MEDIUM.name
        } else {
            ReasoningEffort.MEDIUM.name
        }
        val session = sessionUseCase.newSessionEntity(
            workspaceRef = workspace.ref,
            workspacePath = workspace.path,
            providerId = providerId,
            model = model,
            reasoningEffort = effort
        ).copy(title = title, mode = mode.name)
        if (!workspaceRepository.withCurrentWorkspace(workspace.ref) {
                sessionUseCase.upsertSession(session)
                pluginObservations.sessionCreated(session.id, source = "plugin", workspaceRef = workspace.ref)
                true
            }) throw PluginHostException("WORKSPACE_UNAVAILABLE", "workspace changed during the request")
        return buildJsonObject {
            put("session", sessionJson(session))
        }
    }

    suspend fun listMessages(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        val limit = optionalInt(params, "limit", DEFAULT_MESSAGE_LIMIT, 1, MAX_MESSAGE_LIMIT)
        val before = optionalLong(params, "before")
        val after = optionalLong(params, "after")
        if (before != null && after != null) throw paramInvalid("before and after are mutually exclusive")

        // 多取一条用于判断是否还有更早/更多消息；返回前按时间正序。
        val rows = agentMessageDao.getMessagesPageDescending(
            sessionId = session.id,
            before = before,
            after = after,
            limit = limit + 1
        )
        val hasMoreRows = rows.size > limit
        var usedChars = 0
        var truncatedByBudget = false
        val kept = mutableListOf<AgentMessageEntity>()
        for (message in rows.take(limit)) {
            val cost = message.content.length + (message.toolName?.length ?: 0) +
                (message.reasoning?.length ?: 0) + (message.toolCallsJson?.length ?: 0) +
                (message.attachmentsJson?.length ?: 0)
            if (kept.isNotEmpty() && usedChars + cost > MAX_LISTED_MESSAGE_CHARS) {
                truncatedByBudget = true
                break
            }
            kept.add(message)
            usedChars += cost
        }
        return buildJsonObject {
            put("sessionId", session.id)
            put("messages", JsonArray(kept.asReversed().map { messageJson(it) }))
            put("hasMore", hasMoreRows || truncatedByBudget)
        }
    }

    suspend fun sendMessage(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        val text = PluginHostPaths.requireString(params, "text")
        if (text.isBlank()) throw paramInvalid("text is blank")
        if (text.length > MAX_MESSAGE_CHARS) throw paramInvalid("text too long")
        if (!workspaceRepository.withCurrentWorkspace(workspace.ref) {
                val current = sessionUseCase.getSessionById(session.id) ?: return@withCurrentWorkspace false
                if (current.workspaceRef != null && current.workspaceRef != workspace.ref) return@withCurrentWorkspace false
                if (current.workspaceRef == null && sessionUseCase.claimLegacySessions(listOf(current.id), workspace.ref) != 1) {
                    return@withCurrentWorkspace false
                }
                submit(AgentChatRequest.Send(session.id, text, session.workspacePath, workspace.ref))
                true
            }) throw PluginHostException("WORKSPACE_UNAVAILABLE", "workspace changed during the request")
        return buildJsonObject {
            put("sessionId", session.id)
            put("accepted", true)
        }
    }

    suspend fun setDraft(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = optionalString(params, "sessionId")?.trim()?.takeIf { it.isNotEmpty() }
        if (sessionId != null) requireSession(sessionId, workspace)
        val text = optionalString(params, "text") ?: throw paramInvalid("text required")
        if (text.length > MAX_MESSAGE_CHARS) throw paramInvalid("text too long")
        val append = optionalBoolean(params, "append") ?: false
        submit(AgentChatRequest.SetDraft(sessionId, text, append, workspace.ref))
        return buildJsonObject {
            sessionId?.let { put("sessionId", it) }
            put("accepted", true)
        }
    }

    suspend fun stop(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        submit(AgentChatRequest.Stop(session.id, workspace.ref))
        return buildJsonObject {
            put("sessionId", session.id)
            put("accepted", true)
        }
    }

    suspend fun openSession(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        submit(AgentChatRequest.Select(session.id, workspace.ref))
        return buildJsonObject {
            put("sessionId", session.id)
            put("accepted", true)
        }
    }

    suspend fun getSession(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        return buildJsonObject { put("session", sessionJson(session)) }
    }

    suspend fun renameSession(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        val title = PluginHostPaths.requireString(params, "title").trim()
        if (title.isEmpty()) throw paramInvalid("title is blank")
        if (title.length > MAX_TITLE_CHARS) throw paramInvalid("title too long")
        if (!workspaceRepository.withCurrentWorkspace(workspace.ref) {
                if (sessionUseCase.getSessionById(session.id, workspace.ref) == null) return@withCurrentWorkspace false
                sessionUseCase.updateTitle(session.id, title)
                true
            }) throw PluginHostException("WORKSPACE_UNAVAILABLE", "workspace changed during the request")
        return buildJsonObject {
            put("ok", true)
            put("session", sessionJson(session.copy(title = title)))
        }
    }

    suspend fun pinSession(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        val pinned = (params["pinned"] as? JsonPrimitive)?.booleanOrNull
            ?: throw paramInvalid("pinned must be a boolean")
        if (!workspaceRepository.withCurrentWorkspace(workspace.ref) {
                if (sessionUseCase.getSessionById(session.id, workspace.ref) == null) return@withCurrentWorkspace false
                sessionUseCase.updatePinned(session.id, pinned)
                true
            }) throw PluginHostException("WORKSPACE_UNAVAILABLE", "workspace changed during the request")
        return buildJsonObject {
            put("ok", true)
            put("session", sessionJson(session.copy(isPinned = pinned)))
        }
    }

    suspend fun deleteSession(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        submit(AgentChatRequest.Delete(session.id, workspace.ref))
        return buildJsonObject {
            put("sessionId", session.id)
            put("accepted", true)
        }
    }

    suspend fun getRunState(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        return buildJsonObject {
            put("sessionId", session.id)
            put("run", runJson(runStateStore.snapshot(session.id)))
        }
    }

    /**
     * 把会话的上下文起点设为当前时间，旧消息仍留在数据库与界面上，但之后的请求
     * 不再把它们发给模型。纯截断，不做摘要。
     */
    suspend fun resetSessionContext(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        var startAt: Long? = null
        val committed = workspaceRepository.withCurrentWorkspace(workspace.ref) {
            if (sessionUseCase.getSessionById(session.id, workspace.ref) == null) return@withCurrentWorkspace false
            val next = messagePersistenceUseCase.nextContextStartAt(session.id)
            sessionUseCase.updateContextStartAt(session.id, next)
            startAt = next
            true
        }
        if (!committed) throw PluginHostException("WORKSPACE_UNAVAILABLE", "workspace changed during the request")
        return buildJsonObject {
            put("ok", true)
            put("sessionId", session.id)
            put("contextStartAt", startAt ?: session.contextStartAt)
        }
    }

    /**
     * 让模型把旧消息总结成摘要并标记为已压缩，摘要作为新上下文的开头。
     * 会消耗一次模型调用；会话运行中调用会失败，交由调用方稍后重试。
     */
    suspend fun compactSessionContext(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        val compacted = agentRunManagerProvider.get().compactSessionAndAwait(session.id, workspace.ref)
            ?: throw PluginHostException("SESSION_BUSY", "session is running; retry after it finishes")
        return buildJsonObject {
            put("ok", compacted)
            put("sessionId", session.id)
            put("compacted", compacted)
        }
    }

    suspend fun waitForRun(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        val timeoutMs = (optionalLong(params, "timeoutMs") ?: DEFAULT_WAIT_TIMEOUT_MS)
            .coerceIn(MIN_WAIT_TIMEOUT_MS, MAX_WAIT_TIMEOUT_MS)
        val snapshot = runStateStore.awaitIdle(session.id, timeoutMs)
        return buildJsonObject {
            put("sessionId", session.id)
            put("timedOut", snapshot?.running == true)
            put("run", runJson(snapshot))
        }
    }

    suspend fun listApprovals(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        val tool = toolPermissionManager.pendingForSession(session.id)
        val question = askUserQuestionManager.pendingQuestion.value
            ?.takeIf { it.sessionId == session.id }
        val plan = planApprovalManager.pendingForSession(session.id)
        return buildJsonObject {
            put("sessionId", session.id)
            put("tool", tool?.let(::toolApprovalJson) ?: JsonNull)
            put("question", question?.let(::questionJson) ?: JsonNull)
            put("plan", plan?.let(::planApprovalJson) ?: JsonNull)
        }
    }

    suspend fun resolveToolApproval(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        val requestId = PluginHostPaths.requireString(params, "requestId").trim()
        val pending = toolPermissionManager.pendingForSession(session.id)
            ?.takeIf { it.id == requestId }
            ?: throw PluginHostException("APPROVAL_NOT_FOUND", "tool approval not found: $requestId")
        val choice = when (PluginHostPaths.requireString(params, "choice").trim().lowercase()) {
            "once", "allow" -> PermissionChoice.ONCE
            "always" -> {
                if (pending.rememberablePatterns.isEmpty()) {
                    throw PluginHostException("NOT_REMEMBERABLE", "this approval cannot be remembered")
                }
                PermissionChoice.ALWAYS
            }
            "reject", "deny" -> PermissionChoice.REJECT
            else -> throw paramInvalid("unknown approval choice")
        }
        toolPermissionManager.resolve(requestId, choice)
        return buildJsonObject { put("ok", true) }
    }

    suspend fun resolveQuestion(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        val requestId = PluginHostPaths.requireString(params, "requestId").trim()
        askUserQuestionManager.pendingQuestion.value
            ?.takeIf { it.id == requestId && it.sessionId == session.id }
            ?: throw PluginHostException("APPROVAL_NOT_FOUND", "question not found: $requestId")
        val rawAnswers = params["answers"] as? JsonArray
            ?: throw paramInvalid("answers must be an array")
        val answers = rawAnswers.map { element ->
            val item = element as? JsonObject ?: throw paramInvalid("answer must be an object")
            val question = PluginHostPaths.requireString(item, "question").trim()
            val selected = (item["selected"] as? JsonArray)?.map { value ->
                (value as? JsonPrimitive)?.contentOrNull
                    ?: throw paramInvalid("selected must contain strings")
            } ?: emptyList()
            val customText = (item["customText"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?.also { if (it.length > MAX_CUSTOM_ANSWER_CHARS) throw paramInvalid("customText too long") }
            SingleAnswer(question = question, selected = selected, customText = customText)
        }
        askUserQuestionManager.resolve(requestId, UserQuestionAnswer(answers))
        return buildJsonObject { put("ok", true) }
    }

    suspend fun resolvePlanApproval(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val workspace = requireWorkspace()
        val sessionId = PluginHostPaths.requireString(params, "sessionId").trim()
        val session = requireSession(sessionId, workspace)
        val requestId = PluginHostPaths.requireString(params, "requestId").trim()
        planApprovalManager.pendingForSession(session.id)?.takeIf { it.id == requestId }
            ?: throw PluginHostException("APPROVAL_NOT_FOUND", "plan approval not found: $requestId")
        val choice = when (PluginHostPaths.requireString(params, "choice").trim().lowercase()) {
            "approve" -> PlanApprovalChoice.APPROVE
            "refine", "reject" -> PlanApprovalChoice.REFINE
            else -> throw paramInvalid("unknown plan approval choice")
        }
        planApprovalManager.resolve(requestId, choice)
        return buildJsonObject { put("ok", true) }
    }

    private fun toolApprovalJson(pending: PendingToolPermission): JsonObject = buildJsonObject {
        put("id", pending.id)
        put("toolName", pending.toolName)
        put("title", pending.title)
        put("summary", pending.summary)
        put("details", capText(pending.details, MAX_APPROVAL_DETAIL_CHARS))
        put("argsPreview", capText(pending.argsPreview, MAX_APPROVAL_DETAIL_CHARS))
        put("sessionId", pending.sessionId)
        put("rememberablePatterns", JsonArray(pending.rememberablePatterns.map { JsonPrimitive(it) }))
        pending.rememberDisabledReason?.let { put("rememberDisabledReason", it) }
    }

    private fun questionJson(pending: PendingUserQuestion): JsonObject = buildJsonObject {
        put("id", pending.id)
        put("sessionId", pending.sessionId)
        put("questions", JsonArray(pending.questions.map { item ->
            buildJsonObject {
                put("question", item.question)
                put("header", item.header)
                put("multiSelect", item.multiSelect)
                put("options", JsonArray(item.options.map { option ->
                    buildJsonObject {
                        put("label", option.label)
                        put("description", option.description)
                    }
                }))
            }
        }))
    }

    private fun planApprovalJson(pending: PlanApprovalRequest): JsonObject = buildJsonObject {
        put("id", pending.id)
        pending.sessionId?.let { put("sessionId", it) }
        put("reason", capText(pending.reason, MAX_APPROVAL_DETAIL_CHARS))
    }

    private fun runJson(snapshot: AgentRunSnapshot?): JsonObject = buildJsonObject {
        if (snapshot == null) {
            put("running", false)
            put("status", "idle")
            return@buildJsonObject
        }
        put("running", snapshot.running)
        put("status", snapshot.status)
        snapshot.error?.let { put("error", it) }
        snapshot.startedAt?.let { put("startedAt", it) }
        snapshot.finishedAt?.let { put("finishedAt", it) }
    }

    private fun submit(request: AgentChatRequest) {
        if (!requestBus.isAttached) {
            throw PluginHostException("CHAT_UI_UNAVAILABLE", "chat UI is not available")
        }
        if (!requestBus.submit(request)) {
            throw PluginHostException("CHAT_BUSY", "chat request queue is full")
        }
    }

    private fun ensureActive(pluginId: String) {
        pluginManager.ensureLoaded()
        pluginManager.plugins.value.firstOrNull { it.id == pluginId && it.isActive }
            ?: throw PluginHostException("PLUGIN_INACTIVE", "plugin is not active: $pluginId")
    }

    private fun requireWorkspace(): Workspace =
        workspaceRepository.activeWorkspace()?.takeIf { it.path.isNotBlank() }
            ?: throw PluginHostException("WORKSPACE_UNAVAILABLE", "no active workspace")

    private suspend fun requireSession(sessionId: String, workspace: Workspace): ChatSessionEntity {
        if (sessionId.isBlank()) throw paramInvalid("missing sessionId")
        val session = sessionUseCase.getSessionById(sessionId)
            ?: throw PluginHostException("SESSION_NOT_FOUND", "session not found: $sessionId")
        if (workspaceRepository.activeWorkspace()?.ref != workspace.ref || !session.belongsToPluginWorkspace(workspace)) {
            throw PluginHostException("SESSION_FORBIDDEN", "session is outside the current workspace")
        }
        if (session.workspaceRef == null) {
            if (sessionUseCase.hasConflictingWorkspaceRef(workspace.path, workspace.ref)) {
                throw PluginHostException("SESSION_FORBIDDEN", "legacy session path is ambiguous across workspace identities")
            }
            if (!workspaceRepository.withCurrentWorkspace(workspace.ref) {
                    sessionUseCase.claimLegacySessions(listOf(session.id), workspace.ref) == 1
                }) throw PluginHostException("WORKSPACE_UNAVAILABLE", "workspace changed during the request")
            return session.copy(backendInstanceId = workspace.instanceId, workspaceId = workspace.id)
        }
        return session
    }

    private fun parseMode(value: JsonElement?): AgentMode {
        val raw = (value as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: return AgentMode.BUILD
        return when (raw) {
            "build" -> AgentMode.BUILD
            "plan" -> AgentMode.PLAN
            "auto" -> throw PluginHostException("MODE_UNSUPPORTED", "auto mode is user-only")
            else -> throw paramInvalid("unknown mode: $raw")
        }
    }

    private fun optionalString(params: JsonObject, key: String): String? {
        val raw = params[key] ?: return null
        return (raw as? JsonPrimitive)?.contentOrNull
            ?: throw paramInvalid("$key must be a string")
    }

    private fun optionalBoolean(params: JsonObject, key: String): Boolean? {
        val raw = params[key] ?: return null
        return (raw as? JsonPrimitive)?.booleanOrNull
            ?: throw paramInvalid("$key must be a boolean")
    }

    private fun optionalLong(params: JsonObject, key: String): Long? {
        val raw = params[key] ?: return null
        return (raw as? JsonPrimitive)?.longOrNull
            ?: throw paramInvalid("$key must be a number")
    }

    private fun optionalInt(params: JsonObject, key: String, default: Int, min: Int, max: Int): Int {
        val value = optionalLong(params, key) ?: return default
        return value.coerceIn(min.toLong(), max.toLong()).toInt()
    }

    private fun paramInvalid(message: String): PluginHostException =
        PluginHostException("PARAM_INVALID", message)

    private fun sessionJson(session: ChatSessionEntity): JsonObject = buildJsonObject {
        put("id", session.id)
        put("title", session.title)
        put("createdAt", session.createdAt)
        put("updatedAt", session.updatedAt)
        put("mode", session.mode.lowercase())
        put("isPinned", session.isPinned)
        session.parentId?.let { put("parentId", it) }
        session.subagentType?.let { put("subagentType", it) }
        session.providerId?.let { put("providerId", it) }
        session.model?.let { put("model", it) }
        session.goal?.let { put("goal", it) }
        session.goalStatus?.let { put("goalStatus", it.lowercase()) }
        put("contextStartAt", session.contextStartAt)
        put("reasoningEffort", session.reasoningEffort.lowercase())
        put("totalInputTokens", session.totalInputTokens)
        put("totalOutputTokens", session.totalOutputTokens)
        put("lastInputTokens", session.lastInputTokens)
    }

    private fun messageJson(message: AgentMessageEntity): JsonObject = buildJsonObject {
        put("id", message.id)
        put("role", message.role.lowercase())
        put("content", message.content)
        put("timestamp", message.timestamp)
        message.toolName?.let { put("toolName", it) }
        put("isError", message.isError)
        put("isCompacted", message.isCompacted)
        put("isContextSummary", message.isContextSummary)
        put("isCompactionMarker", message.isCompactionMarker)
        put("isContextExcluded", message.isContextExcluded)
        put("inputTokens", message.inputTokens)
        put("outputTokens", message.outputTokens)
        put("cachedInputTokens", message.cachedInputTokens)
        message.reasoning?.takeIf { it.isNotBlank() }?.let { reasoning ->
            val capped = capText(reasoning, MAX_REASONING_CHARS)
            put("reasoning", capped)
            if (capped.length < reasoning.length) put("reasoningTruncated", true)
        }
        parseToolCalls(message.toolCallsJson)?.let { put("toolCalls", it) }
        parseAttachments(message.attachmentsJson)?.let { put("attachments", it) }
    }

    private fun parseToolCalls(raw: String?): JsonArray? {
        if (raw.isNullOrBlank()) return null
        val calls = runCatching { JSON.decodeFromString<List<ToolCall>>(raw) }.getOrNull() ?: return null
        return JsonArray(calls.take(MAX_TOOL_CALLS).map { call ->
            buildJsonObject {
                put("id", call.id)
                put("name", call.name)
                val arguments = JsonObject(call.arguments)
                val encoded = arguments.toString()
                if (encoded.length <= MAX_TOOL_ARGS_CHARS) {
                    put("arguments", arguments)
                } else {
                    put("arguments", encoded.take(MAX_TOOL_ARGS_CHARS))
                    put("argumentsTruncated", true)
                }
            }
        })
    }

    private fun parseAttachments(raw: String?): JsonArray? {
        if (raw.isNullOrBlank()) return null
        val attachments = runCatching { JSON.decodeFromString<List<AgentAttachment>>(raw) }.getOrNull()
            ?: return null
        return JsonArray(attachments.take(MAX_ATTACHMENTS).map { attachment ->
            buildJsonObject {
                put("fileName", attachment.fileName)
                put("containerPath", attachment.containerPath)
                put("mimeType", attachment.mimeType)
                put("sizeBytes", attachment.sizeBytes)
                put("isImage", attachment.isImage)
            }
        })
    }

    private fun capText(value: String, max: Int): String =
        if (value.length <= max) value else value.take(max)

    private companion object {
        const val DEFAULT_LIST_LIMIT = 50
        const val MAX_LIST_LIMIT = 200
        const val DEFAULT_MESSAGE_LIMIT = 50
        const val MAX_MESSAGE_LIMIT = 200
        const val MAX_TITLE_CHARS = 100
        const val MAX_MESSAGE_CHARS = 32_000
        const val MAX_LISTED_MESSAGE_CHARS = 1_000_000
        const val MAX_REASONING_CHARS = 8_000
        const val MAX_TOOL_CALLS = 50
        const val MAX_TOOL_ARGS_CHARS = 4_000
        const val MAX_ATTACHMENTS = 20
        const val MAX_APPROVAL_DETAIL_CHARS = 4_000
        const val MAX_CUSTOM_ANSWER_CHARS = 2_000
        const val DEFAULT_WAIT_TIMEOUT_MS = 120_000L
        const val MIN_WAIT_TIMEOUT_MS = 1_000L
        const val MAX_WAIT_TIMEOUT_MS = 600_000L
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
