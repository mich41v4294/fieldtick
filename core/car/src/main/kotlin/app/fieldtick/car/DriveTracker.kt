package app.fieldtick.car

import app.fieldtick.geo.DistanceAccumulator
import app.fieldtick.geo.DistanceFilterConfig
import app.fieldtick.model.coverage.Geo
import app.fieldtick.model.coverage.GeoPoint
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The derived layer of a drive: distance bins, speed classification, road hotspots, lag-corrected positions for pins.
 * Incremental (feed [onSample] at the engine's ~1 Hz) and deterministic: no clock, no randomness, so the same samples
 * give the same bins and hotspots live or replayed from the stored session ([DriveAnalyzer]). Nothing is dropped from
 * the 1 Hz recording; this only reads it. See docs/design/CAR_MODE.md.
 */
class DriveTracker(val params: CarParams = CarParams()) {
    private class Fx(val wallMs: Long, val p: GeoPoint, val accuracyM: Float?)

    private class Hot(var first: DriveBin, var peak: DriveBin, val bgRate: Double, val bgDose: Double, val seq: Int) {
        var last: DriveBin = first
        var below = 0
        var peakSigma = 0.0
        var lengthM = first.distanceM
    }

    /**
     * Jitter-proof travelled distance (shared with the walk recorder). Accuracy and impossible-jump rejection are already
     * done here ([DriveParams.maxAccuracyM], [DriveParams.maxPlausibleSpeedMps]), so the accumulator only applies the
     * anchor gate: standing in traffic or parked with the engine on adds nothing.
     */
    private val accumulator = DistanceAccumulator(
        DistanceFilterConfig.DRIVE.copy(maxAccuracyM = Double.MAX_VALUE, maxSpeedMps = Double.POSITIVE_INFINITY),
    )
    private val fixes = ArrayDeque<Fx>()
    private val recent = ArrayDeque<DriveSample>()
    private val baselineCps = ArrayDeque<Double>()
    private val baselineDose = ArrayDeque<Double>()

    private val binList = ArrayList<DriveBin>()
    private val hotspotList = ArrayList<RoadHotspot>()

    // open bin
    private var binStart = 0L
    private var binEnd = 0L
    private var binCounts = 0.0
    private var binLive = 0.0
    private var binDoseW = 0.0
    private var binSpeedW = 0.0
    private var binDistance = 0.0
    private var binSamples = 0

    private var prevSampleMs: Long? = null
    private var lastFix: Fx? = null
    private var hot: Hot? = null
    private var hotSeq = 0
    private var tooFastState = false

    var sampleCount: Int = 0
        private set
    var droppedNoFix: Int = 0
        private set
    var distanceM: Double = 0.0
        private set
    var maxSpeedMps: Double = 0.0
        private set
    var currentSpeedMps: Double = 0.0
        private set
    var firstWallMs: Long? = null
        private set
    var lastWallMs: Long? = null
        private set
    var movingMs: Long = 0
        private set
    var maxDose: Double = 0.0
        private set
    var maxDoseAt: GeoPoint? = null
        private set

    val bins: List<DriveBin> get() = binList
    val hotspots: List<RoadHotspot> get() = hotspotList

    /** The running hotspot as it stands (peak so far), or null. */
    val activeHotspot: RoadHotspot? get() = hot?.let(::snapshot)

    val tooFast: Boolean get() = tooFastState

    /** Wall time of the latest usable fix. */
    val lastFixWallMs: Long? get() = lastFix?.wallMs

    fun onSample(s: DriveSample): List<DriveEvent> {
        val out = ArrayList<DriveEvent>(2)
        val prev = prevSampleMs
        if (prev != null && s.wallMs <= prev) return out // duplicate / out of order
        sampleCount++
        if (firstWallMs == null) firstWallMs = s.wallMs
        lastWallMs = s.wallMs
        prevSampleMs = s.wallMs
        recent.addLast(s)
        while (recent.size > 1 && s.wallMs - recent.first().wallMs > RECENT_MS) recent.removeFirst()
        if (s.doseRateMicroSvH.isFinite() && s.doseRateMicroSvH > maxDose) {
            // The position of this maximum is set below once a usable fix is known.
            maxDose = s.doseRateMicroSvH
            maxDoseAt = null
        }

        val dataGap = prev != null && s.wallMs - prev > params.maxGapMs
        if (dataGap) {
            closeBin(out); out += DriveEvent.Gap(s.wallMs); breakTrack()
        }
        val dtS = when {
            prev == null || dataGap -> 1.0
            else -> ((s.wallMs - prev) / 1000.0).coerceIn(0.2, 5.0)
        }

        val lat = s.lat
        val lon = s.lon
        val p = if (lat != null && lon != null) GeoPoint(lat, lon) else null
        val accuracy = s.accuracyM
        val usable = p != null && p.isValid && (accuracy == null || !accuracy.isFinite() || accuracy <= params.maxAccuracyM)
        if (!usable) {
            droppedNoFix++
            // A long stretch without a position ends the open bin: nothing is carried across it.
            val lf = lastFix
            if (lf != null && s.wallMs - lf.wallMs > params.maxGapMs) {
                closeBin(out); out += DriveEvent.Gap(s.wallMs); breakTrack()
            }
            return out
        }
        p!!

        val lf = lastFix
        if (lf != null) {
            val gapMs = s.wallMs - lf.wallMs
            val raw = Geo.distanceM(lf.p, p)
            val glitch = gapMs > 0 && raw / (gapMs / 1000.0) > params.maxPlausibleSpeedMps
            if (gapMs > params.maxGapMs || glitch) {
                closeBin(out); out += DriveEvent.Gap(s.wallMs); breakTrack()
            }
        }
        val step = accumulator.add(s.wallMs, p.lat, p.lon, accuracy?.toDouble(), s.speedMps?.toDouble())
        val fx = Fx(s.wallMs, p, accuracy)
        val speed = windowedSpeed(fx, s.speedMps)
        fixes.addLast(fx)
        while (fixes.size > 1 && s.wallMs - fixes.first().wallMs > FIX_HISTORY_MS) fixes.removeFirst()
        lastFix = fx
        currentSpeedMps = speed
        if (speed > maxSpeedMps) maxSpeedMps = speed
        if (speed >= params.standingMps) movingMs += (dtS * 1000).toLong()
        distanceM += step
        if (maxDoseAt == null && s.doseRateMicroSvH == maxDose) maxDoseAt = p

        if (binSamples == 0) binStart = s.wallMs - (dtS * 1000).toLong()
        binEnd = s.wallMs
        binCounts += s.cps.coerceAtLeast(0.0) * dtS
        binLive += dtS
        binDoseW += s.doseRateMicroSvH.coerceAtLeast(0.0) * dtS
        binSpeedW += speed * dtS
        binDistance += step
        binSamples++

        val dwell = binEnd - binStart
        if ((binDistance >= params.binDistanceM && dwell >= params.minBinMs) || dwell >= params.maxBinMs) closeBin(out)
        return out
    }

    /** Closes the open bin and any running hotspot (end of the drive). */
    fun flush(): List<DriveEvent> {
        val out = ArrayList<DriveEvent>(2)
        closeBin(out)
        hot?.let { endHotspot(it, out) }
        return out
    }

    /**
     * Track position at [wallMs], interpolated between the stored fixes (the oldest/newest fix outside the range).
     * Null before the first fix.
     */
    fun positionAt(wallMs: Long): GeoPoint? {
        if (fixes.isEmpty()) return null
        val first = fixes.first()
        if (wallMs <= first.wallMs) return first.p
        val last = fixes.last()
        if (wallMs >= last.wallMs) return last.p
        var a = first
        for (b in fixes) {
            if (b.wallMs >= wallMs) {
                val span = (b.wallMs - a.wallMs).toDouble()
                if (span <= 0.0) return b.p
                val t = (wallMs - a.wallMs) / span
                return GeoPoint(a.p.lat + (b.p.lat - a.p.lat) * t, a.p.lon + (b.p.lon - a.p.lon) * t)
            }
            a = b
        }
        return last.p
    }

    /**
     * The revisit pin for "now": the track position one detector lag ago, with the peak of the last
     * [CarParams.pinPeakWindowMs]. Null when there is no usable fix younger than [CarParams.pinMaxFixAgeMs].
     */
    fun spot(nowWallMs: Long): RevisitPin? {
        val lf = lastFix ?: return null
        if (nowWallMs - lf.wallMs > params.pinMaxFixAgeMs) return null
        val pos = positionAt(nowWallMs - (params.detectorLagS * 1000).toLong()) ?: return null
        val peak = recent.filter { nowWallMs - it.wallMs <= params.pinPeakWindowMs }.maxByOrNull { it.cps }
        return RevisitPin(
            wallMs = nowWallMs,
            lat = pos.lat,
            lon = pos.lon,
            accuracyM = lf.accuracyM,
            speedKmh = currentSpeedMps * 3.6,
            peakDoseRateMicroSvH = peak?.doseRateMicroSvH?.takeIf { it.isFinite() } ?: 0.0,
            peakCps = peak?.cps?.takeIf { it.isFinite() } ?: 0.0,
            tooFast = tooFastState,
        )
    }

    fun summary(revisitCount: Int = 0): DriveSummary? {
        val start = firstWallMs ?: return null
        val end = lastWallMs ?: return null
        val tooFastDistance = binList.filter { it.tooFast }.sumOf { it.distanceM }
        val doses = binList.map { it.doseRateMicroSvH }
        val movingH = movingMs / 3_600_000.0
        return DriveSummary(
            startWallMs = start,
            endWallMs = end,
            distanceM = distanceM,
            movingMs = movingMs,
            avgSpeedKmh = if (movingH > 0) distanceM / 1000.0 / movingH else 0.0,
            maxSpeedKmh = maxSpeedMps * 3.6,
            tooFastDistanceM = tooFastDistance,
            maxDoseRateMicroSvH = maxDose,
            maxDoseLat = maxDoseAt?.lat,
            maxDoseLon = maxDoseAt?.lon,
            medianDoseRateMicroSvH = median(doses),
            hotspots = hotspotList.toList(),
            revisitCount = revisitCount,
            binCount = binList.size,
            sampleCount = sampleCount,
            droppedNoFix = droppedNoFix,
        )
    }

    // ---- internals -------------------------------------------------------------------------------

    private fun breakTrack() {
        fixes.clear()
        lastFix = null
        accumulator.restart()
    }

    private fun windowedSpeed(now: Fx, dopplerMps: Float?): Double {
        val doppler = dopplerMps?.takeIf { it.isFinite() && it >= 0f }?.toDouble()
        val ref = fixes.firstOrNull { now.wallMs - it.wallMs <= params.speedWindowMs && it.wallMs < now.wallMs }
            ?: return doppler ?: 0.0
        val dt = (now.wallMs - ref.wallMs) / 1000.0
        if (doppler != null && dt * 1000.0 < params.speedWindowMs * 0.6) return doppler
        return Geo.distanceM(ref.p, now.p) / dt
    }

    private fun closeBin(out: MutableList<DriveEvent>) {
        if (binSamples == 0 || binLive <= 0.0) {
            resetBin(); return
        }
        val meanSpeed = binSpeedW / binLive
        val nowFast = if (tooFastState) meanSpeed >= params.tooFastMps * params.tooFastExitFraction else meanSpeed >= params.tooFastMps
        if (nowFast != tooFastState) {
            tooFastState = nowFast
            out += DriveEvent.TooFastChanged(nowFast)
        }
        val mid = (binStart + binEnd) / 2 - (params.detectorLagS * 1000).toLong()
        val pos = positionAt(mid) ?: lastFix?.p ?: GeoPoint(0.0, 0.0)
        val bin = DriveBin(
            startWallMs = binStart,
            endWallMs = binEnd,
            lat = pos.lat,
            lon = pos.lon,
            distanceM = binDistance,
            meanSpeedMps = meanSpeed,
            counts = binCounts,
            liveS = binLive,
            cps = binCounts / binLive,
            doseRateMicroSvH = binDoseW / binLive,
            tooFast = nowFast,
            standing = meanSpeed < params.standingMps,
            samples = binSamples,
        )
        resetBin()
        binList += bin
        out += DriveEvent.BinClosed(bin)
        detect(bin, out)
    }

    private fun resetBin() {
        binStart = 0; binEnd = 0; binCounts = 0.0; binLive = 0.0; binDoseW = 0.0; binSpeedW = 0.0
        binDistance = 0.0; binSamples = 0
    }

    private fun detect(bin: DriveBin, out: MutableList<DriveEvent>) {
        val h = hot
        if (h == null) {
            if (baselineCps.size >= params.minBackgroundBins) {
                val bgRate = median(baselineCps)!!
                val bgDose = median(baselineDose)!!
                val m = measure(bin, bgRate)
                val elevated = m.sigma >= params.hotspotSigma && m.ratio >= params.hotspotRatio &&
                    bin.doseRateMicroSvH - bgDose >= params.hotspotMinDeltaMicroSvH
                if (elevated) {
                    val n = Hot(bin, bin, bgRate, bgDose, ++hotSeq)
                    n.peakSigma = m.sigma
                    hot = n
                    out += DriveEvent.HotspotStarted(snapshot(n))
                    return
                }
            }
            addBaseline(bin)
        } else {
            val m = measure(bin, h.bgRate)
            if (m.ratio >= params.hotspotKeepRatio && m.sigma >= params.hotspotKeepSigma) {
                h.below = 0
                h.last = bin
                h.lengthM += bin.distanceM
                if (bin.cps > h.peak.cps) {
                    h.peak = bin
                    h.peakSigma = m.sigma
                }
            } else {
                h.below++
                addBaseline(bin)
                if (h.below >= params.hotspotEndBins) endHotspot(h, out)
            }
        }
    }

    private class Measure(val sigma: Double, val ratio: Double)

    private fun measure(bin: DriveBin, bgRate: Double): Measure {
        val expected = bgRate * bin.liveS
        val sigma = (bin.counts - expected) / sqrt(max(expected, 1.0))
        val ratio = bin.cps / max(bgRate, 0.1)
        return Measure(sigma, ratio)
    }

    private fun addBaseline(bin: DriveBin) {
        baselineCps.addLast(bin.cps)
        baselineDose.addLast(bin.doseRateMicroSvH)
        while (baselineCps.size > params.backgroundBins) {
            baselineCps.removeFirst(); baselineDose.removeFirst()
        }
    }

    private fun endHotspot(h: Hot, out: MutableList<DriveEvent>) {
        hot = null
        val done = snapshot(h)
        hotspotList += done
        out += DriveEvent.HotspotEnded(done)
    }

    private fun snapshot(h: Hot): RoadHotspot = RoadHotspot(
        seq = h.seq,
        startWallMs = h.first.startWallMs,
        endWallMs = h.last.endWallMs,
        lat = h.peak.lat,
        lon = h.peak.lon,
        speedKmh = h.peak.meanSpeedKmh,
        peakDoseRateMicroSvH = h.peak.doseRateMicroSvH,
        peakCps = h.peak.cps,
        ratio = h.peak.cps / max(h.bgRate, 0.1),
        sigma = h.peakSigma,
        lengthM = h.lengthM,
        tooFast = h.peak.tooFast,
    )

    private fun median(values: Collection<Double>): Double? {
        if (values.isEmpty()) return null
        val s = values.sorted()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
    }

    private companion object {
        const val RECENT_MS = 30_000L
        const val FIX_HISTORY_MS = 180_000L
    }
}

/** Replays stored samples through a [DriveTracker]: what the summary, the exports and a restart use. */
object DriveAnalyzer {
    fun analyze(samples: List<DriveSample>, params: CarParams = CarParams(), revisitCount: Int = 0): DriveAnalysis {
        val t = DriveTracker(params)
        for (s in samples) t.onSample(s)
        t.flush()
        return DriveAnalysis(t.bins.toList(), speedSegments(t.bins, params), t.hotspots.toList(), t.summary(revisitCount))
    }

    /**
     * Contiguous too-fast / not-too-fast runs. A run shorter than [CarParams.minSegmentMs] is merged into the
     * preceding run (or the following one when it is first), so a short dip does not split a segment.
     */
    fun speedSegments(bins: List<DriveBin>, params: CarParams = CarParams()): List<SpeedSegment> {
        if (bins.isEmpty()) return emptyList()
        val runs = ArrayList<SpeedSegment>()
        for (b in bins) {
            val last = runs.lastOrNull()
            if (last != null && last.tooFast == b.tooFast) {
                runs[runs.lastIndex] = last.copy(endWallMs = b.endWallMs, distanceM = last.distanceM + b.distanceM)
            } else {
                runs += SpeedSegment(b.startWallMs, b.endWallMs, b.tooFast, b.distanceM)
            }
        }
        // Merge short runs into a neighbour, repeatedly, until none is short (or only one run is left).
        var changed = true
        while (changed && runs.size > 1) {
            changed = false
            val i = runs.indexOfFirst { it.endWallMs - it.startWallMs < params.minSegmentMs }
            if (i >= 0) {
                val s = runs[i]
                val into = if (i > 0) i - 1 else 1
                val t = runs[into]
                val merged = SpeedSegment(
                    minOf(s.startWallMs, t.startWallMs), maxOf(s.endWallMs, t.endWallMs), t.tooFast, s.distanceM + t.distanceM,
                )
                val lo = minOf(i, into)
                runs[lo] = merged
                runs.removeAt(lo + 1)
                // Neighbouring runs of the same class (now adjacent) are one run.
                var j = 1
                while (j < runs.size) {
                    if (runs[j].tooFast == runs[j - 1].tooFast) {
                        val a = runs[j - 1]; val b = runs[j]
                        runs[j - 1] = SpeedSegment(a.startWallMs, b.endWallMs, a.tooFast, a.distanceM + b.distanceM)
                        runs.removeAt(j)
                    } else {
                        j++
                    }
                }
                changed = true
            }
        }
        return runs
    }
}
