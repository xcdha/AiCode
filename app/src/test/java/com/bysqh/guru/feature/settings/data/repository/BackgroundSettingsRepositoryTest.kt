package com.bysqh.guru.feature.settings.data.repository

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.bysqh.guru.core.theme.ThemePackSlot
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class BackgroundSettingsRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context = mockk<Context>()
    private val resolver = mockk<ContentResolver>()
    private val uri = mockk<Uri>()
    private val themes = mockk<ThemePackRepository>()
    private var stored = emptyPreferences()
    private lateinit var repository: BackgroundSettingsRepository

    @Before
    fun setUp() {
        every { context.filesDir } returns temporary.root
        every { context.contentResolver } returns resolver
        every { themes.appearanceFlow } returns emptyFlow()
        every { themes.resetSelection(any(), ThemePackSlot.BACKGROUND) } just Runs
        coEvery { themes.editAppearance(any()) } coAnswers {
            val update = firstArg<(MutablePreferences) -> Unit>()
            stored.toMutablePreferences().also { next ->
                update(next)
                stored = next.toPreferences()
            }
        }
        repository = BackgroundSettingsRepository(context, themes)
    }

    @Test
    fun importsByBytesUsesOriginalPathKeyAndResetsOnlyTheBackgroundSlot() = runTest {
        stored = mutablePreferencesOf(PERSONAL_BACKGROUND_HIDDEN_KEY to true)
        every { resolver.openInputStream(uri) } answers { ByteArrayInputStream(BackgroundMediaFixtures.gif) }
        repository.setBackgroundImage(uri)
        val path = stored[BACKGROUND_IMAGE_KEY]!!
        assertEquals("backgrounds", File(path).parentFile!!.name)
        assertTrue(path.endsWith(".gif"))
        assertArrayEquals(BackgroundMediaFixtures.gif, File(path).readBytes())
        assertEquals(null, stored[PERSONAL_BACKGROUND_HIDDEN_KEY])
        verify(exactly = 1) { themes.resetSelection(any(), ThemePackSlot.BACKGROUND) }
        verify(exactly = 0) { resolver.getType(any()) }
        coVerify(exactly = 1) { themes.editAppearance(any()) }
    }

    @Test
    fun commitFailureIsVisibleToUiAndLeavesOldPathVisibilityAndFileUntouched() = runTest {
        val directory = File(temporary.root, "backgrounds").apply { mkdirs() }
        val old = File(directory, "old.png").apply { writeBytes(BackgroundMediaFixtures.png) }
        stored = mutablePreferencesOf(BACKGROUND_IMAGE_KEY to old.absolutePath, PERSONAL_BACKGROUND_HIDDEN_KEY to true)
        every { resolver.openInputStream(uri) } answers { ByteArrayInputStream(BackgroundMediaFixtures.gif) }
        coEvery { themes.editAppearance(any()) } throws IOException("preferences write failed")
        try {
            repository.setBackgroundImage(uri)
            error("expected IOException")
        } catch (error: IOException) {
            assertEquals("preferences write failed", error.message)
        }
        assertEquals(old.absolutePath, stored[BACKGROUND_IMAGE_KEY])
        assertEquals(true, stored[PERSONAL_BACKGROUND_HIDDEN_KEY])
        assertEquals(listOf(old.name), directory.listFiles().orEmpty().map { it.name })
    }

    @Test
    fun clearRemovesOriginalPathAndHiddenFlagThenDeletesTheOldFile() = runTest {
        val directory = File(temporary.root, "backgrounds").apply { mkdirs() }
        val old = File(directory, "old.gif").apply { writeBytes(BackgroundMediaFixtures.gif) }
        stored = mutablePreferencesOf(BACKGROUND_IMAGE_KEY to old.absolutePath, PERSONAL_BACKGROUND_HIDDEN_KEY to true)
        repository.clearBackground()
        assertEquals(null, stored[BACKGROUND_IMAGE_KEY])
        assertEquals(null, stored[PERSONAL_BACKGROUND_HIDDEN_KEY])
        assertFalse(old.exists())
        verify(exactly = 1) { themes.resetSelection(any(), ThemePackSlot.BACKGROUND) }
    }

    @Test
    fun opacityConstantsAndSliderMappingAreUnchanged() {
        assertEquals(0f, BackgroundSettingsRepository.MIN_ALPHA, 0f)
        assertEquals(0.2f, BackgroundSettingsRepository.MAX_ALPHA, 0f)
        assertEquals(0.15f, BackgroundSettingsRepository.DEFAULT_ALPHA, 0f)
        assertEquals(0f, BackgroundSettingsRepository.sliderToAlpha(-1f), 0f)
        assertEquals(0.2f, BackgroundSettingsRepository.sliderToAlpha(100f), 0f)
        assertEquals(0.2f, BackgroundSettingsRepository.sliderToAlpha(101f), 0f)
        assertEquals(75f, BackgroundSettingsRepository.alphaToSlider(0.15f), 0.0001f)
    }
}
