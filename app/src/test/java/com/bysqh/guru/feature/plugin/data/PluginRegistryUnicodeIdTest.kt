package com.bysqh.guru.feature.plugin.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginRegistryUnicodeIdTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun registryAndInstallTransactionRoundTripChinesePluginId() {
        val id = "中文.示例插件"
        val registryFile = File(tmp.root, "plugin-registry.json")
        val store = PluginRegistryStore(registryFile)
        val record = PluginRecord(
            id = id,
            version = "1.0.0",
            enabled = true,
            installedAt = 1L,
            origin = "local",
            archiveSha256 = "archive",
            manifestSha256 = "manifest"
        )

        store.save(listOf(record))
        assertEquals(id, PluginRegistryStore(registryFile).load().single().id)

        store.saveInstallTransaction(PluginInstallTransaction(id, "revision", hadPrevious = false))
        assertEquals(id, store.loadInstallTransaction()?.id)
    }
}
