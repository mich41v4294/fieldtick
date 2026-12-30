package app.fieldtick.model.coverage

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan
import app.fieldtick.geo.Geo

/**
 * The coverage grid: Web-Mercator tiles at zoom [Z] (the group-mode contract's cell encoding with a dedicated grid
 * id, [GRID_ID]).
 *
 * Why z23: a cell is 4.8 m wide at the equator and 3.1 m at 50 N. The
 * detector's effective footprint is a few metres and sweep lines are 3-5 m apart, so a cell must be clearly
 * smaller than the line spacing, otherwise "this line is walked" cannot be told from "the neighbour line is". The
 * heat map's finest level (z21, 12 m at 50 N) is deliberately not reused: it is a dose statistic for orientation,
 * a 12 m cell would make a 4 m sweep spacing meaningless. z24 (1.5 m) would double the row count for no gain
 * because GNSS accuracy is already 3-5 m. A hectare is about 1 000 cells at 50 N.
 *
 * Cell encoding (group-mode contract): `(z shl 56) or (x shl 28) or y`.
 */
object CoverageGrid {
    const val Z = 23
    const val GRID_ID = "wm-z23"
    private const val N = 1 shl Z
    private const val MAX_LAT = app.fieldtick.geo.Geo.MAX_MERCATOR_LAT
    private const val EARTH_CIRC_M = 40_075_016.686

    /** Cells a single stamp may touch; longer segments are refused (a gap, not a walk). */
    private const val MAX_CELLS_PER_STAMP = 20_000

    fun pack(x: Int, y: Int): Long = (Z.toLong() shl 56) or (x.toLong() shl 28) or y.toLong()
    fun cellZ(cell: Long): Int = (cell ushr 56).toInt()
    fun cellX(cell: Long): Int = ((cell shr 28) and 0xFFFFFFFL).toInt()
    fun cellY(cell: Long): Int = (cell and 0xFFFFFFFL).toInt()

    fun tileX(lon: Double): Double = (Geo.wrapLon(lon) + 180.0) / 360.0 * N
    fun tileY(lat: Double): Double {
        val l = lat.coerceIn(-MAX_LAT, MAX_LAT)
        val r = Math.toRadians(l)
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * N
    }

    fun lonOfTileX(x: Double): Double = x / N * 360.0 - 180.0
    fun latOfTileY(y: Double): Double = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y / N))))

    fun cellOf(lat: Double, lon: Double): Long {
        val x = floor(tileX(lon)).toInt().coerceIn(0, N - 1)
        val y = floor(tileY(lat)).toInt().coerceIn(0, N - 1)
        return pack(x, y)
    }

    fun cellOf(p: GeoPoint): Long = cellOf(p.lat, p.lon)

    /** The cell's centre. */
    fun centerOf(cell: Long): GeoPoint = GeoPoint(latOfTileY(cellY(cell) + 0.5), lonOfTileX(cellX(cell) + 0.5))

    /** Edge length of a cell at [lat], metres. */
    fun cellSizeM(lat: Double): Double = EARTH_CIRC_M * cos(Math.toRadians(lat.coerceIn(-MAX_LAT, MAX_LAT))) / N

    /** Metres per tile unit at [lat] (the same in x and y, Mercator being conformal). */
    private fun metersPerUnit(lat: Double): Double = cellSizeM(lat)

    /** North-west / south-east corners of a cell: (north, west, south, east). */
    fun bounds(cell: Long): DoubleArray {
        val x = cellX(cell)
        val y = cellY(cell)
        return doubleArrayOf(latOfTileY(y.toDouble()), lonOfTileX(x.toDouble()), latOfTileY(y + 1.0), lonOfTileX(x + 1.0))
    }

    /**
     * Adds every cell whose centre lies within [radiusM] of the segment [a]-[b] (a capsule) to [out]. The edge of the
     * footprint is therefore quantised by half a cell (about 1.5 m at 50 N). The cells
     * holding the two end points are always included, so a radius below the cell size still marks the walked cells.
     * Antimeridian-safe: x wraps. Returns false (and adds nothing) when the capsule is absurdly large.
     */
    fun stampCapsule(a: GeoPoint, b: GeoPoint, radiusM: Double, out: MutableCollection<Long>): Boolean {
        if (!a.isValid || !b.isValid || !radiusM.isFinite() || radiusM < 0) return false
        val mpu = metersPerUnit((a.lat + b.lat) / 2)
        val rr = radiusM / mpu
        val ax = tileX(a.lon)
        val ay = tileY(a.lat)
        var bx = tileX(b.lon)
        val by = tileY(b.lat)
        // Unwrap across the antimeridian: take the shorter way round.
        if (bx - ax > N / 2) bx -= N
        if (bx - ax < -N / 2) bx += N
        val minX = floor(minOf(ax, bx) - rr).toInt()
        val maxX = floor(maxOf(ax, bx) + rr).toInt()
        val minY = floor(minOf(ay, by) - rr).toInt().coerceAtLeast(0)
        val maxY = floor(maxOf(ay, by) + rr).toInt().coerceAtMost(N - 1)
        val count = (maxX - minX + 1).toLong() * (maxY - minY + 1).toLong()
        if (count > MAX_CELLS_PER_STAMP) return false
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val r2 = rr * rr
        for (j in minY..maxY) {
            val cy = j + 0.5
            for (i in minX..maxX) {
                val cx = i + 0.5
                val t = if (len2 <= 1e-12) 0.0 else (((cx - ax) * dx + (cy - ay) * dy) / len2).coerceIn(0.0, 1.0)
                val ex = cx - (ax + t * dx)
                val ey = cy - (ay + t * dy)
                if (ex * ex + ey * ey <= r2) out += pack(wrapX(i), j)
            }
        }
        // The cells the centre line itself crosses are always covered: with a footprint radius smaller than half a cell
        // (a walker slowed by the speed factor) the cell centres of one whole row can sit outside the capsule, and a lane
        // that was walked end to end would read as not walked.
        val steps = kotlin.math.ceil(kotlin.math.sqrt(len2) / 0.5).toInt().coerceAtLeast(1)
        for (k in 0..steps) {
            val t = k.toDouble() / steps
            out += pack(wrapX(floor(ax + dx * t).toInt()), floor(ay + dy * t).toInt().coerceIn(0, N - 1))
        }
        return true
    }

    private fun wrapX(x: Int): Int = ((x % N) + N) % N
}
