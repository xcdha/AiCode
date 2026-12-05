package com.bysqh.guru.feature.plugin.presentation

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class PluginHostUiAssetsTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val handler: PluginWebViewFactory.HostUiAssetHandler
        get() = PluginWebViewFactory.HostUiAssetHandler(context) { emptyMap() }

    private fun packagedBytes(asset: String): ByteArray =
        context.assets.open("plugin-ui/$asset").use { it.readBytes() }

    @Test
    fun upstreamPageSdkUrlsServeCurrentPackagedFilesAndJavascriptMime() {
        val oldBridge = handler.handle("aicode.js")
        val oldVueUi = handler.handle("aicode-ui-vue.js")
        val currentBridge = handler.handle("guru.js")
        val currentVueUi = handler.handle("guru-ui-vue.js")

        assertNotNull(oldBridge)
        assertNotNull(oldVueUi)
        assertNotNull(currentBridge)
        assertNotNull(currentVueUi)
        assertEquals("application/javascript", oldBridge!!.mimeType)
        assertEquals("application/javascript", oldVueUi!!.mimeType)
        assertArrayEquals(packagedBytes("guru.js"), oldBridge.data.readBytes())
        assertArrayEquals(packagedBytes("guru-ui-vue.js"), oldVueUi.data.readBytes())
        assertArrayEquals(packagedBytes("guru.js"), currentBridge!!.data.readBytes())
        assertArrayEquals(packagedBytes("guru-ui-vue.js"), currentVueUi!!.data.readBytes())
    }

    @Test
    fun uiCssAndVueRuntimeServeThroughTheSameLegacyPath() {
        listOf("ui.css" to "text/css", "vue.global.prod.js" to "application/javascript",
            "vue-router.global.prod.js" to "application/javascript").forEach { (path, mime) ->
            val response = handler.handle(path)
            assertNotNull(path, response)
            assertEquals(path, mime, response!!.mimeType)
            assertArrayEquals(path, packagedBytes(path), response.data.readBytes())
        }
    }

    @Test
    fun markdownNestedAssetsRetainTheirPathsAndBytes() {
        listOf("markdown/marked.min.js", "markdown/purify.min.js",
            "markdown/highlight.min.js", "markdown/github-markdown-dark.css").forEach { path ->
            val response = handler.handle(path)
            assertNotNull(path, response)
            assertArrayEquals(path, packagedBytes(path), response!!.data.readBytes())
        }
    }

    @Test
    fun themeCssIsGeneratedFromCurrentVariablesAndNotCached() {
        val colors = mutableMapOf("--aicode-page-bg" to "#123456")
        val liveHandler = PluginWebViewFactory.HostUiAssetHandler(context) { colors.toMap() }
        val first = liveHandler.handle("theme.css")!!
        assertEquals("text/css", first.mimeType)
        assertEquals("no-store", first.responseHeaders["Cache-Control"])
        assertEquals(":root{--aicode-page-bg:#123456;}".trim(), first.data.readBytes().decodeToString())

        colors["--aicode-page-bg"] = "#654321"
        val second = liveHandler.handle("theme.css")!!
        assertEquals(":root{--aicode-page-bg:#654321;}", second.data.readBytes().decodeToString())
    }

    @Test
    fun blankAbsoluteAndTraversalPathsRemainRejectedBeforeAssetOpen() {
        listOf("", " ", "/guru.js", "../guru.js", "./guru.js",
            "markdown/../guru.js", "markdown/./marked.min.js").forEach { path ->
            assertNull(path, handler.handle(path))
        }
    }
}
