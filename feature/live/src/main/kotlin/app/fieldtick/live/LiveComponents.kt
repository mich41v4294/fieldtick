package app.fieldtick.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BatteryUnknown
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Battery1Bar
import androidx.compose.material.icons.rounded.Battery3Bar
import androidx.compose.material.icons.rounded.Battery5Bar
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.GpsNotFixed
import androidx.compose.material.icons.rounded.GpsOff
import androidx.compose.material.icons.rounded.LocationDisabled
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material.icons.rounded.WatchOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtCard
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtStatusGlyph
import app.fieldtick.designsystem.FtToneColors
import app.fieldtick.designsystem.FtValueTile
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.HeroValue
import app.fieldtick.model.LinkState
import kotlin.math.roundToInt

/** Card used throughout the Live screen: tonal in normal mode, outlined ink-on-paper in sunlight. */
@Composable
internal fun LiveCard(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalLiveTokens.current
    FtCard(
        modifier = modifier,
        color = if (tokens.sunlight) MaterialTheme.colorScheme.surface else color,
    ) {
        Column(content = content)
    }
}

// ------------------------------------------------------------------------------------------
// Status row
// ------------------------------------------------------------------------------------------

/** Compact, glanceable status: link pill, detector battery/temp, GPS, watch, audio. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StatusRow(
    state: LiveUiState,
    modifier: Modifier = Modifier,
    onOpenStatus: () -> Unit = {},
    onChip: (StatusChipKind) -> Unit = {},
    actions: LiveActions? = null,
) {
    // The detector pill keeps its natural width (it ellipsizes only when it alone is wider than the row); the status icons
    // flow after it and wrap to a second line when there is no room, so the name never collapses to "R…4".
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        LinkPill(state.link, onOpenStatus)
        StatusIcons(state, onChip, actions)
    }
}

/** Detector battery icon: charging, unknown, low, or a bar count from the level (status row and picture-in-picture). */
internal fun batteryIcon(d: DetectorUiState): ImageVector = when {
    d.charging -> Icons.Rounded.BatteryChargingFull
    d.batteryPct == null -> Icons.AutoMirrored.Rounded.BatteryUnknown
    d.batteryLow -> Icons.Rounded.BatteryAlert
    d.batteryPct >= 90 -> Icons.Rounded.BatteryFull
    d.batteryPct >= 50 -> Icons.Rounded.Battery5Bar
    d.batteryPct >= 25 -> Icons.Rounded.Battery3Bar
    else -> Icons.Rounded.Battery1Bar
}

@Composable
private fun StatusIcons(state: LiveUiState, onChip: (StatusChipKind) -> Unit, actions: LiveActions? = null) {
        val d = state.detector
        if (state.link.state == LinkState.CONNECTED || d.batteryPct != null) {
            FtStatusGlyph(
                icon = batteryIcon(d),
                description = d.batteryPct?.let { stringResource(R.string.live_status_battery, it) }
                    ?: stringResource(R.string.live_status_battery_unknown),
                text = d.batteryPct?.let { "$it%" },
                tint = if (d.batteryLow) MaterialTheme.colorScheme.error else null,
            )
            d.temperatureC?.let {
                val t = it.roundToInt().toString()
                FtStatusGlyph(Icons.Rounded.Thermostat, stringResource(R.string.live_status_temp, t), text = "$t°")
            }
        }
        val gps = state.gps
        if (gps.fromDetector) {
            val m = gps.accuracyM?.roundToInt() ?: 0
            FtStatusGlyph(Icons.Rounded.GpsFixed, stringResource(R.string.live_status_gps_detector, m), text = stringResource(R.string.live_status_gps_detector_short))
        } else when (gps.status) {
            GpsStatus.FIX -> FtStatusGlyph(
                Icons.Rounded.GpsFixed,
                (gps.accuracyM?.roundToInt() ?: 0).let { pluralStringResource(R.plurals.live_status_gps_fix, it, it) },
                text = gps.accuracyM?.let { "${it.roundToInt()} m" },
            )
            GpsStatus.SEARCHING -> FtStatusGlyph(
                Icons.Rounded.GpsNotFixed,
                stringResource(R.string.live_status_gps_searching),
                onTap = { onChip(StatusChipKind.GPS) }, onClickLabel = stringResource(R.string.live_status_open_gps),
            )
            GpsStatus.OFF -> FtStatusGlyph(
                Icons.Rounded.GpsOff,
                stringResource(R.string.live_status_gps_off), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                onTap = { onChip(StatusChipKind.GPS) }, onClickLabel = stringResource(R.string.live_status_open_gps),
            )
        }
        val watchClick = { onChip(StatusChipKind.WATCH) }
        val watchLabel = stringResource(R.string.live_status_open_watch)
        when (state.watch) {
            WatchLinkUi.CONNECTED -> FtStatusGlyph(Icons.Rounded.Watch, stringResource(R.string.live_status_watch_on), onTap = watchClick, onClickLabel = watchLabel)
            WatchLinkUi.NOT_CONNECTED -> FtStatusGlyph(Icons.Rounded.WatchOff, stringResource(R.string.live_status_watch_off), tint = MaterialTheme.colorScheme.onSurfaceVariant, onTap = watchClick, onClickLabel = watchLabel)
            WatchLinkUi.NONE -> FtStatusGlyph(Icons.Rounded.WatchOff, stringResource(R.string.live_status_watch_none), tint = MaterialTheme.colorScheme.onSurfaceVariant, onTap = watchClick, onClickLabel = watchLabel)
            WatchLinkUi.PROBLEM -> FtStatusGlyph(Icons.Rounded.WatchOff, stringResource(R.string.live_status_watch_problem), tint = MaterialTheme.colorScheme.error, onTap = watchClick, onClickLabel = watchLabel)
        }
        // The sound chip is the quick sound-profile picker (tap) and the plain mute switch (long press); see SoundProfilePicker.kt.
        SoundProfileChip(
            audio = state.audio,
            onSelect = { actions?.onSelectSoundProfile?.invoke(it) },
            onToggleMute = { actions?.onToggleMute?.invoke() },
            onOpenSettings = { onChip(StatusChipKind.SOUND) },
        )
        // The peak locator's quick switch: tap toggles it (same preference as Settings), long press estimates now.
        if (actions != null && state.surveying && state.peak.available) {
            val on = state.peak.enabled
            FtStatusGlyph(
                if (on) Icons.Rounded.MyLocation else Icons.Rounded.LocationDisabled,
                stringResource(if (on) R.string.live_peak_chip_on else R.string.live_peak_chip_off),
                tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                onTap = { actions.onPeakEnabledChange(!on) },
                onClickLabel = stringResource(if (on) R.string.live_peak_chip_on_click else R.string.live_peak_chip_off_click),
                onLongTap = if (on) actions.onPeakLocate else null,
                onLongClickLabel = stringResource(R.string.live_peak_chip_long_click),
            )
        }
}

@Composable
private fun linkLabel(link: LinkUiState): String = when (link.state) {
    LinkState.CONNECTED -> link.deviceName ?: stringResource(R.string.live_status_connected)
    LinkState.SCANNING -> stringResource(R.string.live_link_scanning)
    LinkState.CONNECTING -> stringResource(R.string.live_link_connecting)
    LinkState.RECONNECTING -> stringResource(R.string.live_link_reconnecting)
    LinkState.NO_DATA -> stringResource(R.string.live_link_no_data)
    LinkState.DISCONNECTED -> stringResource(R.string.live_link_disconnected)
}

@Composable
private fun LinkPill(link: LinkUiState, onOpenStatus: () -> Unit) {
    val fullName = link.deviceName ?: stringResource(R.string.live_status_connected)
    val (icon, label, tone) = when (link.state) {
        LinkState.CONNECTED -> Triple(Icons.Rounded.Sensors, fullName, AlarmLevel.NONE)
        LinkState.SCANNING -> Triple(Icons.AutoMirrored.Rounded.BluetoothSearching, stringResource(R.string.live_link_scanning), null)
        LinkState.CONNECTING -> Triple(Icons.AutoMirrored.Rounded.BluetoothSearching, stringResource(R.string.live_link_connecting), null)
        LinkState.RECONNECTING -> Triple(Icons.AutoMirrored.Rounded.BluetoothSearching, stringResource(R.string.live_link_reconnecting), AlarmLevel.CONNECTION_LOST)
        LinkState.NO_DATA -> Triple(Icons.Rounded.SensorsOff, stringResource(R.string.live_link_no_data), AlarmLevel.CONNECTION_LOST)
        LinkState.DISCONNECTED -> Triple(Icons.Rounded.SensorsOff, stringResource(R.string.live_link_disconnected), null)
    }
    val palette = tone?.let { levelPalette(it) }
    val loud = tone == AlarmLevel.CONNECTION_LOST
    val desc = buildString {
        append(stringResource(R.string.live_status_link, label))
        link.transport?.let { append(", "); append(it.badge) }
    }
    val textStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val tokens = LocalLiveTokens.current
    Surface(
        shape = CircleShape,
        color = when {
            palette == null -> MaterialTheme.colorScheme.surfaceContainerHighest
            loud -> palette.strong
            else -> palette.soft
        },
        contentColor = when {
            palette == null -> MaterialTheme.colorScheme.onSurface
            loud -> palette.onStrong
            else -> palette.onSoft
        },
        border = if (LocalLiveTokens.current.sunlight) BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface) else null,
        modifier = Modifier
            .clearAndSetSemantics { contentDescription = desc }
            .clickable(onClick = onOpenStatus)
            .semantics { role = Role.Button },
    ) {
        Row(
            // Symmetric padding with the gaps inside the text slot: when the status chips squeeze the pill down to its icon the
            // icon sits in the middle of the pill instead of off to one side.
            Modifier.padding(horizontal = 10.dp).heightIn(min = if (tokens.glove) tokens.touch else 36.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(icon, null, Modifier.size(18.dp))
            // One line always: when the name does not fit it loses its middle ("RC-110-…001"), never wraps. The full
            // name stays in the content description above.
            BoxWithConstraints(Modifier.weight(1f, fill = false).padding(start = 4.dp, end = 4.dp)) {
                val chosen = if (!constraints.hasBoundedWidth) label else LiveFormat.middleEllipsis(label) { candidate ->
                    measurer.measure(candidate, textStyle, maxLines = 1, softWrap = false).size.width <= constraints.maxWidth
                }
                Text(
                    chosen,
                    style = textStyle,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            link.transport?.takeIf { link.state != LinkState.DISCONNECTED }?.let { t ->
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = if (LocalLiveTokens.current.sunlight) 1f else 0.72f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = if (LocalLiveTokens.current.sunlight) BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface) else null,
                ) {
                    Text(
                        t.badge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------
// Metric tiles (× background, σ, other unit, session dose)
// ------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MetricTiles(state: LiveUiState, modifier: Modifier = Modifier) {
    // Only a fresh reading fills the tiles; stale or lost data shows dashes.
    val live = state.reading?.takeIf { LiveVisuals.heroMode(state) == LiveVisuals.HeroMode.VALUE }
    val dash = "–"
    val cpsHero = state.display.hero == HeroValue.CPS
    val bgSet = state.background.phase == BackgroundPhase.SET
    // × background and σ only mean something against a captured background.
    val ratio = live?.ratio?.takeIf { bgSet }
    val sigma = live?.sigma?.takeIf { bgSet }
    val tiles = listOf(
        Tile(
            value = ratio?.let { LiveFormat.ratio(it) } ?: dash,
            label = stringResource(if (bgSet) R.string.live_tile_background else R.string.live_tile_no_bg),
            level = ratio?.let { ratioLevel(it, state.chart.ratioThresholds) },
            info = stringResource(R.string.live_tile_background_info),
        ),
        Tile(
            value = sigma?.let { LiveFormat.sigma(it) } ?: dash,
            label = stringResource(R.string.live_tile_sigma),
            level = if (live?.hotspot == true) AlarmLevel.NOTICE else null,
            info = stringResource(R.string.live_tile_sigma_info),
        ),
        Tile(
            value = live?.let { if (cpsHero) LiveFormat.doseRate(it.doseRateMicroSvH, state.display.doseRateUnit) else LiveFormat.cps(it.cps) } ?: dash,
            label = if (cpsHero) (live?.let { LiveFormat.doseRateUnit(it.doseRateMicroSvH, state.display.doseRateUnit) } ?: state.display.doseRateUnit.label) else stringResource(R.string.live_cps),
            level = null,
        ),
        Tile(
            value = state.sessionDoseMicroSv?.let { LiveFormat.dose(it) } ?: dash,
            label = stringResource(R.string.live_tile_session_dose, state.sessionDoseMicroSv?.let { LiveFormat.doseUnit(it) } ?: "\u03BCSv"),
            level = null,
        ),
    )
    // 4 across on normal widths; 2 × 2 when the text would get cramped (narrow or large font).
    val fontScale = LocalDensity.current.fontScale
    var infoTile by remember { mutableStateOf<Tile?>(null) }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val perRow = if (maxWidth / fontScale < 330.dp || (LocalLiveTokens.current.sunlight && maxWidth < 400.dp)) 2 else 4
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = perRow,
        ) {
            tiles.forEach { tile ->
                val palette = tile.level?.let { levelPalette(it) }
                FtValueTile(
                    value = tile.value,
                    label = tile.label,
                    modifier = Modifier.weight(1f),
                    tones = palette?.let { FtToneColors(it.soft, it.onSoft, it.strong) }
                        ?: FtToneColors(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurfaceVariant),
                    labelLines = if (perRow == 4) 2 else 1,
                    onInfo = if (tile.info != null) { { infoTile = tile } } else null,
                )
            }
        }
    }
    infoTile?.let { tile ->
        FtAlertDialog(
            onDismissRequest = { infoTile = null },
            title = { Text(tile.label) },
            text = { Text(tile.info.orEmpty()) },
            confirmButton = { FtDialogConfirmButton(onClick = { infoTile = null }) { Text(stringResource(R.string.live_info_close)) } },
        )
    }
}

private fun ratioLevel(ratio: Double, ladder: List<Threshold>): AlarmLevel? =
    LiveVisuals.levelFor(ratio, ladder).takeIf { it != AlarmLevel.NONE }

private data class Tile(val value: String, val label: String, val level: AlarmLevel?, /** One-line plain-language explanation (opens from the tile); null = nothing to explain. */ val info: String? = null)

// ------------------------------------------------------------------------------------------
// Alarm banner
// ------------------------------------------------------------------------------------------

/**
 * Loud, saturated banner for the most urgent active alarm with an Acknowledge button. Once
 * acknowledged it shrinks to a quiet one-liner that stays until the condition clears.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AlarmBanner(alarms: AlarmsUiState, onAcknowledge: () -> Unit, modifier: Modifier = Modifier) {
    val top = alarms.active.firstOrNull() ?: return
    val tokens = LocalLiveTokens.current
    val palette = levelPalette(top.level)
    val icon = when (top.level) {
        AlarmLevel.CONNECTION_LOST -> Icons.Rounded.SensorsOff
        AlarmLevel.DANGER, AlarmLevel.WARNING -> Icons.Rounded.Error
        else -> Icons.Rounded.Warning
    }
    val more = alarms.active.size - 1
    if (alarms.acknowledged) {
        Surface(
            modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            shape = CircleShape,
            color = palette.soft,
            contentColor = palette.onSoft,
            border = if (tokens.sunlight) BorderStroke(2.dp, palette.strong) else null,
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(icon, null, Modifier.size(18.dp))
                Text(
                    top.title + if (more > 0) "  " + stringResource(R.string.live_more_alarms, more) else "",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(stringResource(R.string.live_acknowledged), style = MaterialTheme.typography.labelMedium)
            }
        }
        return
    }
    val fontScale = LocalDensity.current.fontScale
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = palette.strong,
        contentColor = palette.onStrong,
    ) {
        BoxWithConstraints {
            // Side-by-side on roomy widths; the button drops below the text when space is tight.
            val stacked = maxWidth / fontScale < 380.dp
            val texts: @Composable (Modifier) -> Unit = { m ->
                // Assertive: an alarm interrupts. Alarm titles must be stable per alarm id
                // (no ticking counters), or the screen reader would re-announce every change.
                Column(
                    m.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Assertive
                        heading()
                    },
                ) {
                    Text(top.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    top.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    if (more > 0) {
                        Text(
                            stringResource(R.string.live_more_alarms, more),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
            val ack: @Composable (Modifier) -> Unit = { m ->
                FtPrimaryButton(
                    onClick = onAcknowledge,
                    colors = ButtonDefaults.buttonColors(containerColor = palette.onStrong, contentColor = palette.strong),
                    contentPadding = ButtonDefaults.contentPaddingFor(40.dp),
                    modifier = m.heightIn(min = tokens.touch),
                ) {
                    Text(stringResource(R.string.live_acknowledge), fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
            if (stacked) {
                Column(Modifier.padding(tokens.pad), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(icon, null, Modifier.size(28.dp))
                        texts(Modifier.weight(1f))
                    }
                    ack(Modifier.fillMaxWidth())
                }
            } else {
                Row(
                    Modifier.padding(start = tokens.pad, end = 12.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(icon, null, Modifier.size(32.dp))
                    texts(Modifier.weight(1f))
                    ack(Modifier)
                }
            }
        }
    }
}

@Composable
internal fun findsText(count: Int) = pluralStringResource(R.plurals.live_finds, count, count)
