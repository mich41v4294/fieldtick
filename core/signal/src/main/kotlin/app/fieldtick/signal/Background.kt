package app.fieldtick.signal

import app.fieldtick.model.DetectorProfile
import app.fieldtick.model.Sample
import kotlin.math.max
import kotlin.math.sqrt

/** Where the current background value comes from. */
enum class BackgroundSource {
    /** Not enough data yet: ratio / σ / hotspot are unavailable. */
    UNKNOWN,

    /** Rolling robust estimate (median of 10 s block means over the last few minutes). */
    AUTO,

    /** Explicit user capture ("set background"). Always preferred over [AUTO]. */
    CAPTURED,
}

/**
 * The background in use. [cps] is in the detector's own counts per second — meaningful only for the
 * detector it was measured with (an RC-110 sees ~2.5× the cps of an RC-103 in the same field).
 */
data class BackgroundEstimate(
    val source: BackgroundSource,
    val cps: Double,
    /** 1σ uncertainty of [cps]. */
    val cpsSigma: Double,
    val doseRateMicroSvH: Double,
    val doseRateSigma: Double,
) {
    val isKnown: Boolean get() = source != BackgroundSource.UNKNOWN && cps > 0.0

    companion object {
        val UNKNOWN = BackgroundEstimate(BackgroundSource.UNKNOWN, 0.0, 0.0, 0.0, 0.0)
    }
}

/**
 * A captured background in a persistable form. The app stores it keyed by [detectorSerial] and hands it
 * back through [BackgroundEstimator.restore] / [SignalProcessor.restoreBackground] after a restart.
 */
data class BackgroundState(
    val detectorSerial: String,
    val detectorModel: String,
    val cps: Double,
    val cpsSigma: Double,
    val doseRateMicroSvH: Double,
    val doseRateSigma: Double,
    /** How long the capture ran. */
    val durationMs: Long,
    /** Wall-clock time of capture completion (display only), epoch ms. */
    val capturedWallMs: Long,
) {
    fun toEstimate(): BackgroundEstimate =
        BackgroundEstimate(BackgroundSource.CAPTURED, cps, cpsSigma, doseRateMicroSvH, doseRateSigma)
}

/** Progress of a running explicit capture. */
data class BackgroundCaptureProgress(
    val startedAtMs: Long,
    val elapsedMs: Long,
    val durationMs: Long,
    val samples: Int,
    /** Running mean so far (for live display). */
    val meanCps: Double,
) {
    val progress: Float get() = if (durationMs <= 0) 1f else (elapsedMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

/**
 * Background estimation for one detector.
 *
 * - **Explicit capture**: [startCapture] then keep feeding samples; after `backgroundCaptureMs` the
 *   mean and its uncertainty become the [BackgroundSource.CAPTURED] background and [onSample] returns
 *   the [BackgroundState] once (persist it).
 * - **Automatic**: samples are averaged into `autoBlockMs` blocks; the estimate is the median of the
 *   block means over `autoWindowMs`. The median is robust against short hotspots and, unlike a low
 *   percentile, nearly unbiased. Updates are frozen while a hotspot is active (bounded by
 *   `autoFreezeMaxMs` so that walking onto genuinely hotter ground eventually re-baselines).
 */
class BackgroundEstimator(
    val profile: DetectorProfile,
    private val config: SignalConfig = SignalConfig(),
) {
    private class Block(val index: Long, val meanCps: Double, val meanDose: Double, val meanTeffS: Double)

    private val blocks = ArrayDeque<Block>()
    private var curIndex = Long.MIN_VALUE
    private var curN = 0
    private var curCps = 0.0
    private var curDose = 0.0
    private var curTeff = 0.0
    private var freezeStartMs: Long? = null

    private var autoEstimate: BackgroundEstimate = BackgroundEstimate.UNKNOWN

    /** Captured background currently in force, if any. */
    var captured: BackgroundState? = null
        private set

    private var capStart: Long? = null
    private var capFirst = 0L
    private var capLast = 0L
    /** Sum of inter-sample intervals, each capped, so a gap in the stream is not credited as counting time. */
    private var capCreditedMs = 0L
    private var capN = 0
    private var capSumCps = 0.0
    private var capSumCps2 = 0.0
    private var capSumVarI = 0.0
    private var capSumDose = 0.0
    private val capTeff = ArrayList<Double>()

    /** The background to use: captured if present, else automatic, else [BackgroundEstimate.UNKNOWN]. */
    val estimate: BackgroundEstimate get() = captured?.toEstimate() ?: autoEstimate

    /** The automatic estimate regardless of any capture (useful to show "background has changed"). */
    val auto: BackgroundEstimate get() = autoEstimate

    /** Running capture progress, or null when no capture is running. */
    var captureProgress: BackgroundCaptureProgress? = null
        private set

    /** Begin an explicit capture at [elapsedMs]. Restarts any capture already running. */
    fun startCapture(elapsedMs: Long) {
        capStart = elapsedMs
        capN = 0; capCreditedMs = 0; capSumCps = 0.0; capSumCps2 = 0.0; capSumVarI = 0.0; capSumDose = 0.0; capTeff.clear()
        captureProgress = BackgroundCaptureProgress(elapsedMs, 0, config.backgroundCaptureMs, 0, 0.0)
    }

    /** Abort a running capture without changing the background. */
    fun cancelCapture() {
        capStart = null
        captureProgress = null
    }

    /**
     * Stop a running capture early. Accepted (and returned) if it ran at least `backgroundMinCaptureMs`,
     * otherwise discarded (returns null).
     */
    fun finishCaptureNow(wallMs: Long): BackgroundState? {
        val start = capStart ?: return null
        val result = if (capN >= 3 && capLast - start >= config.backgroundMinCaptureMs) completeCapture(wallMs) else null
        cancelCapture()
        return result
    }

    /** Forget the captured background (falls back to automatic). */
    fun clearCaptured() {
        captured = null
    }

    /** Restore a persisted capture. Returns false (and ignores it) if it belongs to another detector. */
    fun restore(state: BackgroundState): Boolean {
        if (state.detectorSerial != profile.serial || !(state.cps > 0.0) || !state.cps.isFinite()) return false
        if (!state.cpsSigma.isFinite() || state.cpsSigma < 0.0) return false
        if (!state.doseRateMicroSvH.isFinite() || state.doseRateMicroSvH < 0.0) return false
        captured = state
        return true
    }

    /** Drop the automatic history (e.g. after moving to a new site). */
    fun resetAuto() {
        blocks.clear()
        curIndex = Long.MIN_VALUE
        curN = 0
        freezeStartMs = null
        autoEstimate = BackgroundEstimate.UNKNOWN
    }

    /**
     * Feed one sample. [teffS] is its effective counting time ([Stats.effectiveTimeS]); [hotspotActive]
     * freezes the automatic estimate. Returns the new [BackgroundState] when an explicit capture has
     * just completed, else null.
     */
    fun onSample(sample: Sample, teffS: Double, hotspotActive: Boolean): BackgroundState? {
        val captureResult = feedCapture(sample, teffS)
        feedAuto(sample, teffS, hotspotActive)
        return captureResult
    }

    private fun feedCapture(sample: Sample, teffS: Double): BackgroundState? {
        val start = capStart ?: return null
        if (sample.elapsedMs < start) return null
        if (capN == 0) capFirst = sample.elapsedMs else capCreditedMs += minOf(sample.elapsedMs - capLast, MAX_CREDIT_STEP_MS)
        capLast = sample.elapsedMs
        capN++
        capSumCps += sample.cps
        capSumCps2 += sample.cps * sample.cps
        capSumVarI += sample.cps / teffS // Poisson variance of this reading
        capSumDose += sample.doseRateMicroSvH
        capTeff += teffS
        val elapsed = sample.elapsedMs - start
        captureProgress = BackgroundCaptureProgress(start, elapsed, config.backgroundCaptureMs, capN, capSumCps / capN)
        if (elapsed >= config.backgroundCaptureMs && capN >= 3) {
            val r = completeCapture(sample.wallMs)
            cancelCapture()
            return r
        }
        return null
    }

    private fun completeCapture(wallMs: Long): BackgroundState? {
        val start = capStart ?: return null
        val mean = capSumCps / capN
        if (!(mean > 0.0)) return null
        val dose = capSumDose / capN
        val teff = Stats.median(capTeff.toDoubleArray())
        val spanS = max(capCreditedMs / 1000.0, 0.0)
        val tCount = max(Stats.combinedTimeS(teff, spanS), config.minEffectiveWindowS)
        val poisson = sqrt(mean / tCount)
        // If readings scatter more than their own Poisson errors explain (capture taken while moving over
        // varying ground), inflate the uncertainty by that excess.
        val observedVar = max(capSumCps2 / capN - mean * mean, 0.0)
        val expectedVar = capSumVarI / capN
        val excess = if (expectedVar > 0) max(observedVar / expectedVar, 1.0) else 1.0
        val sigma = poisson * sqrt(excess)
        val state = BackgroundState(
            detectorSerial = profile.serial,
            detectorModel = profile.model,
            cps = mean,
            cpsSigma = sigma,
            doseRateMicroSvH = dose,
            doseRateSigma = dose * sigma / mean,
            durationMs = capLast - start,
            capturedWallMs = wallMs,
        )
        captured = state
        return state
    }

    private fun feedAuto(sample: Sample, teffS: Double, hotspotActive: Boolean) {
        if (hotspotActive) {
            val fs = freezeStartMs ?: sample.elapsedMs.also { freezeStartMs = it }
            if (sample.elapsedMs - fs < config.autoFreezeMaxMs) return
        } else {
            freezeStartMs = null
        }
        val idx = Math.floorDiv(sample.elapsedMs, config.autoBlockMs)
        if (idx != curIndex) {
            finalizeBlock()
            curIndex = idx
            curN = 0; curCps = 0.0; curDose = 0.0; curTeff = 0.0
        }
        curN++
        curCps += sample.cps
        curDose += sample.doseRateMicroSvH
        curTeff += teffS
    }

    private fun finalizeBlock() {
        if (curIndex == Long.MIN_VALUE || curN < 3) return
        blocks.addLast(Block(curIndex, curCps / curN, curDose / curN, curTeff / curN))
        val keepBlocks = max(config.autoWindowMs / config.autoBlockMs, 1L)
        while (blocks.isNotEmpty() && blocks.first().index <= curIndex - keepBlocks) blocks.removeFirst()
        recomputeAuto()
    }

    private fun recomputeAuto() {
        val blockS = config.autoBlockMs / 1000.0
        if (blocks.size * config.autoBlockMs < config.autoMinMs) {
            autoEstimate = BackgroundEstimate.UNKNOWN
            return
        }
        val means = DoubleArray(blocks.size) { blocks[it].meanCps }
        val bg = Stats.median(means)
        if (!(bg > 0.0)) {
            autoEstimate = BackgroundEstimate.UNKNOWN
            return
        }
        val dose = Stats.median(DoubleArray(blocks.size) { blocks[it].meanDose })
        val teff = Stats.median(DoubleArray(blocks.size) { blocks[it].meanTeffS })
        // Expected Poisson scatter of one block mean, vs the observed (robust) scatter.
        val blockPoisson = sqrt(bg / Stats.combinedTimeS(teff, blockS))
        val spread = max(Stats.madSigma(means), blockPoisson)
        // Blocks shorter than the device filter are correlated: count independent blocks only.
        val nIndep = max(blocks.size * blockS / max(blockS, teff), 1.0)
        val sigma = 1.2533 * spread / sqrt(nIndep)
        autoEstimate = BackgroundEstimate(BackgroundSource.AUTO, bg, sigma, dose, if (bg > 0) dose * sigma / bg else 0.0)
    }

    private companion object {
        /** Longest interval between two samples credited as counting time (≈ 4 samples at 2 Hz). */
        const val MAX_CREDIT_STEP_MS = 2_000L
    }
}
