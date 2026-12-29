package app.fieldtick.signal

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.DetectorProfile
import app.fieldtick.model.Sample
import app.fieldtick.model.Trend

/**
 * Everything the app needs about the live signal after one sample. Values that depend on the background
 * ([ratio], [sigma], [smoothedRatio]) are null while the background is unknown — never faked.
 */
data class SignalSnapshot(
    val elapsedMs: Long,
    val wallMs: Long,
    /** Raw device values of this sample. */
    val cps: Double,
    val cpsErrPct: Double,
    val doseRateMicroSvH: Double,
    /** Effective counting time behind [cps] (from the device error %), seconds. */
    val countingTimeS: Double,
    /** 1σ of [cps] in cps (from the device error %, or Poisson over [countingTimeS]). */
    val cpsSigma: Double,
    /** Adaptive display values. */
    val smoothedCps: Double,
    val smoothedDoseRateMicroSvH: Double,
    val background: BackgroundEstimate,
    /** cps / background (device-filtered cps, not display-smoothed, so alarms are not delayed). */
    val ratio: Double?,
    /** smoothedCps / background, for display. */
    val smoothedRatio: Double?,
    /** Short-window significance above background, σ. */
    val sigma: Double?,
    val trend: Trend,
    val trendState: TrendState,
    val hotspot: HotspotState,
    /** ENTERED/EXITED on the sample where it happened, else null. */
    val hotspotEvent: HotspotEvent?,
    /** Variometer intensity 0..1 (0 inside the dead-band or when background unknown). */
    val intensity: Float,
    /** Running explicit background capture, if any. */
    val backgroundCapture: BackgroundCaptureProgress?,
    /** A background capture that completed on this sample — persist it. */
    val backgroundCaptured: BackgroundState?,
    /** Running/finished rock measurement, if any. */
    val rock: RockProgress?,
    /** True when this sample followed a data gap longer than `gapResetMs` (short-term state was reset). */
    val afterGap: Boolean,
    /** Device (or Poisson) relative 1σ error of the dose rate of this sample, % (NaN = unknown or dose unknown). */
    val doseRateErrPct: Double = Double.NaN,
    /**
     * Relative 1σ errors of [smoothedCps] / [smoothedDoseRateMicroSvH], %: the raw error of the sample scaled by
     * `√(teff / T)`, where `teff` is the counting time behind one record and `T` the effective time of the average of
     * the records smoothed so far ([Stats.combinedTimeS] of `teff` and the smoothing span). Equal to the raw error right
     * after a reset; for independent 1 s records it shrinks as 1/√n, for already-filtered records (RadiaCode) less.
     */
    val smoothedCpsErrPct: Double = Double.NaN,
    val smoothedDoseRateErrPct: Double = Double.NaN,
)

/**
 * Facade over the whole `:core:signal` chain for one detector. Call [onSample] for every device
 * `RealTimeData` sample (≈2 Hz) and render/route the returned [SignalSnapshot].
 *
 * Not thread-safe: call from one coroutine/thread.
 *
 * Create one per detector ([DetectorProfile]); persist [BackgroundState] (from
 * [SignalSnapshot.backgroundCaptured] or [capturedBackground]) keyed by detector serial and give it back
 * with [restoreBackground] after a restart.
 */
class SignalProcessor(
    val profile: DetectorProfile,
    val config: SignalConfig = SignalConfig(),
    alarmConfig: AlarmConfig = AlarmConfig(),
) {
    private val background = BackgroundEstimator(profile, config)
    private val hotspot = HotspotDetector(config, alarmConfig.hotspotSigma)
    private val trend = TrendEstimator(config)
    private val smoother = AdaptiveSmoother(config)
    private val vario = VariometerMapper(config.vario)
    private var rockMeasurement: RockMeasurement? = null
    private var lastElapsed = Long.MIN_VALUE

    /** Last snapshot produced, or null before the first valid sample. */
    var snapshot: SignalSnapshot? = null
        private set

    /** Apply changed user settings (hotspot σ). */
    fun updateAlarmConfig(alarmConfig: AlarmConfig) {
        hotspot.thresholdSigma = alarmConfig.hotspotSigma
    }

    /** Current background estimate. */
    val currentBackground: BackgroundEstimate get() = background.estimate

    /** Captured background in force (persist this), or null. */
    val capturedBackground: BackgroundState? get() = background.captured

    /** Start a "set background" capture at [elapsedMs] (use the latest sample's elapsedMs or the monotonic clock). */
    fun startBackgroundCapture(elapsedMs: Long) = background.startCapture(elapsedMs)

    /** Stop a capture early; returns the accepted [BackgroundState] (persist it) or null if too short. */
    fun finishBackgroundCaptureNow(wallMs: Long): BackgroundState? = background.finishCaptureNow(wallMs)

    fun cancelBackgroundCapture() = background.cancelCapture()

    /** Forget the captured background and use the automatic estimate. */
    fun clearCapturedBackground() = background.clearCaptured()

    /** Restore a persisted background; false if it is for another detector. */
    fun restoreBackground(state: BackgroundState): Boolean = background.restore(state)

    /** Drop the automatic background history (new site). */
    fun resetAutoBackground() = background.resetAuto()

    /**
     * Start a rock measurement now, freezing the current background as reference. Returns false if the
     * processor has not seen a sample yet. [rockConfig] overrides the tuning (e.g. [RockProtocol.config]).
     */
    fun startRockMeasurement(rockConfig: RockConfig = config.rock): Boolean {
        val s = snapshot ?: return false
        rockMeasurement = RockMeasurement(profile, background.estimate, s.elapsedMs, s.wallMs, rockConfig)
        return true
    }

    /** Stop the rock measurement now; returns the final result (null if still warming up / none running). */
    fun finishRockMeasurement(): RockResult? = rockMeasurement?.finish()

    /** Discard the rock measurement (no result). */
    fun cancelRockMeasurement() {
        rockMeasurement = null
    }

    /** Reset short-term state (trend, smoothing, hotspot, variometer). Background is kept. */
    fun resetShortTerm() {
        hotspot.reset()
        trend.reset()
        smoother.reset()
        vario.reset()
    }

    /** Last valid dose rate seen (fallback substitute when the calibration factor is unusable). */
    private var lastValidDose = Double.NaN

    /**
     * Ingest one sample. Samples with non-finite/negative cps or non-increasing `elapsedMs` are ignored
     * (the previous snapshot is returned, or null if there is none).
     *
     * A sample with a non-finite or negative dose rate is still accepted (its count rate is valid), but its dose
     * is **unknown**: the snapshot carries NaN in [SignalSnapshot.doseRateMicroSvH] and
     * [SignalSnapshot.smoothedDoseRateMicroSvH] (shown as "–"; the dose-rate alarm rules freeze) — never 0, which
     * would read as "all clear" and clear an active dose-rate alarm. Internally the accumulators (smoothing,
     * background, rock, hotspot) are fed the calibrated estimate cps / [DetectorProfile.cpsPerMicroSvH] instead,
     * so one bad reading can't poison them with NaN.
     */
    fun onSample(sample: Sample): SignalSnapshot? {
        if (!sample.cps.isFinite() || sample.cps < 0.0 || sample.elapsedMs <= lastElapsed) return snapshot
        val doseKnown = sample.doseRateMicroSvH.isFinite() && sample.doseRateMicroSvH >= 0.0
        if (doseKnown) lastValidDose = sample.doseRateMicroSvH
        val clean = if (doseKnown) sample else sample.copy(doseRateMicroSvH = substituteDose(sample.cps))
        val afterGap = lastElapsed != Long.MIN_VALUE && clean.elapsedMs - lastElapsed > config.gapResetMs
        // Close a hotspot that was open when the stream stopped, so consumers always see ENTERED → EXITED.
        val gapExit = if (afterGap) hotspot.forceExit(lastElapsed) else null
        if (afterGap) resetShortTerm()
        lastElapsed = clean.elapsedMs

        val teff = Stats.effectiveTimeS(clean, config)
        val captured = background.onSample(clean, teff, hotspot.state.active)
        val bg = background.estimate
        val hs = hotspot.update(clean, teff, bg)
        val tr = trend.update(clean, teff)
        val sm = smoother.update(clean, teff)
        val ratio = if (bg.isKnown) clean.cps / bg.cps else null
        val smoothedRatio = if (bg.isKnown) sm.cps / bg.cps else null
        val sigma = hs.state.sigma
        val intensity = vario.map(sigma, ratio)
        val rock = rockMeasurement?.update(clean, teff)
        val smErrFactor = kotlin.math.sqrt(teff / Stats.combinedTimeS(teff, sm.spanMs / 1000.0)).coerceIn(0.0, 1.0)
        val cpsSigma = if (clean.cpsErrPct.isFinite() && clean.cpsErrPct > 0) clean.cps * clean.cpsErrPct / 100.0
        else kotlin.math.sqrt(clean.cps.coerceAtLeast(Stats.MIN_RATE) / teff)

        return SignalSnapshot(
            elapsedMs = clean.elapsedMs,
            wallMs = clean.wallMs,
            cps = clean.cps,
            cpsErrPct = clean.cpsErrPct,
            doseRateMicroSvH = if (doseKnown) clean.doseRateMicroSvH else Double.NaN,
            countingTimeS = teff,
            cpsSigma = cpsSigma,
            smoothedCps = sm.cps,
            smoothedDoseRateMicroSvH = if (doseKnown) sm.doseRateMicroSvH else Double.NaN,
            background = bg,
            ratio = ratio,
            smoothedRatio = smoothedRatio,
            sigma = sigma,
            trend = tr.trend,
            trendState = tr,
            hotspot = hs.state,
            hotspotEvent = hs.event ?: gapExit,
            intensity = intensity,
            backgroundCapture = background.captureProgress,
            backgroundCaptured = captured,
            rock = rock,
            afterGap = afterGap,
            doseRateErrPct = if (doseKnown) clean.doseRateErrPct else Double.NaN,
            smoothedCpsErrPct = clean.cpsErrPct * smErrFactor,
            smoothedDoseRateErrPct = if (doseKnown) clean.doseRateErrPct * smErrFactor else Double.NaN,
        ).also { snapshot = it }
    }

    /** Internal stand-in for an unknown dose rate (never shown): calibrated estimate, else the last valid value. */
    private fun substituteDose(cps: Double): Double {
        val k = profile.cpsPerMicroSvH
        if (k.isFinite() && k > 0.0) return cps / k
        return if (lastValidDose.isFinite()) lastValidDose else 0.0
    }
}
