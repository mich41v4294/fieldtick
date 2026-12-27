package app.fieldtick.model.coverage

import kotlin.math.ceil
import kotlin.math.floor

/** Read access to a set of covered cells (a database query, an in-memory union of members, a test set). */
fun interface CoverageLookup {
    fun isCovered(cell: Long): Boolean
}

/** Union of several lookups: the "area covered" of a group is the union of every member's cells. */
class UnionCoverage(private val parts: List<CoverageLookup>) : CoverageLookup {
    override fun isCovered(cell: Long): Boolean = parts.any { it.isCovered(cell) }
}

class SetCoverage(private val cells: Set<Long>) : CoverageLookup {
    override fun isCovered(cell: Long): Boolean = cell in cells
}

/** How much of a polygon has been covered. */
data class AreaCoverageResult(
    val coveredCells: Int,
    val totalCells: Int,
    /** True when the polygon was too large to test every cell and a regular sub-sample was used instead. */
    val sampled: Boolean,
    val cellSizeM: Double,
) {
    /** 0..100. An empty polygon is 0 %. */
    val percent: Double get() = if (totalCells == 0) 0.0 else 100.0 * coveredCells / totalCells
}

object AreaCoverage {
    /** Cells tested at most; larger polygons are sub-sampled on a regular stride. */
    const val MAX_TESTED_CELLS = 600_000

    /**
     * Counts the grid cells whose centre lies in [polygon] and how many of them [covered] has. Pure; the polygon
     * is tested in tile space (Mercator is conformal, so the grid is a local square lattice).
     */
    fun measure(polygon: GeoPolygon, covered: CoverageLookup, maxTested: Int = MAX_TESTED_CELLS): AreaCoverageResult {
        val cells = cellsIn(polygon, maxTested)
        var hit = 0
        for (c in cells.cells) if (covered.isCovered(c)) hit++
        return AreaCoverageResult(hit, cells.cells.size, cells.stride > 1, cells.cellSizeM)
    }

    class CellsIn(val cells: LongArray, val stride: Int, val cellSizeM: Double)

    /** The cells (centre inside) of [polygon], sub-sampled by [CellsIn.stride] when there would be more than [maxTested]. */
    fun cellsIn(polygon: GeoPolygon, maxTested: Int = MAX_TESTED_CELLS): CellsIn {
        val rings = polygon.openRings()
        if (rings.first().size < 3 || !polygon.isUsable) return CellsIn(LongArray(0), 1, 0.0)
        // Tile-space rings, unwrapped around the first vertex so an antimeridian polygon stays contiguous.
        val refX = CoverageGrid.tileX(rings.first().first().lon)
        val n = (1 shl CoverageGrid.Z).toDouble()
        val tile = rings.map { ring ->
            ring.map { p ->
                var x = CoverageGrid.tileX(p.lon)
                if (x - refX > n / 2) x -= n
                if (x - refX < -n / 2) x += n
                doubleArrayOf(x, CoverageGrid.tileY(p.lat))
            }
        }
        var minY = Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE
        var minX = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        for (p in tile.first()) {
            minX = minOf(minX, p[0]); maxX = maxOf(maxX, p[0])
            minY = minOf(minY, p[1]); maxY = maxOf(maxY, p[1])
        }
        val rows = (floor(maxY) - floor(minY) + 1).toLong()
        val cols = (floor(maxX) - floor(minX) + 1).toLong()
        val bbox = rows * cols
        val stride = if (bbox <= maxTested) 1 else ceil(Math.sqrt(bbox.toDouble() / maxTested)).toInt().coerceAtLeast(2)
        val out = ArrayList<Long>()
        val xs = DoubleArray(maxEdges(tile))
        var j = floor(minY).toLong()
        val lastRow = floor(maxY).toLong()
        while (j <= lastRow) {
            val cy = j + 0.5
            var k = 0
            for (ring in tile) {
                var q = ring.size - 1
                for (i in ring.indices) {
                    val a = ring[i]
                    val b = ring[q]
                    if ((a[1] <= cy) != (b[1] <= cy)) {
                        xs[k++] = a[0] + (cy - a[1]) / (b[1] - a[1]) * (b[0] - a[0])
                    }
                    q = i
                }
            }
            java.util.Arrays.sort(xs, 0, k)
            var m = 0
            while (m + 1 < k) {
                val x0 = xs[m]
                val x1 = xs[m + 1]
                var i = ceil(x0 - 0.5).toLong()
                // Keep the lattice regular when sub-sampling.
                if (stride > 1) i += Math.floorMod(-i, stride.toLong())
                val last = floor(x1 - 0.5).toLong()
                while (i <= last) {
                    out += CoverageGrid.pack(Math.floorMod(i, n.toLong()).toInt(), j.toInt().coerceIn(0, n.toInt() - 1))
                    i += stride
                }
                m += 2
            }
            j += stride
        }
        val midLat = (polygon.outer.minOf { it.lat } + polygon.outer.maxOf { it.lat }) / 2
        return CellsIn(out.toLongArray(), stride, CoverageGrid.cellSizeM(midLat) * stride)
    }

    private fun maxEdges(rings: List<List<DoubleArray>>): Int = rings.sumOf { it.size } + 2
}
