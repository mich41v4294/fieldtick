package app.fieldtick.live

import app.fieldtick.designsystem.levelColor
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.model.AlarmLevel
import kotlin.math.ceil
import app.fieldtick.designsystem.FtTonalButton

// ------------------------------------------------------------------------------------------
// Background capture
// ------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BackgroundCaptureCard(bg: BackgroundUiState, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalLiveTokens.current
    val remaining = ceil(bg.captureDurationS * (1f - bg.progress)).toInt().coerceAtLeast(0)
    LiveCard(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier.padding(tokens.pad),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) {
                CircularWavyProgressIndicator(
                    progress = { bg.progress },
                    modifier = Modifier.size(76.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                Text(
                    stringResource(R.string.live_bg_remaining, remaining),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                )
            }
            Column(
                Modifier.weight(1f).semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    stringResource(R.string.live_bg_capturing),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Text(stringResource(R.string.live_bg_capturing_hint), style = MaterialTheme.typography.bodyMedium)
                bg.cps?.let {
                    Text(
                        stringResource(R.string.live_bg_avg, LiveFormat.cps(it)),
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(end = 8.dp, bottom = 8.dp), horizontalArrangement = Arrangement.End) {
            FtTonalButton(onClick = onCancel, modifier = Modifier.heightIn(min = tokens.touch)) {
                Text(stringResource(R.string.live_cancel))
            }
        }
    }
}

/** Gentle prompt when no background is set: ×bg and σ need one. */
@Composable
internal fun NoBackgroundCard(onSet: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalLiveTokens.current
    // From font scale 1.5 the text and the button no longer fit side by side (one letter per line at 2.0): stack.
    val stacked = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f
    LiveCard(modifier.fillMaxWidth()) {
        val text: @Composable (Modifier) -> Unit = { m ->
            Column(m) {
                Text(stringResource(R.string.live_bg_missing_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.live_bg_missing_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val button: @Composable () -> Unit = {
            FilledTonalButton(onClick = onSet, modifier = Modifier.heightIn(min = tokens.touch)) {
                Text(stringResource(R.string.live_set_background))
            }
        }
        if (stacked) {
            Column(Modifier.padding(tokens.pad), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Landscape, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
                    text(Modifier.weight(1f))
                }
                button()
            }
        } else {
            Row(
                Modifier.padding(tokens.pad),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Rounded.Landscape, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
                text(Modifier.weight(1f))
                button()
            }
        }
    }
}

/** The captured background came from unsteady readings (a hotspot in the window, changing ground). */
@Composable
internal fun BackgroundUnsteadyCard(onRecapture: () -> Unit, onKeep: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalLiveTokens.current
    LiveCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(tokens.pad), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.Landscape, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.tertiary)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.live_bg_unsteady_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.live_bg_unsteady_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FtTonalButton(onClick = onKeep, modifier = Modifier.heightIn(min = tokens.touch)) { Text(stringResource(R.string.live_bg_unsteady_keep)) }
                FilledTonalButton(onClick = onRecapture, modifier = Modifier.heightIn(min = tokens.touch)) {
                    Text(stringResource(R.string.live_bg_unsteady_recapture))
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------
// Alarm notifications blocked
// ------------------------------------------------------------------------------------------

/** Persistent warning: alarms can't reach the notification shade (or the watch through bridging). */
@Composable
internal fun NotificationsBlockedCard(onFix: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalLiveTokens.current
    val palette = levelPalette(AlarmLevel.WARNING)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = palette.soft,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(if (tokens.sunlight) tokens.outline else 1.dp, palette.strong),
    ) {
        Row(
            Modifier.padding(horizontal = tokens.pad, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Rounded.NotificationsOff, null, Modifier.size(24.dp), tint = palette.strong)
            Text(
                stringResource(R.string.live_notif_blocked),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            FilledTonalButton(onClick = onFix, modifier = Modifier.heightIn(min = tokens.touch)) {
                Text(stringResource(R.string.live_notif_blocked_fix))
            }
        }
    }
}

// ------------------------------------------------------------------------------------------
// Find my detector
// ------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FindDetectorCard(
    find: FindDetectorUiState,
    nowWallMs: Long,
    onLocator: () -> Unit,
    onNavigate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalLiveTokens.current
    val palette = levelPalette(AlarmLevel.CONNECTION_LOST)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = palette.soft,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(if (tokens.sunlight) tokens.outline else 1.5.dp, palette.strong),
    ) {
        Column(Modifier.padding(tokens.pad), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(shape = CircleShape, color = palette.strong, contentColor = palette.onStrong, modifier = Modifier.size(44.dp)) {
                    Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.WifiFind, null, Modifier.size(24.dp)) }
                }
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(
                        stringResource(R.string.live_find_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        stringResource(R.string.live_find_last, LiveFormat.age(nowWallMs - find.lastDataWallMs)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            val pos = if (find.lastLat != null && find.lastLon != null) {
                buildString {
                    append(LiveFormat.latLon(find.lastLat, find.lastLon))
                    find.lastAccuracyM?.let { append(" ±${it.toInt()} m") }
                }
            } else stringResource(R.string.live_find_no_position)
            Text(pos, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            find.distanceM?.let {
                Text(
                    stringResource(R.string.live_find_distance, LiveFormat.distance(it)),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = palette.onSoft,
                )
            }
            if (!find.locatorAvailable) {
                Text(stringResource(R.string.live_locator_unavailable), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onLocator,
                    enabled = find.locatorAvailable,
                    modifier = Modifier.heightIn(min = tokens.touch),
                    border = BorderStroke(1.5.dp, if (find.locatorAvailable) palette.strong else MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Icon(Icons.Rounded.Campaign, null, Modifier.size(ButtonDefaults.IconSize))
                    Text(stringResource(R.string.live_locator_beep), Modifier.padding(start = 8.dp))
                }
                Button(
                    onClick = onNavigate,
                    enabled = find.lastLat != null,
                    modifier = Modifier.heightIn(min = tokens.touch),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.strong, contentColor = palette.onStrong),
                ) {
                    Icon(Icons.Rounded.Navigation, null, Modifier.size(ButtonDefaults.IconSize))
                    Text(stringResource(R.string.live_navigate), Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------
// Session card with the Record split button
// ------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SessionCard(state: LiveUiState, actions: LiveActions, modifier: Modifier = Modifier) {
    val tokens = LocalLiveTokens.current
    val rec = state.recording
    LiveCard(modifier.fillMaxWidth()) {
        // From font scale 1.5 the status text and the split button no longer fit side by side (the text got a
        // one-letter-wide column at 2.0): stack them.
        val stacked = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f
        val statusText: @Composable (Modifier) -> Unit = { textModifier ->
            Column(textModifier.semantics(mergeDescendants = true) {}) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (rec.active) Icon(Icons.Rounded.FiberManualRecord, null, Modifier.size(14.dp), tint = levelColor(AlarmLevel.DANGER))
                    Text(
                        stringResource(if (rec.active) R.string.live_recording else R.string.live_not_recording),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    if (rec.active) {
                        listOf(LiveFormat.duration(rec.durationMs), LiveFormat.distance(rec.distanceM), findsText(rec.findsCount)).joinToString(" · ")
                    } else stringResource(R.string.live_session_hint),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        var confirmStop by remember { mutableStateOf(false) }
        val controls: @Composable () -> Unit = {
            if (rec.active) {
                // Stop session is the card's own top-right control (an outlined error pill), far from the floating toolbar.
                StopSessionPill(onClick = { confirmStop = true })
                RecordOptionsButton(state, actions)
            } else {
                RecordSplitButton(state, actions)
            }
        }
        if (stacked) {
            Column(
                Modifier.padding(start = tokens.pad, end = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                statusText(Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { controls() }
            }
        } else {
            Row(
                Modifier.padding(start = tokens.pad, end = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (rec.active) 8.dp else 12.dp),
            ) {
                statusText(Modifier.weight(1f))
                controls()
            }
        }
        if (confirmStop && rec.active) {
            FtAlertDialog(
                onDismissRequest = { confirmStop = false },
                title = { Text(stringResource(R.string.live_stop_session_confirm_title)) },
                text = { Text(stringResource(R.string.live_stop_session_confirm_body)) },
                confirmButton = {
                    app.fieldtick.designsystem.FtDialogConfirmButton(onClick = { confirmStop = false; actions.onStopRecording() }) {
                        Text(stringResource(R.string.live_stop_session))
                    }
                },
                dismissButton = {
                    app.fieldtick.designsystem.FtDialogDismissButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.live_cancel)) }
                },
            )
        }
        // Ending the whole survey (distinct from stopping the recording) lives in the floating
        // toolbar stack next to the "Mark find" button while a survey runs (see LiveScreen),
        // not in this card.
    }
}

/** Outlined error pill that ends the recording; the card asks for confirmation first. */
@Composable
private fun StopSessionPill(onClick: () -> Unit) {
    val tokens = LocalLiveTokens.current
    // The theme's error role, so the outline and label stay readable on the dark surface too.
    val danger = MaterialTheme.colorScheme.error
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = tokens.touch),
        border = BorderStroke(maxOf(tokens.outline, 1.dp), danger),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = danger),
    ) {
        Icon(Icons.Rounded.Stop, null, Modifier.size(ButtonDefaults.IconSize))
        Text(stringResource(R.string.live_stop_session), Modifier.padding(start = 6.dp), maxLines = 1)
    }
}

/** While recording, the record menu (car mode, rock measurement, scan a label) sits behind a plain overflow button. */
@Composable
private fun RecordOptionsButton(state: LiveUiState, actions: LiveActions) {
    val tokens = LocalLiveTokens.current
    var menu by remember { mutableStateOf(false) }
    val desc = stringResource(R.string.live_record_options)
    Box {
        androidx.compose.material3.IconButton(
            onClick = { menu = true },
            modifier = Modifier.size(tokens.touch).semantics { contentDescription = desc },
        ) { Icon(Icons.Rounded.MoreVert, null) }
        RecordMenu(menu, { menu = false }, recording = true, actions)
    }
}

@Composable
private fun RecordMenu(expanded: Boolean, onDismiss: () -> Unit, recording: Boolean, actions: LiveActions) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.live_open_car_mode)) },
            leadingIcon = { Icon(Icons.Rounded.DirectionsCar, null) },
            onClick = { onDismiss(); actions.onOpenCarMode() },
        )
        if (!recording) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.live_start_session)) },
                leadingIcon = { Icon(Icons.Rounded.FiberManualRecord, null) },
                onClick = { onDismiss(); actions.onStartRecording() },
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.live_measure_rock_standard)) },
            leadingIcon = { Icon(Icons.Rounded.Verified, null) },
            onClick = { onDismiss(); actions.onStartStandardRockMeasurement() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.live_measure_rock)) },
            leadingIcon = { Icon(Icons.Rounded.Diamond, null) },
            onClick = { onDismiss(); actions.onStartRockMeasurement() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.live_scan_label)) },
            leadingIcon = { Icon(Icons.Rounded.QrCodeScanner, null) },
            onClick = { onDismiss(); actions.onScanLabel() },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RecordSplitButton(state: LiveUiState, actions: LiveActions) {
    val tokens = LocalLiveTokens.current
    var menu by remember { mutableStateOf(false) }
    val recording = state.recording.active
    // Glove mode: both halves are at least tokens.touch (64 dp) in each direction.
    val height = if (tokens.glove) tokens.touch else SplitButtonDefaults.SmallContainerHeight
    val danger = levelColor(AlarmLevel.DANGER)
    SplitButtonLayout(
        leadingButton = {
            SplitButtonDefaults.LeadingButton(
                onClick = if (recording) actions.onStopRecording else actions.onStartRecording,
                modifier = Modifier.heightIn(min = height),
                colors = if (recording) ButtonDefaults.buttonColors(containerColor = danger, contentColor = bestContent(danger))
                else ButtonDefaults.buttonColors(),
            ) {
                Icon(if (recording) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord, null, Modifier.size(SplitButtonDefaults.LeadingIconSize))
                Text(stringResource(if (recording) R.string.live_stop_session else R.string.live_record), Modifier.padding(start = 6.dp))
            }
        },
        trailingButton = {
            val desc = stringResource(R.string.live_record_options)
            Box {
                SplitButtonDefaults.TrailingButton(
                    checked = menu,
                    onCheckedChange = { menu = it },
                    modifier = Modifier.heightIn(min = height).widthIn(min = if (tokens.glove) tokens.touch else 0.dp)
                        .semantics { contentDescription = desc },
                    colors = if (recording) ButtonDefaults.buttonColors(containerColor = danger, contentColor = bestContent(danger))
                    else ButtonDefaults.buttonColors(),
                ) {
                    val rotation by animateFloatAsState(
                        if (menu) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "chevron",
                    )
                    Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(SplitButtonDefaults.TrailingIconSize).rotate(rotation))
                }
                RecordMenu(menu, { menu = false }, recording, actions)
            }
        },
    )
}

