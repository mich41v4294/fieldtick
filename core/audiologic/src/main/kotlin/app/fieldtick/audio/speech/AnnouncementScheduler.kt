package app.fieldtick.audio.speech

import app.fieldtick.audio.SpokenReading
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.AudioConfig
import kotlin.math.abs

/**
 * Decides when to speak periodic and on-request announcements. Pure logic with an injected
 * clock (every method takes `nowMs`, a monotonic time), so it is fully unit-testable.
 *
 * **Periodic rule** (from [AudioConfig]): at most once per `announceIntervalS`, and only if the
 * key value changed by more than `announceMinChangePct` since the last thing the user heard
 * (0 % = always at the interval). The first periodic announcement comes one interval after
 * [start] (or after the first reading), since there's nothing to compare it with. The check
 * runs on every reading, so a change that happens late in an interval is spoken as soon as the
 * interval has elapsed rather than waiting a whole extra period.
 *
 * The key value is the dose rate when [AnnounceItem.DOSE_RATE] is selected, otherwise cps.
 * Relative change uses a small floor ([doseFloorMicroSvH], [cpsFloor]) so that noise around
 * near-zero values doesn't count as "changed by 50 %".
 *
 * **Never during alarms:** while an alarm phrase is pending or speaking ([alarmSpeechStarted] /
 * [alarmSpeechFinished]), and for [alarmHoldoffMs] after it, periodic announcements are
 * suppressed.
 *
 * **Rate limits:** periodic speech keeps at least [minGapMs] from *any* previous announcement;
 * on-request announcements ([requestNow]) are debounced by [requestDebounceMs] (an earbud
 * double-tap or a flaky button can't trigger two).
 *
 * Not thread-safe; call from one thread (the AudioOutputs lock).
 */
class AnnouncementScheduler(
    config: AudioConfig = AudioConfig(),
    val minGapMs: Long = 5_000,
    val requestDebounceMs: Long = 1_500,
    val alarmHoldoffMs: Long = 8_000,
    val doseFloorMicroSvH: Double = 0.02,
    val cpsFloor: Double = 2.0,
) {
    /** Current configuration; may be replaced at any time. */
    var config: AudioConfig = config

    private var referenceMs: Long? = null
    private var lastAnnouncedMs: Long? = null
    private var lastAnyMs: Long? = null
    private var lastValue: Double? = null
    private var lastRequestMs: Long? = null
    private var alarmPending = false
    private var alarmEndMs: Long? = null

    /** Starts a session: the first periodic announcement is due one interval from [nowMs]. */
    fun start(nowMs: Long) {
        referenceMs = nowMs
        lastAnnouncedMs = null
        lastAnyMs = null
        lastValue = null
        lastRequestMs = null
        alarmPending = false
        alarmEndMs = null
    }

    /**
     * Feeds a reading. @return true if a periodic announcement should be spoken now; the
     * caller then speaks it and calls [markAnnounced].
     */
    fun onReading(nowMs: Long, reading: SpokenReading): Boolean {
        val cfg = config
        if (referenceMs == null) referenceMs = nowMs
        if (!cfg.announceEnabled || cfg.announceIntervalS <= 0) return false
        if (alarmPending) return false
        alarmEndMs?.let { if (nowMs - it < alarmHoldoffMs) return false }
        lastAnyMs?.let { if (nowMs - it < minGapMs) return false }
        val since = lastAnnouncedMs ?: referenceMs!!
        if (nowMs - since < cfg.announceIntervalS * 1000L) return false
        val value = keyValue(reading, cfg) ?: return false
        val last = lastValue ?: return true
        if (cfg.announceMinChangePct <= 0) return true
        val floor = if (usesDose(reading, cfg)) doseFloorMicroSvH else cpsFloor
        val changePct = abs(value - last) / maxOf(abs(last), floor) * 100.0
        return changePct > cfg.announceMinChangePct
    }

    /**
     * An on-demand request (earbud tap, watch, button). @return true if it should be spoken
     * (false = debounced). Allowed during alarms; the speech queue orders it after the alarm.
     */
    fun requestNow(nowMs: Long): Boolean {
        lastRequestMs?.let { if (nowMs - it < requestDebounceMs) return false }
        lastRequestMs = nowMs
        return true
    }

    /** Records that [reading] was just announced (periodic or on request). */
    fun markAnnounced(nowMs: Long, reading: SpokenReading) {
        lastAnnouncedMs = nowMs
        lastAnyMs = nowMs
        keyValue(reading, config)?.let { lastValue = it }
    }

    /** Records any other speech (alerts, rock results), for the min-gap rule. */
    fun markOtherSpeech(nowMs: Long) {
        lastAnyMs = nowMs
    }

    /** An alarm phrase was queued or started; periodic speech is held until it finishes. */
    fun alarmSpeechStarted(nowMs: Long) {
        alarmPending = true
        lastAnyMs = nowMs
    }

    /** The alarm phrase finished (or was dropped); the holdoff runs from [nowMs]. */
    fun alarmSpeechFinished(nowMs: Long) {
        alarmPending = false
        alarmEndMs = nowMs
        lastAnyMs = nowMs
    }

    /** True while an alarm phrase is pending. */
    val isAlarmPending: Boolean get() = alarmPending

    private fun usesDose(r: SpokenReading, cfg: AudioConfig) =
        AnnounceItem.DOSE_RATE in cfg.announceItems && r.doseRateMicroSvH != null

    private fun keyValue(r: SpokenReading, cfg: AudioConfig): Double? =
        (if (usesDose(r, cfg)) r.doseRateMicroSvH else r.cps)?.takeIf { it.isFinite() }
}
