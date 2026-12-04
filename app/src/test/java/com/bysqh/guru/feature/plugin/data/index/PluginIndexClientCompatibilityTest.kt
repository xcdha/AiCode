package com.bysqh.guru.feature.plugin.data.index

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.bysqh.guru.feature.plugin.data.PluginStoreSettingsRepository
import com.bysqh.guru.feature.plugin.domain.LocalizedText
import io.mockk.every
import io.mockk.mockk
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PluginIndexClientCompatibilityTest {

    private fun client(appVersion: String?): PluginIndexClient {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val context = mockk<Context>()
        val packageManager = mockk<PackageManager>()
        val packageInfo = PackageInfo().apply { versionName = appVersion }
        every { context.packageName } returns "com.bysqh.guru"
        every { context.packageManager } returns packageManager
        every { context.filesDir } returns application.filesDir
        every { context.cacheDir } returns application.cacheDir
        every { packageManager.getPackageInfo("com.bysqh.guru", 0) } returns packageInfo
        return PluginIndexClient(
            context = context,
            client = OkHttpClient(),
            storeSettings = mockk<PluginStoreSettingsRepository>(relaxed = true)
        )
    }

    private fun plugin(minAppVersion: String? = null, minPluginApiVersion: String? = null) =
        PluginIndexPlugin(
            id = "author.sample",
            name = LocalizedText.single("Sample"),
            description = LocalizedText.single("Sample plugin"),
            author = "author",
            repository = "https://github.com/author/sample",
            minAppVersion = minAppVersion,
            minPluginApiVersion = minPluginApiVersion
        )

    @Test
    fun appAndPluginApiMinimumsAreCheckedIndependently() {
        val client = client("1.5.0")
        assertTrue(client.isCompatible(plugin(minAppVersion = "1.0.0", minPluginApiVersion = "1.1.0")))
        assertFalse(client.isCompatible(plugin(minAppVersion = "1.6.0", minPluginApiVersion = "1.1.0")))
        assertFalse(client.isCompatible(plugin(minAppVersion = "1.0.0", minPluginApiVersion = "1.2.0")))
    }

    @Test
    fun unknownHostAppVersionDoesNotBypassPluginApiMinimum() {
        val client = client("not-a-semver-version")
        assertTrue(client.isCompatible(plugin(minAppVersion = "1.0.0", minPluginApiVersion = "1.1.0")))
        assertFalse(client.isCompatible(plugin(minAppVersion = "1.0.0", minPluginApiVersion = "2.0.0")))
        assertFalse(client.isCompatible(plugin(minPluginApiVersion = "2.0.0")))
    }
}
