package app.fieldtick.sessions.chart

import app.fieldtick.model.profile.ElevationProfiles
import app.fieldtick.model.profile.TrackProfile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What the profile chart's x axis measures. */
enum class ProfileAxis { DISTANCE, TIME }

/** Visible part of the x axis, in axis units (metres of track, or milliseconds since the start). */
data class ProfileViewport(val from: Double, val to: Double) {
    val span: Double get() = to - from
}

/** One drawn column of the dose line: [index] is the profile point it starts at (x position and colour), [mean] the line, [max] the peak. */
data class DoseColumn(val index: Int, val mean: Double, val max: Double)

/**
 * The geometry of the elevation + dose profile chart, kept free of Compose so it can be unit-tested: x positions per
 * axis mode, visible ranges with padding, zoom/pan clamping, the nearest point to a touch, find markers and the
 * "segments" TalkBack / keyboard users step through.
 */
class ProfileChartModel(val profile: TrackProfile, val axis: ProfileAxis, private val findTimesMs: List<Long> = emptyList()) {
    private val points = profile.points

    /** Axis value of each point. */
    val xs: DoubleArray = DoubleArray(points.size) { axisValue(it) }

    /** Full extent of the axis (never zero wide). */
    val full: ProfileViewport = ProfileViewport(xs.first(), max(xs.last(), xs.first() + 1.0))

    private fun axisValue(i: Int): Double = when (axis) {
        ProfileAxis.DISTANCE -> points[i].distanceM
        ProfileAxis.TIME -> (points[i].wallMs - points.first().wallMs).toDouble()
    }

    fun x(i: Int): Double = xs[i]

    /** Indices of the points inside [vp], plus one neighbour either side so lines run off the plot edge. */
    fun visible(vp: ProfileViewport): IntRange {
        if (points.isEmpty()) return IntRange.EMPTY
        var lo = nearestIndex(vp.from)
        var hi = nearestIndex(vp.to)
        while (lo > 0 && xs[lo] > vp.from) lo--
        while (hi < xs.lastIndex && xs[hi] < vp.to) hi++
        return lo..hi
    }

    /** Elevation axis range over the visible part, padded so the line never touches the frame. */
    fun elevationRange(vp: ProfileViewport): Pair<Double, Double> {
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (i in visible(vp)) { lo = min(lo, points[i].elevationM); hi = max(hi, points[i].elevationM) }
        val pad = max((hi - lo) * 0.12, 5.0)
        return (lo - pad) to (hi + pad)
    }

    /** Dose-rate axis range over the visible part: from zero to the peak plus headroom. */
    fun doseRange(vp: ProfileViewport): Pair<Double, Double> {
        var hi = 0.0
        for (i in visible(vp)) hi = max(hi, points[i].doseMaxMicroSvH)
        return 0.0 to (if (hi > 0) hi * 1.15 else 1.0)
    }

    /**
     * The dose line as the dose-rate chart draws it: the profile points merged into time columns by the very same
     * [ChartEnvelope.downsample] (one column per 2 px of plot width, scaled up when zoomed so the density holds),
     * one run per recording gap. Columns are by time, so distance and time axes get identical values.
     */
    fun doseRuns(plotWidthPx: Int, vp: ProfileViewport): List<List<DoseColumn>> {
        val t0 = profile.startMs
        val t1 = profile.endMs.coerceAtLeast(t0 + 1)
        val zoom = if (vp.span > 0) full.span / vp.span else 1.0
        val columns = (plotWidthPx.coerceAtLeast(1) / 2 * zoom).toInt().coerceIn(1, 100_000)
        val indexByTime = HashMap<Long, Int>()
        points.forEachIndexed { i, p -> indexByTime.putIfAbsent(p.wallMs, i) }
        val runs = ArrayList<List<DoseColumn>>()
        var start = 0
        for (i in 1..points.size) {
            if (i < points.size && !points[i].gapBefore) continue
            val env = (start until i).map { k ->
                val p = points[k]
                EnvelopePoint(p.wallMs, p.doseRateMicroSvH, p.doseRateMicroSvH, p.doseMaxMicroSvH, 1)
            }
            runs += ChartEnvelope.downsample(env, columns, t0, t1).map { DoseColumn(indexByTime.getValue(it.tMs), it.avg, it.max) }
            start = i
        }
        return runs
    }

    /** Index of the point nearest to the axis value [x]. */
    fun nearestIndex(x: Double): Int {
        var lo = 0
        var hi = xs.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (xs[mid] < x) lo = mid + 1 else hi = mid
        }
        return if (lo > 0 && abs(xs[lo - 1] - x) <= abs(xs[lo] - x)) lo - 1 else lo
    }

    /** Index of the point closest in time to [wallMs] (a selection coming from the other chart or the map). */
    fun indexOfTime(wallMs: Long): Int = profile.indexAtTime(wallMs)

    /** Zooms by [factor] (> 1 zooms in) around the axis value [center]; clamped to the data and to a minimum span. */
    fun zoom(vp: ProfileViewport, factor: Double, center: Double): ProfileViewport {
        if (!factor.isFinite() || factor <= 0) return vp
        val minSpan = full.span * MIN_SPAN_FRACTION
        val span = (vp.span / factor).coerceIn(min(minSpan, full.span), full.span)
        val rel = if (vp.span > 0) ((center - vp.from) / vp.span).coerceIn(0.0, 1.0) else 0.5
        return clamp(ProfileViewport(center - rel * span, center - rel * span + span))
    }

    /** Pans by [dx] axis units, staying inside the data. */
    fun pan(vp: ProfileViewport, dx: Double): ProfileViewport = clamp(ProfileViewport(vp.from + dx, vp.to + dx))

    fun clamp(vp: ProfileViewport): ProfileViewport {
        val span = vp.span.coerceIn(0.0, full.span)
        val from = vp.from.coerceIn(full.from, full.to - span)
        return ProfileViewport(from, from + span)
    }

    fun isZoomed(vp: ProfileViewport): Boolean = vp.span < full.span * 0.999

    /** Where the finds sit on the chart: (axis value, elevation) of the point nearest in time; finds outside the track are skipped. */
    fun findMarkers(): List<Pair<Double, Double>> = findTimesMs.mapNotNull { t ->
        if (t < profile.startMs - FIND_SLACK_MS || t > profile.endMs + FIND_SLACK_MS) return@mapNotNull null
        val i = indexOfTime(t)
        xs[i] to points[i].elevationM
    }

    /**
     * Boundaries of the [count] equal segments of [vp] that screen-reader and keyboard users step through, as point
     * indices (one more than [count], without repeats).
     */
    fun segmentStops(vp: ProfileViewport, count: Int = SEGMENTS): List<Int> {
        val n = count.coerceAtLeast(1)
        return (0..n).map { nearestIndex(vp.from + vp.span * it / n) }.distinct()
    }

    /** The stop after / before [current] (null = none yet), clamped at the ends. */
    fun stepSegment(current: Int?, vp: ProfileViewport, forward: Boolean): Int {
        val stops = segmentStops(vp)
        if (current == null) return if (forward) stops.first() else stops.last()
        return if (forward) stops.firstOrNull { it > current } ?: stops.last() else stops.lastOrNull { it < current } ?: stops.first()
    }

    /** Tick values for the x axis in [vp]: kilometres/metres on distance, whole minutes/hours on time. */
    fun xTicks(vp: ProfileViewport, count: Int): List<Double> {
        val c = count.coerceAtLeast(2)
        return when (axis) {
            ProfileAxis.DISTANCE -> ElevationProfiles.niceTicks(vp.from, vp.to, c)
            ProfileAxis.TIME -> timeTicks(vp.from, vp.to, c)
        }
    }

    private fun timeTicks(from: Double, to: Double, count: Int): List<Double> {
        val steps = doubleArrayOf(
            10e3, 30e3, 60e3, 2 * 60e3, 5 * 60e3, 10 * 60e3, 15 * 60e3, 30 * 60e3, 3_600e3, 2 * 3_600e3, 3 * 3_600e3, 6 * 3_600e3, 12 * 3_600e3,
        )
        val span = to - from
        val step = steps.firstOrNull { span / it <= count } ?: steps.last()
        val out = ArrayList<Double>()
        var t = kotlin.math.ceil(from / step) * step
        while (t <= to + 1e-6) { out += t; t += step }
        return out
    }

    companion object {
        /** Deepest zoom: 1/20 of the whole track. */
        const val MIN_SPAN_FRACTION = 0.05
        const val SEGMENTS = 12
        private const val FIND_SLACK_MS = 60_000L
    }
}
