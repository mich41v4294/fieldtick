package app.fieldtick.sessions.model

import androidx.compose.runtime.Immutable
import app.fieldtick.export.KeptRange
import app.fieldtick.export.SessionTrim
import app.fieldtick.export.TrimSpec
import app.fieldtick.export.TrimStats
import app.fieldtick.export.TrimWindow

/**
 * One walk as the "Trim start and end" control needs it: its readings sorted by time (NaN = no position / unknown), the times of
 * the user's own finds and the stored totals (dose, distance) the kept part's statistics are scaled from. Loaded by the app.
 */
@Immutable
class TrimWalk(
    val sessionId: Long,
    val title: String,
    val wallMs: LongArray,
    val lat: DoubleArray,
    val lon: DoubleArray,
    val accuracyM: DoubleArray,
    val doseRate: DoubleArray,
    val cps: DoubleArray,
    val findTimes: LongArray = LongArray(0),
    val storedDoseMicroSv: Double = Double.NaN,
    val storedDistanceM: Double = Double.NaN,
) {
    val size: Int get() = wallMs.size
    val firstMs: Long get() = wallMs.first()
    val lastMs: Long get() = wallMs.last()
    val isEmpty: Boolean get() = wallMs.isEmpty()
    val whole: KeptRange get() = KeptRange(firstMs, lastMs)

    private val indices: List<Int> by lazy { wallMs.indices.toList() }
    private fun la(i: Int) = lat[i].takeIf { it.isFinite() }
    private fun lo(i: Int) = lon[i].takeIf { it.isFinite() }
    private fun acc(i: Int) = accuracyM[i].takeIf { it.isFinite() }

    fun hasPosition(i: Int): Boolean = SessionTrim.validPosition(la(i), lo(i))

    /** Where the slider starts: the Settings rule's cut, or the whole walk when the rule is off or would leave nothing. */
    fun initialRange(spec: TrimSpec): KeptRange {
        if (isEmpty) return KeptRange(0, 0)
        val w = SessionTrim.window(indices, spec, { wallMs[it] }, ::la, ::lo, ::acc)
        return if (!w.trimmed || w.blocked) whole else KeptRange(w.fromMs, w.toMs)
    }

    /** The Settings rule would trim this walk away entirely (the slider then starts on the whole walk). */
    fun defaultLeavesNothing(spec: TrimSpec): Boolean =
        !isEmpty && SessionTrim.window(indices, spec, { wallMs[it] }, ::la, ::lo, ::acc).blocked

    fun window(range: KeptRange): TrimWindow = SessionTrim.window(indices, range, { wallMs[it] }, ::la, ::lo)

    /** What [range] cuts: times, distances along the track, finds, and the kept part's statistics. */
    fun cut(range: KeptRange): TrimCut {
        if (isEmpty) return TrimCut()
        val w = window(range)
        if (!w.trimmed) return TrimCut(kept = null)
        if (w.blocked) return TrimCut(blocked = true, startCutMs = w.startCutMs, endCutMs = w.endCutMs)
        val head = indices.filter { wallMs[it] <= w.fromMs }
        val tail = indices.filter { wallMs[it] >= w.toMs }
        val kept = indices.filter { w.keeps(wallMs[it]) }
        val whole = wholeStats
        val k = stats(kept)?.let { s ->
            if (whole == null) s else s.copy(
                doseMicroSv = SessionTrim.scaled(storedDoseMicroSv, s.doseMicroSv, whole.doseMicroSv),
                distanceM = SessionTrim.scaled(storedDistanceM, s.distanceM, whole.distanceM),
            )
        }
        return TrimCut(
            startCutMs = w.startCutMs,
            endCutMs = w.endCutMs,
            startCutM = if (w.startCutMs > 0) stats(head)?.distanceM ?: 0.0 else 0.0,
            endCutM = if (w.endCutMs > 0) stats(tail)?.distanceM ?: 0.0 else 0.0,
            droppedFinds = findTimes.count { !w.keeps(it) },
            kept = k,
        )
    }

    private fun stats(idx: List<Int>): TrimStats? = SessionTrim.stats(idx, { wallMs[it] }, ::la, ::lo, ::acc, { doseRate[it] }, { cps[it] })

    /** The whole walk's recomputed totals (the kept part's dose and distance are scaled by them); computed once. */
    private val wholeStats: TrimStats? by lazy { stats(indices) }

    /** The smallest part the slider keeps: a tenth of the walk, at least a minute (never more than the walk). */
    val minKeptMs: Long get() = if (isEmpty) 0 else ((lastMs - firstMs) / 10).coerceAtLeast(60_000L).coerceAtMost(lastMs - firstMs)

    /** The walk on the map: kept part, cut parts and their ends, decimated to at most [maxPoints] points. */
    fun mapPart(range: KeptRange, maxPoints: Int = 1_500): TrimMapWalk {
        val fixes = indices.filter { hasPosition(it) }
        if (fixes.isEmpty()) return TrimMapWalk()
        val stride = maxOf(1, (fixes.size + maxPoints - 1) / maxPoints)
        val pick = fixes.filterIndexed { n, _ -> n % stride == 0 || n == fixes.lastIndex }
        fun p(i: Int) = TrimMapPoint(lat[i], lon[i], doseRate[i], wallMs[i])
        val w = window(range)
        val keptFixes = fixes.filter { w.keeps(wallMs[it]) }
        // Each cut part runs up to the first (last) kept point, so the dashed line meets the kept track without a gap.
        val head = pick.filter { wallMs[it] < range.fromMs } + listOfNotNull(keptFixes.firstOrNull().takeIf { w.trimmed })
        val tail = listOfNotNull(keptFixes.lastOrNull().takeIf { w.trimmed }) + pick.filter { wallMs[it] > range.toMs }
        return TrimMapWalk(
            kept = pick.filter { w.keeps(wallMs[it]) }.map(::p),
            cutStart = if (w.trimmed && head.size >= 2) head.map(::p) else emptyList(),
            cutEnd = if (w.trimmed && tail.size >= 2) tail.map(::p) else emptyList(),
            newStart = keptFixes.firstOrNull()?.takeIf { w.trimmed && !w.blocked }?.let(::p),
            newEnd = keptFixes.lastOrNull()?.takeIf { w.trimmed && !w.blocked }?.let(::p),
            realStart = p(fixes.first()),
            realEnd = p(fixes.last()),
            all = pick.map(::p),
        )
    }
}

/** What a trim range cuts from one walk ([TrimWalk.cut]). */
@Immutable
data class TrimCut(
    val blocked: Boolean = false,
    val startCutMs: Long = 0,
    val endCutMs: Long = 0,
    /** Length of the cut parts along the track, metres. */
    val startCutM: Double = 0.0,
    val endCutM: Double = 0.0,
    val droppedFinds: Int = 0,
    /** Statistics of the kept part (times, maximum, dose, distance, hottest spot); null when nothing is cut. */
    val kept: TrimStats? = null,
) {
    val trimmed: Boolean get() = blocked || startCutMs > 0 || endCutMs > 0
}

/** A point of the trim map. */
@Immutable
data class TrimMapPoint(val lat: Double, val lon: Double, val doseRate: Double, val wallMs: Long)

/**
 * Whether a drawn track covers any ground: a single fix, or fixes that never leave a ~5 m box (a simulator, a phone left on a
 * table), is not a track worth a map. Callers show the "No GPS track in this session" state instead of a map of one point.
 */
fun trackHasExtent(points: Iterable<Pair<Double, Double>>, minSpanDeg: Double = 0.00005): Boolean {
    var minLat = Double.POSITIVE_INFINITY; var maxLat = Double.NEGATIVE_INFINITY
    var minLon = Double.POSITIVE_INFINITY; var maxLon = Double.NEGATIVE_INFINITY
    for ((lat, lon) in points) {
        if (lat < minLat) minLat = lat; if (lat > maxLat) maxLat = lat
        if (lon < minLon) minLon = lon; if (lon > maxLon) maxLon = lon
    }
    return maxLat - minLat >= minSpanDeg || maxLon - minLon >= minSpanDeg
}

/** One walk on the trim map ([TrimWalk.mapPart]). */
@Immutable
data class TrimMapWalk(
    val kept: List<TrimMapPoint> = emptyList(),
    val cutStart: List<TrimMapPoint> = emptyList(),
    val cutEnd: List<TrimMapPoint> = emptyList(),
    val newStart: TrimMapPoint? = null,
    val newEnd: TrimMapPoint? = null,
    val realStart: TrimMapPoint? = null,
    val realEnd: TrimMapPoint? = null,
    /** Every drawn point (kept or not): the map frames the whole walk, so it does not jump while the handles move. */
    val all: List<TrimMapPoint> = emptyList(),
)

/** Loads the walks of a share for the "Trim start and end" control (the app reads the stored samples). */
typealias TrimWalkSource = suspend () -> List<TrimWalk>
