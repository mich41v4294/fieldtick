package app.fieldtick.live

import androidx.compose.runtime.Immutable
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.LinkState
import app.fieldtick.model.SoundMode
import app.fieldtick.model.TransportKind
import app.fieldtick.model.Trend

/**
 * Everything the Live (home) screen renders. Pure data, produced by the integration layer
 * (ViewModel) from the session, signal processor, alarm engine, audio, GPS and watch bridge.
 *
 * All dose rates are µSv/h and all count rates are counts per second; the screen converts to
 * the user's [DisplayConfig.doseRateUnit] itself. Times are epoch millis ([nowWallMs] is the
 * clock the chart and "ago" texts are measured against, so screenshots stay deterministic).
 */
@Immutable
data class LiveUiState(
    val nowWallMs: Long,
    val link: LinkUiState = LinkUiState(),
    /** Latest reading; null until the first sample arrives after connecting. */
    val reading: ReadingUiState? = null,
    /** Overall severity: drives colours and the hero shape. */
    val level: AlarmLevel = AlarmLevel.NONE,
    val alarms: AlarmsUiState = AlarmsUiState(),
    val background: BackgroundUiState = BackgroundUiState(),
    val detector: DetectorUiState = DetectorUiState(),
    val sessionDoseMicroSv: Double? = null,
    val recording: RecordingUiState = RecordingUiState(),
    /** True while the foreground survey is running, including reconnecting/disconnected periods. */
    val surveying: Boolean = false,
    /** Non-null while a rock measurement runs or its result waits for Save/Discard (shows the sheet). */
    val rock: RockUiState? = null,
    val audio: AudioUiState = AudioUiState(),
    val gps: GpsUiState = GpsUiState(),
    val watch: WatchLinkUi = WatchLinkUi.NOT_CONNECTED,
    /** Shown when data stopped while a detector was in use (link lost / no data). */
    val findDetector: FindDetectorUiState? = null,
    val chart: ChartUiState = ChartUiState(),
    val display: DisplayConfig = DisplayConfig(),
    /**
     * True when the system animator scale is 0 (or the user asked for reduced motion): no
     * breathing, rotation or pulsing. The integration layer reads
     * `Settings.Global.ANIMATOR_DURATION_SCALE`; see [systemReducedMotion].
     */
    val reduceMotion: Boolean = false,
    /**
     * A reading older than this (vs [nowWallMs]) is shown as NO DATA even if the link still
     * claims CONNECTED. Keep [nowWallMs] ticking (≈1 Hz) while the screen is visible.
     */
    val staleAfterMs: Long = LiveVisuals.DEFAULT_STALE_MS,
    /**
     * Alarm notifications can't be shown (notification permission denied, app notifications off or the alarm
     * channel blocked): a persistent warning with a "Fix" button ([LiveActions.onFixAlarmNotifications]).
     */
    val alarmNotificationsBlocked: Boolean = false,
    /** Peak locator and pinpoint mode (docs/design/PEAK_LOCATOR.md). */
    val peak: PeakUiState = PeakUiState(),
)

@Immutable
data class LinkUiState(
    val state: LinkState = LinkState.DISCONNECTED,
    /** e.g. "RC-110 · RC-110-001234". Null while nothing is selected. */
    val deviceName: String? = null,
    /** Shorter label for a narrow status row, e.g. "RC-110 …234" ([LiveFormat.shortDeviceName]); null = none. */
    val deviceShortName: String? = null,
    val simulator: Boolean = false,
    /** 1-based attempt counter while [LinkState.RECONNECTING]. */
    val reconnectAttempt: Int = 0,
    /** Seconds until the next attempt, if the session knows it. */
    val nextRetryInS: Int? = null,
    /** Wall time of the last good sample (for "NO DATA · 23 s"). */
    val lastDataWallMs: Long? = null,
    /** Active transport family shown as a compact badge (BLE / USB / SPP / LAN / Audio). */
    val transport: TransportKind? = null,
)

@Immutable
data class ReadingUiState(
    val wallMs: Long,
    val cps: Double,
    /** Relative 1σ error of [cps], percent. */
    val cpsErrPct: Double,
    val doseRateMicroSvH: Double,
    val doseRateErrPct: Double,
    /** Current rate as a multiple of the captured background; null without background. */
    val ratio: Double? = null,
    /** Significance above background in σ; null without background. */
    val sigma: Double? = null,
    val trend: Trend = Trend.STEADY,
    /**
     * Optional continuous 0..1 "how interesting" value for the hero shape morph. When null the
     * screen derives it from [LiveUiState.level].
     */
    val intensity: Float? = null,
    /** The significance detector currently reports a hotspot. */
    val hotspot: Boolean = false,
    /** The detector has no dose rate: [doseRateMicroSvH] is estimated from cps / sensitivity ("≈" marker). */
    val doseRateEstimated: Boolean = false,
)

@Immutable
data class AlarmsUiState(
    /** Active alarms, most urgent first. */
    val active: List<AlarmUi> = emptyList(),
    /** The user acknowledged the current alarm set (sound silenced); the banner stays but shrinks. */
    val acknowledged: Boolean = false,
)

@Immutable
data class AlarmUi(
    val id: String,
    val level: AlarmLevel,
    /** Short headline, e.g. "Dose rate above 10 µSv/h". */
    val title: String,
    /** Optional detail, e.g. "Move away. Peak 12.4 µSv/h". */
    val detail: String? = null,
    val sinceWallMs: Long? = null,
)

enum class BackgroundPhase { NOT_SET, CAPTURING, SET }

@Immutable
data class BackgroundUiState(
    val phase: BackgroundPhase = BackgroundPhase.NOT_SET,
    /** Captured background (phase SET) or the running average (phase CAPTURING). */
    val cps: Double? = null,
    val doseRateMicroSvH: Double? = null,
    /** 0..1 while capturing. */
    val progress: Float = 0f,
    val captureDurationS: Int = 60,
    /** When the current background was captured (phase SET). */
    val capturedWallMs: Long? = null,
    /** Phase SET: the capture's readings varied more than counting noise; offer a re-capture. */
    val unsteady: Boolean = false,
)

@Immutable
data class DetectorUiState(
    /** 0..100, null if unknown. */
    val batteryPct: Int? = null,
    val charging: Boolean = false,
    val temperatureC: Double? = null,
    /** Detector battery at or below the warning threshold. */
    val batteryLow: Boolean = false,
)

@Immutable
data class RecordingUiState(
    val active: Boolean = false,
    val durationMs: Long = 0,
    val distanceM: Double = 0.0,
    val findsCount: Int = 0,
)

enum class RockPhase {
    /** Counting; the uncertainty has not reached the target yet. */
    MEASURING,
    /** Target precision reached; counting continues and keeps improving until Stop. */
    SETTLED,
    /** Stopped: the result is final and waits for Save as find / Discard. */
    RESULT,
}

@Immutable
data class RockUiState(
    val phase: RockPhase,
    val elapsedMs: Long,
    /** 0..1 progress toward the target precision. */
    val progress: Float,
    /** Net count rate (gross − background), cps, and its 1σ. */
    val netCps: Double,
    val netCpsSigma: Double,
    val ratio: Double? = null,
    val doseRateMicroSvH: Double? = null,
    /** Target relative 1σ uncertainty, percent. */
    val targetRelErrPct: Double = 5.0,
    /** e.g. "2nd most active of 14 finds" once the result is ranked. */
    val rankText: String? = null,
)

enum class AudioRoute { NONE, PHONE_SPEAKER, BLUETOOTH, WIRED }

@Immutable
data class AudioUiState(
    val muted: Boolean = false,
    val soundMode: SoundMode = SoundMode.MIXED,
    val route: AudioRoute = AudioRoute.NONE,
    /** e.g. "Bluetooth earbuds". */
    val routeName: String? = null,
    val announcing: Boolean = false,
    /** The quick sound profiles the picker lists (visible ones, in the user's order), and the active one's id. */
    val profiles: List<app.fieldtick.model.SoundProfile> = app.fieldtick.model.SoundProfiles.defaults(),
    val profileId: String = app.fieldtick.model.SoundProfileIds.TICKS_VOICE,
)

enum class GpsStatus { OFF, SEARCHING, FIX }

@Immutable
data class GpsUiState(
    val status: GpsStatus = GpsStatus.OFF,
    val accuracyM: Float? = null,
    /** Track points and finds use the detector's own GPS (the phone has no fix or a worse one). */
    val fromDetector: Boolean = false,
)

/** [NONE]: no watch paired at all (neutral, not a problem). */
enum class WatchLinkUi { NOT_CONNECTED, CONNECTED, PROBLEM, NONE }

@Immutable
data class FindDetectorUiState(
    val lastDataWallMs: Long,
    val lastLat: Double? = null,
    val lastLon: Double? = null,
    val lastAccuracyM: Float? = null,
    /** Straight-line distance from the current position to the last-known one. */
    val distanceM: Double? = null,
    /** The locator beep can be sent right now (BLE link still up). */
    val locatorAvailable: Boolean = false,
)

enum class ChartRange(val windowMs: Long?) {
    MIN_1(60_000),
    MIN_5(5 * 60_000),
    MIN_30(30 * 60_000),
    /** Everything in [ChartUiState.history]. */
    SESSION(null),
}

@Immutable
data class ChartUiState(
    /** Oldest first. The screen downsamples; feeding 3600+ points is fine. */
    val history: List<HistoryPoint> = emptyList(),
    val range: ChartRange = ChartRange.MIN_5,
    val logScale: Boolean = false,
    /** Absolute dose-rate alarm ladder, µSv/h, drawn as threshold lines. */
    val doseRateThresholds: List<Threshold> = emptyList(),
    /** Relative alarms (× background), drawn when a background is set. */
    val ratioThresholds: List<Threshold> = emptyList(),
)

@Immutable
data class Threshold(val value: Double, val level: AlarmLevel)

@Immutable
data class HistoryPoint(
    val wallMs: Long,
    val cps: Double,
    val cpsErrPct: Double,
    val doseRateMicroSvH: Double,
    val doseRateErrPct: Double,
)

enum class PeakSideUi { AHEAD, RIGHT, BEHIND, LEFT }

enum class PinpointTrendUi { HOTTER, COLDER, STEADY }

/** Why an on-demand peak estimate found nothing. */
enum class PeakUnavailableUi { TOO_LITTLE_DATA, POOR_GPS, STATIONARY, NO_PEAK, TOO_UNCERTAIN }

/** Where the estimated peak is, seen from the user right now. */
@Immutable
data class PeakEstimateUi(
    val distanceM: Double,
    /** Relative to the heading (compass, else the direction of travel); null when no heading is known. */
    val side: PeakSideUi?,
    /** Confidence radius, m. */
    val radiusM: Double,
    /** The user stands inside the confidence circle: pinpoint rather than walk. */
    val inside: Boolean,
    /** Time since the estimate was made, ms. */
    val ageMs: Long = 0,
)

@Immutable
data class PinpointUi(
    /** The share of the episode peak, whole percent. */
    val percent: Int = 0,
    val holdPercent: Int = 0,
    /** Bar fill 0..1. */
    val barFill: Float = 0f,
    val trend: PinpointTrendUi = PinpointTrendUi.STEADY,
    val atPeak: Boolean = false,
    /** Highest dose rate since the hold was reset, µSv/h; null when the detector has none. */
    val holdDoseRateMicroSvH: Double? = null,
    val holdCps: Double = 0.0,
    /** The pitch of the sound follows the reading. */
    val audio: Boolean = true,
    /** No reading has arrived since the mode started. */
    val waiting: Boolean = true,
)

@Immutable
data class PeakUiState(
    /** The peak locator is switched on (Settings and the chip in the status row). */
    val enabled: Boolean = true,
    /** The master switch in Settings: when false the chip, card and pinpoint are not offered at all. */
    val available: Boolean = true,
    val estimate: PeakEstimateUi? = null,
    val unavailable: PeakUnavailableUi? = null,
    /** Non-null while the pinpoint mode runs. */
    val pinpoint: PinpointUi? = null,
)
