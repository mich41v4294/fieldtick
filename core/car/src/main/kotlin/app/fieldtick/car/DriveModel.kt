package app.fieldtick.car

/**
 * One reading of a drive at the engine's ~1 Hz: the detector's count and dose rate with the position that was current.
 * Position fields are null when no fix was available. [speedMps] is the fix's own (Doppler) speed, used only until the
 * tracker's displacement window has filled.
 */
data class DriveSample(
    val wallMs: Long,
    val cps: Double,
    val doseRateMicroSvH: Double,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Float? = null,
    val altitudeM: Double? = null,
    val speedMps: Float? = null,
)

/**
 * Tunables of the car core (docs/design/CAR_MODE.md). Defaults are the documented ones; the user-facing ones are
 * settings ([binDistanceM], [tooFastKmh]).
 */
data class CarParams(
    /** A bin closes after this much track (and [minBinMs]). */
    val binDistanceM: Double = 25.0,
    val minBinMs: Long = 1_000,
    /** A bin closes after this long even when the car barely moves (traffic jam, red light). */
    val maxBinMs: Long = 30_000,
    /** Speed is the displacement over this window, never between two single fixes. */
    val speedWindowMs: Long = 5_000,
    /** The reading lags the position by this long: bin and pin positions are moved back along the track by it. */
    val detectorLagS: Double = 2.0,
    /** Fixes worse than this are unusable. */
    val maxAccuracyM: Float = 30f,
    /** Longer pause between two fixes: a gap, nothing is drawn or counted across it. */
    val maxGapMs: Long = 10_000,
    /** Faster than this between two fixes (m/s) is a GNSS glitch: treated as a gap. */
    val maxPlausibleSpeedMps: Double = 70.0,
    /** "Too fast for spot finds" above this (km/h); leaves again below [tooFastExitFraction] of it. */
    val tooFastKmh: Double = 50.0,
    val tooFastExitFraction: Double = 0.9,
    /** A too-fast / not-too-fast run shorter than this is merged into its neighbours in the segment list. */
    val minSegmentMs: Long = 3_000,
    /** Below this speed the car counts as standing (no distance bins by distance, only by time). */
    val standingMps: Double = 1.0,
    // ---- hotspots ----
    val hotspotSigma: Double = 5.0,
    val hotspotRatio: Double = 1.5,
    val hotspotMinDeltaMicroSvH: Double = 0.03,
    /** Continuation and re-arm thresholds of a running hotspot. */
    val hotspotKeepRatio: Double = 1.2,
    val hotspotKeepSigma: Double = 2.0,
    /** Bins below the keep thresholds that end a hotspot. */
    val hotspotEndBins: Int = 2,
    /** The road background is the median of this many recent non-hotspot bins ... */
    val backgroundBins: Int = 60,
    /** ... and needs at least this many before any hotspot can be called. */
    val minBackgroundBins: Int = 8,
    /** A revisit pin carries the peak dose of this window. */
    val pinPeakWindowMs: Long = 10_000,
    /** A pin needs a usable fix not older than this. */
    val pinMaxFixAgeMs: Long = 5_000,
) {
    val tooFastMps: Double get() = tooFastKmh / 3.6

    companion object {
        val BIN_DISTANCE_CHOICES_M: List<Int> = listOf(10, 25, 50, 100)
    }
}

/** A closed distance bin: the unit of the derived layer. Positions are lag-corrected. */
data class DriveBin(
    val startWallMs: Long,
    val endWallMs: Long,
    val lat: Double,
    val lon: Double,
    val distanceM: Double,
    val meanSpeedMps: Double,
    /** Counts in the bin (cps x live time) and the live time they were collected in. */
    val counts: Double,
    val liveS: Double,
    val cps: Double,
    val doseRateMicroSvH: Double,
    val tooFast: Boolean,
    val standing: Boolean,
    val samples: Int,
) {
    val durationMs: Long get() = endWallMs - startWallMs
    val meanSpeedKmh: Double get() = meanSpeedMps * 3.6
}

/** A contiguous run of bins that were (not) too fast for spot finds. */
data class SpeedSegment(
    val startWallMs: Long,
    val endWallMs: Long,
    val tooFast: Boolean,
    val distanceM: Double,
)

/** An elevated stretch of road. Position and values are those of the peak bin. */
data class RoadHotspot(
    val seq: Int,
    val startWallMs: Long,
    val endWallMs: Long,
    val lat: Double,
    val lon: Double,
    val speedKmh: Double,
    val peakDoseRateMicroSvH: Double,
    val peakCps: Double,
    /** Peak rate over the road background. */
    val ratio: Double,
    val sigma: Double,
    val lengthM: Double,
    /** Passed too fast to localise: "something here". */
    val tooFast: Boolean,
)

/** A "to revisit" pin: a deliberate mark by the user, never a find. */
data class RevisitPin(
    val wallMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float?,
    val speedKmh: Double,
    val peakDoseRateMicroSvH: Double,
    val peakCps: Double,
    val tooFast: Boolean,
)

/** What the tracker reports while samples arrive. */
sealed interface DriveEvent {
    data class BinClosed(val bin: DriveBin) : DriveEvent
    data class HotspotStarted(val hotspot: RoadHotspot) : DriveEvent
    data class HotspotEnded(val hotspot: RoadHotspot) : DriveEvent
    data class TooFastChanged(val tooFast: Boolean) : DriveEvent
    /** Data or position was missing longer than [CarParams.maxGapMs]; the track continues in a new run. */
    data class Gap(val wallMs: Long) : DriveEvent
}

/** The finished drive in numbers. */
data class DriveSummary(
    val startWallMs: Long,
    val endWallMs: Long,
    val distanceM: Double,
    val movingMs: Long,
    val avgSpeedKmh: Double,
    val maxSpeedKmh: Double,
    val tooFastDistanceM: Double,
    val maxDoseRateMicroSvH: Double,
    val maxDoseLat: Double?,
    val maxDoseLon: Double?,
    /** Median dose rate of the bins: the road background. */
    val medianDoseRateMicroSvH: Double?,
    val hotspots: List<RoadHotspot>,
    val revisitCount: Int,
    val binCount: Int,
    val sampleCount: Int,
    val droppedNoFix: Int,
) {
    val durationMs: Long get() = endWallMs - startWallMs
    val tooFastFraction: Double get() = if (distanceM > 0) (tooFastDistanceM / distanceM).coerceIn(0.0, 1.0) else 0.0
}

/** Result of replaying stored samples. */
data class DriveAnalysis(
    val bins: List<DriveBin>,
    val segments: List<SpeedSegment>,
    val hotspots: List<RoadHotspot>,
    val summary: DriveSummary?,
)
