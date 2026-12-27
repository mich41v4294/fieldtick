package app.fieldtick.model.terrain

import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/** One recorded altitude (metres, one consistent source such as one walk's barometer or GNSS altitude). */
data class ElevationSample(val lat: Double, val lon: Double, val altM: Double)

/** Text form `lat,lon,alt;lat,lon,alt;...` stored with a saved area (boundary walk). Bad entries are skipped. */
object ElevationSamplesCodec {
    const val MAX_SAMPLES = 20_000

    fun encode(samples: List<ElevationSample>): String =
        samples.take(MAX_SAMPLES).joinToString(";") { "%.6f,%.6f,%.1f".format(java.util.Locale.ROOT, it.lat, it.lon, it.altM) }

    fun decode(text: String?): List<ElevationSample> {
        if (text.isNullOrBlank()) return emptyList()
        val out = ArrayList<ElevationSample>()
        for (part in text.split(';')) {
            val f = part.split(',')
            if (f.size != 3) continue
            val lat = f[0].toDoubleOrNull() ?: continue
            val lon = f[1].toDoubleOrNull() ?: continue
            val alt = f[2].toDoubleOrNull() ?: continue
            if (lat.isFinite() && lon.isFinite() && alt.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 && alt in -500.0..9000.0) out += ElevationSample(lat, lon, alt)
            if (out.size >= MAX_SAMPLES) break
        }
        return out
    }
}

/**
 * Elevation from the user's own walks, for the places no DEM service covers and nothing was fetched: inverse-distance
 * weighting (power 2, the 12 nearest samples) onto a metre-sized grid over the polygon. Cells farther than
 * [MAX_REACH_M] from every sample stay empty. This is as good as the walks: a boundary walk gives the rim, not the middle of
 * a heap, so the planner treats it as coarse ("from your walks").
 */
object WalkElevation {
    const val MIN_SAMPLES = 8
    const val MAX_REACH_M = 25.0
    private const val NEAREST = 12

    fun grid(samples: List<ElevationSample>, polygon: GeoPolygon, cellM: Double = 5.0): DemGrid? {
        if (samples.size < MIN_SAMPLES || !polygon.isUsable) return null
        val proj = LocalProjection.around(polygon.outer)
        val ring = polygon.outer.map(proj::toPoint)
        var minX = ring.minOf { it.x }
        var maxX = ring.maxOf { it.x }
        var minY = ring.minOf { it.y }
        var maxY = ring.maxOf { it.y }
        val pad = 2 * cellM
        minX -= pad; minY -= pad; maxX += pad; maxY += pad
        val cell = max(cellM, max(maxX - minX, maxY - minY) / DemGrid.MAX_CELLS_PER_SIDE)
        val cols = Math.ceil((maxX - minX) / cell).toInt().coerceAtLeast(2)
        val rows = Math.ceil((maxY - minY) / cell).toInt().coerceAtLeast(2)
        val pts = samples.map { val q = proj.toPoint(app.fieldtick.model.coverage.GeoPoint(it.lat, it.lon)); doubleArrayOf(q.x, q.y, it.altM) }
        // Buckets of MAX_REACH_M: a cell only looks at its own and the 8 neighbouring buckets.
        val bucket = HashMap<Long, ArrayList<DoubleArray>>()
        fun key(bx: Int, by: Int) = (bx.toLong() shl 32) xor (by.toLong() and 0xFFFFFFFFL)
        for (p in pts) bucket.getOrPut(key(floor(p[0] / MAX_REACH_M).toInt(), floor(p[1] / MAX_REACH_M).toInt())) { ArrayList() } += p
        val z = FloatArray(rows * cols) { Float.NaN }
        val near = ArrayList<DoubleArray>()
        for (r in 0 until rows) {
            val y = maxY - (r + 0.5) * cell
            for (c in 0 until cols) {
                val x = minX + (c + 0.5) * cell
                near.clear()
                val bx = floor(x / MAX_REACH_M).toInt()
                val by = floor(y / MAX_REACH_M).toInt()
                for (dx in -1..1) for (dy in -1..1) bucket[key(bx + dx, by + dy)]?.let { l ->
                    for (p in l) { val d = hypot(p[0] - x, p[1] - y); if (d <= MAX_REACH_M) near += doubleArrayOf(d, p[2]) }
                }
                if (near.isEmpty()) continue
                near.sortBy { it[0] }
                var sw = 0.0
                var sz = 0.0
                for (k in 0 until minOf(NEAREST, near.size)) {
                    val w = 1.0 / max(near[k][0] * near[k][0], 0.25)
                    sw += w; sz += w * near[k][1]
                }
                z[r * cols + c] = (sz / sw).toFloat()
            }
        }
        val dLat = cell / LocalProjection.METERS_PER_DEG
        val south = proj.lat(minY)
        val west = proj.lon(minX)
        val dLon = cell / (LocalProjection.METERS_PER_DEG * Math.cos(Math.toRadians(proj.originLat)).coerceAtLeast(1e-6))
        return DemGrid(south, west, dLat, dLon, rows, cols, z)
    }

    val INFO = TerrainInfo("walks", "From your walks", 5.0, TerrainKind.WALKS, "")
}
