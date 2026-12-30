package app.fieldtick.sessions.ui

import app.fieldtick.designsystem.FtAlertDialog
import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.sessions.R
import app.fieldtick.sessions.model.BlurChoices
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.GroupShareLines
import app.fieldtick.sessions.model.SessionExportFormat
import app.fieldtick.sessions.model.TrimWalkSource
import app.fieldtick.export.ShareTrim
import app.fieldtick.export.TrimSpec
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/** Copies [text] to the clipboard (suspending Compose clipboard API). */
@Composable
internal fun rememberCopier(): (label: String, text: String) -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // UNDISPATCHED: the clip is set before the caller continues (e.g. opens the browser and closes the sheet).
    return { label, text -> scope.launch(start = CoroutineStart.UNDISPATCHED) { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, text.replace("\u2060", "")))) } }
}

/**
 * "Included: you, Jana · Left out: Petr (hasn't allowed public sharing) · 2 friend finds left out (not marked as shareable)"
 * for a share of a group outing's data.
 */
@Composable
fun GroupShareLinesText(lines: GroupShareLines, modifier: Modifier = Modifier) {
    if (lines.isEmpty) return
    var text = stringResource(R.string.st_grp_included, (listOf(stringResource(R.string.st_grp_you)) + lines.includedOthers).joinToString(", "))
    if (lines.leftOut.isNotEmpty()) {
        text = stringResource(R.string.st_grp_line_join, text, pluralStringResource(R.plurals.st_grp_left_out, lines.leftOut.size, lines.leftOut.joinToString(", ")))
    }
    if (lines.leftOutFinds > 0) {
        text = stringResource(R.string.st_grp_line_join, text, pluralStringResource(R.plurals.st_grp_left_out_finds, lines.leftOutFinds, lines.leftOutFinds))
    }
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

private data class FormatInfo(val icon: ImageVector, val title: Int, val desc: Int)

private fun info(f: SessionExportFormat) = when (f) {
    SessionExportFormat.RCTRK -> FormatInfo(Icons.Rounded.Route, R.string.st_fmt_rctrk, R.string.st_fmt_rctrk_desc)
    SessionExportFormat.CSV -> FormatInfo(Icons.Rounded.TableChart, R.string.st_fmt_csv, R.string.st_fmt_csv_desc)
    SessionExportFormat.GPX -> FormatInfo(Icons.Rounded.TravelExplore, R.string.st_fmt_gpx, R.string.st_fmt_gpx_desc)
    SessionExportFormat.KML -> FormatInfo(Icons.Rounded.Public, R.string.st_fmt_kml, R.string.st_fmt_kml_desc)
    SessionExportFormat.GEOJSON -> FormatInfo(Icons.Rounded.Map, R.string.st_fmt_geojson, R.string.st_fmt_geojson_desc)
    SessionExportFormat.LOG -> FormatInfo(Icons.Rounded.Sensors, R.string.st_fmt_log, R.string.st_fmt_log_desc)
}

/** Formats that need GPS points to be meaningful. */
internal fun SessionExportFormat.needsTrack(): Boolean = this != SessionExportFormat.CSV

/**
 * Export choices for a session; each row has Share and Save actions. "Trim start and end" above them applies to every format
 * (Share and Save alike) and starts on the Settings default ([trimDefault]).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ExportSheetContent(
    hasTrack: Boolean,
    exporting: SessionExportFormat?,
    onExport: (SessionExportFormat, ExportTarget, ShareTrim) -> Unit,
    modifier: Modifier = Modifier,
    /** When set, a "Share trip…" row (one `.fieldtick` file with finds, photos and spectra) leads the list. */
    onShareTrip: (() -> Unit)? = null,
    /** Group outing with other members: private destinations include everyone, so the line lists them all. */
    groupLines: GroupShareLines? = null,
    /** Settings › Sharing › "Hide the start and end of shared tracks": where the trim choice starts. */
    trimDefault: TrimSpec = TrimSpec.OFF,
    /** Loads the walk for the trim slider and map; null = no control, the export applies [trimDefault]. */
    trimWalks: TrimWalkSource? = null,
    /** The app's map preview for the trim control (null = a plain sketch). */
    trimMap: TrimMapSlot? = null,
) {
    val trimState = rememberShareTrimState(trimDefault, trimWalks)
    val trimBlocked = trimState.blocked
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Text(stringResource(R.string.st_export_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 24.dp).semantics { heading() })
        Text(
            stringResource(R.string.st_export_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
        )
        groupLines?.let { GroupShareLinesText(it, Modifier.padding(horizontal = 24.dp)) }
        if (trimWalks != null) TrimStartEndSection(trimState, trimMap, Modifier.padding(horizontal = 24.dp).padding(top = 8.dp))
        Spacer(Modifier.size(8.dp))
        if (onShareTrip != null) {
            Row(
                Modifier.fillMaxWidth().clickable(enabled = exporting == null, onClick = onShareTrip).padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Rounded.Groups, null, Modifier.padding(10.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Spacer(Modifier.size(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.st_trip_share), style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(R.string.st_trip_row_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        for (f in SessionExportFormat.entries) {
            val i = info(f)
            val enabled = (hasTrack || !f.needsTrack()) && exporting == null && !trimBlocked
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(44.dp)) {
                    Icon(i.icon, null, Modifier.padding(10.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                }
                Spacer(Modifier.size(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(i.title), style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (!hasTrack && f.needsTrack()) stringResource(R.string.st_needs_gps) else stringResource(i.desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (exporting == f) {
                        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(stringResource(R.string.st_exporting), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                IconButton(onClick = { onExport(f, ExportTarget.SAVE, trimState.choice) }, enabled = enabled) {
                    Icon(Icons.Rounded.Download, stringResource(R.string.st_export_save) + " " + stringResource(i.title))
                }
                FilledTonalIconButton(onClick = { onExport(f, ExportTarget.SHARE, trimState.choice) }, enabled = enabled) {
                    Icon(Icons.Rounded.IosShare, stringResource(R.string.st_export_share) + " " + stringResource(i.title))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSheet(
    hasTrack: Boolean,
    exporting: SessionExportFormat?,
    onExport: (SessionExportFormat, ExportTarget, ShareTrim) -> Unit,
    onDismiss: () -> Unit,
    onShareTrip: (() -> Unit)? = null,
    groupLines: GroupShareLines? = null,
    trimDefault: TrimSpec = TrimSpec.OFF,
    trimWalks: TrimWalkSource? = null,
    trimMap: TrimMapSlot? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        ExportSheetContent(hasTrack, exporting, onExport, Modifier.navigationBarsPadding(), onShareTrip, groupLines, trimDefault, trimWalks, trimMap)
    }
}

/**
 * Runs publish actions (copy summary, open the map, share a file). With blur `0` ("exact") every action first
 * asks "Share the exact location?" — the confirmation is per share and never stored. Declining rounds to
 * 100 m (`SharingConfig.publishBlur` with `exactConfirmed = false`); dismissing cancels.
 */
@Stable
class ExactLocationGuard internal constructor() {
    internal var pending by mutableStateOf<((Boolean) -> Unit)?>(null)

    /** Runs [action] now (blurred) or after the confirmation dialog when [blurMeters] is exact. */
    fun run(blurMeters: Int, action: (exactConfirmed: Boolean) -> Unit) {
        if (blurMeters > 0) action(false) else pending = action
    }
}

/** An [ExactLocationGuard] with its confirmation dialog. */
@Composable
fun rememberExactLocationGuard(): ExactLocationGuard {
    val guard = remember { ExactLocationGuard() }
    guard.pending?.let { action ->
        FtAlertDialog(
            onDismissRequest = { guard.pending = null },
            icon = { Icon(Icons.Rounded.GppMaybe, null) },
            title = { Text(stringResource(R.string.st_exact_confirm_title)) },
            text = { Text(stringResource(R.string.st_exact_confirm_body)) },
            confirmButton = {
                FtDialogConfirmButton(onClick = { guard.pending = null; action(true) }) { Text(stringResource(R.string.st_exact_confirm_yes)) }
            },
            dismissButton = {
                FtDialogDismissButton(onClick = { guard.pending = null; action(false) }) { Text(stringResource(R.string.st_exact_confirm_round)) }
            },
        )
    }
    return guard
}

/** "Did you publish it?" — asked after the Žhavá místa map was opened for a private item; never flips by itself. */
@Composable
fun PublishedQuestionDialog(onMarkPublished: () -> Unit, onDismiss: () -> Unit) {
    FtAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Public, null) },
        title = { Text(stringResource(R.string.st_published_title)) },
        text = { Text(stringResource(R.string.st_published_body)) },
        confirmButton = { FtDialogConfirmButton(onClick = { onMarkPublished(); onDismiss() }) { Text(stringResource(R.string.st_published_yes)) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.st_published_no)) } },
    )
}

/**
 * Exact / 100 m / 500 m / 1 km / 5 km selector: one segmented row, or wrapping chips once the font is large enough that
 * five segments would clip the labels (the unit "m" was lost at 2.0x).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BlurSelector(blurMeters: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    if (LocalDensity.current.fontScale >= 1.3f) {
        FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BlurChoices.forEach { m ->
                FilterChip(selected = blurMeters == m, onClick = { onChange(m) }, label = { Text(blurLabel(m), maxLines = 1) })
            }
        }
        return
    }
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        BlurChoices.forEachIndexed { i, m ->
            SegmentedButton(
                selected = blurMeters == m,
                onClick = { onChange(m) },
                shape = SegmentedButtonDefaults.itemShape(i, BlurChoices.size),
                label = { Text(blurLabel(m), maxLines = 1, style = MaterialTheme.typography.labelMedium) },
            )
        }
    }
}

@Composable
fun blurLabel(m: Int): String = when {
    m <= 0 -> stringResource(R.string.st_blur_exact)
    m >= 1000 && m % 1000 == 0 -> stringResource(R.string.st_blur_km, (m / 1000).toString())
    else -> stringResource(R.string.st_blur_m, m.toString())
}

/**
 * The Žhavá místa explainer + flow: their publishing rules, the blur in effect, an explicit
 * acknowledgement, then (optional) export, copy summary and open their map. Every action is a publish:
 * with an "exact" blur each one asks for confirmation first ([rememberExactLocationGuard]), and the
 * callbacks get that per-share decision. Opening the map never changes the item's privacy.
 */
@Composable
fun ZhavaMistaContent(
    blurMeters: Int,
    onBlurChange: ((Int) -> Unit)?,
    summary: (exactConfirmed: Boolean) -> String,
    isPrivate: Boolean,
    onOpenMap: (exactConfirmed: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onExportTrack: ((exactConfirmed: Boolean) -> Unit)? = null,
    /** Group outing with other members: who is included in a public share (only those who allowed it). */
    groupLines: GroupShareLines? = null,
    /** A text instead of the actions when consent is missing (a kept friend's find): nothing can be published. */
    blockedMessage: String? = null,
    /** GPX with the tracks and finds of the members who allowed public sharing (shown only when there are any). */
    onExportGroupTrack: ((exactConfirmed: Boolean) -> Unit)? = null,
    /** A walk's "Trim start and end" control ([TrimStartEndSection]); the summary and the exports follow it. Null for a find. */
    trimSection: (@Composable () -> Unit)? = null,
    /** The trim would leave nothing of the walk: nothing can be published until a smaller one is chosen. */
    trimBlocked: Boolean = false,
) {
    var ack by rememberSaveable { mutableStateOf(false) }
    val copy = rememberCopier()
    val guard = rememberExactLocationGuard()
    val copyLabel = stringResource(R.string.st_copy_summary)
    // "Open Žhavá místa" stays pinned below the scrolling rules and options.
    Column(modifier) {
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.st_zhava_intro), style = MaterialTheme.typography.bodyMedium)
        groupLines?.let { GroupShareLinesText(it) }
        if (blockedMessage != null) {
            Text(blockedMessage, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            return@Column
        }
        Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.large) {
            Row(Modifier.padding(14.dp)) {
                Icon(Icons.Rounded.GppMaybe, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(Modifier.size(12.dp))
                Column {
                    Text(stringResource(R.string.st_zhava_rules_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                    Text(stringResource(R.string.st_zhava_rules), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
        Text(
            if (blurMeters > 0) stringResource(R.string.st_zhava_blur, blurLabel(blurMeters)) else stringResource(R.string.st_zhava_exact),
            style = MaterialTheme.typography.bodyMedium,
            color = if (blurMeters > 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
        if (onBlurChange != null) BlurSelector(blurMeters, onBlurChange)
        trimSection?.invoke()
        if (isPrivate) {
            Text(stringResource(R.string.st_zhava_private_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(
            Modifier.fillMaxWidth().toggleable(value = ack, role = Role.Checkbox, onValueChange = { ack = it }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(ack, null)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.st_zhava_ack), style = MaterialTheme.typography.bodyLarge)
        }
        if (onExportTrack != null) {
            OutlinedButton(onClick = { guard.run(blurMeters, onExportTrack) }, enabled = ack && !trimBlocked, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Route, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.st_zhava_step_export))
            }
        }
        if (onExportGroupTrack != null) {
            OutlinedButton(onClick = { guard.run(blurMeters, onExportGroupTrack) }, enabled = ack && !trimBlocked, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Groups, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.st_zhava_export_group))
            }
        }
        OutlinedButton(onClick = { guard.run(blurMeters) { exact -> copy(copyLabel, summary(exact)) } }, enabled = ack && !trimBlocked, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
            Text(if (onExportTrack != null) stringResource(R.string.st_zhava_step_copy) else copyLabel)
        }
    }
        if (blockedMessage == null) {
            Button(
                onClick = { guard.run(blurMeters) { exact -> copy(copyLabel, summary(exact)); onOpenMap(exact) } },
                enabled = ack && !trimBlocked,
                modifier = Modifier.padding(top = 12.dp).fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.OpenInNew, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                Text(if (onExportTrack != null) stringResource(R.string.st_zhava_step_open) else stringResource(R.string.st_zhava_open))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZhavaMistaSheet(
    blurMeters: Int,
    onBlurChange: ((Int) -> Unit)?,
    summary: (exactConfirmed: Boolean) -> String,
    isPrivate: Boolean,
    onOpenMap: (exactConfirmed: Boolean) -> Unit,
    onDismiss: () -> Unit,
    onExportTrack: ((exactConfirmed: Boolean) -> Unit)? = null,
    groupLines: GroupShareLines? = null,
    blockedMessage: String? = null,
    onExportGroupTrack: ((exactConfirmed: Boolean) -> Unit)? = null,
    trimSection: (@Composable () -> Unit)? = null,
    trimBlocked: Boolean = false,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            Text(stringResource(R.string.st_zhava_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 12.dp))
            ZhavaMistaContent(
                blurMeters, onBlurChange, summary, isPrivate, onOpenMap, Modifier.weight(1f, fill = false), onExportTrack = onExportTrack,
                groupLines = groupLines, blockedMessage = blockedMessage, onExportGroupTrack = onExportGroupTrack,
                trimSection = trimSection, trimBlocked = trimBlocked,
            )
        }
    }
}
