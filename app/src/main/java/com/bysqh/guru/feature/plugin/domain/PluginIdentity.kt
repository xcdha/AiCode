package com.bysqh.guru.feature.plugin.domain

import java.security.MessageDigest

/** Stable plugin identity rules and ASCII names for external tool APIs. */
object PluginIdentity {
    private val ID_PART = "[a-z㐀-䶿一-鿿][a-z0-9-㐀-䶿一-鿿]{0,31}"
    private val PLUGIN_ID = Regex("^$ID_PART[.]$ID_PART$")
    private val PUBLISHER = Regex("^[a-z㐀-䶿一-鿿][a-z0-9-㐀-䶿一-鿿]{0,31}$")

    fun isValidPluginId(id: String): Boolean = PLUGIN_ID.matches(id)

    fun isValidPublisher(publisher: String): Boolean = PUBLISHER.matches(publisher)

    fun isPublisherForId(publisher: String, pluginId: String): Boolean =
        isValidPluginId(pluginId) && isValidPublisher(publisher) && pluginId.substringBefore('.') == publisher

    fun namespaceToken(pluginId: String): String = if (pluginId.all { it.code <= 0x7f }) {
        sanitize(pluginId)
    } else {
        "u__${digest("SHA-256", pluginId).take(32)}"
    }

    fun agentToolName(pluginId: String, localId: String): String {
        val raw = "plugin__${namespaceToken(pluginId)}__${sanitize(localId)}"
        if (raw.length <= 64) return raw
        val suffix = "__${digest("SHA-1", raw).take(8)}"
        return raw.take(64 - suffix.length).trimEnd('_', '-') + suffix
    }

    fun mcpServerName(pluginId: String, localId: String, serverName: String): String =
        "plugin__${namespaceToken(pluginId)}__${sanitize(localId).ifBlank { "server" }}__${sanitize(serverName).ifBlank { "server" }}"

    fun isOwnAgentTool(pluginId: String, toolName: String): Boolean =
        toolName.startsWith("plugin__${namespaceToken(pluginId)}__")

    /** GitHub normalizes special characters in release asset names; keep non-ASCII IDs out of filenames. */
    fun releaseAssetStem(pluginId: String): String =
        if (pluginId.all { it.code <= 0x7f }) pluginId else "cn-${digest("SHA-256", pluginId)}"

    fun releaseAssetName(pluginId: String, version: String): String =
        "${releaseAssetStem(pluginId)}_$version.zip"

    fun releaseAssetVersion(pluginId: String, assetName: String): String? {
        val prefix = "${releaseAssetStem(pluginId)}_"
        if (!assetName.startsWith(prefix) || !assetName.endsWith(".zip")) return null
        return assetName.removePrefix(prefix).removeSuffix(".zip")
            .takeIf { !it.startsWith("v") && SemVer.parse(it) != null }
    }

    private fun sanitize(value: String): String = value.map { c ->
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-') c else '_'
    }.joinToString("")

    private fun digest(algorithm: String, value: String): String =
        MessageDigest.getInstance(algorithm).digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
