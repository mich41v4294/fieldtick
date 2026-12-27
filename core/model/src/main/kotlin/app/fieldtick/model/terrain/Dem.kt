package app.fieldtick.model.terrain

import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.LocalProjection
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min

/** How good the elevation data of a plan is, for the preview and the licence credit. */
enum class TerrainKind {
    /** A national laser-scanning or terrain model service. */
    NATIONAL,

    /** Worldwide coarse terrain tiles (about 30 m in Europe). */
    COARSE,

    /** Interpolated from the user's own recorded altitudes. */
    WALKS,
}

/**
 * Where the elevation of a plan came from. [sourceId] is stable (stored with the plan); [label] and [attribution] are English
 * display text (the UI shows [kind] and [resolutionM] in the user's language; the attribution is a proper-noun credit).
 */
data class TerrainInfo(
    val sourceId: String,
    val label: String,
    val resolutionM: Double,
    val kind: TerrainKind,
    val attribution: String,
)

/**
 * A regular lat/lon grid of ground heights in metres. [west]/[south] are the outer edges of the grid, [dLon]/[dLat] the cell
 * size in degrees. Row 0 is the northernmost row. NaN marks no data. One grid has one vertical datum: never mix sources.
 */
class DemGrid(
    val south: Double,
    val west: Double,
    val dLat: Double,
    val dLon: Double,
    val rows: Int,
    val cols: Int,
    val z: FloatArray,
) {
    init {
        require(rows >= 2 && cols >= 2) { "grid too small" }
        require(z.size == rows * cols) { "size mismatch" }
        require(dLat > 0.0 && dLon > 0.0)
    }

    val north: Double get() = south + rows * dLat
    val east: Double get() = west + cols * dLon

    fun latOfRow(r: Int): Double = north - (r + 0.5) * dLat
    fun lonOfCol(c: Int): Double = west + (c + 0.5) * dLon
    fun at(r: Int, c: Int): Float = z[r * cols + c]

    /** Approximate ground size of a cell in metres at the grid centre (the smaller side). */
    val cellSizeM: Double
        get() {
            val lat = (south + north) / 2
            return min(dLat * LocalProjection.METERS_PER_DEG, dLon * LocalProjection.METERS_PER_DEG * cos(Math.toRadians(lat)))
        }

    val validCount: Int get() = z.count { !it.isNaN() }

    fun contains(lat: Double, lon: Double): Boolean = lat in south..north && LocalProjection.wrapLonDelta(lon - west) in 0.0..(cols * dLon)

    /** Bilinear height at a position, NaN outside the grid or where a neighbour has no data. */
    fun sample(lat: Double, lon: Double): Double {
        val fx = LocalProjection.wrapLonDelta(lon - west) / dLon - 0.5
        val fy = (north - lat) / dLat - 0.5
        if (fx < -0.5 || fy < -0.5 || fx > cols - 0.5 || fy > rows - 0.5) return Double.NaN
        val x0 = floor(fx).toInt().coerceIn(0, cols - 2)
        val y0 = floor(fy).toInt().coerceIn(0, rows - 2)
        val tx = (fx - x0).coerceIn(0.0, 1.0)
        val ty = (fy - y0).coerceIn(0.0, 1.0)
        val a = at(y0, x0).toDouble()
        val b = at(y0, x0 + 1).toDouble()
        val c = at(y0 + 1, x0).toDouble()
        val d = at(y0 + 1, x0 + 1).toDouble()
        if (a.isNaN() || b.isNaN() || c.isNaN() || d.isNaN()) {
            // Edge of the data: the nearest valid corner beats nothing.
            val nearest = when {
                tx < 0.5 && ty < 0.5 -> a
                tx >= 0.5 && ty < 0.5 -> b
                tx < 0.5 -> c
                else -> d
            }
            return nearest
        }
        return (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty
    }

    fun sample(p: GeoPoint): Double = sample(p.lat, p.lon)

    companion object {
        /** Cell-count cap of one area (2000 x 2000), enforced when fetching and when interpolating walks. */
        const val MAX_CELLS_PER_SIDE = 2000
    }
}
