package app.fieldtick.engine

import app.fieldtick.alarms.AlarmKind
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.model.SoundMode
import app.fieldtick.model.Trend
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorSensorKind
import app.fieldtick.detector.DeviceAlarmSettings
import app.fieldtick.session.Target
import app.fieldtick.signal.BackgroundSource
import app.fieldtick.signal.HotspotPeak
import app.fieldtick.signal.RockPhase
import app.fieldtick.signal.RockResult
import app.fieldtick.signal.RockAssessment
import app.fieldtick.signal.RockProtocol
import app.fieldtick.signal.RockProtocolSetup
import app.fieldtick.signal.spectrum.IsotopeHint

/**
 * Everything the UI (phone screens, notification, watch relay) needs, as one immutable snapshot.
 * Published by [SurveyEngine.state]; every field has a safe "nothing yet" default.
 */
data class SurveyState(
    val phase: SurveyPhase = SurveyPhase.IDLE,
    val target: Target? = null,
    val link: LinkInfo = LinkInfo(),
    val device: DeviceInfo? = null,
    /** Latest processed reading; null before the first sample of the survey. */
    val reading: LiveReading? = null,
    val background: BackgroundInfo = BackgroundInfo(),
    val alarms: AlarmInfo = AlarmInfo(),
    /** Dose integrated by the phone since the survey started, µSv (drives the session-dose alarm). */
    val sessionDoseMicroSv: Double = 0.0,
    val recording: RecordingInfo = RecordingInfo(),
    val rock: RockInfo = RockInfo(),
    val spectrum: SpectrumInfo = SpectrumInfo(),
    val finds: FindsInfo = FindsInfo(),
    val audio: AudioInfo = AudioInfo(),
    val watch: WatchInfo = WatchInfo(),
    /** Output paths that silently stopped working (audio, watch): see [HealthInfo]. */
    val health: HealthInfo = HealthInfo(),
    val gps: GpsInfo = GpsInfo(),
    /** Peak locator and pinpoint mode (docs/design/PEAK_LOCATOR.md). */
    val peak: PeakInfo = PeakInfo(),
    /** Chart history: 1 s buckets, last 30 min, oldest first. */
    val history: List<HistoryPoint> = emptyList(),
    /** Diagnostics log (most recent last). */
    val log: List<String> = emptyList(),
    /**
     * The detector is judged off and the survey ended on purpose (no link alarm, no reconnect): the user
     * turned it off from the app, or a simulated detector's session was stopped (stopping the session drops
     * the simulator — nothing is left on). Stays set until the next survey starts, so the UI can show the
     * "Detector turned off" notice with its Connect action.
     */
    val detectorPoweredOff: Boolean = false,
) {
    val isRunning: Boolean get() = phase == SurveyPhase.RUNNING
}

enum class SurveyPhase { IDLE, RUNNING }

/**
 * The peak locator's output. [estimate] is the estimated position of the last hotspot's maximum (always an estimate; the
 * UI says so); it expires after [PEAK_ESTIMATE_TTL_MS] or when it is marked as a find. [pinpoint] is non-null while
 * the pinpoint mode runs.
 */
data class PeakInfo(
    /** The feature is switched on (`AlarmConfig.peakLocatorEnabled`); everything below is empty when off. */
    val enabled: Boolean = true,
    /** The master switch (`AlarmConfig.peakLocatorAvailable`); when false the Live UI hides the feature and [enabled] is false. */
    val available: Boolean = true,
    val estimate: app.fieldtick.signal.peak.PeakEstimate? = null,
    /** Wall time of [estimate]. */
    val estimatedAtWallMs: Long = 0,
    /** Why the last on-demand request found nothing. */
    val unavailable: app.fieldtick.signal.peak.PeakUnavailable? = null,
    /** The pinpoint mode runs ([pinpoint] is null until its first reading). */
    val pinpointActive: Boolean = false,
    val pinpoint: app.fieldtick.signal.peak.PinpointState? = null,
    /** The audio plays the pinpoint pitch while the pinpoint mode runs. */
    val pinpointAudio: Boolean = true,
    /** The find that was marked at the estimate, if any (the estimate is then dropped). */
    val markedFindId: Long? = null,
    /** Direction the user has been walking, degrees from north (null = standing or unknown). */
    val travelHeadingDeg: Double? = null,
) {
    companion object {
        const val PEAK_ESTIMATE_TTL_MS = 10 * 60_000L
    }
}

/**
 * Problems with the channels the user relies on while the phone is in the pocket. Each is reported once per
 * episode (watch buzz or earbud speech) and listed in the ongoing notification while it lasts.
 */
data class HealthInfo(
    val audio: AudioProblem? = null,
    val watch: WatchProblem? = null,
)

enum class AudioProblem {
    /** Started in the background (Android forbids starting audio there): waiting for "Enable audio". */
    BLOCKED_IN_BACKGROUND,
    /** Audio was started but its output isn't running (render thread died, track can't be created). */
    OUTPUT_DEAD,
    /** The text-to-speech engine failed: spoken alarms can't be heard. */
    SPEECH_FAILED,
}

enum class WatchProblem {
    /** An expected watch received nothing for a while. */
    NOT_CONNECTED,
    /** The watch receives, but its independent "phone silent" guard didn't arm. */
    GUARD_NOT_ARMED,
}

data class LinkInfo(
    val state: LinkState = LinkState.DISCONNECTED,
    val reconnects: Int = 0,
    /** Connection attempts since the last success (0 when connected). */
    val attempt: Int = 0,
    /** Next/current attempt uses the background (autoConnect) connect. */
    val autoConnect: Boolean = false,
    val bluetoothOn: Boolean = true,
    val lastError: String? = null,
    /** A problem retrying can't fix (e.g. the phone can't negotiate the MTU the detector needs). */
    val problem: app.fieldtick.session.LinkProblem? = null,
    /** The BLE detector is paired in Android's Bluetooth settings although it uses no pairing (link drops every 30 s). */
    val unneededPairing: Boolean = false,
    /** Time since the last sample, ms (null before the survey started). */
    val dataAgeMs: Long? = null,
    /**
     * The latest reading is older than the no-data warning (by its own sample time, independent of the
     * link watchdog): it must not be presented as a live value.
     */
    val readingStale: Boolean = false,
    /** Active transport family (BLE / USB / SPP / LAN / Audio / SIM). */
    val transport: app.fieldtick.model.TransportKind? = null,
)

data class DeviceInfo(
    /** Vendor serial (display, export). */
    val serial: String,
    val model: String,
    /** Application firmware version, e.g. "4.15". */
    val firmware: String,
    /** Application firmware build as reported ("" = unknown). */
    val firmwareBuild: String,
    /** Cs-137 sensitivity used for statistics, cps per µSv/h. */
    val cpsPerMicroSvH: Double,
    /** Driver of the connected detector ("radiacode", "scinticore" …): persistence and wording only, never feature gates. */
    val driverId: String = DEFAULT_DRIVER,
    /** Vendor name for display. */
    val vendor: String = "",
    /** Sensor physics of this unit (the driver's per-model answer); reported in integration payloads. */
    val sensorKind: DetectorSensorKind = DetectorSensorKind.UNKNOWN,
    /** Key of per-device data (backgrounds, background spectra): the bare serial for RadiaCode, "driver:serial" otherwise. */
    val storageKey: String = serial,
    /** What the detector can do; gate every control on this. Null = not known (treated as "nothing"). */
    val capabilities: Capabilities? = null,
    /** The detector has no dose rate: µSv/h is cps / sensitivity (shown as an estimate). */
    val doseRateDerived: Boolean = false,
    /** A built-in simulator, never mixed with real data. */
    val simulated: Boolean = false,
    val bootloader: String? = null,
    val batteryPct: Int? = null,
    val charging: Boolean? = null,
    val temperatureC: Double? = null,
    /** The detector's own dose counter since its last reset, µSv. */
    val deviceDoseMicroSv: Double? = null,
    /** Where the DATA_BUF record layouts came from ("device", "bundled-4.15" …). */
    val configSource: String? = null,
    val recordCounts: Map<String, Int> = emptyMap(),
    val incompleteBuffers: Int = 0,
    /** The detector's own alarm and sound settings as last read and written (diagnostics). */
    val alarmRegisters: DeviceAlarmState? = null,
) {
    /** True when the connected detector offers [c]. */
    fun has(c: Capability): Boolean = capabilities?.contains(c) == true
}

/** The detector's own alarm/sound configuration as last read or written. */
data class DeviceAlarmState(
    /** Null = not read (or the read failed). */
    val settings: DeviceAlarmSettings? = null,
    /** True when the backup-alarm configuration was written (or already matched) this connection. */
    val backupAlarmsWritten: Boolean = false,
    val error: String? = null,
) {
    val doseRateLevel1MicroSvH: Double? get() = settings?.doseRateLevelsMicroSvH?.getOrNull(0)
    val doseRateLevel2MicroSvH: Double? get() = settings?.doseRateLevelsMicroSvH?.getOrNull(1)
}

data class LiveReading(
    val elapsedMs: Long,
    val wallMs: Long,
    val cps: Double,
    val cpsErrPct: Double,
    /** 1σ of [cps], cps. */
    val cpsSigma: Double,
    val doseRateMicroSvH: Double,
    val smoothedCps: Double,
    val smoothedDoseRateMicroSvH: Double,
    /** cps / background (null while the background is unknown). */
    val ratio: Double?,
    val smoothedRatio: Double?,
    /** Significance above background, σ (null while the background is unknown). */
    val sigma: Double?,
    val trend: Trend,
    /** Variometer intensity 0..1. */
    val intensity: Float,
    val hotspotActive: Boolean,
    val hotspotPeak: HotspotPeak?,
    /** Relative 1σ error of [doseRateMicroSvH] (device's own, else Poisson), % (NaN = unknown). */
    val doseRateErrPct: Double = Double.NaN,
    /** Errors of the smoothed values, matched to the smoothing window (see `SignalSnapshot.smoothedCpsErrPct`), %. */
    val smoothedCpsErrPct: Double = Double.NaN,
    val smoothedDoseRateErrPct: Double = Double.NaN,
)

data class BackgroundInfo(
    val source: BackgroundSource = BackgroundSource.UNKNOWN,
    val cps: Double? = null,
    val doseRateMicroSvH: Double? = null,
    /** Wall time of the captured background in force (null = automatic/unknown). */
    val capturedAtWallMs: Long? = null,
    /** Running "set background" capture, 0..1; null when none. */
    val captureProgress: Float? = null,
    /** Mean of the running capture so far. */
    val captureMeanCps: Double? = null,
    /** The captured background in force was taken over unsteady readings (e.g. a hotspot in the window). */
    val unsteady: Boolean = false,
) {
    val known: Boolean get() = source != BackgroundSource.UNKNOWN && (cps ?: 0.0) > 0.0
}

data class AlarmItem(
    val kind: AlarmKind,
    val level: AlarmLevel,
    /** Compact display text ("Dose rate 1.2 µSv/h ≥ 1"). */
    val text: String,
    val acknowledged: Boolean,
    val sinceElapsedMs: Long,
)

data class AlarmInfo(
    val level: AlarmLevel = AlarmLevel.NONE,
    /** Most urgent first. */
    val active: List<AlarmItem> = emptyList(),
) {
    val top: AlarmItem? get() = active.firstOrNull()

    fun of(kind: AlarmKind): AlarmItem? = active.firstOrNull { it.kind == kind }
}

data class RecordingInfo(
    val active: Boolean = false,
    val sessionId: Long? = null,
    val startedAtWallMs: Long? = null,
    val samples: Int = 0,
    val sessionDoseMicroSv: Double = 0.0,
    val distanceM: Double = 0.0,
    val maxDoseRateMicroSvH: Double = 0.0,
    val maxCps: Double = 0.0,
    /** Writes that failed and are being retried (storage trouble). */
    val flushFailures: Int = 0,
) {
    /**
     * The session new data belongs to: [sessionId] only while recording. After "stop recording" the finished
     * session's id (and stats) stay for display, but finds, spectra and the live map track must not attach to it.
     */
    val activeSessionId: Long? get() = sessionId.takeIf { active }
}

data class RockInfo(
    val running: Boolean = false,
    val phase: RockPhase? = null,
    /** 0..1 while running; -1 when idle. */
    val progress: Float = -1f,
    val elapsedMs: Long = 0,
    /** Running estimate, or the final result once settled. */
    val result: RockResult? = null,
    /** The last saved measurement (database id, linked find id). */
    val savedRockId: Long? = null,
    val savedFindId: Long? = null,
    val savedSpectrumId: Long? = null,
    /** [savedFindId] was created by the engine for this measurement (not a find the user had marked before). */
    val savedFindCreated: Boolean = false,
    val error: String? = null,
    /** Standard-protocol setup when this is a standard measurement ([RockProtocol]); null = quick measurement. */
    val protocol: RockProtocolSetup? = null,
    /** Compliance of the finished standard measurement (updated once its spectrum is saved). */
    val assessment: RockAssessment? = null,
    /** Indicative K/U/Th hint of the rock-only spectrum (standard measurements on spectrum-capable detectors). */
    val hint: IsotopeHint? = null,
    /** The rock spectrum is still being read/saved after the result. */
    val spectrumPending: Boolean = false,
)

data class SpectrumInfo(
    val latest: Spectrum? = null,
    val accumulated: Boolean = false,
    val readAtWallMs: Long? = null,
    /** Indicative K/U/Th/Cs hint for [latest] (background-subtracted when a background spectrum exists). */
    val hint: IsotopeHint? = null,
    val backgroundSubtracted: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
)

data class FindSummary(
    val id: Long,
    val wallMs: Long,
    val lat: Double?,
    val lon: Double?,
    val peakDoseRateMicroSvH: Double,
    val peakCps: Double,
    val ratio: Double?,
    val note: String,
    /** Private finds must be skipped by integrations that do not explicitly opt in; the engine supplies the persisted flag. */
    val isPrivate: Boolean = false,
)

data class FindsInfo(
    /** Finds marked during this survey. */
    val count: Int = 0,
    val last: FindSummary? = null,
)

data class AudioInfo(
    val muted: Boolean = false,
    val mode: SoundMode = SoundMode.MIXED,
    /** The tick/tone engine is running (survey active and audio allowed). */
    val running: Boolean = false,
    /** The survey was started without a visible activity (auto-reconnect, CDM, restart): audio waits for a tap. */
    val backgroundAudioBlocked: Boolean = false,
    val outputRoute: String = "NONE",
    val headsetConnected: Boolean = false,
    /** Ticks paused because the headset went away (no chatter from the pocket). */
    val ticksSuspended: Boolean = false,
    val ttsReady: Boolean = false,
    val ttsFailed: Boolean = false,
    /** Language the announcements are actually spoken in (BCP-47-ish, e.g. "en"). */
    val speechLanguage: String = "en",
    /** The requested language had no voice; speaking the fallback. */
    val speechLanguageFallback: Boolean = false,
    val headsetButtonsActive: Boolean = false,
    /** Another app plays media: earbud taps go there, not to us. */
    val otherMediaPlaying: Boolean = false,
)

data class WatchInfo(
    val nodes: List<String> = emptyList(),
    /** A frame was delivered recently (≤ 5 s). */
    val reachable: Boolean = false,
    val lastDeliveredWallMs: Long? = null,
    val framesSent: Int = 0,
    val lastPingMs: Long? = null,
    val lastError: String? = null,
)

enum class GpsStatus { OFF, NO_PERMISSION, LOCATION_DISABLED, WAITING_FOR_FIX, OK }

data class GpsInfo(
    val status: GpsStatus = GpsStatus.OFF,
    val accuracyM: Float? = null,
    val satellitesUsed: Int? = null,
    val lastFix: GeoFix? = null,
    /** The foreground service holds the location type (tracking survives screen-off). */
    val backgroundCapable: Boolean = false,
    /**
     * Track points and finds currently take the detector's own GPS fix (the phone has none, a stale one or a
     * worse one); [detectorFix] is that fix.
     */
    val fromDetector: Boolean = false,
    val detectorFix: GeoFix? = null,
)

/** One chart bucket (1 s). */
data class HistoryPoint(
    val elapsedMs: Long,
    val wallMs: Long,
    /** Mean cps in the bucket, and its 1σ. */
    val cps: Double,
    val cpsSigma: Double,
    val maxCps: Double,
    val doseRateMicroSvH: Double,
    val ratio: Double?,
    val sigma: Double?,
    val alarm: AlarmLevel,
)
