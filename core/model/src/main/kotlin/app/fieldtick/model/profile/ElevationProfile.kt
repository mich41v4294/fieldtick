package app.fieldtick.model.profile

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Elevation + dose profile of a walked track. Pure Kotlin, no Android, no network: the elevation comes only from
 * what the session recorded (GNSS altitude, and the phone barometer's pressure when it had one). It is never
 * looked up in a terrain model.
 *
 * GNSS altitude is noisy (several metres, and it wanders while standing still), so raw sums of up/down steps
 * overstate the climb massively. The pipeline is: fill gaps → running median (kills spikes) → short moving average
 * → hysteresis ascent/descent counting (a rise or fall only counts once it exceeds a threshold). A barometer is
 * far quieter and smoother, so when most samples carry a pressure the relative altitude comes from it, anchored to
 * the GNSS altitude (median offset), with a finer threshold.
 */

/** One recorded sample that has a usable position, in recording order. Distance is the session's own gated distance. */
data class ProfileInput(
    val wallMs: Long,
    /** Cumulative walked distance at this sample, metres, as the recorder counts it (so it matches the header). */
    val distanceM: Double,
    val lat: Double,
    val lon: Double,
    val altitudeM: Double?,
    val pressureHpa: Double?,
    val doseRateMicroSvH: Double,
)

enum class ElevationSource { GNSS, BAROMETER }

/**
 * One chart point (one bucket of consecutive samples). [doseRateMicroSvH] is the bucket's mean, exactly like the
 * dose-rate chart's average line (SQL `AVG` per bucket), so the line is smooth; [doseMaxMicroSvH] is the bucket's
 * peak (the dose chart's band top), so a hot spot is never averaged away: peak marker and tooltips use it.
 */
data class ProfilePoint(
    val wallMs: Long,
    val distanceM: Double,
    val elevationM: Double,
    val doseRateMicroSvH: Double,
    val lat: Double,
    val lon: Double,
    /** True when a long recording gap (link lost, resumed session) precedes this point: the chart line breaks here. */
    val gapBefore: Boolean = false,
    /** Highest dose rate of the bucket; equals [doseRateMicroSvH] for an unaveraged point. */
    val doseMaxMicroSvH: Double = doseRateMicroSvH,
)

/** Tuning of the altitude smoothing. */
data class ElevationSmoothing(
    val medianWindow: Int,
    val averageWindow: Int,
    /** A rise/fall counts as ascent/descent only once it exceeds this many metres. */
    val hysteresisM: Double,
) {
    companion object {
        /** GNSS vertical error is typically 3–10 m. */
        val GNSS = ElevationSmoothing(medianWindow = 9, averageWindow = 5, hysteresisM = 4.0)

        /** Pressure altitude is stable to well under a metre. */
        val BAROMETER = ElevationSmoothing(medianWindow = 5, averageWindow = 3, hysteresisM = 1.5)
    }
}

data class TrackProfile(
    /** Downsampled for drawing (≤ [ElevationProfiles.MAX_POINTS]); ascending in time and in distance. */
    val points: List<ProfilePoint>,
    val source: ElevationSource,
    /** Totals over the full-resolution smoothed series, not the drawn points. */
    val ascentM: Double,
    val descentM: Double,
    val minElevationM: Double,
    val maxElevationM: Double,
    val totalDistanceM: Double,
    /** Index into [points] of the point with the highest peak dose (the global maximum is always the peak of its bucket). */
    val maxDoseIndex: Int,
    /** False when the elevation is relative to the first sample (barometer without any GNSS altitude to anchor on). */
    val absolute: Boolean = true,
) {
    val startMs: Long get() = points.first().wallMs
    val endMs: Long get() = points.last().wallMs
    val maxDosePoint: ProfilePoint get() = points[maxDoseIndex]

    /** Index of the point closest in time to [wallMs]. */
    fun indexAtTime(wallMs: Long): Int = nearest(wallMs.toDouble()) { points[it].wallMs.toDouble() }

    /** Index of the point closest along the track to [distanceM]. */
    fun indexAtDistance(distanceM: Double): Int = nearest(distanceM) { points[it].distanceM }

    private inline fun nearest(target: Double, key: (Int) -> Double): Int {
        var lo = 0
        var hi = points.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (key(mid) < target) lo = mid + 1 else hi = mid
        }
        return if (lo > 0 && abs(key(lo - 1) - target) <= abs(key(lo) - target)) lo - 1 else lo
    }
}

object ElevationProfiles {
    /** Same resolution as the dose-rate chart's SQL buckets; the chart merges them further to its width. */
    const val MAX_POINTS = 600

    /** Fewer samples with an altitude than this: no profile (a handful of fixes is not a track). */
    const val MIN_SAMPLES = 10

    /** A smoothed series spanning less than this (metres) is a constant, not a measurement. */
    private const val CONSTANT_SPAN_M = 0.05

    /** A gap between consecutive samples longer than this breaks the drawn line. */
    const val GAP_MS = 120_000L

    /** Pressure sanity window; anything else is a sensor glitch (the phone is not at 9 km or inside a vacuum). */
    private const val MIN_HPA = 300.0
    private const val MAX_HPA = 1100.0

    /** Share of samples that must carry a valid pressure before the barometer is preferred over GNSS. */
    private const val BARO_COVERAGE = 0.8

    /** Share of samples that must carry a GNSS altitude before it is trusted (missing ones are interpolated). */
    private const val GNSS_COVERAGE = 0.5

    /** ICAO standard atmosphere: height (m) for pressure [hPa] relative to [seaLevelHpa]. */
    fun pressureToAltitudeM(hPa: Double, seaLevelHpa: Double = 1013.25): Double =
        44_330.0 * (1.0 - (hPa / seaLevelHpa).pow(0.1903))

    /** Median filter with a window of [window] samples (odd; clamped at the ends). */
    fun median(values: DoubleArray, window: Int): DoubleArray {
        val n = values.size
        val w = window.coerceAtLeast(1) or 1
        if (n == 0 || w == 1) return values.copyOf()
        val half = w / 2
        val out = DoubleArray(n)
        val buf = DoubleArray(w)
        for (i in 0 until n) {
            val from = max(0, i - half)
            val to = min(n - 1, i + half)
            val len = to - from + 1
            for (k in 0 until len) buf[k] = values[from + k]
            java.util.Arrays.sort(buf, 0, len)
            out[i] = if (len % 2 == 1) buf[len / 2] else (buf[len / 2 - 1] + buf[len / 2]) / 2.0
        }
        return out
    }

    /** Centred moving average of [window] samples (clamped at the ends). */
    fun movingAverage(values: DoubleArray, window: Int): DoubleArray {
        val n = values.size
        val w = window.coerceAtLeast(1) or 1
        if (n == 0 || w == 1) return values.copyOf()
        val half = w / 2
        val out = DoubleArray(n)
        for (i in 0 until n) {
            val from = max(0, i - half)
            val to = min(n - 1, i + half)
            var sum = 0.0
            for (k in from..to) sum += values[k]
            out[i] = sum / (to - from + 1)
        }
        return out
    }

    fun smooth(values: DoubleArray, smoothing: ElevationSmoothing): DoubleArray =
        movingAverage(median(values, smoothing.medianWindow), smoothing.averageWindow)

    /**
     * Total ascent and descent of [series] with hysteresis: the reference level only moves once the series has
     * moved [hysteresisM] away from it, and exactly that movement is counted. Noise below the threshold adds nothing.
     */
    fun ascentDescent(series: DoubleArray, hysteresisM: Double): Pair<Double, Double> {
        if (series.isEmpty()) return 0.0 to 0.0
        var ref = series[0]
        var up = 0.0
        var down = 0.0
        for (v in series) {
            val d = v - ref
            if (d >= hysteresisM) {
                up += d; ref = v
            } else if (-d >= hysteresisM) {
                down += -d; ref = v
            }
        }
        return up to down
    }

    /** Linear interpolation over NaN gaps; the ends take the nearest valid value. Null when nothing is valid. */
    internal fun fillGaps(values: DoubleArray): DoubleArray? {
        val first = values.indexOfFirst { !it.isNaN() }
        if (first < 0) return null
        val out = values.copyOf()
        for (i in 0 until first) out[i] = out[first]
        var prev = first
        var i = first + 1
        while (i < out.size) {
            if (out[i].isNaN()) {
                var next = i
                while (next < out.size && out[next].isNaN()) next++
                if (next == out.size) {
                    for (k in i until out.size) out[k] = out[prev]
                } else {
                    for (k in i until next) out[k] = out[prev] + (out[next] - out[prev]) * (k - prev) / (next - prev)
                }
                i = next
            } else {
                prev = i
                i++
            }
        }
        return out
    }

    /**
     * Builds the profile of [inputs] (recording order, only samples with a position), or null when there is not
     * enough altitude information (fewer than [MIN_SAMPLES] usable samples, or the altitude is absent / constant 0,
     * as some imported logs write).
     */
    fun build(inputs: List<ProfileInput>, maxPoints: Int = MAX_POINTS): TrackProfile? {
        val n = inputs.size
        if (n < MIN_SAMPLES) return null

        val gnss = DoubleArray(n) { inputs[it].altitudeM?.takeIf { a -> a.isFinite() } ?: Double.NaN }
        val gnssCount = gnss.count { !it.isNaN() }
        val gnssUsable = gnssCount >= max(MIN_SAMPLES, (n * GNSS_COVERAGE).toInt()) &&
            gnss.any { !it.isNaN() && it != 0.0 }

        val baro = DoubleArray(n) {
            val p = inputs[it].pressureHpa
            if (p != null && p.isFinite() && p in MIN_HPA..MAX_HPA) pressureToAltitudeM(p) else Double.NaN
        }
        val baroUsable = baro.count { !it.isNaN() } >= max(MIN_SAMPLES, (n * BARO_COVERAGE).toInt())

        val series: DoubleArray
        val source: ElevationSource
        var absolute = true
        val smoothing: ElevationSmoothing
        if (baroUsable) {
            source = ElevationSource.BAROMETER
            smoothing = ElevationSmoothing.BAROMETER
            val filled = fillGaps(baro) ?: return null
            // Anchor the relative pressure altitude to the GNSS altitude with the median offset (robust to GNSS noise).
            val diffs = ArrayList<Double>()
            for (i in 0 until n) if (!gnss[i].isNaN() && !baro[i].isNaN()) diffs += gnss[i] - baro[i]
            val offset = if (gnssUsable && diffs.size >= MIN_SAMPLES) {
                diffs.sort()
                val m = diffs.size
                if (m % 2 == 1) diffs[m / 2] else (diffs[m / 2 - 1] + diffs[m / 2]) / 2.0
            } else {
                absolute = false
                -filled[0]
            }
            series = DoubleArray(n) { filled[it] + offset }
        } else if (gnssUsable) {
            source = ElevationSource.GNSS
            smoothing = ElevationSmoothing.GNSS
            series = fillGaps(gnss) ?: return null
        } else {
            return null
        }

        val smooth = smooth(series, smoothing)
        val (up, down) = ascentDescent(smooth, smoothing.hysteresisM)
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (v in smooth) { lo = min(lo, v); hi = max(hi, v) }
        // A barometer relative to its own start that never moved (a stuck or simulated pressure sensor, with no GNSS
        // altitude to anchor it) says nothing about elevation: "no profile", never a row of zeros.
        if (!absolute && hi - lo < CONSTANT_SPAN_M) return null

        // One point per bucket of consecutive samples: the bucket's mean dose rate (the dose-rate chart averages per
        // bucket too, so both lines are equally smooth) at the hottest sample's position, its peak kept in doseMaxMicroSvH.
        // Bucketing is by sample order, so the values are the same whichever x axis (distance or time) draws them.
        val perBucket = max(1, (n + maxPoints - 1) / maxPoints)
        val points = ArrayList<ProfilePoint>(min(n, maxPoints))
        var maxIdx = 0
        var maxDose = Double.NEGATIVE_INFINITY
        var i = 0
        var prevEnd = -1
        while (i < n) {
            val end = min(n, i + perBucket)
            var hot = i
            var sum = 0.0
            for (k in i until end) { sum += dose(inputs[k]); if (dose(inputs[k]) > dose(inputs[hot])) hot = k }
            val s = inputs[hot]
            val mean = sum / (end - i)
            val gap = prevEnd >= 0 && inputs[i].wallMs - inputs[prevEnd].wallMs > GAP_MS
            points += ProfilePoint(s.wallMs, s.distanceM, smooth[hot], mean, s.lat, s.lon, gapBefore = gap, doseMaxMicroSvH = dose(s))
            if (dose(s) > maxDose) { maxDose = dose(s); maxIdx = points.lastIndex }
            prevEnd = end - 1
            i = end
        }
        return TrackProfile(
            points = points,
            source = source,
            ascentM = up,
            descentM = down,
            minElevationM = lo,
            maxElevationM = hi,
            totalDistanceM = inputs.last().distanceM,
            maxDoseIndex = maxIdx,
            absolute = absolute,
        )
    }

    private fun dose(s: ProfileInput): Double = if (s.doseRateMicroSvH.isFinite()) s.doseRateMicroSvH else 0.0

    /** "Nice" tick values covering [lo]..[hi] with about [count] steps (1/2/5 × 10^n). */
    fun niceTicks(lo: Double, hi: Double, count: Int = 4): List<Double> {
        if (!lo.isFinite() || !hi.isFinite() || hi <= lo) return listOf(lo)
        val raw = (hi - lo) / count.coerceAtLeast(1)
        val mag = 10.0.pow(kotlin.math.floor(kotlin.math.log10(raw)))
        val step = listOf(1.0, 2.0, 5.0, 10.0).map { it * mag }.first { it >= raw }
        val out = ArrayList<Double>()
        var v = kotlin.math.ceil(lo / step) * step
        while (v <= hi + step * 1e-6) {
            out += v
            v += step
        }
        return out
    }
}
