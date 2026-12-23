package app.fieldtick.signal

/**
 * Tuning for the live signal chain. Defaults are chosen for a ~2 Hz RadiaCode stream; the
 * user-facing thresholds (hotspot σ, relative levels) live in `AlarmConfig` and are passed separately.
 *
 * All durations are milliseconds of `Sample.elapsedMs` (monotonic), never wall clock.
 */
data class SignalConfig(
    // ---- Counting statistics -----------------------------------------------------------------
    /** Counting window assumed when a sample carries no usable error %, seconds. */
    val fallbackWindowS: Double = 2.0,
    /** Clamp for the effective counting time derived from the device error %, seconds. */
    val minEffectiveWindowS: Double = 0.5,
    val maxEffectiveWindowS: Double = 120.0,
    /**
     * Divides every significance value. 1.0 = trust the device error % as pure Poisson. Raise (e.g. 1.2)
     * if field use shows more false hotspots than expected.
     */
    val sigmaInflation: Double = 1.0,

    // ---- Background ------------------------------------------------------------------------------
    /** Duration of an explicit "set background" capture. */
    val backgroundCaptureMs: Long = 60_000,
    /** A capture stopped early is still accepted if it lasted at least this long. */
    val backgroundMinCaptureMs: Long = 10_000,
    /** Automatic estimate: block length, history length and minimum history before it is trusted. */
    val autoBlockMs: Long = 10_000,
    val autoWindowMs: Long = 300_000,
    val autoMinMs: Long = 30_000,
    /** While a hotspot is active the automatic estimate is frozen, but never for longer than this. */
    val autoFreezeMaxMs: Long = 120_000,

    // ---- Hotspot -------------------------------------------------------------------------------
    /** Sliding window the hotspot statistic is evaluated over. */
    val hotspotWindowMs: Long = 2_000,
    /**
     * Consecutive samples that must reach the threshold before a hotspot starts. 2 (≈0.5 s at 2 Hz) rejects
     * single-sample spikes, e.g. when the device filter restarts on a random fluctuation.
     */
    val hotspotConfirmSamples: Int = 2,
    /** Leave the hotspot once significance stays below this for [hotspotExitHoldMs]. */
    val hotspotExitSigma: Double = 2.0,
    val hotspotExitHoldMs: Long = 1_500,
    /** After leaving a hotspot, a new one cannot start for this long. */
    val hotspotRefractoryMs: Long = 3_000,

    // ---- Trend ---------------------------------------------------------------------------------
    val trendLookbackMs: Long = 4_000,
    val trendEnterSigma: Double = 3.0,
    val trendExitSigma: Double = 1.5,
    /** Minimum relative change for a trend (avoids "rising" on tiny but significant changes at high rates). */
    val trendMinRelativeChange: Double = 0.05,
    /** A trend state is held at least this long before it may change. */
    val trendMinHoldMs: Long = 2_000,

    // ---- Adaptive smoothing -------------------------------------------------------------------
    /** A single sample this many σ from the smoothed value resets the smoother (real change). */
    val smoothResetSigma: Double = 3.0,
    /** Two consecutive same-side samples beyond this many σ also reset it. */
    val smoothSoftResetSigma: Double = 2.0,
    /** Longest averaging time constant once the signal is steady. */
    val smoothMaxTauMs: Long = 10_000,

    // ---- Stream hygiene -----------------------------------------------------------------------
    /** A gap in samples longer than this resets short-term state (trend, smoothing, hotspot). */
    val gapResetMs: Long = 10_000,

    // ---- Variometer ----------------------------------------------------------------------------
    val vario: VariometerConfig = VariometerConfig(),

    // ---- Rock measurement ----------------------------------------------------------------------
    val rock: RockConfig = RockConfig(),
)

/** Mapping from significance/ratio to a 0..1 audio/haptic intensity. */
data class VariometerConfig(
    /** Below this significance the intensity is 0 (dead-band at background). */
    val deadBandSigma: Double = 1.5,
    /** Once above the dead-band, stay "on" until significance drops below this (hysteresis). */
    val deadBandExitSigma: Double = 1.0,
    /** Significance that maps to full intensity. */
    val fullScaleSigma: Double = 12.0,
    /** Ratio to background that maps to full intensity. */
    val fullScaleRatio: Double = 10.0,
    /** Curve exponent (< 1 makes small anomalies more audible). */
    val gamma: Double = 0.7,
)

/** Rock (sample) measurement tuning. */
data class RockConfig(
    val minDurationMs: Long = 10_000,
    val maxDurationMs: Long = 120_000,
    /** Settle once the relative 1σ uncertainty of the gross rate is at or below this. */
    val targetRelativeUncertainty: Double = 0.05,
    /**
     * Samples are discarded until the device filter window (effective counting time) fits inside the time
     * since start, clamped to `[warmupMinMs, warmupMaxMs]`, so pre-rock counts don't dilute the result.
     */
    val warmupMinMs: Long = 2_000,
    val warmupMaxMs: Long = 20_000,
    /** Net rate below this many σ is reported as "not above background". */
    val significantSigma: Double = 3.0,
    /**
     * Minimum *accumulated* time (after warm-up, crediting only time with data) before the measurement may
     * settle; 0 = only [minDurationMs] counts. The standard rock protocol ([RockProtocol]) uses this so the
     * discarded warm-up never shortens the counted time.
     */
    val minAccumulatedMs: Long = 0,
)
