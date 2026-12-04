package com.bysqh.guru.feature.plugin.data.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginIndexParserTest {

    private fun index(vararg plugins: String): ByteArray =
        """{"schema_version":1,"plugins":[${plugins.joinToString(",")}]}""".toByteArray()

    private fun plugin(
        version: String? = null,
        minAppVersion: String? = null,
        minPluginApiVersion: String? = null,
        tags: List<String>? = null,
        name: String = "\"Sample Plugin\"",
        description: String = "\"Sample\"",
        id: String = "author-name.sample-plugin",
        author: String = "author-name"
    ): String = buildString {
        append("{")
        append("\"id\":\"$id\",")
        append("\"name\":$name,")
        append("\"description\":$description,")
        append("\"author\":\"$author\",")
        append("\"repository\":\"https://github.com/author-name/sample-plugin\"")
        version?.let { append(",\"version\":\"$it\"") }
        minAppVersion?.let { append(",\"min_app_version\":\"$it\"") }
        minPluginApiVersion?.let { append(",\"min_plugin_api_version\":\"$it\"") }
        tags?.let { append(",\"tags\":[${it.joinToString(",") { tag -> "\"$tag\"" }}]") }
        append("}")
    }

    @Test
    fun parsesMinimalPluginWithoutOptionalFields() {
        val result = PluginIndexParser.parse(index(plugin()))
        assertEquals(1, result.plugins.size)
        assertEquals("Sample Plugin", result.plugins[0].name.resolve("en"))
        assertEquals("Sample", result.plugins[0].description.resolve("zh-CN"))
        assertNull(result.plugins[0].version)
        assertNull(result.plugins[0].minAppVersion)
        assertNull(result.plugins[0].minPluginApiVersion)
        assertTrue(result.plugins[0].tags.isEmpty())
    }

    @Test
    fun parsesLocalizedTextAndResolvesByLanguageTag() {
        val result = PluginIndexParser.parse(
            index(
                plugin(
                    name = """{"default":"Sample Plugin","zh-CN":"示例插件"}""",
                    description = """{"default":"Sample","zh_CN":"示例"}"""
                )
            )
        )
        val parsed = result.plugins.single()
        assertEquals("示例插件", parsed.name.resolve("zh-CN"))
        assertEquals("示例插件", parsed.name.resolve("zh"))
        assertEquals("Sample Plugin", parsed.name.resolve("en"))
        assertEquals("示例", parsed.description.resolve("zh-CN"))
    }

    @Test
    fun rejectsInvalidLanguageTag() {
        val error = runCatching {
            PluginIndexParser.parse(index(plugin(name = """{"zh-CN":"示例","bad tag":"x"}""")))
        }.exceptionOrNull()
        assertTrue(error is PluginIndexException)
    }

    @Test
    fun rejectsDuplicateNormalizedLanguageTags() {
        val error = runCatching {
            PluginIndexParser.parse(index(plugin(name = """{"zh-CN":"甲","zh_cn":"乙"}""")))
        }.exceptionOrNull()
        assertTrue(error is PluginIndexException)
    }

    @Test
    fun rejectsBlankLocalizedText() {
        val error = runCatching {
            PluginIndexParser.parse(index(plugin(name = """{"default":"   "}""")))
        }.exceptionOrNull()
        assertTrue(error is PluginIndexException)
    }

    @Test
    fun rejectsNonStringLocalizedValue() {
        val error = runCatching {
            PluginIndexParser.parse(index(plugin(name = """{"zh-CN":1}""")))
        }.exceptionOrNull()
        assertTrue(error is PluginIndexException)
    }

    @Test
    fun rejectsOverlongLocalizedName() {
        val longName = "a".repeat(121)
        val error = runCatching {
            PluginIndexParser.parse(index(plugin(name = "\"$longName\"")))
        }.exceptionOrNull()
        assertTrue(error is PluginIndexException)
    }

    @Test
    fun rejectsNewlineInNameButAllowsItInDescription() {
        val nameError = runCatching {
            PluginIndexParser.parse(index(plugin(name = "\"Line\\nBreak\"")))
        }.exceptionOrNull()
        assertTrue(nameError is PluginIndexException)

        val result = PluginIndexParser.parse(index(plugin(description = "\"Line\\nBreak\"")))
        assertEquals("Line\nBreak", result.plugins.single().description.resolve("en"))
    }

    @Test
    fun rejectsVersionStartingWithV() {
        val error = runCatching {
            PluginIndexParser.parse(index(plugin(version = "v1.0.0")))
        }.exceptionOrNull()
        assertTrue(error is PluginIndexException)
    }

    @Test
    fun parsesBothIndependentMinimumVersionFields() {
        val parsed = PluginIndexParser.parse(
            index(plugin(minAppVersion = "1.8.0", minPluginApiVersion = "1.1.0"))
        ).plugins.single()
        assertEquals("1.8.0", parsed.minAppVersion)
        assertEquals("1.1.0", parsed.minPluginApiVersion)
    }

    @Test
    fun rejectsInvalidMinimumAppAndPluginApiVersionsIndependently() {
        val invalidApp = runCatching {
            PluginIndexParser.parse(index(plugin(minAppVersion = "1.x")))
        }.exceptionOrNull()
        assertTrue(invalidApp is PluginIndexException)
        assertTrue(invalidApp?.message.orEmpty().contains("min_app_version"))

        val invalidApi = runCatching {
            PluginIndexParser.parse(index(plugin(minPluginApiVersion = "1.x")))
        }.exceptionOrNull()
        assertTrue(invalidApi is PluginIndexException)
        assertTrue(invalidApi?.message.orEmpty().contains("min_plugin_api_version"))
    }

    @Test
    fun parsesChineseIdentityAndRejectsMismatchedAuthorPrefix() {
        val parsed = PluginIndexParser.parse(
            index(plugin(id = "中文.示例插件", author = "中文"))
        ).plugins.single()
        assertEquals("中文.示例插件", parsed.id)
        assertEquals("中文", parsed.author)

        val error = runCatching {
            PluginIndexParser.parse(index(plugin(id = "中文.示例插件", author = "作者")))
        }.exceptionOrNull()
        assertTrue(error is PluginIndexException)
    }

    @Test
    fun chineseIdentityKeepsStableAsciiReleaseAssetHash() {
        assertEquals(
            "author-name.sample-plugin_1.0.0.zip",
            com.bysqh.guru.feature.plugin.domain.PluginIdentity.releaseAssetName("author-name.sample-plugin", "1.0.0")
        )
        assertEquals(
            "cn-5d53b86adde587401f28cc5c58687d8d5f5a7a03d9835f49333dff9f3eadebc9_1.2.3.zip",
            com.bysqh.guru.feature.plugin.domain.PluginIdentity.releaseAssetName("中文.示例插件", "1.2.3")
        )
        assertEquals(
            "1.2.3",
            com.bysqh.guru.feature.plugin.domain.PluginIdentity.releaseAssetVersion(
                "中文.示例插件",
                "cn-5d53b86adde587401f28cc5c58687d8d5f5a7a03d9835f49333dff9f3eadebc9_1.2.3.zip"
            )
        )
    }

    @Test
    fun mapsUnknownTagsToOtherAndDeduplicatesAfterNormalization() {
        val parsed = PluginIndexParser.parse(
            index(plugin(tags = listOf("tool", "brand-new-tag", "another-new-tag", "editor")))
        ).plugins.single()
        assertEquals(listOf("tool", PluginTags.OTHER, PluginTags.EDITOR), parsed.tags)

        val collisions = PluginIndexParser.parse(
            index(plugin(tags = listOf("unknown-one", "other", "unknown-two")))
        ).plugins.single()
        assertEquals(listOf(PluginTags.OTHER), collisions.tags)
    }

    @Test
    fun normalizesTagsThroughPluginTagsHelper() {
        assertEquals(listOf("ui"), PluginTags.normalize(listOf("ui", "ui")))
        assertEquals(listOf(PluginTags.OTHER, "ui"), PluginTags.normalize(listOf("new", "ui")))
        assertEquals(listOf(PluginTags.EDITOR), PluginTags.normalize(listOf("editor", "editor")))
    }

    @Test
    fun rejectsTooManyRawTagsAndDuplicateRawTags() {
        val tooMany = runCatching {
            PluginIndexParser.parse(index(plugin(tags = listOf("tool", "ui", "mcp", "agent", "skill"))))
        }.exceptionOrNull()
        assertTrue(tooMany is PluginIndexException)

        val duplicate = runCatching {
            PluginIndexParser.parse(index(plugin(tags = listOf("tool", "tool"))))
        }.exceptionOrNull()
        assertTrue(duplicate is PluginIndexException)
    }

    @Test
    fun rejectsDuplicatePluginIds() {
        val error = runCatching {
            PluginIndexParser.parse(index(plugin(), plugin()))
        }.exceptionOrNull()
        assertTrue(error is PluginIndexException)
    }

    @Test
    fun officialPluginIsDeterminedByRepositoryOwner() {
        assertTrue(PluginOfficialRepositories.isOfficial("https://github.com/jieapi/aicode"))
        assertTrue(PluginOfficialRepositories.isOfficial("https://github.com/jieapi/aicode-plugin"))
        assertFalse(PluginOfficialRepositories.isOfficial("https://github.com/other/aicode-plugin"))
    }
}
