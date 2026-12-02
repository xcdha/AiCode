package com.bysqh.guru.feature.plugin.presentation

import androidx.compose.ui.graphics.Color
import com.bysqh.guru.core.theme.AppThemePreset
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginThemeTokensTest {

    private val lightTheme = AppThemePreset.DEFAULT.light
    private val darkTheme = AppThemePreset.DEFAULT.dark

    @Test
    fun upstreamAicodeTokens_areAliasesOfGuruTokens() {
        val variables = PluginThemeTokens.variables(lightTheme.colorScheme, lightTheme.semanticColors, 1.25f)

        for (suffix in listOf(
            "bg", "surface", "surface-variant", "on-surface", "on-surface-variant",
            "primary", "on-primary", "primary-container", "primary-soft", "tertiary",
            "tertiary-soft", "outline", "outline-soft", "error", "success", "success-soft",
            "warning", "warning-container", "warning-soft", "page-bg", "card-surface",
            "subtle-text", "subtle-border", "space-xs", "space-sm", "space-md", "space-lg",
            "space-xl", "radius-xs", "radius-sm", "radius-md", "radius-md-large", "radius-lg",
            "radius-xl", "font-scale", "touch-target", "switch-track", "switch-thumb", "font-sans",
            "font-mono", "text-field-border", "text-field-focused-bg", "text-field-disabled-border",
            "text-field-disabled-text", "dialog-surface"
        )) {
            assertEquals(suffix, variables["--guru-$suffix"], variables["--aicode-$suffix"])
        }
        assertEquals(variables["--guru-bg"], variables["--aicode-background"])
        assertEquals(variables["--guru-on-surface"], variables["--aicode-fg"])
        assertEquals(variables["--guru-on-surface"], variables["--aicode-text"])
        assertEquals(variables["--guru-on-surface-variant"], variables["--aicode-text-secondary"])
        assertEquals(variables["--guru-outline"], variables["--aicode-border"])
        assertEquals(variables["--guru-primary"], variables["--aicode-accent"])
        assertEquals(variables["--guru-error"], variables["--aicode-danger"])
        assertEquals(variables["--guru-surface"], variables["--aicode-input-bg"])
    }

    @Test
    fun lightTextFields_useAppOutlineAndFocusedSurface() {
        val variables = PluginThemeTokens.variables(lightTheme.colorScheme, lightTheme.semanticColors, 1f)

        assertEquals("#E5E5EA", variables["--guru-text-field-border"])
        assertEquals("#FFFFFF", variables["--guru-text-field-focused-bg"])
        assertEquals("rgba(229,229,234,0.502)", variables["--guru-text-field-disabled-border"])
        assertEquals("rgba(15,23,42,0.380)", variables["--guru-text-field-disabled-text"])
    }

    @Test
    fun darkTextFields_useAppOutlineAlphaAndFocusedSurface() {
        val variables = PluginThemeTokens.variables(darkTheme.colorScheme, darkTheme.semanticColors, 1f)

        assertEquals("rgba(51,65,85,0.600)", variables["--guru-text-field-border"])
        assertEquals("rgba(19,39,63,0.800)", variables["--guru-text-field-focused-bg"])
        assertEquals("rgba(51,65,85,0.302)", variables["--guru-text-field-disabled-border"])
        assertEquals("rgba(234,242,255,0.380)", variables["--guru-text-field-disabled-text"])
    }

    @Test
    fun dialogs_followHighSurfaceInBothThemes() {
        val light = PluginThemeTokens.variables(lightTheme.colorScheme, lightTheme.semanticColors, 1f)
        val dark = PluginThemeTokens.variables(darkTheme.colorScheme, darkTheme.semanticColors, 1f)

        assertEquals("#EAF4FF", light["--guru-dialog-surface"])
        assertEquals("#13273F", dark["--guru-dialog-surface"])
    }

    @Test
    fun dialogSurface_followsCurrentColorScheme() {
        val scheme = lightTheme.colorScheme.copy(surfaceContainerHigh = Color(0xFFABCDEF))
        val variables = PluginThemeTokens.variables(scheme, lightTheme.semanticColors, 1f)

        assertEquals("#ABCDEF", variables["--guru-dialog-surface"])
    }

    @Test
    fun textFieldTokens_followCurrentColorSchemeAndCardSurface() {
        val scheme = lightTheme.colorScheme.copy(
            outlineVariant = Color(0xFF123456),
            onSurface = Color(0xFF654321)
        )
        val semantic = lightTheme.semanticColors.copy(cardSurface = Color(0xFFF1F2F3))
        val variables = PluginThemeTokens.variables(scheme, semantic, 1.5f)

        assertEquals("#123456", variables["--guru-text-field-border"])
        assertEquals("#F1F2F3", variables["--guru-text-field-focused-bg"])
        assertEquals("rgba(18,52,86,0.502)", variables["--guru-text-field-disabled-border"])
        assertEquals("rgba(101,67,33,0.380)", variables["--guru-text-field-disabled-text"])
        assertEquals("1.50", variables["--guru-font-scale"])
    }
}
