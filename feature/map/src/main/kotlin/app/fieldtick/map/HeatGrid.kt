package app.fieldtick.map

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Identity of a heat-grid cell. A pure function of (lat, lon, cell size) — never of a session
 * origin — so the same rock pile lands in the same cell in every session and on every phone.
 *
 * Grid: rows are [cellMeters] tall in latitude; each row's longitude step is derived from the
 * row-centre latitude, so cells stay ~square at any latitude and keys are deterministic.
 */
data class HeatCellKey(val row: Int, val col: Int, val cellDecimeters: Int) {
    val cellMeters: Double get() = cellDecimeters / 10.0

    fun bounds(): GeoBounds {
        val dLat = dLat(cellMeters)
        val south = row * dLat
        val north = (row + 1) * dLat
        val dLon = dLon(cellMeters, (row + 0.5) * dLat)
        return GeoBounds(south, col * dLon, north, (col + 1) * dLon)
    }

    val center: LatLon get() = bounds().center

    companion object {
        fun dLat(cellMeters: Double): Double = cellMeters / GeoMath.METERS_PER_DEG_LAT

        fun dLon(cellMeters: Double, rowCenterLat: Double): Double =
            cellMeters / (GeoMath.METERS_PER_DEG_LAT * cos(rowCenterLat * PI / 180.0).coerceAtLeast(0.01))

        fun of(lat: Double, lon: Double, cellMeters: Double): HeatCellKey {
            require(cellMeters > 0.0) { "cellMeters must be > 0" }
            val dLat = dLat(cellMeters)
            val row = floor(lat / dLat).toInt()
            val dLon = dLon(cellMeters, (row + 0.5) * dLat)
            val col = floor(lon / dLon).toInt()
            return HeatCellKey(row, col, (cellMeters * 10).roundToInt())
        }
    }
}

/** A rendered heat-grid cell. Colour is derived at render time (background may change). */
data class HeatCell(
    val key: HeatCellKey,
    val bounds: GeoBounds,
    val sampleCount: Int,
    val meanDoseRateMicroSvH: Double,
    val maxDoseRateMicroSvH: Double,
)

/**
 * Incremental heat-grid binning of dose-rate samples.
 *
 * - O(1) per sample, bounded memory: at most [maxCells] cells; when full, the cell updated least
 *   recently is evicted (a 4 h walk at 4 m cells is typically 3–10 k cells, so eviction only
 *   happens on unusually long sessions).
 * - [version] increases on every change so renderers can skip unchanged snapshots.
 *
 * Not thread-safe; confine to one thread (the composable helper uses one coroutine).
 */
class HeatGridAggregator(
    cellMeters: Double,
    val maxCells: Int = 50_000,
) {
    val cellMeters: Double = cellMeters.coerceIn(0.5, 1000.0)

    private class Acc(var count: Int, var sum: Double, var max: Double)

    private val cells = object : LinkedHashMap<HeatCellKey, Acc>(1024, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<HeatCellKey, Acc>?): Boolean = size > maxCells
    }

    var version: Long = 0
        private set

    val size: Int get() = cells.size

    /** Adds one sample; returns its cell key, or null if the sample was rejected (bad coords/value). */
    fun add(lat: Double, lon: Double, doseRateMicroSvH: Double): HeatCellKey? {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -85.0..85.0 || lon !in -180.0..180.0) return null
        if (!doseRateMicroSvH.isFinite() || doseRateMicroSvH < 0) return null
        val key = HeatCellKey.of(lat, lon, cellMeters)
        val acc = cells[key]
        if (acc == null) {
            cells[key] = Acc(1, doseRateMicroSvH, doseRateMicroSvH)
        } else {
            acc.count++
            acc.sum += doseRateMicroSvH
            acc.max = max(acc.max, doseRateMicroSvH)
        }
        version++
        return key
    }

    fun add(p: MapTrackPoint): HeatCellKey? = add(p.lat, p.lon, p.doseRateMicroSvH)

    fun clear() {
        if (cells.isNotEmpty()) version++
        cells.clear()
    }

    fun cell(key: HeatCellKey): HeatCell? = cells[key]?.let { toCell(key, it) }

    /** Snapshot, hottest last so it draws on top. */
    fun snapshot(): List<HeatCell> {
        val out = ArrayList<HeatCell>(cells.size)
        for ((k, a) in cells.entries) out += toCell(k, a)
        out.sortBy { it.meanDoseRateMicroSvH }
        return out
    }

    private fun toCell(k: HeatCellKey, a: Acc) = HeatCell(k, k.bounds(), a.count, a.sum / a.count, a.max)
}

/**
 * Feeds a growing track list into a [HeatGridAggregator] incrementally: only points appended since
 * the last call are binned. A shrunk list, a different first point or a different cell size
 * (= new session / setting change) triggers a rebuild.
 */
class IncrementalHeatGrid(cellMeters: Double, maxCells: Int = 50_000) {
    var aggregator = HeatGridAggregator(cellMeters, maxCells)
        private set
    private var consumed = 0
    private var first: MapTrackPoint? = null

    /** @return true if the grid changed. */
    fun update(points: List<MapTrackPoint>, cellMeters: Double = aggregator.cellMeters): Boolean {
        val reset = cellMeters.coerceIn(0.5, 1000.0) != aggregator.cellMeters ||
            points.size < consumed || (points.isNotEmpty() && first != null && points[0] != first)
        if (reset) {
            aggregator = HeatGridAggregator(cellMeters, aggregator.maxCells)
            consumed = 0
            first = null
        }
        if (points.isEmpty()) {
            val changed = reset
            return changed
        }
        if (first == null) first = points[0]
        val before = aggregator.version
        for (i in consumed until points.size) aggregator.add(points[i])
        consumed = points.size
        return reset || aggregator.version != before
    }
}
