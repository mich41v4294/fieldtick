package app.fieldtick.signal.peak

import app.fieldtick.model.coverage.LocalProjection
import java.util.Random
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** A synthetic walk past a point source, with a detector that integrates (exponential filter) and a noisy GPS. */
class WalkSpec(
    /** Path in metres (x east, y north). */
    val path: List<Pair<Double, Double>>,
    val speedMps: Double = 1.0,
    val source: Pair<Double, Double>,
    /** Net rate at distance r is `amplitude / (standoff^2 + r^2)`, cps. */
    val amplitude: Double = 200.0,
    val backgroundCps: Double = 5.0,
    /** The detector's real lag (time constant of its filter), s. */
    val lagS: Double = 2.0,
    val gpsSigmaM: Double = 4.0,
    /** AR(1) correlation of the GPS error from one fix to the next. */
    val gpsCorrelation: Double = 0.0,
    /** Seconds (from the start) in which no fix is delivered. */
    val gpsGaps: List<IntRange> = emptyList(),
    /** The walker stands still for this many seconds at the start. */
    val standStillS: Int = 0,
    val seed: Long = 1,
    val standoffM: Double = 0.7,
)

class Synthetic(val readings: List<PeakReading>, val fixes: List<PeakFix>, val proj: LocalProjection, val sourceLat: Double, val sourceLon: Double) {
    fun errorM(lat: Double, lon: Double): Double = hypot(proj.x(lon) - proj.x(sourceLon), proj.y(lat) - proj.y(sourceLat))
}

object SyntheticWalks {
    const val T0 = 1_700_000_000_000L

    fun simulate(s: WalkSpec): Synthetic {
        val rnd = Random(s.seed)
        val proj = LocalProjection(50.0, 14.0)
        val seg = s.path.zipWithNext().map { (a, b) -> hypot(b.first - a.first, b.second - a.second) }
        val total = seg.sum()
        fun posAt(tS: Double): Pair<Double, Double> {
            var d = (tS - s.standStillS).coerceAtLeast(0.0) * s.speedMps
            if (d >= total) return s.path.last()
            for (i in seg.indices) {
                if (d <= seg[i]) {
                    val f = if (seg[i] == 0.0) 0.0 else d / seg[i]
                    val (a, b) = s.path[i] to s.path[i + 1]
                    return Pair(a.first + (b.first - a.first) * f, a.second + (b.second - a.second) * f)
                }
                d -= seg[i]
            }
            return s.path.last()
        }
        val durationS = s.standStillS + total / s.speedMps + 4.0
        val h2 = s.standoffM * s.standoffM
        // Detector: raw Poisson counts per 0.5 s, then an exponential filter with the real lag.
        val readings = ArrayList<PeakReading>()
        var y = s.backgroundCps
        val dt = 0.5
        val alpha = 1 - exp(-dt / s.lagS)
        var t = dt
        while (t <= durationS) {
            val p = posAt(t - dt / 2)
            val r2 = (p.first - s.source.first).let { it * it } + (p.second - s.source.second).let { it * it }
            val rate = s.backgroundCps + s.amplitude / (h2 + r2)
            val counts = poisson(rnd, rate * dt)
            y += (counts / dt - y) * alpha
            readings += PeakReading(T0 + (t * 1000).toLong(), y, sqrt(max(y, s.backgroundCps) / (2 * s.lagS)))
            t += dt
        }
        val fixes = ArrayList<PeakFix>()
        var ex = 0.0
        var ey = 0.0
        val c = s.gpsCorrelation
        val innov = sqrt(1 - c * c)
        var ft = 0
        while (ft <= durationS) {
            ex = c * ex + innov * rnd.nextGaussian() * s.gpsSigmaM
            ey = c * ey + innov * rnd.nextGaussian() * s.gpsSigmaM
            if (s.gpsGaps.none { ft in it }) {
                val p = posAt(ft.toDouble())
                val g = proj.toGeo(LocalProjection.Pt(p.first + ex, p.second + ey))
                fixes += PeakFix(T0 + ft * 1000L, g.lat, g.lon, s.gpsSigmaM * 1.2)
            }
            ft++
        }
        val src = proj.toGeo(LocalProjection.Pt(s.source.first, s.source.second))
        return Synthetic(readings, fixes, proj, src.lat, src.lon)
    }

    private fun poisson(rnd: Random, lambda: Double): Double {
        if (lambda > 40) return max(0.0, lambda + sqrt(lambda) * rnd.nextGaussian()).let { Math.round(it).toDouble() }
        val l = exp(-lambda)
        var k = 0
        var p = 1.0
        do { k++; p *= rnd.nextDouble() } while (p > l)
        return (k - 1).toDouble()
    }
}
