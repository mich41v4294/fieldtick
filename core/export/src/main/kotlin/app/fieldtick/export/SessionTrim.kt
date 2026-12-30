package app.fieldtick.export

import app.fieldtick.geo.DistanceAccumulator
import app.fieldtick.geo.DistanceFilterConfig
import app.fieldtick.model.coverage.Geo

/**
 * How much of each end of a walk a share leaves out (Settings › Sharing › "Hide the start and end of shared tracks", and the
 * "Trim start and end" control of every share and export sheet). Both ends are trimmed alike; `0` = that rule is off.
 *
 * - [meters]: everything until the track is first more than this far (straight line) from where it started, and everything
 *   after it last was more than this far from where it ended. A circle, not a distance along the track: GPS jitter while the
 *   phone lies on a table at home adds up to hundreds of metres of "walking", a circle does not move.
 * - [minutes]: the first and the last this many minutes.
 *
 * With both set, each end loses whichever part is longer.
 */
data class TrimSpec(val meters: Int = 0, val minutes: Int = 0) {
    val isOff: Boolean get() = meters <= 0 && minutes <= 0

    companion object {
        val OFF = TrimSpec()

        /** The distance levels every selector offers (`0` = off). */
        val METER_CHOICES: List<Int> = app.fieldtick.model.SharingConfig.TRIM_METER_CHOICES

        /** The time levels every selector offers (`0` = off). */
        val MINUTE_CHOICES: List<Int> = app.fieldtick.model.SharingConfig.TRIM_MINUTE_CHOICES

        /** The Settings default (Settings › Sharing), snapped to the offered levels. */
        fun of(meters: Int, minutes: Int): TrimSpec = TrimSpec(
            METER_CHOICES.minBy { kotlin.math.abs(it - meters.coerceAtLeast(0)) },
            MINUTE_CHOICES.minBy { kotlin.math.abs(it - minutes.coerceAtLeast(0)) },
        )
    }
}

/** The part of one walk the user kept with the "Trim start and end" slider: readings with `fromMs <= wallMs <= toMs`. */
data class KeptRange(val fromMs: Long, val toMs: Long)

/**
 * A share's trim choice: the ranges the user set with the slider, by session id, and the rule ([spec], the Settings default)
 * for every walk without one (a share made before the slider had loaded, car exports, friends' tracks). Off = nothing is cut.
 */
data class ShareTrim(val spec: TrimSpec = TrimSpec.OFF, val ranges: Map<Long, KeptRange> = emptyMap()) {
    val isOff: Boolean get() = spec.isOff && ranges.isEmpty()

    companion object {
        val OFF = ShareTrim()
    }
}

/**
 * The part of one walk a share keeps: everything with `fromMs <= wallMs <= toMs`. Untrimmed windows keep everything (also
 * finds and events outside the samples' time range).
 */
data class TrimWindow(
    val fromMs: Long,
    val toMs: Long,
    /** Something is cut (the spec is on and the walk had readings). */
    val trimmed: Boolean,
    /** Trimming would leave fewer than two readings (or two positions, when the walk has any): the share must not go out. */
    val blocked: Boolean,
    /** How much time is cut at the start and at the end. */
    val startCutMs: Long = 0,
    val endCutMs: Long = 0,
) {
    fun keeps(wallMs: Long): Boolean = !trimmed || wallMs in fromMs..toMs

    companion object {
        val ALL = TrimWindow(Long.MIN_VALUE, Long.MAX_VALUE, trimmed = false, blocked = false)
    }
}

/** Totals of the kept part of a walk, for the statistics a shared copy recomputes. */
data class TrimStats(
    val firstMs: Long,
    val lastMs: Long,
    val maxDoseRate: Double,
    val maxCps: Double,
    /** Dose by the trapezoid rule over µSv/h (gaps over [SessionTrim.MAX_DOSE_GAP_MS] count nothing). */
    val doseMicroSv: Double,
    /** Length of the track over usable fixes (poor accuracy and implausible jumps left out). */
    val distanceM: Double,
    /** Position of the highest dose rate among the readings that have one; null without positions. */
    val hottestLat: Double?,
    val hottestLon: Double?,
)

/**
 * Trimming the start and end of a walk for sharing: the one rule every share and export path applies (trip files, GPX, KML,
 * GeoJSON, CSV, `.rctrk`, the Žhavá místa summary, car-mode exports), so they all cut the same part. Pure: callers pass their
 * own rows with accessors and filter them by the returned [TrimWindow]. Never touches stored data.
 */
object SessionTrim {
    /** A first/last fix less accurate than this is not trusted as the walk's start or end point. */
    const val POOR_ACCURACY_M: Double = 100.0

    /** Readings further apart than this add no dose (the recorder uses 10 s; imported logs are often sparser). */
    const val MAX_DOSE_GAP_MS: Long = 60_000L

    /** Faster than this between two fixes is a bad fix, not distance (as in group tracks). */
    private const val MAX_SPEED_MPS = 40.0

    /** Fixes less accurate than this do not add distance. */
    private const val DISTANCE_ACCURACY_M = 50.0

    fun validPosition(lat: Double?, lon: Double?): Boolean =
        lat != null && lon != null && lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

    /**
     * The kept window of one walk whose readings are [items] (any order; duplicate times are fine). Readings without a valid
     * position count for the time rule and for "is anything left", not for the distance rule. [spec] off, or no readings: [TrimWindow.ALL].
     */
    fun <T> window(
        items: List<T>,
        spec: TrimSpec,
        wallMs: (T) -> Long,
        lat: (T) -> Double?,
        lon: (T) -> Double?,
        accuracyM: (T) -> Double? = { null },
    ): TrimWindow {
        if (spec.isOff || items.isEmpty()) return TrimWindow.ALL
        val sorted = items.sortedBy(wallMs)
        val first = wallMs(sorted.first())
        val last = wallMs(sorted.last())
        var from = first
        var to = last
        if (spec.minutes > 0) {
            val cut = spec.minutes * 60_000L
            from = maxOf(from, first + cut)
            to = minOf(to, last - cut)
        }
        val fixes = sorted.filter { validPosition(lat(it), lon(it)) }
        if (spec.meters > 0 && fixes.isNotEmpty()) {
            val r = spec.meters.toDouble()
            fun acc(t: T) = accuracyM(t)?.takeIf { it.isFinite() && it > 0 } ?: 0.0
            // A first fix is often a coarse cold-start one: the start is the first fix that can be trusted.
            val startAnchor = fixes.firstOrNull { acc(it) <= POOR_ACCURACY_M } ?: fixes.first()
            val endAnchor = fixes.lastOrNull { acc(it) <= POOR_ACCURACY_M } ?: fixes.last()
            // Out of the circle only when the uncertainty of both fixes still keeps it out: an indoor jump does not end the cut, and
            // a start fix that is itself a few tens of metres off the door widens the circle instead of shrinking it.
            fun outside(t: T, anchor: T) = Geo.distanceM(lat(anchor)!!, lon(anchor)!!, lat(t)!!, lon(t)!!) - acc(t) - acc(anchor) > r
            val leave = fixes.firstOrNull { wallMs(it) >= wallMs(startAnchor) && outside(it, startAnchor) }
            val arrive = fixes.lastOrNull { wallMs(it) <= wallMs(endAnchor) && outside(it, endAnchor) }
            if (leave == null || arrive == null) return blocked(first, last)
            from = maxOf(from, wallMs(leave))
            to = minOf(to, wallMs(arrive))
        }
        if (from > to) return blocked(first, last)
        val keptReadings = sorted.count { wallMs(it) in from..to }
        val keptFixes = fixes.count { wallMs(it) in from..to }
        val blocked = keptReadings < 2 || (fixes.isNotEmpty() && keptFixes < 2)
        return TrimWindow(from, to, trimmed = true, blocked = blocked, startCutMs = from - first, endCutMs = last - to)
    }

    /**
     * The window of a walk the user trimmed by hand to [range]. Untrimmed when the range covers every reading; blocked when
     * fewer than two readings (or two positions, when the walk has any) would be left.
     */
    fun <T> window(items: List<T>, range: KeptRange, wallMs: (T) -> Long, lat: (T) -> Double?, lon: (T) -> Double?): TrimWindow {
        if (items.isEmpty()) return TrimWindow.ALL
        var first = Long.MAX_VALUE
        var last = Long.MIN_VALUE
        for (it in items) { val t = wallMs(it); if (t < first) first = t; if (t > last) last = t }
        if (range.fromMs <= first && range.toMs >= last) return TrimWindow.ALL
        val from = maxOf(range.fromMs, first)
        val to = minOf(range.toMs, last)
        if (from > to) return blocked(first, last)
        val kept = items.count { wallMs(it) in from..to }
        val fixes = items.count { validPosition(lat(it), lon(it)) }
        val keptFixes = items.count { wallMs(it) in from..to && validPosition(lat(it), lon(it)) }
        val blocked = kept < 2 || (fixes > 0 && keptFixes < 2)
        return TrimWindow(from, to, trimmed = true, blocked = blocked, startCutMs = from - first, endCutMs = last - to)
    }

    /** The window [trim] gives the walk [sessionId]: its own range when the user set one, otherwise the rule. */
    fun <T> window(
        items: List<T>,
        trim: ShareTrim,
        sessionId: Long,
        wallMs: (T) -> Long,
        lat: (T) -> Double?,
        lon: (T) -> Double?,
        accuracyM: (T) -> Double? = { null },
    ): TrimWindow = trim.ranges[sessionId]?.let { window(items, it, wallMs, lat, lon) } ?: window(items, trim.spec, wallMs, lat, lon, accuracyM)

    private fun blocked(first: Long, last: Long) =
        TrimWindow(last, first, trimmed = true, blocked = true, startCutMs = last - first, endCutMs = last - first)

    /** [window] of a track (export points always have a position). */
    fun window(points: List<ExportTrackPoint>, spec: TrimSpec): TrimWindow =
        window(points, spec, { it.wallMs }, { it.lat }, { it.lon }, { it.accuracyM })

    /** The rows of [items] the [window] keeps, in their order. */
    fun <T> keep(items: List<T>, window: TrimWindow, wallMs: (T) -> Long): List<T> =
        if (!window.trimmed) items else items.filter { window.keeps(wallMs(it)) }

    /**
     * Statistics of a walk's readings (any order). [dose] and [cps] may be non-finite (ignored). Null for no readings.
     */
    fun <T> stats(
        items: List<T>,
        wallMs: (T) -> Long,
        lat: (T) -> Double?,
        lon: (T) -> Double?,
        accuracyM: (T) -> Double?,
        dose: (T) -> Double,
        cps: (T) -> Double,
    ): TrimStats? {
        if (items.isEmpty()) return null
        val sorted = items.sortedBy(wallMs)
        var maxDose = 0.0
        var maxCps = 0.0
        var doseSum = 0.0
        var hottest: T? = null
        var hottestDose = Double.NEGATIVE_INFINITY
        var prev: T? = null
        for (s in sorted) {
            val d = dose(s)
            val c = cps(s)
            if (d.isFinite()) maxDose = maxOf(maxDose, d)
            if (c.isFinite()) maxCps = maxOf(maxCps, c)
            if (d.isFinite() && d > hottestDose && validPosition(lat(s), lon(s))) { hottest = s; hottestDose = d }
            prev?.let { p ->
                val dt = wallMs(s) - wallMs(p)
                val pd = dose(p)
                if (dt in 1..MAX_DOSE_GAP_MS && pd.isFinite() && d.isFinite()) doseSum += (pd + d) / 2.0 * dt / 3_600_000.0
            }
            prev = s
        }
        // Same jitter filter as the recorder, so a walk shared or exported afterwards shows the distance the app shows.
        val track = DistanceAccumulator(DistanceFilterConfig(maxAccuracyM = DISTANCE_ACCURACY_M, maxSpeedMps = MAX_SPEED_MPS))
        for (s in sorted) {
            if (!validPosition(lat(s), lon(s))) continue
            track.add(wallMs(s), lat(s)!!, lon(s)!!, accuracyM(s))
        }
        val dist = track.distanceM
        return TrimStats(
            firstMs = wallMs(sorted.first()),
            lastMs = wallMs(sorted.last()),
            maxDoseRate = maxDose,
            maxCps = maxCps,
            doseMicroSv = doseSum,
            distanceM = dist,
            hottestLat = hottest?.let(lat),
            hottestLon = hottest?.let(lon),
        )
    }

    /**
     * A stored total ([stored], e.g. the session's dose or distance, made by the recorder's own rules) scaled to the kept part:
     * `stored × kept / whole` of the same recomputation, so a shared copy never claims more than the original. Falls back to
     * [kept] when the whole is 0 or the stored value is unusable.
     */
    fun scaled(stored: Double, kept: Double, whole: Double): Double =
        if (!stored.isFinite() || stored < 0 || !(whole > 0) || !kept.isFinite()) kept.coerceAtLeast(0.0)
        else stored * (kept / whole).coerceIn(0.0, 1.0)
}
