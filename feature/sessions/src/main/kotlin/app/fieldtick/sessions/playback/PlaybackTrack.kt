package app.fieldtick.sessions.playback

import androidx.compose.runtime.Immutable
import app.fieldtick.data.db.ChartPoint
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.model.profile.TrackProfile
import kotlin.math.abs

/**
 * Time index of one session for the timeline playback: parallel primitive arrays sorted by time, so a scrub
 * (many per second, tens of thousands of samples) is one binary search and allocates nothing.
 *
 * Only samples with a valid GPS fix are in the track; a session without a track plays back from the
 * (downsampled) chart instead — see [PlaybackIndex].
 *
 * Units: metres, seconds, µSv/h, cps, epoch-ms UTC; unknown values are [Double.NaN].
 */
@Immutable
class PlaybackTrack private constructor(
    val timesMs: LongArray,
    val lat: DoubleArray,
    val lon: DoubleArray,
    val doseMicroSvH: DoubleArray,
    val cps: DoubleArray,
    /** Speed over ground, m/s, smoothed over a few seconds; NaN where unknown (first sample, recording gaps). */
    val speedMps: DoubleArray,
    /** Elevation (smoothed profile elevation when the session has one, else the raw GNSS altitude); NaN = not recorded. */
    val elevationM: DoubleArray,
    /** Distance travelled since the first sample, metres. */
    val distanceM: DoubleArray,
) {
    val size: Int get() = timesMs.size
    val isEmpty: Boolean get() = timesMs.isEmpty()
    val startMs: Long get() = timesMs.first()
    val endMs: Long get() = timesMs.last()

    /** Index of the sample closest in time to [timeMs]; -1 for an empty track. Ties go to the earlier sample. */
    fun nearestIndex(timeMs: Long): Int = PlaybackMath.nearestIndex(timesMs, timeMs)

    /** The reading of sample [index]. */
    fun reading(index: Int): PlaybackReading = PlaybackReading(
        timeMs = timesMs[index],
        doseMicroSvH = doseMicroSvH[index],
        cps = cps[index],
        speedMps = speedMps[index],
        elevationM = elevationM[index],
        distanceM = distanceM[index],
        lat = lat[index],
        lon = lon[index],
    )

    companion object {
        private const val SPEED_WINDOW_MS = 8_000L
        private const val SPEED_MAX_GAP_MS = 30_000L

        /**
         * Builds the index from the session's samples. Samples without a valid position are skipped; [distancesM] is
         * the cumulative distance of each entry of [samples] (gated like the header's distance by the caller; samples the
         * gate rejected simply repeat the last value), same length as [samples].
         *
         * [rawAltitude] false leaves the elevation unknown wherever there is no [profile]: the session screen then shows no
         * elevation profile either, and the readout must agree with it.
         *
         * Returns null when no sample has a usable fix.
         */
        fun build(samples: List<SamplePoint>, distancesM: DoubleArray, profile: TrackProfile? = null, rawAltitude: Boolean = true): PlaybackTrack? {
            require(distancesM.size == samples.size) { "one distance per sample" }
            var lastT = Long.MIN_VALUE
            var sorted = true
            var any = false
            for (s in samples) {
                if (!validFix(s.lat, s.lon)) continue
                if (s.wallMs < lastT) sorted = false
                lastT = s.wallMs
                any = true
            }
            if (!any) return null
            val order: List<Int> = samples.indices.filter { validFix(samples[it].lat, samples[it].lon) }
                .let { idx -> if (sorted) idx else idx.sortedBy { samples[it].wallMs } }
            val t = LongArray(order.size)
            val la = DoubleArray(order.size)
            val lo = DoubleArray(order.size)
            val dose = DoubleArray(order.size)
            val cps = DoubleArray(order.size)
            val el = DoubleArray(order.size)
            val dist = DoubleArray(order.size)
            var m = 0
            var runningMax = 0.0
            for (i in order) {
                val s = samples[i]
                // One entry per instant: a duplicate time adds nothing to scrub and breaks the speed maths.
                if (m > 0 && s.wallMs <= t[m - 1]) continue
                t[m] = s.wallMs
                la[m] = s.lat!!
                lo[m] = s.lon!!
                dose[m] = s.doseRateMicroSvH
                cps[m] = s.cps
                el[m] = if (rawAltitude) s.altitudeM ?: Double.NaN else Double.NaN
                // Cumulative distance never goes backwards, even if the caller's gate was not monotonic.
                runningMax = maxOf(runningMax, distancesM[i].takeIf { it.isFinite() } ?: runningMax)
                dist[m] = runningMax
                m++
            }
            val tt = t.copyOf(m)
            val dd = dist.copyOf(m)
            val elev = el.copyOf(m)
            if (profile != null && profile.points.size >= 2) {
                for (k in 0 until m) elev[k] = interpolateElevation(profile, tt[k])
            }
            return PlaybackTrack(
                timesMs = tt,
                lat = la.copyOf(m),
                lon = lo.copyOf(m),
                doseMicroSvH = dose.copyOf(m),
                cps = cps.copyOf(m),
                speedMps = speeds(tt, dd),
                elevationM = elev,
                distanceM = dd,
            )
        }

        private fun validFix(lat: Double?, lon: Double?): Boolean =
            lat != null && lon != null && lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

        /** Linear interpolation of the profile elevation at [t]; clamps to the first/last point. */
        private fun interpolateElevation(p: TrackProfile, t: Long): Double {
            val pts = p.points
            if (t <= pts.first().wallMs) return pts.first().elevationM
            if (t >= pts.last().wallMs) return pts.last().elevationM
            var lo = 0
            var hi = pts.lastIndex
            while (hi - lo > 1) {
                val mid = (lo + hi) ushr 1
                if (pts[mid].wallMs <= t) lo = mid else hi = mid
            }
            val a = pts[lo]
            val b = pts[hi]
            val span = (b.wallMs - a.wallMs).toDouble()
            if (span <= 0 || b.gapBefore) return a.elevationM
            return a.elevationM + (b.elevationM - a.elevationM) * ((t - a.wallMs) / span)
        }

        /** Speed from the distance covered in the last [SPEED_WINDOW_MS] (two-pointer, O(n)). */
        internal fun speeds(t: LongArray, d: DoubleArray): DoubleArray {
            val out = DoubleArray(t.size) { Double.NaN }
            var lo = 0
            for (i in 1 until t.size) {
                while (lo < i - 1 && t[i] - t[lo + 1] >= SPEED_WINDOW_MS) lo++
                val dt = t[i] - t[lo]
                if (dt <= 0 || dt > SPEED_MAX_GAP_MS + SPEED_WINDOW_MS) continue
                out[i] = ((d[i] - d[lo]) / (dt / 1000.0)).coerceAtLeast(0.0)
            }
            if (t.size > 1) out[0] = out[1]
            return out
        }
    }
}

/** What the readout shows for one instant. NaN = unknown. */
@Immutable
data class PlaybackReading(
    val timeMs: Long,
    val doseMicroSvH: Double,
    val cps: Double,
    val speedMps: Double = Double.NaN,
    val elevationM: Double = Double.NaN,
    val distanceM: Double = Double.NaN,
    val lat: Double = Double.NaN,
    val lon: Double = Double.NaN,
) {
    val hasPosition: Boolean get() = lat.isFinite() && lon.isFinite()
}

/**
 * Everything the playback needs to answer "what was the reading at time t": the GPS track when there is one, else
 * the chart buckets. Both are binary-searched, so a scrub never scans.
 */
@Immutable
class PlaybackIndex(
    val track: PlaybackTrack?,
    private val chartTimesMs: LongArray = LongArray(0),
    private val chartDose: DoubleArray = DoubleArray(0),
    private val chartCps: DoubleArray = DoubleArray(0),
) {
    val isEmpty: Boolean get() = (track?.isEmpty ?: true) && chartTimesMs.isEmpty()

    /** First and last time with data (the track's, widened by the chart's), or null when empty. */
    val firstMs: Long? get() = listOfNotNull(track?.takeIf { !it.isEmpty }?.startMs, chartTimesMs.firstOrNull()).minOrNull()
    val lastMs: Long? get() = listOfNotNull(track?.takeIf { !it.isEmpty }?.endMs, chartTimesMs.lastOrNull()).maxOrNull()

    /**
     * The reading nearest to [timeMs]; null when there is no data at all. The GPS track's sample when one is close; inside
     * a stretch without a fix (an adit, a building, a tunnel) the nearest fix can be minutes away, and the chart, which has
     * every reading, says what the dose was at [timeMs] instead (without a position).
     */
    fun readingAt(timeMs: Long): PlaybackReading? {
        val tr = track?.takeIf { !it.isEmpty }
        val ci = PlaybackMath.nearestIndex(chartTimesMs, timeMs)
        if (tr != null) {
            val ti = tr.nearestIndex(timeMs)
            val trackGap = abs(tr.timesMs[ti] - timeMs)
            if (ci < 0 || trackGap <= TRACK_GAP_MS || trackGap <= abs(chartTimesMs[ci] - timeMs)) return tr.reading(ti)
        }
        if (ci < 0) return null
        return PlaybackReading(chartTimesMs[ci], chartDose[ci], chartCps[ci])
    }

    /** The map position nearest to [timeMs] (the user's own track), or null without a GPS track. */
    fun positionAt(timeMs: Long): PlaybackReading? = track?.takeIf { !it.isEmpty }?.let { it.reading(it.nearestIndex(timeMs)) }

    /** Time of the track sample nearest to a map tap at ([lat], [lon]); null without a track. Linear scan: taps are rare. */
    fun timeNearestTo(lat: Double, lon: Double): Long? {
        val tr = track?.takeIf { !it.isEmpty } ?: return null
        var best = -1
        var bestD = Double.MAX_VALUE
        val cosLat = kotlin.math.cos(Math.toRadians(lat))
        for (i in 0 until tr.size) {
            val dy = tr.lat[i] - lat
            val dx = (tr.lon[i] - lon) * cosLat
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = i }
        }
        return if (best < 0) null else tr.timesMs[best]
    }

    companion object {
        val EMPTY = PlaybackIndex(null)

        /** A track sample at most this far from the cursor is the reading there (the speed maths allows gaps this long too). */
        const val TRACK_GAP_MS = 30_000L

        fun of(track: PlaybackTrack?, chart: List<ChartPoint>): PlaybackIndex {
            val sorted = chart.sortedBy { it.wallMs }
            return PlaybackIndex(
                track,
                LongArray(sorted.size) { sorted[it].wallMs },
                DoubleArray(sorted.size) { sorted[it].doseAvg },
                DoubleArray(sorted.size) { sorted[it].cpsAvg },
            )
        }
    }
}

/** Pure time maths of the timeline (unit-tested). */
object PlaybackMath {
    /** Index of the element of sorted [times] nearest to [t]; ties go to the earlier one; -1 when empty. */
    fun nearestIndex(times: LongArray, t: Long): Int {
        if (times.isEmpty()) return -1
        var lo = 0
        var hi = times.size - 1
        if (t <= times[lo]) return lo
        if (t >= times[hi]) return hi
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (times[mid] <= t) lo = mid else hi = mid
        }
        return if (abs(t - times[lo]) <= abs(times[hi] - t)) lo else hi
    }

    /** Position of [timeMs] in [startMs]..[endMs] as 0..1 (clamped); 0 for an empty range. */
    fun fraction(timeMs: Long, startMs: Long, endMs: Long): Float {
        if (endMs <= startMs) return 0f
        return ((timeMs - startMs).toDouble() / (endMs - startMs)).coerceIn(0.0, 1.0).toFloat()
    }

    /** Inverse of [fraction]. */
    fun timeAt(fraction: Float, startMs: Long, endMs: Long): Long {
        if (endMs <= startMs) return startMs
        return startMs + (fraction.toDouble().coerceIn(0.0, 1.0) * (endMs - startMs)).toLong()
    }

    /** Playback time after [dtNanos] of wall-clock time at [factor]× real time, clamped to [endMs]. */
    fun advance(cursorMs: Long, dtNanos: Long, factor: Double, endMs: Long): Long {
        val step = (dtNanos / 1_000_000.0 * factor).toLong()
        return (cursorMs + step).coerceAtMost(endMs)
    }

    /**
     * Whole milliseconds of session time for one frame of [dtNanos] at [factor]× real time, and the fraction left over for
     * the next frame ([carryMs] is the one left by the previous frame). Dropping that fraction every frame played a 1×
     * walk 4 % slow at 60 Hz (16 ms per 16.67 ms frame).
     */
    fun step(dtNanos: Long, factor: Double, carryMs: Double): Pair<Long, Double> {
        val exact = dtNanos / 1_000_000.0 * factor + carryMs
        val whole = kotlin.math.floor(exact)
        return whole.toLong() to (exact - whole)
    }
}
