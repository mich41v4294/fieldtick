package app.fieldtick.signal.peak

import app.fieldtick.geo.Geo
import app.fieldtick.model.chart.Series
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.geo.LocalProjection
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One device reading: the count rate the detector reported at [wallMs] and its 1 sigma. */
data class PeakReading(val wallMs: Long, val cps: Double, val sigmaCps: Double)

/** One GPS fix. [accuracyM] is the reported horizontal accuracy (68 %), null when the source gives none. */
data class PeakFix(val wallMs: Long, val lat: Double, val lon: Double, val accuracyM: Double?)

/** Tuning of [PeakLocator]. The defaults suit a handheld detector walked at 0.3 to 2 m/s. */
data class PeakParams(
    /**
     * How far the reading lags the position, seconds: the same model as car mode's `CarParams.detectorLagS` (2 s).
     * A reading is modelled as the mean of the true rate over the last `2 x lag` seconds.
     */
    val detectorLagS: Double = 2.0,
    /** Fixes worse than this are ignored; when the median of those left is worse, no estimate is made. */
    val maxAccuracyM: Double = app.fieldtick.geo.FixQuality.PEAK_AND_AREA_M.toDouble(),
    val minFixes: Int = 5,
    val minReadings: Int = 6,
    /** Positions are not interpolated across a hole in the fixes longer than this. */
    val maxFixGapS: Double = 8.0,
    /** A walk shorter than this (smoothed, so GPS jitter does not count) cannot be fitted. */
    val minTrackM: Double = 3.0,
    /** The highest reading must stand out this many sigma above the background. */
    val minPeakSigma: Double = 3.0,
    /** Detector-to-source distance floor, m: keeps the model finite when the track passes over the source. */
    val standoffM: Double = 0.7,
    /** Bandwidth of the track smoothing, s (the position of a moment is a weighted line fit of its neighbours). */
    val smoothS: Double = 7.0,
    /** Share of the excess added to the noise as model error (the source is not a perfect point). */
    val modelError: Double = 0.15,
    /** Multiplier from the posterior spread to the stated radius (tuned on the synthetic walks). */
    val radiusFactor: Double = 1.6,
    /** Largest radius still worth showing. */
    val maxRadiusM: Double = 12.0,
)

enum class PeakUnavailable {
    /** Not enough fixes or readings, or too many were dropped. */
    TOO_LITTLE_DATA,
    /** The fixes are too inaccurate to place anything. */
    POOR_GPS,
    /** The user hardly moved: there is no path to fit along. */
    STATIONARY,
    /** No reading stood out of the background. */
    NO_PEAK,
    /** A position was found, but its uncertainty is larger than [PeakParams.maxRadiusM]. */
    TOO_UNCERTAIN,
}

/** The estimated position of the maximum. Always an estimate: say so in the UI. */
data class PeakEstimate(
    val lat: Double,
    val lon: Double,
    /** Radius within which the source most probably lies (about 80 %), m. */
    val radiusM: Double,
    /** The highest reading in the window, cps (reference for the pinpoint mode). */
    val peakCps: Double,
    /** Background that was assumed, cps. */
    val backgroundCps: Double,
    /** Source amplitude of the fit: the net rate 1 m from it, cps. */
    val netCpsAt1m: Double,
    /** Wall time of the highest reading. */
    val peakWallMs: Long,
    /** Number of readings and fixes that went into the fit. */
    val readings: Int,
    val fixes: Int,
)

sealed interface PeakResult {
    data class Found(val estimate: PeakEstimate) : PeakResult
    data class Unavailable(val reason: PeakUnavailable) : PeakResult
}

/**
 * Where was the maximum? Estimates the position of a point-like source from a walk, after the fact.
 *
 * Method (see docs/design/PEAK_LOCATOR.md):
 * 1. The fixes are smoothed in time (weighted local line fits, weights 1/accuracy squared), because walking steps are
 *    smaller than GPS noise and the raw path would be a zig-zag.
 * 2. A reading is modelled as the mean of the true rate over the `2 x lag` seconds before it, so the model of a reading
 *    uses the positions of that interval, not the position of its time stamp. That is the "lag shift".
 * 3. The true rate is `background + A / (standoff^2 + r^2)` for a source at distance r. For every candidate source
 *    position on a grid the amplitude A is solved in closed form and the weighted least-squares misfit is computed
 *    (weights from the reading sigma plus a model-error share of the excess).
 * 4. `exp(-misfit / 2)` over the grid is the posterior of the position. Its mean is the estimate (a source beside a
 *    straight path has a mirror-image twin, the mean lies on the path between them), its spread, added to the GPS
 *    uncertainty left after smoothing, gives the radius.
 *
 * Pure and deterministic: same input, same output; no clock, no I/O.
 */
object PeakLocator {
    fun estimate(
        readings: List<PeakReading>,
        fixes: List<PeakFix>,
        backgroundCps: Double,
        params: PeakParams = PeakParams(),
    ): PeakResult {
        if (!backgroundCps.isFinite() || backgroundCps < 0) return PeakResult.Unavailable(PeakUnavailable.TOO_LITTLE_DATA)
        val usableFixes = fixes
            .filter { it.lat.isFinite() && it.lon.isFinite() && GeoPoint(it.lat, it.lon).isUsable }
            .filter { (it.accuracyM ?: DEFAULT_ACCURACY_M).let { a -> a.isFinite() && a <= params.maxAccuracyM } }
            .sortedBy { it.wallMs }
            .distinctBy { it.wallMs }
        val rs = readings.filter { it.cps.isFinite() && it.sigmaCps.isFinite() && it.sigmaCps > 0 }.sortedBy { it.wallMs }
        if (usableFixes.size < params.minFixes || rs.size < params.minReadings) {
            val tooPoor = fixes.size >= params.minFixes && usableFixes.size < params.minFixes
            return PeakResult.Unavailable(if (tooPoor) PeakUnavailable.POOR_GPS else PeakUnavailable.TOO_LITTLE_DATA)
        }
        val medianAcc = Series.upperMedian(DoubleArray(usableFixes.size) { usableFixes[it].accuracyM ?: DEFAULT_ACCURACY_M })
        if (medianAcc > params.maxAccuracyM * 0.8) return PeakResult.Unavailable(PeakUnavailable.POOR_GPS)

        val proj = LocalProjection(usableFixes.first().lat, usableFixes.first().lon)
        val track = Track(usableFixes, proj, params)

        // The model of a reading: the mean over the last 2 x lag seconds, sampled at SUB points.
        val widthMs = (2 * params.detectorLagS * 1000).toLong().coerceAtLeast(0L)
        class Row(val reading: PeakReading, val px: DoubleArray, val py: DoubleArray, val net: Double)
        val rows = ArrayList<Row>()
        for (r in rs) {
            val px = DoubleArray(SUB)
            val py = DoubleArray(SUB)
            var ok = true
            for (k in 0 until SUB) {
                val t = r.wallMs - widthMs * (2 * k + 1) / (2 * SUB)
                val p = track.at(t)
                if (p == null) { ok = false; break }
                px[k] = p.x; py[k] = p.y
            }
            if (ok) rows += Row(r, px, py, r.cps - backgroundCps)
        }
        if (rows.size < params.minReadings) return PeakResult.Unavailable(PeakUnavailable.TOO_LITTLE_DATA)

        // The walk: bounding box of the positions the readings cover.
        var minX = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        for (row in rows) for (k in 0 until SUB) {
            minX = min(minX, row.px[k]); maxX = max(maxX, row.px[k]); minY = min(minY, row.py[k]); maxY = max(maxY, row.py[k])
        }
        val extent = hypot(maxX - minX, maxY - minY)
        val gpsResidual = max(track.residualM(), GPS_ERROR_SHARE * medianAcc)
        if (extent < max(params.minTrackM, 2.0 * gpsResidual)) return PeakResult.Unavailable(PeakUnavailable.STATIONARY)

        val best = rows.maxByOrNull { it.reading.cps }!!
        val peakSigma = (best.reading.cps - backgroundCps) / best.reading.sigmaCps
        if (peakSigma < params.minPeakSigma) return PeakResult.Unavailable(PeakUnavailable.NO_PEAK)

        val margin = GRID_MARGIN_M
        val step = (extent / 90.0).coerceIn(0.5, 2.0)
        val x0 = minX - margin; val y0 = minY - margin
        val nx = ((maxX - minX + 2 * margin) / step).toInt() + 1
        val ny = ((maxY - minY + 2 * margin) / step).toInt() + 1
        val h2 = params.standoffM * params.standoffM
        val n = rows.size
        val net = DoubleArray(n) { rows[it].net }
        val w = DoubleArray(n) { i ->
            val s = rows[i].reading.sigmaCps
            val m = params.modelError * max(0.0, net[i])
            1.0 / (s * s + m * m)
        }
        val g = DoubleArray(n)
        val misfit = DoubleArray(nx * ny)
        val amp = DoubleArray(nx * ny)
        var minMisfit = Double.MAX_VALUE
        for (iy in 0 until ny) {
            val y = y0 + iy * step
            for (ix in 0 until nx) {
                val x = x0 + ix * step
                var sgg = 0.0
                var sgr = 0.0
                for (i in 0 until n) {
                    val row = rows[i]
                    var acc = 0.0
                    for (k in 0 until SUB) {
                        val dx = row.px[k] - x
                        val dy = row.py[k] - y
                        acc += 1.0 / (h2 + dx * dx + dy * dy)
                    }
                    val gi = acc / SUB
                    g[i] = gi
                    sgg += w[i] * gi * gi
                    sgr += w[i] * gi * net[i]
                }
                val a = if (sgg > 0) max(0.0, sgr / sgg) else 0.0
                var chi = 0.0
                for (i in 0 until n) {
                    val d = net[i] - a * g[i]
                    chi += w[i] * d * d
                }
                val idx = iy * nx + ix
                misfit[idx] = chi
                amp[idx] = a
                if (chi < minMisfit) minMisfit = chi
            }
        }
        // Posterior over the grid; the misfit is scaled by its reduced value when the model fits worse than the noise
        // says (unmodelled structure must widen the spread, not be mistaken for precision).
        val dof = max(1, n - 3)
        val scale = max(1.0, minMisfit / dof)
        // Prior: the source strength is log-uniform (1/A), which is what keeps a faint-and-near source from being
        // dismissed for an equally fitting strong-and-far one (the shape of the peak barely tells them apart).
        val aMin = max(1e-6, best.net * h2)
        val post = DoubleArray(nx * ny)
        var sw = 0.0; var sx = 0.0; var sy = 0.0; var sxx = 0.0; var syy = 0.0; var sa = 0.0
        for (iy in 0 until ny) {
            val y = y0 + iy * step
            for (ix in 0 until nx) {
                val idx = iy * nx + ix
                val p = exp(-0.5 * (misfit[idx] - minMisfit) / scale) / max(amp[idx], aMin)
                post[idx] = p
                val x = x0 + ix * step
                sw += p; sx += p * x; sy += p * y; sxx += p * x * x; syy += p * y * y; sa += p * amp[idx]
            }
        }
        if (sw <= 0) return PeakResult.Unavailable(PeakUnavailable.TOO_LITTLE_DATA)
        var mx = sx / sw
        var my = sy / sw
        var varXY = max(0.0, sxx / sw - mx * mx) + max(0.0, syy / sw - my * my) + step * step / 12.0

        // A (nearly) straight walk cannot tell which side of the path the source is on: the mirror image fits as well,
        // and path noise alone would pick a side. Then the estimate lies on the walk's line and the distance from the
        // line (the offset of the source) goes into the spread instead.
        val axis = principalAxis(rows.flatMap { row -> (0 until SUB).map { k -> row.px[k] to row.py[k] } })
        var maxV = 0.0
        for (row in rows) for (k in 0 until SUB) maxV = max(maxV, abs(axis.cross(row.px[k], row.py[k])))
        if (maxV < max(STRAIGHT_MIN_M, STRAIGHT_RESIDUAL_FACTOR * gpsResidual)) {
            var sv2 = 0.0
            var su = 0.0
            var su2 = 0.0
            for (iy in 0 until ny) {
                val y = y0 + iy * step
                for (ix in 0 until nx) {
                    val idx = iy * nx + ix
                    val p = post[idx]
                    val x = x0 + ix * step
                    val v = axis.cross(x, y)
                    val u = axis.along(x, y)
                    sv2 += p * v * v; su += p * u; su2 += p * u * u
                }
            }
            val mu = su / sw
            val onLine = axis.at(mu, 0.0)
            mx = onLine.first; my = onLine.second
            varXY = max(0.0, su2 / sw - mu * mu) + sv2 / sw + step * step / 12.0
        }
        val radius = params.radiusFactor * sqrt(varXY + gpsResidual * gpsResidual) + 0.5
        if (radius > params.maxRadiusM) return PeakResult.Unavailable(PeakUnavailable.TOO_UNCERTAIN)
        val at = proj.toGeo(LocalProjection.Pt(mx, my))
        return PeakResult.Found(
            PeakEstimate(
                lat = at.lat, lon = at.lon, radiusM = radius,
                peakCps = best.reading.cps, backgroundCps = backgroundCps, netCpsAt1m = sa / sw / (1 + h2),
                peakWallMs = best.reading.wallMs, readings = n, fixes = usableFixes.size,
            ),
        )
    }

    private class Axis(val cx: Double, val cy: Double, val ux: Double, val uy: Double) {
        fun along(x: Double, y: Double) = (x - cx) * ux + (y - cy) * uy
        fun cross(x: Double, y: Double) = -(x - cx) * uy + (y - cy) * ux
        fun at(u: Double, v: Double) = Pair(cx + u * ux - v * uy, cy + u * uy + v * ux)
    }

    /** Principal axis of a point cloud (through its centroid). */
    private fun principalAxis(pts: List<Pair<Double, Double>>): Axis {
        val cx = pts.sumOf { it.first } / pts.size
        val cy = pts.sumOf { it.second } / pts.size
        var sxx = 0.0; var syy = 0.0; var sxy = 0.0
        for ((x, y) in pts) { sxx += (x - cx) * (x - cx); syy += (y - cy) * (y - cy); sxy += (x - cx) * (y - cy) }
        val ang = 0.5 * kotlin.math.atan2(2 * sxy, sxx - syy)
        return Axis(cx, cy, kotlin.math.cos(ang), kotlin.math.sin(ang))
    }

    /** Position of a moment: a locally weighted line fit of the fixes around it. */
    private class Track(val fixes: List<PeakFix>, val proj: LocalProjection, val params: PeakParams) {
        private val t = DoubleArray(fixes.size) { fixes[it].wallMs / 1000.0 }
        private val x = DoubleArray(fixes.size) { proj.x(fixes[it].lon) }
        private val y = DoubleArray(fixes.size) { proj.y(fixes[it].lat) }
        private val acc = DoubleArray(fixes.size) { (fixes[it].accuracyM ?: DEFAULT_ACCURACY_M).coerceAtLeast(1.0) }
        private var residualSum = 0.0
        private var residualN = 0

        fun at(wallMs: Long): LocalProjection.Pt? {
            val tt = wallMs / 1000.0
            if (tt < t.first() - params.maxFixGapS / 2 || tt > t.last() + params.maxFixGapS / 2) return null
            // The nearest fixes on both sides must not be too far apart in time (a gap is not interpolated).
            val after = t.indexOfFirst { it >= tt }
            val gapOk = when {
                after == 0 -> t[0] - tt <= params.maxFixGapS / 2
                after < 0 -> tt - t.last() <= params.maxFixGapS / 2
                else -> t[after] - t[after - 1] <= params.maxFixGapS
            }
            if (!gapOk) return null
            val h = params.smoothS
            var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var sx = 0.0; var sy = 0.0; var stx = 0.0; var sty = 0.0
            for (i in t.indices) {
                val d = (t[i] - tt) / h
                if (abs(d) >= 1.0) continue
                val tri = 1 - abs(d) * abs(d) * abs(d)
                val wi = tri * tri * tri / (acc[i] * acc[i])
                val dt = t[i] - tt
                s0 += wi; s1 += wi * dt; s2 += wi * dt * dt
                sx += wi * x[i]; sy += wi * y[i]; stx += wi * dt * x[i]; sty += wi * dt * y[i]
            }
            if (s0 <= 0) return null
            val det = s0 * s2 - s1 * s1
            val px: Double
            val py: Double
            if (det > 1e-9 * s0 * s0 * h * h) {
                // Local line: the value at dt = 0 is the intercept.
                px = (s2 * sx - s1 * stx) / det
                py = (s2 * sy - s1 * sty) / det
            } else {
                px = sx / s0
                py = sy / s0
            }
            // Effective number of independent fixes ~ s0 relative to one fix's weight.
            residualSum += 1.0 / sqrt(s0).coerceAtLeast(1e-6)
            residualN++
            return LocalProjection.Pt(px, py)
        }

        /** Mean 1 sigma of the smoothed positions (from the weight sums), m. */
        fun residualM(): Double = if (residualN == 0) 0.0 else residualSum / residualN
    }

    private const val SUB = 4
    private const val STRAIGHT_MIN_M = 6.0
    private const val STRAIGHT_RESIDUAL_FACTOR = 3.0

    /** GPS error does not average away entirely (it is correlated from fix to fix): at least this share of the accuracy stays. */
    private const val GPS_ERROR_SHARE = 0.6
    private const val GRID_MARGIN_M = 12.0
    private const val DEFAULT_ACCURACY_M = 8.0
}

/** Which way the estimated peak lies, relative to where the user faces. */
enum class PeakSide { AHEAD, RIGHT, BEHIND, LEFT }

/** The estimate seen from the user's current position (recomputed as they move). */
data class PeakGuidance(
    val distanceM: Double,
    /** True bearing from the user to the peak, degrees clockwise from north. */
    val bearingDeg: Double,
    /** Bearing relative to the heading (-180, 180], positive = to the right; null without a heading. */
    val relativeDeg: Double?,
    val side: PeakSide?,
    /** The user is already inside the confidence circle: switch to pinpointing. */
    val inside: Boolean,
) {
    companion object {
        fun from(e: PeakEstimate, lat: Double, lon: Double, headingDeg: Double?): PeakGuidance {
            val me = GeoPoint(lat, lon)
            val peak = GeoPoint(e.lat, e.lon)
            val d = Geo.distanceM(me, peak)
            val b = if (d < 0.5) 0.0 else Geo.bearingDeg(me, peak)
            val rel = headingDeg?.takeIf { it.isFinite() && d >= 0.5 }?.let { Geo.relativeDeg(b, it) }
            val side = rel?.let {
                when {
                    abs(it) <= 45 -> PeakSide.AHEAD
                    abs(it) >= 135 -> PeakSide.BEHIND
                    it > 0 -> PeakSide.RIGHT
                    else -> PeakSide.LEFT
                }
            }
            return PeakGuidance(d, b, rel, side, d <= e.radiusM)
        }
    }
}
