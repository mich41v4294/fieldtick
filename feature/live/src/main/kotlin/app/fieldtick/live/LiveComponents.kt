package app.fieldtick.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Battery1Bar
import androidx.compose.material.icons.rounded.Battery3Bar
import androidx.compose.material.icons.rounded.Battery5Bar
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.automirrored.rounded.BatteryUnknown
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.LocationDisabled
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.GpsNotFixed
import androidx.compose.material.icons.rounded.GpsOff
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material.icons.rounded.WatchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.HeroValue
import app.fieldtick.model.LinkState
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtDialogConfirmButton

/** Card used throughout the Live screen: tonal in normal mode, outlined ink-on-paper in sunlight. */
@Composable
internal fun LiveCard(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalLiveTokens.current
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = if (tokens.sunlight) MaterialTheme.colorScheme.surface else color,
        border = if (tokens.sunlight) BorderStroke(tokens.outline, MaterialTheme.colorScheme.onSurface) else null,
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
    // The pill and the icon cluster share one line only when the whole pill fits next to them; otherwise the cluster wraps
    // below it, so the pill is never ellipsised to "Recon…ing". A device name is the exception: it already loses its middle
    // gracefully ("RC-110-…001"), so up to font scale 1.3 it keeps one line and the Live hero does not move down.
    // Natural width: 18 dp icon + paddings + the text + a transport badge allowance.
    val measurer = rememberTextMeasurer()
    val textStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val label = linkLabel(state.link)
    val density = LocalDensity.current
    val nameFitsOnOneLine = state.link.state == LinkState.CONNECTED && state.link.deviceName != null && density.fontScale <= 1.3f
    val pillNatural = remember(label, textStyle, density) {
        measurer.measure(label, textStyle, maxLines = 1, softWrap = false).size.width + with(density) { (18 + 20 + 8 + 44).dp.roundToPx() }
    }
    Layout(
        content = {
            LinkPill(state.link, onOpenStatus)
            Row(verticalAlignment = Alignment.CenterVertically) { StatusIcons(state, onChip, actions) }
        },
        modifier = modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val gap = 4.dp.roundToPx()
        val icons = measurables[1].measure(Constraints())
        // Unbounded (e.g. inside a horizontal scroll): lay the row out at its natural width.
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else pillNatural + gap + icons.width
        val natural = pillNatural.coerceAtMost(width)
        // Room for the pill beside the icons; never negative (a narrow pane, e.g. a half-folded tabletop foldable).
        val besideIcons = (width - icons.width - gap).coerceAtLeast(0)
        val minPill = 48.dp.roundToPx()
        val sameLine = besideIcons >= minPill && (nameFitsOnOneLine || besideIcons >= natural)
        val pill = measurables[0].measure(Constraints(maxWidth = if (sameLine) besideIcons else width))
        if (sameLine) {
            val h = maxOf(pill.height, icons.height)
            layout(width, h) {
                pill.placeRelative(0, (h - pill.height) / 2)
                icons.placeRelative(width - icons.width, (h - icons.height) / 2)
            }
        } else {
            layout(width, pill.height + gap + icons.height) {
                pill.placeRelative(0, 0)
                icons.placeRelative(0, pill.height + gap)
            }
        }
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
            StatusChip(
                icon = batteryIcon(d),
                text = d.batteryPct?.let { "$it%" },
                description = d.batteryPct?.let { stringResource(R.string.live_status_battery, it) }
                    ?: stringResource(R.string.live_status_battery_unknown),
                tint = if (d.batteryLow) MaterialTheme.colorScheme.error else null,
            )
            d.temperatureC?.let {
                val t = it.roundToInt().toString()
                StatusChip(Icons.Rounded.Thermostat, "$t°", stringResource(R.string.live_status_temp, t))
            }
        }
        val gps = state.gps
        if (gps.fromDetector) {
            val m = gps.accuracyM?.roundToInt() ?: 0
            StatusChip(Icons.Rounded.GpsFixed, stringResource(R.string.live_status_gps_detector_short), stringResource(R.string.live_status_gps_detector, m))
        } else when (gps.status) {
            GpsStatus.FIX -> StatusChip(
                Icons.Rounded.GpsFixed,
                gps.accuracyM?.let { "${it.roundToInt()} m" },
                (gps.accuracyM?.roundToInt() ?: 0).let { pluralStringResource(R.plurals.live_status_gps_fix, it, it) },
            )
            GpsStatus.SEARCHING -> StatusChip(
                Icons.Rounded.GpsNotFixed, null, stringResource(R.string.live_status_gps_searching),
                onTap = { onChip(StatusChipKind.GPS) }, onClickLabel = stringResource(R.string.live_status_open_gps),
            )
            GpsStatus.OFF -> StatusChip(
                Icons.Rounded.GpsOff, null, stringResource(R.string.live_status_gps_off), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                onTap = { onChip(StatusChipKind.GPS) }, onClickLabel = stringResource(R.string.live_status_open_gps),
            )
        }
        val watchClick = { onChip(StatusChipKind.WATCH) }
        val watchLabel = stringResource(R.string.live_status_open_watch)
        when (state.watch) {
            WatchLinkUi.CONNECTED -> StatusChip(Icons.Rounded.Watch, null, stringResource(R.string.live_status_watch_on), onTap = watchClick, onClickLabel = watchLabel)
            WatchLinkUi.NOT_CONNECTED -> StatusChip(Icons.Rounded.WatchOff, null, stringResource(R.string.live_status_watch_off), tint = MaterialTheme.colorScheme.onSurfaceVariant, onTap = watchClick, onClickLabel = watchLabel)
            WatchLinkUi.NONE -> StatusChip(Icons.Rounded.WatchOff, null, stringResource(R.string.live_status_watch_none), tint = MaterialTheme.colorScheme.onSurfaceVariant, onTap = watchClick, onClickLabel = watchLabel)
            WatchLinkUi.PROBLEM -> StatusChip(Icons.Rounded.WatchOff, null, stringResource(R.string.live_status_watch_problem), tint = MaterialTheme.colorScheme.error, onTap = watchClick, onClickLabel = watchLabel)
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
            StatusChip(
                if (on) Icons.Rounded.MyLocation else Icons.Rounded.LocationDisabled, null,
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

@Composable
internal fun StatusChip(
    icon: ImageVector,
    text: String?,
    description: String,
    tint: Color? = null,
    /** Tapping opens the settings page behind the chip (a 48 dp target); null = an information-only chip. */
    onTap: (() -> Unit)? = null,
    onClickLabel: String? = null,
    /** Optional long press (a second, less common action); needs [onTap]. */
    onLongTap: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
) {
    val color = tint ?: MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .then(
                if (onTap != null) Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(CircleShape).combinedClickable(onClickLabel = onClickLabel, role = Role.Button, onLongClickLabel = onLongClickLabel, onLongClick = onLongTap, onClick = onTap)
                else Modifier.heightIn(min = 36.dp),
            )
            .clearAndSetSemantics {
                contentDescription = description
                if (onTap != null) {
                    role = Role.Button
                    onClick(label = onClickLabel) { onTap(); true }
                    if (onLongTap != null) onLongClick(label = onLongClickLabel) { onLongTap(); true }
                }
            }
            .padding(horizontal = if (onTap != null) 8.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = color)
        if (text != null) {
            Text(
                text,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = color,
                maxLines = 1,
            )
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
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val perRow = if (maxWidth / fontScale < 330.dp || (LocalLiveTokens.current.sunlight && maxWidth < 400.dp)) 2 else 4
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = perRow,
        ) {
            tiles.forEach { MetricTile(it, Modifier.weight(1f), labelLines = if (perRow == 4) 2 else 1) }
        }
    }
}

private fun ratioLevel(ratio: Double, ladder: List<Threshold>): AlarmLevel? =
    LiveVisuals.levelFor(ratio, ladder).takeIf { it != AlarmLevel.NONE }

private data class Tile(val value: String, val label: String, val level: AlarmLevel?, /** One-line plain-language explanation (opens from the tile); null = nothing to explain. */ val info: String? = null)

@Composable
private fun MetricTile(tile: Tile, modifier: Modifier, labelLines: Int = 1) {
    val tokens = LocalLiveTokens.current
    val palette = tile.level?.let { levelPalette(it) }
    var infoOpen by remember { mutableStateOf(false) }
    val explain = stringResource(R.string.live_tile_explain)
    Surface(
        modifier = modifier
            .then(if (tile.info != null) Modifier.clip(MaterialTheme.shapes.large).clickable(onClickLabel = explain, role = Role.Button) { infoOpen = true } else Modifier)
            .semantics(mergeDescendants = true) {},
        shape = MaterialTheme.shapes.large,
        color = when {
            tokens.sunlight -> MaterialTheme.colorScheme.surface
            palette != null -> palette.soft
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = if (tokens.sunlight) BorderStroke(tokens.outline, palette?.strong ?: MaterialTheme.colorScheme.onSurface) else null,
    ) {
        Box {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
            // Long values step down a type size instead of being cut ("12 345" must never read "12 34").
            val style = when {
                tile.value.length <= 5 -> MaterialTheme.typography.titleLarge
                tile.value.length == 6 -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.titleSmall
            }
            Text(
                tile.value,
                style = style.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                color = palette?.onSoft ?: MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                tile.label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // Plain-language labels wrap to two lines instead of being cut; minLines keeps every chip in a row the same height.
                minLines = labelLines,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // The "explain" affordance sits in the corner, so it never takes width from the label.
        if (tile.info != null) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopEnd) {
                Icon(Icons.Rounded.Info, null, Modifier.padding(6.dp).size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        }
    }
    if (infoOpen && tile.info != null) {
        AlertDialog(
            onDismissRequest = { infoOpen = false },
            title = { Text(tile.label) },
            text = { Text(tile.info) },
            confirmButton = { FtDialogConfirmButton(onClick = { infoOpen = false }) { Text(stringResource(R.string.live_info_close)) } },
        )
    }
}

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
                Button(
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
