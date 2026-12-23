package app.fieldtick.live

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.graphics.shapes.Cubic
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import kotlin.math.hypot
import kotlin.math.sqrt

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal object HeroShapes {
    val calm: RoundedPolygon = MaterialShapes.Cookie12Sided
    val notice: RoundedPolygon = MaterialShapes.SoftBurst
    val hot: RoundedPolygon = MaterialShapes.Burst
    val lost: RoundedPolygon = MaterialShapes.Square
    val neutral: RoundedPolygon = MaterialShapes.Circle
    val calmToNotice = Morph(calm, notice)
    val noticeToHot = Morph(notice, hot)
    val lostStatic = Morph(lost, lost)
    val neutralStatic = Morph(neutral, neutral)
}

/**
 * Geometry of the hero: how big the (morphing) shape is drawn inside its square box and how much
 * of it is safe for content. All radii are fractions of the box side.
 *
 * The spiky shapes have deep valleys (the burst's inner circle is only ~71 % of its outer one),
 * so they are drawn a little larger than the calm cookie – up to the halo's limit – and the
 * content is fitted to the actual inner circle of the outline being drawn, never to a fixed box.
 */
internal object HeroGeometry {
    private const val STEPS = 16

    /** Inner radius (min distance from the centre to the outline) as a fraction of the polygon side, morph 0..2. */
    private val innerTable: FloatArray by lazy {
        FloatArray(2 * STEPS + 1) { i ->
            val m = i.toFloat() / STEPS
            val cubics = if (m <= 1f) HeroShapes.calmToNotice.asCubics(m) else HeroShapes.noticeToHot.asCubics(m - 1f)
            innerRadius(cubics)
        }
    }

    val lostInner: Float by lazy { innerRadius(HeroShapes.lost.cubics) }
    val neutralInner: Float by lazy { innerRadius(HeroShapes.neutral.cubics) }

    /** Inner radius of the morph at [morph] (0 = cookie, 1 = soft burst, 2 = burst), fraction of the polygon side. */
    fun innerRatio(morph: Float): Float {
        val x = morph.coerceIn(0f, 2f) * STEPS
        val i = x.toInt().coerceAtMost(2 * STEPS - 1)
        val f = x - i
        return innerTable[i] * (1 - f) + innerTable[i + 1] * f
    }

    /** Polygon side as a fraction of the box: the cookie keeps a margin, the bursts reach out to the halo's limit. */
    fun polygonFraction(morph: Float): Float = 0.92f + 0.03f * morph.coerceIn(0f, 1f)

    /** Halo ring scale around the polygon; shrinks as the polygon grows so the ring stays inside the box. */
    fun haloScale(morph: Float): Float = 1.07f - 0.03f * morph.coerceIn(0f, 1f)

    /** Content-safe radius (fraction of the box) for the value morph [morph]: the inner circle less a small margin. */
    fun safeRadius(morph: Float): Float = innerRatio(morph) * polygonFraction(morph) * SAFE_MARGIN

    /** Radius (fraction of the box) of the valleys of the drawn outline, where the badge straddles the edge. */
    fun edgeRadius(morph: Float): Float = innerRatio(morph) * polygonFraction(morph)

    private const val SAFE_MARGIN = 0.95f

    /** Smallest distance from (0.5, 0.5) to the outline, sampled along every cubic. */
    fun innerRadius(cubics: List<Cubic>): Float {
        var min = Float.MAX_VALUE
        for (c in cubics) {
            for (k in 0..24) {
                val t = k / 24f
                val u = 1 - t
                val x = u * u * u * c.anchor0X + 3 * u * u * t * c.control0X + 3 * u * t * t * c.control1X + t * t * t * c.anchor1X
                val y = u * u * u * c.anchor0Y + 3 * u * u * t * c.control0Y + 3 * u * t * t * c.control1Y + t * t * t * c.anchor1Y
                min = minOf(min, hypot(x - 0.5f, y - 0.5f))
            }
        }
        return min
    }

    /** One line of hero content: half its width and its top/bottom relative to the block's centre (px, unscaled). */
    data class Line(val halfWidth: Float, val top: Float, val bottom: Float)

    /** Uniform scale and vertical offset of the content block's centre (px from the circle's centre, + = down). */
    data class Fit(val scale: Float, val offsetY: Float)

    /**
     * Fits a centred stack of [lines] into a circle of [radius]: the largest scale ≤ 1 at which every
     * line's corners lie inside the circle and, if [maxBottom] is given (a badge below), the block
     * ends above it. The block may move up (up to a third of the radius) when that lets it be larger.
     */
    fun fit(lines: List<Line>, radius: Float, maxBottom: Float? = null): Fit {
        if (lines.isEmpty() || radius <= 0f) return Fit(1f, 0f)
        var best = Fit(0f, 0f)
        val shifts = if (maxBottom == null) 1 else 13
        for (k in 0 until shifts) {
            val dy = -radius * 0.33f * k / 12f
            val s = maxScale(lines, radius, maxBottom, dy)
            if (s > best.scale + 1e-3f) best = Fit(s, dy)
        }
        return if (best.scale <= 0f) Fit(0.4f, 0f) else best
    }

    private fun maxScale(lines: List<Line>, r: Float, maxBottom: Float?, dy: Float): Float {
        fun ok(s: Float): Boolean = lines.all { l ->
            val a = l.halfWidth * s
            val yt = dy + l.top * s
            val yb = dy + l.bottom * s
            a * a + yt * yt <= r * r && a * a + yb * yb <= r * r && (maxBottom == null || yb <= maxBottom)
        }
        if (ok(1f)) return 1f
        if (!ok(0.3f)) return 0f
        var lo = 0.3f
        var hi = 1f
        repeat(18) {
            val mid = (lo + hi) / 2
            if (ok(mid)) lo = mid else hi = mid
        }
        return lo
    }

    /** Chord half-width of a circle of [radius] at vertical distance [y] from its centre (never below 40 % of r). */
    fun chordHalf(radius: Float, y: Float): Float = sqrt((radius * radius - y * y).coerceAtLeast(0.16f * radius * radius))
}
