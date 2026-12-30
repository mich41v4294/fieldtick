package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Redo
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.data.db.AreaKind
import app.fieldtick.map.GeoMath
import app.fieldtick.model.coverage.BoundaryFailure
import app.fieldtick.model.coverage.CircleArea
import app.fieldtick.model.coverage.Geo
import kotlin.math.exp
import kotlin.math.ln

private val ButtonHeight = 56.dp

/** The polygon editor's card: stats, warnings, undo / redo, the non-gesture buttons, cancel and save. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditorCard(c: CoverageSweepController, m: CoverageMode.Editing, modifier: Modifier) {
    val e = m.editor
    val locale = LocalConfiguration.current.locales[0]
    var naming by remember { mutableStateOf(false) }
    ToolCard(modifier) {
        Text(
            stringResource(
                when {
                    m.areaId != null -> R.string.ft_cov_edit_title
                    m.kind == AreaKind.WALKED -> R.string.ft_cov_edit_title_walked
                    else -> R.string.ft_cov_draw_title
                },
            ),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            when {
                e.size == 0 -> stringResource(R.string.ft_cov_draw_hint_first)
                e.polygon == null -> stringResource(R.string.ft_cov_draw_hint_more, e.size)
                else -> stringResource(R.string.ft_cov_editor_stats, e.size, areaText(e.areaM2), GeoMath.formatDistance(e.perimeterM, locale))
            },
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (e.polygon != null && !e.canFinish) Warning(stringResource(R.string.ft_cov_editor_small))
        if (e.selfIntersecting) Warning(stringResource(R.string.ft_cov_editor_crossing))
        if (m.notice == EditorNotice.WALK_OPEN_END) Text(stringResource(R.string.ft_cov_notice_open_end), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        if (e.size < 3) Text(stringResource(R.string.ft_cov_editor_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = c::editorUndo, enabled = e.canUndo, modifier = Modifier.heightIn(min = ButtonHeight)) { Icon(Icons.Rounded.Undo, stringResource(R.string.ft_cov_undo)) }
            IconButton(onClick = c::editorRedo, enabled = e.canRedo, modifier = Modifier.heightIn(min = ButtonHeight)) { Icon(Icons.Rounded.Redo, stringResource(R.string.ft_cov_redo)) }
            FilledTonalButton(onClick = c::editorAddAtCentre, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(R.string.ft_cov_add_centre)) }
            if (c.hasPosition()) OutlinedButton(onClick = c::editorAddAtMe, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(R.string.ft_cov_add_here)) }
            if (m.selected != null) OutlinedButton(onClick = c::editorMoveSelectedToCentre, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(R.string.ft_cov_move_centre)) }
        }
        // Wraps to a second line instead of squeezing a long (Czech) label into a few letters per line.
        FlowRow(horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { c.cancelTool() }, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(android.R.string.cancel)) }
            Button(
                onClick = { if (m.areaId == null) naming = true else c.saveEditing("") },
                enabled = e.canFinish,
                modifier = Modifier.heightIn(min = ButtonHeight),
            ) { Text(stringResource(if (m.areaId == null) R.string.ft_cov_save else R.string.ft_cov_save_changes)) }
        }
    }
    if (naming) NameDialog(defaultName = defaultAreaName(c), existingNames = c.ui.areas.map { it.name }, onDismiss = { naming = false }) { c.saveEditing(it); naming = false }
}

@Composable
internal fun Warning(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

/** Walk the boundary: Start, walk round, Stop. */
@Composable
internal fun WalkCard(c: CoverageSweepController, m: CoverageMode.Walking, modifier: Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    ToolCard(modifier) {
        Text(stringResource(R.string.ft_cov_walk_title), style = MaterialTheme.typography.titleMedium)
        when {
            m.failed != null -> Warning(stringResource(if (m.failed == BoundaryFailure.TOO_FEW_POINTS) R.string.ft_cov_walk_failed_few else R.string.ft_cov_walk_failed_small))
            !m.recording -> Text(stringResource(R.string.ft_cov_walk_hint), style = MaterialTheme.typography.bodyMedium)
            m.noPosition -> Text(stringResource(R.string.ft_cov_walk_no_gps), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            else -> {
                Text(
                    stringResource(R.string.ft_cov_walk_recording, GeoMath.formatDistance(m.walkedM, locale), m.points),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                m.accuracyM?.let { acc ->
                    Text(stringResource(R.string.ft_cov_walk_accuracy, GeoMath.formatDistance(acc.toDouble(), locale)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (acc > 8f) Warning(stringResource(R.string.ft_cov_walk_poor))
                }
            }
        }
        // Wraps to a second line instead of squeezing a long (Czech) label into a few letters per line.
        FlowRow(horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { c.cancelTool() }, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(android.R.string.cancel)) }
            if (m.recording) Button(onClick = c::stopWalk, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(R.string.ft_cov_walk_stop)) }
            else Button(onClick = c::beginWalk, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(R.string.ft_cov_walk_start)) }
        }
    }
}

/** A circle around a point: the centre from a tap, the position, the map centre or the navigation target; a radius slider. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CircleCard(c: CoverageSweepController, m: CoverageMode.CircleTool, modifier: Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    var naming by remember { mutableStateOf(false) }
    val radiusText = GeoMath.formatDistance(m.radiusM, locale)
    ToolCard(modifier) {
        Text(stringResource(R.string.ft_cov_circle_title), style = MaterialTheme.typography.titleMedium)
        Text(
            if (m.center == null) stringResource(R.string.ft_cov_circle_no_centre) else stringResource(R.string.ft_cov_editor_stats_circle, areaText(Math.PI * m.radiusM * m.radiusM)),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (m.center == null) Text(stringResource(R.string.ft_cov_circle_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (c.hasPosition()) FilledTonalButton(onClick = c::setCircleCentreHere, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(R.string.ft_cov_circle_here)) }
            FilledTonalButton(onClick = c::setCircleCentreMap, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(R.string.ft_cov_circle_map)) }
            if (c.hasNavTarget()) FilledTonalButton(onClick = c::setCircleCentreTarget, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(R.string.ft_cov_circle_target)) }
        }
        Text(stringResource(R.string.ft_cov_circle_radius, radiusText), style = MaterialTheme.typography.bodyLarge)
        // Logarithmic: fine steps for a pond, big ones for a quarry.
        val min = ln(CircleArea.MIN_RADIUS_M).toFloat()
        val max = ln(CircleArea.MAX_RADIUS_M).toFloat()
        val radiusDesc = stringResource(R.string.ft_cov_radius_desc)
        Slider(
            value = ln(m.radiusM).toFloat().coerceIn(min, max),
            onValueChange = { v -> c.setCircleRadius(Math.round(exp(v.toDouble()) / 5.0) * 5.0) },
            valueRange = min..max,
            modifier = Modifier.fillMaxWidth().heightIn(min = ButtonHeight).semantics { contentDescription = radiusDesc; stateDescription = radiusText },
        )
        // Wraps to a second line instead of squeezing a long (Czech) label into a few letters per line.
        FlowRow(horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { c.cancelTool() }, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(android.R.string.cancel)) }
            OutlinedButton(onClick = c::circleToCorners, enabled = m.center != null, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(R.string.ft_cov_circle_corners)) }
            Button(
                onClick = { if (m.areaId == null) naming = true else c.saveCircle("") },
                enabled = m.center != null,
                modifier = Modifier.heightIn(min = ButtonHeight),
            ) { Text(stringResource(if (m.areaId == null) R.string.ft_cov_save else R.string.ft_cov_save_changes)) }
        }
    }
    if (naming) NameDialog(defaultName = defaultAreaName(c), existingNames = c.ui.areas.map { it.name }, onDismiss = { naming = false }) { c.saveCircle(it); naming = false }
}

/** Pick an imported area: tap a polygon, confirm. */
@Composable
internal fun PickingCard(c: CoverageSweepController, m: CoverageMode.Picking, modifier: Modifier) {
    var naming by remember { mutableStateOf(false) }
    ToolCard(modifier) {
        Text(stringResource(R.string.ft_cov_pick_title), style = MaterialTheme.typography.titleMedium)
        val cand = m.candidate
        Text(
            when {
                cand != null -> stringResource(R.string.ft_cov_pick_found, cand.label, areaText(Geo.areaM2(cand.polygon)))
                m.missed -> stringResource(R.string.ft_cov_pick_none)
                else -> stringResource(R.string.ft_cov_pick_hint)
            },
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        // Wraps to a second line instead of squeezing a long (Czech) label into a few letters per line.
        FlowRow(horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { c.cancelTool() }, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(android.R.string.cancel)) }
            Button(onClick = { naming = true }, enabled = cand != null, modifier = Modifier.heightIn(min = ButtonHeight)) { Text(stringResource(R.string.ft_cov_save)) }
        }
    }
    if (naming) NameDialog(defaultName = m.candidate?.label.orEmpty(), onDismiss = { naming = false }) { c.savePicked(it); naming = false }
}

/** The name offered for a new area: "Area 1", or the next number no saved area already uses. */
@androidx.compose.runtime.Composable
private fun defaultAreaName(c: CoverageSweepController): String {
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    return androidx.compose.runtime.remember(c.ui.areas) { AreaNames.nextDefault(c.ui.areas.map { it.name }) { res.getString(R.string.ft_cov_default_name, it) } }
}
