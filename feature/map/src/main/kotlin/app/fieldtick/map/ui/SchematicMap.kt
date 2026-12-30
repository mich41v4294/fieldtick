package app.fieldtick.map.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.map.MapPalette
import app.fieldtick.designsystem.drawTopoBackdrop
import app.fieldtick.designsystem.levelColor
import app.fieldtick.designsystem.topoColorsFrom
import app.fieldtick.map.DetectorLastKnown
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.HeatCell
import app.fieldtick.map.IncrementalHeatGrid
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.map.OverlayGeoJson
import app.fieldtick.map.toBand
import app.fieldtick.model.AlarmLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/**
 * True = [SchematicMap] draws a decorative, invented topographic background
 * ([app.fieldtick.designsystem.drawTopoBackdrop]) instead of the plain grid. Only for previews and
 * README screenshots; never set in the app, where a fake terrain could be mistaken for a real map.
 */
val LocalSchematicTopoBackdrop = androidx.compose.runtime.staticCompositionLocalOf { false }

/**
 * Canvas rendering of the overlays without a base map: used for Compose previews (MapView cannot
 * run there) and as a graceful fallback if the map engine fails to start.
 *
 * @param onTrackClick a tap near the drawn track reports the sample closest to the tap, matching
 *   the [SurveyMap] track tap target on the real map; null keeps the track a pure drawing.
 */
@Composable
internal fun SchematicMap(
    track: List<MapTrackPoint>,
    heatCells: List<HeatCell>,
    finds: List<MapFind>,
    position: MapPosition?,
    selectedFindId: String?,
    detector: DetectorLastKnown?,
    scale: DoseColorScale,
    modifier: Modifier = Modifier,
    note: String? = null,
    plugins: List<MapOverlayPlugin.Schematic> = emptyList(),
    onTrackClick: ((MapTrackPoint) -> Unit)? = null,
) {
    val bg = MaterialTheme.colorScheme.surfaceContainerHighest
    val grid = MaterialTheme.colorScheme.outlineVariant
    val outline = MaterialTheme.colorScheme.surface
    val primary = MaterialTheme.colorScheme.primary
    val topo = if (LocalSchematicTopoBackdrop.current) topoColorsFrom(MaterialTheme.colorScheme) else null
    val tapRadiusPx = 24f * LocalDensity.current.density
    Box(
        modifier.then(
            if (onTrackClick == null || track.isEmpty()) Modifier
            else Modifier.pointerInput(track, heatCells, finds, position, detector, plugins, onTrackClick) {
                // Hit test on the same projection the canvas draws with, so a tap lands where the
                // track is drawn; the nearest sample within the tap radius is reported.
                detectTapGestures { tap ->
                    val proj = schematicProjection(
                        size.width.toFloat(), size.height.toFloat(),
                        schematicPoints(track, heatCells, finds, position, detector, plugins),
                    )
                    val hit = proj?.let { p ->
                        track.map { it to (p.of(it.lat, it.lon) - tap).getDistance() }
                            .minByOrNull { it.second }
                            ?.takeIf { it.second <= tapRadiusPx }
                            ?.first
                    }
                    if (hit != null) onTrackClick(hit)
                }
            },
        ).background(bg),
    ) {
        val lostColor = levelColor(AlarmLevel.CONNECTION_LOST)
        Canvas(Modifier.matchParentSize()) {
            val proj = schematicProjection(size.width, size.height, schematicPoints(track, heatCells, finds, position, detector, plugins)) ?: return@Canvas
            val p = proj::of
            if (topo != null) {
                drawTopoBackdrop(topo)
            } else {
                for (i in 1..5) {
                    drawLine(grid, Offset(size.width * i / 6, 0f), Offset(size.width * i / 6, size.height), 1f)
                    drawLine(grid, Offset(0f, size.height * i / 6), Offset(size.width, size.height * i / 6), 1f)
                }
            }
            for (c in heatCells) {
                val tl = p(c.bounds.north, c.bounds.west)
                val br = p(c.bounds.south, c.bounds.east)
                drawRect(
                    Color(scale.heatColorArgb(c.meanDoseRateMicroSvH)),
                    topLeft = tl,
                    size = Size(br.x - tl.x, br.y - tl.y),
                    alpha = OverlayGeoJson.heatOpacity(c.sampleCount).toFloat(),
                )
            }
            for (i in 1 until track.size) {
                val a = track[i - 1]
                val c = track[i]
                drawLine(
                    Color(scale.colorArgb(scale.band(c.doseRateMicroSvH, c.level))),
                    p(a.lat, a.lon), p(c.lat, c.lon), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round,
                )
            }
            // Plugin content sits between the heat grid and the user's own track/finds (as on the real map).
            drawPluginSchematics(plugins, p, outline, primary)
            for (f in finds) {
                val band = maxOf(f.doseRateMicroSvH?.let { scale.band(it) } ?: f.level.toBand(), f.level.toBand())
                val color = Color(scale.colorArgb(band))
                val sel = f.id == selectedFindId
                if (sel) drawCircle(color.copy(alpha = 0.3f), 20.dp.toPx(), p(f.lat, f.lon))
                drawCircle(Color.White, (if (sel) 15 else 12).dp.toPx(), p(f.lat, f.lon))
                drawCircle(color, (if (sel) 12 else 9).dp.toPx(), p(f.lat, f.lon))
            }
            detector?.let {
                drawCircle(Color.White, 14.dp.toPx(), p(it.lat, it.lon))
                drawCircle(lostColor, 11.dp.toPx(), p(it.lat, it.lon))
            }
            position?.let {
                val c = p(it.lat, it.lon)
                val accPx = (it.accuracyM / app.fieldtick.geo.Geo.METERS_PER_DEG_LAT * proj.scale).toFloat()
                drawCircle(Color(MapPalette.withAlpha(MapPalette.POSITION, 0x22)), accPx, c)
                drawCircle(Color(MapPalette.withAlpha(MapPalette.POSITION, 0x66)), accPx, c, style = Stroke(1.dp.toPx()))
                drawCircle(Color.White, 11.dp.toPx(), c)
                drawCircle(Color(if (it.stale) MapPalette.POSITION_STALE else MapPalette.POSITION), 8.dp.toPx(), c)
            }
        }
        if (note != null) {
            Text(note, style = MaterialTheme.typography.labelMedium, modifier = Modifier.align(Alignment.TopCenter).padding(16.dp))
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private val heatWorker = Dispatchers.Default.limitedParallelism(1)

/**
 * Every geographic point the schematic projection fits: the track, heat cell centres, finds, the
 * position, the detector and any plugin content. The canvas drawing and the track hit test share
 * it, so a tap lands where the track is drawn.
 */
internal fun schematicPoints(
    track: List<MapTrackPoint>,
    heatCells: List<HeatCell>,
    finds: List<MapFind>,
    position: MapPosition?,
    detector: DetectorLastKnown?,
    plugins: List<MapOverlayPlugin.Schematic>,
): List<LatLon> = buildList {
    track.forEach { add(LatLon(it.lat, it.lon)) }
    heatCells.forEach { add(it.bounds.center) }
    finds.forEach { add(LatLon(it.lat, it.lon)) }
    position?.let { add(LatLon(it.lat, it.lon)) }
    detector?.let { add(LatLon(it.lat, it.lon)) }
    plugins.forEach { pl -> pl.marks.forEach { add(it.at) }; pl.lines.forEach { l -> addAll(l.points) } }
}

/**
 * The schematic screen mapping: fits [pts] into [width]×[height] keeping their aspect ratio,
 * centred, with a 15 m frame around a degenerate (single-spot) input. Null when no point is valid.
 */
internal fun schematicProjection(width: Float, height: Float, pts: List<LatLon>): SchematicProjection? {
    val b = GeoBounds.of(pts)?.expandedBy(15.0) ?: return null
    val sx = width / max(b.east - b.west, 1e-9)
    val sy = height / max(b.north - b.south, 1e-9)
    val s = min(sx, sy)
    val ox = (width - (b.east - b.west) * s) / 2
    val oy = (height - (b.north - b.south) * s) / 2
    return SchematicProjection(b, s, ox, oy)
}

/** Screen position of a geographic point under [schematicProjection]; [scale] is px per degree. */
internal class SchematicProjection(val bounds: GeoBounds, val scale: Double, private val ox: Double, private val oy: Double) {
    fun of(lat: Double, lon: Double): Offset =
        Offset(((lon - bounds.west) * scale + ox).toFloat(), ((bounds.north - lat) * scale + oy).toFloat())
}

/**
 * Bins [track] into a heat grid incrementally (only new points are processed) off the main
 * thread, publishing a new snapshot at most every [minIntervalMs]. Cell keys are stable across
 * sessions ([app.fieldtick.map.HeatCellKey]).
 */
@Composable
fun rememberHeatCells(track: List<MapTrackPoint>, cellMeters: Int, minIntervalMs: Long = 2_000): List<HeatCell> {
    val grid = remember { IncrementalHeatGrid(cellMeters.toDouble()) }
    var cells by remember { mutableStateOf<List<HeatCell>>(emptyList()) }
    var lastPublish by remember { mutableLongStateOf(0L) }
    // What was last published (aggregator instance + version). Publishing is driven by this rather
    // than by update()'s return value, so a run cancelled during its throttle delay is caught up
    // by the next run even if that one adds no points.
    val published = remember { arrayOfNulls<Any>(2) }
    LaunchedEffect(track, cellMeters) {
        val (agg, version) = withContext(heatWorker) {
            grid.update(track, cellMeters.toDouble())
            grid.aggregator to grid.aggregator.version
        }
        if (published[0] === agg && published[1] == version) return@LaunchedEffect
        val wait = lastPublish + minIntervalMs - System.currentTimeMillis()
        if (wait > 0 && agg.size > 0) delay(wait) // cancelled if a newer track arrives; that run publishes
        val (a, snap, v) = withContext(heatWorker) { grid.aggregator.let { Triple(it, it.snapshot(), it.version) } }
        cells = snap
        published[0] = a
        published[1] = v
        lastPublish = System.currentTimeMillis()
    }
    return cells
}

/**
 * Stroke widths (casing, colour line) of a plugin line in the schematic renderer. The selected
 * route is clearly thicker than the unselected ones (which stay readable); the casing is always
 * wider than the colour line so every route keeps its outline. Mirrors the MapLibre route widths
 * (`CommunityMapPlugin.routeWidth`: selected 7→14 px vs normal 2.5→6.5 px at walking zoom).
 */
internal fun schematicLineStrokes(selected: Boolean): Pair<Dp, Dp> =
    if (selected) 15.dp to 10.dp else 7.dp to 4.dp

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPluginSchematics(
    plugins: List<MapOverlayPlugin.Schematic>,
    p: (Double, Double) -> Offset,
    outline: Color,
    primary: Color,
) {
    for (pl in plugins) {
        for (l in pl.lines) {
            val dash = if (l.dashed) PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 6.dp.toPx()), 0f) else null
            val (casingWidth, lineWidth) = schematicLineStrokes(l.selected)
            for (i in 1 until l.points.size) {
                val a = p(l.points[i - 1].lat, l.points[i - 1].lon)
                val b = p(l.points[i].lat, l.points[i].lon)
                drawLine(outline, a, b, strokeWidth = casingWidth.toPx(), cap = StrokeCap.Round, pathEffect = dash)
                drawLine(Color(l.argb.getOrElse(i) { l.argb.lastOrNull() ?: 0xFF888888.toInt() }), a, b, strokeWidth = lineWidth.toPx(), cap = StrokeCap.Round, pathEffect = dash)
            }
        }
        for (m in pl.marks) {
            val c = p(m.at.lat, m.at.lon)
            val color = Color(m.argb)
            if (m.selected) {
                drawCircle(primary.copy(alpha = 0.22f), 22.dp.toPx(), c)
                drawCircle(primary, 22.dp.toPx(), c, style = Stroke(2.5.dp.toPx()))
            }
            when (m.shape) {
                MapOverlayPlugin.Shape.CIRCLE -> {
                    val r = if (m.count > 1) (13 + kotlin.math.min(10, m.count / 4)).dp.toPx() else 8.dp.toPx()
                    drawCircle(outline, r + 2.dp.toPx(), c)
                    drawCircle(color, r, c)
                }
                MapOverlayPlugin.Shape.DIAMOND -> {
                    val r = 10.dp.toPx()
                    val o = r + 2.5.dp.toPx()
                    fun diamond(rr: Float) = androidx.compose.ui.graphics.Path().apply {
                        moveTo(c.x, c.y - rr); lineTo(c.x + rr, c.y); lineTo(c.x, c.y + rr); lineTo(c.x - rr, c.y); close()
                    }
                    drawPath(diamond(o), outline)
                    drawPath(diamond(r), color)
                }
                MapOverlayPlugin.Shape.HEXAGON -> {
                    val r = 10.dp.toPx()
                    val o = r + 2.5.dp.toPx()
                    fun hexagon(rr: Float) = androidx.compose.ui.graphics.Path().apply {
                        for (k in 0 until 6) {
                            val a = Math.toRadians(-90.0 + 60.0 * k)
                            val x = c.x + rr * kotlin.math.cos(a).toFloat()
                            val y = c.y + rr * kotlin.math.sin(a).toFloat()
                            if (k == 0) moveTo(x, y) else lineTo(x, y)
                        }
                        close()
                    }
                    drawPath(hexagon(o), outline)
                    drawPath(hexagon(r), color)
                }
                MapOverlayPlugin.Shape.SQUARE -> {
                    val r = 9.dp.toPx()
                    val o = r + 2.5.dp.toPx()
                    drawRoundRect(outline, Offset(c.x - o, c.y - o), Size(2 * o, 2 * o), androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
                    drawRoundRect(color, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r), androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
                }
            }
        }
    }
}
