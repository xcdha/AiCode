package com.bysqh.guru.feature.settings.presentation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bysqh.guru.R
import com.bysqh.guru.core.theme.AccentColor
import com.bysqh.guru.core.theme.AppThemePreset
import com.bysqh.guru.core.theme.PaletteStyle
import com.bysqh.guru.core.theme.Spacing
import com.bysqh.guru.core.theme.ThemePackSlot
import com.bysqh.guru.core.theme.UiStyle
import com.bysqh.guru.core.theme.isDynamicColorSupported
import com.bysqh.guru.core.ui.AppSwitch
import com.bysqh.guru.core.ui.ContentWidth
import com.bysqh.guru.feature.settings.data.repository.AppThemeMode
import com.bysqh.guru.feature.settings.presentation.SettingsViewModel
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.Package

@Composable
internal fun AppearanceSettingsSection(
    viewModel: SettingsViewModel,
    onOpenThemePacks: () -> Unit
) {
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val themePresetId by viewModel.themePresetId.collectAsStateWithLifecycle()
    val dynamicColorEnabled by viewModel.dynamicColorEnabled.collectAsStateWithLifecycle()
    val appearance by viewModel.appearance.collectAsStateWithLifecycle()
    val dynamicColorSupported = isDynamicColorSupported
    val dynamicColorActive = dynamicColorEnabled && dynamicColorSupported
    val themePackCount = appearance.activeThemePackCount(dynamicColorActive)
    val accentColor by viewModel.accentColor.collectAsStateWithLifecycle()
    val paletteStyle by viewModel.paletteStyle.collectAsStateWithLifecycle()
    val uiStyle by viewModel.uiStyle.collectAsStateWithLifecycle()
    val pureBlack by viewModel.pureBlack.collectAsStateWithLifecycle()
    val interfaceScale by viewModel.interfaceScale.collectAsStateWithLifecycle()
    val swipeBackEnabled by viewModel.swipeBackEnabled.collectAsStateWithLifecycle()
    val predictiveBackEnabled by viewModel.predictiveBackEnabled.collectAsStateWithLifecycle()

    val systemDark = isSystemInDarkTheme()
    val effectiveDark = when (themeMode) {
        AppThemeMode.AUTO -> systemDark
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
    }
    var scalePercent by remember(interfaceScale) {
        mutableFloatStateOf((interfaceScale * 100f).coerceIn(85f, 115f))
    }

    Column(
        modifier = Modifier.fillMaxSize().widthIn(max = ContentWidth.readable)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.lg).padding(bottom = Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        SettingsGroupHeader(text = stringResource(R.string.appearance_group_color))
        SettingsGroup {
            Column(modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)) {
                OptionLabel(stringResource(R.string.appearance_theme_mode))
                ChipRow(
                    options = listOf(
                        AppThemeMode.AUTO to stringResource(R.string.theme_auto),
                        AppThemeMode.DARK to stringResource(R.string.theme_dark),
                        AppThemeMode.LIGHT to stringResource(R.string.theme_light)
                    ), selected = themeMode, onSelect = viewModel::setThemeMode
                )
            }
            SettingsDivider()
            SettingsRow(
                icon = FeatherIcons.Package,
                title = stringResource(R.string.appearance_pack_title),
                subtitle = if (themePackCount > 0)
                    pluralStringResource(R.plurals.appearance_pack_active_count, themePackCount, themePackCount)
                else stringResource(R.string.appearance_pack_entry_desc),
                onClick = onOpenThemePacks
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.appearance_monet),
                subtitle = stringResource(
                    if (dynamicColorSupported) R.string.appearance_monet_desc
                    else R.string.theme_dynamic_color_unsupported
                ),
                enabled = dynamicColorSupported,
                trailing = {
                    AppSwitch(
                        checked = dynamicColorEnabled && dynamicColorSupported,
                        onCheckedChange = viewModel::setDynamicColorEnabled,
                        enabled = dynamicColorSupported
                    )
                }
            )
            SettingsDivider()
            Column(modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)) {
                OptionLabel(stringResource(R.string.appearance_preset))
                ChipRow(
                    options = AppThemePreset.ALL_PRESETS.map { it to stringResource(it.nameRes) },
                    selected = AppThemePreset.findById(themePresetId).takeUnless {
                        dynamicColorActive || ThemePackSlot.APP in appearance.selection.packs
                    },
                    enabled = !dynamicColorActive,
                    onSelect = { viewModel.setThemePreset(it.id) }
                )
            }
        }

        SettingsGroupHeader(text = stringResource(R.string.appearance_group_style))
        SettingsGroup {
            Column(modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)) {
                OptionLabel(stringResource(R.string.appearance_palette_style))
                ChipRow(
                    options = PaletteStyle.entries.map { it to stringResource(it.labelRes) },
                    selected = paletteStyle, onSelect = viewModel::setPaletteStyle
                )
            }
            SettingsDivider()
            Column(modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)) {
                OptionLabel(stringResource(R.string.appearance_accent_color))
                AccentRow(selected = accentColor, onSelect = viewModel::setAccentColor)
            }
            SettingsDivider()
            Column(modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)) {
                OptionLabel(stringResource(R.string.appearance_ui_style))
                ChipRow(
                    options = UiStyle.entries.map { it to stringResource(it.labelRes) },
                    selected = uiStyle, onSelect = viewModel::setUiStyle
                )
            }
            SettingsDivider()
            Column(modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.appearance_interface_scale),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${scalePercent.toInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Slider(
                    value = scalePercent,
                    onValueChange = { value ->
                        val stepped = (value / 5f).toInt() * 5f
                        scalePercent = stepped.coerceIn(85f, 115f)
                        viewModel.setInterfaceScale(scalePercent / 100f)
                    },
                    valueRange = 85f..115f
                )
                Text(
                    text = stringResource(R.string.appearance_interface_scale_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        SettingsGroupHeader(text = stringResource(R.string.appearance_group_effects))
        SettingsGroup {
            SettingsRow(
                title = stringResource(R.string.appearance_swipe_back),
                subtitle = stringResource(R.string.appearance_swipe_back_desc),
                trailing = { AppSwitch(checked = swipeBackEnabled, onCheckedChange = viewModel::setSwipeBackEnabled) }
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.appearance_predictive_back),
                subtitle = stringResource(R.string.appearance_predictive_back_desc),
                enabled = swipeBackEnabled,
                trailing = {
                    AppSwitch(
                        checked = predictiveBackEnabled && swipeBackEnabled,
                        onCheckedChange = viewModel::setPredictiveBackEnabled,
                        enabled = swipeBackEnabled
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.appearance_pure_black),
                subtitle = stringResource(
                    if (effectiveDark) R.string.appearance_pure_black_desc
                    else R.string.appearance_pure_black_dark_only
                ),
                enabled = effectiveDark,
                trailing = {
                    AppSwitch(
                        checked = pureBlack && effectiveDark,
                        onCheckedChange = viewModel::setPureBlack,
                        enabled = effectiveDark
                    )
                }
            )
        }
    }
}

@Composable
private fun OptionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = Spacing.xs)
    )
}

@Composable
private fun <T> ChipRow(
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T) -> Unit,
    enabled: Boolean = true
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), contentPadding = PaddingValues(vertical = 2.dp)) {
        items(options) { (value, label) ->
            FilterChip(
                selected = value == selected,
                onClick = { if (enabled) onSelect(value) },
                enabled = enabled,
                label = { Text(label) },
                leadingIcon = if (value == selected) {
                    { Icon(FeatherIcons.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null
            )
        }
    }
}

@Composable
private fun AccentRow(selected: AccentColor, onSelect: (AccentColor) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.md), contentPadding = PaddingValues(vertical = 4.dp)) {
        items(AccentColor.entries) { accent ->
            val isSelected = accent == selected
            val swatch = accent.color ?: MaterialTheme.colorScheme.primary
            Box(
                modifier = Modifier.size(34.dp).clip(CircleShape).background(swatch).border(
                    width = if (isSelected) 3.dp else 1.dp,
                    color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                    shape = CircleShape
                ).clickable { onSelect(accent) },
                contentAlignment = Alignment.Center
            ) {
                if (accent.color == null) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onPrimary))
                }
                if (isSelected) Icon(FeatherIcons.Check, contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
            }
        }
    }
}
