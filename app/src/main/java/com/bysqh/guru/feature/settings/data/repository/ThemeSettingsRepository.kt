package com.bysqh.guru.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.bysqh.guru.R
import com.bysqh.guru.core.theme.AccentColor
import com.bysqh.guru.core.theme.AppearanceOptions
import com.bysqh.guru.core.theme.PaletteStyle
import com.bysqh.guru.core.theme.ThemePackSlot
import com.bysqh.guru.core.theme.UiStyle
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** The host appearance mode; DARK_THEME_KEY remains a fallback for old installations. */
enum class AppThemeMode(val labelRes: Int) {
    AUTO(R.string.theme_auto),
    DARK(R.string.theme_dark),
    LIGHT(R.string.theme_light);

    companion object {
        fun fromPersisted(value: String?): AppThemeMode? = entries.firstOrNull { it.name == value }
    }
}

/** Built-in Guru appearance settings layered over the upstream theme-source repository. */
@Singleton
class ThemeSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val themePacks: ThemePackRepository
) {
    private companion object {
        val ACCENT_COLOR_KEY = stringPreferencesKey("appearance_accent_color")
        val PALETTE_STYLE_KEY = stringPreferencesKey("appearance_palette_style")
        val UI_STYLE_KEY = stringPreferencesKey("appearance_ui_style")
        val PURE_BLACK_KEY = booleanPreferencesKey("appearance_pure_black")
        val INTERFACE_SCALE_KEY = floatPreferencesKey("appearance_interface_scale")
    }

    val themeModeFlow: Flow<AppThemeMode> = themePacks.preferences.map { it.appThemeMode() }
    val themePresetIdFlow: Flow<String?> = themePacks.preferences.map { it[THEME_PRESET_KEY] }
    val dynamicColorFlow: Flow<Boolean> = themePacks.preferences.map { it[DYNAMIC_COLOR_KEY] == true }

    val accentColorFlow: Flow<AccentColor> = context.themeDataStore.data.map {
        AccentColor.fromId(it[ACCENT_COLOR_KEY])
    }
    val paletteStyleFlow: Flow<PaletteStyle> = context.themeDataStore.data.map {
        PaletteStyle.fromId(it[PALETTE_STYLE_KEY])
    }
    val uiStyleFlow: Flow<UiStyle> = context.themeDataStore.data.map {
        UiStyle.fromId(it[UI_STYLE_KEY])
    }
    val pureBlackFlow: Flow<Boolean> = context.themeDataStore.data.map { it[PURE_BLACK_KEY] == true }
    val interfaceScaleFlow: Flow<Float> = context.themeDataStore.data.map {
        AppearanceOptions.normalizeScale(it[INTERFACE_SCALE_KEY] ?: AppearanceOptions.DEFAULT_SCALE)
    }

    suspend fun setAccentColor(value: AccentColor) {
        context.themeDataStore.edit { it[ACCENT_COLOR_KEY] = value.id }
    }

    suspend fun setPaletteStyle(value: PaletteStyle) {
        context.themeDataStore.edit { it[PALETTE_STYLE_KEY] = value.id }
    }

    suspend fun setUiStyle(value: UiStyle) {
        context.themeDataStore.edit { it[UI_STYLE_KEY] = value.id }
    }

    suspend fun setPureBlack(enabled: Boolean) {
        context.themeDataStore.edit { it[PURE_BLACK_KEY] = enabled }
    }

    suspend fun setInterfaceScale(value: Float) {
        context.themeDataStore.edit { it[INTERFACE_SCALE_KEY] = AppearanceOptions.normalizeScale(value) }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        themePacks.editAppearance { it[THEME_MODE_KEY] = mode.name }
    }

    suspend fun setThemePresetId(id: String) {
        themePacks.editAppearance {
            it[THEME_PRESET_KEY] = id
            it.remove(DYNAMIC_COLOR_KEY)
            themePacks.resetSelection(it, ThemePackSlot.APP)
        }
    }

    suspend fun setDynamicColorEnabled(enabled: Boolean) {
        themePacks.editAppearance { it[DYNAMIC_COLOR_KEY] = enabled }
    }

    suspend fun snapshot(): String? = themeModeFlow.first().name

    suspend fun restore(value: String?) {
        themePacks.editAppearance {
            if (value == null) it.remove(THEME_MODE_KEY) else it[THEME_MODE_KEY] = value
        }
    }

    suspend fun presetSnapshot(): String? = themePresetIdFlow.first()

    suspend fun dynamicColorSnapshot(): Boolean = dynamicColorFlow.first()

    suspend fun restoreColors(presetId: String?, dynamicColor: Boolean) {
        themePacks.editAppearance {
            if (presetId == null) it.remove(THEME_PRESET_KEY) else it[THEME_PRESET_KEY] = presetId
            it[DYNAMIC_COLOR_KEY] = dynamicColor
            themePacks.resetSelection(it, ThemePackSlot.APP)
        }
    }
}
