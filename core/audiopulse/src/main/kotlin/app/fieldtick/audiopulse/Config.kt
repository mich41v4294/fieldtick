package app.fieldtick.audiopulse

/** What is plugged into (or listened to by) the audio input. */
enum class InputMode {
    /**
     * Electrical pulses from a detector's pulse/earphone output (Geiger kits, audio-jack Geiger
     * counters) through a cable into a microphone or line input. Best accuracy.
     */
    WIRED_PULSES,

    /**
     * The phone's microphone listens to a detector's speaker clicks. Convenient, least accurate:
     * ambient noise, speech and our own tick sounds can be counted, and clicks merge above a few
     * tens of counts per second.
     */
    ACOUSTIC,

    /**
     * A scintillator + photomultiplier/SiPM + preamplifier into a line input (sound-card MCA): every
     * pulse's height is measured and binned into a spectrum, as well as counted.
     */
    PULSE_HEIGHT_SPECTRUM,
}

/** Pulse polarity at the input. */
enum class Polarity {
    /** Learn it from the leading edge of the first pulses, then lock (and re-learn if it flips). */
    AUTO,
    POSITIVE,
    NEGATIVE,

    /** Either sign (absolute value). Used for acoustic clicks, which ring in both directions. */
    BOTH,
}

/** How a pulse's size is measured in [InputMode.PULSE_HEIGHT_SPECTRUM]. */
enum class HeightEstimator {
    /** Maximum sample, refined by a parabola through the three samples around it. */
    PEAK,

    /**
     * Baseline-corrected sum of the samples over the integration window. For a band-limited pulse
     * (sound cards filter below Nyquist) the sum does not depend on where the samples fall, so it is
     * immune to the sampling-phase jitter that limits [PEAK] at low sample rates.
     */
    AREA,
}

/** Pulse-height analyser settings. */
data class PhaSettings(
    /** Histogram channels. */
    val channels: Int = 1024,
    val estimator: HeightEstimator = HeightEstimator.AREA,
    /** Samples averaged before the trigger to restore the baseline, µs. */
    val baselineUs: Double = 150.0,
    /** Integration / analysis window after the trigger, µs; another trigger inside it is pile-up. */
    val windowUs: Double = 300.0,
    /** Height mapped to the last channel, in full-scale units (1.0 = 0 dBFS). */
    val fullScale: Float = 1.0f,
    /** Reject pulses whose width at half maximum deviates from the running median by more than this fraction. */
    val shapeTolerance: Double = 0.5,
    /** Energy calibration; null = channels only. */
    val calibration: EnergyCalibration? = null,
) {
    init {
        require(channels in 64..16_384) { "channels $channels outside 64..16384" }
        require(baselineUs > 0 && windowUs > 0) { "windows must be positive" }
        require(fullScale > 0f && fullScale <= 1f) { "fullScale outside (0, 1]" }
    }
}

/**
 * Everything the [AudioPulseProcessor] needs. Use [defaults] for a mode, then override.
 *
 * Thresholds are in full-scale units of the *filtered* signal: `fixedThreshold` wins over
 * `thresholdSigma`·σ, and the threshold never goes below `minThreshold`.
 */
data class AudioPulseConfig(
    val mode: InputMode,
    val polarity: Polarity,
    /** k in the k·σ adaptive threshold. */
    val thresholdSigma: Double,
    /** Absolute threshold (e.g. from [ThresholdCalibrator]); null = adaptive k·σ. */
    val fixedThreshold: Float? = null,
    /** Lower bound of the threshold, so a near-silent input doesn't count dither. */
    val minThreshold: Float,
    /** Release level as a fraction of the threshold (hysteresis). */
    val hysteresis: Float = 0.5f,
    /** Narrower events are glitches, µs (0 = no limit). */
    val minWidthUs: Double,
    /** Wider events are not pulses (wind, speech, a cable being plugged), µs. */
    val maxWidthUs: Double,
    /**
     * Software dead time (non-paralysable), µs. Set it at or above the detector's own dead time so the
     * correction covers both, and above the pulse length so ringing isn't counted twice.
     */
    val deadTimeUs: Double,
    /** Corner of the input high-pass, Hz (removes DC, hum, wind, speech fundamentals in acoustic mode). */
    val highPassHz: Double,
    /** Acoustic mode: envelope release time constant, µs. */
    val envelopeReleaseUs: Double = 400.0,
    /** Acoustic mode: peak must exceed the RMS of the preceding 5 ms by this factor (0 = off). */
    val impulsiveRatio: Double = 4.0,
    /**
     * Acoustic mode: quiet time that still belongs to the same event, µs. Long enough that voiced
     * speech (pitch pulses every 3–10 ms) merges into one long event, which the width gate rejects.
     */
    val acousticMergeUs: Double = 3_000.0,
    /**
     * Acoustic mode: minimum normalised autocorrelation of the first 2 ms of an event at a lag of
     * 1.5–8 kHz (0 = off). A speaker click rings at the speaker's resonance; a plosive or a knock is
     * broadband noise.
     */
    val minTonality: Double = 0.5,
    /** Length of one reading interval of audio, ms. */
    val intervalMs: Long = 1_000,
    val calibration: CountCalibration = TubePresets.DEFAULT.calibration,
    val pha: PhaSettings = PhaSettings(),
) {
    init {
        require(thresholdSigma in 2.0..50.0) { "thresholdSigma $thresholdSigma outside 2..50" }
        require(fixedThreshold == null || fixedThreshold in 1e-5f..1f) { "fixedThreshold outside (0, 1]" }
        require(minThreshold in 0f..1f) { "minThreshold outside 0..1" }
        require(hysteresis in 0.1f..0.95f) { "hysteresis outside 0.1..0.95" }
        require(minWidthUs >= 0 && maxWidthUs > minWidthUs) { "width gates inconsistent" }
        require(deadTimeUs >= 0) { "negative dead time" }
        require(highPassHz > 0) { "high-pass corner must be > 0" }
        require(intervalMs in 100..10_000) { "intervalMs outside 100..10000" }
    }

    /** How counting losses are corrected: acoustic counting requires isolation and uses live time. */
    val deadTimeModel: DeadTimeModel get() = if (mode == InputMode.ACOUSTIC) DeadTimeModel.LIVE_TIME else DeadTimeModel.NON_PARALYSABLE

    /** The polarity the detector actually uses (acoustic clicks ring both ways). */
    val effectivePolarity: Polarity get() = if (mode == InputMode.ACOUSTIC) Polarity.BOTH else polarity

    companion object {
        fun defaults(mode: InputMode): AudioPulseConfig = when (mode) {
            InputMode.WIRED_PULSES -> AudioPulseConfig(
                mode = mode, polarity = Polarity.AUTO, thresholdSigma = 6.0, minThreshold = 0.003f,
                minWidthUs = 0.0, maxWidthUs = 3_000.0, deadTimeUs = 250.0, highPassHz = 10.0,
            )
            InputMode.ACOUSTIC -> AudioPulseConfig(
                // Speaker clicks ring for 1–10 ms (MightyOhm: a 10 ms, 3.125 kHz piezo beep per count),
                // so the dead time must cover a whole beep plus room echo; Geiger Bot uses ≈ 13 ms.
                mode = mode, polarity = Polarity.BOTH, thresholdSigma = 8.0, minThreshold = 0.003f,
                minWidthUs = 60.0, maxWidthUs = 60_000.0, deadTimeUs = 12_000.0, highPassHz = 1_500.0,
            )
            // Sound-card MCA preamps shape pulses to ≈ 100 µs (GS-PRO, Theremino); ImpulseQt analyses
            // a ≈ 266 µs window.
            InputMode.PULSE_HEIGHT_SPECTRUM -> AudioPulseConfig(
                mode = mode, polarity = Polarity.AUTO, thresholdSigma = 5.0, minThreshold = 0.002f,
                minWidthUs = 0.0, maxWidthUs = 1_000.0, deadTimeUs = 300.0, highPassHz = 5.0,
            )
        }
    }
}

/** Why a threshold crossing was not counted. */
enum class RejectReason {
    /** Narrower than [AudioPulseConfig.minWidthUs]. */
    TOO_SHORT,
    /** Wider than [AudioPulseConfig.maxWidthUs]: not a pulse. */
    TOO_LONG,
    /** Inside the dead time of the previous pulse. */
    DEAD_TIME,
    /** Opposite-sign lobe right after a pulse (AC-coupling undershoot, differentiated edge). */
    UNDERSHOOT,
    /** Acoustic mode: rose out of a sound that was already loud (speech, music), not out of quiet. */
    NOT_IMPULSIVE,
    /** Acoustic mode: another sound started within the dead time before or after (speech, merged beeps). */
    TOO_CLOSE,
    /** Acoustic mode: broadband burst (plosive, knock, rustle) rather than a ringing speaker click. */
    NOT_A_CLICK,
    /** Acoustic mode: arrived exactly when one of our own tick sounds was due back at the microphone. */
    OWN_TICK,
    /** Pulse-height mode: another pulse inside the analysis window or a distorted shape. */
    PILE_UP,
    /** Pulse-height mode: the pulse clipped the input. */
    CLIPPED,
}
