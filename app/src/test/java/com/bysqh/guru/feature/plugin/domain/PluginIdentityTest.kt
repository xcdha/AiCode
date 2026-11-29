package com.bysqh.guru.feature.plugin.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginIdentityTest {
    @Test
    fun acceptsAsciiAndCommonChineseIdentityCharacters() {
        listOf("community.demo-kit", "作者.示例插件", "a1-作者.插件-2", "㐀.䶿").forEach {
            assertTrue(it, PluginIdentity.isValidPluginId(it))
        }
        listOf("Community.demo", "作者.示_例", "作者.Upper", "作者.", "作者.名." + "长".repeat(33)).forEach {
            assertFalse(it, PluginIdentity.isValidPluginId(it))
        }
        assertTrue(PluginIdentity.isPublisherForId("作者", "作者.示例插件"))
        assertFalse(PluginIdentity.isPublisherForId("甲", "作者.示例插件"))
    }

    @Test
    fun asciiToolAndMcpNamesRemainUnchanged() {
        assertEquals("plugin__demo_plugin__echo", PluginIdentity.agentToolName("demo.plugin", "echo"))
        assertEquals("plugin__demo_plugin__main__local", PluginIdentity.mcpServerName("demo.plugin", "main", "local"))
    }

    @Test
    fun chineseIdentityHasStableDistinctAsciiNamesForToolsAndMcpServers() {
        val firstTool = PluginIdentity.agentToolName("中文.示例插件", "echo")
        val secondTool = PluginIdentity.agentToolName("中文.第二个插件", "echo")
        assertNotEquals(firstTool, secondTool)
        assertTrue(firstTool.matches(Regex("^[A-Za-z0-9_-]{1,64}$")))
        assertEquals(firstTool, PluginIdentity.agentToolName("中文.示例插件", "echo"))

        val firstServer = PluginIdentity.mcpServerName("中文.示例插件", "main", "local")
        val secondServer = PluginIdentity.mcpServerName("中文.第二个插件", "main", "local")
        assertNotEquals(firstServer, secondServer)
        assertTrue(firstServer.matches(Regex("^[A-Za-z0-9_-]+$")))
        assertTrue(PluginIdentity.isOwnAgentTool("中文.示例插件", firstTool))
        assertFalse(PluginIdentity.isOwnAgentTool("中文.第二个插件", firstTool))
    }

    @Test
    fun chineseReleaseAssetsUseStableAsciiHashWhileAsciiNamingIsUnchanged() {
        assertEquals("demo.plugin_1.2.3.zip", PluginIdentity.releaseAssetName("demo.plugin", "1.2.3"))
        val asset = "cn-5d53b86adde587401f28cc5c58687d8d5f5a7a03d9835f49333dff9f3eadebc9_1.2.3.zip"
        assertEquals(asset, PluginIdentity.releaseAssetName("中文.示例插件", "1.2.3"))
        assertEquals("1.2.3", PluginIdentity.releaseAssetVersion("中文.示例插件", asset))
        assertEquals(null, PluginIdentity.releaseAssetVersion("中文.第二个插件", asset))
    }
}
