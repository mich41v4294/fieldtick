package app.fieldtick.map.reproject

import app.fieldtick.geo.SJtsk
import app.fieldtick.geo.WebMercator
import app.fieldtick.map.DecodedTile
import kotlin.math.floor

/**
 * Resamples tiles of an EPSG:5514 WMTS matrix into one Web-Mercator slippy tile. Pure Kotlin, no Android, no I/O.
 *
 * The exact transform (Web Mercator to WGS84 to S-JTSK, [SJtsk]) is evaluated on a coarse grid of nodes ([gridStep]
 * output pixels apart, 289 nodes for a 256 px tile) and the source pixel of every output pixel is interpolated linearly between
 * the four surrounding nodes; the error of that is far below a pixel. Each output pixel is then sampled from the source mosaic
 * bilinearly, weighting colours by alpha so transparent source areas do not bleed dark fringes. Pixels that fall outside the
 * matrix or on a missing source tile stay fully transparent.
 */
object TileWarper {
    const val DEFAULT_GRID_STEP = 16

    /** The S-JTSK mosaic pixel rectangle a tile needs, computed from the grid nodes (plus one pixel of filter margin). */
    class Footprint(val u0: Double, val v0: Double, val u1: Double, val v1: Double)

    /** Node coordinates (pixel u, v at [level]) of the output tile's grid, row-major, (n+1) x (n+1) nodes, interleaved u,v. */
    class Grid(val nodes: Int, val step: Int, val uv: DoubleArray, val footprint: Footprint)

    fun grid(matrix: WmtsTileMatrixSet, level: Int, z: Int, x: Int, y: Int, outSize: Int, step: Int = DEFAULT_GRID_STEP): Grid {
        require(outSize % step == 0) { "output size must be a multiple of the grid step" }
        val nodes = outSize / step + 1
        val uv = DoubleArray(nodes * nodes * 2)
        val world = (1L shl z).toDouble()
        var u0 = Double.MAX_VALUE; var v0 = Double.MAX_VALUE
        var u1 = -Double.MAX_VALUE; var v1 = -Double.MAX_VALUE
        var i = 0
        for (r in 0 until nodes) {
            val lat = WebMercator.latOfUnitY((y + r * step.toDouble() / outSize) / world)
            for (c in 0 until nodes) {
                val lon = WebMercator.lonOfUnitX((x + c * step.toDouble() / outSize) / world)
                val p = SJtsk.wgs84ToSjtsk(lat, lon)
                val u = matrix.pixelU(level, p.x)
                val v = matrix.pixelV(level, p.y)
                uv[i++] = u; uv[i++] = v
                if (u < u0) u0 = u
                if (u > u1) u1 = u
                if (v < v0) v0 = v
                if (v > v1) v1 = v
            }
        }
        return Grid(nodes, step, uv, Footprint(u0 - 1, v0 - 1, u1 + 1, v1 + 1))
    }

    /**
     * Warps into an [outSize] x [outSize] straight-alpha tile. [source] returns the decoded source tile of (col, row) at the
     * grid's level, or null when it is missing; it is called once per tile boundary crossing, so it should be a map lookup.
     * Returns null when no pixel received any colour (callers serve a shared transparent tile then).
     */
    fun warp(grid: Grid, matrix: WmtsTileMatrixSet, level: Int, outSize: Int, source: (col: Int, row: Int) -> DecodedTile?): DecodedTile? {
        val sampler = Sampler(matrix, level, source)
        val out = IntArray(outSize * outSize)
        val n = grid.nodes
        val step = grid.step
        var any = false
        for (py in 0 until outSize) {
            val fy = (py + 0.5) / step
            val r = floor(fy).toInt().coerceIn(0, n - 2)
            val ty = fy - r
            for (px in 0 until outSize) {
                val fx = (px + 0.5) / step
                val c = floor(fx).toInt().coerceIn(0, n - 2)
                val tx = fx - c
                val a = (r * n + c) * 2
                val b = a + 2
                val d = a + n * 2
                val e = d + 2
                val uv = grid.uv
                val u = (uv[a] * (1 - tx) + uv[b] * tx) * (1 - ty) + (uv[d] * (1 - tx) + uv[e] * tx) * ty
                val v = (uv[a + 1] * (1 - tx) + uv[b + 1] * tx) * (1 - ty) + (uv[d + 1] * (1 - tx) + uv[e + 1] * tx) * ty
                val argb = sampler.sample(u, v)
                if (argb ushr 24 != 0) any = true
                out[py * outSize + px] = argb
            }
        }
        return if (any) DecodedTile(outSize, outSize, out) else null
    }

    /** Bilinear sampler over the virtual mosaic of source tiles. */
    private class Sampler(val matrix: WmtsTileMatrixSet, val level: Int, val source: (Int, Int) -> DecodedTile?) {
        private val tilePx = matrix.tilePx
        private val width = matrix.matrixWidth(level) * tilePx
        private val height = matrix.matrixHeight(level) * tilePx
        private var lastCol = Int.MIN_VALUE
        private var lastRow = Int.MIN_VALUE
        private var lastTile: DecodedTile? = null

        // Premultiplied accumulators of one sample, reused.
        private var accA = 0.0
        private var accR = 0.0
        private var accG = 0.0
        private var accB = 0.0

        private fun add(ix: Int, iy: Int, w: Double) {
            if (w <= 0.0 || ix < 0 || iy < 0 || ix >= width || iy >= height) return
            val col = ix / tilePx
            val row = iy / tilePx
            if (col != lastCol || row != lastRow) {
                lastCol = col; lastRow = row
                lastTile = source(col, row)
            }
            val t = lastTile ?: return
            val px = t.argb[(iy - row * tilePx).coerceAtMost(t.height - 1) * t.width + (ix - col * tilePx).coerceAtMost(t.width - 1)]
            val alpha = (px ushr 24) / 255.0 * w
            if (alpha == 0.0) return
            accA += alpha
            accR += ((px shr 16) and 0xFF) * alpha
            accG += ((px shr 8) and 0xFF) * alpha
            accB += (px and 0xFF) * alpha
        }

        /** Colour at fractional source pixel position ([u], [v]) (pixel centres at +0.5). */
        fun sample(u: Double, v: Double): Int {
            val fu = u - 0.5
            val fv = v - 0.5
            val x0 = floor(fu).toInt()
            val y0 = floor(fv).toInt()
            val tx = fu - x0
            val ty = fv - y0
            accA = 0.0; accR = 0.0; accG = 0.0; accB = 0.0
            add(x0, y0, (1 - tx) * (1 - ty))
            add(x0 + 1, y0, tx * (1 - ty))
            add(x0, y0 + 1, (1 - tx) * ty)
            add(x0 + 1, y0 + 1, tx * ty)
            if (accA < 1e-3) return 0
            val a = (accA * 255.0 + 0.5).toInt().coerceIn(0, 255)
            val r = (accR / accA + 0.5).toInt().coerceIn(0, 255)
            val g = (accG / accA + 0.5).toInt().coerceIn(0, 255)
            val b = (accB / accA + 0.5).toInt().coerceIn(0, 255)
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
