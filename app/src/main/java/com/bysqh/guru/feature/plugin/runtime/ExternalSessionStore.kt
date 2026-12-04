package com.bysqh.guru.feature.plugin.runtime

import com.bysqh.guru.feature.plugin.domain.InstalledPlugin
import com.bysqh.guru.feature.plugin.domain.pluginContributionName
import com.bysqh.guru.feature.plugin.domain.session.ExternalSessionGroup
import com.bysqh.guru.feature.plugin.domain.session.ExternalSessionSource
import com.bysqh.guru.feature.plugin.domain.session.ExternalSessionSummary
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ExternalSessionPluginGeneration(
    val version: String,
    val installRevision: String?,
    val installedAt: Long,
    val archiveSha256: String
)

internal fun InstalledPlugin.externalSessionGeneration(): ExternalSessionPluginGeneration =
    ExternalSessionPluginGeneration(
        version = record.version,
        installRevision = record.installRevision,
        installedAt = record.installedAt,
        archiveSha256 = record.archiveSha256
    )

internal data class ExternalSessionBinding(
    val sourceKey: String,
    val id: String,
    val sessionId: String,
    val pluginId: String,
    val backendId: String?,
    val workspaceId: String?,
    val generation: ExternalSessionPluginGeneration
) {
    fun matches(summary: ExternalSessionSummary): Boolean =
        sourceKey == summary.sourceKey &&
            id == summary.id &&
            sessionId == summary.sessionId &&
            pluginId == summary.pluginId &&
            backendId == summary.backendId &&
            workspaceId == summary.workspaceId &&
            id == ExternalSessionSummary.compositeId(sourceKey, sessionId) &&
            generation.version == summary.pluginVersion

    companion object {
        fun matches(request: ExternalSessionSummary, current: ExternalSessionSummary?): Boolean =
            current != null && sameTuple(request, current)

        fun acceptsResponse(request: ExternalSessionSummary, response: ExternalSessionSummary): Boolean =
            sameTuple(request, response)

        private fun sameTuple(
            left: ExternalSessionSummary,
            right: ExternalSessionSummary
        ): Boolean =
            left.sourceKey == right.sourceKey && left.id == right.id &&
                left.sessionId == right.sessionId && left.pluginId == right.pluginId &&
                left.backendId == right.backendId && left.workspaceId == right.workspaceId &&
                left.id == ExternalSessionSummary.compositeId(left.sourceKey, left.sessionId) &&
                right.id == ExternalSessionSummary.compositeId(right.sourceKey, right.sessionId)
    }
}

/**
 * 内存中的外部会话增量状态仓库，按 `sourceKey` 维护 `LinkedHashMap<String, ExternalSessionSummary>`，
 * 对外按插件聚合输出有序分组视图与实时思考状态。
 */
@Singleton
class ExternalSessionStore @Inject constructor() {

    private class SourceState(
        var pluginId: String,
        var pluginName: String,
        val sourceKey: String,
        var title: String,
        var source: ExternalSessionSource? = null,
        val sessions: LinkedHashMap<String, ExternalSessionSummary> = LinkedHashMap(),
        var loading: Boolean = false,
        var error: String? = null
    )

    private val lock = Any()
    private val sourcesByKey = LinkedHashMap<String, SourceState>()
    private val thinkingByCompositeId = LinkedHashMap<String, String>()
    private val sessionLifecycleListeners = CopyOnWriteArrayList<(Set<String>) -> Unit>()

    private val _groups = MutableStateFlow<List<ExternalSessionGroup>>(emptyList())
    val groups: StateFlow<List<ExternalSessionGroup>> = _groups.asStateFlow()

    private val _thinking = MutableStateFlow<Map<String, String>>(emptyMap())
    val thinking: StateFlow<Map<String, String>> = _thinking.asStateFlow()

    fun addSessionLifecycleListener(listener: (Set<String>) -> Unit) {
        sessionLifecycleListeners += listener
    }

    internal fun captureBinding(summary: ExternalSessionSummary, plugin: InstalledPlugin): ExternalSessionBinding? {
        if (!plugin.isActive || plugin.id != summary.pluginId) return null
        val generation = plugin.externalSessionGeneration()
        if (summary.pluginVersion != generation.version) return null
        synchronized(lock) {
            val current = sourcesByKey[summary.sourceKey]?.sessions?.get(summary.sessionId) ?: return null
            val source = sourcesByKey[summary.sourceKey]?.source ?: return null
            if (!sameSessionScope(summary, current) || !source.isCurrentFor(plugin)) return null
            return ExternalSessionBinding(
                sourceKey = current.sourceKey,
                id = current.id,
                sessionId = current.sessionId,
                pluginId = current.pluginId,
                backendId = current.backendId,
                workspaceId = current.workspaceId,
                generation = generation
            )
        }
    }

    internal fun isBindingCurrent(binding: ExternalSessionBinding, plugin: InstalledPlugin?): Boolean {
        if (plugin == null || !plugin.isActive || plugin.id != binding.pluginId ||
            plugin.externalSessionGeneration() != binding.generation
        ) return false
        synchronized(lock) {
            val bucket = sourcesByKey[binding.sourceKey] ?: return false
            val current = bucket.sessions[binding.sessionId] ?: return false
            val source = bucket.source ?: return false
            return binding.matches(current) && source.isCurrentFor(plugin)
        }
    }

    fun syncSources(sources: List<ExternalSessionSource>) {
        val invalidated = linkedSetOf<String>()
        synchronized(lock) {
            val activeKeys = sources.mapTo(HashSet(sources.size)) { it.key }
            val removedIterator = sourcesByKey.entries.iterator()
            var thinkingChanged = false
            while (removedIterator.hasNext()) {
                val (key, bucket) = removedIterator.next()
                if (key !in activeKeys) {
                    bucket.sessions.keys.forEach { sessionId ->
                        val id = ExternalSessionSummary.compositeId(key, sessionId)
                        invalidated += id
                        if (thinkingByCompositeId.remove(id) != null) thinkingChanged = true
                    }
                    removedIterator.remove()
                }
            }
            sources.forEach { source ->
                val existing = sourcesByKey[source.key]
                if (existing == null) {
                    sourcesByKey[source.key] = SourceState(
                        pluginId = source.pluginId,
                        pluginName = source.pluginName,
                        sourceKey = source.key,
                        title = source.title,
                        source = source
                    )
                } else {
                    val oldSource = existing.source
                    if (oldSource != null && !oldSource.sameRuntimeIdentity(source)) {
                        existing.sessions.keys.forEach { sessionId ->
                            val id = ExternalSessionSummary.compositeId(source.key, sessionId)
                            invalidated += id
                            if (thinkingByCompositeId.remove(id) != null) thinkingChanged = true
                        }
                        existing.sessions.clear()
                        existing.loading = false
                        existing.error = null
                    }
                    existing.pluginId = source.pluginId
                    existing.pluginName = source.pluginName
                    existing.title = source.title
                    existing.source = source
                }
            }
            if (thinkingChanged) publishThinkingLocked()
            publishGroupsLocked()
        }
        notifySessionLifecycle(invalidated)
    }

    fun ensureSource(pluginId: String, pluginName: String, sourceKey: String, title: String) {
        synchronized(lock) {
            val resolvedKey = resolveSourceKey(pluginId, sourceKey)
            val existing = sourcesByKey[resolvedKey]
            if (existing == null) {
                sourcesByKey[resolvedKey] = SourceState(
                    pluginId = pluginId,
                    pluginName = pluginName.ifBlank { pluginId },
                    sourceKey = resolvedKey,
                    title = title
                )
            } else {
                if (pluginName.isNotBlank()) existing.pluginName = pluginName
                if (title.isNotBlank()) existing.title = title
            }
            publishGroupsLocked()
        }
    }

    fun upsert(pluginId: String, sourceId: String, sessions: List<ExternalSessionSummary>) {
        if (sessions.isEmpty()) return
        val invalidated = linkedSetOf<String>()
        synchronized(lock) {
            val bucket = getOrCreateBucketLocked(pluginId, sourceId)
            sessions.forEach { raw ->
                val normalized = normalizeSummary(bucket, raw)
                val previous = bucket.sessions[normalized.sessionId]
                if (previous != null && !sameSessionScope(previous, normalized)) {
                    invalidated += normalized.id
                    thinkingByCompositeId.remove(normalized.id)
                }
                bucket.sessions[normalized.sessionId] = normalized
            }
            publishThinkingLocked()
            publishGroupsLocked()
        }
        notifySessionLifecycle(invalidated)
    }

    fun remove(pluginId: String, sourceId: String, sessionIds: List<String>) {
        if (sessionIds.isEmpty()) return
        val invalidated = linkedSetOf<String>()
        synchronized(lock) {
            val sourceKey = resolveSourceKey(pluginId, sourceId)
            val bucket = sourcesByKey[sourceKey] ?: return
            var removedAny = false
            var thinkingChanged = false
            val prefix = "$sourceKey|"
            sessionIds.forEach { rawId ->
                val normalizedId = if (rawId.startsWith(prefix)) rawId.removePrefix(prefix) else rawId
                val compositeId = ExternalSessionSummary.compositeId(sourceKey, normalizedId)
                if (bucket.sessions.remove(normalizedId) != null) {
                    removedAny = true
                    invalidated += compositeId
                }
                if (thinkingByCompositeId.remove(compositeId) != null) thinkingChanged = true
            }
            if (thinkingChanged) publishThinkingLocked()
            if (removedAny) publishGroupsLocked()
        }
        notifySessionLifecycle(invalidated)
    }

    fun replaceAll(pluginId: String, sourceId: String, sessions: List<ExternalSessionSummary>) {
        val invalidated = linkedSetOf<String>()
        synchronized(lock) {
            val bucket = getOrCreateBucketLocked(pluginId, sourceId)
            val next = LinkedHashMap<String, ExternalSessionSummary>(sessions.size)
            sessions.forEach { raw ->
                val normalized = normalizeSummary(bucket, raw)
                next[normalized.sessionId] = normalized
            }
            var thinkingChanged = false
            bucket.sessions.forEach { (oldId, old) ->
                val replacement = next[oldId]
                if (replacement == null || !sameSessionScope(old, replacement)) {
                    val compositeId = ExternalSessionSummary.compositeId(bucket.sourceKey, oldId)
                    invalidated += compositeId
                    if (thinkingByCompositeId.remove(compositeId) != null) thinkingChanged = true
                }
            }
            bucket.sessions.clear()
            bucket.sessions.putAll(next)
            if (thinkingChanged) publishThinkingLocked()
            publishGroupsLocked()
        }
        notifySessionLifecycle(invalidated)
    }

    fun updateSummary(
        sourceKey: String,
        sessionId: String,
        transform: (ExternalSessionSummary) -> ExternalSessionSummary
    ) {
        val invalidated = linkedSetOf<String>()
        synchronized(lock) {
            val bucket = sourcesByKey[sourceKey] ?: return
            val prefix = "$sourceKey|"
            val normalizedId = if (sessionId.startsWith(prefix)) sessionId.removePrefix(prefix) else sessionId
            val current = bucket.sessions[normalizedId] ?: return
            val transformed = transform(current)
            val normalized = normalizeSummary(bucket, transformed).copy(
                sessionId = current.sessionId,
                id = current.id,
                sourceKey = current.sourceKey,
                pluginId = current.pluginId
            )
            if (!sameSessionScope(current, normalized)) {
                invalidated += current.id
                thinkingByCompositeId.remove(current.id)
                publishThinkingLocked()
            }
            bucket.sessions[normalizedId] = normalized
            publishGroupsLocked()
        }
        notifySessionLifecycle(invalidated)
    }

    fun setLoading(pluginId: String, sourceId: String, loading: Boolean) {
        synchronized(lock) {
            val bucket = getOrCreateBucketLocked(pluginId, sourceId)
            if (bucket.loading != loading) {
                bucket.loading = loading
                publishGroupsLocked()
            }
        }
    }

    fun setError(pluginId: String, sourceId: String, error: String?) {
        synchronized(lock) {
            val bucket = getOrCreateBucketLocked(pluginId, sourceId)
            val normalized = error?.takeIf { it.isNotBlank() }
            if (bucket.error != normalized) {
                bucket.error = normalized
                publishGroupsLocked()
            }
        }
    }

    fun setThinking(sourceKey: String, sessionId: String, text: String) {
        synchronized(lock) {
            val prefix = "$sourceKey|"
            val normalizedId = if (sessionId.startsWith(prefix)) sessionId.removePrefix(prefix) else sessionId
            val compositeId = ExternalSessionSummary.compositeId(sourceKey, normalizedId)
            if (text.isBlank()) {
                if (thinkingByCompositeId.remove(compositeId) != null) {
                    publishThinkingLocked()
                }
            } else {
                thinkingByCompositeId[compositeId] = text
                publishThinkingLocked()
            }
        }
    }

    fun clearThinking(sessionId: String) {
        synchronized(lock) {
            var changed = false
            if (thinkingByCompositeId.remove(sessionId) != null) {
                changed = true
            }
            val suffix = "|$sessionId"
            val iterator = thinkingByCompositeId.keys.iterator()
            while (iterator.hasNext()) {
                val key = iterator.next()
                if (key == sessionId || key.endsWith(suffix)) {
                    iterator.remove()
                    changed = true
                }
            }
            if (changed) {
                publishThinkingLocked()
            }
        }
    }

    fun unregisterPlugin(pluginId: String) {
        val invalidated = linkedSetOf<String>()
        synchronized(lock) {
            val prefix = "$pluginId:"
            var sourcesChanged = false
            var thinkingChanged = false
            val sourceIterator = sourcesByKey.entries.iterator()
            while (sourceIterator.hasNext()) {
                val (key, bucket) = sourceIterator.next()
                if (bucket.pluginId == pluginId || key.startsWith(prefix)) {
                    bucket.sessions.keys.forEach { sessionId ->
                        val compositeId = ExternalSessionSummary.compositeId(key, sessionId)
                        invalidated += compositeId
                        if (thinkingByCompositeId.remove(compositeId) != null) thinkingChanged = true
                    }
                    sourceIterator.remove()
                    sourcesChanged = true
                }
            }
            val thinkingIterator = thinkingByCompositeId.keys.iterator()
            while (thinkingIterator.hasNext()) {
                if (thinkingIterator.next().startsWith(prefix)) {
                    thinkingIterator.remove()
                    thinkingChanged = true
                }
            }
            if (thinkingChanged) publishThinkingLocked()
            if (sourcesChanged) publishGroupsLocked()
        }
        notifySessionLifecycle(invalidated)
    }

    fun findSession(compositeId: String): ExternalSessionSummary? {
        synchronized(lock) {
            val separator = compositeId.indexOf('|')
            if (separator > 0) {
                val sourceKey = compositeId.substring(0, separator)
                val sessionId = compositeId.substring(separator + 1)
                sourcesByKey[sourceKey]?.sessions?.get(sessionId)?.let { return it }
            }
            sourcesByKey.values.forEach { bucket ->
                bucket.sessions.values.firstOrNull { it.id == compositeId }?.let { return it }
            }
            return null
        }
    }

    fun findSource(sourceKey: String): ExternalSessionSource? {
        synchronized(lock) {
            return sourcesByKey[sourceKey]?.source
        }
    }

    fun allSources(): List<ExternalSessionSource> {
        synchronized(lock) {
            return sourcesByKey.values.mapNotNull { it.source }
        }
    }

    private fun notifySessionLifecycle(sessionIds: Set<String>) {
        if (sessionIds.isEmpty()) return
        sessionLifecycleListeners.forEach { listener ->
            runCatching { listener(sessionIds) }
        }
    }

    private fun ExternalSessionSource.sameRuntimeIdentity(other: ExternalSessionSource): Boolean =
        key == other.key && pluginId == other.pluginId && pluginVersion == other.pluginVersion &&
            handlers == other.handlers && runtime == other.runtime

    private fun ExternalSessionSource.isCurrentFor(plugin: InstalledPlugin): Boolean =
        plugin.id == pluginId && plugin.record.version == pluginVersion &&
            plugin.content.sessions.any { definition ->
                definition.key == key && definition.pluginId == pluginId &&
                    definition.pluginVersion == pluginVersion && definition.handlers == handlers &&
                    definition.runtime == runtime
            }

    private fun sameSessionScope(
        left: ExternalSessionSummary,
        right: ExternalSessionSummary
    ): Boolean =
        left.sourceKey == right.sourceKey && left.id == right.id &&
            left.sessionId == right.sessionId && left.pluginId == right.pluginId &&
            left.backendId == right.backendId && left.workspaceId == right.workspaceId &&
            left.pluginVersion == right.pluginVersion &&
            left.id == ExternalSessionSummary.compositeId(left.sourceKey, left.sessionId) &&
            right.id == ExternalSessionSummary.compositeId(right.sourceKey, right.sessionId)

    private fun getOrCreateBucketLocked(pluginId: String, sourceId: String): SourceState {
        val sourceKey = resolveSourceKey(pluginId, sourceId)
        return sourcesByKey.getOrPut(sourceKey) {
            SourceState(
                pluginId = pluginId,
                pluginName = pluginId,
                sourceKey = sourceKey,
                title = sourceId
            )
        }
    }

    private fun resolveSourceKey(pluginId: String, sourceIdOrKey: String): String =
        if (sourceIdOrKey.startsWith("$pluginId:")) sourceIdOrKey
        else pluginContributionName(pluginId, sourceIdOrKey)

    private fun normalizeSummary(bucket: SourceState, raw: ExternalSessionSummary): ExternalSessionSummary {
        val prefix = "${bucket.sourceKey}|"
        val resolvedSessionId = when {
            raw.sessionId.startsWith(prefix) -> raw.sessionId.removePrefix(prefix)
            raw.sessionId.isNotBlank() -> raw.sessionId
            raw.id.startsWith(prefix) -> raw.id.removePrefix(prefix)
            else -> raw.id
        }
        val resolvedSourceTitle = raw.sourceTitle.ifBlank { bucket.title }
        val resolvedPluginName = raw.pluginName.ifBlank { bucket.pluginName }
        val resolvedPluginVersion = raw.pluginVersion.ifBlank { bucket.source?.pluginVersion.orEmpty() }
        return raw.copy(
            id = ExternalSessionSummary.compositeId(bucket.sourceKey, resolvedSessionId),
            sessionId = resolvedSessionId,
            sourceKey = bucket.sourceKey,
            sourceTitle = resolvedSourceTitle,
            pluginId = bucket.pluginId,
            pluginName = resolvedPluginName,
            pluginVersion = resolvedPluginVersion
        )
    }

    private fun publishGroupsLocked() {
        val grouped = LinkedHashMap<String, MutableList<SourceState>>()
        sourcesByKey.values.forEach { bucket ->
            grouped.getOrPut(bucket.pluginId) { mutableListOf() }.add(bucket)
        }
        _groups.value = grouped.entries.map { (pluginId, buckets) ->
            val pluginName = buckets.firstOrNull { it.pluginName.isNotBlank() }?.pluginName ?: pluginId
            val sessions = buckets
                .flatMap { it.sessions.values }
                .sortedWith(SUMMARY_COMPARATOR)
            val loading = buckets.any { it.loading }
            val error = buckets.firstNotNullOfOrNull { it.error }
            ExternalSessionGroup(
                pluginId = pluginId,
                pluginName = pluginName,
                sessions = sessions,
                loading = loading,
                error = error
            )
        }
    }

    private fun publishThinkingLocked() {
        _thinking.value = LinkedHashMap(thinkingByCompositeId)
    }

    private companion object {
        val SUMMARY_COMPARATOR = compareByDescending<ExternalSessionSummary> { it.isPinned }
            .thenByDescending { it.updatedAt }
            .thenBy { it.title }
    }
}
