package app.fieldtick.engine

import app.fieldtick.alarms.ActiveAlarm
import app.fieldtick.alarms.AlarmEventType
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.alarms.EnglishAlarmFormatter
import app.fieldtick.audio.AudioAlert
import app.fieldtick.audio.AudioReading
import app.fieldtick.audio.WatchCoverage
import app.fieldtick.audio.media.HeadsetGesture
import app.fieldtick.audio.speech.RockPrompt
import app.fieldtick.data.SessionStats
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.RockMeasurement
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.settings.DeviceBackground
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.GeoFix
import app.fieldtick.model.Sample
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchAction
import app.fieldtick.wearbridge.WatchAudioStatus
import app.fieldtick.wearbridge.WatchSettingsMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/*
 * The engine's outputs and inputs, as small interfaces so [SurveyEngine] is testable without
 * Android audio, Play services, Room or the location stack. Production implementations live in
 * `app.fieldtick.engine.android`.
 */

/** Everything audible (ticks, tones, earcons, speech, earbud buttons). Production: `core:audio` AudioOutputs. */
interface AudioPort {
    val status: StateFlow<AudioStatus>

    /** Earbud gestures (SINGLE already announces inside the audio layer when enabled). Main thread. */
    var onHeadsetGesture: ((HeadsetGesture) -> Unit)?

    /** Starts ticks/earbud buttons/periodic speech. Only from a user-visible start (Android 17 background-audio rules). */
    fun start()
    fun stop()
    fun applyConfig(config: AudioConfig, unit: DoseRateUnit)
    fun onReading(r: AudioReading)
    fun onAlert(a: AudioAlert)
    fun announceNow(): Boolean
    fun setMuted(muted: Boolean)
    val isMuted: Boolean
    fun onFindMarked(number: Int?)
    fun onRockProgress(elapsedS: Int, relErrPct: Double?)
    fun onRockSettled(doseRateMicroSvH: Double, backgroundRatio: Double?, relErrPct: Double?)

    /** What the watch speaker currently covers; the phone defers those when it plays on its own speaker. */
    fun setWatchCoverage(coverage: WatchCoverage) {}
    /** Speaks a step prompt of the standard rock measurement. */
    fun onRockPrompt(prompt: RockPrompt) {}
    /** Speaks sweep-helper / navigate-to guidance (see `GuidancePhrases`); dropped when speech is not available. */
    fun speakGuidance(speech: app.fieldtick.audio.speech.GuidanceSpeech) {}
}

/** Observable audio facts (see [AudioInfo]). */
data class AudioStatus(
    val running: Boolean = false,
    val muted: Boolean = false,
    val outputRoute: String = "NONE",
    val headsetConnected: Boolean = false,
    val ticksSuspended: Boolean = false,
    val ttsReady: Boolean = false,
    val ttsFailed: Boolean = false,
    val speechLanguage: String = "en",
    val speechLanguageFallback: Boolean = false,
    val headsetButtonsActive: Boolean = false,
    val otherMediaPlaying: Boolean = false,
)

/** Phone ↔ watch over the Wear Data Layer. Production: [app.fieldtick.wear.WearBridge]. */
interface WatchPort {
    val status: StateFlow<WatchInfo>

    /** Watch → phone actions; may be invoked on any thread. */
    var onAction: ((WatchAction) -> Unit)?

    /** True if a message reached the watch within the last [withinMs] (by the engine clock's elapsed time). */
    fun deliveredRecently(withinMs: Long): Boolean

    /**
     * True when a node actually advertises the watch app's capability. A plain Data Layer node can accept a
     * message even when FieldTick is not installed, so delivery alone must not suppress phone alarms.
     * The default keeps simple/test ports source-compatible; production resolves the capability directly.
     */
    suspend fun watchAppPresent(): Boolean = deliveredRecently(5_000)

    suspend fun sendLive(frame: LiveFrame): Boolean
    suspend fun sendAlarm(alarm: AlarmMessage): Boolean

    suspend fun ping(): Long?

    /** Session start: open the watch app if its guard didn't arm by itself (see WearBridge). True = guard runs. */
    suspend fun openWatchApp(): Boolean = false

    /**
     * A watch running FieldTick has been seen (now or in an earlier session; persisted). Only then does a missing
     * watch count as a problem worth announcing ([SurveyState.health]).
     */
    val watchExpected: Boolean get() = false

    /** The watch guard's last reported state: true = running, false = not running, null = never reported. */
    fun guardArmed(): Boolean? = null

    /**
     * Settings "test alarm": the watch plays the haptic pattern of [alarm]'s level and shows a short-lived
     * notification, without touching its alarm state machine ([app.fieldtick.wearbridge.WearPaths.ALARM_TEST]).
     * True when a watch received it.
     */
    suspend fun sendTestAlarm(alarm: AlarmMessage): Boolean = false

    /** Settings for the watch's own speaker ([app.fieldtick.wearbridge.WearPaths.WATCH_SETTINGS]). True when delivered. */
    suspend fun sendWatchSettings(settings: WatchSettingsMessage): Boolean = false

    /** The peak locator's pinpoint state for the watch ([app.fieldtick.wearbridge.WearPaths.PINPOINT]). True when delivered. */
    suspend fun sendPinpoint(message: app.fieldtick.wearbridge.PinpointMessage): Boolean = false

    /** The watch speaker's state as last reported by the watch (null = unknown / older watch build). */
    val watchAudio: StateFlow<WatchAudioStatus?> get() = NO_WATCH_AUDIO
}

private val NO_WATCH_AUDIO: StateFlow<WatchAudioStatus?> = MutableStateFlow(null)

/** High-importance alarm notification (also the redundant path to the watch via notification bridging). */
interface AlarmNotifier {
    /**
     * Posts or updates the alarm notification.
     * @param alert make sound/vibration (false = silent update).
     * @param localOnly don't bridge to the watch (the Data Layer already delivered the alarm).
     */
    fun show(level: AlarmLevel, title: String, text: String, alert: Boolean, localOnly: Boolean)
    fun cancel()
}

/** Persistence used by the engine. Production: `core:data` FieldTickData. */
interface SurveyStore {
    val settings: Flow<AppSettings>
    /** Per-device background, keyed by the detector's storage key (the bare serial for RadiaCode). */
    suspend fun loadBackground(serial: String): DeviceBackground?
    suspend fun saveBackground(serial: String, background: DeviceBackground)
    suspend fun clearBackground(serial: String)
    suspend fun startRecording(
        serial: String,
        model: String,
        firmware: String,
        isPrivate: Boolean,
        backgroundCps: Double?,
        backgroundMicroSvH: Double?,
        backgroundCapturedAt: Long?,
        /** Continue this detector's interrupted session if its recording was cut off at most this long ago (0 = always new). */
        resumeWithinMs: Long,
        deviceDriver: String = DEFAULT_DRIVER,
        /** Storage key of the detector (blank = [serial]); also what an interrupted session is matched by. */
        deviceKey: String = "",
        firmwareBuild: String? = null,
    ): RecorderPort
    /**
     * True while this phone takes part in a group outing: new finds then start at the Group level instead of the
     * "new finds are private" default (a group outing shares finds automatically, except private ones).
     */
    suspend fun inGroupOuting(): Boolean = false
    suspend fun createFind(find: Find): Long
    suspend fun getFind(id: Long): Find? = null
    suspend fun deleteFind(id: Long): Boolean = false
    suspend fun saveRock(rock: RockMeasurement): Long
    /** Updates a saved rock measurement (protocol metadata once its spectrum is stored). */
    suspend fun updateRock(rock: RockMeasurement) {}
    suspend fun saveSpectrum(spectrum: SpectrumSnapshot): Long
    /** Stores one slice of the spectrum along the walk; false when the session is full (see `SessionSpectrumRow.MAX_ROWS_PER_SESSION`). Default: not stored. */
    suspend fun saveSessionSpectrum(row: app.fieldtick.data.db.SessionSpectrumRow): Boolean = false
    /** The detector's latest background spectrum, by storage key. */
    suspend fun latestBackgroundSpectrum(deviceKey: String): SpectrumSnapshot?

    /**
     * Emits whenever the set of background spectra may have changed (saved, flagged, unflagged, deleted,
     * restored) — from any writer, not only the engine. The engine drops its cached background spectrum on
     * every emission. Cold; the default never emits.
     */
    val backgroundSpectraChanges: Flow<Any?> get() = emptyFlow()
}

/** One recording session. Production: `core:data` SessionRecorder. Non-suspending methods never block. */
interface RecorderPort {
    val sessionId: Long
    /** Continues an interrupted session rather than a new one. */
    val resumed: Boolean get() = false
    /** When the session started (earlier than now for a resumed one); null = unknown. */
    val startWallMs: Long? get() = null
    val stats: StateFlow<SessionStats>
    fun append(sample: Sample, fix: GeoFix?): Boolean
    fun event(kind: String, level: AlarmLevel = AlarmLevel.NONE, payload: String = "", wallMs: Long): Boolean
    fun setBackground(cps: Double?, microSvH: Double?, capturedAt: Long?): Boolean
    suspend fun finish()
}

/** GNSS. Production: `core:location` LocationTracker. */
interface LocationPort {
    /** Location status (fix quality); [GpsInfo.lastFix] is filled by the engine from [lastFix]. */
    val status: StateFlow<GpsInfo>
    val lastFix: StateFlow<GeoFix?>

    /** Cold flow of fixes; registers updates while collected and waits (does not fail) without permission. */
    fun fixes(): Flow<GeoFix>
}

/**
 * User-visible texts the engine produces (alarm notification title/body, the watch alarm card, find notes,
 * spectrum names, rock errors). Production: `ResourceEngineTexts` (app resources, follows the app locale);
 * [EnglishEngineTexts] is the default for tests and the fallback. Spoken alarms are not here: core:audio
 * phrases them in the TTS language.
 */
interface EngineTexts {
    /** Notification headline for the overall [level]. */
    fun alarmTitle(level: AlarmLevel): String
    /** One-line text for an active alarm (notification body, watch alarm card, alarm list). */
    fun alarmText(alarm: ActiveAlarm): String
    /** Watch/notification text when every alarm cleared. */
    fun backToNormal(): String
    fun findNoteFromEarbuds(): String
    fun findNoteFromWatch(): String
    /** Note of the find the engine creates for a rock measurement. */
    fun rockFindNote(): String
    /** Name of the spectrum saved with a rock measurement ([rockOnly] = baseline subtracted). */
    fun rockSpectrumName(rockOnly: Boolean): String
    fun rockNoData(): String
    fun rockStoppedInWarmup(): String
    fun rockNotSaved(reason: String): String
    /** Watch heads-up (NOTICE) when the phone's audio is off and alarms can't be heard: "Audio off – open FieldTick". */
    fun audioOffNotice(): String
}

/** English [EngineTexts] (tests, fallback). */
object EnglishEngineTexts : EngineTexts {
    override fun alarmTitle(level: AlarmLevel) = AlarmRouting.title(level)
    override fun alarmText(alarm: ActiveAlarm) = EnglishAlarmFormatter.display(alarm)
    override fun backToNormal() = "Back to normal"
    override fun findNoteFromEarbuds() = "Marked from earbuds"
    override fun findNoteFromWatch() = "Marked from watch"
    override fun rockFindNote() = ROCK_FIND_NOTE
    override fun rockSpectrumName(rockOnly: Boolean) =
        if (rockOnly) "Rock measurement" else "Rock measurement (whole spectrum since last reset)"
    override fun rockNoData() = "No detector data yet"
    override fun rockStoppedInWarmup() = "Stopped during warm-up: nothing measured"
    override fun rockNotSaved(reason: String) = "Not saved: $reason"
    override fun audioOffNotice() = "Audio off – open FieldTick"

    /** The English rock find note (finds saved by older builds carry it). */
    const val ROCK_FIND_NOTE = "Rock measurement"
}

data class PhoneBattery(val pct: Int, val charging: Boolean)

/** Phone battery. Production: sticky ACTION_BATTERY_CHANGED receiver. */
interface PhoneBatteryPort {
    val battery: StateFlow<PhoneBattery?>
}

/**
 * Single non-blocking port feeding external integrations (local broadcast API, MQTT / Home Assistant).
 * Implementations must never block the engine thread and never throw.
 */
interface IntegrationSink {
    fun onReading(state: SurveyState, fix: GeoFix?, fixFromDetector: Boolean) {}
    fun onAlarmEvent(
        state: SurveyState,
        event: AlarmEventType,
        kind: AlarmKind,
        level: AlarmLevel,
        previousLevel: AlarmLevel,
        active: Boolean,
        acknowledged: Boolean,
        message: String,
        timestampMs: Long,
        fix: GeoFix?,
        fixFromDetector: Boolean,
    ) {}
    fun onAlarmAcknowledged(
        state: SurveyState,
        level: AlarmLevel,
        timestampMs: Long,
        fix: GeoFix?,
        fixFromDetector: Boolean,
    ) {}
    fun onSessionEvent(
        state: SurveyState,
        event: String,
        sessionId: Long,
        startedAtMs: Long?,
        timestampMs: Long,
        fix: GeoFix?,
        fixFromDetector: Boolean,
    ) {}
    fun onFind(state: SurveyState, find: FindSummary, fixFromDetector: Boolean) {}
}

/** Default no-op [IntegrationSink]. */
object NoIntegrationSink : IntegrationSink
