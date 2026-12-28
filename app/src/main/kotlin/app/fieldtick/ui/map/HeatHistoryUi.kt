package app.fieldtick.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.data.HeatBox
import app.fieldtick.data.HeatFilter
import app.fieldtick.data.HeatHistoryRepository
import app.fieldtick.live.LiveFormat
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.FindShape
import app.fieldtick.map.FindStyle
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.HeatHistoryPrefs
import app.fieldtick.map.HeatRamp
import app.fieldtick.map.HeatSessionChoice
import app.fieldtick.map.HeatDetectorChoice
import app.fieldtick.map.HeatStat
import app.fieldtick.map.HistoryHeat
import app.fieldtick.map.HistoryHeatCell
import app.fieldtick.map.HistoryHeatSource
import app.fieldtick.map.MapBand
import app.fieldtick.map.MapFind
import app.fieldtick.data.heat.HeatTiles
import app.fieldtick.model.DoseRateUnit
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

private const val NBSP = "\u00A0"
private const val DAY_MS = 86_400_000L

/** The filter the user's heat-map choices mean at [nowMs] (a pure function, unit-tested). */
internal fun HeatHistoryPrefs.toFilter(nowMs: Long): HeatFilter = HeatFilter(
    fromMs = if (rangeDays > 0) nowMs - rangeDays * DAY_MS else null,
    deviceKey = deviceKey,
    sessionIds = sessionIds.takeIf { it.isNotEmpty() },
)

/** Sessions the heat-map filter offers: every session with samples, newest first (as [summaries] come). */
internal fun heatSessionChoices(summaries: List<app.fieldtick.data.db.SessionSummary>): List<HeatSessionChoice> =
    summaries.filter { it.session.sampleCount > 0 }.map {
        HeatSessionChoice(it.session.id, it.session.name, it.session.startWallMs, it.session.sampleCount)
    }

/**
 * The sessions list changes for the heat-map filter only when a session appears, goes, is renamed or ends; the sample count
 * of a recording session (rewritten every recorder flush, i.e. every ~2 s) alone does not count, so the whole Map screen is
 * not recomposed every flush while the heat map is on. [ongoing] = ids of sessions still recording.
 */
internal fun sameHeatSessionChoices(a: List<HeatSessionChoice>, b: List<HeatSessionChoice>, ongoing: Set<Long>): Boolean =
    a.size == b.size && a.indices.all { i ->
        val x = a[i]
        val y = b[i]
        x.id == y.id && x.title == y.title && x.startWallMs == y.startWallMs && (x.samples == y.samples || x.id in ongoing)
    }

/**
 * Feeds the heat-map plugin from the database: brings the derived cell cache up to date (cheap when
 * nothing is new; the first call after an update or restore indexes the samples once) and reads the
 * viewport, a quarter wider on every side so small pans need no reload.
 */
internal class DataHistoryHeatSource(
    private val repoProvider: suspend () -> HeatHistoryRepository,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : HistoryHeatSource {
    override suspend fun load(viewport: GeoBounds, zoom: Double, prefs: HeatHistoryPrefs): HistoryHeat {
        val repo = repoProvider()
        repo.catchUp()
        val dLat = (viewport.north - viewport.south) * 0.25
        val dLon = (viewport.east - viewport.west) * 0.25
        val box = HeatBox(
            (viewport.south - dLat).coerceAtLeast(-HeatTiles.MAX_LAT),
            (viewport.west - dLon).coerceAtLeast(-180.0),
            (viewport.north + dLat).coerceAtMost(HeatTiles.MAX_LAT),
            (viewport.east + dLon).coerceAtMost(180.0),
        )
        val result = repo.query(box, zoom, prefs.toFilter(nowMs()))
        val cells = result.cells.map {
            HistoryHeatCell(GeoBounds(it.south, it.west, it.north, it.east), it.n, it.meanDose, it.maxDose)
        }
        return HistoryHeat(cells, HeatTiles.cellMeters(result.z, viewport.center.lat), result.truncated)
    }
}

/** What the heat-map layer is doing, for the legend. */
internal enum class HeatStatus { IDLE, UPDATING, EMPTY }

/** Options under the heat-map switch in the layers sheet. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HeatHistoryOptions(
    prefs: HeatHistoryPrefs,
    onPrefs: (HeatHistoryPrefs) -> Unit,
    sessions: List<HeatSessionChoice>,
    detectors: List<HeatDetectorChoice>,
    /** Applied to the map at once while the opacity slider is dragged (the pref is written on release). */
    onLiveOpacity: (Float) -> Unit = {},
) {
    var picking by remember { mutableStateOf(false) }
    Column(Modifier.padding(start = 74.dp, end = 20.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OptionTitle(stringResource(R.string.ft_map_history_stat_title))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((stat, label) in listOf(HeatStat.MAX to R.string.ft_map_history_stat_max, HeatStat.MEAN to R.string.ft_map_history_stat_mean)) {
                FilterChip(prefs.stat == stat, { onPrefs(prefs.copy(stat = stat)) }, { Text(stringResource(label)) })
            }
        }
        OptionTitle(stringResource(R.string.ft_map_history_range_title))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (days in HeatHistoryPrefs.RANGES_DAYS) {
                FilterChip(prefs.rangeDays == days, { onPrefs(prefs.copy(rangeDays = days)) }, { Text(stringResource(rangeLabel(days))) })
            }
        }
        if (detectors.size > 1) {
            OptionTitle(stringResource(R.string.ft_map_history_detector_title))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(prefs.deviceKey == null, { onPrefs(prefs.copy(deviceKey = null)) }, { Text(stringResource(R.string.ft_map_history_detector_all)) })
                for (d in detectors) {
                    FilterChip(prefs.deviceKey == d.key, { onPrefs(prefs.copy(deviceKey = d.key)) }, { Text(d.title, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                }
            }
        }
        if (sessions.isNotEmpty()) {
            OptionTitle(stringResource(R.string.ft_map_history_sessions_title))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(prefs.sessionIds.isEmpty(), { onPrefs(prefs.copy(sessionIds = emptySet())) }, { Text(stringResource(R.string.ft_map_history_sessions_all)) })
                FilterChip(
                    prefs.sessionIds.isNotEmpty(), { picking = true },
                    {
                        Text(
                            if (prefs.sessionIds.isEmpty()) stringResource(R.string.ft_map_history_sessions_pick)
                            else stringResource(R.string.ft_map_history_sessions_some, prefs.sessionIds.size),
                        )
                    },
                )
            }
        }
        // The slider is driven locally while dragging; the persisted pref is written once, on release.
        var dragging by remember { mutableStateOf<Float?>(null) }
        val shown = dragging ?: prefs.opacity
        val percent = (shown * 100).roundToInt()
        val sliderLabel = stringResource(R.string.ft_map_history_opacity_label)
        Text(stringResource(R.string.ft_map_history_opacity, percent), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(
            value = shown,
            onValueChange = { dragging = it; onLiveOpacity(it) },
            onValueChangeFinished = { dragging?.let { onPrefs(prefs.copy(opacity = it)) }; dragging = null },
            valueRange = HeatHistoryPrefs.MIN_OPACITY..1f,
            modifier = Modifier.semantics { contentDescription = sliderLabel; stateDescription = "$percent\u00A0%" },
        )
    }
    if (picking) SessionPicker(prefs.sessionIds, sessions, onDone = { onPrefs(prefs.copy(sessionIds = it)); picking = false }, onDismiss = { picking = false })
}

private fun rangeLabel(days: Int): Int = when (days) {
    7 -> R.string.ft_map_history_range_7
    30 -> R.string.ft_map_history_range_30
    90 -> R.string.ft_map_history_range_90
    365 -> R.string.ft_map_history_range_365
    else -> R.string.ft_map_history_range_all
}

@Composable
private fun OptionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun SessionPicker(
    selected: Set<Long>,
    sessions: List<HeatSessionChoice>,
    onDone: (Set<Long>) -> Unit,
    onDismiss: () -> Unit,
) {
    var chosen by remember { mutableStateOf(selected) }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ft_map_history_sessions_pick)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(sessions, key = { it.id }) { s ->
                    val on = s.id in chosen
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(value = on, role = Role.Checkbox) { v -> chosen = if (v) chosen + s.id else chosen - s.id },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = on, onCheckedChange = null)
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(s.title.ifBlank { fmt.format(Date(s.startWallMs)) }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                stringResource(R.string.ft_map_history_sessions_item, fmt.format(Date(s.startWallMs)), s.samples),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { FtDialogConfirmButton(onClick = { onDone(chosen) }) { Text(stringResource(R.string.ft_map_history_sessions_done)) } },
        dismissButton = { FtDialogDismissButton(onClick = { onDone(emptySet()) }) { Text(stringResource(R.string.ft_map_history_sessions_clear)) } },
    )
}

/** Legend of the Map tab's survey history heat map: the colour ramp with the user's thresholds in the user's unit. */
@Composable
internal fun MapLegendCard(
    stat: HeatStat,
    status: HeatStatus,
    scale: DoseColorScale,
    unit: DoseRateUnit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        HeatLegendContent(stat, status, scale, unit, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
    }
}

/** The ramp, its ticks and the status line of the heat legend, without a card around it (the on-map Legend card embeds it). */
@Composable
internal fun HeatLegendContent(
    stat: HeatStat,
    status: HeatStatus,
    scale: DoseColorScale,
    unit: DoseRateUnit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalConfiguration.current.locales[0]
    val ticks = HeatRamp.ticks(scale)
    val labels = ticks.map { LiveFormat.doseRate(it.microSvH, unit, locale) }
    val title = stringResource(if (stat == HeatStat.MAX) R.string.ft_map_history_legend_max else R.string.ft_map_history_legend_mean, unit.label)
    val desc = stringResource(R.string.ft_map_history_legend_desc, labels.joinToString(", ") { it + NBSP + unit.label })
    Column(
        modifier.semantics(mergeDescendants = true) { contentDescription = "$title. $desc" },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Box(
            Modifier
                .fillMaxWidth()
                .height(12.dp)
                .background(Brush.horizontalGradient(HeatRamp.STOPS.map { Color(it) }), RoundedCornerShape(6.dp)),
        )
        Box(Modifier.fillMaxWidth()) {
            ticks.forEachIndexed { i, t ->
                Text(labels[i], style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(BiasAlignment(2f * t.fraction - 1f, 0f)))
            }
        }
        when (status) {
            HeatStatus.UPDATING -> Text(stringResource(R.string.ft_map_history_updating), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HeatStatus.EMPTY -> Text(stringResource(R.string.ft_map_history_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HeatStatus.IDLE -> Unit
        }
    }
}

/** The find-marker shapes with their alarm-band names (under the "My finds" switch in the layers sheet). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FindShapeLegend(modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (band in MapBand.entries) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FindShapeGlyph(FindStyle.shape(band), Color(HeatRamp.colorAt(band.ordinal.toDouble() / MapBand.DANGER.ordinal)), Modifier.size(18.dp))
                Spacer(Modifier.size(4.dp))
                Text(stringResource(bandLabel(band)), style = MaterialTheme.typography.labelMedium)
            }
        }
        // Finds without any dose rate are drawn as a hollow grey ring, so the legend shows it too.
        Row(verticalAlignment = Alignment.CenterVertically) {
            FindShapeGlyph(FindShape.UNMEASURED, Color(FindStyle.UNMEASURED_ARGB), Modifier.size(18.dp))
            Spacer(Modifier.size(4.dp))
            Text(stringResource(R.string.ft_map_find_unmeasured), style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun bandLabel(band: MapBand): Int = when (band) {
    MapBand.CALM -> R.string.ft_map_find_band_calm
    MapBand.ELEVATED -> R.string.ft_map_find_band_elevated
    MapBand.NOTICE -> R.string.ft_map_find_band_notice
    MapBand.WARNING -> R.string.ft_map_find_band_warning
    MapBand.DANGER -> R.string.ft_map_find_band_danger
}

/** The marker of a find as drawn on the map (same geometry as the map's pre-rendered images). */
@Composable
internal fun FindShapeGlyph(shape: FindShape, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val path = shapePath(shape, size.minDimension)
        if (shape == FindShape.UNMEASURED) {
            drawPath(path, Color.White.copy(alpha = 0.8f))
            drawPath(path, Color.Black.copy(alpha = 0.6f), style = Stroke(width = size.minDimension * 0.14f))
            drawPath(path, color, style = Stroke(width = size.minDimension * 0.08f))
            return@Canvas
        }
        drawPath(path, Color.Black.copy(alpha = 0.6f), style = Stroke(width = size.minDimension * 0.17f, join = StrokeJoin.Round))
        drawPath(path, Color.White, style = Stroke(width = size.minDimension * 0.11f, join = StrokeJoin.Round))
        drawPath(path, color)
    }
}

private fun DrawScope.shapePath(shape: FindShape, s: Float): Path {
    val c = Offset(s / 2f, s / 2f)
    val r = s * 0.3f
    return Path().apply {
        when (shape) {
            FindShape.CIRCLE, FindShape.UNMEASURED -> addOval(androidx.compose.ui.geometry.Rect(c.x - r, c.y - r, c.x + r, c.y + r))
            FindShape.DIAMOND -> { val d = r * 1.2f; moveTo(c.x, c.y - d); lineTo(c.x + d, c.y); lineTo(c.x, c.y + d); lineTo(c.x - d, c.y); close() }
            FindShape.SQUARE -> addRect(androidx.compose.ui.geometry.Rect(c.x - r * 0.9f, c.y - r * 0.9f, c.x + r * 0.9f, c.y + r * 0.9f))
            FindShape.TRIANGLE -> { val d = r * 1.25f; moveTo(c.x, c.y - d); lineTo(c.x + d * 0.98f, c.y + d * 0.72f); lineTo(c.x - d * 0.98f, c.y + d * 0.72f); close() }
            FindShape.STAR -> {
                val outer = r * 1.35f
                val inner = outer * 0.48f
                for (i in 0 until 10) {
                    val rad = if (i % 2 == 0) outer else inner
                    val a = Math.toRadians(-90.0 + i * 36.0)
                    val x = (c.x + rad * Math.cos(a)).toFloat()
                    val y = (c.y + rad * Math.sin(a)).toFloat()
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
        }
    }
}

/** Callout of a tapped find: value with unit, date, and "Open" for the full record. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FindCallout(
    find: MapFind,
    scale: DoseColorScale,
    unit: DoseRateUnit,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigate: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
) {
    val locale = LocalConfiguration.current.locales[0]
    val band = FindStyle.band(find, scale)
    val value = find.doseRateMicroSvH?.let { LiveFormat.doseRateText(it, unit, locale) }
        ?: stringResource(R.string.ft_map_find_callout_no_dose)
    val date = find.wallMs?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(it)) }
    val unmeasured = FindStyle.isUnmeasured(find)
    // Nothing measured, nothing to rate: only "Dose rate not recorded", never a level such as "Normal".
    val headline = if (unmeasured) value else "$value · ${stringResource(bandLabel(band))}"
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                FindShapeGlyph(FindStyle.shapeOf(find, scale), Color(FindStyle.colorArgb(find, scale)), Modifier.size(40.dp))
                Spacer(Modifier.size(12.dp))
                Column(
                    Modifier.weight(1f).semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(find.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(headline, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    if (date != null) Text(date, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.Close, stringResource(R.string.ft_map_find_callout_close)) }
            }
            // Actions are pill buttons under the text, so the value and title keep the full width at any font scale.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (onNavigate != null) FilledTonalButton(onClick = onNavigate) { Text(stringResource(R.string.ft_nav_to)) }
                Button(onClick = onOpen) { Text(stringResource(R.string.ft_map_find_callout_open)) }
                if (onShare != null) IconButton(onClick = onShare, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.Share, stringResource(R.string.geo_share_cd)) }
            }
        }
    }
}
