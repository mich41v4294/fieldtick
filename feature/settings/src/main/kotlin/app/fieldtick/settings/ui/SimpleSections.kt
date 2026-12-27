@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BackHand
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.designsystem.ftCpsCompareNote
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import app.fieldtick.model.MapConfig
import app.fieldtick.model.MapStyle
import app.fieldtick.model.SharingConfig
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.components.ChoiceRow
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.SliderRow
import app.fieldtick.settings.QuickTile
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.TextInputDialog
import app.fieldtick.settings.components.ValueRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.settings.logic.Fmt
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------------------------
// Display
// ---------------------------------------------------------------------------------------------

@Composable
fun DisplaySettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val settings = state.settings
    val d = settings.display
    val locale = currentLocale()
    val set: (DisplayConfig) -> Unit = { actions.onSettingsChange(settings.copy(display = it)) }

    SettingsScaffold(title = stringResource(R.string.display_title), onBack = actions::onBack, modifier = modifier) {
        group("reading", header = { stringResource(R.string.display_reading_header) }, footer = {
            val sample = 0.25
            stringResource(
                R.string.display_unit_example,
                Fmt.doseRate(sample, DoseRateUnit.MICRO_SV_H, locale),
                Fmt.doseRate(sample, DoseRateUnit.NANO_SV_H, locale),
                Fmt.doseRate(sample, DoseRateUnit.MICRO_R_H, locale),
            )
        }) {
            row {
                ChoiceRow(
                    it, stringResource(R.string.display_hero),
                    options = HeroValue.entries, selected = d.hero, onSelect = { v -> set(d.copy(hero = v)) },
                    label = { v -> stringResource(if (v == HeroValue.DOSE_RATE) R.string.display_hero_dose else R.string.display_hero_cps) },
                    summary = if (d.hero == HeroValue.CPS) ftCpsCompareNote() else stringResource(R.string.display_hero_summary),
                )
            }
            row {
                ChoiceRow(
                    it, stringResource(R.string.display_unit),
                    options = DoseRateUnit.entries, selected = d.doseRateUnit, onSelect = { v -> set(d.copy(doseRateUnit = v)) },
                    label = { v -> v.label },
                )
            }
        }
        group("outdoor", header = { stringResource(R.string.display_outdoor_header) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.display_sunlight), d.sunlightMode, { v -> set(d.copy(sunlightMode = v)) },
                    summary = stringResource(R.string.display_sunlight_summary), leading = { RowIcon(Icons.Outlined.LightMode) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.display_glove), d.gloveMode, { v -> set(d.copy(gloveMode = v)) },
                    summary = stringResource(R.string.display_glove_summary), leading = { RowIcon(Icons.Outlined.BackHand) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.display_keep_on), d.keepScreenOn, { v -> set(d.copy(keepScreenOn = v)) },
                    summary = stringResource(R.string.display_keep_on_summary), leading = { RowIcon(Icons.Outlined.ScreenLockPortrait) },
                )
            }
        }
        group("appearance", header = { stringResource(R.string.display_appearance_header) }) {
            row {
                ChoiceRow(
                    it, stringResource(R.string.display_appearance),
                    options = AppearanceMode.entries, selected = d.appearance,
                    onSelect = { v -> set(d.copy(appearance = v)) },
                    label = { v ->
                        stringResource(
                            when (v) {
                                AppearanceMode.AUTO -> R.string.display_appearance_auto
                                AppearanceMode.LIGHT -> R.string.display_appearance_light
                                AppearanceMode.DARK -> R.string.display_appearance_dark
                            },
                        )
                    },
                    summary = stringResource(R.string.display_appearance_summary),
                    leading = { RowIcon(Icons.Outlined.BrightnessAuto) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.display_dynamic), d.dynamicColor, { v -> set(d.copy(dynamicColor = v)) },
                    summary = stringResource(R.string.display_dynamic_summary), leading = { RowIcon(Icons.Outlined.Palette) },
                    enabled = !d.sunlightMode,
                )
            }
            row {
                ContentRow(it, leading = { RowIcon(Icons.Outlined.Contrast) }, supporting = {
                    Column {
                        Text(stringResource(R.string.display_levels_summary))
                        Spacer(Modifier.size(8.dp))
                        LevelLegend()
                    }
                }) { Text(stringResource(R.string.display_levels)) }
            }
        }
        group("quick", header = { stringResource(R.string.quick_header) }) {
            row {
                NavRow(
                    it, stringResource(R.string.quick_widget),
                    onClick = actions::onAddHomeWidget,
                    summary = stringResource(R.string.quick_widget_summary),
                    leading = { RowIcon(Icons.Outlined.Widgets) },
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.quick_tile_survey),
                    onClick = { actions.onAddQuickTile(QuickTile.SURVEY) },
                    summary = stringResource(R.string.quick_tile_survey_summary),
                    leading = { RowIcon(Icons.Outlined.PlayCircle) },
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.quick_tile_find),
                    onClick = { actions.onAddQuickTile(QuickTile.MARK_FIND) },
                    summary = stringResource(R.string.quick_tile_find_summary),
                    leading = { RowIcon(Icons.Outlined.Flag) },
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.quick_tile_car),
                    onClick = { actions.onAddQuickTile(QuickTile.CAR_MODE) },
                    summary = stringResource(R.string.quick_tile_car_summary),
                    leading = { RowIcon(Icons.Outlined.DirectionsCar) },
                )
            }
        }
    }
}

/** Fixed level colours, each paired with its shape (never colour alone). */
@Composable
internal fun LevelLegend() {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            AlarmLevel.NONE to MaterialShapes.Circle,
            AlarmLevel.NOTICE to MaterialShapes.Cookie4Sided,
            AlarmLevel.WARNING to MaterialShapes.Cookie9Sided,
            AlarmLevel.DANGER to MaterialShapes.SoftBurst,
            AlarmLevel.CONNECTION_LOST to MaterialShapes.Ghostish,
        ).forEach { (level, shape) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = shape.toShape(), color = LevelColors.of(level), modifier = Modifier.size(18.dp)) {}
                Spacer(Modifier.size(6.dp))
                Text(levelLabel(level), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
internal fun levelLabel(level: AlarmLevel): String = stringResource(
    when (level) {
        AlarmLevel.NONE -> R.string.level_none
        AlarmLevel.NOTICE -> R.string.alarms_level_notice
        AlarmLevel.WARNING -> R.string.alarms_level_warning
        AlarmLevel.DANGER -> R.string.alarms_level_danger
        AlarmLevel.CONNECTION_LOST -> R.string.level_connection_lost
    },
)

// ---------------------------------------------------------------------------------------------
// Map
// ---------------------------------------------------------------------------------------------

@Composable
fun MapSettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val settings = state.settings
    val m = settings.map
    val locale = currentLocale()
    val set: (MapConfig) -> Unit = { actions.onSettingsChange(settings.copy(map = it)) }

    SettingsScaffold(title = stringResource(R.string.map_title), onBack = actions::onBack, modifier = modifier) {
        group("style") {
            row {
                ChoiceRow(
                    it, stringResource(R.string.map_style),
                    options = listOf(MapStyle.TOPO, MapStyle.OSM_STANDARD, MapStyle.SATELLITE), selected = m.style,
                    onSelect = { v -> set(m.copy(style = v)) },
                    label = { v ->
                        stringResource(
                            when (v) {
                                MapStyle.TOPO -> R.string.map_style_topo
                                MapStyle.OSM_STANDARD -> R.string.map_style_standard
                                MapStyle.SATELLITE -> R.string.map_style_satellite
                            },
                        )
                    },
                    summary = stringResource(if (m.style == MapStyle.SATELLITE) R.string.map_style_satellite_summary else R.string.map_style_summary),
                    leading = { RowIcon(Icons.Outlined.Layers) },
                )
            }
            row {
                SliderRow(
                    it, stringResource(R.string.map_heat_cell),
                    value = m.heatCellMeters.toFloat(), valueRange = 2f..10f, steps = 7,
                    onValueChangeFinished = { v -> set(m.copy(heatCellMeters = v.roundToInt())) },
                    valueLabel = { v -> Fmt.distance(v.roundToInt(), locale) },
                    summary = stringResource(R.string.map_heat_cell_summary),
                    leading = { RowIcon(Icons.Outlined.GridOn) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.map_record_track), m.recordTrack, { v -> set(m.copy(recordTrack = v)) },
                    summary = stringResource(R.string.map_record_track_summary), leading = { RowIcon(Icons.Outlined.Route) },
                )
            }
        }
        group("offline", header = { stringResource(R.string.map_offline_header) }) {
            row {
                val off = state.offlineMaps
                NavRow(
                    it, stringResource(R.string.map_offline),
                    onClick = actions::onOpenOfflineMaps,
                    summary = if (off == null || off.regions == 0) stringResource(R.string.map_offline_none)
                    else androidx.compose.ui.res.pluralStringResource(R.plurals.map_offline_regions, off.regions, off.regions, Fmt.bytes(off.totalBytes, locale)),
                    leading = { RowIcon(Icons.Outlined.CloudDownload) },
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Sharing
// ---------------------------------------------------------------------------------------------

internal val BlurChoices = SharingConfig.BLUR_CHOICES

@Composable
fun SharingSettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val settings = state.settings
    val s = settings.sharing
    val locale = currentLocale()
    val set: (SharingConfig) -> Unit = { actions.onSettingsChange(settings.copy(sharing = it)) }
    var editName by rememberSaveable { mutableStateOf(false) }

    SettingsScaffold(title = stringResource(R.string.sharing_title), onBack = actions::onBack, modifier = modifier) {
        block("rules", topPadding = false) {
            NoticeCard(
                kind = NoticeKind.INFO,
                title = stringResource(R.string.sharing_rules_title),
                body = stringResource(R.string.sharing_rules_body),
                icon = Icons.Outlined.PrivacyTip,
            )
        }
        group("privacy", header = { stringResource(R.string.sharing_privacy_header) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.sharing_private_default), s.privateByDefault, { v -> set(s.copy(privateByDefault = v)) },
                    summary = stringResource(R.string.sharing_private_default_summary), leading = { RowIcon(Icons.Outlined.Visibility) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.sharing_private_finds_mqtt), s.sharePrivateFindsViaMqtt,
                    { v -> set(s.copy(sharePrivateFindsViaMqtt = v)) },
                    summary = stringResource(R.string.sharing_private_finds_mqtt_summary),
                    leading = { RowIcon(Icons.Outlined.PrivacyTip) },
                )
            }
            row {
                ChoiceRow(
                    it, stringResource(R.string.sharing_blur),
                    options = BlurChoices,
                    selected = BlurChoices.minBy { c -> kotlin.math.abs(c - s.blurMeters) },
                    onSelect = { v -> set(s.copy(blurMeters = v)) },
                    label = { v -> if (v == 0) stringResource(R.string.sharing_blur_exact) else Fmt.distance(v, locale) },
                    summary = stringResource(R.string.sharing_blur_summary),
                )
            }
        }
        group("identity", header = { stringResource(R.string.sharing_identity_header) }) {
            row {
                ValueRow(
                    it, stringResource(R.string.sharing_observer),
                    value = s.observerName.ifBlank { stringResource(R.string.sharing_observer_none) },
                    onClick = { editName = true },
                    summary = stringResource(R.string.sharing_observer_summary),
                    leading = { RowIcon(Icons.Outlined.Person) },
                )
            }
        }
    }
    if (editName) {
        TextInputDialog(
            title = stringResource(R.string.sharing_observer),
            initial = s.observerName,
            supporting = stringResource(R.string.sharing_observer_summary),
            placeholder = stringResource(R.string.sharing_observer_placeholder),
            onConfirm = { v -> set(s.copy(observerName = v)) },
            onDismiss = { editName = false },
        )
    }
}
