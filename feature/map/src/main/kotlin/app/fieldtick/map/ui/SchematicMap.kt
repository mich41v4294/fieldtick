package app.fieldtick.map.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/**
 * Canvas rendering of the overlays without a base map: used for Compose previews (MapView cannot
 * run there) and as a graceful fallback if the map engine fails to start.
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
) {
    val bg = MaterialTheme.colorScheme.surfaceContainerHighest
    val grid = MaterialTheme.colorScheme.outlineVariant
    Box(modifier.background(bg)) {
        Canvas(Modifier.matchParentSize()) {
            val pts = buildList {
                track.forEach { add(LatLon(it.lat, it.lon)) }
                heatCells.forEach { add(it.bounds.center) }
                finds.forEach { add(LatLon(it.lat, it.lon)) }
                position?.let { add(LatLon(it.lat, it.lon)) }
                detector?.let { add(LatLon(it.lat, it.lon)) }
            }
            val b = GeoBounds.of(pts)?.expandedBy(15.0) ?: return@Canvas
            val sx = size.width / max(b.east - b.west, 1e-9)
            val sy = size.height / max(b.north - b.south, 1e-9)
            val s = min(sx, sy)
            val ox = (size.width - (b.east - b.west) * s) / 2
            val oy = (size.height - (b.north - b.south) * s) / 2
            fun p(lat: Double, lon: Double) = Offset(((lon - b.west) * s + ox).toFloat(), ((b.north - lat) * s + oy).toFloat())
            for (i in 1..5) {
                drawLine(grid, Offset(size.width * i / 6, 0f), Offset(size.width * i / 6, size.height), 1f)
                drawLine(grid, Offset(0f, size.height * i / 6), Offset(size.width, size.height * i / 6), 1f)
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
                drawCircle(Color(0xFF6A1B9A), 11.dp.toPx(), p(it.lat, it.lon))
            }
            position?.let {
                val c = p(it.lat, it.lon)
                val accPx = (it.accuracyM / 111_320.0 * s).toFloat()
                drawCircle(Color(0x221A73E8), accPx, c)
                drawCircle(Color(0x661A73E8), accPx, c, style = Stroke(1.dp.toPx()))
                drawCircle(Color.White, 11.dp.toPx(), c)
                drawCircle(if (it.stale) Color(0xFF80868B) else Color(0xFF1A73E8), 8.dp.toPx(), c)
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
