package app.fieldtick.signal

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/*
 * "FieldTick Rock Protocol v1" — the standard way to measure a rock so finds can be compared fairly across people
 * and detectors. Rationale and references: docs/measurement/ROCK_MEASUREMENT_PROTOCOL.md. Everything here is pure
 * logic (no Android) so the engine, the wizard and the leaderboard share one definition.
 */

/** How the detector meets the rock. Results of different geometries are not comparable with each other. */
enum class RockGeometry {
    /** Hand specimen: the marked crystal position pressed on the specimen's hottest spot (a small source). */
    SPECIMEN,

    /**
     * Detector lying flat on a large rock face, boulder or outcrop (≳ 0.5 m across, ≳ 0.3 m thick): the rock is an
     * "infinite" 2π source and the reading no longer depends on the rock's size — the most comparable geometry.
     */
    OUTCROP,
}

/** What the user confirmed in the preparation checklist, plus facts the wizard collected. */
data class RockProtocolSetup(
    val geometry: RockGeometry = RockGeometry.SPECIMEN,
    /** The protective (silicone) case stayed on: adds a few mm of distance, which at contact changes the reading. */
    val caseOn: Boolean = false,
    /** Specimen in a thin plastic bag (contamination control; negligible effect on gamma rays). */
    val bagged: Boolean = true,
    /** The detector's marked crystal position faces the hottest spot found in the search phase. */
    val crystalOnHotSpot: Boolean = true,
    /** Highest count rate seen while searching for the hottest spot, cps (null = search skipped). */
    val searchPeakCps: Double? = null,
    /** The detector delivers spectra (driver capability `SPECTRUM`); without them the spectroscopy steps are skipped. */
    val supportsSpectrum: Boolean = true,
    /** This measurement repeats (re-positions) measurement [repeatOfRockId] to check reproducibility. */
    val repeatOfRockId: Long? = null,
)

/**
 * Compliance findings. [blocking] flags make a measurement non-standard: it is still saved and shown, but the
 * leaderboard ranks only standard measurements by default. The [bit] values are persisted — never renumber.
 */
enum class RockFlag(val bit: Int, val blocking: Boolean) {
    /** Protective case on (geometry differs from the standard contact geometry). */
    CASE_ON(0, true),

    /** No background at all: "net" would be gross. */
    BACKGROUND_UNKNOWN(1, true),

    /** Only the automatic background estimate — biased by searching around the rock. Capture one explicitly. */
    BACKGROUND_NOT_CAPTURED(2, true),

    /** Captured background older than the protocol limit (it varies from place to place, and radon varies in time). */
    BACKGROUND_STALE(3, true),

    /** Less than the protocol's counting time was accumulated. */
    TOO_SHORT(4, true),

    /** The rate changed during counting (rock or detector moved): the result describes no single position. */
    MOVED(5, true),

    /** The data stream had gaps; only the time with data was credited (not a problem if the time is still enough). */
    INTERRUPTED(6, false),

    /** Counting stopped at the time limit before the precision target (weak rock or small detector). */
    PRECISION_NOT_REACHED(7, false),

    /** Net rate below 3σ: indistinguishable from background. A valid (low) result. */
    NOT_SIGNIFICANT(8, false),

    /** Very high count rate: dead time / pile-up may make the detector under-read and distort the spectrum. */
    HIGH_RATE(9, false),

    /** Not bagged: contamination risk only (does not change the reading). */
    NOT_BAGGED(10, false),

    /** The detector supports spectra but none was saved with this measurement. */
    SPECTRUM_MISSING(11, false),

    /** Measured with the crystal mark not on the hottest spot, or the counted rate is well below the search peak. */
    OFF_HOT_SPOT(12, false),
    ;

    companion object {
        fun toMask(flags: Collection<RockFlag>): Int = flags.fold(0) { m, f -> m or (1 shl f.bit) }
        fun fromMask(mask: Int): Set<RockFlag> = entries.filterTo(LinkedHashSet()) { mask and (1 shl it.bit) != 0 }
    }
}

/** Numeric limits of the protocol (see the protocol document for the reasoning behind each default). */
data class RockProtocolLimits(
    /** Counted (accumulated, after warm-up) time, ms. 180 s — see "Counting time" in the protocol. */
    val minAccumulatedMs: Long = 180_000,
    /** Hard stop, ms (also when the precision target is not reached). */
    val maxDurationMs: Long = 600_000,
    /** Keep counting after [minAccumulatedMs] until the gross rate's relative 1σ is at most this. */
    val targetRelativeUncertainty: Double = 0.03,
    /** A captured background older than this at the start of counting is stale. */
    val backgroundMaxAgeMs: Long = 30 * 60_000L,
    /** Above this gross rate the detector's dead time / pile-up starts to matter. */
    val highRateCps: Double = 20_000.0,
    /** Counted gross rate below this fraction of the (noisy, so generous) search peak → [RockFlag.OFF_HOT_SPOT]. */
    val searchPeakFraction: Double = 0.5,
)

/** Outcome of [RockProtocol.assess]. */
data class RockAssessment(val flags: Set<RockFlag>) {
    /** No blocking flag: a standard measurement, ranked on the leaderboard by default. */
    val compliant: Boolean get() = flags.none { it.blocking }
    val mask: Int get() = RockFlag.toMask(flags)
}

/** Freshness of the background a protocol measurement would use. */
enum class BackgroundCheck { OK, MISSING, AUTO_ONLY, STALE }

object RockProtocol {
    /** Persisted with each measurement. Bump when a rule changes in a way that makes results incomparable. */
    const val VERSION = 1
    const val NAME = "FieldTick Rock Protocol v1"

    val DEFAULT_LIMITS = RockProtocolLimits()

    /** Rock-measurement tuning that implements the protocol's counting rule ("180 s, or until 3 %, whichever later"). */
    fun config(limits: RockProtocolLimits = DEFAULT_LIMITS, base: RockConfig = RockConfig()): RockConfig = base.copy(
        minDurationMs = limits.minAccumulatedMs,
        minAccumulatedMs = limits.minAccumulatedMs,
        maxDurationMs = max(limits.maxDurationMs, limits.minAccumulatedMs + base.warmupMaxMs),
        targetRelativeUncertainty = limits.targetRelativeUncertainty,
    )

    /** Whether the background in force is good enough to start a protocol measurement now. */
    fun checkBackground(
        source: BackgroundSource,
        capturedAtWallMs: Long?,
        nowWallMs: Long,
        limits: RockProtocolLimits = DEFAULT_LIMITS,
    ): BackgroundCheck = when {
        source == BackgroundSource.UNKNOWN -> BackgroundCheck.MISSING
        source == BackgroundSource.AUTO || capturedAtWallMs == null -> BackgroundCheck.AUTO_ONLY
        nowWallMs - capturedAtWallMs > limits.backgroundMaxAgeMs -> BackgroundCheck.STALE
        else -> BackgroundCheck.OK
    }

    /**
     * Compliance of a finished measurement.
     * @param backgroundCapturedAtWallMs when the background in force was captured (null = automatic/unknown).
     * @param spectrumSaved whether a rock spectrum was stored (null = not known yet; no flag).
     */
    fun assess(
        setup: RockProtocolSetup,
        result: RockResult,
        backgroundCapturedAtWallMs: Long?,
        spectrumSaved: Boolean?,
        limits: RockProtocolLimits = DEFAULT_LIMITS,
    ): RockAssessment {
        val f = LinkedHashSet<RockFlag>()
        if (setup.caseOn) f += RockFlag.CASE_ON
        when (checkBackground(result.backgroundSource, backgroundCapturedAtWallMs, result.startedAtWallMs, limits)) {
            BackgroundCheck.MISSING -> f += RockFlag.BACKGROUND_UNKNOWN
            BackgroundCheck.AUTO_ONLY -> f += RockFlag.BACKGROUND_NOT_CAPTURED
            BackgroundCheck.STALE -> f += RockFlag.BACKGROUND_STALE
            BackgroundCheck.OK -> Unit
        }
        if (result.accumulatedMs < limits.minAccumulatedMs) f += RockFlag.TOO_SHORT
        if (result.stability?.moved() == true) f += RockFlag.MOVED
        if (result.interrupted) f += RockFlag.INTERRUPTED
        if (result.accumulatedMs >= limits.minAccumulatedMs && result.grossRelativeUncertainty > limits.targetRelativeUncertainty) {
            f += RockFlag.PRECISION_NOT_REACHED
        }
        if (result.backgroundKnown && !result.significant) f += RockFlag.NOT_SIGNIFICANT
        if (max(result.grossCps, result.peakCps) > limits.highRateCps) f += RockFlag.HIGH_RATE
        if (!setup.bagged) f += RockFlag.NOT_BAGGED
        if (setup.supportsSpectrum && spectrumSaved == false) f += RockFlag.SPECTRUM_MISSING
        val peak = setup.searchPeakCps
        if (!setup.crystalOnHotSpot || (peak != null && peak > 0 && result.grossCps < limits.searchPeakFraction * peak)) {
            f += RockFlag.OFF_HOT_SPOT
        }
        return RockAssessment(f)
    }
}

/** Counting-statistics planning (Poisson; Knoll, *Radiation Detection and Measurement*, ch. 3). */
object CountingPlan {
    /** Seconds to reach a relative 1σ of [relative] on a rate of [cps]: N = 1/rel² counts. */
    fun timeForRelativeUncertainty(cps: Double, relative: Double): Double =
        if (cps <= 0 || relative <= 0) Double.POSITIVE_INFINITY else 1.0 / (relative * relative * cps)

    /** Relative 1σ of a net rate from gross [grossCps] counted [grossS] and background [bgCps] counted [bgS]. */
    fun netRelativeUncertainty(grossCps: Double, grossS: Double, bgCps: Double, bgS: Double): Double {
        val net = grossCps - bgCps
        if (net <= 0 || grossS <= 0 || bgS <= 0) return Double.POSITIVE_INFINITY
        return sqrt(grossCps / grossS + bgCps / bgS) / net
    }

    /** Background time that minimises the net uncertainty for a fixed total: t_b = t_s·√(R_b/R_s). */
    fun optimalBackgroundTimeS(sampleS: Double, grossCps: Double, bgCps: Double): Double =
        if (grossCps <= 0 || bgCps <= 0) sampleS else sampleS * sqrt(bgCps / grossCps)
}

/** Outcome of comparing a repeat (re-positioned) measurement with the first. */
data class RockRepeat(
    /** (second − first) / mean of the two net values. */
    val relativeDifference: Double,
    /** Within 2σ statistically, or within [RockRepeatability.TOLERANCE] — the placement is reproducible. */
    val reproducible: Boolean,
)

object RockRepeatability {
    /** Placement-to-placement agreement accepted as "reproducible" even when counting σ is tiny. */
    const val TOLERANCE = 0.20

    fun compare(first: ComparableScore, second: ComparableScore): RockRepeat? {
        val mean = (first.netMicroSvH + second.netMicroSvH) / 2
        if (!mean.isFinite() || mean <= 0) return null
        val d = second.netMicroSvH - first.netMicroSvH
        val s = sqrt(first.netMicroSvHSigma * first.netMicroSvHSigma + second.netMicroSvHSigma * second.netMicroSvHSigma)
        val rel = d / mean
        return RockRepeat(rel, abs(d) <= 2 * s || abs(rel) <= TOLERANCE)
    }
}
