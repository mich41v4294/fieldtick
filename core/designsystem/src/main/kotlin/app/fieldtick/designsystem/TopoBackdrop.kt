package app.fieldtick.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** Colours of [drawTopoBackdrop]; take them from the current colour scheme. */
data class TopoColors(
    val land: Color,
    val forest: Color,
    val contour: Color,
    val indexContour: Color,
    val water: Color,
    val road: Color,
    val roadCasing: Color,
)

/** [TopoColors] that sit quietly under map overlays in light and dark schemes. */
fun topoColorsFrom(scheme: ColorScheme): TopoColors {
    val dark = scheme.surface.luminance() < 0.4f
    return TopoColors(
        land = scheme.surfaceContainerHigh,
        forest = scheme.primary.copy(alpha = if (dark) 0.10f else 0.09f),
        contour = scheme.outline.copy(alpha = if (dark) 0.22f else 0.20f),
        indexContour = scheme.outline.copy(alpha = if (dark) 0.40f else 0.36f),
        water = scheme.tertiary.copy(alpha = if (dark) 0.55f else 0.45f),
        road = if (dark) scheme.surfaceContainerHighest else scheme.surfaceContainerLowest,
        roadCasing = scheme.outline.copy(alpha = 0.35f),
    )
}

/**
 * A decorative, *invented* topographic background: seeded contour lines, forest patches, a stream
 * and a track road. It is not real terrain. Used only where no real map can be drawn and the
 * picture should still read as "a map": Compose previews and the README screenshots (MapLibre
 * cannot render under Robolectric). Deterministic for a given [seed] and size.
 */
fun DrawScope.drawTopoBackdrop(colors: TopoColors, seed: Int = 7) {
    drawRect(colors.land)
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val unit = max(w, h)
    val rnd = Random(seed)
    // Gaussian hills and hollows in a square frame of side `unit` (features stay round on any aspect).
    val hills = List(10) {
        Hill(rnd.nextFloat(), rnd.nextFloat(), 0.07f + rnd.nextFloat() * 0.16f, (if (it < 7) 1f else -0.7f) * (0.5f + rnd.nextFloat() * 0.6f))
    }
    val phase = rnd.nextFloat() * 6f
    fun height(x: Float, y: Float): Float {
        val u = x / unit
        val v = y / unit
        var z = 0.35f * sin(u * 3.1f + phase) * sin(v * 2.3f - phase)
        for ((cx, cy, r, a) in hills) {
            val dx = u - cx
            val dy = v - cy
            z += a * exp(-(dx * dx + dy * dy) / (r * r))
        }
        return z
    }
    fun woods(x: Float, y: Float): Float {
        val u = x / unit
        val v = y / unit
        return sin(u * 7.3f + phase * 2) + sin(v * 5.9f - phase) + 0.6f * sin((u + v) * 11f)
    }

    val cell = unit / 64f
    val cols = (w / cell).toInt() + 2
    val rows = (h / cell).toInt() + 2

    // Forest: the region where the woods field is high, as one path of per-cell polygons (each cell
    // square clipped at the interpolated boundary), filled once so there are no seams.
    val wv = Array(rows) { j -> FloatArray(cols) { i -> woods(i * cell, j * cell) - 1.15f } }
    val forest = Path()
    for (j in 0 until rows - 1) for (i in 0 until cols - 1) {
        val xs = floatArrayOf(i.toFloat(), i + 1f, i + 1f, i.toFloat())
        val ys = floatArrayOf(j.toFloat(), j.toFloat(), j + 1f, j + 1f)
        val vs = floatArrayOf(wv[j][i], wv[j][i + 1], wv[j + 1][i + 1], wv[j + 1][i])
        if (vs.all { it < 0f }) continue
        var first = true
        for (n in 0 until 4) {
            val m = (n + 1) % 4
            if (vs[n] >= 0f) {
                if (first) forest.moveTo(xs[n] * cell, ys[n] * cell) else forest.lineTo(xs[n] * cell, ys[n] * cell)
                first = false
            }
            if ((vs[n] >= 0f) != (vs[m] >= 0f)) {
                val t = vs[n] / (vs[n] - vs[m])
                val x = (xs[n] + (xs[m] - xs[n]) * t) * cell
                val y = (ys[n] + (ys[m] - ys[n]) * t) * cell
                if (first) forest.moveTo(x, y) else forest.lineTo(x, y)
                first = false
            }
        }
        forest.close()
    }
    drawPath(forest, colors.forest)

    // Contours (marching squares), every fifth one is an index contour.
    val z = Array(rows) { j -> FloatArray(cols) { i -> height(i * cell, j * cell) } }
    val step = 0.06f
    val minZ = z.minOf { it.min() }
    val maxZ = z.maxOf { it.max() }
    var k = kotlin.math.ceil(minZ / step).toInt()
    val thin = Stroke(width = max(1f, unit / 900f), cap = StrokeCap.Round)
    val thick = Stroke(width = max(1.6f, unit / 520f), cap = StrokeCap.Round)
    while (k * step <= maxZ) {
        val level = k * step
        val path = Path()
        for (j in 0 until rows - 1) for (i in 0 until cols - 1) {
            val a = z[j][i] - level
            val b = z[j][i + 1] - level
            val c = z[j + 1][i + 1] - level
            val d = z[j + 1][i] - level
            val pts = ArrayList<Offset>(4)
            fun edge(p: Float, q: Float, x0: Float, y0: Float, x1: Float, y1: Float) {
                if ((p < 0f) != (q < 0f)) {
                    val t = p / (p - q)
                    pts += Offset((x0 + (x1 - x0) * t) * cell, (y0 + (y1 - y0) * t) * cell)
                }
            }
            val x = i.toFloat()
            val y = j.toFloat()
            edge(a, b, x, y, x + 1, y)
            edge(b, c, x + 1, y, x + 1, y + 1)
            edge(c, d, x + 1, y + 1, x, y + 1)
            edge(d, a, x, y + 1, x, y)
            var n = 0
            while (n + 1 < pts.size) {
                path.moveTo(pts[n].x, pts[n].y)
                path.lineTo(pts[n + 1].x, pts[n + 1].y)
                n += 2
            }
        }
        val index = Math.floorMod(k, 5) == 0
        drawPath(path, if (index) colors.indexContour else colors.contour, style = if (index) thick else thin)
        k++
    }

    // A stream down the lowest ground and a forest road across.
    fun curve(from: Offset, to: Offset, wiggle: Float, waves: Float): Path = Path().apply {
        moveTo(from.x, from.y)
        for (s in 1..80) {
            val t = s / 80f
            val nx = -(to.y - from.y)
            val ny = to.x - from.x
            val len = kotlin.math.sqrt(nx * nx + ny * ny)
            val off = wiggle * unit * sin(t * waves + phase)
            lineTo(from.x + (to.x - from.x) * t + nx / len * off, from.y + (to.y - from.y) * t + ny / len * off)
        }
    }
    val stream = curve(Offset(w * 0.08f, -cell), Offset(w * 0.32f, h + cell), 0.025f, 9f)
    drawPath(stream, colors.water, style = Stroke(width = unit / 260f, cap = StrokeCap.Round))
    val road = curve(Offset(-cell, h * 0.30f), Offset(w + cell, h * 0.62f), 0.03f, 5f)
    drawPath(road, colors.roadCasing, style = Stroke(width = unit / 120f, cap = StrokeCap.Round))
    drawPath(road, colors.road, style = Stroke(width = unit / 170f, cap = StrokeCap.Round))
}

private data class Hill(val x: Float, val y: Float, val radius: Float, val amplitude: Float)
