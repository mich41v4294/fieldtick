package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.designsystem.FtAlpha
import app.fieldtick.designsystem.FtFilterChip
import app.fieldtick.designsystem.FtSwitch
import app.fieldtick.designsystem.FtSlider
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.map.GeoMath
import app.fieldtick.model.coverage.SweepMode
import kotlin.math.roundToInt

/** "40 min" / "1 h 35 min". */
@Composable
internal fun minutesText(min: Int): String =
    if (min < 90) stringResource(R.string.ft_cov_minutes, SweepPlanning.roundMinutes(min))
    else stringResource(R.string.ft_cov_hours_minutes, min / 60, ((min % 60 + 2) / 5) * 5 % 60)

@Composable
private fun modeLabel(m: SweepMode): String = stringResource(
    when (m) {
        SweepMode.AUTO -> R.string.ft_cov_mode_auto
        SweepMode.STRAIGHT -> R.string.ft_cov_mode_straight
        SweepMode.ALONG_SLOPE -> R.string.ft_cov_mode_slope
        SweepMode.FOLLOW_CONTOURS -> R.string.ft_cov_mode_contours
    },
)

/** Name of the elevation source being asked: the terrain module's label, `terrarium` for the coarse worldwide tiles. */
@Composable
private fun sourceLabel(raw: String): String = if (raw == "terrarium") stringResource(R.string.ft_terrain_coarse) else raw

@Composable
private fun modeHint(m: SweepMode): String = stringResource(
    when (m) {
        SweepMode.AUTO -> R.string.ft_cov_mode_auto_hint
        SweepMode.STRAIGHT -> R.string.ft_cov_mode_straight_hint
        SweepMode.ALONG_SLOPE -> R.string.ft_cov_mode_slope_hint
        SweepMode.FOLLOW_CONTOURS -> R.string.ft_cov_mode_contours_hint
    },
)

/**
 * The plan preview before Start. The lines are on the map above this card; here: line style (disabled with the reason when
 * the elevation data is missing, with "Get elevation"), spacing, direction (or drag the handle on the map), the numbers, and
 * whether ground that is already covered counts.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlanCard(c: CoverageSweepController, p: PlanUi, modifier: Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    // The expanded options scroll inside this height (QA pass 1: at 55 % plus the action row they covered the map, so the
    // direction handle the hint tells to drag was out of reach); 40 % leaves a band of map above the card.
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.40f).dp
    val comp = p.computation
    val preview = comp?.preview
    val opts = p.options
    val inOuting = c.ui.inOuting
    val dirOffHint = stringResource(R.string.ft_cov_dir_off_hint)
    // Partial sheet: the peek (summary and Start) leaves the planned lines on the map visible; the options open on drag or the arrow.
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    ToolCard(modifier.sheetDrag { expanded = it }) {
        // weight(fill = false): the action row below is measured first, so Start stays on screen however tall the options are.
        Column(Modifier.weight(1f, fill = false).heightIn(max = maxH).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ft_cov_plan_title, p.areaName), style = MaterialTheme.typography.titleMedium, maxLines = 2, modifier = Modifier.weight(1f))
                SheetToggle(expanded) { expanded = it }
            }
            val summary = when {
                preview != null -> stringResource(
                    R.string.ft_cov_plan_summary, preview.plan.lines.size, GeoMath.formatDistance(preview.plan.totalLengthM, locale), minutesText(preview.minutes),
                )
                p.computing -> stringResource(R.string.ft_cov_plan_computing)
                else -> stringResource(R.string.ft_cov_failed)
            }
            Text(summary, style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (preview != null && preview.coveredLines > 0) {
                Text(stringResource(R.string.ft_cov_plan_covered, preview.coveredLines, preview.plan.lines.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (expanded) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HorizontalDivider()
            Text(stringResource(R.string.ft_cov_mode), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in comp?.choices ?: listOf(app.fieldtick.ui.map.ModeChoice(SweepMode.AUTO, true))) {
                    val chosen = opts.mode == choice.mode
                    val label = modeLabel(choice.mode)
                    val reason = choice.reason?.let { r ->
                        stringResource(
                            when (r) {
                                ModeReason.NO_ELEVATION -> R.string.ft_cov_reason_no_elevation
                                ModeReason.TOO_BIG_FOR_GROUP -> R.string.ft_cov_reason_too_big
                                ModeReason.FAILED -> R.string.ft_cov_reason_failed
                            },
                        )
                    }
                    FtFilterChip(
                        selected = chosen,
                        onClick = { c.setPlanMode(choice.mode) },
                        enabled = choice.available,
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { if (reason != null) stateDescription = reason },
                    )
                }
            }
            Text(modeHint(opts.mode), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            comp?.choices?.firstOrNull { !it.available && it.reason != null }?.let { blocked ->
                if (blocked.reason == ModeReason.NO_ELEVATION) {
                    Text(stringResource(R.string.ft_cov_reason_no_elevation), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                } else if (blocked.reason == ModeReason.TOO_BIG_FOR_GROUP) {
                    Text(stringResource(R.string.ft_cov_reason_too_big), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                }
            }
            // Also offered when only the rim altitudes of a walked boundary are there: a model of the whole area is better.
            if (comp?.choices?.any { it.reason == ModeReason.NO_ELEVATION } == true || p.terrain.info?.kind == app.fieldtick.model.terrain.TerrainKind.WALKS) {
                FtTonalButton(onClick = c::fetchElevation, enabled = !p.fetching, modifier = Modifier.heightIn(min = 56.dp)) {
                    Text(
                        when {
                            !p.fetching -> stringResource(R.string.ft_cov_get_elevation)
                            p.fetchProgress != null -> stringResource(R.string.ft_cov_getting_elevation_from, sourceLabel(p.fetchProgress))
                            else -> stringResource(R.string.ft_cov_getting_elevation)
                        },
                    )
                }
            }
            // An offline source failing is not "check the connection": say what actually went wrong, and what the plan uses instead.
            p.fetchFailure?.let { f ->
                Warning(
                    stringResource(
                        when (f) {
                            ElevationFailure.OFFLINE -> R.string.ft_cov_elevation_failed_offline
                            ElevationFailure.NO_DATA -> R.string.ft_cov_elevation_failed_nodata
                            ElevationFailure.TOO_LARGE -> R.string.ft_cov_elevation_failed_large
                            ElevationFailure.NO_WALKS -> R.string.ft_cov_elevation_failed_walks
                        },
                    ),
                )
                if (p.terrain.info?.kind == app.fieldtick.model.terrain.TerrainKind.WALKS) {
                    Text(stringResource(R.string.ft_cov_elevation_fallback_walks), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (p.steepNote && comp?.meanSlopeDeg != null) {
                Text(stringResource(R.string.ft_cov_steep_auto, comp.meanSlopeDeg.roundToInt()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            if (preview?.tooBigForGroup == true) Warning(stringResource(R.string.ft_cov_reason_too_big))
            if (coarseForContours(p.terrain.info, preview?.plan?.mode, p.areaM2)) Warning(stringResource(R.string.ft_cov_elevation_too_coarse))
            p.terrain.info?.let { info ->
                val sourceName = when (info.kind) {
                    app.fieldtick.model.terrain.TerrainKind.NATIONAL -> info.label
                    app.fieldtick.model.terrain.TerrainKind.COARSE -> stringResource(R.string.ft_terrain_coarse)
                    app.fieldtick.model.terrain.TerrainKind.WALKS -> stringResource(R.string.ft_terrain_walks)
                }
                val resolution = stringResource(R.string.ft_cov_meters, formatMeters(info.resolutionM))
                Text(
                    // A downloaded model is kept on the phone for the area: say so, so the user knows the plan works without signal.
                    if (p.terrain.savedOnDevice) stringResource(R.string.ft_cov_elevation_saved, sourceName, resolution)
                    else stringResource(R.string.ft_cov_elevation_source, sourceName, resolution),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Licence credit (CC BY and similar) next to the data it belongs to.
                if (info.attribution.isNotBlank()) {
                    Text(info.attribution, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            comp?.choices?.filter { it.available && it.mode != SweepMode.AUTO }?.forEach { ch ->
                Text(
                    modeLabel(ch.mode) + ": " + stringResource(R.string.ft_cov_mode_stats, ch.lines, GeoMath.formatDistance(ch.lengthM, locale), minutesText(ch.minutes)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
            Stepper(
                title = stringResource(R.string.ft_cov_spacing),
                valueText = stringResource(R.string.ft_cov_meters, formatMeters(if (inOuting) opts.spacingM.roundToInt().toDouble() else opts.spacingM.toDouble())),
                onMinus = { c.setPlanSpacing(if (inOuting) opts.spacingM.roundToInt() - 1f else opts.spacingM - 0.5f) },
                onPlus = { c.setPlanSpacing(if (inOuting) opts.spacingM.roundToInt() + 1f else opts.spacingM + 0.5f) },
            )
            Text(stringResource(R.string.ft_cov_spacing_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // The planner uses the direction only for straight lines (also when Automatic resolves to them): grey it out otherwise.
            val dirOn = directionApplies(opts.mode, preview?.plan?.mode)
            Column {
                Text(stringResource(R.string.ft_cov_direction), style = MaterialTheme.typography.bodyLarge, color = if (dirOn) Color.Unspecified else MaterialTheme.colorScheme.onSurface.copy(alpha = FtAlpha.disabled))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FtFilterChip(opts.bearingDeg == null, { c.setPlanBearing(null) }, { Text(stringResource(R.string.ft_cov_dir_auto)) }, enabled = dirOn, modifier = Modifier.heightIn(min = 48.dp).semantics { if (!dirOn) stateDescription = dirOffHint })
                    FtFilterChip(opts.bearingDeg != null, { c.setPlanBearing(preview?.plan?.bearingDeg?.toFloat() ?: 0f) }, { Text(stringResource(R.string.ft_cov_dir_manual)) }, enabled = dirOn, modifier = Modifier.heightIn(min = 48.dp).semantics { if (!dirOn) stateDescription = dirOffHint })
                }
                if (opts.bearingDeg != null) {
                    val deg = opts.bearingDeg
                    val txt = stringResource(R.string.ft_cov_dir_value, deg.roundToInt())
                    Text(txt, style = MaterialTheme.typography.bodyMedium)
                    FtSlider(
                        value = deg, onValueChange = { c.setPlanBearing((it / 5f).roundToInt() * 5f) }, valueRange = 0f..175f, steps = 34, enabled = dirOn,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        description = txt,
                        valueDescription = if (!dirOn) dirOffHint else null,
                    )
                }
                Text(if (dirOn) stringResource(R.string.ft_cov_dir_drag_hint) else dirOffHint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.ft_cov_count_earlier), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.ft_cov_count_earlier_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FtSwitch(checked = opts.countEarlier, onCheckedChange = { c.setPlanCountEarlier(it) })
            }
            p.coveredPercent?.let { Text(stringResource(R.string.ft_cov_percent_covered, it.roundToInt()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ft_cov_audio), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                FtSwitch(checked = c.ui.audioCues, onCheckedChange = { c.setAudioCues(it) })
            }
            }
            if (inOuting) Text(stringResource(R.string.ft_cov_group_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            if (c.ui.sweepFailed) Warning(stringResource(if (c.ui.sweepTooBig) R.string.ft_cov_reason_too_big else R.string.ft_cov_failed))
        }
        // The actions sit outside the scrolling part, so Start is always on screen however long the options get.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FtSecondaryButton(onClick = c::closePlan, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.ft_cov_back)) }
            Spacer(Modifier.weight(1f))
            FtPrimaryButton(onClick = c::startPlanned, enabled = preview != null && !preview.tooBigForGroup, modifier = Modifier.heightIn(min = 56.dp)) {
                Text(stringResource(if (inOuting) R.string.ft_cov_start_group else R.string.ft_cov_start))
            }
        }
    }
}

