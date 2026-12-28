package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.EnergyResolution
import kotlin.math.max
import kotlin.math.min

/** One read of the detector's accumulated spectrum. */
class SpectrumReading(val counts: LongArray, val durationS: Double)

/** How a running capture is doing (for the progress display). */
data class CaptureProgress(
    val source: ReferenceSource,
    /** Time accumulated since the capture started, s. */
    val elapsedS: Double,
    /** Counts gathered since the capture started, all channels. */
    val totalCounts: Long,
    /** Counts gathered in the window around the source's anchor line, per the old calibration. */
    val windowCounts: Long,
    /** Net significance of the anchor peak if it can be fitted yet, else null. */
    val anchorSignificance: Double?,
    /** Anchor peak significance of [READY_SIGNIFICANCE] or more: long enough to measure. */
    val ready: Boolean,
    /** The detector's spectrum was reset during this capture; the counts gathered before the reset are kept. */
    val restarted: Boolean = false,
    /**
     * The detector now reports this many channels instead of the session's: the capture cannot continue (counts and
     * calibration no longer line up) and has to be restarted. Null while the channel count is unchanged.
     */
    val channelsChangedTo: Int? = null,
) {
    /** Fraction towards [READY_SIGNIFICANCE], 0..1. */
    val fraction: Double get() = min(1.0, (anchorSignificance ?: 0.0) / READY_SIGNIFICANCE)

    companion object { const val READY_SIGNIFICANCE = 15.0 }
}

/** A finished capture of one source, with the detector resolution measured from its peaks. */
class FinishedCapture(
    val source: ReferenceSource,
    val counts: DoubleArray,
    val durationS: Double,
    val resolution: EnergyResolution = EnergyResolution(),
)

/**
 * Everything a [CalibrationSession] holds that the user would lose (captures, peak edits, a running capture), to keep a
 * run across the app being closed by the system. See [CalibrationSession.snapshot] and [CalibrationSession.restore].
 */
class SessionSnapshot(
    val captures: List<CaptureSnapshot>,
    /** Peaks the user placed: line energy → the channel tapped. */
    val placed: Map<Double, Double>,
    /** Peaks the user switched in or out: line energy → enabled. */
    val toggled: Map<Double, Boolean>,
    val running: RunningSnapshot?,
) {
    class CaptureSnapshot(val source: ReferenceSource, val counts: DoubleArray, val durationS: Double)

    /**
     * A capture that was running: what it had gathered ([net], [netDurationS]) up to the detector read [lastCounts] /
     * [lastDurationS], which becomes the zero point when it continues.
     */
    class RunningSnapshot(
        val source: ReferenceSource,
        val lastCounts: LongArray,
        val lastDurationS: Double,
        val net: DoubleArray,
        val netDurationS: Double,
        val restarted: Boolean,
    )
}

/**
 * The state of one calibration run, independent of the UI: which sources are chosen, what has been captured
 * from each, which peaks were found (and edited by the user), and the resulting fit.
 *
 * A capture is the *difference* between the detector's accumulated spectrum now and when the capture started, so
 * the detector's own accumulated data is not reset or lost. If the detector's spectrum is reset in between (counts
 * or time go backwards), what was gathered so far is kept and counting continues from the reset (a reset spectrum
 * starts from zero when its accumulation time went backwards; otherwise from that read), and
 * [CaptureProgress.restarted] is set. Captures of different length are fine: only peak positions are used.
 */
class CalibrationSession(
    val channels: Int,
    /** The calibration in effect when the wizard was opened (the in-app one, else the detector's). */
    val old: EnergyCalibration,
    val resolution: EnergyResolution = EnergyResolution(),
    /** Highest degree the detector (or app) can use: 1 linear, 2 quadratic. */
    val maxDegree: Int = 2,
) {
    private var current: ReferenceSource? = null
    private var baseline: SpectrumReading? = null
    /** Counts of the current capture: [carried] (before detector resets) + the running segment since [baseline]. */
    private var net = DoubleArray(channels)
    private var netDuration = 0.0
    private var carried = DoubleArray(channels)
    private var carriedDuration = 0.0
    private var wasReset = false
    /** The latest read of the running capture (its zero point when it is continued after [restore]). */
    private var last: SpectrumReading? = null
    private val finished = LinkedHashMap<ReferenceSource, FinishedCapture>()
    private val peaksBySource = LinkedHashMap<ReferenceSource, List<AssignedPeak>>()
    private val manual = LinkedHashMap<Double, AssignedPeak>() // energy → user-placed or user-toggled peaks (win over auto)
    private val toggled = HashMap<Double, Boolean>()
    private val placedAt = LinkedHashMap<Double, Double>() // energy → channel the user tapped (for [snapshot])

    val capturing: ReferenceSource? get() = current
    val captured: Set<ReferenceSource> get() = finished.keys
    fun capture(source: ReferenceSource): FinishedCapture? = finished[source]

    /** Begins accumulating [source] from [reading] (this read is the zero point). */
    fun startCapture(source: ReferenceSource, reading: SpectrumReading) {
        require(reading.counts.size == channels) { "channel count changed" }
        current = source
        baseline = reading
        last = reading
        net = DoubleArray(channels)
        netDuration = 0.0
        carried = DoubleArray(channels)
        carriedDuration = 0.0
        wasReset = false
    }

    /**
     * Feeds a later read; null when no capture is running. A read with a different channel count (the detector was
     * switched to another spectrum resolution) changes nothing and reports [CaptureProgress.channelsChangedTo].
     */
    fun update(reading: SpectrumReading): CaptureProgress? {
        val source = current ?: return null
        val base = baseline ?: return null
        if (reading.counts.size != channels) return progress(source, wasReset).copy(channelsChangedTo = reading.counts.size)
        val timeBack = reading.durationS < base.durationS
        var reset = timeBack
        if (!reset) for (i in 0 until channels) if (reading.counts[i] < base.counts[i]) { reset = true; break }
        if (reset) {
            // Keep what this capture had (net = carried + last segment) and continue from the reset.
            carried = net.copyOf()
            carriedDuration = netDuration
            wasReset = true
            // Accumulation time went backwards: the detector restarted from zero, so this read holds only counts
            // gathered since the reset. Otherwise (a channel went down, time did not) start the new segment here.
            baseline = if (timeBack) SpectrumReading(LongArray(channels), 0.0) else reading
        }
        val b = baseline ?: return null
        for (i in 0 until channels) net[i] = carried[i] + max(0L, reading.counts[i] - b.counts[i]).toDouble()
        netDuration = carriedDuration + max(0.0, reading.durationS - b.durationS)
        last = reading
        return progress(source, wasReset)
    }

    /** How the running capture stands, without a new read (null when none runs). */
    fun progress(): CaptureProgress? = current?.let { progress(it, wasReset) }

    private fun progress(source: ReferenceSource, restarted: Boolean): CaptureProgress {
        val anchor = ReferenceLine(source.anchorKeV, "")
        val expected = old.channel(source.anchorKeV)
        var window = 0L
        var significance: Double? = null
        if (expected != null) {
            val kev = old.keVPerChannel(expected)
            if (kev > 0) {
                val half = max(2 * resolution.fwhmKeV(source.anchorKeV) / kev, 0.12 * expected).toInt()
                for (c in max(0, expected.toInt() - half)..min(channels - 1, expected.toInt() + half)) window += net[c].toLong()
            }
            significance = PeakAssigner.findOne(net, source, anchor, old, resolution).fit?.significance
        }
        val sig = significance
        return CaptureProgress(source, netDuration, net.sum().toLong(), window, sig, sig != null && sig >= CaptureProgress.READY_SIGNIFICANCE, restarted)
    }

    /** Ends the running capture and searches its peaks. Returns them (empty if nothing was accumulated). */
    fun finishCapture(): List<AssignedPeak> {
        val source = current ?: return emptyList()
        current = null
        baseline = null
        last = null
        val counts = net.copyOf()
        net = DoubleArray(channels)
        carried = DoubleArray(channels)
        clearEdits(source)
        val found = PeakAssigner.find(counts, source, source.lines, old, resolution)
        finished[source] = FinishedCapture(source, counts, netDuration, PeakAssigner.measuredResolution(found, old, resolution))
        peaksBySource[source] = found
        return found
    }

    /** Abandons the running capture (nothing is kept; finished captures stay). */
    fun cancelCapture() { current = null; baseline = null; last = null }

    /** Throws away the capture of [source] and its peaks. */
    fun discard(source: ReferenceSource) {
        finished.remove(source)
        peaksBySource.remove(source)
        clearEdits(source)
        if (current == source) { current = null; baseline = null; last = null }
    }

    /** A new or discarded capture of [source] makes the user's placements on the old one meaningless. */
    private fun clearEdits(source: ReferenceSource) {
        manual.entries.removeAll { it.value.source == source }
        for (l in source.lines) { toggled.remove(l.energyKeV); placedAt.remove(l.energyKeV) }
    }

    /** Loads a capture made earlier or elsewhere (tests, saved snapshot): counts per channel and duration. */
    fun addCapture(source: ReferenceSource, counts: DoubleArray, durationS: Double) {
        require(counts.size == channels) { "channel count" }
        clearEdits(source)
        val found = PeakAssigner.find(counts, source, source.lines, old, resolution)
        finished[source] = FinishedCapture(source, counts, durationS, PeakAssigner.measuredResolution(found, old, resolution))
        peaksBySource[source] = found
    }

    /** All peaks across the captures: one per energy, with the user's edits applied. */
    val peaks: List<AssignedPeak>
        get() {
            val merged = PeakAssigner.merge(peaksBySource.values.toList())
            return merged.map { p ->
                val m = manual[p.line.energyKeV]
                val base = m ?: p
                val t = toggled[p.line.energyKeV]
                if (t != null && base.channel != null) base.copy(enabled = t) else base
            }
        }

    /** Switches a peak in or out of the fit (a peak that was not found cannot be switched on). */
    fun setEnabled(energyKeV: Double, enabled: Boolean) {
        toggled[energyKeV] = enabled
    }

    /**
     * The user points at [channel] for the line at [energyKeV]: fit around it (or keep the position as typed).
     * The capture of the line's source is used; null if that line belongs to no captured source.
     */
    fun place(energyKeV: Double, channel: Double): AssignedPeak? {
        val p = peaks.firstOrNull { it.line.energyKeV == energyKeV } ?: return null
        val cap = p.source?.let { finished[it] } ?: return null
        val placed = PeakAssigner.refit(cap.counts, p.source, p.line, channel.coerceIn(0.0, channels - 1.0), old, cap.resolution)
        manual[energyKeV] = placed
        placedAt[energyKeV] = channel
        toggled.remove(energyKeV)
        return placed
    }

    /** Drops the user's edits of one line and goes back to what the search found. */
    fun resetPeak(energyKeV: Double) { manual.remove(energyKeV); placedAt.remove(energyKeV); toggled.remove(energyKeV) }

    /** The captures, the user's peak edits and a running capture, for [restore] in a new session of the same detector. */
    fun snapshot(): SessionSnapshot {
        val src = current
        val l = last
        return SessionSnapshot(
            finished.values.map { SessionSnapshot.CaptureSnapshot(it.source, it.counts.copyOf(), it.durationS) },
            LinkedHashMap(placedAt), HashMap(toggled),
            if (src != null && l != null) SessionSnapshot.RunningSnapshot(src, l.counts.copyOf(), l.durationS, net.copyOf(), netDuration, wasReset) else null,
        )
    }

    /**
     * Loads [snap] (from [snapshot] of a session with the same channel count and calibration): the captures are searched
     * again, the user's placements and switches re-applied, and a running capture continues from its last read (what
     * it had gathered is kept; the detector's counts since then are added by the next [update]). A snapshot with
     * another channel count is refused (false) and nothing changes.
     */
    fun restore(snap: SessionSnapshot): Boolean {
        if (snap.captures.any { it.counts.size != channels }) return false
        val r = snap.running
        if (r != null && (r.lastCounts.size != channels || r.net.size != channels)) return false
        for (c in snap.captures) addCapture(c.source, c.counts, c.durationS)
        for ((e, ch) in snap.placed) place(e, ch)
        for ((e, on) in snap.toggled) setEnabled(e, on)
        if (r != null) {
            current = r.source
            val zero = SpectrumReading(r.lastCounts.copyOf(), r.lastDurationS)
            baseline = zero
            last = zero
            net = r.net.copyOf()
            netDuration = r.netDurationS
            carried = r.net.copyOf()
            carriedDuration = r.netDurationS
            wasReset = r.restarted
        }
        return true
    }

    /** Points the fit would use. */
    val points: List<CalibrationPoint> get() = peaks.filter { it.enabled }.mapNotNull { it.point }

    /**
     * Fits [degree] (clamped to [maxDegree]). With a single peak only the gain is fitted ([FitKept.GAIN_ONLY]); with a
     * linear fit the curvature of [old] is kept ([FitKept.CURVATURE]); only a quadratic fit refits it. Null without peaks.
     */
    fun fit(degree: FitDegree): CalibrationFit? {
        val pts = points
        if (pts.size == 1) return CalibrationFitter.fitGainOnly(pts[0], old, channels)
        val d = if (degree.degree > maxDegree) FitDegree.LINEAR else degree
        return CalibrationFitter.fit(pts, d, channels, base = old)
    }

    /**
     * A quadratic refit is offered with at least [MIN_QUADRATIC_POINTS] peaks whose energies span a factor of
     * [MIN_QUADRATIC_SPREAD] or more: fewer or closer peaks cannot tell curvature from a gain/offset change.
     */
    fun quadraticPossible(): Boolean {
        val pts = points
        if (maxDegree < 2 || pts.size < MIN_QUADRATIC_POINTS) return false
        val lo = pts.minOf { it.energyKeV }
        return lo > 0.0 && pts.maxOf { it.energyKeV } / lo >= MIN_QUADRATIC_SPREAD
    }

    /** The degree that suits the current peaks: quadratic with at least four widely spread peaks (one more than needed, so the fit can be checked), else linear. */
    fun suggestedDegree(): FitDegree = if (quadraticPossible() && points.size >= MIN_QUADRATIC_POINTS + 1) FitDegree.QUADRATIC else FitDegree.LINEAR

    companion object {
        const val MIN_QUADRATIC_POINTS = 3
        const val MIN_QUADRATIC_SPREAD = 4.0
    }
}
