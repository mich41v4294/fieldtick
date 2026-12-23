package app.fieldtick.audio

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.Trend

/**
 * One live reading as the audio layer needs it. Built by the app from its signal pipeline
 * (`:core:signal`), so this module doesn't depend on it.
 *
 * @property elapsedMs monotonic time of the reading (SystemClock.elapsedRealtime).
 * @property cps current count rate, counts per second.
 * @property countsInInterval raw counts during the last [intervalMs], if the detector reported
 *   them. Enables exact-count ticks; null falls back to a Poisson process at [cps].
 * @property intervalMs length of the interval that [countsInInterval] covers (≈ poll period).
 * @property intensity anomaly intensity 0..1 (see [app.fieldtick.audio.synth.IntensityMap]).
 * @property doseRateMicroSvH dose rate, µSv/h.
 * @property backgroundRatio dose rate (or cps) divided by the captured background, if known.
 * @property trend short-term trend, if known.
 * @property sessionDoseMicroSv dose accumulated this session, µSv, if known.
 */
data class AudioReading(
    val elapsedMs: Long,
    val cps: Double,
    val countsInInterval: Long? = null,
    val intervalMs: Long = 500,
    val intensity: Double = 0.0,
    val doseRateMicroSvH: Double? = null,
    val backgroundRatio: Double? = null,
    val trend: Trend? = null,
    val sessionDoseMicroSv: Double? = null,
)

/** What an alert is about. The app maps its alarm engine's rules onto these. */
enum class AlertKind {
    /** Absolute dose-rate ladder (level = NOTICE/WARNING/DANGER). */
    DOSE_RATE,
    /** × background: NOTICE = "interesting", WARNING or higher = "hot". */
    RELATIVE,
    /** Significance hotspot (σ above background). */
    HOTSPOT,
    /** Fast rise of the rate. */
    RATE_OF_RISE,
    /** Session accumulated dose threshold reached. */
    SESSION_DOSE,
    /** Data watchdog warning (no data for a few seconds). */
    NO_DATA,
    /** Data watchdog alarm / link down. */
    CONNECTION_LOST,
    /** Link back after a loss. */
    CONNECTION_RESTORED,
    DETECTOR_BATTERY,
    PHONE_BATTERY,
    DETECTOR_TEMPERATURE,
    /** An alarm raised by the detector itself (mirrored). */
    DEVICE_ALARM,
    /** The watch stopped receiving (it can't vibrate alarms). Spoken once per episode. */
    WATCH_LOST,
    /** The watch receives, but its independent "phone silent" guard isn't armed. */
    WATCH_GUARD_OFF,
    /** The watch link is back after [WATCH_LOST] / [WATCH_GUARD_OFF]. */
    WATCH_RESTORED,
    /** All alarm conditions cleared. */
    BACK_TO_NORMAL,
}

/**
 * An alert to be signalled acoustically (earcon + speech).
 *
 * @property level severity; drives the earcon and whether speech flushes the queue.
 * @property doseRateMicroSvH value to speak, where relevant (DOSE_RATE, RATE_OF_RISE, BACK_TO_NORMAL).
 * @property backgroundRatio value for RELATIVE / HOTSPOT.
 * @property sigma value for HOTSPOT.
 * @property percent battery percentage for *_BATTERY.
 * @property doseMicroSv accumulated dose for SESSION_DOSE.
 */
data class AudioAlert(
    val kind: AlertKind,
    val level: AlarmLevel,
    val doseRateMicroSvH: Double? = null,
    val backgroundRatio: Double? = null,
    val sigma: Double? = null,
    val percent: Int? = null,
    val doseMicroSv: Double? = null,
)

/** A spoken reading: the subset of [AudioReading] that announcements use. */
data class SpokenReading(
    val doseRateMicroSvH: Double? = null,
    val cps: Double? = null,
    val backgroundRatio: Double? = null,
    val trend: Trend? = null,
    val sessionDoseMicroSv: Double? = null,
)

/** Converts a live reading to the spoken subset. */
fun AudioReading.toSpoken() = SpokenReading(doseRateMicroSvH, cps, backgroundRatio, trend, sessionDoseMicroSv)
