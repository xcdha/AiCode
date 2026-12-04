package com.bysqh.guru.feature.plugin.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PluginRepositoryConfirmationTest {

    @Test
    fun shortGitHubRepositoryMatchesFullAddress() {
        assertEquals(
            normalizeRepositoryInput("https://github.com/wxichen/guru-plugins"),
            normalizeRepositoryInput("wxichen/guru-plugins")
        )
    }

    @Test
    fun differentRepositoryDoesNotMatch() {
        assertNotEquals(
            normalizeRepositoryInput("wxichen/guru-plugins"),
            normalizeRepositoryInput("wxichen/other-plugin")
        )
    }
}
