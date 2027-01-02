package app.fieldtick.map.reproject

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln

/** A source tile of a WMTS matrix: level (TileMatrix id), column and row (row 0 at the top). */
data class SourceTile(val level: Int, val col: Int, val row: Int)

/** An inclusive rectangle of source tiles of one level. */
data class TileRange(val level: Int, val minCol: Int, val maxCol: Int, val minRow: Int, val maxRow: Int) {
    val count: Int get() = if (maxCol < minCol || maxRow < minRow) 0 else (maxCol - minCol + 1) * (maxRow - minRow + 1)

    fun tiles(): List<SourceTile> = buildList {
        for (r in minRow..maxRow) for (c in minCol..maxCol) add(SourceTile(level, c, r))
    }
}

/**
 * A WMTS TileMatrixSet in a projected CRS: square tiles, one top-left corner for all levels, the OGC standard pixel size of
 * 0.28 mm. Pure arithmetic, no I/O. Coordinates are CRS metres (x east, y north).
 */
class WmtsTileMatrixSet(
    val topLeftX: Double,
    val topLeftY: Double,
    val tilePx: Int,
    /** ScaleDenominator of level 0, 1, 2, ... */
    private val scaleDenominators: DoubleArray,
    /** MatrixWidth / MatrixHeight of level 0, 1, 2, ... */
    private val matrixWidths: IntArray,
    private val matrixHeights: IntArray,
) {
    val levelCount: Int get() = scaleDenominators.size

    /** Ground resolution of [level], metres per source pixel. */
    fun resolution(level: Int): Double = scaleDenominators[level] * PIXEL_M

    /** Edge of one source tile at [level], metres. */
    fun tileSpanM(level: Int): Double = resolution(level) * tilePx

    /** The level whose resolution is nearest [metersPerPixel] on a log scale (so the warp resamples by at most 1.41x). */
    fun levelFor(metersPerPixel: Double): Int {
        var best = 0
        var bestDiff = Double.MAX_VALUE
        for (l in 0 until levelCount) {
            val diff = kotlin.math.abs(ln(resolution(l) / metersPerPixel))
            if (diff < bestDiff) { bestDiff = diff; best = l }
        }
        return best
    }

    /** Fractional source pixel column of CRS [x] at [level] (pixel 0 starts at the top-left corner). */
    fun pixelU(level: Int, x: Double): Double = (x - topLeftX) / resolution(level)

    /** Fractional source pixel row of CRS [y] at [level], growing southwards. */
    fun pixelV(level: Int, y: Double): Double = (topLeftY - y) / resolution(level)

    /**
     * The tiles of [level] that cover the source pixel rectangle [u0]..[u1] x [v0]..[v1], clipped to the matrix; an empty range
     * (count 0) when the rectangle misses it.
     */
    fun rangeFor(level: Int, u0: Double, v0: Double, u1: Double, v1: Double): TileRange {
        val minCol = floor(u0 / tilePx).toInt().coerceAtLeast(0)
        val maxCol = (ceil(u1 / tilePx).toInt() - 1).coerceAtMost(matrixWidths[level] - 1)
        val minRow = floor(v0 / tilePx).toInt().coerceAtLeast(0)
        val maxRow = (ceil(v1 / tilePx).toInt() - 1).coerceAtMost(matrixHeights[level] - 1)
        return TileRange(level, minCol, maxCol, minRow, maxRow)
    }

    fun matrixWidth(level: Int): Int = matrixWidths[level]

    fun matrixHeight(level: Int): Int = matrixHeights[level]

    companion object {
        /** OGC WMTS 1.0 standardised rendering pixel size, metres. */
        const val PIXEL_M: Double = 0.00028

        /**
         * The 512 px, 13-level S-JTSK matrix set `jtsk:epsg:5514` that every CENIA MapCache service publishes (verified against
         * the GetCapabilities of the III. and II. military survey and the historical orthophoto services: same corner, scales and
         * matrix sizes).
         */
        val CENIA_5514: WmtsTileMatrixSet = doubling(
            topLeftX = -925_000.0, topLeftY = -920_000.0, tilePx = 512, level0ScaleDenominator = 3_657_600.0, levels = 13,
        )

        /**
         * A "doubling" matrix set: level 0 is one tile, every level halves the scale denominator and doubles the matrix.
         */
        fun doubling(topLeftX: Double, topLeftY: Double, tilePx: Int, level0ScaleDenominator: Double, levels: Int) =
            WmtsTileMatrixSet(
                topLeftX, topLeftY, tilePx,
                DoubleArray(levels) { level0ScaleDenominator / (1L shl it) },
                IntArray(levels) { 1 shl it },
                IntArray(levels) { 1 shl it },
            )
    }
}
