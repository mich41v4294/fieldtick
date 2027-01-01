package app.fieldtick.ui.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import app.fieldtick.model.coverage.AreaCoverageResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Texture
import androidx.compose.material3.HorizontalDivider

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtFilterChip
import app.fieldtick.designsystem.FtMapDetailSheet
import app.fieldtick.designsystem.FtMapSheet
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtSwitch
import app.fieldtick.map.GeoMath
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import java.util.Locale
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtDestructiveButton
import app.fieldtick.designsystem.FtProgressBar
import app.fieldtick.designsystem.FtTextField
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.FtIconButton

private const val NBSP = '\u00A0'

/**
 * "123 m²" / "1.2 ha" for an area in square metres. Deliberately its own ladder (ha above 10 000 m², no km² step):
 * sweep areas are field-sized, and [app.fieldtick.community.ui.CommunityFormat.areaSize] serves the community map with
 * a km² tier — the two are not merged so neither screen's scale changes for the other.
 */
@Composable
internal fun areaText(m2: Double): String {
    val locale = LocalConfiguration.current.locales[0]
    return if (m2 >= 10_000) stringResource(R.string.ft_cov_size_ha, String.format(locale, "%.1f", m2 / 10_000.0))
    else stringResource(R.string.ft_cov_size_m2, String.format(locale, "%d", m2.roundToInt()))
}

/**
 * The layers sheet's entry (the one composable MapLayers.kt calls): the coverage switch and, for the saved areas, a button
 * that opens the areas list of the sweep flow. Area management lives in [SavedAreasCard], not in the sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CoverageLayerSection(
    c: CoverageSweepController,
    onDrawArea: () -> Unit,
    onPickImported: () -> Unit,
) {
    CoverageSection(c)
    HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
    SweepAreasRows(c, onDrawArea, onPickImported)
}

/** The areas block of the Prospecting page's "Sweep areas" section: new-area buttons, the saved-areas list entry. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SweepAreasRows(
    c: CoverageSweepController,
    onDrawArea: () -> Unit,
    onPickImported: () -> Unit,
    /** False under a section header that already says "Sweep areas". */
    showTitle: Boolean = true,
) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showTitle) Text(stringResource(R.string.ft_cov_areas_title), style = MaterialTheme.typography.titleMedium)
        if (c.ui.areas.isEmpty()) {
            Text(stringResource(R.string.ft_cov_areas_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NewAreaButtons(c, onDrawArea, onPickImported)
            if (c.ui.areas.isNotEmpty()) FtSecondaryButton(onClick = c::openAreas, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_areas_title)) }
        }
    }
}

/** The four ways to make an area. */
@Composable
internal fun NewAreaButtons(c: CoverageSweepController, onDrawArea: () -> Unit = c::startDrawing, onPickImported: () -> Unit = { c.startPicking() }) {
    FtTonalButton(onClick = onDrawArea, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_draw)) }
    FtTonalButton(onClick = c::startWalking, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_walk)) }
    FtTonalButton(onClick = c::startCircle, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_circle)) }
    FtSecondaryButton(onClick = onPickImported, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_pick)) }
}

/** The coverage layer's switch and options. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CoverageSection(c: CoverageSweepController) {
    LayerSwitch(Icons.Rounded.Texture, stringResource(R.string.ft_cov_layer_title), stringResource(R.string.ft_cov_layer_summary), c.ui.enabled) { c.setEnabled(it) }
    CoverageOptions(c)
}

/** The coverage layer's options (scope, footprint, status lines); the Prospecting page shows them behind "Adjust". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CoverageOptions(c: CoverageSweepController) {
    val ui = c.ui
    Column(Modifier.padding(start = 74.dp, end = 20.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (ui.enabled) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FtFilterChip(ui.allSurveys, { c.setAllSurveys(true) }, { Text(stringResource(R.string.ft_cov_scope_all)) })
                FtFilterChip(!ui.allSurveys, { c.setAllSurveys(false) }, { Text(stringResource(R.string.ft_cov_scope_session)) })
            }
            Stepper(
                title = stringResource(R.string.ft_cov_footprint_title),
                valueText = stringResource(R.string.ft_cov_meters, formatMeters(ui.footprintM.toDouble())),
                onMinus = { c.setFootprint(ui.footprintM - 0.5f) },
                onPlus = { c.setFootprint(ui.footprintM + 0.5f) },
            )
            Text(stringResource(R.string.ft_cov_footprint_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (ui.zoomIn) StatusLine(stringResource(R.string.ft_cov_zoom_in))
            if (ui.tooMany) StatusLine(stringResource(R.string.ft_cov_too_many))
            if (ui.groupMembers > 1) StatusLine(stringResource(R.string.ft_cov_group_legend, ui.groupMembers))
        }
    }
}

@Composable
internal fun StatusLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
internal fun Stepper(title: String, valueText: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        FtIconButton(icon = Icons.Rounded.Remove, label = stringResource(R.string.ft_cov_decrease, title), onClick = onMinus)
        Text(valueText, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"))
        FtIconButton(icon = Icons.Rounded.Add, label = stringResource(R.string.ft_cov_increase, title), onClick = onPlus)
    }
}

/**
 * Footprint/spacing stepper value: one decimal, trailing ".0" dropped ("25.5 m", "25 m"). Deliberately not
 * [UnitFormat.distance]: the stepper moves in 0.5 m steps and must show them, while distance rounds to whole metres.
 */
internal fun formatMeters(v: Double): String = String.format(Locale.getDefault(), "%.1f", v).let { if (it.endsWith(".0") || it.endsWith(",0")) it.dropLast(2) else it }

/**
 * The cards above the bottom edge: the area tool in use, a saved area's panel, the plan preview, the saved-areas list, or (idle)
 * a proposal, a tapped line and the running sweep.
 */
@Composable
internal fun CoverageBottomCard(c: CoverageSweepController, modifier: Modifier = Modifier) {
    val ui = c.ui
    val full = Modifier.fillMaxWidth()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (val m = ui.mode) {
            is CoverageMode.Editing -> EditorCard(c, m, full)
            is CoverageMode.Walking -> WalkCard(c, m, full)
            is CoverageMode.CircleTool -> CircleCard(c, m, full)
            is CoverageMode.Picking -> PickingCard(c, m, full)
            is CoverageMode.AreaPanel -> {
                val area = ui.areas.firstOrNull { it.id == m.id }
                if (area != null) AreaPanelCard(c, area, full) else androidx.compose.runtime.LaunchedEffect(m.id) { c.closeArea() }
            }
            is CoverageMode.Planning -> ui.plan?.let { PlanCard(c, it, full) }
            CoverageMode.Idle -> {
                if (ui.areasOpen) SavedAreasCard(c, full)
                ui.proposal?.let { ProposalCard(c, it, full) }
                ui.undoPlanId?.let { UndoDeclineBar(c, it, full) }
                // The way back from a mistaken "Not now", during an outing (also reached from the Group screen).
                if (DeclinedProposalsEntry.showOnMap(ui)) DeclinedProposalsCard(c, ui, full)
                ui.line?.let { if (ui.sweep != null) LineCard(c, it, full) }
                ui.sweep?.let { SweepCard(c, it, full) }
            }
        }
    }
    // Outside the card: the summary of an ended sweep outlives the card.
    ui.endSweep?.let { SweepEndDialog(c, it) }
}

/**
 * The card of every coverage / sweep tool, drawn in the shared map window ([FtMapSheet]). A panel the user may put away
 * passes [onClose] and a [title]: it gets the handle, the close button and pull-down-to-close, and its body scrolls inside
 * [maxHeight]. A running tool (drawing, walking, a sweep in progress, a decision to take) leaves [onClose] null: the card stays
 * until the tool's own buttons end it, and [content] arranges itself (it may scroll with `weight(1f, fill = false)`).
 */
@Composable
internal fun ToolCard(
    modifier: Modifier,
    onClose: (() -> Unit)? = null,
    title: String? = null,
    maxHeight: Dp = Dp.Unspecified,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (onClose != null && title != null) {
        FtMapDetailSheet(title = title, onClose = onClose, modifier = modifier, maxHeight = maxHeight) { content() }
    } else {
        FtMapSheet(onClose = onClose, modifier = modifier, maxHeight = maxHeight, scrollContent = false) {
            Column(Modifier.padding(start = FtSpacing.l, end = FtSpacing.l, bottom = FtSpacing.l), verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) { content() }
        }
    }
}

/**
 * The expand / collapse control of a partial sheet: an arrow button (and a vertical drag on [Modifier.sheetDrag]) that switches
 * the card between its compact peek, which leaves the planned lines on the map visible, and the full options.
 */
@Composable
internal fun SheetToggle(expanded: Boolean, onChange: (Boolean) -> Unit) {
    val label = stringResource(if (expanded) R.string.ft_cov_sheet_collapse else R.string.ft_cov_sheet_expand)
    FtIconButton(
        icon = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
        label = label,
        onClick = { onChange(!expanded) },
        modifier = Modifier.heightIn(min = 48.dp),
    )
}

/** Drag up expands, drag down collapses (a short drag does nothing); the button does the same for accessibility. */
internal fun Modifier.sheetDrag(onChange: (Boolean) -> Unit): Modifier = pointerInput(Unit) {
    var total = 0f
    detectVerticalDragGestures(
        onDragStart = { total = 0f },
        onDragEnd = { if (total < -SHEET_DRAG_PX) onChange(true) else if (total > SHEET_DRAG_PX) onChange(false) },
        onVerticalDrag = { _, dy -> total += dy },
    )
}

private const val SHEET_DRAG_PX = 40f

@Composable
internal fun NameDialog(
    defaultName: String,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.ft_cov_name_title),
    /** Names of the other areas: a typed name equal to one of them gets a warning (it is still allowed). */
    existingNames: Collection<String> = emptyList(),
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(defaultName) }
    val duplicate = AreaNames.isDuplicate(name, existingNames)
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            FtTextField(
                value = name, onValueChange = { name = it.take(60) }, label = { Text(stringResource(R.string.ft_cov_name_label)) }, singleLine = true,
                supportingText = if (duplicate) ({ Text(stringResource(R.string.ft_cov_name_duplicate)) }) else null,
            )
        },
        confirmButton = { FtDialogConfirmButton(onClick = { onConfirm(name.trim().ifEmpty { defaultName }) }) { Text(stringResource(R.string.ft_cov_save)) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** A saved area's panel: how much is covered, when it was last swept, and what can be done with it. */
/**
 * The covered percent of the open area. While it is still being measured (seconds for a large area) the block keeps exactly
 * the height it has afterwards: it used to grow when the result arrived, which moved the buttons under the finger and
 * cancelled a first tap on "Plan a sweep".
 */
@Composable
internal fun AreaCoverageSummary(cov: AreaCoverageResult?) {
    val headline = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (cov == null) {
            Text(stringResource(R.string.ft_cov_panel_measuring), style = headline, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FtProgressBar(wavy = false)
        } else {
            Text(stringResource(R.string.ft_cov_percent_covered, cov.percent.roundToInt()) + if (cov.sampled) " · " + stringResource(R.string.ft_cov_estimate) else "", style = headline)
            FtProgressBar(progress = { (cov.percent / 100.0).toFloat().coerceIn(0f, 1f) }, wavy = false)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AreaPanelCard(c: CoverageSweepController, area: AreaRow, modifier: Modifier) {
    val ui = c.ui
    var confirmDelete by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val copyName = stringResource(R.string.ft_cov_copy_name, area.name)
    ToolCard(modifier, onClose = c::closeArea, title = area.name, maxHeight = 520.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(areaSubtitle(area), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AreaCoverageSummary(ui.panelCoverage)
            if (ui.sweepFailed) Warning(stringResource(R.string.ft_cov_failed))
            FtPrimaryButton(onClick = { c.openPlan(area.id) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.ft_cov_plan_sweep)) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FtSecondaryButton(onClick = { c.startEditing(area.id) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_act_edit)) }
                FtSecondaryButton(onClick = { renaming = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_act_rename)) }
                FtSecondaryButton(onClick = { c.duplicateArea(area.id, copyName) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_act_duplicate)) }
            }
            FtDestructiveButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.ft_cov_delete)) }
        }
    }
    if (renaming) NameDialog(defaultName = area.name, existingNames = ui.areas.filter { it.id != area.id }.map { it.name }, title = stringResource(R.string.ft_cov_rename_title), onDismiss = { renaming = false }) { c.renameArea(area.id, it); renaming = false }
    if (confirmDelete) {
        FtAlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.ft_cov_delete_title)) },
            text = { Text(stringResource(R.string.ft_cov_delete_body, area.name)) },
            confirmButton = { FtDialogConfirmButton(onClick = { c.deleteArea(area.id); confirmDelete = false }, destructive = true) { Text(stringResource(R.string.ft_cov_delete)) } },
            dismissButton = { FtDialogDismissButton(onClick = { confirmDelete = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun SweepCard(c: CoverageSweepController, s: SweepStatus, modifier: Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    // Partial sheet: the peek keeps the map (the lines being walked) visible; the rest opens on drag or the arrow.
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    ToolCard(modifier.semantics { liveRegion = LiveRegionMode.Polite }.sheetDrag { expanded = it }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ft_cov_sweep_title, s.areaName), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            SheetToggle(expanded) { expanded = it }
        }
        if (s.finished) {
            Text(stringResource(R.string.ft_cov_sweep_done_all), style = MaterialTheme.typography.headlineSmall)
        } else {
            Text(
                stringResource(R.string.ft_cov_sweep_next, s.nextOrdinal ?: s.doneMine + 1, s.myLines),
                style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
            )
            val sub = buildList {
                s.toNextM?.let { add(stringResource(R.string.ft_cov_sweep_to_start, GeoMath.formatDistance(it, locale))) }
                add(stringResource(R.string.ft_cov_sweep_left, GeoMath.formatDistance(s.lengthLeftM, locale)))
            }
            Text(sub.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (expanded && s.proposerName != null) {
            Text(
                if (s.proposedByMe) stringResource(R.string.ft_cov_sweep_proposed_by_me) else stringResource(R.string.ft_cov_sweep_proposed_by, s.proposerName.ifBlank { stringResource(R.string.ft_cov_prop_someone) }),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        PaceHint(s.pace)
        FtProgressBar(progress = { s.overallPercent / 100f }, wavy = false)
        Text(
            stringResource(R.string.ft_cov_sweep_progress, s.overallPercent) + if (s.members > 1) " · " + stringResource(R.string.ft_cov_sweep_group, s.members) else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (expanded) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ft_cov_audio), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            FtSwitch(checked = c.ui.audioCues, onCheckedChange = { c.setAudioCues(it) })
        }
        // Actions wrap under each other at large font sizes instead of squeezing the labels onto two lines.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FtTonalButton(onClick = c::openAreas, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_areas_title)) }
            FtSecondaryButton(onClick = c::askStopSweep, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_sweep_stop)) }
        }
    }
}

/** "Moving too fast" hint: the ground crossed at this pace is not (fully) counted. */
@Composable
private fun PaceHint(pace: app.fieldtick.model.coverage.Pace) {
    when (pace) {
        app.fieldtick.model.coverage.Pace.TOO_FAST -> StatusLine(stringResource(R.string.ft_cov_pace_too_fast))
        app.fieldtick.model.coverage.Pace.FAST -> StatusLine(stringResource(R.string.ft_cov_pace_fast))
        app.fieldtick.model.coverage.Pace.NORMAL -> Unit
    }
}

/** "123 min" / "1 h 05 min". */
@Composable
internal fun durationText(ms: Long): String {
    val minutes = (ms / 60_000L).toInt()
    return if (minutes < 60) stringResource(R.string.ft_cov_minutes, minutes) else stringResource(R.string.ft_cov_hours_minutes, minutes / 60, minutes % 60)
}

/**
 * Ending a sweep: first the question with what has been done so far (End sweep / Resume later, the sweep stays saved), then the
 * summary of the ended sweep (Done / Continue sweep).
 */
@Composable
internal fun SweepEndDialog(c: CoverageSweepController, s: SweepSummary) {
    val locale = LocalConfiguration.current.locales[0]
    FtAlertDialog(
        onDismissRequest = c::dismissEnd,
        title = { Text(if (s.ended) stringResource(R.string.ft_cov_sum_title, s.areaName) else stringResource(R.string.ft_cov_end_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!s.ended) Text(stringResource(R.string.ft_cov_end_body), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.ft_cov_sum_covered, s.percent), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
                Text(stringResource(R.string.ft_cov_sum_lines, s.linesDone, s.linesTotal), style = MaterialTheme.typography.bodyMedium)
                s.durationMs?.let { Text(stringResource(R.string.ft_cov_sum_time, durationText(it)), style = MaterialTheme.typography.bodyMedium) }
                Text(stringResource(R.string.ft_cov_sum_finds, s.finds), style = MaterialTheme.typography.bodyMedium)
                s.peakMicroSvH?.let { Text(stringResource(R.string.ft_cov_sum_peak, app.fieldtick.model.DoseFormat.fixed(it, 2, locale)), style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            if (s.ended) FtPrimaryButton(onClick = c::dismissEnd, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_sum_done)) }
            else FtPrimaryButton(onClick = c::stopSweep, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_end_confirm)) }
        },
        dismissButton = {
            if (s.ended) {
                if (s.canContinue) FtSecondaryButton(onClick = c::continueSweep, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_sum_continue)) }
            } else FtSecondaryButton(onClick = c::dismissEnd, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ft_cov_end_later)) }
        },
    )
}

/** A polygon's centroid-free anchor for "fly to": the first vertex (areas are small). */
internal fun GeoPolygon.anchor(): GeoPoint = outer.first()
